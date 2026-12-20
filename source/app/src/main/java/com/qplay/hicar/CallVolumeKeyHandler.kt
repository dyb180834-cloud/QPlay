package com.qplay.hicar

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import io.github.gcbond.openhc.platform.log.Log
import io.github.gcbond.openhc.platform.media.CallVolumeGate
import io.github.gcbond.openhc.platform.media.CallVolumeKeys

/**
 * 通话声音在响时，把车机音量键改成调「通话音量」。
 * 移植自 LinkeZhang/OpenHC 0.3.8（2026-12-13 用户要求吸收通话音量键）。
 *
 * 为什么要在界面里接住：通话那一路的音轨在 `STREAM_VOICE_CALL` 上（[io.github.gcbond.openhc.platform.media.AudioUsage.CALL]，
 * 车机要靠它做回声消除的参考信号），而我们没走真正的通话模式（不调 `AudioManager.setMode`），车机以为在放媒体，
 * 音量键只调 `STREAM_MUSIC`——通话中按音量键完全没反应（OpenHC 在 rk3399 安卓 7.1.2 实测：按三次音量加，
 * `STREAM_MUSIC` 1→3，`STREAM_VOICE_CALL` 一直是 1）。车机音量键是物理按键，只派给前台窗口，所以只能在这一层拦。
 *
 * 「在通话」由 [CallVolumeGate] 判定，两个来源任一为真即算：手机报的通话状态（来电、通话中），
 * 或通话那一路的音轨正在响（兜底，微信语音这类 VoIP 走这条）。
 *
 * 用法：前台窗口在 `dispatchKeyEvent` 里先问一次本对象，返回 true 就吃掉。
 * 只在按下（且不是自动重复）时调一次，抬起直接吃掉；不接住时返回 false，交还系统照常调媒体音量。
 */
internal object CallVolumeKeyHandler {

    private const val TAG = "OpenHC-CallVolume"

    /** 主线程（按键派发线程）。返回 true 表示这次按键已经处理，不要再交给系统。 */
    fun handle(context: Context, event: KeyEvent): Boolean {
        if (!CallVolumeKeys.isVolumeKey(event.keyCode)) return false
        if (!CallVolumeGate.active()) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                // 自动重复的按下吃掉但不重复调：长按只调一格，也不会漏给系统去调媒体音量。
                if (event.repeatCount > 0) return true
                adjust(context, event.keyCode)
            }
            // 按下时已经调过，抬起也吃掉，免得系统再调一次。
            KeyEvent.ACTION_UP -> true
            else -> false
        }
    }

    private fun adjust(context: Context, keyCode: Int): Boolean {
        val direction = CallVolumeKeys.adjust(inCall = true, keyCode = keyCode) ?: return false
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            manager.adjustStreamVolume(AudioManager.STREAM_VOICE_CALL, direction, AudioManager.FLAG_SHOW_UI)
            Log.i(
                TAG,
                "通话中按音量键：调到通话音量 ${if (direction > 0) "加" else "减"}，现在 " +
                    "${manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/" +
                    "${manager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}",
            )
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "通话中按音量键没调成（${e.javaClass.simpleName}：${e.message}），交还系统")
            false
        }
    }
}