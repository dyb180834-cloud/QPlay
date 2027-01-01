package com.qplay.app.update

import java.io.BufferedReader
import java.io.InputStreamReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [GiteeHtmlSource] 解析单测：金样本 = 2026-10-23 侦察存档的真实 releases 页面
 * （`gitee-releases-page-minimal.html`，页面中 4 个 release 附件块原样提取，
 * 无关的 91 KB 页面噪音已剥离，来源说明见文件头注释），另造「tag 带 -preview
 * 后缀」「资产列表混入 -debug.apk」两个合成用例。
 *
 * 金样本 fixture 会随 Gitee 改版过期，**不能作为唯一防线** —— 线上解析失败时靠
 * 生产代码里的诊断日志（页面字节数 + 候选命中数 + 跳过原因）远程定位。
 */
class GiteeHtmlSourceTest {

    private fun logs() = mutableListOf<String>()

    private fun warns() = mutableListOf<String>()

    private fun source(logs: MutableList<String>, warns: MutableList<String> = mutableListOf()) =
        GiteeHtmlSource(log = { logs.add(it) }, warn = { warns.add(it) })

    private fun fixture(): String {
        val stream = requireNotNull(javaClass.getResourceAsStream("/gitee-releases-page-minimal.html"))
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    }

    @Test
    fun `gold sample page normalizes old repo links to current base`() {
        val release = source(logs()).parsePage(fixture())
        assertEquals("0.1.10.1", release?.versionName)
        // 金样本存档自上游 guo-zhc/MiAuto 的真实页面（见 fixture 头注释），附件名仍是 MiAuto-*。
        // 期望附件名已改为 QPlay-{tag去v}.apk，所以这份旧页面命不中精确匹配，走的是次选
        // （第一个非 debug 候选）；精确匹配与取 max 由下面几个 QPlay-* 合成用例钉住。
        // 0.2.1 起 fork 迁到 deku772/QPlay，生产端把相对链接统一重写到当前基址
        // （UpdateSource.REPO_BASE_URL）—— 断言按迁移后的基址写、附件名保持存档原样，
        // 顺带钉住「旧仓库页面也能归一到新基址」这一行为。
        assertEquals(
            "https://gitee.com/deku772/QPlay/releases/download/v0.1.10.1/MiAuto-0.1.10.1.apk",
            release?.apkUrl
        )
        assertEquals(
            "https://gitee.com/deku772/QPlay/releases/download/v0.1.10.1/MiAuto-0.1.10.1.apk.sha256",
            release?.sha256Url
        )
    }

    @Test
    fun `exact match wins over debug package and source archives`() {
        val html = """
            <a href="/deku772/QPlay/releases/download/v0.1.10.1/QPlay-0.1.10.1-debug.apk">debug</a>
            <a href="/deku772/QPlay/releases/download/v0.1.10.1/QPlay-0.1.10.1.apk">apk</a>
            <a href="/deku772/QPlay/releases/download/v0.1.10.1/v0.1.10.1.zip">src</a>
        """.trimIndent()
        val release = source(logs()).parsePage(html)
        assertEquals("0.1.10.1", release?.versionName)
        assertTrue(release!!.apkUrl.endsWith("/QPlay-0.1.10.1.apk"))
    }

    @Test
    fun `preview suffix tag is normalized and still selected`() {
        // 合成用例①：tag 带 -preview 后缀（期望文件名由 tag 推导：QPlay-0.1.11-preview.apk）
        val html = """
            <a href="/deku772/QPlay/releases/download/v0.1.11-preview/QPlay-0.1.11-preview.apk">preview</a>
            <a href="/deku772/QPlay/releases/download/v0.1.9/QPlay-0.1.9.apk">stable</a>
        """.trimIndent()
        val release = source(logs()).parsePage(html)
        assertEquals("0.1.11-preview", release?.versionName)
        assertTrue(VersionComparator.compare("0.1.11-preview", "0.1.10.2")!! > 0)
    }

    @Test
    fun `max is taken across exact matches regardless of DOM order`() {
        // DOM 顺序最新在前只是约定，代码层不信任它：按版本号取 max
        val html = """
            <a href="/deku772/QPlay/releases/download/v0.1.9/QPlay-0.1.9.apk">a</a>
            <a href="/deku772/QPlay/releases/download/v0.1.10.1/QPlay-0.1.10.1.apk">b</a>
            <a href="/deku772/QPlay/releases/download/v0.1.8/QPlay-0.1.8.apk">c</a>
        """.trimIndent()
        assertEquals("0.1.10.1", source(logs()).parsePage(html)?.versionName)
    }

    @Test
    fun `debug-only asset list yields null`() {
        // 合成用例②：资产列表只有 debug 包（applicationId 是 com.qplay.app.debug，装上是另一个 App）
        val html = """
            <a href="/deku772/QPlay/releases/download/v0.1.10.1/QPlay-0.1.10.1-debug.apk">debug</a>
        """.trimIndent()
        val logs = logs()
        assertNull(source(logs).parsePage(html))
        assertTrue(logs.any { it.contains("候选命中 1") || it.contains("1 个候选全部被跳过") })
        assertTrue(logs.any { it.contains("debug 包，排除") })
    }

    @Test
    fun `secondary fallback when exact name drifts`() {
        // 附件名微调（非 MiAuto-{v}.apk 也非 -debug）→ 次选 + WARN
        val html = """
            <a href="/guo-zhc/MiAuto/releases/download/v0.1.10.1/miauto-release-0.1.10.1.apk">x</a>
        """.trimIndent()
        val warns = warns()
        val release = source(logs(), warns).parsePage(html)
        assertEquals("0.1.10.1", release?.versionName)
        assertTrue(release!!.apkUrl.endsWith("/miauto-release-0.1.10.1.apk"))
        assertTrue(warns.any { it.contains("次选候选") })
    }

    @Test
    fun `empty page logs diagnostics and yields null`() {
        val logs = logs()
        assertNull(source(logs).parsePage("<html><body>nothing here</body></html>"))
        assertTrue(logs.any { it.contains("候选命中 0") && it.contains("字符") })
    }
}
