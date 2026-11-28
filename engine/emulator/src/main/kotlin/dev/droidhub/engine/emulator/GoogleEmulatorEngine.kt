package dev.droidhub.engine.emulator

import dev.droidhub.adb.AdbClient
import dev.droidhub.adb.AdbValidation
import dev.droidhub.engine.Diagnostics
import dev.droidhub.engine.EngineException
import dev.droidhub.engine.EngineStatus
import dev.droidhub.engine.RunningDevice
import dev.droidhub.engine.RunningState
import dev.droidhub.engine.VirtualizationEngine
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.Diagnosis
import dev.droidhub.model.EngineKind
import dev.droidhub.model.InstalledImage
import dev.droidhub.model.SnapshotInfo
import dev.droidhub.platform.AcceleratorKind
import dev.droidhub.platform.AcceleratorStatus
import dev.droidhub.platform.Archives
import dev.droidhub.platform.Exec
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.ManagedProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * Drives Google's Android Emulator. Kept separate from plain QEMU: AVD layout, SDK images and the console
 * protocol are specific to this distribution.
 */
class GoogleEmulatorEngine(
    private val backend: HostBackend,
    private val sdkRoot: () -> Path?,
    /** Optional folder holding the emulator binary when it isn't at `<sdk>/emulator`. */
    private val emulatorDirOverride: () -> Path? = { null },
    private val avdHome: () -> Path,
    private val adb: AdbClient,
    private val logsDir: () -> Path,
    private val scope: CoroutineScope,
    // A first start of a recent image took 98 s alone, but over 9 minutes on a PC busy with other VMs.
    private val bootTimeoutMillis: Long = 20 * 60_000,
    /**
     * True when devices are shown inside the app rather than in the emulator's own window. The emulator then starts with
     * `-qt-hide-window`: it runs as usual, with its window hidden. (`-no-window` uses a separate headless binary that
     * didn't start here, see docs/VERIFICATION.md.)
     */
    private val hideWindow: () -> Boolean = { false },
) : VirtualizationEngine {

    override val kind = EngineKind.GOOGLE_EMULATOR

    private fun binary(): Path? = (emulatorDirOverride() ?: sdkRoot()?.resolve("emulator"))
        ?.resolve(backend.executableName("emulator"))?.takeIf { it.exists() }

    private fun environment(home: Path = avdHome()): Map<String, String> = buildMap {
        sdkRoot()?.let {
            put("ANDROID_HOME", it.absolutePathString())
            put("ANDROID_SDK_ROOT", it.absolutePathString())
        }
        put("ANDROID_AVD_HOME", home.absolutePathString())
    }

    override suspend fun probe(): EngineStatus {
        val bin = binary() ?: return EngineStatus(
            kind, available = false,
            messageJa = "Android Emulator が見つかりません。Settings からインストールできます。",
            messageEn = "Android Emulator not found. It can be installed from Settings.",
        )
        val version = Exec.run(listOf(bin.toString(), "-version"), timeoutMillis = 20_000, charset = Exec.nativeCharset)
            .stdout.lineSequence().firstOrNull { it.contains("version") }
            ?.substringAfter("version")?.trim()?.substringBefore(" (")
        val check = Exec.run(listOf(bin.toString(), "-accel-check"), timeoutMillis = 20_000, charset = Exec.nativeCharset)
        return EngineStatus(kind, available = true, binary = bin, version = version, accelerator = parseAccelCheck(check.combined, check.exitCode))
    }

    /** `-accel-check` prints a status number then a message; 0 means usable. */
    private fun parseAccelCheck(output: String, exitCode: Int): AcceleratorStatus {
        val body = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it != "accel:" && it != "accel" }.toList()
        val message = body.drop(1).joinToString(" ").ifBlank { output.trim() }
        val code = body.firstOrNull()?.toIntOrNull() ?: exitCode
        val type = when {
            message.contains("WHPX", true) -> AcceleratorKind.WHPX
            message.contains("Hypervisor", true) -> AcceleratorKind.HVF
            message.contains("KVM", true) -> AcceleratorKind.KVM
            else -> AcceleratorKind.NONE
        }
        return AcceleratorStatus(type, code == 0, message)
    }

    override suspend fun create(profile: DeviceProfile, image: InstalledImage): DeviceProfile = withContext(Dispatchers.IO) {
        val avdName = requireNotNull(profile.avdName)
        val dir = avdDir(profile)
        if (Files.exists(AvdFiles.iniFile(avdHome(), avdName)) || dir.exists()) throw EngineException("AVD already exists: $avdName")
        val stored = profile.copy(dataDir = dir.toString())
        AvdFiles.write(avdHome(), stored, image.metadata, AvdFiles.sysDirFor(image.metadata, Path.of(image.path), sdkRoot()), dir)
        stored
    }

    override suspend fun update(profile: DeviceProfile, image: InstalledImage?): DeviceProfile = withContext(Dispatchers.IO) {
        if (profile.external) throw EngineException("External AVDs are read-only")
        val meta = image?.metadata ?: profile.image ?: throw EngineException("Image information unavailable")
        AvdFiles.write(avdHome(), profile, meta, image?.let { AvdFiles.sysDirFor(meta, Path.of(it.path), sdkRoot()) }, avdDir(profile))
        profile
    }

    override suspend fun delete(profile: DeviceProfile) = withContext(Dispatchers.IO) {
        if (profile.external) throw EngineException("External AVDs aren't deleted by DroidHub")
        val avdName = requireNotNull(profile.avdName)
        // Only the device's own folder: in a chosen location, that's the "<name>.avd" folder made for it there.
        Archives.deleteRecursively(avdDir(profile))
        Files.deleteIfExists(AvdFiles.iniFile(avdHome(), avdName))
        Unit
    }

    override suspend fun duplicate(profile: DeviceProfile, newProfile: DeviceProfile): DeviceProfile = withContext(Dispatchers.IO) {
        val from = avdDir(profile)
        val newName = requireNotNull(newProfile.avdName)
        // A copy goes beside the original when that one is in a folder of the user's choosing.
        val copy = newProfile.copy(location = newProfile.location.takeUnless { profile.external })
        val to = avdDir(copy)
        if (to.exists()) throw EngineException("AVD already exists: $newName")
        Archives.copyRecursively(from, to, AvdFiles::isCopyExcluded)
        val meta = newProfile.image ?: profile.image ?: throw EngineException("Image information unavailable")
        val stored = copy.copy(dataDir = to.toString(), external = false)
        AvdFiles.fixUpCopy(avdHome(), stored, meta, to)
        stored
    }

    override suspend fun adoptCopiedData(profile: DeviceProfile): DeviceProfile = withContext(Dispatchers.IO) {
        val meta = profile.image ?: throw EngineException("Image information unavailable")
        val dir = avdDir(profile)
        val stored = profile.copy(dataDir = dir.toString(), external = false)
        AvdFiles.fixUpCopy(avdHome(), stored, meta, dir)
        stored
    }

    override fun restoreTarget(profile: DeviceProfile): Path = avdDir(profile)

    private fun sourceHome(profile: DeviceProfile): Path =
        if (profile.external) backend.locations.externalAvdHome else avdHome()

    /**
     * The device's own folder: `<name>.avd` in the folder chosen for it when it was made, or beside its pointer file as
     * usual. The pointer file always stays in the AVD folder, which is where the emulator looks a device up.
     */
    private fun avdDir(profile: DeviceProfile): Path {
        val name = requireNotNull(profile.avdName)
        return profile.location?.takeUnless { profile.external }?.let { Path.of(it).resolve("$name.avd") }
            ?: AvdFiles.avdDir(sourceHome(profile), name)
    }

    override fun dataDirectories(profile: DeviceProfile): List<Path> = listOf(avdDir(profile))

    /** What to run and in what environment. A custom Emulator folder is the user's own choice, so it's kept as it is. */
    private fun launchPlan(realBinary: Path, home: Path, avdName: String): Pair<Path, Map<String, String>> {
        val sdk = sdkRoot() ?: return realBinary to environment(home)
        val paths = backend.emulatorLaunchPaths(sdk, home, avdName) ?: return realBinary to environment(home)
        val binary = if (emulatorDirOverride() == null) paths.sdk.resolve("emulator").resolve(realBinary.fileName) else realBinary
        return binary to environment(home) + paths.environment
    }

    override suspend fun start(profile: DeviceProfile, image: InstalledImage?): RunningDevice {
        val realBinary = binary() ?: throw EngineException("Android Emulator is not installed")
        val avdName = requireNotNull(profile.avdName)
        val home = sourceHome(profile)
        val port = findFreeConsolePort()
        val grpcPort = findFreeGrpcPort(port)
        val (bin, env) = withContext(Dispatchers.IO) { launchPlan(realBinary, home, avdName) }
        val args = buildArguments(bin, profile, port, grpcPort)
        val logFile = logsDir().resolve("emulator-$avdName.log").toFile()
        val process = try {
            // The emulator prints UTF-8 whatever the system's code page is.
            ManagedProcess.start(args, scope, env, bin.parent, logFile, Charsets.UTF_8)
        } catch (e: IOException) {
            throw EngineException("Couldn't start the emulator: ${e.message}", cause = e)
        }
        return EmulatorInstance(profile.id, process, "emulator-$port", logFile.toPath(), adb, scope, bootTimeoutMillis).also { it.watch() }
    }

    /**
     * [grpcPort] turns on the emulator's gRPC service, which is how DroidHub shows and controls the screen (as Android
     * Studio does). Every call then needs the token the emulator writes into its discovery file, which only this user
     * can read, so other programs on the PC can't use it.
     */
    fun buildArguments(bin: Path, profile: DeviceProfile, consolePort: Int, grpcPort: Int? = null): List<String> = buildList {
        add(bin.toString())
        add("-avd"); add(requireNotNull(profile.avdName))
        add("-port"); add(consolePort.toString())
        if (grpcPort != null && profile.extraArgs.none { it == "-grpc" || it == "-grpc-use-jwt" }) {
            add("-grpc"); add(grpcPort.toString())
            add("-grpc-use-token")
        }
        add("-gpu"); add(AvdFiles.gpuArg(profile.gpu))
        add("-netspeed"); add(AvdFiles.networkSpeed(profile.network))
        if (hideWindow() && "-qt-hide-window" !in profile.extraArgs && "-no-window" !in profile.extraArgs) add("-qt-hide-window")
        addAll(profile.extraArgs)
    }

    /** Valid console ports are even numbers from 5554 to 5682; the next odd port is reserved for adb. */
    private suspend fun findFreeConsolePort(): Int = withContext(Dispatchers.IO) {
        (5554..5682 step 2).firstOrNull { p -> isFree(p) && isFree(p + 1) }
            ?: throw EngineException("No free emulator console port (5554-5682)")
    }

    /** Android Studio's habit, 8554 for the emulator on console 5554, when that's free; otherwise any free one nearby. */
    private suspend fun findFreeGrpcPort(consolePort: Int): Int? = withContext(Dispatchers.IO) {
        (listOf(consolePort + 3000) + (8554..8700)).firstOrNull { isFree(it) }
    }

    private fun isFree(port: Int): Boolean =
        runCatching { ServerSocket(port).use { true } }.getOrDefault(false)

    // ---- Snapshots: online through the console; offline by inspecting or changing the snapshots directory. ----

    private fun snapshotsDir(profile: DeviceProfile) =
        avdDir(profile).resolve("snapshots")

    override suspend fun listSnapshots(profile: DeviceProfile, running: RunningDevice?): List<SnapshotInfo> = withContext(Dispatchers.IO) {
        val dir = snapshotsDir(profile)
        if (!dir.isDirectory()) return@withContext emptyList()
        dir.listDirectoryEntries().filter { it.isDirectory() }.map {
            SnapshotInfo(it.name, if (it.name == "default_boot") "Quick Boot" else null)
        }.sortedBy { it.name }
    }

    override suspend fun createSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) {
        requireName(name)
        val serial = runningSerial(running)
        ensureOk(adb.emu(serial, "avd", "snapshot", "save", name, timeoutMillis = 180_000), "save")
    }

    override suspend fun restoreSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) {
        requireName(name)
        val serial = runningSerial(running)
        ensureOk(adb.emu(serial, "avd", "snapshot", "load", name, timeoutMillis = 180_000), "load")
    }

    override suspend fun deleteSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) {
        requireName(name)
        if (running != null) {
            ensureOk(adb.emu(runningSerial(running), "avd", "snapshot", "delete", name), "delete")
        } else withContext(Dispatchers.IO) {
            Archives.deleteRecursively(snapshotsDir(profile).resolve(name))
        }
    }

    private fun requireName(name: String) {
        if (!AdbValidation.isSnapshotName(name)) throw EngineException("Snapshot names may only contain letters, digits, '.', '_' and '-'")
    }

    private fun runningSerial(running: RunningDevice?): String =
        running?.state?.value?.serial ?: throw EngineException("Start the device to use this snapshot operation")

    private fun ensureOk(result: dev.droidhub.platform.ExecResult, op: String) {
        if (!result.isSuccess || result.stdout.contains("KO:")) {
            throw EngineException("Snapshot $op failed: ${result.combined.trim()}")
        }
    }

    override fun limitations() = backend.notes()
}

/** Follows one emulator process through boot to exit. */
private class EmulatorInstance(
    override val profileId: String,
    private val process: ManagedProcess,
    private val serial: String,
    private val log: Path,
    private val adb: AdbClient,
    private val scope: CoroutineScope,
    private val bootTimeoutMillis: Long,
) : RunningDevice {
    private val _state = MutableStateFlow(
        RunningState(DeviceRunState.STARTING, serial = serial, pid = process.pid),
    )
    override val state: StateFlow<RunningState> = _state.asStateFlow()

    @Volatile private var stopRequested = false

    override fun logFile(): Path = log

    fun watch() {
        scope.launch {
            val code = process.awaitExit()
            val recent = process.recentLines()
            // A deliberate stop or an exit after a successful boot isn't a failure.
            _state.update { s ->
                if (stopRequested || s.state == DeviceRunState.RUNNING || code == 0) {
                    s.copy(state = DeviceRunState.STOPPED, message = null, logTail = recent, pid = null)
                } else {
                    s.copy(
                        state = DeviceRunState.FAILED,
                        message = "Exit code $code",
                        diagnosis = Diagnostics.analyze(recent, code),
                        logTail = recent,
                        pid = null,
                    )
                }
            }
        }
        scope.launch {
            val deadline = System.currentTimeMillis() + bootTimeoutMillis
            _state.update { it.copy(state = DeviceRunState.BOOTING) }
            while (process.isAlive && System.currentTimeMillis() < deadline && !stopRequested) {
                val booted = runCatching { adb.isBootCompleted(serial) }.getOrDefault(false)
                if (booted) {
                    _state.update { it.copy(state = DeviceRunState.RUNNING, bootVerified = true, logTail = process.recentLines()) }
                    return@launch
                }
                _state.update { if (it.state == DeviceRunState.BOOTING) it.copy(logTail = process.recentLines()) else it }
                delay(3_000)
            }
            if (process.isAlive && !stopRequested) {
                _state.update {
                    it.copy(message = "Boot not confirmed within ${bootTimeoutMillis / 60_000} min; the device is still running.")
                }
            }
        }
    }

    override suspend fun stop(force: Boolean) {
        stopRequested = true
        // Only a booted device has a Quick Boot snapshot worth waiting for. One still booting may not even answer.
        val booted = _state.value.bootVerified
        _state.update { it.copy(state = DeviceRunState.STOPPING) }
        // The VM runs as a child of the launcher and holds the AVD's lock files until it exits.
        val vmProcesses = process.process.descendants().toList()
        if (!force) {
            runCatching { adb.emu(serial, "kill", timeoutMillis = if (booted) 15_000 else UNBOOTED_CONSOLE_MILLIS) }
            // Saving the Quick Boot snapshot on exit takes a while; killing early would discard or damage it.
            val until = System.currentTimeMillis() + if (booted) GRACEFUL_STOP_MILLIS else UNBOOTED_STOP_MILLIS
            while (process.isAlive && System.currentTimeMillis() < until) delay(500)
        }
        if (process.isAlive) {
            process.destroy(force = true)
        }
        // Reporting STOPPED while the VM still holds its locks would make an immediate restart fail.
        val vmDeadline = System.currentTimeMillis() + VM_EXIT_MILLIS
        vmProcesses.forEach { if (it.isAlive) it.destroyForcibly() }
        while ((process.isAlive || vmProcesses.any { it.isAlive }) && System.currentTimeMillis() < vmDeadline) delay(500)
        val survivors = vmProcesses.filter { it.isAlive }.map { it.pid() } + listOfNotNull(process.pid.takeIf { process.isAlive })
        _state.update {
            if (survivors.isEmpty()) {
                it.copy(state = DeviceRunState.STOPPED, pid = null)
            } else {
                // Saying it stopped would be untrue, and the next start would fail on the locks it still holds.
                val pids = survivors.distinct().joinToString(", ")
                it.copy(
                    state = DeviceRunState.FAILED,
                    pid = null,
                    message = "The VM didn't exit (PID $pids)",
                    diagnosis = Diagnosis(
                        "仮想マシンが終了しませんでした（PID $pids）",
                        "The virtual machine didn't exit (PID $pids)",
                        "タスクマネージャーでこの PID を終了してください。終了できない場合は Windows の再起動が必要です。",
                        "End this PID in your system's process manager. If it won't end, restart the computer.",
                    ),
                )
            }
        }
    }

    private companion object {
        const val GRACEFUL_STOP_MILLIS = 120_000L
        const val UNBOOTED_CONSOLE_MILLIS = 5_000L
        const val UNBOOTED_STOP_MILLIS = 5_000L
        const val VM_EXIT_MILLIS = 20_000L
    }
}
