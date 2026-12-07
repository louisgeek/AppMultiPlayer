package com.louisgeek.appplayer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放配置的纯 JVM 单测：不依赖 Android 运行时，覆盖缓冲缩水与预置流约束 */
class PlaybackConfigTest {
    @Test
    fun `single buffer params are preserved when count is one`() {
        assertEquals(PlaybackConfig.SINGLE_STREAM_BUFFER, PlaybackConfig.bufferForStreamCount(1))
    }

    @Test
    fun `buffer shrinks by stream count with floor`() {
        val two = PlaybackConfig.bufferForStreamCount(2)
        assertEquals(15_000, two.minBufferMs)
        assertEquals(30_000, two.maxBufferMs)
        assertEquals(PlaybackConfig.BUFFER_FOR_PLAYBACK_MS, two.bufferForPlaybackMs)
        assertEquals(
            PlaybackConfig.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            two.bufferForPlaybackAfterRebufferMs,
        )

        val three = PlaybackConfig.bufferForStreamCount(3)
        // min 30_000 / 3 = 10_000（触到 min floor）；max 60_000 / 3 = 20_000（总量预算）
        assertEquals(10_000, three.minBufferMs)
        assertEquals(20_000, three.maxBufferMs)

        val four = PlaybackConfig.bufferForStreamCount(4)
        // 30_000 / 4 = 7_500 低于 floor，取 10_000；max 15_000（60s 总量均分给 4 路）
        assertEquals(10_000, four.minBufferMs)
        assertEquals(15_000, four.maxBufferMs)
    }

    @Test
    fun `total multi buffer stays within multi budget`() {
        // 评审 P2-1：N≥2 路 max 之和 = 多路总量预算 60s，不得随 N 放大；
        // N=1 与单路逐字段等价（drip-feeding 20s），不适用多路预算
        (2..PlaybackConfig.MAX_STREAM_COUNT).forEach { n ->
            val params = PlaybackConfig.bufferForStreamCount(n)
            assertEquals(
                "N=$n 时 max 总量必须等于多路预算（60s），不得随 N 放大",
                PlaybackConfig.MULTI_TOTAL_MAX_BUDGET_MS,
                n * params.maxBufferMs,
            )
            assertTrue("max 必须大于 min（N=$n）", params.maxBufferMs > params.minBufferMs)
        }
    }

    @Test
    fun `buffer params never fall below floors and count is clamped`() {
        val four = PlaybackConfig.bufferForStreamCount(4)
        assertEquals(four, PlaybackConfig.bufferForStreamCount(Int.MAX_VALUE))
        assertTrue(four.minBufferMs >= 10_000)
        assertTrue("四路 max 仍需覆盖 15s 总量预算", four.maxBufferMs >= 15_000)
    }

    @Test
    fun `single buffer is drip feeding within memory budget`() {
        // 时间优先模式下 max 水位直接决定内存峰值：10 Mbps × 20s ≈ 25MB
        // （历史：60s ≈ 75MB、120s ≈ 150MB 有低内存机被回收风险）。
        assertEquals(20_000, PlaybackConfig.SINGLE_STREAM_MAX_BUFFER_MS)
        // Drip-Feeding：min == max，下载持续匀速填充（Reddit 实验：不稳定网络重缓冲更少）
        assertEquals(PlaybackConfig.SINGLE_STREAM_MIN_BUFFER_MS, PlaybackConfig.SINGLE_STREAM_MAX_BUFFER_MS)
        // 快速起播门槛：1.5s（官方默认 2.5s / 5s，Reddit 实验数据支撑）
        assertEquals(1_500, PlaybackConfig.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(1_500, PlaybackConfig.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
    }

    @Test
    fun `preset streams are https and non empty`() {
        assertEquals(7, PlaybackConfig.presetStreams.size)
        assertTrue(PlaybackConfig.presetStreams.all { it.url.startsWith("https://") })
        assertTrue(PlaybackConfig.presetStreams.all { it.title.isNotBlank() })
        // 多路模式依赖「循环分配」取前 N 条：预置流数量必须大于 MAX_STREAM_COUNT 才不会触发复用
        assertTrue(PlaybackConfig.presetStreams.size > PlaybackConfig.MAX_STREAM_COUNT)
        // URL 与标题均不允许重复：重复 URL 会让循环分配与单路预置按钮语义混乱
        assertEquals(
            7,
            PlaybackConfig.presetStreams
                .map { it.url }
                .distinct()
                .size,
        )
        assertEquals(
            7,
            PlaybackConfig.presetStreams
                .map { it.title }
                .distinct()
                .size,
        )
    }
}
