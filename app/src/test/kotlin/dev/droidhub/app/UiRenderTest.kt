package dev.droidhub.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.droidhub.app.ui.CatalogPage
import dev.droidhub.app.ui.OsLogo
import dev.droidhub.catalog.OsFamily
import dev.droidhub.app.ui.CreateDeviceDialog
import dev.droidhub.app.ui.CreateDeviceRequest
import dev.droidhub.app.ui.DroidHubApp
import dev.droidhub.app.ui.DroidHubTheme
import dev.droidhub.app.ui.ImagePickerDialog
import dev.droidhub.app.ui.LocalAppUi
import dev.droidhub.app.ui.Page
import dev.droidhub.app.ui.WindowChrome
import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.catalog.CategoryCatalogs
import dev.droidhub.catalog.ImageRecommender
import dev.droidhub.catalog.SdkArchive
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.engine.EngineStatus
import dev.droidhub.engine.VirtualizationEngine
import dev.droidhub.model.Abi
import dev.droidhub.model.AppLanguage
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.StoragePaths
import dev.droidhub.model.SystemImage
import dev.droidhub.model.ThemeMode
import dev.droidhub.model.TriState
import dev.droidhub.platform.AcceleratorStatus
import dev.droidhub.platform.AppJson
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.PlatformNote
import dev.droidhub.platform.ProcessInUse
import dev.droidhub.services.DroidHub
import dev.droidhub.services.toolTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import org.jetbrains.skia.EncodedImageFormat
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertTrue

/** Real OS backend, but with storage in a temp folder so tests never touch the user's own data. */
private class IsolatedBackend(root: Path, val holding: List<ProcessInUse>? = null, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
    override fun processesUsing(folder: Path) = holding ?: emptyList()
    override val locations = DefaultLocations(
        config = root.resolve("config"),
        data = root.resolve("data"),
        cache = root.resolve("cache"),
        logs = root.resolve("logs"),
        androidSdkCandidates = delegate.locations.androidSdkCandidates,
        externalAvdHome = root.resolve("no-avds"),
    )
}

/**
 * Composes every page headlessly. By default it just proves each page renders without an exception.
 * With -Ddroidhub.render.dir=<dir> it also fetches the live catalog and writes PNGs for visual review.
 */
class UiRenderTest {
    /** An app that isn't installed, so the setup shows its first-install state. Nothing is ever installed. */
    private class NotInstalled(override val installDir: Path) : dev.droidhub.platform.AppInstaller {
        override fun installed(): dev.droidhub.platform.InstalledApp? = null
        override fun runningCopies() = emptyList<ProcessInUse>()
        override fun hasDesktopShortcut() = false
        override suspend fun install(payload: Path, version: String, desktopShortcut: Boolean, onStep: (dev.droidhub.platform.AppInstallStep, Float?) -> Unit) = error("not in a render")
        override suspend fun uninstall() = error("not in a render")
        override fun stageForUninstall() = installDir
        override fun removeAfterExit(folder: Path) = Unit
        override fun launchInstalled() = Unit
    }

    @Test
    fun `the setup and the uninstaller render in both themes`() = runBlocking<Unit> {
        val dir = System.getProperty("droidhub.render.dir")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val root = Files.createTempDirectory("droidhub-ui-setup")
        val lab = DroidHub(IsolatedBackend(root), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        lab.updateSettings { it.copy(initialSetupDone = true) }
        if (dir != null) {
            // The real tools on this PC and the real catalog, read only, so the rows show real states.
            lab.startForSetup()
            withTimeoutOrNull(60_000) { lab.catalog.first { !it.refreshing && it.snapshot.tools.isNotEmpty() } }
            withTimeoutOrNull(30_000) { lab.qemuSetup.state.first { it.verification != null || it.planError != null } }
        }
        val installer = NotInstalled(root.resolve("program"))
        for (theme in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            lab.updateSettings { it.copy(theme = theme, language = AppLanguage.JA) }
            val controller = dev.droidhub.app.ui.SetupController(lab, installer, root.resolve("payload"), "0.3.1")
            for ((name, content) in listOf<Pair<String, @Composable () -> Unit>>(
                "setup" to { dev.droidhub.app.ui.SetupScreen(controller, chrome = null, onLaunch = {}, onClose = {}) },
                "uninstall" to { dev.droidhub.app.ui.UninstallScreen(lab, installer, chrome = null, onClose = {}) },
            )) {
                val scene = ImageComposeScene(if (name == "setup") 740 else 680, if (name == "setup") 576 else 456, Density(1f), content = content)
                try {
                    // Long enough for the rows to have come in one after another.
                    (0..90).forEach { scene.render(it * 16_000_000L) }
                    val image = scene.render(2_000_000_000L)
                    if (dir != null) dir.resolve("$name-${theme.name.lowercase()}.png").writeBytes(requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes)
                } finally {
                    scene.close()
                }
            }
        }
    }

    @Test
    fun `every page of the first-start setup renders`() = runBlocking<Unit> {
        val dir = System.getProperty("droidhub.render.dir")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val lab = DroidHub(IsolatedBackend(Files.createTempDirectory("droidhub-ui-first")), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        for (theme in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            lab.updateSettings { it.copy(theme = theme, language = AppLanguage.JA) }
            for (step in dev.droidhub.app.ui.InitialSetupStep.entries) {
                val scene = ImageComposeScene(1180, 760, Density(1f)) {
                    dev.droidhub.app.ui.DroidHubTheme(theme, AppLanguage.JA) {
                        androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer) {
                            dev.droidhub.app.ui.InitialSetup(lab, topInset = 8.dp, startAt = step) {}
                        }
                    }
                }
                try {
                    (0..60).forEach { scene.render(it * 16_000_000L) }
                    val image = scene.render(2_000_000_000L)
                    assertTrue(image.width == 1180)
                    if (dir != null) dir.resolve("first-${step.ordinal + 1}-${step.name.lowercase()}-${theme.name.lowercase()}.png").writeBytes(requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes)
                } finally {
                    scene.close()
                }
            }
        }
    }

    private fun render(lab: DroidHub, page: Page, out: Path?, name: String, width: Int = 1360, height: Int = 880) {
        val scene = ImageComposeScene(width, height, Density(1f)) { DroidHubApp(lab, initialPage = page) }
        try {
            repeat(4) { scene.render(it * 16_000_000L) }
            val image = scene.render(100_000_000L)
            assertTrue(image.width == width)
            if (out != null) {
                val data = requireNotNull(image.encodeToData(EncodedImageFormat.PNG))
                out.resolve("$name.png").writeBytes(data.bytes)
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun `a failed install renders on the same card as the download`() = runBlocking<Unit> {
        val dir = System.getProperty("droidhub.render.dir")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val root = Files.createTempDirectory("droidhub-ui-transfer")
        val sdk = root.resolve("sdk")
        sdk.resolve("emulator").createDirectories().resolve("old-file").writeText("old")
        val zip = root.resolve("emulator.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use { z ->
            z.putNextEntry(ZipEntry("emulator/source.properties"))
            z.write("Pkg.Revision=37.2.13\n".toByteArray())
            z.closeEntry()
        }
        val failed = DownloadTask("t1", "Android Emulator", "http://127.0.0.1:1/e.zip", zip.toString(), toolTag("emulator"), DownloadState.COMPLETED, totalBytes = 455344678, downloadedBytes = 455344678, verified = true)
        val running = DownloadTask("t2", "Google Play Intel x86_64 Atom System Image", "http://127.0.0.1:1/i.zip", root.resolve("i.zip").toString(), "img", DownloadState.PAUSED, totalBytes = 2_200_000_000, downloadedBytes = 900_000_000)
        val tool = SdkToolPackage("emulator", "Android Emulator", "37.2.13", ReleaseChannel.STABLE, SdkArchive("http://127.0.0.1:1/e.zip", 1, null), null)
        root.resolve("config").createDirectories().resolve("downloads.json").writeText(AppJson.encodeToString(ListSerializer(DownloadTask.serializer()), listOf(failed, running)))
        root.resolve("cache").createDirectories().resolve("catalog.json").writeText(AppJson.encodeToString(CatalogSnapshot.serializer(), CatalogSnapshot(1, emptyList(), tools = listOf(tool))))
        val holder = ProcessInUse(40480, "qemu-system-x86_64.exe", "C:\\Users\\example\\AppData\\Local\\Android\\Sdk\\emulator\\qemu\\windows-x86_64\\qemu-system-x86_64.exe")
        var version = "37.1.11.0"
        val lab = DroidHub(IsolatedBackend(root, listOf(holder)), CoroutineScope(SupervisorJob() + Dispatchers.Default)) { real ->
            if (real.kind != EngineKind.GOOGLE_EMULATOR) real
            else object : VirtualizationEngine by real {
                override suspend fun probe() = EngineStatus(real.kind, available = true, version = version)
            }
        }
        lab.updateSettings { it.copy(initialSetupDone = true) }
        lab.updateSettings { it.copy(language = AppLanguage.JA, theme = ThemeMode.DARK, storage = StoragePaths(androidSdk = sdk.toString())) }
        lab.devices.refreshEngines()
        lab.images.onDownloadCompleted(failed)
        render(lab, Page.DOWNLOADS, dir, "ja-transfer-failed", width = 943, height = 963)
        render(lab, Page.DASHBOARD, dir, "ja-engines-transfer", width = 1360, height = 1200)
        render(lab, Page.DOWNLOADS, dir, "ja-small-transfer-failed", width = 420, height = 900)
        lab.images.dismissInstallError(toolTag("emulator"))
        lab.downloads.tasks.value.forEach { lab.downloads.removeFromHistory(it.id) }
        version = "37.2.13.0"
        lab.devices.refreshEngines()
        render(lab, Page.DASHBOARD, dir, "ja-engines-latest", width = 1360, height = 1200)
    }

    @Test
    fun `phones adb sees render in each state`() {
        val dir = System.getProperty("droidhub.render.dir")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        renderContent(dir, "ja-physical-devices", width = 900, height = 620) {
            Column(Modifier.padding(24.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)) {
                dev.droidhub.app.ui.PhysicalDeviceCard(dev.droidhub.adb.AdbDevice("1A2B3C4D5E", "device", model = "Pixel_6a"), {}, {})
                dev.droidhub.app.ui.PhysicalDeviceCard(dev.droidhub.adb.AdbDevice("192.168.1.20:5555", "unauthorized"), {}, {})
                dev.droidhub.app.ui.PhysicalDeviceCard(dev.droidhub.adb.AdbDevice("adb-9X8Y7Z._adb-tls-connect._tcp", "offline", model = "Pixel_8"), {}, {})
            }
        }
    }

    @Test
    fun `a device needing a newer Emulator renders its update offer`() = runBlocking<Unit> {
        val dir = System.getProperty("droidhub.render.dir")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val root = Files.createTempDirectory("droidhub-ui-emulator")
        val id = "system-images;android-37.0;google_apis_playstore;x86_64"
        val image = SystemImage(
            id = id, source = ImageSource.GOOGLE_EMULATOR, displayName = "Google Play Intel x86_64 Atom System Image", androidVersion = "17", apiLevel = 37, apiLabel = "37.0",
            abi = Abi.X86_64, flavor = ImageFlavor.GOOGLE_PLAY, hasGms = TriState.YES, hasPlayStore = TriState.YES, engine = EngineKind.GOOGLE_EMULATOR,
            format = ImageFormat.SDK_SYSTEM_IMAGE, sdkPath = id, minEmulatorRevision = "37.2.11", baseStatus = ImageStatus.AVAILABLE,
        )
        val tool = SdkToolPackage("emulator", "Android Emulator", "37.2.13", ReleaseChannel.STABLE, SdkArchive("http://127.0.0.1:1/e.zip", 1, null), null)
        val sdk = root.resolve("sdk")
        sdk.resolve("system-images/android-37.0/google_apis_playstore/x86_64").createDirectories().resolve("package.xml").writeText("<x/>")
        root.resolve("cache").createDirectories().resolve("catalog.json").writeText(
            AppJson.encodeToString(CatalogSnapshot.serializer(), CatalogSnapshot(1, listOf(image), tools = listOf(tool))),
        )
        val lab = DroidHub(IsolatedBackend(root), CoroutineScope(SupervisorJob() + Dispatchers.Default)) { real ->
            if (real.kind != EngineKind.GOOGLE_EMULATOR) real
            else object : VirtualizationEngine by real {
                override suspend fun probe() = EngineStatus(real.kind, available = true, version = "37.1.11.0")
            }
        }
        lab.updateSettings { it.copy(initialSetupDone = true) }
        lab.updateSettings { it.copy(language = AppLanguage.JA, theme = ThemeMode.LIGHT, storage = StoragePaths(androidSdk = sdk.toString())) }
        lab.images.rescan()
        lab.devices.refreshEngines()
        lab.devices.create(DeviceProfile(id = "", cpuCores = 2, name = "API37 GMS Test", engine = EngineKind.GOOGLE_EMULATOR, imageId = id, image = image))
        render(lab, Page.DEVICES, dir, "ja-emulator-update")
        render(lab, Page.DEVICES, dir, "ja-small-emulator-update", width = 420, height = 700)
    }

    @Test
    fun `all pages render in both themes and languages`() = runBlocking<Unit> {
        val dir = System.getProperty("droidhub.render.dir")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val lab = DroidHub(IsolatedBackend(Files.createTempDirectory("droidhub-ui")), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        lab.updateSettings { it.copy(initialSetupDone = true) }
        if (dir != null) {
            lab.start()
            withTimeoutOrNull(120_000) { lab.catalog.first { it.snapshot.images.size > 2 && !it.refreshing } }
            delay(3_000) // engine and adb probes
        }
        lab.updateSettings { it.copy(language = AppLanguage.JA, theme = ThemeMode.LIGHT) }
        Page.entries.forEach { render(lab, it, dir, "ja-light-${it.name.lowercase()}") }
        lab.updateSettings { it.copy(language = AppLanguage.EN, theme = ThemeMode.DARK) }
        Page.entries.forEach { render(lab, it, dir, "en-dark-${it.name.lowercase()}") }
        // Responsive check: the compact rail layout.
        lab.updateSettings { it.copy(language = AppLanguage.JA, theme = ThemeMode.LIGHT) }
        render(lab, Page.DASHBOARD, dir, "ja-compact-dashboard", width = 940, height = 640)
        render(lab, Page.CATALOG, dir, "ja-compact-catalog", width = 940, height = 640)
        render(lab, Page.CATALOG, dir, "ja-wide-catalog", width = 2200, height = 1200)
        render(lab, Page.DEVICES, dir, "ja-small-devices", width = 720, height = 520)
        render(lab, Page.SETTINGS, dir, "ja-small-settings", width = 720, height = 520)
        render(lab, Page.SETTINGS, dir, "ja-tall-settings", width = 1360, height = 3600)
        render(lab, Page.DOWNLOADS, dir, "ja-light-downloads-tall", width = 1360, height = 1200)
        // One tab per device type, and the dialogs a beginner goes through.
        DeviceCategory.entries.forEach { category ->
            renderContent(dir, "ja-tab-${category.name.lowercase()}") {
                val ui = LocalAppUi.current
                ui.catalogCategory = category
                CatalogPage(lab)
            }
        }
        val images = (lab.catalog.value.snapshot.images + lab.images.installed.value.map { it.metadata }).distinctBy { it.id }
        DeviceCategory.entries.forEach { category ->
            val built = CategoryCatalogs.build(category, CategoryCatalogs.imagesFor(category, images), lab.backend.host, true, lab.images::statusOf)
            built.versions.firstOrNull { it.recommended }?.let { entry ->
                renderContent(dir, "ja-picker-${category.name.lowercase()}") {
                    ImagePickerDialog(lab, category, entry, onChoose = {}, onDismiss = {})
                }
            }
        }
        renderContent(dir, "ja-create-device") {
            CreateDeviceDialog(lab, CreateDeviceRequest(), onCreatedOrQueued = {}, onOpenCatalog = {}, onClose = {})
        }
        renderContent(dir, "ja-compact-create-device", width = 720, height = 560) {
            CreateDeviceDialog(lab, CreateDeviceRequest(), onCreatedOrQueued = {}, onOpenCatalog = {}, onClose = {})
        }
        // A tiling window manager can assign any size, so every page must survive all of them.
        val chrome = WindowChrome(ownButtons = true, leadingInset = 14.dp, isMaximized = false, onMinimize = {}, onToggleMaximize = {}, onClose = {})
        val sizes = listOf(1895 to 960, 2560 to 400, 960 to 1040, 640 to 1040, 480 to 1040, 420 to 700, 320 to 480, 200 to 150, 1000 to 200, 120 to 120)
        sizes.forEach { (w, h) ->
            Page.entries.forEach { page ->
                val keep = (w to h) in listOf(1895 to 960, 960 to 1040, 480 to 1040, 2560 to 400, 320 to 480) && page in listOf(Page.DASHBOARD, Page.CATALOG, Page.SETTINGS)
                val scene = ImageComposeScene(w, h, Density(1f)) { DroidHubApp(lab, initialPage = page, chrome = chrome) }
                try {
                    repeat(4) { scene.render(it * 16_000_000L) }
                    val image = scene.render(100_000_000L)
                    if (dir != null && keep) dir.resolve("size-$w-$h-${page.name.lowercase()}.png").writeBytes(requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes)
                } finally {
                    scene.close()
                }
            }
        }
        DeviceCategory.entries.first().let { category ->
            val built = CategoryCatalogs.build(category, CategoryCatalogs.imagesFor(category, images), lab.backend.host, true, lab.images::statusOf)
            sizes.forEach { (w, h) ->
                built.versions.firstOrNull()?.let { entry ->
                    renderContent(if ((w to h) == (420 to 700)) dir else null, "size-$w-$h-picker", width = w, height = h) { ImagePickerDialog(lab, category, entry, onChoose = {}, onDismiss = {}) }
                }
                renderContent(if ((w to h) == (420 to 700)) dir else null, "size-$w-$h-create", width = w, height = h) {
                    CreateDeviceDialog(lab, CreateDeviceRequest(), onCreatedOrQueued = {}, onOpenCatalog = {}, onClose = {})
                }
            }
        }
        // Every release's logo at the size used in the catalog, and larger to inspect the artwork.
        renderContent(dir, "logos", width = 1200, height = 500) {
            androidx.compose.foundation.layout.FlowRow(
                Modifier.padding(16.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
            ) {
                listOf(37, 36, 35, 34, 33, 32, 30, 29, 28, 27, 25, 23, 22, 19, 18, 15, 10).forEach { api ->
                    Column {
                        OsLogo(OsFamily.ANDROID, api, size = 96.dp)
                        Text("API $api")
                    }
                }
                listOf(OsFamily.ANDROID_TV, OsFamily.WEAR_OS, OsFamily.AUTOMOTIVE, OsFamily.ANDROID_DESKTOP, OsFamily.ANDROID_X86).forEach { OsLogo(it, 34, size = 96.dp) }
                listOf(OsFamily.BLISS_OS, OsFamily.LINEAGE_OS, OsFamily.ANDROID_X86, OsFamily.CUSTOM).forEach { OsLogo(it, null, size = 96.dp) }
            }
        }
        dir?.resolve("catalog-summary.txt")?.writeText(summary(images, lab))
    }

    /** Written next to the screenshots, so the classification of the live data can be read and checked. */
    private fun summary(images: List<SystemImage>, lab: DroidHub): String = buildString {
        DeviceCategory.entries.forEach { category ->
            val own = CategoryCatalogs.imagesFor(category, images)
            val tags = own.map { it.sdkTag ?: it.source.name }.distinct().sorted()
            appendLine("== $category: ${own.size} images, tags=$tags")
            val built = CategoryCatalogs.build(category, own.filter { it.channel == ReleaseChannel.STABLE }, lab.backend.host, true, lab.images::statusOf)
            built.versions.forEach { entry ->
                val recs = ImageRecommender.recommend(entry.images, lab.backend.host, true, lab.images::statusOf)
                appendLine(
                    "  ${entry.release?.let { "Android ${it.version} (API ${it.apiLevel})" } ?: "unversioned"}${if (entry.recommended) " *" else ""}: " +
                        "${entry.images.size} images; google=${recs.withGoogle?.image?.id} none=${recs.withoutGoogle?.image?.id}",
                )
            }
        }
        appendLine("== none of the six: " + images.filter { DeviceCategory.of(it) == null }.map { it.sdkTag }.distinct())
    }

    private fun renderContent(out: Path?, name: String, width: Int = 1360, height: Int = 880, content: @Composable () -> Unit) {
        val settings = labForContent
        val scene = ImageComposeScene(width, height, Density(1f)) {
            DroidHubTheme(settings.first, settings.second) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    content()
                }
            }
        }
        try {
            // Dialogs fade in, so the frame that gets saved comes after the transition.
            repeat(60) { scene.render(it * 50_000_000L) }
            val image = scene.render(3_000_000_000L)
            if (out != null) out.resolve("$name.png").writeBytes(requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes)
        } finally {
            scene.close()
        }
    }

    private val labForContent = ThemeMode.LIGHT to AppLanguage.JA
}
