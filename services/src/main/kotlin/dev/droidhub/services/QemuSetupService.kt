package dev.droidhub.services

import dev.droidhub.download.DownloadManager
import dev.droidhub.download.DownloadRequest
import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.engine.qemu.QemuVerification
import dev.droidhub.model.Diagnosis
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.Exec
import dev.droidhub.platform.JsonStore
import dev.droidhub.platform.QemuLatest
import dev.droidhub.platform.QemuProvisioner
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.platform.QemuSetupDiagnostics
import dev.droidhub.platform.QemuSetupPlan
import dev.droidhub.platform.QemuVersions
import dev.droidhub.platform.SetupCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists

/** Download tag for installers. These are handled here, not by the image installer. */
const val QEMU_SETUP_TAG = "qemu-setup"

enum class QemuSetupPhase { IDLE, CHECKING, DOWNLOADING, INSTALLING, VERIFYING, DONE, HANDED_OFF, FAILED }

/** What DroidHub itself installed, used to tell whether a newer release exists. */
@Serializable
data class QemuSetupRecord(val releaseLabel: String? = null, val packageLabel: String? = null, val installedAtMillis: Long = 0)

data class QemuSetupState(
    val phase: QemuSetupPhase = QemuSetupPhase.IDLE,
    val action: QemuSetupAction? = null,
    /** The plan for the next tap, resolved ahead of time so the card can state what will happen. */
    val plan: QemuSetupPlan? = null,
    val planError: String? = null,
    val stepJa: String? = null,
    val stepEn: String? = null,
    val log: List<String> = emptyList(),
    val downloadId: String? = null,
    val verification: QemuVerification? = null,
    val latest: QemuLatest? = null,
    val updateAvailable: Boolean = false,
    /** Only true when a published version could really be compared. Not knowing isn't the same as being current. */
    val upToDate: Boolean = false,
    val record: QemuSetupRecord? = null,
    val diagnosis: Diagnosis? = null,
    /** The step that was running when [phase] became FAILED. */
    val failedPhase: QemuSetupPhase? = null,
) {
    val busy: Boolean get() = phase == QemuSetupPhase.CHECKING || phase == QemuSetupPhase.DOWNLOADING || phase == QemuSetupPhase.INSTALLING || phase == QemuSetupPhase.VERIFYING
    val installed: Boolean get() = verification?.binary != null
}

/**
 * The one-tap flow: choose the right package, download it through the regular manager, run the installer with the
 * OS's own permission prompt, then prove the result works before calling it done.
 */
class QemuSetupService(
    private val provisioner: QemuProvisioner,
    private val downloads: DownloadManager,
    private val downloadDir: () -> Path,
    private val installDir: () -> Path?,
    private val recordFile: Path,
    private val verifier: suspend () -> QemuVerification,
    private val refreshEngines: suspend () -> Unit,
    private val hasRunningQemuDevice: () -> Boolean,
    private val log: AppLog?,
    private val scope: CoroutineScope,
    private val runCommand: suspend (SetupCommand, (String) -> Unit) -> Int = { command, onLine ->
        Exec.stream(command.args, command.env, onLine = onLine)
    },
) {
    private val store = JsonStore(recordFile, QemuSetupRecord.serializer(), { QemuSetupRecord() }, log)
    private val _state = MutableStateFlow(QemuSetupState(record = store.load().takeIf { it.installedAtMillis > 0 }))
    val state: StateFlow<QemuSetupState> = _state.asStateFlow()

    @Volatile private var job: Job? = null

    /** Detects what's installed and what a tap would do. Safe to call at any time, including startup. */
    fun refresh() {
        if (_state.value.busy) return
        scope.launch { detect() }
    }

    private suspend fun detect() {
        val verification = runCatching { verifier() }.getOrNull()
        val installed = verification?.binary != null
        val latest = if (installed) runCatching { provisioner.latest() }.getOrNull() else null
        val nextAction = if (installed) QemuSetupAction.UPDATE else QemuSetupAction.INSTALL
        val plan = runCatching { provisioner.plan(nextAction, installDir()) }
        _state.update {
            val update = updateStatus(latest, verification, it.record)
            it.copy(
                verification = verification,
                latest = latest,
                updateAvailable = update == true,
                upToDate = update == false,
                plan = plan.getOrNull(),
                planError = plan.exceptionOrNull()?.message,
            )
        }
    }

    /** Starts [action]. The OS's own prompts are the confirmation for anything that needs permission. */
    fun start(action: QemuSetupAction) {
        if (_state.value.busy) return
        if (hasRunningQemuDevice()) {
            fail(
                Diagnosis(
                    "QEMU の端末が実行中です", "A QEMU device is running",
                    "実行中の端末を停止してから、もう一度実行してください。",
                    "Stop the running device, then try again.",
                ),
            )
            return
        }
        _state.update { it.copy(phase = QemuSetupPhase.CHECKING, action = action, log = emptyList(), diagnosis = null, downloadId = null, stepJa = "配布元を確認しています", stepEn = "Checking the distributor") }
        job = scope.launch {
            try {
                run(action)
            } catch (e: CancellationException) {
                _state.update { it.copy(phase = QemuSetupPhase.IDLE, stepJa = null, stepEn = null) }
                throw e
            } catch (e: Exception) {
                log?.error("QemuSetup", "Setup failed", e)
                fail(
                    Diagnosis(
                        "QEMU の導入情報を取得できませんでした", "Couldn't get QEMU's setup information",
                        "インターネット接続を確認して、もう一度実行してください。",
                        "Check your internet connection and try again.",
                        e.message,
                    ),
                )
            }
        }
    }

    /**
     * Moves QEMU to [target]: its own uninstaller takes it off where it is, then the official installer puts it in
     * [target]. [setLocation] records the new place in between, so the install goes there. Both steps show on the same
     * card, with the OS's permission prompt for each.
     */
    fun relocate(target: Path, setLocation: (Path) -> Unit) {
        if (_state.value.busy) return
        if (hasRunningQemuDevice()) {
            fail(Diagnosis("QEMU の端末が実行中です", "A QEMU device is running", "実行中の端末を停止してから、もう一度実行してください。", "Stop the running device, then try again."))
            return
        }
        _state.update { it.copy(phase = QemuSetupPhase.CHECKING, action = QemuSetupAction.INSTALL, log = emptyList(), diagnosis = null, downloadId = null, stepJa = "QEMU の移動を準備しています", stepEn = "Getting ready to move QEMU") }
        job = scope.launch {
            try {
                val removal = provisioner.removalCommands()
                if (removal == null) {
                    fail(Diagnosis("この OS では移動できません", "QEMU can't be moved on this OS", "QEMU は OS のパッケージ管理で導入されています。", "QEMU comes from the OS's package manager here."))
                    return@launch
                }
                _state.update { it.copy(phase = QemuSetupPhase.INSTALLING) }
                val lines = mutableListOf<String>()
                for (command in removal) {
                    _state.update { it.copy(stepJa = command.labelJa, stepEn = command.labelEn) }
                    val code = runCommand(command) { line -> lines += line }
                    if (code != 0) {
                        fail(QemuSetupDiagnostics.analyze(lines, code))
                        return@launch
                    }
                }
                setLocation(target)
                run(QemuSetupAction.INSTALL)
            } catch (e: CancellationException) {
                _state.update { it.copy(phase = QemuSetupPhase.IDLE, stepJa = null, stepEn = null) }
                throw e
            } catch (e: Exception) {
                log?.error("QemuSetup", "Moving failed", e)
                fail(Diagnosis("QEMU を移動できませんでした", "QEMU couldn't be moved", "インターネット接続を確認して、もう一度実行してください。", "Check your internet connection and try again.", e.message))
            }
        }
    }

    /** Where QEMU is installed now, as its installer recorded it, where that's known. */
    fun installedLocation(): Path? = provisioner.installedLocation()

    /** Stops the flow. A download in progress is cancelled; an installer already running finishes under the OS's control. */
    fun cancel() {
        _state.value.downloadId?.let(downloads::cancel)
        job?.cancel()
    }

    fun dismissResult() {
        if (!_state.value.busy) _state.update { it.copy(phase = QemuSetupPhase.IDLE, diagnosis = null) }
    }

    private suspend fun run(action: QemuSetupAction) {
        val plan = provisioner.plan(action, installDir())
        _state.update { it.copy(plan = plan, planError = null) }
        if (!plan.available) {
            fail(Diagnosis("この環境では自動で導入できません", "This can't be automated here", plan.noteJa.orEmpty(), plan.noteEn.orEmpty()))
            return
        }
        val file = plan.download?.let { download(plan) ?: return }
        _state.update { it.copy(phase = QemuSetupPhase.INSTALLING) }
        val lines = mutableListOf<String>()
        for (command in plan.commands(file)) {
            _state.update { it.copy(stepJa = command.labelJa, stepEn = command.labelEn) }
            val code = runCommand(command) { line ->
                lines += line
                _state.update { it.copy(log = (it.log + line).takeLast(LOG_LINES)) }
            }
            if (code != 0) {
                log?.warn("QemuSetup", "'${command.args.first()}' exited with $code")
                fail(QemuSetupDiagnostics.analyze(lines, code))
                return
            }
        }
        // The installer has done its work: it goes now, before the result is reported, so "done" never sees it left over.
        if (!plan.finishesOutsideApp) runCatching { file?.deleteIfExists() }
        if (plan.finishesOutsideApp) {
            _state.update { it.copy(phase = QemuSetupPhase.HANDED_OFF, stepJa = null, stepEn = null) }
            return
        }
        verifyInstalled(plan)
    }

    private suspend fun verifyInstalled(plan: QemuSetupPlan) {
        _state.update { it.copy(phase = QemuSetupPhase.VERIFYING, stepJa = "インストール結果を確認しています", stepEn = "Checking the installation") }
        val result = verifier()
        refreshEngines()
        if (!result.passed) {
            _state.update { it.copy(verification = result) }
            val failed = result.checks.first { it.state == dev.droidhub.engine.qemu.QemuCheckState.FAILED }
            fail(
                Diagnosis(
                    "インストール後の動作確認に失敗しました", "The check after installing failed",
                    failed.remedyJa.orEmpty(), failed.remedyEn.orEmpty(), failed.detail,
                ),
            )
            return
        }
        val record = QemuSetupRecord(plan.releaseLabel, plan.packageLabel, System.currentTimeMillis())
        runCatching { store.save(record) }
        val latest = runCatching { provisioner.latest() }.getOrNull()
        _state.update {
            val known = latest ?: it.latest
            val update = updateStatus(known, result, record)
            it.copy(phase = QemuSetupPhase.DONE, verification = result, record = record, latest = known, updateAvailable = update == true, upToDate = update == false, stepJa = null, stepEn = null)
        }
        // The next tap is now an update, so its plan is refreshed for the card.
        val nextPlan = runCatching { provisioner.plan(QemuSetupAction.UPDATE, installDir()) }.getOrNull()
        _state.update { it.copy(plan = nextPlan ?: it.plan) }
    }

    /** Null means the download failed or was cancelled, and the state already says so. */
    private suspend fun download(plan: QemuSetupPlan): Path? {
        val d = requireNotNull(plan.download)
        val dir = downloadDir().resolve("qemu").createDirectories()
        val target = dir.resolve(d.fileName)
        // Retrying after a declined prompt shouldn't download 200 MB again.
        val checksum = d.checksum
        if (checksum != null && target.exists() && DownloadManager.hashFile(target, checksum.algo.jcaName).equals(checksum.value, ignoreCase = true)) {
            return target
        }
        target.deleteIfExists()
        _state.update { it.copy(phase = QemuSetupPhase.DOWNLOADING, stepJa = "${d.title} をダウンロードしています", stepEn = "Downloading ${d.title}") }
        val id = downloads.enqueue(DownloadRequest(d.title, d.url, target, QEMU_SETUP_TAG, checksum, d.sizeBytes))
        _state.update { it.copy(downloadId = id) }
        val task: DownloadTask = downloads.tasks.map { list -> list.firstOrNull { it.id == id } }.first { t ->
            t == null || t.state == DownloadState.COMPLETED || t.state == DownloadState.FAILED || t.state == DownloadState.CANCELLED
        } ?: return null.also { _state.update { it.copy(phase = QemuSetupPhase.IDLE) } }
        return when (task.state) {
            DownloadState.COMPLETED -> target
            DownloadState.CANCELLED -> null.also { _state.update { it.copy(phase = QemuSetupPhase.IDLE, stepJa = null, stepEn = null) } }
            else -> null.also {
                fail(
                    Diagnosis(
                        "ダウンロードに失敗しました", "The download failed",
                        "インターネット接続を確認して、もう一度実行してください。",
                        "Check your internet connection and try again.",
                        task.error,
                    ),
                )
            }
        }
    }

    private fun fail(diagnosis: Diagnosis) {
        _state.update { it.copy(failedPhase = it.phase, phase = QemuSetupPhase.FAILED, diagnosis = diagnosis, stepJa = null, stepEn = null) }
    }

    companion object {
        private const val LOG_LINES = 200

        /**
         * An installer's date comes from the listing, so it's compared with what DroidHub recorded, or with the build
         * date of a copy installed some other way. Package managers report versions, which are compared directly.
         */
        fun isUpdateAvailable(latest: QemuLatest?, verification: QemuVerification?, record: QemuSetupRecord?): Boolean =
            updateStatus(latest, verification, record) == true

        /** Whether a newer release exists, or null when that can't be told. */
        fun updateStatus(latest: QemuLatest?, verification: QemuVerification?, record: QemuSetupRecord?): Boolean? {
            if (latest == null || verification?.binary == null) return null
            QemuVersions.isNewer(latest.version, verification.version)?.let { return it }
            val date = latest.releaseDate ?: return null
            val installedOn = record?.releaseLabel?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: runCatching {
                    Files.getLastModifiedTime(verification.binary).toInstant().atZone(ZoneId.systemDefault()).toLocalDate()
                }.getOrNull()
                ?: return null
            return date.isAfter(installedOn)
        }
    }
}
