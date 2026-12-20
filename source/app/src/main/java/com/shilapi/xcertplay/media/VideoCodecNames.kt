package com.shilapi.xcertplay.media

import android.media.MediaCodecInfo
import android.os.Build
import java.util.Locale

/**
 * 区分厂商硬解码器与 AOSP 软解码器。
 *
 * Ported from DiPlay-Legacy-Android (GPL-3.0). API 29 以下没有 MediaCodecInfo.isSoftwareOnly，
 * 只能靠命名约定判断；老车机的 VPU 能硬解而 CPU 实时解不了，选错就是有画与没画的差别。
 */
internal object VideoCodecNames {
    private val SOFTWARE_PREFIXES = listOf("omx.google.", "c2.android.", "omx.ffmpeg.", "omx.pv.")

    fun isSoftware(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return SOFTWARE_PREFIXES.any { lower.startsWith(it) } || ".sw." in lower
    }

    fun isSoftware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isSoftwareOnly else isSoftware(info.name)
}
