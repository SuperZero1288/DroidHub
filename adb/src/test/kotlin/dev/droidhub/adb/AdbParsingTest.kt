package dev.droidhub.adb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdbParsingTest {
    @Test
    fun `parses devices -l output including daemon noise and offline state`() {
        val out = """
            * daemon not running; starting now at tcp:5037
            * daemon started successfully
            List of devices attached
            emulator-5554          device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 device:emu64xa transport_id:1
            127.0.0.1:5555         offline transport_id:3

        """.trimIndent()
        val devices = AdbClient.parseDevices(out)
        assertEquals(2, devices.size)
        val emu = devices[0]
        assertEquals("emulator-5554", emu.serial)
        assertTrue(emu.isEmulator && emu.isOnline)
        assertEquals("sdk_gphone64_x86_64", emu.model)
        assertFalse(devices[1].isOnline)
    }

    @Test
    fun `phones over USB and Wi-Fi count as physical, emulators and QEMU devices on this PC don't`() {
        val out = """
            List of devices attached
            1A2B3C4D5E             device usb:1-1 product:bluejay model:Pixel_6a device:bluejay transport_id:4
            adb-1A2B3C4D5E-xYz._adb-tls-connect._tcp device product:bluejay model:Pixel_6a device:bluejay transport_id:5
            192.168.1.20:5555      unauthorized transport_id:6
            emulator-5554          device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 device:emu64xa transport_id:1
            127.0.0.1:5555         device transport_id:3
            localhost:5557         device transport_id:7
        """.trimIndent()
        val devices = AdbClient.parseDevices(out)
        assertEquals(listOf("1A2B3C4D5E", "adb-1A2B3C4D5E-xYz._adb-tls-connect._tcp", "192.168.1.20:5555"), devices.filter { it.isPhysical }.map { it.serial })
        assertEquals("Pixel 6a", devices[0].displayName)
        assertFalse(devices[0].isWireless)
        assertTrue(devices[1].isWireless && devices[2].isWireless)
        assertEquals("192.168.1.20:5555", devices[2].displayName, "no model before it's allowed")
    }

    @Test
    fun `parses the AVD name from the emulator console reply`() {
        assertEquals("fl_android6", AdbClient.parseAvdName("fl_android6\r\nOK\r\n"))
        assertNull(AdbClient.parseAvdName("OK\r\n"))
        assertNull(AdbClient.parseAvdName("KO: unknown command\r\n"))
        assertNull(AdbClient.parseAvdName(""))
    }

    @Test
    fun `validation blocks shell injection through package names and hosts`() {
        assertTrue(AdbValidation.isPackageName("com.example.app_1"))
        assertFalse(AdbValidation.isPackageName("com.example;rm -rf /"))
        assertFalse(AdbValidation.isPackageName("noDots"))
        assertTrue(AdbValidation.isHostPort("127.0.0.1:5555"))
        assertFalse(AdbValidation.isHostPort("1.1.1.1:5 && calc"))
        assertTrue(AdbValidation.isSnapshotName("before-update_1"))
        assertFalse(AdbValidation.isSnapshotName("a b"))
    }
}

class LogcatTest {
    @Test
    fun `parses threadtime lines`() {
        val e = assertNotNull(LogcatParser.parse("11-08 22:01:02.345  1234  5678 W ActivityManager: Slow operation: 1", 7))
        assertEquals(LogLevel.WARN, e.level)
        assertEquals("ActivityManager", e.tag)
        assertEquals("1234", e.pid)
        assertEquals("Slow operation: 1", e.message)
        assertEquals(7, e.sequence)
    }

    @Test
    fun `ignores non log lines`() {
        assertNull(LogcatParser.parse("--------- beginning of main", 1))
    }

    private fun entry(level: LogLevel, msg: String, pid: String = "1", tag: String = "T") =
        LogEntry(0, "", pid, "1", level, tag, msg, msg)

    @Test
    fun `filter combines level, keyword and process`() {
        val f = LogFilter(LogLevel.WARN, "crash", setOf("9"))
        assertTrue(f.matches(entry(LogLevel.ERROR, "App CRASH here", "9")))
        assertFalse(f.matches(entry(LogLevel.INFO, "crash", "9")), "level too low")
        assertFalse(f.matches(entry(LogLevel.ERROR, "crash", "8")), "other process")
        assertFalse(f.matches(entry(LogLevel.ERROR, "fine", "9")), "keyword missing")
        assertTrue(LogFilter(keyword = "tagname").matches(entry(LogLevel.INFO, "m", tag = "TagName")), "keyword matches the tag too")
    }

    @Test
    fun `buffer drops oldest beyond capacity`() {
        val b = LogBuffer(capacity = 2)
        b.add(entry(LogLevel.INFO, "a")); b.add(entry(LogLevel.INFO, "b")); b.add(entry(LogLevel.INFO, "c"))
        assertEquals(listOf("b", "c"), b.snapshot().map { it.message })
    }
}
