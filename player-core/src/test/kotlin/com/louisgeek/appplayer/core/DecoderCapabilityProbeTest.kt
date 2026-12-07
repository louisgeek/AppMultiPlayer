package com.louisgeek.appplayer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 解码器能力探测守卫（Robolectric）：
 * - 聚合口径纯函数：无硬解回退、跨编码取最弱、以工程上限封顶、下限保护；
 * - Robolectric 环境下真实探测不炸且落在 [1, MAX_STREAM_COUNT]（环境无关的区间契约，
 *   真实设备数值由真机 SmokeTest / 手工验证覆盖）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DecoderCapabilityProbeTest {
    // ── 聚合口径（纯函数）──

    @Test
    fun `empty instances falls back to configured max`() {
        assertEquals(
            PlaybackConfig.MAX_STREAM_COUNT,
            DecoderCapabilityProbe.aggregate(emptyList(), PlaybackConfig.MAX_STREAM_COUNT),
        )
    }

    @Test
    fun `weakest codec instance wins across implementations`() {
        // 同编码多实现 / 跨编码混排：按最弱兜底，防止多路混排流互相挤兑
        assertEquals(2, DecoderCapabilityProbe.aggregate(listOf(8, 2, 16), 4))
    }

    @Test
    fun `fallback caps probe result`() {
        assertEquals(4, DecoderCapabilityProbe.aggregate(listOf(32), 4))
    }

    @Test
    fun `aggregate never goes below one`() {
        assertEquals(1, DecoderCapabilityProbe.aggregate(listOf(1), 4))
        assertEquals(1, DecoderCapabilityProbe.aggregate(listOf(0), 4))
    }

    // ── 真实探测（Robolectric 环境）区间契约 ──

    @Test
    fun `probe result stays within configured bounds`() {
        val cap = DecoderCapabilityProbe.maxConcurrentVideoInstances()
        assertTrue(
            "探测结果必须落在 1..MAX_STREAM_COUNT，实际 $cap",
            cap in 1..PlaybackConfig.MAX_STREAM_COUNT,
        )
    }

    @Test
    fun `custom fallback is respected`() {
        assertEquals(3, DecoderCapabilityProbe.maxConcurrentVideoInstances(fallback = 3))
    }
}
