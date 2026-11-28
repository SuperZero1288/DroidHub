package dev.droidhub.services

import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidReleases
import dev.droidhub.engine.RunningState
import dev.droidhub.model.BootVerification
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ImageStatusResolver
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class OutsideRunsTest {
    private val outside = DeviceProfile(id = "a", name = "A", engine = EngineKind.GOOGLE_EMULATOR, imageId = "i", avdName = "fl_android6", external = true)
    private val own = DeviceProfile(id = "b", name = "B", engine = EngineKind.GOOGLE_EMULATOR, imageId = "i", avdName = "mine")

    @Test
    fun `an AVD running outside DroidHub is shown as running with its serial`() {
        val s = DeviceService.mergeOutsideRuns(emptyMap(), listOf(outside, own), mapOf("fl_android6" to "emulator-5556"), emptySet())
        assertEquals(DeviceRunState.RUNNING, s.getValue("a").state)
        assertEquals("emulator-5556", s.getValue("a").serial)
        assertEquals(setOf("a"), s.keys)
    }

    @Test
    fun `the entry clears when that emulator stops`() {
        val running = DeviceService.mergeOutsideRuns(emptyMap(), listOf(outside), mapOf("fl_android6" to "emulator-5556"), emptySet())
        assertEquals(emptyMap(), DeviceService.mergeOutsideRuns(running, listOf(outside), emptyMap(), emptySet()))
    }

    @Test
    fun `a device DroidHub started keeps its own state, including failures`() {
        val booting = RunningState(DeviceRunState.BOOTING, serial = "emulator-5554")
        val failed = RunningState(DeviceRunState.FAILED, message = "Exit code 1")
        val merged = DeviceService.mergeOutsideRuns(
            mapOf("b" to booting, "a" to failed), listOf(outside, own), mapOf("mine" to "emulator-5554"), setOf("b"),
        )
        assertEquals(booting, merged["b"])
        assertEquals(failed, merged["a"])
    }
}

class StatusResolverTest {
    private val image = SystemImage(
        id = "x", source = ImageSource.GOOGLE_EMULATOR, displayName = "x", androidVersion = "14", apiLevel = 34, apiLabel = "34",
        abi = Abi.X86_64, flavor = ImageFlavor.AOSP, hasGms = TriState.NO, hasPlayStore = TriState.NO,
        engine = EngineKind.GOOGLE_EMULATOR, format = ImageFormat.SDK_SYSTEM_IMAGE, baseStatus = ImageStatus.AVAILABLE,
    )

    private fun boot(ok: Boolean, id: String = "x") = BootVerification(id, ok, EngineKind.GOOGLE_EMULATOR, "host", 0, "")

    @Test
    fun `tested requires an installed image and a successful boot record`() {
        assertEquals(ImageStatus.AVAILABLE, ImageStatusResolver.resolve(image, false, emptyList()))
        assertEquals(ImageStatus.INSTALLED, ImageStatusResolver.resolve(image, true, emptyList()))
        assertEquals(ImageStatus.TESTED, ImageStatusResolver.resolve(image, true, listOf(boot(true))))
    }

    @Test
    fun `the latest result decides and other images' results don't count`() {
        assertEquals(ImageStatus.INSTALLED, ImageStatusResolver.resolve(image, true, listOf(boot(true), boot(false))))
        assertEquals(ImageStatus.INSTALLED, ImageStatusResolver.resolve(image, true, listOf(boot(true, "other"))))
    }

    @Test
    fun `an uninstalled tested image reverts to its base status`() {
        assertEquals(ImageStatus.AVAILABLE, ImageStatusResolver.resolve(image, false, listOf(boot(true))))
    }

    @Test
    fun `required platform range is covered from 1_6 to 17`() {
        assertEquals("Donut", assertNotNull(AndroidReleases.forApi(4)).codename)
        val groups = AndroidReleases.groups
        assertEquals("Android 1.6", groups.first())
        assertEquals("Android 17+", groups.last())
        assertEquals((4..37).toList(), AndroidReleases.all.map { it.apiLevel })
    }
}
