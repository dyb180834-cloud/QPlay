package com.qplay.app;

import android.os.Build;

import java.util.Arrays;

/**
 * ABI 读取兼容层。
 *
 * <p>{@link Build#SUPPORTED_ABIS} / {@link Build#SUPPORTED_64_BIT_ABIS} 都是 API 21（Android 5.0）
 * 才加入的字段。在 Android 4.4（API 19，Dalvik）上直引这些字段，哪怕只是拼一条日志，也会在求值
 * 那一刻抛 {@link NoSuchFieldError}——曾因此崩在 {@code IccoaManager.start()} 的开机日志里，
 * 让 MainActivity.onCreate 直接黑屏；崩溃收集器拼报告时再引一次又二次崩溃，报告页都弹不出来。
 *
 * <p>这里按 API 级别分流：21+ 走新字段；19/20 回退到 {@link Build#CPU_ABI} / {@link Build#CPU_ABI2}
 * （自 API 1 就有，21 起标记 deprecated 但仍存在）。64 位 ABI 在 API 21 之前不存在（arm64/x86_64
 * 随 5.0 引入），低版本直接返回空数组。字段访问被 SDK_INT 分支隔开，Dalvik 只在执行到该指令时
 * 才解析字段，低版本不会触发对新字段的解析。
 */
public final class AbiCompat {

    private AbiCompat() {}

    /** 本机支持的 ABI 列表（等价于 SUPPORTED_ABIS，全 API 可用）。 */
    public static String[] abis() {
        if (Build.VERSION.SDK_INT >= 21) {
            return Build.SUPPORTED_ABIS;
        }
        String a = Build.CPU_ABI;
        String b = Build.CPU_ABI2;
        if (a == null || a.length() == 0) a = "unknown";
        if (b != null && b.length() > 0 && !"unknown".equalsIgnoreCase(b)) {
            return new String[]{a, b};
        }
        return new String[]{a};
    }

    /** 本机支持的 64 位 ABI 列表（API 21 之前为空）。 */
    public static String[] abis64() {
        if (Build.VERSION.SDK_INT >= 21) {
            return Build.SUPPORTED_64_BIT_ABIS;
        }
        return new String[0];
    }

    /** 形如 {@code [armeabi-v7a, armeabi]} 的字符串，供日志拼接。 */
    public static String abiString() {
        return Arrays.toString(abis());
    }

    /** 首选 ABI（等价于 SUPPORTED_ABIS[0]，全 API 可用）。 */
    public static String firstAbi() {
        String[] a = abis();
        return a.length > 0 ? a[0] : "unknown";
    }
}