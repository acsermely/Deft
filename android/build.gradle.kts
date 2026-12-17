plugins {
    id("com.android.application") version "8.7.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.27" apply false
}

// Bridge library modules have no instrumented tests, and their manifests use the app's resources
// (string/app_name, mipmap/ic_launcher) that only resolve once merged into :app. Their androidTest
// APKs would be linked on their own and fail in AAPT, so the variant is off unless a module grows
// an src/androidTest folder.
subprojects {
    plugins.withId("com.android.library") {
        if (!file("src/androidTest").exists()) {
            extensions.configure<com.android.build.api.variant.LibraryAndroidComponentsExtension> {
                beforeVariants { it.androidTest.enable = false }
            }
        }
    }
}
