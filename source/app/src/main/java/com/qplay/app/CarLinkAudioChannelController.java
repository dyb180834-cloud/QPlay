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

    private AudioTrack lastMusicTrack;
    private float lastSetVolume = Float.NaN;
    private TrackingMap installedMap;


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
                if (h instanceof Handler) ((Handler) h).removeCallbacks(duckTask);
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
                if (setTrackVolumeQuiet(musicTrack, v)) {
                    boolean prevDucked = !Float.isNaN(lastSetVolume) && lastSetVolume < 1.0f;
                    if (Float.isNaN(lastSetVolume) || lastSetVolume != v) {
                        lastSetVolume = v;
                        if (v < 1.0f) {
                            log("软压低：导航播报发声中，音乐轨音量压至 ×" + v);
                        } else if (prevDucked) {
                            log("软压低恢复：播报结束，音乐轨音量恢复 1.0");
                        }
                    }
                }
            }
        } catch (Throwable t) {
            // 轮询自身绝不影响音频线程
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
