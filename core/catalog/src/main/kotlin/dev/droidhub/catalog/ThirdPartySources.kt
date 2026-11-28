package dev.droidhub.catalog

import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidReleases
import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import dev.droidhub.model.EngineKind
import dev.droidhub.model.FormFactor
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.w3c.dom.Element

/** One file entry from a SourceForge project RSS feed. */
data class SfFile(val path: String, val downloadUrl: String, val pubDate: String?, val md5: String?, val sizeBytes: Long?) {
    val name: String get() = path.substringAfterLast('/')
}

object SourceForgeFeed {
    fun parse(xml: String): List<SfFile> {
        val root = parseXml(xml).documentElement
        val items = root.getElementsByTagName("item")
        return (0 until items.length).mapNotNull { idx ->
            val item = items.item(idx) as? Element ?: return@mapNotNull null
            val title = item.text("title") ?: return@mapNotNull null
            val media = item.getElementsByTagName("media:content").item(0) as? Element
            val hash = item.getElementsByTagName("media:hash").item(0) as? Element
            SfFile(
                path = title,
                downloadUrl = item.text("link") ?: return@mapNotNull null,
                pubDate = item.text("pubDate"),
                md5 = hash?.takeIf { it.getAttribute("algo") == "md5" }?.textContent?.trim(),
                sizeBytes = media?.getAttribute("filesize")?.toLongOrNull(),
            )
        }
    }
}

/** Android-x86: a PC port, not the Google Emulator environment. */
object AndroidX86Source {
    const val FEED = "https://sourceforge.net/projects/android-x86/rss?path=/"

    /** The release folders that exist on SourceForge. 2.3, 3.x, 4.0 and 6.0 have no release ISO here. */
    val folders = listOf(
        "Release 9.0", "Release 8.1", "Release 7.1", "Release 5.1", "Release 4.4",
        "Release 2.2", "Release 1.6-r2", "Release 1.6", "Testing",
    )

    private val nameRegex = Regex("""^android-x86(_64)?-(\d+\.\d+)(?:[-_](.+))?\.iso$""", RegexOption.IGNORE_CASE)
    private val apiByVersion = mapOf(
        "1.6" to 4, "2.2" to 8, "4.0" to 14, "4.4" to 19, "5.1" to 22,
        "6.0" to 23, "7.1" to 25, "8.1" to 27, "9.0" to 28,
    )

    fun feedUrl(folder: String) = FEED + folder.replace(" ", "%20")

    fun toImages(files: List<SfFile>, folder: String): List<SystemImage> {
        val mapped = files.mapNotNull { f ->
            val m = nameRegex.matchEntire(f.name) ?: return@mapNotNull null
            val version = m.groupValues[2]
            val api = apiByVersion[version]
            val suffix = m.groupValues[3].ifBlank { null }
            val kernel = suffix?.split('-')?.firstOrNull { it.matches(Regex("k\\d+", RegexOption.IGNORE_CASE)) }
            val testing = folder == "Testing" || suffix?.contains("rc", ignoreCase = true) == true
            val deviceTag = suffix?.split('-')?.filter { p ->
                !p.matches(Regex("""r\d+|rc\d*|k\d+|\d{6,}""", RegexOption.IGNORE_CASE))
            }?.joinToString("-")?.ifBlank { null }
            SystemImage(
                id = "android-x86:${f.name}",
                source = ImageSource.ANDROID_X86,
                displayName = "Android-x86 ${f.name.removePrefix("android-").removeSuffix(".iso")}",
                androidVersion = AndroidReleases.versionForApi(api) ?: version,
                apiLevel = api,
                apiLabel = api?.toString(),
                buildNumber = suffix,
                abi = if (m.groupValues[1].isNotEmpty()) Abi.X86_64 else Abi.X86,
                flavor = ImageFlavor.PC_PORT,
                formFactor = FormFactor.PC,
                hasGms = TriState.NO,
                hasPlayStore = TriState.NO,
                engine = EngineKind.QEMU,
                kernelInfo = kernel?.let { "Kernel variant $it" },
                format = ImageFormat.ISO,
                originUrl = ImageSource.ANDROID_X86.homepage,
                downloadUrl = f.downloadUrl,
                checksum = f.md5?.let { Checksum(ChecksumAlgo.MD5, it) },
                sizeBytes = f.sizeBytes,
                publishedAt = f.pubDate,
                licenseId = "Apache-2.0 / GPL-2.0",
                baseStatus = if (testing) ImageStatus.EXPERIMENTAL else ImageStatus.AVAILABLE,
                note = deviceTag?.let { "Device build: $it" },
            )
        }
        // The folders also contain older revisions: keep the newest per version / ABI / kernel / device variant.
        return mapped
            .groupBy { listOf(it.androidVersion, it.abi, it.kernelInfo, it.note, it.baseStatus) }
            .map { (_, list) -> list.maxBy { rfc822ToSortKey(it.publishedAt) } }
    }
}

/**
 * Bliss OS. Official site status (Aug 2026): "Public images are paused"; the SourceForge builds are frozen
 * archives without official support, so they are always EXPERIMENTAL here.
 */
object BlissOsSource {
    val folders = listOf("Official/BlissOS16", "Official/BlissOSZenith", "Official/BlissOS15", "Official/BlissOS14")
    const val FEED = "https://sourceforge.net/projects/blissos-x86/rss?path=/"

    private val nameRegex = Regex(
        """^Bliss(?:-(Surface|Go|Zenith))?-v([\d.]+)-x86_64-OFFICIAL-(foss|gapps|opengapps|vanilla)-(\d{8})\.iso$""",
        RegexOption.IGNORE_CASE,
    )

    fun feedUrl(folder: String) = FEED + folder

    fun toImages(files: List<SfFile>): List<SystemImage> {
        val mapped = files.mapNotNull { f ->
            val m = nameRegex.matchEntire(f.name) ?: return@mapNotNull null
            val edition = m.groupValues[1].ifBlank { "Generic" }
            val version = m.groupValues[2]
            val variant = m.groupValues[3].lowercase()
            val gapps = variant.contains("gapps")
            val major = version.substringBefore('.').toIntOrNull()
            SystemImage(
                id = "bliss:${f.name}",
                source = ImageSource.BLISS_OS,
                displayName = "Bliss OS $version $edition (${variant.uppercase()})",
                // The Android base isn't stated in the published metadata, so it stays unknown rather than guessed.
                androidVersion = null,
                apiLevel = null,
                apiLabel = null,
                buildNumber = m.groupValues[4],
                abi = Abi.X86_64,
                flavor = if (gapps) ImageFlavor.PC_PORT_GAPPS else ImageFlavor.PC_PORT,
                formFactor = FormFactor.PC,
                hasGms = if (gapps) TriState.YES else TriState.NO,
                hasPlayStore = if (gapps) TriState.UNKNOWN else TriState.NO,
                engine = EngineKind.QEMU,
                format = ImageFormat.ISO,
                originUrl = ImageSource.BLISS_OS.homepage,
                downloadUrl = f.downloadUrl,
                checksum = f.md5?.let { Checksum(ChecksumAlgo.MD5, it) },
                sizeBytes = f.sizeBytes,
                publishedAt = f.pubDate,
                licenseId = "GPL-3.0 / commercial",
                licenseNote = if (gapps) "Gapps builds: personal use only per blissos.org/licensing" else
                    "FOSS builds still include some proprietary firmware; see blissos.org/licensing",
                baseStatus = ImageStatus.EXPERIMENTAL,
                note = buildString {
                    append("Frozen archive: public images are paused and no official support is offered.")
                    if (major == 14) append(" The Bliss QEMU guide reports Bliss 14 currently does not work in QEMU.")
                },
            )
        }
        return mapped
            .groupBy { it.displayName }
            .map { (_, list) -> list.maxBy { it.buildNumber.orEmpty() } }
    }
}

/**
 * LineageOS has no official prebuilt images for QEMU/AVD. The LineageOS wiki documents building
 * `virtio_x86_64` / `sdk_phone` targets from source, so the official entry is SOURCE_ONLY.
 */
object LineageSource {
    private const val WIKI = "https://wiki.lineageos.org/libvirt-qemu"
    private const val COMMUNITY_API = "https://api.github.com/repos/jqssun/android-lineage-qemu/releases?per_page=1"

    val officialEntries: List<SystemImage> = listOf(Abi.X86_64, Abi.ARM64_V8A).map { abi ->
        SystemImage(
            id = "lineage:source:${abi.id}",
            source = ImageSource.LINEAGE_OS,
            displayName = "LineageOS (build from source, ${abi.id})",
            androidVersion = null,
            apiLevel = null,
            apiLabel = null,
            abi = abi,
            flavor = ImageFlavor.SOURCE_BUILD,
            formFactor = FormFactor.PC,
            hasGms = TriState.NO,
            hasPlayStore = TriState.NO,
            engine = EngineKind.QEMU,
            format = ImageFormat.UNKNOWN,
            originUrl = WIKI,
            licenseId = "Apache-2.0 / GPL-2.0",
            baseStatus = ImageStatus.SOURCE_ONLY,
            note = "No official prebuilt image for virtual machines. Follow the wiki to build it, then add it as a Custom Image.",
        )
    }

    val communityApiUrl: String get() = COMMUNITY_API

    /**
     * Parses a third-party release. These are unofficial multi-disk UTM bundles that need manual setup,
     * so they link to the project instead of offering a one-click install.
     */
    fun communityEntries(json: String): List<SystemImage> {
        val releases = Json.parseToJsonElement(json).jsonArray
        val latest = releases.firstOrNull()?.jsonObject ?: return emptyList()
        val tag = latest["tag_name"]?.jsonPrimitive?.content
        val assets = latest["assets"]?.jsonArray.orEmpty()
        return assets.mapNotNull { a ->
            val o = a.jsonObject
            val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            if (!name.startsWith("UTM-VM-lineage-") || !name.endsWith(".zip")) return@mapNotNull null
            val abi = when {
                name.contains("x86_64") -> Abi.X86_64
                name.contains("arm64") -> Abi.ARM64_V8A
                else -> return@mapNotNull null
            }
            val version = Regex("""lineage-([\d.]+)-""").find(name)?.groupValues?.get(1)
            SystemImage(
                id = "lineage-community:$name",
                source = ImageSource.LINEAGE_COMMUNITY,
                displayName = "LineageOS $version QEMU/UTM (${abi.id})",
                androidVersion = null,
                apiLevel = null,
                apiLabel = null,
                buildNumber = tag,
                abi = abi,
                flavor = ImageFlavor.PC_PORT,
                formFactor = FormFactor.PC,
                hasGms = TriState.NO,
                hasPlayStore = TriState.NO,
                engine = EngineKind.QEMU,
                format = ImageFormat.ZIP_ARCHIVE,
                originUrl = ImageSource.LINEAGE_COMMUNITY.homepage,
                downloadUrl = null,
                sizeBytes = o["size"]?.jsonPrimitive?.long,
                publishedAt = latest["published_at"]?.jsonPrimitive?.content,
                licenseId = "GPL-3.0 (third-party build)",
                baseStatus = ImageStatus.EXPERIMENTAL,
                note = "Unofficial build by a third party. Multi-disk bundle: download it from the project page and import vda.qcow2 as a Custom Image.",
            )
        }
    }
}

internal fun rfc822ToSortKey(value: String?): Long {
    if (value == null) return 0
    return runCatching {
        // Feed format: "Fri, 25 Mar 2022 10:44:25 UT".
        java.time.ZonedDateTime.parse(
            value.replace(" UT", " GMT"),
            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
        ).toEpochSecond()
    }.getOrDefault(0)
}
