plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":engine:api"))
    implementation(project(":adb"))
    testImplementation(libs.coroutines.test)
}
