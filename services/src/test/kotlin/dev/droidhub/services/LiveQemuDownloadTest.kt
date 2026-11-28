package dev.droidhub.services

import dev.droidhub.catalog.CachingFetcher
import dev.droidhub.download.DownloadManager
import dev.droidhub.download.DownloadRequest
import dev.droidhub.download.DownloadState
import dev.droidhub.platform.Archives
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.HostOs
import dev.droidhub.platform.QemuSetupAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Opt-in with -Ddroidhub.e2e.qemudownload=true. Resolves the real plan from the official listing, downloads the real
 * installer through DroidHub's manager and verifies the published SHA-512. It never runs the installer: that needs
 * the user's own permission prompt and changes the system.
 */
class LiveQemuDownloadTest {
    @Test
    fun `the official installer resolves, downloads and matches its published checksum`() = runBlocking<Unit> {
        assumeTrue(System.getProperty("droidhub.e2e.qemudownload") == "true")
        val backend = HostBackends.current()
        assumeTrue(backend.host.os == HostOs.WINDOWS)
        val dir = Files.createTempDirectory("droidhub-qemu-live")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = CachingFetcher(dir.resolve("http"))
            val plan = backend.qemuProvisioner { fetcher.get(it).body }.plan(QemuSetupAction.INSTALL, null)
            val d = requireNotNull(plan.download)
            println("Package: ${plan.packageLabel} ${d.sizeBytes} ${d.checksum}")
            val manager = DownloadManager(scope, dir.resolve("downloads.json"))
            val id = manager.enqueue(DownloadRequest(d.title, d.url, dir.resolve(d.fileName), QEMU_SETUP_TAG, d.checksum, null))
            val task = withTimeout(30 * 60_000) {
                manager.tasks.map { list -> list.first { it.id == id } }.first { it.state == DownloadState.COMPLETED || it.state == DownloadState.FAILED }
            }
            assertEquals(DownloadState.COMPLETED, task.state, task.error)
            assertTrue(task.verified, "the published SHA-512 was checked")
            println("Verified ${task.totalBytes} bytes with ${task.checksum?.algo}")
        } finally {
            scope.cancel()
            Archives.deleteRecursively(dir)
        }
    }
}
