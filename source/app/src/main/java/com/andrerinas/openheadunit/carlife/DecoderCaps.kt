package com.andrerinas.openheadunit.carlife

import android.media.MediaCodecList
import android.media.MediaFormat

/**
 * 车机 AVC 硬解能力预检。
 *
 * 背景（2027-01-01，1920×1200 16:10 车机用户反馈）：协商画布超出硬解帧宏块上限时
 * （AVC Level ≤4.1 封顶 8192 宏块；1920×1200=9000、2560×1440=14400 超限，1080p=8160 刚好过），
 * configure 能过但永远不吐帧 → 黑屏死路。报 0x18007 前先查一轮，超限自动回落 1920×1080。
 */
object DecoderCaps {

    private const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC

    /** 查询结果缓存（硬解能力进程内不变）。true=确认支持，false=确认超限，null=查不到（放行，保持旧行为）。 */
    @Volatile
    private var cached: Boolean? = null
    private var cachedW = 0
    private var cachedH = 0

    /**
     * 车机上是否存在一个 AVC 解码器支持解码 [w]×[h]。
     * 查询失败（老系统/异常）时返回 true —— 宁可保持旧行为也不要误伤能解的设备。
     */
    @JvmStatic
    fun avcDecodable(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return true
        cached?.let { if (cachedW == w && cachedH == h) return it }
        val result = try {
            var any = false
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                if (!info.supportedTypes.contains(AVC)) continue
                val caps = info.getCapabilitiesForType(AVC)
                val vc = caps.videoCapabilities ?: continue
                any = true
                if (vc.isSizeSupported(w, h)) {
                    cache(w, h, true)
                    return true
                }
            }
            // 一个 AVC 解码器都没有（不太可能）：放行
            if (!any) true else {
                cache(w, h, false)
                false
            }
        } catch (_: Throwable) {
            true
        }
        return result
    }

    private fun cache(w: Int, h: Int, v: Boolean) {
        cached = v
        cachedW = w
        cachedH = h
    }
}
