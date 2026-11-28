package dev.droidhub.services

import com.sun.net.httpserver.HttpServer
import dev.droidhub.download.DownloadManager
import dev.droidhub.download.DownloadState
import dev.droidhub.engine.qemu.QemuCheck
import dev.droidhub.engine.qemu.QemuCheckState
import dev.droidhub.engine.qemu.QemuComponent
import dev.droidhub.engine.qemu.QemuVerification
import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import dev.droidhub.platform.QemuDownload
import dev.droidhub.platform.QemuLatest
import dev.droidhub.platform.QemuProvisioner
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.platform.QemuSetupPlan
import dev.droidhub.platform.SetupCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class QemuSetupServiceTest {
    private lateinit var server: HttpServer
    private lateinit var dir: Path
    private lateinit var scope: CoroutineScope
    private lateinit var downloads: DownloadManager
    private val payload = ByteArray(256 * 1024) { (it % 251).toByte() }
    private var requests = 0

    private val good = QemuVerification(listOf(QemuCheck(QemuComponent.SYSTEM, QemuCheckState.OK, "qemu 11.1.0")), "11.1.0", Path("/qemu/qemu-system-x86_64"))
    private val bad = QemuVerification(listOf(QemuCheck(QemuComponent.SYSTEM, QemuCheckState.FAILED, "did not run", "ja", "reinstall")), null, Path("/qemu/qemu-system-x86_64"))
    private val absent = QemuVerification(listOf(QemuCheck(QemuComponent.SYSTEM, QemuCheckState.FAILED, "not found")), null, null)

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("droidhub-qemu-setup")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        downloads = DownloadManager(scope, dir.resolve("downloads.json"), retryBaseDelayMillis = 1, maxRetries = 0)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/setup.exe") { exchange ->
            requests++
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        downloads.shutdown()
        scope.cancel()
    }

    private val url get() = "http://127.0.0.1:${server.address.port}/setup.exe"
    private fun sha512(bytes: ByteArray) = MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

    private inner class FakeProvisioner(val withDownload: Boolean = true, val checksum: String = sha512(payload), val available: Boolean = true) : QemuProvisioner {
        val actions = mutableListOf<QemuSetupAction>()
        var fileGiven: Path? = null
        override suspend fun latest() = QemuLatest("11.1.0")
        override suspend fun plan(action: QemuSetupAction, installDir: Path?): QemuSetupPlan {
            actions += action
            return QemuSetupPlan(
                available = available,
                packageLabel = "setup.exe",
                sourceLabel = "test",
                sourceUrl = "https://example.org",
                download = if (withDownload) QemuDownload("QEMU", url, "setup.exe", Checksum(ChecksumAlgo.SHA512, checksum), payload.size.toLong()) else null,
                releaseLabel = "2026-08-11",
                noteJa = "ja",
                noteEn = "en",
                commands = { file ->
                    fileGiven = file
                    listOf(SetupCommand("ja", "en", listOf("installer")))
                },
            )
        }
    }

    private fun service(
        provisioner: QemuProvisioner,
        verifications: MutableList<QemuVerification> = mutableListOf(good),
        exitCode: Int = 0,
        output: List<String> = listOf("installing"),
        running: Boolean = false,
        recorded: MutableList<SetupCommand> = mutableListOf(),
    ) = QemuSetupService(
        provisioner = provisioner,
        downloads = downloads,
        downloadDir = { dir },
        installDir = { null },
        recordFile = dir.resolve("qemu-setup.json"),
        verifier = { if (verifications.size > 1) verifications.removeAt(0) else verifications.single() },
        refreshEngines = {},
        hasRunningQemuDevice = { running },
        log = null,
        scope = scope,
        runCommand = { command, onLine ->
            recorded += command
            output.forEach(onLine)
            exitCode
        },
    )

    private fun QemuSetupService.awaitEnd(): QemuSetupState = runBlocking {
        withTimeout(30_000) { state.first { !it.busy && it.phase != QemuSetupPhase.IDLE } }
    }

    @Test
    fun `one tap downloads, verifies the checksum, installs and proves the result`() {
        val provisioner = FakeProvisioner()
        val recorded = mutableListOf<SetupCommand>()
        val service = service(provisioner, recorded = recorded)
        service.start(QemuSetupAction.INSTALL)
        val end = service.awaitEnd()

        assertEquals(QemuSetupPhase.DONE, end.phase, end.diagnosis?.toString())
        assertEquals(1, recorded.size)
        assertEquals(dir.resolve("qemu/setup.exe"), provisioner.fileGiven)
        assertEquals("11.1.0", end.verification?.version)
        assertEquals("2026-08-11", end.record?.releaseLabel)
        assertTrue(downloads.tasks.value.single().verified)
        assertFalse(dir.resolve("qemu/setup.exe").exists(), "the installer isn't left behind after success")
    }

    @Test
    fun `the record survives a restart so updates can be detected`() {
        val service = service(FakeProvisioner())
        service.start(QemuSetupAction.INSTALL)
        service.awaitEnd()
        val reopened = service(FakeProvisioner())
        assertEquals("2026-08-11", reopened.state.value.record?.releaseLabel)
    }

    @Test
    fun `a corrupted download never reaches the installer`() {
        val recorded = mutableListOf<SetupCommand>()
        val service = service(FakeProvisioner(checksum = "0".repeat(128)), recorded = recorded)
        service.start(QemuSetupAction.INSTALL)
        val end = service.awaitEnd()
        assertEquals(QemuSetupPhase.FAILED, end.phase)
        assertEquals("The download failed", end.diagnosis?.titleEn)
        assertTrue(recorded.isEmpty())
    }

    @Test
    fun `declining the permission prompt is explained, and a retry doesn't download again`() {
        val provisioner = FakeProvisioner()
        val declined = service(provisioner, exitCode = 1223)
        declined.start(QemuSetupAction.INSTALL)
        val end = declined.awaitEnd()
        assertEquals(QemuSetupPhase.FAILED, end.phase)
        assertEquals("Permission was declined", end.diagnosis?.titleEn)
        assertEquals(1, requests)
        assertTrue(dir.resolve("qemu/setup.exe").exists(), "kept for the retry")

        val retry = service(provisioner)
        retry.start(QemuSetupAction.INSTALL)
        assertEquals(QemuSetupPhase.DONE, retry.awaitEnd().phase)
        assertEquals(1, requests, "the verified file is reused")
    }

    @Test
    fun `an install that doesn't work isn't reported as success`() {
        val service = service(FakeProvisioner(withDownload = false), verifications = mutableListOf(bad))
        service.start(QemuSetupAction.INSTALL)
        val end = service.awaitEnd()
        assertEquals(QemuSetupPhase.FAILED, end.phase)
        assertEquals("The check after installing failed", end.diagnosis?.titleEn)
        assertEquals("reinstall", end.diagnosis?.remedyEn)
        assertEquals("did not run", end.diagnosis?.evidence)
        assertEquals(null, end.record)
    }

    @Test
    fun `a running QEMU device blocks replacing its files`() {
        val recorded = mutableListOf<SetupCommand>()
        val service = service(FakeProvisioner(withDownload = false), running = true, recorded = recorded)
        service.start(QemuSetupAction.REINSTALL)
        val end = service.state.value
        assertEquals(QemuSetupPhase.FAILED, end.phase)
        assertEquals("A QEMU device is running", end.diagnosis?.titleEn)
        assertTrue(recorded.isEmpty())
    }

    @Test
    fun `an environment that can't be automated says why`() {
        val service = service(FakeProvisioner(withDownload = false, available = false))
        service.start(QemuSetupAction.INSTALL)
        val end = service.awaitEnd()
        assertEquals("This can't be automated here", end.diagnosis?.titleEn)
        assertEquals("en", end.diagnosis?.remedyEn)
    }

    @Test
    fun `refresh reports what's installed and prepares the next plan`() = runBlocking<Unit> {
        val provisioner = FakeProvisioner(withDownload = false)
        val service = service(provisioner, verifications = mutableListOf(absent))
        service.refresh()
        val state = withTimeout(10_000) { service.state.first { it.plan != null } }
        assertFalse(state.installed)
        assertEquals(listOf(QemuSetupAction.INSTALL), provisioner.actions)
        assertNotNull(state.plan)
    }

    @Test
    fun `update detection uses versions, or an installer's date`() {
        val old = good.copy(version = "9.0.0")
        assertTrue(QemuSetupService.isUpdateAvailable(QemuLatest("11.1.0"), old, null))
        assertFalse(QemuSetupService.isUpdateAvailable(QemuLatest("11.1.0"), good, null))
        val record = QemuSetupRecord(releaseLabel = "2026-08-05", installedAtMillis = 1)
        assertTrue(QemuSetupService.isUpdateAvailable(QemuLatest(null, LocalDate.of(2026, 8, 11)), good, record))
        assertFalse(QemuSetupService.isUpdateAvailable(QemuLatest(null, LocalDate.of(2026, 8, 5)), good, record))
        assertFalse(QemuSetupService.isUpdateAvailable(null, good, record))
        assertFalse(QemuSetupService.isUpdateAvailable(QemuLatest("11.1.0"), absent, null), "nothing installed, nothing to update")
    }

    @Test
    fun `cancelling a download stops the flow without running anything`() = runBlocking {
        val recorded = mutableListOf<SetupCommand>()
        server.removeContext("/setup.exe")
        server.createContext("/setup.exe") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { out ->
                out.write(payload, 0, 1024)
                out.flush()
                Thread.sleep(5_000)
            }
        }
        val service = service(FakeProvisioner(), recorded = recorded)
        service.start(QemuSetupAction.INSTALL)
        withTimeout(10_000) { service.state.first { it.phase == QemuSetupPhase.DOWNLOADING && it.downloadId != null } }
        withTimeout(10_000) { downloads.tasks.first { list -> list.any { it.state == DownloadState.RUNNING } } }
        service.cancel()
        val end = withTimeout(10_000) { service.state.first { it.phase == QemuSetupPhase.IDLE } }
        assertEquals(QemuSetupPhase.IDLE, end.phase)
        assertTrue(recorded.isEmpty())
    }
}
