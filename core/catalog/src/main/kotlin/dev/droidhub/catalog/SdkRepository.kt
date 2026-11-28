package dev.droidhub.catalog

import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidReleases
import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.Revisions
import dev.droidhub.model.SdkTags
import dev.droidhub.model.SystemImage
import dev.droidhub.platform.HostInfo
import kotlinx.serialization.Serializable
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

@Serializable
data class SdkArchive(val url: String, val sizeBytes: Long, val sha1: String?)

/** A non-image SDK package relevant to DroidHub, such as `emulator` or `platform-tools`. */
@Serializable
data class SdkToolPackage(
    val path: String,
    val displayName: String,
    val revision: String,
    val channel: ReleaseChannel,
    val archive: SdkArchive?,
    val licenseId: String?,
)

/**
 * The Android Emulator package to install for an image needing at least [minRevision]: the most stable one that
 * qualifies, so a preview is only offered when nothing else is new enough.
 */
fun List<SdkToolPackage>.emulatorMeeting(minRevision: String?): SdkToolPackage? =
    filter { it.path == "emulator" && it.archive != null }
        .filter { minRevision == null || Revisions.isOlder(it.revision, minRevision) == false }
        .minWithOrNull(compareBy<SdkToolPackage> { it.channel.ordinal })

/** The stable release of the tool at [path] that can be installed here. */
fun List<SdkToolPackage>.latestStable(path: String): SdkToolPackage? =
    firstOrNull { it.path == path && it.channel == ReleaseChannel.STABLE && it.archive != null }

data class SdkSite(val displayName: String, val url: String)

data class ParsedSite(val images: List<SystemImage>, val licenses: Map<String, String>)

data class ParsedRepository(val tools: List<SdkToolPackage>, val licenses: Map<String, String>)

/**
 * Parser for Google's SDK repository XML. Reads what the server publishes rather than assuming API/ABI
 * combinations, so only combinations that actually exist are ever displayed.
 */
object SdkRepositoryParser {

    fun parseAddonsList(xml: String, listUrl: String): List<SdkSite> {
        val root = parseXml(xml).documentElement
        return root.childElements("site")
            .filter { it.getAttribute("xsi:type").contains("sysImgSiteType") }
            .mapNotNull { site ->
                val url = site.text("url") ?: return@mapNotNull null
                SdkSite(site.text("displayName") ?: url, resolve(listUrl, url))
            }
    }

    fun parseSysImgSite(xml: String, siteUrl: String, host: HostInfo): ParsedSite {
        val root = parseXml(xml).documentElement
        val channels = channelsOf(root)
        val all = root.childElements("remotePackage").mapNotNull { pkg ->
            val path = pkg.getAttribute("path")
            if (!path.startsWith("system-images;")) return@mapNotNull null
            val details = pkg.child("type-details") ?: return@mapNotNull null
            val archive = hostArchive(pkg, host, siteUrl) ?: return@mapNotNull null
            buildImage(pkg, path, details, archive, channelOf(pkg, channels))
        }
        // The same path may be published once per channel: keep the most stable, highest revision.
        val best = all.groupBy { it.sdkPath!! }.map { (_, group) ->
            group.minWith(compareBy<SystemImage> { it.channel.ordinal }.thenByDescending { it.buildNumber?.toRevisionKey() ?: 0L })
        }
        return ParsedSite(best, licensesOf(root))
    }

    fun parseRepository(xml: String, repoUrl: String, host: HostInfo): ParsedRepository {
        val root = parseXml(xml).documentElement
        val channels = channelsOf(root)
        val tools = root.childElements("remotePackage").mapNotNull { pkg ->
            val path = pkg.getAttribute("path")
            val interesting = path == "emulator" || path == "platform-tools" ||
                path == "cmdline-tools;latest" || path.startsWith("platforms;android-")
            if (!interesting) return@mapNotNull null
            SdkToolPackage(
                path = path,
                displayName = pkg.text("display-name") ?: path,
                revision = revisionOf(pkg),
                channel = channelOf(pkg, channels),
                archive = hostArchive(pkg, host, repoUrl),
                licenseId = pkg.child("uses-license")?.getAttribute("ref")?.ifBlank { null },
            )
        }
        return ParsedRepository(tools, licensesOf(root))
    }

    /**
     * Whether Google publishes an Emulator build for this host. On windows/aarch64 and linux/aarch64
     * no archive exists, so the UI must not offer the emulator backend there.
     */
    fun emulatorPublishedFor(tools: List<SdkToolPackage>): Boolean =
        tools.any { it.path == "emulator" && it.archive != null }

    /** The API levels for which a `platforms;android-N` package exists, regardless of system images. */
    fun platformApiLevels(tools: List<SdkToolPackage>): Set<Int> =
        tools.filter { it.path.startsWith("platforms;android-") }
            .mapNotNull { it.path.removePrefix("platforms;android-").toIntOrNull() }
            .toSet()

    private fun buildImage(
        pkg: Element,
        path: String,
        details: Element,
        archive: SdkArchive,
        declaredChannel: ReleaseChannel,
    ): SystemImage {
        val segments = path.split(';')
        val apiSegment = segments.getOrNull(1).orEmpty().removePrefix("android-")
        val tagId = segments.getOrNull(2) ?: details.child("tag")?.text("id") ?: "default"
        val abi = Abi.fromId(segments.getOrNull(3) ?: details.text("abi"))
        val apiLevel = SdkTags.apiLevelOf(details.text("api-level")) ?: SdkTags.apiLevelOf(apiSegment)
        val preview = apiSegment.contains("beta", ignoreCase = true) ||
            apiSegment.contains("canary", ignoreCase = true) ||
            apiSegment.contains("preview", ignoreCase = true) ||
            details.text("codename") != null
        val channel = when {
            declaredChannel != ReleaseChannel.STABLE -> declaredChannel
            apiSegment.contains("canary", ignoreCase = true) -> ReleaseChannel.CANARY
            preview -> ReleaseChannel.BETA
            else -> ReleaseChannel.STABLE
        }
        // A package may carry several tags, e.g. "Automotive" plus "Google APIs". Each one states a fact about it.
        val tagDisplay = details.childElements("tag").mapNotNull { it.text("display") }.joinToString(" ").ifBlank { null }
        val flavor = SdkTags.flavor(tagId, tagDisplay)
        val minEmulator = pkg.child("dependencies")?.childElements("dependency")
            ?.firstOrNull { it.getAttribute("path") == "emulator" }
            ?.child("min-revision")?.let(::revisionFrom)
        val revision = revisionOf(pkg)
        return SystemImage(
            id = path,
            source = ImageSource.GOOGLE_EMULATOR,
            displayName = pkg.text("display-name") ?: path,
            androidVersion = AndroidReleases.versionForApi(apiLevel),
            apiLevel = apiLevel,
            apiLabel = apiSegment,
            channel = channel,
            buildNumber = revision,
            abi = abi,
            flavor = flavor,
            formFactor = SdkTags.formFactor(tagId),
            hasGms = SdkTags.hasGms(tagId, tagDisplay),
            hasPlayStore = SdkTags.hasPlayStore(tagId, tagDisplay),
            engine = EngineKind.GOOGLE_EMULATOR,
            kernelInfo = null,
            format = ImageFormat.SDK_SYSTEM_IMAGE,
            originUrl = ImageSource.GOOGLE_EMULATOR.homepage,
            downloadUrl = archive.url,
            checksum = archive.sha1?.let { Checksum(ChecksumAlgo.SHA1, it) },
            sizeBytes = archive.sizeBytes,
            licenseId = pkg.child("uses-license")?.getAttribute("ref"),
            sdkPath = path,
            sdkTag = tagId,
            sdkTagDisplay = tagDisplay,
            minEmulatorRevision = minEmulator,
            pageSize16k = tagId.contains("ps16k"),
            baseStatus = if (channel == ReleaseChannel.STABLE) ImageStatus.AVAILABLE else ImageStatus.EXPERIMENTAL,
        )
    }

    private fun hostArchive(pkg: Element, host: HostInfo, baseUrl: String): SdkArchive? {
        val archives = pkg.child("archives")?.childElements("archive").orEmpty()
        val chosen = archives.firstOrNull { a ->
            val os = a.text("host-os")
            val arch = a.text("host-arch")
            (os == null || os == host.sdkHostOs) && (arch == null || arch == host.sdkHostArch)
        } ?: return null
        val complete = chosen.child("complete") ?: return null
        val url = complete.text("url") ?: return null
        return SdkArchive(
            url = resolve(baseUrl, url),
            sizeBytes = complete.text("size")?.toLongOrNull() ?: 0,
            sha1 = complete.child("checksum")?.takeIf { it.getAttribute("type") == "sha1" }?.textContent?.trim(),
        )
    }

    private fun revisionOf(pkg: Element): String = pkg.child("revision")?.let(::revisionFrom) ?: "0"

    private fun revisionFrom(el: Element): String =
        listOfNotNull(el.text("major"), el.text("minor"), el.text("micro")).joinToString(".")

    private fun channelsOf(root: Element): Map<String, ReleaseChannel> =
        root.childElements("channel").associate { c ->
            c.getAttribute("id") to when (c.textContent.trim().lowercase()) {
                "beta" -> ReleaseChannel.BETA
                "dev" -> ReleaseChannel.DEV
                "canary" -> ReleaseChannel.CANARY
                else -> ReleaseChannel.STABLE
            }
        }

    private fun channelOf(pkg: Element, channels: Map<String, ReleaseChannel>): ReleaseChannel =
        channels[pkg.child("channelRef")?.getAttribute("ref")] ?: ReleaseChannel.STABLE

    private fun licensesOf(root: Element): Map<String, String> =
        root.childElements("license").associate { it.getAttribute("id") to it.textContent }

    private fun resolve(base: String, url: String): String = URI.create(base).resolve(url).toString()

    private fun String.toRevisionKey(): Long {
        val parts = split('.').map { it.toLongOrNull() ?: 0 }
        return parts.getOrElse(0) { 0 } * 1_000_000 + parts.getOrElse(1) { 0 } * 1_000 + parts.getOrElse(2) { 0 }
    }
}

/** Secure-by-default XML: no DOCTYPE or external entities, as the content comes from the network. */
internal fun parseXml(xml: String): Document {
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        isXIncludeAware = false
        isExpandEntityReferences = false
    }
    return factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
}

internal fun Element.childElements(name: String): List<Element> {
    val nodes = childNodes
    return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }.filter { it.tagName == name }
}

internal fun Element.child(name: String): Element? = childElements(name).firstOrNull()

internal fun Element.text(name: String): String? = child(name)?.textContent?.trim()?.ifEmpty { null }
