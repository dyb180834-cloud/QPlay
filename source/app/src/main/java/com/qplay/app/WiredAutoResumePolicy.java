package com.qplay.app;

/**
 * 「有线档微信提示音暂停音乐 → 自动恢复播放」的判定。
 *
 * <p>纯逻辑，不碰 Android API，可直接 JVM 单测（见 {@code WiredAutoResumePolicyTest}）。
 *
 * <h3>背景（2026-12-17）</h3>
 *
 * <p>有线（AOA）时手机音频整体走 USB 通道，微信提示音与音乐挤同一条路：微信一响，
 * 手机系统把音频焦点让给提示音，音乐应用被暂停（投屏画面不受影响）。无线 / 热点模式
 * 音乐走独立流媒体通道、提示音留在手机扬声器，不受影响 —— 与用户实测一致。
 *
 * <p>暂停本身是手机侧焦点行为，车机<b>阻止不了</b>；但 ICCOA 的按键通道
 * （{@code UCarAdapter.sendKeyEvent}，方控同一条路）可以把 {@code KEY_CODE_MEDIA_PLAY}
 * 发回手机，等价于用户手动点播放 —— 所以「暂停后自动恢复」是可做的。
 *
 * <h3>判定原则</h3>
 *
 * <ul>
 *   <li><b>只认「播放→暂停」这一跳变</b>（MusicInfo.isPlaying），一次暂停最多补一次 PLAY，
 *       手机不执行就拉倒，绝不轮询重试 —— 否则会和用户抢播放键；</li>
 *   <li><b>用户操作优先</b>：车机刚发过 PAUSE 键、或刚转发过触屏（用户可能在投屏上点了
 *       暂停 / 正在点开语音消息），短时间内的暂停不介入；</li>
 *   <li><b>通话不介入</b>：modem 通话与微信/QQ 语音通话（PhoneStateInfo.isVoipCall）期间
 *       暂停是应该的，恢复会盖掉通话；</li>
 *   <li><b>等提示音播完</b>：通知/TTS 流还在出声时推迟发 PLAY，避免音乐盖掉提示音；</li>
 *   <li><b>反手暂停 = 用户意图</b>：自动恢复后紧接着又一次「非通知伴随」的暂停，视为用户
 *       明确要停，停止介入直到下一次自然播放。通知伴随的暂停不受此限（微信连发两条消息
 *       是常态，不能把第二条误判成用户反手）。</li>
 * </ul>
 *
 * <p>「通知伴随」判据：暂停前 {@link #NOTICE_CORRELATION_MS} 内收到过通知类音源
 * （AI/通知/TTS/系统，见 {@link #isNoticeStream}）的焦点事件，或通知流此刻仍在出声。
 * 微信提示音是否真的作为通知流推到车机，因手机/车机而异 —— 没有伴随事件时走兜底路径
 * （仍恢复，但受「反手暂停」约束）。首次实车日志里的 correlated 标记就是取证点。
 *
 * <p>锁屏/解锁音同理：手机 SystemUI 会播一个短音，部分机型不把它推进车机（车上听不到），
 * 但手机音乐仍会被暂停。它的伴随信号是 {@code PhoneStateInfo.isScreenLocked} 的跳变，
 * 窗口见 {@link #SCREEN_TRANSITION_CORRELATION_MS}；命中后不再走「反手暂停」抑制。
 */
public final class WiredAutoResumePolicy {

    /**
     * 暂停后到补发 PLAY 的基础等待。微信提示音约 1 秒，留够它播完、手机焦点释放的时间；
     * 太短会把 PLAY 发在提示音还占着焦点的时候，手机端可能直接忽略。
     * 可用 {@code adb shell settings put global miauto_resume_delay <ms>} 在车上调（200..10000）。
     */
    public static final long RESUME_DELAY_MS = 1_500L;

    /** 暂停前多久内的通知类焦点事件算「伴随」。 */
    public static final long NOTICE_CORRELATION_MS = 5_000L;

    /**
     * 手机锁屏/解锁切换后多久内的暂停算「锁屏音打断」。
     *
     * <p>锁屏/解锁音由手机 SystemUI 播放，`PhoneStateInfo.isScreenLocked` 的跳变就是它的可靠
     * 伴随信号；这路声音在部分机型上不会推进车机（所以听不到提示音），但足以把手机音乐按停。
     * 窗口比通知音长，是因为锁屏动画 + 手机侧状态上报 + MusicInfo 回传各有几十到几百毫秒延迟。
     */
    public static final long SCREEN_TRANSITION_CORRELATION_MS = 8_000L;

    /**
     * 锁屏/解锁打断后的恢复等待。锁屏音很短（通常 &lt;500ms），且不会像微信语音那样持续占用
     * 焦点，等 1 秒足够；比微信提示音的 {@link #RESUME_DELAY_MS} 更短，减少可感知的断音。
     */
    public static final long SCREEN_RESUME_DELAY_MS = 1_000L;

    /** 车机发过 PAUSE 键后多久内的暂停视为用户主动，不介入。 */
    public static final long LOCAL_KEY_GUARD_MS = 3_000L;

    /** 转发过触屏后多久内的暂停视为用户正在操作手机界面，不介入。 */
    public static final long TOUCH_GUARD_MS = 2_500L;

    /** 自动恢复后多久内的「非通知伴随」暂停视为用户反手，停止介入。 */
    public static final long FIGHT_BACK_MS = 8_000L;

    /** 等通知流播完的上限：超过就不再等（通知流状态可能残留），直接按剩余条件判定。 */
    public static final long MAX_WAIT_MS = 30_000L;

    /** 等待通知流结束期间的重查间隔。 */
    public static final long POLL_MS = 500L;

    private WiredAutoResumePolicy() { }

    /**
     * 是否通知类音源（UCarCommon.AudioType 的 value）：
     * 3=AI 助手、5=通知、6=TTS、7=系统。刻意不含 4=铃声与 1/2=通话 —— 那些归通话判定管。
     */
    public static boolean isNoticeStream(int audioTypeValue) {
        return audioTypeValue == 3 || audioTypeValue == 5
                || audioTypeValue == 6 || audioTypeValue == 7;
    }

    /**
     * 暂停这一刻是否该安排一次自动恢复。
     *
     * @param enabled            设置开关（CarLink 设置 → 打断自动恢复）
     * @param wiredMode          生效的有线档（usbLinkActive）。无线/热点不受此问题影响，不介入
     * @param sessionUp          会话还在
     * @param musicAppDestroyed  音乐应用已被销毁（用户关掉了 App）—— 恢复无意义
     * @param callActive         modem 或 VoIP 通话中
     * @param suppressed         已因「用户反手」停止介入
     * @param sinceLocalPauseKeyMs 距车机上次发 PAUSE 键的毫秒数（从未发过传 MAX/2）
     * @param sinceTouchMs       距上次成功转发触屏的毫秒数（从未转发传 MAX/2）
     */
    public static boolean shouldSchedule(boolean enabled, boolean wiredMode, boolean sessionUp,
                                         boolean musicAppDestroyed, boolean callActive,
                                         boolean suppressed,
                                         long sinceLocalPauseKeyMs, long sinceTouchMs) {
        if (!enabled || !wiredMode || !sessionUp) return false;
        if (musicAppDestroyed || callActive || suppressed) return false;
        if (sinceLocalPauseKeyMs < LOCAL_KEY_GUARD_MS) return false;
        if (sinceTouchMs < TOUCH_GUARD_MS) return false;
        return true;
    }

    /** 这次暂停是否「通知伴随」（见类注释）。 */
    public static boolean isCorrelated(boolean noticeStreamActive, long sinceNoticeFocusMs) {
        return isCorrelated(noticeStreamActive, sinceNoticeFocusMs, false);
    }

    /**
     * 这次暂停是否由外部声音打断（通知类音源，或手机锁屏/解锁音）。
     *
     * @param screenTransition 暂停是否落在锁屏/解锁切换后的
     *        {@link #SCREEN_TRANSITION_CORRELATION_MS} 窗口内
     */
    public static boolean isCorrelated(boolean noticeStreamActive, long sinceNoticeFocusMs,
                                       boolean screenTransition) {
        return noticeStreamActive || sinceNoticeFocusMs <= NOTICE_CORRELATION_MS || screenTransition;
    }

    /**
     * 是否「用户反手」：自动恢复后紧接着又一次暂停，且这次没有通知伴随。
     * 有伴随的不算（微信连发消息场景）。
     *
     * @param sinceAutoResumeMs 距上次自动补发 PLAY 的毫秒数（从未补发传 MAX/2）
     */
    public static boolean isFightBack(boolean correlated, long sinceAutoResumeMs) {
        return !correlated && sinceAutoResumeMs < FIGHT_BACK_MS;
    }

    /**
     * 等待结束、真正发 PLAY 前的复核。等待期间条件可能变化：会话断了、用户自己恢复了、
     * 来电了、用户按了暂停键 / 摸了屏幕 —— 任何一种都放弃本次。
     */
    public static boolean shouldFire(boolean sessionUp, boolean stillPaused, boolean callActive,
                                     boolean musicAppDestroyed, boolean suppressed,
                                     long sinceLocalPauseKeyMs, long sinceTouchMs) {
        if (!sessionUp || !stillPaused) return false;
        if (callActive || musicAppDestroyed || suppressed) return false;
        if (sinceLocalPauseKeyMs < LOCAL_KEY_GUARD_MS) return false;
        if (sinceTouchMs < TOUCH_GUARD_MS) return false;
        return true;
    }

    /** 锁屏/解锁切换是否在「算作伴随」的窗口内（0 = 本会话还没上报过切换，一律不算）。 */
    public static boolean isScreenTransitionCorrelated(long sinceScreenChangeMs) {
        return sinceScreenChangeMs > 0 && sinceScreenChangeMs <= SCREEN_TRANSITION_CORRELATION_MS;
    }

    /** 通知流还在出声且没等超上限 → 继续等它播完。 */
    public static boolean shouldKeepWaiting(boolean noticeStreamActive, long waitedMs) {
        return noticeStreamActive && waitedMs < MAX_WAIT_MS;
    }
}