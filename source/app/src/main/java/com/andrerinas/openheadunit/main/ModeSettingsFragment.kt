package com.andrerinas.openheadunit.main

import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.carlife.CarLifeManager
import com.andrerinas.openheadunit.utils.Settings
import com.google.android.material.appbar.MaterialToolbar

/**
 * 2026-12-05 用户要求：设置拆成「通用设置」+「模式设置」。
 * 2026-12-13 用户要求：HiCar 设置全部搬到启动页 HiCar Tab（含频段、导航/音乐声道），
 * 设置页不再保留 HiCar 入口 —— 本页只剩 CarLink / CarPlay 区块。
 *
 * mode: "carlink" | "carplay"
 */
class ModeSettingsFragment : Fragment(R.layout.fragment_mode_settings) {

    private var mode = "carlink"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = arguments?.getString(ARG_MODE).takeIf { it in MODES } ?: "carlink"
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<MaterialToolbar>(R.id.toolbar).apply {
            title = when (mode) {
                "carplay" -> getString(R.string.mode_settings_carplay)
                else -> getString(R.string.mode_settings_carlink)
            }
            setNavigationOnClickListener { requireActivity().finish() }
        }
        view.findViewById<View>(R.id.section_carlink).isVisible = mode == "carlink"
        view.findViewById<View>(R.id.section_carplay).isVisible = mode == "carplay"

        if (mode == "carlink") bindCarLinkSettings(view)
        // CarPlay 区块是静态说明，无需绑定
    }

    override fun onResume() {
        super.onResume()
        view?.let { if (mode == "carlink") refreshCarLinkSettings(it) }
    }

    // --- CarLink 设置 ------------------------------------------------------

    private fun bindCarLinkSettings(root: View) {
        val app = App.provide(requireContext())
        // 连接方式（无线 / 有线）：通道严格互斥，切档即生效。
        root.findViewById<View>(R.id.mode_carlink_transport).setOnClickListener {
            val wantUsb = !app.settings.usbLinkPreferred
            if (app.settings.usbLinkPreferred == wantUsb) return@setOnClickListener
            app.settings.usbLinkPreferred = wantUsb
            AppLog.i("ModeSettings(CarLink): 连接方式 → " + (if (wantUsb) "有线" else "无线") + "（严格互斥：切换通道）")
            runCatching { app.icocaBridge.switchLinkChannel(wantUsb) }
            if (CarLifeManager.isSessionActive() || CarLifeManager.state.value.connected) {
                runCatching { CarLifeManager.disconnect() }
                AppLog.i("ModeSettings(CarLink): 已断开 CarLife 旧链路")
            }
            refreshCarLinkSettings(root)
        }
        // 分辨率（2K / 1080p / 720p / 自定义）：点击循环切档，改档需重连生效。
        root.findViewById<View>(R.id.mode_carlink_resolution).setOnClickListener {
            val next = when (app.settings.castResolution) {
                0 -> 1
                1 -> 2
                2 -> 3
                else -> 0
            }
            if (next == 3) {
                // 自定义档：弹宽高输入，保存成功才切档（只影响投屏画布，不影响应用界面）。
                CastResolutionCustomDialog.show(
                    requireContext(), app.settings,
                    onApplied = { _, _ ->
                        runCatching { app.icocaBridge.reinitForResolution() }
                        refreshCarLinkSettings(root)
                    },
                    onDismiss = { refreshCarLinkSettings(root) }
                )
                return@setOnClickListener
            }
            if (app.settings.castResolution == next) return@setOnClickListener
            app.settings.castResolution = next
            AppLog.i("ModeSettings(CarLink): 分辨率 → " + (if (next == 1) "1080p" else if (next == 2) "720p" else "2K") + "（改档需重连生效）")
            runCatching { app.icocaBridge.reinitForResolution() }
            Toast.makeText(requireContext(), R.string.cast_res_changed, Toast.LENGTH_SHORT).show()
            refreshCarLinkSettings(root)
        }
        // 帧率（30帧 / 60帧）：只写偏好，下次连接生效。
        root.findViewById<View>(R.id.mode_carlink_fps).setOnClickListener {
            val fps = if (app.settings.castFps == 30) 60 else 30
            if (app.settings.castFps == fps) return@setOnClickListener
            app.settings.castFps = fps
            AppLog.i("ModeSettings(CarLink): 帧率 → " + fps + "fps（下次连接生效）")
            refreshCarLinkSettings(root)
        }
        // 打断自动恢复（开/关）：有线档微信提示音暂停音乐后自动补发 PLAY，即时生效。
        root.findViewById<View>(R.id.mode_carlink_auto_resume).setOnClickListener {
            val enabled = !app.settings.wiredAutoResume
            app.settings.wiredAutoResume = enabled
            AppLog.i("ModeSettings(CarLink): 打断自动恢复 → " + (if (enabled) "开" else "关") + "（仅有线档生效）")
            refreshCarLinkSettings(root)
        }
        refreshCarLinkSettings(root)
    }

    private fun refreshCarLinkSettings(root: View) {
        val settings = Settings(requireContext())
        root.findViewById<TextView>(R.id.mode_carlink_transport_value).text =
            getString(if (settings.usbLinkPreferred) R.string.link_mode_usb else R.string.link_mode_wireless)
        root.findViewById<TextView>(R.id.mode_carlink_resolution_value).text =
            when (settings.castResolution) {
                1 -> getString(R.string.cast_res_1080)
                2 -> getString(R.string.cast_res_720)
                3 -> getString(R.string.cast_res_custom_value, settings.castCustomWidth, settings.castCustomHeight)
                else -> getString(R.string.cast_res_2k)
            }
        root.findViewById<TextView>(R.id.mode_carlink_fps_value).text =
            getString(if (settings.castFps == 60) R.string.cast_fps_60 else R.string.cast_fps_30)
        root.findViewById<TextView>(R.id.mode_carlink_auto_resume_value).text =
            getString(if (settings.wiredAutoResume) R.string.auto_resume_on else R.string.auto_resume_off)
    }

    companion object {
        private const val ARG_MODE = "mode"
        private val MODES = setOf("carlink", "carplay")
    }
}