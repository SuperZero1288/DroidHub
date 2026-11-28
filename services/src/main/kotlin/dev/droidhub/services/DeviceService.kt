package dev.droidhub.services

import dev.droidhub.adb.AdbClient
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.engine.EngineException
import dev.droidhub.engine.EngineStatus
import dev.droidhub.engine.RunningDevice
import dev.droidhub.engine.RunningState
import dev.droidhub.engine.VirtualizationEngine
import dev.droidhub.engine.emulator.AvdFiles
import dev.droidhub.engine.safeIdentifier
import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidReleases
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.Foldables
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.Diagnosis
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.SdkTags
import dev.droidhub.model.SnapshotInfo
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.model.needsNewerEmulatorThan
import dev.droidhub.platform.AppJson
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.Archives
import dev.droidhub.platform.EmulatorProcess
import dev.droidhub.platform.EmulatorProcesses
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.JsonStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

/** Device CRUD and lifecycle. Delegates engine-specific work and enforces cross-cutting rules. */
class DeviceService(
    private val paths: AppPaths,
    private val backend: HostBackend,
    private val images: ImageService,
    private val adb: AdbClient,
    private val engines: Map<EngineKind, VirtualizationEngine>,
    private val scope: CoroutineScope,
    private val log: AppLog,
) {
    private val store = JsonStore(paths.config.resolve("devices.json"), ListSerializer(DeviceProfile.serializer()), { emptyList() }, log)

    private val _devices = MutableStateFlow<List<DeviceProfile>>(emptyList())
    val devices: StateFlow<List<DeviceProfile>> = _devices.asStateFlow()

    private val _runtime = MutableStateFlow<Map<String, RunningState>>(emptyMap())
    val runtime: StateFlow<Map<String, RunningState>> = _runtime.asStateFlow()

    private val _engineStatus = MutableStateFlow<Map<EngineKind, EngineStatus>>(emptyMap())
    val engineStatus: StateFlow<Map<EngineKind, EngineStatus>> = _engineStatus.asStateFlow()

    private val instances = java.util.concurrent.ConcurrentHashMap<String, RunningDevice>()

    private fun owned() = _devices.value.filterNot { it.external }

    suspend fun reload() = withContext(Dispatchers.IO) {
        val own = store.load()
        _devices.value = own + scanExternalAvds(own)
    }

    suspend fun refreshEngines() {
        val results = engines.map { (kind, engine) ->
            kind to runCatching { engine.probe() }.getOrElse { EngineStatus(kind, false, messageEn = it.message, messageJa = it.message) }
        }.toMap()
        _engineStatus.value = results
    }

    /** Shows AVDs from Android Studio's default location. Read-only: they are started, never altered. */
    private fun scanExternalAvds(own: List<DeviceProfile>): List<DeviceProfile> {
        val home = backend.locations.externalAvdHome
        if (!home.isDirectory() || home.toAbsolutePath() == paths.avdHome.toAbsolutePath()) return emptyList()
        return home.listDirectoryEntries("*.ini").mapNotNull { ini ->
            val name = ini.nameWithoutExtension
            if (own.any { it.avdName == name }) return@mapNotNull null
            val cfg = AvdFiles.readIni(home.resolve("$name.avd").resolve("config.ini"))
            if (cfg.isEmpty()) return@mapNotNull null
            val sysdir = cfg["image.sysdir.1"].orEmpty().trim('/', '\\').replace('\\', '/')
            val imageId = sysdir.replace('/', ';')
            // External AVDs may have their own hardware flags, which are left exactly as they are on disk.
            DeviceProfile(
                id = "external:$name",
                name = cfg["avd.ini.displayname"]?.takeIf { it != "<build>" } ?: name,
                engine = EngineKind.GOOGLE_EMULATOR,
                imageId = imageId,
                image = images.find(imageId)?.metadata ?: fallbackMeta(imageId, cfg),
                cpuCores = cfg["hw.cpu.ncore"]?.toIntOrNull() ?: 2,
                ramMb = parseMb(cfg["hw.ramSize"]) ?: 2048,
                storageMb = parseMb(cfg["disk.dataPartition.size"]) ?: 2048,
                widthPx = cfg["hw.lcd.width"]?.toIntOrNull() ?: 0,
                heightPx = cfg["hw.lcd.height"]?.toIntOrNull() ?: 0,
                dpi = cfg["hw.lcd.density"]?.toIntOrNull() ?: 0,
                avdName = name,
                external = true,
                dataDir = home.resolve("$name.avd").toString(),
                // A foldable made elsewhere (Android Studio, avdmanager) is known by its definition's id. Only for the
                // badge and the fold controls: its files stay exactly as they are.
                foldableId = Foldables.byId(cfg["hw.device.name"])?.takeIf { cfg["hw.sensor.hinge"] == "yes" }?.id,
            )
        }
    }

    private fun fallbackMeta(imageId: String, cfg: Map<String, String>): SystemImage {
        val api = imageId.split(';').getOrNull(1)?.removePrefix("android-")
        val apiLevel = SdkTags.apiLevelOf(api)
        val tag = imageId.split(';').getOrNull(2).orEmpty()
        return SystemImage(
            id = imageId,
            source = ImageSource.GOOGLE_EMULATOR,
            displayName = imageId,
            androidVersion = AndroidReleases.versionForApi(apiLevel),
            apiLevel = apiLevel,
            apiLabel = api,
            abi = Abi.fromId(cfg["abi.type"]),
            flavor = SdkTags.flavor(tag, cfg["tag.display"]),
            formFactor = SdkTags.formFactor(tag),
            hasGms = TriState.UNKNOWN,
            hasPlayStore = if (cfg["PlayStore.enabled"]?.startsWith("y") == true) TriState.YES else TriState.UNKNOWN,
            engine = EngineKind.GOOGLE_EMULATOR,
            format = ImageFormat.SDK_SYSTEM_IMAGE,
            sdkPath = imageId,
            baseStatus = ImageStatus.INSTALLED,
        )
    }

    private fun parseMb(value: String?): Int? {
        val v = value?.trim()?.uppercase() ?: return null
        return when {
            v.endsWith("G") -> v.dropLast(1).toIntOrNull()?.times(1024)
            v.endsWith("GB") -> v.dropLast(2).toIntOrNull()?.times(1024)
            v.endsWith("M") -> v.dropLast(1).toIntOrNull()
            v.endsWith("MB") -> v.dropLast(2).toIntOrNull()
            else -> v.toLongOrNull()?.let { (it / (1024 * 1024)).toInt() }
        }
    }

    suspend fun create(input: DeviceProfile): DeviceProfile {
        val image = images.find(input.imageId) ?: throw EngineException("The selected image is not installed")
        val engine = engineFor(input.engine)
        validate(input)
        val id = UUID.randomUUID().toString()
        val base = input.copy(
            id = id,
            image = image.metadata,
            createdAtMillis = System.currentTimeMillis(),
            avdName = if (input.engine == EngineKind.GOOGLE_EMULATOR) uniqueAvdName(input.name, input.location) else null,
        )
        val stored = withContext(Dispatchers.IO) {
            paths.avdHome.createDirectories()
            paths.qemuDevices.createDirectories()
            input.location?.let { Path.of(it).createDirectories() }
            engine.create(base, image)
        }
        persist { it + stored }
        return stored
    }

    private fun validate(p: DeviceProfile) {
        val runtime = Runtime.getRuntime().availableProcessors()
        if (p.name.isBlank()) throw EngineException("Device name is required")
        if (p.cpuCores !in 1..runtime.coerceAtLeast(1)) throw EngineException("CPU cores must be between 1 and $runtime")
        if (p.ramMb < 256) throw EngineException("RAM must be at least 256 MB")
        if (p.storageMb < 512) throw EngineException("Storage must be at least 512 MB")
        if (p.widthPx !in 240..7680 || p.heightPx !in 240..7680) throw EngineException("Resolution is out of range")
        if (p.dpi !in 80..960) throw EngineException("Density must be between 80 and 960")
    }

    /** A name no device uses, in the AVD folder or in the [location] chosen for this one. */
    private fun uniqueAvdName(name: String, location: String? = null): String {
        val base = safeIdentifier(name)
        val used = _devices.value.mapNotNull { it.avdName }.toSet()
        var candidate = base
        var n = 2
        while (candidate in used || paths.avdHome.resolve("$candidate.ini").exists() || location?.let { Path.of(it).resolve("$candidate.avd").exists() } == true) {
            candidate = "${base}_${n++}"
        }
        return candidate
    }

    // ---- Devices waiting for their image ----

    private val pendingStore = JsonStore(paths.config.resolve("pending-devices.json"), ListSerializer(DeviceProfile.serializer()), { emptyList() }, log)
    private val _pending = MutableStateFlow(pendingStore.load())
    /** Devices the user asked for whose image is still downloading. They're created as soon as it's installed. */
    val pending: StateFlow<List<DeviceProfile>> = _pending.asStateFlow()

    /** Creates the device now if its image is here; otherwise remembers it until [onImageInstalled]. */
    suspend fun createOrQueue(input: DeviceProfile): DeviceProfile? {
        if (images.find(input.imageId) != null) return create(input)
        validate(input)
        _pending.update { it + input }
        pendingStore.save(_pending.value)
        return null
    }

    fun cancelPending(input: DeviceProfile) {
        _pending.update { list -> list.filterNot { it.imageId == input.imageId && it.name == input.name } }
        pendingStore.save(_pending.value)
    }

    /** A failed creation stays visible through [creationError] instead of disappearing without an explanation. */
    suspend fun onImageInstalled(imageId: String) {
        val ready = _pending.value.filter { it.imageId == imageId }
        ready.forEach { input ->
            try {
                create(input)
                cancelPending(input)
            } catch (e: Exception) {
                log.error("Devices", "Couldn't create '${input.name}' after its image was installed", e)
                _creationError.value = "${input.name}: ${e.message}"
            }
        }
    }

    private val _creationError = MutableStateFlow<String?>(null)
    val creationError: StateFlow<String?> = _creationError.asStateFlow()

    fun dismissCreationError() {
        _creationError.value = null
    }

    suspend fun updateSettings(profile: DeviceProfile): DeviceProfile {
        requireStopped(profile)
        if (profile.external) throw EngineException("External AVDs are read-only")
        validate(profile)
        val saved = engineFor(profile.engine).update(profile, images.find(profile.imageId))
        persist { list -> list.map { if (it.id == saved.id) saved else it } }
        return saved
    }

    suspend fun delete(profile: DeviceProfile) {
        requireStopped(profile)
        if (profile.external) throw EngineException("External AVDs aren't deleted by DroidHub")
        engineFor(profile.engine).delete(profile)
        persist { list -> list.filterNot { it.id == profile.id } }
        _runtime.update { it - profile.id }
    }

    suspend fun duplicate(profile: DeviceProfile, newName: String): DeviceProfile {
        requireStopped(profile)
        val id = UUID.randomUUID().toString()
        val copy = profile.copy(
            id = id,
            name = newName,
            createdAtMillis = System.currentTimeMillis(),
            lastUsedAtMillis = null,
            avdName = if (profile.engine == EngineKind.GOOGLE_EMULATOR) uniqueAvdName(newName, profile.location.takeUnless { profile.external }) else null,
            external = false,
        )
        val stored = engineFor(profile.engine).duplicate(profile, copy)
        persist { it + stored }
        return stored
    }

    /** Reflects emulators started outside DroidHub, such as from Android Studio. Called on each adb poll. */
    fun syncRunningAvds(runningAvds: Map<String, String>) {
        val managed = instances.filterValues { it.state.value.state != DeviceRunState.STOPPED && it.state.value.state != DeviceRunState.FAILED }.keys
        _runtime.update { current -> mergeOutsideRuns(current, _devices.value, runningAvds, managed) }
    }

    suspend fun start(profile: DeviceProfile) {
        if (_runtime.value[profile.id]?.message == STARTED_OUTSIDE) {
            throw EngineException("This device is already running outside DroidHub")
        }
        if (instances[profile.id]?.state?.value?.state.let { it != null && it != DeviceRunState.STOPPED && it != DeviceRunState.FAILED }) return
        requireCompatibleEmulator(profile)
        val engine = engineFor(profile.engine)
        val image = images.find(profile.imageId)
        _runtime.update { it + (profile.id to RunningState(DeviceRunState.STARTING)) }
        try {
            val running = engine.start(profile, image)
            instances[profile.id] = running
            persist { list -> list.map { if (it.id == profile.id) it.copy(lastUsedAtMillis = System.currentTimeMillis()) else it } }
            scope.launch {
                var recorded = false
                running.state.takeWhile { s ->
                    _runtime.update { it + (profile.id to s) }
                    if (!recorded && s.bootVerified) {
                        recorded = true
                        images.recordBoot(profile.imageId, true, profile.engine, "Boot confirmed through adb on ${s.serial}")
                    }
                    if (!recorded && s.state == DeviceRunState.FAILED) {
                        recorded = true
                        images.recordBoot(profile.imageId, false, profile.engine, s.diagnosis?.titleEn ?: "Start failed")
                    }
                    s.state != DeviceRunState.STOPPED && s.state != DeviceRunState.FAILED
                }.collect()
            }
        } catch (e: EngineException) {
            _runtime.update { it + (profile.id to RunningState(DeviceRunState.FAILED, message = e.message, diagnosis = e.diagnosis)) }
            throw e
        }
    }

    /** The Emulator revision this device's image needs, when the installed Emulator is known to be older. */
    fun requiredEmulatorUpdate(profile: DeviceProfile): String? {
        if (profile.engine != EngineKind.GOOGLE_EMULATOR) return null
        val image = images.find(profile.imageId)?.metadata ?: profile.image ?: return null
        val installed = _engineStatus.value[EngineKind.GOOGLE_EMULATOR]?.version
        return image.minEmulatorRevision?.takeIf { image.needsNewerEmulatorThan(installed) }
    }

    /** An image on an Emulator older than it declares can crash without saying why, so that pair is never launched. */
    private suspend fun requireCompatibleEmulator(profile: DeviceProfile) {
        if (profile.engine != EngineKind.GOOGLE_EMULATOR) return
        // The status may predate an update done elsewhere, such as in Android Studio.
        if (_engineStatus.value[profile.engine] == null || requiredEmulatorUpdate(profile) != null) refreshEngines()
        val required = requiredEmulatorUpdate(profile) ?: return
        val installed = _engineStatus.value[profile.engine]?.version
        throw EngineException(
            "This image needs Android Emulator $required or later (installed: $installed)",
            Diagnosis(
                "Android Emulator の更新が必要です（$required 以上、現在 $installed）",
                "Android Emulator needs updating ($required or later, currently $installed)",
                "マイデバイスの「Emulator を更新して起動」から更新できます。",
                "You can update it with \"Update Emulator and start\" in My Devices.",
            ),
        )
    }

    private val _awaitingEmulator = MutableStateFlow<Set<String>>(emptySet())
    /** Devices that start by themselves once the Emulator update they asked for is installed. */
    val awaitingEmulator: StateFlow<Set<String>> = _awaitingEmulator.asStateFlow()

    /** Updates the Emulator in the background, then starts the device. A failure shows up on the device itself. */
    fun updateEmulatorThenStart(profile: DeviceProfile, tool: SdkToolPackage) {
        if (profile.id in _awaitingEmulator.value) return
        _awaitingEmulator.update { it + profile.id }
        _runtime.update { it - profile.id }
        scope.launch {
            try {
                images.installToolAndWait(tool)
                refreshEngines()
                start(_devices.value.firstOrNull { it.id == profile.id } ?: profile)
            } catch (_: ToolInstallCancelled) {
                // The user changed their mind: the device just goes back to offering the update.
            } catch (e: ToolInstallFailed) {
                // The transfer card on the device already says what went wrong and what's in the way.
                log.warn("Devices", "Couldn't update the Emulator for '${profile.name}': ${e.message}")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log.error("Devices", "Couldn't update the Emulator for '${profile.name}'", e)
                _runtime.update { it + (profile.id to RunningState(DeviceRunState.FAILED, message = e.message, diagnosis = (e as? EngineException)?.diagnosis)) }
            } finally {
                _awaitingEmulator.update { it - profile.id }
            }
        }
    }

    suspend fun stop(profile: DeviceProfile, force: Boolean = false) {
        val outside = _runtime.value[profile.id]?.takeIf { it.message == STARTED_OUTSIDE }
        if (outside != null) {
            outside.serial?.let { adb.emu(it, "kill", timeoutMillis = 15_000) }
            return
        }
        val running = instances[profile.id] ?: return
        running.stop(force)
        instances.remove(profile.id)
    }

    private val _emulatorProcesses = MutableStateFlow<List<EmulatorProcess>>(emptyList())
    /** Every Android Emulator running on this PC, including ones DroidHub has lost track of. */
    val emulatorProcesses: StateFlow<List<EmulatorProcess>> = _emulatorProcesses.asStateFlow()

    suspend fun refreshEmulatorProcesses() {
        _emulatorProcesses.value = runCatching { withContext(Dispatchers.IO) { backend.emulatorProcesses() } }.getOrDefault(emptyList())
    }

    /**
     * Ends [profile]'s emulator without asking it, for when it no longer responds. Returns the PIDs that survived: a VM
     * stuck in the hypervisor can outlive even this, and only a restart of the computer clears it.
     */
    suspend fun forceKill(profile: DeviceProfile): List<Long> {
        refreshEmulatorProcesses()
        val pids = _emulatorProcesses.value.filter { it.avdName != null && it.avdName == profile.avdName }.map { it.pid }
        // First, so that the exit it's about to see counts as a stop and not as a crash.
        instances.remove(profile.id)?.stop(force = true)
        val survivors = killAndWait(pids)
        if (survivors.isEmpty()) _runtime.update { it - profile.id }
        refreshEmulatorProcesses()
        return survivors
    }

    /** The same, for emulators that don't belong to any device DroidHub knows. */
    suspend fun forceKill(processes: List<EmulatorProcess>): List<Long> {
        val survivors = killAndWait(processes.map { it.pid })
        refreshEmulatorProcesses()
        return survivors
    }

    private suspend fun killAndWait(pids: List<Long>): List<Long> = withContext(Dispatchers.IO) {
        pids.forEach(EmulatorProcesses::kill)
        val deadline = System.currentTimeMillis() + FORCE_KILL_WAIT_MILLIS
        while (pids.any(EmulatorProcesses::isAlive) && System.currentTimeMillis() < deadline) delay(250)
        pids.filter(EmulatorProcesses::isAlive)
    }

    suspend fun restart(profile: DeviceProfile) {
        stop(profile)
        start(_devices.value.firstOrNull { it.id == profile.id } ?: profile)
    }

    suspend fun stopAll() {
        instances.keys.toList().forEach { id ->
            runCatching { instances[id]?.stop(force = false) }
            instances.remove(id)
        }
    }

    fun runningCount(): Int = instances.values.count { it.state.value.state != DeviceRunState.STOPPED && it.state.value.state != DeviceRunState.FAILED }

    private fun requireStopped(profile: DeviceProfile) {
        val state = _runtime.value[profile.id]?.state
        if (state != null && state != DeviceRunState.STOPPED && state != DeviceRunState.FAILED) {
            throw EngineException("Stop the device first")
        }
    }

    // ---- Backup ----

    /** Zips the device's data plus its profile. Returns the created archive. */
    suspend fun backup(profile: DeviceProfile, onProgress: (String) -> Unit = {}): Path = withContext(Dispatchers.IO) {
        requireStopped(profile)
        val engine = engineFor(profile.engine)
        val dir = engine.dataDirectories(profile).first()
        if (!dir.exists()) throw EngineException("Device data not found: $dir")
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val target = paths.backups.resolve("${safeIdentifier(profile.name)}-$stamp.zip")
        val meta = AppJson.encodeToString(DeviceProfile.serializer(), profile).toByteArray()
        // Lock files belong to the instance that made them and would block a restored device from starting.
        Archives.zipDirectory(
            dir, target, mapOf(BACKUP_PROFILE_ENTRY to meta),
            exclude = { path -> path.any { it.toString().endsWith(".lock") } },
            onProgress = onProgress,
        )
        target
    }

    /** Recreates a device from a backup as a new device, leaving any original untouched. */
    suspend fun restore(backup: Path): DeviceProfile = withContext(Dispatchers.IO) {
        val temp = Files.createTempDirectory(paths.devices.createDirectories(), ".restore-")
        try {
            Archives.extractZip(backup, temp)
            // Backups made before the rename carry the profile under the old name.
            val metaFile = listOf(BACKUP_PROFILE_ENTRY, LEGACY_BACKUP_PROFILE_ENTRY).map(temp::resolve).firstOrNull { it.exists() }
                ?: throw EngineException("Not a DroidHub backup")
            val original = AppJson.decodeFromString(DeviceProfile.serializer(), Files.readString(metaFile))
            Files.delete(metaFile)
            val id = UUID.randomUUID().toString()
            val profile = original.copy(
                id = id,
                name = "${original.name} (restored)",
                avdName = if (original.engine == EngineKind.GOOGLE_EMULATOR) uniqueAvdName("${original.name}_restored") else null,
                external = false,
                // A backup can come from another PC, so it comes back to the usual place.
                location = null,
                createdAtMillis = System.currentTimeMillis(),
                lastUsedAtMillis = null,
            )
            val engine = engineFor(profile.engine)
            val dest = engine.restoreTarget(profile)
            dest.parent?.createDirectories()
            try {
                Archives.copyRecursively(temp, dest)
                val stored = engine.adoptCopiedData(profile)
                persist { it + stored }
                stored
            } catch (e: Exception) {
                // A half-restored device must not stay on disk where it could be mistaken for a real one.
                runCatching { Archives.deleteRecursively(dest) }
                throw e
            }
        } finally {
            Archives.deleteRecursively(temp)
        }
    }

    // ---- Snapshots ----

    suspend fun snapshots(profile: DeviceProfile): List<SnapshotInfo> = engineFor(profile.engine).listSnapshots(profile, activeInstance(profile))

    suspend fun createSnapshot(profile: DeviceProfile, name: String) = engineFor(profile.engine).createSnapshot(profile, activeInstance(profile), name)

    suspend fun restoreSnapshot(profile: DeviceProfile, name: String) = engineFor(profile.engine).restoreSnapshot(profile, activeInstance(profile), name)

    suspend fun deleteSnapshot(profile: DeviceProfile, name: String) = engineFor(profile.engine).deleteSnapshot(profile, activeInstance(profile), name)

    private fun activeInstance(profile: DeviceProfile): RunningDevice? =
        instances[profile.id]?.takeIf { it.state.value.state == DeviceRunState.RUNNING || it.state.value.state == DeviceRunState.BOOTING }

    fun logFileOf(profile: DeviceProfile): Path? = instances[profile.id]?.logFile()

    /** The folder holding the device's own data, for opening it in the file manager. */
    fun dataFolder(profile: DeviceProfile): Path? = runCatching { engineFor(profile.engine).dataDirectories(profile).firstOrNull() }.getOrNull()

    private fun engineFor(kind: EngineKind) = engines[kind] ?: throw EngineException("Engine unavailable: $kind")

    private fun persist(change: (List<DeviceProfile>) -> List<DeviceProfile>) {
        val external = _devices.value.filter { it.external }
        val next = change(owned())
        store.save(next.filterNot { it.external })
        _devices.value = next + external
    }

    companion object {
        const val BACKUP_PROFILE_ENTRY = "droidhub-profile.json"
        const val LEGACY_BACKUP_PROFILE_ENTRY = "droidlab-profile.json"
        const val STARTED_OUTSIDE = "Started outside DroidHub"
        private const val FORCE_KILL_WAIT_MILLIS = 10_000L

        /**
         * Adds a RUNNING entry for each known AVD that adb reports but DroidHub didn't start, and clears the
         * entry once it stops. Devices DroidHub started ([managedIds]) keep their own, more detailed state.
         */
        fun mergeOutsideRuns(
            current: Map<String, RunningState>,
            devices: List<DeviceProfile>,
            runningAvds: Map<String, String>,
            managedIds: Set<String>,
        ): Map<String, RunningState> {
            val result = current.filterValues { it.message != STARTED_OUTSIDE }.toMutableMap()
            for (device in devices) {
                if (device.id in managedIds) continue
                val serial = runningAvds[device.avdName ?: continue] ?: continue
                result[device.id] = RunningState(DeviceRunState.RUNNING, serial = serial, message = STARTED_OUTSIDE)
            }
            return result
        }
    }
}
