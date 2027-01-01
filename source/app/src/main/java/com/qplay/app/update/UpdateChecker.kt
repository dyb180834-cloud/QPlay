package com.qplay.app.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.andrerinas.openheadunit.utils.AppLog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 更新检测/下载的调度编排（技术方案 §5.7）。
 *
 * - 触发点：**冷启动后台延迟触发**（调用方在 App.onCreate 里排，避开启动关键路径）
 *   + 设置页「检查更新」手动按钮（先手动、后自动，灰度节奏）。
 * - **in-flight 守卫**：同一时刻最多一次检测、一次下载（手动按钮在检测中显示进行中状态）。
 * - 总开关：`Settings.Global` `miauto_update_check`（**0.7.14 起默认开**，置 "0" 才关），
 *   数据源开关 `miauto_update_source`（`html`|`api`，默认 `html`）——
 *   **每次现读**（工程铁律：只在启动时读一次会导致「连着手机改开关永不生效」）。
 * - 节流：自动检测固定 ≥24h 一次；**失败不重试不退避**（0.7.14 用户决策：网络差的车机
 *   连 Gitee 都拉不动，退避只会把下次检测推得越来越远，第二天再试即可）。
 * - 会话门禁：**提示与安装都受 §5.6 硬门禁** —— 是否「会话中」只认
 *   [com.qplay.app.IccoaManager.isCastActive()]，本类不自行推断。
 */
object UpdateChecker {

    /** 总开关（`Settings.Global`，0.7.14 起默认开；显式置 "0" 才关）。 */
    const val KEY_ENABLE = "miauto_update_check"

    /** 数据源开关（`Settings.Global`：`html` 默认 / `api` 兜底）。 */
    const val KEY_SOURCE = "miauto_update_source"

    const val SOURCE_HTML = "html"
    const val SOURCE_API = "api"

    private const val PREFS_NAME = "miauto_update_state"
    private const val KEY_LAST_CHECK_TS = "last_check_ts"
    private const val KEY_FAIL_STREAK = "fail_streak"
    private const val KEY_PENDING_VERSION = "pending_version"
    private const val KEY_PENDING_APK = "pending_apk_url"
    private const val KEY_PENDING_SHA = "pending_sha_url"
    private const val KEY_PENDING_SHA256 = "pending_sha256_inline"
    private const val KEY_PENDING_CERT = "pending_cert_sha256"
    private const val KEY_PENDING_VCODE = "pending_version_code"

    private const val AUTO_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val MAX_BACKOFF_MS = 7L * 24 * 60 * 60 * 1000
    private const val MAX_BACKOFF_STREAK = 5

    /** 整轮检测总截止时间（0.9.29）：清单多源 + 旧源兜底合计不超过 15s，绝不长时间挂住 UI。 */
    private const val CHECK_DEADLINE_MS = 15_000L

    private val checkInFlight = AtomicBoolean(false)
    private val downloadInFlight = AtomicBoolean(false)
    /** 已有检测飞行中时，手动点击挂载到这里，等同一轮结果，避免误报「检查失败」。 */
    private val waitingManual = AtomicReference<((UpdateDecision) -> Unit)?>(null)

    /** 下载→安装的分阶段回调（主线程）。 */
    sealed class Stage {
        object Downloading : Stage()

        /**
         * 拉起系统安装程序（用户手动点「安装」）。
         *
         * 0.2.9.6 起更新流程**只走系统安装器**：不再尝试 root/Shizuku 静默安装，
         * 因此这里不再需要 pmFailure。
         */
        data class NeedsSystem(
            val intent: Intent,
            val reason: String
        ) : Stage()

        /**
         * @param kind 失败分类（UI 按 kind 映射文案，见 [UpdateFailKind]）；
         *   reason 仅进日志
         */
        data class Failed(
            val reason: String,
            val kind: UpdateFailKind = UpdateFailKind.OTHER
        ) : Stage()
    }

    fun isChecking(): Boolean = checkInFlight.get()

    fun isDownloading(): Boolean = downloadInFlight.get()

    /** 已下载到本地的同一版本（仅判断文件存在；sha 校验在下载器复用路径里做）。 */
    fun cachedApk(context: Context, release: RemoteRelease): File? =
        UpdateDownloader.cachedApk(context.applicationContext, release)

    /** 总开关每次现读；0.7.14 起默认开（用户要求每天静默检测一次，只要红点）。 */
    fun isEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1) return false
        return try {
            Settings.Global.getString(context.contentResolver, KEY_ENABLE) != "0"
        } catch (_: Exception) {
            false
        }
    }

    /** 数据源每次现读：`api` 走 API 兜底，其余（含 null）走网页。 */
    fun sourceName(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1) return SOURCE_HTML
        return try {
            Settings.Global.getString(context.contentResolver, KEY_SOURCE) ?: SOURCE_HTML
        } catch (_: Exception) {
            SOURCE_HTML
        }
    }

    /**
     * 会话门禁事实源（唯一）：投屏/连接会话活跃期间不提示、不安装。
     */
    fun isCastActive(context: Context): Boolean =
        com.andrerinas.openheadunit.App.provide(context).icocaBridge.manager.isCastActive()

    /** 待提示的新版本（设置页红点/徽标的数据源）；无则 null。 */
    fun pendingRelease(context: Context): RemoteRelease? {
        val prefs = prefs(context)
        val version = prefs.getString(KEY_PENDING_VERSION, null) ?: return null
        val apk = prefs.getString(KEY_PENDING_APK, null) ?: return null
        val sha = prefs.getString(KEY_PENDING_SHA, null) ?: return null
        return RemoteRelease(
            versionName = version,
            apkUrl = apk,
            sha256Url = sha,
            sha256 = prefs.getString(KEY_PENDING_SHA256, null),
            certificateSha256 = prefs.getString(KEY_PENDING_CERT, null),
            versionCode = prefs.getInt(KEY_PENDING_VCODE, 0).takeIf { it > 0 }
        )
    }

    /**
     * 手动/自动检测入口。
     *
     * @param manual true 表示用户点按钮（结果必须回调给 UI）；false 表示冷启动自动检测
     *               （只更新红点态，不弹窗）
     */
    fun check(context: Context, manual: Boolean, onResult: (UpdateDecision) -> Unit) {
        if (!checkInFlight.compareAndSet(false, true)) {
            // 撞车（冷启动检测与手动点击同时发生）：手动点击挂到同一轮结果上，
            // 不误报「检查失败」，也不另起并发检测。第二个手动点击直接回调 InvalidSource。
            AppLog.i("更新检测：已有检测在飞行，复用本轮结果（manual=$manual）")
            if (manual && waitingManual.compareAndSet(null, onResult)) return
            if (manual) postMain { onResult(UpdateDecision.InvalidSource) }
            return
        }
        val appCtx = context.applicationContext
        Thread({
            var decision: UpdateDecision = UpdateDecision.InvalidSource
            try {
                decision = runCheck(appCtx)
            } catch (e: Exception) {
                AppLog.w("更新检测：未预期异常 ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                checkInFlight.set(false)
                val manualCallback = waitingManual.getAndSet(null)
                postMain {
                    onResult(decision)
                    manualCallback?.invoke(decision)
                }
            }
        }, "miauto-update-check").start()
    }

    /**
     * 冷启动自动检测：开关关 / 会话中 / 节流未到，任一不满足直接跳过（静默）。
     */
    fun maybeAutoCheck(context: Context) {
        val appCtx = context.applicationContext
        if (!isEnabled(appCtx)) return
        if (isCastActive(appCtx)) {
            AppLog.i("更新检测：投屏会话进行中，跳过本轮自动检测")
            return
        }
        val prefs = prefs(appCtx)
        val last = prefs.getLong(KEY_LAST_CHECK_TS, 0L)
        if (last > 0L) {
            // 固定 24h 节流；失败不退避（第二天照常再试，见类注释）。
            if (System.currentTimeMillis() - last < AUTO_INTERVAL_MS) return
        }
        AppLog.i("更新检测：冷启动自动检测触发（数据源=${sourceName(appCtx)}）")
        check(appCtx, manual = false) { decision ->
            if (decision is UpdateDecision.UpdateAvailable) {
                AppLog.i("更新检测：发现新版本 ${decision.release.versionName}，设置页红点已置位")
            }
        }
    }

    /** 下载 + 校验 + 安装分发。下载在后台线程，安装分发回主线程（root 授权弹窗需要）。 */
    fun downloadAndInstall(
        context: Context,
        release: RemoteRelease,
        onStage: (Stage) -> Unit
    ) {
        if (!downloadInFlight.compareAndSet(false, true)) {
            // 同上：撞车也要回调，别让 UI 的进度对话框挂起
            AppLog.i("更新下载：已有下载在飞行，忽略本次请求")
            postMain { onStage(Stage.Failed("download already in flight")) }
            return
        }
        val appCtx = context.applicationContext
        Thread({
            try {
                postMain { onStage(Stage.Downloading) }
                when (val result = UpdateDownloader(appCtx).download(release)) {
                    is UpdateDownloader.Result.Failure -> {
                        AppLog.w("更新下载：失败（${result.reason}）")
                        postMain { onStage(Stage.Failed(result.reason, result.kind)) }
                        downloadInFlight.set(false)
                    }
                    is UpdateDownloader.Result.Success -> dispatchInstall(appCtx, result, onStage)
                }
            } catch (e: Exception) {
                AppLog.w("更新下载：未预期异常 ${e.javaClass.simpleName}: ${e.message}")
                postMain { onStage(Stage.Failed(e.message ?: "unknown")) }
                downloadInFlight.set(false)
            }
        }, "miauto-update-download").start()
    }

    /**
     * 安装分发：**只拉起系统安装程序**，由用户手动确认安装（0.2.9.6 用户要求）。
     *
     * 不再走 root / Shizuku 静默安装：
     *  - 静默安装会在安装瞬间杀进程重启，正在投屏时直接黑屏，风险最高；
     *  - 系统安装器自己会做签名校验，比应用内预检更准（QCX 等机型上预检会误报）；
     *  - 用户明确要求「只弹安装界面，手动点安装」。
     */
    private fun dispatchInstall(
        context: Context,
        downloaded: UpdateDownloader.Result.Success,
        onStage: (Stage) -> Unit
    ) {
        Thread({
            try {
                // 下载可能耗时 30–60s，期间用户可能已经开始投屏：仍然推迟到会话结束，
                // 安装包保留，下次点「检查更新」直接复用（不会重新下载）。
                if (isCastActive(context)) {
                    AppLog.w("更新安装：下载完成但投屏会话已开始，推迟安装（安装包已保留）")
                    postMain {
                        onStage(Stage.Failed("cast session active", UpdateFailKind.CAST_ACTIVE))
                    }
                    downloadInFlight.set(false)
                    return@Thread
                }
                val intent = InstallDispatcher(context).systemInstallIntent(downloaded.apk)
                AppLog.i("更新安装：拉起系统安装程序 ${downloaded.apk.absolutePath}（等待用户手动安装）")
                postMain {
                    onStage(Stage.NeedsSystem(intent, "system installer"))
                    downloadInFlight.set(false)
                }
            } catch (e: Exception) {
                AppLog.w("更新安装：分发未预期异常 ${e.javaClass.simpleName}: ${e.message}")
                postMain { onStage(Stage.Failed(e.message ?: "unknown")) }
                downloadInFlight.set(false)
            }
        }, "miauto-update-dispatch").start()
    }

    /**
     * 更新源优先级（0.9.28 起）：
     *  1. 官方更新清单（[ManifestSource]）：只认「当前包名 + 当前签名证书」匹配的条目；
     *  2. 清单可读但未登记当前客户端（换皮包/非官方 fork）→ 直接 InvalidSource，**不回退**旧数据源；
     *  3. 清单全部不可达 → 回退旧 Gitee 网页/API 数据源（弱网可用性兜底）。
     */
    private fun runCheck(context: Context): UpdateDecision {
        val deadline = System.currentTimeMillis() + CHECK_DEADLINE_MS
        val outcome = ManifestSource(
            packageName = context.packageName,
            certFingerprints = SignatureCheck.fingerprints(context),
            deadlineMs = deadline
        ).fetchLatest()
        val decision = when (outcome) {
            is ManifestOutcome.Found ->
                UpdatePolicy(localVersionName(context)).decide(outcome.release)
            is ManifestOutcome.NotListed -> {
                AppLog.i("更新检测：官方清单未登记当前客户端（${context.packageName}），不提示更新")
                UpdateDecision.InvalidSource
            }
            is ManifestOutcome.Unavailable -> {
                AppLog.i("更新检测：更新清单不可用，回退旧数据源（${sourceName(context)}）")
                val remote = try {
                    val source = if (sourceName(context) == SOURCE_API) {
                        GiteeApiSource(deadlineMs = deadline)
                    } else {
                        GiteeHtmlSource(deadlineMs = deadline)
                    }
                    source.fetchLatest()
                } catch (e: Exception) {
                    AppLog.w("更新检测：数据源抛异常 ${e.javaClass.simpleName}: ${e.message}")
                    null
                }
                UpdatePolicy(localVersionName(context)).decide(remote)
            }
        }
        persist(context, decision)
        return decision
    }

    private fun persist(context: Context, decision: UpdateDecision) {
        val prefs = prefs(context)
        val editor = prefs.edit()
        editor.putLong(KEY_LAST_CHECK_TS, System.currentTimeMillis())
        when (decision) {
            is UpdateDecision.UpToDate -> {
                editor.putInt(KEY_FAIL_STREAK, 0)
                editor.remove(KEY_PENDING_VERSION)
                editor.remove(KEY_PENDING_APK)
                editor.remove(KEY_PENDING_SHA)
                editor.remove(KEY_PENDING_SHA256)
                editor.remove(KEY_PENDING_CERT)
                editor.remove(KEY_PENDING_VCODE)
                AppLog.i("更新检测：已是最新版本（本地 ${localVersionName(context)}）")
            }
            is UpdateDecision.InvalidSource -> {
                editor.putInt(KEY_FAIL_STREAK, prefs.getInt(KEY_FAIL_STREAK, 0) + 1)
                AppLog.i("更新检测：数据源无效，本轮静默放弃（连续失败 ${prefs.getInt(KEY_FAIL_STREAK, 0) + 1} 次）")
            }
            is UpdateDecision.UpdateAvailable -> {
                editor.putInt(KEY_FAIL_STREAK, 0)
                editor.putString(KEY_PENDING_VERSION, decision.release.versionName)
                editor.putString(KEY_PENDING_APK, decision.release.apkUrl)
                editor.putString(KEY_PENDING_SHA, decision.release.sha256Url)
                editor.putString(KEY_PENDING_SHA256, decision.release.sha256)
                editor.putString(KEY_PENDING_CERT, decision.release.certificateSha256)
                editor.putInt(KEY_PENDING_VCODE, decision.release.versionCode ?: 0)
                AppLog.i("更新检测：发现新版本 ${decision.release.versionName}（本地 ${localVersionName(context)}）")
            }
        }
        editor.apply()
    }

    private fun clearPending(context: Context) {
        prefs(context).edit()
            .remove(KEY_PENDING_VERSION)
            .remove(KEY_PENDING_APK)
            .remove(KEY_PENDING_SHA)
            .remove(KEY_PENDING_SHA256)
            .remove(KEY_PENDING_CERT)
            .remove(KEY_PENDING_VCODE)
            .apply()
    }

    /** 失败退避：连续失败翻倍，封顶 7 天。 */
    internal fun backoffInterval(failStreak: Int): Long {
        val streak = failStreak.coerceIn(0, MAX_BACKOFF_STREAK)
        val interval = AUTO_INTERVAL_MS shl streak
        return minOf(interval, MAX_BACKOFF_MS)
    }

    private fun localVersionName(context: Context): String =
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            Handler(Looper.getMainLooper()).post(block)
        }
    }
}
