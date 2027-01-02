package com.andrerinas.openheadunit.main

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.navigation.fragment.NavHostFragment
import android.content.res.Configuration
import android.os.Build
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.utils.LocaleHelper
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.UiAutoScale
import com.andrerinas.openheadunit.utils.SystemUI

class SettingsActivity : BaseActivity() {

    override fun attachBaseContext(newBase: Context) {
        // 2026-12-05：设置页（SettingsActivity 独立进程窗口）同样按屏幕自动缩放，
        // 手动 uiScaleSettingsPercent 乘在自动系数上（与首页 uiScaleHomePercent 各自独立）。
        val settings = Settings(newBase)
        val wrapped = LocaleHelper.wrapContext(newBase)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            super.attachBaseContext(UiAutoScale.wrapContext(wrapped, settings.uiScaleSettingsPercent))
        } else {
            super.attachBaseContext(wrapped)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val appSettings = Settings(this)
        val isNightActive = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (appSettings.appTheme == Settings.AppTheme.EXTREME_DARK ||
            (appSettings.useExtremeDarkMode && isNightActive)) {
            theme.applyStyle(R.style.ThemeOverlay_ExtremeDark, true)
        } else if (appSettings.useGradientBackground) {
            theme.applyStyle(R.style.ThemeOverlay_GradientBackground, true)
        }

        theme.applyStyle(R.style.ThemeOverlay_DiAutoSettings, true)
        setContentView(R.layout.activity_settings)

        val navHostFragment = supportFragmentManager.findFragmentById(R.id.settings_nav_host) as NavHostFragment
        val navController = navHostFragment.navController

        // 0.1.0：设置入口直接进入预览 A+ 版式的设置页（左分类导航 + 基本/高级页签），
        // 原设置根页（DriveSettingsFragment）的入口已合并进「应用」分类。
        val navGraph = navController.navInflater.inflate(R.navigation.nav_graph)
        navGraph.startDestination = R.id.settingsFragment
        navController.graph = navGraph

        // Open a specific sub-screen when requested (e.g. from the onboarding wizard),
        // otherwise restore the sub-screen after recreate() (e.g. theme change from DarkModeFragment)
        val requestedDestination = intent?.getIntExtra(EXTRA_DESTINATION, 0) ?: 0
        val restoredDestination = if (requestedDestination != 0) requestedDestination
            else savedInstanceState?.getInt(KEY_CURRENT_DESTINATION, 0) ?: 0
        if (restoredDestination != 0 && restoredDestination != R.id.settingsFragment) {
            try {
                navController.navigate(restoredDestination)
            } catch (_: Exception) {}
        }

        val root = findViewById<View>(R.id.settings_nav_host)
        SystemUI.apply(window, root, appSettings.fullscreenMode)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val navHostFragment = supportFragmentManager.findFragmentById(R.id.settings_nav_host) as? NavHostFragment
        val currentDest = navHostFragment?.navController?.currentDestination?.id ?: 0
        outState.putInt(KEY_CURRENT_DESTINATION, currentDest)
    }

    companion object {
        private const val KEY_CURRENT_DESTINATION = "current_nav_destination"
        // Optional destination id to open directly on launch (e.g. R.id.darkModeFragment).
        const val EXTRA_DESTINATION = "extra_destination"
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val appSettings = Settings(this)
            val root = findViewById<View>(R.id.settings_nav_host)
            SystemUI.apply(window, root, appSettings.fullscreenMode)
        }
    }
}
