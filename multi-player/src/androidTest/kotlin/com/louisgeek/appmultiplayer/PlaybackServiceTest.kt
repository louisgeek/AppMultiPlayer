package com.louisgeek.appmultiplayer

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 前台播放服务端到端守卫（真机/模拟器）：
 * - PlaybackService 能创建 MediaSession 并被 MediaController 连接；
 * - 播放本地静音 WAV 后进入前台并发出媒体通知；
 * - MediaController 的 pause 能作用于同一会话。
 *
 * 媒体键（耳机/蓝牙）在真机手工清单验证：部分 ROM 限制 shell 注入媒体键，
 * 放进自动化会变成环境相关 flaky 用例，故不在此断言。
 *
 * 本地 WAV 避免网络波动；通知权限在 API 33+ 由 GrantPermissionRule 授予。
 */
@RunWith(AndroidJUnit4::class)
class PlaybackServiceTest {
    @get:Rule
    val permissionRule: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var controller: MediaController? = null

    @After
    fun tearDown() {
        // Player / MediaController 都必须在主线程释放（Media3 应用线程契约）
        onMain {
            controller?.release()
            controller = null
        }
        context.stopService(Intent(context, PlaybackService::class.java))
        onMain { PlaybackHolder.release() }
    }

    @Test
    fun servicePublishesSessionAndNotification() {
        // MediaController 的 bind 会以 BIND_AUTO_CREATE 创建 Service，无需额外 startService
        val sessionToken =
            SessionToken(
                context,
                ComponentName(context, PlaybackService::class.java),
            )
        val connected =
            MediaController
                .Builder(context, sessionToken)
                .buildAsync()
                .get(15, TimeUnit.SECONDS)
        controller = connected
        assertTrue("MediaController 必须已连接", connected.isConnected)

        val wav = createSilentWav(context.cacheDir)
        onMain {
            connected.setMediaItem(MediaItem.fromUri(Uri.fromFile(wav)))
            connected.prepare()
            connected.play()
        }
        waitUntil("播放意图未生效") { onMainGet { connected.playWhenReady } }
        waitUntil("音频未真正进入播放") { onMainGet { connected.isPlaying } }

        val notificationManager = context.getSystemService(NotificationManager::class.java)
        waitUntil("前台服务通知未出现") {
            notificationManager.activeNotifications.any { it.packageName == context.packageName }
        }

        // 控制通道：MediaController.pause 必须作用于同一个会话
        onMain { connected.pause() }
        waitUntil("MediaController 暂停未生效") { !onMainGet { connected.playWhenReady } }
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

    private fun waitUntil(
        message: String,
        timeoutMs: Long = 15_000,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError(message)
    }

    /** 生成 30s 静音 16-bit PCM WAV，避免测试依赖网络流，并留足媒体键操作窗口 */
    private fun createSilentWav(dir: File): File {
        val sampleRate = 8_000
        val samples = sampleRate * 30
        val dataSize = samples * 2
        val file = File(dir, "silent-test.wav")
        file.outputStream().use { out ->
            fun le32(v: Int) =
                byteArrayOf(
                    (v and 0xFF).toByte(),
                    ((v shr 8) and 0xFF).toByte(),
                    ((v shr 16) and 0xFF).toByte(),
                    ((v shr 24) and 0xFF).toByte(),
                )

            fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
            out.write("RIFF".toByteArray())
            out.write(le32(36 + dataSize))
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            out.write(le32(16))
            out.write(le16(1)) // PCM
            out.write(le16(1)) // mono
            out.write(le32(sampleRate))
            out.write(le32(sampleRate * 2))
            out.write(le16(2))
            out.write(le16(16))
            out.write("data".toByteArray())
            out.write(le32(dataSize))
            out.write(ByteArray(dataSize))
        }
        return file
    }
}
