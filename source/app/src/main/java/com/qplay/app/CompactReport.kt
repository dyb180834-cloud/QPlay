package com.qplay.app

import java.util.LinkedHashMap

/**
 * 离线二维码专用的精简报告（0.9.10）。
 *
 * <p>背景：完整版 [DeviceInfoReport] 是给「截图 / 复制发群」用的，带了很多解释性文案
 * （bleHint / wifiHint / hint / next / logDir / note …），真实报告 7.8KB，压完 Base32
 * 仍要 5 张二维码。离线码的目标是「扫完就能发给开发者」，只需要**有效字段**，不需要教程。
 *
 * <p>这里把完整报告文本压成固定格式（一屏能看完、二维码 1~2 张）：
 * ```
 * QPlay 0.9.9-debug (148) [CarLink] 2026-12-27 19:28:52
 * state: init=... | adv=... | sdkAdv=... | gate=... | tr=P2P
 * app: pkg=... | build=... | profile=... | adb=5555
 * sys: android=... | build=...
 * hw: <model> / <product>
 * abi: proc64=... | match=... | libs=libovmsink:64 libqatfork:64 ...
 * ble: on=... | multi=... | leAdv=... | offload=... | ext=... | fb=... | fbRun=... | gate=... | selfTest=...
 * wifi: ... | p2p=... | group=...
 * compat: sdkInit=... | base64=... | p2p5g=... | libs=...
 * usb: linkPref=... | ignore=... | host=... | usbio=... | plug=... | aoa=... | clRx=... | clPoll=... | dev=...
 * crash: 4 | newest=crash-....txt
 *   <异常行 + 最多 3 帧堆栈>
 * log: HUR_Log_....txt (48 KB) | src=journal current.log
 *   <去重后的最近 5 条连接日志，重复出现标 xN>
 * sdk:
 *   <去重后的最近 5 条 SDK init 日志>
 * ```
 *
 * <p>实测（K20 Pro 真实报告）：完整报告 7785 字节 → 精简 2053 字节 → deflate 1239 字节
 * → Base32 1983 字符 = 2 张码（每张约 992 字符，ECC M 下 V26）。
 *
 * <p>解码页 [qr.html] 按这个固定格式渲染成字段行 + 代码块，不再需要通用文本浏览器。
 * 只做纯文本变换（不依赖 Android API），方便单测；遇到不认识的分页（CarPlay / HiCar / CarLife）
 * 退化为 `session:` / `log:` 两类行，其中该分区的「最近日志」保留最多 [PROTOCOL_LOG_LINES] 行
 * （只去重、不截到 5 行），保证扫码拿到的就是所选分区的完整排障现场。
 */
object CompactReport {

    /** 崩溃堆栈最多保留几帧 `at ...`。 */
    private const val CRASH_FRAMES = 3

    /** CarLink 全进程 journal 去重后最多保留几条（量大、重复多，只留尾段速览）。 */
    private const val LOG_LINES = 5

    /**
     * 按协议分区的「最近日志」去重后最多保留几条（2026-12-29 调整）。
     *
     * <p>原来所有分页都压到 5 行，是 0.9.10 还没有协议分区、且离线码只有 1~2 张时的取舍。
     * 现在诊断页已经按 CarLink / CarLife / HiCar / CarPlay 分区，点哪个分区就只收哪一路日志，
     * 40 行早已不是噪声而是排障现场（例如 HiCar 的 PEER_TEARDOWN，前 35 行全被裁掉就无法定位）；
     * 离线码也支持最多 8 张、约 16~20KB，`DeviceInfoReport.LOG_TAIL_LINES` 本身就是 40 行，
     * 所以分区日志不再截断到 5 行，只做相同正文去重（重复标 xN）。
     */
    private const val PROTOCOL_LOG_LINES = 40

    /** SDK init 日志去重后最多保留几条。 */
    private const val SDK_LINES = 5

    private val HEADER_RE = Regex("^QPlay device info \\[([^\\]]+)]\\s*\\|\\s*generated\\s+(.+)$")
    private val SECTION_RE = Regex("^\\[([^]]+)]$")
    private val KV_RE = Regex("^([A-Za-z][A-Za-z0-9 /_-]*?)\\s*:\\s?(.*)$")
    private val LIB_RE = Regex("\\.so\\((?:ELF)?(\\d+)\\)")
    private val LOG_RE = Regex("^((?:\\d{2}-\\d{2} )?\\d{2}:\\d{2}:\\d{2}) \\[([A-Z])\\] (?:\\[\\d+] )?(.*)$")
    private val PAREN_RE = Regex(" \\([^)]*\\)")

    /** CarLink 页的固定区块；其它标题（CarPlay / HiCar 的分页）走通用兜底。 */
    private val KNOWN_SECTIONS = setOf(
        "App", "System", "Hardware", "CPU / ABI", "Bluetooth / BLE", "Wi-Fi / P2P",
        "Compatibility verdict", "USB", "Last crash", "Last connection session",
        "SDK journal lines (init 现场)",
    )

    private class Section(val title: String) {
        val kv = LinkedHashMap<String, String>()
        val raw = ArrayList<String>()
    }

    private class LogEntry(var prefix: String, var rest: String, var count: Int)

    /**
     * 把 [DeviceInfoReport.build] 的文本压成固定格式精简报告。
     * 输入不像设备信息报告时原样返回，避免把未知内容压没。
     */
    @JvmStatic
    fun compact(report: String): String {
        if (report.isEmpty()) return report
        val lines = report.split('\n').map { it.trimEnd('\r') }
        var page = ""
        var time = ""
        val top = LinkedHashMap<String, String>()
        val sections = ArrayList<Section>()
        var current: Section? = null
        var rawMode = false

        for ((index, line) in lines.withIndex()) {
            if (index == 0) {
                val m = HEADER_RE.find(line)
                if (m != null) {
                    page = m.groupValues[1].trim()
                    time = m.groupValues[2].trim()
                    continue
                }
            }
            if (line.isEmpty() || line.startsWith("====") ||
                line.startsWith("--- end of device info") || line.startsWith("[结论速记]")
            ) continue
            val secMatch = SECTION_RE.find(line)
            if (secMatch != null) {
                val sec = Section(secMatch.groupValues[1].trim())
                sections.add(sec)
                current = sec
                // SDK 日志段从第一行起就是原始文本；崩溃/连接会话段先读 key（crashReports、
                // newest / logFile、source），读到最后一个 key 再切 raw。
                rawMode = sec.title == "SDK journal lines (init 现场)"
                continue
            }
            if (current == null) {
                val kv = KV_RE.find(line)
                if (kv != null) top[kv.groupValues[1].trim()] = kv.groupValues[2].trim()
                continue
            }
            val sec = current
            if (rawMode) {
                if (!line.startsWith("... (")) sec.raw.add(line)
                continue
            }
            val kv = KV_RE.find(line)
            if (kv != null) {
                val key = kv.groupValues[1].trim()
                sec.kv[key] = kv.groupValues[2].trim()
                if (sec.title == "Last crash" && key == "newest") rawMode = true
                if (sec.title == "Last connection session" && key == "source") rawMode = true
            } else {
                sec.raw.add(line)
            }
        }
        if (page.isEmpty() && sections.isEmpty()) return report

        fun section(title: String): Section? = sections.firstOrNull { it.title == title }

        val out = StringBuilder()
        val quick = top["QUICK"].orEmpty()
        val version = section("App")?.kv?.get("version")
            ?: quick.substringBefore(" | ").ifBlank { "QPlay" }
        out.append("QPlay ").append(version).append(" [").append(page).append("] ").append(time).append('\n')

        // —— 顶部状态（init / 广播 / 热点闸 / 传输方式）——
        run {
            val parts = ArrayList<String>()
            top["sdkInitResult"]?.let { parts.add("init=" + it.replace(" (SDK 未初始化)", "")) }
            top["advertiseArmed"]?.let { parts.add("adv=$it") }
            top["sdkAdvertise"]?.let { parts.add("sdkAdv=$it") }
            top["hotspotGateNow"]?.let { parts.add("gate=$it") }
            top["transport"]?.let { parts.add("tr=" + if (it.contains("AP")) "AP" else "P2P") }
            if (parts.isNotEmpty()) out.append("state: ").append(parts.joinToString(" | ")).append('\n')
        }

        section("App")?.let { sec ->
            val parts = ArrayList<String>()
            sec.kv["package"]?.let { parts.add("pkg=$it") }
            sec.kv["buildType"]?.let { parts.add("build=$it") }
            sec.kv["profile"]?.let { parts.add("profile=$it") }
            sec.kv["adbPort"]?.takeUnless { it.startsWith("unavailable") }
                ?.let { parts.add("adb=" + it.substringBefore('（').trim()) }
            if (parts.isNotEmpty()) out.append("app: ").append(parts.joinToString(" | ")).append('\n')
        }
        // 手动档位与系统版本冲突时才出现（正常报告 0 字节开销），供手机端一眼看出误配。
        top["profileWarning"]?.let { out.append("warn: ").append(it).append('\n') }

        val sys = section("System")
        if (sys != null) {
            val parts = ArrayList<String>()
            sys.kv["android"]?.let { parts.add("android=$it") }
            sys.kv["buildDisplay"]?.let { parts.add("build=$it") }
            if (parts.isNotEmpty()) out.append("sys: ").append(parts.joinToString(" | ")).append('\n')
        } else {
            // CarPlay / HiCar 页的 compactHead 把 System 写在顶层。
            top["System"]?.let { out.append("sys: ").append(it).append('\n') }
        }

        val hw = section("Hardware")
        if (hw != null) {
            val model = hw.kv["model"]
            val product = hw.kv["product"]
            if (model != null) {
                out.append("hw: ").append(model)
                if (product != null) out.append(" / ").append(product)
                out.append('\n')
            }
        } else {
            top["Hardware"]?.let { out.append("hw: ").append(it).append('\n') }
        }

        section("CPU / ABI")?.let { sec ->
            val parts = ArrayList<String>()
            sec.kv["process64"]?.let { parts.add("proc64=$it") }
            sec.kv["bitnessMatch"]?.let { parts.add("match=$it") }
            sec.kv["nativeLibs"]?.let { parts.add("libs=" + shortLibs(it)) }
            if (parts.isNotEmpty()) out.append("abi: ").append(parts.joinToString(" | ")).append('\n')
        }

        section("Bluetooth / BLE")?.let { sec ->
            val kv = sec.kv
            val parts = ArrayList<String>()
            kv["bluetooth"]?.let { parts.add("bt=$it") }
            kv["btEnabled"]?.let { parts.add("on=$it") }
            kv["multipleAdv"]?.let { parts.add("multi=$it") }
            kv["leAdvertiser"]?.let { parts.add("leAdv=$it") }
            kv["offloadedFilter"]?.let { parts.add("offload=$it") }
            kv["extendedAdv"]?.let { parts.add("ext=$it") }
            kv["bleApi"]?.let { parts.add("api=$it") }
            kv["fallbackAdv"]?.let { parts.add("fb=$it") }
            kv["fallbackRunning"]?.let { parts.add("fbRun=$it") }
            kv["hotspotGateLastTry"]?.let { parts.add("gate=$it") }
            kv["bleSelfTest"]?.let { parts.add("selfTest=$it") }
            if (parts.isNotEmpty()) out.append("ble: ").append(parts.joinToString(" | ")).append('\n')
        }

        section("Wi-Fi / P2P")?.let { sec ->
            val parts = ArrayList<String>()
            sec.kv["wifi"]?.let { parts.add(it) }
            sec.kv["p2pFeature"]?.let { parts.add("p2p=$it") }
            sec.kv["p2pGroup"]?.let { parts.add("group=$it") }
            sec.kv["hotspot"]?.let { parts.add("hotspot=$it") }
            sec.kv["apCred"]?.let { parts.add("cred=$it") }
            if (parts.isNotEmpty()) out.append("wifi: ").append(parts.joinToString(" | ")).append('\n')
        }

        section("Compatibility verdict")?.let { sec ->
            val parts = ArrayList<String>()
            sec.kv["sdkInit"]?.let { parts.add("sdkInit=" + stripParen(it)) }
            sec.kv["base64Shim"]?.let { parts.add("base64=" + stripParen(it)) }
            sec.kv["p2p5g"]?.let { parts.add("p2p5g=" + stripParen(it)) }
            sec.kv["nativeLibs"]?.let { parts.add("libs=$it") }
            if (parts.isNotEmpty()) out.append("compat: ").append(parts.joinToString(" | ")).append('\n')
        }

        section("USB")?.let { sec ->
            val kv = sec.kv
            val parts = ArrayList<String>()
            kv["usbLinkPref"]?.let { parts.add("linkPref=$it") }
            kv["usbIgnore"]?.let { parts.add("ignore=$it") }
            kv["usbHostFeature"]?.let { parts.add("host=$it") }
            kv["usbioLoad"]?.let { parts.add("usbio=$it") }
            kv["plugMonitor"]?.let { parts.add("plug=" + it.substringBefore(" (").trim()) }
            kv["sdkAoa"]?.let { parts.add("aoa=" + it.substringBefore("  ←").trim()) }
            kv["clAoaReceiver"]?.let { parts.add("clRx=$it") }
            kv["clAoaPoller"]?.let { parts.add("clPoll=$it") }
            kv["deviceCount"]?.let { parts.add("dev=$it") }
            if (parts.isNotEmpty()) out.append("usb: ").append(parts.joinToString(" | ")).append('\n')
            for ((k, v) in kv) if (k.length > 3 && k.startsWith("usb") && k.substring(3).all { it.isDigit() }) {
                out.append(k).append(": ").append(v).append('\n')
            }
        }

        section("Last crash")?.let { sec ->
            val count = sec.kv["crashReports"] ?: "?"
            val newest = sec.kv["newest"]?.takeUnless { it.startsWith("none") }
            if (newest == null) {
                out.append("crash: ").append(count).append(" | none\n")
            } else {
                out.append("crash: ").append(count).append(" | newest=").append(newest).append('\n')
                for (l in compactCrash(sec.raw)) out.append("  ").append(l).append('\n')
            }
        }

        section("Last connection session")?.let { sec ->
            val logFile = sec.kv["logFile"]?.let { if (it.startsWith("none")) "none" else it } ?: "none"
            val src = sec.kv["source"] ?: "-"
            val lines = compactLogLines(sec.raw, LOG_LINES)
            // 没开 HUR_Log 文件捕获时，下方仍有 journal（无条件记录）的行：标清来源，别写「log: none」自相矛盾。
            val label = if (logFile == "none" && lines.isNotEmpty()) src else logFile
            out.append("log: ").append(label).append(" | src=").append(src).append('\n')
            for (l in lines) out.append(l).append('\n')
        }

        section("SDK journal lines (init 现场)")?.let { sec ->
            val lines = compactLogLines(sec.raw, SDK_LINES)
            if (lines.isNotEmpty()) {
                out.append("sdk:\n")
                for (l in lines) out.append(l).append('\n')
            }
        }

        // —— CarPlay / HiCar 等分页：会话状态 → session:，最近日志 → log: ——
        for (sec in sections) {
            if (sec.title in KNOWN_SECTIONS) continue
            if (sec.title.contains("最近日志")) {
                val src = sec.kv["source"] ?: "-"
                val lines = compactLogLines(sec.raw, PROTOCOL_LOG_LINES)
                if (lines.isEmpty()) {
                    out.append("log: none | src=").append(src).append('\n')
                } else {
                    out.append("log: src=").append(src).append('\n')
                    for (l in lines) out.append(l).append('\n')
                }
                continue
            }
            if (sec.kv.isNotEmpty()) {
                val name = if (sec.title.contains("会话")) "session" else "section"
                out.append(name).append(": ")
                    .append(sec.kv.entries.joinToString(" | ") { "${it.key}=${it.value}" })
                    .append('\n')
            }
            val lines = compactLogLines(sec.raw, LOG_LINES)
            if (lines.isNotEmpty()) {
                if (sec.kv.isEmpty()) out.append("log: ").append(sec.title).append('\n')
                for (l in lines) out.append(l).append('\n')
            }
        }

        return out.toString()
    }

    /** 去掉值里的括号说明（如 `ALLOWED (API>=23)` → `ALLOWED`）：固定格式里只留结论。 */
    private fun stripParen(value: String): String = value.replace(PAREN_RE, "")

    /** `libovmsink.so(ELF64)` → `libovmsink:64`，只留库名与位数。 */
    private fun shortLibs(value: String): String =
        value.replace(LIB_RE, ":$1").replace(".so(?)", ":?")

    /** 崩溃原文 → 异常行 + 最多 [CRASH_FRAMES] 帧 + 省略计数（文件头部的 time/device/version 全丢）。 */
    private fun compactCrash(raw: List<String>): List<String> {
        val start = raw.indexOfFirst { it.contains("--- stack trace ---") }
        val body = if (start >= 0) raw.subList(start + 1, raw.size) else raw
        val result = ArrayList<String>()
        var exceptionKept = false
        var frames = 0
        var skipped = 0
        for (line in body) {
            val l = line.trim()
            if (l.isEmpty() || l.startsWith("... (")) continue
            if (l.startsWith("at ")) {
                if (frames < CRASH_FRAMES) {
                    result.add(l)
                    frames++
                } else skipped++
            } else if (!exceptionKept) {
                result.add(l)
                exceptionKept = true
            } else skipped++
        }
        if (skipped > 0) result.add("... +$skipped more")
        return result
    }

    /**
     * 日志去重：同一句日志（忽略时间/级别/pid）只留最后一次出现，后面标 `xN`；
     * 按最后出现顺序取末尾 [limit] 条，保持时间线。输出行已带两空格缩进。
     */
    private fun compactLogLines(raw: List<String>, limit: Int): List<String> {
        if (raw.isEmpty()) return emptyList()
        val map = LinkedHashMap<String, LogEntry>()
        for (rawLine in raw) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("... (")) continue
            val m = LOG_RE.find(line)
            if (m != null) {
                val prefix = m.groupValues[1] + " " + m.groupValues[2]
                val rest = m.groupValues[3]
                val existing = map.remove(rest)
                if (existing != null) {
                    existing.prefix = prefix
                    existing.count += 1
                    map[rest] = existing
                } else {
                    map[rest] = LogEntry(prefix, rest, 1)
                }
            } else {
                val existing = map.remove(line)
                if (existing != null) {
                    existing.count += 1
                    map[line] = existing
                } else {
                    map[line] = LogEntry("", line, 1)
                }
            }
        }
        val all = map.values.toList()
        val tail = if (all.size > limit) all.subList(all.size - limit, all.size) else all
        return tail.map { e ->
            val head = if (e.prefix.isEmpty()) "  " else "  ${e.prefix} "
            head + e.rest + if (e.count > 1) " x${e.count}" else ""
        }
    }
}
