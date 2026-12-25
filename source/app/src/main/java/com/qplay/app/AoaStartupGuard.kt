package com.qplay.app

import android.content.Context

/**
 * AOA 启动守护（GitHub issue #1：32 位 Android ≤6 上 libusbio.so 加载失败 → 启动即崩）。
 *
 * 崩溃链（反编译逐环核对）：ShareLinkService.onBind → startServices →
 * startAOAConnectManager → AOAConnectManager.init → AOAHostSetup.init →
 * UsbNative.&lt;clinit&gt; → System.loadLibrary("usbio")。32 位 Android 6.0 的 libc
 * 没有 __aeabi_memcpy 等符号（AOSP libc.map.txt 的 LIBC_N 节点，API 24 才引入），
 * dlopen 抛 UnsatisfiedLinkError（Error），全链无 try/catch → 进程崩。
 *
 * 修复分两半：
 * 1. build.gradle.kts 的 patchAoaStartupCall：把 startServices 里对
 *    startAOAConnectManager 的唯一调用 NOP 掉（零偏移，D8 重写）；
 * 2. 本类：onInitSuccess 后先 [probeUsbio] 探测，可加载才在专用线程
 *    [restoreAoa]（bind → stub.this$0 → 反射补调私有 startAOAConnectManager）；
 *    失败则永久跳过，无线 CarLink 不受影响。
 *
 * 为什么必须补调 startAOAConnectManager 而不是只调公开的 AOAConnectManager.init：
 * 前者还算 mUsbPinCode 并注册把 USB 事件接进 ShareLinkService 状态机的
 * AOAConnectListener —— 只调 init 会让插线事件无人接收，有线等于半残。
 *
 * 线程约束：[restoreAoa] 内 acquireBinder 阻塞等 onServiceConnected（主线程投递），
 * 禁止在主线程调用；也不要在 SDK 回调线程直接跑（会卡住后续 SDK 回调），
 * 由调用方起专用线程。[probeUsbio] 是毫秒级 dlopen，可在 SDK 回调线程同步跑。
 *
 * 反射目标漂移（SDK 升版）时 restoreAoa 返回 false 并落日志，不崩；
 * dex 侧的结构漂移由构建期命中数断言直接报错。
 *
 * 回调一律用 [LogSink]/[BackendFactory] 这类自有 fun interface：
 * java.util.function.Consumer/Function 是 API 24+，minSdk 15/16 的老车机类加载会失败；
 * Kotlin 函数类型则无法从 Java 方法引用（void ≠ Unit）直接构造。
 */
class AoaStartupGuard(
    private val log: LogSink,
    /** 每次 restore 新建 backend（IccoaWifiApBackend 的 latch 是一次性的，复用会拿旧 binder）。 */
    private val backendFactory: BackendFactory,
) {

    fun interface BackendFactory {
        fun create(serviceClass: String): ApServiceBackend
    }

    /**
     * 探测 libusbio 是否可在本进程加载。loadLibrary 幂等：健康设备上这次加载
     * 与 SDK 稍后 UsbNative.&lt;clinit&gt; 里的是同一份（同 ClassLoader），后者直接成功。
     * 失败（UnsatisfiedLinkError 等）返回 false，调用方据此永久关闭 USB 有线。
     */
    fun probeUsbio(): Boolean = try {
        System.loadLibrary("usbio")
        true
    } catch (t: Throwable) {
        log.accept("✗ libusbio.so 加载失败（${t.javaClass.simpleName}: ${t.message}）")
        false
    }

    /**
     * bind ShareLinkService → 经 stub.this$0 取外层实例 → 反射补调私有
     * startAOAConnectManager()。成功返回 true；任何一环失败返回 false（不崩）。
     * 幂等性由 SDK 保证：AOAConnectManager.init 有 mContext 判空守门，
     * 重复补调只会重注册 listener（重 init 场景恰恰需要这一步）。
     */
    fun restoreAoa(): Boolean {
        val backend = backendFactory.create(ApReuseRefs.SHARELINK_CLASS)
        val binder = backend.acquireBinder()
        if (binder == null) {
            log.accept("! AOA 守护：ShareLinkService binder 不可用（bind 失败或超时）")
            return false
        }
        try {
            val service = ApServiceInjector(backend, { msg -> log.accept(msg) })
                .findOuterService(binder, ApReuseRefs.SHARELINK_CLASS)
            if (service == null) {
                log.accept("! AOA 守护：外层 ShareLinkService 实例不可达（this\$0 漂移？）")
                return false
            }
            val m = service.javaClass.getDeclaredMethod(ApReuseRefs.M_SLS_START_AOA)
            m.isAccessible = true
            m.invoke(service)
            log.accept("✓ AOA 守护：startAOAConnectManager 已补调（有线轮询已就绪，等插线）")
            return true
        } catch (t: Throwable) {
            log.accept("✗ AOA 守护：恢复 USB 有线失败: $t")
            return false
        } finally {
            (backend as? IccoaWifiApBackend)?.release()
        }
    }

    /**
     * 补调后验证 AOAConnectThread 是否真正活着（反射读 mAOAConnectThread.isAlive）。
     * 有车机（Android 7.1.2 NXP）上 startAOAConnectManager 返回后线程启动即退——
     * receiver 注册成功但 poller 死了，插线事件无人处理，CarLink 有线永远认不到线。
     */
    fun aoaPollerAlive(): Boolean = try {
        val mgrCls = Class.forName("com.ucar.connect.aoa.AOAConnectManager")
        val mgr = mgrCls.getDeclaredMethod("getInstance").invoke(null)
        val f = mgrCls.getDeclaredField("mAOAConnectThread")
        f.isAccessible = true
        (f.get(mgr) as? Thread)?.isAlive == true
    } catch (t: Throwable) {
        log.accept("poller 探测异常: ${t.javaClass.simpleName}")
        false
    }

    /**
     * 带验证的重试恢复：补调后确认 mAOAConnectThread 活着，否则间隔重试（线程启动即退的机型）。
     * 最多 attempts 次，间隔 delayMs。返回 true = 最终确认 poller 存活。
     */
    @JvmOverloads
    fun restoreAoaWithVerify(attempts: Int = 3, delayMs: Long = 800L): Boolean {
        for (i in 1..attempts) {
            if (!restoreAoa()) return false
            if (aoaPollerAlive()) {
                if (i > 1) log.accept("✓ AOA poller 第 ${i} 次补调后存活")
                return true
            }
            log.accept("! AOA poller 未存活（第 $i/$attempts 次补调）→ 线程启动即退，间隔 ${delayMs}ms 重试")
            try { Thread.sleep(delayMs) } catch (_: InterruptedException) { return false }
        }
        return aoaPollerAlive()
    }

    companion object {
        /**
         * 生产入口（Java 侧唯一构造方式）：backend 用 action="" bind ShareLinkService，
         * 与 SDK UCarConnectProxy.bindConnectService 的 intent filterEquals 一致，
         * 命中缓存 binder，不二次触发 onBind/startServices。
         */
        @JvmStatic
        fun forContext(context: Context, log: LogSink): AoaStartupGuard =
            AoaStartupGuard(log, BackendFactory { cls ->
                IccoaWifiApBackend(context, cls, "", { msg -> log.accept(msg) })
            })
    }
}