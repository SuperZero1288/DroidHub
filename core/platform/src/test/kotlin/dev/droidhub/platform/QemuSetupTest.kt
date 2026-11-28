package dev.droidhub.platform

import dev.droidhub.model.ChecksumAlgo
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import java.time.LocalDate
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WeilnetzListingTest {
    /** The structure of the real listing, captured on 2026-11-09. */
    private val listing = """
        <tr><td valign="top"><a href="qemu-w64-setup-20260729.exe">qemu-w64-setup-20260729.exe</a></td><td align="right">2026-07-29 15:39  </td><td align="right">197M</td><td>QEMU Installer for Windows (64 bit)</td></tr>
        <tr><td valign="top"><a href="qemu-w64-setup-20260729.sha512">qemu-w64-setup-20260729.sha512</a></td><td align="right">2026-07-29 15:39  </td><td align="right">158 </td><td>SHA-512 for installer</td></tr>
        <tr><td valign="top"><a href="qemu-w64-setup-20260811.exe">qemu-w64-setup-20260811.exe</a></td><td align="right">2026-08-11 21:37  </td><td align="right">197M</td><td>QEMU Installer for Windows (64 bit)</td></tr>
        <tr><td valign="top"><a href="qemu-w64-setup-20260805.exe">qemu-w64-setup-20260805.exe</a></td><td align="right">2026-08-05 09:04  </td><td align="right">197M</td><td>QEMU Installer for Windows (64 bit)</td></tr>
    """

    @Test
    fun `chooses the newest installer by the date in its name`() {
        val newest = WeilnetzListing.newest(listing)
        assertEquals("qemu-w64-setup-20260811.exe", newest?.fileName)
        assertEquals(LocalDate.of(2026, 8, 11), newest?.date)
        assertEquals(197L shl 20, newest?.sizeBytes)
    }

    @Test
    fun `a listing without installers yields nothing`() {
        assertNull(WeilnetzListing.newest("<html>maintenance</html>"))
    }

    @Test
    fun `reads the published checksum format and rejects anything else`() {
        val hash = "5bcf9eed634e8575a37b74f445af41a2fe4106da512d0c30c368301d4c105037fdfab40a5287367a28a957624cddebbc8c07e16c88ab6634f554cdf3d16bf543"
        val parsed = WeilnetzListing.parseChecksum("$hash  qemu-w64-setup-20260811.exe\n", "qemu-w64-setup-20260811.exe")
        assertEquals(ChecksumAlgo.SHA512, parsed?.algo)
        assertEquals(hash, parsed?.value)
        assertNull(WeilnetzListing.parseChecksum("$hash  other.exe", "qemu-w64-setup-20260811.exe"), "names another file")
        assertNull(WeilnetzListing.parseChecksum("abc123  qemu-w64-setup-20260811.exe", "qemu-w64-setup-20260811.exe"), "too short")
        assertNull(WeilnetzListing.parseChecksum("<html>not found</html>", "qemu-w64-setup-20260811.exe"))
    }
}

class WindowsProvisionerTest {
    private val hash = "a".repeat(128)
    private val listing = """<a href="qemu-w64-setup-20260811.exe">qemu-w64-setup-20260811.exe</a></td><td align="right">2026-08-11 21:37  </td><td align="right">197M</td>"""

    private fun provisioner(arch: HostArch = HostArch.X86_64, checksum: String = "$hash  qemu-w64-setup-20260811.exe") =
        WindowsQemuProvisioner(HostInfo(HostOs.WINDOWS, arch), mapOf("SystemRoot" to "C:\\Windows")) { url ->
            if (url.endsWith(".sha512")) checksum else listing
        }

    @Test
    fun `plan comes from the official listing, states the UAC prompt and verifies with SHA-512`() = runBlocking {
        val plan = provisioner().plan(QemuSetupAction.INSTALL, null)
        assertTrue(plan.available)
        assertTrue(plan.needsPermission)
        assertNotNull(plan.permissionNoteJa)
        assertEquals("https://qemu.weilnetz.de/w64/qemu-w64-setup-20260811.exe", plan.download?.url)
        assertEquals(ChecksumAlgo.SHA512, plan.download?.checksum?.algo)
        assertEquals("2026-08-11", plan.releaseLabel)
        assertNull(plan.noteEn, "no warning on the host the build is made for")
    }

    @Test
    fun `an unreadable checksum stops the plan rather than installing unverified`() = runBlocking {
        val failure = runCatching { provisioner(checksum = "<html>").plan(QemuSetupAction.INSTALL, null) }
        assertTrue(failure.isFailure)
    }

    @Test
    fun `Windows ARM64 is told the build runs under emulation without acceleration`() = runBlocking {
        val plan = provisioner(HostArch.ARM64).plan(QemuSetupAction.INSTALL, null)
        assertContains(plan.noteEn.orEmpty(), "without hardware acceleration")
    }

    @Test
    fun `installer runs silently through RunAs, and paths travel outside the script`() {
        val installer = Path("C:\\Users\\ぜろ\\AppData\\qemu setup.exe")
        val cmd = WindowsQemuProvisioner.installCommand(mapOf("SystemRoot" to "C:\\Windows"), installer, Path("D:\\Tools\\QEMU"))
        assertEquals("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", cmd.args.first())
        val script = cmd.args.last()
        assertContains(script, "-Verb RunAs")
        assertFalse(script.contains("ぜろ"), "values must not be interpolated into PowerShell code")
        assertEquals(installer.toString(), cmd.env["DROIDHUB_INSTALLER"])
        assertEquals("/S /D=D:\\Tools\\QEMU", cmd.env["DROIDHUB_ARGS"], "NSIS needs /D last and unquoted")
    }

    @Test
    fun `installing to the default location passes no folder`() {
        val cmd = WindowsQemuProvisioner.installCommand(emptyMap(), Path("a.exe"), null)
        assertEquals("/S", cmd.env["DROIDHUB_ARGS"])
    }
}

class MacProvisionerTest {
    private val release = """{"tag_name":"4.6.0","assets":[
        {"name":"Homebrew-4.6.0.pkg","size":34567,"digest":"sha256:abcd","browser_download_url":"https://github.com/Homebrew/brew/releases/download/4.6.0/Homebrew-4.6.0.pkg"},
        {"name":"checksums.txt","size":1,"browser_download_url":"https://github.com/x"}]}"""

    @Test
    fun `with Homebrew present it just installs the formula, without asking for a password`() = runBlocking {
        val brew = Path("/opt/homebrew/bin/brew")
        val plan = MacQemuProvisioner(HostInfo(HostOs.MACOS, HostArch.ARM64), { error("no fetch") }) { brew }.plan(QemuSetupAction.INSTALL, null)
        assertFalse(plan.needsPermission)
        assertNull(plan.download)
        assertEquals(listOf(brew.toString(), "install", "qemu"), plan.commands(null).single().args)
    }

    @Test
    fun `update and reinstall map to brew's verbs`() {
        assertEquals("upgrade", MacQemuProvisioner.brewCommand("brew", QemuSetupAction.UPDATE).args[1])
        assertEquals("reinstall", MacQemuProvisioner.brewCommand("brew", QemuSetupAction.REINSTALL).args[1])
    }

    @Test
    fun `Apple Silicon without Homebrew downloads the official pkg and uses the macOS prompt`() = runBlocking {
        val plan = MacQemuProvisioner(HostInfo(HostOs.MACOS, HostArch.ARM64), { release }) { null }.plan(QemuSetupAction.INSTALL, null)
        assertEquals("Homebrew-4.6.0.pkg", plan.download?.fileName)
        assertEquals("abcd", plan.download?.checksum?.value)
        val commands = plan.commands(Path("/tmp/Homebrew.pkg"))
        assertContains(commands[0].args.last(), "with administrator privileges")
        assertFalse(commands[0].args.last().contains("/tmp/Homebrew.pkg"), "the path travels in the environment")
        assertEquals(listOf(MacQemuProvisioner.APPLE_SILICON_BREW, "install", "qemu"), commands[1].args)
    }

    @Test
    fun `Intel without Homebrew hands off to Terminal and says so`() = runBlocking {
        val plan = MacQemuProvisioner(HostInfo(HostOs.MACOS, HostArch.X86_64), { error("no fetch") }) { null }.plan(QemuSetupAction.INSTALL, null)
        assertTrue(plan.finishesOutsideApp)
        assertContains(plan.commands(null).single().args.last(), "Terminal")
    }

    @Test
    fun `parses brew info`() {
        assertEquals("11.1.0", MacQemuProvisioner.parseBrewStable("""{"formulae":[{"versions":{"stable":"11.1.0","head":null}}]}"""))
        assertNull(MacQemuProvisioner.parseBrewStable("{}"))
    }
}

class LinuxPlansTest {
    @Test
    fun `packages match each family and CPU, including the disk tool and firmware`() {
        assertEquals(listOf("qemu-system-x86", "qemu-utils", "qemu-system-gui", "ovmf"), LinuxQemuPlans.packages(LinuxPackageManager.APT, HostArch.X86_64))
        assertContains(LinuxQemuPlans.packages(LinuxPackageManager.APT, HostArch.ARM64), "qemu-system-arm")
        assertContains(LinuxQemuPlans.packages(LinuxPackageManager.APT, HostArch.ARM64), "qemu-efi-aarch64")
        assertContains(LinuxQemuPlans.packages(LinuxPackageManager.DNF, HostArch.X86_64), "qemu-img")
        assertContains(LinuxQemuPlans.packages(LinuxPackageManager.DNF, HostArch.ARM64), "edk2-aarch64")
        assertContains(LinuxQemuPlans.packages(LinuxPackageManager.PACMAN, HostArch.X86_64), "qemu-desktop")
        assertContains(LinuxQemuPlans.packages(LinuxPackageManager.ZYPPER, HostArch.X86_64), "qemu-tools")
    }

    @Test
    fun `scripts are non-interactive and honour the action`() {
        val apt = LinuxQemuPlans.script(LinuxPackageManager.APT, HostArch.X86_64, QemuSetupAction.INSTALL)
        assertContains(apt, "apt-get update && apt-get install -y qemu-system-x86")
        assertContains(LinuxQemuPlans.script(LinuxPackageManager.APT, HostArch.X86_64, QemuSetupAction.UPDATE), "--only-upgrade")
        assertContains(LinuxQemuPlans.script(LinuxPackageManager.APT, HostArch.X86_64, QemuSetupAction.REINSTALL), "--reinstall")
        assertContains(LinuxQemuPlans.script(LinuxPackageManager.DNF, HostArch.X86_64, QemuSetupAction.REINSTALL), "dnf reinstall -y")
        assertContains(LinuxQemuPlans.script(LinuxPackageManager.PACMAN, HostArch.X86_64, QemuSetupAction.INSTALL), "--noconfirm")
        assertContains(LinuxQemuPlans.script(LinuxPackageManager.ZYPPER, HostArch.X86_64, QemuSetupAction.INSTALL), "--non-interactive")
    }

    private fun tools(vararg present: String): (String) -> Path? = { name -> if (name in present) Path("/usr/bin/$name") else null }

    @Test
    fun `permission goes through pkexec with one prompt`() = runBlocking {
        val plan = LinuxQemuProvisioner(HostInfo(HostOs.LINUX, HostArch.X86_64), tools("apt-get", "pkexec")) { false }.plan(QemuSetupAction.INSTALL, null)
        assertTrue(plan.needsPermission)
        val command = plan.commands(null).single().args
        assertEquals(listOf(Path("/usr/bin/pkexec").toString(), "/bin/sh", "-c"), command.take(3))
        assertFalse(command[3].contains("usermod"), "KVM already works, so nothing else changes")
    }

    @Test
    fun `KVM access is added and stated when it's missing`() = runBlocking {
        val plan = LinuxQemuProvisioner(HostInfo(HostOs.LINUX, HostArch.X86_64), tools("dnf", "pkexec")) { true }.plan(QemuSetupAction.INSTALL, null)
        val command = plan.commands(null).single().args
        assertContains(command[3], "usermod -aG kvm")
        assertEquals(System.getProperty("user.name"), command.last(), "the name is an argument, not part of the script")
        assertContains(plan.permissionNoteEn.orEmpty(), "kvm group")
    }

    @Test
    fun `no package manager or no pkexec explains itself instead of failing silently`() = runBlocking {
        val none = LinuxQemuProvisioner(HostInfo(HostOs.LINUX, HostArch.X86_64), tools("pkexec")) { false }.plan(QemuSetupAction.INSTALL, null)
        assertFalse(none.available)
        assertNotNull(none.noteEn)
        val noPrompt = LinuxQemuProvisioner(HostInfo(HostOs.LINUX, HostArch.X86_64), tools("apt-get")) { false }.plan(QemuSetupAction.INSTALL, null)
        assertFalse(noPrompt.available)
        assertContains(noPrompt.noteEn.orEmpty(), "sudo")
    }

    @Test
    fun `reads what the distribution offers`() {
        assertEquals("1:8.2.2+ds-0ubuntu1", LinuxQemuPlans.parseOfferedVersion(LinuxPackageManager.APT, "qemu-system-x86:\n  Installed: (none)\n  Candidate: 1:8.2.2+ds-0ubuntu1\n"))
        assertNull(LinuxQemuPlans.parseOfferedVersion(LinuxPackageManager.APT, "  Candidate: (none)"))
        assertEquals("9.1.0", LinuxQemuPlans.parseOfferedVersion(LinuxPackageManager.DNF, "Name : qemu\nVersion : 8.0.0\nName : qemu\nVersion : 9.1.0\n"))
    }
}

class QemuSetupDiagnosticsTest {
    private fun titleOf(code: Int, vararg lines: String) = QemuSetupDiagnostics.analyze(lines.toList(), code).titleEn

    @Test
    fun `failures explain the cause`() {
        assertEquals("Permission was declined", titleOf(WindowsQemuProvisioner.UAC_DECLINED))
        assertEquals("Permission was declined", titleOf(126, "Error executing command as another user: Not authorized"))
        assertEquals("Permission was declined", titleOf(1, "execution error: User canceled. (-128)"))
        assertEquals("Another software update is running", titleOf(100, "E: Could not get lock /var/lib/dpkg/lock-frontend"))
        assertEquals("Your distribution doesn't offer these packages", titleOf(100, "E: Unable to locate package qemu-system-x86"))
        assertEquals("Couldn't reach the network", titleOf(1, "Temporary failure resolving 'deb.debian.org'"))
        assertEquals("Xcode Command Line Tools are required", titleOf(1, "Error: Xcode alone is not sufficient. Install the Command Line Tools"))
        assertEquals("Installation failed (exit code 77)", titleOf(77, "something else"))
    }

    @Test
    fun `the last output line is kept as evidence`() {
        assertEquals("boom", QemuSetupDiagnostics.analyze(listOf("first", "boom", "  "), 3).evidence)
    }
}

class QemuVersionsTest {
    @Test
    fun `compares numerically and ignores packaging decoration`() {
        assertEquals(true, QemuVersions.isNewer("11.1.0", "9.2.0"))
        assertEquals(false, QemuVersions.isNewer("9.2.0", "11.1.0"))
        assertEquals(false, QemuVersions.isNewer("1:8.2.2+ds-0ubuntu1", "8.2.2"))
        assertEquals(true, QemuVersions.isNewer("8.2.3", "8.2"))
        assertNull(QemuVersions.isNewer(null, "8.2.2"))
        assertNull(QemuVersions.isNewer("unknown", "8.2.2"))
    }
}
