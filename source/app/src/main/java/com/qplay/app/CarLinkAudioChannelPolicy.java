package com.qplay.app;

/**
 * CarLink（ICCOA）多声道分离：默认音源身份表与软压低判据（纯逻辑，不依赖 Android 类型，可直接 JVM 单测）。
 *
 * <p>与旧表 {@link AudioFocusAttributionPolicy} 的分工：旧表保留用于「关掉多声道分离」时的完全回退，
 * 本类只在「多声道分离开启」（默认开）时生效，目标是让「默认就分声道」：
 *
 * <ul>
 *   <li><b>音乐 STREAM_CAST_MUSIC(16)</b>：播放 usage = USAGE_MEDIA(1)，焦点 GAIN(1,1,2) —— 与 SDK 默认逐字段一致，
 *       不动音乐这条已验证能出声、且焦点独立补丁覆盖的路径。</li>
 *   <li><b>导航 STREAM_TTS(6)</b>：播放 usage = USAGE_ASSISTANCE_NAVIGATION_GUIDANCE(12)（保留 adb 运行时
 *       miauto_nav_usage 覆盖以便扫通道），焦点 MAY_DUCK(3,12,1)。</li>
 *   <li><b>通知 STREAM_NOTIFICATION(5)</b>：播放 usage 从媒体(1)改为通知用途 USAGE_NOTIFICATION(5)，
 *       与焦点身份对齐 —— 车机音量组/通道路由看的是播放侧 usage，不再混在媒体音量里。</li>
 *   <li><b>电话 STREAM_IP_CALL(1)/STREAM_MODEM_CALL(2)</b>：播放固定 usage=VOICE_COMMUNICATION(2) + CONTENT_TYPE_SPEECH(1)
 *       （满足 SDK isVoiceCommunication，让下行 AudioTrack 建在 MediaSessionProvider 共享 session 上供 AEC 参考），
 *       焦点为 (GAIN_TRANSIENT=2, usage=2, contentType=4)，键 "2_2_4"。
 *       contentType=4 对齐车机 XML 的 {@code wechatcall}（手机互联微信/HiCar 通话专用标签）：它与车机常驻的
 *       语音唤醒焦点 {@code vr_mic}(usage=15) 在混音矩阵里双向都是 2（共存），而 contentType=1 的 {@code call}
 *       与 vr_mic 互相 PAUSE(5)/REJECT(4)，通话中会被 vr_mic 重申请打成 LOSS_TRANSIENT，触发 SDK setMode(0)+pause 通话轨。
 *       电话槽不启用自定义 1～20 号换轨（legacy AudioTrack 新 sessionId 会断开 AEC 参考）。</li>
 *   <li><b>铃声 STREAM_RING(4)</b>：播放 usage 对齐为 USAGE_NOTIFICATION_RINGTONE(6)。</li>
 *   <li><b>语音助手 STREAM_AI_ASSISTANT(3)</b>：播放 USAGE_ASSISTANT(16)，且<b>不再跟随</b> miauto_nav_usage
 *       覆盖值（旧实现里它和 TTS 共用同一个覆盖值，扫导航通道时会把语音助手一起改掉）。</li>
 * </ul>
 *
 * <p>每个可配槽位（音乐/导航/通知/电话）另支持「声道号」0=自动（按上面的用途建 AudioTrack）、
 * 1～20 = 老式流类型号（编号与 HiCar/DiPlay 的声道设置一致）。选 1～20 时：
 * {@link #playbackSpec} 给 SDK 初始 AudioTrack.Builder 一个合理用途（11～20 的厂商私有号保不住 usage，
 * 仍用该槽默认用途），真正的老接口 {@code new AudioTrack(N, ...)} 由
 * {@code CarLinkAudioChannelController} 在 SDK 建轨后、play() 前替换 mTrack 落实。
 *
 * <p>安全护栏：非电话槽位即使手选了 6 号（蓝牙通话流），其 AudioAttributes 播放用途也不写
 * usage==2 && contentType==1，避免误中 SDK {@code isVoiceCommunication()}。
 */
public final class CarLinkAudioChannelPolicy {

    static final int TYPE_UNDEFINED = AudioFocusAttributionPolicy.TYPE_UNDEFINED;
    static final int TYPE_IP_CALL = AudioFocusAttributionPolicy.TYPE_IP_CALL;
    static final int TYPE_MODEM_CALL = AudioFocusAttributionPolicy.TYPE_MODEM_CALL;
    static final int TYPE_AI_ASSISTANT = AudioFocusAttributionPolicy.TYPE_AI_ASSISTANT;
    static final int TYPE_RING = AudioFocusAttributionPolicy.TYPE_RING;
    static final int TYPE_NOTIFICATION = AudioFocusAttributionPolicy.TYPE_NOTIFICATION;
    static final int TYPE_TTS = AudioFocusAttributionPolicy.TYPE_TTS;
    static final int TYPE_SYSTEM = AudioFocusAttributionPolicy.TYPE_SYSTEM;
    static final int TYPE_CAST_MUSIC = AudioFocusAttributionPolicy.TYPE_CAST_MUSIC;

    static final int GAIN = AudioFocusAttributionPolicy.GAIN;
    /** GAIN_TRANSIENT(2)：SDK 收到 -2 虽会 pause 播放器，但通话本就该在媒体播放时独占式切入。 */
    static final int GAIN_TRANSIENT = 2;
    static final int MAY_DUCK = AudioFocusAttributionPolicy.GAIN_TRANSIENT_MAY_DUCK;

    static final int USAGE_MEDIA = 1;
    static final int USAGE_VOICE_COMMUNICATION = 2;
    static final int USAGE_ALARM = 4;
    static final int USAGE_NOTIFICATION = 5;
    static final int USAGE_NOTIFICATION_RINGTONE = 6;
    static final int USAGE_ASSISTANCE_ACCESSIBILITY = 11;
    static final int USAGE_ASSISTANCE_NAVIGATION_GUIDANCE = 12;
    static final int USAGE_ASSISTANCE_SONIFICATION = 13;
    static final int USAGE_ASSISTANT = 16;

    static final int CT_SPEECH = 1;
    static final int CT_MUSIC = 2;
    static final int CT_SONIFICATION = 4;

    static final int STREAM_VOICE_CALL = 0;
    static final int STREAM_MUSIC = 3;

    static final int CHANNEL_MIN = 1;
    static final int CHANNEL_MAX = 20;
    static final int CHANNEL_AUTO = 0;

    static final float DEFAULT_DUCK_RATIO = 0.3f;

    /** 声道号归一化：只收 1～20，其余一律归 0（自动），与 AudioStreamChoice 的语义一致。 */
    public static int normalizeChannel(int value) {
        return (value >= CHANNEL_MIN && value <= CHANNEL_MAX) ? value : CHANNEL_AUTO;
    }

    public static final class Config {
        public final int musicStream;
        public final int navigationStream;
        public final int notificationStream;
        public final int callStream;
        /** adb settings global miauto_nav_usage 的调试覆盖（0 = 不覆盖），仅作用于导航播放用途。 */
        public final int legacyNavUsageOverride;

        public Config(int musicStream, int navigationStream, int notificationStream,
                      int callStream, int legacyNavUsageOverride) {
            this.musicStream = normalizeChannel(musicStream);
            this.navigationStream = normalizeChannel(navigationStream);
            this.notificationStream = normalizeChannel(notificationStream);
            this.callStream = normalizeChannel(callStream);
            this.legacyNavUsageOverride = legacyNavUsageOverride;
        }

        public static Config defaults() {
            return new Config(0, 0, 0, 0, 0);
        }
    }

    /** 一个音源的完整身份：焦点三件套 + 播放三件套 + 前 8.0 焦点回退用 streamType + 自定义声道号。 */
    public static final class Spec {
        public final int focusGain;
        public final int focusUsage;
        public final int focusContentType;
        public final int playbackUsage;
        public final int playbackContentType;
        public final int streamType;
        /** 0 = 自动（用 AudioTrack.Builder 按 playbackUsage 建）；1～20 = 需替换成老接口声道号。 */
        public final int channelNumber;

        Spec(int focusGain, int focusUsage, int focusContentType,
             int playbackUsage, int playbackContentType, int streamType, int channelNumber) {
            this.focusGain = focusGain;
            this.focusUsage = focusUsage;
            this.focusContentType = focusContentType;
            this.playbackUsage = playbackUsage;
            this.playbackContentType = playbackContentType;
            this.streamType = streamType;
            this.channelNumber = normalizeChannel(channelNumber);
        }

        public boolean isCustomChannel() {
            return channelNumber != CHANNEL_AUTO;
        }

        public String focusKey() {
            return focusGain + "_" + focusUsage + "_" + focusContentType;
        }
    }

    /**
     * 该音源是否走电话身份。
     */
    public static boolean isCallType(int audioTypeValue) {
        return audioTypeValue == TYPE_IP_CALL || audioTypeValue == TYPE_MODEM_CALL;
    }

    /**
     * 该音源在哪个可配声道槽位上（用于控制器查用户选的声道号）：16/6/5/1,2 四个槽位，其余返回 0（无槽位）。
     */
    public static int customChannelFor(int audioTypeValue, Config cfg) {
        if (cfg == null) return 0;
        switch (audioTypeValue) {
            case TYPE_CAST_MUSIC: return cfg.musicStream;
            case TYPE_TTS: return cfg.navigationStream;
            case TYPE_NOTIFICATION: return cfg.notificationStream;
            case TYPE_IP_CALL:
            case TYPE_MODEM_CALL: return cfg.callStream;
            default: return 0;
        }
    }

    /**
     * 多声道分离开启时该音源的身份；未知类型返回 null（交回 SDK 默认）。
     */
    public static Spec specFor(int audioTypeValue, Config cfg) {
        Config c = cfg != null ? cfg : Config.defaults();
        switch (audioTypeValue) {
            case TYPE_CAST_MUSIC: {
                int ch = c.musicStream;
                int[] play = playbackSpec(ch, USAGE_MEDIA, CT_MUSIC, false);
                return new Spec(GAIN, USAGE_MEDIA, CT_MUSIC, play[0], play[1],
                        ch != 0 ? ch : STREAM_MUSIC, ch);
            }
            case TYPE_TTS: {
                int ch = c.navigationStream;
                int autoUsage = AudioFocusAttributionPolicy.acceptedGuidanceUsage(
                        c.legacyNavUsageOverride, AudioFocusAttributionPolicy.DEFAULT_GUIDANCE_USAGE);
                int[] play = ch != 0 ? playbackSpec(ch, USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, CT_SPEECH, false)
                        : new int[]{autoUsage, CT_SPEECH};
                return new Spec(MAY_DUCK, USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, CT_SPEECH,
                        play[0], play[1], ch != 0 ? ch : STREAM_MUSIC, ch);
            }
            case TYPE_NOTIFICATION: {
                int ch = c.notificationStream;
                int[] play = playbackSpec(ch, USAGE_NOTIFICATION, CT_SONIFICATION, false);
                return new Spec(MAY_DUCK, USAGE_NOTIFICATION, CT_SONIFICATION,
                        play[0], play[1], ch != 0 ? ch : STREAM_MUSIC, ch);
            }
            case TYPE_IP_CALL:
            case TYPE_MODEM_CALL:
                // 焦点 ct=4 → 车机 wechatcall（与常驻 vr_mic 共存，不再互相 LOSS_TRANSIENT 打断 mode=3）；
                // 播放恒 (2,1) 且 channelNumber=0 → SDK 建在 MediaSessionProvider 共享 session 上，保 AEC 参考。
                return new Spec(GAIN_TRANSIENT, USAGE_VOICE_COMMUNICATION, CT_SONIFICATION,
                        USAGE_VOICE_COMMUNICATION, CT_SPEECH, STREAM_VOICE_CALL, CHANNEL_AUTO);
            case TYPE_RING:
                return new Spec(MAY_DUCK, USAGE_NOTIFICATION_RINGTONE, CT_SONIFICATION,
                        USAGE_NOTIFICATION_RINGTONE, CT_SONIFICATION, STREAM_MUSIC, 0);
            case TYPE_AI_ASSISTANT:
                return new Spec(MAY_DUCK, USAGE_ASSISTANT, CT_SPEECH,
                        USAGE_ASSISTANT, CT_SPEECH, STREAM_MUSIC, 0);
            case TYPE_SYSTEM:
                return new Spec(MAY_DUCK, USAGE_ASSISTANCE_SONIFICATION, CT_SONIFICATION,
                        USAGE_ASSISTANCE_SONIFICATION, CT_SONIFICATION, STREAM_MUSIC, 0);
            case TYPE_UNDEFINED:
            default:
                return null;
        }
    }

    /**
     * 声道号 → 播放侧（usage, contentType）。
     * 1～10 映射到对应标准用途（但非电话槽位会避开 usage==2&&ct==1 的通话态）；11～20 厂商私有号
     * 无法写进 AudioAttributes，返回该槽位默认用途，真正的 N 号由老接口 AudioTrack 替换负责。
     */
    static int[] playbackSpec(int channelNumber, int defaultUsage, int defaultCt, boolean isCall) {
        if (channelNumber == 0) return new int[]{defaultUsage, defaultCt};
        int[] mapped;
        switch (channelNumber) {
            case 1: mapped = new int[]{USAGE_ASSISTANCE_SONIFICATION, CT_SONIFICATION}; break;
            case 2: mapped = new int[]{USAGE_NOTIFICATION_RINGTONE, CT_SONIFICATION}; break;
            case 3: mapped = new int[]{USAGE_MEDIA, CT_MUSIC}; break;
            case 4: mapped = new int[]{USAGE_ALARM, CT_SONIFICATION}; break;
            case 5: mapped = new int[]{USAGE_NOTIFICATION, CT_SONIFICATION}; break;
            case 6: mapped = new int[]{USAGE_VOICE_COMMUNICATION, CT_SPEECH}; break;
            case 7: mapped = new int[]{USAGE_ASSISTANCE_SONIFICATION, CT_SONIFICATION}; break;
            case 8: mapped = new int[]{USAGE_ASSISTANCE_SONIFICATION, CT_SONIFICATION}; break;
            case 9: mapped = new int[]{USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, CT_SPEECH}; break;
            case 10: mapped = new int[]{USAGE_ASSISTANCE_ACCESSIBILITY, CT_SPEECH}; break;
            default: mapped = null; break; // 11~20 OEM 私有流号
        }
        if (mapped == null) return new int[]{defaultUsage, defaultCt};
        if (!isCall && mapped[0] == USAGE_VOICE_COMMUNICATION && mapped[1] == CT_SPEECH) {
            return new int[]{defaultUsage, defaultCt};
        }
        return mapped;
    }

    /** 该音源是否是「播报时压低音乐」的触发源：默认只按导航播报 TTS（通知走通知用途由车机 policy 处理）。 */
    public static boolean isDuckSource(int audioTypeValue) {
        return audioTypeValue == TYPE_TTS;
    }

    /**
     * 软压低状态机（纯逻辑，可单测）：导航播报轨真的在发声（播放头在推进）时把音乐轨音量乘
     * {@code ratio}，播报中断保持 {@link #HOLD_MS} 内不抬起（句间停顿不忽大忽小），超时恢复 1.0。
     * 不碰系统音量，只对单条 AudioTrack setVolume，因此手机测试机上也能直接听出效果。
     */
    public static final class SoftDuck {
        public static final long HOLD_MS = 450L;

        private boolean ducked = false;
        private long lastActiveAt = -1L;

        public boolean isDucked() {
            return ducked;
        }

        /** 会话结束复位，返回是否曾压低过（调用方需恢复 1.0）。 */
        public boolean reset() {
            boolean was = ducked;
            ducked = false;
            lastActiveAt = -1L;
            return was;
        }

        public static float clampRatio(float ratio) {
            if (Float.isNaN(ratio) || ratio <= 0f || ratio >= 1f) return DEFAULT_DUCK_RATIO;
            return ratio;
        }

        /**
         * @return 本次需要写进音乐轨的目标音量；null = 目标没变、不用重复 setVolume
         */
        public Float update(boolean sourceActiveNow, long nowMs, boolean enabled, float ratio) {
            if (!enabled) {
                return reset() ? Float.valueOf(1.0f) : null;
            }
            if (sourceActiveNow) {
                lastActiveAt = nowMs;
            }
            boolean want = lastActiveAt >= 0L && nowMs >= lastActiveAt && (nowMs - lastActiveAt) <= HOLD_MS;
            if (want != ducked) {
                ducked = want;
                return Float.valueOf(want ? clampRatio(ratio) : 1.0f);
            }
            return null;
        }
    }

    private CarLinkAudioChannelPolicy() { }
}
