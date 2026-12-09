package com.louisgeek.appplayer.core

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * MetricsSink 接线守卫（Robolectric）：
 * stop() / release() 必须把快照交给注入的 sink——监控闭环的最小行为保证。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PlayerManagerMetricsSinkTest {
    private class RecordingSink : MetricsSink {
        val snapshots = mutableListOf<PlaybackMetrics.Snapshot>()

        override fun onSnapshot(snapshot: PlaybackMetrics.Snapshot) {
            snapshots.add(snapshot)
        }
    }

    private lateinit var sink: RecordingSink
    private lateinit var manager: PlayerManager

    @Before
    fun setUp() {
        sink = RecordingSink()
        manager =
            PlayerManager(
                ApplicationProvider.getApplicationContext(),
                NoopListener,
                metricsSink = sink,
            )
    }

    @After
    fun tearDown() {
        manager.release()
    }

    @Test
    fun `stop publishes snapshot to sink`() {
        manager.play("https://example.com/stream.m3u8")
        manager.stop()

        assertEquals(1, sink.snapshots.size)
        val snapshot = sink.snapshots.single()
        // stop 后会话已重置：本会话未起播，startup 保持未打点值
        assertEquals(-1L, snapshot.startupMs)
        assertEquals(0, snapshot.rebufferCount)
    }

    @Test
    fun `metrics are published periodically while playing and stop on pause`() {
        manager.play("https://example.com/stream.m3u8")
        val before = sink.snapshots.size

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PlaybackConfig.METRICS_PUBLISH_INTERVAL_MS + 1))
        assertTrue("播放中应至少多出一次周期快照", sink.snapshots.size > before)

        manager.pause()
        val afterPause = sink.snapshots.size
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PlaybackConfig.METRICS_PUBLISH_INTERVAL_MS * 3))
        assertEquals("暂停后不应再有周期快照", afterPause, sink.snapshots.size)
    }

    @Test
    fun `retry resets startup timing and keeps load errors`() {
        manager.play("https://example.com/stream.m3u8")
        manager.metrics.recordStartup(9_000L)
        manager.metrics.recordRebuffer()
        manager.metrics.recordDroppedFrames(2)
        manager.metrics.recordAudioUnderrun()
        manager.metrics.recordLoadError()
        manager.pause()

        manager.retry()

        val snapshot = manager.metricsSnapshot()
        assertEquals("重试后起播计时必须重新开始", -1L, snapshot.startupMs)
        assertEquals(0, snapshot.rebufferCount)
        assertEquals(0, snapshot.droppedFrames)
        assertEquals(0, snapshot.audioUnderruns)
        assertEquals("loadErrors 作为失败证据保留", 1, snapshot.loadErrors)
    }

    @Test
    fun `listener onMetrics still receives snapshot alongside sink`() {
        val listenerSnapshots = mutableListOf<PlaybackMetrics.Snapshot>()
        val listener =
            object : PlayerManager.Listener by (
                object : PlayerManager.Listener {
                    override fun onStatusChanged(summary: String) = Unit

                    override fun onTrackInfo(info: String) = Unit

                    override fun onError(message: String) = Unit
                }
            ) {
                override fun onMetrics(snapshot: PlaybackMetrics.Snapshot) {
                    listenerSnapshots.add(snapshot)
                }
            }
        manager.addListener(listener)

        manager.play("https://example.com/stream.m3u8")
        manager.stop()

        assertEquals(1, listenerSnapshots.size)
        assertTrue(sink.snapshots.isNotEmpty())
    }

    private object NoopListener : PlayerManager.Listener {
        override fun onStatusChanged(summary: String) = Unit

        override fun onTrackInfo(info: String) = Unit

        override fun onError(message: String) = Unit
    }
}
