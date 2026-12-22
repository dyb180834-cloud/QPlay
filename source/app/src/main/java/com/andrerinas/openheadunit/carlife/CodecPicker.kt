package com.andrerinas.openheadunit.carlife

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import java.util.Locale

/** 挑选 H.264 解码器：按硬件 + Codec2 + 厂商排序，排除别名（避免重复实例）。 */
object CodecPicker {

    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

    /** 厂商硬件解码器名字前缀。 */
    private val VENDOR_MARKS = arrayOf(
        "qti", "qcom", "exynos", "mtk", "mediatek", "hisi", "kirin",
        "amlogic", "nvidia", "intel", "mali", "samsung", "oplus"
    )

    @Volatile
    private var chosen: String? = null

    @Volatile
    private var chosenHw = false

    @Volatile
    private var chosenDesc = "not picked"

    /** 解码器候选及评分。 */
    class Cand(
        @JvmField val name: String,
        @JvmField val hardware: Boolean,
        @JvmField val softwareOnly: Boolean,
        @JvmField val codec2: Boolean,
        @JvmField val score: Int
    ) {
        override fun toString(): String {
            val sb = StringBuilder(name)
            sb.append(if (hardware) " [hw]" else " [sw]")
            if (codec2) {
                sb.append(" [Codec2]")
            }
            if (softwareOnly) {
                sb.append(" [sw-only]")
            }
            sb.append(" score=").append(score)
            return sb.toString()
        }
    }

    /**
     * 解码器评分（纯逻辑，可离线自测）。
     * @param hardware `isHardwareAccelerated()`
     * @param softwareOnly `isSoftwareOnly()`
     * @param name 解码器名字，判 Codec2 / 厂商
     */
    @JvmStatic
    fun score(hardware: Boolean, softwareOnly: Boolean, name: String?): Int {
        var s = 0
        if (hardware && !softwareOnly) {
            s += 1000
        }
        if (softwareOnly) {
            s -= 500
        }
        if (isCodec2(name)) {
            s += 200
        }
        if (isVendor(name)) {
            s += 50
        }
        return s
    }

    @JvmStatic
    fun isCodec2(name: String?): Boolean =
        name != null && (name.startsWith("c2.") || name.contains(".c2."))

    @JvmStatic
    fun isVendor(name: String?): Boolean {
        if (name == null) {
            return false
        }
        val lower = name.lowercase(Locale.ROOT)
        return VENDOR_MARKS.any { lower.contains(it) }
    }

    /** 列出所有能解 H.264 的解码器，按分数从高到低。 */
    @JvmStatic
    fun ranked(): List<Cand> {
        val out = ArrayList<Cand>()
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (!info.isEncoder && supports(info)) {
                    val hw = info.isHardwareAccelerated
                    val sw = info.isSoftwareOnly
                    val n = info.name
                    out.add(Cand(n, hw, sw, isCodec2(n), score(hw, sw, n)))
                }
            }
        } catch (e: Throwable) {
            CpLog.e("DEC", "Failed to enumerate decoders", e)
        }
        out.sortWith { a, b -> b.score.compareTo(a.score) }
        return out
    }

    private fun supports(info: MediaCodecInfo): Boolean {
        try {
            val types = info.supportedTypes ?: return false
            for (t in types) {
                if (MIME.equals(t, ignoreCase = true)) {
                    return !info.isAlias
                }
            }
        } catch (ignored: Throwable) {
        }
        return false
    }

    /** 选中解码器名字；枚举失败返回 null（调用方退回 createDecoderByType）。 */
    @JvmStatic
    @Synchronized
    fun pick(): String? {
        chosen?.let { return it }
        val all = ranked()
        if (all.isEmpty()) {
            CpLog.w("DEC", "No H.264 decoder listed by the system, falling back to createDecoderByType")
            return null
        }
        var best = all[0]
        val hw = all.firstOrNull { it.hardware && !it.softwareOnly }
        if (hw != null) {
            best = hw
        }
        chosen = best.name
        chosenHw = best.hardware && !best.softwareOnly
        chosenDesc = best.toString()
        return chosen
    }

    /** 选中结果（给 HUD / 日志用）。 */
    @JvmStatic
    fun chosenDesc(): String = chosenDesc

    /** 短名字 + 硬/软标记（未选时返回 null）。 */
    @JvmStatic
    fun chosenShort(): String? {
        val n = chosen ?: return null
        return n + (if (chosenHw) " (hw)" else " (sw)")
    }

    /** 打印所有候选解码器。 */
    @JvmStatic
    fun report() {
        val all = ranked()
        if (all.isEmpty()) {
            CpLog.w("DEC", "Decoder list is empty (does this device have any H.264 decoder?)")
            return
        }
        val sb = StringBuilder("Decoder candidates (by score):")
        for (c in all) {
            sb.append("\n    ").append(c)
        }
        CpLog.i("DEC", sb.toString())
        val abi64 = com.qplay.app.AbiCompat.abis64()
        val abi = if (abi64.isEmpty()) {
            "none (32-bit only)"
        } else {
            abi64.joinToString(",")
        }
        CpLog.i(
            "DEC", "Process ABI: " + com.qplay.app.AbiCompat.firstAbi() +
                " | 64-bit ABIs supported by the system: " + abi
        )
        if (!all[0].hardware) {
            CpLog.w(
                "DEC", "★ No hardware decoder available - software decoding only, " +
                    "1080p will heat up and drop frames (CarLife video is H.264 High profile)"
            )
        }
    }

    /** 选中解码器是否为硬件实现。 */
    @JvmStatic
    fun chosenIsHardware(): Boolean = chosenHw
}
