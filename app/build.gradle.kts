plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.iris.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.iris.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "0.4"
    }
    // Produce one installable APK per device architecture instead of bundling four
    // copies of the ARCore, MediaPipe, and ML Kit native libraries in every APK.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.ar:core:1.46.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
}
