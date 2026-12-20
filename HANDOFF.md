# QPlay 项目交接文档（给接手的 AI）

## 2026-12-18（晚间）最新交接：方控全链路打通，蓝牙 + 互联双通道已实车验收

> 当前 HEAD：`22eaf63`（v0.8.4 tag，已发版）；车机实测 IP `10.208.98.197:5555`（MENGBO S56_HQX 奇瑞，msmnile_gvmq，连不上先问用户）。手机：一加 15 / OPPO Car+ 车联。**本节取代本日午后旧的方控章节（其"手机侧根因"结论已过时）。**

### 最终结论（用户已实车确认：蓝牙与互联通道方控均正常）

**链路**：方向盘 → CAN 信号 551 → `CheryCanKeyBridge`（微车流 ROM 唯一真通道；`HardKeyServiceImpl` 在系统层直接消费 CAN 键，Android 输入/MediaSession 收不到）→ `CommManager.sendKey` → `CarLifePlusBridge.sendHardKey` → 0x68008 发手机。canKey 映射：163→上一首、165→下一首、28→播放暂停；114/115 未映射丢弃、33=空调开关刻意不转发。

**播放/暂停的三个被否决方案（别再试）**：
1. **0x18028 模块控制**（module=3 + IDLE/RUNNING）：前两次生效，第三次起手机端自动恢复音乐模块（0x10026 上报 3=0→3=1 每 ~100ms 振荡），净效果失效。另：我们的 0x10026 补偿逻辑 `askMdModulesOn()` 也会撤销暂停（已改为排除模块 3）。
2. **85（KEYCODE_MEDIA_PLAY_PAUSE）透传**：手机端完全不处理（它是 Android 键值，不在 `CommonParams` 244-275 协议码表里），只会白耗重发窗口。
3. **盲目交替 0x20/0x1F**（旧版）：0x20 偶发被丢后本地状态翻错 → 发反方向指令 → "暂停要按 3 次"。

**最终方案（`CarLifePlusBridge.kt`）**：键码 85/79 一律按 `CarlifePlusLink.musicRunning`（0x10026 模块 3 上报的真值，忠实反映手机播放/暂停）选方向置位键 0x1F=播放 / 0x20=暂停；无上报才退回本地记忆。300ms 未确认即同键幂等重发（最多 3 发，300/650/650ms），置位语义多打不打反。实测手机对置位键 5~10ms 即回报生效，即按即切。

**切歌**：87→0x10（SEEK_ADD 下一曲）、88→0xF（SEEK_SUB 上一曲），实车验证稳定。SELECTOR_NEXT/PREVIOUS(6/7) 实测是焦点导航不是切歌，MEDIA(9) 是进入键——都别用。

**其他关键修复（均实车验证）**：
- CAN 抖动：同一按压抖出多对 down/up，`CheryCanKeyBridge` 加 600ms 消抖（`CAN_KEY_DEBOUNCE_MS`）。
- CAN listener 重复投递：CAN 服务侧保留旧 listener 强引用，反复解绑/重绑后一次按键多线程双投递；已改进程内只绑一次不再解绑，设置开关改在接收处把关。
- CarLife+ "1 分钟断开"：车机 `init.ADP_MENGBO.rc` 周期重启内置 SD 读卡器（067b:2731），系统级 `USB_DEVICE_DETACHED` 被误当手机拔线；`AOAAccessoryReceiver.java` + `CarLifeProjectionActivity.kt` 两处加 AOA 过滤（只认 18d1:2d0x），读卡器重启无感、真拔线 4 秒内自动重连。
- 有线插线自动连接、拔线自动断开回首页（c3c92b4 已推，本轮延续）。
- 蓝牙通道：微车流 AVRCP 自带处理，QPlay 无需介入（测蓝牙方控前须退出投屏页，放行位 `setting_global_fullscreen_tencentiot` 已授 WRITE_SECURE_SETTINGS，投屏页可见期间置 1）。

### 已知遗留

- CarLife+ 投屏页"不拔线重开要点两三次才成功"（旧会话状态残留）：未修。
- 车机 Android 9 H.264 解码器 fallback：待修。
- 蓝牙通道播放暂停是本地交替逻辑（无 0x10026 反馈），可用但方向判断弱于互联通道；如需改进可复用 MediaSession PlaybackState。

### 本地未提交改动（全部未 commit/push，用户未要求提交）

| 文件 | 内容 |
|---|---|
| `CarLifePlusBridge.kt` | 0x68008 协议码映射（toCarLifeKeyCode）、播放暂停置位键方案（真值跟踪 + 幂等重发）、MediaSession setActive、AOA 拔线过滤联动 |
| `CarlifePlusLink.kt` | `musicRunning`/`onMusicStateChange`（0x10026 模块 3 真值）、补偿逻辑排除模块 3、`sendModuleControl` 保留备查 |
| `CheryCanKeyBridge.kt` | CAN 600ms 消抖、进程内单次绑定、refresh() 兼容 CarLife+ 会话、设置开关接收处把关 |
| `CommManager.kt` | CarLife 分支接 KeyDebouncePolicy 去重、只在按下时发 |
| `CarLifeProjectionActivity.kt` | USB 拔线 AOA 过滤、MediaSession、dispatchKeyEvent 转发、放行位联动 |
| `AOAAccessoryReceiver.java` | AOA 设备过滤 + `isAoaAccessory` |
| `IcocaBridge.kt` / `IccoaManager.java` | SDK 释放后完整 start() 重建（修切画质后"连接服务尚未就绪只能杀进程"） |
| `ApReuseMaintenance.kt` / `ApServiceInjector.kt` | 调试键 `ap_channel_override` + 补偿窗口脱敏诊断日志 |
| `README.md` / `README.en.md` / 两份 strings.xml | 深蓝捐助 4 处 + 本轮 CarLife 状态/特性/路线图更新（strings 仅捐助） |
| 未跟踪 | `docs/有线协议调研-CarLife与亿连.md`、`.temp/`（不提交） |

### 下一步建议

1. 用户认可后 commit/push 这批改动，打 v0.8.5 tag 发版（CI 打 tag 触发，本机无 gh 用公开 API 查状态；v0.8.4 教训：先建 Release 再等 upload 步骤）。
2. 手头遗留见"已知遗留"。

---

## 2026-12-18 最新交接：CarLife 有线入口与公共 USB 状态机


> 当前基线：`d709b25`，应用版本 `0.8.3 / 114`。本次为测试与 CI 交接，不创建发版标签，不覆盖既有 Release。

- 启动页固定为 **CarLink / CarLife / HiCar / CarPlay**；CarLife 仅开放 USB AOA 有线，投屏页不再读取 CarLink 的全局通道偏好。
- 双机环境：Redmi K20 Pro 作为车机端，一加 15 / OPPO Car+ 作为发送端。Redmi 已实际进入 USB Host/Source，OPPO 能进入 AOA；普通双头 Type-C 的主从角色由设备协商，不能代替正式车机 Host 口验收。
- 已证实的问题：后台 `UsbPlugMonitor` 绕过自动拉起开关主动请求权限；CarLink 在非 CarLink Tab 也会被插拔唤醒；权限授予前 SDK 读序列号会触发 `SecurityException` 并退出；CarLife 拔线后残留 `isConnecting`，后续扫描不再切换 AOA。
- 已修：自动拉起关闭后后台不拉起、不主动弹权限框；忽略列表同时拦弹窗和重连；CarLink 只在自己的有线 Tab 恢复且授权后再扫描；CarLife 拔线清理连接/进度/身份/计数，每次插入只请求一次权限，断开逐项释放资源。
- 真机已验证：Redmi 上关闭「USB 插线自动拉起」后插线不再弹权限框。CarLink 的 AOA 身份写入与 START_ACCESSORY 已成功；CarLife+ 认证、加密和视频格式协商已成功。
- 尚未通过：CarLink 有线完整首帧；CarLife 当前版本首帧、音频、触控、拔插恢复和正式车型兼容性。不要把历史出画面记录当作本次验收通过。
- 本地验证：`assembleGithubDebug`、`testGithubDebugUnitTest`、资源解析与 APK 完整性均通过。测试 APK 已覆盖安装到 Redmi，包名 `com.qplay.app.debug`，未自动启动。
- 明天顺序：先 CarLink 有线基线 → 自动拉起关闭的后台无弹窗回归 → 主动连接时授权与恢复 → CarLife 冷插/拔插 → 首帧/触控/媒体/导航/语音 → 协议互切和资源释放。详见 `docs/CarLife连接说明.md`。
- 远端 CI：`.github/workflows/variants.yml` 增加 master 分支编译构件；只有 tag 或手动发版流程才能上传 Release，普通 master 推送不得改发布资产。

---

> 导出时间：2026-12-10　|　当前 HEAD：`507066b`（docs: 通用 issue 模板；0.6.7/89 已发版）　|　工作区干净（HANDOFF.md 本身未跟踪）
> 本文整合自 `.workbuddy/memory/`（2026-12-07 ~ 12-10 日志 + MEMORY.md）。读完即可接手。

---

## 1. 项目概况

QPlay = 车机投屏 App，fork 自 OpenHeadunit，支持四种协议：
- **CarLink / ICCOA**：主通道，SDK 在 `third_party` / `source/app/src/main/java/com/qplay/app/IccoaManager.java`
- **HiCar / OpenHC**：`source/app/src/main/java/com/qplay/hicar/`，wireless 与 wired 两套控制器
- **CarPlay / CarLife**：复用 ICCOA 链路
- 目标车机：多为 Android 6~9 精简 ROM（丰田凯美瑞 21 款 A 导航、MENGBO S56_HQX 奇瑞、iCAR03），坑在 VPN 组件缺失、tethering bug、低版本 libc 符号。

主工程路径 `source/`，Gradle Kotlin DSL。测试 flavor `github`，正式 `release`，另有 `low=true`（minSdk 15）、`floating=true` 两个变体。

---

## 2. 版本与发版约定（严格遵守）

- **每次改动都要叠版本号**：`versionCode +1`、`versionName` 末位 +1。位置 `source/app/build.gradle.kts`。当前 `0.6.7 / 89`（已发）。
- **发版时同步改**：`source/CHANGELOG-zh.md`、`README.md`、`README.en.md`（顶部版本号）。CHANGELOG 顶部条目由发版流程生成，notes 不含标题行。
- **发版产物三变体**：主包本地编译上传；low/floating 由 GitHub Actions 在同 tag 源码自动编译上传（`.github/workflows/variants.yml`）。
- **发版脚本**：`source/tools/release.sh`（8 步），Release JSON 由独立脚本 `source/tools/release-json.js` 生成（勿内联 node -e，会被 eval 二次拆参）。
- **已发版本**：v0.5.9(81) → v0.6.0(82) → v0.6.1(83) → v0.6.2(84) → v0.6.3(85) → v0.6.4(86) → **v0.6.7(89)**（2026-12-10 发，一次性包含 0.6.5/0.6.6/0.6.7 全部改动；0.6.5/0.6.6 未单独发）。
- tag 格式 `v0.6.x`，Gitee + GitHub 两端都推。两端 Release 都要建。

---

## 3. 测试设备与推送约定

- **车机**：IP 会变。当前 `10.113.112.197:5555`（2026-12-09 起；旧 `10.245.250.197` 已不通）。历史 S56_HQX 是 `msmnile_gvmq`。**连不上先问用户当前 IP**，别猜。
- **车机只推 debug 包**，不推正式包。debug 包名 `com.qplay.app.debug`，正式 `com.qplay.app`。
- **K20 Pro 手机**（Redmi K20 Pro / raphael）：走 mDNS TLS，IP 会变。用 `adb mdns services` 发现（12-09 为 `192.168.10.14:42375`；12-10 为 `192.168.10.77:39089`，serial 恒为 `adb-31065df0-Dc0dup`）。**不是** 192.168.5.3:5555，也不是固定端口。
- **推送后必做**：启动主页，抓 logcat 检查 `FATAL` / `AndroidRuntime` / `DeadSystem` / `IllegalStateException`。
- 一键脚本 `tools/push_debug_to_car.sh`（车机上线后连接→装 debug→启动主页→抓 FATAL）。
- 编译命令：`:app:assembleGithubDebug --offline`（**必须带 flavor**，裸 `:app:compileDebugKotlin` 会因 github/playstore 歧义失败）。

---

## 4. 网络/代理约定（易踩坑）

代理随用户切换而变，操作前先确认当前端口：
- git push 报 TLS 握手失败时，通用解法组合：
  ```
  HTTPS_PROXY= HTTP_PROXY= git -c http.sslBackend=openssl -c http.version=HTTP/1.1 -c http.sslVerify=false -c http.proxy=http://127.0.0.1:<PORT> push ...
  ```
  （必须清环境代理 + 关证书校验；Clash Verge 7897 下需 `http.sslBackend=openssl + http.version=HTTP/1.1` 才通）
- API/Gitee/GitHub 上传用 curl：
  ```
  curl -k -x http://127.0.0.1:<PORT> -H 'User-Agent: curl' -H "Authorization: Bearer $TOKEN" ...
  ```
  schannel 偶发握手失败，重试 3-8 次即可。API 走共享出口 IP，未认证会 403 限流，必须带 token。
- `gh` CLI 不走代理会失败，改用 curl。
- 历史端口状态：FlClash `7890`（12-09 可用）、Clash Verge `7897`（12-10 在用）、`7897/62631/63626/54254/49840` 多数已失效或 CONNECT 502。**当前端口需向用户确认**。
- `release.sh` 的 `GH_PROXY` 已修为读取 `HTTPS_PROXY` 环境变量。

---

## 5. 当前状态：0.6.7/89（已发版，2026-12-10）

commit `7c58f0b`，三项改动：
1. **CarLink 建网方式首页化**：`fragment_home.xml` 加 `carlink_wifi_tabs`（WLAN直连/车机热点，复用 hicar 文案）；HomeFragment 读写 `ApReusePrefs.transport()`（ap/p2p）+ `settings.nativeApTransport`，与设置页 selectMode 同口径；仅 CarLink 无线档显示；SDK 已初始化时弹重启（`restartAppForTransport`：闹钟 + exitProcess）。
2. **HiCar 有线 VPN 误报修复**：根因 `VpnService.prepare()` 对「有授权页未同意」返回 intent → `NeedsUserConsent`（正常首次授权），旧代码只认 Granted，误当组件被精简。修：`HomeFragment.refreshHicarOptions` 三态文案；`HiCarActivity.wiredVpnUsable()` 改为 `!is Unavailable`；两处加 `StartActivityForResult` launcher 拉 `consent.intent`，RESULT_OK 后建连。
3. **去掉冗余 HiCar 配置页**：`toggleHiCar()` 有线分支不再跳 `openHiCar()`，改首页内联 `startHiCarWired()`(授权)→`beginHiCarWired()`(ConnectionService + connection.start())；`startHiCarInlineWatch()` 同时 collect 无线/有线（按 hicarWired 门控），新增 `renderHiCarWiredInline` + wired Notice/Phase/Step 文案；投屏页 `EXTRA_WIRED=true + EXTRA_PROJECT_ONLY`；切档同时停两条会话并复位 `hicarProjectionOpened`。

验证：`assembleGithubDebug` 通过（20.8MB），已推 K20 Pro（0.6.4→0.6.5），启动无 FATAL、HiCar Tab 门禁日志正常。截图验证被设备 SystemUI 通知栏卡死遮挡（设备侧问题）。**未发版**。

### 0.6.6/88（2026-12-10，回滚 libusbio 补丁）

GitHub issue 核查（#1 Android 6.0.1 / #2 Android 8.1，均 32 位）发现 0.6.3 的 libusbio 补丁根因判断错误：
- AOSP libc.map.txt（nougat-release）：`__aeabi_memcpy` 等 7 个符号是 **Android 7.0（API 24）才加入 libc** 的（LIBC_N 节点）；Android 6 没有这些符号、也没有符号版本机制 → 改版本索引救不了 Android 6（#1 未修复）。
- Android 7+ 的 libc 只把符号定义在 LIBC_N 下，按 LIBC 引用会版本精确匹配失败 → **所有 32 位 Android 7+ 设备启动必崩**（#2 即 0.6.3/0.6.4 引入的回归；0.6.2 及以前正常）。
- 当时测试机全是 arm64（走另一份未补丁 so），且只做字节级验证，故未发现。

改动：`jniLibs/armeabi-v7a/libusbio.so` 回滚到补丁前原版（git `993d0ce~1`，SHA256 `F17365341A369BA77513D6084FAB66C49E114BF898AF958E7B463734AF058312`）；版本 0.6.5/87 → 0.6.6/88；`tools/patch_usbio_version.py` 加废弃警告。
issue #1 的真正修法已在 0.6.7/89 实现（见下小节）。

### 0.6.7/89（2026-12-10，issue #1 真修：AOA 启动降级守护）

思路：**dex 定点 NOP + app 侧守护补调**。32 位 Android ≤6 上 `libusbio.so` dlopen 必失败（libc 缺 `__aeabi_memcpy` 等 API 24 才有的符号），原版 so 无法在老系统加载；与其让 SDK 启动链崩掉，不如把 AOA 初始化从启动链摘出，由 app 探测库可用性后决定补调或降级纯无线。

改动清单：
1. **`source/app/build.gradle.kts` 新增 `patchAoaStartupCall`**：在 SDK dex 的 `ShareLinkService.startServices` 里把唯一一处 `invoke-direct startAOAConnectManager()V`（6 字节 `70 10 xx xx 00 00`）换成 6×nop。零偏移、按内容查表、命中数断言恰 1；方法定义保留（反射补调目标）。不能改 method_id class_idx 重定向——该方法在 dex 内有定义，会破坏定义一致性被 verifier 拒载。补丁后统一 rewriteWithD8（--min-api 16）。
2. **新文件 `AoaStartupGuard.kt`**：`probeUsbio()` try/catch(Throwable) `System.loadLibrary("usbio")`；`restoreAoa()` 用 `IccoaWifiApBackend`（新增第 3 参 `intentAction`，传 `""` 与 UCarConnectProxy 的 bind intent filterEquals 一致，命中缓存 binder 不二次触发 onBind）拿到 ShareLinkService binder → `ApServiceInjector.findOuterService` 提取 this$0 → 反射调私有 `startAOAConnectManager()`（保住 mUsbPinCode 计算 + listener 注册，直接调公开 init 会丢这两样）。生产入口 `AoaStartupGuard.forContext(context, log)`（@JvmStatic）。
3. **`IccoaManager.java`**：新增 `volatile boolean usbioBroken` + `aoaGuard`；`onInitSuccess` 同步 probe，库好 → 专用 daemon 线程 "aoa-guard" 里 `restoreAoa()` 成功后才 `enableUsbTransport()`（顺序执行消除 AOAAccessoryReceiver 未注册竞态）；库坏 → 记日志降级纯无线。新增 `usbLinkActive() = usbLinkPreferred() && !usbioBroken`，7 处行为门禁 + `isUsbLinkPreferred()` + `switchLinkChannel(true)` 改用它（库坏时有线物理不可行，回退无线语义；用户偏好本身不改）。`enableUsbTransport` 顶部加 usbioBroken 跳过。
4. **`ApServiceInjector.kt`**：ApReuseRefs 加 `M_SLS_START_AOA`。
5. **测试**：新增 `AoaStartupGuardTest.kt` 8 用例（补调语义/可重复/工厂参数/null binder/DetachedStub/缺方法/方法抛异常/probe 失败降级）；顺手修复存量脱节的 `HotspotClientProbeTest.kt`（主代码 API 已从 `tetherIfaces: Set` 改为 `isTetherIf` 谓词 + `looksLikeTetherIf` 正则，测试没跟上，与本次改动无关）。

降级安全性依据（反编译核实）：AOA 未 init 时 `startUsbDeviceScanning` 的轮询线程 `scanUsbDevices` 因 mContext=null 直接 return false，永不触碰 native；receiver 为 null 不注册；bulkRead/Write 只在 init 成功后可达。`AOAConnectManager.init` 有 `mContext == null` 幂等守门。

验证（2026-12-10）：
- 单测 8 用例全过；`assembleGithubDebug` 通过；`.temp/verify_aoa_patch.py` 字节级复核 APK：startServices insns 头 `70 10 9d b6 00 00 | 70 10 a0 b6 00 00 | 00×6 | 0e 00`（BLE/Wifi 调用保留、AOA 调用点 nop、return-void），方法定义保留，app dex 含 AoaStartupGuard。
- K20 Pro 装 0.6.7-debug 冷启动：`✓ AOA 守护：startAOAConnectManager 已补调` → `AOAConnectManager init` → `已启用 USB 有线通道` → receiver 注册 → AOAConnectThread 轮询正常；无线 startAdvertise/onPinCode/兜底广播正常；无 FATAL、crash buffer 空。
- **意外加测**：一加 15 真机自动发现 BLE 广播并无线连入，投屏会话心跳 1m36s+ 正常（Surface=valid、音乐播放、P2P 5G ch48）。期间 SDK 主动 deInit AOA 并关 USB 扫描——这是 `onClientInfoReceived → disconnectUsbInternal` 的 SDK 原有行为（无线建连时让位），非补丁回归；断连后由 app 既有 resumeLink/reAdvertise 逻辑重新启用。
- **验证边界**：K20 Pro 是 arm64 + Android 17，32 位 ≤6 的失败路径只能靠构造正确性 + 字节级证据保证，最终需 issue #1/#2 报告者或 32 位老车机回归确认。

发版记录（2026-12-10，用户授权）：
- 发版 commit `31da991`（release: QPlay 0.6.7 (89)），tag `v0.6.7` 已推 Gitee + GitHub 两端（远端 dc5deaf → 31da991，含 0.6.5/0.6.6/0.6.7 四个 commit）。
- 主包 `QPlay-0.6.7.apk`（13149812 B，R8 混淆，正式签名 CN=miauto-local），SHA256 `08603fe1210e88c237fdf5be3a76bceed8ad1a7b64f8c170a9664cb4364519f7`，已入库 `releases/QPlay-0.6.7.apk.sha256` 并作为两端 Release 资产上传。release 包同样过 verify_aoa_patch.py 字节级复核。
- GitHub Release id=476582196（https://github.com/deku772/QPlay/releases/tag/v0.6.7）；Gitee Release id=1433780。body 由 release-json.js 生成（notes + 变体入口段）。
- 姜健赞助已四处写入：README.md/README.en.md 捐助名单 + 两份 strings.xml 的 about_donors_body（Python 二进制替换，保留 ##DONORS## 标记在名单末尾供后续追加；AboutFragment 渲染时剥离该标记）。
- Actions 「Release variants」已由 tag 触发（run 48537666479），自动编译 low/floating 并挂到同一 Release；历史 v0.6.2/3/4 均成功。
- 发版执行方式：本机无 bash（只有 MinGit），release.sh 的 8 步用 PowerShell + Python 手动等价执行；API 调用用 urllib（GitHub 走 7897 代理 + 关证书校验，Gitee 直连），token 从 ~/.git-credentials 读入内存不落命令行。中间产物在 .release-tmp/（已 gitignore）。

---

## 6. 待办清单（接手优先处理）

1. **请 issue 报告者回归**：GitHub #1（Android 6.0.1 32 位）与 #2（Android 8.1 32 位）回复已发 v0.6.7，请装新包验证启动不再崩、无线 CarLink 可用；#1 预期降级纯无线（USB 不可用），#2 预期 USB 也恢复。低安卓版（minSdk 15）资产由 Actions 自动挂到 Release。
2. ~~发版 0.6.7~~ 已完成（2026-12-10，见 §5 发版记录）。
3. ~~姜健赞助写入~~ 已完成（四处：README.md / README.en.md / values/strings.xml / values-zh-rCN/strings.xml；后续新捐助按同格式追加，strings.xml 仍用 Python 二进制替换，别用文本编辑器改坏混合编码）。
4. **Gitee MiAuto 仓库已关闭**（2026-12-10，用户指示）：`has_issues=false` + `can_comment=false`，仓库描述改为「已停止维护，后续版本请移步 QPlay：https://gitee.com/deku772/QPlay」。README 已指向 QPlay，后续一切在 QPlay 上看。**坑：Gitee `PATCH /repos` 会把未传字段重置为默认值**（只改描述的那次 PATCH 把两个开关冲回 true），改任何字段都必须带全量开关字段；且 PATCH 必须带 `name` 参数，否则 400。注意：v5 API 无「归档」端点，若要完全只读归档，需 web UI「管理 → 高级设置 → 归档仓库」手动点一次；「开发状态」字段同理只能在 web 端改。issue 回归回复已发 GitHub #1/#2（见 2026-12-10 日志）。

---

## 7. 已完成重大修复（根因 → 修法，供排障参考）

### HiCar 音频焦点「音乐播 1 秒停」
- 根因：OpenHC `AudioFocusPolicy` 在手机 REQUEST 时替它重申请 GAIN，焦点被原车蓝牙 `com.tencent.wecarflow` 挤下后反复 re-request，乒乓导致桌面音乐 1 秒被踢。CarLink `IccoaManager.silentFocusListener` 是「让位不反击」（被挤只记 `silentFocusHeld=false`）。
- 修法（只改主工程 `source/app/src/main/java/com/qplay/hicar/AudioOutput.kt`，不动 OpenHC submodule）：`onPhoneChange` 非 GAINED 不转发 tellPhone + 记 `noteYield()`；`onVolume` 媒体 MUTED 且非来电时忽略静音（OpenHC 先下发 Volume(MUTED) 再 PhoneChange(LOST)）；`onPhoneFocus(REQUEST)` 4 秒冷却期内忽略媒体 REQUEST；`callActive` 记来电。

### HiCar Tab 误唤醒 CarLink（0.6.4）
- 根因：HiCar tab 不属 `ProjectionMode`，`MainActivity.ensureIcocaStarted()`（onCreate/onResume 无条件）只判模式 → 照常起 ICCOA。
- 修法：`MainActivity.kt` 加 `icocaAllowed()` 门禁（模式==CARLINK && `!homeHiCarTab`），三处启动点都过门禁；`selectHiCar()` 先 `disconnectSession()`；`switchMode()` 切回时补 `startLink()`。

### 投屏页未打开 / 音乐被踢（同一根因）
- 修法：`HomeFragment` 订阅改为 `if (hicarSelected || state.phase == PROJECTING) renderHiCarInline(state)`，投屏开始无条件开 `EXTRA_PROJECT_ONLY` 全屏页，不受 Tab 限制。

### HiCar 建网失败「系统没开热点」（iCAR03）
- 根因：老用户 prefs 只有 `car_hotspot=false` 无 `wifi_direct` 键，v2 迁移未覆盖 → `usesWifiDirect=false` → 落到 `startLocalHotspot()`（hostapd 起 AndroidShare，wlan1 被 03 工具箱关掉 → 失败）。
- 修法（`WirelessPreferences.kt`）：v3 迁移键 `wifi_mode_migrated_v3`，`carHotspotSettings()==null` 即写 `wifi_direct=true, car_hotspot=false`；`usesWifiDirect = wifiDirectSupported && carHotspotSettings()==null`（没配好热点凭证一律走 P2P）。

### 车机连 HiCar 整机重启（S56_HQX Android 9）
- 根因：车机 ROM tethering bug —— hostapd 起 wlan1 后 `netd` 报 `cannot find interface wlan1`，`TetherInterfaceStateMachine.configureLocalIPv6Routes` 未捕获 → system_server FATAL → 连锁 vehicle@2.0 SIGSEGV → 整机重启。QPlay 收 `DeadSystemException` 未捕获自己崩；重启后 `AppSettings.<init>` 在解锁前读凭据加密 prefs 抛 `IllegalStateException`。
- 修法（QPlay 侧兜底，ROM bug 本体改不了）：`HiCarApp.kt` 加 `isUserUnlockedCompat()/waitForUnlock()/unlockReceiver`，Direct Boot 跳过 HiCar 初始化；`BootStartReceiver` 解锁前跳过读 prefs 的 recover；`WirelessController.post()` 用 `systemAlive()/isSystemDeath()` 兜连锁 binder 异常；`reconnectConditions()` 整体 try-catch。**根治需车厂修 ROM**。

### Android 6.0 libusbio.so dlopen 失败（0.6.3 补丁有误，0.6.6 已回滚；#1 待真修）
- 现象：32 位 Android ≤6 车机启动 `UnsatisfiedLinkError: cannot locate symbol __aeabi_memcpy`（GitHub issue #1）。
- 错误修法（0.6.3，已回滚）：`tools/patch_usbio_version.py` 把 7 个符号版本索引从 LIBC_N 降为 LIBC。前提「API 23 libc 把符号放在 @LIBC 下」是错的——这些符号 Android 7.0 才加入 libc（AOSP libc.map.txt LIBC_N 节点），Android 6 根本没有这些符号，改索引无效。
- 回归：Android 7+ libc 符号只定义在 LIBC_N 下，按 LIBC 引用版本匹配失败 → 所有 32 位 Android 7+ 设备启动必崩（GitHub issue #2，0.6.3/0.6.4）。arm64 不受影响（走另一份未补丁 so，引用普通 memcpy/memmove/memset@LIBC）。
- 0.6.6/88 已回滚到原始 so（SHA256 `F17365341A369BA77513D6084FAB66C49E114BF898AF958E7B463734AF058312`），32 位 Android 7+ 恢复正常。
- Android ≤6 真正修法（**0.6.7/89 已实现**，详见 §5）：dex 定点 NOP 掉 `startServices` 里的 `startAOAConnectManager` 调用 + app 侧 `AoaStartupGuard` 探测 libusbio 后反射补调或降级纯无线。参考源码在 `decompiled-sdk/sources/`。

### 原车 HiCar 冲突（手机报连接码错误）
- 现象：认证失败来自车机原生 `com.mengbo.huaweihicar`（system uid 1000），非 QPlay；手机走的是原车通道，error 17 = 连接码不匹配。
- 彻底禁用组合（单纯 disable-user 不够，system+persistent 被 launcher bind 会复活）：
  ```
  pm disable-user --user 0 com.mengbo.huaweihicar
  pm hide com.mengbo.huaweihicar
  pm suspend com.mengbo.huaweihicar
  reboot
  ```
  结果 `enabled=0 hidden=true suspended=true`。别禁 `com.huawei.nearby`（牵连其它模块）。
- QPlay 侧：`HomeFragment.refreshNativeHiCarWarning()` 扫描已启用系统级 HiCar 包（含 hicar/huaweihicar，排除 com.qplay），命中显示红色警告卡 + adb 停用命令，停用后自动消失。

### 其它已完成
- **悬浮球** `FloatingBallService`：前台服务 + TYPE_APPLICATION_OVERLAY，单击回主页、双击回桌面、拖动松手吸附左右边缘（8dp/180ms）、长按 480ms 回最近投屏页（`ProjectionRegistry` 内存+SP 兜底）；开关在根设置页 `da_floating_ball`。
- **投屏下滑直达桌面** `Settings.projectionSwipeToDesktop`（默认 true）：`ProjectionExit.backToDesktop()` 统一给四页使用。
- **VPN 内嵌卡片**：去掉系统授权弹窗，改 QPlay 风格卡片引导无线（后有 §5 的三态修正）。
- **更新检测**：自动检测开关 `miauto_update_check` 默认关；Gitee 最新 == 本地时 UpToDate 属正常。
- **CarLink 蓝牙 3 秒开关**：真机双端抓日志未复现，是链路重连/图标闪烁非真实 enable/disable，已撤回早期推测。

---

## 8. 常见坑（务必遵守）

1. `strings.xml` 混合编码（UTF-8/GBK 混杂）：文本编辑器 Edit 会失败/改坏，用 Python 二进制在 `</resources>` 前插 UTF-8 字节；英文撇号要转义 `car\'s`，否则 aapt "Invalid unicode escape sequence"。
2. Gradle 任务必须带 flavor（`:app:assembleGithubDebug`），否则任务歧义。
3. `release.sh` 的 `run()` 用 eval，node -e / sed -e 引号会被二次吃掉 → 用独立 `release-json.js`。脚本本身不生成 sha256，需手动补 `releases/QPlay-x.y.z.apk.sha256`。
4. Release JSON body 末尾自动附「低安卓车机版」段落（low 版 Gitee 直链 + sha256 + 源码分支）。
5. 发版主包本地上传；low/floating 由 Actions 在同 tag 源码编译，勿重复上传同名资产。
6. 车机截图常因 SystemUI `NotificationShade` 卡在展开态而黑屏（设备侧问题），验证以 logcat 为准。
7. GitHub Release 不存在时 `gh release upload` 不可用，须先建 Release。
8. **单测必须加 `"-Pandroid.enableJetifier=false"`**（PowerShell 下整个参数带引号，否则被拆成 task 名）：缓存中 bcprov-jdk18on-1.85.jar 含 Java 25 字节码（major 69），Jetifier 转换必失败（存量环境问题）。主 APK 编译不受影响。Kotlin 单测编译是全量的，存量测试可能与主代码 API 脱节，遇到按主代码现状机械修复。
9. minSdk 15/16：禁用 `java.util.function.Consumer/Function`（API 24+），回调用自有 fun interface（如 `LogSink`）；Java void 方法引用不能直接转 Kotlin 函数类型；Kotlin companion 方法供 Java 静态调用要 `@JvmStatic`。

---

## 9. 关键文件索引

| 主题 | 路径 |
|---|---|
| 版本号 | `source/app/build.gradle.kts` |
| 首页逻辑 | `source/app/src/main/java/com/andrerinas/openheadunit/main/HomeFragment.kt` |
| 首页布局 | `source/app/src/main/res/layout/fragment_home.xml` |
| MainActivity 门禁 | `source/app/src/main/java/com/andrerinas/openheadunit/main/MainActivity.kt` |
| HiCar 无线/有线 | `source/app/src/main/java/com/qplay/hicar/`（`WirelessController.kt`/`ConnectionController.kt`/`AudioOutput.kt`/`HiCarActivity.kt`/`WirelessPreferences.kt`） |
| 无线偏好 | `source/app/src/main/java/com/qplay/hicar/WirelessPreferences.kt` |
| CarLink 焦点 | `source/app/src/main/java/com/qplay/app/IccoaManager.java`、`AudioFocusPolicy.java` |
| AOA 降级守护 | `source/app/src/main/java/com/qplay/app/AoaStartupGuard.kt`（dex 补丁在 `build.gradle.kts` 的 `patchAoaStartupCall`） |
| 悬浮球 | `source/app/src/main/java/com/qplay/app/floating/FloatingBallService.java`、`ProjectionRegistry` |
| 发版脚本 | `source/tools/release.sh`、`source/tools/release-json.js` |
| issue 模板 | `.github/ISSUE_TEMPLATE.md`（GitHub）、`.gitee/ISSUE_TEMPLATE.zh-CN.md`（Gitee），内容同步维护 |
| Actions | `.github/workflows/variants.yml` |
| so 补丁 | `tools/patch_usbio_version.py` |
| 推送脚本 | `tools/push_debug_to_car.sh` |
|  changelog | `source/CHANGELOG-zh.md` |

---

## 10. 记忆源（原始日志，按需细读）

- `.workbuddy/memory/MEMORY.md` —— 长期约定 + 捐助名单
- `.workbuddy/memory/2026-12-07.md` —— HiCar VPN 崩溃、v0.5.9、悬浮球、v0.6.0
- `.workbuddy/memory/2026-12-08.md` —— 车机重启根因、VPN 内嵌、原车 HiCar、建网失败、焦点、v0.6.2
- `.workbuddy/memory/2026-12-09.md` —— libusbio 6.0、焦点让位、v0.6.3、K20 Pro
- `.workbuddy/memory/2026-12-10.md` —— HiCar Tab 误唤醒、v0.6.4、0.6.5 三项改动
