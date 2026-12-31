package com.andrerinas.openheadunit.main

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppPermissions
import com.qplay.app.floating.FloatingBallService
import com.qplay.app.update.UpdateChecker
import com.qplay.app.update.UpdatePromptController
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * 设置根页（2026-12-05 用户要求）：通用设置入口。
 *  - 连接设置 / 设备信息 / 自动连接 / 显示与性能 / 权限 / 关于 / 检查更新 / 悬浮球 / 投屏下滑。
 *  - HiCar 配置入口已随 2026-12-07 调整收进「连接设置」页（和连接方式放一起）。
 *  - CarLink 的连接方式/分辨率/帧率首页已有档位；CarPlay 设置卡内容就是首页
 *    mode_hint_carplay 同一串文案 —— 两者重复，已移除。
 */
class DriveSettingsFragment : Fragment(R.layout.fragment_drive_settings) {

    private lateinit var updateController: UpdatePromptController

    // 悬浮球需要「显示在其他应用上层」权限。从系统设置页回来后按实际授权结果落盘。
    private val overlayLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val ctx = context ?: return@registerForActivityResult
        val sw = view?.findViewById<MaterialSwitch>(R.id.da_floating_ball_switch) ?: return@registerForActivityResult
        val granted = AppPermissions.isOverlayGranted(ctx)
        sw.isChecked = granted
        App.provide(ctx).settings.floatingBallEnabled = granted
        if (granted) {
            FloatingBallService.start(ctx)
            Toast.makeText(ctx, R.string.floating_ball_enabled, Toast.LENGTH_SHORT).show()
        } else {
            FloatingBallService.stop(ctx)
            Toast.makeText(ctx, R.string.floating_ball_permission_required, Toast.LENGTH_LONG).show()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener {
            requireActivity().finish()
        }
        mapOf(
            R.id.da_connection_setup to R.id.connectionSetupFragment,
            R.id.da_audio_channels to R.id.audioChannelSettingsFragment,
            // 设备信息单独拎出来放在「连接设置」正下方（2026-12-02 用户要求），
            // 不再藏在「显示与性能」→ 完整列表 → 滚到底部的「信息」分类里。
            R.id.da_device_info to R.id.deviceInfoFragment,
            R.id.da_automation to R.id.autoStartFragment,
            // 「显示与性能」入口已移除（2026-12-20 用户实测：点开是空页、返回失效；
            // 完整设置从首页底部「设置」进入，该入口冗余）。
            R.id.da_permissions to R.id.permissionsFragment,
            R.id.da_keymap to R.id.keymapFragment,
            R.id.da_about to R.id.aboutFragment,
        ).forEach { (card, destination) ->
            view.findViewById<View>(card).setOnClickListener {
                findNavController().navigate(destination)
            }
        }

        // 检查更新：与设置列表「信息」类目共用 UpdatePromptController（门禁/对话框/文案一份实现）。
        updateController = UpdatePromptController(object : UpdatePromptController.Host {
            override fun contextOrNull(): Context? = runCatching { requireContext() }.getOrNull()
            override fun onUpdateStateChanged() = refreshUpdateBadge(view)
            override fun launchIntent(intent: Intent) {
                startActivity(intent)
            }
        })
        view.findViewById<View>(R.id.da_update).setOnClickListener { updateController.start() }
        refreshUpdateBadge(view)

        bindFloatingBallSwitch(view)
        bindProjectionSwipeSwitch(view)
        bindDeviceProfile(view)
    }

    /** 车型选择（设备 profile）：点击弹单选，选中后立即写入并刷新副标题；误配 4.x 档时给出显式警示。 */
    private fun bindDeviceProfile(view: View) {
        val ctx = context ?: return
        val valueView = view.findViewById<android.widget.TextView>(R.id.da_device_profile_value)
        fun refresh() {
            val warn = com.qplay.app.DeviceProfiles.mismatchWarning(ctx)
            valueView?.text = com.qplay.app.DeviceProfiles.currentLabel(ctx) +
                (if (warn == null) "" else "\n$warn")
            valueView?.setTextColor(
                androidx.core.content.ContextCompat.getColor(
                    ctx, if (warn == null) R.color.da_muted else R.color.da_warn
                )
            )
        }
        refresh()
        view.findViewById<View>(R.id.da_device_profile)?.setOnClickListener {
            val c = context ?: return@setOnClickListener
            val ids = mutableListOf(com.qplay.app.DeviceProfiles.AUTO)
            val labels = mutableListOf("自动检测")
            com.qplay.app.DeviceProfiles.ALL.forEach { p ->
                ids.add(p.id)
                labels.add(p.displayName)
            }
            val currentIndex = ids.indexOf(com.qplay.app.DeviceProfiles.selectedId(c)).coerceAtLeast(0)
            val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(c, R.style.DarkAlertDialog)
                .setTitle(R.string.device_profile)
            // 已经误配时，打开选择框就能看到原因，不用等选错才提示。
            com.qplay.app.DeviceProfiles.mismatchWarning(c)?.let { builder.setMessage(it) }
            builder.setSingleChoiceItems(labels.toTypedArray(), currentIndex) { dialog, which ->
                com.qplay.app.DeviceProfiles.setSelected(c, ids[which])
                dialog.dismiss()
                refresh()
                val warn = com.qplay.app.DeviceProfiles.mismatchWarning(c)
                if (warn == null) {
                    Toast.makeText(c, "已选择车型：${labels[which]}（下次连接/重启生效）", Toast.LENGTH_LONG).show()
                } else {
                    // 只提示、不拦住选择：用户确实可能在高版本 ROM 上刻意用有线档。
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(c, R.style.DarkAlertDialog)
                        .setTitle(R.string.device_profile)
                        .setMessage(warn)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }.show()
        }
    }

    private fun bindProjectionSwipeSwitch(view: View) {
        val sw = view.findViewById<MaterialSwitch>(R.id.da_projection_swipe_switch) ?: return
        val ctx = context ?: return
        sw.isChecked = App.provide(ctx).settings.projectionSwipeToDesktop
        sw.setOnCheckedChangeListener { _, checked ->
            val c = context ?: return@setOnCheckedChangeListener
            App.provide(c).settings.projectionSwipeToDesktop = checked
            Toast.makeText(
                c,
                if (checked) R.string.projection_swipe_to_desktop_on else R.string.projection_swipe_to_desktop_off,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun bindFloatingBallSwitch(view: View) {
        val sw = view.findViewById<MaterialSwitch>(R.id.da_floating_ball_switch) ?: return
        val ctx = context ?: return
        // 用赋值而不是 setOnCheckedChangeListener，避免初始化回调用户没点就改设置。
        sw.isChecked = App.provide(ctx).settings.floatingBallEnabled
        sw.setOnCheckedChangeListener { _, checked ->
            val c = context ?: return@setOnCheckedChangeListener
            if (checked && !AppPermissions.isOverlayGranted(c)) {
                sw.isChecked = false
                val intent = Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                try {
                    overlayLauncher.launch(intent.apply { data = Uri.parse("package:${c.packageName}") })
                } catch (_: Exception) {
                    overlayLauncher.launch(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }
                Toast.makeText(c, R.string.floating_ball_permission_required, Toast.LENGTH_LONG).show()
                return@setOnCheckedChangeListener
            }
            App.provide(c).settings.floatingBallEnabled = checked
            if (checked) FloatingBallService.start(c) else FloatingBallService.stop(c)
            Toast.makeText(
                c,
                if (checked) R.string.floating_ball_enabled else R.string.floating_ball_disabled,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onResume() {
        super.onResume()
        // 红点态可能被冷启动自动检测/上一轮手动检测改变，每次回前台重取
        view?.let { refreshUpdateBadge(it) }
    }

    override fun onDestroyView() {
        updateController.release()
        super.onDestroyView()
    }

    private fun refreshUpdateBadge(view: View) {
        val badge = view.findViewById<View>(R.id.da_update_badge) ?: return
        val ctx = runCatching { requireContext() }.getOrNull() ?: return
        badge.visibility = if (UpdateChecker.pendingRelease(ctx) != null) View.VISIBLE else View.GONE
    }
}
