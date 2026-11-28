package dev.droidhub.engine.emulator

import dev.droidhub.platform.HostBackends
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmulatorControlTest {
    @Test
    fun `a running emulator is found by its console port, and a finished one's leftover file is passed over`() {
        val dir = Files.createTempDirectory("avd-running")
        dir.resolve("pid_111.ini").writeText("port.serial=5554\nport.adb=5555\ngrpc.port=8554\ngrpc.token=abc=\n")
        dir.resolve("pid_222.ini").writeText("port.serial=5556\r\ngrpc.port=8556\r\ngrpc.token=def\r\n")
        dir.resolve("pid_333.ini").writeText("port.serial=5558\ngrpc.port=8558\n")
        val alive = setOf(111L, 333L)
        val found = EmulatorDiscovery.find(listOf(dir.resolve("missing"), dir), 5554) { it in alive }
        assertEquals(EmulatorEndpoint(8554, "abc=", 5554, 111), found, "a token may itself contain '='")
        assertNull(EmulatorDiscovery.find(listOf(dir), 5556) { it in alive }, "pid 222 has ended")
        assertEquals(EmulatorEndpoint(8558, null, 5558, 333), EmulatorDiscovery.find(listOf(dir), 5558) { it in alive })
        assertEquals(5554, EmulatorDiscovery.consolePort("emulator-5554"))
        assertNull(EmulatorDiscovery.consolePort("24281JEGR15064"))
    }

    @Test
    fun `messages are written and read in protobuf's wire format`() {
        // ImageFormat { format: RGBA8888, width: 540, height: 1200 }: varints, 540 needing two bytes.
        assertContentEquals(byteArrayOf(0x08, 0x01, 0x18, 0x9C.toByte(), 0x04, 0x20, 0xB0.toByte(), 0x09), Proto().varint(1, 1).varint(3, 540).varint(4, 1200).bytes())
        // A negative int32 is ten bytes, as protobuf writes it.
        assertEquals(11, Proto().varint(1, -1).bytes().size)
        val image = Proto()
            .message(1, Proto().varint(1, 1).message(2, Proto().varint(1, 1)).varint(3, 4).varint(4, 2))
            .lengthDelimitedForTest(4, ByteArray(32) { it.toByte() })
            .varint(5, 7)
            .bytes()
        val frame = EmulatorControl.parseImage(image)
        assertEquals(4, frame.width); assertEquals(2, frame.height); assertEquals(1, frame.rotation); assertEquals(7, frame.seq)
        assertEquals(32, frame.rgba.size)
        val rotation = Proto().varint(1, 1).message(3, Proto().packedFloats(1, floatArrayOf(0f, 0f, 90f))).bytes()
        val value = ProtoReader(rotation).fields().first { it.first == 3 }.second as ByteArray
        assertEquals(listOf(0f, 0f, 90f), ProtoReader(value).floats(1))
    }

    @Test
    fun `a point on a turned picture is given to the emulator upright`() {
        // 1080 × 2400 upright. Upright, the picture is the display.
        assertEquals(0 to 0, EmulatorControl.toDisplay(0f, 0f, 0, 1080, 2400))
        assertEquals(1079 to 2399, EmulatorControl.toDisplay(1f, 1f, 0, 1080, 2400))
        // A quarter turn left: the picture's top edge is the display's right edge, its left edge the display's top.
        assertEquals(1079 to 0, EmulatorControl.toDisplay(0f, 0f, 1, 1080, 2400))
        assertEquals(1079 to 2399, EmulatorControl.toDisplay(1f, 0f, 1, 1080, 2400))
        assertEquals(0 to 0, EmulatorControl.toDisplay(0f, 1f, 1, 1080, 2400))
        // Upside down, and a quarter turn right.
        assertEquals(1079 to 2399, EmulatorControl.toDisplay(0f, 0f, 2, 1080, 2400))
        assertEquals(0 to 2399, EmulatorControl.toDisplay(0f, 0f, 3, 1080, 2400))
        // Outside the picture is held to its edge.
        assertEquals(0 to 0, EmulatorControl.toDisplay(-0.5f, -1f, 0, 1080, 2400))
    }

    private fun Proto.lengthDelimitedForTest(field: Int, bytes: ByteArray): Proto = apply {
        // Written the way bytes fields are: the same path as string(), without the text conversion.
        val inner = javaClass.getDeclaredMethod("lengthDelimited", Int::class.java, ByteArray::class.java)
        inner.isAccessible = true
        inner.invoke(this, field, bytes)
    }

    /**
     * Live, against an emulator that's already running: -Ddroidhub.e2e.grpc=emulator-5560 names it. Only that emulator
     * is touched. It reads the screen, turns the device and back, and reports what came.
     */
    @Test
    fun `the screen and rotation of a running emulator, over its gRPC service`() {
        val serial = System.getProperty("droidhub.e2e.grpc")?.takeIf { it.isNotBlank() }
        assumeTrue(serial != null, "Live check")
        val port = requireNotNull(EmulatorDiscovery.consolePort(serial!!))
        val endpoint = assertNotNull(EmulatorDiscovery.find(HostBackends.current().emulatorDiscoveryDirs(), port), "the emulator's discovery file")
        println("[GRPC] endpoint port=${endpoint.grpcPort} token=${endpoint.token != null} pid=${endpoint.pid}")
        EmulatorControl(endpoint).use { control ->
            val size = control.displaySize()
            println("[GRPC] display=$size rotation=${control.rotation()}")
            val stream = control.screen(540, 1200)
            val started = System.currentTimeMillis()
            var frames = 0
            var first: EmulatorFrame? = null
            while (System.currentTimeMillis() - started < 3_000) {
                val f = stream.next(); frames++; if (first == null) first = f
            }
            println("[GRPC] first ${first!!.width}x${first.height} rot=${first.rotation} bytes=${first.rgba.size}; $frames frames in 3 s")
            assertEquals(first.width * first.height * 4, first.rgba.size)
            assertTrue(first.rgba.any { it != 0.toByte() }, "the picture isn't all black")
            // A click at (100, 200) upright, then the same with the device turned: getevent on the device shows where they land.
            fun click(label: String) {
                println("[GRPC] click $label at ${System.currentTimeMillis()}")
                control.mouse(100, 200, 1); Thread.sleep(150); control.mouse(100, 200, 0); Thread.sleep(1_500)
            }
            Thread.sleep(System.getProperty("droidhub.e2e.grpcWait")?.toLongOrNull() ?: 0L)
            click("upright")
            stream.close()
            control.setRotation(90f)
            Thread.sleep(3_000)
            val turnedStream = control.screen(1200, 1200)
            val turned = turnedStream.next()
            println("[GRPC] after rotation 90: ${turned.width}x${turned.height} rot=${turned.rotation} model=${control.rotation()}")
            click("turned 90")
            turnedStream.close()
            control.setRotation(0f)
            Thread.sleep(3_000)
            val back = control.screen(540, 1200).use { it.next() }
            println("[GRPC] after rotation 0: ${back.width}x${back.height} rot=${back.rotation}")
        }
    }
}
