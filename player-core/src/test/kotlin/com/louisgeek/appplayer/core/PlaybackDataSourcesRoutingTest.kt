package com.louisgeek.appplayer.core

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * 数据源路由守卫（Robolectric）：playlist（.m3u8）走直连、分片走缓存的真实分流行为。
 *
 * 用记录型假 DataSource 替换两条真实链路，只验证 [RoutingDataSource] 的 open/read
 * 委托选择，不发网络请求。判定口径取 URI path（query 不影响、大小写不敏感）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PlaybackDataSourcesRoutingTest {
    private class RecordingDataSource(
        private val name: String,
    ) : DataSource {
        var openCalls = 0
        var readCalls = 0
        var closeCalls = 0
        private var openedUri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            openCalls++
            openedUri = dataSpec.uri
            return name.length.toLong()
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            readCalls++
            return 0
        }

        override fun getUri(): Uri? = openedUri

        override fun close() {
            closeCalls++
        }
    }

    private fun route(url: String): Pair<RecordingDataSource, RecordingDataSource> {
        val cached = RecordingDataSource("cached")
        val direct = RecordingDataSource("direct")
        val routing = RoutingDataSource(cached, direct)
        val spec = DataSpec(Uri.parse(url))
        routing.open(spec)
        routing.read(ByteArray(8), 0, 8)
        assertEquals(Uri.parse(url), routing.uri)
        routing.close()
        return cached to direct
    }

    @Test
    fun `playlist path is detected case-insensitively`() {
        assertTrue(isPlaylistPath("/live/index.m3u8"))
        assertTrue(isPlaylistPath("/live/INDEX.M3U8"))
        assertFalse(isPlaylistPath("/live/segment42.ts"))
        assertFalse(isPlaylistPath("/live/segment.m3u8.ts"))
        assertFalse(isPlaylistPath(null))
        assertFalse(isPlaylistPath(""))
    }

    @Test
    fun `master playlist goes direct and its segments go cached`() {
        val (cached, direct) = route("https://cdn.example/hls/master.m3u8?token=x")
        assertEquals("playlist 必须直连（避免直播窗口读到缓存过期内容）", 1, direct.openCalls)
        assertEquals(0, cached.openCalls)
        assertEquals(1, direct.readCalls)
        assertEquals(0, cached.readCalls)

        val (cached2, direct2) = route("https://cdn.example/hls/seg-001.ts")
        assertEquals("分片必须走缓存", 1, cached2.openCalls)
        assertEquals(0, direct2.openCalls)
        assertEquals(1, cached2.readCalls)
    }

    @Test
    fun `media playlist with query still goes direct`() {
        val (cached, direct) = route("https://cdn.example/live/media.m3u8?session=abc")
        assertEquals(1, direct.openCalls)
        assertEquals(0, cached.openCalls)
    }

    @Test
    fun `read before open throws IOException instead of NPE`() {
        val routing = RoutingDataSource(RecordingDataSource("cached"), RecordingDataSource("direct"))
        // 未 open 直接 read：契约要求 IOException（调用方有恢复路径），旧实现为 delegate!! 触发 NPE
        assertThrows(IOException::class.java) {
            routing.read(ByteArray(8), 0, 8)
        }
        // close 后再 read 同样受守卫（delegate 已置空）
        routing.open(DataSpec(Uri.parse("https://cdn.example/hls/seg-001.ts")))
        routing.close()
        assertThrows(IOException::class.java) {
            routing.read(ByteArray(8), 0, 8)
        }
    }
}
