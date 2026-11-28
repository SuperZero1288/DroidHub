package dev.droidhub.platform

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs the real install steps, registry and shortcuts included, under a name no real installation uses. */
class WindowsAppInstallerTest {
    private val root: Path = Files.createTempDirectory("droidhub-installer-test")
    private val id = "DroidHubTest" + UUID.randomUUID().toString().take(8)
    private val key = "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\$id"
    private lateinit var installer: WindowsAppInstaller

    @BeforeEach
    fun setUp() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "Windows only")
        installer = WindowsAppInstaller(
            env = emptyMap(), id = id, installDir = root / "Programs" / "${id}App",
            startMenuDir = root / "StartMenu", desktopDir = { root / "Desktop" }, legacyIds = listOf(oldId),
        )
    }

    /** The name an earlier version was installed under, as DroidLab was before DroidHub. */
    private val oldId = "DroidLabTest" + UUID.randomUUID().toString().take(8)
    private val oldKey = "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\$oldId"

    @AfterEach
    fun tearDown() {
        runCatching { Advapi32Util.registryDeleteKey(WinReg.HKEY_CURRENT_USER, key) }
        runCatching { Advapi32Util.registryDeleteKey(WinReg.HKEY_CURRENT_USER, oldKey) }
        Archives.deleteRecursively(root)
    }

    @Test
    fun `a copy installed under the old name is offered as the one to update, and removed once the new one is in`() = runBlocking<Unit> {
        val old = WindowsAppInstaller(
            env = emptyMap(), id = oldId, installDir = root / "Programs" / "${oldId}App",
            startMenuDir = root / "StartMenu", desktopDir = { root / "Desktop" }, legacyIds = emptyList(),
        )
        old.install(payload("0.2.17"), "0.2.17", desktopShortcut = true) { _, _ -> }
        val data = (root / "Data").createDirectories().resolve("device.txt").also { it.writeText("keep") }

        assertEquals(InstalledApp("0.2.17", root / "Programs" / "${oldId}App", AppManager.SETUP), installer.installed())
        assertTrue(installer.hasDesktopShortcut(), "the old desktop shortcut counts, so the new one takes its place")

        installer.install(payload("0.3.0"), "0.3.0", desktopShortcut = true) { _, _ -> }
        assertEquals("0.3.0", installer.installed()?.version)
        assertFalse((root / "Programs" / "${oldId}App").exists(), "the old program is gone")
        assertFalse(Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, oldKey), "and its registration")
        assertFalse((root / "StartMenu" / "$oldId.lnk").exists())
        assertFalse((root / "Desktop" / "$oldId.lnk").exists())
        assertTrue((root / "Desktop" / "$id.lnk").exists())
        assertEquals("keep", data.readText(), "data isn't the program's to remove")
    }

    @Test
    fun `the version is read from a copy built under either name`() {
        val app = (root / "versions" / "app").createDirectories()
        (app / "DroidLab.cfg").writeText("[JavaOptions]\njava-options=-Ddroidlab.version=0.2.11\n")
        assertEquals("0.2.11", WindowsAppInstaller.versionIn(app.parent))
        (app / "DroidLab.cfg").writeText("[JavaOptions]\njava-options=-Ddroidhub.version=0.2.40\n")
        assertEquals("0.2.40", WindowsAppInstaller.versionIn(app.parent))
    }

    private fun payload(version: String, extra: String = "a"): Path {
        val dir = root / "payload-$version"
        (dir / "app").createDirectories()
        (dir / "runtime" / "bin").createDirectories()
        (dir / "DroidHub.exe").writeText("launcher $version")
        (dir / "app" / "DroidHub.cfg").writeText("[JavaOptions]\njava-options=-Ddroidhub.version=$version\n")
        (dir / "runtime" / "bin" / "file.txt").writeText(extra)
        return dir
    }

    @Test
    fun `an install puts the app, its registration and its shortcuts in place`() = runBlocking<Unit> {
        assertNull(installer.installed())
        val steps = mutableListOf<AppInstallStep>()
        installer.install(payload("0.3.1"), "0.3.1", desktopShortcut = true) { step, _ -> steps += step }

        assertEquals(listOf(AppInstallStep.CHECKING, AppInstallStep.COPYING, AppInstallStep.REGISTERING), steps.distinct())
        assertEquals("launcher 0.3.1", (installer.installDir / "DroidHub.exe").readText())
        assertEquals(InstalledApp("0.3.1", installer.installDir, AppManager.SETUP), installer.installed())
        assertEquals("0.3.1", Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, key, "DisplayVersion"))
        assertEquals("\"${installer.installDir / "DroidHub.exe"}\" --uninstall", Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, key, "UninstallString"))
        assertTrue((root / "StartMenu" / "$id.lnk").exists())
        assertTrue(installer.hasDesktopShortcut())
    }

    @Test
    fun `an update replaces every file and leaves nothing of the old copy behind`() = runBlocking<Unit> {
        installer.install(payload("0.3.1", extra = "old"), "0.3.1", desktopShortcut = true) { _, _ -> }
        (installer.installDir / "app" / "left-over-from-0.3.1.jar").writeText("old")

        installer.install(payload("0.3.2", extra = "new"), "0.3.2", desktopShortcut = false) { _, _ -> }
        assertEquals("0.3.2", installer.installed()?.version)
        assertEquals("new", (installer.installDir / "runtime" / "bin" / "file.txt").readText())
        assertFalse((installer.installDir / "app" / "left-over-from-0.3.1.jar").exists(), "the old version's files don't linger")
        assertEquals(listOf("${id}App"), (root / "Programs").listDirectoryEntries().map { it.fileName.toString() }, "no staging or old copy remains")
        assertFalse(installer.hasDesktopShortcut(), "unticking it removes the desktop shortcut")
    }

    @Test
    fun `an app that's open from the folder holds the update back, and keeps the old copy`() = runBlocking<Unit> {
        installer.install(payload("0.3.1"), "0.3.1", desktopShortcut = false) { _, _ -> }
        // An open file is enough for Windows to refuse moving the folder, the same as a running program.
        Files.newInputStream(installer.installDir / "runtime" / "bin" / "file.txt").use {
            assertFailsWith<AppStillRunningException> { installer.install(payload("0.3.2"), "0.3.2", desktopShortcut = false) { _, _ -> } }
        }
        assertEquals("0.3.1", installer.installed()?.version)
        assertFalse((root / "Programs" / "${id}App.new").exists())
    }

    @Test
    fun `uninstalling removes the program, registration and shortcuts, and nothing else`() = runBlocking<Unit> {
        val data = (root / "Data").createDirectories().resolve("device.txt").also { it.writeText("keep") }
        installer.install(payload("0.3.1"), "0.3.1", desktopShortcut = true) { _, _ -> }
        installer.uninstall()
        assertNull(installer.installed())
        assertFalse(installer.installDir.exists())
        assertFalse(Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, key))
        assertFalse((root / "StartMenu" / "$id.lnk").exists())
        assertFalse(installer.hasDesktopShortcut())
        assertEquals("keep", data.readText())
    }

    @Test
    fun `the uninstaller runs from a copy, which is removed after it ends`() = runBlocking<Unit> {
        installer.install(payload("0.3.1"), "0.3.1", desktopShortcut = false) { _, _ -> }
        val staged = installer.stageForUninstall()
        try {
            assertFalse(staged.startsWith(installer.installDir))
            assertEquals("launcher 0.3.1", staged.readText())
        } finally {
            Archives.deleteRecursively(staged.parent)
        }
    }

    @Test
    fun `a running copy asked to close closes through its own window`() {
        val launcher = ProcessHandle.current().info().command().get()
        val child = ProcessBuilder(launcher, "-cp", System.getProperty("java.class.path"), "dev.droidhub.platform.CloseOnRequestMain")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            // The window takes a moment to appear; asking before it's there reaches nothing, as for a real copy.
            val deadline = System.currentTimeMillis() + 30_000
            while (child.isAlive && System.currentTimeMillis() < deadline) {
                installer.askToClose(listOf(ProcessInUse(child.pid(), "java")))
                if (child.waitFor(1, TimeUnit.SECONDS)) break
            }
            assertFalse(child.isAlive, "it closed when asked")
            assertEquals(0, child.exitValue(), "by its own close, not by being ended from outside")
        } finally {
            child.destroyForcibly()
        }
    }

    @Test
    fun `a folder handed over for removal is removed once its process is gone, even though that process ended first`() {
        val folder = (root / "Staged").createDirectories().also { (it / "DroidHub.exe").writeText("copy") }
        // A separate JVM asks for the removal and ends at once, the way the uninstaller's copy does.
        val launcher = ProcessHandle.current().info().command().get()
        val classpath = System.getProperty("java.class.path")
        val child = ProcessBuilder(launcher, "-cp", classpath, "dev.droidhub.platform.RemoveAfterExitMain", folder.toString())
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        assertTrue(child.waitFor(60, TimeUnit.SECONDS))
        val deadline = System.currentTimeMillis() + 30_000
        while (folder.exists() && System.currentTimeMillis() < deadline) Thread.sleep(250)
        assertFalse(folder.exists())
    }

    @Test
    fun `deleting a folder removes a junction inside it, never what it points to`() {
        val outside = (root / "Outside").createDirectories().resolve("precious.txt").also { it.writeText("keep") }
        val folder = (root / "Folder").createDirectories()
        val link = folder / "link"
        val made = ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), outside.parent.toString()).redirectErrorStream(true).start().waitFor()
        assertEquals(0, made, "junction created")

        Archives.deleteRecursively(folder)
        assertFalse(folder.exists())
        assertEquals("keep", outside.readText(), "the folder the junction led to is untouched")
    }
}
