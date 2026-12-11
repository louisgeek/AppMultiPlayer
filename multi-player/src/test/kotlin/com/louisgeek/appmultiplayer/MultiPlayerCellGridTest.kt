package com.louisgeek.appmultiplayer

import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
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
 * 多路格子 UI 守卫（Robolectric）：两列网格装配、点击语义（正常态切音源 /
 * 错误态重试，靠 isError 回调区分）、错误文案不被正常状态覆盖、release 解绑。
 *
 * 此前 MultiPlayerCellGrid（203 行）在测试中零引用：本类用真实
 * [MultiPlayerManager] 的 Player 绑定格子，断言委托给回调的 (index, isError)。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MultiPlayerCellGridTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val container = LinearLayout(context)
    private val clicks = mutableListOf<Pair<Int, Boolean>>()
    private lateinit var manager: MultiPlayerManager
    private lateinit var grid: MultiPlayerCellGrid

    @Before
    fun setUp() {
        val listener =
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
        manager = MultiPlayerManager(context, 3, listener, maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT)
        grid = MultiPlayerCellGrid(context, container) { index, isError -> clicks += index to isError }
        grid.bind(manager)
    }

    @After
    fun tearDown() {
        grid.release()
        manager.release()
    }

    /** 第 index 路格子视图：container -> 行 -> 格（两列网格） */
    private fun cellAt(index: Int): LinearLayout {
        val row = container.getChildAt(index / 2) as ViewGroup
        return row.getChildAt(index % 2) as LinearLayout
    }

    @Test
    fun `bind builds two-column grid for three lanes`() {
        assertEquals("3 路应为 2 行", 2, container.childCount)
        assertEquals(2, (container.getChildAt(0) as ViewGroup).childCount)
        assertEquals(1, (container.getChildAt(1) as ViewGroup).childCount)
        assertFalse(grid.isErrorAt(0))
        assertFalse(grid.isErrorAt(2))
    }

    @Test
    fun `normal click reports not-error and error click reports error`() {
        cellAt(1).performClick()
        assertEquals(listOf(1 to false), clicks)

        grid.renderError(1, "boom", audioRoute = 0)
        assertTrue(grid.isErrorAt(1))
        cellAt(1).performClick()
        assertEquals(listOf(1 to false, 1 to true), clicks)

        // 恢复后点击回到正常语义
        grid.renderRecovered(1, audioRoute = 0)
        assertFalse(grid.isErrorAt(1))
        cellAt(1).performClick()
        assertEquals(1 to false, clicks.last())
    }

    @Test
    fun `status render does not overwrite error flag`() {
        grid.renderError(0, "boom", audioRoute = 0)
        grid.renderStatus(0, "播放中")
        assertTrue("错误态下正常状态文案不得清错误标记", grid.isErrorAt(0))

        grid.clearErrorFlag(0)
        assertFalse(grid.isErrorAt(0))
        // 越界路号不得抛异常（状态回调与格子数漂移时的兜底）
        grid.renderError(99, "boom", audioRoute = 0)
        grid.renderStatus(99, "播放中")
        grid.updateChrome(99, audioRoute = 0)
    }

    @Test
    fun `release clears container and error flags`() {
        grid.renderError(2, "boom", audioRoute = 0)
        grid.release()
        assertEquals(0, container.childCount)
        assertFalse(grid.isAnyError)
    }
}
