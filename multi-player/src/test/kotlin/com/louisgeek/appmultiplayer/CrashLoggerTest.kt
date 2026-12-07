package com.louisgeek.appmultiplayer

import com.louisgeek.appmultiplayer.reporting.CrashReporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 本地崩溃日志守卫：内容可读、异常类型/线程可追溯、数量轮转不无限增长。
 * 纯 JVM 测试，不依赖 Android 运行时。
 */
class CrashLoggerTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `writes readable crash file with type and thread`() {
        val dir = temp.newFolder("crashes")
        val file = CrashLogger.record(dir, "main", IllegalStateException("boom"))

        assertTrue(file.isFile)
        val text = file.readText()
        assertTrue(text.contains("thread=main"))
        assertTrue(text.contains("type=java.lang.IllegalStateException"))
        assertTrue(text.contains("message=boom"))
        assertTrue(text.contains("IllegalStateException"))
    }

    @Test
    fun `keeps only the newest five files`() {
        val dir = temp.newFolder("rotate")
        repeat(8) { index ->
            // 文件名精确到毫秒仍可能碰撞，显式错开时间片
            Thread.sleep(2)
            CrashLogger.record(dir, "thread-$index", RuntimeException("e$index"))
        }
        val files = dir.listFiles { f -> f.name.startsWith("crash-") }?.toList().orEmpty()
        assertEquals(5, files.size)
    }

    @Test
    fun `reports to injected reporter alongside local file`() {
        val dir = temp.newFolder("report")
        val seen = mutableListOf<Pair<String, Throwable>>()
        CrashLogger.installWithReporterForTest(CrashReporter { name, t -> seen.add(name to t) })
        try {
            val boom = IllegalArgumentException("report-me")
            CrashLogger.recordAndReport(dir, "worker-1", boom)
            assertEquals(1, seen.size)
            assertEquals("worker-1", seen.single().first)
            assertEquals("report-me", seen.single().second.message)
            // 本地落盘同时发生：闭环 = 上报 + 可追溯文件
            assertTrue(dir.listFiles { f -> f.name.startsWith("crash-") }!!.isNotEmpty())
        } finally {
            CrashLogger.clearReporterForTest()
        }
    }
}
