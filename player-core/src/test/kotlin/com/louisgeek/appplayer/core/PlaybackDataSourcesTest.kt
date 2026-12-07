package com.louisgeek.appplayer.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 数据源工厂守卫：进程级单例 + 缓存目录落地 + reset 可释放。
 *
 * 只验证"装配正确"，不发真实网络请求；缓存目录由 Robolectric 沙箱提供。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PlaybackDataSourcesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        PlaybackDataSources.resetForTests()
    }

    @After
    fun tearDown() {
        PlaybackDataSources.resetForTests()
    }

    @Test
    fun `factory is a process singleton and cache directory exists`() {
        val first = PlaybackDataSources.factory(context)
        val second = PlaybackDataSources.factory(context)
        assertSame("多路/单路必须共享同一份 DataSource.Factory", first, second)

        val cache = PlaybackDataSources.cacheOrNull()
        assertNotNull("缓存实例必须已初始化", cache)
        assertTrue(
            "缓存目录应位于 app cacheDir 下",
            File(context.cacheDir, "media3-cache").exists(),
        )
    }
}
