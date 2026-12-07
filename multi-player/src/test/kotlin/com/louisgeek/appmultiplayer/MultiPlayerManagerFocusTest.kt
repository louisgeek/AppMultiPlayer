package com.louisgeek.appmultiplayer

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.PlaybackConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * MultiPlayerManager 音频焦点恢复矩阵（Robolectric，评审补充测试）。
 *
 * 覆盖 #21 组合层焦点策略：
 * - 失焦（TRANSIENT / CAN_DUCK）：按路记录播放意图并暂停全部
 * - 复焦（GAIN）：按记录的意图逐路恢复，未失焦路不被误唤醒
 * - 永久失焦（LOSS）：暂停且清除意图，复焦不自动恢复
 * - 焦点被平台拒绝：demo 层策略——照常播放
 * - 构造期不回调 listener（评审 #3）
 * - release 后焦点事件被忽略
 *
 * 说明：测试直接调用 [MultiPlayerManager.onAudioFocusChange] 模拟焦点事件
 * （真实事件由 AudioManager 投递，无法在 JVM 测试中直接构造）；
 * 各路播放意图通过 `playerAt(i).play()/pause()` 置位——不触发 prepare，无网络行为。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MultiPlayerManagerFocusTest {
    /** 逐路事件记录器 */
    private class RecordingListener : MultiPlayerManager.Listener {
        val audioRouteEvents = mutableListOf<Int>()
        val errorEvents = mutableListOf<Pair<Int, String>>()
        val recoveredEvents = mutableListOf<Int>()

        override fun onCellStatus(
            index: Int,
            summary: String,
        ) = Unit

        override fun onCellError(
            index: Int,
            message: String,
        ) {
            errorEvents += index to message
        }

        override fun onAudioRouteChanged(index: Int) {
            audioRouteEvents += index
        }

        override fun onCellRecovered(index: Int) {
            recoveredEvents += index
        }
    }

    private lateinit var context: Context
    private lateinit var listener: RecordingListener
    private lateinit var multi: MultiPlayerManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        listener = RecordingListener()
        // 守卫矩阵环境无关：显式传路数上限，不依赖设备/Robolectric 的解码器探测结果
        multi = MultiPlayerManager(context, 3, listener, maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT)
    }

    @After
    fun tearDown() {
        multi.release()
    }

    /** 置位某路的播放意图（play/pause 只改 playWhenReady，不触发加载） */
    private fun setIntent(
        index: Int,
        playing: Boolean,
    ) {
        val player = multi.playerAt(index)
        if (playing) player.play() else player.pause()
    }

    private fun assertAllPlaying(playing: Boolean) {
        (0 until multi.count).forEach { i ->
            assertEquals("路${i + 1} 播放意图不符", playing, multi.playerAt(i).playWhenReady)
        }
    }

    // ── 构造期行为（评审 #3）──

    @Test
    fun `constructor applies route silently`() {
        assertEquals(0, multi.audioRoute)
        assertTrue("构造期不得回调 listener", listener.audioRouteEvents.isEmpty())
        assertEquals(1f, multi.playerAt(0).volume, 0f)
        assertEquals(0f, multi.playerAt(1).volume, 0f)
        assertEquals(0f, multi.playerAt(2).volume, 0f)
    }

    @Test
    fun `setAudioRoute notifies listener and switches audio`() {
        multi.setAudioRoute(1)
        assertEquals(listOf(1), listener.audioRouteEvents)
        assertEquals(0f, multi.playerAt(0).volume, 0f)
        assertEquals(1f, multi.playerAt(1).volume, 0f)
        assertEquals(0f, multi.playerAt(2).volume, 0f)
    }

    // ── 焦点恢复矩阵 ──

    @Test
    fun `transient loss records intents and pauses all then gain restores`() {
        setIntent(0, true)
        setIntent(1, false)
        setIntent(2, true)

        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertAllPlaying(playing = false)

        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(multi.playerAt(0).playWhenReady)
        assertFalse("原本暂停的路不得被误唤醒", multi.playerAt(1).playWhenReady)
        assertTrue(multi.playerAt(2).playWhenReady)
    }

    @Test
    fun `can duck behaves like transient loss`() {
        setIntent(1, true)

        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(multi.playerAt(1).playWhenReady)

        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(multi.playerAt(1).playWhenReady)
    }

    @Test
    fun `permanent loss does not auto resume on gain`() {
        setIntent(0, true)

        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(multi.playerAt(0).playWhenReady)

        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse("永久失焦后复焦不得自动恢复", multi.playerAt(0).playWhenReady)
    }

    @Test
    fun `gain without prior transient loss is a no op`() {
        // 从未失焦（全部暂停）收到 GAIN：无意图可恢复，保持静默
        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertAllPlaying(playing = false)
    }

    @Test
    fun `pauseAll abandons focus and gain does not auto resume`() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        multi.playAll()

        multi.pauseAll()
        assertAllPlaying(playing = false)
        assertNotNull(
            "pauseAll 必须释放组合层焦点，避免多路暂停期间继续占用 AUDIOFOCUS_GAIN",
            shadowOf(audioManager).getLastAbandonedAudioFocusRequest(),
        )

        // 焦点已释放，即使收到 GAIN 也不得把用户主动暂停的路唤醒
        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertAllPlaying(playing = false)
    }

    @Test
    fun `playAll requests focus again after pause`() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        multi.playAll()
        multi.pauseAll()

        multi.playAll()
        assertNotNull(
            "暂停后重新播放必须重新申请焦点",
            shadowOf(audioManager).getLastAudioFocusRequest(),
        )
        assertAllPlaying(playing = true)
    }

    @Test
    fun `focus request failure still plays per demo policy`() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        // playAll 只置播放意图，不触发 prepare（无媒体、无网络行为）
        multi.playAll()
        assertAllPlaying(playing = true)
    }

    @Test
    fun `focus events are ignored after release`() {
        setIntent(0, true)
        multi.release()

        // release 后的焦点回调不得崩溃，也不得触达已释放的 Player（#17 契约）
        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    }
}
