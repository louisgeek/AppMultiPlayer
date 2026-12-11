package com.louisgeek.appplayer.core

import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi

/**
 * 播放质量指标（进程内轻量采集，不依赖任何上报 SDK）。
 *
 * 采集点全部来自 Media3 的 `AnalyticsListener` 回调，只做计数与最近值，不做聚合运算。
 * 变更均发生在应用主线程（Media3 回调线程契约，单一写者），`++` 非原子操作依赖该契约；
 * 字段用 @Volatile 保证跨线程快照读取的可见性。
 *
 * 上报接入点：`PlayerManager.Listener.onMetrics` 每 10s 或停止时发出一次快照，
 * 生产项目可在这里接 Crashlytics / Sentry / 自建埋点，替换 `Log` 输出即可。
 */
@UnstableApi
class PlaybackMetrics {
    /** 一次播放会话的指标快照（不可变，便于跨线程传递） */
    data class Snapshot(
        val startupMs: Long,
        val rebufferCount: Int,
        val droppedFrames: Int,
        val audioUnderruns: Int,
        val loadErrors: Int,
        val bytesLoaded: Long,
        val bandwidthEstimateBps: Long,
    )

    @Volatile
    private var startupMs: Long = -1L

    @Volatile
    private var rebufferCount: Int = 0

    @Volatile
    private var droppedFrames: Int = 0

    @Volatile
    private var audioUnderruns: Int = 0

    @Volatile
    private var loadErrors: Int = 0

    @Volatile
    private var bytesLoaded: Long = 0L

    @Volatile
    private var bandwidthEstimateBps: Long = 0L

    /** play() → 首次 READY 的耗时；未就绪为 -1 */
    fun recordStartup(elapsedMs: Long) {
        if (startupMs < 0L) startupMs = elapsedMs
    }

    fun recordRebuffer() {
        rebufferCount++
    }

    fun recordDroppedFrames(count: Int) {
        if (count > 0) droppedFrames += count
    }

    fun recordAudioUnderrun() {
        audioUnderruns++
    }

    fun recordLoadError() {
        loadErrors++
    }

    fun recordBandwidth(
        totalBytesLoaded: Long,
        bitrateEstimateBps: Long,
    ) {
        if (totalBytesLoaded > 0) bytesLoaded = totalBytesLoaded
        if (bitrateEstimateBps > 0) bandwidthEstimateBps = bitrateEstimateBps
    }

    fun snapshot(): Snapshot =
        Snapshot(
            startupMs = startupMs,
            rebufferCount = rebufferCount,
            droppedFrames = droppedFrames,
            audioUnderruns = audioUnderruns,
            loadErrors = loadErrors,
            bytesLoaded = bytesLoaded,
            bandwidthEstimateBps = bandwidthEstimateBps,
        )

    /**
     * 重试前复位：把"失败等待期"从起播计时里剔除，并清空本次会话的卡顿计数。
     * loadErrors 故意保留——它记录"本路曾反复失败"，是重试后仍要看到的稳定性证据。
     * bytesLoaded/bandwidthEstimateBps 随会话重置：重试是一次新起播，旧带宽快照不应冒充新会话量级。
     */
    fun resetForRetry() {
        startupMs = -1L
        rebufferCount = 0
        droppedFrames = 0
        audioUnderruns = 0
        bytesLoaded = 0L
        bandwidthEstimateBps = 0L
    }

    /** 新一次 play() 前复位会话指标（保留累计值语义会在切源后失真） */
    fun resetSession() {
        startupMs = -1L
        rebufferCount = 0
        droppedFrames = 0
        audioUnderruns = 0
        loadErrors = 0
        bytesLoaded = 0L
        bandwidthEstimateBps = 0L
    }

    /**
     * 把 Media3 的 AnalyticsListener 事件折算到指标。
     * 只覆盖对排障最有价值的三类：卡顿、掉帧、音频欠载；加载错误由 Player.Listener 记录。
     */
    @VisibleForTesting
    fun onAnalyticsEvent(event: AnalyticsEvent) {
        when (event) {
            is AnalyticsEvent.DroppedFrames -> recordDroppedFrames(event.count)
            is AnalyticsEvent.AudioUnderrun -> recordAudioUnderrun()
            is AnalyticsEvent.Bandwidth -> recordBandwidth(event.bytesLoaded, event.bitrateBps)
            is AnalyticsEvent.Rebuffer -> recordRebuffer()
        }
    }

    /** 纯数据事件，避免在 core 里散落 Media3 回调签名 */
    sealed interface AnalyticsEvent {
        data class DroppedFrames(
            val count: Int,
        ) : AnalyticsEvent

        data object AudioUnderrun : AnalyticsEvent

        data class Bandwidth(
            val bytesLoaded: Long,
            val bitrateBps: Long,
        ) : AnalyticsEvent

        data object Rebuffer : AnalyticsEvent
    }
}
