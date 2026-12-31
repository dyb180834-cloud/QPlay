package com.andrerinas.openheadunit.main

import android.content.Context
import android.text.InputFilter
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.Toast
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.Settings
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qplay.app.ScreenSizePolicy

/**
 * 自定义投屏分辨率（宽 × 高）输入框，CarLink 分辨率档「自定义」共用。
 *
 * 只作用于报给 ICCOA SDK 的协商画布（UCarConfig），**不影响 QPlay 自身界面**；
 * 保存后走 `reinitForResolution()` 重建 SDK，下次连接按新画布协商生效。
 */
object CastResolutionCustomDialog {

    /**
     * @param onApplied 保存成功（settings 已写入、SDK 已标记重建）后回调
     * @param onDismiss 对话框结束回调，参数 applied = 是否真的保存了
     */
    fun show(
        ctx: Context,
        settings: Settings,
        onApplied: (Int, Int) -> Unit,
        onDismiss: (Boolean) -> Unit = {}
    ) {
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_cast_resolution_custom, null)
        val wInput = view.findViewById<EditText>(R.id.cast_custom_w)
        val hInput = view.findViewById<EditText>(R.id.cast_custom_h)
        val digits = InputFilter { src, _, _, _, _, _ ->
            val sb = StringBuilder()
            for (c in src) if (c.isDigit()) sb.append(c)
            sb.toString()
        }
        wInput.filters = arrayOf(digits, InputFilter.LengthFilter(4))
        hInput.filters = arrayOf(digits, InputFilter.LengthFilter(4))
        wInput.setText(settings.castCustomWidth.coerceIn(ScreenSizePolicy.CUSTOM_MIN, ScreenSizePolicy.CUSTOM_MAX).toString())
        hInput.setText(settings.castCustomHeight.coerceIn(ScreenSizePolicy.CUSTOM_MIN, ScreenSizePolicy.CUSTOM_MAX).toString())
        wInput.setSelection(wInput.text.length)

        val dialog = MaterialAlertDialogBuilder(ctx, R.style.DarkAlertDialog)            .setTitle(R.string.cast_res_custom_title)
            .setView(view)
            .setPositiveButton(R.string.cast_res_custom_ok, null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> onDismiss(false) }
            .setOnCancelListener { onDismiss(false) }
            .show()
        // 自己接管确定按钮：非法输入时保留对话框让用户改，不直接关掉。
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val w = wInput.text?.toString()?.trim()?.toIntOrNull() ?: 0
            val h = hInput.text?.toString()?.trim()?.toIntOrNull() ?: 0
            val canvas = ScreenSizePolicy.customCanvas(w, h)
            if (canvas[0] <= 0 || canvas[1] <= 0) {
                Toast.makeText(
                    ctx,
                    ctx.getString(R.string.cast_res_custom_invalid, ScreenSizePolicy.CUSTOM_MIN, ScreenSizePolicy.CUSTOM_MAX),
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            settings.castCustomWidth = canvas[0]
            settings.castCustomHeight = canvas[1]
            settings.castResolution = 3
            AppLog.i("CastRes: 自定义分辨率 → ${canvas[0]}x${canvas[1]}（仅投屏画布，改档需重连生效）")
            dialog.dismiss()
            Toast.makeText(ctx, R.string.cast_res_custom_changed, Toast.LENGTH_SHORT).show()
            onApplied(canvas[0], canvas[1])
            onDismiss(true)
        }
    }
}
