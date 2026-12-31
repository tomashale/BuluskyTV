// TVBUS 阶段 0 模拟组件（内部验收专用，永不随正式版分发）。
// 无 SDK、无 .so、不联网。接入构建需在 settings.gradle.kts 增加
// include(":app-tvbus-mock")——暂存区无该文件，未擅自改构建清单。
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.bulusky.tvbus.companion"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.bulusky.tvbus.companion"
        minSdk = 24
        targetSdk = 35
        versionName = "0.1.0-mock"
        versionCode = 1
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
