# CarLife 无线卡顿/花屏优化 + DPcar 卡片化 UI 改版规划（v2 · 实测修订版）

> 2027-01-01 修订。纠正 v1 的两处误判：① DPcar（github.com/nuking303/DPcar）是**抄 QPlay 的 fork**（作者 nuking303 定期 merge 上游 QPlay，提交记录写明「合并上游 QPlay 0.8.5 … 0.9.7–0.9.26」），不是 Andre Rinas 的上游项目；② 60fps 压力不能用「带宽大」一句话概括，已拆到具体硬指标与代码路径，并用编译实测验证了 UI 移植可行性。

---

## 1. 60 FPS 压力评估（结论先行）

**结论：60fps 不是「无线带宽扛不住」，而是在我们当前管道里「单帧时间预算、解码器宏块率、每帧 CPU/GC 开销」被放大了近一倍；官方车机版默认就是 30fps，且默认优先 5G。建议默认改 30fps + 5G 优先，同时修掉管道硬伤后再把 60fps 作为可选档开放。**

### 1.1 已实锤的官方参数（解析官方 `carlife+车机版4.0.apk` dex 字节码与 assets）

- **默认帧率 = 30**：`CarlifeVideoEncoderInfo.Builder.setFrameRate` 的值来自配置类字段 `Ld/b/a/a/q/e/a;->d`，默认构造调用处字节码为 `const/16 v2, 30` 后 `invoke-direct`。
- **官方分辨率预设档**：1920×1080、1280×720、1024×576、480p 等固定档（不是无条件吃满车机原生分辨率）。
- **官方无线默认配置**（`assets/bdcf`）：
  - `CONFIG_WIRLESS_FREQUENCY = 1` → **默认 5G**；
  - `CONFIG_WIRLESS_TYPE = 3`（热点与 Wi-Fi 直连都支持）；
  - `CONNECT_TYPE_ANDROID = 1`（Android 默认 AOA 有线）。

### 1.2 我们自己的现状（代码核实）

| 项 | 现状 | 与官方差 |
|---|---|---|
| 帧率 | `CarlifePlusLink.VIDEO_FPS = 60` 硬编码，2026-12-03（6f8dbb42）首次打通时写死，此后未针对硬件调过 | 官方 30，我们 60（帧率 2 倍） |
| 编码尺寸 | `SIZE_SCREEN`/`SIZE_UNSET` 走屏幕原生（兜底 1920×1080，上限 4096），且 0x18052 带 `DISABLE_RESOLUTION_OPTION=1` 不让 Car+ 压回 1920 | 官方有固定分辨率档 |
| 热点/直连频段 | `Settings.askFiveGhz` 默认 **false** → `SoftApBandPolicy` 只尝试 **2.4GHz** | 官方默认 5G |
| PTS 时间戳 | `H264Decoder.PTS_STEP_US = 33_333L`（按 30fps 步长写死） | 60fps 时喂给解码器的 PTS 按半速递增 |

### 1.3 60fps 的四层压力分析（哪些是真压力，哪些不是）

1. **无线带宽本身：5GHz 理想链路下不是瓶颈。**
   - 1080p60 H.264 码率约 8–20 Mbps；5GHz 802.11ac 单流 TCP 实测吞吐 150–400 Mbps。
   - 但在 **2.4GHz**（我们 `askFiveGhz=false` 的默认）下：蓝牙 + Wi-Fi 共用 2.4G 频段、热点与 P2P 共用射频，有效吞吐可能掉到几十 Mbps 且**突发抖动大**——IDR 帧或地图滑动时瞬时码率尖峰 40–60 Mbps 就能把缓冲顶满。
2. **解码器宏块速率（硬指标）：1080p60 越出 Level 4.1 上限。**
   - 1920×1080 = 8160 宏块/帧。
   - 30fps = 244,800 宏块/s ≈ **Level 4.1 上限（245,760）的 99.6%**（刚好卡在顶格）。
   - 60fps = 489,600 宏块/s，**超 L4.1 近一倍，需 L4.2（522,240）/L5.0**。
   - 我们实车已因宏块上限栽过跟头（commit 2040ad67：1920×1200 超 L4.1 上限导致 configure 过但不吐帧黑屏）。60fps 把解码器推到额定能力之外，稍有调度抖动就吞吐变慢。
3. **单帧阻塞预算 vs 帧间隔（最致命的丢帧机制，代码实锤）：**
   - `H264Decoder.submit()` 拿不到输入缓冲时：`dequeueInputBuffer(8ms)` + 重试 `INPUT_RETRIES=2` 次（每次 8ms）→ 最坏阻塞 **24ms**，随后 `dropToKey()` **清空整个队列、关闸等下一个 IDR**。
   - IDR 间隔实测最长约 **11 秒**（`VIDEO_STALL_MS=20000` 注释）→ 一次阻塞触发就是最长 11 秒的「卡死感」。
   - 60fps 帧间隔 **16.7ms**：24ms 阻塞 = 1.44 个帧周期，队列净增；队列上限 `MAX_QUEUE=24` 在 60fps 下只对应 **400ms** 数据，稍遇突发就触发 `Backlog full` 丢整段 GOP。
   - 30fps 帧间隔 **33.3ms**：24ms 仍在 1 帧周期内，解码器下一轮能追回来，不易触发丢 GOP。
4. **AES 解密 CPU 与 GC 浪费（60fps 下翻倍）：**
   - `decryptVideo`（CarlifePlusLink.kt:1709）：已确认加密（`videoCrypto==1`）后，对**不以起始码开头的中间分片**（占流量大头），`isAnnexB(a)` 为 false → 又调 `Aes.decryptRaw` **完整解密第二次**，两次都不以起始码开头后才返回第一次结果 → **每个中间块解了两遍 AES**。
   - `Aes.decrypt` / `decryptRaw`：每次调用都 `Cipher.getInstance` + `new SecretKeySpec` + `init`，JCE 实例化与密钥展开开销每次约 0.5–2ms（低端 Cortex-A53 更高），外加每块新分配 ByteArray。60fps 下分片速率翻倍 → 读线程 CPU/GC 周期性停顿 → TCP 数据成批到达 → 加剧突发。

### 1.4 卡顿与「方块」的关系链

- **丢帧/卡一下**：队列积压 → `Backlog full` / 输入缓冲 24ms 拿不到 → 丢整段 GOP → 等 IDR（最长 11s 冻屏）。
- **方块（花屏）= 参考链断裂**：
  1. `decryptVideo` 解密失败时返回 `null`，调用方把**密文原样传给解码器**（产出垃圾 NAL，污染参考链，花屏到下一个 IDR）；
  2. 看门狗 `STALL_MS=1500ms` 重建解码器（重放旧 IDR + 新 P 帧混喂）；
  3. 60fps 高负载放大了前两者的触发频率。

### 1.5 A 线行动清单（修订后按优先级）

| 优先级 | 动作 | 说明 |
|---|---|---|
| P0-1 | **CarLife 帧率做成设置项（30 / 60，默认 30）** | 0x18007 field 3 与 0x18052 后用可配值替代 `VIDEO_FPS` 常量；UI 放首页 CarLife 画面卡 |
| P0-2 | **无线优先 5G**：CarLife 走热点/直连场景把 `askFiveGhz` 默认对齐或提供「CarLife 5G 优先」默认开启 | 对齐官方 `CONFIG_WIRLESS_FREQUENCY=1`；注意热点与 P2P 抢射频提示照旧 |
| P0-3 | **AES 解密硬化**：① `Aes` 用 `ThreadLocal<Cipher>` 复用实例；② `videoCrypto==1` 固定 padding 单次解密（不再每块双解）；③ 解密失败的分片**丢弃并关闸等 IDR**，绝不把密文喂解码器 | 同时降低 CPU 开销和「方块」概率 |
| P0-4 | **PTS 步长按协商 fps 计算**（60→16667us，30→33333us） | 消除半速时间轴隐患 |
| P1-1 | **输入缓冲阻塞预算按帧周期缩放**：重试总预算不超过帧间隔（60fps 下压到 ≤12ms 或先 drain 再取），并区分「解码器仍在吐帧（输出计数在涨）」与「真卡死」——只有输出完全停滞才 `dropToKey` | 切断「短暂忙 → 丢整段 GOP → 冻 11 秒」链条 |
| P1-2 | **投屏页实时诊断行**：`in/fed/shown fps`、码率 Mbps、queue、dropped、resyncs 直接显示在调试/信息面板；日志导出带上最近 2000 行 CarOne | 用数据验证 30/60 在实车上的真实表现，不靠猜 |
| P1-3 | 分辨率预设档（原生 / 1080p / 720p）明确化，避免高分辨率屏幕无条件按原生推流 | 控制宏块率 |

---

## 2. 改 DPcar 的 UI：可行性评估（已编译实测）

### 2.1 结论

**可以直接移植，冲突极小，已在独立 worktree 实测编译通过（`:app:assembleGithubDebug --offline` BUILD SUCCESSFUL）。**
我们目前的 0.9.49 功能代码可以完整保留，把 DPcar 当「纯 UI 层供应商」一次性把它的 UI 合过来，而不是反过来把我们的功能往它的代码里搬（避免今后它每次 merge 我们都重搬）。

### 2.2 为什么冲突这么小（逐文件 diff 核实）

以 DPcar 最后一次合并的上游基线 `QPlay v0.9.26` 为基准比较：

- **布局文件**：DPcar 改了 42 个 `res/layout/*.xml`，我们 `0.9.26 → 0.9.49` **在这 42 个文件上改动数为 0** → 直接整文件覆盖即可。
- **资源总体**：DPcar 改动 157 个 res 文件（含新增 39 个 drawable、删 12 个），与我们改动的重叠只有 `values/strings.xml` 和 `values-zh-rCN/strings.xml`（且 3 方合并各只有 1 处致谢/捐助段冲突，保留我们版本即可）。
- **Kotlin**：DPcar 实质改动的 kt 只有：
  - 新增 `SettingsFragment.kt`（3629 行，左分类导航 + 基本/高级两级设置页，**无硬编码 hex 颜色**）；
  - 重写/改 `HomeFragment.kt`（+231/-255）、`AboutFragment.kt`、`SettingsActivity.kt`（起始页指向 `settingsFragment`）、`DriveSettingsFragment.kt`、`DeviceInfoFragment.kt`、`AudioChannelSettingsFragment.kt`、`SettingsAdapter.kt`；
  - 其余（`UpdateSource` 等）只是换成它自己的 GitHub 更新源，**不拿，保留我们的更新链（含 Gitee）**。
- **三方合并（ours=HEAD, base=v0.9.26, theirs=DPcar）实测结果**：
  - `MainActivity.kt`、`SettingsActivity.kt`、`nav_graph.xml`、`styles.xml`、`AudioChannelSettingsFragment.kt`、`SettingsAdapter.kt`、`DriveSettingsFragment.kt`、`DeviceInfoFragment.kt` → **0 冲突自动合入**；
  - `HomeFragment.kt` → 仅 1 处冲突，且只是 `setupDebugFullLog` 上方一段 KDoc 注释（保留双方即可）；
  - `AboutFragment.kt` → 代码 0 冲突自动合入，但需手动把它里面的 `REPO_URL` 指回 `deku772/QPlay`（脚本已验证改回）；
  - `strings.xml` → 各 1 处冲突（`about_thanks_body`/捐助段），保留我们的捐助名单与致谢；同时把合并进来的 `DPcar` 字样替换回 `QPlay`、并补回 DPcar 删掉的 `update_qr_gitee_label` / `update_qr_gitee_url`（因为 `dialog_update_qr.xml` 我们保留自己的）。

### 2.3 暗黑蓝主题落地（几乎零成本）

- DPcar 的新布局与 `SettingsFragment` **全部走 `da_*` 换肤令牌**（`fragment_home.xml` 101 处 `da_*` 引用、0 个硬编码 hex；`SettingsFragment.kt` 0 处 `Color.parseColor`，只用 `R.color.da_*`）。
- `values-night/diauto.xml` 本来就是从我们 QPlay 复制去的深色板（`#0C111B` 背景、`#151E2C` 卡片、蓝 accent）——我们保留自己的 `diauto.xml` / `values-night/diauto.xml`（只补 DPcar 新增的 27 个键值），**合过来直接就是我们现在的深色蓝风格**。
- 默认深色：QPlay 已有 `AppThemeManager`（夜间位由 `AppCompatDelegate.setDefaultNightMode` 控制，无信号源时 `NightSource.fallbackNight()` 默认回退深色）。要默认深色只需把深色设置默认项设为「深色」（或车灯/时段逻辑默认深色），不用改 DPcar 布局。

### 2.4 实测过程与遗留风险

实测方法（未碰主工作区、未改版本号）：
- worktree 路径：`C:\Users\Administrator\AppData\Local\Temp\qplay-dpcar-test`（HEAD = 0.9.49）。
- 已产出可安装的测试包：`...\qplay-dpcar-test\source\app\build\outputs\apk\github\debug\QPlay-0.9.49-debug.apk`（包名 `com.qplay.app.debug`）。
- **未装机**：车机上目前装的是正式包，装 debug 需先卸载正式包（会丢车机设置），用户未要求实测装机前不擅自卸装。

编译验证暴露并已解决的 3 个适配点（正式移植照此清单做即可）：
1. `DriveSettingsFragment.kt`（toolbar→`drive_back` id、去掉 `da_keymap`）与 `DeviceInfoFragment.kt`（去掉 `CarLinkSupportNotice` 调用）必须跟新布局一起 3 方合入，只拷 XML 会找不到 id。
2. `dialog_update_qr.xml` 保留我们自己的（不拿 DPcar 去掉 Gitee 的版本），并保留 `update_qr_gitee_*` 字符串。
3. `AboutFragment.kt` 合并后要改回我们的 `REPO_URL`（`https://github.com/deku772/QPlay`）并核对 `MIRROR_URL`（Gitee 镜像逻辑），保留 inline 模式支持。

剩余需上车验证的运行时项（编译期验证不了）：
- 首页四张模式卡点击切换、投屏页拉起/返回、竖屏单列下每个 Tab（CarLink/CarLife/HiCar/CarPlay）的按钮位置与跳转；
- 设置页新左栏跳转的目标页（如 Keymap、AudioChannel、DarkMode）在从 `SettingsActivity` 还是内嵌方式打开时都能正常返回；
- 我们 0.9.27 之后新增的设置项在 DPcar `SettingsFragment`（按 0.9.26 写的）里是否漏入口（例如新增的 2.5K 移除、HiCar 5.0 适配、日志采集开关等），漏的在 `SettingsFragment` 对应分类里补条目即可。

### 2.5 后续维护策略（防止「他抄我们、我们每次重搬 UI」变成循环负担）

- 我们**保留单一主线 `deku772/QPlay`**，UI 层文件（首页布局、`SettingsFragment`、样式 token）一旦移植进来就是我们自己的代码，后续正常在 QPlay 上改，**不需要每次跟着 DPcar 更新**。
- DPcar 那边仍是「定期 merge 我们的上游」；我们偶尔查它有新组件（如新卡片样式）时可按同样方式 cherry-pick 增量，不存在依赖或逆向兼容问题。
