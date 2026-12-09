package com.louisgeek.appplayer.core

import android.app.PendingIntent
import android.content.Context
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession

/**
 * MediaSession 薄封装（#11~#13 音频链路的系统侧入口，Media3 官方推荐）。
 *
 * 单路形态（app-single / app-multi 的 N=1）挂接：
 * - 耳机 / 蓝牙 AVRCP 的 play / pause / seek 派发经 session 默认 callback 直达 Player；
 * - Android 13+ 锁屏与通知栏媒体控件卡按会话渲染，系统媒体路由可见会话。
 * 多路形态（N>=2）不挂接：MediaSession 只能绑定一个 Player 且构建后不可换绑，
 * 与「组合层统一焦点 + 单一音源路由（点击画面切音源）」的模型冲突。
 *
 * 完整后台播放（MediaSessionService + 前台服务通知）由 multi-player 的 `PlaybackService` 承接；
 * 本封装保留为「无 Service 场景的系统媒体会话入口」（如 N=1 多路音源路挂在 Activity 内），
 * 播放内核无需改动。
 *
 * 生命周期：与挂接的 Player 同生共死——必须先 [release] 会话，再释放 Player。
 */
@UnstableApi
class PlaybackSession(
    context: Context,
    player: Player,
    /** 点击系统媒体控件/锁屏卡片时回到的页面；null 表示不指定 */
    sessionActivity: PendingIntent? = null,
) {
    private val session: MediaSession =
        MediaSession
            .Builder(context, player)
            .apply { sessionActivity?.let { setSessionActivity(it) } }
            .build()

    /** 释放会话（MediaSession.release 幂等），须在 Player.release 之前调用 */
    fun release() {
        session.release()
    }
}
