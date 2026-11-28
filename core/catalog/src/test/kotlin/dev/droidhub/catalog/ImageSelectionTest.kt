package dev.droidhub.catalog

import dev.droidhub.model.Abi
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.EngineKind
import dev.droidhub.model.FormFactor
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.SdkTags
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostInfo
import dev.droidhub.platform.HostOs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val WIN = HostInfo(HostOs.WINDOWS, HostArch.X86_64)
private val MAC_ARM = HostInfo(HostOs.MACOS, HostArch.ARM64)

private fun sdk(
    tag: String,
    display: String? = null,
    abi: Abi = Abi.X86_64,
    api: String = "36",
    channel: ReleaseChannel = ReleaseChannel.STABLE,
) = SystemImage(
    id = "system-images;android-$api;$tag;${abi.id}",
    source = ImageSource.GOOGLE_EMULATOR,
    displayName = "$tag ${abi.id}",
    androidVersion = "16",
    apiLevel = SdkTags.apiLevelOf(api),
    apiLabel = api,
    channel = channel,
    abi = abi,
    flavor = SdkTags.flavor(tag, display),
    formFactor = SdkTags.formFactor(tag),
    hasGms = SdkTags.hasGms(tag, display),
    hasPlayStore = SdkTags.hasPlayStore(tag, display),
    engine = EngineKind.GOOGLE_EMULATOR,
    format = ImageFormat.SDK_SYSTEM_IMAGE,
    downloadUrl = "https://dl.google.com/$tag.zip",
    sdkTag = tag,
    sdkTagDisplay = display,
    pageSize16k = tag.contains("ps16k"),
    baseStatus = if (channel == ReleaseChannel.STABLE) ImageStatus.AVAILABLE else ImageStatus.EXPERIMENTAL,
)

private fun port(source: ImageSource, id: String, gms: TriState = TriState.NO, status: ImageStatus = ImageStatus.AVAILABLE, api: Int? = 28, download: String? = "https://example.org/a.iso") = SystemImage(
    id = id,
    source = source,
    displayName = id,
    androidVersion = api?.let { "9" },
    apiLevel = api,
    apiLabel = api?.toString(),
    abi = Abi.X86_64,
    flavor = ImageFlavor.PC_PORT,
    formFactor = FormFactor.PC,
    hasGms = gms,
    hasPlayStore = TriState.NO,
    engine = EngineKind.QEMU,
    format = ImageFormat.ISO,
    downloadUrl = download,
    baseStatus = status,
)

class SdkTagsTest {
    /** Every tag published in the SDK Repository on 2026-11-09, with the catalog it belongs to. */
    private val published = mapOf(
        "default" to DeviceCategory.PHONE,
        "google_apis" to DeviceCategory.PHONE,
        "google_apis_playstore" to DeviceCategory.PHONE,
        "google_apis_ps16k" to DeviceCategory.PHONE,
        "google_apis_playstore_ps16k" to DeviceCategory.PHONE,
        "aosp_atd" to DeviceCategory.PHONE,
        "google_atd" to DeviceCategory.PHONE,
        "google_apis_tablet" to DeviceCategory.TABLET,
        "aosp_tablet" to DeviceCategory.TABLET,
        "google_playstore_tablet" to DeviceCategory.TABLET,
        "google_apis_playstore_tablet" to DeviceCategory.TABLET,
        "android-tv" to DeviceCategory.TV,
        "google-tv" to DeviceCategory.TV,
        "google-tv-ps16k" to DeviceCategory.TV,
        "android-wear" to DeviceCategory.WEAR,
        "android-wear-signed" to DeviceCategory.WEAR,
        "android-wear-cn" to DeviceCategory.WEAR,
        "android-automotive" to DeviceCategory.CAR,
        "android-automotive-playstore" to DeviceCategory.CAR,
        "android-automotive-distant-display" to DeviceCategory.CAR,
        "android-automotive-distant-display-playstore" to DeviceCategory.CAR,
        "android-desktop" to DeviceCategory.PC,
    )

    @Test
    fun `every published tag lands in exactly the right catalog`() {
        published.forEach { (tag, category) -> assertEquals(category, DeviceCategory.of(sdk(tag)), tag) }
    }

    @Test
    fun `XR headsets and AI glasses belong to none of the six catalogs`() {
        listOf("google-xr", "android-xr-v3-playstore", "android-xr-preview-playstore", "ai-glasses").forEach { tag ->
            assertNull(DeviceCategory.of(sdk(tag)), tag)
        }
    }

    @Test
    fun `Google services come from the tag and its published display name, otherwise unknown`() {
        assertEquals(TriState.YES, SdkTags.hasGms("google_apis", "Google APIs"))
        assertEquals(TriState.NO, SdkTags.hasPlayStore("google_apis", "Google APIs"))
        assertEquals(TriState.NO, SdkTags.hasGms("default", null))
        assertEquals(TriState.NO, SdkTags.hasGms("aosp_tablet", "AOSP Tablet"))
        assertEquals(TriState.YES, SdkTags.hasPlayStore("android-automotive-playstore", "Automotive with Play Store"))
        assertEquals(TriState.YES, SdkTags.hasGms("android-automotive", "Automotive Google APIs"))
        assertEquals(TriState.NO, SdkTags.hasPlayStore("android-automotive", "Automotive Google APIs"))
        assertEquals(TriState.NO, SdkTags.hasGms("android-desktop", "Desktop AOSP"))
        assertEquals(TriState.YES, SdkTags.hasGms("android-desktop", "Google APIs Desktop (Preview)"))
        // Google's Wear OS 6 guide lists these in the signed image.
        assertEquals(TriState.YES, SdkTags.hasGms("android-wear-signed", "Wear OS 6.0"))
        assertEquals(TriState.YES, SdkTags.hasPlayStore("android-wear-signed", "Wear OS 6.0"))
        // No published fact either way: not guessed.
        assertEquals(TriState.UNKNOWN, SdkTags.hasGms("android-tv", "Android TV"))
        assertEquals(TriState.UNKNOWN, SdkTags.hasGms("android-wear", "Wear OS 5"))
        assertEquals(TriState.UNKNOWN, SdkTags.hasGms("android-desktop", "Desktop"))
        // android-17;default;x86 really is published with this contradictory display name.
        assertEquals(TriState.UNKNOWN, SdkTags.hasGms("default", "Google APIs"))
    }

    @Test
    fun `extension API levels keep their number`() {
        assertEquals(35, SdkTags.apiLevelOf("35x"))
        assertEquals(36, SdkTags.apiLevelOf("36.1"))
        assertEquals(34, SdkTags.apiLevelOf("34-ext9"))
        assertNull(SdkTags.apiLevelOf("CANARY"))
    }

    @Test
    fun `product images aren't labelled as plain AOSP`() {
        assertEquals(ImageKind.OTHER, sdk("android-tv", "Android TV").kind)
        assertEquals(ImageKind.OTHER, sdk("android-wear", "Wear OS 5").kind)
        assertEquals(ImageKind.GOOGLE_PLAY, sdk("android-automotive-playstore", "Automotive Google Play").kind)
        assertEquals(ImageKind.AOSP, sdk("aosp_tablet", "AOSP Tablet").kind)
    }
}

class ImageRecommenderTest {
    private val available: (SystemImage) -> ImageStatus = { it.baseStatus }

    private fun recommend(vararg images: SystemImage, host: HostInfo = WIN, status: (SystemImage) -> ImageStatus = available) =
        ImageRecommender.recommend(images.toList(), host, emulatorPublished = true, statusOf = status)

    @Test
    fun `picks Play for Google services and AOSP without, each with a reason`() {
        val r = recommend(sdk("google_apis", "Google APIs"), sdk("google_apis_playstore", "Google Play"), sdk("default"))
        assertEquals("google_apis_playstore", r.withGoogle?.image?.sdkTag)
        assertEquals("default", r.withoutGoogle?.image?.sdkTag)
        assertTrue(r.withGoogle!!.reasonJa.isNotBlank())
        assertTrue(r.withoutGoogle!!.reasonEn.isNotBlank())
    }

    @Test
    fun `Bliss OS and LineageOS are never recommended, even if nothing else exists`() {
        val r = recommend(
            port(ImageSource.BLISS_OS, "bliss:gapps", gms = TriState.YES),
            port(ImageSource.BLISS_OS, "bliss:foss"),
            port(ImageSource.LINEAGE_OS, "lineage:source"),
            port(ImageSource.LINEAGE_COMMUNITY, "lineage-community:x"),
            port(ImageSource.CUSTOM, "custom:x"),
        )
        assertNull(r.withGoogle)
        assertNull(r.withoutGoogle)
    }

    @Test
    fun `Android-x86 stands in only when Google has no image without its services`() {
        val x86 = port(ImageSource.ANDROID_X86, "android-x86:9")
        assertEquals(x86.id, recommend(x86, sdk("android-desktop", "Desktop")).withoutGoogle?.image?.id)
        assertEquals("default", recommend(x86, sdk("default")).withoutGoogle?.image?.sdkTag)
        assertNull(recommend(port(ImageSource.ANDROID_X86, "android-x86:6", status = ImageStatus.EXPERIMENTAL)).withoutGoogle)
    }

    @Test
    fun `images this PC can't run are never recommended`() {
        val arm = sdk("google_apis_playstore", "Google Play", abi = Abi.ARM64_V8A)
        assertNull(recommend(arm).withGoogle)
        assertEquals(arm.id, recommend(arm, host = MAC_ARM).withGoogle?.image?.id)
        assertNull(recommend(sdk("google_apis_playstore", "Google Play"), host = MAC_ARM).withGoogle, "x86_64 on Apple Silicon")
    }

    @Test
    fun `test-only and 16 KB page images aren't for beginners`() {
        val r = recommend(sdk("google_atd", "Google APIs ATD"), sdk("aosp_atd", "AOSP ATD"), sdk("google_apis_ps16k", "Google APIs"))
        assertNull(r.withGoogle)
        assertNull(r.withoutGoogle)
    }

    @Test
    fun `64-bit beats 32-bit on the same host`() {
        val r = recommend(sdk("default", abi = Abi.X86), sdk("default", abi = Abi.X86_64))
        assertEquals(Abi.X86_64, r.withoutGoogle?.image?.abi)
    }

    @Test
    fun `a stable image wins over a preview, and a preview alone is flagged`() {
        val stable = sdk("google_apis_playstore", "Google Play", api = "36")
        val preview = sdk("google_apis_playstore", "Google Play", api = "36.1", channel = ReleaseChannel.BETA)
        assertEquals(stable.id, recommend(preview, stable).withGoogle?.image?.id)
        assertEquals(false, recommend(preview, stable).withGoogle?.isPreview)
        assertEquals(true, recommend(preview).withGoogle?.isPreview)
    }

    @Test
    fun `an image confirmed to boot here wins`() {
        val apis = sdk("google_apis", "Google APIs")
        val play = sdk("google_apis_playstore", "Google Play")
        val r = recommend(apis, play) { if (it.id == apis.id) ImageStatus.TESTED else ImageStatus.AVAILABLE }
        assertEquals(apis.id, r.withGoogle?.image?.id)
    }

    @Test
    fun `no image with unknown services is presented as having or lacking them`() {
        val r = recommend(sdk("android-tv", "Android TV"))
        assertNull(r.withGoogle)
        assertNull(r.withoutGoogle)
    }

    @Test
    fun `TV without Google services has nothing to recommend, with Google has Google TV`() {
        val r = recommend(sdk("android-tv", "Android TV"), sdk("google-tv", "Google TV Google APIs"))
        assertEquals("google-tv", r.withGoogle?.image?.sdkTag)
        assertNull(r.withoutGoogle)
    }
}

class ImageFacetsTest {
    private val images = listOf(
        sdk("google_apis_playstore", "Google Play"),
        sdk("google_apis", "Google APIs", abi = Abi.X86),
        sdk("default"),
    )

    @Test
    fun `only values that exist are offered`() {
        val f = ImageFacetCalculator.of(images, ImageConditions())
        assertEquals(setOf(Abi.X86_64, Abi.X86), f.abi.map { it.value }.toSet())
        assertEquals(setOf(TriState.YES, TriState.NO), f.google.map { it.value }.toSet())
        assertEquals(listOf(ImageOrigin.GOOGLE), f.origin.map { it.value })
        assertFalse(f.kind.any { it.value == ImageKind.OTHER })
    }

    @Test
    fun `no enabled choice can ever lead to an empty result`() {
        fun assertAllLeadSomewhere(conditions: ImageConditions) {
            val f = ImageFacetCalculator.of(images, conditions)
            f.google.filter { it.enabled }.forEach { assertTrue(images.any(conditions.copy(google = it.value)::matches)) }
            f.kind.filter { it.enabled }.forEach { assertTrue(images.any(conditions.copy(kind = it.value)::matches)) }
            f.abi.filter { it.enabled }.forEach { assertTrue(images.any(conditions.copy(abi = it.value)::matches)) }
        }
        assertAllLeadSomewhere(ImageConditions())
        assertAllLeadSomewhere(ImageConditions(google = TriState.NO))
        assertAllLeadSomewhere(ImageConditions(abi = Abi.X86))
    }

    @Test
    fun `a combination that doesn't exist is disabled`() {
        // x86 exists only with Google APIs, so "no Google services" + x86 must not be selectable.
        val f = ImageFacetCalculator.of(images, ImageConditions(abi = Abi.X86))
        assertEquals(false, f.google.first { it.value == TriState.NO }.enabled)
        assertEquals(true, f.google.first { it.value == TriState.YES }.enabled)
    }

    @Test
    fun `conditions reset when the list no longer matches`() {
        assertEquals(ImageConditions(), ImageConditions(abi = Abi.ARM64_V8A).normalized(images))
        assertEquals(ImageConditions(abi = Abi.X86), ImageConditions(abi = Abi.X86).normalized(images))
    }

    @Test
    fun `community builds are separate from official sources`() {
        assertEquals(ImageOrigin.OTHER_OFFICIAL, port(ImageSource.ANDROID_X86, "a").origin)
        assertEquals(ImageOrigin.OTHER_OFFICIAL, port(ImageSource.BLISS_OS, "b").origin)
        assertEquals(ImageOrigin.THIRD_PARTY, port(ImageSource.LINEAGE_COMMUNITY, "c").origin)
        assertEquals(ImageOrigin.CUSTOM, port(ImageSource.CUSTOM, "d").origin)
    }
}

class CategoryCatalogTest {
    private val status: (SystemImage) -> ImageStatus = { it.baseStatus }
    private val all = listOf(
        sdk("google_apis_playstore", "Google Play"),
        sdk("default", api = "34"),
        sdk("google_apis_playstore_tablet", "Google APIs PlayStore Tablet"),
        sdk("android-tv", "Android TV", api = "34"),
        sdk("google-tv", "Google TV Google APIs"),
        sdk("android-wear-signed", "Wear OS 6.0"),
        sdk("android-automotive", "Automotive Google APIs", api = "35-ext15"),
        sdk("android-desktop", "Desktop", api = "34"),
        sdk("google-xr", "XR Google Play", api = "34"),
        port(ImageSource.ANDROID_X86, "android-x86:9"),
        port(ImageSource.BLISS_OS, "bliss:x", api = null),
    )

    @Test
    fun `no image appears in two catalogs, and each catalog holds only its own`() {
        val seen = DeviceCategory.entries.flatMap { CategoryCatalogs.imagesFor(it, all) }
        assertEquals(seen.size, seen.distinctBy { it.id }.size)
        assertTrue(CategoryCatalogs.imagesFor(DeviceCategory.WEAR, all).all { it.formFactor == FormFactor.WEAR })
        assertTrue(CategoryCatalogs.imagesFor(DeviceCategory.TV, all).all { it.formFactor == FormFactor.TV })
        assertTrue(CategoryCatalogs.imagesFor(DeviceCategory.PHONE, all).none { it.sdkTag == "android-tv" })
        assertFalse(seen.any { it.sdkTag == "google-xr" })
    }

    @Test
    fun `a type with no images reports none instead of borrowing others`() {
        val onlyPhones = listOf(sdk("default"))
        assertTrue(CategoryCatalogs.imagesFor(DeviceCategory.WEAR, onlyPhones).isEmpty())
        val built = CategoryCatalogs.build(DeviceCategory.WEAR, emptyList(), WIN, true, status)
        assertTrue(built.versions.isEmpty())
    }

    @Test
    fun `newest version with a recommendable image is marked, versions are newest first`() {
        val images = listOf(sdk("default", api = "36"), sdk("default", api = "34"), sdk("google_apis_ps16k", "Google APIs", api = "37"))
        val built = CategoryCatalogs.build(DeviceCategory.PHONE, images, WIN, true, status)
        assertEquals(listOf(37, 36, 34), built.versions.map { it.release?.apiLevel })
        assertEquals(36, built.versions.single { it.recommended }.release?.apiLevel)
    }

    @Test
    fun `builds without a published Android version are grouped, never guessed`() {
        val pc = CategoryCatalogs.imagesFor(DeviceCategory.PC, all)
        val built = CategoryCatalogs.build(DeviceCategory.PC, pc, WIN, true, status)
        val unversioned = built.versions.single { it.release == null }
        assertEquals(listOf("bliss:x"), unversioned.images.map { it.id })
    }

    @Test
    fun `each distributor without a published version has its own row and logo`() {
        val images = listOf(
            port(ImageSource.BLISS_OS, "bliss:a", api = null),
            port(ImageSource.BLISS_OS, "bliss:b", api = null),
            port(ImageSource.LINEAGE_OS, "lineage:source", api = null),
            port(ImageSource.LINEAGE_COMMUNITY, "lineage-community:x", api = null),
        )
        val rows = CategoryCatalogs.build(DeviceCategory.PC, images, WIN, true, status).versions
        assertEquals(listOf(ImageSource.BLISS_OS, ImageSource.LINEAGE_OS, ImageSource.LINEAGE_COMMUNITY), rows.map { it.source })
        assertEquals(3, rows.map { it.key }.distinct().size)
        assertEquals(listOf(OsFamily.BLISS_OS, OsFamily.LINEAGE_OS, OsFamily.LINEAGE_OS), rows.map { it.osFamily })
    }

    @Test
    fun `the logo follows the system in the row`() {
        fun family(image: SystemImage, category: DeviceCategory) =
            CategoryCatalogs.build(category, listOf(image), WIN, true, status).versions.single().osFamily
        assertEquals(OsFamily.ANDROID, family(sdk("default"), DeviceCategory.PHONE))
        assertEquals(OsFamily.ANDROID, family(sdk("google_apis_tablet", "Google APIs Tablet"), DeviceCategory.TABLET))
        assertEquals(OsFamily.ANDROID_TV, family(sdk("google-tv", "Google TV"), DeviceCategory.TV))
        assertEquals(OsFamily.WEAR_OS, family(sdk("android-wear", "Wear OS 5"), DeviceCategory.WEAR))
        assertEquals(OsFamily.AUTOMOTIVE, family(sdk("android-automotive", "Automotive"), DeviceCategory.CAR))
        assertEquals(OsFamily.ANDROID_DESKTOP, family(sdk("android-desktop", "Desktop"), DeviceCategory.PC))
        assertEquals(OsFamily.ANDROID_X86, family(port(ImageSource.ANDROID_X86, "android-x86:9"), DeviceCategory.PC))
    }

    @Test
    fun `filter options reflect only what this type has`() {
        val wear = CategoryCatalogs.filterOptions(DeviceCategory.WEAR, all)
        assertEquals(listOf(ImageOrigin.GOOGLE), wear.origins)
        assertEquals(listOf(36), wear.apiLevels)
        val pc = CategoryCatalogs.filterOptions(DeviceCategory.PC, all)
        assertTrue(ImageOrigin.OTHER_OFFICIAL in pc.origins)
        assertNotNull(pc.google.firstOrNull { it == TriState.UNKNOWN })
    }

    @Test
    fun `filters combine, and previews and unrunnable images are hidden by default`() {
        val images = listOf(
            sdk("default"),
            sdk("default", abi = Abi.ARM64_V8A),
            sdk("google_apis", "Google APIs", api = "37.2-beta3", channel = ReleaseChannel.BETA),
        )
        val shown = CategoryCatalogs.filter(images, CatalogFilters(), WIN, true, status)
        assertEquals(listOf(images[0].id), shown.map { it.id })
        val all = CategoryCatalogs.filter(images, CatalogFilters(includePreviews = true, runnableOnly = false), WIN, true, status)
        assertEquals(3, all.size)
        val installedOnly = CategoryCatalogs.filter(images, CatalogFilters(installed = true), WIN, true, status)
        assertTrue(installedOnly.isEmpty())
        val checked = CategoryCatalogs.filter(images, CatalogFilters(bootChecked = true), WIN, true) { ImageStatus.TESTED }
        assertEquals(1, checked.size)
    }
}
