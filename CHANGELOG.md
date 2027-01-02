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
| 视觉体系 | 暗黑蓝 Bento 卡片首页、左侧分类 + 内嵌两级设置页、通栏大分段按钮与 `da_*` 主题令牌；ADB 端口只显示真实读到的值 |

## QPlay 0.9.39（2026-12-31）

- **修复通话上行回音**：AEC 参考改按 `AudioTrack.playbackHead` 实测播放延迟动态对齐（0.9.38 固定 380ms 滞后在队列深度漂移时失配，AEC 近乎空转）。
- **通话延迟 ~2s → 数百 ms**：新增温和变速排水（延迟 >600ms → 1.05x、>850ms → 1.10x、<450ms 恢复），替代队列静默吸收。

## QPlay 0.9.38（2026-12-31）

- **修复通话「对面声音快进/吞字」**：手机下行按 400~600ms 突发到达（平均≈实时），SDK 通话缓冲上限 300ms、快放阈值仅 600ms，每次突发触发 1.2 倍速变速播放（快进感）；0.9.37 的 550ms 削切水位又抢在变速前砍掉真实语音（11 秒吞 5 段共 2.1 秒）。现把 SDK 快放阈值强制抬到 900ms（突发由队列静默吸收，无变速无丢数据），削切水位退化为 1500/900ms 纯安全网。

## QPlay 0.9.37（2026-12-31）

- **修复通话上行回声（对方听到自己说话的回音）**：AEC 参考对齐重构——预填 380ms 参考滞后再启动消费、游标每帧整前进与麦克风时钟严格 1:1、环形缓冲扩至 4s；启用 Speex preprocess 残余回声抑制（静默 -40dB / 双讲 -22dB）；上行 2s 日志增加均值统计；修复 `libqplayaec.so` 16KB 页对齐。

## QPlay 0.9.36（2026-12-31）

- **修复通话语音「每说几个字就卡顿」（削积压上限低于 SDK 预缓冲门槛）**：0.9.35 实车核算手机下行总速率恰为实时（约 32046B/s），但固定 120ms（3840B）上限低于 SDK 250ms 预缓冲门槛（`mBuffingBytes=8000B`），每次削完只剩 1 块 2048B，播放线程 26 秒内 23 次进入 `waitBufferFilled(8000)` 干等、音轨反复欠载重启，59% 语音被我们削掉（26s 通话音轨仅交付 10.4s）。现改为高低水位迟滞控制：超过 550ms 高水位才触发、一次削到 320ms 低水位（且绝不低于 `mBuffingBytes + 2048B`），带 2s 冷却；先读快照喂 AEC 参考再削积压；同时修复 48k/立体声参考对齐数组余数越界缺陷。

## QPlay 0.9.35（2026-12-31）

- **通话队列改为原队列不替换字段的后台监控**：修掉 ART JIT 对 `final mPcmQueue` 循环不变量缓存导致反射换字段后播放线程仍读旧队列、`AudioTrack` `0 frames delivered` 全无声的问题。后台 15ms 非阻塞 `poll()` 削积压 + 只读快照喂 AEC 参考，保证下行通话与拨号回铃音 PCM 正常进扬声器音轨。

## QPlay 0.9.34（2026-12-31）

- **通话麦克风参数复刻 SDK 原生**：`channelConfig=12` 且不支持立体声录制时按 `rate*2`（32kHz）单声道建轨（与原生字节流一致），Speex 同步支持 32k；开麦建轨前预置 `mode=3`；`sendMicRecordData` 传严格等长数组防溢出；上行改 20ms 小块读取并每 2s 打印原始/AEC 后峰值与发送成功失败计数。

## QPlay 0.9.33（2026-12-31）

- **修正通话队列读写端未同步指向同一实例**：`AudioPlayerV2.mInputDataQueue`（写）与 `PlayThread.mPcmQueue`（读）同时替换为同一 `CarLinkCallAudioQueue`，修掉 0.9.32 写旧读新导致的下行无声；同时修复 Speex 参考游标断流超前问题（`ref_r <= ref_w`）。

## QPlay 0.9.32（2026-12-31）

- **CarLink 通话低延迟与软件 AEC 消回音**：替换 SDK 通话 `mPcmQueue` 为限积压 120ms 的 `CarLinkCallAudioQueue`（消除实测 1.4s 队列延迟，顺带提取下行参考 PCM）；内置 BSD SpeexDSP 原生库（`libqplayaec.so`）在麦克风上行跑 16kHz 双路径 AEC，解决车机输入线程与 `speechserver` 共享 6 声道且实际 0 效果链导致的「对方听到回音」；跨短暂开关麦保留 AEC 滤波权重。

## QPlay 0.9.31（2026-12-31）

- **修复 CarLink 打电话退出投屏（开麦监听 NPE 崩溃）**：`registerAudioRecorderListener` 改为在 init 后及通话/连接回调/3s 心跳中反射复核挂载，确保 SDK 重建 `UCarAudioManager` 后监听不丢、不再 `NullPointerException`。
- **清理诊断日志中的 `AOAHostSetup` USB 枚举刷屏**：避免每 0.5s 一轮的 USB 扫描详情挤掉 `DiagnosticJournal` 与 logcat 里的通话/断连现场。

## QPlay 0.9.30（2026-12-31）

- **CarLink 通话回音治理**：电话焦点改车机 `wechatcall`（`2_2_4`，与常驻 `vr_mic` 共存，避免 `LOSS_TRANSIENT` 打断 `mode=3`）；自研 `CarLinkCallAudioRecorder` 接管麦克风采集与 AEC（幂等不重开、先 `stop()` 再释放、锁内置麦、绑定共享 session）；通话期间禁止自持静默焦点/焦点收回抢媒体焦点。
- **CarLink 有线/无线严格互斥**：有线档所有广播/兜底/配对码刷新一律看纯偏好 `usbLinkPreferred()`，拒绝非 USB 通道连入；修复 `patch_libusbio_hash.py` 节头表 8 字节未对齐导致的 arm64 `libusbio.so` 拒绝加载。
- **debug 版默认全量日志**：默认 `VERBOSE` 连续落盘（`--pid=本进程 *:V`）、SDK 日志不降噪不限流，诊断缓冲放宽至 10 万行；正式版精简不变。

## QPlay 0.9.29（2026-12-31）

- **「检查更新」静默化与国内优先超时优化**：不弹模态进度框，清单 CNB→R2→GitHub、3s/8s 短超时、15s 总截止。
- **修复旧 Gitee 兜底源的 sha256 404**：校验文件地址改为 Release 资产直链，清单全不可达时回退也能完成校验升级。

## QPlay 0.9.28（2026-12-31）

- **更新通道升级为官方清单**：优先读 `latest.json`，按「包名 + 签名证书指纹」双匹配下发；未登记的换皮 fork 不提示更新、不回退旧网页解析；清单内联 sha256，信任域扩展 GitHub / 03 商店 R2 / CNB；新增 `tools/make_update_manifest.py` 发布预检脚本并接入 CI。

## QPlay 0.9.27（2026-12-31）

- **捐助名单新增**：Xxiner（2026-12-25，5 元）、鑫森（2026-12-26，3 元），同步至应用「关于」页、中英文 README 与官网页面。
- **重新上架 03 APP 商店**：商店版本由 0.8.3（114）更新至 0.9.27（166）。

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
