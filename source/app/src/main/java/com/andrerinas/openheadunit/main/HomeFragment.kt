package com.andrerinas.openheadunit.main

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.carlife.CarLifeManager
import com.andrerinas.openheadunit.carlife.CarLifeProjectionActivity
import com.andrerinas.openheadunit.carplay.CarPlayRuntime
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.icoca.IcocaProjectionActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.LogExporter
import com.andrerinas.openheadunit.utils.OwnScreenStart
import com.andrerinas.openheadunit.utils.ProjectionMode
import com.andrerinas.openheadunit.utils.ScreenOrientationLock
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.SystemHome
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButtonToggleGroup
import com.qplay.app.ApReusePrefs
import com.qplay.hicar.AppSettings
import com.qplay.hicar.AudioPreferences
import com.qplay.hicar.BluetoothAddressPolicy
import com.qplay.hicar.ConnectionService
import com.qplay.hicar.ConnectionUiState
import com.qplay.hicar.DeviceInfo
import com.qplay.hicar.HiCarActivity
import com.qplay.hicar.HiCarApp
import com.qplay.hicar.Phase
import com.qplay.hicar.WiredNetworkMode
import com.qplay.hicar.WiredNetworkPreferences
import com.qplay.hicar.WiredRoutePolicy
import com.qplay.hicar.WirelessPreferences
import com.qplay.hicar.wireless.WirelessNotice
import com.qplay.hicar.wireless.WirelessPermissions
import com.qplay.hicar.wireless.WirelessPhase
import com.qplay.hicar.wireless.WirelessService
import com.qplay.hicar.wireless.WirelessUiState
import io.github.gcbond.openhc.platform.net.VpnConsent
import io.github.gcbond.openhc.platform.media.AudioStreamChoice
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import androidx.activity.result.contract.ActivityResultContracts
import com.qplay.app.update.UpdatePromptController
import kotlinx.coroutines.launch

/**
 * The car's standby screen for QPlay.
 *
 * 结构（2026-12-03 重构）：
 *  · **一份布局**（`layout/fragment_home.xml`），横竖屏差异由 [applyResponsiveLayout] 在运行时决定。
 *    此前的 `layout-port/` 副本长期没跟上，竖屏下模式按钮与全部 Tab 在视图层级里根本不存在 ——
 *    那正是「代码里有、界面上没有」的根因。删掉副本后两者不可能再漂移。
 *  · **三种投屏模式各有自己的档位**：[applyModeVisibility] 决定显示哪些 Tab，
 *    [switchMode] 决定切过去时该起哪条链路（CarLink=ICCOA / CarLife=CarLife+ 无线或 AOA / CarPlay=无 MFi 硬件）。
 *  · 配对码的显隐完全由 [IcocaBridge.State.pinCode] 驱动（含 45 秒保留期），不再随阶段抖动。
 */
class HomeFragment : Fragment() {

    private val app get() = App.provide(requireContext())

    private lateinit var updateController: UpdatePromptController

    /** 当前投屏模式；[render] 据此决定哪些控件有意义。 */
    private var currentMode: ProjectionMode = ProjectionMode.CARLIFE

    /** WLAN 直连连续 10003（P2P 建链失败）计数，达到阈值后建议切换车载热点（见 [onCarLinkConnectFailed]）。 */
    private var p2pBringupFailStreak = 0

    /** 「建议切换车载热点」弹窗本进程只弹一次的守卫；重启应用后重置（用户可能改了主意）。 */
    private var p2pSuggestionShown = false

    /** 上一枚已画到屏幕上的配对码，用于「只在真的变了才记日志」。 */
    private var lastShownPin: String? = null

    /**
     * CarLife 有线「插线自动连接」接收器。只注册一次，切到无线 / 离开 CarLife 时注销。
     * 旧实现每次进 CarLife 都 registerReceiver 且从不注销，反复切 Tab 会叠出多个接收器。
     */
    private var carLifeUsbAttachReceiver: android.content.BroadcastReceiver? = null

    /** 注册接收器时使用的 Context；注销必须用同一个（Application Context 注销不掉 Activity 的注册）。 */
    private var carLifeUsbReceiverContext: Context? = null

    /**
     * onResume 兜底检查是否已经为「本次残留」记过日志。
     *
     * 残留（手机被上一次会话留在 AOA 配件模式）不是一次性事件：只要没拔插，每次回到首页都成立。
     * 没有这个标志就会每 1~2 秒刷一条警告，把真正有用的日志淹掉。设备消失（用户拔插）时复位。
     */
    private var aoaResidueLogged = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onResume() {
        super.onResume()
        // WiFi 站点 IP 可能在设置页/系统设置里变化，回到首页刷新一次（iCAR03，2026-11-28）。
        updateIpAddress()
        // 回到首页时恢复上次停留的 Tab（用户 2026-12-05：之前默认跳回 CarPlay）。
        hicarSelected = WirelessPreferences(requireContext()).homeHiCarTab
        setupModeSelection()
        logAoaResidueIfAny()
    }

    /**
     * 兜底诊断（2026-12-03）：当前模式是 CarLife、CarLife 已经没有活跃会话，但车机 host 侧仍
     * 枚举得到 0x18D1 —— 说明上一次会话把手机留在了 AOA 配件模式（AOA 没有「主机让设备退出
     * 配件模式」的命令，只能拔插线或等手机侧约 60s 超时）。
     *
     * 这里只记日志、不弹 Toast：每次回首页都弹太吵，交互提示交给用户主动切模式时的延迟复查。
     * 同一次残留只记一条，避免刷屏；设备真的消失（拔插过）后复位，下次残留还能再记。
     */
    private fun logAoaResidueIfAny() {
        val residue = currentMode == ProjectionMode.CARLIFE &&
            !CarLifeManager.isSessionActive() &&
            ProjectionArbiter.accessoryStillAttached(requireContext())
        if (residue) {
            if (!aoaResidueLogged) {
                aoaResidueLogged = true
                AppLog.w(
                    "HomeFragment: CarLife 无活跃会话，但手机仍停在 AOA 配件模式（vid=0x18D1）——" +
                        "USB 配件会话被上次会话占着，需拔插一次数据线才能恢复"
                )
            }
        } else {
            aoaResidueLogged = false
        }
    }

    /**
     * debug 全量日志包专用（正式包 BuildConfig.DEBUG=false，整段不执行）：
     * 1. 强制日志来源=LOGCAT、级别=VERBOSE，开局即启动全量 logcat 采集（所有 tag，含蓝牙栈/P2P/异常消息）；
     * 2. LogExporter.unlimitedRestarts=true，扛住某些 ROM 反复杀 logcat（exit=1）；
     * 3. 首页置顶一个「导出全量日志」按钮：停采集→落盘→恢复采集→分享，群友无 adb 也能一键发日志。
     * 日志默认落在 Android/data/com.qplay.app/files（文件管理器可达）。
     */
    /**
     * 自定义投屏 DPI：只允许纯数字输入，范围 120–640（SDK UCarConfig.setDpi 硬校验 120..640，
     * 超界会抛 InvalidParameterException，所以这里先挡住）。保存后下次连接生效。
     */
    private fun showCustomDpiDialog(
        btn: com.google.android.material.button.MaterialButton,
        refreshDpiLabel: () -> Unit
    ) {
        val ctx = requireContext()
        val current = app.settings.castDpi
        val input = android.widget.EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(
                android.text.InputFilter.LengthFilter(3),
                android.text.InputFilter { src, _, _, _, _, _ ->
                    val sb = StringBuilder()
                    for (c in src) if (c.isDigit()) sb.append(c)
                    sb.toString()
                }
            )
            hint = "120–640"
            setText(if (current in 120..640) current.toString() else "")
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(ctx, R.style.DarkAlertDialog)
            .setTitle("自定义 DPI（120–640）")
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                val raw = input.text?.toString()?.trim() ?: ""
                val v = raw.toIntOrNull()
                if (v == null || v < 120 || v > 640) {
                    Toast.makeText(ctx, "请输入 120–640 之间的整数", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                if (app.settings.castDpi != v) {
                    app.settings.castDpi = v
                    AppLog.i("Home: 投屏 DPI → $v（自定义，下次连接生效）")
                    refreshDpiLabel()
                }
                Toast.makeText(ctx, "已保存，断开重连后生效", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 首页底部提示：可在设置页选择车型（设备 profile）。仅追加一次（tag 去重）。 */
    private fun addProfileHint(view: View) {
        val root = view.findViewById<LinearLayout>(R.id.home_root) ?: return
        if (root.findViewWithTag<View>("profile_hint") != null) return
        val tv = TextView(requireContext()).apply {
            tag = "profile_hint"
            text = getString(R.string.home_profile_hint)
            setTextColor(ContextCompat.getColor(requireContext(), R.color.da_muted))
            textSize = 13f
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }
        root.addView(
            tv,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    /**
     * debug 全量日志（正式包不执行）：默认 `VERBOSE` + 本进程 `*:V` 常驻落盘采集 + 一键导出。
     *
     * <p>2026-12-31 起恢复常驻采集：车机 logd 环形缓冲仅 1MB 且被 VHAL 几秒刷满，只在点导出时
     * `logcat -d` 根本拿不到几十秒前的通话现场。采集加 `--pid=本进程` 过滤掉系统框架/VHAL 噪声，
     * 只保留 QPlay 进程内全量 V/D/I/W/E（含 SDK EasyLog），点首页按钮直接导出整段连续日志文件。
     */
    private fun setupDebugFullLog(view: View) {
        val ctx = requireContext().applicationContext
        app.settings.logSource = Settings.LogSource.LOGCAT
        // debug 版默认全量日志：AppLog 放开 V、SDK 日志不降噪不限流（SdkLogCapture），
        // 并常驻本进程 *:V 连续采集落盘（车机 logd 环形缓冲只有 1MB，事后 logcat -d 几秒前就被刷没了）。
        app.settings.exporterLogLevel = LogExporter.LogLevel.VERBOSE
        app.settings.exporterCaptureEnabled = true
        AppLog.init(app.settings, ctx)
        LogExporter.unlimitedRestarts = true
        if (LogExporter.isCapturing && LogExporter.currentLevel != LogExporter.LogLevel.VERBOSE) {
            LogExporter.stopCapture()
        }
        if (!LogExporter.isCapturing) {
            LogExporter.startCapture(ctx, LogExporter.LogLevel.VERBOSE)
        }
        val root = view.findViewById<LinearLayout>(R.id.home_root) ?: return
        val btn = Button(requireContext()).apply {
            text = "导出全量日志（debug）"
            isAllCaps = false
            setOnClickListener {
                val c = requireContext()
                val f = LogExporter.saveLogToPublicFile(c.applicationContext, LogExporter.LogLevel.VERBOSE)
                if (f != null) {
                    Toast.makeText(c, "日志已导出：${f.absolutePath}", Toast.LENGTH_LONG).show()
                    LogExporter.shareLogFile(c, f)
                } else {
                    Toast.makeText(c, "导出失败：暂无日志，请先复现问题", Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(
            btn, 0,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    // ------------------------------------------------------------------
    // 响应式：一份布局，两种排布
    // ------------------------------------------------------------------

    /**
     * 竖屏 / 窄屏下把「左右并排」的两行降级成上下堆叠，并收一点留白与字号。
     *
     * 判据用 `screenWidthDp < 600`：车机横屏面板普遍 ≥ 960dp，手机竖屏 411dp（1080/2.625），
     * 两者不会误判。因为布局只有一份，这里只调 orientation 与 LayoutParams，
     * 不碰任何 id —— 也就不会出现「某个方向少几个控件」。
     */
    private fun applyResponsiveLayout(view: View) {
        val cfg = resources.configuration
        val narrow = cfg.screenWidthDp < 600
        // 横屏车机可用高度很小（1080x2340 手机横过来只有 393dp），30sp 的大标题 + 两段
        // 说明会把整张卡片顶出首屏 —— 横屏时单独走「紧凑」档（2026-12-03）。
        val short = cfg.screenHeightDp < 520
        val pad = dp(if (short) 14 else if (narrow) 16 else 24)
        view.findViewById<View>(R.id.home_root)?.setPadding(pad, pad, pad, pad)

        view.findViewById<TextView>(R.id.headline)?.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            if (short) 21f else if (narrow) 24f else 30f
        )
        view.findViewById<TextView>(R.id.description)?.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            if (short) 13f else if (narrow) 14f else 16f
        )
        view.findViewById<TextView>(R.id.pairing_code)?.setTextSize(
            TypedValue.COMPLEX_UNIT_SP, if (narrow) 44f else 48f
        )

        // 横屏（可用高 < 520dp）时把品牌 slogan 整块收起来：393dp 的高度里，标题 + 两段
        // 说明要吃掉 250dp，剩下的空间连「选择投屏模式」都露不出来。车机横屏是常态，
        // slogan 没必要常驻；卡片和操作区才是要看的（2026-12-03）。
        view.findViewById<View>(R.id.headline)?.visibility = if (short) View.GONE else View.VISIBLE
        view.findViewById<View>(R.id.description)?.visibility = if (short) View.GONE else View.VISIBLE

        // 横屏再把 2×2 操作区压成 1×4：两行按钮在 393dp 高度里要吃掉 160dp，
        // 压成一行多出的 80dp 正好够卡片露出「状态 + 打开投屏」。
        view.findViewById<LinearLayout>(R.id.action_row_1)?.let { row1 ->
            val row2 = view.findViewById<LinearLayout>(R.id.action_row_2)
            if (short && row2 != null && row2.visibility == View.VISIBLE && row2.childCount > 0) {
                val moved = (0 until row2.childCount).map { row2.getChildAt(it) }
                row2.removeAllViews()
                moved.forEach { child ->
                    (child.layoutParams as LinearLayout.LayoutParams).apply {
                        width = 0
                        weight = 1f
                        marginStart = dp(8)
                        topMargin = 0
                    }
                    row1.addView(child)
                }
                row2.visibility = View.GONE
            }
        }

        // 状态 / 配对码 / 赞赏码：宽屏左右，窄屏上下。
        view.findViewById<LinearLayout>(R.id.status_qr_row)?.let { row ->
            val statusCol = row.findViewById<View>(R.id.status_col)
            val qrCol = row.findViewById<View>(R.id.qr_col)
            if (narrow) {
                row.orientation = LinearLayout.VERTICAL
                (statusCol.layoutParams as LinearLayout.LayoutParams).apply {
                    width = LinearLayout.LayoutParams.MATCH_PARENT
                    weight = 0f
                }
                (qrCol.layoutParams as LinearLayout.LayoutParams).apply {
                    width = LinearLayout.LayoutParams.MATCH_PARENT
                    weight = 0f
                    marginStart = 0
                    topMargin = dp(16)
                }
            } else {
                row.orientation = LinearLayout.HORIZONTAL
                (statusCol.layoutParams as LinearLayout.LayoutParams).apply {
                    width = 0
                    weight = 1f
                }
                (qrCol.layoutParams as LinearLayout.LayoutParams).apply {
                    width = 0
                    weight = 1f
                    marginStart = dp(24)
                    topMargin = 0
                }
            }
        }

        // IP 卡 / 连接指南：宽屏并排，窄屏堆叠。
        view.findViewById<LinearLayout>(R.id.info_row)?.let { row ->
            val ip = row.findViewById<View>(R.id.ip_card)
            val guide = row.findViewById<View>(R.id.guide_card)
            if (narrow) {
                row.orientation = LinearLayout.VERTICAL
                (ip.layoutParams as LinearLayout.LayoutParams).apply {
                    width = LinearLayout.LayoutParams.MATCH_PARENT
                    weight = 0f
                }
                (guide.layoutParams as LinearLayout.LayoutParams).apply {
                    width = LinearLayout.LayoutParams.MATCH_PARENT
                    weight = 0f
                    marginStart = 0
                    topMargin = dp(12)
                }
            } else {
                row.orientation = LinearLayout.HORIZONTAL
                (ip.layoutParams as LinearLayout.LayoutParams).apply {
                    width = 0
                    weight = 1f
                }
                (guide.layoutParams as LinearLayout.LayoutParams).apply {
                    width = 0
                    weight = 1f
                    marginStart = dp(16)
                    topMargin = 0
                }
            }
        }

        // 热点两颗按钮在窄屏上太窄：直接竖排。
        view.findViewById<LinearLayout>(R.id.hotspot_row)?.let { row ->
            if (narrow) {
                row.orientation = LinearLayout.VERTICAL
                for (i in 0 until row.childCount) {
                    val lp = row.getChildAt(i).layoutParams as LinearLayout.LayoutParams
                    lp.width = LinearLayout.LayoutParams.MATCH_PARENT
                    lp.weight = 0f
                    if (i > 0) {
                        lp.marginStart = 0
                        lp.topMargin = dp(8)
                    }
                }
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------
    // 三模式选择
    // ------------------------------------------------------------------

    /** 三模式选择（CarLink / CarLife / CarPlay）：切换即持久化 + 换档位 + 起对应链路。 */
    private fun setupModeSelection() {
        currentMode = ProjectionMode.current(requireContext())
        updateModeHint(currentMode)
        // 2026-12-05：HiCar Tab 选中时只能亮 HiCar，不能因为 onResume 又把 CarPlay 点亮。
        if (hicarSelected) {
            highlightHiCarButton(true)
            applyHiCarVisibility()
        } else {
            highlightModeButton(currentMode)
            applyModeVisibility(currentMode)
        }
        // 必须重画一次：onCreateView 之后的第一次 render 发生在 onResume 之前，那时 currentMode
        // 还是默认值 CARLIFE —— 只改高亮不重画的话，重启后会出现「模式按钮选的是 CarLife、
        // 状态和按钮却是 CarLink 的」，看起来就是「选中的模式没保存」。
        render(app.icocaBridge.state.value)

        bindModeCards()
        view?.findViewById<View>(R.id.mode_carlink)?.setOnClickListener {
            switchMode(ProjectionMode.CARLINK)
        }
        view?.findViewById<View>(R.id.mode_carlife)?.setOnClickListener {
            switchMode(ProjectionMode.CARLIFE)
        }
        view?.findViewById<View>(R.id.mode_carplay)?.setOnClickListener {
            switchMode(ProjectionMode.CARPLAY)
        }
        // CarLife 无线 / 有线小 Tab（2026-12-18）：与 CarLink 的 link_mode_tabs 同款式，
        // 但读 Settings.carlifeWired，不跟随 CarLink 的全局通道偏好。
        view?.findViewById<MaterialButtonToggleGroup>(R.id.carlife_link_tabs)?.let { tabs ->
            tabs.check(if (app.settings.carlifeWired) R.id.carlife_link_wired else R.id.carlife_link_wireless)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val wantWired = checkedId == R.id.carlife_link_wired
                if (app.settings.carlifeWired == wantWired) return@addOnButtonCheckedListener
                if (!wantWired) WirelessCapabilityNotice.showOnce(requireContext())
                switchCarLifeLinkChannel(wantWired)
            }
        }
        // HiCar 是第三种连接方式的 Tab（2026-12-05）：
        // 选它不跳页，而是把连接设置（有线/无线、车机热点、频段、蓝牙地址）直接展开在首页，
        // 只有真正投屏时才进全屏页 —— 与 CarLink/CarPlay「首页配置 + 独立投屏页」保持一致。
        view?.findViewById<View>(R.id.mode_hicar)?.setOnClickListener {
            selectHiCar()
        }
        setupHicarPanel()
        // 通道门禁与无线自动发现（2026-12-18）：有线只在 CarLife 档注册插线自动连接；
        // 无线档在首页就挂发现，重启应用/从设置页回来都能自动连。
        syncCarLifeUsbAutoConnect()
        if (!hicarSelected && currentMode == ProjectionMode.CARLIFE &&
            CarLifeManager.restartAfterOrientationChange
        ) {
            // 旋转显示导致的重建：旧会话已在旋转时断开，这里按新方向重新起链（无线/有线都走）。
            CarLifeManager.restartAfterOrientationChange = false
            AppLog.i("HomeFragment: 旋转显示后按新画布重新发起 CarLife 连接")
            CarLifeManager.init(requireContext().applicationContext)
            CarLifeManager.startConnect(wireless = !app.settings.carlifeWired)
            if (!app.settings.carlifeWired) warnCarLifeOffline()
        } else if (!hicarSelected && currentMode == ProjectionMode.CARLIFE && !app.settings.carlifeWired) {
            startCarLifeWirelessIfIdle()
        }
    }

    /** 是否选中了 HiCar Tab（它不属于 ProjectionMode，单独记）。 */
    private var hicarSelected = false

    /** 已经因为「投屏中」跳过一次全屏页，避免重复打开。 */
    private var hicarProjectionOpened = false

    /** 无线 HiCar 的运行时权限：齐了再真正开始。 */
    private val hicarPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) {
            beginHiCarWireless()
        } else {
            Toast.makeText(requireContext(), "缺少权限，无法开始 HiCar 无线连接", Toast.LENGTH_LONG).show()
        }
    }

    /** 有线 HiCar 的 VPN 授权：在首页拉系统授权页，同意后直接建连，不再跳冗余配置页。 */
    private val hicarVpnLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            beginHiCarWired()
        } else {
            Toast.makeText(requireContext(), "未授予 VPN 权限，无法用数据线连接", Toast.LENGTH_LONG).show()
        }
    }

    /** 安卓 6~7.1 无线的「修改系统设置」授权页：appop 权限，不走运行时弹窗，回来后检查再继续。 */
    private val hicarWriteSettingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val ctx = context ?: return@registerForActivityResult
        if (android.provider.Settings.System.canWrite(ctx.applicationContext)) {
            beginHiCarWireless()
        } else {
            Toast.makeText(ctx, "未授予「修改系统设置」权限，无法开热点；到系统设置里手动允许后重试", Toast.LENGTH_LONG).show()
        }
    }

    private fun selectHiCar() {
        hicarSelected = true
        WirelessPreferences(requireContext()).homeHiCarTab = true
        // 严格互斥：进 HiCar tab 先停 CarLink（ICCOA）链路，否则手机端继续弹 CarWith 配对、
        // 占着蓝牙/Wi-Fi，用户看到的就是「点 HiCar 却唤醒了 CarLink」（2026-12-10 用户反馈）。
        if (app.icocaBridge.isStarted) {
            app.icocaBridge.disconnectSession()
            AppLog.i("HomeFragment: 进入 HiCar Tab —— 已停掉 CarLink(ICCOA) 链路")
        }
        // CarLife 有线同样独占 AOA；进入 HiCar 时不能只换界面而留下后台 USB 会话。
        if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) {
            runCatching { CarLifeManager.disconnect() }
            AppLog.i("HomeFragment: 进入 HiCar Tab —— 已停掉 CarLife 有线链路")
        }
        // 仅选择 CarLife 也会先占有仲裁租约；即使尚未打开投屏，进 HiCar 同样必须归还。
        ProjectionArbiter.release(ProjectionMode.CARLIFE)
        // HiCar 下不保留 CarLife 有线插线自动连接。
        syncCarLifeUsbAutoConnect()
        highlightHiCarButton(true)
        applyHiCarVisibility()
        refreshHicarOptions()
        // 每次进入 HiCar Tab 重新检测原车 HiCar（用户可能刚停用/恢复）。
        refreshNativeHiCarWarning()
        (requireActivity().application as? HiCarApp)?.let { renderHiCarInline(it.wireless.state.value) }
        AppLog.i("HomeFragment: HiCar tab selected")
    }

    /** HiCar Tab 的可见性收口：收起 CarLink/CarLife 的档位字段，只显示 HiCar 面板。 */
    private fun applyHiCarVisibility() {
        val v = view ?: return
        v.findViewById<View>(R.id.block_link_mode)?.visibility = View.GONE
        v.findViewById<View>(R.id.link_mode_tabs)?.visibility = View.GONE
        v.findViewById<View>(R.id.carlife_link_tabs)?.visibility = View.GONE
        v.findViewById<View>(R.id.carlink_wifi_tabs)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_resolution)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_fps)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_codec)?.visibility = View.GONE
        v.findViewById<View>(R.id.block_carlink_band)?.visibility = View.GONE
        v.findViewById<View>(R.id.hotspot_notice)?.visibility = View.GONE
        v.findViewById<View>(R.id.hotspot_row)?.visibility = View.GONE
        v.findViewById<View>(R.id.link_action_row)?.visibility = View.GONE
        v.findViewById<View>(R.id.open_projection_button)?.visibility = View.GONE
        // CarLink 的状态/二维码区不能在 HiCar Tab 下露出（否则显示「等待插入数据线」）。
        v.findViewById<View>(R.id.status_qr_row)?.visibility = View.GONE
        v.findViewById<View>(R.id.hint_text)?.visibility = View.GONE
        v.findViewById<View>(R.id.mode_hint)?.let { (it as TextView).text = getString(R.string.hicar_hint_common) }
        v.findViewById<View>(R.id.block_hicar)?.visibility = View.VISIBLE
        updateGuideCard()
    }

    /** 模式卡内容绑定：一份 item_mode_card.xml 渲染四种投屏模式。 */
    private fun bindModeCards() {
        val v = view ?: return
        val specs = listOf(
            Quad(R.id.mode_carlink, R.drawable.qp_ic_mode_cast, R.string.mode_carlink, R.string.mode_carlink_sub),
            Quad(R.id.mode_carlife, R.drawable.qp_ic_mode_phone, R.string.mode_carlife, R.string.mode_carlife_sub),
            Quad(R.id.mode_hicar, R.drawable.qp_ic_mode_car, R.string.mode_hicar, R.string.mode_hicar_sub),
            Quad(R.id.mode_carplay, R.drawable.qp_ic_mode_play, R.string.mode_carplay, R.string.mode_carplay_sub),
        )
        specs.forEach { (id, icon, title, sub) ->
            v.findViewById<View>(id)?.let { card ->
                card.findViewById<ImageView>(R.id.modeIcon)?.setImageResource(icon)
                card.findViewById<TextView>(R.id.modeTitle)?.setText(title)
                card.findViewById<TextView>(R.id.modeSub)?.setText(sub)
            }
        }
    }

    private data class Quad(val id: Int, val icon: Int, val title: Int, val sub: Int)

    private fun highlightHiCarButton(on: Boolean) {
        view?.findViewById<View>(R.id.mode_hicar)?.isSelected = on
        if (on) {
            listOf(R.id.mode_carlink, R.id.mode_carlife, R.id.mode_carplay).forEach { id ->
                view?.findViewById<View>(id)?.isSelected = false
            }
        }
    }

    private fun setupHicarPanel() {
        val v = view ?: return
        val prefs = WirelessPreferences(requireContext())

        // 2026-12-08 用户要求：连接方式与无线档位直接放在 HiCar Tab 下，
        // 与 CarLink 的帧率/画质选择一致，不再跳独立配置页。
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_link_tabs)?.let { tabs ->
            tabs.check(if (prefs.hicarWired) R.id.hicar_link_wired else R.id.hicar_link_wireless)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val wired = checkedId == R.id.hicar_link_wired
                if (prefs.hicarWired == wired) return@addOnButtonCheckedListener
                if (!wired) WirelessCapabilityNotice.showOnce(requireContext())
                // 切通道先停掉两条会话：旧的只停无线，切到无线档时有线会话还在后台占解码器/音频。
                val app = requireActivity().application as? HiCarApp
                app?.wireless?.takeIf { it.state.value.active }?.stop()
                app?.connection?.takeIf { it.state.value.active }?.stop()
                hicarProjectionOpened = false
                prefs.hicarWired = wired
                AppLog.i("HomeFragment: HiCar 连接方式 → ${if (wired) "有线(USB)" else "无线"}")
                refreshHicarOptions()
            }
        }
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_wifi_tabs)?.let { tabs ->
            // 0.7.1：名称/密码已内联在本页，选「车机热点」不再要求先配好凭证。
            tabs.check(if (prefs.carHotspot) R.id.hicar_wifi_hotspot else R.id.hicar_wifi_direct)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val hotspot = checkedId == R.id.hicar_wifi_hotspot
                if (hotspot && prefs.carHotspotSettings() == null) {
                    // 先试从「连接设置 → 车载热点」同步一份；还没有就保持选中，
                    // 提示用户直接在下方内联填写（不再强制弹回 WLAN 直连）。
                    val settings = Settings(requireContext())
                    if (settings.hotspotSsid.isNotEmpty() && settings.hotspotPassword.length >= 8) {
                        prefs.carHotspotName = settings.hotspotSsid
                        prefs.carHotspotPassword = settings.hotspotPassword
                    } else {
                        Toast.makeText(requireContext(), R.string.hicar_hotspot_fill_inline, Toast.LENGTH_LONG).show()
                    }
                }
                // 互斥：WLAN 直连关掉车机热点，车机热点关掉直连。
                prefs.carHotspot = hotspot
                prefs.wifiDirect = !hotspot
                (requireActivity().application as? HiCarApp)?.wireless?.takeIf { it.state.value.active }?.stop()
                AppLog.i("HomeFragment: HiCar 无线方式 → ${if (hotspot) "车机热点" else "WLAN 直连(P2P)"}")
                refreshHicarOptions()
            }
        }
        v.findViewById<Button>(R.id.hicar_open_button)?.setOnClickListener { toggleHiCar() }
        setupHicarInlineConfig()
        // 频段（0.7.2 从设置页搬来）：只在无线 + 车机热点档显示，随 hicar_hotspot_config 收展。
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_band_tabs)?.let { tabs ->
            tabs.check(if (prefs.carHotspotFiveGhz) R.id.hicar_band_5 else R.id.hicar_band_24)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val five = checkedId == R.id.hicar_band_5
                if (prefs.carHotspotFiveGhz == five) return@addOnButtonCheckedListener
                prefs.carHotspotFiveGhz = five
                AppLog.i("HomeFragment: HiCar 车机热点频段 → ${if (five) "5G" else "2.4G"}")
                // 频段参与建网协商：会话在跑时先停掉，保证下次按新频段协商（同设置页口径）。
                val app = requireActivity().application as? HiCarApp
                val wasActive = app?.wireless?.state?.value?.active == true
                if (wasActive) app?.wireless?.stop()
                Toast.makeText(
                    requireContext(),
                    if (wasActive) "频段已切换，已停止当前连接，请重新连接" else "频段已切换，下次连接生效",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        setupHicarAudioButtons()
        setupHicarWiredNetButton()
        startHiCarInlineWatch()
        refreshHicarOptions()
        refreshNativeHiCarWarning()
    }

    /**
     * 原车 HiCar 冲突提示（2026-12-09 用户要求）。
     * 部分车机 ROM 自带原厂 HiCar（如 com.mengbo.huaweihicar、com.huawei.hicar 等），
     * 它会抢占蓝牙配对与连接码通道，导致 QPlay 的 HiCar 一直连不上。
     * 这里扫描已安装的系统应用，命中即给出醒目提示 + 可直接执行的 adb 停用命令；
     * 用户停用（packageManager 不再 enabled）后卡片自动消失。
     */
    private fun refreshNativeHiCarWarning() {
        val v = view ?: return
        val ctx = requireContext()
        val card = v.findViewById<View>(R.id.hicar_native_card) ?: return
        val message = v.findViewById<TextView>(R.id.hicar_native_message) ?: return

        val selfPkg = ctx.packageName
        // 只关心仍启用的系统级 HiCar；QPlay 自己的包名与 openhc 一律排除。
        val installed = try {
            ctx.packageManager.getInstalledPackages(0)
        } catch (t: Throwable) {
            AppLog.w("HomeFragment: scan native HiCar failed: ${t.message}")
            emptyList()
        }
        val nativePkg = installed.firstOrNull { info ->
            val p = info.packageName
            val appInfo = info.applicationInfo
            val isSystem = appInfo != null &&
                (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            // 已停用（enabled=0）的原车 HiCar 不会抢占通道，不提示。
            val stillEnabled = appInfo?.enabled == true
            p != selfPkg &&
                !p.startsWith("com.qplay") &&
                isSystem &&
                stillEnabled &&
                (p.contains("hicar", ignoreCase = true) || p.contains("huaweihicar", ignoreCase = true))
        }?.packageName

        if (nativePkg.isNullOrEmpty()) {
            card.visibility = View.GONE
            AppLog.i("HomeFragment: no native HiCar detected")
            return
        }
        card.visibility = View.VISIBLE
        message.text = getString(R.string.hicar_native_detected, nativePkg)
        AppLog.w("HomeFragment: native HiCar detected=$nativePkg (disable it before QPlay HiCar)")
    }

    /** 按有线/无线、直连/热点刷新面板提示；VPN 卡片只在线有线模式显示。 */
    private fun refreshHicarOptions() {
        val v = view ?: return
        val prefs = WirelessPreferences(requireContext())
        val wired = prefs.hicarWired
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_link_tabs)?.visibility = View.VISIBLE
        v.findViewById<MaterialButtonToggleGroup>(R.id.hicar_wifi_tabs)?.visibility = if (wired) View.GONE else View.VISIBLE
        // 内联配置区（0.7.1）：蓝牙地址只在无线档显示；热点名称/密码只在选「车机热点」时显示。
        v.findViewById<View>(R.id.hicar_config)?.visibility = if (wired) View.GONE else View.VISIBLE
        v.findViewById<View>(R.id.hicar_hotspot_config)?.visibility =
            if (!wired && prefs.carHotspot) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.hicar_vpn_card)?.visibility = if (wired) View.VISIBLE else View.GONE
        // 有线网络方式（0.7.3）：只在有线档显示。
        v.findViewById<Button>(R.id.hicar_wired_net_button)?.visibility = if (wired) View.VISIBLE else View.GONE
        if (wired) {
            refreshHicarWiredNetLabel()
            val route = WiredRoutePolicy.decide(
                WiredNetworkPreferences(requireContext()).mode,
                VpnConsent.isGranted(requireContext()),
            )
            // 2026-12-10 修正误报：VpnService.prepare() 对「有授权页但还没同意」也返回 intent，
            // 这是 NeedsUserConsent（正常，首次点开始会弹授权框），不是「没有授权页」。只有
            // Unavailable 才是真的没有。旧代码把两样都当成「组件被精简」，K20 Pro 上误报。
            // 0.7.3：走用户态协议栈时根本不碰 VPN，上面那些提示不适用，直接说当前走哪条路。
            val message = if (route.userStack) {
                getString(R.string.hicar_wired_net_stack_hint)
            } else when (val consent = VpnConsent.check(requireContext())) {
                VpnConsent.Status.Granted -> "VPN 已授权，可直接用数据线连接。"
                is VpnConsent.Status.NeedsUserConsent ->
                    "有线连接首次需要系统 VPN 授权。点「开始连接」后会弹出授权框，选允许即可。"
                is VpnConsent.Status.Unavailable ->
                    "这台车机没有可用的 VPN 授权页：${consent.reason}。可把「有线网络方式」改成用户态协议栈（免 VPN），或切到无线。"
            }
            v.findViewById<TextView>(R.id.hicar_vpn_message)?.text = message
        }
        v.findViewById<TextView>(R.id.hicar_hint)?.text = when {
            wired -> "有线：用 USB 数据线把手机接到车机，首次连接手机上会弹出授权/连接码。"
            prefs.carHotspot -> getString(R.string.hicar_hint_car_hotspot)
            else -> "WLAN 直连：车机建 WiFi P2P 组给手机加入，不开热点；手机扫码后按提示连接。"
        }
    }

    /**
     * HiCar 内联配置（0.7.1 用户要求）：蓝牙地址、车机热点名称/密码直接放在首页 Tab，
     * 位于「WLAN 直连 / 车机热点」与「开始连接」之间，与 CarLink 同口径 —— 不再进
     * 「设置 → 连接设置 → HiCar 设置」。回车或失焦即保存；格式不对给明确原因，不静默吞掉。
     */
    private fun setupHicarInlineConfig() {
        val v = view ?: return
        val ctx = requireContext()
        val prefs = WirelessPreferences(ctx)
        val appSettings = AppSettings(ctx)

        val btInput = v.findViewById<EditText>(R.id.hicar_bt_input)
        // 预填：手填值优先，否则显示系统读到的地址（让用户看到当前生效的是哪个）。
        val shownAddress = BluetoothAddressPolicy.normalize(appSettings.manualBluetoothAddress)
            ?: BluetoothAddressPolicy.normalize(DeviceInfo.systemBluetoothAddress(ctx))
        btInput.setText(shownAddress.orEmpty())
        fun saveBt() {
            val raw = btInput.text?.toString()?.trim().orEmpty()
            if (raw.isEmpty()) {
                // 清空 = 回落系统地址（系统读不到时，开始连接会再提示填写）。
                if (appSettings.manualBluetoothAddress != null) {
                    appSettings.manualBluetoothAddress = null
                    Toast.makeText(ctx, "已清除，将使用系统蓝牙地址", Toast.LENGTH_SHORT).show()
                }
                return
            }
            val normalized = BluetoothAddressPolicy.normalize(raw)
            if (normalized == null) {
                Toast.makeText(ctx, R.string.hicar_bt_invalid, Toast.LENGTH_LONG).show()
                btInput.setText(appSettings.manualBluetoothAddress.orEmpty())
                return
            }
            if (normalized == appSettings.manualBluetoothAddress) {
                btInput.setText(normalized)
                return
            }
            appSettings.manualBluetoothAddress = normalized
            btInput.setText(normalized)
            Toast.makeText(ctx, "已保存：$normalized", Toast.LENGTH_SHORT).show()
        }
        btInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
                saveBt(); true
            } else false
        }
        btInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveBt()
        }

        val ssidInput = v.findViewById<EditText>(R.id.hicar_hotspot_ssid)
        val pwdInput = v.findViewById<EditText>(R.id.hicar_hotspot_password)
        // 预填：HiCar 自己的凭证没填过时，从「连接设置 → 车载热点」同步（与 beginHiCarWireless 同源）。
        var name = prefs.carHotspotName
        var pwd = prefs.carHotspotPassword
        if (name.isEmpty() || pwd.isEmpty()) {
            val settings = Settings(ctx)
            if (name.isEmpty()) name = settings.hotspotSsid
            if (pwd.isEmpty()) pwd = settings.hotspotPassword
        }
        ssidInput.setText(name)
        pwdInput.setText(pwd)
        fun saveHotspot() {
            val ssid = ssidInput.text?.toString()?.trim().orEmpty()
            val password = pwdInput.text?.toString()?.trim().orEmpty()
            if (ssid == prefs.carHotspotName && password == prefs.carHotspotPassword) return
            prefs.carHotspotName = ssid
            prefs.carHotspotPassword = password
            // 同步到 Settings（连接设置页 / CarLink 内联配置同口径）。
            Settings(ctx).apply {
                hotspotSsid = ssid
                hotspotPassword = password
            }
            Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show()
        }
        ssidInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
                saveHotspot(); true
            } else false
        }
        pwdInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveHotspot(); true
            } else false
        }
        ssidInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspot()
        }
        pwdInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspot()
        }
    }

    /**
     * 导航/音乐声道（0.7.2 从「设置 → 连接设置 → HiCar 设置」搬来）：
     * 两颗按钮直接显示当前值，点开选自动或 1～20 号；保存即持久化，下次连接生效。
     */
    private fun setupHicarAudioButtons() {
        val v = view ?: return
        refreshHicarAudioLabels()
        v.findViewById<Button>(R.id.hicar_nav_stream_button)?.setOnClickListener {
            editHicarStreamChannel(isNavigation = true)
        }
        v.findViewById<Button>(R.id.hicar_media_stream_button)?.setOnClickListener {
            editHicarStreamChannel(isNavigation = false)
        }
    }

    private fun refreshHicarAudioLabels() {
        val v = view ?: return
        val prefs = AudioPreferences(requireContext())
        v.findViewById<Button>(R.id.hicar_nav_stream_button)?.text =
            getString(R.string.hicar_nav_stream) + "：" + AudioStreamChoice.label(prefs.navigationStream)
        v.findViewById<Button>(R.id.hicar_media_stream_button)?.text =
            getString(R.string.hicar_media_stream) + "：" + AudioStreamChoice.label(prefs.mediaStream)
    }

    /** 声道选择：自动或 1～20 号（车机厂商加的声道号，编号同 DiPlay）。 */
    private fun editHicarStreamChannel(isNavigation: Boolean) {
        val ctx = requireContext()
        val prefs = AudioPreferences(ctx)
        val current = if (isNavigation) prefs.navigationStream else prefs.mediaStream
        val labels = (0..20).map { if (it == 0) "自动" else "$it 号" }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (isNavigation) R.string.hicar_nav_stream else R.string.hicar_media_stream)
            .setSingleChoiceItems(labels.toTypedArray(), current.coerceIn(0, 20)) { dialog, which ->
                if (isNavigation) prefs.navigationStream = which else prefs.mediaStream = which
                refreshHicarAudioLabels()
                Toast.makeText(ctx, "已保存，下次连接生效", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 有线网络方式（0.7.3 移植 LinkeZhang/OpenHC 用户态协议栈，2026-12-13 用户要求）：
     * 一颗按钮直接显示当前档，点开选自动 / 总是 TUN / 总是用户态协议栈；保存即持久化，下次连接生效。
     * 用户态协议栈不需 VPN 授权，车机上常开代理（Clash 之类）时选它，两者不抢。
     */
    private fun setupHicarWiredNetButton() {
        val v = view ?: return
        refreshHicarWiredNetLabel()
        v.findViewById<Button>(R.id.hicar_wired_net_button)?.setOnClickListener { editHicarWiredNetMode() }
    }

    private fun refreshHicarWiredNetLabel() {
        val v = view ?: return
        val mode = WiredNetworkPreferences(requireContext()).mode
        v.findViewById<Button>(R.id.hicar_wired_net_button)?.text =
            getString(R.string.hicar_wired_net_title) + "：" + getString(hicarWiredNetLabel(mode))
    }

    private fun hicarWiredNetLabel(mode: WiredNetworkMode): Int = when (mode) {
        WiredNetworkMode.AUTO -> R.string.hicar_wired_net_auto
        WiredNetworkMode.TUN -> R.string.hicar_wired_net_tun
        WiredNetworkMode.USER_STACK -> R.string.hicar_wired_net_stack
    }

    private fun editHicarWiredNetMode() {
        val ctx = requireContext()
        val prefs = WiredNetworkPreferences(ctx)
        val modes = WiredNetworkMode.entries
        val labels = modes.map { getString(hicarWiredNetLabel(it)) }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.hicar_wired_net_title)
            .setSingleChoiceItems(labels, modes.indexOf(prefs.mode)) { dialog, which ->
                prefs.mode = modes[which]
                refreshHicarWiredNetLabel()
                refreshHicarOptions()
                AppLog.i("HomeFragment: HiCar 有线网络方式 → ${prefs.mode}")
                Toast.makeText(ctx, R.string.hicar_wired_net_saved, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun editHicarBluetoothAddress() {
        val ctx = requireContext()
        val settings = AppSettings(ctx)
        val input = EditText(ctx).apply {
            hint = "AA:BB:CC:DD:EE:FF"
            setText(settings.manualBluetoothAddress.orEmpty())
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.hicar_bt_address)
            .setMessage("车机蓝牙地址在车机「设置 → 关于本机 / 状态信息」里查看，或 root 后执行 settings get secure bluetooth_address。")
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val normalized = BluetoothAddressPolicy.normalize(input.text?.toString())
                if (normalized == null) {
                    Toast.makeText(ctx, "地址格式不对，应为 AA:BB:CC:DD:EE:FF", Toast.LENGTH_LONG).show()
                } else {
                    settings.manualBluetoothAddress = normalized
                    // 首页内联输入框同步刷新（0.7.1）。
                    view?.findViewById<EditText>(R.id.hicar_bt_input)?.setText(normalized)
                    Toast.makeText(ctx, "已保存：$normalized", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 首页内联无线 HiCar：二维码/连接码/状态/开始停止都在这个面板里（2026-12-05 用户要求），
     * 只有进入投屏时才开全屏页。
     */
    private fun startHiCarInlineWatch() {
        val app = requireActivity().application as? HiCarApp ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.wireless.state.collect { state ->
                        // 2026-12-08：投屏开始必须开全屏页，哪怕用户当前不在 HiCar Tab
                        // （例如从桌面回连、或投屏中被系统拉回主页）。否则画面在后台解码却看不到，
                        // 音频焦点还留在后台，用户点桌面音乐就被踢停。
                        if (WirelessPreferences(requireContext()).hicarWired) return@collect
                        if (hicarSelected || state.phase == WirelessPhase.PROJECTING) renderHiCarInline(state)
                    }
                }
                // 2026-12-10：有线改成首页内联（不再跳配置页），这里同时盯着有线状态，
                // 只在有线档渲染，避免和无线面板互相覆盖。
                launch {
                    app.connection.state.collect { state ->
                        if (!WirelessPreferences(requireContext()).hicarWired) return@collect
                        if (hicarSelected || state.phase == Phase.PROJECTING) renderHiCarWiredInline(state)
                    }
                }
            }
        }
    }

    /** 首页有线 HiCar 面板：连接码/状态/开始停止，与无线面板共用一套控件。 */
    private fun renderHiCarWiredInline(state: ConnectionUiState) {
        val v = view ?: return
        val qr = v.findViewById<ImageView>(R.id.hicar_qr)
        val pin = v.findViewById<TextView>(R.id.hicar_pin)
        val status = v.findViewById<TextView>(R.id.hicar_status)
        val button = v.findViewById<Button>(R.id.hicar_open_button)

        val projecting = state.phase == Phase.PROJECTING
        qr.visibility = View.GONE
        qr.tag = null
        if (state.pinCode != null && !projecting) {
            pin.text = state.pinCode
            pin.visibility = View.VISIBLE
        } else {
            pin.visibility = View.GONE
        }
        val text = when {
            state.notice != null -> wiredNoticeText(state.notice!!)
            projecting -> "打开投屏 ›"
            state.pinCode != null -> "请在手机上输入连接码"
            state.active -> "正在连接：${state.step?.let { wiredStepText(it) } ?: wiredPhaseText(state.phase)}"
            else -> ""
        }
        status.text = text
        status.isVisible = text.isNotEmpty()
        status.isClickable = projecting
        status.setOnClickListener(if (projecting) { _ -> openHiCarWiredProjection() } else null)
        button.text = if (state.active) "停止" else "开始连接"

        if (projecting && !hicarProjectionOpened) {
            hicarProjectionOpened = true
            openHiCarWiredProjection()
        }
        if (!state.active) hicarProjectionOpened = false
    }

    private fun wiredNoticeText(notice: com.qplay.hicar.Notice): String = when (notice) {
        com.qplay.hicar.Notice.VpnConsentRequired -> "需要允许 QPlay 使用 VPN 才能用数据线连接"
        is com.qplay.hicar.Notice.VpnUnavailable -> "VPN 不可用：${notice.reason}"
        com.qplay.hicar.Notice.IdentityMissing -> "缺少 OpenHC 身份文件，有线连接不可用"
        is com.qplay.hicar.Notice.IdentityInvalid -> "身份文件无效：${notice.reason}"
        is com.qplay.hicar.Notice.TrustStoreCorrupt -> "配对记录损坏：${notice.reason}"
        is com.qplay.hicar.Notice.TrustStoreUnavailable -> "配对记录不可用：${notice.reason}"
        is com.qplay.hicar.Notice.StartFailed -> "启动失败：${notice.reason}"
        is com.qplay.hicar.Notice.Ended -> "连接已结束：${notice.cause}"
    }

    private fun wiredPhaseText(phase: Phase): String = when (phase) {
        Phase.PREPARING -> "正在准备…"
        Phase.WAITING_FOR_PHONE -> "插入数据线，等待手机连接"
        Phase.USB_DEBUGGING_ON -> "请关闭手机的 USB 调试"
        Phase.WAITING_USB_PERMISSION -> "请在手机上点「允许」"
        Phase.CONFIRM_ON_PHONE -> "请在手机上点「连接」"
        Phase.CONNECTING -> "正在建立连接…"
        Phase.PAIRING -> "首次配对中"
        Phase.PROJECTING -> "投屏中"
        Phase.STOPPING -> "正在停止…"
        Phase.REPLUG_REQUIRED -> "请拔下数据线，等 5 秒再插上"
        Phase.IDLE -> ""
    }

    private fun wiredStepText(step: com.qplay.hicar.Step): String = when (step) {
        com.qplay.hicar.Step.USB_PERMISSION_PHONE -> "等待手机 USB 授权"
        com.qplay.hicar.Step.USB_PERMISSION_NETWORK -> "等待网络 USB 授权"
        com.qplay.hicar.Step.SENDING_CAR_INFO -> "发送车机信息"
        com.qplay.hicar.Step.PHONE_SWITCH -> "等待手机切换"
        com.qplay.hicar.Step.PHONE_SWITCH_SLOW -> "等待手机切换（较慢）"
        com.qplay.hicar.Step.OPENING_NETWORK -> "建立虚拟网卡"
        com.qplay.hicar.Step.WAITING_PHONE_LINK -> "等待手机接入"
        com.qplay.hicar.Step.HANDSHAKE -> "握手"
        com.qplay.hicar.Step.WAITING_AUTH -> "等待认证"
        com.qplay.hicar.Step.AUTHENTICATING -> "认证中"
        com.qplay.hicar.Step.DEVICE_SESSION -> "建立设备会话"
        com.qplay.hicar.Step.WAITING_PROJECTION -> "等待投屏请求"
        com.qplay.hicar.Step.NEGOTIATING -> "协商画面参数"
        com.qplay.hicar.Step.REPLUG_UNPLUG -> "请拔下数据线"
        com.qplay.hicar.Step.REPLUG_WAIT -> "等待 5 秒后重新插入"
    }

    /** 有线投屏页：纯画面，会话已在后台，复用同一块解码画面。 */
    private fun openHiCarWiredProjection() {
        startActivity(
            Intent(requireContext(), HiCarActivity::class.java)
                .putExtra(HiCarActivity.EXTRA_WIRED, true)
                .putExtra(HiCarActivity.EXTRA_PROJECT_ONLY, true),
        )
    }

    /** 建网方式切换后重启：闹钟挂系统层，不受 exitProcess 影响（同设置页）。 */
    private fun restartAppForTransport() {
        val ctx = requireContext().applicationContext
        val pi = android.app.PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, com.andrerinas.openheadunit.main.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        (ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).set(
            android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
            android.os.SystemClock.elapsedRealtime() + 200, pi,
        )
        kotlin.system.exitProcess(0)
    }

    /**
     * 切换 CarLink 无线建网方式（Tab 与「建链失败建议弹窗」共用一条路径）。
     *
     * <p>切「车机热点」时复用车机热点：flag 置回默认开（自愈历史上手动关过的存量设备），
     * 热点名称/密码没填好只提示不拦截。transport 只在 SDK 首次初始化时读取；
     * SDK 已起则必须重启才生效（同设置页）。
     */
    private fun switchCarLinkTransport(wantAp: Boolean) {
        val newTransport = if (wantAp) "ap" else "p2p"
        if (ApReusePrefs.transport(requireContext()) == newTransport) return
        WirelessCapabilityNotice.showOnce(requireContext())
        if (wantAp) {
            ApReusePrefs.setFlag(requireContext(), true)
            if (!ApReusePrefs.isValidSsid(ApReusePrefs.ssid(requireContext())) ||
                !ApReusePrefs.isValidPassphrase(ApReusePrefs.password(requireContext()))
            ) {
                Toast.makeText(requireContext(), "车机热点尚未填好名称/密码，请在「连接设置 → 车载热点」补全", Toast.LENGTH_LONG).show()
            }
        }
        ApReusePrefs.setTransport(requireContext(), newTransport)
        app.settings.nativeApTransport = if (wantAp) 1 else 0
        app.settings.wifiConnectionMode = 3
        // 联动热点配置区可见性 + Tab 勾选状态（check 会再触发 listener，此时 transport 已相等，走同步分支返回，无回环）
        view?.findViewById<View>(R.id.carlink_hotspot_config)?.visibility = if (wantAp) View.VISIBLE else View.GONE
        view?.findViewById<MaterialButtonToggleGroup>(R.id.carlink_wifi_tabs)
            ?.check(if (wantAp) R.id.carlink_wifi_hotspot else R.id.carlink_wifi_direct)
        val sdkLive = app.icocaBridge.isSdkInitialized()
        if (sdkLive) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("切换建网方式")
                .setMessage("建网方式需重启应用才能生效。立即重启？")
                .setPositiveButton("立即重启") { _, _ -> restartAppForTransport() }
                .setNegativeButton("稍后", null)
                .show()
        } else {
            Toast.makeText(requireContext(), "已切换到${if (wantAp) "车机热点" else "WLAN 直连"}", Toast.LENGTH_SHORT).show()
        }
        AppLog.i("Home: CarLink 建网方式 → $newTransport")
        // 建网方式前提提示跟着换（WLAN 直连前提 / 车载热点指南）。
        applyModeVisibility(currentMode)
    }

    /**
     * WLAN 直连建链失败 → 连续达到阈值时建议切换车载热点（0.7.13，MTK 8321 报障用户实测驱动）。
     *
     * <p>10003 = Wi-Fi P2P/热点没建成或手机没连上。这类车机（2.4G-only、低端方案）P2P 建组
     * 本身就不稳，继续重试只会无限弹手机邀请（30 秒自动重播机制）；「车载热点」不需要 P2P
     * 协商，通常能绕开。只在 WLAN 直连档提示；连续 3 次才弹，且本进程只弹一次，不做无限骚扰。
     */
    private fun onCarLinkConnectFailed(code: Int) {
        if (code != 10003) {
            // 非 10003（如 10008）不算 P2P 建组失败，不累积也不清零 —— 空转重播循环里两种码交替。
            return
        }
        if (p2pSuggestionShown) return
        if (ApReusePrefs.transport(requireContext()) != "p2p") return
        p2pBringupFailStreak++
        AppLog.i("Home: WLAN 直连建链失败（10003）连续 $p2pBringupFailStreak/$P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD 次")
        if (p2pBringupFailStreak < P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD) return
        p2pSuggestionShown = true
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("WLAN 直连多次建链失败")
            .setMessage(
                "这台车机用 WLAN 直连（Wi-Fi 直连）已连续 $P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD 次建不起网络（错误 10003）。" +
                    "部分车机（尤其仅支持 2.4G 的机型）对 Wi-Fi 直连的支持不稳定。\n\n" +
                    "改用「车载热点」通常可以解决：手机连上车机热点即可投屏，无需 Wi-Fi 直连。"
            )
            .setPositiveButton("切换到车载热点") { _, _ ->
                AppLog.i("Home: 用户接受建议，WLAN 直连 → 车载热点")
                switchCarLinkTransport(true)
            }
            .setNegativeButton("仍用 WLAN 直连") { _, _ ->
                AppLog.i("Home: 用户拒绝切换建议，继续 WLAN 直连")
            }
            .show()
    }

    private fun toggleHiCar() {
        val prefs = WirelessPreferences(requireContext())
        if (prefs.hicarWired) {
            val app = requireActivity().application as? HiCarApp ?: return
            if (app.connection.state.value.active) {
                app.connection.stop()
            } else {
                startHiCarWired()
            }
            return
        }
        val app = requireActivity().application as? HiCarApp ?: return
        if (app.wireless.state.value.active) {
            app.wireless.stop()
        } else {
            startHiCarWireless()
        }
    }

    /** 有线 HiCar：先按「有线网络方式」设置定路由（2026-12-16 修复漏改）。
     * 用户态协议栈（2026-12-14 起默认档）根本不需要 VPN —— 直接建连，不弹授权框；
     * 只有明确走 TUN（设置里选了 TUN / 自动且已授权）才需要 VPN 授权。
     * 之前这里无条件查授权，等于把免 VPN 的默认档也拉了系统授权页：
     * 用户看到的就是「VPN 不是去掉了吗，怎么还弹『应用 unknown 请求建立 VPN 连接』」。 */
    private fun startHiCarWired() {
        val ctx = requireContext()
        val route = WiredRoutePolicy.decide(
            WiredNetworkPreferences(ctx).mode,
            VpnConsent.isGranted(ctx),
        )
        if (route.userStack) {
            AppLog.i("HomeFragment: HiCar 有线走${route.reason}，不查 VPN 授权直接建连")
            beginHiCarWired()
            return
        }
        when (val consent = VpnConsent.check(ctx)) {
            VpnConsent.Status.Granted -> beginHiCarWired()
            is VpnConsent.Status.NeedsUserConsent -> hicarVpnLauncher.launch(consent.intent)
            is VpnConsent.Status.Unavailable ->
                Toast.makeText(ctx, "这台车机没有可用的 VPN 授权页：${consent.reason}", Toast.LENGTH_LONG).show()
        }
    }

    private fun beginHiCarWired() {
        val ctx = requireContext()
        ContextCompat.startForegroundService(ctx, Intent(ctx, ConnectionService::class.java))
        (requireActivity().application as? HiCarApp)?.connection?.start()
    }

    private fun startHiCarWireless() {
        val ctx = requireContext()
        val prefs = WirelessPreferences(ctx)
        // 0.7.1：选了「车机热点」但名称/密码没填 —— 明确拒绝开始并指到内联输入框，
        // 不静默回落 WLAN 直连（usesWifiDirect 会在凭证为空时悄悄改走 P2P）。
        if (prefs.carHotspot) {
            if (prefs.carHotspotName.isEmpty() || prefs.carHotspotPassword.isEmpty()) {
                val settings = Settings(ctx)
                if (settings.hotspotSsid.isNotEmpty() && settings.hotspotPassword.length >= 8) {
                    prefs.carHotspotName = settings.hotspotSsid
                    prefs.carHotspotPassword = settings.hotspotPassword
                }
            }
            if (prefs.carHotspotSettings() == null) {
                Toast.makeText(ctx, R.string.hicar_hotspot_need_inline, Toast.LENGTH_LONG).show()
                view?.findViewById<EditText>(R.id.hicar_hotspot_ssid)?.requestFocus()
                return
            }
        }
        val manual = AppSettings(ctx).manualBluetoothAddress
        val system = DeviceInfo.systemBluetoothAddress(ctx)
        if (BluetoothAddressPolicy.normalize(manual) == null && BluetoothAddressPolicy.normalize(system) == null) {
            Toast.makeText(ctx, R.string.hicar_need_bt, Toast.LENGTH_LONG).show()
            editHicarBluetoothAddress()
            return
        }
        val missing = WirelessPermissions.missing(Build.VERSION.SDK_INT) { permission ->
            ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED
        }.filterNot { it == WirelessPermissions.WRITE_SETTINGS }   // appop 权限：运行时启动器对它必然秒拒，单独走系统设置页
        if (missing.isNotEmpty()) {
            hicarPermissions.launch(missing.toTypedArray())
            return
        }
        if (WirelessPermissions.needsWriteSettings(Build.VERSION.SDK_INT) &&
            !android.provider.Settings.System.canWrite(ctx.applicationContext)
        ) {
            // 安卓 6~7.1：旧接口开热点要「修改系统设置」，只能拉系统设置页让用户打开（与权限检查页 PermissionRowBinder 同路径）。
            hicarWriteSettingsLauncher.launch(
                Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    android.net.Uri.fromParts("package", ctx.packageName, null))
            )
            return
        }
        beginHiCarWireless()
    }

    private fun beginHiCarWireless() {
        val ctx = requireContext()
        val app = requireActivity().application as? HiCarApp ?: return
        val prefs = WirelessPreferences(ctx)
        // 默认走车机自带热点（2026-12-05 用户要求）：名称/密码还没单独填过时，
        // 从「连接设置 → 车载热点」同步一份，保证第一次就能直接用。
        if (prefs.carHotspot && (prefs.carHotspotName.isEmpty() || prefs.carHotspotPassword.isEmpty())) {
            val settings = Settings(ctx)
            val name = settings.hotspotSsid
            val password = settings.hotspotPassword
            if (name.isNotEmpty() && password.length >= 8) {
                prefs.carHotspotName = name
                prefs.carHotspotPassword = password
            }
        }
        ContextCompat.startForegroundService(ctx, Intent(ctx, WirelessService::class.java))
        app.wireless.start()
    }

    private fun renderHiCarInline(state: WirelessUiState) {
        val v = view ?: return
        val qr = v.findViewById<ImageView>(R.id.hicar_qr)
        val pin = v.findViewById<TextView>(R.id.hicar_pin)
        val status = v.findViewById<TextView>(R.id.hicar_status)
        val button = v.findViewById<Button>(R.id.hicar_open_button)

        val projecting = state.phase == WirelessPhase.PROJECTING
        val showQr = state.qrCode != null && !projecting && state.phase != WirelessPhase.STOPPING
        if (showQr) {
            val code = state.qrCode!!
            if (qr.tag != code) {
                qr.tag = code
                qr.setImageBitmap(qrBitmap(code))
            }
            qr.visibility = View.VISIBLE
        } else {
            qr.visibility = View.GONE
            qr.tag = null
        }
        if (state.pinCode != null && !projecting) {
            pin.text = state.pinCode
            pin.visibility = View.VISIBLE
        } else {
            pin.visibility = View.GONE
        }
        val text = when {
            state.notice != null -> hicarNoticeText(state.notice!!)
            projecting -> "打开投屏 ›"
            state.phase == WirelessPhase.WAITING_FOR_SCAN -> "用手机的 HiCar 扫描二维码"
            state.phase == WirelessPhase.CONNECTING && state.step != null -> "正在连接：${hicarStepText(state.step!!)}"
            state.phase == WirelessPhase.PREPARING -> "正在准备蓝牙广播…"
            state.phase == WirelessPhase.STOPPING -> "正在停止…"
            else -> ""
        }
        status.text = text
        status.isVisible = text.isNotEmpty()
        // 2026-12-09 用户要求：投屏中把「投屏中」换成可点的「打开投屏」，
        // 退回桌面后点它就能回到刚才那块画面（会话/解码器一直在后台）。
        status.isClickable = projecting
        status.setOnClickListener(if (projecting) { _ -> openHiCarProjection() } else null)
        button.text = if (state.active) "停止" else "开始连接"

        if (projecting && !hicarProjectionOpened) {
            hicarProjectionOpened = true
            openHiCarProjection()
        }
        if (!state.active) hicarProjectionOpened = false
    }

    /** 重新拉起（或首次打开）HiCar 全屏投影页；会话在后台，复用同一块画面。 */
    private fun openHiCarProjection() {
        startActivity(
            Intent(requireContext(), HiCarActivity::class.java)
                .putExtra(HiCarActivity.EXTRA_WIRED, false)
                .putExtra(HiCarActivity.EXTRA_PROJECT_ONLY, true),
        )
    }

    private fun qrBitmap(content: String): Bitmap {
        val size = 512
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun hicarStepText(step: com.qplay.hicar.wireless.WirelessStep): String = when (step) {
        com.qplay.hicar.wireless.WirelessStep.BLUETOOTH_HANDSHAKE -> "蓝牙握手"
        com.qplay.hicar.wireless.WirelessStep.WAITING_AUTH -> "等待手机认证"
        com.qplay.hicar.wireless.WirelessStep.CONFIRM_ON_PHONE -> "请在手机上确认"
        com.qplay.hicar.wireless.WirelessStep.AUTH_PAIRING -> "输入连接码"
        com.qplay.hicar.wireless.WirelessStep.AUTH_TRUSTED -> "免码回连"
        com.qplay.hicar.wireless.WirelessStep.NEGOTIATING_WIFI -> "协商 WiFi"
        com.qplay.hicar.wireless.WirelessStep.SENDING_NETWORK -> "发送网络信息"
        com.qplay.hicar.wireless.WirelessStep.WAITING_PHONE_JOIN -> "等待手机加入热点"
        com.qplay.hicar.wireless.WirelessStep.WIFI_HANDSHAKE -> "WiFi 握手"
        com.qplay.hicar.wireless.WirelessStep.DEVICE_SESSION -> "建立设备会话"
        com.qplay.hicar.wireless.WirelessStep.WAITING_PROJECTION -> "等待投屏"
        com.qplay.hicar.wireless.WirelessStep.NEGOTIATING_PROJECTION -> "协商投屏"
    }

    private fun hicarNoticeText(notice: WirelessNotice): String = when (notice) {
        WirelessNotice.IdentityMissing -> "缺少 OpenHC 身份文件，无线连接不可用"
        WirelessNotice.BluetoothAddressMissing -> "缺少车机蓝牙地址，请先填写"
        WirelessNotice.BluetoothUnsupported -> "这台车机不支持蓝牙"
        WirelessNotice.BluetoothOff -> "请打开车机蓝牙"
        WirelessNotice.ExternalBluetoothStarting -> "外置 USB 蓝牙正在初始化，地址会自动出现，无需手填"
        is WirelessNotice.ExternalBluetoothFailed -> "外置 USB 蓝牙未就绪：${notice.reason}"
        WirelessNotice.HotspotUnsupported -> "这台车机是安卓 5.0 以下，用不了无线连接"
        WirelessNotice.WriteSettingsRequired -> "安卓 6～7 开热点要「修改系统设置」权限：已拉起系统设置页，打开后回来重试"
        WirelessNotice.WiredActive -> "有线连接正在进行，先停止有线再用无线"
        WirelessNotice.WiredOnly -> "设置里开着「只用数据线连接」，无线已关闭"
        is WirelessNotice.PermissionsDenied -> "缺少权限：${notice.missing.joinToString("、")}"
        is WirelessNotice.StartFailed -> "启动失败：${notice.reason}"
        is WirelessNotice.Ended -> "上次连接结束：${notice.cause}"
        is WirelessNotice.IdentityInvalid -> "身份文件无效：${notice.reason}"
        is WirelessNotice.TrustStoreCorrupt -> "配对记录损坏：${notice.reason}"
        is WirelessNotice.TrustStoreUnavailable -> "配对记录不可用：${notice.reason}"
    }

    private fun openHiCar() {
        val ctx = requireContext()
        val prefs = WirelessPreferences(ctx)
        if (!prefs.hicarWired) {
            val manual = AppSettings(ctx).manualBluetoothAddress
            val system = DeviceInfo.systemBluetoothAddress(ctx)
            if (BluetoothAddressPolicy.normalize(manual) == null && BluetoothAddressPolicy.normalize(system) == null) {
                Toast.makeText(ctx, R.string.hicar_need_bt, Toast.LENGTH_LONG).show()
                editHicarBluetoothAddress()
                return
            }
        }
        val intent = Intent(ctx, HiCarActivity::class.java)
            .putExtra(HiCarActivity.EXTRA_WIRED, prefs.hicarWired)
        startActivity(intent)
    }

    /**
     * 切模式：先把另一条链路彻底停掉，再起目标链路。
     *
     * 之前这里只写了 SharedPreferences —— 所以点 CarLife / CarPlay「没什么区别反应」：
     * 界面状态变了，链路一条没动。现在三条路各自有真实的动作。
     */
    private fun switchMode(mode: ProjectionMode) {
        val leavingHiCar = hicarSelected
        if (leavingHiCar) {
            // 从 HiCar 面板切回 CarLink/CarPlay：停掉 HiCar 会话（两种连接不能同时占音频/解码器），收起面板。
            hicarSelected = false
            WirelessPreferences(requireContext()).homeHiCarTab = false
            (requireActivity().application as? HiCarApp)?.wireless?.takeIf { it.state.value.active }?.stop()
            hicarProjectionOpened = false
            highlightHiCarButton(false)
            view?.findViewById<View>(R.id.block_hicar)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_qr)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_pin)?.visibility = View.GONE
            view?.findViewById<View>(R.id.hicar_status)?.visibility = View.GONE
            if (mode == currentMode) {
                highlightModeButton(mode)
                updateModeHint(mode)
                applyModeVisibility(mode)
                // 从 HiCar 切回 CarLink：进 HiCar 时已 disconnectSession() 停掉 ICCOA，
                // 这里必须重新起链，否则模式按钮亮着却永远连不上（2026-12-10）。
                if (mode == ProjectionMode.CARLINK) {
                    CarLinkSupportNotice.showOnce(requireContext())
                    if (!app.icocaBridge.isStarted) {
                        MainActivityBridge.startLink(requireActivity() as MainActivity)
                    }
                }
                // 从 HiCar 面板切回同一个 Tab 时，link_action_row 是被 applyHiCarVisibility() 收起的；
                // 这里不多画一次，「打开投屏 / 断开连接」就会一直不出现（用户 2026-12-05 反馈）。
                render(app.icocaBridge.state.value)
                return
            }
        }
        if (mode == currentMode) {
            // 重复点同一个模式：当作「重试一次」，但仍然不打断正在跑的会话。
            AppLog.i("HomeFragment: mode already $mode — ignoring")
            render(app.icocaBridge.state.value)
            return
        }
        val previous = currentMode
        currentMode = mode
        if (mode == ProjectionMode.CARLINK) CarLinkSupportNotice.showOnce(requireContext())
        ProjectionMode.save(requireContext(), mode)
        AppLog.i("HomeFragment: mode $previous -> $mode")
        // 离开 CarLife（或切到无线）就注销插线自动连接接收器。
        syncCarLifeUsbAutoConnect()

        // ① 先停旧链路：三模式共用同一个 USB AOA 配件会话，旧链路没收干净就起新链路，
        //    手机会收到两次 accessory ident —— ACCESSORY_STRING_COUNT 从 6 累加到 11，
        //    最终 Accessory handshake timeout（AOA 没有「主机让设备退出配件模式」的命令）。
        when (mode) {
            ProjectionMode.CARLINK -> {
                // CarLife 侧先收干净，避免两个 SDK 同时抢 USB/AOA。
                runCatching { CarLifeManager.disconnect() }
                ProjectionArbiter.release(ProjectionMode.CARLIFE)
            }

            ProjectionMode.CARLIFE -> {
                // ICCOA 彻底停：广播停掉，手机不会再弹 CarWith 配对。
                if (app.icocaBridge.isStarted) app.icocaBridge.disconnectSession()
                ProjectionArbiter.release(ProjectionMode.CARLINK)
            }

            ProjectionMode.CARPLAY -> {
                // 没有 MFi 芯片就不可能有 CarPlay 会话；把两条链路都停掉，别让用户对着
                // 一个永远连不上的界面等。
                runCatching { CarLifeManager.disconnect() }
                ProjectionArbiter.release(ProjectionMode.CARLIFE)
                if (app.icocaBridge.isStarted) app.icocaBridge.disconnectSession()
                ProjectionArbiter.release(ProjectionMode.CARLINK)
            }
        }
        // CarPlay 的会话不挂在 Activity 上（2026-12-03 晚改为跨页面持续）：切走时必须真停，
        // 否则 Wi-Fi P2P 组和 AirPlay 监听一直占着，CarLink/CarLife 起链路时会抢 Wi-Fi/USB。
        if (previous == ProjectionMode.CARPLAY) {
            AppLog.i("HomeFragment: 离开 CarPlay，停掉 CarPlay 会话")
            runCatching { CarPlayRuntime.stop() }
        }

        // 旧模式可能是 CarPlay：它没有链路但照样占着租约（防止 CarLife 抢 USB），切走时也要还，
        // 否则下一次 acquire() 会被自己上一次的占位挡住。
        ProjectionArbiter.release(previous)

        // ② 停完旧链路后看车机 host 侧是否还枚举得到 0x18D1：还在 = 手机没退出配件模式，
        //    此刻再重发 ident 只会把字符串计数继续往上加，唯一自救是拔插一次数据线。
        //    但手机退出 accessory 模式要几秒（AOA 没有主机侧退出命令，只能等它自己回落），
        //    紧接着查几乎必然是 true —— 所以 800ms 后复查一次，两次都为真才提示，避免误报。
        if (ProjectionArbiter.accessoryStillAttached(requireContext())) {
            AppLog.i("HomeFragment: 停掉 $previous 后仍枚举到 AOA 配件设备，800ms 后复查")
            view?.postDelayed({
                // Fragment 可能已经 detach：此时 requireContext() 会抛，直接放弃这次提示。
                if (!isAdded) {
                    AppLog.i("HomeFragment: 复查时 Fragment 已 detach，跳过拔插提示")
                } else if (ProjectionArbiter.accessoryStillAttached(requireContext())) {
                    Toast.makeText(requireContext(), ProjectionArbiter.usbStuckHint(), Toast.LENGTH_LONG).show()
                    AppLog.w("HomeFragment: 停掉 $previous 800ms 后仍枚举到 AOA 配件设备，已提示用户拔插数据线")
                }
            }, AOA_STUCK_RECHECK_DELAY_MS)
        }

        // ③ 申请目标模式所有权：CarPlay 没有链路也占位，防止后台 CarLife 会话抢走 USB。
        if (!ProjectionArbiter.acquire(mode)) {
            val holder = ProjectionArbiter.owner()?.label ?: "其它模式"
            Toast.makeText(requireContext(), "$holder 会话占用中，先断开再切换", Toast.LENGTH_LONG).show()
            AppLog.w("HomeFragment: acquire($mode) 失败，owner=${ProjectionArbiter.owner()}，不起目标链路")
            return
        }

        // ④ 起目标链路。
        when (mode) {
            ProjectionMode.CARLINK -> {
                if (!app.icocaBridge.isStarted) {
                    (activity as? MainActivity)?.let { MainActivityBridge.startLink(it) }
                }
            }

            ProjectionMode.CARLIFE -> {
                CarLifeManager.init(requireContext().applicationContext)
                if (app.settings.carlifeWired) {
                    // 有线：插线即自动连接，不需要手动点「打开投屏」。
                    // 「打开投屏」只用于从首页返回投屏页 / 已在插着线时手动发起。
                    syncCarLifeUsbAutoConnect()
                    AppLog.i("HomeFragment: CarLife 已选择 USB 有线，等待插线自动连接")
                } else {
                    // 无线：手机端 CarLife+ 开 7240，车机在首页就挂 UDP 7999/8999 发现 + /24 扫描，
                    // 手机一开 App 就能连上，不必先点「打开投屏」再等。
                    syncCarLifeUsbAutoConnect()
                    startCarLifeWirelessIfIdle()
                }
            }

            ProjectionMode.CARPLAY -> {
                // 本机无 MFi 硬件，CarPlay 没有链路可起；所有权已占位，别的模式不会来抢 USB。
            }
        }

        updateModeHint(mode)
        highlightModeButton(mode)
        applyModeVisibility(mode)
        render(app.icocaBridge.state.value)
    }

    /**
     * 按模式显示对应档位（用户 2026-12-03：「不同的模式应该用的 tab 不一样」）。
     *
     *  · CarLink：连接方式（无线/有线）+ 分辨率（2K/1080p）+ 帧率（30/60）+ 热点 —— 全套可调，
     *    因为这几项都由 ICCOA 的 UCarConfig 决定，改档要重连。
     *  · CarLife：**无线 / USB 有线两档**（2026-12-18 恢复无线）。无线不是 Wi-Fi Direct，
     *    而是「手机与车机在同一局域网 + 手机端 CarLife+ 开 7240」；有线走 USB AOA 泵。
     *    分辨率/帧率仍由手机端协商，首页只给通道 Tab。
     *  · CarPlay：本机无 MFi 硬件，全部隐藏。
     */
    private fun applyModeVisibility(mode: ProjectionMode) {
        // HiCar Tab 选中时首页只显示 HiCar 面板，绝不能被模式刷新重新点亮 CarLink/CarPlay 档位。
        if (hicarSelected) return
        val v = view ?: return
        val carlink = mode == ProjectionMode.CARLINK
        val carlife = mode == ProjectionMode.CARLIFE
        val carplay = mode == ProjectionMode.CARPLAY
        // 连接方式区：CarLink 与 CarLife 都需要，但两者的无线/有线偏好各自独立。
        v.findViewById<View>(R.id.block_link_mode)?.visibility =
            if (carlink || carlife) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.link_mode_tabs)?.visibility =
            if (carlink) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.carlife_link_tabs)?.visibility =
            if (carlife) View.VISIBLE else View.GONE
        // CarLink 的 P2P 建链失败提示只属于 CarLink；CarLife 无线走局域网发现，不适用。
        v.findViewById<View>(R.id.carlink_p2p_fail_notice)?.visibility =
            if (carlink) View.VISIBLE else View.GONE
        // 建网 Tab 只在 CarLink 无线档显示（USB 档、CarLife/CarPlay 下无意义）。
        v.findViewById<View>(R.id.carlink_wifi_tabs)?.visibility =
            if (carlink && !app.settings.usbLinkPreferred) View.VISIBLE else View.GONE
        // 建网方式前提提示（2026-12-30 用户要求）：WLAN 直连给前提条件；车载热点给热点使用指南
        // （指南统一放这里，hotspot_notice 只留热点状态句，不再重复）。
        v.findViewById<TextView>(R.id.carlink_mode_hint)?.let { hint ->
            val showHint = carlink && !app.settings.usbLinkPreferred
            hint.visibility = if (showHint) View.VISIBLE else View.GONE
            if (showHint) {
                hint.setText(
                    if (ApReusePrefs.transport(requireContext()) == "ap") R.string.hotspot_ap_guide
                    else R.string.carlink_p2p_hint
                )
            }
        }
        // 热点配置区只在「车机热点」(ap) 档显示，WLAN 直连 (p2p) 不需要。
        v.findViewById<View>(R.id.carlink_hotspot_config)?.visibility =
            if (carlink && !app.settings.usbLinkPreferred &&
                ApReusePrefs.transport(requireContext()) == "ap") View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.block_resolution)?.visibility = if (carlink) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.block_fps)?.visibility = if (carlink) View.VISIBLE else View.GONE
        // 编码档（2026-12-23）：与分辨率/帧率同为 CarLink 专属，CarLife/CarPlay 下收起。
        v.findViewById<View>(R.id.block_codec)?.visibility = if (carlink) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.block_cast_dpi)?.visibility = if (carlink) View.VISIBLE else View.GONE
        // 频段块（2026-12-13）：与建网 Tab 同条件 —— 只在 CarLink 无线档有意义，
        // USB 档没有射频可调；但不再跟着「车机热点」档走，WLAN 直连同样要能选频段。
        v.findViewById<View>(R.id.block_carlink_band)?.visibility =
            if (carlink && !app.settings.usbLinkPreferred) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.hotspot_notice)?.visibility = if (carlink) View.VISIBLE else View.GONE
        // 2026-12-29 用户确认：CarLife+ 无线只要是同一个局域网即可（同一 Wi-Fi 或任一方开热点），
        // 不需要在 QPlay 里配热点；热点设置入口只留给 CarLink / CarPlay。
        v.findViewById<View>(R.id.hotspot_row)?.visibility =
            if (carlink || carplay) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.refresh_pin_button)?.visibility = if (carlink) View.VISIBLE else View.GONE
        // 从 HiCar Tab 切回来时恢复被 applyHiCarVisibility 收起的状态区。
        v.findViewById<View>(R.id.status_qr_row)?.visibility = View.VISIBLE
        v.findViewById<View>(R.id.hint_text)?.visibility = View.VISIBLE
        if (!carlink) v.findViewById<View>(R.id.pairing_code_block)?.visibility = View.GONE
        updateGuideCard()
    }

    /**
     * 手机连接指南按 Tab 区分（0.7.1 用户要求）：
     * CarLink → OPPO / 小米；CarPlay → iPhone；HiCar → 华为 / 荣耀。
     * 切模式 / 切 HiCar Tab 都会走到这里，指南不再永远是 CarLink 那三段。
     */
    private fun updateGuideCard() {
        val v = view ?: return
        val title = v.findViewById<TextView>(R.id.guide_title) ?: return
        val line0 = v.findViewById<TextView>(R.id.guide_line0)
        val line1 = v.findViewById<TextView>(R.id.guide_line1) ?: return
        val line2 = v.findViewById<TextView>(R.id.guide_line2) ?: return
        val line3 = v.findViewById<TextView>(R.id.guide_line3) ?: return
        val base = getString(R.string.home_carlink_guide)
        // 总述行（白字）默认收起，只有 CarLink 档用
        line0?.visibility = View.GONE
        when {
            hicarSelected -> {
                title.text = "$base · HiCar"
                line1.setText(R.string.home_hicar_huawei)
                line2.setText(R.string.home_hicar_connect)
                line3.setText(R.string.home_hicar_tip)
                line3.visibility = View.VISIBLE
            }
            currentMode == ProjectionMode.CARLIFE -> {
                title.text = "$base · CarLife"
                if (app.settings.carlifeWired) {
                    line1.setText(R.string.home_carlife_wired)
                    line2.setText(R.string.home_carlife_open)
                    line3.setText(R.string.home_carlife_tip)
                } else {
                    line1.setText(R.string.home_carlife_wireless)
                    line2.setText(R.string.home_carlife_wireless_connect)
                    line3.setText(R.string.home_carlife_wireless_tip)
                }
                line3.visibility = View.VISIBLE
            }
            currentMode == ProjectionMode.CARPLAY -> {
                title.text = "$base · CarPlay"
                line1.setText(R.string.home_carplay_iphone)
                line2.setText(R.string.home_carplay_wireless)
                line3.setText(R.string.home_carplay_tip)
                line3.visibility = View.VISIBLE
            }
            else -> {
                title.text = "$base · CarLink"
                // 0.7.14：指南跟随「无线/有线」Tab —— 有线档给 USB 数据口 + 手机弹窗验证指引，
                // 无线档保留原有 OPPO / 小米步骤。
                // 0.7.14 后：支持范围总述提到最上面（白字），避免 OPPO 用户看到「Wi-Fi 直连」
                // 以为不能用 USB 有线；有线档第一行也是这句，实际指引在后两行。
                line0?.visibility = View.VISIBLE
                line0?.setText(R.string.home_carlink_all_android)
                if (app.settings.usbLinkPreferred) {
                    line1.setText(R.string.home_carlink_wired)
                    line2.setText(R.string.home_carlink_wired_check)
                } else {
                    line1.setText(R.string.home_carlink_oppo)
                    line2.setText(R.string.home_carlink_xiaomi)
                }
                line3.visibility = View.GONE
            }
        }
    }

    private fun highlightModeButton(mode: ProjectionMode) {
        // HiCar Tab 选中时不点亮 CarLink/CarPlay —— 切换 Tab 由 highlightHiCarButton 统一收口。
        if (hicarSelected) return
        listOf(
            R.id.mode_carlink to ProjectionMode.CARLINK,
            R.id.mode_carlife to ProjectionMode.CARLIFE,
            R.id.mode_carplay to ProjectionMode.CARPLAY,
        ).forEach { (id, m) ->
            view?.findViewById<View>(id)?.isSelected = (m == mode)
        }
    }

    private fun updateModeHint(mode: ProjectionMode) {
        val hint = view?.findViewById<TextView>(R.id.mode_hint) ?: return
        hint.text = when (mode) {
            ProjectionMode.CARLINK -> getString(R.string.mode_hint_carlink)
            ProjectionMode.CARLIFE -> getString(R.string.mode_hint_carlife)
            ProjectionMode.CARPLAY -> getString(R.string.mode_hint_carplay)
        }
    }

    override fun onDestroyView() {
        // 进度对话框 setCancelable(false)：视图销毁后必须收口，否则挂住 Activity 锁死界面。
        if (::updateController.isInitialized) updateController.release()
        unregisterCarLifeUsbAutoConnect()
        super.onDestroyView()
    }

    /** 赞赏二维码放大弹窗：二维码小图在卡片里点开看，方便手机扫；下方附公众号。 */
    private fun showRewardDialog() {
        val size = (resources.displayMetrics.widthPixels * 0.55f).toInt()
        val pad = size / 24
        val image = ImageView(requireContext()).apply {
            setImageResource(R.drawable.wechat_tip)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(pad, pad, pad, pad)
            layoutParams = ViewGroup.LayoutParams(size, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // 2026-12-05 用户要求：赞赏二维码上面的文字去掉，只留二维码本身（弹窗里也不再挂公众号名）。
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            addView(image)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setView(container)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * 首页常驻显示车机在已连接 WiFi 上的 station IP；仅当系统属性里能读到真实 adb 端口时
     * 才附 `:port`。Android 11+ 无线调试端口是动态随机的，普通应用读不到，绝不显示假的 5555。
     */
    private fun updateIpAddress() {
        val root = view ?: return
        val ip = com.andrerinas.openheadunit.utils.NetworkAddresses.stationIpv4(requireContext())
        val port = com.qplay.app.AdbPort.resolveOrNull()
        root.findViewById<TextView>(R.id.home_ip_label)?.setText(
            if (port == null) R.string.home_ip_label_plain else R.string.home_ip_label
        )
        root.findViewById<TextView>(R.id.home_ip_address)?.text = when {
            ip.isNullOrBlank() -> getString(R.string.home_ip_unavailable)
            port == null -> ip
            else -> getString(R.string.home_ip_address, ip, port)
        }
    }

    override fun onViewCreated(view: View, state: Bundle?) {
        applyResponsiveLayout(view)
        addProfileHint(view)
        // debug 全量日志包：开局即全量 logcat 采集 + 首页一键导出（正式包不执行）。
        if (com.andrerinas.openheadunit.BuildConfig.DEBUG) setupDebugFullLog(view)
        updateIpAddress()
        // 首页左上角：品牌名后直接跟版本号（0.2.9.6 用户要求，便于一眼确认装的是哪版）。
        view.findViewById<TextView>(R.id.version_label)?.text =
            "v" + com.andrerinas.openheadunit.BuildConfig.VERSION_NAME
        // 赞赏二维码（0.3.1 用户要求）：放在首页状态卡右半边，点开可放大扫码。
        view.findViewById<View>(R.id.reward_qr)?.setOnClickListener { showRewardDialog() }
        view.findViewById<View>(R.id.settings_button).setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        // 软件更新检测升级（iCAR03，2026-11-28 用户要求）：首页直达，与设置页共用
        // UpdatePromptController（会话门禁/in-flight 守卫/不可取消进度框/下载安装全在一处）。
        updateController = UpdatePromptController(object : UpdatePromptController.Host {
            override fun contextOrNull(): Context? = if (isAdded && view != null) context else null
            override fun onUpdateStateChanged() = Unit
            override fun launchIntent(intent: Intent) { startActivity(intent) }
        })
        view.findViewById<View>(R.id.update_check_button)?.setOnClickListener {
            updateController.start()
        }
        // 旋转显示（2026-12-03 用户要求）：一键 横↔竖，界面与投屏画布一起转，落盘持久化。
        // 2026-12-29：CarLife 会话在跑时（包括已连上但人停在首页）先断开，等界面按新方向
        // 重建后由新首页按新画布重新连接 —— 否则手机仍按旧方向推流，投屏页要等手动断开重连才转。
        view.findViewById<View>(R.id.rotate_button)?.setOnClickListener {
            if (currentMode == ProjectionMode.CARLIFE &&
                (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected)
            ) {
                AppLog.i("Home: 旋转显示 — CarLife 会话按新画布重连（先断开）")
                CarLifeManager.restartAfterOrientationChange = true
                runCatching { CarLifeManager.disconnect() }
            }
            val nowLandscape = ScreenOrientationLock.toggle(requireActivity())
            Toast.makeText(
                requireContext(),
                if (nowLandscape) R.string.home_rotate_toast_landscape
                else R.string.home_rotate_toast_portrait,
                Toast.LENGTH_SHORT
            ).show()
        }
        // 无线/有线 Tab（iCAR03，2026-11-17 用户决策：通道严格互斥，切 Tab 即生效）。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.link_mode_tabs)?.let { tabs ->
            tabs.check(if (app.settings.usbLinkPreferred) R.id.link_mode_usb else R.id.link_mode_wireless)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val wantUsb = checkedId == R.id.link_mode_usb
                if (app.settings.usbLinkPreferred == wantUsb) return@addOnButtonCheckedListener
                if (!wantUsb) WirelessCapabilityNotice.showOnce(requireContext())
                app.settings.usbLinkPreferred = wantUsb
                AppLog.i("Home: 连接方式 Tab → ${if (wantUsb) "USB 有线" else "无线"}（严格互斥：断开当前连接并切换通道）")
                // 建网 Tab / 热点配置区的可见性统一交给 applyModeVisibility（与建网 Tab 同一口径）。
                // 之前这里切回无线时无条件把热点配置区设为 VISIBLE，导致 WLAN 直连下也会弹出
                // 热点名称/密码框；现在只有当前建网方式是「车机热点(ap)」才显示。
                applyModeVisibility(currentMode)
                app.icocaBridge.switchLinkChannel(wantUsb)
                updateGuideCard()
                // CarLife 之前完全没接这个 Tab：切了链路 CarLife 会话照旧跑在旧链路上，
                // 用户看到的就是「切换无线和有线没区别」（2026-12-03）。这里把旧会话断掉，
                // 回到投屏页会按新档位重新 startConnect。
                if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) {
                    runCatching { CarLifeManager.disconnect() }
                    AppLog.i("Home: 已断开 CarLife 旧链路，回投屏页按新档位重连")
                }
                render(app.icocaBridge.state.value)
            }
        }
        // CarLink 无线建网方式（2026-12-10 用户要求）：和 HiCar Tab 一样放在首页，
        // 不再藏进「连接设置」。WLAN直连=p2p，车机热点=ap，与设置页 selectMode 同一口径。
        view.findViewById<MaterialButtonToggleGroup>(R.id.carlink_wifi_tabs)?.let { tabs ->
            tabs.check(if (ApReusePrefs.transport(requireContext()) == "ap") R.id.carlink_wifi_hotspot else R.id.carlink_wifi_direct)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val wantAp = checkedId == R.id.carlink_wifi_hotspot
                if (ApReusePrefs.transport(requireContext()) == if (wantAp) "ap" else "p2p") {
                    // 即使没切换，也同步一次可见性（首次渲染时可能没对上）
                    view.findViewById<View>(R.id.carlink_hotspot_config)
                        .visibility = if (wantAp) View.VISIBLE else View.GONE
                    return@addOnButtonCheckedListener
                }
                switchCarLinkTransport(wantAp)
            }
        }
        // 车载热点内联配置（0.6.8）：选「车机热点」时显示名称/密码输入框，回车即保存。
        val hotspotConfig = view.findViewById<View>(R.id.carlink_hotspot_config)
        val ssidInput = view.findViewById<EditText>(R.id.carlink_hotspot_ssid)
        val pwdInput = view.findViewById<EditText>(R.id.carlink_hotspot_password)
        // 预填当前值
        ssidInput.setText(ApReusePrefs.ssid(requireContext()).orEmpty())
        pwdInput.setText(ApReusePrefs.password(requireContext()).orEmpty())
        // 回车即保存
        fun saveHotspotConfig() {
            val ssid = ssidInput.text?.toString()?.trim().orEmpty()
            val pwd = pwdInput.text?.toString()?.trim().orEmpty()
            ApReusePrefs.setCredentials(requireContext(), ssid, pwd)
            Settings(requireContext()).apply {
                hotspotSsid = ssid
                hotspotPassword = pwd
            }
            Toast.makeText(requireContext(), "已保存", Toast.LENGTH_SHORT).show()
        }
        // 失焦即保存：用户可能点别处而非回车。两字段预填当前值，失焦时读回即正确。
        ssidInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        pwdInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        ssidInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
                saveHotspotConfig()
                true
            } else false
        }
        pwdInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveHotspotConfig()
                true
            } else false
        }
        // 失焦即保存：用户可能点别处而非回车，两种路径都覆盖
        ssidInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        pwdInput.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveHotspotConfig()
        }
        // 初始可见性：按当前 transport 决定
        val isAp = ApReusePrefs.transport(requireContext()) == "ap"
        hotspotConfig.visibility = if (isAp) View.VISIBLE else View.GONE
        // 车机热点频段（2026-12-13 用户要求：像 HiCar 那样放在启动页帧率下面、常显）。
        // 读写的就是全局 ask-five-ghz，与 IccoaFiveGhzGate 建网时同一个值 —— 不另存一份，
        // 免得首页和全局设置各说一套。频段在建组时才读，所以是下次连接生效，这里明说。
        // 可见性由 refreshModeUi / applyHiCarVisibility 按模式控制，不在这里跟着热点配置收展。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.carlink_band_tabs)?.let { tabs ->
            tabs.check(if (app.settings.askFiveGhz) R.id.carlink_band_5 else R.id.carlink_band_24)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val want5g = checkedId == R.id.carlink_band_5
                if (want5g == app.settings.askFiveGhz) return@addOnButtonCheckedListener
                app.settings.askFiveGhz = want5g
                val band = getString(if (want5g) R.string.hicar_band_value_5 else R.string.hicar_band_value_24)
                AppLog.i("Home: CarLink 车机热点频段 → $band（下次连接生效）")
                Toast.makeText(requireContext(), getString(R.string.carlink_band_saved, band), Toast.LENGTH_SHORT).show()
            }
        }
        // 分辨率档（2K / 1080p / 720p / 自定义；自定义只影响投屏画布，不影响应用界面）。改档需重连生效。
        var suppressResTabs = false
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.cast_resolution_tabs)?.let { tabs ->
            // 2.5K 档已移除：历史遗留的 4 归位到默认 2K
            if (app.settings.castResolution == 4) app.settings.castResolution = 0
            suppressResTabs = true
            tabs.check(when (app.settings.castResolution) {
                1 -> R.id.cast_resolution_1080
                2 -> R.id.cast_resolution_720
                3 -> R.id.cast_resolution_custom
                else -> R.id.cast_resolution_2k
            })
            suppressResTabs = false
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked || suppressResTabs) return@addOnButtonCheckedListener
                val want = when (checkedId) {
                    R.id.cast_resolution_1080 -> 1
                    R.id.cast_resolution_720 -> 2
                    R.id.cast_resolution_custom -> 3
                    else -> 0
                }
                if (app.settings.castResolution == want) return@addOnButtonCheckedListener
                if (want == 3) {
                    // 自定义档：先弹宽高输入，保存成功才算切档；取消则把按钮拨回原档位。
                    CastResolutionCustomDialog.show(
                        requireContext(), app.settings,
                        onApplied = { _, _ ->
                            app.icocaBridge.reinitForResolution()
                            render(app.icocaBridge.state.value)
                        },
                        onDismiss = { applied ->
                            if (!applied) {
                                suppressResTabs = true
                                tabs.check(when (app.settings.castResolution) {
                                    1 -> R.id.cast_resolution_1080
                                    2 -> R.id.cast_resolution_720
                                    3 -> R.id.cast_resolution_custom
                                    else -> R.id.cast_resolution_2k
                                })
                                suppressResTabs = false
                            }
                        }
                    )
                    return@addOnButtonCheckedListener
                }
                app.settings.castResolution = want
                AppLog.i("Home: 投屏分辨率档 → ${when (want) {
                    1 -> "1080p"; 2 -> "720p"; else -> "2K"
                }}（改档需重连生效）")
                app.icocaBridge.reinitForResolution()
                Toast.makeText(requireContext(), R.string.cast_res_changed, Toast.LENGTH_SHORT).show()
                render(app.icocaBridge.state.value)
            }
        }
        // 已是自定义档时再点一次「自定义」= 改宽高（toggle group 对已选中按钮不再回调）。
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.cast_resolution_custom)?.setOnClickListener {
            if (app.settings.castResolution == 3) {
                CastResolutionCustomDialog.show(
                    requireContext(), app.settings,
                    onApplied = { _, _ ->
                        app.icocaBridge.reinitForResolution()
                        render(app.icocaBridge.state.value)
                    }
                )
            }
        }
        // 投屏帧率快捷档：只写偏好，下次 SDK init/重连时读取；会话中不打断当前连接。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.cast_fps_tabs)?.let { tabs ->
            tabs.check(if (app.settings.castFps == 60) R.id.cast_fps_60 else R.id.cast_fps_30)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val fps = if (checkedId == R.id.cast_fps_60) 60 else 30
                if (app.settings.castFps == fps) return@addOnButtonCheckedListener
                app.settings.castFps = fps
                AppLog.i("Home: 投屏帧率 → ${fps}fps（下次连接生效）")
                render(app.icocaBridge.state.value)
            }
        }
        // 投屏视频编码快捷档（H.264/H.265，2026-12-23 Q104 车机 HEVC 解码失败黑屏）：
        // castHevc 与分辨率同在 buildConfig/initSdk 阶段一次性读入，普通重连不会重建 config，
        // 所以切档后同分辨率一样拆 SDK 强置重量（reinitForResolution），下次连接按新编码重建。
        view.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.cast_codec_tabs)?.let { tabs ->
            tabs.check(if (app.settings.castHevc) R.id.cast_codec_h265 else R.id.cast_codec_h264)
            tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                val hevc = checkedId == R.id.cast_codec_h265
                if (app.settings.castHevc == hevc) return@addOnButtonCheckedListener
                app.settings.castHevc = hevc
                AppLog.i("Home: 投屏视频编码 → ${if (hevc) "H.265/HEVC" else "H.264"}（下次连接生效）")
                app.icocaBridge.reinitForResolution()
                Toast.makeText(requireContext(), R.string.cast_codec_changed, Toast.LENGTH_SHORT).show()
                render(app.icocaBridge.state.value)
            }
        }
        // 投屏逻辑 DPI 快捷入口：与帧率同款交互（点击弹档位，保存后下次连接生效）。
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.cast_dpi_btn)?.let { btn ->
            fun refreshDpiLabel() {
                val dpi = app.settings.castDpi
                btn.text = if (dpi == 0) "自动（车机密度）" else "DPI $dpi"
            }
            refreshDpiLabel()
            btn.setOnClickListener {
                val presets = arrayOf("自动", "120", "140", "160", "180", "200", "240")
                val customLabel = "自定义…"
                val options = presets + customLabel
                val current = app.settings.castDpi
                val idx = when {
                    current == 0 -> 0
                    else -> presets.indexOf(current.toString()).takeIf { it >= 0 } ?: (options.size - 1)
                }
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.cast_dpi_quick)
                    .setSingleChoiceItems(options, idx) { dialog, which ->
                        dialog.dismiss()
                        if (which == options.size - 1) {
                            showCustomDpiDialog(btn) { refreshDpiLabel() }
                        } else {
                            val v = if (which == 0) 0 else options[which].toInt()
                            if (app.settings.castDpi != v) {
                                app.settings.castDpi = v
                                AppLog.i("Home: 投屏 DPI → ${if (v == 0) "自动" else v.toString()}（下次连接生效）")
                                refreshDpiLabel()
                                // DPI 在 SDK init 时灌进 UCarConfig：改动会触发重连时的完整重 init，
                                // 提示用户重连即可生效（不用重启应用）。
                                Toast.makeText(
                                    requireContext(),
                                    "已保存，断开重连后生效",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                    .show()
            }
        }
        // 打开系统热点设置：车机 ROM 各异，给一个直连系统热点页的兜底入口
        //（2026-12-04 用户要求：移除 iCAR03 专属的热点控制工具分发，本应用面向全用户）。
        view.findViewById<View>(R.id.hotspot_system_settings_button)?.setOnClickListener {
            com.andrerinas.openheadunit.utils.SystemIntentLauncher.open(
                requireContext(),
                Intent("com.android.settings.WIFI_TETHER_SETTINGS")
            )
        }
        view.findViewById<View>(R.id.exit_button).setOnClickListener {
            SystemHome.go(requireContext())
        }
        view.findViewById<View>(R.id.wifi_button).setOnClickListener { openProjection() }
        view.findViewById<View>(R.id.disconnect_button)?.setOnClickListener {
            if (currentMode == ProjectionMode.CARLIFE) {
                // CarLife 的断开控制放在启动页（2026-12-03 用户要求，替代投屏页悬浮按钮）。
                AppLog.i("Home: CarLife 断开连接（启动页按钮）")
                CarLifeManager.disconnect()
                renderCarLifeSessionUi()
            } else if (currentMode == ProjectionMode.CARPLAY) {
                // CarPlay 跟 CarLife 一样：会话持续到用户在这里点「断开 CarPlay」才结束。
                AppLog.i("Home: CarPlay 断开连接（启动页按钮）")
                runCatching { CarPlayRuntime.stop() }
                renderCarPlaySessionUi()
            } else {
                AppLog.i("Home: disconnect tapped — ending the session")
                app.icocaBridge.disconnectSession()
            }
        }
        // Manual Connect：三种「没在广播」的态共用这颗按钮；CarLife 模式下它变成「打开 CarLife 投屏」。
        view.findViewById<View>(R.id.connect_button)?.setOnClickListener {
            when (currentMode) {
                ProjectionMode.CARLIFE -> {
                    // 「打开投屏」：会话已在跑就直接回投屏页（不再重置链路）；
                    // 断开连接用下面那颗「断开连接」按钮（2026-12-03 用户要求：控制放在启动页）。
                    openCarLifeProjection()
                    return@setOnClickListener
                }
                ProjectionMode.CARPLAY -> {
                    openCarPlayProjection()
                    return@setOnClickListener
                }
                ProjectionMode.CARLINK -> {
                    // 已连上时这颗按钮是「打开投屏」：回到正在跑的投屏页，不重连。
                    if (app.icocaBridge.state.value.phase == IcocaBridge.Phase.Connected) {
                        openProjection()
                        return@setOnClickListener
                    }
                }
            }
            when (app.icocaBridge.state.value.phase) {
                IcocaBridge.Phase.WaitingForHotspot -> (activity as? MainActivity)?.retryLinkStart()
                IcocaBridge.Phase.HotspotReady -> (activity as? MainActivity)?.startLinkFromReady()
                else -> if (!app.icocaBridge.connect()) {
                    Toast.makeText(requireContext(), R.string.da_connect_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
        // 长按 = CarPlay 能力自检（列缺项）。主流程不占入口，诊断收在长按里。
        view.findViewById<View>(R.id.connect_button)?.setOnLongClickListener {
            if (currentMode == ProjectionMode.CARPLAY) {
                showCarPlayDiagnostics()
                true
            } else {
                false
            }
        }
        // 「打开投屏」：CarLife 档独立一行（在「连接 / 断开连接」下面，2026-12-29 用户要求）。
        // 会话在跑时点它 = 回投屏页，不重置链路；无会话时按钮置灰，用「连接」重新发起。
        view.findViewById<View>(R.id.open_projection_button)?.setOnClickListener {
            if (currentMode == ProjectionMode.CARLIFE) {
                AppLog.i("Home: CarLife 打开投屏（启动页独立按钮）")
                openCarLifeProjection()
            }
        }
        // 手动刷新配对码：立刻重播一次，不必等 30 秒看门狗。
        view.findViewById<View>(R.id.refresh_pin_button)?.setOnClickListener {
            app.icocaBridge.refreshPairing()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { app.icocaBridge.state.collect { render(it) } }
                // CarLink 连接失败事件（0.7.13）：错误码单发事件 —— WLAN 直连反复建链失败时
                // 提示用户切换车载热点（MTK 8321 用户实测：10003 循环 + 手机被反复弹窗骚扰）。
                launch { app.icocaBridge.connectFailed.collect { onCarLinkConnectFailed(it) } }
                // CarLife 会话状态（2026-12-03；2026-12-29 改为按「投屏页是否在前台」自动拉起）：
                // 7 条通道建好、等手机推流（waitingVideo）时就要提前打开投屏页绑 Surface ——
                // 否则解码器没有 Surface 出不了首帧，connected 永远不会变 true，自动打开投屏会卡死；
                // 用户主动按返回回首页后（projectionDismissedByUser=true）不打扰。
                launch {
                    CarLifeManager.state.collect { s ->
                        val wantProjection = s.connected || (s.waitingVideo && CarLifeManager.isSessionActive())
                        if (currentMode == ProjectionMode.CARLIFE && wantProjection &&
                            !CarLifeManager.projectionShown &&
                            !CarLifeManager.projectionDismissedByUser
                        ) {
                            AppLog.i("HomeFragment: CarLife 已就绪（connected=${s.connected} waitingVideo=${s.waitingVideo}）— 自动打开投屏页")
                            openCarLifeProjection()
                        }
                        renderCarLifeSessionUi()
                    }
                }
                // CarPlay 会话状态（2026-12-03 晚）：会话现在跨页面持续，首页要能看到并断开它。
                launch { CarPlayRuntime.state.collect { renderCarPlaySessionUi() } }
            }
        }

        // Keep the AA service alive so the process (and with it the BLE advertisement) is not
        // reaped while the car sits on the standby screen.
        if (app.settings.autoStartOnBoot || app.settings.autoStartOnScreenOn) {
            ContextCompat.startForegroundService(requireContext(), Intent(requireContext(), AapService::class.java))
        }
    }

    /**
     * Paints one link state onto the standby screen.
     *
     * 配对码：只由 `state.pinCode` 是否存在决定显隐。保留期在 [IcocaBridge.updatePhase] 里，
     * 一次连接尝试失败引起的 `Advertising ⇄ Pairing` 抖动不会再让码闪掉。
     */
    private fun render(state: IcocaBridge.State) {
        val view = view ?: return
        val carlink = currentMode == ProjectionMode.CARLINK

        val status = when {
            currentMode == ProjectionMode.CARLIFE -> getString(R.string.mode_carlife)
            currentMode == ProjectionMode.CARPLAY -> getString(R.string.mode_carplay)
            else -> when (state.phase) {
                IcocaBridge.Phase.Idle,
                IcocaBridge.Phase.Advertising -> getString(R.string.da_ready)

                IcocaBridge.Phase.AwaitingUsb -> getString(R.string.da_waiting_usb)
                IcocaBridge.Phase.WaitingForHotspot -> getString(R.string.da_waiting_hotspot)
                IcocaBridge.Phase.HotspotReady -> getString(R.string.da_hotspot_ready)
                IcocaBridge.Phase.Disconnected -> getString(R.string.da_stopped)
                IcocaBridge.Phase.Pairing -> getString(R.string.da_connecting)
                IcocaBridge.Phase.Connected -> getString(R.string.da_connected)
            }
        }
        view.findViewById<TextView>(R.id.connection_status)?.text = status

        // 热点提示（iCAR03，2026-11-29 修订：车载热点改为推荐方式）。非 CarLink 模式不显示。
        view.findViewById<TextView>(R.id.hotspot_notice)?.let { notice ->
            if (!carlink) return@let
            val carHotspotMode = !app.settings.usbLinkPreferred &&
                app.settings.wifiConnectionMode == 3 && app.settings.nativeApTransport == 1
            val hotspotState = com.qplay.app.CarHotspotStatus.probe(requireContext())
            val hotspotOn = hotspotState == com.qplay.app.HotspotState.ENABLED
            when {
                carHotspotMode && hotspotOn -> {
                    notice.setText(R.string.hotspot_ap_on_notice)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_ok))
                }
                carHotspotMode && hotspotState == com.qplay.app.HotspotState.UNKNOWN -> {
                    notice.setText(R.string.hotspot_ap_unknown_notice)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_muted))
                }
                carHotspotMode -> {
                    notice.setText(R.string.hotspot_ap_off_notice)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_warn))
                }
                !app.settings.usbLinkPreferred && hotspotOn -> {
                    notice.setText(R.string.hotspot_on_warning)
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_warn))
                }
                else -> {
                    notice.setText(
                        if (app.settings.usbLinkPreferred) R.string.hotspot_usb_notice
                        else R.string.hotspot_off_notice
                    )
                    notice.setTextColor(ContextCompat.getColor(requireContext(), R.color.da_muted))
                }
            }
        }

        // 配对码块：非 CarLink 模式一律不显示（CarLife 无码，CarPlay 无会话）。
        val code = state.pinCode
        view.findViewById<View>(R.id.pairing_code_block)?.let { block ->
            val show = carlink && !code.isNullOrBlank()
            if (show) view.findViewById<TextView>(R.id.pairing_code)?.text = code
            block.visibility = if (show) View.VISIBLE else View.GONE
            // 只在「码真的变了 / 显隐真的变了」时落一行日志：判断「码是不是每 1 秒换一个」
            // 只能靠这条，SDK 侧的 onPinCode 是 5 分钟节流过的。
            if (show && code != lastShownPin) {
                AppLog.i("Home: 配对码显示 → $code")
                lastShownPin = code
            } else if (!show && lastShownPin != null) {
                AppLog.i("Home: 配对码隐藏（上一枚 $lastShownPin）")
                lastShownPin = null
            }
        }

        val connected = state.phase == IcocaBridge.Phase.Connected
        view.findViewById<View>(R.id.wifi_button)?.visibility =
            if (carlink && connected) View.VISIBLE else View.GONE

        // 「打开投屏」与「断开连接」各占一半，常驻显示（用户 2026-12-05：切 Tab 后不能消失）。
        // 没有会话时「断开连接」置灰，而不是整颗藏起来。
        view.findViewById<View>(R.id.disconnect_button)?.visibility = View.VISIBLE
        if (currentMode == ProjectionMode.CARLINK) {
            view.findViewById<View>(R.id.disconnect_button)?.let { btn ->
                btn.isEnabled = connected
                btn.alpha = if (connected) 1f else 0.45f
            }
        }

        val stopped = state.phase == IcocaBridge.Phase.Disconnected
        val waitingHotspot = state.phase == IcocaBridge.Phase.WaitingForHotspot
        val hotspotReady = state.phase == IcocaBridge.Phase.HotspotReady

        // CarLife / CarPlay 模式下这颗按钮是模式入口，不是「恢复广播」。
        view.findViewById<View>(R.id.connect_button)?.let { button ->
            if (!carlink) {
                // CarPlay 档这颗按钮 = 「跑一次能力自检」，告诉用户缺哪几项硬件，
                // 而不是点一下就弹一句「不支持」（那样等于什么都没说）。
                button.visibility = View.VISIBLE
                button.isEnabled = true
                button.alpha = 1f
                (button as? TextView)?.setText(
                    if (currentMode == ProjectionMode.CARPLAY) R.string.home_carplay_check
                    else R.string.da_open
                )
            } else {
                // CarLink：按钮常驻。连上时它就是「打开投屏」，没连上才是「重新连接」。
                button.visibility = View.VISIBLE
                button.isEnabled = true
                button.alpha = 1f
                (button as? TextView)?.setText(
                    when {
                        waitingHotspot -> R.string.hotspot_gate_open_settings
                        connected -> R.string.da_open
                        else -> R.string.da_reconnect
                    }
                )
            }
        }

        // 刷新配对码：会话中 / 停机 / 等热点 / 有线档都没有广播可刷。
        view.findViewById<View>(R.id.refresh_pin_button)?.visibility =
            if (!carlink) View.GONE
            else if (connected || stopped || waitingHotspot || hotspotReady ||
                state.phase == IcocaBridge.Phase.AwaitingUsb
            ) View.GONE else View.VISIBLE

        // 说明文本：三种模式各说各的。CarPlay 的结论已经在 mode_hint 里写全，
        // 同一段话在卡片里连出两遍没有意义 —— 底部那条直接收起。
        view.findViewById<TextView>(R.id.hint_text)?.let { hint ->
            hint.visibility = if (hicarSelected || currentMode == ProjectionMode.CARPLAY) View.GONE else View.VISIBLE
            // CarLife 无线档要把本机 Wi-Fi 地址写出来：发现是局域网广播/扫描，不在同一网段就永远等不到。
            val carlifeWireless = currentMode == ProjectionMode.CARLIFE && !app.settings.carlifeWired
            val text: CharSequence = when {
                carlifeWireless -> getString(
                    R.string.da_hint_carlife_wireless,
                    carlifeLocalIpv4() ?: getString(R.string.home_ip_unavailable),
                )
                currentMode == ProjectionMode.CARLIFE -> getString(R.string.da_hint_carlife)
                stopped -> getString(R.string.da_stopped_hint)
                waitingHotspot -> getString(R.string.da_waiting_hotspot_hint)
                hotspotReady -> getString(R.string.da_hotspot_ready_hint)
                state.phase == IcocaBridge.Phase.AwaitingUsb -> getString(R.string.da_waiting_usb_hint)
                app.settings.usbLinkPreferred -> getString(R.string.link_mode_usb_hint)
                else -> getString(R.string.da_hint)
            }
            hint.text = text
        }

        // CarLife / CarPlay 档：会话状态覆盖上面按模式写死的文案（按钮文案 / 状态行）。
        // 「打开投屏」独立按钮只在 CarLife 档出现（放在「连接 / 断开连接」下面，2026-12-29）。
        view.findViewById<View>(R.id.open_projection_button)?.visibility =
            if (!hicarSelected && currentMode == ProjectionMode.CARLIFE) View.VISIBLE else View.GONE
        if (currentMode == ProjectionMode.CARLIFE) renderCarLifeSessionUi()
        if (currentMode == ProjectionMode.CARPLAY) renderCarPlaySessionUi()

        // 两颗按钮都没东西可显示时整行收起，避免留一条 64dp 的空行。
        run {
            val v = view ?: return@run
            val row = v.findViewById<View>(R.id.link_action_row)
            val cb = v.findViewById<View>(R.id.connect_button)
            val db = v.findViewById<View>(R.id.disconnect_button)
            row?.visibility = if (hicarSelected) View.GONE
            else if (cb?.visibility == View.VISIBLE || db?.visibility == View.VISIBLE)
                View.VISIBLE else View.GONE
        }
    }

    /**
     * 启动页 CarLife 会话 UI（2026-12-03 用户要求）：
     *  · 「打开投屏」按钮 → 会话在跑时变「断开连接」，再点一次只断开、不进投屏页；
     *  · 状态行 → 显示「已连接」或 CarLifeManager 的实时进度（等待手机连入 / 正在建链 N/7…）。
     */
    private fun renderCarLifeSessionUi() {
        val v = view ?: return
        if (currentMode != ProjectionMode.CARLIFE) return
        val st = CarLifeManager.state.value
        val active = CarLifeManager.isSessionActive()
        // 2026-12-29 用户要求：左键恢复为「连接」（断开后还能在这里重新发起连接），
        // 「打开投屏」独立放到下一行，不再占用「连接」按钮的位置。
        // 会话在跑（建链中/已连接）时「连接」置灰不可点，避免已连上还误点「连接」。
        v.findViewById<View>(R.id.connect_button)?.let { button ->
            (button as? TextView)?.setText(R.string.da_reconnect)
            button.isEnabled = !active
            button.alpha = if (active) 0.45f else 1f
        }
        // 断开连接与「连接」各占一半：常驻显示，无会话时置灰（2026-12-03 用户要求「拆成两半」）。
        v.findViewById<View>(R.id.disconnect_button)?.let { btn ->
            btn.visibility = View.VISIBLE
            btn.isEnabled = active
            btn.alpha = if (active) 1f else 0.45f
        }
        // 「打开投屏」独立一行：会话在跑时可点（回投屏页），无会话时置灰。
        v.findViewById<View>(R.id.open_projection_button)?.let { btn ->
            btn.visibility = if (hicarSelected) View.GONE else View.VISIBLE
            btn.isEnabled = active
            btn.alpha = if (active) 1f else 0.45f
        }
        v.findViewById<TextView>(R.id.connection_status)?.let { status ->
            status.text = when {
                st.connected -> getString(R.string.da_connected)
                active && st.message.isNotBlank() -> st.message
                else -> getString(R.string.mode_carlife)
            }
        }
    }

    /**
     * 启动页 CarPlay 会话 UI（2026-12-03 晚）：
     *  · 会话跨页面持续，所以首页必须能看见它 —— 已连接/正在启动/等 iPhone，直接显示实时状态；
     *  · 「打开投屏」= 回投屏页（画面热挂，不重连）；「断开连接」= 真正停掉 CarPlay 会话。
     */
    private fun renderCarPlaySessionUi() {
        val v = view ?: return
        if (currentMode != ProjectionMode.CARPLAY) return
        val st = CarPlayRuntime.state.value
        val active = CarPlayRuntime.isRunning()
        v.findViewById<View>(R.id.connect_button)?.let { button ->
            (button as? TextView)?.setText(R.string.da_open)
        }
        v.findViewById<View>(R.id.disconnect_button)?.let { btn ->
            btn.visibility = View.VISIBLE
            btn.isEnabled = active
            btn.alpha = if (active) 1f else 0.45f
        }
        v.findViewById<TextView>(R.id.connection_status)?.let { status ->
            status.text = when {
                st.connected -> getString(R.string.da_connected)
                active && st.status.isNotBlank() -> st.status
                else -> getString(R.string.mode_carplay)
            }
        }
    }

    private fun openProjection() {
        OwnScreenStart.start(requireActivity(), IcocaProjectionActivity.intent(requireContext()))
    }

    /** CarLife 投屏页自带 SDK init + 连接（见 CarLifeProjectionActivity.onCreate）。 */
    private fun openCarLifeProjection() {
        CarLifeManager.init(requireContext().applicationContext)
        // 手动打开投屏：清掉「用户已返回首页」标记，并先标记投屏页已打开，避免连续状态回调重复拉起。
        CarLifeManager.projectionDismissedByUser = false
        CarLifeManager.projectionShown = true
        // 按当前通道启动：无线 = CarLife+ 局域网发现；有线 = USB AOA。
        // 会话已在跑就直接回投屏页（不重置链路），首次点击也能用。
        if (!CarLifeManager.isSessionActive() && !CarLifeManager.state.value.connected) {
            CarLifeManager.startConnect(wireless = !app.settings.carlifeWired)
        }
        OwnScreenStart.start(requireActivity(), CarLifeProjectionActivity.intent(requireActivity()))
    }

    /**
     * CarLife 无线/有线小 Tab 切换（2026-12-18）。
     *
     * 两档网络前提完全不同，切换时必须把旧会话整段停掉：无线会话还占着发现 socket / 解码器，
     * 有线会话还占着 AOA 配件与仲裁租约。停完后按新档位立即起链路，用户不用再手动点一次。
     */
    private fun switchCarLifeLinkChannel(wantWired: Boolean) {
        val wasActive = CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected
        app.settings.carlifeWired = wantWired
        AppLog.i("Home: CarLife 连接方式 → ${if (wantWired) "USB 有线" else "无线"}（切换通道，断开旧会话）")
        if (wasActive) runCatching { CarLifeManager.disconnect() }
        syncCarLifeUsbAutoConnect()
        if (currentMode == ProjectionMode.CARLIFE && !hicarSelected) {
            CarLifeManager.init(requireContext().applicationContext)
            // disconnect() 与 startConnect() 都 post 到主线程 Handler，先 post 的先执行，顺序安全。
            CarLifeManager.startConnect(wireless = !wantWired)
            if (!wantWired) warnCarLifeOffline()
        }
        render(app.icocaBridge.state.value)
        updateGuideCard()
    }

    /** 无线档进入时若没连任何 Wi-Fi，给一次明确提示；扫描仍继续，等网络就绪后自动发现。 */
    private fun warnCarLifeOffline() {
        if (carlifeLocalIpv4().isNullOrBlank()) {
            Toast.makeText(
                requireContext(),
                "车机当前未连 Wi-Fi：请先让车机连上手机热点，或与手机连同一个 Wi-Fi",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** 首页已选 CarLife 无线且没有会话时，补挂发现（重启应用/回到首页都能自动扫描）。 */
    private fun startCarLifeWirelessIfIdle(warnIfOffline: Boolean = false) {
        if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) return
        CarLifeManager.init(requireContext().applicationContext)
        AppLog.i("HomeFragment: CarLife 无线模式 — 启动 CarLife+ 发现/扫描")
        CarLifeManager.startConnect(wireless = true)
        if (warnIfOffline) warnCarLifeOffline()
    }

    /** 本机用于 CarLife 无线提示的地址：优先 station IP，车机自建热点时退回 AP 侧 IPv4。 */
    private fun carlifeLocalIpv4(): String? =
        com.andrerinas.openheadunit.utils.NetworkAddresses.stationIpv4(requireContext())
            ?: runCatching {
                com.andrerinas.openheadunit.carlife.LanPeers.localV4().firstOrNull()?.hostAddress
            }.getOrNull()

    /** 有线 CarLife：插线即自动连接；只在 CarLife 有线档且当前选中时注册。 */
    private fun syncCarLifeUsbAutoConnect() {
        val want = currentMode == ProjectionMode.CARLIFE && app.settings.carlifeWired && !hicarSelected
        if (want) {
            registerCarLifeUsbAutoConnect()
        } else {
            unregisterCarLifeUsbAutoConnect()
        }
    }

    private fun registerCarLifeUsbAutoConnect() {
        if (carLifeUsbAttachReceiver != null) return
        val filter = android.content.IntentFilter(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                if (intent.action != android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) return
                if (currentMode != ProjectionMode.CARLIFE || !app.settings.carlifeWired) return
                if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) return
                AppLog.i("HomeFragment: CarLife USB 设备接入 — 自动启动有线连接")
                CarLifeManager.startConnect(wireless = false)
            }
        }
        // USB_ATTACHED 是系统广播：Android 14+ 动态注册必须显式声明导出，否则 SecurityException。
        ContextCompat.registerReceiver(
            requireContext(), receiver, filter, ContextCompat.RECEIVER_EXPORTED,
        )
        carLifeUsbAttachReceiver = receiver
        carLifeUsbReceiverContext = requireContext()
    }

    private fun unregisterCarLifeUsbAutoConnect() {
        val receiver = carLifeUsbAttachReceiver ?: return
        val ctx = carLifeUsbReceiverContext
        carLifeUsbAttachReceiver = null
        carLifeUsbReceiverContext = null
        if (ctx != null) runCatching { ctx.unregisterReceiver(receiver) }
    }

    /** CarPlay 投屏页在 surfaceCreated 里拉起协议栈（见 CarPlayProjectionActivity）。 */
    private fun openCarPlayProjection() {
        OwnScreenStart.start(
            requireActivity(),
            com.andrerinas.openheadunit.carplay.CarPlayProjectionActivity.intent(requireActivity()),
        )
    }

    /**
     * CarPlay 能力自检（2026-12-03）。
     *
     * CarPlay 会话的第一跳是 MFi 认证：iPhone 要一套 Apple 签发的 P-256 设备证书对
     * challenge 签名，验不过就不会把 USB 枚举成 NCM 网卡，后面的 AirPlay 信令一步都走不了。
     * 本机没有 MFi 芯片 → 这条路当前必然不通，与其给一句「不支持」，不如把缺哪几项列清楚：
     * 用户要么去补硬件（CH341 + 认证芯片 / 板载 I2C），要么换成 CarLife/CarLink。
     *
     * 内容用可滚动 TextView 承载 —— 8 项全展开会超出 AlertDialog 的默认高度。
     */
    private fun showCarPlayDiagnostics() {
        val ctx = requireContext()
        val items = com.andrerinas.openheadunit.utils.CarPlayDiagnostics.run(ctx)
        val verdict = com.andrerinas.openheadunit.utils.CarPlayDiagnostics.verdict(items)
        val summary = com.andrerinas.openheadunit.utils.CarPlayDiagnostics.summary(items)
        val body = buildString {
            appendLine("CarPlay 自检 · $summary")
            appendLine()
            appendLine(verdict)
            appendLine()
            items.forEach { appendLine(it.line()) }
        }.trimEnd()

        val text = TextView(ctx).apply {
            text = body
            setTextIsSelectable(true)
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            textSize = 13f
        }
        val scroll = android.widget.ScrollView(ctx).apply { addView(text) }

        android.app.AlertDialog.Builder(ctx)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    companion object {
        // Retained for existing automation entry points; self projection has no standby control.

        /**
         * WLAN 直连连续多少次 10003（P2P 建链失败）后建议切换车载热点。
         *
         * 阈值太小会把「单次抖动」也当「车机不支持」；太大在 30 秒一轮的空转重播里
         * 用户要多挨几分钟弹窗。3 次 ≈ 1.5~2 分钟，既确认是持续性问题又不拖太久。
         */
        private const val P2P_BRINGUP_FAIL_SUGGEST_THRESHOLD = 3

        /**
         * 切模式停完旧链路后，复查「手机是否还停在 AOA 配件模式」的延迟。
         *
         * 手机退出 accessory 模式要几秒（AOA 没有「主机让设备退出配件模式」的命令，只能等它
         * 自己回落），紧接着查几乎必然还是 0x18D1；800ms 实测足以把「正常回落」和「真的卡死」
         * 分开，再长用户会以为切模式没反应。
         */
        private const val AOA_STUCK_RECHECK_DELAY_MS = 800L
    }
}

/** 小桥：HomeFragment 需要在切模式时按「新起一次链」的语义拉起 ICCOA。 */
internal object MainActivityBridge {
    fun startLink(activity: MainActivity) {
        // ensureIcocaStarted 是 private，这里走公开的 startLinkFromReady / 权限路径即可：
        // 权限不齐时 MainActivity 会自己请求，链路在 onResume 里续上。
        activity.startLinkFromReady()
    }
}
