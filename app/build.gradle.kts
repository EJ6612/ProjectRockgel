plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("com.google.devtools.ksp")
    kotlin("plugin.serialization") version "2.4.21"
}

android {
    namespace = "dev.ej6612.projectrockgel"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "dev.ej6612.projectrockgel"
        // SRS 1.2.1: runs on Android 9 Pie (API 28) and later.
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    // Stores the profile (names, wedding date) and app settings (theme).
    implementation(libs.androidx.datastore.preferences)
    // The emoji picker for category and vendor emojis.
    implementation(libs.androidx.emoji2.emojipicker)
    // Runs automatic backups on a schedule (SRS 7.1).
    implementation(libs.androidx.work.runtime.ktx)
    // Shows and scans the QR code that pairs partners' phones for sync.
    implementation(libs.zxing.android.embedded)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Writes and reads the JSON inside backup files (SRS 7).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    // Room
    val room_version = "2.8.5"
    implementation("androidx.room:room-runtime:$room_version")
    ksp("androidx.room:room-compiler:$room_version")

    // optional - Test helpers
    testImplementation("androidx.room:room-testing:${room_version}")

    // optional - Kotlin Extensions and Coroutines support for Room
    implementation("androidx.room:room-ktx:${room_version}")
}