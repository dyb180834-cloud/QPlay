package com.andrerinas.openheadunit.carlife

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.OwnScreenStart

/**
 * CarLife 投屏页：全屏 SurfaceView，承载百度 CarLife H.264 视频流。
 *
 * 与 IcocaProjectionActivity 同构：
 *   - 单独 taskAffinity，切屏不重建 Surface
 *   - SurfaceHolder.Callback 绑定解码器
 *   - Back 键返回首页
 */
class CarLifeProjectionActivity : AppCompatActivity() {

    private lateinit var surfaceView: SurfaceView
    private lateinit var surfaceHost: FrameLayout
    private var surfaceBound = false
    private var lastW = 0
    private var lastH = 0
    private var videoW = 0
    private var videoH = 0

    /** 视频尺寸回调（等比缩放用）；onDestroy 里要摘掉，避免 Activity 泄漏。 */
    private val onVideoSize: (Int, Int) -> Unit = { w, h ->
        videoW = w
        videoH = h
        fitSurfaceToVideo()
    }

    /** 拔线即断开并回首页：用户拔线就是要走了，不该停在"正在连接"界面。 */
    private val usbDetachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                // 无线档不依赖 USB：拔插 U 盘/读卡器都不能杀掉局域网会话。
                if (!App.provide(context).settings.carlifeWired) {
                    AppLog.i("CarLifeProjection: 无线会话忽略 USB 拔出广播")
                    return
                }
                // ★ 2026-12-18：车机 init.rc 周期重启内置 SD 读卡器（067b:2731）时也会
                //   发系统级 DETACHED 广播。不过滤会把健康的 CarLife+ 会话误杀并退回首页
                //   （内核日志实证：手机从未掉线）。只有 AOA 配件（手机）拔出才断开；
                //   广播不带设备信息时保持旧行为兑底。
                val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                }
                if (device != null && !(device.vendorId == 0x18D1 && device.productId in 0x2D00..0x2D05)) {
                    AppLog.i(
                        "CarLifeProjection: USB 拔出广播来自非 AOA 设备 " +
                            "vid=0x${Integer.toHexString(device.vendorId)}:pid=0x${Integer.toHexString(device.productId)} — 忽略，会话保持"
                    )
                    return
                }
                AppLog.i("CarLifeProjection: USB 拔出 — 立即断开并回首页")
                CarLifeManager.disconnect()
                exitToHome()
            }
        }
    }

    /**
     * 方向盘方控 MediaSession：车机系统把方向盘媒体键派给"最近活跃 MediaSession"，
     * 而不是发 MEDIA_BUTTON 广播。没有这个会话，方控按键被车机系统直接消费，到不了手机端。
     * 和 CarLink 的 SteeringWheelKeyForwarder 同构。
     */
    private var mediaSession: MediaSession? = null

    private fun createMediaSession() {
        if (mediaSession != null) return
        val session = MediaSession(applicationContext, "CarLifeSteeringWheel")
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        session.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val event = mediaButtonIntent.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    ?: return super.onMediaButtonEvent(mediaButtonIntent)
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount > 0) return true
                val isDown = event.action == android.view.KeyEvent.ACTION_DOWN
                AppLog.i("CarLifeProjection: MediaSession key code=${event.keyCode} action=${if (isDown) "DOWN" else "UP"}")
                val ok = CarLifePlusBridge.sendHardKey(event.keyCode)
                AppLog.i("CarLifeProjection: MediaSession -> CarLife+ sendHardKey=$event.keyCode -> $ok")
                return ok || super.onMediaButtonEvent(mediaButtonIntent)
            }
        })
        session.setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1.0f)
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .build())
        // 必须 active：系统只把媒体键派给 active 的 MediaSession（dumpsys 里 active=false 时按键不会路由过来）。
        session.isActive = true
        mediaSession = session
        AppLog.i("CarLifeProjection: MediaSession created — 方控按键将被转发到手机端")
    }

    private fun releaseMediaSession() {
        mediaSession?.let {
            it.release()
            mediaSession = null
            AppLog.i("CarLifeProjection: MediaSession released")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 与首页「旋转显示」保持一致（2026-12-03）。
        // 投屏页方向：优先用 Settings.projectionOrientation（默认跟随启动页）。
        com.andrerinas.openheadunit.utils.ScreenOrientationLock.apply(this, projectionScope = true)
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_carlife_projection)
        applySystemBars()

        surfaceView = findViewById(R.id.carlife_surface)
        surfaceView.holder.addCallback(surfaceCallback)
        surfaceHost = findViewById(R.id.carlife_surface_host)
        surfaceHost.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitSurfaceToVideo() }
        CarLifeManager.onVideoSizeUi = onVideoSize

        // 初始化 CarLife SDK
        CarLifeManager.init(applicationContext)
        // 通道跟随启动页 CarLife 小 Tab：无线 = CarLife+ 局域网，有线 = USB AOA。
        val wireless = !App.provide(this).settings.carlifeWired
        AppLog.i("CarLifeProjection: link = ${if (wireless) "wireless" else "usb(AOA)"}")
        // 已连接的会话只补绑 Surface；档位变了才断开按新档位重连。
        if (CarLifeManager.state.value.connected && CarLifeManager.isWirelessMode() != wireless) {
            AppLog.i("CarLifeProjection: 档位变了（wireless=${!wireless} -> $wireless），先断开再按新档位重连")
            CarLifeManager.disconnect()
            CarLifeManager.startConnect(wireless)
        } else if (CarLifeManager.state.value.connected) {
            AppLog.i("CarLifeProjection: 已连接，跳过重连")
            CarLifeManager.ensureWirelessScanning(wireless)
            com.qplay.app.floating.ProjectionRegistry.enter(this)
        } else if (CarLifeManager.isSessionActive()) {
            // 2026-12-29：首页在「7 通道已通、等手机推流」时自动打开本页，此时会话正在跑、
            // 只是还没出首帧；以前这里会再调 startConnect() 把刚建好的 7 条通道整段重启。
            AppLog.i("CarLifeProjection: 会话已在跑（等待推流/建链中），跳过重连，直接补绑 Surface")
            CarLifeManager.ensureWirelessScanning(wireless)
            com.qplay.app.floating.ProjectionRegistry.enter(this)
        } else {
            CarLifeManager.startConnect(wireless)
        }

        // 连接明细状态（2026-12-03）：SDK 的进度消息现在真的能收到了，逐条显示出来。
        // 连接成功后隐藏遮罩，露出 SurfaceView。
        val loading = findViewById<View>(R.id.carlife_loading)
        val statusText = findViewById<android.widget.TextView>(R.id.carlife_status)
        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                CarLifeManager.state.collect { s ->
                    statusText.text = s.message
                    if (s.connected) {
                        loading.visibility = View.GONE
                    } else {
                        loading.visibility = View.VISIBLE
                        // 失败态把进度环停掉，改成一句能看懂的原因，别再假装还在努力。
                        statusText.alpha = if (s.failed) 1f else 0.7f
                        statusText.setTextColor(
                            if (s.failed) 0xFFFF8A80.toInt() else 0xB3FFFFFF.toInt()
                        )
                    }
                    AppLog.i("CarLifeProjection: state connected=${s.connected} progress=${s.progress} msg=${s.message}")
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        CarLifeManager.projectionShown = true
        CarLifeManager.projectionDismissedByUser = false
    }

    override fun onStop() {
        CarLifeManager.projectionShown = false
        maybeCompleteGestureMinimize()
        super.onStop()
    }

    /**
     * 萌驾/奇瑞 ROM 的「下滑」是系统级 moveTaskToBack（最小化当前任务），不经过 BACK 回调——
     * 投屏页在独立 affinity 任务里，被最小化后露出的是下面的 QPlay 主任务（启动页），
     * 要再滑一下才轮到主任务退后台见桌面。
     *
     * 这里识别「非用户退出的最小化」（会话还活着 + 不是主动返回 + 屏幕亮着）：
     * 1. 先置 projectionDismissedByUser=true，抑制 HomeFragment 收集器的自动重开
     *    （否则投屏页马上被弹回来，盖掉下面补发的 HOME，形成「下滑→启动页→又回投屏」的反弹）；
     * 2. 「投屏下滑直达桌面」开着时补发一次 HOME，让用户直接落在桌面。
     * 灭屏导致的 onStop 不算（车机熄火再点火要自动回到投屏画面）。
     */
    private fun maybeCompleteGestureMinimize() {
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        val gestureMinimize = !isFinishing &&
            CarLifeManager.isSessionActive() &&
            !CarLifeManager.projectionDismissedByUser &&
            pm.isInteractive
        if (!gestureMinimize) return
        CarLifeManager.projectionDismissedByUser = true
        AppLog.i("CarLifeProjection: ROM 下滑最小化（非用户退出）→ 抑制自动重开" )
        if (com.qplay.app.floating.ProjectionExit.backToDesktop(this)) return
        AppLog.i("CarLifeProjection: 直达桌面未开 → 停在 QPlay 首页（原行为）")
    }

    /** 旋转显示 / 界面重建：投屏页声明了 configChanges 不会重建，这里重新按视频尺寸做 letterbox。 */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLog.i("CarLifeProjection: onConfigurationChanged orientation=${newConfig.orientation}")
        surfaceHost.post {
            fitSurfaceToVideo()
            // 2026-12-29：宿主方向变了要把新的屏幕尺寸交给会话层判断 —— 若手机仍按旧方向推流
            // （例如投屏页启动瞬间先按默认横屏量了一次、随后才锁到竖屏），这里会触发整段重连
            // 按新方向重新协商，避免画面带着黑边一直不恢复。
            val hw = surfaceHost.width
            val hh = surfaceHost.height
            if (surfaceBound && hw > 0 && hh > 0) {
                CarLifeManager.bindSurface(surfaceView.holder.surface, hw, hh)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    /**
     * 投屏页的系统栏与内容边距统一交给 [com.andrerinas.openheadunit.utils.SystemUI.apply]，
     * 让「全屏模式」与「屏幕边距」设置对 CarLife 投屏页也真正生效（issue #5）。
     * 之前本页没有任何全屏处理，导致顶部系统栏占位、画面被压到 1024×540、触摸坐标基准与实际画面不一致。
     */
    private fun applySystemBars() {
        val root: View = findViewById(android.R.id.content)
        val mode = App.provide(this).settings.fullscreenMode
        com.andrerinas.openheadunit.utils.SystemUI.apply(window, root, mode)
        val immersive = mode == com.andrerinas.openheadunit.utils.Settings.FullscreenMode.IMMERSIVE ||
            mode == com.andrerinas.openheadunit.utils.Settings.FullscreenMode.IMMERSIVE_WITH_NOTCH
        if (immersive && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
    }

    override fun onResume() {
        super.onResume()
        // 通道跟随启动页偏好；无线档只需保持发现，有线档等 AOA 泵。
        val wireless = !App.provide(this).settings.carlifeWired
        CarLifeManager.ensureWirelessScanning(wireless)
        // 监听拔线：立即断开回首页，不停在"正在连接"界面。
        registerReceiver(usbDetachReceiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED))
        // 创建 MediaSession：车机系统把方向盘媒体键派给"最近活跃 MediaSession"。
        createMediaSession()
        // ★ 方控放行位跟着页面生命周期走（同 IcocaProjectionActivity）：本页可见期间置 1，
        //   让微车流 HardKeyServiceImpl 不再自己切歌；离开立即还原（全局位会隐藏状态栏）。
        runCatching { App.provide(this).cheryCanKeyBridge.notifyProjectionPageVisible(true) }
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(usbDetachReceiver) } catch (_: Exception) {}
        releaseMediaSession()
        // ★ 方控放行位还原：桌面状态栏必须回来（见 CheryCanKeyBridge）。
        runCatching { App.provide(this).cheryCanKeyBridge.notifyProjectionPageVisible(false) }
    }

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val w = holder.surfaceFrame.width()
            val h = holder.surfaceFrame.height()
            AppLog.i("CarLifeProjection: surfaceCreated ${w}x${h}")
            // 2026-12-29：上报给手机协商的「车机屏幕尺寸」必须是整个宿主区域（surfaceHost），
            // 不能用 SurfaceView 自身尺寸 —— 一旦按视频比例 letterbox，SurfaceView 比屏幕小，
            // 把缩小后的尺寸回传给手机只会让它继续按错误比例编码（两侧黑边永远消不掉）。
            val hostW = surfaceHost.width.takeIf { it > 0 } ?: w
            val hostH = surfaceHost.height.takeIf { it > 0 } ?: h
            CarLifeManager.bindSurface(holder.surface, hostW, hostH)
            surfaceBound = true
            lastW = w
            lastH = h
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            AppLog.i("CarLifeProjection: surfaceChanged ${w}x${h}")
            if (w <= 0 || h <= 0) {
                return
            }
            // ★ 2026-12-03：旋转不重建只回调 surfaceChanged，方向变了必须重绑（由 CarLifeManager
            //   判断「协商方向 ↔ 屏幕方向」不一致并整段重连，补发 0x18007 对端不认）。
            //   只是同方向的尺寸变化（等比缩放留蓝边）不动解码器，否则会反复重建 Surface 冲突。
            val orientationChanged = surfaceBound && (w > h) != (lastW > lastH)
            val resized = w != lastW || h != lastH
            if (!surfaceBound || orientationChanged) {
                lastW = w
                lastH = h
                surfaceBound = true
                val hostW = surfaceHost.width.takeIf { it > 0 } ?: w
                val hostH = surfaceHost.height.takeIf { it > 0 } ?: h
                CarLifeManager.bindSurface(holder.surface, hostW, hostH)
            } else if (resized) {
                lastW = w
                lastH = h
                AppLog.i("CarLifeProjection: surface resized ${w}x${h}（方向未变，解码器保持运行）")
            }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            AppLog.i("CarLifeProjection: surfaceDestroyed")
            CarLifeManager.unbindSurface()
            surfaceBound = false
            lastW = 0
            lastH = 0
        }
    }

    /**
     * 方向盘方控的 KeyEvent 通道：车机（Chery wecarflow）把方控媒体键注入前台窗口的
     * input 管道（dmesg 实证：adb input keyevent 注入的键落在 dispatchKeyEvent，
     * MediaSession 路由收不到）。CarLink 投屏页靠同构的 dispatchKeyEvent 收键，
     * CarLife+ 投屏页此前没重写它，方控按键到不了手机端。
     * 转发走 CommManager.sendKey：CarLife+ 会话活跃时它直接转 sendHardKey（0x68008），
     * 与 MediaSession 路径共用同一管道，由上层处理重复。
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            AppLog.i(
                "CarLifeProjection raw key: code=${event.keyCode} repeat=${event.repeatCount} " +
                        "inWhitelist=${event.keyCode in FORWARDED_KEY_CODES}"
            )
        }
        val isDown = event.action == KeyEvent.ACTION_DOWN
        if ((isDown || event.action == KeyEvent.ACTION_UP) && event.keyCode in FORWARDED_KEY_CODES) {
            val forwarded = App.provide(this).commManager.sendKey(
                event.keyCode,
                isDown,
                event.downTime,
                "projection"
            )
            if (forwarded) return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** 触摸事件回传到手机端。 */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // 2026-12-29：Activity 收到的是窗口坐标；SurfaceView 按视频比例居中 letterbox 时
        // 比窗口小且带偏移，必须换算成 SurfaceView 本地坐标，否则点击整体偏移
        // （用户实测：点「暂停播放」命中「上一曲」、点「下一曲」命中「暂停播放」）。
        val sv = surfaceView
        val vw = sv.width
        val vh = sv.height
        if (vw > 0 && vh > 0) {
            val loc = IntArray(2)
            sv.getLocationInWindow(loc)
            val lx = ev.x - loc[0]
            val ly = ev.y - loc[1]
            // 点在黑边上（SurfaceView 之外）不往手机传，避免把边缘点误当成 (0,0) 附近。
            if (lx >= 0f && ly >= 0f && lx < vw && ly < vh) {
                CarLifeManager.sendTouchEvent(ev, lx, ly, vw, vh)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onBackPressed() {
        if (com.qplay.app.floating.ProjectionExit.backToDesktop(this)) return
        exitToHome()
    }

    /** 回首页但**保持会话**（断开连接改到启动页做，2026-12-03 用户要求）。 */
    private fun exitToHome() {
        // 用户主动返回：首页不要再自动把投屏页弹回来（2026-12-29）。
        CarLifeManager.projectionDismissedByUser = true
        val intent = Intent(this, com.andrerinas.openheadunit.main.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        OwnScreenStart.start(this, intent)
        finish()
    }

    /** 视频等比缩放居中，多出来的部分露蓝色底（旋转后不留黑边/不压扁）。 */
    private fun fitSurfaceToVideo() {
        if (videoW <= 0 || videoH <= 0) {
            return
        }
        val hostW = surfaceHost.width
        val hostH = surfaceHost.height
        if (hostW <= 0 || hostH <= 0) {
            return
        }
        val scale = minOf(hostW.toFloat() / videoW, hostH.toFloat() / videoH)
        val w = Math.round(videoW * scale)
        val h = Math.round(videoH * scale)
        val lp = surfaceView.layoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            surfaceView.layoutParams = lp
            AppLog.i("CarLifeProjection: letterbox ${videoW}x${videoH} -> ${w}x${h} (host ${hostW}x${hostH})")
        }
    }

    override fun onDestroy() {
        com.qplay.app.floating.ProjectionRegistry.leave(this)
        releaseMediaSession()
        // 兑底：少数路径可能跳过 onPause（进程被杀前），这里再还原一次放行位（幂等）。
        runCatching { App.provide(this).cheryCanKeyBridge.notifyProjectionPageVisible(false) }
        // 摘掉视频尺寸回调，避免静态单例持有已销毁的 Activity。
        if (CarLifeManager.onVideoSizeUi === onVideoSize) {
            CarLifeManager.onVideoSizeUi = null
        }
        super.onDestroy()
        // 只解绑 Surface，不停会话：断开连接在启动页控制（2026-12-03 用户要求）。
        CarLifeManager.unbindSurface()
        AppLog.i("CarLifeProjection: onDestroy")
    }

    companion object {
        /** Keys the steering wheel / hardware buttons drive on the phone. Back excluded. */
        private val FORWARDED_KEY_CODES = setOf(
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_HEADSETHOOK
        )

        fun intent(context: android.app.Activity): Intent =
            Intent(context, CarLifeProjectionActivity::class.java)
    }
}
