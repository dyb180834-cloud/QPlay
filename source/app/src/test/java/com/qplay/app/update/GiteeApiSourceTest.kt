package com.qplay.app.update

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

/**
 * [GiteeApiSource] 资产过滤单测。
 *
 * org.json 在本地单测里来自 mockable android.jar（Stub），必须跑 Robolectric 才有真实实现。
 * Conscrypt 关掉：本测试不走 TLS，而应用自带的 Android-only conscrypt 原生库在 JVM 单测里
 * 加载不了（同 LocaleHelperTest 先例）。
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GiteeApiSourceTest {

    private fun logs() = mutableListOf<String>()

    @Test
    fun `exact asset name wins over source archives and debug package`() {
        val json = """
            [
              {
                "tag_name": "v0.1.10.1",
                "assets": [
                  {"name": "v0.1.10.1.zip", "browser_download_url": "https://gitee.com/attachments/v0.1.10.1.zip"},
                  {"name": "v0.1.10.1.tar.gz", "browser_download_url": "https://gitee.com/attachments/v0.1.10.1.tar.gz"},
                  {"name": "QPlay-0.1.10.1-debug.apk", "browser_download_url": "https://gitee.com/attachments/QPlay-0.1.10.1-debug.apk"},
                  {"name": "QPlay-0.1.10.1.apk", "browser_download_url": "https://gitee.com/attachments/QPlay-0.1.10.1.apk"}
                ]
              },
              {
                "tag_name": "v0.1.9",
                "assets": [
                  {"name": "QPlay-0.1.9.apk", "browser_download_url": "https://gitee.com/attachments/QPlay-0.1.9.apk"}
                ]
              }
            ]
        """.trimIndent()
        val logs = logs()
        val releases = GiteeApiSource(log = { logs.add(it) }).parseReleases(JSONArray(json))
        assertEquals(2, releases.size)
        val max = VersionComparator.max(releases)
        assertEquals("0.1.10.1", max?.versionName)
        assertEquals("https://gitee.com/attachments/QPlay-0.1.10.1.apk", max?.apkUrl)
        // 0.9.29：sha256 随 Release 资产走，不再用 raw/master/releases/（该目录已不放 .sha256）。
        assertEquals(
            "https://gitee.com/deku772/QPlay/releases/download/v0.1.10.1/QPlay-0.1.10.1.apk.sha256",
            max?.sha256Url
        )
    }

    @Test
    fun `release without exact asset is skipped`() {
        val json = """
            [
              {
                "tag_name": "v0.1.10.1",
                "assets": [
                  {"name": "QPlay-0.1.10.1-debug.apk", "browser_download_url": "https://gitee.com/attachments/debug.apk"}
                ]
              }
            ]
        """.trimIndent()
        val logs = logs()
        val releases = GiteeApiSource(log = { logs.add(it) }).parseReleases(JSONArray(json))
        assertTrue(releases.isEmpty())
        assertTrue(logs.any { it.contains("无精确资产") })
        assertNull(VersionComparator.max(releases))
    }

    @Test
    fun `missing tag or assets are skipped`() {
        val json = """
            [
              {"tag_name": "", "assets": [{"name": "QPlay-.apk", "browser_download_url": "u"}]},
              {"tag_name": "v0.1.9"},
              {"name": "not a release"}
            ]
        """.trimIndent()
        val logs = logs()
        assertTrue(GiteeApiSource(log = { logs.add(it) }).parseReleases(JSONArray(json)).isEmpty())
    }
}
