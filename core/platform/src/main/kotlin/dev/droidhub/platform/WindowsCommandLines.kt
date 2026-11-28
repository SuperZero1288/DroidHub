package dev.droidhub.platform

import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Windows doesn't give the JVM other processes' command lines, so WMI is asked for them through PowerShell.
 *
 * The script travels encoded because a double quote in an ordinary argument doesn't survive the trip through
 * ProcessBuilder. A process's command line never changes, so each one is only asked for once.
 */
internal class WindowsCommandLines(private val wmiFilter: String = EMULATOR_PROGRAMS) {
    private val known = ConcurrentHashMap<Long, String>()

    /** Those of [pids] whose command line could be read. Asks WMI only when there's one it hasn't seen. */
    suspend fun of(pids: Collection<Long>): Map<Long, String> {
        known.keys.retainAll(pids.toSet())
        if (pids.any { !known.containsKey(it) }) read()?.let { lines -> known.putAll(lines.filterKeys { it in pids }) }
        return known.toMap()
    }

    /** Every matching process's command line, or null if PowerShell couldn't say. */
    suspend fun read(): Map<Long, String>? = query().takeIf { it.isSuccess }?.let { parse(it.stdout) }

    /**
     * The query itself, with its exit code and error output, so a failure can say why. A first PowerShell start with
     * WMI can take well over ten seconds on a slow or busy PC, so it's given half a minute.
     */
    suspend fun query(): ExecResult {
        val script = "[Console]::OutputEncoding=[Text.Encoding]::UTF8; " +
            "Get-CimInstance Win32_Process -Filter \"$wmiFilter\" | " +
            "ForEach-Object { [string]\$_.ProcessId + [char]9 + \$_.CommandLine }"
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        return Exec.run(
            listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded),
            timeoutMillis = 30_000,
            charset = Charsets.UTF_8,
        )
    }

    companion object {
        const val EMULATOR_PROGRAMS = "Name LIKE 'qemu-system%' OR Name='emulator.exe'"

        /** Lines of a process ID, a tab and its command line. Another user's process comes back with none: that's unknown, not empty. */
        fun parse(output: String): Map<Long, String> =
            output.removePrefix("﻿").lineSequence().mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) return@mapNotNull null
                val commandLine = line.substring(tab + 1).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                line.substring(0, tab).trim().toLongOrNull()?.let { it to commandLine }
            }.toMap()
    }
}
