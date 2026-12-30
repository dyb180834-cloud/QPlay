package com.qplay.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * 崩溃报告页 —— 跑在 :crash 独立进程。
 *
 * 车机「打开就闪退」时用户进不了 App、也不会 adb；本页把崩溃堆栈直接显示在屏幕上，
 * 用户点「复制日志」发到 QQ 群即可反馈（2026-12-29 起只接受日志，不接受截图）。
 * 纯代码构建 UI，不依赖任何 XML 资源/主题，避免二次崩溃。
 */
class CrashReportActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(0x18, 0x18, 0x1c))
            setPadding(32, 40, 32, 32)
        }

        val title = TextView(this).apply {
            text = "QPlay 崩溃报告\n请点「复制日志」发到 QQ 群 1135896563\n（只接受日志，不接受截图）"
            textSize = 22f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }
        root.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val report = loadReport()
        val body = TextView(this).apply {
            text = report
            textSize = 13f
            setTextColor(Color.rgb(0xE8, 0xE8, 0xEA))
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(20, 20, 20, 20)
            setBackgroundColor(Color.rgb(0x22, 0x22, 0x28))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(body, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 0)
        }
        val copy = Button(this).apply {
            text = "复制日志"
            isAllCaps = false
            setOnClickListener {
                try {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("QPlay crash report", body.text))
                    Toast.makeText(this@CrashReportActivity,
                        "已复制，发到 QQ 群 1135896563（不要发截图）", Toast.LENGTH_LONG).show()
                } catch (t: Throwable) {
                    Toast.makeText(this@CrashReportActivity, "复制失败：$t", Toast.LENGTH_LONG).show()
                }
            }
        }
        val restart = Button(this).apply {
            text = "重启 QPlay"
            isAllCaps = false
            setOnClickListener { relaunchApp() }
        }
        val close = Button(this).apply {
            text = "关闭"
            isAllCaps = false
            setOnClickListener { finish() }
        }
        actions.addView(copy, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 12 })
        actions.addView(restart, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 12 })
        actions.addView(close, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
    }

    private fun loadReport(): String {
        val path = intent.getStringExtra(CrashCollector.EXTRA_REPORT)
        val file = if (!path.isNullOrBlank()) File(path) else latestReport()
        val text = try {
            if (file != null && file.exists()) file.readText(Charsets.UTF_8) else "（未找到崩溃报告文件）"
        } catch (t: Throwable) {
            "读取报告失败: $t"
        }
        // 车机屏幕小，压掉冗余空行；堆栈保留完整。
        val markers = try {
            val dir = File("/sdcard/QPlayBoot")
            val names = dir.listFiles()?.map { it.name }?.sorted() ?: emptyList()
            if (names.isEmpty()) "\n[启动标记] 无（死在 Application 之前：dex/原生层）"
            else "\n[启动标记] " + names.joinToString(", ")
        } catch (t: Throwable) { "" }
        return text.replace("\n\n\n", "\n\n") + markers
    }

    private fun latestReport(): File? =
        CrashCollector.crashDir(this)
            .listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            ?.firstOrNull()

    private fun relaunchApp() {
        try {
            val i = packageManager.getLaunchIntentForPackage(packageName)
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                startActivity(i)
            }
        } catch (t: Throwable) {
            // 起不来就留在报告页，用户可复制日志反馈
        }
        CrashCollector.clearCrashCount(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 不返回到已崩溃的主进程任务栈
        finish()
    }
}
