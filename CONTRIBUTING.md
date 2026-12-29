# 参与 QPlay

感谢你愿意为 QPlay 贡献代码、适配记录或实车日志。QPlay 以 **AGPL-3.0** 发布，目标是把手机原生车联安静可靠地接到 Android 车机上。

## 先读这些

- [README.md](README.md)（项目定位、快速开始、常见问题）
- [LICENSE-COMPLIANCE.md](LICENSE-COMPLIANCE.md)（衍生作品与署名要求）
- [HANDOFF.md](HANDOFF.md)（项目背景与历史交接）
- [source/CHANGELOG-zh.md](source/CHANGELOG-zh.md)（逐版完整变更，CI 直接取顶部条目作 Release notes）
- [docs/发版流程.md](docs/发版流程.md)（打 tag → GitHub Actions 编译并挂 Release → Gitee 镜像）

## 仓库结构

| 路径 | 用途 |
|------|------|
| `source/` | Android 工程（Kotlin 为主，少量 Java / C）；`source/CHANGELOG-zh.md` 是逐版日志的事实来源 |
| `docs/` | 适配说明、协议调研、编译与发版约定 |
| `marketing/` | 展示图与发布文案；`marketing/images/qplay-home.png` 是 README 唯一的展示图 |
| `tools/` | 原生库体检、二维码解码、发布辅助脚本 |
| `decompiled-sdk/` | 车机 SDK 反编译参考（仅研究用，不参与编译） |
| `HANDOFF.md` | 历史交接与疑难结论 |

## 构建与自检

需要 JDK 21 与 Android SDK：

```bash
cd source
./gradlew assembleGithubDebug        # 调试包（可与正式包共存）
./gradlew testGithubDebugUnitTest    # 单元测试
./gradlew assembleGithubRelease      # 签名发布包
python ../tools/check_native_libs.py # 原生库 ELF 体检
```

发布包在注入 ICCOA SDK dex 并重签后生成于 `source/app/build/outputs/apk/github/release/`。改动涉及 `.so` 时务必跑 ELF 体检：4.4 / 5.1 的 bionic 对 SysV `DT_HASH` 与段对齐比高版本严格得多，历史上两次「打不开」都出在这里。

## 代码约定

- 优先 Kotlin；修改 Java / JNI 时保留 32 位与 API 19+ 兼容分支，不直接引用高版本 API 而不做回退。
- 车机碎片化严重：新增能力先过设备 profile（`source/app/src/main/java/com/qplay/app/DeviceProfile.kt`），用户显式设置优先于 profile 默认，profile 默认优先于通用默认。
- 诊断日志要可定位但不刷屏：周期性状态行保留为时间线证据，高频重复行按模板聚合；凭据（热点名/密码、MAC、IP）不进报表。
- 提交信息用 `feat:` / `fix:` / `chore:` / `docs:` 等前缀，一件事一个提交；发版相关的改动集中在 `source/CHANGELOG-zh.md`。

## 反馈问题与实车适配

提 Issue 前请先收集：

1. 车机「设备信息和日志」页 →「复制全部」（纯文本，已脱敏，不含热点密码与凭据）；
2. 若二维码可用，用离线日志二维码导出（页面扫码即可还原日志全文，不需要手机连车机网络）；
3. 写清机型 / Android 版本 / ABI / 使用哪条链路 / 无线还是 USB / 问题发生时间 / 是否 USB 有线可正常投屏。

新车型适配、协议分析与实测记录放 `docs/`，欢迎按实测状态标注「实车验证 / 实车出画 / 实验档」，不要把未实车验证的机型写成稳定可用。

## README 维护约定

**README.md 与 README.en.md 仅作对外展示：功能状态有重大变化（如某条链路打通/实车验收）或需要替换展示截图时同步更新。**

- 日常发版、改默认配置、小改动不要动 README；版本号以 GitHub Releases 与应用内「关于」页为准，逐版变更写进 `source/CHANGELOG-zh.md`。
- 链路状态、连接前提等对外描述变化时（2026-12-29 起，如 CarLife+ 无线打通）中英文 README 与项目首页 `index.html` / `en.html` 一并更新。
- 展示图固定为单张 `marketing/images/qplay-home.png`（非 debug 界面）；换图直接覆盖同名文件。
- 顶部锚点导航、快速开始表、常见问题、文档入口为一次写好的常青内容，避免写入会随版本过期的具体版本号。

## 许可

提交即视为同意以 **AGPL-3.0** 授权你的贡献；基于本仓库的二次开发须保持协议、保留署名并向使用者提供完整源码，详见 [LICENSE-COMPLIANCE.md](LICENSE-COMPLIANCE.md)。
