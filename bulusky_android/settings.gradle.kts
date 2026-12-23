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
