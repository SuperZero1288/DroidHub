package dev.droidhub.app

import dev.droidhub.app.mirror.H264Decoder
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The installers carry a cut-down FFmpeg (see app/build.gradle.kts), and the tests run on that same cut-down copy. This
 * checks that what's left still loads and opens the H.264 decoder that mirroring uses.
 */
class DecoderLibrariesTest {
    @Test
    fun `the cut-down FFmpeg still loads and opens the H264 decoder`() {
        val arm = System.getProperty("os.arch").let { it == "aarch64" || it == "arm64" }
        // Windows on ARM has no FFmpeg build published, and mirroring says so there.
        assumeTrue(!(System.getProperty("os.name").startsWith("Windows") && arm), "No FFmpeg for Windows on ARM")
        // Loaded libraries stay locked until the test JVM ends, so they're unpacked under build/, not a temporary folder.
        val cache = Path("build/tmp/javacpp-check").createDirectories()
        val failure = H264Decoder.loadFailure(cache)
        assertTrue(
            failure == null,
            "FFmpeg's libraries load: " + generateSequence(failure) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" },
        )
        H264Decoder().close()
    }

    /** Every screen is drawn by Skia. When its native library doesn't load, this says why, which the UI tests can't. */
    @Test
    fun `Skia's native library loads`() {
        val failure = runCatching { org.jetbrains.skiko.Library.load() }.exceptionOrNull()
        assertTrue(
            failure == null,
            "Skia loads: " + generateSequence(failure) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" },
        )
    }
}
