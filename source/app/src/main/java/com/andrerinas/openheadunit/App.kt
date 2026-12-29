package com.andrerinas.openheadunit

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.multidex.MultiDex
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppThemeManager
import com.andrerinas.openheadunit.utils.Settings
import com.qplay.app.update.UpdateChecker
import android.os.SystemClock
import java.io.File

class App : com.qplay.hicar.HiCarApp() {

    private val component: AppComponent by lazy {
        AppComponent(this)
    }

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        MultiDex.install(this)
        // 4.4 无 adb 自诊断（0.9.1 临时）：每步写标记到 /sdcard/QPlayBoot/，
        // 文件管理器看最后走到哪步就死。诊断完移除。
        runCatching {
            java.io.File("/sdcard/QPlayBoot").mkdirs()
            java.io.File("/sdcard/QPlayBoot/0-multidex.txt").writeText("ok")
        }
        // 崩溃收集器尽量早装：覆盖整个 Application 初始化期的 Java 崩溃，
        // 让 4.4「打开就闪退」也能弹出可截图的报告页（dex/原生层死亡仍接不住，靠标记漏斗）。
        runCatching { com.qplay.app.CrashCollector.install(this) }
    }

    override fun onCreate() {
        // 必须早于 HiCarApp.onCreate() 的 prefs 读写：新安装判定依赖 settings prefs 尚为空。
        // 全新安装显式落 CarLink USB 有线；老用户升级不静默切档。
        if (!com.qplay.app.CrashCollector.isCrashReportProcess(this) && isUserUnlocked()) {
            Settings(this).seedFreshInstallDefaults()
        }
        super.onCreate()
        bootMark("1-app-oncreate")
        instance = this

        // 0.3.8：崩溃报告页跑在 :crash 独立进程。该进程只加载 Application 类，
        // 绝不执行任何业务初始化，否则报告页自己也会被同一处崩溃拖死。
        if (com.qplay.app.CrashCollector.isCrashReportProcess(this)) return

        // 0.3.7：崩溃兜底。必须在任何可能抛异常的启动代码之前装好，
        // 这样老车机「打开就闪退」时堆栈能落盘（外部 files/crash/），事后可取。
        com.qplay.app.CrashCollector.install(this)
        bootMark("2-crashcollector")

        // 0.3.8：连续崩溃（60s 内 >=2 次）→ 安全模式。
        // 跳过所有「非启动必需」的初始化，保证 App 至少能打开、能截图反馈。
        safeMode = com.qplay.app.CrashCollector.shouldEnterSafeMode(this)
        if (safeMode) {
            android.util.Log.w("QPlay", "连续崩溃 -> 安全模式：跳过非必需初始化")
        }

        // Enable vector drawable support on older Android versions
        AppCompatDelegate.setCompatVectorFromResourcesEnabled(true)

        // Root support
        try {
            component.suExecutor.register()
        } catch (t: Throwable) {
            AppLog.w("Root 注册异常（忽略，不影响启动）: $t")
        }

        if (isUserUnlocked()) {
            val settings = Settings(this) // Create a Settings instance
            AppLog.init(settings, this) // Initialize AppLog with settings for conditional logging
            bootMark("3-settings")

            // Sync auto-start settings to device-protected storage so that
            // BootCompleteReceiver and AutoStartReceiver can read them during
            // locked boot (before user unlock)
            //
            // 0.3.7：createDeviceProtectedStorageContext() 是 API 24 独有的路径（见 Settings.kt），
            // 部分 MTK Android 7.0 ROM 上会抛异常。这 5 项只是「把设置同步到设备保护存储」
            // 的锦上添花，失败不该让整个 app 闪退 —— 逐个隔离，单项失败继续启动。
            // 0.3.8：安全模式下整段跳过（首启崩溃若在这 5 项里，不再重复触发）。
            if (!safeMode) {
                syncSafely("开机自启") { Settings.syncAutoStartOnBootToDeviceStorage(this, settings.autoStartOnBoot) }
                syncSafely("USB 自启") { Settings.syncAutoStartOnUsbToDeviceStorage(this, settings.autoStartOnUsb) }
                syncSafely("Wi-Fi 自启") { Settings.syncAutoStartOnWifiToDeviceStorage(this, settings.autoStartOnWifi) }
                syncSafely("Wi-Fi SSID") { Settings.syncAutoStartWifiSsidToDeviceStorage(this, settings.autoStartWifiSsid) }
                syncSafely("蓝牙白名单") { Settings.syncAutoStartBtMacsToDeviceStorage(this, settings.autoStartBluetoothDeviceMacs) }

                // Apply app theme (runs the live manager when dynamic, or when a saved place
                // can force the app theme even over a static base).
                try {
                    AppThemeManager.reapply(this, settings)
                } catch (t: Throwable) {
                    AppLog.w("主题初始化异常（忽略）: $t")
                }
            }
        } else {
            AppLog.init(null, this) // Initialize with default logging if locked
            AppLog.w("App started in Direct Boot mode (locked). Settings access deferred.")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(defaultChannel, "Headunit Service", NotificationManager.IMPORTANCE_LOW)
            serviceChannel.description = "Persistent service notification"
            serviceChannel.setShowBadge(false)
            component.notificationManager.createNotificationChannel(serviceChannel)

            val bootChannel = NotificationChannel(bootStartChannel, "Boot Auto-Start", NotificationManager.IMPORTANCE_HIGH)
            bootChannel.description = "Shown once after boot to open the app"
            bootChannel.setShowBadge(false)
            component.notificationManager.createNotificationChannel(bootChannel)
        }

        // 悬浮球：跟随设置开关，冷启动拉起。延迟一小段避开启动关键路径，
        // 且不进安全模式（首启崩溃时先保证 App 能打开）。
        if (!safeMode && isUserUnlocked()) {
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    if (Settings(this).floatingBallEnabled) {
                        com.qplay.app.floating.FloatingBallService.start(this)
                    }
                } catch (e: Exception) {
                    AppLog.w("悬浮球启动异常（忽略）: ${e.message}")
                }
            }, 1_500L)
        }

        // Register the main broadcast receiver safely for Android 14+ using ContextCompat
        try {
            ContextCompat.registerReceiver(this, AapBroadcastReceiver(), AapBroadcastReceiver.filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (t: Throwable) {
            AppLog.w("广播注册异常（忽略）: $t")
        }

        // 在线更新：冷启动后台延迟检测（避开启动关键路径）。0.7.14 起默认开启：
        // 每天静默检测一次（Gitee 源），发现新版本只亮设置页红点，不弹窗不下载；
        // 检测失败不重试（第二天再试）。总开关 miauto_update_check 置 "0" 才关。
        // 会话中不提示，只在设置页入口留红点（com.qplay.app.update）。
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                UpdateChecker.maybeAutoCheck(this)
            } catch (e: Exception) {
                AppLog.w("更新检测：冷启动调度异常 ${e.javaClass.simpleName}: ${e.message}")
            }
        }, UPDATE_COLD_START_DELAY_MS)

        // 稳定存活 5 秒视为启动成功，清掉连续崩溃计数；再崩按新的 1 次算。
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                com.qplay.app.CrashCollector.clearCrashCount(this)
            } catch (ignored: Throwable) {
            }
        }, 5_000L)
    }

    /** 单项同步失败不影响启动；异常写 AppLog，同时落盘崩溃报告由 CrashCollector 兜底。 */
    /** 4.4 无 adb 自诊断（0.9.1 临时）：启动漏斗标记。诊断完移除。 */
    private fun bootMark(step: String) {
        runCatching {
            java.io.File("/sdcard/QPlayBoot").mkdirs()
            java.io.File("/sdcard/QPlayBoot/$step.txt").writeText("ok")
        }
    }

    private fun syncSafely(label: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            AppLog.w("设备保护存储同步[$label]失败（忽略）: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun isUserUnlocked(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val userManager = getSystemService(Context.USER_SERVICE) as UserManager
                userManager.isUserUnlocked
            } else {
                true
            }
        } catch (t: Throwable) {
            // 部分老 ROM 上 USER_SERVICE / isUserUnlocked 会抛异常；按「已解锁」继续，
            // 设置读写走普通 prefs，功能降级但不闪退。
            AppLog.w("isUserUnlocked 异常（按已解锁处理）: $t")
            true
        }
    }

    companion object {
        const val defaultChannel = "headunit_service_v2"
        const val bootStartChannel = "headunit_boot_start"

        /** 冷启动更新检测延迟：避开启动关键路径（方案 §5.7）。 */
        private const val UPDATE_COLD_START_DELAY_MS = 30_000L

        val appStartTime = SystemClock.elapsedRealtime()
        var appThemeManager: AppThemeManager? = null
        var isPiPActive = false

        @Volatile
        var instance: App? = null
            private set

        /** 连续崩溃后的安全模式；其它组件可据此跳过重初始化。 */
        @Volatile
        var safeMode: Boolean = false


        fun get(context: Context): App {
            return context.applicationContext as App
        }
        fun provide(context: Context): AppComponent {
            return get(context).component
        }
    }
}
