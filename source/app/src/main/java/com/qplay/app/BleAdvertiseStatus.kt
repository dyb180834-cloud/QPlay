package com.qplay.app

/**
 * BLE 广播状态快照 —— 供「设备信息」页与 issue 分诊使用（0.6.8，issue #2 功能请求）。
 *
 * <p>写入方：[IccoaManager]（SDK startAdvertise 结果）、[FallbackBleAdvertiser]
 * （传统广播的真实回调结果）、IcocaBridge（热点闸判定）。读取方：[DeviceInfoReport]。
 * 全部字段 volatile：写在 SDK worker 线程 / 主线程，读在 UI 线程。
 *
 * <p>只存结论性短句与时间戳，不存日志流 —— 完整过程仍在 DiagnosticJournal
 * （设置 → 诊断 → 导出），这里解决的是「设备信息页一眼看到广播到底发没发出去」。
 */
object BleAdvertiseStatus {

    /** SDK 扩展广播最近一次 startAdvertise() 的返回值。 */
    @Volatile var sdkResult: String? = null
        private set
    @Volatile var sdkResultAt: Long = 0L
        private set

    /** 兜底（传统）广播最近一次真实结果：✓ 已启动 / ✗ 错误码 N / 跳过原因。 */
    @Volatile var fallbackResult: String? = null
        private set
    @Volatile var fallbackResultAt: Long = 0L
        private set

    /** 兜底广播当前是否在发（以 AdvertiseCallback 为准，不是「提交过」）。 */
    @Volatile var fallbackRunning: Boolean = false
        private set

    /** 热点闸最近一次判定：null = 放行；非 null = 拦下原因。 */
    @Volatile var gateNote: String? = null

    /** BLE 自检（设备信息页按钮）的进度与结果说明。 */
    @Volatile var selfTestNote: String? = null

    @JvmStatic
    fun sdk(ok: Boolean) {
        sdkResult = "startAdvertise() = $ok"
        sdkResultAt = System.currentTimeMillis()
    }

    @JvmStatic
    fun fallback(result: String, running: Boolean) {
        fallbackResult = result
        fallbackRunning = running
        fallbackResultAt = System.currentTimeMillis()
    }

    /** 只改运行位，保留最近一次结果文本（停止不是新结果）。 */
    @JvmStatic
    fun fallbackStopped() {
        fallbackRunning = false
    }

    @JvmStatic
    fun gate(note: String?) {
        gateNote = note
    }

    @JvmStatic
    fun selfTest(note: String) {
        selfTestNote = note
    }
}