plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:model"))
    api(libs.coroutines.core)
    implementation(libs.commons.compress)
    implementation(libs.jna.platform)
    testImplementation(libs.coroutines.test)
}
