package dev.droidhub.services

import dev.droidhub.adb.AdbClient
import dev.droidhub.adb.AdbDevice
import dev.droidhub.adb.LogBuffer
import dev.droidhub.adb.LogEntry
import dev.droidhub.adb.LogFilter
import dev.droidhub.adb.LogcatParser
import dev.droidhub.platform.ManagedProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

data class AdbState(
    val path: Path? = null,
    val version: String? = null,
    val serverRunning: Boolean = false,
    val devices: List<AdbDevice> = emptyList(),
    val error: String? = null,
    /** AVD name to serial, for each running emulator adb can see. */
    val runningAvds: Map<String, String> = emptyMap(),
)

/**
 * Tracks the adb server. It checks the server's TCP port rather than calling `adb devices`, because that
 * command auto-starts the server and the Stop button would never appear to work.
 */
class AdbService(private val adb: AdbClient, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(AdbState())
    val state: StateFlow<AdbState> = _state.asStateFlow()

    private var poller: Job? = null
    private val avdNameBySerial = mutableMapOf<String, String>()

    fun startPolling() {
        if (poller?.isActive == true) return
        poller = scope.launch {
            refresh()
            while (isActive) {
                delay(3_000)
                refresh()
            }
        }
    }

    suspend fun refresh() {
        val path = adb.resolved
        if (path == null) {
            _state.value = AdbState(error = "adb not found")
            return
        }
        val version = _state.value.version.takeIf { _state.value.path == path } ?: adb.version()
        val running = withContext(Dispatchers.IO) { isServerPortOpen() }
        if (!running) {
            _state.value = AdbState(path, version, serverRunning = false)
            return
        }
        val result = runCatching { adb.devices() }
        val devices = result.getOrDefault(emptyList())
        _state.value = AdbState(path, version, true, devices, result.exceptionOrNull()?.message, runningAvds(devices))
    }

    /** A serial's AVD never changes while it runs, so each is asked once rather than on every poll. */
    private suspend fun runningAvds(devices: List<AdbDevice>): Map<String, String> {
        val online = devices.filter { it.isEmulator && it.isOnline }.map { it.serial }
        avdNameBySerial.keys.retainAll(online.toSet())
        for (serial in online) {
            if (serial !in avdNameBySerial) {
                runCatching { adb.emulatorAvdName(serial) }.getOrNull()?.let { avdNameBySerial[serial] = it }
            }
        }
        return avdNameBySerial.entries.associate { (serial, name) -> name to serial }
    }

    private fun isServerPortOpen(): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", ADB_SERVER_PORT), 400)
            true
        }
    }.getOrDefault(false)

    suspend fun startServer() { adb.startServer(); refresh() }

    suspend fun stopServer() { adb.killServer(); delay(300); refresh() }

    companion object {
        private const val ADB_SERVER_PORT = 5037
    }
}

/** One logcat stream with its buffer. UI reads snapshots on a throttled tick. */
class LogcatSession(private val adb: AdbClient, private val scope: CoroutineScope) {
    val buffer = LogBuffer()
    private val _revision = MutableStateFlow(0L)
    /** Changes whenever content changes; the UI refreshes its filtered view on this signal. */
    val revision: StateFlow<Long> = _revision.asStateFlow()
    private val _serial = MutableStateFlow<String?>(null)
    val serial: StateFlow<String?> = _serial.asStateFlow()

    private var process: ManagedProcess? = null
    private var pump: Job? = null
    private val sequence = AtomicLong()

    fun start(deviceSerial: String) {
        stop()
        buffer.clear()
        val proc = adb.startLogcat(deviceSerial, scope)
        process = proc
        _serial.value = deviceSerial
        pump = scope.launch(Dispatchers.Default) {
            launch {
                while (isActive) {
                    delay(250)
                    _revision.value = sequence.get()
                }
            }
            proc.lines.onEach { line ->
                LogcatParser.parse(line, sequence.incrementAndGet())?.let(buffer::add)
            }.collect()
        }
        scope.launch {
            proc.awaitExit()
            if (process === proc) _serial.value = null
        }
    }

    fun stop() {
        pump?.cancel(); pump = null
        process?.destroy(force = true); process = null
        _serial.value = null
    }

    suspend fun clear() {
        _serial.value?.let { adb.clearLogcat(it) }
        buffer.clear()
        _revision.value = sequence.incrementAndGet()
    }

    fun visible(filter: LogFilter): List<LogEntry> = buffer.snapshot(filter)

    fun save(file: Path, filter: LogFilter) {
        Files.write(file, visible(filter).map { it.raw })
    }
}
