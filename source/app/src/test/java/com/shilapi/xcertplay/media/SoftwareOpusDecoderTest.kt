package com.shilapi.xcertplay.media

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 案例改自 DiPlay-Legacy-Android（GPL-3.0）的 SoftwareOpusDecoderTest。 */
class SoftwareOpusDecoderTest {
    private fun voicePacket(): Pair<ByteArray, Int> {
        val pcm = ShortArray(160) { (((it % 64) - 32) * 300).toShort() }
        val packet = ByteArray(1275)
        val written = OpusEncoder(16000, 1, OpusApplication.OPUS_APPLICATION_VOIP)
            .encode(pcm, 0, pcm.size, packet, 0, packet.size)
        return packet to written
    }

    @Test fun pureJavaBackendIsAvailableAndNamedForTheReport() {
        assertEquals("concentus", SoftwareOpusDecoder.backend)
        assertTrue(SoftwareOpusDecoder.available)
        val decoder = SoftwareOpusDecoder.create(16000, 1)
        assertNotNull(decoder)
        assertEquals("concentus", decoder!!.backend)
    }

    @Test fun javaBackendDecodesAnOpusPacketIntoPcm() {
        val decoder = SoftwareOpusDecoder.create(16000, 1) ?: return
        val (packet, written) = voicePacket()
        val pcm = ShortArray(160)
        assertEquals(160, decoder.decode(packet, 0, written, pcm))
        assertTrue(pcm.any { it != 0.toShort() })
    }

    @Test fun bufferTooSmallIsRejected() {
        val decoder = SoftwareOpusDecoder.create(16000, 1) ?: return
        val (packet, written) = voicePacket()
        assertTrue(decoder.decode(packet, 0, written, ShortArray(0)) < 0)
        decoder.close()
        assertTrue(decoder.decode(packet, 0, written, ShortArray(160)) < 0)
    }
}
