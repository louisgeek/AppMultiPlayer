package com.louisgeek.appplayer.core

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

/*
 * 播放文案 key（映射决策的**单一事实来源**）。
 *
 * 背景：状态/错误码 → 文案类别的决策曾存在两份（`PlaybackTexts` 资源映射 +
 * `PlayerManager` 纯函数兜底文案），新增错误码时容易只改一处造成口径漂移。
 * 现在决策收敛到本文件：
 * - 运行时 UI：`PlaybackTexts` 按 key 取字符串资源（随系统语言）；
 * - JVM 单测 / 日志兜底：`PlayerManager.statusSummary/errorDescription` 按 key 取中文纯文本。
 *
 * 新增状态或错误码时，只需要在 [statusKey] / [errorKey] 各加一行分支，
 * 两个载体自动同口径；文案内容本身仍需在 resources 与兜底函数中各写一份
 * （资源系统与纯 JVM 环境无法共用同一存储，这是刻意保留的最小重复）。
 */

/** 播放状态文案 key */
enum class StatusKey {
    IDLE,
    BUFFERING,
    READY_PLAYING,
    READY_PAUSED,
    ENDED,
    UNKNOWN,
}

/** 播放错误文案 key */
enum class ErrorKey {
    NETWORK,
    HTTP_STATUS,
    FILE_NOT_FOUND,
    CLEARTEXT,
    MANIFEST,
    CONTAINER,
    BEHIND_LIVE,
    DECODER,
    UNKNOWN,
}

object PlaybackTextCatalog {
    /** Player 状态 → 文案 key */
    fun statusKey(
        playbackState: Int,
        isPlaying: Boolean,
    ): StatusKey =
        when (playbackState) {
            Player.STATE_IDLE -> StatusKey.IDLE
            Player.STATE_BUFFERING -> StatusKey.BUFFERING
            Player.STATE_READY ->
                if (isPlaying) StatusKey.READY_PLAYING else StatusKey.READY_PAUSED
            Player.STATE_ENDED -> StatusKey.ENDED
            else -> StatusKey.UNKNOWN
        }

    /** PlaybackException.errorCode → 文案 key（错误码组与 Media3 官方分类对齐） */
    fun errorKey(errorCode: Int): ErrorKey =
        when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT,
            -> ErrorKey.NETWORK

            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> ErrorKey.HTTP_STATUS
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> ErrorKey.FILE_NOT_FOUND
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> ErrorKey.CLEARTEXT

            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            -> ErrorKey.MANIFEST

            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            -> ErrorKey.CONTAINER

            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> ErrorKey.BEHIND_LIVE

            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            -> ErrorKey.DECODER

            else -> ErrorKey.UNKNOWN
        }
}
