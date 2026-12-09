package com.louisgeek.appplayer.core

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi

/**
 * 播放文案本地化（core 资源 + app 语言）。
 *
 * 为什么放在 core：
 * - 状态/错误/轨道文案由 `PlayerManager` 统一产生，单路、多路、Service 三处必须同口径；
 * - key 决策统一来自 `PlaybackTextCatalog`（单一事实来源），本类只负责 key → 资源；
 * - 纯函数 `PlayerManager.statusSummary/errorDescription` 保留给 JVM 单测与日志兜底，
 *   运行期 UI 一律走本类，文案随系统语言切换。
 *
 * 资源默认中文、`values-en` 英文；新增语言只需补 values-xx。
 */
@UnstableApi
class PlaybackTexts(
    private val context: Context,
) {
    fun status(
        playbackState: Int,
        isPlaying: Boolean,
    ): String =
        context.getString(
            when (PlaybackTextCatalog.statusKey(playbackState, isPlaying)) {
                StatusKey.IDLE -> R.string.playback_status_idle
                StatusKey.BUFFERING -> R.string.playback_status_buffering
                StatusKey.READY_PLAYING -> R.string.playback_status_playing
                StatusKey.READY_PAUSED -> R.string.playback_status_ready_paused
                StatusKey.ENDED -> R.string.playback_status_ended
                StatusKey.UNKNOWN -> R.string.playback_status_unknown
            },
            playbackState,
        )

    fun behindLiveWindow(): String = context.getString(R.string.playback_behind_live_recovering)

    fun error(error: PlaybackException): String = error(error.errorCode, error.errorCodeName, error.cause)

    fun error(
        errorCode: Int,
        errorCodeName: String,
        cause: Throwable?,
    ): String {
        val hintRes =
            when (PlaybackTextCatalog.errorKey(errorCode)) {
                ErrorKey.NETWORK -> R.string.playback_error_network
                ErrorKey.HTTP_STATUS -> R.string.playback_error_http_status
                ErrorKey.FILE_NOT_FOUND -> R.string.playback_error_file_not_found
                ErrorKey.CLEARTEXT -> R.string.playback_error_cleartext
                ErrorKey.MANIFEST -> R.string.playback_error_manifest
                ErrorKey.CONTAINER -> R.string.playback_error_container
                ErrorKey.BEHIND_LIVE -> R.string.playback_error_behind_live
                ErrorKey.DECODER -> R.string.playback_error_decoder
                ErrorKey.UNKNOWN -> R.string.playback_error_unknown
            }
        val hint =
            if (hintRes == R.string.playback_error_http_status) {
                context.getString(hintRes, PlayerManager.httpStatus(cause))
            } else if (hintRes == R.string.playback_error_unknown) {
                context.getString(hintRes, errorCodeName)
            } else {
                context.getString(hintRes)
            }
        return context.getString(R.string.playback_error_format, errorCodeName, hint)
    }

    /** 轨道详情：选中轨道逐条列出，未选中时明确提示（避免 UI 空白） */
    fun tracks(tracks: Tracks): String {
        val sb = StringBuilder(context.getString(R.string.playback_track_title))
        var any = false
        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                if (!group.isTrackSelected(i)) continue
                // 元数据轨（ID3/emsg 等，type=5）与未知轨对用户无意义，不展示；
                // 否则轨道详情会出现 “轨道类型 5: ?” 这类内部编号噪声。
                if (group.type == C.TRACK_TYPE_METADATA || group.type == C.TRACK_TYPE_UNKNOWN) continue
                any = true
                val f = group.getTrackFormat(i)
                val bitrate = describeBitrate(f.bitrate)
                when (group.type) {
                    C.TRACK_TYPE_VIDEO ->
                        sb.append('\n').append(
                            context.getString(
                                R.string.playback_track_video,
                                f.width,
                                f.height,
                                f.codecs ?: context.getString(R.string.playback_track_codecs_unknown),
                                bitrate,
                            ),
                        )

                    C.TRACK_TYPE_AUDIO ->
                        sb.append('\n').append(
                            context.getString(
                                R.string.playback_track_audio,
                                f.sampleRate,
                                f.channelCount,
                                f.codecs ?: context.getString(R.string.playback_track_codecs_unknown),
                                bitrate,
                            ),
                        )

                    C.TRACK_TYPE_TEXT ->
                        sb.append('\n').append(
                            context.getString(
                                R.string.playback_track_text,
                                f.label ?: f.language ?: context.getString(R.string.playback_track_codecs_unknown),
                            ),
                        )

                    // 其余类型（metadata / 未知）不展示内部编号
                    else -> continue
                }
            }
        }
        if (!any) sb.append('\n').append(context.getString(R.string.playback_track_none))
        return sb.toString()
    }

    private fun describeBitrate(bitrate: Int): String =
        if (bitrate == Format.NO_VALUE) {
            context.getString(R.string.playback_track_bitrate_unknown)
        } else {
            "${bitrate / 1000}kbps"
        }
}
