package dev.droidhub.adb

enum class LogLevel(val code: Char) {
    VERBOSE('V'), DEBUG('D'), INFO('I'), WARN('W'), ERROR('E'), FATAL('F');

    companion object {
        fun fromCode(c: Char): LogLevel? = entries.firstOrNull { it.code == c }
    }
}

data class LogEntry(
    val sequence: Long,
    val timestamp: String,
    val pid: String,
    val tid: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val raw: String,
)

data class LogFilter(
    val minLevel: LogLevel = LogLevel.VERBOSE,
    val keyword: String = "",
    val pids: Set<String>? = null,
) {
    fun matches(e: LogEntry): Boolean {
        if (e.level.ordinal < minLevel.ordinal) return false
        if (pids != null && e.pid !in pids) return false
        if (keyword.isNotEmpty() &&
            !e.message.contains(keyword, ignoreCase = true) &&
            !e.tag.contains(keyword, ignoreCase = true)
        ) return false
        return true
    }
}

object LogcatParser {
    // "01-15 12:34:56.789  1234  5678 I Tag     : message"
    private val threadTime = Regex("""^(\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+)\s+([VDIWEF])\s+(.*?)\s*:\s?(.*)$""")

    fun parse(line: String, sequence: Long): LogEntry? {
        val m = threadTime.matchEntire(line) ?: return null
        val (time, pid, tid, level, tag, message) = m.destructured
        return LogEntry(sequence, time, pid, tid, LogLevel.fromCode(level[0]) ?: LogLevel.INFO, tag, message, line)
    }
}

/** Bounded buffer so a chatty device can't grow memory without limit. */
class LogBuffer(private val capacity: Int = 50_000) {
    private val entries = ArrayDeque<LogEntry>()

    @Synchronized
    fun add(e: LogEntry) {
        entries.addLast(e)
        while (entries.size > capacity) entries.removeFirst()
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun snapshot(filter: LogFilter? = null): List<LogEntry> =
        if (filter == null) entries.toList() else entries.filter(filter::matches)

    @get:Synchronized
    val size: Int get() = entries.size
}
