package com.louisgeek.appmultiplayer

import android.os.Build
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 多路同屏入口装配冒烟（需真机 / 模拟器）：单路控件与 2/3/4 路入口均可见。
 */
@RunWith(AndroidJUnit4::class)
class MultiPlayerActivitySmokeTest {
    /**
     * MIUI 会拦截测试进程跨 UID 启动无 launcher filter 的 Activity，
     * ActivityScenario 会一直等待；本机改用 README 的真机手工清单验证。
     * AOSP/模拟器上照常执行。
     */
    @Before
    fun skipOnMiui() {
        Assume.assumeFalse(
            "MIUI blocks cross-UID Activity launch; use manual device checklist",
            Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true),
        )
    }

    @Test
    fun coreControlsAreVisible() {
        ActivityScenario.launch(MultiPlayerActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                listOf(
                    R.id.player_view,
                    R.id.input_url,
                    R.id.btn_play,
                    R.id.btn_retry,
                    R.id.btn_stop,
                    R.id.status_text,
                    R.id.btn_stream_2,
                    R.id.btn_stream_3,
                    R.id.btn_stream_4,
                ).forEach { id ->
                    assertEquals("控件不可见：$id", View.VISIBLE, activity.findViewById<View>(id).visibility)
                }
            }
        }
    }
}
