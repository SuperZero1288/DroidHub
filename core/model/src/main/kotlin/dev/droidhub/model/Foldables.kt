package dev.droidhub.model

import kotlinx.serialization.Serializable

/** The shape of a phone: an ordinary slab, one that opens sideways like a book, or one that folds in half lengthwise. */
@Serializable
enum class DeviceShape { STANDARD, FOLD, FLIP }

/** Where a display sits on the panel, in pixels: the outer screen a foldable uses while it's closed. */
data class DisplayRegion(val x: Int, val y: Int, val width: Int, val height: Int)

/**
 * A hinge as the Android Emulator models it (`hw.sensor.hinge.*` in its hardware-properties.ini). [ranges] and
 * [defaults] are angles in degrees, [areas] is where the hinge crosses the screen ("x-y-width-height"), and the
 * postures (1 closed, 2 half open, 3 open, 4 flipped) each cover one band of [postureAngles].
 */
data class Hinge(
    val count: Int = 1,
    val type: Int,
    val subType: Int = 1,
    val ranges: String,
    val defaults: String,
    val areas: String,
    val postures: String,
    val postureAngles: String,
    /** The posture in which the outer display ([FoldableModel.folded]) is used. */
    val foldAtPosture: Int = 1,
)

/**
 * A foldable phone as Android Studio defines it. The values are copied from the device definitions in AOSP's sdklib
 * (`devices.xml` and `nexus.xml`, Apache License 2.0), the same ones Android Studio and `avdmanager` use; the keys
 * they turn into are the ones `avdmanager create avd -d <id>` writes (checked with SDK command-line tools on 2026-11-13).
 * There are no foldable system images: every one of these runs an ordinary phone image of [minApi] or later.
 */
data class FoldableModel(
    /** The definition's id, as `hw.device.name`. */
    val id: String,
    val name: String,
    val manufacturer: String,
    val shape: DeviceShape,
    /** The oldest API level the definition allows, as published: "34", "36.1". */
    val minApi: String,
    val widthPx: Int,
    val heightPx: Int,
    val dpi: Int,
    val folded: DisplayRegion?,
    val hinge: Hinge,
) {
    /** Whether [image] is new enough for this model. An image whose API level isn't known isn't offered. */
    fun supports(image: SystemImage): Boolean {
        val level = image.apiLevel ?: return false
        val (major, minor) = Foldables.apiParts(minApi)
        if (level != major) return level > major
        if (minor == 0) return true
        val label = image.apiLabel.orEmpty()
        val imageMinor = Regex("""^$major\.(\d+)""").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return imageMinor >= minor
    }
}

object Foldables {
    private val PHONE_HINGE = Hinge(type = 1, ranges = "0-180", defaults = "180", areas = "", postures = "1, 2, 3", postureAngles = "0-30, 30-150, 150-180")

    val all: List<FoldableModel> = listOf(
        FoldableModel(
            "pixel_fold", "Pixel Fold", "Google", DeviceShape.FOLD, "34", 2208, 1840, 420,
            DisplayRegion(0, 0, 1080, 2092), PHONE_HINGE.copy(areas = "1080-0-0-1840"),
        ),
        FoldableModel(
            "pixel_9_pro_fold", "Pixel 9 Pro Fold", "Google", DeviceShape.FOLD, "35", 2076, 2152, 390,
            DisplayRegion(0, 0, 1080, 2424), PHONE_HINGE.copy(areas = "1038-0-0-2152"),
        ),
        FoldableModel(
            "pixel_10_pro_fold", "Pixel 10 Pro Fold", "Google", DeviceShape.FOLD, "36.1", 2076, 2152, 390,
            DisplayRegion(0, 0, 1080, 2364), PHONE_HINGE.copy(areas = "1038-0-0-2152"),
        ),
        FoldableModel(
            "7.6in Foldable", "7.6\" Fold-in with outer display", "Generic", DeviceShape.FOLD, "34", 1768, 2208, 420,
            DisplayRegion(0, 0, 884, 2208), PHONE_HINGE.copy(areas = "884-0-1-2208"),
        ),
        FoldableModel(
            "8in Foldable", "8\" Fold-out", "Generic", DeviceShape.FOLD, "34", 2200, 2480, 420,
            DisplayRegion(0, 0, 1148, 2480),
            PHONE_HINGE.copy(ranges = "180-360", areas = "1148-0-1-2480", postures = "3, 4", postureAngles = "180-330, 330-360", foldAtPosture = 4),
        ),
        FoldableModel(
            "6.7in Foldable", "6.7\" Horizontal Fold-in", "Generic", DeviceShape.FLIP, "30", 1080, 2636, 480,
            null, PHONE_HINGE.copy(type = 0, areas = "0-1318-1080-1"),
        ),
    )

    fun of(shape: DeviceShape): List<FoldableModel> = all.filter { it.shape == shape }

    fun byId(id: String?): FoldableModel? = id?.let { wanted -> all.firstOrNull { it.id == wanted } }

    /** "36.1" → (36, 1); "34" → (34, 0). */
    fun apiParts(api: String): Pair<Int, Int> {
        val parts = api.split('.')
        return (parts[0].toIntOrNull() ?: 0) to (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    /**
     * The emulator's settings for [model], as `avdmanager` writes them for the same definition: the screen, the hinge
     * and its postures, and the outer display's region (unused regions are -1 and 0, as there).
     */
    fun avdConfig(model: FoldableModel): LinkedHashMap<String, String> {
        val h = model.hinge
        val config = linkedMapOf(
            "hw.device.name" to model.id,
            "hw.device.manufacturer" to model.manufacturer,
            "hw.lcd.width" to model.widthPx.toString(),
            "hw.lcd.height" to model.heightPx.toString(),
            "hw.lcd.density" to model.dpi.toString(),
            "hw.sensor.hinge" to "yes",
            "hw.sensor.hinge.count" to h.count.toString(),
            "hw.sensor.hinge.type" to h.type.toString(),
            "hw.sensor.hinge.sub_type" to h.subType.toString(),
            "hw.sensor.hinge.ranges" to h.ranges,
            "hw.sensor.hinge.defaults" to h.defaults,
            "hw.sensor.hinge.areas" to h.areas,
            "hw.sensor.posture_list" to h.postures,
            "hw.sensor.hinge_angles_posture_definitions" to h.postureAngles,
            "hw.sensor.hinge.fold_to_displayRegion.0.1_at_posture" to h.foldAtPosture.toString(),
            "hw.sensor.hinge.resizable.config" to "1",
        )
        val regions = listOf(model.folded, null, null)
        regions.forEachIndexed { i, region ->
            val n = i + 1
            config["hw.displayRegion.0.$n.xOffset"] = (region?.x ?: -1).toString()
            config["hw.displayRegion.0.$n.yOffset"] = (region?.y ?: -1).toString()
            config["hw.displayRegion.0.$n.width"] = (region?.width ?: 0).toString()
            config["hw.displayRegion.0.$n.height"] = (region?.height ?: 0).toString()
        }
        return config
    }
}
