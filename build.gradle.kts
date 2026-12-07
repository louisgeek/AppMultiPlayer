// 根构建脚本：插件版本统一由 gradle/libs.versions.toml 的 [plugins] 管理。
// 注意：Version Catalog 的 libs 访问器在 settings.gradle.kts 中不可用，
// 因此插件声明放在这里（apply false），由各 module 再 alias 应用。
plugins {
    // 提供根级 check/clean 生命周期
    base

    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.ktlint) apply false
}