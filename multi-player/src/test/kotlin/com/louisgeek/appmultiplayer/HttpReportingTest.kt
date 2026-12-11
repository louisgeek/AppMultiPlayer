package com.louisgeek.appmultiplayer.reporting

import com.louisgeek.appplayer.core.PlaybackMetrics
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * HTTP 上报守卫（Robolectric + MockWebServer）：
 * - 指标/崩溃 payload 结构正确且不含敏感字段；
 * - 服务端 5xx / 连接失败时静默（不抛异常，不阻塞调用方）；
 * - endpoint 为空时 Telemetry 回落 logcat（不发 HTTP）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HttpReportingTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun snapshot() =
        PlaybackMetrics.Snapshot(
            startupMs = 812L,
            rebufferCount = 2,
            droppedFrames = 5,
            audioUnderruns = 1,
            loadErrors = 0,
            bytesLoaded = 1024L,
            bandwidthEstimateBps = 4_000_000L,
        )

    @Test
    fun `metrics sink posts json payload with quality fields only`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val sink = HttpMetricsSink(server.url("/metrics").toString())

        sink.onSnapshot(snapshot())
        // enqueue 异步：等待请求落地（必须带超时，无参 takeRequest 会永久阻塞）
        val recorded =
            server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
                ?: throw AssertionError("请求未发出")

        val json = org.json.JSONObject(recorded.body.readUtf8())
        assertEquals("playback_metrics", json.getString("type"))
        assertEquals(812L, json.getLong("startupMs"))
        assertEquals(2, json.getInt("rebufferCount"))
        assertEquals(4_000_000L, json.getLong("bandwidthEstimateBps"))
        // payload 不含设备标识等敏感字段
        assertTrue(!json.has("deviceId") && !json.has("imei") && !json.has("location"))
    }

    @Test
    fun `metrics sink swallows server errors and connection failures`() {
        // 5xx：静默不抛
        server.enqueue(MockResponse().setResponseCode(500))
        val sink = HttpMetricsSink(server.url("/metrics").toString())
        sink.onSnapshot(snapshot())
        server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)

        // 连接失败：静默不抛（端口关闭的裸 URL）
        val deadSink = HttpMetricsSink("http://127.0.0.1:1/metrics")
        deadSink.onSnapshot(snapshot())
    }

    @Test
    fun `crash reporter posts exception info with bounded stack`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val reporter = HttpCrashReporter(server.url("/crash").toString())
        val boom = IllegalStateException("boom-boom")

        reporter.onCrash("worker-7", boom)

        val recorded = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS) ?: throw AssertionError("请求未发出")
        val json = org.json.JSONObject(recorded.body.readUtf8())
        assertEquals("crash", json.getString("type"))
        assertEquals("worker-7", json.getString("thread"))
        assertEquals("java.lang.IllegalStateException", json.getString("exception"))
        assertEquals("boom-boom", json.getString("message"))
        assertTrue(json.getString("stack").contains("HttpReportingTest"))
    }

    @Test
    fun `invalid endpoint is swallowed instead of crashing playback or crash path`() {
        // 打包参数写错（如缺 scheme）时 Builder.url() 同步抛 IllegalArgumentException，
        // 上报层契约：记日志后静默跳过，调用方（publishMetrics / 未捕获异常处理链）绝不能被打断
        HttpMetricsSink("not-a-valid-url").onSnapshot(snapshot())
        HttpCrashReporter("://bad").onCrash("main", IllegalStateException("boom"))
    }

    @Test
    fun `telemetry falls back to log sink when endpoint blank`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val sink = metricsSinkFor(endpoint = "")
        // 空 endpoint 返回 log 实现：不向 server 发请求
        assertTrue(sink !is HttpMetricsSink)
        sink.onSnapshot(snapshot())
        assertNull(server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))
    }
}
