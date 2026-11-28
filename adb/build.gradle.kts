plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":core:platform"))
    testImplementation(libs.coroutines.test)
}
