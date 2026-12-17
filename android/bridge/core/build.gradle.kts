plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.barebone.bridge.core"
    compileSdk = 35
    defaultConfig { minSdk = 30 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    api("androidx.core:core-ktx:1.15.0")
    // ComponentActivity and activity results, for the small screens bridge modules own (pickers, permission asks).
    api("androidx.activity:activity-ktx:1.9.3")
    // MediaSessionCompat and MediaStyle notifications (AppForegroundService). 1.8.0 would pull kotlin-stdlib 2.1.
    api("androidx.media:media:1.7.1")
    api("androidx.room:room-common:2.6.1")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
