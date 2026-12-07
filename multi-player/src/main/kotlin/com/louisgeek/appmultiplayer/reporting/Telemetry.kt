package com.louisgeek.appmultiplayer.reporting

import android.content.Context
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appplayer.core.MetricsSink
import com.louisgeek.appmultiplayer.BuildConfig
import com.louisgeek.appmultiplayer.CrashLogger

/**
 * 崩溃上报出口：本地落盘之外的上报通道。
 *
 * 生产替换点：实现 [CrashReporter]（转发 Crashlytics / Sentry / 自建接口），
 * 在 `App.onCreate` 注入 [Telemetry.install]，无需改动崩溃捕获链路。
 */
fun interface CrashReporter {
    fun onCrash(
        threadName: String,
        throwable: Throwable,
    )
}

/** 默认实现：仅 logcat 打点（`adb logcat -s AppCrash` 可见） */
object LogCrashReporter : CrashReporter {
    override fun onCrash(
        threadName: String,
        throwable: Throwable,
    ) {
        Log.e("AppCrash", "reporter: uncaught exception on $threadName", throwable)
    }
}

/**
 * 监控装配中心：进程内唯一的 metrics sink 与 crash reporter 挂接点。
 *
 * - `install` 由 `App.onCreate` 调用一次；
 * - `metricsSink` 由 `PlaybackHolder` 构造 PlayerManager 时注入，
 *   PlayerManager 在 READY / stop / release 时回调快照。
 */
object Telemetry {
    /**
     * 指标出口：METRICS_ENDPOINT 非空 → HTTP 上报；否则 logcat 打点（默认，不外发数据）。
     * 进程内单例语义不变；`PlaybackHolder` 构造 PlayerManager 时注入本值。
     */
    @UnstableApi
    val metricsSink: MetricsSink = metricsSinkFor(BuildConfig.METRICS_ENDPOINT)

    @UnstableApi
    fun install(
        context: Context,
        crashReporter: CrashReporter = defaultCrashReporter(),
    ) {
        CrashLogger.install(context, crashReporter)
    }

    /** CRASH_ENDPOINT 非空 → HTTP 崩溃上报；否则仅 logcat（默认，不外发数据） */
    @UnstableApi
    private fun defaultCrashReporter(): CrashReporter = crashReporterFor(BuildConfig.CRASH_ENDPOINT)
}

/** endpoint 选择逻辑（可测）：非空 → HTTP 实现；空 → logcat 兜底，不外发数据 */
@UnstableApi
internal fun metricsSinkFor(endpoint: String): MetricsSink = if (endpoint.isNotBlank()) HttpMetricsSink(endpoint) else MetricsSink.LOG

@UnstableApi
internal fun crashReporterFor(endpoint: String): CrashReporter =
    if (endpoint.isNotBlank()) HttpCrashReporter(endpoint) else LogCrashReporter
