package com.shilapi.xcertplay.media

/** 老 ROM 可能直接抛异常，或者返回一个未初始化的 AudioTrack。 */
internal object LegacyAudioFallback {
    fun <T> build(
        createLegacy: () -> T,
        isInitialized: (T) -> Boolean,
        release: (T) -> Unit,
        createFallback: () -> T,
    ): T {
        val candidate = try { createLegacy() } catch (_: RuntimeException) { null }
        if (candidate != null) {
            if (isInitialized(candidate)) return candidate
            release(candidate)
        }
        return createFallback()
    }
}
