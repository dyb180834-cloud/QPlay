# 更新日志

QPlay 的**逐版完整变更**在 [`source/CHANGELOG-zh.md`](source/CHANGELOG-zh.md)：发版时 CI（`.github/workflows/variants.yml`）直接读取该文件顶部条目作为 GitHub Release notes，因此它是版本说明的唯一事实来源。

- 安装包、SHA-256 与逐版发布说明：[GitHub Releases](https://github.com/deku772/QPlay/releases) · [Gitee 镜像](https://gitee.com/deku772/QPlay/releases)
- 早期版本的独立说明文档：[`docs/releases/`](docs/releases/)
- 发版操作步骤：[`docs/发版流程.md`](docs/发版流程.md)

## 重要里程碑

| 阶段 | 内容 |
|------|------|
| 四链路统一入口 | 启动页按 CarLink / CarLife / HiCar / CarPlay 排列，同一时刻仅一条会话占用 USB / 射频 |
| 低端车机兼容 | 32 位 / Android 4.1+ 安装与运行库兼容（atfork shim、`DT_HASH` / 16KB 页对齐修复）、设备 profile 分层、Wi-Fi Direct / 车载热点 / USB 通道互斥与自愈 |
| CarLink 多声道分离 | 默认按音源类型独立音轨与播放用途（音乐/导航/通知/铃声/电话），播报软压低音乐，支持自定义 1～20 号声道（OPPO Car+ 需开「单独调节」） |
| CarLife 有线 + 无线 | AOA 有线投屏、三路音频、反向触控与方向盘按键实车跑通；CarLife+ 无线（蓝牙 HFP 唤醒 + 同局域网）实车跑通并自动进入投屏 |
| 诊断与反馈 | 设备信息和日志页、离线日志二维码与精简报告、崩溃按当前版本统计、日志降噪 |
| 视觉体系 | 深浅色派生色令牌、首页 2×2 模式卡与统一分段控件；ADB 端口只显示真实读到的值 |

## QPlay 0.9.26（2026-12-30）

- **CarLink 多声道分离与软压低默认开启**：音乐/导航/铃声/电话各自独立音轨与用途；导航播报时软件压低音乐音轨音量（不依赖车机 policy）；设置新增「声道设置」支持 1～20 号自定义声道及 HiCar 同源声道项（Car+ 手机端需开「单独调节」，原理见 [docs/CarLink多声道分离与Car+协议分析.md](docs/CarLink多声道分离与Car+协议分析.md)）。
- **首页 CarLink 建网前提提示**：WLAN 直连 / 车载热点下方显示对应前提说明（合并自未单独发版的 0.9.22）。

## QPlay 0.9.20（2026-12-29）

- **CarLink 日志页签也弹提示**：点「设备信息和日志 → CarLink」时独立弹一次「无线 CarLink 已验证正常、无需反馈，无法使用请升级车机或更换手机，目前只接收 CarLife / CarPlay / HiCar 日志」。

## QPlay 0.9.19（2026-12-29）

- **日志页签顺序与首页一致**：`CarLife / CarLink / CarPlay / HiCar`，默认 CarLife。
- **CarLink 报障分流**：切到 CarLink 时弹一次提示（无线 CarLink 已验证正常、无需反馈，无法使用请升级车机或更换手机，目前只接收 CarLife / CarPlay / HiCar 日志）；CarLink 报告顶部同步带上该结论。

## QPlay 0.9.18（2026-12-29）

- **首页模式卡顺序**：改为「CarLife+ / CarLink」在第一行、「CarPlay / HiCar」在第二行，CarLife 放左上第一格；新装默认档改为 CarLife+（已保存选择不受影响），引导用户优先使用已打通的 CarLife+，减少 CarLink 报障。

## QPlay 0.9.17（2026-12-29）

- **HiCar 外置 USB 蓝牙（第一版，默认关）**：OpenHC submodule 升至 0.4.0-android6，引入用户态 HCI/L2CAP/SDP/RFCOMM/ATT 协议栈；车机身份、BLE 广播、RFCOMM 控制通道与手机连接事件可按「本机 / 外置 USB dongle」切换，HiCar 无线页新增开关与 dongle 状态弹窗。默认沿用系统蓝牙，需 CSR8510 等 dongle 实机验证。

## QPlay 0.9.16（2026-12-29）

- **离线二维码按分区保留完整日志**：HiCar / CarLife / CarPlay 分区的「最近日志」从 5 行提到最多 40 行（只去重、不截断），避免排障现场（如 HiCar `PEER_TEARDOWN` 前的握手记录）被裁掉；CarLink 全进程 journal 仍保留 5 行速览。

## QPlay 0.9.15（2026-12-29）

- **修 Android 5.1 诊断误判**：`ProcessBitness` 增加 `VMRuntime.is64Bit()` 反射与 `nativeLibraryDir` 兜底，消除 64 位进程误报 `bitnessMatch: MISMATCH`；设备信息报告新增 `wirelessVerdict` 一行，直接给出 API<23 / Wi-Fi 关 / 蓝牙关的无线前提结论。

## QPlay 0.9.14（2026-12-29）

- **修 0.9.13 回归**：arm64 车机 `libusbio.so` 补 `DT_HASH` 时节头偏移写错导致 Android 10+ `dlopen` 报 `invalid shdr offset/size`、USB 有线降级不可用；已从原始库重新生成并加强 `tools/check_native_libs.py` 节头校验。
- **设备信息和日志页**：新增「CarLife」分页（通道、会话状态、蓝牙 HFP 唤醒、本机 IP、最近 CarLife 日志）；页面顶部与报告内增加反馈 QQ 群号 1135896563；说明改为只接受日志、不接受截图，崩溃报告页新增「复制日志」按钮。

## QPlay 0.9.13（2026-12-29）

- **CarLife+ 无线投屏打通并实车验证**：新增蓝牙 HFP 唤醒（`CarLifeBtPresence`）触发手机 Car+ 自动启动 CarLife+；首次在手机「Car+ → 连接车辆 → 无线连接 → 百度 CarLife+」手动连一次后，后续仅靠蓝牙配对 + 同一局域网自动连接并自动进入投屏。修复自动连接画布黑边、letterbox 触控偏移、旋转显示投屏不跟随、首页「连接」按钮误点等问题；CarLife 档不再显示热点设置。
- 通用默认配置调整为 **H.264 / 2.4G 优先 / 60 fps / 1080p**；5 GHz 仍可通过「优先 5 GHz」主动开启。
- 诊断日志加固：SDK 日志采集显式兜底 Wi-Fi P2P / 热点裸 tag，AOA 设备计数抑制限定 AOA 作用域避免误吞 P2P 建组证据；设备信息报告的 SDK 现场节补入 Wi-Fi 建组失败关键字。
- GitHub Pages 首页（`index.html` / `en.html`）版本号改为动态获取 + 无版本号的静态回落，不再残留旧版 `0.8.13 / versionCode 125`。
