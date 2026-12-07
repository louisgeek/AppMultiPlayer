package com.louisgeek.appmultiplayer

import android.content.Context
import android.view.LayoutInflater
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.louisgeek.appmultiplayer.databinding.ActivityEntryBinding
import com.louisgeek.appmultiplayer.databinding.ActivityMultiBinding
import com.louisgeek.appmultiplayer.databinding.ActivitySelfCheckBinding
import com.louisgeek.appmultiplayer.databinding.ActivitySingleBinding
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 布局装配守卫（Robolectric）：四个入口布局必须可 inflate，关键控件 id 必须存在。
 *
 * 单路页在第五轮改为「播放器固定 + 控制区整体滚动」，这里锁定重构后控件不丢；
 * 任何布局 id 被误删都会在 `./gradlew test` 阶段失败，而不是等到真机点开。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LayoutInflationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val inflater: LayoutInflater = LayoutInflater.from(context)

    @Test
    fun `all entry layouts inflate with key views`() {
        val entry = ActivityEntryBinding.inflate(inflater)
        assertNotNull(entry.btnEntrySingle)
        assertNotNull(entry.btnEntryMulti)
        assertNotNull(entry.btnEntrySelfCheck)

        val single = ActivitySingleBinding.inflate(inflater)
        assertNotNull(single.playerView)
        assertNotNull(single.inputUrl)
        assertNotNull(single.btnPlay)
        assertNotNull(single.btnRetry)
        assertNotNull(single.presetsColumn)
        assertNotNull(single.statusText)
        assertNotNull(single.infoText)

        val multi = ActivityMultiBinding.inflate(inflater)
        assertNotNull(multi.playerView)
        assertNotNull(multi.btnStream4)
        assertNotNull(multi.multiCells)
        assertNotNull(multi.multiStatusText)

        val check = ActivitySelfCheckBinding.inflate(inflater)
        assertNotNull(check.selfCheckResult)
        assertNotNull(check.btnSelfCheckRerun)
    }
}
