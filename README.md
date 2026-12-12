# QPlay

[English](README.en.md) · [下载](https://github.com/deku772/QPlay/releases) · [问题反馈](https://github.com/deku772/QPlay/issues)

**把手机投到车机大屏，车机上只装一个应用。**

QPlay 是一个运行在 **Android 车机端**的开源投屏接收器：整合了 CarLink（ICCOA）、CarPlay 与 HiCar 三条链路（百度 CarLife 档自 0.5.4 下线，见下）。它不改造手机、不依赖浏览器，也不要求车机 root。

- 许可证：AGPL-3.0
- 车机要求：Android 7.0+，双 ABI（arm64-v8a / armeabi-v7a）
- 当前版本：**0.6.8**（versionCode 90）

### 本次更新（0.5.8）

- **HiCar 成为第三种连接方式**：首页第三个 Tab，无线走车机热点 / 本机热点，USB 有线也已接入；二维码与连接码直接内嵌在首页，不再跳独立的黑盒页。
- **CarPlay 复用车机热点**：连接设置选了「车载热点」时，CarPlay 不再强行建 Wi-Fi Direct，老车机没有 P2P 也能用。
- **首页「打开投屏 / 断开连接」常驻**：切换 Tab 后不再消失。
- **投屏方向对齐会话画布**：竖屏画布竖屏显示、横屏画布横屏显示，转屏会重建会话让手机按新方向重新编码。
- 赞赏二维码只留二维码本身。

---

## 为什么是 QPlay

**1. 用手机系统自带的车联，手机端零安装。**
小米 CarWith、OPPO Car+、vivo Jovi InCar 这些能力本来就在手机里，QPlay 只负责在车机侧把会话接住。用户不需要在手机上装任何东西，也不用折腾配对码之外的操作。

**2. 车机上只装一个 APP。**
对比走浏览器路线的方案（例如 OpenXPlay：依赖车机浏览器环境，需要车机与手机两端各装一个应用），QPlay 只有一个 APK，装完即用；也不需要车机上有可用的浏览器内核。

**3. 克制的设计语言。**
界面延续 Apple 的简洁、优雅、克制：一屏三档协议 + 两个主按钮（打开投屏 / 断开连接），没有堆砌伪车机桌面、没有花哨动效。信息密度低、点击目标大，开车时用眼睛余光就能操作。

**4. 开源、可审计。**
AGPL-3.0。协议栈、SDK 兼容修复、崩溃报告全部公开；发现问题可以直接提 issue 或自己改。

---

## 三条链路，一个入口

首页直接在 CarLink / CarPlay / HiCar 之间切换，连接方式可选 **无线** 或 **USB 有线**。

| 链路 | 面向手机 | 连接方式 | 状态 |
|------|----------|----------|------|
| **CarLink**（ICCOA） | 小米 CarWith、OPPO Car+、vivo Jovi InCar 等 | 无线（Wi-Fi Direct / 车载热点）、USB 有线 | 稳定可用 |
| **CarPlay** | iPhone | 无线（Wi-Fi Direct + AirPlay + MFi / 复用车机热点）、USB | 实验中，无线握手仍在打磨 |
| **HiCar** | 华为 / 荣耀手机 | 无线（车机热点 / 本机热点）、USB 有线 | 无线已在 Mate 60 Pro（鸿蒙 4.2）真机跑通，有线实验中 |

三条链路互斥：同一时刻只允许一条会话占用 USB / 射频，切换到另一条前会先断开旧链路（首页会给出提示）。

---

## 下载与安装

- **GitHub Releases**：https://github.com/deku772/QPlay/releases
- **Gitee 镜像**：https://gitee.com/deku772/QPlay/releases
- 只有一个 APK，直接装到车机即可；已装旧版可直接覆盖升级（包名不变）。
- 若系统提示「签名不一致」，请先卸载旧版（早期版本换过签名密钥）。
- 应用内「检查更新」只负责下载并校验安装包，随后拉起系统安装界面，由你手动确认，不会静默安装。

## 获取更新与反馈

- **GitHub 主仓库**：代码、[Releases](https://github.com/deku772/QPlay/releases) 与[问题反馈](https://github.com/deku772/QPlay/issues)（应用内「问题反馈」也指向这里）。
- **Gitee 国内镜像**：[gitee.com/deku772/QPlay](https://gitee.com/deku772/QPlay)，应用内「检查更新」走这个仓库的 Release。
- **微信公众号**：关注「轻消息」，版本更新与适配进展会在那里推送。

## 连接指南

### CarLink

1. 车机打开 QPlay，选 **CarLink**，选无线或 USB 有线，点「打开投屏」。
2. 手机打开系统自带的车联：小米「CarWith」/ OPPO「Car+ 车连」/ vivo「Jovi InCar」。
3. 在手机列表里选择这台车机即可。

- 无线推荐 **Wi-Fi Direct**：连接前请关闭车机热点（热点与直连共用射频）。
- OPPO 的 Car+ 只支持 Wi-Fi Direct。
- 车载热点模式适合支持「配对后自动加入热点」的手机（如 CarWith）。热点由你在车机系统设置里手动打开，QPlay 只负责把热点名称/密码转告手机；这两项请在「连接设置」里手填（填写即保存）。名称或密码与车机不一致时手机端会提示密码不正确；不填则手机无法自动连上。
- USB 有线最稳、延迟最低，插线即连、拔线回待机。

### CarLife（0.5.4 起下线）

CarLife 档已从首页移除。这条路做不到和 CarLink 一样的体验：

- **无线只能由手机端发起**：OPPO Car+ / 百度 CarLife 组件要求用户手动进入「设置 → 车+ 车连 → 无线连接 → CarLife → 连接」，车机侧无论怎么广播都不会让它自动发现（自动发现是 CarLink/ICCOA 才有的能力）；而且组件只在「热点拓扑」下才能算出车机 IP（手机开热点让车机接入，或车机开热点让手机连上），普通同一局域网走不通。
- **USB 有线**能建立会话、能出画面，但音频回传在真机上没有声音，尚未修完。

所以 0.5.4 把精力集中到 CarLink 与 CarPlay。CarLife 的代码与布局仍保留在仓库里，日后要恢复只需把首页 `mode_carlife` 按钮改回 `visible`。历史说明见 [docs/CarLife连接说明.md](docs/CarLife连接说明.md)。

### CarPlay（实验性）

- 车机选 **CarPlay**，iPhone 需先与车机蓝牙配对（且蓝牙列表里只有这一台 iPhone）。
- 无线默认走 Wi-Fi P2P + AirPlay；如果「连接设置 → 车载热点」选了车载热点，则直接复用车机已开好的热点（不再建 P2P），热点名/密码与连接设置一致。
- 有线走 USB（IAP2 / NCM）。
- 目前无线链路在部分 iPhone 的 AirPlay 会话阶段仍会被主动断开，正在对照参考实现继续排查；有线链路实现完整但尚未在真机打通。

---

### HiCar（实验性，无线已真机跑通）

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

QPlay 的目标是「一台 Android 7.0 以上的车机，装一个 APK 就能用」——不需要 root、刷机、外接盒子。对低端车机的系统性缺陷也做了针对性修复：

- 蓝牙扩展广播不支持的芯片：并行发出兼容的传统广播帧，保证手机能发现车机。
- 热点权限受限的车机：只声明 Wi-Fi P2P，绕开系统级热点 API。
- 触控不跟手：接管手势并锁定整段手势，坐标按 Surface 真实像素校正。
- 崩溃可定位：崩溃页直接显示版本号与完整堆栈，方便反馈。
- 32 位 / 低版本 Android 兼容：Android 7.0–14 实测覆盖，arm64-v8a 与 armeabi-v7a 双 ABI。

把安卓手机 / 平板当车机使用也可以，适配方式相同。**后续将提供手机端的最小适配应用**，让原生不带车联能力的 Android 手机也能接入。

---

## 主要特性

- 三种模式：CarLink / CarPlay / HiCar，一个首页切换（CarLife 档 0.5.4 起下线）。
- 无线（Wi-Fi Direct / 车载热点 / 本机热点）与 USB 有线多条通道。
- HiCar 二维码与连接码内嵌首页，车机热点 / 频段 / 蓝牙地址在「设置 → HiCar」里配置并持久化。
- CarPlay 可复用车机热点，没有 Wi-Fi Direct 的老车机也能连 iPhone。
- 分辨率 2K / 1080p、帧率 30 / 60 快捷切换。
- 反向触控（UIBC）、方向盘按键转发、音频回传（含抖动缓冲）。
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
| `source/` | 车机端 Android 工程（Kotlin + 少量 Java） |
| `docs/` | 适配说明、协议梳理与方案评估 |
| `releases/` | 各版本 APK 的 SHA-256 |
| `marketing/` | 发布用图文素材 |
| `decompiled-sdk/` | 车机 SDK 的反编译参考（仅研究用） |
| `tools/` | 发布与自检脚本 |

---

## 路线图

- **CarPlay** 无线 + 有线真机打通。
- **HiCar** USB 有线真机验证与稳定性打磨。
- **手机端最小适配应用**：给原生不带 CarLink 的 Android 手机用。
- 更多车机型号的适配与低端机性能优化。

## 许可证与致谢

本项目以 **AGPL-3.0** 发布，完整文本见 [LICENSE](LICENSE)。包含的 GPL-3.0 代码说明见 [CARPLAY-STACK-NOTICE.txt](source/app/src/main/assets/CARPLAY-STACK-NOTICE.txt)。

参考与借用的开源项目：

- Headunit Revived（andrerinas）——本 fork 的上游
- wheelplay（fython，GPL-3.0）——CarPlay / AirPlay 协议栈
- DiPlay、xcertplay 5415——CarPlay / MFi 参考实现
- BYDMate（AndyShaman）——比亚迪 HUD 参考

SDK 与基础库：ICCOA CarLink SDK（小米 CarWith）、百度 CarLife SDK、BouncyCastle、jMDNS、EasyLogger、AndroidX 与 Material Components。

CarPlay 由开源实现提供，**未使用 Apple MFi 认证硬件**，使用风险自负；相关 SDK 的版权归各自厂商所有。

## 捐助名单

如果这个项目帮到了你，欢迎在应用内「关于」页扫码支持。每一笔捐赠的捐助者名字都会刻在这里：

<!-- 捐助名单：按时间追加，格式 - 名字（日期） -->
- 姜健（2026-12-09）
- 2024（2026-12-11）
