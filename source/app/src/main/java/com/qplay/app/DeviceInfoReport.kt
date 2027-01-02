package com.qplay.app

import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import com.andrerinas.openheadunit.carlife.CarLifeBtPresence
import com.andrerinas.openheadunit.carlife.CarLifeManager
import com.andrerinas.openheadunit.utils.DiagnosticJournal
import com.andrerinas.openheadunit.utils.LogFilesHelper
import com.andrerinas.openheadunit.utils.Settings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 「设备信息和日志」页的数据源。
 *
 * <p>0.3.10：用户反馈车机「装得上但打开就崩溃」时，开发者需要一份能一眼看清兼容性的
 * 快照。这份报表刻意做成**纯文本、可复制、可分享、可截图**，不落盘、不含任何凭据
 * （热点名/密码、MAC、IP、协议内容一律不采集），车机用户直接截图或点「复制」发给开发者。
 *
 * <p>与 {@link DiagnosticReport} 的区别：那个导出的是**运行日志**（上万行），
 * 这个只给**设备画像 + 兼容性结论 + 最近一次崩溃堆栈**（约 50 行），用于第一轮分诊。
 */
object DeviceInfoReport {

    /**
     * 报表分页：一条互联协议一页（2026-12-24 用户要求）。
     *
     * <p>CarLink 页是原来的全量报告（整机画像 + ICCOA 日志）；CarPlay / HiCar 页各自
     * 只放该协议的实时状态摘要 —— 报障时先切到对应页，截图一张就够。
     */
    /** 页签顺序与首页模式卡一致：CarLife / CarLink / CarPlay / HiCar。 */
    enum class Page(val label: String) {
        CARLIFE("CarLife"),
        CARLINK("CarLink"),
        CARPLAY("CarPlay"),
        HICAR("HiCar"),
    }

    private const val CRASH_PREVIEW_LINES = 18

    /** CarPlay / HiCar 页尾部带多少行最近日志。 */
    private const val LOG_TAIL_LINES = 40
    private const val HICAR_LOG_TAIL_LINES = 120

    /** 「最近连接会话」段落只读日志文件尾部多少字节。 */
    private const val TAIL_BYTES = 256 * 1024

    /** 连接诊断最多带多少行（设备信息整体保持可截图/可复制）。 */
    private const val CONNECTION_PREVIEW_LINES = 30

    fun build(context: Context, page: Page = Page.CARLIFE): String = when (page) {
        Page.CARLINK -> buildCarLink(context)
        Page.CARLIFE -> buildCarLife(context)
        Page.CARPLAY -> buildCarPlay(context)
        Page.HICAR -> buildHiCar(context)
    }

    private fun buildCarLink(context: Context): String {
        val app = context.applicationContext
        val sb = StringBuilder()
        fun line(key: String, value: Any?) {
            sb.append(key.padEnd(16)).append(": ").append(value?.toString() ?: "-").append('\n')
        }
        fun section(title: String) {
            sb.append('\n').append("[").append(title).append("]\n")
        }

        // 原生库实况：直接读 nativeLibraryDir 里每个 .so 的 ELF 头，判定实际装载的是
        // 32 位还是 64 位库 —— 这比 Build.SUPPORTED_ABIS 更能反映「这台车到底跑哪套」。
        val nativeDir = try { app.applicationInfo.nativeLibraryDir } catch (t: Throwable) { null }
        val process64 = ProcessBitness.is64Bit(nativeDir)
        val abis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Build.SUPPORTED_ABIS.joinToString(",")
        } else {
            @Suppress("DEPRECATION")
            "${Build.CPU_ABI},${Build.CPU_ABI2}"
        }

        val nativeLibs = try {
            nativeDir?.let { File(it).listFiles { f -> f.name.endsWith(".so") }?.toList() }
                ?.sortedBy { it.name } ?: emptyList()
        } catch (t: Throwable) {
            emptyList()
        }
        val libSummary = nativeLibs.joinToString(" ") { "${it.name}(${elfClass(it)})" }.ifEmpty { "none" }
        val sink = nativeLibs.firstOrNull { it.name == "libovmsink.so" }
        val usbio = nativeLibs.firstOrNull { it.name == "libusbio.so" }
        val libsOk = sink != null && usbio != null
        val bitnessMatch = when {
            sink == null -> "unknown"
            process64 == (elfClass(sink) == "ELF64") -> "OK"
            else -> "MISMATCH (进程位数与 so 位数不一致)"
        }

        val pkg = try { app.packageManager.getPackageInfo(app.packageName, 0) } catch (t: Throwable) { null }
        val versionName = pkg?.versionName ?: "?"
        val versionCode = if (pkg != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkg.longVersionCode else @Suppress("DEPRECATION") pkg.versionCode.toLong()
        } else -1L

        sb.append("QPlay device info [CarLink]  |  generated ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        sb.append("================================================\n")
        // 首屏一行速览：截图时哪怕只截到顶部也够用。
        line("QUICK", "$versionName ($versionCode) | Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT} | "
                + (if (process64) "64-bit" else "32-bit") + " | abi=$abis | libs=" + (if (libsOk) "OK" else "MISSING"))

        // —— 顶部速览（0.8.15）：小屏车机翻页费劲、群友只能拍照 —— 关键结论集中在前几行，
        // 一张截图拍完即可分诊；详细数据仍在下方各区块。
        val bridge = try {
            com.andrerinas.openheadunit.App.provide(app).icocaBridge
        } catch (t: Throwable) { null }
        val initResult = try { bridge?.manager?.sdkInitResult } catch (_: Throwable) { null }
        val initError = try { bridge?.manager?.sdkInitError } catch (_: Throwable) { null }
        line("sdkInitResult", when (initResult) {
            null, -100 -> "not started (SDK 未初始化)"
            1 -> "SUCCESS ★"
            -1 -> "init threw (UnsatisfiedLinkError / SecurityException?)"
            -2 -> "init() returned false"
            -3 -> "shim load failed: ${initError ?: "?"}"
            else -> "FAILED errCode=$initResult"
        })
        line("advertiseArmed", bridge?.isAdvertiseArmed() ?: false)
        line("sdkAdvertise", statusLine(BleAdvertiseStatus.sdkResult, BleAdvertiseStatus.sdkResultAt))
        line("hotspotGateNow", bridge?.hotspotGateNoteNow() ?: "pass")
        line("transport", if (ApReusePrefs.transport(app) == "ap") "车载热点 (AP)" else "WLAN 直连 (P2P)")
        DeviceProfiles.mismatchWarning(app)?.let { line("profileWarning", it) }
        line("next", "详情看下方 BLE / Compatibility / USB 各区块；或「复制全部」发群")
        line("feedback", "QQ 群 1135896563 · 只接受日志（复制 / 分享 / 扫码），不接受截图")
        line("carLinkFeedback", "无线 CarLink 已验证正常，不再接收 CarLink 报障；无法使用请升级车机或更换手机；目前只接收 CarLife / CarPlay / HiCar 日志")

        section("App")
        line("version", "$versionName ($versionCode)")
        line("package", app.packageName)
        line("buildType", if (com.andrerinas.openheadunit.BuildConfig.DEBUG) "debug" else "release")
        line("profile", DeviceProfiles.currentLabel(app))
        // 投屏画布档（只影响报给 SDK 的协商画布，不影响应用界面）：分诊「画面被拉伸」先看这行。
        line("castRes", try {
            val s = Settings(app)
            when (s.castResolution) {
                1 -> "1080p（长边 1920）"
                2 -> "720p（长边 1280）"
                3 -> "自定义 ${s.castCustomWidth}x${s.castCustomHeight}（仅投屏画布）"
                else -> "2K（长边 2560）"
            }
        } catch (t: Throwable) { "? ($t)" })
        line(
            "adbPort",
            AdbPort.resolveOrNull()?.toString()
                ?: "unavailable（无线调试动态端口普通应用读不到，请到开发者选项→无线调试查看）"
        )

        section("System")
        line("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        line("buildDisplay", Build.DISPLAY)

        section("Hardware")
        line("model", Build.MODEL)
        line("product", Build.PRODUCT)

        section("CPU / ABI")
        line("process64", process64)
        line("nativeLibs", libSummary)
        line("bitnessMatch", bitnessMatch)

        section("Bluetooth / BLE")
        // issue #2（0.6.8）：「手机搜不到车机」的分诊数据。CarLink 发现靠 BLE 广播
        // （UUID 0xFCFB），与 WiFi 无关 —— 这里把芯片能力与最近一次广播的真实结果
        // 直接摄进报告，不用再去翻上万行日志。
        val bt = try {
            (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (t: Throwable) { null }
        if (bt == null) {
            line("bluetooth", "no adapter")
        } else {
            line("btEnabled", try { bt.isEnabled } catch (t: Throwable) { "? ($t)" })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                line("multipleAdv", try { bt.isMultipleAdvertisementSupported } catch (t: Throwable) { "? ($t)" })
                line("leAdvertiser", try {
                    if (bt.bluetoothLeAdvertiser != null) "available"
                    else "NULL (芯片不支持 BLE 广播或权限缺失)"
                } catch (t: Throwable) { "? ($t)" })
                line("offloadedFilter", try { bt.isOffloadedFilteringSupported } catch (t: Throwable) { "? ($t)" })
            } else {
                line("bleApi", "n/a (API<21)")
            }
            line("extendedAdv", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try { bt.isLeExtendedAdvertisingSupported } catch (t: Throwable) { "? ($t)" }
            } else "n/a (API<26)")
        }
        line("fallbackAdv", statusLine(BleAdvertiseStatus.fallbackResult, BleAdvertiseStatus.fallbackResultAt))
        line("fallbackRunning", BleAdvertiseStatus.fallbackRunning)
        // 0.7.13（MTK 8321 报障实测教训）：旧的 hotspotGate 只读 sticky 记录（上次广播尝试时的判定），
        // 用户开热点后不刷新 —— 报告出现「界面显示已就绪 + gateNote 车机热点未开启」的自相矛盾，
        // 分诊时误导。现在三行拆开：建网方式 / 此刻实时闸判定 / 上次广播尝试时的闸判定；
        // advertiseArmed 用于区分「手机没连是因为还没人点连接」和「点了被拦」。
        line("hotspotGateLastTry", BleAdvertiseStatus.gateNote ?: "pass")
        line("bleSelfTest", BleAdvertiseStatus.selfTestNote ?: "-")
        line("bleHint", "发现靠 BLE 广播(0xFCFB)，与 WiFi 无关；leAdvertiser=NULL 或错误码 5 = 芯片硬件限制")

        // P2P 建链的物理前提（10003 无线失败只剩三种本因：射频没开 / ROM 无 Wi-Fi Direct / 残留组）。
        section("Wi-Fi / P2P")
        line("wifi", P2pSelfHeal.wifiStateText(app))
        line("p2pFeature", P2pSelfHeal.p2pFeatureText(app))
        line("p2pGroup", P2pSelfHeal.groupText())
        // 无线建链的第二个前提（AP 复用 / TS7 AP 兜底都要求热点开着且凭据已填）：
        // 实测 AP 模式报 10008 时最常见的就是 Wi-Fi/热点没开或凭据为空，报告必须一眼看到。
        line("hotspot", try {
            when (CarHotspotStatus.probe(app)) {
                HotspotState.ENABLED -> "on"
                HotspotState.DISABLED -> "off"
                HotspotState.UNKNOWN -> "unknown"
            }
        } catch (t: Throwable) {
            "unknown"
        })
        line("apCred", if (ApReusePrefs.isValidSsid(ApReusePrefs.ssid(app))
                && ApReusePrefs.isValidPassphrase(ApReusePrefs.password(app))) "ok" else "missing")
        line("wifiHint", "P2P 要求 Wi-Fi 已开 + 车机热点关闭 + 不同时连别的 Wi-Fi；开启对应车型 profile 后无线失败会自动清残留组")
        line("wirelessReq", "无线能力要求：最低系统版本大于 5.1（建议 Android 6.0+），且车机具备 WiFi 直连、蓝牙/BLE 广播；不支持请勿反馈，请改用 USB 有线")
        // 一眼结论：把「系统版本 / Wi-Fi / 蓝牙」三个硬前提合成一行，避免群里对着 10003 反复排错。
        line("wirelessVerdict", when {
            Build.VERSION.SDK_INT < 23 -> "UNSUPPORTED (API<23 低于无线最低要求 → 改用 USB 有线)"
            !wmEnabled(app) -> "BLOCKED (Wi-Fi 射频关闭 → 先开 Wi-Fi，否则 P2P 必报 10003)"
            !btEnabled(app) -> "BLOCKED (蓝牙关闭 → 先开蓝牙，否则 BLE 广播发现不到车机)"
            else -> "READY (系统/Wi-Fi/蓝牙前提齐备)"
        })

        section("Compatibility verdict")
        line("sdkInit", if (Build.VERSION.SDK_INT >= 23) "ALLOWED (API>=23)"
                else "ATTEMPTED (API<23: libqatfork.so atfork shim)")
        // init 结果已提到顶部速览（sdkInitResult），此处不再重复。
        line("base64Shim", if (Build.VERSION.SDK_INT < 26) "ACTIVE (API<26: java.util.Base64 compat)"
                else "not needed (API>=26)")
        val want5g = try { Settings(app).askFiveGhz } catch (_: Throwable) { false }
        line("p2p5g", if (want5g) "5G 白名单已放开（CarLink 频段选了 5G / 设置「请求 5 GHz」）" else "2.4G 优先（默认）")
        line("nativeLibs", when {
            !libsOk -> "MISSING -> SDK init will fail"
            bitnessMatch != "OK" -> "MISMATCH -> check installed ABI variant"
            else -> "OK"
        })
        line("hint", "SDK init needs API 23+ (API<23 via atfork shim); API<26 uses Base64 shim; 2.4G preferred by default, opt-in 5G via settings.")

        section("USB")
        // 0.7.16（QQ 群报障「OPPO 车联有线死活检测不到」，用户反证同车同口的 CarPlay 与魔改版
        // CarLink 都能用 → 物理层排除）：CarLink 有线认线靠 AOAConnectThread 每秒读
        // UsbManager.getDeviceList()，这条链路没跑起来时日志里连一行都没有，与「车机根本没枚举
        // 到手机」完全同形，两种处置截然不同。这里把此刻实况摄进报告（纯读取、不动也不申请 USB
        // 权限）：先看 deviceCount，再看三条入口各自在不在跑，最后看每台设备的 hasPermission
        // （无权限 = 系统看见了、但应用碰不到）。
        val usbManager = try {
            app.getSystemService(Context.USB_SERVICE) as? android.hardware.usb.UsbManager
        } catch (t: Throwable) {
            null
        }
        line("usbLinkPref", try {
            com.andrerinas.openheadunit.App.provide(app).settings.usbLinkPreferred
        } catch (t: Throwable) { "? ($t)" })
        line("usbIgnore", try {
            com.andrerinas.openheadunit.App.provide(app).settings.ignoredUsbDevices
        } catch (t: Throwable) { emptySet<String>() }.let { s ->
            if (s.isEmpty()) "none" else s.sorted().joinToString(",")
        })
        line("usbHostFeature", try {
            app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_USB_HOST)
        } catch (t: Throwable) { "? ($t)" })
        line("usbioLoad", try {
            System.loadLibrary("usbio")
            "OK"
        } catch (t: Throwable) {
            // 带上 dlopen 的真实原因（如 cannot locate symbol __aeabi_memcpy），
            // 否则报表只写 UnsatisfiedLinkError，无法区分老 libc 缺符号与 ELF hash 损坏。
            val detail = t.message?.replace('\n', ' ')?.take(120)?.trim().orEmpty()
            "FAIL (${t.javaClass.simpleName}${if (detail.isEmpty()) "" else ": $detail"}) -> 有线档降级为不可用"
        })
        line("plugMonitor", UsbPlugMonitor.registeredAt.let { at ->
            if (at > 0L) "registered @" + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(at))
            else "NOT registered (AapService 未运行)"
        })
        // CarLink 有线的 AOA 栈在注入的 SDK dex 里（com.ucar.connect.aoa.*），CarLife 有线用的是
        // 本仓自带 com.baidu.carlifevehicle.connect.* —— 0.7.16 首版读错栈：CarLink 有线待机时
        // SDK 侧轮询明明是活的（journal 里 UCar_AOAConnectThread Created），报告却显示 false，
        // 会把排查引向「轮询没起」。SDK 类不在编译期 classpath，只能按类名反射；接收器实例
        // 不挂在 AOAHostSetup 上（这个构建它自带 mRegistered 标志），要在几个候选类里扫。
        val sdkAoa = sdkAoaState()
        line("sdkAoa", when {
            sdkAoa == null -> "n/a (SDK 未注入)"
            else -> "receiver=${sdkAoa.first} poller=${sdkAoa.second}  ← CarLink 有线认线就看这两个"
        })
        line("clAoaReceiver", try {
            com.baidu.carlifevehicle.connect.AOAHostSetup.getInstance().isUsbReceiverRegistered()
        } catch (t: Throwable) { "? ($t)" })
        line("clAoaPoller", try {
            com.baidu.carlifevehicle.connect.AOAConnectManager.getInstance().isConnectThreadRunning()
        } catch (t: Throwable) { "? ($t)" })
        val usbDevices = try {
            usbManager?.deviceList?.values?.toList() ?: emptyList()
        } catch (t: Throwable) {
            emptyList()
        }
        line("deviceCount", usbDevices.size)
        if (usbDevices.isEmpty()) {
            line("note", "插着线仍为 0 → 车机系统没枚举到手机；不是 QPlay 过滤问题，查口/线/手机 USB 模式")
        } else {
            usbDevices.sortedBy { it.deviceName }.forEachIndexed { i, d ->
                val perm = try {
                    usbManager?.hasPermission(d)?.toString() ?: "?"
                } catch (t: Throwable) { "?" }
                val aoa = if (d.vendorId == 0x18D1) " AOA配件" else ""
                line("usb$i", "${d.deviceName} vid=0x%04X pid=0x%04X class=%d perms=%s%s"
                    .format(d.vendorId, d.productId, d.deviceClass, perm, aoa))
            }
        }

        section("Last crash")
        val crashDir = try { CrashCollector.crashDir(app) } catch (t: Throwable) { null }
        val crashes = try {
            crashDir?.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        } catch (t: Throwable) { emptyList() }
        // 2026-12-27：CrashCollector 最多保留 5 份，旧版本崩溃会一直占着「Last crash」，
        // 看起来像当前版本还在崩（实测 0.9.10 报告里挂着 0.7.18 的 11 天前堆栈）。
        // 只把**当前版本**的崩溃计入 crashReports 并附堆栈；历史文件单独列一行供排查。
        val currentVersionLabel = "$versionName ($versionCode)"
        fun crashVersion(file: File): String? = try {
            file.useLines { seq ->
                seq.firstOrNull { it.startsWith("version") && it.contains(':') }
                    ?.substringAfter(':')?.trim()
            }
        } catch (_: Throwable) { null }
        val currentCrashes = crashes.filter { crashVersion(it) == currentVersionLabel }
        line("crashReports", currentCrashes.size)
        if (currentCrashes.isEmpty()) {
            line("newest", "none (当前版本无崩溃)")
            val historic = crashes.firstOrNull()
            if (historic != null) {
                line("oldCrashFiles", "${crashes.size} 份历史版本崩溃，最新 ${historic.name} (${crashVersion(historic) ?: "?"})，非当前版本")
            }
        } else {
            val newest = currentCrashes.first()
            line("newest", newest.name)
            sb.append('\n')
            val content = try { newest.readText(Charsets.UTF_8) } catch (t: Throwable) { "(unreadable)" }
            val lines = content.lines()
            lines.take(CRASH_PREVIEW_LINES).forEach { sb.append(it).append('\n') }
            if (lines.size > CRASH_PREVIEW_LINES) sb.append("... (${lines.size - CRASH_PREVIEW_LINES} more lines)\n")
        }

        section("Last connection session")
        // 0.7.10：用户反馈「设备信息里没有连接失败的原因」——把最近日志的连接相关行摄出来。
        // 0.7.11 修正数据源：0.7.10 只读 HUR_Log 文件，而那要用户手动开启「日志文件」捕获，
        // 报障用户实测（截图）不开就永远是 none，诊断段落空转。DiagnosticJournal 是无条件
        // 记录的环形日志（AppLog 每行 i/d/w/e 都进，内存 12000 行 + 磁盘 4MB），认证/握手/
        // 通道的行永远在里面——所以这里 journal 优先，报障用户什么都不用设置。
        // HUR_Log（用户开启捕获时才有）退为最后回退源。
        // logDir/logFile 保留：开发者需要完整日志时，用户照 logDir 路径就能找到。
        val logDir = try { LogFilesHelper.resolveLogDirectory(app) } catch (t: Throwable) { null }
        val logFile = logDir?.let {
            try {
                it.listFiles { f -> f.name.startsWith(LogFilesHelper.LOG_FILE_PREFIX) }
                    ?.sortedByDescending { it.lastModified() }?.firstOrNull()
            } catch (t: Throwable) { null }
        }
        line("logDir", logDir?.absolutePath ?: "unknown")
        if (logFile == null) {
            line("logFile", "none (未开启日志文件捕获)")
        } else {
            line("logFile", "${logFile.name} (${logFile.length() / 1024} KB)")
        }

        fun isConnectionLine(l: String): Boolean = l.contains("认证失败") || l.contains("Peer(") ||
                l.contains("Local(") || l.contains("握手") || l.contains("通道") || l.contains("蓝牙地址") ||
                l.contains("deviceId") || l.contains("认证子通道") || l.contains("回连") ||
                l.contains("Ended(") || l.contains("连接失败") || l.contains("第 ")

        // 1) journal 内存环形缓冲：无条件记录，不碰磁盘，UI 线程安全。
        val memHits = try {
            DiagnosticJournal.recentSnapshot().map(::formatJournalLine).filter(::isConnectionLine)
        } catch (t: Throwable) { emptyList() }
        // 2) 进程重启后内存为空：读 journal 落盘文件尾部（不整读 4MB）。
        val diskFile = try { DiagnosticJournal.currentDiskFile() } catch (t: Throwable) { null }
        val diskHits = if (memHits.isEmpty() && diskFile != null && diskFile.isFile) {
            try {
                readTail(diskFile, TAIL_BYTES).lines().map(::formatJournalLine).filter(::isConnectionLine)
            } catch (t: Throwable) { emptyList() }
        } else emptyList()
        // 3) 最后回退：用户开了日志文件捕获时 HUR_Log 是最完整来源。
        val fileHits = if (memHits.isEmpty() && diskHits.isEmpty() && logFile != null) {
            try { readTail(logFile, TAIL_BYTES).lines().filter(::isConnectionLine) } catch (t: Throwable) { emptyList() }
        } else emptyList()

        val hits = when {
            memHits.isNotEmpty() -> memHits
            diskHits.isNotEmpty() -> diskHits
            else -> fileHits
        }
        line("source", when {
            memHits.isNotEmpty() -> "journal (无条件记录)"
            diskHits.isNotEmpty() -> "journal current.log"
            fileHits.isNotEmpty() -> logFile!!.name
            else -> "none"
        })
        if (hits.isEmpty()) {
            line("note", "没有连接相关记录（连接还没发生过）")
        } else {
            hits.takeLast(CONNECTION_PREVIEW_LINES).forEach { l -> sb.append(l).append('\n') }
            if (hits.size > CONNECTION_PREVIEW_LINES) {
                sb.append("... (${hits.size - CONNECTION_PREVIEW_LINES} more matched lines)\n")
            }
        }

        // SDK 自己的日志行 + 我们自己的 init / Wi-Fi 建组链路行：死因行会被连接行顶出尾部预览，
        // 单独 grep 一节放报告尾部，让 init 与无线组网现场直接可见。
        // （qatfork 加载 / 配置构造 / getInstance / onInit 回调 / init 挂起看门狗），
        // 以及 Wi-Fi 建组失败现场（createGroup onFailure / need wait tether closed / 热点互斥）：
        // init 与无线组网现场完整可见，不被连接行顶掉。
        val sdkHits = try {
            DiagnosticJournal.recentSnapshot().map(::formatJournalLine)
                .filter { l -> l.contains("UCar_") || l.contains("easylog_") || l.contains("UCarProtocol")
                        || l.contains("WifiP2p") || l.contains("WifiAp") || l.contains("createGroup")
                        || l.contains("need wait tether") || l.contains("stopTethering")
                        || l.contains("qatfork") || l.contains("shim") || l.contains("加载失败")
                        || l.contains("配置构造") || l.contains("getInstance") || l.contains("onInit")
                        || l.contains("SDK init") || l.contains("启动（ICCOA")
                        || l.contains("SDK 日志采集中断") || l.contains("SDK 日志采集已停止")
                        || l.contains("SDK 日志采集启动失败") }
                .takeLast(24)
        } catch (t: Throwable) { emptyList() }
        if (sdkHits.isNotEmpty()) {
            section("SDK journal lines (init 现场)")
            sdkHits.forEach { l -> sb.append(l).append('\n') }
        }

        val bridgeV = try {
            com.andrerinas.openheadunit.App.provide(app).icocaBridge
        } catch (t: Throwable) { null }
        val initResultV = try { bridgeV?.manager?.sdkInitResult } catch (_: Throwable) { null }
        val initErrorV = try { bridgeV?.manager?.sdkInitError } catch (_: Throwable) { null }
        val verdictLine = "sdkInitResult=" + when (initResultV) {
            null, -100 -> "not started"
            1 -> "SUCCESS ★"
            -1 -> "init threw"
            -2 -> "init() returned false"
            -3 -> "shim load failed: ${initErrorV ?: "?"}"
            else -> "FAILED errCode=$initResultV"
        } + " | advertiseArmed=" + (bridgeV?.isAdvertiseArmed() ?: false) +
            " | transport=" + (if (ApReusePrefs.transport(app) == "ap") "AP" else "P2P")

        sb.append('\n').append("--- end of device info ---\n")
        // 页脚结论回显：小屏翻页拍不全时，拍到哪都能看到结论（顶部 Quick verdict 同源）。
        sb.append("[结论速记] ").append(verdictLine).append('\n')
        return sb.toString()
    }

    /**
     * CarLife 页（2026-12-29 用户要求补上）：CarLifeManager 的实时状态 + 蓝牙 HFP 唤醒 +
     * 本机局域网地址 + 最近 CarLife 日志。
     */
    private fun buildCarLife(context: Context): String {
        val app = context.applicationContext
        val sb = StringBuilder()
        fun line(key: String, value: Any?) {
            sb.append(key.padEnd(16)).append(": ").append(value?.toString() ?: "-").append('\n')
        }
        fun section(title: String) {
            sb.append('\n').append("[").append(title).append("]\n")
        }

        compactHead(app, Page.CARLIFE, sb)

        val wired = try { Settings(app).carlifeWired } catch (t: Throwable) { false }
        section("CarLife 会话")
        line("mode", if (wired) "USB 有线 (AOA)" else "无线 (CarLife+)")
        val active = try { CarLifeManager.isSessionActive() } catch (t: Throwable) { null }
        val wireless = try { CarLifeManager.isWirelessMode() } catch (t: Throwable) { null }
        val st = try { CarLifeManager.state.value } catch (t: Throwable) { null }
        line("sessionActive", active ?: "unknown")
        line("wireless", wireless ?: "unknown")
        line("connected", st?.connected ?: "unknown")
        line("waitingVideo", st?.waitingVideo ?: "-")
        line("progress", st?.progress ?: "-")
        line("failed", st?.failed ?: "-")
        line("status", st?.message?.ifEmpty { "-" } ?: "-")
        line("projectionShown", try { CarLifeManager.projectionShown } catch (t: Throwable) { "-" })
        line("btPresence", try { CarLifeBtPresence.statusText() } catch (t: Throwable) { "unknown" })
        line("localIp", try {
            com.andrerinas.openheadunit.utils.NetworkAddresses.stationIpv4(app)
                ?: "unavailable（未连 Wi-Fi）"
        } catch (t: Throwable) { "unknown" })
        line("hint", "无线前提：蓝牙已配对 + 同一局域网 + 手机已装 CarLife+ 组件；首次需在手机 Car+「无线连接 百度CarLife+」手动连一次")

        // 最近日志：CarLife 问题就看这一段（协议握手、扫描、HFP 唤醒、解码/音频统计都在里面）。
        section("CarLife 最近日志")
        val entries = ProtocolLog.snapshot(ProtocolLog.Proto.CARLIFE, LOG_TAIL_LINES)
        if (entries.isEmpty()) {
            line("note", "本进程还没有 CarLife 日志（没连接过，或这一路日志读不到）")
        } else {
            entries.forEach { sb.append(it).append('\n') }
        }
        line("source", if (ProtocolLog.logcatReading) "logcat(本进程) + 进程内日志环" else "进程内日志环（logcat 不可用）")
        line("logDir", try { LogFilesHelper.resolveLogDirectory(app)?.absolutePath ?: "unknown" } catch (t: Throwable) { "unknown" })
        line("hint", "完整日志（含后台线程栈）看 logcat 标签 CarLifeManager / CarLife+ / CarLifeBt")

        sb.append('\n').append("--- end of device info ---\n")
        return sb.toString()
    }

    // ------------------------------------------------------------------
    // CarPlay / HiCar 分页（2026-12-24 用户要求：诊断页按协议分页）
    // ------------------------------------------------------------------

    /**
     * CarPlay 页：[com.andrerinas.openheadunit.carplay.CarPlayRuntime] 的实时状态。
     *
     * <p>CarPlay 的完整日志在 logcat（`CarPlayRuntime` / `CarPlay*` 标签），本页只给状态摘要，
     * 让报障用户切到这一页拍一张就够开发者分诊。
     */
    private fun buildCarPlay(context: Context): String {
        val app = context.applicationContext
        val sb = StringBuilder()
        fun line(key: String, value: Any?) {
            sb.append(key.padEnd(16)).append(": ").append(value?.toString() ?: "-").append('\n')
        }
        fun section(title: String) {
            sb.append('\n').append("[").append(title).append("]\n")
        }

        compactHead(app, Page.CARPLAY, sb)

        section("CarPlay 会话")
        val st = try {
            com.andrerinas.openheadunit.carplay.CarPlayRuntime.state.value
        } catch (t: Throwable) {
            null
        }
        line("running", st?.running ?: "unknown")
        line("connected", st?.connected ?: "unknown")
        line("failed", st?.failed ?: "unknown")
        line("status", st?.status?.ifEmpty { "-" } ?: "-")
        line("hotspot", st?.hotspot?.ifEmpty { "-" } ?: "-")

        // 最近日志：异常时就看这一段，不用再让车主抓 logcat。
        section("CarPlay 最近日志")
        val entries = ProtocolLog.snapshot(ProtocolLog.Proto.CARPLAY, LOG_TAIL_LINES)
        if (entries.isEmpty()) {
            line("note", "本进程还没有 CarPlay 日志（没连接过，或这一路日志读不到）")
        } else {
            entries.forEach { sb.append(it).append('\n') }
        }
        line("source", if (ProtocolLog.logcatReading) "logcat(本进程) + 进程内日志环" else "进程内日志环（logcat 不可用）")
        line("logDir", try { LogFilesHelper.resolveLogDirectory(app)?.absolutePath ?: "unknown" } catch (t: Throwable) { "unknown" })
        line("hint", "完整日志（含后台线程栈）看 logcat 标签 CarPlayRuntime / CarPlay*")

        sb.append('\n').append("--- end of device info ---\n")
        return sb.toString()
    }

    /**
     * HiCar 页：[com.qplay.hicar.ConnectionController] 的会话状态摘要。
     *
     * <p>卡死类问题（画面和声音同时不动）要看 logcat 的 `OpenHC-*` 日志：视频统计（OpenHC-Video）、
     * 音频包数与欠载（OpenHC-Audio）、USB 读超时（OpenHC-UsbStack）—— 本页给不出来的正是这些计数，
     * 所以把标签写进 hint，报障时两边一起发。
     */
    private fun buildHiCar(context: Context): String {
        val app = context.applicationContext
        val sb = StringBuilder()
        fun line(key: String, value: Any?) {
            sb.append(key.padEnd(16)).append(": ").append(value?.toString() ?: "-").append('\n')
        }
        fun section(title: String) {
            sb.append('\n').append("[").append(title).append("]\n")
        }

        compactHead(app, Page.HICAR, sb)

        section("HiCar 会话")
        val hc = try {
            (app as? com.qplay.hicar.HiCarApp)?.connection
        } catch (t: Throwable) {
            null
        }
        val st = try { hc?.state?.value } catch (t: Throwable) { null }
        line("phase", st?.phase ?: "unknown (未初始化)")
        line("step", st?.step ?: "-")
        line("attempt", if ((st?.attempt ?: 0) > 0) "第 ${st?.attempt} 次" else "-")
        line("active", st?.active ?: "-")
        line("phoneConnected", st?.phoneConnected ?: "-")
        line("firstFrame", st?.firstFrame ?: "-")
        line("video", st?.video ?: "-")
        line("videoSize", st?.let {
            if (it.videoWidth > 0 && it.videoHeight > 0) "${it.videoWidth}x${it.videoHeight}" else "unknown"
        } ?: "-")
        line("decoderRunning", try { hc?.decoder?.value != null } catch (t: Throwable) { "-" })
        line("decoderProblem", st?.decoderProblem ?: "-")
        line("inputReady", st?.inputReady ?: "-")
        line("notice", st?.notice ?: "-")
        // 「自动连接手机」当前挂起的原因与对策（2027-01-02）：日志里光有 OVERLAY_MISSING 用户不知道怎么修，
        // 会话行直接带上原因与解决对策（缺悬浮窗权限这类常见原因在这里一眼可见）。
        val hold = try {
            // wirelessIfCreated：只为看一眼状态不去建调度（建的时候会注册广播、启停组件，见 SilentConnectPolicy 同样做法）。
            (app as? com.qplay.hicar.HiCarApp)?.wirelessIfCreated?.state?.value?.autoHold
        } catch (t: Throwable) {
            null
        }
        line("autoHold", hold ?: "-")
        line("holdRemedy", hold?.remedy ?: "-")
        // 传输方式：无线时再区分 WiFi 直连 / 车机热点，有线时说明是否开了「仅数据线」
        val transfer = try {
            val wp = com.qplay.hicar.WirelessPreferences(app)
            if (wp.hicarWired) {
                "有线" + if (wp.wiredOnly) "（仅数据线已开）" else ""
            } else {
                "无线 / " + (if (wp.usesWifiDirect) "WiFi 直连" else "车机热点") +
                    if (wp.wiredOnly) "（仅数据线已开 → 无线不会发起）" else ""
            }
        } catch (t: Throwable) {
            "? ($t)"
        }
        line("transfer", transfer)
        // 车机 USB 总线上此刻枚举到的设备：一直「请插上手机」时看这行 —— 没设备 = 没插好/充电线；
        // 有设备但 mode=NCM = 手机停在上一轮的 USB 网卡模式没退回；mode=UNSUPPORTED = PID 不是华为/荣耀的普通态。
        line("usbDevices", try {
            val usb = app.getSystemService(Context.USB_SERVICE) as? android.hardware.usb.UsbManager
            val list = usb?.deviceList?.values?.toList().orEmpty()
            if (list.isEmpty()) {
                "none"
            } else {
                list.joinToString("; ") { d ->
                    val mode = io.github.gcbond.openhc.platform.usb.UsbDescriber.phoneMode(d)
                    val ifs = (0 until d.interfaceCount).joinToString(",") { i ->
                        val f = d.getInterface(i)
                        "${f.interfaceClass}/${f.interfaceSubclass}"
                    }
                    val prod = try { d.productName ?: "?" } catch (t: Throwable) { "?" }
                    "%04x:%04x(%s)@%s class=%d if=[%s] mode=%s".format(
                        java.util.Locale.ROOT, d.vendorId, d.productId, prod, d.deviceName, d.deviceClass, ifs, mode
                    )
                }
            }
        } catch (t: Throwable) {
            "? ($t)"
        })

        // 最近日志：卡死/没声音这类问题就看这一段（视频统计、音频包数、USB 读超时都在里面）。
        section("HiCar 最近日志")
        val entries = ProtocolLog.snapshot(ProtocolLog.Proto.HICAR, HICAR_LOG_TAIL_LINES)
        if (entries.isEmpty()) {
            line("note", "本进程还没有 HiCar 日志（没连接过，或这一路日志读不到）")
        } else {
            entries.forEach { sb.append(it).append('\n') }
        }
        line("source", if (ProtocolLog.logcatReading) "logcat(本进程) + 进程内日志环" else "进程内日志环（logcat 不可用）")
        line("logDir", try { LogFilesHelper.resolveLogDirectory(app)?.absolutePath ?: "unknown" } catch (t: Throwable) { "unknown" })
        line("hint", "视频/音频/链路的逐秒统计看 logcat 标签 OpenHC-Video / OpenHC-Audio / OpenHC-UsbStack")

        sb.append('\n').append("--- end of device info ---\n")
        return sb.toString()
    }

    /** CarPlay/HiCar 页共用的精简页头：整机画像的完整版在 CarLink 页。 */
    private fun compactHead(app: Context, page: Page, sb: StringBuilder) {
        sb.append("QPlay device info [").append(page.label).append("]  |  generated ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        sb.append("================================================\n")
        val pkg = try {
            app.packageManager.getPackageInfo(app.packageName, 0)
        } catch (t: Throwable) {
            null
        }
        val versionName = pkg?.versionName ?: "?"
        val versionCode = if (pkg != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkg.longVersionCode else @Suppress("DEPRECATION") pkg.versionCode.toLong()
        } else -1L
        val process64 = ProcessBitness.is64Bit(
            try { app.applicationInfo.nativeLibraryDir } catch (_: Throwable) { null }
        )
        val abis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Build.SUPPORTED_ABIS.joinToString(",")
        } else {
            @Suppress("DEPRECATION")
            "${Build.CPU_ABI},${Build.CPU_ABI2}"
        }
        sb.append("QUICK".padEnd(16)).append(": ").append("$versionName ($versionCode)")
            .append(" | Android ").append(Build.VERSION.RELEASE).append(" API ").append(Build.VERSION.SDK_INT)
            .append(" | ").append(if (process64) "64-bit" else "32-bit")
            .append(" | abi=").append(abis)
            .append('\n')
        sb.append("System".padEnd(16)).append(": ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(") | ").append(Build.DISPLAY).append('\n')
        sb.append("Hardware".padEnd(16)).append(": ").append(Build.MODEL)
            .append(" / ").append(Build.PRODUCT).append('\n')
        sb.append("next".padEnd(16)).append(": 整机画像 / BLE / Wi-Fi / USB 全量数据在 CarLink 页；反馈只接受日志（复制/分享/扫码），QQ 群 1135896563\n")
        sb.append("carLinkFeedback".padEnd(16)).append(": 无线 CarLink 已验证正常，不再接收 CarLink 报障；无法使用请升级车机或更换手机；目前只接收 CarLife / CarPlay / HiCar 日志\n")
    }

    /**
     * SDK 单例（AOAConnectManager / AOAHostSetup）探测：先试 getInstance()，没有就找
     * 「静态字段且类型是自身」的兜底（SDK 构建差异下 getInstance 可能被改名/内联）。
     */
    private fun singletonOf(cls: Class<*>): Any = try {
        cls.getMethod("getInstance").invoke(null)
    } catch (_: Throwable) {
        cls.declaredFields.firstOrNull { f ->
            java.lang.reflect.Modifier.isStatic(f.modifiers) && f.type == cls
        }?.let { it.isAccessible = true; it.get(null) }
            ?: throw NoSuchMethodException("${cls.name}.getInstance")
    }

    /**
     * CarLink 有线（ICCOA 注入 dex 里 com.ucar.connect.aoa.*）的认线栈实况。
     *
     * @return null = SDK 未注入/类名漂移；first = 接收器是否注册（null = 实例不可达，
     * 以 SDK 日志 registerReceiver 为准）；second = 扫描轮询线程是否活着。
     */
    private fun sdkAoaState(): Pair<Boolean?, Boolean>? = try {
        val mgrCls = Class.forName("com.ucar.connect.aoa.AOAConnectManager")
        val mgr = singletonOf(mgrCls)
        val thread = mgrCls.getDeclaredField("mAOAConnectThread").let {
            it.isAccessible = true; it.get(mgr) as? Thread
        }
        val hostCls = Class.forName("com.ucar.connect.aoa.AOAHostSetup")
        val host = singletonOf(hostCls)
        val holders = mutableListOf(mgr to mgrCls, host to hostCls)
        try {
            val cmCls = Class.forName("com.ucar.connect.ConnectManager")
            holders.add(singletonOf(cmCls) to cmCls)
        } catch (_: Throwable) {
        }
        Pair(receiverRegistered(holders), thread?.isAlive == true)
    } catch (t: Throwable) {
        null
    }

    /**
     * SDK 的 AOAAccessoryReceiver 实例不固定挂在哪个类上（AOAHostSetup 里没有）：
     * 先在候选类的实例字段里按类型扫，找不到再扫静态字段；找到后优先读它自带的
     * mRegistered 标志（这个构建的接收器自己记录注册状态）。
     */
    private fun receiverRegistered(holders: List<Pair<Any, Class<*>>>): Boolean? {
        val rxType = "com.ucar.connect.aoa.AOAAccessoryReceiver"
        var rx: Any? = null
        for ((inst, cls) in holders) {
            for (f in cls.declaredFields) {
                if (f.type.name == rxType) {
                    f.isAccessible = true
                    (f.get(inst) as? Any)?.let { rx = it }
                }
            }
        }
        if (rx == null) {
            for (name in listOf(rxType, "com.ucar.connect.aoa.AOAHostSetup",
                            "com.ucar.connect.aoa.AOAConnectManager", "com.ucar.connect.ConnectManager")) {
                val c = try {
                    Class.forName(name)
                } catch (_: Throwable) {
                    continue
                }
                for (f in c.declaredFields) {
                    if (f.type.name == rxType && java.lang.reflect.Modifier.isStatic(f.modifiers)) {
                        f.isAccessible = true
                        (f.get(null) as? Any)?.let { rx = it }
                    }
                }
            }
        }
        val instance = rx ?: return null
        return try {
            instance.javaClass.getDeclaredField("mRegistered").let {
                it.isAccessible = true
                it.get(instance) as? Boolean ?: true
            }
        } catch (_: Throwable) {
            true   // 找不到 mRegistered：实例存在就当已注册
        }
    }

    /** 只读文件尾部 [size] 字节：日志上万行，连接失败往往在最后，整份读太浪费。 */
    private fun readTail(file: File, size: Int): String = try {
        if (file.length() <= size.toLong()) {
            file.readText(Charsets.UTF_8)
        } else {
            java.io.FileInputStream(file).use { input ->
                input.skip(file.length() - size)
                val buf = ByteArray(size)
                var read = 0
                while (read < size) {
                    val n = input.read(buf, read, size - read)
                    if (n < 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            }
        }
    } catch (t: Throwable) {
        ""
    }

    /**
     * journal 行的原始格式是 "<epochMillis> [<priority>] <message>"——机器可读但人眼不行。
     * 转成 "MM-dd HH:mm:ss [级别字母] 消息"；格式对不上（旧版本/手工文件）就原样返回。
     */
    private fun formatJournalLine(line: String): String {
        val sp = line.indexOf(' ')
        val br = line.indexOf(']')
        if (sp <= 0 || br <= sp + 2) return line
        val ts = line.substring(0, sp).toLongOrNull() ?: return line
        val level = when (line.substring(sp + 2, br).trim().toIntOrNull()) {
            2 -> "V"; 3 -> "D"; 4 -> "I"; 5 -> "W"; 6 -> "E"; 7 -> "A"; else -> "?"
        }
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(ts))
        return "$time [$level] " + line.substring(br + 1).trim()
    }

    /** 广播状态行：结论 + 发生时刻；还没记录过时如实说「未开始投屏」。 */
    private fun statusLine(result: String?, at: Long): String {
        if (result == null) return "no record yet"
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(at))
        return "$result @$time"
    }

    private fun wmEnabled(context: Context): Boolean = try {
        (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)
            ?.isWifiEnabled ?: false
    } catch (_: Throwable) {
        false
    }

    private fun btEnabled(context: Context): Boolean = try {
        (context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)
            ?.adapter?.isEnabled ?: false
    } catch (_: Throwable) {
        false
    }

    /** 只读 ELF 头 5 字节，判断 so 是 32/64 位，避免把整个库读进内存。 */
    private fun elfClass(file: File): String = try {
        file.inputStream().use { input ->
            val h = ByteArray(5)
            var read = 0
            while (read < 5) {
                val n = input.read(h, read, 5 - read)
                if (n < 0) break
                read += n
            }
            if (read == 5 && h[0] == 0x7f.toByte() && h[1] == 'E'.code.toByte() &&
                h[2] == 'L'.code.toByte() && h[3] == 'F'.code.toByte()
            ) {
                when (h[4].toInt()) { 1 -> "ELF32"; 2 -> "ELF64"; else -> "ELF?" }
            } else "?"
        }
    } catch (t: Throwable) {
        "?"
    }
}
