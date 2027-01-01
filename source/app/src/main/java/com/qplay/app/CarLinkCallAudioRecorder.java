package com.qplay.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Build;

import com.ucar.vehiclesdk.ICarAudioRecorderListener;
import com.ucar.vehiclesdk.UCarAdapter;
import com.ucar.vehiclesdk.UCarCommon;
import com.ucar.vehiclesdk.player.MediaSessionProvider;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * CarLink 自研麦克风采集器（替代 SDK 的 {@code CarAudioRecorder}，配 {@code setUseCustomAudioRecord(true)}）。
 *
 * <h3>为什么不用 SDK 自带的 CarAudioRecorder（实车取证）</h3>
 * <ul>
 *   <li>SDK 的 {@code stopRecording()} 只对录音线程调 {@code Thread.interrupt()}，不调 {@code AudioRecord.stop()}。
 *       阻塞在 {@code read()} 里的旧线程不会退出，实车 {@code dumpsys audio} 抓到同一 sessionId（57）同时挂着
 *       一条跑了几十秒的旧录音轨和 0.5s 就停的新轨。</li>
 *   <li>旧线程退出时才异步 {@code mCanceler.release()}，把新录音器刚在同一个 sessionId 上建好的 AEC
 *       效果链一并拆掉；加上手机端频繁 START/STOP 麦克风（实测 0.5～1.3 秒重启一次），AEC 滤波器
 *       永远收敛不了，远端直接听到扬声器回音。</li>
 *   <li>通话时若 {@code AudioRecord} 被路由到蓝牙 SCO 麦克风，采集走的是 HFP 链路，绕开车机内置麦 AEC，
 *       还会与原生蓝牙电话抢 SCO。</li>
 * </ul>
 *
 * <h3>本类的保证</h3>
 * <ol>
 *   <li>所有开/停/释放都排在一个单线程串行执行器上，严格按手机请求顺序执行；重复下发相同参数的
 *       {@code onStartRecorder} 幂等跳过，绝不重启正在收敛的 AEC。</li>
 *   <li>停止顺序固定：先置 {@code running=false} → {@code audioRecord.stop()}（立即唤醒阻塞 {@code read()}）
 *       → 等采集线程退出 → 释放 AEC/NS → {@code release()} AudioRecord，全程只由执行器线程释放资源。</li>
 *   <li>通话（{@code isCallActive=true}）用 {@code VOICE_COMMUNICATION(7)} 源（车机 audio_effects.xml 的
 *       preprocess 对 source=7 挂 AEC+NS），会话优先绑定 {@link MediaSessionProvider#getSessionId()}
 *       与下行通话 AudioTrack 同 session，并 {@code setPreferredDevice} 锁定内置麦克风避免漂到 BT SCO。</li>
 *   <li>PCM16 经 SDK 公开入口 {@code UCarAdapter.sendMicRecordData(size, data, 0L)} 回传手机，帧格式与 SDK 原实现一致。</li>
 *   <li>监听挂载必须在 {@code adapter.init()} <b>之后</b>（SDK 在 init 时才建 {@code UCarAudioManager}），
 *       并通过反射复核其 {@code mAudioRecordListener} 确实指向本实例，防重 init 换新实例后监听丢失空指针。</li>
 * </ol>
 */
public final class CarLinkCallAudioRecorder implements ICarAudioRecorderListener {

    public interface Logger {
        void log(String message);
    }

    private static final int SRC_VOICE_COMMUNICATION = 7; // MediaRecorder.AudioSource.VOICE_COMMUNICATION

    private final Context appCtx;
    private final Logger logger;
    private final ExecutorService ctl;
    private final CarLinkCallAudioBridge aecBridge;

    private volatile UCarAdapter adapter;
    private volatile boolean registered = false;
    private Object registeredAudioMgr;

    private static java.lang.reflect.Field sFAdapterAudioMgr;
    private static java.lang.reflect.Field sFMicListenerField;

    static {
        try {
            sFAdapterAudioMgr = UCarAdapter.class.getDeclaredField("mUCarAudioManager");
            sFAdapterAudioMgr.setAccessible(true);
        } catch (Throwable ignored) { }
        try {
            Class<?> amCls = Class.forName("com.ucar.vehiclesdk.audio.UCarAudioManager");
            sFMicListenerField = amCls.getDeclaredField("mAudioRecordListener");
            sFMicListenerField.setAccessible(true);
        } catch (Throwable ignored) { }
    }

    // 以下字段只在 ctl 单线程上读写
    private Session current;

    private static final class Session {
        final AudioRecord record;
        final AcousticEchoCanceler aec;
        final int source;
        final int rate;
        final int channelMask;
        final int encoding;
        final boolean callActive;
        final int sessionId;
        volatile boolean running = true;
        final AtomicBoolean released = new AtomicBoolean(false);
        final CarLinkSpeexAec speex;
        Thread worker;
        int sentPackets = 0;

        Session(AudioRecord record, AcousticEchoCanceler aec, int source, int rate,
                int channelMask, int encoding, boolean callActive, int sessionId,
                CarLinkSpeexAec speex) {
            this.record = record;
            this.aec = aec;
            this.source = source;
            this.rate = rate;
            this.channelMask = channelMask;
            this.encoding = encoding;
            this.callActive = callActive;
            this.sessionId = sessionId;
            this.speex = speex;
        }
    }

    public CarLinkCallAudioRecorder(Context context, Logger logger) {
        this.appCtx = context.getApplicationContext();
        this.logger = logger;
        this.aecBridge = new CarLinkCallAudioBridge(message -> {
            Logger l = this.logger;
            if (l != null) l.log(message);
        });
        this.ctl = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "carlink-mic-ctl");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 挂接（幂等且自愈）：把当前监听挂到 SDK **现存的** {@code UCarAudioManager} 上。
     *
     * <p>2026-12-31 实车 NPE 教训（0.9.30 dropbox 实证）：SDK 的 {@code mUCarAudioManager} 是在
     * {@code adapter.init()} 内部新建的，重 init 会再换一个新实例（其 {@code mAudioRecordListener}
     * 默认为 null）；而 {@code UCarAdapter.registerAudioRecorderListener} 在 {@code mUCarAudioManager==null}
     * 时<b>静默丢弃</b>调用。因此绝不能 init 前调一次就记「已注册」完事，必须每次复核真实字段引用。
     */
    public void attach(UCarAdapter a) {
        if (aecBridge != null) aecBridge.attach(a);
        attachInternal(a);
    }

    private synchronized void attachInternal(UCarAdapter a) {
        if (a == null) return;
        try {
            Object mgr = (sFAdapterAudioMgr != null) ? sFAdapterAudioMgr.get(a) : null;
            if (mgr == null) {
                // 尚未 init：这次调用 SDK 会静默丢掉，保持 registered=false，等 onInitSuccess 再挂。
                adapter = a;
                return;
            }
            Object cur = (sFMicListenerField != null) ? sFMicListenerField.get(mgr) : null;
            if (cur == this && registered && adapter == a && registeredAudioMgr == mgr) {
                return;
            }
            a.registerAudioRecorderListener(this);
            Object after = (sFMicListenerField != null) ? sFMicListenerField.get(mgr) : this;
            boolean ok = (after == this);
            boolean changed = !registered || adapter != a || cur != this || registeredAudioMgr != mgr;
            adapter = a;
            registered = ok;
            registeredAudioMgr = ok ? mgr : null;
            if (changed || !ok) {
                log(ok ? "通话自研录音：已挂接 ICarAudioRecorderListener 到当前 SDK UCarAudioManager"
                       : "✗ 通话自研录音：注册后复核未生效（mAudioRecordListener 非本实例），稍后重试");
            }
        } catch (Throwable t) {
            log("! 通话自研录音：注册监听异常 " + t);
        }
    }

    /** SDK 拆离（deinit）时调用：注销监听并停掉当前采集。 */
    public synchronized void detach() {
        try {
            UCarAdapter a = adapter;
            if (registered && a != null) {
                a.unregisterAudioRecorderListener(this);
            }
        } catch (Throwable ignored) {
        } finally {
            registered = false;
            registeredAudioMgr = null;
            adapter = null;
        }
        stopCaptureAsync("SDK 拆离");
        if (aecBridge != null) aecBridge.release();
    }

    /** 会话收尾（releaseAudio）调用：停采集并销毁本场共享的 Speex AEC 实例。 */
    public void releaseSessionAudio() {
        stopCaptureAsync("releaseSessionAudio");
        if (aecBridge != null) aecBridge.release();
    }

    /** 会话收尾时停止采集（保留监听注册，下次会话直接可用）。 */
    public void stopCaptureAsync(String reason) {
        try {
            ctl.execute(() -> stopCurrentInternal(reason));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onStartRecorder(UCarCommon.AudioFormat format, boolean isCallActive) {
        final int rate = format != null && format.getSampleRate() > 0 ? format.getSampleRate() : 16000;
        final int chMask = format != null && format.getChannelConfig() > 0
                ? format.getChannelConfig() : AudioFormat.CHANNEL_IN_MONO;
        final int enc = format != null && format.getEncodingFormat() > 0
                ? format.getEncodingFormat() : AudioFormat.ENCODING_PCM_16BIT;
        try {
            ctl.execute(() -> startInternal(rate, chMask, enc, isCallActive));
        } catch (Throwable t) {
            log("! 通话自研录音：投递启动失败 " + t);
        }
    }

    @Override
    public void onStopRecorder() {
        stopCaptureAsync("手机 onStopRecorder");
    }

    private void startInternal(int rate, int chMask, int enc, boolean isCallActive) {
        int source = isCallActive ? SRC_VOICE_COMMUNICATION : MediaRecorder.AudioSource.MIC;
        // 完全对齐 SDK 原生 CarAudioRecorder.createAudioRecordBuilder（supportStereoRecord=false 分支）：
        // 手机参数为立体声(12)时，原生并不录 16k 立体声，而是改录 rate*2(32k) 单声道（每帧交错对恰好对应手机 16k 立体声 L/R）。
        boolean stereoParam = (chMask == AudioFormat.CHANNEL_IN_STEREO);
        final int recRate = stereoParam ? rate * 2 : rate;
        final int recMask = stereoParam ? AudioFormat.CHANNEL_IN_MONO : chMask;
        final int recCh = 1;

        // 幂等：同参数已在录音时绝不重建，保住 AEC 收敛与共享 session 的效果链。
        Session cur = current;
        if (cur != null && cur.running && cur.source == source
                && cur.rate == recRate && cur.channelMask == recMask && cur.encoding == enc) {
            log("通话自研录音：同参数重复 onStartRecorder（source=" + source + " rate=" + recRate
                    + "），忽略以保 AEC 连续收敛");
            return;
        }

        // 先彻底停干净旧采集器（含停 read、join、释放 AEC），再建新轨，杜绝双轨并存和旧 AEC 拆新链。
        stopCurrentInternal("切换录音参数");

        UCarAdapter a = adapter;
        if (a == null) {
            log("✗ 通话自研录音：adapter 为空，无法回传麦克风数据");
            return;
        }
        try {
            if (appCtx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                log("✗ 通话自研录音：缺少 RECORD_AUDIO 权限");
                return;
            }
        } catch (Throwable ignored) { }

        AudioRecord rec = null;
        AcousticEchoCanceler aec = null;
        int sharedSession = 0;
        AudioManager amEarly = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        if (isCallActive && amEarly != null) {
            try {
                int beforeMode = amEarly.getMode();
                if (beforeMode != AudioManager.MODE_IN_COMMUNICATION) {
                    amEarly.setMode(AudioManager.MODE_IN_COMMUNICATION);
                    log("通话自研录音：开麦建轨前预置 AudioManager.mode=" + AudioManager.MODE_IN_COMMUNICATION
                            + "（原 mode=" + beforeMode + "，确保 HAL 按通话语音路径开麦）");
                }
            } catch (Throwable t) {
                log("! 预置 AudioManager.mode 异常（继续开麦）: " + t);
            }
        }
        try {
            int minBuf = AudioRecord.getMinBufferSize(recRate, recMask, enc);
            if (minBuf <= 0) minBuf = 4096;
            int bufBytes = Math.max(minBuf * 2, 4096);

            AudioRecord.Builder builder = new AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(recRate)
                            .setChannelMask(recMask)
                            .setEncoding(enc)
                            .build())
                    .setBufferSizeInBytes(bufBytes);

            try {
                sharedSession = MediaSessionProvider.getSessionId();
                Method m = AudioRecord.Builder.class.getDeclaredMethod("setSessionId", int.class);
                m.invoke(builder, sharedSession);
            } catch (Throwable t) {
                sharedSession = 0;
                log("! 通话自研录音：反射 setSessionId 失败（用系统分配 session）: " + t);
            }

            try {
                rec = builder.build();
            } catch (Throwable t) {
                log("! 通话自研录音：带共享 session 建轨失败，回退普通 build(): " + t);
                rec = null;
            }
            if (rec == null || rec.getState() != AudioRecord.STATE_INITIALIZED) {
                if (rec != null) try { rec.release(); } catch (Throwable ignored) { }
                rec = new AudioRecord(source, recRate, recMask, enc, bufBytes);
                sharedSession = 0;
            }
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                log("✗ 通话自研录音：AudioRecord 初始化失败（source=" + source + " rate=" + recRate + " chMask=" + recMask + "）");
                try { rec.release(); } catch (Throwable ignored) { }
                return;
            }

            // 锁定内置麦克风，避免通话态被路由到蓝牙 SCO 麦克风（绕过 AEC 且串入 HFP 回路）。
            preferBuiltInMic(rec);

            // AEC：通话优先走自研 Speex 软件 AEC（输入独立、参考由下行队列喂入，不依赖车机 DSP AEC 参考）。
            // 软件 AEC 不可用（库缺失或非 16k 上行）时才回退 Android 平台 AcousticEchoCanceler。
            CarLinkSpeexAec speex = null;
            if (isCallActive) {
                speex = aecBridge.beginCallCapture(recRate, recCh);
            }
            if (isCallActive && speex == null) {
                try {
                    if (AcousticEchoCanceler.isAvailable()) {
                        aec = AcousticEchoCanceler.create(rec.getAudioSessionId());
                        if (aec != null) {
                            aec.setEnabled(true);
                            log("通话自研录音 AEC：available=true create=OK enabled=" + aec.getEnabled()
                                    + "（录音 session=" + rec.getAudioSessionId() + "）");
                        } else {
                            log("✗ 通话自研录音 AEC：AcousticEchoCanceler.create 返回 null");
                        }
                    } else {
                        log("✗ 通话自研录音 AEC：设备报告 AcousticEchoCanceler.isAvailable=false");
                    }
                } catch (Throwable t) {
                    log("! 通话自研录音 AEC 创建异常: " + t);
                }
            }

            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                Thread.sleep(30L);
                if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) rec.startRecording();
            }

            final Session s = new Session(rec, aec, source, recRate, recMask, enc,
                    isCallActive, rec.getAudioSessionId(), speex);
            current = s;
            final int readChunkSamples = Math.max(160, recRate * 20 / 1000);
            Thread worker = new Thread(() -> captureLoop(s, a, readChunkSamples), "carlink-mic-read");
            worker.setDaemon(true);
            s.worker = worker;

            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            int mode = -1;
            try { if (am != null) mode = am.getMode(); } catch (Throwable ignored) { }
            log("✓ 通话自研录音已启动：source=" + source + " 原参rate=" + rate + " 原参chMask=" + chMask
                    + " → 实建rate=" + recRate + " 实建chMask=" + recMask + " 读块=" + readChunkSamples + "样本"
                    + " 录音session=" + s.sessionId + "（下行共享session=" + sharedSession + "）"
                    + " 路由输入=" + routedDeviceDesc(rec) + " AudioManager.mode=" + mode
                    + " speakerphone=" + safeSpeakerphone(am));
            worker.start();
        } catch (Throwable t) {
            log("✗ 通话自研录音启动异常: " + t);
            if (aec != null) try { aec.release(); } catch (Throwable ignored) { }
            if (rec != null) {
                try { rec.stop(); } catch (Throwable ignored) { }
                try { rec.release(); } catch (Throwable ignored) { }
            }
            current = null;
        }
    }

    private void captureLoop(Session s, UCarAdapter a, int samplesPerChunk) {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO); } catch (Throwable ignored) { }
        // 按 20ms 小块读取并发送，与 SDK 原生节奏一致，降低上行延迟与成块抖动
        short[] buf = new short[Math.max(samplesPerChunk * 4, 2048)];
        short[] outBuf = s.speex != null ? new short[buf.length] : null;
        int errors = 0;
        long winStart = android.os.SystemClock.uptimeMillis();
        int winRawPeak = 0, winOutPeak = 0, winOk = 0, winFail = 0, winReads = 0;
        long winRawSum = 0, winOutSum = 0, winSamples = 0;
        long totalOk = 0, totalFail = 0;
        try {
            while (s.running) {
                int n;
                try {
                    n = s.record.read(buf, 0, samplesPerChunk);
                } catch (Throwable t) {
                    if (s.running) log("! 通话自研录音 read 异常: " + t);
                    break;
                }
                if (!s.running) break;
                if (n > 0) {
                    errors = 0;
                    winReads++;
                    for (int i = 0; i < n; i++) {
                        int v = buf[i] == Short.MIN_VALUE ? 32767 : Math.abs(buf[i]);
                        if (v > winRawPeak) winRawPeak = v;
                        winRawSum += v;
                    }
                    winSamples += n;
                    try {
                        short[] arr;
                        int len;
                        if (s.speex != null) {
                            int m = s.speex.process(buf, n, outBuf);
                            for (int i = 0; i < m; i++) {
                                int v = outBuf[i] == Short.MIN_VALUE ? 32767 : Math.abs(outBuf[i]);
                                if (v > winOutPeak) winOutPeak = v;
                                winOutSum += v;
                            }
                            arr = (m == outBuf.length) ? outBuf : java.util.Arrays.copyOf(outBuf, m);
                            len = arr.length;
                        } else {
                            arr = (n == buf.length) ? buf : java.util.Arrays.copyOf(buf, n);
                            winOutPeak = Math.max(winOutPeak, winRawPeak);
                            len = arr.length;
                        }
                        // SDK 的 sendMicRecordData 内部执行 shortBuffer.put(data) 整个数组塞入 size*2 字节缓冲，
                        // 数组长度必须严格等于 size，否则部分读时抛 BufferOverflowException。
                        boolean ok = a.sendMicRecordData(len, arr, 0L);
                        if (ok) { winOk++; totalOk++; s.sentPackets++; } else { winFail++; totalFail++; }
                    } catch (Throwable t) {
                        winFail++;
                        log("! 通话自研录音 sendMicRecordData 异常: " + t);
                    }
                    long nowMs = android.os.SystemClock.uptimeMillis();
                    if (nowMs - winStart >= 2000L) {
                        String sp = s.speex != null ? s.speex.stats() : "speex=off";
                        int rawAvg = winSamples > 0 ? (int) (winRawSum / winSamples) : 0;
                        int outAvg = winSamples > 0 ? (int) (winOutSum / winSamples) : 0;
                        log("通话上行 2s：原始峰值/均值=" + winRawPeak + "/" + rawAvg
                                + " AEC后峰值/均值=" + winOutPeak + "/" + outAvg
                                + " 读块=" + winReads + " 发送OK=" + winOk + " 失败=" + winFail
                                + "（累计OK=" + totalOk + "） | " + sp);
                        winStart = nowMs;
                        winRawPeak = 0; winOutPeak = 0; winOk = 0; winFail = 0; winReads = 0;
                        winRawSum = 0; winOutSum = 0; winSamples = 0;
                    }
                } else if (n < 0) {
                    errors++;
                    if (errors == 1 || errors == 10) {
                        log("! 通话自研录音 read 返回错误码 " + n + "（连续 " + errors + " 次）");
                    }
                    if (errors >= 30 || n == AudioRecord.ERROR_DEAD_OBJECT) break;
                    try { Thread.sleep(10L); } catch (InterruptedException e) { break; }
                }
            }
        } finally {
            final boolean unexpected = s.running && !s.released.get();
            s.running = false;
            // 资源统一回执行器线程释放；若仍在录音态被异常退出，顺手清掉 current 引用。
            ctl.execute(() -> {
                if (sessionEquals(s)) current = null;
                releaseSessionResources(s);
                if (unexpected) {
                    log("通话自研录音：采集线程异常结束，已清理（共发送 " + s.sentPackets + " 包）");
                }
            });
        }
    }

    private boolean sessionEquals(Session s) {
        return current == s;
    }

    private void stopCurrentInternal(String reason) {
        Session s = current;
        if (s == null) return;
        current = null;
        s.running = false;
        try { s.record.stop(); } catch (Throwable ignored) { }
        Thread w = s.worker;
        if (w != null && w != Thread.currentThread()) {
            try { w.join(600L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        releaseSessionResources(s);
        if (s.speex != null && aecBridge != null) aecBridge.endCallCapture();
        log("通话自研录音已停止并释放（" + reason + "，发送 " + s.sentPackets + " 包"
                + (s.speex != null && aecBridge != null ? "；AEC/队列现场=" + aecBridge.sessionSummary() : "") + "）");
    }

    /** 只在 ctl 线程执行；s.released 保证 AEC/AudioRecord 绝不重复释放。 */
    private void releaseSessionResources(Session s) {
        if (!s.released.compareAndSet(false, true)) return;
        if (s.aec != null) {
            try { s.aec.release(); } catch (Throwable ignored) { }
        }
        try { s.record.stop(); } catch (Throwable ignored) { }
        try { s.record.release(); } catch (Throwable ignored) { }
    }

    private void preferBuiltInMic(AudioRecord rec) {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    boolean ok = rec.setPreferredDevice(d);
                    log("通话自研录音：setPreferredDevice(内置麦) = " + ok);
                    return;
                }
            }
        } catch (Throwable t) {
            log("! 设置内置麦偏好失败（忽略）: " + t);
        }
    }

    private static String routedDeviceDesc(AudioRecord rec) {
        if (Build.VERSION.SDK_INT < 23) return "n/a";
        try {
            AudioDeviceInfo d = rec.getRoutedDevice();
            if (d == null) return "null";
            return "type=" + d.getType() + " id=" + d.getId();
        } catch (Throwable t) {
            return "err";
        }
    }

    private static boolean safeSpeakerphone(AudioManager am) {
        try { return am != null && am.isSpeakerphoneOn(); } catch (Throwable t) { return false; }
    }

    private void log(String msg) {
        try { if (logger != null) logger.log(msg); } catch (Throwable ignored) { }
    }
}
