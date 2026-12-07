package com.louisgeek.appmultiplayer

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.PlayerManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * SinglePlaybackStateKeeper 的行为锁定（Robolectric，评审 Q-1 重构配套）。
 *
 * Keeper 承载两入口共用的「记录-恢复」状态机，覆盖原实现的关键语义：
 * - recordFrom：URL 缺失时跳过 URL 记录，但播放意图（wasPlaying）仍更新；
 * - restoreInto：pendingRestore 时一步到位 play 并消费 pending；无 pending 仅同步意图；
 * - saveTo / restoreFrom：Bundle 往返；manager 无 URL 时回退已记录值；
 * - 无有效 URL 时 saveTo 不写键，restoreFrom 不置 pending。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SinglePlaybackStateKeeperTest {
    private class RecordingListener : PlayerManager.Listener {
        override fun onStatusChanged(summary: String) = Unit

        override fun onTrackInfo(info: String) = Unit

        override fun onError(message: String) = Unit
    }

    private val url = "https://example.com/lifecycle.m3u8"

    private lateinit var context: Context
    private lateinit var pm: PlayerManager
    private lateinit var keeper: SinglePlaybackStateKeeper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        pm = PlayerManager(context, RecordingListener())
        keeper = SinglePlaybackStateKeeper()
    }

    @After
    fun tearDown() {
        pm.release()
    }

    @Test
    fun `recordFrom captures url position and intent`() {
        keeper.recordFrom(url, 1234L, true)
        val snapshot = keeper.snapshot()
        assertEquals(url, snapshot.url)
        assertEquals(1234L, snapshot.positionMs)
        assertTrue(snapshot.playWhenReady)
        assertFalse(snapshot.pendingRestore)
    }

    @Test
    fun `recordFrom with blank url keeps previous url but updates intent`() {
        keeper.recordFrom(url, 1234L, true)
        keeper.recordFrom(null, 999L, false)

        val snapshot = keeper.snapshot()
        assertEquals("URL 缺失时不得覆盖已记录的 URL", url, snapshot.url)
        assertEquals("URL 缺失时不得覆盖已记录的位置", 1234L, snapshot.positionMs)
        assertEquals("URL 缺失时 lastPlayWhenReady 保持不变", true, snapshot.playWhenReady)
    }

    @Test
    fun `restoreFrom then restoreInto replays recorded state and consumes pending`() {
        keeper.recordFrom(url, 1234L, false)
        val bundle = Bundle()
        keeper.saveTo(bundle, manager = null)

        val fresh = SinglePlaybackStateKeeper()
        fresh.restoreFrom(bundle)
        assertTrue(fresh.snapshot().pendingRestore)

        fresh.restoreInto(pm)
        assertEquals("一步到位恢复原 URL（不再先播后停）", url, pm.currentUrl)
        assertFalse("按记录的意图恢复", pm.playWhenReady)
        assertFalse("恢复后 pending 必须被消费", fresh.snapshot().pendingRestore)
        assertNull("恢复后兜底 URL 清空", fresh.snapshot().url)
    }

    @Test
    fun `restoreInto without pending only syncs play intent`() {
        keeper.recordFrom(url, 1234L, true)
        keeper.restoreInto(pm)

        assertNull("无 pendingRestore 不得重新装载媒体", pm.currentUrl)
        assertTrue("仅同步播放意图", pm.playWhenReady)
    }

    @Test
    fun `saveTo with no recorded url writes nothing and restore does not arm pending`() {
        val bundle = Bundle()
        keeper.saveTo(bundle, manager = pm) // pm 无媒体、keeper 无记录

        keeper.restoreFrom(bundle)
        assertFalse("无有效 URL 不得置 pendingRestore", keeper.snapshot().pendingRestore)
        keeper.restoreInto(pm)
        assertFalse("恢复为暂停态", pm.playWhenReady)
    }

    @Test
    fun `saveTo with present manager prefers live values even when url falls back`() {
        keeper.recordFrom(url, 1234L, true)
        val bundle = Bundle()
        keeper.saveTo(bundle, manager = pm)
        // pm 未装载：URL 回退已记录值；position/intent 读 manager 实时值（0/false）——
        // 与原两处 Activity 内联实现完全一致（manager?.currentPositionMs ?: lastPositionMs）

        val fresh = SinglePlaybackStateKeeper()
        fresh.restoreFrom(bundle)
        assertEquals(url, fresh.snapshot().url)
        assertEquals("manager 在场时 position 读实时值（未装载为 0）", 0L, fresh.snapshot().positionMs)
        assertFalse("manager 在场时 intent 读实时值（未播放为 false）", fresh.snapshot().playWhenReady)
        assertTrue(fresh.snapshot().pendingRestore)
    }

    @Test
    fun `saveTo with null manager falls back to recorded state entirely`() {
        keeper.recordFrom(url, 1234L, true)
        val bundle = Bundle()
        keeper.saveTo(bundle, manager = null)

        val fresh = SinglePlaybackStateKeeper()
        fresh.restoreFrom(bundle)
        assertEquals(url, fresh.snapshot().url)
        assertEquals(1234L, fresh.snapshot().positionMs)
        assertTrue(fresh.snapshot().playWhenReady)
        assertTrue(fresh.snapshot().pendingRestore)
    }
}
