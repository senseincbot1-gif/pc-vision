plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pcvision.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pcvision.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "5.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += "task"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")

    // CameraX for live passthrough & hand-tracking frames
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")

    // MediaPipe Hand Landmarker (on-device camera hand tracking, no ARCore required)
    implementation("com.google.mediapipe:tasks-vision:0.10.26")

    // OkHttp WebSocket for low-latency PC screen stream & mouse events
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
