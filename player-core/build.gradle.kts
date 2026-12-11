plugins {
    id("jacoco") // Robolectric 类无 code location，需 JacocoTaskExtension 包含无位置类（见下方）
    alias(libs.plugins.ktlint)
    // 共享播放内核：PlayerManager / PlaybackConfig / PlaybackDataSources 的唯一实现
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.louisgeek.appplayer.core"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
        // instrumented 测试运行器（PlaybackErrorMappingTest 需要 android.net.Uri 运行时）
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        debug {
            // 本地单测行覆盖率：报表任务 createDebugUnitTestCoverageReport（Jacoco XML/HTML）
            enableUnitTestCoverage = true
        }
    }

    testOptions {
        unitTests {
            // Robolectric 需要读取 manifest / res 才能构建测试应用
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        // 静态分析纳入 check：警告即失败；仅忽略"依赖有新版本"这类非代码问题
        warningsAsErrors = true
        abortOnError = true
        disable += setOf("NewerVersionAvailable", "GradleDependency")
    }
}

dependencies {
    // @VisibleForTesting / @JvmName 等注解
    implementation(libs.androidx.annotation)

    // media3 全套随 core 对外暴露：app 壳直接持有 Player / PlayerView 等类型
    api(libs.media3.exoplayer)
    api(libs.media3.exoplayer.hls) // HLS playlist 解析 / 分片加载 / AES-128
    api(libs.media3.common) // MediaItem / PlaybackException 等公共类型
    api(libs.media3.session) // MediaSession：media button / 系统媒体控件入口（PlaybackSession）
    api(libs.media3.datasource) // DataSource / CacheDataSource 公共类型（工厂对外返回）
    implementation(libs.media3.datasource.okhttp) // HTTP/2 网络栈（DefaultDataSource 内路由 http/https）
    implementation(libs.media3.database) // SimpleCache 的 StandaloneDatabaseProvider

    testImplementation(libs.junit)
    // Robolectric：为错误粘滞态测试提供 Android 运行时（Looper、真实 Player 事件）
    testImplementation(libs.robolectric)
    testImplementation(libs.android.test.core)
    testImplementation(libs.android.test.junit)

    androidTestImplementation(libs.android.test.core)
    androidTestImplementation(libs.android.test.junit)
}

// Robolectric 沙箱类无 code location：不包含则覆盖率假性归零（实测 27% 误报）。
// 包含无位置类并排除 JDK 内部类，口径与 multi-player 一致。
tasks.withType<Test>().configureEach {
    configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

ktlint {
    // Gradle Kotlin DSL 的缩进/链式调用约定与 ktlint 默认规则冲突，源码才纳入门禁
    filter {
        exclude("**/*.gradle.kts")
    }
}
