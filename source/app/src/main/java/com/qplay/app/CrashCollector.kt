package com.qplay.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 兜底崩溃收集。
 *
 * <p>0.3.8 起：崩溃时不再只是「把文件写到外部目录等用户来取」（车机闪退场景下用户
 * 进不了 App、也不会 adb，等于死胡同），而是直接拉起独立进程 {@link CrashReportActivity}
 * 把异常摘要显示在屏幕上 —— 用户截图即可反馈，无需文件管理器/ADB。
 *
 * <p>写入位置（按优先级）：
 * <ol>
 *   <li>{@code getExternalFilesDir(null)/crash/} —— 免权限；</li>
 *   <li>内部 {@code filesDir/crash/} —— 外部存储不可用时兜底。</li>
 * </ol>
 * 最多保留 {@link #MAX_FILES} 份。
 */
object CrashCollector {

    private const val TAG = "QPlayCrash"
    private const val DIR = "crash"
    private const val PREFIX = "crash-"
    private const val MAX_FILES = 5

    private const val PREFS = "miauto_crash_state"
    private const val K_COUNT = "count"
    private const val K_LAST = "last_ts"
    const val EXTRA_REPORT = "crash_report_path"

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            val app = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                var report: File? = null
                try {
                    report = write(app, thread, throwable)
                } catch (t: Throwable) {
                    Log.e(TAG, "write crash log failed: $t")
                }
                try {
                    bumpCrashCount(app)
                } catch (t: Throwable) {
                    Log.e(TAG, "bump crash count failed: $t")
                }
                // 关键：报告页在 :crash 独立进程，原进程被系统杀掉后它仍存活。
                if (report != null) {
                    try {
                        val i = Intent(app, CrashReportActivity::class.java)
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        i.putExtra(EXTRA_REPORT, report.absolutePath)
                        app.startActivity(i)
                    } catch (t: Throwable) {
                        Log.e(TAG, "start crash report activity failed: $t")
                    }
                }
                if (previous != null) {
                    try {
                        previous.uncaughtException(thread, throwable)
                    } catch (ignored: Throwable) {
                        forceKill()
                    }
                } else {
                    forceKill()
                }
            }
        }
    }

    private fun forceKill() {
        android.os.Process.killProcess(android.os.Process.myPid())
        kotlin.system.exitProcess(10)
    }

    fun crashDir(context: Context): File {
        val external = try {
            context.getExternalFilesDir(null)
        } catch (t: Throwable) {
            null
        }
        return File(external ?: context.filesDir, DIR)
    }

    private fun write(context: Context, thread: Thread, throwable: Throwable): File? {
        val now = Date()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
        val dir = crashDir(context)
        if (!dir.exists() && !dir.mkdirs()) return null

        val sw = StringWriter()
        PrintWriter(sw).use { throwable.printStackTrace(it) }

        val sb = StringBuilder()
        sb.append("QPlay crash report\n")
        sb.append("time      : ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(now)).append('\n')
        sb.append("device    : ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        sb.append("android   : ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("abi       : ").append(AbiCompat.abis().joinToString(",")).append('\n')
        sb.append("process64 : ").append(if (Build.VERSION.SDK_INT >= 23) android.os.Process.is64Bit() else false).append('\n')
        sb.append("thread    : ").append(thread.name).append('\n')
        val version = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.versionCode})"
        } catch (t: Throwable) {
            "unknown"
        }
        sb.append("app       : com.qplay.app\n")
        sb.append("version   : ").append(version).append('\n')
        sb.append("\n--- stack trace ---\n")
        sb.append(sw.toString())

        val file = File(dir, "$PREFIX$stamp.txt")
        file.writeText(sb.toString(), Charsets.UTF_8)
        Log.e(TAG, "crash saved to ${file.absolutePath}", throwable)
        prune(dir)
        return file
    }

    private fun prune(dir: File) {
        val files = dir.listFiles { f -> f.name.startsWith(PREFIX) && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (files.size > MAX_FILES) {
            files.drop(MAX_FILES).forEach { it.delete() }
        }
    }

    private fun bumpCrashCount(context: Context) {
        val p = crashPrefs(context) ?: return
        val last = p.getLong(K_LAST, 0L)
        val now = System.currentTimeMillis()
        val n = if (now - last < 60_000L) p.getInt(K_COUNT, 0) + 1 else 1
        p.edit().putInt(K_COUNT, n).putLong(K_LAST, now).commit()
    }

    /**
     * 凭据加密存储在用户解锁前不可用（车机重启后 Launcher 自动拉起本 App 就会撞上：
     * 2026-12-04 实机 java.lang.IllegalStateException: SharedPreferences in credential
     * encrypted storage are not available until after user is unlocked，直接把启动搞崩）。
     * 解锁前拿不到计数就按「未连续崩溃」处理，绝不因计数存储本身炸掉启动。
     */
    private fun crashPrefs(context: Context): android.content.SharedPreferences? =
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        } catch (_: IllegalStateException) {
            null
        }

    /** 连续崩溃（60 秒内 >=2 次）后返回 true，供 App.onCreate 走安全模式。 */
    fun shouldEnterSafeMode(context: Context): Boolean {
        val p = crashPrefs(context) ?: return false
        val now = System.currentTimeMillis()
        if (now - p.getLong(K_LAST, 0L) > 10 * 60_000L) return false
        return p.getInt(K_COUNT, 0) >= 2
    }

    /** 稳定启动 5 秒后清计数；之后崩溃仍按 1 次算。 */
    fun clearCrashCount(context: Context) {
        val p = crashPrefs(context) ?: return
        p.edit().putInt(K_COUNT, 0).putLong(K_LAST, 0L).apply()
    }

    /** 崩溃报告进程名判定：报告页在 :crash 进程，App.onCreate 必须跳过全部初始化。 */
    fun isCrashReportProcess(context: Context): Boolean {
        val name = try {
            if (Build.VERSION.SDK_INT >= 28) {
                Application.getProcessName()
            } else {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val pid = android.os.Process.myPid()
                am.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName
                    ?: context.packageName
            }
        } catch (t: Throwable) {
            context.packageName
        }
        return name != context.packageName
    }
}
