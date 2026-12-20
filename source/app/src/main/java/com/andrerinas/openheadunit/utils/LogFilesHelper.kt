package com.andrerinas.openheadunit.utils

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogFilesHelper {

    const val LOG_FILE_PREFIX = "HUR_Log_"
    const val LOG_FILE_SUFFIX = ".txt"
    const val DEFAULT_MAX_LOG_FILES = 5
    const val DEFAULT_MAX_TOTAL_SIZE = 20L * 1024 * 1024 // 20 MB
    /** 单个日志文件上限：超过就切新文件，防止一个会话写太大。 */
    const val MAX_SINGLE_FILE_SIZE = 10L * 1024 * 1024 // 10 MB

    fun resolveLogDirectory(
        context: Context,
        settings: Settings? = null,
        allowInternalFallback: Boolean = true
    ): File? {
        val location = settings?.logLocation ?: try {
            Settings(context).logLocation
        } catch (_: Exception) {
            Settings.LogLocation.DEFAULT
        }

        if (location == Settings.LogLocation.DOWNLOADS) {
            val downloadsDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: @Suppress("DEPRECATION") Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            } else {
                @Suppress("DEPRECATION")
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            }

            if (downloadsDir != null) {
                val openHeadunitDir = File(downloadsDir, "OpenHeadunitLogs")
                if (isUsableDirectory(openHeadunitDir)) {
                    return openHeadunitDir
                }
                if (isUsableDirectory(downloadsDir)) {
                    return downloadsDir
                }
            }
            // Android 9 and older with the WRITE_EXTERNAL_STORAGE runtime grant refused: the public
            // Download folder exists and reports itself writable, but every write is rejected by the
            // FUSE layer. Fall through to the app's own external directory instead of handing back a
            // path the export cannot actually use.
        }
        return context.getExternalFilesDir(null) ?: if (allowInternalFallback) context.filesDir else null
    }

    /**
     * True when [dir] exists (or can be created) and a probe file can actually be written into it.
     *
     * `File.canWrite()` is not enough here: on Android 9 and older the public Download folder is
     * world-visible and reports writable even without this app's WRITE_EXTERNAL_STORAGE grant — the
     * write is refused further down, not by the file attributes.
     */
    private fun isUsableDirectory(dir: File): Boolean = try {
        if (!dir.exists() && !dir.mkdirs()) {
            false
        } else {
            val probe = File(dir, ".write_probe")
            probe.writeText("")
            probe.delete()
            true
        }
    } catch (_: Exception) {
        false
    }

    fun rotateLogs(
        logDir: File,
        prefix: String = LOG_FILE_PREFIX,
        maxFiles: Int = DEFAULT_MAX_LOG_FILES,
        maxTotalSizeBytes: Long = DEFAULT_MAX_TOTAL_SIZE
    ) {
        val files = logDir.listFiles { _, name -> name.startsWith(prefix) }
            ?.sortedBy { it.lastModified() }
            ?.toMutableList() ?: return

        while (files.size >= maxFiles) {
            files.removeAt(0).delete()
        }

        var totalSize = files.sumOf { it.length() }
        while (totalSize > maxTotalSizeBytes && files.isNotEmpty()) {
            val oldest = files.removeAt(0)
            totalSize -= oldest.length()
            oldest.delete()
        }
    }

    fun createTimestampedLogFile(logDir: File, prefix: String = LOG_FILE_PREFIX): File {
        ensureDirectory(logDir)

        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        var candidate = File(logDir, "$prefix$timeStamp$LOG_FILE_SUFFIX")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(logDir, "${prefix}${timeStamp}_$suffix$LOG_FILE_SUFFIX")
            suffix++
        }
        return candidate
    }

    fun ensureDirectory(logDir: File) {
        if (!logDir.exists()) logDir.mkdirs()
    }
}

