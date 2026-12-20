package com.qplay.app

import com.qplay.app.ApReusePolicy.ApState
import com.qplay.app.ApReusePolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 钉住「AP 复用」策略的全部判定组合（方案 D-A1 / D-C1 用例组 1）。
 * 车机上才看得出差别的东西，全在 JVM 里先钉死：任何一条判定漂移，真机上的表现
 * 要么是 SDK 改写热点配置（P1 复发），要么是给了手机一套连不上的假 AP 信息。
 */
class ApReusePolicyTest {

    // 全部条件就绪的基准输入
    private val ok = Args(
        flag = true, transport = "ap", apState = ApState.ENABLED,
        ssid = "MiCar-Hotspot", password = "12345678", healthy = true,
    )

    private data class Args(
        val flag: Boolean, val transport: String, val apState: ApState,
        val ssid: String?, val password: String?, val healthy: Boolean,
    )

    private fun decide(a: Args): Decision = ApReusePolicy.decide(
        a.flag, a.transport, a.apState, a.ssid, a.password, a.healthy,
    )

    @Test
    fun `all conditions met reuses`() {
        assertEquals(Decision.REUSE, decide(ok))
    }

    @Test
    fun `flag off means not applicable regardless of everything else`() {
        // D0.3 铁律：开关关 = 行为与历史版本完全一致，哪怕热点开着、配置全对
        assertEquals(Decision.NOT_APPLICABLE, decide(ok.copy(flag = false)))
    }

    @Test
    fun `p2p transport means not applicable`() {
        assertEquals(Decision.NOT_APPLICABLE, decide(ok.copy(transport = "p2p")))
    }

    @Test
    fun `both transport is deliberately not injected for now`() {
        // 会话走哪条通道由手机协商，未验证前不放开（零风险原则）
        assertEquals(Decision.NOT_APPLICABLE, decide(ok.copy(transport = "both")))
    }

    @Test
    fun `broken injector declines`() {
        // 自检失败（字段漂移等）：宁可回到 SDK 既有的失败路径，也不注入半套状态
        assertEquals(Decision.DECLINE, decide(ok.copy(healthy = false)))
    }

    @Test
    fun `hotspot off or unknown declines`() {
        assertEquals(Decision.DECLINE, decide(ok.copy(apState = ApState.DISABLED)))
        assertEquals(Decision.DECLINE, decide(ok.copy(apState = ApState.UNKNOWN)))
    }

    @Test
    fun `invalid ssid declines`() {
        assertEquals(Decision.DECLINE, decide(ok.copy(ssid = null)))
        // 本项目口径：UTF-8 字节数 1..32（中文每字 3 字节）。2026-12-05 起不再照抄 SDK 的
        // ≥9 字节门槛 —— 老车机常见的短热点名（iCAR03）会被自己拒掉，热点开着却不注入。
        assertEquals(Decision.DECLINE, decide(ok.copy(ssid = "")))
        assertEquals(Decision.DECLINE, decide(ok.copy(ssid = "x".repeat(33))))
        assertEquals(Decision.DECLINE, decide(ok.copy(ssid = "四个汉字四个汉字四个汉字四个")))  // 14 字 = 42 字节
    }

    @Test
    fun `short hotspot name is accepted`() {
        // 钉住 2026-12-05 的修订：短名不再被拒（回归会让 iCAR03 车主永远拿不到 AP 信息）
        assertEquals(Decision.REUSE, decide(ok.copy(ssid = "iCAR03")))
        assertEquals(Decision.REUSE, decide(ok.copy(ssid = "short")))
    }

    @Test
    fun `invalid passphrase declines`() {
        assertEquals(Decision.DECLINE, decide(ok.copy(password = null)))
        assertEquals(Decision.DECLINE, decide(ok.copy(password = "1234567")))   // 7 位
        assertEquals(Decision.DECLINE, decide(ok.copy(password = "x".repeat(64)))) // 64 位
    }

    // ---- 有效性辅助函数本身 ----

    @Test
    fun `ssid validity is utf8 length 1 to 32`() {
        assertTrue(ApReusePolicy.isValidSsid("DIRECT-ICCOA-A1"))          // 16 字节
        assertTrue(ApReusePolicy.isValidSsid("一二三四五六七八九"))          // 9 字 × 3 = 27 字节
        assertTrue(ApReusePolicy.isValidSsid("iCAR03"))                    // 6 字节，短名放行
        assertTrue(ApReusePolicy.isValidSsid("一二"))                      // 6 字节，短名放行
        assertTrue(ApReusePolicy.isValidSsid("x"))                         // 1 字节，下界
        assertFalse(ApReusePolicy.isValidSsid(null))
        assertFalse(ApReusePolicy.isValidSsid(""))                         // 0 字节 < 1
        assertFalse(ApReusePolicy.isValidSsid("一二三四五六七八九十一个"))   // 11 × 3 = 33 字节 > 32
    }

    @Test
    fun `passphrase validity is wpa2 range`() {
        assertTrue(ApReusePolicy.isValidPassphrase("12345678"))
        assertTrue(ApReusePolicy.isValidPassphrase("x".repeat(63)))
        assertFalse(ApReusePolicy.isValidPassphrase("x".repeat(64)))
        assertFalse(ApReusePolicy.isValidPassphrase(""))
    }
}
