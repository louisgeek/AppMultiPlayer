package com.louisgeek.appmultiplayer

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * SinglePlayerActivity 生命周期状态恢复的端到端守卫（Robolectric，评审 5.3 缺口补充）。
 *
 * 覆盖「播放 → onSaveInstanceState 落 Bundle → destroy → create(bundle) → onStart 恢复」
 * 全链路：URL 恢复 + 播放意图一步到位（暂停态不再先播后停）。
 *
 * 实现说明：
 * - 用 [Robolectric.buildActivity] 显式控制生命周期：saveInstanceState → destroy →
 *   **setup(bundle)**（等价真机 recreate 的「旧实例 onDestroy 先于新实例 onCreate」）。
 *   无参 setup() 等价 create(null)，bundle 会丢失——必须用带 Bundle 的 setup 重载。
 * - try/finally 确保两个实例都 destroy：Activity destroy → PlaybackSession.release，
 *   否则 media3 的进程级 session 唯一性 map（默认 ID 为空串）会残留并让后续用例连环失败。
 *
 * 本文件同时是评审 Q-1（生命周期样板去重）的特征化测试：重构前后行为必须一致。
 * 测试流用本地不存在文件（与 PlayerManagerErrorStickyTest 同模式），全程无网络依赖；
 * 加载失败的重试退避在 destroy/release 后中断，无需等待。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SinglePlayerLifecycleRestoreTest {
    private val fileUrl = "file:///no-such-lifecycle-test/video.m3u8"

    /** destroy 幂等：已 destroy 的实例跳过，避免 finally 与显式 destroy 重复回调 */
    private fun destroyIfAlive(controller: ActivityController<*>) {
        if (!controller.get().isDestroyed) controller.destroy()
    }

    @Test
    fun `url and paused intent survive save-destroy-recreate via bundle restore`() {
        val controller = Robolectric.buildActivity(SinglePlayerActivity::class.java)
        var rebuilt: ActivityController<SinglePlayerActivity>? = null
        try {
            val activity = controller.setup().get()

            // 经 UI 驱动播放（EditText 填 URL + 点播放），不触达 private 的 playerManager
            activity.findViewById<EditText>(R.id.input_url).setText(fileUrl)
            activity.findViewById<View>(R.id.btn_play).performClick()

            val playing = activity.findViewById<PlayerView>(R.id.player_view).player
            assertEquals(
                fileUrl,
                playing
                    ?.currentMediaItem
                    ?.localConfiguration
                    ?.uri
                    ?.toString(),
            )
            assertTrue("起播后应为播放意图", playing?.playWhenReady == true)

            // 暂停后走 recreate 语义：save → destroy（旧实例释放播放器与会话）
            playing?.pause()
            val bundle = Bundle()
            controller.saveInstanceState(bundle)
            controller.destroy()

            // create(bundle) → start → resume：pendingRestore 一步到位恢复，不先播后停
            rebuilt = Robolectric.buildActivity(SinglePlayerActivity::class.java, Intent())
            val restoredActivity = rebuilt.setup(bundle).get()
            val restored = restoredActivity.findViewById<PlayerView>(R.id.player_view).player
            assertEquals(
                "重建后必须恢复原 URL",
                fileUrl,
                restored
                    ?.currentMediaItem
                    ?.localConfiguration
                    ?.uri
                    ?.toString(),
            )
            assertFalse("重建后必须恢复暂停意图（pendingRestore 一步到位）", restored?.playWhenReady ?: true)
        } finally {
            rebuilt?.let { destroyIfAlive(it) }
            destroyIfAlive(controller)
        }
    }

    @Test
    fun `recreate without playback does not autoplay`() {
        val controller = Robolectric.buildActivity(SinglePlayerActivity::class.java)
        var rebuilt: ActivityController<SinglePlayerActivity>? = null
        try {
            controller.setup()
            val bundle = Bundle()
            controller.saveInstanceState(bundle)
            controller.destroy()

            rebuilt = Robolectric.buildActivity(SinglePlayerActivity::class.java, Intent())
            val restoredActivity = rebuilt.setup(bundle).get()
            val restored = restoredActivity.findViewById<PlayerView>(R.id.player_view).player
            assertNull("未播放过则重建后不得自动装载媒体", restored?.currentMediaItem)
            assertFalse("无播放意图时恢复为暂停态", restored?.playWhenReady ?: true)
        } finally {
            rebuilt?.let { destroyIfAlive(it) }
            destroyIfAlive(controller)
        }
    }
}
