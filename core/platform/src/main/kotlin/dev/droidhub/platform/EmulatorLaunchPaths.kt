package dev.droidhub.platform

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/** Where to start the emulator from, and what to add to its environment. */
data class EmulatorLaunchPaths(val sdk: Path, val environment: Map<String, String>)

/**
 * Android Emulator images that use its simulated Wi-Fi need `netsimd`. On Windows, when the paths the emulator works with
 * contain non-ASCII characters (a Japanese user name is enough), the emulator doesn't get it running. Its main loop then
 * sleeps in a retry until its own hang detector kills it, or forever, with nothing useful in the log. Only changing all
 * of these paths together was seen to work. See docs/VERIFICATION.md for what was tried.
 *
 * So the emulator is given ASCII paths with nothing moved: the SDK, the user's `.android` and the AVD folder are reached
 * through directory junctions, which need no administrator rights, and temp and profile folders are simply elsewhere.
 * A junction only redirects, so removing one never touches what it leads to. The user's own files aren't rewritten
 * either: the AVD's pointer file is a separate copy here, leaving the original valid for Android Studio.
 */
internal object WindowsEmulatorPaths {
    private const val LINK_TIMEOUT_SECONDS = 15L

    fun isAscii(path: Path): Boolean = path.toString().all { it.code < 128 }

    private fun userAndroidHome(env: Map<String, String>): Path? =
        (env["ANDROID_USER_HOME"] ?: env["ANDROID_EMULATOR_HOME"] ?: env["ANDROID_SDK_HOME"])?.let(::Path)
            ?: env["USERPROFILE"]?.let { Path(it).resolve(".android") }

    /**
     * Where the links may be made. They hold nothing of their own: removing them only removes the links. A folder made
     * under the old name is kept using, so a rename doesn't leave a second set of links behind.
     */
    fun roots(env: Map<String, String>): List<Path> =
        listOfNotNull(env["ProgramData"], env["PUBLIC"]).map { AppIdentity.folder(Path(it)).resolve("emulator") }.filter(::isAscii)

    /** The AVD's own folder, which its pointer file names and which can be outside [avdHome]. */
    private fun avdFolder(avdHome: Path, avdName: String): Path =
        runCatching { avdHome.resolve("$avdName.ini").readLines() }.getOrDefault(emptyList())
            .firstOrNull { it.startsWith("path=") }?.removePrefix("path=")?.trim()?.takeIf { it.isNotEmpty() }?.let(::Path)
            ?: avdHome.resolve("$avdName.avd")

    fun resolve(sdk: Path, avdHome: Path, avdName: String, env: Map<String, String>): EmulatorLaunchPaths? {
        val all = listOf(sdk, avdHome, avdFolder(avdHome, avdName)) + listOfNotNull(userAndroidHome(env)) +
            listOf("TEMP", "TMP", "LOCALAPPDATA", "APPDATA", "USERPROFILE").mapNotNull { env[it] }.map(::Path)
        if (all.all(::isAscii)) return null
        return roots(env).firstNotNullOfOrNull { root -> runCatching { prepare(root, sdk, avdHome, avdName, env) }.getOrNull() }
    }

    private fun prepare(root: Path, sdk: Path, avdHome: Path, avdName: String, env: Map<String, String>): EmulatorLaunchPaths? {
        val temp = root.resolve("temp").createDirectories()
        val profile = root.resolve("home").createDirectories()
        val local = root.resolve("local").also { it.resolve("Temp").createDirectories() }
        val roaming = root.resolve("roaming").createDirectories()

        val sdkAlias = reach(sdk, root, "sdk") ?: return null
        // The folder holding the AVD, which is the AVD folder unless the device was put somewhere of its own.
        val avdDir = avdFolder(avdHome, avdName)
        val avdAlias = avdDir.parent?.let { reach(it, root, "avd-data") } ?: return null
        // The folder might not exist yet on a PC that has never run an Android tool.
        val android = userAndroidHome(env)?.also { it.createDirectories() }?.let { reach(it, root, "android") } ?: return null

        // A pointer file of our own, in a folder of our own: the emulator looks an AVD up by `<name>.ini`.
        val pointers = root.resolve("avd-" + shortHash(avdHome)).createDirectories()
        val target = runCatching { avdHome.resolve("$avdName.ini").readLines() }.getOrDefault(emptyList())
            .firstOrNull { it.startsWith("target=") }
        val pointer = buildList {
            add("avd.ini.encoding=UTF-8")
            add("path=" + avdAlias.resolve(avdDir.fileName.toString()))
            add("path.rel=avd/$avdName.avd")
            target?.let(::add)
        }.joinToString("\n", postfix = "\n")
        pointers.resolve("$avdName.ini").writeText(pointer)

        return EmulatorLaunchPaths(
            sdkAlias,
            mapOf(
                "ANDROID_HOME" to sdkAlias.toString(),
                "ANDROID_SDK_ROOT" to sdkAlias.toString(),
                "ANDROID_AVD_HOME" to pointers.toString(),
                "ANDROID_USER_HOME" to android.toString(),
                "ANDROID_EMULATOR_HOME" to android.toString(),
                "ANDROID_SDK_HOME" to android.toString(),
                "TEMP" to temp.toString(),
                "TMP" to temp.toString(),
                "TMPDIR" to temp.toString(),
                "USERPROFILE" to profile.toString(),
                "HOME" to profile.toString(),
                "LOCALAPPDATA" to local.toString(),
                "APPDATA" to roaming.toString(),
            ),
        )
    }

    private fun reach(target: Path, root: Path, prefix: String): Path? =
        if (isAscii(target)) target else junctionTo(target, root.resolve("$prefix-" + shortHash(target)))

    /** One junction per location, so changing a folder in Settings can't leave a link to the wrong one. */
    private fun shortHash(path: Path): String =
        MessageDigest.getInstance("SHA-256").digest(path.toAbsolutePath().toString().toByteArray()).take(4).joinToString("") { "%02x".format(it) }

    private fun junctionTo(target: Path, link: Path): Path? {
        if (Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
            if (link.exists() && Files.isSameFile(link, target)) return link
            // Deleting a junction removes the link alone. It's only reached for one that no longer leads here.
            Files.delete(link)
        }
        val process = ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        if (!process.waitFor(LINK_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return null
        }
        return link.takeIf { process.exitValue() == 0 && it.exists() && Files.isSameFile(it, target) }
    }
}
