package com.louisgeek.appplayer.core

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PlayerManager 纯函数逻辑的本地单元测试：状态映射、错误映射、播放配置。
 *
 * 全部不依赖 Android 运行时：
 * - 错误映射走 `(errorCode, errorCodeName, cause)` 纯函数重载，不构造 Media3 异常对象；
 * - 需要 android.net.Uri 的「HTTP 状态码提取」用例放在 androidTest（PlaybackErrorMappingTest）。
 */
class PlayerManagerTest {
    // ── #16 状态机映射 ──

    @Test
    fun statusSummary_idle() {
        assertEquals("状态：待机", PlayerManager.statusSummary(Player.STATE_IDLE, false))
    }

    @Test
    fun statusSummary_buffering() {
        assertEquals("状态：缓冲中", PlayerManager.statusSummary(Player.STATE_BUFFERING, false))
    }

    @Test
    fun statusSummary_readyPlaying() {
        assertEquals("状态：播放中", PlayerManager.statusSummary(Player.STATE_READY, true))
    }

    @Test
    fun statusSummary_readyPaused() {
        assertEquals("状态：已就绪（暂停）", PlayerManager.statusSummary(Player.STATE_READY, false))
    }

    @Test
    fun statusSummary_ended() {
        assertEquals("状态：播放结束", PlayerManager.statusSummary(Player.STATE_ENDED, false))
    }

    @Test
    fun statusSummary_unknown() {
        assertEquals("状态：未知状态(99)", PlayerManager.statusSummary(99, false))
    }

    // ── 重缓冲边沿计数：只认「已就绪后进入 BUFFERING」的边沿，多回调重复投递不重复计 ──

    @Test
    fun rebufferTransition_countsEnteringBufferingAfterReady() {
        assertTrue(
            PlayerManager.isRebufferTransition(Player.STATE_READY, Player.STATE_BUFFERING, readyLogged = true),
        )
        assertTrue(
            PlayerManager.isRebufferTransition(Player.STATE_ENDED, Player.STATE_BUFFERING, readyLogged = true),
        )
    }

    @Test
    fun rebufferTransition_ignoresInitialBufferingAndDuplicateBuffering() {
        // 起播阶段尚未 READY：首次 BUFFERING 是起播不是重缓冲
        assertFalse(
            PlayerManager.isRebufferTransition(Player.STATE_IDLE, Player.STATE_BUFFERING, readyLogged = false),
        )
        // onIsPlayingChanged 等连带回调重复投递 BUFFERING：上一个状态已是 BUFFERING，不重复计
        assertFalse(
            PlayerManager.isRebufferTransition(Player.STATE_BUFFERING, Player.STATE_BUFFERING, readyLogged = true),
        )
        // 离开 BUFFERING 本身不计
        assertFalse(
            PlayerManager.isRebufferTransition(Player.STATE_BUFFERING, Player.STATE_READY, readyLogged = true),
        )
    }

    // ── #16 错误映射（纯函数）──

    @Test
    fun errorDescription_networkTimeout() {
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                "TIMEOUT",
                null,
            )
        assertTrue(text.contains("网络连接失败或超时"))
    }

    @Test
    fun errorDescription_badHttpStatusWithoutCause() {
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                "BAD_HTTP_STATUS",
                null,
            )
        assertTrue(text.contains("HTTP 状态异常（0）"))
    }

    @Test
    fun errorDescription_badHttpStatusWithNonMatchingCause() {
        // cause 链里没有 InvalidResponseCodeException 时应回落为 0，而不是抛异常
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                "BAD_HTTP_STATUS",
                RuntimeException("boom"),
            )
        assertTrue(text.contains("HTTP 状态异常（0）"))
    }

    @Test
    fun errorDescription_manifestMalformed() {
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                "MANIFEST",
                null,
            )
        assertTrue(text.contains("playlist 解析失败"))
    }

    @Test
    fun errorDescription_decoderFailed() {
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                "DECODING",
                null,
            )
        assertTrue(text.contains("解码失败"))
    }

    @Test
    fun errorDescription_unknownCode() {
        val text = PlayerManager.errorDescription(-1, "MYSTERY", null)
        assertTrue(text.contains("MYSTERY"))
    }

    @Test
    fun errorDescription_cleartextNotPermitted() {
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                "CLEARTEXT_NOT_PERMITTED",
                null,
            )
        assertTrue(text.contains("明文 HTTP 被拒绝"))
        assertTrue(text.contains("debug 包"))
    }

    @Test
    fun errorDescription_behindLiveWindow() {
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
                "BEHIND_LIVE_WINDOW",
                null,
            )
        assertTrue(text.contains("直播窗口"))
    }

    @Test
    fun errorDescription_manifestUnsupported() {
        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                "MANIFEST_UNSUPPORTED",
                null,
            )
        assertTrue(text.contains("playlist 解析失败"))
    }

    @Test
    fun httpStatus_returnsZeroWithoutCause() {
        assertEquals(0, PlayerManager.httpStatus(null))
    }

    // ── PlaybackConfig 常量合理性 ──

    @Test
    fun playbackConfig_bufferWatermarksAreConsistent() {
        assertTrue(PlaybackConfig.BUFFER_FOR_PLAYBACK_MS > 0)
        // Drip-Feeding 语义：重缓冲门槛与起播门槛一致（快速恢复）、min == max（匀速填充）
        assertTrue(PlaybackConfig.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS >= PlaybackConfig.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(PlaybackConfig.SINGLE_STREAM_MIN_BUFFER_MS, PlaybackConfig.SINGLE_STREAM_MAX_BUFFER_MS)
    }

    @Test
    fun playbackConfig_bufferStaysWithinMemoryBudget() {
        // 内存预算守卫：时间优先模式不设字节上限，SINGLE_STREAM_MAX_BUFFER_MS 直接决定内存峰值。
        // 10 Mbps × 20s ≈ 25 MB（drip-feeding；历史 60s ≈ 75MB、120s ≈ 150MB 有被回收风险）。
        assertTrue(
            "SINGLE_STREAM_MAX_BUFFER_MS 不应超过 60s（内存预算守卫）",
            PlaybackConfig.SINGLE_STREAM_MAX_BUFFER_MS <= 60_000,
        )
        assertTrue(PlaybackConfig.SINGLE_STREAM_MIN_BUFFER_MS > 0)
    }

    @Test
    fun playbackConfig_timeoutsAndSeekPositive() {
        assertTrue(PlaybackConfig.CONNECT_TIMEOUT_MS > 0)
        assertTrue(PlaybackConfig.READ_TIMEOUT_MS > 0)
        assertTrue(PlaybackConfig.SEEK_INCREMENT_MS > 0)
    }

    @Test
    fun playbackConfig_presetStreamsNotEmpty() {
        assertTrue(PlaybackConfig.presetStreams.isNotEmpty())
        assertTrue(PlaybackConfig.presetStreams.all { it.url.isNotEmpty() })
    }

    @Test
    fun playbackConfig_presetStreamsUseHttps() {
        // release 变体全局禁止明文 HTTP，预置流必须是 HTTPS，否则必然播放失败
        assertTrue(
            "预置流必须全部使用 HTTPS（release 禁止明文）",
            PlaybackConfig.presetStreams.all { it.url.startsWith("https://") },
        )
    }
}
