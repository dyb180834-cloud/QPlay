package com.qplay.app

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

/**
 * 离线日志二维码编解码（2026-12-25 引入；2026-12-27 重构：降密度 + 校验 + 均衡分片）。
 *
 * <p>思路：raw deflate(level 9) 压紧日志 → Base32（A-Z2-7，URL fragment 安全，不需要百分号转义）
 * → 切成多张二维码，每张是一段 `https://…/qr.html#QP1:<总数>:<序号>:<数据>:<校验>`。
 * 手机扫开后由 [qr.html] 在浏览器本地解压成纯文本日志，不上传任何服务器。
 *
 * <p>2026-12-27 实测教训（车主扫第一张没反应、扫最后一张才打开 HTML）：
 * 1. **单张码太密**：原来每张塞 2800 字符（QR Version 40，177 模块），在车机弹窗里只渲染到
 *    2~3px/模块，手机相机基本扫不动；最后一张因为短一截反而能扫开 → 看起来就是「扫第二张
 *    才回到 HTML」。现在每张最多 [MAX_CHUNK_CHARS] 字符，整条 URL 约 1058 字符，ECC M 下
 *    Version 26（121 模块），全屏大二维码时 6~8px/模块，好扫得多。
 * 2. **分片均衡**：按 `ceil(总长/张数)` 均分，不再出现「前几张超密、最后一张很小」。
 * 3. **整包校验**：每张都带同一份 CRC32（Base36，7 位），解码页拼完后校验；混入上一轮生成
 *    的码或某张被扫截断时能明确报错，而不是解出乱码。校验后缀是可选扩展，旧版解码页的
 *    正则会在数据段后停下，照样能解（向后兼容）。
 *
 * <p>二维码内容示例：`https://deku772.github.io/QPlay/qr.html#QP1:4:0:ABC…:0a1b2c3`，
 * 其中 `QP1` 为格式版本、`4` 为总张数、`0` 为当前张序号（0 起）、随后是 Base32(deflate(报告))
 * 的一段、最后是 7 位 Base36 校验。
 */
object QrLogCodec {

    /** GitHub Pages 上的纯前端解码页；扫码后在该页本地解压，不上传日志。 */
    const val DECODER_URL = "https://deku772.github.io/QPlay/qr.html"

    /**
     * 单张码的数据段上限（Base32 字符数）。1000 字符 + URL 前缀/头/校验 ≈ 1058 字符，
     * 在 ECC M 下是 QR Version 26（121 模块）；再大就会掉到 Version 30+，车机小屏上开始难扫。
     */
    private const val MAX_CHUNK_CHARS = 1000

    /**
     * 最多 8 张码：8 × 1000 Base32 字符 = 5000 字节压缩数据，足够覆盖约 16~20KB 的诊断报告。
     * 旧版解码页校验 `n<=8`，所以这个上限不能轻易调大（除非先更新解码页）。
     */
    private const val MAX_CHUNKS = 8

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** 超出容量时逐级裁剪原文的上限（UTF-8 字节）。 */
    private val TRUNCATE_STEPS = intArrayOf(48 * 1024, 32 * 1024, 24 * 1024, 16 * 1024, 8 * 1024)

    /** 解析单张码：`QP1:<总数>:<序号>:<Base32 数据>[:<7 位 Base36 校验>]`。 */
    private val CODE_RE = Regex("QP1:(\\d+):(\\d+):([A-Z2-7]+)(?::([0-9a-z]{7}))?")

    /**
     * 把报告编码为 1~[MAX_CHUNKS] 张二维码内容（URL）。装不下时返回空列表。
     */
    @JvmStatic
    fun encode(report: String): List<String> {
        if (report.isEmpty()) return emptyList()
        fun pack(text: String): List<String> {
            val payload = base32(deflate(text))
            val count = (payload.length + MAX_CHUNK_CHARS - 1) / MAX_CHUNK_CHARS
            if (count > MAX_CHUNKS) return emptyList()
            val crc = crc32Base36(payload)
            // 均衡分片：每张长度 = ceil(总长 / 张数)，所有码密度一致，避免「最后一张特别小」。
            val chunkLen = (payload.length + count - 1) / count
            return (0 until count).map { i ->
                val slice = payload.substring(i * chunkLen, minOf((i + 1) * chunkLen, payload.length))
                "$DECODER_URL#QP1:$count:$i:$slice:$crc"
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

    /**
     * 把一组离线码还原成报告原文（与解码页同一套规则：同轮、同总数、校验一致才返回）。
     * 主要给单测与自检用；任一条件不满足返回 null。
     */
    @JvmStatic
    fun decode(codes: List<String>): String? {
        var total = -1
        var crc: String? = null
        val chunks = HashMap<Int, String>()
        for (code in codes) {
            val m = CODE_RE.find(code) ?: continue
            val n = m.groupValues[1].toIntOrNull() ?: continue
            val idx = m.groupValues[2].toIntOrNull() ?: continue
            if (n !in 1..MAX_CHUNKS || idx !in 0 until n) continue
            if (total != -1 && total != n) return null
            total = n
            val c = m.groupValues.getOrNull(4).orEmpty()
            if (c.isNotEmpty()) {
                if (crc != null && crc != c) return null
                crc = c
            }
            chunks[idx] = m.groupValues[3]
        }
        if (total <= 0 || chunks.size != total) return null
        val joined = StringBuilder()
        for (i in 0 until total) joined.append(chunks[i] ?: return null)
        val payload = joined.toString()
        if (crc != null && crc32Base36(payload) != crc) return null
        return try {
            String(inflate(base32Decode(payload)), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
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

    private fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = try {
                    inflater.inflate(buf)
                } catch (_: Throwable) {
                    break
                }
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        } finally {
            inflater.end()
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

    private fun base32Decode(s: String): ByteArray {
        val out = ByteArrayOutputStream(s.length * 5 / 8)
        var buffer = 0
        var bits = 0
        for (ch in s) {
            val v = ALPHABET.indexOf(ch)
            if (v < 0) throw IllegalArgumentException("bad base32 char")
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** 整包 CRC32（对拼好的 Base32 数据串），固定 7 位小写 Base36，和 qr.html 里的实现一致。 */
    private fun crc32Base36(payload: String): String {
        val crc = CRC32()
        crc.update(payload.toByteArray(Charsets.US_ASCII))
        return crc.value.toString(36).padStart(7, '0')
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
