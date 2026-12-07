package com.louisgeek.appmultiplayer

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appplayer.core.PlayerManager

/**
 * 单路播放状态的「记录-恢复」状态机（#17 生命周期，评审 Q-1 去重产物）。
 *
 * [SinglePlayerActivity] 与 [MultiPlayerActivity] 的单路兜底壳共用一份实现：
 * onStop 记录 URL/位置/意图 → onSaveInstanceState 落 Bundle → 进程重建后
 * [restoreFrom] 读回 → onStart [restoreInto] 按意图还原。
 *
 * 恢复语义（两入口原实现逐行等价）：
 * - 有 pendingRestore（进程被杀重建）时一步到位 play(url, pos, intent)，
 *   避免暂停态先播后停造成短促出声/抢焦点；
 * - 无 pendingRestore（瞬时离开前台）时仅同步播放意图，不重新装载。
 *
 * 仅承载状态，不持有播放器实例；全部方法仅限主线程调用（与生命周期回调一致）。
 */
@UnstableApi
class SinglePlaybackStateKeeper {
    /** 当前兜底状态只读快照（诊断/测试用；url 为 null 表示从未播放） */
    data class Snapshot(
        val url: String?,
        val positionMs: Long,
        val playWhenReady: Boolean,
        val pendingRestore: Boolean,
    )

    // ── 离开前台前的兜底状态 ──
    private var lastUrl: String? = null
    private var lastPositionMs: Long = 0L
    private var lastPlayWhenReady: Boolean = false
    private var wasPlaying = false
    private var pendingRestore = false

    private companion object {
        const val KEY_URL = "saved_url"
        const val KEY_POSITION_MS = "saved_position_ms"
        const val KEY_PLAY_WHEN_READY = "saved_play_when_ready"
    }

    /** 记录兜底状态（PlayerManager 在场） */
    fun recordFrom(manager: PlayerManager) {
        recordFrom(manager.currentUrl, manager.currentPositionMs, manager.playWhenReady)
    }

    /**
     * 记录兜底状态（三元组形式）：供 N=1 多路兜底使用——此时状态从 Player.currentMediaItem
     * 读取（PlayerManager 不暴露该读取路径），语义与 [recordFrom] 一致：
     * 播放意图总是更新；URL 缺失时跳过 URL 记录。
     */
    fun recordFrom(
        url: String?,
        positionMs: Long,
        playWhenReady: Boolean,
    ) {
        wasPlaying = playWhenReady
        if (url.isNullOrBlank()) return
        lastUrl = url
        lastPositionMs = positionMs
        lastPlayWhenReady = playWhenReady
    }

    /** onStart 恢复：有待恢复状态时一步到位 play，否则仅同步播放意图 */
    fun restoreInto(manager: PlayerManager) {
        val url = lastUrl
        if (pendingRestore && !url.isNullOrBlank()) {
            manager.play(url, lastPositionMs, lastPlayWhenReady)
            pendingRestore = false
            lastUrl = null
            lastPositionMs = 0L
            lastPlayWhenReady = false
        } else if (manager.currentUrl == null) {
            // 已装载媒体（后台续播/通知栏暂停）时以 Player 当前状态为准，
            // 不能用离开前台前的快照强行覆盖用户的暂停/播放选择
            manager.playWhenReady = wasPlaying
        }
    }

    /** onCreate 读回：进程被杀重建时置 pendingRestore，由 [restoreInto] 在 onStart 消费 */
    fun restoreFrom(state: Bundle?) {
        state ?: return
        lastUrl = state.getString(KEY_URL)
        if (lastUrl.isNullOrBlank()) return
        lastPositionMs = state.getLong(KEY_POSITION_MS, 0L)
        lastPlayWhenReady = state.getBoolean(KEY_PLAY_WHEN_READY, false)
        pendingRestore = true
    }

    /**
     * onSaveInstanceState 落盘：manager 在场优先读实时值，否则沿用已记录的兜底值
     * （覆盖「进程已杀、Activity 仅重建」与「仅 onSaveInstanceState 先行」两种时序）。
     * 无有效 URL 时不写键，恢复端据此跳过。
     */
    fun saveTo(
        outState: Bundle,
        manager: PlayerManager?,
    ) {
        val url = manager?.currentUrl ?: lastUrl
        if (url.isNullOrBlank()) return
        outState.putString(KEY_URL, url)
        outState.putLong(KEY_POSITION_MS, manager?.currentPositionMs ?: lastPositionMs)
        outState.putBoolean(KEY_PLAY_WHEN_READY, manager?.playWhenReady ?: lastPlayWhenReady)
    }

    /** 当前状态快照（测试/诊断用） */
    fun snapshot(): Snapshot = Snapshot(lastUrl, lastPositionMs, lastPlayWhenReady, pendingRestore)
}
