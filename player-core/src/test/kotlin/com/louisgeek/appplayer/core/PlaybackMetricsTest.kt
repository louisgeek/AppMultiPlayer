package com.louisgeek.appplayer.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 播放指标纯逻辑守卫：计数、复位、快照口径。
 * 不依赖 Media3 运行时，AnalyticsListener 的适配在 PlayerManager 内完成。
 */
class PlaybackMetricsTest {
    @Test
    fun `snapshot starts empty and records counters`() {
        val metrics = PlaybackMetrics()
        assertEquals(-1L, metrics.snapshot().startupMs)

        metrics.recordStartup(1234L)
        metrics.recordRebuffer()
        metrics.recordRebuffer()
        metrics.recordDroppedFrames(3)
        metrics.recordDroppedFrames(0)
        metrics.recordAudioUnderrun()
        metrics.recordLoadError()
        metrics.recordBandwidth(2048L, 8_000_000L)

        val snapshot = metrics.snapshot()
        assertEquals(1234L, snapshot.startupMs)
        assertEquals(2, snapshot.rebufferCount)
        assertEquals(3, snapshot.droppedFrames)
        assertEquals(1, snapshot.audioUnderruns)
        assertEquals(1, snapshot.loadErrors)
        assertEquals(2048L, snapshot.bytesLoaded)
        assertEquals(8_000_000L, snapshot.bandwidthEstimateBps)
    }

    @Test
    fun `startup keeps first ready only and session reset clears counters`() {
        val metrics = PlaybackMetrics()
        metrics.recordStartup(100L)
        metrics.recordStartup(200L)
        assertEquals(100L, metrics.snapshot().startupMs)

        metrics.recordRebuffer()
        metrics.recordDroppedFrames(5)
        metrics.recordAudioUnderrun()
        metrics.recordLoadError()
        metrics.recordBandwidth(4096L, 6_000_000L)
        metrics.resetSession()

        val snapshot = metrics.snapshot()
        assertEquals(-1L, snapshot.startupMs)
        assertEquals(0, snapshot.rebufferCount)
        assertEquals(0, snapshot.droppedFrames)
        assertEquals(0, snapshot.audioUnderruns)
        assertEquals(0, snapshot.loadErrors)
        // 会话累计量不得跨 play() 残留冒充新会话数据
        assertEquals(0L, snapshot.bytesLoaded)
        assertEquals(0L, snapshot.bandwidthEstimateBps)
    }

    @Test
    fun `retry reset clears session counters but keeps load errors`() {
        val metrics = PlaybackMetrics()
        metrics.recordStartup(900L)
        metrics.recordRebuffer()
        metrics.recordDroppedFrames(2)
        metrics.recordAudioUnderrun()
        metrics.recordLoadError()
        metrics.recordBandwidth(4096L, 6_000_000L)
        metrics.resetForRetry()

        val snapshot = metrics.snapshot()
        assertEquals(-1L, snapshot.startupMs)
        assertEquals(0, snapshot.rebufferCount)
        assertEquals(0, snapshot.droppedFrames)
        assertEquals(0, snapshot.audioUnderruns)
        // 带宽累计随新会话清零，只有失败证据（loadErrors）保留
        assertEquals(0L, snapshot.bytesLoaded)
        assertEquals(0L, snapshot.bandwidthEstimateBps)
        // 失败证据保留：重试后仍能看出该路曾反复失败
        assertEquals(1, snapshot.loadErrors)
    }

    @Test
    fun `analytics events map to the right counters`() {
        val metrics = PlaybackMetrics()
        metrics.onAnalyticsEvent(PlaybackMetrics.AnalyticsEvent.DroppedFrames(4))
        metrics.onAnalyticsEvent(PlaybackMetrics.AnalyticsEvent.AudioUnderrun)
        metrics.onAnalyticsEvent(PlaybackMetrics.AnalyticsEvent.Rebuffer)
        metrics.onAnalyticsEvent(PlaybackMetrics.AnalyticsEvent.Bandwidth(1024L, 4_000_000L))

        val snapshot = metrics.snapshot()
        assertEquals(4, snapshot.droppedFrames)
        assertEquals(1, snapshot.audioUnderruns)
        assertEquals(1, snapshot.rebufferCount)
        assertEquals(1024L, snapshot.bytesLoaded)
        assertEquals(4_000_000L, snapshot.bandwidthEstimateBps)
    }
}
