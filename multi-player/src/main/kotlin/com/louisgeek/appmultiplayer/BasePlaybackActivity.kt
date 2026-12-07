package com.louisgeek.appmultiplayer

import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 三入口共用的壳基类：边到边、系统栏透明、insets 安全区、系统栏图标明暗。
 *
 * 刻意不拦截 `uiMode`：深色模式切换交给系统重建 Activity，避免已 inflate 的视图保留旧主题色。
 *
 * 只承载 UI 壳逻辑，**不持有任何播放器实例**——播放仍在 core 的 PlayerManager / MultiPlayerManager，
 * 防止单路基准 / 多路同屏 / 自检三份壳分叉（合并为单 app 的硬约束）。
 */
abstract class BasePlaybackActivity : AppCompatActivity() {
    /** 内容自行铺满，系统栏透明；具体安全区由 [applyWindowInsets] 处理 */
    protected fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
    }

    /** 按系统栏 + 刘海安全区给根布局加 padding，避免内容被遮挡 */
    protected fun applyWindowInsets(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        updateSystemBarAppearance()
    }

    /** 系统栏图标明暗跟随主题 */
    protected fun updateSystemBarAppearance() {
        val nightMode =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !nightMode
            isAppearanceLightNavigationBars = !nightMode
        }
    }
}
