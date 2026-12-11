package com.louisgeek.appplayer.core

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * PlaybackTexts 资源映射守卫（Robolectric，中英双语）：
 * 状态六键、错误九键（含 HTTP 状态码格式化与 UNKNOWN 回退）、轨道路由渲染的
 * 每条资源分支都执行到并断言实际文案。此前该类行覆盖仅约 30%：
 * 纯函数口径（PlaybackTextCatalog）全测过，但 key -> 资源 的运行时映射只有
 * 中文错误前缀被顺带踩到，新增语言/改文案时无守卫。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "zh-rCN")
class PlaybackTextsTest {
    private val texts = PlaybackTexts(ApplicationProvider.getApplicationContext())

    @Test
    fun `status maps every key to its zh string`() {
        assertEquals("状态：待机", texts.status(Player.STATE_IDLE, false))
        assertEquals("状态：缓冲中", texts.status(Player.STATE_BUFFERING, false))
        assertEquals("状态：播放中", texts.status(Player.STATE_READY, true))
        assertEquals("状态：已就绪（暂停）", texts.status(Player.STATE_READY, false))
        assertEquals("状态：播放结束", texts.status(Player.STATE_ENDED, false))
        assertEquals("状态：未知状态(999)", texts.status(999, false))
        assertTrue(texts.behindLiveWindow().contains("追回"))
    }

    @Test
    fun `error maps every key with formatted hints`() {
        fun errorText(
            code: Int,
            name: String,
        ) = texts.error(code, name, null)

        assertTrue(errorText(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, "NET").contains("网络连接失败或超时"))
        assertTrue(errorText(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, "HTTP").contains("HTTP 状态异常（0）"))
        assertTrue(errorText(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, "NOT_FOUND").contains("分片或 playlist 不存在"))
        assertTrue(errorText(PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED, "CLEARTEXT").contains("明文 HTTP 被拒绝"))
        assertTrue(errorText(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, "MANIFEST").contains("playlist 解析失败"))
        assertTrue(errorText(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, "CONTAINER").contains("分片容器解析失败"))
        assertTrue(errorText(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, "BEHIND").contains("已落后直播窗口。建议"))
        assertTrue(errorText(PlaybackException.ERROR_CODE_DECODING_FAILED, "DECODER").contains("解码失败。建议"))

        val unknown = errorText(9999, "SOMETHING_NEW")
        assertTrue(unknown.startsWith("错误：SOMETHING_NEW"))
        assertTrue(unknown.contains("播放错误（SOMETHING_NEW）"))
    }

    private fun group(
        format: Format,
        selected: Boolean,
    ) = Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected))

    @Test
    fun `tracks renders selected video audio text and skips metadata`() {
        val video =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .setWidth(1280)
                .setHeight(720)
                .setCodecs("avc1.640028")
                .setAverageBitrate(2_000_000)
                .build()
        val audio =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setSampleRate(48_000)
                .setChannelCount(2)
                .setCodecs("mp4a.40.2")
                .setAverageBitrate(128_000)
                .build()
        val text =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.TEXT_VTT)
                .setLabel("中文简体")
                .build()
        val metadata =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.APPLICATION_ID3)
                .setLabel("META-SHOULD-BE-SKIPPED")
                .build()
        val unknownBitrateVideo =
            Format
                .Builder()
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .setWidth(640)
                .setHeight(360)
                .build()

        val tracks =
            Tracks(
                listOf(
                    group(video, selected = true),
                    group(audio, selected = true),
                    group(text, selected = true),
                    group(metadata, selected = true),
                    group(unknownBitrateVideo, selected = true),
                ),
            )

        val rendered = texts.tracks(tracks)
        assertTrue(rendered.contains("1280 x 720"))
        assertTrue(rendered.contains("avc1.640028"))
        assertTrue(rendered.contains("2000kbps"))
        assertTrue(rendered.contains("48000Hz 2ch"))
        assertTrue(rendered.contains("中文简体"))
        assertTrue("码率/编码缺失应回退未知文案:\n$rendered", rendered.contains("码率未知"))
        assertTrue(rendered.contains("编码未知"))
        assertFalse("元数据轨不得出现在轨道详情:\n$rendered", rendered.contains("META-SHOULD-BE-SKIPPED"))
    }

    @Test
    fun `tracks with nothing selected says none`() {
        val rendered = texts.tracks(Tracks(emptyList()))
        assertTrue(rendered.contains("（未选中任何轨道）"))
    }
}

/** 英文 locale：同一批键映射必须取 values-en 而非中文兜底。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class PlaybackTextsEnTest {
    private val texts = PlaybackTexts(ApplicationProvider.getApplicationContext())

    @Test
    fun `status and error resolve to english resources`() {
        assertEquals("Status: playing", texts.status(Player.STATE_READY, true))
        assertEquals("Status: unknown (999)", texts.status(999, false))

        val error = texts.error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, "NET", null)
        assertTrue(error.startsWith("Error: NET"))
        assertTrue(error.contains("Network connection failed or timed out"))
    }
}
