package dev.droidhub.platform

import kotlinx.serialization.Serializable
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArgumentSplittingTest {
    @Test
    fun `quotes group and shell metacharacters stay literal`() {
        assertEquals(listOf("-a", "b c", "d;rm", "\$HOME", "&&"), splitArguments("""-a "b c" d;rm ${'$'}HOME &&"""))
        assertEquals(listOf("x y", ""), splitArguments("""'x y' """""))
        assertEquals(emptyList(), splitArguments("   "))
    }
}

class HostDetectionTest {
    @Test
    fun `maps JVM properties to host`() {
        assertEquals(HostInfo(HostOs.WINDOWS, HostArch.X86_64), HostInfo.detect("Windows 11", "amd64"))
        assertEquals(HostInfo(HostOs.MACOS, HostArch.ARM64), HostInfo.detect("Mac OS X", "aarch64"))
        assertEquals(HostInfo(HostOs.LINUX, HostArch.ARM64), HostInfo.detect("Linux", "aarch64"))
    }

    @Test
    fun `sdk keys match repository vocabulary`() {
        val mac = HostInfo(HostOs.MACOS, HostArch.ARM64)
        assertEquals("macosx", mac.sdkHostOs)
        assertEquals("aarch64", mac.sdkHostArch)
    }

    @Test
    fun `windows flags non-ASCII paths, other OSes don't`() {
        val win = WindowsBackend(HostInfo(HostOs.WINDOWS, HostArch.X86_64), emptyMap())
        assertTrue(win.isRiskyPath(java.nio.file.Path.of("ぜろ", "sdk")))
        assertFalse(win.isRiskyPath(java.nio.file.Path.of("sdk", "avd")))
        val note = win.pathRiskNote(listOf(java.nio.file.Path.of("ぜろ", "a"), java.nio.file.Path.of("ぜろ", "b"), java.nio.file.Path.of("c")))
        assertTrue(note != null && note.en.contains("a") && note.en.contains("b"), "risky paths are combined into one note")
        assertEquals(null, win.pathRiskNote(listOf(java.nio.file.Path.of("c"))))
    }
}

@Serializable
private data class Sample(val value: Int)

class JsonStoreTest {
    private val dir = Files.createTempDirectory("droidhub-store")
    private val file = dir.resolve("s.json")
    private fun store() = JsonStore(file, Sample.serializer(), { Sample(-1) })

    @Test
    fun `round trips and returns default when empty`() {
        assertEquals(Sample(-1), store().load())
        store().save(Sample(1))
        assertEquals(Sample(1), store().load())
    }

    @Test
    fun `corrupted primary falls back to backup`() {
        store().save(Sample(1))
        store().save(Sample(2)) // backup now holds Sample(1)
        file.writeText("{ broken")
        assertEquals(Sample(1), store().load())
        assertTrue(dir.resolve("s.json.corrupt").exists(), "the corrupt file is kept for inspection")
    }

    @Test
    fun `no temp file stays behind`() {
        store().save(Sample(3))
        assertFalse(dir.resolve("s.json.tmp").exists())
    }
}

class ArchivesTest {
    private val dir = Files.createTempDirectory("droidhub-zip")

    private fun zip(vararg entries: Pair<String, String>) = dir.resolve("a.zip").also { p ->
        ZipOutputStream(Files.newOutputStream(p)).use { z ->
            entries.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() }
        }
    }

    @Test
    fun `extracts nested files`() {
        val target = dir.resolve("out")
        Archives.extractZip(zip("x86_64/system.img" to "data"), target)
        assertEquals("data", Files.readString(target.resolve("x86_64/system.img")))
        assertEquals(target.resolve("x86_64"), Archives.singleChildOrSelf(target))
    }

    @Test
    fun `refuses zip slip`() {
        assertFailsWith<IOException> { Archives.extractZip(zip("../../evil.txt" to "x"), dir.resolve("out")) }
        assertFalse(dir.parent.resolve("evil.txt").exists())
    }

    @Test
    fun `recursive delete handles read-only files`() {
        val target = dir.resolve("device"); Files.createDirectories(target.resolve("data/misc"))
        val file = target.resolve("data/misc/pstore.bin")
        Files.writeString(file, "x")
        assertTrue(file.toFile().setReadOnly())
        Archives.deleteRecursively(target)
        assertFalse(target.exists())
    }

    @Test
    fun `zip directory skips excluded paths`() {
        val src = dir.resolve("src2"); Files.createDirectories(src.resolve("a.lock"))
        Files.writeString(src.resolve("a.lock/pid"), "1")
        Files.writeString(src.resolve("keep.img"), "x")
        val out = dir.resolve("b2.zip")
        Archives.zipDirectory(src, out, exclude = { p -> p.any { it.toString().endsWith(".lock") } })
        val restored = dir.resolve("r2")
        Archives.extractZip(out, restored)
        assertTrue(restored.resolve("keep.img").exists())
        assertFalse(restored.resolve("a.lock").exists())
    }

    @Test
    fun `zip directory includes extra entries and restores`() {
        val src = dir.resolve("src"); Files.createDirectories(src.resolve("sub"))
        Files.writeString(src.resolve("sub/f.txt"), "hello")
        val out = dir.resolve("backup.zip")
        Archives.zipDirectory(src, out, mapOf("meta.json" to "{}".toByteArray()))
        val restored = dir.resolve("restored")
        Archives.extractZip(out, restored)
        assertEquals("hello", Files.readString(restored.resolve("sub/f.txt")))
        assertEquals("{}", Files.readString(restored.resolve("meta.json")))
    }
}
