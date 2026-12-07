plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.tgmx.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zxergram.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        buildConfigField("String", "ZXERGRAM_API_BASE_URL", "\"" + (System.getenv("ZXERGRAM_API_BASE_URL") ?: "https://api.example.invalid/") + "\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"" + (System.getenv("FIREBASE_API_KEY") ?: "") + "\"")
        buildConfigField("String", "FIREBASE_APP_ID", "\"" + (System.getenv("FIREBASE_APP_ID") ?: "") + "\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"" + (System.getenv("FIREBASE_PROJECT_ID") ?: "") + "\"")
        buildConfigField("String", "FIREBASE_SENDER_ID", "\"" + (System.getenv("FIREBASE_SENDER_ID") ?: "") + "\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":telegram-android-adapter"))
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    implementation("com.google.firebase:firebase-messaging:24.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
