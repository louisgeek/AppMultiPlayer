# AppMultiPlayer

Android HLS 多路播放验证工程，基于 Media3/ExoPlayer。

## 工程结构

```
settings.gradle.kts
├── :player-core    → player-core/     唯一播放内核（PlayerManager / PlaybackConfig 等）
└── :multi-player   → multi-player/    唯一 app（三入口 + PlaybackService）
```

- 全工程仅两个模块，产出唯一 APK；media3 经 `api` 传递，内核零分叉。
- 三入口共用 `BasePlaybackActivity`，禁止播放逻辑分叉。
- `PlaybackService`（`MediaSessionService`）负责后台续播与通知栏媒体控件，仅单路接入。
- `applicationId`：`com.louisgeek.appmultiplayer`。

## 三入口

| 入口 | Activity | 说明 |
|---|---|---|
| 单路基准 | `.SinglePlayerActivity` | URL 输入 + 轨道详情 + 完整控制条；焦点交回 ExoPlayer 自管 |
| 多路同屏 | `.MultiPlayerActivity` | N=2/3/4 网格 + 全路联动 + 点击切音源；支持 `--ei count` / `--esa urls` 参数直达 |
| 一致性自检 | `.SelfCheckActivity` | 七项本地守卫，输出 PASS/FAIL |

桌面图标进入 `.EntryActivity`，只做路由。`PlaybackService` 仅单路接入。

## 行为契约

- **线程模型**：`PlayerManager` / `MultiPlayerManager` 的公开 API 只在主线程调用。
- **单路（N=1）**：缓冲水位逐字段等于 `SINGLE_STREAM_BUFFER`（20s/20s），不启用多路网格与联动；`onStop` 不释放播放器，Bundle 兜底恢复；分片走 `SimpleCache`（LRU 256 MB），网络栈 OkHttp（替换点收敛在 `PlaybackDataSources`）。
- **多路（N≥2）**：每路一个 Player；组合层保证**单焦点 / 单音源 / 总缓冲预算守恒 / 逐路错误隔离**。
  - 缓冲总量守恒：max 水位按 1/N 分配，N 路之和恒为 60s（N=2→30s，N=3→20s，N=4→15s）。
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
./gradlew check          # lint（warningsAsErrors）+ 全量单测（111 例）+ 结构契约守卫
./gradlew :multi-player:assembleDebug :multi-player:assembleRelease   # Release 走 R8 + 资源收缩
```

- **守卫**：`ProjectStructureTest`（结构契约）、Android Lint、GitHub Actions CI、自检页七项。
- **发布签名**：`keystore.properties`（参考 `keystore.properties.example`）或环境变量注入，缺失时 release 保持 unsigned。
- **真机场景验证**：`python scripts/scenario_check.py`（S1 单路 / S2 N=2 / S3 N=4 / S4 同步起播 / S5 错误恢复）。

```bash
# adb 直达（三个入口仅在 debug 变体临时 exported=true）
adb shell am start -n com.louisgeek.appmultiplayer/.EntryActivity
adb shell am start -n com.louisgeek.appmultiplayer/.MultiPlayerActivity --ei count 4
adb shell am start -n com.louisgeek.appmultiplayer/.MultiPlayerActivity --ei count 2 --esa urls "https://a.example/x.m3u8,https://b.example/y.m3u8"
```

## 监控与诊断

- **指标**：`PlaybackMetrics` 采集起播耗时、重缓冲、掉帧等；`adb logcat -s AppPlayerMetrics`；上报替换点 `Telemetry.metricsSink`。
- **崩溃**：`CrashLogger` 写 `filesDir/crashes/`（保留 5 份），可经 `Telemetry.install` 注入上报通道。
- **上报 endpoint**：`./gradlew assembleDebug -PmetricsEndpoint=... -PcrashEndpoint=...`（已真机端到端验证）。
- **文案**：中文默认（`player-core/res/values`），英文 `values-en`。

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

## 已知边界（demo 范围）

- 单进程共享 `PlayerManager`，未接 `MediaController` 跨进程控制。
- 多路（N≥2）不挂 `MediaSessionService`（一个 session 只能绑一个 Player）。
- 未接 DRM/Widevine、字幕、多音轨、帧级同步。
- MIUI 会拦截仪器测试跨 UID 启动 Activity，相关用例已跳过，AOSP/模拟器可正常执行。
