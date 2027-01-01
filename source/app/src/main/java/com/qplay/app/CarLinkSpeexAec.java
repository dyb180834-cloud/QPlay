package com.qplay.app;

/**
 * SpeexDSP 软件 AEC 的 Java 封装（原生库 {@code libqplayaec.so}，BSD-3-Clause SpeexDSP + QPlay 自研 JNI）。
 *
 * <p>为什么需要它（2026-12-31 实车取证）：
 * <ul>
 *   <li>S56_HQX 车机 Java 层 {@code AcousticEchoCanceler.create(177)} 恒返回 null；系统输入线程被车机语音服务
 *       （{@code com.tencent.supercar:speechserver}，6 声道 16kHz）以 {@code flags=0} 占着，AudioFlinger 上
 *       该输入线程为 {@code 0 Effect Chains}，通话上行实际没有跑平台 AEC。</li>
 *   <li>把下行通话 PCM 喂给软件 AEC 当参考（在 {@code putData} 入口取参考，配合下行队列限积压把延迟压到 ~120ms），
 *       上行麦克风经 Speex 双路径滤波后再发给手机，不再依赖车机/DSP 的外部 AEC 参考链路。</li>
 * </ul>
 *
 * <p>所有 native 实例方法内部加同一把锁，支持播放侧（SDK 音频线程）与采集侧（自研录音线程）并发调用。
 */
public final class CarLinkSpeexAec {

    private static final boolean LIB_AVAILABLE = loadNativeLib();

    private long handle;
    private final int channels;

    private static boolean loadNativeLib() {
        try {
            System.loadLibrary("qplayaec");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isAvailable() {
        return LIB_AVAILABLE;
    }

    /** @return 创建成功返回非空实例，原生库缺失或初始化失败返回 null。 */
    public static CarLinkSpeexAec create(int sampleRate, int channels, int lagMs) {
        if (!LIB_AVAILABLE) return null;
        try {
            int ch = (channels >= 1 && channels <= 4) ? channels : 1;
            // 20ms 一帧（16k 下 320、32k 下 640 样本）；滤波尾窗 600ms（16k=9600、32k=19200 样本），覆盖管道延迟。
            int frameSize = Math.max(160, (int) (sampleRate * 20L / 1000L));
            int filterLength = Math.max(frameSize, (int) (sampleRate * 600L / 1000L));
            long h = nativeCreate(frameSize, filterLength, sampleRate, ch, lagMs);
            if (h == 0L) return null;
            return new CarLinkSpeexAec(h, ch);
        } catch (Throwable t) {
            return null;
        }
    }

    private CarLinkSpeexAec(long handle, int channels) {
        this.handle = handle;
        this.channels = channels;
    }

    public int channels() {
        return channels;
    }

    /** 喂入单声道 16kHz 参考 PCM（在下行 putData 线程调用）。 */
    public synchronized void pushReference(short[] mono16k, int length) {
        if (handle != 0L && length > 0) {
            nativePushRef(handle, mono16k, length);
        }
    }

    /**
     * 处理交错麦克风 PCM，原地写入 {@code out}。
     * @return 实际输出的样本数（正常等于 {@code numShorts}，格式严格不变）。
     */
    public synchronized int process(short[] micInterleaved, int numShorts, short[] out) {
        if (handle == 0L || numShorts <= 0) return 0;
        int n = nativeProcess(handle, micInterleaved, numShorts, out);
        return n > 0 ? n : numShorts;
    }

    /** 开关麦重启后对齐参考游标并清残余缓冲，但保留已收敛滤波器权重。 */
    public synchronized void syncAfterRestart() {
        if (handle != 0L) nativeSyncAfterRestart(handle);
    }

    public synchronized String stats() {
        if (handle == 0L) return "released";
        try {
            return nativeStats(handle);
        } catch (Throwable t) {
            return "stats-error";
        }
    }

    public synchronized void release() {
        if (handle != 0L) {
            try {
                nativeDestroy(handle);
            } catch (Throwable ignored) {
            } finally {
                handle = 0L;
            }
        }
    }

    private static native long nativeCreate(int frameSize, int filterLength, int sampleRate, int nbMic, int lagMs);
    private static native void nativePushRef(long handle, short[] data, int length);
    private static native int nativeProcess(long handle, short[] inArr, int numShorts, short[] outArr);
    private static native void nativeSyncAfterRestart(long handle);
    private static native String nativeStats(long handle);
    private static native void nativeDestroy(long handle);
}
