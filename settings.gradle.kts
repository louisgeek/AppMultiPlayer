// 工程根：player-core（唯一播放内核）+ multi-player（唯一 app，三入口）。
pluginManagement {
    repositories {
        // 国内镜像优先，google()/mavenCentral() 兜底
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/central") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/central") }
        google()
        mavenCentral()
    }
}

rootProject.name = "AppMultiPlayer"

include(":player-core")
include(":multi-player")

// 路径映射：内核在 player-core/，app 在 multi-player/。
project(":player-core").projectDir = file("player-core")
project(":multi-player").projectDir = file("multi-player")
