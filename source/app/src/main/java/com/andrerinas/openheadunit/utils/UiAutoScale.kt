package com.andrerinas.openheadunit.utils

import android.content.Context
import android.content.res.Configuration
import android.util.Log
import kotlin.math.sqrt

/**
 * 2026-12-05 用户要求：界面随屏幕大小自动缩放。
 * 车机（~10 寸大屏）按设计密度原样显示；手机（~6 寸屏）同字号相对屏幕显得偏大，
 * 按屏幕对角线英寸自动缩小整体 UI（含文字与布局）。
 *
 * autoFactor 由屏幕物理尺寸推导（与设计基准 9.5 寸对比），
 * 再乘以用户在设置里的手动缩放百分比（默认 100 = 纯自动）。
 */
object UiAutoScale {
    private const val TAG = "UiAutoScale"
    private const val DESIGN_DIAGONAL_INCH = 9.5f
    private const val MIN_FACTOR = 0.70f
    private const val MAX_FACTOR = 1.15f

    @Volatile
    private var cached: Float? = null

    /** 屏幕对角线英寸推导出的自动缩放系数；异常/未知时回落 1.0。 */
    fun autoFactor(context: Context): Float {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            var f = 1f
            try {
                val dm = context.resources.displayMetrics
                val w = dm.widthPixels.toFloat()
                val h = dm.heightPixels.toFloat()
                val dpi = dm.densityDpi.takeIf { it > 0 } ?: 160
                val diagInch = sqrt(w * w + h * h) / dpi
                val swDp = context.resources.configuration.smallestScreenWidthDp
                if (swDp >= 600) {
                    // 车机/平板大屏：densityDpi 虚标会让物理英寸误判成小手机（字体被缩到 0.7x）。
                    // 改用逻辑最小宽度判：大屏基准 1.15，窄逻辑屏保底 1.05，绝不小于 1.0。
                    f = if (swDp < 760) 1.05f else 1.15f
                } else {
                    f = (diagInch / DESIGN_DIAGONAL_INCH).coerceIn(MIN_FACTOR, 1.05f)
                }
            } catch (t: Throwable) {
                f = 1f
            }
            Log.i(TAG, "auto UI scale = " + f + " (设计基准 " + DESIGN_DIAGONAL_INCH + " 寸)")
            cached = f
            return f
        }
    }

    /** 把整体 UI（dp 布局 + sp 文字）按「自动系数 × 手动百分比」缩放后的 Context。 */
    fun wrapContext(context: Context, manualPercent: Int): Context {
        val percent = manualPercent.coerceIn(50, 150) / 100f
        val combined = autoFactor(context) * percent
        if (combined <= 0.02f) return context
        val cfg = Configuration(context.resources.configuration)
        cfg.densityDpi = (cfg.densityDpi * combined).toInt().coerceAtLeast(60)
        return context.createConfigurationContext(cfg)
    }
}
