package com.andrerinas.openheadunit.utils

import android.content.Context

/**
 * 投屏模式枚举：首页三选一。
 *
 * - CARLINK：ICCOA CarLink（小米 CarWith / OPPO Car+ / vivo Jovi InCar 等），现有能力
 * - CARLIFE：百度 CarLife+ USB 有线（AOA），手机端使用 CarLife / Car+ 等车联入口
 * - CARPLAY：苹果 CarPlay（iAP2 协议），iPhone 零安装
 *
 * 同一时刻只运行一个投屏会话，切换模式即退出当前会话。
 */
enum class ProjectionMode(val label: String, val description: String) {
    CARLINK("CarLink", "ICCOA 车联（小米/OPPO/vivo）"),
    CARLIFE("CarLife+", "百度 CarLife+（USB 有线）"),
    CARPLAY("CarPlay", "苹果 CarPlay（iPhone）");

    companion object {
        private const val PREFS_KEY = "projection_mode"

        fun fromName(name: String?): ProjectionMode =
            values().firstOrNull { it.name == name } ?: CARLINK

        fun current(context: Context): ProjectionMode =
            fromName(Settings(context).projectionMode)

        fun save(context: Context, mode: ProjectionMode) {
            Settings(context).projectionMode = mode.name
        }
    }
}
