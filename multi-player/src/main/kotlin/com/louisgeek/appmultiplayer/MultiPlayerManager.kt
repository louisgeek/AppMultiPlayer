package com.louisgeek.appmultiplayer

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appplayer.core.DecoderCapabilityProbe
import com.louisgeek.appplayer.core.PlaybackConfig
import com.louisgeek.appplayer.core.PlaybackMetrics
import com.louisgeek.appplayer.core.PlayerManager

/**
 * 多路并发播放管理（对应架构文档 #18-21 与最佳实践列）。
 *
 * 模块编号对应《Media3 HLS 播放架构.md》（[n] 见该文档参考资料）：
 * - #18 多路源入口：每路独立 Player + setMediaItem。官方没有跨 Player 同步组合层（[7][15]），
 *       本类是应用层组合：统一生命周期、联动控制、音源路由
 * - #14 多路缓冲：按路数缩水 LoadControl（[PlaybackConfig.bufferForStreamCount]），
 *       避免 N 路各持全量水位（官方默认 min=max=50s）造成内存与带宽放大（[10]）
 * - #19 多路同步组：play/pause/seek 对全部路串行下发（主线程循环，天然串行）。
 *       起播存在各路就绪时间差；帧级同步需自建共享时钟（官方明确 SurfaceTexture 时间戳
 *       不可跨实例比较 [11]），超出本 demo 范围
 * - #21 多路降级：每路独立 Player.Listener，一路错误只影响该路（其自身进入可恢复路径），
 *       其余路继续；某一"路"持续重缓冲（≥ [PlaybackConfig.MULTI_DEGRADE_REBUFFER_THRESHOLD] 次）
 *       时对该路单独收敛视频码率上限（[PlaybackConfig.MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS]），
 *       并上报 UI 提示——弱网下先保连续播放，不拖累其他路；音频始终只启用一路
 *       （其余路用 TrackSelectionParameters 真正禁用音频轨道、不再解码供数，volume 归零双保险，[21]），
 *       点击画面切换音源。
 *       关键：N>=2 时音频焦点由本组合层统一持有，单路实例一律 handleAudioFocus=false——
 *       N 个 Player 各自请求 AUDIOFOCUS_GAIN 会互相 LOSS，后请求者一起播就把先请求者打断。
 *       N=1 时焦点交回唯一的 ExoPlayer 自管、轨道详情直通 UI——与 AppPlayer 单路完全同一条
 *       代码路径（N=1 无损耗对齐，缓冲水位由 bufferForStreamCount(1) 天然等于单路口径）。
 *       失败路可通过 UI 点击错误格触发 [retryCell] 单独 prepare() 重试，不影响其余路（[5]）
 *
 * 生命周期：与单路一致，onStop 释放-重建（[7]）；release 后所有操作被 [assertNotReleased] 拦截。
 */
@UnstableApi
class MultiPlayerManager(
    context: Context,
    requestedStreamCount: Int,
    private val listener: Listener,
    /**
     * 路数上限覆盖：默认按设备硬解并发实例数动态夹取
     * （[DecoderCapabilityProbe]，环境异常回退 [PlaybackConfig.MAX_STREAM_COUNT]）；
     * 测试显式传值以隔离设备差异，守卫矩阵必须环境无关。
     */
    maxStreamsOverride: Int? = null,
) {
    /** UI 侧接收逐路事件的回调 */
    interface Listener {
        /** 某一路状态文案变化 */
        fun onCellStatus(
            index: Int,
            summary: String,
        )

        /** 某一路发生错误（该路已按自身策略处理，其余路不受影响，#21） */
        fun onCellError(
            index: Int,
            message: String,
        )

        /** 音源路由变化：当前有声音的一路（#21） */
        fun onAudioRouteChanged(index: Int)

        /** 某一路从错误态恢复（重试/重播后），UI 清除该路错误标记（#21） */
        fun onCellRecovered(index: Int)

        /**
         * 某一路的轨道详情上报（N=1 直通；多路默认静默，避免信息刷屏）。
         * 默认空实现：多路 UI 不需要展示逐路轨道详情，与既有实现兼容。
         */
        fun onCellTrackInfo(
            index: Int,
            info: String,
        ) {}

        /**
         * 某一路因持续重缓冲被自动降码率（#21 弱网降级）。
         * 默认空实现，既有调用方无需改动。
         */
        fun onCellDegraded(
            index: Int,
            maxVideoBitrateBps: Int,
        ) {}
    }

    /** 实际路数（夹取到 [PlaybackConfig.MAX_STREAM_COUNT] 内） */
    val count: Int
        get() = players.size

    /**
     * 音频焦点归属开关（N=1 无损耗对齐 AppPlayer 的核心分支）：
     * - N>=2：组合层统一持有一个焦点，每路 PlayerManager 传 handleAudioFocus=false——
     *   N 个 Player 各自请求 AUDIOFOCUS_GAIN 会互相 LOSS 打断（#21）。
     * - N=1：焦点交回唯一的 ExoPlayer 自管（handleAudioFocus=true），组合层完全不碰焦点——
     *   短暂失焦（CAN_DUCK）走 ExoPlayer 内置的压低音量而非统一暂停，与 AppPlayer 单路同一条路径。
     * 分支必须二选一，组合层与 ExoPlayer 同时持焦点会互相干扰。
     * internal 可读：供单测断言 N=1/N>=2 的焦点归属分支正确（守卫测试）。
     */
    internal val focusOwnedByComposition: Boolean

    /** 当前有声音的一路（#21 音源路由） */
    var audioRoute: Int = 0
        private set

    /** 是否有任一路真正在播（含缓冲中的播放意图），UI 用于 keepScreenOn */
    val isAnyPlaying: Boolean
        get() = !isReleased && players.any { it.isPlaying }

    /** 是否有任一路处于播放意图（暂停态为 false），生命周期恢复用 */
    val isAnyPlayWhenReady: Boolean
        get() = !isReleased && players.any { it.playWhenReady }

    @get:JvmName("isReleased")
    var isReleased: Boolean = false
        private set

    private val players: List<PlayerManager>

    /** #21 每路的弱网降级标记：同一路只降一次，避免反复改选轨参数 */
    private val degradedLanes: BooleanArray

    /** #21 音频焦点：组合层只持一个焦点，N 路共享（仅 N>=2 时启用） */
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var legacyFocusListener: AudioManager.OnAudioFocusChangeListener? = null

    /** 失焦前每一路的播放意图，复焦时按路恢复，而不是把全部路一律唤醒 */
    private val resumeIntents: BooleanArray

    init {
        // #18 前置约束：请求路数先夹工程上限，再按设备硬解并发实例数往下夹（只降不升，防解码器挤兑）
        val effectiveMax =
            minOf(
                PlaybackConfig.MAX_STREAM_COUNT,
                maxStreamsOverride ?: DecoderCapabilityProbe.maxConcurrentVideoInstances(),
            )
        val n = requestedStreamCount.coerceIn(1, effectiveMax)
        focusOwnedByComposition = n >= 2
        resumeIntents = BooleanArray(n)
        degradedLanes = BooleanArray(n)
        players = buildPlayers(context, n)
        // 初始音源路直接落状态，不经 setAudioRoute——构造期不回调 listener（评审 #3），
        // 初始音源提示文案由调用方在创建后显式设置
        applyAudioRoute(0)
    }

    private fun buildPlayers(
        context: Context,
        n: Int,
    ): List<PlayerManager> {
        val buffer = PlaybackConfig.bufferForStreamCount(n)
        return (0 until n).map { index ->
            // N>=2：焦点统一由本组合层持有，单路实例不再各自请求，否则 4 路会互相打断（#21）。
            // N=1：交回 ExoPlayer 自管，与 AppPlayer 单路同一条焦点路径（无损耗对齐）。
            PlayerManager(context, cellListener(index), buffer, handleAudioFocus = !focusOwnedByComposition)
        }
    }

    /** 逐路事件桥接：给每路包一层带路号的 listener（#21 上报带路号） */
    private fun cellListener(index: Int) =
        object : PlayerManager.Listener {
            override fun onStatusChanged(summary: String) {
                listener.onCellStatus(index, summary)
            }

            override fun onTrackInfo(info: String) {
                // N=1 直通轨道详情（与 AppPlayer 单路对齐）；多路静默，避免信息刷屏
                if (!focusOwnedByComposition) listener.onCellTrackInfo(index, info)
            }

            override fun onError(message: String) {
                listener.onCellError(index, message)
            }

            override fun onErrorCleared() {
                listener.onCellRecovered(index)
            }

            // 周期/就绪快照都经过这里：用重缓冲计数判断该路是否弱网（#21）
            override fun onMetrics(snapshot: PlaybackMetrics.Snapshot) {
                maybeDegradeLane(index, snapshot)
            }
        }

    /**
     * 测试入口：把一帧指标快照直达降级决策（与 cellListener.onMetrics 同一代码路径）。
     * 真实快照由 PlayerManager 周期/READY 投递，单元测试无法在无媒体时自然触发重缓冲计数。
     */
    @VisibleForTesting
    internal fun handleMetricsSnapshotForTesting(
        index: Int,
        snapshot: PlaybackMetrics.Snapshot,
    ) = maybeDegradeLane(index, snapshot)

    /**
     * #21 弱网降级：往下一档
     * 1. 该路重缓冲达到阈值且尚未降级 → 收敛该路视频码率上限（单码率流无副作用）；
     * 2. 通知 UI 提示用户（已有 toast/状态提示由壳层决定），不打断其他路。
     * 只在主线程（PlayerManager 的投递线程）执行。
     */
    private fun maybeDegradeLane(
        index: Int,
        snapshot: PlaybackMetrics.Snapshot,
    ) {
        // release 时也会发一次终态快照：此时 PlayerManager 已释放，不能再改选轨参数
        if (isReleased) return
        val cap = degradeCapFor(snapshot.rebufferCount) ?: return
        if (degradedLanes.getOrElse(index) { true }) return
        degradedLanes[index] = true
        players[index].capVideoBitrate(cap)
        Log.i(
            DEGRADE_TAG,
            "lane=${index + 1} rebuffer=${snapshot.rebufferCount} capBps=$cap",
        )
        listener.onCellDegraded(index, cap)
    }

    // ── #18 多路源入口：URL 按路号循环分配预置流 ──
    @MainThread
    fun startAll(
        urls: List<String>,
        playWhenReady: Boolean = true,
    ) {
        assertNotReleased()
        require(urls.isNotEmpty()) { "urls 不能为空" }
        if (playWhenReady) requestAudioFocus()
        players.forEachIndexed { index, pm ->
            pm.play(urls[index % urls.size], playWhenReady = playWhenReady)
        }
    }

    // ── #19 联动控制：全部路串行下发 ──
    @MainThread
    fun playAll() {
        assertNotReleased()
        requestAudioFocus()
        players.forEach { it.resume() }
    }

    /**
     * 用户主动暂停：逐路暂停后 **释放组合层焦点**。
     * 与单路 ExoPlayer 的暂停语义对齐，避免多路暂停期间仍占用 AUDIOFOCUS_GAIN
     * 把其他应用的播放打成 LOSS（评审 P2-2）。
     */
    @MainThread
    fun pauseAll() {
        assertNotReleased()
        resumeIntents.fill(false)
        pausePlayers()
        abandonAudioFocus()
    }

    /** 仅逐路暂停，不碰焦点：供 transient 失焦内部使用，保留复焦后按意图恢复的能力 */
    private fun pausePlayers() {
        players.forEach { it.pause() }
    }

    /**
     * #19 绝对位置联动 seek：所有路对齐到同一时间点。
     * 基准取音源路位置（#21「主路优先保音频」），不同源时长不一致时由各 Player 自行 clamp。
     */
    @MainThread
    fun seekAllTo(positionMs: Long) {
        assertNotReleased()
        val target = positionMs.coerceAtLeast(0L)
        players.forEach { it.seekTo(target) }
    }

    /**
     * #19 整体后退：以音源路位置为基准做**绝对** seek。
     * 不能用逐路 seekBack()——各路当前位置不同，相对步长只会同步平移、不会收敛误差。
     */
    @MainThread
    fun seekBackAll() {
        assertNotReleased()
        seekAllTo(currentPositionMs - PlaybackConfig.SEEK_INCREMENT_MS)
    }

    @MainThread
    fun seekForwardAll() {
        assertNotReleased()
        seekAllTo(currentPositionMs + PlaybackConfig.SEEK_INCREMENT_MS)
    }

    @MainThread
    fun stopAll() {
        assertNotReleased()
        abandonAudioFocus()
        resumeIntents.fill(false)
        players.forEach { it.stop() }
    }

    // ── #21 音源路由：只让一路出声（焦点不随路由变化，组合层始终只持一个焦点） ──
    @MainThread
    fun setAudioRoute(index: Int) {
        assertNotReleased()
        applyAudioRoute(index.coerceIn(0, players.size - 1))
        listener.onAudioRouteChanged(audioRoute)
    }

    /** 仅落音源路由状态（禁用非音源路音频轨道 + volume 双保险），不通知 listener */
    private fun applyAudioRoute(target: Int) {
        audioRoute = target
        players.forEachIndexed { i, pm ->
            // 非音源路真正禁用音频轨道，不再解码/供数；volume 同步归零作双保险
            pm.setAudioEnabled(i == target)
            pm.setVolume(if (i == target) 1f else 0f)
        }
    }

    /** 每路 Player，供 UI 绑定各自 PlayerView（#20：多画面用多个 PlayerView 各绑一路） */
    @MainThread
    fun playerAt(index: Int): Player {
        assertNotReleased()
        return players[index].player
    }

    /** #21 逐路重试：对指定路单独 prepare() 重试（[5]），其余路不受影响 */
    @MainThread
    fun retryCell(index: Int) {
        assertNotReleased()
        require(index in players.indices) { "路号越界：$index（有效范围 0..${players.size - 1}）" }
        players[index].retry()
    }

    /** 音源所在路的播放位置（联动 seek 的落点参考） */
    val currentPositionMs: Long
        get() = if (isReleased) 0L else players.getOrNull(audioRoute)?.currentPositionMs ?: 0L

    /** 幂等 release：放弃焦点并逐路释放（每路各自释放解码器与队列） */
    @MainThread
    fun release() {
        if (isReleased) return
        isReleased = true
        abandonAudioFocus()
        players.forEach { it.release() }
    }

    // ── #21 音频焦点：组合层统一申请，失焦时暂停全部、复焦按需恢复 ──

    @Suppress("DEPRECATION")
    private fun requestAudioFocus() {
        // N=1：焦点由 ExoPlayer 自管，组合层不申请（两边同时持焦点会互相干扰）
        if (!focusOwnedByComposition) return
        val granted =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request =
                    focusRequest ?: AudioFocusRequest
                        .Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(
                            android.media.AudioAttributes
                                .Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build(),
                        ).setOnAudioFocusChangeListener { change -> onAudioFocusChange(change) }
                        .build()
                        .also { focusRequest = it }
                audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                val focusListener =
                    legacyFocusListener
                        ?: AudioManager
                            .OnAudioFocusChangeListener { change -> onAudioFocusChange(change) }
                            .also { legacyFocusListener = it }
                audioManager.requestAudioFocus(
                    focusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN,
                ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        // demo 层：平台拒绝焦点也照常播放，避免静默无画面；产品应在此提示或降级
        if (!granted) resumeIntents.fill(false)
    }

    @Suppress("DEPRECATION")
    private fun abandonAudioFocus() {
        // N=1：组合层从未申请过焦点，也就无从放弃
        if (!focusOwnedByComposition) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            legacyFocusListener?.let { audioManager.abandonAudioFocus(it) }
        }
    }

    /**
     * 焦点变化处理（[requestAudioFocus] 注册的 listener 与测试共用入口）。
     * 标记 [VisibleForTesting]：实际事件由 AudioManager 投递，测试直接调用以模拟失焦/复焦。
     */
    @VisibleForTesting
    internal fun onAudioFocusChange(change: Int) {
        if (isReleased) return
        // N=1：焦点事件归 ExoPlayer 内置 AudioFocusManager 处理，组合层不响应
        // （测试若误用 N=1 实例调此方法，保持 no-op 才能与 AppPlayer 行为对齐）
        if (!focusOwnedByComposition) return
        when (change) {
            // 永久失去：暂停、清除意图、放弃焦点，等用户再次操作
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeIntents.fill(false)
                pausePlayers()
                abandonAudioFocus()
            }

            // 短暂失去 / 建议压低：多路下 duck 会让音源与其他路音量关系失真，统一暂停、回来再恢复。
            // 注意不能走 pauseAll()：那会放弃焦点，GAIN 就收不到了
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            -> {
                players.forEachIndexed { i, pm -> resumeIntents[i] = pm.playWhenReady }
                pausePlayers()
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                if (resumeIntents.any { it }) {
                    // 直接按失焦前的意图逐路恢复，避免重复申请焦点或误唤醒原本暂停的路
                    players.forEachIndexed { i, pm -> if (resumeIntents[i]) pm.resume() }
                    resumeIntents.fill(false)
                }
            }
        }
    }

    private fun assertNotReleased() {
        check(!isReleased) { "MultiPlayerManager 已 release，不能再操作（#17 生命周期）" }
    }

    internal companion object {
        /** 弱网降级日志 tag（真机验收脚本按该 tag 断言降级动作已发生） */
        const val DEGRADE_TAG = "AppPlayerDegrade"

        /** 纯函数守卫：重缓冲次数 → 需要施加的视频码率上限（null = 不降级） */
        internal fun degradeCapFor(rebufferCount: Int): Int? =
            if (rebufferCount >= PlaybackConfig.MULTI_DEGRADE_REBUFFER_THRESHOLD) {
                PlaybackConfig.MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS
            } else {
                null
            }
    }
}
