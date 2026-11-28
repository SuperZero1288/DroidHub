package dev.droidhub.model

/**
 * What an SDK system-image tag says about the image. Shared by the online catalog and by the scan of an
 * already-installed SDK, so an image is classified the same way whether or not the network is available.
 *
 * Only facts backed by the published tag, its display name or Google's documentation are reported. Anything else
 * stays [TriState.UNKNOWN], because a wrong "has Google services" would mislead someone choosing an image.
 */
object SdkTags {
    fun formFactor(tag: String): FormFactor = when {
        // Checked before "tablet" and "wear" because these are separate products with their own tags.
        tag.contains("xr") || tag.contains("glasses") -> FormFactor.XR
        tag.contains("tablet") -> FormFactor.TABLET
        tag.contains("-tv") -> FormFactor.TV
        tag.contains("wear") -> FormFactor.WEAR
        tag.contains("automotive") -> FormFactor.AUTOMOTIVE
        tag.contains("desktop") -> FormFactor.DESKTOP
        else -> FormFactor.PHONE
    }

    fun flavor(tag: String, display: String?): ImageFlavor {
        val shown = display.orEmpty()
        return when {
            tag.contains("atd") && tag.contains("google") -> ImageFlavor.ATD_GOOGLE
            tag.contains("atd") -> ImageFlavor.ATD_AOSP
            tag.contains("playstore") -> ImageFlavor.GOOGLE_PLAY
            tag.startsWith("aosp") -> ImageFlavor.AOSP
            tag == "default" -> ImageFlavor.AOSP
            tag.startsWith("google") -> ImageFlavor.GOOGLE_APIS
            // Tags such as android-automotive and android-desktop cover several products: the display name decides.
            shown.contains("Google APIs", ignoreCase = true) -> ImageFlavor.GOOGLE_APIS
            shown.contains("AOSP", ignoreCase = true) -> ImageFlavor.AOSP
            else -> ImageFlavor.PLATFORM
        }
    }

    fun hasGms(tag: String, display: String?): TriState {
        val shown = display.orEmpty()
        return when {
            // android-17;default;x86 is published with a "Google APIs" display name: the two facts conflict.
            tag == "default" && shown.contains("Google", ignoreCase = true) -> TriState.UNKNOWN
            tag.contains("playstore") || tag.startsWith("google") || tag == WEAR_SIGNED -> TriState.YES
            shown.contains("Google APIs", ignoreCase = true) || shown.contains("Google Play", ignoreCase = true) -> TriState.YES
            tag.startsWith("aosp") || tag == "default" -> TriState.NO
            shown.contains("AOSP", ignoreCase = true) -> TriState.NO
            else -> TriState.UNKNOWN
        }
    }

    fun hasPlayStore(tag: String, display: String?): TriState {
        val shown = display.orEmpty()
        return when {
            tag.contains("playstore") || tag == WEAR_SIGNED -> TriState.YES
            shown.contains("Play Store", ignoreCase = true) || shown.contains("Google Play", ignoreCase = true) -> TriState.YES
            // Google's phone and tablet families are documented precisely; the absence of "playstore" means no Store.
            tag.startsWith("aosp") || tag == "default" || tag.contains("atd") -> TriState.NO
            tag.startsWith("google_apis") -> TriState.NO
            shown.contains("AOSP", ignoreCase = true) -> TriState.NO
            shown.contains("Google APIs", ignoreCase = true) && formFactor(tag) == FormFactor.AUTOMOTIVE -> TriState.NO
            else -> TriState.UNKNOWN
        }
    }

    /**
     * API levels may carry a suffix in the metadata ("35x" for extension images), so only the leading digits count.
     * Returns null when the text doesn't start with a number (for example "CANARY").
     */
    fun apiLevelOf(text: String?): Int? = text?.trim()?.takeWhile(Char::isDigit)?.toIntOrNull()

    /** Google's Wear OS 6 setup guide lists Google Play services and the Play Store in this signed image. */
    private const val WEAR_SIGNED = "android-wear-signed"
}

/** The six catalogs the user chooses between. Each is a separate list, never the same images repeated. */
enum class DeviceCategory {
    PHONE, TABLET, TV, WEAR, CAR, PC;

    companion object {
        /**
         * Null means the image belongs to none of the six catalogs (XR headsets and AI glasses). Custom images the
         * user didn't classify boot through QEMU like the PC ports, so they appear there rather than as a phone.
         */
        fun of(image: SystemImage): DeviceCategory? = when (image.formFactor) {
            FormFactor.PHONE -> PHONE
            FormFactor.TABLET -> TABLET
            FormFactor.TV -> TV
            FormFactor.WEAR -> WEAR
            FormFactor.AUTOMOTIVE -> CAR
            FormFactor.DESKTOP, FormFactor.PC, FormFactor.OTHER -> PC
            FormFactor.XR -> null
        }
    }
}

/** Display, memory and storage suggested for a device type. The screen values follow Android Studio's profiles. */
data class DevicePreset(
    val cpuCores: Int,
    val ramMb: Int,
    val storageMb: Int,
    val widthPx: Int,
    val heightPx: Int,
    val dpi: Int,
    /** Hardware differences the device type needs, such as a round screen or a remote-control D-pad. */
    val hardware: DeviceHardware = DeviceHardware(),
)

object DevicePresets {
    fun forCategory(category: DeviceCategory, availableCores: Int = Runtime.getRuntime().availableProcessors()): DevicePreset {
        fun cores(wanted: Int) = wanted.coerceAtMost(availableCores.coerceAtLeast(1))
        return when (category) {
            DeviceCategory.PHONE -> DevicePreset(cores(4), 4096, 8192, 1080, 2400, 420)
            DeviceCategory.TABLET -> DevicePreset(cores(4), 4096, 16384, 2560, 1600, 320)
            DeviceCategory.TV -> DevicePreset(cores(4), 4096, 8192, 1920, 1080, 320, DeviceHardware.TV)
            DeviceCategory.WEAR -> DevicePreset(cores(2), 2048, 4096, 454, 454, 320, DeviceHardware.WEAR)
            DeviceCategory.CAR -> DevicePreset(cores(4), 4096, 8192, 1408, 792, 160, DeviceHardware.CAR)
            DeviceCategory.PC -> DevicePreset(cores(4), 4096, 16384, 1920, 1080, 160)
        }
    }

    /** Older images can't address much memory or use high densities, so suggestions follow the chosen image. */
    fun fitted(preset: DevicePreset, image: SystemImage?): DevicePreset {
        image ?: return preset
        val api = image.apiLevel ?: 99
        val memory = when {
            api < 21 -> 1024
            image.abi.bits == 32 -> 2048
            needsLessMemory(image) -> minOf(preset.ramMb, OLD_ANDROID_RAM_MB)
            else -> preset.ramMb
        }
        val screen = when {
            DeviceCategory.of(image) != DeviceCategory.PHONE -> preset
            api < 16 -> preset.copy(widthPx = 480, heightPx = 800, dpi = 240)
            api < 21 -> preset.copy(widthPx = 720, heightPx = 1280, dpi = 320)
            else -> preset
        }
        return screen.copy(ramMb = memory)
    }

    /**
     * The most memory [image] has been seen to boot with, when more than that has frozen it. Null when there's no such
     * finding. See "メモリーと起動の実測" in docs/VERIFICATION.md: a vCPU spins in the hypervisor and the guest stops
     * answering, on the Android Emulator with the x86_64 Google APIs images. Why it happens isn't known.
     */
    fun frozeAboveRamMb(image: SystemImage?): Int? =
        if (image != null && image.apiLevel in FROZE_WITH_4_GB && isEmulator64Bit(image)) LARGEST_RAM_THAT_BOOTED_MB else null

    /** API 22 booted with 4 GB, but it sits between versions that froze and nothing there needs that much. */
    private fun needsLessMemory(image: SystemImage) = image.apiLevel.let { it != null && it in 21..25 } && isEmulator64Bit(image)

    private fun isEmulator64Bit(image: SystemImage) = image.engine == EngineKind.GOOGLE_EMULATOR && image.abi.bits == 64

    const val OLD_ANDROID_RAM_MB = 2048
    private const val LARGEST_RAM_THAT_BOOTED_MB = 3072
    private val FROZE_WITH_4_GB = setOf(21, 23, 24, 25)
}
