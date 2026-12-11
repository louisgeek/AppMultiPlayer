package com.louisgeek.appmultiplayer

import android.content.Context
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appmultiplayer.reporting.Telemetry
import com.louisgeek.appplayer.core.PlayerManager

/**
 * 进程级单路播放宿主（app-scoped player）。
 *
 * 为什么需要它：
 * - `MediaSessionService` 必须在 Activity 退到后台后仍然持有同一个 Player，否则无法续播、
 *   无法维持前台服务通知，也无法响应耳机/蓝牙媒体键；
 * - 单路 Activity 重建（进程内）应复用同一个 Player，避免"重建即黑屏重播"。
 *
 * 与 Media3 `MediaController` 的关系：
 * - 本工程是单进程 demo，Activity 与 Service 同进程，直接共享 `PlayerManager` 可以保持
 *   现有同步 API 与 89 例单测口径；跨进程/外部控制场景应改用 `MediaController`。
 * - Service 只负责 `MediaSession` + 前台通知，播放状态仍由 `PlayerManager` 唯一持有。
 *
 * 生命周期：Service `onDestroy` 负责最终 `release`；Activity 只在"未在播放且即将销毁"时
 * 触发释放，避免把后台播放中的实例误杀。
 */
@UnstableApi
object PlaybackHolder {
    private var manager: PlayerManager? = null

    /** 获取或创建单路播放器（首个调用方提供 Context；之后复用） */
    @MainThread
    fun getOrCreate(context: Context): PlayerManager =
        manager
            ?: PlayerManager(
                context.applicationContext,
                NoopListener,
                metricsSink = Telemetry.metricsSink,
            ).also { manager = it }

    /** 当前实例（可能为 null；诊断/测试用） */
    @MainThread
    fun currentOrNull(): PlayerManager? = manager

    /** 是否真正在播放（用于 Activity 销毁时判断能否安全释放） */
    @MainThread
    fun isPlaying(): Boolean = manager?.isPlaying == true

    /** 释放播放器（Service 销毁 / 测试收尾） */
    @MainThread
    fun release() {
        manager?.release()
        manager = null
    }

    /** 宿主默认监听器：Service 不消费 UI 事件，Activity 通过 addListener 挂接自己的 UI */
    private object NoopListener : PlayerManager.Listener {
        override fun onStatusChanged(summary: String) = Unit

        override fun onTrackInfo(info: String) = Unit

        override fun onError(message: String) = Unit
    }
}
