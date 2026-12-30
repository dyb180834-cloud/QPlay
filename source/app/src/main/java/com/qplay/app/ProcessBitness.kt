package com.qplay.app

import android.os.Build
import java.io.BufferedReader
import java.io.FileReader

/**
 * 当前进程真实位数（API 14+ 全版本可用）。
 *
 * <p>历史坑：`android.os.Process.is64Bit()` 是 **API 23** 才公开的方法，旧代码一律写
 * `SDK_INT >= 23 && Process.is64Bit()`，把所有 Android 4.4 / 5.0 / 5.1 都当成 32 位。
 * 但 Android 5.0 起就有 64 位车机（如 E01 / Android 5.1 / arm64-v8a + lib/arm64），
 * 于是诊断报告把「64 位进程 + arm64 ELF64 原生库」误判成 `bitnessMatch: MISMATCH
 * (进程位数与 so 位数不一致)`，把排查引向「装错 ABI 包」。
 *
 * <p>API 23+ 直接走官方 API；API 21/22 先反射 `dalvik.system.VMRuntime.is64Bit()`
 * （5.0/5.1 ART 的内部 API，隐藏 API 限制从 API 28 才开始，因此可直接调用），
 * 再依次用 `/proc/self/maps` 与 `nativeLibraryDir` 兜底：
 * 32 位进程的 nativeLibraryDir 在 `/lib/arm`，64 位进程在 `/lib/arm64`（Android 5.x 目录名），
 * 所以 `dlopen` 能打开 `/lib/arm64/` 下的 .so 时进程必然是 64 位。
 *
 * <p>2026-12-29 的 E01 / Android 5.1 日志实测：只依赖 `/proc/self/maps` 时读不到
 * `/lib64/libc.so`，把 64 位进程误报成 `process64=false` +
 * `bitnessMatch: MISMATCH`，而同一份日志的 `usbioLoad` 明明从 `lib/arm64/libusbio.so`
 * 加载，自相矛盾。加 VMRuntime 与 nativeLibraryDir 两重判据消除这个误判。
 */
object ProcessBitness {

    @JvmStatic
    fun is64Bit(): Boolean = is64Bit(null)

    /**
     * @param nativeDir 可选，应用 `applicationInfo.nativeLibraryDir`（API 21/22 的第三重判据）。
     */
    @JvmStatic
    fun is64Bit(nativeDir: String?): Boolean {
        if (Build.VERSION.SDK_INT >= 23) {
            return try {
                android.os.Process.is64Bit()
            } catch (_: Throwable) {
                false
            }
        }
        // API 21/22：Process.is64Bit() 尚未公开，VMRuntime.is64Bit() 是 ART 实例方法。
        try {
            val vm = Class.forName("dalvik.system.VMRuntime")
            val runtime = vm.getMethod("getRuntime").invoke(null)
            val is64 = vm.getMethod("is64Bit").invoke(runtime) as? Boolean
            if (is64 != null) return is64
        } catch (_: Throwable) {
            // 某些定制 ROM 改过 VMRuntime，继续走下面的判据。
        }
        try {
            BufferedReader(FileReader("/proc/self/maps")).use { br ->
                if (br.lineSequence().any { line ->
                        line.contains("/lib64/") &&
                            (line.contains("libc.so") || line.contains("libart.so"))
                    }
                ) return true
            }
        } catch (_: Throwable) {
            // 读不到 maps，继续看 nativeLibraryDir。
        }
        val dir = nativeDir?.lowercase() ?: return false
        return dir.contains("arm64") || dir.contains("x86_64") ||
            dir.contains("mips64") || dir.contains("/lib64")
    }
}
