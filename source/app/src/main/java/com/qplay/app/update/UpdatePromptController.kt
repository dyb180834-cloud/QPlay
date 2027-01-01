package com.qplay.app.update

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog

/**
 * 「检查更新」入口的 UI 编排（技术方案 §5.7 提示通道）。
 *
 * 设置根层卡片（DriveSettingsFragment）与设置列表「信息」类目（SettingsFragment）
 * 共用本控制器：会话门禁、in-flight 守卫、进度对话框、决策/分阶段回调、文案映射
 * 全部只有一份实现。宿主须实现 [Host]：
 *  - [Host.contextOrNull]：视图销毁后必须返回 null —— 进度对话框是 `setCancelable(false)`
 *    的，一旦泄漏会挂住 Activity 锁死界面（返回键无效，用户只能杀进程）；
 *  - [Host.onUpdateStateChanged]：红点/列表刷新钩子；
 *  - [Host.launchIntent]：系统安装界面/未知来源设置页的 Activity 拉起。
 */
class UpdatePromptController(private val host: Host) {

    interface Host {
        fun contextOrNull(): Context?
        fun onUpdateStateChanged()
        fun launchIntent(intent: Intent)
    }

    private var progressDialog: AlertDialog? = null

    /**
     * 入口点击：会话门禁 → 静默检测（0.9.29 起不弹「正在检查更新」模态框）。
     *
     * 车机弱网下检测要串行试国内/海外清单，模态进度框会挡住设置页其他按钮；
     * 现在点击后直接返回、后台静默跑（15s 总截止），只在检测结束时用 Toast 或升级弹窗反馈。
     */
    fun start() {
        val context = host.contextOrNull() ?: return
        if (UpdateChecker.isCastActive(context)) {
            Toast.makeText(context, context.getString(R.string.update_cast_active), Toast.LENGTH_LONG).show()
            return
        }
        // 注意：手动入口不受 miauto_update_check 总开关限制 —— 该开关只管冷启动自动检测
        // （灰度期默认关，「手动按钮才即时连打」，见技术方案 §6 限流行）。
        UpdateChecker.check(context, manual = true) { decision -> handleDecision(decision) }
    }

    /** 宿主 onDestroyView 必须调用：收口不可取消的进度对话框。 */
    fun release() {
        dismissProgress()
    }

    private fun showProgress(context: Context, message: String) {
        progressDialog = UpdatePrompter.showProgress(context, message)
    }

    private fun dismissProgress() {
        if (progressDialog?.isShowing == true) progressDialog?.dismiss()
        progressDialog = null
    }

    private fun handleDecision(decision: UpdateDecision) {
        // 先收口再取 context：页面已 pop 时也不能把进度框留在 Activity 上
        dismissProgress()
        val context = host.contextOrNull() ?: return
        when (decision) {
            is UpdateDecision.UpToDate -> {
                AppLog.i("更新检测：已是最新版本（手动）")
                Toast.makeText(context, context.getString(R.string.update_up_to_date), Toast.LENGTH_SHORT).show()
                host.onUpdateStateChanged()
            }
            is UpdateDecision.InvalidSource -> {
                AppLog.i("更新检测：数据源无效（手动），本轮不提示")
                Toast.makeText(context, context.getString(R.string.update_check_failed), Toast.LENGTH_LONG).show()
                host.onUpdateStateChanged()
            }
            is UpdateDecision.UpdateAvailable -> {
                host.onUpdateStateChanged()
                UpdatePrompter.showAvailableDialog(
                    context = context,
                    release = decision.release,
                    onDownload = { startDownload(decision.release) },
                    onLater = { host.onUpdateStateChanged() }
                )
            }
        }
    }

    private fun startDownload(release: RemoteRelease) {
        val context = host.contextOrNull() ?: return
        if (UpdateChecker.isCastActive(context)) {
            Toast.makeText(context, context.getString(R.string.update_cast_active), Toast.LENGTH_LONG).show()
            return
        }
        // 已下载过同一版本：文案改成「准备安装包」，下载器会校验后直接复用，不再重下。
        val cached = UpdateChecker.cachedApk(context, release) != null
        val message = if (cached) {
            context.getString(R.string.update_preparing)
        } else {
            context.getString(R.string.update_downloading, release.versionName)
        }
        showProgress(context, message)
        UpdateChecker.downloadAndInstall(context, release) { stage -> handleStage(stage) }
    }

    private fun handleStage(stage: UpdateChecker.Stage) {
        if (host.contextOrNull() == null) {
            // 页面已销毁：对话框不能留着挂住 Activity，收口后再退出
            dismissProgress()
            return
        }
        when (stage) {
            is UpdateChecker.Stage.Downloading -> Unit // 进度对话框已显示
            is UpdateChecker.Stage.NeedsSystem -> {
                dismissProgress()
                val context = host.contextOrNull() ?: return
                // 系统安装器是唯一安装入口：没开「未知来源」就先带用户去开，否则直接弹安装界面。
                if (!InstallDispatcher.canRequestPackageInstalls(context)) {
                    Toast.makeText(context, context.getString(R.string.update_unknown_sources_guide), Toast.LENGTH_LONG).show()
                    try {
                        host.launchIntent(InstallDispatcher.unknownSourcesIntent(context))
                    } catch (_: Exception) {
                        // 个别 ROM 没有该 Settings 页：直接拉安装界面让用户看到系统提示
                        try { host.launchIntent(stage.intent) } catch (_: Exception) { }
                    }
                } else {
                    try {
                        host.launchIntent(stage.intent)
                    } catch (e: Exception) {
                        AppLog.w("更新安装：系统安装界面拉起失败：${e.message}")
                        Toast.makeText(context, context.getString(R.string.update_download_failed), Toast.LENGTH_LONG).show()
                    }
                }
            }
            is UpdateChecker.Stage.Failed -> {
                dismissProgress()
                AppLog.w("更新安装：失败（${stage.reason}，kind=${stage.kind}）")
                host.contextOrNull()?.let { context ->
                    // 按 kind 映射文案，不匹配 reason 字符串（文案一改就静默退化）
                    val text = when (stage.kind) {
                        UpdateFailKind.SIGNATURE_MISMATCH -> context.getString(R.string.update_signature_mismatch)
                        UpdateFailKind.CHECKSUM -> context.getString(R.string.update_checksum_failed)
                        UpdateFailKind.CAST_ACTIVE -> context.getString(R.string.update_cast_active)
                        else -> context.getString(R.string.update_download_failed)
                    }
                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                }
            }
        }
        host.onUpdateStateChanged()
    }
}
