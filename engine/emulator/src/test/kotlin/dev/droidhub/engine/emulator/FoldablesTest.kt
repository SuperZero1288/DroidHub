package dev.droidhub.engine.emulator

import dev.droidhub.model.Abi
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceShape
import dev.droidhub.model.EngineKind
import dev.droidhub.model.Foldables
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ImageSource
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FoldablesTest {
    /**
     * What the SDK's own `avdmanager create avd -d <id>` wrote for these definitions (command-line tools, run on
     * 2026-11-13 against the API 37 Play image). DroidHub must write the same, or the hinge and screens won't line up.
     */
    private val written = mapOf(
        "7.6in Foldable" to "hw.device.name=7.6in Foldable;hw.displayRegion.0.1.height=2208;hw.displayRegion.0.1.width=884;hw.displayRegion.0.1.xOffset=0;hw.displayRegion.0.1.yOffset=0;hw.displayRegion.0.2.height=0;hw.displayRegion.0.2.width=0;hw.displayRegion.0.2.xOffset=-1;hw.displayRegion.0.2.yOffset=-1;hw.displayRegion.0.3.height=0;hw.displayRegion.0.3.width=0;hw.displayRegion.0.3.xOffset=-1;hw.displayRegion.0.3.yOffset=-1;hw.lcd.density=420;hw.lcd.height=2208;hw.lcd.width=1768;hw.sensor.hinge.areas=884-0-1-2208;hw.sensor.hinge.count=1;hw.sensor.hinge.defaults=180;hw.sensor.hinge.fold_to_displayRegion.0.1_at_posture=1;hw.sensor.hinge.ranges=0-180;hw.sensor.hinge.resizable.config=1;hw.sensor.hinge.sub_type=1;hw.sensor.hinge.type=1;hw.sensor.hinge=yes;hw.sensor.hinge_angles_posture_definitions=0-30, 30-150, 150-180;hw.sensor.posture_list=1, 2, 3",
        "8in Foldable" to "hw.device.name=8in Foldable;hw.displayRegion.0.1.height=2480;hw.displayRegion.0.1.width=1148;hw.displayRegion.0.1.xOffset=0;hw.displayRegion.0.1.yOffset=0;hw.displayRegion.0.2.height=0;hw.displayRegion.0.2.width=0;hw.displayRegion.0.2.xOffset=-1;hw.displayRegion.0.2.yOffset=-1;hw.displayRegion.0.3.height=0;hw.displayRegion.0.3.width=0;hw.displayRegion.0.3.xOffset=-1;hw.displayRegion.0.3.yOffset=-1;hw.lcd.density=420;hw.lcd.height=2480;hw.lcd.width=2200;hw.sensor.hinge.areas=1148-0-1-2480;hw.sensor.hinge.count=1;hw.sensor.hinge.defaults=180;hw.sensor.hinge.fold_to_displayRegion.0.1_at_posture=4;hw.sensor.hinge.ranges=180-360;hw.sensor.hinge.resizable.config=1;hw.sensor.hinge.sub_type=1;hw.sensor.hinge.type=1;hw.sensor.hinge=yes;hw.sensor.hinge_angles_posture_definitions=180-330, 330-360;hw.sensor.posture_list=3, 4",
        "6.7in Foldable" to "hw.device.name=6.7in Foldable;hw.displayRegion.0.1.height=0;hw.displayRegion.0.1.width=0;hw.displayRegion.0.1.xOffset=-1;hw.displayRegion.0.1.yOffset=-1;hw.displayRegion.0.2.height=0;hw.displayRegion.0.2.width=0;hw.displayRegion.0.2.xOffset=-1;hw.displayRegion.0.2.yOffset=-1;hw.displayRegion.0.3.height=0;hw.displayRegion.0.3.width=0;hw.displayRegion.0.3.xOffset=-1;hw.displayRegion.0.3.yOffset=-1;hw.lcd.density=480;hw.lcd.height=2636;hw.lcd.width=1080;hw.sensor.hinge.areas=0-1318-1080-1;hw.sensor.hinge.count=1;hw.sensor.hinge.defaults=180;hw.sensor.hinge.fold_to_displayRegion.0.1_at_posture=1;hw.sensor.hinge.ranges=0-180;hw.sensor.hinge.resizable.config=1;hw.sensor.hinge.sub_type=1;hw.sensor.hinge.type=0;hw.sensor.hinge=yes;hw.sensor.hinge_angles_posture_definitions=0-30, 30-150, 150-180;hw.sensor.posture_list=1, 2, 3",
    )

    @Test
    fun `a foldable's settings are the ones the SDK's own avdmanager writes`() {
        for ((id, expected) in written) {
            val ours = Foldables.avdConfig(requireNotNull(Foldables.byId(id)))
                .filterKeys { it != "hw.device.manufacturer" }
                .entries.map { "${it.key}=${it.value}" }.sorted()
            assertEquals(expected.split(';').sorted(), ours, id)
        }
    }

    private fun image(api: Int?, label: String?) = SystemImage(
        id = "img-$label", source = ImageSource.GOOGLE_EMULATOR, displayName = "x", androidVersion = null, apiLevel = api, apiLabel = label,
        abi = Abi.X86_64, flavor = ImageFlavor.GOOGLE_PLAY, hasGms = TriState.YES, hasPlayStore = TriState.YES, engine = EngineKind.GOOGLE_EMULATOR,
        sdkPath = "system-images;android-$label;google_apis_playstore;x86_64", format = ImageFormat.SDK_SYSTEM_IMAGE, baseStatus = ImageStatus.AVAILABLE,
    )

    @Test
    fun `each model is offered only on the Android versions its definition allows`() {
        val tenPro = requireNotNull(Foldables.byId("pixel_10_pro_fold"))
        assertFalse(tenPro.supports(image(36, "36")), "36.1 or later")
        assertTrue(tenPro.supports(image(36, "36.1")))
        assertTrue(tenPro.supports(image(37, "37.0")))
        assertTrue(tenPro.supports(image(37, "CANARY")))
        val nine = requireNotNull(Foldables.byId("pixel_9_pro_fold"))
        assertFalse(nine.supports(image(34, "34-ext12")))
        assertTrue(nine.supports(image(35, "35")))
        assertTrue(requireNotNull(Foldables.byId("6.7in Foldable")).supports(image(30, "30")))
        assertFalse(nine.supports(image(null, "CANARY")), "an unknown level isn't offered")
        assertEquals(listOf("6.7in Foldable"), Foldables.of(DeviceShape.FLIP).map { it.id })
        assertEquals(5, Foldables.of(DeviceShape.FOLD).size)
    }

    @Test
    fun `a foldable device's AVD takes its screen and hinge from the definition`() {
        val img = image(37, "37.0")
        val profile = DeviceProfile(id = "d", name = "Fold", engine = EngineKind.GOOGLE_EMULATOR, imageId = img.id, avdName = "Fold", widthPx = 1080, heightPx = 2400, dpi = 420, foldableId = "pixel_9_pro_fold")
        val c = AvdFiles.buildConfig(profile, img)
        assertEquals("2076", c["hw.lcd.width"]); assertEquals("2152", c["hw.lcd.height"]); assertEquals("390", c["hw.lcd.density"])
        assertEquals("yes", c["hw.sensor.hinge"]); assertEquals("1038-0-0-2152", c["hw.sensor.hinge.areas"])
        assertEquals("1080", c["hw.displayRegion.0.1.width"]); assertEquals("2424", c["hw.displayRegion.0.1.height"])
        assertEquals("2076x2152", c["skin.name"])
        assertEquals(DeviceShape.FOLD, profile.shape)
        val plain = AvdFiles.buildConfig(profile.copy(foldableId = null), img)
        assertEquals(null, plain["hw.sensor.hinge"]); assertEquals("1080", plain["hw.lcd.width"])
    }
}
