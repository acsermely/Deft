plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.barebone.bridge.develop"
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
    // Search, glob, ranged reads and unique-match edits are the files module's FilesText over a node tree; a build that
    // lists `develop` in app/bridge/modules.txt lists `files` too (it always does: files is a core part of the bridge).
    implementation(project(":bridge:files"))
    testImplementation("junit:junit:4.13.2")
}
