package dev.droidhub.services

import dev.droidhub.adb.AdbClient
import dev.droidhub.catalog.CachingFetcher
import dev.droidhub.catalog.CatalogService
import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.download.DownloadManager
import dev.droidhub.engine.VirtualizationEngine
import dev.droidhub.engine.emulator.GoogleEmulatorEngine
import dev.droidhub.engine.qemu.QemuEngine
import dev.droidhub.engine.qemu.QemuVerifier
import dev.droidhub.model.AppSettings
import dev.droidhub.model.EmulatorDisplay
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.FolderUsage
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.JsonStore
import dev.droidhub.platform.PlatformNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists

data class CatalogState(
    val snapshot: CatalogSnapshot = CatalogSnapshot(),
    val refreshing: Boolean = false,
    val error: String? = null,
)

/** The application's composition root. The UI talks to this and nothing below it. */
class DroidHub(
    val backend: HostBackend = HostBackends.current(),
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Lets tests put an engine in a state a test machine can't produce on demand. */
    decorateEngine: (VirtualizationEngine) -> VirtualizationEngine = { it },
) {
    private val settingsStore = JsonStore(backend.locations.config.resolve("settings.json"), AppSettings.serializer(), { AppSettings() })
    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val paths = AppPaths(backend) { _settings.value }
    val log: AppLog get() = AppLog(paths.logs)

    private val catalogStore = JsonStore(backend.locations.cache.resolve("catalog.json"), CatalogSnapshot.serializer(), { CatalogSnapshot() })
    private val _catalog = MutableStateFlow(CatalogState(catalogStore.load()))
    val catalog: StateFlow<CatalogState> = _catalog.asStateFlow()
    private val catalogService = CatalogService(CachingFetcher(backend.locations.cache.resolve("http")), backend.host)

    val downloads = DownloadManager(
        scope,
        backend.locations.config.resolve("downloads.json"),
        log,
        maxConcurrent = _settings.value.maxConcurrentDownloads,
    )

    val adbClient = AdbClient { paths.adb }
    val adb = AdbService(adbClient, scope)
    val logcat = LogcatSession(adbClient, scope)

    val images = ImageService(paths, downloads, log, { _catalog.value.snapshot }, { backend.host.label }, backend::processesUsing)

    private val qemuEngine = QemuEngine(
        backend = backend,
        devicesRoot = { paths.qemuDevices },
        qemuDirOverride = { paths.qemuDir },
        adb = adbClient,
        logsDir = { paths.logs },
        scope = scope,
    )

    private val engines = mapOf(
        EngineKind.GOOGLE_EMULATOR to GoogleEmulatorEngine(
            backend = backend,
            sdkRoot = { paths.sdk },
            emulatorDirOverride = { paths.emulatorDir },
            avdHome = { paths.avdHome },
            adb = adbClient,
            logsDir = { paths.logs },
            scope = scope,
            hideWindow = { _settings.value.emulatorDisplay == EmulatorDisplay.EMBEDDED },
        ),
        EngineKind.QEMU to qemuEngine,
    ).mapValues { decorateEngine(it.value) }

    val devices = DeviceService(paths, backend, images, adbClient, engines, scope, log)

    private val setupFetcher = CachingFetcher(backend.locations.cache.resolve("http"))

    val qemuSetup = QemuSetupService(
        provisioner = backend.qemuProvisioner { url -> setupFetcher.get(url).body },
        downloads = downloads,
        downloadDir = { paths.downloads },
        installDir = { paths.qemuDir },
        recordFile = backend.locations.config.resolve("qemu-setup.json"),
        verifier = { QemuVerifier(backend, qemuEngine::find, qemuEngine::findUefiFirmware).verify() },
        refreshEngines = { devices.refreshEngines() },
        hasRunningQemuDevice = {
            val running = devices.runtime.value
            devices.devices.value.any { it.engine == EngineKind.QEMU && running[it.id]?.state.let { s -> s != null && s != DeviceRunState.STOPPED && s != DeviceRunState.FAILED } }
        },
        log = log,
        scope = scope,
    )

    val toolMover = ToolMover(this)

    val mirror = MirrorService(downloads) { backend.locations.data.resolve("tools") }

    private val housekeeping = Housekeeping(
        paths = paths,
        defaultDownloads = backend.locations.data.resolve("downloads"),
        tasks = { downloads.tasks.value },
        toolsDir = { backend.locations.data.resolve("tools") },
        currentMirrorServer = { mirror.serverFile },
        log = log,
    )

    /** Takes away the leftovers DroidHub no longer needs (see [Housekeeping]) and tells what that freed. */
    suspend fun cleanUp(): CleanupResult = withContext(Dispatchers.IO) { housekeeping.run() }

    /** Loads local state immediately, then refreshes remote data in the background. */
    fun start() {
        startInstalling()
        // Leftovers from earlier runs go first thing; anything touched in the last hour is left alone.
        scope.launch { runCatching { cleanUp() } }
        scope.launch {
            images.imageInstalled.collect { devices.onImageInstalled(it) }
        }
        scope.launch {
            adb.state.collect { devices.syncRunningAvds(it.runningAvds) }
        }
        scope.launch {
            images.rescan()
            devices.reload()
            devices.refreshEngines()
            adb.startPolling()
            qemuSetup.refresh()
            refreshCatalog()
        }
    }

    /**
     * Just what the setup needs: tools can be installed and their state is known. It leaves adb alone and starts no
     * device, because the setup runs before, and apart from, the app itself.
     */
    fun startForSetup() {
        startInstalling()
        scope.launch {
            images.rescan()
            devices.refreshEngines()
            qemuSetup.refresh()
            refreshCatalog()
        }
    }

    private fun startInstalling() {
        scope.launch {
            downloads.completed.collect { images.onDownloadCompleted(it) }
        }
        scope.launch {
            images.toolInstalled.collect { devices.refreshEngines() }
        }
    }

    fun refreshCatalog() {
        if (_catalog.value.refreshing) return
        _catalog.value = _catalog.value.copy(refreshing = true, error = null)
        scope.launch {
            try {
                val fresh = catalogService.refresh()
                // Keep the last good data if every source failed, so going offline doesn't blank the catalog.
                val keepOld = fresh.images.size <= LINEAGE_ONLY_ENTRIES && _catalog.value.snapshot.images.size > fresh.images.size
                val next = if (keepOld) _catalog.value.snapshot.copy(sources = fresh.sources) else fresh
                if (!keepOld) runCatching { catalogStore.save(next) }
                _catalog.value = CatalogState(next, refreshing = false)
                images.rescan()
                devices.reload()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.error("Catalog", "Refresh failed", e)
                _catalog.value = _catalog.value.copy(refreshing = false, error = e.message)
            }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        val previous = _settings.value
        _settings.value = next
        settingsStore.save(next)
        if (next.maxConcurrentDownloads != previous.maxConcurrentDownloads) downloads.setMaxConcurrent(next.maxConcurrentDownloads)
        if (next.storage != previous.storage || next.adbPathOverride != previous.adbPathOverride) {
            scope.launch {
                images.rescan()
                devices.reload()
                devices.refreshEngines()
                adb.refresh()
                qemuSetup.refresh()
            }
        }
    }

    /** Warnings about the configured storage, shown on the Dashboard and in Settings. */
    fun pathWarnings(): List<PlatformNote> =
        listOfNotNull(backend.pathRiskNote(listOf(paths.sdk, paths.avdHome, paths.images, paths.qemuDevices)))

    fun freeSpaceBytes(path: Path): Long? = runCatching {
        var p: Path? = path.toAbsolutePath()
        while (p != null && !p.exists()) p = p.parent
        p?.let { Files.getFileStore(it).usableSpace }
    }.getOrNull()

    /** What the files in [path] take up. Walking a big folder takes a moment, so it runs off the caller's thread. */
    suspend fun folderSizeBytes(path: Path): Long = withContext(Dispatchers.IO) { FolderUsage.sizeOf(path) }

    fun ensureDirectories() {
        runCatching { paths.images.createDirectories(); paths.downloads.createDirectories(); paths.devices.createDirectories(); paths.logs.createDirectories() }
    }

    suspend fun shutdown() {
        logcat.stop()
        devices.stopAll()
        downloads.shutdown()
    }

    private companion object {
        /** A refresh returning only the static LineageOS entries means every network source failed. */
        const val LINEAGE_ONLY_ENTRIES = 2
    }
}
