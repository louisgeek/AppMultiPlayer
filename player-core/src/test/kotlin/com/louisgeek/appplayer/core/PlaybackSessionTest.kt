package com.louisgeek.appplayer.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * PlaybackSession 薄封装的行为锁定（Robolectric，评审 5.3 缺口补充）。
 *
 * PlaybackSession 是 MediaSession 的最小委托，本测试锁定三条契约：
 * - sessionActivity 为 null 时不指定也构建成功（参数可选）；
 * - release 幂等：MediaSession.release 幂等，转发两次不抛；
 * - 「先 session 后 player」的生命周期顺序（Activity onDestroy 同序）不抛异常。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PlaybackSessionTest {
    private class RecordingListener : PlayerManager.Listener {
        override fun onStatusChanged(summary: String) = Unit

        override fun onTrackInfo(info: String) = Unit

        override fun onError(message: String) = Unit
    }

    private lateinit var context: Context
    private lateinit var pm: PlayerManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        pm = PlayerManager(context, RecordingListener())
    }

    @After
    fun tearDown() {
        pm.release()
    }

    @Test
    fun `builds with null sessionActivity and releases idempotently`() {
        val session = PlaybackSession(context, pm.player, sessionActivity = null)
        session.release()
        session.release()
    }

    @Test
    fun `release session before player follows lifecycle contract`() {
        val session = PlaybackSession(context, pm.player)
        // 契约顺序：先释放会话，再释放 Player（三入口 onDestroy / releaseMulti 同序）
        session.release()
        pm.release()
        pm.release()
    }
}
