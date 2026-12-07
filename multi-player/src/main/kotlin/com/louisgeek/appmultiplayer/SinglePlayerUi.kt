package com.louisgeek.appmultiplayer

import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.louisgeek.appplayer.core.PlayerManager

/**
 * 单路 UI 胶水：把 [PlayerManager.Listener] 的四个回调收敛到一处。
 *
 * [SinglePlayerActivity] 与 [MultiPlayerActivity] 的单路兜底共用同一实现，
 * 避免「三入口共用壳基类」只覆盖布局、却让状态/轨道/错误回调各写一份的分叉。
 * 所有回调由 PlayerManager 在主线程投递。
 */
@UnstableApi
class SinglePlayerUi(
    private val statusText: TextView,
    private val infoText: TextView,
    private val playerView: PlayerView,
    private val idleText: String,
    private val isPlaying: () -> Boolean,
) : PlayerManager.Listener {
    /** 正常状态色（取自布局），错误时临时切红，恢复/换状态时切回 */
    private val normalColor = statusText.currentTextColor
    private val errorColor = ContextCompat.getColor(statusText.context, R.color.status_error)

    override fun onStatusChanged(summary: String) {
        statusText.setTextColor(normalColor)
        statusText.text = summary
        playerView.keepScreenOn = isPlaying()
    }

    override fun onTrackInfo(info: String) {
        infoText.text = info
    }

    override fun onError(message: String) {
        statusText.setTextColor(errorColor)
        statusText.text = message
        playerView.keepScreenOn = false
    }

    override fun onErrorCleared() {
        statusText.setTextColor(normalColor)
        statusText.text = idleText
        playerView.keepScreenOn = isPlaying()
    }
}
