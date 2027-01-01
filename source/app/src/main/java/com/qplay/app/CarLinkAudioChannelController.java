package com.qplay.app;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;

import com.ucar.vehiclesdk.UCarAdapter;
import com.ucar.vehiclesdk.UCarCommon;
import com.ucar.vehiclesdk.audio.UCarAudioManager;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * CarLink 多声道分离运行时执行器（应用侧，零新增 dex 字节码补丁）。
 *
 * <h3>原理（字段名均已在 decompiled-sdk 中核对）</h3>
 * <ol>
 *   <li>反射定位 {@code UCarAdapter.mUCarAudioManager} → {@code UCarAudioManager.mAudioPlayerMgr}
 *       （即 {@code AudioPlayerMgr}）→ 它的私有字段 {@code mPlayers}（HashMap）与 {@code mHandler}（音频线程 Handler）。</li>
 *   <li>投递到 {@code mHandler} 所在的 AudioPlayerManagerThread 执行替换：把 {@code mPlayers} 换成同结构
 *       {@link HashMap} 子类 {@code TrackingMap}。SDK 的 {@code createPlayer()} 顺序是
 *       {@code new AudioPlayerV2(...)} → {@code mPlayers.put(type, player)} → {@code player.play()}，
 *       因此在 {@code put()} 里把该 player 的 {@code PlayThread.mTrack} 换成老接口
 *       {@code new AudioTrack(声道号, ...)} 时，播放线程<b>还没 start</b>，绝无并发写旧轨的竞争。
 *       自动档（声道号=0）完全不碰 SDK 原轨，只记录引用。</li>
 *   <li>软压低轮询也跑在同一个 {@code mHandler} 上（200ms 一跳）：直接读
 *       {@code mPlayers.get(STREAM_CAST_MUSIC / STREAM_TTS)} 的当前 {@code AudioTrack}，
 *       用 {@code getPlaybackHeadPosition()} 推进判断导航播报「真的在响」，再对音乐轨
 *       {@code setVolume} 压低/恢复 —— 与 SDK 的 -3 只打日志、-2 pause、以及补丁⑥互不干扰。</li>
 * </ol>
 *
 * <p>任何一步反射/建轨失败都 try/catch 降级并写 INFO 日志，绝不抛回 SDK 播放线程。
 */
public final class CarLinkAudioChannelController {

    public interface Logger {
        void log(String message);
    }

    private static final long POLL_MS = 200L;

    private final Map<Integer, Long> lastHeadByType = new HashMap<>();
    private final CarLinkAudioChannelPolicy.SoftDuck softDuck = new CarLinkAudioChannelPolicy.SoftDuck();

    private Context appCtx;
    private Logger logger;
    private CarLinkAudioPreferences prefs;

    private volatile boolean installed = false;
    private volatile boolean released = true;

    private Object mgrObj;          // AudioPlayerMgr 实例
    private Field mPlayersField;
    private Field mHandlerField;
    private Field pcmThreadField;   // AudioPlayerV2.mPcmPlayThread
    private Field trackField;       // AudioPlayerV2.PlayThread.mTrack
    private Field maxBufLenField;   // AudioPlayerV2.PlayThread.mMaxBufferingLen

    private AudioTrack lastMusicTrack;
    private float lastSetVolume = Float.NaN;
    private TrackingMap installedMap;

    private final java.util.List<Runnable> fadeTasks = new java.util.ArrayList<>();
    private java.lang.reflect.Method queueGetter;
    private java.lang.reflect.Method remainGetter;
    private long lastBacklogLogAt;


    /**
     * 幂等接入（可在会话开始、START_PLAYER 回调或音轨属性回调里反复调，已接入则秒退）。
     */
    public synchronized void attach(UCarAdapter adapter, Context context, Logger logger) {
        if (adapter == null || context == null) return;
        if (this.logger == null) this.logger = logger;
        this.appCtx = context.getApplicationContext();
        this.prefs = new CarLinkAudioPreferences(this.appCtx);

        try {
            if (installed && mgrObj != null && mPlayersField != null) {
                Object cur = mPlayersField.get(mgrObj);
                if (cur == installedMap && !released) return;
            }
            Field fUcaMgr = UCarAdapter.class.getDeclaredField("mUCarAudioManager");
            fUcaMgr.setAccessible(true);
            Object ucaMgr = fUcaMgr.get(adapter);
            if (ucaMgr == null) { log("! 多声道控制器：mUCarAudioManager 为 null（本次仅属性分离）"); return; }

            Field fApm = UCarAudioManager.class.getDeclaredField("mAudioPlayerMgr");
            fApm.setAccessible(true);
            Object apm = fApm.get(ucaMgr);
            if (apm == null) { log("! 多声道控制器：mAudioPlayerMgr 为 null（本次仅属性分离）"); return; }

            Field fMap = apm.getClass().getDeclaredField("mPlayers");
            fMap.setAccessible(true);
            Field fHandler = apm.getClass().getDeclaredField("mHandler");
            fHandler.setAccessible(true);
            Object h = fHandler.get(apm);
            if (!(h instanceof Handler)) { log("! 多声道控制器：mHandler 无效（本次仅属性分离）"); return; }
            Handler sdkHandler = (Handler) h;

            // 同一实例跨会话保留：上次留下的 TrackingMap 已挂在本 controller 上，只需恢复激活标志。
            this.mgrObj = apm;
            this.mPlayersField = fMap;
            this.mHandlerField = fHandler;
            this.released = false;
            this.softDuck.reset();
            this.lastMusicTrack = null;
            this.lastSetVolume = Float.NaN;
            this.lastHeadByType.clear();

            sdkHandler.post(new Runnable() {
                @Override public void run() { installOnSdkThread(fMap, sdkHandler); }
            });
        } catch (Throwable t) {
            log("! 多声道控制器接入失败（退回原行为）: " + t);
        }
    }

    /** 会话停机时调用：恢复音乐轨音量、停止轮询；TrackingMap 本体留作普通 HashMap 继续使用。 */
    public synchronized void release() {
        released = true;
        try {
            if (mgrObj != null && mHandlerField != null) {
                Object h = mHandlerField.get(mgrObj);
                if (h instanceof Handler) {
                    final Handler sdkHandler = (Handler) h;
                    sdkHandler.post(new Runnable() {
                        @Override public void run() { cleanupOnSdkThread(); }
                    });
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        cleanupOnSdkThread();
    }

    private void installOnSdkThread(Field fMap, Handler sdkHandler) {
        try {
            if (released || mgrObj == null) return;
            Object cur = fMap.get(mgrObj);
            boolean createdNew = !(cur instanceof TrackingMap);
            if (createdNew) {
                TrackingMap tm = new TrackingMap();
                if (cur instanceof Map) {
                    for (Map.Entry<?, ?> e : ((Map<?, ?>) cur).entrySet()) {
                        tm.seedEntry(e.getKey(), e.getValue());
                    }
                }
                fMap.set(mgrObj, tm);
                installedMap = tm;
            } else {
                installedMap = (TrackingMap) cur;
            }
            installed = true;
            if (createdNew) {
                log("多声道分离已启用：声道控制器已挂接 SDK 音频线程（音乐/导航/通知/电话分路，支持自定义 1～20 号声道）");
            }
            // 先移除再排，保证不管 attach 被并发/重复调多少次，同一时刻只有一条轮询链。
            sdkHandler.removeCallbacks(duckTask);
            scheduleDuckTick(sdkHandler);
        } catch (Throwable t) {
            log("! 多声道控制器挂接 mPlayers 失败（仅属性分离生效）: " + t);
        }
    }

    private void cleanupOnSdkThread() {
        try {
            if (mgrObj != null && mHandlerField != null) {
                Object h = mHandlerField.get(mgrObj);
                if (h instanceof Handler) {
                    ((Handler) h).removeCallbacks(duckTask);
                    cancelFades((Handler) h);
                }
            }
        } catch (Throwable ignored) {
        }
        lastHeadByType.clear();
        if (lastMusicTrack != null && !Float.isNaN(lastSetVolume) && lastSetVolume != 1.0f) {
            setTrackVolumeQuiet(lastMusicTrack, 1.0f);
        }
        softDuck.reset();
        lastMusicTrack = null;
        lastSetVolume = Float.NaN;
        installed = false;
    }

    private Runnable duckTask = new Runnable() {
        @Override public void run() {
            tickDuck();
            if (!released) {
                Handler h = currentSdkHandler();
                if (h != null) h.postDelayed(this, POLL_MS);
            }
        }
    };

    private Handler currentSdkHandler() {
        try {
            if (mHandlerField != null && mgrObj != null) {
                Object h = mHandlerField.get(mgrObj);
                if (h instanceof Handler) return (Handler) h;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void scheduleDuckTick(Handler h) {
        if (h != null && !released) h.postDelayed(duckTask, POLL_MS);
    }

    /** 在 SDK 音频线程上执行：读当前各路 AudioTrack 状态，按需调整音乐轨音量。 */
    private void tickDuck() {
        if (released || mPlayersField == null || prefs == null) return;
        try {
            Object cur = mPlayersField.get(mgrObj);
            if (!(cur instanceof Map)) return;
            Map<?, ?> players = (Map<?, ?>) cur;

            // 1) 触发源（默认 TTS 导航播报）是否真的在出声：播放中 + 播放头推进。
            long now = SystemClock.uptimeMillis();
            boolean sourceActive = false;
            for (Map.Entry<?, ?> e : players.entrySet()) {
                if (!(e.getKey() instanceof UCarCommon.AudioType)) continue;
                int typeVal = ((UCarCommon.AudioType) e.getKey()).getValue();
                if (!CarLinkAudioChannelPolicy.isDuckSource(typeVal)) continue;
                AudioTrack track = trackOf(e.getValue());
                if (track == null) continue;
                if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                    long pos = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                    Long prev = lastHeadByType.get(typeVal);
                    if (prev != null && pos != prev.longValue()) {
                        sourceActive = true;
                    }
                    lastHeadByType.put(typeVal, pos);
                } else {
                    lastHeadByType.put(typeVal, 0L);
                }
            }

            // 2) 音乐轨音量调整
            AudioTrack musicTrack = null;
            Object musicPlayer = players.get(UCarCommon.AudioType.STREAM_CAST_MUSIC);
            if (musicPlayer != null) musicTrack = trackOf(musicPlayer);

            boolean duckEnabled = prefs.separationEnabled() && prefs.duckMusicEnabled();
            float ratio = prefs.duckRatio();
            boolean trackChanged = (musicTrack != lastMusicTrack);
            Float target = softDuck.update(sourceActive, now, duckEnabled, ratio);
            if (musicTrack == null) {
                lastMusicTrack = null;
                lastSetVolume = Float.NaN;
                return;
            }
            if (trackChanged) {
                // 旧轨若被我们压低过，先恢复（正常是 SDK 已释放旧轨，这里兜底防漏）
                if (lastMusicTrack != null && !Float.isNaN(lastSetVolume) && lastSetVolume != 1.0f) {
                    setTrackVolumeQuiet(lastMusicTrack, 1.0f);
                }
                lastMusicTrack = musicTrack;
                lastSetVolume = Float.NaN;
                // 新轨补上当前应有的音量
                target = Float.valueOf(softDuck.isDucked() ? CarLinkAudioChannelPolicy.SoftDuck.clampRatio(ratio) : 1.0f);
            }
            if (target != null) {
                float v = target.floatValue();
                if (Float.isNaN(lastSetVolume) || lastSetVolume != v) {
                    // 渐变 3 步（60ms/步）：硬切音量在导航播报起止时是可闻的「咯噔」，渐变抹平。
                    fadeTrackVolume(v);
                    float prevDucked = Float.isNaN(lastSetVolume) ? 1.0f : lastSetVolume;
                    lastSetVolume = v;
                    if (v < 1.0f && prevDucked >= 1.0f) {
                        log("软压低：导航播报发声中，音乐轨音量渐变至 ×" + v);
                    } else if (v >= 1.0f && prevDucked < 1.0f) {
                        log("软压低恢复：播报结束，音乐轨音量渐变回 1.0");
                    }
                }
            }
            // 音乐槽积压诊断：>1.2s 每 2s 记一条，贴近 SDK 2s 丢弃线时标注（跳秒预警）
            logMusicBacklog(musicPlayer, musicTrack);
        } catch (Throwable t) {
            // 轮询自身绝不影响音频线程
        }
    }

    /** 目标音量变化时 3 步渐变到目标值；新渐变会取消上一个未完成的。 */
    private void fadeTrackVolume(float to) {
        Handler h = currentSdkHandler();
        if (h == null) {
            // 拿不到线程就退回硬切
            AudioTrack t = lastMusicTrack;
            if (t != null) setTrackVolumeQuiet(t, to);
            return;
        }
        cancelFades(h);
        float from = Float.isNaN(lastSetVolume) ? 1.0f : lastSetVolume;
        for (int i = 1; i <= 3; i++) {
            final float v = from + (to - from) * i / 3f;
            final AudioTrack t = lastMusicTrack;
            if (t == null) return;
            Runnable r = new Runnable() {
                @Override public void run() { setTrackVolumeQuiet(t, v); }
            };
            fadeTasks.add(r);
            h.postDelayed(r, i * 60L);
        }
    }

    private void cancelFades(Handler h) {
        for (Runnable r : fadeTasks) h.removeCallbacks(r);
        fadeTasks.clear();
    }

    /**
     * 音乐槽 PCM 队列积压诊断：&gt;1.2s 时每 2s 记一条（正常应稳定在缓冲目标附近）。
     * 贴近 2s 丢弃线时明确标注——SDK 对超 2s 的积压会 clearData() 整段丢弃（跳秒）。
     */
    private void logMusicBacklog(Object musicPlayer, AudioTrack track) {
        long now = SystemClock.uptimeMillis();
        if (musicPlayer == null || now - lastBacklogLogAt < 2000L) return;
        try {
            if (queueGetter == null) queueGetter = musicPlayer.getClass().getMethod("getInputBufferQueue");
            Object q = queueGetter.invoke(musicPlayer);
            if (q == null) return;
            if (remainGetter == null) remainGetter = q.getClass().getMethod("getDataRemaining");
            int remain = (Integer) remainGetter.invoke(q);
            if (remain <= 0) return;
            int bps = track.getSampleRate() * (track.getChannelCount() <= 1 ? 1 : 2) * 2;
            if (bps <= 0) return;
            long ms = remain * 1000L / bps;
            if (ms < 1200L) return;
            lastBacklogLogAt = now;
            log("音乐队列积压 " + ms + "ms / " + remain + "B"
                    + (ms >= 1900L ? " —— 贴近 SDK 2s 丢弃线，可能跳秒" : ""));
        } catch (Throwable ignored) {
        }
    }

    /** 找到玩家内部正在使用的 AudioTrack（PlayThread.mTrack）。 */
    private AudioTrack trackOf(Object player) {
        try {
            if (player == null) return null;
            if (pcmThreadField == null) {
                pcmThreadField = player.getClass().getDeclaredField("mPcmPlayThread");
                pcmThreadField.setAccessible(true);
            }
            Object pt = pcmThreadField.get(player);
            if (pt == null) return null;
            if (trackField == null) {
                trackField = pt.getClass().getDeclaredField("mTrack");
                trackField.setAccessible(true);
            }
            Object tr = trackField.get(pt);
            return tr instanceof AudioTrack ? (AudioTrack) tr : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 若用户为这一路选了 1～20 号声道，在 SDK 线程上把 mTrack 换成老接口对应声道的 AudioTrack。 */
    private void onPlayerPut(Object key, Object value) {
        if (released || prefs == null) return;
        if (!(key instanceof UCarCommon.AudioType) || value == null) return;
        try {
            AudioTrack current = trackOf(value);
            if (current == null) return;

            int typeVal = ((UCarCommon.AudioType) key).getValue();
            int customChannel = prefs.separationEnabled()
                    ? CarLinkAudioChannelPolicy.customChannelFor(typeVal, prefs.toPolicyConfig(0)) : 0;
            AudioTrack effective = current;
            if (customChannel >= 1) {
                AudioTrack legacy = createLegacyTrack(current, customChannel);
                if (legacy != null) {
                    boolean wasPlaying = current.getPlayState() == AudioTrack.PLAYSTATE_PLAYING;
                    try {
                        if (wasPlaying) current.pause();
                    } catch (Throwable ignored) {
                    }
                    // 写回 PlayThread.mTrack（同时 Player 自己持有的 mTrack 字段名一致）
                    trackField.set(pcmThreadField.get(value), legacy);
                    raiseBufferingCap(pcmThreadField.get(value));
                    if (wasPlaying) {
                        try { legacy.play(); } catch (Throwable ignored) { }
                    }
                    try { current.release(); } catch (Throwable ignored) { }
                    effective = legacy;
                    log("声轨已切自定义声道 type=" + String.valueOf(key) + "：老接口 " + customChannel + " 号，rate="
                            + legacy.getSampleRate() + "Hz，buffer=" + bufferBytesOf(legacy) + "B");
                } else {
                    log("! 自定义声道 " + customChannel + " 号被系统拒绝（type=" + String.valueOf(key)
                            + "），保留按用途建的原轨");
                }
            } else if (prefs.separationEnabled()) {
                int realUsage = Build.VERSION.SDK_INT >= 21 ? effective.getAudioAttributes().getUsage() : -1;
                log("声轨就绪 type=" + String.valueOf(key) + "：独立音轨，AudioTrack usage=" + realUsage
                        + "，rate=" + effective.getSampleRate() + "Hz");
            }
        } catch (Throwable t) {
            log("! 声轨处理异常（不影响 SDK 播放）: " + t);
        }
    }

    /**
     * 放宽 SDK 缓冲目标上限（{@code PlayThread.mMaxBufferingLen}，默认 600ms）到 2000ms。
     *
     * <h3>机理（icar-sdk.dex 字节码已核对）</h3>
     * SDK 播放线程主循环：积压 &gt; 快放阈值（2×目标缓冲）时以 1.2× 快放并请求手机加大缓冲，
     * 但该请求被 600ms 上限封顶、永远无效 → 积压追不平，快放永不解除；积压一旦波动超过
     * 2 秒（{@code bytesPerSecond*2}）即触发 {@code mPcmQueue.clearData()} 整段丢弃
     * （EasyLog "discard call remain data"）——音乐直接跳秒，即用户感知的「停顿感」。
     * 放宽上限后缓冲目标可增长吸收积压（每轮 +step），播放回到 1.0×，跳秒消失。
     * 代价：音乐槽多约 1 秒延迟（连续流可接受；换轨后本就是低延迟敏感度最低的一路）。
     */
    private void raiseBufferingCap(Object playThread) {
        try {
            if (playThread == null) return;
            if (maxBufLenField == null) {
                maxBufLenField = playThread.getClass().getDeclaredField("mMaxBufferingLen");
                maxBufLenField.setAccessible(true);
            }
            int old = maxBufLenField.getInt(playThread);
            maxBufLenField.setInt(playThread, 2000);
            log("多声道缓冲上限 " + old + "ms → 2000ms（吸收连接初期积压，消除跳秒）");
        } catch (Throwable t) {
            log("! 放宽缓冲上限失败（保留 SDK 默认行为）: " + t);
        }
    }

    private int bufferBytesOf(AudioTrack t) {
        try {
            if (Build.VERSION.SDK_INT >= 17) {
                int ch = t.getChannelCount() > 1 ? 2 : 1;
                return t.getBufferSizeInFrames() * ch * 2;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    @SuppressWarnings("deprecation")
    private AudioTrack createLegacyTrack(AudioTrack sample, int streamNumber) {
        try {
            int rate = sample.getSampleRate();
            int chMask;
            if (Build.VERSION.SDK_INT >= 21) {
                chMask = sample.getChannelCount() <= 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            } else {
                int cfg = sample.getChannelConfiguration();
                chMask = (cfg == 1) ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            }
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            if (Build.VERSION.SDK_INT >= 23) {
                try { encoding = sample.getFormat().getEncoding(); } catch (Throwable ignored) { }
            }
            int bytesPerFrame = (chMask == AudioFormat.CHANNEL_OUT_MONO ? 1 : 2)
                    * (encoding == AudioFormat.ENCODING_PCM_8BIT ? 1 : 2);
            int minBuf = AudioTrack.getMinBufferSize(rate, chMask, encoding);
            if (minBuf <= 0) minBuf = 8192;
            int oldBuf = 0;
            if (Build.VERSION.SDK_INT >= 17) {
                try { oldBuf = sample.getBufferSizeInFrames() * bytesPerFrame; } catch (Throwable ignored) { }
            }
            int bufBytes = Math.max(Math.max(minBuf, oldBuf), 8192);
            AudioTrack legacy = new AudioTrack(streamNumber, rate, chMask, encoding, bufBytes, AudioTrack.MODE_STREAM);
            if (legacy.getState() != AudioTrack.STATE_INITIALIZED) {
                try { legacy.release(); } catch (Throwable ignored) { }
                return null;
            }
            return legacy;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean setTrackVolumeQuiet(AudioTrack track, float v) {
        if (track == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                track.setVolume(v);
            } else {
                @SuppressWarnings("deprecation")
                int r = track.setStereoVolume(v, v);
                if (r != 0) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void log(String msg) {
        try {
            if (logger != null) logger.log(msg);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 挂在 SDK {@code AudioPlayerMgr.mPlayers} 上的 HashMap：SDK 与控制器都在同一个
     * AudioPlayerManagerThread 线程上读写它，所以非线程安全容器在这里恰好没有竞争。
     */
    private final class TrackingMap extends HashMap<Object, Object> {
        TrackingMap() { super(16, 0.75f); }

        void seedEntry(Object key, Object value) {
            super.put(key, value);
            try {
                onPlayerPut(key, value);
            } catch (Throwable ignored) {
            }
        }

        @Override public Object put(Object key, Object value) {
            Object prev = super.put(key, value);
            try {
                onPlayerPut(key, value);
            } catch (Throwable ignored) {
            }
            return prev;
        }
    }
}
