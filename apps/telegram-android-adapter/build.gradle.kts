import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.library")
}

// The Telegram root build supplies the Kotlin Android plugin; apply it imperatively
// to avoid resolving a second plugin version in the included build.
apply(plugin = "org.jetbrains.kotlin.android")

android {
    namespace = "com.zxergram.adapter"
    compileSdk = 36

    defaultConfig {
        minSdk = 23
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Reuse the pinned Telegram Android UI widgets; ZXERGRAM data stays in its own models.
    implementation(project(":TMessagesProj"))
    // RecyclerListView exposes AndroidX RecyclerView types in its public API.
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
