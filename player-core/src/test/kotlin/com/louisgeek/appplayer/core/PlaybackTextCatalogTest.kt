package com.louisgeek.appplayer.core

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PlaybackTextCatalog 的 key 决策守卫。
 *
 * 状态/错误码 → key 的映射是 `PlaybackTexts`（资源）与 `PlayerManager`（兜底）
 * 两套载体的共同上游，这里锁定每组错误码的代表值，防止分组漂移。
 */
class PlaybackTextCatalogTest {
    // ── 状态 key ──

    @Test
    fun `status keys map player states`() {
        assertEquals(StatusKey.IDLE, PlaybackTextCatalog.statusKey(Player.STATE_IDLE, false))
        assertEquals(StatusKey.BUFFERING, PlaybackTextCatalog.statusKey(Player.STATE_BUFFERING, true))
        assertEquals(StatusKey.READY_PLAYING, PlaybackTextCatalog.statusKey(Player.STATE_READY, true))
        assertEquals(StatusKey.READY_PAUSED, PlaybackTextCatalog.statusKey(Player.STATE_READY, false))
        assertEquals(StatusKey.ENDED, PlaybackTextCatalog.statusKey(Player.STATE_ENDED, false))
        assertEquals(StatusKey.UNKNOWN, PlaybackTextCatalog.statusKey(-999, false))
    }

    // ── 错误 key（每组断言代表码）──

    @Test
    fun `error keys map all groups`() {
        val expected =
            mapOf(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED to ErrorKey.NETWORK,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT to ErrorKey.NETWORK,
                PlaybackException.ERROR_CODE_TIMEOUT to ErrorKey.NETWORK,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS to ErrorKey.HTTP_STATUS,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND to ErrorKey.FILE_NOT_FOUND,
                PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED to ErrorKey.CLEARTEXT,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED to ErrorKey.MANIFEST,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED to ErrorKey.MANIFEST,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED to ErrorKey.CONTAINER,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED to ErrorKey.CONTAINER,
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW to ErrorKey.BEHIND_LIVE,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED to ErrorKey.DECODER,
                PlaybackException.ERROR_CODE_DECODING_FAILED to ErrorKey.DECODER,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES to ErrorKey.DECODER,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED to ErrorKey.DECODER,
            )
        expected.forEach { (code, key) ->
            assertEquals("errorCode=$code 应映射到 $key", key, PlaybackTextCatalog.errorKey(code))
        }
    }

    @Test
    fun `unknown error code falls back to unknown key`() {
        assertEquals(ErrorKey.UNKNOWN, PlaybackTextCatalog.errorKey(-1))
    }
}
