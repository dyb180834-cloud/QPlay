package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BLE 广播状态快照的行为矩阵（0.6.8，issue #2）。
 * 单例对象跨用例共享：只断言「写入后的迁移」，不断言初始 null。
 * 真实广播回调路径靠 K20 Pro 装机验证。
 */
class BleAdvertiseStatusTest {

    @Test
    fun `sdk records result and timestamp`() {
        BleAdvertiseStatus.sdk(true)
        assertEquals("startAdvertise() = true", BleAdvertiseStatus.sdkResult)
        assertTrue(BleAdvertiseStatus.sdkResultAt > 0)
        BleAdvertiseStatus.sdk(false)
        assertEquals("startAdvertise() = false", BleAdvertiseStatus.sdkResult)
    }

    @Test
    fun `fallback records result running and timestamp`() {
        BleAdvertiseStatus.fallback("✓ 已启动（传统广播）serial=7", true)
        assertEquals("✓ 已启动（传统广播）serial=7", BleAdvertiseStatus.fallbackResult)
        assertTrue(BleAdvertiseStatus.fallbackRunning)
        assertTrue(BleAdvertiseStatus.fallbackResultAt > 0)

        BleAdvertiseStatus.fallback("✗ 错误码 5（芯片不支持 FEATURE_UNSUPPORTED —— 该车机蓝牙不支持 BLE 广播）", false)
        assertFalse(BleAdvertiseStatus.fallbackRunning)
        assertTrue(BleAdvertiseStatus.fallbackResult!!.startsWith("✗ 错误码 5"))
    }

    @Test
    fun `fallbackStopped clears running but keeps result text`() {
        BleAdvertiseStatus.fallback("✓ 已启动", true)
        BleAdvertiseStatus.fallbackStopped()
        assertFalse(BleAdvertiseStatus.fallbackRunning)
        assertEquals("✓ 已启动", BleAdvertiseStatus.fallbackResult)
    }

    @Test
    fun `gate sets and clears note`() {
        BleAdvertiseStatus.gate("车机热点未开启")
        assertEquals("车机热点未开启", BleAdvertiseStatus.gateNote)
        BleAdvertiseStatus.gate(null)
        assertNull(BleAdvertiseStatus.gateNote)
    }

    @Test
    fun `selfTest note is last write wins`() {
        BleAdvertiseStatus.selfTest("自检广播已提交")
        assertEquals("自检广播已提交", BleAdvertiseStatus.selfTestNote)
        BleAdvertiseStatus.selfTest("自检已结束")
        assertEquals("自检已结束", BleAdvertiseStatus.selfTestNote)
    }
}