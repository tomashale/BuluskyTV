plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.bulusky.tv.mobile"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.bulusky.tv.mobile"
        minSdk = 24
        targetSdk = 35
        // Unified version: CI injects -PbuluskyVersionName/-PbuluskyVersionCode
        // from the repo-root VERSION file (or v* tag); local builds read VERSION.
        val injectedName = providers.gradleProperty("buluskyVersionName").orNull
        val injectedCode = providers.gradleProperty("buluskyVersionCode").orNull?.toIntOrNull()
        val versionFile = rootProject.file("../VERSION")
        val fileVersion = if (versionFile.exists()) versionFile.readText().trim() else "0.0.0"
        versionName = injectedName ?: fileVersion
        versionCode = injectedCode ?: run {
            val core = fileVersion.substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
            val fix = Regex("fix(\\d+)").find(fileVersion)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val maj = core.getOrElse(0) { 0 }; val min = core.getOrElse(1) { 0 }; val pat = core.getOrElse(2) { 0 }
            ((maj * 100 + min) * 100 + pat) * 1000 + fix
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = false
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    // SAF 本地挂载：DocumentFile 递归本地树（v16 E4）
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("com.google.zxing:core:3.5.3")
    // CameraX 1.4.1：与 compileSdk 35 / AGP 8.7.2 / Kotlin 2.0.21 兼容，扫码实时解码
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation(project(":core-domain"))
    implementation(project(":core-data"))
    implementation(project(":core-player"))
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.media3:media3-ui:1.5.0")
    implementation("dev.chrisbanes.haze:haze:1.6.10")
}
