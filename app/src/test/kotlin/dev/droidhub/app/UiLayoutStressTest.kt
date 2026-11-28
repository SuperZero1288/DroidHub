package dev.droidhub.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.droidhub.app.ui.DroidHubApp
import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.catalog.SourceState
import dev.droidhub.model.Abi
import dev.droidhub.model.AppLanguage
import dev.droidhub.model.EngineKind
import dev.droidhub.model.FormFactor
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.SdkTags
import dev.droidhub.model.StoragePaths
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.platform.AppJson
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostInfo
import dev.droidhub.platform.QemuLatest
import dev.droidhub.platform.QemuProvisioner
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.platform.QemuSetupPlan
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test

private class StressBackend(root: Path, val provisioner: QemuProvisioner, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
    override val locations = DefaultLocations(root.resolve("config"), root.resolve("data"), root.resolve("cache"), root.resolve("logs"), emptyList(), root.resolve("no-avds"))
    override val qemuSearchDirs = emptyList<Path>()
    override fun findOnPath(base: String): Path? = null
    override fun qemuProvisioner(fetchText: suspend (String) -> String) = provisioner
    // The fixture images are x86_64, which an ARM PC rightly hides; this test is about layouts, so it stands in for an
    // x86_64 PC of its own OS.
    override val host = HostInfo(delegate.host.os, HostArch.X86_64)
}

private class PlanOnly : QemuProvisioner {
    override suspend fun latest(): QemuLatest? = null
    override suspend fun plan(action: QemuSetupAction, installDir: Path?) =
        QemuSetupPlan(available = true, packageLabel = "fake", sourceLabel = "test", sourceUrl = "https://example.org")
}

/**
 * Walks through the app at the window sizes people really use, because a layout error ends the whole app. Each step
 * lets animations run to the end, since a spring that overshoots can produce sizes a still frame never has.
 */
@OptIn(ExperimentalTestApi::class)
class UiLayoutStressTest {
    private fun image(tag: String, display: String?, api: Int, abi: Abi = Abi.X86_64, source: ImageSource = ImageSource.GOOGLE_EMULATOR): SystemImage {
        val id = "system-images;android-$api;$tag;${abi.id}"
        return SystemImage(
            id = id, source = source, displayName = tag, androidVersion = "x", apiLevel = api, apiLabel = "$api", abi = abi,
            flavor = SdkTags.flavor(tag, display), formFactor = SdkTags.formFactor(tag),
            hasGms = SdkTags.hasGms(tag, display), hasPlayStore = SdkTags.hasPlayStore(tag, display),
            engine = EngineKind.GOOGLE_EMULATOR, format = ImageFormat.SDK_SYSTEM_IMAGE,
            downloadUrl = "https://127.0.0.1:1/x.zip", sizeBytes = 1024, sdkPath = id, sdkTag = tag, sdkTagDisplay = display,
            baseStatus = ImageStatus.AVAILABLE,
        )
    }

    private fun lab(): DroidHub {
        val root = Files.createTempDirectory("droidhub-stress")
        val images = listOf(
            image("default", null, 36), image("google_apis_playstore", "Google Play", 36), image("google_apis", "Google APIs", 34),
            image("google-tv", "Google TV Google APIs", 36), image("android-wear-signed", "Wear OS 6.0", 36),
            image("android-automotive", "Automotive Google APIs", 35), image("google_apis_tablet", "Google APIs Tablet", 36),
            SystemImage(
                id = "bliss:x", source = ImageSource.BLISS_OS, displayName = "Bliss", androidVersion = null, apiLevel = null, apiLabel = null,
                abi = Abi.X86_64, flavor = ImageFlavor.PC_PORT, formFactor = FormFactor.PC, hasGms = TriState.NO, hasPlayStore = TriState.NO,
                engine = EngineKind.QEMU, format = ImageFormat.ISO, downloadUrl = "https://127.0.0.1:1/b.iso", baseStatus = ImageStatus.EXPERIMENTAL,
            ),
        )
        root.resolve("cache").createDirectories().resolve("catalog.json").writeText(
            AppJson.encodeToString(CatalogSnapshot.serializer(), CatalogSnapshot(1, images, sources = listOf(SourceState(ImageSource.GOOGLE_EMULATOR, ok = true, imageCount = images.size)))),
        )
        val sdk = root.resolve("sdk").createDirectories()
        val lab = DroidHub(StressBackend(root, PlanOnly()), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        lab.updateSettings { it.copy(initialSetupDone = true) }
        lab.updateSettings { it.copy(language = AppLanguage.JA, storage = StoragePaths(androidSdk = sdk.toString())) }
        runBlocking { lab.images.rescan(); lab.devices.reload(); lab.devices.refreshEngines() }
        lab.qemuSetup.refresh()
        return lab
    }

    private fun walk(width: Int, height: Int) = runDesktopComposeUiTest(width = width, height = height) {
        val lab = lab()
        setContent { DroidHubApp(lab) }
        waitForIdle()
        waitUntil(timeoutMillis = 10_000) { lab.qemuSetup.state.value.plan != null }
        waitForIdle()

        fun clickText(text: String) {
            // In a short window the target may be below the fold, as it would be for a person. A lazy list hasn't even
            // made a row that far down yet, so the list is scrolled to it first.
            val matcher = hasText(text) and hasClickAction()
            if (onAllNodes(matcher).fetchSemanticsNodes().isEmpty()) {
                val lists = onAllNodes(hasScrollToNodeAction())
                for (i in lists.fetchSemanticsNodes().indices) {
                    if (runCatching { lists[i].performScrollToNode(matcher) }.isSuccess) break
                }
                waitForIdle()
            }
            val node = onAllNodes(matcher).onFirst()
            runCatching { node.performScrollTo() } // Tabs and navigation aren't inside anything that scrolls.
            node.performClick()
            mainClock.advanceTimeBy(3_000)
            waitForIdle()
        }
        fun toggleRail() {
            onNode(hasContentDescription("ナビゲーションの切り替え")).performClick()
            repeat(30) { mainClock.advanceTimeBy(32) }
            waitForIdle()
        }

        // The rail in both directions, frame by frame so an overshooting spring is seen.
        toggleRail()
        toggleRail()

        for (label in listOf("カタログ", "Android カタログ")) {
            if (onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) { clickText(label); break }
        }
        for (tab in listOf("Tablet", "TV", "Wear", "Car", "PC", "Phone")) clickText(tab)
        clickText("絞り込み")
        clickText("絞り込み")
        clickText("Android 16")
        clickText("条件を指定して探す")
        clickText("これを使う")
        clickText("詳細設定")
        onNode(hasContentDescription("閉じる")).performClick()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        for (label in listOf("マイデバイス", "イメージ管理", "ダウンロード", "ADB とデバッグ", "設定", "ダッシュボード")) {
            if (onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) clickText(label)
        }
    }

    @Test fun `the user's maximized-style window`() = walk(1895, 925)
    @Test fun `a very wide window`() = walk(3000, 1200)
    @Test fun `the smallest allowed window`() = walk(720, 520)
    @Test fun `around the navigation breakpoint`() = walk(1090, 700)
    @Test fun `half of a tiled monitor`() = walk(950, 1040)
    @Test fun `a quarter of a tiled monitor`() = walk(950, 520)
    @Test fun `a wide short tile`() = walk(1890, 520)
}
