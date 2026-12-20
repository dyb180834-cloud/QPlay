package com.qplay.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 有线档打断自动恢复的判定单测（见 [WiredAutoResumePolicy]）。
 *
 * 核心要守住的行为：
 *  - 只在有线档 + 会话中 + 开关开时介入；
 *  - 用户主动暂停（车机 PAUSE 键 / 触屏）不介入；
 *  - 通话中、音乐 App 已销毁不介入；
 *  - 「用户反手」只认非通知伴随的暂停（微信连发两条消息不能误判）；
 *  - 一次暂停最多补一次，等待期间条件变化就放弃。
 */
class WiredAutoResumePolicyTest {

    private val never = Long.MAX_VALUE / 2

    // ---- 通知类音源识别 ----

    @Test
    fun noticeStreams() {
        assertTrue(WiredAutoResumePolicy.isNoticeStream(3))   // AI 助手
        assertTrue(WiredAutoResumePolicy.isNoticeStream(5))   // 通知
        assertTrue(WiredAutoResumePolicy.isNoticeStream(6))   // TTS
        assertTrue(WiredAutoResumePolicy.isNoticeStream(7))   // 系统
        assertFalse(WiredAutoResumePolicy.isNoticeStream(4))  // 铃声归通话管
        assertFalse(WiredAutoResumePolicy.isNoticeStream(1))  // IP 通话
        assertFalse(WiredAutoResumePolicy.isNoticeStream(2))  // modem 通话
        assertFalse(WiredAutoResumePolicy.isNoticeStream(16)) // 音乐流本身
        assertFalse(WiredAutoResumePolicy.isNoticeStream(0))
    }

    // ---- 暂停时刻：是否安排 ----

    @Test
    fun scheduleHappyPath() {
        assertTrue(
            WiredAutoResumePolicy.shouldSchedule(
                true, true, true, false, false, false, never, never
            )
        )
    }

    @Test
    fun scheduleGuards() {
        // 开关关 / 无线档 / 无会话
        assertFalse(WiredAutoResumePolicy.shouldSchedule(false, true, true, false, false, false, never, never))
        assertFalse(WiredAutoResumePolicy.shouldSchedule(true, false, true, false, false, false, never, never))
        assertFalse(WiredAutoResumePolicy.shouldSchedule(true, true, false, false, false, false, never, never))
        // 音乐 App 已销毁 / 通话中 / 已因反手停止介入
        assertFalse(WiredAutoResumePolicy.shouldSchedule(true, true, true, true, false, false, never, never))
        assertFalse(WiredAutoResumePolicy.shouldSchedule(true, true, true, false, true, false, never, never))
        assertFalse(WiredAutoResumePolicy.shouldSchedule(true, true, true, false, false, true, never, never))
    }

    @Test
    fun userPauseKeyBlocksSchedule() {
        // 车机刚发过 PAUSE（1s 前）→ 用户主动暂停，不介入
        assertFalse(WiredAutoResumePolicy.shouldSchedule(true, true, true, false, false, false, 1_000, never))
        // 守卫窗口外（4s 前）→ 恢复介入资格
        assertTrue(WiredAutoResumePolicy.shouldSchedule(true, true, true, false, false, false, 4_000, never))
    }

    @Test
    fun recentTouchBlocksSchedule() {
        // 刚转发过触屏（1s 前）→ 用户可能在投屏上点了暂停 / 正在点语音消息
        assertFalse(WiredAutoResumePolicy.shouldSchedule(true, true, true, false, false, false, never, 1_000))
        assertTrue(WiredAutoResumePolicy.shouldSchedule(true, true, true, false, false, false, never, 3_000))
    }

    // ---- 通知伴随 ----

    @Test
    fun correlation() {
        // 通知流正在出声 → 伴随
        assertTrue(WiredAutoResumePolicy.isCorrelated(true, never))
        // 3s 前有过通知焦点事件 → 伴随
        assertTrue(WiredAutoResumePolicy.isCorrelated(false, 3_000))
        // 边界：恰好 5s
        assertTrue(WiredAutoResumePolicy.isCorrelated(false, WiredAutoResumePolicy.NOTICE_CORRELATION_MS))
        // 太久远 / 从未 → 不伴随
        assertFalse(WiredAutoResumePolicy.isCorrelated(false, 6_000))
        assertFalse(WiredAutoResumePolicy.isCorrelated(false, never))
    }

    @Test
    fun screenLockTransitionIsCorrelated() {
        // 锁屏/解锁切换 3s 后暂停 → 伴随（锁屏音可能不推进车机，只能靠状态跳变识别）
        assertTrue(WiredAutoResumePolicy.isScreenTransitionCorrelated(3_000))
        // 边界：恰好 8s
        assertTrue(WiredAutoResumePolicy.isScreenTransitionCorrelated(
            WiredAutoResumePolicy.SCREEN_TRANSITION_CORRELATION_MS))
        // 窗口外 → 不算
        assertFalse(WiredAutoResumePolicy.isScreenTransitionCorrelated(9_000))
        assertFalse(WiredAutoResumePolicy.isScreenTransitionCorrelated(0))   // 本会话还没切换过
        assertFalse(WiredAutoResumePolicy.isScreenTransitionCorrelated(never))
        // 三参版本：锁屏切换与通知音任一命中都算伴随
        assertTrue(WiredAutoResumePolicy.isCorrelated(false, never, true))
        assertTrue(WiredAutoResumePolicy.isCorrelated(false, 2_000, false))
        assertFalse(WiredAutoResumePolicy.isCorrelated(false, never, false))
    }

    @Test
    fun screenInterruptIsNotFightBack() {
        // 锁屏→暂停→自动恢复，解锁后 2s 又暂停：屏幕切换伴随 → 不能判成用户反手。
        assertFalse(WiredAutoResumePolicy.isFightBack(true, 2_000))
    }

    // ---- 用户反手 ----

    @Test
    fun fightBackOnlyWithoutCorrelation() {
        // 自动恢复后 2s 又暂停、无通知伴随 → 用户反手
        assertTrue(WiredAutoResumePolicy.isFightBack(false, 2_000))
        // 有通知伴随 → 微信连发消息，不算反手
        assertFalse(WiredAutoResumePolicy.isFightBack(true, 2_000))
        // 窗口外 → 不算反手
        assertFalse(WiredAutoResumePolicy.isFightBack(false, 9_000))
        // 从未自动恢复过 → 不算反手
        assertFalse(WiredAutoResumePolicy.isFightBack(false, never))
    }

    // ---- 发射前复核 ----

    @Test
    fun fireHappyPath() {
        assertTrue(WiredAutoResumePolicy.shouldFire(true, true, false, false, false, never, never))
    }

    @Test
    fun fireGuards() {
        // 会话断 / 音乐已响（用户自己恢复）
        assertFalse(WiredAutoResumePolicy.shouldFire(false, true, false, false, false, never, never))
        assertFalse(WiredAutoResumePolicy.shouldFire(true, false, false, false, false, never, never))
        // 等待期间来电 / App 销毁 / 反手抑制
        assertFalse(WiredAutoResumePolicy.shouldFire(true, true, true, false, false, never, never))
        assertFalse(WiredAutoResumePolicy.shouldFire(true, true, false, true, false, never, never))
        assertFalse(WiredAutoResumePolicy.shouldFire(true, true, false, false, true, never, never))
        // 等待期间用户按了暂停键 / 摸了屏幕
        assertFalse(WiredAutoResumePolicy.shouldFire(true, true, false, false, false, 500, never))
        assertFalse(WiredAutoResumePolicy.shouldFire(true, true, false, false, false, never, 500))
    }

    // ---- 等通知流播完 ----

    @Test
    fun keepWaiting() {
        assertTrue(WiredAutoResumePolicy.shouldKeepWaiting(true, 2_000))
        // 通知流已结束 → 不等
        assertFalse(WiredAutoResumePolicy.shouldKeepWaiting(false, 2_000))
        // 等超上限 → 不再等（状态可能残留）
        assertFalse(WiredAutoResumePolicy.shouldKeepWaiting(true, WiredAutoResumePolicy.MAX_WAIT_MS))
        assertFalse(WiredAutoResumePolicy.shouldKeepWaiting(true, 31_000))
    }
}