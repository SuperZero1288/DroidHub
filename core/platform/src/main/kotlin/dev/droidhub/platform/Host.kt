package dev.droidhub.platform

import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.isExecutable
import kotlin.io.path.isRegularFile

enum class HostOs(val label: String) { WINDOWS("Windows"), MACOS("macOS"), LINUX("Linux") }

enum class HostArch(val label: String) { X86_64("x86_64"), ARM64("ARM64") }

data class HostInfo(val os: HostOs, val arch: HostArch) {
    val label: String get() = "${os.label} ${arch.label}"
    /** Keys used by Android's SDK repository in <host-os> and <host-arch>. */
    val sdkHostOs: String get() = when (os) { HostOs.WINDOWS -> "windows"; HostOs.MACOS -> "macosx"; HostOs.LINUX -> "linux" }
    val sdkHostArch: String get() = when (arch) { HostArch.X86_64 -> "x64"; HostArch.ARM64 -> "aarch64" }

    companion object {
        fun detect(
            osName: String = System.getProperty("os.name"),
            archName: String = System.getProperty("os.arch"),
        ): HostInfo {
            val os = when {
                osName.startsWith("Windows", ignoreCase = true) -> HostOs.WINDOWS
                osName.startsWith("Mac", ignoreCase = true) || osName.contains("Darwin", ignoreCase = true) -> HostOs.MACOS
                else -> HostOs.LINUX
            }
            val arch = when (archName.lowercase()) {
                "aarch64", "arm64" -> HostArch.ARM64
                else -> HostArch.X86_64
            }
            return HostInfo(os, arch)
        }
    }
}

/** Default storage roots; the OS backends return the conventional per-OS location. */
data class DefaultLocations(
    val config: Path,
    val data: Path,
    val cache: Path,
    val logs: Path,
    val androidSdkCandidates: List<Path>,
    val externalAvdHome: Path,
)

enum class AcceleratorKind(val label: String) {
    WHPX("Windows Hypervisor Platform (WHPX)"),
    HVF("Hypervisor.framework (HVF)"),
    KVM("KVM"),
    NONE("None"),
}

data class AcceleratorStatus(
    val kind: AcceleratorKind,
    val usable: Boolean,
    val detail: String,
    val remedyJa: String? = null,
    val remedyEn: String? = null,
)

/** Something a user on this OS should know about. Rendered in Settings and on the Dashboard. */
data class PlatformNote(val ja: String, val en: String)

/**
 * The single seam for OS-specific behaviour. Common code must go through this and never test the OS itself,
 * which keeps Windows paths and APIs out of shared logic.
 */
interface HostBackend {
    val host: HostInfo
    val locations: DefaultLocations
    val qemuSearchDirs: List<Path>

    fun executableName(base: String): String

    suspend fun probeAccelerator(): AcceleratorStatus

    /** Accelerator arguments for `qemu-system-*`, falling back to software TCG when nothing is usable. */
    fun qemuAccelArgs(status: AcceleratorStatus): List<String>

    /** The CPU model that goes with [qemuAccelArgs]. */
    fun qemuCpuModel(status: AcceleratorStatus): String

    fun notes(): List<PlatformNote>

    /** Whether the engines may fail to open this path on this OS. Used to warn before a confusing failure. */
    fun isRiskyPath(path: Path): Boolean

    /** The combined warning for all [paths] considered risky by [isRiskyPath]. */
    fun pathRiskNote(paths: List<Path>): PlatformNote?

    fun findOnPath(base: String): Path? {
        val pathVar = System.getenv("PATH") ?: return null
        val name = executableName(base)
        return pathVar.split(java.io.File.pathSeparatorChar).asSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { Path(it).resolve(name) }.getOrNull() }
            .firstOrNull { it.exists() && it.isRegularFile() && it.isExecutable() }
    }

    fun openInFileManager(path: Path)

    /**
     * Paths the Android Emulator can really use to start [avdName] from [avdHome] with the SDK at [sdk]. Null means the
     * real ones are fine, or that nothing better could be set up, and it's started as it normally would be.
     */
    fun emulatorLaunchPaths(sdk: Path, avdHome: Path, avdName: String): EmulatorLaunchPaths? = null

    /** Every Android Emulator running on this PC, whoever started it. */
    suspend fun emulatorProcesses(): List<EmulatorProcess> = EmulatorProcesses.running()

    /**
     * What's known to be holding [folder], as far as this OS can tell. An empty list doesn't prove that nothing is.
     * Never throws: this only ever adds detail to an error that's already being reported.
     */
    fun processesUsing(folder: Path): List<ProcessInUse> = runCatching { FolderUsage.runningFrom(folder) }.getOrDefault(emptyList())

    /** How QEMU is obtained on this OS. [fetchText] reads a distributor's metadata over HTTPS. */
    fun qemuProvisioner(fetchText: suspend (String) -> String): QemuProvisioner

    /** DroidHub's own setup, where it installs itself. Null where the OS's package format does that. */
    fun appInstaller(): AppInstaller? = null

    /** Folders of links made so the emulator can start (see [emulatorLaunchPaths]). Part of the app's data. */
    fun launchPathFolders(): List<Path> = emptyList()

    /** The colour the user chose for the OS, as 0xRRGGBB, where the OS has one and it can be read. */
    fun accentColor(): Int? = null

    /**
     * Where running Android Emulators describe themselves (`pid_<pid>.ini`: their ports and gRPC access token). The
     * emulator picks the folder from its environment, so emulators started through [emulatorLaunchPaths] have their own.
     */
    fun emulatorDiscoveryDirs(): List<Path> = emptyList()
}

object HostBackends {
    fun current(env: Map<String, String> = System.getenv()): HostBackend {
        val info = HostInfo.detect()
        return when (info.os) {
            HostOs.WINDOWS -> WindowsBackend(info, env)
            HostOs.MACOS -> MacBackend(info, env)
            HostOs.LINUX -> LinuxBackend(info, env)
        }
    }
}
