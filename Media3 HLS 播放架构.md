# Media3 HLS 播放架构

> 播放链路：HLS 点播：m3u8 URL → 网络请求与 playlist 解析 → 分片获取 → Demux 解封装 → Decode 音视频解码 → 音视频同步 → 视频渲染（Surface 上屏）/ 音频输出（AudioTrack / 设备 offload）

## 模块选型表

| # | 模块 | Media3 / ExoPlayer 官方最佳实践（依据 [S*] 见文末） | 最终选型 |
|---:|---|---|---|
| 1 | 源入口 | MediaItem 直配：URI 指向 multivariant playlist 时按 `#EXT-X-STREAM-INF` 自动按带宽+设备能力选 variant；URI 不以 .m3u8 结尾时显式 `setMimeType(MimeTypes.APPLICATION_M3U8)`；仅需要定制 DataSource/解析策略时才下沉 HlsMediaSource [S3]。chunkless preparation **默认开启**：master playlist `CODECS` 标注齐全即免分片下载完成起播准备；仅流内含未声明的 muxed 字幕轨时才需关闭（关闭会拖慢起播，官方建议改为补齐声明）[S3]。进阶支持：HLS Interstitials（部分支持：VOD X-ASSET-URI）、CMCD、LL-HLS（Apple 低延迟）[S3] | MediaItem 直配 + 显式 HLS MIME 兜底；chunkless preparation 经内容侧 CODECS 标注自然获得。原因：框架自动装配 HLS 模块、改动面最小，无下沉 HlsMediaSource 的定制需求；Interstitials/CMCD 不在本工程范围，保留为演进点 |
| 2 | 网络请求 | `DataSource.Factory` 统一设置请求头、超时和网络栈。官方选栈推荐序：**HttpEngine（API 34+ / S 扩展 7 起的官方推荐默认栈**，HTTP/2 + HTTP/3 QUIC，零包体积增量）→ **Cronet（推荐 Google Play Services 版**，<100KB；Embedded 约 8MB；Fallback 包装内置栈、官方不推荐）→ **OkHttp**（HTTP/2、无 HTTP/3，<1MB）→ DefaultHttpDataSource（多为仅 HTTP、实现随设备；流媒体仅是 app 次要功能时官方认可）[S4]。HTTP/2 与 QUIC 对 CDN 分发的自适应流收益最大 [S4]；全 App 共享单个网络栈实例（OkHttpClient/CronetEngine）复用连接池 [S4]；鉴权头经 Factory/`ResolvingDataSource` 注入 [S6]；缓存：`SimpleCache`+`CacheDataSource`，SimpleCache 对同一目录**同时只允许一个实例**（官方示例注释应做成 app 单例），LRU 淘汰 [S4][S5] | **OkHttp + SimpleCache**：`PlaybackDataSources` 进程级单例工厂，HTTP/2、连接池复用、跨协议重定向；分片走 LRU 256MB 缓存，`.m3u8` playlist 直连避免直播窗口读到过期内容。原因：无 GMS 环境下 OkHttp 是官方推荐兜底路径且增量最小；后续换 HttpEngine/Cronet 只改一处 |
| 3 | Playlist 解析 | 框架内置 `HlsPlaylistParser` 解析 master/media playlist、分片由 DataSource 读取——客户端侧无可替代的第三方解析器 [S3]。官方支持表：直播 delta updates ✅、blocking playlist reload ✅、preload hint blocking ✅（未定长 byterange 除外）、SCTE-35 ❌ [S3]。内容侧按官方「高质量 HLS」清单产出：精确分片时长、分段间无结构变化、`#EXT-X-INDEPENDENT-SEGMENTS`、demuxed 音视频、master playlist 信息（CODECS/resolution/frame-rate/CC 声明）齐全；直播另加 `#EXT-X-PROGRAM-DATE-TIME`、`#EXT-X-DISCONTINUITY-SEQUENCE`、live window ≥1 分钟 [S3][S25] | 引入 `media3-exoplayer-hls` 后由 `DefaultMediaSourceFactory` 自动装配默认解析。原因：客户端侧无可定制收益，解析负担的优化空间主要在内容侧 |
| 4 | 选流 / ABR | 框架按带宽、缓冲、设备能力自动切换 variant [S3]；定制经 `TrackSelectionParameters` 约束式选流（`setMaxVideoSizeSd`、码率上下限、preferredAudioLanguage 等），一次声明作用于 player 全部 MediaItem；`DefaultTrackSelector` 高级项（mixed-MIME 自适应、tunneling 偏好）；逐 track 手动指定仅特殊场景 [S7]；offload 偏好同样经 `TrackSelectionParameters.AudioOffloadPreferences` 声明 [S7] | `DefaultTrackSelector` 默认参数，选中轨道经 Listener 上报。原因：无清晰度/语言偏好业务需求，默认 ABR 已按带宽+设备能力工作；约束式选流留作后续演进点 |
| 5 | Demux 解封装 | 内置 Extractor（MPEG-TS / fMP4(CMAF) / ADTS / MP3）输出规范化 Format/samples、封装差异由框架处理 [S3]；渐进式流恒定码率 seek 开 `DefaultExtractorsFactory.setConstantBitrateSeekingEnabled` [S8]；track 拓扑变化交框架 timeline/discontinuity 处理（内容侧避免分段间结构变化）[S25] | 内置 Extractor 零定制。原因：HLS 分片流不涉及 CBR 渐进式 seek 场景 |
| 6 | Decrypt 解密 | AES-128 内置支持，SAMPLE-AES 官方明确不支持 [S3]；Widevine 经 `MediaItem.DrmConfiguration` 构建 `DefaultDrmSessionManager`：**cenc 需 API 19+、cbcs 需 API 25+，且仅支持 HLS fMP4** [S2][S3]；multi-key 首选 license server 一次返回全部 key（比 multiSession 多次请求更高效可靠）[S2]；clear/encrypted 混排启用 placeholder `DrmSessions`（`forceSessionsForAudioAndVideoTracks`）避免段间重建解码器 [S2]；轮换 key 用 multiSession、离线 key set 用 setKeySetId [S2] | AES-128 走内置支持，Widevine 未接入。原因：预置流均为 AES-128 或明文；Widevine 路径（含 multi-key/placeholder session 口径）保留为演进方向 |
| 7 | Decode 视频解码 | `MediaCodecVideoRenderer` 按格式和平台能力选 codec、输出 Surface；异步 buffer queueing **API 31+ 默认开启，API 23–30 可经 `DefaultRenderersFactory.forceEnableMediaCodecAsynchronousQueueing()` 手动开启**，官方定位：可降低掉帧与音频欠载，建议在观察到掉帧/欠载、尤其 DRM 或高帧率内容的设备上按设备启用 [S15][S23]；平台缺格式（如 AV1）用 media3 解码器扩展库补充而非自研回退链 [S3]；API 36+ 另有实验性 `CONFIGURE_FLAG_USE_CRYPTO_ASYNC` [S23] | 默认 codec 选择路径零定制。原因：目标流 H.264/H.265 平台普遍支持，无扩展库引入需求；异步 queueing 已随 API 31+ 默认获得，无低端机掉帧证据前不手动开启 |
| 8 | Sync 同步判定 | 音视频同步为框架内部实现：音频 renderer 提供 MediaClock 作主时钟、视频按媒体时间等待/渲染/丢帧（源码行为，官方文档未承诺为公开契约）；官方明确 `SurfaceTexture.getTimestamp()` 的时间戳含义与零点**依图像源而定、跨 SurfaceTexture 实例不可比较**，仅适合帧间偏移 [S18]；直播变速贴帧用 `LivePlaybackSpeedControl` [S14] | 默认 MediaClock 零定制。原因：单路及各路独立播放下框架时钟策略已最优；跨路帧级同步是另一命题（见 #19） |
| 9 | Render 硬解渲染 | MediaCodec/Surface 按时钟释放帧并交给系统合成，不自设 VSYNC 循环；自研原生渲染用 `releaseOutputBuffer(index, renderTimeNs)` 指定释放时刻；TV 上 tunneling 可为高分辨率视频提供更高效路径，但**实现设备相关**、性能与可靠性差异大，官方要求在目标机型实测 [S9] | PlayerView 默认链路（SurfaceView）。原因：标准路径功耗与时序已最优；无自研原生渲染与 TV tunneling 场景 |
| 10 | Render 软解渲染 | 官方无「自动软解回退」机制：硬解不可用时按需引入解码扩展（如 AV1 extension），输出仍走 Surface 链路 [S3]；GL 后处理参考 demos/gl（ExoPlayer 输出 → SurfaceTexture → 自定义 shader，`updateTexImage` 仅 GL 线程调用）[S10] | 不接入软解扩展（平台软件 MediaCodec 由框架自动兜底）。原因：无平台标准编码之外的流，扩展库增加包体积而无对应收益 |
| 11 | Decode 音频解码 | MediaCodec 输出 PCM 统一交 `AudioSink`，重采样/passthrough/offload 按格式与设备决定；offload 经 `TrackSelectionParameters.AudioOffloadPreferences` 声明（DISABLED/ENABLED/REQUIRED，可加 gapless/变速支持约束）[S7]；官方定位 offload 为「**长播放 + 灭屏**」省电路径：短时播放或亮屏时音频功耗不显著；offload 会牺牲变速、静音跳过等效果，且设备/格式支持差异大，官方要求在目标设备实测 [S9] | 默认 `AudioSink` 行为 + `AudioAttributes(USAGE_MEDIA/MOVIE)`。原因：前台短时播放 offload 省电收益不明显且牺牲变速等效果 |
| 12 | 音频缓冲 | AudioSink 管理设备供数；自研音频层才需遵循 AAudio/Oboe 回调铁律（回调内禁阻塞/分配/锁/I/O，供数交接用无锁结构）与 underrun 驱动的 buffer 自适应；起播/恢复水位属 `LoadControl` 职责，不在音频层重复造 [S22] | 内置 AudioSink 不定制。原因：上述实践框架内置实现已遵循，无自研音频层 |
| 13 | 音频输出设备 | AudioTrack/设备 offload，依设备路由与格式变化；`AudioAttributes` 随 `MediaItem` 设置（usage/contentType），`setAudioAttributes(attrs, handleAudioFocus=true)` 即接入官方音频焦点处理 [S26]；AAudio performance mode：点播长播 `PowerSaving`、交互低延迟 `LowLatency`、**API 36+ 新增 `PowerSavingOffloaded`**（压缩流走 offload 硬件路径，仅输出流）[S22]；设备断开的 error 回调重开为自研音频层职责 | AudioTrack（内置 AudioSink 默认）。原因：Oboe 仅自研音频层时适用；设备断开重开由框架内置处理；焦点经 handleAudioFocus + 组合层单焦点策略 |
| 14 | 缓冲节流 | LoadControl 管理加载/缓冲水位；`DefaultLoadControl` **官方默认 min=max=50s**（`DEFAULT_MIN_BUFFER_MS`=`DEFAULT_MAX_BUFFER_MS`=50_000），官方建议显式配置替代隐式默认；另提供 `setBufferDurationsMsForStreaming`/`ForLocalPlayback` 分流本地与流式场景（1.11.1 Javadoc 已含）[S16]。多路并发时各路各持全量水位有内存/带宽 N 倍放大风险——按路数缩减为工程约束（官方无现成参数）；直播另用 `MediaItem.liveConfiguration` + `LivePlaybackSpeedControl`，参数优先级 MediaItem > DefaultMediaSourceFactory 全局 > 媒体自带 [S14] | 单路 **20s/20s**（min==max，drip-feeding 匀速填充）+ 起播/重缓冲 1.5s；多路**总量预算 60s**：max 按 1/N 分配（N=2→30s、N=3→20s、N=4→15s），min 保底 10s 且与 max 至少留 5s 余量，起播/重缓冲门槛与单路一致（见 `PlaybackConfig`，`PlaybackConfigTest` 单测守卫）。原因：内存峰值由 max 决定（时间优先模式），多路 N 倍放大是硬约束；单路 20s 与 README/SINGLE_STREAM_BUFFER 同口径；直播场景未涉及，live 参数不启用 |
| 15 | Seek | `Player.seekTo()`，精度依分片、关键帧和 `SeekParameters`（精确落点 `EXACT` 较慢；速度优先 `PREVIOUS_SYNC`/`NEXT_SYNC`；默认 `DEFAULT` 在目标附近容差内取 sync point）；拖动条交互用 `setScrubbingModeEnabled`（@UnstableApi）：抑制播放（`PLAYBACK_SUPPRESSION_REASON_SCRUBBING`）、合并中间 seek 并经 `onDroppedSeeksWhileScrubbing` 上报、默认禁音轨与元数据轨、提高 codec 速率、API 34+ 用 `BUFFER_FLAG_DECODE_ONLY` 跳过中间帧输出；`PlayerView`/`PlayerControlView` 需 `setTimeBarScrubbingEnabled(true)` 开启 [S13][S17]；seek 监听统一走 `onPositionDiscontinuity` | `seekBack()/seekForward()` 步长 10s，默认 SeekParameters。原因：短视频跳转体验速度优先，DEFAULT 容差可接受；无自定义拖动条，scrubbing 不启用 |
| 16 | 状态机 | `IDLE / BUFFERING / READY / ENDED` 四态模型；`playWhenReady` 表达播放意图、`playbackSuppressionReason` 表达抑制（瞬时焦点丢失/不合适音频路由/scrubbing 等）；判定「正在播放」一律用 `isPlaying`（READY && playWhenReady && 未抑制）而非逐项比较三字段 [S13]；个体回调与 `onEvents` 的官方取舍：同一逻辑响应多个事件、或联合读取多个 state+getter（如 timeline 配 currentMediaItemIndex）时官方推荐 `onEvents`（此类联合读取仅在其中安全）；仅依赖回调参数时用个体回调 [S13]；错误后进 `STATE_IDLE`、重试走 `prepare()` | 三入口汇总为状态文案（纯函数可单测）+ `isPlaying` 判定；跨字段联合读取仅在 `onEvents` 内进行。原因：状态文案只消费回调携带的新值，属官方「个体回调适用」场景（可读性更好）；错误文案粘滞防覆盖由多路组合层处理 |
| 17 | 句柄 / 生命周期 | Player 实例必须单线程访问（默认主线程；UI 组件场景强制）[S12]；`release()` 释放视频解码器等**稀缺资源**（解码器实例有限，前台 app 不及时释放会挤占他人）[S11][S12]；官方生命周期口径：非后台播放场景 **API 24+ 在 onStart prepare/onStop release，API ≤23 用 onResume/onPause** [S11]；`PlayerView` 用 `setPlayer(null)` 解绑（官方 demo 模式）[S10]；Player release 后不得再调用 | `assertNotReleased()` 统一守卫 + 幂等 release；单路 onStop 暂停并记录 URL/位置/播放意图（Bundle 兜底进程被杀），回前台按意图恢复；多路 onStop 整体释放稀缺解码器。原因：契约违规显式失败优于静默未定义行为，也便于单测暴露问题 |
| 18 | 多路源入口 | 每路一个 `Player` + `setMediaItem`；官方没有跨 `Player` 同步组合层，每路独立 Player 是唯一官方形态；同一内容的音视频分离源用官方 `MergingMediaSource` 并入单 Player（合并后时间戳天然对齐）[S19]；解码器等资源数量有限，多路并发上限必须设备实测 [S11] | 2–4 路独立 Player + 多画面网格。原因：预置流各不相同，无 Merging 场景；并发上限的设备差异纳入 #21 边界 |
| 19 | 多路同步组 | Media3 只有单 `Player` 的 `setVideoSurface*`；`SurfaceTexture.getTimestamp()` 官方明确不能跨实例比较（零点依图像源而定）[S18]——跨路同步须自建共享时钟（单调钟 + 各路 PTS 对齐偏移）；校验用各路公开播放进度（`getCurrentPosition`、`onVideoFrameAboutToBeRendered`）；跨设备同步无官方 API（社区实践为应用层时钟协议） | play/pause/seek 全路串行联动，不实现帧级同步。原因：联动已满足 demo 的语义一致；帧级同步自建时钟成本高且官方无支持，保留为演进方向 |
| 20 | 多路渲染 / 布局 | `PlayerView` 只绑定单个 `Player`，多画面用多个 `PlayerView` 各绑一路 [S10]；**SurfaceView 优先于 TextureView**：多数设备功耗显著更低（TextureView 在部分设备上最高使视频播放**总功耗 +30%**）、帧时序更准（更顺滑）、支持更高质量 HDR 输出与 DRM 安全输出、Android TV 全分辨率渲染；仅变换/透明混合/非矩形裁剪需求时用 TextureView [S9][S10]；单画布 GL 合成参考 demos/gl | 多 PlayerView 网格 + SurfaceView。原因：无合成/动画/透明叠加需求，官方优先级明确 |
| 21 | 多路降级 / 故障 | 一路错误不必然停掉其他路，需组合层定义策略；每路注册 `Player.Listener`，`onPlayerError` 携带 `PlaybackException`（errorCode 可按网络/解码/DRM 分型）；错误后仅该路进 `STATE_IDLE`、单独 `prepare()` 重试天然不波及其他路；`LoadErrorHandlingPolicy` 定制重试与退避（`DefaultLoadErrorHandlingPolicy` 显式配置次数）[S24]；组合层可定义「主路优先保时钟保音频」策略；多路并发解码器竞争设备实测 | 每路独立 Listener + 点击错误格单独重试；某路持续重缓冲（≥3 次）时该路视频码率上限自动收到 1 Mbps 并提示用户（弱网先保连续播放，不拖累其他路）。原因：各路对等无主从优先级，框架隔离天然不波及；低端机并发上限差异由设备实测验证 |
| 22 | 可观测性 | `AnalyticsListener` 提供播放全事件流（起播、缓冲、`onDroppedVideoFrames` 掉帧、`onAudioUnderrun` 音频欠载、加载错误等），是官方推荐的播放质量采集入口 [S21]（回调签名见 [S27]） | `PlaybackMetrics` 折算 AnalyticsListener 事件（只计数、不做聚合运算）+ 播放中每 10s 快照，READY/stop/release 各补一次；上报替换点 `Telemetry.metricsSink`；`adb logcat -s AppPlayerMetrics`。原因：指标口径与官方事件一一对应，长播中途劣化可观测，不依赖 stop 才上报 |
| 23 | 后台播放 / 媒体通知 | 后台续播官方路径为 `MediaSessionService` + `MediaSession`（onCreate 建 session/player、onDestroy 释放），自动生成 `MediaStyle` 媒体通知并随播放状态更新；前台服务需 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 权限与 `mediaPlayback` foregroundServiceType；**一个 MediaSession 只绑一个 Player** [S20] | 单路接入 `PlaybackService`（`MediaSessionService`）；多路不挂 session（官方单绑定约束），onStop 整体释放、回前台恢复。原因：官方形态天然覆盖后台续播与通知栏控件；多路 session 单绑定约束使官方路径不适用，明确为非目标 |

## 本项目接入状态

状态标记：✅ 已按此方案接入；◐ 部分接入；○ 框架支持但未启用（保留为演进方向）；— 该工程不涉及。

| # | 模块 | AppPlayer（单路） | AppMultiPlayer（多路） |
|---:|---|---|---|
| 1 | 源入口 | ✅ 自动路由（ExoPlayer 显式 `APPLICATION_M3U8`） | ✅ MediaItem 直配 + 显式 HLS MIME |
| 2 | 网络请求 | ✅ OkHttp（UA/超时/跨协议重定向）+ SimpleCache 分片缓存；HttpEngine/Cronet 为后续替换点 | ✅ `PlaybackDataSources` 进程级单例工厂，多路共享一份；OkHttp + 分片缓存 + playlist 直连路由；换 HttpEngine/Cronet 只改工厂 |
| 3 | Playlist 解析 | ✅ 引入 `media3-exoplayer-hls` 后由 `DefaultMediaSourceFactory` 自动装配 | ✅ 同左 |
| 4 | 选流 / ABR | ✅ `DefaultTrackSelector` 默认参数，选中轨道经 Listener 上报 | ✅ ABR 自动选流；非音源路用 `DefaultTrackSelector` 禁用音频轨道（非仅静音） |
| 5 | Demux 解封装 | ✅ TS / fMP4 均为内置 Extractor，无定制 | ✅ 同左 |
| 6 | Decrypt 解密 | ◐ AES-128 内置可用；Widevine 未接入（需 `MediaItem.drmConfiguration`） | ◐ 同左 |
| 7 | Decode 视频解码 | ✅ MediaCodecVideoRenderer + PlayerView；异步 queueing 随 API 31+ 默认开启 | ✅ 同左，每路一个 Player |
| 8 | Sync 同步判定 | ✅ 默认 MediaClock，无定制 | ✅ 各路默认 MediaClock；跨路帧级同步未实现（见 #19） |
| 9 | Render 硬解渲染 | ✅ SurfaceView（PlayerView 默认），播放期间 `keepScreenOn` | ✅ 多画面 PlayerView + SurfaceView |
| 10 | Render 软解渲染 | ○ 未接入 FFmpeg 扩展渲染器；平台软件 MediaCodec 由框架自动兜底 | ○ 同左 |
| 11 | Decode 音频解码 | ✅ `AudioAttributes(USAGE_MEDIA/MOVIE)`，重采样/offload 由 DefaultAudioSink 内置 | ✅ 同左；音频始终只启用一路（点击画面切换音源） |
| 12 | 音频缓冲 | ✅ 内置 | ✅ 内置 |
| 13 | 音频输出设备 | ✅ AudioTrack；未使用 Oboe/AAudio | ✅ 同左；组合层持有单一音频焦点（失焦记录意图/复焦按路恢复/永久失焦不自动恢复；用户暂停释放焦点、播放重新申请） |
| 14 | 缓冲节流 | ✅ `DefaultLoadControl` 自定义水位，见 `PlaybackConfig`（20s/20s，drip-feeding；起播/重缓冲 1.5s） | ✅ 多路总量预算 60s：max 按 1/N 分配（N=2→30s、N=3→20s、N=4→15s），min 保底 10s；预算与单测守卫见 `PlaybackConfig` |
| 15 | Seek | ✅ `seekBack()/seekForward()`，步长 10s | ✅ play/pause/seek 全路串行联动；未装载媒体时 seek 被守卫拦截（预期空操作） |
| 16 | 状态机 | ✅ 三入口汇总为状态文案，纯函数可单测 | ✅ 同左；错误文案粘滞，过滤 `onPlayerError` 后的 `STATE_IDLE` 以防覆盖 |
| 17 | 句柄 / 生命周期 | ✅ `assertNotReleased()` 统一守卫 + 幂等 release；onStop 暂停并记录 URL/位置/播放意图（Bundle 兜底进程被杀），回前台按意图恢复 | ✅ onStop 整体释放稀缺解码器、回前台只恢复单路；切多路保留单路状态；旋转经 configChanges 不中断播放；深色模式刻意不拦截 uiMode（重建后按状态恢复，避免主题色残留） |
| 18 | 多路源入口 | — 单路工程 | ✅ 2–4 路独立 Player + 多画面网格 |
| 19 | 多路同步组 | — 单路工程 | ◐ play/pause/seek 全路串行联动；帧级同步需自建共享时钟（官方明确 SurfaceTexture 时间戳不可跨实例比较，无跨 Player 同步 API），不在本 demo 范围 |
| 20 | 多路渲染 / 布局 | — 单路工程 | ✅ 多 PlayerView 网格 + SurfaceView 优先 |
| 21 | 多路降级 / 故障 | — 单路工程 | ✅ 每路独立 Listener，`onPlayerError` 后仅该路进 IDLE、点击错误格可单独重试；单路持续重缓冲时自动降码率（≤1 Mbps）并提示；低端机 4 路可能受硬件解码器数量限制，失败只影响该路 |
| 22 | 可观测性 | ✅ `PlaybackMetrics`（AnalyticsListener 折算掉帧/欠载/起播/重缓冲）+ 10s 快照 + `Telemetry.metricsSink` | ✅ 同左；弱网降级另打点 `AppPlayerDegrade` |
| 23 | 后台播放 / 媒体通知 | ✅ `PlaybackService`（`MediaSessionService`）后台续播 + 通知栏媒体控件 | — 多路不挂 session（官方单 Player 绑定约束，README 非目标） |

## 与官方推荐的偏离及理由

| 偏离点 | 官方推荐 | 本工程取舍 | 理由 |
|---|---|---|---|
| 网络栈 | API 34+ 优先 HttpEngine，无 GMS 走 Cronet | OkHttp（HTTP/2） | demo 无 GMS 兜底诉求且增量最小（<1MB）；替换点收敛在 `PlaybackDataSources` 一处 |
| onEvents 聚合 | 同一逻辑响应多事件时推荐 onEvents | 个体回调为主 | 状态文案只消费回调携带的新值，属官方「个体回调适用」场景；跨字段联合读取已集中在 onEvents |
| scrubbing mode | 自定义拖动条场景应开启 | 未启用 | 无自定义拖动条；启用反而增加资源占用 |
| audio offload | 长播放+灭屏按需启用 | 未启用 | 前台短时播放收益不明显，且牺牲变速/静音跳过 |
| chunkless 前置条件 | 内容侧补齐 CODECS | 依赖预置流现状 | BipBop/Mux 等预置流已声明 CODECS；接入自有内容时按官方「高质量 HLS」清单验收 |
| 帧级同步 | 无官方跨 Player 支持 | 仅控制同步 | README 非目标；服务端打 SEI/帧序号是正解 |
