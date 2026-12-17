pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Barebone"
include(":app")

// Bridge modules: every directory under bridge/ with a build.gradle.kts is a Gradle module (:bridge:<dir>).
// Which of them the app contains is decided by app/bridge/modules.txt (read by app/build.gradle.kts).
file("bridge").listFiles()
    ?.filter { File(it, "build.gradle.kts").isFile }
    ?.sortedBy { it.name }
    ?.forEach { include(":bridge:${it.name}") }
