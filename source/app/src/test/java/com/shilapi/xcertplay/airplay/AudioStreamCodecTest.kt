package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** AudioStreamCodec 的格式位与 PCM 采样率表（QPlay 移植新增部分）。 */
class AudioStreamCodecTest {
    @Test fun pcmRatesMatchTheKnownRateSet() {
        assertEquals(
            listOf(8_000, 16_000, 24_000, 32_000, 44_100, 48_000),
            AudioStreamCodec.PCM_RATES.toList(),
        )
        assertEquals(8_000, AudioStreamCodec.PCM_RATES.first())
        assertEquals(48_000, AudioStreamCodec.PCM_RATES.last())
    }

    @Test fun formatBitRoundTripsEveryPcmFormat() {
        val monoBits = mapOf(
            8_000 to 0x4,
            16_000 to 0x10,
            24_000 to 0x40,
            32_000 to 0x100,
            44_100 to 0x400,
            48_000 to 0x4000,
        )
        for ((rate, monoBit) in monoBits) {
            assertEquals(monoBit, AudioStreamCodec.formatBit(rate, 1))
            assertEquals(monoBit shl 1, AudioStreamCodec.formatBit(rate, 2))
            assertEquals(rate, AudioStreamCodec.fromFormatBits(monoBit.toLong(), 100, "media").sampleRate)
            assertEquals(1, AudioStreamCodec.fromFormatBits(monoBit.toLong(), 100, "media").channels)
        }
    }

    @Test fun unknownRatesAndChannelCountsReturnNull() {
        assertNull(AudioStreamCodec.formatBit(96_000, 1))
        assertNull(AudioStreamCodec.formatBit(48_000, 3))
        assertNull(AudioStreamCodec.formatBit(0, 1))
    }
}
