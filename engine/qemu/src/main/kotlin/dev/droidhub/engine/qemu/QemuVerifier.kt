package dev.droidhub.engine.qemu

import dev.droidhub.platform.AcceleratorKind
import dev.droidhub.platform.Exec
import dev.droidhub.platform.ExecResult
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostBackend
import java.nio.file.Files
import java.nio.file.Path

enum class QemuCheckState { OK, WARNING, FAILED }

enum class QemuComponent { SYSTEM, DISK_TOOL, ACCELERATOR, FIRMWARE, DISPLAY }

/** One component DroidHub depends on, and what it found. */
data class QemuCheck(
    val component: QemuComponent,
    val state: QemuCheckState,
    val detail: String,
    val remedyJa: String? = null,
    val remedyEn: String? = null,
)

data class QemuVerification(val checks: List<QemuCheck>, val version: String?, val binary: Path?) {
    /** QEMU can start devices. Warnings are limits to mention, not failures. */
    val passed: Boolean get() = checks.isNotEmpty() && checks.none { it.state == QemuCheckState.FAILED }
}

/**
 * Exercises the installed QEMU the way devices will: it starts the real binaries rather than only checking that
 * files exist. A missing accelerator or firmware is a warning because QEMU still runs, only more slowly or with
 * fewer guests.
 */
class QemuVerifier(
    private val backend: HostBackend,
    private val find: (String) -> Path?,
    private val findFirmware: (arm: Boolean) -> String?,
    private val run: suspend (List<String>, Long) -> ExecResult = { command, timeout ->
        Exec.run(command, timeoutMillis = timeout, charset = Exec.nativeCharset)
    },
) {
    suspend fun verify(): QemuVerification {
        val arm = backend.host.arch == HostArch.ARM64
        val name = if (arm) "qemu-system-aarch64" else "qemu-system-x86_64"
        val binary = find(name) ?: return QemuVerification(
            listOf(
                QemuCheck(
                    QemuComponent.SYSTEM, QemuCheckState.FAILED, "$name not found",
                    "QEMU 本体が見つかりません。インストールするか、設定でフォルダーを指定してください。",
                    "QEMU wasn't found. Install it, or set its folder in Settings.",
                ),
            ),
            null, null,
        )
        val versionResult = run(listOf(binary.toString(), "--version"), 20_000)
        val version = parseVersion(versionResult.stdout)
        val checks = buildList {
            add(
                if (versionResult.isSuccess && version != null) QemuCheck(QemuComponent.SYSTEM, QemuCheckState.OK, "$name $version")
                else QemuCheck(
                    QemuComponent.SYSTEM, QemuCheckState.FAILED, versionResult.combined.trim().ifEmpty { "$name did not run" }.take(300),
                    "QEMU を実行できませんでした。再インストールを試してください。",
                    "QEMU couldn't run. Try reinstalling it.",
                ),
            )
            add(checkDiskTool())
            add(checkAccelerator(binary))
            add(checkFirmware(arm))
            add(checkDisplay(binary))
        }
        return QemuVerification(checks, version, binary)
    }

    /** Creates and reads back a real disk image, the first thing creating a device does. */
    private suspend fun checkDiskTool(): QemuCheck {
        val tool = find("qemu-img") ?: return QemuCheck(
            QemuComponent.DISK_TOOL, QemuCheckState.FAILED, "qemu-img not found",
            "ディスクを作成する qemu-img が見つかりません。再インストールを試してください。",
            "qemu-img, which creates disks, wasn't found. Try reinstalling.",
        )
        val dir = Files.createTempDirectory("droidhub-qemu-check")
        val disk = dir.resolve("check.qcow2")
        try {
            val created = run(listOf(tool.toString(), "create", "-f", "qcow2", disk.toString(), "16M"), 30_000)
            val info = if (created.isSuccess) run(listOf(tool.toString(), "info", disk.toString()), 30_000) else created
            return if (created.isSuccess && info.isSuccess && info.stdout.contains("qcow2")) {
                QemuCheck(QemuComponent.DISK_TOOL, QemuCheckState.OK, "qemu-img: QCOW2 create/read OK")
            } else QemuCheck(
                QemuComponent.DISK_TOOL, QemuCheckState.FAILED, info.combined.trim().take(300),
                "qemu-img がディスクを作成できませんでした。再インストールを試してください。",
                "qemu-img couldn't create a disk. Try reinstalling.",
            )
        } finally {
            Files.deleteIfExists(disk)
            Files.deleteIfExists(dir)
        }
    }

    private suspend fun checkAccelerator(binary: Path): QemuCheck {
        val status = backend.probeAccelerator()
        val name = when (status.kind) {
            AcceleratorKind.WHPX -> "whpx"
            AcceleratorKind.HVF -> "hvf"
            AcceleratorKind.KVM -> "kvm"
            AcceleratorKind.NONE -> return QemuCheck(QemuComponent.ACCELERATOR, QemuCheckState.WARNING, "No hardware acceleration on this host")
        }
        val slow = "ハードウェア支援がないと端末の動作は低速です。"
        val slowEn = "Without hardware acceleration, devices run slowly."
        if (!status.usable) {
            return QemuCheck(QemuComponent.ACCELERATOR, QemuCheckState.WARNING, status.detail, status.remedyJa ?: slow, status.remedyEn ?: slowEn)
        }
        val help = run(listOf(binary.toString(), "-accel", "help"), 20_000).combined
        if (help.lineSequence().none { it.trim().equals(name, ignoreCase = true) }) {
            return QemuCheck(QemuComponent.ACCELERATOR, QemuCheckState.WARNING, "This QEMU build doesn't include $name", slow, slowEn)
        }
        // Starting an empty VM is what proves the accelerator works: it stays alive until the timeout ends it.
        val accel = backend.qemuAccelArgs(status)
        val probe = run(listOf(binary.toString()) + accel + listOf("-machine", "none", "-display", "none", "-S", "-nodefaults", "-no-user-config"), ACCEL_PROBE_MILLIS)
        return if (probe.timedOut || probe.isSuccess) {
            QemuCheck(QemuComponent.ACCELERATOR, QemuCheckState.OK, "$name: VM started")
        } else QemuCheck(
            QemuComponent.ACCELERATOR, QemuCheckState.WARNING, probe.combined.trim().lineSequence().lastOrNull().orEmpty().take(300),
            status.remedyJa ?: slow, status.remedyEn ?: slowEn,
        )
    }

    private fun checkFirmware(arm: Boolean): QemuCheck {
        val firmware = findFirmware(arm)
        return if (firmware != null) QemuCheck(QemuComponent.FIRMWARE, QemuCheckState.OK, firmware)
        else QemuCheck(
            QemuComponent.FIRMWARE, QemuCheckState.WARNING, "UEFI firmware not found",
            "UEFI が必要なイメージ（Bliss OS や ARM64）は起動できません。再インストールで導入されることがあります。",
            "Images that need UEFI (Bliss OS and ARM64) can't boot. Reinstalling may add it.",
        )
    }

    private suspend fun checkDisplay(binary: Path): QemuCheck {
        val help = run(listOf(binary.toString(), "-display", "help"), 20_000).combined
        val frontends = parseDisplays(help)
        return if (frontends.isNotEmpty()) QemuCheck(QemuComponent.DISPLAY, QemuCheckState.OK, frontends.joinToString(", "))
        else QemuCheck(
            QemuComponent.DISPLAY, QemuCheckState.WARNING, "No window frontend reported",
            "端末の画面を表示できない可能性があります。GUI パッケージを導入してください。",
            "Device screens may not be shown. Install the GUI package.",
        )
    }

    companion object {
        private const val ACCEL_PROBE_MILLIS = 4_000L

        /** "QEMU emulator version 11.1.0 (v11.1.0-...)" → "11.1.0". */
        fun parseVersion(output: String): String? =
            Regex("""version\s+(\d+(?:\.\d+)+)""").find(output)?.groupValues?.get(1)

        /** The window frontends in `-display help` output; "none" and remote ones can't show a local window. */
        fun parseDisplays(output: String): List<String> =
            output.lineSequence().map { it.trim() }
                .filter { it in setOf("sdl", "gtk", "cocoa", "dbus", "spice-app") }
                .toList()
    }
}
