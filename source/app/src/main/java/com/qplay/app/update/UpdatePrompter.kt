package com.qplay.app.update

import android.content.Context
import android.view.LayoutInflater
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.QrCodeGenerator
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 更新提示 UI（技术方案 §5.7 提示通道：设置页红点 + 对话框 + Release 页链接）。
 *
 * 会话中不弹提示、回到应用 UI 再弹 —— 门禁由调用方（SettingsFragment）先行把关。
 * 对话框文案必须说明「安装后需重新打开应用」（静默装与系统界面装都会结束本进程）。
 *
 * 0.7.14：发现新版本对话框改双二维码（GitHub / Gitee 固定 releases 链接）——
 * 多数车机浏览器/下载器不可用，手机扫码拿 APK、U 盘或 ADB 装回车机才是主路径；
 * 车机网络好时仍保留「下载并安装」按钮直接下。
 */
object UpdatePrompter {

    /** 双二维码指向的固定下载页（不是某次发布的 tag 页：用户要求就到 /releases）。 */
    const val GITHUB_RELEASES_URL = "https://github.com/deku772/QPlay/releases"
    const val GITEE_RELEASES_URL = "https://gitee.com/deku772/QPlay/releases"

    /**
     * 发现新版本对话框：双二维码（GitHub / Gitee）+ 各自固定链接 +「下载并安装」/「稍后」。
     */
    fun showAvailableDialog(
        context: Context,
        release: RemoteRelease,
        onDownload: () -> Unit,
        onLater: () -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_update_qr, null)
        bindQr(view.findViewById(R.id.update_qr_github), GITHUB_RELEASES_URL)
        bindQr(view.findViewById(R.id.update_qr_gitee), GITEE_RELEASES_URL)
        MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(context.getString(R.string.update_dialog_title, release.versionName))
            .setView(view)
            .setPositiveButton(R.string.update_download) { _, _ -> onDownload() }
            .setNegativeButton(R.string.update_later) { _, _ -> onLater() }
            .setOnCancelListener { onLater() }
            .show()
    }

    private fun bindQr(imageView: ImageView?, url: String) {
        imageView ?: return
        QrCodeGenerator.generateQrCode(url, 512)?.let { imageView.setImageBitmap(it) }
    }

    /** 进行中（检测/下载/安装）的不可取消进度对话框。 */
    fun showProgress(context: Context, message: String): AlertDialog =
        MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setMessage(message)
            .setCancelable(false)
            .show()
}
