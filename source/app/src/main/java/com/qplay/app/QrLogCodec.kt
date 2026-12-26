package com.qplay.app

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * 离线日志二维码编解码（2026-12-25：替代 DiagShareServer 原来的 gzip + Base64 单码）。
 *
 * <p>三条优化叠加，把单码可携带的日志正文提高约 3~4 倍：
 * 1. **raw deflate level 9**：比 gzip 默认等级压得更紧，还省掉 gzip 头尾 18 字节；
 * 2. **Base32（RFC 4648，A-Z2-7）**：全大写、无 `%`/空格，放进 URL fragment 不需要百分号转义，
 *    且字符全部落在 QR Alphanumeric 字符集内（将来走纯字母数字模式还能再省 31% 位宽）；
 * 3. **自动分片**：报告压完超过单码容量时切成多张码，扫码端 [qr.html] 按序号自动合并，
 *    所有解码都在手机浏览器本地完成，日志不上传任何服务器、也不需要手机连车机网络。
 *
 * <p>二维码内容形如 `https://deku772.github.io/QPlay/qr.html#QP1:2:0:ABC...`，
 * 其中 `QP1` 为格式版本、`2` 为总片数、`0` 为当前片序号（0 起）、后面是 Base32(deflate(报告)) 的一段。
 * 手机相机扫开即看到纯文本日志和「复制全文」按钮，直接粘进群里即可。
 */
object QrLogCodec {

    /** GitHub Pages 上的纯前端解码页；扫码后在该页本地解压，不上传日志。 */
    const val DECODER_URL = "https://deku772.github.io/QPlay/qr.html"

    /** QR V40-L 字节模式上限 2953 字节；留 ~150 字节余量给 URL 与转义。 */
    private const val MAX_QR_CHARS = 2800

    /** 最多 8 张码：约 13KB 压缩数据，足够覆盖 40KB 以上的诊断报告。 */
    private const val MAX_CHUNKS = 8

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** 超出容量时逐级裁剪原文的上限（UTF-8 字节）。 */
    private val TRUNCATE_STEPS = intArrayOf(48 * 1024, 32 * 1024, 24 * 1024, 16 * 1024, 8 * 1024)

    /**
     * 把报告编码为 1~[MAX_CHUNKS] 张二维码内容（URL）。装不下时返回空列表。
     */
    @JvmStatic
    fun encode(report: String): List<String> {
        if (report.isEmpty()) return emptyList()
        fun pack(text: String): List<String> {
            val payload = base32(deflate(text))
            val count = (payload.length + MAX_QR_CHARS - 1) / MAX_QR_CHARS
            if (count > MAX_CHUNKS) return emptyList()
            if (count <= 1) return listOf("$DECODER_URL#QP1:1:0:$payload")
            return (0 until count).map { i ->
                val slice = payload.substring(i * MAX_QR_CHARS, minOf((i + 1) * MAX_QR_CHARS, payload.length))
                "$DECODER_URL#QP1:$count:$i:$slice"
            }
        }
        pack(report).let { if (it.isNotEmpty()) return it }
        // 极端大的报告：按档位截断原文后重试，末尾明确标注被截断，不静默丢数据。
        for (limit in TRUNCATE_STEPS) {
            val cut = truncateUtf8(report, limit)
            if (cut.length >= report.length) break
            pack("$cut\n\n... (QR 容量限制，报告已截断；完整内容请用「复制 / 分享」)\n").let {
                if (it.isNotEmpty()) return it
            }
        }
        return emptyList()
    }

    /** raw deflate（level 9）：日志行重复前缀多，压缩率比 gzip 默认等级明显更高。 */
    private fun deflate(text: String): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        return try {
            val bos = ByteArrayOutputStream()
            DeflaterOutputStream(bos, deflater, 8192).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            bos.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /** RFC 4648 Base32，无填充；只允许 A-Z2-7，URL fragment 安全。 */
    private fun base32(data: ByteArray): String = buildString((data.size * 8 + 4) / 5) {
        var buffer = 0
        var bits = 0
        for (byte in data) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                append(ALPHABET[(buffer ushr bits) and 0x1F])
            }
        }
        if (bits > 0) append(ALPHABET[(buffer shl (5 - bits)) and 0x1F])
    }

    /** 按 UTF-8 字节上限截断，避免把多字节汉字切成乱码。 */
    private fun truncateUtf8(text: String, maxBytes: Int): String {
        var bytes = 0
        for (i in text.indices) {
            val c = text[i]
            val n = when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                c.code < 0x10000 -> 3
                else -> 4
            }
            if (bytes + n > maxBytes) return text.substring(0, i)
            bytes += n
        }
        return text
    }
}
