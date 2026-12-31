pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "BuluskyTV"
include(":core-domain")
include(":core-data")
include(":core-player")
include(":app-mobile")
include(":app-tv")
include(":macrobenchmark")
// TVBUS 阶段0模拟组件：仅内部验收构建，永不随正式版分发/打包进主程序。
include(":app-tvbus-mock")
