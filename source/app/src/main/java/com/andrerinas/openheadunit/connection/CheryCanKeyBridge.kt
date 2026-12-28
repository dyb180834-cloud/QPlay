package com.andrerinas.openheadunit.connection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.view.KeyEvent
import com.andrerinas.openheadunit.carlife.CarLifeManager
import com.andrerinas.openheadunit.utils.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * iCAR03 方控（真通道）：直接订阅奇瑞 CAN 服务的方向盘按键信号。
 *
 * ## 为什么 MediaSession 那条路走不通
 *
 * 0.2.1 用前台 MediaSession 接管媒体键，实车验证无效。反编译 WeCar ROM 的
 * `com.tencent.wecarflow` 后看清了：方向盘按键从 MCU/CAN 进来后**根本不进 Android 的
 * 输入/媒体键体系**，而是 `HardKeyServiceImpl` 直接消费属性 551（HW_KEY_INPUT），
 * 自己控制车机本地播放器。那里只有一份硬编码白名单会放行：
 * `com.njda.adapter`（亿联）、`com.huawei.dmsdpdevice`（华为 HiCar），或全局开关
 * `setting_global_fullscreen_tencentiot == 1`。亿联能控方控就靠这份白名单，
 * Carlink 不在名单里所以同样无效。
 *
 * ## 本类怎么做
 *
 * 1. 绑定系统里的 `com.chery.virtualcarservice/.virtualcar.VirtualCarService`
 *    （导出服务、无权限校验），向 `IVirturtualCarProperty`（事务码 2 = registerList）
 *    注册属性 [CAN_FUNC_HW_KEY_INPUT]（551）的 [ICanFuncLister] 回调。
 * 2. 回调是 `onFuncChangeArray`（事务码 2，oneway），数据为 `[键码, 键态]`；
 *    键态 1 = 按下、0 = 抬起，键码是 CAN 语义：163 = 上一首、165 = 下一首、28 = 播放/暂停。
 * 3. 翻译成 Android 媒体键码后走既有 [CommManager.sendKey] 管道（去重、路由、
 *    蓝牙让位逻辑全部共用），再送到手机。
 * 4. 把 `setting_global_fullscreen_tencentiot` 置 1，让微车流不再自己切歌——否则一次按键
 *    会同时切车机本地播放器和手机播放器。**只在投屏页可见期间置位**：这个位是 ROM 的
 *    全局全屏开关，副作用是隐藏系统状态栏（实测），跟着全屏的投屏页走才是无感的；
 *    离开投屏页、关掉方控转发或应用销毁时都会还原（见 [notifyProjectionPageVisible]）。
 *
 * 与 [CheryCanKeyBridge] 并存的 [SteeringWheelKeyForwarder] 不冲突：那条 MediaSession
 * 通道在 WeCar ROM 上收不到按键，只是为其它 ROM 保留。
 */
/**
 * 本类专属的 iCAR03 方控日志：只写系统 logcat（tag `CheryCan`），不进 AppLog →
 * DiagnosticJournal → 设备信息报告 / 离线二维码。
 *
 * <p>2026-12-27 用户要求：方控桥是私人车型适配，其它车机根本不会绑定 CAN 服务，
 * 它的日志不该占通用诊断日志的额度（本机实测曾单条刷 6463 行）；开发者在自己车上
 * 用 `adb logcat -s CheryCan` 仍能看到完整的嗅探与按键记录。
 */
private object CanLog {
    private const val TAG = "CheryCan"
    fun i(msg: String) { android.util.Log.i(TAG, msg) }
    fun w(msg: String) { android.util.Log.w(TAG, msg) }
    fun v(msg: String) { android.util.Log.v(TAG, msg) }
}

class CheryCanKeyBridge(
    context: Context,
    private val bridge: IcocaBridge,
    private val commManager: CommManager,
    private val settings: Settings,
) {

    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 注册给 CAN 服务的回调 Binder。必须持有强引用，否则回调会被回收。 */
    private var listener: CanFuncListener? = null
    private var bound = false

    /** 投屏页当前是否在前台（由 IcocaProjectionActivity 的 onResume/onPause 通知）。 */
    @Volatile
    private var projectionPageVisible = false

    /** 置位前 `setting_global_fullscreen_tencentiot` 的原值；null = 当前没被本类改过。 */
    private var savedTencentIotFlag: Int? = null

    /** 本次按下的时间戳，按下/抬起共用，供 KeyDebouncePolicy 识别同一次物理按压。 */
    private var downTime: Long = 0L

    /**
     * 绑定失败退避与去重（2026-12-27）：非奇瑞车机没有 `VirtualCarService`，`bindService`
     * 返回 false，而会话状态流每 1~2 秒就会发一次 → 旧版每次都重试并打一行
     * 「绑定 CAN 服务 => false」（实测 6463 行，占诊断日志 1/3，且 init 里重复订阅了一次
     * CarLifeManager.state 导致同一毫秒双写）。现在失败后 30s 内不再重试，失败日志只打
     * 首次 + 每 10 分钟一次心跳，避免在不支持的车机上把环形日志冲干净。
     */
    private var lastBindFailureAt = 0L
    private var lastFailureLogAt = 0L
    private var bindFailureLogged = false
    private var lastWant = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null) return
            CanLog.i("CheryCan: 已连上 CAN 服务 ${name?.className}")
            register(binder)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            CanLog.w("CheryCan: CAN 服务断开")
            listener = null
        }

        override fun onBindingDied(name: ComponentName?) {
            CanLog.w("CheryCan: CAN 服务 binder 死亡，重新绑定")
            listener = null
            bound = false
            if (bridge.isSessionUp && settings.steeringWheelMediaKeys) start()
        }

        override fun onNullBinding(name: ComponentName?) {
            CanLog.w("CheryCan: CAN 服务返回 null binder")
        }
    }

    init {
        // 冷启动清理：上次进程被杀时投屏页可能没走 onPause，放行位会残留 1 ——
        // 那样只要应用死过一次，车机状态栏就会一直消失，重启才能恢复。
        // 这里归零一次（没权限则忽略）；投屏页回到前台时会按需重新置位。
        runCatching {
            android.provider.Settings.Global.putInt(appContext.contentResolver, TENCT_IOT_BYPASS, 0)
        }.onFailure { CanLog.v("CheryCan: 清理残留放行位失败（缺 WRITE_SECURE_SETTINGS）") }
        scope.launch { bridge.state.collect { refresh() } }
        // ★ 2026-12-18：CarLife+ 会话同样驱动本桥。这台车（Chery wecarflow）的方控键根本
        //   不进 Android 输入/媒体键体系（HardKeyServiceImpl 直接消费 CAN 信号），
        //   QPlay 唯一可用通道就是本 CAN 桥；只认 ICCOA 会话时，CarLife+ 投屏期间
        //   方控键无人接收。按键仍走 CommManager.sendKey(src=can-551)，它检测到
        //   CarLife+ 会话活跃时自动转发到手机端 sendHardKey。
        // 2026-12-27：删掉这里重复的一次订阅（会让每次状态变更调两遍 refresh、同一毫秒写两行日志）。
        scope.launch { CarLifeManager.state.collect { refresh() } }
    }

    /** 按当前条件（CarLink 或 CarLife+ 任一会话在线 && 设置开关）绑定。幂等，设置页保存后也会调用。 */
    fun refresh() {
        val carLifeUp = runCatching { CarLifeManager.isSessionActive() }.getOrDefault(false)
        val want = (bridge.isSessionUp || carLifeUp) && settings.steeringWheelMediaKeys
        if (want && !bound && SystemClock.elapsedRealtime() - lastBindFailureAt >= BIND_RETRY_MS) {
            start()
        }
        // ★ 2026-12-18：不再因会话断开而解绑。实车实锤：CAN 服务侧会保留旧 listener 的
        //   binder 强引用，反复解绑/重绑后同一次按键会被多个 listener 重复投递（双线程
        //   同毫秒双投递），播放/暂停的交替逻辑被翻转偶数次而失效。改为进程生命周期内
        //   只绑定一次；无会话时按键是否转发由 CommManager.sendKey 的会话门把关。
        // 2026-12-27：只在 want 变化时打这一行，避免状态流频繁发射时反复刷日志。
        if (want != lastWant) {
            lastWant = want
            if (!want) {
                CanLog.i("CheryCan: 无会话，保持绑定（避免重复投递），转发由下游门把关")
            } else {
                CanLog.i("CheryCan: 会话在线，方控转发已就绪")
            }
        }
        updateBypassFlag()
    }

    /**
     * 投屏页前后台通知（onResume→true / onPause→false），驱动放行位的开关。
     *
     * 放行位是 ROM 的「腾讯 IoT 全屏」开关，副作用是**全局隐藏状态栏**（实测 bit=1 时
     * StatusBar 窗口直接不可见）。因此它绝不能跟着「会话」走——那正是此前版本把用户
     * 桌面状态栏弄没的根因：断开前任何离开投屏页的时刻都会带着 bit=1。现在它只在
     * 投屏页可见期间生效（页面本身沉浸全屏，状态栏藏不藏都看不见），离开即还原。
     */
    fun notifyProjectionPageVisible(visible: Boolean) {
        if (projectionPageVisible == visible) return
        projectionPageVisible = visible
        CanLog.i("CheryCan: 投屏页${if (visible) "回到前台 → 置放行位" else "离开前台 → 还原放行位"}")
        updateBypassFlag()
    }

    /** 放行位只在「投屏页在前台 && 方控转发开」时为 1；其余情形一律还原。 */
    private fun updateBypassFlag() {
        setTencentIotBypass(projectionPageVisible && settings.steeringWheelMediaKeys)
    }

    private fun start() {
        // 放行位不再在会话生命周期里置位（那会连累整个会话期间的状态栏），
        // 改由投屏页前后台驱动，见 notifyProjectionPageVisible。
        val intent = Intent().apply {
            component = CAN_SERVICE_COMPONENT
            setPackage(CAN_SERVICE_PACKAGE)
        }
        val ok = runCatching {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrElse { t ->
            CanLog.w("CheryCan: 绑定失败 $t")
            false
        }
        bound = ok
        val now = SystemClock.elapsedRealtime()
        if (ok) {
            lastBindFailureAt = 0L
            bindFailureLogged = false
            CanLog.i("CheryCan: 绑定 CAN 服务 => true")
        } else {
            lastBindFailureAt = now
            if (!bindFailureLogged || now - lastFailureLogAt >= FAILURE_LOG_INTERVAL_MS) {
                bindFailureLogged = true
                lastFailureLogAt = now
                CanLog.i("CheryCan: 绑定 CAN 服务 => false（本机无此服务，后续静默重试）")
            }
        }
    }

    private fun stop() {
        if (bound) {
            runCatching { appContext.unbindService(connection) }
                .onFailure { CanLog.w("CheryCan: 解绑异常 $it") }
            bound = false
        }
        listener = null
        CanLog.i("CheryCan: 已解绑")
    }

    /**
     * 向 CAN 服务注册 551 监听。手写 Parcel 而不是 AIDL：接口的生成代码来自车机
     * 系统服务，事务码与写入顺序必须逐字节对齐，手写最不容易被 AIDL 版本差异带偏。
     */
    private fun register(binder: IBinder) {
        val callback = CanFuncListener()
        listener = callback
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(PROPERTY_DESCRIPTOR)
            // 嗅探（2026-11-17）：除 551 方控键外，加挂微车流 HardKeyServiceImpl 消费的
            // 全部媒体信号（843 播放/暂停、844 上一首、845 下一首、1053 键模式请求），
            // 配合 CanFuncListener 的全事务码日志定位「修改音源」键（车主需求：投屏时
            // 音源要能切到蓝牙通道）。回调是按键驱动的，常驻无负担。
            data.writeList(SNIFF_SIGNAL_IDS)
            data.writeStrongBinder(callback)
            val ok = binder.transact(TRANSACTION_REGISTER_LIST, data, reply, 0)
            reply.readException()
            CanLog.i("CheryCan: 注册嗅探监听 $SNIFF_SIGNAL_IDS => $ok")
        } catch (t: Throwable) {
            CanLog.w("CheryCan: 注册嗅探监听失败 $t")
            listener = null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /**
     * `com.chery.canmanager.interfaces.ICanFuncLister` 的服务端实现。
     *
     * 只关心 [TRANSACTION_ON_FUNC_CHANGE_ARRAY]；其余五个方法必须应答，否则调用方
     * 那一侧会抛 RemoteException。
     */
    private inner class CanFuncListener : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                TRANSACTION_ON_FUNC_CHANGE_ARRAY -> {
                    data.enforceInterface(LISTER_DESCRIPTOR)
                    val signalId = data.readInt()
                    val area = data.readInt()
                    @Suppress("DEPRECATION")
                    val values = data.readArrayList(CheryCanKeyBridge::class.java.classLoader)
                    onCanValues(signalId, area, values)
                    return true
                }
                // 嗅探（2026-11-17）：其余事务码的 Parcel 格式是按与 ARRAY 对称推测的
                // （enforceInterface + signalId + area + 值）；读法不对只会拿到乱值或抛异常
                // —— 都在 try 里接住只记日志，绝不能让 Binder 线程死掉。定位到「修改音源」
                // 键后，把对应事务码的解析改成正式实现，其余收敛。
                TRANSACTION_ON_FUNC_CHANGE_INT -> {
                    sniff("INT") {
                        data.enforceInterface(LISTER_DESCRIPTOR)
                        val signalId = data.readInt()
                        val area = data.readInt()
                        val value = data.readInt()
                        "signalId=$signalId area=$area value=$value"
                    }
                    return true
                }
                TRANSACTION_ON_FUNC_CHANGE_BOOLEAN -> {
                    sniff("BOOL") {
                        data.enforceInterface(LISTER_DESCRIPTOR)
                        val signalId = data.readInt()
                        val area = data.readInt()
                        val value = data.readInt()
                        "signalId=$signalId area=$area value=$value"
                    }
                    return true
                }
                TRANSACTION_ON_FUNC_CHANGE_FLOAT -> {
                    sniff("FLOAT") {
                        data.enforceInterface(LISTER_DESCRIPTOR)
                        val signalId = data.readInt()
                        val area = data.readInt()
                        val value = data.readFloat()
                        "signalId=$signalId area=$area value=$value"
                    }
                    return true
                }
                TRANSACTION_ON_FUNC_CHANGE_IDS -> {
                    sniff("IDS") {
                        data.enforceInterface(LISTER_DESCRIPTOR)
                        val signalId = data.readInt()
                        val area = data.readInt()
                        @Suppress("DEPRECATION")
                        val ids = data.readArrayList(CheryCanKeyBridge::class.java.classLoader)
                        "signalId=$signalId area=$area ids=$ids"
                    }
                    return true
                }
                TRANSACTION_ON_FUNC_CHANGE -> {
                    sniff("STR") {
                        data.enforceInterface(LISTER_DESCRIPTOR)
                        val signalId = data.readInt()
                        val area = data.readInt()
                        val value = data.readString()
                        "signalId=$signalId area=$area value=$value"
                    }
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        }

        /** 嗅探包装：解析抛异常只记一行，绝不外抛（外抛会打死本进程的 Binder 线程）。 */
        private inline fun sniff(kind: String, parse: () -> String) {
            try {
                CanLog.i("CheryCan-Sniff[$kind]: ${parse()}")
            } catch (t: Throwable) {
                CanLog.i("CheryCan-Sniff[$kind]: 解析失败 $t")
            }
        }
    }

    private fun onCanValues(signalId: Int, area: Int, values: List<*>?) {
        // 嗅探（2026-11-17）：数组信号全量留痕（不止 551），定位「修改音源」键。
        CanLog.i("CheryCan-Sniff[ARRAY]: signalId=$signalId area=$area values=$values")
        if (signalId != CAN_FUNC_HW_KEY_INPUT || values == null || values.size < 2) return
        val canKey = (values[0] as? Int) ?: return
        val keyState = (values[1] as? Int) ?: return
        if (keyState != CAN_KEY_STATE_DOWN && keyState != CAN_KEY_STATE_UP) return

        // ★ 2026-12-18 CAN 消抖：实车实测同一物理按压会抖出多对 down/up（间隔 160~430ms），
        //   且每对 down 的 downTime 不同，KeyDebouncePolicy 的身份判定会误效为独立按压、
        //   600ms 媒体窗口被绕过，导致播放/暂停交替逻辑被翻转偶数次而互相抵消。
        //   在 CAN 层把窗口内的重复 down 整对丢弃，一次物理按压 = 一条转发。
        if (keyState == CAN_KEY_STATE_DOWN) {
            val now = SystemClock.uptimeMillis()
            val last = lastCanKeyDownAt[canKey] ?: 0L
            if (now - last < CAN_KEY_DEBOUNCE_MS) {
                CanLog.i("CheryCan: canKey=$canKey 在 ${now - last}ms 内重复 down，视为抖动丢弃")
                return
            }
            lastCanKeyDownAt[canKey] = now
        }

        // 侦听留痕（2026-12-13 用户要求）：不论映不映射得上，都把原始 CAN 键值记下来，
        // 供「方向盘按键」页显示 —— 别的奇瑞车型键码不同时，车主照着填即可。
        if (keyState == CAN_KEY_STATE_DOWN) {
            lastCanKey = canKey
        }

        val keyCode = mapCanKeyToAndroid(canKey)
        val isDown = keyState == CAN_KEY_STATE_DOWN
        if (isDown) downTime = SystemClock.uptimeMillis()
        if (keyCode == 0) {
            when (canKey) {
                // 实车确认（2026-11-16）：33 是空调开关，属车身控制，刻意不转发给手机。
                CAN_KEY_AC_TOGGLE -> CanLog.v("CheryCan: 空调开关键（canKey=33），不转发")
                else -> CanLog.i("CheryCan: 未映射的方控键 canKey=$canKey state=$keyState area=$area")
            }
            return
        }
        CanLog.i("CheryCan: 方控 canKey=$canKey -> keyCode=$keyCode state=$keyState")
        // ★ 2026-12-18：不再随会话解绑（防重复投递），设置开关改在这里把关。
        if (!settings.steeringWheelMediaKeys) {
            CanLog.v("CheryCan: 方控转发已关闭，不转发")
            return
        }
        commManager.sendKey(keyCode, isDown, downTime, "can-551")
    }

    /**
     * CAN 键码 → Android 媒体键码。CAN 语义与 KeyEvent 常量不同名（CAN 163 是"上一首"，
     * 而 KEYCODE_MEDIA_NEXT 也是 163，直接透传会左右反掉）。
     *
     * 2026-12-13 用户要求：键值改为可填（默认仍是 iCAR03 实测的 163/165/28），
     * 方便其它奇瑞车型按侦听值改。填 0 = 该功能不接管。
     */
    private fun mapCanKeyToAndroid(canKey: Int): Int = when {
        canKey != 0 && canKey == settings.canKeyPrevious -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        canKey != 0 && canKey == settings.canKeyNext -> KeyEvent.KEYCODE_MEDIA_NEXT
        canKey != 0 && canKey == settings.canKeyPlayPause -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        else -> 0
    }

    /**
     * 置/还原"投屏期间方控归 IVI 应用"的全局位。微车流只看它一眼就决定是否自己切歌。
     * 需要 `WRITE_SECURE_SETTINGS`（adb 一次性授权）；没有权限时只记日志，功能降级为
     * "手机和车机各切一次"，不至于完全不可用。
     */
    private fun setTencentIotBypass(on: Boolean) {
        val cr = appContext.contentResolver
        try {
            if (on) {
                if (savedTencentIotFlag == null) {
                    savedTencentIotFlag = android.provider.Settings.Global
                        .getInt(cr, TENCT_IOT_BYPASS, 0)
                }
                android.provider.Settings.Global.putInt(cr, TENCT_IOT_BYPASS, 1)
                CanLog.i("CheryCan: 放行位 = 1（原值 ${savedTencentIotFlag}）")
            } else {
                val previous = savedTencentIotFlag ?: return
                android.provider.Settings.Global.putInt(cr, TENCT_IOT_BYPASS, previous)
                savedTencentIotFlag = null
                CanLog.i("CheryCan: 放行位还原 = $previous")
            }
        } catch (t: Throwable) {
            CanLog.w("CheryCan: 写放行位失败（缺 WRITE_SECURE_SETTINGS）：$t")
        }
    }

    fun destroy() {
        stop()
        // 兜底：无论页面生命周期走到哪，销毁时把放行位还回去。
        setTencentIotBypass(false)
        scope.cancel()
    }

    /** 最近一次按键的 down 时刻（uptimeMillis），供 CAN 消抖；0 = 未见。 */
    private val lastCanKeyDownAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    companion object {
        private const val BIND_RETRY_MS = 30_000L
        private const val FAILURE_LOG_INTERVAL_MS = 10 * 60_000L

        /**
         * 最近一次侦听到的方控 CAN 键值（2026-12-13）。
         * 进程内共享、不持久化：它只是「刚才按到的是哪个键」的线索，重启后从零开始。
         * 0 = 本次进程还没收到过方控键。
         */
        @Volatile
        var lastCanKey: Int = 0

        const val CAN_SERVICE_PACKAGE = "com.chery.virtualcarservice"
        const val CAN_SERVICE_CLASS = "com.chery.virtualcarservice.virtualcar.VirtualCarService"
        val CAN_SERVICE_COMPONENT = ComponentName(CAN_SERVICE_PACKAGE, CAN_SERVICE_CLASS)

        const val PROPERTY_DESCRIPTOR = "com.chery.canmanager.interfaces.IVirturalCarProperty"
        const val LISTER_DESCRIPTOR = "com.chery.canmanager.interfaces.ICanFuncLister"

        const val TRANSACTION_REGISTER_LIST = 2

        const val TRANSACTION_ON_FUNC_CHANGE = 1
        const val TRANSACTION_ON_FUNC_CHANGE_ARRAY = 2
        const val TRANSACTION_ON_FUNC_CHANGE_IDS = 3
        const val TRANSACTION_ON_FUNC_CHANGE_INT = 4
        const val TRANSACTION_ON_FUNC_CHANGE_BOOLEAN = 5
        const val TRANSACTION_ON_FUNC_CHANGE_FLOAT = 6

        /** CanFunc.HW_KEY_INPUT */
        const val CAN_FUNC_HW_KEY_INPUT = 551

        /**
         * 嗅探注册表（2026-11-17）：551 + 微车流 HardKeyServiceImpl 消费的全部媒体信号。
         * 定位「修改音源」键后按需收敛。
         */
        val SNIFF_SIGNAL_IDS = listOf(551, 843, 844, 845, 1053)
        /** CanFunc: KEY_CODE_RIGHT_WHEEL_TOGGLE_LEFT（上一首）。iCAR03 实测默认值，现由 Settings.canKeyPrevious 提供。 */
        const val CAN_KEY_PREVIOUS = 163
        /** CanFunc: KEY_CODE_RIGHT_WHEEL_TOGGLE_RIGHT（下一首）。默认值见 Settings.canKeyNext。 */
        const val CAN_KEY_NEXT = 165
        /** CanFunc: KEY_CODE_RIGHT_WHEEL_PRESS（播放/暂停）。默认值见 Settings.canKeyPlayPause。 */
        const val CAN_KEY_PLAY_PAUSE = 28

        /** 实车实测：方向盘上的空调开关（按键 33）。车主确认属车身控制，不转发手机，仅记录。 */
        const val CAN_KEY_AC_TOGGLE = 33

        const val CAN_KEY_STATE_DOWN = 1
        const val CAN_KEY_STATE_UP = 0

        /** CAN 按键消抖窗口：与 KeyDebouncePolicy.MEDIA_WINDOW_MS 同口径。 */
        const val CAN_KEY_DEBOUNCE_MS = 600L

        const val TENCT_IOT_BYPASS = "setting_global_fullscreen_tencentiot"
    }
}