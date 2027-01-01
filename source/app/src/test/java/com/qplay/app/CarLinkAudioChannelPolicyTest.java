package com.qplay.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

/** CarLink 多声道分离默认身份表与软压低状态机的回归门禁。 */
public class CarLinkAudioChannelPolicyTest {

    private static CarLinkAudioChannelPolicy.Spec spec(int type) {
        return CarLinkAudioChannelPolicy.specFor(type, CarLinkAudioChannelPolicy.Config.defaults());
    }

    @Test
    public void defaults_separateFocusKeysAcrossMusicNavNoticeCall() {
        String music = spec(16).focusKey();
        Set<String> keys = new HashSet<>();
        keys.add(music);
        keys.add(spec(6).focusKey());
        keys.add(spec(5).focusKey());
        keys.add(spec(2).focusKey());
        keys.add(spec(1).focusKey());
        keys.add(spec(3).focusKey());
        // 音乐/导航/通知/电话/助手 五路互不共键；两路电话同属一个通话声道可共键。
        assertEquals(5, keys.size());
        assertEquals("1_1_2", music);
        assertEquals("3_12_1", spec(6).focusKey());
        assertEquals("3_5_4", spec(5).focusKey());
        assertEquals("2_2_4", spec(2).focusKey());
    }

    @Test
    public void defaults_playbackUsagesAreSeparatedFromMusic() {
        assertEquals(1, spec(16).playbackUsage);   // 音乐 = 媒体
        assertEquals(12, spec(6).playbackUsage);   // 导航 = 导航播报
        assertEquals(5, spec(5).playbackUsage);    // 通知 = 通知用途（旧表是 1）
        assertEquals(2, spec(2).playbackUsage);    // 电话 = 语音通话
        assertEquals(1, spec(2).playbackContentType);
        assertEquals(6, spec(4).playbackUsage);    // 铃声 = 铃声用途
        assertEquals(16, spec(3).playbackUsage);   // 语音助手 = 助手用途
        assertFalse(spec(16).isCustomChannel());
    }

    @Test
    public void defaultFocusGain_neverBreaksMusicLatch() {
        // focusGain==1 只允许音乐：其它音源用 1 会打开共享的 mEnabledAudioFocusGain 闩并引发永久 LOSS 代发暂停。
        assertEquals(1, spec(16).focusGain);
        for (int t : new int[]{6, 5, 2, 1, 3, 4, 7}) {
            assertNotEquals(1, spec(t).focusGain);
        }
    }

    @Test
    public void aiAssistant_doesNotFollowNavUsageOverride() {
        CarLinkAudioChannelPolicy.Config cfg = new CarLinkAudioChannelPolicy.Config(0, 0, 0, 0, 13);
        assertEquals(13, CarLinkAudioChannelPolicy.specFor(6, cfg).playbackUsage);
        assertEquals(16, CarLinkAudioChannelPolicy.specFor(3, cfg).playbackUsage);
        // 非法覆盖值（如 2=通话）被挡掉，回退导航默认 12。
        CarLinkAudioChannelPolicy.Config bad = new CarLinkAudioChannelPolicy.Config(0, 0, 0, 0, 2);
        assertEquals(12, CarLinkAudioChannelPolicy.specFor(6, bad).playbackUsage);
    }

    @Test
    public void customChannel_numbersAreNormalizedAndPassThroughLegacyTrackFlag() {
        CarLinkAudioChannelPolicy.Config cfg = new CarLinkAudioChannelPolicy.Config(3, 11, 5, 21, 0);
        // 21 非法 → 自动 0
        assertEquals(0, CarLinkAudioChannelPolicy.specFor(2, cfg).channelNumber);
        // 音乐选 3 号媒体：AudioAttributes 也是媒体
        CarLinkAudioChannelPolicy.Spec m = CarLinkAudioChannelPolicy.specFor(16, cfg);
        assertTrue(m.isCustomChannel());
        assertEquals(3, m.channelNumber);
        assertEquals(1, m.playbackUsage);
        // 导航选 11 号（OEM 私有号）：声道号记 11，AudioAttributes 保默认导航用途供初建轨，焦点仍是导航
        CarLinkAudioChannelPolicy.Spec n = CarLinkAudioChannelPolicy.specFor(6, cfg);
        assertTrue(n.isCustomChannel());
        assertEquals(11, n.channelNumber);
        assertEquals(12, n.playbackUsage);
        assertEquals(12, n.focusUsage);
    }

    @Test
    public void customChannel_nonCallNeverHitsVoiceCommunicationPlayback() {
        // 选 6 号（蓝牙通话流）时，非电话槽位的 AudioAttributes 播放用途不能变成 usage=2&&ct=1（会触发 SDK 通话态）。
        CarLinkAudioChannelPolicy.Config cfg = new CarLinkAudioChannelPolicy.Config(6, 6, 6, 6, 0);
        for (int t : new int[]{16, 6, 5}) {
            CarLinkAudioChannelPolicy.Spec s = CarLinkAudioChannelPolicy.specFor(t, cfg);
            assertEquals(6, s.channelNumber);
            assertFalse(s.playbackUsage == 2 && s.playbackContentType == 1);
        }
        // 电话槽位为保 AEC 共享会话，忽略自定义 1～20 号换轨：恒播放 (2,1)、channelNumber=0、焦点 (2,2,4)
        for (int ct : new int[]{1, 2}) {
            CarLinkAudioChannelPolicy.Spec call = CarLinkAudioChannelPolicy.specFor(ct, cfg);
            assertTrue(call.playbackUsage == 2 && call.playbackContentType == 1);
            assertEquals(0, call.channelNumber);
            assertFalse(call.isCustomChannel());
            assertEquals("2_2_4", call.focusKey());
        }
    }

    @Test
    public void undefinedReturnsNull() {
        assertNull(CarLinkAudioChannelPolicy.specFor(99, CarLinkAudioChannelPolicy.Config.defaults()));
        assertNull(CarLinkAudioChannelPolicy.specFor(0, CarLinkAudioChannelPolicy.Config.defaults()));
    }

    @Test
    public void softDuck_ducksOnlyWhileSoundingAndHoldsAcrossGaps() {
        CarLinkAudioChannelPolicy.SoftDuck duck = new CarLinkAudioChannelPolicy.SoftDuck();
        assertNull(duck.update(false, 1000L, true, 0.3f));
        // 播报发声 → 压到 0.3
        Float v1 = duck.update(true, 1000L, true, 0.3f);
        assertEquals(Float.valueOf(0.3f), v1);
        assertTrue(duck.isDucked());
        // 继续发声或停顿在 450ms 内 → 不重复 setVolume、不抬音量
        assertNull(duck.update(false, 1200L, true, 0.3f));
        assertNull(duck.update(false, 1450L, true, 0.3f));
        assertTrue(duck.isDucked());
        // 超过保持窗口 → 恢复 1.0
        assertEquals(Float.valueOf(1.0f), duck.update(false, 1451L, true, 0.3f));
        assertFalse(duck.isDucked());
        // 关闭功能：若处于压低状态立即恢复，未压低时不发写
        assertEquals(Float.valueOf(0.3f), duck.update(true, 2000L, true, 0.3f));
        assertEquals(Float.valueOf(1.0f), duck.update(false, 2010L, false, 0.3f));
        assertNull(duck.update(true, 2020L, false, 0.3f));
        // 非法比例回退 0.3
        assertEquals(Float.valueOf(0.3f), duck.update(true, 3000L, true, 1.5f));
        assertEquals(0.3f, CarLinkAudioChannelPolicy.SoftDuck.clampRatio(0f), 0.0001f);
    }

    @Test
    public void softDuck_resetRestoresOnce() {
        CarLinkAudioChannelPolicy.SoftDuck duck = new CarLinkAudioChannelPolicy.SoftDuck();
        duck.update(true, 1000L, true, 0.3f);
        assertTrue(duck.reset());
        assertFalse(duck.reset());
    }
}
