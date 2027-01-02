package com.qplay.hicar

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.andrerinas.openheadunit.utils.ScreenOrientationLock
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.qplay.hicar.wireless.AutoHold
import com.qplay.hicar.wireless.WirelessController
import com.qplay.hicar.wireless.WirelessNotice
import com.qplay.hicar.wireless.WirelessPermissions
import com.qplay.hicar.wireless.WirelessPhase
import com.qplay.hicar.wireless.WirelessStep
import com.qplay.hicar.wireless.WirelessUiState
import io.github.gcbond.openhc.platform.media.VideoDecoder
import io.github.gcbond.openhc.platform.net.VpnConsent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * HiCar 第三种连接方式的入口页：有线（USB 数据线）与无线（车机开热点 + 手机扫码）两种。
 *
 * 连接的调度全部在 [ConnectionController] / [WirelessController]（从 OpenHC 移植）；本页只做四件事：
 * 切换有线/无线、把状态画成字（无线额外显示二维码与连接码）、把解码器的 Surface 交给 [ProjectionView]、
 * 把触摸转发给手机。
 */
class HiCarActivity : ComponentActivity() {

    private enum class Mode { WIRED, WIRELESS }

    private lateinit var wired: ConnectionController
    private lateinit var usbAttachReceiver: BroadcastReceiver
    private lateinit var wireless: WirelessController
    private lateinit var projection: ProjectionView

    /** 上一次的页面横竖状态；变化时重建会话来重新协商画布。 */
    private var lastLandscape: Boolean? = null

    /** 页面创建时刻：刚打开时不做「转屏重建」，避免一进投屏就把会话停了。 */
    private var createdAt = 0L

    /** 正在为主屏方向变化重建会话；这期间不要把投屏页当成「连接结束」退出。 */
    private var restarting = false

    private lateinit var overlay: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var pinText: TextView
    private lateinit var qrImage: ImageView

    /** 「点击放大」提示（2027-01-02 用户反馈）：跟随二维码显隐，点小码弹 QrZoomDialog。 */
    private lateinit var qrZoomHint: TextView

    /** 当前显示的二维码位图：点按放大时用。 */
    private var lastQrBitmap: Bitmap? = null
    private lateinit var hintText: TextView
    private lateinit var addressButton: Button
    private lateinit var carHotspotCheck: CheckBox
    private lateinit var externalBtCheck: CheckBox
    private lateinit var usbAutoConnectCheck: CheckBox
    private lateinit var tunModeCheck: CheckBox
    private lateinit var clearPairingButton: Button
    private lateinit var bandButton: Button
    private lateinit var hotspotConfigLayout: LinearLayout
    private lateinit var hotspotSsidInput: EditText
    private lateinit var hotspotPwdInput: EditText
    private lateinit var action: Button
    private lateinit var wiredModeButton: Button
    private lateinit var wirelessModeButton: Button
    /** 有线 VPN 前置检查卡片：QPlay 风格内嵌提示，替代系统弹窗。 */
    private lateinit var vpnCard: LinearLayout
    private lateinit var vpnCardMessage: TextView

    private var mode = Mode.WIRED
    private var autoStartOffered = false
    private var lastQr: String? = null

    /**
     * 纯投屏模式（2026-12-05 用户要求）：首页 HiCar 面板负责二维码/连接码与开始/停止，
     * 这里只显示画面 —— 不要返回栏、不要控制区；方向跟随车机旋转画布。
     */
    private val projectOnly: Boolean
        get() = intent?.getBooleanExtra(EXTRA_PROJECT_ONLY, false) == true

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (mode != Mode.WIRELESS) return@registerForActivityResult
            val missing = WirelessPermissions.missing(Build.VERSION.SDK_INT) { granted(it) }
            if (missing.isEmpty()) {
                beginWireless()
            } else {
                statusText.text = "缺少权限：${missing.joinToString("、")}"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyHiCarOrientation()
        com.qplay.app.floating.ProjectionRegistry.enter(this)
        super.onCreate(savedInstanceState)
        if (projectOnly) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        wired = HiCarHost.controller(this)
        wireless = (application as HiCarApp).wireless

        // 页面已经开着时插线：系统广播到这里的监听，交给有线控制器按 StartPolicy 判断是否开始。
        usbAttachReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
                android.util.Log.i("QPlay-HiCar", "USB 设备接入 → 通知有线控制器")
                wired.onUsbAttached()
            }
        }
        ContextCompat.registerReceiver(
            this,
            usbAttachReceiver,
            IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        // 背景交给 AppTheme 的 windowBackground，避免 HiCar 页像一块突兀的黑盒。
        val root = FrameLayout(this)
        projection = ProjectionView(this).apply {
            visibility = View.GONE
            onInput = { input ->
                if (mode == Mode.WIRED) wired.sendInput(input) else wireless.sendInput(input)
            }
        }
        root.addView(
            projection,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        if (!projectOnly) {
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 0, 24, 0)
        }
        topBar.addView(
            TextView(this).apply {
                text = "\u2190"
                textSize = 26f
                setTextColor(ContextCompat.getColor(context, com.andrerinas.openheadunit.R.color.brand_teal))
                setPadding(0, 0, 24, 0)
                setOnClickListener { finish() }
                contentDescription = "返回"
            },
        )
        topBar.addView(
            TextView(this).apply {
                text = "HiCar"
                textSize = 20f
                setTextColor(ContextCompat.getColor(context, com.andrerinas.openheadunit.R.color.text_primary))
            },
        )
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (56 * resources.displayMetrics.density).toInt(),
            ).apply { gravity = Gravity.TOP },
        )
        }

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 48, 64, 48)
            if (projectOnly) visibility = View.GONE
        }
        overlay.addView(
            TextView(this).apply {
                setTextColor(ContextCompat.getColor(context, com.andrerinas.openheadunit.R.color.text_primary))
                textSize = 18f
                gravity = Gravity.CENTER
                text = "连接方式"
            },
        )
        overlay.addView(
            TextView(this).apply {
                setTextColor(Color.parseColor("#9E9E9E"))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, 8, 0, 0)
                text = "第三种连接方式（实验）：有线插 USB，无线用车机热点 + 手机扫码"
            },
        )

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 0)
        }
        wiredModeButton = Button(this).apply {
            text = "有线（USB）"
            setOnClickListener { switchMode(Mode.WIRED) }
        }
        wirelessModeButton = Button(this).apply {
            text = "无线（热点）"
            setOnClickListener { switchMode(Mode.WIRELESS) }
        }
        modeRow.addView(wiredModeButton)
        modeRow.addView(wirelessModeButton)
        overlay.addView(modeRow)

        statusText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 0)
        }
        overlay.addView(statusText)

        pinText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 52f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        overlay.addView(pinText)

        // 2027-01-02 用户反馈：二维码要够大、还能点开放大 —— 原来固定 360 像素，高密度屏上太小；
        // 改为按密度算约 240dp，并封顶屏幕短边的 3/5，点它弹全屏大图（QrZoomDialog）扫码。
        val dm = resources.displayMetrics
        val qrSize = (dm.density * 240).toInt()
            .coerceAtMost(minOf(dm.widthPixels, dm.heightPixels) * 3 / 5)
        qrImage = ImageView(this).apply {
            visibility = View.GONE
            setPadding(0, 16, 0, 16)
        }
        overlay.addView(
            qrImage,
            LinearLayout.LayoutParams(qrSize, qrSize).apply { gravity = Gravity.CENTER_HORIZONTAL },
        )
        qrImage.setOnClickListener { lastQrBitmap?.let { bmp -> QrZoomDialog.show(this, bmp) } }

        qrZoomHint = TextView(this).apply {
            text = "点击放大"
            setTextColor(Color.parseColor("#9E9E9E"))
            textSize = 14f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        overlay.addView(
            qrZoomHint,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )

        action = Button(this).apply {
            text = "开始连接"
            setOnClickListener { toggleConnection() }
        }
        overlay.addView(
            action,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 32
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )

        hintText = TextView(this).apply {
            setTextColor(Color.parseColor("#9E9E9E"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 0)
            text = "用 USB 数据线把手机接到车机。首次连接手机上会弹出授权/连接码。"
        }
        overlay.addView(hintText)

        addressButton = Button(this).apply {
            text = "填写车机蓝牙地址"
            visibility = View.GONE
            setOnClickListener {
                if (com.qplay.hicar.AppSettings(this@HiCarActivity).externalBluetooth) {
                    showExternalBluetoothInfo()
                } else {
                    editBluetoothAddress()
                }
            }
        }
        overlay.addView(
            addressButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 16
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )

        carHotspotCheck = CheckBox(this).apply {
            setTextColor(Color.parseColor("#BDBDBD"))
            text = "使用车机自带热点（先在车机设置里打开）"
            visibility = View.GONE
            isChecked = WirelessPreferences(this@HiCarActivity).carHotspot
            setOnCheckedChangeListener { _, checked -> applyCarHotspotChoice(checked) }
        }
        overlay.addView(carHotspotCheck)

        externalBtCheck = CheckBox(this).apply {
            setTextColor(Color.parseColor("#BDBDBD"))
            text = "使用外置 USB 蓝牙（CSR8510 等接收器）"
            visibility = View.GONE
            isChecked = com.qplay.hicar.AppSettings(this@HiCarActivity).externalBluetooth
            setOnCheckedChangeListener { _, checked -> applyExternalBluetoothChoice(checked) }
        }
        overlay.addView(externalBtCheck)

        // 「插线时不再弹窗」（移植自 OpenHC）：开着时系统 USB 授权框带「默认使用」勾选，勾过以后
        // 同样的设备再插上由系统直接授权并拉起本应用，免掉 HiCar 有线的两次授权框（手机普通状态 +
        // 切成 USB 网卡后各一次）。机制见 UsbAutoConnect。只影响有线，无线模式下隐藏。
        usbAutoConnectCheck = CheckBox(this).apply {
            setTextColor(Color.parseColor("#BDBDBD"))
            text = "插线时不再弹窗（在系统 USB 授权框勾选「默认使用」后生效）"
            isChecked = UsbAutoConnect.isEnabled(this@HiCarActivity)
            setOnCheckedChangeListener { _, checked ->
                UsbAutoConnect.setEnabled(this@HiCarActivity, checked)
                Toast.makeText(
                    this@HiCarActivity,
                    if (checked) "已开启：插线时系统授权框可勾「默认使用」，勾过后不再弹窗"
                    else "已关闭：插线仍会弹 USB 授权框",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        overlay.addView(usbAutoConnectCheck)

        // 诊断开关（168 测试）：切换 TUN 内核协议栈 / 免 VPN 用户态协议栈，下一次开始有线连接生效。
        tunModeCheck = CheckBox(this).apply {
            setTextColor(Color.parseColor("#BDBDBD"))
            text = "走 TUN 内核协议栈（需 VPN 授权；不勾为当前免 VPN 用户态模式）"
            isChecked = WiredNetworkPreferences(this@HiCarActivity).mode != WiredNetworkMode.USER_STACK
            setOnCheckedChangeListener { _, checked ->
                WiredNetworkPreferences(this@HiCarActivity).mode =
                    if (checked) WiredNetworkMode.TUN else WiredNetworkMode.USER_STACK
                Toast.makeText(
                    this@HiCarActivity,
                    if (checked) "已切到 TUN：请点「停止」再点「开始」，会请求系统 VPN 授权（若提示不可用说明车机无 VPN 授权页）"
                    else "已切回免 VPN 用户态模式：请点「停止」再点「开始」生效",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        overlay.addView(tunModeCheck)

        // 手动清除 QPlay 私有目录里的 HiCar 信任库（删蓝牙配对清不到它），并重开连接。
        clearPairingButton = Button(this).apply {
            text = "清除 QPlay 配对记录并重连"
            setOnClickListener {
                android.app.AlertDialog.Builder(this@HiCarActivity)
                    .setTitle("清除 HiCar 配对记录")
                    .setMessage("会删掉 QPlay 自己保存的已配对手机记录并重新开始连接。手机端也请确认已在「华为 HiCar 智行」里删除这台车。")
                    .setPositiveButton("清除并重连") { _, _ ->
                        wired.clearPairingAndStart()
                        Toast.makeText(this@HiCarActivity, "已清除 QPlay 配对记录，正在重新开始连接", Toast.LENGTH_LONG).show()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
        overlay.addView(clearPairingButton)

        // 内联热点配置（选「车机自带热点」时显示，回车/失焦即保存）
        hotspotConfigLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 12, 0, 0)
        }
        val ssidLabel = TextView(this).apply {
            text = "热点名称"
            textSize = 13f
            setTextColor(Color.parseColor("#9E9E9E"))
            setPadding(0, 0, 0, 4)
        }
        hotspotConfigLayout.addView(ssidLabel)
        hotspotSsidInput = EditText(this).apply {
            hint = "热点名称"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setSingleLine()
            setText(WirelessPreferences(this@HiCarActivity).carHotspotName)
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) {
                    saveHotspotConfig(); true
                } else false
            }
            onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) saveHotspotConfig()
            }
        }
        hotspotConfigLayout.addView(hotspotSsidInput)
        val pwdLabel = TextView(this).apply {
            text = "密码"
            textSize = 13f
            setTextColor(Color.parseColor("#9E9E9E"))
            setPadding(0, 8, 0, 4)
        }
        hotspotConfigLayout.addView(pwdLabel)
        hotspotPwdInput = EditText(this).apply {
            hint = "密码"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setSingleLine()
            setText(WirelessPreferences(this@HiCarActivity).carHotspotPassword)
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    saveHotspotConfig(); true
                } else false
            }
            onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) saveHotspotConfig()
            }
        }
        hotspotConfigLayout.addView(hotspotPwdInput)
        overlay.addView(hotspotConfigLayout)

        // 有线 VPN 前置检查：QPlay 风格内嵌卡片，不再弹系统 ConfirmDialog。
        vpnCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(40, 40, 40, 40)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1AA7D6D0"))
                cornerRadius = 24f * resources.displayMetrics.density
                setStroke(1, Color.parseColor("#48B9E5E0"))
            }
        }
        vpnCard.addView(
            TextView(this).apply {
                text = "TUN 方式需要 VPN 授权"
                textSize = 18f
                setTextColor(ContextCompat.getColor(context, com.andrerinas.openheadunit.R.color.brand_teal))
                gravity = Gravity.CENTER
            },
        )
        vpnCardMessage = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#37474F"))
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 0)
        }
        vpnCard.addView(vpnCardMessage)
        // 2026-12-13 移植 OpenHC 用户态协议栈：授权页缺失时给一条不需授权的路，不再只能改用无线。
        vpnCard.addView(
            Button(this).apply {
                text = "改用免 VPN 方式连接"
                setOnClickListener {
                    WiredNetworkPreferences(this@HiCarActivity).mode = WiredNetworkMode.USER_STACK
                    hideVpnCard()
                    startWired()
                }
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = 32; gravity = Gravity.CENTER_HORIZONTAL },
        )
        vpnCard.addView(
            Button(this).apply {
                text = "切到无线（热点）"
                setOnClickListener { switchMode(Mode.WIRELESS) }
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = 32; gravity = Gravity.CENTER_HORIZONTAL },
        )
        overlay.addView(
            vpnCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 24
            },
        )

        bandButton = Button(this).apply {
            visibility = View.GONE
            setOnClickListener {
                val prefs = WirelessPreferences(this@HiCarActivity)
                prefs.carHotspotFiveGhz = !prefs.carHotspotFiveGhz
                refreshBandButton()
                if (wireless.state.value.active) {
                    wireless.stop()
                    startWireless()
                }
            }
        }
        overlay.addView(bandButton)
        refreshBandButton()

        root.addView(
            overlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        setContentView(root)
        createdAt = SystemClock.elapsedRealtime()
        lastLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        onBackPressedDispatcher.addCallback(this) {
            if (com.qplay.app.floating.ProjectionExit.backToDesktop(this@HiCarActivity)) return@addCallback
            when {
                // projectOnly 页没有停止按钮（2026-12-16 用户反馈）：返回即停当前活跃会话，
                // 再 finish —— 否则没有别的入口能停掉后台有线会话。
                projectOnly && wired.state.value.active -> wired.stop()
                projectOnly && wireless.state.value.active -> wireless.stop()
                mode == Mode.WIRED && wired.state.value.active -> wired.stop()
                mode == Mode.WIRELESS && wireless.state.value.active -> wireless.stop()
                else -> finish()
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 2026-12-16：采集条件从「当前 Mode」改为「该链路自己是否活跃」——
                // projectOnly 页模式只随进入时活跃的那条链路选，之后另一条（如无线）转活跃时
                // 若仍按 Mode 过滤，有线会话的画面/触摸会被误断。两条都活跃时以 Mode 决定归属。
                launch { wired.state.collect { if (mode == Mode.WIRED || (projectOnly && it.active)) renderWired(it) } }
                launch { wireless.state.collect { if (mode == Mode.WIRELESS || (projectOnly && it.active)) renderWireless(it) } }
                launch { wired.decoder.collect { if (mode == Mode.WIRED || (projectOnly && wired.state.value.active)) attachDecoder(it) } }
                launch { wireless.decoder.collect { if (mode == Mode.WIRELESS || (projectOnly && wireless.state.value.active)) attachDecoder(it) } }
                launch {
                    wired.touchResets.collect { key ->
                        if (key != 0 && (mode == Mode.WIRED || projectOnly)) projection.resetTouches()
                    }
                }
                launch {
                    wireless.touchResets.collect { key ->
                        if (key != 0 && (mode == Mode.WIRELESS || projectOnly)) projection.resetTouches()
                    }
                }
            }
        }

        switchMode(
            when {
                // 纯投屏页模式跟随实际活跃链路（2026-12-16 修复有线卡屏）：
                // 之前固定选无线 —— 首页从有线会话跳进来时，触摸投给 wireless.sendInput（无线没在跑，
                // 输入被丢）、decoder 只采 wireless.decoder（画面冻结）、声音出口也接不上，
                // 表现就是「有画面但卡死、没声、摸不了」。有线在跑必须选有线。
                projectOnly && wired.state.value.active -> Mode.WIRED
                projectOnly -> Mode.WIRELESS
                intent?.getBooleanExtra(EXTRA_WIRED, true) == false -> Mode.WIRELESS
                else -> Mode.WIRED
            },
        )

        // 纯投屏页：会话已在后台由首页起好，这里不再自动开始（无线也不 checkPlug）。
        if (!projectOnly) wired.checkPlug { plugged ->
            if (plugged && !autoStartOffered && mode == Mode.WIRED) {
                autoStartOffered = true
                runOnUiThread { startWired() }
            }
        }
    }

    /**
     * 通话声音在响时，车机音量键改成调通话音量（0.7.4 移植 OpenHC 0.3.8）。
     * 投屏页是通话时的前台窗口，物理音量键只派给它，所以必须在这里拦；其余按键照旧。
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (CallVolumeKeyHandler.handle(this, event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        com.qplay.app.floating.ProjectionRegistry.leave(this)
        runCatching { unregisterReceiver(usbAttachReceiver) }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // CarHome 只在界面 onResume/onPause 挂上（见 CarHome 头注）。没挂上的后果：手机 HiCar
        // 暂停投屏（用户点 HiCar 里的「车机」图标）时 CarHome 判定「不在前台，不用处理」，
        // 车机永远停在投屏页 —— 用户 2027-01-02 反馈的「HiCar 投屏回不到桌面」就是这个：
        // attach/detach 从接入起就没接线。
        CarHome.attach(this)
        // 用户可能在其他页面按过「旋转显示」：回到投屏页时重新同步一次方向。
        applyHiCarOrientation()
    }

    override fun onPause() {
        CarHome.detach(this)
        super.onPause()
    }

    /**
     * 投屏页（projectOnly）跟随系统旋转，才能让用户/车机转屏真正发生；
     * 会话在 onConfigurationChanged 里按新画布重建，手机原生重编码。
     * 非投屏页仍按 QPlay 的旋转设置锁定。
     */
    private fun applyHiCarOrientation() {
        if (projectOnly) {
            // 投屏画布的方向由「设置 → 屏幕方向」(screenOrientation) 决定，页面必须跟着画布，
            // 否则竖屏画布会落进横屏页面（用户 2026-12-05 反馈）。不能再用 projectionOrientation，
            // 那是页面偏好，二者曾经分叉。
            when (com.andrerinas.openheadunit.utils.Settings(this).screenOrientation.value) {
                com.andrerinas.openheadunit.utils.Settings.ScreenOrientation.LANDSCAPE.value,
                com.andrerinas.openheadunit.utils.Settings.ScreenOrientation.LANDSCAPE_REVERSE.value ->
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

                com.andrerinas.openheadunit.utils.Settings.ScreenOrientation.PORTRAIT.value,
                com.andrerinas.openheadunit.utils.Settings.ScreenOrientation.PORTRAIT_REVERSE.value ->
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

                else -> ScreenOrientationLock.apply(this, projectionScope = true)
            }
        } else {
            ScreenOrientationLock.apply(this, projectionScope = false)
        }
    }

    /** 首帧尺寸到达后，以真实画面方向为准再校一次（画布=手机编码尺寸）。 */
    private fun applyStreamOrientation(width: Int, height: Int) {
        if (!projectOnly || width <= 0 || height <= 0 || width == height) return
        val want = if (width > height) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (requestedOrientation != want) requestedOrientation = want
    }

    private fun switchMode(target: Mode) {
        if (target == mode && target == Mode.WIRED) {
            // 首次进入：只刷新按钮状态。
            updateModeButtons()
            return
        }
        if (target == mode) return
        // 切换前停掉另一种，避免两条链路同时占着解码器/音频。
        if (mode == Mode.WIRED && wired.state.value.active) wired.stop()
        if (mode == Mode.WIRELESS && wireless.state.value.active) wireless.stop()
        mode = target
        lastQr = null
        qrImage.visibility = View.GONE
        if (::qrZoomHint.isInitialized) qrZoomHint.visibility = View.GONE
        projection.visibility = View.GONE
        attachDecoder(null)
        updateModeButtons()
        if (mode == Mode.WIRED) {
            hintText.text = "用 USB 数据线把手机接到车机。首次连接手机上会弹出授权/连接码。"
            // 预检在切到有线时先跑：没有 VPN 授权页就只显示卡片，不让用户去点一个必然失败的连接。
            prepareWired()
            renderWired(wired.state.value)
        } else {
            hintText.text = wirelessHint()
            hideVpnCard()
            renderWireless(wireless.state.value)
        }
        updateAddressButton()
    }

    private fun updateModeButtons() {
        wiredModeButton.alpha = if (mode == Mode.WIRED) 1f else 0.5f
        wirelessModeButton.alpha = if (mode == Mode.WIRELESS) 1f else 0.5f
    }

    private fun toggleConnection() {
        when (mode) {
            Mode.WIRED -> if (wired.state.value.active) wired.stop() else startWired()
            Mode.WIRELESS -> if (wireless.state.value.active) wireless.stop() else startWireless()
        }
    }

    // ---------------------------------------------------------------- 有线

    /**
     * 有线连接前置检查（2026-12-08 用户要求）。
     *
     * 部分车机 ROM 精简了 com.android.vpndialogs：VpnService.prepare() 照样返回 intent，
     * 但系统里没有 ConfirmDialog，拉起系统授权页要么抛 ActivityNotFoundException，要么弹一个
     * 与 QPlay 界面毫无关系的系统窗。改为在页面内预检：能授权才让「开始连接」走有线，
     * 不能授权时显示 QPlay 风格卡片并引导无线，全程不弹系统窗。
     */
    /**
     * 2026-12-10 修正误报：VpnService.prepare() 在「有授权页但没同意」时返回 intent，
     * VpnConsent.check() 据此返回 NeedsUserConsent —— 这是正常的首次授权状态，不是
     * 「系统没有授权页」。只有 Unavailable 才是真的不能用。旧实现只认 Granted，
     * 于是在 K20 Pro 这种有授权页的设备上也报「没有可用的 VPN 授权页」。
     *
     * 这里允许 NeedsUserConsent 继续建连：ConnectionController.beginAttempt() 会截获并
     * 发 VpnConsentRequired 提示，届时由 [startWired] 走系统授权页。
     *
     * 2026-12-13：走用户态协议栈（[WiredRoute.userStack]）时根本不需要 VPN，以上限制全部不适用。
     */
    private fun wiredVpnUsable(): Boolean = VpnConsent.check(this) !is VpnConsent.Status.Unavailable

    /** 这次有线走哪条路：设置 + VPN 授权一起决定，和 [ConnectionController.beginAttempt] 同一个函数。 */
    private fun wiredRoute(): WiredRoute =
        WiredRoutePolicy.decide(WiredNetworkPreferences(this).mode, VpnConsent.isGranted(this))

    private fun showVpnCard(reason: String) {
        vpnCardMessage.text = reason
        vpnCard.visibility = View.VISIBLE
        action.visibility = View.GONE
        statusText.visibility = View.GONE
        pinText.visibility = View.GONE
        qrImage.visibility = View.GONE
        qrZoomHint.visibility = View.GONE
    }

    private fun hideVpnCard() {
        vpnCard.visibility = View.GONE
        action.visibility = View.VISIBLE
        statusText.visibility = View.VISIBLE
    }

    /** 进入有线模式/插线自动开始时调用；返回 true 表示可以继续建连。 */
    private fun prepareWired(): Boolean {
        // 用户态协议栈档完全不碰 VPN：没有授权页也能有线（2026-12-13 移植 OpenHC 用户态协议栈）。
        if (wiredRoute().userStack) {
            hideVpnCard()
            return true
        }
        // VPN 授权是持久的：拿到一次之后 check 一直返回 Granted，不会反复打扰。
        if (wiredVpnUsable()) {
            hideVpnCard()
            return true
        }
        showVpnCard("这台车机没有可用的 VPN 授权页，TUN 方式用不了。可点「改用免 VPN 方式连接」（用户态协议栈，不需授权），或切到「无线（热点）」扫码连接。")
        return false
    }

    /** 有线 VPN 系统授权页（2026-12-10）：NeedsUserConsent 时拉起，同意后再建连。 */
    private val vpnConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == android.app.Activity.RESULT_OK) beginWired()
        }

    private fun startWired() {
        if (!prepareWired()) return
        // 用户态协议栈：不查授权、不弹系统页，直接建连。
        if (wiredRoute().userStack) {
            beginWired()
            return
        }
        when (val consent = VpnConsent.check(this)) {
            VpnConsent.Status.Granted -> beginWired()
            is VpnConsent.Status.NeedsUserConsent -> vpnConsentLauncher.launch(consent.intent)
            is VpnConsent.Status.Unavailable -> showVpnCard("这台车机没有可用的 VPN 授权页：${consent.reason}。可点「改用免 VPN 方式连接」，不需授权。")
        }
    }

    private fun beginWired() {
        ContextCompat.startForegroundService(this, Intent(this, ConnectionService::class.java))
        wired.start()
    }

    // ---------------------------------------------------------------- 无线

    private fun startWireless() {
        // 车机自带热点模式：先确认车机热点真的开着（有热点网口的地址），否则手机永远连不上，
        // 与其等手机认证完再失败，不如现在就把原因说清楚。
        if (WirelessPreferences(this).carHotspot) {
            val hotspotAddr = runCatching {
                com.qplay.app.ApServiceInjector.resolveHotspotAddress(this)
            }.getOrNull()
            if (hotspotAddr == null) {
                hintText.text = "没找到车机热点：请先在车机设置里打开热点，名称/密码要与「连接设置 → 车载热点」一致"
                Toast.makeText(this, "没找到车机热点，请先在车机设置里打开", Toast.LENGTH_LONG).show()
                return
            }
        }
        val missing = WirelessPermissions.missing(Build.VERSION.SDK_INT) { granted(it) }
        if (missing.isEmpty()) {
            beginWireless()
            return
        }
        val request = LinkedHashSet<String>()
        // 安卓 12/12L 上精确位置要和大致位置一起申请，系统框里才给「精确」选项。
        request += missing
        if (Build.VERSION.SDK_INT < 33) request += Manifest.permission.ACCESS_COARSE_LOCATION
        if (Build.VERSION.SDK_INT >= 31) request += WirelessPermissions.BLUETOOTH_ADVERTISE
        permissionLauncher.launch(request.toTypedArray())
    }

    private fun beginWireless() {
        // WirelessService 会自己进前台；这里只负责把调度器拉起来。
        ContextCompat.startForegroundService(
            this,
            Intent(this, com.qplay.hicar.wireless.WirelessService::class.java),
        )
        wireless.start()
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- 渲染

    private fun attachDecoder(decoder: VideoDecoder?) {
        projection.attachDecoder(decoder)
        projection.visibility = if (decoder != null) View.VISIBLE else View.GONE
    }

    /**
     * 2026-12-05 用户反馈：HiCar 横屏时画面是「竖屏显示在横屏里」，再顺时针转 90° 才正常。
     * 手机端常按自己的固定方向编码，与车机画布方向不一致时，把画面顺时针转 90°，
     * 再等比放大填满整块画面，避免旋转后留下黑边。
     */
    /**
     * 2026-12-05 用户反馈（第二轮）：HiCar 投屏画面仍是「竖屏显示在横屏里」并拉伸，
     * 原因是手机端按会话建立时协商的画布方向编码，之后车机转屏它并不知道。
     * 只旋转 View 救不回来 —— 正确做法与 CarLink 一致：方向变化时重建会话，
     * 让手机按新的横/竖画布重新协商、重新编码。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyHiCarOrientation()
        val landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        val previous = lastLandscape
        lastLandscape = landscape
        if (previous == null || previous == landscape) return
        // 刚打开投屏页时系统可能还在落定方向，别把这次当成「用户转屏」。
        if (SystemClock.elapsedRealtime() - createdAt < 2000) return
        if (mode == Mode.WIRELESS && wireless.state.value.active) {
            restarting = true
            statusText.text = "正在按新的画面方向重新连接…"
            wireless.stop()
            lifecycleScope.launch {
                delay(450)
                if (!isFinishing && !isDestroyed) wireless.start()
            }
        } else if (mode == Mode.WIRED && wired.state.value.active) {
            restarting = true
            statusText.text = "正在按新的画面方向重新连接…"
            wired.stop()
            lifecycleScope.launch {
                delay(450)
                if (!isFinishing && !isDestroyed) wired.start()
            }
        }
    }

    private fun renderWired(state: ConnectionUiState) {
        // 有线不可用（VPN 授权页缺失）时状态由卡片接管，别让状态机文字盖回去。
        if (vpnCard.visibility == View.VISIBLE) return
        if (state.active) restarting = false
        projection.setVideoSize(state.videoWidth, state.videoHeight)
        applyStreamOrientation(state.videoWidth, state.videoHeight)
        val projecting = state.phase == Phase.PROJECTING
        overlay.visibility = if (projectOnly || (projecting && state.firstFrame)) View.GONE else View.VISIBLE
        projection.visibility = if (projecting) View.VISIBLE else View.GONE
        // 转屏重建会话时 active 会短暂变 false，不能据此退出投屏页（否则连接中被踢回首页）。
        if (projectOnly && !state.active && !restarting &&
            SystemClock.elapsedRealtime() - createdAt > 4000
        ) finish()

        qrImage.visibility = View.GONE
        qrZoomHint.visibility = View.GONE
        pinText.visibility = if (state.pinCode != null) View.VISIBLE else View.GONE
        pinText.text = state.pinCode.orEmpty()
        action.text = if (state.active) "停止" else "开始连接"

        val step = state.step?.let { " · ${wiredStepText(it)}" }.orEmpty()
        statusText.text = when {
            state.decoderProblem != null -> "解码器不可用：${state.decoderProblem}"
            state.notice != null -> wiredNoticeText(state.notice)
            projecting -> if (state.firstFrame) "投屏中" else "已连接，等待画面$step"
            state.pinCode != null -> "请在手机上输入连接码"
            else -> "${wiredPhaseText(state.phase)}$step"
        }
    }

    private fun updateAddressButton() {
        val wireless = mode == Mode.WIRELESS
        // 无线模式下始终显示蓝牙地址按钮，方便用户查看/修改
        addressButton.visibility = if (wireless) View.VISIBLE else View.GONE
        carHotspotCheck.visibility = if (wireless) View.VISIBLE else View.GONE
        externalBtCheck.visibility = if (wireless) View.VISIBLE else View.GONE
        usbAutoConnectCheck.visibility = if (wireless) View.GONE else View.VISIBLE
        tunModeCheck.visibility = if (wireless) View.GONE else View.VISIBLE
        clearPairingButton.visibility = if (wireless) View.GONE else View.VISIBLE
        val external = com.qplay.hicar.AppSettings(this).externalBluetooth
        addressButton.text = if (external) {
            "外置蓝牙：${com.qplay.hicar.usb.UsbBluetooth.status}"
        } else {
            "填写车机蓝牙地址"
        }
        refreshBandButton()
        updateHotspotConfigVisibility()
    }

    /**
     * 切换「使用外置 USB 蓝牙」：内置和外置是两颗不同的蓝牙控制器，地址与配对链路密钥都不同，
     * 所以切换时清掉旧通道保存的已连手机/手填地址/链路密钥（信任库按手机身份保留，不动）。
     */
    private fun applyExternalBluetoothChoice(checked: Boolean) {
        val settings = com.qplay.hicar.AppSettings(this)
        if (settings.externalBluetooth == checked) return
        com.qplay.hicar.usb.UsbBluetooth.forgetSavedConnections(this)
        settings.externalBluetooth = checked
        if (checked) {
            com.qplay.hicar.usb.UsbBluetooth.enable(this) { ok ->
                Toast.makeText(
                    this,
                    if (ok) "外置 USB 蓝牙已就绪" else "外置蓝牙未就绪：${com.qplay.hicar.usb.UsbBluetooth.status}",
                    Toast.LENGTH_LONG,
                ).show()
                updateAddressButton()
            }
        } else {
            com.qplay.hicar.usb.UsbBluetooth.stop()
        }
        if (::hintText.isInitialized && mode == Mode.WIRELESS) hintText.text = wirelessHint()
        updateAddressButton()
    }

    private fun updateHotspotConfigVisibility() {
        val show = mode == Mode.WIRELESS && WirelessPreferences(this).carHotspot
        hotspotConfigLayout.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun saveHotspotConfig() {
        val prefs = WirelessPreferences(this)
        val ssid = hotspotSsidInput.text?.toString()?.trim().orEmpty()
        val pwd = hotspotPwdInput.text?.toString()?.trim().orEmpty()
        prefs.carHotspotName = ssid
        prefs.carHotspotPassword = pwd
        // 同步到 Settings（连接设置页同口径）
        com.andrerinas.openheadunit.utils.Settings(this).apply {
            hotspotSsid = ssid
            hotspotPassword = pwd
        }
        if (mode == Mode.WIRELESS) hintText.text = wirelessHint()
    }

    private fun refreshBandButton() {
        val show = mode == Mode.WIRELESS && WirelessPreferences(this).carHotspot
        bandButton.visibility = if (show) View.VISIBLE else View.GONE
        val band = if (WirelessPreferences(this).carHotspotFiveGhz) "5G" else "2.4G"
        bandButton.text = "车机热点频段：$band（点此切换）"
    }

    private fun wirelessHint(): String = if (WirelessPreferences(this).carHotspot) {
        val name = WirelessPreferences(this).carHotspotName.ifBlank { "（未填名称）" }
        "车机热点：$name。请先在车机设置里打开它（名称/密码与「连接设置 → 车载热点」一致）；手机先与车机蓝牙配对，再用 HiCar 扫码。"
    } else {
        "先在车机系统设置里打开热点；把手机与车机蓝牙配对后，点「开始连接」用手机 HiCar 扫码（或输入连接码）。"
    }

    /**
     * 无线 HiCar 的网络有两条路：本机开本地热点（手机加入），或让手机加入车机自带热点。
     * 选「车机自带热点」时把连接设置里已保存的热点名称/密码同步过去，手机扫码后按它加入。
     */
    private fun applyCarHotspotChoice(checked: Boolean) {
        val prefs = WirelessPreferences(this)
        if (checked) {
            val settings = com.andrerinas.openheadunit.utils.Settings(this)
            if (prefs.carHotspotName.isBlank() || prefs.carHotspotPassword.isBlank()) {
                if (settings.hotspotSsid.isNotBlank() && settings.hotspotPassword.isNotBlank()) {
                    prefs.carHotspotName = settings.hotspotSsid
                    prefs.carHotspotPassword = settings.hotspotPassword
                } else {
                    Toast.makeText(this, "先在「连接设置 → 车载热点」里填好热点名称和密码", Toast.LENGTH_LONG).show()
                }
            }
        }
        prefs.carHotspot = checked
        if (::hintText.isInitialized && mode == Mode.WIRELESS) hintText.text = wirelessHint()
        refreshBandButton()
        updateHotspotConfigVisibility()
        if (wireless.state.value.active) {
            wireless.stop()
            startWireless()
        }
    }

    /** 外置 USB 蓝牙状态与 dongle 信息（外置模式下手填地址不生效）。 */
    private fun showExternalBluetoothInfo() {
        val usb = com.qplay.hicar.usb.UsbBluetooth
        val detail = usb.info
        val message = buildString {
            append("状态：").append(usb.status).append('\n')
            append("接收器：").append(usb.dongleText ?: "未找到").append('\n')
            append("蓝牙地址：").append(usb.bdAddress ?: "-").append('\n')
            if (detail != null) {
                append("HCI：").append(usb.hciVersionText(detail.hciVersion))
                    .append("，厂商：").append(usb.manufacturerText(detail.manufacturer))
                    .append("，ACL MTU：").append(detail.aclMtu).append('\n')
            }
            append("已配对手机：").append(usb.pairedAddresses(this@HiCarActivity).size).append(" 台\n\n")
            append("外置模式下车机身份就是 dongle 的地址，手填地址不生效。")
        }
        AlertDialog.Builder(this)
            .setTitle("外置 USB 蓝牙")
            .setMessage(message)
            .setPositiveButton("关闭", null)
            .setNeutralButton("重新初始化") { _, _ -> usb.enable(this) { updateAddressButton() } }
            .show()
    }

    /** 无线要车机本机蓝牙地址；系统里读不到时让车主手填（手机扫码后按这个地址回连）。 */
    private fun editBluetoothAddress() {
        val input = EditText(this).apply {
            setText(AppSettings(this@HiCarActivity).manualBluetoothAddress.orEmpty())
            hint = "AA:BB:CC:DD:EE:FF"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("车机蓝牙地址")
            .setMessage(
                "无线 HiCar 需要车机本机的蓝牙地址（手机扫码后按这个地址回连）。\n\n" +
                    "在车机的「设置 → 关于本机 / 状态信息」里能看到，形如 AA:BB:CC:DD:EE:FF。",
            )
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val normalized = BluetoothAddressPolicy.normalize(input.text.toString())
                if (normalized == null) {
                    Toast.makeText(this, "地址格式不对：应为 AA:BB:CC:DD:EE:FF", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                AppSettings(this).manualBluetoothAddress = normalized
                updateAddressButton()
                if (wireless.state.value.active) {
                    wireless.stop()
                    startWireless()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderWireless(state: WirelessUiState) {
        if (state.active) restarting = false
        val proj = state.projection
        projection.setVideoSize(proj.videoWidth, proj.videoHeight)
        applyStreamOrientation(proj.videoWidth, proj.videoHeight)
        val projecting = state.phase == WirelessPhase.PROJECTING
        overlay.visibility = if (projectOnly || (projecting && proj.firstFrame)) View.GONE else View.VISIBLE
        projection.visibility = if (projecting) View.VISIBLE else View.GONE
        // 转屏重建会话时 active 会短暂变 false，不能据此退出投屏页（否则连接中被踢回首页）。
        if (projectOnly && !state.active && !restarting &&
            SystemClock.elapsedRealtime() - createdAt > 4000
        ) finish()

        val qr = state.qrCode.takeIf { state.phase == WirelessPhase.WAITING_FOR_SCAN }
        if (qr != lastQr) {
            lastQr = qr
            if (qr != null) {
                // 2027-01-02 用户反馈：留着位图供点按放大（QrZoomDialog），提示语跟着显隐。
                lastQrBitmap = qrBitmap(qr, 960)
                qrImage.setImageBitmap(lastQrBitmap)
                qrImage.visibility = View.VISIBLE
                qrZoomHint.visibility = View.VISIBLE
            } else {
                qrImage.visibility = View.GONE
                qrImage.setImageDrawable(null)
                qrZoomHint.visibility = View.GONE
            }
        }

        pinText.visibility = if (state.pinCode != null) View.VISIBLE else View.GONE
        pinText.text = state.pinCode.orEmpty()
        action.text = if (state.active) "停止" else "开始连接"

        val step = state.step?.let { " · ${wirelessStepText(it)}" }.orEmpty()
        // 2027-01-02 用户反馈：空闲时「自动连接手机」没生效的原因和对策要明显可见（缺悬浮窗权限等）。
        val hold = if (!state.active) state.autoHold else null
        val holdShown = hold != null && hold != AutoHold.READY &&
            hold != AutoHold.PAUSED_BY_USER && hold != AutoHold.WIRED_ACTIVE
        statusText.text = when {
            proj.decoderProblem != null -> "解码器不可用：${proj.decoderProblem}"
            state.notice != null -> wirelessNoticeText(state.notice)
            projecting -> if (proj.firstFrame) "投屏中" else "已连接，等待画面$step"
            state.phase == WirelessPhase.WAITING_FOR_SCAN -> "用手机的 HiCar 扫描二维码"
            state.pinCode != null -> "请在手机上输入连接码"
            holdShown -> "自动连接没生效。对策：${hold?.remedy ?: hold?.name}"
            else -> "${wirelessPhaseText(state.phase)}$step"
        }
        if (holdShown && statusText.text.startsWith("自动连接没生效")) {
            // 对策要明显：换警示色（页底是深色遮罩，用亮橙）。
            statusText.setTextColor(Color.parseColor("#FFB74D"))
        } else {
            statusText.setTextColor(Color.WHITE)
        }
    }

    private fun qrBitmap(content: String, size: Int): Bitmap {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    // ---------------------------------------------------------------- 文案

    private fun wiredPhaseText(phase: Phase): String = when (phase) {
        Phase.IDLE -> "未连接"
        Phase.PREPARING -> "准备中"
        Phase.WAITING_FOR_PHONE -> "请插上手机"
        Phase.USB_DEBUGGING_ON -> "请关掉手机的 USB 调试"
        Phase.WAITING_USB_PERMISSION -> "请在系统弹框里允许 USB 访问"
        Phase.CONFIRM_ON_PHONE -> "请在手机上确认连接"
        Phase.CONNECTING -> "正在连接"
        Phase.PAIRING -> "首次配对"
        Phase.PROJECTING -> "投屏中"
        Phase.STOPPING -> "正在断开"
        Phase.REPLUG_REQUIRED -> "请拔线等 5 秒再插"
    }

    private fun wiredStepText(step: Step): String = when (step) {
        Step.USB_PERMISSION_PHONE -> "手机端 USB 授权"
        Step.USB_PERMISSION_NETWORK -> "网络端 USB 授权"
        Step.SENDING_CAR_INFO -> "发送车机信息"
        Step.PHONE_SWITCH -> "等待手机切换"
        Step.PHONE_SWITCH_SLOW -> "手机切换较慢"
        Step.OPENING_NETWORK -> "建立网络"
        Step.WAITING_PHONE_LINK -> "等待手机连上"
        Step.HANDSHAKE -> "握手"
        Step.WAITING_AUTH -> "等待认证"
        Step.AUTHENTICATING -> "认证中"
        Step.DEVICE_SESSION -> "设备会话"
        Step.WAITING_PROJECTION -> "等待投屏"
        Step.NEGOTIATING -> "协商画面"
        Step.REPLUG_UNPLUG -> "请拔线"
        Step.REPLUG_WAIT -> "等待重新插入"
    }

    private fun wiredNoticeText(notice: Notice): String = when (notice) {
        Notice.IdentityMissing -> "缺少 HiCar 身份文件（identity），无法连接"
        is Notice.IdentityInvalid -> "身份文件不可用：${notice.reason}"
        Notice.VpnConsentRequired -> "需要允许 QPlay 使用 VPN 才能走 TUN；也可在首页把「有线网络方式」改成用户态协议栈（免 VPN）"
        is Notice.VpnUnavailable -> "VPN 不可用：${notice.reason}（可改用用户态协议栈，免 VPN）"
        is Notice.TrustStoreCorrupt -> "配对记录损坏：${notice.reason}"
        is Notice.TrustStoreUnavailable -> "配对记录不可用：${notice.reason}"
        is Notice.StartFailed -> "启动失败：${notice.reason}"
        is Notice.Ended -> "上次连接结束：${notice.cause}"
    }

    private fun wirelessPhaseText(phase: WirelessPhase): String = when (phase) {
        WirelessPhase.IDLE -> "未连接"
        WirelessPhase.PREPARING -> "准备中"
        WirelessPhase.WAITING_FOR_SCAN -> "等待手机扫码"
        WirelessPhase.CONNECTING -> "正在连接"
        WirelessPhase.PROJECTING -> "投屏中"
        WirelessPhase.STOPPING -> "正在断开"
    }

    private fun wirelessStepText(step: WirelessStep): String = when (step) {
        WirelessStep.BLUETOOTH_HANDSHAKE -> "蓝牙握手"
        WirelessStep.WAITING_AUTH -> "等待认证"
        WirelessStep.CONFIRM_ON_PHONE -> "请在手机上确认"
        WirelessStep.AUTH_PAIRING -> "首次配对"
        WirelessStep.AUTH_TRUSTED -> "免码回连"
        WirelessStep.NEGOTIATING_WIFI -> "协商网络"
        WirelessStep.SENDING_NETWORK -> "发送网络信息"
        WirelessStep.WAITING_PHONE_JOIN -> "等待手机加入热点"
        WirelessStep.WIFI_HANDSHAKE -> "网络握手"
        WirelessStep.DEVICE_SESSION -> "设备会话"
        WirelessStep.WAITING_PROJECTION -> "等待投屏"
        WirelessStep.NEGOTIATING_PROJECTION -> "协商画面"
    }

    private fun wirelessNoticeText(notice: WirelessNotice): String = when (notice) {
        WirelessNotice.IdentityMissing -> "缺少 HiCar 身份文件（identity），无法连接"
        is WirelessNotice.IdentityInvalid -> "身份文件不可用：${notice.reason}"
        WirelessNotice.BluetoothAddressMissing -> "读不到车机蓝牙地址：请在设置里手动填写"
        WirelessNotice.BluetoothUnsupported -> "这台车机不支持蓝牙，无法无线连接"
        WirelessNotice.BluetoothOff -> "请打开车机蓝牙"
        WirelessNotice.ExternalBluetoothStarting -> "外置 USB 蓝牙正在初始化，地址会自动出现，无需手填"
        is WirelessNotice.ExternalBluetoothFailed -> "外置 USB 蓝牙未就绪：${notice.reason}"
        WirelessNotice.HotspotUnsupported -> "这台车机是安卓 5.0 以下，用不了无线连接"
        WirelessNotice.WriteSettingsRequired -> "安卓 6～7 开热点要「修改系统设置」权限：已拉起系统设置页，打开后回来重试"
        is WirelessNotice.PermissionsDenied -> "缺少权限：${notice.missing.joinToString("、")}"
        WirelessNotice.WiredActive -> "有线连接正在进行，先停止有线再用无线"
        WirelessNotice.WiredOnly -> "设置里开着「只用数据线连接」，无线已关闭"
        is WirelessNotice.TrustStoreCorrupt -> "配对记录损坏：${notice.reason}"
        is WirelessNotice.TrustStoreUnavailable -> "配对记录不可用：${notice.reason}"
        is WirelessNotice.StartFailed -> "启动失败：${notice.reason}"
        is WirelessNotice.Ended -> "上次连接结束：${notice.cause}"
    }

    companion object {
        /** 首页 HiCar 面板传入：true/缺省 = 有线，false = 无线。 */
        const val EXTRA_WIRED = "hicar_wired"

        /** 首页面板点「打开 HiCar 投屏」时传 true：只显示画面，控制项都在首页。 */
        const val EXTRA_PROJECT_ONLY = "hicar_project_only"

        private const val VPN_REQUEST = 7
    }
}
