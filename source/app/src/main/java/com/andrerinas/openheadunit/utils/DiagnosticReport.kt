package com.andrerinas.openheadunit.utils

import android.content.Context
import android.os.Build
import java.util.ArrayDeque

/** Small, shareable report. Never exports saved credentials or raw protocol payloads. */
object DiagnosticReport {

    /**
     * 报表最多带多少行。
     *
     * <p>必须与 {@code DiagnosticJournal.MAX_LINES} 对齐，否则导出时又会砍掉一半 ——
     * 加了 SDK 日志之后，6000 行大约只覆盖 8–10 分钟，不够看清「连上→出事」的完整过程。
     */
    private val MAX_LINES: Int
        get() = if (com.andrerinas.openheadunit.BuildConfig.DEBUG) 100000 else 12000

    fun build(context: Context): String {
        val settings = Settings(context)
        val ssid = settings.hotspotSsid
        val password = settings.hotspotPassword
        val lines = ArrayDeque<String>()
        fun accept(line: String) {
            DiagnosticReportRedactor.redact(line, ssid, password)?.let {
                if (lines.size == MAX_LINES) lines.removeFirst()
                lines.addLast(it)
            }
        }
        val history = DiagnosticJournal.snapshot()
        val source = if (settings.logSource == Settings.LogSource.APPLOG_FILE)
            AppLog.currentLogFile ?: AppLog.lastLogFile else null
        if (history.isNotEmpty()) {
            history.forEach(::accept)
        } else if (source?.isFile == true) {
            source.useLines { it.forEach(::accept) }
        } else {
            // 兜底：内存缓冲为空（进程刚重启）时直接读 logcat。
            // 不带 filterspec —— app 只能看到本 UID 的日志，所以这里拿到的就是「本进程的全部日志」
            // （OPENHU + SDK 的 UCar_*/UCarProtocol）。带 tag 过滤的前提是知道 tag 前缀，
            // 而 0.1.11.2-debug 第一轮正因为把前缀猜成 easylog_ 而捞了个空。
            val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "*:V")
                .redirectErrorStream(true).start()
            try {
                process.inputStream.bufferedReader().useLines { it.forEach(::accept) }
                check(process.waitFor() == 0) { "Could not read the app logs" }
            } finally { process.destroy() }
        }
        return buildString {
            appendLine("DiAuto ${context.packageManager.getPackageInfo(context.packageName, 0).versionName} · diagnostic report")
            appendLine("Android=${Build.VERSION.RELEASE}; API=${Build.VERSION.SDK_INT}")
            appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}; board=${Build.BOARD}; build=${Build.DISPLAY}")
            appendLine("Wireless mode=${settings.wifiConnectionMode}; native transport=${settings.nativeApTransport}")
            // 「自动开启热点」开关已移除：QPlay 不接管热点开关，报表只记热点实况。
            appendLine("Hotspot state=${SoftApStateReader.read(context)}")
            appendLine("Hotspot name saved=${settings.hotspotSsid.isNotBlank()}; password saved=${settings.hotspotPassword.isNotEmpty()}")
            appendLine("Logging level=${settings.exporterLogLevel}; source=${settings.logSource}")
            // 采集范围写进报表头：拿到日志的人一眼就能知道「断连原因到底有没有被记录」。
            // 0.1.11.2 第一轮把 SDK tag 前缀猜成 easylog_（实际被 UCarAdapter 改成了 UCar_），
            // 结果报表里看起来像「SDK 什么都没说」；这里把真实认领规则和自诊断行一起写清楚。
            appendLine("SDK logs harvested=UCar_*/UCarProtocol/easylog_*（每分钟一行「SDK 扫描 60s」自诊断）")
            // 流量口径必须写清：0.1.11.6 实测 Android 10+ 禁止 app 读 /proc/net/dev，
            // sysfs 又常被 SELinux 挡，接口级三条通道可能全不可用而降级成全设备计数 ——
            // 不写清楚的话，报表里的「流量=全设备」会被当成 P2P 专用速率误读。
            appendLine("BT link monitor=ACL+A2DP/HFP; P2P snapshot=requestGroupInfo; "
                    + "traffic=sysfs→/proc/net/dev→TrafficStats(iface)→全设备(降级口径见心跳「源=」)")
            appendLine("Saved credentials, network addresses and protocol payloads are omitted.")
            appendLine("--- Recent app logs (up to $MAX_LINES lines) ---")
            if (lines.isEmpty()) appendLine("No recent app logs available. Reproduce the issue and save a new report.")
            lines.forEach { appendLine(it) }
        }
    }
}
