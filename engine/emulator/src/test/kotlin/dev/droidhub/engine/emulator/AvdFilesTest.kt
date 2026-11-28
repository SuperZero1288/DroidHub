package dev.droidhub.engine.emulator

import dev.droidhub.engine.Diagnostics
import dev.droidhub.engine.safeIdentifier
import dev.droidhub.model.Abi
import dev.droidhub.model.DeviceHardware
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.EngineKind
import dev.droidhub.model.GpuMode
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.NetworkMode
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AvdFilesTest {
    private val image = SystemImage(
        id = "system-images;android-34;google_apis_playstore;x86_64",
        source = ImageSource.GOOGLE_EMULATOR,
        displayName = "Play",
        androidVersion = "14",
        apiLevel = 34,
        apiLabel = "34",
        abi = Abi.X86_64,
        flavor = ImageFlavor.GOOGLE_PLAY,
        hasGms = TriState.YES,
        hasPlayStore = TriState.YES,
        engine = EngineKind.GOOGLE_EMULATOR,
        format = ImageFormat.SDK_SYSTEM_IMAGE,
        sdkPath = "system-images;android-34;google_apis_playstore;x86_64",
        sdkTag = "google_apis_playstore",
        sdkTagDisplay = "Google Play",
        baseStatus = ImageStatus.AVAILABLE,
    )

    private val profile = DeviceProfile(
        id = "x", name = "テスト端末", engine = EngineKind.GOOGLE_EMULATOR, imageId = image.id,
        cpuCores = 6, ramMb = 4096, storageMb = 16384, widthPx = 1080, heightPx = 2400, dpi = 420,
        gpu = GpuMode.SOFTWARE, network = NetworkMode.LTE, avdName = "Test_1",
    )

    @Test
    fun `hardware follows the device type`() {
        val phone = AvdFiles.buildConfig(profile, image)
        assertEquals("no", phone["hw.dPad"])
        assertEquals("no", phone["hw.mainKeys"])
        assertEquals("false", phone["hw.lcd.circular"])
        assertEquals("emulated", phone["hw.camera.back"])

        val tv = AvdFiles.buildConfig(profile.copy(hardware = DeviceHardware.TV), image)
        assertEquals("yes", tv["hw.dPad"])
        assertEquals("yes", tv["hw.mainKeys"])
        assertEquals("none", tv["hw.camera.back"])
        assertEquals("no", tv["hw.accelerometer"])

        val wear = AvdFiles.buildConfig(profile.copy(hardware = DeviceHardware.WEAR), image)
        assertEquals("true", wear["hw.lcd.circular"])
    }

    @Test
    fun `Play Store is enabled for images that state they include it, whatever their kind`() {
        val wear = image.copy(flavor = ImageFlavor.PLATFORM, hasPlayStore = TriState.YES)
        assertEquals("yes", AvdFiles.buildConfig(profile, wear)["PlayStore.enabled"])
        val unknown = image.copy(flavor = ImageFlavor.PLATFORM, hasPlayStore = TriState.UNKNOWN)
        assertEquals("no", AvdFiles.buildConfig(profile, unknown)["PlayStore.enabled"])
    }

    @Test
    fun `config maps device settings to the keys the emulator reads`() {
        val c = AvdFiles.buildConfig(profile, image)
        assertEquals("system-images/android-34/google_apis_playstore/x86_64/", c["image.sysdir.1"], "must use forward slashes")
        assertEquals("yes", c["PlayStore.enabled"])
        assertEquals("x86_64", c["abi.type"])
        assertEquals("x86_64", c["hw.cpu.arch"])
        assertEquals("6", c["hw.cpu.ncore"])
        assertEquals("4096M", c["hw.ramSize"])
        assertEquals("16384M", c["disk.dataPartition.size"])
        assertEquals("420", c["hw.lcd.density"])
        assertEquals("software", c["hw.gpu.mode"])
        assertEquals("lte", c["runtime.network.speed"])
        assertEquals("テスト端末", c["avd.ini.displayname"])
    }

    @Test
    fun `arm64 uses the emulator's architecture name`() {
        val c = AvdFiles.buildConfig(profile, image.copy(abi = Abi.ARM64_V8A))
        assertEquals("arm64-v8a", c["abi.type"])
        assertEquals("arm64", c["hw.cpu.arch"])
    }

    @Test
    fun `writes ini pointer and keeps values users set outside DroidHub on update`() {
        val home: Path = Files.createTempDirectory("droidhub-avd")
        AvdFiles.write(home, profile, image)
        val ini = AvdFiles.readIni(AvdFiles.iniFile(home, "Test_1"))
        assertEquals("android-34", ini["target"])
        assertEquals(home.resolve("Test_1.avd").toAbsolutePath().toString(), ini["path"])

        val cfg = AvdFiles.avdDir(home, "Test_1").resolve("config.ini")
        Files.writeString(cfg, Files.readString(cfg) + "custom.key=kept\n")
        AvdFiles.write(home, profile.copy(ramMb = 2048), image)
        val updated = AvdFiles.readIni(cfg)
        assertEquals("2048M", updated["hw.ramSize"])
        assertEquals("kept", updated["custom.key"])
    }

    @Test
    fun `a device kept in a chosen folder has its pointer in the AVD folder and its data there`() {
        val home: Path = Files.createTempDirectory("droidhub-avd")
        val chosen = Files.createTempDirectory("droidhub-chosen").resolve("Test_1.avd")
        AvdFiles.write(home, profile, image, dir = chosen)
        val ini = AvdFiles.readIni(AvdFiles.iniFile(home, "Test_1"))
        assertEquals(chosen.toAbsolutePath().toString(), ini["path"])
        assertEquals(null, ini["path.rel"], "a relative path would point into the AVD folder")
        assertTrue(Files.exists(chosen.resolve("config.ini")))
        assertFalse(Files.exists(AvdFiles.avdDir(home, "Test_1")))
    }

    @Test
    fun `fix up removes lock directories left in copied device data`() {
        val home: Path = Files.createTempDirectory("droidhub-avd")
        val dir = AvdFiles.avdDir(home, "Test_1")
        Files.createDirectories(dir.resolve("hardware-qemu.ini.lock"))
        Files.writeString(dir.resolve("hardware-qemu.ini.lock").resolve("pid"), "123")
        Files.writeString(dir.resolve("multiinstance.lock"), "")
        AvdFiles.fixUpCopy(home, profile, image)
        assertFalse(Files.exists(dir.resolve("hardware-qemu.ini.lock")))
        assertFalse(Files.exists(dir.resolve("multiinstance.lock")))
        assertTrue(Files.exists(dir.resolve("config.ini")))
    }

    @Test
    fun `copy excludes lock files and snapshots`() {
        assertTrue(AvdFiles.isCopyExcluded(Path.of("snapshots", "default_boot", "ram.bin")))
        assertTrue(AvdFiles.isCopyExcluded(Path.of("hardware-qemu.ini.lock")))
        assertFalse(AvdFiles.isCopyExcluded(Path.of("userdata-qemu.img")))
    }
}

class NamingTest {
    @Test
    fun `safe identifier handles japanese and punctuation`() {
        assertEquals("Pixel_8", safeIdentifier("Pixel 8"))
        assertEquals("device", safeIdentifier("テスト"))
        assertEquals("device8a", safeIdentifier("8a"))
        assertTrue(safeIdentifier("x".repeat(200)).length <= 48)
    }
}

class DiagnosticsTest {
    @Test
    fun `recognises common failures with the matching log line as evidence`() {
        val d = Diagnostics.analyze(
            listOf("INFO boot", "PANIC: Avd's CPU Architecture 'arm64' is not supported by the QEMU2 emulator on x86_64 host."),
            1,
        )
        assertTrue(d.titleEn.contains("architecture"))
        assertTrue(d.evidence!!.contains("arm64"))
    }

    @Test
    fun `kvm and windows hypervisor get their own remedy`() {
        assertTrue(Diagnostics.analyze(listOf("Could not access KVM kernel module: Permission denied"), 1).remedyEn.contains("kvm group"))
        assertTrue(Diagnostics.analyze(listOf("WHPX: failed to initialize"), 1).remedyEn.contains("Hypervisor Platform"))
    }

    @Test
    fun `routine INFO lines are never taken as the cause`() {
        val lines = listOf(
            "INFO         | Vulkan 1.4 is not supported for the guest and won't be enabled",
            "INFO         | Warning: Software OpenGL failed. Falling back to system OpenGL. (:0, )",
            "WHPX on Windows 10.0.26300 detected.",
            "Windows Hypervisor Platform accelerator is operational",
        )
        val crash = Diagnostics.analyze(lines, 0xC0000005.toInt())
        assertEquals("The virtual machine crashed (0xC0000005)", crash.titleEn)
        assertEquals("Windows Hypervisor Platform accelerator is operational", crash.evidence)
    }

    @Test
    fun `a real graphics error outside INFO is still recognised`() {
        val d = Diagnostics.analyze(listOf("ERROR        | gfxstream failed to initialize the renderer"), 1)
        assertTrue(d.titleEn.contains("Graphics"))
    }

    @Test
    fun `unknown failure still returns next steps and the last line`() {
        val d = Diagnostics.analyze(listOf("something odd", ""), 3)
        assertTrue(d.titleEn.contains("3"))
        assertEquals("something odd", d.evidence)
    }
}
