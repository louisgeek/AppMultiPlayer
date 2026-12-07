# AppMultiPlayer

Android HLS 多路播放验证工程，基于 Media3/ExoPlayer。

## 终态工程结构

```
settings.gradle.kts
├── :player-core    → player-core/    唯一播放内核（PlayerManager / PlaybackConfig / PlaybackDataSources / PlaybackSession / PlaybackTexts / PlaybackMetrics）
└── :multi-player   → multi-player/   唯一 app（三入口 + PlaybackService）
```

- **构建映射显式指向唯一源码树**：`settings.gradle.kts` 中 `:multi-player → file("multi-player")`，
  不存在 `multi-player/app` 旧副本（否则会产出旧的单页 APK）。
- **内核零分叉**：全工程只此一份，media3 经 `api` 传递，壳层不重复声明依赖。
- **三入口共用 `BasePlaybackActivity`**（边到边 / insets / 系统栏 / 状态汇聚），禁止三份播放逻辑分叉。
- **单路前台服务**：`PlaybackService`（`MediaSessionService`）持有同一个 `MediaSession`，负责后台续播、
  通知栏媒体控件与耳机/蓝牙媒体键；播放器仍由 `PlaybackHolder` 进程级单例唯一持有。
- `applicationId` / namespace 保持 `com.louisgeek.appmultiplayer`，保留升级安装路径。
- 全工程仅 `:player-core` 与 `:multi-player` 两个模块，产出唯一 APK。

## 设计原则

- **单路是单路的最优**：N=1 只走单路入口，内核无损耗——焦点交回 ExoPlayer 自管、
  `bufferForStreamCount(1)` 逐字段等于 `SINGLE_STREAM_BUFFER`、轨道详情直通、无同步调度器，
  不承担任何多路开销。
- **多路是多路的最优**：N≥2 每路独立 Player，组合层**单焦点 / 单音源 / 总缓冲预算守恒 / 逐路错误隔离**，
  各路专属能力独立发挥，不为了兼容单路而稀释多路体验。
- **单路没有多路的负面引入**：单路入口不启用多路网格 UI、不走全路联动 API、不创建 `MultiPlayerManager`。
- **项目整体最优**：单 app + 唯一内核 + 共用壳基类 + 单一构建入口 + 可复现的验收守卫，
  常见场景（单路 / N=2 / N=3 / N=4 / 自检）各自最优。

## 三入口

| 入口 | Activity | 说明 |
|---|---|---|
| 单路基准 | `.SinglePlayerActivity` | URL 自由输入 + 预置流 + 轨道详情 + 重试 + 完整控制条；焦点交回 ExoPlayer 自管 |
| 多路同屏 | `.MultiPlayerActivity` | N=2/3/4 按钮 + 多画面网格 + 全路联动 + 点击切音源 + 错误格单独重试；支持 `--ei count N`（N=1..4）与 `--esa urls <a,b,c>` 逐路指定 URL 直达 |
| 一致性自检 | `.SelfCheckActivity` | 七项纯本地守卫 → PASS/FAIL，真机手动项单列不计入判定 |
| 后台播放服务 | `.PlaybackService` | `MediaSessionService` + 前台通知；仅单路接入，多路不进服务 |

桌面图标进入 `.EntryActivity`（MAIN/LAUNCHER），只做路由，不持有播放器。

## 行为契约

> **线程模型**：`PlayerManager` / `MultiPlayerManager` 的公开 API 只在主线程调用（Media3 应用线程契约），
> 多路联动依赖主线程天然串行；不自行创建播放线程。

### 单路基准 / N=1

- **N=1 只走单路入口**，多路入口不提供「1 路」按钮。
- 缓冲水位逐字段等于 `SINGLE_STREAM_BUFFER`（30s / 60s），不因多路代码而缩水。
- 焦点交回 ExoPlayer 自管：短暂失焦走内置 duck，不由组合层统一暂停。
- 轨道详情直通 UI；`onStop` 只记录状态不释放，Bundle 兜底进程被杀恢复。
- MediaSession 挂接（耳机/蓝牙/媒体控件）；session activity 指向本页，点系统媒体卡片可回到前台。
- 播放器固定高度，控制区整体可滚动：小屏/横屏不会把状态与轨道信息挤出屏幕。
- 单路入口不创建 `MultiPlayerManager`、不加载网格/联动 UI、不建同步调度器。
- **后台续播 / 通知**：`PlaybackService` 以 `MediaSessionService` 前台化；通知栏可播放/暂停/seek，
  耳机/蓝牙媒体键直达；`onTaskRemoved` 只在无播放意图时停服务，划掉任务卡片不掐断正在播的音频。
- **退出不误杀**：Activity 销毁时仅在「已停止且不在播放」时释放播放器；后台播放中保留实例，
  重新进入页面直接复用（`addListener` 会立即回放当前状态，不会出现空白 UI）。
- **离线缓存**：分片走 `SimpleCache`（LRU 256 MB），playlist 直连避免直播窗口读到过期内容。
- **网络栈**：OkHttp（HTTP/2、连接池复用、跨协议重定向），替换点收敛在 `PlaybackDataSources`。

### 多路同屏（N≥2）

- 每路一个 Player，`playAll / pauseAll / seekAllTo` 主线程串行联动，seek 为绝对位置。
- **单焦点**：组合层只持有一个 `AudioFocusRequest`，每路 `handleAudioFocus=false`；
  用户主动 `pauseAll` 会释放焦点，`playAll` 重新申请；短暂失焦暂停并按各路意图恢复，永久失焦不自动恢复。
- **单音源**：只有音源路启用音频轨（`TRACK_TYPE_AUDIO` 未禁用），其余路真禁音频解码并 volume=0；
  点击画面切音源，点击错误格单独重试该路。
- **缓冲总量守恒**：max 水位按 1/N 分配，N 路之和固定等于单路 60s，避免内存随 N 线性放大。

  | N | min | max | N 路 max 总量 |
  |---|---|---|---|
  | 1 | 30s | 60s | 60s |
  | 2 | 15s | 30s | 60s |
  | 3 | 10s | 20s | 60s |
  | 4 | 10s | 15s | 60s |

- **逐路错误隔离**：一路失败只影响该路，错误文案粘滞不被 `STATE_IDLE` 覆盖，其余路继续。
- `onStop`（N≥2）整体释放，回前台/进程重建时按**原路数与播放意图**重建（不会悄悄退回单路空壳）；
  N=1 与单路同生命周期；N≥2 不挂 MediaSession。
- **焦点被拒策略（demo）**：平台拒绝焦点时仍照常播放，避免静默无画面；产品化应改为提示或降级。
- **同步边界**：只有控制同步（主线程串行下发），无跨 Player 共享时钟，
  **不承诺帧级同步、不做多路同时出声**。

## 核心能力边界（明确不做）

| 非目标 | 原因 |
|---|---|
| 帧级（逐帧）同步 | Media3 无跨 Player 帧级 API，需改渲染层，投入产出比差；服务端打 SEI/帧序号是唯一正解 |
| 跨设备/跨屏同步 | 需 NTP/PTP 分布式时钟协议，超出本工程 |
| 同一时刻多路同时出声 | 引入混音与多焦点复杂度；业界普遍单音源 |
| 动态降路"内核零成本无损" | Media3 LoadControl/焦点构造期固定，只能重建换内核，代价是黑屏重播 |
| 进程被杀后的自动续播 | 前台服务已覆盖正常后台播放；进程被系统杀死后不自动拉起/续播 |

## 构建与验收

```bash
./gradlew test        # 全量单测：111 例（:player-core 51 + :multi-player 60，0 失败）
./gradlew check       # 验收总入口：lint（warningsAsErrors）+ 全量单测（结构契约在 ProjectStructureTest）
./gradlew :multi-player:assembleDebug :multi-player:assembleRelease   # 单一 APK（Release 走 R8 + 资源收缩）
```

### 验收守卫（防止「改新树不生效 / 装到旧 APK」复发）

| 守卫 | 位置 | 断言 |
|---|---|---|
| `ProjectStructureTest` | `multi-player/src/test` | `:multi-player` 指向 `multi-player/` 唯一源码树等结构契约，`./gradlew test` 即可拦截 |
| Android Lint | `player-core` / `multi-player` | `warningsAsErrors = true`，0 error 才允许合入 |
| GitHub Actions | `.github/workflows/android-ci.yml` | push/PR 自动跑 `./gradlew check`，上传报告与 debug APK |
| 自检页七项 | `.SelfCheckActivity` | 缓冲相等、焦点分支、路数夹取、轨道回调、四入口装配（无 MainActivity）、布局 inflate、app 身份 |

```bash
# adb 直接拉起
adb shell am start -n com.louisgeek.appmultiplayer/.EntryActivity
adb shell am start -n com.louisgeek.appmultiplayer/.SinglePlayerActivity --es url <地址>
adb shell am start -n com.louisgeek.appmultiplayer/.MultiPlayerActivity --ei count 4
# 多路 URL 搭配：--esa urls 逐路指定（逗号分隔，不足按预置流循环补齐）
adb shell am start -n com.louisgeek.appmultiplayer/.MultiPlayerActivity --ei count 2 \
  --esa urls "https://a.example/x.m3u8,https://b.example/y.m3u8"
# 多路路径的 1 路（走 MultiPlayerManager N=1 分支，UI 按钮仍只提供 2/3/4）
adb shell am start -n com.louisgeek.appmultiplayer/.MultiPlayerActivity --ei count 1 --esa urls <地址>
adb shell am start -n com.louisgeek.appmultiplayer/.SelfCheckActivity
```

> 三个入口只在 **debug** 变体临时 `exported=true`，用于上述 adb 直达验收；
> release 构建仅 `EntryActivity` 导出（`src/debug/AndroidManifest.xml` 覆盖，release 不合并）。
> `PlaybackService` 仅本应用内使用，`exported=false`；需要 Android Auto/Assistant 外部控制时再放开。

### 发布签名

`keystore.properties`（已 gitignore）或环境变量二选一，缺失时 release 保持 unsigned：

```bash
cp keystore.properties.example keystore.properties   # 填 storeFile / storePassword / keyAlias / keyPassword
# 或
RELEASE_STORE_FILE=/abs/path/release.keystore RELEASE_STORE_PASSWORD=*** RELEASE_KEY_ALIAS=*** RELEASE_KEY_PASSWORD=*** ./gradlew :multi-player:assembleRelease
```

### 场景验证矩阵（真机一键执行）

```bash
# 设备空闲时执行（UI 自动化接管屏幕约 2 分钟）
python scripts/scenario_check.py          # 全部场景
python scripts/scenario_check.py S1 S4    # 指定场景
```

| 场景 | 内容 | 最近实测（测试设备 A / Android 12） |
|---|---|---|
| S1 单路点播 | 起播/首帧打点、seek、暂停恢复、后台续播 | READY 2337ms（3 轮中位数）· 后台续播 yes |
| S2 多路 N=2 不同步 | 双路独立起播 + 音源切换 | 两路均播放 · 音源切换 yes |
| S3 多路 N=4 | 并发硬解上限与路数夹取 | **4 路全部起播**，无夹取 |
| S4 同步起播量化 | N=2×3 轮各路 READY/首帧时间差 | ΔREADY 569 / 1076 / 666 ms（startAll 串行下发下的起播对齐程度） |
| S5 错误→恢复 | 坏 URL 失败提示 → 换好 URL 恢复 | 错误提示 yes · 恢复播放 yes |

> 说明：多路同步是**起播对齐**（startAll 串行下发后的时间差），不是帧级同步；
> 帧级同步需自建共享时钟，仍是明示的非目标（见下表）。

### 缓冲参数调优（数据驱动）

单路缓冲按业界实验数据（Reddit ExoPlayer 30% 提速实验 + 官方 HLS 指南）重新调参：

| 参数 | 调优前 | 调优后 | 依据 |
|---|---|---|---|
| 起播门槛 | 2.5s（官方默认） | **1.5s** | 实验 >2s 加载时长 -17.7%、重缓冲 -4.8% |
| 重缓冲恢复量 | 5s（官方默认） | **1.5s** | 恢复所需再缓冲 -70%，不增加连续卡顿 |
| min/max 水位 | 30s / 60s | **20s / 20s** | Drip-Feeding 匀速填充（抗抖动）；内存峰值 75MB → **25MB**（10Mbps） |

真机 A/B（3 轮中位数）：起播 READY 与调优前持平（2311 → 2337ms）——起播时长由 CDN 下载主导，
门槛降低的收益在快网下不显著；确定收益为**内存峰值 -66%** 与弱网抗抖动（drip-feeding）。
多路 N≥2 缓冲总量独立预算 60s（N=1 与单路逐字段等价），守卫见 `PlaybackConfigTest`。

### 性能与基准

冷启动基线（测试设备 A，Android 12，benchmarkRelease，5 轮中位数）：
timeToInitialDisplayMs median **531.7**（min 523.6 / max 567.8）。

### 监控与诊断

监控闭环的装配中心在 `reporting/Telemetry`：

- `MetricsSink`（core）：`PlayerManager` 在 READY / stop / release 时回调指标快照，默认 `MetricsSink.LOG`（`adb logcat -s AppPlayerMetrics`）；生产接上报 SDK 时替换 `Telemetry.metricsSink`；
- `CrashReporter`：崩溃在本地落盘之外可注入上报通道（默认 logcat），替换点 `Telemetry.install(context, reporter)`。
- endpoint 经打包参数注入：`./gradlew assembleDebug -PmetricsEndpoint=... -PcrashEndpoint=...`；
  **已真机端到端验证**：`adb reverse` + 本地 HTTP 接收端，播放指标（startupMs/rebuffer/带宽）与崩溃 JSON
  均完整到达接收端（崩溃上报在独立线程执行并限时等待，避免 NetworkOnMainThreadException 且不拖住崩溃流程）。

- 播放指标：`PlaybackMetrics` 采集起播耗时、重缓冲、掉帧、音频欠载、加载错误、码率估计；
  logcat `adb logcat -s AppPlayerMetrics`，并通过 `PlayerManager.Listener.onMetrics` 预留上报接入点。
- 崩溃日志：`CrashLogger` 写入 `filesDir/crashes/crash-*.txt`（保留最近 5 份），
  不改变系统默认崩溃行为；生产可在此转发 Crashlytics/Sentry。
- 本地化：状态/错误/轨道文案在 `player-core/res/values`（中文默认）与 `values-en`（英文）；
  app 文案同样提供 `values-en`。

## 预置测试流

| 名称 | URL | 类型 |
|---|---|---|
| BipBop 4x3 | `https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_4x3/gear1/prog_index.m3u8` | TS 单码率 |
| xgplayer fMP4 | `https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/hls/xgplayer-demo.m3u8` | fMP4 多码率 |
| BipBop 16x9 | `https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8` | TS 多 variant |
| BipBop fMP4 | `https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8` | fMP4 byterange |
| Mux BBB | `https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8` | TS 多码率 |
| Tears of Steel | `https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8` | TS 点播 |
| Unified 直播 | `https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8` | TS 直播 |

## 验收状态（2026-12-06 复核）

- ✅ `./gradlew check` 通过：结构守卫、lint（warningsAsErrors，0 issue）、96 单测、APK 四入口断言全绿。
- ✅ **终态复核（2026-12-07，测试设备 A，Android 12 / API 31，debug 包）**：
  `assembleDebug` + 全量单测（111 例，0 失败）通过，真机重装成功。
  真机实测三类场景全过：7 个预置 URL 纯单路 READY 852~4829ms（0 失败）；
  多路 URL 搭配 N=2（点播+直播 / fMP4+TS）/ N=3 / N=4 逐路 READY（0 次播放失败）；
  多路路径 N=1（`--ei count 1`）READY 1699ms，音源第 1 路播放中，与单路入口同量级。
- ✅ `:multi-player:assembleDebug` 通过：8,690,791 B，manifest 含 `Entry / Single / Multi / SelfCheck / PlaybackService`，无 `MainActivity`。
- ✅ `:multi-player:assembleRelease` 通过：R8 + 资源收缩，2,157,651 B；配置签名后 v2/v3 校验通过。
- ✅ **真机冒烟（2026-12-07，测试设备 A，Android 12 / API 31）**：单路 BipBop 起播正常；
  `PlaybackService` `isForeground=true`、通知栏媒体控件可见；按 Home 后台 6s 仍在播放
  （position 持续增长）；媒体键 pause/play 生效；重新进入单路页状态/轨道自动回填；N=2 两路均播放。
- ✅ 缓冲总量守卫：N=1..4 的 `N × max` 均等于 60s，`PlaybackConfigTest` 锁定。
- ✅ 焦点语义守卫：`pauseAll` 释放焦点、`playAll` 重新申请，`MultiPlayerManagerFocusTest` 锁定。
- ✅ **真机实证（2026-12-06，`测试设备 A，Android 12 / API 31`）**：
  - 安装成功，入口页三入口可见；单路 BipBop 4x3 首帧 **2372ms**、READY **2423ms**，轨道信息正常。
  - N=3：三路首帧 **396 / 1936 / 3973ms**，三路均播放，音源第 1 路高亮，0 崩溃。
  - N=4：3 路正常播放，第 4 路 `ERROR_CODE_DECODER_INIT_FAILED` 被**单独隔离**，其余路不受影响；
    该设备 1080p 并发硬解实例低于 `maxSupportedInstances` 建议值，属已知边界（见 `DecoderCapabilityProbe`）。
  - 自检页 7 项全 PASS；入口切换 0 崩溃。
- ⚠️ **仪器测试环境限制**：MIUI 会拦截测试进程跨 UID 启动无 launcher filter 的 Activity，
  `connectedDebugAndroidTest` 在单路/多路页会长时间等待；已改为 `ActivityScenario.onActivity` 直接断言、
  移除 Espresso、显式补 `androidx.test:runner`，并在 Xiaomi 设备上跳过这两个页面用例。
  AOSP/模拟器可正常执行；本机以真机手工清单为准。
- 🕘 历史数据（2026-12-03，测试设备 B，Android 12）：合并前 `app-single` / `app-multi` 模块的结果，
  仅作参考，**不对应本构建**。

## 已知边界（仍是 demo 范围）

- 单进程内共享 `PlayerManager`（`PlaybackHolder`），未接 `MediaController` 跨进程控制；
  多进程/外部控制场景需迁移到 controller 模式。
- 多路（N≥2）不挂 `MediaSessionService`：一个 session 只能绑一个 Player，与单焦点/单音源模型冲突。
- 未接 DRM/Widevine、字幕、多音轨、帧级同步；多路无跨设备时钟。