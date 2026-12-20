package com.shilapi.xcertplay.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 案例改自 DiPlay-Legacy-Android（GPL-3.0）的 VideoCodecNamesTest。 */
class VideoCodecNamesTest {
    @Test fun aospAndThirdPartySoftwareCodecsAreRecognised() {
        for (name in listOf(
            "OMX.google.h264.decoder",
            "c2.android.avc.decoder",
            "OMX.ffmpeg.h264",
            "OMX.PV.avcdec",
            "OMX.vendor.sw.avc",
        )) {
            assertTrue(name, VideoCodecNames.isSoftware(name))
        }
    }

    @Test fun vendorHardwareCodecsAreNotMistakenForSoftware() {
        for (name in listOf(
            "OMX.FSL.AVC.Decoder",
            "OMX.fsl.video.dec.avc",
            "OMX.qcom.video.decoder.avc",
            "OMX.Intel.hw_vd.h264",
            "OMX.NVIDIA.h264.decode",
            "OMX.MTK.VIDEO.DECODER.AVC",
            "OMX.rk.video_decoder.avc",
            "OMX.hisi.video.decoder.avc",
        )) {
            assertFalse(name, VideoCodecNames.isSoftware(name))
        }
    }
}
