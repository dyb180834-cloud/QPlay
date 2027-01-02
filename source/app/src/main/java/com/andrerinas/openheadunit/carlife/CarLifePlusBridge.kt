package com.andrerinas.openheadunit.carlife

import android.content.Context
import android.content.res.Configuration
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import com.baidu.carlifevehicle.CarLifeContext
import java.util.LinkedHashMap

/**
 * CarLife+ 桥接层（2026-12-03）：把 carone 的三件套串起来接到车机投屏页。
 *
 * 背景：百度 Apollo CarLife-Android-Vehicle SDK 走的是**老版 CarLife 协议**（protobuf），
 * 而现在手机端车联 App（OPPO Car+ / 小米 CarWith / vivo Jovi / 荣耀车联）全是 **CarLife+**
 * （消息号体系 0x18001 握手 / 0x18007 编码分辨率 / 0x10008 视频格式）。
 * 实测证据：老协议连 7240 收到 RST（tcpdump），TCP 能建但手机不推流，画面全黑。
 *
 * 本类切换到 carone 的自研 CarLife+ 协议栈（CarlifePlusLink + AvcStream + H264Decoder），
 * 数据流：
 *   CarlifePlusLink.onFrame(VIDEO 0x20001) → AvcStream.feed() 切 AU
 *     → AvcStream.Sink.onAccessUnit() → H264Decoder.feed() → Surface
 *
 * 发现层用 link 自带的（target → 网关 hint → LanPeers 扫 /24 的 7240），
 * 比本工程的 CarLifePeerScanner 更完善（优先探网关），故不再叠加。
 */
object CarLifePlusBridge {

    private const val TAG = "CarLifePlusBridge"

    private var link: CarlifePlusLink? = null
    private var avc: AvcStream? = null
    private var decoder: H264Decoder? = null

    /** 音频播放器（2026-12-03）：MEDIA 音乐 / TTS 导航播报 / VR 语音助手，各自独立 AudioTrack。 */
    private val audios = LinkedHashMap<CarlifeChannel, CarlifeAudio>()

    /** 发现层：UDP 7999 beacon 监听 + UDP 8999 查询（2026-12-03）。 */
    private var discovery: CarlifeDiscovery? = null

    @Volatile
    private var surface: Surface? = null

    @Volatile
    private var surfaceW = 0

    @Volatile
    private var surfaceH = 0

    /** 手机端编码出的真实画面尺寸（decoder 报出），触摸坐标要映射到它。 */
    @Volatile
    private var videoW = 0

    @Volatile
    private var videoH = 0

    /** 状态回调：(文本, 已连通道, 总通道)。 */
    @Volatile
    var onState: ((String, Int, Int) -> Unit)? = null

    /** 解码出第一帧（画面真正出来的时刻）。 */
    @Volatile
    var onFirstFrame: (() -> Unit)? = null

    /** 视频尺寸变更。 */
    @Volatile
    var onVideoSize: ((Int, Int) -> Unit)? = null

    /** 会话出错（解码失败等）。 */
    @Volatile
    var onError: ((String) -> Unit)? = null

    /** 一轮会话结束（(轮次, 原因)）：UI 要靠它把「已连接」翻成「已断开」。 */
    @Volatile
    var onRoundEndCb: ((Int, String) -> Unit)? = null

    /** 触摸失败计数（TOUCH 通道没连上时每 N 次记一条，避免刷屏）。 */
    private var touchFailLogged = false

    /**
     * 起会话。幂等：已在跑就只补一次状态。
     *
     * @param target 可选的对端 IP（如已由外部扫描命中）；null 则让 link 自己发现。
     * @param localAoa true = USB AOA 模式：AOA 泵已把 USB bulk 桥到 localhost 7240 组，
     *   本栈直连 127.0.0.1，不开 peerMode 扫描、不开 listenMode、不起 7999/8999 发现层。
     */
    @JvmStatic
    @JvmOverloads
    fun start(target: String? = null, localAoa: Boolean = false, portOffset: Int = 0) {
        if (link?.isRunning() == true) {
            Log.e(TAG, "start: session already running")
            return
        }
        Log.e(TAG, "start: creating CarLife+ session (target=$target localAoa=$localAoa)")
        reset()

        // 1) 解码链：AvcStream 切 AU → H264Decoder 喂硬解。
        val dec = H264Decoder(object : H264Decoder.Listener {
            override fun onVideoSize(w: Int, h: Int) {
                videoW = w
                videoH = h
                Log.e(TAG, "decoder video size: ${w}x$h")
                onVideoSize?.invoke(w, h)
            }

            override fun onFirstFrame() {
                Log.e(TAG, "first video frame decoded")
                onFirstFrame?.invoke()
            }

            override fun onError(why: String) {
                Log.e(TAG, "decoder error: $why")
                onError?.invoke(why)
            }

            override fun onStall(restarts: Int, why: String) {
                Log.e(TAG, "decoder stall after $restarts restart(s): $why")
            }
        })
        decoder = dec
        // ★ 2026-12-04：AOA 档 Surface 常常先于本桥绑定（Activity 先 surfaceCreated、
        //   配件会话几百毫秒后才建好），那时 decoder 还是 null，bindSurface 里的
        //   decoder?.start(s) 就落空了 —— 数据/音频全通、屏幕全黑就是这个。这里补绑一次。
        surface?.let { s ->
            Log.e(TAG, "start: re-attaching existing surface ${surfaceW}x${surfaceH} to decoder")
            dec.start(s)
        }

        val stream = AvcStream { annexB, ts, chunks ->
            dec.feed(annexB)
        }
        avc = stream

        // 1.5) 音频：手机推来的 PCM 直接喂 AudioTrack。
        //      MEDIA=音乐(48k 双声道 16bit) / TTS=导航播报 / VR=语音助手，三路三种 usage。
        audios.clear()
        audios[CarlifeChannel.MEDIA] = CarlifeAudio(
            CarlifeChannel.MEDIA,
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.CONTENT_TYPE_MUSIC
        )
        audios[CarlifeChannel.TTS] = CarlifeAudio(
            CarlifeChannel.TTS,
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
            AudioAttributes.CONTENT_TYPE_SPEECH
        )
        audios[CarlifeChannel.VR] = CarlifeAudio(
            CarlifeChannel.VR,
            // 语音助手那一路：安卓 8.0 起用 USAGE_ASSISTANT，更低的版本必须退回媒体用途——
            // 移植自 OpenHC 39f0df4 的教训：USAGE_ASSISTANT 在老系统上被映射到 STREAM_SYSTEM，
            // 音量档跟系统音量走（实测 rk3399 上 5/15 档，比音乐的 11/15 小一大截）。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) AudioAttributes.USAGE_ASSISTANT
            else AudioAttributes.USAGE_MEDIA,
            AudioAttributes.CONTENT_TYPE_SPEECH
        )

        // 2) 协议层。
        val lk = CarlifePlusLink()
        link = lk
        // 手机上报音乐模块状态（0x10026 模块 3）时同步本地记忆，方控方向永远跟真值走。
        lk.onMusicStateChange = { running -> mediaPaused = !running }
        lk.setListener(object : CarlifePlusLink.Listener {
            override fun onFrame(frame: CarlifeFrame) {
                when (frame.channel) {
                    // 视频块进解码链。
                    CarlifeChannel.VIDEO ->
                        if (frame.messageId == CarlifeChannel.MSG_VIDEO_CHUNK) {
                            stream.feed(frame.body, frame.timestamp)
                        }

                    // 音频进各自的 AudioTrack（2026-12-03：这里原来只计数不播放，所以没声音）。
                    CarlifeChannel.MEDIA,
                    CarlifeChannel.TTS,
                    CarlifeChannel.VR -> audios[frame.channel]?.onFrame(
                        frame.messageId,
                        frame.body,
                        lk.sessionKey()
                    )

                    else -> Unit
                }
            }

            override fun onState(text: String, connected: Int, total: Int) {
                Log.e(TAG, "state: $text ($connected/$total)")
                onState?.invoke(text, connected, total)
                // 会话建联后蓝牙唤醒使命完成，立刻停掉假 HFP：它只做了 SLC、没有 SCO 音频能力，
                // 留着会让手机把通话音频路由给这个出不了声的免提端点 → 掉听筒/扬声器，
                // 等真车机蓝牙连上才接管（用户实测：CarLife 打电话先出手机听筒，后自动连车机蓝牙）。
                if (connected > 0 && CarLifeBtPresence.isRunning()) {
                    CarLifeBtPresence.stop()
                    Log.e(TAG, "link up: stopped BT presence (fake HFP would steal call audio)")
                }
            }

            override fun onVideoDecryptDrop() {
                // 与 stream.feed 同在 readLoop 线程，安全标记半帧重同步并关闸等下一个 IDR。
                stream.requestResync()
            }

            override fun onVideoFormatFps(fps: Int) {
                dec.setFrameRate(fps)
            }

            override fun onRoundEnd(round: Int, why: String) {
                Log.e(TAG, "round $round ended: $why — resetting decoder/stream")
                // 新一轮会话必然是新 SPS/IDR，解码器与切流器都要清状态。
                dec.resetSession()
                stream.reset()
                audios.values.forEach { it.reset() }
                onRoundEndCb?.invoke(round, why)
            }

            override fun onPeerSize(w: Int, h: Int) {
                Log.e(TAG, "peer encoder size: ${w}x$h")
            }
        })

        if (localAoa) {
            // USB AOA：AOA 泵（AOAConnectManager.SocketReadThread）已在 localhost 7240 组
            // accept，本栈只管连回环。不扫网段、不监听、不跑发现层（那些是无线用的）。
            lk.setTarget(target ?: "127.0.0.1", 3000)
            lk.setPeerMode(false)
            lk.setListenMode(false)
            // ★ 2026-12-04 五修：AOA 泵用私有端口段（默认 +10000），避开别的 CarLife 车机端 App。
            lk.setPortOffset(portOffset)
            Log.e(TAG, "AOA local pump port offset = +" + portOffset)
        } else {
            if (target != null) {
                lk.setTarget(target, 3000)
            }
            // ★ 2026-12-03：必须开 peerMode。connectAll() 里只有 peerMode=true 才会走
            //   findPeer()（LanPeers.scan 扫 /24 的 7240）去找对端；默认 false 时 host
            //   固定 127.0.0.1，只连车机自己 —— 我们的场景手机才是服务端，必须扫出去。
            lk.setPeerMode(true)
            // 把 setPeerHint 真正接上：车机连手机热点时，网关就是对端本身，
            // 探到它就直接建链，省掉 254 个地址的盲扫（热点下整轮扫描要十几秒）。
            val ctx = CarLifeContext.get()
            val hint = if (ctx != null) LanPeers.gateway(ctx) else null
            if (hint != null) {
                lk.setPeerHint(hint)
                Log.e(TAG, "peer hint = $hint (gateway of the joined Wi-Fi)")
            }
        }
        // 车机屏幕尺寸：决定 0x18007 里报给手机的编码分辨率。
        if (surfaceW > 0 && surfaceH > 0) {
            lk.setCarScreen(surfaceW, surfaceH)
        } else {
            // 2026-12-29：首页发起无线会话时投屏页还没打开、没有 Surface，之前不报尺寸，
            // 握手只能落到 EncodeSize 兜底值（16:9 1920x1080）。手机按 16:9 推流后，投屏页
            // 打开再改尺寸不会重发 0x18007 → 2340x1080 屏幕上两侧一直有黑边，直到手动断开
            // 重连才按正确比例协商。这里直接用当前显示尺寸上报，自动连接也能一次协商到位。
            val ctx = CarLifeContext.get()
            if (ctx != null) {
                val (dw, dh) = currentScreenSize(ctx)
                if (dw > 0 && dh > 0) {
                    lk.setCarScreen(dw, dh)
                    Log.e(TAG, "no surface yet: report car screen ${dw}x${dh} from display metrics")
                }
            }
        }
        // Surface 还没就绪就压住 0x18009，免得手机编码器点火后车机没地方画。
        lk.setHoldVideoAck(surface == null)

        lk.start()
        if (localAoa) {
            Log.e(TAG, "CarLife+ session started (AOA local pump mode, no discovery)")
            return
        }
        // ★ 2026-12-03：发现层。手机（车联 App）每 2 秒往 UDP 7999 发 beacon，或回 8999
        //   查询 —— 拿到 IP 就让 link 主动连它，破「acceptAll 等它连入、它等我们连出」的死锁。
        discovery?.stop()
        discovery = CarlifeDiscovery { ip, via ->
            Log.e(TAG, "discovery: phone $ip via $via")
            lk.onPhoneDiscovered(ip)
        }.also { it.start() }
        // ★ 2026-12-29：OPPO/一加 Car+ 的「自动无线连接」由经典蓝牙 HFP 连接触发
        //   （手机端 BluetoothConnectionReceiver → auto_connect_data → 拉起 CarLife+ 引擎监听 7240）。
        //   之前这里只做局域网发现、完全不动蓝牙：手机永远看不到车机，Car+ 引擎不会启动，
        //   扫 /24 自然永远是 nothing。这里补一条 HFP 免提握手，让手机自己把 7240 开起来。
        // ★ 2027-01-01：只在无线模式跑。USB AOA 会话已经建好、唤醒毫无意义，而假 HFP
        //   只做 SLC 没有 SCO，通话时手机会把话音路由给这个端点再掉回听筒（通话路由 bug）。
        if (!localAoa) {
            CarLifeBtPresence.start(CarLifeContext.get())
            Log.e(TAG, "CarLife+ session started (discovery listening on 7999/8999, BT presence on)")
        } else {
            Log.e(TAG, "CarLife+ session started (USB AOA: no BT presence — calls use real car HFP)")
        }
    }

    /**
     * USB AOA 模式入口（2026-12-03）：AOA 泵已把 USB bulk 桥到 localhost 7240 组
     * （CMD/VIDEO/MEDIA/TTS/VR/TOUCH 六通道），本方法让 CarLife+ 栈连回环建链。
     * 由 AOAHostSetup.initUsbDevice 在配件模式就绪后调用（替代老协议栈 startAllConnectSocket）。
     */
    @JvmStatic
    fun startAtLocalhost() {
        start(null, true, 0)
    }

    /**
     * USB AOA 入口（★ 2026-12-04 五修）：portOffset 必须与 AOA 泵的实际端口段一致
     * （AOAConnectManager.setPortOffset），否则会在 7240 组上连到别人的 CarLife 车机端。
     */
    @JvmStatic
    fun startAtLocalhost(portOffset: Int) {
        start(null, true, portOffset)
    }

    /** 停会话并释放解码器。 */
    @JvmStatic
    fun stop() {
        Log.e(TAG, "stop")
        try {
            CarLifeBtPresence.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "bt presence stop failed: ${t.message}")
        }
        try {
            discovery?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "discovery stop failed: ${t.message}")
        }
        discovery = null
        try {
            link?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "link stop failed: ${t.message}")
        }
        try {
            decoder?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "decoder stop failed: ${t.message}")
        }
        try {
            audios.values.forEach { it.release() }
            audios.clear()
        } catch (t: Throwable) {
            Log.w(TAG, "audio release failed: ${t.message}")
        }
        reset()
    }

    /**
     * 当前车机屏幕尺寸（按方向排好：横屏宽>高、竖屏高>宽），用于首页还没打开投屏页时
     * 也能在握手 0x18007 里报对屏幕比例（2026-12-29）。
     */
    private fun currentScreenSize(ctx: Context): Pair<Int, Int> {
        return try {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
            var w = dm.widthPixels
            var h = dm.heightPixels
            val orient = ctx.resources.configuration.orientation
            if (orient == Configuration.ORIENTATION_PORTRAIT && w > h) {
                val t = w; w = h; h = t
            } else if (orient == Configuration.ORIENTATION_LANDSCAPE && h > w) {
                val t = w; w = h; h = t
            }
            Pair(w, h)
        } catch (t: Throwable) {
            Log.w(TAG, "currentScreenSize failed: ${t.message}")
            Pair(0, 0)
        }
    }

    private fun reset() {
        link?.onMusicStateChange = null
        link = null
        avc = null
        decoder = null
        touchFailLogged = false
        mediaRetryGen++
        mediaRetryHandler.removeCallbacksAndMessages(null)
    }

    /**
     * 绑定 Surface（surfaceCreated / surfaceChanged 调）。
     * 就绪后补发被压住的 0x18009，让手机编码器点火。
     */
    /**
     * 当前会话按哪个方向协商的视频尺寸（未开始/未知返回 null）。
     * 投屏页方向变了不能只补发 0x18007（实测对端不认，流还是老尺寸），必须整段重连。
     */
    @JvmStatic
    fun negotiatedLandscape(): Boolean? {
        val lk = link ?: return null
        if (!lk.videoStarted()) return null
        val s = lk.currentEncodeSize()
        if (s[0] <= 0 || s[1] <= 0) return null
        return s[0] > s[1]
    }

    @JvmStatic
    fun bindSurface(s: Surface, w: Int, h: Int) {
        Log.e(TAG, "bindSurface ${w}x$h (was ${surfaceW}x${surfaceH})")
        // 记下旧方向：会话中途旋转时对端还按老方向编码，画面会被 View 拉伸成压扁。
        val wasLandscape = surfaceW > 0 && surfaceH > 0 && surfaceW > surfaceH
        val nowLandscape = w > 0 && h > 0 && w > h
        surface = s
        surfaceW = w
        surfaceH = h
        decoder?.start(s)
        val lk = link ?: return
        lk.setCarScreen(w, h)
        // ★ 热旋转：握手已完成但方向变了 → 补发 0x18007，让手机按新尺寸重建编码器
        //   （否则解码尺寸还是老方向，SurfaceView 拉伸 → DPI 被压扁）。
        if (lk.videoStarted() && wasLandscape != nowLandscape) {
            // 先忘掉对端自有档位，否则 setCarScreen 会优先跟随旧方向的档位，补发也白补。
            lk.relearnSize()
            val ok = lk.resendEncoderSize()
            Log.e(TAG, "orientation changed (${if (wasLandscape) "landscape" else "portrait"} -> "
                    + "${if (nowLandscape) "landscape" else "portrait"}), resendEncoderSize -> $ok")
        }
        // Surface 就绪了，把压着的 0x18009 放出去。
        lk.setHoldVideoAck(false)
        if (lk.videoAckHeld()) {
            val sent = lk.flushVideoInit("surface bound")
            Log.e(TAG, "flushVideoInit (surface bound) -> $sent")
        }
    }

    /** Surface 销毁（surfaceDestroyed 调）：解码器就地收尾，回来时重建。 */
    @JvmStatic
    fun unbindSurface() {
        Log.e(TAG, "unbindSurface")
        decoder?.onSurfaceGone()
        surface = null
        // Surface 没了，重新压住 0x18009，等下次就绪再放。
        link?.setHoldVideoAck(true)
    }

    /**
     * 触摸回传。坐标是投屏页 SurfaceView 的像素坐标，内部按视频实际尺寸换算。
     *
     * @param action [CarlifeTouch.ACTION_DOWN]/ACTION_MOVE/ACTION_UP/...
     * @param x 源控件像素 X
     * @param y 源控件像素 Y
     * @param srcW 源控件宽
     * @param srcH 源控件高
     * @return 是否发出去了
     */
    @JvmStatic
    fun sendTouch(action: Int, x: Int, y: Int, srcW: Int, srcH: Int): Boolean {
        val lk = link ?: return false
        // 目标坐标系优先用解码器报的真实视频尺寸；没报就退化到源控件尺寸（1:1）。
        val tw = if (videoW > 0) videoW else srcW
        val th = if (videoH > 0) videoH else srcH
        val cx = if (srcW > 0) (x.toLong() * tw / srcW).toInt().coerceIn(0, tw - 1) else x
        val cy = if (srcH > 0) (y.toLong() * th / srcH).toInt().coerceIn(0, th - 1) else y
        val ok = lk.sendTouch(
            CarlifeTouch.MSG_ACTION,
            CarlifeTouch.actionBody(action, cx, cy)
        )
        if (!ok && !touchFailLogged) {
            touchFailLogged = true
            Log.w(TAG, "sendTouch failed (TOUCH channel not connected), further failures silent")
        }
        return ok
    }

    /**
     * 方控播放/暂停的本地记忆（true=手机音乐已暂停）。
     * 以 [CarlifePlusLink.musicRunning]（0x10026 模块 3 上报）为准，未知时才退回本地记忆——
     * 方向永远跟手机真实状态走，避免 0x20 偶发被丢后发反方向指令（旧版“要按 3 次”的根因）。
     */
    @Volatile
    private var mediaPaused = false

    /** 播放/暂停硬键的重发代次（新按压作废旧的重发）。 */
    private var mediaRetryGen = 0
    private val mediaRetryHandler = Handler(Looper.getMainLooper())

    /** 硬按键，走 TOUCH 通道。
     *
     * ★ 2026-12-18：0x68008 的键码是 **CarLife 协议专用码**（见
     * `com.baidu.carlifevehicle.CommonParams` 244-275 行），不是 Android KeyEvent 码。
     * 官方 SDK 的 `CarlifeConfUtil.dispatchHardKeyEvent()` 发送前会做 Android→协议码映射。
     * 实车验证：SEEK_ADD/SUB=切歌、MEDIA_START/STOP=播放/暂停、SELECTOR_NEXT/PREVIOUS=焦点导航、
     * MEDIA(9)=进入键。
     */
    @JvmStatic
    fun sendHardKey(code: Int): Boolean {
        val lk = link ?: return false
        // ★ 播放/暂停切换：0x1F=播放 / 0x20=暂停（0x68008 硬键，置位语义、重发幂等）。
        //   0x18028 模块控制方案已实测否决：官方手机 App 对音乐模块有自己的恢复逻辑，
        //   暂停后 ~0.1s 被自动拉回（0x10026 上报 3=0→3=1 振荡），从第三次按压起彻底失效。
        //   方向收 0x10026 的模块 3 状态为真值，未知才退回本地记忆。
        if (code == 85 || code == 79) {
            val playing = lk.musicRunning ?: !mediaPaused
            val wantRunning = !playing
            mediaPaused = wantRunning   // 预测值，0x10026 上报后会纠正
            // ★ 直接发方向置位键：0x1F=播放 / 0x20=暂停。实测（18:49/18:50 段日志）：
            //   置位键发出后手机 5~10ms 即在 0x10026 回报状态，方向又由真值驱动永远正确；
            //   85 透传实测手机端不处理（它是 Android 键值，不在 CommonParams 协议码表里），
            //   只会白耗重发窗口——“按一下要 3 秒”的延迟元凶。偶发丢包由幂等重发兑底。
            val target = if (wantRunning) 0x1F else 0x20
            val ok = lk.sendHardKey(target)
            if (ok) scheduleMediaRetry(target, wantRunning)
            return ok
        }
        val protocolCode = toCarLifeKeyCode(code)
        if (protocolCode != code) {
            Log.i(TAG, "sendHardKey: Android keyCode=$code -> CarLife protocol code=$protocolCode")
        }
        return lk.sendHardKey(protocolCode)
    }

    /**
     * 幂等重发：300ms 后 0x10026 仍未见预期状态就重发同键（置位语义，多打不打反），
     * 最多 3 发（300ms/650ms/650ms 间隔——0x20 偶发需三发的实测经验）。新按压作废旧链。
     */
    private fun scheduleMediaRetry(target: Int, wantRunning: Boolean) {
        val gen = ++mediaRetryGen
        mediaRetryHandler.postDelayed({ resendMedia(gen, target, wantRunning, 0) }, 300L)
    }

    private fun resendMedia(gen: Int, target: Int, wantRunning: Boolean, stage: Int) {
        val lk = link ?: return
        if (gen != mediaRetryGen) return                     // 期间有新按压，本轮作废
        if (lk.musicRunning == wantRunning) return           // 手机已确认
        Log.i(TAG, "media key stage=$stage not confirmed, resend 0x" + Integer.toHexString(target))
        lk.sendHardKey(target)
        if (stage < 2) {
            mediaRetryHandler.postDelayed({ resendMedia(gen, target, wantRunning, stage + 1) }, 650L)
        }
    }

    /**
     * Android KeyEvent 码 → CarLife 协议硬按键码（CommonParams 244-275 行定义）。
     * 未映射的码原样透传（兼容按键值恰好与协议码一致的车机）。
     */
    private fun toCarLifeKeyCode(code: Int): Int = when (code) {
        87 -> 0x10       // KEYCODE_MEDIA_NEXT -> KEYCODE_SEEK_ADD（下一曲；实车验证）
        88 -> 0xF        // KEYCODE_MEDIA_PREVIOUS -> KEYCODE_SEEK_SUB（上一曲；实车验证）
        126 -> 0x1F      // KEYCODE_MEDIA_PLAY -> KEYCODE_MEDIA_START（播放）
        127 -> 0x20      // KEYCODE_MEDIA_PAUSE -> KEYCODE_MEDIA_STOP（暂停）
        86 -> 0x20       // KEYCODE_MEDIA_STOP -> 同上
        4 -> 0xE         // KEYCODE_BACK -> KEYCODE_BACK
        3 -> 1           // KEYCODE_HOME -> KEYCODE_HOME
        else -> code
    }

    /** 会话是否在跑。 */
    @JvmStatic
    fun isRunning(): Boolean = link?.isRunning() == true

    /** 握手是否完成（0x18009 已发）。 */
    @JvmStatic
    fun handshakeDone(): Boolean = link?.handshakeDone() == true

    /** 已连通道数 / 总通道（调试用）。 */
    @JvmStatic
    fun connectedCount(): Int = link?.connectedCount() ?: 0

    /** 调试摘要。 */
    @JvmStatic
    fun summary(): String = link?.summaryText() ?: "(no session)"
}
