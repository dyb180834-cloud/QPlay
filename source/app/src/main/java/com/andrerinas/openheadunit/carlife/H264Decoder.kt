package com.andrerinas.openheadunit.carlife

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.max

/**
 * H.264 硬解码到 Surface（CarLife 通道调试器）：读线程只入队，另开线程喂帧。
 * 按 SPS 真实尺寸配置；输出缓冲必须 releaseOutputBuffer(index, true)，否则卡在第三帧。
 * 解码器出错只会静默不吐帧：自建关键帧 + 卡死看门狗 + 连续重启则上报换 Surface。
 */
class H264Decoder(private val listener: Listener?) {

    interface Listener {
        /** 解码器报出的真实画面尺寸。 */
        fun onVideoSize(w: Int, h: Int)

        fun onFirstFrame()

        fun onError(why: String)

        /**
         * 解码器救不回来（连续重建仍无输出）。
         * @param restarts 已重启次数
         * @param why 最后一次卡死描述
         */
        fun onStall(restarts: Int, why: String) {
        }
    }

    private val queue = ArrayDeque<ByteArray>()
    private val lock = ReentrantLock()
    private val arrival = lock.newCondition()

    @Volatile
    private var running = false

    @Volatile
    private var wantW = 1280

    @Volatile
    private var wantH = 720

    @Volatile
    private var sps: ByteArray? = null

    @Volatile
    private var pps: ByteArray? = null

    @Volatile
    private var surface: Surface? = null

    /**
     * 最近一个完整 IDR，由解码线程在 [submit] 里记；卡死重启时立即重放，不等下一个 IDR。
     */
    @Volatile
    private var wakeAu: ByteArray? = null

    /** 当前实例，只给 [stop] 超时兜底强杀用。 */
    @Volatile
    private var active: MediaCodec? = null

    /**
     * Surface 没了时置位：期间解出的帧直接丢，不还给作废的 BufferQueue。
     */
    @Volatile
    private var surfaceLost = false

    /**
     * 线程代际：start/stop 都 +1，解码线程只认自己那代，防止两根线程同时喂同一个解码器。
     */
    @Volatile
    private var gen = 0

    /**
     * 新解码器还没吃到关键帧：打开闸门后 P 帧在解码器层面直接丢掉。
     */
    @Volatile
    private var needKey = false

    /** 已画过屏幕；attach 后重置以再报一次「第一帧」。 */
    @Volatile
    private var shown = false

    @Volatile
    private var noKeySkipped = 0

    /** 重建太频繁时压一压：在此之前不去建解码器。 */
    @Volatile
    private var openPauseUntil = 0L

    private var thread: Thread? = null

    /** 需要（重新）建解码器。解码线程读、界面线程写。 */
    @Volatile
    private var needOpen = false

    private var reported = false
    private var ptsUs = 0L

    /** 最后一次真正喂进解码器的时刻。 */
    @Volatile
    private var lastFedAt = 0L

    /** 解码线程写、界面线程读，volatile 保证 HUD 不为 0。 */
    @Volatile
    private var fed = 0L

    @Volatile
    private var rendered = 0L

    @Volatile
    private var dropped = 0L

    /**
     * 解出但没上屏的帧（只丢显示、不丢参考，不会花屏）；与 [dropped] 不同。
     */
    @Volatile
    private var skipped = 0L

    /**
     * 整段丢弃、从下一张 IDR 重起步的次数（GOP 级重同步）；正常应恒为 0。
     */
    @Volatile
    private var resyncs = 0L

    private var opens = 0L
    private var restarts = 0L

    /**
     * 卡死看门狗；浏览器模式必须关。
     * 浏览器解到 WebRTC 纹理，releaseOutputBuffer 会被 BufferQueue 顶住，看门狗会误判并无限重建。
     */
    @Volatile
    var stallWatch = true
    private var oversizeLogs = 0
    private var openFailLogs = 0
    private var backlogLogs = 0

    /** 供给/解码节奏统计：每 5 秒一行，定位「卡」到底是没帧、还是解不出。 */
    @Volatile
    private var arrivals = 0L
    private var statsAt = 0L
    private var statsFed = 0L
    private var statsRendered = 0L
    private var statsArrivals = 0L

    fun fed(): Long = fed

    fun rendered(): Long = rendered

    fun dropped(): Long = dropped

    /** 解码了但没上屏的帧数（不影响参考链，不会花屏）。 */
    fun skipped(): Long = skipped

    /** GOP 级重同步次数（应该一直是 0）。 */
    fun resyncs(): Long = resyncs

    /** 已经重建过几次解码器（> 0 说明这条链路抖过）。 */
    fun opens(): Long = opens

    fun isRunning(): Boolean = running && surface != null && !surfaceLost

    /**
     * Surface 没了就地收尾，回来后重建（Codec2 组件已进终态，无法 setOutputSurface 改接）。
     */
    fun onSurfaceGone() {
        if (!running) {
            return
        }
        surfaceLost = true
        stop()
        CpLog.i("DEC", "Surface is gone: decoder shut down, will be recreated on return (key frames carry SPS/PPS)")
    }

    /** 用这个 Surface 开始解码（surfaceCreated / 切换引擎后重新来一次）。 */
    fun start(s: Surface?) {
        stop()
        if (s == null) {
            return
        }
        surface = s
        surfaceLost = false
        shown = false
        needKey = true
        running = true
        needOpen = true
        openPauseUntil = 0
        if (!reported) {
            reported = true
            // 首次起播记录本机 H.264 解码器清单（软解 / 32 位 / 无硬解时才能说清）。
            CodecPicker.report()
        }
        lock.withLock { queue.clear() }
        val wake = wakeAu
        val my = ++gen
        val t = Thread({ loop(my) }, "avc-decode")
        t.isDaemon = true
        t.start()
        thread = t
        CpLog.i("DEC", "Decode thread started (" + max(16, wantW) + "x" + max(16, wantH)
                + ", waiting for the first AU" + (if (wake == null) "" else ", cached key frame "
                + wake.size + "B") + ", surface valid=" + s.isValid() + ")")
    }

    fun stop() {
        running = false
        gen++                                     // 老线程从这一刻起就是「过期代」
        lock.withLock {
            queue.clear()
            arrival.signalAll()
        }
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) {
            // 解码线程最长停在 dequeueInputBuffer(8000) 8ms，join 300ms 足够退出。
            try {
                t.join(300)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (t.isAlive) {
                t.interrupt()
                try {
                    t.join(200)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        val c = active
        if (t == null || !t.isAlive) {
            active = null
            if (c != null) {
                // 线程已退出，主线程兜底释放解码器。
                CpLog.w("DEC", "Decode thread exited but the codec is still attached, releasing it on the main thread")
                releaseQuiet(c)
            }
        } else {
            // 线程还活着（多半卡在 create/configure）：不能在这里 release，否则线程下一次 dequeue 会抛异常并再建一个。
            CpLog.w("DEC", "Decode thread has not exited yet: letting it release the codec itself")
        }
        surface = null
        surfaceLost = false
        needKey = true
    }

    /**
     * 丢掉上一轮会话的全部缓存（关键帧、参数集、待解队列）：断开重连时 SPS/PPS 是另一套，旧 IDR 会让新解码器黑屏。
     */
    fun resetSession() {
        wakeAu = null
        sps = null
        pps = null
        needKey = true
        lock.withLock { queue.clear() }
    }

    /** 从 SPS 读到的真实尺寸；变化超过 8px 才重开解码器。 */
    fun setVideoSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) {
            return
        }
        if (abs(w - wantW) <= 8 && abs(h - wantH) <= 8) {
            return
        }
        wantW = w
        wantH = h
        needOpen = true
        CpLog.i("DEC", "Video size updated to " + w + "x" + h + ", recreating the decoder")
    }

    /** 解析到的参数集，作为 csd-0/csd-1 交给解码器（码流里不带也能起）。 */
    fun setCodecConfig(s: ByteArray?, p: ByteArray?) {
        if (s != null) {
            sps = s
        }
        if (p != null) {
            pps = p
        }
    }

    /** 入队一帧（Annex-B）。不阻塞、不抛异常。 */
    fun feed(au: ByteArray?) {
        if (!running || au == null || au.size < 5) {
            return
        }
        arrivals++
        if (AvcStream.startsWithIdr(au)) {
            // 只缓存以 IDR 开头的 AU（用 isIdr 会缓存「P 尾巴 + IDR」），并补 SPS/PPS：裸 type 5 不吐帧。
            wakeAu = AvcStream.prependParams(au, sps, pps)
        } else if (needKey) {
            // 闸门放在入口不放 submit：否则等关键帧时 P 图会挤满队列触发整段重同步，白等一个 IDR 周期。
            noKeySkipped++
            return
        }
        lock.withLock {
            if (queue.size >= MAX_QUEUE) {
                // 队列满则整段丢弃并关闸等 IDR：绝不丢单帧（P 图是后续参考，丢一张就花到下一个 IDR）。
                val n = queue.size
                // 这一帧自己要是在队列里，也会一起没掉（除非它本身就是关键帧）
                val lost = if (AvcStream.startsWithIdr(au)) n else n + 1
                queue.clear()
                needKey = true
                dropped += lost
                if (backlogLogs++ < 5) {
                    CpLog.w("DEC", "Backlog full (" + n + " frames waiting): dropped the rest of this GOP "
                            + "and waiting for the next IDR - single P-frames must never be dropped "
                            + "(resync " + (resyncs + 1) + ", dropped " + dropped + " so far)")
                }
                resyncs++
            }
            queue.addLast(au)
            arrival.signalAll()
        }
    }


    private fun loop(my: Int) {
        var c: MediaCodec? = null
        var lastOutAt = now()
        var lastInputAt = now()
        var restarts = 0L
        var openFails = 0
        try {
            while (running && my == gen) {
                if (c == null) {
                    // 连续重建退成几秒一次，免得耗尽硬解实例池。
                    val pause = openPauseUntil - now()
                    if (pause > 0) {
                        lock.withLock {
                            try {
                                arrival.await(minOf(pause, 500L), TimeUnit.MILLISECONDS)
                            } catch (e: InterruptedException) {
                                Thread.currentThread().interrupt()
                                return
                            }
                        }
                        continue
                    }
                    c = openNow(my)
                    if (c == null) {
                        openFails++
                        if (openFails == 5) {
                            // Surface 作废时 configure/start 会一直失败，需界面层换新的。
                            notifyStall(2, "the decoder cannot be created at all (the surface is probably dead)")
                        }
                        // 用条件等待而非 sleep，stop() 能立刻叫醒。
                        lock.withLock {
                            try {
                                arrival.await(RETRY_OPEN_MS, TimeUnit.MILLISECONDS)
                            } catch (e: InterruptedException) {
                                Thread.currentThread().interrupt()
                                return
                            }
                        }
                        continue
                    }
                    openFails = 0
                    lastOutAt = now()
                    lastInputAt = lastOutAt
                    lastFedAt = lastOutAt
                    kick(c)
                }
                var au: ByteArray? = null
                lock.withLock {
                    if (queue.isEmpty()) {
                        try {
                            arrival.await(60, TimeUnit.MILLISECONDS)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return
                        }
                    } else {
                        au = queue.pollFirst()
                    }
                }
                if (!running || my != gen) {
                    break
                }
                if (needOpen) {
                    releaseLocal(c)
                    c = null
                    lastOutAt = now()
                    continue
                }
                val t = now()
                if (au != null) {
                    lastInputAt = t
                    if (!submit(c, au)) {
                        releaseLocal(c)
                        c = null
                        lastOutAt = now()
                        continue
                    }
                }
                val r = drain(c)
                if (r < 0) {
                    releaseLocal(c)
                    c = null
                    lastOutAt = now()
                    continue
                }
                if (r > 0) {
                    lastOutAt = t
                    if (restarts > 0) {
                        CpLog.i("DEC", "Rendering again (restarted " + restarts + " times)")
                        restarts = 0
                    }
                }
                val st = now()
                if (st - statsAt >= 5000) {
                    val dt = (st - statsAt) / 1000.0
                    val qsize = lock.withLock { queue.size }
                    CpLog.i("DEC", "stats " + String.format("%.1f", (arrivals - statsArrivals) / dt) + " f/s in, "
                            + String.format("%.1f", (fed - statsFed) / dt) + " f/s fed, "
                            + String.format("%.1f", (rendered - statsRendered) / dt) + " f/s shown | fed=" + fed
                            + " rendered=" + rendered + " skipped=" + skipped
                            + " noKeySkipped=" + noKeySkipped + " dropped=" + dropped
                            + " resyncs=" + resyncs + " restarts=" + restarts + " queue=" + qsize)
                    statsAt = st
                    statsFed = fed
                    statsRendered = rendered
                    statsArrivals = arrivals
                }
                // 看门狗：喂了帧却 STALL_MS 没出画 → 重建。
                // 用 lastFedAt 而非入队时间判：等关键帧时丢 P 帧不算「在喂」，否则反复重建，和等 IDR 打架。
                if (stallWatch && fed > 0 && t - lastOutAt > STALL_MS && t - lastFedAt < 400) {
                    restarts++
                    this.restarts = restarts
                    val why = "${t - lastOutAt}ms without a single frame (fed $fed, " +
                            "rendered $rendered, dropped $dropped)"
                    if (restarts <= 3 || restarts % 10 == 0L) {
                        CpLog.w("DEC", "Decoder stalled: $why - recreating it")
                    }
                    releaseLocal(c)
                    c = null
                    lastOutAt = now()
                    // 队列里多是无参考的 P 帧，清掉让重建后的解码器从新 IDR 起步。
                    resetStream()
                    if (restarts > 5) {
                        openPauseUntil = now() + 3000
                    }
                    if (restarts >= 2) {
                        notifyStall(restarts, why)
                    }
                }
            }
        } catch (e: Throwable) {
            // 本线程未捕获异常会让整个进程闪退：解码出错最多没画面，绝不能带崩应用。
            CpLog.e("DEC", "Decode thread exited unexpectedly (everything else keeps running, the picture stops)", e)
            listener?.onError("decode thread failed: " + e.javaClass.simpleName)
        } finally {
            releaseLocal(c)
        }
    }

    /** 丢掉攒在队列里、还没喂进去的帧（重建解码器之后它们已经没有意义了）。 */
    private fun resetStream() {
        lock.withLock { queue.clear() }
        needKey = true
        noKeySkipped = 0
    }

    /** 通知界面层「解码器自己救不回来了，换 Surface」。同一轮最多喊两次，免得刷屏。 */
    private fun notifyStall(restarts: Long, why: String) {
        if (restarts > 4) {
            return
        }
        val l = listener ?: return
        try {
            l.onStall(restarts.toInt(), why)
        } catch (e: Throwable) {
            CpLog.w("DEC", "Could not report the stall: $e")
        }
    }

    /** 新解码器起来后先喂缓存的关键帧：硬解只认 IDR 起步，没有它就一直是黑的。 */
    private fun kick(c: MediaCodec) {
        var idr = wakeAu
        if (idr == null || idr.size < 5) {
            CpLog.i("DEC", "No replayable key frame at hand - waiting for the next IDR (all P-frames dropped)")
            return
        }
        // 队列里已有新 IDR 就不重放旧的，否则连吃两个 IDR 占满输入缓冲。
        val head = lock.withLock { queue.peekFirst() }
        if (head != null && AvcStream.startsWithIdr(head)) {
            return
        }
        if (!AvcStream.startsWithIdr(idr)) {
            // 缓存里不是从 IDR 开头就扔掉，宁可等新的（否则黑屏死循环）。
            CpLog.w("DEC", "Cached key frame is unusable (does not start with an IDR, "
                    + AvcStream.nalTypes(idr) + "), dropped; waiting for a new one")
            wakeAu = null
            return
        }
        // 参数集可能晚于缓存到达，这里再补一次。
        idr = AvcStream.prependParams(idr, sps, pps) ?: idr
        if (submit(c, idr)) {
            CpLog.i("DEC", "Replaying the cached key frame (" + idr.size + "B, "
                    + AvcStream.nalTypes(idr) + ") to wake up the decoder")
        }
    }

    private fun openNow(my: Int): MediaCodec? {
        val s = surface
        if (s == null || !s.isValid) {
            if (openFailLogs++ < 3) {
                CpLog.w("DEC", "Surface is invalid (null or released), not creating the decoder yet")
            }
            return null
        }
        val name = CodecPicker.pick()
        var c: MediaCodec? = null
        try {
            try {
                c = create(name)
                c.configure(buildFormat(true), s, null, 0)
            } catch (e: Throwable) {
                // 低延迟参数个别机型不认，退回默认配置再试。
                CpLog.w("DEC", "configure with low-latency keys failed, falling back to the default configuration: $e")
                releaseQuiet(c)
                c = create(name)
                c.configure(buildFormat(false), s, null, 0)
            }
            c!!.start()
            if (my != gen) {
                // 建到一半被换代就立刻还回去，避免两块解码器同时挂在 Surface 上。
                releaseQuiet(c)
                return null
            }
            active = c
            needOpen = false
            // 新解码器一律从关键帧起步：闸门关掉前 P 帧不许进解码器。
            needKey = true
            noKeySkipped = 0
            ptsUs = 0
            opens++
            try {
                CpLog.i("DEC", "Decoder started for the " + opens + "th time: " + c!!.name
                        + (if (CodecPicker.chosenIsHardware()) " (hardware)" else " (software)")
                        + " | " + max(16, wantW) + "x" + max(16, wantH)
                        + " | key frames only, P-frames dropped at the gate")
            } catch (ignored: Throwable) {
            }
            return c
        } catch (e: Throwable) {
            if (openFailLogs++ < 3) {
                CpLog.e("DEC", "Could not create the decoder", e)
            }
            releaseQuiet(c)
            if (listener != null && openFailLogs <= 2) {
                listener.onError("cannot create the decoder: " + e.javaClass.simpleName
                        + (if (e.message == null) "" else " " + e.message))
            }
            return null
        }
    }

    /**
     * 解码器配置。
     * @param tuned 带低延迟 + 实时优先级；个别机型不认，外面有回退
     */
    private fun buildFormat(tuned: Boolean): MediaFormat {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, max(16, wantW), max(16, wantH))
        val a = sps
        val b = pps
        if (a != null && b != null) {
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(a))
            fmt.setByteBuffer("csd-1", ByteBuffer.wrap(b))
            CpLog.i("DEC", "Attaching SPS/PPS (" + a.size + "B/" + b.size + "B)")
        }
        if (tuned) {
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                fmt.setInteger(MediaFormat.KEY_PRIORITY, 0)    // 0 = 实时
            } catch (ignored: Throwable) {
            }
        }
        return fmt
    }

    /** @return false 表示解码器已经不可用，调用方必须重建。 */
    private fun submit(c: MediaCodec?, au: ByteArray?): Boolean {
        if (c == null || au == null) {
            return false
        }
        if (needKey) {
            if (!AvcStream.startsWithIdr(au)) {
                // 新解码器先来的 P 帧一律不进：喂进去会让它从此一帧不吐。
                noKeySkipped++
                return true
            }
            needKey = false
            CpLog.i("DEC", "First key frame handed to the decoder (" + au.size + "B, "
                    + AvcStream.nalTypes(au) + ", " + noKeySkipped + " frames dropped before)")
        }
        try {
            var idx = c.dequeueInputBuffer(INPUT_WAIT_US)
            if (idx < 0) {
                // 输入缓冲全占着时先取输出腾地方再试，绝不丢帧：丢 P 图会打断参考链，花到下一个 IDR。
                var tries = 0
                while (idx < 0 && tries < INPUT_RETRIES) {
                    tries++
                    drain(c)
                    idx = c.dequeueInputBuffer(INPUT_WAIT_US)
                }
            }
            if (idx < 0) {
                // 真卡住了就整段丢、从下一张 IDR 重起步，不丢单帧。
                dropToKey("no input buffer after " + (INPUT_RETRIES + 1) + " tries")
                return true
            }
            val ib = c.getInputBuffer(idx) ?: return true
            ib.clear()
            if (au.size <= ib.capacity()) {
                ib.put(au)
                c.queueInputBuffer(idx, 0, au.size, nextPts(), 0)
                fed++
                lastFedAt = now()
                return true
            }
            // 单帧超输入缓冲：按 NAL 拆开喂，必须带 PARTIAL_FRAME 标记，否则每块被当成一张完整的图而花屏。
            val pts = nextPts()
            val nals = splitNals(au)
            var n = 0
            var failed = false
            for (nal in nals) {
                val i2 = if (n == 0) idx else c.dequeueInputBuffer(INPUT_WAIT_US)
                if (i2 < 0) {
                    failed = true
                    break
                }
                val b2 = c.getInputBuffer(i2)
                if (b2 == null) {
                    failed = true
                    break
                }
                b2.clear()
                if (nal.size > b2.capacity()) {
                    failed = true
                    break
                }
                b2.put(nal)
                val last = n == nals.size - 1
                c.queueInputBuffer(i2, 0, nal.size, pts,
                        if (last) 0 else MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)
                n++
            }
            if (n == 0 || failed) {
                if (oversizeLogs++ < 3) {
                    CpLog.w("DEC", "Frame of " + au.size + "B does not fit the input buffer ("
                            + ib.capacity() + "B) - dropping to the next IDR instead of feeding half a picture")
                }
                dropToKey("a frame larger than the input buffer")
            } else {
                fed++
                lastFedAt = now()
            }
            return true
        } catch (e: Throwable) {
            if (oversizeLogs++ < 3) {
                CpLog.e("DEC", "Feeding a frame failed (recreating the decoder)", e)
            }
            return false
        }
    }

    /**
     * 这一段不喂了，整段丢弃并关闸，等下一个 IDR 重新起步（丢单帧会打断参考链，导致花屏）。
     * 可在任意线程调用；队列用 [lock] 保护。
     */
    private fun dropToKey(reason: String) {
        lock.withLock {
            val n = queue.size
            queue.clear()
            dropped += n + 1          // +1 = 手上这张也进不去了
            needKey = true
        }
        resyncs++
        if (resyncs <= 5) {
            CpLog.w("DEC", "Resyncing at the next IDR: " + reason
                    + " (resync " + resyncs + ", dropped " + dropped + " frames so far)")
        }
    }

    @Volatile
    private var ptsStepUs = PTS_STEP_US

    /** 按协商帧率调整 PTS 步长（30fps→33333us，60fps→16667us），避免非低延迟解码器按半速时间轴排帧。 */
    fun setFrameRate(fps: Int) {
        if (fps in 10..120) {
            ptsStepUs = 1_000_000L / fps
        }
    }

    private fun nextPts(): Long {
        ptsUs += ptsStepUs
        return ptsUs
    }

    /**
     * 取走所有完成的输出：一批里只上屏最新一张，其余只丢显示不丢参考（不会花屏）。
     * @return -1 = 解码器已坏；0 = 暂无输出；1 = 出了帧
     */
    private fun drain(c: MediaCodec?): Int {
        if (c == null) {
            return 0
        }
        var any = false
        // 压着未上屏的那张，同批再来就把它丢掉。
        var pending = -1
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val idx = c.dequeueOutputBuffer(info, 0)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    // 上报 crop 后的真实尺寸，不能用 width/height：Codec2 会对齐到 16/32 带 padding，
                    // 用 padding 尺寸判重会导致每个 IDR 都重建解码器。
                    val rawW = if (f.containsKey("width")) f.getInteger("width") else 0
                    val rawH = if (f.containsKey("height")) f.getInteger("height") else 0
                    var w = rawW
                    var h = rawH
                    if (f.containsKey("crop-right") && f.containsKey("crop-bottom")
                            && f.containsKey("crop-left") && f.containsKey("crop-top")) {
                        val cw = f.getInteger("crop-right") - f.getInteger("crop-left") + 1
                        val ch = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1
                        if (cw > 0 && ch > 0 && cw <= rawW && ch <= rawH) {
                            w = cw
                            h = ch
                        }
                    }
                    CpLog.i("DEC", "Output format " + rawW + "x" + rawH
                            + (if (w != rawW || h != rawH) " crop=" + w + "x" + h else ""))
                    if (listener != null && w > 0 && h > 0) {
                        listener.onVideoSize(w, h)
                    }
                    continue
                }
                if (idx < 0) {
                    break                       // TRY_AGAIN_LATER / BUFFERS_CHANGED
                }
                if (info.size == 0) {
                    c.releaseOutputBuffer(idx, false)
                    continue
                }
                any = true
                // Surface 没了就不往作废 BufferQueue 送。
                if (surfaceLost) {
                    c.releaseOutputBuffer(idx, false)
                    continue
                }
                if (pending >= 0) {
                    c.releaseOutputBuffer(pending, false)
                    skipped++
                }
                pending = idx
            }
            if (pending >= 0) {
                c.releaseOutputBuffer(pending, true)
                rendered++
                if (!shown) {
                    shown = true
                    CpLog.i("DEC", "★ First frame rendered on screen")
                    listener?.onFirstFrame()
                }
            }
            return if (any) 1 else 0
        } catch (e: Throwable) {
            CpLog.e("DEC", "Failed to dequeue an output buffer (recreating the decoder)", e)
            return -1
        }
    }

    private fun releaseLocal(c: MediaCodec?) {
        if (c == null) {
            return
        }
        if (active === c) {
            active = null
        }
        try {
            c.stop()
        } catch (e: Throwable) {
            CpLog.w("DEC", "Decoder stop failed (most likely already in the error state): $e")
        }
        try {
            c.release()
        } catch (e: Throwable) {
            CpLog.w("DEC", "Decoder release failed: $e")
        }
    }

    companion object {
        /**
         * 队列上限 24 帧（≈0.8 秒 @30fps）：只吸网络突发；满则整段丢、不丢单帧（丢的是后续 P 图的参考）。
         */
        private const val MAX_QUEUE = 24

        /** 等输入缓冲的时长（微秒）。拿不到就再取输出腾地方，而不是丢帧。 */
        private const val INPUT_WAIT_US = 8_000L

        /** 重试几次还拿不到输入缓冲才算「解码器卡住」，转去做 GOP 级重同步。 */
        private const val INPUT_RETRIES = 2

        /** 解码器建不起来时的冷却时间（再收到帧才重试，不空转）。 */
        private const val RETRY_OPEN_MS = 700L

        /**
         * 卡死判据：最近 400ms 还在喂帧，却已 STALL_MS 没有输出（流本身停了不该重建）。
         */
        private const val STALL_MS = 1500L

        /** 单帧 PTS 步长 33ms（30fps；只要单调递增，不求音画同步）。 */
        private const val PTS_STEP_US = 33_333L

        /** 按名字创建；名字为空时退回系统默认选择。 */
        @Throws(IOException::class)
        private fun create(name: String?): MediaCodec {
            if (name == null || name.isEmpty()) {
                return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            return MediaCodec.createByCodecName(name)
        }

        private fun releaseQuiet(c: MediaCodec?) {
            if (c == null) {
                return
            }
            try {
                c.stop()
            } catch (ignored: Throwable) {
            }
            try {
                c.release()
            } catch (ignored: Throwable) {
            }
        }

        private fun now(): Long = System.currentTimeMillis()

        /** Annex-B → NAL 列表（每个 NAL 自带 4 字节起始码）。 */
        @JvmStatic
        fun splitNals(annexB: ByteArray): MutableList<ByteArray> {
            val out = ArrayList<ByteArray>()
            for (r in AvcStream.nals(annexB)) {
                val one = ByteArray(r[1] + 4)
                one[3] = 1
                System.arraycopy(annexB, r[0], one, 4, r[1])
                out.add(one)
            }
            return out
        }
    }
}
