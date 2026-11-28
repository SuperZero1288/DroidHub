package dev.droidhub.engine.emulator

import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.Foldables
import dev.droidhub.model.GpuMode
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.NetworkMode
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.platform.Archives
import dev.droidhub.platform.moveAtomically
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/**
 * Reads and writes the AVD file layout directly. This removes the need for `avdmanager`, which requires a
 * separate Java setup and the cmdline-tools package, while staying compatible with the emulator and Android Studio.
 */
object AvdFiles {
    fun avdDir(avdHome: Path, avdName: String): Path = avdHome.resolve("$avdName.avd")
    fun iniFile(avdHome: Path, avdName: String): Path = avdHome.resolve("$avdName.ini")

    /** `image.sysdir.1` is relative to the SDK root and must use forward slashes on all OSes. */
    fun sysDirFromSdkPath(sdkPath: String): String = sdkPath.replace(';', '/') + "/"

    /**
     * Where the AVD finds its image: relative to the SDK when the image is in it, as Android Studio writes it, and an
     * absolute path when the user put it elsewhere. The emulator reads an absolute `image.sysdir.1` whatever
     * ANDROID_SDK_ROOT is (checked with Emulator 37.2.13, see docs/VERIFICATION.md).
     */
    fun sysDirFor(image: SystemImage, imageDir: Path?, sdkRoot: Path?): String {
        val sdkPath = requireNotNull(image.sdkPath) { "Not an SDK image" }
        if (imageDir == null || sdkRoot == null) return sysDirFromSdkPath(sdkPath)
        val dir = imageDir.toAbsolutePath().normalize()
        if (dir.startsWith(sdkRoot.toAbsolutePath().normalize())) return sysDirFromSdkPath(sdkPath)
        return dir.toString().replace('\\', '/').trimEnd('/') + "/"
    }

    fun buildConfig(profile: DeviceProfile, image: SystemImage, sysDir: String? = null): LinkedHashMap<String, String> {
        val avdName = requireNotNull(profile.avdName)
        val sdkPath = requireNotNull(image.sdkPath) { "Not an SDK image" }
        val tag = image.sdkTag ?: sdkPath.split(';').getOrElse(2) { "default" }
        val abi = image.abi.id
        val arch = when (abi) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a" -> "arm"
            else -> abi
        }
        val hardware = profile.hardware
        return linkedMapOf(
            "AvdId" to avdName,
            "avd.ini.displayname" to profile.name.replace('\n', ' '),
            "avd.ini.encoding" to "UTF-8",
            "PlayStore.enabled" to if (image.flavor == ImageFlavor.GOOGLE_PLAY || image.hasPlayStore == TriState.YES) "yes" else "no",
            "abi.type" to abi,
            "hw.cpu.arch" to arch,
            "hw.cpu.ncore" to profile.cpuCores.toString(),
            "hw.ramSize" to "${profile.ramMb}M",
            "vm.heapSize" to "${(profile.ramMb / 8).coerceIn(64, 512)}M",
            "disk.dataPartition.size" to "${profile.storageMb}M",
            "hw.lcd.width" to profile.widthPx.toString(),
            "hw.lcd.height" to profile.heightPx.toString(),
            "hw.lcd.density" to profile.dpi.toString(),
            "hw.gpu.enabled" to "yes",
            "hw.gpu.mode" to profile.gpu.emulatorArg,
            "hw.keyboard" to "yes",
            "hw.mainKeys" to yesNo(hardware.mainKeys),
            "hw.dPad" to yesNo(hardware.dPad),
            "hw.lcd.circular" to if (hardware.roundScreen) "true" else "false",
            "hw.accelerometer" to yesNo(hardware.sensors),
            "hw.audioInput" to "yes",
            "hw.audioOutput" to "yes",
            "hw.battery" to yesNo(hardware.sensors),
            "hw.camera.back" to if (hardware.cameras) "emulated" else "none",
            "hw.camera.front" to "none",
            "hw.sdCard" to "yes",
            "sdcard.size" to "512M",
            "fastboot.forceColdBoot" to "no",
            "fastboot.forceFastBoot" to "yes",
            "image.sysdir.1" to (sysDir ?: sysDirFromSdkPath(sdkPath)),
            "tag.id" to tag,
            "tag.display" to (image.sdkTagDisplay ?: tag),
            "showDeviceFrame" to "no",
            "skin.dynamic" to "yes",
            "skin.name" to "${profile.widthPx}x${profile.heightPx}",
            "skin.path" to "_no_skin",
            "runtime.network.speed" to networkSpeed(profile.network),
            "runtime.network.latency" to "none",
        ).also { config ->
            // A foldable's screen and hinge come from its definition, so the two always match.
            profile.foldable?.let { model ->
                config.putAll(Foldables.avdConfig(model))
                config["skin.name"] = "${model.widthPx}x${model.heightPx}"
            }
        }
    }

    private fun yesNo(value: Boolean) = if (value) "yes" else "no"

    fun networkSpeed(mode: NetworkMode): String = when (mode) {
        NetworkMode.FULL, NetworkMode.NONE -> "full"
        NetworkMode.LTE -> "lte"
        NetworkMode.HSDPA -> "hsdpa"
        NetworkMode.EDGE -> "edge"
        NetworkMode.GSM -> "gsm"
    }

    fun gpuArg(mode: GpuMode): String = mode.emulatorArg

    /**
     * Writes the device's settings into [dir] and its pointer file into [avdHome]. [dir] can be anywhere: the emulator
     * follows the pointer's absolute `path`, as it does for devices Android Studio keeps on another drive.
     */
    fun write(avdHome: Path, profile: DeviceProfile, image: SystemImage, sysDir: String? = null, dir: Path = avdDir(avdHome, requireNotNull(profile.avdName))) {
        val avdName = requireNotNull(profile.avdName)
        dir.createDirectories()
        writeIni(dir.resolve("config.ini"), buildConfig(profile, image, sysDir), merge = true)
        val target = "android-${image.apiLabel ?: image.apiLevel}"
        // The relative path only means something for a device in its usual place.
        val usual = dir.toAbsolutePath().normalize() == avdDir(avdHome, avdName).toAbsolutePath().normalize()
        writeAtomic(
            iniFile(avdHome, avdName),
            "avd.ini.encoding=UTF-8\npath=${dir.toAbsolutePath()}\n" + (if (usual) "path.rel=avd/$avdName.avd\n" else "") + "target=$target\n",
        )
        // Regenerated by the emulator; a stale copy would keep old hardware values after a settings change.
        Files.deleteIfExists(dir.resolve("hardware-qemu.ini"))
    }

    /** Rewrites the .ini pointer and removes per-instance state when a device directory was copied. */
    fun fixUpCopy(avdHome: Path, profile: DeviceProfile, image: SystemImage, dir: Path = avdDir(avdHome, requireNotNull(profile.avdName))) {
        // On Windows the emulator creates hardware-qemu.ini.lock as a directory, so this must delete recursively.
        listOf("hardware-qemu.ini", "emu-launch-params.txt", "multiinstance.lock", "hardware-qemu.ini.lock").forEach {
            Archives.deleteRecursively(dir.resolve(it))
        }
        write(avdHome, profile, image, dir = dir)
    }

    /** Excludes lock files and cached snapshots, which reference the original device's absolute paths. */
    fun isCopyExcluded(relative: Path): Boolean {
        val top = relative.firstOrNull()?.toString().orEmpty()
        val name = relative.fileName?.toString().orEmpty()
        return top == "snapshots" || name.endsWith(".lock") || top.endsWith(".lock")
    }

    fun readIni(file: Path): Map<String, String> {
        if (!file.exists()) return emptyMap()
        return file.readLines(Charsets.UTF_8).mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0 || line.startsWith("#")) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }.toMap()
    }

    private fun writeIni(file: Path, values: Map<String, String>, merge: Boolean) {
        val merged = if (merge) readIni(file) + values else values
        writeAtomic(file, merged.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" })
    }

    private fun writeAtomic(file: Path, text: String) {
        file.parent?.createDirectories()
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        moveAtomically(tmp, file)
    }
}
