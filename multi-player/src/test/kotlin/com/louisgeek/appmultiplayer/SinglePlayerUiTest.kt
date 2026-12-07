package com.louisgeek.appmultiplayer

import android.content.Context
import android.widget.TextView
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 单路 UI 胶水守卫：状态 / 轨道 / 错误 / 错误清除四个回调行为一致，
 * 且 keepScreenOn 只跟随「真正在播」。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SinglePlayerUiTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private inner class Fixture(
        playing: () -> Boolean,
    ) {
        val status = TextView(context)
        val info = TextView(context)
        val playerView = PlayerView(context)
        val ui = SinglePlayerUi(status, info, playerView, idleText = "待机", isPlaying = playing)
    }

    @Test
    fun `status and track info update views`() {
        var playing = true
        val f = Fixture { playing }

        f.ui.onStatusChanged("状态：播放中")
        assertEquals("状态：播放中", f.status.text.toString())
        assertTrue(f.playerView.keepScreenOn)

        playing = false
        f.ui.onStatusChanged("状态：已就绪（暂停）")
        assertFalse(f.playerView.keepScreenOn)

        f.ui.onTrackInfo("视频 1920x1080 avc1 2000kbps")
        assertEquals("视频 1920x1080 avc1 2000kbps", f.info.text.toString())
    }

    @Test
    fun `error clears screen on and restores idle text`() {
        val f = Fixture { true }

        f.ui.onError("错误：TIMEOUT")
        assertEquals("错误：TIMEOUT", f.status.text.toString())
        assertFalse("错误态必须关掉常亮", f.playerView.keepScreenOn)

        f.ui.onErrorCleared()
        assertEquals("待机", f.status.text.toString())
        assertTrue("恢复后按当前播放态重新常亮", f.playerView.keepScreenOn)
    }
}
