package com.qplay.app;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** 通话原队列非侵入监控的新增块差分与参考重采样单测。 */
public class CarLinkCallAudioBridgeTest {

    @Test
    public void newlyAddedChunks_detectsOnlyAppendedTailAfterHeadConsumption() {
        ByteBuffer a = ByteBuffer.allocate(10);
        ByteBuffer b = ByteBuffer.allocate(10);
        ByteBuffer c = ByteBuffer.allocate(10);
        ByteBuffer d = ByteBuffer.allocate(10);
        ByteBuffer e = ByteBuffer.allocate(10);
        ByteBuffer f = ByteBuffer.allocate(10);

        Object[] prev = {a, b, c, d};
        // 消费端从队首拿走 a，生产者队尾加 e、f（或削积压再拿走 b）→ prev 后缀 [c,d] 对应 cur 前缀
        Object[] cur1 = {b, c, d, e, f};
        List<ByteBuffer> added1 = CarLinkCallAudioBridge.newlyAddedChunks(prev, cur1);
        assertEquals(2, added1.size());
        assertEquals(e, added1.get(0));
        assertEquals(f, added1.get(1));

        // 极端情况：队首连 b 也被削掉，prev 后缀 [c,d] 仍是 cur 前缀
        Object[] cur2 = {c, d, e, f};
        List<ByteBuffer> added2 = CarLinkCallAudioBridge.newlyAddedChunks(prev, cur2);
        assertEquals(2, added2.size());
        assertEquals(e, added2.get(0));

        // 全部换血（队首队尾全变）：无重叠则全部当新块，不抛异常
        Object[] prev2 = {a, b};
        Object[] cur3 = {e, f};
        assertEquals(2, CarLinkCallAudioBridge.newlyAddedChunks(prev2, cur3).size());
    }

    @Test
    public void resampleSupports32kTargetForStereoPhoneParam() {
        // 48k 立体声 12 帧（L=300 R=100 均值 200）→ 目标 32k 单声道应得约 8 帧，幅值接近 200
        byte[] st = new byte[12 * 4];
        for (int f = 0; f < 12; f++) {
            st[f * 4] = (byte) (300 & 0xFF);
            st[f * 4 + 1] = (byte) ((300 >> 8) & 0xFF);
            st[f * 4 + 2] = (byte) (100 & 0xFF);
            st[f * 4 + 3] = (byte) ((100 >> 8) & 0xFF);
        }
        short[] out = CarLinkCallAudioBridge.toMonoTargetAligned(st, 48000, 2, 32000);
        assertEquals(8, out.length);
        assertEquals(200, out[0]);
    }

    @Test
    public void alignWithCarry_handlesNonAlignedLengthsWithoutOverflow() {
        // 首包 5 字节按 12 字节块对齐：完整块为空，余数保留 5 字节
        byte[][] r1 = CarLinkCallAudioBridge.alignWithCarry(new byte[0], new byte[]{1, 2, 3, 4, 5}, 5, 12);
        assertEquals(0, r1[0].length);
        assertEquals(5, r1[1].length);

        // 再来 9 字节：合并 14 字节，对齐出 12 字节，余 2 字节，且不抛越界异常
        byte[][] r2 = CarLinkCallAudioBridge.alignWithCarry(r1[1], new byte[9], 9, 12);
        assertEquals(12, r2[0].length);
        assertEquals(2, r2[1].length);
        assertEquals(5, r2[0][4]);
        assertEquals(0, r2[0][5]);
    }

    @Test
    public void resample16kMonoPassthrough() {
        byte[] mono = new byte[]{1, 0, 2, 0, 3, 0};
        short[] out = CarLinkCallAudioBridge.toMono16kAligned(mono, 16000, 1);
        assertEquals(3, out.length);
        assertEquals(1, out[0]);
        assertEquals(3, out[2]);
    }
}
