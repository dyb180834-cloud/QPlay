package com.qplay.app.update

import com.andrerinas.openheadunit.utils.AppLog
import org.json.JSONObject

/**
 * 更新清单（`latest.json` / 03 APP 商店 `catalog.json`）的拉取与解析。
 *
 * 设计目的（0.9.28 起，反换皮 + 可信通道）：
 *  - 清单条目必须同时匹配**当前包名**与**当前签名证书指纹**，才算「本客户端在官方清单里」；
 *  - 换了包名或证书的 fork（如 DPCar）在官方清单里查不到自己 → [ManifestOutcome.NotListed]，
 *    直接不提示更新，也**不会**回退去解析 Gitee Releases 网页把 QPlay 官方包当自己的更新；
 *  - 只有清单整体不可达（网络/解析失败）才回退旧数据源，保证弱网可用性。
 *
 * 兼容两种清单 schema：
 *  1. QPlay 自有 `latest.json`：条目带完整 `apkUrl`（+ 内联 `sha256` / `certificateSha256`）；
 *  2. 03 APP 商店 `catalog.json`：条目只有 `apk` 文件名，按来源地址拼下载 URL
 *     （R2 固定前缀 / CNB 按 `03APP-<apk sha256>` 标签）。
 */
sealed class ManifestOutcome {

    /** 清单命中：返回与当前包名 + 证书匹配的发布件。 */
    data class Found(val release: RemoteRelease) : ManifestOutcome()

    /** 清单可读，但没有当前包名 + 证书对应的条目（非官方客户端 / 未登记渠道）。 */
    object NotListed : ManifestOutcome()

    /** 所有清单地址都不可达或格式非法。 */
    object Unavailable : ManifestOutcome()
}

/** 纯解析（无 IO、无 Android 依赖，单测直接喂 JSON 文本）。 */
object UpdateManifest {

    sealed class ParseResult {
        data class Found(val release: RemoteRelease) : ParseResult()
        object NotListed : ParseResult()
        object Invalid : ParseResult()
    }

    /**
     * 解析清单文本。
     *
     * @param packageName 当前应用包名
     * @param certFingerprints 当前应用签名证书 SHA-256 集合（小写）
     * @param sourceUrl 清单来源地址；条目缺 `apkUrl` 时据此拼下载地址
     */
    fun parse(
        text: String,
        packageName: String,
        certFingerprints: Set<String>,
        sourceUrl: String? = null
    ): ParseResult {
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return ParseResult.Invalid
        }
        val apps = root.optJSONArray("apps") ?: return ParseResult.Invalid
        if (apps.length() == 0) return ParseResult.NotListed
        val certs = certFingerprints.map { it.lowercase() }.toSet()
        for (i in 0 until apps.length()) {
            val app = apps.optJSONObject(i) ?: continue
            if (app.optString("packageName") != packageName) continue
            val cert = app.optString("certificateSha256").replace(":", "").lowercase()
            if (cert.isEmpty() || cert !in certs) continue
            val versionName = app.optString("versionName").removePrefix("v").trim()
            if (versionName.isBlank()) continue
            val sha256 = Sha256Text.parseHex(app.optString("sha256")) ?: continue
            val apkName = app.optString("apk").trim().takeIf { it.isNotEmpty() }
            val apkUrl = app.optString("apkUrl").trim().takeIf { it.isNotEmpty() }
                ?: apkName?.let { deriveApkUrl(sourceUrl, it, sha256) }
                ?: continue
            val sha256Url = app.optString("sha256Url").trim()
            return ParseResult.Found(
                RemoteRelease(
                    versionName = versionName,
                    apkUrl = apkUrl,
                    sha256Url = sha256Url,
                    sha256 = sha256,
                    certificateSha256 = cert,
                    versionCode = app.optInt("versionCode", -1).takeIf { it > 0 }
                )
            )
        }
        return ParseResult.NotListed
    }

    /**
     * 商店清单条目只有 APK 文件名：按来源地址推导下载前缀。
     *
     * - 03 APP 商店 R2：`https://download.9.9studio.fun/releases/03APP/<apk>`
     * - 03 APP 商店 CNB：`https://cnb.cool/9.9studio/03APP_download/-/releases/download/03APP-<sha256>/<apk>`
     * - 其他来源缺 `apkUrl` → null（不猜测）
     */
    internal fun deriveApkUrl(sourceUrl: String?, apkName: String, sha256: String): String? {
        val src = sourceUrl ?: return null
        return when {
            src.contains("download.9.9studio.fun") ->
                "https://download.9.9studio.fun/releases/03APP/$apkName"
            src.contains("cnb.cool") ->
                "https://cnb.cool/9.9studio/03APP_download/-/releases/download/03APP-$sha256/$apkName"
            else -> null
        }
    }
}

/**
 * 清单数据源（IO 层）：依次尝试多个官方清单地址。
 *
 * 默认顺序（0.9.29 国内优先、稳定优先）：03 APP 商店 CNB 清单（实测最快 ~0.6s）
 * → 03 APP 商店 R2 清单（国内 CDN，无重定向，稳定备援）→ GitHub Release 最新清单（海外兜底）。
 * 实测三者正常响应均在 2.5s 内；车机连不上 GitHub 时用短超时（3s/8s）快速跳过，
 * 整轮检测另有总截止时间，避免「正在检查更新」长时间挂住。
 *
 * 任一地址返回「可读但未登记当前客户端」立即返回 [ManifestOutcome.NotListed]（不再试后面），
 * 保证换皮包不会借其他清单或旧网页解析拿到 QPlay 官方包。
 */
class ManifestSource(
    private val packageName: String,
    private val certFingerprints: Set<String>,
    private val urls: List<String> = DEFAULT_URLS,
    private val log: (String) -> Unit = { AppLog.i(it) },
    private val deadlineMs: Long = Long.MAX_VALUE
) {

    fun fetchLatest(): ManifestOutcome {
        for (url in urls) {
            val text = HttpSupport.getText(
                url,
                HttpSupport.FAST_CONNECT_TIMEOUT_MS,
                HttpSupport.FAST_READ_TIMEOUT_MS,
                deadlineMs
            )
            if (text == null) {
                log("更新检测[清单]：拉取失败 $url")
                continue
            }
            when (val parsed = UpdateManifest.parse(text, packageName, certFingerprints, url)) {
                is UpdateManifest.ParseResult.Found -> {
                    log("更新检测[清单]：命中 ${parsed.release.versionName}（${parsed.release.versionCode ?: "?"}）← $url")
                    return ManifestOutcome.Found(parsed.release)
                }
                is UpdateManifest.ParseResult.NotListed -> {
                    log("更新检测[清单]：清单未登记当前客户端（$packageName）← $url，不提示更新")
                    return ManifestOutcome.NotListed
                }
                is UpdateManifest.ParseResult.Invalid -> {
                    log("更新检测[清单]：解析失败（非清单格式）← $url")
                }
            }
        }
        return ManifestOutcome.Unavailable
    }

    companion object {
        const val URL_GITHUB_LATEST = "https://github.com/deku772/QPlay/releases/latest/download/latest.json"
        const val URL_STORE_R2 = "https://download.9.9studio.fun/releases/03APP/catalog.json"
        const val URL_STORE_CNB = "https://cnb.cool/9.9studio/03APP_download/-/releases/download/03APP-catalog/catalog.json"

        /** 国内优先、稳定优先：CNB 最快，R2 无重定向备援，GitHub 最后。 */
        val DEFAULT_URLS = listOf(URL_STORE_CNB, URL_STORE_R2, URL_GITHUB_LATEST)
    }
}
