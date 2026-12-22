package com.qplay.app

/**
 * 车机 adb 端口解析：优先读系统属性，读不到退回默认 5555。
 *
 * <p>传统 adb-over-network（车机上最常见）会把监听端口写在系统属性
 * `service.adb.tcp.port`（`adb tcpip <port>` 设置）或 `persist.adb.tcp.port`
 * （部分 ROM 开机脚本）；普通应用经 `getprop` 子进程 / 反射 SystemProperties 尝试读取，
 * 读不到（无该属性、或 SELinux 拦截）则回退 5555。
 *
 * <p>注：Android 11+ 的「无线调试」(adbwifi) 端口是系统动态分配的随机端口
 * （`persist.adb.tls_server.enable=1`），普通应用拿不到 —— 那种情况只能回退 5555，
 * 实际端口请到 开发者选项 → 无线调试 里看。
 */
object AdbPort {

    const val DEFAULT = 5555

    @Volatile
    private var cached: Int = -1

    /** 本机 adb 端口（无属性时 5555）。结果缓存，getprop 只跑一次。 */
    @JvmStatic
    fun resolve(): Int {
        val c = cached
        if (c > 0) return c
        val p = probe()
        cached = p
        return p
    }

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
        return DEFAULT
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