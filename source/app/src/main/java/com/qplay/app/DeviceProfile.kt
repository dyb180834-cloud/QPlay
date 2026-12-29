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
    /** 投屏编码默认：true=H.265/HEVC，false=H.264。默认 H.264（老车机解码兼容性优先）。 */
    val castHevcDefault: Boolean = false,
    /** CarLife 默认通道：true=USB 有线，false=无线。 */
    val carlifeWiredDefault: Boolean = true,
    /** CarLink 默认通道：true=USB 有线（无线承载不可用的老平台），false=无线。 */
    val carlinkWiredDefault: Boolean = false,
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

    /**
     * Android 4.x 老车机（Dalvik，API < 20）。
     *
     * <p>2026-12-22 群友 4.4 台架（debug 全量日志）实测：无线三条承载全部不可用 ——
     * ① BLE 广播：{@code BluetoothAdapter.getBluetoothLeAdvertiser} 是 API 21+ 方法，4.4
     * 没有，SDK 与兜底广播都发不出任何帧；② Wi-Fi P2P：{@code WifiP2pService} 拿不到
     * 通道（"Channel is null"），ShareLink Open 10 秒超时 → 10003 连败循环；
     * ③ SoftAP：SDK 的 API&lt;30 老路径反射调用的是 API 26+ 才有的
     * {@code IConnectivityManager.startTethering(int, ResultReceiver, boolean, String)}，
     * 4.4 上必抛 NoSuchMethod。手机端「直连」弹不出配对码也是同一根因 —— 手机发现不了车。
     *
     * <p>故默认走 USB 有线（AOA）档：有线档自带「停广播 + 开 USB 检测」语义，正好掐掉
     * 无意义的 10003 重试循环，插线即连。帧率 30、编码 H.264（老 SoC 无 HEVC 解码）、
     * 分辨率不上采样（低性能面板）。无线键未被用户改过时生效；用户显式选过无线则尊重用户。
     */
    val LEGACY44 = DeviceProfile(
        id = "legacy_android4x",
        displayName = "老车机（Android 4.x Dalvik）",
        castFpsDefault = 30,
        castHevcDefault = false,
        carlinkWiredDefault = true,
        resolutionNoUpscale = true,
    )

    val ALL: List<DeviceProfile> = listOf(GENERIC, TS7, LEGACY44)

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
        // Android 4.x（Dalvik）按系统版本一刀切，不认机型：这类车机型号千奇百怪，
        // 而「API < 20」本身就意味着无线承载大概率不完整（见 LEGACY44 注释）。
        if (Build.VERSION.SDK_INT < 20) return LEGACY44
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

    /**
     * 手动选「老车机（Android 4.x Dalvik）」但系统并非 4.x 时的警示；无冲突返回 null。
     *
     * <p>2026-12-28 用户日志实测：A133 / ceres_b6、Android "12" (API 29) 定制 ROM
     * 手动选了 LEGACY44，`carlinkWiredDefault=true` 让 CarLink 停在 USB 有线档、停掉 BLE
     * 广播，而车上并没插数据线 → 既没广播也没线，永远连不上。只提示、不强制改设置
     * （用户在高版本 ROM 上确实可能刻意要用有线档）。
     */
    @JvmStatic
    fun legacy44MismatchWarning(api: Int, release: String): String? = if (api >= 20) {
        "当前系统 Android $release (API $api) 不是 4.x Dalvik；「老车机」档默认走 USB 有线并停止 BLE 广播，" +
            "未插数据线将无法连接。如非刻意要用有线，请改回「自动检测」。"
    } else null

    /** 当前手动档位与系统版本冲突时的警示；「自动检测」不会误配，返回 null。 */
    @JvmStatic
    fun mismatchWarning(ctx: Context): String? =
        legacy44MismatchWarning(Build.VERSION.SDK_INT, Build.VERSION.RELEASE)
            .takeIf { selectedId(ctx) == LEGACY44.id }
}