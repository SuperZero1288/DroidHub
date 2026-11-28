package dev.droidhub.platform

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readLines

/**
 * The app's own install on Windows: per user, so it never needs administrator rights.
 *
 * [id] names the folder, the registration and the shortcuts. It's only ever changed by a check that must not touch a
 * real installation (`DROIDHUB_INSTALL_ID`). [legacyIds] are the names the app was installed under before: an install
 * under one of them is shown as the copy to update, and is removed once the new one is in place, so a rename never
 * leaves two copies behind.
 */
class WindowsAppInstaller(
    private val env: Map<String, String>,
    val id: String = env["DROIDHUB_INSTALL_ID"]?.takeIf { it.matches(ID) } ?: AppIdentity.NAME,
    override val installDir: Path = localAppData(env) / "${id}App",
    private val startMenuDir: Path = appData(env) / "Microsoft" / "Windows" / "Start Menu" / "Programs",
    private val desktopDir: () -> Path? = { runCatching { Path(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Desktop)) }.getOrNull() },
    private val registryKey: String = "$UNINSTALL_ROOT\\$id",
    private val legacyIds: List<String> =
        if (env["DROIDHUB_INSTALL_ID"] != null) listOfNotNull(env["DROIDHUB_LEGACY_ID"]?.takeIf { it.matches(ID) }) else listOf(AppIdentity.LEGACY_NAME),
) : AppInstaller {
    private val exe: Path get() = installDir / EXE

    /** An earlier name's installation: its folder beside this one, its registration and its shortcuts. */
    private inner class Legacy(val id: String) {
        val dir: Path = installDir.resolveSibling("${id}App")
        val key = "$UNINSTALL_ROOT\\$id"
        val registered: Boolean get() = runCatching { Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, key) }.getOrDefault(false)
        val present: Boolean get() = dir.resolve("app").isDirectory()
    }

    private val legacies get() = legacyIds.filter { it != id }.map { Legacy(it) }

    override fun installed(): InstalledApp? {
        val own = runCatching { Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, registryKey) }.getOrDefault(false)
        if (own && exe.isRegularFile()) return InstalledApp(versionIn(installDir) ?: registryString(registryKey, "DisplayVersion"), installDir, AppManager.SETUP)
        msiInstalls(id, installDir).firstOrNull()?.let { return InstalledApp(versionIn(installDir) ?: it.version, installDir, AppManager.WINDOWS_INSTALLER) }
        // Files without a registration, such as after an interrupted install. Installing over them repairs it.
        if (exe.isRegularFile()) return InstalledApp(versionIn(installDir), installDir, AppManager.SETUP)
        for (old in legacies) {
            msiInstalls(old.id, old.dir).firstOrNull()?.let { return InstalledApp(versionIn(old.dir) ?: it.version, old.dir, AppManager.WINDOWS_INSTALLER) }
            if (old.present) return InstalledApp(versionIn(old.dir) ?: registryString(old.key, "DisplayVersion"), old.dir, AppManager.SETUP)
        }
        return null
    }

    override fun runningCopies(): List<ProcessInUse> {
        val self = ProcessHandle.current().pid()
        return (listOf(installDir) + legacies.map { it.dir }).flatMap { FolderUsage.runningFrom(it) }.filter { it.pid != self }.distinctBy { it.pid }
    }

    override fun hasDesktopShortcut(): Boolean =
        (listOf(id) + legacies.map { it.id }).any { name -> desktopDir()?.resolve("$name.lnk")?.exists() == true }

    override suspend fun install(payload: Path, version: String, desktopShortcut: Boolean, onStep: (AppInstallStep, Float?) -> Unit) {
        require((payload / EXE).isRegularFile()) { "No $EXE in $payload" }
        onStep(AppInstallStep.CHECKING, null)
        runningCopies().takeIf { it.isNotEmpty() }?.let { throw AppStillRunningException(it) }

        val msi = msiInstalls(id, installDir) + legacies.flatMap { msiInstalls(it.id, it.dir) }
        if (msi.isNotEmpty()) {
            onStep(AppInstallStep.REMOVING_PREVIOUS, null)
            msi.forEach { removeMsi(it.productCode) }
        }

        onStep(AppInstallStep.COPYING, 0f)
        val staging = installDir.resolveSibling("${installDir.name}.new")
        withContext(Dispatchers.IO) {
            Archives.deleteRecursively(staging)
            copyTree(payload, staging) { onStep(AppInstallStep.COPYING, it) }
            replace(staging)
        }

        onStep(AppInstallStep.REGISTERING, null)
        withContext(Dispatchers.IO) {
            register(version)
            shortcut(startMenuDir / "$id.lnk")
            val desktop = desktopDir()?.resolve("$id.lnk")
            if (desktop != null) {
                if (desktopShortcut) shortcut(desktop) else desktop.deleteIfExists()
            }
            // Only now that the new copy is in place: what an earlier name left behind goes.
            for (old in legacies) {
                (startMenuDir / "${old.id}.lnk").deleteIfExists()
                desktopDir()?.resolve("${old.id}.lnk")?.deleteIfExists()
                if (old.registered) runCatching { Advapi32Util.registryDeleteKey(WinReg.HKEY_CURRENT_USER, old.key) }
                if (old.present) runCatching { Archives.deleteRecursively(old.dir) }
            }
        }
    }

    override suspend fun uninstall() {
        runningCopies().takeIf { it.isNotEmpty() }?.let { throw AppStillRunningException(it) }
        msiInstalls(id, installDir).forEach { removeMsi(it.productCode) }
        withContext(Dispatchers.IO) {
            (startMenuDir / "$id.lnk").deleteIfExists()
            desktopDir()?.resolve("$id.lnk")?.deleteIfExists()
            runCatching { Advapi32Util.registryDeleteKey(WinReg.HKEY_CURRENT_USER, registryKey) }
            Archives.deleteRecursively(installDir)
        }
    }

    override fun stageForUninstall(): Path {
        val target = Files.createTempDirectory("$id-Uninstall-")
        copyTree(installDir, target) {}
        return target / EXE
    }

    /**
     * A child of this process ends with it, before it could delete anything. So the deletion is started through WMI,
     * which makes it nobody's child, and it waits for this process to be gone first.
     */
    override fun removeAfterExit(folder: Path) {
        val quoted = folder.toAbsolutePath().toString().replace("'", "''")
        val pid = ProcessHandle.current().pid()
        val cleanup = "Wait-Process -Id $pid -Timeout 120 -ErrorAction SilentlyContinue; Start-Sleep -Seconds 1; Remove-Item -LiteralPath '$quoted' -Recurse -Force"
        val detached = powershell(cleanup).joinToString(" ").replace("powershell.exe", "powershell.exe -WindowStyle Hidden")
        val start = "Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = '$detached' } | Out-Null"
        runCatching {
            ProcessBuilder(powershell(start)).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
        }
    }

    override fun launchInstalled() {
        ProcessBuilder(exe.toString()).directory(installDir.toFile()).start()
    }

    /**
     * Sends each visible window of [copies] the close message its close button sends, so nothing is forced. The
     * packaged launcher starts a second DroidHub.exe that holds the window, and `taskkill` without `/F` reaches only
     * hidden helper windows, so the visible ones are found and closed directly.
     */
    override fun askToClose(copies: List<ProcessInUse>) {
        val pids = copies.map { it.pid }.toSet()
        if (pids.isEmpty()) return
        val user32 = User32.INSTANCE
        user32.EnumWindows(WinUser.WNDENUMPROC { hwnd, _ ->
            val owner = IntByReference()
            user32.GetWindowThreadProcessId(hwnd, owner)
            if (owner.value.toLong() in pids && user32.IsWindowVisible(hwnd)) {
                user32.PostMessage(hwnd, WinUser.WM_CLOSE, WinDef.WPARAM(0), WinDef.LPARAM(0))
            }
            true
        }, null)
    }

    // ---- Steps ----

    /** Swaps [staging] in. The old copy is moved aside first, so a failure can put it back. */
    private fun replace(staging: Path) {
        val old = installDir.resolveSibling("${installDir.name}.old")
        Archives.deleteRecursively(old)
        val hadOld = installDir.exists()
        if (hadOld) {
            try {
                Files.move(installDir, old, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                Archives.deleteRecursively(staging)
                throw AppStillRunningException(runCatching { WindowsRestartManager.processesUsing(installDir) }.getOrDefault(emptyList()))
            }
        }
        try {
            installDir.parent?.createDirectories()
            Files.move(staging, installDir, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            if (hadOld) runCatching { Files.move(old, installDir, StandardCopyOption.ATOMIC_MOVE) }
            throw e
        }
        runCatching { Archives.deleteRecursively(old) }
    }

    private fun register(version: String) {
        val hive = WinReg.HKEY_CURRENT_USER
        Advapi32Util.registryCreateKey(hive, registryKey)
        fun string(name: String, value: String) = Advapi32Util.registrySetStringValue(hive, registryKey, name, value)
        fun number(name: String, value: Int) = Advapi32Util.registrySetIntValue(hive, registryKey, name, value)
        string("DisplayName", id)
        string("DisplayVersion", version)
        string("Publisher", AppIdentity.NAME)
        string("DisplayIcon", "$exe,0")
        string("InstallLocation", installDir.toString())
        string("UninstallString", "\"$exe\" --uninstall")
        string("QuietUninstallString", "\"$exe\" --uninstall --quiet")
        string("InstallDate", LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE))
        number("NoModify", 1)
        number("NoRepair", 1)
        number("EstimatedSize", (sizeOf(installDir) / 1024).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    private fun shortcut(link: Path) {
        link.parent?.createDirectories()
        fun quote(p: Path) = p.toAbsolutePath().toString().replace("'", "''")
        val script = "\$s = (New-Object -ComObject WScript.Shell).CreateShortcut('${quote(link)}'); " +
            "\$s.TargetPath = '${quote(exe)}'; \$s.WorkingDirectory = '${quote(installDir)}'; \$s.IconLocation = '${quote(exe)},0'; \$s.Save()"
        val process = ProcessBuilder(powershell(script)).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0 || !link.exists()) throw IOException("Couldn't create the shortcut $link: ${output.trim()}")
    }

    private suspend fun removeMsi(productCode: String) {
        val result = Exec.run(listOf("msiexec.exe", "/x", productCode, "/qn", "/norestart"), timeoutMillis = 10 * 60_000)
        // 1605: already gone. 3010: done, but Windows wants a restart for something else.
        if (result.exitCode !in setOf(0, 1605, 3010)) {
            throw IOException("Windows Installer couldn't remove the previous version (exit code ${result.exitCode})")
        }
    }

    // ---- Reading what's there ----

    private data class MsiInstall(val productCode: String, val version: String?)

    /**
     * MSI installs under [name]. Only ones in [folder] count, so a check under another [id], or an unrelated product
     * that happens to share the name, is never removed.
     */
    private fun msiInstalls(name: String, folder: Path): List<MsiInstall> {
        val target = folder.toAbsolutePath().normalize()
        val roots = listOf(
            WinReg.HKEY_CURRENT_USER to UNINSTALL_ROOT,
            WinReg.HKEY_LOCAL_MACHINE to UNINSTALL_ROOT,
            WinReg.HKEY_LOCAL_MACHINE to "SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
        )
        return roots.flatMap { (hive, root) ->
            val keys = runCatching { Advapi32Util.registryGetKeys(hive, root) }.getOrDefault(emptyArray())
            keys.filter { it.startsWith("{") }.mapNotNull { code ->
                val values = runCatching { Advapi32Util.registryGetValues(hive, "$root\\$code") }.getOrNull() ?: return@mapNotNull null
                val location = (values["InstallLocation"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val sameFolder = runCatching { Path(location).toAbsolutePath().normalize() == target }.getOrDefault(false)
                if (values["DisplayName"] == name && (values["WindowsInstaller"] as? Int) == 1 && sameFolder) MsiInstall(code, values["DisplayVersion"] as? String) else null
            }
        }.distinctBy { it.productCode }
    }

    private fun registryString(key: String, name: String): String? =
        runCatching { Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, key, name) }.getOrNull()

    companion object {
        const val EXE = "${AppIdentity.NAME}.exe"
        private val ID = Regex("[A-Za-z0-9_-]{1,40}")
        private const val UNINSTALL_ROOT = "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall"

        private fun localAppData(env: Map<String, String>) = env["LOCALAPPDATA"]?.let(::Path) ?: (Path(System.getProperty("user.home")) / "AppData" / "Local")
        private fun appData(env: Map<String, String>) = env["APPDATA"]?.let(::Path) ?: (Path(System.getProperty("user.home")) / "AppData" / "Roaming")

        /** The packaged launcher's settings carry the version the app was built as, under either name the app has had. */
        fun versionIn(appDir: Path): String? = runCatching {
            Files.newDirectoryStream(appDir / "app", "*.cfg").use { it.toList() }.firstNotNullOfOrNull { cfg ->
                cfg.readLines().firstNotNullOfOrNull { line -> Regex("""-Ddroid(?:hub|lab)\.version=(\S+)""").find(line)?.groupValues?.get(1) }
            }
        }.getOrNull()

        /** Copies an app folder, reporting the share of bytes done. A packaged app has only plain files and folders. */
        fun copyTree(from: Path, to: Path, onProgress: (Float) -> Unit) {
            val files = Files.walk(from).use { stream -> stream.filter { it.isRegularFile() }.toList() }
            val total = files.sumOf { Files.size(it) }.coerceAtLeast(1)
            var done = 0L
            to.createDirectories()
            Files.walk(from).use { stream -> stream.filter { it.isDirectory() }.toList() }.forEach { to.resolve(from.relativize(it).toString()).createDirectories() }
            files.forEach { file ->
                Files.copy(file, to.resolve(from.relativize(file).toString()), StandardCopyOption.REPLACE_EXISTING)
                done += Files.size(file)
                onProgress(done.toFloat() / total)
            }
        }

        private fun sizeOf(dir: Path): Long = Files.walk(dir).use { stream -> stream.filter { it.isRegularFile() }.mapToLong { Files.size(it) }.sum() }

        private fun powershell(script: String): List<String> =
            listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)))
    }
}
