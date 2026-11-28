// app：LanCam 演示壳（D-012），纯 Kotlin + 零 AndroidX
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.lancam.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "org.lancam.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation(project(":lan-stream-sdk"))
    // 二维码扫描（仅 core，无 AndroidX Camera 依赖）
    implementation("com.google.zxing:core:3.5.3")
    // 纯 JVM 单测（PairUrlParser / YuvLuminanceSampler）
    testImplementation("junit:junit:4.13.2")
}
