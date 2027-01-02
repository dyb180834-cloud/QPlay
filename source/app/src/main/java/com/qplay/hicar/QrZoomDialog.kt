package com.qplay.hicar

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 二维码放大弹窗（2027-01-02，用户反馈）：
 * 车机（尤其安卓 7.1 的矮屏机）上首页卡片里的二维码只有 150dp，车机扫码扫不上，还有上下被裁剪的情况。
 * 点小二维码弹这个全屏大图：取屏幕短边的 85% 显示，配「点击任意处关闭」的提示。
 * 首页 HiCar 卡片（HomeFragment）与无线连接页（HiCarActivity）共用。
 */
object QrZoomDialog {

    /** 全屏暗底大图显示 [bitmap]，点击任意处关闭。 */
    fun show(context: Context, bitmap: Bitmap) {
        val dm = context.resources.displayMetrics
        val density = dm.density
        // 取屏幕短边的 85%，留出边距；位图本身自带白底静区，再垫一层白底保险。
        val size = (minOf(dm.widthPixels, dm.heightPixels) * 0.85f).toInt()
        val pad = (20 * density).toInt()

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#EE000000"))
        }
        column.addView(
            ImageView(context).apply {
                setImageBitmap(bitmap)
                setBackgroundColor(Color.WHITE)
                val inset = (6 * density).toInt()
                setPadding(inset, inset, inset, inset)
            },
            LinearLayout.LayoutParams(size, size),
        )
        column.addView(
            TextView(context).apply {
                text = "点击任意处关闭"
                setTextColor(Color.parseColor("#BBBBBB"))
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(0, (14 * density).toInt(), 0, 0)
            },
        )

        val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setContentView(column)
        column.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }
}
