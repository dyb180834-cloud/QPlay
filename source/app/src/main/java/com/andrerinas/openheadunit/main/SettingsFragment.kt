package com.andrerinas.openheadunit.main

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.aap.MediaKeyRoutingPolicy
import com.andrerinas.openheadunit.aap.PlaybackFocusPolicy
import com.andrerinas.openheadunit.aap.VideoFaultInjector
import com.andrerinas.openheadunit.decoder.DeviceMemoryProfile
import com.andrerinas.openheadunit.main.settings.SettingItem
import com.andrerinas.openheadunit.main.settings.SettingsAdapter
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppThemeManager
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.LocaleHelper
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.utils.LogExporter
import com.andrerinas.openheadunit.utils.SettingsBackupManager
import com.andrerinas.openheadunit.utils.AppPermissions
import com.andrerinas.openheadunit.utils.DialogUtils
import com.qplay.app.floating.FloatingBallService
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.activity.result.contract.ActivityResultContracts
import android.content.pm.PackageManager
import com.andrerinas.openheadunit.utils.BluetoothHelper
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsFragment : Fragment() {
    private lateinit var settings: Settings
    private lateinit var settingsRecyclerView: RecyclerView
    private lateinit var settingsAdapter: SettingsAdapter
    private var resetButton: MaterialButton? = null

    // Debounced auto-save job; cancelled on destroy to avoid leaks.
    private var saveJob: Job? = null

    // 搜索状态（0.1.8 起不再分基本/高级页签，统一展示全部可生效设置）
    private var searchInput: com.google.android.material.textfield.TextInputEditText? = null
    private var searchQuery: String = ""
    // 0.1.0：左栏分类导航 + 右栏单分类列表（方案 A+）
    private var selectedCategoryId: String? = null
    private var categoryNav: LinearLayout? = null
    private var categoryTitleView: TextView? = null
    private var categoryCountView: TextView? = null
    // 左栏直达项（声音设置 / 关于 DPcar）：点开在右栏内嵌显示，不跳独立页面
    private var inlinePage: String? = null
    private var inlineContainer: android.widget.FrameLayout? = null
    private var paneHeaderView: View? = null
    private var bottomBarView: View? = null
    private var inlineFragmentTag: String? = null
    private data class CategoryInfo(val id: String, val titleRes: Int, val count: Int)
    // The complete, unfiltered list built by updateSettingsList(); rendering filters this.
    private var fullSettingsList: List<SettingItem> = emptyList()

    // Local state to hold changes before saving
    private var pendingUseGps: Boolean? = null
    private var pendingClusterMapEnabled: Boolean? = null
    private var pendingClusterMapTrigger: Settings.ClusterTrigger? = null
    private var pendingShowNavigationNotifications: Boolean? = null
    private var pendingSyncMediaSessionAaMetadata: Boolean? = null
    private var pendingResolution: Int? = null
    private var pendingPixelAspectRatioE4: Int? = null
    private var pendingStaticBSSID: String? = null
    private var pendingFullscreenMode: Settings.FullscreenMode? = null
    private var pendingViewMode: Settings.ViewMode? = null
    private var pendingForceSoftware: Boolean? = null
    private var pendingVideoCodec: String? = null
    private var pendingFpsLimit: Int? = null
    private var pendingBluetoothAddress: String? = null
    private var pendingMusicViaBluetooth: Boolean = false
    private var pendingEnableAudioSink: Boolean? = null
    private var pendingStaticAudioFocus: Boolean? = null
    private var pendingPlaybackFocusMode: PlaybackFocusPolicy.Mode? = null
    private var pendingSeparateAudioStreams: Boolean? = null
    private var pendingUseAacAudio: Boolean? = null
    private var pendingAttachHwDspEqualizer: Boolean? = null
    private var pendingMicInputSource: Int? = null
    private var pendingEnableRotary: Boolean? = null
    private var pendingMediaKeyRouting: MediaKeyRoutingPolicy.Mode? = null

    // iCAR03 定制项的待存值（保存前先挂在 pending 上，与其他设置同一套改动检测）
    private var pendingCastFps: Int? = null
    private var pendingCastDpi: Int? = null
    private var pendingCastHevc: Boolean? = null
    private var pendingAudioLatencyMultiplier: Int? = null
    private var pendingShowFpsCounter: Boolean? = null
    private var pendingShowToastMessages: Boolean? = null
    private var pendingScreenOrientation: Settings.ScreenOrientation? = null
    private var pendingAppLanguage: String? = null
    private var pendingFakeSpeed: Boolean? = null

    private var pendingWifiConnectionMode: Int? = null
    private var pendingHelperConnectionStrategy: Int? = null
    private var pendingWaitForWifi: Boolean? = null
    private var pendingWaitForWifiTimeout: Int? = null

    // Flag to determine if the projection should stretch to fill the screen
    private var pendingStretchToFill: Boolean? = null
    private var pendingForcedScale: Boolean? = null
    private var pendingHudMirroring: Boolean? = null

    private var pendingKillOnDisconnect: Boolean? = null

    // Custom Insets
    private var pendingInsetLeft: Int? = null
    private var pendingInsetTop: Int? = null
    private var pendingInsetRight: Int? = null
    private var pendingInsetBottom: Int? = null

    private var pendingUiScaleHomePercent: Int? = null
    private var pendingUiScaleSettingsPercent: Int? = null

    private var pendingMediaVolumeOffset: Int? = null
    private var pendingAssistantVolumeOffset: Int? = null
    private var pendingNavigationVolumeOffset: Int? = null

    private var requiresRestart = false
    private var hasChanges = false
    private val RESET_ITEM_ID = 1002
    private var pendingStorageAction: (() -> Unit)? = null

    // 0.1.0：设置直接进入本页（预览 A+ 版式），原设置根页的「悬浮球」权限回跳在此处理。
    private val floatingOverlayLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val ctx = context ?: return@registerForActivityResult
        val granted = AppPermissions.isOverlayGranted(ctx)
        val app = App.provide(ctx)
        if (granted) {
            app.settings.floatingBallEnabled = true
            FloatingBallService.start(ctx)
            Toast.makeText(ctx, R.string.floating_ball_enabled, Toast.LENGTH_SHORT).show()
        } else {
            app.settings.floatingBallEnabled = false
            Toast.makeText(ctx, R.string.floating_ball_permission_required, Toast.LENGTH_LONG).show()
        }
        updateSettingsList()
    }

    private val storagePermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        val action = pendingStorageAction
        pendingStorageAction = null
        if (isGranted) {
            action?.invoke()
        } else {
            Toast.makeText(requireContext(), R.string.storage_permission_denied_backup, Toast.LENGTH_LONG).show()
        }
    }

    private val exportSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument(SettingsBackupManager.MIME_TYPE)
    ) { uri ->
        uri?.let { exportSettingsToUri(it) }
    }

    private val importSettingsLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importSettingsFromUri(it) }
    }

    private val legacyImportSettingsLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { importSettingsFromUri(it) }
    }

    // Re-running the onboarding wizard can change restart-sensitive display settings;
    // reload pending state and recreate on return, mirroring the old SetupWizard callback.
    private val onboardingLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (isAdded) {
            reloadPendingStateFromSettings()
            checkChanges()
            requireActivity().recreate()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        settings = App.provide(requireContext()).settings

        // Initialize local state with current values
        pendingUseGps = settings.useGpsForNavigation
        pendingClusterMapEnabled = settings.clusterMapEnabled
        pendingClusterMapTrigger = settings.clusterMapTrigger
        pendingShowNavigationNotifications = settings.showNavigationNotifications
        pendingSyncMediaSessionAaMetadata = settings.syncMediaSessionWithAaMetadata
        pendingCastFps = settings.castFps
        pendingCastDpi = settings.castDpi
        pendingCastHevc = settings.castHevc
        pendingResolution = settings.resolutionId
        pendingPixelAspectRatioE4 = settings.pixelAspectRatioE4
        pendingStaticBSSID = settings.staticBSSID
        pendingFullscreenMode = settings.fullscreenMode
        pendingViewMode = settings.viewMode
        pendingForceSoftware = settings.forceSoftwareDecoding
        pendingVideoCodec = settings.videoCodec
        pendingFpsLimit = settings.fpsLimit
        pendingBluetoothAddress = settings.bluetoothAddress
        pendingMusicViaBluetooth = settings.musicViaBluetooth
        pendingEnableAudioSink = settings.enableAudioSink
        pendingStaticAudioFocus = settings.staticAudioFocus
        pendingPlaybackFocusMode = settings.playbackFocusMode
        pendingSeparateAudioStreams = settings.separateAudioStreams
        pendingUseAacAudio = settings.useAacAudio
        pendingAttachHwDspEqualizer = settings.attachHwDspEqualizer
        pendingMicInputSource = settings.micInputSource
        pendingEnableRotary = settings.enableRotary
        pendingMediaKeyRouting = settings.mediaKeyRouting
        pendingAudioLatencyMultiplier = settings.audioLatencyMultiplier
        pendingShowFpsCounter = settings.showFpsCounter
        pendingShowToastMessages = settings.showToastMessages
        pendingScreenOrientation = settings.screenOrientation
        pendingAppLanguage = settings.appLanguage

        // Initialize local state for stretch to fill
        pendingStretchToFill = settings.stretchToFill
        pendingForcedScale = settings.forcedScale
        pendingHudMirroring = settings.hudMirroring

        pendingKillOnDisconnect = settings.killOnDisconnect
        pendingFakeSpeed = settings.fakeSpeed

        pendingWifiConnectionMode = settings.wifiConnectionMode
        pendingHelperConnectionStrategy = settings.helperConnectionStrategy
        pendingWaitForWifi = settings.waitForWifiBeforeWifiDirect
        pendingWaitForWifiTimeout = settings.waitForWifiTimeout

        pendingInsetLeft = settings.insetLeft
        pendingInsetTop = settings.insetTop
        pendingInsetRight = settings.insetRight
        pendingInsetBottom = settings.insetBottom
        // UI Scale pending values (percent)
        pendingUiScaleHomePercent = settings.uiScaleHomePercent
        pendingUiScaleSettingsPercent = settings.uiScaleSettingsPercent

        pendingMediaVolumeOffset = settings.mediaVolumeOffset
        pendingAssistantVolumeOffset = settings.assistantVolumeOffset
        pendingNavigationVolumeOffset = settings.navigationVolumeOffset

        // Loading screen settings are handled in LoadingScreenFragment (saves directly)

        // Intercept system back button
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackPress()
            }
        })

        settingsAdapter = SettingsAdapter()
        settingsRecyclerView = view.findViewById(R.id.settingsRecyclerView)
        settingsRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        settingsRecyclerView.adapter = settingsAdapter
        settingsRecyclerView.addItemDecoration(
            androidx.recyclerview.widget.DividerItemDecoration(requireContext(), androidx.recyclerview.widget.DividerItemDecoration.VERTICAL).apply {
                androidx.core.content.ContextCompat.getDrawable(requireContext(), R.drawable.divider_row)?.let { setDrawable(it) }
            }
        )
        categoryNav = view.findViewById(R.id.settingsCategoryNav)
        categoryTitleView = view.findViewById(R.id.settingsCategoryTitle)
        categoryCountView = view.findViewById(R.id.settingsCategoryCount)
        inlineContainer = view.findViewById(R.id.settingsInlineContainer)
        paneHeaderView = view.findViewById(R.id.settingsPaneHeader)
        bottomBarView = view.findViewById(R.id.settingsBottomBar)
        setupTabsAndSearch(view)

        updateSettingsList()
        setupToolbar()

        savedInstanceState?.getParcelable<android.os.Parcelable>("recycler_scroll")?.let {
            settingsRecyclerView.layoutManager?.onRestoreInstanceState(it)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::settingsRecyclerView.isInitialized) {
            settingsRecyclerView.layoutManager?.onSaveInstanceState()?.let {
                outState.putParcelable("recycler_scroll", it)
            }
        }
    }

    private fun reloadPendingStateFromSettings() {
        pendingUseGps = settings.useGpsForNavigation
        pendingClusterMapEnabled = settings.clusterMapEnabled
        pendingClusterMapTrigger = settings.clusterMapTrigger
        pendingShowNavigationNotifications = settings.showNavigationNotifications
        pendingSyncMediaSessionAaMetadata = settings.syncMediaSessionWithAaMetadata
        pendingCastFps = settings.castFps
        pendingCastDpi = settings.castDpi
        pendingCastHevc = settings.castHevc
        pendingResolution = settings.resolutionId
        pendingPixelAspectRatioE4 = settings.pixelAspectRatioE4
        pendingFullscreenMode = settings.fullscreenMode
        pendingViewMode = settings.viewMode
        pendingForceSoftware = settings.forceSoftwareDecoding
        pendingVideoCodec = settings.videoCodec
        pendingFpsLimit = settings.fpsLimit
        pendingBluetoothAddress = settings.bluetoothAddress
        pendingMusicViaBluetooth = settings.musicViaBluetooth
        pendingEnableAudioSink = settings.enableAudioSink
        pendingStaticAudioFocus = settings.staticAudioFocus
        pendingPlaybackFocusMode = settings.playbackFocusMode
        pendingSeparateAudioStreams = settings.separateAudioStreams
        pendingUseAacAudio = settings.useAacAudio
        pendingAttachHwDspEqualizer = settings.attachHwDspEqualizer
        pendingEnableRotary = settings.enableRotary
        pendingMediaKeyRouting = settings.mediaKeyRouting
        pendingAudioLatencyMultiplier = settings.audioLatencyMultiplier
        pendingShowFpsCounter = settings.showFpsCounter
        pendingShowToastMessages = settings.showToastMessages
        pendingScreenOrientation = settings.screenOrientation
        pendingAppLanguage = settings.appLanguage
        pendingStretchToFill = settings.stretchToFill
        pendingForcedScale = settings.forcedScale
        pendingHudMirroring = settings.hudMirroring
        pendingKillOnDisconnect = settings.killOnDisconnect
        pendingFakeSpeed = settings.fakeSpeed
        pendingWifiConnectionMode = settings.wifiConnectionMode
        pendingHelperConnectionStrategy = settings.helperConnectionStrategy
        pendingWaitForWifi = settings.waitForWifiBeforeWifiDirect
        pendingWaitForWifiTimeout = settings.waitForWifiTimeout
        pendingInsetLeft = settings.insetLeft
        pendingInsetTop = settings.insetTop
        pendingInsetRight = settings.insetRight
        pendingInsetBottom = settings.insetBottom
        pendingUiScaleHomePercent = settings.uiScaleHomePercent
        pendingUiScaleSettingsPercent = settings.uiScaleSettingsPercent
        pendingMediaVolumeOffset = settings.mediaVolumeOffset
        pendingAssistantVolumeOffset = settings.assistantVolumeOffset
        pendingNavigationVolumeOffset = settings.navigationVolumeOffset
    }

    private fun setupToolbar() {
        requireView().findViewById<View>(R.id.settingsBackButton)?.setOnClickListener {
            handleBackPress()
        }

        // 0.1.0：恢复默认设置 / 保存移到页面底部栏（与预览版一致），不再放工具栏菜单。
        resetButton = requireView().findViewById<MaterialButton?>(R.id.settingsResetButton)
        resetButton?.contentDescription = getString(R.string.reset_settings)
        resetButton?.setOnClickListener {
            startResetSettings()
        }
        requireView().findViewById<View>(R.id.settingsSaveButton)?.setOnClickListener {
            saveJob?.cancel()
            saveSettings()
        }
    }

    private fun handleBackPress() {
        // Auto-save: flush pending changes synchronously before leaving.
        saveJob?.cancel()
        saveSettings()
        navigateBack()
    }

    private fun navigateBack() {
        try {
            val navController = findNavController()
            if (!navController.navigateUp()) {
                requireActivity().finish()
            }
        } catch (e: Exception) {
            requireActivity().finish()
        }
    }

    private fun saveSettings() {
        val languageChanged = pendingAppLanguage != settings.appLanguage

        pendingUseGps?.let { settings.useGpsForNavigation = it }
        pendingClusterMapEnabled?.let {
            settings.clusterMapEnabled = it
            // The mirror is already running by this point, so it has to be told rather than waiting
            // for the next connection; refresh() is idempotent and safe with no session.
            com.andrerinas.openheadunit.cluster.ClusterProjectionController.refresh(requireContext())
        }
        pendingClusterMapTrigger?.let {
            settings.clusterMapTrigger = it
            // Same reason as the switch: the tier can be changed while the mirror is live, and only
            // refresh() re-reads it and starts or stops the navigation watch loop accordingly.
            com.andrerinas.openheadunit.cluster.ClusterProjectionController.refresh(requireContext())
        }
        pendingShowNavigationNotifications?.let { settings.showNavigationNotifications = it }
        pendingSyncMediaSessionAaMetadata?.let { settings.syncMediaSessionWithAaMetadata = it }
        pendingResolution?.let { settings.resolutionId = it }
        pendingPixelAspectRatioE4?.let { settings.pixelAspectRatioE4 = it }
        pendingStaticBSSID?.let { settings.staticBSSID = it }
        pendingFullscreenMode?.let { settings.fullscreenMode = it }
        val oldViewMode = settings.viewMode
        pendingViewMode?.let { settings.viewMode = it }
        pendingForceSoftware?.let { settings.forceSoftwareDecoding = it }
        pendingVideoCodec?.let { settings.videoCodec = it }
        pendingFpsLimit?.let { settings.fpsLimit = it }
        pendingBluetoothAddress?.let { settings.bluetoothAddress = it }
        settings.musicViaBluetooth = pendingMusicViaBluetooth
        pendingEnableAudioSink?.let { settings.enableAudioSink = it }
        pendingStaticAudioFocus?.let { settings.staticAudioFocus = it }
        pendingPlaybackFocusMode?.let { settings.playbackFocusMode = it }
        pendingSeparateAudioStreams?.let { settings.separateAudioStreams = it }
        pendingUseAacAudio?.let { settings.useAacAudio = it }
        pendingAttachHwDspEqualizer?.let { settings.attachHwDspEqualizer = it }
        pendingMicInputSource?.let { settings.micInputSource = it }
        pendingEnableRotary?.let { settings.enableRotary = it }
        pendingMediaKeyRouting?.let { settings.mediaKeyRouting = it }

        // iCAR03 定制项（castFps/castHevc 由 IccoaManager 在 SDK 初始化时读取）
        pendingCastFps?.let { settings.castFps = it }
        pendingCastDpi?.let { settings.castDpi = it }
        pendingCastHevc?.let { settings.castHevc = it }
        pendingAudioLatencyMultiplier?.let { settings.audioLatencyMultiplier = it }
        pendingShowFpsCounter?.let { settings.showFpsCounter = it }
        pendingShowToastMessages?.let { settings.showToastMessages = it }
        pendingScreenOrientation?.let { settings.screenOrientation = it }

        pendingMediaVolumeOffset?.let { settings.mediaVolumeOffset = it }
        pendingAssistantVolumeOffset?.let { settings.assistantVolumeOffset = it }
        pendingNavigationVolumeOffset?.let { settings.navigationVolumeOffset = it }


        pendingAppLanguage?.let { settings.appLanguage = it }

        val hudMirroringChanged = pendingHudMirroring != null && pendingHudMirroring != settings.hudMirroring

        // Save the stretch to fill preference
        pendingStretchToFill?.let { settings.stretchToFill = it }
        pendingForcedScale?.let { settings.forcedScale = it }
        pendingHudMirroring?.let { settings.hudMirroring = it }

        pendingKillOnDisconnect?.let { settings.killOnDisconnect = it }
        pendingFakeSpeed?.let { settings.fakeSpeed = it }

        val oldWifiMode = settings.wifiConnectionMode
        val oldHelperStrategy = settings.helperConnectionStrategy
        val oldBluetoothManagerServiceName = settings.bluetoothManagerServiceName
        pendingWifiConnectionMode?.let { settings.wifiConnectionMode = it }
        pendingHelperConnectionStrategy?.let { settings.helperConnectionStrategy = it }
        pendingWaitForWifi?.let { settings.waitForWifiBeforeWifiDirect = it }
        pendingWaitForWifiTimeout?.let { settings.waitForWifiTimeout = it }

        pendingInsetLeft?.let { settings.insetLeft = it }
        pendingInsetTop?.let { settings.insetTop = it }
        pendingInsetRight?.let { settings.insetRight = it }
        pendingInsetBottom?.let { settings.insetBottom = it }

        settings.commit()
        AppLog.init(settings, requireContext().applicationContext)

        // iCAR03 方控开关即时生效：MediaSession 的接管/释放重算一次，不必等下次重连。
        App.provide(requireContext()).steeringWheelKeyForwarder.refresh()
        // CAN 通道同理：开关关掉要立刻解绑并还原放行位，不能等下次断连。
        App.provide(requireContext()).cheryCanKeyBridge.refresh()

        // View mode is only the local rendering backend, so apply it to a running projection
        // live instead of requiring a restart, the same path Quick Settings and the stall
        // recovery use via recreateProjectionView(). If another setting is already forcing a
        // restart below, that path covers it; with no active session the new value is simply
        // used on the next launch.
        if (oldViewMode != settings.viewMode && !requiresRestart) {
            LocalBroadcastManager.getInstance(requireContext()).sendBroadcast(
                Intent(QuickSettingsFragment.ACTION_SETTINGS_CHANGED)
                    .putExtra(QuickSettingsFragment.EXTRA_NEEDS_VIEW_RECREATE, true)
            )
        }

        if (oldWifiMode != settings.wifiConnectionMode ||
            oldHelperStrategy != settings.helperConnectionStrategy ||
            oldBluetoothManagerServiceName != settings.bluetoothManagerServiceName) {
            val intent = Intent(requireContext(), AapService::class.java).apply {
                val mode = settings.wifiConnectionMode
                action = if (mode == 1 || mode == 2 || mode == 3)
                    AapService.ACTION_START_WIRELESS else AapService.ACTION_STOP_WIRELESS
            }
            requireContext().startService(intent)
        }

        if (requiresRestart) {
            if (App.provide(requireContext()).commManager.isConnected) {
                Toast.makeText(context, getString(R.string.stopping_service), Toast.LENGTH_SHORT).show()
                val stopServiceIntent = Intent(requireContext(), AapService::class.java).apply {
                    action = AapService.ACTION_STOP_SERVICE
                }
                ContextCompat.startForegroundService(requireContext(), stopServiceIntent)
            }
        }

        // Reset change tracking
        hasChanges = false
        requiresRestart = false
        updateSettingsList()

        Toast.makeText(context, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()

        if (languageChanged || hudMirroringChanged) {
            requireActivity().recreate()
        }
    }

    private fun checkChanges() {
        // Check for any changes
        val anyChange = pendingUseGps != settings.useGpsForNavigation ||
                        pendingClusterMapEnabled != settings.clusterMapEnabled ||
                        pendingClusterMapTrigger != settings.clusterMapTrigger ||
                        pendingShowNavigationNotifications != settings.showNavigationNotifications ||
                        pendingSyncMediaSessionAaMetadata != settings.syncMediaSessionWithAaMetadata ||
                        pendingResolution != settings.resolutionId ||
                        pendingPixelAspectRatioE4 != settings.pixelAspectRatioE4 ||
                        pendingStaticBSSID != settings.staticBSSID ||
                        pendingFullscreenMode != settings.fullscreenMode ||
                        pendingViewMode != settings.viewMode ||
                        pendingForceSoftware != settings.forceSoftwareDecoding ||
                        pendingVideoCodec != settings.videoCodec ||
                        pendingFpsLimit != settings.fpsLimit ||
                        pendingBluetoothAddress != settings.bluetoothAddress ||
                        pendingMusicViaBluetooth != settings.musicViaBluetooth ||
                        pendingEnableAudioSink != settings.enableAudioSink ||
                        pendingStaticAudioFocus != settings.staticAudioFocus ||
                        pendingPlaybackFocusMode != settings.playbackFocusMode ||
                        pendingSeparateAudioStreams != settings.separateAudioStreams ||
                        pendingUseAacAudio != settings.useAacAudio ||
                        pendingAttachHwDspEqualizer != settings.attachHwDspEqualizer ||
                        pendingMicInputSource != settings.micInputSource ||
                        pendingEnableRotary != settings.enableRotary ||
                        pendingMediaKeyRouting != settings.mediaKeyRouting ||
                        pendingCastFps != settings.castFps ||
                        pendingCastDpi != settings.castDpi ||
                        pendingCastHevc != settings.castHevc ||
                        pendingAudioLatencyMultiplier != settings.audioLatencyMultiplier ||
                        pendingShowFpsCounter != settings.showFpsCounter ||
                        pendingShowToastMessages != settings.showToastMessages ||
                        pendingScreenOrientation != settings.screenOrientation ||
                        pendingAppLanguage != settings.appLanguage ||
                        pendingStretchToFill != settings.stretchToFill ||
                        pendingForcedScale != settings.forcedScale ||
                        pendingHudMirroring != settings.hudMirroring ||
                        pendingInsetLeft != settings.insetLeft ||
                        pendingInsetTop != settings.insetTop ||
                        pendingInsetRight != settings.insetRight ||
                        pendingInsetBottom != settings.insetBottom ||
                        pendingMediaVolumeOffset != settings.mediaVolumeOffset ||
                        pendingAssistantVolumeOffset != settings.assistantVolumeOffset ||
                        pendingNavigationVolumeOffset != settings.navigationVolumeOffset ||
                        pendingKillOnDisconnect != settings.killOnDisconnect ||
                        pendingFakeSpeed != settings.fakeSpeed ||
                        pendingWifiConnectionMode != settings.wifiConnectionMode ||
                        pendingHelperConnectionStrategy != settings.helperConnectionStrategy ||
                        pendingWaitForWifi != settings.waitForWifiBeforeWifiDirect ||
                        pendingWaitForWifiTimeout != settings.waitForWifiTimeout

        hasChanges = anyChange

        // Check for restart requirement
        requiresRestart = pendingResolution != settings.resolutionId ||
                          pendingVideoCodec != settings.videoCodec ||
                          pendingFpsLimit != settings.fpsLimit ||
                            pendingPixelAspectRatioE4 != settings.pixelAspectRatioE4 ||
            pendingStaticBSSID != settings.staticBSSID ||
                          pendingForceSoftware != settings.forceSoftwareDecoding ||
                          pendingEnableRotary != settings.enableRotary ||
                          pendingMusicViaBluetooth != settings.musicViaBluetooth ||
                          // iCAR03：帧率/HEVC 在 SDK 初始化时进 buildConfig，进程重启后才生效
                          pendingCastFps != settings.castFps ||
                          pendingCastDpi != settings.castDpi ||
                          pendingCastHevc != settings.castHevc ||
                        pendingEnableAudioSink != settings.enableAudioSink ||
                          pendingStaticAudioFocus != settings.staticAudioFocus ||
                          pendingPlaybackFocusMode != settings.playbackFocusMode ||
                          pendingSeparateAudioStreams != settings.separateAudioStreams ||
                          pendingUseAacAudio != settings.useAacAudio ||
                          pendingAttachHwDspEqualizer != settings.attachHwDspEqualizer ||
                          pendingAudioLatencyMultiplier != settings.audioLatencyMultiplier ||
                          pendingInsetLeft != settings.insetLeft ||
                          pendingInsetTop != settings.insetTop ||
                          pendingInsetRight != settings.insetRight ||
                          pendingInsetBottom != settings.insetBottom ||
                          pendingWifiConnectionMode != settings.wifiConnectionMode

        // Auto-save: debounce so rapid search/toggle/slider edits do not hammer the storage.
        if (hasChanges) {
            saveJob?.cancel()
            saveJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(600)
                saveSettings()
            }
        }
    }

    /** Reads a fault budget for the settings row, so 0 says what it means rather than showing "0". */
    private fun describeFaultBudget(budget: Int): String =
        if (budget == VideoFaultInjector.UNLIMITED_BUDGET) "Whole session" else "$budget faults"

    private fun updateSettingsList() {
        val app = App.provide(requireContext())
        val scrollState = settingsRecyclerView.layoutManager?.onSaveInstanceState()
        val items = mutableListOf<SettingItem>()

        // --- General Settings ---
        items.add(SettingItem.CategoryHeader("general", R.string.category_general))

        // 车型选择（设备 profile）：自动检测 / 通用 / TS7；选中后下次连接或重启生效。
        items.add(SettingItem.SettingEntry(
            stableId = "deviceProfile",
            nameResId = R.string.device_profile,
            value = com.qplay.app.DeviceProfiles.currentLabel(requireContext()),
            searchKeywords = kw(R.string.device_profile),
            onClick = { _ ->
                val c = requireContext()
                val ids = mutableListOf(com.qplay.app.DeviceProfiles.AUTO)
                val labels = mutableListOf("自动检测")
                com.qplay.app.DeviceProfiles.ALL.forEach { p ->
                    ids.add(p.id)
                    labels.add(p.displayName)
                }
                val currentIndex = ids.indexOf(com.qplay.app.DeviceProfiles.selectedId(c)).coerceAtLeast(0)
                MaterialAlertDialogBuilder(c, R.style.DarkAlertDialog)
                    .setTitle(R.string.device_profile)
                    .setSingleChoiceItems(labels.toTypedArray(), currentIndex) { dialog, which ->
                        com.qplay.app.DeviceProfiles.setSelected(c, ids[which])
                        Toast.makeText(c, "已选择车型：${labels[which]}（下次连接/重启生效）", Toast.LENGTH_LONG).show()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        // Auto-Optimize Wizard
        items.add(SettingItem.SettingEntry(
            stableId = "autoOptimize",
            nameResId = R.string.auto_optimize,
            value = "",
            descriptionResId = R.string.auto_optimize_desc,
            onClick = { _ ->
                onboardingLauncher.launch(Intent(requireContext(), OnboardingActivity::class.java))
            }
        ))

        // Permissions checklist (same list the setup wizard shows)
        items.add(SettingItem.SettingEntry(
            stableId = "permissions",
            nameResId = R.string.permissions,
            value = "",
            descriptionResId = R.string.permissions_desc,
            onClick = { _ ->
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_permissionsFragment)
                } catch (e: Exception) {
                    // Failover
                }
            }
        ))

        // Connection mode (Feature B): drives which options appear in the Basic tab.
        items.add(SettingItem.SettingEntry(
            stableId = "connectionMode",
            nameResId = R.string.connection_mode,
            value = connectionModesLabel(),
            onClick = { showConnectionModeDialog() }
        ))

        // Language Selector
        val availableLocales = LocaleHelper.getAvailableLocales(requireContext())
        val currentLocale = LocaleHelper.stringToLocale(pendingAppLanguage ?: "")
        val currentLanguageDisplay = if (currentLocale != null) {
            LocaleHelper.getDisplayName(currentLocale)
        } else {
            getString(R.string.system_default)
        }

        items.add(SettingItem.SettingEntry(
            stableId = "appLanguage",
            nameResId = R.string.app_language,
            value = currentLanguageDisplay,
            onClick = { _ ->
                val languageNames = mutableListOf(getString(R.string.system_default))
                val localeCodes = mutableListOf("")

                availableLocales.forEach { locale ->
                    languageNames.add(LocaleHelper.getDisplayName(locale))
                    localeCodes.add(LocaleHelper.localeToString(locale))
                }

                val currentIndex = localeCodes.indexOf(pendingAppLanguage ?: "").coerceAtLeast(0)

                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.change_language)
                    .setSingleChoiceItems(languageNames.toTypedArray(), currentIndex) { dialog, which ->
                        pendingAppLanguage = localeCodes[which]
                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "vehicleInfoSettings",
            nameResId = R.string.vehicle_info_settings,
            value = "",
            descriptionResId = R.string.vehicle_info_settings_description,
            onClick = {
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_vehicleInfoFragment)
                } catch (e: Exception) { }
            }
        ))

        // UI Scale (example dialog similar to Custom Insets) - appear after vehicle info
        items.add(SettingItem.SettingEntry(
            stableId = "uiScale",
            nameResId = R.string.ui_scale,
            value = "${getString(R.string.ui_scale_home)}: ${pendingUiScaleHomePercent ?: 100}% · ${getString(R.string.ui_scale_settings)}: ${pendingUiScaleSettingsPercent ?: 100}%",
            onClick = { _ ->
                showUiScaleDialog()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "showToastMessages",
            nameResId = R.string.show_toast_messages,
            descriptionResId = R.string.show_toast_messages_description,
            isChecked = pendingShowToastMessages ?: true,
            onCheckedChanged = { isChecked ->
                pendingShowToastMessages = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        // 悬浮球已移到设置根页（DriveSettingsFragment 的独立开关），这里不再重复一份
        // （2026-12-13 用户要求去重）。

        // 方控转发开关已并入「方向盘按键与映射」页（2026-12-13 用户要求合并入口），
        // 这里不再单独列一份；开关与 CAN 键值都在 KeymapFragment 里即时保存生效。


        // --- CarWith / ICCOA ---
        // 「仅 5G」与 AP 通道复用配置均已合并到「设置 -> 连接设置」（ConnectionSetupFragment），
        // 不再在本页单独暴露；偏好键（iccoa-five-ghz-only / ap_reuse 等）与读写口不变。

        // --- 应用与设备（原设置根页入口合并进本页；高级页签可见） ---
        items.add(SettingItem.CategoryHeader("appSettings", R.string.category_app))
        items.add(SettingItem.SettingEntry(
            stableId = "appConnectionSetup",
            nameResId = R.string.da_connection_setup,
            value = "",
            descriptionResId = R.string.da_connection_setup_hint,
            onClick = { _ ->
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_connectionSetupFragment)
                } catch (_: Exception) { }
            }
        ))
        items.add(SettingItem.SettingEntry(
            stableId = "appDeviceInfo",
            nameResId = R.string.device_info,
            value = "",
            descriptionResId = R.string.device_info_description,
            onClick = { _ ->
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_deviceInfoFragment)
                } catch (_: Exception) { }
            }
        ))
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "floatingBall",
            nameResId = R.string.floating_ball_title,
            descriptionResId = R.string.floating_ball_description,
            isChecked = App.provide(requireContext()).settings.floatingBallEnabled,
            onCheckedChanged = { isChecked ->
                val ctx = context ?: return@ToggleSettingEntry
                if (isChecked && !AppPermissions.isOverlayGranted(ctx)) {
                    val intent = Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                        .apply { data = Uri.parse("package:${ctx.packageName}") }
                    floatingOverlayLauncher.launch(intent)
                    updateSettingsList()
                } else {
                    val app = App.provide(ctx)
                    app.settings.floatingBallEnabled = isChecked
                    if (isChecked) FloatingBallService.start(ctx) else FloatingBallService.stop(ctx)
                    Toast.makeText(
                        ctx,
                        if (isChecked) R.string.floating_ball_enabled else R.string.floating_ball_disabled,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        ))
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "projectionSwipe",
            nameResId = R.string.projection_swipe_to_desktop,
            descriptionResId = R.string.projection_swipe_to_desktop_description,
            isChecked = App.provide(requireContext()).settings.projectionSwipeToDesktop,
            onCheckedChanged = { isChecked ->
                val ctx = context ?: return@ToggleSettingEntry
                App.provide(ctx).settings.projectionSwipeToDesktop = isChecked
                Toast.makeText(
                    ctx,
                    if (isChecked) R.string.projection_swipe_to_desktop_on else R.string.projection_swipe_to_desktop_off,
                    Toast.LENGTH_SHORT
                ).show()
            }
        ))
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "carlifeAutoOpen",
            nameResId = R.string.carlife_auto_open_projection,
            descriptionResId = R.string.carlife_auto_open_projection_description,
            isChecked = App.provide(requireContext()).settings.carlifeAutoOpenProjection,
            onCheckedChanged = { isChecked ->
                val ctx = context ?: return@ToggleSettingEntry
                App.provide(ctx).settings.carlifeAutoOpenProjection = isChecked
            }
        ))

        // --- Wireless Connection ---
        items.add(SettingItem.CategoryHeader("wirelessConnection", R.string.category_wireless))


        val wirelessModeOptions = listOf(
            getString(R.string.wireless_mode_helper),
            getString(R.string.wireless_mode_server)
        )

        val wirelessSelectedIndex = when (pendingWifiConnectionMode) {
            2 -> 0 // Helper
            else -> 1 // Server
        }

        items.add(SettingItem.SegmentedButtonSettingEntry(
            stableId = "wifiConnectionMode",
            nameResId = R.string.wireless_mode,
            options = wirelessModeOptions,
            selectedIndex = wirelessSelectedIndex,
            onOptionSelected = { index ->
                val newMode = when (index) {
                    0 -> 2 // Helper
                    else -> if (pendingWifiConnectionMode == 0) 0 else 1 // Keep manual/auto choice if already in server mode
                }

                pendingWifiConnectionMode = newMode
                checkChanges()
                updateSettingsList()
            }
        ))


        // Sub-setting for Headunit Server (Manual vs Auto)
        if (pendingWifiConnectionMode == 0 || pendingWifiConnectionMode == 1) {
            items.add(SettingItem.SegmentedButtonSettingEntry(
                stableId = "serverModeSelection",
                nameResId = R.string.server_mode_label,
                options = listOf(getString(R.string.server_mode_manual), getString(R.string.server_mode_auto)),
                selectedIndex = if (pendingWifiConnectionMode == 0) 0 else 1,
                onOptionSelected = { index ->
                    pendingWifiConnectionMode = if (index == 0) 0 else 1
                    checkChanges()
                    updateSettingsList()
                }
            ))
        }

        // Sub-setting for Wireless Helper Strategy
        if (pendingWifiConnectionMode == 2) {
            val helperStrategies = resources.getStringArray(R.array.helper_strategies)
            items.add(SettingItem.SettingEntry(
                stableId = "helperStrategy",
                nameResId = R.string.helper_strategy_label,
                value = helperStrategies.getOrElse(pendingHelperConnectionStrategy!!) { "" },
                onClick = {
                    MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                        .setTitle(R.string.helper_strategy_label)
                        .setSingleChoiceItems(helperStrategies, pendingHelperConnectionStrategy!!) { dialog, which ->
                            pendingHelperConnectionStrategy = which
                            checkChanges()
                            dialog.dismiss()
                            updateSettingsList()
                        }
                        .show()
                }
            ))

            if (pendingHelperConnectionStrategy == 1) { // WiFi Direct (P2P)
                items.add(SettingItem.ToggleSettingEntry(
                    stableId = "waitForWifi",
                    nameResId = R.string.wait_for_wifi,
                    descriptionResId = R.string.wait_for_wifi_description,
                    isChecked = pendingWaitForWifi ?: false,
                    onCheckedChanged = { isChecked ->
                        pendingWaitForWifi = isChecked
                        checkChanges()
                        updateSettingsList()
                    }
                ))

                if (pendingWaitForWifi == true) {
                    items.add(SettingItem.SliderSettingEntry(
                        stableId = "waitForWifiTimeout",
                        nameResId = R.string.wait_for_wifi_timeout,
                        value = "${pendingWaitForWifiTimeout}s",
                        sliderValue = (pendingWaitForWifiTimeout ?: 10).toFloat(),
                        valueFrom = 5f,
                        valueTo = 30f,
                        stepSize = 1f,
                        onValueChanged = { value ->
                            pendingWaitForWifiTimeout = value.toInt()
                            checkChanges()
                            updateSettingsList()
                        }
                    ))
                }
            }
        }

        val bssid = pendingStaticBSSID
        items.add(SettingItem.SettingEntry(
            stableId = "staticBSSID",
            nameResId = R.string.static_bssid_title,
            value = if (bssid == "0" || bssid == null) getString(R.string.auto) else bssid,
            onClick = { _ ->
                DialogUtils.showTextInputDialog(
                    requireContext(),
                    R.string.static_bssid_enter_value,
                    if (bssid == "0" || bssid == null) "" else bssid,
                    { newVal ->
                        pendingStaticBSSID = if (newVal.isNullOrBlank()) "0" else newVal.trim()
                        checkChanges()
                        updateSettingsList()
                    }
                )
            }
        ))

        // --- Dark Mode ---
        items.add(SettingItem.CategoryHeader("darkMode", R.string.category_dark_mode))

        val appThemeTitles = resources.getStringArray(R.array.app_theme)
        val nightModeTitles = resources.getStringArray(R.array.night_mode)
        val darkModeValue = "${getString(R.string.app_theme_short)}: ${appThemeTitles[settings.appTheme.value]} · " +
                "${getString(R.string.night_mode_short)}: ${nightModeTitles[settings.nightMode.value]}"
        items.add(SettingItem.SettingEntry(
            stableId = "darkModeSettings",
            nameResId = R.string.dark_mode_settings,
            value = darkModeValue,
            searchKeywords = kw(
                R.string.night_mode, R.string.app_theme, R.string.threshold_light_title,
                R.string.threshold_brightness_title, R.string.monochrome_icons,
                R.string.use_gradient_background, R.string.use_extreme_dark, R.string.aa_monochrome,
                R.string.sunrise_location_title, R.string.location_section
            ),
            onClick = {
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_darkModeFragment)
                } catch (e: Exception) {
                    // Failover
                }
            }
        ))

        // --- Automation ---
        items.add(SettingItem.CategoryHeader("automation", R.string.category_automation))

        items.add(SettingItem.SettingEntry(
            stableId = "autoStartSettings",
            nameResId = R.string.auto_start_settings,
            value = "",
            descriptionResId = R.string.auto_start_settings_description,
            searchKeywords = kw(
                R.string.auto_start_on_boot_label, R.string.auto_start_screen_on_label,
                R.string.auto_start_usb_label, R.string.auto_start_bt_label, R.string.auto_start_wifi_label
            ),
            onClick = {
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_autoStartFragment)
                } catch (e: Exception) { }
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "autoConnectSettings",
            nameResId = R.string.auto_connect_settings,
            value = getAutoConnectSummary(),
            searchKeywords = kw(
                R.string.auto_connect_last_session, R.string.auto_connect_single_usb,
                R.string.auto_start_self_mode
            ),
            onClick = {
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_autoConnectFragment)
                } catch (e: Exception) { }
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "killOnDisconnect",
            nameResId = R.string.kill_on_disconnect,
            descriptionResId = R.string.kill_on_disconnect_description,
            isChecked = pendingKillOnDisconnect!!,
            onCheckedChanged = { isChecked ->
                if (isChecked) {
                    val conflicts = getKillOnDisconnectConflicts()
                    val hasAutoStartOnBoot = settings.autoStartOnBoot
                    val hasAutoStartOnScreenOn = settings.autoStartOnScreenOn
                    if (conflicts.isNotEmpty() || hasAutoStartOnBoot || hasAutoStartOnScreenOn) {
                        pendingKillOnDisconnect = true
                        updateSettingsList()
                        showKillOnDisconnectWarning(conflicts, hasAutoStartOnBoot, hasAutoStartOnScreenOn)
                    } else {
                        pendingKillOnDisconnect = true
                        checkChanges()
                        updateSettingsList()
                    }
                } else {
                    pendingKillOnDisconnect = false
                    checkChanges()
                    updateSettingsList()
                }
            }
        ))

        // --- Navigation Settings ---
        items.add(SettingItem.CategoryHeader("navigation", R.string.category_navigation))

        // The GPS source choice (this device vs the connected phone) only applies when a phone is
        // connected. With Self Mode as the only connection there is no phone, so hide it.
        if (settings.showsExternalGps()) {
            items.add(SettingItem.ToggleSettingEntry(
                stableId = "gpsNavigation",
                nameResId = R.string.gps_for_navigation,
                descriptionResId = R.string.gps_for_navigation_description,
                isChecked = pendingUseGps!!,
                onCheckedChanged = { isChecked ->
                    pendingUseGps = isChecked
                    checkChanges()
                    updateSettingsList()
                }
            ))
        }

        // iCAR03（2026-11-16 用户决策）：比亚迪 HUD/仪表盘相关内容整体下线 —— 本车与 BYD
        // 通道无关，bydNavigation 开关、bydDiagnostics 诊断入口不再出现在设置页。
        // hud 包代码保留（cluster 复用其基建），仅 UI 无入口、设置值不再可变。

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "clusterMap",
            nameResId = R.string.cluster_map_title,
            descriptionResId = R.string.cluster_map_description,
            isChecked = pendingClusterMapEnabled ?: false,
            onCheckedChanged = { enabled ->
                pendingClusterMapEnabled = enabled
                checkChanges()
                updateSettingsList()
            }
        ))

        // Unconditional on purpose, unlike the BYD navigation switch: a control that hides itself is
        // indistinguishable from a feature that was never built, and this one is the only way to say
        // when the mirror may be on. Selected index maps straight onto ClusterTriggerPolicy.Trigger.
        val clusterTriggerOptions = listOf(
            getString(R.string.cluster_map_trigger_always),
            getString(R.string.cluster_map_trigger_cruise),
            getString(R.string.cluster_map_trigger_navigation),
        )
        items.add(SettingItem.SegmentedButtonSettingEntry(
            stableId = "clusterMapTrigger",
            nameResId = R.string.cluster_map_trigger_title,
            options = clusterTriggerOptions,
            selectedIndex = (pendingClusterMapTrigger ?: Settings.ClusterTrigger.ALWAYS).value
                .coerceIn(0, clusterTriggerOptions.lastIndex),
            onOptionSelected = { index ->
                pendingClusterMapTrigger = Settings.ClusterTrigger.fromInt(index)
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "showNavigationNotifications",
            nameResId = R.string.show_navigation_notifications,
            descriptionResId = R.string.show_navigation_notifications_description,
            isChecked = pendingShowNavigationNotifications!!,
            onCheckedChanged = { isChecked ->
                pendingShowNavigationNotifications = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "fakeSpeed",
            nameResId = R.string.fake_speed_title,
            descriptionResId = R.string.fake_speed_description,
            isChecked = pendingFakeSpeed!!,
            onCheckedChanged = { isChecked ->
                pendingFakeSpeed = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        // --- Graphic Settings ---
        items.add(SettingItem.CategoryHeader("graphic", R.string.category_graphic))

        items.add(SettingItem.SettingEntry(
            stableId = "resolution",
            nameResId = R.string.resolution,
            value = Settings.Resolution.fromId(pendingResolution!!)?.resName ?: "",
            searchKeywords = Settings.Resolution.allRes.joinToString(" "),
            onClick = { showResolutionDialog() }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "pixelAspectRatioE4",
            nameResId = R.string.pixel_aspect_ratio,
            value = if ((pendingPixelAspectRatioE4 ?: 10000) <= 0) "10000" else pendingPixelAspectRatioE4.toString(),
            onClick = { _ ->
                showNumericInputDialog(
                    title = getString(R.string.enter_pixel_aspect_ratio_value),
                    message = null,
                    initialValue = if ((pendingPixelAspectRatioE4 ?: 10000) <= 0) 10000 else pendingPixelAspectRatioE4!!,
                    onConfirm = { newVal ->
                        pendingPixelAspectRatioE4 = if (newVal <= 0) 10000 else newVal
                        checkChanges()
                        updateSettingsList()
                    }
                )
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "customInsets",
            nameResId = R.string.custom_insets,
            value = "${pendingInsetLeft ?: 0}, ${pendingInsetTop ?: 0}, ${pendingInsetRight ?: 0}, ${pendingInsetBottom ?: 0}",
            onClick = {
                showCustomInsetsDialog()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "startInFullscreenMode",
            nameResId = R.string.start_in_fullscreen_mode,
            value = when (pendingFullscreenMode) {
                Settings.FullscreenMode.NONE -> getString(R.string.fullscreen_none)
                Settings.FullscreenMode.IMMERSIVE -> getString(R.string.fullscreen_immersive)
                Settings.FullscreenMode.STATUS_ONLY -> getString(R.string.fullscreen_status_only)
                Settings.FullscreenMode.IMMERSIVE_WITH_NOTCH -> getString(R.string.fullscreen_immersive_avoid_notch)
                else -> getString(R.string.auto)
            },
            onClick = {
                val modes = arrayOf(
                    getString(R.string.fullscreen_none),
                    getString(R.string.fullscreen_immersive),
                    getString(R.string.fullscreen_status_only),
                    getString(R.string.fullscreen_immersive_avoid_notch)
                )
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.start_in_fullscreen_mode)
                    .setSingleChoiceItems(modes, pendingFullscreenMode?.value ?: 0) { dialog, which ->
                        val newMode = Settings.FullscreenMode.fromInt(which) ?: Settings.FullscreenMode.NONE
                        pendingFullscreenMode = newMode

                        // PERSIST IMMEDIATELY (Rescue Mode)
                        settings.fullscreenMode = newMode
                        settings.commit()

                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()

                        // Apply immediately to current UI
                        requireActivity().recreate()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "viewMode",
            nameResId = R.string.view_mode,
            searchKeywords = kw(R.string.surface_view, R.string.texture_view, R.string.gles_view),
            value = when (pendingViewMode) {
                Settings.ViewMode.SURFACE -> getString(R.string.surface_view)
                Settings.ViewMode.TEXTURE -> getString(R.string.texture_view)
                Settings.ViewMode.GLES -> getString(R.string.gles_view)
                else -> getString(R.string.surface_view)
            },
            onClick = { _ ->
                val viewModes = arrayOf(getString(R.string.surface_view), getString(R.string.texture_view), getString(R.string.gles_view))
                val currentIdx = pendingViewMode!!.value
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.change_view_mode)
                    .setSingleChoiceItems(viewModes, currentIdx) { dialog, which ->
                        pendingViewMode = Settings.ViewMode.fromInt(which)!!
                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "screenOrientation",
            nameResId = R.string.screen_orientation,
            descriptionResId = R.string.screen_orientation_summary,
            value = pendingScreenOrientation!!.uiLabel(requireContext()),
            searchKeywords = Settings.ScreenOrientation.UI_CHOICES
                .joinToString(" ") { it.uiLabel(requireContext()) },
            onClick = { _ ->
                val choices = Settings.ScreenOrientation.UI_CHOICES
                val labels = resources.getStringArray(R.array.screen_orientation_choices)
                val currentIdx = choices.indexOf(pendingScreenOrientation!!.normalizeForUi())
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.change_screen_orientation)
                    .setSingleChoiceItems(labels, currentIdx) { dialog, whiches ->
                        val newOrientation = choices[whiches]
                        pendingScreenOrientation = newOrientation

                        // 写设置 + 按需弹「需重新连接生效」——只作用于投屏画布，不转 App 界面
                        applyOrientationChange(requireActivity(), newOrientation)

                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        // Add the toggle for Stretch to Fill
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "stretchToFill",
            nameResId = R.string.pref_stretch_screen_title,
            descriptionResId = R.string.pref_stretch_screen_summary,
            isChecked = pendingStretchToFill!!,
            onCheckedChanged = { isChecked ->
                pendingStretchToFill = isChecked
                requiresRestart = true // Requires a reconnect to apply the new rendering bounds
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "hudMirroring",
            nameResId = R.string.hud_mirroring,
            descriptionResId = R.string.hud_mirroring_description,
            isChecked = pendingHudMirroring ?: false,
            onCheckedChanged = { isChecked ->
                pendingHudMirroring = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        if (pendingViewMode == Settings.ViewMode.SURFACE) {
            items.add(SettingItem.ToggleSettingEntry(
                stableId = "forcedScale",
                nameResId = R.string.forced_scale,
                descriptionResId = R.string.forced_scale_description,
                isChecked = pendingForcedScale!!,
                onCheckedChanged = { isChecked ->
                    pendingForcedScale = isChecked
                    requiresRestart = true
                    checkChanges()
                    updateSettingsList()
                }
            ))
        }

        items.add(SettingItem.SettingEntry(
            stableId = "loadingScreen",
            nameResId = R.string.loading_screen,
            value = if (settings.loadingScreenMediaPath.isNullOrEmpty())
                getString(R.string.loading_screen_default)
            else getString(R.string.loading_screen_custom),
            onClick = {
                findNavController().navigate(R.id.action_settingsFragment_to_loadingScreenFragment)
            }
        ))

        // --- Video Settings ---
        items.add(SettingItem.CategoryHeader("video", R.string.category_video))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "forceSoftwareDecoding",
            nameResId = R.string.force_software_decoding,
            descriptionResId = R.string.force_software_decoding_description,
            isChecked = pendingForceSoftware!!,
            onCheckedChanged = { isChecked ->
                pendingForceSoftware = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))


        items.add(SettingItem.SettingEntry(
            stableId = "videoCodec",
            nameResId = R.string.video_codec,
            value = pendingVideoCodec!!,
            searchKeywords = "Auto H.264 H.265",
            onClick = { _ ->
                val codecs = arrayOf(getString(R.string.auto), "H.264", "H.265")
                val currentCodecIndex = codecs.indexOf(pendingVideoCodec)
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.video_codec)
                    .setSingleChoiceItems(codecs, currentCodecIndex) { dialog, which ->
                        pendingVideoCodec = codecs[which]
                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "fpsLimit",
            nameResId = R.string.fps_limit,
            value = "${pendingFpsLimit} FPS",
            onClick = { _ ->
                val fpsOptions = arrayOf("30", "60")
                val currentFpsIndex = fpsOptions.indexOf(pendingFpsLimit.toString())
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.fps_limit)
                    .setSingleChoiceItems(fpsOptions, currentFpsIndex) { dialog, which ->
                        pendingFpsLimit = fpsOptions[which].toInt()
                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        // ---- iCAR03：ICCOA 投屏参数（SDK 初始化时读取，重启应用后生效）----
        items.add(SettingItem.SettingEntry(
            stableId = "castDpi",
            nameResId = R.string.cast_dpi,
            value = (pendingCastDpi ?: 0).let { if (it == 0) "自动（车机密度）" else "${it}" },
            searchKeywords = kw(R.string.cast_dpi),
            onClick = { _ ->
                    showNumericInputDialog(
                        title = getString(R.string.cast_dpi),
                        message = getString(R.string.cast_dpi_description),
                        initialValue = pendingCastDpi ?: 0,
                        onConfirm = { newVal ->
                            pendingCastDpi = if (newVal <= 0) 0 else newVal.coerceIn(110, 640)
                            checkChanges()
                            updateSettingsList()
                        }
                    )
                }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "castFps",
            nameResId = R.string.cast_fps,
            value = "${pendingCastFps ?: 60} FPS",
            searchKeywords = kw(R.string.cast_fps),
            onClick = { _ ->
                val options = arrayOf("15", "30", "60")
                val current = options.indexOf((pendingCastFps ?: 60).toString()).coerceAtLeast(0)
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.cast_fps)
                    .setSingleChoiceItems(options, current) { dialog, which ->
                        pendingCastFps = options[which].toInt()
                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "castHevc",
            nameResId = R.string.cast_hevc,
            descriptionResId = R.string.cast_hevc_description,
            isChecked = pendingCastHevc ?: true,
            onCheckedChanged = { isChecked ->
                pendingCastHevc = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        // --- Input Settings ---
        items.add(SettingItem.CategoryHeader("input", R.string.category_input))

        items.add(SettingItem.SettingEntry(
            stableId = "keymap",
            nameResId = R.string.steering_wheel_page_title,
            value = "",
            descriptionResId = R.string.steering_wheel_page_desc,
            onClick = { _ ->
                try {
                    findNavController().navigate(R.id.action_settingsFragment_to_keymapFragment)
                } catch (e: Exception) {
                    // Failover
                }
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "enableRotary",
            nameResId = R.string.enable_rotary,
            descriptionResId = R.string.enable_rotary_description,
            isChecked = pendingEnableRotary ?: false,
            onCheckedChanged = { isChecked ->
                pendingEnableRotary = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        // Media buttons only. The rotary controller, D-pad and the rest are never affected by this,
        // which is the point: the head unit's Bluetooth side competes for the transport controls
        // and for nothing else.
        val mediaKeyModes = listOf(
            MediaKeyRoutingPolicy.Mode.ALWAYS,
            MediaKeyRoutingPolicy.Mode.AUTO,
            MediaKeyRoutingPolicy.Mode.NEVER
        )
        val currentMediaKeyMode = pendingMediaKeyRouting ?: MediaKeyRoutingPolicy.Mode.ALWAYS
        items.add(SettingItem.SegmentedButtonSettingEntry(
            stableId = "mediaKeyRouting",
            nameResId = R.string.media_key_routing,
            options = listOf(
                getString(R.string.media_key_routing_always),
                getString(R.string.media_key_routing_auto),
                getString(R.string.media_key_routing_never)
            ),
            selectedIndex = mediaKeyModes.indexOf(currentMediaKeyMode).coerceAtLeast(0),
            onOptionSelected = { index ->
                pendingMediaKeyRouting = mediaKeyModes.getOrElse(index) { MediaKeyRoutingPolicy.Mode.ALWAYS }
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.InfoBanner(
            stableId = "mediaKeyRoutingHint",
            textResId = when (currentMediaKeyMode) {
                MediaKeyRoutingPolicy.Mode.AUTO -> R.string.media_key_routing_auto_hint
                MediaKeyRoutingPolicy.Mode.NEVER -> R.string.media_key_routing_never_hint
                else -> R.string.media_key_routing_always_hint
            }
        ))

        // Only worth saying once the setting is actually holding something back: the reason to reach
        // for this is a doubled track skip, and the fear it raises is losing the rotary with it.
        if (currentMediaKeyMode != MediaKeyRoutingPolicy.Mode.ALWAYS) {
            items.add(SettingItem.InfoBanner(
                stableId = "mediaKeyRoutingScopeHint",
                textResId = R.string.media_key_routing_hint_common
            ))
        }

        // --- Audio Settings ---
        items.add(SettingItem.CategoryHeader("audio", R.string.category_audio))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "musicViaBluetooth",
            nameResId = R.string.da_bluetooth_music,
            descriptionResId = R.string.da_bluetooth_music_hint,
            isChecked = pendingMusicViaBluetooth,
            onCheckedChanged = { enabled ->
                pendingMusicViaBluetooth = enabled
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "enableAudioSink",
            nameResId = R.string.enable_audio_sink,
            descriptionResId = R.string.enable_audio_sink_description,
            isChecked = pendingEnableAudioSink!!,
            onCheckedChanged = { isChecked ->
                pendingEnableAudioSink = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        if (pendingEnableAudioSink == true && !pendingMusicViaBluetooth) {
            items.add(SettingItem.ToggleSettingEntry(
                stableId = "staticAudioFocus",
                nameResId = R.string.static_audio_focus,
                descriptionResId = R.string.static_audio_focus_description,
                isChecked = pendingStaticAudioFocus ?: false,
                onCheckedChanged = { isChecked ->
                    pendingStaticAudioFocus = isChecked
                    checkChanges()
                    updateSettingsList()
                }
            ))

            // Applies to both focus routes: the dynamic one that runs while an AA audio channel
            // plays, and static mode's permanent grab at connect.
            val focusModes = listOf(
                PlaybackFocusPolicy.Mode.AUTO,
                PlaybackFocusPolicy.Mode.ALWAYS,
                PlaybackFocusPolicy.Mode.NEVER
            )
            val currentMode = pendingPlaybackFocusMode ?: PlaybackFocusPolicy.Mode.AUTO
            items.add(SettingItem.SegmentedButtonSettingEntry(
                stableId = "playbackFocusMode",
                nameResId = R.string.playback_focus_mode,
                options = listOf(
                    getString(R.string.playback_focus_mode_auto),
                    getString(R.string.playback_focus_mode_always),
                    getString(R.string.playback_focus_mode_never)
                ),
                selectedIndex = focusModes.indexOf(currentMode).coerceAtLeast(0),
                onOptionSelected = { index ->
                    pendingPlaybackFocusMode = focusModes.getOrElse(index) { PlaybackFocusPolicy.Mode.AUTO }
                    checkChanges()
                    updateSettingsList()
                }
            ))

            items.add(SettingItem.InfoBanner(
                stableId = "playbackFocusModeHint",
                textResId = when (currentMode) {
                    PlaybackFocusPolicy.Mode.ALWAYS -> R.string.playback_focus_mode_always_hint
                    PlaybackFocusPolicy.Mode.NEVER -> R.string.playback_focus_mode_never_hint
                    else -> R.string.playback_focus_mode_auto_hint
                }
            ))

            // The hints above are written for the dynamic path, which takes focus only while
            // audio plays. Static mode takes it for the whole session, so say so rather than
            // maintaining a second set of three.
            if (pendingStaticAudioFocus == true) {
                items.add(SettingItem.InfoBanner(
                    stableId = "playbackFocusModeStaticHint",
                    textResId = R.string.playback_focus_mode_static_hint
                ))
            }
        }

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "separateAudioStreams",
            nameResId = R.string.separate_audio_streams,
            descriptionResId = R.string.separate_audio_streams_description,
            isChecked = pendingSeparateAudioStreams ?: true,
            onCheckedChanged = { isChecked ->
                pendingSeparateAudioStreams = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "useAacAudio",
            nameResId = R.string.use_aac_audio,
            descriptionResId = R.string.use_aac_audio_description,
            isChecked = pendingUseAacAudio!!,
            onCheckedChanged = { isChecked ->
                pendingUseAacAudio = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "attachHwDspEqualizer",
            nameResId = R.string.attach_hw_dsp_equalizer,
            descriptionResId = R.string.attach_hw_dsp_equalizer_description,
            isChecked = pendingAttachHwDspEqualizer ?: false,
            onCheckedChanged = { isChecked ->
                pendingAttachHwDspEqualizer = isChecked
                requiresRestart = true
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "syncMediaSessionAaMetadata",
            nameResId = R.string.sync_media_session_aa_metadata,
            descriptionResId = R.string.sync_media_session_aa_metadata_description,
            isChecked = pendingSyncMediaSessionAaMetadata!!,
            onCheckedChanged = { isChecked ->
                pendingSyncMediaSessionAaMetadata = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "micSettings",
            nameResId = R.string.microphone_settings,
            value = "",
            descriptionResId = R.string.microphone_settings_description,
            searchKeywords = kw(R.string.mic_sample_rate),
            onClick = { _ ->
                findNavController().navigate(R.id.action_settingsFragment_to_micSettingsFragment)
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "audioVolumeOffsets",
            nameResId = R.string.audio_volume_offset,
            value = "${(100 + (pendingMediaVolumeOffset ?: 0))}% / ${(100 + (pendingAssistantVolumeOffset ?: 0))}% / ${(100 + (pendingNavigationVolumeOffset ?: 0))}%",
            onClick = {
                showAudioOffsetsDialog()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "audioLatencyMultiplier",
            nameResId = R.string.audio_latency_multiplier,
            value = "${pendingAudioLatencyMultiplier}x",
            onClick = { _ ->
                val options = arrayOf("1x (Lowest Latency)", "2x (Low Latency)", "4x (High Latency)", "8x (Very High Latency)")
                val values = intArrayOf(1, 2, 4, 8)
                val currentIndex = values.indexOf(pendingAudioLatencyMultiplier ?: 8).coerceAtLeast(0)
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.audio_latency_multiplier)
                    .setSingleChoiceItems(options, currentIndex) { dialog, which ->
                        pendingAudioLatencyMultiplier = values[which]
                        checkChanges()
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        // 音频队列容量条目已移除（2026-11-16 iCAR03 实测定案）：它的消费方只有 AA 管线的
        // AudioTrackWrapper（ICCOA-only 构建不经过），与 FPS 计数器同属死配置。

        // --- Backup Settings ---
        items.add(SettingItem.CategoryHeader("backup", R.string.category_backup))

        items.add(SettingItem.SettingEntry(
            stableId = "exportSettings",
            nameResId = R.string.export_settings,
            value = "",
            descriptionResId = R.string.export_settings_description,
            onClick = { _ -> startExportSettings() }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "importSettings",
            nameResId = R.string.import_settings,
            value = "",
            descriptionResId = R.string.import_settings_description,
            onClick = { _ -> startImportSettings() }
        ))

        // --- Reset Settings ---
        items.add(SettingItem.CategoryHeader("resetSettingsCategory", R.string.reset))
        items.add(SettingItem.SettingEntry(
            stableId = "resetSettings",
            nameResId = R.string.reset_settings,
            value = "",
            descriptionResId = R.string.reset_settings_description,
            onClick = {
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.reset_settings)
                    .setMessage(R.string.reset_settings_confirm)
                    .setPositiveButton(R.string.reset) { _, _ ->
                        settings.reset()

                        // Proper App Restart
                        val intent = requireActivity().packageManager.getLaunchIntentForPackage(requireActivity().packageName)
                        intent?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        requireActivity().startActivity(intent)
                        requireActivity().finish()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        ))

        // --- Debug Settings ---
        items.add(SettingItem.CategoryHeader("debug", R.string.category_debug))

        items.add(SettingItem.ToggleSettingEntry(
            stableId = "showFpsCounter",
            nameResId = R.string.show_fps_counter,
            descriptionResId = R.string.show_fps_counter_description,
            isChecked = pendingShowFpsCounter!!,
            onCheckedChanged = { isChecked ->
                pendingShowFpsCounter = isChecked
                checkChanges()
                updateSettingsList()
            }
        ))

        // Applied immediately, like the two below it: the configure ladder falls back on its own if
        // the decoder rejects the key, so there is nothing to confirm before trying it.
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "debugVideoLowLatency",
            nameResId = R.string.debug_video_low_latency,
            descriptionResId = R.string.debug_video_low_latency_description,
            isChecked = settings.debugVideoLowLatency,
            searchKeywords = "low latency vendor key decoder mediatek amlogic qualcomm exynos",
            onCheckedChanged = { isChecked ->
                settings.debugVideoLowLatency = isChecked
                updateSettingsList()
            }
        ))

        // Lets a well-provisioned rig run the constrained video pipeline, which is otherwise only
        // reachable on 1GB hardware we do not have. Applies on the next connection; the configure
        // line reports the profile and marks it FORCED.
        val memoryProfileNames = listOf("Measure") +
            DeviceMemoryProfile.entries.map { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } }
        val memoryProfileValues = listOf<DeviceMemoryProfile?>(null) + DeviceMemoryProfile.entries
        items.add(SettingItem.SettingEntry(
            stableId = "debugForceMemoryProfile",
            nameResId = R.string.debug_force_memory_profile,
            value = memoryProfileNames[memoryProfileValues.indexOf(settings.debugForceMemoryProfile).coerceAtLeast(0)],
            searchKeywords = "memory profile low ram constrained buffers queue",
            onClick = {
                val currentIndex = memoryProfileValues.indexOf(settings.debugForceMemoryProfile).coerceAtLeast(0)
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.debug_force_memory_profile)
                    .setSingleChoiceItems(memoryProfileNames.toTypedArray(), currentIndex) { dialog, which ->
                        settings.debugForceMemoryProfile = memoryProfileValues[which]
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        // The single entry point for 5 GHz — and turning it OFF is how the group goes onto
        // 2.4 GHz (the former "Force WiFi Direct onto 2.4 GHz" debug switch was folded into it,
        // since the two asked for opposite bands): the car hotspot's band order (HotspotManager),
        // the WiFi Direct group band on every Android version (WifiDirectManager), and the
        // CarWith (ICCOA) 5 GHz gate (IccoaManager) all read this one switch. Off by default:
        // the below-Android-10 request is a frequency whitelist, so a unit that cannot host a
        // 5 GHz group owner fails to create one rather than falling back - see the retry in
        // WifiDirectManager. Applies on the next connection.
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "askFiveGhz",
            nameResId = R.string.ask_five_ghz,
            descriptionResId = R.string.ask_five_ghz_description,
            isChecked = settings.askFiveGhz,
            searchKeywords = "5 ghz band wifi direct p2p hotspot ap channel 36 stutter",
            onCheckedChanged = { isChecked ->
                settings.askFiveGhz = isChecked
                updateSettingsList()
            }
        ))

        if (settings.askFiveGhz) {
            items.add(SettingItem.ToggleSettingEntry(
                stableId = "askFiveGhzUpperBand",
                nameResId = R.string.ask_five_ghz_upper,
                descriptionResId = R.string.ask_five_ghz_upper_description,
                isChecked = settings.askFiveGhzUpperBand,
                searchKeywords = "channel 149 upper 5 ghz unii region",
                onCheckedChanged = { isChecked ->
                    settings.askFiveGhzUpperBand = isChecked
                    updateSettingsList()
                }
            ))
        }

        // Deliberately corrupts the video stream so the reassembler's failure paths can be
        // exercised on a working unit. Applies on the next connection, and every injected fault is
        // logged loudly - see VideoFaultInjector. Applied immediately rather than through the
        // pending/save flow, like the log level below: this is a tool, not a preference.
        val faultModes = VideoFaultInjector.Mode.entries
        val faultModeNames = faultModes
            .map { it.name.lowercase().replace('_', ' ').replaceFirstChar { c -> c.uppercase() } }
            .toTypedArray()
        items.add(SettingItem.SettingEntry(
            stableId = "debugVideoFaultInjection",
            nameResId = R.string.debug_video_fault_injection,
            value = faultModeNames[faultModes.indexOf(settings.debugVideoFaultInjection).coerceAtLeast(0)],
            searchKeywords = "fault injection corrupt fragment reassembly test",
            onClick = {
                val currentIndex = faultModes.indexOf(settings.debugVideoFaultInjection).coerceAtLeast(0)
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.debug_video_fault_injection)
                    .setSingleChoiceItems(faultModeNames, currentIndex) { dialog, which ->
                        settings.debugVideoFaultInjection = faultModes[which]
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        if (settings.debugVideoFaultInjection != VideoFaultInjector.Mode.OFF) {
            val faultRates = listOf(10, 30, 100, 300, 1000, 3000)
            val faultRateNames = faultRates.map { "1 in " + it }.toTypedArray()
            items.add(SettingItem.SettingEntry(
                stableId = "debugVideoFaultRate",
                nameResId = R.string.debug_video_fault_rate,
                value = "1 in " + settings.debugVideoFaultRate,
                onClick = {
                    val currentIndex = faultRates.indexOf(settings.debugVideoFaultRate).coerceAtLeast(0)
                    MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                        .setTitle(R.string.debug_video_fault_rate)
                        .setSingleChoiceItems(faultRateNames, currentIndex) { dialog, which ->
                            settings.debugVideoFaultRate = faultRates[which]
                            dialog.dismiss()
                            updateSettingsList()
                        }
                        .show()
                }
            ))

            val faultBudgets = listOf(VideoFaultInjector.UNLIMITED_BUDGET, 5, 10, 30, 100)
            val faultBudgetNames = faultBudgets.map { describeFaultBudget(it) }.toTypedArray()
            items.add(SettingItem.SettingEntry(
                stableId = "debugVideoFaultBudget",
                nameResId = R.string.debug_video_fault_budget,
                value = describeFaultBudget(settings.debugVideoFaultBudget),
                onClick = {
                    val currentIndex = faultBudgets.indexOf(settings.debugVideoFaultBudget).coerceAtLeast(0)
                    MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                        .setTitle(R.string.debug_video_fault_budget)
                        .setSingleChoiceItems(faultBudgetNames, currentIndex) { dialog, which ->
                            settings.debugVideoFaultBudget = faultBudgets[which]
                            dialog.dismiss()
                            updateSettingsList()
                        }
                        .show()
                }
            ))
        }

        val logLevels = LogExporter.LogLevel.entries
        val logLevelNames = logLevels.map { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } }.toTypedArray()
        items.add(SettingItem.SettingEntry(
            stableId = "logLevel",
            nameResId = R.string.log_level,
            value = settings.exporterLogLevel.name.lowercase().replaceFirstChar { it.uppercase() },
            onClick = {
                val currentIndex = logLevels.indexOf(settings.exporterLogLevel)
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.log_level)
                    .setSingleChoiceItems(logLevelNames, currentIndex) { dialog, which ->
                        val newLevel = logLevels[which]
                        settings.exporterLogLevel = newLevel
                        if (newLevel == LogExporter.LogLevel.SILENT) {
                            settings.exporterCaptureEnabled = false
                            if (settings.logSource == Settings.LogSource.APPLOG_FILE) {
                                AppLog.init(settings, requireContext().applicationContext)
                            } else if (LogExporter.isCapturing) {
                                LogExporter.stopCapture()
                            }
                        }
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        val logSources = Settings.LogSource.entries
        val logSourceNames = logSources.map {
            when (it) {
                Settings.LogSource.LOGCAT -> getString(R.string.log_source_logcat)
                Settings.LogSource.APPLOG_FILE -> getString(R.string.log_source_applog_file)
            }
        }.toTypedArray()
        items.add(SettingItem.SettingEntry(
            stableId = "logSource",
            nameResId = R.string.log_source,
            value = when (settings.logSource) {
                Settings.LogSource.LOGCAT -> getString(R.string.log_source_logcat)
                Settings.LogSource.APPLOG_FILE -> getString(R.string.log_source_applog_file)
            },
            onClick = {
                val currentIndex = logSources.indexOf(settings.logSource)
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.log_source)
                    .setSingleChoiceItems(logSourceNames, currentIndex) { dialog, which ->
                        val newSource = logSources[which]
                        settings.logSource = newSource
                        if (newSource == Settings.LogSource.APPLOG_FILE && LogExporter.isCapturing) {
                            LogExporter.stopCapture()
                        }
                        AppLog.init(settings, requireContext().applicationContext)
                        if (newSource == Settings.LogSource.APPLOG_FILE && settings.exporterCaptureEnabled && !AppLog.isCapturing) {
                            settings.exporterCaptureEnabled = false
                        }
                        dialog.dismiss()
                        updateSettingsList()
                    }
                    .show()
            }
        ))

        val logLocations = Settings.LogLocation.entries
        val logLocationNames = logLocations.map {
            when (it) {
                Settings.LogLocation.DEFAULT -> getString(R.string.log_location_default)
                Settings.LogLocation.DOWNLOADS -> getString(R.string.log_location_downloads)
            }
        }.toTypedArray()
        items.add(SettingItem.SettingEntry(
            stableId = "logLocation",
            nameResId = R.string.log_location,
            value = when (settings.logLocation) {
                Settings.LogLocation.DEFAULT -> getString(R.string.log_location_default)
                Settings.LogLocation.DOWNLOADS -> getString(R.string.log_location_downloads)
            },
            onClick = {
                val currentIndex = logLocations.indexOf(settings.logLocation)
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.log_location)
                    .setSingleChoiceItems(logLocationNames, currentIndex) { dialog, which ->
                        val newLocation = logLocations[which]
                        val applyLocation: () -> Unit = {
                            settings.logLocation = newLocation
                            if (settings.logSource == Settings.LogSource.APPLOG_FILE) {
                                AppLog.init(settings, requireContext().applicationContext)
                            }
                            dialog.dismiss()
                            updateSettingsList()
                        }
                        if (newLocation == Settings.LogLocation.DOWNLOADS) {
                            runWithDownloadsStoragePermission(applyLocation)
                        } else {
                            applyLocation()
                        }
                    }
                    .show()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "captureLog",
            nameResId = if (if (settings.logSource == Settings.LogSource.APPLOG_FILE) AppLog.isCapturing else LogExporter.isCapturing) R.string.stop_log_capture else R.string.start_log_capture,
            value = when {
                settings.exporterLogLevel == LogExporter.LogLevel.SILENT -> getString(R.string.start_log_capture_description)
                LogExporter.isCapturing -> getString(R.string.stop_log_capture_description)
                else -> getString(R.string.start_log_capture_description)
            },
            onClick = {
                val context = requireContext()
                val exporterLevel = settings.exporterLogLevel
                if (exporterLevel == LogExporter.LogLevel.SILENT) {
                    Toast.makeText(context, getString(R.string.start_log_capture_in_silent), Toast.LENGTH_LONG).show()
                    return@SettingEntry
                }

                if (settings.logSource == Settings.LogSource.APPLOG_FILE) {
                    val shouldStart = !AppLog.isCapturing
                    settings.exporterCaptureEnabled = shouldStart
                    AppLog.init(settings, context.applicationContext)
                    if (shouldStart && !AppLog.isCapturing) {
                        settings.exporterCaptureEnabled = false
                    }
                } else {
                    if (LogExporter.isCapturing) {
                        LogExporter.stopCapture()
                        settings.exporterCaptureEnabled = false
                    } else {
                        LogExporter.startCapture(context, exporterLevel)
                        settings.exporterCaptureEnabled = true
                    }
                }
                updateSettingsList()
            }
        ))

        items.add(SettingItem.SettingEntry(
            stableId = "exportLogs",
            nameResId = R.string.export_logs,
            value = "",
            descriptionResId = R.string.export_logs_description,
            onClick = {
                val context = requireContext()
                val exporterLevel = settings.exporterLogLevel
                if (exporterLevel == LogExporter.LogLevel.SILENT) {
                    Toast.makeText(context, getString(R.string.failed_export_in_silent_logs), Toast.LENGTH_LONG).show()
                    return@SettingEntry
                }

                if (settings.logSource == Settings.LogSource.APPLOG_FILE) {
                    if (AppLog.isCapturing) {
                        settings.exporterCaptureEnabled = false
                        AppLog.init(settings, context.applicationContext)
                    }
                } else if (LogExporter.isCapturing) {
                    LogExporter.stopCapture()
                }
                val logFile = LogExporter.saveLogToPublicFile(context, exporterLevel)
                updateSettingsList()

                if (logFile != null) {
                    MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
                        .setTitle(R.string.logs_exported)
                        .setMessage(getString(R.string.log_saved_to, logFile.absolutePath))
                        .setPositiveButton(R.string.share) { _, _ ->
                            LogExporter.shareLogFile(context, logFile)
                        }
                        .setNegativeButton(R.string.close) { dialog, _ ->
                            dialog.dismiss()
                        }
                        .show()
                } else {
                    Toast.makeText(context, getString(R.string.failed_export_logs), Toast.LENGTH_SHORT).show()
                }
            }
        ))

        // 「信息」分类（检查更新 / 设备信息 / 关于）已移除：设置根页本来就有这三张
        // 独立卡片，这里再列一遍是重复入口（2026-12-13 用户要求去重）。

        fullSettingsList = regroupSettingsItems(items)
        renderSettings(scrollState)
    }

    private fun setupTabsAndSearch(view: View) {
        searchInput = view.findViewById(R.id.settingsSearch)

        searchInput?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, count: Int, before: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                searchQuery = s?.toString() ?: ""
                renderSettings()
            }
        })

        // The clear (X) icon also lowers the keyboard and drops focus. Some Chinese head units
        // cannot dismiss the keyboard easily once it is open, so give an explicit way out.
        view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.settingsSearchLayout)
            ?.setEndIconOnClickListener {
                searchInput?.setText("")
                searchInput?.clearFocus()
                hideKeyboard(view)
            }
    }

    private fun hideKeyboard(view: View) {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun renderSettings(scrollState: android.os.Parcelable? = null) {
        val tierItems = filterSettings(fullSettingsList)
        val categories = categoriesOf(tierItems)
        val searching = searchQuery.isNotBlank()
        val inline = inlinePage
        if (inline != null) {
            // 直达项：右栏内嵌显示对应页面（不跳独立页面），左栏保持分类列表并高亮该项。
            selectedCategoryId = null
            bindCategoryNav(categories, null)
            showInlinePage(inline)
            return
        }
        hideInlinePage()
        var selected = selectedCategoryId
        if (!searching && categories.none { it.id == selected }) {
            selected = categories.firstOrNull()?.id
        }
        selectedCategoryId = selected
        val activeCat = if (searching) null else categories.firstOrNull { it.id == selected }
        bindCategoryNav(categories, if (searching) null else selected)
        if (activeCat != null) {
            categoryTitleView?.text = getString(activeCat.titleRes)
            categoryCountView?.text = getString(R.string.settings_items_count, activeCat.count)
            categoryTitleView?.visibility = View.VISIBLE
            categoryCountView?.visibility = View.VISIBLE
        } else {
            categoryTitleView?.text = if (searching) getString(R.string.settings_search_hint) else ""
            categoryCountView?.text = ""
            categoryCountView?.visibility = View.GONE
        }
        val shown: List<SettingItem> = if (searching || activeCat == null) {
            tierItems
        } else {
            // 只保留当前分类下的条目；分类标题已显示在右栏顶部，不再重复画一行。
            val out = mutableListOf<SettingItem>()
            var current: String? = null
            for (item in tierItems) {
                if (item is SettingItem.CategoryHeader) {
                    current = item.stableId
                    continue
                }
                if (current == activeCat.id) out.add(item)
            }
            out
        }
        settingsAdapter.submitList(shown) {
            scrollState?.let { settingsRecyclerView.layoutManager?.onRestoreInstanceState(it) }
        }
    }

    /** 右栏内嵌页（声音设置 / 关于 DPcar）：隐藏列表头、设置列表与底栏，显示内嵌容器并挂子 Fragment。 */
    private fun showInlinePage(page: String) {
        // 保留右栏标题栏并同步对应标题，只切换下方列表与内嵌容器（消除版式跳变/「缩放」感）
        paneHeaderView?.visibility = View.VISIBLE
        bottomBarView?.visibility = View.GONE
        settingsRecyclerView?.visibility = View.GONE
        inlineContainer?.visibility = View.VISIBLE
        when (page) {
            "about" -> {
                categoryTitleView?.text = getString(R.string.about_title)
                categoryCountView?.text = getString(R.string.version) + " " + BuildConfig.VERSION_NAME
            }
            "sound" -> {
                categoryTitleView?.text = getString(R.string.category_sound)
                categoryCountView?.text = getString(R.string.settings_items_count, AudioChannelSettingsFragment.ADJUSTABLE_COUNT)
            }
            "permissions" -> {
                categoryTitleView?.text = getString(R.string.permissions)
                categoryCountView?.text = getString(R.string.settings_items_count, PermissionsFragment.lastRowCount)
            }
        }
        categoryTitleView?.visibility = View.VISIBLE
        categoryCountView?.visibility = View.VISIBLE
        val tag = "inline_$page"
        if (inlineFragmentTag == tag && childFragmentManager.findFragmentByTag(tag) != null) {
            // 已挂同一 Fragment 时只刷新一下计数（如权限行数首次 rebind 后才知道）
            if (page == "permissions") {
                categoryCountView?.text = getString(R.string.settings_items_count, PermissionsFragment.lastRowCount)
                bindCategoryNav(categoriesOf(filterSettings(fullSettingsList)), null)
            }
            return
        }
        inlineFragmentTag = tag
        runCatching {
            for (f in childFragmentManager.fragments) {
                childFragmentManager.beginTransaction().remove(f).commitAllowingStateLoss()
            }
            val args = Bundle().apply { putBoolean(AboutFragment.ARG_INLINE, true) }
            val frag: Fragment = when (page) {
                "about" -> AboutFragment()
                "sound" -> AudioChannelSettingsFragment()
                else -> PermissionsFragment()
            }
            frag.arguments = args
            childFragmentManager.beginTransaction()
                .replace(R.id.settingsInlineContainer, frag, tag)
                .commitAllowingStateLoss()
            // 权限 rebind 后行数已知：post 刷新计数文案与左栏副标题（tag 相同不会重挂 fragment）
            view?.post {
                if (inlinePage == page && inlineFragmentTag == tag) {
                    if (page == "permissions") {
                        categoryCountView?.text = getString(R.string.settings_items_count, PermissionsFragment.lastRowCount)
                    }
                    bindCategoryNav(categoriesOf(filterSettings(fullSettingsList)), null)
                }
            }
        }
    }

    private fun hideInlinePage() {
        inlineContainer?.visibility = View.GONE
        paneHeaderView?.visibility = View.VISIBLE
        settingsRecyclerView?.visibility = View.VISIBLE
        bottomBarView?.visibility = View.VISIBLE
        if (inlineFragmentTag != null) {
            inlineFragmentTag = null
            runCatching {
                for (f in childFragmentManager.fragments) {
                    childFragmentManager.beginTransaction().remove(f).commitAllowingStateLoss()
                }
            }
        }
    }

    /** 从页签/搜索过滤后的列表统计每个分类实际可见的条目数（分类标题本身不算）。 */
    private fun categoriesOf(items: List<SettingItem>): List<CategoryInfo> {
        val out = mutableListOf<CategoryInfo>()
        var header: SettingItem.CategoryHeader? = null
        var count = 0
        fun flush() {
            header?.let { if (count > 0) out.add(CategoryInfo(it.stableId, it.titleResId, count)) }
            header = null
            count = 0
        }
        for (item in items) {
            if (item is SettingItem.CategoryHeader) {
                flush()
                header = item
            } else {
                count++
            }
        }
        flush()
        return out
    }

    /** 左栏分类导航（按预览 A+：图标瓦片 + 标题/项数 + 箭头；选中浅蓝底蓝边、瓦片蓝底白图标）。 */
    private fun bindCategoryNav(categories: List<CategoryInfo>, selectedId: String?) {
        val nav = categoryNav ?: return
        nav.removeAllViews()
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val accent = ContextCompat.getColor(ctx, R.color.da_accent)
        val ink = ContextCompat.getColor(ctx, R.color.da_text)
        val muted = ContextCompat.getColor(ctx, R.color.da_muted)
        // 分类少（基本页签 4~6 项）时等分撑满左栏（同预览）；分类多（高级 12+ 项）时固定 58dp 行高并可滚动。
        val totalRows = categories.size + 2 // +2 = 左栏两个直达入口：「声音设置」「关于 DPcar」
        val fill = totalRows in 1..7

        // 直达入口行（不是分类；点开在右栏内嵌显示对应页面，不跳独立页面；避免套壳）
        fun addDirectRow(id: String, iconRes: Int, title: String, subtitle: String, onClick: () -> Unit) {
            val active = inlinePage == id
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_nav_item)
                isSelected = active
                setPadding(dp(14), dp(6), dp(12), dp(6))
                layoutParams = if (fill) LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                ).apply { bottomMargin = dp(6) } else LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(68)
                ).apply { bottomMargin = dp(6) }
                setOnClickListener { onClick() }
            }
            val tile = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
                setBackgroundResource(if (active) R.drawable.bg_nav_tile_on else R.drawable.bg_nav_tile)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            tile.addView(ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(dp(21), dp(21), android.view.Gravity.CENTER)
                setImageResource(iconRes)
                setColorFilter(if (active) android.graphics.Color.WHITE else muted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            row.addView(tile)
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(ctx).apply {
                text = title
                textSize = 17f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(if (active) accent else ink)
                maxLines = 1
            })
            texts.addView(TextView(ctx).apply {
                text = subtitle
                textSize = 14f
                setTextColor(muted)
                maxLines = 2
            })
            row.addView(texts)
            row.addView(TextView(ctx).apply {
                text = "\u203A"
                textSize = 18f
                setTextColor(if (active) accent else 0xFFB4BFCE.toInt())
            })
            nav.addView(row)
        }

        categories.forEach { cat ->
            val active = cat.id == selectedId
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_nav_item)
                isSelected = active
                setPadding(dp(14), dp(6), dp(12), dp(6))
                layoutParams = if (fill) LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { bottomMargin = dp(6) } else LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(68)
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    if (selectedCategoryId != cat.id || inlinePage != null) {
                        inlinePage = null
                        selectedCategoryId = cat.id
                        renderSettings()
                    }
                }
            }
            val tile = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
                setBackgroundResource(if (active) R.drawable.bg_nav_tile_on else R.drawable.bg_nav_tile)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            tile.addView(ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(dp(21), dp(21), android.view.Gravity.CENTER)
                setImageResource(categoryIconRes(cat.id))
                setColorFilter(if (active) android.graphics.Color.WHITE else muted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            row.addView(tile)
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(ctx).apply {
                text = getString(cat.titleRes)
                textSize = 17f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(if (active) accent else ink)
                maxLines = 1
            })
            texts.addView(TextView(ctx).apply {
                text = getString(R.string.settings_items_count, cat.count)
                textSize = 13.5f
                setTextColor(muted)
            })
            row.addView(texts)
            row.addView(TextView(ctx).apply {
                text = "\u203A"
                textSize = 18f
                setTextColor(if (active) accent else 0xFFB4BFCE.toInt())
            })
            nav.addView(row)
            if (cat.id == "general") {
                addDirectRow(
                    "permissions",
                    R.drawable.ic_set_app,
                    getString(R.string.permissions),
                    getString(R.string.settings_items_count, PermissionsFragment.lastRowCount),
                ) {
                    if (inlinePage != "permissions") {
                        inlinePage = "permissions"
                        selectedCategoryId = null
                        renderSettings()
                    }
                }
                addDirectRow(
                    "sound",
                    R.drawable.ic_set_audio,
                    getString(R.string.category_sound),
                    getString(R.string.settings_items_count, AudioChannelSettingsFragment.ADJUSTABLE_COUNT),
                ) {
                    if (inlinePage != "sound") {
                        inlinePage = "sound"
                        selectedCategoryId = null
                        renderSettings()
                    }
                }
            }
        }
        // 关于 DPcar：独立直达入口（不再放进「应用」分类，也不套分类壳）
        addDirectRow(
            "about",
            R.drawable.ic_set_about,
            getString(R.string.about_title),
            getString(R.string.version) + " " + BuildConfig.VERSION_NAME,
        ) {
            if (inlinePage != "about") {
                inlinePage = "about"
                selectedCategoryId = null
                renderSettings()
            }
        }
    }

    private fun categoryIconRes(id: String): Int = when (id) {
        "general" -> R.drawable.ic_set_general
        "wirelessConnection" -> R.drawable.ic_set_wireless
        "darkMode" -> R.drawable.ic_set_darkmode
        "automation" -> R.drawable.ic_set_automation
        "navigation" -> R.drawable.ic_set_navigation
        "graphic" -> R.drawable.ic_set_graphic
        "video" -> R.drawable.ic_set_video
        "input" -> R.drawable.ic_set_input
        "audio" -> R.drawable.ic_set_audio
        "backup" -> R.drawable.ic_set_backup
        "resetSettingsCategory" -> R.drawable.ic_set_reset
        "debug" -> R.drawable.ic_set_debug
        "appSettings" -> R.drawable.ic_set_app
        "display" -> R.drawable.ic_set_graphic
        "connect" -> R.drawable.ic_set_automation
        "interact" -> R.drawable.ic_set_input
        "diag" -> R.drawable.ic_set_debug
        "about" -> R.drawable.ic_set_about
        else -> R.drawable.ic_set_general
    }

    private fun openCarClientWifiSettings() {
        val wifi = Intent(SystemSettings.ACTION_WIFI_SETTINGS)
        if (requireContext().packageManager.resolveActivity(wifi, 0)?.activityInfo?.packageName == "com.byd.carsettings") {
            runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
        }
        runCatching { startActivity(wifi) }.onFailure {
            Toast.makeText(requireContext(), R.string.native_local_hotspot_wifi_settings_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    // 0.1.8 设置分类整合（按预览 settings-categories-v2/v3）：不再分基本/高级页签，
    // 全部可生效设置按 6 个分类展示；「关于 DPcar」改为左栏独立直达入口，检查更新移入关于页。
    // 条目仍按原有顺序构造，这里统一重新分桶并调整顺序；未映射的旧分类（AA 专用的音频/导航/无线）
    // 归入各自保留的兜底分类，ICCOA_ONLY 下它们仍会被 shouldShowItem 过滤掉。
    private val newCategoryDefs: List<Pair<String, Int>> = listOf(
        "general" to R.string.category_general,
        "connect" to R.string.category_connect_auto,
        "interact" to R.string.category_interact,
        "diag" to R.string.category_diag_debug,
    )

    /** 已下线/纯内部测试项不在设置界面暴露（用户要求清理复活的旧开关与无意义空功能；底层偏好键不动）。 */
    private val hiddenSettingIds: Set<String> = setOf(
        "showFpsCounter", "permissions",
        "askFiveGhz", "askFiveGhzUpperBand",
        "debugVideoFaultInjection", "debugVideoFaultRate", "debugVideoFaultBudget",
        "debugForceMemoryProfile",
    )

    private val oldCategoryToNew: Map<String, String> = mapOf(
        "general" to "general",
        "darkMode" to "general",
        "graphic" to "drop",
        "video" to "drop",
        "automation" to "connect",
        // 无线连接类保持独立分类 id：ICCOA_ONLY 下整类被 isHiddenByIccoaOnly 过滤，
        // 且 isHiddenByConnection 依赖 categoryId=="wirelessConnection" 判断 Wi-Fi 可见性。
        "wirelessConnection" to "wirelessConnection",
        "appSettings" to "interact",
        "input" to "interact",
        "backup" to "backup",
        "resetSettingsCategory" to "backup",
        "debug" to "diag",
        "navigation" to "navigation",
        "audio" to "audio",
    )

    private val itemCategoryOverrides: Map<String, String> = mapOf(
        "debugVideoLowLatency" to "general",
        "appConnectionSetup" to "connect",
        "appDeviceInfo" to "diag",
        "floatingBall" to "interact",
        "projectionSwipe" to "interact",
    )

    private val itemPriorityOrder: Map<String, List<String>> = mapOf(
        "connect" to listOf("appConnectionSetup", "autoStartSettings", "autoConnectSettings", "killOnDisconnect"),
        "interact" to listOf("keymap", "floatingBall", "projectionSwipe"),
        "diag" to listOf(
            "appDeviceInfo", "logLevel", "logSource", "logLocation", "captureLog", "exportLogs",
            "showFpsCounter", "debugVideoLowLatency", "askFiveGhz", "askFiveGhzUpperBand"
        ),
        "backup" to listOf("exportSettings", "importSettings", "resetSettings"),
    )

    private fun regroupSettingsItems(items: List<SettingItem>): List<SettingItem> {
        val buckets = LinkedHashMap<String, MutableList<SettingItem>>()
        newCategoryDefs.forEach { buckets[it.first] = mutableListOf() }
        var oldCategory: String? = null
        for (item in items) {
            if (item is SettingItem.CategoryHeader) {
                oldCategory = item.stableId
                continue
            }
            if (item.stableId in hiddenSettingIds) continue
            val target = itemCategoryOverrides[item.stableId]
                ?: oldCategoryToNew[oldCategory]
                ?: "general"
            if (target == "backup" || target == "drop") continue
            buckets.getOrPut(target) { mutableListOf() }.add(item)
        }
        val titleById = newCategoryDefs.toMap() + mapOf(
            "wirelessConnection" to R.string.category_wireless,
            "navigation" to R.string.category_navigation,
            "audio" to R.string.category_audio,
        )
        val out = mutableListOf<SettingItem>()
        val order = newCategoryDefs.map { it.first } + listOf("wirelessConnection", "navigation", "audio")
        for (catId in order) {
            val list = buckets[catId] ?: continue
            if (list.isEmpty()) continue
            val priority = itemPriorityOrder[catId]
            val sorted = if (priority != null) {
                list.sortedBy { item ->
                    val idx = priority.indexOf(item.stableId)
                    if (idx >= 0) idx else Int.MAX_VALUE
                }
            } else list
            out.add(SettingItem.CategoryHeader(catId, titleById[catId] ?: R.string.category_general))
            out.addAll(sorted)
        }
        return out
    }

    // Filters the full list by search query, keeping category headers only when
    // at least one of their children survives (so no empty sections show).
    private fun filterSettings(full: List<SettingItem>): List<SettingItem> {
        val query = searchQuery.trim()
        val result = mutableListOf<SettingItem>()
        var pendingHeader: SettingItem.CategoryHeader? = null
        var currentCategoryId: String? = null
        var headerMatchesQuery = false

        for (item in full) {
            if (item is SettingItem.CategoryHeader) {
                pendingHeader = item
                currentCategoryId = item.stableId
                headerMatchesQuery = query.isNotEmpty() &&
                    getString(item.titleResId).contains(query, ignoreCase = true)
                continue
            }
            if (shouldShowItem(item, currentCategoryId, query, headerMatchesQuery)) {
                pendingHeader?.let { result.add(it); pendingHeader = null }
                result.add(item)
            }
        }
        return result
    }

    // BYD 通道诊断/复制对话框已随 bydDiagnostics 入口一并移除（iCAR03 用户决策 2026-11-16）。

    private fun shouldShowItem(
        item: SettingItem,
        categoryId: String?,
        query: String,
        headerMatchesQuery: Boolean
    ): Boolean {
        // Development fault injection and cosmetic tablet features are not product settings.
        if (item.stableId.startsWith("debugVideoFault") || item.stableId in setOf(
                "loadingScreen", "support", "autoOptimize", "hudMirroring", "fakeSpeed",
                "debugForceMemoryProfile", "vehicleInfoSettings")) return false
        // ICCOA-only build: Android Auto is dormant, so AA-only settings are dead configuration.
        // Hide them (and the whole Wireless category) so head-unit users don't see dead options.
        if (isHiddenByIccoaOnly(item, categoryId)) return false
        // The bottom Save action is always relevant when present.
        if (item is SettingItem.ActionButton && item.stableId == "bottomSaveButton") return true

        // Connection-type filter: hide settings that do not apply to the chosen connection,
        // in BOTH tabs and in search. USB hides WiFi settings, WiFi hides USB settings,
        // Self Mode hides both, All/unset show everything.
        if (isHiddenByConnection(item, categoryId)) return false

        if (query.isNotEmpty()) {
            return headerMatchesQuery || searchableText(item).contains(query, ignoreCase = true)
        }

        return true
    }

    // Items scoped to a USB connection (the Wireless Connection category is the WiFi scope).
    private val usbScopedIds = setOf("useLibusb")

    // Settings that are consumed only by the Android Auto (non-ICCOA) path. Under
    // BuildConfig.ICCOA_ONLY the AA path is dormant, so these are dead configuration and the
    // settings UI hides them so head-unit users don't see options that do nothing.
    // Full list: 仅AA生效配置项梳理-20261022.md. The whole Wireless category is AA-only too.
    private val aaOnlyStableIds = setOf(
        // General
        "connectionMode", "useLibusb",
        // Navigation
        "gpsNavigation", "clusterMap", "clusterMapTrigger", "showNavigationNotifications",
        // Graphic
        // screenOrientation 不在此列：ICCOA 侧 ScreenSizePolicy 按它决定上报画布长短边序，
        // 竖屏车机/竖屏平板依赖它协商编码画布，不再是 AA-only 死配置。
        "resolution", "pixelAspectRatioE4", "customInsets", "startInFullscreenMode",
        "viewMode", "stretchToFill", "forcedScale",
        // Video
        "forceSoftwareDecoding", "softwareVideoDecoder", "videoCodec", "fpsLimit",
        // Input
        // keymap 不在此列（2026-12-13）：该页已合并方控转发开关与 CAN 键值填写，
        // 那些是 QPlay/奇瑞车机专属能力，藏起来就等于功能不可达。
        "enableRotary", "mediaKeyRouting", "mediaKeyRoutingHint", "mediaKeyRoutingScopeHint",
        // Audio
        "musicViaBluetooth", "enableAudioSink", "staticAudioFocus", "playbackFocusMode",
        "playbackFocusModeHint", "playbackFocusModeStaticHint", "separateAudioStreams", "useAacAudio",
        "attachHwDspEqualizer", "syncMediaSessionAaMetadata", "micSettings", "audioVolumeOffsets",
        "audioLatencyMultiplier"
    )

    // Resolutions this wide or more (1440p, 4K) are flagged as high-bandwidth.
    private val HIGH_BANDWIDTH_WIDTH = 2560

    private fun isHiddenByConnection(item: SettingItem, categoryId: String?): Boolean {
        if (categoryId == "wirelessConnection") return !settings.showsWifi()
        if (item.stableId in usbScopedIds) return !settings.showsUsb()
        return false
    }

    // Android Auto only consumes the items in [aaOnlyStableIds] (and the whole Wireless category),
    // so on an ICCOA-only build they are dead settings. Hide them in both tabs and in search.
    private fun isHiddenByIccoaOnly(item: SettingItem, categoryId: String?): Boolean {
        if (!BuildConfig.ICCOA_ONLY) return false
        if (categoryId == "wirelessConnection") return true
        return item.stableId in aaOnlyStableIds
    }

    // Text used for search matching (title + description/value where applicable).
    // Joins localized labels into a keyword blob for the settings search.
    private fun kw(vararg ids: Int): String = ids.joinToString(" ") { getString(it) }

    private fun searchableText(item: SettingItem): String = when (item) {
        is SettingItem.SettingEntry ->
            "${item.nameOverride ?: getString(item.nameResId)} ${item.value} ${item.searchKeywords ?: ""}"
        is SettingItem.ToggleSettingEntry ->
            "${item.nameOverride ?: getString(item.nameResId)} ${getString(item.descriptionResId)} ${item.searchKeywords ?: ""}"
        is SettingItem.SliderSettingEntry ->
            "${getString(item.nameResId)} ${item.value}"
        is SettingItem.SegmentedButtonSettingEntry ->
            "${getString(item.nameResId)} ${item.options.joinToString(" ")}"
        is SettingItem.InfoBanner -> item.text ?: getString(item.textResId)
        is SettingItem.ActionButton -> getString(item.textResId)
        is SettingItem.CategoryHeader -> getString(item.titleResId)
    }

    /** The chosen connection types as a readable label ("USB, WiFi"); empty shows all. */
    private fun connectionModesLabel(): String {
        val modes = settings.connectionModes
        if (modes.isEmpty()) return getString(R.string.connection_kind_all)
        val parts = mutableListOf<String>()
        if (Settings.ConnectionMode.USB in modes) parts.add(getString(R.string.connection_kind_usb))
        if (Settings.ConnectionMode.WIFI in modes) parts.add(getString(R.string.connection_kind_wifi))
        if (Settings.ConnectionMode.SELF in modes) parts.add(getString(R.string.self_mode))
        return parts.joinToString(", ")
    }

    private fun showResolutionDialog() {
        val (pw, ph) = realPanelResolution()
        val recommended = com.andrerinas.openheadunit.utils.SystemOptimizer.recommendedResolution(pw, ph)
        val labels = Settings.Resolution.allResolutions.map { r ->
            when {
                r.id == recommended.id -> getString(R.string.resolution_recommended_format, r.resName)
                r.width >= HIGH_BANDWIDTH_WIDTH -> getString(R.string.resolution_high_bandwidth_format, r.resName)
                else -> r.resName
            }
        }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.change_resolution)
            .setSingleChoiceItems(labels, pendingResolution ?: 0) { dialog, which ->
                dialog.dismiss()
                val picked = Settings.Resolution.fromId(which)
                val panelKnown = pw > 0 && ph > 0
                when {
                    picked == null || picked == Settings.Resolution.AUTO -> applyResolution(which)
                    // "Higher than the panel" now means the same thing everywhere: it exceeds the
                    // shared panel ceiling (recommended), which is also what the runtime cap and the
                    // DPI use (issue #767).
                    panelKnown && (picked.width > recommended.width || picked.height > recommended.height) ->
                        showResolutionTooHighDialog(which, recommended.id, recommended.resName)
                    picked.width >= HIGH_BANDWIDTH_WIDTH ->
                        showResolutionBandwidthDialog(which, recommended.id)
                    else -> applyResolution(which)
                }
            }
            .show()
    }

    private fun showResolutionTooHighDialog(pickedId: Int, recommendedId: Int, recommendedName: String) {
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.resolution_too_high_title)
            .setMessage(getString(R.string.resolution_too_high_message, recommendedName))
            .setPositiveButton(R.string.resolution_use_recommended) { _, _ -> applyResolution(recommendedId) }
            .setNegativeButton(R.string.resolution_use_anyway) { _, _ -> applyResolution(pickedId) }
            .show()
    }

    private fun showResolutionBandwidthDialog(pickedId: Int, recommendedId: Int) {
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.resolution_high_bandwidth_title)
            .setMessage(R.string.resolution_high_bandwidth_message)
            .setPositiveButton(R.string.resolution_use_recommended) { _, _ -> applyResolution(recommendedId) }
            .setNegativeButton(R.string.resolution_use_anyway) { _, _ -> applyResolution(pickedId) }
            .show()
    }

    private fun applyResolution(id: Int) {
        pendingResolution = id
        checkChanges()
        updateSettingsList()
    }

    private fun realPanelResolution(): Pair<Int, Int> {
        val m = android.util.DisplayMetrics()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                requireActivity().display?.getRealMetrics(m)
            } else {
                @Suppress("DEPRECATION")
                (requireContext().getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager)
                    .defaultDisplay.getRealMetrics(m)
            }
        } catch (_: Exception) {
        }
        return m.widthPixels to m.heightPixels
    }

    private fun showConnectionModeDialog() {
        val order = listOf(
            Settings.ConnectionMode.USB,
            Settings.ConnectionMode.WIFI,
            Settings.ConnectionMode.SELF
        )
        val labels = arrayOf(
            getString(R.string.connection_kind_usb),
            getString(R.string.connection_kind_wifi),
            getString(R.string.self_mode)
        )
        val current = settings.connectionModes
        val checked = BooleanArray(order.size) { order[it] in current }
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.connection_mode)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                settings.connectionModes = order.filterIndexed { i, _ -> checked[i] }.toSet()
                dialog.dismiss()
                updateSettingsList()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private data class ImportSnapshot(
        val wifiConnectionMode: Int,
        val helperConnectionStrategy: Int,
        val bluetoothManagerServiceName: String,
        val appLanguage: String,
        val uiScaleSettingsPercent: Int,
        val appTheme: Settings.AppTheme,
        val useExtremeDarkMode: Boolean,
        val useGradientBackground: Boolean,
        val screenOrientation: Settings.ScreenOrientation,
        val hudMirroring: Boolean
    )

    private fun startExportSettings() {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            options.add(getString(R.string.export_settings_choose_location) to { launchExportSettingsPicker() })
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            options.add(getString(R.string.export_settings_downloads) to { exportSettingsDownloadsWithPermission() })
        }
        options.add(getString(R.string.export_settings_app_folder) to { exportSettingsLegacy() })
        options.add(getString(R.string.share_settings_backup) to { shareNewSettingsBackup() })

        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.export_settings)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second.invoke()
            }
            .show()
    }

    private fun launchExportSettingsPicker() {
        try {
            exportSettingsLauncher.launch(SettingsBackupManager.defaultFileName())
        } catch (e: ActivityNotFoundException) {
            showNoFilePickerDialog(R.string.export_settings_app_folder) { exportSettingsLegacy() }
        }
    }

    private fun exportSettingsToUri(uri: Uri) {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SettingsBackupManager.exportToUri(appContext, uri)
                }
                Toast.makeText(requireContext(), R.string.settings_exported, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(requireContext(), getString(R.string.settings_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportSettingsLegacy() {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    SettingsBackupManager.exportToLegacyFile(appContext)
                }
                showSettingsExportedDialog(file)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(requireContext(), getString(R.string.settings_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportSettingsDownloadsWithPermission() {
        runWithDownloadsStoragePermission {
            exportSettingsDownloads()
        }
    }

    private fun runWithDownloadsStoragePermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingStorageAction = action
            storagePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            action()
        }
    }

    private fun exportSettingsDownloads() {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    SettingsBackupManager.exportToDownloadsFile(appContext)
                }
                showSettingsExportedDialog(file)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(requireContext(), getString(R.string.settings_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showSettingsExportedDialog(file: File) {
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.settings_exported)
            .setMessage(getString(R.string.settings_backup_saved_to, file.absolutePath))
            .setPositiveButton(R.string.share) { _, _ -> shareSettingsBackup(file) }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun shareNewSettingsBackup() {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    SettingsBackupManager.exportToLegacyFile(appContext)
                }
                shareSettingsBackup(file)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(requireContext(), getString(R.string.settings_export_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun shareSettingsBackup(file: File) {
        val context = requireContext()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = SettingsBackupManager.MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(shareIntent, getString(R.string.share_settings_backup)))
        } catch (e: ActivityNotFoundException) {
            MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                .setTitle(R.string.settings_exported)
                .setMessage(getString(R.string.settings_backup_saved_to, file.absolutePath))
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }

    private fun startResetSettings() {
        if (hasChanges) {
            MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                .setTitle(R.string.reset_settings)
                .setMessage(R.string.reset_settings_discard_pending)
                .setPositiveButton(R.string.discard) { _, _ ->
                    hasChanges = false
                    requiresRestart = false
                    reloadPendingStateFromSettings()
                    updateSettingsList()
                    showResetSettingsConfirmation()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } else {
            showResetSettingsConfirmation()
        }
    }

    private fun showResetSettingsConfirmation() {
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.reset_settings)
            .setMessage(R.string.reset_settings_confirm_message)
            .setPositiveButton(R.string.reset) { _, _ -> resetSettingsToDefaults() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun resetSettingsToDefaults() {
        val appContext = requireContext().applicationContext
        val snapshot = createImportSnapshot()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SettingsBackupManager.resetFromContext(appContext)
                }
                handleResetSettings(snapshot, result)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(appContext, appContext.getString(R.string.settings_reset_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun handleResetSettings(snapshot: ImportSnapshot, result: SettingsBackupManager.ResetResult) {
        val ctx = context ?: return
        settings = App.provide(ctx).settings
        applyWirelessSideEffects(snapshot, ctx)

        // Re-evaluate app theme engine to immediately apply default theme
        AppThemeManager.reapply(ctx, settings)

        // Notify Service about Night Mode changes immediately
        val nightModeUpdateIntent = Intent(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE).apply {
            setPackage(ctx.packageName)
        }
        ctx.sendBroadcast(nightModeUpdateIntent)

        if (SettingsBackupManager.requiresProjectionRestart(result.changedKeys) && App.provide(ctx).commManager.isConnected) {
            Toast.makeText(ctx, ctx.getString(R.string.stopping_service), Toast.LENGTH_SHORT).show()
            val stopServiceIntent = Intent(ctx, AapService::class.java).apply {
                action = AapService.ACTION_STOP_SERVICE
            }
            ContextCompat.startForegroundService(ctx, stopServiceIntent)
        }

        hasChanges = false
        requiresRestart = false
        reloadPendingStateFromSettings()
        updateSettingsList()

        Toast.makeText(ctx, R.string.settings_reset, Toast.LENGTH_LONG).show()

        if (shouldRecreateAfterImport(snapshot)) {
            activity?.recreate()
        }
    }

    private fun startImportSettings() {
        if (hasChanges) {
            MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                .setTitle(R.string.import_settings)
                .setMessage(R.string.import_settings_discard_pending)
                .setPositiveButton(R.string.discard) { _, _ ->
                    hasChanges = false
                    requiresRestart = false
                    reloadPendingStateFromSettings()
                    updateSettingsList()
                    showImportSettingsOptions()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } else {
            showImportSettingsOptions()
        }
    }

    private fun showImportSettingsOptions() {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        options.add(getString(R.string.import_settings_choose_file) to { launchImportSettingsPicker() })
        if (SettingsBackupManager.canAccessDownloadsDirectory()) {
            options.add(getString(R.string.import_settings_downloads) to { showDownloadsBackupFilePickerWithPermission() })
        }
        options.add(getString(R.string.import_settings_app_folder) to { showAppBackupFilePicker() })

        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.import_settings)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second.invoke()
            }
            .show()
    }

    private fun launchImportSettingsPicker() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                importSettingsLauncher.launch(SettingsBackupManager.IMPORT_MIME_TYPES.copyOf())
            } else {
                legacyImportSettingsLauncher.launch(SettingsBackupManager.MIME_TYPE)
            }
        } catch (e: ActivityNotFoundException) {
            if (SettingsBackupManager.canAccessDownloadsDirectory()) {
                showNoFilePickerDialog(R.string.import_settings_downloads) {
                    showDownloadsBackupFilePickerWithPermission()
                }
            } else {
                showNoFilePickerDialog(R.string.import_settings_app_folder) { showAppBackupFilePicker() }
            }
        }
    }

    private fun showNoFilePickerDialog(fallbackLabelRes: Int, onFallback: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.no_file_picker_title)
            .setMessage(R.string.no_file_picker_message)
            .setPositiveButton(fallbackLabelRes) { _, _ -> onFallback() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAppBackupFilePicker() {
        val backupFiles = SettingsBackupManager.findBackupFiles(appBackupDirectories())
        if (backupFiles.isEmpty()) {
            MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                .setTitle(R.string.no_settings_backups_title)
                .setMessage(R.string.no_settings_backups_message)
                .setPositiveButton(R.string.export_settings_app_folder) { _, _ -> exportSettingsLegacy() }
                .setNegativeButton(R.string.close, null)
                .show()
            return
        }

        val labels = backupFiles.map { file ->
            "${file.name}\n${file.parent ?: ""}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.import_settings_app_folder)
            .setItems(labels) { _, which ->
                importSettingsFromFile(backupFiles[which])
            }
            .show()
    }

    private fun showDownloadsBackupFilePickerWithPermission() {
        runWithDownloadsStoragePermission {
            showDownloadsBackupFilePicker()
        }
    }

    private fun showDownloadsBackupFilePicker() {
        val backupFiles = SettingsBackupManager.findBackupFiles(listOf(SettingsBackupManager.downloadsDirectory()))
        if (backupFiles.isEmpty()) {
            MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                .setTitle(R.string.no_settings_backups_title)
                .setMessage(R.string.no_settings_backups_downloads_message)
                .setPositiveButton(R.string.export_settings_downloads) { _, _ -> exportSettingsDownloadsWithPermission() }
                .setNegativeButton(R.string.close, null)
                .show()
            return
        }

        val labels = backupFiles.map { file ->
            "${file.name}\n${file.parent ?: ""}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.import_settings_downloads)
            .setItems(labels) { _, which ->
                importSettingsFromFile(backupFiles[which])
            }
            .show()
    }

    private fun appBackupDirectories(): List<File?> {
        return SettingsBackupManager.backupSearchDirectories(
            requireContext().getExternalFilesDir(null),
            requireContext().cacheDir,
            null
        )
    }

    private fun importSettingsFromUri(uri: Uri) {
        val appContext = requireContext().applicationContext
        val snapshot = createImportSnapshot()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SettingsBackupManager.importFromUri(appContext, uri)
                }
                handleImportedSettings(snapshot, result)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(requireContext(), getString(R.string.settings_import_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun importSettingsFromFile(file: File) {
        val appContext = requireContext().applicationContext
        val snapshot = createImportSnapshot()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SettingsBackupManager.importFromFile(appContext, file)
                }
                handleImportedSettings(snapshot, result)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Toast.makeText(requireContext(), getString(R.string.settings_import_failed, e.localizedMessage ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun createImportSnapshot(): ImportSnapshot {
        return ImportSnapshot(
            wifiConnectionMode = settings.wifiConnectionMode,
            helperConnectionStrategy = settings.helperConnectionStrategy,
            bluetoothManagerServiceName = settings.bluetoothManagerServiceName,
            appLanguage = settings.appLanguage,
            uiScaleSettingsPercent = settings.uiScaleSettingsPercent,
            appTheme = settings.appTheme,
            useExtremeDarkMode = settings.useExtremeDarkMode,
            useGradientBackground = settings.useGradientBackground,
            screenOrientation = settings.screenOrientation,
            hudMirroring = settings.hudMirroring
        )
    }

    private fun handleImportedSettings(snapshot: ImportSnapshot, result: SettingsBackupManager.ImportResult) {
        val ctx = context ?: return
        settings = App.provide(ctx).settings
        applyWirelessSideEffects(snapshot, ctx)

        // Re-evaluate app theme engine to immediately apply static or dynamic theme
        AppThemeManager.reapply(ctx, settings)

        // Notify Service about Night Mode changes immediately
        val nightModeUpdateIntent = Intent(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE).apply {
            setPackage(ctx.packageName)
        }
        ctx.sendBroadcast(nightModeUpdateIntent)

        if (SettingsBackupManager.requiresProjectionRestart(result.changedKeys) && App.provide(ctx).commManager.isConnected) {
            Toast.makeText(ctx, getString(R.string.stopping_service), Toast.LENGTH_SHORT).show()
            val stopServiceIntent = Intent(ctx, AapService::class.java).apply {
                action = AapService.ACTION_STOP_SERVICE
            }
            ContextCompat.startForegroundService(ctx, stopServiceIntent)
        }

        hasChanges = false
        requiresRestart = false
        reloadPendingStateFromSettings()
        updateSettingsList()

        Toast.makeText(
            ctx,
            getString(R.string.settings_imported, result.importedKeys, result.skippedKeys),
            Toast.LENGTH_LONG
        ).show()

        if (shouldRecreateAfterImport(snapshot)) {
            activity?.recreate()
        }
    }

    private fun applyWirelessSideEffects(snapshot: ImportSnapshot, context: Context = requireContext()) {
        if (snapshot.wifiConnectionMode != settings.wifiConnectionMode ||
            snapshot.helperConnectionStrategy != settings.helperConnectionStrategy ||
            snapshot.bluetoothManagerServiceName != settings.bluetoothManagerServiceName) {
            val intent = Intent(context, AapService::class.java).apply {
                val mode = settings.wifiConnectionMode
                action = if (mode == 1 || mode == 2 || mode == 3)
                    AapService.ACTION_START_WIRELESS else AapService.ACTION_STOP_WIRELESS
            }
            context.startService(intent)
        }
    }

    private fun shouldRecreateAfterImport(snapshot: ImportSnapshot): Boolean {
        return snapshot.appLanguage != settings.appLanguage ||
            snapshot.uiScaleSettingsPercent != settings.uiScaleSettingsPercent ||
            snapshot.appTheme != settings.appTheme ||
            snapshot.useExtremeDarkMode != settings.useExtremeDarkMode ||
            snapshot.useGradientBackground != settings.useGradientBackground ||
            snapshot.screenOrientation != settings.screenOrientation ||
            snapshot.hudMirroring != settings.hudMirroring
    }

    private fun showAudioOffsetsDialog() {
        val dialogView = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_audio_offsets, null)

        val seekMedia = dialogView.findViewById<android.widget.SeekBar>(R.id.seek_media)
        val seekAssistant = dialogView.findViewById<android.widget.SeekBar>(R.id.seek_assistant)
        val seekNavigation = dialogView.findViewById<android.widget.SeekBar>(R.id.seek_navigation)

        val textMedia = dialogView.findViewById<android.widget.TextView>(R.id.text_media_val)
        val textAssistant = dialogView.findViewById<android.widget.TextView>(R.id.text_assistant_val)
        val textNavigation = dialogView.findViewById<android.widget.TextView>(R.id.text_navigation_val)

        // Mapping: 0 to 100 on SeekBar -> 0% to 200% Gain. Default is 50 (100% Gain, 0 Offset)
        // Offset = (seekValue - 50) * 2
        // seekValue = (offset / 2) + 50

        seekMedia.progress = ((pendingMediaVolumeOffset ?: 0) / 2) + 50
        seekAssistant.progress = ((pendingAssistantVolumeOffset ?: 0) / 2) + 50
        seekNavigation.progress = ((pendingNavigationVolumeOffset ?: 0) / 2) + 50

        val updateLabels = {
            textMedia.text = "${(seekMedia.progress * 2)}%"
            textAssistant.text = "${(seekAssistant.progress * 2)}%"
            textNavigation.text = "${(seekNavigation.progress * 2)}%"
        }
        updateLabels()

        val listener = object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                updateLabels()
            }
            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
        }

        seekMedia.setOnSeekBarChangeListener(listener)
        seekAssistant.setOnSeekBarChangeListener(listener)
        seekNavigation.setOnSeekBarChangeListener(listener)

        MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.audio_volume_offset)
            .setView(dialogView)
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                pendingMediaVolumeOffset = (seekMedia.progress - 50) * 2
                pendingAssistantVolumeOffset = (seekAssistant.progress - 50) * 2
                pendingNavigationVolumeOffset = (seekNavigation.progress - 50) * 2
                checkChanges()
                updateSettingsList()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCustomInsetsDialog() {
        val dialogView = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_custom_insets, null)

        val inputLeft = dialogView.findViewById<EditText>(R.id.input_left)
        val inputTop = dialogView.findViewById<EditText>(R.id.input_top)
        val inputRight = dialogView.findViewById<EditText>(R.id.input_right)
        val inputBottom = dialogView.findViewById<EditText>(R.id.input_bottom)

        // Set initial values from pending state
        inputLeft.setText((pendingInsetLeft ?: 0).toString())
        inputTop.setText((pendingInsetTop ?: 0).toString())
        inputRight.setText((pendingInsetRight ?: 0).toString())
        inputBottom.setText((pendingInsetBottom ?: 0).toString())

        // Helper to update pending values and UI preview
        fun updatePreview() {
            val l = inputLeft.text.toString().toIntOrNull() ?: 0
            val t = inputTop.text.toString().toIntOrNull() ?: 0
            val r = inputRight.text.toString().toIntOrNull() ?: 0
            val b = inputBottom.text.toString().toIntOrNull() ?: 0

            pendingInsetLeft = l
            pendingInsetTop = t
            pendingInsetRight = r
            pendingInsetBottom = b

            // Live Preview: Set padding on the root view of the Activity
            val root = requireActivity().findViewById<View>(R.id.settings_nav_host)
            root?.setPadding(l, t, r, b)
        }

        // Helper to bind buttons
        fun bindButton(btnId: Int, input: EditText, delta: Int) {
            dialogView.findViewById<View>(btnId).setOnClickListener {
                val current = input.text.toString().toIntOrNull() ?: 0
                val newVal = (current + delta).coerceAtLeast(0)
                input.setText(newVal.toString())
                updatePreview()
            }
        }

        bindButton(R.id.btn_left_minus, inputLeft, -10)
        bindButton(R.id.btn_left_plus, inputLeft, 10)
        bindButton(R.id.btn_top_minus, inputTop, -10)
        bindButton(R.id.btn_top_plus, inputTop, 10)
        bindButton(R.id.btn_right_minus, inputRight, -10)
        bindButton(R.id.btn_right_plus, inputRight, 10)
        bindButton(R.id.btn_bottom_minus, inputBottom, -10)
        bindButton(R.id.btn_bottom_plus, inputBottom, 10)

        // Text Watchers? Maybe overkill, buttons are safer.
        // Let's add simple focus change listener to update preview on manual entry
        val focusListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) updatePreview()
        }
        inputLeft.onFocusChangeListener = focusListener
        inputTop.onFocusChangeListener = focusListener
        inputRight.onFocusChangeListener = focusListener
        inputBottom.onFocusChangeListener = focusListener

        val dialog = MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.custom_insets)
            .setView(dialogView)
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                val l = inputLeft.text.toString().toIntOrNull() ?: 0
                val t = inputTop.text.toString().toIntOrNull() ?: 0
                val r = inputRight.text.toString().toIntOrNull() ?: 0
                val b = inputBottom.text.toString().toIntOrNull() ?: 0

                // PERSIST IMMEDIATELY (Rescue Mode)
                settings.insetLeft = l
                settings.insetTop = t
                settings.insetRight = r
                settings.insetBottom = b
                settings.commit()

                // Update pending to keep UI in sync
                pendingInsetLeft = l
                pendingInsetTop = t
                pendingInsetRight = r
                pendingInsetBottom = b

                checkChanges()
                updateSettingsList()
                dialog.dismiss()

                // Refresh activity to apply padding immediately
                requireActivity().recreate()
            }
            .setNegativeButton(android.R.string.cancel) { dialog, _ ->
                // Revert Preview immediately
                val root = requireActivity().findViewById<View>(R.id.settings_nav_host)
                root?.setPadding(
                    settings.insetLeft, settings.insetTop,
                    settings.insetRight, settings.insetBottom
                )
                // Reset pending to old values
                pendingInsetLeft = settings.insetLeft
                pendingInsetTop = settings.insetTop
                pendingInsetRight = settings.insetRight
                pendingInsetBottom = settings.insetBottom

                dialog.dismiss()
            }
            .create()

        dialog.window?.clearFlags(
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        dialog.show()
    }

    private fun showUiScaleDialog() {
        val context = requireContext()
        val density = context.resources.displayMetrics.density

        val container = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        fun makeRow(labelText: String, initialPercent: Int): Triple<android.widget.TextView, android.widget.SeekBar, android.widget.TextView> {
            val label = android.widget.TextView(context).apply {
                text = labelText
                setPadding(0, (8 * density).toInt(), 0, (4 * density).toInt())
            }
            val seek = android.widget.SeekBar(context).apply {
                // Map 100..150 step 10 -> progress 0..5
                max = 5
                progress = ((initialPercent - 100) / 10).coerceIn(0, 5)
            }
            val value = android.widget.TextView(context).apply {
                text = "$initialPercent%"
                setPadding(0, (4 * density).toInt(), 0, (12 * density).toInt())
            }
            // Update value when seek changes
            seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    val pct = 100 + progress * 10
                    value.text = "$pct%"
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
            })

            return Triple(label, seek, value)
        }

        val homeInitial = pendingUiScaleHomePercent ?: settings.uiScaleHomePercent
        val settingsInitial = pendingUiScaleSettingsPercent ?: settings.uiScaleSettingsPercent

        val (homeLabel, homeSeek, homeValue) = makeRow(getString(R.string.ui_scale_home), homeInitial)
        val (settingsLabel, settingsSeek, settingsValue) = makeRow(getString(R.string.ui_scale_settings), settingsInitial)

        container.addView(homeLabel, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        container.addView(homeSeek, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        container.addView(homeValue, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        container.addView(settingsLabel, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        container.addView(settingsSeek, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        container.addView(settingsValue, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))

        // Wrap content in a ScrollView to ensure content is scrollable on small screens or when large scale is used
        val scroll = android.widget.ScrollView(context).apply {
            isFillViewport = true
            addView(container, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        }

        MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(R.string.ui_scale)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                val newHome = 100 + (homeSeek.progress * 10)
                val newSettings = 100 + (settingsSeek.progress * 10)
                val oldSettings = settings.uiScaleSettingsPercent
                val oldHome = settings.uiScaleHomePercent

                // Persist immediately (similar to Custom Insets behavior)
                settings.uiScaleHomePercent = newHome
                settings.uiScaleSettingsPercent = newSettings
                settings.commit()

                pendingUiScaleHomePercent = newHome
                pendingUiScaleSettingsPercent = newSettings
                checkChanges()
                updateSettingsList()

                dialog.dismiss()

                // If Settings value changed, recreate activity as requested
                if (newSettings != oldSettings) {
                    requireActivity().recreate()
                }
                // If Home UI scale changed, request MainActivity to recreate
                if (newHome != oldHome) {
                    val intent = Intent(MainActivity.ACTION_RECREATE_MAIN).apply {
                        setPackage(requireContext().packageName)
                    }
                    requireContext().sendBroadcast(intent)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        // 取消挂起的防抖保存，避免视图销毁后写入
        saveJob?.cancel()
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        // Refresh settings list when returning from sub-screens (e.g. AutoConnectFragment, DarkModeFragment)
        if (::settingsAdapter.isInitialized) {
            settings = App.provide(requireContext()).settings
            updateSettingsList()
        }
    }

    private fun getKillOnDisconnectConflicts(): List<String> {
        val conflicts = mutableListOf<String>()
        // Only reconnection-related settings conflict with close-on-disconnect.
        // Initial connection settings (auto-connect last session, single USB,
        // self mode, auto-start on USB) should keep working when the car starts.
        if (settings.reopenOnReconnection) {
            conflicts.add(getString(R.string.reopen_on_reconnection_label))
        }
        return conflicts
    }

    private fun showKillOnDisconnectWarning(conflicts: List<String>, hasAutoStartOnBoot: Boolean, hasAutoStartOnScreenOn: Boolean = false) {
        val message = buildString {
            if (conflicts.isNotEmpty()) {
                val conflictList = conflicts.joinToString("\n") { "• $it" }
                append(getString(R.string.kill_on_disconnect_warning, conflictList))
            }
            if (hasAutoStartOnBoot) {
                if (conflicts.isNotEmpty()) append("\n\n")
                append(getString(R.string.kill_on_disconnect_boot_warning))
            }
            if (hasAutoStartOnScreenOn) {
                if (conflicts.isNotEmpty() || hasAutoStartOnBoot) append("\n\n")
                append(getString(R.string.kill_on_disconnect_screen_on_warning))
            }
        }

        var confirmed = false

        val hasDisableableConflicts = conflicts.isNotEmpty()
        val positiveTextRes = if (hasDisableableConflicts) {
            R.string.kill_on_disconnect_disable_and_enable
        } else {
            R.string.kill_on_disconnect_enable_anyway
        }

        val dialog = MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
            .setTitle(R.string.kill_on_disconnect_warning_title)
            .setMessage(message)
            .setPositiveButton(positiveTextRes) { _, _ ->
                confirmed = true
                if (hasDisableableConflicts) {
                    disableKillOnDisconnectConflicts()
                    Toast.makeText(context, getString(R.string.kill_on_disconnect_conflicts_disabled), Toast.LENGTH_LONG).show()
                }
                pendingKillOnDisconnect = true
                checkChanges()
                updateSettingsList()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.show()

        // Disable the positive button and show a countdown
        val positiveButton = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        positiveButton.isEnabled = false
        positiveButton.alpha = 0.4f
        val baseText = getString(positiveTextRes)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var remaining = 4

        val countdownRunnable = object : Runnable {
            override fun run() {
                if (remaining > 0) {
                    positiveButton.text = "$baseText (${remaining}s)"
                    remaining--
                    handler.postDelayed(this, 1000)
                } else {
                    positiveButton.text = baseText
                    positiveButton.isEnabled = true
                    positiveButton.alpha = 1.0f
                }
            }
        }
        handler.post(countdownRunnable)

        dialog.setOnDismissListener {
            handler.removeCallbacks(countdownRunnable)
            if (!confirmed) {
                pendingKillOnDisconnect = false
                checkChanges()
                updateSettingsList()
            }
        }
    }

    private fun disableKillOnDisconnectConflicts() {
        // Only disable reconnection-related settings.
        // Initial connection settings are kept so they work when the car starts.
        settings.reopenOnReconnection = false
    }

    private fun getAutoConnectSummary(): String {
        val order = settings.autoConnectPriorityOrder
        val enabledNames = order.mapNotNull { id ->
            val isEnabled = when (id) {
                Settings.AUTO_CONNECT_LAST_SESSION -> settings.autoConnectLastSession
                Settings.AUTO_CONNECT_SELF_MODE -> settings.autoStartSelfMode
                Settings.AUTO_CONNECT_SINGLE_USB -> settings.autoConnectSingleUsbDevice
                else -> false
            }
            if (isEnabled) {
                when (id) {
                    Settings.AUTO_CONNECT_LAST_SESSION -> getString(R.string.auto_connect_last_session)
                    Settings.AUTO_CONNECT_SELF_MODE -> getString(R.string.auto_start_self_mode)
                    Settings.AUTO_CONNECT_SINGLE_USB -> getString(R.string.auto_connect_single_usb)
                    else -> null
                }
            } else null
        }
        return if (enabledNames.isEmpty()) {
            getString(R.string.auto_connect_all_disabled)
        } else {
            enabledNames.joinToString(" → ")
        }
    }

    private fun showNumericInputDialog(
        title: String,
        message: String?,
        initialValue: Int,
        onConfirm: (Int) -> Unit
    ) {
        val context = requireContext()
        val editView = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(if (initialValue == 0 && title.contains("DPI", true)) "" else initialValue.toString())
        }

        // Use a container to add padding around the EditText
        val container = android.widget.FrameLayout(context)
        val params = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        )
        val margin = (24 * context.resources.displayMetrics.density).toInt()
        params.setMargins(margin, 8, margin, 8)
        container.addView(editView, params)

        val dialog = MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(title)
            .apply { if (message != null) setMessage(message) }
            .setView(container)
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                val newVal = (editView.text.toString().toIntOrNull() ?: 0).coerceAtLeast(0)
                onConfirm(newVal)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.window?.clearFlags(
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        dialog.show()
        editView.requestFocus()
    }

    private fun showTextInputDialog(
        context: Context,
        titleResId: Int,
        initialValue: String,
        onConfirm: (String) -> Unit
    ) {
        val editView = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(initialValue)
        }

        val container = android.widget.FrameLayout(context)
        val params = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        )
        val margin = (24 * context.resources.displayMetrics.density).toInt()
        params.setMargins(margin, 8, margin, 8)
        container.addView(editView, params)

        val dialog = MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(titleResId)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                onConfirm(editView.text.toString())
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.window?.clearFlags(
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        dialog.show()
        editView.requestFocus()
    }
}
