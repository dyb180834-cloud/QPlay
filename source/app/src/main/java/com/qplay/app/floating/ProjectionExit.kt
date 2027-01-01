package com.qplay.app.floating

import android.content.Context
import android.content.Intent
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.Settings

/**
 * 投屏页「下滑/返回」的出口策略。
 *
 * 设置开启时（默认）：直接回系统桌面，不经过 QPlay 主页，也不销毁投屏页 ——
 * 会话与解码器留在后台，用户点悬浮球长按就能回到刚才那块画面。
 * 设置关闭时：沿用原来的「回 QPlay 主页」，由调用方执行。
 */
object ProjectionExit {

    private const val TAG = "QPlay/ProjectionExit"

    /** @return true 表示已经回桌面，调用方不要再执行原来的回主页逻辑。 */
    fun backToDesktop(context: Context): Boolean {
        val on = Settings(context).projectionSwipeToDesktop
        // 无条件诊断：用户报「下滑回 QPlay 而不是桌面」，需要区分是配置读成 false 还是 HOME 启动失败。
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = try {
            context.packageManager.resolveActivity(home, 0)?.activityInfo?.let {
                android.content.ComponentName(it.packageName, it.name).flattenToString()
            }
        } catch (_: Throwable) {
            null
        }
        AppLog.i(
            "$TAG: backToDesktop setting=$on resolved=$resolved display=${try {
                (context as? android.app.Activity)?.window?.decorView?.display?.displayId ?: -1
            } catch (_: Throwable) { -1 }}"
        )
        if (!on) return false
        return try {
            context.startActivity(home)
            AppLog.i("$TAG: projection back → desktop (skip QPlay home)")
            true
        } catch (e: Throwable) {
            AppLog.w("$TAG: HOME failed (${e.javaClass.simpleName}: ${e.message}), falling back to QPlay home")
            false
        }
    }
}
