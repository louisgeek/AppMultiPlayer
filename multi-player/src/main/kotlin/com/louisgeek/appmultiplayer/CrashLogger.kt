package com.louisgeek.appmultiplayer

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.louisgeek.appmultiplayer.reporting.CrashReporter
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地崩溃日志（无第三方依赖的监控接入点）。
 *
 * 职责：捕获未处理异常 → 写入 `filesDir/crashes/crash-*.txt`（保留最近 5 份）→
 * 通知 [CrashReporter] → 交回原 handler，不改变系统默认崩溃行为。
 *
 * 生产替换点：注入自定义 [CrashReporter]（见 `Telemetry.install`）转发
 * Crashlytics / Sentry / 自建上报；这里刻意不引入 SDK，
 * 避免 demo 绑定某个云服务或提交 google-services.json。
 */
object CrashLogger : Thread.UncaughtExceptionHandler {
    private const val TAG = "AppCrash"
    private const val MAX_FILES = 5

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var reporter: CrashReporter? = null

    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    fun install(
        context: Context,
        crashReporter: CrashReporter = CrashReporter { _, _ -> },
    ) {
        appContext = context.applicationContext
        reporter = crashReporter
        if (previousHandler == null) {
            previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler(this)
        }
    }

    /** 仅供 JVM 单测注入 reporter：不接管全局 handler（避免测试进程被杀） */
    @VisibleForTesting
    internal fun installWithReporterForTest(crashReporter: CrashReporter) {
        reporter = crashReporter
    }

    /** 仅供 JVM 单测清理 reporter */
    @VisibleForTesting
    internal fun clearReporterForTest() {
        reporter = null
    }

    override fun uncaughtException(
        thread: Thread,
        throwable: Throwable,
    ) {
        recordAndReport(appContext?.let { File(it.filesDir, "crashes") }, thread.name, throwable)
        // 保持系统默认行为（杀进程/弹崩溃对话框）；不能吞掉异常
        previousHandler?.uncaughtException(thread, throwable)
            ?: android.os.Process.killProcess(android.os.Process.myPid())
    }

    /** 落盘 + 上报 + logcat（不触发进程退出；uncaughtException 与测试共用） */
    internal fun recordAndReport(
        dir: File?,
        threadName: String,
        throwable: Throwable,
    ) {
        runCatching {
            if (dir != null) record(dir, threadName, throwable)
            reporter?.onCrash(threadName, throwable)
            Log.e(TAG, "uncaught exception on $threadName", throwable)
        }
    }

    /** 写入一份崩溃日志并做数量轮转；返回写入的文件（测试/诊断用） */
    fun record(
        dir: File,
        threadName: String,
        throwable: Throwable,
    ): File {
        if (!dir.exists()) dir.mkdirs()
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val file = File(dir, "crash-$timestamp.txt")
        val stack = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }.toString()
        file.writeText(
            buildString {
                appendLine("time=$timestamp")
                appendLine("thread=$threadName")
                appendLine("type=${throwable.javaClass.name}")
                appendLine("message=${throwable.message}")
                appendLine()
                append(stack)
            },
        )
        rotate(dir)
        return file
    }

    private fun rotate(dir: File) {
        val files =
            dir
                .listFiles { f -> f.isFile && f.name.startsWith("crash-") }
                ?.sortedByDescending { it.name }
                ?: return
        files.drop(MAX_FILES).forEach { it.delete() }
    }
}
