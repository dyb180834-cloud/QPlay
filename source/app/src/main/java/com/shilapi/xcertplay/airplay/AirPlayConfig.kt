package com.shilapi.xcertplay.airplay

/** Display insets in pixels, used for CarPlay viewArea and safeArea declarations. */
data class AirPlayInsets(
    val top: Int = 0,
    val bottom: Int = 0,
    val left: Int = 0,
    val right: Int = 0,
)

/** One display advertised to the phone in /info. */
data class AirPlayDisplayConfig(
    val widthPixels: Int,
    val heightPixels: Int,
    val widthPhysicalMm: Int? = null,
    val heightPhysicalMm: Int? = null,
    val fps: Int = 60,
    val primaryInputDevice: Int = 1,
    val viewArea: AirPlayInsets? = null,
    val safeArea: AirPlayInsets? = null,
    val safeAreaDrawOutside: Boolean? = null,
    val initialUrl: String? = null,
)

/** One OEM homescreen icon. */
data class AirPlayIcon(
    val widthPixels: Int,
    val heightPixels: Int,
    val data: ByteArray,
)

/** Immutable accessory configuration consumed by the AirPlay session server. */
data class AirPlayConfig(
    val deviceName: String,
    val deviceId: String,
    val btMac: String,
    val sourceVersion: String,
    val main: AirPlayDisplayConfig,
    val cluster: AirPlayDisplayConfig? = null,
    val rightHandDrive: Boolean = false,
    /** Preferred listen port; conflicts fall back to an OS-assigned port. Zero requests one directly. */
    val port: Int = 7000,
    val entertainmentSampleRate: Int = 48000,
    val hevc: Boolean = false,
    val disableAudioOutput: Boolean = false,
    val microphone: Boolean = false,
    val microphoneOpus: Boolean = true,
    /**
     * 只有 ROM 真能创建对应编解码器时才向手机宣告 Opus（见 AudioCodecAvailability）；
     * Android 4.4 两者都没有，硬宣告会让通知、Siri 与通话全部静音。
     */
    val opusOutputAvailable: Boolean = true,
    val opusInputAvailable: Boolean = true,
    /** 各声道数下本机真能播放/录音的 PCM 采样率；默认全量，兼容未探测能力的调用方与测试。 */
    val pcmOutputMonoRates: Set<Int> = AudioStreamCodec.PCM_RATES.toSet(),
    val pcmOutputStereoRates: Set<Int> = AudioStreamCodec.PCM_RATES.toSet(),
    val pcmInputMonoRates: Set<Int> = AudioStreamCodec.PCM_RATES.toSet(),
    val manufacturer: String = "xcertplay",
    val model: String = "xcertplay",
    val oemLabel: String = "xcertplay",
    val icons: List<AirPlayIcon> = emptyList(),
)
