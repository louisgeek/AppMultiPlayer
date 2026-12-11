package com.louisgeek.appmultiplayer

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.PlaybackConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * adb 直达参数解析守卫：scenario_check.py 与手工验收都依赖
 * `--ei count / --esa urls`（多路）与 `--es url`（单路）直达，
 * 解析口径收敛在 [MultiPlayerActivity.parseDirectLaunch] /
 * [SinglePlayerActivity.parseDirectUrl] 两处共用函数，onCreate/onNewIntent 同源调用。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DirectLaunchIntentTest {
    @Test
    fun `multi direct launch without extras means no direct launch`() {
        val (count, urls) = MultiPlayerActivity.parseDirectLaunch(Intent())
        assertEquals(0, count)
        assertNull(urls)
    }

    @Test
    fun `multi direct launch trims urls and drops blanks`() {
        val intent =
            Intent()
                .putExtra("count", 2)
                .putExtra("urls", arrayOf(" https://a.example/x.m3u8 ", "", "https://b.example/y.m3u8"))
        val (count, urls) = MultiPlayerActivity.parseDirectLaunch(intent)
        assertEquals(2, count)
        assertEquals(listOf("https://a.example/x.m3u8", "https://b.example/y.m3u8"), urls)
    }

    @Test
    fun `multi direct launch clamps count into engineering range`() {
        assertEquals(
            PlaybackConfig.MAX_STREAM_COUNT,
            MultiPlayerActivity.parseDirectLaunch(Intent().putExtra("count", 99)).first,
        )
        assertEquals(0, MultiPlayerActivity.parseDirectLaunch(Intent().putExtra("count", -3)).first)
    }

    @Test
    fun `single direct url is trimmed and blank becomes null`() {
        assertEquals(
            "https://a.example/x.m3u8",
            SinglePlayerActivity.parseDirectUrl(Intent().putExtra("url", " https://a.example/x.m3u8 ")),
        )
        assertNull(SinglePlayerActivity.parseDirectUrl(Intent().putExtra("url", "  ")))
        assertNull(SinglePlayerActivity.parseDirectUrl(Intent()))
    }
}
