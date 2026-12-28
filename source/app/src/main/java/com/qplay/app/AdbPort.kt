package com.qplay.app

/**
 * 车机 adb 端口解析：只读系统属性里真实可确认的端口，读不到就返回 null（不编 5555）。
 *
 * <p>传统 adb-over-network（车机上最常见）会把监听端口写在系统属性
 * `service.adb.tcp.port`（`adb tcpip <port>` 设置）或 `persist.adb.tcp.port`
 * （部分 ROM 开机脚本）；普通应用经 `getprop` 子进程 / 反射 SystemProperties 尝试读取。
 *
 * <p>注：Android 11+ 的「无线调试」(adbwifi) 端口是系统动态分配的随机端口
 * （`persist.adb.tls_server.enable=1`、`adb_wifi_enabled=1`），普通应用拿不到 ——
 * 首页与诊断报告都不得显示未经证实的 5555，实际端口请到 开发者选项 → 无线调试 里看。
 */
object AdbPort {

    const val DEFAULT = 5555

    @Volatile
    private var cached: Int = -1
    @Volatile
    private var probed: Boolean = false

    /** 本机真实 adb 端口；读不到返回 null（不回退 5555，避免误导）。结果缓存。 */
    @JvmStatic
    fun resolveOrNull(): Int? {
        if (!probed) {
            cached = probe()
            probed = true
        }
        return cached.takeIf { it > 0 }
    }

    /** 兼容旧调用：读不到时仍回退默认 5555（新代码请用 [resolveOrNull]）。 */
    @JvmStatic
    fun resolve(): Int = resolveOrNull() ?: DEFAULT


    /** 是否 Android 11+ 的动态无线调试（端口读不到）。 */
    @JvmStatic
    fun isWirelessDebugging(): Boolean = readProp("persist.adb.tls_server.enable") == "1"

    private fun probe(): Int {
        for (name in arrayOf("service.adb.tcp.port", "persist.adb.tcp.port")) {
            val v = readProp(name)
            if (!v.isNullOrEmpty()) {
                val p = v.toIntOrNull() ?: continue
                if (p in 1..65535) return p
            }
        }
        return -1
    }

    private fun readProp(name: String): String? {
        // 1) getprop 子进程（/system/bin/getprop 所有应用可执行）
        try {
            val p = Runtime.getRuntime().exec(arrayOf("getprop", name))
            val out = p.inputStream.bufferedReader().use { it.readLine() }
            p.waitFor()
            val v = out?.trim()
            if (!v.isNullOrEmpty()) return v
        } catch (_: Throwable) { }
        // 2) 反射 android.os.SystemProperties.get
        try {
            val cls = Class.forName("android.os.SystemProperties")
            val m = cls.getMethod("get", String::class.java)
            val v = (m.invoke(null, name) as? String)?.trim()
            if (!v.isNullOrEmpty()) return v
        } catch (_: Throwable) { }
        return null
    }
}