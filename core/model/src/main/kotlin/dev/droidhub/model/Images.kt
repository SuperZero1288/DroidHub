package dev.droidhub.model

import kotlinx.serialization.Serializable

/** Lifecycle classification required for every image shown to the user. */
@Serializable
enum class ImageStatus {
    /** A concrete distributable exists and can be downloaded now. */
    AVAILABLE,

    /** Installed on this machine, but boot not yet confirmed here. */
    INSTALLED,

    /** Distributable exists but is a preview, frozen archive or third-party build. */
    EXPERIMENTAL,

    /** Only source code exists: the user has to build the image themselves. */
    SOURCE_ONLY,

    /** No distributable exists for this combination. */
    UNAVAILABLE,

    /** A boot was actually verified on this machine by DroidHub. */
    TESTED,
}

@Serializable
enum class EngineKind { GOOGLE_EMULATOR, QEMU }

/** Three-valued fact: an unknown is shown as unknown, never guessed. */
@Serializable
enum class TriState { YES, NO, UNKNOWN }

@Serializable
enum class ImageSource(val displayName: String, val homepage: String?) {
    GOOGLE_EMULATOR("Google Android Emulator", "https://developer.android.com/studio/run/emulator"),
    ANDROID_X86("Android-x86", "https://www.android-x86.org/"),
    BLISS_OS("Bliss OS", "https://blissos.org/"),
    LINEAGE_OS("LineageOS", "https://lineageos.org/"),
    LINEAGE_COMMUNITY("LineageOS QEMU (community)", "https://github.com/jqssun/android-lineage-qemu"),
    CUSTOM("Custom Image", null),
}

@Serializable
enum class ImageFormat(val label: String) {
    SDK_SYSTEM_IMAGE("SDK system image (ZIP)"),
    ISO("ISO"),
    QCOW2("QCOW2"),
    RAW("RAW / IMG"),
    VHD("VHD"),
    VHDX("VHDX"),
    VMDK("VMDK"),
    VDI("VDI"),
    ANDROID_SPARSE("Android sparse image"),
    ANDROID_BOOT("Android boot image"),
    ZIP_ARCHIVE("ZIP archive"),
    UNKNOWN("Unknown"),
}

/** Variant of the image. The Google three map 1:1 to what the SDK publishes. */
@Serializable
enum class ImageFlavor(val label: String) {
    AOSP("AOSP"),
    GOOGLE_APIS("Google APIs"),
    GOOGLE_PLAY("Google Play"),
    ATD_AOSP("ATD (AOSP)"),
    ATD_GOOGLE("ATD (Google APIs)"),
    /** A product image such as Android TV or Wear OS, whose metadata doesn't fit the three phone families. */
    PLATFORM("Platform image"),
    PC_PORT("PC port"),
    PC_PORT_GAPPS("PC port + GApps"),
    SOURCE_BUILD("Source build"),
    CUSTOM("Custom"),
}

@Serializable
enum class FormFactor(val label: String) {
    PHONE("Phone"), TABLET("Tablet"), TV("TV"), WEAR("Wear"), AUTOMOTIVE("Automotive"),
    DESKTOP("Desktop"), XR("XR"), PC("PC"), OTHER("Other")
}

@Serializable
enum class ReleaseChannel { STABLE, BETA, DEV, CANARY }

@Serializable
enum class Abi(val id: String, val bits: Int, val isArm: Boolean) {
    X86("x86", 32, false),
    X86_64("x86_64", 64, false),
    ARMEABI_V7A("armeabi-v7a", 32, true),
    ARM64_V8A("arm64-v8a", 64, true),
    MIPS("mips", 32, false),
    UNKNOWN("unknown", 0, false);

    companion object {
        fun fromId(id: String?): Abi = entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: UNKNOWN
    }
}

@Serializable
enum class ChecksumAlgo(val jcaName: String) { MD5("MD5"), SHA1("SHA-1"), SHA256("SHA-256"), SHA512("SHA-512") }

@Serializable
data class Checksum(val algo: ChecksumAlgo, val value: String)

/**
 * A concrete image offered by a distributor. Deliberately separate from [AndroidRelease]:
 * an Android version existing does not mean any image for it exists.
 */
@Serializable
data class SystemImage(
    val id: String,
    val source: ImageSource,
    val displayName: String,
    val androidVersion: String?,
    val apiLevel: Int?,
    /** Raw API string exactly as published, e.g. "36.1", "37.2-beta3", "CANARY". */
    val apiLabel: String?,
    val channel: ReleaseChannel = ReleaseChannel.STABLE,
    val buildNumber: String? = null,
    val abi: Abi,
    val flavor: ImageFlavor,
    val formFactor: FormFactor = FormFactor.PHONE,
    val hasGms: TriState,
    val hasPlayStore: TriState,
    val engine: EngineKind,
    val kernelInfo: String? = null,
    val format: ImageFormat,
    val originUrl: String? = null,
    val downloadUrl: String? = null,
    val checksum: Checksum? = null,
    val sizeBytes: Long? = null,
    val publishedAt: String? = null,
    val licenseId: String? = null,
    val licenseNote: String? = null,
    /** SDK package path such as `system-images;android-34;default;x86_64`. */
    val sdkPath: String? = null,
    val sdkTag: String? = null,
    val sdkTagDisplay: String? = null,
    val minEmulatorRevision: String? = null,
    val pageSize16k: Boolean = false,
    val baseStatus: ImageStatus,
    val note: String? = null,
)

/** SDK revisions compare number by number, so "37.1.11.0" is older than "37.2.11" and equal to "37.1.11". */
object Revisions {
    private val numbers = Regex("""^\d+(\.\d+)*""")

    /** Null when either isn't a revision at all, such as an unreadable version string. */
    fun isOlder(revision: String, than: String): Boolean? {
        val a = parts(revision) ?: return null
        val b = parts(than) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (difference != 0) return difference < 0
        }
        return false
    }

    private fun parts(revision: String): List<Long>? =
        numbers.find(revision.trim())?.value?.split('.')?.map { it.toLongOrNull() ?: return null }
}

/**
 * True when the image declares a minimum Android Emulator and [installed] is known to be older. Such a pair may crash
 * instead of reporting anything useful. An unknown version isn't treated as too old, because that would be a guess.
 */
fun SystemImage.needsNewerEmulatorThan(installed: String?): Boolean {
    val required = minEmulatorRevision ?: return false
    return Revisions.isOlder(installed ?: return false, required) == true
}

/** An image present on disk, whether downloaded, imported or found in an existing SDK. */
@Serializable
data class InstalledImage(
    val imageId: String,
    val source: ImageSource,
    val path: String,
    val format: ImageFormat,
    val installedAtMillis: Long,
    val sizeBytes: Long? = null,
    /** Metadata snapshot so that devices and lists keep working offline and if the upstream entry disappears. */
    val metadata: SystemImage,
    /** True when found outside DroidHub (e.g. an existing SDK); DroidHub must not delete those silently. */
    val external: Boolean = false,
)

/** Evidence for the TESTED status: only recorded after a real boot on this machine. */
@Serializable
data class BootVerification(
    val imageId: String,
    val success: Boolean,
    val engine: EngineKind,
    val hostLabel: String,
    val atMillis: Long,
    val detail: String,
)

object ImageStatusResolver {
    /**
     * Derives the display status from evidence. The precedence guards the "no false claims" rule:
     * TESTED needs a recorded successful boot; a boot failure leaves the image merely INSTALLED.
     */
    fun resolve(image: SystemImage, installed: Boolean, boots: List<BootVerification>): ImageStatus {
        val verified = boots.lastOrNull { it.imageId == image.id }?.success == true
        return when {
            installed && verified -> ImageStatus.TESTED
            installed -> ImageStatus.INSTALLED
            else -> image.baseStatus
        }
    }
}
