import java.util.Properties

plugins {
    id("jacoco") // Robolectric 类无 code location，需 JacocoTaskExtension 包含无位置类（见下方）
    alias(libs.plugins.ktlint)
    // AGP 9.0+ 内置 Kotlin 支持，无需再应用 org.jetbrains.kotlin.android
    // 版本由 gradle/libs.versions.toml 管理（与 AppPlayer 对齐）
    alias(libs.plugins.android.application)
    // Baseline Profile：此前仅 apply 插件与 saveInSrc 配置、无生成器模块产出任何 profile，属死配置已清理；
    // 真要启用时需同时补 :baselineprofile 生成器模块与 macrobenchmark 测试一并接入，勿只加插件。
}

// ── Release 签名：优先 keystore.properties（本地/CI secret），其次环境变量 ──
// 密钥文件不入库；缺失时 release 保持 unsigned（可构建、不可分发），避免误用调试签名发布。
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties =
    Properties().apply {
        if (keystorePropertiesFile.isFile) {
            keystorePropertiesFile.inputStream().use { load(it) }
        }
    }

fun signingValue(
    property: String,
    env: String,
): String? = keystoreProperties.getProperty(property) ?: System.getenv(env)

val releaseStoreFile = signingValue("storeFile", "RELEASE_STORE_FILE")
val releaseStorePassword = signingValue("storePassword", "RELEASE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "RELEASE_KEY_PASSWORD")
val hasReleaseSigning =
    !releaseStoreFile.isNullOrBlank() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.louisgeek.appmultiplayer"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.louisgeek.appmultiplayer"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        // instrumented 测试运行器：与 AppPlayer 对齐
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 上报 endpoint（打包参数注入：-PmetricsEndpoint=... / -PcrashEndpoint=...；
        // 默认空串 = 仅 logcat，不外发任何数据）
        buildConfigField("String", "METRICS_ENDPOINT", "\"${project.findProperty("metricsEndpoint") ?: ""}\"")
        buildConfigField("String", "CRASH_ENDPOINT", "\"${project.findProperty("crashEndpoint") ?: ""}\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // 显式开启 v2/v3，兼容 Android 7+ 与 Play 要求
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            // 本地单测行覆盖率：报表任务 createDebugUnitTestCoverageReport（Jacoco XML/HTML），
            // 不进 check 默认链路（另行显式生成并留存数值，见 README「覆盖率」）。
            enableUnitTestCoverage = true
        }
        release {
            // 与 AppPlayer 对齐：R8 混淆 + 资源收缩默认开启（Media3/AndroidX 自带 consumer 规则）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    testOptions {
        unitTests {
            // Robolectric 需要读取 manifest / res 才能构建测试应用
            isIncludeAndroidResources = true
        }
    }

    // 视图绑定：以类型安全的 ViewBinding 替代 findViewById（三入口各有独立布局类）
    buildFeatures {
        viewBinding = true
        // 监控上报 endpoint 经 BuildConfig 注入：空串 = 关闭（默认），填 URL 即启用
        buildConfig = true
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

// 本模块单测含文件系统守卫（ProjectStructureTest 读工程根真实文件）：若命中构建缓存
// 或 up-to-date 跳过，上一次绿灯会被当成新鲜证据（2026-12-09 审计实证）。故禁用
// 结果缓存与 up-to-date 复用，每次 check 都真实执行（代价 ~1 分钟，换取证据新鲜）。
tasks.withType<Test>().configureEach {
    // Robolectric 沙箱加载的类没有 code location，JaCoCo agent 默认跳过它们
    // （单测覆盖率会假性归零，只剩纯 JVM 测试有数）。includeNoLocationClasses
    // 把这类也计入；JDK 内部类排除以免 instrumentation 在 Java 17+ 上炸。
    configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
    outputs.cacheIf("filesystem guard tests must re-run") { false }
    outputs.upToDateWhen { false }
    // 两模块单测串行：2026-12-10 实测并行时 Robolectric TempDirectory 跨 JVM 竞态
    // （NoSuchFileException，各挂 1 例互不相关）。证据链要求可复现，以少量时长换确定性。
    if (name == "testDebugUnitTest") {
        dependsOn(":player-core:testDebugUnitTest")
    }
}

dependencies {
    // 版本全部来自 gradle/libs.versions.toml，此处只引用别名
    implementation(libs.appcompat)

    // 共享播放内核（PlayerManager / PlaybackConfig / PlaybackDataSources）：
    // media3-exoplayer / hls / common 经 core 以 api 传递，此处不再重复声明
    implementation(project(":player-core"))
    implementation(libs.media3.ui) // PlayerView 渲染与控制条（UI 层依赖）
    implementation(libs.lifecycle.runtime.ktx) // lifecycleScope / repeatOnLifecycle
    implementation(libs.lifecycle.viewmodel.ktx) // ViewModel 承载播放 UI 状态
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp) // 监控上报（HttpMetricsSink / HttpCrashReporter）
    implementation(libs.profileinstaller) // Baseline Profile 安装器

    testImplementation(libs.junit)
    // Robolectric：为焦点恢复矩阵 / 错误粘滞态提供 Android 运行时（音频焦点回调、Looper 等）
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.android.test.core)
    testImplementation(libs.android.test.junit)

    // Instrumented 测试：与 AppPlayer 对齐，真机/模拟器上验证控件装配
    androidTestImplementation(libs.android.test.core)
    androidTestImplementation(libs.android.test.junit)
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.rules)
    androidTestImplementation(libs.okhttp.mockwebserver) // 本地 HLS 服务 fixture（不依赖外网）
}

ktlint {
    // Gradle Kotlin DSL 的缩进/链式调用约定与 ktlint 默认规则冲突，源码才纳入门禁
    filter {
        exclude("**/*.gradle.kts")
    }
}
