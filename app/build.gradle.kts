import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    compilerOptions {
        // Material 3 Expressive is only published as an experimental API.
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
}

val ffmpegPlatform: String? = run {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch").let { it == "aarch64" || it == "arm64" }
    when {
        os.startsWith("windows") -> if (arm) null else "windows-x86_64"
        os.startsWith("mac") -> if (arm) "macosx-arm64" else "macosx-x86_64"
        else -> if (arm) "linux-arm64" else "linux-x86_64"
    }
}

dependencies {
    implementation(project(":services"))
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.coroutines.swing)
    implementation(libs.jna.platform)
    implementation(libs.material.color.utilities)
    implementation(libs.javacpp)
    implementation(libs.ffmpeg)
    // Only this OS's native libraries go into its installer. Windows on ARM has none published, so mirroring says
    // it isn't available there instead.
    ffmpegPlatform?.let { platform ->
        runtimeOnly(variantOf(libs.javacpp) { classifier(platform) })
        runtimeOnly(variantOf(libs.ffmpeg) { classifier(platform) })
    }
    testImplementation(libs.coroutines.test)
    testImplementation(libs.compose.ui.test)
}

// ---- Leaner app: only what's used of the two biggest libraries goes into it ----
//
// The extended icon set is about 36 MB, of which the app uses a few dozen icons, and FFmpeg's native libraries include
// formats, filters and devices that mirroring never loads. Both are cut down to what's used, for the installers and for
// the tests too, so the tests catch anything cut that's still needed. `run` keeps the full libraries.

val runtimeJars: Configuration = configurations.getByName("runtimeClasspath")
fun isIconsJar(file: File) = file.name.startsWith("material-icons-extended")
fun isFfmpegNativeJar(file: File) = ffmpegPlatform != null && file.name.startsWith("ffmpeg-") && file.name.contains(ffmpegPlatform)

/** Icons the compiled app refers to, as class names such as `androidx/compose/material/icons/outlined/AddKt`. */
val usedIconClasses: Set<String> by lazy {
    val reference = Regex("""androidx/compose/material/icons/[a-z]+(?:/[a-z]+)?/[A-Za-z0-9_]+Kt""")
    sourceSets.main.get().output.classesDirs.asFileTree.matching { include("**/*.class") }.files
        .flatMap { file -> reference.findAll(file.readText(Charsets.ISO_8859_1)).map { it.value }.toList() }
        .toSet()
}

val slimIcons = tasks.register<Jar>("slimIcons") {
    description = "Keeps only the icons the app uses from the extended icon set."
    inputs.files(sourceSets.main.get().output.classesDirs)
    destinationDirectory.set(layout.buildDirectory.dir("slim"))
    archiveFileName.set("material-icons-extended-used.jar")
    inputs.files(runtimeJars.filter(::isIconsJar))
    from({ runtimeJars.filter(::isIconsJar).map { zipTree(it) } }) {
        include { element ->
            val path = element.relativePath.pathString
            element.isDirectory || path.startsWith("META-INF/") ||
                (path.endsWith(".class") && path.removeSuffix(".class").substringBefore('$') in usedIconClasses)
        }
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

/** Mirroring decodes H.264 with avcodec and converts colours with swscale; avcodec needs swresample and avutil. */
val unusedFfmpeg = listOf("avformat", "avfilter", "avdevice", "postproc", "ffmpeg", "ffprobe")

val slimFfmpeg = tasks.register<Jar>("slimFfmpeg") {
    description = "Leaves out the FFmpeg libraries and programs mirroring never loads."
    destinationDirectory.set(layout.buildDirectory.dir("slim"))
    archiveFileName.set("ffmpeg-${ffmpegPlatform ?: "none"}-decoder.jar")
    inputs.files(runtimeJars.filter(::isFfmpegNativeJar))
    from({ runtimeJars.filter(::isFfmpegNativeJar).map { zipTree(it) } }) {
        // Files only: the libraries (avformat-62.dll, libavformat.so.62, jniavformat.dll, ffmpeg.exe…) and the
        // native-image settings kept in a folder named after each (META-INF/native-image/<platform>/jniavformat/…).
        exclude { element ->
            val segments = element.relativePath.segments
            val name = segments.last().lowercase()
            val folder = segments.getOrNull(segments.size - 2)?.lowercase().orEmpty()
            !element.isDirectory && unusedFfmpeg.any { lib ->
                name.startsWith(lib) || name.startsWith("lib$lib") || name.startsWith("jni$lib") ||
                    (segments.first() == "META-INF" && (folder == lib || folder == "jni$lib"))
            }
        }
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

/** The runtime classpath with the two cut-down jars in place of the full ones. */
val slimRuntime: FileCollection = files(
    runtimeJars.filter { !isIconsJar(it) && !isFfmpegNativeJar(it) },
    slimIcons,
    if (ffmpegPlatform != null) slimFfmpeg else files(),
)

tasks.withType<Test>().configureEach {
    classpath = sourceSets.test.get().output + sourceSets.main.get().output + slimRuntime +
        configurations.getByName("testRuntimeClasspath").filter { !isIconsJar(it) && !isFfmpegNativeJar(it) }
}

// ---- Windows setup: one file, DroidHub-Setup-<version>.exe ----
//
// The setup is the app itself started with --setup, so it looks and moves like the app. A small launcher, compiled
// with the C# compiler that comes with Windows, carries the app folder as a ZIP behind itself, unpacks it to a temporary
// folder, runs it and cleans up. See packaging/setup/DroidHubSetup.cs.
/** The name users see. A working title: the code keeps dev.droidhub, and AppIdentity.NAME must match this. */
val appDisplayName = "DroidHub"
val isWindowsHost = System.getProperty("os.name").startsWith("Windows")
val setupWork = layout.buildDirectory.dir("setup")

val compileSetupLauncher = tasks.register<Exec>("compileSetupLauncher") {
    onlyIf { isWindowsHost }
    val source = file("packaging/setup/DroidHubSetup.cs")
    val manifest = file("packaging/setup/DroidHubSetup.manifest")
    val icon = file("packaging/icon.ico")
    val output = setupWork.get().file("launcher.exe").asFile
    inputs.files(source, manifest, icon)
    outputs.file(output)
    // The 64-bit compiler where there is one, else the 32-bit one; either builds a launcher that runs natively anywhere.
    val csc = listOf("Framework64", "Framework").map { File(System.getenv("WINDIR") ?: "C:\\Windows", "Microsoft.NET\\$it\\v4.0.30319\\csc.exe") }
        .firstOrNull { it.isFile } ?: File(System.getenv("WINDIR") ?: "C:\\Windows", "Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe")
    doFirst {
        check(csc.isFile) { "The .NET Framework 4 C# compiler isn't at $csc" }
        output.parentFile.mkdirs()
    }
    commandLine(
        csc, "/nologo", "/codepage:65001", "/target:winexe", "/optimize+", "/out:$output",
        "/win32icon:$icon", "/win32manifest:$manifest",
        "/reference:System.IO.Compression.dll", "/reference:System.IO.Compression.FileSystem.dll",
        "/reference:System.Windows.Forms.dll", "/reference:System.Drawing.dll",
        source,
    )
}

tasks.register("packageSetup") {
    group = "compose desktop"
    description = "Builds the single-file Windows setup."
    onlyIf { isWindowsHost }
    dependsOn("createDistributable", compileSetupLauncher)
    val version = project.version.toString()
    val appName = appDisplayName
    val appDir = layout.buildDirectory.dir("installers/$version/main/app/$appName")
    val output = layout.buildDirectory.file("installers/$version/main/setup/$appName-Setup-$version.exe")
    outputs.file(output)
    doLast {
        val app = appDir.get().asFile
        check(File(app, "$appName.exe").isFile) { "No app image in $app" }
        val target = output.get().asFile.apply { parentFile.mkdirs() }
        val launcher = setupWork.get().file("launcher.exe").asFile.readBytes()
        target.outputStream().buffered().use { out ->
            out.write(launcher)
            // Everything after the launcher is a ZIP whose entries start with "<app name>/".
            val zip = ZipOutputStream(out)
            app.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { file: File ->
                zip.putNextEntry(ZipEntry("$appName/" + file.relativeTo(app).invariantSeparatorsPath))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            zip.finish()
            zip.flush()
            val trailer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            trailer.putLong(launcher.size.toLong())
            trailer.put("DLSETUP1".toByteArray(Charsets.US_ASCII))
            out.write(trailer.array())
        }
        logger.lifecycle("The setup is written to $target")
    }
}

// The setup shows the app's licence, so it travels inside the app.
tasks.processResources {
    from(rootProject.file("LICENSE")) { into("droidhub") }
}

tasks.withType<Test>().configureEach {
    // Forwarded so `-Ddroidhub.render.dir=<dir>` makes UiRenderTest write PNGs from the live catalog.
    systemProperty("droidhub.render.dir", System.getProperty("droidhub.render.dir") ?: "")
    outputs.upToDateWhen { System.getProperty("droidhub.render.dir").isNullOrBlank() }
}

// Use the JDK 21 toolchain as the bundled runtime so installers don't depend on the developer's default JDK.
val packagingLauncher = javaToolchains.launcherFor {
    languageVersion.set(JavaLanguageVersion.of(21))
}

compose.desktop {
    application {
        // The app's own jar and the cut-down runtime above, rather than the full runtime classpath.
        disableDefaultConfiguration()
        fromFiles(tasks.jar, slimRuntime)
        mainJar.set(tasks.jar.flatMap { it.archiveFile })
        dependsOn(tasks.jar.get(), slimIcons.get(), slimFfmpeg.get())
        mainClass = "dev.droidhub.app.MainKt"
        javaHome = packagingLauncher.get().metadata.installationPath.asFile.absolutePath

        jvmArgs += listOf(
            "-Dfile.encoding=UTF-8",
            "-Dsun.stdout.encoding=UTF-8",
            "-Dcompose.interop.blending=false",
            "-Ddroidhub.version=${project.version}",
        )

        nativeDistributions {
            // jpackage cannot cross-compile: each format must be built on its own OS (see docs/PACKAGING.md).
            targetFormats(
                TargetFormat.Exe,
                TargetFormat.Msi,
                TargetFormat.Dmg,
                TargetFormat.Deb,
                TargetFormat.Rpm,
                TargetFormat.AppImage,
            )
            // One folder per version: building must not fail because an earlier installer is open or still running.
            outputBaseDir.set(layout.buildDirectory.dir("installers/${project.version}"))
            // The upgrade check uses a separate product name, so it can't touch a real installation (see scripts/).
            packageName = findProperty("droidhub.packageName") as String? ?: appDisplayName
            packageVersion = project.version.toString()
            description = "Android virtual device manager"
            vendor = appDisplayName
            copyright = "Copyright (c) $appDisplayName contributors"
            licenseFile.set(rootProject.file("LICENSE"))
            modules("java.net.http", "java.sql", "jdk.unsupported", "java.naming", "jdk.crypto.ec", "java.management")

            windows {
                iconFile.set(project.file("packaging/icon.ico"))
                val upgradeCheck = hasProperty("droidhub.upgradeUuid")
                menu = !upgradeCheck
                menuGroup = appDisplayName
                shortcut = !upgradeCheck
                // jpackage's uninstaller deletes the whole install folder, including files it didn't install, and an
                // update uninstalls the previous version. A free choice of folder could cost a user anything in it.
                dirChooser = false
                perUserInstall = true
                // Must never change: it's how Windows Installer recognizes an installed DroidHub (or DroidLab, its earlier name) as the same product.
                upgradeUuid = findProperty("droidhub.upgradeUuid") as String? ?: "6f2a7a1e-3b84-4d0e-9d56-4c1b7f0e2a10"
                // For the same reason the program must stay out of %LOCALAPPDATA%\DroidHub, which holds images and
                // devices. A single folder name, because WiX fails on a nested --install-dir such as Programs\DroidHub.
                installationPath = findProperty("droidhub.installPath") as String? ?: "${appDisplayName}App"
            }
            macOS {
                iconFile.set(project.file("packaging/icon.icns"))
                bundleID = "dev.droidhub.app"
                // DMG versions must not start with 0.
                packageVersion = project.version.toString().replaceFirst(Regex("""^0\."""), "1.")
                appCategory = "public.app-category.developer-tools"
            }
            linux {
                iconFile.set(project.file("packaging/icon.png"))
                packageName = appDisplayName.lowercase()
                appCategory = "Development"
                menuGroup = "Development"
                shortcut = true
            }
        }

        buildTypes.release.proguard {
            // Compose + reflection-heavy serializers: keep packaging predictable, jpackage still trims the JRE.
            isEnabled.set(false)
        }
    }
}
