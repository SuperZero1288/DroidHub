package dev.droidhub.catalog

import dev.droidhub.model.Foldables
import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidRelease
import dev.droidhub.model.AndroidReleases
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.platform.HostInfo

/** The kind of image, in the terms the selection dialog uses. */
enum class ImageKind { AOSP, GOOGLE_APIS, GOOGLE_PLAY, OTHER }

/** Who publishes the image. Community builds are separated from official distributors, never merged with them. */
enum class ImageOrigin { GOOGLE, OTHER_OFFICIAL, THIRD_PARTY, CUSTOM }

val SystemImage.kind: ImageKind
    get() = when (flavor) {
        ImageFlavor.AOSP -> ImageKind.AOSP
        ImageFlavor.GOOGLE_APIS -> ImageKind.GOOGLE_APIS
        ImageFlavor.GOOGLE_PLAY -> ImageKind.GOOGLE_PLAY
        else -> ImageKind.OTHER
    }

val SystemImage.origin: ImageOrigin
    get() = when (source) {
        ImageSource.GOOGLE_EMULATOR -> ImageOrigin.GOOGLE
        ImageSource.ANDROID_X86, ImageSource.BLISS_OS, ImageSource.LINEAGE_OS -> ImageOrigin.OTHER_OFFICIAL
        ImageSource.LINEAGE_COMMUNITY -> ImageOrigin.THIRD_PARTY
        ImageSource.CUSTOM -> ImageOrigin.CUSTOM
    }

/** Conditions in the image selection dialog. A null field means "any". */
data class ImageConditions(
    val google: TriState? = null,
    val kind: ImageKind? = null,
    val abi: Abi? = null,
    val origin: ImageOrigin? = null,
) {
    fun matches(image: SystemImage): Boolean =
        (google == null || image.hasGms == google) &&
            (kind == null || image.kind == kind) &&
            (abi == null || image.abi == abi) &&
            (origin == null || image.origin == origin)

    /** Falls back to "any" when the list changed and these conditions no longer match anything. */
    fun normalized(images: List<SystemImage>): ImageConditions = if (images.any(::matches)) this else ImageConditions()
}

/** A selectable value and whether choosing it would still leave at least one image. */
data class FacetOption<T>(val value: T, val enabled: Boolean, val count: Int)

/** Only values that really exist are listed. Values that don't fit the other conditions are listed disabled. */
data class ImageFacets(
    val google: List<FacetOption<TriState>>,
    val kind: List<FacetOption<ImageKind>>,
    val abi: List<FacetOption<Abi>>,
    val origin: List<FacetOption<ImageOrigin>>,
)

object ImageFacetCalculator {
    fun of(images: List<SystemImage>, conditions: ImageConditions): ImageFacets = ImageFacets(
        google = facet(images, TriState.entries, { it.hasGms }) { conditions.copy(google = it) },
        kind = facet(images, ImageKind.entries, { it.kind }) { conditions.copy(kind = it) },
        abi = facet(images, Abi.entries, { it.abi }) { conditions.copy(abi = it) },
        origin = facet(images, ImageOrigin.entries, { it.origin }) { conditions.copy(origin = it) },
    )

    private fun <T> facet(
        images: List<SystemImage>,
        order: List<T>,
        valueOf: (SystemImage) -> T,
        withValue: (T) -> ImageConditions,
    ): List<FacetOption<T>> {
        val existing = images.map(valueOf).toSet()
        return order.filter { it in existing }.map { value ->
            val count = images.count(withValue(value)::matches)
            FacetOption(value, enabled = count > 0, count = count)
        }
    }
}

/** A recommendation always says why, in terms a beginner can act on. */
data class Recommendation(val image: SystemImage, val reasonJa: String, val reasonEn: String, val isPreview: Boolean)

data class Recommendations(val withGoogle: Recommendation?, val withoutGoogle: Recommendation?)

/**
 * Chooses the images shown at the top of the selection dialog.
 *
 * Criteria, in order: built for this device type, runs on this PC, official Google image, confirmed to boot or
 * officially supported, and suited to ordinary app development. Nothing is recommended when nothing qualifies:
 * an honest "none" is more useful to a beginner than a poor match.
 */
object ImageRecommender {
    /** Bliss OS and LineageOS stay available in the list but are never picked for beginners. */
    private val neverRecommended = setOf(ImageSource.BLISS_OS, ImageSource.LINEAGE_OS, ImageSource.LINEAGE_COMMUNITY, ImageSource.CUSTOM)

    fun recommend(
        images: List<SystemImage>,
        host: HostInfo,
        emulatorPublished: Boolean,
        statusOf: (SystemImage) -> ImageStatus,
    ): Recommendations {
        val candidates = images.filter { image ->
            image.source !in neverRecommended &&
                !image.pageSize16k &&
                image.flavor != ImageFlavor.ATD_AOSP &&
                image.flavor != ImageFlavor.ATD_GOOGLE &&
                !image.isSpecialized &&
                HostCompatibility.evaluate(image, host, emulatorPublished).level == CompatLevel.ACCELERATED &&
                (image.downloadUrl != null || statusOf(image).isOnThisPc)
        }
        return Recommendations(
            withGoogle = best(candidates.filter { it.source == ImageSource.GOOGLE_EMULATOR && it.hasGms == TriState.YES }, statusOf)?.let(::withGoogleReason),
            // Android-x86 is the official port for PCs, so it may stand in only when Google offers no such image.
            withoutGoogle = best(candidates.filter { it.hasGms == TriState.NO && it.source == ImageSource.GOOGLE_EMULATOR }, statusOf)?.let(::withoutGoogleReason)
                ?: best(candidates.filter { it.isRecommendablePort }, statusOf)?.let(::portReason),
        )
    }

    /** Variants made for one situation: remote displays, the China market, or a particular kernel or device. */
    private val SystemImage.isSpecialized: Boolean
        get() = sdkTag.orEmpty().let { it.contains("distant") || it.endsWith("-cn") }

    /** Current enough to expect working drivers, and not a build for one specific device or kernel. */
    private val SystemImage.isRecommendablePort: Boolean
        get() = source == ImageSource.ANDROID_X86 && hasGms == TriState.NO && baseStatus != ImageStatus.EXPERIMENTAL &&
            (apiLevel ?: 0) >= MIN_RECOMMENDED_PORT_API && kernelInfo == null && note == null

    private const val MIN_RECOMMENDED_PORT_API = 19

    private val ImageStatus.isOnThisPc get() = this == ImageStatus.INSTALLED || this == ImageStatus.TESTED

    private fun best(images: List<SystemImage>, statusOf: (SystemImage) -> ImageStatus): SystemImage? {
        // A preview is only chosen when the version has nothing else, and the card then says so.
        val pool = images.filter { it.channel == ReleaseChannel.STABLE }.ifEmpty { images }
        return pool.maxWithOrNull(
            compareBy<SystemImage> { statusOf(it) == ImageStatus.TESTED }
                .thenBy { statusOf(it).isOnThisPc }
                .thenBy { it.kind == ImageKind.GOOGLE_PLAY }
                .thenBy { it.abi.bits }
                .thenBy { it.apiLabel.orEmpty().length <= 2 } // Plain "34" before an extension build like "34-ext9".
                .thenBy { it.apiLabel.orEmpty() },
        )
    }

    private fun withGoogleReason(image: SystemImage): Recommendation {
        val preview = image.channel != ReleaseChannel.STABLE
        return when {
            image.kind == ImageKind.GOOGLE_PLAY || image.hasPlayStore == TriState.YES -> Recommendation(
                image,
                "Google Play ストアを利用できる公式イメージ",
                "An official image with the Google Play Store",
                preview,
            )
            else -> Recommendation(
                image,
                "Google Play services を使うアプリの動作確認におすすめ",
                "Good for testing apps that use Google Play services",
                preview,
            )
        }
    }

    private fun withoutGoogleReason(image: SystemImage) = Recommendation(
        image,
        "Google サービスを含まない軽量な AOSP 環境",
        "A lightweight AOSP environment without Google services",
        image.channel != ReleaseChannel.STABLE,
    )

    private fun portReason(image: SystemImage) = Recommendation(
        image,
        "Android-x86 公式の PC 向け移植版（QEMU で実行）",
        "The official Android-x86 port for PCs (runs in QEMU)",
        false,
    )
}

/** The operating system an image runs, which decides the logo beside it. */
enum class OsFamily { ANDROID, ANDROID_TV, WEAR_OS, AUTOMOTIVE, ANDROID_DESKTOP, ANDROID_X86, BLISS_OS, LINEAGE_OS, CUSTOM }

val SystemImage.osFamily: OsFamily
    get() = when (source) {
        ImageSource.ANDROID_X86 -> OsFamily.ANDROID_X86
        ImageSource.BLISS_OS -> OsFamily.BLISS_OS
        ImageSource.LINEAGE_OS, ImageSource.LINEAGE_COMMUNITY -> OsFamily.LINEAGE_OS
        ImageSource.CUSTOM -> OsFamily.CUSTOM
        ImageSource.GOOGLE_EMULATOR -> when (DeviceCategory.of(this)) {
            DeviceCategory.TV -> OsFamily.ANDROID_TV
            DeviceCategory.WEAR -> OsFamily.WEAR_OS
            DeviceCategory.CAR -> OsFamily.AUTOMOTIVE
            DeviceCategory.PC -> OsFamily.ANDROID_DESKTOP
            else -> OsFamily.ANDROID
        }
    }

/** One entry in a device-type catalog. */
data class VersionEntry(
    /** Null groups the images of one [source] whose Android version isn't published. */
    val release: AndroidRelease?,
    val images: List<SystemImage>,
    val recommended: Boolean,
    val source: ImageSource? = null,
) {
    val key: String get() = release?.let { "api-${it.apiLevel}" } ?: "unversioned-$source"

    /** Official Google images come first when a version offers several systems. */
    val osFamily: OsFamily get() = images.minOf { it.osFamily }
}

data class CategoryCatalog(
    val category: DeviceCategory,
    val versions: List<VersionEntry>,
    /** Releases with no image in this category, kept separate so they aren't presented as choices. */
    val withoutImages: List<AndroidRelease>,
)

/** Filters applied after a device type is chosen. A null field means "any". */
data class CatalogFilters(
    val query: String = "",
    val apiLevel: Int? = null,
    val origin: ImageOrigin? = null,
    val google: TriState? = null,
    val abi: Abi? = null,
    val installed: Boolean? = null,
    val bootChecked: Boolean? = null,
    val includePreviews: Boolean = false,
    val runnableOnly: Boolean = true,
    /** Only phone images some foldable definition can run on ([Foldables]). */
    val foldable: Boolean = false,
) {
    val isActive: Boolean
        get() = query.isNotBlank() || apiLevel != null || origin != null || google != null || abi != null || installed != null || bootChecked != null || foldable
}

/** Options the filter bar can offer in this category. Filters with fewer than two options aren't shown. */
data class CatalogFilterOptions(
    val apiLevels: List<Int>,
    val origins: List<ImageOrigin>,
    val google: List<TriState>,
    val abis: List<Abi>,
)

object CategoryCatalogs {
    /** The images of one device type. Nothing is copied between types: an image belongs to exactly one, or none. */
    fun imagesFor(category: DeviceCategory, all: List<SystemImage>): List<SystemImage> =
        all.filter { DeviceCategory.of(it) == category }

    fun filterOptions(category: DeviceCategory, all: List<SystemImage>): CatalogFilterOptions {
        val images = imagesFor(category, all)
        return CatalogFilterOptions(
            apiLevels = images.mapNotNull { it.apiLevel }.distinct().sortedDescending(),
            origins = ImageOrigin.entries.filter { o -> images.any { it.origin == o } },
            google = TriState.entries.filter { g -> images.any { it.hasGms == g } },
            abis = Abi.entries.filter { a -> images.any { it.abi == a } },
        )
    }

    fun filter(
        images: List<SystemImage>,
        filters: CatalogFilters,
        host: HostInfo,
        emulatorPublished: Boolean,
        statusOf: (SystemImage) -> ImageStatus,
    ): List<SystemImage> {
        val query = filters.query.trim()
        return images.filter { image ->
            val status = statusOf(image)
            val onThisPc = status == ImageStatus.INSTALLED || status == ImageStatus.TESTED
            (filters.includePreviews || image.channel == ReleaseChannel.STABLE) &&
                (!filters.foldable || Foldables.all.any { it.supports(image) }) &&
                (filters.apiLevel == null || image.apiLevel == filters.apiLevel) &&
                (filters.origin == null || image.origin == filters.origin) &&
                (filters.google == null || image.hasGms == filters.google) &&
                (filters.abi == null || image.abi == filters.abi) &&
                (filters.installed == null || onThisPc == filters.installed) &&
                (filters.bootChecked == null || (status == ImageStatus.TESTED) == filters.bootChecked) &&
                (!filters.runnableOnly || image.baseStatus == ImageStatus.SOURCE_ONLY ||
                    HostCompatibility.evaluate(image, host, emulatorPublished).level != CompatLevel.UNSUPPORTED) &&
                (query.isEmpty() || listOfNotNull(image.displayName, image.androidVersion, image.apiLabel, image.source.displayName, image.abi.id, image.flavor.label, image.sdkTagDisplay)
                    .any { it.contains(query, ignoreCase = true) })
        }
    }

    /** Groups [images] by Android release, newest first, and marks the version a beginner should start with. */
    fun build(
        category: DeviceCategory,
        images: List<SystemImage>,
        host: HostInfo,
        emulatorPublished: Boolean,
        statusOf: (SystemImage) -> ImageStatus,
    ): CategoryCatalog {
        val byApi = images.filter { it.apiLevel != null }.groupBy { it.apiLevel!! }
        val entries = byApi.keys.sortedDescending().map { api ->
            VersionEntry(AndroidReleases.forApi(api) ?: AndroidReleases.unknownFuture(api), byApi.getValue(api), recommended = false)
        }
        // The newest version that offers a stable image worth recommending.
        val best = entries.firstOrNull { entry ->
            val recs = ImageRecommender.recommend(entry.images.filter { it.channel == ReleaseChannel.STABLE }, host, emulatorPublished, statusOf)
            recs.withGoogle != null || recs.withoutGoogle != null
        }
        val versions = entries.map { if (it === best) it.copy(recommended = true) else it }
        // Different distributors are never merged: each one with no published Android version gets its own row.
        val unversioned = images.filter { it.apiLevel == null }.groupBy { it.source }.toSortedMap(compareBy { it.ordinal })
            .map { (source, list) -> VersionEntry(null, list, recommended = false, source = source) }
        val listed = byApi.keys
        return CategoryCatalog(
            category,
            versions + unversioned,
            AndroidReleases.all.filter { it.apiLevel !in listed }.reversed(),
        )
    }
}
