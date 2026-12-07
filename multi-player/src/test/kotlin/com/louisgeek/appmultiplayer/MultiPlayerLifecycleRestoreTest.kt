package com.louisgeek.appmultiplayer

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * MultiPlayerActivity N>=2 生命周期契约的端到端守卫（Robolectric，评审 5.3 缺口补充）。
 *
 * 稀缺解码器契约：离开前台整体释放，但记录路数；onSaveInstanceState 落 Bundle 后
 * 进程重建 → onStart 按原路数重建多路（不是退回单路空壳）。
 *
 * 实现说明：
 * - 用 [Robolectric.buildActivity] 显式控制 save → destroy → **setup(bundle)**：与真机
 *   recreate 语义等价（旧实例 onDestroy 先于新实例 onCreate），且无参 setup() 会丢 bundle。
 * - try/finally 确保两个实例都 destroy：否则 media3 进程级 session 唯一性 map（默认 ID
 *   为空串）会残留，让共享同一 sandbox 的后续用例连环失败。
 *
 * 本文件同时是评审 Q-1（生命周期样板去重）的特征化测试：重构前后行为必须一致。
 * 断言口径：multiCells 行数 = ceil(路数 / 2)，2 路 → 1 行；释放后 0 行、重建后回到 1 行。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MultiPlayerLifecycleRestoreTest {
    private fun cellsRowCount(activity: MultiPlayerActivity): Int = activity.findViewById<LinearLayout>(R.id.multi_cells).childCount

    /** destroy 幂等：已 destroy 的实例跳过，避免 finally 与显式 destroy 重复回调 */
    private fun destroyIfAlive(controller: ActivityController<*>) {
        if (!controller.get().isDestroyed) controller.destroy()
    }

    @Test
    fun `multi count survives save-destroy-recreate and rebuilds same layout`() {
        val controller = Robolectric.buildActivity(MultiPlayerActivity::class.java)
        var rebuilt: ActivityController<MultiPlayerActivity>? = null
        try {
            val activity = controller.setup().get()
            activity.findViewById<View>(R.id.btn_stream_2).performClick()
            assertEquals("2 路应生成 1 行画面格", 1, cellsRowCount(activity))

            // recreate 语义：save（记录路数）→ destroy（N>=2 整体释放，行数归 0）
            val bundle = Bundle()
            controller.saveInstanceState(bundle)
            controller.destroy()

            // create(bundle) → start：pendingMultiRestore 按原路数重建
            rebuilt = Robolectric.buildActivity(MultiPlayerActivity::class.java, Intent())
            val rebuiltActivity = rebuilt.setup(bundle).get()
            assertEquals("重建后必须按原路数（2 路 → 1 行）重建多路", 1, cellsRowCount(rebuiltActivity))
        } finally {
            rebuilt?.let { destroyIfAlive(it) }
            destroyIfAlive(controller)
        }
    }
}
