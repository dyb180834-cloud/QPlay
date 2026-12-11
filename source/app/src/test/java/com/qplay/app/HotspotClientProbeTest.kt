package com.qplay.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HotspotClientProbe]：ARP 解析口径 + 存量客户端判定（接入看门狗补偿 T2）。
 */
class HotspotClientProbeTest {

    private val arpSample = """
        IP address       HW type     Flags       HW address            Mask     Device
        192.168.103.161  0x1         0x2         aa:bb:cc:dd:ee:ff     *        wlan1
        192.168.103.99   0x1         0x0         00:00:00:00:00:00     *        wlan1
        192.168.123.50   0x1         0x2         11:22:33:44:55:66     *        wlan0
        192.168.103.70   0x1         0X2         77:88:99:aa:bb:cc     *        ap0
        incomplete-line-no-device
    """.trimIndent()

    // ---- parseArp ----

    @Test
    fun `parse skips header and incomplete entries`() {
        val entries = HotspotClientProbe.parseArp(arpSample)
        // 表头 + 残行被过滤；incomplete(0x0) 保留但 complete=false（过滤发生在 hasLiveClient）
        assertTrue(entries.size == 4)
        assertTrue(entries.any { it.ip == "192.168.103.161" && it.device == "wlan1" && it.complete })
        assertTrue(entries.any { it.ip == "192.168.123.50" && it.device == "wlan0" && it.complete })
        assertTrue(entries.any { it.ip == "192.168.103.70" && it.device == "ap0" && it.complete })
        assertTrue(entries.any { it.ip == "192.168.103.99" && it.device == "wlan1" && !it.complete })
    }

    @Test
    fun `flags comparison is case insensitive`() {
        val entries = HotspotClientProbe.parseArp(arpSample)
        // 0X2（大写 X）也算完整表项
        assertTrue(entries.first { it.ip == "192.168.103.70" }.complete)
    }

    @Test
    fun `empty text yields nothing`() {
        assertTrue(HotspotClientProbe.parseArp("").isEmpty())
        assertTrue(HotspotClientProbe.parseArp("IP address HW type Flags HW address Mask Device").isEmpty())
    }

    // ---- hasLiveClient ----

    @Test
    fun `live client requires complete entry on tether iface and reachable`() {
        val probe = HotspotClientProbe(
            arpReader = { arpSample },
            pinger = { ip -> ip == "192.168.103.161" },   // 只有 wlan1 上那台 ping 得通
        )
        val tether = setOf("ap0", "wlan1")
        // STA 口 wlan0 上的条目不算（不在 tether 名单）
        assertTrue(probe.hasLiveClient(excludeIp = "192.168.103.39", isTetherIf = { it in tether }))
        // 排除掉唯一可达的 IP → false
        assertFalse(probe.hasLiveClient(excludeIp = "192.168.103.161", isTetherIf = { it in tether }))
    }

    @Test
    fun `unreachable entry is not a client - arp residue filtered`() {
        val probe = HotspotClientProbe(
            arpReader = { arpSample },
            pinger = { false },   // 全部 ping 不通（ARP 残留场景）
        )
        assertFalse(probe.hasLiveClient(excludeIp = null, isTetherIf = { it == "ap0" || it == "wlan1" }))
    }

    @Test
    fun `missing proc file yields no client`() {
        val probe = HotspotClientProbe(arpReader = { null }, pinger = { true })
        assertFalse(probe.hasLiveClient(excludeIp = null, isTetherIf = { it == "ap0" }))
    }

    // ---- parseNeigh（`ip neigh` 通道，Android 10+ procfs 被屏蔽时的主通道） ----

    private val neighSample = """
        192.168.103.30 dev wlan1 lladdr 7a:0b:99:2f:c9:08 used 0/0/0 probes 1 REACHABLE
        192.168.103.99 dev wlan1  FAILED
        192.168.103.77 dev wlan1 lladdr aa:bb:cc STALE
        192.168.123.50 dev wlan0 lladdr 11:22:33:44:55:66 REACHABLE
        garbage line without dev
    """.trimIndent()

    @Test
    fun `parse neigh skips failed and foreign iface`() {
        val entries = HotspotClientProbe.parseNeigh(neighSample)
        assertTrue(entries.size == 4)
        assertTrue(entries.any { it.ip == "192.168.103.30" && it.device == "wlan1" && it.complete })
        assertTrue(entries.any { it.ip == "192.168.103.77" && it.complete })   // STALE 也值得 ping
        assertTrue(entries.any { !it.complete && it.ip == "192.168.103.99" })  // FAILED 过滤在 hasLiveClient
        assertTrue(entries.any { it.ip == "192.168.123.50" && it.device == "wlan0" })  // wlan0 条目保留，靠 iface 过滤
    }

    @Test
    fun `neigh reader path finds live client`() {
        val probe = HotspotClientProbe(
            arpReader = { null },                                    // procfs 被屏蔽
            neighReader = { neighSample },
            pinger = { ip -> ip == "192.168.103.30" },
        )
        assertTrue(probe.hasLiveClient(excludeIp = "192.168.103.39", isTetherIf = { it == "ap0" || it == "wlan1" }))
        // 唯一可达项被排除 / ping 不通 → false
        assertFalse(probe.hasLiveClient(excludeIp = "192.168.103.30", isTetherIf = { it == "ap0" || it == "wlan1" }))
    }

    // ---- 策略 3：邻居表全空 → /24 ICMP 全段扫描 ----

    @Test
    fun `sweep finds client when neighbors unreadable`() {
        val probed = mutableListOf<String>()
        val probe = HotspotClientProbe(
            arpReader = { null }, neighReader = { null },
            pinger = { ip -> probed.add(ip); ip == "192.168.103.161" },
            sweepParallelism = 16,
        )
        assertTrue(probe.hasLiveClient(
            excludeIp = "192.168.103.39", isTetherIf = { it == "ap0" || it == "wlan1" }, subnetBase = "192.168.103",
        ))
        assertTrue("192.168.103.161" in probed)
        // 本机地址不扫
        assertFalse("192.168.103.39" in probed)
    }

    @Test
    fun `sweep skipped when neighbors present or subnet unknown`() {
        // 邻居表有内容但全 ping 不通 + 无网段 → 不扫，false
        val probe1 = HotspotClientProbe(
            arpReader = { arpSample }, neighReader = { null }, pinger = { false },
        )
        assertFalse(probe1.hasLiveClient(
            excludeIp = null, isTetherIf = { it == "ap0" || it == "wlan1" }, subnetBase = null,
        ))
        // 邻居表全空 + 无网段 → 不扫，false
        val probe2 = HotspotClientProbe(
            arpReader = { null }, neighReader = { null }, pinger = { true },
        )
        assertFalse(probe2.hasLiveClient(
            excludeIp = null, isTetherIf = { it == "ap0" }, subnetBase = null,
        ))
    }

    @Test
    fun `tether iface predicate shared with injector`() {
        // 接入看门狗补偿与注入器必须用同一份网口判定（含 wlan0：单 radio 车机 AP 复用口；
        // 2026-12-05 起改为前缀正则，覆盖 MIUI wlan2 这类编号）
        assertTrue(ApServiceInjector.looksLikeTetherIf("wlan0"))
        assertTrue(ApServiceInjector.looksLikeTetherIf("wlan2"))
        assertTrue(ApServiceInjector.looksLikeTetherIf("ap0"))
        assertFalse(ApServiceInjector.looksLikeTetherIf("eth0"))
        assertFalse(ApServiceInjector.looksLikeTetherIf("p2p-wlan0-0"))
    }
}
