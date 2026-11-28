package dev.droidhub.adb

import dev.droidhub.platform.Exec

/** An installed app's APK on a device, as `pm list packages -f` reports it. */
data class InstalledApk(val packageName: String, val path: String)

/** What's needed to draw an app's icon on the PC: how it's built, the picture files it uses, and its name. */
data class AppVisual(
    val packageName: String,
    val label: String?,
    val icon: ApkResources.Icon?,
    val pictures: Map<String, ByteArray>,
    val vectors: Map<String, ApkResources.VectorShape> = emptyMap(),
)

/**
 * Reads an app's icon and name from its APK on the device, a few parts at a time. Only the ZIP's directory, the
 * manifest, the resource table and the chosen pictures cross the cable, rather than the whole APK.
 */
class AppVisualReader(private val adb: AdbClient) {
    /** Every package with its APK, in one call. System apps too when [includeSystem]. */
    suspend fun packages(serial: String, includeSystem: Boolean): List<InstalledApk> = adb.listPackageFiles(serial, includeSystem)

    suspend fun read(serial: String, apk: InstalledApk): AppVisual? {
        val size = adb.fileSize(serial, apk.path) ?: return null
        val tailLength = minOf(size, 65_557L).toInt()
        val tail = adb.readRange(serial, apk.path, size - tailLength, tailLength)
        val directory = ApkResources.findCentralDirectory(tail) ?: return null
        val entries = ApkResources.parseCentralDirectory(adb.readRange(serial, apk.path, directory.offset, directory.size.toInt())).associateBy { it.name }

        suspend fun entry(name: String): ByteArray? {
            val e = entries[name] ?: return null
            // The local header's own name and extra fields come first; their length is only known once it's read.
            val guess = 30 + name.length + 256
            var chunk = adb.readRange(serial, apk.path, e.localHeaderOffset, (guess + e.compressedSize).toInt())
            val start = ApkResources.localDataStart(chunk)
            if (start + e.compressedSize > chunk.size) chunk = adb.readRange(serial, apk.path, e.localHeaderOffset, (start + e.compressedSize).toInt())
            return ApkResources.inflate(e, chunk.copyOfRange(start, (start + e.compressedSize).toInt()))
        }

        val manifest = ApkResources.manifestIcon(entry("AndroidManifest.xml") ?: return null)
        val table = entry("resources.arsc")?.let { runCatching { ApkResources.parseResourceTable(it) }.getOrNull() }
        val label = manifest.label?.let { l -> if (l.isReference) table?.string(l.data) else l.string }
        val iconId = manifest.icon
        val icon = if (table != null && iconId != null) ApkResources.chooseIcon(iconId, table) { file -> runCatching { entry(file) }.getOrNull() } else null
        val layers = (icon as? ApkResources.Icon.Adaptive)?.let { listOf(it.background, it.foreground) }.orEmpty()
        val pictureFiles = layers.mapNotNull { (it as? ApkResources.Layer.Picture)?.file } + listOfNotNull((icon as? ApkResources.Icon.Picture)?.file)
        val vectorFiles = layers.mapNotNull { (it as? ApkResources.Layer.Vector)?.file } + listOfNotNull((icon as? ApkResources.Icon.Vector)?.file)
        val pictures = pictureFiles.mapNotNull { f -> entry(f)?.let { f to it } }.toMap()
        val vectors = vectorFiles.mapNotNull { f ->
            entry(f)?.let { xml -> ApkResources.parseVector(xml, table) { runCatching { entry(it) }.getOrNull() } }?.let { f to it }
        }.toMap()
        return AppVisual(apk.packageName, label, icon, pictures, vectors)
    }
}

/** Paths that reach the device's shell inside single quotes: only characters an APK path really has. */
private val SAFE_PATH = Regex("""^/[A-Za-z0-9_./~=+@\-]+$""")

suspend fun AdbClient.listPackageFiles(serial: String, includeSystem: Boolean): List<InstalledApk> {
    val args = buildList { add("shell"); add("pm"); add("list"); add("packages"); add("-f"); if (!includeSystem) add("-3") }
    val result = shellArgs(serial, args)
    return parsePackageFiles(result)
}

/** `package:/data/app/~~x==/com.foo-y==/base.apk=com.foo`: the package is after the last '='. */
fun parsePackageFiles(output: String): List<InstalledApk> =
    output.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }.mapNotNull { line ->
        val rest = line.removePrefix("package:")
        val split = rest.lastIndexOf('=')
        if (split <= 0) null else InstalledApk(rest.substring(split + 1), rest.substring(0, split))
    }.sortedBy { it.packageName }.toList()

suspend fun AdbClient.fileSize(serial: String, path: String): Long? {
    require(SAFE_PATH.matches(path)) { "Unexpected path" }
    // toybox `stat` from Android 6; `ls -l` for older ones, whose size is the fourth column there.
    shellArgs(serial, listOf("shell", "stat -c %s '$path' 2>/dev/null || ls -l '$path'")).trim().let { out ->
        out.toLongOrNull()?.let { return it }
        return out.split(Regex("\\s+")).firstNotNullOfOrNull { part -> part.toLongOrNull()?.takeIf { it > 1024 } }
    }
}

/** [length] bytes of the device's file at [offset], read in whole blocks by `dd` and trimmed here. */
suspend fun AdbClient.readRange(serial: String, path: String, offset: Long, length: Int): ByteArray {
    require(SAFE_PATH.matches(path)) { "Unexpected path" }
    if (length <= 0) return ByteArray(0)
    val block = 4096L
    val first = offset / block
    val last = (offset + length - 1) / block
    val (code, data) = execOut(serial, "dd if='$path' bs=$block skip=$first count=${last - first + 1} 2>/dev/null")
    if (code != 0) throw AdbException("Reading $path failed")
    val from = (offset - first * block).toInt()
    if (data.size < from + length) throw AdbException("Short read of $path")
    return data.copyOfRange(from, from + length)
}

internal suspend fun AdbClient.execOut(serial: String, command: String): Pair<Int, ByteArray> =
    Exec.runBinary(listOf(resolved?.toString() ?: throw AdbException("adb not found"), "-s", serial, "exec-out", command), timeoutMillis = 60_000)

internal suspend fun AdbClient.shellArgs(serial: String, args: List<String>): String =
    Exec.run(listOf(resolved?.toString() ?: throw AdbException("adb not found"), "-s", serial) + args, timeoutMillis = 30_000).stdout
