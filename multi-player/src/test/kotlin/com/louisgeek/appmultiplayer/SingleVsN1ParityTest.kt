package com.louisgeek.appmultiplayer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.PlaybackConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 合并后新增守卫：单路基准与多路内核 N=1 口径逐项一致（不靠"应该没问题"）。
 *
 * - 缓冲水位逐字段相等（由 core 的 PlaybackConfigTest 独立守卫，此处再锁一次壳层预期）
 * - 焦点归属二选一：N=1 交回 ExoPlayer，N>=2 归组合层
 * - 预置流清单非空且全 HTTPS（两入口共用同一份配置）
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SingleVsN1ParityTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `buffer params for one stream equal single stream buffer`() {
        assertEquals(
            "N=1 缓冲水位必须逐字段等于单路基准",
            PlaybackConfig.SINGLE_STREAM_BUFFER,
            PlaybackConfig.bufferForStreamCount(1),
        )
    }

    @Test
    fun `focus ownership differs only by stream count`() {
        val listener =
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
        val one =
            MultiPlayerManager(
                context,
                1,
                listener,
                maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT,
            )
        val many =
            MultiPlayerManager(
                context,
                2,
                listener,
                maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT,
            )
        try {
            assertFalse("N=1 焦点交回 ExoPlayer 自管", one.focusOwnedByComposition)
            assertTrue("N>=2 焦点归组合层统一持有", many.focusOwnedByComposition)
        } finally {
            one.release()
            many.release()
        }
    }

    @Test
    fun `preset streams are shared and https`() {
        assertTrue("预置流清单不得为空", PlaybackConfig.presetStreams.isNotEmpty())
        assertTrue(
            "预置流必须全 HTTPS（debug 明文放行不能成为常态）",
            PlaybackConfig.presetStreams.all { it.url.startsWith("https://") },
        )
    }
}
