package com.louisgeek.appmultiplayer

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * FlowLayout 流式换行行为测试（Robolectric）。
 *
 * Robolectric 默认 density = 1.0（1dp == 1px），全部尺寸用固定 px 保证确定性。
 * 覆盖：
 * - 宽度足够时单行排布
 * - 超宽时贪心换行，行间距参与测量高度
 * - 子 View margin 参与换行占位计算
 * - 单个子 View 宽于容器时独占一行、不空行
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class FlowLayoutTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 固定尺寸的子 View（LayoutParams 为精确值，measure 后 measuredWidth/Height 即该值） */
    private fun fixedChild(
        widthPx: Int,
        heightPx: Int,
        leftMargin: Int = 0,
    ): View =
        View(context).apply {
            layoutParams =
                FlowLayout.LayoutParams(widthPx, heightPx).apply {
                    this.leftMargin = leftMargin
                }
        }

    /** 构建 + 测量 + 布局一个 FlowLayout，返回供断言 */
    private fun laidOutFlow(
        containerWidth: Int,
        hSpacing: Int,
        vSpacing: Int,
        children: List<View>,
    ): FlowLayout =
        FlowLayout(context).apply {
            horizontalSpacing = hSpacing
            verticalSpacing = vSpacing
            children.forEach { addView(it) }
            measure(
                View.MeasureSpec.makeMeasureSpec(containerWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            layout(0, 0, measuredWidth, measuredHeight)
        }

    @Test
    fun `fits on one row when width allows`() {
        // 3 × 100 + 2 × 10 = 320，恰好装进 320 宽容器
        val flow =
            laidOutFlow(
                320,
                hSpacing = 10,
                vSpacing = 10,
                children =
                    listOf(
                        fixedChild(100, 40),
                        fixedChild(100, 40),
                        fixedChild(100, 40),
                    ),
            )
        (0 until flow.childCount).forEach { i ->
            assertEquals(0, flow.getChildAt(i).top)
        }
        assertEquals(40, flow.measuredHeight)
    }

    @Test
    fun `wraps to next row when exceeding width`() {
        // 310 宽装不下第 3 个（220 + 10 + 100 > 310）→ 换行
        val flow =
            laidOutFlow(
                310,
                hSpacing = 10,
                vSpacing = 10,
                children =
                    listOf(
                        fixedChild(100, 40),
                        fixedChild(100, 40),
                        fixedChild(100, 40),
                    ),
            )
        val third = flow.getChildAt(2)
        assertEquals(0, third.left)
        // 第二行 y = 行高 40 + 行间距 10
        assertEquals(50, third.top)
        // 测量高度 = 40 + 10 + 40
        assertEquals(90, flow.measuredHeight)
    }

    @Test
    fun `child margins participate in wrapping`() {
        // 子 View 左 margin 10：占位宽 110，115 容器只装得下一个 → 换行（行间距 0）
        val flow =
            laidOutFlow(
                115,
                hSpacing = 0,
                vSpacing = 0,
                children =
                    listOf(
                        fixedChild(100, 40, leftMargin = 10),
                        fixedChild(100, 40, leftMargin = 10),
                    ),
            )
        val second = flow.getChildAt(1)
        assertEquals(10, second.left)
        assertEquals(40, second.top)
        assertEquals(80, flow.measuredHeight)
    }

    @Test
    fun `rtl lays first child at the right edge`() {
        val first = fixedChild(100, 40)
        val second = fixedChild(100, 40)
        val flow =
            FlowLayout(context).apply {
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                horizontalSpacing = 0
                verticalSpacing = 0
                addView(first)
                addView(second)
                measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                layout(0, 0, measuredWidth, measuredHeight)
            }
        assertEquals("RTL 下首个成员贴右边界", 320, first.right)
        assertEquals(220, first.left)
        assertEquals(220, second.right)
        assertEquals(120, second.left)
        assertEquals(40, flow.measuredHeight)
    }

    @Test
    fun `spacing changes request a new layout`() {
        val flow =
            laidOutFlow(
                320,
                hSpacing = 0,
                vSpacing = 0,
                children =
                    listOf(
                        fixedChild(100, 40),
                    ),
            )
        assertFalse("布局完成后不应残留 layout 请求", flow.isLayoutRequested)
        flow.horizontalSpacing = 12
        assertTrue("horizontalSpacing 变更必须触发 requestLayout", flow.isLayoutRequested)
    }

    @Test
    fun `oversized child occupies its own row without empty rows`() {
        // 首个子 View 宽于容器：独占一行且不产生空行，后续子 View 顶到第二行
        val flow =
            laidOutFlow(
                320,
                hSpacing = 10,
                vSpacing = 5,
                children =
                    listOf(
                        fixedChild(400, 40),
                        fixedChild(100, 40),
                    ),
            )
        assertEquals(0, flow.getChildAt(0).left)
        assertEquals(0, flow.getChildAt(0).top)
        assertEquals(0, flow.getChildAt(1).left)
        assertEquals(45, flow.getChildAt(1).top) // 40 + 5
        assertEquals(85, flow.measuredHeight)
    }
}
