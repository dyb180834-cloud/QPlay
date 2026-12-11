package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AOA 启动守护的 JVM 行为矩阵（issue #1）。
 * 真实 bind/反射路径靠 K20 Pro 装机验证；这里用 FakeShareLinkStub + 字段级仿真类钉住：
 * 补调语义、每条失败路径都返回 false 且不崩、探测失败优雅降级。
 */
class AoaStartupGuardTest {

    private class FakeBackend(private val binder: Any?) : ApServiceBackend {
        override fun acquireBinder(): Any? = binder
    }

    /** 仿真外层 ShareLinkService：私有 startAOAConnectManager 记录被调次数。 */
    private class FakeShareLinkService {
        var aoaStartCount = 0
        private fun startAOAConnectManager() {
            aoaStartCount++
        }
    }

    private class ThrowingShareLinkService {
        private fun startAOAConnectManager() {
            throw IllegalStateException("boom")
        }
    }

    private fun guard(binder: Any?, logs: MutableList<String> = mutableListOf()): AoaStartupGuard =
        AoaStartupGuard(LogSink { logs += it }, AoaStartupGuard.BackendFactory { FakeBackend(binder) })

    // ---- 补调语义 ----

    @Test
    fun `restore invokes private startAOAConnectManager via this$0`() {
        val service = FakeShareLinkService()
        assertTrue(guard(FakeShareLinkStub(service)).restoreAoa())
        assertEquals(1, service.aoaStartCount)
    }

    @Test
    fun `restore is repeatable for re-init scenarios`() {
        // SDK 重 init 后服务实例换新，守护要能再补调一次（init 幂等由 SDK 的 mContext 判空保证，
        // listener 重注册恰恰是重 init 需要的）。
        val service = FakeShareLinkService()
        val g = guard(FakeShareLinkStub(service))
        assertTrue(g.restoreAoa())
        assertTrue(g.restoreAoa())
        assertEquals(2, service.aoaStartCount)
    }

    @Test
    fun `backend factory receives sharelink class name`() {
        var requested: String? = null
        val g = AoaStartupGuard(LogSink {}, AoaStartupGuard.BackendFactory { cls ->
            requested = cls; FakeBackend(null)
        })
        g.restoreAoa()
        assertEquals(ApReuseRefs.SHARELINK_CLASS, requested)
    }

    // ---- 失败路径：一律 false + 落日志，绝不抛 ----

    @Test
    fun `null binder returns false`() {
        val logs = mutableListOf<String>()
        assertFalse(guard(null, logs).restoreAoa())
        assertTrue(logs.any { it.contains("binder") })
    }

    @Test
    fun `detached stub returns false`() {
        val logs = mutableListOf<String>()
        assertFalse(guard(DetachedStub(), logs).restoreAoa())
        assertTrue(logs.any { it.contains("外层") })
    }

    @Test
    fun `missing method returns false without crash`() {
        val logs = mutableListOf<String>()
        assertFalse(guard(FakeShareLinkStub(Object()), logs).restoreAoa())
        assertTrue(logs.any { it.contains("失败") })
    }

    @Test
    fun `throwing method is caught as Throwable`() {
        val logs = mutableListOf<String>()
        assertFalse(guard(FakeShareLinkStub(ThrowingShareLinkService()), logs).restoreAoa())
        assertTrue(logs.any { it.contains("失败") })
    }

    // ---- 探测：JVM 上没有 libusbio，恰好钉住失败降级路径 ----

    @Test
    fun `probe returns false when library unavailable`() {
        val logs = mutableListOf<String>()
        val g = AoaStartupGuard(LogSink { logs += it }, AoaStartupGuard.BackendFactory { FakeBackend(null) })
        assertFalse(g.probeUsbio())
        assertTrue(logs.any { it.contains("libusbio") })
    }
}