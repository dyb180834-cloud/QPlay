package com.qplay.app

import android.content.Context
import android.os.Build

/**
 * 设备 profile：把机型专属的配置默认值集中在一处，通用代码不再散落设备判断。
 *
 * <p>优先级：**用户显式设置 &gt; profile 默认 &gt; 通用默认**。
 * profile 只提供「默认值」——各配置 getter 在对应偏好键**未写入**时回落到 profile 的值；
 * 用户只要在设置里改过一次就会存进偏好，之后永远优先，profile 不会覆盖用户选择。
 *
 * <p>选择为「自动」（默认）时按 {@code Build.MODEL/MANUFACTURER/FINGERPRINT} 匹配机型；
 * 自动匹配不到的，用户可在「设置 → 车型选择」手动指定。
 */
data class DeviceProfile(
    val id: String,
    val displayName: String,
    /** 投屏帧率默认值（15..60）。 */
    val castFpsDefault: Int = 60,
    /** 投屏编码默认：true=H.265/HEVC，false=H.264。 */
    val castHevcDefault: Boolean = true,
    /** CarLife 默认通道：true=USB 有线，false=无线。 */
    val carlifeWiredDefault: Boolean = true,
    /** 分辨率档只降不升（面板长边已 ≤ 档位时保持原生，不上采样）。 */
    val resolutionNoUpscale: Boolean = false,
    /** 锁定配对码：重播不换码（用户手动刷新才换）。 */
    val pinLock: Boolean = false,
    /** 启动确保 Wi-Fi 开启 + 无线失败后清理残留 P2P 组。 */
    val p2pSelfHeal: Boolean = false,
    /** P2P 连续失败后自动改走车机热点(AP)（仍是无线）。 */
    val apFailover: Boolean = false,
)

object DeviceProfiles {

    private const val PREF = "device_profile"
    private const val KEY_SELECTED = "selected_id"

    /** 「自动」：按机型匹配；匹配不到退通用。 */
    const val AUTO = "auto"

    val GENERIC = DeviceProfile(
        id = "generic",
        displayName = "通用（默认）",
    )

    /**
     * 鼎微 TS7（Spreadtrum SC7731E，Android 8.1，32 位）。
     *
     * <p>实测：ICCOA 的 P2P 组在这台 ROM 上建不起来（10003 卡在 phase 10、phase 20 从不出现），
     * 而 CarLife 无线（车机当 STA 连手机热点）不需要建组。故帧率降到 30、编码默认 H.264、
     * CarLife 默认无线，并启用 P2P 自愈 + AP 兜底 + 锁定配对码。
     */
    val TS7 = DeviceProfile(
        id = "ts7_sc7731e",
        displayName = "鼎微 TS7（SC7731E / Android 8.1）",
        castFpsDefault = 30,
        castHevcDefault = false,
        carlifeWiredDefault = false,
        resolutionNoUpscale = true,
        pinLock = true,
        p2pSelfHeal = true,
        apFailover = true,
    )

    val ALL: List<DeviceProfile> = listOf(GENERIC, TS7)

    fun selectedId(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_SELECTED, AUTO) ?: AUTO

    fun setSelected(ctx: Context, id: String) {
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY_SELECTED, id).apply()
    }

    /** 当前生效的 profile（自动时按机型匹配，匹配不到退通用）。 */
    @JvmStatic
    fun resolve(ctx: Context): DeviceProfile {
        val sel = selectedId(ctx)
        if (sel != AUTO) return ALL.firstOrNull { it.id == sel } ?: GENERIC
        return autoDetect() ?: GENERIC
    }

    private fun autoDetect(): DeviceProfile? {
        val hay = ((Build.MODEL ?: "") + " " + (Build.MANUFACTURER ?: "") + " " +
                (Build.FINGERPRINT ?: "") + " " + (Build.BOARD ?: "")).lowercase()
        if (hay.contains("sc7731e") || hay.contains("sp7731e") || hay.contains("ts7")) return TS7
        return null
    }

    /** 设置页条目当前值文案。 */
    @JvmStatic
    fun currentLabel(ctx: Context): String {
        val sel = selectedId(ctx)
        return if (sel == AUTO) {
            val auto = autoDetect()
            "自动检测" + (auto?.let { "（已匹配：${it.displayName}）" } ?: "（当前通用）")
        } else {
            ALL.firstOrNull { it.id == sel }?.displayName ?: "通用（默认）"
        }
    }
}