package com.qplay.app

import android.content.Context
import com.andrerinas.openheadunit.utils.DiagnosticJournal
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * 「查看设备信息」的扫码取日志（2026-12-24 用户要求）。
 *
 * <p><b>为什么不是把日志编码进二维码</b>：二维码单个最多约 2~3KB，而一份设备信息加最近连接日志
 * 是几十 KB、完整日志文件到 4MB —— 塞不进去。车机上复制出来的文本又没有地方粘（车主只能拍照），
 * 所以改成：车机自己起一个**只读**的 HTTP 小服务，二维码里放它的地址；手机和车机在同一网络时
 * （CarLink 无线本来就把手机接进车机的热点/P2P 组）扫码就能打开页面，直接复制全文、下载完整日志。
 *
 * <p><b>安全边界</b>：只在诊断页的扫码弹窗打开期间存活，局域网里知道地址的人在此期间可以读；
 * 只提供只读的 GET（设备信息文本 + 日志文件尾部），不接收任何上传或写操作；报告里只有诊断文本
 * （DiagnosticJournal 已做敏感信息脱敏），不含凭据。
 *
 * <p>没有网络（取不到 IP）时调用方要退回「复制 / 分享」——这是连接失败场景下的常态，服务照起，
 * 但界面如实说明二维码不可用。
 */
object DiagShareServer {

    /** 日志下载最多给多少字节：4MB 全文在车上慢慢传不如给最后一段现场。 */
    private const val JOURNAL_MAX_BYTES = 1024 * 1024

    class Session internal constructor(
        private val server: ServerSocket,
        val port: Int,
        val token: String,
        val ips: List<String>,
    ) : Closeable {

        /** 手机能扫的地址（按车机自己的网卡地址拼，与二维码内容同源）。 */
        val urls: List<String> get() = ips.map { "http://$it:$port/$token" }

        override fun close() {
            try {
                server.close()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * 起服务。[buildReport] 在每次请求时调用（页面刷新拿到最新文本），[buildReport] 里不要读大文件。
     */
    @JvmStatic
    fun start(app: Context, buildReport: () -> String): Session {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(0))
        val ctx = app.applicationContext
        thread(name = "DiagShareServer", isDaemon = true) {
            while (!ss.isClosed) {
                val socket = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                thread(name = "DiagShareConn", isDaemon = true) {
                    try {
                        serve(ctx, socket, TOKEN, buildReport)
                    } catch (_: Throwable) {
                        // 单个连接出错不影响服务。
                    } finally {
                        try {
                            socket.close()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
        return Session(ss, ss.localPort, TOKEN, localIps())
    }

    // ---------------- HTTP ----------------

    private fun serve(
        ctx: Context,
        socket: Socket,
        token: String,
        buildReport: () -> String,
    ) {
        socket.soTimeout = 10_000
        val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
        val requestLine = input.readLine() ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2 || parts[0] != "GET") {
            respond(socket.getOutputStream(), 405, "text/plain; charset=utf-8", "only GET".toByteArray())
            return
        }
        // 请求行之后把头部读完（不解析），避免客户端等我们收包。
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
        }
        val path = parts[1].substringBefore('?').trimEnd('/')
        val segments = path.trimStart('/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments[0] != token) {
            respond(socket.getOutputStream(), 404, "text/plain; charset=utf-8", "not found".toByteArray())
            return
        }
        val out = socket.getOutputStream()
        when (segments.getOrNull(1)) {
            null -> {
                val html = htmlPage(buildReport())
                respond(out, 200, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            }
            "report.txt" -> {
                respond(out, 200, "text/plain; charset=utf-8", buildReport().toByteArray(Charsets.UTF_8))
            }
            "journal" -> {
                val bytes = journalTail(ctx)
                respond(out, 200, "text/plain; charset=utf-8", bytes)
            }
            else -> respond(out, 404, "text/plain; charset=utf-8", "not found".toByteArray())
        }
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val head = buildString {
            append("HTTP/1.1 ").append(code).append(if (code == 200) " OK" else " ERR").append("\r\n")
            append("Content-Type: ").append(type).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    /** 完整日志的尾部（最多 [JOURNAL_MAX_BYTES]）：车辆存储有限、页面用手机打开也不需要整份。 */
    private fun journalTail(ctx: Context): ByteArray {
        val file = try {
            DiagnosticJournal.currentDiskFile()
        } catch (_: Throwable) {
            null
        } ?: return "（车机这边还没有落盘的诊断日志）\n".toByteArray(Charsets.UTF_8)
        return try {
            readTail(file, JOURNAL_MAX_BYTES)
        } catch (_: Throwable) {
            "（日志文件读不出来）\n".toByteArray(Charsets.UTF_8)
        }
    }

    private fun readTail(file: File, max: Int): ByteArray {
        if (!file.isFile) return ByteArray(0)
        val len = file.length()
        val size = if (len > max) max.toInt() else len.toInt()
        val buf = ByteArray(size)
        java.io.FileInputStream(file).use { input ->
            if (len > max) input.skip(len - max)
            var read = 0
            while (read < size) {
                val n = input.read(buf, read, size - read)
                if (n < 0) break
                read += n
            }
            if (read < size) return buf.copyOf(read)
        }
        return buf
    }

    // ---------------- 页面 ----------------

    private fun htmlPage(report: String): String {
        val escaped = escapeHtml(report)
        val logDir = try {
            DiagnosticJournal.currentDiskFile()?.parentFile?.absolutePath ?: "-"
        } catch (_: Throwable) {
            "-"
        }
        return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>QPlay 设备信息</title>
<style>
body{margin:0;padding:16px;font:14px/1.55 -apple-system,"PingFang SC","Noto Sans SC",sans-serif;background:#f5f5f3;color:#1c1c1c}
h1{font-size:17px;margin:0 0 4px}
.muted{color:#666;font-size:12px;margin:0 0 14px}
.bar{display:flex;gap:10px;margin:0 0 14px;flex-wrap:wrap}
button,a.btn{appearance:none;border:1px solid #bbb;background:#fff;border-radius:10px;padding:10px 16px;font-size:14px;color:#1c1c1c;text-decoration:none}
pre{background:#fff;border:1px solid #ddd;border-radius:12px;padding:12px;white-space:pre-wrap;word-break:break-all;font:12px/1.5 ui-monospace,Menlo,monospace}
</style>
</head>
<body>
<h1>QPlay 设备信息</h1>
<p class="muted">车机日志目录：$logDir</p>
<div class="bar">
  <button id="copy">复制全文</button>
  <a class="btn" href="report.txt">下载报告 .txt</a>
  <a class="btn" href="journal">下载完整日志</a>
</div>
<pre id="text">$escaped</pre>
<script>
document.getElementById('copy').onclick=async()=>{
  const t=document.getElementById('text').innerText;
  try{await navigator.clipboard.writeText(t);}catch(e){const r=document.createRange();r.selectNodeContents(document.getElementById('text'));const s=getSelection();s.removeAllRanges();s.addRange(r);document.execCommand('copy');}
  const b=document.getElementById('copy');b.textContent='已复制';setTimeout(()=>b.textContent='复制全文',1500);
};
</script>
</body>
</html>
""".trimIndent()
    }

    private fun escapeHtml(s: String): String = buildString(s.length + 64) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(c)
            }
        }
    }

    // ---------------- 地址 ----------------

    /**
     * 离线二维码（2026-12-25 用户要求）：整份报告 gzip + base64 装进**一个**二维码。
     *
     * <p>报告全文约 6~8KB，压缩后 1KB 左右、base64 约 1.4KB —— 单码容量（约 2.9KB）装得下。
     * 手机相机扫开后长按复制整段文字发给开发者即可，不需要网络、不需要逐张扫。
     * 装不下（报告异常大）时返回 null，界面退回「复制 / 分享」。
     */
    @JvmStatic
    fun offlineCode(report: String): String? {
        val gz = gzip(report)
        val b64 = android.util.Base64.encodeToString(gz, android.util.Base64.NO_WRAP)
        return if (b64.length <= OFFLINE_MAX_CHARS) "QRPLAY:$b64" else null
    }

    /** 单码容量留余量：QR 二进制上限约 2953 字节，文本模式更紧。 */
    private const val OFFLINE_MAX_CHARS = 2400

    private fun gzip(text: String): ByteArray = try {
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bos).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        bos.toByteArray()
    } catch (t: Throwable) {
        text.toByteArray(Charsets.UTF_8)
    }

    /** 一次性 token（2026-12-25 用户要求固定为 qplay，不再随机）。
     *
     * <p>安全性权衡：服务只在诊断页弹窗打开期间存活，关弹窗即停；局域网内知道地址的人
     * 在此期间能看到设备信息（本来就是给开发者看的诊断文本，不含凭据——DiagnosticJournal 已脱敏）。
     * 固定 token 的好处：地址短、二维码小，且在车机热点这种「手机本来就连着车机」的场景里
     * 局域网隔离本来就靠 Wi-Fi 隔离，不靠这个 token。
     */
    private const val TOKEN = "qplay"

    /**
     * 车机自己的 IPv4 地址，按「手机最可能连得到」排序：Wi-Fi 系网卡（wlan/p2p/ap）在前，
     * 其次以太网，最后其它。多个地址都给出来（有的车机同时挂着 wlan0 与 p2p0）。
     */
    private fun localIps(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { nic -> runCatching { nic.isUp && !nic.isLoopback }.getOrDefault(false) }
            .sortedBy { nic ->
                val n = nic.name.lowercase()
                when {
                    n.startsWith("p2p") -> 0
                    n.startsWith("wlan") || n.startsWith("ap") -> 1
                    n.startsWith("eth") -> 2
                    else -> 3
                }
            }
            .flatMap { nic ->
                nic.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
                    .mapNotNull { it.hostAddress }
            }
            .distinct()
    } catch (t: Throwable) {
        emptyList()
    }
}
