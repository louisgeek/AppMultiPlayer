package com.louisgeek.appplayer.core

/**
 * 播放配置集中处。
 *
 * 模块编号对应《Media3 HLS 播放架构.md》：
 * - #2  网络请求：超时与 User-Agent
 * - #14 缓冲节流：DefaultLoadControl 各水位时长
 * - #15 Seek：步长
 * - #1  源入口：预置测试流清单（MediaItem 的 URI 来源）
 */
object PlaybackConfig {
    // ── #14 缓冲节流（DefaultLoadControl）──

    /**
     * 起播前缓冲 1.5s：Media3 默认 2.5s，Reddit 实验（bufferForPlaybackMs 2.5s→1s）
     * 实测 >2s 加载时长减少 17.7%、重缓冲反降 4.8%；本工程取 1.5s 平衡起播速度与抗抖动，
     * 真机基线对比见 `docs/场景验证矩阵.md` S1（优化前 READY 2311ms 为历史单次观测）。
     */
    const val BUFFER_FOR_PLAYBACK_MS = 1_500

    /**
     * 重缓冲后需再缓冲 1.5s：同上实验（5s→1s），卡顿恢复更快且不增加连续卡顿。
     */
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_500

    /**
     * 目标缓冲 20s，min == max（Drip-Feeding 匀速填充）：
     * - min==max 使下载持续小步填充而非"填满 60s 后暂停"，不稳定网络下重缓冲更少；
     * - 内存峰值口径（时间优先模式，10 Mbps）：20s ≈ 25 MB
     *   （历史：60s ≈ 75 MB、120s ≈ 150 MB 有低内存机被回收风险）；
     * - 由单测守住这条内存预算与 drip-feeding 契约（PlaybackConfigTest）。
     */
    const val SINGLE_STREAM_MIN_BUFFER_MS = 20_000
    const val SINGLE_STREAM_MAX_BUFFER_MS = 20_000

    /**
     * 单路缓冲参数集。显式配置而非依赖隐式默认；N=1 时 bufferForStreamCount(1) 等于本值（单测守卫）。
     *
     */
    val SINGLE_STREAM_BUFFER =
        BufferParams(
            minBufferMs = SINGLE_STREAM_MIN_BUFFER_MS,
            maxBufferMs = SINGLE_STREAM_MAX_BUFFER_MS,
            bufferForPlaybackMs = BUFFER_FOR_PLAYBACK_MS,
            bufferForPlaybackAfterRebufferMs = BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )

    /** 多路并发上限：受设备硬件解码器数量限制 */
    const val MAX_STREAM_COUNT = 4

    // ── 监控：周期指标 ──

    /** 播放中指标快照间隔：长时播放中途劣化必须可观测（不依赖 stop 才上报） */
    const val METRICS_PUBLISH_INTERVAL_MS = 10_000L

    // ── #21 弱网降级：多路单路持续重缓冲时的码率收敛 ──

    /** 某路重缓冲次数达到该阈值即视为"该路网络不足"，触发单路降码率（每路只降一次） */
    const val MULTI_DEGRADE_REBUFFER_THRESHOLD = 3

    /** 降级后的单路视频码率上限（1 Mbps）：优先保连续播放，画质让位于不卡顿 */
    const val MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS = 1_000_000

    /** 多路 min 水位保底：再低会导致起播/重缓冲过于敏感 */
    private const val MULTI_MIN_BUFFER_FLOOR_MS = 10_000

    /** min 与 max 之间至少留 5s 余量，避免两档贴太近导致缓冲抖动 */
    private const val MULTI_BUFFER_HEADROOM_MS = 5_000

    /**
     * 多路缓冲总量预算（N≥2）：N 路 max 之和 = 60s——时间优先模式下 max 直接决定内存峰值，
     * 只有总量守恒，多路内存峰值才不会随 N 线性放大（评审 P2-1）。
     * 与单路 20s（drip-feeding）解耦：N=4 时每路 min 10s / max 15s，无法用 20s 预算装下。
     */
    const val MULTI_TOTAL_MAX_BUDGET_MS = 60_000

    /**
     * 按路数分配缓冲预算（总量口径，而非逐路各自满额）：
     * - N=1 直接返回 [SINGLE_STREAM_BUFFER]（与单路逐字段等价，N=1 无损耗对齐由单测守卫）；
     * - N≥2：min 按 1/N 缩减保底 [MULTI_MIN_BUFFER_FLOOR_MS]，max 按 1/N 分配
     *   使 N 路 max 之和 = [MULTI_TOTAL_MAX_BUDGET_MS]，且 max ≥ min + [MULTI_BUFFER_HEADROOM_MS]；
     * - 起播/重缓冲门槛与单路一致（[BUFFER_FOR_PLAYBACK_MS]）。
     */
    fun bufferForStreamCount(streamCount: Int): BufferParams {
        val n = streamCount.coerceIn(1, MAX_STREAM_COUNT)
        if (n == 1) return SINGLE_STREAM_BUFFER
        val minBufferMs = maxOf(MULTI_MIN_BUFFER_FLOOR_MS, MULTI_TOTAL_MAX_BUDGET_MS / n / 2)
        val maxBufferMs = maxOf(minBufferMs + MULTI_BUFFER_HEADROOM_MS, MULTI_TOTAL_MAX_BUDGET_MS / n)
        return BufferParams(
            minBufferMs = minBufferMs,
            maxBufferMs = maxBufferMs,
            bufferForPlaybackMs = BUFFER_FOR_PLAYBACK_MS,
            bufferForPlaybackAfterRebufferMs = BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )
    }

    // ── #15 Seek ──
    const val SEEK_INCREMENT_MS = 10_000L

    // ── #2 网络请求 ──
    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 15_000
    const val USER_AGENT = "AppPlayer/0.1.0 (Media3-HLS; Android)"

    // ── #21 降级：分片加载失败重试 ──

    /** 显式配置重试次数，退避沿用官方 DefaultLoadErrorHandlingPolicy */
    const val LOAD_ERROR_RETRY_COUNT = 3

    /**
     * 预置测试流（均为公开测试源，全 HTTPS 由单测守卫）。
     *
     * 覆盖面：单码率 / 多码率、TS / fMP4、点播 / 直播，
     * 用于验证 HLS 全链路在不同封装与清单形态下的表现。
     */
    val presetStreams: List<StreamItem> =
        listOf(
            StreamItem(
                "BipBop 4x3 gear1",
                "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_4x3/gear1/prog_index.m3u8",
            ),
            StreamItem(
                "xgplayer fMP4",
                "https://sf1-cdn-tos.huoshanstatic.com/obj/media-fe/xgplayer_doc_video/hls/xgplayer-demo.m3u8",
            ),
            StreamItem(
                "BipBop 16x9",
                "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8",
            ),
            StreamItem(
                "BipBop fMP4",
                "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8",
            ),
            StreamItem(
                "Mux BBB",
                "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8",
            ),
            StreamItem(
                "Tears of Steel",
                "https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8",
            ),
            StreamItem(
                "Unified 直播",
                "https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8",
            ),
        )
}

/** DefaultLoadControl 水位参数集（文档 #14） */
data class BufferParams(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
)

data class StreamItem(
    val title: String,
    val url: String,
)
