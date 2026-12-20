package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 案例改自 DiPlay-Legacy-Android 的 AirPlayInfoPlistTest（GPL-3.0），
 * 覆盖 QPlay 新增的按能力计算音频掩码逻辑。
 */
class AirPlayInfoPlistTest {
    private fun config(
        sampleRate: Int = 48_000,
        microphone: Boolean = false,
        microphoneOpus: Boolean = true,
        opusOutput: Boolean = true,
        opusInput: Boolean = true,
        pcmOutputMono: Set<Int> = AudioStreamCodec.PCM_RATES.toSet(),
        pcmOutputStereo: Set<Int> = AudioStreamCodec.PCM_RATES.toSet(),
        pcmInputMono: Set<Int> = AudioStreamCodec.PCM_RATES.toSet(),
    ) = AirPlayConfig(
        deviceName = "test",
        deviceId = "02:00:00:00:00:02",
        btMac = "02:00:00:00:00:02",
        sourceVersion = "366.0",
        main = AirPlayDisplayConfig(widthPixels = 1280, heightPixels = 720),
        entertainmentSampleRate = sampleRate,
        microphone = microphone,
        microphoneOpus = microphoneOpus,
        opusOutputAvailable = opusOutput,
        opusInputAvailable = opusInput,
        pcmOutputMonoRates = pcmOutputMono,
        pcmOutputStereoRates = pcmOutputStereo,
        pcmInputMonoRates = pcmInputMono,
    )

    private fun formats(info: Map<String, Any?>): List<Map<*, *>> =
        (info["audioFormats"] as List<*>).map { it as Map<*, *> }

    private fun output(info: Map<String, Any?>, audioType: String): Int =
        formats(info).first { it["audioType"] == audioType }["audioOutputFormats"] as Int

    private fun input(info: Map<String, Any?>, audioType: String): Int? =
        formats(info).first { it["audioType"] == audioType }["audioInputFormats"] as Int?

    @Test fun defaultCapabilitiesKeepTheFullMasks() {
        val info = AirPlayInfoPlist.build(config())
        assertEquals(0xC3FC, output(info, "media"))
        assertEquals(0xC3FC, output(info, "compatibility"))
        assertEquals(0x7000C3FC, output(info, "default"))
        assertEquals(0x70004154, output(info, "telephony"))
        formats(info).forEach { assertFalse(it.containsKey("audioInputFormats")) }
    }

    @Test fun fortyFourOneConfigUsesThe441MasksAndAacBit() {
        val info = AirPlayInfoPlist.build(config(sampleRate = 44_100, opusOutput = false))
        assertEquals(0xFFC, output(info, "media"))
        assertEquals(0x400000, output(info, "media").let { formats(info).last()["audioOutputFormats"] as Int })
        assertEquals(0x400000, formats(info).last()["audioOutputFormats"] as Int)
        assertEquals(0x400000, formats(info).last { it["type"] == 102 }["audioOutputFormats"] as Int)
    }

    @Test fun restrictedPcmRatesAreAdvertisedPerChannel() {
        val monoOnly = AirPlayInfoPlist.build(
            config(opusOutput = false, pcmOutputMono = setOf(16_000)),
        )
        assertEquals(0x10, output(monoOnly, "telephony"))
        // An empty probe result must fall back to the complete legacy mask, not zero.
        val unknown = AirPlayInfoPlist.build(config(opusOutput = false, pcmOutputMono = emptySet()))
        assertEquals(0x4154, output(unknown, "telephony"))
    }

    @Test fun missingOpusDecoderRemovesOpusFromEveryOutput() {
        val info = AirPlayInfoPlist.build(config(opusOutput = false))
        for (entry in formats(info)) {
            val mask = entry["audioOutputFormats"] as Int
            assertTrue("output $entry still advertises Opus", mask and 0x70000000 == 0)
            assertTrue("output $entry became empty", mask != 0)
        }
        assertEquals(formats(AirPlayInfoPlist.build(config())).size, formats(info).size)
    }

    @Test fun microphoneInputsUseTheDetectedInputCapabilities() {
        val both = AirPlayInfoPlist.build(config(microphone = true))
        assertEquals(0x4154, input(both, "compatibility"))
        assertEquals(0x70004154, input(both, "default"))
        assertEquals(0x70004154, input(both, "telephony"))
        assertEquals(0x70004154, input(both, "speechRecognition"))

        val pcmOnly = AirPlayInfoPlist.build(config(microphone = true, opusInput = false))
        assertEquals(0x4154, input(pcmOnly, "default"))
        assertEquals(0x4154, input(pcmOnly, "telephony"))
        assertEquals(0x4154, input(pcmOnly, "speechRecognition"))
    }

    @Test fun voiceStreamsDropOpusWhenTheHeadUnitCannotSendIt() {
        val info = AirPlayInfoPlist.build(config(microphone = true, opusInput = false))
        assertEquals(0x4154, output(info, "telephony"))
        assertEquals(0x4154, output(info, "speechRecognition"))
        assertEquals(0xC3FC, output(info, "media"))
        assertEquals(0x7000C3FC, output(info, "default"))
    }

    @Test fun legacyMicrophoneOpusFlagStillDisablesDuplexOpus() {
        val info = AirPlayInfoPlist.build(config(microphone = true, microphoneOpus = false))
        assertEquals(0x4154, output(info, "telephony"))
        assertEquals(0x4154, input(info, "telephony"))
        assertEquals(0x4154, input(info, "speechRecognition"))
        assertEquals(0x7000C3FC, output(info, "default"))
    }

    @Test fun audioLatencyTableIncludesTheNewMediaEntry() {
        val info = AirPlayInfoPlist.build(config())
        val latencies = info["audioLatencies"] as List<*>
        assertEquals(10, latencies.size)
        assertTrue(latencies.any { (it as Map<*, *>)["type"] == 102 && it["audioType"] == "media" })
        assertNotNull((info["displays"] as List<*>).singleOrNull())
        assertNull(info["hevcInfo"])
    }
}
