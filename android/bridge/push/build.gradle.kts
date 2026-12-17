plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.barebone.bridge.push"
    compileSdk = 35
    defaultConfig { minSdk = 30 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":bridge:core"))
    // UnifiedPush (push without Google). 3.x pulls Tink 1.17 (clashes with
    // security-crypto's tink-android) and 3.1+ Kotlin 2.2+ stdlib; 2.5.0 depends on kotlin-stdlib only.
    implementation("org.unifiedpush.android:connector:2.5.0")
    testImplementation("junit:junit:4.13.2")
}
