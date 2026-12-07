package com.louisgeek.appmultiplayer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * 单路前台播放服务：MediaSession + 系统媒体通知 + 后台续播。
 *
 * 职责边界（刻意收窄）：
 * - 只持有一个 `MediaSession`，绑定 [PlaybackHolder] 中的单路 Player；
 * - 不创建播放器、不写播放逻辑——播放仍由 `PlayerManager` 唯一实现；
 * - 多路（N>=2）不进入本服务：一个 MediaSession 只能绑一个 Player，与组合层单焦点/
 *   单音源模型冲突，多路仍由 Activity 持有并在 onStop 释放。
 *
 * 前台化由 `MediaSessionService` 自动完成：播放开始 → startForeground + 通知；
 * 暂停/停止后按 Media3 默认策略收起。`onTaskRemoved` 仅在"没有播放意图"时停服务，
 * 避免用户划掉任务卡片就把正在播的音频掐断。
 */
@UnstableApi
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val manager = PlaybackHolder.getOrCreate(this)
        val sessionActivity =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, SinglePlayerActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val session =
            MediaSession
                .Builder(this, manager.player)
                .setSessionActivity(sessionActivity)
                .build()
        // 主动注册到 Service：本工程 Activity 直接持有 PlayerManager、不建 MediaController，
        // 若只等 onBind 注册，MediaSessionService 不会感知到会话，也就不会进前台/发通知。
        addSession(session)
        mediaSession = session
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        // 没有播放意图/没有媒体：任务卡片被划掉就停服务；正在播则保留后台音频
        if (shouldStopOnTaskRemoved(player != null, player?.playWhenReady == true, player?.mediaItemCount ?: 0)) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // 先释放会话，再释放 Player（session → player），与现有生命周期契约一致
        mediaSession?.release()
        mediaSession = null
        PlaybackHolder.release()
        super.onDestroy()
    }

    companion object {
        /**
         * onTaskRemoved 停服决策（纯函数，可单测）：
         * 无会话 / 无播放意图 / 无媒体项 → 停；正在播（含暂停但保留媒体）→ 留。
         */
        internal fun shouldStopOnTaskRemoved(
            hasSession: Boolean,
            playWhenReady: Boolean,
            mediaItemCount: Int,
        ): Boolean = !hasSession || !playWhenReady || mediaItemCount == 0

        /** 从 Activity 启动（前台进程内调用；播放开始后由 Media3 提升为前台服务） */
        fun start(context: Context) {
            context.startService(Intent(context, PlaybackService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }
}
