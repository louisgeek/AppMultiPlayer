package com.louisgeek.appmultiplayer

import android.app.Application
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appmultiplayer.reporting.Telemetry

/**
 * 应用入口：装配监控（崩溃日志 + 指标出口）。
 *
 * 刻意保持极薄：不在这里创建播放器/缓存（懒加载），避免冷启动被重初始化拖慢。
 */
class App : Application() {
    @UnstableApi
    override fun onCreate() {
        super.onCreate()
        Telemetry.install(this)
    }
}
