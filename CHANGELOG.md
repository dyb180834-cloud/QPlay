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
| CarLife 有线 + 无线 | AOA 有线投屏、三路音频、反向触控与方向盘按键实车跑通；CarLife+ 无线（蓝牙 HFP 唤醒 + 同局域网）实车跑通并自动进入投屏 |
| 诊断与反馈 | 设备信息和日志页、离线日志二维码与精简报告、崩溃按当前版本统计、日志降噪 |
| 视觉体系 | 深浅色派生色令牌、首页 2×2 模式卡与统一分段控件；ADB 端口只显示真实读到的值 |

## QPlay 0.9.13（2026-12-29）

- **CarLife+ 无线投屏打通并实车验证**：新增蓝牙 HFP 唤醒（`CarLifeBtPresence`）触发手机 Car+ 自动启动 CarLife+；首次在手机「Car+ → 连接车辆 → 无线连接 → 百度 CarLife+」手动连一次后，后续仅靠蓝牙配对 + 同一局域网自动连接并自动进入投屏。修复自动连接画布黑边、letterbox 触控偏移、旋转显示投屏不跟随、首页「连接」按钮误点等问题；CarLife 档不再显示热点设置。
- 通用默认配置调整为 **H.264 / 2.4G 优先 / 60 fps / 1080p**；5 GHz 仍可通过「优先 5 GHz」主动开启。
- 诊断日志加固：SDK 日志采集显式兜底 Wi-Fi P2P / 热点裸 tag，AOA 设备计数抑制限定 AOA 作用域避免误吞 P2P 建组证据；设备信息报告的 SDK 现场节补入 Wi-Fi 建组失败关键字。
- GitHub Pages 首页（`index.html` / `en.html`）版本号改为动态获取 + 无版本号的静态回落，不再残留旧版 `0.8.13 / versionCode 125`。
