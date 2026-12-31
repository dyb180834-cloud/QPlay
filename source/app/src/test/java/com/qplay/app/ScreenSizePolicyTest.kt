package com.qplay.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the order a panel's pixels are reported to the ICCOA SDK in.
 *
 * The historical rule was unconditionally "long side first" — correct on a landscape head unit,
 * wrong everywhere else: the phone negotiates a landscape canvas while the surface is portrait,
 * so the picture is stretched and UIBC taps land offset from what the user sees.
 *
 * The enum values mirror `Settings.ScreenOrientation` (utils/Settings.kt): SYSTEM 0, AUTO 1,
 * LANDSCAPE 2, LANDSCAPE_REVERSE 3, PORTRAIT 4, PORTRAIT_REVERSE 5.
 */
class ScreenSizePolicyTest {

    // 一块 1800x2880 的竖屏面板（小米平板类尺寸），窗口方向即物理方向。
    private val portraitW = 1800
    private val portraitH = 2880

    @Test
    fun `portrait settings report short side first`() {
        assertArrayEquals(
            intArrayOf(portraitW, portraitH),
            ScreenSizePolicy.reported(portraitW, portraitH, ScreenSizePolicy.PORTRAIT)
        )
        assertArrayEquals(
            intArrayOf(portraitW, portraitH),
            ScreenSizePolicy.reported(portraitW, portraitH, ScreenSizePolicy.PORTRAIT_REVERSE)
        )
    }

    @Test
    fun `portrait settings survive a landscape-measured window`() {
        // 窗口偶合量成横的（旋转过渡态 / 测量竞态）：竖屏档位仍然归一成短边在前。
        assertArrayEquals(
            intArrayOf(portraitW, portraitH),
            ScreenSizePolicy.reported(portraitH, portraitW, ScreenSizePolicy.PORTRAIT)
        )
    }

    @Test
    fun `landscape settings report long side first`() {
        assertArrayEquals(
            intArrayOf(portraitH, portraitW),
            ScreenSizePolicy.reported(portraitW, portraitH, ScreenSizePolicy.LANDSCAPE)
        )
        assertArrayEquals(
            intArrayOf(portraitH, portraitW),
            ScreenSizePolicy.reported(portraitW, portraitH, ScreenSizePolicy.LANDSCAPE_REVERSE)
        )
    }

    @Test
    fun `system and auto pass the window through untouched`() {
        // SYSTEM/AUTO：窗口是竖的就报竖的 —— 竖屏平板不再被悄悄按横屏协商。
        assertArrayEquals(
            intArrayOf(portraitW, portraitH),
            ScreenSizePolicy.reported(portraitW, portraitH, 0)
        )
        assertArrayEquals(
            intArrayOf(portraitW, portraitH),
            ScreenSizePolicy.reported(portraitW, portraitH, 1)
        )
        // 横屏车机上 SYSTEM 的行为与旧版完全一致（回归保护）。
        assertArrayEquals(
            intArrayOf(portraitH, portraitW),
            ScreenSizePolicy.reported(portraitH, portraitW, 0)
        )
    }

    @Test
    fun `square panels are order-agnostic`() {
        assertArrayEquals(
            intArrayOf(1080, 1080),
            ScreenSizePolicy.reported(1080, 1080, ScreenSizePolicy.PORTRAIT)
        )
    }

    @Test
    fun `an unmeasured panel never reaches the SDK`() {
        // 0/负值原样返回 {0,0}：调用方（startIcocaLink / refreshScreenSizeIfNeeded）靠它重试，
        // 绝不允许把「常见分辨率」猜一个顶上去。
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.reported(0, 0, ScreenSizePolicy.PORTRAIT))
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.reported(1920, 0, ScreenSizePolicy.LANDSCAPE))
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.reported(-1, 720, 0))
    }

    @Test
    fun `a pure canvas-order flip is detected by comparing both orders`() {
        // 横屏档互切 / SYSTEM↔AUTO（同在横窗口）画布不变 —— 设置页据此决定要不要弹重启。
        val from = ScreenSizePolicy.reported(portraitH, portraitW, ScreenSizePolicy.LANDSCAPE)
        val to = ScreenSizePolicy.reported(portraitH, portraitW, ScreenSizePolicy.LANDSCAPE_REVERSE)
        assertEquals(from.toList(), to.toList())
    }

    @Test
    fun `a rotated window needs renegotiation, an unchanged one does not`() {
        // SYSTEM 档转过屏幕：现在量到竖窗口 1800x2880，当初 init 灌的是横画布 2880x1800
        // → 必须拆 SDK 重init，否则手机端还按旧画布编码（「重连还是老方向」的根因）。
        assertTrue(ScreenSizePolicy.needsRenegotiation(1800, 2880, 2880, 1800))
        // 连按两次「连接」中间什么都没变 → 不拆 SDK，重连走即时 reAdvertise。
        assertFalse(ScreenSizePolicy.needsRenegotiation(2880, 1800, 2880, 1800))
        // 改过方向设置但上报序没变（横屏档内互切）→ 同样不必重谈。
        val before = ScreenSizePolicy.reported(2880, 1800, ScreenSizePolicy.LANDSCAPE)
        val after = ScreenSizePolicy.reported(2880, 1800, ScreenSizePolicy.LANDSCAPE_REVERSE)
        assertFalse(ScreenSizePolicy.needsRenegotiation(after[0], after[1], before[0], before[1]))
    }

    @Test
    fun `an unmeasured window never forces a rebuild`() {
        // 量不到尺寸时不敢拆：重建只会拿到 buildConfig 的 1x1 兜底画布，比旧 config 重播更糟。
        assertFalse(ScreenSizePolicy.needsRenegotiation(0, 0, 2880, 1800))
        assertFalse(ScreenSizePolicy.needsRenegotiation(0, 0, 0, 0))
    }

    @Test
    fun `a canvas never recorded at init forces renegotiation`() {
        // init 时尺寸无效（config 用了 Math.max(1, …) 的残缺值，没记下基准）→ 不能信，重谈。
        assertTrue(ScreenSizePolicy.needsRenegotiation(2880, 1800, 0, 0))
    }

    // ---- 自定义投屏分辨率（宽 × 高） ----

    @Test
    fun `custom canvas keeps the entered order and rounds down to even`() {
        // 1920x720 就是横屏画布，不走方向归一；奇数向下取偶（编码器不吃奇数）。
        assertArrayEquals(intArrayOf(1920, 720), ScreenSizePolicy.customCanvas(1920, 720))
        assertArrayEquals(intArrayOf(1280, 478), ScreenSizePolicy.customCanvas(1281, 479))
        // 竖屏同理，顺序原样保留。
        assertArrayEquals(intArrayOf(720, 1920), ScreenSizePolicy.customCanvas(720, 1920))
    }

    @Test
    fun `custom canvas rejects out-of-range values`() {
        // 任一边越界 / 非法 → {0,0}，调用方回退到档位逻辑（不把画布留成残缺值）。
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.customCanvas(0, 720))
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.customCanvas(1920, 0))
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.customCanvas(319, 720))
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.customCanvas(1920, 3841))
        assertArrayEquals(intArrayOf(0, 0), ScreenSizePolicy.customCanvas(-1920, 720))
    }

    @Test
    fun `custom canvas boundaries are inclusive`() {
        assertArrayEquals(
            intArrayOf(ScreenSizePolicy.CUSTOM_MIN, ScreenSizePolicy.CUSTOM_MIN),
            ScreenSizePolicy.customCanvas(ScreenSizePolicy.CUSTOM_MIN, ScreenSizePolicy.CUSTOM_MIN)
        )
        assertArrayEquals(
            intArrayOf(ScreenSizePolicy.CUSTOM_MAX, ScreenSizePolicy.CUSTOM_MAX),
            ScreenSizePolicy.customCanvas(ScreenSizePolicy.CUSTOM_MAX, ScreenSizePolicy.CUSTOM_MAX)
        )
    }
}
