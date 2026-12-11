package com.louisgeek.appmultiplayer

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appmultiplayer.databinding.ActivityEntryBinding
import com.louisgeek.appmultiplayer.databinding.ActivityMultiBinding
import com.louisgeek.appmultiplayer.databinding.ActivitySelfCheckBinding
import com.louisgeek.appmultiplayer.databinding.ActivitySingleBinding
import com.louisgeek.appplayer.core.PlaybackConfig

/**
 * 一致性自检：只跑纯本地守卫（无需真机、无网络），逐条输出 PASS / FAIL。
 *
 * 真机项（播放 0 崩溃、重复 create/release 线程数、媒体按键）另列在页面底部，
 * 不计入 PASS/FAIL——避免把无法在页面内判定的指标伪装成通过。
 */
@UnstableApi
class SelfCheckActivity : BasePlaybackActivity() {
    private lateinit var binding: ActivitySelfCheckBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupEdgeToEdge()
        binding = ActivitySelfCheckBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.root)

        binding.btnSelfCheckRerun.setOnClickListener { runGuards() }
        runGuards()
    }

    private fun runGuards() {
        val lines = mutableListOf<String>()
        guards.forEach { (name, check) ->
            val line =
                try {
                    "PASS  $name — ${check()}"
                } catch (t: Throwable) {
                    "FAIL  $name — ${t.javaClass.simpleName}: ${t.message}"
                }
            lines += line
        }
        lines += ""
        lines += getString(R.string.self_check_manual)
        binding.selfCheckResult.text = lines.joinToString("\n")
    }

    private val guards: List<Pair<String, () -> String>>
        get() =
            listOf(
                "缓冲水位 N=1 逐字段等于 SINGLE_STREAM_BUFFER" to {
                    val actual = PlaybackConfig.bufferForStreamCount(1)
                    expect(
                        actual == PlaybackConfig.SINGLE_STREAM_BUFFER,
                        "实际 $actual，期望 ${PlaybackConfig.SINGLE_STREAM_BUFFER}",
                    )
                    "min=${actual.minBufferMs}ms max=${actual.maxBufferMs}ms"
                },
                "焦点归属分支 N=1 / N>=2" to {
                    val listener = noopListener()
                    val one =
                        MultiPlayerManager(
                            this,
                            1,
                            listener,
                            maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT,
                        )
                    val many =
                        MultiPlayerManager(
                            this,
                            2,
                            listener,
                            maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT,
                        )
                    try {
                        expect(!one.focusOwnedByComposition, "N=1 焦点必须交回 ExoPlayer 自管")
                        expect(many.focusOwnedByComposition, "N>=2 焦点必须由组合层统一持有")
                        "N=1=ExoPlayer 自管；N>=2=组合层单焦点"
                    } finally {
                        one.release()
                        many.release()
                    }
                },
                "路数夹取（请求 4 / 上限 2 → 实际 2）" to {
                    val manager = MultiPlayerManager(this, 4, noopListener(), maxStreamsOverride = 2)
                    try {
                        expect(manager.count == 2, "实际 ${manager.count} 路，期望 2 路")
                        "请求 4 路 → 实际 ${manager.count} 路"
                    } finally {
                        manager.release()
                    }
                },
                "N=1 轨道详情回调契约（默认空实现 + 可覆盖直通）" to {
                    // 不实现 onCellTrackInfo 的旧 Listener 仍能编译运行（向后兼容）
                    noopListener().onCellTrackInfo(0, "probe")
                    var received: Pair<Int, String>? = null
                    val recording =
                        object : MultiPlayerManager.Listener {
                            override fun onCellStatus(
                                index: Int,
                                summary: String,
                            ) = Unit

                            override fun onCellError(
                                index: Int,
                                message: String,
                            ) = Unit

                            override fun onAudioRouteChanged(index: Int) = Unit

                            override fun onCellRecovered(index: Int) = Unit

                            override fun onCellTrackInfo(
                                index: Int,
                                info: String,
                            ) {
                                received = index to info
                            }
                        }
                    recording.onCellTrackInfo(0, "probe")
                    expect(received == 0 to "probe", "覆写后未收到直通回调：$received")
                    "默认空实现不抛，覆写可收到带路号事件"
                },
                "前台播放服务可加载（PlaybackService）" to {
                    Class.forName(PlaybackService::class.java.name)
                    "MediaSessionService 已装配（前台通知/媒体键）"
                },
                "四入口装配与 applicationId（无旧 MainActivity）" to {
                    expect(
                        packageName == "com.louisgeek.appmultiplayer",
                        "applicationId 不符：$packageName",
                    )
                    listOf(
                        EntryActivity::class.java,
                        SinglePlayerActivity::class.java,
                        MultiPlayerActivity::class.java,
                        SelfCheckActivity::class.java,
                    ).forEach { cls -> Class.forName(cls.name) }
                    // 旧单页入口不得存在于当前 APK（构建映射指错树时会出现）
                    val legacy =
                        try {
                            Class.forName("com.louisgeek.appmultiplayer.MainActivity")
                        } catch (_: ClassNotFoundException) {
                            null
                        }
                    expect(legacy == null, "旧 MainActivity 仍在 APK 内：${legacy?.name}")
                    "四入口可加载，旧 MainActivity 不存在"
                },
                "四入口布局可 inflate（ViewBinding 无冲突）" to {
                    val roots =
                        listOf(
                            ActivityEntryBinding.inflate(layoutInflater).root,
                            ActivitySingleBinding.inflate(layoutInflater).root,
                            ActivityMultiBinding.inflate(layoutInflater).root,
                            ActivitySelfCheckBinding.inflate(layoutInflater).root,
                        )
                    expect(
                        roots.all { it.id != android.view.View.NO_ID },
                        "存在无根 id 的入口布局（@+id/root 缺失）",
                    )
                    "entry / single / multi / self_check 全部可 inflate"
                },
                "多路缓冲总量守恒 N=2..4（60s 总预算 + min 保底/余量）" to {
                    for (n in 2..PlaybackConfig.MAX_STREAM_COUNT) {
                        val params = PlaybackConfig.bufferForStreamCount(n)
                        expect(
                            n * params.maxBufferMs == PlaybackConfig.MULTI_TOTAL_MAX_BUDGET_MS,
                            "N=$n max 总量 ${n * params.maxBufferMs}ms != 总预算 " +
                                "${PlaybackConfig.MULTI_TOTAL_MAX_BUDGET_MS}ms",
                        )
                        expect(
                            params.maxBufferMs >= params.minBufferMs + 5_000,
                            "N=$n max/min 余量不足 5s：${params.maxBufferMs}/${params.minBufferMs}",
                        )
                    }
                    "N=2..4 max 之和恒为 60s，min 保底且留 5s 余量"
                },
            )

    private fun noopListener() =
        object : MultiPlayerManager.Listener {
            override fun onCellStatus(
                index: Int,
                summary: String,
            ) = Unit

            override fun onCellError(
                index: Int,
                message: String,
            ) = Unit

            override fun onAudioRouteChanged(index: Int) = Unit

            override fun onCellRecovered(index: Int) = Unit
        }

    private fun expect(
        condition: Boolean,
        message: String,
    ) {
        if (!condition) throw AssertionError(message)
    }
}
