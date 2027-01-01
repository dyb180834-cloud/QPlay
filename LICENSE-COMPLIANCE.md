# 开源协议与衍生作品政策 / License & Derivative-Works Policy

QPlay 以 **AGPL-3.0** 发布（[LICENSE](LICENSE)）。任何基于本仓库的二次开发都必须遵守本协议，
包括但不限于：

## 对衍生作品的要求（AGPL-3.0 第 5、13 条）

1. **保持协议**：衍生版本必须继续以 AGPL-3.0（或兼容协议）发布，不得改为闭源、专有协议或
   「源码不公开」的名义分发。
2. **保留署名**：衍生作品的关于页、README、启动页或同等显著位置必须：
   - 标注「基于 QPlay（deku772/QPlay）二次开发」；
   - 标注上游项目 **Headunit Revived（andrerinas）** 及其协议栈来源；
   - 保留本仓库 LICENSE 全文或显著指向本协议的链接。
3. **源码可得**：通过网络提供本程序（含修改版）下载的，必须同时向所有使用者提供完整对应源码
   （AGPL-3.0 第 13 条）——「换皮闭源」同时违反第 5 条与第 13 条。
4. **修改声明**：对协议栈、ICCOA/CarLife/HiCar/CarPlay 链路逻辑的修改建议以变更说明形式记录，
   便于社区审计。

## 对违规行为的处置

对改名换皮、去署名、闭源分发的衍生项目，我们将按以下顺序处理：

1. 在其仓库/README 友善指出协议要求，限期整改（补协议、补署名、补源码）；
2. 逾期不整改的，向 GitHub 提交 DMCA / 侵权投诉（本仓库为权利方），要求下架违规仓库或
   历史 release 产物；
3. 违规 APK 若上架应用商店（华为/小米/OPPO/vivo 应用商店、酷安等），同时向商店提交
   侵权投诉（附本政策文档与 LICENSE 副本）。

AI 参与开发不改变上述义务——协议约束的是分发行为，不是开发工具。

## 合规的二次开发长什么样

- 改个名字、加个皮肤只要：协议在、署名在、源码在，三样齐就是合规的衍生作品，欢迎 PR；
- 想闭源商业化：请先与本仓库权利方联系授权，不要直接 fork 闭源。

English summary: QPlay is AGPL-3.0. Derivatives must keep the license, keep attribution (QPlay + upstream Headunit Revived), and provide corresponding source code to all users. Closed-source rebrands ("换皮") violate Sections 5 and 13 and will be handled with friendly notice first, then GitHub DMCA takedowns and app-store complaints. AI involvement does not change these obligations.

> AI生成

## 第三方组件许可说明

- **SpeexDSP**（内置通话软件 AEC 使用）：采用 **BSD-3-Clause** 许可证，版权所有 Xiph.org Foundation / Jean-Marc Valin 等；与 AGPL-3.0 兼容。完整许可证文本见 `source/app/src/main/cpp/speexdsp/COPYING`。
- **JNI 桥接代码**（`source/app/src/main/cpp/qplay_aec_jni.c`）由 QPlay 项目原创编写，与 QPlay 其余部分同为 AGPL-3.0。
