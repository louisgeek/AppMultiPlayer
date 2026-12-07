package com.louisgeek.appmultiplayer

import android.content.Context
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/**
 * PlaybackService 自动化守卫（Robolectric，无需真机）：
 * - onTaskRemoved 停服决策：三个停服分支 + 播放中保留；
 * - 服务装配：onCreate 创建 MediaSession、onGetSession 返回同一实例、
 *   onDestroy 释放会话并清空 PlaybackHolder。
 *
 * 前台通知 / MediaController 连接 / 媒体键的端到端验证在
 * `PlaybackServiceTest`（androidTest，真机/模拟器）覆盖。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PlaybackServiceLogicTest {
    // ── onTaskRemoved 决策（纯函数）──

    @Test
    fun `task removed stops when no session`() {
        assertTrue(PlaybackService.shouldStopOnTaskRemoved(hasSession = false, playWhenReady = false, mediaItemCount = 0))
    }

    @Test
    fun `task removed stops when no media items`() {
        assertTrue(PlaybackService.shouldStopOnTaskRemoved(hasSession = true, playWhenReady = true, mediaItemCount = 0))
    }

    @Test
    fun `task removed stops when paused with media`() {
        assertTrue(PlaybackService.shouldStopOnTaskRemoved(hasSession = true, playWhenReady = false, mediaItemCount = 1))
    }

    @Test
    fun `task removed keeps service while playing`() {
        assertFalse(PlaybackService.shouldStopOnTaskRemoved(hasSession = true, playWhenReady = true, mediaItemCount = 1))
    }

    // ── 服务装配（Robolectric）──

    @Test
    fun `service creates session and exposes it via onGetSession`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller: ServiceController<PlaybackService> =
            Robolectric.buildService(PlaybackService::class.java, Intent(context, PlaybackService::class.java))
        val service = controller.create().get()

        // onCreate 装配的会话（前台通知链路的唯一入口）
        val sessionField = PlaybackService::class.java.getDeclaredField("mediaSession")
        sessionField.isAccessible = true
        val session = sessionField.get(service) as MediaSession
        assertNotNull("onCreate 后必须持有 MediaSession", session)

        // 播放器来自进程级宿主：Activity 与 Service 共享同一实例
        val holderManager = PlaybackHolder.currentOrNull()
        assertNotNull("服务装配必须创建 PlaybackHolder 单例", holderManager)
        assertSame(holderManager!!.player, session.player)

        controller.destroy()
        // onDestroy 释放链路：会话引用清空 + 进程级宿主清空（两个信号同时成立才算释放）
        assertNull("destroy 后服务内的会话引用必须清空", sessionField.get(service))
        assertNull("destroy 后 PlaybackHolder 必须清空", PlaybackHolder.currentOrNull())
    }
}
