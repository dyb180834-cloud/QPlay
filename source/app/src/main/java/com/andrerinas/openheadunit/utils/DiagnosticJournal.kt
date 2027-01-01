package com.andrerinas.openheadunit.utils

import android.content.Context
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.LinkedBlockingDeque

/** App-owned history survives the very noisy BYD system log buffer. Producers never do disk I/O. */
internal object DiagnosticJournal {
    /**
     * 落盘上限。
     *
     * <p>从 1MB 提到 4MB：并入 SDK 日志（{@code easylog_*}）之后，一次 20 分钟的车程大约产生
     * 1.5–2MB（SdkLogCapture 已按「tag+文本」聚合，且每秒最多 24 行）。1MB 会在车上就把前一半
     * 轮转掉，正好丢掉断连那一刻的上下文。
     */
    private val MAX_FILE_BYTES: Long
        get() = (if (com.andrerinas.openheadunit.BuildConfig.DEBUG) 32L else 4L) * 1024 * 1024

    /**
     * 内存环形缓冲行数。
     *
     * <p>6000 → 12000：同样的理由。报表优先读内存缓冲，读不到才回落文件，所以这个数直接决定
     * 「导出时还能看到多久之前的事」。12000 行约 1.2MB 字符串，低端车机可接受。
     */
    private val MAX_LINES: Int
        get() = if (com.andrerinas.openheadunit.BuildConfig.DEBUG) 100000 else 12000
    private val pending = LinkedBlockingDeque<String>(2048)
    private val recent = ArrayDeque<String>()
    private val diskLock = Any()
    @Volatile private var directory: File? = null

    @Synchronized fun init(context: Context) {
        if (directory != null) return
        val dir = File(context.filesDir, "diagnostics")
        directory = dir
        Thread({
            while (true) {
                val line = try { pending.take() } catch (_: InterruptedException) { return@Thread }
                // Export still has the memory history when storage is full or unavailable.
                runCatching {
                    synchronized(diskLock) {
                        dir.mkdirs()
                        val current = File(dir, "current.log")
                        if (current.length() >= MAX_FILE_BYTES) {
                            val previous = File(dir, "previous.log")
                            previous.delete()
                            if (!current.renameTo(previous)) current.writeText("")
                        }
                        current.appendText(line + "\n", Charsets.UTF_8)
                    }
                }
            }
        }, "DiAuto-diagnostic-journal").apply { isDaemon = true; start() }
    }

    fun record(priority: Int, message: String) {
        if (directory == null) return
        // Keep the timestamp before queueing; avoid retaining credentials/payloads even on disk.
        val timestamp = System.currentTimeMillis()
        message.lineSequence().take(40).forEach { raw ->
            val safe = DiagnosticReportRedactor.redact(raw, "", "") ?: return@forEach
            val line = "$timestamp [$priority] $safe"
            synchronized(recent) {
                if (recent.size == MAX_LINES) recent.removeFirst()
                recent.addLast(line)
            }
            if (!pending.offer(line)) { pending.poll(); pending.offer(line) }
        }
    }

    /** Called on the export worker, never the UI thread. Include queued lines without a flush wait. */
    fun snapshot(): List<String> {
        val stored = synchronized(diskLock) {
            directory?.let { dir ->
                listOf("previous.log", "current.log").flatMap { name ->
                    runCatching { File(dir, name).readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                }
            }.orEmpty()
        }
        val memory = synchronized(recent) { recent.toList() }
        return (stored + memory).distinct().takeLast(MAX_LINES)
    }

    /**
     * 只取内存环形缓冲：不碰磁盘，UI 线程直接调也安全。
     *
     * <p>设备信息导出（0.7.11）用这个拿「最近连接会话」——[DiagnosticReport] 走的
     * [snapshot] 会把两个 4MB 落盘文件整个 readLines，放在设备信息页会卡 UI。
     */
    fun recentSnapshot(): List<String> = synchronized(recent) { recent.toList() }

    /** 轻量导出用：journal 当前落盘文件（可能不存在），读不读、读多少由调用方决定。 */
    fun currentDiskFile(): File? = directory?.let { File(it, "current.log") }
}
