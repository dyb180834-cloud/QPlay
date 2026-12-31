package com.andrerinas.openheadunit.main

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.settings.SettingItem
import com.andrerinas.openheadunit.main.settings.SettingsAdapter
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qplay.app.CarLinkAudioPreferences
import com.qplay.hicar.AudioPreferences

/**
 * 「设置 → 声道设置」统一入口：CarLink / CarLife / CarPlay / HiCar 各自导航与音乐声道默认分开，
 * 懂自己车机的用户可以为 CarLink / HiCar 改选 1～20 号声道（编号与 HiCar / DiPlay 一致）。
 *
 * CarLink 由 [CarLinkAudioPreferences] 存储并由 IccoaManager 内的 CarLinkAudioChannelController 落实；
 * HiCar 直接读写它已有的 [AudioPreferences]（与首页 HiCar Tab 同一偏好，单一数据源）；
 * CarLife 与 CarPlay 默认已经按用途分轨，本页如实展示说明。
 */
class AudioChannelSettingsFragment : Fragment(R.layout.fragment_audio_channel_settings) {

    private lateinit var adapter: SettingsAdapter
    private lateinit var recyclerView: RecyclerView

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        adapter = SettingsAdapter()
        recyclerView = view.findViewById(R.id.recycler_view)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.adapter = adapter
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) render()
    }

    private fun render() {
        if (!isAdded) return
        val ctx = requireContext().applicationContext
        val cl = CarLinkAudioPreferences(ctx)
        val hc = AudioPreferences(ctx)
        val items = mutableListOf<SettingItem>()

        items.add(SettingItem.InfoBanner("hint", R.string.audio_ch_top_hint))

        // ---- CarLink（ICCOA）：本版完整支持独立分轨、自定义 1～20 号声道与软件压低 ----
        items.add(SettingItem.CategoryHeader("carlink", R.string.audio_ch_carlink_header))
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "clSeparation",
            nameResId = R.string.audio_ch_sep_enable,
            descriptionResId = R.string.audio_ch_sep_enable_desc,
            isChecked = cl.separationEnabled(),
            onCheckedChanged = { checked ->
                cl.setSeparationEnabled(checked)
                render()
            }
        ))
        items.add(streamEntry("clMusic", R.string.audio_ch_music_stream, cl.musicStream(), R.string.audio_ch_stream_auto_media) {
            cl.setMusicStream(it)
        })
        items.add(streamEntry("clNav", R.string.audio_ch_nav_stream, cl.navigationStream(), R.string.audio_ch_stream_auto_nav) {
            cl.setNavigationStream(it)
        })
        items.add(streamEntry("clNotice", R.string.audio_ch_notice_stream, cl.notificationStream(), R.string.audio_ch_stream_auto_notice) {
            cl.setNotificationStream(it)
        })
        items.add(streamEntry("clCall", R.string.audio_ch_call_stream, cl.callStream(), R.string.audio_ch_stream_auto_call) {
            cl.setCallStream(it)
        })
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "clDuck",
            nameResId = R.string.audio_ch_duck_enable,
            descriptionResId = R.string.audio_ch_duck_enable_desc,
            isChecked = cl.duckMusicEnabled(),
            onCheckedChanged = { checked ->
                cl.setDuckMusicEnabled(checked)
                render()
            }
        ))

        // ---- HiCar：直接读写现有 AudioPreferences（与首页 HiCar Tab 同步） ----
        items.add(SettingItem.CategoryHeader("hicar", R.string.audio_ch_hicar_header))
        items.add(streamEntry("hcMusic", R.string.hicar_media_stream, hc.mediaStream, R.string.audio_ch_stream_auto_media) {
            hc.mediaStream = it
        })
        items.add(streamEntry("hcNav", R.string.hicar_nav_stream, hc.navigationStream, R.string.audio_ch_stream_auto_nav) {
            hc.navigationStream = it
        })
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "hcMultiBus",
            nameResId = R.string.audio_ch_hicar_multibus,
            descriptionResId = R.string.audio_ch_hicar_multibus_desc,
            isChecked = hc.multiBus,
            onCheckedChanged = { checked ->
                hc.multiBus = checked
                render()
            }
        ))

        // ---- CarLife：协议端口已物理分三路，默认已分轨 ----
        items.add(SettingItem.CategoryHeader("carlife", R.string.audio_ch_carlife_header))
        items.add(SettingItem.InfoBanner("carlifeNote", R.string.audio_ch_carlife_note))

        // ---- CarPlay：协议流角色已分轨 ----
        items.add(SettingItem.CategoryHeader("carplay", R.string.audio_ch_carplay_header))
        items.add(SettingItem.InfoBanner("carplayNote", R.string.audio_ch_carplay_note))

        val scrollState = recyclerView.layoutManager?.onSaveInstanceState()
        adapter.submitList(items) {
            scrollState?.let { recyclerView.layoutManager?.onRestoreInstanceState(it) }
        }
    }

    private fun streamEntry(
        id: String,
        titleRes: Int,
        current: Int,
        autoLabelRes: Int,
        setter: (Int) -> Unit
    ): SettingItem {
        val valueText = if (current in 1..20) formatChannelLabel(current) else getString(autoLabelRes)
        return SettingItem.SettingEntry(
            stableId = id,
            nameResId = titleRes,
            value = valueText,
            descriptionResId = R.string.audio_ch_custom_num_desc,
            onClick = {
                val labels = (0..20).map { if (it == 0) getString(autoLabelRes) else formatChannelLabel(it) }
                val ctx = requireContext()
                MaterialAlertDialogBuilder(ctx, R.style.DarkAlertDialog)
                    .setTitle(titleRes)
                    .setSingleChoiceItems(labels.toTypedArray(), current.coerceIn(0, 20)) { dialog, which ->
                        setter(which)
                        dialog.dismiss()
                        Toast.makeText(ctx, R.string.carlink_channels_saved_next_connect, Toast.LENGTH_SHORT).show()
                        render()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        )
    }

    private fun formatChannelLabel(n: Int): String {
        val names = resources.getStringArray(R.array.audio_ch_stream_names)
        val suffix = names.getOrElse(n) { "" }
        return getString(R.string.audio_ch_stream_item, n, suffix)
    }
}
