package com.louisgeek.appmultiplayer

import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 入口菜单冒烟（需真机 / 模拟器）：三个入口按钮均可见。
 *
 * 用 `ActivityScenario.onActivity` 直接断言视图，不依赖 Espresso 的空闲判定——
 * MIUI 上 MediaSession/PlayerView 的延迟消息会让 Espresso 长时间等待。
 */
@RunWith(AndroidJUnit4::class)
class EntryActivitySmokeTest {
    @Test
    fun threeEntriesAreVisible() {
        ActivityScenario.launch(EntryActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                listOf(R.id.btn_entry_single, R.id.btn_entry_multi, R.id.btn_entry_self_check)
                    .forEach { id ->
                        assertEquals("控件不可见：$id", View.VISIBLE, activity.findViewById<View>(id).visibility)
                    }
            }
        }
    }
}
