package dev.droidhub.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MirrorAndApkTest {
    @Test
    fun `control messages have the layout scrcpy 5's server reads`() {
        val touch = ScrcpyProtocol.touch(ScrcpyProtocol.ACTION_DOWN, 100, 200, 1080, 2400)
        assertEquals(32, touch.size)
        val b = ByteBuffer.wrap(touch)
        assertEquals(2, b.get(0).toInt(), "type")
        assertEquals(0, b.get(1).toInt(), "action")
        assertEquals(-1L, b.getLong(2), "mouse pointer id")
        assertEquals(100, b.getInt(10)); assertEquals(200, b.getInt(14))
        assertEquals(1080, b.getShort(18).toInt() and 0xFFFF); assertEquals(2400, b.getShort(20).toInt() and 0xFFFF)
        assertEquals(0xFFFF, b.getShort(22).toInt() and 0xFFFF, "full pressure")
        assertEquals(1, b.getInt(28), "primary button held")

        assertContentEquals(byteArrayOf(0, 1, 0, 0, 0, 3, 0, 0, 0, 0, 0, 0, 0, 0), ScrcpyProtocol.keycode(ScrcpyProtocol.ACTION_UP, 3))
        val text = ScrcpyProtocol.text("あa")
        assertEquals(1, text[0].toInt())
        assertEquals(4, ByteBuffer.wrap(text).getInt(1), "UTF-8 length")
        assertEquals(21, ScrcpyProtocol.scroll(1, 2, 3, 4, 0f, 1f).size)
        assertContentEquals(byteArrayOf(4, 1), ScrcpyProtocol.backOrScreenOn(ScrcpyProtocol.ACTION_UP))
    }

    @Test
    fun `the video stream's session and media packets are told apart`() {
        val stream = ByteArrayOutputStream()
        stream.write(ByteBuffer.allocate(12).putInt(0x80000000.toInt()).putInt(720).putInt(1600).array())
        val flags = (1L shl 62) or 1234L
        stream.write(ByteBuffer.allocate(12).putLong(flags).putInt(3).array()); stream.write(byteArrayOf(9, 8, 7))
        stream.write(ByteBuffer.allocate(12).putLong((1L shl 61) or 5678L).putInt(1).array()); stream.write(byteArrayOf(1))
        val input = DataInputStream(ByteArrayInputStream(stream.toByteArray()))
        assertEquals(ScrcpyProtocol.Packet.Session(720, 1600), ScrcpyProtocol.readPacket(input))
        val config = assertIs<ScrcpyProtocol.Packet.Media>(ScrcpyProtocol.readPacket(input))
        assertTrue(config.config); assertEquals(1234L, config.pts); assertContentEquals(byteArrayOf(9, 8, 7), config.data)
        val key = assertIs<ScrcpyProtocol.Packet.Media>(ScrcpyProtocol.readPacket(input))
        assertTrue(key.keyFrame && !key.config); assertEquals(5678L, key.pts)
    }

    @Test
    fun `package paths are split at the last equals sign`() {
        val apks = parsePackageFiles("package:/data/app/~~a==/com.foo-b==/base.apk=com.foo\npackage:/system/app/X/X.apk=com.android.x\n")
        assertEquals(listOf(InstalledApk("com.android.x", "/system/app/X/X.apk"), InstalledApk("com.foo", "/data/app/~~a==/com.foo-b==/base.apk")), apks)
    }

    @Test
    fun `an entry is found and unpacked from the zip's directory alone`() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("AndroidManifest.xml")); z.write("manifest".repeat(50).toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("res/a.png").apply { method = ZipEntry.STORED; size = 3; compressedSize = 3; crc = java.util.zip.CRC32().apply { update(byteArrayOf(1, 2, 3)) }.value })
                z.write(byteArrayOf(1, 2, 3)); z.closeEntry()
            }
        }.toByteArray()
        val tail = zip.copyOfRange(maxOf(0, zip.size - 65_557), zip.size)
        val dir = assertNotNull(ApkResources.findCentralDirectory(tail))
        val entries = ApkResources.parseCentralDirectory(zip.copyOfRange(dir.offset.toInt(), (dir.offset + dir.size).toInt())).associateBy { it.name }
        fun read(name: String): ByteArray {
            val e = entries.getValue(name)
            val start = e.localHeaderOffset.toInt() + ApkResources.localDataStart(zip.copyOfRange(e.localHeaderOffset.toInt(), zip.size))
            return ApkResources.inflate(e, zip.copyOfRange(start, start + e.compressedSize.toInt()))
        }
        assertEquals("manifest".repeat(50), String(read("AndroidManifest.xml")))
        assertContentEquals(byteArrayOf(1, 2, 3), read("res/a.png"))
    }

    @Test
    fun `the largest picture is chosen over vectors and lower densities`() {
        fun v(density: Int, file: String) = ApkResources.ResourceValue(density, ApkResources.Value(ApkResources.TYPE_STRING, 0, file))
        val values = listOf(v(160, "res/mipmap-mdpi/ic.png"), v(640, "res/mipmap-xxxhdpi/ic.webp"), v(0xFFFE, "res/mipmap-anydpi-v26/ic.xml"), v(480, "res/mipmap-xxhdpi/ic.png"))
        assertEquals("res/mipmap-xxxhdpi/ic.webp", ApkResources.bestPicture(values))
        assertEquals("res/mipmap-anydpi-v26/ic.xml", ApkResources.bestXml(values))
    }

    /** The frame the server makes for [maxSize], rounded the way its Size.constrain does when it has no encoder limits. */
    private fun serverFrame(w: Int, h: Int, maxSize: Int): Pair<Int, Int> {
        val (sw, sh) = if (w > maxSize || h > maxSize) {
            if (w > h) maxSize to h * maxSize / w else w * maxSize / h to maxSize
        } else w to h
        return maxOf(sw / 16 * 16, 16) to maxOf(sh / 16 * 16, 16)
    }

    private fun macroblocks(frame: Pair<Int, Int>) = (frame.first / 16) * (frame.second / 16)

    @Test
    fun `the small settings stay within H264 Level 2 and use as much of it as they can`() {
        for ((w, h) in listOf(1080 to 2400, 1080 to 1920, 720 to 1280, 1920 to 1080, 1080 to 1080, 480 to 800, 2560 to 1600)) {
            val v = ScrcpyProtocol.level2(w, h)
            val frame = serverFrame(w, h, v.maxSize)
            assertTrue(macroblocks(frame) <= 396, "$w x $h → $frame is within a Level 2 frame")
            assertTrue(macroblocks(frame) * v.maxFps <= 11_880, "$w x $h → within Level 2's macroblocks a second")
            assertTrue(macroblocks(serverFrame(w, h, v.maxSize + 16)) > 396 || v.maxSize + 16 > maxOf(w, h), "$w x $h: the next size up would break the level")
            assertTrue(v.bitRate <= 2_000_000)
            assertEquals("frame-rate=30", v.codecOptions, "the declared frame rate is part of the level check")
            assertTrue(!v.downsizeOnError && v.reduced)
        }
        // A 1080 × 2400 screen: 208 × 480, 390 macroblocks. Encoded on Android 5.0.2 (emulator, OMX.google.h264.encoder).
        assertEquals(480, ScrcpyProtocol.level2(1080, 2400).maxSize)
        assertEquals(208 to 480, serverFrame(1080, 2400, 480))
        // Without the screen's size, a size that fits any shape.
        val unknown = ScrcpyProtocol.level2(null, null).maxSize
        for ((w, h) in listOf(1000 to 1000, 900 to 2100, 1080 to 1920)) assertTrue(macroblocks(serverFrame(w, h, unknown)) <= 396)
    }

    @Test
    fun `wm size gives the override when one is set`() {
        assertEquals(1080 to 2400, parseWmSize("Physical size: 1080x2400\n"))
        assertEquals(720 to 1600, parseWmSize("Physical size: 1080x2400\r\nOverride size: 720x1600\r\n"))
        assertEquals(null, parseWmSize("error: no devices"))
    }
}
