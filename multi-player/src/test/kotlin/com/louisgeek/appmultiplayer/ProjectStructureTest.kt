package com.louisgeek.appmultiplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 工程结构守卫（评审 P0 / G1 / G5，纯 JVM）：
 * - 构建映射必须指向唯一源码树 `multi-player/`，不得再出现 `multi-player/app` 旧副本；
 * - 全工程只能有一份播放内核实现，防止"改新树不生效、旧测试全绿"的两份真相；
 * - 旧 `MainActivity` 源码不得回流。
 *
 * 这些断言在 `:multi-player:testDebugUnitTest` 内执行，属于 `./gradlew check` 的一环。
 */
class ProjectStructureTest {
    /** 从当前模块目录向上找到含 settings.gradle.kts 的工程根（Gradle test 的 user.dir 为模块目录） */
    private fun projectRoot(): File {
        var dir: File = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile ?: error(
                "找不到 settings.gradle.kts（user.dir=${System.getProperty("user.dir")}）",
            )
        }
    }

    private fun sourceFiles(
        relativeDir: String,
        fileName: String,
    ): List<File> {
        val dir = File(projectRoot(), relativeDir)
        if (!dir.exists()) return emptyList()
        return dir.walkTopDown().filter { it.isFile && it.name == fileName }.toList()
    }

    @Test
    fun `multi module points to the single source tree`() {
        val root = projectRoot()
        val settings = File(root, "settings.gradle.kts").readText()
        assertTrue(
            "settings 必须把 :multi-player 指向 multi-player/ 唯一源码树",
            settings.contains("project(\":multi-player\").projectDir = file(\"multi-player\")"),
        )
        assertFalse(
            "不得再存在 multi-player/app 旧副本（构建会指错树，产出旧 APK）",
            File(root, "multi-player/app/src").exists(),
        )
        assertFalse(
            "app-multi 目录应已清理",
            File(root, "app-multi").exists(),
        )
    }

    @Test
    fun `player core has exactly one implementation`() {
        listOf("PlayerManager.kt", "PlaybackConfig.kt", "PlaybackDataSources.kt").forEach { name ->
            val hits = sourceFiles("player-core/src", name) + sourceFiles("multi-player/src", name)
            assertEquals("全工程只能有一份 $name，实际：$hits", 1, hits.size)
        }
    }

    @Test
    fun `foreground playback service is declared with media type`() {
        val manifest = File(projectRoot(), "multi-player/src/main/AndroidManifest.xml").readText()
        assertTrue("必须声明 PlaybackService", manifest.contains(".PlaybackService"))
        assertTrue(
            "前台服务必须声明 mediaPlayback 类型",
            manifest.contains("foregroundServiceType=\"mediaPlayback\""),
        )
        assertTrue(
            "Android 14+ 前台媒体播放权限缺失",
            manifest.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"),
        )
    }

    @Test
    fun `documented deliverables exist and doc counts match`() {
        val root = projectRoot()
        // README 承诺的验收链路必须可复现：脚本/签名模板/CI 配置缺一不可
        listOf(
            "scripts/scenario_check.py",
            "keystore.properties.example",
            ".github/workflows/ci.yml",
        ).forEach { path ->
            assertTrue("README 引用的 $path 必须存在", File(root, path).isFile)
        }
        val readme = File(root, "README.md").readText()
        assertTrue("README 必须指向真机验收脚本", readme.contains("scenario_check.py"))
        assertFalse("自检项数文档已对齐八项，不得回退成七项", readme.contains("七项"))
    }

    @Test
    fun `legacy single screen does not come back`() {
        val hits = sourceFiles("multi-player/src", "MainActivity.kt")
        assertTrue("旧 MainActivity 不得回流：$hits", hits.isEmpty())
    }
}
