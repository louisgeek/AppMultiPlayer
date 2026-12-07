package com.louisgeek.appmultiplayer

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 三入口路由守卫：入口菜单 + 三入口 Activity 类均存在，合并后不再依赖 app-single 模块。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class EntryRouteTest {
    @Test
    fun `four entry activities are present in the single app`() {
        listOf(
            "com.louisgeek.appmultiplayer.EntryActivity",
            "com.louisgeek.appmultiplayer.SinglePlayerActivity",
            "com.louisgeek.appmultiplayer.MultiPlayerActivity",
            "com.louisgeek.appmultiplayer.SelfCheckActivity",
        ).forEach { name ->
            assertNotNull("入口类缺失：$name", Class.forName(name))
        }
    }
}
