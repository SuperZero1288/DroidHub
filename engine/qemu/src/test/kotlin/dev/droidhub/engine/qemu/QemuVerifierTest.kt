package dev.droidhub.engine.qemu

import dev.droidhub.platform.AcceleratorKind
import dev.droidhub.platform.AcceleratorStatus
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.ExecResult
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostInfo
import dev.droidhub.platform.HostOs
import dev.droidhub.platform.PlatformNote
import dev.droidhub.platform.QemuProvisioner
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeBackend(private val accel: AcceleratorStatus, arch: HostArch = HostArch.X86_64) : HostBackend {
    override val host = HostInfo(HostOs.WINDOWS, arch)
    override val locations = DefaultLocations(Path("c"), Path("d"), Path("e"), Path("l"), emptyList(), Path("a"))
    override val qemuSearchDirs = emptyList<Path>()
    override fun executableName(base: String) = base
    override suspend fun probeAccelerator() = accel
    override fun qemuAccelArgs(status: AcceleratorStatus) = listOf("-accel", "whpx,kernel-irqchip=off")
    override fun qemuCpuModel(status: AcceleratorStatus) = "max"
    override fun notes() = emptyList<PlatformNote>()
    override fun isRiskyPath(path: Path) = false
    override fun pathRiskNote(paths: List<Path>) = null
    override fun openInFileManager(path: Path) = Unit
    override fun qemuProvisioner(fetchText: suspend (String) -> String): QemuProvisioner = error("unused")
}

class QemuVerifierTest {
    private val usable = AcceleratorStatus(AcceleratorKind.WHPX, true, "Not checked yet", "enable ja", "enable en")
    private val commands = mutableListOf<List<String>>()

    private fun ok(stdout: String = "") = ExecResult(0, stdout, "")

    /** Behaves like a healthy QEMU. Tests override single commands to simulate one failure at a time. */
    private fun healthy(command: List<String>): ExecResult = when {
        "--version" in command -> ok("QEMU emulator version 11.1.0 (v11.1.0-12049-gabc)\nCopyright")
        "create" in command -> ok()
        "info" in command -> ok("image: check.qcow2\nfile format: qcow2")
        "-accel" in command && "help" in command -> ok("Accelerators supported in QEMU binary:\ntcg\nwhpx\n")
        "-machine" in command -> ExecResult(-1, "", "", timedOut = true)
        "-display" in command && "help" in command -> ok("Available display backend types:\nnone\ngtk\nsdl\n")
        else -> error("Unexpected command: $command")
    }

    private fun verifier(
        accel: AcceleratorStatus = usable,
        firmware: String? = "share/edk2-x86_64-code.fd",
        found: (String) -> Path? = { Path("/qemu/$it") },
        respond: (List<String>) -> ExecResult = ::healthy,
    ) = QemuVerifier(FakeBackend(accel), found, { firmware }) { command, _ ->
        commands += command
        respond(command)
    }

    private fun QemuVerification.state(component: QemuComponent) = checks.single { it.component == component }.state

    @Test
    fun `a healthy install passes every check by really running the binaries`() = runBlocking {
        val result = verifier().verify()
        assertTrue(result.passed)
        assertEquals("11.1.0", result.version)
        assertTrue(result.checks.all { it.state == QemuCheckState.OK }, result.checks.toString())
        assertEquals(setOf(QemuComponent.SYSTEM, QemuComponent.DISK_TOOL, QemuComponent.ACCELERATOR, QemuComponent.FIRMWARE, QemuComponent.DISPLAY), result.checks.map { it.component }.toSet())
        assertTrue(commands.any { "create" in it }, "the disk tool makes a real disk")
        assertTrue(commands.any { "-machine" in it && "-S" in it && "whpx,kernel-irqchip=off" in it }, "an empty VM proves the accelerator")
    }

    @Test
    fun `missing QEMU fails with a remedy and no version`() = runBlocking {
        val result = verifier(found = { null }).verify()
        assertFalse(result.passed)
        assertNull(result.binary)
        assertTrue(result.checks.single().remedyEn!!.isNotBlank())
    }

    @Test
    fun `a binary that doesn't run fails`() = runBlocking {
        val result = verifier(respond = { c -> if ("--version" in c) ExecResult(-1, "", "missing DLL") else healthy(c) }).verify()
        assertFalse(result.passed)
        assertEquals(QemuCheckState.FAILED, result.state(QemuComponent.SYSTEM))
    }

    @Test
    fun `a missing disk tool fails because devices can't be created`() = runBlocking {
        val result = verifier(found = { name -> if (name == "qemu-img") null else Path("/qemu/$name") }).verify()
        assertFalse(result.passed)
        assertEquals(QemuCheckState.FAILED, result.state(QemuComponent.DISK_TOOL))
    }

    @Test
    fun `an accelerator that won't start is a warning with its remedy, since QEMU still runs`() = runBlocking {
        val result = verifier(respond = { c -> if ("-machine" in c) ExecResult(1, "", "whpx: No accelerator found") else healthy(c) }).verify()
        assertTrue(result.passed)
        val check = result.checks.single { it.component == QemuComponent.ACCELERATOR }
        assertEquals(QemuCheckState.WARNING, check.state)
        assertEquals("whpx: No accelerator found", check.detail)
        assertEquals("enable en", check.remedyEn)
    }

    @Test
    fun `a build without the accelerator is a warning`() = runBlocking {
        val result = verifier(respond = { c -> if ("-accel" in c && "help" in c) ok("tcg\n") else healthy(c) }).verify()
        assertEquals(QemuCheckState.WARNING, result.state(QemuComponent.ACCELERATOR))
        assertTrue(commands.none { "-machine" in it }, "no VM is started for an accelerator that isn't built in")
    }

    @Test
    fun `an unusable accelerator isn't started at all`() = runBlocking {
        val blocked = AcceleratorStatus(AcceleratorKind.KVM, false, "/dev/kvm permission denied", "ja", "add to group")
        val result = verifier(accel = blocked).verify()
        assertEquals(QemuCheckState.WARNING, result.state(QemuComponent.ACCELERATOR))
        assertTrue(commands.none { "-machine" in it })
    }

    @Test
    fun `missing firmware or display are warnings`() = runBlocking {
        val result = verifier(firmware = null, respond = { c -> if ("-display" in c) ok("Available display backend types:\nnone\n") else healthy(c) }).verify()
        assertTrue(result.passed)
        assertEquals(QemuCheckState.WARNING, result.state(QemuComponent.FIRMWARE))
        assertEquals(QemuCheckState.WARNING, result.state(QemuComponent.DISPLAY))
    }

    @Test
    fun `parsers read QEMU's real output`() {
        assertEquals("9.2.0", QemuVerifier.parseVersion("QEMU emulator version 9.2.0\nCopyright (c) 2003-2024"))
        assertNull(QemuVerifier.parseVersion("nothing"))
        assertEquals(listOf("sdl", "gtk"), QemuVerifier.parseDisplays("Available display backend types:\nnone\nsdl\ngtk\ncurses\n"))
    }
}
