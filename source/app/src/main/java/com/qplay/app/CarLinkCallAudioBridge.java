package com.qplay.app;

import android.media.AudioTrack;

import com.ucar.vehiclesdk.UCarAdapter;
import com.ucar.vehiclesdk.UCarCommon;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 通话「低延迟下行队列 + 软件 AEC 参考」桥接器（零替换 SDK 字段引用版）。
 *
 * <h3>为什么不能替换 PlayThread.mPcmQueue 字段（0.9.32 / 0.9.34 实车教训）</h3>
 * <p>{@code PlayThread.run()} 是常驻循环，ART JIT 编译后会把对 {@code private final mPcmQueue} 字段的
 * 读取做循环不变量外提/缓存。反射中途改字段后，反射 {@code get} 看到的是新对象，但 JIT 循环仍在读
 * 旧队列对象 —— 结果新 PCM 全写进新队列无人消费、播放线程在旧队列空等，实车 AudioTrack 显示
 * {@code stop() called with 0 frames delivered}（整通电话一帧都没送进音轨）。
 *
 * <h3>本版保证：绝不动 PlayThread / AudioPlayerV2 的任何字段引用</h3>
 * <ol>
 *   <li>通过反射读取一次 SDK 原 {@code AudioQueueManager} 内部的 {@code mBufferQueue}
 *       （{@code LinkedBlockingQueue} 对象本身终生不换）与 {@code mTotalRemaining}
 *       （{@code AtomicInteger} 对象本身终生不换）的实例引用。</li>
 *   <li>独立守护线程每 15ms 先只读快照提取参考 PCM，再做两件事：
 *       <ul>
 *         <li>压掉 SDK 的 1.2 倍速快放（{@code mFastBufferingBytes} 抬到 900ms 下限）：手机下行按
 *             400~600ms 突发到达（平均速率≈实时），队列在 200~900ms 间震荡，SDK 缓冲目标上限仅
 *             300ms（快放阈值 600ms），每次突发都会触发 {@code setSpeed(1.2)} 时间压缩——听感即
 *             「快进」。0.9.38 在 {@code updateAudioPlayParams} 每次被手机远程调用改回后重新强制抬高，
 *             突发改为被队列静默吸收（延迟峰值 ≤900ms，无变速无丢数据）。</li>
 *         <li>高低水位迟滞削积压退化为纯安全网：仅当排队超过 1500ms（持续超发导致延迟爆炸）才
 *             从队首 {@code poll()} 削到 900ms（且不低于 SDK {@code mBuffingBytes + 2048B}），带 2s
 *             冷却。0.9.37 的 550/320ms 会抢在 SDK 变速之前砍掉 230~520ms 真实语音（每次突发
 *             吞一段话），0.9.38 实车日志证实后废弃。</li>
 *         <li>温和变速排水（0.9.39）：0.9.38 的「突发全部由队列静默吸收」虽不吞字，但延迟堆到
 *             900ms+（实车感知约 2s）。现按 {@code AudioTrack.playbackHead} 实测播放延迟，
 *             超过 600ms 用 SDK 自带 {@code setSpeed(1.05)}、超过 850ms 用 {@code setSpeed(1.10)}
 *             温和排水（时间拉伸幅度小，无「快进感」），低于 450ms 恢复 1.0 倍速。</li>
 *       </ul></li>
 *   <li>参考 PCM 动态对齐（0.9.39）：快照差分出的新块经重采样/混单后写入带到达顺序的
 *       10s 参考历史环；每 tick 用 {@code AudioTrack.playbackHead} 实测播放延迟
 *       （队列剩余 + AudioTrack 积压），消费游标锁定「扬声器正在发声的那一帧」并按实测漂移跟随，
 *       再喂给 Speex。0.9.38 及之前的固定 380ms 滞后在队列深度动态漂移（200~900ms+）时彻底失配，
 *       实车日志证实 AEC 近乎空转（原始均值 132 vs AEC后均值 120），对方听到回音。</li>
 * </ol>
 */
public final class CarLinkCallAudioBridge {

    public interface Logger {
        void log(String message);
    }

    private static final long SCAN_INTERVAL_MS = 200L;
    private static final long WORKER_TICK_MS = 15L;
    /** 高水位（触发削积压）：1500ms 纯安全网——只拦截持续超发导致的延迟爆炸，普通突发（峰值 ≤900ms）绝不削。 */
    private static final int TRIM_HIGH_WATER_MS = 1500;
    /** 低水位（削到此为止）：900ms，削完仍留有充足块供播放线程连续消费，且高于 SDK 快放阈值。 */
    private static final int TRIM_LOW_WATER_MS = 900;
    /** 两次削积压的最小间隔（迟滞冷却），避免抖动期间锯齿式连续丢段。 */
    private static final long TRIM_COOLDOWN_MS = 2000L;
    /**
     * SDK 快放（{@code setSpeed(1.2)} 时间压缩）触发阈值的强制下限：900ms。
     * SDK 通话流缓冲目标上限 300ms（手机远程调节，{@code mMaxBufferingLen=300} 不可越过），
     * 快放阈值 = 2×目标 ≤ 600ms，低于手机下行 400~600ms 突发峰值，每次突发必然触发 1.2 倍速。
     * 监控线程在 {@code updateAudioPlayParams} 每次改回后重新抬到 900ms，变速改由下方「温和变速」自控。
     */
    private static final int FAST_SPEED_SUPPRESS_MS = 900;
    /**
     * JNI 参考滞后残余：80ms（≈硬件输出延迟）。
     * 0.9.39 起参考对齐主体移到 Java 侧：按 {@code AudioTrack.playbackHead} 实测播放延迟
     * （队列剩余 + AudioTrack 积压）动态对齐后喂 JNI，JNI 只保留固定硬件残余偏置。
     * 0.9.38 及之前定死 380ms，但 0.9.38 突发改为队列静默吸收后实际播放延迟在 200~900ms+ 间漂移，
     * 固定滞后彻底失配——实车日志「原始均值 132 vs AEC后均值 120」证实 AEC 近乎空转，对方听到回音。
     */
    private static final int REF_LAG_MS = 80;
    /** 温和变速第 1 档：实测播放延迟超过 600ms → 1.05 倍排水。 */
    private static final int SPEED_STEP1_MS = 600;
    /** 温和变速第 2 档：实测播放延迟超过 850ms → 1.10 倍排水。 */
    private static final int SPEED_STEP2_MS = 850;
    /** 实测播放延迟低于 450ms → 恢复 1.0 倍速。 */
    private static final int SPEED_RESTORE_MS = 450;
    private static final float SPEED_STEP1 = 1.05f;
    private static final float SPEED_STEP2 = 1.10f;
    /** 播放延迟 EMA 平滑系数（每 tick 5%，抗突发瞬时尖峰）。 */
    private static final float LAT_EMA_ALPHA = 0.05f;
    /** Java 侧参考历史环容量：10 秒（单声道 16kHz short）。 */
    private static final int REF_HISTORY_SEC = 10;

    private final Logger logger;
    private final Object lock = new Object();

    private volatile android.os.Handler sdkHandler;
    private Object apmObj;
    private Field fPlayers;
    private Field fPcmThread;
    private Field fTrack;
    private Field fPcmQueue;

    private Field fAqBufferQ;
    private Field fAqRemaining;
    private Field fPtBuffingBytes;
    private Field fPtRestoreBytes;
    private Field fPtFastBytes;
    private Field fPtCurSpeed;
    private java.lang.reflect.Method fPtSetSpeed;

    private volatile boolean running = false;
    private Thread workerThread;
    private final CopyOnWriteArrayList<QueueMonitor> monitors = new CopyOnWriteArrayList<>();

    private boolean nativeMissingLogged = false;
    private CarLinkSpeexAec aec;
    private int aecMicChannels;
    private int aecTargetRate = 16000;

    private byte[] refCarry = new byte[0];
    private int lastSrcRate = -1;
    private int lastSrcCh = -1;
    private final AtomicLong refChunksFed = new AtomicLong(0);

    private static final class QueueMonitor {
        final Object player;
        final int typeVal;
        final int rate;
        final int channels;
        final BlockingQueue<ByteBuffer> bufferQueue;
        final AtomicInteger totalRemaining;
        final Object playThread;
        final int highWaterBytes;
        final int lowWaterBytes;
        final int minFloorBytes;
        final int speedFloorBytes;
        final AtomicLong droppedBytes = new AtomicLong(0);
        final AtomicLong trimEvents = new AtomicLong(0);
        final AtomicLong speedForces = new AtomicLong(0);
        final AtomicLong speedChanges = new AtomicLong(0);
        /** 进入队列的累计字节（快照增量统计，播放延迟测量的分子之一）。 */
        final AtomicLong cumInBytes = new AtomicLong(0);
        volatile long lastTrimMs;
        Object[] prevSnapshot;

        // —— 动态参考对齐（0.9.39）——
        /** 单声道 16kHz 参考历史环（容量 {@link #REF_HISTORY_SEC} 秒）。 */
        short[] refHist;
        /** 环采样率（= aecTargetRate），变了则重建环。 */
        int histRate;
        /** 累计写入环的样本数（绝对游标）。 */
        long refIn;
        /** 参考消费游标（绝对样本索引，对应「扬声器正在发声的那一帧」）。 */
        long refOut;
        boolean refOutStarted;
        /** 实测播放延迟 EMA（含硬件输出偏置，ms）。 */
        double latEmaMs;
        /** 最近一次原始测量（不含 EMA，变速判定用；NaN=测量不可用）。 */
        double lastMeasLatMs = Double.NaN;
        long lastRefFeedMs;
        /** AudioTrack playbackHead 累计（track 重建时归零）。 */
        long headBase;
        long lastHeadU;

        QueueMonitor(Object player, Object playThread, int typeVal, int rate, int channels,
                     BlockingQueue<ByteBuffer> bufferQueue, AtomicInteger totalRemaining,
                     int highWaterBytes, int lowWaterBytes, int minFloorBytes, int speedFloorBytes) {
            this.player = player;
            this.playThread = playThread;
            this.typeVal = typeVal;
            this.rate = rate;
            this.channels = channels;
            this.bufferQueue = bufferQueue;
            this.totalRemaining = totalRemaining;
            this.highWaterBytes = highWaterBytes;
            this.lowWaterBytes = lowWaterBytes;
            this.minFloorBytes = minFloorBytes;
            this.speedFloorBytes = speedFloorBytes;
        }
    }

    public CarLinkCallAudioBridge(Logger logger) {
        this.logger = logger;
    }

    private final Runnable scanRunnable = new Runnable() {
        @Override public void run() {
            android.os.Handler h = sdkHandler;
            try {
                scanCallPlayers();
            } catch (Throwable ignored) {
            }
            if (running && h != null) {
                h.postDelayed(this, SCAN_INTERVAL_MS);
            }
        }
    };

    /** 挂接 SDK 播放器扫描（幂等，可在多次 attach 中安全重复调用）。 */
    public synchronized void attach(UCarAdapter adapter) {
        if (adapter == null) return;
        try {
            Field fUcaMgr = UCarAdapter.class.getDeclaredField("mUCarAudioManager");
            fUcaMgr.setAccessible(true);
            Object ucaMgr = fUcaMgr.get(adapter);
            if (ucaMgr == null) return;
            Field fApm = ucaMgr.getClass().getDeclaredField("mAudioPlayerMgr");
            fApm.setAccessible(true);
            Object apm = fApm.get(ucaMgr);
            if (apm == null) return;

            if (running && apm == apmObj && sdkHandler != null) return;

            Field fMap = apm.getClass().getDeclaredField("mPlayers");
            fMap.setAccessible(true);
            Field fHandler = apm.getClass().getDeclaredField("mHandler");
            fHandler.setAccessible(true);
            Object h = fHandler.get(apm);
            if (!(h instanceof android.os.Handler)) return;

            stopThreads();
            apmObj = apm;
            fPlayers = fMap;
            sdkHandler = (android.os.Handler) h;
            monitors.clear();
            startWorker();
            running = true;
            sdkHandler.post(scanRunnable);
        } catch (Throwable t) {
            log("! 通话下行桥接：attach 失败 " + t);
        }
    }

    /** 会话结束调用：停止后台扫描与削积压线程，并释放软件 AEC。 */
    public synchronized void release() {
        stopThreads();
        synchronized (lock) {
            if (aec != null) {
                aec.release();
                aec = null;
            }
            aecMicChannels = 0;
            monitors.clear();
        }
    }

    private void stopThreads() {
        running = false;
        android.os.Handler h = sdkHandler;
        if (h != null) {
            try { h.removeCallbacks(scanRunnable); } catch (Throwable ignored) { }
        }
        Thread t = workerThread;
        if (t != null) {
            t.interrupt();
            workerThread = null;
        }
    }

    private void startWorker() {
        Thread t = new Thread(() -> {
            while (running && !Thread.currentThread().isInterrupted()) {
                try {
                    tickAllQueues();
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(WORKER_TICK_MS);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "carlink-call-aq-trim");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        workerThread = t;
        t.start();
    }

    private void tickAllQueues() {
        for (QueueMonitor m : monitors) {
            // 0) 压制 SDK 1.2 倍速快放：updateAudioPlayParams（手机远程每 ~60ms 一次）会把
            //    mFastBufferingBytes 改回 2×缓冲目标（≤600ms），低于突发峰值必然触发变速；
            //    这里发现被改回就重新抬到 FAST_SPEED_SUPPRESS_MS 下限（突发改由队列静默吸收）。
            if (fPtFastBytes != null) {
                try {
                    if (fPtFastBytes.getInt(m.playThread) < m.speedFloorBytes) {
                        fPtFastBytes.setInt(m.playThread, m.speedFloorBytes);
                        long forces = m.speedForces.incrementAndGet();
                        if (forces == 1L || forces % 400L == 0L) {
                            log("通话下行：已抬高 SDK 快放阈值至 " + (m.speedFloorBytes * 1000L / (m.rate * 2L * m.channels))
                                    + "ms（第 " + forces + " 次强制，防 1.2 倍速吞音）");
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            // 1) 只读快照：统计新入队字节 + 提取参考 PCM（必须在任何 poll() 之前做，否则被削掉的数据连参考一起丢）
            Object[] cur = null;
            try {
                cur = m.bufferQueue.toArray();
            } catch (Throwable t) {
                cur = null;
            }
            if (cur != null) {
                List<ByteBuffer> added = newlyAddedChunks(m.prevSnapshot, cur);
                m.prevSnapshot = cur;
                for (ByteBuffer b : added) {
                    try {
                        if (b == null) continue;
                        ByteBuffer dup = b.duplicate();
                        int n = dup.remaining();
                        if (n <= 0 || n > 65536) continue;
                        m.cumInBytes.addAndGet(n);
                        if (aec != null) {
                            byte[] arr = new byte[n];
                            dup.get(arr);
                            onDownlinkPcm(arr, arr.length, m.rate, m.channels, m);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            // 1b) 动态参考对齐：按实测播放延迟（队列剩余 + AudioTrack 积压）对齐游标后喂 JNI
            if (aec != null) {
                alignAndFeedRef(m);
            }
            // 1c) 温和变速：延迟超限就 1.05/1.10 倍温和排水（替代 0.9.38 的「队列静默吸收到 900ms」高延迟）
            applyGentleSpeed(m);

            // 2) 高低水位迟滞削积压（绝不削穿 SDK 预缓冲门槛，保证 PlayThread 不进入 waitBufferFilled 干等）
            int rem = m.totalRemaining.get();
            if (rem > m.highWaterBytes) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - m.lastTrimMs < TRIM_COOLDOWN_MS) continue;
                int floor = Math.max(m.lowWaterBytes, m.minFloorBytes);
                try {
                    if (fPtBuffingBytes != null) {
                        int bb = fPtBuffingBytes.getInt(m.playThread);
                        floor = Math.max(floor, bb + 2048);
                    }
                    if (fPtRestoreBytes != null) {
                        int rb = fPtRestoreBytes.getInt(m.playThread);
                        floor = Math.max(floor, rb + 2048);
                    }
                } catch (Throwable ignored) {
                }

                int before = rem;
                int loopGuard = 0;
                while (rem > floor && loopGuard < 512) {
                    ByteBuffer b = m.bufferQueue.poll();
                    if (b == null) break;
                    int len = b.remaining();
                    rem = m.totalRemaining.addAndGet(-len);
                    m.droppedBytes.addAndGet(len);
                    loopGuard++;
                }
                m.lastTrimMs = now;
                long ev = m.trimEvents.incrementAndGet();
                int bytesPerSec = Math.max(1, m.rate * 2 * m.channels);
                log("通话下行延迟控制第" + ev + "次削切：排队 " + (before * 1000 / bytesPerSec) + "ms 超过高水位 "
                        + (m.highWaterBytes * 1000 / bytesPerSec) + "ms，削至 " + Math.max(0, rem * 1000 / bytesPerSec)
                        + "ms（本次削 " + (before - Math.max(0, rem)) + "B，累计削 " + m.droppedBytes.get() + "B，保留下限 "
                        + (floor * 1000 / bytesPerSec) + "ms）");
            }
        }
    }

    /**
     * 实测当前播放延迟（ms）：从「块进入队列」到「扬声器实际播出」的总时长
     * = 队列剩余 + AudioTrack 内部积压（written - playbackHead）。测量不可用返回 NaN。
     */
    private double measurePlayoutLatencyMs(QueueMonitor m) {
        try {
            Object tr = fTrack.get(m.playThread);
            if (!(tr instanceof AudioTrack)) return Double.NaN;
            AudioTrack t = (AudioTrack) tr;
            if (t.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) return Double.NaN;
            long headU = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
            if (headU < m.lastHeadU) {
                m.headBase = 0; /* track 被重建，位置重置 */
            }
            m.lastHeadU = headU;
            long playedBytes = (m.headBase + headU) * 2L * m.channels;
            int rem = m.totalRemaining.get();
            long written = m.cumInBytes.get() - m.droppedBytes.get() - rem;
            long atFill = written - playedBytes;
            if (atFill < 0) atFill = 0;
            long bps = (long) m.rate * 2L * m.channels;
            return (rem + atFill) * 1000.0 / bps;
        } catch (Throwable t) {
            return Double.NaN;
        }
    }

    /**
     * 动态参考对齐喂入：游标按「实测播放延迟 EMA + 80ms 硬件偏置」锁定到「扬声器正在发声的那一帧」，
     * 每 tick 以实时速率推进，偏差用有界 slew 校正（追赶最多 2 倍速、回退最多 10%）。
     * 参考 PCM 从带到达顺序的历史环中取，播放延迟漂移时对齐跟着漂移——固定滞后方案的核心缺陷由此消除。
     */
    private void alignAndFeedRef(QueueMonitor m) {
        if (m.refHist == null) return;
        int dstRate = m.histRate;
        int cap = m.refHist.length;
        long now = android.os.SystemClock.uptimeMillis();
        double latMs = measurePlayoutLatencyMs(m);
        m.lastMeasLatMs = latMs;
        if (Double.isNaN(latMs)) latMs = 300 + 100; /* 测量不可用退回常态估计：队列 300 + 硬件 100 */
        m.latEmaMs = (m.latEmaMs <= 0) ? latMs : m.latEmaMs + (latMs - m.latEmaMs) * LAT_EMA_ALPHA;
        long target = m.refIn - (long) (m.latEmaMs * dstRate / 1000.0);
        if (!m.refOutStarted) {
            if (target <= 0) return; /* 参考还没攒够一个延迟周期 */
            m.refOut = Math.max(0, Math.min(target, m.refIn - 1));
            m.refOutStarted = true;
            m.lastRefFeedMs = now;
            log("AEC 参考动态对齐启动：实测播放延迟 EMA=" + (int) m.latEmaMs + "ms（游标锁定后按实测漂移跟随）");
        }
        long elapsed = now - m.lastRefFeedMs;
        m.lastRefFeedMs = now;
        if (elapsed <= 0 || elapsed > 500) elapsed = WORKER_TICK_MS; /* GC/后台限流导致的超长间隔不猛跳 */
        long advance = dstRate * elapsed / 1000L;
        long base = m.refOut + advance;
        long err = target - base;
        long newOut;
        if (err >= 0) {
            newOut = base + Math.min(err, advance); /* 落后时最多 2 倍实时追赶 */
        } else {
            newOut = base + Math.max(err, -Math.max(1L, advance / 10L)); /* 延迟回升时最多回退 10% */
        }
        long histStart = m.refIn - cap;
        if (newOut >= m.refIn) newOut = m.refIn - 1; /* 只喂已到达的数据，不足部分下 tick 追 */
        if (newOut < histStart) newOut = histStart;
        int n = (int) Math.min(newOut - m.refOut, 8192);
        if (n > 0) {
            short[] seg = new short[n];
            for (int i = 0; i < n; i++) {
                seg[i] = m.refHist[(int) ((m.refOut + i) % cap)];
            }
            aec.pushReference(seg, n);
        }
        m.refOut = newOut;
    }

    /** 温和变速：实测延迟超档位就调用 SDK 自带 {@code setSpeed} 排水（1.05/1.10），低于恢复线回 1.0。 */
    private void applyGentleSpeed(QueueMonitor m) {
        if (fPtSetSpeed == null) return;
        double lat = m.lastMeasLatMs;
        if (Double.isNaN(lat)) return;
        float cur = 1.0f;
        try {
            if (fPtCurSpeed != null) cur = fPtCurSpeed.getFloat(m.playThread);
        } catch (Throwable ignored) {
        }
        float want;
        if (lat > SPEED_STEP2_MS) {
            want = SPEED_STEP2;
        } else if (lat > SPEED_STEP1_MS) {
            want = (cur > 1.0f) ? cur : SPEED_STEP1; /* 1~2 档之间保持当前档位继续排水，避免抖动 */
        } else if (lat < SPEED_RESTORE_MS) {
            want = 1.0f;
        } else {
            want = cur;
        }
        if (Math.abs(want - cur) > 0.001f) {
            try {
                fPtSetSpeed.invoke(m.playThread, want);
                m.speedChanges.incrementAndGet();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 追加转换好的单声道 16k 参考样本到历史环（到达顺序即播放顺序）。 */
    private void appendRefHistory(QueueMonitor m, short[] s, int n) {
        if (n <= 0) return;
        int dstRate = aecTargetRate;
        if (m.refHist == null || m.histRate != dstRate) {
            m.refHist = new short[dstRate * REF_HISTORY_SEC];
            m.histRate = dstRate;
            m.refIn = 0;
            m.refOut = 0;
            m.refOutStarted = false;
        }
        int cap = m.refHist.length;
        for (int i = 0; i < n; i++) {
            m.refHist[(int) ((m.refIn + i) % cap)] = s[i];
        }
        m.refIn += n;
        refChunksFed.incrementAndGet();
    }

    /**
     * 纯函数：利用「消费者与削积压都只从队首移除」的性质，找 prev 后缀与 cur 前缀的最大引用重叠，
     * 返回 cur 中尚未出现在上一快照里的新块。JVM 单测可直接验证。
     */
    static List<ByteBuffer> newlyAddedChunks(Object[] prev, Object[] cur) {
        List<ByteBuffer> out = new ArrayList<>();
        if (cur == null) return out;
        if (prev == null || prev.length == 0) {
            for (Object o : cur) if (o instanceof ByteBuffer) out.add((ByteBuffer) o);
            return out;
        }
        int maxK = Math.min(prev.length, cur.length);
        int overlap = 0;
        for (int k = maxK; k >= 1; k--) {
            boolean match = true;
            int prevStart = prev.length - k;
            for (int j = 0; j < k; j++) {
                if (prev[prevStart + j] != cur[j]) {
                    match = false;
                    break;
                }
            }
            if (match) { overlap = k; break; }
        }
        for (int i = overlap; i < cur.length; i++) {
            if (cur[i] instanceof ByteBuffer) out.add((ByteBuffer) cur[i]);
        }
        return out;
    }

    private void scanCallPlayers() throws Exception {
        Object apm = apmObj;
        Field fMap = fPlayers;
        if (apm == null || fMap == null) return;
        Object mapObj = fMap.get(apm);
        if (!(mapObj instanceof Map)) return;
        Map<Object, Object> players = (Map<Object, Object>) mapObj;

        for (QueueMonitor old : monitors) {
            boolean found = false;
            for (Object v : players.values()) {
                if (v == old.player) { found = true; break; }
            }
            if (!found) monitors.remove(old);
        }

        for (Map.Entry<Object, Object> e : players.entrySet()) {
            Object k = e.getKey();
            Object player = e.getValue();
            if (!(k instanceof UCarCommon.AudioType) || player == null) continue;
            int typeVal = ((UCarCommon.AudioType) k).getValue();
            if (!CarLinkAudioChannelPolicy.isCallType(typeVal)) continue;

            boolean exists = false;
            for (QueueMonitor m : monitors) if (m.player == player) { exists = true; break; }
            if (exists) continue;

            try {
                if (fPcmThread == null) {
                    fPcmThread = player.getClass().getDeclaredField("mPcmPlayThread");
                    fPcmThread.setAccessible(true);
                }
                Object pt = fPcmThread.get(player);
                if (pt == null) continue;
                if (fPcmQueue == null) {
                    fPcmQueue = pt.getClass().getDeclaredField("mPcmQueue");
                    fPcmQueue.setAccessible(true);
                }
                Object origAq = fPcmQueue.get(pt);
                if (origAq == null) continue;

                if (fTrack == null) {
                    fTrack = pt.getClass().getDeclaredField("mTrack");
                    fTrack.setAccessible(true);
                }
                Object tr = fTrack.get(pt);
                if (!(tr instanceof AudioTrack)) continue;
                int rate = ((AudioTrack) tr).getSampleRate();
                int ch = ((AudioTrack) tr).getChannelCount();
                if (rate <= 0 || ch <= 0) continue;

                if (fAqBufferQ == null) {
                    fAqBufferQ = origAq.getClass().getDeclaredField("mBufferQueue");
                    fAqBufferQ.setAccessible(true);
                }
                if (fAqRemaining == null) {
                    fAqRemaining = origAq.getClass().getDeclaredField("mTotalRemaining");
                    fAqRemaining.setAccessible(true);
                }
                Object bqObj = fAqBufferQ.get(origAq);
                Object remObj = fAqRemaining.get(origAq);
                if (!(bqObj instanceof BlockingQueue) || !(remObj instanceof AtomicInteger)) {
                    log("! 通话队列内部结构字段类型不符（不接管，保持原生）");
                    continue;
                }
                @SuppressWarnings("unchecked")
                BlockingQueue<ByteBuffer> bq = (BlockingQueue<ByteBuffer>) bqObj;
                AtomicInteger rem = (AtomicInteger) remObj;

                if (fPtBuffingBytes == null) {
                    try {
                        fPtBuffingBytes = pt.getClass().getDeclaredField("mBuffingBytes");
                        fPtBuffingBytes.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                }
                if (fPtRestoreBytes == null) {
                    try {
                        fPtRestoreBytes = pt.getClass().getDeclaredField("mRestoreBufferingBytes");
                        fPtRestoreBytes.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                }
                if (fPtFastBytes == null) {
                    try {
                        fPtFastBytes = pt.getClass().getDeclaredField("mFastBufferingBytes");
                        fPtFastBytes.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                }
                if (fPtSetSpeed == null) {
                    try {
                        fPtSetSpeed = pt.getClass().getDeclaredMethod("setSpeed", float.class);
                        fPtSetSpeed.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                }
                if (fPtCurSpeed == null) {
                    try {
                        fPtCurSpeed = pt.getClass().getDeclaredField("mCurrentSpeed");
                        fPtCurSpeed.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                }

                long bytesPerSec = (long) rate * 2L * (long) ch;
                int highBytes = (int) (bytesPerSec * TRIM_HIGH_WATER_MS / 1000L);
                int lowBytes = (int) (bytesPerSec * TRIM_LOW_WATER_MS / 1000L);
                int sdkBuffing = 0;
                try { if (fPtBuffingBytes != null) sdkBuffing = fPtBuffingBytes.getInt(pt); } catch (Throwable ignored) { }
                int minFloor = Math.max(10240, sdkBuffing + 2048);
                int speedFloor = (int) (bytesPerSec * FAST_SPEED_SUPPRESS_MS / 1000L);
                QueueMonitor m = new QueueMonitor(player, pt, typeVal, rate, ch, bq, rem, highBytes, lowBytes, minFloor, speedFloor);
                m.lastTrimMs = android.os.SystemClock.uptimeMillis();
                m.prevSnapshot = bq.toArray();
                monitors.add(m);
                log("✓ 通话低延迟与参考桥已挂接（削积压安全网 1500/900ms，快放阈值下限 "
                        + FAST_SPEED_SUPPRESS_MS + "ms，温和变速 600→1.05x/850→1.10x，参考动态对齐）type=" + typeVal
                        + " rate=" + rate + "Hz ch=" + ch + " highBytes=" + highBytes
                        + " lowBytes=" + lowBytes + " 保留下限=" + minFloor + "B");
            } catch (Throwable t) {
                log("! 通话队列监控接入异常（不影响原播放）: " + t);
            }
        }
    }

    // ================= 软件 AEC 生命周期 =================

    public CarLinkSpeexAec beginCallCapture(int rate, int channels) {
        synchronized (lock) {
            if (!CarLinkSpeexAec.isAvailable()) {
                if (!nativeMissingLogged) {
                    nativeMissingLogged = true;
                    log("! libqplayaec.so 不可用，本次通话未启用软件 AEC");
                }
                return null;
            }
            if (rate != 16000 && rate != 32000) {
                log("! 软件 AEC 当前支持 16k/32kHz 上行（本次 rate=" + rate + "），未启用");
                return null;
            }
            int ch = (channels >= 1 && channels <= 4) ? channels : 1;
            if (aec != null && (aecMicChannels != ch || aecTargetRate != rate)) {
                aec.release();
                aec = null;
            }
            if (aec == null) {
                aec = CarLinkSpeexAec.create(rate, ch, REF_LAG_MS);
                if (aec == null) {
                    log("✗ Speex AEC 创建失败（nativeCreate 返回空）");
                    return null;
                }
                aecMicChannels = ch;
                aecTargetRate = rate;
                log("✓ Speex 软件 AEC 已创建：rate=" + rate + "Hz ch=" + ch + "，滤波窗 600ms，参考偏置 " + REF_LAG_MS + "ms");
            } else {
                aecTargetRate = rate;
                aec.syncAfterRestart();
                for (QueueMonitor m : monitors) {
                    m.refOutStarted = false; /* 下个 tick 按当前实测延迟重新锁定参考游标 */
                }
                log("通话自研录音复用已收敛的 Speex AEC（保留滤波权重，参考游标按实测延迟重新对齐）");
            }
            return aec;
        }
    }

    public void endCallCapture() {
        // 短暂关麦保留 AEC 实例与滤波权重，会话结束 release() 才真正释放。
    }

    public String sessionSummary() {
        synchronized (lock) {
            StringBuilder sb = new StringBuilder();
            sb.append(aec != null ? ("AEC[" + aec.stats() + "]") : "AEC[未创建]");
            sb.append(" 监控队列数=").append(monitors.size());
            long dropped = 0;
            long trimCount = 0;
            for (QueueMonitor m : monitors) {
                dropped += m.droppedBytes.get();
                trimCount += m.trimEvents.get();
                if (!Double.isNaN(m.latEmaMs) && m.latEmaMs > 0) {
                    sb.append(" [延迟EMA=").append((int) m.latEmaMs).append("ms 变速切换=").append(m.speedChanges.get()).append("]");
                }
            }
            sb.append(" 累计削积压=").append(dropped).append("B 削切次数=").append(trimCount)
                    .append(" 参考喂入块=").append(refChunksFed.get());
            return sb.toString();
        }
    }

    // ================= 下行参考 PCM 转换 =================

    private void onDownlinkPcm(byte[] pcm, int length, int srcRate, int srcCh, QueueMonitor m) {
        if (pcm == null || length <= 0 || srcRate <= 0 || srcCh <= 0) return;
        short[] monoOut;
        synchronized (lock) {
            if (aec == null) return;
            int ch = srcCh;
            int frameBytes = 2 * ch;
            if (lastSrcRate != srcRate || lastSrcCh != ch) {
                refCarry = new byte[0];
                lastSrcRate = srcRate;
                lastSrcCh = ch;
            }
            int dstRate = aecTargetRate;
            int stepFrames = (srcRate % dstRate == 0) ? Math.max(1, srcRate / dstRate) : 1;
            int blockBytes = frameBytes * stepFrames;

            byte[][] parts = alignWithCarry(refCarry, pcm, length, blockBytes);
            refCarry = parts[1];
            if (parts[0].length == 0) return;
            monoOut = toMonoTargetAligned(parts[0], srcRate, ch, dstRate);
            if (monoOut.length > 0) {
                appendRefHistory(m, monoOut, monoOut.length);
            }
        }
    }

    /**
     * 纯函数：把上次余数与本次数据拼接后按 blockBytes 对齐，返回 [完整对齐块, 剩余余数]。
     * 修复旧实现「数组按 aligned 分配却拷入 length」在有余数时抛越界的问题。
     */
    static byte[][] alignWithCarry(byte[] carry, byte[] pcm, int length, int blockBytes) {
        int carryLen = carry == null ? 0 : carry.length;
        int n = Math.max(0, length);
        int total = carryLen + n;
        int aligned = (blockBytes <= 0) ? total : (total - (total % blockBytes));
        byte[] merged = new byte[total];
        if (carryLen > 0) System.arraycopy(carry, 0, merged, 0, carryLen);
        if (n > 0) System.arraycopy(pcm, 0, merged, carryLen, n);
        byte[] alignedPart = new byte[aligned];
        if (aligned > 0) System.arraycopy(merged, 0, alignedPart, 0, aligned);
        byte[] nextCarry = new byte[total - aligned];
        if (nextCarry.length > 0) System.arraycopy(merged, aligned, nextCarry, 0, nextCarry.length);
        return new byte[][]{alignedPart, nextCarry};
    }

    static short[] toMono16kAligned(byte[] data, int srcRate, int srcChannels) {
        return toMonoTargetAligned(data, srcRate, srcChannels, 16000);
    }

    /** 纯函数：交错 PCM16 混音并降/升采样到 dstRate 单声道（支持 16k/32k 目标）。 */
    static short[] toMonoTargetAligned(byte[] data, int srcRate, int srcChannels, int dstRate) {
        int ch = Math.max(1, srcChannels);
        int frameBytes = 2 * ch;
        int frames = data.length / frameBytes;
        if (frames == 0) return new short[0];

        short[] mono = new short[frames];
        for (int f = 0; f < frames; f++) {
            int sum = 0;
            int base = f * frameBytes;
            for (int c = 0; c < ch; c++) {
                int idx = base + c * 2;
                int v = (data[idx] & 0xFF) | ((data[idx + 1] & 0xFF) << 8);
                sum += (short) v;
            }
            mono[f] = (short) (sum / ch);
        }

        if (srcRate == dstRate) return mono;
        if (dstRate == 16000 && srcRate == 48000) {
            int outN = mono.length / 3;
            short[] out = new short[outN];
            for (int i = 0; i < outN; i++) {
                int base = i * 3;
                out[i] = (short) ((mono[base] + mono[base + 1] + mono[base + 2]) / 3);
            }
            return out;
        }
        int outN = (int) ((long) mono.length * dstRate / srcRate);
        short[] out = new short[outN];
        for (int i = 0; i < outN; i++) {
            double pos = (double) i * (double) srcRate / (double) dstRate;
            int idx = (int) pos;
            double frac = pos - idx;
            if (idx + 1 >= mono.length) {
                out[i] = mono[Math.min(idx, mono.length - 1)];
            } else {
                out[i] = (short) Math.round(mono[idx] * (1.0 - frac) + mono[idx + 1] * frac);
            }
        }
        return out;
    }

    private void log(String msg) {
        try {
            if (logger != null) logger.log(msg);
        } catch (Throwable ignored) {
        }
    }
}
