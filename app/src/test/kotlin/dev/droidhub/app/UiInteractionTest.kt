package dev.droidhub.app

import kotlin.io.path.writeBytes
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.droidhub.app.ui.ConfirmDialog
import dev.droidhub.app.ui.DialogHost
import dev.droidhub.app.ui.Dialogs
import dev.droidhub.app.ui.DroidHubApp
import dev.droidhub.app.ui.DroidHubTheme
import dev.droidhub.app.ui.LocalDialogHost
import dev.droidhub.app.ui.Page
import dev.droidhub.app.ui.SetupController
import dev.droidhub.app.ui.SetupScreen
import dev.droidhub.app.ui.UninstallScreen
import dev.droidhub.app.ui.WindowChrome
import dev.droidhub.platform.AppInstallStep
import dev.droidhub.platform.AppInstaller
import dev.droidhub.platform.AppManager
import dev.droidhub.platform.InstalledApp
import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.catalog.SdkArchive
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.catalog.SourceState
import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.engine.EngineStatus
import dev.droidhub.engine.VirtualizationEngine
import dev.droidhub.model.Abi
import dev.droidhub.model.AppLanguage
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.EngineKind
import dev.droidhub.model.FormFactor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.SdkTags
import dev.droidhub.model.StoragePaths
import dev.droidhub.model.SystemImage
import dev.droidhub.model.ThemeMode
import dev.droidhub.model.TriState
import dev.droidhub.platform.AppJson
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.EmulatorProcess
import dev.droidhub.platform.EmulatorProcesses
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.HostInfo
import dev.droidhub.platform.ProcessInUse
import dev.droidhub.platform.QemuLatest
import dev.droidhub.platform.QemuProvisioner
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.platform.QemuSetupPlan
import dev.droidhub.services.DroidHub
import dev.droidhub.services.toolTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A QEMU plan that needs no download or commands, so the UI's install flow runs without touching the system. */
private class NoOpProvisioner : QemuProvisioner {
    var started = 0
    override suspend fun latest(): QemuLatest? = null
    override suspend fun plan(action: QemuSetupAction, installDir: Path?) = QemuSetupPlan(
        available = true,
        packageLabel = "fake-qemu-package",
        sourceLabel = "test",
        sourceUrl = "https://example.org",
        commands = {
            started++
            emptyList()
        },
    )
}

private class TestBackend(
    root: Path,
    val provisioner: QemuProvisioner,
    val holding: List<ProcessInUse> = emptyList(),
    val running: List<EmulatorProcess> = emptyList(),
    delegate: HostBackend = HostBackends.current(),
) : HostBackend by delegate {
    override fun processesUsing(folder: Path) = holding
    // Emulators the developer happens to have running must not change what these tests see.
    override suspend fun emulatorProcesses() = running.filter { EmulatorProcesses.isAlive(it.pid) }
    override val locations = DefaultLocations(
        config = root.resolve("config"),
        data = root.resolve("data"),
        cache = root.resolve("cache"),
        logs = root.resolve("logs"),
        androidSdkCandidates = emptyList(),
        externalAvdHome = root.resolve("no-avds"),
    )
    // QEMU on the developer's machine must not change what these tests see.
    override val qemuSearchDirs = emptyList<Path>()
    override fun findOnPath(base: String): Path? = null
    override fun qemuProvisioner(fetchText: suspend (String) -> String) = provisioner
    // The fixture's images are x86_64, which an ARM PC rightly hides; these tests are about the screens, so every PC
    // stands in for an x86_64 one of its own OS.
    override val host = HostInfo(delegate.host.os, HostArch.X86_64)
}

/** Drives the real UI, wired to real services, against a fixture catalog and an isolated SDK. */
@OptIn(ExperimentalTestApi::class)
class UiInteractionTest {
    private val root: Path = Files.createTempDirectory("droidhub-uitest")
    private val sdk: Path = root.resolve("sdk")
    private val provisioner = NoOpProvisioner()

    private fun sdkImage(tag: String, display: String?, api: Int = 34, abi: Abi = Abi.X86_64): SystemImage {
        val id = "system-images;android-$api;$tag;${abi.id}"
        return SystemImage(
            id = id,
            source = ImageSource.GOOGLE_EMULATOR,
            displayName = "$tag long package name",
            androidVersion = dev.droidhub.model.AndroidReleases.versionForApi(api),
            apiLevel = api,
            apiLabel = api.toString(),
            abi = abi,
            flavor = SdkTags.flavor(tag, display),
            formFactor = SdkTags.formFactor(tag),
            hasGms = SdkTags.hasGms(tag, display),
            hasPlayStore = SdkTags.hasPlayStore(tag, display),
            engine = EngineKind.GOOGLE_EMULATOR,
            format = ImageFormat.SDK_SYSTEM_IMAGE,
            downloadUrl = "https://127.0.0.1:1/never-requested.zip",
            sizeBytes = 1024,
            licenseId = "test-license",
            sdkPath = id,
            sdkTag = tag,
            sdkTagDisplay = display,
            baseStatus = ImageStatus.AVAILABLE,
        )
    }

    private val aospImage = sdkImage("default", null)
    private val playImage = sdkImage("google_apis_playstore", "Google Play")
    private val tvImage = sdkImage("google-tv", "Google TV Google APIs", api = 36)

    private fun blissImage() = SystemImage(
        id = "bliss:foss", source = ImageSource.BLISS_OS, displayName = "Bliss OS Fixture",
        androidVersion = null, apiLevel = null, apiLabel = null, abi = Abi.X86_64,
        flavor = dev.droidhub.model.ImageFlavor.PC_PORT, formFactor = FormFactor.PC,
        hasGms = TriState.NO, hasPlayStore = TriState.NO, engine = EngineKind.QEMU, format = ImageFormat.ISO,
        downloadUrl = "https://127.0.0.1:1/bliss.iso", baseStatus = ImageStatus.EXPERIMENTAL,
    )

    private fun newLab(
        installAosp: Boolean,
        images: List<SystemImage> = listOf(aospImage, playImage, tvImage, blissImage()),
        tools: List<SdkToolPackage> = emptyList(),
        emulatorVersion: String? = null,
        holding: List<ProcessInUse> = emptyList(),
        downloadHistory: List<DownloadTask> = emptyList(),
        running: List<EmulatorProcess> = emptyList(),
        offerToolSetup: Boolean = false,
    ): DroidHub {
        root.resolve("config").createDirectories().resolve("downloads.json").writeText(AppJson.encodeToString(ListSerializer(DownloadTask.serializer()), downloadHistory))
        val cache = root.resolve("cache").createDirectories()
        cache.resolve("catalog.json").writeText(
            AppJson.encodeToString(
                CatalogSnapshot.serializer(),
                CatalogSnapshot(
                    fetchedAtMillis = 1,
                    images = images,
                    tools = tools,
                    licenses = mapOf("test-license" to "Example license terms"),
                    sources = listOf(SourceState(ImageSource.GOOGLE_EMULATOR, ok = true, imageCount = images.size)),
                ),
            ),
        )
        if (installAosp) {
            val dir = sdk.resolve("system-images/android-34/default/x86_64").createDirectories()
            dir.resolve("system.img").writeText("fake")
        } else sdk.createDirectories()
        val lab = DroidHub(TestBackend(root, provisioner, holding, running), CoroutineScope(SupervisorJob() + Dispatchers.Default)) { real ->
            if (emulatorVersion == null || real.kind != EngineKind.GOOGLE_EMULATOR) real
            else object : VirtualizationEngine by real {
                override suspend fun probe() = EngineStatus(real.kind, available = true, version = emulatorVersion)
            }
        }
        lab.updateSettings { it.copy(initialSetupDone = true) }
        // The tool setup is offered by itself only once; tests of other screens shouldn't find it in the way.
        lab.updateSettings { it.copy(language = AppLanguage.JA, storage = StoragePaths(androidSdk = sdk.toString()), toolSetupOffered = !offerToolSetup) }
        runBlocking {
            lab.images.rescan()
            lab.devices.reload()
            if (emulatorVersion != null) lab.devices.refreshEngines()
        }
        return lab
    }

    private val newEmulator = SdkToolPackage(
        "emulator", "Android Emulator", "37.2.13", ReleaseChannel.STABLE,
        SdkArchive("http://127.0.0.1:1/emulator.zip", 1024, null), "test-license",
    )

    private val newPlatformTools = SdkToolPackage(
        "platform-tools", "Android SDK Platform-Tools", "37.0.0", ReleaseChannel.STABLE,
        SdkArchive("http://127.0.0.1:1/platform-tools.zip", 1024, null), "test-license",
    )

    private fun DroidHub.deviceOn(image: SystemImage): DeviceProfile = runBlocking {
        devices.create(DeviceProfile(id = "", cpuCores = 2, name = "API 37 端末", engine = EngineKind.GOOGLE_EMULATOR, imageId = image.id, image = image))
    }

    private fun chrome(onDrag: () -> Unit, onDoubleClick: () -> Unit) = WindowChrome(
        ownButtons = true, leadingInset = 32.dp, isMaximized = false,
        onMinimize = {}, onToggleMaximize = onDoubleClick, onClose = {}, startSystemDrag = onDrag,
    )

    @Test
    fun `dragging the title bar hands the move to the system, and nothing else does`() = runDesktopComposeUiTest(width = 900, height = 600) {
        var drags = 0
        var toggles = 0
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD, chrome = chrome({ drags++ }, { toggles++ })) }
        waitForIdle()
        val title = onNodeWithText("DroidHub")

        title.performMouseInput { moveTo(center); press(); release() }
        waitForIdle()
        assertEquals(0, drags, "a click isn't a drag")
        mainClock.advanceTimeBy(1_000)

        title.performMouseInput { moveTo(center); press(); moveBy(Offset(60f, 12f)); release() }
        waitForIdle()
        assertEquals(1, drags, "this press must reach the drag, which it once didn't")
        assertEquals(0, toggles)
    }

    @Test
    fun `double clicking the title bar maximizes instead of moving`() = runDesktopComposeUiTest(width = 900, height = 600) {
        var drags = 0
        var toggles = 0
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD, chrome = chrome({ drags++ }, { toggles++ })) }
        waitForIdle()
        onNodeWithText("DroidHub").performMouseInput {
            moveTo(center)
            press(); release()
            advanceEventTime(50)
            press(); release()
        }
        waitForIdle()
        assertEquals(1, toggles)
        assertEquals(0, drags)
    }

    @Test
    fun `the screen panel sits beside every page and can be closed and opened again`() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD) }
        waitForIdle()
        onNodeWithText("接続中の端末はありません").assertExists()
        onNode(hasContentDescription("画面パネルを閉じる")).performClick()
        waitForIdle()
        assertFalse(lab.settings.value.screenPanelOpen)
        onNode(hasContentDescription("画面パネルを開く")).performClick()
        waitForIdle()
        assertTrue(lab.settings.value.screenPanelOpen)
    }

    @Test
    fun `where the emulator shows a device is chosen in Settings, starts inside DroidHub, and says what each way is like`() = runDesktopComposeUiTest(width = 1400, height = 2400) {
        val lab = newLab(installAosp = false)
        assertEquals(dev.droidhub.model.EmulatorDisplay.EMBEDDED, lab.settings.value.emulatorDisplay)
        setContent { DroidHubApp(lab, initialPage = Page.SETTINGS) }
        waitForIdle()
        onNodeWithText("「DroidHub の中に表示」は不安定なことがあります").assertExists()
        onNodeWithText("別のウィンドウ（従来どおり）").performScrollTo().performClick()
        waitForIdle()
        assertEquals(dev.droidhub.model.EmulatorDisplay.WINDOW, lab.settings.value.emulatorDisplay)
        onNodeWithText("DroidHub の中に表示").performScrollTo().performClick()
        waitForIdle()
        assertEquals(dev.droidhub.model.EmulatorDisplay.EMBEDDED, lab.settings.value.emulatorDisplay)
    }

    @Test
    fun `the first start walks through the setup, applies each choice at once, and then opens the app`() = runDesktopComposeUiTest(width = 1400, height = 1600) {
        val lab = newLab(installAosp = false, offerToolSetup = true)
        lab.updateSettings { it.copy(initialSetupDone = false, language = AppLanguage.JA) }
        setContent { DroidHubApp(lab) }
        waitForIdle()
        onNodeWithText("DroidHub へようこそ").assertExists()
        // The language applies straight away, so the rest of the pages read in it.
        onNodeWithText("English").performClick()
        waitForIdle()
        assertEquals(AppLanguage.EN, lab.settings.value.language)
        onNodeWithText("Welcome to DroidHub").assertExists()
        onNodeWithText("Next").performClick(); waitForIdle()
        onNodeWithText("Dark").performClick(); waitForIdle()
        assertEquals(ThemeMode.DARK, lab.settings.value.theme)
        onNodeWithText("Next").performClick(); waitForIdle()
        onNodeWithText("\"Inside DroidHub\" can be unstable").assertExists()
        onNodeWithText("Its own window (as before)").performClick(); waitForIdle()
        assertEquals(dev.droidhub.model.EmulatorDisplay.WINDOW, lab.settings.value.emulatorDisplay)
        onNodeWithText("Next").performClick(); waitForIdle()
        onNodeWithText("Android images").assertExists()
        onNodeWithText("Next").performClick(); waitForIdle()
        onNodeWithText("Keep the screen panel open").assertExists()
        onNodeWithText("Open advanced settings from the start").assertDoesNotExist()
        onNodeWithText("Next").performClick(); waitForIdle()
        onNodeWithText("You're all set").assertExists()
        assertFalse(lab.settings.value.initialSetupDone, "not done until it's finished")
        onNodeWithText("Start using DroidHub").performClick()
        waitForIdle()
        assertTrue(lab.settings.value.initialSetupDone)
        onNodeWithText("You're all set").assertDoesNotExist()
        onAllNodesWithText("Dashboard").onFirst().assertExists()
    }

    @Test
    fun `the setup can be skipped, and run again from Settings`() = runDesktopComposeUiTest(width = 1400, height = 2400) {
        val lab = newLab(installAosp = false)
        lab.updateSettings { it.copy(initialSetupDone = false) }
        setContent { DroidHubApp(lab, initialPage = Page.SETTINGS) }
        waitForIdle()
        onNodeWithText("スキップ").performClick()
        waitForIdle()
        assertTrue(lab.settings.value.initialSetupDone)
        assertEquals(dev.droidhub.model.EmulatorDisplay.EMBEDDED, lab.settings.value.emulatorDisplay, "skipping keeps what's there")
        onNodeWithText("初期設定をやり直す").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("DroidHub へようこそ").assertExists()
        // Back the same way, through to the end.
        repeat(5) { onNodeWithText("次へ").performClick(); waitForIdle() }
        onNodeWithText("DroidHub を使い始める").performClick()
        waitForIdle()
        onNodeWithText("初期設定をやり直す").assertExists()
    }

    @Test
    fun `choosing a theme colour applies it and can go back to DroidHub's own`() = runDesktopComposeUiTest(width = 1400, height = 2400) {
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab, initialPage = Page.SETTINGS) }
        waitForIdle()
        onNode(hasContentDescription("#7E57C2")).performScrollTo().performClick()
        waitForIdle()
        assertEquals("#7E57C2", lab.settings.value.themeColor)
        onNode(hasContentDescription("DroidHub（既定）")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(null, lab.settings.value.themeColor)
    }

    @Test
    fun `the setup's fixed-size window can be dragged but not maximized`() = runDesktopComposeUiTest(width = 900, height = 780) {
        var drags = 0
        var toggles = 0
        val lab = newLab(installAosp = false)
        val fixed = WindowChrome(
            ownButtons = true, leadingInset = 32.dp, isMaximized = false,
            onMinimize = {}, onToggleMaximize = { toggles++ }, onClose = {}, startSystemDrag = { drags++ }, resizable = false,
        )
        setContent { SetupScreen(SetupController(lab, FakeInstaller(root.resolve("program")), root.resolve("payload"), "0.3.1"), fixed, onLaunch = {}, onClose = {}) }
        waitForIdle()
        onNode(hasContentDescription("最大化")).assertDoesNotExist()
        onNode(hasContentDescription("最小化")).assertExists()

        val title = onNodeWithText("DroidHub セットアップ")
        title.performMouseInput { moveTo(center); press(); release(); advanceEventTime(50); press(); release() }
        waitForIdle()
        assertEquals(0, toggles, "a double click doesn't maximize it")
        mainClock.advanceTimeBy(1_000)
        title.performMouseInput { moveTo(center); press(); moveBy(Offset(60f, 12f)); release() }
        waitForIdle()
        assertEquals(1, drags, "it still moves wherever it's dragged")
    }

    @Test
    fun `a dialog stays until its exit has played, and is then gone`() = runDesktopComposeUiTest(width = 1000, height = 800) {
        var shown by mutableStateOf(true)
        val lab = newLab(installAosp = false)
        val host = DialogHost()
        setContent {
            DroidHubTheme(ThemeMode.DARK, AppLanguage.JA) {
                CompositionLocalProvider(LocalDialogHost provides host) {
                    if (shown) ConfirmDialog("確認", "本文", "はい", onConfirm = {}, onDismiss = {})
                    host.Dialogs()
                }
            }
        }
        waitForIdle()
        onNodeWithText("本文").assertExists()

        mainClock.autoAdvance = false
        shown = false
        mainClock.advanceTimeBy(32)
        onNodeWithText("本文").assertExists()
        mainClock.autoAdvance = true
        waitForIdle()
        onNodeWithText("本文").assertDoesNotExist()
        assertTrue(lab.downloads.tasks.value.isEmpty())
    }

    @Test
    fun `force quit asks first, and only then ends the emulator`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val java = ProcessHandle.current().info().command().get()
        val victim = ProcessBuilder(java, "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0", "-version")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val lab = newLab(installAosp = false, running = listOf(EmulatorProcess(victim.pid(), "qemu-system-x86_64.exe", "Stray_Device")))
            setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
            waitUntil(timeoutMillis = 10_000) { lab.devices.emulatorProcesses.value.isNotEmpty() }
            waitForIdle()

            onNodeWithText("一覧にないエミュレーターが動いています").assertExists()
            onAllNodes(hasText("強制終了") and hasClickAction()).onFirst().performClick()
            waitForIdle()
            assertTrue(victim.isAlive, "nothing happens before confirming")
            onNodeWithText("エミュレーターを強制終了しますか？").assertExists()

            onNodeWithText("キャンセル").performClick()
            waitForIdle()
            assertTrue(victim.isAlive, "cancelling leaves it running")

            onAllNodes(hasText("強制終了") and hasClickAction()).onFirst().performClick()
            waitForIdle()
            onAllNodes(hasText("強制終了") and hasClickAction()).onLast().performClick()
            waitUntil(timeoutMillis = 15_000) { !victim.isAlive }
        } finally {
            victim.destroyForcibly()
        }
    }

    /** The real install steps are tested in core:platform. This one records what the screens ask of it. */
    private class FakeInstaller(override val installDir: Path, var current: InstalledApp? = null) : AppInstaller {
        val installs = mutableListOf<String>()
        var uninstalls = 0
        var launches = 0
        /** Copies said to be running; asking them to close closes them. */
        @Volatile var running = emptyList<ProcessInUse>()
        val closeRequests = mutableListOf<List<ProcessInUse>>()
        override fun installed() = current
        override fun runningCopies() = running
        override fun askToClose(copies: List<ProcessInUse>) {
            closeRequests += copies
            running = emptyList()
        }
        override fun hasDesktopShortcut() = false
        override suspend fun install(payload: Path, version: String, desktopShortcut: Boolean, onStep: (AppInstallStep, Float?) -> Unit) {
            onStep(AppInstallStep.COPYING, 0.5f)
            installs += version
            current = InstalledApp(version, installDir, AppManager.SETUP)
        }
        override suspend fun uninstall() { uninstalls++; current = null }
        override fun stageForUninstall() = installDir
        override fun removeAfterExit(folder: Path) = Unit
        override fun launchInstalled() { launches++ }
    }

    @Test
    fun `the setup lists everything the same way, installs what's chosen and ends on its own page`() = runDesktopComposeUiTest(width = 1000, height = 1400) {
        val lab = newLab(installAosp = false, tools = listOf(newEmulator, newPlatformTools))
        val installer = FakeInstaller(root.resolve("program"))
        val controller = SetupController(lab, installer, root.resolve("payload"), "0.3.1")
        setContent { SetupScreen(controller, chrome = null, onLaunch = {}, onClose = {}) }
        waitForIdle()

        onNodeWithText("DroidHub をセットアップ").assertExists()
        listOf("DroidHub", "Android Emulator", "Android SDK Platform-Tools", "QEMU").forEach { onAllNodesWithText(it).onFirst().assertExists() }
        onNodeWithText("インストールします").assertExists()
        onNodeWithText("インストール（3）").assertExists()

        // Switching both tools off leaves only the app, which can't be switched off.
        // Emulator and Platform-Tools come before QEMU, which starts switched off.
        onAllNodes(hasContentDescription("インストールする"))[0].performClick()
        waitForIdle()
        onAllNodes(hasContentDescription("インストールする"))[1].performClick()
        waitForIdle()
        onNodeWithText("インストール（1）").performClick()

        waitUntil(timeoutMillis = 10_000) { installer.installs.isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("セットアップが完了しました").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("0.3.1"), installer.installs)
        assertTrue(lab.downloads.tasks.value.isEmpty(), "the tools that were switched off weren't fetched")
        onAllNodes(hasText("DroidHub を起動") and hasClickAction()).onFirst().assertExists()
    }

    @Test
    fun `every card of the setup grid is the same size, in the setup's own window width`() = runDesktopComposeUiTest(width = 740, height = 1400) {
        // The app card has no location row and its text is short, so without matching it would be the smallest.
        val lab = newLab(installAosp = false, tools = listOf(newEmulator, newPlatformTools))
        setContent { SetupScreen(SetupController(lab, FakeInstaller(root.resolve("program")), root.resolve("payload"), "0.3.1"), chrome = null, onLaunch = {}, onClose = {}) }
        waitForIdle()
        val cards = onAllNodes(hasTestTag(dev.droidhub.app.ui.SETUP_CARD_TAG)).fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals(4, cards.size, "one card for the app and each of the three tools")
        val first = cards.first()
        cards.forEach { card ->
            assertEquals(first.height, card.height, 0.5f, "all cards are as tall as each other: $cards")
            assertEquals(first.width, card.width, 0.5f, "all cards are as wide as each other: $cards")
        }
    }

    @Test
    fun `an installed app shows as installed, and an older one offers the update in its row`() = runDesktopComposeUiTest(width = 1000, height = 1400) {
        val lab = newLab(installAosp = false, tools = listOf(newEmulator))
        val installer = FakeInstaller(root.resolve("program"), InstalledApp("0.3.1", root.resolve("program"), AppManager.SETUP))
        setContent { SetupScreen(SetupController(lab, installer, root.resolve("payload"), "0.3.1"), chrome = null, onLaunch = {}, onClose = {}) }
        waitForIdle()
        onAllNodesWithText("インストール済み").onFirst().assertExists()
        onNodeWithText("バージョン 0.3.1").assertExists()
        onNode(hasText("更新") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `an older installed app offers the update in its row`() = runDesktopComposeUiTest(width = 1000, height = 1400) {
        val lab = newLab(installAosp = false, tools = listOf(newEmulator))
        val installer = FakeInstaller(root.resolve("program"), InstalledApp("0.2.11", root.resolve("program"), AppManager.WINDOWS_INSTALLER))
        setContent { SetupScreen(SetupController(lab, installer, root.resolve("payload"), "0.3.1"), chrome = null, onLaunch = {}, onClose = {}) }
        waitForIdle()
        onNodeWithText("インストール済み 0.2.11 → 最新 0.3.1").assertExists()
        onNode(hasText("更新") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { installer.installs == listOf("0.3.1") }
    }

    @Test
    fun `with an older app installed, the main button updates it and never starts the old copy`() = runDesktopComposeUiTest(width = 1000, height = 1400) {
        val lab = newLab(installAosp = false, tools = listOf(newEmulator, newPlatformTools))
        val installer = FakeInstaller(root.resolve("program"), InstalledApp("0.2.23", root.resolve("program"), AppManager.SETUP))
        var launched = 0
        setContent { SetupScreen(SetupController(lab, installer, root.resolve("payload"), "0.2.24"), chrome = null, onLaunch = { launched++ }, onClose = {}) }
        waitForIdle()
        // The tools aren't there, so they're chosen too; switched off, only the update is left.
        onAllNodes(hasContentDescription("インストールする"))[0].performClick()
        waitForIdle()
        onAllNodes(hasContentDescription("インストールする"))[1].performClick()
        waitForIdle()
        onNode(hasText("DroidHub を起動") and hasClickAction()).assertDoesNotExist()
        onNode(hasText("DroidHub を更新") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { installer.installs == listOf("0.2.24") }
        assertEquals(0, launched, "the old copy wasn't started")
        assertEquals(0, installer.launches)
    }

    @Test
    fun `a running copy holds the update until it's closed, which the setup can ask it to do`() = runDesktopComposeUiTest(width = 1000, height = 1400) {
        val lab = newLab(installAosp = false)
        val installer = FakeInstaller(root.resolve("program"), InstalledApp("0.2.23", root.resolve("program"), AppManager.SETUP))
        installer.running = listOf(ProcessInUse(4242, "DroidHub.exe", root.resolve("program/DroidHub.exe").toString()))
        setContent { SetupScreen(SetupController(lab, installer, root.resolve("payload"), "0.2.24"), chrome = null, onLaunch = {}, onClose = {}) }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("DroidHub が起動しています").fetchSemanticsNodes().isNotEmpty() }
        onNode(hasText("DroidHub を更新") and hasClickAction()).assertIsNotEnabled()

        onNode(hasText("DroidHub を終了") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { installer.closeRequests.isNotEmpty() }
        assertEquals(listOf(4242L), installer.closeRequests.single().map { it.pid })
        // The setup looks again every two seconds.
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("DroidHub が起動しています").fetchSemanticsNodes().isEmpty() }
        onNode(hasText("DroidHub を更新") and hasClickAction()).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 10_000) { installer.installs == listOf("0.2.24") }
    }

    @Test
    fun `uninstalling keeps data unless asked, and asks again before deleting it`() = runDesktopComposeUiTest(width = 1000, height = 1200) {
        val lab = newLab(installAosp = false)
        val installer = FakeInstaller(root.resolve("program"), InstalledApp("0.3.1", root.resolve("program"), AppManager.SETUP))
        val settingsFile = root.resolve("config/settings.json")
        assertTrue(settingsFile.exists())
        setContent { UninstallScreen(lab, installer, chrome = null, onClose = {}) }
        waitForIdle()

        onNodeWithText("端末・イメージ・設定などのデータも削除する").performClick()
        waitForIdle()
        onNodeWithText("削除したデータは元に戻せません").assertExists()
        onAllNodes(hasText("アンインストール") and hasClickAction()).onLast().performClick()
        waitForIdle()
        onNodeWithText("データも削除しますか？").assertExists()
        assertEquals(0, installer.uninstalls, "nothing happens before the second confirmation")
        onNodeWithText("キャンセル").let { onAllNodesWithText("キャンセル").onLast().performClick() }
        waitForIdle()
        assertEquals(0, installer.uninstalls)
        assertTrue(settingsFile.exists())

        // Without the data, it goes straight ahead and the data stays.
        onNodeWithText("端末・イメージ・設定などのデータも削除する").performClick()
        waitForIdle()
        onAllNodes(hasText("アンインストール") and hasClickAction()).onLast().performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("アンインストールしました").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, installer.uninstalls)
        assertTrue(settingsFile.exists(), "data stays unless it was asked for")
    }

    @Test
    fun `the app offers its tool setup once at first start when a tool is missing`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false, tools = listOf(newEmulator, newPlatformTools), offerToolSetup = true)
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD) }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("ツールのセットアップ").fetchSemanticsNodes().size >= 2 }
        assertTrue(lab.settings.value.toolSetupOffered, "it isn't offered by itself a second time")
        onNodeWithText("あとで").performClick()
        waitForIdle()
        assertTrue(lab.downloads.tasks.value.isEmpty(), "putting it off fetches nothing")
    }

    @Test
    fun `an emulator that couldn't be identified isn't called one that's not in the list`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false, running = listOf(EmulatorProcess(ProcessHandle.current().pid(), "qemu-system-x86_64.exe", null)))
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitUntil(timeoutMillis = 10_000) { lab.devices.emulatorProcesses.value.isNotEmpty() }
        waitForIdle()
        onNodeWithText("どの端末か確認できないエミュレーターが動いています").assertExists()
        onNodeWithText("一覧にないエミュレーターが動いています").assertDoesNotExist()
    }

    @Test
    fun `a device made in a chosen folder lives there, opens from its specs, and goes without the rest of the folder`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val image = sdkImage("google_apis", "Google APIs", api = 34)
        sdk.resolve("system-images/android-34/google_apis/x86_64").createDirectories().resolve("system.img").writeText("fake")
        val lab = newLab(installAosp = false, images = listOf(image))
        val chosen = root.resolve("chosen").createDirectories()
        val neighbour = chosen.resolve("mine.txt").also { it.writeText("keep") }
        val device = runBlocking {
            lab.devices.create(DeviceProfile(id = "", cpuCores = 2, name = "Kept Elsewhere", engine = EngineKind.GOOGLE_EMULATOR, imageId = image.id, image = image, location = chosen.toString()))
        }
        val own = chosen.resolve("${device.avdName}.avd")
        assertTrue(own.resolve("config.ini").toFile().isFile, "its data is in a folder of its own there")
        assertTrue(lab.paths.avdHome.resolve("${device.avdName}.ini").toFile().isFile, "its pointer stays where the emulator looks")

        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()
        onNodeWithText("スペック").performClick()
        waitForIdle()
        onNodeWithText(own.toString()).assertExists()
        onNodeWithText(
            when (lab.backend.host.os) {
                dev.droidhub.platform.HostOs.WINDOWS -> "エクスプローラーで開く"
                dev.droidhub.platform.HostOs.MACOS -> "Finder で開く"
                dev.droidhub.platform.HostOs.LINUX -> "ファイルマネージャーで開く"
            },
        ).assertExists()

        runBlocking { lab.devices.delete(device) }
        assertFalse(own.toFile().exists())
        assertEquals("keep", neighbour.readText(), "the rest of the chosen folder stays")
    }

    @Test
    fun `a device with more memory than its Android booted with says so, and changes only when asked`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val image = sdkImage("google_apis", "Google APIs", api = 23)
        sdk.resolve("system-images/android-23/google_apis/x86_64").createDirectories().resolve("system.img").writeText("fake")
        val lab = newLab(installAosp = false, images = listOf(image))
        val device = runBlocking {
            lab.devices.create(DeviceProfile(id = "", cpuCores = 2, name = "Android 6", engine = EngineKind.GOOGLE_EMULATOR, imageId = image.id, image = image, ramMb = 4096))
        }
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()
        onNodeWithText("この RAM では起動の途中で止まることがあります").assertExists()
        assertEquals(4096, lab.devices.devices.value.single { it.id == device.id }.ramMb, "showing the warning changes nothing")

        onNodeWithText("2048 MB に変更").performClick()
        waitUntil(timeoutMillis = 10_000) { lab.devices.devices.value.single { it.id == device.id }.ramMb == 2048 }
        waitForIdle()
        onNodeWithText("この RAM では起動の途中で止まることがあります").assertDoesNotExist()
    }

    @Test
    fun `a foldable is a phone of another shape, whose model narrows the versions and sets the screen`() = runDesktopComposeUiTest(width = 1400, height = 2000) {
        val play34 = sdkImage("google_apis_playstore", "Google Play", api = 34)
        val play35 = sdkImage("google_apis_playstore", "Google Play", api = 35)
        listOf(34, 35).forEach { sdk.resolve("system-images/android-$it/google_apis_playstore/x86_64").createDirectories().resolve("system.img").writeText("fake") }
        val lab = newLab(installAosp = false, images = listOf(play34, play35))
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()
        onAllNodes(hasText("端末を作成") and hasClickAction()).onFirst().performClick()
        waitForIdle()
        // No seventh tab: the shape is a choice inside the phone type.
        onNodeWithText("端末の形").assertExists()
        onNodeWithText("横開き（Fold）").performClick()
        waitForIdle()
        onNodeWithText("Pixel Fold（API 34 以上）").assertExists()
        onNodeWithText("Pixel Fold（API 34 以上）").performClick()
        waitForIdle()
        onNodeWithText("Pixel 9 Pro Fold（API 35 以上）").performClick()
        waitForIdle()
        onNodeWithText("開いたとき 2076 × 2152・閉じたとき 1080 × 2424（外側の画面）").assertExists()
        System.getProperty("droidhub.render.dir")?.takeIf { it.isNotBlank() }?.let { dir ->
            val png = org.jetbrains.skia.Image.makeFromBitmap(onAllNodes(androidx.compose.ui.test.isRoot()).onLast().captureToImage().asSkiaBitmap()).encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes
            java.nio.file.Path.of(dir).createDirectories().resolve("create-foldable.png").writeBytes(png)
        }
        // Android 14 (API 34) is too old for this model, so only Android 15 is offered.
        assertTrue(onAllNodesWithText("Android 14 (API 34)", substring = true).fetchSemanticsNodes().isEmpty(), "API 34 isn't offered")
        onAllNodesWithText("Android 15 (API 35)", substring = true).onFirst().assertExists()
        onNode(hasText("作成") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { lab.devices.devices.value.isNotEmpty() }
        val device = lab.devices.devices.value.single()
        assertEquals("pixel_9_pro_fold", device.foldableId)
        assertEquals(play35.id, device.imageId)
        assertEquals(2076, device.widthPx); assertEquals(2152, device.heightPx); assertEquals(390, device.dpi)
        assertTrue("Pixel 9 Pro Fold" in device.name, device.name)
        waitForIdle()
        onAllNodesWithText("Fold").onFirst().assertExists()
    }

    @Test
    fun `the dashboard opens with a used device next to one that was never started`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        sdk.resolve("system-images/android-34/google_apis_playstore/x86_64").createDirectories().resolve("system.img").writeText("fake")
        val lab = newLab(installAosp = true, images = listOf(aospImage, playImage))
        runBlocking {
            val used = lab.devices.create(DeviceProfile(id = "", cpuCores = 2, name = "使った端末", engine = EngineKind.GOOGLE_EMULATOR, imageId = aospImage.id, image = aospImage))
            lab.devices.create(DeviceProfile(id = "", cpuCores = 2, name = "未使用の端末", engine = EngineKind.GOOGLE_EMULATOR, imageId = playImage.id, image = playImage))
            lab.devices.updateSettings(used.copy(lastUsedAtMillis = System.currentTimeMillis()))
        }
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD) }
        waitForIdle()
        onAllNodesWithText("使った端末").onFirst().assertExists()
        onAllNodesWithText("未使用の端末").onFirst().assertExists()
    }

    @Test
    fun `the dashboard offers an update for an older Emulator`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false, tools = listOf(newEmulator), emulatorVersion = "37.1.11.0")
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD) }
        waitForIdle()
        onNodeWithText("最新版をインストール済み").assertDoesNotExist()

        // The terms still come first, and then it runs on the same card as any other download.
        onNodeWithText("37.2.13 に更新").performClick()
        waitForIdle()
        onNodeWithText("Example license terms").assertExists()
        assertTrue(lab.downloads.tasks.value.isEmpty())
        onNodeWithText("同意して続ける").performClick()
        waitUntil(timeoutMillis = 10_000) { lab.downloads.tasks.value.isNotEmpty() }
        waitForIdle()
        onNodeWithText("37.2.13 に更新").assertDoesNotExist()
        assertTrue(onAllNodesWithText("ダウンロード").fetchSemanticsNodes().isNotEmpty(), "the card's stages are showing")
    }

    @Test
    fun `the dashboard says the Emulator is current only when it can tell`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false, tools = listOf(newEmulator), emulatorVersion = "37.2.13.0")
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD) }
        waitForIdle()
        onNodeWithText("最新版をインストール済み").assertExists()
        onNodeWithText("37.2.13 に更新").assertDoesNotExist()
    }

    @Test
    fun `the dashboard doesn't claim the latest version without knowing what's published`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false, tools = emptyList(), emulatorVersion = "37.2.13.0")
        setContent { DroidHubApp(lab, initialPage = Page.DASHBOARD) }
        waitForIdle()
        onNodeWithText("最新版をインストール済み").assertDoesNotExist()
        onNodeWithText("最新版を確認できません").assertExists()
    }

    /** A verified archive and an Emulator folder already there, as when an update has just finished downloading. */
    private fun readyEmulatorDownload(): DownloadTask {
        val zip = root.resolve("data/downloads").createDirectories().resolve("emulator.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use { z ->
            z.putNextEntry(ZipEntry("emulator/source.properties"))
            z.write("Pkg.Revision=37.2.13\n".toByteArray())
            z.closeEntry()
        }
        sdk.resolve("emulator").createDirectories().resolve("old-file").writeText("old")
        return DownloadTask("t1", "Android Emulator", "http://127.0.0.1:1/emulator.zip", zip.toString(), toolTag("emulator"), DownloadState.COMPLETED, totalBytes = 1024, downloadedBytes = 1024, verified = true)
    }

    @Test
    fun `a folder in use is explained on the download's own card, naming the process`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val task = readyEmulatorDownload()
        val blocker = ProcessInUse(40480, "qemu-system-x86_64.exe", "C:\\sdk\\emulator\\qemu-system-x86_64.exe")
        val lab = newLab(installAosp = false, holding = listOf(blocker), downloadHistory = listOf(task))
        setContent { DroidHubApp(lab, initialPage = Page.DOWNLOADS) }
        waitForIdle()

        // Downloaded but not installed, which is also what's left if the app closed in between.
        onNode(hasText("インストール") and hasClickAction()).assertExists()
        onNodeWithText("ダウンロード済みです。まだインストールしていません").assertExists()

        runBlocking { lab.images.onDownloadCompleted(task) }
        waitForIdle()
        onNodeWithText("インストール先が使用中のため、置き換えられません").assertExists()
        onNodeWithText("qemu-system-x86_64.exe  ·  PID 40480").assertExists()
        onNodeWithText("C:\\sdk\\emulator\\qemu-system-x86_64.exe").assertExists()
        onNodeWithText("再試行").assertExists()
        onNodeWithText("インストール失敗: ", substring = true).assertDoesNotExist()
        assertTrue(sdk.resolve("emulator/old-file").exists(), "the installed copy is untouched")
        assertTrue(Path.of(task.targetPath).exists(), "the verified download is kept for the retry")
    }

    @Test
    fun `deleting a download that was never installed needs confirmation`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val task = readyEmulatorDownload()
        val lab = newLab(installAosp = false, downloadHistory = listOf(task))
        setContent { DroidHubApp(lab, initialPage = Page.DOWNLOADS) }
        waitForIdle()

        onNode(hasContentDescription("ダウンロードしたファイルを削除")).performClick()
        waitForIdle()
        assertTrue(Path.of(task.targetPath).exists(), "nothing is removed before confirming")
        onNodeWithText("削除").performClick()
        waitForIdle()
        assertTrue(!Path.of(task.targetPath).exists())
        assertTrue(lab.downloads.tasks.value.isEmpty())
    }

    @Test
    fun `a device whose image needs a newer Emulator offers the update instead of a start that would crash`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val image = aospImage.copy(minEmulatorRevision = "37.2.11")
        val lab = newLab(installAosp = true, images = listOf(image), tools = listOf(newEmulator), emulatorVersion = "37.1.11.0")
        val device = lab.deviceOn(image)
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()

        onNodeWithText("Android Emulator の更新が必要です").assertExists()
        onNode(hasText("起動") and hasClickAction()).assertDoesNotExist()

        // The terms come first, and declining starts nothing.
        onNodeWithText("Emulator を更新して起動").performClick()
        waitForIdle()
        onNodeWithText("Example license terms").assertExists()
        onNodeWithText("同意しない").performClick()
        waitForIdle()
        assertTrue(lab.downloads.tasks.value.isEmpty())
        assertTrue(!sdk.resolve("licenses/test-license").exists())

        onNodeWithText("Emulator を更新して起動").performClick()
        waitForIdle()
        onNodeWithText("同意して続ける").performClick()
        waitUntil(timeoutMillis = 10_000) { lab.downloads.tasks.value.isNotEmpty() }
        val download = lab.downloads.tasks.value.single()
        assertEquals("http://127.0.0.1:1/emulator.zip", download.url)
        waitForIdle()
        onNodeWithText("Emulator を更新中…").assertExists()

        // Cancelling isn't a failure: the device goes back to offering the update, and nothing has started.
        lab.downloads.cancel(download.id)
        waitUntil(timeoutMillis = 10_000) { device.id !in lab.devices.awaitingEmulator.value }
        waitForIdle()
        onNodeWithText("Emulator を更新して起動").assertExists()
        assertEquals(null, lab.devices.runtime.value[device.id]?.state)
    }

    @Test
    fun `the Emulator notice fits a narrow window`() = runDesktopComposeUiTest(width = 320, height = 640) {
        val image = aospImage.copy(minEmulatorRevision = "37.2.11")
        val lab = newLab(installAosp = true, images = listOf(image), tools = listOf(newEmulator), emulatorVersion = "37.1.11.0")
        lab.deviceOn(image)
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()
        onNodeWithText("Emulator を更新して起動").assertExists()
    }

    @Test
    fun `a device on a new enough Emulator just starts`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val image = aospImage.copy(minEmulatorRevision = "37.2.11")
        val lab = newLab(installAosp = true, images = listOf(image), tools = listOf(newEmulator), emulatorVersion = "37.2.13.0")
        lab.deviceOn(image)
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()
        onNodeWithText("Android Emulator の更新が必要です").assertDoesNotExist()
        onNode(hasText("起動") and hasClickAction()).assertExists()
    }

    @Test
    fun `creating a device tells that the Emulator is updated along with it`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val image = aospImage.copy(minEmulatorRevision = "37.2.11")
        val lab = newLab(installAosp = true, images = listOf(image), tools = listOf(newEmulator), emulatorVersion = "37.1.11.0")
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()
        onAllNodes(hasText("端末を作成") and hasClickAction()).onFirst().performClick()
        waitForIdle()
        onNodeWithText("Android Emulator も 37.2.13 に更新します").assertExists()

        // Its terms are asked for even though the image itself is already here.
        onNode(hasText("作成") and hasClickAction()).performClick()
        waitForIdle()
        onNodeWithText("Example license terms").assertExists()
        assertTrue(lab.downloads.tasks.value.isEmpty())
        onNodeWithText("同意して続ける").performClick()
        waitUntil(timeoutMillis = 10_000) { lab.downloads.tasks.value.any { it.url == newEmulator.archive?.url } }
    }

    @Test
    fun `navigation reaches every page`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab) }
        waitForIdle()
        for (label in listOf("Android カタログ", "マイデバイス", "イメージ管理", "ダウンロード", "ADB とデバッグ", "設定", "ダッシュボード")) {
            onAllNodesWithText(label).onFirst().performClick()
            waitForIdle()
        }
    }

    @Test
    fun `catalog tabs keep each device type's images separate`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab, initialPage = Page.CATALOG) }
        waitForIdle()

        listOf("Phone", "Tablet", "TV", "Wear", "Car", "PC").forEach { onNode(hasText(it) and hasClickAction()).assertExists() }

        // Phone: only the Android 14 images.
        onNodeWithText("Android 14").assertExists()
        onNodeWithText("Android 16").assertDoesNotExist()

        onNodeWithText("TV").performClick()
        waitForIdle()
        onNodeWithText("Android 16").assertExists()
        onNodeWithText("Android 14").assertDoesNotExist()

        // Nothing published for Wear in this fixture: said plainly, with nothing borrowed from other types.
        onNodeWithText("Wear").performClick()
        waitForIdle()
        onNodeWithText("この種類に対応するイメージはありません").assertExists()
        onNodeWithText("Android 14").assertDoesNotExist()
    }

    @Test
    fun `choosing a version opens the popup with recommendations first and the list collapsed`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab, initialPage = Page.CATALOG) }
        waitForIdle()

        onNodeWithText("Android 14").performClick()
        waitForIdle()
        onNodeWithText("Android 14 のイメージを選ぶ").assertExists()
        onNodeWithText("Google サービスあり").assertExists()
        onNodeWithText("Google サービスなし").assertExists()
        onNodeWithText("Google Play ストアを利用できる公式イメージ").assertExists()
        onNodeWithText("Google サービスを含まない軽量な AOSP 環境").assertExists()

        // The conditions and full list only appear on request.
        onNodeWithText("イメージの種類").assertDoesNotExist()
        onNodeWithText("条件を指定して探す").performClick()
        waitForIdle()
        onNodeWithText("イメージの種類").assertExists()
    }

    @Test
    fun `Bliss OS is offered in the PC list but never recommended`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false)
        setContent { DroidHubApp(lab, initialPage = Page.CATALOG) }
        waitForIdle()
        onNodeWithText("PC").performClick()
        waitForIdle()
        onNodeWithText("Bliss OS").performClick()
        waitForIdle()
        onNodeWithText("この条件に合う、このPCで動く公式イメージはありません。").assertExists()
        onNodeWithText("Google サービスを含まないと確認できる、このPCで動く公式イメージはありません。").assertExists()
        // It stays available for those who look for it. With nothing recommended the list opens by itself.
        onNodeWithText("Bliss OS Fixture").assertExists()
        assertEquals(0, onAllNodesWithText("これを使う").fetchSemanticsNodes().size)
    }

    @Test
    fun `beginner creates a device from basic settings alone, with advanced settings hidden`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = true, images = listOf(aospImage))
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()

        onAllNodes(hasText("端末を作成") and hasClickAction()).onFirst().performClick()
        waitForIdle()
        onNodeWithText("基本設定だけで作成できます。おすすめの値が入っています。").assertExists()

        onNodeWithText("CPU コア数").assertDoesNotExist()
        onNodeWithText("RAM").assertDoesNotExist()
        onNodeWithText("詳細設定").performClick()
        waitForIdle()
        onNodeWithText("CPU コア数").assertExists()
        onNodeWithText("詳細設定").performClick()
        waitForIdle()

        onNode(hasText("作成") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { lab.devices.devices.value.isNotEmpty() }
        waitForIdle()

        val device = lab.devices.devices.value.single()
        assertEquals(aospImage.id, device.imageId)
        assertEquals("Android 14 スマートフォン", device.name)
        assertTrue(lab.paths.avdHome.resolve("${device.avdName}.ini").exists(), "the AVD is really created on disk")
    }

    @Test
    fun `a chosen type's hardware reaches the created device`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val tvId = "system-images;android-36;google-tv;x86_64"
        val lab = newLab(installAosp = false, images = listOf(tvImage))
        sdk.resolve("system-images/android-36/google-tv/x86_64").createDirectories().resolve("system.img").writeText("fake")
        runBlocking { lab.images.rescan() }
        setContent { DroidHubApp(lab, initialPage = Page.CATALOG) }
        waitForIdle()
        onNodeWithText("TV").performClick()
        waitForIdle()
        onNodeWithText("Android 16").performClick()
        waitForIdle()
        onNodeWithText("これを使う").performClick()
        waitForIdle()
        onNode(hasText("作成") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { lab.devices.devices.value.isNotEmpty() }

        val device = lab.devices.devices.value.single()
        assertEquals(tvId, device.imageId)
        assertEquals(1920, device.widthPx)
        assertEquals(1080, device.heightPx)
        val config = lab.paths.avdHome.resolve("${device.avdName}.avd/config.ini").readText()
        assertTrue("hw.dPad=yes" in config, config)
        assertTrue("tag.id=google-tv" in config, config)
    }

    @Test
    fun `an image that isn't installed needs the license, and declining changes nothing`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = false, images = listOf(aospImage))
        setContent { DroidHubApp(lab, initialPage = Page.CATALOG) }
        waitForIdle()

        onNodeWithText("Android 14").performClick()
        waitForIdle()
        onNodeWithText("これを使う").performClick()
        waitForIdle()
        onNodeWithText("ダウンロードして作成").performClick()
        waitForIdle()

        onNodeWithText("Example license terms").assertExists()
        assertTrue(lab.downloads.tasks.value.isEmpty(), "nothing may start before acceptance")

        onNodeWithText("同意しない").performClick()
        waitForIdle()
        assertTrue(lab.downloads.tasks.value.isEmpty(), "declining must not start a download")
        assertTrue(!sdk.resolve("licenses/test-license").exists(), "declining must not record acceptance")
        assertTrue(lab.devices.pending.value.isEmpty())

        // Accepting records the hash in sdkmanager's location, starts the download and remembers the device.
        onNodeWithText("ダウンロードして作成").performClick()
        waitForIdle()
        onNodeWithText("同意して続ける").performClick()
        waitUntil(timeoutMillis = 10_000) { lab.devices.pending.value.isNotEmpty() }
        waitForIdle()
        assertTrue(sdk.resolve("licenses/test-license").exists())
        assertEquals(1, lab.downloads.tasks.value.size)
        assertEquals(aospImage.id, lab.devices.pending.value.single().imageId)
        onNodeWithText("イメージの準備ができると自動で作成します").assertExists()
    }

    @Test
    fun `delete needs confirmation`() = runDesktopComposeUiTest(width = 1400, height = 1500) {
        val lab = newLab(installAosp = true, images = listOf(aospImage))
        setContent { DroidHubApp(lab, initialPage = Page.DEVICES) }
        waitForIdle()

        onAllNodes(hasText("端末を作成") and hasClickAction()).onFirst().performClick()
        waitForIdle()
        val nameField = onAllNodes(hasSetTextAction()).onFirst()
        nameField.performTextClearance()
        nameField.performTextInput("UI 端末")
        waitForIdle()
        onNode(hasText("作成") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { lab.devices.devices.value.isNotEmpty() }
        waitForIdle()
        val device = lab.devices.devices.value.single()
        assertEquals("UI 端末", device.name)
        val avdHome = lab.paths.avdHome

        onNode(hasContentDescriptionExact("削除")).performClick()
        waitForIdle()
        onNodeWithText("端末を削除しますか？").assertExists()
        assertEquals(1, lab.devices.devices.value.size, "nothing is deleted before confirmation")
        onNodeWithText("キャンセル").performClick()
        waitForIdle()
        assertEquals(1, lab.devices.devices.value.size)

        onNode(hasContentDescriptionExact("削除")).performClick()
        waitForIdle()
        onAllNodes(hasText("削除") and hasClickAction()).onFirst().performClick()
        waitUntil(timeoutMillis = 10_000) { lab.devices.devices.value.isEmpty() }
        assertTrue(!avdHome.resolve("${device.avdName}.ini").exists())
    }

    @Test
    fun `QEMU install is one tap from settings, and a failed check isn't called success`() = runDesktopComposeUiTest(width = 1400, height = 3000) {
        val lab = newLab(installAosp = false)
        lab.qemuSetup.refresh()
        waitUntil(timeoutMillis = 10_000) { lab.qemuSetup.state.value.plan != null }
        setContent { DroidHubApp(lab, initialPage = Page.SETTINGS) }
        waitForIdle()

        onNodeWithText("fake-qemu-package").assertExists()
        assertEquals(0, provisioner.started)
        onNodeWithText("QEMU をインストール").performClick()
        waitUntil(timeoutMillis = 10_000) { provisioner.started == 1 && !lab.qemuSetup.state.value.busy }
        waitForIdle()

        // The fake plan installs nothing, so the automatic check correctly reports the problem.
        onNodeWithText("インストール後の動作確認に失敗しました").assertExists()
        assertFalse(lab.qemuSetup.state.value.installed)
    }

    private fun hasContentDescriptionExact(value: String) = hasContentDescription(value, substring = false)
}
