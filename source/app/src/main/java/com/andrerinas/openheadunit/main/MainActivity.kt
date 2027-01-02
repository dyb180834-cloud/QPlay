package com.andrerinas.openheadunit.main

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.icoca.IcocaProjectionActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppPermissions
import android.content.res.Configuration
import com.andrerinas.openheadunit.utils.ScreenOrientationLock
import com.andrerinas.openheadunit.utils.Settings
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.LocaleHelper
import com.andrerinas.openheadunit.utils.OwnScreenStart
import com.andrerinas.openheadunit.utils.UiAutoScale
import com.andrerinas.openheadunit.utils.ProjectionMode
import com.andrerinas.openheadunit.utils.SystemUI
import com.bumptech.glide.Glide
import com.qplay.app.DeviceDisplay
import com.qplay.app.ScreenSizePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : BaseActivity() {

    private var lastBackPressTime: Long = 0
    var keyListener: KeyListener? = null

    private var isFinishReceiverRegistered = false
    private var isRecreateReceiverRegistered = false


    private var autoConnectWatchdog: Job? = null
    private var autoConnectKenBurnsAnim: ObjectAnimator? = null
    // HOME 手势过渡由车机合成器绘制；onPause 暂停这两项持续渲染，onResume 恢复。
    private var autoConnectAnimPaused = false
    private var autoConnectVideoSuspended = false

    /**
     * 热点闸的界面部分（判定在 `IcocaBridge.canAdvertise`，每次广播前都会跑）。
     * 这里只负责把「被拦下」翻译成一次引导，避免 MainActivity 继续膨胀。
     */
    private val hotspotPrompt by lazy {
        // 「仍然继续」= 用户明确要求现在就连：跳过热点检查并**起链**（不是只改状态）。
        HotspotAdvertisePrompt(this, App.provide(this).icocaBridge) { startLinkFromReady() }
    }

    /**
     * Visual mode for an in-progress auto-connect attempt. PILL is a small,
     * non-blocking status indicator at the top of the home screen used for
     * fully automatic background attempts so the home buttons stay tappable.
     * OVERLAY is the full-screen custom loading screen used for connections
     * the user explicitly triggered with a button.
     */
    enum class ConnectionUiMode { PILL, OVERLAY }

    private val finishReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            if (intent.action == "com.andrerinas.openheadunit.ACTION_FINISH_ACTIVITIES") {
                AppLog.i("MainActivity: Received finish request. Closing.")
                finishAffinity()
            }
        }
    }

    private val recreateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_RECREATE_MAIN) {
                AppLog.i("MainActivity: Received recreate request. Recreating.")
                try {
                    recreate()
                } catch (e: Exception) {
                    AppLog.e("MainActivity: Failed to recreate activity", e)
                }
            }
        }
    }

    interface KeyListener {
        fun onKeyEvent(event: KeyEvent?): Boolean
    }

    override fun attachBaseContext(newBase: Context) {
        // 2026-12-05：整体 UI 随屏幕自动缩放（手机小屏自动缩小，车机大屏原样），
        // 用户手动缩放百分比在其上乘。设置页与首页同属本 Activity，一并生效。
        val settings = Settings(newBase)
        val wrapped = LocaleHelper.wrapContext(newBase)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            super.attachBaseContext(UiAutoScale.wrapContext(wrapped, settings.uiScaleHomePercent))
        } else {
            super.attachBaseContext(wrapped)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 4.4 无 adb 自诊断（0.9.1 临时）：Activity 已创建。诊断完移除。
        runCatching {
            java.io.File("/sdcard/DPcarBoot").mkdirs()
            java.io.File("/sdcard/DPcarBoot/4-activity.txt").writeText("ok")
        }
        com.andrerinas.openheadunit.hud.BydNavigationOutputs.onAppOpened(applicationContext)

        logLaunchSource()
        clearBootLoopGuardIfOpenedByHand()

        setTheme(R.style.AppTheme)

        // 首页「旋转显示」的持久化落点（2026-12-03）：必须在 setContentView 之前上锁，
        // 否则先在竖屏量一遍、再转一次，会看到明显的重排闪烁。
        ScreenOrientationLock.apply(this)

        val mainSettings = Settings(this)
        val isNightActive = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (mainSettings.appTheme == Settings.AppTheme.EXTREME_DARK ||
            (mainSettings.useExtremeDarkMode && isNightActive)) {
            theme.applyStyle(R.style.ThemeOverlay_ExtremeDark, true)
        } else if (mainSettings.useGradientBackground) {
            theme.applyStyle(R.style.ThemeOverlay_GradientBackground, true)
        }
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        // 插线拉起 = 用户在系统 USB 框里同意过用本应用打开手机（「默认使用」路径）：HiCar 有线据此
        // 在授权前先等系统自动授权（见 UsbAutoConnectPolicy 的 800ms 宽限），免掉多余的授权框。
        markUsbAttachAccepted(intent)

        // 插线自动拉起（0.7.17）：过滤器别名默认启用后，任何匹配类别的 USB 设备都会把本页拉起。
        // 拉起后的去向按档位分流，不再一律跳 HiCar —— CarLink 有线档被拉起时首页自己就在
        // 「等待插入数据线」，SDK 认线接管；只有 HiCar 档才进 HiCar 页面。忽略列表里的设备
        // （设置 → 自动连接 → USB 拉起忽略列表）不跳转、不打扰。
        if (intent?.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED &&
            Settings(this).listenForUsbDevices) {
            val attached = if (android.os.Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE,
                    android.hardware.usb.UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<android.hardware.usb.UsbDevice>(android.hardware.usb.UsbManager.EXTRA_DEVICE)
            }
            val vidPid = attached?.let {
                String.format(java.util.Locale.US, "%04x:%04x", it.vendorId, it.productId)
            } ?: "?"
            when {
                attached != null && mainSettings.isUsbDeviceIgnored(attached.vendorId, attached.productId) ->
                    com.andrerinas.openheadunit.utils.AppLog.i(
                        "ICCOA: USB 设备 $vidPid 在忽略列表 → 不跳转，留在首页")
                com.qplay.hicar.WirelessPreferences(this).homeHiCarTab -> {
                    com.andrerinas.openheadunit.utils.AppLog.i(
                        "ICCOA: 检测到 USB 设备接入（$vidPid，HiCar 档）→ 进入 HiCar 页面")
                    runCatching { startActivity(Intent(this, com.qplay.hicar.HiCarActivity::class.java)) }
                        .onFailure { com.andrerinas.openheadunit.utils.AppLog.w("ICCOA: 进入 HiCar 页面失败（${it.message}）") }
                }
                else ->
                    com.andrerinas.openheadunit.utils.AppLog.i(
                        "ICCOA: USB 设备接入（$vidPid）→ 当前非 HiCar 档，留在首页（有线待机自行接管）")
            }
        }

        val appSettings = Settings(this)

        // Sync UsbAttachedActivity component state with the listen for USB devices setting.
        // This covers first install, app updates (manifest may reset component state),
        // and ensures the USB system modal only appears when the user has opted in to listen for ALL USB devices.
        lifecycleScope.launch(Dispatchers.IO) {
            Settings.setUsbAttachedActivityEnabled(applicationContext, appSettings.listenForUsbDevices)
        }

        // Start main service immediately to handle connections and wireless server
        val serviceIntent = Intent(this, AapService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)

        // 热点闸把广播拦下来时把界面叫起来（引导弹窗只在这里弹，避免与判定逻辑两处维护）。
        // **必须在起链之前订阅**：hotspotBlocked 是 replay=0 的 SharedFlow，SDK 初始化够快时
        // 第一发拦截可能在 onCreate 里就发生，晚订阅一步就永远收不到，用户只看到状态不对、没弹窗。
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                App.provide(this@MainActivity).icocaBridge.hotspotBlocked.collect { state ->
                    hotspotPrompt.show(state)
                }
            }
        }

        // QPlay: bring up the ICCOA CarLink (Xiaomi CarWith) link.
        //
        // 广播前的两道闸：**连接方式 + 车载热点**在 SDK 侧统一判（`IccoaManager` 每次发声前都问
        // `canAdvertise()`，所以首次启动、手动连接、手动刷新、30 秒空转重播、兜底广播一个都漏不
        // 掉）；**蓝牙权限**在这里判 —— 缺权限时 SDK 的 startAdvertise() 静默什么也不做。
        // 被任一道闸挡住后由 onResume 重试（用户从系统设置/权限弹窗回来）。
        ensureIcocaStarted()

        // 模式持久化恢复（2026-12-03）：上次停在 CarLife，就把 SDK 预热起来 —— 只 init，
        // **不自动跳投屏页**（那会盖住首页，用户看不到「打开投屏」按钮和配对信息）。
        // CarPlay 档没有可起的链路（无 MFi 硬件就没有 CarPlay 会话），CarLink 由上面
        // 的 ensureIcocaStarted() 起，所以这里只管 CarLife。
        if (ProjectionMode.current(this) == ProjectionMode.CARLIFE) {
            AppLog.i("CarLife: 恢复上次模式 —— 预热 SDK（不自动打开投屏页）")
            com.andrerinas.openheadunit.carlife.CarLifeManager.init(applicationContext)
        }

        setFullscreen()

        val navHostFragment = supportFragmentManager.findFragmentById(R.id.main_content) as androidx.navigation.fragment.NavHostFragment
        val navController = navHostFragment.navController

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // While the full-screen overlay is up, treat Back as cancel so the
                // user isn't trapped if a manual connection attempt hangs. Pill
                // mode is non-blocking, so Back falls through to its normal
                // navigation behavior there.
                if (autoConnectInProgress && autoConnectMode == ConnectionUiMode.OVERLAY) {
                    cancelAutoConnect()
                    return
                }
                if (navController.navigateUp()) {
                    return
                } else if (System.currentTimeMillis() - lastBackPressTime < 2000) {
                    finish()
                } else {
                    lastBackPressTime = System.currentTimeMillis()
                    Toast.makeText(this@MainActivity, R.string.press_back_again_to_exit, Toast.LENGTH_SHORT).show()
                }
            }
        })

        if (savedInstanceState == null) {
            val elapsedSinceStart = SystemClock.elapsedRealtime() - App.appStartTime
            val targetTotalDuration = 250L
            val actualDelay = (targetTotalDuration - elapsedSinceStart).coerceAtLeast(0L)
            
            showSplashWithDelay(actualDelay)
        } else {
            findViewById<View>(R.id.splash_overlay)?.visibility = View.GONE
        }

        // Runtime permissions are requested by the setup wizard's permissions step on fresh
        // installs; for users who already finished onboarding we request them from checkSetupFlow().
        handleLaunchIntent(intent)

        ContextCompat.registerReceiver(
            this, finishReceiver,
            android.content.IntentFilter("com.andrerinas.openheadunit.ACTION_FINISH_ACTIVITIES"),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isFinishReceiverRegistered = true

        // Register recreate receiver so SettingsFragment can request MainActivity recreate
        ContextCompat.registerReceiver(
            this, recreateReceiver,
            android.content.IntentFilter(ACTION_RECREATE_MAIN),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isRecreateReceiverRegistered = true

        // USB auto-attach is the one auto-connect path that pre-launches MainActivity
        // before any state transition occurs. HomeFragment-driven auto-connects will
        // call beginAutoConnect() directly from their entry points.
        if (savedInstanceState == null &&
            appSettings.listenForUsbDevices &&
            intent?.getStringExtra(EXTRA_LAUNCH_SOURCE) == "USB auto-start") {
            beginAutoConnect("USB auto-start", ConnectionUiMode.PILL)
        }

        // Wire cancel affordances. Pill click and overlay cancel button both
        // route through the same cancellation path.
        findViewById<View>(R.id.auto_connect_pill)?.setOnClickListener {
            cancelAutoConnect()
        }
        findViewById<View>(R.id.auto_connect_loading_cancel)?.setOnClickListener {
            cancelAutoConnect()
        }

        observeConnectionStateForOverlay()
        observeIcocaState()
    }

    /**
     * Reopens the mirror when the app is brought back from the car's home screen mid-session.
     *
     * The mirror is a full-screen activity; leaving it with "Car home" sends the system home intent
     * and keeps the ICCOA session running. Tapping the QPlay icon afterwards has to land on the
     * mirror again — otherwise the driver is dropped on the standby screen even though their phone
     * is still projecting, and the only hint would be a contextual "Open projection" button.
     *
     * Guarded three ways: the session must actually be [IcocaBridge.Phase.Connected], the mirror
     * must not already be in front, and this is only called for a launcher intent (see
     * [handleLaunchIntent]) so backing out of the mirror cannot create a trap.
     */
    private fun reopenProjectionIfSessionLive() {
        val bridge = App.provide(this).icocaBridge
        if (bridge.state.value.phase != IcocaBridge.Phase.Connected) return
        if (IcocaProjectionActivity.isForeground) return
        AppLog.i("MainActivity: launcher tap with a live session — reopening the projection")
        // The mirror is its own task; REORDER_TO_FRONT resumes the existing instance instead of
        // rebuilding it, which is what keeps the picture from starting over on black.
        OwnScreenStart.start(this, IcocaProjectionActivity.intent(this))
    }

    /**
     * Starts the ICCOA link and tells the SDK how big our display is.
     *
     * The screen size drives the stream resolution the phone negotiates, so it must be the real
     * panel size rather than a hardcoded one. The **order** follows the user's orientation
     * setting — portrait reports the short side first, so the phone encodes the same canvas this
     * head unit actually shows (a landscape canvas on a portrait panel stretches the picture and
     * offsets every UIBC tap). SYSTEM/AUTO pass the current window through; see ScreenSizePolicy.
     */
    private fun startIcocaLink(attempt: Int = 0) {
        if (isFinishing || isDestroyed) return
        // 延迟重试期间用户可能切到了 HiCar tab，落笔前再判一次门禁。
        if (!icocaAllowed()) return
        val size = DeviceDisplay.realSizePx(this)
        if (size[0] <= 0 || size[1] <= 0) {
            // 窗口还没 attach 时 WindowManager 给不出尺寸。这时要<b>重试</b>，不能拿一个
            // 「常见分辨率」顶上 —— 顶上去的值会一路带进协商结果（手机端按它决定编码画布），
            // 之后没有任何环节会纠正，画面会一直按错误的比例拉伸、触摸也会整体偏移。
            if (attempt >= SCREEN_SIZE_RETRY_MAX) {
                AppLog.w("ICCOA: 屏幕分辨率始终取不到（已重试 $attempt 次）→ 本轮不建链")
                return
            }
            // postDelayed 而不是 post：窗口若迟迟不 attach，post 会永远排队，重试上限形同虚设。
            window.decorView.postDelayed({ startIcocaLink(attempt + 1) }, SCREEN_SIZE_RETRY_DELAY_MS)
            return
        }
        val reported = ScreenSizePolicy.reported(
            size[0], size[1], Settings(this).screenOrientation.value
        )
        val bridge = App.provide(this).icocaBridge
        bridge.setScreenSize(reported[0], reported[1])
        // 分辨率档（主页 1080p/720p 切换）：灌完原始画布后按档封顶（720 档等比降采样）。
        // 必须在 setScreenSize 之后、start() 之前 —— 画布在 init 时定死，这里不封的话
        // 720 档会一路按 1080p 协商。判据与取值见 IccoaManager.applyResolutionCap。
        bridge.manager.applyResolutionCap()
        AppLog.i("ICCOA: display ${reported[0]}x${reported[1]} — starting link")
        bridge.start()
    }

    /**
     * 起链：权限满足后交给 SDK，广播前的热点判定由 `IcocaBridge.canAdvertise()` 负责。
     *
     * 分工是刻意的 —— 热点闸必须在**每一次**广播前跑（定时重播、兜底广播都在 SDK 侧），放到
     * 这里只能覆盖「界面主动起链」那一次，正是「用户开完应用再手动关掉热点」漏掉的那一类。
     *
     * 蓝牙权限留在这一侧：API 31+ 缺 `BLUETOOTH_ADVERTISE`/`CONNECT` 时 SDK 的
     * `startAdvertise()` 静默什么也不做，没有错误可看，只能由界面先把权限要到。
     *
     * @return true = 链路已起（本次或之前）；false = 被权限挡下（权限弹窗会接管）。
     */
    /**
     * ICCOA 起链门禁（2026-12-10：HiCar/CarLink 各自 tab 只唤醒各自的）。
     *
     * HiCar tab 不属于 [ProjectionMode]，选中后 `current` 仍是 CARLINK —— 旧逻辑只判模式，
     * 于是在 HiCar tab 下 onCreate/onResume 照常起 ICCOA，手机端跟着弹 CarWith 配对，
     * 用户看到的就是「点 HiCar 却唤醒了 CarLink」。这里补第二道门。
     */
    private fun icocaAllowed(): Boolean {
        if (ProjectionMode.current(this) != ProjectionMode.CARLINK) {
            AppLog.i("ICCOA: 当前投屏模式不是 CarLink —— 不起链")
            return false
        }
        if (com.qplay.hicar.WirelessPreferences(this).homeHiCarTab) {
            AppLog.i("ICCOA: 当前选中的是 HiCar Tab —— 不起 CarLink 链")
            return false
        }
        return true
    }

    private fun ensureIcocaStarted(): Boolean {
        val bridge = App.provide(this).icocaBridge
        if (!icocaAllowed()) return false
        if (bridge.isStarted) {
            // 只刷新「等待热点 / 热点就绪」这个界面状态：**不自动起链**（起链会让 SDK 接管热点）。
            // 用户从系统设置回来时，主屏会从「等待开启热点」变成「点连接继续」。
            bridge.refreshHotspotReadiness()
            return true
        }
        if (!AppPermissions.bluetoothReady(this)) {
            AppLog.i("ICCOA: Bluetooth permission not granted yet — deferring link start")
            return false
        }
        startIcocaLink()
        return true
    }

    /**
     * 主屏「前往打开车载热点」按钮（[IcocaBridge.Phase.WaitingForHotspot] 阶段）。
     *
     * 只负责把用户送到系统热点设置 —— **不替他起链**：热点一开就自动起链会让 SDK 立刻接管热点
     * （不可复用时 `stopTethering` 把用户刚打开的热点关掉）。热点开好后主屏变「连接」，
     * 什么时候连由用户决定。
     */
    fun retryLinkStart() {
        val bridge = App.provide(this).icocaBridge
        if (bridge.isStarted) bridge.refreshHotspotReadiness()
        if (bridge.state.value.phase != IcocaBridge.Phase.WaitingForHotspot) return
        hotspotPrompt.openSettingsFromUser()
    }

    /**
     * 主屏「连接」按钮（[IcocaBridge.Phase.HotspotReady] 阶段）：热点已就绪，现在才起链。
     *
     * 这是热点模式下**唯一**会拉起 SDK 广播的用户动作 —— 在此之前 QPlay 不碰热点、不广播。
     */
    fun startLinkFromReady() {
        if (!icocaAllowed()) return
        val bridge = App.provide(this).icocaBridge
        if (!bridge.isStarted) {
            ensureIcocaStarted()
            return
        }
        // 权限不齐时起链是空转（SDK 的 startAdvertise 静默失败）—— 给一句反馈，别让按钮像没反应。
        if (!AppPermissions.bluetoothReady(this)) {
            AppLog.w("ICCOA: 点「连接」但蓝牙权限未授予 —— 先请求权限")
            Toast.makeText(this, R.string.da_connect_failed, Toast.LENGTH_SHORT).show()
            ensureIcocaStarted()
            return
        }
        AppLog.i("MainActivity: 用户点「连接」（热点已就绪）—— 起链")
        bridge.advertiseAgain()
    }

    /**
     * Last ICCOA phase this screen saw, used to tell a **real** transition into `Connected` from a
     * StateFlow re-emission when the collector restarts. Null = no baseline yet for this instance.
     */
    private var lastIcocaPhase: IcocaBridge.Phase? = null

    /**
     * Opens the projection screen as soon as the phone session is up.
     *
     * The Surface the SDK casts into only exists while [IcocaProjectionActivity] is on screen, so
     * without this the phone would negotiate a link and then have nowhere to draw.
     *
     * **Opens on a transition, never on a re-subscription.** [IcocaBridge.state] is a StateFlow, so
     * every time this screen comes back to the foreground the collector immediately receives the
     * *current* value again. Treating that as "just connected" is what made the car's Back key
     * bounce: pressing Back brought QPlay home forward, the collector saw `Connected` and
     * immediately re-opened the mirror, so the driver could never get out of it. A previous-phase
     * field plus a first-emission baseline keeps the auto-open tied to the actual connect moment.
     */
    private fun observeIcocaState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                App.provide(this@MainActivity).icocaBridge.state.collect { icocaState ->
                    val phase = icocaState.phase
                    val previous = lastIcocaPhase
                    lastIcocaPhase = phase
                    if (previous == null) {
                        // First emission of this subscription: a baseline, not an event.
                        AppLog.i("ICCOA: state baseline = $phase (no auto-open on subscribe)")
                        return@collect
                    }
                    // 离开「等待热点」就说明闸放行了（或热点已开）：复位「已提示」标记，
                    // 用户之后再把热点关掉时还要能再提醒一次。
                    // 只有真正进入「广播中」才 Toast —— 「热点已就绪、等你点连接」不该说「正在启动互联」。
                    if (previous == IcocaBridge.Phase.WaitingForHotspot &&
                        (phase == IcocaBridge.Phase.Advertising || phase == IcocaBridge.Phase.HotspotReady)
                    ) {
                        hotspotPrompt.onGatePassed()
                        if (phase == IcocaBridge.Phase.Advertising) {
                            Toast.makeText(
                                this@MainActivity, R.string.hotspot_gate_detected, Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    if (phase != IcocaBridge.Phase.Connected) return@collect
                    if (previous == IcocaBridge.Phase.Connected) return@collect
                    if (IcocaProjectionActivity.isForeground) return@collect
                    AppLog.i("ICCOA: phone connected ($previous -> $phase) — opening projection")
                    OwnScreenStart.start(this@MainActivity, IcocaProjectionActivity.intent(this@MainActivity))
                }
            }
        }
    }

    /**
     * Mark that an automatic connection attempt has started and surface a status
     * indicator over the home screen. Called from HomeFragment auto-connect paths
     * and from MainActivity itself when launched via USB auto-attach.
     *
     * @param reason Diagnostic label written to the log.
     * @param mode PILL for non-blocking background attempts (home buttons stay
     *        usable), OVERLAY for user-initiated attempts (full-screen custom
     *        loading screen with cancel button).
     * @param customStatusText Optional override for the status text. If provided
     *        and the user has the show-text option enabled, this string is shown
     *        instead of the generic "Android Auto is starting…". Used by the
     *        Nearby selector to surface the picked device name.
     */
    @JvmOverloads
    fun beginAutoConnect(reason: String, mode: ConnectionUiMode, customStatusText: String? = null) {
        if (autoConnectInProgress) return
        val commManager = App.provide(this).commManager
        // If we are already past the connection phase, no indicator is needed.
        if (commManager.isConnected) return
        AppLog.i("Auto-connect: begin ($reason, mode=$mode)")
        autoConnectInProgress = true
        autoConnectMode = mode
        // Seed hasAdvancedToActiveState from the current connection state. If
        // something else (e.g. AapService responding to a USB attach) already
        // moved the state into Connecting before we got here, the StateFlow
        // will not re-emit it, so the observer would never flip the flag to
        // true on its own. Without this seed, a subsequent failure transition
        // to Disconnected would be misread as the initial Disconnected on
        // launch and ignored until the 30 s watchdog kicks in.
        val currentState = commManager.connectionState.value
        hasAdvancedToActiveState = currentState is CommManager.ConnectionState.Connecting ||
                currentState is CommManager.ConnectionState.Connected ||
                currentState is CommManager.ConnectionState.StartingTransport
        autoConnectStatusText = customStatusText
        showAutoConnectUi()
    }

    /**
     * Dispatches to the pill or overlay show-method based on [autoConnectMode].
     */
    private fun showAutoConnectUi() {
        when (autoConnectMode) {
            ConnectionUiMode.PILL -> showAutoConnectPill()
            ConnectionUiMode.OVERLAY -> showAutoConnectOverlay()
        }
    }

    /**
     * Cancels an in-progress auto-connect attempt, regardless of whether it
     * has reached the Connecting state yet. Safe to call even if no attempt is
     * pending. Invoked by pill tap, overlay cancel button, and back-press when
     * the overlay is up.
     */
    private fun cancelAutoConnect() {
        if (!autoConnectInProgress) return
        AppLog.i("Auto-connect: cancelled by user")
        // disconnect() handles all states including the Connecting state where
        // ACTION_DISCONNECT in AapService used to be a no-op. Setting state to
        // Disconnected here also feeds the observer, but we end the UI
        // immediately rather than waiting for the round-trip.
        App.provide(this).commManager.disconnect()
        endAutoConnect(success = false)
    }

    /**
     * Subscribes to [CommManager.connectionState] to drive the auto-connect overlay.
     *
     * Show: when the overlay is requested via [beginAutoConnect] and the connection
     * advances out of the initial Disconnected state.
     *
     * Hide: on terminal states (HandshakeComplete/TransportStarted = success — AAP
     * projection activity will take over with its own overlay; Error/Disconnected =
     * failure — drop back to HomeFragment so the user can intervene).
     */
    private fun observeConnectionStateForOverlay() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                App.provide(this@MainActivity).commManager.connectionState.collect { state ->
                    when (state) {
                        is CommManager.ConnectionState.Connecting,
                        is CommManager.ConnectionState.Connected,
                        is CommManager.ConnectionState.StartingTransport -> {
                            hasAdvancedToActiveState = true
                            // The pill/overlay should already be visible (set when auto-connect
                            // was requested); ensure it is in case the request raced with
                            // setContentView or the activity was recreated mid-attempt.
                            if (autoConnectInProgress) {
                                showAutoConnectUi()
                            }
                        }
                        is CommManager.ConnectionState.HandshakeComplete,
                        is CommManager.ConnectionState.TransportStarted -> {
                            // AapProjectionActivity is launching (HandshakeComplete) or
                            // has launched (TransportStarted). Hide our overlay so we
                            // don't keep video/animation resources alive while AAP
                            // covers us.
                            if (autoConnectInProgress) {
                                AppLog.i("Auto-connect overlay: handshake complete, handing off to projection")
                                endAutoConnect(success = true)
                            }
                        }
                        is CommManager.ConnectionState.Error -> {
                            if (autoConnectInProgress) {
                                AppLog.w("Auto-connect overlay: connection error: ${state.message}")
                                endAutoConnect(success = false)
                            }
                        }
                        is CommManager.ConnectionState.Disconnected -> {
                            // Initial Disconnected on app launch is normal; only treat
                            // as failure if we previously advanced to an active state.
                            if (autoConnectInProgress && hasAdvancedToActiveState) {
                                AppLog.w("Auto-connect overlay: disconnected mid-attempt")
                                endAutoConnect(success = false)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun endAutoConnect(success: Boolean) {
        autoConnectWatchdog?.cancel()
        autoConnectWatchdog = null
        autoConnectInProgress = false
        hasAdvancedToActiveState = false
        autoConnectStatusText = null
        // Pill cleanup is cheap and safe to run regardless of mode.
        hideAutoConnectPill()
        if (success) {
            // Hiding without an animation avoids the fade competing with the
            // activity transition.
            findViewById<View>(R.id.auto_connect_loading_overlay)?.visibility = View.GONE
            stopAutoConnectVideo()
            autoConnectKenBurnsAnim?.cancel()
            autoConnectKenBurnsAnim = null
            autoConnectAnimPaused = false
        } else {
            hideAutoConnectOverlay()
        }
    }

    private fun showAutoConnectPill() {
        // Watchdog backstop applies to pill mode too so the indicator can't
        // get stuck if the connection attempt never produces an event.
        if (autoConnectWatchdog?.isActive != true) {
            startAutoConnectWatchdog()
        }

        val pill = findViewById<View>(R.id.auto_connect_pill) ?: return
        val pillText = findViewById<android.widget.TextView>(R.id.auto_connect_pill_text)
        pillText?.text = autoConnectStatusText ?: getString(R.string.android_auto_starting)
        if (pill.visibility == View.VISIBLE) return

        pill.visibility = View.VISIBLE
        pill.bringToFront()
        // Suppress the launch splash if it is still up so the pill is visible
        // immediately on auto-connect from a cold start.
        findViewById<View>(R.id.splash_overlay)?.visibility = View.GONE
    }

    private fun hideAutoConnectPill() {
        val pill = findViewById<View>(R.id.auto_connect_pill) ?: return
        if (pill.visibility != View.VISIBLE) return
        pill.visibility = View.GONE
    }

    private fun startAutoConnectWatchdog() {
        autoConnectWatchdog?.cancel()
        autoConnectWatchdog = lifecycleScope.launch {
            delay(AUTO_CONNECT_WATCHDOG_MS)
            if (autoConnectInProgress) {
                AppLog.w("Auto-connect overlay: watchdog timeout, hiding")
                endAutoConnect(success = false)
            }
        }
    }

    private fun showAutoConnectOverlay() {
        // Watchdog is owned by this activity's lifecycleScope, so it must be
        // (re)started here to survive configuration changes that recreate the
        // activity while autoConnectInProgress remains true.
        if (autoConnectWatchdog?.isActive != true) {
            startAutoConnectWatchdog()
        }

        val overlay = findViewById<View>(R.id.auto_connect_loading_overlay) ?: return
        if (overlay.visibility == View.VISIBLE) return

        overlay.alpha = 1f
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
        // Once the auto-connect overlay is up there is no point keeping the
        // launch splash around — they would just stack the same dark background.
        findViewById<View>(R.id.splash_overlay)?.visibility = View.GONE

        setupAutoConnectMedia()
    }

    private fun setupAutoConnectMedia() {
        val settings = App.provide(this).settings
        val mediaPath = settings.loadingScreenMediaPath
        val mediaType = settings.loadingScreenMediaType

        val defaultContent = findViewById<View>(R.id.auto_connect_loading_default_content)
        val customTextOverlay = findViewById<View>(R.id.auto_connect_loading_custom_text_overlay)
        val customImage = findViewById<ImageView>(R.id.auto_connect_loading_custom_image)
        val customVideo = findViewById<VideoView>(R.id.auto_connect_loading_custom_video)
        val overlay = findViewById<View>(R.id.auto_connect_loading_overlay)

        // Apply the optional custom status text (e.g. "Connecting to Pixel 8…").
        // Falls back to the default "Android Auto is starting…" when no override
        // is set. Both the default and custom-media text overlays share the same
        // string so the wording stays consistent regardless of media presence.
        val statusText = autoConnectStatusText ?: getString(R.string.android_auto_starting)
        findViewById<android.widget.TextView>(R.id.auto_connect_loading_default_text)?.text = statusText
        findViewById<android.widget.TextView>(R.id.auto_connect_loading_custom_text)?.text = statusText

        if (mediaPath.isEmpty() || mediaType.isEmpty()) {
            // No custom media — show default text + spinner over the dark backdrop.
            defaultContent?.visibility = View.VISIBLE
            customTextOverlay?.visibility = View.GONE
            customImage?.visibility = View.GONE
            customVideo?.visibility = View.GONE
            overlay?.setBackgroundColor(Color.parseColor("#CC000000"))
            return
        }

        val file = File(mediaPath)
        if (!file.exists()) {
            // Stored path is stale — reset and fall back to default.
            settings.loadingScreenMediaPath = ""
            settings.loadingScreenMediaType = ""
            defaultContent?.visibility = View.VISIBLE
            customTextOverlay?.visibility = View.GONE
            customImage?.visibility = View.GONE
            customVideo?.visibility = View.GONE
            overlay?.setBackgroundColor(Color.parseColor("#CC000000"))
            return
        }

        defaultContent?.visibility = View.GONE
        overlay?.setBackgroundColor(Color.BLACK)

        if (settings.loadingScreenShowText) {
            customTextOverlay?.visibility = View.VISIBLE
        } else {
            customTextOverlay?.visibility = View.GONE
        }

        val keepRatio = settings.loadingScreenKeepAspectRatio
        val scalePercent = settings.loadingScreenScalePercent
        val scale = scalePercent / 100f

        val ov = overlay
        val img = customImage
        if (ov != null && img != null) {
            ov.post {
                val cw = ov.width
                val ch = ov.height
                if (cw > 0 && ch > 0) {
                    val lp = img.layoutParams as? FrameLayout.LayoutParams
                    if (lp != null) {
                        lp.width = (cw * scale).toInt()
                        lp.height = (ch * scale).toInt()
                        lp.gravity = android.view.Gravity.CENTER
                        img.layoutParams = lp
                    }
                }
            }
        }
        customImage?.scaleType = if (keepRatio) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.FIT_XY

        try {
            when (mediaType) {
                "image" -> {
                    customVideo?.visibility = View.GONE
                    customImage?.visibility = View.VISIBLE
                    if (customImage != null) {
                        Glide.with(this).load(file).into(customImage)
                        if (keepRatio) {
                            autoConnectKenBurnsAnim?.cancel()
                            autoConnectAnimPaused = false
                            val scaleAnim = ObjectAnimator.ofPropertyValuesHolder(
                                customImage,
                                PropertyValuesHolder.ofFloat("scaleX", 1.0f, 1.05f),
                                PropertyValuesHolder.ofFloat("scaleY", 1.0f, 1.05f)
                            )
                            scaleAnim.duration = 8000
                            scaleAnim.repeatMode = ObjectAnimator.REVERSE
                            scaleAnim.repeatCount = ObjectAnimator.INFINITE
                            scaleAnim.start()
                            autoConnectKenBurnsAnim = scaleAnim
                        }
                    }
                }
                "gif" -> {
                    customVideo?.visibility = View.GONE
                    customImage?.visibility = View.VISIBLE
                    if (customImage != null) {
                        Glide.with(this).asGif().load(file).into(customImage)
                    }
                }
                "video" -> {
                    customImage?.visibility = View.GONE
                    customVideo?.visibility = View.VISIBLE
                    customVideo?.setVideoPath(file.absolutePath)
                    customVideo?.setOnPreparedListener { mp ->
                        mp.isLooping = settings.loadingScreenLoopVideo
                        mp.setVolume(0f, 0f)

                        try {
                            val vw = mp.videoWidth
                            val vh = mp.videoHeight
                            if (overlay != null) {
                                val cw = overlay.width
                                val ch = overlay.height
                                if (cw > 0 && ch > 0) {
                                    val lp = customVideo.layoutParams as FrameLayout.LayoutParams
                                    if (keepRatio && vw > 0 && vh > 0) {
                                        val videoRatio = vw.toFloat() / vh
                                        val containerRatio = cw.toFloat() / ch
                                        val baseWidth: Int
                                        val baseHeight: Int
                                        if (videoRatio > containerRatio) {
                                            baseWidth = cw
                                            baseHeight = (cw / videoRatio).toInt()
                                        } else {
                                            baseHeight = ch
                                            baseWidth = (ch * videoRatio).toInt()
                                        }
                                        lp.width = (baseWidth * scale).toInt()
                                        lp.height = (baseHeight * scale).toInt()
                                    } else {
                                        lp.width = (cw * scale).toInt()
                                        lp.height = (ch * scale).toInt()
                                    }
                                    lp.gravity = android.view.Gravity.CENTER
                                    customVideo.layoutParams = lp
                                }
                            }
                        } catch (e: Exception) {
                            AppLog.w("Auto-connect overlay: could not resize video: ${e.message}")
                        }
                    }
                    customVideo?.setOnErrorListener { _, _, _ ->
                        AppLog.e("Auto-connect overlay: error playing custom video")
                        // Fall back to default text on video error.
                        findViewById<View>(R.id.auto_connect_loading_custom_video)?.visibility = View.GONE
                        customTextOverlay?.visibility = View.GONE
                        defaultContent?.visibility = View.VISIBLE
                        overlay?.setBackgroundColor(Color.parseColor("#CC000000"))
                        true
                    }
                    customVideo?.start()
                }
            }
        } catch (e: Exception) {
            AppLog.e("Auto-connect overlay: failed to load media: ${e.message}")
            customImage?.visibility = View.GONE
            customVideo?.visibility = View.GONE
            customTextOverlay?.visibility = View.GONE
            defaultContent?.visibility = View.VISIBLE
            overlay?.setBackgroundColor(Color.parseColor("#CC000000"))
        }
    }

    private fun hideAutoConnectOverlay() {
        val overlay = findViewById<View>(R.id.auto_connect_loading_overlay) ?: return
        if (overlay.visibility != View.VISIBLE) return

        // Stop video FIRST — VideoView's SurfaceView ignores parent alpha animations
        // and would otherwise stay visible during the fade-out.
        stopAutoConnectVideo()
        autoConnectKenBurnsAnim?.cancel()
        autoConnectKenBurnsAnim = null
        autoConnectAnimPaused = false
        findViewById<View>(R.id.auto_connect_loading_custom_video)?.visibility = View.GONE
        findViewById<View>(R.id.auto_connect_loading_custom_image)?.visibility = View.GONE
        findViewById<View>(R.id.auto_connect_loading_custom_text_overlay)?.visibility = View.GONE

        val hasCustomVideo = App.provide(this).settings.loadingScreenMediaType == "video"
        if (hasCustomVideo) {
            overlay.visibility = View.GONE
        } else {
            overlay.animate()
                .alpha(0f)
                .setDuration(300)
                .withEndAction {
                    overlay.visibility = View.GONE
                    overlay.alpha = 1f
                }
                .start()
        }
    }

    private fun stopAutoConnectVideo() {
        autoConnectVideoSuspended = false
        findViewById<VideoView>(R.id.auto_connect_loading_custom_video)?.let {
            try {
                if (it.isPlaying) it.stopPlayback()
                it.suspend()
            } catch (_: Exception) {}
        }


    }

    private fun showSplashWithDelay(delayMs: Long) {
        val overlay = findViewById<View>(R.id.splash_overlay) ?: return
        lifecycleScope.launch(Dispatchers.Main) {
            if (delayMs > 0) {
                delay(delayMs)
            }
            overlay.animate()
                .alpha(0f)
                .setDuration(300)
                .withEndAction {
                    overlay.visibility = View.GONE
                }
                .start()
        }
    }

    override fun onStart() {
        super.onStart()
    }

    override fun onStop() {
        super.onStop()
        // Free media resources whenever the activity is backgrounded. Covers user
        // pressing Home, AapProjectionActivity coming to front (success), and
        // navigating to SettingsActivity. The connection itself keeps running in
        // AapService; this only tears down the visual indicator. The watchdog is
        // intentionally NOT cancelled here so the flag is still cleared if every
        // remaining state transition happens while the activity is stopped.
        if (findViewById<View>(R.id.auto_connect_loading_overlay)?.visibility == View.VISIBLE) {
            stopAutoConnectVideo()
            autoConnectKenBurnsAnim?.cancel()
            autoConnectKenBurnsAnim = null
            autoConnectAnimPaused = false
            findViewById<View>(R.id.auto_connect_loading_overlay)?.visibility = View.GONE
        }
        // Pill has no media resources but should also be hidden so it doesn't
        // briefly flash on resume before the observer re-applies the UI.
        findViewById<View>(R.id.auto_connect_pill)?.visibility = View.GONE
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Every spontaneous "QPlay came to the front on its own" arrives through here, and until now
        // it logged nothing at all — a singleTask relaunch is invisible in a report, which is exactly
        // why the Bluetooth auto-start jumps were so hard to attribute. `onCreate` logs a launch
        // source, but a relaunch never reaches `onCreate`.
        AppLog.i(
            "MainActivity: onNewIntent action=${intent.action ?: "none"} " +
                    "launcher=${intent.hasCategory(Intent.CATEGORY_LAUNCHER)} " +
                    "source=${intent.getStringExtra(EXTRA_LAUNCH_SOURCE) ?: "none"}"
        )
        markUsbAttachAccepted(intent)
        handleLaunchIntent(intent)
    }

    /**
     * 被「设备接入」拉起（且不是从最近任务重开）→ 记下「用户同意过用本应用打开手机」。
     * 从最近任务重开时系统会把当初那次的 Intent 再给一遍，那不是插线，不能算。
     */
    private fun markUsbAttachAccepted(intent: Intent?) {
        if (intent?.action != android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        val settings = com.qplay.hicar.AppSettings(this)
        if (!settings.usbAttachAccepted) {
            settings.usbAttachAccepted = true
            com.andrerinas.openheadunit.utils.AppLog.i("MainActivity: 插线拉起 → 记下 USB 授权已同意（HiCar 自动授权宽限生效）")
        }
    }

    /**
     * Releases the boot-loop guard, but only when a person opened the app.
     *
     * The distinction matters: the service launches this activity itself on every boot auto-start
     * ([AapService] passes "Boot auto-start"), so clearing unconditionally would reset the guard on
     * exactly the runs it exists to count. Tapping the guard's own notification does count as
     * opening it by hand — that is a person reading the notice and acting on it.
     */
    private fun clearBootLoopGuardIfOpenedByHand() {
        // No source at all is a launcher tap, which is as human as it gets.
        val source = intent?.getStringExtra(EXTRA_LAUNCH_SOURCE) ?: ""
        if (AUTOMATIC_LAUNCH_SOURCES.contains(source)) return
        Settings.clearBootLoopState(this)
    }

    private fun logLaunchSource() {
        val source = intent?.getStringExtra(EXTRA_LAUNCH_SOURCE)
        if (source != null) {
            AppLog.i("App launched via: $source")
            return
        }

        val referrer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            referrer?.toString()
        } else null

        val isLauncherTap = intent?.action == Intent.ACTION_MAIN &&
                intent.hasCategory(Intent.CATEGORY_LAUNCHER)

        if (isLauncherTap) {
            AppLog.i("App launched by user tap (referrer: ${referrer ?: "none"})")
        } else if (referrer != null) {
            AppLog.i("App launched by third party: $referrer (action: ${intent?.action})")
        } else {
            AppLog.i("App launched, source unknown (action: ${intent?.action})")
        }
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent == null) return

        val intentData = intent.data
        val intentAction = intent.action

        // Tap on the app icon. If a CarWith session is still up — the usual case after leaving the
        // mirror with "Car home", which does not end the session — go straight back to it instead
        // of showing the standby screen. Only a launcher tap counts: pressing Back out of the
        // mirror must not bounce the user straight back in.
        if (intentAction == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            reopenProjectionIfSessionLive()
        }

        if (intentAction == "com.andrerinas.openheadunit.ACTION_EXIT") {
            AppLog.i("MainActivity: Received exit action")
            val exitIntent = Intent(this, AapService::class.java).apply {
                this.action = AapService.ACTION_STOP_SERVICE
            }
            ContextCompat.startForegroundService(this, exitIntent)
            finishAffinity()
            return
        }

        // Self Mode (AA-only auto-connect) has been removed along with the AA stack;
        // the old "headunit://selfmode" deep link and ACTION_START_SELF_MODE intent
        // now simply fall through to the normal launch handling below.

        if (intent.action == Intent.ACTION_VIEW) {
            if (intentData?.scheme == "headunit" && intentData.host == "connect") {
                val ip = intentData.getQueryParameter("ip")
                if (!ip.isNullOrEmpty()) {
                    // headunit://connect?ip=… was the AA wireless manual-connect deep link;
                    // the AA transport is gone, so log and ignore the IP.
                    AppLog.i("Received connect intent for IP: $ip (AA transport removed; ignoring)")
                } else {
                    AppLog.i("Received connect intent without IP -> triggering last session auto-connect")
                    val autoIntent = Intent(this, AapService::class.java).apply {
                        action = AapService.ACTION_CHECK_USB
                    }
                    ContextCompat.startForegroundService(this, autoIntent)
                }
            } else if (intentData?.scheme == "headunit" && intentData.host == "disconnect") {
                AppLog.i("Received disconnect intent")
                val stopIntent = Intent(this, AapService::class.java).apply {
                    action = AapService.ACTION_DISCONNECT
                }
                ContextCompat.startForegroundService(this, stopIntent)
            } else if (intentData?.scheme == "headunit" && intentData.host == "exit") {
                AppLog.i("Received full exit intent via deep link")
                val exitIntent = Intent(this, AapService::class.java).apply {
                    action = AapService.ACTION_STOP_SERVICE
                }
                ContextCompat.startForegroundService(this, exitIntent)
                finishAffinity()
            }
        }
    }

    private fun requestPermissions() {
        // Single source of truth: the same registry the wizard/Settings permissions screen use.
        val permissionsToRequest = AppPermissions.missingNormalPermissions(this)

        if (permissionsToRequest.isNotEmpty()) {
            AppLog.i("Requesting missing permissions: $permissionsToRequest")
            ActivityCompat.requestPermissions(
                this,
                permissionsToRequest.toTypedArray(),
                permissionRequestCode
            )
        } else {
            AppLog.d("All required permissions already granted.")
        }
    }

    private fun setFullscreen() {
        val root = findViewById<View>(R.id.root)
        val appSettings = Settings(this)
        SystemUI.apply(window, root, appSettings.fullscreenMode)
    }

    override fun onResume() {
        super.onResume()
        setFullscreen()

        checkSetupFlow()
        // The permission dialog launched by checkSetupFlow() is answered between onPause/onResume,
        // so this is where a deferred link start actually gets to run.
        ensureIcocaStarted()

        // 与 onPause 成对恢复。overlay 已隐藏时不恢复，避免给不可见视图继续渲染。
        if (findViewById<View>(R.id.auto_connect_loading_overlay)?.visibility == View.VISIBLE) {
            if (autoConnectAnimPaused) {
                autoConnectKenBurnsAnim?.resume()
                autoConnectAnimPaused = false
            }
            if (autoConnectVideoSuspended) {
                findViewById<VideoView>(R.id.auto_connect_loading_custom_video)?.resume()
                autoConnectVideoSuspended = false
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // 过渡动画本身归车机 Launcher/SystemUI，应用侧只能少抢帧：暂停无限缩放与视频解码。
        // 用 pause/suspend 而不是 cancel，回到首页时画面能接着走，不会变成静态图。
        autoConnectKenBurnsAnim?.let {
            if (!autoConnectAnimPaused) {
                it.pause()
                autoConnectAnimPaused = true
            }
        }
        findViewById<VideoView>(R.id.auto_connect_loading_custom_video)?.let {
            if (it.isPlaying && !autoConnectVideoSuspended) {
                it.suspend()
                autoConnectVideoSuspended = true
            }
        }
    }

    fun checkSetupFlow() {
        // QPlay deliberately does not run DiAuto's Android Auto setup wizard. There is nothing to
        // configure on the car side: the ICCOA link advertises itself over BLE and the phone does
        // all the work, so a wizard walking the user through hotspots, USB ports and "Connect
        // phone" would be actively misleading. Permissions are the only prerequisite, so this is
        // now the single permission path on both fresh installs and upgrades.
        requestPermissions()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setFullscreen()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        AppLog.i("dispatchKeyEvent: keyCode=%d, action=%d", event.keyCode, event.action)
        
        // Always give the KeymapFragment (if active) a chance to see the key
        val handled = keyListener?.onKeyEvent(event) ?: false
        
        // If the key was handled by our listener (e.g. in KeymapFragment), stop here
        if (handled) return true

        // 通话声音在响时，音量键改成调通话音量（0.7.4 移植 OpenHC 0.3.8）；其余情况照旧交还系统。
        if (com.qplay.hicar.CallVolumeKeyHandler.handle(this, event)) return true

        // Otherwise continue with standard handling
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        // 弹窗由本 Activity 持有；不主动收掉会在销毁后留一个泄漏的 Window。
        hotspotPrompt.dismiss()
        super.onDestroy()
        if (isFinishReceiverRegistered) {
            unregisterReceiver(finishReceiver)
            isFinishReceiverRegistered = false
        }
        if (isRecreateReceiverRegistered) {
            unregisterReceiver(recreateReceiver)
            isRecreateReceiverRegistered = false
        }
        if (isFinishing) {
            AppLog.i("MainActivity finishing")
        }
    }

    companion object {
        private const val permissionRequestCode = 97
        const val EXTRA_LAUNCH_SOURCE = "launch_source"

        /**
         * 分辨率重试上限与间隔。窗口 attach 通常一帧内完成，2 秒足够宽松；
         * 超过就本轮不建链 —— 比按错误的画布协商好。
         */
        private const val SCREEN_SIZE_RETRY_MAX = 10
        private const val SCREEN_SIZE_RETRY_DELAY_MS = 200L

        /** Launch sources that mean the app opened itself, with nobody necessarily watching. */
        private val AUTOMATIC_LAUNCH_SOURCES = setOf(
            "Boot auto-start", "USB auto-start", "WiFi auto-start", "Bluetooth auto-start"
        )

        /**
         * Hard upper bound for how long the auto-connect overlay may stay visible
         * without the connection state advancing through the success path. Covers
         * USB open hangs and silent AOA-mode-switch failures, which today produce
         * no event for the observer to react to.
         */
        private const val AUTO_CONNECT_WATCHDOG_MS = 30_000L

        /**
         * `true` while the loading indicator should be (or is) covering the home
         * screen during an automatic connection attempt. Set by entry points
         * that initiate an auto-connect; cleared by [endAutoConnect].
         */
        @Volatile var autoConnectInProgress: Boolean = false

        /**
         * Visual mode for the in-progress attempt. Kept on the companion so a
         * recreated activity (e.g. after rotation) can re-apply the same UI
         * mode the original [beginAutoConnect] caller asked for.
         */
        @Volatile var autoConnectMode: ConnectionUiMode = ConnectionUiMode.OVERLAY

        /**
         * Optional override for the status text (e.g. "Connecting to Pixel 8…"
         * from the Nearby selector). When `null`, the default
         * `R.string.android_auto_starting` is used. Kept on the companion so
         * the customized text isn't lost if the activity is recreated mid
         * attempt.
         */
        @Volatile var autoConnectStatusText: String? = null

        /**
         * Tracks whether the connection attempt has reached an active state
         * (Connecting/Connected/StartingTransport). Used by the connection
         * observer to distinguish a genuine mid-attempt Disconnect (failure)
         * from the initial Disconnected state on app launch (expected). Kept
         * on the companion so a recreated activity does not lose this signal
         * and mistakenly treat a real failure as the initial state.
         */
        @Volatile var hasAdvancedToActiveState: Boolean = false

        const val ACTION_RECREATE_MAIN = "com.andrerinas.openheadunit.ACTION_RECREATE_MAIN"

    }
}
