// LanCam Android 工程设置
// 零 AndroidX（D-012）：不设置 android.useAndroidX，不引入任何 AndroidX 依赖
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

rootProject.name = "lancam-android"

include(":lan-stream-sdk")
include(":app")
