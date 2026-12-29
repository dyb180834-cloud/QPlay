package com.andrerinas.openheadunit.main

import android.content.Context
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.Settings
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 首次切换到任意无线连接时的一次性前提提示（2026-12-28 用户要求）。
 *
 * <p>老车机（Android ≤ 5.1、无 Wi-Fi 直连、无 BLE 广播）先天不具备无线能力，却容易
 * 反复按 10003 / 10008 报障。把最低要求前置说明一次，并将「不支持请勿反馈、改用 USB
 * 有线」直接写进提示，减少无效反馈。用 SharedPreferences 持久化，装后只弹一次。
 */
object WirelessCapabilityNotice {

    private const val KEY_SHOWN = "wireless-capability-notice-shown"

    /** @return 是否由本次调用弹出提示（已弹过返回 false）。 */
    fun showOnce(context: Context): Boolean {
        val prefs = context.applicationContext
            .getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SHOWN, false)) return false
        // commit 成功再弹，避免弹窗被系统杀掉后下次又弹；并发时只有一个调用方拿到 true。
        if (!prefs.edit().putBoolean(KEY_SHOWN, true).commit()) return false
        AppLog.i("Home: 首次切换到无线，展示一次性能力前提提示")
        MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle("无线连接前提（仅提示一次）")
            .setMessage(
                "无线投屏要求车机最低系统版本大于 5.1（建议 Android 6.0 及以上），" +
                    "且车机应具备 WiFi 直连（WLAN 直连）、蓝牙与 BLE 广播等功能，才具备无线连接能力。\n\n" +
                    "若车机不支持以上条件，无线功能将无法使用，请勿就此反馈问题——请改用 USB 有线连接。"
            )
            .setPositiveButton("知道了", null)
            .show()
        return true
    }
}
