package dev.droidhub.engine

import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.Diagnosis
import dev.droidhub.model.EngineKind
import dev.droidhub.model.InstalledImage
import dev.droidhub.model.SnapshotInfo
import dev.droidhub.platform.AcceleratorStatus
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path

/** Current availability of an engine on this machine, for the Dashboard and create screen. */
data class EngineStatus(
    val kind: EngineKind,
    val available: Boolean,
    val binary: Path? = null,
    val version: String? = null,
    val accelerator: AcceleratorStatus? = null,
    val messageJa: String? = null,
    val messageEn: String? = null,
)

/** Live state of a started device. */
data class RunningState(
    val state: DeviceRunState,
    val serial: String? = null,
    val pid: Long? = null,
    val message: String? = null,
    val diagnosis: Diagnosis? = null,
    val logTail: List<String> = emptyList(),
    val bootVerified: Boolean = false,
)

interface RunningDevice {
    val profileId: String
    val state: StateFlow<RunningState>
    suspend fun stop(force: Boolean = false)
    fun logFile(): Path?
}

class EngineException(message: String, val diagnosis: Diagnosis? = null, cause: Throwable? = null) : Exception(message, cause)

/**
 * A virtualization backend. Both the Google Emulator and QEMU are managed through this contract, keeping them
 * separate implementations: they differ fundamentally in image format and control channel.
 */
interface VirtualizationEngine {
    val kind: EngineKind

    suspend fun probe(): EngineStatus

    /** Validates and creates on-disk device state, returning the stored profile. */
    suspend fun create(profile: DeviceProfile, image: InstalledImage): DeviceProfile

    /** Applies changed settings to an existing device. */
    suspend fun update(profile: DeviceProfile, image: InstalledImage?): DeviceProfile

    suspend fun start(profile: DeviceProfile, image: InstalledImage?): RunningDevice

    suspend fun delete(profile: DeviceProfile)

    suspend fun duplicate(profile: DeviceProfile, newProfile: DeviceProfile): DeviceProfile

    /** Where restored device data for [profile] should be extracted. */
    fun restoreTarget(profile: DeviceProfile): Path

    /** Repairs absolute paths and per-instance state after device data was extracted to [restoreTarget]. */
    suspend fun adoptCopiedData(profile: DeviceProfile): DeviceProfile

    /** Directory tree to include in a backup. */
    fun dataDirectories(profile: DeviceProfile): List<Path>

    suspend fun listSnapshots(profile: DeviceProfile, running: RunningDevice?): List<SnapshotInfo>
    suspend fun createSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String)
    suspend fun restoreSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String)
    suspend fun deleteSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String)

    /** Options the UI should expose or disable for this engine on this OS. */
    fun limitations(): List<dev.droidhub.platform.PlatformNote> = emptyList()
}

/** A log pattern mapped to an explanation the user can act on. */
data class DiagnosticRule(
    val patterns: List<Regex>,
    val titleJa: String,
    val titleEn: String,
    val remedyJa: String,
    val remedyEn: String,
)

object Diagnostics {
    private fun rule(pattern: String, titleJa: String, titleEn: String, remedyJa: String, remedyEn: String) =
        DiagnosticRule(listOf(Regex(pattern, RegexOption.IGNORE_CASE)), titleJa, titleEn, remedyJa, remedyEn)

    /** Ordered from most to least specific. */
    val rules: List<DiagnosticRule> = listOf(
        rule(
            """(CPU Architecture '?\w+'? is not supported|not supported by the QEMU2 emulator)""",
            "このホストで実行できない CPU アーキテクチャのイメージです",
            "This image's CPU architecture can't run on this host",
            "x86_64 ホストでは x86 / x86_64 イメージ、ARM64 ホストでは arm64-v8a イメージを選択してください。",
            "Use x86 / x86_64 images on x86_64 hosts and arm64-v8a images on ARM64 hosts.",
        ),
        rule(
            """(missing a kernel file|Cannot find AVD system path|Broken AVD system path|system path.*(not found|invalid))""",
            "システムイメージが見つかりません",
            "System image files were not found",
            "Image Manager で対象イメージを再インストールし、SDK パスが正しいか Settings で確認してください。",
            "Reinstall the image from Image Manager and confirm the SDK path in Settings.",
        ),
        rule(
            """(WHPX|Windows Hypervisor).*(not|fail|unavailable|error)|whpx.*could not|Failed to initialize WHPX""",
            "Windows Hypervisor Platform を利用できません",
            "Windows Hypervisor Platform is not available",
            "「Windows の機能」で Windows Hypervisor Platform を有効にして再起動してください。BIOS/UEFI で仮想化支援が有効かも確認してください。",
            "Enable Windows Hypervisor Platform in Windows Features and reboot. Also confirm virtualization is enabled in BIOS/UEFI.",
        ),
        rule(
            """(/dev/kvm|KVM).*(permission|denied|not found|not accessible|No such file)|Could not access KVM""",
            "KVM を利用できません",
            "KVM is not accessible",
            "BIOS/UEFI の仮想化支援を有効にし、ユーザーを kvm グループへ追加して再ログインしてください。",
            "Enable virtualization in BIOS/UEFI and add your user to the kvm group, then log in again.",
        ),
        rule(
            """(hvf|Hypervisor\.Framework).*(error|fail|not)""",
            "Hypervisor.framework を利用できません",
            "Hypervisor.framework is not available",
            "他の仮想化ソフトを終了して再試行してください。仮想マシン内では動作しません。",
            "Quit other virtualization software and retry. It doesn't work inside another VM.",
        ),
        rule(
            """(not enough (disk )?space|No space left|disk is full|insufficient disk)""",
            "ディスク容量が不足しています",
            "Not enough disk space",
            "Settings で保存先を空きのあるドライブに変更するか、不要なイメージや端末を削除してください。",
            "Move storage to a drive with free space in Settings, or remove images and devices you no longer need.",
        ),
        rule(
            """(Running multiple emulators with the same AVD|AVD.*is already running|\.lock|another emulator instance)""",
            "この端末はすでに起動中です",
            "This device is already running",
            "既存のウィンドウを閉じるか、端末を停止してから再度起動してください。異常終了後であれば *.lock を削除してください。",
            "Close the existing window or stop the device first. After a crash, remove the *.lock files.",
        ),
        rule(
            """(Could not open|could not create|cannot open|can't open).*(\.img|\.qcow2|\.iso|disk)""",
            "ディスクイメージを開けません",
            "Couldn't open a disk image",
            "ファイルの場所とアクセス権を確認してください。Windows で非 ASCII パスにある場合は ASCII のみのパスへ移動してください。",
            "Check the file location and permissions. On Windows, move it to an ASCII-only path if it's on a non-ASCII one.",
        ),
        rule(
            """(GPU|OpenGL|Vulkan|EGL|gfxstream|swiftshader).*(fail|error|crash|not supported)""",
            "グラフィック初期化に失敗しました",
            "Graphics initialization failed",
            "端末設定のグラフィックを Software に変更して再試行してください。GPU ドライバーの更新も有効です。",
            "Switch the device's graphics setting to Software and retry. Updating GPU drivers can also help.",
        ),
        rule(
            """(failed to initialize|Failed to acquire|Address already in use|port .*in use)""",
            "必要なポートやリソースを確保できませんでした",
            "A required port or resource is unavailable",
            "他のエミュレーターを停止してから再試行してください。",
            "Stop other emulators and try again.",
        ),
        rule(
            """(requires|needs) (a )?(newer|emulator).*version|emulator.*too old""",
            "Android Emulator のバージョンが古すぎます",
            "The Android Emulator version is too old",
            "Settings から Android Emulator を最新版へ更新してください。",
            "Update the Android Emulator from Settings.",
        ),
    )

    /**
     * INFO lines are routine reports, such as "Vulkan 1.4 is not supported for the guest", that appear on healthy
     * starts too. Treating one as the cause would send the user after a problem they don't have.
     */
    private val informational = Regex("""^\s*INFO\s*\|""")

    fun analyze(lines: List<String>, exitCode: Int?): Diagnosis {
        val problems = lines.filterNot { informational.containsMatchIn(it) }
        for (rule in rules) {
            val evidence = problems.lastOrNull { line -> rule.patterns.any { it.containsMatchIn(line) } }
            if (evidence != null) return Diagnosis(rule.titleJa, rule.titleEn, rule.remedyJa, rule.remedyEn, evidence.trim())
        }
        val last = problems.lastOrNull { it.isNotBlank() } ?: lines.lastOrNull { it.isNotBlank() }
        if (exitCode != null && isNativeCrash(exitCode)) {
            val code = "0x%08X".format(exitCode)
            return Diagnosis(
                "仮想マシンが異常終了しました ($code)",
                "The virtual machine crashed ($code)",
                "Android Emulator 内部のエラーです。Android Emulator を更新するか、別のイメージを試してください。詳細はエンジンログとクラッシュレポートで確認できます。",
                "This is an internal Android Emulator error. Update the Android Emulator or try another image. The engine log and crash report have details.",
                last?.trim(),
            )
        }
        return Diagnosis(
            "起動に失敗しました (終了コード ${exitCode ?: "不明"})",
            "Start failed (exit code ${exitCode ?: "unknown"})",
            "ログを確認してください。グラフィックを Software に変更すると改善する場合があります。",
            "Check the log. Switching graphics to Software sometimes helps.",
            last?.trim(),
        )
    }

    /** Windows reports a crashed process with an NTSTATUS error code, such as 0xC0000005 for an access violation. */
    private fun isNativeCrash(exitCode: Int): Boolean = exitCode ushr 28 == 0xC
}

/** Sanitises a display name to an identifier the emulator and file systems accept. */
fun safeIdentifier(name: String, fallback: String = "device"): String {
    val cleaned = name.trim().map { c ->
        if (c.isLetterOrDigit() && c.code < 128 || c == '_' || c == '-' || c == '.') c else '_'
    }.joinToString("").trim('_', '.', '-').take(48)
    return if (cleaned.isEmpty() || !cleaned.first().isLetter()) "$fallback$cleaned".take(48) else cleaned
}
