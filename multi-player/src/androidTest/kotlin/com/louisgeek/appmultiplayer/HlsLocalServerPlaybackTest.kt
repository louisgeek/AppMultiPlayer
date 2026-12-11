package com.louisgeek.appmultiplayer

import android.content.Context
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.louisgeek.appplayer.core.PlaybackConfig
import com.louisgeek.appplayer.core.PlayerManager
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 本地 HLS 端到端守卫（真机/模拟器，无外网依赖）：
 * MockWebServer 在设备本机回放一份单分片 VOD playlist + TS 分片 fixture
 * （assets/hls/fileSequence0.ts，源自 Apple BipBop 测试流的真实分片），
 * 验证真实链路：OkHttp 拉流 → HLS playlist 解析 → TS demux → 解码就绪（READY），
 * 以及多路（N=2）同源并发起播。指标断言走 PlayerManager.metrics 的 startupMs
 * （与 scenario_check.py 的 READY 口径一致）。
 *
 * 此前真实播放在自动化里是空白：单测全是合成事件，仪器测试只有本地 WAV。
 * 本类不拉起 Activity（避开 MIUI 跨 UID 启动限制），直接驱动内核。
 */
@RunWith(AndroidJUnit4::class)
class HlsLocalServerPlaybackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private var playerManager: PlayerManager? = null
    private var multiManager: MultiPlayerManager? = null

    @Before
    fun setUp() {
        val segmentBytes = loadSegmentFixture()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path ?: return MockResponse().setResponseCode(404)
                    return when {
                        path.substringBefore('?').endsWith(".m3u8") ->
                            MockResponse()
                                .setResponseCode(200)
                                .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                                .setBody(PLAYLIST)
                        path.substringBefore('?').endsWith(".ts") ->
                            MockResponse()
                                .setResponseCode(200)
                                .setHeader("Content-Type", "video/mp2t")
                                .setBody(okio.Buffer().write(segmentBytes.clone()))
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
        server.start()
    }

    @After
    fun tearDown() {
        onMain { multiManager?.release() }
        onMain { playerManager?.release() }
        multiManager = null
        playerManager = null
        server.shutdown()
    }

    private fun loadSegmentFixture(): ByteArray {
        val testContext = InstrumentationRegistry.getInstrumentation().context
        return testContext.assets.open("hls/fileSequence0.ts").use { it.readBytes() }
    }

    private fun playlistUrl(): String = server.url("/prog_index.m3u8").toString()

    @Test
    fun singleLaneReachesReadyThroughLocalHlsServer() {
        val statuses = mutableListOf<String>()
        val listener =
            object : PlayerManager.Listener {
                override fun onStatusChanged(summary: String) {
                    statuses += summary
                }

                override fun onTrackInfo(info: String) = Unit

                override fun onError(message: String) {
                    statuses += "ERROR:$message"
                }
            }
        // URL 在测试线程预计算：MockWebServer.url() 内部做 DNS 反查，进主线程会撞 StrictMode
        val url = playlistUrl()
        onMain { playerManager = PlayerManager(context, listener) }
        onMain { playerManager?.play(url) }

        awaitCondition("单路 READY 超时（40s）") {
            onMainGet { playerManager?.player?.playbackState } == Player.STATE_READY
        }
        val snapshot = playerManager?.metricsSnapshot()
        assertTrue(
            "READY 后 startupMs 必须已记录（实际 ${snapshot?.startupMs}）",
            (snapshot?.startupMs ?: -1L) >= 0L,
        )
        assertTrue("不应进入错误态：$statuses", statuses.none { it.startsWith("ERROR:") })
    }

    @Test
    fun twoLanesReachReadyConcurrentlyThroughLocalHlsServer() {
        val errors = mutableListOf<String>()
        val listener =
            object : MultiPlayerManager.Listener {
                override fun onCellStatus(
                    index: Int,
                    summary: String,
                ) = Unit

                override fun onCellError(
                    index: Int,
                    message: String,
                ) {
                    errors += "lane=$index $message"
                }

                override fun onAudioRouteChanged(index: Int) = Unit

                override fun onCellRecovered(index: Int) = Unit
            }
        val url = playlistUrl()
        onMain {
            multiManager =
                MultiPlayerManager(context, 2, listener, maxStreamsOverride = PlaybackConfig.MAX_STREAM_COUNT)
                    .also { it.startAll(listOf(url, url)) }
        }

        awaitCondition("双路同源 READY 超时（40s）") {
            onMainGet {
                multiManager?.let { m -> (0 until m.count).all { m.playerAt(it).playbackState == Player.STATE_READY } }
                    ?: false
            }
        }
        assertTrue("双路同源不应报错：$errors", errors.isEmpty())
    }

    private fun awaitCondition(
        description: String,
        condition: () -> Boolean,
    ) {
        val deadlineMs = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadlineMs) {
            if (condition()) return
            Thread.sleep(POLL_MS)
        }
        fail(description)
    }

    private fun onMain(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private fun <T> onMainGet(block: () -> T): T {
        var result: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private companion object {
        const val TIMEOUT_MS = 40_000L
        const val POLL_MS = 200L
        const val PLAYLIST =
            "#EXTM3U\n" +
                "#EXT-X-VERSION:3\n" +
                "#EXT-X-TARGETDURATION:10\n" +
                "#EXT-X-MEDIA-SEQUENCE:0\n" +
                "#EXT-X-PLAYLIST-TYPE:VOD\n" +
                "#EXTINF:9.977,\n" +
                "fileSequence0.ts\n" +
                "#EXT-X-ENDLIST\n"
    }
}
