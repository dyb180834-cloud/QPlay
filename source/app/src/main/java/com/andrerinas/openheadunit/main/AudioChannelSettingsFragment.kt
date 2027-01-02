package com.andrerinas.openheadunit.main

import android.os.Bundle
import android.view.View
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.settings.SettingItem
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qplay.app.CarLinkAudioPreferences
import com.qplay.hicar.AudioPreferences

/**
 * 「设置 → 声音与声道」：CarLink / HiCar 声道配置 + CarLife / CarPlay 分轨说明。
 * UI：按协议拆成独立圆角卡片，开关/选项行复用 setting 样式，说明收在对应卡片内（不再用顶部灰白横幅）。
 */
class AudioChannelSettingsFragment : Fragment(R.layout.fragment_audio_channel_settings) {

    companion object {
        /** true = 作为设置右栏内嵌页显示（隐藏自带顶栏与背景，不跳独立页面）。 */
        const val ARG_INLINE = "inline"
        const val ADJUSTABLE_COUNT = 9
    }

    private lateinit var cardColumn: LinearLayout

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val inline = arguments?.getBoolean(ARG_INLINE) == true
        val toolbar = view.findViewById<MaterialToolbar>(R.id.toolbar)
        if (inline) {
            toolbar.visibility = View.GONE
            view.setBackgroundResource(android.R.color.transparent)
        } else {
            toolbar.setNavigationOnClickListener {
                findNavController().navigateUp()
            }
        }

        // 用纵向 ScrollView + LinearLayout 卡片容器替换原 RecyclerView（分组卡片化）
        val rv = view.findViewById<View>(R.id.recycler_view)
        val parent = rv.parent as android.view.ViewGroup
        val idx = parent.indexOfChild(rv)
        val lp = rv.layoutParams
        parent.removeView(rv)
        val sv = ScrollView(requireContext()).apply {
            layoutParams = lp
            clipToPadding = false
        }
        cardColumn = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            val h = dp(4)
            setPadding(h, dp(8), h, dp(20))
        }
        sv.addView(cardColumn)
        parent.addView(sv, idx)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::cardColumn.isInitialized) render()
    }

    private fun render() {
        if (!isAdded || !::cardColumn.isInitialized) return
        val ctx = requireContext().applicationContext
        val cl = CarLinkAudioPreferences(ctx)
        val hc = AudioPreferences(ctx)
        val groups = LinkedHashMap<Int, MutableList<SettingItem>>()

        fun group(titleRes: Int) = groups.getOrPut(titleRes) { mutableListOf() }

        group(R.string.audio_ch_carlink_header).apply {
            add(SettingItem.ToggleSettingEntry(
                stableId = "clSeparation",
                nameResId = R.string.audio_ch_sep_enable,
                descriptionResId = R.string.audio_ch_sep_enable_desc,
                isChecked = cl.separationEnabled(),
                onCheckedChanged = { checked ->
                    cl.setSeparationEnabled(checked)
                    render()
                }
            ))
            add(streamEntry("clMusic", R.string.audio_ch_music_stream, cl.musicStream(), R.string.audio_ch_stream_auto_media) {
                cl.setMusicStream(it)
            })
            add(streamEntry("clNav", R.string.audio_ch_nav_stream, cl.navigationStream(), R.string.audio_ch_stream_auto_nav) {
                cl.setNavigationStream(it)
            })
            add(streamEntry("clNotice", R.string.audio_ch_notice_stream, cl.notificationStream(), R.string.audio_ch_stream_auto_notice) {
                cl.setNotificationStream(it)
            })
            add(streamEntry("clCall", R.string.audio_ch_call_stream, cl.callStream(), R.string.audio_ch_stream_auto_call) {
                cl.setCallStream(it)
            })
            add(SettingItem.ToggleSettingEntry(
                stableId = "clDuck",
                nameResId = R.string.audio_ch_duck_enable,
                descriptionResId = R.string.audio_ch_duck_enable_desc,
                isChecked = cl.duckMusicEnabled(),
                onCheckedChanged = { checked ->
                    cl.setDuckMusicEnabled(checked)
                    render()
                }
            ))
        }

        group(R.string.audio_ch_hicar_header).apply {
            add(streamEntry("hcMusic", R.string.hicar_media_stream, hc.mediaStream, R.string.audio_ch_stream_auto_media) {
                hc.mediaStream = it
            })
            add(streamEntry("hcNav", R.string.hicar_nav_stream, hc.navigationStream, R.string.audio_ch_stream_auto_nav) {
                hc.navigationStream = it
            })
            add(SettingItem.ToggleSettingEntry(
                stableId = "hcMultiBus",
                nameResId = R.string.audio_ch_hicar_multibus,
                descriptionResId = R.string.audio_ch_hicar_multibus_desc,
                isChecked = hc.multiBus,
                onCheckedChanged = { checked ->
                    hc.multiBus = checked
                    render()
                }
            ))
        }

        group(R.string.audio_ch_carlife_header).apply {
            add(SettingItem.InfoBanner("carlifeNote", R.string.audio_ch_carlife_note))
        }
        group(R.string.audio_ch_carplay_header).apply {
            add(SettingItem.InfoBanner("carplayNote", R.string.audio_ch_carplay_note))
        }

        cardColumn.removeAllViews()

        // 顶部一句精简说明（软胶囊底、浅字，不是灰底大横幅）
        val topHint = TextView(requireContext()).apply {
            text = "默认音乐与导航已独立分声道；「自动」按用途建轨。仅车机用私有声道号时才需选 1~20（3=媒体、5=通知、2=铃声）。"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.da_muted))
            setLineSpacing(0f, 1.15f)
            setBackgroundResource(R.drawable.bg_val_pill)
            val p = dp(14)
            setPadding(p, dp(11), p, dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        cardColumn.addView(topHint)

        val accent = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.da_accent)
        val ink = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.da_text)
        val muted = androidx.core.content.ContextCompat.getColor(requireContext(), R.color.da_muted)

        for ((titleRes, rows) in groups) {
            val card = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.da_card)
                val p = dp(18)
                setPadding(p, dp(14), p, dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(14) }
            }
            card.addView(TextView(requireContext()).apply {
                setText(titleRes)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17.5f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(accent)
                setPadding(dp(6), 0, 0, dp(6))
            })

            var renderedRows = 0
            for (item in rows) {
                when (item) {
                    is SettingItem.ToggleSettingEntry -> {
                        if (renderedRows > 0) addDivider(card)
                        val row = android.view.LayoutInflater.from(requireContext())
                            .inflate(R.layout.layout_setting_item_toggle, card, false)
                        row.findViewById<TextView>(R.id.settingName).apply {
                            setText(item.nameResId)
                            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
                        }
                        row.findViewById<TextView>(R.id.settingDescription).apply {
                            setText(item.descriptionResId)
                            maxLines = 2
                            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                        }
                        val sw = row.findViewById<CompoundButton>(R.id.settingSwitch)
                        sw.setOnCheckedChangeListener(null)
                        sw.isChecked = item.isChecked
                        sw.setOnCheckedChangeListener { _, checked -> item.onCheckedChanged(checked) }
                        row.setPadding(dp(6), dp(10), dp(6), dp(10))
                        row.setOnClickListener { if (item.isEnabled) sw.toggle() }
                        card.addView(row)
                        renderedRows++
                    }
                    is SettingItem.SettingEntry -> {
                        if (renderedRows > 0) addDivider(card)
                        val row = android.view.LayoutInflater.from(requireContext())
                            .inflate(R.layout.layout_setting_item, card, false)
                        row.findViewById<TextView>(R.id.settingName).apply {
                            setText(item.nameResId)
                            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
                        }
                        row.findViewById<TextView>(R.id.settingDescription).apply {
                            if (item.descriptionResId != null) {
                                setText(item.descriptionResId)
                                maxLines = 2
                                visibility = View.VISIBLE
                            } else visibility = View.GONE
                        }
                        val valTv = row.findViewById<TextView>(R.id.settingValue)
                        valTv.text = item.value
                        valTv.textSize = 15.5f
                        row.findViewById<View>(R.id.settingChevron).visibility = View.GONE
                        row.setPadding(dp(6), dp(10), dp(6), dp(10))
                        row.setOnClickListener { item.onClick(item.stableId) }
                        card.addView(row)
                        renderedRows++
                    }
                    is SettingItem.InfoBanner -> {
                        val note = TextView(requireContext()).apply {
                            val txt = item.text ?: getString(item.textResId)
                            text = txt
                            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                            setTextColor(muted)
                            setLineSpacing(0f, 1.2f)
                            setBackgroundResource(R.drawable.bg_val_pill)
                            val p = dp(14)
                            setPadding(p, dp(12), p, dp(12))
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = dp(6) }
                        }
                        card.addView(note)
                    }
                    else -> Unit
                }
            }
            cardColumn.addView(card)
        }
    }

    private fun addDivider(parent: LinearLayout) {
        parent.addView(View(requireContext()).apply {
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.da_divider))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = dp(2); bottomMargin = dp(2)
            }
        })
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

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
