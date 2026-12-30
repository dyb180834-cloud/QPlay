package com.andrerinas.openheadunit.main

import android.content.Context
import com.andrerinas.openheadunit.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 切到 CarLink 档时的一次性说明（2026-12-29 用户要求）。
 *
 * <p>无线 CarLink 已验证正常、不再接收 CarLink 报障；减少群内对着老车机反复排查 10003/10008 的无效反馈。
 * 用 SharedPreferences 持久化，安装后只弹一次，不打断正常连接操作。
 */
object CarLinkSupportNotice {

    private const val PREF = "qplay_support_notices"
    private const val KEY_SHOWN = "carlink_no_feedback_shown"
    private const val KEY_LOG_TAB_SHOWN = "carlink_log_tab_notice_shown"

    @JvmStatic
    fun showOnce(context: Context): Boolean =
        show(context, KEY_SHOWN, "关于无线 CarLink")

    /** 进入「设备信息和日志 → CarLink」页签时独立弹一次（与首页切档的提示互不顶掉）。 */
    @JvmStatic
    fun showOnceOnLogTab(context: Context): Boolean =
        show(context, KEY_LOG_TAB_SHOWN, "CarLink 日志无需反馈")

    private fun show(context: Context, key: String, title: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (prefs.getBoolean(key, false)) return false
        if (!prefs.edit().putBoolean(key, true).commit()) return false
        MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(title)
            .setMessage(
                "目前无线 CarLink 已验证正常，无需反馈，也不再接收 CarLink 的报障日志。\n\n" +
                    "如果无法使用，请升级车机系统或更换手机。\n\n" +
                    "目前只接收 CarLife / CarPlay / HiCar 的日志反馈（QQ 群 1135896563，只接受日志，不接受截图）。"
            )
            .setPositiveButton("知道了", null)
            .show()
        return true
    }
}
