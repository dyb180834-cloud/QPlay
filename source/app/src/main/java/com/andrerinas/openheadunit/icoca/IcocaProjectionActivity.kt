package com.andrerinas.openheadunit.icoca

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.main.MainActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.OwnScreenStart
import com.andrerinas.openheadunit.utils.SystemHome
import com.qplay.app.IccoaManager
import kotlinx.coroutines.launch

/**
 * Full-screen host for the ICCOA CarLink phone stream.
 *
 * The ICCOA SDK does not decode video itself — it hands the H.264 stream to a Surface supplied via
 * `UCarAdapter.startCast(surface, w, h)`. This activity exists purely to own that surface.
 *
 * There is no button on this screen, and that is deliberate: a full-screen mirror must not carry an
 * affordance that can swallow mirror taps. Leaving the mirror is done with the car's Back key
 * (to QPlay's home) or the phone's own Home ([IcocaBridge.carHomeRequested]); disconnecting lives
 * on the standby screen.
 *
 * It does not reuse `AapProjectionActivity`: that one is wired into the Android Auto session, and
 * QPlay never opens an AA session, so all of its branches would be unreachable.
 */
class IcocaProjectionActivity : AppCompatActivity() {

    /** 是否已用真实尺寸绑过一次 Surface（见 surfaceCreated 里的兜底绑定）。 */
    private val surfaceBound = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Kept as a field so `onStart` can re-bind the same surface (see below). */
    private lateinit var surfaceView: SurfaceView

    /** Same reason as [surfaceView]; the holder callbacks and `onStart` both need it. */
    private lateinit var bridge: IcocaBridge

    /**
     * 本页所有延时任务的落点。
     *
     * 刻意不用 `View.postDelayed`：View 用的是窗口共享 Handler，`onDestroy` 里没法只清掉本页那些
     * （`View.removeCallbacks(null)` 是 no-op）。统一挂这里，销毁时一次清空。
     */
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 绑定代次。每次 `surfaceChanged`/`surfaceCreated`/`surfaceDestroyed` 自增，
     * 让那些「延迟兜底绑定」自动作废 —— 否则兜底会在终态已经绑好之后再来一次多余的换面。
     */
    private var bindGeneration = 0

    /** 上次记录过的 surfaceChanged 尺寸（同尺寸重复回调不再落日志，见 surfaceChanged）。 */
    private var lastLoggedSurfaceW = -1
    private var lastLoggedSurfaceH = -1

    /** 占位图当前是否显示中（避免重复淡出 / 重复探测）。 */
    private var placeholderShown = false

    /**
     * 出画探测是否在进行中。
     *
     * 只有占位图盖着时才有意义 —— 撤掉占位图的同一瞬间就置 false，
     * 于是已经在飞的 {@code PixelCopy} 回调回来时不会再碰任何 View。
     */
    private var probing = false

    /** 探一次：缩略图里有内容就撤占位图，没有就到下一周期再探。 */
    private val probeRunnable = Runnable { runProbe() }

    /**
     * 回前台后「主动重绑」：Surface 熬过了这次切页（不会有 `surfaceCreated/Changed`）时，
     * 解码器还停在 SDK 的 dummy 面上，必须主动绑一次，否则画面永远不回来。
     *
     * <p><b>它必须能在离开时取消</b>（见 [onPause]），且执行时页面必须真的在前台。否则会出现
     * 这条链路（实测日志）：离开后 700ms 它在后台 `startCast` → 紧接着 `surfaceDestroyed`
     * 见「已投屏且未暂停」→ 对已失效的 Surface 再 `pauseCast(false)` → 失败即 `hasError`
     * → 下次进来 SDK 重建解码器等 SPS/PPS + 关键帧；手机此时不出帧，车机就笼在一帧不动的画面上。
     */
    private val resumeRebindRunnable = Runnable {
        if (!pageResumed) {
            AppLog.i("ICCOA projection: 页面已不在前台 → 放弃本次重绑（不在后台重启投屏）")
            return@Runnable
        }
        val surface = surfaceView.holder?.surface
        if (surface?.isValid == true) {
            // 优先用 Surface 真实像素尺寸：View 未测量完时 width/height 是 0，
            // 传 0 会让 UIBC 触摸坐标基准整个失效。
            val size = resolveBindSize(surfaceView.width, surfaceView.height)
            bridge.resumeCastingIfStillPaused(surface, size[0], size[1])
        }
    }

    /** 页面是否处于「已 resume」状态 —— 只有这时才允许重绑/重启投屏。 */
    private var pageResumed = false

    /**
     * 连续「探测不到内容」的次数：驱动日志节流与 [STUCK_RESTART_PROBES] 那一次自救。
     *
     * 这条链没有次数上限，失效形态是静默的：某个 ROM 的 {@code PixelCopy} 若对
     * {@code SurfaceView} 永远返回全黑缩略图，占位图会一直盖着实时画面而日志一行都没有。
     * 所以按「每 [PROBE_LOG_EVERY] 次」打一条，现场至少能看出「探到了但没内容」。
     */
    private var emptyProbes = 0

    /**
     * 此刻该用哪个尺寸去绑 Surface：取「此刻」的真实值，而不是回调当时的快照
     * （兜底是延时执行的，那时 Surface 早已是终态；用旧快照会多换一次输出面、多等一个关键帧）。
     * 取值顺序见 `SurfaceBindPolicy.pickFallbackSize`。
     *
     * @param cbW/cbH 当初那条回调给的尺寸（最后兜底用）
     */
    private fun resolveBindSize(cbW: Int, cbH: Int): IntArray {
        val frame = surfaceView.holder?.surfaceFrame
        return bridge.pickFallbackSurfaceSize(
            frame?.width() ?: 0,
            frame?.height() ?: 0,
            surfaceView.width,
            surfaceView.height,
            cbW,
            cbH,
        )
    }

    /**
     * 把投屏 Surface 标记成「固定帧率的视频源」（API 30+）。
     *
     * iCAR03 实测：手机推来的帧合成到屏上时约 20% 的帧整整晚一个 vsync
     * （16.7ms 与 33.3ms 交替出现），观感就是有规律地「顿一下」。不给提示时
     * SurfaceFlinger 只把这块层当普通应用层，合成时机跟它自己的调度走；标成固定帧率
     * 视频源后，合成器按内容节奏挑 vsync，这种成串的抖动会收敛。
     */
    private fun advertiseFrameRate(surface: android.view.Surface) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        // 与请求给手机的 cast_fps 保持一致：设 30 时别让合成器按 60 空转。
        val targetFps = App.provide(this).settings.castFps.coerceIn(15, 60).toFloat()
        runCatching {
            surface.setFrameRate(targetFps, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
        }.onFailure { AppLog.v("ICCOA projection: setFrameRate($targetFps) 失败: $it") }
    }

    /** 统一的绑定入口：只在这里打日志和置位，避免三条路径各写一遍。 */
    private fun bindSurface(surface: android.view.Surface, w: Int, h: Int, reason: String) {
        if (w <= 0 || h <= 0) {
            AppLog.w("ICCOA projection: 忽略 ${w}x$h 的绑定（尺寸无效，reason=$reason）")
            return
        }
        AppLog.i("ICCOA projection: 绑定 ${w}x$h（$reason）")
        surfaceBound.set(true)
        advertiseFrameRate(surface)
        bridge.setSurface(surface, w, h)
        // 尺寸与缓存帧不一致时 setSurface 已作废缓存，占位图必须立刻撤掉，否则是对着错位画面操作。
        if (placeholderShown && bridge.lastFrame() == null) hideLastFramePlaceholder(fade = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 首页「旋转显示」锁定的方向必须同样作用到投屏页（2026-12-03）：投屏页若跟随系统，
        // 手机横放 / 车机竖屏时画面和触摸坐标系会对不上（UIBC 偏移）。
        // 投屏页方向：优先用 Settings.projectionOrientation（默认跟随启动页）。
        com.andrerinas.openheadunit.utils.ScreenOrientationLock.apply(this, projectionScope = true)
        AppLog.i("ICCOA projection: onCreate ${Integer.toHexString(System.identityHashCode(this))}")
        // A projection session can run for a long time; never let the panel sleep mid-drive.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_icoca_projection)
        applySystemBars()

        val bridge = App.provide(this).icocaBridge
        this.bridge = bridge
        // 页面方向以「协商画布」为准（2026-12-05）：projectionOrientation 与画布用的
        // screenOrientation 可能分叉，只信设置会把竖屏画面塞进横屏 Surface。
        followCanvasOrientation()
        surfaceView = findViewById(R.id.icoca_surface)
        surfaceView.holder.addCallback(
            object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    // 这里不绑：此刻 View 尚未按最终方向测量完，绑上去会先挂一个错误尺寸再重挂。
                    // surfaceChanged 正常会紧跟着来。
                    AppLog.i("ICCOA projection: surfaceCreated — waiting for surfaceChanged to bind")
                    surfaceBound.set(false)   // 新 Surface 每次都要重置，否则二次进入后兜底失效
                    val generation = ++bindGeneration
                    // 保险：真机上也见过 surfaceChanged 不来（个别 ROM 尺寸没变时只回调 created）。
                    ui.postDelayed({
                        if (generation == bindGeneration && !surfaceBound.get()) {
                            // 不能直接用 surfaceView.width/height：View 可能还没测量完（=0）。
                            val size = resolveBindSize(0, 0)
                            if (size[0] > 0 && size[1] > 0) {
                                AppLog.w("ICCOA projection: no surfaceChanged — binding ${size[0]}x${size[1]} from surfaceCreated")
                                bindSurface(holder.surface, size[0], size[1], "surfaceCreated 兜底")
                            } else {
                                // 连 surfaceFrame 都还是 0（多发生在刚创建就被压后台）：再给一次机会。
                                AppLog.w("ICCOA projection: surfaceCreated 兜底尺寸仍无效 → 稍后重试一次")
                                ui.postDelayed({
                                    if (generation == bindGeneration && !surfaceBound.get()) {
                                        val retry = resolveBindSize(0, 0)
                                        if (retry[0] > 0 && retry[1] > 0) {
                                            AppLog.w("ICCOA projection: 重试兜底绑定 ${retry[0]}x${retry[1]}")
                                            bindSurface(holder.surface, retry[0], retry[1], "surfaceCreated 兜底（重试）")
                                        }
                                    }
                                }, BIND_SIZE_RETRY_MS)
                            }
                        }
                    }, SURFACE_BIND_FALLBACK_MS)
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    // 降噪：个别 ROM 会在会话期间反复回调同尺寸的 surfaceChanged（实测 10 分钟 71 次），
                    // 逐次记录会把额度耗在重复行上。同尺寸只记第一次，尺寸变化照常记。
                    if (width != lastLoggedSurfaceW || height != lastLoggedSurfaceH) {
                        lastLoggedSurfaceW = width
                        lastLoggedSurfaceH = height
                        AppLog.i("ICCOA projection: surfaceChanged ${width}x$height")
                    }
                    if (bridge.shouldDeferSurfaceBind(width, height)) {
                        // 旋转过渡态：两次回调（先竖后横）若都绑，就是短时间内换两次输出面，
                        // 每换一次都要等一个关键帧。判据见 SurfaceBindPolicy。
                        AppLog.i("ICCOA projection: ${width}x$height 不适合立即绑定（无效尺寸或旋转过渡态）→ 先不绑，等终态尺寸")
                        val generation = ++bindGeneration
                        ui.postDelayed({
                            if (generation == bindGeneration && !surfaceBound.get()) {
                                val size = resolveBindSize(width, height)
                                AppLog.w("ICCOA projection: 过渡态之后没有终态回调 → 用 ${size[0]}x${size[1]} 兜底绑定")
                                bindSurface(holder.surface, size[0], size[1], "过渡态兜底")
                            }
                        }, ORIENTATION_SETTLE_MS)
                        return
                    }
                    ++bindGeneration   // 终态尺寸到了：作废上面两个兜底
                    // 每次真实尺寸变化都要重绑，否则 SDK 仍持有已失效的 Surface 引用。
                    // width/height 是 Surface 真实像素，同时是 UIBC 坐标基准 —— 传协商尺寸会让触摸偏移。
                    bindSurface(holder.surface, width, height, "surfaceChanged")
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    AppLog.i("ICCOA projection: surfaceDestroyed")
                    surfaceBound.set(false)
                    ++bindGeneration
                    // 必须在这里重置投屏状态：否则切回时同尺寸不会重绑 —— 有声无画。
                    bridge.onSurfaceDestroyed()
                }
            }
        )

        // 反向控制：车机屏幕 → 手机（ICCOA 的 UIBC 通道）。
        // 必须返回 true 锁定整个手势 —— 否则 ACTION_DOWN 之后收不到 MOVE/UP，拖拽与长按会失效。
        // 坐标是 View 内像素，与 setSurface 传下去的 Surface 尺寸同坐标系。
        surfaceView.setOnTouchListener { _, event ->
            bridge.sendTouch(event)
            true
        }

        if (bridge.state.value.phase == IcocaBridge.Phase.Connected) {
            // Created while the session is already live (auto-open on connect): the first frame is
            // still on its way, so show the app's own "restoring" state instead of a black page.
            armResumeState()
        }

        // Back = 离开投屏回到 QPlay 首页（那里才有连接状态与「断开连接」）。
        // 不下发给手机：司机按车机返回键的预期是退出投屏。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (com.qplay.app.floating.ProjectionExit.backToDesktop(this@IcocaProjectionActivity)) return
                dismissedByUser = true
                AppLog.i("ICCOA projection: back pressed — QPlay home (activity kept)")
                // 本页独占任务（见清单），因此只是被 stop：实例、Surface 与解码器都留着，回来即恢复。
                OwnScreenStart.start(
                    this@IcocaProjectionActivity,
                    Intent(this@IcocaProjectionActivity, MainActivity::class.java)
                )
            }
        })

        // 断开即销毁：这个收集器刻意放在 repeatOnLifecycle 之外 —— 本页可能正被压在后台，
        // 只在 STARTED 时收就会漏掉「会话结束」，断开后投屏页会留在自己的任务里。
        lifecycleScope.launch {
            bridge.state.collect { state ->
                // Idle = 链路还没启动（初始值）；Disconnected = 会话真的被结束了；
                // AwaitingUsb = 有线档拔线后车机转「等插回」（0.2.9.1）—— 三种都不该留着本页。
                // 漏掉 AwaitingUsb 会复现 0.2.7 修过的假死：页面留在原地、提示「正在连接手机…」，
                // 而车机此刻已经静默，什么都不会再来 —— 必须跟另外两态一样退出本页，
                // 下次插回（新会话 Connected）由 MainActivity 自动重开投屏。
                if (state.phase == IcocaBridge.Phase.Disconnected ||
                    state.phase == IcocaBridge.Phase.Idle ||
                    state.phase == IcocaBridge.Phase.AwaitingUsb
                ) {
                    AppLog.i("ICCOA projection: session ended (${state.phase}) — closing")
                    finish()
                }
            }
        }

        // 视频方向跟随（2026-12-05）：车载热点模式下手机未必按我们声明的画布编码，横屏画面
        // 落进竖屏 Surface 就会被拉伸（用户反馈「横屏挤在竖屏里」）。SDK 会把真实视频宽高带给
        // IccoaManager.onAppStateChanged，这里据此把本页转成同一方向 —— 竖屏就是竖屏、横屏就是
        // 横屏。清单里本页声明了 orientation 的 configChanges，转屏不会重建页面。
        lifecycleScope.launch {
            bridge.videoSize.collect { size ->
                if (size != null) followVideoOrientation(size[0], size[1])
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    bridge.state.collect { state ->
                        val connected = state.phase == IcocaBridge.Phase.Connected
                        findViewById<View>(R.id.icoca_hint)?.visibility =
                            if (connected) View.GONE else View.VISIBLE
                        if (!connected) {
                            findViewById<View>(R.id.icoca_resuming)?.visibility = View.GONE
                            // 会话不在了就必须连占位图一起撤掉：缓存那侧此刻已经作废，
                            // 不会再有新画面来顶掉它，留着就是给别人看上一轮会话的残留。
                            // 异常断连（阶段回到「广播中」）不会销毁本页，这条是唯一的收口。
                            hideLastFramePlaceholder(fade = false)
                        }
                    }
                }
                launch {
                    // 解码器已重新挂面：首帧还要一会儿，故延时撤恢复态。
                    // 占位图不走这条时间线 —— 它自己会等 [probeRunnable] 探测到真出画才撤。
                    bridge.castStarted.collect {
                        findViewById<View>(R.id.icoca_resuming)?.let { overlay ->
                            ui.postDelayed({ overlay.visibility = View.GONE }, RESUME_HOLD_MS)
                        }
                    }
                }
                launch {
                    // 手机端按 Home：SDK 上报 UCAR_DEVICE_GO_TO_HOME，车机跟着回桌面。
                    // 会话保持运行 —— 只是换屏，音频继续，点图标可直接回投屏。
                    // 哪些上报算「真的回了桌面」由 IcocaBridge 里的 PhoneGoHomePolicy 判定：手机会在
                    // 车机每次换面后约 1~2 秒回声一次，这里收到的已经是筛过的。
                    bridge.carHomeRequested.collect {
                        AppLog.i("ICCOA projection: phone went home — car home (activity kept)")
                        resumeStatePending = true
                        // 刻意不 finish：回来复用同一个 SurfaceView，只有断连才销毁本页。
                        SystemHome.go(this@IcocaProjectionActivity)
                    }
                }
            }
        }
    }

    /**
     * Steering wheel media keys are driven on the phone while the mirror owns the screen.
     *
     * Back is deliberately *not* in this set: it leaves the mirror (see the Back callback above).
     * Volume is absent too — the head unit owns it.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // iCAR03 方控排查：按下即记录原始键码（含未在转发白名单内的），上车用
        // `adb logcat -s QPlay` 一眼看出 WeCar ROM 到底发了什么键码。
        if (event.action == KeyEvent.ACTION_DOWN) {
            AppLog.i(
                "Projection raw key: code=${event.keyCode} repeat=${event.repeatCount} " +
                        "inWhitelist=${event.keyCode in FORWARDED_KEY_CODES}"
            )
        }
        // 只翻译真正的按下/抬起：ACTION_MULTIPLE 之类的残留动作若被当成「抬起」，会去清掉
        // MediaKeyMap 里为本次按下保存的键值缓存，给手机多发一个相反的 UP。
        val isDown = event.action == KeyEvent.ACTION_DOWN
        if ((isDown || event.action == KeyEvent.ACTION_UP) && event.keyCode in FORWARDED_KEY_CODES) {
            val forwarded = App.provide(this).commManager.sendKey(
                event.keyCode,
                isDown,
                event.downTime,
                "projection"
            )
            // Consumed once the phone took it; otherwise let the framework handle it.
            if (forwarded) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        AppLog.i("ICCOA projection: onStart ${Integer.toHexString(System.identityHashCode(this))}")
        isForeground = true
        dismissedByUser = false
        // 回来先拿最后一帧占位：Surface 重建后内容是空白的，解码器要等手机推来下一个可解码帧才出画。
        val hasPlaceholder = showLastFramePlaceholder()
        // 「手机回桌面」那条路刻意退回文字遮罩：手机停在自己的 launcher 上几乎不出帧，
        // 首帧可能要好几秒；没有占位图时才需要它（有占位图时遮罩会盖住画面）。
        // 普通的 BACK 往返不盖遮罩：那条路手机正在出帧，而遮罩会吃掉司机的触摸。
        if (resumeStatePending) {
            resumeStatePending = false
            if (!hasPlaceholder) armResumeState()
        }
    }

    /**
     * 用缓存的最后一帧铺满屏幕，挡住 Surface 重建到首帧到达之间的空窗。
     *
     * @return 是否真的显示了（没有缓存帧 / 已过期则返回 false，调用方应退回文字遮罩）
     */
    private fun showLastFramePlaceholder(): Boolean {
        // 已经盖着了就别再 arm 一次，否则会把淡出计时器一起重置。
        if (placeholderShown) return true
        val bmp = bridge.lastFrame() ?: return false
        if (bmp.isRecycled) return false
        val view = findViewById<ImageView>(R.id.icoca_last_frame) ?: return false
        AppLog.i("ICCOA projection: 用最后一帧占位 ${bmp.width}x${bmp.height}")
        // 上一次淡出可能还在跑（快进快出时），其收尾回调会把 view 设 GONE 并清图 ——
        // 不先 cancel，刚放上的这张会被那次动画连带撤掉。
        view.animate().cancel()
        view.setImageBitmap(bmp)
        view.alpha = 1f
        view.visibility = View.VISIBLE
        // 登记「正在显示」：缓存这才知道这张位图还不能回收。
        bridge.setLastFrameDisplayed(true)
        placeholderShown = true
        startProbe()
        return true
    }

    /**
     * 周期性探测投屏 Surface 是否已经真的出画。
     *
     * <p><b>为什么不能用定时器</b>：占位图盖着的是一张纯黑的空白 Surface，手机侧不出帧就永远
     * 不会有画面。定时撤掉等于「到点必定黑屏」，无论首帧此前到没到。
     * 判据只能是「Surface 上真的有内容了」。
     */
    private fun startProbe() {
        ui.removeCallbacks(probeRunnable)
        probing = true
        emptyProbes = 0
        // 第一探刻意延后（比轮询间隔更长，见 [FIRST_PROBE_DELAY_MS]）：刚回来时 Surface 有可能
        // 还在被系统回收、重建，此刻探到的是旧 Surface 上残留的画面，撤掉占位图就会正好露出
        // 随后那张空白 Surface —— 而且这条路上探测链会就此终止，之后再也不会撤图。
        ui.postDelayed(probeRunnable, FIRST_PROBE_DELAY_MS)
    }

    private fun stopProbe() {
        probing = false
        ui.removeCallbacks(probeRunnable)
    }

    private fun runProbe() {
        if (!probing) return
        // 刻意不设探测次数上限：手机息屏 / 停在桌面时缩略图会一直是空的，那正是「没有新帧就
        // 一直留着最后一帧」要覆盖的场景。代价是手机真在播全黑画面时占位也不会撤 —— 两种情形
        // 在本判据下无法区分，留着更体面。
        bridge.probeSurfaceContent(surfaceView, IccoaManager.ContentProbe { hasContent ->
            // 探测是异步的：结果落地时占位图可能已经被撤掉（页面 stop / destroy / 会话结束），
            // 那时一个 View 都不要再碰。
            if (!probing) return@ContentProbe
            if (hasContent) {
                AppLog.i("ICCOA projection: 探测到 Surface 已出画 → 撤掉最后一帧占位")
                onPictureBack()
            } else {
                emptyProbes++
                if (emptyProbes == 1 || emptyProbes % PROBE_LOG_EVERY == 0) {
                    AppLog.w("ICCOA projection: 第 $emptyProbes 次探测仍无画面 → 继续保留最后一帧占位")
                }
                // 兜底自救：连续 STUCK_RESTART_PROBES 个周期没画面，说明解码器多半挂在一张
                // 已失效 / 已换成 dummy 的输出面上（见 forceRestartCast）。占位图盖着，用户看不到闪。
                if (emptyProbes == STUCK_RESTART_PROBES) {
                    val rebound = bridge.forceRestartCast()
                    AppLog.w("ICCOA projection: 连续 $emptyProbes 个周期无画面 → 主动重绑输出面"
                            + if (rebound) "已发起" else "失败（Surface 不可用，等 surfaceChanged）")
                }
                ui.postDelayed(probeRunnable, PROBE_INTERVAL_MS)
            }
        })
    }

    /** 画面真的回来了：恢复态遮罩与最后一帧占位一起撤掉，交回实时画面。 */
    private fun onPictureBack() {
        findViewById<View>(R.id.icoca_resuming)?.visibility = View.GONE
        hideLastFramePlaceholder(fade = true)
    }

    /**
     * 撤掉占位图。默认走淡出：底层 Surface 是从黑跳到画面的，硬切会闪一下。
     *
     * <p>撤掉时必须 {@code setImageDrawable(null)}（见 [clearPlaceholderImage]）：位图归
     * `LastFrameCache` 所有，会被 `recycle()`；ImageView 若仍持有引用就会画到已回收的位图。
     *
     * @param fade true 走淡出动画；false 立即撤（页面已不可见 / 会话已结束 / 尺寸已变）
     */
    private fun hideLastFramePlaceholder(fade: Boolean) {
        stopProbe()
        // 先落状态再取 View：取不到 View 时提前 return，若此时 placeholderShown 还是 true，
        // 下一次 showLastFramePlaceholder() 会以为「已经盖着」而直接返回 —— 而探测链已经在
        // 上面被停掉了，那张占位图就再也撤不下来。
        placeholderShown = false
        val view = findViewById<ImageView>(R.id.icoca_last_frame) ?: return
        // 淡出途中 view 仍是 VISIBLE（只是 alpha 在降），所以判据不能只看 placeholderShown。
        if (!fade || view.visibility != View.VISIBLE) {
            view.animate().cancel()          // 取消会走 onAnimationCancel → finish()，这里再兜一次
            clearPlaceholderImage(view)
            return
        }
        view.animate()
            .alpha(0f)
            .setDuration(LAST_FRAME_FADE_MS)
            .setListener(object : AnimatorListenerAdapter() {
                private fun finish(animation: Animator) {
                    animation.removeListener(this)
                    clearPlaceholderImage(view)
                }

                override fun onAnimationEnd(animation: Animator) = finish(animation)
                override fun onAnimationCancel(animation: Animator) = finish(animation)
            })
            .start()
    }

    /**
     * 断掉 ImageView 对缓存位图的引用。
     *
     * <p>位图归 {@code LastFrameCache} 所有（会话结束 / 尺寸变化时会 {@code recycle()}），
     * 所以必须先 {@code setImageDrawable(null)}、<b>其后</b>才注销「正在显示」—— 顺序反了
     * 缓存会在 ImageView 仍持有引用时回收位图，下一帧绘制崩在
     * {@code Canvas: trying to use a recycled bitmap}。
     */
    private fun clearPlaceholderImage(view: ImageView) {
        view.visibility = View.GONE
        view.alpha = 1f
        view.setImageDrawable(null)
        bridge.setLastFrameDisplayed(false)
    }

    /**
     * 在 `onPause` 暂停视频，而不是 `surfaceDestroyed`。
     *
     * `onPause` 时 Surface 仍然有效，SDK 只是把解码器输出换到它自己的 dummy 面；等到
     * `surfaceDestroyed` 就是从一个已死的 Surface 上换面，可能失败并把播放器标记 `hasError` ——
     * 那会让 `startCast()` 重建解码器，下次进来必须等一个关键帧（黑屏数秒的来源）。
     */
    override fun onPause() {
        AppLog.i("ICCOA projection: onPause — pausing video while the surface is still alive")
        // ★ 页面一离开就必须撤掉 700ms 的重绑任务，否则它会在后台重启投屏（链路见
        //   [resumeRebindRunnable] 的注释，这是「回来画面冻结」的根因）。
        pageResumed = false
        ui.removeCallbacks(resumeRebindRunnable)
        // ★ 方控放行位跟着页面生命周期走：离开投屏页立即还原，车载桌面的状态栏必须回来。
        //   （位是 ROM 的全局全屏开关，会隐藏系统状态栏，不能跟着会话走——见 CheryCanKeyBridge。）
        App.provide(this).cheryCanKeyBridge.notifyProjectionPageVisible(false)
        // ★ 先抓帧，再暂停：pauseCasting() 之后输出面已换成 dummy 面，拷到的未必是用户最后看到
        //   的那帧；也不能挪到 surfaceDestroyed —— 那时 Surface 已经没了，PixelCopy 必然失败。
        //   PixelCopy 不占渲染管线、只在切出时跑一次，对推流帧率与延迟没有影响。
        if (surfaceBound.get()) {
            App.provide(this).icocaBridge.captureLastFrame(surfaceView)
        }
        App.provide(this).icocaBridge.pauseCasting()
        super.onPause()
    }

    /**
     * 回到前台才排「主动重绑」。
     *
     * <p>刻意延时 [RESUME_REBIND_DELAY_MS]：返回过快时旧 Surface 的 `surfaceDestroyed` 还在
     * 收尾，此刻绑上去会命中「往将死的 Surface 换面」→ `setOutputSurface` failed → `hasError`
     * → 重建解码器等关键帧。等 700ms 让收尾先落地，那时多由 `surfaceCreated/surfaceChanged`
     * 完成绑定，这里自然空转。
     *
     * <p>放在 `onResume` 而不是 `onStart`：只有「真的在前台」才允许重绑。`onStart` 之后可能
     * 紧跟 `onPause`（快速切走），那时重绑就是灾难性的（见 [resumeRebindRunnable]）。
     */
    override fun onResume() {
        super.onResume()
        pageResumed = true
        com.qplay.app.floating.ProjectionRegistry.enter(this)
        // ★ 方控放行位置位只在本页可见期间：页面本身沉浸全屏，状态栏被位隐藏也看不见；
        //   离开时（onPause）立即还原，桌面状态栏不受影响。
        App.provide(this).cheryCanKeyBridge.notifyProjectionPageVisible(true)
        ui.removeCallbacks(resumeRebindRunnable)
        ui.postDelayed(resumeRebindRunnable, RESUME_REBIND_DELAY_MS)
    }

    /**
     * 显示「正在恢复投屏画面…」直到首帧预期到达或 [RESUME_MAX_MS] 超时。
     *
     * 定时器是唯一可用信号：SDK 没有为重挂面提供「首帧已渲染」回调，首帧时间取决于手机何时编码。
     */
    private fun armResumeState() {
        val overlay = findViewById<View>(R.id.icoca_resuming) ?: return
        AppLog.i("ICCOA projection: showing the resume state while the stream warms up")
        overlay.visibility = View.VISIBLE
        ui.postDelayed({ overlay.visibility = View.GONE }, RESUME_MAX_MS)
    }

    override fun onDestroy() {
        com.qplay.app.floating.ProjectionRegistry.leave(this)
        AppLog.i("ICCOA projection: onDestroy ${Integer.toHexString(System.identityHashCode(this))}")
        // 兑底：极少数路径可能跳过 onPause（进程被杀前），这里再还原一次放行位（幂等）。
        runCatching { App.provide(this).cheryCanKeyBridge.notifyProjectionPageVisible(false) }
        runCatching { restoreSystemBarColors() }
        // 断掉占位图对缓存位图的引用：位图归 LastFrameCache 所有，会被 recycle()，
        // ImageView 若仍持有就会去画一张已回收的位图。
        hideLastFramePlaceholder(fade = false)
        // 兜底计时器都挂在本页 Handler 上：不清掉会短暂持有这个 Activity，回调里还会碰已销毁的 View。
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onStop() {
        isForeground = false
        maybeCompleteGestureMinimize()
        // 页面不可见即撤掉占位图并断引用：会话可能在后台结束并 recycle 那张位图。
        hideLastFramePlaceholder(fade = false)
        // 投屏页的透明 system bar 只在本页可见期间有效，回桌面要还原成皮肤色。
        restoreSystemBarColors()
        super.onStop()
    }

    /**
     * ROM 的「下滑」= 系统级 moveTaskToBack（最小化当前任务），不经过 BACK 回调——投屏任务
     * 在独立 affinity 里，最小化后露出的是下面的 QPlay 主任务（启动页）。识别「非用户退出的
     * 最小化」（会话还连着 + 不是主动返回 + 屏幕亮着）：先置 dismissedByUser 抑制误重开，
     * 再在「投屏下滑直达桌面」开着时补发 HOME 直接落桌面。灭屏的 onStop 不算。
     */
    private fun maybeCompleteGestureMinimize() {
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        val gestureMinimize = !isFinishing &&
            bridge.state.value.phase == IcocaBridge.Phase.Connected &&
            !dismissedByUser &&
            pm.isInteractive
        if (!gestureMinimize) return
        dismissedByUser = true
        AppLog.i("ICCOA projection: ROM 下滑最小化（非用户退出）→ 抑制误重开")
        if (com.qplay.app.floating.ProjectionExit.backToDesktop(this)) return
        AppLog.i("ICCOA projection: 直达桌面未开 → 停在 QPlay 首页（原行为）")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    /**
     * 投屏页的系统栏与内容边距统一交给 [com.andrerinas.openheadunit.utils.SystemUI.apply]。
     *
     * 原来这里自己写死了一套 legacy 全屏 flag，带来两个后果（issue #5，sp7731e / Android 8.1）：
     *
     * 1. **设置里的「全屏模式」对本页无效**：用户选了「只藏状态栏」（有些 ROM 藏状态栏会连
     *    触摸区一起算错）或「全面屏（含刘海）」，进投屏页依旧是这一组固定 flag。
     * 2. **设置里的「屏幕边距」（insetTop 等）根本没人读**：而把内容整体让开一条，正是
     *    「状态栏窗口压不住」这类车机 ROM 的唯一出路 —— 让开后 Surface 变小、SDK 的
     *    display 基准跟着变小，画面与触摸坐标系才对得上（触摸偏移就是这两者不一致）。
     *
     * 统一入口还会把边距写进 HeadUnitScreenConfig、挂动态 inset 监听、按皮肤设系统栏图标
     * 明暗，这些本页以前都没有。
     *
     * iCAR03 的状态栏窗口是 DISPLAY_OVERLAY 类型，沉浸式 flag 压不住它的底色；不显式设透明的话，
     * SystemUI 在切页重绘时会按 AppTheme 的 colorPrimary (brand_teal #009688) 画一条 72px
     * 绿条盖在投屏顶部，久了还会整屏铺开。所以全屏两档仍额外把两条系统栏刷成透明
     * （[com.andrerinas.openheadunit.utils.SystemUI.apply] 只在非全屏档位设皮肤色）。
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

    /**
     * 把本页方向对齐到手机实际推流方向。
     *
     * 只在「视频横竖」与「当前页面横竖」不一致时动手；一致时什么都不做，避免与
     * [com.andrerinas.openheadunit.utils.ScreenOrientationLock] 的方向设置打架。
     * 宽高相等（方屏/异常值）忽略。清单里本页声明了 orientation 的 configChanges，
     * 所以这里转屏不会重建页面，只是重新测量 Surface 并触发一次 surfaceChanged。
     */
    private fun followVideoOrientation(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width == height) return
        applyOrientationFor(width, height, source = "视频")
    }

    /**
     * 按协商画布校准页面方向（2026-12-05）。
     *
     * <p>画布是手机编码方向的唯一事实来源；`Settings.projectionOrientation` 与画布用的
     * `screenOrientation` 可能长期分叉（本机实测 projection=横、screen=竖），结果竖屏画面被
     * 塞进横屏 Surface —— 用户看到的就是「竖屏压缩到横屏里」。
     */
    private fun followCanvasOrientation() {
        val w = bridge.canvasWidth()
        val h = bridge.canvasHeight()
        if (w <= 0 || h <= 0 || w == h) {
            AppLog.i("ICCOA projection: 画布尺寸未知或为方屏（${w}x$h），暂不校准页面方向")
            return
        }
        applyOrientationFor(w, h, source = "画布")
    }

    private fun applyOrientationFor(width: Int, height: Int, source: String) {
        if (isFinishing || isDestroyed) return
        val sourceLandscape = width > height
        // 必须按「已请求的方向」而不是 resources.configuration 判断：
        // onCreate 里 ScreenOrientationLock.apply() 刚把 requestedOrientation 设成横屏时，
        // resources 还是上一次的竖屏配置（配置要等窗口重排才更新）。早先这里读 resources，
        // 于是「画布竖屏、页面即将变横屏」被误判成「已一致」而跳过，页面最终仍是横屏。
        val requestedLandscape = when (requestedOrientation) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> true
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> false
            else -> resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        if (sourceLandscape == requestedLandscape) {
            AppLog.i("ICCOA projection: ${source} ${width}x${height}（${if (sourceLandscape) "横" else "竖"}屏）与页面方向一致，不转屏")
            return
        }
        val target = if (sourceLandscape) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (requestedOrientation == target) return
        AppLog.i(
            "ICCOA projection: ${source} ${width}x${height}（${if (sourceLandscape) "横" else "竖"}屏）" +
                "与当前页面方向不一致 → 转屏跟随"
        )
        requestedOrientation = target
        // 画布是权威口径：把它写回投屏页方向设置，下次进页面就不再先锁错方向再纠正，
        // 也避免「设置里是横屏、画布是竖屏」长期分叉。
        if (source == "画布") {
            com.andrerinas.openheadunit.utils.Settings(this).projectionOrientation =
                if (sourceLandscape) 1 else 2
        }
    }

    /**
     * 方向切换后重新核对画布：用户手动转屏、或系统把页面转回来时，画布也可能已经变化，
     * 这里再对齐一次（不会重建页面，清单里声明了 orientation 的 configChanges）。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        followCanvasOrientation()
    }

    /** 离开投屏页时把 system bar 还原成桌面皮肤色，避免透明/主题色残留到桌面。 */
    private fun restoreSystemBarColors() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            val barColor = androidx.core.content.ContextCompat.getColor(this, R.color.da_background)
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.statusBarColor = barColor
            window.navigationBarColor = barColor
        }
    }

    companion object {
        /**
         * 下一次 onStart 走的是「已知要等很久」的那条路（由「手机回桌面」置位）：
         * 手机停在自己的 launcher 上几乎不出帧，且没有占位图时才退回文字遮罩。
         *
         * 占位图本身不受影响 —— 它什么时候撤，一律由 [probeRunnable] 探测到的内容决定。
         */
        @Volatile
        private var resumeStatePending = false

        /** Read by MainActivity to avoid stacking a second projection instance. */
        @Volatile
        var isForeground: Boolean = false
            private set

        /**
         * 用户主动退出投屏页（返回键且未直达桌面）置位，onStart 清零。
         * ROM 下滑最小化不算「用户退出」，据此区分「回启动页」是主动还是被动。
         */
        @Volatile
        var dismissedByUser: Boolean = false

        /** surfaceChanged 没来时的兜底绑定延时。 */
        private const val SURFACE_BIND_FALLBACK_MS = 1_500L

        /** 兜底绑定时尺寸仍是 0（View 尚未测量）→ 隔多久再问一次。 */
        private const val BIND_SIZE_RETRY_MS = 400L

        /**
         * 「Surface 是否已经出画」的探测周期（第一探另有 [FIRST_PROBE_DELAY_MS]）。
         *
         * 撤占位图的时刻由内容决定、不由时间决定，所以没有上限定时器，代价只是一次
         * 4.6 KB 缩略图的 {@code PixelCopy}。取 600ms 而非更密：每次探测都是一次 GPU 回读，
         * 弱 CPU 的低端车机上放慢一档省下的远比「晚 200ms 撤图」值钱（淡出动画本身也才 350ms）。
         */
        private const val PROBE_INTERVAL_MS = 600L

        /** 探测链没有次数上限，日志按「每 N 次」节流（N × 600ms ≈ 30 秒一条）。 */
        private const val PROBE_LOG_EVERY = 50

        /**
         * 画面连续多少个探测周期没回来就主动重绑一次输出面（14 × 600ms ≈ 8.4 秒）。
         *
         * <p>取 8 秒多：手机正常出帧时首帧通常在 1 秒内到；「手机停在自己的 launcher 上不出帧」
         * 那条路可能要十几秒（实测有过 20.7 秒），但那种情况重绑一次也不破坏什么 ——
         * 解码器本来就停在 dummy 面上，重绑只是再挂一次，仍会等同一帧关键帧。
         */
        private const val STUCK_RESTART_PROBES = 14

        /** 占位图淡出时长。交叉淡出，避免底层 Surface 从黑跳到画面时闪一下。 */
        private const val LAST_FRAME_FADE_MS = 350L

        /** 判定为旋转过渡态后，等终态尺寸的时长；超时仍无终态就用当前尺寸兜底绑一次。 */
        private const val ORIENTATION_SETTLE_MS = 1_200L

        /** 回前台后延迟多久再检查「Surface 还在但没人重绑」——避开 surfaceDestroyed 的收尾竞态。 */
        private const val RESUME_REBIND_DELAY_MS = 700L

        /**
         * 第一探的延后时长 —— <b>必须晚于</b> [RESUME_REBIND_DELAY_MS] 那次重绑。
         *
         * 重绑之前探到的是将死的旧 Surface 上残留的画面：那时撤占位图，露出的正是重绑后那张
         * 空白 Surface，而探测链在撤图那一刻就终止了，之后手机不出帧就一直黑着。宁可让占位图
         * 多盖 100ms，也不要抢在重绑前面。
         *
         * （必须声明在 [RESUME_REBIND_DELAY_MS] 之后：companion object 里的 {@code const val}
         * 不支持前向引用。）
         */
        private const val FIRST_PROBE_DELAY_MS = RESUME_REBIND_DELAY_MS + 100L

        /** 首帧到达前的等待，到点撤掉恢复态。 */
        private const val RESUME_HOLD_MS = 2_500L

        /** 兜底：流一直没回来也不能永远盖着。 */
        private const val RESUME_MAX_MS = 6_000L

        /** Keys the steering wheel / hardware buttons drive on the phone. Back excluded: see above. */
        private val FORWARDED_KEY_CODES = setOf(
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_HEADSETHOOK
        )

        fun intent(context: Context): Intent = Intent(context, IcocaProjectionActivity::class.java)
    }
}
