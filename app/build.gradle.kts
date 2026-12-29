plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.campus.schedule"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.campus.schedule"
        minSdk = 29          // 最低支持 Android 10
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 本机自动生成的 debug 签名（无密钥口令，便于个人测试安装）
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

// Room 导出数据库 schema，便于以后做迁移
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    // ---- Compose（BOM 统一管版本）----
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // ---- 基础与生命周期 ----
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.navigation:navigation-compose:2.8.1")

    // ---- Room 本地数据库 ----
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // ---- WorkManager 定时提醒 ----
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // ---- DataStore 设置存储 ----
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // ---- ML Kit 中文离线文字识别（模型打包进 APK，无需联网）----
    implementation("com.google.mlkit:text-recognition-chinese:16.0.0")
    // Task.await() 协程支持
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // ---- JSON 备份 ----
    implementation("com.google.code.gson:gson:2.11.0")

    // ---- 桌面小组件（Glance：用 Compose 写 AppWidget）----
    implementation("androidx.glance:glance-appwidget:1.1.0")
}
