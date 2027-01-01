package com.andrerinas.openheadunit.carlife

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * CarLife+ 音频播放（2026-12-03 新增）：MEDIA(音乐) / TTS(导航播报) / VR(语音助手)。
 *
 * 实测（无线 CarLife+ 打通后）：MEDIA 通道按 12 字节帧头持续收流，每 10 秒约 1.8MB，
 * 正好等于 48kHz 双声道 16bit PCM 的码率（192KB/s），但当时只在 [account] 里计数、没人播放，
 * 所以「能下一首/暂停，就是没声音」。
 *
 * 报文格式（Baidu CommonParams + PackageHeadAnalyseModule）：
 *   MEDIA 0x30001 MUSIC_INIT (protobuf CarlifeMusicInit: 1=sampleRate 2=channelConfig 3=sampleFormat)
 *         0x30002 MUSIC_STOP / 0x30003 MUSIC_PAUSE / 0x30004 MUSIC_RESUME_PLAY
 *         0x30005 MUSIC_SEEK_TO / 0x30006 MUSIC_DATA (裸 PCM)
 *   TTS   0x40001 INIT / 0x40002 END / 0x40003 DATA
 *   VR    0x50002 INIT / 0x50003 DATA / 0x50004 STOP / 0x50006 INTERRUPT
 * body 在开启内容加密时是 AES/ECB/PKCS5 密文（会话密钥同 CMD），明文/密文首帧自适应判定。
 */
class CarlifeAudio(
    private val channel: CarlifeChannel,
    private val usage: Int,
    private val contentType: Int,
) {

    private val tag = "Audio/" + channel.name

    @Volatile
    private var track: AudioTrack? = null

    @Volatile
    private var sampleRate = 48000
    @Volatile
    private var channels = 2
    @Volatile
    private var bits = 16
    @Volatile
    private var bufferBytes = 0

    /** 0 = 未知，1 = 密文，2 = 明文；首帧 INIT 决定。 */
    @Volatile
    private var crypto = 0

    private val queue = LinkedBlockingQueue<ByteArray>(256)

    /**
     * 未对齐的尾巴：手机端 DATA 包的长度是随机的（不是 4 字节帧的整数倍，实测 4094B），
     * AudioTrack 只接受整帧写入，余数写不进去会一直返回 0 并丢字节 → 声音每隔一会儿就咔一下。
     * 这里把余数留到下一包拼齐再写。
     */
    private var carry: ByteArray = ByteArray(0)

    @Volatile
    private var writer: Thread? = null
    @Volatile
    private var running = true
    @Volatile
    private var playing = false

    /** writer 最近一次拿到数据的时刻（ms）；断供守卫的计时基准。 */
    @Volatile
    private var lastWriteAt = 0L

    /** 断供多久算「数据没了」：超过就暂停轨道防 underrun 噪声。 */
    private val STARVE_PAUSE_MS = 500L

    private val packets = AtomicLong()
    private val bytes = AtomicLong()
    private val dropped = AtomicLong()
    private val stalls = AtomicLong()

    /** 解包失败被丢弃的包数（密文通道里解不出像 PCM 的数据）。 */
    private val decryptFails = AtomicLong()
    private var loggedInit = 0

    /**
     * 载荷模式（会话内一次性决定，修「呲」）：0=未定，1=明文 PCM，2=AES 密文。
     *
     * 旧版逐包在 PKCS5/NoPadding/raw 三个候选里挑「最像 PCM」的那个；响度大、高频多的正常音乐
     * 偶尔会让错误解密的随机字节拿到更小的平滑度分数 → 该包变成一段噪声 burst，听觉就是「呲」。
     * 现在用前 votesToDecide 个包投票定下模式，之后整场固定，杜绝逐包猜错。
     */
    @Volatile
    private var payloadMode = 0
    private var votePlain = 0
    private var voteEnc = 0
    private var votes = 0
    private val votesToDecide = 8

    /** 队列里还没被 writer 取走的字节数（起播前攒 jitter buffer 用）。 */
    private val queuedBytes = AtomicLong()

    /** 起播预缓冲的计时起点（本轮第一包数据到达时刻）。 */
    @Volatile
    private var fillSince = 0L
    private val prebufferTimeoutMs = 600L

    /** 统计打印节流，以及这一周期内相邻两包数据的最大到达间隔（诊断突发发送）。 */
    @Volatile
    private var statsAt = 0L
    @Volatile
    private var lastPktAt = 0L

    /**
     * 距最近一包 PCM 的毫秒数；从未收到包返回 [Long.MAX_VALUE]。
     * 供方控播放/暂停切换判断手机播放状态（2026-12-18）：MEDIA 通道仍在收 PCM = 正在播。
     */
    fun msSinceLastPcm(): Long {
        val at = lastPktAt
        return if (at == 0L) Long.MAX_VALUE else System.currentTimeMillis() - at
    }
    @Volatile
    private var maxGapMs = 0L

    private val lock = Any()

    /** 音频焦点：只在音乐/播报开始时申请一次，stop/release 时放掉。 */
    private var focusRequest: AudioFocusRequest? = null
    @Volatile
    private var hasFocus = false

    // ---------------------------------------------------------------- 入口

    private fun isInit(id: Int) = when (channel) {
        CarlifeChannel.MEDIA -> id == MSG_MEDIA_INIT
        CarlifeChannel.TTS -> id == MSG_NAVI_TTS_INIT
        CarlifeChannel.VR -> id == MSG_VR_AUDIO_INIT
        else -> false
    }

    private fun isData(id: Int) = when (channel) {
        CarlifeChannel.MEDIA -> id == MSG_MEDIA_DATA
        CarlifeChannel.TTS -> id == MSG_NAVI_TTS_DATA
        CarlifeChannel.VR -> id == MSG_VR_AUDIO_DATA
        else -> false
    }

    /** 一帧音频报文（body 已是 CarlifeFrame 剥离 12 字节头后的负载）。 */
    fun onFrame(id: Int, body: ByteArray?, key: ByteArray?) {
        if (!running || body == null || body.isEmpty()) {
            return
        }
        if (isInit(id)) {
            onInit(id, body, key)
            return
        }
        if (isData(id)) {
            onData(body, key)
            return
        }
        onControl(id)
    }

    // ---------------------------------------------------------------- 初始化

    private fun onInit(id: Int, body: ByteArray, key: ByteArray?) {
        var params: IntArray? = null
        var plain = body
        if (crypto != 2 && key != null) {
            val dec = Aes.decrypt(key, body)
            if (dec != null && dec !== body) {
                params = parseInit(dec)
                if (params != null) {
                    crypto = 1
                    plain = dec
                }
            }
        }
        if (params == null) {
            params = parseInit(body)
            if (params != null) {
                crypto = 2
                plain = body
            }
        }
        if (params == null) {
            if (loggedInit < 3) {
                loggedInit++
                CpLog.w(tag, "INIT 0x" + Integer.toHexString(id) + " could not be parsed ("
                        + body.size + "B, head " + hex(body, 0, 24) + ", crypto=" + crypto + ")")
            }
            return
        }
        // 新会话/新 INIT：重新投票决定明文还是密文（上一次会话的结论不能套用）。
        votes = 0
        votePlain = 0
        voteEnc = 0
        if (loggedInit < 3) {
            loggedInit++
            CpLog.i(tag, "INIT: sampleRate=" + params[0] + " channels=" + params[1]
                    + " bits=" + params[2] + " (" + body.size + "B, "
                    + (if (crypto == 1) "AES" else "plaintext") + ", head " + hex(body, 0, 24) + ")")
        }
        applyParams(params[0], params[1], params[2])
    }

    /**
     * 解析 CarlifeMusicInit / CarlifeTTSInit 这类 init protobuf：取字段 1/2/3 的 varint。
     * 认不出（采样率不合理）返回 null，交给调用方换明文/密文再试。
     */
    private fun parseInit(b: ByteArray): IntArray? {
        val vals = HashMap<Int, Int>()
        var i = 0
        while (i < b.size && vals.size < 8) {
            val k = readVarint(b, i) ?: break
            i = k.second
            val key = k.first.toInt()
            val field = key ushr 3
            val wire = key and 7
            when (wire) {
                0 -> {
                    val v = readVarint(b, i) ?: break
                    i = v.second
                    if (field in 1..8) {
                        vals[field] = v.first.toInt()
                    }
                }
                2 -> {
                    val v = readVarint(b, i) ?: break
                    i = v.second + v.first.toInt()
                }
                else -> break
            }
            if (i < 0 || i > b.size) {
                break
            }
        }
        val rate = vals[1] ?: return null
        if (rate < 8000 || rate > 192000) {
            return null
        }
        val ch = vals[2] ?: 2
        val bit = vals[3] ?: 16
        return intArrayOf(rate, if (ch == 1) 1 else 2, if (bit == 8) 8 else 16)
    }

    private fun readVarint(b: ByteArray, start: Int): Pair<Long, Int>? {
        var value = 0L
        var shift = 0
        var i = start
        while (i < b.size && shift < 64) {
            val x = b[i].toInt() and 0xff
            value = value or ((x and 0x7f).toLong() shl shift)
            i++
            if (x and 0x80 == 0) {
                return Pair(value, i)
            }
            shift += 7
        }
        return null
    }

    private fun applyParams(rate: Int, ch: Int, bit: Int) {
        synchronized(lock) {
            if (track != null && rate == sampleRate && ch == channels && bit == bits) {
                return
            }
            sampleRate = rate
            channels = ch
            bits = bit
            carry = ByteArray(0)
            releaseTrackLocked()
            val chMask = if (ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val encoding = if (bit == 8) AudioFormat.ENCODING_PCM_8BIT else AudioFormat.ENCODING_PCM_16BIT
            val min = AudioTrack.getMinBufferSize(rate, chMask, encoding)
            // 缓冲 = max(系统最小 × 4, 1 秒音频)（MEDIA）。原来只有 3×min（raphael 上 120ms），而手机端
            // MEDIA 包是突发到达（几包连发再一个 100ms 空档），120ms 一被抽干就 underrun → 咔哒。
            // 2027-01-01 实测（萌驾车机，44.1k 双声道）：重连初期手机端数据迟迟供不上，0.5s 缓冲被
            // 抽干后混音器持续吐垃圾 = 雪花「滋滋」声（AudioFlinger underruns 25 秒冲到 9 万+），
            // 加到 1s 吸收重连期的抖动；配合下方断供暂停，噪声窗口归零。
            val targetBytes = rate * ch * (bit / 8) / (if (channel == CarlifeChannel.MEDIA) 1 else 2)
            bufferBytes = if (min > 0) maxOf(min * 4, targetBytes) else targetBytes
            val t = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(usage)
                            .setContentType(contentType)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setChannelMask(chMask)
                            .setEncoding(encoding)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (e: Throwable) {
                CpLog.e(tag, "AudioTrack create failed (rate=" + rate + " ch=" + ch
                        + " bits=" + bit + ")", e)
                null
            }
            if (t == null) {
                return
            }
            track = t
            playing = false
            CpLog.i(tag, "AudioTrack ready: " + rate + "Hz " + ch + "ch " + bit + "bit, buffer="
                    + bufferBytes + "B (min=" + min + ")")
            startWriter()
        }
    }

    // ---------------------------------------------------------------- 数据

    private fun onData(body: ByteArray, key: ByteArray?) {
        val now = System.currentTimeMillis()
        if (lastPktAt != 0L) {
            val gap = now - lastPktAt
            if (gap > maxGapMs) {
                maxGapMs = gap
            }
        }
        lastPktAt = now
        val pcm = payload(body, key)
        if (pcm.isEmpty()) {
            return
        }
        // 拼成整帧（channels × bits/8 字节一帧）再入队，余数留给下一包。
        val frameBytes = (channels * (bits / 8)).coerceAtLeast(1)
        var chunk: ByteArray
        synchronized(lock) {
            val buf = if (carry.isEmpty()) pcm else carry + pcm
            val usable = buf.size - buf.size % frameBytes
            if (usable <= 0) {
                carry = buf
                return
            }
            chunk = buf.copyOf(usable)
            carry = if (usable == buf.size) ByteArray(0) else buf.copyOfRange(usable, buf.size)
        }
        // 低延迟：积压太多说明播放端被卡住，丢掉最旧的（宁可卡一下也不要越放越晚）
        if (queue.size > 60) {
            var n = 0
            while (queue.size > 20 && n < 64) {
                queue.poll() ?: break
                n++
            }
            if (n > 0) {
                dropped.addAndGet(n.toLong())
            }
        }
        packets.incrementAndGet()
        bytes.addAndGet(pcm.size.toLong())
        if (queue.offer(chunk)) {
            queuedBytes.addAndGet(chunk.size.toLong())
            if (fillSince == 0L) {
                fillSince = now
            }
        } else {
            dropped.incrementAndGet()
        }
        requestFocusIfNeeded()
        if (statsAt == 0L) {
            statsAt = now
        } else if (now - statsAt >= 5000L) {
            statsAt = now
            // underruns > 0 说明 AudioTrack 缓冲被写空（CPU 抢不过来/数据断档），正是咔哒声来源。
            // maxGap 是这一周期内相邻两包数据的最大到达间隔：远大于单包时长（44.1k/2ch/16bit 的
            // 4096B = 23ms）就说明手机端是突发发送，Track 缓冲必须吃得住这个空档。
            val ur = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                try { track?.underrunCount ?: -1 } catch (ignored: Throwable) { -1 }
            } else -1
            CpLog.i(tag, "audio packets=" + packets.get() + " bytes=" + bytes.get()
                    + " dropped=" + dropped.get() + " stalls=" + stalls.get()
                    + " decryptFails=" + decryptFails.get()
                    + " underruns=" + ur + " queue=" + queue.size + "/" + queuedBytes.get() + "B"
                    + " maxGap=" + maxGapMs + "ms mode=" + payloadMode
                    + " track=" + (track != null) + " focus=" + hasFocus)
            maxGapMs = 0L
        }
    }

    /**
     * 解出 PCM 明文（2026-12-03 修正版）。
     *
     * 实测事实：会话密钥 16B ASCII（如 `1b9ce672-d797-41`）对 CMD 通道是标准 AES/ECB/PKCS5
     * （离线解 0x10008 body 得到 {1920,886,60}，解 0x10026 得到合法 protobuf），但 MEDIA 的
     * DATA 每包固定 4096B，用 PKCS5 解只有 BadPadding —— 因为 4096 正好是 PCM 块大小：
     * 要么是本机按 16 字节硬切的 NoPadding 整块密文，要么干脆就是明文 PCM（首包全 0 即静音）。
     * 所以不再「一次解不开就丢」。解包策略（修「呲」后）：会话开始时用前 votesToDecide 个包
     * 投票（三种候选各算 16bit 采样平滑度，看谁最像 PCM），定下本场是明文还是密文，之后整场固定；
     * 不再逐包改判 —— 逐包猜错一次就会把整包 4096B 变成噪声 burst，听感正是「呲」。
     */
    private fun payload(body: ByteArray, key: ByteArray?): ByteArray {
        if (body.isEmpty()) return body
        if (crypto == 2 || key == null) {
            payloadMode = 1
            return evenLength(body)
        }
        when (payloadMode) {
            1 -> return evenLength(body)
            2 -> {
                if (body.size % 16 == 0) {
                    val pk = Aes.decrypt(key, body)
                    if (pk != null && pk !== body) return evenLength(pk)
                    val raw = Aes.decryptRaw(key, body)
                    if (raw != null && raw !== body) return evenLength(raw)
                }
                decryptFails.incrementAndGet()
                return evenLength(body)
            }
        }
        // 未定模式：只投票，返回值用本包最像 PCM 的候选（不影响最终模式判定）。
        var bestScore = Double.MAX_VALUE
        var best: ByteArray? = null
        var bestPlain = false
        fun consider(cand: ByteArray, isPlain: Boolean) {
            val pcm = evenLength(cand)
            if (pcm.size < 64) return
            val s = pcmScore(pcm)
            if (s < bestScore) {
                bestScore = s
                best = pcm
                bestPlain = isPlain
            }
        }
        if (body.size % 16 == 0) {
            val pk = Aes.decrypt(key, body)
            if (pk != null && pk !== body) consider(pk, false)
            val raw = Aes.decryptRaw(key, body)
            if (raw != null && raw !== body) consider(raw, false)
        }
        consider(body, true)
        val pick = best ?: return ByteArray(0)
        votes++
        if (bestPlain) votePlain++ else voteEnc++
        if (votes >= votesToDecide) {
            payloadMode = if (votePlain >= voteEnc) 1 else 2
            CpLog.i(tag, "payload mode decided: "
                    + (if (payloadMode == 1) "plaintext PCM" else "AES/ECB")
                    + " (votes plain=" + votePlain + " enc=" + voteEnc + ")")
        }
        return pick
    }

    private fun evenLength(b: ByteArray): ByteArray =
            if (b.size % 2 == 0) b else b.copyOf(b.size - 1)

    /**
     * 16bit 小端 PCM 平滑度：平均相邻采样差 / 平均幅度。
     * 静音（全 0）→ 0；正常音乐 → 0.05~0.3；随机字节 → ~1.0。
     */
    private fun pcmScore(pcm: ByteArray): Double {
        val n = pcm.size / 2
        if (n < 2) return Double.MAX_VALUE
        var sum = 0.0
        var delta = 0.0
        var prev = ((pcm[1].toInt() shl 8) or (pcm[0].toInt() and 0xff)).toShort().toInt()
        var i = 1
        while (i < n) {
            val idx = i * 2
            val s = ((pcm[idx + 1].toInt() shl 8) or (pcm[idx].toInt() and 0xff)).toShort().toInt()
            sum += kotlin.math.abs(s)
            delta += kotlin.math.abs(s - prev)
            prev = s
            i++
        }
        return delta / (sum + 64.0 * (n - 1))
    }

    private fun onControl(id: Int) {
        when (id) {
            MSG_MEDIA_PAUSE, MSG_NAVI_TTS_END, MSG_VR_AUDIO_STOP -> pause()
            MSG_MEDIA_RESUME_PLAY -> resume()
            MSG_MEDIA_STOP, MSG_VR_AUDIO_INTERRUPT -> stopAndFlush()
            MSG_MEDIA_SEEK_TO -> flush()
            else -> CpLog.i(tag, "control 0x" + Integer.toHexString(id) + " (ignored)")
        }
    }

    // ---------------------------------------------------------------- 播放

    /** 起播前要攒够多少字节：MEDIA 攒 0.25s（音乐晚一点无所谓、稳更重要），TTS/VR 只攒 50ms（要跟画面）。 */
    private fun prebufferTarget(): Int {
        val bps = sampleRate * channels * (bits / 8)
        return if (channel == CarlifeChannel.MEDIA) bps / 4 else bps / 20
    }

    private fun startWriter() {
        if (writer != null) {
            return
        }
        val w = Thread({
            while (running) {
                // 起播前先攒够 jitter buffer（百度 SDK 的 BufferManager 是攒够 200KB 才开播）：
                // MEDIA 攒 0.25s 音频，最多等 600ms。否则起播第一包就 play()，Track 里只有 23ms
                // 数据，手机端下一包还没到就抽干 → underrun 咔哒。
                if (!playing && track != null) {
                    if (queuedBytes.get() < prebufferTarget()) {
                        if (fillSince == 0L) {
                            fillSince = System.currentTimeMillis()
                        }
                        if (System.currentTimeMillis() - fillSince < prebufferTimeoutMs) {
                            Thread.sleep(10)
                            continue
                        }
                    }
                }
                val data = try {
                    queue.poll(300, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    break
                }
                if (data == null) {
                    if (playing) {
                        // 断供守卫（2027-01-01）：重连初期手机端数据迟迟不到，AudioTrack 继续处于
                        // playing 会被混音器抽干吐垃圾 —— 听感是持续的雪花「滋滋」声（实测 underruns
                        // 25 秒 9 万+）。断供超过 STARVE_PAUSE_MS 就主动暂停：静音远好于噪声，
                        // 数据恢复后走起播预缓冲再续。
                        val idle = System.currentTimeMillis() - lastWriteAt
                        if (idle > STARVE_PAUSE_MS) {
                            synchronized(lock) {
                                try { track?.pause() } catch (ignored: Throwable) { }
                                playing = false
                            }
                            fillSince = 0L
                            stalls.incrementAndGet()
                            CpLog.w(tag, "数据断供 " + idle + "ms，暂停播放防 underrun 噪声（恢复后重新预缓冲）")
                        }
                    }
                    continue
                }
                lastWriteAt = System.currentTimeMillis()
                val t = track ?: continue
                queuedBytes.addAndGet(-data.size.toLong())
                try {
                    if (!playing) {
                        t.play()
                        playing = true
                        lastWriteAt = System.currentTimeMillis()
                    }
                    var off = 0
                    var retries = 0
                    while (off < data.size && running) {
                        val n = t.write(data, off, data.size - off)
                        if (n > 0) {
                            off += n
                            retries = 0
                            continue
                        }
                        if (n < 0) {
                            // 负数 = 播放器失效（track 被释放/设备切换），丢掉这块、重建 track
                            CpLog.w(tag, "AudioTrack.write failed " + n + " (state=" + t.playState
                                    + "), dropping packet and rebuilding track")
                            rebuildTrack()
                            break
                        }
                        // 0 = 这次一个字节都没进去（缓冲满/播放器忙）：小睡后重试，绝不丢掉半包
                        if (++retries == 1) {
                            CpLog.w(tag, "AudioTrack.write 0 at off=" + off + "/" + data.size
                                    + " state=" + t.playState + ", retrying")
                            stalls.incrementAndGet()
                        }
                        if (retries > 400) {
                            CpLog.w(tag, "AudioTrack stalled 400x, dropping rest of packet ("
                                    + (data.size - off) + "B)")
                            dropped.incrementAndGet()
                            break
                        }
                        Thread.sleep(2)
                    }
                } catch (e: Throwable) {
                    CpLog.e(tag, "writer failed, rebuilding track", e)
                    rebuildTrack()
                }
            }
        }, "carlife-audio-" + channel.name)
        w.isDaemon = true
        writer = w
        w.start()
    }

    private fun pause() {
        synchronized(lock) {
            val t = track ?: return
            try {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    t.pause()
                }
            } catch (ignored: Throwable) {
            }
            playing = false
        }
        CpLog.i(tag, "pause")
    }

    private fun resume() {
        val t = track ?: return
        try {
            t.play()
            playing = true
            lastWriteAt = System.currentTimeMillis()
        } catch (e: Throwable) {
            CpLog.w(tag, "resume failed: " + e.message)
        }
        CpLog.i(tag, "resume")
    }

    private fun flush() {
        queue.clear()
        queuedBytes.set(0)
        fillSince = 0L
        synchronized(lock) {
            try {
                track?.pause()
                track?.flush()
            } catch (ignored: Throwable) {
            }
            playing = false
        }
    }

    private fun stopAndFlush() {
        flush()
        CpLog.i(tag, "stop (packets=" + packets.get() + " bytes=" + bytes.get() + ")")
    }

    // ---------------------------------------------------------------- 焦点

    private fun requestFocusIfNeeded() {
        if (hasFocus) {
            return
        }
        val ctx = CarlifeAudioContext.get() ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        hasFocus = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(contentType)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener { }
                    .build()
                focusRequest = req
                am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                val res = am.requestAudioFocus(
                    null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN
                )
                res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        } catch (e: Throwable) {
            CpLog.w(tag, "requestAudioFocus failed: " + e.message)
            false
        }
    }

    private fun abandonFocus() {
        if (!hasFocus) {
            return
        }
        hasFocus = false
        val ctx = CarlifeAudioContext.get() ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (ignored: Throwable) {
        }
    }

    // ---------------------------------------------------------------- 收尾

    /** 丢掉坏掉的 track，按当前参数重建一个（失败就等下一次 INIT）。 */
    private fun rebuildTrack() {
        synchronized(lock) { releaseTrackLocked() }
        playing = false
        applyParams(sampleRate, channels, bits)
    }

    private fun releaseTrackLocked() {
        val t = track ?: return
        track = null
        try {
            t.pause()
            t.flush()
            t.release()
        } catch (ignored: Throwable) {
        }
    }

    /** 保留实例，清状态（重连后重新来）。 */
    fun reset() {
        flush()
        synchronized(lock) { releaseTrackLocked() }
        crypto = 0
        loggedInit = 0
        packets.set(0)
        bytes.set(0)
        dropped.set(0)
    }

    /** 彻底停掉：断开播放线程、放焦点。 */
    fun release() {
        running = false
        val w = writer
        writer = null
        w?.interrupt()
        queue.clear()
        synchronized(lock) { releaseTrackLocked() }
        abandonFocus()
        CpLog.i(tag, "released (packets=" + packets.get() + " bytes=" + bytes.get()
                + " dropped=" + dropped.get() + ")")
    }

    /** 诊断用。 */
    fun stats(): String {
        return channel.name + " packets=" + packets.get() + " bytes=" + bytes.get() +
            " dropped=" + dropped.get() + " queue=" + queue.size + " track=" + (track != null)
    }

    companion object {
        /** 来自 Baidu CommonParams：音乐。 */
        const val MSG_MEDIA_INIT = 0x00030001
        const val MSG_MEDIA_STOP = 0x00030002
        const val MSG_MEDIA_PAUSE = 0x00030003
        const val MSG_MEDIA_RESUME_PLAY = 0x00030004
        const val MSG_MEDIA_SEEK_TO = 0x00030005
        const val MSG_MEDIA_DATA = 0x00030006

        /** 导航播报。 */
        const val MSG_NAVI_TTS_INIT = 0x00040001
        const val MSG_NAVI_TTS_END = 0x00040002
        const val MSG_NAVI_TTS_DATA = 0x00040003

        /** 语音助手。 */
        const val MSG_VR_AUDIO_INIT = 0x00050002
        const val MSG_VR_AUDIO_DATA = 0x00050003
        const val MSG_VR_AUDIO_STOP = 0x00050004
        const val MSG_VR_AUDIO_INTERRUPT = 0x00050006

        private fun hex(b: ByteArray, off: Int, len: Int): String {
            val sb = StringBuilder()
            var i = off
            val end = minOf(b.size, off + len)
            while (i < end) {
                sb.append(String.format("%02x", b[i]))
                i++
            }
            return sb.toString()
        }
    }
}

/** 给 AudioTrack 找 Context（Bridge 启动时塞一次）。 */
object CarlifeAudioContext {
    @Volatile
    private var ctx: Context? = null

    @JvmStatic
    fun set(c: Context) {
        ctx = c.applicationContext
    }

    @JvmStatic
    fun get(): Context? = ctx
}
