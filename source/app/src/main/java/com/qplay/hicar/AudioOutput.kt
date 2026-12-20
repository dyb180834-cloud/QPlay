package com.qplay.hicar

import android.content.Context
import android.os.SystemClock
import io.github.gcbond.openhc.core.dmsdp.audio.AudioBus
import io.github.gcbond.openhc.core.dmsdp.audio.AudioCodec
import io.github.gcbond.openhc.core.dmsdp.audio.AudioEndReason
import io.github.gcbond.openhc.core.dmsdp.audio.AudioEvent
import io.github.gcbond.openhc.core.dmsdp.audio.AudioPacket
import io.github.gcbond.openhc.core.dmsdp.audio.AudioRoute
import io.github.gcbond.openhc.core.dmsdp.audio.AudioStreamInfo
import io.github.gcbond.openhc.core.dmsdp.audio.AudioStreamListener
import io.github.gcbond.openhc.core.dmsdp.audio.CarAudioFocus
import io.github.gcbond.openhc.core.dmsdp.audio.ControlAudioSupersede
import io.github.gcbond.openhc.core.dmsdp.audio.LaneRouteStickiness
import io.github.gcbond.openhc.core.dmsdp.audio.PcmByteOrder
import io.github.gcbond.openhc.core.dmsdp.audio.PhoneAudioFocus
import io.github.gcbond.openhc.core.dmsdp.audio.PhoneCallPhase
import io.github.gcbond.openhc.platform.log.Log
import io.github.gcbond.openhc.platform.media.AudioFocusController
import io.github.gcbond.openhc.platform.media.AudioFocusPolicy
import io.github.gcbond.openhc.platform.media.AudioPlayer
import io.github.gcbond.openhc.platform.media.AudioTuning
import io.github.gcbond.openhc.platform.media.AudioUsage
import io.github.gcbond.openhc.platform.media.CallVolumeGate
import com.qplay.hicar.AudioPreferences
import java.io.Closeable
import java.util.EnumMap

/**
 * 一次连接的声音出口：接会话的音频回调（都在协议线程上），按数据会话里的每一路（SSRC）和它该放的通道各建一个
 * [AudioPlayer]：媒体、导航、提示与语音、通话各用各的音轨用途，导航放完不影响音乐。调试构建顺带把原始字节和识别结果
 * 写进抓包文件（[AudioCapture]）。日志标签 `OpenHC-Audio`。
 *
 * - 播放器在这一路第一包音频到来时才建（采样参数取自那次数据会话，编码按载荷判断的实际编码），数据会话结束或数据连接断开就关。
 *   识别时判为「不像声音」的载荷不放，免得放出噪声。缓冲参数在连接开始时读一次设置。
 * - 音频焦点（[AudioFocusController]）：手机的焦点消息、各路开始和停止出声、手机的通话状态（来电 / 通话中 / 挂断）和
 *   语音助手状态交给它，它决定申请和放弃；车机别的应用抢走焦点时它让我们压低或静音，并经 [tellPhone] 告诉手机暂停或恢复；
 *   来电和通话中媒体在本地静音，挂断后恢复。
 * - 声明 PCM 时的判定（[AudioEvent.CodecVerdict]）按手机记进设置（[AudioPreferences.recordPcmVerdict]），
 *   「不出声」的手机下次连接改声明 AAC。
 * - 每一路每 [STATS_EVERY] 包记一行统计，带我们这边的延迟拆分。
 */
internal class AudioOutput(
    context: Context,
    private val attemptId: Int,
    /** 无线连接：音乐和导航多垫 [WIRELESS_CUSHION_MILLIS]（[AudioTuning.withCushion]），电话、提示与语音、铃声不垫。 */
    private val wireless: Boolean = false,
    /** 我们是不是在替手机拿着媒体焦点，变化时在焦点线程上回调（媒体按钮会话跟着它建和关）。 */
    private val mediaFocusChanged: (Boolean) -> Unit = {},
    /** 把车机的焦点变化告诉手机（实现方投到协议线程上发）。 */
    private val tellPhone: (CarAudioFocus) -> Unit,
) : AudioStreamListener, Closeable {
    private val app: Context = context.applicationContext ?: context
    private val lock = Any()
    private val prefs = AudioPreferences(app)
    private val tuning: AudioTuning = prefs.playbackTuning()

    /** 抓包到第一次有音频回调时才建（没声明扬声器、手机没要声音的连接不用开线程和文件）。 */
    private var capture: AudioCapture? = null

    /** 一路一个播放器：键是（数据会话、SSRC、通道）。 */
    private val streams = LinkedHashMap<StreamKey, Stream>()
    private val unsupportedSessions = HashSet<String>()

    /** 焦点决定的各用途音量（新建的播放器也照这个设）。 */
    private val volumes = EnumMap<AudioUsage, Float>(AudioUsage::class.java)

    /** 最近一次收到控制连接上的声音的时间（elapsedRealtime）；在 [lock] 里读写。 */
    private var lastControlAudioAt = Long.MIN_VALUE / 2

    /** 最近一次收到数据连接上声音的时间（elapsedRealtime），从没收到过是 [ControlAudioSupersede.NEVER]；在 [lock] 里读写。 */
    private var lastDataAudioAt = ControlAudioSupersede.NEVER

    /** 因为数据连接已经在送、丢掉控制连接那一路声音的包数（只记第一包和统计行）。 */
    private var supersededPackets = 0L
    private var focus: AudioFocusController? = null
    private var closed = false
    private var muted = 0L

    /**
     * 焦点让位：对齐 CarLink 的「让位不反击」（IccoaManager.silentFocusListener）。
     *
     * <p>原策略里系统一抢焦点，OpenHC 就告诉手机 LOST，手机停；手机一按播放又发 REQUEST，我们替它
     * 重申请 GAIN，把原车蓝牙（com.tencent.wecarflow）顶掉；对方再抢回来 —— 三个入口点播放都在
     * 1 秒后暂停，就是这对乒乓。这里把「告诉手机停」和「替手机反击」两层都掐掉，跟 CarLink 一样：
     * 焦点被挤下时只记一笔，手机继续放、车机继续出声，不跟对方抢。
     */
    private val yieldLock = Any()
    private var lastYieldAt = 0L

    /** 被挤下后的冷却期：手机再 REQUEST 也不重申请，给对方（原车蓝牙）留着焦点。 */
    private var yielding = false
    private var callActive = false

    private fun noteYield() {
        synchronized(yieldLock) {
            lastYieldAt = SystemClock.elapsedRealtime()
            yielding = true
        }
    }

    private fun yieldCooling(): Boolean =
        SystemClock.elapsedRealtime() - synchronized(yieldLock) { lastYieldAt } < FOCUS_YIELD_COOLDOWN_MS

    /**
     * 一个播放器对应的一路声音。[lane] 是这一路的编号（[AudioPacket.lane]，见 [AudioBus.lane]）：手机往一路声音里混进
     * 提示音之类时，SSRC 高 16 位的用途会变（例如 1 → 4097、1 → 0），SSRC 的附加标志位也会来回换，这些都还是同一路，
     * 要接着用原来的播放器，不然会同时有两个播放器交替放空。载荷带包尾路号时只按包尾分路。
     *
     * [route] 不参与查找，只用来给日志取名字和记这一路当前的声道：微信语音这类 VoIP 的用途位会在一句话中间
     * 在 2（通话）和 0（不带）之间来回抖，拿 route 当 key 会建出两个播放器、把同一份声音切成两半，
     * 听感是一句话重复好几遍（上游实测踩到）。真的换了声道（例如第 0 路从导航换成语音助手）由 [streamFor] 重建。
     * 移植自 LinkeZhang/OpenHC 0.3.8（2026-12-13）。
     */
    private data class StreamKey(val dataSessionId: String, val lane: Long, val route: AudioRoute = AudioRoute.MEDIA)

    /** 一路声音。[sounding] 跟着播放器的「开始出声 / 放空」走，焦点按它算这个用途还在不在响。 */
    private inner class Stream(val key: StreamKey, val usage: AudioUsage) : AudioPlayer.Listener {
        /** 建出来的时刻（[SystemClock.elapsedRealtime]），用途抖动窗口从这里算。 */
        val bornAt = SystemClock.elapsedRealtime()
        lateinit var player: AudioPlayer
        var packets = 0L
        private var sounding = false
        private var finished = false

        override fun onAudioPlayerEvent(event: AudioPlayer.Event) {
            Log.i(TAG, "[$attemptId] ${label()}播放器：$event")
            when (event) {
                is AudioPlayer.Event.Started, is AudioPlayer.Event.Resumed -> sound(true)
                is AudioPlayer.Event.Starved -> sound(false)
                is AudioPlayer.Event.Failed -> if (event.fatal) sound(false)
                else -> Unit
            }
        }

        /**
         * 播放器线程和关闭它的线程都会调：在这一路的锁里翻状态并交给焦点控制（它只是投递，不阻塞），保证同一路的
         * 开始、停止按顺序到。锁的先后固定是「这一路 → [lock]」，持有 [lock] 时不碰这一路的锁。关掉之后不再算出声。
         */
        @Synchronized
        fun sound(on: Boolean) {
            if (on == sounding || (on && finished)) return
            sounding = on
            // 通话那一路在响时，车机音量键要改成调通话音量（见 [CallVolumeGate]）。跟焦点无关，先报。
            // 移植自 LinkeZhang/OpenHC 0.3.8（2026-12-13 用户要求吸收通话音量键）。
            if (usage == AudioUsage.CALL) CallVolumeGate.setCallTrack(this@AudioOutput, on)
            val controller = focusController() ?: return
            if (on) controller.soundStarted(usage) else controller.soundStopped(usage)
        }

        /** 关掉这一路。不要在持有 [lock] 时调用。 */
        fun finish() {
            synchronized(this) { finished = true }
            sound(false)
            player.close()
        }

        fun label(): String = "${key.route.label}（${AudioBus.laneLabel(key.lane)}）"
    }

    override fun onAudioEvent(event: AudioEvent) {
        Log.i(TAG, "[$attemptId] $event")
        capture()?.onEvent(event)
        when (event) {
            is AudioEvent.PhoneFocus -> onPhoneFocus(event.message)
            is AudioEvent.PhoneCallState -> {
                callActive = event.phase != PhoneCallPhase.IDLE
                val phase = when (event.phase) {
                    PhoneCallPhase.IDLE -> AudioFocusPolicy.CallPhase.IDLE
                    PhoneCallPhase.RINGING -> AudioFocusPolicy.CallPhase.RINGING
                    PhoneCallPhase.ACTIVE -> AudioFocusPolicy.CallPhase.ACTIVE
                    null -> null
                }
                if (phase != null) {
                    // 手机报来电 / 通话中：车机音量键改成调通话音量（见 [CallVolumeGate]）。
                    CallVolumeGate.setCallPhase(this, phase != AudioFocusPolicy.CallPhase.IDLE)
                    focusController()?.callStateChanged(phase)
                }
            }
            is AudioEvent.PhoneVoiceState -> focusController()?.assistantStateChanged(event.active, voiceIsSeparate())
            is AudioEvent.StreamRouted ->
                if (event.unknownUsage) Log.w(TAG, "[$attemptId] SSRC ${event.ssrc} 带的用途 ${event.usage} 不认识，按媒体放")
            is AudioEvent.CodecVerdict -> onVerdict(event)
            is AudioEvent.TransportFallback -> event.phone?.let { phone ->
                prefs.addUdpPhone(phone)
                Log.i(TAG, "[$attemptId] $event；记下这台手机，下次连接直接用 UDP")
            }
            is AudioEvent.Ended -> {
                stopSession(event.stream.dataSessionId, "数据会话结束（${event.reason.label}）")
                // 手机拆掉数据会话就是不放了：焦点一并放掉（通话中的通话焦点除外），它重新出声时会再要；被新的替换时不放。
                // 例外：声音正在走控制连接时（老鸿蒙），手机每隔几秒就拆一次没连上的数据会话，声音却一直在放，这时不放焦点，
                // 焦点跟着控制连接那一路的出声、停声走。只看最近 [CONTROL_AUDIO_ACTIVE_MS] 内有没有收到：纯血鸿蒙只在数据连接
                // 连上前从控制连接送一点，之后照常放焦点。
                if (event.reason == AudioEndReason.PEER_TEARDOWN || event.reason == AudioEndReason.LISTEN_FAILED) {
                    val since = SystemClock.elapsedRealtime() - synchronized(lock) { lastControlAudioAt }
                    if (since > CONTROL_AUDIO_ACTIVE_MS) synchronized(lock) { focus }?.dataSessionEnded()
                }
            }
            is AudioEvent.PeerClosed -> stopSession(event.stream.dataSessionId, "数据连接断开")
            else -> Unit
        }
    }

    override fun onAudioRawData(stream: AudioStreamInfo, data: ByteArray, offset: Int, length: Int) {
        capture()?.onRawData(stream, data, offset, length)
    }

    override fun onAudioPacket(packet: AudioPacket) {
        val stale = ArrayList<Stream>(0)
        try {
            deliver(packet, stale)
        } finally {
            for (stream in stale) stream.finish()
        }
    }

    /** 在 [lock] 里找到（或建好）这一路、送进播放器；要关掉的旧播放器放进 [stale]，由调用方出锁之后关。 */
    private fun deliver(packet: AudioPacket, stale: MutableList<Stream>) {
        synchronized(lock) {
            if (closed) return
            if (!packet.playable) {
                muted++
                if (muted == 1L) Log.w(TAG, "[$attemptId] 载荷不像声音（多半还有一层没解开），静音不放；看分帧识别的日志和抓包")
                return
            }
            val control = packet.stream.dataSessionId.startsWith(AudioStreamInfo.CONTROL_SESSION_ID)
            val now = SystemClock.elapsedRealtime()
            if (control) {
                lastControlAudioAt = now
            } else {
                lastDataAudioAt = now
            }
            // 数据连接已经在送声音时，控制连接那一路送的是同一份声音，丢掉，免得两个播放器各放一遍（见 ControlAudioSupersede）。
            // 移植自 LinkeZhang/OpenHC 0.3.8（2026-12-13）。
            if (ControlAudioSupersede.drop(control, now, lastDataAudioAt)) {
                supersededPackets++
                if (supersededPackets == 1L) {
                    // 之前从控制连接建出来的播放器也一起关掉：它里面还攒着同一份声音的旧数据，留着会继续放一遍。
                    val dup = streams.values.filter { it.key.dataSessionId.startsWith(AudioStreamInfo.CONTROL_SESSION_ID) }
                    // 表是按路号存的（route 不参与查找），所以也要按路号删，不能拿带 route 的 stream.key 去删。
                    for (stream in dup) streams.remove(StreamKey(stream.key.dataSessionId, stream.key.lane))
                    stale += dup
                    Log.i(
                        TAG,
                        "[$attemptId] 数据连接已经在送声音，控制连接那一路是重复的，丢掉不放" +
                            if (dup.isEmpty()) "（累计在统计里）" else "（关掉控制连接的 ${dup.size} 个播放器）",
                    )
                }
                return
            }
            val stream = streamFor(packet, stale) ?: return
            val target = stream.player
            when (packet.codec) {
                AudioCodec.PCM -> target.queuePcm(
                    packet.data, packet.offset, packet.length, packet.byteOrder == PcmByteOrder.BIG_ENDIAN,
                )
                AudioCodec.AAC -> target.queueAac(packet.data, packet.offset, packet.length)
            }
            stream.packets++
            if (stream.packets % STATS_EVERY == 0L) {
                val underruns = target.trackUnderruns?.let { "，音轨欠载 $it 次" } ?: ""
                val dup = if (supersededPackets > 0) "，控制连接重复丢 $supersededPackets 包" else ""
                Log.i(
                    TAG,
                    "[$attemptId] ${stream.label()}已送进播放器 ${stream.packets} 包（静音 $muted$dup）；${target.latency ?: "延迟还没测到"}；" +
                        "起播压回丢 ${target.startTrimmedMillis}ms，削峰丢 ${target.trimmedMillis}ms（${target.trimmedChunks} 块），" +
                        "突发超限丢 ${target.droppedMillis}ms，放空 ${target.starvations} 次$underruns",
                )
            }
        }
    }

    /** 连接结束：停掉播放、放掉焦点、写完抓包。只在调度线程上调用（执行器已经停了，不会再有回调）。 */
    override fun close() {
        val all = synchronized(lock) {
            if (closed) return
            closed = true
            streams.values.toList().also { streams.clear() }
        }
        for (stream in all) stream.finish()
        // 音量键立刻交还系统：连接收尾后不该再拦车机的音量键（移植自 OpenHC 0.3.8）。
        CallVolumeGate.clear(this)
        // 各路的「停止出声」已经投给焦点控制；它在这些之后放掉全部焦点、停线程。
        synchronized(lock) { focus.also { focus = null } }?.close()
        synchronized(lock) { capture }?.close()
    }

    // ---------------- 内部 ----------------

    private fun capture(): AudioCapture? = synchronized(lock) {
        if (closed) return null
        capture ?: AudioCaptureFactory.create(app, attemptId).also { capture = it }
    }

    /** 焦点控制在第一次用到时才建（没有声音的连接不开线程）。连接关掉之后为 null。 */
    private fun focusController(): AudioFocusController? = synchronized(lock) {
        focus ?: if (closed) null else AudioFocusController(app, FocusListener()).also { focus = it }
    }

    private inner class FocusListener : AudioFocusController.Listener {
        override fun onVolume(usage: AudioUsage, volume: Float) {
            // 让位期间 OpenHC 因失焦把媒体压成 0；CarLink 那套是「焦点归别人、音频照放」，
            // 这里同样忽略这次静音，否则手机不停播、车机却没声。来电静音不属于让位，照常生效。
            // 注意 OpenHC 先下发 Volume(MUTED) 再下发 PhoneChange(LOST)，不能等 onPhoneChange 才置位。
            val yieldingMute = volume == 0f && usage == AudioUsage.MEDIA && !callActive
            if (yieldingMute) noteYield()
            val effective = if (yieldingMute) 1f else volume
            if (yieldingMute) Log.i(TAG, "[$attemptId] 焦点让位：媒体静音请求已忽略，保持出声（不抢焦点）")
            synchronized(lock) {
                volumes[usage] = effective
                for (stream in streams.values) if (stream.usage == usage) stream.player.setVolume(effective)
            }
        }

        override fun onPhoneChange(change: AudioFocusPolicy.PhoneChange) {
            // 让位不反击：丢焦点/被压低不再通知手机停下（否则手机一按播放就被我们劝停，1 秒暂停）。
            if (change != AudioFocusPolicy.PhoneChange.GAINED) {
                noteYield()
                Log.i(TAG, "[$attemptId] 焦点让位：$change 已拦下，不告诉手机暂停（对齐 CarLink）")
                return
            }
            synchronized(yieldLock) { yielding = false }
            if (synchronized(lock) { closed }) return
            tellPhone(CarAudioFocus.GAINED)
        }

        override fun onLog(message: String) {
            Log.i(TAG, "[$attemptId] $message")
        }

        override fun onMediaFocus(held: Boolean) {
            mediaFocusChanged(held)
        }
    }

    /**
     * 手机有没有把语音助手（提示与语音）单独分流成一路。
     *
     * 分流时回答在独立的一路上，压低媒体那一路（音乐）才能听清；不分流时提示音、音乐、回答全混在媒体一路，
     * 压低媒体等于把回答自己也压到 30%——实测鸿蒙 NEXT 和 4.2 都不分流，表现就是「助手回答声音很小、
     * 但点击的提示音正常」。所以只有看到真的建出过「提示与语音」的播放器，才算分流。
     * 移植自 LinkeZhang/OpenHC 0.3.8（2026-12-13）。
     */
    private fun voiceIsSeparate(): Boolean = synchronized(lock) {
        streams.values.any { it.usage == AudioUsage.ASSISTANT }
    }

    /**
     * 手机的焦点消息交给焦点控制，带着手机要的焦点类型（不分流的手机播报导航时要的是「短暂、压低别人」，
     * 不能因此长期拿走车机收音机的焦点）。分流消息按它的用途。老式消息（type 1～5）：通话、铃声按各自的用途
     * （它们本来就是单独一路）；别的用途手机不分流时混在媒体里，一律当媒体——只有说的确实是媒体（或用途不明）的放弃
     * 才放媒体焦点，免得别的用途的放弃把音乐的焦点放掉。
     */
    private fun onPhoneFocus(message: PhoneAudioFocus) {
        val route = message.route
        val usage = when {
            message.split -> route?.let { usageOf(it) } ?: return
            route == AudioRoute.CALL || route == AudioRoute.RINGTONE -> usageOf(route)
            else -> AudioUsage.MEDIA
        }
        val controller = focusController() ?: return
        when (message.action) {
            PhoneAudioFocus.Action.REQUEST -> {
                // 冷却期内手机重发 REQUEST 不再替它抢焦点，避免与原车蓝牙互踢。
                if (usage == AudioUsage.MEDIA && yieldCooling()) {
                    Log.i(TAG, "[$attemptId] 焦点让位：忽略手机重发的媒体 REQUEST（冷却 ${FOCUS_YIELD_COOLDOWN_MS}ms，不反击）")
                } else {
                    synchronized(yieldLock) { yielding = false }
                    controller.phoneRequested(usage, AudioFocusPolicy.Gain.ofPhoneFocusType(message.focusType))
                }
            }
            PhoneAudioFocus.Action.ABANDON ->
                if (message.split || usage != AudioUsage.MEDIA || route == null || route == AudioRoute.MEDIA) {
                    controller.phoneAbandoned(usage)
                }
            PhoneAudioFocus.Action.ABANDON_ALL -> controller.phoneAbandonedAll()
            PhoneAudioFocus.Action.POLICY, PhoneAudioFocus.Action.OTHER -> Unit
        }
    }

    private fun onVerdict(event: AudioEvent.CodecVerdict) {
        val phone = event.phone ?: return
        val record = prefs.recordPcmVerdict(phone.key, phone.name, event.verdict, System.currentTimeMillis())
        val outcome = when {
            record.useAac -> "这台手机下次连接改声明 AAC（设置页「声音」里能看到、能恢复）"
            event.verdict.failure -> "连续不出声 ${record.failures} 次，出过声的手机要连续 2 次才改用 AAC"
            else -> "记下：这台手机能用 PCM"
        }
        Log.i(TAG, "[$attemptId] $phone：${event.verdict.label}；$outcome")
    }

    /**
     * 这一路的播放器：没有就建（格式取自数据会话，编码按载荷判断）。放不了的数据会话返回 null。
     * 编码变了的旧播放器从表里拿掉、放进 [stale]（持有 [lock] 时不关它）。
     */
    private fun streamFor(packet: AudioPacket, stale: MutableList<Stream>): Stream? {
        val info = packet.stream
        // 一路声音一个播放器，路号就够（同一路里 SSRC 会变）。route 不参与查找，原因见 StreamKey。
        val laneKey = StreamKey(info.dataSessionId, packet.lane)
        streams[laneKey]?.let { existing ->
            val sameEncoding = existing.player.format.encoding == encodingOf(packet.codec)
            // 微信语音这类 VoIP 会在一句话中间来回切「2 通话」和「0 不带」，规则见 LaneRouteStickiness。
            val route = LaneRouteStickiness.route(
                currentRoute = existing.key.route,
                packetRoute = packet.route,
                usage = packet.usage,
                ageMillis = SystemClock.elapsedRealtime() - existing.bornAt,
            )
            if (sameEncoding && route == existing.key.route) return existing
            streams.remove(laneKey)
            stale += existing
        }
        if (info.dataSessionId in unsupportedSessions) return null
        val encoding = encodingOf(packet.codec)
        if (encoding == AudioPlayer.Encoding.PCM_16 && info.bitsPerSample != 16) {
            return unsupported(info, "只支持 16 位 PCM，手机给的是 ${info.bitsPerSample} 位")
        }
        val format = try {
            AudioPlayer.Format(info.sampleRate, info.channels, encoding)
        } catch (e: IllegalArgumentException) {
            return unsupported(info, e.message ?: "格式不支持")
        }
        val usage = usageOf(packet.route)
        val stream = Stream(laneKey.copy(route = packet.route), usage)
        val cushioned = wireless && (usage == AudioUsage.MEDIA || usage == AudioUsage.NAVIGATION)
        stream.player = AudioPlayer(format, stream, if (cushioned) tuning.withCushion(WIRELESS_CUSHION_MILLIS) else tuning, usage)
        volumes[usage]?.let { stream.player.setVolume(it) }
        streams[laneKey] = stream
        Log.i(
            TAG,
            "[$attemptId] 建播放器：${stream.label()}，$format，音轨用途 ${usage.label}" +
                "（按载荷判断是 ${packet.codec.label}，声明的是 ${info.codec.label}）；${stream.player.tuning}",
        )
        return stream
    }

    private fun unsupported(stream: AudioStreamInfo, why: String): Stream? {
        unsupportedSessions += stream.dataSessionId
        Log.w(TAG, "[$attemptId] 放不了这次的声音：$why")
        return null
    }

    private fun stopSession(dataSessionId: String, why: String) {
        val stopped = synchronized(lock) {
            val gone = streams.values.filter { it.key.dataSessionId == dataSessionId }
            // 表是按路号存的（route 不参与查找），删除也要按路号：拿带 route 的 stream.key 去删，
            // 导航 / 通话 / 助手这些非媒体路会删不掉，留下已关闭的播放器被后面的包复用。
            for (stream in gone) streams.remove(StreamKey(stream.key.dataSessionId, stream.key.lane))
            gone
        }
        for (stream in stopped) {
            stream.finish()
            Log.i(TAG, "[$attemptId] 关播放器：${stream.label()}，$why")
        }
    }

    private companion object {
        const val TAG = "OpenHC-Audio"

        /** 每一路每这么多包记一行统计（媒体 AAC 约 10 秒）。 */
        const val STATS_EVERY = 500L

        /** 无线时音乐和导航多攒的毫秒数：车机扫描 WiFi 时投屏信道一次停 0.1～0.3 秒，留点余量。 */
        const val WIRELESS_CUSHION_MILLIS = 300

        /** 控制连接上的声音这么久之内收到过，就算还在放。 */
        private const val CONTROL_AUDIO_ACTIVE_MS = 1_500L

        /** 焦点让位后不反击的冷却时长，对齐 CarLink 的 4 秒补信号间隔。 */
        private const val FOCUS_YIELD_COOLDOWN_MS = 4_000L

        fun encodingOf(codec: AudioCodec): AudioPlayer.Encoding =
            if (codec == AudioCodec.PCM) AudioPlayer.Encoding.PCM_16 else AudioPlayer.Encoding.AAC

        fun usageOf(route: AudioRoute): AudioUsage = when (route) {
            AudioRoute.MEDIA -> AudioUsage.MEDIA
            AudioRoute.NAVIGATION -> AudioUsage.NAVIGATION
            AudioRoute.VOICE -> AudioUsage.ASSISTANT
            AudioRoute.CALL -> AudioUsage.CALL
            AudioRoute.RINGTONE -> AudioUsage.RINGTONE
        }
    }
}
