package com.andrerinas.openheadunit.carlife

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max
import kotlin.math.min

/**
 * CarLife+ 七通道客户端：车机侧连本机 Car+ 七个端口取 H.264 / PCM，不 hook、不 root。
 * CMD 由手机侧发 0x100xx 请求、车机侧回 0x180xx；[FirstFrame] 控制首帧策略。
 */
class CarlifePlusLink {

    interface Listener {
        fun onFrame(frame: CarlifeFrame)

        fun onState(text: String, connected: Int, total: Int)

        /**
         * 一轮会话结束、即将重连时回调；解码器需重置流状态（新 SPS/IDR）。
         * @param round 结束的是第几轮（从 1 开始）
         * @param why 结束原因
         */
        fun onRoundEnd(round: Int, why: String) {
        }

        /**
         * 端口长时间没人监听时回调，由界面层拉起 Car+ 重新绑定端口。
         * @param round 第几轮
         * @param attempt 已重试次数（约每次 800ms）
         */
        fun onNeedCarPlus(round: Int, attempt: Int) {
        }

        /** 发现对端有自己的分辨率档位；界面层应持久化，下次先装回（[setPeerProfile]）以免弹确认框。 */
        fun onPeerProfile(w: Int, h: Int) {
        }

        /** 记下对端编码尺寸（仅供菜单显示），不改变跟随策略。 */
        fun onPeerSize(w: Int, h: Int) {
        }

        /** 视频块 AES 解密失败被丢弃：通知下游丢半帧并关闸等下一个 IDR，绝不把密文喂解码器。 */
        fun onVideoDecryptDrop() {
        }

        /** 0x10008 回报的协商帧率（供解码器 PTS 步长跟随）。 */
        fun onVideoFormatFps(fps: Int) {
        }
    }

    /** 连上之后我们做什么。 */
    enum class FirstFrame(@JvmField val label: String) {
        /** 连上七通道后发 0x18001，之后按对端请求事件驱动应答。 */
        HANDSHAKE("handshake"),

        /** 一个字节都不发，纯监听（对照用：能证明「不发 0x18001 对端就永远不开口」）。 */
        LISTEN("listen");

        fun next(): FirstFrame {
            val v = entries
            return v[(ordinal + 1) % v.size]
        }
    }


    private val sockets = ConcurrentHashMap<CarlifeChannel, Socket>()

    /** 每通道一个发送端：专用写线程 + 队列，避免主线程写 socket。 */
    private val sinks = ConcurrentHashMap<CarlifeChannel, Sink>()
    private val readers = ConcurrentHashMap<CarlifeChannel, Thread>()
    private val rxBytes = ConcurrentHashMap<CarlifeChannel, AtomicLong>()
    private val firstRxAt = ConcurrentHashMap<CarlifeChannel, Long>()
    private val connectedAt = ConcurrentHashMap<CarlifeChannel, Long>()

    /** 每通道出现过的 messageId 集合 —— 「谁在说话」最直接的证据。 */
    private val seenIds = ConcurrentHashMap<CarlifeChannel, MutableSet<Int>>()

    @Volatile
    private var running = false

    /** 主动断开中：读线程继续读完对端剩余字节与 FIN，之后才关 socket。 */
    @Volatile
    private var draining = false

    /** 轮内收尾中：此时读线程的异常是预期内的，不打错误日志。 */
    @Volatile
    private var closingRound = false

    /** 本轮有几条通道看到了对端关连接（EOF）。断开日志用它证明「对面也走了」。 */
    private val peerEof = AtomicInteger()

    @Volatile
    private var listener: Listener? = null

    @Volatile
    private var host = "127.0.0.1"

    /**
     * 本地端口基址偏移（★ 2026-12-04 五修）：USB AOA 模式下泵要 bind 一整套 7240 组端口，
     * 而车机上可能同时装着别的 CarLife 车机端 App（如百度 CarLife 车机版
     * com.baidu.carlifevehicle），它会先占住 7240/8240/… —— 我们 bind 失败之后，连回环
     * 反而连到了**别人的泵**：手机数据被别人读走，我们这边 outTotal 恒 0、六通道全 0 字节。
     * AOA 档统一用 +10000（17240 组），彻底避开任何外部 CarLife 车机端 App。
     */
    @Volatile
    private var portOffset = 0

    /** AOA 泵端口偏移，必须在 [start] 之前设置。 */
    fun setPortOffset(offset: Int) {
        portOffset = offset
    }

    /** 通道实际端口 = 协议端口 + 本机偏移。 */
    private fun portOf(ch: CarlifeChannel): Int = ch.port + portOffset

    /**
     * 对端模式：连另一台开着车联的设备（MD 侧监听，我们作为 HU 侧去连 7240/8240/…）。
     * 一轮就是找到开端口的那头并连上；找不到隔 2 秒再找；本机自己也可作为对端。
     */
    @Volatile
    private var peerMode = false

    /** 监听模式：车机 bind 7240 等手机连入（见 [setListenMode]）。 */
    private var listenMode = true

    /** 对端模式优先尝试的地址（一般是当前网络网关，连热点时即对端）。 */
    @Volatile
    private var peerHint: String? = null

    /**
     * r4：常见手机热点网关地址。车机连手机热点时网关就是对端，但个别 ROM 的
     * LinkProperties 会给出 0.0.0.0 让 [LanPeers.gateway] 拿不到值，
     * 这时按这张表直接敲一遍，比盲扫 254 个地址快得多也更稳。
     */
    private val COMMON_HOTSPOT_GATEWAYS = listOf(
        "192.168.43.1",   // 多数安卓热点（含 ColorOS/ColorOS 系）
        "172.20.10.1",    // iPhone 个人热点
        "192.168.137.1",  // Windows 热点
        "192.168.0.1",    // 通用路由器/部分定制 ROM
    )

    /** 已经确定的对端地址；找到一次就一直用它，直到成功建成链。 */
    @Volatile
    private var peerHost: String? = null

    /**
     * 发现层（UDP 7999 beacon / UDP 8999 查询）拿到的手机 IP。
     * 非空时 acceptAll 立刻让位、走主动连它 —— 解「两边互相等」的死锁：
     * carone 型手机开了 7240 等我们连出去，而 acceptAll 在等它连进来。
     */
    @Volatile
    var discoveredHost: String? = null
        private set

    /** 发现层回调：拿到手机 IP 就钉住它并唤醒会话去主动连。 */
    fun onPhoneDiscovered(ip: String) {
        if (ip.isEmpty() || !running) {
            return
        }
        if (discoveredHost != ip) {
            discoveredHost = ip
            peerHost = ip
            CpLog.e("CarLife+", "phone discovered via UDP: $ip — switching to active connect", null)
        }
        notifyState("发现手机 $ip，正在连接…", 0, CHANNEL_COUNT)
    }

    @Volatile
    private var connectTimeoutMs = 800

    /** 出现过「帧读到一半就断」的通道次数（会话汇总里能看到）。 */
    private val desyncs = AtomicInteger()

    @Volatile
    private var firstFrame = FirstFrame.HANDSHAKE

    /** 最多跑几轮；`<= 0` 表示不限（默认）。按「有没有字节」判活，会话真结束才自动重连。 */
    @Volatile
    private var sessionRounds = 0

    /** CMD 端口的等待次数，`<= 0` 表示一直等（调试器用）。 */
    @Volatile
    private var maxCmdAttempts = 20

    /** 会话代次：重连时 +1。旧线程必须靠它认出「我已经过期了」，不能去改新一轮的 running。 */
    @Volatile
    private var epoch = 0

    /** 会话轮次号：异步的序列/试探线程必须校验它，避免往上一轮已关闭的 socket 灌包。 */
    @Volatile
    private var currentSession = 0

    /** 握手用的临时 RSA 密钥对（0x1806a 请求到来时才生成）。 */
    @Volatile
    private var rsa: RsaKey? = null

    /** 0x18048 的 `"2.0;<32hex>"`，对端拿它验 0x10049 的证明。 */
    @Volatile
    private var mdVersion: String? = null

    /** 上次 0x10026 里对端说没开的模块号（空 = 都开着）。 */
    private var mdOffIds: List<Int> = emptyList()

    /** 音乐模块（3）的最新状态：true=RUNNING（播放中），false=IDLE（暂停）。null=对端尚未上报。 */
    @Volatile
    var musicRunning: Boolean? = null
        private set

    /** 0x10026 上报模块 3 状态变化时回调（bridge 同步方控方向用）。 */
    @Volatile
    var onMusicStateChange: ((Boolean) -> Unit)? = null

    /** 是否收到过手机证明（0x10049），供 MD 阶段看门狗判断。 */
    @Volatile
    private var proofSeen = false

    /** 从 0x1006c 解出来的内容密钥；为 null 表示走明文。 */
    @Volatile
    private var aesKey: ByteArray? = null

    /** 是否已进入加密通道（0x1006e 之后）。 */
    @Volatile
    private var encrypted = false

    /** 触摸报文固定发密文；改明文会让触控整块失效。 */
    @Volatile
    private var touchEncrypt = true

    /** 0x18007 第 9 位固定关闭；打开会改变输入坐标系，导致触控失效。 */
    @Volatile
    private var needAdapterScreen = false

    /** 是否已收到 VIDEO_INIT_DONE（握手完成标志）。 */
    @Volatile
    private var handshakeDone = false

    /** 0x18007（视频格式）是否已发出；关内容加密时对端不会发 0x1006e，改由 0x1004b 兜底触发。 */
    @Volatile
    private var videoFormatSent = false

    /**
     * 是否压住 0x18009 不发：Surface 未就绪时先存 0x10008，等画面就绪再 ACK，
     * 避免第一个 IDR 落到空 Surface 上；6 秒兜底。
     */
    @Volatile
    private var holdVideoAck = false

    /** 已收到 0x10008 但还没 ACK。 */
    @Volatile
    private var videoInitPending = false

    /** 0x10008 里报的 {宽, 高, 帧率}，供界面显示。 */
    @Volatile
    private var videoFormat: IntArray? = null

    /**
     * 写入 0x18007 的编码分辨率（宽, 高），按偶数对齐；无屏幕尺寸时用 [EncodeSize] 兜底值。
     * 对端有自己的档位时改报它的值。
     */
    @Volatile
    private var encodeSize = intArrayOf(EncodeSize.FALLBACK_W, EncodeSize.FALLBACK_H)

    /** [setCarScreen] 收到的原始屏幕尺寸（宽, 高，已按方向排好），换算前的值。 */
    @Volatile
    private var screenSize = intArrayOf(0, 0)

    /** 已选的画面尺寸档（[EncodeSize.SIZE_UNSET] = 按对端推断）。 */
    @Volatile
    private var sizePref = EncodeSize.SIZE_UNSET


    /** 对端自己选的分辨率档位（手动档），握手时直接报它以免反复弹确认框。 */
    @Volatile
    private var peerOwnFormat: IntArray? = null

    /** 上一次「只记下来、不跟随」的那一对尺寸（去重日志与回调，别每帧刷）。 */
    private var peerSeenW = 0
    private var peerSeenH = 0


    /** VIDEO 通道加密状态：0 未判定 / 1 密文 / 2 明文；以起始码判定后锁定。 */
    @Volatile
    private var videoCrypto = 0

    /** 0x18007 声明的期望帧率（默认 30，设置项可改）；握手时读取。 */
    @Volatile
    var videoFps: Int = VIDEO_FPS
        set(value) { field = if (value in 10..120) value else VIDEO_FPS }

    /** 加密视频的 padding 锁定：0=未锁定（探测期），1=PKCS5，2=NoPadding；锁定后每块只解一次。 */
    @Volatile
    private var videoPadMode = 0

    private val videoDecryptFails = java.util.concurrent.atomic.AtomicLong()

    /** 密文解不开的次数，只吼前几次，免得刷屏。 */
    private var videoCryptoMiss = 0

    private val videoBytes = AtomicLong()
    private val videoChunks = AtomicLong()
    private val audioPackets = AtomicLong()
    private val otherFrames = AtomicLong()
    private val totalRx = AtomicLong()

    fun setListener(l: Listener?) {
        listener = l
    }

    fun setTarget(host: String?, timeoutMs: Int) {
        if (host != null && host.isNotEmpty()) {
            this.host = host
        }
        if (timeoutMs > 0) {
            this.connectTimeoutMs = timeoutMs
        }
    }

    fun setFirstFrame(m: FirstFrame?) {
        if (m != null) {
            firstFrame = m
        }
    }

    /** 切换连接模式。下一轮建链生效 —— 正在跑的会话不会被这一下打断。 */
    fun setPeerMode(v: Boolean) {
        peerMode = v
        if (!v) {
            peerHost = null
        }
    }

    /**
     * ★ 2026-12-03 监听模式（MD-Lib 行为）：CarLife 有两种连接方向，
     *   1. carone 模式：手机 App 监听 7240，车机扫网段主动连过去。
     *   2. MD-Lib 模式：车机监听 7240，手机 App 主动连过来（connect(ip, 7240)）。
     *   实测某手机端 App 从来不自己开 7240（扫网段永远 "nothing"），却会在
     *   "车机监听 7240" 时主动连入并弹连接界面 —— 缺的就是这一档。
     *   开启后 connectAll 先 accept 等手机连，超时再 fallback 到主动扫。
     */
    fun setListenMode(v: Boolean) {
        listenMode = v
    }

    /** 对端模式下的第一条线索（一般是当前网络的网关），每轮会先探它。 */
    fun setPeerHint(h: String?) {
        peerHint = h
        if (h == null) {
            peerHost = null
        }
    }

    /**
     * 设置车机屏幕尺寸；只影响下一次握手的 0x18007，不补发（重发会重置对端编码器）。
     * 尺寸按偶数对齐，缩放档压长边到 1920；对端有自己的档位时改报它。
     */
    /** 会话中途补发 0x18007，让对端按新尺寸重建编码器；对端不理时由调用方兜底重连。 */
    fun resendEncoderSize(): Boolean {
        if (sockets.isEmpty()) {
            return false
        }
        val size = encodeSize
        if (size[0] <= 0 || size[1] <= 0) {
            return false
        }
        val fmt = Pb.videoEncoderInit(size[0], size[1], videoFps, needAdapterScreen)
        CpLog.i("CMD", "Resending 0x18007 mid-session: " + size[0] + "x" + size[1]
                + " (the peer rebuilds its encoder, the stream restarts with a new SPS)")
        reply(MSG_ENCRYPT_READY, fmt, "resend video format " + size[0] + "x" + size[1])
        return true
    }

    /** 当前协商出的编码尺寸（握手/补发时定的那个；用于判断方向是否变了）。 */
    fun currentEncodeSize(): IntArray = encodeSize.copyOf()

    fun setCarScreen(w: Int, h: Int) {
        screenSize = intArrayOf(w, h)
        val want = requestedSize()
        val cap = capLongEdge()
        val remembered = peerOwnFormat
        // 方向相反的 remembered 档位直接丢弃，按已选档位谈。
        val contradictory = remembered != null && w > 0 && h > 0 &&
                (EncodeSize.isLandscape(remembered[0], remembered[1]) !=
                        EncodeSize.isLandscape(w, h))
        if (contradictory) {
            peerOwnFormat = null
            CpLog.w("CMD", "Dropping the remembered peer profile " + remembered!![0] + "x"
                    + remembered[1] + ": other orientation than the requested "
                    + want[0] + "x" + want[1] + ", the user's size mode wins")
            try {
                listener?.onPeerProfile(0, 0)
            } catch (t: Throwable) {
                CpLog.w("CMD", "onPeerProfile(clear) callback threw (ignored)")
            }
        }
        val own = if (contradictory) null else remembered
        var size = if (own != null) intArrayOf(own[0], own[1]) else want
        // 车机硬解能力预检：画布超 AVC 硬解帧上限（如 1920×1200=9000 宏块 > Level ≤4.1 的 8192；
        // 1080p=8160 刚好过）时 configure 过但永远不吐帧 → 黑屏死路（16:10 车机用户实测）。
        // 超限就回落 1920×1080（16:9，letterbox 显示）；连 1080 都不支持（罕见）保持旧行为。
        if ((size[0] > 1920 || size[1] > 1080)
                && !DecoderCaps.avcDecodable(size[0], size[1])
                && DecoderCaps.avcDecodable(1920, 1080)) {
            CpLog.w("CMD", "canvas " + size[0] + "x" + size[1]
                    + " exceeds hardware AVC decoder caps -> reporting 1920x1080 instead")
            size = intArrayOf(1920, 1080)
        }
        val before = encodeSize
        encodeSize = size
        val aspect = if (w > 0 && h > 0) {
            val ls = EncodeSize.longShort(w, h)
            String.format(java.util.Locale.ROOT, "%.2f", ls[0].toDouble() / ls[1])
        } else {
            "?"
        }
        val adjusted = w > 0 && h > 0 && (size[0] != w || size[1] != h)
        val scaled = cap > 0 && w > 0 && h > 0 && maxOf(w, h) > cap
        CpLog.i("CMD", "Encoder size for 0x18007: screen " + w + "x" + h + " (aspect " + aspect
                + (if (w > 0 && h > 0 && EncodeSize.isLandscape(w, h)) ", landscape"
                   else if (w > 0 && h > 0) ", portrait" else "")
                + ") -> " + EncodeSize.label(size[0], size[1])
                + (if (own != null) " [peer-own profile]"
                   else if (w <= 0 || h <= 0) " [fallback]"
                   else if (scaled) " [scaled to " + cap + "]"
                   else if (adjusted) " [even-aligned]" else " [native]")
                + (if (own != null && w > 0 && h > 0
                        && EncodeSize.isLandscape(own[0], own[1]) != EncodeSize.isLandscape(w, h))
                    " [peer profile is " + EncodeSize.label(own[0], own[1])
                            + ", other orientation than the setting]" else "")
                + (if (before[0] != size[0] || before[1] != size[1])
                    " [was " + before[0] + "x" + before[1] + "]" else ""))
    }

    /** 忘掉对端自有档位，下次握手重新按屏幕尺寸试探；换方向或长按「重连」时调用。 */
    fun relearnSize() {
        val was = peerOwnFormat
        peerOwnFormat = null
        if (was != null) {
            CpLog.i("CMD", "Re-probing the encoder size: forgetting the peer's own profile "
                    + was[0] + "x" + was[1] + ", the next handshake asks for the screen again")
        }
        // w=0 只表示停止跟随；持久化的那份可能与内存不一致，必须通知界面层清掉。
        try {
            listener?.onPeerProfile(0, 0)
        } catch (t: Throwable) {
            CpLog.w("CMD", "onPeerProfile(clear) callback threw (ignored)")
        }
        val s = screenSize
        if (s[0] > 0 && s[1] > 0) {
            setCarScreen(s[0], s[1])
        }
    }

    /** 由解码侧告知 SPS 里对端实际编码的尺寸；与请求不一致时记为对端档位，下轮跟随。 */
    fun notePeerSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) {
            return
        }
        // 基准是实际请求的尺寸（可能已缩放），不是裸屏幕尺寸。
        val want = requestedSize()
        val own = peerOwnFormat
        if (w == want[0] && h == want[1]) {
            // 对端照我们的请求编 → 它是「默认档位」，别留旧记忆
            if (own != null) {
                CpLog.i("CMD", "Peer now encodes our requested " + w + "x" + h
                        + ": dropping the remembered peer profile "
                        + "(and the saved copy, otherwise the next cold start asks for it again)")
                peerOwnFormat = null
                try {
                    listener?.onPeerProfile(0, 0)
                } catch (t: Throwable) {
                    CpLog.w("CMD", "onPeerProfile(clear) callback threw (ignored)")
                }
            }
            return
        }
        // 方向相反的档位只记下来给菜单，不接管。
        if (want[0] > 0 && want[1] > 0
                && EncodeSize.isLandscape(w, h) != EncodeSize.isLandscape(want[0], want[1])) {
            if (peerSeenW != w || peerSeenH != h) {
                peerSeenW = w
                peerSeenH = h
                CpLog.w("CMD", "Peer encodes " + w + "x" + h + " while we asked "
                        + want[0] + "x" + want[1] + " - other orientation, remembering it for the "
                        + "menu only (not following it)")
                try {
                    listener?.onPeerSize(w, h)
                } catch (t: Throwable) {
                    CpLog.w("CMD", "onPeerSize callback threw (ignored)")
                }
            }
            return
        }
        // 已经在跟随：学到新的就更新成新的
        if (own != null) {
            if (own[0] == w && own[1] == h) {
                return
            }
            peerOwnFormat = intArrayOf(w, h)
            CpLog.i("CMD", "Peer encodes " + w + "x" + h + " while we asked "
                    + want[0] + "x" + want[1] + " - following the new profile")
            try {
                listener?.onPeerProfile(w, h)
            } catch (t: Throwable) {
                CpLog.w("CMD", "onPeerProfile callback threw (ignored): " + t.javaClass.simpleName)
            }
            return
        }
        // 没在跟随时学到的尺寸只记下来给菜单，不改已选档位。
        if (peerSeenW != w || peerSeenH != h) {
            peerSeenW = w
            peerSeenH = h
            CpLog.i("CMD", "Peer encodes " + w + "x" + h + " while we asked "
                    + want[0] + "x" + want[1] + " - remembering it for the menu, "
                    + "the user's size mode stays in charge")
            try {
                listener?.onPeerSize(w, h)
            } catch (t: Throwable) {
                CpLog.w("CMD", "onPeerSize callback threw (ignored)")
            }
        }
    }

    /** 装入上次持久化的对端档位，下次握手直接报它，避免重连时再弹确认框。 */
    fun setPeerProfile(w: Int, h: Int) {
        if (w <= 0 || h <= 0) {
            return
        }
        peerOwnFormat = intArrayOf(w, h)
        CpLog.i("CMD", "Remembered peer profile " + w + "x" + h + " from the last run: "
                + "0x18007 will ask for it instead of the screen, so Car+ does not ask again")
        val s = screenSize
        if (s[0] > 0 && s[1] > 0) {
            setCarScreen(s[0], s[1])
        } else {
            // 屏幕尺寸还没设：直接把档位当本次报出的值，不留在 1920×1080 兜底。
            encodeSize = intArrayOf(w, h)
        }
    }

    /** 当前记住的对端档位；没有返回 `{0,0}`。返回副本，外部改动不影响内部。 */
    fun peerProfile(): IntArray {
        val own = peerOwnFormat ?: return intArrayOf(0, 0)
        return intArrayOf(own[0], own[1])
    }

    /** 当前要声明的编码分辨率（宽, 高）。 */
    fun encodeSize(): IntArray = encodeSize

    /** 投屏画面尺寸档：屏幕原生 / 缩放（默认，长边 1920）。 */
    fun sizeMode(): Int {
        val p = sizePref
        return if (p == EncodeSize.SIZE_SCREEN || p == EncodeSize.SIZE_SCALED) p
        else defaultSizeMode()
    }

    /**
     * 改投屏画面尺寸档，只影响下一次握手（0x18007 不补发）。
     * @param mode [EncodeSize.SIZE_SCREEN] / [SIZE_SCALED] / [SIZE_UNSET]（回默认缩放）
     */
    fun setSizeMode(mode: Int) {
        val nv = if (mode == EncodeSize.SIZE_SCREEN || mode == EncodeSize.SIZE_SCALED) mode
        else EncodeSize.SIZE_UNSET
        if (nv == sizePref) {
            return
        }
        val before = sizeMode()
        sizePref = nv
        if (before != sizeMode()) {
            applyEncodeSize("size mode -> " + sizeModeName(sizeMode()))
        }
    }

    /** 没选过时的默认档：缩放分辨率。 */
    private fun defaultSizeMode(): Int = EncodeSize.SIZE_SCALED

    /** 这一档要不要封长边；0 = 不封。 */
    private fun capLongEdge(): Int =
        if (sizeMode() == EncodeSize.SIZE_SCALED) EncodeSize.SCALE_LONG_EDGE else 0

    /** 日志用：`screen` / `scaled-1920` / `auto(screen)` 之类，一句话能看出为什么是这个值。 */
    private fun sizeModeName(mode: Int): String {
        val tail = if (sizePref == EncodeSize.SIZE_UNSET) ", inferred" else ""
        return (if (mode == EncodeSize.SIZE_SCALED)
            "scaled to " + EncodeSize.SCALE_LONG_EDGE else "screen size") + tail
    }

    /** 屏幕尺寸、尺寸档或对端变了：按当前设置重算一次要报的尺寸（不补发 0x18007）。 */
    private fun applyEncodeSize(reason: String) {
        val sc = screenSize
        if (sc[0] <= 0 || sc[1] <= 0) {
            return
        }
        val next = peerOwnFormat?.let { intArrayOf(it[0], it[1]) } ?: requestedSize()
        // 结果没变就别再走一遍 setCarScreen：那会重复打一条完整日志，看起来像换了尺寸
        if (next[0] == encodeSize[0] && next[1] == encodeSize[1]) {
            return
        }
        CpLog.i("CMD", "Re-deriving the encoder size ($reason)")
        setCarScreen(sc[0], sc[1])
    }

    /** 我们自己想报的尺寸（屏幕原生或缩放），判断对端是否改尺寸的基准，尚未考虑对端档位。 */
    private fun requestedSize(): IntArray {
        val sc = screenSize
        if (sc[0] <= 0 || sc[1] <= 0) {
            return intArrayOf(EncodeSize.FALLBACK_W, EncodeSize.FALLBACK_H)
        }
        val cap = capLongEdge()
        return if (cap > 0) {
            EncodeSize.scaleToLongEdge(sc[0], sc[1], cap)
        } else {
            EncodeSize.snap(sc[0], sc[1])
        }
    }

    /** @param n 等待 CMD 端口的次数；`<= 0` 表示一直等（独立调试器用这个）。 */
    fun setMaxCmdAttempts(n: Int) {
        maxCmdAttempts = n
    }

    /** 回 0x18028 把 0x10026 里对端说没开的模块置 1；只在前台补一次。 */
    fun askMdModulesOn(reason: String) {
        if (!handshakeDone) {
            return
        }
        val off = mdOffIds
        if (off.isEmpty()) {
            return
        }
        mdOffIds = emptyList()
        try {
            reply(
                MSG_MODULE_OPEN, Pb.moduleControl(off),
                "module control: turn on " + off + " (" + reason + ")"
            )
        } catch (t: Throwable) {
            CpLog.w("CMD", "0x18028 failed (" + reason + "): " + t.message)
        }
    }

    fun setHoldVideoAck(hold: Boolean) {
        holdVideoAck = hold
        if (!hold) {
            flushVideoInit("surface ready")
        }
    }

    /** 是否已经 ACK 过 VIDEO_INIT_DONE。 */
    fun videoStarted(): Boolean = handshakeDone

    /** 是否正压着 0x18009 等画面就绪。 */
    fun videoAckHeld(): Boolean = videoInitPending

    /** 对端在 0x10008 里报的视频格式 {宽, 高, 帧率}，没收到返回 null。 */
    fun videoFormat(): IntArray? = videoFormat

    fun firstFrame(): FirstFrame = firstFrame

    fun isRunning(): Boolean = running

    fun connectedCount(): Int = sockets.size

    /** 当前连上的对端是否本机（回环）；只有连另一台设备时才由我们解码播放音频。 */
    fun peerIsLocal(): Boolean {
        for (s in sockets.values) {
            try {
                if (!s.isClosed) {
                    return s.inetAddress.isLoopbackAddress
                }
            } catch (ignored: Throwable) {
            }
        }
        return true
    }

    fun videoBytes(): Long = videoBytes.get()

    fun videoChunks(): Long = videoChunks.get()

    fun audioPackets(): Long = audioPackets.get()

    fun otherFrames(): Long = otherFrames.get()

    fun totalRx(): Long = totalRx.get()

    /** 该通道收到的原始字节数。 */
    fun rxOf(ch: CarlifeChannel): Long = rxBytes[ch]?.get() ?: 0

    /** 是否任何一个通道收到过字节。 */
    fun anyRx(): Boolean = totalRx.get() > 0

    /** 指定通道是否收到过字节（判断「谁在说话」必须按通道看，不能全局看）。 */
    fun anyRx(ch: CarlifeChannel): Boolean = rxOf(ch) > 0

    /** 异步建立会话；结果通过 [Listener.onState] 汇报。 */
    fun start() {
        if (running) {
            return
        }
        running = true
        val e = ++epoch
        draining = false
        peerEof.set(0)
        resetRoundState()
        val t = Thread({ sessionLoop(e) }, "carlife-plus-session")
        t.isDaemon = true
        t.start()
    }

    /** 清掉一轮会话的全部状态；每轮都要做，否则第二轮的 CMD 帧会被整段跳过。 */
    private fun resetRoundState() {
        rsa = null
        aesKey = null
        encrypted = false
        handshakeDone = false
        videoFormatSent = false
        proofSeen = false
        mdVersion = null
        videoInitPending = false
        videoFormat = null
        // 每轮重测视频加密/padding：上一轮若锁定明文(2)或某种 padding，带到下一轮会造成整屏花屏。
        videoCrypto = 0
        videoPadMode = 0
        videoCryptoMiss = 0
        seenIds.clear()
        firstRxAt.clear()
        connectedAt.clear()
    }

    private fun sessionLoop(e: Int) {
        var round = 0
        var quickDeaths = 0
        val total = CHANNEL_COUNT
        try {
            while (running && e == epoch && (sessionRounds <= 0 || round < sessionRounds)) {
                round++
                resetRoundState()
                val t0 = System.currentTimeMillis()
                val ok = connectAll(round)
                if (!ok) {
                    if (!running || e != epoch) {
                        break
                    }
                    // 连不上不等于会话结束：退避后继续等，别把链路关掉。
                    val wait = backoffMs(round)
                    CpLog.i("CarLife+", "Round $round could not be established, retrying in "
                            + wait + "ms (waiting for the user to tap CONNECT in Car+)")
                    sleep(wait)
                    continue
                }
                val why = watch(e)
                if (!running || e != epoch) {
                    break
                }
                val lived = System.currentTimeMillis() - t0
                CpLog.w("CarLife+", "Round " + round + " ended after " + (lived / 1000)
                        + "s ($why) | " + summary())
                try {
                    listener?.onRoundEnd(round, why)
                } catch (t: Throwable) {
                    CpLog.e("CarLife+", "onRoundEnd callback threw (ignored)", t)
                }
                closeRound(why)
                // ★ 2026-12-04：USB AOA 重枚举时常见「连上 0.3s、一字节没收到、对端全关」。
                //   那不是 Car+ 拒绝重复建链，而是配件会话重来；计进 quickDeaths 会让
                //   刚插上线的 3 轮空转后永久停在「自动重连已停止」。这类空转只退避重试。
                val noByteFlap = lived < 1500 && firstRxAt.isEmpty()
                if (noByteFlap) {
                    CpLog.i("CarLife+", "Round " + round + " died in " + lived
                            + "ms with 0 bytes - USB re-enumeration flap, not a Car+ rejection")
                } else if (lived < QUICK_DEATH_MS) {
                    quickDeaths++
                } else {
                    quickDeaths = 0
                }
                if (sessionRounds > 0 && round >= sessionRounds) {
                    break
                }
                if (quickDeaths >= QUICK_DEATH_MAX) {
                    CpLog.w("CarLife+", "$quickDeaths rounds in a row died within "
                            + (QUICK_DEATH_MS / 1000) + "s: Car+ is most likely rejecting a "
                            + "duplicate session, so auto-reconnect stops here. Check that no "
                            + "stale session is left in Car+, then press RECONNECT")
                    notifyState(
                        "自动重连已停止（车联 App 拒绝重复建链）——请在其界面点击「断开」，再点击「重连」",
                        0, total
                    )
                    break
                }
                val wait = backoffMs(round)
                notifyState(
                    "会话结束，" + (wait / 1000) + " 秒后自动重连（第 " + (round + 1) + " 轮）",
                    0, total
                )
                CpLog.i("CarLife+", "Auto-reconnect in " + wait + "ms (round " + (round + 1) + ")")
                sleep(wait)
            }
        } catch (t: Throwable) {
            // 独立线程：异常必须兜住，不能以闪退收场。
            CpLog.e("CarLife+", "Session thread exited unexpectedly (open channels are kept)", t)
            notifyState("建链线程异常：" + t.javaClass.simpleName, connectedCount(), CHANNEL_COUNT)
        } finally {
            // 只有当前代次的线程才有资格收尾，旧线程不能改新会话的 running。
            if (e == epoch) {
                running = false
                CpLog.i("CarLife+", "All sessions finished: " + summary())
                if (sessionRounds > 0 && round >= sessionRounds) {
                    CpLog.i("CarLife+", "Stopped after the " + sessionRounds
                            + "-round limit. To try again press RECONNECT")
                }
            }
        }
    }

    /** 重连退避：第 1 轮 1.5 秒，之后 3 秒，再往后 5 秒封顶。 */
    private fun backoffMs(round: Int): Long {
        if (round <= 1) {
            return 1500
        }
        return if (round == 2) 3000 else 5000
    }

    /** 会话汇总（调试器关掉时打一行就够看清这轮到底取到了什么）。 */
    fun summaryText(): String = summary()

    private fun summary(): String {
        val sb = StringBuilder()
        sb.append("RX total ").append(totalRx.get()).append("B")
        for (ch in CarlifeChannel.entries) {
            val n = rxOf(ch)
            if (n > 0) {
                sb.append(" | ").append(ch).append('=').append(n)
                val ids = seenIds[ch]
                if (ids != null && ids.isNotEmpty()) {
                    sb.append('(')
                    var first = true
                    for (id in ids) {
                        if (!first) {
                            sb.append(',')
                        }
                        sb.append("0x").append(Integer.toHexString(id))
                        first = false
                    }
                    sb.append(')')
                }
            }
        }
        sb.append(" | videoChunks=").append(videoChunks.get())
            .append(" audio=").append(audioPackets.get())
            .append(" other=").append(otherFrames.get())
        if (desyncs.get() > 0) {
            sb.append(" | desyncs=").append(desyncs.get()).append(" (channel closed)")
        }
        return sb.toString()
    }

    /**
     * 对端模式下找这一遍该连谁：先试已知地址，再探本机回环和网关，最后扫网段。
     * 命中一次就记住；网段里真有另一台时连它，否则连本机自己。
     * @param scan 第几遍（只用于日志）
     * @return 要连的地址；没找到返回 null
     */
    private fun findPeer(scan: Int): String? {
        val cmdPort = portOf(CarlifeChannel.CMD)
        val known = peerHost
        if (known != null) {
            if (LanPeers.open(known, cmdPort)) {
                return known
            }
            CpLog.i("CarLife+", "Peer mode: " + known + " stopped answering on " + cmdPort
                    + ", looking again (scan " + scan + ")")
            peerHost = null
        }
        // 本机自己：Car+ 的七条端口就在这台设备上。先探回环，扫网段时问不到它。
        val selfOpen = LanPeers.open(PeerPick.SELF, cmdPort)
        if (selfOpen && scan == 1) {
            CpLog.i("CarLife+", "Peer mode: this device itself listens on " + cmdPort
                    + " (Car+ is running here), so " + PeerPick.SELF + " is a candidate too")
        }
        val hint = peerHint
        // ★ r4：「车机连手机热点」这条拓扑下，手机就是网关，探到它就直接建链，
        //   不用扫 254 个地址。但热点刚连上时网关常有一两秒没通（DHCP 收尾、
        //   手机端 7240 还没监听），单次探测会把最好的线索误杀 → 这里连探 3 轮。
        val localIps = LanPeers.localV4().mapNotNull { it.hostAddress }
        if (scan == 1) {
            CpLog.i("CarLife+", "Peer mode: local=" + localIps + " gateway=" + hint
                    + " cmdPort=" + cmdPort)
        }
        val tries = ArrayList<String>()
        if (hint != null) {
            tries.add(hint)
        }
        // 网关读不到（个别 ROM 只给 0.0.0.0）时，直接试常见热点网关地址：
        // 安卓 192.168.43.1 / iPhone 172.20.10.1 / 老安卓 192.168.137.1 / 通用 192.168.0.1。
        for (g in COMMON_HOTSPOT_GATEWAYS) {
            if (g != hint) {
                tries.add(g)
            }
        }
        for (i in tries.indices) {
            val host = tries[i]
            val isGateway = host == hint
            val attempts = if (isGateway) 3 else 1
            if (isGateway) {
                notifyState("正在探测 " + host + "…", 0, CHANNEL_COUNT)
            }
            for (attempt in 1..attempts) {
                if (!running) {
                    return null
                }
                if (LanPeers.open(host, cmdPort)) {
                    CpLog.i("CarLife+", "Peer mode: " + (if (isGateway) "the gateway " else "")
                            + host + " has " + cmdPort + " open, using it as the peer")
                    peerHost = host
                    return host
                }
                if (attempt < attempts) {
                    CpLog.i("CarLife+", "Peer mode: gateway " + host + " silent on " + cmdPort
                            + " (attempt " + attempt + "/" + attempts + "), retrying")
                    try {
                        Thread.sleep(400L)
                    } catch (ignored: InterruptedException) {
                        return null
                    }
                }
            }
            if (isGateway) {
                CpLog.i("CarLife+", "Peer mode: the gateway " + host + " does not answer on "
                        + cmdPort + ", scanning the local /24 instead")
            }
        }
        if (hint == null) {
            CpLog.i("CarLife+", "Peer mode: no gateway on the current network, scanning "
                    + "the local /24 for an open " + cmdPort)
        }
        if (scan > 1) {
            CpLog.i("CarLife+", "Peer mode: scan " + scan + " on port " + cmdPort)
        }
        notifyState("正在搜索车联设备…", 0, CHANNEL_COUNT)
        val found = LanPeers.scan(cmdPort) { running }
        val pick = PeerPick.choose(selfOpen, found)
        if (pick == null) {
            return null
        }
        peerHost = pick
        if (pick == PeerPick.SELF) {
            CpLog.i("CarLife+", "Peer mode: nothing else answers on " + cmdPort
                    + ", connecting to this device itself (" + pick + ")")
        } else {
            CpLog.i("CarLife+", "Peer mode: peer is " + pick + " (" + found.size
                    + " candidate(s), using the first)")
        }
        return pick
    }

    private fun connectAll(round: Int): Boolean {
        android.util.Log.i("CarLife+", "connectAll enter: listenMode=$listenMode peerMode=$peerMode round=$round")
        // ★ 监听模式优先：手机端 App 可能是「主动连车机」型（自己不开 7240，而是
        //   connect(车机IP, 7240)）。先 bind 七端口等它连入，超时再退回主动扫。
        if (listenMode) {
            if (acceptAll(round)) {
                return true
            }
            CpLog.i("CarLife+", "Listen window ended with no full session, falling back to active connect")
        }
        val session = ++currentSession
        val cmdPort = portOf(CarlifeChannel.CMD)
        if (peerMode) {
            // 手动连接可连另一台设备，也可「自己连自己」；这一档不拉起 Car+，只管反复找。
            var pass = 0
            var peer: String? = null
            // 发现层（7999/8999）钉住的手机优先：先快速验证端口还开着，直连它。
            val preset = discoveredHost
            if (preset != null) {
                if (LanPeers.open(preset, cmdPort)) {
                    peer = preset
                    CpLog.e("CarLife+", "using discovered host $preset (no scan needed)", null)
                } else {
                    CpLog.w("CarLife+", "discovered host $preset no longer answers on "
                            + cmdPort + ", rescanning")
                    discoveredHost = null
                }
            }
            while (running && session == currentSession && peer == null) {
                pass++
                peer = findPeer(pass)
                if (peer == null && running && session == currentSession) {
                    // 手动连接不碰 Car+，这里不回调 onNeedCarPlus，避免刷无意义的日志。
                    notifyState("未找到车联设备，正在继续搜索…", 0, CHANNEL_COUNT)
                    waitWhileActive(PEER_RESCAN_MS, session)
                }
            }
            if (peer == null) {
                return false
            }
            host = peer
            // 兜底重算尺寸，必须在 connect(CMD) 之前；尺寸没变时 applyEncodeSize 会早退。
            applyEncodeSize("peer resolved to " + peer)
        }
        CpLog.i("CarLife+", "Connecting CarLife+ -> " + host
                + " (round " + round + (if (peerMode) ", peer mode" else "")
                + ", first-frame policy=" + firstFrame.label + ")")
        notifyState(if (!peerMode) "等待车联 App 监听端口…"
        else if (host == PeerPick.SELF) "正在连接本机的车联 App…"
        else "正在连接 " + host + "…",
            0, CHANNEL_COUNT)

        var attempt = 0
        val total = CHANNEL_COUNT
        while (running && !connect(CarlifeChannel.CMD, false)) {
            attempt++
            if (attempt == 3) {
                if (peerMode) {
                    notifyState("对端尚未接受连接，正在重试", 0, total)
                } else {
                    // 区分「Car+ 没开服务」和「端口绑到了别的地址」，后者改握手没用。
                    if (LanPeers.listening(cmdPort)) {
                        CpLog.w("CarLife+", "$cmdPort already has a listener, yet 127.0.0.1 "
                                + "refuses: the service is bound to another address. "
                                + "Retrying, but this is not a Car+-not-running problem")
                    } else {
                        CpLog.i("CarLife+", "Nothing listens on " + cmdPort + " yet: Car+ has "
                                + "not started its CarLife service. Open Car+ and tap CONNECT "
                                + "there, then this side picks it up by itself")
                    }
                    notifyState("正在启动车联 App，等待其建立端口", 0, total)
                }
            } else if (attempt % 10 == 0) {
                notifyState(if (peerMode) "对端仍未接受连接（第 " + attempt + " 次）"
                else "仍在等待车联 App 建立端口（第 " + attempt + " 次）", 0, total)
                CpLog.i("CarLife+", "CMD port not up yet, still waiting (attempt $attempt)")
            }
            // 自动模式在 1/6/20 秒各催一次 Car+ 重新 bind；对端模式没有 Car+ 可催。
            if (!peerMode && (attempt == 2 || attempt == 8 || attempt == 25 || attempt == 60)) {
                try {
                    listener?.onNeedCarPlus(round, attempt)
                } catch (t: Throwable) {
                    CpLog.e("CarLife+", "onNeedCarPlus callback threw (ignored)", t)
                }
            }
            // 对端模式几秒拿不到就退出重扫；自动模式仍按调用方的上限一直等。
            val cap = if (peerMode) PEER_CMD_ATTEMPTS else maxCmdAttempts
            if (cap > 0 && attempt >= cap) {
                val why = if (peerMode) {
                    "the peer stopped accepting, or this side is on the wrong network"
                } else {
                    ("Car+ is not running, CONNECT was not tapped, or this version does not "
                            + "listen on " + cmdPort)
                }
                CpLog.w("CarLife+", "CMD port refused " + attempt + " times: " + why)
                notifyState(if (peerMode) "连接失败：请先确认两台设备处于同一网络"
                else "尚未就绪：车联 App 未建立连接", 0, total)
                return false
            }
            if (!running) {
                return false
            }
            sleep(CMD_RETRY_MS)
        }
        if (!running) {
            return false
        }
        CpLog.i("CarLife+", "CMD connected (attempt " + (attempt + 1) + ")")

        var ok = 1
        for (ch in CarlifeChannel.entries) {
            if (ch == CarlifeChannel.CMD || !running) {
                continue
            }
            if (connect(ch, true)) {
                ok++
            } else {
                CpLog.w("CarLife+", ch.toString() + " failed to connect (port " + ch.port + ")")
            }
            notifyState("正在建链", ok, CHANNEL_COUNT)
        }

        CpLog.i("CarLife+", "Channel result: " + ok + " connected, host " + host
                + "; now logging every peer byte, no bytes within 20s means the peer stays silent")
        // 2026-12-04：链路层「已连接」≠ 画面出来。通道连上只代表握手完成，
        //   真正的画面要等手机开始推流（onFirstFrame 才翻「投屏中」）。
        notifyState("链路已连接，等待手机推流…", ok, CHANNEL_COUNT)

        // 开场包必须等七条通道就位再发，否则可能因「通道不全」被丢弃。
        startHandshake(session)
        return ok > 0
    }

    /**
     * 监听模式：bind 七条通道端口，等手机端 App 主动 connect 过来（MD-Lib 行为）。
     *
     * ★ 2026-12-03 实测：手机端只连 6 条（CMD/VIDEO/MEDIA/TTS/VR/TOUCH），**不连 DATA:9440**
     *   —— MD-Lib 的端口表本来就没有 DATA。所以完成条件是 [REQUIRED_CHANNELS] 全齐，
     *   DATA 到了就用、没到不等（之前等 7 条导致 20s 超时把已连的 6 条全关掉）。
     * 超时/必需通道不全则关掉已收的连接返回 false，让调用方 fallback 到主动连。
     */
    private fun acceptAll(round: Int): Boolean {
        val need = REQUIRED_CHANNELS
        val servers = HashMap<CarlifeChannel, ServerSocket>()
        val accepted = ConcurrentHashMap<CarlifeChannel, Socket>()
        try {
            for (ch in CarlifeChannel.entries) {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("0.0.0.0", portOf(ch)), 4)
                ss.soTimeout = 400
                servers[ch] = ss
            }
        } catch (e: Throwable) {
            CpLog.e("CarLife+", "Cannot bind listener ports (round " + round + "): " + e.message
                    + " — another CarLife host app is holding " + (CarlifeChannel.CMD.port + portOffset)
                    + " (+offset " + portOffset + "); frames would be stolen by it."
                    + " Stop it first, e.g. adb shell am force-stop com.baidu.carlifevehicle", e)
            servers.values.forEach { runCatching { it.close() } }
            return false
        }
        CpLog.i("CarLife+", "Listening on CMD/VIDEO/... ports for the phone to connect (round "
                + round + ")")
        notifyState("等待手机连入本机端口…", 0, need.size)
        // LISTEN_TIMEOUT_MS<=0 表示无限等（手机端点「连接」可能比车机晚几分钟）。
        val deadline = if (LISTEN_TIMEOUT_MS > 0)
            System.currentTimeMillis() + LISTEN_TIMEOUT_MS
        else
            Long.MAX_VALUE
        try {
            var lastProbeAt = 0L
            var probeRunning = false
            while (running && discoveredHost == null
                && !need.all { accepted.containsKey(it) }
                && System.currentTimeMillis() < deadline
            ) {
                // ★ 兜底发现（2026-12-03）：手机可能既不发 7999 beacon 也不主动连，
                //   只是开着 7240 等我们连出去（carone 模式）。每 8 秒在独立线程里
                //   扫一轮 /24（不挡 accept 轮询）；命中就让位给主动连，破两边互等的死锁。
                //   注意必须排除本机 IP —— acceptAll 自己正开着 7240，
                //   扫自己会把「自己」当手机探到，连自己死循环。
                val now = System.currentTimeMillis()
                if (!probeRunning && now - lastProbeAt >= 8000L) {
                    lastProbeAt = now
                    probeRunning = true
                    Thread({
                        try {
                            val selfIps = HashSet<String>()
                            selfIps.add("127.0.0.1")
                            runCatching {
                                for (a in LanPeers.localV4()) {
                                    selfIps.add(a.hostAddress ?: continue)
                                }
                            }
                            val hit = LanPeers.scan(portOf(CarlifeChannel.CMD)) {
                                running && discoveredHost == null
                            }.firstOrNull { it !in selfIps }
                            if (hit != null && running && discoveredHost == null) {
                                discoveredHost = hit
                                peerHost = hit
                                CpLog.e("CarLife+", "listen-window probe found peer $hit on "
                                        + portOf(CarlifeChannel.CMD) + " — switching to active connect", null)
                            }
                        } catch (t: Throwable) {
                            CpLog.w("CarLife+", "listen-window probe failed: " + t.message)
                        } finally {
                            probeRunning = false
                        }
                    }, "carlife-listen-probe").also {
                        it.isDaemon = true
                        it.start()
                    }
                }
                for (ch in CarlifeChannel.entries) {
                    if (accepted.containsKey(ch)) {
                        continue
                    }
                    val ss = servers[ch] ?: continue
                    try {
                        val s = ss.accept()
                        accepted[ch] = s
                        CpLog.i("CarLife+", "Phone connected to " + ch + ":" + portOf(ch)
                                + " from " + peerAddress(s))
                        val have = need.count { accepted.containsKey(it) }
                        notifyState("手机已连入", have, need.size)
                    } catch (te: SocketTimeoutException) {
                        // 轮询窗口到点，继续等下一窗。
                    }
                }
            }
        } finally {
            // 监听端口立刻释放：不挡 fallback 的主动连，也不挡下一轮。
            servers.values.forEach { runCatching { it.close() } }
        }
        if (!need.all { accepted.containsKey(it) }) {
            CpLog.w("CarLife+", "Only " + accepted.size + " channels came in (need "
                    + need.joinToString("/") + ") before the listen window closed, closing them")
            accepted.values.forEach { runCatching { it.close() } }
            return false
        }
        val session = ++currentSession
        for ((ch, s) in accepted) {
            adopt(ch, s, "accepted")
        }
        CpLog.i("CarLife+", "All required channels accepted (" + accepted.size
                + "), starting handshake (session " + session + ")")
        notifyState("链路已连接，等待手机推流…", need.size, need.size)
        startHandshake(session)
        return true
    }

    /** 等一段时间，但「断开 / 新一轮」能立刻打断它 —— 别让 sleep 挡住重连。 */
    private fun waitWhileActive(ms: Long, session: Int) {
        var left = ms
        while (left > 0 && running && session == currentSession) {
            sleep(200)
            left -= 200
        }
    }

    /** 这条 socket 的对端地址（`ip:port`）。取不到时返回 `?`，不让日志因为读属性抛异常而丢行。 */
    private fun peerAddress(s: Socket): String {
        return try {
            s.inetAddress.hostAddress + ":" + s.port
        } catch (e: Throwable) {
            "?"
        }
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** 七通道就位后发 0x18001，然后交给 [onCmdFrame] 事件驱动；LISTEN 策略不发。 */
    private fun startHandshake(session: Int) {
        if (firstFrame == FirstFrame.LISTEN) {
            CpLog.i("CarLife+", "Policy=listen: 0x18001 is not sent on purpose (the peer should "
                    + "stay completely silent, used as a control)")
            return
        }
        if (!alive(session)) {
            return
        }
        val hello = Pb.hello()
        val ok = sendManual(CarlifeChannel.CMD, MSG_HELLO, false, hello)
        CpLog.i("CarLife+", (if (ok) "TX" else "TX failed") + " CMD 0x18001 hello ("
                + hello.size + "B) " + hex(hello, 0, 8)
                + (if (ok) " - waiting for the peer to speak (104ms in the reference run)" else ""))
    }

    /**
     * CMD 帧按握手时序应答：0x18001 → 收 0x10002/0x1001b/0x10018/0x10004 → 0x18048 → 0x10049
     * → 0x1804a/0x18003/0x18027/0x18052 → 0x1006a → 0x1806b → 0x1006c → 0x1806d
     * → 0x1006e → 0x18007 → 0x1004b → 0x10008 → 0x18009。
     */
    /**
     * 发 0x18007（CarlifeVideoEncoderInfo + encrypt ready）。对端收到后才发 0x10008 点火编码器。
     * 加密路径由 0x1006e 触发；关内容加密时对端不发 0x1006e，由 0x1004b 兜底触发。
     */
    private fun sendVideoFormat() {
        if (videoFormatSent) {
            return
        }
        videoFormatSent = true
        // needAdapterScreen 固定关；打开会改变输入坐标系导致触控失效。值取快照避免发送途中被改。
        val size = encodeSize
        val w = size[0]
        val h = size[1]
        val adapter = needAdapterScreen
        val fmt = Pb.videoEncoderInit(w, h, videoFps, adapter)
        // 明文 hex 单独打一行：加密后日志里看不到载荷内容。
        CpLog.i("CMD", "0x18007 plaintext " + hex(fmt, 0, fmt.size)
                + " = {1:" + w + ", 2:" + h + ", 3:" + videoFps
                + (if (adapter) ", 9:needAdapterScreen=1" else "") + "}")
        reply(
            MSG_ENCRYPT_READY,
            fmt,
            "encrypt ready + video format " + w + "x" + h + "@" + videoFps
                    + (if (adapter) " (needAdapterScreen=1)" else "")
        )
    }

    private fun onCmdFrame(f: CarlifeFrame) {
        val id = f.messageId
        CpLog.i("CMD", "RX 0x" + Integer.toHexString(id) + " [" + labelOf(id)
                + "] body=" + f.body.size + "B " + hex(f.body, 0, 48))
        when (id) {
            RX_VERSION,
            0x10018,
            0x1001b,
            0x10022,
            0x10031,
            0x10035,
            0x10036,
            RX_ENCRYPT_READY ->
                // 通知类：0.8.4 收到后不回应（只置标志位）
                Unit

            RX_ELIGIBILITY -> {
                // 0x1004b：1=授权通过，0=被手机拒绝；由 0x18048 随机值和 0x18003 设备信息决定。
                val elig = cmdPlain(f.body)
                val dumped = Pb.dump(elig)
                val passed = dumped.contains("1:1")
                CpLog.i("CMD", "0x1004b authenResult = " + (if (passed) "PASSED" else "REFUSED")
                        + " " + dumped + "  raw(" + f.body.size + "B)=" + hex(elig, 0, 64))
                if (!passed) {
                    CpLog.w("CMD", "The phone refused this device (authenResult=false): "
                            + "check that 0x18003 went out before 0x18048 and that the "
                            + "randomValue carries a parseable connect time")
                }
                // 关内容加密时对端跳过 0x1006a/0x1006c/0x1006e，0x1004b 之后约 1.2s 就关全部通道；
                // 说明它在等 0x18007（视频格式）。没有 0x1006e 就补发一次明文 0x18007。
                if (!videoFormatSent) {
                    CpLog.w("CMD", "0x1004b arrived but 0x18007 was never sent (peer skipped "
                            + "0x1006e, content encryption off) - sending plaintext video format now")
                    sendVideoFormat()
                }
            }

            0x10026 -> {
                // 0x10026 是密文的 MD 模块状态表；只解密记录 off 的模块，不回 0x18028。
                val plain = cmdPlain(f.body)
                val mods = parseMdModules(plain)
                // ★ 2026-12-18：音乐模块（3）的 off 语义是「暂停/空闲」，不是通道未建立——
                //   把它记进 mdOffIds 强制拉起会把已暂停的音乐恢复播放（官方手机 App 本身
                //   也会对模块 3 做恢复，0x18028 做播放暂停已实测否决）。故补偿路径排除模块 3。
                mdOffIds = mods.filter { it[1] == 0 && it[0] != 3 }.map { it[0] }
                // ★ 方控播放/暂停的真值来源：模块 3 状态忠实反映手机播放/暂停
                //   （实车验证：播放=1、暂停=0），变化时回调 bridge 纠正本地记忆。
                val music = mods.firstOrNull { it[0] == 3 }
                if (music != null) {
                    val running = music[1] != 0
                    if (musicRunning != running) {
                        musicRunning = running
                        onMusicStateChange?.invoke(running)
                    }
                }
                CpLog.w("CMD", "0x10026 = MD channel state: " + describeMdChannels(plain)
                        + " (decrypted from " + f.body.size + "B"
                        + (if (mods.isEmpty()) ", 一个模块都没解出来" else "") + ")"
                        + (if (mods.any { it[1] == 0 })
                            " - the peer counts these as off; the reference would answer 0x18028"
                           else ""))
                // 对端说这些 MD 模块没开，我们就回 0x18028 把它们打开（参考实现就是这么做的）；
                // 不打开的话手机端不会往 MEDIA/TTS 通道推音频。
                if (mdOffIds.isNotEmpty()) {
                    askMdModulesOn("0x10026 said these are off")
                }
            }

            RX_MD_INFO -> {
                // MD_INFO 后必须先发 0x18003（设备信息），再发 0x18048（授权请求）。
                if (peerMode) {
                    sendDeviceInfo()
                }
                // randomValue 用 32 位 hex（Car+）或时间串（真 CarLife），见 [Pb.newAuthRandom]。
                val v = if (peerMode) Pb.newAuthRandom() else Pb.newMdVersion()
                mdVersion = v
                val ack = Pb.mdInfoAck(v)
                reply(MSG_MD_INFO_ACK, ack, "auth request randomValue=" + v + " (" + ack.size + "B)")
                if (!peerMode && ack.size != 38) {
                    CpLog.w("CMD", "0x18048 is " + ack.size + "B but Car+ expects 38B"
                            + " - the peer may reject it")
                }
                armProofWatchdog()
            }

            RX_PROOF -> {
                proofSeen = true
                // 0.8.4 在这一步验签手机证明，然后三条连着回，最后才是 0x18052
                CpLog.i("CMD", "Peer proof: " + describeProof(f.body) + ", nonce=" + mdVersion)
                reply(MSG_PROOF_RESULT, Pb.boolField(1, true), "proof result = PASSED")
                // Car+ 在证明之后才要 0x18003；对端模式已发过，不重发。
                if (!peerMode) {
                    sendDeviceInfo()
                }
                // 0x18027 第 4 字段是车机渠道号，须用渠道号格式；填地址无效。
                reply(
                    MSG_CHANNEL_INFO,
                    Pb.channelInfo(
                        RECEIVER_ID, RECEIVER_CARLIFE_VERSION, RECEIVER_VERSION_CODE,
                        RECEIVER_CHANNEL
                    ),
                    "statistics info (channel=" + RECEIVER_CHANNEL + ")"
                )
                // 0x18052 必须带 DISABLE_RESOLUTION_OPTION=1，否则 0x18007 的宽会被压回 1920。
                // ★ 2026-12-04：CONTENT_ENCRYPTION 保持 1 —— 这是无线路径实测跑通的配置
                //   （AES/ECB + RSA 交换 seed + 0x18007 起密文，视频能解出画面）。
                //   曾经因为「AOA 轮次在收到 0x18007 后 11ms 被对端全关、手机侧刷
                //   AESManager.decrypt 失败」临时改成 0 做实验；但那一轮我们的 AOA 泵其实
                //   连到了车机上另一个 CarLife 车机端（mukele）的 7240 泵上，帧被两个客户端
                //   抢着读，失败原因不干净。现已用私有端口段（17240）隔离，AOA 与无线走
                //   完全相同的加密握手，才是可对照的基线。真要关加密，改这里的参数即可。
                val feat = Pb.featureConfig(1)
                reply(
                    MSG_CAPABILITY,
                    feat,
                    "feature config CONTENT_ENCRYPTION=1 + DISABLE_RESOLUTION_OPTION=1"
                )
                CpLog.i("CMD", "0x18052 plaintext " + hex(feat, 0, feat.size)
                        + " (" + feat.size + "B, 2 entries)")
            }

            RX_RSA_REQUEST -> {
                val k = RsaKey.generate()
                rsa = k
                if (k == null) {
                    CpLog.w("CMD", "RSA key pair generation failed, cannot answer 0x1006a")
                } else {
                    CpLog.i("RSA", "Ephemeral key pair generated: " + k.publicAlgorithm())
                    reply(MSG_RSA_KEY, Pb.rsaKey(k.publicBase64()), "RSA public key")
                }
            }

            RX_ENCRYPTED_SEED -> {
                val r = rsa
                val seed = r?.decryptSeed(f.body)
                val key = Aes.normalizeKey(seed)
                aesKey = key
                if (key == null) {
                    CpLog.w("CMD", "Content key from 0x1006c is unusable (" + f.body.size
                            + "B), everything stays plaintext")
                } else {
                    CpLog.i("AES", "Content key ready: " + key.size + "B, "
                            + "0x18007/0x18009 use AES/ECB/PKCS5Padding from now on")
                }
                // 0x1806d 在 0.8.4 日志里仍是 encrypted=false —— 加密从下一条才开始
                reply(MSG_SEED_ACK, ByteArray(0), "seed ack")
                encrypted = key != null
                CpLog.i("CMD", "Content encryption from the next frame on: "
                        + (if (encrypted) "enabled" else "not enabled"))
            }

            RX_MD_ENCRYPT_READY -> sendVideoFormat()

            RX_VIDEO_INIT -> onVideoInit(f.body)

            else -> {
                // 未分类消息也解密摊开打，先看清楚再决定要不要回。
                val plain = cmdPlain(f.body)
                CpLog.w("CMD", "Unclassified RX 0x" + Integer.toHexString(id)
                        + " (" + f.body.size + "B) = " + Pb.dump(plain)
                        + "  raw=" + hex(plain, 0, 64)
                        + ", logged but not answered")
            }
        }
    }

    /** 用内容密钥解开 CMD body（加密从 0x18007 起生效）；不是密文时原样返回。 */
    private fun cmdPlain(body: ByteArray): ByteArray {
        val k = aesKey
        if (!encrypted || k == null || body.isEmpty() || body.size % 16 != 0) {
            return body
        }
        val p = Aes.decrypt(k, body) ?: return body
        // Aes.decrypt 失败时把入参原样返回（同一个引用）：那说明这块不是密文
        if (p === body || p.isEmpty()) {
            return body
        }
        return p
    }

    /** 收 0x10008（VIDEO_INIT_DONE）：0x18009 是编码器点火开关，Surface 未就绪时压住不回。 */
    private fun onVideoInit(cipher: ByteArray) {
        // 0x10008 body 是密文（16B），先解密再解 {w,h,fps}。
        val body = cmdPlain(cipher)
        // 对端报的协商格式：{1:w, 2:h, 3:fps}
        val fmt = parseVideoFormat(body)
        if (fmt != null) {
            videoFormat = fmt
            if (fmt.size >= 3) listener?.onVideoFormatFps(fmt[2])
            // 基准用 requestedSize()（本次真正报出的尺寸），不是裸屏幕尺寸，缩放档下两者不同。
            val want = requestedSize()
            val s = screenSize
            val drifted = fmt[0] != want[0] || fmt[1] != want[1]
            CpLog.i("CMD", "Peer video format " + fmt[0] + "x" + fmt[1] + "@" + fmt[2]
                    + (if (drifted)
                        " - we asked " + want[0] + "x" + want[1] + " (screen " + s[0] + "x" + s[1]
                                + "), the peer clamped it"
                      else ", as requested")
                    + " (the real size still comes from SPS)")
            notePeerSize(fmt[0], fmt[1])
        } else {
            CpLog.w("CMD", "0x10008 has no usable {w,h,fps} after decrypting ("
                    + cipher.size + "B cipher -> " + body.size + "B plain, "
                    + hex(body, 0, 32) + "); the real size will come from SPS")
        }
        if (holdVideoAck) {
            videoInitPending = true
            CpLog.i("CMD", "Surface not ready yet - holding 0x18009 back so the encoder does "
                    + "not ignite before the first IDR can be rendered")
            armVideoAckWatchdog()
            return
        }
        reply(MSG_VIDEO_ACK, ByteArray(0), "VIDEO_ACK")
        handshakeDone = true
        CpLog.i("CMD", "★ Handshake complete, waiting for the VIDEO stream")
    }

    /**
     * 把压住的 0x18009 补发出去（Surface 就绪 / 兜底超时都走这里）。
     *
     * @return true 表示这次真的发了
     */
    fun flushVideoInit(why: String): Boolean {
        synchronized(this) {
            if (!videoInitPending || handshakeDone) {
                return false
            }
            videoInitPending = false
            reply(MSG_VIDEO_ACK, ByteArray(0), "VIDEO_ACK($why)")
            handshakeDone = true
        }
        CpLog.i("CMD", "★ Handshake complete ($why), waiting for the VIDEO stream")
        return true
    }

    /** 压太久对端会判超时，6 秒还没等到 Surface 就照常 ACK，别把整条会话拖死。 */
    private fun armVideoAckWatchdog() {
        val session = currentSession
        val t = Thread({
            try {
                sleep(6000)
                if (!alive(session) || !videoInitPending) {
                    return@Thread
                }
                CpLog.w("CMD", "Surface still not ready after 6s, sending 0x18009 anyway (the "
                        + "first IDR may be missed, the next one will be used)")
                flushVideoInit("watchdog fallback")
            } catch (e: Throwable) {
                CpLog.e("CMD", "Video-ACK fallback thread threw (ignored)", e)
            }
        }, "carlife-plus-vack-watchdog")
        t.isDaemon = true
        t.start()
    }

    /** 发 0x18003 车机元信息；field 14 机型保持中文，其余按语义填。 */
    private fun sendDeviceInfo() {
        val info = Pb.deviceInfo(
            RECEIVER_PLATFORM, RECEIVER_VENDOR, RECEIVER_NAME,
            RECEIVER_SDK, android.os.Build.VERSION.SDK_INT, RECEIVER_CARLIFE_VERSION
        )
        reply(MSG_RECEIVER_INFO, info, "device info " + Pb.dump(info))
    }

    private fun reply(msgId: Int, body: ByteArray, what: String) {
        var payload = body
        val enc = encrypted && aesKey != null
        if (enc) {
            payload = Aes.encrypt(aesKey, body) ?: body
        }
        val ok = sendManual(CarlifeChannel.CMD, msgId, false, payload)
        CpLog.i("CMD", (if (ok) "TX" else "TX failed") + " 0x" + Integer.toHexString(msgId)
                + " " + what + " body=" + payload.size + "B"
                + (if (enc) " encrypted" else " plaintext"))
    }

    /** 发完 0x18048 后 3 秒还没等到 0x10049，就把结论直接写进日志，免得盯着 socket 瞎猜。 */
    private fun armProofWatchdog() {
        val session = currentSession
        val t = Thread({
            try {
                sleep(3000)
                if (!alive(session) || proofSeen) {
                    return@Thread
                }
                CpLog.w("CMD", "0x18048 was sent 3s ago but 0x10049 (peer proof) never arrived"
                        + " - the peer did not enter the proof stage. Verify that 0x18048 is 38B "
                        + "and that its first field is a version string like \"2.0;<32hex>\"")
            } catch (e: Throwable) {
                CpLog.e("CMD", "Proof watchdog thread threw (ignored)", e)
            }
        }, "carlife-plus-proof-watchdog")
        t.isDaemon = true
        t.start()
    }

    fun handshakeDone(): Boolean = handshakeDone

    /** 当前是否有可用的内容密钥。 */
    fun hasKey(): Boolean = aesKey != null

    /** 会话是否还是「本轮、且 CMD 还在」—— 异步线程必须绑定轮次，否则会往旧 socket 灌包。 */
    private fun alive(session: Int): Boolean =
        running && session == currentSession && sockets.containsKey(CarlifeChannel.CMD)

    /** 指定 8/12 字节头发帧，排除头长猜错这个变量。 */
    private fun sendManual(ch: CarlifeChannel, msgId: Int, twelveByte: Boolean, body: ByteArray): Boolean {
        val sink = sinks[ch] ?: return false
        val header = if (twelveByte) 12 else 8
        val buf = ByteArray(header + body.size)
        if (twelveByte) {
            CarlifeFrame.putU32(buf, 0, body.size.toLong())
            CarlifeFrame.putU32(buf, 4, (System.currentTimeMillis() / 1000L) and 0xffffffffL)
            CarlifeFrame.putU32(buf, 8, msgId.toLong() and 0xffffffffL)
        } else {
            CarlifeFrame.putU16(buf, 0, body.size)
            CarlifeFrame.putU16(buf, 2, 0)
            CarlifeFrame.putU32(buf, 4, msgId.toLong() and 0xffffffffL)
        }
        System.arraycopy(body, 0, buf, header, body.size)
        return sink.post(Out(msgId, buf))
    }

    private fun connect(ch: CarlifeChannel, verbose: Boolean): Boolean {
        try {
            val s = Socket()
            s.tcpNoDelay = true
            s.keepAlive = true
            // VIDEO 缓冲给足（VIDEO_RCVBUF），避免读线程偶发拖慢导致对端丢帧。
            s.receiveBufferSize = if (ch == CarlifeChannel.VIDEO) VIDEO_RCVBUF else DEFAULT_RCVBUF
            s.connect(InetSocketAddress(host, portOf(ch)), connectTimeoutMs)
            adopt(ch, s, "connected")
            return true
        } catch (e: ConnectException) {
            if (verbose) {
                CpLog.w("CarLife+", "x " + ch + ":" + portOf(ch) + " connection refused")
            }
            return false
        } catch (e: Throwable) {
            if (verbose) {
                CpLog.e("CarLife+", "✗ " + ch + ":" + portOf(ch), e)
            }
            return false
        }
    }

    /** 接管一条已建好的连接：注册发送端、起读线程，集中处理粘包与加密判定。 */
    private fun adopt(ch: CarlifeChannel, s: Socket, how: String) {
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            // 读超时见 SO_TIMEOUT_MS 的注释：它不是「连接超时」，是给「帧读到一半就断」留证据的
            s.soTimeout = SO_TIMEOUT_MS
        } catch (ignored: Throwable) {
        }
        sockets[ch] = s
        val sink = Sink(ch, s.getOutputStream())
        sinks[ch] = sink
        sink.start()
        rxBytes.putIfAbsent(ch, AtomicLong())
        // 重连时必须清掉上一轮的首字节时刻，否则 delay 会算成负数（上一轮的时间戳 - 本轮连接时刻）
        firstRxAt.remove(ch)
        connectedAt[ch] = System.currentTimeMillis()
        // 记下对端地址：出问题时第一件事就是确认连的是谁。
        CpLog.i("CarLife+", "✓ " + ch + ":" + portOf(ch) + " (" + how + ", peer="
                + peerAddress(s) + ", header=" + ch.headerSize + "B)")
        val r = Thread({ readLoop(ch, s) }, "carlife-plus-" + ch.name)
        r.isDaemon = true
        readers[ch] = r
        r.start()
    }

    private fun readLoop(ch: CarlifeChannel, s: Socket) {
        val startAt = connectedAt[ch]
        try {
            val input: InputStream = Tap(s.getInputStream(), ch)
            // draining 期间继续读，收完对端剩余字节和 FIN。
            while (running || draining) {
                var f: CarlifeFrame?
                try {
                    f = CarlifeFrame.read(input, ch)
                } catch (se: CarlifeFrame.StalledException) {
                    // 半个帧永远等不到：通道从此只涨字节不出帧，关掉它。
                    desyncs.incrementAndGet()
                    CpLog.e("CarLife+", "$ch frame is incomplete: " + se.message
                            + " - the length field in the header does not match the real bytes "
                            + "(wrong header layout or a gap in the stream). Reading on would stall "
                            + "on a half frame forever, so this channel is closed while the others "
                            + "keep running", se)
                    break
                } catch (te: SocketTimeoutException) {
                    // 一帧都没开始读：通道只是安静，继续等（见 SO_TIMEOUT_MS）
                    continue
                }
                if (f == null) {
                    peerEof.incrementAndGet()
                    CpLog.w("CarLife+", ch.toString() + " closed by the peer (received "
                            + rxOf(ch) + "B)")
                    break
                }
                if (ch == CarlifeChannel.VIDEO) {
                    val plain = decryptVideo(f.body)
                    if (plain == null) {
                        // 解密失败块直接丢弃：绝不把密文喂给解码器（花屏方块主源）；丢半帧后从下一 IDR 重起步。
                        val n = videoDecryptFails.incrementAndGet()
                        if (n <= 5 || n % 50L == 0L) {
                            CpLog.w("AES", "VIDEO decrypt failed, dropping chunk (" + f.body.size + "B, total fails=" + n + ")")
                        }
                        listener?.onVideoDecryptDrop()
                        continue
                    }
                    if (plain !== f.body) {
                        f = CarlifeFrame(f.channel, f.messageId, f.timestamp, f.sequence, plain)
                    }
                }
                logFrame(f)
                account(f)
                // CMD 控制帧只在握手期应答；0x10026 例外，只读不发。
                if (ch == CarlifeChannel.CMD && (!handshakeDone || f.messageId == 0x10026)) {
                    try {
                        onCmdFrame(f)
                    } catch (e: Throwable) {
                        CpLog.e("CMD", "Failed to answer 0x" + Integer.toHexString(f.messageId), e)
                    }
                }
                listener?.onFrame(f)
            }
        } catch (e: Throwable) {
            // 收尾时我们自己关了 socket，这时抛出来的异常是预期内的，不要打成错误
            if (running && !closingRound) {
                val lived = if (startAt == null) 0 else System.currentTimeMillis() - startAt
                CpLog.e("CarLife+", "$ch reader exited after " + lived
                        + "ms, received " + rxOf(ch) + "B", e)
            }
        } finally {
            close(ch)
            notifyState("通道变化：" + ch + " 断开", connectedCount(), CHANNEL_COUNT)
        }
    }

    /**
     * VIDEO body 解密：以起始码自适应判定密文/明文；一旦确认加密即锁定 padding 方式，后续每块只解一次。
     * @return 要交给解码链的字节（明文原样返回 body、密文返回解密结果）；**返回 null 表示解密失败应丢弃**。
     */
    private fun decryptVideo(body: ByteArray?): ByteArray? {
        if (body == null || body.size < 16) {
            return body
        }
        if (videoCrypto == 2) {
            return body                      // 已确认明文，别再解
        }
        // 已确认加密：走锁定分支，绝不双解、绝不返回密文。
        if (videoCrypto == 1) {
            val key = aesKey ?: return null
            if (body.size % 16 != 0) {
                return if (isAnnexB(body, 0)) body else null
            }
            if (videoPadMode == 2) {
                return Aes.decryptRaw(key, body)
            }
            // 默认 PKCS5（videoPadMode==1 或未单独锁定的边界）
            val p = Aes.decrypt(key, body)
            if (p != null) {
                return p
            }
            if (videoPadMode == 1) {
                return null
            }
            // 探测到加密的交界块尚未锁 padding：再试一次 NoPadding，都不成才丢
            return Aes.decryptRaw(key, body)
        }
        val looksAnnexB = isAnnexB(body, 0)
        if (looksAnnexB) {
            videoCrypto = 2
            CpLog.i("AES", "VIDEO channel is plaintext (starts with a start code), skipping decryption")
            return body
        }
        val key = aesKey
        if (key == null || body.size % 16 != 0) {
            if (videoCryptoMiss++ < 3) {
                CpLog.w("AES", "VIDEO looks encrypted but "
                        + (if (key == null) "there is no content key yet"
                else "its length " + body.size + "B is not a multiple of 16")
                        + ", passing this block to the decoder untouched")
            }
            return body
        }
        // 探测期：谁解出起始码就锁谁
        val a = Aes.decrypt(key, body)
        if (a != null && isAnnexB(a, 0)) {
            markEncrypted()
            videoPadMode = 1
            CpLog.i("AES", "VIDEO locked to AES/ECB/PKCS5Padding (single decrypt per chunk)")
            return a
        }
        val b = Aes.decryptRaw(key, body)
        if (b != null && isAnnexB(b, 0)) {
            markEncrypted()
            videoPadMode = 2
            CpLog.i("AES", "VIDEO locked to AES/ECB/NoPadding (single decrypt per chunk)")
            return b
        }
        if (videoCryptoMiss++ < 3) {
            CpLog.w("AES", "Cannot find a start code after decrypting VIDEO (" + body.size
                    + "B, first 16B of ciphertext " + hex(body, 0, 16) + ") - passing unconfirmed block")
        }
        // 尚未确认加密的探测块：维持旧兼容行为放行（正式确认 videoCrypto==1 后不再进入）
        return body
    }

    private fun markEncrypted() {
        if (videoCrypto == 0) {
            videoCrypto = 1
            CpLog.i("AES", "★ VIDEO channel is AES/ECB ciphertext - decrypting block by block "
                    + "before handing the bytes to the H.264 reassembler")
        }
    }

    /** 控制类通道逐帧打印；视频只打印前几块，避免刷屏。 */
    private fun logFrame(f: CarlifeFrame) {
        when (f.channel) {
            CarlifeChannel.VIDEO -> if (videoChunks.get() < 3 || f.messageId != CarlifeChannel.MSG_VIDEO_CHUNK) {
                CpLog.i("RX", f.describe() + " body=" + hex(f.body, 0, 32))
            }

            CarlifeChannel.MEDIA,
            CarlifeChannel.TTS,
            CarlifeChannel.VR -> if (audioPackets.get() < 6) {
                CpLog.i("RX", f.describe() + " body=" + hex(f.body, 0, 32))
            }

            else -> CpLog.i("RX", f.describe() + " body=" + hex(f.body, 0, 96))
        }
    }

    private fun account(f: CarlifeFrame) {
        val ids = seenIds.getOrPut(f.channel) { ConcurrentHashMap.newKeySet() }
        ids.add(f.messageId)
        when (f.channel) {
            CarlifeChannel.VIDEO -> if (f.messageId == CarlifeChannel.MSG_VIDEO_CHUNK) {
                videoChunks.incrementAndGet()
                videoBytes.addAndGet(f.body.size.toLong())
            } else {
                otherFrames.incrementAndGet()
            }

            CarlifeChannel.MEDIA,
            CarlifeChannel.TTS,
            CarlifeChannel.VR -> audioPackets.incrementAndGet()

            else -> otherFrames.incrementAndGet()
        }
    }

    /** 上报 0x18052：flag=1 加密，固定带 DISABLE_RESOLUTION_OPTION=1，否则编码尺寸会被压回 1920。 */
    fun sendCapability(flag: Int): Boolean {
        val payload = Pb.featureConfig(flag)
        val ok = send(CarlifeChannel.CMD, MSG_CAPABILITY, payload)
        CpLog.i("CarLife+", (if (ok) "TX" else "TX failed") + " CMD 0x18052 feature config "
                + "(CONTENT_ENCRYPTION=" + flag + ", DISABLE_RESOLUTION_OPTION=1, "
                + payload.size + "B) " + hex(payload, 0, 32))
        return ok
    }

    /** 发一条消息：只入队不写 socket，可在任意线程调用；返回值只表示帧已进队列。 */
    fun send(ch: CarlifeChannel, msgId: Int, body: ByteArray): Boolean {
        val sink = sinks[ch] ?: return false
        val buf: ByteArray
        try {
            buf = CarlifeFrame(ch, msgId, 0L, 0L, body).toBytes(0)
        } catch (e: RuntimeException) {
            CpLog.e("CarLife+", "$ch encode failed for 0x" + Integer.toHexString(msgId), e)
            return false
        }
        return sink.post(Out(msgId, buf))
    }

    /** 发触摸报文，按 [touchEncrypt] 决定是否 AES 加密。 */
    fun sendTouch(msgId: Int, body: ByteArray?): Boolean {
        if (body == null) {
            return false
        }
        var payload = body
        if (touchEncrypt && encrypted && aesKey != null && body.isNotEmpty()) {
            val enc = Aes.encrypt(aesKey, body)
            if (enc != null) {
                payload = enc
            }
        }
        return send(CarlifeChannel.TOUCH, msgId, payload)
    }

    fun setTouchEncrypt(on: Boolean) {
        touchEncrypt = on
        CpLog.i("TOUCH", "Touch packets: " + (if (on) "AES encrypted" else "plaintext (control)"))
    }

    /** 0x18007 第 9 位，默认关；只影响下一次握手，改完需重连。 */
    fun setNeedAdapterScreen(on: Boolean) {
        needAdapterScreen = on
        CpLog.w("CMD", "0x18007 needAdapterScreen -> " + on
                + (if (on) " (diagnostic: the engine may re-scale the input space)"
                   else " (default)"))
    }

    /** 往 0x68008 发硬按键（body `{1:keycode}`）；绕过可能被模态框吃掉的触摸路径。 */
    fun sendHardKey(code: Int): Boolean {
        val body = CarlifeTouch.hardKeyBody(code)
        var payload = body
        if (touchEncrypt && encrypted && aesKey != null) {
            val enc = Aes.encrypt(aesKey, body)
            if (enc != null) payload = enc
        }
        val ok = send(CarlifeChannel.TOUCH, CarlifeTouch.MSG_HARD_KEY, payload)
        CpLog.i("TOUCH", (if (ok) "TX" else "TX failed") + " hard key code=" + code
                + " (0x68008, " + payload.size + "B " + (if (touchEncrypted()) "encrypted" else "plain") + ")")
        return ok
    }

    /**
     * 0x18028 模块控制（CMD 通道）：把手机 music 模块置为 IDLE(0)/RUNNING(1)。
     *
     * 官方车机切音源时用这条暂停/恢复手机音乐；openlife-rs 手机端实现把
     * (MUSIC_MODULE=3, IDLE) 映射为 Command::Pause、(MUSIC_MODULE=3, RUNNING) 映射为
     * Command::Play。比 0x68008 硬键更正统——车机切源暂停手机音乐走的就是这条。
     * body = CarlifeModuleStatus { int32 moduleID = 1; int32 statusID = 2; }（与 0x10026 同构）。
     */
    fun sendModuleControl(module: Int, state: Int): Boolean {
        val out = java.io.ByteArrayOutputStream(6)
        Pb.writeVarint(out, (1 shl 3) or 0)
        Pb.writeVarint(out, module.coerceAtLeast(0).toLong())
        Pb.writeVarint(out, (2 shl 3) or 0)
        Pb.writeVarint(out, state.coerceAtLeast(0).toLong())
        var payload = out.toByteArray()
        val enc = encrypted && aesKey != null
        if (enc) {
            payload = Aes.encrypt(aesKey, payload) ?: payload
        }
        val ok = sendManual(CarlifeChannel.CMD, MSG_MODULE_CONTROL, false, payload)
        CpLog.i("CMD", (if (ok) "TX" else "TX failed") + " 0x18028 module control module=$module state=$state"
                + " (" + payload.size + "B " + (if (enc) "encrypted" else "plaintext") + ")")
        return ok
    }

    /** 当前会不会真的加密（会话没加密时，这个开关没有意义）。 */
    fun touchEncrypted(): Boolean = touchEncrypt && encrypted && aesKey != null

    /** 会话内容密钥（MEDIA 的 0x30001 参数帧自己也是密文，播放端要用它解）。 */
    fun sessionKey(): ByteArray? = aesKey

    /**
     * 主动断开：先停写线程、半关输出（FIN），等对端收尾并回 FIN 后再 close。
     * 直接 close 会让对端会话停不下来，下一次连接被拒或收不到字节。
     * @param why 断开原因，直接进日志
     */
    fun disconnect(why: String) {
        val hadAny = running || sockets.isNotEmpty()
        val t0 = System.currentTimeMillis()
        // epoch+1 隔离旧线程，避免它改到下一轮的状态。
        running = false
        epoch++
        if (!hadAny) {
            notifyState("已断开", 0, CHANNEL_COUNT)
            return
        }
        draining = sockets.isNotEmpty()          // 读线程继续读，直到对端 EOF 或我们关 socket
        var total = 0
        var half = 0
        for (ch in CarlifeChannel.entries) {
            val s = sockets[ch] ?: continue
            total++
            sinks[ch]?.shutdown()                  // ① 停发
            try {
                if (!s.isClosed && !s.isOutputShutdown) {
                    s.shutdownOutput()         // ② 半关：FIN 出去，读方向还开着
                    half++
                }
            } catch (e: Throwable) {
                CpLog.w("CarLife+", "$ch half-close failed ("
                        + e.javaClass.simpleName + "), this one has to be closed hard")
            }
        }
        CpLog.i("CarLife+", "Disconnecting ($why): stop writers -> half-close " + half
                + "/" + total + " channels, waiting for the peer to finish")
        if (half > 0) {
            sleep(BYE_GRACE_MS)                // ③ 收尾窗口
        }
        for (ch in CarlifeChannel.entries) {
            close(ch)
        }
        sinks.clear()
        draining = false
        val eof = peerEof.get()
        CpLog.i("CarLife+", "Disconnect complete: half-closed " + half + "/" + total
                + ", peer EOF " + eof + "/" + total + ", took "
                + (System.currentTimeMillis() - t0) + "ms")
        if (half > 0 && eof < half) {
            CpLog.w("CarLife+", "The peer did not close after the half-close (EOF " + eof + "/"
                    + half + "): the CarLife component still thinks the session is alive")
            // 对端不回 FIN 时端口可能不再监听。原版这里调 CarPlusLauncher.killBackground()
            // 杀对端后台进程，是 carone 作为独立 App 的运维兜底；我们嵌在车机投屏里不该杀进程，
            // 只记日志，由上层决定重连策略（2026-12-03 移植裁剪）。
            CpLog.w("CarLife+", "Peer kept " + (half - eof) + " channels open after half-close")
        }
        notifyState("已断开", 0, CHANNEL_COUNT)
    }

    /** 停止会话；[disconnect] 的别名。 */
    fun stop() {
        disconnect("stop")
        CpLog.i("CarLife+", "Session summary: " + summary())
    }

    private fun close(ch: CarlifeChannel) {
        val s = sockets.remove(ch)
        val sink = sinks.remove(ch)
        readers.remove(ch)
        sink?.shutdown()
        if (s != null) {
            try {
                s.close()
            } catch (ignored: IOException) {
            }
        }
    }

    /**
     * 守着这一轮会话，直到对端关掉全部通道或长时间零字节。
     * 按「有没有字节」判活，不用固定时长；VIDEO 单独看停滞。
     * @return 结束原因（写进日志）
     */
    private fun watch(e: Int): String {
        var lastRx = totalRx.get()
        var idleAt = System.currentTimeMillis()
        var lastVideoRx = rxOf(CarlifeChannel.VIDEO)
        var videoAt = idleAt
        while (running && e == epoch && sockets.isNotEmpty()) {
            sleep(500)
            val now = System.currentTimeMillis()
            val rx = totalRx.get()
            if (rx != lastRx) {
                lastRx = rx
                idleAt = now
            } else if (now - idleAt >= IDLE_DEAD_MS) {
                CpLog.w("CarLife+", "No bytes for " + (IDLE_DEAD_MS / 1000) + "s (RX total "
                        + rx + "B, " + sockets.size + " channels still open): dead session")
                return "peer sent nothing for " + (IDLE_DEAD_MS / 1000) + "s"
            }
            // 整体还在流动，但视频不来了 —— 那就是「画面卡住、声音还在」，只有重连能救
            val vrx = rxOf(CarlifeChannel.VIDEO)
            if (vrx != lastVideoRx) {
                lastVideoRx = vrx
                videoAt = now
            } else if ((handshakeDone || vrx > 0)
                && sockets.containsKey(CarlifeChannel.VIDEO)
                && now - videoAt >= VIDEO_STALL_MS
            ) {
                CpLog.w("CarLife+", "VIDEO channel has no new bytes for " + (VIDEO_STALL_MS / 1000)
                        + "s (" + vrx + "B total): picture is stuck, reconnecting")
                return "VIDEO had no new bytes for " + (VIDEO_STALL_MS / 1000) + "s"
            }
        }
        return "peer closed every channel"
    }

    /** 轮内收尾：优雅关掉 socket 但保住 running；与 [disconnect] 不同，不动 epoch。 */
    private fun closeRound(why: String) {
        if (sockets.isEmpty()) {
            return
        }
        val t0 = System.currentTimeMillis()
        closingRound = true
        draining = sockets.isNotEmpty()
        var total = 0
        var half = 0
        for (ch in CarlifeChannel.entries) {
            val s = sockets[ch] ?: continue
            total++
            sinks[ch]?.shutdown()
            try {
                if (!s.isClosed && !s.isOutputShutdown) {
                    s.shutdownOutput()
                    half++
                }
            } catch (ignored: Throwable) {
            }
        }
        if (half > 0) {
            sleep(300)
        }
        for (ch in CarlifeChannel.entries) {
            close(ch)
        }
        sinks.clear()
        draining = false
        closingRound = false
        CpLog.i("CarLife+", "Round teardown ($why): half-closed " + half + "/" + total
                + ", peer EOF " + peerEof.get() + "/" + total
                + ", took " + (System.currentTimeMillis() - t0) + "ms")
    }

    private fun notifyState(text: String, connected: Int, total: Int) {
        listener?.onState(text, connected, total)
    }

    /** 一条待发帧：只带已经编好的字节，发送线程拿到就能直接 write。 */
    private class Out(@JvmField val msgId: Int, @JvmField val data: ByteArray)

    /**
     * 单通道发送端：队列 + 专用写线程，避免主线程写 socket。
     * 队列满时优先丢 MOVE（DOWN/UP 必须配对）；写失败即判定通道死亡。
     */
    private inner class Sink(private val ch: CarlifeChannel, private val out: OutputStream) : Runnable {

        private val queue = ArrayDeque<Out>()
        private val lock = ReentrantLock()
        private val arrival = lock.newCondition()

        @Volatile
        private var closed = false
        private var thread: Thread? = null
        private var written = 0L
        private var dropped = 0L

        fun start() {
            val t = Thread(this, "carlife-plus-w-" + ch.name)
            t.isDaemon = true
            t.start()
            thread = t
        }

        fun post(o: Out): Boolean = lock.withLock {
            if (closed) {
                return@withLock false
            }
            if (queue.size >= MAX_QUEUE && !dropOldestMove()) {
                // 没有 MOVE 可丢时拒收新帧，不能悄悄丢掉关键应答。
                dropped++
                return@withLock false
            }
            queue.addLast(o)
            arrival.signalAll()
            true
        }

        /** 丢掉队首那条 MOVE。@return 是否真的丢了（没有 MOVE 时返回 false）。 */
        private fun dropOldestMove(): Boolean {
            val it = queue.iterator()
            while (it.hasNext()) {
                if (it.next().msgId == CarlifeTouch.MSG_MOVE) {
                    it.remove()
                    dropped++
                    return true
                }
            }
            return false
        }

        override fun run() {
            while (!closed) {
                var o: Out? = null
                lock.withLock {
                    while (!closed && queue.isEmpty()) {
                        try {
                            arrival.await(200, TimeUnit.MILLISECONDS)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                            closed = true
                            break
                        }
                    }
                    if (!closed) {
                        o = queue.pollFirst()
                    }
                }
                if (closed) {
                    break
                }
                val frame = o ?: continue
                try {
                    out.write(frame.data)
                    out.flush()
                    written++
                } catch (e: Throwable) {
                    closed = true
                    CpLog.e("CarLife+", "$ch writer exited (" + written
                            + " frames written, " + dropped + " dropped)", e)
                    break
                }
            }
        }

        fun shutdown() {
            closed = true
            lock.withLock {
                queue.clear()
                arrival.signalAll()
            }
        }
    }

    private inner class Tap(private val input: InputStream, private val ch: CarlifeChannel) : InputStream() {

        private var firstLogged = false

        /** 上一次打「累计」的时间 —— 打点要限速，否则它一个人就把 2000 行日志缓冲吃光。 */
        private var lastSummaryAt = 0L
        private var lastSummaryBytes = 0L

        override fun read(): Int {
            val b = input.read()
            if (b >= 0) {
                onRaw(byteArrayOf(b.toByte()), 0, 1)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = input.read(b, off, len)
            if (n > 0) {
                onRaw(b, off, n)
            }
            return n
        }

        /** 原始字节日志限速：每通道头 4KB 带 hex 全打，之后每 100KB 且距上次 ≥10 秒打一条。 */
        private fun onRaw(b: ByteArray, off: Int, n: Int) {
            val counter = rxBytes.getOrPut(ch) { AtomicLong() }
            val total = counter.addAndGet(n.toLong())
            totalRx.addAndGet(n.toLong())
            firstRxAt.putIfAbsent(ch, System.currentTimeMillis())
            if (!firstLogged) {
                firstLogged = true
                lastSummaryAt = System.currentTimeMillis()
                val at = firstRxAt[ch]
                val st = connectedAt[ch]
                val delay = if (at == null || st == null) 0 else at - st
                CpLog.i("RX-RAW", "$ch first byte! " + delay + "ms after connect, +" + n
                        + "B: " + hex(b, off, min(n, 96)))
            } else if (total <= 4096) {
                CpLog.i("RX-RAW", ch.toString() + " +" + n + "B (" + total + "B total): "
                        + hex(b, off, min(n, 64)))
            } else {
                val now = System.currentTimeMillis()
                if (total - lastSummaryBytes >= 102400L && now - lastSummaryAt >= 10_000L) {
                    lastSummaryAt = now
                    lastSummaryBytes = total
                    CpLog.i("RX-RAW", "$ch $total" + "B total")
                }
            }
        }
    }

    companion object {

        /**
         * 监听模式等手机连入的上限。**0 = 无限等**（直到 [stop]）。
         * 2026-12-03 实测：用户在手机端点「连接」可能比车机进投屏页晚几分钟，
         * 短超时会把监听端口关掉、错过手机连入，所以默认无限等。
         * 大于 0 时超时退回主动扫（覆盖「手机自己监听 7240」的 carone 型 App）。
         */
        const val LISTEN_TIMEOUT_MS = 0L

        /**
         * 握手必需的通道。手机端 CarLife+ 只连这 6 条，**不连 DATA:9440**
         * （MD-Lib 端口表：CMD/VIDEO/MEDIA/TTS/VR/TOUCH 六条）。
         */
        @JvmField
        val REQUIRED_CHANNELS: Set<CarlifeChannel> = setOf(
            CarlifeChannel.CMD,
            CarlifeChannel.VIDEO,
            CarlifeChannel.MEDIA,
            CarlifeChannel.TTS,
            CarlifeChannel.VR,
            CarlifeChannel.TOUCH,
        )

        /** 车机侧开场：`08 04 10 00`。不发它，对端全程零字节。 */
        const val MSG_HELLO = 0x18001

        /** 车机元信息（收到 0x10049 后连发三条之一）。 */
        const val MSG_RECEIVER_INFO = 0x18003

        /** 统计信息（含车机渠道号）。 */
        const val MSG_CHANNEL_INFO = 0x18027

        /** MD_INFO 的应答。 */
        const val MSG_MD_INFO_ACK = 0x18048

        /** 手机证明结果。 */
        const val MSG_PROOF_RESULT = 0x1804a

        /** 内容加密能力。 */
        const val MSG_CAPABILITY = 0x18052

        /** 模块开启（0x18028），回 0x10026 的 MD_MODULE_STATUS。 */
        const val MSG_MODULE_OPEN = 0x18028

        /** 我方 RSA 公钥。 */
        const val MSG_RSA_KEY = 0x1806b

        /** 收到加密种子的确认。 */
        const val MSG_SEED_ACK = 0x1806d

        /** 加密就绪 + 视频格式（= CarLife 的 VIDEO_ENCODER_INIT，载荷 `{1:宽, 2:高, 3:帧率}`）。 */
        const val MSG_ENCRYPT_READY = 0x18007

        /** 0x18028 模块控制：官方车机用它暂停/恢复手机音乐模块（切音源语义）。 */
        const val MSG_MODULE_CONTROL = 0x18028

        /** 0x18007 声明的默认期望帧率：30（0.9.50 起对齐官方默认；60 仅作后续可选项）。 */
        const val VIDEO_FPS = 30

        /** VIDEO_INIT_DONE 的应答。 */
        const val MSG_VIDEO_ACK = 0x18009

        /**
         * 0x18003 的四个字段按语义填：平台 / 厂商 / 机型 / 版本。
         * 机型保持中文（Car+ 设备列表显示它）；版本用像 HU SDK 的号，字段填错会被判授权失败。
         */
        const val RECEIVER_PLATFORM = "Android"
        const val RECEIVER_VENDOR = "Baidu"

        /** 机型位。Car+ 的「已连接设备」里显示的就是这个字符串，保持中文。 */
        const val RECEIVER_NAME = "CarOne"

        /** 通道名 / 接收端标识（纯 ASCII，某些对端会把它当 URI 片段拼）。 */
        const val RECEIVER_ID = "carone-receiver"

        /** `CarlifeDeviceInfo.sdk`（field 20）：Android API 级别的字符串，不是版本号。 */
        const val RECEIVER_SDK = "37"

        /** 车机端 CarLife 版本（field 24）；必须发送，缺了会授权失败。 */
        const val RECEIVER_CARLIFE_VERSION = "4.1.9.3"

        /** 车机渠道号（0x18027 第 4 字段）：须匹配 `2\d{7}` 且不为 20000000。 */
        const val RECEIVER_CHANNEL = "20011100"

        /** `CarlifeStatisticsInfo.versionCode` —— 只进统计，手机端不据此判定。 */
        const val RECEIVER_VERSION_CODE = 1

        /** 视频通道的接收缓冲（内核侧）。见 [connect] 里那段注释。 */
        private const val VIDEO_RCVBUF = 4 * 1024 * 1024

        private const val DEFAULT_RCVBUF = 512 * 1024

        private const val RX_VERSION = 0x10002
        private const val RX_MD_INFO = 0x10004
        private const val RX_VIDEO_INIT = 0x10008
        private const val RX_PROOF = 0x10049
        private const val RX_ELIGIBILITY = 0x1004b
        private const val RX_ENCRYPT_READY = 0x10051
        private const val RX_RSA_REQUEST = 0x1006a
        private const val RX_ENCRYPTED_SEED = 0x1006c
        private const val RX_MD_ENCRYPT_READY = 0x1006e

        /**
         * 读超时（毫秒）：一帧没开始读 = 通道安静，读到一半 = 长度字段对不上，通道判死。
         */
        private const val SO_TIMEOUT_MS = 5000

        /** 一轮存活不到这个时间，算「刚连上就被拒」。 */
        private const val QUICK_DEATH_MS = 10_000L

        /** 连续这么多轮快速死亡就停止自动重连（判定 Car+ 在拒绝重复建链）。 */
        private const val QUICK_DEATH_MAX = 3

        /** 这么多秒一个字节都没有，才判定会话已经死了。 */
        private const val IDLE_DEAD_MS = 45_000L

        /** VIDEO 多久没有新字节就算流断：取 20 秒，大于实测最长 IDR 间隔（约 11 秒）。 */
        private const val VIDEO_STALL_MS = 20_000L

        /** CMD 未就绪时的轮询间隔（700ms；次数由 [setMaxCmdAttempts] 决定）。 */
        private const val CMD_RETRY_MS = 700L

        /** 对端模式 CMD 重试上限（8 次 ≈ 5.6 秒），拿不到就退出重扫。 */
        private const val PEER_CMD_ATTEMPTS = 8

        /** 两次网段扫描的间隔（毫秒）。 */
        private const val PEER_RESCAN_MS = 2000L

        /** 半关之后等对端 FIN 的收尾窗口（毫秒）。 */
        private const val BYE_GRACE_MS = 200L

        /** 队列上限。本地回环根本用不到这么大，纯粹是防「对端突然不读」时把内存吃光。 */
        private const val MAX_QUEUE = 240

        private val CHANNEL_COUNT = CarlifeChannel.entries.size

        /** 每收到一个 RX 号，就在日志里标出它在 0.8.4 时序里的位置。 */
        private fun labelOf(id: Int): String = when (id) {
            RX_VERSION -> "version"
            RX_MD_INFO -> "MD_INFO"
            RX_VIDEO_INIT -> "VIDEO_INIT_DONE"
            RX_PROOF -> "phone proof"
            RX_ELIGIBILITY -> "eligibility"
            RX_ENCRYPT_READY -> "encrypt ready"
            RX_RSA_REQUEST -> "RSA request"
            RX_ENCRYPTED_SEED -> "encrypted seed"
            RX_MD_ENCRYPT_READY -> "MD_ENCRYPT_READY"
            0x10018 -> "handshake intermediate"
            0x1001b -> "heartbeat / status"
            0x10022 -> "keepalive"
            0x10026 -> "MD channel status"
            0x10031 -> "status"
            0x10035 -> "bulk data (3KB+)"
            0x10036 -> "small chunk"
            else -> "unclassified"
        }

        /**
         * 解析 0x10026 的通道状态表 `{1:条数,2:重复{1:通道号,2:状态}}`，越界就停手不抛。
         */
        @JvmStatic
        fun describeMdChannels(b: ByteArray?): String {
            if (b == null || b.isEmpty()) {
                return "(empty)"
            }
            val sb = StringBuilder()
            var i = 0
            var count = -1
            while (i < b.size) {
                val at = i
                val tag = b[i++].toInt() and 0xff
                val field = tag ushr 3
                val wire = tag and 7
                if (wire == 0) {
                    val r = readVarint(b, i, b.size)
                    if (r == null) {
                        sb.append(" varint truncated@").append(at)
                        break
                    }
                    i = r[1].toInt()
                    if (field == 1) {
                        count = r[0].toInt()
                    }
                } else if (wire == 2) {
                    val r = readVarint(b, i, b.size)
                    if (r == null) {
                        sb.append(" length truncated@").append(at)
                        break
                    }
                    i = r[1].toInt()
                    val len = r[0]
                    if (len < 0 || len > b.size - i) {
                        sb.append(" bad submessage length(").append(len).append("B)@").append(i)
                            .append(", stop parsing here")
                        break
                    }
                    val end = i + len.toInt()
                    if (field == 2) {
                        var ch = -1
                        var st = -2
                        var j = i
                        while (j < end) {
                            val t2 = b[j++].toInt() and 0xff
                            val f2 = t2 ushr 3
                            if ((t2 and 7) != 0) {
                                break
                            }
                            val v = readVarint(b, j, end)
                            if (v == null) {
                                break
                            }
                            j = v[1].toInt()
                            if (f2 == 1) {
                                ch = v[0].toInt()
                            } else if (f2 == 2) {
                                st = v[0].toInt()
                            }
                        }
                        if (sb.isNotEmpty()) {
                            sb.append(' ')
                        }
                        sb.append(if (ch < 0) "?" else ch.toString()).append('=').append(st)
                    }
                    i = end
                } else if (wire == 5) {
                    i += 4
                } else if (wire == 1) {
                    i += 8
                } else {
                    sb.append(" unknown wire=").append(wire).append('@').append(at)
                    break
                }
            }
            if (count >= 0) {
                sb.insert(0, "$count entries [")
                sb.append(']')
            }
            if (sb.isEmpty()) {
                return hex(b, 0, 48)
            }
            return sb.toString()
        }

        /** 解析 0x10026 的模块表，返回 `[通道号, 状态]`；越界就停手不抛。 */
        @JvmStatic
        fun parseMdModules(b: ByteArray?): List<IntArray> {
            val out = ArrayList<IntArray>()
            if (b == null || b.isEmpty()) {
                return out
            }
            var i = 0
            while (i < b.size) {
                val tag = b[i++].toInt() and 0xff
                val field = tag ushr 3
                val wire = tag and 7
                if (wire == 0) {
                    val r = readVarint(b, i, b.size) ?: break
                    i = r[1].toInt()
                } else if (wire == 2) {
                    val r = readVarint(b, i, b.size) ?: break
                    i = r[1].toInt()
                    val len = r[0]
                    if (len < 0 || len > b.size - i) {
                        break
                    }
                    val end = i + len.toInt()
                    if (field == 2) {
                        var id = -1
                        var st = 0
                        var j = i
                        while (j < end) {
                            val t2 = b[j++].toInt() and 0xff
                            if ((t2 and 7) != 0) {
                                break
                            }
                            val v = readVarint(b, j, end) ?: break
                            j = v[1].toInt()
                            val f2 = t2 ushr 3
                            if (f2 == 1) {
                                id = v[0].toInt()
                            } else if (f2 == 2) {
                                st = v[0].toInt()
                            }
                        }
                        if (id >= 0) {
                            out.add(intArrayOf(id, st))
                        }
                    }
                    i = end
                } else if (wire == 5) {
                    i += 4
                } else if (wire == 1) {
                    i += 8
                } else {
                    break
                }
            }
            return out
        }

        /** 读一个 varint，返回 `[值, 结束下标]`；超界或超 64 位返回 null。 */
        private fun readVarint(b: ByteArray, from: Int, limit: Int): LongArray? {
            var v = 0L
            var shift = 0
            var i = from
            val end = min(limit, b.size)
            while (i < end && shift < 64) {
                val x = b[i++].toInt() and 0xff
                v = v or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) {
                    return longArrayOf(v, i.toLong())
                }
                shift += 7
            }
            return null
        }
        /** 0x10049 的 field1 是手机证明串，只取前 64 字符用于对照。 */
        @JvmStatic
        fun describeProof(b: ByteArray?): String {
            if (b == null || b.size < 2) {
                return "(empty)"
            }
            var i = 0
            while (i < b.size) {
                val tag = b[i++].toInt() and 0xff
                val field = tag ushr 3
                val wire = tag and 7
                if (wire == 0) {
                    while (i < b.size && (b[i++].toInt() and 0x80) != 0) {
                        // skip varint
                    }
                } else if (wire == 2) {
                    var len = 0
                    var shift = 0
                    while (i < b.size) {
                        val x = b[i++].toInt() and 0xff
                        len = len or ((x and 0x7f) shl shift)
                        if (x and 0x80 == 0) {
                            break
                        }
                        shift += 7
                    }
                    val end = min(b.size, i + len)
                    if (field == 1) {
                        val s = String(b, i, end - i, StandardCharsets.UTF_8)
                        return if (s.length > 64) s.substring(0, 64) + "...(" + s.length + " chars)" else s
                    }
                    i = end
                } else if (wire == 5) {
                    i += 4
                } else if (wire == 1) {
                    i += 8
                } else {
                    break
                }
            }
            return "(no field1)"
        }

        /** 解析 0x10008 的 {1:宽, 2:高, 3:帧率}。 */
        @JvmStatic
        fun parseVideoFormat(b: ByteArray?): IntArray? {
            if (b == null) {
                return null
            }
            try {
                var i = 0
                val out = IntArray(4)
                while (i < b.size) {
                    val tag = b[i++].toInt() and 0xff
                    val field = tag ushr 3
                    val wire = tag and 7
                    if (wire != 0) {
                        break
                    }
                    var v = 0
                    var shift = 0
                    while (i < b.size) {
                        val x = b[i++].toInt() and 0xff
                        v = v or ((x and 0x7f) shl shift)
                        if (x and 0x80 == 0) {
                            break
                        }
                        shift += 7
                    }
                    if (field in 1..3) {
                        out[field] = v
                    }
                }
                if (out[1] > 0 && out[2] > 0) {
                    return intArrayOf(out[1], out[2], max(1, out[3]))
                }
            } catch (ignored: Throwable) {
            }
            return null
        }

        /** 是否以 H.264 起始码开头（00 00 01 / 00 00 00 01）。 */
        @JvmStatic
        fun isAnnexB(b: ByteArray?, off: Int): Boolean {
            if (b == null || off + 3 > b.size) {
                return false
            }
            if (b[off].toInt() == 0 && b[off + 1].toInt() == 0 && b[off + 2].toInt() == 1) {
                return true
            }
            return off + 4 <= b.size && b[off].toInt() == 0 && b[off + 1].toInt() == 0
                    && b[off + 2].toInt() == 0 && b[off + 3].toInt() == 1
        }

        @JvmStatic
        fun hex(b: ByteArray?, off: Int, len: Int): String {
            if (b == null || b.isEmpty()) {
                return ""
            }
            val end = min(b.size, off + len)
            val sb = StringBuilder((end - off) * 2)
            for (i in off until end) {
                sb.append(String.format(Locale.ROOT, "%02x", b[i].toInt() and 0xff))
            }
            if (end < b.size) {
                sb.append("…(").append(b.size).append("B)")
            }
            return sb.toString()
        }
    }
}
