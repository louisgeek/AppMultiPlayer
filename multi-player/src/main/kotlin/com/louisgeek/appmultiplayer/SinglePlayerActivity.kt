package com.louisgeek.appmultiplayer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appmultiplayer.databinding.ActivitySingleBinding
import com.louisgeek.appplayer.core.PlaybackConfig
import com.louisgeek.appplayer.core.PlayerManager
import kotlinx.coroutines.launch

/**
 * 单路基准入口：N=1 的唯一 UI 形态（URL 输入 + 预置流 + 轨道详情 + 重试 + 完整控制条）。
 *
 * 内核无损耗：焦点交回 ExoPlayer 自管、缓冲水位逐字段等于 `SINGLE_STREAM_BUFFER`、轨道详情直通；
 * `onStop` 只暂停不释放（瞬时遮挡不打断播放），Bundle 兜底进程被杀后的重建恢复。
 * 壳层样板由 [BasePlaybackActivity] 提供，播放器仍由 core 的 [PlayerManager] 唯一实现。
 */
@UnstableApi
class SinglePlayerActivity : BasePlaybackActivity() {
    private var playerManager: PlayerManager? = null

    private lateinit var binding: ActivitySingleBinding

    /** 单路 UI 胶水：Activity 重建时从 PlayerManager 注销，避免持有已销毁的 View */
    private lateinit var ui: SinglePlayerUi

    /** UI 状态承载：状态/轨道/错误合并为 StateFlow，Activity 只负责渲染 */
    private lateinit var viewModel: SinglePlayerViewModel

    /** Android 13+ 通知权限：前台服务通知可见性（拒绝也不阻断播放） */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** #17 状态恢复：URL / 位置 / 意图的「记录-恢复」状态机（与 MultiPlayerActivity 单路兜底共用） */
    private val resumeState = SinglePlaybackStateKeeper()

    internal companion object {
        const val PRESET_BUTTONS_PER_ROW = 3

        /** adb 直达：`--es url <地址>` 起播（与多路入口 count/urls 参数命名风格一致） */
        const val EXTRA_URL = "url"

        /**
         * adb 直达 URL 解析（onCreate/onNewIntent 共用同一口径）：trim 后空白/缺失归一为 null。
         */
        @androidx.annotation.VisibleForTesting
        internal fun parseDirectUrl(intent: Intent): String? = intent.getStringExtra(EXTRA_URL)?.trim()?.takeIf { it.isNotEmpty() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupEdgeToEdge()
        binding = ActivitySingleBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.root)

        resumeState.restoreFrom(savedInstanceState)

        ui =
            SinglePlayerUi(
                statusText = binding.statusText,
                infoText = binding.infoText,
                playerView = binding.playerView,
                idleText = getString(R.string.status_idle),
                isPlaying = { playerManager?.isPlaying == true },
            )
        viewModel = ViewModelProvider(this)[SinglePlayerViewModel::class.java]
        // 进程级宿主：Service 与 Activity 共享同一个 Player；重建不重播
        playerManager =
            PlaybackHolder.getOrCreate(applicationContext).also { manager ->
                viewModel.attach(manager)
                binding.playerView.player = manager.player
            }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }

        binding.btnPlay.setOnClickListener {
            val url =
                binding.inputUrl.text
                    .toString()
                    .trim()
            if (url.isNotEmpty()) {
                ensureNotificationPermission()
                PlaybackService.start(this)
                playerManager?.play(url)
            }
        }
        binding.btnStop.setOnClickListener { playerManager?.stop() }
        binding.btnRetry.setOnClickListener { playerManager?.retry() }
        binding.btnSeekBack.setOnClickListener { playerManager?.seekBack() }
        binding.btnSeekForward.setOnClickListener { playerManager?.seekForward() }

        setupPresetButtons()

        // adb 直达验收：--es url <地址> 填入并起播（与多路 count/urls 同一套意图参数）
        val requestedUrl = parseDirectUrl(intent)
        if (requestedUrl != null) {
            binding.inputUrl.setText(requestedUrl)
            ensureNotificationPermission()
            PlaybackService.start(this)
            playerManager?.play(requestedUrl)
        }
    }

    /** singleTop 热重载：已在栈顶时再次 `am start --es url` 直达换流（与 onCreate 同一套逻辑） */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val requestedUrl = parseDirectUrl(intent)
        if (requestedUrl != null && ::binding.isInitialized) {
            binding.inputUrl.setText(requestedUrl)
            ensureNotificationPermission()
            PlaybackService.start(this)
            playerManager?.play(requestedUrl)
        }
    }

    /** #1 源入口：预置测试流一键填入并起播（每行 3 个按钮，行尾占位对齐） */
    private fun setupPresetButtons() {
        val marginPx = (4 * resources.displayMetrics.density).toInt()
        PlaybackConfig.presetStreams.chunked(PRESET_BUTTONS_PER_ROW).forEach { rowStreams ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowStreams.forEach { stream ->
                val btn =
                    Button(this).apply {
                        text = stream.title
                        isAllCaps = false
                        setOnClickListener {
                            binding.inputUrl.setText(stream.url)
                            ensureNotificationPermission()
                            PlaybackService.start(this@SinglePlayerActivity)
                            playerManager?.play(stream.url)
                        }
                    }
                row.addView(
                    btn,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(marginPx, marginPx, marginPx, marginPx)
                    },
                )
            }
            repeat(PRESET_BUTTONS_PER_ROW - rowStreams.size) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
            }
            binding.presetsColumn.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    // ── #17 生命周期（记录-恢复逻辑在 SinglePlaybackStateKeeper，两入口共用）──

    override fun onStart() {
        super.onStart()
        playerManager?.let { resumeState.restoreInto(it) }
    }

    override fun onStop() {
        playerManager?.let { resumeState.recordFrom(it) }
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        resumeState.saveTo(outState, playerManager)
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.detach()
        binding.playerView.player = null
        // 正在后台播放时保留播放器（Service 持有）；空闲销毁才释放，避免泄漏解码器
        if (isFinishing && !PlaybackHolder.isPlaying()) {
            PlaybackService.stop(this)
            PlaybackHolder.release()
        }
        playerManager = null
    }

    /** 把 ViewModel 的合并状态渲染到 UI（错误优先，其次状态/轨道） */
    private fun render(state: SinglePlayerViewModel.UiState) {
        val error = state.error
        if (error != null) {
            ui.onError(error)
            return
        }
        val status = state.status
        val track = state.trackInfo
        if (status == null && track == null) {
            // onErrorCleared 的"三路清空"信号：回到 idle 文案并复位常亮
            ui.onErrorCleared()
            return
        }
        status?.let { ui.onStatusChanged(it) }
        track?.let { ui.onTrackInfo(it) }
    }

    /** Android 13+：请求通知权限，保证前台服务通知在通知栏可见 */
    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
