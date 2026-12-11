# AppMultiPlayer

Android HLS 多路播放验证工程，基于 Media3/ExoPlayer

## 工程结构

```
settings.gradle.kts
├── :player-core    → player-core/     唯一播放内核（PlayerManager / PlaybackConfig 等）
└── :multi-player   → multi-player/    唯一 app（三入口 + PlaybackService）
```

- 全工程仅两个模块，产出唯一 APK；media3 经 `api` 传递，内核零分叉。
- 三入口共用 `BasePlaybackActivity`，禁止播放逻辑分叉；`EntryActivity` 亦继承该基类，仅做路由不承载播放逻辑。
- `PlaybackService`（`MediaSessionService`）负责后台续播与通知栏媒体控件，仅单路接入。
- `applicationId`：`com.louisgeek.appmultiplayer`。

## 三入口

| 入口 | Activity | 说明 |
|---|---|---|
| 单路基准 | `.SinglePlayerActivity` | URL 输入 + 轨道详情 + 完整控制条；焦点交回 ExoPlayer 自管 |
| 多路同屏 | `.MultiPlayerActivity` | N=2/3/4 网格 + 全路联动 + 点击切音源；支持 `--ei count` / `--esa urls` 参数直达 |
| 一致性自检 | `.SelfCheckActivity` | 八项本地守卫，输出 PASS/FAIL |

桌面图标进入 `.EntryActivity`，只做路由。`PlaybackService` 仅单路接入。

## 行为契约

- **线程模型**：`PlayerManager` / `MultiPlayerManager` 的公开 API 只在主线程调用。
- **单路（N=1）**：缓冲水位逐字段等于 `SINGLE_STREAM_BUFFER`（20s/20s，drip-feeding；起播/重缓冲 1.5s），不启用多路网格与联动；`onStop` 不释放播放器，Bundle 兜底恢复；分片走 `SimpleCache`（LRU 256 MB），网络栈 OkHttp（替换点收敛在 `PlaybackDataSources`）。
- **多路（N≥2）**：每路一个 Player；组合层保证**单焦点 / 单音源 / 总缓冲预算守恒 / 逐路错误隔离**。
  - 缓冲总量守恒：max 水位按 1/N 分配，N 路之和恒为 60s（N=2→30s，N=3→20s，N=4→15s；min 保底 10s 且与 max 留 5s 余量）。
  - `onStop` 整体释放，回前台按原路数与播放意图重建；不挂 MediaSession。
  - 同步边界：只有控制同步（主线程串行），**不承诺帧级同步、不做多路同时出声**。

## 明确不做（非目标）

| 非目标 | 原因 |
|---|---|
| 帧级同步 | Media3 无跨 Player 帧级 API；服务端打 SEI/帧序号是正解 |
| 跨设备/跨屏同步 | 需分布式时钟协议，超出本工程 |
| 多路同时出声 | 引入混音与多焦点复杂度；业界普遍单音源 |
| 动态降路零成本无损 | LoadControl 构造期固定，换内核需重建（黑屏重播） |
| 进程被杀后自动续播 | 前台服务已覆盖正常后台播放 |

## 构建与验收

```bash
./gradlew :multi-player:assembleDebug :multi-player:assembleRelease   # Release 走 R8 + 资源收缩
```

完整守卫链路（可直接执行）：

```bash
./gradlew check          # ktlint + lint（warningsAsErrors）+ 全量单测 + 结构契约守卫
```

- **守卫**：`ProjectStructureTest`（结构契约 / 文档交付物存在性）、ktlint、Android Lint、`./gradlew check`、自检页八项。
  multi-player 单测已禁用结果缓存与 up-to-date 复用（守卫含文件系统断言，缓存命中会假绿——2026-12-09 审计实证并已修复），每次 check 都真实执行；两模块单测串行执行（并行时 Robolectric 临时目录跨 JVM 竞态，2026-12-10 实测）。
- **覆盖率**（JaCoCo，仅本地单测口径，分母含 ViewBinding 生成类）：
  `./gradlew :player-core:createDebugUnitTestCoverageReport :multi-player:createDebugUnitTestCoverageReport`。
  Robolectric 沙箱类无 code location，必须 `includeNoLocationClasses=true`（排除 `jdk.internal.*`），否则覆盖率假性归零（实测误报 27%/2%）。最近一次实测（2026-12-10，新增路由/降级/格子/直达参数/自检页/双语测试后）：
  `:player-core` 行 84.2%（486/577）、分支 66.7%；`:multi-player` 行 82.7%（1181/1428）、分支 53.1%。
  未覆盖大头为设备相关分支（如 `DecoderCapabilityProbe` 的真实 MediaCodecList 路径行 48.3%）、Activity 壳层回调与真实播放管线——后者由真机 HLS 测试补（`HlsLocalServerPlaybackTest`：本地 MockWebServer 回放真分片，单路+双路播到 READY）。
- **CI**：`.github/workflows/ci.yml` 在 push / PR / 手动触发时执行同一条 `./gradlew check` + Debug/Release 构建，并上传测试/Lint 报告与 APK；本地门禁与 CI 同口径。
- **Release 签名**：复制 `keystore.properties.example` 为工程根目录 `keystore.properties` 填入真实值（文件已被 `.gitignore` 排除），或用同名环境变量注入 CI secret；四项任一缺失时 Release 保持 unsigned（可构建、不可分发）。

```bash
./gradlew :multi-player:assembleDebug
adb install -r multi-player/build/outputs/apk/debug/multi-player-debug.apk
```

**指标预期**（下表为历史单次观测形成的预算沿革，非统计结论；按协议复测的口径与样本见《场景验证矩阵》`docs/场景验证矩阵.md`，2026-12-10 首轮协议实测：同源双路跨度 PASS、单路 p95 超预算 FAIL，均如实记录）：

| 口径 | 预期 | 说明 |
|---|---|---|
| 同进程重播 READY | ≤ 2311 ms | 历史基线（实测 1697 ms） |
| 进程冷启 + 磁盘缓存热 | ≤ 2500 ms | 实测 2325 ms |
| 首次安装无缓存冷启 | ≤ 5000 ms | 实测 4653 ms，仅观测 |
| 单路持续播放 | 0 重缓冲 / 0 掉帧 / 0 欠载 | 默认 20 s 窗口 |
| N=2 起播 | 全路 ≤ 3000 ms，跨度 ≤ 500 ms | 实测 2346/2434 ms，跨度 88 ms |
| N=4 同源低码率 | 4 路可播、0 重缓冲 | 硬解并发能力 |
| N=4 异源高码率 | ≥3 路稳定即通过 | 弱网容量边界，不足只告警 |
| 弱网降级 | 重缓冲 ≥3 次触发该路 1 Mbps 上限 | `AppPlayerDegrade lane=N` 打点 |

上表口径已固化为可执行脚本 `scripts/scenario_check.py`（纯标准库 + adb，URL 输出自动脱敏）：

```bash
python scripts/scenario_check.py --self-test                 # 无设备自检解析逻辑
python scripts/scenario_check.py smoke --apk <path.apk>      # 入口冒烟 + 崩溃检查
python scripts/scenario_check.py single --url <m3u8>         # 单路起播耗时 + 质量快照
python scripts/scenario_check.py multi --count 2 --window 15 # 预置异源流：全路起播 / 重缓冲
python scripts/scenario_check.py multi --count 2 --urls "<m3u8>,<m3u8>"  # 同源：跨度按 ≤500ms 严格判定
python scripts/scenario_check.py degrade --window 30         # 需人工限网；只判打点，缺失记 WARN（--require-degrade 改 FAIL）
python scripts/scenario_check.py single --url <m3u8> --json  # CI 消费结构化结果（含设备/网络/缓存上下文）
```

退出码：0=全通过（含 WARN），1=存在 FAIL，2=环境错误（无 adb / 无在线设备 / 安装失败）。阈值可用 `--ready-budget` / `--multi-budget` / `--spread-budget` 覆盖。

**实验协议**（判定前写死，见 `docs/场景验证矩阵.md`）：每模式先 `--warmup`（默认 1）轮不计数预热，再 `--repeats`（默认 5）轮采样，报 n/min/median/p95/max；PASS 判据为 **p95 ≤ 预算**（n=5 时 p95 即最大值），n<5 只做探索并打 WARN；缓存状态须声明（默认 warm，`--clear-cache` 为冷口径且每轮 `pm clear`）；网络环境用 `--network-profile` 标签写入 JSON 报告；换设备/网络的样本不与历史直接比较，正式结论需 repeats≥10 且网络受控。

**跨度口径**：上表「≤500 ms」基线是**同源**两路（同一 m3u8，实测 88 ms）。脚本用 `--urls` 传同源地址时按 FAIL 严格判；不传则用预置异源流，跨度超出记 WARN（CDN RTT 差不是同步缺陷，真机实测同源 121 ms / 异源 863 ms）。

```bash
# adb 直达（三个入口仅在 debug 变体临时 exported=true，见 multi-player/src/debug/AndroidManifest.xml）
adb shell am start -n com.louisgeek.appmultiplayer/.EntryActivity
adb shell am start -n com.louisgeek.appmultiplayer/.MultiPlayerActivity --ei count 4
adb shell am start -n com.louisgeek.appmultiplayer/.MultiPlayerActivity --ei count 2 --esa urls "https://a.example/x.m3u8,https://b.example/y.m3u8"
```

## 监控与诊断

- **指标**：`PlaybackMetrics` 采集起播耗时、重缓冲、掉帧等；**播放中每 10 s** 发一次快照，READY / stop / release 各补一次；`adb logcat -s AppPlayerMetrics`；上报替换点 `Telemetry.metricsSink`。
- **弱网降级**：多路某路重缓冲 ≥3 次时，该路视频码率上限自动收到 1 Mbps 并弹提示，其余路不受影响；`adb logcat -s AppPlayerDegrade`。
- **重试口径**：`retry()` 会重置起播计时与卡顿计数（`loadErrors` 保留），恢复耗时不会被失败等待期污染。
- **崩溃**：`CrashLogger` 写 `filesDir/crashes/`（保留 5 份），可经 `Telemetry.install` 注入上报通道。
- **上报 endpoint**：`./gradlew assembleDebug -PmetricsEndpoint=... -PcrashEndpoint=...`（经 `BuildConfig.METRICS_ENDPOINT/CRASH_ENDPOINT` 注入，空串即关闭；已真机端到端验证）。
- **文案**：中文默认（`player-core/res/values`），英文 `values-en`。

## 预置测试流

与 `PlaybackConfig.presetStreams` 一一对应（全 HTTPS，由单测守卫）：

| 名称 | URL | 类型 |
|---|---|---|
| BipBop 4x3 | `https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_4x3/gear1/prog_index.m3u8` | TS 单码率 |
| xgplayer fMP4 | `https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/hls/xgplayer-demo.m3u8` | fMP4 多码率 |
| BipBop 16x9 | `https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8` | TS 多 variant |
| BipBop fMP4 | `https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8` | fMP4 byterange |
| Mux BBB | `https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8` | TS 多码率 |
| Tears of Steel | `https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8` | TS 点播 |
| Unified 直播 | `https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8` | TS 直播 |

## 已知边界（demo 范围）

- 单进程共享 `PlayerManager`，未接 `MediaController` 跨进程控制。
- 多路（N≥2）不挂 `MediaSessionService`（一个 session 只能绑一个 Player）。
- 未接 DRM/Widevine、字幕渲染、多音轨、帧级同步。
- N=4 异源高码率在弱网（实测下行约 2–5 Mbps）可能持续重缓冲：该路会先自动降码率（≤1 Mbps）并提示，仍不足时仍可能转圈；这是带宽容量边界，不是解码缺陷（同源低码率 4 路实测 0 重缓冲）。
- MIUI 会拦截仪器测试跨 UID 启动 Activity，相关用例已跳过，AOSP/模拟器可正常执行（不拉起 Activity 的 `HlsLocalServerPlaybackTest` 在 MIUI 真机上可正常执行）。
- 单测 Robolectric 固定 SDK 34；低版本分支（如 <API 26 的旧音频焦点路径、API 29 前解码器启发式）与多机型矩阵不在自动化覆盖内，靠真机冒烟（`scenario_check.py smoke`）兜底。
- 性能结论边界：脚本化复测样本量（默认 n=5）只够判预算达标与否，不足以宣称统计显著性；见《场景验证矩阵》的样本量与网络标定要求。
