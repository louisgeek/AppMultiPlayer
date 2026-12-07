package com.louisgeek.appmultiplayer

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/**
 * 多路画面格子 UI（#20 多路渲染）。
 *
 * 从 [MultiPlayerActivity] 抽出的纯 UI 组件：只负责格子视图的构建、逐路状态/错误
 * 渲染、音源高亮与无障碍描述；不持有播放器业务状态，点击行为通过 [onClick] 回调
 * 交给 Activity（错误态重试 / 正常态切音源的决策在组合层）。
 *
 * 生命周期契约：`release` 必须先解绑全部 PlayerView，再由外部释放 Player
 * （session → player 的释放顺序在 Activity/MultiPlayerManager 侧保证）。
 */
@UnstableApi
internal class
MultiPlayerCellGrid(
    private val context: Context,
    private val container: LinearLayout,
    /** 点击格子回调：isError 表示该格当前处于错误态（Activity 据此决定 retry 或切音源） */
    private val onClick: (index: Int, isError: Boolean) -> Unit,
) {
    /** 格子根布局（音源高亮 / 错误底色 / 无障碍描述） */
    private val cellViews = mutableListOf<LinearLayout>()

    /** 逐路状态文案 */
    private val statusViews = mutableListOf<TextView>()

    /** 逐路 PlayerView：release 前必须先解绑 */
    private val playerViews = mutableListOf<PlayerView>()

    /** 逐路错误标记：错误态点击触发重试而非切音源 */
    private val errorFlags = mutableListOf<Boolean>()

    val isAnyError: Boolean get() = errorFlags.any { it }

    fun isErrorAt(index: Int): Boolean = errorFlags.getOrElse(index) { false }

    /**
     * 按两列网格构建 N 个格子，并把 [manager] 的各路 Player 绑到对应 PlayerView。
     * 重复调用前必须先 [release]。
     */
    fun bind(manager: MultiPlayerManager) {
        container.removeAllViews()
        cellViews.clear()
        statusViews.clear()
        playerViews.clear()
        errorFlags.clear()

        val rows = (manager.count + 1) / 2
        for (row in 0 until rows) {
            val rowLayout =
                LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 2) {
                val index = row * 2 + col
                if (index >= manager.count) break

                val cell =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams =
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                        setBackgroundColor(ContextCompat.getColor(context, R.color.multi_cell_bg))
                        isFocusable = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        contentDescription = context.getString(R.string.multi_cell_desc_fmt, index + 1)
                        setOnClickListener {
                            onClick(index, errorFlags.getOrElse(index) { false })
                        }
                    }

                val pv =
                    PlayerView(context).apply {
                        useController = false
                        layoutParams =
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                dp(130),
                            )
                    }
                pv.player = manager.playerAt(index)
                playerViews.add(pv)

                val tv =
                    TextView(context).apply {
                        textSize = 11f
                        setPadding(dp(4), dp(2), dp(4), dp(2))
                        setTextColor(ContextCompat.getColor(context, R.color.multi_cell_text))
                        layoutParams =
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                    }

                cell.addView(pv)
                cell.addView(tv)
                rowLayout.addView(cell)
                cellViews.add(cell)
                statusViews.add(tv)
                errorFlags.add(false)
            }
            container.addView(rowLayout)
        }
    }

    /** 解绑全部 PlayerView 并清空视图与状态（不释放 Player） */
    fun release() {
        playerViews.forEach { it.player = null }
        playerViews.clear()
        container.removeAllViews()
        container.keepScreenOn = false
        cellViews.clear()
        statusViews.clear()
        errorFlags.clear()
    }

    /** 清除某路错误标记 */
    fun clearErrorFlag(index: Int) {
        if (index in errorFlags.indices) errorFlags[index] = false
    }

    /** 正常状态文案渲染（错误态下由调用方决定是否覆盖） */
    fun renderStatus(
        index: Int,
        summary: String,
    ) {
        if (isErrorAt(index)) return
        statusViews.getOrNull(index)?.let { tv ->
            tv.text = context.getString(R.string.multi_cell_status_fmt, index + 1, summary)
            tv.setTextColor(ContextCompat.getColor(context, R.color.multi_cell_text))
        }
    }

    /** 错误文案渲染 + 置错误标记（audioRoute 用于同步底色与无障碍描述） */
    fun renderError(
        index: Int,
        message: String,
        audioRoute: Int,
    ) {
        if (index in errorFlags.indices) errorFlags[index] = true
        statusViews.getOrNull(index)?.let { tv ->
            tv.text = context.getString(R.string.multi_cell_error_fmt, index + 1, message)
            tv.setTextColor(ContextCompat.getColor(context, R.color.multi_cell_text))
        }
        updateChrome(index, audioRoute)
    }

    /** 恢复态渲染：清错误标记、复位文字颜色（audioRoute 用于同步底色与无障碍描述） */
    fun renderRecovered(
        index: Int,
        audioRoute: Int,
    ) {
        clearErrorFlag(index)
        statusViews.getOrNull(index)?.let { tv ->
            tv.setTextColor(ContextCompat.getColor(context, R.color.multi_cell_text))
        }
        updateChrome(index, audioRoute)
    }

    /** 音源路高亮 / 错误路底色 + 无障碍描述：状态不只靠文字表达 */
    fun updateChrome(
        index: Int,
        audioRoute: Int,
    ) {
        val cell = cellViews.getOrNull(index) ?: return
        val isError = errorFlags.getOrElse(index) { false }
        val isAudio = audioRoute == index
        val background =
            when {
                isError -> R.color.multi_cell_error_bg
                isAudio -> R.color.multi_cell_active_bg
                else -> R.color.multi_cell_bg
            }
        cell.setBackgroundColor(ContextCompat.getColor(context, background))
        cell.contentDescription =
            when {
                isError -> context.getString(R.string.multi_cell_desc_error_fmt, index + 1)
                isAudio -> context.getString(R.string.multi_cell_desc_audio_fmt, index + 1)
                else -> context.getString(R.string.multi_cell_desc_fmt, index + 1)
            }
    }

    /** 全部格子刷新高亮 */
    fun updateAllChrome(audioRoute: Int) {
        cellViews.indices.forEach { updateChrome(it, audioRoute) }
    }

    /** 播放中保持屏幕常亮 */
    fun setKeepScreenOn(on: Boolean) {
        container.keepScreenOn = on
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
