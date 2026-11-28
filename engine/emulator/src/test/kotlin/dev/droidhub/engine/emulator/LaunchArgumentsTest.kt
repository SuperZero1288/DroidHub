package dev.droidhub.engine.emulator

import dev.droidhub.adb.AdbClient
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.EngineKind
import dev.droidhub.platform.HostBackends
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LaunchArgumentsTest {
    private val dir = Files.createTempDirectory("droidhub-args")
    private fun engine(hide: Boolean) = GoogleEmulatorEngine(
        backend = HostBackends.current(), sdkRoot = { dir }, avdHome = { dir }, adb = AdbClient { null },
        logsDir = { dir }, scope = CoroutineScope(Dispatchers.Default), hideWindow = { hide },
    )
    private val profile = DeviceProfile(id = "d", name = "D", engine = EngineKind.GOOGLE_EMULATOR, imageId = "x", avdName = "D")

    @Test
    fun `shown inside the app, the emulator starts with its window hidden, and otherwise as before`() {
        assertTrue("-qt-hide-window" in engine(hide = true).buildArguments(Path("emulator"), profile, 5554))
        assertFalse("-qt-hide-window" in engine(hide = false).buildArguments(Path("emulator"), profile, 5554))
    }

    @Test
    fun `a window choice the user typed into the start options wins`() {
        val args = engine(hide = true).buildArguments(Path("emulator"), profile.copy(extraArgs = listOf("-no-window")), 5554)
        assertFalse("-qt-hide-window" in args)
        assertEquals(1, args.count { it == "-no-window" })
    }

    @Test
    fun `the emulator's own service is turned on, behind a token, unless the user set it up themselves`() {
        val args = engine(hide = true).buildArguments(Path("emulator"), profile, 5554, grpcPort = 8554)
        val at = args.indexOf("-grpc")
        assertEquals("8554", args[at + 1])
        assertTrue("-grpc-use-token" in args)
        val own = engine(hide = true).buildArguments(Path("emulator"), profile.copy(extraArgs = listOf("-grpc", "9000")), 5554, grpcPort = 8554)
        assertEquals(1, own.count { it == "-grpc" })
        assertFalse("-grpc-use-token" in own)
        assertFalse("-grpc" in engine(hide = true).buildArguments(Path("emulator"), profile, 5554))
    }
}
