package com.andrerinas.openheadunit.utils

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration

/**
 * 「旋转显示」的统一落点（2026-12-03 用户要求）。
 *
 * 方向这件事在 QPlay 里是两份数据，必须一起改：
 *  1. [Settings.homeOrientation] —— App 界面自己横还是竖（首页 / 投屏页）；
 *  2. [Settings.screenOrientation] —— 交给 SDK 的协商画布上报序（见 `ScreenSizePolicy`）。
 *
 * 只改其中一个就会出现「界面转过去了、画面还是老方向」的拉伸错位，所以旋转按钮只调本类。
 *
 * 为什么不用 `setRequestedOrientation` 直接钉死不看设置：重启后 Activity 是新建的，
 * 不落盘就会回到跟随系统 —— 用户看到的又是「转了一下又回去了」。
 */
object ScreenOrientationLock {

    /** 0 = 跟随系统，1 = 横屏，2 = 竖屏（与 [Settings.homeOrientation] 同义）。 */
    const val AUTO = 0
    const val LANDSCAPE = 1
    const val PORTRAIT = 2

    /**
     * 按持久化的偏好给 Activity 上锁。必须在 setContentView 之前调用。
     *
     * @param projectionScope true = 投屏页：优先用 Settings.projectionOrientation
     *                        （0 时跟随 Settings.homeOrientation，即「跟随启动页」）；
     *                        false = App 界面（首页等），只看 Settings.homeOrientation。
     */
    fun apply(activity: Activity, projectionScope: Boolean = false) {
        val forced = Settings(activity).projectionOrientation
        val want = when {
            projectionScope && forced == 1 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            projectionScope && forced == 2 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> when (Settings(activity).homeOrientation) {
                LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        if (activity.requestedOrientation != want) {
            activity.requestedOrientation = want
        }
    }

    /**
     * 横↔竖翻转：写两份设置 + 给当前 Activity 上锁 + 让 SDK 按新画布重新协商。
     *
     * @return true = 现在切成了横屏
     */
    fun toggle(activity: Activity): Boolean {
        val settings = Settings(activity)
        val nowLandscape =
            activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val targetLandscape = !nowLandscape

        settings.homeOrientation = if (targetLandscape) LANDSCAPE else PORTRAIT
        // 2026-12-29 用户反馈「点了旋转显示，里面的投屏没跟着转」：
        // 以前只在 projectionOrientation==0 时才跟着改，第一次旋转后就把它写死成 1/2，
        // 之后再点旋转按钮投屏页就一直停在旧方向。旋转按钮的语义是「界面与投屏画布一起转」，
        // 所以每次都同步更新（设置页单独改的投屏方向会被下一次点旋转按钮覆盖，符合按钮预期）。
        settings.projectionOrientation = if (targetLandscape) 1 else 2
        // 画布跟着转：不写的话投屏仍按旧方向协商，画面会被压扁 / 只占半屏。
        settings.screenOrientation = if (targetLandscape) {
            Settings.ScreenOrientation.LANDSCAPE
        } else {
            Settings.ScreenOrientation.PORTRAIT
        }
        settings.commit()

        val bridge = com.andrerinas.openheadunit.App.provide(activity).icocaBridge
        // 画布在 SDK init 时定死：已经起过链就必须拆掉，下一次连接才会按新方向协商。
        if (bridge.isStarted || bridge.isSdkInitialized()) {
            bridge.reinitForOrientation()
        }

        apply(activity)
        return targetLandscape
    }
}
