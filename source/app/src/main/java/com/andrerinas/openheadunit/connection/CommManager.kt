package com.andrerinas.openheadunit.connection
import android.content.Context
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.aap.KeyDebouncePolicy
import com.andrerinas.openheadunit.aap.MediaKeyRoutingPolicy
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.BluetoothHelper
import com.andrerinas.openheadunit.utils.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import android.os.SystemClock
import android.view.KeyEvent

/**
 * ICCOA-only key return channel and connection-state shell.
 *
 * QPlay replaced the phone protocol with ICCOA CarLink (Xiaomi CarWith), so the Android Auto
 * transport this class used to own (USB/wireless connect, SSL handshake, AapTransport read loop)
 * has been removed entirely. What survives here is what the ICCOA path still needs:
 *
 *  - [sendKey]: the single entry point for every physical button on the head unit. It applies
 *    key remapping, proprietary-key filtering, media-key Bluetooth routing and debounce, then
 *    hands the event to the ICCOA bridge (`IcocaBridge.forwardKey` -> `IccoaManager.sendKeyToPhone`
 *    -> `UCarAdapter.sendKeyEvent`). The gate asks the ICCOA session directly; the AA
 *    `TransportStarted` check is kept only because the sealed state below still carries it.
 *  - [connectionState]: a read-only state flow that stays at [ConnectionState.Disconnected] for
 *    the life of the process (no AA connection can ever exist again). Consumers - wake-detect
 *    guards, auto-connect UI, `RemoteControlReceiver` - observe it unchanged; their behavior is
 *    identical to a head unit where no AA session ever starts, which is exactly the ICCOA-only
 *    reality.
 *
 * ## Thread safety
 * [_connectionState] is a [MutableStateFlow] (thread-safe). [keyStates] is only touched from
 * the callers' dispatch paths (main thread for receivers, projection activity key dispatch).
 */
class CommManager(
    private val context: Context,
    private val settings: Settings) {

    /**
     * Represents the lifecycle state of the (former) Android Auto connection.
     *
     * The full state machine is retained as a type even though no transition can occur anymore:
     * consumers pattern-match on [TransportStarted] (RemoteControlReceiver), [Connecting]
     * (wake-detect guards) and [Disconnected] (initial value). Keeping the states keeps those
     * call sites untouched and their semantics explicit - "an AA session would look like this,
     * and there never is one".
     */
    sealed class ConnectionState {
        data class Disconnected(
            val isClean: Boolean = false,
            val isUserExit: Boolean = false
        ) : ConnectionState()

        object Connecting : ConnectionState()
        object Connected : ConnectionState()
        object StartingTransport : ConnectionState()
        object HandshakeComplete : ConnectionState()
        object TransportStarted : ConnectionState()
        data class Error(val message: String) : ConnectionState()
    }

    /** IO-bound scope; only [destroy] cancels it now that no async connection work remains. */
    private val _scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Cached answer of the Bluetooth media probe used by media-key routing, and when it was taken. */
    private var btMediaLinkCached: Boolean? = null
    private var btMediaLinkCheckedAt: Long? = null
    private val BT_MEDIA_LINK_CACHE_MS = 2_000L

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected())

    /** Public read-only view of [_connectionState]. Never leaves [Disconnected] in an ICCOA-only build. */
    val connectionState = _connectionState.asStateFlow()

    /**
     * `true` while a (former) AA connection exists. Always `false` here - no code path can
     * leave [Disconnected] anymore - but kept as an API so wake-detect and auto-connect UI
     * read the same property they always have.
     */
    val isConnected: Boolean
        get() = connectionState.value.let {
            it is ConnectionState.Connected ||
            it is ConnectionState.StartingTransport ||
            it is ConnectionState.HandshakeComplete ||
            it is ConnectionState.TransportStarted
        }

    private val keyStates = mutableMapOf<Int, KeyDebouncePolicy.KeyState>()

    /**
     * Sends a key press or release event to the phone with remapping and de-duplication.
     * This is the single entry point for all key events in the application.
     *
     * @param downTime `KeyEvent.getDownTime()` when the caller has a real event. It identifies the
     *                 physical press, so [KeyDebouncePolicy] can tell one press arriving by several
     *                 routes from two presses in quick succession. Callers holding only a keycode -
     *                 the proprietary OEM broadcasts - leave it null and get the time window.
     * @param source   where this delivery came from, for the log.
     * @return true when the event was handed to the ICCOA key channel. Callers that own the screen
     *         (the projection activity) use this to decide whether to consume the key or let the
     *         framework have it - Back must still close the mirror when no session exists.
     */
    fun sendKey(keyCode: Int, isPress: Boolean, downTime: Long? = null, source: String = "unknown"): Boolean {
        // CarLife 模式：方控直接转发到 CarLife+ 的硬按键通道（0x68008）。
        val carlifeActive = runCatching {
            com.andrerinas.openheadunit.carlife.CarLifePlusBridge.isRunning()
        }.getOrDefault(false)
        val carlifeSessionActive = runCatching {
            com.andrerinas.openheadunit.carlife.CarLifeManager.isSessionActive()
        }.getOrDefault(false)
        AppLog.i("CommManager: sendKey keyCode=$keyCode isPress=$isPress src=$source carlifeRunning=$carlifeActive carlifeSession=$carlifeSessionActive")
        if (carlifeActive || carlifeSessionActive) {
            // ★ 2026-12-18：0x68008 是一次一条的按键事件（无 down/up 语义，openlife-rs InputEvent::Key 同构）。
            //   此前 down/up 各发一条、CAN 抖动还会重复，播放/暂停的本地交替逻辑被多次翻转、
            //   互相抵消（实车表现：暂停一下就灵，恢复要按很多次）。
            //   接入 KeyDebouncePolicy 去重 + 只在按下时发送，一次物理按压 = 一条按键。
            val isMedia = isMediaKey(keyCode)
            val state = keyStates[keyCode] ?: KeyDebouncePolicy.KeyState()
            val decision = KeyDebouncePolicy.decide(
                state = state,
                isPress = isPress,
                downTime = downTime,
                isMediaKey = isMedia,
                now = SystemClock.elapsedRealtime()
            )
            keyStates[keyCode] = decision.state
            if (!decision.forward) {
                AppLog.v("CommManager: Dropping key $keyCode (isPress=$isPress, src=$source) - ${decision.dropReason}")
                return true  // 同一物理按压的重复到达：视为已消费，不再透传
            }
            if (!isPress) return true  // 只在按下时发；抬起仅维护去重状态
            val sent = runCatching {
                com.andrerinas.openheadunit.carlife.CarLifePlusBridge.sendHardKey(keyCode)
            }.getOrDefault(false)
            AppLog.i("CommManager: TX Key -> CarLife+=$keyCode (isPress=$isPress) src=$source -> $sent")
            return sent
        }

        // QPlay runs ICCOA only. The gate asks the ICCOA session directly; the AA
        // TransportStarted check below can no longer be true and is kept only to preserve
        // the original gate shape ("either link up").
        val icocaUp = runCatching { App.provide(context).icocaBridge.isSessionUp }.getOrDefault(false)
        if (!icocaUp && _connectionState.value !is ConnectionState.TransportStarted) {
            return false
        }

        // 1. Remapping (Physical -> Logical)
        // Check if the physical keyCode is mapped to a logical action in settings.
        // If not mapped, we use the original keyCode as the logical code.
        var logicalCode = settings.keyCodes.entries.find { it.value == keyCode }?.key ?: keyCode

        // 2. Proprietary Key Filtering
        // If the key is proprietary (internal ID > 1000) and NOT mapped, we drop it.
        // These keys are intended to be learned/mapped in the Keymap settings.
        if (keyCode >= 1000 && logicalCode == keyCode) {
            AppLog.v("CommManager: Ignoring unmapped proprietary key $keyCode")
            return false
        }

        // [FIX] BMW/Rotary Enter remapping: Most projection apps expect DPAD_CENTER (23) for
        // selection, but physical rotary knobs often send ENTER (66). Remap 66 -> 23.
        if (logicalCode == KeyEvent.KEYCODE_ENTER) {
            logicalCode = KeyEvent.KEYCODE_DPAD_CENTER
        }

        val isMedia = isMediaKey(logicalCode)

        // 3. Routing: a media button the head unit's own Bluetooth side is already acting on must
        // not be sent again, or one press performs the action twice. See MediaKeyRoutingPolicy.
        // Only media keys can be held back, so nothing else pays for the Bluetooth probe.
        if (isMedia) {
            val routing = settings.mediaKeyRouting
            if (!MediaKeyRoutingPolicy.shouldForward(routing, true, btMediaLinkForKeys())) {
                AppLog.v("CommManager: Not sending media key $logicalCode to the phone " +
                        "(routing=$routing, src=$source)")
                return false
            }
        }

        // 4. De-duplication: one press reaches us from several delivery paths at once.
        val state = keyStates[logicalCode] ?: KeyDebouncePolicy.KeyState()
        val decision = KeyDebouncePolicy.decide(
            state = state,
            isPress = isPress,
            downTime = downTime,
            isMediaKey = isMedia,
            now = SystemClock.elapsedRealtime()
        )
        keyStates[logicalCode] = decision.state

        if (!decision.forward) {
            AppLog.v("CommManager: Dropping key $logicalCode (isPress=$isPress, src=$source) - ${decision.dropReason}")
            return false
        }

        if (decision.releaseFirst) {
            AppLog.i("CommManager: Key $logicalCode was still held from an earlier press with no release - releasing it first")
            forwardKeyToIccoa(logicalCode, false)
        }

        AppLog.i("CommManager: TX Key -> ICCOA=$logicalCode (isPress=$isPress) src=$source")
        return forwardKeyToIccoa(logicalCode, isPress)
    }

    /**
     * Hands one key event to the ICCOA key channel: `IcocaBridge.forwardKey` ->
     * `IccoaManager.sendKeyToPhone` -> `UCarAdapter.sendKeyEvent`. This is what makes the
     * steering wheel drive the phone's player.
     */
    private fun forwardKeyToIccoa(logicalCode: Int, isPress: Boolean): Boolean {
        val sent = runCatching {
            App.provide(context).icocaBridge.forwardKey(logicalCode, isPress)
        }.getOrDefault(false)
        if (!sent) {
            AppLog.v("CommManager: ICCOA key channel refused key $logicalCode (isPress=$isPress)")
        }
        return sent
    }

    /**
     * Whether a Bluetooth media link is up, for [MediaKeyRoutingPolicy]. Null when the adapter would
     * not say.
     *
     * Cached briefly rather than probed per press: `getProfileConnectionState` is a binder call and
     * this runs on the main thread, from the projection activity's key dispatch.
     */
    private fun btMediaLinkForKeys(): Boolean? {
        val now = SystemClock.elapsedRealtime()
        // Nullable rather than a zero stamp: a head unit that starts projecting seconds after boot
        // has an elapsedRealtime small enough to look like a fresh cache entry.
        btMediaLinkCheckedAt?.let { if (now - it < BT_MEDIA_LINK_CACHE_MS) return btMediaLinkCached }
        btMediaLinkCheckedAt = now
        val state = BluetoothHelper.a2dpMediaLinkState(context)
        if (state != btMediaLinkCached) {
            AppLog.i("CommManager: Bluetooth media link state for key routing: $state")
            btMediaLinkCached = state
        }
        return state
    }

    private fun isMediaKey(code: Int): Boolean {
        return code == KeyEvent.KEYCODE_MEDIA_NEXT ||
               code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
               code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
               code == KeyEvent.KEYCODE_MEDIA_PLAY ||
               code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
               code == KeyEvent.KEYCODE_MEDIA_STOP ||
               code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ||
               code == KeyEvent.KEYCODE_MEDIA_REWIND
    }

    /**
     * Marks the (former) connection as disconnected. The state never leaves [Disconnected], so
     * this returns immediately - kept because `disconnect()` remains part of the public surface
     * used by UI exit paths and service teardown.
     */
    fun disconnect(sendByeBye: Boolean = true, isUserExit: Boolean = true) {
        if (_connectionState.value is ConnectionState.Disconnected) return
        _connectionState.value = ConnectionState.Disconnected(isUserExit = isUserExit)
    }

    /**
     * Cancels the internal coroutine scope and clears key debounce state.
     *
     * Call this when the owning component (the foreground service) is destroyed.
     * After [destroy], the CommManager instance must not be used again.
     */
    fun destroy() {
        keyStates.clear()
        _scope.cancel()
    }
}
