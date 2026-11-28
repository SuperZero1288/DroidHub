pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

plugins {
    // Provisions the JDK 21 toolchain automatically so contributors don't need a matching local JDK.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "DroidHub"

include(
    ":core:model",
    ":core:platform",
    ":core:catalog",
    ":core:download",
    ":engine:api",
    ":engine:emulator",
    ":engine:qemu",
    ":adb",
    ":services",
    ":app",
)
