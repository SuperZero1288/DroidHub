package dev.droidhub.model

import kotlinx.serialization.Serializable

@Serializable
enum class GpuMode(val emulatorArg: String, val label: String) {
    AUTO("auto", "Auto"),
    HOST("host", "Host GPU"),
    SOFTWARE("software", "Software"),
    SWIFTSHADER("swiftshader", "SwiftShader"),
    LAVAPIPE("lavapipe", "Lavapipe"),
}

@Serializable
enum class NetworkMode(val label: String) {
    /** Full-speed user-mode networking. */
    FULL("Full"),
    LTE("LTE"),
    HSDPA("HSDPA"),
    EDGE("EDGE"),
    GSM("GSM"),

    /** No network adapter (QEMU) / airplane-mode profile (Emulator). */
    NONE("None"),
}

/** QEMU display frontend. DEFAULT adds no flag so QEMU picks what its build supports on this OS. */
@Serializable
enum class QemuDisplay(val arg: String?) { DEFAULT(null), SDL("sdl"), GTK("gtk"), COCOA("cocoa"), NONE("none") }

/** Guest graphics adapter; older Android-x86 builds only have drivers for the plain adapter. */
@Serializable
enum class QemuGpu(val label: String) { STD("Standard VGA"), VIRTIO("virtio-vga"), VIRTIO_GL("virtio-vga-gl") }

@Serializable
data class QemuDeviceConfig(
    val binaryOverride: String? = null,
    val machine: String? = null,
    val cpuModel: String? = null,
    val display: QemuDisplay = QemuDisplay.DEFAULT,
    val gpu: QemuGpu = QemuGpu.STD,
    val isoPath: String? = null,
    val diskPath: String? = null,
    val diskFormat: String = "qcow2",
    val diskInterface: String = "ide",
    val bootFromIso: Boolean = true,
    val nicModel: String = "e1000",
    val adbForwardPort: Int? = null,
    val firmwarePath: String? = null,
)

/** Hardware that differs between device types. The defaults are those of a phone. */
@Serializable
data class DeviceHardware(
    val roundScreen: Boolean = false,
    /** Remote-control navigation, as on a TV. */
    val dPad: Boolean = false,
    /** True when the device has no on-screen navigation bar. */
    val mainKeys: Boolean = false,
    val cameras: Boolean = true,
    val sensors: Boolean = true,
) {
    companion object {
        val TV = DeviceHardware(dPad = true, mainKeys = true, cameras = false, sensors = false)
        val WEAR = DeviceHardware(roundScreen = true, mainKeys = true, cameras = false)
        val CAR = DeviceHardware(cameras = false)
    }
}

/** Device settings chosen by the user. Everything in the creation screen maps here. */
@Serializable
data class DeviceProfile(
    val id: String,
    val name: String,
    val engine: EngineKind,
    val imageId: String,
    val image: SystemImage? = null,
    val hardware: DeviceHardware = DeviceHardware(),
    val cpuCores: Int = 4,
    val ramMb: Int = 2048,
    val storageMb: Int = 8192,
    val widthPx: Int = 1080,
    val heightPx: Int = 1920,
    val dpi: Int = 420,
    val network: NetworkMode = NetworkMode.FULL,
    val gpu: GpuMode = GpuMode.AUTO,
    val extraArgs: List<String> = emptyList(),
    val createdAtMillis: Long = 0,
    val lastUsedAtMillis: Long? = null,
    /** AVD identifier for the Google Emulator engine. */
    val avdName: String? = null,
    /** Directory holding the device's own data. */
    val dataDir: String? = null,
    /**
     * The folder chosen for this device's data when it was made, which then holds the device in a folder of its own.
     * Null for the usual place, the device data folder in Settings.
     */
    val location: String? = null,
    val qemu: QemuDeviceConfig? = null,
    /** Detected from outside DroidHub (e.g. ~/.android/avd); destructive actions are refused. */
    val external: Boolean = false,
    /** A foldable phone's definition ([Foldables]); null for an ordinary device. Its screen comes from the definition. */
    val foldableId: String? = null,
) {
    val foldable: FoldableModel? get() = Foldables.byId(foldableId)
    val shape: DeviceShape get() = foldable?.shape ?: DeviceShape.STANDARD
}

enum class DeviceRunState { STOPPED, STARTING, BOOTING, RUNNING, STOPPING, FAILED }

/** Actionable explanation of a start failure, built from log patterns. */
@Serializable
data class Diagnosis(
    val titleJa: String,
    val titleEn: String,
    val remedyJa: String,
    val remedyEn: String,
    val evidence: String? = null,
)

data class DeviceRuntime(
    val state: DeviceRunState = DeviceRunState.STOPPED,
    val serial: String? = null,
    val pid: Long? = null,
    val message: String? = null,
    val diagnosis: Diagnosis? = null,
    val logTail: List<String> = emptyList(),
)

@Serializable
data class SnapshotInfo(val name: String, val detail: String? = null)
