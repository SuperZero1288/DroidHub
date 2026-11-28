package dev.droidhub.adb

import dev.droidhub.platform.Exec
import dev.droidhub.platform.ExecResult
import dev.droidhub.platform.ManagedProcess
import kotlinx.coroutines.CoroutineScope
import java.nio.file.Files
import java.nio.file.Path

data class AdbDevice(
    val serial: String,
    val state: String,
    val model: String? = null,
    val product: String? = null,
    val transportId: String? = null,
) {
    val isEmulator: Boolean get() = serial.startsWith("emulator-")
    val isOnline: Boolean get() = state == "device"

    /**
     * A real phone or tablet, over USB or Wi-Fi. Not an Android Emulator, and not a QEMU device, which adb reaches on
     * this PC's own address.
     */
    val isPhysical: Boolean get() = !isEmulator && LOOPBACK.none { serial.startsWith(it) }

    /** Connected over the network (wireless debugging or `adb connect`) rather than a cable. */
    val isWireless: Boolean get() = ':' in serial || "._adb-tls-" in serial

    /** The name adb reports, with its underscores as spaces ("Pixel_6a" is "Pixel 6a"). */
    val displayName: String get() = model?.replace('_', ' ')?.takeIf { it.isNotBlank() } ?: serial

    private companion object {
        val LOOPBACK = listOf("127.0.0.1:", "localhost:", "[::1]:", "::1:")
    }
}

data class DeviceDetails(
    val androidVersion: String?,
    val apiLevel: String?,
    val abi: String?,
    val manufacturer: String?,
    val model: String?,
    val buildId: String?,
    val fingerprint: String?,
    val displaySize: String?,
    val density: String?,
    val bootCompleted: Boolean,
)

class AdbException(message: String) : Exception(message)

/** Rejected inputs never reach adb: these become arguments for a remote `sh` on the device. */
object AdbValidation {
    private val packageRegex = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$""")
    private val hostPortRegex = Regex("""^[a-zA-Z0-9.\-:\[\]]+:\d{1,5}$""")
    private val snapshotRegex = Regex("""^[a-zA-Z0-9_.\-]{1,64}$""")

    fun isPackageName(value: String) = packageRegex.matches(value)
    fun isHostPort(value: String) = hostPortRegex.matches(value)
    fun isSnapshotName(value: String) = snapshotRegex.matches(value)
}

/** Thin, testable wrapper around the `adb` binary. Commands run from argument lists, never through a shell. */
class AdbClient(private val adbPath: () -> Path?) {

    val resolved: Path? get() = adbPath()

    private fun bin(): String = adbPath()?.toString() ?: throw AdbException("adb not found")

    private suspend fun adb(vararg args: String, timeoutMillis: Long = 30_000): ExecResult =
        Exec.run(listOf(bin()) + args, timeoutMillis = timeoutMillis)

    private suspend fun forDevice(serial: String, vararg args: String, timeoutMillis: Long = 30_000): ExecResult =
        Exec.run(listOf(bin(), "-s", serial) + args, timeoutMillis = timeoutMillis)

    suspend fun version(): String? = runCatching {
        adb("version", timeoutMillis = 10_000).stdout.lineSequence().firstOrNull { it.startsWith("Version") }?.removePrefix("Version ")?.trim()
    }.getOrNull()

    suspend fun startServer(): ExecResult = adb("start-server", timeoutMillis = 20_000)

    suspend fun killServer(): ExecResult = adb("kill-server", timeoutMillis = 20_000)

    /**
     * Lists devices without implicitly starting the server, so the Dashboard can show "server stopped".
     * adb itself starts the daemon on `devices`, so the caller decides when polling should begin.
     */
    suspend fun devices(): List<AdbDevice> {
        val result = adb("devices", "-l", timeoutMillis = 15_000)
        if (!result.isSuccess) throw AdbException(result.combined.ifBlank { "adb devices failed" })
        return parseDevices(result.stdout)
    }

    suspend fun connect(hostPort: String): ExecResult {
        require(AdbValidation.isHostPort(hostPort)) { "Invalid host:port" }
        return adb("connect", hostPort, timeoutMillis = 20_000)
    }

    suspend fun disconnect(hostPort: String): ExecResult {
        require(AdbValidation.isHostPort(hostPort)) { "Invalid host:port" }
        return adb("disconnect", hostPort, timeoutMillis = 20_000)
    }

    suspend fun install(serial: String, apk: Path, replace: Boolean = true): ExecResult {
        require(Files.isRegularFile(apk)) { "APK not found: $apk" }
        val args = buildList {
            add("install")
            if (replace) add("-r")
            add(apk.toString())
        }
        return Exec.run(listOf(bin(), "-s", serial) + args, timeoutMillis = 300_000)
    }

    suspend fun uninstall(serial: String, packageName: String): ExecResult {
        require(AdbValidation.isPackageName(packageName)) { "Invalid package name" }
        return forDevice(serial, "uninstall", packageName, timeoutMillis = 60_000)
    }

    suspend fun listPackages(serial: String, thirdPartyOnly: Boolean = true): List<String> {
        val args = mutableListOf("shell", "pm", "list", "packages")
        if (thirdPartyOnly) args += "-3"
        val result = forDevice(serial, *args.toTypedArray())
        if (!result.isSuccess) throw AdbException(result.combined)
        return result.stdout.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }
            .map { it.removePrefix("package:") }.sorted().toList()
    }

    /** Launches an app by package using its launcher activity. Works from old API levels up. */
    suspend fun launchApp(serial: String, packageName: String): ExecResult {
        require(AdbValidation.isPackageName(packageName)) { "Invalid package name" }
        return forDevice(serial, "shell", "monkey", "-p", packageName, "-c", "android.intent.category.LAUNCHER", "1")
    }

    suspend fun screenshotPng(serial: String): ByteArray {
        val (code, data) = Exec.runBinary(listOf(bin(), "-s", serial, "exec-out", "screencap", "-p"))
        if (code != 0 || !data.isPng()) throw AdbException("Screen capture failed (exit $code, ${data.size} bytes)")
        return data
    }

    suspend fun shell(serial: String, command: String, timeoutMillis: Long = 60_000): ExecResult =
        forDevice(serial, "shell", command, timeoutMillis = timeoutMillis)

    suspend fun getProp(serial: String, name: String): String? =
        forDevice(serial, "shell", "getprop", name, timeoutMillis = 10_000)
            .takeIf { it.isSuccess }?.stdout?.trim()?.ifEmpty { null }

    /** The screen's size in pixels as apps see it (`wm size`: an override set with `wm size WxH` wins), or null. */
    suspend fun screenSize(serial: String): Pair<Int, Int>? =
        forDevice(serial, "shell", "wm", "size", timeoutMillis = 10_000).takeIf { it.isSuccess }?.stdout?.let(::parseWmSize)

    suspend fun isBootCompleted(serial: String): Boolean =
        getProp(serial, "sys.boot_completed") == "1" || getProp(serial, "dev.bootcomplete") == "1"

    suspend fun details(serial: String): DeviceDetails = DeviceDetails(
        androidVersion = getProp(serial, "ro.build.version.release"),
        apiLevel = getProp(serial, "ro.build.version.sdk"),
        abi = getProp(serial, "ro.product.cpu.abi"),
        manufacturer = getProp(serial, "ro.product.manufacturer"),
        model = getProp(serial, "ro.product.model"),
        buildId = getProp(serial, "ro.build.display.id"),
        fingerprint = getProp(serial, "ro.build.fingerprint"),
        displaySize = forDevice(serial, "shell", "wm", "size", timeoutMillis = 10_000).stdout.trim().substringAfter(":", "").trim().ifEmpty { null },
        density = forDevice(serial, "shell", "wm", "density", timeoutMillis = 10_000).stdout.trim().substringAfter(":", "").trim().ifEmpty { null },
        bootCompleted = isBootCompleted(serial),
    )

    /** Emulator console passthrough, e.g. `avd snapshot save name`. */
    suspend fun emu(serial: String, vararg args: String, timeoutMillis: Long = 60_000): ExecResult =
        forDevice(serial, "emu", *args, timeoutMillis = timeoutMillis)

    /** Which AVD a running emulator serves. Read-only: asks the emulator console for its name. */
    suspend fun emulatorAvdName(serial: String): String? =
        emu(serial, "avd", "name", timeoutMillis = 8_000).takeIf { it.isSuccess }?.stdout?.let(::parseAvdName)

    suspend fun clearLogcat(serial: String): ExecResult = forDevice(serial, "logcat", "-c")

    fun startLogcat(serial: String, scope: CoroutineScope): ManagedProcess =
        ManagedProcess.start(listOf(bin(), "-s", serial, "logcat", "-v", "threadtime"), scope, charset = Charsets.UTF_8)

    /** Maps a process name to its PIDs for the logcat process filter. */
    suspend fun pidsOf(serial: String, processName: String): Set<String> {
        val result = forDevice(serial, "shell", "pidof", processName, timeoutMillis = 10_000)
        return result.stdout.trim().split(Regex("\\s+")).filter { it.isNotBlank() && it.all(Char::isDigit) }.toSet()
    }

    companion object {
        /** Console reply: the name on the first line, then `OK`. A `KO: ...` reply means no name. */
        fun parseAvdName(output: String): String? =
            output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
                ?.takeUnless { it == "OK" || it.startsWith("KO") }

        fun parseDevices(output: String): List<AdbDevice> =
            output.lineSequence()
                .map { it.trim() }
                .dropWhile { !it.startsWith("List of devices") }
                .drop(1)
                .filter { it.isNotEmpty() && !it.startsWith("*") }
                .mapNotNull { line ->
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size < 2) return@mapNotNull null
                    val attrs = parts.drop(2).mapNotNull { p ->
                        val i = p.indexOf(':')
                        if (i > 0) p.substring(0, i) to p.substring(i + 1) else null
                    }.toMap()
                    AdbDevice(parts[0], parts[1], attrs["model"], attrs["product"], attrs["transport_id"])
                }
                .toList()

        private fun ByteArray.isPng(): Boolean =
            size > 8 && this[0] == 0x89.toByte() && this[1] == 'P'.code.toByte() && this[2] == 'N'.code.toByte()
    }
}

/**
 * Reads `wm size` output: "Physical size: 1080x2400", then "Override size: 720x1600" when one is set. The override is
 * what apps see; [physical] asks for the panel's own size instead, which is what touches are measured on.
 */
fun parseWmSize(output: String, physical: Boolean = false): Pair<Int, Int>? {
    val sizes = Regex("""(Physical|Override) size:\s*(\d+)x(\d+)""").findAll(output)
        .associate { it.groupValues[1] to (it.groupValues[2].toInt() to it.groupValues[3].toInt()) }
    return if (physical) sizes["Physical"] else sizes["Override"] ?: sizes["Physical"]
}
