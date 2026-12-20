package com.shilapi.xcertplay.media

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import com.shilapi.xcertplay.airplay.AudioStreamCodec

/**
 * 本机音频 HAL 与编解码器实际支持的能力。
 *
 * Ported from DiPlay-Legacy-Android (GPL-3.0). 老 Android 上 Opus 编解码器可能根本不存在，
 * 音频 HAL 也可能拒绝某些 PCM 采样率；这两种失败都没有协议错误，只会表现成无声。
 * 所以向手机宣告格式前必须先探测，不能直接宣告全部能力。
 */
object AudioCodecAvailability {
    private const val TAG = "AudioCodecAvailability"

    @Volatile private var decoderResult: Boolean? = null
    @Volatile private var encoderResult: Boolean? = null

    val opusMediaCodec: Boolean
        get() = decoderResult ?: canCreate(decoder = true).also { decoderResult = it }

    /** 只有 MediaCodec 或软件回退至少有一种可用时，才能向手机宣告 Opus 输出。 */
    val opusDecoder: Boolean
        get() = opusMediaCodec || SoftwareOpusDecoder.available

    /** 当前可用的软件 Opus 后端；没有软件后端时为 null。 */
    val opusSoftwareBackend: String?
        get() = SoftwareOpusDecoder.backend

    val opusEncoder: Boolean
        get() = encoderResult ?: canCreate(decoder = false).also { encoderResult = it }

    /** 本机以指定声道数能播放的 PCM 采样率。 */
    fun playableRates(channels: Int): Set<Int> = AudioStreamCodec.PCM_RATES.filter { rate ->
        measure {
            AudioTrack.getMinBufferSize(
                rate,
                if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        }
    }.toSet()

    /** 本机以指定声道数能录音的 PCM 采样率。 */
    fun recordableRates(channels: Int): Set<Int> = AudioStreamCodec.PCM_RATES.filter { rate ->
        measure {
            AudioRecord.getMinBufferSize(
                rate,
                if (channels >= 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        }
    }.toSet()

    private fun measure(bufferSize: () -> Int): Boolean = try {
        bufferSize() > 0
    } catch (error: Exception) {
        Log.w(TAG, "PCM buffer size query failed", error)
        false
    }

    private fun canCreate(decoder: Boolean): Boolean = try {
        val codec = if (decoder) {
            MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        } else {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        }
        codec.release()
        true
    } catch (error: Exception) {
        Log.i(TAG, "Opus ${if (decoder) "decoder" else "encoder"} unavailable on this ROM", error)
        false
    }
}
