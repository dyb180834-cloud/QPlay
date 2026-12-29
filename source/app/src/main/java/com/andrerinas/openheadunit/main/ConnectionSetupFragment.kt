package com.andrerinas.openheadunit.main

import android.content.Intent
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.SystemIntentLauncher
import com.qplay.app.ApReusePolicy
import com.qplay.app.ApReusePrefs
import com.qplay.app.CarHotspotStatus
import com.qplay.app.HotspotState
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** A guided entry point to the existing native wireless transports. */
class ConnectionSetupFragment : Fragment() {
    private val settings get() = Settings(requireContext())
    private var content: LinearLayout? = null
    private var pendingCarHotspotSetup = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        pendingCarHotspotSetup = state?.getBoolean("pending_car_hotspot") ?: false
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pending_car_hotspot", pendingCarHotspotSetup)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        ScrollView(requireContext()).apply {
            setBackgroundColor(color(R.color.da_background))
            isFillViewport = true
            content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(32), dp(20), dp(32), dp(32))
            }
            addView(content)
        }

    override fun onResume() { super.onResume(); render() }
    override fun onDestroyView() { content = null; super.onDestroyView() }

    private fun render() {
        val root = content ?: return
        val scroll = root.parent as? ScrollView
        val previousScroll = scroll?.scrollY ?: 0
        root.removeAllViews()
        root.addView(MaterialToolbar(requireContext()).apply {
            title = getString(R.string.da_connection_setup)
            setTitleTextColor(color(R.color.da_text))
            setNavigationIcon(R.drawable.ic_arrow_back_white)
            setNavigationOnClickListener { findNavController().popBackStack() }
        })
        text(root, getString(R.string.setup_intro), 28)
        text(root, getString(R.string.setup_saved_details_hint), 16)
        card(root, getString(R.string.setup_choose_connection)) { box ->
            // 启动页的 Tab（在主页"已断开连接"卡片上，2026-11-17 用户决策）才是"无线/有线"的选择处；
            // 这里只保留无线两档。2026-11-29 用户决策：Wi-Fi 直连为主（兼容性最好，OPPO 也只能用直连），
            // 车载热点降为备选。
            val options = listOf(
                Triple(0, getString(R.string.setup_wi_fi_direct), getString(R.string.setup_wifi_direct_hint)),
                Triple(1, getString(R.string.setup_built_in_car_hotspot), getString(R.string.setup_car_hotspot_hint))
            )
            val wide = resources.configuration.screenWidthDp >= 850
            val choices = LinearLayout(requireContext()).apply {
                orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            }
            box.addView(choices)
            for ((index, choice) in options.withIndex()) {
                val (mode, title, hint) = choice
                val option = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
                choices.addView(option, if (wide) LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index > 0) marginStart = dp(16)
                } else LinearLayout.LayoutParams(-1, -2))
                val selected = if (pendingCarHotspotSetup) mode == 1 else settings.wifiConnectionMode == 3 && settings.nativeApTransport == mode
                button(option, title, selected) {
                    if (mode == 1) { pendingCarHotspotSetup = true; render() } else selectMode(mode)
                }
                text(option, hint, 16)
            }
        }
        // HiCar 卡片已移除（2026-12-13 用户要求）：HiCar 全部设置（连接方式、车机热点、
        // 频段、蓝牙地址、导航/音乐声道）搬到启动页 HiCar Tab 内联完成，设置页不再保留入口。
        if (pendingCarHotspotSetup || (settings.wifiConnectionMode == 3 && settings.nativeApTransport == 1)) {
            card(root, getString(R.string.setup_configure_hotspot)) { box ->
                // iCAR03（2026-11-29 用户决策）：车载热点是备选方式 —— 部分手机（如 OPPO Car+）连接时
                // 会关闭 Wi-Fi、只能走直连，所以默认推荐 Wi-Fi 直连；这里仍保留完整的开热点引导。
                text(box, getString(R.string.setup_hotspot_instructions), 16)
                text(box, when (com.andrerinas.openheadunit.utils.SoftApStateReader.read(requireContext())) {
                    com.andrerinas.openheadunit.aap.SoftApState.ENABLED -> getString(R.string.setup_hotspot_on)
                    com.andrerinas.openheadunit.aap.SoftApState.NOT_ENABLED -> getString(R.string.setup_hotspot_off)
                    else -> getString(R.string.setup_hotspot_unknown)
                }, 16)
                button(box, getString(R.string.setup_open_car_hotspot_settings)) { openSystem(Intent("com.android.settings.WIFI_TETHER_SETTINGS")) }
                // 热点凭据只由用户手填（2026-12-05 用户要求）：不再「从车机读取」——反射通道
                // 与非无障碍抓取在 WeCar ROM 上都不可靠，读到的也不一定是用户想用的那一个。
                // 填写即保存：保存时同步写 Settings 与 ApReusePrefs，下一次建链即注入。
                if (pendingCarHotspotSetup) text(box, getString(R.string.setup_hotspot_manual_hint), 16)
                // 凭据缺失/不合法时给出非阻塞警示（2026-12-05）：车载热点模式只决定「用 AP 广播」，
                // 车机热点本身由用户打开；名称/密码是我们能告诉手机的唯一线索，不填或填错时
                // 手机要么连不上、要么提示密码错误（填对过一次并保存在手机里的场景除外）。
                if (pendingCarHotspotSetup &&
                    !(ApReusePolicy.isValidSsid(settings.hotspotSsid) &&
                        ApReusePolicy.isValidPassphrase(settings.hotspotPassword))
                ) {
                    text(box, getString(R.string.setup_hotspot_missing_warn), 16)
                }
                button(box, if (pendingCarHotspotSetup) getString(R.string.setup_save_and_use_hotspot) else getString(R.string.setup_edit_hotspot, settings.hotspotSsid.ifEmpty { getString(R.string.setup_not_set) })) { editHotspot(pendingCarHotspotSetup) }
                // 已保存过热点凭据：不必再填一遍，一键启用该模式（0.2.9.6）。
                if (pendingCarHotspotSetup && settings.hotspotSsid.isNotBlank()) {
                    button(box, getString(R.string.setup_use_saved_hotspot, settings.hotspotSsid)) {
                        selectMode(1)
                    }
                }
                if (pendingCarHotspotSetup) text(box, getString(R.string.setup_hotspot_pending), 16)

                // 「自动开启热点」开关已移除（2026-10-30）：热点开关的所有权交还用户。
                // 该开关从来没有实现过（代码里没有任何 setWifiApEnabled/startTethering 调用），
                // 摆在这里只会让人以为 QPlay 会替自己开关热点；而一旦真的去接管，AP 复用判定
                // 失败时 SDK 会先 stopTethering 把用户刚打开的热点关掉（实测 caller:com.qplay.app）。

                // --- AP 通道复用不再单设任何入口（2026-10-24 用户决策）---
                // 复用车机热点 = 「车载热点」连接方式本身：selectMode 写 transport=ap 并保证 flag 默认开；
                // 凭据由上方「编辑热点」对话框统一保存（同步写 ApReusePrefs）；状态展示与跳转
                // 由本卡片既有的状态文本和「打开车载热点设置」承担。偏好键不变，注入逻辑在
                // IccoaManager 建链前照常读取（transport=ap && flag=true 才注入）。
            }
        } else if (settings.wifiConnectionMode != 3) {
            card(root, getString(R.string.setup_select_mode)) { box ->
                text(box, getString(R.string.setup_existing_connection_hint), 16)
            }
        } else {
            card(root, getString(R.string.setup_prepare_car)) { box ->
                text(box, getString(R.string.setup_wifi_direct_instructions), 16)
                button(box, getString(R.string.native_local_hotspot_wifi_settings)) { openSystem(Intent(SystemSettings.ACTION_WIFI_SETTINGS)) }
                // AP/P2P 射频互斥（实测定案：热点开启时 setWifiEnabled(true) 直接失败，
                // P2P 建链报 10003/10008）。关闭热点需要系统特权（TETHER_PRIVILEGED），
                // 第三方 app 无法代做 → 探测到 ENABLED 就引导用户去系统设置手动关闭；
                // UNKNOWN 按「未开启」处理、不阻塞（见 CarHotspotStatus 的三级回退纪律）。
                if (CarHotspotStatus.probe(requireContext()) == HotspotState.ENABLED) {
                    text(box, getString(R.string.setup_p2p_hotspot_conflict_hint), 16)
                    button(box, getString(R.string.setup_p2p_turn_off_hotspot)) {
                        openSystem(Intent("com.android.settings.WIFI_TETHER_SETTINGS"))
                    }
                }
            }
        }
        card(root, getString(R.string.setup_pair_and_connect)) { box ->
            text(box, getString(R.string.setup_pair_instructions), 16)
            button(box, getString(R.string.setup_open_bluetooth_settings)) { openSystem(Intent(SystemSettings.ACTION_BLUETOOTH_SETTINGS)) }
            button(box, getString(R.string.setup_review_app_permissions)) { findNavController().navigate(R.id.permissionsFragment) }
            button(box, getString(R.string.setup_done_return_to_diauto)) { requireActivity().finish() }.isEnabled = !pendingCarHotspotSetup
        }
        scroll?.post { scroll.scrollTo(0, previousScroll) }
    }

    private fun selectMode(mode: Int) {
        pendingCarHotspotSetup = false
        // 先读旧值再写：transport 实际变化且 SDK 已初始化时，改动在本进程内不会生效
        // （IccoaManager.start() init-once，buildConfig() 只在首次初始化读 transport）。
        val oldTransport = ApReusePrefs.transport(requireContext())
        val newTransport = if (mode == 1) "ap" else "p2p"
        settings.nativeApTransport = mode
        settings.wifiConnectionMode = 3
        // 「复用车机热点」开关已删除：选「车载热点」即等于复用（transport=ap + flag 置回默认开，
        // 自愈历史上手动关过 flag 的存量设备）；Wi-Fi Direct → p2p，注入自然不生效。
        ApReusePrefs.setTransport(requireContext(), newTransport)
        if (newTransport != oldTransport) WirelessCapabilityNotice.showOnce(requireContext())
        if (mode == 1) ApReusePrefs.setFlag(requireContext(), true)
        val sdkLive = App.provide(requireContext()).icocaBridge.manager.isSdkInitialized()
        if (newTransport != oldTransport && sdkLive) {
            MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                .setTitle(getString(R.string.setup_restart_needed_title))
                .setMessage(getString(R.string.setup_restart_needed_msg))
                .setPositiveButton(getString(R.string.setup_restart_needed_now)) { _, _ -> restartApp() }
                .setNegativeButton(getString(R.string.setup_restart_needed_later), null)
                .show()
        }
        render()
    }

    /**
     * 排一个 200ms 后拉起 MainActivity 的闹钟再杀进程 —— 建链方式（transport）只在
     * SDK 首次初始化时被读取，进程死亡重启是唯一能让新模式生效的路径（见 IccoaManager
     * 的 init-once 注释）。AlarmManager 挂在系统层，不受 exitProcess 影响。
     *
     * 注意用 am.set() 而非 setExactAndAllowWhileIdle：targetSdk 31+ 无
     * SCHEDULE_EXACT_ALARM 权限时后者直接抛 SecurityException；200ms 的非精确
     * 闹钟在前台交互场景（无 doze）误差可忽略，不必为它加权限。
     */
    private fun restartApp() {
        val ctx = requireContext().applicationContext
        val pi = android.app.PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val am = ctx.getSystemService(android.content.Context.ALARM_SERVICE) as android.app.AlarmManager
        am.set(
            android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
            android.os.SystemClock.elapsedRealtime() + 200, pi
        )
        kotlin.system.exitProcess(0)
    }

    private fun editHotspot(select: Boolean) {
        val fields = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(12))
        }
        text(fields, getString(R.string.setup_hotspot_copy_hint), 16)
        val name = EditText(requireContext()).apply { hint = getString(R.string.setup_hotspot_name); setText(settings.hotspotSsid); setSingleLine() }
        val secret = EditText(requireContext()).apply {
            hint = getString(R.string.setup_hotspot_password); setText(settings.hotspotPassword); setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        name.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        secret.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        fun hideKeyboard() {
            val token = secret.windowToken ?: name.windowToken
            (requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(token, 0)
            name.clearFocus(); secret.clearFocus()
        }
        name.setOnEditorActionListener { _, action, _ ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) { secret.requestFocus(); true } else false
        }
        secret.setOnEditorActionListener { _, action, _ ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { hideKeyboard(); true } else false
        }
        fields.addView(name); fields.addView(secret)
        fields.addView(CheckBox(requireContext()).apply {
            text = getString(R.string.setup_show_password)
            setOnCheckedChangeListener { _, checked ->
                secret.transformationMethod = if (checked) null else android.text.method.PasswordTransformationMethod.getInstance()
                secret.setSelection(secret.text.length)
            }
        })
        val dialog = MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(getString(R.string.setup_car_hotspot_details))
            .setView(ScrollView(requireContext()).apply { addView(fields) })
            .setPositiveButton(getString(R.string.setup_save_details), null).setNegativeButton(R.string.cancel) { _, _ -> hideKeyboard() }
            .setNeutralButton(getString(R.string.setup_hide_keyboard), null).create()
        dialog.setOnShowListener {
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { hideKeyboard() }
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val ssid = name.text.toString().trim()
                val password = secret.text.toString()
                if (ssid.isEmpty() || '\u0000' in ssid || ssid.toByteArray(Charsets.UTF_8).size > 32) {
                    name.error = getString(R.string.setup_invalid_hotspot_name); return@setOnClickListener
                }
                if (password.length !in 8..63 || password.any { it.code !in 32..126 }) {
                    secret.error = getString(R.string.setup_invalid_hotspot_password); return@setOnClickListener
                }
                settings.hotspotSsid = ssid
                settings.hotspotPassword = password
                // 同一份凭据同步给 ICCOA AP 复用注入（ApReusePrefs）——热点凭据从此只有这一个编辑入口。
                ApReusePrefs.setCredentials(requireContext(), ssid, password)
                hideKeyboard()
                dialog.dismiss()
                if (select) selectMode(1) else render()
            }
        }
        dialog.show()
    }

    /** 跳系统设置页：BYD 车机的前台抢占与三级回退都由 [SystemIntentLauncher] 统一处理。 */
    private fun openSystem(intent: Intent) = SystemIntentLauncher.open(requireContext(), intent)

    // 「从车机读取热点信息」入口已移除（2026-12-05）：车载热点名与密码一律由用户在
    // 「编辑热点」里手填并保存，QPlay 不再反射/无障碍去读车机热点配置。

    private fun card(parent: LinearLayout, title: String, body: (LinearLayout) -> Unit) {
        val box = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            setBackgroundResource(R.drawable.da_card)
        }
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        text(box, title, 22)
        body(box)
    }
    private fun text(parent: LinearLayout, value: String, size: Int, warn: Boolean = false) {
        parent.addView(TextView(requireContext()).apply {
            text = value; textSize = size.toFloat()
            setTextColor(color(if (warn) R.color.da_warn else if (size >= 22) R.color.da_text else R.color.da_muted))
            setPadding(0, dp(8), 0, dp(12))
        })
    }
    private fun button(parent: LinearLayout, title: String, selected: Boolean = false, action: () -> Unit): MaterialButton =
        MaterialButton(requireContext()).apply {
            text = title; isAllCaps = false; textSize = 18f; minHeight = dp(60); cornerRadius = dp(16)
            backgroundTintList = android.content.res.ColorStateList.valueOf(color(if (selected) R.color.da_accent else R.color.da_surface))
            setTextColor(color(if (selected) R.color.da_background else R.color.da_text))
            strokeWidth = dp(1)
            strokeColor = android.content.res.ColorStateList.valueOf(color(if (selected) R.color.da_accent else R.color.da_muted))
            setOnClickListener { action() }
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(requireContext(), id)
}
