package dev.droidhub.platform

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmulatorProcessesTest {
    @Test
    fun `the AVD's name is read from a command line`() {
        assertEquals("Android_17", EmulatorProcesses.avdNameIn("""C:\sdk\qemu-system-x86_64.exe -avd Android_17 -port 5554 -gpu auto"""))
        assertEquals("My Phone", EmulatorProcesses.avdNameIn("""emulator.exe -port 5554 -avd "My Phone" -no-audio"""))
        assertNull(EmulatorProcesses.avdNameIn("""C:\qemu\qemu-system-x86_64.exe -m 2048 -hda disk.img"""), "plain QEMU has no AVD")
        assertNull(EmulatorProcesses.avdNameIn("""emulator.exe -not-avd thing"""))
    }

    @Test
    fun `only the emulator's own programs count`() {
        assertTrue(EmulatorProcesses.isEmulatorProgram("""C:\sdk\emulator\qemu\windows-x86_64\qemu-system-x86_64.exe"""))
        assertTrue(EmulatorProcesses.isEmulatorProgram("""C:\sdk\emulator\emulator.exe"""))
        assertTrue(EmulatorProcesses.isEmulatorProgram("/opt/sdk/emulator/emulator"))
        assertFalse(EmulatorProcesses.isEmulatorProgram("""C:\Games\retro\emulator.exe"""), "someone else's program with the same name")
        assertFalse(EmulatorProcesses.isEmulatorProgram("""C:\Windows\explorer.exe"""))
    }

    @Test
    fun `killing a process really ends it and what it started`() {
        // A JVM launched with no arguments it can finish on: the debugger wait keeps it alive until it's stopped.
        val launcher = ProcessHandle.current().info().command().get()
        val process = ProcessBuilder(launcher, "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0", "-version")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        assertTrue(process.isAlive)
        EmulatorProcesses.kill(process.pid())
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS), "it ended")
        assertFalse(EmulatorProcesses.isAlive(process.pid()))
    }

    @Test
    fun `a process that doesn't exist is simply not alive`() {
        assertFalse(EmulatorProcesses.isAlive(Long.MAX_VALUE))
        EmulatorProcesses.kill(Long.MAX_VALUE)
    }

    @Test
    fun `only an emulator known to be no listed device's is called unlisted`() {
        val mine = EmulatorProcess(1, "qemu-system-x86_64.exe", "Mine")
        val other = EmulatorProcess(2, "qemu-system-x86_64.exe", "Other")
        val unreadable = EmulatorProcess(3, "qemu-system-x86_64.exe", null)
        val processes = listOf(mine, other, unreadable)

        val whileMineRuns = EmulatorProcesses.unlisted(processes, setOf("Mine"), anyListedActive = true)
        assertEquals(listOf(other), whileMineRuns.named)
        assertEquals(emptyList(), whileMineRuns.unidentified, "it could be the device that's running")

        val nothingRunning = EmulatorProcesses.unlisted(processes, setOf("Mine"), anyListedActive = false)
        assertEquals(listOf(other), nothingRunning.named)
        assertEquals(listOf(unreadable), nothingRunning.unidentified)
    }

    @Test
    fun `WMI's answer is read line by line`() {
        val lines = WindowsCommandLines.parse("﻿12\tqemu -avd A\r\n34\t\r\nnot a process\r\n56\tqemu -avd \"B C\"\r\n")
        assertEquals(mapOf(12L to "qemu -avd A", 56L to "qemu -avd \"B C\""), lines, "the second has no readable command line")
    }

    /** With a fake backend, a real quoting bug here went unseen. So this runs the real command against a real process. */
    @Test
    fun `the real command reads a real process's command line`() = runBlocking<Unit> {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "Windows only")
        // No Android Emulator is published for Windows on ARM, so the app never asks there, and WMI on the hosted ARM
        // runners didn't answer within 30 s.
        assumeTrue(HostInfo.detect().arch == HostArch.X86_64, "x86_64 only")
        val query = WindowsCommandLines().query()
        assertTrue(
            query.isSuccess,
            "the query the app really uses runs, whether or not an emulator is running: exit ${query.exitCode}, timed out ${query.timedOut}, ${query.stderr.take(400)}",
        )

        val launcher = ProcessHandle.current().info().command().get()
        val program = launcher.substringAfterLast('\\')
        val process = ProcessBuilder(launcher, "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0", "Waiting", "-avd", "端末 1", "-port", "5554")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val commandLines = WindowsCommandLines("Name='$program'")
            val seen = commandLines.of(listOf(process.pid()))
            assertEquals("端末 1", seen[process.pid()]?.let(EmulatorProcesses::avdNameIn), "from: $seen")
            assertEquals(seen, commandLines.of(listOf(process.pid())), "asked again")
        } finally {
            process.destroyForcibly()
        }
    }
}
