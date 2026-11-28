package dev.droidhub.platform

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FolderUsageTest {
    private val self = ProcessHandle.current().pid()

    @Test
    fun `a process running from a folder is found on every OS`() {
        val java = Path(ProcessHandle.current().info().command().get())
        val found = HostBackends.current().processesUsing(java.parent)
        assertTrue(found.any { it.pid == self }, "found: $found")
    }

    @Test
    fun `a folder nothing is using gives an empty list`() {
        val folder = Files.createTempDirectory("droidhub-free")
        folder.resolve("file.txt").writeText("x")
        assertEquals(emptyList(), HostBackends.current().processesUsing(folder).filter { it.pid != self })
    }

    @Test
    fun `a folder that doesn't exist isn't an error`() {
        assertEquals(emptyList(), HostBackends.current().processesUsing(Files.createTempDirectory("droidhub-none").resolve("missing")))
    }

    @Test
    fun `on Windows a process that only has a file open is found too, with its name and path`() {
        assumeTrue(HostInfo.detect().os == HostOs.WINDOWS)
        val folder = Files.createTempDirectory("droidhub-open")
        val file = folder.resolve("held.bin").also { it.writeText("x") }
        RandomAccessFile(file.toFile(), "rw").use {
            val found = HostBackends.current().processesUsing(folder).firstOrNull { it.pid == self }
            assertTrue(found != null, "this process holds the file")
            assertTrue(found.name.isNotBlank())
            assertTrue(found.path?.endsWith(".exe") == true, found.path.toString())
        }
    }
}
