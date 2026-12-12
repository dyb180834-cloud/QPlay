package com.qplay.app

import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import com.andrerinas.openheadunit.utils.Settings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 「查看设备信息」页的数据源。
 *
 * <p>0.3.10：用户反馈车机「装得上但打开就崩溃」时，开发者需要一份能一眼看清兼容性的
 * 快照。这份报表刻意做成**纯文本、可复制、可分享、可截图**，不落盘、不含任何凭据
 * （热点名/密码、MAC、IP、协议内容一律不采集），车机用户直接截图或点「复制」发给开发者。
 *
 * <p>与 {@link DiagnosticReport} 的区别：那个导出的是**运行日志**（上万行），
 * 这个只给**设备画像 + 兼容性结论 + 最近一次崩溃堆栈**（约 50 行），用于第一轮分诊。
 */
object DeviceInfoReport {

    private const val CRASH_PREVIEW_LINES = 18

    fun build(context: Context): String {
        val app = context.applicationContext
        val sb = StringBuilder()
        fun line(key: String, value: Any?) {
            sb.append(key.padEnd(16)).append(": ").append(value?.toString() ?: "-").append('\n')
        }
        fun section(title: String) {
            sb.append('\n').append("[").append(title).append("]\n")
        }

        val process64 = try {
            Build.VERSION.SDK_INT >= 23 && android.os.Process.is64Bit()
        } catch (t: Throwable) {
            false
        }
        val abis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Build.SUPPORTED_ABIS.joinToString(",")
        } else {
            @Suppress("DEPRECATION")
            "${Build.CPU_ABI},${Build.CPU_ABI2}"
        }

        // 原生库实况：直接读 nativeLibraryDir 里每个 .so 的 ELF 头，判定实际装载的是
        // 32 位还是 64 位库 —— 这比 Build.SUPPORTED_ABIS 更能反映「这台车到底跑哪套」。
        val nativeDir = try { app.applicationInfo.nativeLibraryDir } catch (t: Throwable) { null }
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

        sb.append("QPlay device info  |  generated ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        sb.append("================================================\n")
        // 首屏一行速览：截图时哪怕只截到顶部也够用。
        line("QUICK", "$versionName ($versionCode) | Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT} | "
                + (if (process64) "64-bit" else "32-bit") + " | abi=$abis | libs=" + (if (libsOk) "OK" else "MISSING"))

        section("App")
        line("version", "$versionName ($versionCode)")
        line("package", app.packageName)
        line("buildType", if (com.andrerinas.openheadunit.BuildConfig.DEBUG) "debug" else "release")
        line("process64", process64)
        line("processName", try { android.app.Application.getProcessName() } catch (t: Throwable) { app.packageName })

        section("System")
        line("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        line("buildDisplay", Build.DISPLAY)
        line("buildId", Build.ID)
        line("buildType", Build.TYPE)
        line("buildTags", Build.TAGS)
        line("securityPatch", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Build.VERSION.SECURITY_PATCH else "-")
        line("kernel", System.getProperty("os.version") ?: "-")
        line("locale", Locale.getDefault().toString())
        line("timezone", TimeZone.getDefault().id)

        section("Hardware")
        line("manufacturer", Build.MANUFACTURER)
        line("brand", Build.BRAND)
        line("model", Build.MODEL)
        line("device", Build.DEVICE)
        line("product", Build.PRODUCT)
        line("board", Build.BOARD)
        line("hardware", Build.HARDWARE)

        section("CPU / ABI")
        line("supportedABIs", abis)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            line("supported32", Build.SUPPORTED_32_BIT_ABIS.joinToString(","))
            line("supported64", Build.SUPPORTED_64_BIT_ABIS.joinToString(","))
        }
        line("process64", process64)
        line("nativeLibDir", nativeDir)
        line("nativeLibs", libSummary)
        line("libovmsink", sink?.let { "${it.name}(${elfClass(it)})" } ?: "MISSING")
        line("libusbio", usbio?.let { "${it.name}(${elfClass(it)})" } ?: "MISSING")
        line("bitnessMatch", bitnessMatch)

        section("Memory")
        val am = try { app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager } catch (t: Throwable) { null }
        if (am != null) {
            val mi = ActivityManager.MemoryInfo()
            try { am.getMemoryInfo(mi) } catch (t: Throwable) { }
            line("memClass", "${am.memoryClass} MB (large ${am.largeMemoryClass} MB)")
            line("totalRam", "${mi.totalMem / 1024 / 1024} MB (avail ${mi.availMem / 1024 / 1024} MB)")
            line("lowRam", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) am.isLowRamDevice else "-")
        }
        line("maxHeap", "${Runtime.getRuntime().maxMemory() / 1024 / 1024} MB")

        section("Display")
        val dm: DisplayMetrics = app.resources.displayMetrics
        line("densityDpi", dm.densityDpi)
        line("screenPx", "${dm.widthPixels}x${dm.heightPixels}")
        line("smallestWidthDp", app.resources.configuration.smallestScreenWidthDp)
        line("refreshRate", try {
            @Suppress("DEPRECATION")
            (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.refreshRate
        } catch (t: Throwable) { "-" })

        section("Config (non-sensitive)")
        val settings = try { Settings(app) } catch (t: Throwable) { null }
        line("wifiConnMode", settings?.wifiConnectionMode)
        line("nativeApTransport", settings?.nativeApTransport) // 0=Wi-Fi 直连, 1=车载热点
        line("castHevc", settings?.castHevc)
        line("askFiveGhz", settings?.askFiveGhz)
        line("askFiveGhzUpper", settings?.askFiveGhzUpperBand)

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
        line("sdkAdvertise", statusLine(BleAdvertiseStatus.sdkResult, BleAdvertiseStatus.sdkResultAt))
        line("fallbackAdv", statusLine(BleAdvertiseStatus.fallbackResult, BleAdvertiseStatus.fallbackResultAt))
        line("fallbackRunning", BleAdvertiseStatus.fallbackRunning)
        line("hotspotGate", BleAdvertiseStatus.gateNote ?: "pass")
        line("bleSelfTest", BleAdvertiseStatus.selfTestNote ?: "-")
        line("bleHint", "发现靠 BLE 广播(0xFCFB)，与 WiFi 无关；leAdvertiser=NULL 或错误码 5 = 芯片硬件限制")

        section("Compatibility verdict")
        line("sdkInit", if (Build.VERSION.SDK_INT >= 23) "ALLOWED (API>=23)"
                else "SKIPPED (API<23: native libs need __register_atfork)")
        line("base64Shim", if (Build.VERSION.SDK_INT < 26) "ACTIVE (API<26: java.util.Base64 compat)"
                else "not needed (API>=26)")
        line("p2p5g", if (process64) "allowed (64-bit process)" else "2.4G only (32-bit process)")
        line("nativeLibs", when {
            !libsOk -> "MISSING -> SDK init will fail"
            bitnessMatch != "OK" -> "MISMATCH -> check installed ABI variant"
            else -> "OK"
        })
        line("hint", "SDK init needs API 23+; API<26 uses Base64 shim; 32-bit forces 2.4G.")

        section("Last crash")
        val crashDir = try { CrashCollector.crashDir(app) } catch (t: Throwable) { null }
        val crashes = try {
            crashDir?.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
        } catch (t: Throwable) { emptyList() }
        line("crashReports", crashes.size)
        if (crashes.isEmpty()) {
            line("note", "no crash report recorded")
        } else {
            val newest = crashes.first()
            line("newest", newest.name)
            sb.append('\n')
            val content = try { newest.readText(Charsets.UTF_8) } catch (t: Throwable) { "(unreadable)" }
            val lines = content.lines()
            lines.take(CRASH_PREVIEW_LINES).forEach { sb.append(it).append('\n') }
            if (lines.size > CRASH_PREVIEW_LINES) sb.append("... (${lines.size - CRASH_PREVIEW_LINES} more lines)\n")
        }

        sb.append('\n').append("--- end of device info ---\n")
        return sb.toString()
    }

    /** 广播状态行：结论 + 发生时刻；还没记录过时如实说「未开始投屏」。 */
    private fun statusLine(result: String?, at: Long): String {
        if (result == null) return "no record yet"
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(at))
        return "$result @$time"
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
