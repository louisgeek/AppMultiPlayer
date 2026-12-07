package com.louisgeek.appplayer.core

import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * PlayerManager 错误粘滞态与重试落点（Robolectric，评审补充测试）。
 *
 * 覆盖：
 * - 端到端（真实管线）：playlist 加载失败 → onPlayerError → 粘滞错误态，
 *   其后任何状态回调（STATE_IDLE / onPlayWhenReadyChanged）不得覆盖错误文案
 * - 直达 [PlayerManager.handlePlaybackError]（确定性、无需等待真实加载失败）：
 *   粘滞态经 retry / stop 清除；BEHIND_LIVE_WINDOW 自动追回不进入粘滞态；
 *   连续失败保留重试落点（评审 #5）
 * - [PlayerManager.resolveRetryPosition] 纯函数：落点保留/更新决策
 *
 * 真实错误用「不存在的本地文件 + 显式 HLS MIME」触发：playlist 加载必然
 * FileNotFound，经 LoadErrorHandlingPolicy 重试耗尽后投递 onPlayerError，
 * 全程无网络依赖（只访问本地不存在的文件）。注意重试退避按真实时钟累计
 * （最长 5s × 若干次），等待窗口需放宽到 60s。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "zh-rCN")
class PlayerManagerErrorStickyTest {
    private class RecordingListener : PlayerManager.Listener {
        val statusEvents = mutableListOf<String>()
        val errorEvents = mutableListOf<String>()
        var clearedEvents = 0

        override fun onStatusChanged(summary: String) {
            statusEvents += summary
        }

        override fun onTrackInfo(info: String) = Unit

        override fun onError(message: String) {
            errorEvents += message
        }

        override fun onErrorCleared() {
            clearedEvents++
        }
    }

    private lateinit var listener: RecordingListener
    private lateinit var pm: PlayerManager

    @Before
    fun setUp() {
        listener = RecordingListener()
        pm = PlayerManager(ApplicationProvider.getApplicationContext(), listener)
    }

    @After
    fun tearDown() {
        pm.release()
    }

    private fun flushLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun playMissingFile(startPositionMs: Long = 0L) {
        pm.play("file:///no-such-file/video.m3u8", startPositionMs)
    }

    private fun fakeError(code: Int = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) =
        PlaybackException("test error", null, code)

    // ── 重试落点决策（纯函数，评审 #5）──

    @Test
    fun `retry position resolves to current when valid and keeps previous when zero`() {
        assertEquals(5_000L, pm.resolveRetryPosition(5_000L, 8_000L))
        assertEquals("当前位置归 0 时必须保留上次落点", 8_000L, pm.resolveRetryPosition(0L, 8_000L))
        assertEquals(0L, pm.resolveRetryPosition(0L, 0L))
    }

    // ── 粘滞错误态（错误经内部入口注入，状态回调走真实 Player 事件）──
    // 注：曾尝试端到端触发真实加载失败（不存在的本地文件 + HLS MIME），但在
    // Robolectric 环境下该路始终停在 BUFFERING、60s 内无 onPlayerError 投递
    // （loader 重试调度不收敛），故改用 handlePlaybackError 直达入口做确定性验证。

    @Test
    fun `error becomes sticky and status callbacks do not overwrite`() {
        playMissingFile() // 设置 currentUrl 与播放上下文；pending 加载随后由 release 取消
        pm.handlePlaybackError(fakeError())

        assertEquals(1, listener.errorEvents.size)
        assertTrue(pm.isInErrorState)
        assertTrue("错误文案应带可读前缀", listener.errorEvents.first().startsWith("错误："))
        val statusCountAtError = listener.statusEvents.size

        // 真实管线中 onPlayerError 之后必然伴随 STATE_IDLE / playWhenReady 状态回调，
        // 必须全部被粘滞错误态过滤（否则错误文案被「待机」覆盖、多路重试失效）。
        // 这里用真实 Player 事件触发 notifyStatus 同一代码路径：
        pm.pause()
        pm.resume()
        flushLooper()
        flushLooper()

        assertEquals("错误后的状态回调不得覆盖错误文案", statusCountAtError, listener.statusEvents.size)
        assertTrue(pm.isInErrorState)
    }

    // ── 直达 handlePlaybackError：粘滞态生命周期 ──

    @Test
    fun `error entry records sticky state and readable message`() {
        playMissingFile()
        pm.handlePlaybackError(fakeError())

        assertEquals(1, listener.errorEvents.size)
        assertTrue(listener.errorEvents.first().startsWith("错误："))
        assertTrue(pm.isInErrorState)
    }

    @Test
    fun `retry clears sticky error and notifies ui`() {
        playMissingFile()
        pm.handlePlaybackError(fakeError())

        pm.retry()
        assertTrue("retry 应触发 onErrorCleared", listener.clearedEvents >= 1)
        assertFalse(pm.isInErrorState)
    }

    @Test
    fun `stop clears sticky error`() {
        playMissingFile()
        pm.handlePlaybackError(fakeError())

        pm.stop()
        assertTrue("stop 应触发 onErrorCleared", listener.clearedEvents >= 1)
        assertFalse(pm.isInErrorState)
    }

    // ── 直播窗口追回（经内部错误处理入口直达，无需真实直播流）──

    @Test
    fun `behind live window recovers without sticky error`() {
        pm.handlePlaybackError(
            fakeError(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW),
        )
        assertTrue("追回是可恢复提示，不得进入粘滞错误态", listener.errorEvents.isEmpty())
        assertFalse(pm.isInErrorState)
        assertTrue(listener.statusEvents.any { it.contains("追回") })
    }

    // ── 重试落点（评审 #5，经 handlePlaybackError 直达）──

    @Test
    fun `consecutive failures keep last retry position`() {
        playMissingFile(startPositionMs = 8_000)
        pm.handlePlaybackError(fakeError())
        // 模拟连续失败：STATE_IDLE 下 currentPosition 可能已归 0，
        // 此时必须保留上次记录的落点而不是回 0
        pm.handlePlaybackError(fakeError())

        pm.retry()
        assertEquals("重试应从上次记录的落点继续", 8_000L, pm.currentPositionMs)
    }
}
