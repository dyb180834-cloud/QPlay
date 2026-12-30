package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 离线二维码精简报告（[CompactReport]）的固定格式钉死：
 * 1. 只保留有效字段，教程类文案（bleHint / wifiHint / hint / next / logDir / note）全部丢掉；
 * 2. 崩溃只留异常行 + 最多 3 帧；CarLink 全进程连接日志按「同一句」去重标 xN，只留最近 5 条；
 *    按协议分区的「最近日志」只去重、最多留 40 条（分区本身已隔离，不再裁到 5 条）；
 * 3. 真实规模报告精简后压成 <= 2 张二维码，且编解码往返一致；
 * 4. 未知文本原样返回，不把内容压没。
 */
class CompactReportTest {

    private val sample = """
QPlay device info [CarLink]  |  generated 2026-12-27 19:28:52
================================================
QUICK           : 0.9.9-debug (148) | Android 17 API 37 | 64-bit | abi=arm64-v8a | libs=OK
sdkInitResult   : not started (SDK 未初始化)
advertiseArmed  : false
sdkAdvertise    : no record yet
hotspotGateNow  : pass
transport       : WLAN 直连 (P2P)
next            : 详情看下方 BLE / Compatibility / USB 各区块；或「复制全部」发群

[App]
version         : 0.9.9-debug (148)
package         : com.qplay.app.debug
buildType       : debug
profile         : 自动检测（当前通用）
adbPort         : 5555

[System]
android         : 17 (API 37)
buildDisplay    : CP2A.260605.016 release-keys

[Hardware]
model           : Redmi K20 Pro
product         : raphael

[CPU / ABI]
process64       : true
nativeLibs      : libovmsink.so(ELF64) libqatfork.so(ELF64) libusb1.0.so(ELF64) libusbio.so(ELF64)
bitnessMatch    : OK

[Bluetooth / BLE]
btEnabled       : true
multipleAdv     : true
leAdvertiser    : available
offloadedFilter : true
extendedAdv     : true
fallbackAdv     : no record yet
fallbackRunning : false
hotspotGateLastTry: pass
bleSelfTest     : -
bleHint         : 发现靠 BLE 广播(0xFCFB)，与 WiFi 无关；leAdvertiser=NULL 或错误码 5 = 芯片硬件限制

[Wi-Fi / P2P]
wifi            : ON (wifiState=3)
p2pFeature      : supported
p2pGroup        : 未采样
hotspot         : on
apCred          : missing
wifiHint        : P2P 要求 Wi-Fi 已开 + 车机热点关闭 + 不同时连别的 Wi-Fi；开启对应车型 profile 后无线失败会自动清残留组

[Compatibility verdict]
sdkInit         : ALLOWED (API>=23)
base64Shim      : not needed (API>=26)
p2p5g           : allowed (64-bit process)
nativeLibs      : OK
hint            : SDK init needs API 23+ (API<23 via atfork shim); API<26 uses Base64 shim; 32-bit forces 2.4G.

[USB]
usbLinkPref     : true
usbIgnore       : none
usbHostFeature  : true
usbioLoad       : OK
plugMonitor     : NOT registered (AapService 未运行)
sdkAoa          : receiver=null poller=false  ← CarLink 有线认线就看这两个
clAoaReceiver   : false
clAoaPoller     : false
deviceCount     : 0
note            : 插着线仍为 0 → 车机系统没枚举到手机；不是 QPlay 过滤问题，查口/线/手机 USB 模式

[Last crash]
crashReports    : 4
newest          : crash-20261216-234954.txt

QPlay crash report
time      : 2026-12-16 23:49:54.089
device    : Xiaomi Redmi K20 Pro
android   : 17 (API 37)
abi       : arm64-v8a,armeabi-v7a,armeabi
process64 : true
thread    : main
app       : com.qplay.app
version   : 0.7.18-debug (110)

--- stack trace ---
java.lang.RuntimeException: Unable to create service com.andrerinas.openheadunit.aap.AapService
	at android.app.ActivityThread.handleCreateService(ActivityThread.java:5657)
	at android.app.ActivityThread.${'$'}${'$'}Nest${'$'}mhandleCreateService(ActivityThread.java:0)
	at android.app.ActivityThread${'$'}H.handleMessage(ActivityThread.java:2806)
	at android.os.Handler.dispatchMessageImpl(Handler.java:142)
	at android.os.Handler.dispatchMessage(Handler.java:125)
	at android.os.Looper.loopOnce(Looper.java:296)
... (21 more lines)

[Last connection session]
logDir          : /storage/emulated/0/Android/data/com.qplay.app.debug/files
logFile         : HUR_Log_20261227_192850_621.txt (48 KB)
source          : journal current.log
12-22 00:49:04 [I] [2] IcocaBridge.onLog | ICCOA: ✓ 已启用 USB 有线通道（enableUsbDeviceDetection(true)）：插上数据线即可尝试连接
12-22 00:49:11 [I] [2] BtLinkMonitor.logDevice | BT 链路：ACL_DISCONNECTED ← ★ 蓝牙 ACL 断开（会带崩 ICCOA 控制通道）
12-27 19:25:53 [I] [74] IcocaBridge.onLog | ICCOA: ! AOA poller 未存活（第 1/3 次补调）→ 线程启动即退，间隔 800ms 重试
12-27 19:25:54 [I] [74] IcocaBridge.onLog | ICCOA: ! AOA poller 未存活（第 2/3 次补调）→ 线程启动即退，间隔 800ms 重试
12-27 19:25:55 [I] [74] IcocaBridge.onLog | ICCOA: ! AOA poller 未存活（第 3/3 次补调）→ 线程启动即退，间隔 800ms 重试
12-27 19:26:01 [I] [74] IcocaBridge.onLog | ICCOA: === 停机：通道切换 → USB 有线 → 停止广播，不再自动重连 ===
12-27 19:26:02 [I] [74] IcocaBridge.onLog | ICCOA: === 通道切换 → 无线（关 USB 检测，恢复广播） ===
12-27 19:26:03 [I] [74] IcocaBridge.onLog | ICCOA: === 通道切换 → USB 有线（停广播，只开 USB 检测） ===
12-27 19:26:10 [I] [58] SdkLogCapture.runCapture | SDK 日志采集：已启动（第 1 次；按 UCar_/easylog_/UCarProtocol 认领）
12-27 19:26:11 [I] [59] SdkLogCapture.runCapture | SDK 日志采集：已启动（第 1 次；按 UCar_/easylog_/UCarProtocol 认领）
12-27 19:26:12 [I] [58] SdkLogCapture.runCapture | SDK 日志采集：已启动（第 1 次；按 UCar_/easylog_/UCarProtocol 认领）
... (28 more matched lines)

[SDK journal lines (init 现场)]
12-27 19:25:52 [I] [58] SdkLogCapture.runCapture | UCar_Init: start
12-27 19:25:52 [I] [58] SdkLogCapture.runCapture | UCar_Init: start
12-27 19:25:53 [I] [58] SdkLogCapture.runCapture | easylog_ config loaded
12-27 19:25:53 [I] [58] SdkLogCapture.runCapture | UCar_Init: done

--- end of device info ---
[结论速记] sdkInitResult=not started | advertiseArmed=false | transport=P2P
""".trimIndent() + "\n"

    @Test
    fun compact_keeps_only_useful_fields_in_fixed_format() {
        val out = CompactReport.compact(sample)
        val lines = out.lines()
        assertEquals("QPlay 0.9.9-debug (148) [CarLink] 2026-12-27 19:28:52", lines[0])
        assertTrue(out.contains("state: init=not started | adv=false | sdkAdv=no record yet | gate=pass | tr=P2P"))
        assertTrue(out.contains("app: pkg=com.qplay.app.debug | build=debug | profile=自动检测（当前通用） | adb=5555"))
        assertTrue(out.contains("abi: proc64=true | match=OK | libs=libovmsink:64 libqatfork:64 libusb1.0:64 libusbio:64"))
        assertTrue(out.contains("ble: on=true | multi=true | leAdv=available | offload=true | ext=true"))
        assertTrue(out.contains("wifi: ON (wifiState=3) | p2p=supported | group=未采样 | hotspot=on | cred=missing"))
        assertTrue(out.contains("compat: sdkInit=ALLOWED | base64=not needed | p2p5g=allowed | libs=OK"))
        assertTrue(out.contains("usb: linkPref=true | ignore=none | host=true | usbio=OK | plug=NOT registered"))
        assertTrue(out.contains("aoa=receiver=null poller=false | clRx=false | clPoll=false | dev=0"))

        // 教程 / 解释性噪音全部丢弃
        for (noise in listOf("bleHint", "wifiHint", "hint", "next", "logDir", "结论速记", "插着线仍为 0", "crash report", "QPlay crash report")) {
            assertFalse("noise leaked: $noise", out.contains(noise))
        }
        // 崩溃：只留异常行 + 最多 3 帧，并标省略数
        val frames = lines.count { it.startsWith("  at ") }
        assertEquals(3, frames)
        assertTrue(out.contains("  java.lang.RuntimeException: Unable to create service"))
        assertTrue(out.contains("... +3 more"))
        // 日志去重：同一句只留一次并标 xN；最多 5 条
        assertTrue(out.contains("SDK 日志采集：已启动") && out.contains("x3"))
        val logStart = lines.indexOfFirst { it.startsWith("log: ") }
        assertTrue(logStart > 0)
        val logLines = lines.drop(logStart + 1).takeWhile { it.startsWith("  ") }
        assertEquals(5, logLines.size)
        assertTrue(out.contains("log: HUR_Log_20261227_192850_621.txt (48 KB) | src=journal current.log"))
        // SDK init 日志段：去重后保留
        assertTrue(out.contains("sdk:"))
        assertTrue(out.contains("UCar_Init: start x2"))
    }

    @Test
    fun compact_report_fits_two_codes_and_roundtrips() {
        val out = CompactReport.compact(sample)
        assertTrue("compact should be much smaller than full report", out.length * 2 < sample.length)
        val codes = QrLogCodec.encode(out)
        assertTrue("expected 1..2 codes, got ${codes.size}", codes.size in 1..2)
        for (c in codes) assertTrue("url too long: ${c.length}", c.length <= 1056)
        assertEquals(out, QrLogCodec.decode(codes))
    }

    @Test
    fun other_pages_degrade_to_session_and_log_lines() {
        val carplay = """
QPlay device info [CarPlay]  |  generated 2026-12-27 20:01:02
================================================
QUICK           : 0.9.9-debug (148) | Android 17 API 37 | 64-bit | abi=arm64-v8a
System          : 17 (API 37) | CP2A.260605.016 release-keys
Hardware        : Redmi K20 Pro / raphael
next            : 整机画像 / BLE / Wi-Fi / USB 全量数据在 CarLink 页

[CarPlay 会话]
running         : true
connected       : false
failed          : false
status          : 等待手机接入
hotspot         : -

[CarPlay 最近日志]
20:00:01 [I] CarPlayRuntime: session start
20:00:02 [I] CarPlayRuntime: session start
20:00:03 [W] CarPlayAudio: underrun 3
source          : logcat(本进程) + 进程内日志环
logDir          : /storage/emulated/0/Android/data/com.qplay.app.debug/files
hint            : 完整日志（含后台线程栈）看 logcat 标签 CarPlayRuntime / CarPlay*

--- end of device info ---
""".trimIndent() + "\n"
        val out = CompactReport.compact(carplay)
        assertTrue(out.startsWith("QPlay 0.9.9-debug (148) [CarPlay] 2026-12-27 20:01:02\n"))
        assertTrue(out.contains("session: running=true | connected=false | failed=false | status=等待手机接入 | hotspot=-"))
        assertTrue(out.contains("log: src=logcat(本进程) + 进程内日志环"))
        assertTrue(out.contains("CarPlayRuntime: session start x2"))
        assertTrue(out.contains("CarPlayAudio: underrun 3"))
        assertFalse(out.contains("logDir"))
        assertFalse(out.contains("hint"))
    }

    @Test
    fun protocol_partition_keeps_full_recent_logs_not_five_lines() {
        val sb = StringBuilder("""
QPlay device info [HiCar]  |  generated 2026-12-29 19:42:00
================================================
QUICK           : 0.9.14 (153) | Android 7.1.2 API 25 | 64-bit | libs=OK
System          : 7.1.2 (API 25) | 2.0.0-rfp-rc6 release-keys
Hardware        : SABRESD-MX6DQ / tamago_3T_uart

[HiCar 会话]
phase           : REPLUG_REQUIRED
notice          : Ended(cause=Session(投屏结束（PEER_TEARDOWN）))

[HiCar 最近日志]
""".trimIndent() + "\n")
        repeat(20) { i -> sb.append("19:41:%02d [I] OpenHC-Session: step %d\n".format(i, i)) }
        sb.append("source          : logcat(本进程) + 进程内日志环\n")
        sb.append("\n--- end of device info ---\n")

        val out = CompactReport.compact(sb.toString())
        val logStart = out.lines().indexOfFirst { it.startsWith("log: src=") }
        assertTrue(logStart > 0)
        val logLines = out.lines().drop(logStart + 1).takeWhile { it.startsWith("  ") }
        assertEquals("分区日志不应再被裁到 5 行", 20, logLines.size)
        assertTrue(out.contains("step 0"))
        assertTrue(out.contains("step 19"))
        assertTrue(out.contains("PEER_TEARDOWN"))
    }

    @Test
    fun no_file_capture_and_no_current_crash_are_not_misleading() {
        val report = """
QPlay device info [CarLink]  |  generated 2026-12-27 20:37:33
================================================
QUICK           : 0.9.10-debug (149) | Android 17 API 37 | 64-bit | abi=arm64-v8a | libs=OK

[Last crash]
crashReports    : 0
newest          : none (当前版本无崩溃)
oldCrashFiles   : 4 份历史版本崩溃，最新 crash-20261216-234954.txt (0.7.18-debug (110))，非当前版本

[Last connection session]
logFile         : none (未开启日志文件捕获)
source          : journal (无条件记录)
12-27 20:36:19 [I] [58] SdkLogCapture.runCapture | SDK 日志采集：已启动（第 1 次）
""".trimIndent() + "\n"
        val out = CompactReport.compact(report)
        assertTrue(out.contains("crash: 0 | none"))
        assertFalse(out.contains("oldCrashFiles"))
        assertTrue("log header should not say none while lines follow", out.contains("log: journal (无条件记录) | src=journal (无条件记录)"))
    }

    @Test
    fun unknown_text_is_returned_unchanged() {
        val raw = "hello\nnot a device report\n"
        assertEquals(raw, CompactReport.compact(raw))
    }

    @Test
    fun profile_mismatch_warning_is_kept_only_when_present() {
        assertFalse(CompactReport.compact(sample).contains("warn:"))
        val mismatch = sample.replace(
            "transport       : WLAN 直连 (P2P)\n",
            "transport       : WLAN 直连 (P2P)\nprofileWarning  : 当前系统 Android 12 (API 29) 不是 4.x Dalvik\n"
        )
        val out = CompactReport.compact(mismatch)
        assertTrue(out.contains("warn: 当前系统 Android 12 (API 29) 不是 4.x Dalvik\n"))
        assertFalse(out.contains("profileWarning"))
    }

    @Test
    fun legacy44_mismatch_warning_only_on_api20_plus() {
        assertEquals(null, DeviceProfiles.legacy44MismatchWarning(19, "4.4.4"))
        val warn = DeviceProfiles.legacy44MismatchWarning(29, "12")
        assertTrue(warn!!.contains("API 29"))
        assertTrue(warn.contains("自动检测"))
    }
}
