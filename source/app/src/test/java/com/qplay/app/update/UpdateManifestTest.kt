package com.qplay.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

/**
 * 更新清单（[UpdateManifest]）解析与匹配单测。
 *
 * 锁死「包名 + 签名证书指纹」双匹配语义：换皮 fork（包名或证书不同）在官方清单里
 * 必须 NotListed，不能把 QPlay 官方包当成自己的更新。
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class UpdateManifestTest {

    private val qplayPkg = "com.qplay.app"
    private val qplayCert = "3464200ac28fa4ed3482c38143f1012da2aab4180ae952aedb7b9bfbfacb3f65"
    private val sha = "37514964ac03b1cf87938635b0d15407175fe75175a950254abcc263ff23cf34"

    private fun qplayManifest(
        pkg: String = qplayPkg,
        cert: String = qplayCert,
        apkUrl: String? = "https://gitee.com/deku772/QPlay/releases/download/v0.9.28/QPlay-0.9.28.apk"
    ) = """
        {
          "schemaVersion": 1,
          "packageName": "com.qplay.app",
          "apps": [
            {
              "packageName": "$pkg",
              "versionCode": 167,
              "versionName": "0.9.28",
              "certificateSha256": "$cert",
              "apk": "QPlay-0.9.28.apk",
              ${if (apkUrl != null) "\"apkUrl\": \"$apkUrl\"," else ""}
              "sha256": "$sha",
              "sizeBytes": 13687850
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `matching package and cert returns release with inline sha`() {
        val result = UpdateManifest.parse(qplayManifest(), qplayPkg, setOf(qplayCert))
        assertTrue(result is UpdateManifest.ParseResult.Found)
        val r = (result as UpdateManifest.ParseResult.Found).release
        assertEquals("0.9.28", r.versionName)
        assertEquals(sha, r.sha256)
        assertEquals(167, r.versionCode)
        assertEquals(qplayCert, r.certificateSha256)
        assertEquals("https://gitee.com/deku772/QPlay/releases/download/v0.9.28/QPlay-0.9.28.apk", r.apkUrl)
        assertEquals("", r.sha256Url)
    }

    @Test
    fun `fork with different package is not listed`() {
        val result = UpdateManifest.parse(qplayManifest(), "com.dpcar.app", setOf(qplayCert))
        assertTrue(result is UpdateManifest.ParseResult.NotListed)
    }

    @Test
    fun `fork with different cert is not listed`() {
        val result = UpdateManifest.parse(qplayManifest(), qplayPkg, setOf("deadbeef"))
        assertTrue(result is UpdateManifest.ParseResult.NotListed)
    }

    @Test
    fun `invalid json is rejected`() {
        assertTrue(UpdateManifest.parse("not json", qplayPkg, setOf(qplayCert)) is UpdateManifest.ParseResult.Invalid)
        assertTrue(UpdateManifest.parse("{}", qplayPkg, setOf(qplayCert)) is UpdateManifest.ParseResult.Invalid)
    }

    @Test
    fun `missing apk url and no derivable source is not listed`() {
        val result = UpdateManifest.parse(qplayManifest(apkUrl = null), qplayPkg, setOf(qplayCert), sourceUrl = "https://example.com/x.json")
        assertTrue(result is UpdateManifest.ParseResult.NotListed)
    }

    @Test
    fun `store r2 catalog derives apk url from file name`() {
        val catalog = """
            {
              "schemaVersion": 1,
              "apps": [
                {"packageName": "com.other.app", "versionName": "1.0", "versionCode": 1, "certificateSha256": "aa", "apk": "x.apk", "sha256": "$sha"},
                {"packageName": "com.qplay.app", "name": "QPlay", "versionName": "0.9.27", "versionCode": 166, "certificateSha256": "$qplayCert", "apk": "QPlay-0.9.27.apk", "sha256": "$sha", "sizeBytes": 13687850}
              ]
            }
        """.trimIndent()
        val result = UpdateManifest.parse(catalog, qplayPkg, setOf(qplayCert), ManifestSource.URL_STORE_R2)
        assertTrue(result is UpdateManifest.ParseResult.Found)
        val r = (result as UpdateManifest.ParseResult.Found).release
        assertEquals("0.9.27", r.versionName)
        assertEquals("https://download.9.9studio.fun/releases/03APP/QPlay-0.9.27.apk", r.apkUrl)
        assertEquals("", r.sha256Url)
    }

    @Test
    fun `store cnb catalog derives tag from apk sha`() {
        val catalog = """
            {"apps":[{"packageName":"com.qplay.app","versionName":"0.9.27","versionCode":166,"certificateSha256":"$qplayCert","apk":"QPlay-0.9.27.apk","sha256":"$sha"}]}
        """.trimIndent()
        val result = UpdateManifest.parse(catalog, qplayPkg, setOf(qplayCert), ManifestSource.URL_STORE_CNB)
        val r = (result as UpdateManifest.ParseResult.Found).release
        assertEquals(
            "https://cnb.cool/9.9studio/03APP_download/-/releases/download/03APP-$sha/QPlay-0.9.27.apk",
            r.apkUrl
        )
    }

    @Test
    fun `inline sha release passes policy and trusted hosts include store and github`() {
        val policy = UpdatePolicy("0.9.26")
        val release = RemoteRelease(
            versionName = "0.9.27",
            apkUrl = "https://download.9.9studio.fun/releases/03APP/QPlay-0.9.27.apk",
            sha256Url = "",
            sha256 = sha
        )
        assertTrue(policy.decide(release) is UpdateDecision.UpdateAvailable)
        assertTrue(policy.isTrustedUrl("https://github.com/deku772/QPlay/releases/download/v0.9.27/QPlay-0.9.27.apk"))
        assertTrue(policy.isTrustedUrl("https://cnb.cool/9.9studio/03APP_download/-/releases/download/03APP-catalog/catalog.json"))
        assertFalse(policy.isTrustedUrl("https://github.com.evil.com/x.apk"))
        assertFalse(policy.isTrustedUrl("https://download.9.9studio.fun.evil.com/x.apk"))
    }

    @Test
    fun `blank sha everywhere is still invalid`() {
        val policy = UpdatePolicy("0.9.26")
        val release = RemoteRelease("0.9.27", "https://download.9.9studio.fun/releases/03APP/QPlay-0.9.27.apk", "", sha256 = null)
        assertTrue(policy.decide(release) is UpdateDecision.InvalidSource)
    }
}
