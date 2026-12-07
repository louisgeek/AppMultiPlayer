package com.louisgeek.appmultiplayer

import androidx.lifecycle.ViewModel
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appplayer.core.PlaybackMetrics
import com.louisgeek.appplayer.core.PlayerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 单路播放 UI 状态（ViewModel 层）。
 *
 * 只承载「可展示状态」，不持有 View / Activity；PlayerManager 仍是唯一播放内核。
 * 相比把回调直接写进 Activity：
 * - 旋转/重建（未走 configChanges 的路径）时状态不丢；
 * - 错误/状态/轨道三路事件合并为一个不可变 StateFlow，UI 只做一次渲染；
 * - 监听器在 onCleared 注销，避免 ViewModel 反向持有已销毁的 View 层级。
 */
@UnstableApi
class SinglePlayerViewModel : ViewModel() {
    data class UiState(
        val status: String? = null,
        val trackInfo: String? = null,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var manager: PlayerManager? = null

    private val listener =
        object : PlayerManager.Listener {
            override fun onStatusChanged(summary: String) {
                _state.update { it.copy(status = summary, error = null) }
            }

            override fun onTrackInfo(info: String) {
                _state.update { it.copy(trackInfo = info) }
            }

            override fun onError(message: String) {
                _state.update { it.copy(error = message) }
            }

            override fun onErrorCleared() {
                // 三路清空 = 让 UI 回到 idle 文案（Activity 侧据此调用 onErrorCleared）
                _state.update { UiState() }
            }

            override fun onMetrics(snapshot: PlaybackMetrics.Snapshot) {
                // 指标默认只落 logcat；需要上报时在此接 SDK（保持 ViewModel 无第三方依赖）
            }
        }

    /** 绑定播放器（Activity 重建时先 detach 旧实例，避免重复回调） */
    fun attach(manager: PlayerManager) {
        if (this.manager === manager) return
        detach()
        this.manager = manager
        manager.addListener(listener)
    }

    fun detach() {
        manager?.removeListener(listener)
        manager = null
    }

    override fun onCleared() {
        detach()
        super.onCleared()
    }
}
