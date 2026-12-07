package com.louisgeek.appmultiplayer

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appplayer.core.PlaybackConfig
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 单路基准装配冒烟（需真机 / 模拟器）：控件可见 + 预置流按钮按配置动态生成。
 */
@RunWith(AndroidJUnit4::class)
class SinglePlayerActivitySmokeTest {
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
        ActivityScenario.launch(SinglePlayerActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                listOf(R.id.player_view, R.id.input_url, R.id.btn_play, R.id.btn_stop, R.id.status_text)
                    .forEach { id ->
                        assertEquals("控件不可见：$id", View.VISIBLE, activity.findViewById<View>(id).visibility)
                    }
            }
        }
    }

    @Test
    fun presetButtonsMatchConfig() {
        ActivityScenario.launch(SinglePlayerActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val column = activity.findViewById<ViewGroup>(R.id.presets_column)
                val buttonCount =
                    (0 until column.childCount).sumOf { rowIndex ->
                        val row = column.getChildAt(rowIndex) as ViewGroup
                        (0 until row.childCount).count { row.getChildAt(it) is Button }
                    }
                assertEquals(
                    "预置流按钮数与配置不一致",
                    PlaybackConfig.presetStreams.size,
                    buttonCount,
                )
            }
        }
    }
}
