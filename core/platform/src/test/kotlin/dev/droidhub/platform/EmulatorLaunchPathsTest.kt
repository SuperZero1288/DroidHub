package dev.droidhub.platform

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmulatorLaunchPathsTest {
    private fun windowsOnly() = assumeTrue(HostInfo.detect().os == HostOs.WINDOWS)

    private fun ascii(value: String) = value.all { it.code < 128 }

    private class Fixture {
        val base: Path = Files.createTempDirectory("droidhub-paths").resolve("ぜろ").createDirectories()
        val sdk: Path = base.resolve("Sdk").createDirectories().also { it.resolve("marker.txt").writeText("sdk") }
        val avdHome: Path = base.resolve("avd").createDirectories()
        val userHome: Path = base.resolve("profile").createDirectories()
        val android: Path = userHome.resolve(".android").createDirectories().also { it.resolve("adbkey").writeText("key") }
        val root: Path = Files.createTempDirectory(Path.of(System.getenv("ProgramData") ?: "C:\\ProgramData"), "droidhub-test")
        val env = mapOf(
            "TEMP" to base.resolve("temp").toString(), "TMP" to base.resolve("temp").toString(),
            "LOCALAPPDATA" to base.resolve("local").toString(), "APPDATA" to base.resolve("roaming").toString(),
            "USERPROFILE" to userHome.toString(), "ProgramData" to root.absolutePathString(),
        )

        init {
            avdHome.resolve("Phone.avd").createDirectories().resolve("config.ini").writeText("AvdId=Phone\n")
            avdHome.resolve("Phone.ini").writeText("avd.ini.encoding=UTF-8\npath=$avdHome\\Phone.avd\npath.rel=avd/Phone.avd\ntarget=android-37.0\n")
        }

        /** Junctions first, so that removing them can't reach into what they lead to. */
        fun cleanUp() {
            root.toFile().listFiles().orEmpty().filter { Files.isSymbolicLink(it.toPath()) || runCatching { !it.toPath().toRealPath().startsWith(root.toRealPath()) }.getOrDefault(false) }
                .forEach { runCatching { Files.delete(it.toPath()) } }
            root.toFile().walkBottomUp().forEach { runCatching { it.delete() } }
        }
    }

    @Test
    fun `other operating systems start the emulator from its real paths`() {
        val sdk = Path.of("/home/ぜろ/sdk")
        val avd = Path.of("/home/ぜろ/avd")
        assertNull(LinuxBackend(HostInfo(HostOs.LINUX, HostArch.X86_64), emptyMap()).emulatorLaunchPaths(sdk, avd, "Phone"))
        assertNull(MacBackend(HostInfo(HostOs.MACOS, HostArch.ARM64), emptyMap()).emulatorLaunchPaths(sdk, avd, "Phone"))
    }

    @Test
    fun `links go under the new name, unless a folder from the old name is already there`() {
        val programData = Files.createTempDirectory("droidhub-roots")
        try {
            val env = mapOf("ProgramData" to programData.toString())
            assertEquals(listOf(programData.resolve("DroidHub").resolve("emulator")), WindowsEmulatorPaths.roots(env))
            programData.resolve("DroidLab").createDirectories()
            assertEquals(listOf(programData.resolve("DroidLab").resolve("emulator")), WindowsEmulatorPaths.roots(env))
        } finally {
            programData.toFile().deleteRecursively()
        }
    }

    @Test
    fun `nothing changes when every path is already ASCII`() {
        val env = mapOf(
            "TEMP" to "C:\\Temp", "TMP" to "C:\\Temp", "LOCALAPPDATA" to "C:\\Local", "APPDATA" to "C:\\Roaming",
            "USERPROFILE" to "C:\\Users\\zero", "ProgramData" to "C:\\ProgramData",
        )
        assertNull(WindowsEmulatorPaths.resolve(Path.of("C:\\Android\\Sdk"), Path.of("C:\\Android\\avd"), "Phone", env))
    }

    @Test
    fun `everything the emulator sees is ASCII, and leads to the real folders`() {
        windowsOnly()
        val f = Fixture()
        try {
            val paths = assertNotNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Phone", f.env))
            assertTrue(ascii(paths.sdk.toString()), paths.sdk.toString())
            assertEquals("sdk", paths.sdk.resolve("marker.txt").readText())
            paths.environment.forEach { (key, value) ->
                assertTrue(ascii(value), "$key=$value")
                assertTrue(Path.of(value).exists(), "$key=$value")
            }
            assertEquals("key", Path.of(paths.environment.getValue("ANDROID_USER_HOME")).resolve("adbkey").readText(), "adb keeps the same key")
            assertTrue(Path.of(paths.environment.getValue("LOCALAPPDATA")).resolve("Temp").exists(), "netsim looks for this folder")

            val pointer = Path.of(paths.environment.getValue("ANDROID_AVD_HOME")).resolve("Phone.ini").readText()
            assertTrue(ascii(pointer), pointer)
            assertTrue("target=android-37.0" in pointer, pointer)
            val avdPath = Path.of(pointer.lineSequence().first { it.startsWith("path=") }.removePrefix("path="))
            assertEquals("AvdId=Phone\n", avdPath.resolve("config.ini").readText(), "the pointer reaches the real device")
            assertTrue("ぜろ" in f.avdHome.resolve("Phone.ini").readText(), "Android Studio's copy stays as it was")
        } finally {
            f.cleanUp()
        }
    }

    @Test
    fun `a device kept in a folder of its own is reached through an ASCII path too`() {
        windowsOnly()
        val f = Fixture()
        try {
            val own = f.base.resolve("選んだ場所").resolve("Tablet.avd").createDirectories()
            own.resolve("config.ini").writeText("AvdId=Tablet\n")
            f.avdHome.resolve("Tablet.ini").writeText("avd.ini.encoding=UTF-8\npath=$own\ntarget=android-37.0\n")
            val paths = assertNotNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Tablet", f.env))
            val pointer = Path.of(paths.environment.getValue("ANDROID_AVD_HOME")).resolve("Tablet.ini").readText()
            assertTrue(ascii(pointer), pointer)
            val avdPath = Path.of(pointer.lineSequence().first { it.startsWith("path=") }.removePrefix("path="))
            assertEquals("AvdId=Tablet\n", avdPath.resolve("config.ini").readText(), "the pointer reaches the device in its own folder")
        } finally {
            f.cleanUp()
        }
    }

    @Test
    fun `a second start reuses the links, and removing one leaves its target alone`() {
        windowsOnly()
        val f = Fixture()
        try {
            val first = assertNotNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Phone", f.env))
            assertEquals(first, assertNotNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Phone", f.env)))
            Files.delete(first.sdk)
            assertFalse(first.sdk.exists())
            assertEquals("sdk", f.sdk.resolve("marker.txt").readText())
        } finally {
            f.cleanUp()
        }
    }

    @Test
    fun `a link leading somewhere else is replaced without touching what it led to`() {
        windowsOnly()
        val f = Fixture()
        try {
            val link = assertNotNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Phone", f.env)).sdk
            val other = f.base.resolve("other").createDirectories().also { it.resolve("other.txt").writeText("other") }
            Files.delete(link)
            assertEquals(0, ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), other.toString()).start().waitFor())
            assertTrue(link.resolve("other.txt").exists())

            assertEquals(link, assertNotNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Phone", f.env)).sdk)
            assertTrue(link.resolve("marker.txt").exists(), "it leads to the SDK again")
            assertTrue(other.resolve("other.txt").exists(), "what it used to lead to is untouched")
        } finally {
            f.cleanUp()
        }
    }

    @Test
    fun `with nowhere to create the links it falls back to a normal start`() {
        windowsOnly()
        val f = Fixture()
        try {
            val noRoot = f.env - "ProgramData"
            assertNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Phone", noRoot))
            assertNull(WindowsEmulatorPaths.resolve(f.sdk, f.avdHome, "Phone", noRoot + ("ProgramData" to f.base.toString())), "a non-ASCII root would be pointless")
        } finally {
            f.cleanUp()
        }
    }
}
