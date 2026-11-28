package dev.droidhub.engine.qemu

import dev.droidhub.adb.AdbClient
import dev.droidhub.adb.AdbValidation
import dev.droidhub.engine.Diagnostics
import dev.droidhub.engine.EngineException
import dev.droidhub.engine.EngineStatus
import dev.droidhub.engine.RunningDevice
import dev.droidhub.engine.RunningState
import dev.droidhub.engine.VirtualizationEngine
import dev.droidhub.model.Abi
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.InstalledImage
import dev.droidhub.model.NetworkMode
import dev.droidhub.model.QemuDeviceConfig
import dev.droidhub.model.QemuGpu
import dev.droidhub.model.SnapshotInfo
import dev.droidhub.platform.AcceleratorKind
import dev.droidhub.platform.AcceleratorStatus
import dev.droidhub.platform.Archives
import dev.droidhub.platform.Exec
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostOs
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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

/** Everything [QemuArgs] needs, so argument generation stays pure and unit-testable. */
data class QemuLaunchPlan(
    val binary: String,
    val profile: DeviceProfile,
    val config: QemuDeviceConfig,
    val accelArgs: List<String>,
    val cpuModel: String,
    val adbPort: Int,
    val qmpPort: Int,
    val firmware: String?,
    val isArmGuest: Boolean,
)

object QemuArgs {
    fun build(plan: QemuLaunchPlan): List<String> = buildList {
        val p = plan.profile
        val c = plan.config
        add(plan.binary)
        add("-name"); add("droidhub-${p.id.take(8)}")
        add("-machine"); add(c.machine ?: if (plan.isArmGuest) "virt" else "pc")
        addAll(plan.accelArgs)
        add("-cpu"); add(c.cpuModel ?: plan.cpuModel)
        add("-smp"); add(p.cpuCores.toString())
        add("-m"); add(p.ramMb.toString())

        plan.firmware?.let {
            add("-drive"); add("if=pflash,format=raw,readonly=on,file=${escapeOption(it)}")
        }
        c.diskPath?.let {
            add("-drive"); add("file=${escapeOption(it)},format=${c.diskFormat},if=${c.diskInterface}")
        }
        c.isoPath?.let {
            add("-cdrom"); add(it)
        }
        add("-boot"); add(if (c.isoPath != null && c.bootFromIso) "order=dc,menu=off" else "order=cd,menu=off")

        if (p.network == NetworkMode.NONE) {
            add("-nic"); add("none")
        } else {
            // Loopback-only forward: the guest's adbd must not be reachable from the LAN.
            add("-netdev"); add("user,id=net0,hostfwd=tcp:127.0.0.1:${plan.adbPort}-:5555")
            add("-device"); add("${c.nicModel},netdev=net0")
        }

        when (c.gpu) {
            QemuGpu.STD -> if (plan.isArmGuest) { add("-device"); add("virtio-gpu-pci") } else { add("-vga"); add("std") }
            QemuGpu.VIRTIO -> { add("-device"); add("virtio-vga") }
            QemuGpu.VIRTIO_GL -> { add("-device"); add("virtio-vga-gl") }
        }
        val glDisplay = c.gpu == QemuGpu.VIRTIO_GL
        c.display.arg?.let {
            add("-display"); add(if (glDisplay && it != "none") "$it,gl=on" else it)
        }
        add("-usb")
        add("-device"); add("usb-tablet")
        add("-qmp"); add("tcp:127.0.0.1:${plan.qmpPort},server=on,wait=off")
        addAll(p.extraArgs)
    }

    /** In QEMU option strings a comma is the separator, escaped by doubling. */
    fun escapeOption(value: String) = value.replace(",", ",,")
}

/**
 * Profile presets for each distribution. Bliss's own QEMU guide requires q35 + UEFI + virtio; old Android-x86
 * kernels lack virtio GPU drivers and only work with plain VGA and IDE.
 */
object QemuProfiles {
    fun defaultsFor(image: InstalledImage): QemuDeviceConfig {
        val meta = image.metadata
        val arm = meta.abi.isArm
        val api = meta.apiLevel ?: 0
        return when {
            arm -> QemuDeviceConfig(machine = "virt", diskInterface = "virtio", nicModel = "virtio-net-pci", gpu = QemuGpu.STD)
            meta.source == ImageSource.BLISS_OS -> QemuDeviceConfig(machine = "q35", diskInterface = "virtio", nicModel = "virtio-net-pci", gpu = QemuGpu.VIRTIO)
            api >= 26 -> QemuDeviceConfig(machine = "q35", diskInterface = "virtio", nicModel = "virtio-net-pci", gpu = QemuGpu.VIRTIO)
            api in 19..25 -> QemuDeviceConfig(machine = "pc", diskInterface = "ide", nicModel = "e1000", gpu = QemuGpu.STD)
            else -> QemuDeviceConfig(machine = "pc", diskInterface = "ide", nicModel = "pcnet", gpu = QemuGpu.STD)
        }
    }
}

class QemuEngine(
    private val backend: HostBackend,
    private val devicesRoot: () -> Path,
    private val qemuDirOverride: () -> Path?,
    private val adb: AdbClient,
    private val logsDir: () -> Path,
    private val scope: CoroutineScope,
    private val bootTimeoutMillis: Long = 10 * 60_000,
) : VirtualizationEngine {

    override val kind = EngineKind.QEMU

    private fun searchDirs() = listOfNotNull(qemuDirOverride()) + backend.qemuSearchDirs

    /** Finds a QEMU tool: explicit setting first, then well-known folders, then PATH. */
    fun find(tool: String): Path? {
        val name = backend.executableName(tool)
        return searchDirs().map { it.resolve(name) }.firstOrNull { it.isRegularFile() } ?: backend.findOnPath(tool)
    }

    private fun systemBinary(abi: Abi): String = when {
        abi.isArm -> "qemu-system-aarch64"
        abi == Abi.X86 -> "qemu-system-x86_64"
        else -> "qemu-system-x86_64"
    }

    override suspend fun probe(): EngineStatus {
        val primary = if (backend.host.arch == HostArch.ARM64) "qemu-system-aarch64" else "qemu-system-x86_64"
        val bin = find(primary) ?: find("qemu-system-x86_64") ?: find("qemu-system-aarch64")
            ?: return EngineStatus(
                kind, available = false,
                messageJa = "QEMU は未導入です。Android-x86 など PC 向けの Android を使うときに必要です。",
                messageEn = "QEMU isn't installed. It's needed for Android for PCs, such as Android-x86.",
            )
        val version = Exec.run(listOf(bin.toString(), "--version"), timeoutMillis = 15_000, charset = Exec.nativeCharset)
            .stdout.lineSequence().firstOrNull()?.substringAfter("version ")?.substringBefore(' ')?.trim()
        return EngineStatus(kind, available = true, binary = bin, version = version, accelerator = probeAcceleration(bin))
    }

    private var cachedAccel: AcceleratorStatus? = null

    /** Combines the OS check with the accelerators this specific QEMU build actually reports. */
    private suspend fun probeAcceleration(bin: Path): AcceleratorStatus {
        val osStatus = backend.probeAccelerator()
        val help = Exec.run(listOf(bin.toString(), "-accel", "help"), timeoutMillis = 15_000, charset = Exec.nativeCharset).combined
        val name = when (osStatus.kind) {
            AcceleratorKind.WHPX -> "whpx"
            AcceleratorKind.HVF -> "hvf"
            AcceleratorKind.KVM -> "kvm"
            AcceleratorKind.NONE -> null
        }
        val built = name != null && help.lineSequence().any { it.trim().equals(name, ignoreCase = true) }
        val result = when {
            name == null -> osStatus
            !built -> osStatus.copy(usable = false, detail = "This QEMU build doesn't include $name; using TCG software emulation")
            else -> osStatus.copy(detail = if (osStatus.detail == "Not checked yet") "QEMU reports $name is available" else osStatus.detail)
        }
        cachedAccel = result
        return result
    }

    /** Where an existing device keeps its disk: the folder made for it in a chosen location, or by its id as usual. */
    private fun deviceDir(profile: DeviceProfile): Path =
        profile.dataDir?.takeIf { profile.location != null }?.let(::Path) ?: devicesRoot().resolve(profile.id)

    /**
     * Where a new device goes. In a location the user chose, it gets a folder named after it, so it can be told apart from
     * whatever else is there; the id keeps two devices of the same name apart.
     */
    private fun newDeviceDir(profile: DeviceProfile): Path =
        profile.location?.let { Path(it).resolve(profile.name.replace(Regex("""[^\w.\-]"""), "_").take(40) + "-" + profile.id.take(8)) }
            ?: devicesRoot().resolve(profile.id)

    /** Common firmware locations for x86 UEFI (q35 guests) per QEMU's packaging on each OS. */
    fun findUefiFirmware(arm: Boolean): String? {
        val names = if (arm) listOf("edk2-aarch64-code.fd") else listOf("edk2-x86_64-code.fd", "OVMF_CODE.fd", "OVMF.fd")
        val shareDirs = buildList {
            searchDirs().forEach { d ->
                add(d.resolve("share")); add(d.resolve("share/qemu")); d.parent?.resolve("share/qemu")?.let(::add)
            }
            if (backend.host.os == HostOs.LINUX) {
                addAll(listOf("/usr/share/qemu", "/usr/share/OVMF", "/usr/share/ovmf", "/usr/share/ovmf/x64", "/usr/share/edk2/x64", "/usr/share/AAVMF").map(::Path))
            }
        }
        return shareDirs.flatMap { d -> names.map { d.resolve(it) } }.firstOrNull { it.isRegularFile() }?.toString()
    }

    private suspend fun qemuImg(vararg args: String, timeoutMillis: Long = 600_000): dev.droidhub.platform.ExecResult {
        val tool = find("qemu-img") ?: throw EngineException("qemu-img not found. Install QEMU or configure its folder in Settings.")
        return Exec.run(listOf(tool.toString()) + args, timeoutMillis = timeoutMillis, charset = Exec.nativeCharset)
    }

    private suspend fun qemuImgOk(vararg args: String) {
        val r = qemuImg(*args)
        if (!r.isSuccess) throw EngineException("qemu-img ${args.firstOrNull()}: ${r.combined.trim()}")
    }

    override suspend fun create(profile: DeviceProfile, image: InstalledImage): DeviceProfile = withContext(Dispatchers.IO) {
        val dir = newDeviceDir(profile)
        if (profile.location != null && dir.exists()) throw EngineException("Folder already exists: $dir")
        dir.createDirectories()
        val base = QemuProfiles.defaultsFor(image)
        val given = profile.qemu
        val disk = dir.resolve("disk.qcow2")
        val config = (given ?: base).let { cfg ->
            when (image.format) {
                ImageFormat.ISO -> {
                    qemuImgOk("create", "-f", "qcow2", disk.toString(), "${profile.storageMb}M")
                    cfg.copy(isoPath = image.path, diskPath = disk.toString(), diskFormat = "qcow2", bootFromIso = true)
                }
                else -> {
                    val inspection = ImageInspector.plan(image.format)
                    val qemuFormat = inspection.qemuFormat
                        ?: throw EngineException(inspection.explanationEn)
                    val baseImage = if (inspection.action == ImageAction.CONVERT_THEN_BOOT) {
                        val converted = dir.resolve("base.qcow2")
                        qemuImgOk("convert", "-p", "-f", qemuFormat, "-O", "qcow2", image.path, converted.toString())
                        converted to "qcow2"
                    } else Path(image.path) to qemuFormat
                    // Overlay disk: the imported image stays pristine and can back several devices.
                    qemuImgOk("create", "-f", "qcow2", "-F", baseImage.second, "-b", baseImage.first.toString(), disk.toString(), "${profile.storageMb}M")
                    cfg.copy(isoPath = null, diskPath = disk.toString(), diskFormat = "qcow2", bootFromIso = false)
                }
            }
        }
        val firmwareRequired = config.machine == "q35" && image.metadata.source == ImageSource.BLISS_OS || image.metadata.abi.isArm
        val firmware = config.firmwarePath ?: if (firmwareRequired) findUefiFirmware(image.metadata.abi.isArm) else null
        profile.copy(
            dataDir = dir.toString(),
            qemu = config.copy(firmwarePath = firmware),
        )
    }

    override suspend fun update(profile: DeviceProfile, image: InstalledImage?): DeviceProfile = profile

    override suspend fun delete(profile: DeviceProfile) = withContext(Dispatchers.IO) {
        Archives.deleteRecursively(deviceDir(profile))
    }

    override suspend fun duplicate(profile: DeviceProfile, newProfile: DeviceProfile): DeviceProfile = withContext(Dispatchers.IO) {
        val from = deviceDir(profile)
        val to = newDeviceDir(newProfile)
        Archives.copyRecursively(from, to) { false }
        val cfg = requireNotNull(profile.qemu)
        val newDisk = cfg.diskPath?.let { to.resolve(Path(it).fileName).toString() }
        // Overlay disks store the base path, so a converted base needs rebasing to the clone's copy.
        val base = to.resolve("base.qcow2")
        if (newDisk != null && base.exists()) qemuImgOk("rebase", "-u", "-f", "qcow2", "-F", "qcow2", "-b", base.toString(), newDisk)
        newProfile.copy(dataDir = to.toString(), qemu = cfg.copy(diskPath = newDisk))
    }

    override fun dataDirectories(profile: DeviceProfile): List<Path> = listOf(deviceDir(profile))

    override fun restoreTarget(profile: DeviceProfile): Path = newDeviceDir(profile)

    override suspend fun adoptCopiedData(profile: DeviceProfile): DeviceProfile = withContext(Dispatchers.IO) {
        val dir = newDeviceDir(profile)
        val cfg = requireNotNull(profile.qemu)
        val disk = cfg.diskPath?.let { dir.resolve(Path(it).fileName).toString() }
        val base = dir.resolve("base.qcow2")
        if (disk != null && base.exists()) qemuImgOk("rebase", "-u", "-f", "qcow2", "-F", "qcow2", "-b", base.toString(), disk)
        profile.copy(dataDir = dir.toString(), qemu = cfg.copy(diskPath = disk), external = false)
    }

    override suspend fun start(profile: DeviceProfile, image: InstalledImage?): RunningDevice {
        val config = profile.qemu ?: throw EngineException("Missing QEMU settings")
        val abi = image?.metadata?.abi ?: profile.image?.abi ?: Abi.X86_64
        val binary = config.binaryOverride?.let(::Path) ?: find(systemBinary(abi))
            ?: throw EngineException("${systemBinary(abi)} not found. Install QEMU or configure its folder in Settings.")
        val accel = cachedAccel ?: probeAcceleration(binary)
        val hostNative = when (backend.host.arch) {
            HostArch.X86_64 -> !abi.isArm
            HostArch.ARM64 -> abi.isArm
        }
        val effective = if (hostNative) accel else accel.copy(usable = false)
        val adbPort = config.adbForwardPort?.takeIf(::portFree) ?: pickFreePort()
        val qmpPort = pickFreePort()
        val plan = QemuLaunchPlan(
            binary = binary.toString(),
            profile = profile,
            config = config,
            accelArgs = backend.qemuAccelArgs(effective),
            cpuModel = backend.qemuCpuModel(effective),
            adbPort = adbPort,
            qmpPort = qmpPort,
            firmware = config.firmwarePath,
            isArmGuest = abi.isArm,
        )
        val args = QemuArgs.build(plan)
        val logFile = logsDir().resolve("qemu-${profile.id.take(8)}.log").toFile()
        val process = try {
            ManagedProcess.start(args, scope, cwd = deviceDir(profile).takeIf { it.exists() }, logFile = logFile)
        } catch (e: IOException) {
            throw EngineException("Couldn't start QEMU: ${e.message}", cause = e)
        }
        val adbSerial = if (profile.network == NetworkMode.NONE) null else "127.0.0.1:$adbPort"
        return QemuInstance(profile.id, process, adbSerial, qmpPort, logFile.toPath(), adb, scope, bootTimeoutMillis).also { it.watch() }
    }

    private fun portFree(port: Int) = runCatching { ServerSocket(port, 1, InetAddress.getLoopbackAddress()).use { true } }.getOrDefault(false)

    private fun pickFreePort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    // ---- Snapshots: qcow2 internal snapshots via qemu-img, which needs the device powered off. ----

    private fun requireOffline(running: RunningDevice?) {
        if (running != null) throw EngineException("Stop the device first: QEMU snapshots are taken while powered off")
    }

    private fun diskOf(profile: DeviceProfile): String = profile.qemu?.diskPath ?: throw EngineException("This device has no disk")

    private fun requireName(name: String) {
        if (!AdbValidation.isSnapshotName(name)) throw EngineException("Snapshot names may only contain letters, digits, '.', '_' and '-'")
    }

    override suspend fun listSnapshots(profile: DeviceProfile, running: RunningDevice?): List<SnapshotInfo> {
        val disk = profile.qemu?.diskPath ?: return emptyList()
        if (!Path(disk).exists()) return emptyList()
        val r = qemuImg("snapshot", "-l", "-U", disk, timeoutMillis = 30_000)
        if (!r.isSuccess) return emptyList()
        return parseSnapshotList(r.stdout)
    }

    override suspend fun createSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) {
        requireOffline(running); requireName(name)
        qemuImgOk("snapshot", "-c", name, diskOf(profile))
    }

    override suspend fun restoreSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) {
        requireOffline(running); requireName(name)
        qemuImgOk("snapshot", "-a", name, diskOf(profile))
    }

    override suspend fun deleteSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) {
        requireOffline(running); requireName(name)
        qemuImgOk("snapshot", "-d", name, diskOf(profile))
    }

    override fun limitations() = backend.notes()

    companion object {
        /** Table form: `ID  TAG  VM SIZE  DATE  VM CLOCK  ICOUNT`. */
        fun parseSnapshotList(output: String): List<SnapshotInfo> =
            output.lineSequence()
                .dropWhile { !it.trimStart().startsWith("ID") }
                .drop(1)
                .mapNotNull { line ->
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size >= 2) SnapshotInfo(parts[1], parts.drop(2).joinToString(" ")) else null
                }
                .toList()
    }
}

private class QemuInstance(
    override val profileId: String,
    private val process: ManagedProcess,
    private val serial: String?,
    private val qmpPort: Int,
    private val log: Path,
    private val adb: AdbClient,
    private val scope: CoroutineScope,
    private val bootTimeoutMillis: Long,
) : RunningDevice {
    private val _state = MutableStateFlow(RunningState(DeviceRunState.STARTING, serial = serial, pid = process.pid))
    override val state: StateFlow<RunningState> = _state.asStateFlow()

    @Volatile private var stopRequested = false

    override fun logFile(): Path = log

    fun watch() {
        scope.launch {
            val code = process.awaitExit()
            val recent = process.recentLines()
            _state.update { s ->
                if (stopRequested || code == 0 || s.state == DeviceRunState.RUNNING) s.copy(state = DeviceRunState.STOPPED, pid = null, logTail = recent)
                else s.copy(state = DeviceRunState.FAILED, pid = null, logTail = recent, message = "Exit code $code", diagnosis = Diagnostics.analyze(recent, code))
            }
            serial?.let { s -> runCatching { adb.disconnect(s) } }
        }
        scope.launch {
            _state.update { it.copy(state = DeviceRunState.BOOTING) }
            if (serial == null) {
                _state.update { it.copy(state = DeviceRunState.RUNNING, message = "No network adapter, so ADB and boot detection aren't available.") }
                return@launch
            }
            val deadline = System.currentTimeMillis() + bootTimeoutMillis
            while (process.isAlive && System.currentTimeMillis() < deadline && !stopRequested) {
                val connected = runCatching { adb.connect(serial).stdout.contains("connected") }.getOrDefault(false)
                if (connected && runCatching { adb.isBootCompleted(serial) }.getOrDefault(false)) {
                    _state.update { it.copy(state = DeviceRunState.RUNNING, bootVerified = true, logTail = process.recentLines()) }
                    return@launch
                }
                _state.update { if (it.state == DeviceRunState.BOOTING) it.copy(logTail = process.recentLines()) else it }
                delay(5_000)
            }
            if (process.isAlive && !stopRequested) {
                // An ISO waiting at its installer has no adbd, so this is normal rather than an error.
                _state.update { it.copy(state = DeviceRunState.RUNNING, message = "ADB boot check timed out. An installer or a guest without adbd behaves this way; check the QEMU window.") }
            }
        }
    }

    /** Graceful ACPI power-off through QMP, then escalating. */
    override suspend fun stop(force: Boolean) {
        stopRequested = true
        _state.update { it.copy(state = DeviceRunState.STOPPING) }
        if (!force) {
            withContext(Dispatchers.IO) { runCatching { qmp("system_powerdown") } }
            val until = System.currentTimeMillis() + 30_000
            while (process.isAlive && System.currentTimeMillis() < until) delay(500)
            if (process.isAlive) withContext(Dispatchers.IO) { runCatching { qmp("quit") } }
            val quitUntil = System.currentTimeMillis() + 5_000
            while (process.isAlive && System.currentTimeMillis() < quitUntil) delay(250)
        }
        if (process.isAlive) process.destroy(force = true)
        process.awaitExit()
        _state.update { it.copy(state = DeviceRunState.STOPPED, pid = null) }
    }

    private fun qmp(command: String) {
        Socket(InetAddress.getLoopbackAddress(), qmpPort).use { socket ->
            socket.soTimeout = 5_000
            val writer = socket.getOutputStream().bufferedWriter()
            val reader = socket.getInputStream().bufferedReader()
            reader.readLine() // greeting
            writer.write("{\"execute\":\"qmp_capabilities\"}\n"); writer.flush()
            reader.readLine()
            writer.write("{\"execute\":\"$command\"}\n"); writer.flush()
            runCatching { reader.readLine() }
        }
    }
}
