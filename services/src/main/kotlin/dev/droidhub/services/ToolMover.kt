package dev.droidhub.services

import dev.droidhub.platform.Archives
import dev.droidhub.platform.FolderUsage
import dev.droidhub.platform.ProcessInUse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

/** A tool's files can't be moved while one of its programs runs. */
class ToolInUseException(val processes: List<ProcessInUse>) : IOException("The tool is in use")

/** What's being moved, and how far it has got. */
data class MoveProgress(val item: SetupItem, val fraction: Float? = null, val error: String? = null, val processes: List<ProcessInUse> = emptyList()) {
    val running: Boolean get() = error == null && processes.isEmpty()
}

/**
 * Puts an installed Emulator or Platform-Tools in another folder, and records that folder so everything that runs
 * them finds them there. QEMU is moved by its own installer instead (see [QemuSetupService.relocate]).
 */
class ToolMover(private val lab: DroidHub) {
    private val _progress = MutableStateFlow<MoveProgress?>(null)
    val progress: StateFlow<MoveProgress?> = _progress.asStateFlow()

    fun currentLocation(item: SetupItem): Path? = when (item) {
        SetupItem.EMULATOR -> lab.paths.toolDir("emulator")
        SetupItem.PLATFORM_TOOLS -> lab.paths.toolDir("platform-tools")
        SetupItem.QEMU -> lab.paths.qemuDir ?: lab.qemuSetup.installedLocation()
        SetupItem.APP -> null
    }

    /** The folder an item goes into when it's installed, before anything is there. */
    fun installLocation(item: SetupItem): Path? = currentLocation(item)

    /** Before installing: where [item] should go. Nothing is moved, since nothing is there yet. */
    fun setInstallLocation(item: SetupItem, folder: Path?) {
        lab.updateSettings { s ->
            s.copy(
                storage = when (item) {
                    SetupItem.EMULATOR -> s.storage.copy(emulator = folder?.toString())
                    SetupItem.PLATFORM_TOOLS -> s.storage.copy(platformTools = folder?.toString())
                    SetupItem.QEMU -> s.storage.copy(qemu = folder?.toString())
                    SetupItem.APP -> s.storage
                },
            )
        }
    }

    /** Moves an installed Emulator or Platform-Tools to [target]. Their default place in the SDK clears the setting. */
    suspend fun move(item: SetupItem, target: Path) {
        require(item == SetupItem.EMULATOR || item == SetupItem.PLATFORM_TOOLS) { "$item isn't moved by copying" }
        val path = if (item == SetupItem.EMULATOR) "emulator" else "platform-tools"
        val source = lab.paths.toolDir(path)
        _progress.value = MoveProgress(item, 0f)
        try {
            if (!source.isDirectory()) throw IOException("$source doesn't exist")
            if (target.toAbsolutePath().normalize() == source.toAbsolutePath().normalize()) {
                _progress.value = null
                return
            }
            if (target.exists() && target.isDirectory() && target.listDirectoryEntries().isNotEmpty()) throw IOException("$target isn't empty")
            when (item) {
                SetupItem.EMULATOR -> {
                    val running = lab.backend.emulatorProcesses().map { ProcessInUse(it.pid, it.name) }
                    if (running.isNotEmpty() || lab.devices.runningCount() > 0) throw ToolInUseException(running)
                }
                else -> {
                    // adb keeps a server running from its folder. It's stopped first, and comes back with the next command.
                    runCatching { lab.adbClient.killServer() }
                    repeat(20) { if (FolderUsage.runningFrom(source).isEmpty()) return@repeat; delay(250) }
                    FolderUsage.runningFrom(source).takeIf { it.isNotEmpty() }?.let { throw ToolInUseException(it) }
                }
            }
            withContext(Dispatchers.IO) { Archives.moveTree(source, target) { f -> _progress.value = MoveProgress(item, f) } }
            val default = lab.paths.sdk.resolve(path).toAbsolutePath().normalize()
            setInstallLocation(item, target.takeIf { it.toAbsolutePath().normalize() != default })
            lab.devices.refreshEngines()
            lab.adb.refresh()
            _progress.value = null
        } catch (e: ToolInUseException) {
            _progress.value = MoveProgress(item, error = e.message, processes = e.processes)
        } catch (e: Exception) {
            lab.log.error("Move", "Moving $item to $target failed", e)
            _progress.value = MoveProgress(item, error = e.message ?: e.javaClass.simpleName)
        }
    }

    fun dismiss() {
        _progress.value = null
    }
}
