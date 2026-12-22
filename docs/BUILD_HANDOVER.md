# QPlay 构建 · 发版 · 测试 接手文档（AI 通用）

> 目的：任何接手的人/AI 不用再问，照此即可编译、装机、发版、排障。
> 最后更新：2026-12-22 · 对应版本 **0.9.2 (versionCode 141)**
>
> 相关单页文档：`docs/编译约定.md`（服务器优先）、`docs/发版流程.md`（tag → Actions → Release）、`docs/低端车机适配说明.md`（低版本车机兼容细节）。

---

## 0. 30 秒速览

| 角色 | 地址 / 方式 | 说明 |
|---|---|---|
| 工作机（本仓库） | `D:\projects\qplay`（Windows / PowerShell 5.1） | 唯一源码事实源 |
| 编译机（服务器） | `ssh 13594@192.168.5.2`（**13594 是用户名不是端口**，免密） | Windows，构建目录 `D:\qplay-build\` |
| 测试机 | `192.168.5.3` = Redmi K20 Pro（Android 17 自定义 ROM） | adb 无线调试；见 §4 |
| iCAR03 | 用户自己的车机（Android 6，无线 adb `10.208.98.197`） | **不是**测试机，不要混 |
| 本地 adb | `C:\Android\platform-tools\adb.exe` | 同时有 4.4 模拟器（§5） |

- 仓库远端：`origin` = `https://github.com/deku772/QPlay.git`；`gitee` = `https://gitee.com/deku772/QPlay.git`（只在 master 一条分支开发）。
- 凭据：`~/.git-credentials` 里有 GitHub / Gitee 两段 token（**不要写进任何文件或日志**）。
- GitHub 直连常 SSL 失败，推送/下载走代理：`git -c http.proxy=http://127.0.0.1:7897 push origin master`；`curl.exe -x http://127.0.0.1:7897 ...`。

---

## 1. 基本规则（用户已定的约定）

1. **服务器优先编译**：服务器 `192.168.5.2` 在线 **且** 本机 IP 在 `192.168.5.X` 网段 → 只用服务器编译；否则回退本地（详见 `docs/编译约定.md`）。
2. **目录纪律**：服务器上一切编译产物/缓存/源码收敛在 `D:\qplay-build\`（源码在 `D:\qplay-build\src`），不得散落 D 盘。
3. **发版前必须确认**：打 tag / 发正式版之前，先把「本次合并发布的修复清单」列给用户，等用户确认（用户硬性要求，0.9.1 曾因未确认直接发而被批评）。**普通 commit / push 不需要确认。**
4. 本地仓库是唯一事实源；服务器只通过 **git bundle** 同步 **已 commit 的 HEAD**——**未提交的改动不会被服务器编进去**。
5. 编译 / 调试产物放 `.temp/`（已 gitignore）。临时脚本不要散在外面。

---

## 2. 编译

版本号在 `source/app/build.gradle.kts`：`versionCode`（单调 +1）、`versionName`。当前 `141 / "0.9.2"`。

### 2.1 服务器编译（一键盘）

仓库内置脚本：`tools/server-build/server-build.bat`（release）、`tools/server-build/server-build-debug.bat`（debug）、`tools/server-build/build-server.ps1`（本地一键：bundle → scp → ssh → 可选拉回产物）。

```powershell
# 一键（debug）：提交后执行；会打 bundle、上传、在服务器构建、可选拉回 APK
powershell -ExecutionPolicy Bypass -File tools\server-build\build-server.ps1 -Debug -Pull

# 手动等价步骤：
git bundle create .temp\qplay.bundle master
scp .temp\qplay.bundle 13594@192.168.5.2:D:/qplay-build/qplay.bundle
scp tools\server-build\server-build.bat tools\server-build\server-build-debug.bat 13594@192.168.5.2:D:/qplay-build/
ssh 13594@192.168.5.2 "cmd /c D:\qplay-build\server-build-debug.bat"    # 或 server-build.bat（release）
```

- 产物（服务器）：
  - release：`D:\qplay-build\src\source\app\build\outputs\apk\github\release\QPlay-<versionName>.apk`
  - debug：`D:\qplay-build\src\source\app\build\outputs\apk\github\debug\QPlay-<versionName>-debug.apk`
- 服务器环境（bat 内已设）：`JAVA_HOME=D:\android studio\jbr`、`ANDROID_HOME=C:\Users\13594\AppData\Local\Android\Sdk`。
- debug 包：applicationId **`com.qplay.app.debug`**（带 `.debug` 后缀）；`BuildConfig.DEBUG=true` 时首页自动全量 logcat 采集 + 无限重启 + 顶部「导出全量日志（debug）」按钮。
- 构建日志必看 `>>> SDK dex: ...` 行（确认 `patchSdkDex` 各补丁命中；补丁是 `require` 严格断言，SDK 变了会构建失败并报「SDK 版本变了？」）。
- 每次构建后 `injectIccoaDex` 会把 SDK dex 追加为 `classesN.dex` 并重签（release 用 release key；debug 用 debug key）。

### 2.2 本地编译（服务器不可用时）

`source/` 下 `gradlew.bat :app:assembleGithubRelease`（需本地 Android SDK + JDK17/21，本机 SDK 在 `C:\Android`，但 build-tools/platform 36 可能不全）。默认走服务器。

---

## 3. 发版（正式版，GitHub + Gitee）

前置：版本号、README、CHANGELOG 改好并已推送 master；用户已确认发版。

### 3.0 一键发版（推荐）

`tools/release.ps1` 已把 §3.2~§3.4 全部自动化：

```powershell
powershell -ExecutionPolicy Bypass -File tools\release.ps1        # 只预检并提示
powershell -ExecutionPolicy Bypass -File tools\release.ps1 -Yes   # 取得用户确认后真正发版
```

流程：预检（version / CHANGELOG 顶部条目 / README / 工作区干净 / master / tag 不存在）→ push master + tag（origin 走代理失败自动回退直连）→ 等 tag 的 Actions「Release build (main)」→ 从 GitHub Release 下载 APK+sha256 并校验 → 建/复用 Gitee Release + 挂附件 → 复制 APK 到根目录并打印 sha256。
（只想手动时照 §3.1~§3.4 做即可。）

### 3.1 改版本与 CHANGELOG

- `source/app/build.gradle.kts`：`versionCode+1`、`versionName="X.Y.Z"`。
- `README.md`：「当前版本：**X.Y.Z**（versionCode N）」。
- `source/CHANGELOG-zh.md`：**在文件最顶部**新增 `# QPlay X.Y.Z（iCAR03 fork）— 日期` 条目（把本次全部改动写全）。CI 取**顶部条目（到下一个 `# QPlay` 之前）**作为 GitHub Release notes；Gitee 正文也用同一段。
- 中文字符串资源要改两处：`values/`（英文）+ `values-zh-rCN/`（中文）。

### 3.2 推送 master → 打 tag

```powershell
git add -A; git commit -m "release: X.Y.Z ..."
git push gitee master
git -c http.proxy=http://127.0.0.1:7897 push origin master

git tag vX.Y.Z
git -c http.proxy=http://127.0.0.1:7897 push origin vX.Y.Z
git push gitee vX.Y.Z
```

### 3.3 GitHub Actions（自动）

- workflow：`.github/workflows/variants.yml`，name **「Release build (main)」**。
- 触发：**`v*` tag** → 编译 `:app:assembleGithubRelease` + 注入 SDK + 签发 + 算 sha256 → **自动建/更新 GitHub Release**，挂 `QPlay-X.Y.Z.apk` 与 `.sha256`（notes 来自 CHANGELOG 顶部）。
- **推 master** 也会触发同一 workflow，但只编译留 Actions 构件，**不动 Release**（无需担心）。
- 查运行状态（token 取 `~/.git-credentials` 的 github 项）：

```powershell
$cred = Get-Content "$env:USERPROFILE\.git-credentials" | ? { $_ -match 'github\.com' } | Select -First 1
$token = ([uri]$cred).UserInfo.Split(':')[1]
$h = @{ Authorization = "Bearer $token"; "User-Agent" = "qplay-dev"; Accept = "application/vnd.github+json" }
Invoke-RestMethod "https://api.github.com/repos/deku772/QPlay/actions/runs?per_page=5" -Headers $h |
  % { "$($_.id) $($_.name) $($_.head_branch) $($_.status) $($_.conclusion)" }
```

  运行完成后确认 release：`GET https://api.github.com/repos/deku772/QPlay/releases/tags/vX.Y.Z`（应有两个 assets）。

### 3.4 Gitee（CI 自动镜像；失败时手动兜底）

- **CI 自动镜像**：workflow 在 GitHub Release 建好/挂好附件后，用 Actions secret **`GITEE_TOKEN`** 自动在 Gitee 建同名 Release 并挂同一批 `QPlay-*.apk` + `.sha256`（未配该 secret 则只告警跳过；token 值 = 下面 gitee token；在 GitHub 仓库 Settings → Secrets and variables → Actions 新增 `GITEE_TOKEN`）。**本仓库已配置该 secret（2026-12-22，`workflow_dispatch` 实测「Mirror release to Gitee」步骤 success）。**
- **手动兜底**（CI 未配 secret 或自动步骤失败时照做）：

token = `~/.git-credentials` 里的 gitee 项（格式 `https://deku772:<token>@gitee.com`）。

1. 从 GitHub Release 下载 CI 产物（走代理）到 `.temp/`：`QPlay-X.Y.Z.apk`、`QPlay-X.Y.Z.apk.sha256`（并本地 `Get-FileHash` 核对一致）。
2. 建 Release：
   `POST https://gitee.com/api/v5/repos/deku772/QPlay/releases`
   body（form-urlencoded）：`access_token`、`tag_name=vX.Y.Z`、`name="QPlay X.Y.Z"`、`body=<CHANGELOG 顶部条目>`、`prerelease=false`、`target_commitish=<tag 提交 sha>`。
3. 挂附件（**表单字段名是 `file`，不是 `files`/`files[]`**——这里踩过坑）：每次一个文件：
   ```powershell
   curl.exe -sS -X POST "https://gitee.com/api/v5/repos/deku772/QPlay/releases/<id>/attach_files" `
     -F "access_token=$gt" -F "file=@D:/projects/qplay/.temp/QPlay-X.Y.Z.apk"
   curl.exe -sS -X POST ".../attach_files" -F "access_token=$gt" -F "file=@D:/projects/qplay/.temp/QPlay-X.Y.Z.apk.sha256"
   ```
4. 验证：`GET .../releases/<id>?access_token=...` 看 `assets` 含 apk + sha256（Gitee 还会自动带 zip/tar.gz 源码包）。
5. 收尾：把 release APK 复制到工作区根目录 `QPlay-X.Y.Z.apk`，调用报告交付。

签名密钥：`source/headunit-release-key.jks` + `source/key.properties`（**已随仓库入库**，Gitee Go 也要用；**绝不能更换**——换 keystore 用户必须卸载重装）。证书 SHA256：`34:64:20:0A:C2:8F:A4:ED:34:82:C3:81:43:F1:01:2D:A2:AA:B4:18:0A:E9:52:AE:DB:7B:9B:FB:FA:CB:3F:65`。

参考：0.9.2 的 APK sha256 = `a1dd71a19e153b2ef0c0604bde70906d32ea681eee6679b0ffe000e9ea4a03c3`。

---

## 4. 测试机（Redmi K20 Pro · 192.168.5.3）

- 该机 Android 11+ 的**无线调试**：先用用户给的配对端口/配对码配对（上次：`adb pair 192.168.5.3:37939 026914`，端口/码重启可能变，要问用户），`adb devices` 里出现形如 `adb-31065df0-Dc0dup._adb-tls-connect._tcp` 的 serial；之后所有命令用 `adb -s <serial>`。
- 该机 adb 端口是动态随机端口，**不是 5555**；普通应用读不到（见 §7 AdbPort）。
- 装 debug 包：`adb -s <serial> install -r .temp\QPlay-0.9.2-debug.apk`
- 启动主界面：`am start -n com.qplay.app.debug/com.andrerinas.openheadunit.main.MainActivity`
- 启动设置页：`am start -n com.qplay.app.debug/com.andrerinas.openheadunit.main.SettingsActivity`
- 抓日志：`adb -s <serial> logcat -d -v threadtime > .temp\log.txt`；QPlay 自身 tag：`OPENHU`、`QPlay/ICCOA`、`QPlay/FallbackBle`；SDK tag：`UCar_*`。
- 看偏好：`adb -s <serial> shell run-as com.qplay.app.debug cat shared_prefs/mi_auto_lowend.xml`（`settings.xml`、`device_profile.xml` 等同目录）。
- UI 文本核对：`adb shell uiautomator dump /data/local/tmp/ui.xml` → `adb shell cat ... > .temp\ui.xml` → grep `text="..."`。
- **注意**：该机是 Android 17（API 37）自定义 ROM，能暴露高版本 API 问题（如 `MODE_WORLD_READABLE` 已修）；不代表 4.4/5.x 车机。

---

## 5. Android 4.4 模拟器（本地，验证低版本）

- AVD：`qplay44x86`（Android 4.4.2 / API 19 / **x86** 镜像）。
- **关键**：AVD 建在 agent 运行环境的 HOME 下 → 启动前必须设 `ANDROID_AVD_HOME=C:\Users\Administrator\.config\TeleAgent\users\v1_public_2133891171255955456\.android\avd`。
- 启动（WHPX 硬件加速；已启用 `HypervisorPlatform`/`VirtualMachinePlatform` 并重启过，重启后 `HypervisorPresent=True`）：

```powershell
$env:ANDROID_AVD_HOME="C:\Users\Administrator\.config\TeleAgent\users\v1_public_2133891171255955456\.android\avd"
& C:\Android\emulator\emulator.exe -avd qplay44x86 -gpu swiftshader_indirect -no-snapshot -no-audio -wipe-data -no-boot-anim -no-window
# serial 是 emulator-5554；boot 后 sys.boot_completed=1
adb -s emulator-5554 install -r .temp\QPlay-0.9.2-debug.apk
adb -s emulator-5554 shell am start -n com.qplay.app.debug/com.andrerinas.openheadunit.main.MainActivity
adb -s emulator-5554 logcat -d -v threadtime > .temp\log44.txt
adb -s emulator-5554 shell screencap -p /data/local/tmp/s.png && adb -s emulator-5554 pull /data/local/tmp/s.png .temp\s.png
```

- 坑：现代 emulator（QEMU2）**不支持 ARM 镜像**（classic 引擎已删）；x86 用 `-accel off`（TCG）**vCPU 卡死（0 CPU）**，必须 WHPX（AMD 平台尤其）。
- x86 镜像无 ARM 翻译层：**只能验证 Java/UI 层**（如 4.4 启动黑屏），验不了 ICCOA 原生库 init（native 库只有 ARM 版）。
- 模拟器 `/sdcard` 只读：`/sdcard/QPlayBoot` 标记写不进属正常。

---

## 6. 仓库结构与关键入口

| 路径 | 作用 |
|---|---|
| `source/app/build.gradle.kts` | 版本号；**`patchSdkDex`/`injectIccoaDex`（SDK dex 补丁与注入）**；签名 |
| `source/app/libs/icar-sdk.dex` | ICCOA CarLink SDK dex（随仓库，patch 的对象） |
| `source/CHANGELOG-zh.md` | 发版说明（顶部条目=Release notes） |
| `.github/workflows/variants.yml` | 「Release build (main)」：tag → 构建 + 建 Release |
| `com/qplay/app/IccoaManager.java` | ICCOA 核心编排（init、配置、连接状态、音频/焦点、BCD…） |
| `com/qplay/app/DeviceProfile.kt` | **设备 Profile 层**：`generic` + `ts7_sc7731e`，`resolve()`/`currentLabel()` |
| `com/qplay/app/P2pSelfHeal.kt` / `P2pLinkProbe.kt` | P2P 自愈（Wi-Fi 自检 / 清残留组 / 快照） |
| `com/qplay/app/AdbPort.kt` | adb 端口解析（`service.adb.tcp.port`/`persist.adb.tcp.port`，回退 5555） |
| `com/qplay/app/FallbackBleAdvertiser.java` | 传统 BLE 兜底广播（证书/序列号/车机名） |
| `com/qplay/app/CrashCollector.kt` / `CrashReportActivity.kt` | 崩溃收集（:crash 进程）/ 报告页 |
| `com/qplay/app/DeviceInfoReport.kt` | 「查看设备信息」+ 复制全部（含 wiki 诊断块） |
| `.../main/HomeFragment.kt` | 首页：模式/建网 Tab/DPI/帧率/指南/热点提示/提示行 |
| `.../main/DriveSettingsFragment.kt` | **设置根页（唯一在用）**：车型选择/连接设置/设备信息/自动连接/权限/关于/更新/悬浮球/投屏下滑/车型选择 |
| `.../main/SettingsActivity.kt` | 设置容器（startDestination=driveSettingsFragment） |
| `.../utils/Settings.kt` | 偏好读写（`settings` + `mi_auto_lowend`（cast_fps/cast_hevc/cast_dpi/transport…）） |
| `.../carlife/` + `com/baidu/carlifevehicle/` | CarLife SDK 源码集成（PreferenceUtil 等） |

**已删除 / 别恢复**：旧的整页 `SettingsFragment.kt` 及其 nav_graph action、`DocSettings` 之类死页、`tools/create_release.py`（发版已改 tag→Actions）。

**设置页说明**：只有 `DriveSettingsFragment`（`fragment_drive_settings.xml`）在用；「通用设置」那行标题已删。别再往旧 `SettingsFragment` 加东西（已不存在）。

**SDK dex 补丁清单**（`source/app/build.gradle.kts` 的 `patchSdkDex` 调用链）：
1. `java.util.Base64` → `com.qplay.aB64xx`（等长字符串替换）
2. `Byte.toUnsignedInt` 定点重定向（只改 method_id 的 class_idx）
3. `WifiP2pService.initialize` 的 `Channel.close()` → nop（API<26）
4. `ShareLinkService.startServices` 的 `startAOAConnectManager()` → nop（由 app 侧补调）
5. `AudioPlayerMgr.handleLossAudioFocus` 的 2×`sendKeyEvent(PAUSE)` → nop
6. `AudioPlayerMgr` 丢帧窗口 2000ms→500ms（const/16）
7. 音乐流焦点独立（`mHasFocus=false` 与 `player.pause()` nop）
8. 车机名 `MiAutoCar` → `QPlay-Car`（等长替换）
9. **`UCarAdapter` init lambda 的 `CountDownLatch.await(3000ms)` → 10000ms**（#2 Unisoc SC9863A 慢芯片：ShareLink 绑定 ~3.15s；走 await 调用点锚点，约束唯一命中）
   → 等长替换后必须 D8 重写 + 重算 header 校验（否则 ART 拒载）；补丁按 class/name + 命中数 `require`，SDK 版本变会构建报错。

---

## 7. 已验证的坑与规则（新改动请照做）

### 7.1 低版本 Android 兼容（4.4 API19 / 5.x API22 / 6 API23）
- **API 21+ 字段/方法在低版本直引会运行时崩**（`NoSuchFieldError`/`NoSuchMethodError`），**日志/诊断代码也算**：
  - `Build.SUPPORTED_ABIS` → `AbiCompat.abiString()/abis()/firstAbi()/abis64()`（低版本回退 `Build.CPU_ABI/CPU_ABI2`）。
  - `Button.setBackgroundTintList`（API21+）→ `ViewCompat.setBackgroundTintList(view, tint)`。
  - `AudioFocusRequest`/`AudioAttributes`（26/21）等一律 `SDK_INT >= …` 守卫；`Process.is64Bit`（23）同样。
  - 延迟任务/Handler 回调里的可选路径包 `try/catch (Throwable)` 总闸。
  - `MODE_WORLD_READABLE/WRITEABLE`（API34 移除）：已改 API 分支 — `PreferenceUtil`（CarLife）。
  - 平台 API 返回集合可能为 **null** → `?.orEmpty()` / `getOrNull() ?: emptyList()`（不能只 `runCatching{}.getOrDefault`）。
- **java.time/stream**：已开 `isCoreLibraryDesugaringEnabled` + `desugar_jdk_libs:2.0.4`（4.1+ 可用）。
- 4.4 黑屏排查办法：起 §5 的 API19 模拟器，`adb logcat` 直接看 `AndroidRuntime: FATAL EXCEPTION`。

### 7.2 设备 Profile（车型适配）
- 优先级：**用户显式设置 > profile 默认 > 通用默认**。config getter 的「默认值」取 `DeviceProfiles.resolve(ctx).getXxxDefault()`；用户改过就存偏好（永远优先）。
- 现有 profile：`generic`（默认）与 `ts7_sc7731e`（`castFpsDefault=30`、`castHevcDefault=false`、`carlifeWiredDefault=false`、`resolutionNoUpscale=true`、`pinLock=true`、`p2pSelfHeal=true`、`apFailover=true`）。
- 设置根页「车型选择」= 自动检测（按 `Build.MODEL/MANUFACTURER/FINGERPRINT/BOARD` 含 `sc7731e|sp7731e|ts7`）/通用/TS7；用户手动可覆盖自动。
- 新增机型：在 `DeviceProfile.kt` 的 `ALL` 加一个 `DeviceProfile` + `autoDetect()` 规则即可，不用改通用代码。

### 7.3 投屏 DPI
- `cast_dpi`（偏好 `mi_auto_lowend/cast_dpi`，0=自动，手动 120–640）：**手动时 `dpi` 与 `realDpi` 都要设成用户值**（SDK 的 `screenInfo=W_H_dpi` 与 `GetUCarConfigResponse.realDpi` 都取 `realDpi`，只改 dpi 手机端无感 → 曾「DPI 设置无效」）；自动档维持 logical/physical。
- 改 DPI 后需重连（dpiStale → 拆 SDK 重 init）：`initDpi` 与当前有效值比较。
- 首页 DPI 快捷按钮：自动 / 120 / 140 / 160 / 180 / 200 / 240 / **自定义…**（数字键盘 + InputFilter 只允许数字；范围 120–640 对应 SDK `setDpi` 硬校验）。

### 7.4 其它已有结论
- 有线→无线切回误弹热点配置框：`link_mode_tabs` 监听里不要直接设可见性，调 `applyModeVisibility(currentMode)`（只有 `ApReusePrefs.transport()==\"ap\"` 才显示热点配置）。
- CarLife 无线：网关探测重试 3 次 + 常见热点网关兜底；`setPeerHint` 由所连 Wi-Fi 网关提供（车机连手机热点时网关即对端）。
- iCAR03 / 用户车机相关（非测试机）：Android 6，无线 adb 10.208.98.197。注意区分。
- Android 11+ 无线调试动态端口：读不到（只有 `persist.adb.tls_server.enable=1`）；AdbPort 回退 5555。
- 构建脚本里 `lintVitalGithubRelease` 被 `-x`（release）。debug 没有 `lintVitalGithubDebug`，别加 `-x`。
- 中文/英文文案：`values/` 是英文，`values-zh-rCN/` 是中文，**两边都要加**（新增 key 如 `device_profile` / `home_profile_hint` / `hotspot_ap_guide`）。

---

## 8. 当前状态（0.9.2 之后）

- **0.9.2 已发**（GitHub Release + Gitee Release，versionCode 141）。
- GitHub 上仍开放的：**PR #7**（TS7 设备 profile 原 PR；其行为已被我们的 profile 层实现，可考虑关闭并说明）、**Issue #5**（由 #9 修复，可关闭）。
- 历史 issue #1~#4 已关闭。
- 待验证：4.4 群友真机进投屏；Unisoc #2 群友「重新打开车机」是否消失（0.9.2 已含 timeout 补丁）。
- 已知限制：Android 11+ 无线调试端口不可读；4.4 模拟器无法验 native init。

---

## 9. 对 AI 的工作提示

- 中文沟通，简洁；用户偏好**快速推进、少反问**；但**发版必须先给清单确认**。
- 改完给「可安装构建 + 版本号 + 验证结论」；改动先跑服务器 debug 构建验证再决定是否提交/发版。
- PowerShell 5.1：不要 `&&`/`||`/三元；`Select-Object -Last` 会缓冲到进程结束才输出（长构建别用它看进度）；`for()` 不能直接管道（用 `$()`）。
- 编辑文件前先用 Read 工具读；grep 的 `include` 不支持 `*.{kt,java}` 花括号（分两次或 `*.kt` / `*.java`）。
- Gitee attach_files 字段名 `file`；GitHub push/download 需代理 `http://127.0.0.1:7897`。
- 服务器 SSH 免密：`ssh 13594@192.168.5.2`；远程 shell 是 cmd，执行 bat 用 `"cmd /c D:\qplay-build\xxx.bat"`。

> AI 生成

> AI生成
