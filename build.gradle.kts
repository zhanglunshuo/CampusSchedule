// 根构建脚本：只声明插件版本，不在此处应用
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
    // Kotlin 2.0 起 Compose 编译器随 Kotlin 版本发布，需要单独插件
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20" apply false
    // KSP：Room 注解处理器（比 kapt 快）
    id("com.google.devtools.ksp") version "2.0.20-1.0.25" apply false
}
