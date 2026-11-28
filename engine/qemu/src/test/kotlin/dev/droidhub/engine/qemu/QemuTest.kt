package dev.droidhub.engine.qemu

import dev.droidhub.model.Abi
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.InstalledImage
import dev.droidhub.model.NetworkMode
import dev.droidhub.model.QemuDeviceConfig
import dev.droidhub.model.QemuGpu
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ImageInspectorTest {
    private val dir: Path = Files.createTempDirectory("droidhub-img")

    private fun file(name: String, size: Int = 0x9000, write: (ByteArray) -> Unit): Path {
        val bytes = ByteArray(size); write(bytes)
        return dir.resolve(name).also { Files.write(it, bytes) }
    }

    private fun ByteArray.put(offset: Int, value: ByteArray) = value.copyInto(this, offset)
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

    @Test
    fun `detects by content, not extension`() {
        assertEquals(ImageFormat.ISO, ImageInspector.detect(file("renamed.img") { it.put(0x8001, ascii("CD001")) }))
        assertEquals(ImageFormat.QCOW2, ImageInspector.detect(file("a.iso") { it.put(0, byteArrayOf(0x51, 0x46, 0x49, 0xFB.toByte())) }))
        assertEquals(ImageFormat.VHDX, ImageInspector.detect(file("b") { it.put(0, ascii("vhdxfile")) }))
        assertEquals(ImageFormat.VMDK, ImageInspector.detect(file("c") { it.put(0, ascii("KDMV")) }))
        assertEquals(ImageFormat.VDI, ImageInspector.detect(file("d") { it.put(0x40, byteArrayOf(0x7F, 0x10, 0xDA.toByte(), 0xBE.toByte())) }))
        assertEquals(ImageFormat.ANDROID_BOOT, ImageInspector.detect(file("e") { it.put(0, ascii("ANDROID!")) }))
        assertEquals(ImageFormat.ANDROID_SPARSE, ImageInspector.detect(file("f") { it.put(0, byteArrayOf(0x3A, 0xFF.toByte(), 0x26, 0xED.toByte())) }))
        assertEquals(ImageFormat.RAW, ImageInspector.detect(file("g") { it.put(510, byteArrayOf(0x55, 0xAA.toByte())) }))
        assertEquals(ImageFormat.UNKNOWN, ImageInspector.detect(file("h") {}))
        assertEquals(ImageFormat.VHD, ImageInspector.detect(file("i", size = 2048) { it.put(2048 - 512, ascii("conectix")) }))
    }

    @Test
    fun `tiny files don't crash detection`() {
        assertEquals(ImageFormat.UNKNOWN, ImageInspector.detect(file("tiny", size = 3) {}))
    }

    @Test
    fun `action per format`() {
        assertEquals(ImageAction.BOOT_DIRECTLY, ImageInspector.plan(ImageFormat.ISO).action)
        assertEquals(ImageAction.BOOT_DIRECTLY, ImageInspector.plan(ImageFormat.QCOW2).action)
        assertEquals(ImageAction.BOOT_DIRECTLY, ImageInspector.plan(ImageFormat.RAW).action)
        assertEquals(ImageAction.CONVERT_THEN_BOOT, ImageInspector.plan(ImageFormat.VHDX).action)
        assertEquals("vpc", ImageInspector.plan(ImageFormat.VHD).qemuFormat)
        assertEquals(ImageAction.NOT_BOOTABLE, ImageInspector.plan(ImageFormat.ANDROID_SPARSE).action)
        assertEquals(ImageAction.NOT_BOOTABLE, ImageInspector.plan(ImageFormat.UNKNOWN).action)
    }
}

class QemuArgsTest {
    private val profile = DeviceProfile(
        id = "0123456789", name = "t", engine = EngineKind.QEMU, imageId = "i",
        cpuCores = 4, ramMb = 4096, network = NetworkMode.FULL,
    )

    private fun plan(config: QemuDeviceConfig, profile: DeviceProfile = this.profile, firmware: String? = null, arm: Boolean = false) = QemuLaunchPlan(
        "qemu-system-x86_64", profile, config, listOf("-accel", "whpx,kernel-irqchip=off"), "max", 15555, 15556, firmware, arm,
    )

    @Test
    fun `iso device boots from cdrom with adb forwarded to loopback only`() {
        val args = QemuArgs.build(plan(QemuDeviceConfig(machine = "pc", isoPath = "D:\\a b\\x.iso", diskPath = "D:\\d.qcow2", bootFromIso = true)))
        assertTrue("user,id=net0,hostfwd=tcp:127.0.0.1:15555-:5555" in args, "adb must not listen on the LAN: $args")
        assertEquals("D:\\a b\\x.iso", args[args.indexOf("-cdrom") + 1], "spaces survive because no shell is involved")
        assertEquals("order=dc,menu=off", args[args.indexOf("-boot") + 1])
        assertEquals("4096", args[args.indexOf("-m") + 1])
        assertEquals("tcp:127.0.0.1:15556,server=on,wait=off", args[args.indexOf("-qmp") + 1])
    }

    @Test
    fun `after install boots from disk`() {
        val args = QemuArgs.build(plan(QemuDeviceConfig(isoPath = "x.iso", diskPath = "d.qcow2", bootFromIso = false)))
        assertEquals("order=cd,menu=off", args[args.indexOf("-boot") + 1])
    }

    @Test
    fun `commas in a path are escaped for QEMU option parsing`() {
        val args = QemuArgs.build(plan(QemuDeviceConfig(diskPath = "D:\\a,b.qcow2")))
        assertTrue(args.any { it.startsWith("file=D:\\a,,b.qcow2,format=qcow2") }, args.toString())
    }

    @Test
    fun `no network mode has no adb forward`() {
        val args = QemuArgs.build(plan(QemuDeviceConfig(), profile.copy(network = NetworkMode.NONE)))
        assertEquals("none", args[args.indexOf("-nic") + 1])
        assertFalse(args.any { it.contains("hostfwd") })
    }

    @Test
    fun `firmware and extra args are passed through`() {
        val args = QemuArgs.build(plan(QemuDeviceConfig(machine = "q35"), profile.copy(extraArgs = listOf("-rtc", "base=utc")), firmware = "/fw/OVMF.fd"))
        assertTrue("if=pflash,format=raw,readonly=on,file=/fw/OVMF.fd" in args)
        assertEquals(listOf("-rtc", "base=utc"), args.takeLast(2))
    }

    private fun installed(api: Int?, source: ImageSource, abi: Abi = Abi.X86_64) = InstalledImage(
        "i", source, "p", ImageFormat.ISO, 0,
        metadata = SystemImage(
            "i", source, "n", null, api, null, abi = abi, flavor = ImageFlavor.PC_PORT,
            hasGms = TriState.NO, hasPlayStore = TriState.NO, engine = EngineKind.QEMU, format = ImageFormat.ISO,
            baseStatus = ImageStatus.AVAILABLE,
        ),
    )

    @Test
    fun `profiles follow each distribution's requirements`() {
        val legacy = QemuProfiles.defaultsFor(installed(4, ImageSource.ANDROID_X86))
        assertEquals("pc", legacy.machine); assertEquals(QemuGpu.STD, legacy.gpu); assertEquals("ide", legacy.diskInterface)
        val modern = QemuProfiles.defaultsFor(installed(28, ImageSource.ANDROID_X86))
        assertEquals("q35", modern.machine); assertEquals("virtio", modern.diskInterface)
        val bliss = QemuProfiles.defaultsFor(installed(null, ImageSource.BLISS_OS))
        assertEquals("q35", bliss.machine)
        assertEquals("virt", QemuProfiles.defaultsFor(installed(30, ImageSource.CUSTOM, Abi.ARM64_V8A)).machine)
    }

    @Test
    fun `parses qemu-img snapshot table`() {
        val output = """
            Snapshot list:
            ID        TAG               VM SIZE                DATE     VM CLOCK     ICOUNT
            1         base                  0 B 2026-11-08 10:00:00 00:00:00.000          0
            2         after-setup           0 B 2026-11-08 11:00:00 00:00:00.000          0
        """.trimIndent()
        assertEquals(listOf("base", "after-setup"), QemuEngine.parseSnapshotList(output).map { it.name })
    }
}
