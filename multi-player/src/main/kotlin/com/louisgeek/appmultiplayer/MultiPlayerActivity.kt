package com.louisgeek.appmultiplayer

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appmultiplayer.databinding.ActivityMultiBinding
import com.louisgeek.appplayer.core.PlaybackConfig
import com.louisgeek.appplayer.core.PlaybackSession
import com.louisgeek.appplayer.core.PlayerManager

/**
 * 多路同屏入口：N>=2 并发（#18-21），组合层单焦点 + 单音源 + 逐路错误隔离。
 *
 * N=1 不再从这里进入（改走 [SinglePlayerActivity]）；`MultiPlayerManager` 的 N=1 内核分支
 * 仅作白盒守卫证据，UI 不暴露。壳层样板（边到边 / insets / 系统栏）在 [BasePlaybackActivity] 共用。
 * 生命周期：N=1 挂起只记录状态不释放；N>=2 按稀缺解码器契约整体释放。
 */
@UnstableApi
class MultiPlayerActivity :
    BasePlaybackActivity(),
    MultiPlayerManager.Listener {
    private var playerManager: PlayerManager? = null
    private var multiManager: MultiPlayerManager? = null

    /** #11~#13 系统媒体会话（单路形态挂接：single 壳 / N=1 多路音源路） */
    private var playbackSession: PlaybackSession? = null

    private lateinit var binding: ActivityMultiBinding

    /** #17 状态恢复：URL / 位置 / 意图的「记录-恢复」状态机（与 SinglePlayerActivity 共用） */
    private val resumeState = SinglePlaybackStateKeeper()

    /** N≥2 多路恢复：onStop 释放后，回前台/进程重建时按原路数与播放意图重建 */
    private var lastMultiCount = 0
    private var lastMultiPlayWhenReady = false
    private var pendingMultiRestore = false

    /** 多路画面格子 UI：构建/状态渲染/高亮/无障碍都收敛在组件内 */
    private var cellGrid: MultiPlayerCellGrid? = null

    private val playerView get() = binding.playerView
    private val urlRow get() = binding.urlRow
    private val controlsRow get() = binding.controlsRow
    private val presetsSection get() = binding.presetsSection
    private val multiSection get() = binding.multiSection
    private val multiEntry get() = binding.multiEntry
    private val multiCells get() = binding.multiCells
    private val infoScroll get() = binding.infoScroll

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupEdgeToEdge()
        binding = ActivityMultiBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.root)

        // 进程被杀后重建：先读回上次保存的播放状态，onStart 的恢复逻辑会用到
        restoreSavedPlaybackState(savedInstanceState)

        binding.btnPlay.setOnClickListener {
            val url =
                binding.inputUrl.text
                    .toString()
                    .trim()
            if (url.isNotEmpty()) playerManager?.play(url)
        }
        binding.btnStop.setOnClickListener { playerManager?.stop() }
        binding.btnRetry.setOnClickListener { playerManager?.retry() }
        binding.btnSeekBack.setOnClickListener { playerManager?.seekBack() }
        binding.btnSeekForward.setOnClickListener { playerManager?.seekForward() }

        // N=1 已改由「单路基准」入口承接；这里只提供 2/3/4 路
        binding.btnStream2.setOnClickListener { startMulti(2) }
        binding.btnStream3.setOnClickListener { startMulti(3) }
        binding.btnStream4.setOnClickListener { startMulti(4) }
        binding.btnMultiPlay.setOnClickListener { multiManager?.playAll() }
        binding.btnMultiPause.setOnClickListener { multiManager?.pauseAll() }
        binding.btnMultiSeekBack.setOnClickListener { multiManager?.seekBackAll() }
        binding.btnMultiSeekForward.setOnClickListener { multiManager?.seekForwardAll() }
        binding.btnMultiStop.setOnClickListener { stopMulti() }

        setupPresetButtons()

        // adb 直达验收：--ei count N 进入多路同屏；--esa urls <a,b,c> 逐路指定 URL 搭配。
        // N=1 走 MultiPlayerManager 内核 N=1 分支（多路路径的 1 路测试），UI 按钮仍只提供 2/3/4
        val (requestedCount, requestedUrls) = parseDirectLaunch(intent)
        if (requestedCount >= 1) {
            startMulti(requestedCount, urls = requestedUrls)
        }
    }

    /** singleTop 热重载：已在栈顶时再次 `am start --ei count/--esa urls` 按新参数重建多路 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::binding.isInitialized) return
        // 与 onCreate 同一套意图参数；startMulti 自身幂等（先释放再重建，清 pendingMultiRestore），
        // 后续 onStart 见 multiManager != null 不会重复重建
        val (requestedCount, requestedUrls) = parseDirectLaunch(intent)
        if (requestedCount >= 1) {
            startMulti(requestedCount, urls = requestedUrls)
        }
    }

    // 边到边 / insets / 系统栏明暗统一由 BasePlaybackActivity 提供，三入口共用一份壳逻辑。

    /** #17 进入前台：N=1 挂起时播放器未释放、意图未变，无需动作；否则确保单路实例并按恢复意图还原 */
    override fun onStart() {
        super.onStart()
        if (pendingMultiRestore && lastMultiCount >= 2) {
            val count = lastMultiCount
            val playWhenReady = lastMultiPlayWhenReady
            pendingMultiRestore = false
            startMulti(count, playWhenReady = playWhenReady)
            return
        }
        if (multiManager != null) {
            // N=1 与单路同一条生命周期：离开前台未释放，回前台无需任何动作
            // （挂起时 pendingRestore 必为 false：进程被杀重建会先走 onDestroy 释放多路）
            return
        }
        val manager = ensureSinglePlayer()
        // #17 单路恢复：pendingRestore 一步到位 / 仅同步播放意图，与单路壳同一状态机
        resumeState.restoreInto(manager)
    }

    /** #17 离开前台：单路 / N=1 只记录状态不释放（对齐 AppPlayer）；N>=2 整体释放（稀缺解码器） */
    override fun onStop() {
        playerManager?.let { resumeState.recordFrom(it) }
        val multi = multiManager
        if (multi != null && multi.count == 1) {
            // N=1 与单路同一条生命周期：离开前台不释放（瞬时遮挡不打断播放），
            // 仅记录兜底状态（进程被杀后重建时由单路壳恢复）；N>=2 仍整体释放（稀缺解码器契约）
            val player = multi.playerAt(0)
            resumeState.recordFrom(
                player.currentMediaItem
                    ?.localConfiguration
                    ?.uri
                    ?.toString(),
                player.currentPosition,
                player.playWhenReady,
            )
        } else if (multi != null) {
            // N>=2：稀缺解码器契约——离开前台整体释放，但记录路数与播放意图，
            // 回前台/进程重建时按原样重建多路（不是退回单路空壳）
            lastMultiCount = multi.count
            lastMultiPlayWhenReady = multi.isAnyPlayWhenReady
            pendingMultiRestore = true
            releaseMulti()
        }
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        unbindSession()
        playerView.player = null
        playerManager?.release()
        playerManager = null
        releaseMulti()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // N>=2：保存路数与播放意图，进程被杀重建时由 onStart 重建多路；
        // 单路壳与 N=1 挂起共用 keeper 的 Bundle 键
        val multi = multiManager
        if (multi != null && multi.count >= 2) {
            outState.putInt(KEY_MULTI_COUNT, multi.count)
            outState.putBoolean(KEY_MULTI_PLAY_WHEN_READY, multi.isAnyPlayWhenReady)
            return
        }
        resumeState.saveTo(outState, playerManager)
    }

    private fun restoreSavedPlaybackState(state: Bundle?) {
        state ?: return
        val multiCount = state.getInt(KEY_MULTI_COUNT, 0)
        if (multiCount >= 2) {
            lastMultiCount = multiCount
            lastMultiPlayWhenReady = state.getBoolean(KEY_MULTI_PLAY_WHEN_READY, false)
            pendingMultiRestore = true
            return
        }
        resumeState.restoreFrom(state)
    }

    /** #1 源入口：预置测试流一键填入并起播（FlowLayout 自动换行） */
    private fun setupPresetButtons() {
        PlaybackConfig.presetStreams.forEach { stream ->
            val btn =
                android.widget.Button(this).apply {
                    text = stream.title
                    isAllCaps = false
                    setOnClickListener {
                        binding.inputUrl.setText(stream.url)
                        playerManager?.play(stream.url)
                    }
                }
            binding.presetsFlow.addView(btn)
        }
    }

    private fun ensureSinglePlayer(): PlayerManager {
        playerManager?.let { return it }
        val ui =
            SinglePlayerUi(
                statusText = binding.statusText,
                infoText = binding.infoText,
                playerView = binding.playerView,
                idleText = getString(R.string.status_idle),
                isPlaying = { playerManager?.isPlaying == true },
            )
        val manager =
            PlayerManager(applicationContext, ui).also {
                // #9 渲染：PlayerView 持有 player，Surface 生命周期由其内部接管
                playerView.player = it.player
                // #11~#13 系统媒体会话：耳机/蓝牙按键与系统媒体控件入口（单路形态）
                bindSession(it.player)
            }
        playerManager = manager
        return manager
    }

    /** #11~#13 挂系统媒体会话（单路形态）；换绑前先释放旧会话，释放顺序：session → player */
    private fun bindSession(player: Player) {
        playbackSession?.release()
        playbackSession =
            PlaybackSession(
                context = applicationContext,
                player = player,
                sessionActivity =
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MultiPlayerActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
            )
    }

    private fun unbindSession() {
        playbackSession?.release()
        playbackSession = null
    }

    // ── #18 多路源入口：N 路并发，预置流循环分配 ──

    private fun startMulti(
        streamCount: Int,
        playWhenReady: Boolean = true,
        urls: List<String>? = null,
    ) {
        pendingMultiRestore = false
        releaseMulti()
        // 先解绑并释放单路：多路会再占 N 个硬件解码器，留一个暂停的单路等于多抢一个
        unbindSession()
        playerManager?.let { pm ->
            resumeState.recordFrom(pm)
            playerView.player = null
            pm.release()
        }
        playerManager = null

        multiManager =
            MultiPlayerManager(applicationContext, streamCount, this).also { manager ->
                lastMultiCount = manager.count
                lastMultiPlayWhenReady = playWhenReady
                cellGrid?.release()
                cellGrid =
                    MultiPlayerCellGrid(this, multiCells) { index, isError ->
                        // 正常态点击切音源；错误态点击重试该路
                        if (isError) {
                            cellGrid?.clearErrorFlag(index)
                            cellGrid?.updateChrome(index, multiManager?.audioRoute ?: -1)
                            multiManager?.retryCell(index)
                        } else {
                            multiManager?.setAudioRoute(index)
                        }
                    }.also { it.bind(manager) }
                // 构造期不回调 listener（评审 #3），初始音源提示在此显式设置；
                // 设备硬解实例不足时路数被动态夹取（#18 前置约束），明示实际路数
                // 避免「点 4 路起 2 路」的困惑；N=1 与单路同生命周期，也挂同一套媒体会话
                binding.multiStatusText.text =
                    if (manager.count < streamCount) {
                        getString(R.string.multi_stream_clamped_fmt, manager.count, streamCount)
                    } else {
                        getString(R.string.multi_audio_route_fmt, manager.audioRoute + 1)
                    }
                if (manager.count == 1) bindSession(manager.playerAt(0))
            }

        playerView.visibility = View.GONE
        urlRow.visibility = View.GONE
        controlsRow.visibility = View.GONE
        presetsSection.visibility = View.GONE
        infoScroll.visibility = View.GONE
        binding.statusText.visibility = View.GONE
        multiEntry.visibility = View.GONE
        multiSection.visibility = View.VISIBLE
        cellGrid?.updateAllChrome(multiManager?.audioRoute ?: -1)

        // URL 搭配：显式传入逐路分配；不足/超出按预置流循环补齐（搭配测试可任意组合）
        val laneUrls =
            urls
                ?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
                ?: PlaybackConfig.presetStreams.map { it.url }
        multiManager?.let { manager ->
            manager.startAll(List(manager.count) { laneUrls[it % laneUrls.size] }, playWhenReady)
        }
    }

    private fun stopMulti() {
        // 用户主动停止：不得在回前台时自动重建
        pendingMultiRestore = false
        lastMultiCount = 0
        lastMultiPlayWhenReady = false
        releaseMulti()
        ensureSinglePlayer()
    }

    private fun releaseMulti() {
        // N=1 挂接的媒体会话先解绑，再由格子组件解绑 PlayerView，最后释放 Player（session → player）
        unbindSession()
        cellGrid?.release()
        cellGrid = null
        multiManager?.release()
        multiManager = null
        multiSection.visibility = View.GONE
        multiEntry.visibility = View.VISIBLE
        playerView.visibility = View.VISIBLE
        urlRow.visibility = View.VISIBLE
        controlsRow.visibility = View.VISIBLE
        presetsSection.visibility = View.VISIBLE
        infoScroll.visibility = View.VISIBLE
        binding.statusText.visibility = View.VISIBLE
    }

    // ── 多路 MultiPlayerManager.Listener 回调 ──

    override fun onCellStatus(
        index: Int,
        summary: String,
    ) {
        cellGrid?.renderStatus(index, summary)
        updateKeepScreenOn()
    }

    override fun onCellRecovered(index: Int) {
        cellGrid?.renderRecovered(index, multiManager?.audioRoute ?: -1)
        updateKeepScreenOn()
        binding.multiStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
        binding.multiStatusText.text =
            getString(
                R.string.multi_audio_route_fmt,
                multiManager?.audioRoute?.plus(1) ?: 1,
            )
    }

    override fun onCellError(
        index: Int,
        message: String,
    ) {
        cellGrid?.renderError(index, message, multiManager?.audioRoute ?: -1)
        updateKeepScreenOn()
        binding.multiStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_error))
        binding.multiStatusText.text = getString(R.string.multi_cell_retry_hint, index + 1)
    }

    /**
     * #21 弱网降级提示：该路已自动收敛码率，仍继续播放，不影响其他路。
     * 只弹一次轻提示，不打断控制条/音源状态文案。
     */
    override fun onCellDegraded(
        index: Int,
        maxVideoBitrateBps: Int,
    ) {
        Toast
            .makeText(
                this,
                getString(R.string.multi_cell_degraded_fmt, index + 1, maxVideoBitrateBps / 1000),
                Toast.LENGTH_SHORT,
            ).show()
    }

    override fun onAudioRouteChanged(index: Int) {
        binding.multiStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
        binding.multiStatusText.text = getString(R.string.multi_audio_route_fmt, index + 1)
        cellGrid?.updateAllChrome(index)
        updateKeepScreenOn()
    }

    private fun updateKeepScreenOn() {
        cellGrid?.setKeepScreenOn(multiManager?.isAnyPlaying == true)
    }

    internal companion object {
        /**
         * adb 直达参数解析（onCreate/onNewIntent 共用同一口径，避免两处漂移）：
         * count 夹取到 [0, MAX_STREAM_COUNT]（负数/缺失为 0 表示不直达）；
         * urls 逐项 trim 并滤除空白项，缺失时为 null（由 startMulti 回退预置流循环）。
         */
        @androidx.annotation.VisibleForTesting
        internal fun parseDirectLaunch(intent: Intent): Pair<Int, List<String>?> {
            val count = intent.getIntExtra(EXTRA_STREAM_COUNT, 0).coerceIn(0, PlaybackConfig.MAX_STREAM_COUNT)
            val urls =
                intent
                    .getStringArrayExtra(EXTRA_MULTI_URLS)
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
            return count to urls
        }

        const val EXTRA_STREAM_COUNT = "count"

        /** adb 直达：`--esa urls <a,b,c>` 逐路指定 URL（搭配测试；逗号分隔，按路序分配） */
        const val EXTRA_MULTI_URLS = "urls"
        const val KEY_MULTI_COUNT = "saved_multi_count"
        const val KEY_MULTI_PLAY_WHEN_READY = "saved_multi_play_when_ready"
    }
}
