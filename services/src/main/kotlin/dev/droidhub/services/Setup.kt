package dev.droidhub.services

import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.catalog.emulatorMeeting
import dev.droidhub.catalog.latestStable
import dev.droidhub.model.Revisions
import dev.droidhub.platform.AppInstallStep
import dev.droidhub.platform.AppInstaller
import dev.droidhub.platform.AppStillRunningException
import dev.droidhub.platform.Archives
import dev.droidhub.platform.ProcessInUse
import dev.droidhub.platform.QemuSetupAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.nio.file.Path

/** What the setup can put on this PC. Each is offered the same way, whether it's there already or not. */
enum class SetupItem { APP, EMULATOR, PLATFORM_TOOLS, QEMU }

enum class ItemState {
    CHECKING,
    NOT_INSTALLED,
    INSTALLED,
    UPDATE_AVAILABLE,

    /** Installed, but whether it's the latest can't be told, such as offline. */
    INSTALLED_UNKNOWN,

    /** What's installed is newer than what this setup brings. */
    NEWER_INSTALLED,

    /** Not installed, and nothing to install it from right now. */
    UNAVAILABLE,
}

data class ItemStatus(
    val item: SetupItem,
    val state: ItemState,
    val installedVersion: String? = null,
    val latestVersion: String? = null,
    /** The SDK package to install, for the SDK's tools. */
    val tool: SdkToolPackage? = null,
    /** Why it can't be installed here, when that's the case. */
    val noteJa: String? = null,
    val noteEn: String? = null,
)

/** Compares what's installed with what's offered. Pure, so every row decides the same way. */
object SetupStates {
    fun of(present: Boolean, installed: String?, latest: String?, checking: Boolean): ItemState = when {
        !present && latest != null -> ItemState.NOT_INSTALLED
        !present -> if (checking) ItemState.CHECKING else ItemState.UNAVAILABLE
        latest == null -> if (checking) ItemState.CHECKING else ItemState.INSTALLED_UNKNOWN
        installed == null -> ItemState.INSTALLED_UNKNOWN
        else -> when {
            Revisions.isOlder(installed, latest) == true -> ItemState.UPDATE_AVAILABLE
            Revisions.isOlder(latest, installed) == true -> ItemState.NEWER_INSTALLED
            Revisions.isOlder(installed, latest) == false -> ItemState.INSTALLED
            else -> ItemState.INSTALLED_UNKNOWN
        }
    }

    /** The SDK's tools and QEMU, as they stand in [lab] right now. */
    fun tools(lab: DroidHub): List<ItemStatus> {
        val catalog = lab.catalog.value
        val checking = catalog.refreshing || catalog.snapshot.tools.isEmpty() && catalog.error == null
        fun sdkTool(item: SetupItem, path: String, latest: SdkToolPackage?): ItemStatus {
            val installed = lab.images.installedToolRevision(path)
            val present = installed != null || lab.sdkToolExists(path)
            return ItemStatus(item, of(present, installed, latest?.revision, checking), installed, latest?.revision, latest)
        }
        val tools = catalog.snapshot.tools
        return listOf(
            sdkTool(SetupItem.EMULATOR, "emulator", tools.emulatorMeeting(null)),
            sdkTool(SetupItem.PLATFORM_TOOLS, "platform-tools", tools.latestStable("platform-tools")),
            qemu(lab),
        )
    }

    private fun qemu(lab: DroidHub): ItemStatus {
        val q = lab.qemuSetup.state.value
        val detected = q.verification != null || q.plan != null || q.planError != null
        val canRun = q.plan?.available == true
        val state = when {
            !detected -> ItemState.CHECKING
            !q.installed -> if (canRun) ItemState.NOT_INSTALLED else ItemState.UNAVAILABLE
            q.updateAvailable && canRun -> ItemState.UPDATE_AVAILABLE
            q.upToDate -> ItemState.INSTALLED
            else -> ItemState.INSTALLED_UNKNOWN
        }
        return ItemStatus(
            SetupItem.QEMU, state, q.verification?.version, q.latest?.version,
            noteJa = (q.plan?.noteJa ?: q.planError).takeIf { !canRun }, noteEn = (q.plan?.noteEn ?: q.planError).takeIf { !canRun },
        )
    }
}

enum class RunPhase { WAITING, RUNNING, DONE, FAILED }

data class ItemRun(
    val phase: RunPhase,
    val step: AppInstallStep? = null,
    val fraction: Float? = null,
    val error: String? = null,
    /** What has to be closed first, when that's why it failed. */
    val blockedBy: List<ProcessInUse> = emptyList(),
)

/**
 * Puts the chosen items on this PC one after another. One failing doesn't stop the others: they don't depend on each
 * other, and the row shows what went wrong. Terms are accepted before this starts, in the user's own dialog.
 */
class SetupRunner(
    private val lab: DroidHub,
    private val installer: AppInstaller?,
    /** The app to install, which is the copy this setup is running from. */
    private val payload: Path?,
    private val version: String,
) {
    private val _runs = MutableStateFlow<Map<SetupItem, ItemRun>>(emptyMap())
    val runs: StateFlow<Map<SetupItem, ItemRun>> = _runs.asStateFlow()

    val busy: Boolean get() = _runs.value.values.any { it.phase == RunPhase.RUNNING || it.phase == RunPhase.WAITING }

    suspend fun run(items: List<SetupItem>, tools: Map<SetupItem, SdkToolPackage>, qemuAction: QemuSetupAction?, desktopShortcut: Boolean) {
        _runs.update { current -> current + items.associateWith { ItemRun(RunPhase.WAITING) } }
        for (item in items) {
            set(item, ItemRun(RunPhase.RUNNING))
            val outcome = try {
                when (item) {
                    SetupItem.APP -> installApp(desktopShortcut)
                    SetupItem.EMULATOR, SetupItem.PLATFORM_TOOLS -> lab.images.installToolAndWait(requireNotNull(tools[item]) { "Nothing to install for $item" })
                    SetupItem.QEMU -> installQemu(qemuAction ?: QemuSetupAction.INSTALL)
                }
                ItemRun(RunPhase.DONE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppStillRunningException) {
                ItemRun(RunPhase.FAILED, error = e.message, blockedBy = e.processes)
            } catch (e: Exception) {
                lab.log.error("Setup", "Installing $item failed", e)
                ItemRun(RunPhase.FAILED, error = e.message ?: e.javaClass.simpleName)
            }
            set(item, outcome)
        }
        lab.images.rescan()
        lab.devices.refreshEngines()
        lab.qemuSetup.refresh()
    }

    fun forget(item: SetupItem) = _runs.update { it - item }

    private suspend fun installApp(desktopShortcut: Boolean) {
        val installer = requireNotNull(installer) { "This OS installs DroidHub with its own package format" }
        val from = requireNotNull(payload) { "This copy of DroidHub isn't a setup" }
        installer.install(from, version, desktopShortcut) { step, fraction -> set(SetupItem.APP, ItemRun(RunPhase.RUNNING, step, fraction)) }
    }

    /** QEMU's installer is the OS's own: its flow reports on its own card, and this waits for it to end. */
    private suspend fun installQemu(action: QemuSetupAction) {
        lab.qemuSetup.dismissResult()
        lab.qemuSetup.start(action)
        val end = lab.qemuSetup.state.first { !it.busy }
        end.diagnosis?.let { throw IllegalStateException(it.titleEn) }
    }

    private fun set(item: SetupItem, run: ItemRun) = _runs.update { it + (item to run) }
}

/** DroidHub's own data: settings, devices, images, downloads and logs. Never the Android SDK, which other tools share. */
fun DroidHub.ownDataFolders(): List<Path> {
    val l = backend.locations
    return (listOf(l.data, l.config, l.cache, l.logs) + backend.launchPathFolders()).distinct()
}

/** Removes [ownDataFolders]. Links inside them are removed without touching what they lead to. */
fun DroidHub.removeOwnData() {
    ownDataFolders().forEach { folder -> Archives.deleteRecursively(folder) }
}

internal fun DroidHub.sdkToolExists(path: String): Boolean = paths.toolDir(path).toFile().isDirectory
