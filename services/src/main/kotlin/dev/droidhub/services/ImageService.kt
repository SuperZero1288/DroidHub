package dev.droidhub.services

import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.download.DownloadManager
import dev.droidhub.download.DownloadRequest
import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.engine.qemu.ImageAction
import dev.droidhub.engine.qemu.ImageInspection
import dev.droidhub.engine.qemu.ImageInspector
import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidReleases
import dev.droidhub.model.BootVerification
import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import dev.droidhub.model.EngineKind
import dev.droidhub.model.FormFactor
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ImageStatusResolver
import dev.droidhub.model.InstalledImage
import dev.droidhub.model.SdkTags
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.Archives
import dev.droidhub.platform.JsonStore
import dev.droidhub.platform.ProcessInUse
import dev.droidhub.platform.moveAtomically
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/** Install tags used for download tasks so completion can route to the right installer. */
private const val TOOL_PREFIX = "tool:"
private const val MOVE_ATTEMPTS = 5
private const val MOVE_RETRY_MILLIS = 1_000L

/** The tag of the download and install progress of the SDK tool at [path]. */
fun toolTag(path: String): String = TOOL_PREFIX + path

data class InstallProgress(
    val title: String,
    val running: Boolean,
    val error: String? = null,
    /** Set when the install couldn't replace this folder because something is using it. */
    val folderInUse: String? = null,
    /** What was found holding [folderInUse]. Empty when nothing could be identified. */
    val processes: List<ProcessInUse> = emptyList(),
)

/** The user cancelled the download themselves, so there's no failure to report. */
class ToolInstallCancelled : IOException("Cancelled")

/** The download or install ran and failed, which its transfer card already shows in full. */
class ToolInstallFailed(cause: Throwable) : IOException(cause.message, cause)

/** The existing copy can't be moved aside. Nothing has changed, and the verified download is kept for a retry. */
class FolderInUseException(val folder: Path, val processes: List<ProcessInUse>, reason: String?) :
    IOException(reason ?: "$folder is in use")

/** Metadata the user supplies for a Custom Image. Unknown facts stay unknown. */
data class CustomImageInput(
    val file: Path,
    val displayName: String,
    val androidVersion: String?,
    val apiLevel: Int?,
    val abi: Abi,
    val hasGms: TriState,
    val hasPlayStore: TriState,
    val buildNumber: String?,
    val copyIntoLibrary: Boolean,
    /** Which catalog the image appears in. [FormFactor.OTHER] is shown with the other QEMU-booted images under PC. */
    val formFactor: FormFactor = FormFactor.OTHER,
)

/** Installed images, boot evidence, license acceptance and post-download installation. */
class ImageService(
    private val paths: AppPaths,
    private val downloads: DownloadManager,
    private val log: AppLog,
    private val catalog: () -> CatalogSnapshot,
    private val hostLabel: () -> String,
    private val processesUsing: (Path) -> List<ProcessInUse> = { emptyList() },
) {
    private val store = JsonStore(paths.config.resolve("images.json"), ListSerializer(InstalledImage.serializer()), { emptyList() }, log)
    private val bootStore = JsonStore(paths.config.resolve("boot-verifications.json"), ListSerializer(BootVerification.serializer()), { emptyList() }, log)

    private val _installed = MutableStateFlow<List<InstalledImage>>(emptyList())
    val installed: StateFlow<List<InstalledImage>> = _installed.asStateFlow()

    private val _boots = MutableStateFlow(bootStore.load())
    val boots: StateFlow<List<BootVerification>> = _boots.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, InstallProgress>>(emptyMap())
    /** Installs in progress or recently failed, keyed by image id or tool tag. */
    val progress: StateFlow<Map<String, InstallProgress>> = _progress.asStateFlow()

    private val _imageInstalled = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /** Emits an image id each time a downloaded image finishes installing. */
    val imageInstalled: SharedFlow<String> = _imageInstalled.asSharedFlow()

    private val _toolInstalled = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /** Emits a package path each time an SDK tool finishes installing. */
    val toolInstalled: SharedFlow<String> = _toolInstalled.asSharedFlow()

    private val toolWaiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    fun statusOf(image: SystemImage): ImageStatus =
        ImageStatusResolver.resolve(image, _installed.value.any { it.imageId == image.id }, _boots.value)

    fun find(imageId: String): InstalledImage? = _installed.value.firstOrNull { it.imageId == imageId }

    /** Combines DroidHub's records with whatever exists in the active SDK. */
    suspend fun rescan() = withContext(Dispatchers.IO) {
        val records = store.load().filter { Path(it.path).exists() }
        val fromSdk = scanSdk(catalog().images.associateBy { it.id })
        val owned = records.filterNot { r -> fromSdk.any { it.imageId == r.imageId } }
        _installed.value = (fromSdk + owned).map { refreshMetadata(it) }.sortedByDescending { it.metadata.apiLevel ?: -1 }
    }

    private fun refreshMetadata(image: InstalledImage): InstalledImage {
        val latest = catalog().images.firstOrNull { it.id == image.imageId } ?: return image
        return image.copy(metadata = latest)
    }

    private fun scanSdk(known: Map<String, SystemImage>): List<InstalledImage> {
        val root = paths.sdk.resolve("system-images")
        if (!root.isDirectory()) return emptyList()
        val records = store.load().associateBy { it.imageId }
        val result = mutableListOf<InstalledImage>()
        for (api in root.listDirectoryEntries().filter { it.isDirectory() }) {
            for (tag in api.listDirectoryEntries().filter { it.isDirectory() }) {
                for (abi in tag.listDirectoryEntries().filter { it.isDirectory() }) {
                    if (!abi.resolve("system.img").exists() && !abi.resolve("package.xml").exists()) continue
                    val id = "system-images;${api.name};${tag.name};${abi.name}"
                    val meta = known[id] ?: localMetadata(id, api.name, tag.name, abi)
                    result += InstalledImage(
                        imageId = id,
                        source = ImageSource.GOOGLE_EMULATOR,
                        path = abi.toString(),
                        format = ImageFormat.SDK_SYSTEM_IMAGE,
                        installedAtMillis = records[id]?.installedAtMillis ?: 0,
                        metadata = meta,
                        external = records[id] == null,
                    )
                }
            }
        }
        return result
    }

    /** Fallback for an offline start or an image no longer listed upstream, using its own source.properties. */
    private fun localMetadata(id: String, api: String, tag: String, dir: Path): SystemImage {
        val props = readProperties(dir.resolve("source.properties"))
        val label = api.removePrefix("android-")
        val apiLevel = SdkTags.apiLevelOf(props["AndroidVersion.ApiLevel"]) ?: SdkTags.apiLevelOf(label)
        val display = props["SystemImage.TagDisplay"]
        return SystemImage(
            id = id,
            source = ImageSource.GOOGLE_EMULATOR,
            displayName = "${display ?: tag} ${dir.name}",
            androidVersion = AndroidReleases.versionForApi(apiLevel),
            apiLevel = apiLevel,
            apiLabel = label,
            buildNumber = props["Pkg.Revision"],
            abi = Abi.fromId(dir.name),
            flavor = SdkTags.flavor(tag, display),
            formFactor = SdkTags.formFactor(tag),
            hasGms = SdkTags.hasGms(tag, display),
            hasPlayStore = SdkTags.hasPlayStore(tag, display),
            engine = EngineKind.GOOGLE_EMULATOR,
            format = ImageFormat.SDK_SYSTEM_IMAGE,
            sdkPath = id,
            sdkTag = tag,
            sdkTagDisplay = display,
            baseStatus = ImageStatus.AVAILABLE,
        )
    }

    // ---- Licenses ----

    fun licenseTextFor(licenseId: String?): String? = licenseId?.let { catalog().licenses[it] }

    /** The revision of the SDK package at [path] in the SDK, as its own `source.properties` states it. */
    fun installedToolRevision(path: String): String? =
        readProperties(paths.toolDir(path).resolve("source.properties"))["Pkg.Revision"]

    /** Same digest sdkmanager stores under `<sdk>/licenses`, so a license accepted once stays accepted everywhere. */
    fun licenseHash(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.trim().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun isLicenseAccepted(licenseId: String?): Boolean {
        val text = licenseTextFor(licenseId) ?: return licenseId == null
        val file = paths.sdk.resolve("licenses").resolve(licenseId!!)
        val hash = licenseHash(text)
        return file.exists() && file.readLines().any { it.trim() == hash }
    }

    /** Must only be called from an explicit user action in the license dialog. */
    fun recordLicenseAcceptance(licenseId: String) {
        val text = licenseTextFor(licenseId) ?: return
        val dir = paths.sdk.resolve("licenses").createDirectories()
        val file = dir.resolve(licenseId)
        val hash = licenseHash(text)
        val existing = if (file.exists()) file.readLines() else emptyList()
        if (existing.none { it.trim() == hash }) {
            Files.writeString(file, (existing.filter { it.isNotBlank() } + hash).joinToString("\n", postfix = "\n"))
        }
    }

    // ---- Downloads ----

    fun requiredBytes(sizeBytes: Long?): Long = (sizeBytes ?: 0) * 3

    /**
     * Where [image] goes when no other place is chosen for it: the default set for downloads, or else the SDK for an
     * official image and the images folder for any other.
     */
    fun defaultLocation(image: SystemImage): Path = paths.imageDownloads ?: usualLocation(image)

    private fun usualLocation(image: SystemImage): Path = if (image.format == ImageFormat.SDK_SYSTEM_IMAGE) paths.sdk else paths.images

    /**
     * Starts a download, to be installed under [location] if one was chosen. Fails fast if the drives obviously can't
     * hold the archive and what it unpacks to.
     */
    fun download(image: SystemImage, location: Path? = null): String {
        val url = image.downloadUrl ?: throw IOException("No download exists for this image")
        val dir = paths.downloads.createDirectories()
        val needed = requiredBytes(image.sizeBytes)
        val usable = Files.getFileStore(dir).usableSpace
        if (needed > usable) throw IOException("Not enough disk space in $dir (needs about ${needed / (1L shl 30)} GB)")
        val target = location ?: defaultLocation(image)
        run {
            val existing = generateSequence(target.toAbsolutePath()) { it.parent }.firstOrNull { it.exists() }
            val free = existing?.let { Files.getFileStore(it).usableSpace }
            if (free != null && (image.sizeBytes ?: 0) * 2 > free) throw IOException("Not enough disk space in $target (needs about ${(image.sizeBytes ?: 0) * 2 / (1L shl 30)} GB)")
        }
        // Decided now, so changing the default while it downloads doesn't send it somewhere else.
        val installTo = target.takeIf { it.toAbsolutePath().normalize() != usualLocation(image).toAbsolutePath().normalize() }?.toString()
        val fileName = when {
            image.format == ImageFormat.SDK_SYSTEM_IMAGE -> image.id.replace(';', '_') + "-" + url.substringAfterLast('/')
            else -> image.id.substringAfter(':')
        }
        return downloads.enqueue(
            DownloadRequest(image.displayName, url, dir.resolve(safeFileName(fileName)), image.id, image.checksum, image.sizeBytes, installTo),
        )
    }

    /** Downloads and installs [tool], returning once it's in place. Throws if that didn't happen, or [ToolInstallCancelled]. */
    suspend fun installToolAndWait(tool: SdkToolPackage) {
        clearProgress(toolTag(tool.path))
        val finished = toolWaiters.computeIfAbsent(tool.path) { CompletableDeferred() }
        try {
            val id = downloadTool(tool)
            try {
                coroutineScope {
                    val watcher = launch {
                        val task = downloads.tasks.map { list -> list.firstOrNull { it.id == id } }
                            .first { it == null || it.state == DownloadState.FAILED || it.state == DownloadState.CANCELLED }
                        finished.completeExceptionally(if (task?.state == DownloadState.FAILED) IOException(task.error ?: "The download failed") else ToolInstallCancelled())
                    }
                    finished.invokeOnCompletion { watcher.cancel() }
                    finished.await()
                }
            } catch (e: ToolInstallCancelled) {
                throw e
            } catch (e: IOException) {
                throw ToolInstallFailed(e)
            }
        } finally {
            toolWaiters.remove(tool.path, finished)
        }
    }

    fun downloadTool(tool: SdkToolPackage): String {
        val archive = tool.archive ?: throw IOException("${tool.path} isn't published for this host")
        val dir = paths.downloads.createDirectories()
        return downloads.enqueue(
            DownloadRequest(
                tool.displayName, archive.url,
                dir.resolve(safeFileName("${tool.path.replace(';', '_')}-${archive.url.substringAfterLast('/')}")),
                toolTag(tool.path),
                archive.sha1?.let { Checksum(ChecksumAlgo.SHA1, it) },
                archive.sizeBytes,
            ),
        )
    }

    /** Tries a finished download's install again. Its archive is checked against the checksum rather than fetched again. */
    fun retryInstall(task: DownloadTask) {
        task.tag?.let(::clearProgress)
        downloads.removeFromHistory(task.id)
        downloads.enqueue(DownloadRequest(task.title, task.url, Path(task.targetPath), task.tag, task.checksum, task.totalBytes, task.installTo))
    }

    /** Gives up on a finished download that was never installed, removing its archive. */
    fun discardDownload(task: DownloadTask) {
        task.tag?.let(::clearProgress)
        downloads.removeFromHistory(task.id)
        Path(task.targetPath).deleteIfExists()
    }

    private fun safeFileName(name: String) = name.replace(Regex("""[^\w.\-]"""), "_")

    /** Runs when a verified download finishes. Called by the app-level collector. */
    suspend fun onDownloadCompleted(task: DownloadTask) {
        val tag = task.tag ?: return
        if (tag == QEMU_SETUP_TAG || tag == MIRROR_SERVER_TAG) return
        val file = Path(task.targetPath)
        setProgress(tag, InstallProgress(task.title, running = true))
        try {
            withContext(Dispatchers.IO) {
                if (tag.startsWith(TOOL_PREFIX)) {
                    installTool(tag.removePrefix(TOOL_PREFIX), file)
                } else {
                    val image = catalog().images.firstOrNull { it.id == tag }
                        ?: throw IOException("Catalog entry for $tag not found")
                    installImage(image, file, task.installTo?.let(::Path))
                }
            }
            clearProgress(tag)
            rescan()
            if (tag.startsWith(TOOL_PREFIX)) {
                val path = tag.removePrefix(TOOL_PREFIX)
                _toolInstalled.tryEmit(path)
                toolWaiters[path]?.complete(Unit)
            } else {
                _imageInstalled.tryEmit(tag)
            }
        } catch (e: Exception) {
            log.error("Install", "Install of $tag failed", e)
            val inUse = e as? FolderInUseException
            setProgress(
                tag,
                InstallProgress(
                    task.title, running = false, error = e.message ?: e.javaClass.simpleName,
                    folderInUse = inUse?.folder?.toString(), processes = inUse?.processes.orEmpty(),
                ),
            )
            if (tag.startsWith(TOOL_PREFIX)) toolWaiters[tag.removePrefix(TOOL_PREFIX)]?.completeExceptionally(e)
        }
    }

    /** Into the tool's own folder when it was moved out of the SDK, so an update doesn't bring back a second copy. */
    private fun installTool(path: String, zip: Path) {
        val dest = paths.toolDir(path)
        val scratch = dest.parent.createDirectories()
        extractAndSwap(zip, dest, scratch)
        writeToolPackageXml(dest, path)
    }

    /**
     * An SDK image goes into the SDK, or keeps the SDK's layout under [location] when one was chosen. The device then
     * points at it by its absolute path. Other images go into their source's folder under [location] or the default.
     */
    private fun installImage(image: SystemImage, file: Path, location: Path? = null) {
        when (image.format) {
            ImageFormat.SDK_SYSTEM_IMAGE -> {
                val root = (location ?: paths.sdk).createDirectories()
                val sdkPath = requireNotNull(image.sdkPath)
                val dest = root.resolve(sdkPath.replace(';', java.io.File.separatorChar))
                extractAndSwap(zip = file, dest = dest, sdk = root)
                writePackageXml(dest, image)
                record(InstalledImage(image.id, image.source, dest.toString(), image.format, System.currentTimeMillis(), image.sizeBytes, image))
            }
            else -> {
                val dir = (location ?: paths.images).resolve(image.source.name.lowercase()).createDirectories()
                val dest = dir.resolve(file.name)
                moveAtomically(file, dest)
                record(InstalledImage(image.id, image.source, dest.toString(), image.format, System.currentTimeMillis(), dest.fileSize(), image))
            }
        }
    }

    /**
     * Extract to a temp folder on the same drive, then swap into place. A failure at any point leaves any
     * previously installed version intact and never exposes a half-extracted image.
     */
    private fun extractAndSwap(zip: Path, dest: Path, sdk: Path) {
        // Saves unpacking hundreds of megabytes when the result is already known.
        if (dest.exists()) processesUsing(dest).takeIf { it.isNotEmpty() }?.let { throw FolderInUseException(dest, it, null) }
        val temp = sdk.resolve(".droidhub-tmp").resolve(UUID.randomUUID().toString())
        try {
            Archives.extractZip(zip, temp)
            val content = Archives.singleChildOrSelf(temp)
            dest.parent?.createDirectories()
            val previous = dest.resolveSibling(dest.name + ".old-" + UUID.randomUUID().toString().take(8))
            if (dest.exists()) moveAside(dest, previous)
            try {
                Files.move(content, dest)
            } catch (e: Exception) {
                if (previous.exists()) Files.move(previous, dest)
                throw e
            }
            if (previous.exists()) Archives.deleteRecursively(previous)
            zip.deleteIfExists()
        } finally {
            Archives.deleteRecursively(temp)
        }
    }

    /** A virus scanner may hold a folder for a moment after files in it were read, so only a lasting refusal counts. */
    private fun moveAside(dest: Path, previous: Path) {
        var last: FileSystemException? = null
        repeat(MOVE_ATTEMPTS) { attempt ->
            try {
                Files.move(dest, previous)
                return
            } catch (e: FileSystemException) {
                last = e
                if (attempt < MOVE_ATTEMPTS - 1) Thread.sleep(MOVE_RETRY_MILLIS)
            }
        }
        throw FolderInUseException(dest, processesUsing(dest), last?.reason ?: last?.message)
    }

    /** Android Studio and sdkmanager identify installed packages through this file. */
    private fun writePackageXml(dest: Path, image: SystemImage) {
        val license = image.licenseId?.let { id ->
            val text = licenseTextFor(id).orEmpty()
            """<license id="${xml(id)}" type="text">${xml(text)}</license>"""
        }.orEmpty()
        val revision = revisionXml(image.buildNumber.orEmpty())
        dest.resolve("package.xml").writeText(
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<ns2:repository xmlns:ns2="http://schemas.android.com/repository/android/common/02" xmlns:ns12="http://schemas.android.com/sdk/android/repo/sys-img2/03">$license<localPackage path="${xml(image.sdkPath.orEmpty())}" obsolete="false"><type-details xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="ns12:sysImgDetailsType"><api-level>${xml(image.apiLabel?.substringBefore('-') ?: image.apiLevel.toString())}</api-level><tag><id>${xml(image.sdkTag.orEmpty())}</id><display>${xml(image.sdkTagDisplay.orEmpty())}</display></tag><abi>${image.abi.id}</abi></type-details><revision>$revision</revision><display-name>${xml(image.displayName)}</display-name>${image.licenseId?.let { """<uses-license ref="${xml(it)}"/>""" }.orEmpty()}</localPackage></ns2:repository>
""",
        )
    }

    /**
     * A tool's archive has no package.xml, so replacing the folder would otherwise leave Android Studio and sdkmanager
     * unable to recognise a package installed in the SDK they share. The facts come from what was actually unpacked.
     */
    private fun writeToolPackageXml(dest: Path, path: String) {
        val props = readProperties(dest.resolve("source.properties"))
        val revision = props["Pkg.Revision"] ?: return
        val licenseId = catalog().tools.firstOrNull { it.path == path && it.revision == revision }?.licenseId
        val license = licenseId?.let { """<license id="${xml(it)}" type="text">${xml(licenseTextFor(it).orEmpty())}</license>""" }.orEmpty()
        val usesLicense = licenseId?.let { """<uses-license ref="${xml(it)}"/>""" }.orEmpty()
        dest.resolve("package.xml").writeText(
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<ns2:repository xmlns:ns2="http://schemas.android.com/repository/android/common/02" xmlns:ns5="http://schemas.android.com/repository/android/generic/02">$license<localPackage path="${xml(path)}" obsolete="false"><type-details xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="ns5:genericDetailsType"/><revision>${revisionXml(revision)}</revision><display-name>${xml(props["Pkg.Desc"] ?: path)}</display-name>$usesLicense</localPackage></ns2:repository>
""",
        )
    }

    private fun revisionXml(revision: String): String {
        val parts = revision.split('.')
        return buildString {
            append("<major>${parts.getOrElse(0) { "1" }}</major>")
            parts.getOrNull(1)?.let { append("<minor>$it</minor>") }
            parts.getOrNull(2)?.let { append("<micro>$it</micro>") }
        }
    }

    private fun readProperties(file: Path): Map<String, String> = runCatching {
        file.readLines().mapNotNull { l ->
            val i = l.indexOf('='); if (i > 0) l.substring(0, i).trim() to l.substring(i + 1).trim() else null
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun xml(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun setProgress(key: String, value: InstallProgress) = _progress.update { it + (key to value) }
    private fun clearProgress(key: String) = _progress.update { it - key }

    fun dismissInstallError(key: String) = clearProgress(key)

    private fun record(image: InstalledImage) {
        val existing = store.load().filterNot { it.imageId == image.imageId }
        store.save(existing + image)
    }

    // ---- Custom images ----

    fun inspect(file: Path): ImageInspection = ImageInspector.inspect(file)

    suspend fun importCustom(input: CustomImageInput): InstalledImage = withContext(Dispatchers.IO) {
        val inspection = ImageInspector.inspect(input.file)
        if (inspection.action == ImageAction.NOT_BOOTABLE) throw IOException(inspection.explanationEn)
        val path = if (input.copyIntoLibrary) {
            val dir = paths.images.resolve("custom").createDirectories()
            val dest = dir.resolve(input.file.name)
            if (dest.exists()) throw IOException("A file with this name already exists in the library: ${input.file.name}")
            Files.copy(input.file, dest)
            dest
        } else input.file
        val id = "custom:${UUID.randomUUID()}"
        val meta = SystemImage(
            id = id,
            source = ImageSource.CUSTOM,
            displayName = input.displayName.ifBlank { input.file.name },
            androidVersion = input.androidVersion?.ifBlank { null } ?: AndroidReleases.versionForApi(input.apiLevel),
            apiLevel = input.apiLevel,
            apiLabel = input.apiLevel?.toString(),
            buildNumber = input.buildNumber?.ifBlank { null },
            abi = input.abi,
            flavor = ImageFlavor.CUSTOM,
            formFactor = input.formFactor,
            hasGms = input.hasGms,
            hasPlayStore = input.hasPlayStore,
            engine = EngineKind.QEMU,
            format = inspection.format,
            baseStatus = ImageStatus.EXPERIMENTAL,
        )
        val installed = InstalledImage(id, ImageSource.CUSTOM, path.toString(), inspection.format, System.currentTimeMillis(), path.fileSize(), meta, external = !input.copyIntoLibrary)
        record(installed)
        rescan()
        installed
    }

    /** Removes an image from disk. Referenced custom images only lose their entry; the user's file stays. */
    suspend fun remove(image: InstalledImage) = withContext(Dispatchers.IO) {
        if (image.source == ImageSource.GOOGLE_EMULATOR) {
            if (image.external) throw IOException("This image belongs to an existing SDK and isn't removed by DroidHub")
            Archives.deleteRecursively(Path(image.path))
        } else if (!image.external) {
            Path(image.path).deleteIfExists()
        }
        store.save(store.load().filterNot { it.imageId == image.imageId })
        rescan()
    }

    // ---- Boot evidence ----

    fun recordBoot(imageId: String, success: Boolean, engine: EngineKind, detail: String) {
        val entry = BootVerification(imageId, success, engine, hostLabel(), System.currentTimeMillis(), detail)
        _boots.update { (it + entry).takeLast(500) }
        runCatching { bootStore.save(_boots.value) }
    }
}
