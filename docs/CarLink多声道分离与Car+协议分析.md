# CarLink（ICCOA）多声道分离与 OPPO / 一加 Car+ 音频协议分析

> 日期：2026-12-30（QPlay 0.9.26 / versionCode 165 实机验收）
> 证据来源：仓库内 `decompiled-sdk`（ICCOA 官方 SDK `icar-sdk.dex` 反编译）、QPlay 现有源码、对一加 15 手机 Car+ 车联 `com.oplus.ocar` **17.33.2**（`ocar.apk`，7 个 dex）的 JADX 反编译与 AOSP `AudioAttributes` / `AudioPolicy` 源码核对，以及 Redmi K20 Pro（充当车机端）与一加 15（手机端）双向 ADB 实测。

---

## 1. 结论速览

1. **ICCOA 协议线上本来就是按音源类型（`AudioType`）分路推音频的**，并不是手机只推一条混音流。每条音频帧在 20 字节固定头里都携带 `AudioType` 编号；SDK 在车机侧按 `AudioType` 各建一条 `AudioTrack`。
2. **CarLink 导航与音乐分不开的两个真实原因**：
   - **手机发送端先混了**（最常见于 OPPO / 一加 Car+）：Car+ 的「音量调节方式」若是「统一调节」，会在手机内用 `AudioMix` 把地图播报和音乐混进同一路 `STREAM_CAST_MUSIC`（48kHz 双声道）再发送。此时车机收到的是混好的 PCM，应用层无法分离。
   - **车机应用侧把多条流标成了同一个播放用途（`usage`）**：音量分组和功放路由看的是 `AudioTrack` 的播放 `usage` 而非焦点 `usage`。例如旧版 QPlay 把通知流标成媒体用途、通话流返回 `null` 导致与音乐共用媒体默认属性与焦点键。
3. **不压低的根因**：ICCOA SDK 的 `AudioPlayerMgr` 收到 `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK(-3)` **只打一行日志，从不调用 `setVolume`**；收到 `-2` 反而直接 `player.pause()`。所以「播报时压低音乐」必须在应用侧自己做软压低，不能指望 SDK，也不该完全依赖车机 `audio_policy`。
4. **Car+ 的地图分路是「按 UID 抓音」而非「按 usage 抓音」**：高德地图自己在手机上用 `USAGE_MEDIA` 播导航语音（24kHz 单声道），但 Car+ 的地图专用录音器 `MapRSRecord` 按地图包 **UID 白名单**用系统 `AudioPolicy` 单独抓音推成 `STREAM_TTS`（16kHz 单声道）——因此即便高德报媒体用途，只要 Car+ 开了「单独调节」就能分出来。
5. **实机验收结果（2026-12-30）**：音乐、导航、铃声（微信来电铃声）、电话（微信语音通话）四声道各自独立建轨；导航播报时音乐音轨音量自动降至 0.3、结束约 0.45s 恢复 1.0，音乐不中断；普通消息弹出通知留在手机端处理、不干扰车机；手选 1～20 号自定义声道（老接口 `AudioTrack`）换轨正常出声。

---

## 2. ICCOA CarLink 协议层音频模型

### 2.1 线上传输与 20 字节帧头

下行音频统一走一条 socket 通道 `ChannelType.MEDIA`，**端口 57229**（`UCarAudioManager` 内 `new ConnectChannel(ChannelType.MEDIA, false, true)`）。所有逻辑音源在这条通道上复用，帧格式为 `UCarRawProtocol` 的 RAW 消息：

- 20 字节 `MessageHeader`（`HEADER_SIZE = 20`）：offset 0 长度（u32）、offset 4 `seqId`、offset 8 `timestamp`、offset 12/13 命令描述（含 `cmdCategory=AUDIO(4)`）、**offset 14 `methodIndex`（即 `AudioType.getNumber()`）**、offset 16 `reserved`、offset 18 CRC16。
- `UCarRawProtocol.parseAudioType(message)` 即 `AudioType.forNumber(message.getMethod())`；`parseAudioMessage` 直接取 body 作为 PCM/AAC 负载，不带每帧额外元数据。
- `UCarProto.AudioIndex` 虽然定义了 `audioType` 字段，但在 SDK 代码中**没有任何引用**，实际分发不经过它。

### 2.2 `AudioType` 编号表

| 数值 | 枚举（`UCarCommon.AudioType`） | `UCarRawProtocol` 调试名 | 说明 |
|---|---|---|---|
| 0 | `STREAM_UNDEFINED` | `undefined` | 未指定 |
| 1 | `STREAM_IP_CALL` | `ip_call` | 网络语音 / 微信语音等 VoIP |
| 2 | `STREAM_MODEM_CALL` | `modem_call` | 蜂窝电话通话 |
| 3 | `STREAM_AI_ASSISTANT` | `ai_assistant` | 语音助手播报 |
| 4 | `STREAM_RING` | `ring` | 来电铃声 |
| 5 | `STREAM_NOTIFICATION` | `notification` | 通知音 |
| 6 | `STREAM_TTS` | `tts` | 导航播报（Car+ 地图回路） |
| 7 | `STREAM_SYSTEM` | `system` | 系统音 |
| 9 | — | `microphone` | **车机 → 手机 麦克风上行**（methodIndex=9） |
| 16 | `STREAM_CAST_MUSIC` | （常量枚举值） | 媒体音乐 / 镜像投屏音轨 |

### 2.3 状态通知与建轨流程

- 播放状态与格式由控制通道的 `UCarProto.NotifyAudioPlayerState` 下发，字段：`type(1)`、`state(2)`、`sampleRate(3)`、`channelMask(4)`、`encodingFormat(5)`、`mimeType(6)`。
- 调用链：`ControlManager` → `UCarAdapter.onAudioStateChanged(deviceId, type, format, state)` →（`state == START_PLAYER` 时遍历 `mPhoneDataListeners`，调用宿主的 **`IPhoneDataListener.getAudioAttributesByType(type)`** 取得 `UCarCommon.AudioAttributes`）→ `UCarAudioManager.handleAudioStateChanged` → `AudioPlayerMgr.managePlayer(type, format, state, attrs)`。
- `AudioPlayerMgr` 内部结构（字段名已在 `icar-sdk.dex` 二进制 `field_ids` 中核对）：
  - `mPlayers: HashMap<AudioType, AudioPlayerV2>`：key 仅为 `AudioType` 枚举，**没有子通道/多实例概念**。若手机把两路不同声音都标成 `TTS(6)` 推下来，在 SDK 这层只会存在一个播放器。
  - `createPlayer` 用 `new AudioPlayerV2(context, audioAttributes, type, format, sessionId, listener)` 建轨，`audioAttributes` 为 null 时兜底 `new UCarCommon.AudioAttributes(usage=1, ct=2, focusGain=1, streamType=3)`。
  - `AudioPlayerV2` 持有 `mPcmPlayThread`（`PlayThread`），`PlayThread` 持有 `mTrack: AudioTrack`，由 `createTrack` 用 `new AudioTrack.Builder().setAudioAttributes(attrs)...build()` 创建——**用的是 `attrs.getAudioAttributes()`（播放属性）**。
  - 线程模型：`AudioPlayerMgr` 所有 `managePlayer` / `write` / `stopPlayer` 都投递到它自己的 `mHandler`（`HandlerThread` 名为 `AudioPlayerManagerThread`）执行；`createPlayer` 顺序为 `new AudioPlayerV2`（构造器内建 `mTrack`，线程尚未 `start`）→ `mPlayers.put(type, player)` → `player.play()`。

### 2.4 镜像音轨与麦克风上行

- 无线投屏 WFD sink 初始化（`CastManager` → `UCarAdapter.onWfdAudioInitialized`）固定以 `STREAM_CAST_MUSIC` 发一次 `START_PLAYER`，WFD 原生音频回调（`WfdListener.onAudioDataReceived`）也汇入 `UCarAudioManager.handleAudioDataReceived`。
- **上行麦克风只有一条**：`AudioType` methodIndex=9（`microphone`），由单个 `CarAudioRecorder` 负责，`isCallActive` 只是录音参数——上行不像下行那样按声道拆开。

---

## 3. SDK 音频焦点行为：为什么「分类型」不等于「会压低」

对 `AudioPlayerMgr` 反编译逐行核对的关键行为：

1. **焦点键 `getKey(a)`** = `focusGain + "_" + getAudioFocusAudioAttributes().usage + "_" + getAudioFocusAudioAttributes().contentType`。
   - `mFocusStateMap` 以这个字符串键存 `AudioFocusState`（含 `mHasFocus`、`mRequest`、`mListener`）。同一键的音源共享焦点状态，并会被 `addFocusAudioType` 加进同一个 `AudioFocusChangeListener.mAudioTypes` 列表。
   - 后果：当一条流 `stopPlayer` 且 `mAudioTypes.size()==1` 时会 `abandonAudioFocus` 并移除键；另一条流接下来的 `write()` 查不到 `mHasFocus` 状态，落入 `"no focus, drop data"`。这就是早期「通知/音乐共键导致断音」的根因（旧 `AudioFocusAttributionPolicy` 已拆过一轮焦点键）。
2. **一次性焦点闩 `mEnabledAudioFocusGain`**（初值 true）：
   - `createPlayer` 只要看到 `focusGain == 1` 就把它置 true（`player.play()` 前）。
   - `write()` 里 `focusGain == 1` 分支只在闩为 true 时申请一次焦点并立即把闩清 false（配合丢焦忽略窗口丢帧）；`focusGain != 1` 分支则不受闩限制，`!bean.mHasFocus` 就申请，已有焦点则 `addFocusAudioType`。
   - 因此**给非音乐流配 `focusGain=1` 会触碰音乐共享闩**，应避免。
3. **通话身份 `isVoiceCommunication`**：只判**播放属性** `usage == 2 (VOICE_COMMUNICATION) && contentType == 1 (SPEECH)`。
   - 命中后：建轨 `sessionId` 取 `MediaSessionProvider.getSessionId()`；`handleGainAudioFocus` 记录 `mCallState`，`isCallActive()`（`mCallState.mHasFocus || AudioManager.getMode()==3`）成立 → 回调里 `setSpeakerphoneOn(isCallActive())`。
   - `AudioManager.setMode(3 / 0)` 仅在 `mEnabledSetCallMode == true` 时执行，而它**默认是 `false`**（需调用 `UCarAudioManager.allowSetCallMode(true)` 才打开）。因此在手机上测试时通话流一般不会把系统切进 `MODE_IN_COMMUNICATION`（除非宿主其他逻辑显式 setMode）。
4. **焦点变化回调分支（`AudioFocusChangeListener`）**：
   - `-3`（`LOSS_TRANSIENT_CAN_DUCK`）：**只打一行日志**（"need pause or lower the volume"），不 pause、不清 `mHasFocus`、不 `setVolume`。
   - `-2`（`LOSS_TRANSIENT`）：调用 `handleLossAudioFocus(attrs, types, true)` → **循环对列表里所有 player 调 `pause()`**（不清 `mHasFocus`、不发 MEDIA_PAUSE）。
   - `-1`（`LOSS`）：`handleLossAudioFocus(..., false)`，若 `focusGain==1` 先给手机发一对 `MEDIA_PAUSE`（QPlay 补丁④已 NOP）、置 `mHasFocus=false`（补丁⑥已 NOP）并 `player.pause()`（补丁⑥已 NOP）。
   - 申请成功返回后：`handleGainAudioFocus` 置 `mHasFocus=true` 并通知宿主 `focus=1`（所以宿主看到 `type=STREAM_TTS focus=1` 是「焦点申请获批」的通知语义，不代表它申请的是 GAIN）。
5. **结论**：压低音量在 SDK 层是零实现。要实现真正可靠的「播报时压低音乐」，应用侧直接对音乐那条 `AudioTrack` 做 `setVolume()` 是最确定的办法。

### 3.1 私有声道号为什么必须用老接口 `AudioTrack(streamType, ...)`

AOSP `AudioAttributes.java`（已拉取 android-14.0.0_r1 源码核对）的 `Builder.setLegacyStreamType(streamType)` 会调用 `setInternalLegacyStreamType`：把流号经 `AudioProductStrategy.getAudioAttributesForStrategyWithLegacyStreamType` 或 `switch(streamType)` 换算成标准 `usage`/`contentType`/`flags` 存进 `AudioAttributes`，**并不保存原始数值流号**。

所以车机厂商自定义流号（如比亚迪 10、长安 11、延锋/凯迪拉克 0x22 或用户在 11～20 里选的私有号）在 `AudioAttributes` 里保不住；只有老式 `new AudioTrack(streamType, sampleRate, channelMask, encoding, bufferBytes, MODE_STREAM)` 构造器会把 `streamType` 直接传进 native 层（百度 CarLife 官方车机 SDK 的 `VehicleFactoryAdapter` / `AudioTrackManagerDualStreamType` 与 OpenHC 的 `PcmTrack` 都是这么做的）。

---

## 4. OPPO / 一加 Car+ 17.33.2 发送端多路音频机制（逆向实锤）

Car+ 在 ICCOA 模式下使用的是自己实现的连接与音频栈：`com.oplus.ocar.connect.iccoa.*`（不是闭源 `com.ucar.vehiclesdk.player` 那套接收端播放器）。

### 4.1 抓音技术：`AudioPolicy` + `AudioMix`（不是普通单流 `AudioRecord`）

`com.oplus.ocar.connect.submix.SubmixRecordCreator`：

- 为每一路 `AudioRecord` 构造 `AudioFormat`（采样率、声道掩码、编码），用 `AudioMixingRule.Builder`：
  - `setTargetMixRole(0)`
  - `usages` 非空 → 每个 usage 调 `addMixRule(1, AudioAttributes(usage))`
  - `uids` 非空 → 每个 uid 调 `addMixRule(4, Integer(uid))`（对应系统 dump 里的 `RULE_MATCH_UID`）
  - `excludeUids` 非空 → 每个 uid 调 `excludeMixRule(4, Integer(uid))`（`RULE_EXCLUDE_UID`）
  - `allowPrivilegedPlaybackCapture(false)`，`AudioMix.Builder(rule).setFormat(format).setRouteFlags(2)`（loopback）
- 经反射调用 `AudioManager.registerAudioPolicy(audioPolicy)` 注册，再调隐藏 API `AudioPolicy.createAudioRecordSink(mix)` 得到一条 **只接收匹配规则声音**的 `AudioRecord`。
- 在系统侧 `adb shell dumpsys media.audio_policy` 的 `Audio Policy Mix` 段可以直接看到这些规则（`MIX_TYPE_PLAYERS`、`Criterion: RULE_MATCH_UID / RULE_EXCLUDE_UID / RULE_MATCH_ATTRIBUTE_USAGE`），无需 root 即可验证分路是否真实生效！

### 4.2 录音器列表总装与分路门控

核心类：`com.oplus.ocar.connect.iccoa.audio.submix.a`（日志名 `IccoaSubmixAudioRecordCallback`），实现 `j` 回调并把 `List<AudioRecord>` 建进 `CopyOnWriteArrayList`。构造函数中的分支：

```java
// UserConnectionConfig.s(carId) 即读取 "iccoa_tts_enable"（默认 true）
boolean ttsEnable = UserConnectionConfig.s(carId);

// c.h(version) 判断协议版本字符串是否为 "1.0"（正则 ^(\d+)\.(\d+)(\.\d+)?$ 且 major==1 && minor==0）
// b.b(i0) 判断 vendorId=="0001" && productId=="0001"
// i0 字段：f11898c=protocolVersion, f11902h=vendorId, f11904j=vendorData, f11905k=productId
if ( (!c.h(protocolVersion) || b.b(currentDeviceInfo)) && ttsEnable ) {
    // 日志："music need separate map"
    records.add(new MusicRSRecord(3));   // 音乐轨（排除地图与助手）
    records.add(new MapRSRecord());      // record/c.java：地图/导航专用轨
} else {
    // 日志："music need mix map"
    records.add(new MusicRSRecord(1));   // 混音轨（只排除助手，不排除地图）
}
// 后续按配置/厂商分支追加 VOIP / 信令 / AI 助手 Record（见下）
```

- **QPlay 不会被版本门控挡住**：`icar-sdk`（`UCarConnectProxy`）通过 intent extra `"protocol_version"` 发给 `ShareLinkService` 写进 BLE 广播的版本字符串是 **`"1.5"`**（major=1, minor=5），`c.h("1.5")` 为 false，`!c.h` 成立。
- **决定分不分的是 `iccoa_tts_enable`**：对应 Car+ 设置里的「**声音与小布助手 → 声音音量调节方式 → 单独调节 / 统一调节**」。`VolumeAdjustWayModel` 点「单独调节」调用 `OCarManagerSDK.D0(protocolType, carId, true)`，反编译其内部类名字即 `setTTSChannelEnable`（binder `service.l0`）。切换后提示「切换方式将在重接后生效」，**必须断开重连才重建音频策略与录音器**。

### 4.3 各路 Record 的 AudioType、格式与过滤规则

`AbstractRSAudioRecord` 构造参数中：`f12251a` 为日志里的 `streamType`（实际就是 `AudioType` 数值），第 331 行调 `creator.a(rate, chMask, encoding, w(), v(), t(), ...)`，其中 **`w()`=usages、`v()`=uids、`t()`=excludeUids**。

| Record 类 | `AudioType` / 线上类型 | 采样率/格式 | usages（`w()`） | uids（`v()`） | excludeUids（`t()`） |
|---|---|---|---|---|---|
| `MapRSRecord`（`record/c.java`） | **6 = `STREAM_TTS`** | **16000 Hz，单声道** | null | **内置 7 地图包 UID** | null |
| `MusicRSRecord(3)`（separate） | 16 = `STREAM_CAST_MUSIC` | 48000 Hz | `{1, 14, 12}`（媒体/游戏/导航用途） | null | **7 地图包 UID + 助手包 UID** |
| `MusicRSRecord(1)`（mix） | 16 = `STREAM_CAST_MUSIC` | 48000 Hz | `{1, 14, 12}` | null | **仅助手包 UID**（地图混入！） |
| `AIAssistantRSRecord` | 助手流 | — | — | 助手 UID（`10129` 小布等） | — |
| `VOIPRSRecord` | 通话流（实测手机侧推 `IP_CALL`） | 48kHz 立体声 | `USAGE_VOICE_COMMUNICATION` | — | 排除助手与 VDC 等 UID |

内置 7 个地图包白名单（`bb.c.f858a`）：
`com.autonavi.minimap`（高德）、`com.autonavi.amapauto`（高德车机版）、`com.baidu.BaiduMap`（百度地图）、`com.baidu.mapauto`（百度地图车机版）、`com.baidu.naviauto`（百度导航）、`com.tencent.map`（腾讯地图）、`com.tencent.wecarnavi`（腾讯车机导航）。

助手包白名单（`bb.c.f859b`）：`com.oplus.ai.assistant`、`com.heytap.speechassist`。

### 4.4 手机侧其他音频开关（避免混淆）

| Car+ 界面文案 / 资源键 | 配置键 / 接口 | 作用维度 |
|---|---|---|
| **声音音量调节方式 / 音量调节方式 → 单独调节 / 统一调节**（`volume_adjust_single` / `volume_adjust_fusion`） | `iccoa_tts_enable` / `setTTSChannelEnable` | **是否把地图导航从音乐里拆成独立 `STREAM_TTS` 流推下来**（本次核心） |
| 导航播报时不压低音乐音量 / 导航播报不压低音乐声量（`audio_focus_dodging`） | `audio_focus_dodging` | 手机端播报时是否对媒体做焦点压低；若开了手机侧策略与车机侧软压低叠加，行为随手机变化。实测建议保持「不压低」关闭（即允许压低） |
| 互联通道（传输音频）/ 关闭互联通道（仅 ICCOA 生效）（`transmit_audio` / `experimental_play_audio_from_bluetooth_title`） | `car_setting_audio_channel_type`（值 `_bt` / `_vdc`） | 音频整体走蓝牙 A2DP 还是互联（VDC/ICCOA）通道——决定「有没有声音从车机走」，不是导航与音乐分轨开关 |

### 4.5 各类声音在 Car+ 上的实际去向（一加 15 实测）

| 手机上的声音源 | 手机本地 AudioAttributes | 是否推往车机 / 对应 `AudioType` |
|---|---|---|
| QQ 音乐等媒体 | `USAGE_MEDIA` | 推 → `STREAM_CAST_MUSIC(16)`，48kHz 立体声 |
| 高德导航播报（`iccoa_tts_enable=false`） | `USAGE_MEDIA`（高德自己报的就是媒体用途） | 混入 `STREAM_CAST_MUSIC`（车机无法分离） |
| 高德导航播报（`iccoa_tts_enable=true`） | `USAGE_MEDIA`（24kHz mono） | **单独推 → `STREAM_TTS(6)`，16kHz 单声道**（`MapRSRecord` 按 UID 抓，不受高德 usage 影响） |
| 小布语音助手 | 助手包 UID | 单独助手流（`AIAssistant`） |
| 微信语音来电铃声（`com.tencent.mm`） | `USAGE_NOTIFICATION_RINGTONE` | 推 → `STREAM_RING(4)`，48kHz 立体声 |
| 微信语音接通后通话 | `USAGE_VOICE_COMMUNICATION / SPEECH` | 推 → `STREAM_IP_CALL(1)`，48kHz 立体声 |
| 普通系统/弹窗通知音（SystemUI `MediaPlayer`） | `USAGE_UNKNOWN`（媒体默认）或普通通知用途 | **不进入 Car+ 上述抓音规则**（无 match 该规则且无独立 Mix），手机本机处理/响，不干扰车机音乐与导航 |

---

## 5. QPlay 0.9.26 实现与实测记录

### 5.1 默认身份表（`CarLinkAudioChannelPolicy`）

开启「多声道分离」（默认开）时生效；关闭后原样走旧 `AudioFocusAttributionPolicy`（旧表与旧单测未改，保证完全回退）：

| 音源 | 播放 usage / contentType | 焦点 `focusGain_focusUsage_focusCt` | 默认声道号 |
|---|---|---|---|
| 音乐 `CAST_MUSIC(16)` | `1 (MEDIA)` / `2 (MUSIC)` | `1_1_2`（与 SDK 默认完全一致） | 自动（可改 1～20） |
| 导航 `TTS(6)` | `12 (NAVIGATION_GUIDANCE)` / `1`（保留 adb `miauto_nav_usage` 覆盖） | `3_12_1`（MAY_DUCK） | 自动（可改 1～20） |
| 通知 `NOTIFICATION(5)` | **改为 `5 (NOTIFICATION)`** / `4`（旧表为媒体 1） | `3_5_4` | 自动（可改 1～20） |
| 电话 `IP_CALL(1)` / `MODEM_CALL(2)` | **改为 `2 (VOICE_COMMUNICATION)`** / `1`（旧表为 null） | `2_2_1`（`focusGain=2` 避开音乐一次性闩，独立键） | 自动（可改 1～20） |
| 铃声 `RING(4)` | `6 (NOTIFICATION_RINGTONE)` / `4` | `3_6_4` | — |
| 语音助手 `AI_ASSISTANT(3)` | `16 (ASSISTANT)` / `1`（不再跟随 `miauto_nav_usage`） | `3_16_1` | — |
| 系统音 `SYSTEM(7)` | `13 (ASSISTANCE_SONIFICATION)` / `4` | `3_13_4` | — |

安全护栏：非电话槽位即使用户手选了 6 号（蓝牙通话流），其 `AudioAttributes` 播放用途也不会写成 `usage=2 && contentType=1`（防止误中 SDK `isVoiceCommunication`），真正的 6 号流由老接口换轨实现。

### 5.2 运行时换轨与软压低（`CarLinkAudioChannelController`）

零新增 dex 字节码补丁，利用 SDK 现有的 `AudioPlayerManagerThread`：

1. 反射链：`UCarAdapter.mUCarAudioManager` → `UCarAudioManager.mAudioPlayerMgr` → `mPlayers` / `mHandler`。
2. 投递到 `mHandler` 把 `mPlayers` 替换为自定义 `HashMap` 子类 `TrackingMap`。SDK `createPlayer` 的 `mPlayers.put(type, player)` 发生在 `player.play()` **之前**（构造器已建 `mTrack`、播放线程尚未 start），所以 `TrackingMap.put()` 里做换轨没有并发写旧轨的问题。
3. 选中 1～20 号声道时：读取刚建好的 `AudioTrack` 的采样率/声道数/编码/缓冲，创建 `new AudioTrack(channelNumber, ...)`，检查 `state == STATE_INITIALIZED` 后写回 `PlayThread.mTrack` 并释放原轨；系统拒绝该号则保留原轨并写 INFO 日志。
4. 自动档完全不碰原轨，只让 SDK 按 `getAudioAttributesByType` 的播放用途建轨。
5. 软压低（`SoftDuck`）也在该 `mHandler` 上每 200ms 执行：检查触发源（默认 `STREAM_TTS`）是否 `PLAYSTATE_PLAYING` 且 `getPlaybackHeadPosition()` 较上一拍推进；发声期间对音乐轨 `setVolume(ratio)`（默认 0.3，API<21 用 `setStereoVolume`），停顿 450ms 内保持不回升，超时恢复 1.0。只调音轨音量，不动系统音量，不依赖车机 `audio_policy`。
6. 会话停机（`IccoaManager.releaseAudio()`）统一调 `release()` 恢复音乐轨音量并停止轮询；`TrackingMap` 本体留作普通 `HashMap` 跨会话复用。

踩坑记录：在 `IccoaManager` 内写匿名 `Logger` 时若写 `public void log(String m) { log(m); }`，Java 会解析到匿名类自身的方法造成无限递归 `StackOverflowError`，若被外层 `catch (Throwable)` 吞掉会表现为「逻辑在跑但所有日志消失」。必须显式写 `OuterClass.this.log(m)`。

### 5.3 设置入口与使用前提

- 统一入口：**QPlay「设置 → 声道设置」**（设置根页「连接设置」下方卡片，`AudioChannelSettingsFragment`）。
  - CarLink：多声道分离开关、音乐/导航/通知/电话四个声道号（自动或 1～20 号，编号同 HiCar / DiPlay）、导航播报压低音乐开关。
  - HiCar：音乐/导航声道与多声道总线声明，直接读写 `AudioPreferences`（与首页 HiCar Tab 同源）。
  - CarLife / CarPlay：两者默认已按独立通道/用途分轨，页面展示现状说明。
- **使用前提（OPPO / 一加 Car+ 用户必读）**：手机 Car+ 里必须把「声音与小布助手 → 声音音量调节方式」设为「**单独调节**」，否则 Car+ 发送端处于混音模式，车机侧无法分离。小米 CarWith / vivo Jovi InCar 是否有同类开关待真机取证。

### 5.4 本次实机验收日志摘要（Redmi K20 Pro 车机端 + 一加 15）

```
# 音乐与导航分轨
音源身份 STREAM_CAST_MUSIC（分声道）：焦点(1,1,2) 键=1_1_2，播放(1,2) 声道号=自动
声轨就绪 type=STREAM_CAST_MUSIC：独立音轨，AudioTrack usage=1，rate=48000Hz
音源身份 STREAM_TTS（分声道）：焦点(3,12,1) 键=3_12_1，播放(12,1) 声道号=自动
声轨就绪 type=STREAM_TTS：独立音轨，AudioTrack usage=12，rate=16000Hz

# 软压低与恢复（音乐只收 -3，不暂停）
软压低：导航播报发声中，音乐轨音量压至 ×0.3
（TTS STOP_PLAYER 后约 0.45s）
软压低恢复：播报结束，音乐轨音量恢复 1.0

# 微信来电铃声与通话
声轨就绪 type=STREAM_RING：独立音轨，AudioTrack usage=6，rate=48000Hz
声轨就绪 type=STREAM_IP_CALL：独立音轨，AudioTrack usage=2，rate=48000Hz

# 手选 3 号自定义声道
声轨已切自定义声道 type=STREAM_CAST_MUSIC：老接口 3 号，rate=48000Hz，buffer=9248B
```

同时一加 `dumpsys media.audio_policy` 在开启「单独调节」后可看到音乐 Mix 新增 `RULE_EXCLUDE_UID 10363`（高德 UID）并多出独立地图 Mix `RULE_MATCH_UID 10363`。

---

## 6. 排障速查与后续方向

1. **用户反馈「导航和音乐分不开 / 不压低」先看日志**：
   - 有没有 `声轨就绪 type=STREAM_TTS`？没有 TTS 建轨 → 手机根本没推独立 TTS 流（优先查 Car+「单独调节」开关并断开重连，或该手机/车联协议不走 TTS 流）。
   - 有 TTS 轨但没有 `软压低：...` 行 → 看 TTS `AudioTrack` 播放头是否在推进（静音帧/音轨未真正播放），软压低默认跟随 TTS 发声。
2. **后续可做（尚未实现）**：
   - **音频嗅探面板**：在 QPlay 内实时展示当前会话收到的 `AudioType` 列表、各自格式/码率、活动 `AudioTrack` 的 `usage` 与音量比，以及 Car+ 当前是否已分路（减少用户来回抓 logcat 的成本）。
   - CarLife / CarPlay 声道号可选化（两者协议已分轨，如需自定义车机流号可复用同一套声道设置模型）。
   - 小米 CarWith、vivo Jovi InCar 发送端多路分流开关与能力协商取证（用同样的 `dumpsys media.audio_policy` + 发送端 `dumpsys audio` 方法即可快速验证）。
