package com.shilapi.xcertplay.media

import android.util.Log
import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder
import java.io.Closeable

/**
 * 不依赖 MediaCodec 的 Opus 解码器，供完全没有 Opus 的系统（Android 4.4）使用。
 *
 * Ported from DiPlay-Legacy-Android (GPL-3.0). QPlay 没有 libopus 原生库，这里只保留
 * Concentus 纯 Java 后端，避免为了一个兜底解码器再引入 JNI 和 ABI 负担。
 */
class SoftwareOpusDecoder private constructor(
    val channels: Int,
    private val javaDecoder: OpusDecoder,
) : Closeable {
    val backend: String get() = "concentus"

    private var released = false

    /** 返回每声道解码出的样本数；本包没有可输出数据时返回负数。 */
    fun decode(packet: ByteArray, offset: Int, length: Int, output: ShortArray): Int {
        if (released) return NO_DECODER
        // 输出缓冲按 libopus 允许的最大帧长分配，也正好可以当作长度上限。
        val capacity = output.size / channels
        if (capacity < 1 || capacity > MAX_SAMPLES_PER_CHANNEL) return BUFFER_UNUSABLE
        return try {
            javaDecoder.decode(packet, offset, length, output, 0, capacity, false)
        } catch (_: Exception) {
            DECODE_FAILED
        }
    }

    override fun close() {
        released = true
    }

    companion object {
        private const val TAG = "SoftwareOpusDecoder"

        /** 48 kHz 下 120 ms，Opus 定义的最大帧长。 */
        private const val MAX_SAMPLES_PER_CHANNEL = 5760
        private const val NO_DECODER = -1
        private const val BUFFER_UNUSABLE = -2
        private const val DECODE_FAILED = -3

        /** 10 ms 窄带语音：能证明解码器可用的最小帧。 */
        private const val PROBE_RATE = 16000
        private const val PROBE_SAMPLES = 160
        private const val MAX_PACKET_BYTES = 1275

        private val javaAvailable: Boolean by lazy { javaDecodesProbePacket() }

        /** 本机能否在没有 MediaCodec 的情况下解码 Opus。每个进程只探测一次。 */
        val available: Boolean
            get() = javaAvailable

        /** [create] 会使用的后端名，供能力日志使用。 */
        val backend: String?
            get() = if (javaAvailable) "concentus" else null

        fun create(sampleRateHz: Int, channels: Int): SoftwareOpusDecoder? {
            if (!javaAvailable) return null
            val channelCount = maxOf(1, channels)
            val decoder = runCatching { OpusDecoder(sampleRateHz, channelCount) }.getOrNull() ?: return null
            return SoftwareOpusDecoder(channelCount, decoder)
        }

        private fun probePacket(): Pair<ByteArray, Int>? = try {
            val pcm = ShortArray(PROBE_SAMPLES) { (((it % 64) - 32) * 300).toShort() }
            val packet = ByteArray(MAX_PACKET_BYTES)
            val written = OpusEncoder(PROBE_RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP)
                .encode(pcm, 0, pcm.size, packet, 0, packet.size)
            if (written > 0) packet to written else null
        } catch (error: Throwable) {
            Log.i(TAG, "Opus probe packet could not be encoded", error)
            null
        }

        /** Concentus 是纯 Java；真正需要兜住的是运行时能否执行它。 */
        private fun javaDecodesProbePacket(): Boolean {
            val probe = probePacket() ?: return false
            return try {
                val pcm = ShortArray(PROBE_SAMPLES)
                val samples = OpusDecoder(PROBE_RATE, 1)
                    .decode(probe.first, 0, probe.second, pcm, 0, pcm.size, false)
                samples == PROBE_SAMPLES && pcm.any { it != 0.toShort() }
            } catch (error: Throwable) {
                Log.i(TAG, "Concentus decode self-test failed on this runtime", error)
                false
            }
        }
    }
}
