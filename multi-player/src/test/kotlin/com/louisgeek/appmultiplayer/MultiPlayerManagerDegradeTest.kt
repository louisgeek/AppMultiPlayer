package com.louisgeek.appmultiplayer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.PlaybackConfig
import com.louisgeek.appplayer.core.PlaybackMetrics
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 弱网降级守卫（#21）：某路重缓冲 >= 阈值（3）时仅该路收敛到 1 Mbps 上限且只降一次，
 * 其余路不受影响；阈值以下的快照不触发；release 后迟到的快照不触达已释放 Player。
 *
 * 纯函数 [MultiPlayerManager.degradeCapFor] 锁阈值边界；集成路径经
 * [MultiPlayerManager.handleMetricsSnapshotForTesting] 直达 maybeDegradeLane
 * （与 cellListener.onMetrics 同一代码路径），快照由测试直接构造。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MultiPlayerManagerDegradeTest {
    private class RecordingListener : MultiPlayerManager.Listener {
        val degradedEvents = mutableListOf<Pair<Int, Int>>()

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

        override fun onCellDegraded(
            index: Int,
            maxVideoBitrateBps: Int,
        ) {
            degradedEvents += index to maxVideoBitrateBps
        }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var listener: RecordingListener
    private lateinit var multi: MultiPlayerManager

    @Before
    fun setUp() {
        listener = RecordingListener()
        multi = MultiPlayerManager(context, 3, listener, maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT)
    }

    @After
    fun tearDown() {
        multi.release()
    }

    private fun snapshot(rebufferCount: Int) =
        PlaybackMetrics.Snapshot(
            startupMs = 1_000L,
            rebufferCount = rebufferCount,
            droppedFrames = 0,
            audioUnderruns = 0,
            loadErrors = 0,
            bytesLoaded = 0L,
            bandwidthEstimateBps = 0L,
        )

    @Test
    fun `degrade cap pure function respects threshold boundary`() {
        assertNull(MultiPlayerManager.degradeCapFor(0))
        assertNull("阈值以下（2 次）不得降级", MultiPlayerManager.degradeCapFor(PlaybackConfig.MULTI_DEGRADE_REBUFFER_THRESHOLD - 1))
        assertEquals(
            PlaybackConfig.MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS,
            MultiPlayerManager.degradeCapFor(PlaybackConfig.MULTI_DEGRADE_REBUFFER_THRESHOLD),
        )
        assertEquals(
            PlaybackConfig.MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS,
            MultiPlayerManager.degradeCapFor(99),
        )
    }

    @Test
    fun `lane degrades once at threshold and other lanes are untouched`() {
        multi.handleMetricsSnapshotForTesting(0, snapshot(2))
        assertTrue("阈值以下快照不得触发降级回调", listener.degradedEvents.isEmpty())

        multi.handleMetricsSnapshotForTesting(1, snapshot(3))
        assertEquals(
            listOf(1 to PlaybackConfig.MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS),
            listener.degradedEvents,
        )

        // 同一路后续快照不得重复降级/重复回调（每路只降一次）
        multi.handleMetricsSnapshotForTesting(1, snapshot(9))
        assertEquals(1, listener.degradedEvents.size)

        // 另一路在自己达到阈值前不受第一路影响：其降级仍独立发生且仅一次
        multi.handleMetricsSnapshotForTesting(2, snapshot(3))
        assertEquals(
            listOf(
                1 to PlaybackConfig.MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS,
                2 to PlaybackConfig.MULTI_DEGRADE_MAX_VIDEO_BITRATE_BPS,
            ),
            listener.degradedEvents,
        )
    }

    @Test
    fun `metrics snapshot after release does not degrade or crash`() {
        multi.release()
        multi.handleMetricsSnapshotForTesting(0, snapshot(10))
        assertTrue(listener.degradedEvents.isEmpty())
    }
}
