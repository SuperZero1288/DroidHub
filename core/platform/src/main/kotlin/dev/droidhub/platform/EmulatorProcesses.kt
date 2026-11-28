package dev.droidhub.platform

import kotlin.io.path.Path
import kotlin.io.path.name

/** A running Android Emulator program. Without a readable command line, [avdName] is unknown. */
data class EmulatorProcess(val pid: Long, val name: String, val avdName: String?)

/** Emulators known to belong to no listed device ([named]), and ones that can't be told apart ([unidentified]). */
data class UnlistedEmulators(val named: List<EmulatorProcess>, val unidentified: List<EmulatorProcess>)

object EmulatorProcesses {
    private val avdArgument = Regex("""(?:^|\s)-avd\s+(?:"([^"]+)"|(\S+))""")

    fun avdNameIn(commandLine: String): String? =
        avdArgument.find(commandLine)?.let { match -> match.groupValues[1].ifEmpty { match.groupValues[2] } }

    /**
     * Only the emulator's own programs: other software might also be called "emulator". Both separators count, since a
     * path with backslashes is a single name to the JVM on macOS and Linux.
     */
    fun isEmulatorProgram(path: String): Boolean {
        val parts = path.split('/', '\\').filter { it.isNotEmpty() }
        val name = parts.lastOrNull()?.lowercase() ?: return false
        val folder = parts.getOrNull(parts.size - 2)
        return name.startsWith("qemu-system-") || (name.removeSuffix(".exe") == "emulator" && folder.equals("emulator", ignoreCase = true))
    }

    /** Plain QEMU is a different engine: without `-avd` in a command line that can be read, it isn't one of these. */
    fun running(commandLineOf: (ProcessHandle) -> String? = { it.info().commandLine().orElse(null) }): List<EmulatorProcess> =
        ProcessHandle.allProcesses().use { processes ->
            processes.toList().mapNotNull { process ->
                val program = process.info().command().orElse(null)?.takeIf(::isEmulatorProgram) ?: return@mapNotNull null
                val commandLine = commandLineOf(process)
                val avd = commandLine?.let(::avdNameIn)
                if (commandLine != null && avd == null) null else EmulatorProcess(process.pid(), Path(program).name, avd)
            }
        }

    /**
     * The emulators none of [listedAvdNames] accounts for. A process whose AVD couldn't be read might be one of them, so it
     * only counts when no listed device is [anyListedActive]: "not in the list" has to be something actually known.
     */
    fun unlisted(processes: List<EmulatorProcess>, listedAvdNames: Set<String>, anyListedActive: Boolean): UnlistedEmulators =
        UnlistedEmulators(
            named = processes.filter { it.avdName != null && it.avdName !in listedAvdNames },
            unidentified = if (anyListedActive) emptyList() else processes.filter { it.avdName == null },
        )

    /** Ends the process and whatever it started, without giving it a chance to refuse. */
    fun kill(pid: Long) {
        ProcessHandle.of(pid).ifPresent { process ->
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        }
    }

    fun isAlive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
}
