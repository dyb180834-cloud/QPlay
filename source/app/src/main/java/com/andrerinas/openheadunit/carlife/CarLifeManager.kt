package com.andrerinas.openheadunit.carlife

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import com.baidu.carlifevehicle.CarLifeContext
import com.baidu.carlifevehicle.CommonParams
import com.baidu.carlifevehicle.connect.ConnectManager
import com.baidu.carlifevehicle.connect.ConnectClient
import com.baidu.carlifevehicle.connect.WifiConnectManager
import com.baidu.carlifevehicle.encryption.EncryptSetupManager
import com.baidu.carlifevehicle.message.MsgBaseHandler
import com.baidu.carlifevehicle.message.MsgHandlerCenter
import com.baidu.carlifevehicle.touch.TouchListenerManager
import com.baidu.carlifevehicle.util.CarlifeConfUtil
import com.baidu.carlifevehicle.util.DecodeUtil
import com.andrerinas.openheadunit.main.ProjectionArbiter
import com.andrerinas.openheadunit.utils.ProjectionMode
import com.baidu.carlifevehicle.util.PreferenceUtil

/**
 * CarLife 车机端管理器：封装百度 Apollo CarLife-Android-Vehicle SDK 的生命周期。
 * SDK 初始化流程（从 CarlifeActivity.onCreate 提取）：
 *   1. EncryptSetupManager — 加密初始化
 *   3. MsgHandlerCenter 鈥?娑堟伅鍒嗗彂娉ㄥ唽
 *   4. ConnectManager 鈥?USB AOA / Wi-Fi 杩炴帴绠＄悊
 *   5. DecodeUtil — H.264 硬解码线程
 *
 * Surface 缁戝畾鐢?CarLifeProjectionActivity 閫氳繃 DecodeUtil.initDecoder 瀹屾垚銆? */
object CarLifeManager {

    private const val TAG = "CarLifeManager"

    /**
     * 链路状态（2026-12-03）：投屏页要把「卡在哪一步」显示出来，否则用户只能看着
     * 一个转圈。SDK 的进度消息原来**一条都收不到** —— [MsgMainHandler.careAbout] 是空实现，
     * 而 MsgHandlerCenter 只投给 isAdded(what) 的 handler。
     */
    data class LinkState(
        val connected: Boolean = false,
        val progress: Int = 0,
        val message: String = "",
        val failed: Boolean = false,
        /** 7 条通道已全部建好、正在等手机推第一帧（2026-12-29：首页据此提前打开投屏页绑 Surface，
         *  否则没有 Surface 解不出首帧，connected 永远不会变 true，自动打开投屏就卡死）。 */
        val waitingVideo: Boolean = false,
    )

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(LinkState())
    val state: kotlinx.coroutines.flow.StateFlow<LinkState> = _state

    private fun update(block: (LinkState) -> LinkState) {
        _state.value = block(_state.value)
    }

    @Volatile
    private var initialized = false

    /** 会话是否在跑：启动页用它决定显示「打开投屏」还是「断开连接」（2026-12-03 用户要求）。 */
    @Volatile
    private var sessionActive = false

    fun isSessionActive(): Boolean = sessionActive

    /**
     * 投屏页是否在前台（2026-12-29）：首页据此决定「连接成功自动打开投屏」要不要再弹，
     * 以及旋转/界面重建后是否要把投屏页恢复回来。
     */
    @Volatile
    var projectionShown: Boolean = false

    /**
     * 用户是否在投屏页主动按返回回了首页（2026-12-29）：此时保持会话但不再自动弹投屏，
     * 直到用户点「打开投屏 / 连接」或重新发起连接。
     */
    @Volatile
    var projectionDismissedByUser: Boolean = false

    /**
     * 首页「旋转显示」时置位：若 CarLife 会话正在跑（含已连接但人停在首页），先断开，
     * 等 MainActivity 按新方向重建后由新首页按新画布重新 startConnect（2026-12-29 用户要求）。
     */
    @Volatile
    var restartAfterOrientationChange: Boolean = false

    /** 触摸回传只报一次错，避免每帧一条堆栈。 */
    @Volatile
    private var touchErrorLogged = false

    /** 当前链路是无线还是 AOA —— 失败文案要按通道给，不然用户按 USB 的思路去查无线。 */
    @Volatile
    private var wirelessMode = false

    /**
     * 视频/触摸管线是否走 CarLife+ 桥（CarLifePlusBridge）。
     * 2026-12-04：USB(AOA) 也改用 CarLife+ 协议栈（AOA 泵把 bulk 桥到 7240 组），
     * 所以不能再拿 wirelessMode 判断用哪套解码/触摸 —— 否则 AOA 档会把 Surface
     * 交给老 SDK 的 DecodeUtil，CarLife+ 的 H264Decoder 永远拿不到帧（数据全通、屏幕全黑）。
     */
    @Volatile
    private var plusStack = false

    /** 当前会话是否无线（投屏页用它判断档位是否变了）。 */
    fun isWirelessMode(): Boolean = wirelessMode

    /** 投屏页拿视频实际尺寸做等比缩放（避免拉伸/压扁）。 */
    @Volatile
    var onVideoSizeUi: ((Int, Int) -> Unit)? = null

    /** 投屏页 SurfaceView 的实际尺寸，触摸坐标映射到视频尺寸时作为源坐标系。 */
    @Volatile
    private var surfaceWidth = 0

    @Volatile
    private var surfaceHeight = 0

    private var mainHandler: MsgBaseHandler? = null
    private val handler = Handler(Looper.getMainLooper())

    /**
     * ★ 2026-12-03：主动扫 7240 兜底。SDK 只被动等 UDP 7999 广播，而新版车联 App
     * （Car+/CarWith/Jovi/荣耀，走百度 CarLife+ 通道）是开 7240 等车机连、不发广播，
     * 双方互等 → 四种无线方式全无反应。扫描命中后走 [onPeerFound] 建链。
     */
    private var peerScanner: CarLifePeerScanner? = null

    /** 扫描命中 7240 的手机 IP → 走 SDK 自己的无线建链路径（与收到广播等价）。 */
    private fun onPeerFound(serverIp: String) {
        // ★ 必须在子线程建链：SDK 的 startAllConnectSocket() 里 new Socket().connect()
        //   是网络操作，主线程调用会 NetworkOnMainThreadException。SDK 原版 WifiConnectManager
        //   就是在 WifiConnectThread 子线程里调的，这里对齐。UI 状态用 handler.post 回主线程。
        Thread {
            try {
                if (ConnectClient.getInstance().isCarlifeConnecting() ||
                    ConnectClient.getInstance().isCarlifeConnected()
                ) {
                    Log.i(TAG, "onPeerFound $serverIp: already connecting/connected, skip")
                    return@Thread
                }
                Log.i(TAG, "onPeerFound: scanned peer $serverIp, connecting via SDK")
                handler.post { update { it.copy(message = "已发现手机（主动扫描 $serverIp），正在建立连接…") } }
                ConnectManager.SERVER_WIFI_URL = serverIp
                ConnectClient.getInstance().setIsConnecting(true)
                ConnectManager.getInstance().initConnectType(ConnectManager.CONNECTED_BY_WIFI)
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, 50, 0, null)
                ConnectManager.getInstance().startAllConnectSocket()
                ConnectManager.getInstance().stopConnectThread()
            } catch (e: Exception) {
                Log.e(TAG, "onPeerFound failed: ${e.message}", e)
                handler.post {
                    update {
                        it.copy(failed = true, message = "发现手机但建链失败：${e.message}")
                    }
                }
            }
        }.apply { isDaemon = true; name = "carlife-on-peer-found" }.start()
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            try {
                Log.i(TAG, "CarLife SDK init start")
                // ★ 2026-12-03 修崩溃 + 修 AOA 不启动（两个坑，值域完全不同的两套常量）：
                //
                //  CarlifeConfUtil.VALUE_INT_CONNECT_TYPE_* 存的是**配置文件值域**，
                //  不是 ConnectManager.CONNECTED_BY_* 那套连接类型常量：
                //    配置值 IPHONE : 0=NCM_IOS 1=WIFI 3=USB_TETHERING 4=EAN 5=USBMUXD
                //    配置值 ANDROID: 1=AOA（ConnectManager.startConnectThread 里就是判 ==1）
                //  之前误把 CONNECTED_BY_WIFI(0x5) 赋给 IPHONE → 被当成 USBMUXD(0x8)；
                //  把 CONNECTED_BY_AOA(0x2) 赋给 ANDROID → 不等于 1，AOA 线程永远不启动。
                //
                //  正确写法：IPHONE 用 WIFI（只跑 socket，不 dlopen libiPhone_ean.so ——
                //  本工程没有该库，EAN 分支会 UnsatisfiedLinkError 打死进程）；ANDROID 用 1(AOA)。
                CarlifeConfUtil.VALUE_INT_CONNECT_TYPE_IPHONE = 1
                CarlifeConfUtil.VALUE_INT_CONNECT_TYPE_ANDROID = 1
                CarLifeContext.set(context)
        // 音频播放器需要 Context 申请 AudioFocus（2026-12-03）。
        CarlifeAudioContext.set(context)
                com.baidu.carlifevehicle.util.PhoneUtil.setAppContext(context)
                EncryptSetupManager.getInstance()
                PreferenceUtil.getInstance().init(context)
                mainHandler = MsgMainHandler()
                MsgHandlerCenter.registerMessageHandler(mainHandler!!)
                ConnectManager.getInstance().init(context)
                ConnectClient.getInstance().init(context)
                TouchListenerManager.getInstance().init(context)
                CommonParams.VEHICLE_CHANNEL = CommonParams.VEHICLE_CHANNEL_AFTER_MARKET
                initialized = true
                Log.i(TAG, "CarLife SDK init done")
            } catch (e: Exception) {
                Log.e(TAG, "CarLife SDK init failed: ${e.message}", e)
            }
        }
    }

    fun uninit() {
        if (!initialized) return
        synchronized(this) {
            if (!initialized) return
            try {
                ConnectManager.getInstance().stopAllConnectSocket()
                ConnectManager.getInstance().stopConnectThread()
                ConnectManager.getInstance().uninit()
                ConnectClient.getInstance().uninit()
                DecodeUtil.getInstance().stopThread()
                mainHandler?.let { MsgHandlerCenter.unRegisterMessageHandler(it) }
                mainHandler = null
                initialized = false
                Log.i(TAG, "CarLife SDK uninit done")
            } catch (e: Exception) {
                Log.e(TAG, "CarLife SDK uninit failed: ${e.message}", e)
            }
        }
    }

    /** 绑定 Surface 给 H.264 硬解码器。 */
    fun bindSurface(surface: Surface, width: Int, height: Int) {
        handler.post {
            try {
                surfaceWidth = width
                surfaceHeight = height
                if (plusStack) {
                    // ★ 2026-12-03：方向变了就整段重连。实测对端不认会话中途的 0x18007
                    //   尺寸补发（回了 OK，但视频流还是老尺寸），SurfaceView 再拉满新方向
                    //   → 画面压扁。重新握手才可靠（用户实测「断开重连就正常」）。
                    // ★ 必须在 CarLifePlusBridge.bindSurface() 之前取「当前已协商方向」：
                    //   那个方法内部会用新尺寸 setCarScreen 改掉 encodeSize，改完再比就永远相等，
                    //   重连判断形同虚设（2026-12-29：投屏页由横转竖后画面一直是横屏带黑边就是这么来的）。
                    val negotiated = CarLifePlusBridge.negotiatedLandscape()
                    val wantLandscape = width > height
                    // ★ 2026-12-03：SurfaceView 旋转过程中会先量到正方形（如 1080x1080），
                    //   这时「方向」不可判定，若拿它和已协商的 1920x886 比较就会误判成
                    //   「方向变了」→ 连上 1 秒就整段重连（日志里 First frame 后立刻
                    //   Disconnecting (stop) 就是这么来的）。正方形/太小一律跳过。
                    val orientationKnown = width != height && minOf(width, height) >= 240
                    // AOA 不能走「断开重连」——会把 USB 配件会话整个拆掉。
                    // 2026-12-29：不再要求 state.value.connected —— 投屏页刚打开时 Surface 可能先以
                    // 过渡方向量一次（如 2340x1080 再转 1080x2340），0x18007 已按旧方向发出，
                    // 等首帧渲染完才重连会先出一段黑边画面。只要对端已开始协商视频
                    // （negotiated != null）且方向不一致，就立刻重连按新方向重新握手。
                    val orientationMismatch =
                        wirelessMode && negotiated != null && orientationKnown && negotiated != wantLandscape
                    // CarLife+ 路径：解码器由 CarLifePlusBridge 持有，绑定后补发被压住的 0x18009。
                    CarLifePlusBridge.bindSurface(surface, width, height)
                    if (orientationMismatch) {
                        Log.i(TAG, "方向变了（${if (negotiated == true) "横" else "竖"} -> ${if (wantLandscape) "横" else "竖"}），断开重连以重新协商视频尺寸")
                        disconnect()
                        startConnect(wirelessMode)
                        return@post
                    }
                    Log.i(TAG, "Surface bound (CarLife+): ${width}x${height}")
                } else {
                    DecodeUtil.getInstance().initDecoder(surface, width, height)
                    TouchListenerManager.getInstance().setContainerWidth(width)
                    TouchListenerManager.getInstance().setContainerHeight(height)
                    Log.i(TAG, "Surface bound: ${width}x${height}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "bindSurface failed: ${e.message}", e)
            }
        }
    }

    /** 解绑 Surface。 */
    fun unbindSurface() {
        handler.post {
            try {
                if (plusStack) {
                    CarLifePlusBridge.unbindSurface()
                } else {
                    DecodeUtil.getInstance().stopThread()
                }
                Log.i(TAG, "Surface unbound")
            } catch (e: Exception) {
                Log.e(TAG, "unbindSurface failed: ${e.message}", e)
            }
        }
    }

    /**
     * 发送触摸事件回传到手机端。
     * [localX]/[localY] 是 SurfaceView 本地坐标，[srcW]/[srcH] 是 SurfaceView 当前尺寸
     * （2026-12-29：投屏页 letterbox 后窗口坐标 ≠ 控件坐标，必须由调用方换算后传入）。
     */
    fun sendTouchEvent(event: MotionEvent, localX: Float, localY: Float, srcW: Int, srcH: Int) {
        handler.post {
            try {
                if (plusStack) {
                    // CarLife+ 触摸：坐标按视频实际尺寸映射后走 TOUCH 通道（9340）。
                    val action = when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> CarlifeTouch.ACTION_DOWN
                        android.view.MotionEvent.ACTION_MOVE -> CarlifeTouch.ACTION_MOVE
                        android.view.MotionEvent.ACTION_UP,
                        android.view.MotionEvent.ACTION_CANCEL -> CarlifeTouch.ACTION_UP
                        android.view.MotionEvent.ACTION_POINTER_DOWN -> CarlifeTouch.ACTION_POINTER_DOWN
                        android.view.MotionEvent.ACTION_POINTER_UP -> CarlifeTouch.ACTION_POINTER_UP
                        else -> return@post
                    }
                    if (srcW > 0 && srcH > 0) {
                        CarLifePlusBridge.sendTouch(action, localX.toInt(), localY.toInt(), srcW, srcH)
                    }
                } else {
                    TouchListenerManager.getInstance().onTouch(null, event)
                }
            } catch (e: Exception) {
                // 触摸回传失败不致命（画面照常解码），但每帧都抛一次，逐帧打栈会把日志刷爆 ——
                // 只报第一次，之后静默（2026-12-03）。
                if (!touchErrorLogged) {
                    touchErrorLogged = true
                    Log.e(TAG, "sendTouchEvent failed (后续静默): ${e.message}", e)
                }
            }
        }
    }

    /** 开始 USB AOA 连接。 */
    /**
     * 起 CarLife 链路。
     *
     * @param wireless true = 走无线；false = 走 USB（AOA）。
     *
     * **CarLife 的「无线」不是 WLAN 直连 / Wi-Fi Direct**（2026-12-03 更正）：
     * 百度这套协议是「手机与车机在同一局域网 + 手机端 CarLife App 往 UDP 7999 发广播」，
     * 车机收到广播后取包源 IP 作为 `SERVER_WIFI_URL`，再建 CMD 7240 / VIDEO 8240 /
     * MEDIA 9240 / TTS 9241 / VR 9242 / TOUCH 9340 六条 TCP。
     * 所以无线的前提是两端在同一网段（手机开热点车机连上，或反过来）。
     *
     * [com.baidu.carlifevehicle.connect.WifiConnectManager] 的监听线程在 `getInstance()`
     * 里就起来了，这里只需要把 `isListen` 拨到 true。
     */
    /**
     * 2026-12-03: idempotent entry to launch the 7240 active scanner.
     * Called from startConnect(wireless), from DISCONNECTED handler (auto re-scan),
     * and from the projection Activity as a safety net even when state looks connected.
     * A stale connected=true must never prevent the scanner from running.
     */
    /**
     * Wire CarLife+ bridge callbacks into [LinkState] so the projection screen can show
     * real progress. Called before each wireless or USB session start (idempotent: overwrites the vars).
     *
     * - onState  -> message + progress (connected/total channels)
     * - onFirstFrame -> connected=true (picture actually appeared)
     * - onError  -> failed=true
     */
    private fun setupPlusCallbacks() {
        CarLifePlusBridge.onState = { text, connected, total ->
            handler.post {
                val p = if (total > 0) (connected * 100 / total) else 0
                update {
                    it.copy(
                        progress = p,
                        message = text,
                        // Do not flip connected here: channels being up != picture out.
                        waitingVideo = p >= 100 && !it.connected,
                    )
                }
            }
        }
        CarLifePlusBridge.onFirstFrame = {
            handler.post {
                update {
                    it.copy(connected = true, failed = false, progress = 100, message = "投屏中", waitingVideo = false)
                }
                Log.i(TAG, "CarLife+ first frame -> connected")
            }
        }
        CarLifePlusBridge.onVideoSize = { w, h ->
            Log.i(TAG, "CarLife+ video size: ${w}x$h")
            handler.post { onVideoSizeUi?.invoke(w, h) }
        }
        // 会话断开：把 connected 翻掉，否则遮罩一直藏着、最后一帧装作还在线。
        CarLifePlusBridge.onRoundEndCb = { round, why ->
            handler.post {
                update {
                    it.copy(
                        connected = false,
                        progress = 0,
                        message = "连接已断开（$why），正在重连（第 ${round + 1} 轮）…",
                        waitingVideo = false,
                    )
                }
            }
        }
        CarLifePlusBridge.onError = { why ->
            handler.post {
                update { it.copy(failed = true, message = "解码失败：$why") }
            }
        }
    }

    fun ensureWirelessScanning(wireless: Boolean? = null) {
        // 传入时立即同步模式（@Volatile），保证投屏页兜底调用不受上一次残留值影响。
        if (wireless != null) wirelessMode = wireless
        handler.post {
            try {
                // ★ 2026-12-03：无线一律走 CarLife+ 桥接（CarLifePlusBridge），不再用老 SDK
                //   的 7240 扫描器。老扫描器会把**我们自己监听的 7240** 当成手机去连，
                //   造成自连、把 CarLife+ 会话打乱（实测日志出现「已发现手机（主动扫描
                //   192.168.49.1）」的老协议建链）。USB(AOA) 也不需要它，故此处恒不启动。
                Log.i(TAG, "ensureWirelessScanning: legacy 7240 scanner disabled (CarLife+ bridge owns wireless)")
                return@post
            } catch (e: Exception) {
                Log.e(TAG, "ensureWirelessScanning failed: ${e.message}", e)
            }
        }
    }

    fun startConnect(wireless: Boolean = false) {
        handler.post {
            // 所有权守卫（2026-12-03）：CarLife 与 CarLink/CarPlay 共用同一个 USB AOA 配件会话，
            // 手机端 accessory ident 只认最先写入它的模式；两条链路同时建链会让手机端
            // ACCESSORY_STRING_COUNT 从 6 累加到 11 → Accessory handshake timeout。
            // 没拿到租约就一个字节都别发，让用户先回首页断开占用方。
            if (!ProjectionArbiter.acquire(ProjectionMode.CARLIFE)) {
                update { it.copy(message = "CarLink 会话占用中，先断开 CarLink 再连 CarLife") }
                Log.w(TAG, "startConnect refused: USB 配件会话被 ${ProjectionArbiter.owner()} 占用")
                return@post
            }
            try {
                sessionActive = true
                wirelessMode = wireless
                projectionDismissedByUser = false
                if (wireless) {
                    update {
                        LinkState(
                            message = "正在搜索车联设备（CarLife+）…请让手机与本机连同一个 Wi-Fi，" +
                                "并打开手机端 CarLife/车联 App（Car+/CarWith/Jovi）",
                        )
                    }
                    // ★ 2026-12-03 切换到 CarLife+ 协议栈：老百度 SDK 走 protobuf 老版 CarLife，
                    //   而现在手机端车联 App 全是 CarLife+（0x18001 握手 / 0x18007 / 0x10008）。
                    //   实测老协议连 7240 收到 RST，TCP 能建但手机不推流，画面全黑。
                    //   无线直接由 CarLifePlusBridge 发现手机并建链；USB 则复用同一协议栈接 AOA 回环泵。
                    plusStack = true
                    CarlifeConfUtil.VALUE_INT_CONNECT_TYPE_ANDROID = 0
                    setupPlusCallbacks()
                    CarLifePlusBridge.start()
                    Log.i(TAG, "CarLife wireless: CarLife+ session start requested")
                } else {
                    // USB AOA 只负责把手机切入配件模式并启动 bulk ↔ localhost 泵。
                    // 泵绑定私有 17240 端口组，AOAHostSetup 在配件就绪后启动 CarLife+ 栈；
                    // 视频、三路音频和触摸均由 CarLifePlusBridge 处理，不回退老 protobuf 出画面。
                    update { LinkState(message = "正在扫描 USB 设备…请把手机插到车机数据口") }
                    plusStack = true
                    setupPlusCallbacks()
                    CarlifeConfUtil.VALUE_INT_CONNECT_TYPE_ANDROID = 1
                    ConnectManager.getInstance().initConnectType(ConnectManager.CONNECTED_BY_AOA)
                    ConnectManager.getInstance().startConnectThread()
                    Log.i(TAG, "USB AOA connect started (CarLife+ over local pump)")
                }
            } catch (e: Exception) {
                sessionActive = false
                update {
                    it.copy(
                        connected = false,
                        failed = true,
                        progress = 0,
                        message = "CarLife 启动失败：${e.message ?: "未知错误"}",
                    )
                }
                ProjectionArbiter.release(ProjectionMode.CARLIFE)
                Log.e(TAG, "startConnect failed: ${e.message}", e)
            }
        }
    }

    /** 断开连接：每组资源独立收尾，任何单项失败都不能扣住协议租约。 */
    fun disconnect() {
        handler.post {
            sessionActive = false
            projectionDismissedByUser = false
            runCatching { CarLifePlusBridge.stop() }
                .onFailure { Log.w(TAG, "CarLife+ stop failed: ${it.message}") }
            runCatching { ConnectManager.getInstance().stopConnectThread() }
                .onFailure { Log.w(TAG, "AOA stop failed: ${it.message}") }
            runCatching { ConnectManager.getInstance().stopAllConnectSocket() }
                .onFailure { Log.w(TAG, "socket stop failed: ${it.message}") }
            // 无线监听也停掉，否则手机端再发广播会立刻把连接又拉起来。
            runCatching { WifiConnectManager.getInstance().stopWifiConnectThread() }
                .onFailure { Log.w(TAG, "wireless stop failed: ${it.message}") }
            runCatching { peerScanner?.stop() }
                .onFailure { Log.w(TAG, "peer scanner stop failed: ${it.message}") }
            peerScanner = null
            update { it.copy(connected = false, failed = false, progress = 0, message = "已断开", waitingVideo = false) }
            ProjectionArbiter.release(ProjectionMode.CARLIFE)
            Log.i(TAG, "CarLife disconnected")
        }
    }

    fun isInitialized(): Boolean = initialized

    private class MsgMainHandler : MsgBaseHandler(Looper.getMainLooper()) {
        override fun careAbout() {
            // ★ 2026-12-03：必须显式声明关心的消息。MsgHandlerCenter.dispatchMessageDelay()
            //   只投给 isAdded(what) 的 handler，空实现 = 一条都收不到，连接成功/失败/进度
            //   全部石沉大海，投屏页就永远停在「正在连接」。
            addMsg(CommonParams.MSG_CONNECT_STATUS_CONNECTED)
            addMsg(CommonParams.MSG_CONNECT_STATUS_DISCONNECTED)
            addMsg(CommonParams.MSG_CONNECT_STATUS_CONNECTING)
            addMsg(CommonParams.MSG_CONNECT_FAIL)
            addMsg(CommonParams.MSG_CONNECT_FAIL_TIMEOUT)
            addMsg(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER)
            addMsg(CommonParams.MSG_CONNECT_AOA_CHANGE_ACCESSORY_MODE)
            addMsg(CommonParams.MSG_CONNECT_AOA_NO_PERMISSION)
            addMsg(CommonParams.MSG_CONNECT_AOA_NOT_SUPPORT)
        }

        override fun handleMessage(msg: android.os.Message) {
            when (msg.what) {
                CommonParams.MSG_CONNECT_STATUS_CONNECTED -> {
                    Log.i(TAG, "CarLife connected")
                    update { it.copy(connected = true, failed = false, progress = 100, message = "已连接") }
                    // ★ 2026-12-03 黑屏根因修复：全工程没有任何地方调 DecodeUtil.startThread()，
                    //   读 8240 视频流的 DecoderThread 从没启动 → 画面永远全黑。
                    //   SDK 原版是在连接成功、6 条 socket 全部注册后启动它。连接成功消息到此处时
                    //   video socket 已就绪（addConnectSocket 里 numOfSocket>=6 才 setIsConnected），
                    //   正是启动读取线程的正确时机。
                    try {
                        DecodeUtil.getInstance().startThread()
                        Log.i(TAG, "CarLife decoder thread started")
                    } catch (e: Exception) {
                        Log.e(TAG, "start decoder thread failed: ${e.message}", e)
                    }
                }
                CommonParams.MSG_CONNECT_FAIL -> {
                    Log.w(TAG, "CarLife connect failed (wireless=$wirelessMode)")
                    update {
                        it.copy(
                            failed = true,
                            message = if (wirelessMode) {
                                "没连上：确认①手机与本机在同一 Wi-Fi②手机端 CarLife 已打开并保持在后台"
                            } else {
                                "没连上：确认数据线支持传输、手机 USB 用途选了「传输文件」"
                            },
                        )
                    }
                    ensureWirelessScanning()
                }
                CommonParams.MSG_CONNECT_FAIL_TIMEOUT -> {
                    Log.w(TAG, "CarLife connect timeout")
                    update {
                        it.copy(
                            failed = true,
                            message = if (wirelessMode) {
                                "无线连接超时：收到广播但手机端没有响应，检查手机是否锁屏/被后台清理"
                            } else {
                                "连接超时：请确认手机已插数据线并在手机端打开 CarLife"
                            },
                        )
                    }
                    ensureWirelessScanning()
                }
                CommonParams.MSG_CONNECT_STATUS_DISCONNECTED -> {
                    Log.i(TAG, "CarLife disconnected")
                    update { it.copy(connected = false, progress = 0, message = "连接已断开") }
                    // 2026-12-03: 断线后自动重扫，手机重开端口/换 IP 后能立刻被抓到。
                    ensureWirelessScanning()
                }
                CommonParams.MSG_CONNECT_STATUS_CONNECTING -> {
                    update { it.copy(message = "正在建立会话…") }
                }
                CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER -> {
                    val p = msg.arg1
                    Log.i(TAG, "CarLife progress = $p (wireless=$wirelessMode)")
                    update {
                        it.copy(
                            progress = p,
                            message = if (wirelessMode) {
                                // 无线档没有 AOA 这一跳，进度 50 是「广播已收到、正在连 6 条 TCP」。
                                if (p < 50) "等待手机 CarLife 广播…" else "已发现手机，正在建立视频通道…"
                            } else {
                                when {
                                    p < 10 -> "正在扫描 USB 设备…"
                                    p < 40 -> "已发现手机，正在申请 USB 权限…"
                                    p < 60 -> "正在切换手机到 AOA 配件模式…"
                                    p < 80 -> "手机已进入配件模式，正在握手…"
                                    else -> "正在建立视频通道…"
                                }
                            },
                        )
                    }
                }
                CommonParams.MSG_CONNECT_AOA_CHANGE_ACCESSORY_MODE -> {
                    Log.w(TAG, "CarLife: 无法切到 AOA 配件模式")
                    update {
                        it.copy(
                            failed = true,
                            message = "无法切到 AOA 配件模式：请确认数据线支持传输（不是充电线），" +
                                "并在手机弹出的 USB 用途里选「传输文件」",
                        )
                    }
                }
                CommonParams.MSG_CONNECT_AOA_NO_PERMISSION -> {
                    Log.w(TAG, "CarLife: USB 权限被拒绝")
                    update { it.copy(failed = true, message = "USB 权限被拒绝：请在弹窗里点「允许」") }
                }
                CommonParams.MSG_CONNECT_AOA_NOT_SUPPORT -> {
                    Log.w(TAG, "CarLife: 手机不支持 AOA")
                    update { it.copy(failed = true, message = "该手机不支持 AOA 配件模式") }
                }
            }
        }
    }
}
