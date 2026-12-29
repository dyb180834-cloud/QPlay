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
 * <p>API 23+ 直接走官方 API；API 21/22 读 `/proc/self/maps` 里是否映射了
 * `/system/lib64/libc.so`（或 `libart.so`）：32 位进程不可能映射 64 位库，
 * 所以这个判据在同进程内是可靠的；读不到时保守回落 false。
 */
object ProcessBitness {

    @JvmStatic
    fun is64Bit(): Boolean {
        if (Build.VERSION.SDK_INT >= 23) {
            return try {
                android.os.Process.is64Bit()
            } catch (_: Throwable) {
                false
            }
        }
        return try {
            BufferedReader(FileReader("/proc/self/maps")).use { br ->
                br.lineSequence().any { line ->
                    line.contains("/lib64/") &&
                        (line.contains("libc.so") || line.contains("libart.so"))
                }
            }
        } catch (_: Throwable) {
            false
        }
    }
}
