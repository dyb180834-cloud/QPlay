package com.qplay.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.SUExecutor
import java.io.File
import java.security.MessageDigest

/**
 * 安装分发（用户确认后执行）。
 *
 * 优先级：
 *  1. **同签名预校验**（任何路径都先过）：待装 APK 的签名证书与当前应用比对。
 *     sha256 只保证文件与仓库记录一致，不保证签名密钥正确 —— 这一关能在 15MB 下载后、
 *     安装前拦住 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。不符 → 按失败处理，不进任何安装路径。
 *  2. **root**：静默 `pm install -r <apk>`（同签名可覆盖升级）。解析 pm 输出：
 *     `Success` / `Failure [INSTALL_FAILED_*]`；失败 → 记日志 + 回退系统安装界面。
 *  3. **Shizuku**：经 Shizuku shell 执行同命令。个别 ROM 若收紧 external files dir 对 shell
 *     的可读性，先复制到 `/data/local/tmp/` 并 `chmod 644` 再装。
 *  4. **回退**：`ACTION_VIEW` + `application/vnd.android.package-archive` + FileProvider content URI。
 *
 * 安装完成后 App 进程必被系统结束，**不自动重启**（调用方对话框需说明「安装后需重新打开应用」）。
 *
 * **线程契约**（编排方 = [UpdateChecker.dispatchInstall]）：
 *  - [signatureOk]：PackageManager 只读调用，线程安全，**可后台**；
 *  - [privilegedChannel]：root/Shizuku 授权弹窗只在主线程弹，**必须主线程**；
 *  - [silentInstall]：`pm install` 阻塞数秒，**必须后台线程**（防主线程 ANR）；
 *  - [systemInstallIntent]：纯 Intent 构造，任意线程。
 *
 * 会话门禁不在这里：投屏会话活跃期间不分发安装（root 静默装会杀进程重启，等于主动制造
 * 断链黑屏 —— 本 App 最不可触碰的不变量），由 UpdateChecker 分发前重查，事实源唯一
 * （IccoaManager.isCastActive()）。
 */
class InstallDispatcher(private val context: Context) {

    private val su: SUExecutor = App.provide(context).suExecutor

    sealed class Result {

        /** root/Shizuku 静默安装成功（进程随后会被系统结束）。 */
        object InstalledSilently : Result()

        /**
         * 需要拉起系统安装界面（无提权通道，或静默安装失败）。
         *
         * @param pmFailure 静默安装失败的 pm 错误码（无提权通道时为 null）——
         *   UI 据此区分「无 root/Shizuku」与「静默装失败」两种回退提示
         */
        data class NeedsSystemInstaller(
            val intent: Intent,
            val reason: String,
            val pmFailure: String? = null
        ) : Result()
    }

    /**
     * 同签名预校验（**可后台线程调用**）。
     *
     * 待装 APK 的签名证书是否与当前应用一致；任一侧读不出签名一律判不一致（宁可不装）。
     */
    fun signatureOk(apk: File): Boolean {
        val ok = SignatureCheck.sameSignature(context, apk)
        if (!ok) {
            AppLog.i("更新安装：同签名预校验不通过（待装包签名与当前应用不一致），取消安装")
        }
        return ok
    }

    /**
     * 确保提权通道就绪（**必须主线程调用**：root 授权弹窗只在主线程弹）。
     *
     * @return 通道名（"Root" / "Shizuku"）；确实没有返回 null
     */
    fun privilegedChannel(): String? {
        if (!su.hasPrivilegedAccess()) {
            su.checkPermission() // 可能弹 root/Shizuku 授权
        }
        return su.activeName()
    }

    /**
     * root/Shizuku 静默安装（**必须后台线程调用**：`pm install` 阻塞数秒）。
     *
     * 个别 ROM 若收紧 external files dir 对 shell 的可读性，先复制到
     * `/data/local/tmp/` 并 `chmod 644` 再装；两条路都失败则带回退 Intent 与 pm 错误码。
     */
    fun silentInstall(apk: File, via: String): Result {
        val first = pmInstall(apk.absolutePath)
        if (PmOutput.isSuccess(first.output)) {
            AppLog.i("更新安装：$via 静默安装成功（pm install -r）")
            return Result.InstalledSilently
        }
        AppLog.i(
            "更新安装：$via 首次安装失败：${PmOutput.failureReason(first.output) ?: first.output.trim()}"
        )

        // 兜底：个别 ROM 收紧 external files dir 对 shell 的可读性 → /data/local/tmp
        val tmp = "/data/local/tmp/miauto_update.apk"
        val copy = su.execShell("cp ${apk.absolutePath} $tmp && chmod 644 $tmp")
        if (copy.exitCode == 0) {
            val retry = pmInstall(tmp)
            su.execShell("rm -f $tmp")
            if (PmOutput.isSuccess(retry.output)) {
                AppLog.i("更新安装：$via 经 /data/local/tmp 重试安装成功")
                return Result.InstalledSilently
            }
            AppLog.i(
                "更新安装：$via /data/local/tmp 重试仍失败：" +
                    (PmOutput.failureReason(retry.output) ?: retry.output.trim())
            )
            return Result.NeedsSystemInstaller(
                systemInstallIntent(apk),
                "pm install failed",
                PmOutput.failureReason(retry.output) ?: PmOutput.failureReason(first.output) ?: "unknown"
            )
        }
        su.execShell("rm -f $tmp")
        return Result.NeedsSystemInstaller(
            systemInstallIntent(apk),
            "pm install failed",
            PmOutput.failureReason(first.output) ?: "unknown"
        )
    }

    /** 回退路径：系统安装界面 Intent（FileProvider content URI，任意线程可调）。 */
    fun systemInstallIntent(apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun pmInstall(apkPath: String): SUExecutor.ShellResult =
        su.execShell("pm install -r $apkPath")

    companion object {

        /**
         * Android 8+ 回退路径需要「允许安装未知应用」（本 App 单选授权）。
         *
         * @return true 表示可以直接拉起系统安装界面；false 表示调用方应先引导用户去授权
         */
        fun canRequestPackageInstalls(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
            return context.packageManager.canRequestPackageInstalls()
        }

        /** 引导用户给本 App 开「允许安装未知应用」的意图。 */
        fun unknownSourcesIntent(context: Context): Intent {
            return Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        }
    }
}

/** `pm install` 输出解析（纯函数，单测覆盖）。 */
object PmOutput {

    /** `pm install` 成功时输出单独一行 `Success`。 */
    fun isSuccess(output: String): Boolean =
        output.lineSequence().any { it.trim() == "Success" }

    /** 从 `Failure [INSTALL_FAILED_XXX: ...]` 提取失败码；解析不出返回 null。 */
    fun failureReason(output: String): String? {
        val m = Regex("""Failure \[([A-Z0-9_]+)""").find(output) ?: return null
        return m.groupValues[1]
    }
}

/** 同签名比对（sha256 只保证文件与仓库记录一致，不保证签名密钥正确）。 */
object SignatureCheck {

    /**
     * 待装 APK 的签名证书是否与当前应用一致。
     *
     * API 28+ 用 `GET_SIGNING_CERTIFICATES`（signingInfo），低版本回退 `GET_SIGNATURES`。
     * 任一侧读不出签名一律判不一致（宁可不装）。
     *
     * 注意 flags 与回退链（2026-10-25 车机实测教训）：部分平台（QCX Android 10）的
     * `getPackageArchiveInfo` 对存档 APK **不回填 signingInfo**，只传
     * `GET_SIGNING_CERTIFICATES` 会读到 0 张证书 → 误判 SIGNATURE_MISMATCH 拦死正常升级
     * （签名实际匹配，系统安装器手动安装可成功）。因此：
     *  - flags 同时要 `GET_SIGNATURES`（对 archive 解析在 API 28+ 仍有效）；
     *  - `signingInfo` 为空时回退读弃用的 `info.signatures`。
     */
    fun sameSignature(context: Context, apk: File): Boolean {
        val current = currentFingerprints(context)
        val archive = archiveFingerprints(context, apk.absolutePath)
        if (current.isEmpty() || archive.isEmpty()) {
            AppLog.w("更新安装：签名读取失败（当前 ${current.size} 张 / 待装 ${archive.size} 张证书）")
            return false
        }
        val ok = sameFingerprints(current, archive)
        if (!ok) {
            AppLog.w("更新安装：待装包签名不在当前应用证书集合内（当前=$current，待装=$archive）")
        }
        return ok
    }

    /** 纯比对（单测覆盖，禁碰 Android API）：任一侧为空 → false；否则待装集合须为当前集合的子集。 */
    fun sameFingerprints(current: Set<String>, archive: Set<String>): Boolean {
        if (current.isEmpty() || archive.isEmpty()) return false
        return archive.all { it in current }
    }

    /**
     * 当前应用的签名证书指纹集合（小写 hex）。
     *
     * 更新清单（[UpdateManifest]）用它匹配条目：证书不在清单登记内 → 视为非官方客户端。
     */
    fun fingerprints(context: Context): Set<String> = currentFingerprints(context)

    private fun currentFingerprints(context: Context): Set<String> {
        val pm = context.packageManager
        val info = packageInfo(pm, context.packageName)
        return fingerprintsOf(info)
    }

    private fun archiveFingerprints(context: Context, path: String): Set<String> {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(path, signatureFlags()) ?: return emptySet()
        return fingerprintsOf(info)
    }

    private fun packageInfo(pm: PackageManager, name: String): PackageInfo? =
        try {
            pm.getPackageInfo(name, signatureFlags())
        } catch (_: Exception) {
            null
        }

    private fun signatureFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // 同时要 GET_SIGNATURES：部分平台 getPackageArchiveInfo 不回填 signingInfo
            //（见 sameSignature 注释），archive 侧需靠弃用字段兜底
            PackageManager.GET_SIGNING_CERTIFICATES or
                @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    private fun fingerprintsOf(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val out = mutableSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            val certs = when {
                signingInfo == null -> null
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                else -> signingInfo.signingCertificateHistory
            }
            certs?.forEach { out += sha256(it.toByteArray()) }
        }
        if (out.isEmpty()) {
            // 回退：signingInfo 缺失（常见于 getPackageArchiveInfo）时读弃用的 signatures
            @Suppress("DEPRECATION")
            info.signatures?.forEach { out += sha256(it.toByteArray()) }
        }
        return out
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return Sha256Text.hex(digest)
    }
}
