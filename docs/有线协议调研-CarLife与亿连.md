# CarLife 与亿连（CarbitLink）有线投屏调研

> 调研日期：2026-12-17  
> 范围：只评估 **USB 有线接收端**，目标是给 QPlay 启动页增加或恢复一个独立协议 Tab。无线唤醒、热点与 Wi-Fi Direct 不在本轮实现范围内。

## 一、结论

| 方向 | QPlay 现状 | 最值得复用的实现 | 建议 |
| --- | --- | --- | --- |
| **CarLife 有线** | 代码、AOA 泵、CarLife+ 协议栈都在，入口只是隐藏；已有出画面记录，音频未闭环/未验收 | QPlay 自己的有线代码 + `carone 1.0.0` 新版音频栈 + 百度旧版 SDK 的 AOA 泵 | **P0：恢复成本最低，先在 debug 版重新验证** |
| **亿连有线** | QPlay 当前没有 | `HSD-HeadUnit-Emulator` 的 Apache-2.0 Python 接收端实现 | **P1：战略价值最高，但先验证 OPPO Car+ 原车能否把它当亿连，再评估自研音频** |

两个判断：

1. **CarLife 不是从零重做。** QPlay 已有完整模块，而且中间层明显来自 `taksssss/carone`。CarOne 后来的 1.0.0 版本音频代码比 QPlay 现有副本大很多、还增加了重采样/混音/路由/探针等模块，应优先评估回移，而不是重写协议。
2. **亿连值得新增，但不要先写 UI。** 开源世界已有经过真车验证的亿连车机接收端协议参考，端口、握手、视频拉取、触控格式都能看到；最大未知数是 **OPPO Car+ 手机端是否愿意与 QPlay 这个接收端完成亿连有线握手**，以及 **音频是否只能走蓝牙**。

---

## 二、名称与角色

### 2.1 亿连 = CarbitLink / EasyConnection / EasyConn

武汉卡比特信息有限公司的 **亿连手机汽车互联**，英文材料使用 **CarbitLink / EasyConn**。官网说明其第六代互联技术支持无感连接和 USB 数据线，车机平台覆盖 Android/Linux/QNX/WinCE，并以 SDK/APP 形式向车厂交付。官网没有公开车机端 SDK 源码。

OPPO/一加/真我官方支持页在「车机投屏（Car+ 车联）」中写明的有线连接类型是：**亿连、ICCOA、百度 CarLife**。因此存在一种高价值可能：

> QPlay 若实现亿连线车机接收端，OPPO Car+ 有线可能直接选择它，无需手机另装 App。

注意这是**有官方文档依据的待验证机会**，不是已经证明 QPlay 能兼容某个具体手机/ROM。OPPO 是否接受第三方接收端、选择哪种有线协议，仍需实机判定。

### 2.2 CarLife 有两代协议，不能混为一谈

| 代际 | 代表实现 | 主要传输 | 与 QPlay 的关系 |
| --- | --- | --- | --- |
| 经典 CarLife 2.x（protobuf） | 百度 Apollo `CarLife-Android-Vehicle` | USB AOA、Wi-Fi；老 HU SDK | QPlay `com.baidu.carlifevehicle` 这套旧代码；保留作 AOA 泵/配件模式基础设施 |
| **CarLife+（消息号 `0x180xx`）** | OPPO Car+、小米 CarWith、vivo Jovi InCar、荣耀车联、官方 CarLife+ | 七条 TCP 通道；USB 时可经 AOA 泵桥到本机回环 | QPlay 现在投屏实际依赖的是这一套；`CarLifePlusBridge.kt` 明确写“切换到 carone 自研 CarLife+ 协议栈” |

QPlay 源码注释记录过：老 protobuf 协议连 7240 会收到 RST，界面全黑。因此恢复 CarLife 有线时，**不要退回经典 SDK 自己出画面**；应沿用当前 `USB AOA ↔ 本机端口泵 ↔ CarLifePlusBridge` 路线。

---

## 三、CarLife 有线：QPlay 已有资产

### 3.1 现在的状态

- 首页仍有 `mode_carlife` 按钮，但 `visibility="gone"`；布局注释说明“无线要手机手点、USB 有线声音未解决，先隐藏，代码与布局保留”。
- `docs/CarLife连接说明.md` 记录的也是历史状态：USB 能建会话、能出画面，但音频回传没有声音；入口在 0.5.4 下线。
- QPlay 最后有线修复集中在 0.6.x 早期（2026-12-04）：
  - CarLife+ 协议栈用到 USB AOA：泵把 bulk 数据映射到本机回环的 CarLife+ 端口组，并加 `+10000` 偏移避免与车机预装的其它 CarLife 车机端抢 7240 组端口；
  - Surface 先到、decoder 后建时的黑屏已修；
  - 恢复 `CONTENT_ENCRYPTION=1`，让有线与无线走同一套 RSA/AES 握手；
  - 端口占用给出诊断。
- 代码里已有 MEDIA/TTS/VR 三路 `AudioTrack`，不是“只计数不播放”的旧状态；但实车“有声/无声、音质、切歌后是否恢复”没有闭环验收，所以文档仍按下线处理。

### 3.2 协议要点

- **本地端口**：QPlay 侧 CarLife+ 车机连接本机 `7200/8200/9200/9201/9202/9300` 组；手机端对应监听 `7240/8240/9240/9241/9242/9340`；另有 DATA `9440`。
- **通道**：CMD 命令/心跳；VIDEO H.264（AES/ECB）；MEDIA 音乐 PCM；TTS 播报 PCM；VR 语音 PCM；TOUCH 触摸/按键；DATA 辅助数据。
- **握手**：RSA 交换 → AES/ECB → 加密后的命令与媒体帧。AOA 和 Wi-Fi 最终共用同一套 CarLife+ 会话逻辑。
- **AOA**：车机作 USB Host，把手机切到配件模式，再通过 bulk 泵对接回环 TCP。QPlay 的 `AOAHostSetup` / `AOAConnectManager` 已做这块。

### 3.3 可复用实现

| 项目 | 角色与能力 | 许可 | 对 QPlay 的价值 |
| --- | --- | --- | --- |
| QPlay 现有 CarLife 目录 | 车机接收端，AOA + CarLife+，三路音频、视频、触摸都在 | AGPL-3.0 | **主基线，不另起炉灶** |
| [`taksssss/carone` 1.0.0](https://github.com/taksssss/carone) | CarLife+ 车机接收端，当前用 TCP；没有 AOA 泵 | GPL-3.0 | **最高：QPlay 已借用它的协议文件；新版音频实现明显更完整** |
| [`674809/carlife`](https://github.com/674809/carlife)（Baidu CarLife-Android-Vehicle 镜像/分支） | 经典 CarLife HU SDK + C++ 库 | Apache-2.0 | 已有旧 SDK 的上游参考；不能直接解决 CarLife+ 媒体与新款手机兼容 |
| [`kuailezhiyuan/openlife-rs`](https://github.com/kuailezhiyuan/openlife-rs) | 独立 Rust CarLife 协议库，**手机端 MD**，TCP7 通道/AOA Linux；`openlife-hu` 仍预留 | GPL-3.0-or-later | 握手/认证/通道状态机、协议常量和测试参考；角色相反，不是即插即用接收端 |
| [`SadykovIV/Carlife_on_box`](https://github.com/SadykovIV/Carlife_on_box) / HSD HeadUnit Emulator | 安卓盒子作为 MD；HSD 另有 Python HU 实验环境 | Apache-2.0 | 协议样本、AOA/音频调试与测试方法参考，不是 Android HU 成品 |
| [`jjuugk/CarPToCarL`](https://github.com/jjuugk/CarPToCarL) | 手机端劫持 CarLife+ 引擎再转 CarPlay | MIT | 了解 CarLife+ 帧/通道的旁证；不是接收端，不能直接搬 |

### 3.4 一个必须处理的许可证与署名问题

对比本地快照后可确认：

- QPlay `carlife/` 下 `CarlifeChannel.kt`、`CarlifeFrame.kt`、`CarlifeTouch.kt`、`H264Sps.kt` 等文件，与 CarOne 同名文件做换行归一后只差极少数行；`Aes.kt` 也只差数行。
- `CarLifePlusBridge.kt` 注释直接写“把 carone 的三件套串起来”“切换到 carone 的自研 CarLife+ 协议栈”。
- CarOne 是 **GPL-3.0**，QPlay 是 **AGPL-3.0**。两者都属于 copyleft，存在兼容组合路径，但必须保留原作者版权、GPL 文本/许可声明与对应源码；QPlay 若发布含这些文件的新版，不能只在注释里写 carone。
- 这只是工程合规提醒，不是法律意见；正式恢复 CarLife Tab 前，应在 README/THIRD_PARTY 类文档中补齐 CarOne 来源与许可证，并保留 GPL 对应源码。

### 3.5 最省力恢复路线

1. **只对 debug 构建亮回 CarLife Tab**，不先发正式版。
2. 在现有有线路径上完整复测：USB 配件模式切换 → AOA 泵 → 握手 → H.264 → 触摸/返回键 → MEDIA/TTS/VR 三路音频 → 拔线/重插。
3. 若音频仍无声/异常，对照 CarOne 1.0.0 的音频实现做差异回移：
   - QPlay `CarlifeAudio.kt` 约 28KB；CarOne 1.0.0 约 78KB；
   - QPlay 没有 CarOne 新增的 `Resample.kt`、`NavMix.kt`、`PcmProbe.kt`、`AudioRouteGate.kt`、`AudioRouteHint.kt`、`AudioUsageGate.kt` 等；
   - CarOne CHANGELOG 列过的音频问题包括 44.1kHz 异常、音频卡顿/延迟、通话及切后台后无声，说明该部分迭代很多，优先回移而不是自行猜修。
4. 音频验收通过后再决定是否正式亮 Tab；UI 恢复本身几乎零成本，真正的工作量在音频和长期稳定性。

---

## 四、亿连（CarbitLink）有线：协议比想象清楚

### 4.1 找到的两类开源工作

1. **手机发送端为主**：`headlink`、`AA-Bridge`、`CarAALink`、`ibrahimdawood/carlink` 等。它们把手机画面/Android Auto 发送给原厂亿连车机。它们验证了协议端点和格式，但不是 QPlay 要的车机接收端。
2. **真正找到的车机接收端实现**：`SadykovIV/HSD-HeadUnit-Emulator` 0.7.1（2026-12-16）中的 `hu_lab/carbit_receiver.py`。它是目前找到的唯一直接实现 **亿连车机作 USB AOA/Wi-Fi 接收端** 的开源项目，Apache-2.0。

HSD 是 Python 3.13 + Qt/PySide6 桌面程序，不能直接作为 Android 库塞进 QPlay；但接收端状态机只有约 190 行 Python，可读性强，适合作为 Kotlin 移植蓝本。其 README 还备注：**CarbitLink 模式下 HSD 的音频走蓝牙或手机扬声器，没有在 USB 数据通道里收到音频。**

### 4.2 USB 有线链路（HSD 实现 + Headlink 观察）

关键点：**不是 CarLife 那种“配件模式直接给厂商私有 bulk 协议”，而是亿连在 AOA 配件 fd 上跑了一个极简 ADB 通道。**

1. 车机作为 USB Host，把手机切到 AOA 配件，声明身份：
   - manufacturer = `Carbit`
   - model = `CarbitDriverOversea`
   - version = `1.0`
2. 手机端亿连配件服务在 bulk 上运行极简 ADB daemon（Headlink 反编译称 `jadbd` / `libjadbd.so`；静态分析称无 `AUTH` 认证）。
3. 车机充当 ADB client：发送标准 ADB 握手（`CNXN`，`host::<uuid>`），手机回 `CNXN` 与 banner。
4. 车机通过 ADB 的 `OPEN "tcp:10921"` 等打开手机回环端口；HSD 依次打开控制/视频/媒体三个端口，并用 `OKAY/WRTE/CLSE` 传递数据。
5. 打开的三个 TCP 流：

| 端口 | 用途 |
| --- | --- |
| `10922` | PXC / ECP 会话状态通道，16 字节小端头（cmd、totalLength、cmd^length、保留）+ JSON |
| `10921` | 控制/请求通道（`REQ_SCREEN_EVENT` 等） |
| `10920` | 视频数据通道（拉取模型） |

6. HSD 的实现还做了一个拒绝条件：若手机回 `AUTH`，直接报“手机要求 CarbitLink 厂商授权”，不绕过。若具体 OPPO ROM 的亿连要求厂商签名/授权，这将是工程阻塞点，需要真机确认。

### 4.3 会话、视频与触控

根据 HSD `carbit_receiver.py` 的实际接收端实现：

- 控制通道先用 16 字节 ECP/PXC 小端头握手：`0x10000` 后，发 `0x10010`（JSON 中带车机 `HUID`），手机回含 `pubkey`、`encryptedHUID` 等；HSD 用手机 RSA 公钥验证 `encryptedHUID` 签名；之后 `0x70000000` 心跳。
- 视频为 **车机主动拉帧**：车机发 `media(0x72)`（`REQ_RV_DATA_NEXT`）；手机回 `u32 LE 长度 + 字节`；长度 0 表示暂时无帧；有帧为 H.264 Annex-B。Headlink 实测原版亿连车机为 1920×720、H.264 High、约 36fps、请求 4Mbps；HSD 默认拿配置格式 codec2，再逐帧拉取。
- 请求 `16`（`0x10`）带宽/高/fps/codec 协商；请求 `112`（`0x70`）启动；请求 `114`（`0x72`）拉下一帧；请求 `32`（`0x20`）打包触摸（`type,x,y,slot`，以及 padding 的 16 字节事件结构，具体布局见 HSD 源码）。
- Headlink 文档：视频通道是 H.264 Annex-B、SPS/PPS 单独在关键帧前发送；触摸为 `REQ_SCREEN_EVENT`，type 1=UP,2=DOWN,3=MOVE,4=KEY；HOME1042/MENU1043/BACK1044。

以上字段来自实测/反编译，不是厂商正式规范。Headlink 的协议文档明确把内容分为已确认/推断/假设，且说测试车只验证到 Jetour X70 Plus 2023 等少数车型。不同前装亿连版本可能有差异。

### 4.4 音频：目前最大的空白

- Headlink `docs/protocol/audio.md` 状态为 **no data**。
- HSD HeadUnit Emulator 0.7.1 的 `carbit_receiver.py` 没有音频通道处理；其说明明确写 CarbitLink 的音频在 HSD 中由蓝牙或手机扬声器输出。
- 因此，即使 USB 有线能复用，**“上车即用、声音也全进车机”目前没有开源实现可直接抄**。如果 OPPO Car+ 的亿连有线本来就通过 A2DP/蓝牙把声音送到车机，这可以接受为系统级音频方案，但必须实机验证自动连接、媒体/导航/电话三路音；如果必须走 USB 声道，这部分需要自行逆向，工作量最大。

### 4.5 亿连相关开源项目表

| 项目 | 角色 | 许可 | 可复用性 |
| --- | --- | --- | --- |
| [`SadykovIV/HSD-HeadUnit-Emulator`](https://github.com/SadykovIV/HSD-HeadUnit-Emulator) | **电脑作为 HU 接收端**，支持 CarbitLink USB AOA + Wi-Fi、视频、触控 | Apache-2.0 | **高。`hu_lab/carbit_receiver.py` 是直接协议蓝本**；但桌面 Python/Qt，不是 Android 成品，无数据通道音频 |
| [`headlink-app/headlink`](https://github.com/headlink-app/headlink) | 手机端发送端：开源手机 App 替代亿连手机端，面向原厂亿连 HU | Apache-2.0 | 文档强；`docs/protocol` 说明 USB/AOA+内置 ADB、端口、视频/触控；电话侧实现，不能反向当 HU；audio/messages 文档仍空 |
| [`alimorgaan/AA-Bridge`](https://github.com/alimorgaan/AA-Bridge) / [`JObersi10/CarAALink`](https://github.com/JObersi10/CarAALink) | 手机端把 Android Auto/桌面发送到亿连车机；CarAALink 自称兼容手机屏幕镜像 | GPL-3.0 | 只能参考亿连发送端行为；角色相反，不建议作为 QPlay 接收端基座 |
| [`ibrahimdawood/carlink`](https://github.com/ibrahimdawood/carlink) | 手机端 Android Auto → CarbitLink/QDLink/亿连 | GPL-3.0 | 同上，可作兼容车型列表和协议旁证 |
| [`openlife-rs`](https://github.com/kuailezhiyuan/openlife-rs) | CarLife Rust 参考，与亿连无关 | GPL-3.0-or-later | 不能用于亿连 |

---

## 五、建议的下一阶段

### 阶段 A：CarLife 有线（先做，低成本）

1. 加 debug 开关点亮 CarLife Tab。
2. 用当前 OPPO/小米/官方 CarLife+ 手机之一复测有线全链路；先确认当前代码到底缺哪路音频，避免照着过期文档修错。
3. 若音频异常，按 CarOne 1.0.0 的音频模块逐项对照回移。
4. 真实验收：画面、触摸、返回键、媒体音频、导航播报、语音、后台/切歌、自动重连、拔线换 CarLink 的 AOA 残留。
5. 把 CarOne 的署名与 GPL 来源补进项目第三方声明后再发正式版。

### 阶段 B：亿连有线（有战略价值，先做协议验证）

1. **不要先改 QPlay UI。** 先用 HSD HeadUnit Emulator 在上位机/USB 上验证目标 OPPO 手机 Car+ 有线是否识别 CarbitLink 配件并建立会话。若 OPPO Car+ 不接第三方亿连接收端，整个方向只能面向装有官方亿连 App 的手机，价值下降。
2. 若握手成功，再在 QPlay 里做最小 Kotlin PoC：
   - 新增独立协议模式（不破坏 CarLink/CarPlay/HiCar 三 Tab 与独占仲裁）；
   - AOA 主机声明 Carbit 身份；
   - 复用/抽取现有 AOA bulk 读写做最小 ADB client；
   - 控制10922 PXC 握手 → 10920 视频拉帧 → H.264 解码上屏；
   - 发送触摸与 HOME/BACK/MENU。
3. 最后攻音频：先测系统蓝牙 A2DP 是否足够，再决定是否逆向 USB 音频；音频不通过不亮正式 Tab。

### 不优先的方向

- 亿连 Wi‑Fi、CarLife 无线：与 QPlay“有线优先、免热点、免网络、免车机流量”的理念不符，也已有多次无线唤醒踩坑。
- 把 Python/PySide6 HSD 打包进车机：体积、Python 运行时、minSdk、触摸/Surface/音频集成都不符合单 APK 精简目标。只移植协议状态机。

---

## 六、主要来源

### 官方与产品资料

- 亿连官网产品/国际版方案：<http://m.carbit.cn/solution_international>（第六代互联、USB 数据线、Android/Linux/QNX/WinCE 车机、SDK/APP 交付）
- 真我/OPPO 官方支持《车机投屏（Car+ 车联）的设置方法》：<https://www.realme.com/cn/support/kw/doc/2120138>（有线连接：亿连、ICCOA、百度 Carlife）
- Headlink CarbitLink/EasyConn 协议文档：<https://github.com/headlink-app/headlink/tree/main/docs/protocol>
- HSD HeadUnit Emulator 接收端文档（俄文）：<https://github.com/SadykovIV/HSD-HeadUnit-Emulator/blob/main/docs/PROJECTION_RECEIVERS.md>
- HSD CarbitLink 接收端源码：<https://github.com/SadykovIV/HSD-HeadUnit-Emulator/blob/main/hu_lab/carbit_receiver.py>
- HSD README（CarbitLink 音频走蓝牙/手机扬声器说明）：<https://github.com/SadykovIV/HSD-HeadUnit-Emulator>

### 可复用工程

- CarOne（GPL-3.0，v1.0.0）：<https://github.com/taksssss/carone>
- openlife-rs（GPL-3.0-or-later，CarLife 协议研究）：<https://github.com/kuailezhiyuan/openlife-rs>
- Baidu CarLife Android Vehicle 开源镜像（Apache-2.0）：<https://github.com/674809/carlife>
- HSD / Carlife_on_box（Apache-2.0）：<https://github.com/SadykovIV/Carlife_on_box>
- AA-Bridge（GPL-3.0）：<https://github.com/alimorgaan/AA-Bridge>、CarAALink（GPL-3.0）：<https://github.com/JObersi10/CarAALink>
- CarPToCarL（MIT）：<https://github.com/jjuugk/CarPToCarL>

### QPlay 内证

- CarLife UI 隐藏与下线原因：`source/app/src/main/res/layout/fragment_home.xml`、`docs/CarLife连接说明.md`
- CarLife+ 桥接：`source/app/src/main/java/com/andrerinas/openheadunit/carlife/CarLifePlusBridge.kt`
- AOA 到本机端口泵：`source/app/src/main/java/com/andrerinas/openheadunit/carlife/CarLifeManager.kt`、`com/baidu/carlifevehicle/connect/AOAHostSetup.java`
- 较新的音频参考：`taksssss/carone` 快照（2026-11-29 HEAD `cbf7150`，v1.0.0）的 `CarlifeAudio.kt` 及音频辅助模块

