package dev.droidhub.services

import dev.droidhub.model.AppSettings
import dev.droidhub.platform.HostBackend
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists

/** Resolves each storage kind: user override first, then the conventional location for this OS. */
class AppPaths(private val backend: HostBackend, private val settings: () -> AppSettings) {
    private val storage get() = settings().storage
    private val data get() = backend.locations.data

    val config: Path get() = backend.locations.config
    val cache: Path get() = backend.locations.cache
    val images: Path get() = storage.images?.let(::Path) ?: data.resolve("images")
    val devices: Path get() = storage.devices?.let(::Path) ?: data.resolve("devices")
    val avdHome: Path get() = devices.resolve("avd")
    val qemuDevices: Path get() = devices.resolve("qemu")
    val backups: Path get() = devices.resolve("backups")
    val downloads: Path get() = storage.downloads?.let(::Path) ?: data.resolve("downloads")
    val logs: Path get() = storage.logs?.let(::Path) ?: backend.locations.logs
    val qemuDir: Path? get() = storage.qemu?.let(::Path)
    val emulatorDir: Path? get() = storage.emulator?.let(::Path)
    val platformToolsDir: Path? get() = storage.platformTools?.let(::Path)
    /** Where downloaded images go by default, when one place was set for all of them. */
    val imageDownloads: Path? get() = storage.imageDownloads?.let(::Path)

    /**
     * Where the SDK package at [path] lives: its own folder when the user moved it there, otherwise its usual place in
     * the SDK. Only the Emulator and Platform-Tools can be moved: the emulator and adb are found through these.
     */
    fun toolDir(path: String): Path = when (path) {
        "emulator" -> emulatorDir
        "platform-tools" -> platformToolsDir
        else -> null
    } ?: sdk.resolve(path.replace(';', java.io.File.separatorChar))

    /** The SDK in use. An existing SDK is reused so images aren't downloaded twice. */
    val sdk: Path
        get() = storage.androidSdk?.let(::Path)
            ?: backend.locations.androidSdkCandidates.firstOrNull { it.exists() && Files.isDirectory(it) }
            ?: data.resolve("sdk")

    /** adb from Settings, the active SDK, or PATH. */
    val adb: Path?
        get() {
            settings().adbPathOverride?.let { custom -> Path(custom).takeIf { it.exists() }?.let { return it } }
            val exe = backend.executableName("adb")
            return toolDir("platform-tools").resolve(exe).takeIf { it.exists() } ?: backend.findOnPath("adb")
        }
}
