package dev.droidhub.services

import dev.droidhub.model.Abi
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.DevicePresets
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OldAndroidMemoryTest {
    private fun image(api: Int?, abi: Abi = Abi.X86_64, engine: EngineKind = EngineKind.GOOGLE_EMULATOR) = SystemImage(
        id = "image", source = ImageSource.GOOGLE_EMULATOR, displayName = "Image", androidVersion = null, apiLevel = api, apiLabel = api?.toString(),
        abi = abi, flavor = ImageFlavor.GOOGLE_APIS, hasGms = TriState.YES, hasPlayStore = TriState.NO,
        engine = engine, format = ImageFormat.SDK_SYSTEM_IMAGE, baseStatus = ImageStatus.AVAILABLE,
    )

    private fun suggestedRam(image: SystemImage) = DevicePresets.fitted(DevicePresets.forCategory(DeviceCategory.PHONE), image).ramMb

    @Test
    fun `Android 5 to 7 are recommended the memory they were seen to boot with`() {
        (21..25).forEach { assertEquals(2048, suggestedRam(image(it)), "API $it") }
    }

    @Test
    fun `newer versions keep the usual recommendation`() {
        listOf(26, 28, 29, 30, 34, 37).forEach { assertEquals(4096, suggestedRam(image(it)), "API $it") }
        assertEquals(4096, suggestedRam(image(null)), "no published version")
    }

    @Test
    fun `a smaller device type's suggestion isn't raised`() {
        val wear = DevicePresets.forCategory(DeviceCategory.WEAR).copy(ramMb = 1024)
        assertEquals(1024, DevicePresets.fitted(wear, image(23)).ramMb)
    }

    @Test
    fun `the warning covers exactly the versions that froze`() {
        listOf(21, 23, 24, 25).forEach { assertEquals(3072, DevicePresets.frozeAboveRamMb(image(it)), "API $it") }
        listOf(22, 26, 28, 29, 30, 37).forEach { assertNull(DevicePresets.frozeAboveRamMb(image(it)), "API $it booted with 4 GB") }
        assertNull(DevicePresets.frozeAboveRamMb(null))
        assertNull(DevicePresets.frozeAboveRamMb(image(null)))
    }

    @Test
    fun `what was measured on the Android Emulator doesn't apply to another engine`() {
        val qemu = image(23, engine = EngineKind.QEMU)
        assertNull(DevicePresets.frozeAboveRamMb(qemu))
        assertEquals(4096, suggestedRam(qemu))
    }
}
