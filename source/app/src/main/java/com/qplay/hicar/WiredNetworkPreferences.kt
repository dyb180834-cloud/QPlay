package com.qplay.hicar

import android.content.Context
import androidx.core.content.edit

/**
 * 有线连接走哪条路（默认「用户态协议栈」，2026-12-14 起）。改动在下一次连接时生效。任意线程可读写。
 * 移植自 LinkeZhang/OpenHC 0.3.4（2026-12-13 用户要求吸收用户态协议栈有线档）。
 *
 * 两条路的区别（USB 层完全一样，都是 NcmUsbLink）：
 * - **TUN**：要 VPN 授权，手机和车机之间的 IP 包走内核转发，开销小、吞吐高。
 * - **用户态协议栈**：不要任何授权，TCP/IP 由应用自己跑（[com.qplay.hicar.stack.UsbSocketRunner]），
 *   但纯 Kotlin 实现，吞吐和 CPU 占用都不如内核转发。
 */
enum class WiredNetworkMode(val storageValue: String) {
    /** 有 VPN 授权就走 TUN，没有就自动降级到用户态协议栈（默认）。 */
    AUTO("auto"),

    /** 总是走 TUN。没有授权时明确报「需要授权」，不再悄悄降级——车机上有代理类 VPN 应用时选它会冲突。 */
    TUN("tun"),

    /** 总是走用户态协议栈。完全不碰 VPN：车机上常开代理（Clash 之类）时选它，两者不抢。 */
    USER_STACK("user_stack"),
    ;

    companion object {
        fun fromStorage(value: String?): WiredNetworkMode =
            entries.firstOrNull { it.storageValue == value } ?: USER_STACK
    }
}

/**
 * 有线连接方式的选择结果：真正走哪条路，以及为什么。
 *
 * @param userStack true 走用户态协议栈，false 走 TUN。
 * @param reason 给诊断日志的一句话，说明是用户选的还是自动降级的。
 */
data class WiredRoute(val userStack: Boolean, val reason: String)

/** 按设置和 VPN 授权状态决定这次有线连接走哪条路。纯函数，便于测试。 */
object WiredRoutePolicy {

    /**
     * @param mode 设置里选的方式。
     * @param vpnGranted 当前有没有 VPN 授权（[io.github.gcbond.openhc.platform.net.VpnConsent.isGranted]）。
     */
    fun decide(mode: WiredNetworkMode, vpnGranted: Boolean): WiredRoute = when (mode) {
        WiredNetworkMode.USER_STACK ->
            WiredRoute(userStack = true, reason = "设置里指定走用户态协议栈（不碰 VPN）")
        WiredNetworkMode.TUN ->
            WiredRoute(userStack = false, reason = "设置里指定走 TUN")
        WiredNetworkMode.AUTO ->
            if (vpnGranted) {
                WiredRoute(userStack = false, reason = "自动：有 VPN 授权，走 TUN")
            } else {
                WiredRoute(userStack = true, reason = "自动：没有 VPN 授权，降级到用户态协议栈")
            }
    }
}

/**
 * 有线连接方式（单独一个 SharedPreferences 文件，和无线那份分开）。任意线程可读写。
 */
class WiredNetworkPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 启动页选的方式；默认 [WiredNetworkMode.USER_STACK]（2026-12-14 起有线默认免 VPN）。 */
    var mode: WiredNetworkMode
        get() {
            migrateOnce()
            return WiredNetworkMode.fromStorage(prefs.getString(KEY_MODE, null))
        }
        set(value) = prefs.edit { putString(KEY_MODE, value.storageValue) }

    /**
     * 一次性迁移（2026-12-14）：有线默认档从「自动」改成「用户态协议栈（免 VPN）」。
     * 升级前存的是 AUTO / TUN 的老用户，首次读取时统一切到 USER_STACK——否则升级后仍走 TUN、
     * 继续报「VPN 未连接」，和默认档改动不一致。只跑一次，之后按用户手选走。
     */
    private fun migrateOnce() {
        if (prefs.getBoolean(KEY_MIGRATED, false)) return
        val current = WiredNetworkMode.fromStorage(prefs.getString(KEY_MODE, null))
        if (current != WiredNetworkMode.USER_STACK) {
            prefs.edit { putString(KEY_MODE, WiredNetworkMode.USER_STACK.storageValue) }
        }
        prefs.edit { putBoolean(KEY_MIGRATED, true) }
    }

    private companion object {
        const val FILE = "openhc-wired-network"
        const val KEY_MODE = "wired_network_mode"
        const val KEY_MIGRATED = "migrated_to_user_stack"
    }
}