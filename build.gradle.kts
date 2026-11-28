import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.compose) apply false
}

/**
 * Windows Installer only replaces an installed copy with a strictly newer version, and it compares just the first
 * three fields. So each installer gets its own build number, and packaging advances it. CI passes
 * -Pdroidhub.build=<run number>, because a counter in a checkout wouldn't advance between runs.
 */
val buildNumberFile = file("gradle/build-number.txt")
val isPackaging = gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("package") }
val buildNumber: Int = (findProperty("droidhub.build") as String?)?.toInt() ?: run {
    val current = buildNumberFile.readText().trim().toInt()
    if (isPackaging) (current + 1).also { buildNumberFile.writeText("$it\n") } else current
}
require(buildNumber in 0..65535) { "Windows Installer allows build numbers up to 65535, got $buildNumber" }

subprojects {
    group = "dev.droidhub"
    version = "${rootProject.property("droidhub.version")}.$buildNumber"

    // Shared conventions: every Kotlin module targets the same JDK and uses JUnit 5.
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        extensions.configure<KotlinJvmProjectExtension> {
            jvmToolchain(21)
            compilerOptions {
                allWarningsAsErrors.set(false)
                freeCompilerArgs.add("-Xjsr305=strict")
            }
        }

        val catalog = rootProject.extensions.getByType<VersionCatalogsExtension>().named("libs")
        dependencies {
            add("testImplementation", catalog.findLibrary("kotlin-test").get())
            add("testImplementation", platform(catalog.findLibrary("junit-bom").get()))
            add("testRuntimeOnly", catalog.findLibrary("junit-launcher").get())
        }

        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            // Live checks are opt-in: -Ddroidhub.e2e=true runs tests that use the real emulator and network.
            System.getProperties().stringPropertyNames().filter { it.startsWith("droidhub.") }.forEach { key ->
                systemProperty(key, System.getProperty(key))
            }
            if (System.getProperty("droidhub.e2e") != null) outputs.upToDateWhen { false }
            testLogging {
                events("failed", "skipped")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
}
