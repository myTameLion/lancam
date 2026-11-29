// lan-stream-sdk：推流 SDK（D-012），纯 Kotlin、零 AndroidX
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.lancam.stream"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        // SDK 独立构建时 lint 不阻断
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // WebRTC：getstream 重打包版（含 libwebrtc 原生库），H.264 High Profile 支持
    api("io.getstream:stream-webrtc-android:1.3.10")
    // 信令 WebSocket
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // JVM 单测（TierSelector/SizeSelector/FpsRangePicker/LanCamConfig）
    testImplementation("junit:junit:4.13.2")
    // 真 org.json 实现：android.jar 里的 org.json 是抛异常的 stub，
    // 单测 classpath 挂真实现后 SignalMessages 编解码可直接 JVM 测试（无需 Robolectric）
    testImplementation("org.json:json:20240303")
}
