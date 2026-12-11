package com.louisgeek.appplayer.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * 播放器组装与生命周期封装（单路）。
 *
 * 模块编号对应《Media3 HLS 播放架构.md》（最佳实践列编号 [n] 见该文档参考资料）：
 * - #1  源入口：[play] 构建 MediaItem（显式 HLS MIME），交给 MediaSource 自动路由
 * - #2  网络请求：DataSource.Factory 由 [PlaybackDataSources] 进程级单例提供，统一 UA / 超时 /
 *       跨协议重定向。官方推荐序为 HttpEngine(API 34+) > Cronet > OkHttp（[2]）——本 demo 取
 *       OkHttp（无 GMS 兜底路径、增量 <1MB），换栈只改 [PlaybackDataSources]，多路共享同一份
 *       工厂，不会退化成 N 份 engine
 * - #3  Playlist 解析：media3-exoplayer-hls 在 classpath 时 DefaultMediaSourceFactory
 *       自动装配 HlsMediaSource（内置 HlsPlaylistParser，master/media playlist 通吃）
 * - #4  选流/ABR：DefaultTrackSelector，按带宽 / 设备能力自动切换 variant；
 *       当前选中轨道经 [Listener.onTrackInfo] 上报做可观测
 * - #5  Demux：HLS Extractor 内置（MPEG-TS / fMP4 / ADTS / MP3），无需定制（[1]）
 * - #6  解密：AES-128 内置支持（SAMPLE-AES 官方不支持 [1]）；Widevine 后续经
 *       MediaItem.drmConfiguration 接入（cenc API 19+ / cbcs API 25+，仅 fMP4）
 * - #7/#9 视频解码渲染：MediaCodecVideoRenderer 输出 Surface（PlayerView 接管，默认 SurfaceView [8]）
 * - #8  同步判定：内置 MediaClock（音频时钟为主），无需定制
 * - #11~#13 音频链路：AudioAttributes + 焦点接管 + BecomingNoisy；
 *       AudioTrack 供数 / offload / 设备路由由 DefaultAudioSink 内置处理
 * - #14 缓冲节流：[loadControl] 各水位由 [bufferParams] 注入（单路显式配置 20s/20s drip-feeding，
 *       起播/重缓冲 1.5s，见 [PlaybackConfig.SINGLE_STREAM_BUFFER]，[10]）
 * - #15 Seek：[Player.seekBack]/[Player.seekForward] 用 Builder 注入的步长
 * - #16 状态机：Listener 把 IDLE/BUFFERING/READY/ENDED + playWhenReady 汇总成状态文案；
 *       ERROR_CODE_BEHIND_LIVE_WINDOW 按官方建议自动 seekToDefaultPosition + prepare 恢复（[5]）
 * - #17 生命周期：release 后所有操作被 [assertNotReleased] 拦截（契约违规直接抛出 [7]）
 * - 线程模型：所有公开方法**仅限主线程**调用（Media3 应用线程契约，已用 `@MainThread` 标注供 lint
 *   静态检查），不自行创建播放线程；多路联动依赖主线程天然串行
 * - #21 降级（单路形态）：分片加载失败由 [DefaultLoadErrorHandlingPolicy] 自动重试
 *       （次数见 [PlaybackConfig.LOAD_ERROR_RETRY_COUNT]）；错误经 errorCode 分类映射为可读文案（[5]）；
 *       错误后该路进入 STATE_IDLE，可通过 [retry] 单独 prepare() 重试并恢复原播放意图
 */
@UnstableApi
class PlayerManager(
    context: Context,
    listener: Listener,
    bufferParams: BufferParams = PlaybackConfig.SINGLE_STREAM_BUFFER,
    /**
     * 是否由 ExoPlayer 自行接管音频焦点。
     * 单路（默认 true）：交给 ExoPlayer 处理焦点与 BecomingNoisy；
     * N=1 经 [MultiPlayerManager] 时也传 true，单路壳（app-single）与 N=1 走这条路径。
     * 多路（N>=2）：必须为 false——N 个 Player 各自请求焦点会互相 LOSS 打断，
     * 改由 [MultiPlayerManager] 在组合层只持一个焦点（#21）。
     */
    handleAudioFocus: Boolean = true,
    /** 运行期文案（状态/错误/轨道）；默认随系统语言，单测可传固定语言 */
    private val texts: PlaybackTexts = PlaybackTexts(context),
    /** 指标出口（监控闭环）：默认 logcat 打点，生产注入上报 SDK 实现 */
    private val metricsSink: MetricsSink = MetricsSink.LOG,
) {
    /** UI 侧接收状态 / 轨道 / 错误事件的回调 */
    interface Listener {
        fun onStatusChanged(summary: String)

        fun onTrackInfo(info: String)

        fun onError(message: String)

        /** 错误态被清除（重新 play / retry / stop / 直播窗口追回），UI 可据此复位错误标记 */
        fun onErrorCleared() {}

        /** 播放质量快照（READY / stop 时发出；生产项目在此接上报 SDK） */
        fun onMetrics(snapshot: PlaybackMetrics.Snapshot) {}
    }

    /** 主线程监听器集合：Activity / Service / 测试可同时观察同一实例（先注册先收到） */
    private val listeners = mutableListOf<Listener>()

    /** 播放质量指标（掉帧 / 欠载 / 重缓冲 / 加载错误） */
    val metrics = PlaybackMetrics()

    // ── #4 选流/ABR：保持默认参数（自适应开启、不限画幅），后续约束在此收敛 ──
    private val trackSelector = DefaultTrackSelector(context)

    // ── #14 缓冲节流：水位由 [bufferParams] 决定（单路 / 多路缩水两套）──
    private val loadControl =
        DefaultLoadControl
            .Builder()
            .setBufferDurationsMs(
                bufferParams.minBufferMs,
                bufferParams.maxBufferMs,
                bufferParams.bufferForPlaybackMs,
                bufferParams.bufferForPlaybackAfterRebufferMs,
            ).setPrioritizeTimeOverSizeThresholds(true)
            .build()

    // ── #2 网络请求：统一请求头、超时、重定向策略由进程级单例提供（多路共享一份） ──
    private val dataSourceFactory = PlaybackDataSources.factory(context)

    // ── #21 降级：显式配置分片加载重试次数（退避沿用官方 DefaultLoadErrorHandlingPolicy） ──
    private val loadErrorHandlingPolicy: LoadErrorHandlingPolicy =
        DefaultLoadErrorHandlingPolicy(PlaybackConfig.LOAD_ERROR_RETRY_COUNT)

    private val mediaSourceFactory =
        DefaultMediaSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)

    // ── #11~#13 音频：声明用途与焦点接管，供数/offload 由 DefaultAudioSink 内置 ──
    private val audioAttributes =
        AudioAttributes
            .Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

    private val exoPlayer: ExoPlayer =
        ExoPlayer
            .Builder(context)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(mediaSourceFactory) // #3 HLS 自动路由 + #21 加载重试策略
            .setSeekBackIncrementMs(PlaybackConfig.SEEK_INCREMENT_MS)
            .setSeekForwardIncrementMs(PlaybackConfig.SEEK_INCREMENT_MS)
            .setAudioAttributes(audioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(true)
            .build()

    /** #17 供 PlayerView 绑定；读取也走守卫，避免 release 后绕过生命周期约束 */
    val player: Player
        get() {
            assertNotReleased()
            return exoPlayer
        }

    /** #16 供 UI 判断屏幕常亮（单路与多路共用） */
    val isPlaying: Boolean
        get() {
            assertNotReleased()
            return exoPlayer.isPlaying
        }

    /** #17 release 守卫：release 后再操作播放器属于编程错误，直接抛出（[7]） */
    @get:JvmName("isReleased")
    var isReleased: Boolean = false
        private set

    /** 当前播放地址（#17 状态恢复用），stop 后清空 */
    var currentUrl: String? = null
        private set

    /** 当前播放位置（多路联动 seek / 状态恢复用），release 后返回 0 */
    val currentPositionMs: Long
        get() = if (isReleased) 0L else exoPlayer.currentPosition

    /** #17 播放意图：getter / setter 均受守卫，单路/多路行为同口径 */
    var playWhenReady: Boolean
        get() {
            assertNotReleased()
            return exoPlayer.playWhenReady
        }
        set(value) {
            assertNotReleased()
            exoPlayer.playWhenReady = value
            retryPlayWhenReady = value
        }

    /** #21 重试恢复意图：记录进入错误前是否处于播放状态，重试时按此恢复播放 */
    private var retryPlayWhenReady: Boolean = false

    /** #21 重试落点：记录出错时的播放位置，重试从中断处继续而非回 0 */
    private var retryPositionMs: Long = 0L

    /**
     * #16/#21 粘滞错误态：Media3 在 onPlayerError 之后还会投递 STATE_IDLE 的状态回调，
     * 若不过滤会把刚写出的错误文案/错误标记覆盖掉（多路点击重试会因此失效）。
     */
    private var errorMessage: String? = null

    /** 当前是否处于错误态（UI 可用它阻止状态文案覆盖错误文案） */
    val isInErrorState: Boolean
        get() = errorMessage != null

    // ── 起播耗时观测（仅 logcat，不改变播放行为）──

    /** 本次 play() 的起点（elapsedRealtime，不受系统时钟调整影响） */
    private var playStartElapsedMs = 0L

    /** STATE_READY 是否已打点，避免重缓冲反复打印 */
    private var readyLogged = false

    /** 首帧是否已打点，一次 play 只记首个首帧 */
    private var firstFrameLogged = false

    /**
     * 上一次状态回调的 playbackState（重缓冲边沿判定用）。
     * notifyStatus 会被 onIsPlayingChanged/onPlayWhenReadyChanged 连带调用，
     * 若在那里见到 BUFFERING 就计数，同一卡顿会被多回调重复计数，故计数收敛到状态边沿。
     */
    private var lastPlaybackState = Player.STATE_IDLE

    /** 播放中周期打点（默认 10s）：长时播放的中途劣化不再等到 stop 才可见（监控契约） */
    private val metricsHandler = Handler(Looper.getMainLooper())

    private val metricsTicker =
        object : Runnable {
            override fun run() {
                if (isReleased || !exoPlayer.playWhenReady) return
                publishMetrics()
                metricsHandler.postDelayed(this, PlaybackConfig.METRICS_PUBLISH_INTERVAL_MS)
            }
        }

    private val playerListener =
        object : Player.Listener {
            // #16 状态机：三个入口共同决定状态文案
            override fun onPlaybackStateChanged(playbackState: Int) {
                // 重缓冲计数只认状态边沿（非 BUFFERING → BUFFERING），且只算起播就绪后的卡顿；
                // onIsPlayingChanged 等连带回调不再计数，避免同一次卡顿被重复计量（弱网降级阈值口径依赖此计数）
                if (isRebufferTransition(lastPlaybackState, playbackState, readyLogged)) {
                    metrics.recordRebuffer()
                }
                lastPlaybackState = playbackState
                // 观测点：起播耗时 = play() → 首次进入 STATE_READY（缓冲到位、可渲染）
                if (playbackState == Player.STATE_READY && !readyLogged && playStartElapsedMs > 0L) {
                    readyLogged = true
                    logTiming("READY", playStartElapsedMs)
                    metrics.recordStartup(SystemClock.elapsedRealtime() - playStartElapsedMs)
                }
                notifyStatus(playbackState)
            }

            override fun onRenderedFirstFrame() {
                // 观测点：play() → 首帧真正渲染到 Surface（用户感知的“开播”时刻）
                if (!firstFrameLogged && playStartElapsedMs > 0L) {
                    firstFrameLogged = true
                    logTiming("FIRST_FRAME", playStartElapsedMs)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = notifyStatus(exoPlayer.playbackState)

            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: Int,
            ) = notifyStatus(exoPlayer.playbackState)

            // #4 可观测：上报当前选中轨道（分辨率 / 编码 / 码率），验证 ABR 生效
            override fun onTracksChanged(tracks: Tracks) {
                notifyTrackInfo(texts.tracks(tracks))
            }

            // 外部（MediaSession 通知 / 系统媒体键 / 控制器）切源时同步 currentUrl，
            // 保证 stop/retry/状态恢复不依赖调用方一定走 play()
            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                currentUrl = mediaItem?.localConfiguration?.uri?.toString()
            }

            // #16/#21 错误路径：BEHIND_LIVE_WINDOW 自动恢复（官方建议 [5]），其余分类映射文案
            override fun onPlayerError(error: PlaybackException) = handlePlaybackError(error)
        }

    /**
     * #16/#21 错误处理入口（[playerListener.onPlayerError] 与测试共用）。
     * 标记 [VisibleForTesting]：测试直接调用以模拟连续失败，无需真实播放管线。
     */
    @VisibleForTesting
    internal fun handlePlaybackError(error: PlaybackException) {
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            recoverBehindLiveWindow()
            return
        }
        // 记录出错位置，[retry] 从中断处继续（直播源由 Player 自行 clamp 到可用窗口）。
        // 连续失败时 currentPosition 可能已归 0（STATE_IDLE 且 timeline 为空），
        // 此时保留上一次记录的落点，避免重试回 0（评审 #5）
        retryPositionMs = resolveRetryPosition(currentPositionMs, retryPositionMs)
        // 错误后不再周期打点：状态已稳定为错误，等 retry/play 重新启动 ticker
        stopMetricsTicker()
        val message = texts.error(error)
        errorMessage = message
        notifyError(message)
    }

    /**
     * #21 重试落点决策（纯函数，便于单测）：当前位置有效则更新落点；
     * 当前位置已归 0（STATE_IDLE 且 timeline 为空）时保留上次落点，避免重试回 0（评审 #5）。
     */
    @VisibleForTesting
    internal fun resolveRetryPosition(
        currentMs: Long,
        previousMs: Long,
    ): Long = if (currentMs > 0L) currentMs else previousMs

    private val analyticsListener =
        object : AnalyticsListener {
            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long,
            ) {
                metrics.recordDroppedFrames(droppedFrames)
            }

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                metrics.recordAudioUnderrun()
            }

            override fun onBandwidthEstimate(
                eventTime: AnalyticsListener.EventTime,
                totalLoadTimeMs: Int,
                totalBytesLoaded: Long,
                bitrateEstimate: Long,
            ) {
                metrics.recordBandwidth(totalBytesLoaded, bitrateEstimate)
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                metrics.recordLoadError()
            }
        }

    init {
        listeners += listener
        exoPlayer.addListener(playerListener)
        exoPlayer.addAnalyticsListener(analyticsListener)
    }

    /**
     * 注册监听器（Activity 重建时可重新挂接；重复注册同一实例会被忽略）。
     * 注册后立即回放当前快照：后台播放中重建 Activity 时，不会等到下一次状态变化才显示 UI。
     */
    @MainThread
    fun addListener(listener: Listener) {
        if (listeners.any { it === listener }) return
        listeners += listener
        val message = errorMessage
        if (message != null) {
            listener.onError(message)
            return
        }
        listener.onStatusChanged(texts.status(exoPlayer.playbackState, exoPlayer.isPlaying))
        if (exoPlayer.mediaItemCount > 0) {
            listener.onTrackInfo(texts.tracks(exoPlayer.currentTracks))
        }
    }

    /** 注销监听器（Activity onDestroy 调用，避免持有已销毁的 View 层级） */
    @MainThread
    fun removeListener(listener: Listener) {
        listeners.removeAll { it === listener }
    }

    /** 当前指标快照（诊断 / 上报接入点） */
    @MainThread
    fun metricsSnapshot(): PlaybackMetrics.Snapshot = metrics.snapshot()

    /**
     * #1 源入口：显式 HLS MIME，prepare 后立即起播；[startPositionMs] 用于生命周期状态恢复。
     * [playWhenReady] 让生命周期恢复可以一步到位（暂停态不再先播后停，避免短促出声/抢焦点）。
     */
    @MainThread
    fun play(
        url: String,
        startPositionMs: Long = 0L,
        playWhenReady: Boolean = true,
    ) {
        assertNotReleased()
        require(url.isNotBlank()) { "播放地址不能为空" }
        clearErrorState()
        metrics.resetSession()
        currentUrl = url
        retryPositionMs = startPositionMs
        // 起播耗时观测：重置本次打点，playWhenReady=false 时不计时（用户未真正起播）
        playStartElapsedMs = if (playWhenReady) SystemClock.elapsedRealtime() else 0L
        readyLogged = false
        firstFrameLogged = false
        loadAndPrepare(url, startPositionMs)
        if (playWhenReady) exoPlayer.play() else exoPlayer.pause()
        this.retryPlayWhenReady = playWhenReady
        if (playWhenReady) startMetricsTicker() else stopMetricsTicker()
    }

    @MainThread
    fun pause() {
        assertNotReleased()
        exoPlayer.pause()
        retryPlayWhenReady = false
        stopMetricsTicker()
    }

    @MainThread
    fun resume() {
        assertNotReleased()
        exoPlayer.play()
        retryPlayWhenReady = true
        startMetricsTicker()
    }

    @MainThread
    fun stop() {
        assertNotReleased()
        stopMetricsTicker()
        publishMetrics()
        clearErrorState()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        currentUrl = null
        retryPositionMs = 0L
        retryPlayWhenReady = false
    }

    /** #15 Seek：步长由 Builder 注入，对齐 10s；未装载媒体时按命令可用性守卫 */
    @MainThread
    fun seekBack() {
        assertNotReleased()
        if (!exoPlayer.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return
        exoPlayer.seekBack()
    }

    @MainThread
    fun seekForward() {
        assertNotReleased()
        if (!exoPlayer.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return
        exoPlayer.seekForward()
    }

    /** 绝对位置 seek：多路联动（#19）与状态恢复使用 */
    @MainThread
    fun seekTo(positionMs: Long) {
        assertNotReleased()
        exoPlayer.seekTo(positionMs)
    }

    /** 音量（多路时由 [MultiPlayerManager] 路由：#21 始终只启用一路音频） */
    @MainThread
    fun setVolume(volume: Float) {
        assertNotReleased()
        exoPlayer.volume = volume
    }

    /**
     * #21 真正启用/禁用音频轨道：仅把 volume 置 0 仍会解码并供数，浪费解码器与电量；
     * 用 TrackSelectionParameters 禁用音频轨道类型后，非音源路不再创建音频解码器。
     */
    @MainThread
    fun setAudioEnabled(enabled: Boolean) {
        assertNotReleased()
        val params =
            exoPlayer.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !enabled)
                .build()
        exoPlayer.setTrackSelectionParameters(params)
    }

    /**
     * #21 弱网降级：为单路设置视频码率上限（bps）。
     *
     * 由 [MultiPlayerManager] 在某路持续重缓冲时调用：DefaultTrackSelector 会在下一次选轨时
     * 收敛到不超过上限的 variant；单码率流无 variant 可降时该约束无副作用（不会打断播放）。
     */
    @MainThread
    fun capVideoBitrate(maxBitrateBps: Int) {
        assertNotReleased()
        val params =
            exoPlayer.trackSelectionParameters
                .buildUpon()
                .setMaxVideoBitrate(maxBitrateBps)
                .build()
        exoPlayer.setTrackSelectionParameters(params)
    }

    /**
     * #21 降级重试：错误后该路进入 STATE_IDLE，按官方建议（[5]）单独 prepare() 重试，
     * 不影响其他路。重载当前地址、从出错位置继续，并恢复进入错误前的播放意图（[21]）。
     */
    @MainThread
    fun retry() {
        assertNotReleased()
        val url = currentUrl ?: return
        // 以 Player 当前播放意图为准：通知栏/系统媒体键可能绕过 PlayerManager 直接 pause/play
        val wasPlaying = exoPlayer.playWhenReady
        clearErrorState()
        // 重试是一次新的起播：起播计时/卡顿计数重新计量，避免把失败等待期算进 startupMs；
        // loadErrors 保留为"本路曾反复失败"的累计证据（监控需要）。
        metrics.resetForRetry()
        playStartElapsedMs = if (wasPlaying) SystemClock.elapsedRealtime() else 0L
        readyLogged = false
        firstFrameLogged = false
        loadAndPrepare(url, retryPositionMs)
        if (wasPlaying) exoPlayer.play()
        retryPlayWhenReady = wasPlaying
        if (wasPlaying) startMetricsTicker() else stopMetricsTicker()
    }

    /** #17 生命周期：幂等 release，之后所有操作被 [assertNotReleased] 拦截 */
    @MainThread
    fun release() {
        if (isReleased) return
        stopMetricsTicker()
        isReleased = true
        publishMetrics()
        exoPlayer.removeListener(playerListener)
        exoPlayer.removeAnalyticsListener(analyticsListener)
        exoPlayer.release()
    }

    /** 构建 MediaItem 并 prepare（#1 源入口的公共路径，[play] 与 [retry] 共用） */
    private fun loadAndPrepare(
        url: String,
        startPositionMs: Long,
    ) {
        val item =
            MediaItem
                .Builder()
                .setUri(url)
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                // 通知栏/锁屏需要可读标题：取地址最后一段，缺失时回退完整地址
                .setMediaMetadata(
                    MediaMetadata
                        .Builder()
                        .setTitle(url.substringAfterLast('/').ifBlank { url })
                        .build(),
                ).build()
        exoPlayer.setMediaItem(item, if (startPositionMs > 0L) startPositionMs else C.TIME_UNSET)
        exoPlayer.prepare()
    }

    /** 打点输出：ADB 用 `adb logcat -s AppPlayerTiming` 抓取（与 AppPlayer 同一 tag，便于统一抓取对比） */
    private fun logTiming(
        phase: String,
        startElapsedMs: Long,
    ) {
        val cost = SystemClock.elapsedRealtime() - startElapsedMs
        // 只记录去除 query/fragment 的地址，避免签名 token 落进 logcat
        val safeUrl = currentUrl?.substringBefore('?')?.substringBefore('#') ?: "null"
        Log.i(TAG, "$phase costMs=$cost url=$safeUrl")
    }

    private fun assertNotReleased() {
        check(!isReleased) { "PlayerManager 已 release，不能再操作播放器（#17 生命周期）" }
    }

    private fun notifyStatus(playbackState: Int) {
        // 错误文案粘滞：Media3 的 onPlayerError 之后紧跟的 STATE_IDLE 不能覆盖错误信息
        if (errorMessage != null) return
        // 重缓冲计数不在此累计：notifyStatus 被多个回调连带调用，须在 onPlaybackStateChanged 按边沿计数（见 lastPlaybackState）
        if (playbackState == Player.STATE_READY) {
            publishMetrics()
            // 播完再 seek 回放（ENDED→BUFFERING→READY）时恢复周期打点
            if (exoPlayer.playWhenReady) startMetricsTicker()
        }
        // 播放结束不再周期打点，避免每 10s 重复上报同一份终态快照
        if (playbackState == Player.STATE_ENDED) stopMetricsTicker()
        val summary = texts.status(playbackState, exoPlayer.isPlaying)
        listeners.toList().forEach { it.onStatusChanged(summary) }
    }

    private fun notifyTrackInfo(info: String) {
        listeners.toList().forEach { it.onTrackInfo(info) }
    }

    private fun notifyError(message: String) {
        listeners.toList().forEach { it.onError(message) }
    }

    private fun notifyErrorCleared() {
        listeners.toList().forEach { it.onErrorCleared() }
    }

    /** 播放意图为 true 时启动周期打点；重复调用先清掉旧任务，避免多份定时器叠加 */
    private fun startMetricsTicker() {
        metricsHandler.removeCallbacks(metricsTicker)
        metricsHandler.postDelayed(metricsTicker, PlaybackConfig.METRICS_PUBLISH_INTERVAL_MS)
    }

    private fun stopMetricsTicker() {
        metricsHandler.removeCallbacks(metricsTicker)
    }

    /** 输出并分发一次指标快照：sink 负责上报（默认 logcat），Listener 供 UI 展示 */
    private fun publishMetrics() {
        val snapshot = metrics.snapshot()
        metricsSink.onSnapshot(snapshot)
        listeners.toList().forEach { it.onMetrics(snapshot) }
    }

    /** 官方建议（文档 [5]）：落后直播窗口时自动 seekToDefaultPosition + prepare 追回边界 */
    private fun recoverBehindLiveWindow() {
        assertNotReleased()
        clearErrorState()
        exoPlayer.seekToDefaultPosition()
        exoPlayer.prepare()
        // 追回是可恢复提示，不进入粘滞错误态，否则会被误判为需要点击重试的失败路
        listeners.toList().forEach { it.onStatusChanged(texts.behindLiveWindow()) }
    }

    /** 清除粘滞错误态并通知 UI 复位（play / retry / stop / 直播窗口追回 共用） */
    private fun clearErrorState() {
        if (errorMessage == null) return
        errorMessage = null
        notifyErrorCleared()
    }

    companion object {
        private const val TAG = "AppPlayerTiming"

        /**
         * 重缓冲边沿判定（纯函数，JVM 可测）：仅当进入 BUFFERING（上一个回调状态非 BUFFERING）
         * 且本会话已到达过 READY（readyLogged）时才算一次真实重缓冲；
         * 起播阶段的 BUFFERING（尚未 READY）不计，重复投递的 BUFFERING 不重复计。
         */
        internal fun isRebufferTransition(
            previousState: Int,
            playbackState: Int,
            readyLogged: Boolean,
        ): Boolean =
            readyLogged &&
                playbackState == Player.STATE_BUFFERING &&
                previousState != Player.STATE_BUFFERING

        /** #16 状态机：播放状态 → 可读文案（纯函数兜底，key 决策统一走 [PlaybackTextCatalog]） */
        fun statusSummary(
            playbackState: Int,
            isPlaying: Boolean,
        ): String =
            when (PlaybackTextCatalog.statusKey(playbackState, isPlaying)) {
                StatusKey.IDLE -> "状态：待机"
                StatusKey.BUFFERING -> "状态：缓冲中"
                StatusKey.READY_PLAYING -> "状态：播放中"
                StatusKey.READY_PAUSED -> "状态：已就绪（暂停）"
                StatusKey.ENDED -> "状态：播放结束"
                StatusKey.UNKNOWN -> "状态：未知状态($playbackState)"
            }

        /** #16 错误映射：PlaybackException → 可读文案 + 下一步动作建议 */
        fun errorDescription(error: PlaybackException): String = errorDescription(error.errorCode, error.errorCodeName, error.cause)

        /**
         * 错误映射（纯函数兜底）：key 决策统一走 [PlaybackTextCatalog]，
         * 与 `PlaybackTexts` 资源映射同口径；参数与 Media3 类型解耦，便于 JVM 单元测试。
         */
        fun errorDescription(
            errorCode: Int,
            errorCodeName: String,
            cause: Throwable?,
        ): String {
            val hint =
                when (PlaybackTextCatalog.errorKey(errorCode)) {
                    ErrorKey.NETWORK ->
                        "网络连接失败或超时。建议：检查网络连通性，确认该地址公网可达。"

                    ErrorKey.HTTP_STATUS ->
                        "HTTP 状态异常（${httpStatus(cause)}）。建议：404 多为地址失效，403 多为签名过期或鉴权缺失。"

                    ErrorKey.FILE_NOT_FOUND ->
                        "分片或 playlist 不存在。建议：确认 m3u8 地址与分片相对路径有效。"

                    ErrorKey.CLEARTEXT ->
                        "明文 HTTP 被拒绝。本 app 仅 debug 变体放行明文，请改用 HTTPS 或走 debug 包。"

                    ErrorKey.MANIFEST ->
                        "playlist 解析失败。建议：确认返回的是合法 m3u8，且非私有封装格式。"

                    ErrorKey.CONTAINER ->
                        "分片容器解析失败。建议：确认分片封装（TS/fMP4）与 init segment 是否完整。"

                    ErrorKey.BEHIND_LIVE ->
                        "已落后直播窗口。建议：重新 prepare 追回直播边界（点播流一般不会出现）。"

                    ErrorKey.DECODER ->
                        "解码失败。建议：该设备硬解可能不支持此编码（如 DV/HEVC 高规格），可换低规格流验证。"

                    ErrorKey.UNKNOWN ->
                        "播放错误（$errorCodeName）。建议：查看 logcat 中 ExoPlayerImpl 详细日志。"
                }
            return "错误：$errorCodeName\n$hint"
        }

        /** 沿 cause 链提取 HTTP 状态码，取不到时返回 0（纯函数，可单测） */
        internal fun httpStatus(cause: Throwable?): Int {
            var current: Throwable? = cause
            while (current != null) {
                if (current is HttpDataSource.InvalidResponseCodeException) {
                    return current.responseCode
                }
                current = current.cause
            }
            return 0
        }
    }
}
