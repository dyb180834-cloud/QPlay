package com.qplay.app

import android.os.Build
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 按互联协议分开保存的「本进程最近日志」环形缓冲（2026-12-24 用户要求）。
 *
 * <p>诊断页按协议分页（CarLink / CarPlay / HiCar），每页直接显示该协议最近的日志——
 * 用户描述「21:40 突然没声音、HiCar 卡死」这类问题时，开发者看这一页就够，
 * 不用再让车主开 adb 抓 logcat。
 *
 * <p>两条来源，互为保险（车机 ROM 对 logcat 的权限差别很大）：
 * 1. **logcat 子进程**（`logcat -v threadtime --pid=<本进程>`）：普通应用只能读到自己的日志，
 *    正好覆盖 CarLink / CarPlay / CarLife 这些直接走 `android.util.Log` 的部分。
 *    API < 24 没有 `--pid` 选项，改为读全量、按行内的 pid 过滤（与 openhc 的做法一致）。
 * 2. **openhc 的 [io.github.gcbond.openhc.platform.log.Log.sink]**：HiCar 的日志全部走它，
 *    从源头接一路，就算 logcat 读不出来也照样能看。这条路上不重复记 logcat 里同 tag 的行。
 *
 * <p>只保留内存（每协议上限 release 2000 / debug 20000 行），不落盘：这是「刚出问题，马上去看」用的；
 * 要留证/长历史的仍然走原来的日志文件（DiagnosticJournal / HUR_Log）。
 */
object ProtocolLog {

    enum class Proto { CARLINK, CARPLAY, HICAR, CARLIFE, OTHER }

    private val maxLines: Int
        get() = if (com.andrerinas.openheadunit.BuildConfig.DEBUG) 20000 else 2000

    /** 单行最多留多少字符：车机日志里偶有整段 dump，截断避免把内存吃满。 */
    private val maxLineChars: Int
        get() = if (com.andrerinas.openheadunit.BuildConfig.DEBUG) 2000 else 400

    private val buffers: MutableMap<Proto, ArrayDeque<String>> = HashMap<Proto, ArrayDeque<String>>().also { map ->
        Proto.entries.forEach { p -> map[p] = ArrayDeque() }
    }
    private val lock = Any()

    @Volatile
    private var started = false

    /** logcat 子进程是否还在读（诊断页可以把它显示出来，区分「没日志」和「读不出来」）。 */
    @Volatile
    var logcatReading: Boolean = false
        private set

    /** 应用启动时调一次；再调不做什么。 */
    @JvmStatic
    fun start() {
        if (started) return
        synchronized(lock) {
            if (started) return
            started = true
        }
        hookOpenHcSink()
        spawnLogcat()
    }

    /** 某协议最近的日志（旧→新）。[limit] 取最后多少行。 */
    @JvmStatic
    fun snapshot(proto: Proto, limit: Int): List<String> = synchronized(lock) {
        val q = buffers[proto] ?: return emptyList()
        val n = minOf(limit, q.size)
        if (n <= 0) return emptyList()
        q.toList().subList(q.size - n, q.size)
    }

    // ---------------- 内部 ----------------

    /**
     * 把 HiCar 的日志从 openhc 的 Log 源头接过来。
     *
     * <p>[io.github.gcbond.openhc.platform.log.Log.sink] 在打日志的线程上同步调用，
     * 这里只做入环（不碰文件、不加锁以外的事），满足它「要很快返回」的约定。
     */
    private fun hookOpenHcSink() {
        try {
            io.github.gcbond.openhc.platform.log.Log.sink =
                io.github.gcbond.openhc.platform.log.Log.Sink { priority, tag, message, _ ->
                    val level = when (priority) {
                        android.util.Log.VERBOSE -> "V"
                        android.util.Log.DEBUG -> "D"
                        android.util.Log.INFO -> "I"
                        android.util.Log.WARN -> "W"
                        android.util.Log.ERROR -> "E"
                        else -> "?"
                    }
                    record(tag, level, message)
                }
        } catch (t: Throwable) {
            // 接不上就只靠 logcat 这一路。
        }
    }

    /**
     * 起一个 logcat 子进程只读本进程日志。
     *
     * <p>读失败（老 ROM 不让读）就停在这一路，不反复重启：openhc 的 sink 已经覆盖 HiCar，
     * 别的协议在 logcat 读不出来时就没有日志，页面上会如实显示「logcat 读数不可用」。
     */
    private fun spawnLogcat() {
        Thread({
            try {
                val cmd = mutableListOf("logcat", "-v", "threadtime")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    cmd += "--pid=${android.os.Process.myPid()}"
                }
                cmd += "*:V"
                val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
                logcatReading = true
                try {
                    BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            handleLogcatLine(line)
                        }
                    }
                } finally {
                    process.destroy()
                }
            } catch (t: Throwable) {
                // 读不到日志不影响功能，只影响诊断页的完整性。
            } finally {
                logcatReading = false
            }
        }, "ProtocolLog-logcat").apply { isDaemon = true }.start()
    }

    /** threadtime 行格式：`12-24 21:40:01.123  1234  5678 I Tag: msg`。 */
    private val logcatLine = Regex(
        "^\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\s+(\\d+)\\s+(\\d+)\\s+([VDIWEFA])\\s+(.*?):\\s(.*)$"
    )

    private fun handleLogcatLine(line: String) {
        val m = logcatLine.matchEntire(line) ?: return
        // API>=24 用了 --pid，仍复核一次；API<24 只能靠这一行过滤。
        if (m.groupValues[1].toIntOrNull() != android.os.Process.myPid()) return
        val level = m.groupValues[3]
        val tag = m.groupValues[4].trim()
        val message = m.groupValues[5]
        // openhc 的日志已经由 sink 从源头接过来了，这里跳过同 tag 的行，免得 HiCar 页里每行两遍。
        if (tag.startsWith("OpenHC")) return
        record(tag, level, message)
    }

    private fun record(tag: String, level: String, message: String) {
        val proto = classify(tag, message)
        if (proto == Proto.OTHER) return
        val time = try {
            SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        } catch (t: Throwable) {
            "--:--:--"
        }
        val text = "$time [$level] $tag: " + message.replace('\n', ' ').take(maxLineChars)
        synchronized(lock) {
            val q = buffers[proto] ?: return
            q.addLast(text)
            while (q.size > maxLines) q.removeFirst()
        }
    }

    /**
     * 按 tag（必要时按正文里的协议关键字）判断属于哪个协议页。
     *
     * <p>QPlay 自己的日志用 AppLog，tag 不固定，所以正文里的「ICCOA / HiCar / CarPlay」也算线索。
     */
    private fun classify(tag: String, message: String): Proto = when {
        tag.startsWith("OpenHC") -> Proto.HICAR
        tag.startsWith("CarPlay") || tag.startsWith("AirPlay") || tag.startsWith("MFi") ||
            tag.startsWith("iAP") || tag.contains("xcertplay", ignoreCase = true) -> Proto.CARPLAY
        tag.startsWith("CarLife") || tag.contains("carlife", ignoreCase = true) ||
            message.contains("CarLife", ignoreCase = true) -> Proto.CARLIFE
        tag.startsWith("ICCOA") || tag.startsWith("UCar") || tag.startsWith("easylog") ||
            tag.startsWith("OPENHU") || tag.startsWith("QPlay") || tag.startsWith("DiAuto") ||
            message.contains("ICCOA") || message.contains("CarLink") -> Proto.CARLINK
        message.contains("HiCar", ignoreCase = true) -> Proto.HICAR
        message.contains("CarPlay", ignoreCase = true) -> Proto.CARPLAY
        else -> Proto.OTHER
    }
}
