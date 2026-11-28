package dev.droidhub.platform

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.asSequence

internal interface RestartManagerApi : Library {
    fun RmStartSession(session: IntByReference, flags: Int, key: CharArray): Int
    fun RmEndSession(session: Int): Int
    fun RmRegisterResources(session: Int, fileCount: Int, files: Array<WString>, appCount: Int, apps: Pointer?, serviceCount: Int, services: Array<WString>?): Int
    fun RmGetList(session: Int, needed: IntByReference, count: IntByReference, info: Pointer?, reasons: IntByReference): Int
}

/**
 * Windows' own answer to "who has these files open", the same service installers use. It asks about files rather than
 * folders, so a process that only has the folder itself open, such as a terminal working in it, isn't found.
 */
internal object WindowsRestartManager {
    private const val ERROR_MORE_DATA = 234
    private const val SESSION_KEY_CHARS = 33

    // RM_PROCESS_INFO: RM_UNIQUE_PROCESS (12 bytes), then the application's name as 256 wide characters, and more.
    private const val RECORD_BYTES = 668L
    private const val NAME_OFFSET = 12L

    private const val MAX_FILES = 50_000L

    fun processesUsing(folder: Path): List<ProcessInUse> {
        val files = Files.walk(folder).use { paths ->
            paths.asSequence().filter { Files.isRegularFile(it) }.take(MAX_FILES.toInt()).map { WString(it.toAbsolutePath().toString()) }.toList()
        }
        if (files.isEmpty()) return emptyList()
        val api = Native.load("rstrtmgr", RestartManagerApi::class.java)
        val session = IntByReference()
        check(api.RmStartSession(session, 0, CharArray(SESSION_KEY_CHARS)) == 0) { "RmStartSession failed" }
        try {
            check(api.RmRegisterResources(session.value, files.size, files.toTypedArray(), 0, null, 0, null) == 0) { "RmRegisterResources failed" }
            val needed = IntByReference()
            val count = IntByReference(0)
            val reasons = IntByReference()
            val first = api.RmGetList(session.value, needed, count, null, reasons)
            if (first == 0 || needed.value == 0) return emptyList()
            check(first == ERROR_MORE_DATA) { "RmGetList failed: $first" }
            // A process can appear between the two calls, so the list has room to spare.
            val capacity = needed.value + 8
            val memory = Memory(capacity * RECORD_BYTES).apply { clear() }
            count.value = capacity
            check(api.RmGetList(session.value, needed, count, memory, reasons) == 0) { "RmGetList failed" }
            return (0 until count.value).map { i ->
                val record = i * RECORD_BYTES
                val pid = memory.getInt(record).toLong() and 0xFFFFFFFFL
                ProcessInUse(pid, memory.getWideString(record + NAME_OFFSET), FolderUsage.commandOf(pid))
            }
        } finally {
            api.RmEndSession(session.value)
        }
    }
}
