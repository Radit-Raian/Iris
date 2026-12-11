plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun quotedBuildConfig(value: String) = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
val irisAiBaseUrl = providers.gradleProperty("irisAiBaseUrl").orElse("").get()
val firebaseAppId = providers.gradleProperty("firebaseAppId").orElse("").get()
val firebaseApiKey = providers.gradleProperty("firebaseApiKey").orElse("").get()
val firebaseProjectId = providers.gradleProperty("firebaseProjectId").orElse("").get()
val googleMapsApiKey = providers.gradleProperty("irisGoogleMapsApiKey").orElse("").get()

android {
    namespace = "com.iris.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.iris.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "0.4"
        buildConfigField("String", "IRIS_AI_BASE_URL", quotedBuildConfig(irisAiBaseUrl))
        buildConfigField("String", "FIREBASE_APP_ID", quotedBuildConfig(firebaseAppId))
        buildConfigField("String", "FIREBASE_API_KEY", quotedBuildConfig(firebaseApiKey))
        buildConfigField("String", "FIREBASE_PROJECT_ID", quotedBuildConfig(firebaseProjectId))
        buildConfigField("String", "GOOGLE_MAPS_API_KEY", quotedBuildConfig(googleMapsApiKey))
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
    buildFeatures { buildConfig = true }
}
dependencies {
    implementation("com.google.ar:core:1.46.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-appcheck")
    implementation("com.google.firebase:firebase-appcheck-playintegrity")
    implementation("com.google.firebase:firebase-appcheck-debug")
}
