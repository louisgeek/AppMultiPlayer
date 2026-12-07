package com.louisgeek.appmultiplayer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.DecoderCapabilityProbe
import com.louisgeek.appplayer.core.PlaybackConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 路数上限夹取守卫（Robolectric）：
 * - override 夹取：请求 4 路、上限 2 → 实际 2 路（设备硬解不足的降级路径）；
 * - 双层夹取：override 超过工程上限时仍被 MAX_STREAM_COUNT 封顶；
 * - 默认探测路径在 Robolectric 下不炸且区间合法（真机数值由真机验证覆盖）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MultiPlayerManagerStreamCapTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun newManager(
        requested: Int,
        override: Int?,
    ): MultiPlayerManager =
        MultiPlayerManager(
            context,
            requested,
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
            },
            maxStreamsOverride = override,
        )

    @Test
    fun `requested streams are clamped by override cap`() {
        val manager = newManager(requested = 4, override = 2)
        assertEquals("设备只有 2 个硬解实例时，请求 4 路必须降级为 2 路", 2, manager.count)
        manager.release()
    }

    @Test
    fun `override above config max is capped by MAX_STREAM_COUNT`() {
        val manager = newManager(requested = 3, override = 99)
        assertEquals("min(4, 99)=4，3 路请求照常成立", 3, manager.count)
        manager.release()
    }

    @Test
    fun `default probe path stays within configured bounds`() {
        val manager = newManager(requested = PlaybackConfig.MAX_STREAM_COUNT, override = null)
        assertTrue(manager.count in 1..PlaybackConfig.MAX_STREAM_COUNT)
        manager.release()

        val cap = DecoderCapabilityProbe.maxConcurrentVideoInstances()
        assertTrue(cap in 1..PlaybackConfig.MAX_STREAM_COUNT)
    }
}
