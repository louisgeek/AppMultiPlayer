package com.louisgeek.appmultiplayer

import android.os.Looper
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 一致性自检页守卫（Robolectric）：页面 onCreate 同步执行八项本地守卫，
 * 此前该类在覆盖率报告中为 0%（只有真机手工点开才跑）。
 * 本测试直接启动 Activity 并断言八项全部 PASS、无 FAIL 行——
 * 任一守卫漂移（缓冲口径、焦点分支、路数夹取、总量守恒回归）在 check 阶段即红，
 * 不必等真机打开自检页才发现。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SelfCheckActivityTest {
    @Test
    fun `self check page reports eight passes and no failures`() {
        val controller = Robolectric.buildActivity(SelfCheckActivity::class.java)
        val activity = controller.create().get()
        shadowOf(Looper.getMainLooper()).idle()

        val result = activity.findViewById<TextView>(R.id.self_check_result).text.toString()
        val passLines = result.lines().filter { it.startsWith("PASS") }
        assertTrue("期望恰有 8 项 PASS，实际:\n$result", passLines.size == 8)
        assertFalse("自检页不得出现 FAIL 行:\n$result", result.lines().any { it.startsWith("FAIL") })
    }
}
