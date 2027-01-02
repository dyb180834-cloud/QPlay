<!--
  维护约定：README / README.en.md 仅作对外展示，功能状态有重大变化或需要替换实机截图时更新。
  日常发版、改默认值不要动这里；版本号以 Releases 与应用内「关于」为准。
-->

# QPlay

[English](README.en.md) · [下载](https://github.com/deku772/QPlay/releases) · [更新日志](CHANGELOG.md) · [参与贡献](CONTRIBUTING.md) · [问题反馈](https://github.com/deku772/QPlay/issues)

**把手机投到车机大屏，车机上只装一个应用。**

QPlay 是一个运行在 **Android 车机端**的开源投屏接收器：把 CarLink（ICCOA）、CarLife、HiCar、CarPlay 等手机原生车联能力接到车机大屏上。它不改造手机、不替换手机生态、不依赖浏览器，也不要求车机 root。CarLife 有 USB 有线与无线两档，见下文。

![QPlay 首页主界面：暗黑蓝卡片布局](marketing/images/qplay-home.png)

![Android 6.0+](https://img.shields.io/badge/Android-6.0%2B-3DDC84?style=flat-square) ![AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue?style=flat-square) ![CarLink](https://img.shields.io/badge/CarLink-ICCOA-orange?style=flat-square) ![CarLife](https://img.shields.io/badge/CarLife-Baidu-red?style=flat-square) ![HiCar](https://img.shields.io/badge/HiCar-HarmonyOS-blue?style=flat-square) ![CarPlay](https://img.shields.io/badge/CarPlay-Apple-lightgrey?style=flat-square)

- 许可证：AGPL-3.0
- 车机要求：Android 6.0+ 完整可用；Android 5.x 可安装、BLE 发现可用（经 `__register_atfork` shim），但 ICCOA 握手受 SDK native 层限制（实测 Midrive M04 init 静默失败）；双 ABI（arm64-v8a / armeabi-v7a）

[下载](#下载与安装) · [快速开始](#快速开始) · [常见问题](#常见问题) · [文档与更新](#文档与更新) · [反馈](#获取更新与反馈)

---

## 界面预览

| 画面与连接设置（通栏大按钮 + 五段投屏 DPI） | 关于页（手机扫码下载 + 竖排赞赏名单） |
| :---: | :---: |
| ![QPlay 画面与连接设置](marketing/images/qplay-carlink.png) | ![QPlay 关于页：扫码下载与赞赏名单](marketing/images/qplay-about.png) |

- **默认暗黑品牌蓝**：深邃蓝黑底配品牌电光蓝按钮与选中态；首页四模式卡 + 中栏三段式 + 右栏分步指南铺满整屏，竖屏自适应单列。
- **赞赏码点击放大**：左栏内置微信赞赏码，点击即可在屏幕中央放大，手机扫码更方便。
- **完整图库**：更多模式与设置页实机截图见最新 [GitHub Release](https://github.com/deku772/QPlay/releases/latest) 发布页。

---

## 快速开始

先按「我想做什么」找到对应档位，再去看详细步骤：

| 我想…… | 车机上选 | 成功标志 | 详细步骤 |
|---------|----------|----------|----------|
| 小米 CarWith / OPPO Car+ / vivo Jovi InCar 无线投屏 | **CarLink → 无线（Wi-Fi Direct）→ 打开投屏** | 手机车联列表出现 `QPlay-Car`，确认配对码后出画 | [CarLink](#carlink) |
| 同上，但手边有 USB 数据线 | **CarLink → USB 有线**，插线 | 插上即连、拔线回待机，延迟最低 | [CarLink](#carlink) |
| 百度 CarLife+ / OPPO Car+ 有线 | **CarLife → USB 有线**，插线 | 投屏页出画，触控与方向盘按键可用 | [连接指南](#连接指南) |
| 百度 CarLife+ / OPPO Car+ 无线 | **CarLife → 无线**（蓝牙配对 + 同一局域网） | 首次在手机 Car+ 里手动连一次，之后自动连上并自动进入投屏 | [CarLife](#carlife) |
| 华为 / 荣耀手机无线投屏 | **HiCar → 车机自带热点**（先停用原厂 HiCar） | 扫码或 6 位连接码通过，进入全屏 | [HiCar](#hicar) |
| iPhone 无线投屏 | **CarPlay → 无线**（先与车机蓝牙配对） | 手机启动 CarPlay 后车机出画 | [CarPlay](#carplay) |
| 车机建不起 Wi-Fi Direct 组 | **CarLink 车载热点模式**（先填热点名/密码）或 **CarPlay 复用车机热点** | 手机加入热点后出画 | [CarLink](#carlink) |

---

## 四条链路，一个入口

首页按 **CarLink / CarLife / HiCar / CarPlay** 排列，按当前链路显示无线或 USB 有线选项。

| 链路 | 面向手机 | 连接方式 | 状态 |
|------|----------|----------|------|
| **CarLink**（ICCOA） | 小米 CarWith、OPPO Car+、vivo Jovi InCar 等 | 无线（Wi-Fi Direct / 车载热点）、USB 有线 | 稳定可用；多声道分离（导航 / 音乐 / 铃声 / 电话分轨与播报软压低）已实机验收 |
| **CarLife** | 百度 CarLife+、OPPO Car+ 等 | USB 有线（AOA）；无线（蓝牙配对 + 同一局域网） | 稳定可用：有线 2026-12-18、无线 2026-12-29 均实车跑通（视频、音频、触控、方向盘按键、自动连接与旋转重连） |
| **HiCar** | 华为 / 荣耀手机 | 无线（车机热点 / 本机热点）、USB 有线 | 稳定可用（无线已在 Mate 60 Pro 鸿蒙 4.2 真机跑通） |
| **CarPlay** | iPhone | 无线（Wi-Fi Direct + AirPlay + MFi / 复用车机热点）、USB | 稳定可用 |

四条链路互斥：同一时刻只允许一条会话占用 USB / 射频，切换到另一条前会先断开旧链路（首页会给出提示）。

---

## 下载与安装

- **当前正式版**：**v0.9.67**（versionCode 206，由 GitHub Actions 远端编译签名）
- **GitHub Releases**：https://github.com/deku772/QPlay/releases
- **Gitee 镜像**：https://gitee.com/deku772/QPlay/releases
- **项目首页**：https://deku772.github.io/QPlay（英文版：/en.html）
- 只有一个 APK，直接装到车机即可；已装旧版可直接覆盖升级（包名不变）。
- 若系统提示「签名不一致」，请先卸载旧版（早期版本换过签名密钥）。
- 应用内「检查更新」只负责下载并校验安装包，随后拉起系统安装界面，由你手动确认，不会静默安装。

## 合规说明

- 本软件仅用于**研究、学习与开发**目的，不面向商业车载场景分发，不提供任何形式的质量担保。
- 在真车上使用本软件导致的一切**安全与法律问题，由使用者自负**；驾驶中使用手机投屏违反道路交通安全法规，请仅在停车或副驾演示等安全场景使用。
- CarPlay 功能由开源实现提供，**未使用 Apple MFi 认证硬件**；相关 SDK 与协议的版权归各自厂商所有。

## 开源协议与衍生作品

QPlay 以 **AGPL-3.0** 发布。基于本仓库的二次开发必须：保持协议、保留署名（QPlay 与上游 Headunit Revived）、向使用者提供完整源码。改名换皮、闭源分发属于违规，我们将先友善指出限期整改，逾期向 GitHub 提交 DMCA 并向应用商店投诉。完整政策见 [LICENSE-COMPLIANCE.md](LICENSE-COMPLIANCE.md)。

## 获取更新与反馈

- **GitHub 主仓库**：代码、[Releases](https://github.com/deku772/QPlay/releases) 与[问题反馈](https://github.com/deku772/QPlay/issues)（应用内「问题反馈」也指向这里）。
- **Gitee 国内镜像**：[gitee.com/deku772/QPlay](https://gitee.com/deku772/QPlay)，应用内「检查更新」走这个仓库的 Release。
- **微信公众号**：关注「轻消息」，版本更新与适配进展会在那里推送。
- **QQ群**：1135896563 —— 获取版本更新、适配进展与交流反馈。

---

## 连接指南

### CarLink

1. 车机打开 QPlay，选 **CarLink**，选无线或 USB 有线，点「打开投屏」。
2. 手机打开系统自带的车联：小米「CarWith」/ OPPO「Car+ 车连」/ vivo「Jovi InCar」。
3. 在手机列表里选择这台车机即可。

- 无线推荐 **Wi-Fi Direct**：连接前请关闭车机热点（热点与直连共用射频）。默认 2.4G 优先以保证老车机兼容性（设置界面已不再暴露「优先 5G」开关）。
- OPPO 的 Car+ 只支持 Wi-Fi Direct。
- 车载热点模式适合支持「配对后自动加入热点」的手机（如 CarWith）。热点由你在车机系统设置里手动打开，QPlay 只负责把热点名称/密码转告手机；这两项请在「连接设置」里手填（填写即保存）。名称或密码与车机不一致时手机端会提示密码不正确；不填则手机无法自动连上。
- USB 有线最稳、延迟最低，插线即连、拔线回待机。

#### CarLink 多声道分离（默认开启，0.9.26 起实机验收）

- **默认分轨与软压低**：按 ICCOA 协议 `AudioType` 把音乐、导航播报、铃声、电话各自建成独立 `AudioTrack`，并分别赋予播放用途 `USAGE_MEDIA` / `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` / `USAGE_NOTIFICATION_RINGTONE` / `USAGE_VOICE_COMMUNICATION`；导航播报真正发声时由应用直接把音乐音轨音量压到 **0.3**，结束约 0.45s 恢复 **1.0**（不依赖车机 `audio_policy` 也能压低，不会打断音乐）。普通消息弹出通知不被混入车机声道。
- **OPPO / 一加 Car+ 用户前置条件（重要）**：手机端 Car+ 会按「音量调节方式」决定要不要单独推送地图导航流。请在投屏页 Car+ 设置里打开「**声音与小布助手 → 声音音量调节方式 → 单独调节**」（并允许播报时压低音乐），然后断开重连一次；若保持「统一调节」，Car+ 在手机上就把导航混进音乐流推下来，车机端无法拆开。小米 CarWith / vivo Jovi InCar 是否有同类开关待真机确认。
- **自定义声道**：「**设置 → 声道设置**」里可为音乐 / 导航 / 通知 / 电话各自改选 **1～20 号**老式流类型声道（编号同 HiCar / DiPlay，适配使用私有声道号的车机），也可关闭「启用多声道分离」退回旧行为。
- 协议帧格式、`AudioPlayerMgr` 焦点行为与 Car+ 发送端 `AudioPolicy` 多路抓音逆向分析见 [docs/CarLink多声道分离与Car+协议分析.md](docs/CarLink多声道分离与Car+协议分析.md)。

### CarLife（有线 + 无线均已实车跑通）

- 首页入口位于 **CarLink 之后**，Tab 下可选 **无线 / USB 有线**（与 CarLink 的通道偏好互不影响，默认有线；无线连接成功后自动打开投屏页）。
- **USB 有线**：插线即自动连接并进入投屏，拔线自动断开回首页。视频、音频（音乐 / 导航播报 / 语音助手三路）、反向触控均已实车验证；投屏页内方向盘切歌、播放/暂停可用。
- **无线**：前提是手机与车机**蓝牙已配对**、两者在**同一局域网**（同一 Wi-Fi，或任一方开热点均可）、手机已安装百度 CarLife+ 组件。
- 无线首次：在手机「Car+ 车联 → 连接车辆 → 无线连接 → 百度 CarLife+」里手动点一次连接（手机热点 / 车机热点方式均可）。连成一次后手机会记住这台车机，之后只要车机在 CarLife 无线档、蓝牙与局域网就绪，车机会用蓝牙 HFP 自动唤醒手机 CarLife+ 并建链，无需再操作手机。
- 首页布局：状态卡内「打开投屏」「断开连接」等大并排，下方通栏切换无线 / USB 有线并附三步连接引导；CarLife 默认协商 **30fps**（对齐官方车机版默认），内置 AES 单解与解密失败自动重同步防花屏；点顶栏「旋转显示」按新方向自动重连。
- 方控走 0x68008 协议码映射 + 手机端 0x10026 播放状态真值跟踪，方向永远与手机实际状态一致；偶发丢键由置位键幂等重发兑底。
- 公共 USB 链路已补充权限等待、授权后恢复扫描、拔线状态复位和协议互斥；关闭「USB 插线自动拉起」后，后台插线不再主动弹权限框（Redmi 测试机已验证）。

操作与验收清单见 [docs/CarLife连接说明.md](docs/CarLife连接说明.md)。

### CarPlay

- 车机选 **CarPlay**，iPhone 需先与车机蓝牙配对（且蓝牙列表里只有这一台 iPhone）。
- 无线默认走 Wi-Fi P2P + AirPlay；如果「连接设置 → 车载热点」选了车载热点，则直接复用车机已开好的热点（不再建 P2P），热点名/密码与连接设置一致。
- 有线走 USB（IAP2 / NCM）。
- 无线与 USB 有线均已真车跑通。

---

### HiCar

> **⚠️ 先停用原车自带的 HiCar**：部分车机 ROM 预装了原厂 HiCar（如 `com.mengbo.huaweihicar`、`com.huawei.hicar` 等），它会抢占蓝牙配对和连接码通道，导致 QPlay 的 HiCar 连不上。进入 HiCar 页时会自动检测，命中会显示醒目提示；按提示在车机设置里停用原厂 HiCar，或执行 `adb shell pm disable-user --user 0 <包名>`，停用后提示自动消失，再按下面步骤连接。（0.6.3 起）

1. 手机先在系统蓝牙里与车机配对（这一步不做，HiCar 会在握手后直接拒绝）。
2. 车机打开 QPlay → 首页切 **HiCar**；无线先选「车机自带热点」或本机热点（默认车机热点）。
3. 点「开始连接」，用手机的 HiCar 扫描面板里的二维码，或在手机上输入 6 位连接码。
4. 手机认证通过后自动进入全屏投屏；触控、方向盘按键、转屏都走和 CarLink 同一套投屏页。

- 「车机自带热点」模式：先在车机设置里打开热点，名称/密码要与「连接设置 → 车载热点」一致；QPlay 只把凭据转告手机，不替车机开热点。
- 「本机热点」模式：由 QPlay 让车机开一个本地热点（Android 8.0+），不需要车机事先开热点。
- 实测环境：Redmi K20 Pro 车机 + 华为 Mate 60 Pro（鸿蒙 4.2.0.223），无线投屏、二维码配对均已跑通；USB 有线已接入但尚未在真机验证。

---

## 常见问题

按现象排查，先从最可能的几条开始：

### 手机搜不到车机 / 一直停在配对码

- 发现靠 BLE 广播（UUID `0xFCFB`），与 Wi-Fi 无关；先确认车机蓝牙已开启，且没有原厂互联占用广播通道。
- 打开「设备信息和日志」页看 `[Bluetooth / BLE]`：`leAdvertiser=NULL` 或兜底广播错误码 5 表示芯片不支持 BLE 广播，这类车机改走 USB 有线。
- 无线通道轨时，车机热点与 Wi-Fi Direct 互斥；热点模式下需先在「连接设置」里填对热点名和密码。

### 无线连上后卡在建 Wi-Fi，或报 10003 / 10008

- 先关掉车机系统热点，确认默认 **2.4G 优先**（老车机 5G 射频弱，建组易失败）后重试。
- 若此前失败留下残留 P2P 组，可在对应车型 profile 开启无线失败自愈，或重启 Wi-Fi 后再试。
- 仍失败就插 USB 数据线切到有线档：有线不依赖 Wi-Fi 组网。详细阶段对照见 [docs/低端车机适配说明.md](docs/低端车机适配说明.md)。

### 配对通过但黑屏、花屏或卡顿

- 首页把分辨率降到 **1080p / 720p**、帧率降到 **30 帧**、编码切到 **H.264**（老车机 HEVC 解码器容易失败），改档后重连生效。
- 检查是否开了全屏模式 / 屏幕边距导致触摸坐标偏移。

### 有画面没声音

- 音乐流需要系统音频焦点；若焦点被其他应用占用，可先暂停其他音源再重连。
- **CarLink 导航和音乐分不开 / 播报不压低**：OPPO / 一加 Car+ 先检查手机投屏设置「声音与小布助手 → 声音音量调节方式」是否为「单独调节」（改后需断开重连），并看 QPlay CarLink 日志有没有 `声轨就绪 type=STREAM_TTS` 与 `软压低` 行；详见上方「CarLink 多声道分离」与 `docs/CarLink多声道分离与Car+协议分析.md`。
- CarLife 三路音频（音乐 / 导航播报 / 语音助手）与蓝牙输出的关系见 [docs/CarLife连接说明.md](docs/CarLife连接说明.md)。

### CarLife 连上后很快断开 / 方向盘按键没反应

- 有线先换原装数据线，确认 USB 权限弹窗已允许；部分车机 SD 读卡器重启会触发误拔线，已做 AOA 过滤。
- 方控先看「设置 → 按键映射 / 方控」；微车流 ROM 的 CAN 通道与桥接说明见 [HANDOFF.md](HANDOFF.md)。

### HiCar 提示认证失败或连不上

- 先停用原厂 HiCar 释放蓝牙与连接码通道；手机必须先在**系统蓝牙**里与车机配对，否则认证握手会直接被拒。
- 「车机自带热点」模式要确认热点名/密码与「连接设置 → 车载热点」一致。

### 提问题前请附这些信息

1. 车机「设备信息和日志」页 →「复制全部」（纯文本，已脱敏，不含热点密码与凭据）；
2. 若可扫码，用离线日志二维码导出，手机扫码即可还原日志全文，不需要手机连车机网络；
3. 说明机型、Android 版本、ABI、使用哪条链路、无线还是 USB、问题发生时间，以及 **USB 有线是否正常**（用于把射频问题与 SDK/解码问题分开）。

---

## 文档与更新

- [更新日志](CHANGELOG.md) · [逐版完整变更](source/CHANGELOG-zh.md) · [早期版本说明](docs/releases/)
- [参与贡献与 README 维护约定](CONTRIBUTING.md)
- [低端车机适配说明](docs/低端车机适配说明.md) · [CarLife 连接说明](docs/CarLife连接说明.md) · [HiCar 集成方案](docs/HiCar集成方案.md)
- [CarLink 多声道分离与 Car+ 协议分析](docs/CarLink多声道分离与Car+协议分析.md)
- [编译约定](docs/编译约定.md) · [发版流程](docs/发版流程.md) · [项目交接](HANDOFF.md)

---

## 车机适配

QPlay 的目标是「一台 Android 6.0 以上的车机，装一个 APK 就能用」——不需要 root、刷机、外接盒子（4.1+ 可安装，5.x 仅 BLE 发现可用，详见车机要求）。对低端车机的系统性缺陷也做了针对性修复：

- 蓝牙扩展广播不支持的芯片：并行发出兼容的传统广播帧，保证手机能发现车机。
- 热点权限受限的车机：只声明 Wi-Fi P2P，绕开系统级热点 API。
- 触控不跟手：接管手势并锁定整段手势，坐标按 Surface 真实像素校正。
- 崩溃可定位：崩溃页直接显示版本号与完整堆栈，方便反馈。
- 32 位 / 低版本 Android 兼容：4.1+ 均可安装（5.x 原生库靠随包 atfork shim 加载），6.0+ 完整可用，7.0–14 实测覆盖，arm64-v8a 与 armeabi-v7a 双 ABI。

把安卓手机 / 平板当车机使用也可以，适配方式相同。**后续将提供手机端的最小适配应用**，让原生不带车联能力的 Android 手机也能接入。

---

## 主要特性

- 四种模式：CarLink / CarLife / HiCar / CarPlay，暗黑蓝 Bento 卡片首页左侧四张大模式卡一键切换，底部常用操作条直达热点、声道、自动连接与设备日志；CarLife 有无线（蓝牙配对 + 同一局域网，首次手动一次后自动连接）与 USB 有线两档。
- 无线（Wi-Fi Direct / 车载热点 / 本机热点）与 USB 有线多条通道。
- HiCar 二维码与连接码内嵌首页，车机热点 / 频段 / 蓝牙地址在「设置 → HiCar」里配置并持久化。
- CarPlay 可复用车机热点，没有 Wi-Fi Direct 的老车机也能连 iPhone。
- 分辨率 2K / 1080p / 720p / 自定义、帧率 30 / 60、编码 H.264 / H.265、投屏 DPI 均以首页通栏大按钮直接切换；无线默认 2.4G 优先保证兼容。
- CarLink 默认多声道分离：音乐 / 导航 / 铃声 / 电话分轨播放，导航播报自动压低音乐音轨，声道号可在「设置 → 声道设置」按车机自定义（1～20 号）。
- 反向触控（UIBC）、方向盘按键转发、音频回传（含抖动缓冲）；针对 CAN 方控车型（如奇瑞微车流 ROM）内置 CAN 桥，系统层吞掉方控键时也能转发到投屏协议。
- 车载热点与 Wi-Fi 直连严格互斥：AP 档只按热点广播，不再发起任何 Wi-Fi Direct 动作。
- 旋转跟随协商画布：竖屏内容竖屏显示、横屏内容横屏显示，不再挤压变形；转屏自动重建会话让手机按新方向编码。
- 自动配对码、重播看门狗、会话仲裁与 AOA 残留提示。
- 车机 IP:5555 直显，可直接 `adb connect`。
- 内置热点控制工具、语音引擎省电开关、Root 通道开关（局域网 23 端口始终封禁）。
- 中英双语界面，应用内检查更新。

---

## 构建

需要 JDK 21 与 Android SDK：

```bash
cd source
./gradlew assembleGithubDebug      # 调试包
./gradlew assembleGithubRelease    # 签名发布包
```

产物在 `source/app/build/outputs/apk/github/{debug,release}/`。

## 目录

| 路径 | 内容 |
|------|------|
| `index.html` | 项目首页（GitHub Pages 托管） |
| `source/` | 车机端 Android 工程（Kotlin + 少量 Java） |
| `docs/` | 适配说明、协议梳理与方案评估 |
| `CHANGELOG.md` | 更新日志入口；完整逐版变更见 `source/CHANGELOG-zh.md` |
| `CONTRIBUTING.md` | 参与贡献与 README 维护约定 |
| `releases/` | 各版本 APK 的 SHA-256 |
| `marketing/` | 发布用图文素材 |
| `decompiled-sdk/` | 车机 SDK 的反编译参考（仅研究用） |
| `tools/` | 发布与自检脚本 |

---

## 路线图

- **CarLife** 更多车型的有线兼容性验证；无线通道在更多手机型号（小米 CarWith / vivo 等）上的兼容性打磨。
- **HiCar** USB 有线真机验证与稳定性打磨。
- **手机端最小适配应用**：给原生不带 CarLink 的 Android 手机用。
- 更多车机型号的适配与低端机性能优化。

## 许可证与致谢

本项目以 **AGPL-3.0** 发布，完整文本见 [LICENSE](LICENSE)。包含的 GPL-3.0 代码说明见 [CARPLAY-STACK-NOTICE.txt](source/app/src/main/assets/CARPLAY-STACK-NOTICE.txt)。

参考与借用的开源项目：

- Headunit Revived（andrerinas）——本 fork 的上游
- OpenHC（GGBondLab，GPL-3.0）——HiCar 子系统移植来源
- wheelplay（fython，GPL-3.0）——CarPlay / AirPlay 协议栈
- CarOne（taksssss，GPL-3.0）——CarLife+ 协议栈参考与部分实现来源
- DiPlay、xcertplay 5415——CarPlay / MFi 参考实现
- BYDMate（AndyShaman）——比亚迪 HUD 参考

SDK 与基础库：ICCOA CarLink SDK（小米 CarWith）、百度 CarLife SDK、BouncyCastle、jMDNS、EasyLogger、AndroidX 与 Material Components。

CarPlay 由开源实现提供，**未使用 Apple MFi 认证硬件**，使用风险自负；相关 SDK 的版权归各自厂商所有。

## 捐助名单

如果这个项目帮到了你，欢迎在应用内「关于」页扫码支持。每一笔捐赠的捐助者名字都会刻在这里：

<!-- 捐助名单：按时间追加，格式 - 名字（日期） -->
- 姜健（2026-12-09，5 元）
- 2024（2026-12-11，5 元）
- 深蓝（2026-12-18，30 元）
- 稀饭.exe（2026-12-19，10 元）
- Xxiner（2026-12-25，5 元）
- 鑫森（2026-12-26，3 元）
- 眼里没水（2026-12-27，1 元）
- KK（休假版）（2026-12-29，1 元）
- 周末愉快（2027-01-02，5 元）
- 十二（2027-01-02，6.66 元）
- 卢涵Rn（2027-01-02，10 元）
- 诩 禾（2027-01-02，2 元）
- 。。。。。（2027-01-02，1 元）

## 致谢与社区

<details>
<summary>展开查看贡献与实车测试鸣谢</summary>

感谢在 GitHub Issues、QQ 群与微信公众号中提供实车日志、机型适配与复测反馈的车友，以及上游 Headunit Revived 和各开源协议栈的作者——你们的实测记录是 QPlay 能覆盖如此多车机与手机组合的原因。也欢迎按 [CONTRIBUTING.md](CONTRIBUTING.md) 补充适配记录与问题报告。

</details>

## Star 趋势

感谢每一位点亮 ⭐ Star 的车友与开发者！

[![Star History Chart](https://api.star-history.com/svg?repos=deku772/QPlay&type=Date)](https://www.star-history.com/?repos=deku772%2FQPlay&type=Date)

> AI生成
