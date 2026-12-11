package com.louisgeek.appmultiplayer.reporting

import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appplayer.core.MetricsSink
import com.louisgeek.appplayer.core.PlaybackMetrics
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * HTTP 上报实现（监控闭环的真实出口，默认关闭）。
 *
 * 启用方式：打包时注入 BuildConfig 字段（`multi-player/build.gradle.kts` 中默认空串）——
 * `METRICS_ENDPOINT` / `CRASH_ENDPOINT` 任一非空即启用对应通道；两个都为空时
 * `Telemetry` 回落 logcat 实现，**不外发任何数据**。
 *
 * 可靠性契约：
 * - 全异步（OkHttp enqueue），绝不阻塞播放线程或崩溃处理链路；
 * - 失败静默（记 logcat 不重试），上报永远不能影响播放与崩溃兜底；
 * - payload 只含播放质量字段与崩溃信息，不含设备标识/位置等敏感数据。
 */
@UnstableApi
class HttpMetricsSink(
    endpoint: String,
    client: OkHttpClient = defaultClient(),
) : MetricsSink {
    private val endpointUrl = endpoint
    private val client = client
    private val json = "application/json; charset=utf-8".toMediaType()

    override fun onSnapshot(snapshot: PlaybackMetrics.Snapshot) {
        val body =
            JSONObject()
                .put("type", "playback_metrics")
                .put("startupMs", snapshot.startupMs)
                .put("rebufferCount", snapshot.rebufferCount)
                .put("droppedFrames", snapshot.droppedFrames)
                .put("audioUnderruns", snapshot.audioUnderruns)
                .put("loadErrors", snapshot.loadErrors)
                .put("bytesLoaded", snapshot.bytesLoaded)
                .put("bandwidthEstimateBps", snapshot.bandwidthEstimateBps)
                .toString()
        post(body)
    }

    private fun post(body: String) {
        // endpoint 由打包参数注入，非法 URL 会让 Builder.url() 同步抛 IllegalArgumentException：
        // 必须在上报层吞掉并记日志，绝不能沿 publishMetrics 冒泡打断播放主链路
        val request =
            runCatching {
                Request
                    .Builder()
                    .url(endpointUrl)
                    .post(body.toRequestBody(json))
                    .build()
            }.getOrElse {
                Log.w(TAG, "metrics endpoint invalid, skip post", it)
                return
            }
        client.newCall(request).enqueue(
            object : Callback {
                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    response.close()
                    if (!response.isSuccessful) {
                        Log.w(TAG, "metrics endpoint returned ${response.code}")
                    }
                }

                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    // 上报失败静默：logcat 可排查，不影响播放链路
                    Log.w(TAG, "metrics post failed", e)
                }
            },
        )
    }

    private companion object {
        const val TAG = "AppTelemetry"
    }
}

/** 崩溃上报的 HTTP 实现（同契约：异步、失败静默、payload 不含敏感数据） */
@UnstableApi
class HttpCrashReporter(
    endpoint: String,
    client: OkHttpClient = defaultClient(),
) : CrashReporter {
    private val endpointUrl = endpoint
    private val client = client
    private val json = "application/json; charset=utf-8".toMediaType()

    override fun onCrash(
        threadName: String,
        throwable: Throwable,
    ) {
        val body =
            JSONObject()
                .put("type", "crash")
                .put("thread", threadName)
                .put("exception", throwable.javaClass.name)
                .put("message", throwable.message ?: "")
                .put(
                    "stack",
                    throwable.stackTrace.joinToString("\n") { it.toString() }.take(MAX_STACK_CHARS),
                ).toString()
        // endpoint 非法时 Builder.url() 同步抛异常：崩溃路径上绝不能再抛（会掩盖原始崩溃堆栈）
        val request =
            runCatching {
                Request
                    .Builder()
                    .url(endpointUrl)
                    .post(body.toRequestBody(json))
                    .build()
            }.getOrElse {
                Log.w(TAG, "crash endpoint invalid, skip post", it)
                return
            }
        // 崩溃发生在主线程：Android StrictMode 禁止主线程网络（NetworkOnMainThreadException），
        // 故 HTTP 放独立线程执行，主线程限时 join 等待——上报尽力而为，不拖住系统崩溃流程
        val worker =
            Thread {
                runCatching {
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) Log.w(TAG, "crash endpoint returned ${response.code}")
                    }
                }.onFailure { Log.w(TAG, "crash post failed", it) }
            }
        worker.start()
        try {
            worker.join(CRASH_POST_JOIN_MS)
        } catch (e: InterruptedException) {
            // join 被中断（如进程收尾）：恢复中断标志后继续走原 handler，不卡死崩溃流程
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        const val TAG = "AppTelemetry"

        /** 崩溃同步上报的总预算：进程即将退出，不能拖住系统崩溃对话框 */
        const val MAX_STACK_CHARS = 16_000

        /** 崩溃上报线程的等待上限（ms） */
        const val CRASH_POST_JOIN_MS = 3_000L
    }
}

/**
 * 上报专用短超时客户端：metrics 异步不阻塞、crash 同步但总预算 3s，
 * 保证上报永远不会拖住播放链路或系统崩溃流程。
 */
private fun defaultClient(): OkHttpClient =
    OkHttpClient
        .Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .writeTimeout(2, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()
