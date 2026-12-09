package com.louisgeek.appmultiplayer

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.PlaybackConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * N=1 与 AppPlayer 单路的等价性守卫（Robolectric）。
 *
 * 目标：MultiPlayerManager(count=1) 不得残留任何"多路损耗"——
 * 单路场景必须与 AppPlayer（ExoPlayer 自管焦点）走同一条代码路径：
 * - 缓冲水位：bufferForStreamCount(1) 逐字段等于 SINGLE_STREAM_BUFFER
 *   （由 [PlaybackConfigTest] 守卫，此处不重复）
 * - 焦点归属：N=1 交回 ExoPlayer 自管，组合层完全不碰焦点（不申请、不放弃、不响应事件）
 * - 焦点事件：组合层 onAudioFocusChange 为 no-op，不暂停任何路——
 *   CAN_DUCK 场景由 ExoPlayer 内置 duck（压低音量继续播），而非多路的统一暂停
 * - 轨道详情：N=1 直通 [MultiPlayerManager.Listener.onCellTrackInfo]
 * - 音源路由：N=1 退化无副作用
 *
 * 说明：无法用 ShadowAudioManager 区分"组合层申请"与"ExoPlayer 自管申请"（同一 shadow 记录），
 * 焦点归属以白盒断言 [MultiPlayerManager.focusOwnedByComposition] 锁定；
 * 组合层行为以焦点事件 no-op + 播放意图不受影响做黑盒验证。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SingleStreamEquivalenceTest {
    /** 逐路事件记录器（含轨道详情直通记录） */
    private class RecordingListener : MultiPlayerManager.Listener {
        val trackInfoEvents = mutableListOf<Pair<Int, String>>()

        override fun onCellStatus(
            index: Int,
            summary: String,
        ) = Unit

        override fun onCellError(
            index: Int,
            message: String,
        ) = Unit

        override fun onAudioRouteChanged(index: Int) = Unit

        override fun onCellRecovered(index: Int) = Unit

        override fun onCellTrackInfo(
            index: Int,
            info: String,
        ) {
            trackInfoEvents += index to info
        }
    }

    private lateinit var context: Context
    private lateinit var listener: RecordingListener
    private lateinit var single: MultiPlayerManager
    private lateinit var multi: MultiPlayerManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        listener = RecordingListener()
        // 守卫矩阵环境无关：显式传路数上限，不依赖设备/Robolectric 的解码器探测结果
        single = MultiPlayerManager(context, 1, listener, maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT)
        multi = MultiPlayerManager(context, 3, listener, maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT)
    }

    @After
    fun tearDown() {
        single.release()
        multi.release()
    }

    // ── 焦点归属分支 ──

    @Test
    fun `count one hands focus back to exoplayer`() {
        assertFalse(
            "N=1 时焦点必须交回 ExoPlayer 自管（handleAudioFocus=true），组合层不得持有焦点",
            single.focusOwnedByComposition,
        )
    }

    @Test
    fun `count two and above keep composition owned focus`() {
        assertTrue(
            "N>=2 时组合层必须统一持有焦点（N 个 Player 互抢会互相 LOSS 打断）",
            multi.focusOwnedByComposition,
        )
    }

    // ── 焦点事件：N=1 时组合层 no-op ──

    @Test
    fun `focus change events are no op for count one`() {
        val player = single.playerAt(0)
        player.play()

        // 焦点事件由 ExoPlayer 内置 AudioFocusManager 处理，组合层不得再暂停任何路
        single.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue("N=1 短暂失焦不得由组合层暂停（应为 ExoPlayer 内置 duck 语义）", player.playWhenReady)

        single.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertTrue("N=1 永久失焦不得由组合层暂停", player.playWhenReady)
    }

    @Test
    fun `count one stops do not depend on focus intents`() {
        // N=1 时 stopAll 走到组合层 abandonAudioFocus 是 no-op，不依赖 resumeIntents 状态；
        // Media3 stop() 语义保留 playWhenReady（N>=2 行为一致），此处锁定 N=1 无偏差
        single.playAll()
        single.stopAll()
        assertTrue("Media3 stop() 保留播放意图，N=1 与 N>=2、AppPlayer 语义一致", single.playerAt(0).playWhenReady)
    }

    // ── 对照组：N>=2 焦点矩阵保持原语义 ──

    @Test
    fun `count three duck still pauses all via composition layer`() {
        val player = multi.playerAt(1)
        player.play()

        // 多路对照：同样的 CAN_DUCK 事件，组合层统一暂停（与 N=1 的 duck 继续播形成对照）
        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse("N>=2 CAN_DUCK 由组合层统一暂停", player.playWhenReady)

        multi.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue("N>=2 复焦按意图恢复", player.playWhenReady)
    }

    // ── 轨道详情直通契约 ──

    @Test
    fun `track info callback has backward compatible default`() {
        // 默认空实现向后兼容：既有 Listener 实现类不实现 onCellTrackInfo 也能编译运行
        val plainListener =
            object : MultiPlayerManager.Listener {
                override fun onCellStatus(
                    index: Int,
                    summary: String,
                ) = Unit

                override fun onCellError(
                    index: Int,
                    message: String,
                ) = Unit

                override fun onAudioRouteChanged(index: Int) = Unit

                override fun onCellRecovered(index: Int) = Unit
            }
        // 真正验证向后兼容：未覆写的默认方法可安全调用、不抛异常。
        plainListener.onCellTrackInfo(0, "probe")
        // RecordingListener 实现了 onCellTrackInfo，可接收直通事件（真实触发依赖播放管线，
        // 由 androidTest 的 SmokeTest 在真机覆盖）
        assertTrue(listener.trackInfoEvents.isEmpty())
    }

    // ── 路由与生命周期：N=1 退化无副作用 ──

    @Test
    fun `audio route degenerates safely for count one`() {
        assertEquals("N=1 只有第 0 路", 1, single.count)
        assertEquals(0, single.audioRoute)
        assertEquals(1f, single.playerAt(0).volume, 0f)
        single.setAudioRoute(0)
        assertEquals(0, single.audioRoute)
    }

    @Test
    fun `release remains idempotent for count one`() {
        single.playAll()
        single.release()
        assertTrue(single.isReleased)
        single.release()
        assertTrue(single.isReleased)
    }
}
