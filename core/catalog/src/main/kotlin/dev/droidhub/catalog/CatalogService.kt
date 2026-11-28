package dev.droidhub.catalog

import dev.droidhub.model.ImageSource
import dev.droidhub.model.SystemImage
import dev.droidhub.platform.HostInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

@Serializable
data class SourceState(
    val source: ImageSource,
    val ok: Boolean,
    val fromCache: Boolean = false,
    val imageCount: Int = 0,
    val error: String? = null,
)

/** A catalog fetch result. A source that fails is reported per-source instead of hiding the others. */
@Serializable
data class CatalogSnapshot(
    val fetchedAtMillis: Long = 0,
    val images: List<SystemImage> = emptyList(),
    val tools: List<SdkToolPackage> = emptyList(),
    val licenses: Map<String, String> = emptyMap(),
    val sources: List<SourceState> = emptyList(),
    val emulatorPublishedForHost: Boolean = true,
    val sdkPlatformApis: Set<Int> = emptySet(),
)

class CatalogService(
    private val fetcher: TextFetcher,
    private val host: HostInfo,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun refresh(): CatalogSnapshot = coroutineScope {
        val google = async { google() }
        val x86 = async { sourceForge(ImageSource.ANDROID_X86, AndroidX86Source.folders.map { AndroidX86Source.feedUrl(it) to it }) { files, folder -> AndroidX86Source.toImages(files, folder) } }
        val bliss = async { sourceForge(ImageSource.BLISS_OS, BlissOsSource.folders.map { BlissOsSource.feedUrl(it) to it }) { files, _ -> BlissOsSource.toImages(files) } }
        val community = async { community() }

        val g = google.await()
        val partial = listOf(x86.await(), bliss.await(), community.await())
        val lineageOfficial = SourceState(ImageSource.LINEAGE_OS, ok = true, imageCount = LineageSource.officialEntries.size)

        CatalogSnapshot(
            fetchedAtMillis = clock(),
            images = g.images + partial.flatMap { it.first } + LineageSource.officialEntries,
            tools = g.tools,
            licenses = g.licenses,
            sources = listOf(g.state) + partial.map { it.second } + lineageOfficial,
            emulatorPublishedForHost = SdkRepositoryParser.emulatorPublishedFor(g.tools) || g.tools.isEmpty(),
            sdkPlatformApis = SdkRepositoryParser.platformApiLevels(g.tools),
        )
    }

    private data class GoogleResult(
        val images: List<SystemImage>,
        val tools: List<SdkToolPackage>,
        val licenses: Map<String, String>,
        val state: SourceState,
    )

    private suspend fun google(): GoogleResult = coroutineScope {
        try {
            val base = "https://dl.google.com/android/repository/"
            val addonsUrl = base + "addons_list-6.xml"
            val addons = fetcher.get(addonsUrl)
            val sites = SdkRepositoryParser.parseAddonsList(addons.body, addonsUrl)
            val repoUrl = base + "repository2-4.xml"
            val repoFetched = fetcher.get(repoUrl)
            val repo = SdkRepositoryParser.parseRepository(repoFetched.body, repoUrl, host)
            val gate = Semaphore(6)
            val parsed = sites.map { site ->
                async {
                    gate.withPermit {
                        runCatching {
                            val fetched = fetcher.get(site.url)
                            SdkRepositoryParser.parseSysImgSite(fetched.body, site.url, host) to fetched.fromCache
                        }
                    }
                }
            }.awaitAll()
            val failures = parsed.mapNotNull { it.exceptionOrNull() }
            val results = parsed.mapNotNull { it.getOrNull() }
            val images = results.flatMap { it.first.images }.distinctBy { it.id }
            val licenses = repo.licenses + results.flatMap { it.first.licenses.entries }.associate { it.key to it.value }
            GoogleResult(
                images, repo.tools, licenses,
                SourceState(
                    ImageSource.GOOGLE_EMULATOR,
                    ok = images.isNotEmpty(),
                    fromCache = addons.fromCache || results.any { it.second },
                    imageCount = images.size,
                    error = failures.firstOrNull()?.message,
                ),
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            GoogleResult(emptyList(), emptyList(), emptyMap(), SourceState(ImageSource.GOOGLE_EMULATOR, false, error = e.message))
        }
    }

    private suspend fun sourceForge(
        source: ImageSource,
        feeds: List<Pair<String, String>>,
        map: (List<SfFile>, String) -> List<SystemImage>,
    ): Pair<List<SystemImage>, SourceState> = coroutineScope {
        val results = feeds.map { (url, folder) ->
            async {
                runCatching {
                    val fetched = fetcher.get(url)
                    map(SourceForgeFeed.parse(fetched.body), folder) to fetched.fromCache
                }
            }
        }.awaitAll()
        val images = results.mapNotNull { it.getOrNull()?.first }.flatten().distinctBy { it.id }
        val firstError = results.mapNotNull { it.exceptionOrNull() }.firstOrNull()
        images to SourceState(
            source,
            ok = images.isNotEmpty(),
            fromCache = results.any { it.getOrNull()?.second == true },
            imageCount = images.size,
            error = firstError?.message,
        )
    }

    private suspend fun community(): Pair<List<SystemImage>, SourceState> = try {
        val fetched = fetcher.get(LineageSource.communityApiUrl)
        val images = LineageSource.communityEntries(fetched.body)
        images to SourceState(ImageSource.LINEAGE_COMMUNITY, ok = true, fromCache = fetched.fromCache, imageCount = images.size)
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        emptyList<SystemImage>() to SourceState(ImageSource.LINEAGE_COMMUNITY, ok = false, error = e.message)
    }
}
