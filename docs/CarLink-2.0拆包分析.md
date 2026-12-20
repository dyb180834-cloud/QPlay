# CarLink 2.0（v13.0515）拆包分析

> 2026-12-19。样本：`Carlink_2.0_v13.0515.apk`（7.5 MB，classes.dex 7.9 MB + classes2.dex 4.9 MB，含 libovmsink.so / libusbio.so）。
> 反编译产物（jadx 1.5.0）在 `.temp/carlink-apk/src/sources/`，属过程产物不进版本库。

## 结论摘要

| 问题 | 结论 |
| --- | --- |
| 官方 SDK 有没有「丢焦点代发 PAUSE」 | **有，一模一样**。`com.ucar.vehiclesdk.g`（混淆名，tag 字符串就是 `AudioPlayerMgr`）的 `h()` 方法：`SystemClock.uptimeMillis()` 记时间 → `sendKeyEvent(MEDIA_PAUSE DOWN)` → `sendKeyEvent(UP)`，与我们 icar-sdk.dex 的 `AudioPlayerMgr.handleLossAudioFocus` 同源同语义。**SDK 层官方并没有解决这个问题。** |
| 丢帧窗口 | 同样存在：`g` 类里 `q=4000 / r=2000`（OPPO 与其他机型双档，与我们一致） |
| 官方真正的差异 | 宿主侧多一层**车机 OS 适配器**（`com.gxa.syncoreoslinkadapter` → 底层 `gxa.car.*`）：把 CarLink 媒体注册为车机**一等音源**（usage=73 `CARLINK_MEDIA`），焦点仲裁交给车机源管理器，不进 Android 焦点栈混战 |
| 宿主侧暂停策略 | `AudioMgr.onAudioSourceLoss(73, -1/-2/0)` → `MediaMgr.controlPause()` 暂停手机媒体；音源恢复时去静音继续放。静音（group mute）→ 自动补 PAUSE，取消静音 → 自动补 PLAY（比我们目前的静音联动更细） |
| 车控能力 | 适配器里全套：HVAC（空调）、车门、底盘、天窗遮阳帘、车窗、电池、场景、档位、硬键策略（HardKeyPolicyManager）、电源（CarPowerManager）、倒车/AVM。**这不是蓝牙通道，是车机系统 binder 服务**（`gxa.car.*` 类不在 APK 里，由车机 ROM 提供） |
| 适配器版本选择 | `persist.osadapter.interface.version`（2→V2Impl，默认 3→V3Impl） |
| 接口开关 | `SystemUtils` 里全部编译期常量 `true`（AUDIO/CARCONTROL/VR/APPFOCUS 全开，仅 KEYEVENT=false） |

## 对 QPlay 的三个推论

1. **我们的 dex 补丁路线是对等的，不是歪路。** 官方在同一台车上跑同样的 SDK，丢焦点代发 PAUSE 同样会发生——他们靠 OS 适配层把战场挪走，我们靠补丁把伤害兜住。在没有 `gxa.car.*` 服务的车机上，官方 CarLink 也躲不开这个问题。
2. **潜在的正确解法在车机侧，且可能有现成接口。** 若我们的 S56_HQX ROM 也提供 `gxa.car.*`（CarLink 全屏版曾装在这台车上，`icar03-hotspot` 仓库脚本也假设它存在），QPlay 理论上可以走同一套 `CarAudioManager` 音源仲裁（usage 73），从**源管理器层面**让微车流不能抢——那才是终局方案。
3. **用户想要的「车控」**大概率就是这层适配器（HVAC/车门/底盘），不是蓝牙协议；先上车确认服务在不在，再谈移植。

## 待上车验证（车机在线后执行）

```bash
adb shell getprop persist.osadapter.interface.version     # 适配器版本（2/3）
adb shell pm path <provider>                                # 找 gxa.car.* 的宿主包（framework jar 或 system app）
adb shell ls /system/framework /system/etc/perm            # 找 car 相关 jar 与权限定义
# root 通道下还可以：service list | grep -i car / audio，看 binder 服务名
```

验证通过 → 立项 `CheryOsLinkBridge`（音源仲裁优先，车控其次）；不通过 → 维持 0.8.8/0.8.9 的 SDK 补丁路线。

## 附：宿主侧音源事件语义（AudioMgr.java）

- `onAudioSourceGrant(usage=73, result∈{0,1,2,3})` → `mMediaFocusGranted=true`，若静音中则 `setGroupMute(1,false)` 恢复
- `onAudioSourceLoss(usage=73, result∈{-1,-2,0})` → 若媒体在放则 `controlPause()`（即发给手机 PAUSE）
- group mute → 记 `mIsMutePause` 并补 `startKeyEventMediaPause()`；取消静音 → 若 `isIsMutePause` 则补 `startKeyEventMediaPlay()`

> AI生成
