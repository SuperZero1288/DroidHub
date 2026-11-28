package dev.droidhub.adb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/**
 * Just enough of the APK format to find an app's icon and name without the whole APK: the ZIP's central directory,
 * Android's binary XML for the manifest and adaptive icons, and the resource table that maps ids to files.
 *
 * Everything here works on bytes, so it can be tested without a device. Formats follow the AOSP sources
 * (frameworks/base/libs/androidfw/include/androidfw/ResourceTypes.h).
 */
object ApkResources {

    // ---- ZIP ----

    data class ZipEntryInfo(val name: String, val method: Int, val compressedSize: Long, val size: Long, val localHeaderOffset: Long)

    /** Where the central directory is, read from the end-of-central-directory record in [tail], the file's last bytes. */
    data class CentralDirectory(val offset: Long, val size: Long)

    fun findCentralDirectory(tail: ByteArray): CentralDirectory? {
        val b = le(tail)
        for (i in tail.size - 22 downTo 0) {
            if (b.getInt(i) == 0x06054b50) {
                return CentralDirectory(b.getInt(i + 16).toLong() and 0xFFFFFFFFL, b.getInt(i + 12).toLong() and 0xFFFFFFFFL)
            }
        }
        return null
    }

    fun parseCentralDirectory(data: ByteArray): List<ZipEntryInfo> {
        val b = le(data)
        val entries = mutableListOf<ZipEntryInfo>()
        var p = 0
        while (p + 46 <= data.size && b.getInt(p) == 0x02014b50) {
            val method = b.getShort(p + 10).toInt() and 0xFFFF
            val compressed = b.getInt(p + 20).toLong() and 0xFFFFFFFFL
            val size = b.getInt(p + 24).toLong() and 0xFFFFFFFFL
            val nameLength = b.getShort(p + 28).toInt() and 0xFFFF
            val extraLength = b.getShort(p + 30).toInt() and 0xFFFF
            val commentLength = b.getShort(p + 32).toInt() and 0xFFFF
            val offset = b.getInt(p + 42).toLong() and 0xFFFFFFFFL
            val name = String(data, p + 46, nameLength, Charsets.UTF_8)
            entries += ZipEntryInfo(name, method, compressed, size, offset)
            p += 46 + nameLength + extraLength + commentLength
        }
        return entries
    }

    /** Bytes before an entry's data: its local header, whose name and extra fields can differ from the central record. */
    fun localDataStart(localHeader: ByteArray): Int {
        val b = le(localHeader)
        require(b.getInt(0) == 0x04034b50) { "Not a local file header" }
        return 30 + (b.getShort(26).toInt() and 0xFFFF) + (b.getShort(28).toInt() and 0xFFFF)
    }

    /** An entry's content from its raw bytes: stored as is, or deflated. */
    fun inflate(entry: ZipEntryInfo, raw: ByteArray): ByteArray = when (entry.method) {
        0 -> raw
        8 -> Inflater(true).run {
            setInput(raw)
            val out = ByteArray(entry.size.toInt())
            var n = 0
            while (n < out.size && !finished()) {
                val read = inflate(out, n, out.size - n)
                if (read == 0 && (needsInput() || needsDictionary())) break
                n += read
            }
            end()
            out
        }
        else -> throw IllegalArgumentException("Compression method ${entry.method}")
    }

    // ---- Chunks and strings ----

    private const val RES_STRING_POOL = 0x0001
    private const val RES_TABLE = 0x0002
    private const val RES_XML = 0x0003
    private const val RES_XML_START_ELEMENT = 0x0102
    private const val RES_XML_END_ELEMENT = 0x0103
    private const val RES_XML_RESOURCE_MAP = 0x0180
    private const val RES_TABLE_PACKAGE = 0x0200
    private const val RES_TABLE_TYPE = 0x0201

    private fun le(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    /** A string pool at [start] in [b]. Strings are decoded when asked for. */
    private class StringPool(private val b: ByteBuffer, private val start: Int) {
        private val count = b.getInt(start + 8)
        private val utf8 = b.getInt(start + 16) and 0x100 != 0
        private val stringsStart = start + b.getInt(start + 20)
        private val offsets = start + b.getShort(start + 2).toInt()

        fun get(index: Int): String? {
            if (index < 0 || index >= count) return null
            var p = stringsStart + b.getInt(offsets + index * 4)
            return if (utf8) {
                // Length in characters, then in bytes: each one or two bytes.
                p += if (b.get(p).toInt() and 0x80 != 0) 2 else 1
                var length = b.get(p).toInt() and 0xFF
                if (length and 0x80 != 0) {
                    length = ((length and 0x7F) shl 8) or (b.get(p + 1).toInt() and 0xFF)
                    p += 2
                } else p += 1
                val bytes = ByteArray(length)
                b.position(p); b.get(bytes); b.position(0)
                String(bytes, Charsets.UTF_8)
            } else {
                var length = b.getShort(p).toInt() and 0xFFFF
                if (length and 0x8000 != 0) {
                    length = ((length and 0x7FFF) shl 16) or (b.getShort(p + 2).toInt() and 0xFFFF)
                    p += 4
                } else p += 2
                val chars = CharArray(length) { b.getShort(p + it * 2).toInt().toChar() }
                String(chars)
            }
        }
    }

    // ---- Binary XML ----

    /** A typed attribute value: a reference to a resource, a colour, a literal string, and so on. */
    data class Value(val type: Int, val data: Int, val string: String? = null) {
        val isReference: Boolean get() = type == TYPE_REFERENCE
        val isColor: Boolean get() = type in TYPE_FIRST_COLOR..TYPE_LAST_COLOR
    }

    data class XmlElement(val name: String, val attributes: Map<String, Value>)

    const val TYPE_REFERENCE = 0x01
    const val TYPE_STRING = 0x03
    const val TYPE_FLOAT = 0x04
    const val TYPE_DIMENSION = 0x05
    const val TYPE_INT_DEC = 0x10
    const val TYPE_FIRST_COLOR = 0x1c
    const val TYPE_LAST_COLOR = 0x1f

    /**
     * The elements of a binary XML file, with attributes named the way the platform knows them. A shrunk APK may strip
     * attribute names, so a framework attribute is also recognised by its id in the resource map.
     */
    fun parseXml(data: ByteArray): List<XmlElement> {
        val b = le(data)
        require(b.getShort(0).toInt() and 0xFFFF == RES_XML) { "Not binary XML" }
        var strings: StringPool? = null
        var resourceIds = IntArray(0)
        val elements = mutableListOf<XmlElement>()
        var p = b.getShort(2).toInt() and 0xFFFF
        while (p + 8 <= data.size) {
            val type = b.getShort(p).toInt() and 0xFFFF
            val size = b.getInt(p + 4)
            if (size <= 0) break
            when (type) {
                RES_STRING_POOL -> strings = StringPool(b, p)
                RES_XML_RESOURCE_MAP -> resourceIds = IntArray((size - 8) / 4) { b.getInt(p + 8 + it * 4) }
                RES_XML_START_ELEMENT -> {
                    val pool = strings ?: break
                    val headerSize = b.getShort(p + 2).toInt() and 0xFFFF
                    val ext = p + headerSize
                    val name = pool.get(b.getInt(ext + 4)).orEmpty()
                    val attrStart = b.getShort(ext + 8).toInt() and 0xFFFF
                    val attrSize = b.getShort(ext + 10).toInt() and 0xFFFF
                    val attrCount = b.getShort(ext + 12).toInt() and 0xFFFF
                    val attributes = mutableMapOf<String, Value>()
                    repeat(attrCount) { i ->
                        val a = ext + attrStart + i * attrSize
                        val nameIndex = b.getInt(a + 4)
                        val raw = b.getInt(a + 8)
                        val dataType = b.get(a + 15).toInt() and 0xFF
                        val value = b.getInt(a + 16)
                        val attrName = FRAMEWORK_ATTRIBUTES[resourceIds.getOrNull(nameIndex)] ?: pool.get(nameIndex).orEmpty()
                        attributes[attrName] = Value(dataType, value, if (raw >= 0) pool.get(raw) else null)
                    }
                    elements += XmlElement(name, attributes)
                }
                // Closing tags matter for nesting, such as a vector's groups. They're listed as "/name".
                RES_XML_END_ELEMENT -> {
                    val pool = strings ?: break
                    val ext = p + (b.getShort(p + 2).toInt() and 0xFFFF)
                    elements += XmlElement("/" + pool.get(b.getInt(ext + 4)).orEmpty(), emptyMap())
                }
            }
            p += size
        }
        return elements
    }

    private val FRAMEWORK_ATTRIBUTES = mapOf(
        0x01010001 to "label",
        0x01010002 to "icon",
        0x0101052c to "roundIcon",
        0x01010199 to "drawable",
    )

    // ---- Resource table ----

    /** One value of a resource in one configuration. Only screen density matters here. */
    data class ResourceValue(val density: Int, val value: Value)

    /**
     * The resource table, read once. [values] gives every configuration's value for an id, following nothing; use
     * [resolve] to follow references, such as a mipmap pointing to a drawable.
     */
    class ResourceTable internal constructor(private val entries: Map<Int, List<ResourceValue>>) {
        fun values(id: Int): List<ResourceValue> = entries[id].orEmpty()

        /** Values of [id] with references followed, so each is a file, a colour or a string. */
        fun resolve(id: Int, depth: Int = 0): List<ResourceValue> {
            if (depth > 6) return emptyList()
            return values(id).flatMap { rv ->
                if (rv.value.isReference && rv.value.data != 0) resolve(rv.value.data, depth + 1).map { it.copy(density = maxOf(it.density, rv.density)) } else listOf(rv)
            }
        }

        /** The first literal string for [id], such as an app's name in its default language. */
        fun string(id: Int): String? = resolve(id).firstOrNull { it.value.type == TYPE_STRING }?.value?.string
    }

    fun parseResourceTable(data: ByteArray): ResourceTable {
        val b = le(data)
        require(b.getShort(0).toInt() and 0xFFFF == RES_TABLE) { "Not a resource table" }
        val entries = HashMap<Int, MutableList<ResourceValue>>()
        var globalStrings: StringPool? = null
        var p = b.getShort(2).toInt() and 0xFFFF
        while (p + 8 <= data.size) {
            val type = b.getShort(p).toInt() and 0xFFFF
            val size = b.getInt(p + 4)
            if (size <= 0) break
            when (type) {
                RES_STRING_POOL -> globalStrings = StringPool(b, p)
                RES_TABLE_PACKAGE -> globalStrings?.let { parsePackage(b, p, size, it, entries) }
            }
            p += size
        }
        return ResourceTable(entries)
    }

    private fun parsePackage(b: ByteBuffer, start: Int, size: Int, strings: StringPool, out: MutableMap<Int, MutableList<ResourceValue>>) {
        val packageId = b.getInt(start + 8)
        val headerSize = b.getShort(start + 2).toInt() and 0xFFFF
        var p = start + headerSize
        val end = start + size
        while (p + 8 <= end) {
            val type = b.getShort(p).toInt() and 0xFFFF
            val chunkSize = b.getInt(p + 4)
            if (chunkSize <= 0) break
            if (type == RES_TABLE_TYPE) parseType(b, p, packageId, strings, out)
            p += chunkSize
        }
    }

    private const val FLAG_SPARSE = 0x01
    private const val FLAG_OFFSET16 = 0x02
    private const val ENTRY_COMPLEX = 0x0001
    private const val ENTRY_COMPACT = 0x0008
    private const val NO_ENTRY = -1

    private fun parseType(b: ByteBuffer, start: Int, packageId: Int, strings: StringPool, out: MutableMap<Int, MutableList<ResourceValue>>) {
        val headerSize = b.getShort(start + 2).toInt() and 0xFFFF
        val typeId = b.get(start + 8).toInt() and 0xFF
        val flags = b.get(start + 9).toInt() and 0xFF
        val entryCount = b.getInt(start + 12)
        val entriesStart = start + b.getInt(start + 16)
        val config = start + 20
        // ResTable_config: size, imsi (mcc, mnc), locale, then orientation, touchscreen and density.
        val density = if ((b.getInt(config)) >= 16) b.getShort(config + 14).toInt() and 0xFFFF else 0
        val offsets = start + headerSize
        fun entryAt(index: Int, offset: Int) {
            val e = entriesStart + offset
            val entryFlags = b.getShort(e + 2).toInt() and 0xFFFF
            val value = when {
                entryFlags and ENTRY_COMPACT != 0 -> Value(entryFlags ushr 8, b.getInt(e + 4))
                entryFlags and ENTRY_COMPLEX != 0 -> return
                else -> {
                    val v = e + (b.getShort(e).toInt() and 0xFFFF)
                    Value(b.get(v + 3).toInt() and 0xFF, b.getInt(v + 4))
                }
            }
            val resolved = if (value.type == TYPE_STRING) value.copy(string = strings.get(value.data)) else value
            val id = (packageId shl 24) or (typeId shl 16) or index
            out.getOrPut(id) { mutableListOf() } += ResourceValue(density, resolved)
        }
        when {
            flags and FLAG_SPARSE != 0 -> repeat(entryCount) { i ->
                val index = b.getShort(offsets + i * 4).toInt() and 0xFFFF
                val offset = (b.getShort(offsets + i * 4 + 2).toInt() and 0xFFFF) * 4
                entryAt(index, offset)
            }
            flags and FLAG_OFFSET16 != 0 -> repeat(entryCount) { i ->
                val offset = b.getShort(offsets + i * 2).toInt() and 0xFFFF
                if (offset != 0xFFFF) entryAt(i, offset * 4)
            }
            else -> repeat(entryCount) { i ->
                val offset = b.getInt(offsets + i * 4)
                if (offset != NO_ENTRY) entryAt(i, offset)
            }
        }
    }

    // ---- Choosing the icon ----

    /** How an icon is drawn: one picture, or a background and a foreground layer as Android 8 introduced. */
    sealed interface Icon {
        data class Picture(val file: String) : Icon
        data class Vector(val file: String) : Icon
        data class Adaptive(val background: Layer, val foreground: Layer, val file: String) : Icon
    }

    sealed interface Layer {
        data class Picture(val file: String) : Layer
        data class Vector(val file: String) : Layer
        data class Color(val argb: Int) : Layer
        data object Unknown : Layer
    }

    // ---- Vector drawables ----

    /** One `<path>`: SVG path data in the vector's own coordinates, moved by [matrix] (a, b, c, d, e, f as in SVG). */
    data class VectorPath(val data: String, val fill: Int?, val stroke: Int?, val strokeWidth: Float, val evenOdd: Boolean, val matrix: List<Float>)

    data class VectorShape(val viewportWidth: Float, val viewportHeight: Float, val paths: List<VectorPath>)

    private fun Value.asFloat(): Float? = when (type) {
        TYPE_FLOAT -> Float.fromBits(data)
        TYPE_DIMENSION -> (data shr 8).toFloat() * RADIX_MULTS[(data shr 4) and 3]
        TYPE_INT_DEC -> data.toFloat()
        else -> string?.toFloatOrNull()
    }

    private val RADIX_MULTS = floatArrayOf(1f / (1 shl 0), 1f / (1 shl 7), 1f / (1 shl 15), 1f / (1 shl 23))

    private fun multiply(m: List<Float>, n: List<Float>): List<Float> = listOf(
        m[0] * n[0] + m[2] * n[1], m[1] * n[0] + m[3] * n[1],
        m[0] * n[2] + m[2] * n[3], m[1] * n[2] + m[3] * n[3],
        m[0] * n[4] + m[2] * n[5] + m[4], m[1] * n[4] + m[3] * n[5] + m[5],
    )

    /**
     * A vector drawable's paths, with each group's translation, scale and rotation applied about its pivot, the way
     * Android applies them. Colours that point elsewhere are followed through the resource table, and a colour state
     * list or gradient gives its first colour. Returns null for anything that isn't a vector.
     */
    suspend fun parseVector(xml: ByteArray, table: ResourceTable?, readXml: suspend (String) -> ByteArray?): VectorShape? {
        val elements = runCatching { parseXml(xml) }.getOrNull() ?: return null
        val root = elements.firstOrNull() ?: return null
        if (root.name != "vector") return null
        val width = root.attributes["viewportWidth"]?.asFloat() ?: return null
        val height = root.attributes["viewportHeight"]?.asFloat() ?: return null
        val identity = listOf(1f, 0f, 0f, 1f, 0f, 0f)
        val stack = ArrayDeque<List<Float>>().apply { addLast(identity) }
        val paths = mutableListOf<VectorPath>()

        suspend fun color(value: Value?, depth: Int = 0): Int? {
            if (value == null || depth > 4) return null
            if (value.isColor) return if (value.type == 0x1d || value.type == 0x1f) value.data or 0xFF000000.toInt() else value.data
            if (!value.isReference || table == null) return null
            val resolved = table.resolve(value.data)
            resolved.firstOrNull { it.value.isColor }?.let { return color(it.value, depth + 1) }
            val file = bestXml(resolved) ?: return null
            val inner = readXml(file)?.let { runCatching { parseXml(it) }.getOrNull() } ?: return null
            val first = inner.firstOrNull { it.name == "item" && it.attributes["color"] != null }?.attributes?.get("color")
                ?: inner.firstOrNull { it.name == "gradient" }?.attributes?.get("startColor")
            return color(first, depth + 1)
        }

        for (element in elements.drop(1)) {
            when (element.name) {
                "group" -> {
                    val a = element.attributes
                    val px = a["pivotX"]?.asFloat() ?: 0f
                    val py = a["pivotY"]?.asFloat() ?: 0f
                    val sx = a["scaleX"]?.asFloat() ?: 1f
                    val sy = a["scaleY"]?.asFloat() ?: 1f
                    val r = Math.toRadians((a["rotation"]?.asFloat() ?: 0f).toDouble())
                    val tx = a["translateX"]?.asFloat() ?: 0f
                    val ty = a["translateY"]?.asFloat() ?: 0f
                    val cos = kotlin.math.cos(r).toFloat()
                    val sin = kotlin.math.sin(r).toFloat()
                    // T(pivot + translate) · R · S · T(-pivot)
                    val local = multiply(
                        multiply(listOf(1f, 0f, 0f, 1f, px + tx, py + ty), listOf(cos, sin, -sin, cos, 0f, 0f)),
                        multiply(listOf(sx, 0f, 0f, sy, 0f, 0f), listOf(1f, 0f, 0f, 1f, -px, -py)),
                    )
                    stack.addLast(multiply(stack.last(), local))
                }
                "/group" -> if (stack.size > 1) stack.removeLast()
                "path" -> {
                    val a = element.attributes
                    val data = a["pathData"]?.string ?: continue
                    val alpha = a["fillAlpha"]?.asFloat() ?: 1f
                    val fill = color(a["fillColor"])?.let { c -> (((c ushr 24) * alpha).toInt().coerceIn(0, 255) shl 24) or (c and 0xFFFFFF) }
                    val stroke = color(a["strokeColor"])
                    paths += VectorPath(data, fill, stroke, a["strokeWidth"]?.asFloat() ?: 0f, a["fillType"]?.data == 1, stack.last())
                }
            }
        }
        return VectorShape(width, height, paths)
    }

    private val PICTURE = Regex("""\.(png|webp|jpg|jpeg)$""", RegexOption.IGNORE_CASE)

    /** The largest picture among [values], preferring real densities to "any" and "none". */
    fun bestPicture(values: List<ResourceValue>): String? =
        values.filter { it.value.type == TYPE_STRING && it.value.string?.contains(PICTURE) == true }
            .maxByOrNull { if (it.density in 1..0xFFFD) it.density else 1 }?.value?.string

    fun bestXml(values: List<ResourceValue>): String? =
        values.firstOrNull { it.value.type == TYPE_STRING && it.value.string?.endsWith(".xml") == true }?.value?.string

    /** A layer of an adaptive icon: a picture, a colour, or something only Android can draw, such as a vector. */
    fun layer(value: Value?, table: ResourceTable): Layer = when {
        value == null -> Layer.Unknown
        value.isColor -> Layer.Color(value.data)
        value.isReference -> {
            val resolved = table.resolve(value.data)
            bestPicture(resolved)?.let { Layer.Picture(it) }
                ?: resolved.firstOrNull { it.value.isColor }?.let { Layer.Color(it.value.data) }
                ?: bestXml(resolved)?.let { Layer.Vector(it) }
                ?: Layer.Unknown
        }
        else -> Layer.Unknown
    }

    /** The manifest's icon and label references, preferring the round icon only when there's no plain one. */
    data class ManifestIcon(val icon: Int?, val label: Value?)

    fun manifestIcon(manifest: ByteArray): ManifestIcon {
        val app = parseXml(manifest).firstOrNull { it.name == "application" } ?: return ManifestIcon(null, null)
        val icon = app.attributes["icon"]?.takeIf { it.isReference }?.data ?: app.attributes["roundIcon"]?.takeIf { it.isReference }?.data
        return ManifestIcon(icon, app.attributes["label"])
    }

    /** Decides how the icon at [iconId] is drawn, or null when it can't be drawn without Android. */
    suspend fun chooseIcon(iconId: Int, table: ResourceTable, readXml: suspend (String) -> ByteArray?): Icon? {
        val values = table.resolve(iconId)
        bestPicture(values)?.let { return Icon.Picture(it) }
        val xml = bestXml(values) ?: return null
        val elements = readXml(xml)?.let { runCatching { parseXml(it) }.getOrNull() } ?: return null
        if (elements.firstOrNull()?.name == "vector") return Icon.Vector(xml)
        if (elements.firstOrNull()?.name != "adaptive-icon") return null
        val background = layer(elements.firstOrNull { it.name == "background" }?.attributes?.get("drawable"), table)
        val foreground = layer(elements.firstOrNull { it.name == "foreground" }?.attributes?.get("drawable"), table)
        return if (foreground is Layer.Unknown && background is Layer.Unknown) null else Icon.Adaptive(background, foreground, xml)
    }
}
