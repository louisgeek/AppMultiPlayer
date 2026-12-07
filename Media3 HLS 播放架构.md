# Media3 HLS 播放架构

- HLS 点播：m3u8 URL → 网络请求与 playlist 解析 → 分片获取 → Demux 解封装 → Decode 音视频解码 → 音视频同步 → 视频渲染（Surface 上屏）/ 音频输出（AudioTrack / 设备 offload）

## 模块选型表

| # | 模块 | Media3 / ExoPlayer 方案业内最佳实践 | 最终选型 |
|---:|---|---|---|
| 1 | 源入口 | MediaItem 直配：URI 指向 multivariant playlist 自动自适应选 variant，URI 不以 .m3u8 结尾时显式 `setMimeType(MimeTypes.APPLICATION_M3U8)`；也可手动创建 HlsMediaSource，仅需要定制 DataSource/解析策略时才下沉；master playlist `#EXT-X-STREAM-INF` 标注 CODECS 可启用 chunkless preparation 加速起播 | MediaItem 直配 + 显式 HLS MIME 兜底；chunkless preparation 经内容侧 CODECS 标注自然获得。原因：框架自动装配 HLS 模块、改动面最小，无下沉 HlsMediaSource 的定制需求 |
| 2 | 网络请求 | `DataSource.Factory` 统一设置请求头、超时和网络栈（可换 OkHttp/Cronet）；网络栈推荐序：API 34+ HttpEngine → Google Play Services 版 Cronet（HTTP/2 + HTTP/3 QUIC 对自适应流收益最大）→ OkHttp（无 GMS 兜底，增量 <1MB）→ DefaultHttpDataSource（流媒体非 app 主要功能时官方认可）；全 App 共享单网络栈实例复用连接池；鉴权头经 Factory/`ResolvingDataSource` 注入；回放场景叠加 `SimpleCache`+`CacheDataSource`（缓存实例全局单例） | **OkHttp + SimpleCache**：`PlaybackDataSources` 进程级单例，HTTP/2、连接池复用、跨协议重定向；分片走 LRU 256MB 缓存，`.m3u8` playlist 直连避免直播窗口读到过期内容。后续换 HttpEngine/Cronet 只改一处 |
| 3 | Playlist 解析 | `HlsPlaylistParser` 解析 master/media playlist、分片由 DataSource 读取（框架内解析，无可替代的第三方解析器）；直播 delta updates 与 blocking playlist reload 降低刷新开销；内容侧按官方「高质量 HLS」产出（精确分片时长、`#EXT-X-INDEPENDENT-SEGMENTS`、demuxed 音视频、直播 `#EXT-X-PROGRAM-DATE-TIME`、直播窗口 ≥1 分钟） | 引入 `media3-exoplayer-hls` 后由 `DefaultMediaSourceFactory` 自动装配默认解析。原因：客户端侧无可定制收益，解析负担的优化空间主要在内容侧 |
| 4 | 选流 / ABR | 框架按带宽、缓冲、设备能力自动切换 variant；定制经 `TrackSelectionParameters` 约束式选流（`setMaxVideoSizeSd`、码率上下限、preferredAudioLanguage，一次声明作用于 playlist 全部 MediaItem）；`DefaultTrackSelector` 高级项（mixed-MIME 自适应、tunneling 偏好）；逐 track 手动指定仅特殊场景 | `DefaultTrackSelector` 默认参数，选中轨道经 Listener 上报。原因：无清晰度/语言偏好业务需求，默认 ABR 已按带宽+设备能力工作；约束式选流留作后续演进点 |
| 5 | Demux 解封装 | 内置 Extractor（MPEG-TS / fMP4(CMAF) / ADTS / MP3）输出规范化格式/samples、框架处理封装差异；渐进式流恒定码率 seek 开 `DefaultExtractorsFactory.setConstantBitrateSeekingEnabled`；track 拓扑变化交框架 timeline/discontinuity 处理 | 内置 Extractor 零定制。原因：HLS 分片流不涉及 CBR 渐进式 seek 场景 |
| 6 | Decrypt 解密 | AES-128 与 DRM 各有独立流程；AES-128 内置支持（SAMPLE-AES 官方明确不支持）；Widevine 需 `MediaItem.DrmConfiguration` 构建 `DefaultDrmSessionManager`（MediaDrm/MediaCrypto 与 secure decoder；cenc 需 API 19+、cbcs 需 API 25+，HLS 仅 fMP4）；multi-key 让 license server 一次返回全部 key；clear/encrypted 混排启用 placeholder `DrmSessions` 避免段切换重建解码器 | AES-128 走内置支持，Widevine 未接入。原因：预置流均为 AES-128 或明文；Widevine 路径保留为演进方向 |
| 7 | Decode 视频解码 | `MediaCodecVideoRenderer` 按格式和平台能力选 codec、输出 Surface；异步 buffer queueing（API 31+ 默认开启，API 23+ 可手动 `forceEnableMediaCodecAsynchronousQueueing`，官方实测降低丢帧与音频欠载）；平台缺格式（如 AV1）用 media3 解码器扩展库补充而非自研回退链 | 默认 codec 选择路径零定制。原因：目标流 H.264/H.265 平台普遍支持，无扩展库引入需求 |
| 8 | Sync 同步判定 | 音频 renderer 常作 MediaClock、视频按媒体时间等待/渲染/丢帧；有音频时以音频 renderer 呈现位置为主时钟；禁止 `SurfaceTexture` 帧时间戳做跨实例时钟（官方明确零点依图像源而定）；直播变速贴帧用 `LivePlaybackSpeedControl` | 默认 MediaClock 零定制。原因：单路及各路独立播放下框架时钟策略已最优；跨路帧级同步是另一命题（见 #19） |
| 9 | Render 硬解渲染 | MediaCodec/Surface 按时钟释放帧并交给系统合成，不自设 VSYNC 循环；自研原生渲染用 `releaseOutputBuffer(index, renderTimeNs)` 指定释放时刻；TV 高分辨率卡顿评估 tunneling（设备相关、需目标机型实测） | PlayerView 默认链路（SurfaceView）。原因：标准路径功耗与时序已最优；无自研原生渲染与 TV tunneling 场景 |
| 10 | Render 软解渲染 | 官方无「自动软解回退」机制：硬解不可用时按需引入解码扩展（如 AV1 extension），输出仍走 Surface 链路；GL 后处理参考 demos/gl（ExoPlayer 输出 → SurfaceTexture → 自定义 shader，`updateTexImage` 仅 GL 线程调用） | 不接入软解扩展（平台软件 MediaCodec 由框架自动兜底）。原因：无平台标准编码之外的流，扩展库增加包体积而无对应收益 |
| 11 | Decode 音频解码 | MediaCodec 输出 PCM 统一交 `AudioSink`，重采样/passthrough/offload 按格式与设备决定；offload 经 `TrackSelectionParameters.AudioOffloadPreferences` 声明（官方定位「长时播放+灭屏」省电，但限制变速/静音跳过等效果），按内容场景启用而非全局；passthrough/offload 由框架按设备与内容格式匹配 | 默认 `AudioSink` 行为 + `AudioAttributes(USAGE_MEDIA/MOVIE)`。原因：前台短时播放 offload 省电收益不明显且牺牲变速等效果 |
| 12 | 音频缓冲 | AudioSink 管理设备供数；自研音频层遵循 AAudio/Oboe 回调铁律（回调内禁阻塞/分配/锁/I/O，供数交接用 SPSC ring 等无锁结构）；underrun 驱动 buffer 自适应；起播/恢复水位交 `LoadControl`、不在音频层重复造水位 | 内置 AudioSink 不定制。原因：上述实践框架内置实现已遵循，无自研音频层 |
| 13 | 音频输出设备 | AudioTrack/设备 offload，依设备路由与格式变化；`AudioAttributes` 随 `MediaItem` 设置（usage/contentType）；Oboe 按 performance mode 选型（点播 `PowerSaving`、交互低延迟 `LowLatency`、API 36+ 压缩流 `PowerSavingOffloaded`）；处理设备断开的 error 回调重开 | AudioTrack（内置 AudioSink 默认）。原因：Oboe 仅自研音频层时适用；设备断开重开由框架内置处理 |
| 14 | 缓冲节流 | LoadControl 管理加载/缓冲水位；`DefaultLoadControl.Builder` 显式配置替代隐式默认（官方默认 max 50s，多路 N 路各持全量有内存与带宽放大风险）；多路按路数缩减 maxBuffer（官方 feed 场景实践思路）；直播另用 `MediaItem.liveConfiguration` + `LivePlaybackSpeedControl` 控制 live offset | 单路 30s/60s；多路 max 按 60s/N 分配，N 路总量恒等于单路 60s，min 保底 10s（见 `PlaybackConfig`；总量与单路预算均有单测守卫）。原因：内存峰值由 max 决定，多路 N 倍放大是硬约束；直播场景未涉及，live 参数不启用 |
| 15 | Seek | `Player.seekTo()`，精度依分片、关键帧和 seek 参数；按精度需求选 `SeekParameters`（精确落点 `EXACT` 较慢；速度优先 `PREVIOUS_SYNC`/`NEXT_SYNC`；默认 `DEFAULT` 在目标附近容差内取 sync point）；拖动条交互用 `setScrubbingModeEnabled`（抑制播放、合并中间 seek、统计 dropped seeks）；seek 监听统一走 `onPositionDiscontinuity` | `seekBack()/seekForward()` 步长 10s，默认 SeekParameters。原因：短视频跳转体验速度优先，DEFAULT 容差可接受；无自定义拖动条 |
| 16 | 状态机 | `IDLE / BUFFERING / READY / ENDED` 四态模型；`playWhenReady` 表达播放意图、`playbackSuppressionReason` 表达抑制（scrubbing/焦点）；判定「正在播放」一律用 `isPlaying` 而非逐项比较三字段；多状态联合更新聚合在 `onEvents` 处理；错误后进 `STATE_IDLE`、重试走 `prepare()` | 三入口汇总为状态文案（纯函数可单测）+ `isPlaying` 判定。原因：UI 只有单一状态消费方，`onEvents` 聚合无收益；错误文案粘滞防覆盖由多路组合层处理 |
| 17 | 句柄 / 生命周期 | Player release 后不得再调用；实例必须单线程访问（默认主线程，UI 组件场景强制）；用完必须 `release()` 释放视频解码器等稀缺资源；后台/页面重建采用 onStart/onStop 释放-重建模式；`PlayerView` 同步 `setPlayer(null)` 解绑 | `assertNotReleased()` 统一守卫 + 幂等 release。原因：契约违规显式失败优于静默未定义行为，也便于单测暴露问题 |
| 18 | 多路源入口 | 每路一个 `Player` + `setMediaItem`；官方没有跨 `Player` 同步组合层，每路独立 Player 是唯一官方形态；同一内容的音视频分离源用官方 `MergingMediaSource` 并入单 Player（天然帧级同步）；多路并发受设备硬件解码器数量限制（部分机型 2 路即失败），需实测并发上限 | 2–4 路独立 Player + 多画面网格。原因：预置流各不相同，无 Merging 场景；并发上限的设备差异纳入 #21 边界 |
| 19 | 多路同步组 | Media3 只有单 `Player` 的 `setVideoSurface*`；`SurfaceTexture.getTimestamp()` 官方明确不能跨实例比较（零点依图像源而定）——跨路同步须自建共享时钟（单调钟 + 各路 PTS 对齐偏移）；校验用各路公开播放进度（`getCurrentPosition`、`onVideoFrameAboutToBeRendered`）；跨设备同步无官方 API（社区实践为应用层时钟协议） | play/pause/seek 全路串行联动，不实现帧级同步。原因：联动已满足 demo 的语义一致；帧级同步自建时钟成本高且官方无支持，保留为演进方向 |
| 20 | 多路渲染 / 布局 | `PlayerView` 只绑定单个 `Player`，多画面用多个 `PlayerView` 各绑一路；SurfaceView 优先：功耗显著更低（TextureView 最高增加约 30% 总功耗）、帧时序更准、支持 HDR 与 DRM 安全输出、Android TV 全分辨率渲染；仅合成/动画/透明叠加需求时用 TextureView；单画布 GL 合成参考 demos/gl | 多 PlayerView 网格 + SurfaceView。原因：无合成/动画/透明叠加需求，官方优先级明确 |
| 21 | 多路降级 / 故障 | 一路错误不必然停掉其他路，需组合层定义策略；每路注册 `Player.Listener`，`onPlayerError` 携带 `PlaybackException`（errorCode 可按网络/解码/DRM 分型）；错误后仅该路进 `STATE_IDLE`、单独 `prepare()` 重试天然不波及其他路；`LoadErrorHandlingPolicy` 定制重试与退避；组合层可定义「主路优先保时钟保音频」策略；多路并发解码器竞争设备实测 | 每路独立 Listener + 点击错误格单独重试。原因：各路对等无主从优先级，框架隔离天然不波及；低端机并发上限差异由设备实测验证 |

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
| 7 | Decode 视频解码 | ✅ MediaCodecVideoRenderer + PlayerView | ✅ 同左，每路一个 Player |
| 8 | Sync 同步判定 | ✅ 默认 MediaClock，无定制 | ✅ 各路默认 MediaClock；跨路帧级同步未实现（见 #19） |
| 9 | Render 硬解渲染 | ✅ SurfaceView（PlayerView 默认），播放期间 `keepScreenOn` | ✅ 多画面 PlayerView + SurfaceView |
| 10 | Render 软解渲染 | ○ 未接入 FFmpeg 扩展渲染器；平台软件 MediaCodec 由框架自动兜底 | ○ 同左 |
| 11 | Decode 音频解码 | ✅ `AudioAttributes(USAGE_MEDIA/MOVIE)`，重采样/offload 由 DefaultAudioSink 内置 | ✅ 同左；音频始终只启用一路（点击画面切换音源） |
| 12 | 音频缓冲 | ✅ 内置 | ✅ 内置 |
| 13 | 音频输出设备 | ✅ AudioTrack；未使用 Oboe/AAudio | ✅ 同左；组合层持有单一音频焦点（失焦记录意图/复焦按路恢复/永久失焦不自动恢复；用户暂停释放焦点、播放重新申请） |
| 14 | 缓冲节流 | ✅ `DefaultLoadControl` 自定义水位，见 `PlaybackConfig`（30s / 60s） | ✅ 单路 30s / 60s；多路 max = 60s/N，总量守恒，min ≥ 10s |
| 15 | Seek | ✅ `seekBack()/seekForward()`，步长 10s | ✅ play/pause/seek 全路串行联动；未装载媒体时 seek 被守卫拦截（预期空操作） |
| 16 | 状态机 | ✅ 三入口汇总为状态文案，纯函数可单测 | ✅ 同左；错误文案粘滞，过滤 `onPlayerError` 后的 `STATE_IDLE` 以防覆盖 |
| 17 | 句柄 / 生命周期 | ✅ `assertNotReleased()` 统一守卫 + 幂等 release；onStop 暂停并记录 URL/位置/播放意图（Bundle 兜底进程被杀），回前台按意图恢复 | ✅ onStop 整体释放稀缺解码器、回前台只恢复单路；切多路保留单路状态；旋转/深色模式经 configChanges 不中断播放 |
| 18 | 多路源入口 | — 单路工程 | ✅ 2–4 路独立 Player + 多画面网格 |
| 19 | 多路同步组 | — 单路工程 | ◐ play/pause/seek 全路串行联动；帧级同步需自建共享时钟（官方明确 SurfaceTexture 时间戳不可跨实例比较，无跨 Player 同步 API），不在本 demo 范围 |
| 20 | 多路渲染 / 布局 | — 单路工程 | ✅ 多 PlayerView 网格 + SurfaceView 优先 |
| 21 | 多路降级 / 故障 | — 单路工程 | ✅ 每路独立 Listener，`onPlayerError` 后仅该路进 IDLE、点击错误格可单独重试；低端机 4 路可能受硬件解码器数量限制，失败只影响该路 |
