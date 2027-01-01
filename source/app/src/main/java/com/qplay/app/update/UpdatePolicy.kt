package com.qplay.app.update

import java.net.URL

/**
 * 检测策略（纯逻辑，单测门禁）。
 *
 * 输入：远端发布件（可为 null）+ 本地 versionName；
 * 输出：[UpdateDecision]。本地 versionName 由调用方从 PackageManager 现读
 * （运行时真相，优于 BuildConfig 编译期常量 —— debug 包带 `-debug` 后缀也走这里归一化）。
 *
 * 会话门禁不在这里：是否「会话中」只认 IccoaManager 的只读事实源（见 UpdateChecker）。
 */
class UpdatePolicy(private val localVersionName: String) {

    /**
     * @param remote 数据源拉到的最新发布件；null 表示解析失败
     */
    fun decide(remote: RemoteRelease?): UpdateDecision {
        // 1. 解析失败 / 字段缺失 → 静默放弃，下轮再试
        if (remote == null) return UpdateDecision.InvalidSource
        if (remote.apkUrl.isBlank()) return UpdateDecision.InvalidSource
        // sha256 来源：清单内联值（优先）或独立 .sha256 文件，至少有一个
        val inlineSha = Sha256Text.parseHex(remote.sha256)
        if (inlineSha == null && remote.sha256Url.isBlank()) return UpdateDecision.InvalidSource
        // 2. URL 注入防护：tag 捕获集天然不含 '/'，这里再兜底校验 scheme 与 host
        //    （apkUrl 与 sha256Url 都要过——两者最终都会被 HttpURLConnection 直连）
        if (!isTrustedUrl(remote.apkUrl)) return UpdateDecision.InvalidSource
        if (remote.sha256Url.isNotBlank() && !isTrustedUrl(remote.sha256Url)) {
            return UpdateDecision.InvalidSource
        }
        // 3. 任一侧 versionName 无法归一化 → 无效源（宁可不提示也不误判）
        val c = VersionComparator.compare(remote.versionName, localVersionName)
            ?: return UpdateDecision.InvalidSource
        // 4. 远端 > 本地才提示；相等或更旧一律「已是最新」（防回退，不提示降级）
        return if (c > 0) UpdateDecision.UpdateAvailable(remote) else UpdateDecision.UpToDate
    }

    /**
     * apkUrl / sha256Url 必须 https 且 host 属于 QPlay 官方发布域：
     * `gitee.com`、`github.com`、`raw.githubusercontent.com`、`download.9.9studio.fun`（03 商店 R2）、
     * `cnb.cool`（03 商店 CNB）。非信任域一律按 InvalidSource 处理。
     */
    fun isTrustedUrl(url: String): Boolean {
        val parsed = try {
            URL(url)
        } catch (_: Exception) {
            return false
        }
        if (parsed.protocol != "https") return false
        val host = (parsed.host ?: return false).lowercase()
        return TRUSTED_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private companion object {
        val TRUSTED_HOSTS = listOf(
            "gitee.com",
            "github.com",
            "raw.githubusercontent.com",
            "download.9.9studio.fun",
            "cnb.cool"
        )
    }
}
