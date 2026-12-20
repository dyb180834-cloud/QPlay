package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Surface
import com.andrerinas.openheadunit.utils.CarPlayMfi
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayDeviceInfo
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.AirPlayTcpAccepted
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.media.AudioCodecAvailability
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2WirelessIdentification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * CarPlay 接收端运行时（2026-12-03）。
 *
 * 协议栈（airplay / mfi / iap2 / transport / orchestration）来自 wheelplay（GPL-3.0），
 * 这里只做三件胶水活：
 *
 *   1. 把 assets 里的 Apple 配件身份装成软件 MFi 认证器（[CarPlayMfi]）；
 *   2. 组装 `CarPlayController` —— 传 Surface 解码后端与状态回调；
 *   3. 把状态、触摸、连接结果翻译成 QPlay 侧能直接显示的 [State]。
 *
 * ## 链路（无线）
 *
 * ```
 * 蓝牙配对 → iAP2 会话（MFi 软签名）→ 下发 Wi-Fi 配置
 *   → iPhone 加入车机热点 → mDNS 公告 _airplay._tcp
 *   → RTSP 握手 → AirPlay 加密流 → H.264 解密 → AndroidMediaSink → Surface
 * ```
 *
 * 所有解码/音频/加密都在 [AndroidMediaSink] 与 [com.shilapi.xcertplay.airplay.CarPlayMediaEngine]
 * 里，这里不碰码流。
 */
object CarPlayRuntime {

    private const val TAG = "CarPlayRuntime"
    private const val PREFS = "carplay_runtime"

    data class State(
        val running: Boolean = false,
        val connected: Boolean = false,
        val failed: Boolean = false,
        val status: String = "",
        /** 热点的 SSID / 地址，给用户对手机看。 */
        val hotspot: String = "",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val main = Handler(Looper.getMainLooper())

    private var controller: CarPlayController? = null
    private var sink: AndroidMediaSink? = null
    private var lastSurface: Surface? = null

    /** 当前挂在解码器上的 Surface（用户退到首页时置 null，但会话不断）。 */
    @Volatile
    private var attachedSurface: Surface? = null
    private var lastWidth = 1280
    private var lastHeight = 720
    private var lastContext: Context? = null

    /**
     * 自动重试计数。
     *
     * 链路起来后最常见的「失败」不是真故障，而是**选错了蓝牙目标**：controller 会挑
     * 当前已配对的设备连 iAP2 RFCOMM，如果那台是安卓机（没有 CarPlay 的
     * `…deca-fade…` 服务），socket 立刻断，状态就变 Failed。iPhone 一到、配对完成，
     * 同一次重试就能连上 —— 所以这里必须自动回退到等待态，不能等用户手点。
     */
    private var retryCount = 0

    /**
     * 重试线程的世代号。
     *
     * [scheduleRetry] 起的是独立线程，睡到点后无条件调 [start]。用户点「断开连接」时
     * [stop] 只拆了 controller，**排队的重试线程照样会把会话重新拉起来** —— 2026-12-03
     * 实测：23:54:49 点断开，23:54:54 又出现 bring-up generation=1。所以每次
     * start()/stop() 都递增世代号，重试线程醒来先核对，过期就放弃。
     */
    @Volatile
    private var retryGeneration = 0

    /**
     * 自动重试（独立线程，不挂主线程 Handler）。
     *
     * 早先版本用 `Handler.postDelayed` —— 实测在 MediaCodec / Wi-Fi P2P 组管理占用主线程时
     * 这个延时任务会一直排不上（界面上转圈动画还在动，说明主线程没死，只是调度被推迟）。
     * 重试本身要重走 MFi 加载 + 重新建组，是个重活，本来就该在后台线程做。
     */
    private fun scheduleRetry(delayMillis: Long = RETRY_DELAY_MS) {
        val ctx = lastContext
        if (ctx == null) {
            Log.w(TAG, "无法重试：lastContext 已清空")
            return
        }
        val generation = retryGeneration
        Thread({
            try {
                Thread.sleep(delayMillis)
            } catch (_: InterruptedException) {
                return@Thread
            }
            // 睡醒先看世代号：中途 stop() 过（用户点了断开）或已被新一轮 start() 接管，
            // 都不能再自己把会话拉起来。
            if (generation != retryGeneration) {
                Log.i(TAG, "丢弃过期的自动重试（会话已被停止或重启）")
                return@Thread
            }
            if (_state.value.connected || everRendered) return@Thread
            Log.i(TAG, "自动重试中…")
            runCatching { start(ctx, lastSurface, lastWidth, lastHeight, manual = false) }
                .onFailure { Log.e(TAG, "重试失败", it) }
        }, "carplay-retry").apply { isDaemon = true }.start()
    }

    @Volatile
    private var activeSession: AirPlaySession? = null

    /**
     * 这一轮是否已经连上过 iPhone。
     *
     * OpenXPlay 明确记过一条坑：「等待 iPhone 自行重连」那一项还要「防止上一次会话排队的
     * 重建结束新的会话」。我们原来的 5 秒自动重试正是这种干扰 —— iPhone 刚建好会话，
     * 5 秒一到就把整个 controller 重来一遍，等于自己把会话拆了。所以连上过就不再自动重建。
     */
    @Volatile
    private var everConnected = false

    /** 已经出过画面 —— 此时任何「失败」都不该再推倒重建。 */
    @Volatile
    private var everRendered = false

    fun isRunning(): Boolean = controller != null

    /**
     * 启动接收端。可重复调用（会先停掉上一轮）。
     *
     * @param surface 视频输出目标；传 null 也能起（只建链，等 Activity 绑 Surface 再补）。
     */
    fun start(
        context: Context,
        surface: Surface?,
        width: Int,
        height: Int,
        manual: Boolean = true,
    ): Boolean {
        val app = context.applicationContext
        lastSurface = surface
        lastWidth = width
        lastHeight = height
        lastContext = app
        // 新一轮会话开始：让此前排队的所有重试线程失效，避免两条链路互相拆台。
        retryGeneration++
        if (manual) {
            retryCount = 0
            everConnected = false
            everRendered = false
        }

        // 1) MFi：证书加载失败就别往下走了 —— 后面每一次握手都会被 iPhone 拒，
        //    症状是「连上了但一直黑屏」，极难反查，不如在这里明确失败。
        val mfi = CarPlayMfi.prepare(app)
        if (!mfi.ready) {
            Log.e(TAG, "MFi 未就绪：${mfi.detail}")
            _state.value = State(failed = true, status = "MFi 未就绪：${mfi.detail}")
            return false
        }
        val authenticator: MfiAuthenticator = CarPlayMfi.authenticatorOrNull() ?: run {
            _state.value = State(failed = true, status = "MFi 认证器为空")
            return false
        }

        stop()

        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val identity = loadIdentity(prefs)
        val btMac = prefs.getString("bt_mac", null) ?: DEFAULT_BT_MAC.also {
            prefs.edit().putString("bt_mac", it).apply()
        }
        val ssid = prefs.getString("ssid", null) ?: DEFAULT_SSID.also {
            prefs.edit().putString("ssid", it).apply()
        }

        // 2) 配对记录持久化：iPhone 首次配对后会记一个长期公钥，丢了就得每次重新配对。
        val pairings = PairingStore { identifier, key ->
            prefs.edit().putString("pair_${identifier.take(64)}", Base64.encodeToString(key, Base64.NO_WRAP)).apply()
        }
        prefs.all.forEach { (k, v) ->
            if (k.startsWith("pair_") && v is String) {
                runCatching {
                    pairings.save(k.removePrefix("pair_"), Base64.decode(v, Base64.NO_WRAP))
                }
            }
        }

        val mediaSink = AndroidMediaSink(
            surface = surface,
            videoWidth = width.coerceAtLeast(640),
            videoHeight = height.coerceAtLeast(480),
            // 麦克风先不开：Siri/通话要额外的录音权限与 AudioRecord 路由，
            // 第一版先把「画面 + 触摸」跑通（2026-12-03）。
            onScreenStreamActiveChanged = { type, active ->
                Log.i(TAG, "screen stream type=$type active=$active")
            },
            onClosed = { Log.i(TAG, "media sink closed") },
        )
        sink = mediaSink
        attachedSurface = surface

        val engine = com.shilapi.xcertplay.airplay.CarPlayMediaEngine(
            sink = mediaSink,
            microphoneEnabled = false,
        )

        val listener = object : AirPlaySessionListener {
            override fun onSessionActive(session: AirPlaySession) {
                activeSession = session
                everConnected = true
                Log.i(TAG, "AirPlay 会话建立 controller=${session.controllerId}")
                main.post {
                    _state.value = _state.value.copy(connected = true, failed = false, status = "已连接，正在出画面…")
                }
            }

            override fun onSessionEnded(session: AirPlaySession) {
                if (activeSession === session) activeSession = null
                Log.i(TAG, "AirPlay 会话结束")
                main.post {
                    // 出过画面才算真用过；否则「会话结束」不要盖住上一条失败原因
                    // （iPhone 建完隧道立刻 TEARDOWN 时，失败文案会被这句覆盖掉）。
                    // connected 必须无条件清掉：重试线程和遮罩都靠它判断，否则卡在「已连接」。
                    if (!everRendered && _state.value.failed) {
                        _state.value = _state.value.copy(connected = false)
                    } else {
                        _state.value = _state.value.copy(connected = false, status = "会话已结束，等待重新连接")
                    }
                }
            }

            override fun onVideoFrameRendered(session: AirPlaySession) {
                // 第一帧画面出来才算真的成功 —— 前面 connected 只代表信令通了。
                everRendered = true
                main.post {
                    if (!_state.value.status.startsWith("已出画面")) {
                        _state.value = _state.value.copy(status = "已出画面")
                    }
                }
            }

            override fun onTransportError(message: String) {
                Log.w(TAG, "传输错误：$message")
                main.post { _state.value = _state.value.copy(status = "传输错误：$message") }
            }

            override fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {
                Log.i(TAG, "iPhone 信息：$info")
            }

            override fun onDebugLog(message: String) {
                Log.d(TAG, message)
            }
        }

        // 2026-12-05 用户反馈 iCAR03 上 Wi-Fi Direct 起不来（老车机没有 P2P，CarLink 早上
        // 也改成了「手动开车机热点 + 手机加入」）。这里复用 QPlay「连接设置 → 车载热点」
        // 的选择：选了车机热点就用 MANUAL 模式（不再自己开 P2P 组），否则保持 Wi-Fi Direct。
        val qplay = com.andrerinas.openheadunit.utils.Settings(app)
        val manualHotspot = qplay.wifiConnectionMode == 3 &&
            qplay.nativeApTransport == 1 &&
            qplay.hotspotSsid.isNotBlank()
        val manualSsid = if (manualHotspot) qplay.hotspotSsid else null
        val manualPassphrase = if (manualHotspot) qplay.hotspotPassword.ifBlank { null } else null
        Log.i(
            TAG,
            if (manualHotspot) {
                "CarPlay 热点：车机自带热点模式（ssid=${qplay.hotspotSsid}，密码${if (manualPassphrase == null) "无" else "已配置"}）"
            } else {
                "CarPlay 热点：Wi-Fi Direct（P2P）模式"
            }
        )

        val config = CarPlayRuntimeConfig(
            mfiTarget = MfiTarget.LOCAL,
            transport = CarPlayTransport.WIRELESS,
            // Wi-Fi Direct 建组：普通 App 就能拿到 AP 能力，不需要系统签名或 root。
            // iPhone 会以 STA 身份加入这个组，之后 mDNS 发现 + RTSP 建流。
            // 车机热点模式（MANUAL）则直接复用用户在系统设置里开好的热点，不自建网络。
            wirelessHotspotMode =
                if (manualHotspot) com.shilapi.xcertplay.orchestration.WirelessHotspotMode.MANUAL
                else WirelessHotspotMode.WIFI_P2P,
            manualHotspotSsid = manualSsid,
            manualHotspotPassphrase = manualPassphrase,
            manualHotspotBand = com.shilapi.xcertplay.orchestration.ManualHotspotBand.AUTO,
            manualHotspotChannel = 0,
            manualHotspotSecurity =
                if (manualPassphrase == null) com.shilapi.xcertplay.orchestration.ManualHotspotSecurity.OPEN
                else com.shilapi.xcertplay.orchestration.ManualHotspotSecurity.WPA2,
            identification = Iap2IdentificationConfig(
                name = "QPlay",
                modelIdentifier = "QPlay1,1",
                manufacturer = "QPlay",
                serialNumber = identity.pairingId.replace("-", "").take(12).uppercase(),
                firmwareVersion = "1.0.0",
                hardwareVersion = "1.0",
                carPlayUsbInterfaceNumber = 0,
                language = "zh",
                wireless = Iap2WirelessIdentification(btMac, manualSsid ?: ssid),
            ),
            label = "QPlay",
            hostName = "QPlay",
        )

        val opusMediaCodec = AudioCodecAvailability.opusMediaCodec
        val opusOutputAvailable = AudioCodecAvailability.opusDecoder
        val opusInputAvailable = AudioCodecAvailability.opusEncoder
        val pcmOutputMonoRates = AudioCodecAvailability.playableRates(1)
        val pcmOutputStereoRates = AudioCodecAvailability.playableRates(2)
        val pcmInputMonoRates = AudioCodecAvailability.recordableRates(1)
        Log.i(TAG, "CarPlay 音频能力：opusMediaCodec=$opusMediaCodec " +
            "opusSoftware=${opusOutputAvailable && !opusMediaCodec} " +
            "opusSoftwareBackend=${AudioCodecAvailability.opusSoftwareBackend} " +
            "opusEncode=$opusInputAvailable playMono=${pcmOutputMonoRates.sorted()} " +
            "playStereo=${pcmOutputStereoRates.sorted()} recordMono=${pcmInputMonoRates.sorted()}")

        val airPlayConfig = AirPlayConfig(
            deviceName = "QPlay",
            deviceId = identity.pairingId.replace("-", "").take(12).uppercase(),
            btMac = btMac,
            // 2026-12-03：对齐上游 DiPlay 的真实 AirPlay 版本号。
            // 该值同时出现在 Bonjour srcvers TXT、/info 和 iAP2 0x4301 三处，
            // iPhone 27.2.1 可能据此判定接收端能力；原先的 "1.0.0" 是占位符。
            sourceVersion = "950.7.1",
            main = AirPlayDisplayConfig(
                widthPixels = width.coerceAtLeast(640),
                heightPixels = height.coerceAtLeast(480),
                fps = 60,
            ),
            port = 7000,
            opusOutputAvailable = opusOutputAvailable,
            opusInputAvailable = opusInputAvailable,
            pcmOutputMonoRates = pcmOutputMonoRates,
            pcmOutputStereoRates = pcmOutputStereoRates,
            pcmInputMonoRates = pcmInputMonoRates,
        )

        return try {
            val ctl = CarPlayController(
                context = app,
                config = config,
                airPlayConfig = airPlayConfig,
                identity = identity,
                pairings = pairings,
                listener = listener,
                media = engine,
                reportStatus = { status -> onStatus(status) },
            )
            controller = ctl
            ctl.start()
            _state.value = State(running = true, status = "正在启动…")
            Log.i(TAG, "CarPlayController started (mfi=${mfi.detail})")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "启动失败", t)
            val raw = t.message.orEmpty()
            // 车机热点模式下 SDK 抛的是英文原因；换成用户能照做的中文，避免「启动失败：The car
            // hotspot is off…」这种看不懂的提示（用户 2026-12-05 反馈）。
            val reason = when {
                raw.contains("car hotspot is off", ignoreCase = true) ->
                    "车机热点未开启：请先在车机设置里打开热点（名称/密码要与「连接设置 → 车载热点」一致），再回来重试"
                raw.contains("not connected to", ignoreCase = true) ->
                    "当前不在车机热点网络上：请先让车机连上自己的热点，再回来重试"
                raw.isBlank() -> "未知错误"
                else -> raw
            }
            _state.value = State(failed = true, status = "启动失败：$reason")
            teardown()
            false
        }
    }

    /**
     * Surface 绑定 / 解绑（2026-12-03 晚：支持会话持续）。
     *
     * 用户要求 CarPlay 跟 CarLife/CarLink 一样：首页点「打开投屏」直接回到镜像画面，
     * 只有点「断开 CarPlay」才断开会话。所以退出投屏页只把 Surface 从解码器上摘掉，
     * 不 stop 协议栈；重新进入时把新 Surface 热挂回去 ——
     * [AndroidMediaSink.setSurface] 走 MediaCodec setOutputSurface，不重建会话。
     */
    fun attachSurface(surface: Surface?, width: Int, height: Int) {
        lastSurface = surface
        lastWidth = width
        lastHeight = height
        val currentSink = sink
        if (currentSink == null) {
            Log.i(TAG, "attachSurface ${width}x${height} surface=${surface != null}（协议栈未启动，忽略）")
            return
        }
        if (surface == null) {
            val previous = attachedSurface
            if (previous != null) {
                runCatching { currentSink.clearSurface(STREAM_TYPE_MAIN_SCREEN, previous) }
                    .onFailure { Log.w(TAG, "clearSurface: ${it.message}") }
                attachedSurface = null
            }
            Log.i(TAG, "attachSurface: 画面已解绑，会话保持（重新进入投屏页会热挂回）")
            return
        }
        runCatching { currentSink.setSurface(STREAM_TYPE_MAIN_SCREEN, surface) }
            .onFailure { Log.w(TAG, "setSurface: ${it.message}") }
        attachedSurface = surface
        Log.i(TAG, "attachSurface: 画面已热挂 ${width}x${height}")
    }

    /** 触摸回传：归一化坐标 → AirPlay HID。 */
    fun sendTouch(xFraction: Float, yFraction: Float, down: Boolean) {
        val session = activeSession ?: return
        val contact = AirPlayContact(
            id = 0,
            x = xFraction.toDouble().coerceIn(0.0, 1.0),
            y = yFraction.toDouble().coerceIn(0.0, 1.0),
            down = down,
        )
        runCatching { controller?.sendTouch(listOf(contact)) }
    }

    fun stop() {
        // 关键：先让排队的自动重试线程失效，否则 stop 之后 5 秒会话又会被拉起来。
        retryGeneration++
        retryCount = 0
        attachedSurface = null
        // 故意不清 lastContext：那是 applicationContext，进程级生命周期，留着没有泄漏风险；
        // 清掉会导致「失败 → 想重试 → 发现 ctx 没了直接放弃」（实测 2026-12-03）。
        teardown()
        _state.value = State()
    }

    /**
     * 只拆链路，不动重试状态。
     *
     * 自动重试走的是 `start()`，而 `start()` 开头必须先把上一轮的 controller/sink 关掉；
     * 早先直接调 `stop()` 会把 [retryCount] 和 [lastContext] 一起清空 —— 结果就是
     * 「失败一次 → 重试一次 → 再无下文」（实测 2026-12-03）。
     */
    private fun teardown() {
        runCatching { controller?.close() }.onFailure { Log.w(TAG, "close controller: ${it.message}") }
        controller = null
        activeSession = null
        runCatching { sink?.close() }.onFailure { Log.w(TAG, "close sink: ${it.message}") }
        sink = null
    }

    // ------------------------------------------------------------------ 内部

    private fun onStatus(status: CarPlayStatus) {
        val text = when (status) {
            CarPlayStatus.DiscoveringMfi -> "正在查找 MFi 认证源…"
            CarPlayStatus.WaitingForMfi -> "等待 MFi 认证…"
            CarPlayStatus.RequestingMfiPermission -> "请求 MFi 权限…"
            CarPlayStatus.MfiReady -> "MFi 认证就绪（软件模拟）"
            CarPlayStatus.StartingHotspot -> "正在创建车机热点…"
            is CarPlayStatus.HotspotReady -> "热点已就绪：${status.ssid}"
            CarPlayStatus.WaitingForPairedIphone -> "等待已配对的 iPhone…"
            CarPlayStatus.ConnectingBluetooth -> "正在建立蓝牙连接…"
            CarPlayStatus.RunningWireless -> "无线通道已建立"
            CarPlayStatus.WirelessActive -> "无线链路已激活"
            CarPlayStatus.WirelessActiveFallback -> "无线链路已激活（回退模式）"
            CarPlayStatus.DiscoveringIphone -> "正在查找 iPhone…"
            CarPlayStatus.WaitingForIphone -> "等待 iPhone 连接…"
            CarPlayStatus.RequestingIphonePermission -> "请在 iPhone 上点「允许」"
            CarPlayStatus.WaitingForReenumeration -> "等待 iPhone 重新枚举…"
            CarPlayStatus.SelectingConfiguration -> "选择 USB 配置…"
            CarPlayStatus.OpeningDataPaths -> "打开数据通道…"
            CarPlayStatus.Pairing -> "正在配对…"
            CarPlayStatus.ConnectingControl -> "连接控制通道…"
            CarPlayStatus.AttachingNetwork -> "挂载网络通道…"
            CarPlayStatus.RunningControl -> "控制通道已就绪"
            CarPlayStatus.ControlEnded -> "控制通道已断开"
            is CarPlayStatus.Failed -> "未连上：${friendlyFailure(status.message)}"
        }
        Log.i(TAG, "status: $text")
        main.post {
            _state.value = _state.value.copy(
                running = true,
                status = text,
                failed = status is CarPlayStatus.Failed,
                hotspot = if (status is CarPlayStatus.HotspotReady) "${status.ssid} @ ${status.address}" else _state.value.hotspot,
            )
            // 失败自动回退：等 5 秒重建（热点/mDNS/监听都会重来一遍）。
            // 不依赖 status.automaticRetry —— RFCOMM 被安卓机占住这条路径它给的是 false，
            // 但 iPhone 一配对成功就该重来，所以这里自己判。
            // 上限 8 次：手机一直不配合时不能无限刷日志和抢 Wi-Fi。
            // QPlay 修正：原先还要求 `!connected`，但 iPhone 拆会话的顺序是
            // 「Failed 状态先到 → 会话结束事件后到」，Failed 那一刻 connected 还是 true，
            // 于是永远排不上重试，界面停在「会话已结束，等待重新连接」成了死胡同
            // （2026-12-03 实测）。现在只看「没出过画面」，重试线程到点自己再判 connected。
            if (status is CarPlayStatus.Failed && !everRendered) {
                if (retryCount < MAX_RETRY) {
                    retryCount++
                    // OpenXPlay 的 IPHONE_RECONNECT_GRACE：会话在 RECORD 之前断掉时，
                    // iPhone 常常自己会回来重连（iOS 16+ 尤其明显）。这时如果按 5 秒就
                    // 重建整个栈，等于把它的重连路给堵了 —— 实测过「等待 iPhone 自行重连」
                    // 那一项必须配合更长的等待窗口。
                    val delay = if (everConnected) RECONNECT_GRACE_MS else RETRY_DELAY_MS
                    Log.i(TAG, "失败，${delay / 1000}s 后重试（${if (everConnected) "等 iPhone 自行重连" else "重建" }）")
                    scheduleRetry(delay)
                    if (!_state.value.connected) {
                        _state.value = _state.value.copy(
                            status = "$text（${delay / 1000} 秒后自动重试，也可点屏幕立即重连）",
                        )
                    }
                } else {
                    _state.value = _state.value.copy(
                        status = "$text（多次重试无果，请按返回再进一次）",
                    )
                }
            }
        }
    }

    /**
     * 把协议栈的英文异常翻成用户能照着做的一句话。
     *
     * 最常见的那条不是故障：controller 会挑当前已配对的蓝牙设备去连 iAP2 RFCOMM，
     * 如果挑中的是安卓手机（没有 CarPlay 的 deca-fade 服务），socket 立刻断 ——
     * 用户需要做的是「拿 iPhone 配对」，而不是"排查网络"。
     */
    private fun friendlyFailure(raw: String): String = when {
        raw.contains("socket might closed", true) || raw.contains("read failed", true) ->
            "蓝牙通道打不开。请拿 iPhone 与车机配对后再进来；若已配对，先在手机蓝牙里忽略此设备重配一次"
        raw.contains("AirPlay service", true) ->
            "AirPlay 服务未挂上（VPN 承载组件异常），退出重进一次"
        raw.contains("iAP tunnel is closed", true) || raw.contains("iAP2 tunnel", true) ->
            "iPhone 建好 Wi-Fi 隧道后又主动拆掉了会话（车机侧抓包确认 iPhone 没连隧道端口就撤了，" +
                "属于手机侧没放行）。请：① iPhone 解锁亮屏再试；② iPhone 设置 → 通用 → CarPlay 车载，" +
                "找到 QPlay，确认开关打开，或「忘记此车」后重连；③ 设置 → 蓝牙里忽略 QPlay 后重新配对，" +
                "留意手机上是否弹出「允许使用 CarPlay」"
        raw.contains("closed before tunnel iAP2 ready", true) ->
            "iPhone 在 Wi-Fi 控制通道就绪前断开了蓝牙。确认 iPhone 解锁亮屏，并在 设置 → 通用 → CarPlay 车载 里允许 QPlay"
        raw.contains("car hotspot is off", true) ->
            "车机热点未开启。请先在车机设置里打开热点（名称/密码要与「连接设置 → 车载热点」一致），" +
                "iPhone 连上该热点后再点「打开投屏」"
        raw.contains("not connected to", true) ->
            "车机没连在自己的热点上。请先打开车机热点并让车机连上它，再回来重试"
        raw.contains("First TCP", true) || raw.contains("first tcp", true) ->
            "iPhone 没有发起 AirPlay 连接。确认 iPhone 已加入上面的热点、蓝牙保持开启"
        else -> raw
    }

    private fun loadIdentity(prefs: android.content.SharedPreferences): AirPlayIdentity {        val priv = prefs.getString("id_priv", null)
        val pub = prefs.getString("id_pub", null)
        val pid = prefs.getString("id_pid", null)
        if (priv != null && pub != null && pid != null) {
            runCatching {
                return AirPlayIdentity(
                    Base64.decode(priv, Base64.NO_WRAP),
                    Base64.decode(pub, Base64.NO_WRAP),
                    pid,
                )
            }
        }
        val fresh = AirPlayIdentity.generate()
        prefs.edit()
            .putString("id_priv", Base64.encodeToString(fresh.privateKey, Base64.NO_WRAP))
            .putString("id_pub", Base64.encodeToString(fresh.publicKey, Base64.NO_WRAP))
            .putString("id_pid", fresh.pairingId)
            .apply()
        return fresh
    }

    /** AirPlay 主屏流类型（与协议栈里的 STREAM_TYPE_MAIN_SCREEN 一致）。 */
    private const val STREAM_TYPE_MAIN_SCREEN = 110

    /** 蓝牙 MAC 只用于 AirPlay 报文里的对端识别，取不到真实值时用本地管理位地址。 */
    private const val DEFAULT_BT_MAC = "02:00:00:00:00:02"

    /** WIFI_P2P 建组后真实 SSID 由系统给，这里只是 identification 的占位值。 */
    private const val DEFAULT_SSID = "QPlay-CarPlay"

    private const val MAX_RETRY = 8
    private const val RETRY_DELAY_MS = 5000L

    /** OpenXPlay `IPHONE_RECONNECT_GRACE`：会话在 RECORD 前结束时留给 iPhone 的重连窗口。 */
    private const val RECONNECT_GRACE_MS = 25_000L
}
