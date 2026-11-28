plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":core:catalog"))
    api(project(":core:download"))
    api(project(":engine:api"))
    api(project(":engine:emulator"))
    api(project(":engine:qemu"))
    api(project(":adb"))
    implementation(libs.commons.compress)
    testImplementation(libs.coroutines.test)
}
