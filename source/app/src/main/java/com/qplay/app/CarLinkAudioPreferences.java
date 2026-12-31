package com.qplay.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * CarLink（ICCOA）多声道设置（独立 SharedPreferences 文件，任意线程可读，改动即时落盘）。
 *
 * <p>默认即分声道：separationEnabled=true，四个可配槽位声道号都默认 0（自动 = 按用途建独立音轨，
 * 音乐 USAGE_MEDIA、导航 NAVIGATION_GUIDANCE、通知 NOTIFICATION、电话 VOICE_COMMUNICATION），
 * 用户知道自己车机的私有流号（如比亚迪 10、长安 11、延锋 0x22=34 之外的 1～20 号）时可改选 1～20 号。
 */
public final class CarLinkAudioPreferences {
    private static final String FILE = "carlink_audio_channels";

    public static final String KEY_SEPARATION = "separation_enabled";
    public static final String KEY_MUSIC_STREAM = "music_stream";
    public static final String KEY_NAVIGATION_STREAM = "navigation_stream";
    public static final String KEY_NOTIFICATION_STREAM = "notification_stream";
    public static final String KEY_CALL_STREAM = "call_stream";
    public static final String KEY_DUCK_MUSIC = "duck_music_enabled";
    public static final String KEY_DUCK_RATIO = "duck_ratio";

    private final SharedPreferences prefs;

    public CarLinkAudioPreferences(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public boolean separationEnabled() {
        return prefs.getBoolean(KEY_SEPARATION, true);
    }

    public void setSeparationEnabled(boolean value) {
        prefs.edit().putBoolean(KEY_SEPARATION, value).apply();
    }

    public int musicStream() {
        return CarLinkAudioChannelPolicy.normalizeChannel(prefs.getInt(KEY_MUSIC_STREAM, 0));
    }

    public void setMusicStream(int value) {
        prefs.edit().putInt(KEY_MUSIC_STREAM, CarLinkAudioChannelPolicy.normalizeChannel(value)).apply();
    }

    public int navigationStream() {
        return CarLinkAudioChannelPolicy.normalizeChannel(prefs.getInt(KEY_NAVIGATION_STREAM, 0));
    }

    public void setNavigationStream(int value) {
        prefs.edit().putInt(KEY_NAVIGATION_STREAM, CarLinkAudioChannelPolicy.normalizeChannel(value)).apply();
    }

    public int notificationStream() {
        return CarLinkAudioChannelPolicy.normalizeChannel(prefs.getInt(KEY_NOTIFICATION_STREAM, 0));
    }

    public void setNotificationStream(int value) {
        prefs.edit().putInt(KEY_NOTIFICATION_STREAM, CarLinkAudioChannelPolicy.normalizeChannel(value)).apply();
    }

    public int callStream() {
        return CarLinkAudioChannelPolicy.normalizeChannel(prefs.getInt(KEY_CALL_STREAM, 0));
    }

    public void setCallStream(int value) {
        prefs.edit().putInt(KEY_CALL_STREAM, CarLinkAudioChannelPolicy.normalizeChannel(value)).apply();
    }

    public boolean duckMusicEnabled() {
        return prefs.getBoolean(KEY_DUCK_MUSIC, true);
    }

    public void setDuckMusicEnabled(boolean value) {
        prefs.edit().putBoolean(KEY_DUCK_MUSIC, value).apply();
    }

    public float duckRatio() {
        return CarLinkAudioChannelPolicy.SoftDuck.clampRatio(prefs.getFloat(KEY_DUCK_RATIO, CarLinkAudioChannelPolicy.DEFAULT_DUCK_RATIO));
    }

    public CarLinkAudioChannelPolicy.Config toPolicyConfig(int legacyNavUsageOverride) {
        return new CarLinkAudioChannelPolicy.Config(
                musicStream(), navigationStream(), notificationStream(), callStream(), legacyNavUsageOverride);
    }
}
