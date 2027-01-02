# QPlay 0.9.66（iCAR03 fork）— 2027-01-02

> 本条为 0.9.60 ~ 0.9.66 UI 细修批次（紧接 0.9.59 卡片化大改版）。

- **首页排布与赞赏码**：左栏收窄至 272dp 并在下方放置真实微信赞赏码（点击居中放大高清赞赏码，点空白关闭）；右栏 IP 与连接指南加宽至 388dp；中间列左移消除过宽间隙；HiCar 连接方式大按钮恢复不再被压扁，去掉「用户态协议栈」选择按钮与 VPN 提示卡，有线固定用户态协议栈（文案统一为「有线网络」）；投屏 DPI 改为与分辨率同款的五段大按钮（自动/120/160/200/自定义），去掉 CarLink 连接卡与 CarPlay 卡内重复的「热点设置」行（统一走底部常用操作条）；HiCar 音频声道按钮放大，HiCar 与 CarPlay 配置卡补齐 3 步说明；顶栏「旋转显示 / 返回主屏幕 / 设置」三钮统一加宽、17sp 白字、品牌蓝底（修 MaterialButton XML ColorStateList 覆盖字色问题）。
- **设置页重构与清理**：左栏「显示」改为内嵌「权限」页，「权限/声音设置/各分类」副标题统一为「N 项」；保留项去重（通用内重复权限入口移除）；「解码器低延迟模式」移到通用并补中文说明，删除「显示 FPS 计数器」；内嵌页（权限/声音/关于）保留右栏标题栏不再套卡缩小（消除「界面缩放」错觉）；声音设置改为按协议分组卡片、说明归入各组卡片内；方控「按键与映射」页改为分组卡片与卡片化键位行；关于页首屏提供 GitHub / Gitee Releases 手机扫码下载二维码，捐助名单改为原生 `<string-array>` 逐行竖排展示（修复 `<string>` 中 `<br/>` 被 aapt2 剥掉导致横排的问题）。
# QPlay 0.9.67（iCAR03 fork）— 2027-01-02

> 本版为自 v0.9.49 以来 UI 大改版与 CarLife 优化的正式发布汇总（覆盖 0.9.50～0.9.67 全部变更，安装包由 GitHub Actions 远端编译签名）。

## 全新暗黑蓝卡片界面

- **Bento 卡片首页**：深邃蓝黑底 + 品牌电光蓝主题（默认深色，蓝底白字主按钮、蓝白选中分段控件）。左栏四模式卡 + 真实微信赞赏码（**点击可居中放大**）；中栏「投屏状态 / 连接与画面配置 / 常用操作」三段式铺满整屏，无大段空白；右栏加宽展示车机 IP 与分步连接指南。
- **四模式统一大按钮与分步引导**：分辨率、帧率、编码、投屏 DPI（自动 / 120 / 160 / 200 / 自定义）统一为通栏等宽大分段按钮；CarLife、HiCar、CarPlay 配置卡配 01 / 02 / 03 步骤引导；「打开投屏」「断开连接」等高等宽，禁用态保留清晰描边。
- **常用操作条直达高频功能**：热点设置、声音与声道（仅 CarLink，其余模式为「权限检查」）、自动连接、设备与日志；去掉配置卡内重复的热点设置入口。
- **顶栏统一**：「旋转显示 / 返回主屏幕 / 设置」统一加宽加大、品牌蓝底白字。

## 设置页重构与清理

- 左侧分类导航 + 内嵌页，去掉「显示」与「备份与重置」分类，换为内嵌「权限」页；所有左栏副标题统一为「N 项」。
- 清理已下线或无意义开关：优先 5G、视频故障注入三件套、强制内存档位、显示 FPS 计数器；保留「解码器低延迟模式」并移至「通用」附中文说明。
- **声音设置**改为按 CarLink / HiCar / CarLife / CarPlay 分组卡片；**方控（按键与映射）**改为卡片化分组与键位行。
- **内嵌页不再「缩放套卡」**：权限、声音、关于页保留右栏标题栏与统一字号。
- **关于页手机扫码下载**：首屏并排提供 **GitHub Releases / Gitee Releases 下载二维码**（手机扫码直达下载页），下方为**一人一行的竖排赞赏名单**。

## CarLife 卡顿与花屏治理（第一阶段）

- 默认协商帧率由写死 60fps 调整为 **30fps**（对齐官方 CarLife+ 车机版默认值，避免 16.7ms 帧预算被输入缓冲重试打穿而整段丢 GOP）。
- AES 视频解密复用 Cipher 实例并锁定 padding 每块单解；解密失败的分片**直接丢弃并触发半帧重同步等 IDR，绝不把密文喂给解码器**（消除方块花屏主要来源）。
- 视频 PTS 步长按协商帧率动态计算；每轮重连重置加密与 padding 状态，修复跨轮状态残留引发的花屏隐患。

## 赞赏名单

- 新增 **周末愉快（5 元）**、**十二（6.66 元）**，README 与应用内「关于 QPlay」竖排完整展示全部 10 位支持者。感谢每一位车友的支持！

# QPlay 0.9.59（iCAR03 fork）— 2027-01-02

> 本条汇总 0.9.50 ~ 0.9.59（卡片化 UI + 暗黑品牌蓝主题、CarLife 30fps 默认与防花屏、赞赏名单补充；实车 10.65.235.197 装机验证）。

- **UI 连续打磨（0.9.51~0.9.59）**：三栏满高对齐消除下半屏空白，中栏「状态 / 配置 / 常用操作」按模式权重分配；新增底部常用操作条（热点设置、声音与声道[仅 CarLink]/权限检查、自动连接、设备与日志）；分段按钮统一通栏大按钮+品牌蓝选中白字；按钮等大且禁用态用专属描边色板；夜间色板升级为深邃蓝黑 + 品牌电光蓝 `#2E7BF0`；设置页去除「备份与重置」分类与优先 5G / 故障注入 / 强制内存档位等已下线调试项，修复 UI 缩放值显示与左栏副标题截断，左栏宽度加大。

- **卡片化 UI 改版 + 默认暗黑蓝主题**：合入 DPcar Bento 卡片首页（模式卡 / 投屏状态卡 / 画面与连接卡 / 手机连接指南卡，竖屏自适应）与「基本 / 高级」两级设置页（左分类导航）；全部走 `da_*` 皮肤令牌，默认深色蓝主题（`app-theme` 默认改为 `DARK`）。关于页保留 QPlay 仓库/更新链（含 Gitee）并恢复渲染捐助名单（DPcar 曾删捐助展示）。
- **CarLife 无线卡顿与方块治理（一）**：① 0x18007 默认期望帧率由写死 60 改为 **30fps**（对齐官方车机版默认，可把单帧预算从 16.7ms 放回 33ms，避免 24ms 输入阻塞阈值打穿整段 GOP 丢帧）；② AES 视频解密改为锁定 padding 后**每块只解一次**、Cipher 实例按线程复用，解密失败块**直接丢弃并触发半帧重同步等 IDR，绝不把密文喂解码器**（消除方块花屏主源）；③ PTS 步长按 0x10008 协商帧率动态计算；④ 每轮会话重置 `videoCrypto`/`videoPadMode`，修跨轮加密态残留导致的花屏。
- **捐助名单**：新增 周末愉快（2027-01-02，5 元）、十二（2027-01-02，6.66 元），README / README.en / 应用内关于页四处同步刻入。

# QPlay 0.9.49（iCAR03 fork）— 2027-01-01

> 本条汇总 0.9.42 ~ 0.9.49（0.9.30 起实车迭代批次，GitHub 首发合并推送）。

- **CarLink 多声道停顿修复（0.9.42）**：SDK `AudioPlayerV2.PlayThread` 的 `mMaxBufferingLen=600ms` 封顶使任何「加缓冲」请求永远无效，队列积压超 2s 直接 `clearData()` 整段丢弃——音乐/导航交替播报时的「跳秒」停顿感由此而来。换轨后反射放宽缓冲上限到 2000ms，并用软压低音量 3 步渐变（60ms/步）抹平播报起止的硬切感；音乐槽积压诊断日志（>1.2s 每 2s 记录）便于持续观察。实车验证「完全不卡了」。
- **CarLink 分辨率档位收敛（0.9.42）**：实测 2.5K 档为纯 upscale（车机面板实为 1920×1080@60Hz / density 141），零收益且发糊，移除。
- **HiCar 无线「缺少权限」修复（0.9.44）**：安卓 6~7.1 上「修改系统设置」（WRITE_SETTINGS）是 appop 权限，塞进运行时权限启动器必然秒拒——车主 7.1.2 复现「缺少权限，无法开始 HiCar 无线连接」。改为识别该权限后拉起系统设置授权页。
- **「投屏下滑回桌面」在萌驾/奇灵 ROM 失效修复（0.9.46）**：这类 ROM 的「下滑」是系统级 `moveTaskToBack`（最小化任务）而非 BACK 键，独立任务的投屏页被最小化后露出的是 QPlay 主任务（启动页），需二次下滑才见桌面。三个投屏页（CarLife/ICCOA/CarPlay）onStop 识别「非用户退出的最小化」（会话活着+非主动返回+屏幕亮）：先置 dismissedByUser 抑制首页自动重开（防「下滑→启动页→弹回投屏」反弹），直达桌面开着时补发 HOME 直接落桌面；灭屏的 onStop 不算，熄火再点火仍自动回投屏。
- **CarLife 音频雪花「滋滋」声修复（0.9.47）**：重连初期数据断供期 AudioTrack 保持 playing 被混音器抽干吐垃圾（实测 underruns 25 秒 9 万+）。断供 >500ms 主动暂停防噪，数据恢复走预缓冲再续；MEDIA 缓冲 0.5s→1s 吸收重连抖动。
- **CarLife 16:10 车机黑屏修复（0.9.48）**：1920×1200（9000 宏块）等超过 AVC Level≤4.1 硬解上限（8192 宏块）的画布 `configure` 通过但不吐帧——黑屏死路。0x18007 握手前按车机硬解能力预检，超限自动改报 1920×1080 letterbox 显示；查不到能力时放行保持旧行为。
- **CarLife 通话先听筒/扬声器、后蓝牙修复（0.9.49）**：假 HFP 唤醒端点（CarLifeBtPresence，只做 SLC 无 SCO）在 USB AOA 模式也启动，手机把通话路由给这个「出不了声的免提端点」→ 掉听筒/扬声器，等真车机蓝牙连上才接管。USB 模式不再启动蓝牙唤醒（会话已建，纯有害）；无线模式会话建联即停。实车验证通话直接走车机蓝牙、无回音。

# QPlay 0.9.39（iCAR03 fork）— 2026-12-31

- **修复通话上行回音（对方听到自己说话的回声）**：0.9.38 突发改由队列静默吸收后，实际播放延迟在 200~900ms+ 间动态漂移，而 AEC 参考仍按固定 380ms 滞后对齐——实车日志证实 AEC 近乎空转（说话期间原始均值 132 vs AEC 后均值 120，几乎没压制）。0.9.39 把参考对齐主体移到 Java 侧：用 `AudioTrack.playbackHead` 实测播放延迟（队列剩余 + AudioTrack 积压），参考游标动态锁定「扬声器正在发声的那一帧」并跟随漂移，JNI 固定滞后降为 80ms 硬件残余。
- **通话延迟从 ~2s 压回**：0.9.38 队列静默吸收把延迟堆到 900ms+。新增**温和变速排水**：按实测播放延迟，超 600ms 用 SDK 自带 `setSpeed(1.05)`、超 850ms 用 `setSpeed(1.10)` 温和排水（拉伸幅度小，无快进感、无丢数据），低于 450ms 自动恢复 1.0 倍速。

# QPlay 0.9.38（iCAR03 fork）— 2026-12-31

- **修复通话「对面声音快进/吞字，每隔几个字跳一段」**：实车日志复盘 0.9.37 那通微信电话发现，手机下行 PCM 平均速率≈实时，但按 **400~600ms 突发**到达（20ms 内涌入 15 块 7680B），队列在 200~900ms 间反复震荡。SDK 通话流缓冲目标被手机远程调到上限 300ms，快放阈值仅 600ms（`mFastBufferingBytes=2×目标`），每次突发必然触发 `AudioTrack.setPlaybackParams(1.2)` **变速播放**（时间压缩，听感即「快进」）；而 0.9.37 的削切水位 550/320ms 低于 SDK 快放阈值，抢先在变速之前**直接砍掉 230~520ms 真实语音**（11 秒内削 5 次、共 2.1 秒音频）——「吞字/跳过」由此而来。0.9.38 两项修正：
  1. **压制 SDK 1.2 倍速**：监控线程发现 `mFastBufferingBytes` 被手机远程改回（≤600ms）就重新抬到 **900ms** 下限，突发改由队列静默吸收（延迟峰值 ≤900ms，无变速、无丢数据；`updateAudioPlayParams` 每 ~60ms 改回一次，我们就每 15ms 强制一次）。
  2. **削切退化为纯安全网**：高低水位 550/320ms → **1500/900ms**，只拦截「持续超发导致延迟爆炸」的病态场景，普通突发绝不削、绝不吞字。

# QPlay 0.9.37（iCAR03 fork）— 2026-12-31

- **修复通话上行回声（对方听到自己说话的回音）——AEC 参考对齐重构**：0.9.36 实车日志显示 Speex 线性消除几乎为零（`AEC后峰值≈原始峰值`），根因有三：① 参考游标初始 `REF_LAG_MS=80ms` 远小于「下行队列剩余排队（约 200–350ms）+ AudioTrack/DSP 播放链路延迟」，参考块对应的声音在扬声器上**尚未播出**，回声相对参考呈负延迟（非因果），自适应滤波器根本无法建模；② 麦克风启动时参考环积压为 0，`ref_r` 被钳到 0 后立即以实时速率消费参考，参考积压永远攒不起来，全程慢性欠载（`refUnderruns` 持续攀升）；③ 欠载时游标只前进 `avail` 而非整帧，每欠载一次参考流相对麦克风永久错位一截。0.9.37 重构：**首次采集先预填参考攒够 380ms 目标滞后再启动消费**（预填期间上行发静音，≤0.4s 无人察觉），**游标每帧固定整帧前进**与麦克风物理时钟严格 1:1，环形缓冲扩容至 131072 采样（32k 下 4s）。
- **启用 Speex preprocess 残余回声抑制（NLP）**：此前只跑纯线性 `speex_echo_cancellation`，车机外部 DSP（压缩器/EQ/功放）引入的非线性残余回声全部漏给对方。现每个麦克风通道挂 `speex_preprocess_run` 并通过 `SPEEX_PREPROCESS_SET_ECHO_STATE` 联动 `speex_echo_get_residual` 泄漏估计：静默期残余回声抑制 **-40dB**、双讲/活跃期 **-22dB**、另加 -12dB 轻降噪；不开 AGC（防静默期放大残余回声）与 VAD。核对过 `mdf.c` `power_spectrum` 写入 `frame_size+1` 个频点与 `preprocess` `residual_echo` 缓冲分配（`frame_size+M`），无越界。
- **上行 2s 日志增加均值统计**：`通话上行 2s` 除峰值外新增原始/滤波后**平均幅度**，峰值易被近端语音干扰，均值可直接量化回声压制比。
- **修复 `libqplayaec.so` 16KB 页对齐**：ndk-build 产物 arm64 `p_align=0x1000`，`Android.mk` 链接参数补 `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`，`tools/check_native_libs.py` 校验通过（顺带修复历史版本遗留）。

# QPlay 0.9.36（iCAR03 fork）— 2026-12-31

- **修复 0.9.35 通话「每说几个字卡顿」根因（削积压 120ms 阈值低于 SDK 预缓冲 250ms）**：实车日志证实手机下行发送平均速率约 32046B/s（纯实时），但 SDK 通话 `PlayThread` 的 `mBuffingBytes` 为 8000B（250ms），队列一旦空到 0 字节就必须重新等满 8000B 才继续写音轨；0.9.35 把队列上限削到 120ms（3840B，剩 1 块 2048B），导致 26s 通话内播放线程 **23 次**进入 `waitBufferFilled(8000)`、音轨欠载重启 6 次，483KB 语音（占总量 **59%**）被削掉，音轨仅交付 10.43s 声音。0.9.36 改为**高低水位迟滞控制**：排队超过 **550ms** 高水位才从队首削到 **320ms** 低水位（且动态保证不低于 SDK `mBuffingBytes` / `mRestoreBufferingBytes + 2048B`），并设 **2s 冷却期**；每次削切独立打日志（削前/削后毫秒数、本次与累计字节数）。
- **先采样参考再削积压，修复 Speex AEC 参考欠载**：原实现先 `poll()` 削积压再 `toArray()` 取参考，被削掉的大量 PCM 同时从参考信号中消失（实车 `refUnderruns` 高达 355/1305）。现改为每 15ms 先只读快照差分喂参考，再执行延迟控制。
- **修复参考对齐数组越界隐患**：原 `onDownlinkPcm` 缓冲数组按 `aligned` 长度分配却拷贝 `length` 字节，当 `srcRate/dstRate` 块大小不能整除时（如 48k→16k 立体声 12 字节块）抛 `ArrayIndexOutOfBoundsException` 并被外层吞掉；现抽出纯函数 `alignWithCarry` 安全分离对齐块与余数并补单测。

# QPlay 0.9.35（iCAR03 fork）— 2026-12-31

- **彻底放弃替换 `PlayThread.mPcmQueue` 字段，改为原队列零改动监控（修复 0.9.34 音轨 `0 frames delivered` 全无声）**：ART JIT 会把常驻循环 `PlayThread.run()` 中 `private final mPcmQueue` 字段引用做循环不变量缓存，反射中途替换字段对运行循环不可见（反射看到已换、循环仍读旧队列），导致新 PCM 积在新队列、播放线程在旧队列空等，通话音轨实测 `stop() called with 0 frames delivered`，连拨号回铃音也一并无声。0.9.35 保留 SDK 原 `AudioQueueManager` 不动，仅反射持有其内部 `mBufferQueue`（`LinkedBlockingQueue`）与 `mTotalRemaining`（`AtomicInteger`）两个实例引用：独立守护线程每 15ms 用非阻塞 `poll()` 削超 120ms 的积压并同步扣减计数，通过只读快照 `toArray()` 前后重叠比对提取新增块喂给 Speex AEC 参考（绝不从播放队列消费任何数据）。配套 JVM 单测更新为 `CarLinkCallAudioBridgeTest`。

# QPlay 0.9.34（iCAR03 fork）— 2026-12-31

- **修复通话麦克风格式与 SDK 原生不一致（含微信电话上行对端无声隐患）**：反编译 SDK 原生 `CarAudioRecorder` 确认：当 `channelConfig=12`（立体声参数）且 `setSupportStereoRecord(false)` 时，SDK 原生并不是录 16kHz 立体声，而是**采样率 ×2（32kHz）、按单声道（`CHANNEL_IN_MONO`）建 `AudioRecord`**——32k 单声道 PCM 的字节流交错后恰好对应手机端 16kHz 立体声 L/R。本版自研录音器建轨参数完全复刻这一规则，让上行 PCM 字节流布局与原生一致，Speex AEC 也支持 16kHz/32kHz 对应处理（帧长与 600ms 滤波窗随采样率自动缩放）。
- **通话开麦前预置 `AudioManager.mode=MODE_IN_COMMUNICATION(3)`**：0.9.32 普通电话实测开麦时 `mode` 仍为 `0`（比 SDK 设 mode=3 早约 200ms），可能导致高通底层按普通麦路径而非通话语音路径开流；现建 `AudioRecord` 前先切到通话模式。
- **严格对齐 `sendMicRecordData` 数组长度并增加上行 2 秒电平诊断**：SDK `sendMicRecordData` 内部把整个 `data` 数组 `put` 进 `size*2` 字节缓冲（数组长度必须严格等于 `size`，否则部分读会溢出异常）；现按实际有效样本数截取刚好长度的数组传入并检查返回值。同时上行按 **20ms 小块** 读取发送（避免大块攒包抖动），每 2 秒打印一行 `原始峰值 / AEC后峰值 / 发送OK失败数 / Speex参考统计`，后续一眼可判麦有声无声与 SDK 是否收包。

# QPlay 0.9.33（iCAR03 fork）— 2026-12-31

- **紧急修正 0.9.32 通话下行队列读写断开（听不到对方声音）**：0.9.32 只替换了 `PlayThread.mPcmQueue`（播放读取端），未同步替换 `AudioPlayerV2.mInputDataQueue`（`AudioPlayerV2.write()` 写入端；PCM 模式下二者在构造器里原本指向同一队列），导致数据写进旧队列积压（实测 315 块缓冲）、播放线程在新队列空等。本版把 `mPcmQueue` 与 `mInputDataQueue`（若有解码器还包括 `AudioDecoder.mOutputDataQueue`）统一指向同一个 `CarLinkCallAudioQueue` 实例，并清空旧队列残余。
- **修正 Speex 参考游标在断流时超前写入位置**：参考不足补零时游标原先按整帧前推，导致长时间无参考后 `ref_r` 远超 `ref_w`（实测 `refBacklogMs` 显示负五万多毫秒），后续新参考到达也会被错读为零。改为只前进实际消费的样本数（保证 `ref_r <= ref_w`），参考一到立即被消费；同时修正参考重采样进位缓存边界拷贝。

# QPlay 0.9.32（iCAR03 fork）— 2026-12-31

- **CarLink 普通电话/微信电话「延迟 + 对方听到回音」根治**：
  - **下行通话队列积压治理（治延迟）**：实车日志显示 SDK 通话播放器内部 `mPcmQueue` 在普通电话（16k 单声道）和微信电话（48k 立体声）下均长期积压约 **1.4～1.5 秒** PCM（`play faster when remain data: 45056`）。SDK 想用 `AudioTrack.setPlaybackParams(1.2x)` 加速追平，但通话走车机外部 DSP 总线（Phone Bus），硬件时钟恒为 1.0x，积压永远消化不掉。新增 `CarLinkCallAudioQueue`（继承 SDK `AudioQueueManager` 并按运行时虚分派覆盖队列接口），在 SDK 音频线程把通话播放器的 `mPcmQueue` 替换为本队列：队列积压超过 **120ms** 时用非阻塞 `poll()` 丢弃最老片段（绝不卡播放线程），只保留最新实时语音。
  - **Speex 软件 AEC 取代失效的车机平台 AEC（治回音）**：实车取证发现 Java 层 `AcousticEchoCanceler.create` 恒返回 null（同 session 已被策略层占用 AEC 描述符），而真正采集麦克风的输入线程（与车机 `com.tencent.supercar:speechserver` 共享的 16kHz 6 声道线程）在 AudioFlinger 上为 **`0 Effect Chains`**——上行实际上没有任何回声消除，所以「对方听到自己的回音、我方听着正常」。本版内置 BSD-3-Clause 许可的 **SpeexDSP** 原生库（`libqplayaec.so` + 自研 JNI `CarLinkSpeexAec`），从被接管的下行队列处直接提取 PCM 参考（16k/48k、单/立体声统一转 16kHz 单声道），在麦克风上行用 Speex 双路径 AEC（600ms 滤波尾窗，16kHz）实时消回音；同场会话内手机短暂开关麦只重对齐参考游标、**保留已收敛的滤波权重**。
  - 补齐 `icar-sdk-stubs.jar` 中 `AudioQueueManager` 的真实构造与方法签名（原来是无参占位构造器且缺 `putData`/`release`，直接继承运行期会 `NoSuchMethodError`）。新增 `CarLinkCallAudioQueueTest` 单元测试。

# QPlay 0.9.31（iCAR03 fork）— 2026-12-31

- **修复 CarLink 无线一打电话就退出投屏（实为应用崩溃闪退重启）**：0.9.30 实车 `dropbox` 抓到 `UCarAudioManager.handleMicRecordRequest` 抛 `NullPointerException`（`mAudioRecordListener.onStartRecorder` 对象为 null）。根因是 SDK 的 `mUCarAudioManager` 在 `adapter.init()` 内部才创建（每次重 init 还会换新实例），`UCarAdapter.registerAudioRecorderListener` 在管理器为空时**静默丢弃**注册；0.9.30 在 init 前注册并把「已注册」标记置真，`onInitSuccess` 时的自愈挂载被幂等判断跳过，导致监听从未真正挂上。本版改为：反射复核 SDK 当前 `UCarAudioManager` 实例及其 `mAudioRecordListener` 字段确实指向本实例才视为已挂接；在 `onInitSuccess`、连接进度/状态回调、电话状态回调以及 3 秒心跳守卫中持续自检重挂，杜绝通话开麦空指针。
- **压制 `UCar_AOAHostSetup` USB 扫描刷屏污染诊断日志**：实测 SDK USB 检测开启时 `AOAHostSetup` 每 0.5s 打印一轮 USB 枚举详情（约 3300 行/分钟），几分钟内把 `DiagnosticJournal` 4MB 持久化日志与 logcat 里的有效断连/通话记录全部挤掉。本版将其归入 `noiseKind` 计数类（debug 逐条模式也跳过入 `DiagnosticJournal`，原始行仍保留在 `LogExporter` 连续落盘文件中）。

# QPlay 0.9.30（iCAR03 fork）— 2026-12-31

- **修复 CarLink（ICCOA）通话回音（普通电话/微信电话）**：
  - **电话焦点改为车机 `wechatcall` 标签（`usage=2, contentType=4`）**：车机 `mb_audio_config.xml` 中普通电话 `call`（`contentType=1`）与语音唤醒常驻焦点 `vr_mic`（`usage=15`）在混音矩阵里互相 PAUSE/REJECT，通话中 `vr_mic` 重申请导致 QPlay 电话焦点频繁收到 `LOSS_TRANSIENT`，触发 SDK 把 `AudioManager.mode` 打回 `0` 并暂停通话音轨；`wechatcall` 与 `vr_mic` 双向均为共存。播放侧保持 `(2,1)` 共享 session 供 AEC 参考，电话槽不再换自定义声道（避免新 AudioTrack 换 sessionId 断开 AEC 参考）。
  - **自研麦克风采集 `CarLinkCallAudioRecorder`（`setUseCustomAudioRecord(true)`）**：替代 SDK `CarAudioRecorder` 只 `interrupt()` 不 `stop()`、旧线程退出异步释放 AEC 误拆新录音 AEC 效果链的实现；同参数重复启动幂等跳过保证 AEC 持续收敛，停止先 `AudioRecord.stop()` 再释放，锁定车机内置麦防漂到蓝牙 SCO，通话挂 `AcousticEchoCanceler` 并记录 AEC/路由/session 诊断日志。
  - **通话期间禁止自持媒体焦点抢焦点**：修复 `silentFocusListener` 收到 `AUDIOFOCUS_GAIN` 也误清 `silentFocusHeld` 的 bug，自持静默焦点与「焦点收回」逻辑增加通话/`AudioManager.mode` 守卫并在通话焦点获得时立即归还，避免焦点栈残留 media GAIN 引发车机 DSP 在媒体/蓝牙电话间来回切源。
- **修复 CarLink 有线/无线模式串连 + USB 有线驱动 `libusbio.so` 加载失败**：
  - **严格互斥**：UI 选「有线」档时，底层所有无线广播门禁（自动重播、配对码看门狗自动刷新、5 秒/30 秒兜底 BLE 广播、`refreshPairing`/`reAdvertise`/`startFallback`/`resumeLink` 及断连补播）一律直接看纯偏好 `usbLinkPreferred()`，不再受 `libusbio` 加载状态影响；有线档拒绝一切非 USB（`getConnectType != 2`）通道连入并主动 `disconnect()`，保持无线静默并弹 Toast 告知驱动状态。
  - **修复 arm64 `libusbio.so` `invalid shdr offset/size: 224628/1536`**：`patch_libusbio_hash.py` 补 `DT_HASH` 后未把 ELF 节头表偏移 `e_shoff` 按 `Elf64_Shdr`（8 字节）对齐，触发 Android linker 拒绝 `dlopen`；脚本已修复对齐并新增 `--realign-shdr` 原地修复能力，`jniLibs` 中 arm64 库已对齐（`e_shoff=0x36d78`），现在「有线」档可真正走 AOA USB。
- **debug 版默认全量日志**：`BuildConfig.DEBUG` 下 `AppLog` 强制放开 `VERBOSE`（忽略已保存的精简级别），`exporterLogLevel` 默认 `VERBOSE`、连续采集默认开启；`SdkLogCapture` 与 `ProtocolLog` 显式带 `*:V` 覆盖车机 `persist.log.tag` 压制，且 debug 下 `SdkLogCapture` 不做 `noiseKind` 降噪、不聚合、不限每秒 40 行（除 `OPENHU` 自身日志外逐条入 `DiagnosticJournal`）；`LogExporter` 常驻采集限定 `--pid=本进程` 避免 VHAL/框架噪声并支持无限重启、单文件上限放宽至 64MB，`DiagnosticJournal`/`DiagnosticReport` 容量放宽到 10 万行。正式版精简策略完全不变。

# QPlay 0.9.29（iCAR03 fork）— 2026-12-31

- **「检查更新」改静默，国内优先 + 15 秒总截止**：手动点击不再弹不可取消的「正在检查更新」模态进度框（不挡设置页其他按钮），改为后台静默检测、结束才 Toast/弹升级窗；清单顺序调整为 03 商店 CNB → R2 → GitHub（单请求 3s 连接 / 8s 读取，整轮 15s 收口），冷启动与手动点击撞车时复用同一轮结果，不再误报「检查失败」。
- **修复旧数据源兜底路径的 sha256 404**：Gitee Releases 的 `.sha256` 文件随 Release 资产上传，仓库已不再落盘 `releases/` 目录；`GiteeHtmlSource` / `GiteeApiSource` 的 `sha256Url` 从 `raw/master/releases/<file>.sha256` 改为同 tag 的 Release 资产直链 `releases/download/<tag>/<file>.sha256`（Gitee 上已验证 200）。0.9.28 清单内联 sha256 不受影响，本版保证在 GitHub + R2 + CNB 全部不可达回退旧 Gitee 网页/API 时也能完成校验升级。

# QPlay 0.9.28（iCAR03 fork）— 2026-12-31

- **更新检测改走官方更新清单（`latest.json`）**：新增 `ManifestSource` + `UpdateManifest`，按顺序读取 GitHub Release 最新清单 → 03 APP 商店 R2 清单 → CNB 清单；清单条目必须同时匹配**当前包名 `com.qplay.app` 与签名证书指纹 `3464200a…`** 才会提示更新。换了包名/证书的 fork（如 DPCar）在官方清单里查不到自己，直接判「未登记客户端」静默放弃，不再回退解析 Gitee Releases 网页拿到 QPlay 官方包；只有清单整体不可达时才回退旧网页/API 数据源。
- **清单内联 sha256 + 信任域扩展**：清单直接带 64 位 sha256，下载后不再额外请求 `.sha256` 文件；`UpdatePolicy` 信任域新增 `github.com` / `raw.githubusercontent.com` / `download.9.9studio.fun` / `cnb.cool`（仍拒绝仿冒后缀），并保留安装前 `SignatureCheck` 同签名复核。
- **发布端预检脚本 `tools/make_update_manifest.py`**：只有包名 `com.qplay.app`、官方证书、v2 单签名、非 debuggable 的 APK 才能生成清单；CI 在发版时生成 `latest.json` 并随 GitHub/Gitee Release 一并上传。

# QPlay 0.9.27（iCAR03 fork）— 2026-12-31

- **捐助名单新增两位**：Xxiner（2026-12-25，5 元）、鑫森（2026-12-26，3 元），同步到应用「关于」页、中英文 README 与官网中英文页。
- **重新上架 03 APP 商店**：在架版本由 0.8.3（versionCode 114）更新为 0.9.27（166），补齐 0.9.4～0.9.26 的全部更新。

# QPlay 0.9.26（iCAR03 fork）— 2026-12-30

- **CarLink（ICCOA）多声道分离默认开启**：音乐、导航、通知、电话在协议线上本就按 `AudioType` 分开推流（57229 端口 20 字节帧头 `methodIndex` 携带类型），SDK 也按类型各建一条 `AudioTrack`。本版把各音源的**播放用途**真正拆开：音乐 `USAGE_MEDIA`（保持不变）、导航 `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE(12)`、通知由媒体用途改为 `USAGE_NOTIFICATION(5)`、铃声改为 `USAGE_NOTIFICATION_RINGTONE(6)`、电话改为 `USAGE_VOICE_COMMUNICATION(2)` 并用独立焦点键 `"2_2_1"`（旧版通话返回 null 与音乐共用 `"1_1_2"` 焦点键；`focusGain` 避开音乐一次性闩）、语音助手固定 `USAGE_ASSISTANT(16)` 且不再跟随 `miauto_nav_usage` 覆盖。
- **「导航播报时压低音乐」应用侧软压低（默认开）**：ICCOA SDK 对 `-3`（允许压低）只打日志不降音量，本版在 SDK 音频线程上每 200ms 检测导航 TTS 轨播放头是否推进，确认真的在发声时直接把音乐 `AudioTrack.setVolume` 降到 **0.3**（句间停顿 0.45s 内保持，播完恢复 1.0），不动系统音量、不依赖车机 `audio_policy`（手机当车机也能直接听出压低）。
- **设置根页新增「声道设置」页**：CarLink 可开关多声道分离（关闭即完全退回旧逻辑）、为音乐/导航/通知/电话各选「自动」或 **1～20 号**老式流类型声道（编号同 HiCar / DiPlay；选号后用老接口 `new AudioTrack(N, ...)` 在 SDK `play()` 前无竞争换入 `mTrack`，无需新增 dex 补丁，系统拒绝时回退原轨）；HiCar 区集中展示音乐/导航声道与多总线开关（与首页 HiCar Tab 同一偏好）；CarLife / CarPlay 默认已分轨，页面附说明。
- **OPPO / 一加 Car+ 前置条件与实机验收**：Car+ 侧必须把投屏设置里「声音与小布助手 → 声音音量调节方式」设为「**单独调节**」（并允许播报时压低音乐），否则 Car+ 在手机上就把地图导航混进 `STREAM_CAST_MUSIC`。已在 Redmi K20 Pro（车机端）+ 一加 15（Car+ 17.33.2）实机验证：音乐(`usage=1`)/导航(`usage=12`)/铃声(`usage=6`)/通话(`usage=2`) 四声道独立分轨、播报自动压低与恢复、手选 3 号声道老接口换轨均通过；普通消息弹出通知留在手机端不干扰车机。完整协议与 Car+ 反编译分析见新增文档 `docs/CarLink多声道分离与Car+协议分析.md`。
- **包含未单独发版的 0.9.22 首页建网提示**：首页 CarLink 建网 Tab 下方按选中方式显示前提提示（WLAN 直连：开手机/车机 WiFi、关两端热点、车机与手机蓝牙配对；车载热点：完整热点使用指南），下方 `hotspot_notice` 只保留状态句不再重复拼接。

# QPlay 0.9.21（iCAR03 fork）— 2026-12-30

- **CarLink 投屏分辨率新增「自定义」档（宽 × 高）**：首页分辨率分段与 CarLink 模式设置都可切到「自定义」，弹窗填宽/高（默认 1920×720，范围 320–3840，自动向下取偶），例如 1920×720 可对齐 8:3 车机屏；只影响报给 ICCOA SDK 的投屏画布，不影响 QPlay 应用界面（启动页/首页），解决竖屏画布被铺到横屏导致的拉伸；改档走 `reinitForResolution()` 重建 SDK，下次连接生效；取消/非法输入回退原档位。
- **设备信息报告新增 `castRes` 一行**：显示当前投屏分辨率档（2K / 1080p / 720p / 自定义 宽x高），分诊画面拉伸时先看这行。

# QPlay 0.9.20（iCAR03 fork）— 2026-12-29

- **「设备信息和日志 → CarLink」页签也弹提示**：点 CarLink 日志页签时独立弹一次「无线 CarLink 已验证正常、无需反馈，无法使用请升级车机或更换手机，目前只接收 CarLife / CarPlay / HiCar 日志」，与首页切档的提示各记一次、互不顶掉；报告顶部的 `carLinkFeedback` 行同步保留。

# QPlay 0.9.19（iCAR03 fork）— 2026-12-29

- **设备信息页签顺序与首页一致**：`DeviceInfoReport.Page` 改为 `CarLife / CarLink / CarPlay / HiCar`，默认页同步改为 CarLife。
- **切到 CarLink 时一次性提示不再接收 CarLink 报障**：说明无线 CarLink 已验证正常、无需反馈，无法使用请升级车机或更换手机，目前只接收 CarLife / CarPlay / HiCar 日志；同时 CarLink 报告顶部与页头带上 `carLinkFeedback` 一行结论，便于群内直接按日志分流。

# QPlay 0.9.18（iCAR03 fork）— 2026-12-29

- **首页模式卡顺序与默认档调整**：2×2 模式卡改为第一行「CarLife+ / CarLink」、第二行「CarPlay / HiCar」，CarLife 放到左上第一个；新装/未选过模式的默认档从 CarLink 改为 CarLife+（已保存过选择的车机不受影响）。CarLife+ 无线与有线都已打通，把用户默认引导到 CarLife，减少 CarLink 的无效报障。

# QPlay 0.9.17（iCAR03 fork）— 2026-12-29

- **HiCar 外置 USB 蓝牙（第一版，默认关）**：`third_party/openhc` submodule 升到 `6ff5a11`（0.4.0-android6），引入上游 `platform/usbbt` 用户态 HCI/L2CAP/SDP/RFCOMM/ATT 协议栈（支持 CSR8510 / Realtek / Broadcom / MTK dongle）。移植 app 层 `UsbBluetooth`、`ExternalBluetoothBootstrap`、`BluetoothChannel`、`UsbBtLinkKeys` 到 `com.qplay.hicar`；`ReconnectBeacon` 支持 dongle 发 BLE 广播，`WirelessController` 的 RFCOMM 监听/主动拨号、车机身份地址、手机连接事件按通道切换；`usb_device_filter.xml` 合并 4 个 dongle VID；HiCar 无线页新增「使用外置 USB 蓝牙」开关与 dongle 状态/地址/配对信息弹窗。外置模式下系统蓝牙开关与手填地址不再生效，切换通道时清掉旧通道的已连手机/手填地址/链路密钥（信任库保留）。此版需插 USB 蓝牙 dongle 实机验证，默认不影响原有内置蓝牙路径。

# QPlay 0.9.16（iCAR03 fork）— 2026-12-29

- **离线二维码精简报告不再把分区日志裁到 5 行**：诊断页已按 CarLink / CarLife / HiCar / CarPlay 分区，点哪个分区就只收哪一路日志，因此 `CompactReport` 对「最近日志」改为最多保留 40 行（与 `DeviceInfoReport.LOG_TAIL_LINES` 一致，只做相同正文去重标 xN），彻底解决 HiCar `PEER_TEARDOWN` 这类排障现场被裁掉前 35 行的问题；CarLink 全进程 journal 仍保留 5 行速览，二维码容量上限 8 张不变。补单测钉死分区日志行数。

# QPlay 0.9.15（iCAR03 fork）— 2026-12-29

- **修 Android 5.1 / API 21~22 诊断报告进程位数误判**：`ProcessBitness` 原先只靠读 `/proc/self/maps` 判断 `/lib64/libc.so`，在 E01 / Android 5.1 上读不到便回落 32 位，导致 64 位进程 + arm64 库被误报 `process64=false` / `bitnessMatch: MISMATCH`（同一份日志的 `usbioLoad` 却从 `lib/arm64/libusbio.so` 加载，自相矛盾）。现改为优先反射 `dalvik.system.VMRuntime.is64Bit()`，再以 `/proc/self/maps` 与 `applicationInfo.nativeLibraryDir` 兜底，诊断与崩溃报告两处统一传入 `nativeDir`。
- **设备信息报告新增 `wirelessVerdict` 一行结论**：把「API<23 低于无线最低要求 / Wi-Fi 射频关闭 / 蓝牙关闭」三个硬前提合成一眼可读的判定，便于 QQ 群按日志直接分诊 10003 失败，不再对着反复重试的无线错误码排错。

# QPlay 0.9.14（iCAR03 fork）— 2026-12-29

- **修 0.9.13 回归：arm64 车机 `libusbio.so` 节头损坏导致 USB 有线不可用**（Android 10 报 `dlopen failed: libusbio.so has invalid shdr offset/size: 22`，报告里 `usbio=FAIL` → 有线档降级不可用）：
  - 根因：`tools/patch_libusbio_hash.py` 给 ELF64 补 SysV `DT_HASH` 后平移节头表时，把 `sh_offset` 按 4 字节写到了错误字段（写进 `sh_addr`、`sh_offset` 未更新），Android 10+ 链接器校验节头直接拒绝加载；5.1 及更早的 bionic 不校验节头所以当时未暴露。
  - 修复：按 ELF64 8 字节字段与正确偏移（节头 +24）更新 `sh_offset` / `e_shoff`，从 v0.9.12 原始库重新生成 `arm64-v8a/libusbio.so`；`tools/check_native_libs.py` 增加节名表可解、非 NOBITS 节在文件内、非 ALLOC 节 `sh_addr==0` 校验，可拦住同类回归。
- **设备信息和日志页补齐「CarLife」分页**：显示当前通道（无线 / USB 有线）、会话状态（active / connected / waitingVideo / progress / status）、蓝牙 HFP 唤醒状态与候选手机、本机 Wi-Fi 地址、无线前提提示，以及最近 CarLife 日志（`CarLifeManager / CarLife+ / CarLifeBt`）。
- **反馈方式明确为只接受日志**：设备信息页说明改为「复制全部 / 分享 / 扫码」发日志、不接受截图；崩溃报告页标题同步说明，并新增「复制日志」按钮（原来只让用户截图）。
- **设备信息和日志页增加反馈 QQ 群号**：页面顶部醒目显示「反馈 QQ 群：1135896563（只接受日志，不接受截图）」，CarLink 页报告与其它分页页头也带上群号，避免用户不知道往哪里反馈。

# QPlay 0.9.13（iCAR03 fork）— 2026-12-29

- **CarLife+ 无线投屏打通（实车验证：Redmi K20 Pro 车机 + 一加 15 ColorOS 17 / Car+ 17.33.2）**：
  - **蓝牙 HFP 唤醒**：OPPO / 一加 Car+ 的「无线自动连接」只由经典蓝牙事件触发（`BluetoothConnectionReceiver` 收到 HEADSET 连上后按车机蓝牙 MAC 查 `auto_connect_data`，命中才拉起 CarLife+ 引擎监听 7240 组）。新增 `CarLifeBtPresence`：车机侧模拟 HFP 免提端连接已配对手机（HFP AG `0000111f`，回退 HSP AG `00001112`），完成最小 SLC（AT+BRSF / CIND / CMER / CHLD / CLIP）并每 20 秒保活，手机 Car+ 随即自动启动 CarLife+，车机扫到 7240 即建链。
  - **首次手动、之后自动**：`auto_connect_data` 只会在一次成功的**无线** CarLife+ 连接后写入（USB 有线连接不保存）。首次需满足：手机与车机蓝牙已配对、手机与车机在同一局域网（同一 Wi-Fi 或任一方开热点均可）、手机已装百度 CarLife+ 组件，并在手机「Car+ 车联 → 连接车辆 → 无线连接 → 百度 CarLife+」里手动点一次连接；之后仅靠蓝牙 HFP 触发 + 同局域网即自动连上并自动进入投屏。
  - **画布与触控**：首页发起无线会话时按真实屏幕尺寸上报 0x18007（不再落到 16:9 兜底值，修自动连接两侧黑边）；投屏页改为上报整个宿主区域尺寸而非 letterbox 后的 SurfaceView 尺寸；触摸坐标由窗口坐标换算为 SurfaceView 本地坐标（修 letterbox 后点「暂停播放」命中「上一曲」、点「下一曲」命中「暂停播放」）。
  - **自动进入投屏**：7 条通道全通、等待推流（`waitingVideo`）时即提前打开投屏页绑定 Surface，修「无 Surface 解不出首帧 → connected 永不为真 → 自动打开投屏卡死」；投屏页打开时若会话已在跑不再重复 `startConnect` 重启刚建好的通道；用户主动按返回回首页后不再自动弹回，点「打开投屏」或「连接」才回投屏页。
  - **旋转显示**：每次旋转同步首页与投屏页方向（修第一次旋转后投屏方向被写死）；CarLife 会话在跑时先断开、待界面按新方向重建后按新画布重新连接；投屏页方向变化时以新宿主尺寸重新协商、必要时整段重连；修方向比较在尺寸已被覆盖之后取值导致重连判断永不触发的 bug。
  - **首页交互**：CarLife 档按钮改为第一行「连接」「断开连接」（会话在跑时「连接」置灰防误点），第二行整行「打开投屏」；CarLife 档隐藏无用的「热点设置」入口并更新无线提示文案。

- **修 Android 5.1 arm64 车机 USB 有线 `libusbio.so` 加载失败**：`arm64-v8a/libusbio.so` 此前只有 GNU hash、缺 SysV `DT_HASH`，5.x bionic 报 `empty/missing DT_HASH` 导致有线档不可用。扩展 `tools/patch_libusbio_hash.py` 支持 ELF64（同时兼容原有 ELF32 路径），给 arm64 版补 SysV 哈希表并过 `check_native_libs.py` 体检。
- **修 API<23 进程位数误判**：`Process.is64Bit()` 是 API 23 才公开，此前把 4.4/5.0/5.1 一律按 32 位算，导致 5.1 arm64 车机诊断报告把「64 位进程 + arm64 库」误报成 `bitnessMatch: MISMATCH (进程位数与 so 位数不一致)`。新增 `ProcessBitness`（API 21/22 读 `/proc/self/maps` 判断 `/lib64/libc.so` / `libart.so`）并统一替换诊断与崩溃报告的位数字段。
- **新安装默认 CarLink 有线 + 首次切无线一次性前提提示**：全新安装首次启动显式写 `usb-link-preferred=true`（老用户升级不静默切档）；第一次切到 CarLink / CarLife / HiCar / 车载热点任意无线档时弹一次提示，说明「最低系统版本需大于 5.1、车机须具备 WiFi 直连与蓝牙 / BLE 广播能力，不支持请勿反馈，请改用 USB 有线」，减少老车机无效报障。

# QPlay 0.9.12（iCAR03 fork）— 2026-12-28

- **修 32 位 5.1 / 6.0 / 7.x 车机 `libusbio.so` 加载失败（有线档不可用）与跨版本互斥问题**：
  - 根因：ICCOA 原生库把 `__aeabi_memcpy` / `__aeabi_memmove` / `__aeabi_memclr` / `__gnu_Unwind_Find_exidx` 等符号钉在 `libc.so` 的 `LIBC_N` 版本节点（Android 7.0+ 才有）；旧版把版本索引改成 `LIBC` 反过来会让 7.0+ 全部 dlopen 失败（0.6.3 曾因此回滚）。
  - 现改为**去掉版本绑定**（versym = `VER_NDX_GLOBAL`，摘掉 `LIBC_N` verneed 项），等价于 `APP_PLATFORM=android-23` 编译，一份 so 同时兼容 4.4 / 5.1 / 6.0 / 7.0 / 7.1 / 8+，不再互斥。修补 `armeabi-v7a/libusbio.so`（7 个符号）、`armeabi-v7a/libovmsink.so`（9 个）、`arm64-v8a/libovmsink.so`（1 个 `__write_chk`），新增 `tools/patch_libusbio_verneed.py`（ELF32/64 通用 + 校验）。
  - `tools/check_native_libs.py` 增加符号级 `LIBC_N` 回归校验；`DeviceInfoReport` 的 `usbioLoad` 失败行补上真实异常信息，便于定位缺哪个符号。
- **修 Android 4.4 启动崩溃**：`item_mode_card.xml` 的 `android:tint` 引用 ColorStateList 在 API<21 被当成 int 颜色解析，报 `NumberFormatException: Invalid int: "res/color/qp_mode_tile_icon.xml"`；改用 `app:tint` 后 4.4 启动正常。
- **手动档位误配提示**：手动选「老车机（Android 4.x Dalvik）」但系统 API≥20 时，设置页副标题红字警示、选择弹窗与选中后确认框说明「默认走 USB 有线并停止 BLE 广播、未插线将连不上」，完整报告加 `profileWarning`、精简报告加 `warn:` 行（无误配零字节开销）。
- **SDK 日志采集退避重启**：低端车机 `logcat` 子进程反复被杀时，重启间隔由固定 3s 改为指数退避（3→30s 封顶），避免半分钟烧光 8 次重启额度导致 SDK 建组证据缺失；启动行去掉可变的「第 N 次」以便精简报告合并，中断行带 exit 码，设备信息报告 SDK 现场节纳入采集中断/停止关键字。

# QPlay 0.9.11（iCAR03 fork）— 2026-12-27

- **视觉体系统一（借鉴 DPcar Bento 设计语言，保持 QPlay 品牌与功能不变）**：
  - P0 派生色令牌：`values/diauto.xml` 与 `values-night/diauto.xml` 成对补齐 `da_card_soft` / `da_accent_soft` / `da_seg_bg` / `da_seg_btn_on` / `da_pin_bg` / `da_pin_border` / `da_chip_bg` / `da_val_bg` / `da_divider` / `da_hero_end` / `da_input_bg` / `da_radio_border` 与 `da_light_status_bar`；`AppTheme` / `SplashTheme` 的窗口背景、主色、状态栏全部改绑 `da_*`，消除深浅色切换死角。
  - P1 组件样式：新增 `QpSegButton` / `QpToolbarTitle` / `QpPrimaryBtn` / `QpGhostBtn` 与对应 color 状态选择器、drawable 组件；首页 4 种模式改为 2×2 `item_mode_card`，整行通过 `duplicateParentState` + `isSelected` 联动图标底、标题、副标题与单选圈，保留原有 `mode_*` ID 与交互逻辑。
  - 首页分段开关统一为「浅灰槽 + 选中白底蓝字」样式，主操作按钮区分主/次层级，配对码增加胶囊底色。
  - **ADB 端口不再编造 5555**：`AdbPort.resolveOrNull()` 只认 `service.adb.tcp.port` / `persist.adb.tcp.port` 里真实读到的端口；Android 11+ 无线调试动态端口普通应用读不到时，首页仅显示车机 IP（标题也收成「车机 IP」），设备信息报告与精简报告同步不再出现假的 `adb=5555`。
  - **恢复「按键映射 / 方控」设置入口**：0.9.2 清理孤立旧 `SettingsFragment` 时连带丢了该入口（`KeymapFragment` 与 `CheryCanKeyBridge` 代码一直在），现于设置根页恢复卡片并补导航 action。

# QPlay 0.9.10（iCAR03 fork）— 2026-12-27

- **离线日志二维码：扫第一张即进解码页，页内直接扫码 / 传图续扫**：
  - 解码页 `qr.html` 新增「扫码」按钮（页面内摄像头扫码：Chrome 走 `BarcodeDetector`，不支持的浏览器自动加载 `third_party/jsqr/jsQR.js` 兜底）、「上传二维码图片」（可一次多选）与「手动粘贴」；每收到一张就更新进度条和「还差第 X 张」，全部齐了自动合并、CRC 校验、解码。
  - 解码页按固定格式渲染日志：`key: value` 字段行 + 缩进续行（崩溃堆栈 / 日志）分块展示，`OK/SUCCESS` 绿色、`FAIL/MISSING/MISMATCH` 红色；旧版 `QRPLAY:` 码仍按原文展示。
- **离线码改用精简报告（`CompactReport`）**：只保留有效字段（state / app / sys / hw / abi / ble / wifi / compat / usb / crash / log / sdk），丢掉 bleHint / wifiHint / hint / next / logDir / note / 结论速记等教程文案；崩溃只留异常行 + 3 帧堆栈，日志按「同一句」去重标 `xN` 只留最近 5 条。K20 Pro 真实报告 7785 字节 → 2053 字节 → deflate 后 **2 张二维码**（每张约 1000 字符，ECC M V26）；CarPlay / HiCar 分页退化为 `session:` / `log:` 两段。
- **日志降噪（去掉真正不该有的重复）**：
  - `CheryCanKeyBridge`（iCAR03 私人车型方控适配）的所有日志改走专属 logcat tag `CheryCan`，**不再进 AppLog / 诊断日志 / 设备信息报告 / 离线二维码**；同时删掉重复的 `CarLifeManager.state` 订阅（每次状态变更调两遍 `refresh`、同一毫秒写两行日志），`bindService` 失败后 30s 内不再重试。实测旧版「CheryCan: 绑定 CAN 服务 => false」一条刷了 6463 行，占 1.75MB 诊断日志的 34.6%。自己车上仍可用 `adb logcat -s CheryCan` 看方控嗅探记录。
  - debug 包不再开局常驻 `*:V` 全量 logcat 采集（每次重启生成一份互相重叠的 HUR_Log，约 70% 是 InsetsController / ImeTracker / WindowManager / libc 等安卓框架噪声），保留首页「导出全量日志（debug）」按需抓取。
  - 「Last crash」只统计**当前版本**的崩溃并附堆栈，历史版本文件（如 0.7.18 的旧堆栈）单列一行，不再让人误以为当前版本还在崩；精简报告里未开 HUR_Log 文件捕获时明确标 `log: journal ...`，不再出现「log: none」下面却跟着日志行的自相矛盾。

# QPlay 0.9.9（iCAR03 fork）— 2026-12-27

- **修离线日志二维码扫不出来 / 扫第二张才回到 HTML 页**：
  - 根因：旧版每张码塞 2800 字符（QR Version 40，177 模块，ECC L），在车机横屏弹窗里只渲染到约 2~3px/模块，手机相机扫不动；最后一张因短一截反而能扫开，但页面缺前面的码，看起来就是「扫第一张没反应、扫第二张回到 HTML」。另外原弹窗在横屏车机上高度溢出，底部「上一张/下一张/关闭」按钮被挤出屏幕。
  - 单张码数据段降到 ≤1000 字符并**均衡分片**（URL ≤ ~1060 字符，ECC M 下 Version ≤ 26 / 121 模块）；扫码弹窗改为全屏自适应（横屏：二维码占满左侧高度、说明与按钮收进右侧栏；竖屏：二维码在上、按钮在下），二维码按屏幕短边取最大方形，每模块 6~8px。
  - 每张码附带整包 CRC32 校验（Base36，7 位，可选后缀，旧版解码页与旧版码均兼容）；`qr.html` 拼完后校验，混轮/缺张/截断会明确提示并清空重扫。
  - `qr.html` 去掉了 TextDecoder / TextEncoder / Map / Array.fill / async 等新语法依赖，改用纯 JS UTF-8 解码与 CRC32，老安卓 WebView 也能用；无 hash 打开时也会显示已有扫码进度。

# QPlay 0.9.8（iCAR03 fork）— 2026-12-27

- **修 4.4 / 5.1 车机打开即崩（运行库回归）**：
  - `armeabi-v7a/libusbio.so` 的 SysV `DT_HASH` 重新生成：0.9.4 手工补的 hash 表把空 bucket / 链尾写成了 `0xFFFFFFFF` 而不是 `0`，且 hash 表尾部没被 PT_LOAD 覆盖；Android 6.0 之前 bionic 只认 SysV hash，dlopen/查符号时按 `chain[0xFFFFFFFF]` 越界读直接 SIGSEGV。现已按 GNU ld 语义重建（空 bucket / 链尾都写 0，不再用 `0xFFFFFFFF`），并补齐 `.bss` 零填充避免映射错位，自带校验脚本 `tools/patch_libusbio_hash.py`。
  - `arm64-v8a/libqatfork.so` 改用 NDK clang `-Wl,-z,max-page-size=16384` 正规链接（保留 SysV+GNU 双 hash）；0.9.7 手工 16KB 重排把首个 LOAD 内容追加错位、动态表/节头全坏，5.x arm64 车机 shim 加载失败、SDK init 直接跳过。`tools/atfork_shim/build.ps1` 已同步，废弃手工重排脚本。

# QPlay 0.9.7（iCAR03 fork）— 2026-12-25

- **诊断页改名**：「查看设备信息」→「设备信息和日志」，入口、标题与首页报障引导同步更新。
- **离线日志二维码重构**：改用 raw deflate(level 9) + Base32 + 自动分片（QrLogCodec，单码容量约提升 3 倍，最多 8 张码覆盖 40KB+ 报告）；二维码指向仓库 Pages 上的纯前端解码页 `qr.html`，手机扫码即在本地还原日志全文并一键复制发群，不需要手机连车机网络，日志不上传服务器；兼容旧版 `QRPLAY:` 格式，`tools/decode_qrplay.py` 支持多片自动拼回。
- **按钮等高**：诊断页五个操作按钮固定 56dp、单行、去除默认垂直 inset，消除换行导致的高低不齐；扫码弹窗新增多码翻页与「复制全部码」。

# QPlay 0.9.2（iCAR03 fork）— 2026-12-21

汇总 0.9.1 之后的全部改动：

- **修 4.4(Dalvik) 启动即崩**：代码用 java.time/stream 但没开 core-library desugaring，API19 类不存在 → NoClassDefFoundError。开启 `isCoreLibraryDesugaringEnabled` + `desugar_jdk_libs:2.0.4`，java.time/stream/Optional 脱糖到 4.1+ 可用。
- **修 4.4 黑屏（API21+ 崩溃）**：`Build.SUPPORTED_ABIS`（API21+）直引 → `AbiCompat`（低版本回退 CPU_ABI/CPU_ABI2），覆盖 IccoaManager.start 日志、CrashCollector 报告拼装（此前报告页也因此弹不出）、FallbackBleAdvertiser、CodecPicker；普通 Button 的 `setBackgroundTintList`（API21+）→ `ViewCompat.setBackgroundTintList`。崩溃收集器提前到 attachBaseContext，报告页附启动标记。
- **修低端车机 CarLink init 超时（#2 Unisoc SC9863A / Android 10「重新打开车机」）**：SDK 的 ShareLink 绑定等待写死 3000ms，慢芯片实测 ~3.15s 才连上 → init adapter failed，兜底广播序列号与 SDK 不一致、手机当成两个会话。dex 补丁把 3000ms 放宽到 10000ms。
- **修 Android 14+ 上 CarLife 初始化异常**：CarLife SDK PreferenceUtil 用 MODE_WORLD_READABLE/WRITEABLE（API34 已移除）→ SecurityException；按 API 分支，34+ 用 MODE_PRIVATE，低版本保留跨进程 flag。
- **CarLife 无线连接更稳**：接上 peer hint 并解析所连 Wi-Fi 网关（车机连手机热点时先探网关，省掉 /24 盲扫）；网关探测重试 3 次 + 常见热点网关（192.168.43.1 / 172.20.10.1 / 192.168.137.1 / 192.168.0.1）兜底。
- **ICCOA 投屏页全屏/边距**：改走 `SystemUI.apply`，尊重「全屏模式」与「屏幕边距」设置（修 issue #5：顶部系统栏不隐藏、触摸整体下移一个栏高）。
- **设备 Profile 层（通用 + TS7 SC7731E）**：设置根页新增「车型选择」（自动检测 / 通用 / TS7），首页底部提示可到设置选择车型。TS7 profile：帧率默认 30、编码默认 H.264、CarLife 默认无线、分辨率档只降不升、锁定配对码、P2P 自愈（启动确保 Wi-Fi + 失败清残留组）、P2P 连续失败自动改用车机热点(AP)。优先级：用户显式设置 > profile 默认 > 通用默认。
- **修投屏 DPI 设置无效**：SDK 的 screenInfo(W_H_dpi) 与 realDpi 都取 UCarConfig.realDpi，原先手动 DPI 只改 dpi 不改 realDpi（手机仍按物理密度算）→ 手动档同步 realDpi。首页 DPI 档位新增「自定义…」：纯数字输入，范围 120–640（SDK 硬校验）。
- **设置页清理**：删除已被取代的孤立旧 SettingsFragment + 导航图 action + 根页无意义的「通用设置」标题。
- **修有线→无线切回时误弹热点配置框**：切回无线统一走 `applyModeVisibility`，只有建网方式是「车机热点」才显示热点名称/密码框。
- **指南文案**：OPPO 无线改为推荐 WLAN 直连（个别车机 WLAN 直连不稳可改用车机热点）；新增车载热点使用指南（先关车机 Wi-Fi → 开热点 → 简单名称/8 位以上密码 → 填进 QPlay；手机不要连该热点也不要填其密码）。
- **首页车机 IP 的 ADB 端口不再写死 5555**：优先读 `service.adb.tcp.port` / `persist.adb.tcp.port`（传统 adb 网络模式），读不到回退 5555；Android 11+ 无线调试的动态端口普通应用读不到，仅能回退（设备信息报告显示 adbPort）。

# QPlay 0.9.1（iCAR03 fork）— 2026-12-21

- **修复部分车机 CarLink init 失败（ccd 证书路径）**：`setCcdFilePath("ccd.data")` 是相对路径，SDK 用 `new File(相对进程CWD)` 判断，老车机（如 Freescale i.MX）CWD 不固定判「ccd file path is invalid」→ init adapter failed。改为启动时把 assets/ccd.data 提取到 filesDir 并传绝对路径，确定可读；兜底广播反射读证书同用绝对路径。

# QPlay 0.9（iCAR03 fork）— 2026-12-20

自 0.8.22 以来的全部改动汇总：

- **Android 5.x 车机投屏**：ICCOA 原生库依赖的 `__register_atfork`（API 23 起）由 NDK 真编译器生成的 no-op shim（`libqatfork.so`）兜底；老车机（联发科 8665 / Midrive M04 等）init 得以跑通、配对码正常发出。
- **首页 CarLink 面板新增「投屏 DPI」快捷控件**：手机按上报的逻辑 DPI 缩放界面，调低排布更密、组件更多（用户反馈原版更紧凑好看）；档位 自动/120/140/160/180/200/240，**改完断开重连即生效**（DPI 变化纳入重协商判定，拆 SDK 完整重 init）。
- **车机广播名改为 QPlay-Car**：dex 常量 `MiAutoCar` 等长替换，手机端设备列表不再显示「米奥特」。
- **删除驾驶设置里的空「显示与性能」入口**（点开是空页、返回失效，且完整设置已有正经入口）。
- **WLAN 直连不再被热点检测拦广播**：热点闸只服务车载热点模式，直连模式检测纯提示。
- **SD 卡读卡器不再弹「要打开来处理」**：USB 过滤器移除万能匹配 class 0。
- **设备信息报告自带诊断**：顶部「拍照速览」速览块 + `sdkInitResult` 字段 + 页脚结论回显，群友拍照即可分诊。

# QPlay 0.8.26（iCAR03 fork）— 2026-12-20

- **改 DPI 后重连即生效（不用重启应用）**：DPI 在 SDK init 时灌进 UCarConfig，重连走的「SDK 已初始化 → 只重播」快路径不会重 init，所以之前改了没感觉。现在 dpiStale() 纳入重协商判定：DPI 变了 → 重连时拆 SDK 完整重 init，新 DPI 当场生效；选档后 Toast 提示「断开重连后生效」。自动档与 init 值按有效 DPI 对比，不会误触发。

# QPlay 0.8.25（iCAR03 fork）— 2026-12-20

- **车机广播名改为 QPlay-Car**：手机端 CarWith/Car+ 设备列表显示的「米奥特」来自注入 SDK dex 里的常量 `Device.getShortName() = "MiAutoCar"`（旧注释误以为已是 QPlayCar）。dex 补丁等长替换为 `QPlay-Car`（长度不变、偏移不动、零结构风险），兜底广播经反射读同一常量自动同步。

# QPlay 0.8.24（iCAR03 fork）— 2026-12-20

- **移除驾驶设置里的「显示与性能」入口**：用户实测点开是空页、返回也回不去（导航到 settingsFragment 的路径在该宿主下坏了）；完整设置从首页底部「设置」进入，该入口冗余，直接删除（入口卡片 + 导航映射）。

# QPlay 0.8.23（iCAR03 fork）— 2026-12-20

- **投屏 DPI 快捷入口上首页**：用户要求跟帧率一样放在启动页 CarLink 面板（无线/有线下面）。首页新增「投屏 DPI（点击调整）」按钮：自动 / 120 / 140 / 160 / 180 / 200 / 240 档位，保存后下次连接生效；设置页「视频」分类的 DPI 条目保留。

# QPlay 0.8.22（iCAR03 fork）— 2026-12-20

- **CarLink 投屏逻辑 DPI 可调**：用户反馈「原版」CarLink 排布更紧凑、组件更多、效果更好——密度由我们上报的逻辑 DPI 控制（手机按它缩放 UI，报得越低越密）。新增设置 → CarLink →「投屏逻辑 DPI」：0 = 自动（车机真实密度，现行为），110..640 手动值；SDK 初始化时读取，重启生效。

# QPlay 0.8.21（iCAR03 fork）— 2026-12-20

- **shim 改用 NDK 真编译器生成（终局修复）**：手工拼 ELF 的路走到头——6.0+ 车机强制加载逐关暴露 e_shentsize=0、缺节头表、W+E 合并段、CFI shadow 崩溃等一串缺陷；M04（5.1）报 CheckPhdr 失败，手工 ELF 无法同时满足两个 bionic。终局方案：装 NDK r26d，用 clang 编译 `tools/atfork_shim/qatfork.c`（5 行 no-op `__register_atfork`）生成标准 ELF（arm64 5040 B / arm32 3536 B），6.0+ 强制加载实测通过。gen_atfork_shim.py 手工生成器退役。

# QPlay 0.8.20（iCAR03 fork）— 2026-12-20

- **修 shim ELF 段对齐全违规（真 bug，不是日志问题）**：手工生成的 libqatfork.so 里 hash 表落在 0xCA（要求 4 字节对齐）、动态段落在 0xDC（要求 8 字节对齐）——bionic 加载器强制检查 p_offset ≡ p_vaddr (mod p_align)，违规直接拒载，所以 Android 5.1 上 `System.loadLibrary("qatfork")` 抛异常、initSdk 第一道门就 return（sdkInitResult 永远是 not started，之前的「加载失败」日志因过滤词没覆盖到一直没显示）。gen_atfork_shim.py 重写：所有段按对齐排布（dynsym 8/4、hash 4、text 4、dynamic 8）+ 对齐填充；加载失败原文（dlerror）落进 sdkInitResult=-3 字段随报告带出。

# QPlay 0.8.19（iCAR03 fork）— 2026-12-20

- **init 链路日志进 journal 区块**：M04 报告 `sdkInitResult=not started`——initSdk 从未执行到 adapter.init()，且 journal 里没有「已加载 libqatfork.so」行（含「SDK init」前缀会被抓到）——指向 `System.loadLibrary("qatfork")` 在 Android 5.1 上抛异常（手工 ELF 被 5.1 链接器拒绝）。journal 区块过滤加宽：qatfork/shim/加载失败/配置构造/getInstance/onInit/启动（ICCOA 全链路行），下轮报告直接显示 dlerror 原文。

# QPlay 0.8.18（iCAR03 fork）— 2026-12-20

- **设备报告页脚回显结论**：小屏翻页拍不全顶部速览块，页脚（--- end of device info --- 前）追加一行 `[结论速记] sdkInitResult=… | advertiseArmed=… | transport=…`，拍到哪都能看到结论。M04 深挖结论：SDK 协议层（纯 Java）初始化后安静死亡，init 链最后一段是 UCarConnectProxy.startConnect()（native 入口）—— libovmsink 在 Android 5.1 上静默卡死，Java 侧无回调无日志，jadx 反编译确认 Java 只可能报 10001/10002。native 卡死无法 Java 侧修复。

# QPlay 0.8.17（iCAR03 fork）— 2026-12-20

- **M04 init 诊断修正**：0.8.16 报告显示 `sdkInitResult: FAILED errCode=0`——但 0 是「未启动」哨兵值与错误码撞车，回调可能根本没触发（init 挂起或回调未送达），被误读成 errCode=0。修正：哨兵改 -100；SDK 日志区同时抓我们自己的 init 生命周期行（onInitFailed/onInitSuccess/尝试 SDK init）；新增 init 挂起看门狗（10 秒未回调即记日志）。反编译注入 dex 确认：SDK Java 侧只可能报 10001/10002，0 不可能来自 SDK Java——要么回调没送达，要么 init 挂起。

# QPlay 0.8.16（iCAR03 fork）— 2026-12-20

- **设备报告尾部新增「SDK journal lines」区块**：SDK 的 init 失败这类死因行（EasyLog 前缀 UCar_/easylog_）会被普通连接行顶出尾部预览，单独 grep 一节置底展示，init 现场直接可见。M04（Android 5.1）实测 `sdkInitResult: FAILED errCode=0`——atfork shim 让原生库加载过了（libs=OK），但 SDK init 仍失败；SDK Java 侧只可能报 10001/10002，errCode=0 只能来自 native 或 dex 差异，且 init 期间 SDK 无任何日志——指向 libovmsink 在 5.1 上的早期 native 失败。这版先让 journal 里的 SDK 行浮出来，再定下一步。

# QPlay 0.8.15（iCAR03 fork）— 2026-12-20

- **SD 卡读卡器不再弹「要打开来处理」**：插线自动拉起的 USB 过滤器里 `class="0"` 是万能匹配（SD 卡读卡器/U 盘大多报 class 0），系统会给它们弹「要打开来处理」对话框；设置里的忽略列表拦的是 App 内部逻辑，拦不住系统对话框——「已忽略还弹框」的根因在此。移除 class 0 后读卡器不再匹配、不弹框也不拉起；AOA 配件模式手机走 VID 匹配不受影响，App 在跑时插线另有动态监听兜底，仅 App 被杀时 class-0 复合手机失去冷拉起（上车场景 App 常驻，影响很小）。

# QPlay 0.8.14（iCAR03 fork）— 2026-12-20

- **WLAN 直连不再被热点检测拦广播**：首页提示「车载热点已开启」原本会拦下直连广播（热点闸），车机热点检测不准时（如老 ROM 读不到实时状态）用户关了热点也放行不了，配对码永远出不来。按设计定位修：热点闸只服务「车载热点」模式（热点必须开），直连模式下检测纯提示——不拦广播、不改「等待热点」阶段，检测不准也不影响发现手机与展示配对码；冲突提示文案也改成明确行动指引（先去系统设置关热点再点连接）。

# QPlay 0.8.13（iCAR03 fork）— 2026-12-19

- **Android 5.x 车机跑通投屏（突破 SDK 的 API 23 底线）**：Midrive M04（联发科 8665 车机，Android 5.1 API 22）上 QPlay 此前「点连接没反应」，设备信息页写明根因——SDK init 被跳过（ICCOA 原生库依赖 `__register_atfork`，bionic API 23 才有）。取证发现四个 .so 里唯一卡 API 22 的就是这一个符号（各 1 条重定位），于是随包新增 no-op shim `libqatfork.so`（`tools/gen_atfork_shim.py` 纯手工生成 ELF，armeabi-v7a + arm64-v8a）：API<23 时先加载它，SDK 加载 libovmsink/libusbio 时这条未定义符号解析到 shim 上，init 得以开始。车机进程不 fork，atfork 处理器 no-op 无副作用。代价：libusbio 在 5.1 上是否真能工作未验证（USB 栈很老），若加载/运行失败 AOA 有线照旧降级、无线不受影响；SDK 解码器等其余运行时行为同样未实测。
- **低安卓变体与 DPI 设置退役**：主包（minSdk 16）现在覆盖 Android 4.1+ 全部车机（5.x 靠上面的 shim），`-Plow` 变体与 CI 的 low 构建已删除，以后只出主包；设置里的 DPI 项（上游 Android Auto 残留，零调用方）、引导页 DPI 步、DPI 选择器视图与 18 个语言包里的 DPI 文案一并清除。

# QPlay 0.8.12（iCAR03 fork）— 2026-12-19

- **修复焦点收回没声音 + 退避失效**：0.8.11 实测两个问题。①静音是钉在「丢了焦点的 AudioTrack 实例」上的——收回监听器拿到焦点也救不回旧音轨（dumpsys 实证：持有 GAIN、音轨 started、依然无声），新增「播放器换新」：拿到焦点后若 SDK 音乐流仍处于非 GAIN，给手机发一对 PAUSE→PLAY（间隔 1.5s），SDK 销毁并重建 AudioTrack，新实例不带静音标记，立即出声；每轮丢焦点最多一次。②收回成功后误清了退避轮次，导致被回咬时永远停在 3.5s 第一档、把退避打成匀速拉锯——改为轮次只增不减，被抢后按 12s/30s 正常退避。

# QPlay 0.8.11（iCAR03 fork）— 2026-12-19

- **修复车门播报后音乐「在放却没声」**：0.8.10 的焦点独立补丁让 SDK 永远不再重新申请焦点，车门播报这类真实接管（微车流播放服务以 GAIN 清掉音乐流焦点，这台 ROM 对非焦点持有者静音）之后就再也回不来了。新增应用侧「焦点收回」：音乐流丢焦点后延迟 3.5s（让短播报先播完）由本应用重新申请一次媒体焦点；被回咬就按 12s/30s 退避再试，共三轮，防止点燃焦点拉锯战；手机没在放歌不介入；恢复放歌会自动开新一轮。锁屏/播放连续性（0.8.10 已验证）不受影响。

# QPlay 0.8.10（iCAR03 fork）— 2026-12-19

- **根治有线档音乐「一卡一卡」（0.8.9 回归）**：0.8.9 的 600ms 快速补闩点燃了与微车流蓝牙源的焦点拉锯战——日志实测 LOSS → 600ms 补闩 → GAIN → 0.4~3 秒后再被抢，无限循环，每轮本地静音半秒多。终极解法是第六个 dex 补丁「音乐流焦点独立」：丢焦点时不再清 `mHasFocus`（写入门禁保持放行，数据不再被丢）、不再暂停本地播放器。Android 焦点是协作式的，静音从来都是 SDK 自己那三件事造成的；NOP 掉之后丢焦点对声音零影响。副产品：SDK 以为自己仍持有焦点、不再重申请，拉锯战从应用侧熄火。已知取舍：主动切车机本地音源（收音机/爱趣听）时手机音乐会继续混音，需方控暂停；来电暂停语义由 0.8.8 的应用侧补偿继续保证。

# QPlay 0.8.9（iCAR03 fork）— 2026-12-19

- **有线档丢焦点静音压到 1 秒内**：0.8.8 实测锁屏/解锁已不再暂停手机，但仍有一段 2~3 秒的短暂压低。大头是 SDK 写死的「丢焦点后 2 秒内连焦点都不申请、直接丢帧」窗口（`ignoreRequestAudioFocusIfNeeded`，静态常量内联在指令里）。第五个 dex 定点补丁把窗口常量 2000ms 改 500ms（只改字面量、零偏移；OPPO 分支的 10000ms 不动），应用侧快速补闩从 2.3s 提前到 600ms 并加上「手机已在暂停态就不补」的守卫。预期锁屏/解锁音量压低约 1 秒内自动恢复。

# QPlay 0.8.8（iCAR03 fork）— 2026-12-19

- **根治有线档锁屏/解锁音乐暂停乒乓**（0.8.7 实车取证后的根因修复）：真凶不是手机，是车机。微车流（`com.tencent.wecarflow`）的蓝牙源在手机锁屏/解锁时以 GAIN 抢焦点，SDK 的 `AudioPlayerMgr.handleLossAudioFocus` 收到永久 LOSS 后会**替手机按一对 MEDIA_PAUSE**——手机音乐真被按停；车机侧再把 PLAY 补回去，AVRCP 播放状态一翻转，微车流又来抢一次，形成「暂停 → 几秒恢复 → 又暂停」。现在给注入的 SDK dex 加第四个定点补丁：NOP 掉这两条代发指令，车机本地抢焦点只压低本地播放、不再动手机；配合音乐流丢焦点 2.3s 后的一次性快速补闩（`allowGainAudioFocus`），锁屏/解锁退化为一次两三秒的短暂压低后自动恢复。通话开始需要的暂停改由应用侧补发一对 PAUSE（原有语义不变），通话守卫继续防止打断自动恢复去顶掉通话。

# QPlay 0.8.7（iCAR03 fork）— 2026-12-19

- **修复 CarLink 有线档锁屏/解锁暂停音乐**：手机锁屏或解锁时 SystemUI 会播一个短提示音，部分机型不会把这路声音推进车机（车上听不到），但手机侧音乐会因此被暂停。有线打断自动恢复原先只认通知类音源事件，识别不到这种打断，第二次还会误判成用户手动暂停而停止介入。现在用 `PhoneStateInfo.isScreenLocked` 的跳变作为伴随信号：锁屏/解锁后 8 秒内的暂停按外部打断处理，1 秒后补发 PLAY，且不再触发「用户反手」抑制。无线档不受影响。

# QPlay 0.8.6（iCAR03 fork）— 2026-12-18

- **CarLife+ 无线入口**：启动页 CarLife 下新增「无线/有线」小 Tab（与 CarLink 同款交互）。无线复用 CarLife+ 协议栈：车机在首页即挂 UDP 7999/8999 发现 + /24 网段扫 7240 端口，手机与车机同 Wi-Fi 时打开 CarLife / Car+ 即自动建链；有线保留 USB AOA。通道偏好独立存储（`carlife-wired`），与 CarLink 的连接方式偏好互不影响。无线档待实车验收（手机端需百度 CarLife+ 组件提供无线服务）。

# QPlay 0.8.5（iCAR03 fork）— 2026-12-18

- **方控（方向盘按键）全链路打通**：针对奇瑞微车流 ROM 在系统层直接消费 CAN 方控键、Android 输入体系收不到的问题，内置 CAN 桥（`CheryCanKeyBridge`，绑定 `com.chery.virtualcarservice` 注册信号 551）：CAN 键消抖 600ms、进程内单次绑定修复一次按压多线程重复投递。蓝牙通道由原车 AVRCP 处理不受影响；互联通道方控已实车验收。
- **CarLife+ 方控协议码映射**：0x68008 键码按 CarLife 协议码表映射（下一曲 0x10 / 上一曲 0xF / 播放 0x1F / 暂停 0x20），不再透传 Android 键码被手机端丢弃。播放/暂停为置位键 + 手机端 0x10026 播放状态真值跟踪（方向永远与手机实际状态一致）+ 300ms 未确认幂等重发兜底，即按即切；已排除手机端自动恢复音乐模块造成的暂停失效。
- **修复 CarLife+ 约 1 分钟断开**：车机 ROM 周期重启内置 SD 读卡器发出的 `USB_DEVICE_DETACHED` 被误判为手机拔线；现只对 AOA 配件设备（18d1:2d0x）响应断开，读卡器重启投屏无感，真拔线自动重连。
- **有线插线自动连接**：CarLife+ 插线即自动连接并进入投屏，拔线自动断开回首页（延续 0.8.4 的 re-arm 修复）。
- **修复 CarLink 切画质后「连接服务尚未就绪」**：SDK 因分辨率/方向变更被释放时，恢复连接走完整 `start()` 重建，不再需要杀进程。
- **热点维护增强**：新增调试项「AP 信道覆盖」（`ap_channel_override`），补偿窗口诊断日志脱敏化。
- **文档**：新增有线协议调研（CarLife 与亿连）；README 更新 CarLife 为「2026-12-18 真车跑通：视频、音频、触控、方向盘按键」。
- **捐助**：感谢「深蓝」对本项目的捐助（30 元）。

# QPlay 0.8.4（iCAR03 fork）· 2026-12-18

- **恢复 CarLife+ USB 有线入口**：启动页新增 CarLife+ 独立 Tab（顺序 CarLink / CarLife+ / HiCar / CarPlay），固定 USB AOA 有线。投屏分辨率由手机 CarLife+ 组件控制，音频传输通道也在该组件内。OPPO 手机需到应用商店下载百度 CarLife+ 组件才可使用。
- **CarLife+ AOA 身份修复**：从 CarLink 切到 CarLife+ 时，配件身份是 CarLink 写入的，手机端不会启动 CarLife 服务。检测到身份不是自己的时自动 re-arm（SEND_IDENT + START_ACCESSORY）写入 CarLife 身份，修复 mArmedSerial 重置导致的死循环。
- **CarLife+ 方控转发**：投屏页创建 MediaSession 接管方向盘媒体键，通过 CarLife+ TOUCH 通道（0x68008）转发到手机端。
- **有线自动连接**：选 CarLife+ 后插线即自动连接，连接成功自动打开投屏页。拔线立即断开回首页，不停在「正在连接」界面。
- **拔线即时断开**：投屏页监听 USB detach，拔线后 CarLifeManager.disconnect() + 回首页。

# QPlay 0.8.3（iCAR03 fork）· 2026-12-17

- **修复 Android 9 车机 CarPlay 必崩（P2pStateListener 缺失）**：实测 MENGBO S56_HQX（Android 9 / arm64 / 0.8.1）启动 CarPlay 三连崩，栈为 NoClassDefFoundError: WifiP2pManager$P2pStateListener。建组前的 P2P 状态探针（logP2pState）用了隐藏 API requestP2pState，其监听器接口在部分 ROM 上不存在，仅有 @RequiresApi(Q) 编译期标注、没有运行时门禁。现改为运行时 SDK 门禁 + runCatching 兜底：纯诊断用途，失败只降级为诊断日志，不再阻断 CarPlay 建组。
- **设置「USB 插线自动拉起」接通真实现**：原「监听 USB 设备」开关是死开关（底层落盘函数空壳），插 U 盘 / 读卡器 / SD 卡都会唤醒应用且无入口可关。现改名「USB 插线自动拉起」并接通清单组件启停：关闭后插 SD 卡等不再唤起应用（PackageManager 持久记忆），应用已打开时插线连接不受影响；默认仍开，任何连接方式下均可见。

# QPlay 0.8.2（iCAR03 fork）— 2026-12-17

- **有线档 USB 重新接入自动重连**：微信等推送会让手机短暂重新枚举 USB，有线 AOA 会话随之断开（无线不受影响，不依赖 USB）。手机重新接入时主动补调一次 AOA（restoreAoa 幂等），用户无感恢复。
- **分辨率档新增 720p**：启动页 2K / 1080p 旁增加 720p（长边 1280），三档同一行；设置页分辨率点击循环切档。低端车机 / 低带宽场景降档用。
- **有线档打断自动恢复**：微信提示音等把手机音乐暂停后，车机自动补发一次 PLAY 恢复播放（等提示音播完、非用户操作且无通话时，仅有线档生效）。用户主动暂停 / 车载中通话 / 投屏上操作手机不会被打扰；恢复后短时间内又暂停会视为用户手动而停止介入。设置→CarLink 设置可关（默认开）。

# QPlay 0.8.1（iCAR03 fork）— 2026-12-16

- **有线档重开自动重连**：车机杀进程 / 点返回桌面再回来时手机往往还插着，以前只开 USB 检测干等轮询，用户得手动点「连接」。现在启动时若「上次用的是有线」（usbLinkPreferred 且 libusbio 可用）且手机仍插着、无活跃会话，主动补调一次 AOA（restoreAoa，幂等），复现手动连接的效果。

# QPlay 0.8.0（iCAR03 fork）— 2026-12-16

- **补上主动 USB 授权请求**（拆包对照 CarLink 2.0 找出的机制差异）：CarLink 有 `UsbPlugForwarder` 在设备接入时主动调 `UsbManager.requestPermission()` → 系统弹「要允许…访问…吗？」框 → 用户点允许 → 权限到手。我们注入的 SDK 从头到尾没调过 `requestPermission`，只靠清单 USB 过滤器自动授权——标准 ROM（如 VIVO 车友）通，定制 ROM（OPPO 车友那台 Android 9 test-keys）不通（perms 一直 false、不弹框、认线卡死）。现在 `UsbPlugMonitor` 接入无权限时主动调 `requestPermission()`，跟 CarLink 同款；监测点改由 SDK 就绪时幂等注册，不依赖「开机自启 / 亮屏自启」开关。作者实测比亚迪车机正常。

# QPlay 0.7.17（iCAR03 fork）— 2026-12-16

- **插线自动拉起对齐 CarLink 2.0**：拆包对照群里「有线没问题」的 CarLink 2.0（`com.syncore.carlink` 13.0515，与我们注入的 SDK 同源），差异不在 SDK 在壳——它的插线过滤器按**设备类别**匹配（每接口自定义/CDC 网卡/PTP/音视频/复合/厂商自定义 + AOA 配件），任何安卓手机插数据口都会拉起应用；我们只匹配华为/荣耀厂商号，OPPO、小米、vivo 等插线毫无反应。现改为同款类别匹配，插线不再只对华为系生效。
- **设备信息 [USB] 段修正读错栈**：CarLink 有线认线走 SDK 注入 dex 里的 `com.ucar.connect.aoa.*`，0.7.16 首版读的是 CarLife 有线那套（`com.baidu.carlifevehicle.connect.*`）——CarLink 有线待机时报告显示 false，实际 SDK 轮询线程是活的。现在 `sdkAoa` 直读 SDK 侧（接收器 + 扫描轮询），CarLife 栈改标 `clAoaReceiver`/`clAoaPoller`。
- **USB 拉起忽略列表**：按类别匹配后 U 盘等设备也会拉起应用。设置 → 自动连接 → 「USB 拉起忽略列表」里勾选（先插上设备再勾），被忽略的设备插上时不跳转、不打扰；报告 [USB] 段的 `usbIgnore` 行同步可见。
- **插线拉起的去向按档位分流**：以前被拉起一律跳 HiCar 页面；现在只有 HiCar 档才跳，CarLink 有线档留在首页由 SDK 认线接管，CarPlay 档不被打扰。CarPlay 与 HiCar 的连接逻辑本身不变。
- 注意：之前在 HiCar 里关过「插线时不再弹窗」的用户，升级后会回到默认开启（组件状态迁移的限制），需要再关一次。

# QPlay 0.7.16（iCAR03 fork）— 2026-12-16

- **修复 CarLink 有线投屏卡屏**：从首页进入有线会话后打开的纯投屏页，链路模式被固定成「无线」，触摸事件投给了没在运行的无线链路（点了没反应），画面与声音也取自无线解码器（画面冻结、没声音）。现在纯投屏页跟随实际活跃的链路；返回键会先停掉活跃会话再退出，不再出现「后台有线还连着、界面上没有任何停止入口」。
- **设备信息新增 USB 实况**：有线认线实际靠每秒轮询 USB 设备列表，这条链路没跑起来时日志里连一行都没有，和「车机根本没枚举到手机」长得一模一样。现在「查看设备信息」直接给出：当前 USB 设备列表（每台的 VID/PID/类别/授权状态）、三条认线入口（插拔监测点 / AOA 接收器 / 扫描轮询线程）各自在不在跑、`libusbio` 能否加载。插着线 `deviceCount` 仍为 0，就是车机没枚举到手机，不用再猜 QPlay 的过滤规则。

# QPlay 0.7.15（iCAR03 fork）— 2026-12-16

- **修复 HiCar 有线连接仍弹 VPN 授权**：首页 HiCar Tab 的「开始连接」在有线档漏走了「有线网络方式」路由判定，无条件拉起系统 VPN 授权页——免 VPN 的用户态协议栈档（默认档）也被弹框，而部分车机精简 ROM 的授权页点「确定」并不真正授权，连接于是卡住不动。现已与投屏页、开机静默连接对齐：用户态协议栈直接建连、完全不碰 VPN；只有设置里明确走 TUN 才请求授权。
- **桌面图标恢复白色底**：0.7.14 把自适应图标背景层改透明后，深色桌面主题下图标呈黑块观感。正式图标恢复「白底 + 绿树」（与原始 logo 一致）；应用内与通知栏保持透明不变。

# QPlay 0.7.14（iCAR03 fork）— 2026-12-16

- **CarPlay 老安卓兼容（移植自 DiPlay-Legacy-Android，GPL-3.0）**：面向 Android 7.0 以下的精简车机 ROM，补齐老系统缺失的 USB 与媒体 API，避免一调用就崩。
  - USB：API 21 以下用 `controlTransfer` 下发配置/接口，API 26 以下改用旧版 `queue` / `requestWait`。
  - 音频：先用 `AudioTrack` / `AudioRecord` / `MediaCodec` 探测本机真正支持的 PCM 采样率与 Opus 能力，`/info` 按实测结果宣告；缺少硬件 Opus 解码时改用纯 Java 的 Concentus；缺硬件 Opus 编码时不宣告 Opus 输入；老系统的 `AudioTrack` 构造走兼容分支。
  - 视频：API 21 以下用已废弃的 `inputBuffers` / `outputBuffers` 访问 `MediaCodec` 缓冲，并区分软/硬件解码器名。
  - 仍以 Android 7.0+ 为整体支持基线；本版为后续老车机适配打基础，尚未在 Android 6 及以下真机回归。

# QPlay 0.7.9（iCAR03 fork）— 2026-12-15

- **CarLink 语音助手音量修复**：语音助手那一路音轨原来固定用 `USAGE_ASSISTANT`，安卓 8.0 以下的车机上它被映射到 `STREAM_SYSTEM` 音量档（实测比音乐小一大截），老系统回退到媒体用途（移植自 OpenHC 39f0df4 的教训）。
- **有线网络方式弹窗精简**：三选弹窗只留标题和选项，去掉占半屏的文字说明。

# QPlay 0.7.8（iCAR03 fork）— 2026-12-15

- **修复 HiCar 免码回连「认证失败 Peer(1)」**：0.7.7 部分用户反馈「只能连一次，再连报 session 认证失败 peer 1，删手机侧连接记录才能重连」。根因：回连时车机按 SDP 查蓝牙控制服务，手机上同一 UUID 还挂着鸿蒙 Nearby 的服务记录，查到两条会连错——连到错误服务后车机发的 HiChain 认证消息对端不认识，手机回 errorCode=1。本次吸收上游 OpenHC 0.3.6~0.3.8 整批回连修复：**认证通过才记住通道号、下次回连按记住的通道直连（跳过 SDP）、通道失效自动忘掉重记**，并同步上游 0.3.8 全部 core/platform 改动（通话音量键、音频与回连扫描修复等）。
- 车机侧增加快速回连诊断日志：记住/直连/失效通道号都有日志可查。

# QPlay 0.7.7（iCAR03 fork）— 2026-12-14

- **身份文件纳入版本控制 + 构建期校验**：`openhc-identity.json`（含密钥）移出版本忽略、纳入 git，以后改身份就正常 commit，新版本自然覆盖旧版本；构建期新增 `validateIdentityJson` 任务，打包前校验 JSON 合法性/大小，坏文件直接 fail build，杜绝「到车机才报身份资产不是合法 JSON」。
- **有线默认改免 VPN**：有线网络方式默认档从「自动」改为「用户态协议栈」（完全不碰 VPN），升级前存 AUTO/TUN 的老用户自动迁移到用户态协议栈，不再报「VPN 未连接」。

# QPlay 0.7.6（iCAR03 fork）— 2026-12-14

一次性包含 0.7.0 ~ 0.7.6 七个未发布版本的全部改动（上一个发布版本是 0.6.9）。

## 新增

- **HiCar 导航/音乐独立声道**：导航与音乐各可选「自动」或 1~20 号厂商声道，吸收自 OpenHC。用于把导航播报和音乐分到不同音量通道，避免互相压制。
- **HiCar 有线免 VPN 授权（用户态协议栈）**：有线档新增三选——自动（有 VPN 授权走 TUN，没有则降级用户态）、总是 TUN（内核转发，吞吐高；没授权时明确报「需要授权」，不悄悄降级）、用户态协议栈（完全不碰 VPN，车机常开 Clash 之类代理时两者不抢）。纯 Kotlin 跑 TCP/IP，吞吐与 CPU 占用不如内核转发。
- **通话音频双向通路**：补齐无线麦克风声明、采集与回传（虚拟 Modem），投屏期间可正常接打电话。
- **通话音量键**：投屏前台窗口接住音量键，通话中改调 `STREAM_VOICE_CALL`，不再误调媒体音量。
- **方控 CAN 键值可填 + 侦听显示**：方向盘按键页可直接填写 CAN 键值（默认仍是 iCAR03 实测的 163/165/28），并显示最近一次侦听到的原始键值，方便其它奇瑞车型照着改。保存即生效，填 0 表示该功能不接管。
- **CarLink 车机热点频段切换**：启动页帧率下面直接选 2.4G / 5G，与 HiCar 观感一致，无线档常显。

## 改进

- **HiCar 设置全部内联到启动页**：蓝牙地址、热点凭据、频段、导航/音乐声道都在 HiCar Tab 内完成，不再跳独立设置页；设置页的 HiCar 条目已移除。蓝牙地址常显，热点凭据回车或失焦即保存。
- **手机连接指南按模式区分**：CarLink → OPPO / 小米，CarPlay → iPhone，HiCar → 华为 / 荣耀，不再永远显示同一套步骤。
- **方控入口合并**：「方向盘按键转发」并入「按键映射」，改名「方向盘按键与映射」，开关、CAN 键值、Android 键码映射同页完成。该页原先会被 ICCOA-only 模式隐藏，现已移出隐藏名单。
- **按键页讲清两条路**：CAN 键值（奇瑞车机总线）与 Android 键码映射（通用）分区标注，并说明奇瑞车机下方显示「暂未设置」属正常、不影响方控。
- **设置页去重**：关于、检查更新、设备信息、悬浮球在设置根页已有独立入口，不再重复分类进「显示与性能」。
- **WLAN 直连不再显示热点名称/密码**：只有车机热点档才需要填凭据；有线档同样隐藏该配置区。

## 修复

- **配对码死循环（慢设备）**：手机输入旧配对码时 SDK 会重新生成，导致无限刷新。已停止该刷新定时器。
- **CarPlay 无线在 Android 9 及以下无限重试导致车机重启**：改用 2 参 `createGroup`（系统凭据，与 ICCOA SDK 同口径）；无法建组时给出明确错误，不再静默重试。
- **音频重复播放/糊闷**：补齐 `LaneRouteStickiness` 与 `ControlAudioSupersede` 的调用点（QPlay 定制版音频输出此前漏接），并修正播放器查找键——声道退出查找键，避免同一路音频多建播放器；清理时按路号删除，非媒体路不再残留已关闭的播放器。
- **HiCar 热点未配置提示乱码**：修正 toast 文案编码。

## 构建

- 版本：`0.7.6`（versionCode 98）。
- 低安卓车机版（minSdk 15）和悬浮窗版由 GitHub Actions 在本 tag 的同一份源码上自动编译，包含本版全部特性（见下方变体入口）。
- HiCar 身份文件不进仓库，由 Actions secret `QPLAY_IDENTITY` 注入。
- 修正过期单测夹具（SSID 规则已于 12-05 改为 1..32、Gitee 附件名已改 QPlay），并固化 `android.jetifier.ignorelist=bcprov-jdk18on`，使 app 单测不再被 robolectric 传递依赖抬高的 bcprov 1.85 阻塞。

## 致谢

- HiCar 子系统移植自 [OpenHC](https://github.com/GGBondLab/OpenHC)（GPL-3.0），并持续从其活跃分支吸收特性。

# QPlay 0.6.9（iCAR03 fork）— 2026-12-11

## 修复

- **Android 7.1.1（API 25）车机崩溃**：`LocalOnlyHotspotManager` 直接引用 `WifiManager.LocalOnlyHotspotCallback`（API 26+ 类），在 API 25 上类加载即 `NoClassDefFoundError` 崩溃（Meizu 15 等设备）。已在 `start()` 开头加 API 守卫，API < 26 时抛明确 IOException 而非闪退。

# QPlay 0.6.8（iCAR03 fork）— 2026-12-11

## 新增

- **BLE 广播自检（issue #2）**：设备信息页新增 Bluetooth/BLE 段落——蓝牙芯片能力（multipleAdv / leAdvertiser / extendedAdv / offloadedFilter）、最近一次 SDK/兜底广播真实结果（含错误码）、热点闸判定，一目了然。新增「BLE 自检」按钮：显式发 10 秒传统广播，AdvertiseCallback 真实结果直接显示在报告里，用于射频级诊断（区分芯片不支持 / 广播失败 / 广播正常但手机不识别）。
- **首页车载热点内联配置**：选「车机热点」时名称/密码输入框直接出现在首页，回车或失焦即保存，无需再去「连接设置」页。密码明文显示（方便用户核对，不防偷看）。
- **SSID 9 字节下限绕过**：SDK `UCarConfig.Builder.setWifiSsid()` 硬编码 SSID ≥ 9 字节（照搬 P2P DIRECT-xx 格式），但 SoftAP 模式 WiFi 协议只要求 1~32。改用反射直接写字段绕过校验，短热点名（如 `iCAR03`）也能用。

## 改进

- 首页热点配置失焦即保存，覆盖「点别处没按回车」的用户习惯。

## 构建

- 版本：`0.6.8`（versionCode 90）。
- 低安卓车机版（minSdk 15）和悬浮窗版由 GitHub Actions 在本 tag 的同一份源码上自动编译，包含本版全部特性（见下方变体入口）。

# QPlay 0.6.7（iCAR03 fork）— 2026-12-10

## 修复

- **32 位 Android 7+ 车机启动崩溃（0.6.3/0.6.4 回归）**：0.6.3 的 libusbio 版本索引补丁前提有误——`__aeabi_memcpy` 等符号是 Android 7.0（API 24）才加入 libc 的，且只定义在 `LIBC_N` 版本节点下；按 `LIBC` 引用会导致所有 32 位 Android 7+ 设备 dlopen 失败、启动即崩。已回滚到原始 so，32 位 Android 7+ 恢复正常（arm64 设备不受影响）。
- **32 位 Android 6 及以下车机启动崩溃（GitHub #1）**：老系统 libc 根本没有上述符号，libusbio.so 无法加载，SDK 启动链在 USB AOA 初始化处抛 UnsatisfiedLinkError。本版新增「AOA 启动降级守护」：把 AOA 初始化从 SDK 启动链摘出，由应用探测库可用性——库可用则完整恢复 USB 有线通道（插线即连）；不可用则自动降级纯无线 CarLink，配对与投屏不受影响，不再启动崩溃。
- **HiCar 有线 VPN 误报**：系统「有授权页但尚未同意」被误判为「VPN 组件被精简」。现在首页三态区分（可用/待授权/不可用），待授权时应用内拉起系统授权页，同意后自动继续建连。

## 改进

- **CarLink 建网方式首页化**：WLAN 直连/车机热点选择直接放在首页 CarLink 页（仅无线档显示），与设置页同口径；SDK 已初始化时切换会提示重启生效。
- **去掉冗余 HiCar 配置页**：有线连接改为首页内联完成（授权 → 建连 → 状态展示），不再跳独立配置页；投屏开始即直达全屏投影页。

## 构建

- 版本：`0.6.7`（versionCode 89），一次性包含 0.6.5 / 0.6.6 / 0.6.7 三个未发布版本的全部改动。
- 低安卓车机版（minSdk 15）和悬浮窗版由 GitHub Actions 在本 tag 的同一份源码上自动编译，包含本版全部特性（见下方变体入口）。

# QPlay 0.6.4（iCAR03 fork）— 2026-12-10

## 修复

- **HiCar Tab 误唤醒 CarLink**：在 K20 Pro 上点 HiCar Tab / 从 HiCar 投屏返回时，CarLink（ICCOA）链路也被拉起，手机端跟着弹 CarWith 配对，出现「点 HiCar 却唤醒 CarLink」。根因是 HiCar Tab 不属于 `ProjectionMode`，选中后模式仍是 CARLINK，而链路在 `onCreate`/`onResume` 无条件起——只判模式判不出来。现在新增 HiCar Tab 门禁：进入 HiCar Tab 先停掉 ICCOA 链路，且起链入口统一检查「当前选中的是 HiCar Tab 则不起 CarLink」；从 HiCar 切回 CarLink 时补起链，避免被停后连不上。两个 Tab 严格各唤醒各自。

## 构建

- 版本：`0.6.4`（versionCode 86）。
- 低安卓车机版（minSdk 15）和悬浮窗版由 GitHub Actions 在本 tag 的同一份源码上自动编译，包含本版全部特性（见下方变体入口）。

# QPlay 0.6.3（iCAR03 fork）— 2026-12-09

## 修复

- **HiCar 播放音乐 1 秒暂停**：桌面蓝牙音频、HiCar 页、手机端三个入口点播放都在 1 秒后暂停。根因是音频焦点乒乓——系统抢走焦点后 OpenHC 通知手机停下，手机再按播放又发 REQUEST，QPlay 替它重申请 GAIN 顶掉原车蓝牙（`com.tencent.wecarflow`），对方再抢回。现在对齐 CarLink 的「让位不反击」：丢焦点不再通知手机暂停、焦点被压成 0 时保持出声、4 秒冷却期内忽略手机重发的 REQUEST；来电静音照常生效。
- **Android 6.0 车机 `libusbio.so` 崩溃**：精简 ROM（如 21 款凯美瑞 A 导航）启动 ICCOA 服务时报 `cannot locate symbol __aeabi_memcpy`。根因是新 NDK 编译的 so 把 7 个符号标成 `@LIBC_N` 版本需求，而 Android 6.0 的 libc 只提供 `@LIBC`。已将 armeabi-v7a 的版本索引降级到 `LIBC`，arm64 不受影响。

## HiCar 前置检查

- **检测并提示停用原车 HiCar**：部分车机 ROM 自带原厂 HiCar（如 `com.mengbo.huaweihicar`、`com.huawei.hicar` 等，系统级应用），它会抢占蓝牙配对与连接码通道，导致 QPlay 的 HiCar 连不上或手机显示「连接码错误」。首页 HiCar Tab 自动扫描已启用的原厂 HiCar，命中即显示醒目警告卡片，给出可直接执行的停用命令；停用后卡片自动消失。

## 构建

- 版本：`0.6.3`（versionCode 85）。
- 低安卓车机版（minSdk 15）和悬浮窗版由 GitHub Actions 在本 tag 的同一份源码上自动编译，包含本版全部特性（见下方变体入口）。

# QPlay 0.6.2（iCAR03 fork）— 2026-12-08

## HiCar 连接与投屏（iCAR03 重点修复）

- **无线 HiCar 默认走 WLAN 直连（WiFi P2P）**：修复车主用 03 工具箱禁用车机热点后，HiCar 仍去开系统本地热点 `AndroidShare`、被反复关掉 `wlan1` 导致「建网失败 / 系统内部错误」的问题。没配好「车机自带热点」名称密码的一律走 P2P，不碰 `wlan1`。
- **连接方式内嵌首页 HiCar Tab**：有线/无线、WLAN 直连/车机热点两组选择直接放在 HiCar 页，与 CarLink 的帧率/画质一致，不再跳独立配置页。
- **VPN 授权提示改为 QPlay 内嵌卡片**：去掉与界面无关的系统 `ConfirmDialog` 弹窗和突兀报错文字；有线模式预检无 VPN 授权页时显示统一卡片并引导无线。
- **投屏成功即弹出全屏投影页**：修复投屏中 HiCar 没有投屏界面（CarLink 有）的问题——之前只有停在 HiCar Tab 才刷新，导致画面在后台解码却看不到，音频焦点也留在后台。现在不受 Tab 限制，投屏一开始立即打开投影页。

## 其它

- HiCar Tab 不再露出 CarLink 的「等待插入数据线」状态区。
- 首页连接文案更新：无线默认标注「WLAN 直连」。

# QPlay 0.6.1（iCAR03 fork）— 2026-12-08

## 修复

- **HiCar 连接导致车机重启**：车机 ROM 的 tethering 状态机在 wlan1 反复启停时会把 system_server 搞崩。QPlay 侧现在兜住系统死亡后的连锁异常，不再跟着 FATAL；开机未解锁时跳过 HiCar 初始化，避免重启后连崩进安全模式。
- 悬浮球拖动松手自动吸附左右边缘，单击/双击/长按判定提速（150ms / 320ms / 480ms）。
- 设置根页新增「投屏下滑直达桌面」开关（默认开）；HiCar 设置移入连接设置；移除与首页重复的 CarLink/CarPlay 设置卡。
- 主页切换动画在 onPause 暂停、onResume 恢复，减少下滑回桌面时的掉帧。

## 版本说明

- 主版本 APK 由本地编译上传。
- 低安卓版（minSdk 15）和悬浮窗版由 GitHub Actions 在本 tag 的同一份源码上自动编译，包含本版全部特性（见下方变体入口）。

# QPlay 0.6.0（iCAR03 fork）— 2026-12-07

## 悬浮球

- 设置根页新增「悬浮球」开关（需「显示在其他应用上层」权限）
- 单击 → 回 QPlay 主页；双击 → 回系统桌面；**长按 → 回最近投屏**（ICCOA/CarPlay/CarLife/HiCar）
- 可拖动，位置自动记忆；冷启动按设置自动拉起，安全模式跳过

## 投屏下滑直达桌面

- 设置新增「投屏下滑直达桌面」开关，**默认开**
- 开：投屏页下滑/返回直接回桌面，投屏实例保留 → 长按悬浮球可回画面
- 关：恢复旧行为（先回 QPlay 主页，再回桌面）

## 设置整理

- HiCar 设置入口移入「连接设置」页
- 移除与首页重复的 CarLink 设置、CarPlay 设置卡
- 主页切换透明动画改为 onPause 暂停、onResume 恢复，减少下滑回桌面时的掉帧

## 修复

- HiCar 缺失 VPN 授权页时不再崩溃（0.5.9 已含）

# QPlay 0.5.9（iCAR03 fork）— 2026-12-07

## 修复

- **HiCar 有线连接**：部分车机 ROM（如 MX6Q / Android 7.1）精简了 `com.android.vpndialogs`，`VpnService.prepare()` 仍返回 intent，但系统无 `ConfirmDialog`。原先直接 `startActivityForResult()` 会在主线程抛 `ActivityNotFoundException` 导致进入 HiCar 页即崩溃。现在兜住该异常并提示改用「无线（热点）」连接；用户拒绝授权时也给出明确提示，不再静默失败。

## 发版说明

- 本次仅修复崩溃路径，未改变连接协议与通道选择。受影响车机的有线连接仍依赖系统 VPN 授权页，需走无线（热点）模式。

# QPlay 0.5.8（iCAR03 fork）— 2026-12-05

- **CarPlay 复用「车机热点」**：在「连接设置 → 车载热点」选了车载热点时，CarPlay 不再尝试自建
  Wi-Fi Direct（老车机没有 P2P），改为直接使用车机设置里已开好的热点，名称/密码与连接设置一致。
- **首页「打开投屏 / 断开连接」常驻**：切换 Tab（尤其从 HiCar 切回）后不再消失；CarLink 连上后
  这颗按钮变「打开投屏」，可直接回到正在跑的投屏页。
- CarPlay 失败提示中文化：车机热点未开启、车机没连自己热点等，给出可照做的中文说明。

# QPlay 0.5.7（iCAR03 fork）— 2026-12-05

- 赞赏二维码彻底去掉附带的说明文字与公众号名，只保留二维码本身（首页与弹窗一致）。

# QPlay 0.5.6（iCAR03 fork）— 2026-12-05

- **HiCar 成为第三种连接方式**（`third_party/openhc` 子模块，AGPL-3.0，固定 v0.3.0）：
  - 有线：USB 连接 → 授权 → 连接码 → HiSight 投屏/触控/音频；插线自动进入 HiCar 页。
  - 无线：车机热点 / 车机自带热点两种拓扑，BLE 发现 + 二维码/连接码认证。
  - 首页 CarLink / CarPlay / HiCar 三个 Tab；HiCar 的二维码、连接码、状态直接内嵌面板，
    只有投屏时才进全屏页。
  - **HiCar 设置独立成页**：设置 → HiCar 连接（无线/有线、车机自带热点、热点频段、
    车机蓝牙地址），全部持久化；首页面板只保留配对码与二维码。
  - 投屏方向与画布严格对齐：无线/有线都以会话协商画布的方向编码，竖屏画布不会再落进
    横屏页面；转屏时重建会话让手机原生重编码。
  - 修复返回时动态接收器泄漏导致进程被杀；修复首页 Tab 不记忆（回首页总跳 CarPlay）。
- 默认使用车机自带热点；频段默认 2.4G，可切 5G。
- 赞赏二维码去掉附带的说明文字与公众号名，只保留二维码本身。

# QPlay 0.5.5（iCAR03 fork）— 2026-12-05

- **车载热点凭据改为用户手填、填写即保存**，不再从车机自动读取：
  - 移除连接设置里的「从车机读取热点信息」按钮、无障碍读取服务（`HotspotA11yService`）、
    反射读取实现（`CarHotspotConfig`）及其 18 条文案。第三方应用无权读写系统热点配置
    （`SecurityException: App not allowed to read or update stored WiFi Ap config`），
    自动读取在多数车机上本来就不可用，手填才是唯一可靠来源。
  - 保存即写入设置与 `ApReusePrefs`，下次建链直接使用；名称校验放宽到 1–32 字节，
    兼容 `iCAR03` 这类老车机的短热点名。
  - 车载热点卡片新增两点引导：① 先在车机系统设置里打开热点；② 在「连接设置」里填写
    与车机完全一致的热点名称/密码。凭据缺失时广播前硬拦，弹窗只有「前往连接设置」，
    不再给「仍然继续」（跳过只会得到一次注定失败的广播）。
  - 名称/密码填错 → 手机端提示密码不正确；不填 → 不注入凭据，未保存过该热点的手机会
    连不上。车载热点始终由用户在车机侧手动开启，QPlay 不开关热点。
- **修复「选了车载热点模式却仍从家用局域网连上」的假连接**（根因三层）：
  1. 系统 `getWifiApState()` 会谎报 13（热点其实没开），SDK 因此走
     `reuse existing Wifi softAp` 分支；
  2. 第三方写热点配置被系统拒绝（`SecurityException`），SDK 自建热点必然失败；
  3. 注入器把 STA 网口 `wlan0` 的地址（如 `192.168.5.3`）当成 AP 地址告诉手机，
     手机直接在同一个家用网里连上车机 —— 看起来「热点通了」，实际从未接入热点。
  现在：热点地址只认真正的 AP 网口（`wlan2` 等新命名一并支持），找不到 AP 网口地址
  就按「热点未开启」处理 —— 不广播、不注入；广播闸的「热点已开」同样要求 AP 网口真实存在。
- **车载热点模式彻底剥离 Wi-Fi Direct**：AP 档不再下发 5G P2P 信道白名单、不做
  `setWifiP2pChannels` 建组前偏置、心跳与断连现场不再探测 P2P 组；`supportP2P=false`、
  `supportSoftAP=true` 贯穿建链全程。
- **修复车载热点模式旋转错位**（竖屏被压进横屏）：
  - 根因是投屏页方向取自 `projectionOrientation`、画布取自 `screenOrientation`，两处
    设置一旦分叉，页面方向就与协商画布相反。
  - 现在投屏页方向以协商画布为权威（竖屏画布 → 竖屏页、横屏画布 → 横屏页），进入页面、
    转屏、`onConfigurationChanged` 三处都会校准，并把结论写回 `projectionOrientation`；
    另按 SDK 回报的真实视频尺寸做二次纠偏，横竖比例与画布严格一致，不再挤压变形。
  - 旋转后仍按原逻辑重建 SDK 协商画布（`reinitForOrientation`），保证手机按新方向重新编码。
- **清理**：删除需求 1 遗留的死代码与未使用文案；`ApReusePolicy` 的 SSID 校验与
  公开性调整，供界面与闸门共用。
- 版本号 0.5.5（versionCode 77）。改动 17 个文件，+451 / -633。

# QPlay 0.5.0（iCAR03 fork）— 2026-12-03


- **应用改名：MiAuto → QPlay**。界面文案、通知、BLE 广播名（QPlayCar）、崩溃报告、关于页、
  更新检查与全部文档统一改名（res 35 文件 / Java-Kotlin 39 文件，共 498 行）；**包名不变**
  （仍为 `com.miauto.app`），老用户覆盖升级不掉设置、不断升级链。
- **关于页新增「致谢」**：Headunit Revived、wheelplay（GPL-3.0）、DiPlay、xcertplay 5415、
  BYDMate，以及 ICCOA CarLink SDK、百度 CarLife SDK、BouncyCastle、jMDNS、EasyLogger、
  AndroidX/Material；无公开仓库的只写名称。并补 CarPlay 开源实现的免责声明。
- **关于页新增「捐助名单」**：当前为空占位，之后每笔捐赠把捐助者名字刻上去。
- 分支策略：`carlink` 冻结为历史版本（v0.3.16 线），此后只在主线 master 发版。

# QPlay 0.2.9.1（iCAR03 fork）— 2026-11-26

- **修复：USB 有线投屏拔线后投屏页假死在「正在连接手机…」**（0.2.9 回归）。0.2.9 新增的
  「等待插入数据线」（AwaitingUsb）状态没接进投屏页的「会话结束即销毁」收集器，页面留在
  原地、提示恰好是「正在连接手机…」，而车机此刻已静默。现在 AwaitingUsb 与
  Disconnected / Idle 同样触发退出：拔线即回待机页，下次插线自动重开投屏。
# QPlay 0.2.9（iCAR03 fork）— 2026-11-26

- **修复：有线档重启后又自动恢复无线广播**。「USB 有线」只在手动切 Tab 的那一次静默：
  App / 车机重启后 SDK init 成功仍会无条件广播，小米 CarWith 一旦扫到广播就优先走无线、
  插线只当充电（「切了有线、插线还是无线」的根因）。现在所有广播出口（init 首次广播、
  reAdvertise、30 秒看门狗、5 秒兜底广播与自救、自动重播）共用同一个 `usbLinkPreferred`
  门禁；有线档下 `enableUsbDeviceDetection(true)` 保持开启，插线是唯一入口，拔线即停。
- **新增「等待插入数据线」状态**：有线档启动 / 切档 / 拔线后显示该状态，不再是
  「等待手机连接」或「已断开 + 连接按钮」；USB 指引改为「车机已停止无线广播，插线即连、
  拔线即停」。
- **默认分辨率恢复 2K**（1080p 保留，改档重连生效）；主页新增**投屏帧率 30/60** 快捷档
  （与设置页同源，下次连接生效）。
# QPlay 0.2.7（iCAR03 fork）— 2026-11-17

- **新增：USB 有线投屏（备用通道，插线即连）**。启用 ICCOA SDK 自带的 AOA 有线链路
  （`enableUsbDeviceDetection`，此前从未打开）：手机插车机数据口自动建立连接，
  无需配对码、不占 2.4/5GHz 射频；带宽不受手机端 2–3.5Mbps 保守编码限制，
  1080p60 满帧流畅（实测）。USB 检测默认常开，与无线广播并行不冲突——无线
  （Wi-Fi Direct / 车载热点）仍是主通道，有线是备用。主页「连接方式」卡片新增
  **无线 / USB 有线**切换 Tab，选择即记忆并更新指引文案；切 Tab 不启停任何链路。
- **修复：拔线后投屏页假死在「正在连接手机」**。USB 会话断开（数据线拔出）时，
  原先按无线「异常断连 → 立即重播」处理，界面阶段钉在「广播中」、投屏页收不到
  断开信号，整屏卡死。现在 USB 通道断开按「会话结束」收尾：停止广播、投屏页
  自然退回待机页，不再自动重播；随后 USB 检测重开，把线插回即自动重连。
- **修复：投屏时车机桌面状态栏消失**（0.2.3 起引入）。方控桥曾把
  `setting_global_fullscreen_tencentiot` 在**整个投屏会话**期间置 1——它是 WeCar
  ROM 的「腾讯 IoT 全屏」开关，副作用是全局隐藏系统状态栏：只要连着手机，回到
  车机桌面状态栏就不见。现在该位只在投屏页可见期间置 1、离开即还原，App 冷启动
  时还会清理上次进程被杀留下的残留位，桌面状态栏全程完好。
- **新增：从车机读取热点「名称 & 密码」一键按钮**。连接设置页新增「从车机读取热点
  名称与密码」：优先走反射直读，被 ROM 签名权限拦下时自动经无障碍助手从系统热点
  页抓取并回填（需要授权 QPlay 热点助手，页面直达），两条路都不通则如实提示。
- **清理死配置**：移除设置中的 BYD 通道诊断、「音频队列容量」（ICCOA-only 构建里
  无消费方，改了没有任何效果）。投屏 Surface 增加固定帧率提示（按设置的投屏帧率）。
- **构建支持双版本**：全屏版（默认，`resizeableActivity=false`）与浮窗版
  （`-Pfloating=true`，ROM 停靠窗口、可保留底部栏）分开出包，CI 一并产出。
# QPlay 0.2.2（iCAR03 fork）— 2026-11-16

- **UI 简约美化（车机质感）**。设置列表全面卡片化：每条设置从无底色行升级为
  圆角卡片（20dp、微描边、统一内边距与节奏），分类标题更紧凑（accent 色、
  0.12 字距），列表侧边距对齐卡片；主色向现代饱和蓝收敛（浅色 #1D5FD6→#2563EB，
  夜间 #A6C8FF→#8FB3FF），背景更纯净（#EEF2F9→#F3F5F9），边框弱化一档；
  首页大卡与弹窗统一 24dp 圆角；首页右栏移除冗余大图标、说明文字层级弱化
  （15sp→14sp）。所有颜色仍走 da_* 换肤令牌，深浅色两套同步更新。
- 0.2.1 的方控转发/60fps/HEVC/5GHz 预填不变，待上车验证。
# QPlay 0.2.1（iCAR03 fork）— 2026-11-16

- **新增：iCAR03 方控（方向盘媒体键）转发**。WeCar ROM 把方向盘媒体键派给系统里最近活跃的
  MediaSession，而 QPlay 在 ICCOA-only 清理后不再持有任何 MediaSession——方控在投屏中
  无人接收，切歌/控制歌词全部失效。新增 `SteeringWheelKeyForwarder`：投屏期间创建并激活一个
  声明 `STATE_PLAYING` 的前台 MediaSession 接管媒体键，经既有 `CommManager.sendKey` 管道
  转发到手机（重映射、蓝牙侧路由、去重照常生效）；断连即释放，按键还给系统。长按连发不转发。
  设置 → 通用 →「方向盘按键转发」可关（默认开，保存即时生效）。投屏页同时记录每个原始按键
  的日志（`adb logcat -s QPlay` 可直接读键码，用于映射非标准键）。
- **新增：投屏帧率设置（默认 60）**。此前 cast_fps 只能 adb 写偏好；现在设置 → 视频 →
  「投屏帧率」（15/30/60）可见可改。低端车机音频饥饿/带宽拥塞时可回 30。
- **新增：H.265（HEVC）投屏视频（默认开）+ 5GHz 信道白名单**。UCarConfig 声明
  `setSupportHevc(cast_hevc)` 与 `setAllowed5gChannels(36..48, 149..165)`（对齐 Carlink
  默认集）：HEVC 同画质更省带宽；5G 白名单让 P2P 建链不再被锁在 2.4G。两者均重启后生效。
- **仓库迁移**：应用内更新源、Release 页链接、关于页源码链接全部指向 iCAR03 fork
  `gitee.com/deku772/MiAuto`（fork 自 guo-zhc/MiAuto，上游致谢保留在关于页）。
- **沿用本 fork 既有修复**：WeCar ROM 全屏（`resizeableActivity=false`）；UCAR SDK 音频
  缓冲修复（恒速 1.0x、500ms 水位、欠载恢复满水位、丢弃阈值放宽）。
- **验证**：release 包已注入 ICCOA SDK dex 并用发布密钥重签；装车实测全屏/音频/更新链路。
# QPlay 0.2.0 — 2026-11-06

- **修复：热点闸自锁 —— 开热点后一直连不上，只能杀掉应用重开**。0.1.15 的门禁只在
  `onInitSuccess()` 判一次：若启动那一刻热点尚未开启，`doAdvertise()` 被拦直接返回，
  本进程此后再也不会走 `startAdvertise()`、`advertisingArmed` 一直是 false，30 秒看门狗
  也因「未授权」直接退出；随后打开热点只刷新界面、不自动起链（刻意的取舍），
  于是 SDK 一条广播都发不出去。2026-11-06 18:43 实机复现：手机每约 5.6 秒连上 BLE 又断开、
  提示连接失败，杀进程重开后一次连上。
- **修复：5 秒兜底自救把「等人点连接」误判成「SDK 故障」**。新增纯策略
  `com.miauto.app.FallbackRescuePolicy`（5 例单测）：SDK 已就绪、广播被准入闸主动拦下时
  返回 `SKIP_GATE_BLOCKED`，不再发那条没有 GATT 服务承接的传统 BLE 广播；
  SDK init 失败或抛异常仍返回 `RESCUE`，保住「手机至少能发现车机」的救命通道。
- **修复：兜底广播伪造「广播中」界面**。兜底广播原先复用 `canAdvertise()` 的界面副作用，
  把 `WaitingForHotspot` / `HotspotReady` 写成 `Advertising`，首页随即收起「连接」按钮、
  引导弹窗被收掉并提示「正在启动互联」。现在独立走 `canAdvertiseForFallback()`：只判热点、
  不改阶段、不弹引导窗；被拦时仅把界面退回等待态。
- **修复：热点就绪后「连接」按钮不可见**。`IcocaBridge.refreshHotspotReadiness()` 改以
  `isAdvertisingArmed`（SDK 是否走过起链流程）为事实源：只要没起链、也没停机或会话，
  就把界面拉回「车载热点已就绪」并摆出「连接」按钮。仍然**不自动起链**、不碰用户的热点开关。
- **文案**：「等待开启车载热点」提示由「返回后会自动继续」改为「返回后点「连接」继续」，
  简/繁/英/西/俄/阿六语言同步，不再给出错误预期。
- **行为不变**：热点开关仍归用户；QPlay 不因热点事件自动起链，也不自行开关热点。
- **验证**：单元测试 701 例全绿（含新增 5 例）；release 包已注入 ICCOA SDK dex 并用发布密钥重签。
- **已知限制**：沿用 0.1.15 —— 点「连接」后 SDK 若判定热点不可复用，仍可能先
  `stopTethering` 再重建并报 10003；MIUI 自带「自动关闭热点」与 QPlay 无关；
  热点模式下需手动点一次「连接」。

# QPlay 0.1.15 — 2026-10-30

- **新增：车载热点闸**。「车载热点」模式下，**每次**拉起蓝牙广播前都检查设备热点是否已开启；
  未开启时本轮不广播，主屏停在「等待开启车载热点」并弹窗引导去系统设置 —— 避免手机能扫到车机、
  却在入网阶段静默失败（10003/10008）。Wi-Fi Direct 模式不做任何探测。判定收敛在纯策略
  `com.miauto.app.AdvertiseGate` 并配单元测试；闸点落在 SDK 真正发声的两处（`doAdvertise()` 与
  兜底广播），首次起链、手动连接、刷新配对码、30 秒空转重播全部覆盖。
- **新增：热点开关的所有权交还用户**。QPlay 不再因热点事件自动起链：热点打开后主屏显示
  「车载热点已就绪」，需手动点「连接」才开始广播；也不存在任何自动开/关热点的代码路径。
  顺带移除从未实现的「自动开启热点」开关（连接设置页与设置页各一处，6 语言文案同步）。
- **修复：点「连接」后提示延迟约 30 秒**。`connect()` 原先在 `resumeLink()` 之后才写回「广播中」，
  覆盖了热点闸刚设置的等待态，并触发一次假的「已放行」迁移把刚排上的引导弹窗收掉；改为先置
  状态、由闸最后裁决，提示现在 200 ms 内出现。
- **修复：热点复用注入太晚**。热点开启后的字段注入由 800 ms 防抖改为立即执行 + 200 ms 补一次，
  避免 SDK 先完成「当前热点不可复用」判定、进而 `stopTethering` 把用户刚打开的热点关掉。
- **修复：看门狗在未授权时重播**。新增「广播已被授权」（`advertisingArmed`）判据：只有真正发过
  广播的链路才允许 30 秒空转重播；被热点闸拦下时也不再排重播计时器。
- **已知限制**。用户点「连接」之后，SDK 若仍判定热点不可复用，会先关闭热点再重建（第三方应用
  无权重开，最终报 10003）——属 SDK 内部行为，本版通过提前注入降低概率但无法杜绝。

# QPlay 0.1.14 — 2026-10-25

- **新增：竖屏屏幕方向**。「设置 → 基本 → 屏幕方向」现为三选项：系统缺省 / 横向 / 直向。
  该设置**只作用于上报给 ICCOA SDK 的画布顺序**（竖屏短边在前、横屏长边在前、系统缺省
  透传当前窗口方向），不旋转应用自身界面。规则收敛到纯策略类
  `com.miauto.app.ScreenSizePolicy`，各上报点共用，并配单元测试。
- **方向变更为会话级生效**。投屏画布（UCarConfig 的 screen/video 尺寸）在 SDK 初始化时
  定死、运行期不可改，因此投屏中修改方向会弹「需重新连接生效」（立即断开 / 保持当前连接，
  下次断开时生效）；未投屏时修改方向，下一次建立连接即按新方向协商。
- **修复：「系统缺省」下转屏后重连仍是旧方向**。待机屏点「连接」走的是 `reAdvertise()`
  捷径——只拿旧 config 重播。于是转过屏幕再连接，手机端仍按上次的画布编码。现在手动连接前
  会先重量一次屏幕：量到的画布与 SDK 初始化时灌入的不一致（或存在挂起的方向重init）时，
  拆掉 SDK 完整重初始化，让本次连接按真实方向协商；`start()` 的重播分支带同样的判断。
  判定本身是纯函数（`ScreenSizePolicy.needsRenegotiation`）并配单测；画布没变时重连仍旧
  即时恢复，不增加连接耗时。
- **修复：在线升级签名预校验误判**。QCX Android 10 上 `getPackageArchiveInfo` 不回填
  `signingInfo`，下载的 APK 被读成 0 张证书，正常升级被误拦为密钥不符；archive 侧
  补充 `GET_SIGNATURES` 回退链，比对逻辑拆为纯函数并配单测。
- **已知限制**。(1) 会话中途改方向不会立即生效，而是在下一次连接时生效——设置页提供
  「立即断开」选项。(2) 手机端 CarWith 对竖屏编码画布的兼容性未经实车验证：若手机端
  只按横屏渲染，竖屏车机上画面会被裁切或缩放。(3) 「系统缺省」取的是**应用窗口**的方向：
  若系统里把本应用锁定了方向，投屏画布会跟随该锁定值。

# QPlay 0.1.13 — 2026-10-25

- **修复：SDK 车机图标解码的 NPE 刷屏**。SDK 的 `BitmapUtil` 对 `BitmapFactory.decodeResource`
  的返回值直接压缩；本工程只注入 SDK dex、从不合并其资源，图标资源 id 永远解析不到，
  解码返回 null，每次密钥协商都会在 `receivedClientHello` 里抛一条 `Bitmap.compress` 空指针。
  现由应用侧同名类（`com.ucar.vehiclesdk.util.BitmapUtil`）遮蔽修复——类加载顺序上 app 的 dex
  先于注入的 `classesN.dex`，同名类永远先命中应用版本；解码失败回退内置默认图标
  （`assets/ic_ucar_default.png`），两条路都失败时安全降级。因运行期引用只来自注入 dex、
  编译期不可见，另配了 ProGuard keep 规则防止 R8 把该类当死代码剥离。
- **新增：Wi-Fi Direct 卡片的热点冲突引导**。连接页探测到车载热点开启
  （`CarHotspotStatus` 三级回退探测）时，提示热点会占用无线射频、可能导致
  Wi-Fi 直连建链失败（错误码 10003/10008），并提供跳转系统设置的入口——
  第三方应用无权自行关闭系统热点。探测结果为 UNKNOWN 时按「未开启」处理，不做阻塞。
- **「车载热点」模式说明；升级引导改由发版说明承担**。「车载热点」选项说明改为明示：
  该模式仍通过 Wi-Fi Direct（P2P）与手机连接——手机无法通过热点访问互联网，
  手机端也不会显示已连接 Wi-Fi 的提示；数据经局域网传输、连接更稳定，
  代价是需要手动开启车载热点。两种无线模式的操作说明末尾均带「保存配置并重启应用」提醒。
  升级步骤本身——安装后清除本应用既有数据、手机端删除原有配对记录后重新配对、
  切换模式后重启——记录在发版说明（`docs/releases/v0.1.13.md`）中，不再在应用内展示；
  本版曾试做过页面顶部「更新须知」，发布前移除。

# QPlay 0.1.12 — 2026-10-25

- **新增 AP / P2P 硬互斥**：设置里选「车载热点」→ 只开 `supportSoftAP`、关闭 `supportP2P`；
  选 Wi‑Fi Direct（或默认）→ 只开 P2P。两个开关在构造上互为反相，物理上不可能同开。
  历史遗留的 `both` 偏好在启动时自动收敛：有有效热点凭据→`ap`，否则→`p2p`，并打出收敛日志。
- **「车载热点」模式的已知限制与规避方案**：若在触发连接前手机**已经连着车机热点**，
  CarWith 的状态机会跳过入网步骤——它认为通道已就绪，于是从不向车机端口发起 TCP 连接，
  会话在 20 秒后以 `key negotiation not finished` 中止（`10008`）。
  **规避方案（实机验证有效）：在手机 Wi‑Fi 设置里关掉该车机热点的「自动回连 / 自动加入」。**
  只要触发连接时手机不处于已连该热点的状态，AP 通道即可正常建立。
  根因在**手机端 CarWith 的入网判定**，应用层无法从根因修复：第三方应用无权拆除或
  重建系统热点（`getSoftApConfiguration` 自 API 28 起抛 `SecurityException`；
  `getHardwareAddress()` 在 Android 11+ 返回占位 MAC `02:00:00:00:00:00`；
  `/proc/net/arp`、`ip link`、`dumpsys wifi` 均不暴露 AP BSSID）。
- **AP 存量客户端看门狗补偿（实验性）**：手机在会话开始前就连上车机热点（上车自动回连的
  常态）时，SDK 的 20s 接入看门狗因「无人监听客户端列表」永不撤除，到点误杀会话（`10008`）。
  0.1.12 起协商开始后：① 反射注册 `SoftApCallback` 拿权威客户端列表（SDK 在热点复用分支
  不注册回调）；② 兜底轮询以邻居表 + `/system/bin/ping` 真 ICMP 探测存量客户端。
  任一通道确认有客户端即镜像 SDK 的接入分支：撤看门狗并补发「客户端已接入」通知，
  让会话正常建立；探测不到时不干预，行为退回原状。
- **候选名单补入 `wlan0`**（`ApServiceInjector`）：单 radio 车机在 Wi‑Fi 关闭（与热点互斥）后，
  ROM 可能把 AP 挂在 `wlan0` 上复用；注入器仅在 `transport=ap` 时运行，此时 STA 已关，
  扫到的 `wlan0` 必为 AP 口，不会误抓 STA 地址。
- **AP 通道探测新增 `HotspotClientProbe`**：用 `/system/bin/ping` 发真 ICMP（
  `InetAddress.isReachable` 在普通 App 上因缺 `CAP_NET_RAW` 退化为 TCP/7 恒失败），
  `ip neigh` 用绝对路径调用，并输出首探诊断日志（tether IP / 网段）。
- **已知限制**：AP 模式下车机侧拿不到热点真实 BSSID（Android 11+ MAC 隐私策略），
  下发给手机的 MAC 为占位值 `02:00:00:00:00:00`；因此依赖 MAC 定位热点的手机端流程
  在「手机已预先连接该热点」时无法完成。
- **AP 通道排查要点**：① 确认手机 BLE 广播能被车机收到（RSSI ≥ -60 dBm 门限）；
  ② 抓 `dumpsys wifi` 看 STA/AP/P2P 三态；③ AP 通道下手机是 GC‑AP 模式加入，不显示在
  MIUI Wi‑Fi 设置页（「手机没连热点」是假象），需用 `ip addr` 看热点网段接口验证。

# QPlay 0.1.11.1 — 2026-10-23

- 新增 **「仅 5G」开关**（设置 → 基本 →「CarWith 投屏」分区，默认关）：ICCOA 路的 P2P 组由小米 UCar SDK 建立，SDK 内部把工作信道复位成 0（自动选），App 拿不到建组参数。开关打开后做两件事：建组前用隐藏 `setWifiP2pChannels` 把整机 P2P 工作信道请求到 5G；组建起后读 `p2p0` 的实际频率，落在 2.4G 就停机并在主页提示原因（停机不自动重连，不存在「拒了又连」的循环）。
- **「请求 5G」只能做到尽力而为**：实测小米平板（Android 14）上该请求始终返回 `refused (reason=0)` —— 已有 P2P 组时 AOSP 本就不允许改 operating channel，而 UCar 建组时还会用 `set channel to 0` 把限制抹掉。所以真正生效的是**事后校验**那一半；日志里「请求未生效」在有组存在时属正常。
- 信道限制存在 supplicant 里、会活过本进程，因此「关掉开关」「落在 2.4G 停机」「彻底停止」三个出口都会主动撤销，不留给车机的其它 Wi-Fi Direct 用途。

# QPlay 0.1.11 — 2026-10-23

- 新增**在线更新**：设置页「信息」类新增「检查更新」入口，读取 Gitee 发布页比对最新版本与当前版本，有新版时入口亮红点，点击后下载并安装。**投屏会话期间入口与提示均不可用**——静默安装会重启进程、打断链接，是本 App 不可触碰的不变量；且门禁在「下载完成→安装」之间会重查，不是只在点击时查一次（下载要几十秒，司机可能中途开始投屏）。
- 数据源双实现、同一契约：默认解析发布页 HTML（无 token、无限流），解析不到再走发布 API 兜底。两边归结成同一份发布列表：精确匹配期望附件名 `QPlay-<版本>.apk`，排除 debug 包与源码包；页面结构变化时打出诊断日志（字节数、候选数、逐条跳过原因），不再静默显示「无更新」。
- 下载先校验再安装：流式落盘同时计算 SHA-256，与 APK 同目录公布的校验值比对通过后才原子改名；64MB 硬上限 + 剩余空间预检，防止被劫持/故障响应写满分区。安装前再比对签名证书——sha256 只证明文件与仓库一致，不证明密钥正确，而密钥不对正是过去要等 15MB 下载完才暴露的 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
- 安装通道：root / Shizuku 静默 `pm install -r`（解析 Success/Failure）→ 个别 ROM 收紧 external files dir 可读性时复制到 `/data/local/tmp` 重试 → 回退系统安装界面，且先用 toast 说明走了哪条路、为什么回退。签名解析与 pm install 在后台线程执行，只有 root/Shizuku 授权弹窗回主线程，授权慢也不会 ANR。
- 自动检测默认关闭（`adb shell settings put global miauto_update_check 1` 开启，手动入口随时可用）；开启后冷启动 30s 检测一次，最短 24h 间隔，连续失败退避最多 7 天。`miauto_update_source api` 可按需切 API 兜底。

# QPlay 0.1.10.1 — 2026-10-22

- BYD HUD 通道门的包名白名单改为**构建注入**（原先写死在 `BydStandaloneHudOutput` 里）。白名单里只有上游包名，本 fork 改了 `applicationId` 之后门禁就把自己的 release 判成不合法，**通道 A 永远打不开**。现在名单统一放在 `app/build.gradle.kts`、注入 `BuildConfig`，release 构建的身份与名单漂离时直接构建失败，不再静默关掉这条通道。debug 变体刻意不在名单里 —— 它不会装进车，门禁本就该拒绝它。
- 通道 B/C 不再因为「组件探针没回应」就被判不可用：只有原厂接收包确实缺失时才关闭，探不到只作为信息行打进报告，诊断不再把一套能用的环境说成坏的。
- 诊断补上设备行与判定行；仪表屏拆成两行，区分「没有副屏」与「有副屏但未共享」。
- CarServer 属性服务移入 debug，release 不再带。

# QPlay 0.1.10 — 2026-10-22

- 「深色模式」的三条判定链（应用主题、CarWith 投屏转发、Android Auto 单色滤镜）合并成一份纯策略。此前是三份各写一套的 `when` 分支，其中两份在「取不到读数」时安静地返回 `false`（= 白天）—— 本机没有光照传感器时「光照传感器」就等于恒白天，没有 `car_mode` 时「大灯 ILL+」也等于恒白天，用户看到的只是「设了不生效」。现在把「这一次到底算不算得出来」明确成一个标志位，算不出来就不许给值，一律按规则回退深色（一条规则才可预测）。
- 修好「选日出/日落，到点不切换（恒深色）」。根因不是天文算法，是坐标判据：旧规则要求「有定位且不超过 10 分钟」，而 CarWith 构建下根本没有定位来源（GPS 采样原本只在 Android Auto 连上时启动），于是永远没有坐标、永远深色；即使将来补上 GPS，车停一晚第二天早上也会被判成没有坐标。现在只要**有过**一次定位（不限年龄，与「按区域」同一口径）或用户显式设置了固定点即可计算，并随链路起停拉起/停止定位采样。内置的默认坐标（成都）不再算作有效坐标 —— 否则会把「不切换」换成「在错误时刻切换」，按经度算北京偏约 49 分钟。
- 车机昼夜现在会报给手机：会话期间通过 `notifySwitchDayOrNight` 把车机的白天/夜间转发过去，手机会跟着换主题（默认开，`settings put global miauto_daynight_forward 0` 可关）。另有只读诊断采样（5 秒一次，把三张 `Settings` 表里与昼夜相关的 key 变化打进报告），用于上车确认这台车究竟用哪一路信号；强制值必须用 adb 显式打开。
- 新增浅色皮肤：界面颜色全部改成成对的主题令牌（`da_*`，`values/` 与 `values-night/` 各一套），深色下与此前逐像素一致。此前 `da_*` 只有深色一份，浅色模式下首页恒为深色；系统状态栏/导航栏也改成跟随主题（原来写死黑底白图标，浅色下是一整条黑边）。
- 昼夜判定不再每 5 秒重新取三次坐标、也不再每 5 秒遍历三张 `Settings` 表（那是正在解码 30fps 的同一台低端车机）。诊断用的全表重扫改为 30 秒一次，转发只用读几个 key。

# QPlay 0.1.9 — 2026-10-21

- 异常掉线后的重连更干净、更快。车机不再一收到 `CAST_DISCONNECTED` 就立刻重新广播，而是等紧随其后的 `DISCONNECTED`（它才带真实断开原因）再决定，避免手机端/用户主动断开时抢跑一次多余的重新广播、撞上还在回收的 Wi-Fi 直连组（上车日志里那串 `10003` / `10008` 反复失败、近 80 秒才连回的根因）。万一那条后续回调迟迟不来，3 秒兜底会自行重连，链路不会被悬空。
- 无线建链类失败（`10003` / `10006` / `10008`）改为指数退避（1.2 → 2.4 → 4.8 → 8 秒封顶），不再固定间隔硬撞，给射频重建组网留时间；其它失败维持熟悉节奏，一旦连上即清零退避。
- 修复音乐断音的根因。车机会向 SDK 询问「每个音源用什么音频属性」，而我们此前一律回答「不表态」，于是所有音源共用同一套默认属性；SDK 正是以这套属性作为音频焦点的记账键，结果**手机通知和音乐被记成了同一个焦点持有者**。通知一放完就把「那个」焦点归还掉，音乐接下来的每一帧都被丢弃，只能等看门狗来救（实测一份上车日志里 5 段这样的空窗、共 42.4 秒，最长一段 12.5 秒）。现在每个音源声明自己的焦点身份，不再出现一声提示音把音乐带走。非音乐音源一律改用可压低的 transient 身份（用一般暂时丢失那档会让 SDK 真的暂停音乐轨，深缓冲恢复时本身就带一个爆破音加一坨积压涌出）。导航与语音助手的**播放**属性额外与焦点属性对齐，好让车机用它自己那张映射表把播报送到预留的那一路；该表在 API 29 无法从应用侧查询，因此做成 adb 一行可改的运行时覆盖，并在每次建播放器时把实际生效的身份打进日志。这也更正 0.1.9 里留下的一句说明——当时判定这条路是死胡同，实际错的是**取值**（通知去申请永久焦点会真的把音乐永久挤掉），不是这条路本身。
- 修复导航播报与通知音发碎：SDK 对所有非音乐音源把预缓冲写死在允许范围的最下限 100ms，而手机对这些流从不下发更大的值，于是一句话里要反复回填等待（实测 11 句导航出现 52 次回填等待、12 次句首数据被丢弃），同期音乐因手机把水位给到 300ms 而一次都没回填。现在非音乐流的导航与通知水位抬到 250ms（SDK 对这一档只接受 100~300ms，越界会被静默丢弃，故有专门校验）；音乐与通话不参与。已知未覆盖：铃声/系统音/语音助手走同一条路径但本次没有实车样本，未一并改动。
- 音频看门狗现在会区分焦点是怎么没的。`AUDIOFOCUS_ABANDONED` 表示焦点是**我们自己**放掉的，不存在要等它让开的持有者，于是约 1 秒后就重新申请；而被抢走、被策略拒绝这两种仍保留 4 秒宽限——抢太早只会把车机自己的收音机、导航顶掉。自己放掉的这一类占实测静默时长的 67%。
- 会话建立时新增一段音频拓扑快照：输出设备及其类型、是否存在独立音频总线、真实存在的音量组、扬声器电话状态。「导航该用哪个 usage 才会被车机送到它预留的那一路功放通道」这张表整个在应用层之下，API 29 也查不到通道数，而 DiAuto 报告只收应用日志 —— 没有这段数据，车机侧的通道适配只能是猜。
- 已知残留：通话音源今天仍与音乐共用同一把焦点键，本次刻意未动（改它会牵涉 SDK 的通话态与 MediaSession，需要实车通话场景单独验证）。另外音源身份拆开后，QPlay 在音频焦点栈里从 1 个条目变成最多 5 个，提示音现在会真的去申请 transient 焦点——若实车反馈「有提示音时收音机跳」，就是这里，回收方式是让对应音源单独退回共享状态。
- 修复「投屏页看着看着自己跳回 QPlay 主页」，以及 QPlay 无缘无故盖掉车机其它界面。蓝牙自启动在**每一次**已配对手机的 ACL 重连时都会把首页拉到前台——这条链路是成串抖动的：一份上车日志里有 25 次，最密的一分钟 8 次，其中 7 次的 17～60 毫秒后投屏页就 onPause。首页与投屏页是两个独立任务，把前者提到前台等于直接盖住后者。现在自启动照旧每次唤醒服务，但只有在「没有投屏在显示」且「前一分钟内没有自启动拉起过界面」时才拉起界面。原来那道「已连接就不打扰」的闸门之所以从不生效：它判的是 Android Auto 的连接状态，而纯 ICCOA 构建整程都不会报已连接。WiFi 自启动走同一道闸门、共用同一段冷却：它是靠全屏意图通知摸到同一个界面的（那是绕过 Android 10 后台启动限制的唯一通路），而且它会被蓝牙事件唤醒的那个服务再跑一遍——两条各开一个窗口的话，正好会连着触发两次。首页现在也会记下每次是谁把它提到前台的——单实例重入此前在日志里完全不留痕迹。
- 「跟随手机回桌面」（`PHONE_GO_HOME`）从无条件服从改为有判据。手机在车机每次换面后约一秒就会重复上报一次，于是车机和司机开始抢屏幕：投屏→桌面→点图标→投屏。现在换面后 5 秒内的上报按回声处理，车机真的跟随过一次之后 10 秒内的重复上报一律忽略；手机的反向信号 `BACK_TO_FOREGROUND` 此前被直接丢弃，现在用它清掉「已跟随回桌面」状态，使下一次真按 Home 立刻生效。已知代价（有意承担）：出画后 5 秒内的那一次真 Home 可能被吞掉。

# QPlay 0.1.8.1 — 2026-10-18

- 修复「快速在投屏页与非投屏页之间来回切，回来后画面定在某一帧不动」：返回时排的「主动重绑」任务在页面离开后仍会执行，把投屏重新挂到一张即将销毁的 Surface 上，紧随其后的暂停失败会让 SDK 重建解码器（要等手机下一个关键帧）。现在这个任务只在页面真的处于前台时执行，离开即撤销；另加一条兜底：连续约 8 秒探不到画面就主动重绑一次输出面。
- 回到投屏页后，只要手机没有送来新画面，就一直保留离开前的最后一帧：撤掉占位图的判据从「定时器到点」改成「投屏画面上真的出画了」，因此也不再有「最长停留时间」这个上限。此前手机息屏或停在桌面不出帧时，占位图一到点就撤掉，露出下面的纯黑。
- 画面恢复的那一刻，「正在恢复投屏画面…」提示与占位图一起撤下。
- 异常断连（阶段回到「广播中」）时占位图立即撤掉，不会把上一轮会话的画面一直留在屏上。
- 最后一帧占位图按投屏画面的真实分辨率缓存，恢复时不再发虚：原先 2880x1800 的画面会被缩到 1920x1200 存下来，铺满屏幕时又被放大 1.5 倍。内存吃紧时会退到半尺寸，仍开不出位图才放弃占位。
- 分辨率与屏幕密度一律在运行时从系统读取，代码里不再有写死的屏幕宽高：此前协商用的屏幕尺寸默认值是 1920x720、上报的 DPI 写死 320 且物理/逻辑口径还是反的，在屏幕尺寸不同的车机上会让手机按错误的画布编码（画面拉伸、触摸偏移）。现在取不到就延迟重试，而不是拿一个「常见值」顶上；取值不缓存，每次调用都现问系统。

# QPlay 0.1.8 — 2026-10-17

- 回到投屏页不再先黑一下：Surface 重新挂载期间会保留离开前的最后一帧，等手机推来新画面再淡出切换。仍会剩下的那一小段取决于手机下一次编码的时间，车机侧无法消除。
- 方向盘媒体键重新生效（上一首 / 下一首、播放 / 暂停），且一次按压不再下发两个相反动作。
- 在车机上点「断开连接」就是真的断开：车机停止广播，手机不会自己连回来；网络抖动造成的掉线仍会自动重连。
- 修掉「已连接、手机在放歌、车机却没声音」：连线建立即取得音频焦点，并按音频类型分别记账。
- 面向低端车机：传统 BLE 广播兜底、Wi-Fi Direct / 本机热点与 USB 建链、Android 9 起也能导出诊断报告。
- 投屏期间持有 Wi-Fi 低延迟锁与 CPU 部分唤醒锁；低端车机投屏帧率默认 30fps。

其他车机与持续性能不作保证。

# QPlay 0.1.1 — 2026-10-13

- 仅文案修正，行为与 0.1.0 完全一致。ICCOA CarLink 是小米、OPPO、vivo 联合发起的标准，因此首页、「关于」「支持」页面、法务声明与文档统一改为并列书写「小米 CarWith / OPPO Car+ 车联 / vivo Jovi InCar」，不再只提小米。
- 首页法务声明补充了 ICCOA CarLink 的说明：它是由三家联合发起的车内互联标准，手机侧前端分别是 CarWith、Car+ 与 Jovi InCar。
- 新增繁体中文首页文案。此前该语言下没有对应文案，会显示英文。

# QPlay 0.1.0 — 2026-10-13

- QPlay 首个版本：把小米 CarWith、OPPO Car+ 车联与 vivo Jovi InCar 带上车的车机端应用，以 DiAuto Pro 与 Open Headunit 为基座。
- 手机侧协议改用 ICCOA CarLink，不再依赖 Android Auto。车机通过蓝牙与 Wi-Fi（Wi-Fi Direct 或本地热点）与手机配对，也支持 USB。
- 以独立包名 com.miauto.app 安装，可与 DiAuto 在同一台车机上共存。
- 全面采用 QPlay 品牌：毛玻璃风格 MA 启动图标与开屏、自有应用名、自有「关于」与「支持」页面。
- 面向车机的首页会显示 CarLink 配对码，并提供连接、诊断、自动连接、显示与性能、权限等设置。
- 支持诊断报告导出与自动重连；沿用 DiAuto 与 Open Headunit 的界面与主题。
- 继承全部多语言支持，含简体中文与繁体中文。

其他车机与持续性能不作保证。

> AI生成
