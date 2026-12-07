package com.louisgeek.appmultiplayer

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup

/**
 * 流式换行容器（Flow Layout）：子 View 从左到右排列，一行放不下自动换到下一行。
 *
 * 用途：预置测试流按钮扩到 7 个后，原「单行 HorizontalScrollView」需要横向滚动才能
 * 看到全部按钮；改为流式换行后全部按钮在 2-3 行内可见，无滚动成本。
 *
 * 实现说明（刻意保持最小实现，不加第三方 FlexboxLayout 依赖）：
 * - 行内相邻子 View 间距 [horizontalSpacing]（默认 8dp），行与行间距 [verticalSpacing]（默认 4dp）
 * - 子 View 自身 margin 参与占位与换行计算（LayoutParams 基于 MarginLayoutParams）
 * - onMeasure / onLayout 共用 [distributeRows] 行分配逻辑，保证测量结果与摆放位置一致；
 *   onLayout 时子 View 已由 onMeasure 完成测量，直接复用 measuredWidth/Height
 * - 单个子 View 宽于容器可用宽度时独占一行（不裁剪、不缩放，与平台规则一致）
 */
class FlowLayout
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : ViewGroup(context, attrs, defStyleAttr) {
        /** 行内相邻子 View 间距（px），默认 8dp */
        var horizontalSpacing: Int = dp(8)
            set(value) {
                require(value >= 0) { "horizontalSpacing 不能为负" }
                if (field != value) {
                    field = value
                    requestLayout()
                }
            }

        /** 行与行之间的间距（px），默认 4dp */
        var verticalSpacing: Int = dp(4)
            set(value) {
                require(value >= 0) { "verticalSpacing 不能为负" }
                if (field != value) {
                    field = value
                    requestLayout()
                }
            }

        private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

        /** 单个成员的占位信息：下标 + 含左右 margin 的宽 + 含上下 margin 的高 */
        private data class Placed(
            val index: Int,
            val width: Int,
            val height: Int,
        )

        /** 一行的分配结果：成员列表 + 行高（成员高的最大值） */
        private class Row {
            val members = mutableListOf<Placed>()
            var height: Int = 0
        }

        /**
         * 行分配：给定可用内容宽度，按「放不下即换行」的贪心策略返回行列表。
         * 首个成员无论多宽都放入当前行，避免产生空行。
         */
        private fun distributeRows(contentWidth: Int): List<Row> {
            val rows = mutableListOf<Row>()
            var current = Row()
            var rowWidth = 0

            for (index in 0 until childCount) {
                val child = getChildAt(index)
                val lp = child.layoutParams as MarginLayoutParams
                val width = child.measuredWidth + lp.leftMargin + lp.rightMargin
                val height = child.measuredHeight + lp.topMargin + lp.bottomMargin

                // 行内已有成员且当前成员放不下 → 换行（首个成员不触发，保证不空行）
                if (current.members.isNotEmpty() &&
                    rowWidth + horizontalSpacing + width > contentWidth
                ) {
                    rows += current
                    current = Row()
                    rowWidth = 0
                }

                current.members += Placed(index, width, height)
                current.height = maxOf(current.height, height)
                rowWidth += if (current.members.size == 1) width else horizontalSpacing + width
            }
            if (current.members.isNotEmpty()) rows += current
            return rows
        }

        override fun onMeasure(
            widthMeasureSpec: Int,
            heightMeasureSpec: Int,
        ) {
            val specWidth = MeasureSpec.getSize(widthMeasureSpec)
            // UNSPECIFIED（父容器不给宽度约束，如 wrap_content 外层）时视为不限宽 → 单行
            val contentWidth =
                if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    Int.MAX_VALUE
                } else {
                    specWidth - paddingLeft - paddingRight
                }

            for (index in 0 until childCount) {
                measureChildWithMargins(
                    getChildAt(index),
                    widthMeasureSpec,
                    0,
                    heightMeasureSpec,
                    0,
                )
            }

            val rows = distributeRows(contentWidth)
            val widestRow =
                rows.maxOfOrNull { row ->
                    row.members.sumOf { it.width } + horizontalSpacing * (row.members.size - 1)
                } ?: 0
            val desiredWidth = paddingLeft + paddingRight + widestRow
            val rowHeights = rows.sumOf { it.height } + verticalSpacing * (rows.size - 1).coerceAtLeast(0)
            val desiredHeight = paddingTop + paddingBottom + rowHeights

            setMeasuredDimension(
                resolveSizeAndState(desiredWidth, widthMeasureSpec, 0),
                resolveSizeAndState(desiredHeight, heightMeasureSpec, 0),
            )
        }

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            val contentWidth = measuredWidth - paddingLeft - paddingRight
            val rows = distributeRows(contentWidth)
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL

            var y = paddingTop
            for (row in rows) {
                // RTL 时从右边界向左排，首个成员仍在行首（右侧），与阅读方向一致
                var x = if (rtl) measuredWidth - paddingRight else paddingLeft
                for (placed in row.members) {
                    val child = getChildAt(placed.index)
                    val lp = child.layoutParams as MarginLayoutParams
                    val childTop = y + lp.topMargin
                    if (rtl) {
                        val childRight = x - lp.rightMargin
                        val childLeft = childRight - child.measuredWidth
                        child.layout(
                            childLeft,
                            childTop,
                            childRight,
                            childTop + child.measuredHeight,
                        )
                        x -= placed.width + horizontalSpacing
                    } else {
                        val childLeft = x + lp.leftMargin
                        child.layout(
                            childLeft,
                            childTop,
                            childLeft + child.measuredWidth,
                            childTop + child.measuredHeight,
                        )
                        x += placed.width + horizontalSpacing
                    }
                }
                y += row.height + verticalSpacing
            }
        }

        override fun generateDefaultLayoutParams(): LayoutParams =
            // 注意：不能用 LayoutParams.WRAP_CONTENT —— 嵌套类名会遮蔽继承常量导致 Unresolved
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams = LayoutParams(context, attrs)

        override fun generateLayoutParams(p: ViewGroup.LayoutParams): LayoutParams = LayoutParams(p)

        override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LayoutParams

        /** 子 View 参数：基于 MarginLayoutParams，margin 参与换行占位计算 */
        class LayoutParams : MarginLayoutParams {
            constructor(width: Int, height: Int) : super(width, height)
            constructor(source: ViewGroup.LayoutParams) : super(source)

            /** attrs 为平台类型（可空）：与 [generateLayoutParams] 的可空签名对齐，避免重载解析失败 */
            constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
        }
    }
