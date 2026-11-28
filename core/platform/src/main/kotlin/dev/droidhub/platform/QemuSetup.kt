package dev.droidhub.platform

import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import dev.droidhub.model.Diagnosis
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.io.path.Path
import kotlin.io.path.isRegularFile

enum class QemuSetupAction { INSTALL, UPDATE, REINSTALL }

/** A file the plan needs. It goes through the regular download manager, so it gets progress, resume and checksums. */
data class QemuDownload(val title: String, val url: String, val fileName: String, val checksum: Checksum?, val sizeBytes: Long?)

/** One process to run, described in words the user can read in the progress view. */
data class SetupCommand(
    val labelJa: String,
    val labelEn: String,
    val args: List<String>,
    val env: Map<String, String> = emptyMap(),
)

/** What a tap on "Install" will do on this PC, stated before anything happens. */
data class QemuSetupPlan(
    val available: Boolean,
    /** The chosen package, for example "qemu-w64-setup-20260811.exe" or "qemu via Homebrew". */
    val packageLabel: String,
    val sourceLabel: String,
    val sourceUrl: String,
    val download: QemuDownload? = null,
    val needsPermission: Boolean = false,
    val permissionNoteJa: String? = null,
    val permissionNoteEn: String? = null,
    val noteJa: String? = null,
    val noteEn: String? = null,
    /** Identifies the release, such as an installer's date. Stored to tell later whether an update exists. */
    val releaseLabel: String? = null,
    /** True when the last step hands off to a window the user finishes themselves, such as a Terminal session. */
    val finishesOutsideApp: Boolean = false,
    val commands: (downloaded: Path?) -> List<SetupCommand> = { emptyList() },
)

/** The newest release the distributor offers, compared with the installed copy to detect updates. */
data class QemuLatest(val version: String?, val releaseDate: LocalDate? = null)

/**
 * OS-specific way to obtain QEMU: the official installer on Windows, Homebrew on macOS and the distribution's
 * packages on Linux. Everything specific to one OS stays behind this interface.
 */
interface QemuProvisioner {
    suspend fun plan(action: QemuSetupAction, installDir: Path?): QemuSetupPlan
    suspend fun latest(): QemuLatest?

    /**
     * Takes the installed QEMU off with its own uninstaller, so it can be installed again somewhere else. Null where
     * QEMU belongs to the OS's package manager and has no place of its own to move.
     */
    suspend fun removalCommands(): List<SetupCommand>? = null

    /** Where the installed QEMU is, as its installer recorded it. */
    fun installedLocation(): Path? = null
}

/** Pure parsing of https://qemu.weilnetz.de/w64/, the Windows source linked from qemu.org. */
object WeilnetzListing {
    const val BASE_URL = "https://qemu.weilnetz.de/w64/"

    data class Installer(val fileName: String, val date: LocalDate, val sizeBytes: Long?)

    private val entry = Regex("""qemu-w64-setup-(\d{4})(\d{2})(\d{2})\.exe""")
    private val row = Regex("""qemu-w64-setup-\d{8}\.exe</a>\s*(?:</td>\s*<td[^>]*>)?\s*\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}\s*(?:</td>\s*<td[^>]*>)?\s*([\d.]+)([KMG])""")

    fun newest(html: String): Installer? {
        val sizes = row.findAll(html).associate { m ->
            val name = entry.find(m.value)!!.value
            val factor = when (m.groupValues[2]) { "K" -> 1L shl 10; "M" -> 1L shl 20; else -> 1L shl 30 }
            name to (m.groupValues[1].toDouble() * factor).toLong()
        }
        return entry.findAll(html).mapNotNull { m ->
            val (y, mo, d) = m.destructured
            runCatching { LocalDate.of(y.toInt(), mo.toInt(), d.toInt()) }.getOrNull()?.let { date ->
                Installer(m.value, date, sizes[m.value])
            }
        }.maxByOrNull { it.date }
    }

    /** `<hash>  <file>`. Returns null unless the hash is well formed and names the expected file. */
    fun parseChecksum(text: String, fileName: String): Checksum? {
        val parts = text.trim().split(Regex("\\s+"), limit = 2)
        val hash = parts.getOrNull(0).orEmpty()
        val named = parts.getOrNull(1)?.removePrefix("*")?.trim()
        val valid = hash.length == 128 && hash.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        return if (valid && (named == null || named == fileName)) Checksum(ChecksumAlgo.SHA512, hash.lowercase()) else null
    }
}

class WindowsQemuProvisioner(
    private val host: HostInfo,
    private val env: Map<String, String>,
    private val fetch: suspend (String) -> String,
) : QemuProvisioner {
    private suspend fun newest(): WeilnetzListing.Installer =
        WeilnetzListing.newest(fetch(WeilnetzListing.BASE_URL))
            ?: throw java.io.IOException("No QEMU installer was found at ${WeilnetzListing.BASE_URL}")

    override suspend fun latest(): QemuLatest? = runCatching { QemuLatest(null, newest().date) }.getOrNull()

    /** The official installer registers itself as "QEMU" for all users, with its uninstaller in the install folder. */
    private fun uninstaller(): Path? = runCatching {
        val value = com.sun.jna.platform.win32.Advapi32Util.registryGetStringValue(
            com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE, "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\QEMU", "UninstallString",
        )
        Path(value.trim().removeSurrounding("\""))
    }.getOrNull()?.takeIf { it.isRegularFile() }

    override fun installedLocation(): Path? = uninstaller()?.parent

    override suspend fun removalCommands(): List<SetupCommand>? {
        val uninstaller = uninstaller() ?: return emptyList()
        return listOf(removalCommand(env, uninstaller))
    }

    override suspend fun plan(action: QemuSetupAction, installDir: Path?): QemuSetupPlan {
        val installer = newest()
        val checksum = WeilnetzListing.parseChecksum(
            fetch(WeilnetzListing.BASE_URL + installer.fileName.removeSuffix(".exe") + ".sha512"),
            installer.fileName,
        ) ?: throw java.io.IOException("The published checksum for ${installer.fileName} couldn't be read")
        val emulated = host.arch == HostArch.ARM64
        return QemuSetupPlan(
            available = true,
            packageLabel = installer.fileName,
            sourceLabel = "qemu.weilnetz.de (qemu.org)",
            sourceUrl = WeilnetzListing.BASE_URL,
            download = QemuDownload("QEMU for Windows", WeilnetzListing.BASE_URL + installer.fileName, installer.fileName, checksum, installer.sizeBytes),
            needsPermission = true,
            permissionNoteJa = "インストール時に Windows の管理者権限の確認（UAC）が表示されます。「はい」を選ぶと続行します。",
            permissionNoteEn = "Windows will ask for administrator permission (UAC) during installation. Choose Yes to continue.",
            noteJa = if (emulated) "配布されているのは x86_64 版のみです。Windows ARM64 では互換実行になり、ハードウェア支援は使えないため動作は低速です。" else null,
            noteEn = if (emulated) "Only an x86_64 build is published. On Windows ARM64 it runs under emulation without hardware acceleration, so it will be slow." else null,
            releaseLabel = installer.date.toString(),
            commands = { file ->
                val path = requireNotNull(file) { "The installer wasn't downloaded" }
                listOf(installCommand(env, path, installDir))
            },
        )
    }

    companion object {
        /** ERROR_CANCELLED, which the script returns when the user answers No to UAC. */
        const val UAC_DECLINED = 1223

        // The paths travel in environment variables, so no value is ever parsed as PowerShell code.
        private val SCRIPT = """
            try {
              ${'$'}p = Start-Process -FilePath ${'$'}env:DROIDHUB_INSTALLER -ArgumentList ${'$'}env:DROIDHUB_ARGS -Verb RunAs -Wait -PassThru -ErrorAction Stop
              exit ${'$'}p.ExitCode
            } catch {
              ${'$'}inner = ${'$'}_.Exception
              while (${'$'}inner -ne ${'$'}null) { if (${'$'}inner.NativeErrorCode -eq $UAC_DECLINED) { exit $UAC_DECLINED }; ${'$'}inner = ${'$'}inner.InnerException }
              Write-Output ${'$'}_.Exception.Message
              exit 1
            }
        """.trimIndent()

        /**
         * The QEMU uninstaller, silent and elevated. An NSIS uninstaller normally copies itself away and returns at once;
         * `_?=` keeps it in place so this waits for it, after which its own folder, with only the uninstaller left in it,
         * is removed too. The script is passed encoded, so the paths in it are never parsed from an argument.
         */
        fun removalCommand(env: Map<String, String>, uninstaller: Path): SetupCommand {
            val systemRoot = env["SystemRoot"] ?: "C:\\Windows"
            val powershell = "$systemRoot\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"
            val folder = uninstaller.parent.toString().replace("'", "''")
            val exe = uninstaller.toString().replace("'", "''")
            val inner = "\$p = Start-Process -FilePath '$exe' -ArgumentList '/S', '_?=$folder' -Wait -PassThru; " +
                "if (\$p.ExitCode -eq 0) { Remove-Item -LiteralPath '$folder' -Recurse -Force -ErrorAction SilentlyContinue }; exit \$p.ExitCode"
            val encoded = java.util.Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.UTF_16LE))
            return SetupCommand(
                "元の場所の QEMU を削除しています。確認画面が出たら「はい」を選んでください。",
                "Removing QEMU from its old place. Choose Yes if Windows asks for permission.",
                listOf(powershell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", SCRIPT),
                mapOf("DROIDHUB_INSTALLER" to powershell, "DROIDHUB_ARGS" to "-NoProfile -NonInteractive -EncodedCommand $encoded"),
            )
        }

        /** Silent NSIS install, elevated through UAC. `/D=` must be last and unquoted, as NSIS requires. */
        fun installCommand(env: Map<String, String>, installer: Path, installDir: Path?): SetupCommand {
            val systemRoot = env["SystemRoot"] ?: "C:\\Windows"
            val powershell = "$systemRoot\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"
            val args = buildString {
                append("/S")
                installDir?.let { append(" /D=").append(it) }
            }
            return SetupCommand(
                "QEMU をインストールしています。確認画面が出たら「はい」を選んでください。",
                "Installing QEMU. Choose Yes if Windows asks for permission.",
                listOf(powershell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", SCRIPT),
                mapOf("DROIDHUB_INSTALLER" to installer.toString(), "DROIDHUB_ARGS" to args),
            )
        }
    }
}

/** QEMU has no official macOS installer. qemu.org points to Homebrew, which picks the right build for the CPU. */
class MacQemuProvisioner(
    private val host: HostInfo,
    private val fetch: suspend (String) -> String,
    private val findBrew: () -> Path? = ::defaultBrew,
) : QemuProvisioner {

    override suspend fun latest(): QemuLatest? {
        val brew = findBrew() ?: return null
        val info = Exec.run(listOf(brew.toString(), "info", "--json=v2", "qemu"), timeoutMillis = 60_000)
        return if (info.isSuccess) parseBrewStable(info.stdout)?.let { QemuLatest(it) } else null
    }

    override suspend fun plan(action: QemuSetupAction, installDir: Path?): QemuSetupPlan {
        val brew = findBrew()
        return when {
            brew != null -> QemuSetupPlan(
                available = true,
                packageLabel = "qemu (Homebrew)",
                sourceLabel = "Homebrew",
                sourceUrl = "https://formulae.brew.sh/formula/qemu",
                commands = { listOf(brewCommand(brew.toString(), action)) },
            )
            host.arch == HostArch.ARM64 -> homebrewPkgPlan(action)
            else -> terminalBootstrapPlan()
        }
    }

    /** Homebrew's official .pkg supports Apple Silicon only. macOS shows its own administrator prompt. */
    private suspend fun homebrewPkgPlan(action: QemuSetupAction): QemuSetupPlan {
        val release = fetch(HOMEBREW_RELEASE_API)
        val asset = parseHomebrewPkg(release)
            ?: throw java.io.IOException("The Homebrew installer package couldn't be found in the latest release")
        return QemuSetupPlan(
            available = true,
            packageLabel = "${asset.name} → qemu",
            sourceLabel = "Homebrew (GitHub releases)",
            sourceUrl = "https://github.com/Homebrew/brew/releases/latest",
            download = QemuDownload("Homebrew", asset.url, asset.name, asset.checksum, asset.sizeBytes),
            needsPermission = true,
            permissionNoteJa = "macOS の管理者パスワードの確認が表示されます。Homebrew を導入してから QEMU をインストールします。",
            permissionNoteEn = "macOS will ask for an administrator password. Homebrew is installed first, then QEMU.",
            commands = { file ->
                val pkg = requireNotNull(file) { "The installer wasn't downloaded" }
                listOf(
                    SetupCommand(
                        "Homebrew をインストールしています",
                        "Installing Homebrew",
                        listOf(
                            "/usr/bin/osascript", "-e",
                            "do shell script \"/usr/sbin/installer -pkg \" & quoted form of (system attribute \"DROIDHUB_PKG\") & \" -target /\" with administrator privileges",
                        ),
                        mapOf("DROIDHUB_PKG" to pkg.toString()),
                    ),
                    brewCommand(APPLE_SILICON_BREW, action),
                )
            },
        )
    }

    /** Intel Macs have no .pkg, and the official script is interactive, so it runs in a visible Terminal. */
    private fun terminalBootstrapPlan() = QemuSetupPlan(
        available = true,
        packageLabel = "Homebrew → qemu",
        sourceLabel = "Homebrew",
        sourceUrl = "https://brew.sh/",
        needsPermission = true,
        permissionNoteJa = "ターミナルが開き、Homebrew の公式手順が始まります。パスワードの入力を求められたら入力してください。終わったらもう一度このボタンを押すと QEMU を導入します。",
        permissionNoteEn = "Terminal opens and runs Homebrew's official setup. Enter your password if asked. When it finishes, press this button again to install QEMU.",
        finishesOutsideApp = true,
        commands = {
            listOf(
                SetupCommand(
                    "ターミナルで Homebrew の導入を開始しています",
                    "Starting Homebrew setup in Terminal",
                    listOf(
                        "/usr/bin/osascript", "-e",
                        "tell application \"Terminal\" to do script \"/bin/bash -c \\\"\$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)\\\"\"",
                    ),
                ),
            )
        },
    )

    data class PkgAsset(val name: String, val url: String, val sizeBytes: Long?, val checksum: Checksum?)

    companion object {
        const val HOMEBREW_RELEASE_API = "https://api.github.com/repos/Homebrew/brew/releases/latest"
        const val APPLE_SILICON_BREW = "/opt/homebrew/bin/brew"

        fun defaultBrew(): Path? = listOf(APPLE_SILICON_BREW, "/usr/local/bin/brew").map(::Path).firstOrNull { it.isRegularFile() }

        fun brewCommand(brew: String, action: QemuSetupAction): SetupCommand {
            val verb = when (action) {
                QemuSetupAction.INSTALL -> "install"
                QemuSetupAction.UPDATE -> "upgrade"
                QemuSetupAction.REINSTALL -> "reinstall"
            }
            return SetupCommand("Homebrew で QEMU を処理しています", "Running Homebrew for QEMU", listOf(brew, verb, "qemu"), mapOf("NONINTERACTIVE" to "1", "HOMEBREW_NO_ENV_HINTS" to "1"))
        }

        fun parseBrewStable(json: String): String? =
            Regex(""""stable"\s*:\s*"([^"]+)"""").find(json)?.groupValues?.get(1)

        /** Reads the release JSON just enough to find the .pkg asset and its optional digest. */
        fun parseHomebrewPkg(json: String): PkgAsset? {
            val root = runCatching { AppJson.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
            val assets = root["assets"] as? kotlinx.serialization.json.JsonArray ?: return null
            for (element in assets) {
                val asset = element as? kotlinx.serialization.json.JsonObject ?: continue
                fun text(key: String) = (asset[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
                val name = text("name") ?: continue
                if (!name.startsWith("Homebrew") || !name.endsWith(".pkg")) continue
                val url = text("browser_download_url") ?: continue
                if (!url.startsWith("https://")) continue
                val digest = text("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
                return PkgAsset(name, url, text("size")?.toLongOrNull(), digest?.let { Checksum(ChecksumAlgo.SHA256, it) })
            }
            return null
        }
    }
}

enum class LinuxPackageManager(val binary: String) { APT("apt-get"), DNF("dnf"), PACMAN("pacman"), ZYPPER("zypper") }

/** Package names and commands per distribution family. Pure, so every family can be tested from any OS. */
object LinuxQemuPlans {
    fun packages(manager: LinuxPackageManager, arch: HostArch): List<String> = when (manager) {
        LinuxPackageManager.APT -> when (arch) {
            HostArch.X86_64 -> listOf("qemu-system-x86", "qemu-utils", "qemu-system-gui", "ovmf")
            HostArch.ARM64 -> listOf("qemu-system-arm", "qemu-utils", "qemu-system-gui", "qemu-efi-aarch64")
        }
        LinuxPackageManager.DNF -> when (arch) {
            HostArch.X86_64 -> listOf("qemu-system-x86", "qemu-img", "qemu-ui-gtk", "edk2-ovmf")
            HostArch.ARM64 -> listOf("qemu-system-aarch64", "qemu-img", "qemu-ui-gtk", "edk2-aarch64")
        }
        LinuxPackageManager.PACMAN -> when (arch) {
            HostArch.X86_64 -> listOf("qemu-desktop", "edk2-ovmf")
            HostArch.ARM64 -> listOf("qemu-system-aarch64", "qemu-img", "qemu-ui-gtk", "edk2-aarch64")
        }
        LinuxPackageManager.ZYPPER -> when (arch) {
            HostArch.X86_64 -> listOf("qemu-x86", "qemu-tools", "qemu-ui-gtk", "qemu-ovmf-x86_64")
            HostArch.ARM64 -> listOf("qemu-arm", "qemu-tools", "qemu-ui-gtk", "qemu-uefi-aarch64")
        }
    }

    /** The commands as a script for one permission prompt. The names are constants, never user input. */
    fun script(manager: LinuxPackageManager, arch: HostArch, action: QemuSetupAction): String {
        val pkgs = packages(manager, arch).joinToString(" ")
        return when (manager) {
            LinuxPackageManager.APT -> {
                val flags = when (action) {
                    QemuSetupAction.INSTALL -> ""
                    QemuSetupAction.UPDATE -> "--only-upgrade "
                    QemuSetupAction.REINSTALL -> "--reinstall "
                }
                "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y $flags$pkgs"
            }
            LinuxPackageManager.DNF -> when (action) {
                QemuSetupAction.INSTALL -> "dnf install -y $pkgs"
                QemuSetupAction.UPDATE -> "dnf upgrade -y $pkgs"
                QemuSetupAction.REINSTALL -> "dnf reinstall -y $pkgs"
            }
            // Partial upgrades are unsupported on Arch, so -Sy alone isn't used.
            LinuxPackageManager.PACMAN -> when (action) {
                QemuSetupAction.UPDATE -> "pacman -Syu --noconfirm --needed $pkgs"
                else -> "pacman -S --noconfirm $pkgs"
            }
            LinuxPackageManager.ZYPPER -> when (action) {
                QemuSetupAction.INSTALL -> "zypper --non-interactive install $pkgs"
                QemuSetupAction.UPDATE -> "zypper --non-interactive update $pkgs"
                QemuSetupAction.REINSTALL -> "zypper --non-interactive install --force $pkgs"
            }
        }
    }

    /** Adds the user ($1) to the kvm group so hardware acceleration works after the next login. */
    const val KVM_ACCESS_SCRIPT = """if getent group kvm >/dev/null; then usermod -aG kvm "${'$'}1"; fi"""

    fun packageQuery(manager: LinuxPackageManager, arch: HostArch): List<String> {
        val pkg = packages(manager, arch).first()
        return when (manager) {
            LinuxPackageManager.APT -> listOf("apt-cache", "policy", pkg)
            LinuxPackageManager.DNF -> listOf("dnf", "-q", "info", pkg)
            LinuxPackageManager.PACMAN -> listOf("pacman", "-Si", pkg)
            LinuxPackageManager.ZYPPER -> listOf("zypper", "-q", "info", pkg)
        }
    }

    /** The version the distribution offers, from [packageQuery]'s output. */
    fun parseOfferedVersion(manager: LinuxPackageManager, output: String): String? {
        val pattern = if (manager == LinuxPackageManager.APT) Regex("""Candidate:\s*(\S+)""") else Regex("""(?m)^Version\s*:\s*(\S+)""")
        return pattern.findAll(output).lastOrNull()?.groupValues?.get(1)?.takeIf { it != "(none)" }
    }
}

class LinuxQemuProvisioner(
    private val host: HostInfo,
    private val findTool: (String) -> Path?,
    private val kvmNeedsAccess: () -> Boolean = ::defaultKvmNeedsAccess,
) : QemuProvisioner {
    private fun manager() = LinuxPackageManager.entries.firstOrNull { findTool(it.binary) != null }

    override suspend fun latest(): QemuLatest? {
        val manager = manager() ?: return null
        val result = Exec.run(LinuxQemuPlans.packageQuery(manager, host.arch), timeoutMillis = 60_000)
        return if (result.isSuccess) LinuxQemuPlans.parseOfferedVersion(manager, result.stdout)?.let { QemuLatest(it) } else null
    }

    override suspend fun plan(action: QemuSetupAction, installDir: Path?): QemuSetupPlan {
        val manager = manager() ?: return unavailable(
            "対応しているパッケージ管理ツール（apt、dnf、pacman、zypper）が見つかりません。お使いのディストリビューションの手順で QEMU を導入してください。",
            "No supported package manager (apt, dnf, pacman or zypper) was found. Install QEMU using your distribution's own instructions.",
        )
        val pkexec = findTool("pkexec") ?: return unavailable(
            "権限確認に使う pkexec（polkit）が見つからないため、自動で導入できません。次のコマンドで導入してください: sudo ${LinuxQemuPlans.script(manager, host.arch, action)}",
            "pkexec (polkit), used to ask for permission, wasn't found, so this can't be automated. Install with: sudo ${LinuxQemuPlans.script(manager, host.arch, action)}",
        )
        val kvm = kvmNeedsAccess()
        val script = LinuxQemuPlans.script(manager, host.arch, action) + if (kvm) "; ${LinuxQemuPlans.KVM_ACCESS_SCRIPT}" else ""
        val packages = LinuxQemuPlans.packages(manager, host.arch)
        return QemuSetupPlan(
            available = true,
            packageLabel = packages.joinToString(", "),
            sourceLabel = "${manager.binary} (Linux distribution)",
            sourceUrl = "https://www.qemu.org/download/#linux",
            needsPermission = true,
            permissionNoteJa = "管理者権限の確認画面が表示されます。" + if (kvm) "あわせて KVM を使えるようにユーザーを kvm グループへ追加します（反映には再ログインが必要です）。" else "",
            permissionNoteEn = "You'll be asked for administrator permission." + if (kvm) " Your user is also added to the kvm group to enable KVM (log in again for it to apply)." else "",
            commands = {
                listOf(
                    SetupCommand(
                        "QEMU のパッケージをインストールしています",
                        "Installing the QEMU packages",
                        listOf(pkexec.toString(), "/bin/sh", "-c", script, "droidhub", System.getProperty("user.name")),
                    ),
                )
            },
        )
    }

    private fun unavailable(ja: String, en: String) = QemuSetupPlan(
        available = false,
        packageLabel = "—",
        sourceLabel = "qemu.org",
        sourceUrl = "https://www.qemu.org/download/#linux",
        noteJa = ja,
        noteEn = en,
    )

    private companion object {
        fun defaultKvmNeedsAccess(): Boolean {
            val kvm = Path("/dev/kvm")
            return Files.exists(kvm) && !(Files.isReadable(kvm) && Files.isWritable(kvm))
        }
    }
}

/** Turns an installer failure into a cause and a remedy, using its exit code and output. */
object QemuSetupDiagnostics {
    fun analyze(lines: List<String>, exitCode: Int): Diagnosis {
        val text = lines.joinToString("\n")
        fun match(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(text)
        val evidence = lines.lastOrNull { it.isNotBlank() }?.trim()
        return when {
            exitCode == WindowsQemuProvisioner.UAC_DECLINED || exitCode == 126 || match("User canceled|user cancelled|-128\\)|Not authorized|dismissed") -> Diagnosis(
                "権限の確認がキャンセルされました", "Permission was declined",
                "QEMU の導入には管理者権限が必要です。もう一度実行し、確認画面で許可してください。",
                "Installing QEMU needs administrator permission. Try again and allow it when asked.",
                evidence,
            )
            match("Could not get lock|Unable to acquire|another process|database is locked|System management is locked") -> Diagnosis(
                "他のソフトウェア更新が実行中です", "Another software update is running",
                "更新が終わるまで待ってから、もう一度実行してください。",
                "Wait for it to finish, then try again.",
                evidence,
            )
            match("Unable to locate package|No match for argument|target not found|not found in package names") -> Diagnosis(
                "お使いのディストリビューションにパッケージが見つかりません", "Your distribution doesn't offer these packages",
                "パッケージ一覧を更新するか、ディストリビューションの案内に沿って QEMU を導入してください。",
                "Refresh the package lists or install QEMU following your distribution's instructions.",
                evidence,
            )
            match("Temporary failure resolving|Could not resolve|Failed to connect|Network is unreachable|Curl error") -> Diagnosis(
                "ネットワークに接続できません", "Couldn't reach the network",
                "インターネット接続を確認して、もう一度実行してください。",
                "Check your internet connection and try again.",
                evidence,
            )
            match("xcode-select|Command Line Tools") -> Diagnosis(
                "Xcode Command Line Tools が必要です", "Xcode Command Line Tools are required",
                "macOS の案内に沿って Command Line Tools を導入してから、もう一度実行してください。",
                "Install the Command Line Tools as macOS suggests, then try again.",
                evidence,
            )
            match("No space left|not enough (free )?space|disk full") -> Diagnosis(
                "ディスク容量が不足しています", "Not enough disk space",
                "空き容量を増やしてから、もう一度実行してください。",
                "Free up disk space and try again.",
                evidence,
            )
            exitCode == 2 -> Diagnosis(
                "インストーラーが途中で終了しました", "The installer stopped before finishing",
                "QEMU を使用中のプログラムを終了してから、もう一度実行してください。",
                "Close any program using QEMU, then try again.",
                evidence,
            )
            else -> Diagnosis(
                "インストールに失敗しました (終了コード $exitCode)", "Installation failed (exit code $exitCode)",
                "詳細はログを確認してください。解決しない場合は配布元の案内に沿って導入し、設定でフォルダーを指定できます。",
                "See the log for details. You can also install it following the distributor's instructions and set its folder in Settings.",
                evidence,
            )
        }
    }
}

/** Compares dotted versions numerically, ignoring distribution decoration such as "1:8.2.2+ds-1ubuntu1". */
object QemuVersions {
    private fun numbers(version: String): List<Int>? =
        Regex("""\d+(\.\d+)+""").find(version.substringAfter(':'))?.value?.split('.')?.map { it.toIntOrNull() ?: 0 }

    /** Null when either side has no recognizable version. */
    fun isNewer(candidate: String?, installed: String?): Boolean? {
        val a = candidate?.let(::numbers) ?: return null
        val b = installed?.let(::numbers) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
