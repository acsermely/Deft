import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "app.barebone"
    compileSdk = 35

    // assets/agent/skills holds the generated docs of the hosted web Agent (copied by scripts/build-agent-skills.ts);
    // the launcher never reads them. The rest is Android's own default list, which setting a pattern replaces.
    androidResources {
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~:!skills"
    }

    defaultConfig {
        applicationId = "app.barebone"
        minSdk = 30
        targetSdk = 35
        versionCode = 10
        versionName = "0.3.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Account type and sync authority follow the applicationId (each build type has its own);
        // set per variant in androidComponents below.
    }

    // Release signing reads git-ignored android/local.properties (or env vars of the same name in
    // capitals, dots as underscores). Without them the release APK is built unsigned, as before.
    val localProps = Properties().apply {
        rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
    }
    fun signingProp(name: String): String? =
        localProps.getProperty(name) ?: System.getenv(name.uppercase().replace('.', '_'))
    val releaseStore = signingProp("barebone.release.storeFile")
    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = signingProp("barebone.release.storePassword")
                keyAlias = signingProp("barebone.release.keyAlias") ?: "deft" // alias inside the existing release keystore (kept from the old name)
                keyPassword = signingProp("barebone.release.keyPassword") ?: signingProp("barebone.release.storePassword")
            }
        }
    }

    buildTypes {
        release {
            if (releaseStore != null) signingConfig = signingConfigs.getByName("release")
            buildConfigField("String", "UPDATE_SITE", "\"https://barebone.dev\"")
            // R8 drops unused code (most of material-icons-extended) and unused resources.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            // No updates, except in a test of them: -Pbarebone.updateSite=<address>.
            buildConfigField("String", "UPDATE_SITE", "\"${providers.gradleProperty("barebone.updateSite").getOrElse("")}\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1,NOTICE.md,LICENSE.md,NOTICE.txt,LICENSE.txt}"
        }
    }
}

androidComponents {
    onVariants { variant ->
        // app.barebone / app.barebone.debug; BareboneAccounts.accountType must match.
        val appId = variant.applicationId.get()
        variant.resValues.put(
            variant.makeResValueKey("string", "fl_account_type"),
            com.android.build.api.variant.ResValue("$appId.account"),
        )
        variant.resValues.put(
            variant.makeResValueKey("string", "fl_sync_authority"),
            com.android.build.api.variant.ResValue("$appId.sync"),
        )
    }
}

// The bridge modules this build contains (android/bridge/<name>/): one name per line in bridge/modules.txt, which
// scripts/build-bridge-docs.ts reads too, so the Gradle dependencies, the merged catalog, the merged manifest and the
// generated agent docs all follow the same list. A module that is not listed adds no permission and no catalog entry.
val bridgeModules: List<String> = file("bridge/modules.txt").readLines()
    .map { it.substringBefore('#').trim() }
    .filter { it.isNotEmpty() }

// app.barebone.BridgeProviders: one provider instance per bridge module in the list (core's and the launcher's own included), generated so the
// registry never needs reflection over the dependency list. A provider is app.barebone.bridge.<name_with_underscores>.<Name>Provider.
abstract class GenerateBridgeProviders : DefaultTask() {
    @get:Input
    abstract val modules: ListProperty<String>

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun generate() {
        fun camel(name: String) = name.split("-").joinToString("") { it.replaceFirstChar(Char::uppercase) }
        val providers = listOf("app.barebone.bridge.CoreProvider", "app.barebone.LauncherProvider") +
            modules.get().sorted().map { "app.barebone.bridge.${it.replace('-', '_')}.${camel(it)}Provider" }
        val file = outDir.get().file("app/barebone/BridgeProviders.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            "// GENERATED by app/build.gradle.kts from app/bridge/modules.txt. Do not edit.\npackage app.barebone\n\n" +
                "object BridgeProviders {\n    @JvmField\n    val all: List<app.barebone.bridge.BridgeModuleProvider> = listOf(\n" +
                providers.joinToString("") { "        $it(),\n" } + "    )\n}\n",
        )
    }
}

val generateBridgeProviders = tasks.register<GenerateBridgeProviders>("generateBridgeProviders") {
    modules.set(bridgeModules)
    outDir.set(layout.buildDirectory.dir("generated/bridgeProviders"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.java?.addGeneratedSourceDirectory(generateBridgeProviders, GenerateBridgeProviders::outDir)
    }
}

dependencies {
    implementation(project(":bridge:core"))
    bridgeModules.forEach { implementation(project(":bridge:$it")) }

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.webkit:webkit:1.14.0")
    // Custom Tab for sign-in pages.
    implementation("androidx.browser:browser:1.8.0")
    // `periodic:N` background triggers. 2.11+ pulls Room 2.7 and Kotlin 2.1 stdlib.
    implementation("androidx.work:work-runtime-ktx:2.10.5")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.biometric:biometric:1.1.0")
    // biometric pulls fragment 1.2.5; activity-result APIs need 1.3+ (lint InvalidFragmentVersionForActivityResult).
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    // Sideloaded installs get no Play cloud profiles, so the APK carries its own baseline profile
    // (src/main/baseline-prof.txt, merged with the libraries' profiles) and this library installs it
    // on first launch, ahead of the first cold start, instead of waiting for background JIT.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.1")
    testImplementation("junit:junit:4.13.2")
}

val copyBareboneBridge = tasks.register<Copy>("copyBareboneBridge") {
    from(rootProject.projectDir.resolve("../samples/barebone-bridge.js"))
    into(layout.projectDirectory.dir("src/main/assets/bridge"))
}
tasks.named("preBuild").configure {
    dependsOn(copyBareboneBridge)
}
