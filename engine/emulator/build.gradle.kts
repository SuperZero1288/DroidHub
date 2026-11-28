plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":engine:api"))
    implementation(project(":adb"))
    implementation(libs.grpc.okhttp)
    implementation(libs.grpc.stub)
    testImplementation(libs.coroutines.test)
}
