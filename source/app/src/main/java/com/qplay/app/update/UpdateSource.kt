package com.qplay.app.update

import com.andrerinas.openheadunit.utils.AppLog
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * 数据源（IO 层）：拉取远端最新发布件。实现绝不抛异常打断调用方 —— 失败一律返回 null，
 * 由 [UpdatePolicy] 归一成 InvalidSource（静默放弃，下轮再试）。
 */
interface UpdateSource {

    /** @return 最新发布件；解析失败 / 网络失败返回 null（已留 INFO 日志） */
    fun fetchLatest(): RemoteRelease?
}

/**
 * 两个实现共用的 HTTP 细节（超时、重定向跟随、UA）。差异只在解析。
 */
internal object HttpSupport {

    /** releases 网页对匿名请求要求浏览器 UA（实测 2026-10-23）。 */
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 60_000

    /** 清单/兜底检测专用短超时（0.9.29）：国内优先、快速失败，不让「检查更新」卡住 UI。 */
    internal const val FAST_CONNECT_TIMEOUT_MS = 3_000
    internal const val FAST_READ_TIMEOUT_MS = 8_000

    /** 文本响应（网页 / sha256 文件）大小上限：防劫持响应把进程撑爆。 */
    private const val MAX_TEXT_CHARS = 2 * 1024 * 1024

    /**
     * GET 一段文本。302 链必须跟随（Gitee 附件与 raw 都现签发短期 CDN URL）。
     *
     * @return 响应体；网络错误 / 非 2xx / 超限返回 null（调用方负责记日志）
     */
    fun getText(url: String): String? = getText(url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)

    /**
     * 可指定超时与整体截止时间的 GET（0.9.29）。
     *
     * 清单/兜底检测传入短超时与 [deadlineMs]，避免车机弱网下单个地址卡满 60s。
     */
    fun getText(url: String, connectTimeoutMs: Int, readTimeoutMs: Int, deadlineMs: Long = Long.MAX_VALUE): String? {
        val now = System.currentTimeMillis()
        if (now >= deadlineMs) {
            AppLog.w("更新检测：已达检测截止时间，跳过 $url")
            return null
        }
        val remaining = (deadlineMs - now).coerceAtLeast(1L)
        val readTimeout = minOf(readTimeoutMs.toLong(), remaining).toInt().coerceAtLeast(1)
        val connectTimeout = minOf(connectTimeoutMs.toLong(), remaining).toInt().coerceAtLeast(1)
        var conn: HttpURLConnection? = null
        return try {
            conn = open(url, connectTimeout, readTimeout)
            val code = conn.responseCode
            if (code !in 200..299) {
                AppLog.w("更新检测：HTTP $code ← $url")
                return null
            }
            val stream = conn.inputStream ?: return null
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8 * 1024)
                var overflow = false
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    if (sb.length + n > MAX_TEXT_CHARS) {
                        overflow = true
                        break
                    }
                    sb.append(buf, 0, n)
                }
                if (overflow) {
                    AppLog.w("更新检测：响应超过 $MAX_TEXT_CHARS 字符上限，已截断：$url")
                }
                sb.toString()
            }
        } catch (e: Exception) {
            AppLog.w("更新检测：HTTP GET 失败 $url → ${e.javaClass.simpleName}: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        return conn
    }
}

/**
 * Gitee releases 网页（默认数据源）。
 *
 * 页面服务端渲染、版本数据直接在 DOM 里（`window.gon` 不含 release 列表），
 * 用窄正则宽捕获所有 `releases/download/{tag}/{file}.apk` 候选，再在代码层精确过滤：
 *
 *  1. **首选精确匹配**：文件名恰为 `QPlay-{tag去v}.apk`（由 tag 推导期望文件名，
 *     天然排除源码包 `v*.zip`/`v*.tar.gz` 与 debug 包 `QPlay-*-debug.apk`）；
 *  2. 无精确匹配时，取第一个不以 `-debug.apk` 结尾的 `.apk` 候选（兼容未来附件名微调，记 WARN）；
 *  3. 多个精确匹配按 [VersionComparator] 取 max（不信任 DOM 顺序）。
 *
 * 解析失败时 INFO 日志打出**页面字节数、候选命中数、每个被跳过候选的名字及跳过原因** ——
 * 金样本 fixture 会随 Gitee 改版过期，这条日志是线上解析失败时唯一的远程诊断依据。
 */
class GiteeHtmlSource(
    private val log: (String) -> Unit = { AppLog.i(it) },
    private val warn: (String) -> Unit = { AppLog.w(it) },
    private val deadlineMs: Long = Long.MAX_VALUE
) : UpdateSource {

    override fun fetchLatest(): RemoteRelease? {
        val page = HttpSupport.getText(
            RELEASES_PAGE_URL,
            HttpSupport.FAST_CONNECT_TIMEOUT_MS,
            HttpSupport.FAST_READ_TIMEOUT_MS,
            deadlineMs
        ) ?: run {
            log("更新检测[html]：releases 网页拉取失败（网络或超时），本轮放弃")
            return null
        }
        return parsePage(page)
    }

    /** 纯解析（无 IO），单测直接喂 HTML。 */
    fun parsePage(html: String): RemoteRelease? {
        val matches = APK_LINK.findAll(html).toList()
        if (matches.isEmpty()) {
            log(
                "更新检测[html]：解析失败 —— 页面 ${html.length} 字符，候选命中 0" +
                    "（Gitee 改版、返回了非 releases 页或被限流拦截）"
            )
            return null
        }

        val candidates = matches.map { m ->
            Candidate(
                tag = m.groupValues[1],
                file = m.groupValues[2],
                url = REPO_BASE_URL + m.value
            )
        }

        // 首选：文件名恰为 QPlay-{tag去v}.apk 的精确匹配
        val exact = candidates
            .filter { it.file == it.expectedName() && VersionComparator.isValid(it.tag) }
            .distinctBy { it.tag }
        if (exact.isNotEmpty()) {
            val best = VersionComparator.max(exact.map { it.toRelease() })
            if (best != null) {
                log(
                    "更新检测[html]：精确命中 ${exact.size} 个候选" +
                        "（页面共 ${candidates.size} 个 .apk 候选），取最高版本 ${best.versionName}"
                )
                return best
            }
        }

        // 次选：第一个非 debug 的 .apk 候选（附件名微调时的兜底）
        val secondary = candidates.firstOrNull {
            !it.file.endsWith("-debug.apk") && VersionComparator.isValid(it.tag)
        }
        if (secondary != null) {
            warn(
                "更新检测[html]：无精确匹配（期望文件名 QPlay-{tag去v}.apk），" +
                    "次选候选 ${secondary.file}（tag ${secondary.tag}）"
            )
            return secondary.toRelease()
        }

        log(
            "更新检测[html]：解析失败 —— ${candidates.size} 个候选全部被跳过：" +
                candidates.joinToString("; ") { "${it.file}[tag=${it.tag}，原因=${skipReason(it)}]" }
        )
        return null
    }

    private data class Candidate(val tag: String, val file: String, val url: String) {

        /** 由 tag 推导期望附件名：`QPlay-{tag去v}.apk`（发版硬约束，见方案 §7）。 */
        fun expectedName(): String = "QPlay-" + tag.removePrefix("v") + ".apk"

        fun toRelease(): RemoteRelease = RemoteRelease(
            versionName = tag.removePrefix("v"),
            apkUrl = url,
            // 0.9.29：校验文件随 Release 资产一起上传（仓库 releases/ 目录不再落盘 .sha256），
            // 旧 raw/master/releases/ 路径已 404，改为同 tag 的 Release 资产直链。
            sha256Url = REPO_BASE_URL + "releases/download/" + tag + "/" + file + ".sha256"
        )
    }

    private fun skipReason(c: Candidate): String = when {
        !VersionComparator.isValid(c.tag) -> "tag 无法归一化"
        c.file.endsWith("-debug.apk") -> "debug 包，排除"
        c.file != c.expectedName() -> "非期望文件名（期望 ${c.expectedName()}）"
        else -> "-"
    }

    private companion object {
        const val REPO_BASE_URL = "https://gitee.com/deku772/QPlay/"
        const val RELEASES_PAGE_URL = REPO_BASE_URL + "releases"

        /** tag 字符集放宽到 [0-9A-Za-z._-]，兼容未来 `v0.1.11-preview` 式后缀 tag。 */
        val APK_LINK = Regex("""releases/download/(v[0-9A-Za-z._-]+)/([0-9A-Za-z._-]+\.apk)""")
    }
}

/**
 * Gitee API（兜底数据源，不默认启用；`miauto_update_source=api` 切换）。
 *
 * 用列表接口分页拉取（上限 2 页），本地按 [VersionComparator] 取 max ——
 * **不用 `/releases/latest`**：其语义是「最近创建」而非「版本最高」，未来若发过后移修复版会漏掉真正的新版。
 *
 * 资产过滤必须精确：`assets[]` 会自动混入源码包（`v*.zip`、`v*.tar.gz`），
 * 且发布流程在 `release-output/` 存在 `QPlay-<v>-debug.apk` 时会一并上传 ——
 * 只按 `.apk` 后缀过滤会选中 debug 包（装上是另一个 App）。规则：取
 * `name == "QPlay-" + tagName去v前缀 + ".apk"` 的精确匹配项。
 */
class GiteeApiSource(
    private val log: (String) -> Unit = { AppLog.i(it) },
    private val deadlineMs: Long = Long.MAX_VALUE
) : UpdateSource {

    override fun fetchLatest(): RemoteRelease? {
        val found = mutableListOf<RemoteRelease>()
        for (page in 1..MAX_PAGES) {
            val body = HttpSupport.getText(
                "$API_RELEASES_URL?page=$page&per_page=$PAGE_SIZE",
                HttpSupport.FAST_CONNECT_TIMEOUT_MS,
                HttpSupport.FAST_READ_TIMEOUT_MS,
                deadlineMs
            ) ?: break
            val arr = try {
                JSONArray(body)
            } catch (e: Exception) {
                log("更新检测[api]：第 $page 页不是合法 JSON 数组（${e.message}），停止翻页")
                break
            }
            if (arr.length() == 0) break
            found += parseReleases(arr)
            if (arr.length() < PAGE_SIZE) break
        }
        if (found.isEmpty()) {
            log("更新检测[api]：$MAX_PAGES 页内无可用资产（精确文件名 QPlay-{tag去v}.apk 未命中）")
            return null
        }
        val best = VersionComparator.max(found)
        log("更新检测[api]：命中 ${found.size} 个发布，取最高版本 ${best?.versionName}")
        return best
    }

    /** 纯解析（无 IO），单测直接喂 JSON。 */
    fun parseReleases(arr: JSONArray): List<RemoteRelease> {
        val out = mutableListOf<RemoteRelease>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val tag = obj.optString("tag_name").takeIf { it.isNotEmpty() } ?: continue
            if (!VersionComparator.isValid(tag)) continue
            val expected = "QPlay-" + tag.removePrefix("v") + ".apk"
            val assets = obj.optJSONArray("assets") ?: continue
            var url: String? = null
            for (j in 0 until assets.length()) {
                val asset = assets.optJSONObject(j) ?: continue
                if (asset.optString("name") == expected) {
                    url = asset.optString("browser_download_url").takeIf { it.isNotEmpty() }
                    break
                }
            }
            if (url == null) {
                log("更新检测[api]：tag=$tag 无精确资产 $expected，跳过")
                continue
            }
            out += RemoteRelease(
                versionName = tag.removePrefix("v"),
                apkUrl = url,
                sha256Url = RELEASE_DOWNLOAD_BASE + tag + "/" + expected + ".sha256"
            )
        }
        return out
    }

    private companion object {
        const val API_RELEASES_URL = "https://gitee.com/api/v5/repos/deku772/QPlay/releases"
        const val RELEASE_DOWNLOAD_BASE = "https://gitee.com/deku772/QPlay/releases/download/"
        const val MAX_PAGES = 2
        const val PAGE_SIZE = 100
    }
}
