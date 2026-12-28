package com.qplay.app

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 离线日志二维码（[QrLogCodec]）的行为钉死：
 * 1. 编→解往返一致（单张 / 多张 / 截断）；
 * 2. 每张码的 URL 长度受控（<= ~1060 字符），ECC M 下 QR 版本 <= 27（121 模块）——
 *    这是 0.9.8「扫第一张没反应」的根因：旧版 2800 字符/张是 V40（177 模块），车机弹窗里
 *    只有 2~3px/模块，手机扫不动；
 * 3. 校验位能识别混轮 / 缺张 / 截断；旧版无校验后缀的码仍可解；
 * 4. ZXing 渲染成 800px 位图后还能被 QRCodeReader 原样读回（内容本身合法可扫）。
 */
class QrLogCodecTest {

    private fun sampleReport(lines: Int): String = buildString {
        append("QPlay device info [CarLink]  |  generated 2026-12-27 19:04:01\n")
        append("================================================\n")
        append("QUICK           : 0.9.9-debug (148) | Android 13 API 33 | 64-bit | abi=arm64-v8a | libs=OK\n")
        append("sdkInitResult   : SUCCESS ★\n")
        append("sdkInit         : ALLOWED (API>=23)\n")
        append("model           : 车机测试机 · 中文日志\n")
        for (i in 0 until lines) {
            append("12-27 18:49:%02d [I] [58] SdkLogCapture.flush | SDK UCar_UCarConnectProxy: notify share link service connected #%d\n"
                .format(i % 60, i))
        }
        append("--- end of device info ---\n")
    }

    @Test
    fun roundtrip_single_and_multi() {
        for (lines in listOf(0, 20, 80, 200)) {
            val report = sampleReport(lines)
            val codes = QrLogCodec.encode(report)
            assertTrue("codes empty for lines=$lines", codes.isNotEmpty())
            assertEquals("decode mismatch for lines=$lines", report, QrLogCodec.decode(codes))
        }
    }

    @Test
    fun chunk_urls_stay_small_and_balanced() {
        val report = sampleReport(200)
        val codes = QrLogCodec.encode(report)
        assertTrue("expected multi-chunk", codes.size in 2..8)
        val dataLens = codes.map { code -> code.substringAfter("#QP1:").split(':')[2].length }
        // 每张 URL 长度 <= 1062 字符（ECC M 下 V26 上限），且各张数据段长度差 <= 1（均衡分片）
        for (code in codes) {
            assertTrue("url too long (${code.length}): ${code.take(60)}…", code.length <= 1062)
            assertTrue(code.startsWith(QrLogCodec.DECODER_URL + "#QP1:"))
        }
        assertTrue("chunks not balanced: $dataLens", dataLens.max() - dataLens.min() <= 1)
        // 整条 URL 的 QR 版本 <= 27（121 模块），不再掉到 V40
        val hints = mapOf<EncodeHintType, Any>(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        for (code in codes) {
            val qr = Encoder.encode(code, ErrorCorrectionLevel.M, hints)
            assertTrue("QR version ${qr.version} too dense for ${code.length} chars", qr.version.versionNumber <= 27)
        }
    }

    @Test
    fun crc_detects_mixed_missing_and_corrupted_chunks() {
        val a = sampleReport(200)
        val b = a.replace("车机测试机", "另一台车机X")
        val codesA = QrLogCodec.encode(a)
        val codesB = QrLogCodec.encode(b)
        assertEquals(codesA.size, codesB.size)
        // 混入另一轮的一张：校验失败
        val mixed = codesA.toMutableList().also { it[1] = codesB[1] }
        assertNull(QrLogCodec.decode(mixed))
        // 缺一张：不完整
        assertNull(QrLogCodec.decode(codesA.drop(1)))
        // 数据段被截断（模拟扫码只扫到一半）
        val truncated = codesA.mapIndexed { i, c ->
            if (i == 0) c.dropLast(30) else c
        }
        assertNull(QrLogCodec.decode(truncated))
        // 乱序也能拼回来
        assertEquals(a, QrLogCodec.decode(codesA.reversed()))
    }

    @Test
    fun legacy_code_without_crc_still_decodes() {
        val report = sampleReport(30)
        val codes = QrLogCodec.encode(report)
        // 去掉末尾 :<crc>（旧版 App 生成的码没有这一段，新解码页必须兼容）
        val legacy = codes.map { it.substringBeforeLast(':') }
        assertEquals(report, QrLogCodec.decode(legacy))
    }

    @Test
    fun oversized_report_is_truncated_not_dropped() {
        val huge = sampleReport(4000)
        val codes = QrLogCodec.encode(huge)
        assertTrue(codes.isNotEmpty())
        val decoded = QrLogCodec.decode(codes)
        assertNotNull(decoded)
        assertTrue(decoded!!.contains("报告已截断"))
        assertTrue(decoded.startsWith("QPlay device info [CarLink]"))
        assertTrue(codes.all { it.length <= 1062 })
    }

    @Test
    fun qr_bitmap_roundtrip_via_zxing_reader() {
        val report = sampleReport(120)
        val codes = QrLogCodec.encode(report)
        val hints = mapOf<EncodeHintType, Any>(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to "M",
        )
        for (code in codes) {
            val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 800, 800, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h) { i ->
                if (matrix.get(i % w, i / w)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
            val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels)))
            val result = QRCodeReader().decode(bitmap, mapOf(DecodeHintType.CHARACTER_SET to "UTF-8"))
            assertEquals(code, result.text)
        }
    }
}
