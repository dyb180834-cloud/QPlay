# QPlay

[English](README.en.md) · [下载](https://github.com/deku772/QPlay/releases) · [问题反馈](https://github.com/deku772/QPlay/issues)

**把手机投到车机大屏，车机上只装一个应用。**

QPlay 是一个运行在 **Android 车机端**的开源投屏接收器：把 CarLink（ICCOA）、CarLife、HiCar、CarPlay 等手机原生车联能力接到车机大屏上。它不改造手机、不替换手机生态、不依赖浏览器，也不要求车机 root。CarLife 有 USB 有线与无线两档，见下文。

- 许可证：AGPL-3.0
- 车机要求：Android 6.0+ 完整可用；Android 5.x 可安装、BLE 发现可用（经 `__register_atfork` shim），但 ICCOA 握手受 SDK native 层限制（实测 Midrive M04 init 静默失败）；双 ABI（arm64-v8a / armeabi-v7a）
- 当前版本：**0.9.2**（versionCode 141）

---

## 理念：优雅、克制、精简

QPlay 的出发点，是让车机回到它最该扮演的角色——**一块好屏幕**。不另造一套车机系统，也不让用户在车上重建一遍手机生态。

- **原生优先。** 直接用手机系统自带的车联：小米 CarWith、OPPO Car+、vivo Jovi InCar、Apple CarPlay、华为 HiCar。手机端零额外安装，QPlay 只在车机侧把原生会话接住。
- **一套手机就够了。** 应用、账号、导航、音乐、语音都留在手机里。上车接上，车机直接呈现熟悉的大屏手机体验；下车带走，不在两套系统之间搬运生活。
- **不给车机增加负担。** 能靠一根 USB 线解决，就不要求车机额外开热点、连网络或消耗流量。不 root、不刷机、不装浏览器，把依赖减到最少。
- **克制，所以从容。** 界面低密度、少层级、大点击区，不堆伪车机桌面和花哨动效。该由机器完成的交给机器：开车即用，自动启动、自动连接、异常后尽力自动恢复。
- **开源、可审计。** AGPL-3.0，协议栈、兼容修复与诊断记录公开，可查、可改、可共建。
- **一种一种做好。** 启动页就是协议入口：当前按 CarLink、CarLife、HiCar、CarPlay 排列。每接入一种原生车联，就在启动页增加一个同样清晰的 Tab，在真车上验证后再增加下一种——逐个增加，不堆成一锅互相干扰的功能。

我们追求的不是“功能很多”，而是把手机原生的大屏体验，安静、可靠地接到车上。

---

## 四条链路，一个入口

首页按 **CarLink / CarLife / HiCar / CarPlay** 排列，按当前链路显示无线或 USB 有线选项。

| 链路 | 面向手机 | 连接方式 | 状态 |
|------|----------|----------|------|
| **CarLink**（ICCOA） | 小米 CarWith、OPPO Car+、vivo Jovi InCar 等 | 无线（Wi-Fi Direct / 车载热点）、USB 有线 | 稳定可用 |
| **CarLife** | 百度 CarLife+、OPPO Car+ 等 | USB 有线（AOA）；无线（同一 Wi-Fi，0.8.6 起） | 有线 2026-12-18 真车跑通：视频、音频、触控、方向盘按键均实车验证；无线入口已开，待实车验收 |
| **HiCar** | 华为 / 荣耀手机 | 无线（车机热点 / 本机热点）、USB 有线 | 稳定可用（无线已在 Mate 60 Pro 鸿蒙 4.2 真机跑通） |
| **CarPlay** | iPhone | 无线（Wi-Fi Direct + AirPlay + MFi / 复用车机热点）、USB | 稳定可用 |

四条链路互斥：同一时刻只允许一条会话占用 USB / 射频，切换到另一条前会先断开旧链路（首页会给出提示）。

---

## 下载与安装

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

## 连接指南

### CarLink

1. 车机打开 QPlay，选 **CarLink**，选无线或 USB 有线，点「打开投屏」。
2. 手机打开系统自带的车联：小米「CarWith」/ OPPO「Car+ 车连」/ vivo「Jovi InCar」。
3. 在手机列表里选择这台车机即可。

- 无线推荐 **Wi-Fi Direct**：连接前请关闭车机热点（热点与直连共用射频）。
- OPPO 的 Car+ 只支持 Wi-Fi Direct。
- 车载热点模式适合支持「配对后自动加入热点」的手机（如 CarWith）。热点由你在车机系统设置里手动打开，QPlay 只负责把热点名称/密码转告手机；这两项请在「连接设置」里手填（填写即保存）。名称或密码与车机不一致时手机端会提示密码不正确；不填则手机无法自动连上。
- USB 有线最稳、延迟最低，插线即连、拔线回待机。

### CarLife（有线已实车跑通；无线 0.8.6 起）

- 首页入口位于 **CarLink 之后**，Tab 下可选 **无线 / USB 有线**（与 CarLink 的通道偏好互不影响，默认有线）。
- **USB 有线**：插线即自动连接并进入投屏，拔线自动断开回首页。视频、音频（音乐 / 导航播报 / 语音助手三路）、反向触控均已实车验证；投屏页内方向盘切歌、播放/暂停可用。
- **无线**：要求手机与车机在同一局域网（车机连手机热点，或手机连车机热点）；车机在首页即挂 UDP 7999/8999 发现与 /24 扫描，手机端打开 CarLife / Car+ 即自动建链。无线入口 0.8.6 开放，待实车验收。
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

- 四种模式：CarLink / CarLife / HiCar / CarPlay，启动页顶部四个 Tab 直接切换；CarLife 有无线（同一 Wi-Fi）与 USB 有线两档。
- 无线（Wi-Fi Direct / 车载热点 / 本机热点）与 USB 有线多条通道。
- HiCar 二维码与连接码内嵌首页，车机热点 / 频段 / 蓝牙地址在「设置 → HiCar」里配置并持久化。
- CarPlay 可复用车机热点，没有 Wi-Fi Direct 的老车机也能连 iPhone。
- 分辨率 2K / 1080p、帧率 30 / 60 快捷切换。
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
| `releases/` | 各版本 APK 的 SHA-256 |
| `marketing/` | 发布用图文素材 |
| `decompiled-sdk/` | 车机 SDK 的反编译参考（仅研究用） |
| `tools/` | 发布与自检脚本 |

---

## 路线图

- **CarLife** 更多车型的有线兼容性验证（首帧、音频、拔插恢复、方控已实车跑通）；无线通道实车验收与断线恢复打磨。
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

> AI生成
