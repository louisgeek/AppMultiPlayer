package com.louisgeek.appplayer.core

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 错误映射中依赖 Android 运行时的部分（android.net.Uri / DataSpec 构造），
 * 放在 instrumented 测试里跑，与 JVM 单测互补。
 */
@RunWith(AndroidJUnit4::class)
class PlaybackErrorMappingTest {
    @Test
    fun badHttpStatusExtractsResponseCodeFromCauseChain() {
        val cause =
            HttpDataSource.InvalidResponseCodeException(
                404,
                "Not Found",
                null,
                mapOf<String, List<String>>(),
                DataSpec(Uri.parse("https://example.com/x.m3u8")),
                ByteArray(0),
            )
        // 再包一层，验证沿 cause 链向上查找
        val wrapped = RuntimeException(cause)

        val text =
            PlayerManager.errorDescription(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                "BAD_HTTP_STATUS",
                wrapped,
            )
        assertTrue(text.contains("HTTP 状态异常（404）"))
        assertTrue(text.contains("404 多为地址失效"))
    }

    @Test
    fun playbackExceptionOverloadDelegates() {
        val error = PlaybackException("boom", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        assertTrue(PlayerManager.errorDescription(error).contains("解码失败"))
    }
}
