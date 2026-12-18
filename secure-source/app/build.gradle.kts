plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jarvis.personal"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvis.personal.hybrid"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "3.1"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("/META-INF/AL2.0", "/META-INF/LGPL2.1")
        }
    }
}

dependencies {
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    implementation("com.github.csukuangfj.piper-phonemize:piper-phonemize:v1.6.1")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("org.apache.commons:commons-compress:1.27.1")
}
