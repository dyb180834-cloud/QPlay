package com.qplay.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [ManifestSource] 真实 HTTP 拉取行为单测（本机 loopback，无外网依赖）。
 *
 * 钉住 0.9.29 的关键行为：
 *  1. 国内优先顺序（CNB → R2 → GitHub）；
 *  2. 单个地址 404 / 非法 JSON 会跳过，继续下一个；
 *  3. 清单可读但未登记当前客户端 → NotListed 立即停止（换皮包不回退）；
 *  4. 总截止时间生效：慢地址超时后不再继续试后续地址，不会长时间挂住 UI。
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ManifestSourceTest {

    private val qplayPkg = "com.qplay.app"
    private val qplayCert = "3464200ac28fa4ed3482c38143f1012da2aab4180ae952aedb7b9bfbfacb3f65"
    private val sha = "37514964ac03b1cf87938635b0d15407175fe75175a950254abcc263ff23cf34"

    private data class Reply(val status: Int, val body: String, val delayMs: Long = 0)

    private class LoopbackHttp {
        private val routes = ConcurrentHashMap<String, Reply>()
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

        fun serve(path: String, status: Int, body: String, delayMs: Long = 0) {
            routes[path] = Reply(status, body, delayMs)
        }

        fun start() {
            val worker = Thread({
                while (running.get()) {
                    try {
                        val client = socket.accept()
                        Thread({
                            try {
                                val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                                val request = reader.readLine() ?: return@Thread
                                val path = request.split(" ").getOrNull(1).orEmpty()
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                                val reply = routes[path] ?: Reply(404, "not found")
                                if (reply.delayMs > 0) Thread.sleep(reply.delayMs)
                                val bytes = reply.body.toByteArray(StandardCharsets.UTF_8)
                                val head = "HTTP/1.0 ${reply.status} OK\r\nContent-Type: application/json\r\n" +
                                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                client.getOutputStream().use { out ->
                                    out.write(head.toByteArray(StandardCharsets.US_ASCII))
                                    out.write(bytes)
                                    out.flush()
                                }
                            } catch (_: Exception) {
                                // 客户端先断开（超时）：忽略，继续服务下一个请求
                            } finally {
                                try { client.close() } catch (_: Exception) { }
                            }
                        }, "manifest-loopback-client").apply { isDaemon = true }.start()
                    } catch (_: Exception) {
                        break
                    }
                }
            }, "manifest-loopback-server").apply { isDaemon = true }
            worker.start()
        }

        fun stop() {
            running.set(false)
            try { socket.close() } catch (_: Exception) { }
        }
    }

    private fun withServer(block: (LoopbackHttp) -> Unit) {
        val server = LoopbackHttp()
        server.start()
        try {
            block(server)
        } finally {
            server.stop()
        }
    }

    private fun manifest(pkg: String = qplayPkg, cert: String = qplayCert) = """
        {"schemaVersion":1,"apps":[{
          "packageName":"$pkg","versionName":"0.9.28","versionCode":167,
          "certificateSha256":"$cert","apk":"QPlay-0.9.28.apk",
          "apkUrl":"https://gitee.com/deku772/QPlay/releases/download/v0.9.28/QPlay-0.9.28.apk",
          "sha256":"$sha","sizeBytes":13691946
        }]}
    """.trimIndent()

    @Test
    fun `domestic sources come first`() {
        assertEquals(ManifestSource.URL_STORE_CNB, ManifestSource.DEFAULT_URLS[0])
        assertEquals(ManifestSource.URL_STORE_R2, ManifestSource.DEFAULT_URLS[1])
        assertEquals(ManifestSource.URL_GITHUB_LATEST, ManifestSource.DEFAULT_URLS[2])
    }

    @Test
    fun `skips unavailable and invalid sources until a valid manifest`() {
        withServer { server ->
            server.serve("/missing", 404, "not found")
            server.serve("/invalid", 200, "not json")
            server.serve("/ok", 200, manifest())
            val outcome = ManifestSource(
                qplayPkg, setOf(qplayCert),
                urls = listOf("${server.baseUrl}/missing", "${server.baseUrl}/invalid", "${server.baseUrl}/ok"),
                log = {}
            ).fetchLatest()
            assertTrue(outcome is ManifestOutcome.Found)
            val r = (outcome as ManifestOutcome.Found).release
            assertEquals("0.9.28", r.versionName)
            assertEquals(sha, r.sha256)
        }
    }

    @Test
    fun `unlisted client stops immediately without trying later sources`() {
        withServer { server ->
            server.serve("/fork", 200, manifest(pkg = "com.dpcar.app"))
            server.serve("/official", 200, manifest())
            val outcome = ManifestSource(
                qplayPkg, setOf(qplayCert),
                urls = listOf("${server.baseUrl}/fork", "${server.baseUrl}/official"),
                log = {}
            ).fetchLatest()
            assertTrue(outcome is ManifestOutcome.NotListed)
        }
    }

    @Test
    fun `overall deadline stops slow source and does not continue`() {
        withServer { server ->
            server.serve("/slow", 200, manifest(), delayMs = 2_000)
            server.serve("/ok", 200, manifest())
            val deadline = System.currentTimeMillis() + 200L
            val start = System.currentTimeMillis()
            val outcome = ManifestSource(
                qplayPkg, setOf(qplayCert),
                urls = listOf("${server.baseUrl}/slow", "${server.baseUrl}/ok"),
                log = {},
                deadlineMs = deadline
            ).fetchLatest()
            val elapsed = System.currentTimeMillis() - start
            assertTrue(outcome is ManifestOutcome.Unavailable)
            assertTrue("检测应在 1s 内因截止时间收口，实际 $elapsed ms", elapsed < 1_000L)
        }
    }
}
