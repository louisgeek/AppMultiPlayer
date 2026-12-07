package com.louisgeek.appplayer.core

import android.util.Log
import androidx.media3.common.util.UnstableApi

/**
 * 播放质量指标出口（监控闭环的单一接入点）。
 *
 * `PlayerManager` 在「起播就绪 / stop / release」时回调一次快照；
 * 生产项目实现本接口接 Crashlytics / Sentry / 自建埋点即可，无需触碰播放内核。
 * app 层默认装配 [LOG]（logcat 打点），替换点在 `Telemetry.metricsSink`。
 */
@UnstableApi
fun interface MetricsSink {
    fun onSnapshot(snapshot: PlaybackMetrics.Snapshot)

    companion object {
        /** 不上报：静默丢弃（生产默认关闭打点时使用） */
        val NONE: MetricsSink = MetricsSink { }

        /** logcat 打点：`adb logcat -s AppPlayerMetrics` 抓取（调试默认） */
        val LOG: MetricsSink =
            MetricsSink { snapshot ->
                Log.i(
                    "AppPlayerMetrics",
                    "startupMs=${snapshot.startupMs} rebuffer=${snapshot.rebufferCount} " +
                        "droppedFrames=${snapshot.droppedFrames} audioUnderruns=${snapshot.audioUnderruns} " +
                        "loadErrors=${snapshot.loadErrors} bytesLoaded=${snapshot.bytesLoaded} " +
                        "bandwidthBps=${snapshot.bandwidthEstimateBps}",
                )
            }
    }
}
