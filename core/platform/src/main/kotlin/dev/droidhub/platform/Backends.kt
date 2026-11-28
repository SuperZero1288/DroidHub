package dev.droidhub.platform

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.div
import kotlin.io.path.exists

private val userHome: Path get() = Path(System.getProperty("user.home"))
private fun safeRun(vararg cmd: String) = runCatching { ProcessBuilder(*cmd).inheritIO().start() }

class WindowsBackend(override val host: HostInfo, private val env: Map<String, String>) : HostBackend {
    private val localAppData = env["LOCALAPPDATA"]?.let(::Path) ?: (userHome / "AppData" / "Local")
    private val appData = env["APPDATA"]?.let(::Path) ?: (userHome / "AppData" / "Roaming")

    override val locations = DefaultLocations(
        config = AppIdentity.folder(appData),
        data = AppIdentity.folder(localAppData),
        cache = AppIdentity.folder(localAppData) / "Cache",
        logs = AppIdentity.folder(localAppData) / "Logs",
        androidSdkCandidates = listOfNotNull(
            env["ANDROID_HOME"]?.let(::Path),
            env["ANDROID_SDK_ROOT"]?.let(::Path),
            localAppData / "Android" / "Sdk",
        ),
        externalAvdHome = env["ANDROID_AVD_HOME"]?.let(::Path) ?: (userHome / ".android" / "avd"),
    )

    override fun processesUsing(folder: Path): List<ProcessInUse> {
        val holding = runCatching { WindowsRestartManager.processesUsing(folder) }.getOrDefault(emptyList())
        return (holding + super.processesUsing(folder)).distinctBy { it.pid }
    }

    override fun emulatorLaunchPaths(sdk: Path, avdHome: Path, avdName: String): EmulatorLaunchPaths? =
        WindowsEmulatorPaths.resolve(sdk, avdHome, avdName, env)

    override fun appInstaller(): AppInstaller = WindowsAppInstaller(env)

    override fun launchPathFolders(): List<Path> = WindowsEmulatorPaths.roots(env)

    // The emulator's own rule on Windows: %LOCALAPPDATA%\Temp\avd\running. Emulators DroidHub starts get LOCALAPPDATA
    // under a launch folder (see WindowsEmulatorPaths), so theirs are there.
    override fun emulatorDiscoveryDirs(): List<Path> =
        (listOf(localAppData) + launchPathFolders().map { it.resolve("local") }).map { it.resolve("Temp").resolve("avd").resolve("running") }

    /** Windows keeps the accent colour as 0xAABBGGRR under DWM. */
    override fun accentColor(): Int? = runCatching {
        val abgr = com.sun.jna.platform.win32.Advapi32Util.registryGetIntValue(
            com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER, "Software\\Microsoft\\Windows\\DWM", "AccentColor",
        )
        val r = abgr and 0xFF
        val g = (abgr shr 8) and 0xFF
        val b = (abgr shr 16) and 0xFF
        (r shl 16) or (g shl 8) or b
    }.getOrNull()

    private val commandLines = WindowsCommandLines()

    /** The AVD's name is in the command line, which takes a moment to ask for, so that only happens once an emulator is seen running. */
    override suspend fun emulatorProcesses(): List<EmulatorProcess> {
        val found = EmulatorProcesses.running { null }
        val commandLines = commandLines.of(found.map { it.pid })
        // A process with no readable command line stays listed with its AVD unknown, rather than being hidden.
        return found.mapNotNull { process ->
            val commandLine = commandLines[process.pid] ?: return@mapNotNull process
            EmulatorProcesses.avdNameIn(commandLine)?.let { process.copy(avdName = it) }
        }
    }

    override val qemuSearchDirs: List<Path> = listOfNotNull(
        env["ProgramFiles"]?.let { Path(it) / "qemu" },
        env["ProgramW6432"]?.let { Path(it) / "qemu" },
        Path("C:\\msys64\\ucrt64\\bin"),
        Path("C:\\msys64\\mingw64\\bin"),
    ).distinct()

    override fun executableName(base: String) = if (base.endsWith(".exe")) base else "$base.exe"

    override suspend fun probeAccelerator(): AcceleratorStatus {
        // WHPX availability isn't exposed to a non-elevated JVM; the service layer refines this
        // using the authoritative `emulator -accel-check`/`qemu -accel help` when those tools exist.
        return AcceleratorStatus(
            AcceleratorKind.WHPX,
            usable = true,
            detail = "Not checked yet",
            remedyJa = "「Windows の機能の有効化または無効化」で「Windows ハイパーバイザー プラットフォーム」を有効にして再起動してください。",
            remedyEn = "Enable \"Windows Hypervisor Platform\" in \"Turn Windows features on or off\", then reboot.",
        )
    }

    // kernel-irqchip=off avoids the common WHPX failure on recent Windows builds with QEMU.
    override fun qemuAccelArgs(status: AcceleratorStatus) =
        if (status.usable) listOf("-accel", "whpx,kernel-irqchip=off") else listOf("-accel", "tcg")

    override fun qemuCpuModel(status: AcceleratorStatus) = "max"

    override fun notes(): List<PlatformNote> = buildList {
        add(PlatformNote(
            "Android Emulator の AEHD ドライバーは 2026-12-31 で提供終了予定です。WHPX を利用してください。",
            "The Android Emulator AEHD driver is scheduled to sunset on 2026-12-31. Use WHPX instead.",
        ))
        if (host.arch == HostArch.ARM64) add(PlatformNote(
            "Windows ARM64 向けの Google Android Emulator は SDK Repository で配布されていません。QEMU を使用してください。",
            "The SDK Repository publishes no Google Android Emulator for Windows ARM64. Use QEMU instead.",
        ))
    }

    override fun isRiskyPath(path: Path): Boolean = path.toString().any { it.code > 127 }

    override fun pathRiskNote(paths: List<Path>): PlatformNote? {
        val risky = paths.filter(::isRiskyPath).distinct()
        if (risky.isEmpty()) return null
        val list = risky.joinToString("\n") { "• $it" }
        return PlatformNote(
            "保存先のパスに ASCII 以外の文字が含まれています。Android Emulator は ${AppIdentity.NAME} が ASCII のパスを経由して起動するので、変更は不要です。QEMU で開けない場合は、設定で ASCII のみのパス（例: D:\\${AppIdentity.NAME}Data）に変更してください。\n$list",
            "These storage paths contain non-ASCII characters. ${AppIdentity.NAME} starts the Android Emulator through ASCII paths, so nothing needs changing for it. If QEMU can't open them, switch to an ASCII-only path in Settings (e.g. D:\\${AppIdentity.NAME}Data).\n$list",
        )
    }

    override fun openInFileManager(path: Path) {
        safeRun("explorer.exe", path.toString())
    }

    override fun qemuProvisioner(fetchText: suspend (String) -> String): QemuProvisioner =
        WindowsQemuProvisioner(host, env, fetchText)
}

class MacBackend(override val host: HostInfo, private val env: Map<String, String>) : HostBackend {
    // The emulator's rule on macOS: ~/Library/Caches/TemporaryItems/avd/running.
    override fun emulatorDiscoveryDirs(): List<Path> = listOf(userHome / "Library" / "Caches" / "TemporaryItems" / "avd" / "running")

    private val support = AppIdentity.folder(userHome / "Library" / "Application Support")

    override val locations = DefaultLocations(
        config = support,
        data = support,
        cache = AppIdentity.folder(userHome / "Library" / "Caches"),
        logs = AppIdentity.folder(userHome / "Library" / "Logs"),
        androidSdkCandidates = listOfNotNull(
            env["ANDROID_HOME"]?.let(::Path),
            env["ANDROID_SDK_ROOT"]?.let(::Path),
            userHome / "Library" / "Android" / "sdk",
        ),
        externalAvdHome = env["ANDROID_AVD_HOME"]?.let(::Path) ?: (userHome / ".android" / "avd"),
    )

    override val qemuSearchDirs = listOf(Path("/opt/homebrew/bin"), Path("/usr/local/bin"), Path("/opt/local/bin"))

    override fun executableName(base: String) = base

    override suspend fun probeAccelerator() = AcceleratorStatus(
        AcceleratorKind.HVF,
        usable = true,
        detail = "macOS Hypervisor.framework",
    )

    override fun qemuAccelArgs(status: AcceleratorStatus) =
        if (status.usable) listOf("-accel", "hvf") else listOf("-accel", "tcg")

    override fun qemuCpuModel(status: AcceleratorStatus) = if (status.usable) "host" else "max"

    override fun notes(): List<PlatformNote> = buildList {
        if (host.arch == HostArch.ARM64) add(PlatformNote(
            "Apple Silicon では arm64-v8a イメージのみハードウェア支援で動作します。Android-x86 は QEMU のソフトウェアエミュレーション (TCG) となり非常に低速です。",
            "On Apple Silicon only arm64-v8a images are hardware accelerated. Android-x86 runs under QEMU software emulation (TCG) and is very slow.",
        ))
        add(PlatformNote(
            "macOS 向け DMG のビルドと署名は macOS 上でのみ実行できます。",
            "Building and signing the macOS DMG can only be done on macOS.",
        ))
    }

    override fun isRiskyPath(path: Path): Boolean = false

    override fun pathRiskNote(paths: List<Path>): PlatformNote? = null

    override fun openInFileManager(path: Path) {
        safeRun("open", path.toString())
    }

    override fun qemuProvisioner(fetchText: suspend (String) -> String): QemuProvisioner =
        MacQemuProvisioner(host, fetchText)
}

class LinuxBackend(override val host: HostInfo, private val env: Map<String, String>) : HostBackend {
    // The emulator's rule on Linux: $XDG_RUNTIME_DIR/avd/running, or /tmp/android-$USER/avd/running without it.
    override fun emulatorDiscoveryDirs(): List<Path> = listOfNotNull(
        env["XDG_RUNTIME_DIR"]?.let { Path(it) / "avd" / "running" },
        Path(System.getProperty("java.io.tmpdir")) / "android-${env["USER"] ?: System.getProperty("user.name")}" / "avd" / "running",
    )

    private val xdgData = env["XDG_DATA_HOME"]?.let(::Path) ?: (userHome / ".local" / "share")
    private val xdgConfig = env["XDG_CONFIG_HOME"]?.let(::Path) ?: (userHome / ".config")
    private val xdgCache = env["XDG_CACHE_HOME"]?.let(::Path) ?: (userHome / ".cache")
    private val xdgState = env["XDG_STATE_HOME"]?.let(::Path) ?: (userHome / ".local" / "state")

    override val locations = DefaultLocations(
        config = AppIdentity.folder(xdgConfig, "droidhub", "droidlab"),
        data = AppIdentity.folder(xdgData, "droidhub", "droidlab"),
        cache = AppIdentity.folder(xdgCache, "droidhub", "droidlab"),
        logs = AppIdentity.folder(xdgState, "droidhub", "droidlab") / "logs",
        androidSdkCandidates = listOfNotNull(
            env["ANDROID_HOME"]?.let(::Path),
            env["ANDROID_SDK_ROOT"]?.let(::Path),
            userHome / "Android" / "Sdk",
        ),
        externalAvdHome = env["ANDROID_AVD_HOME"]?.let(::Path) ?: (userHome / ".android" / "avd"),
    )

    override val qemuSearchDirs = listOf(Path("/usr/bin"), Path("/usr/local/bin"), Path("/usr/libexec"), Path("/snap/bin"))

    override fun executableName(base: String) = base

    override suspend fun probeAccelerator(): AcceleratorStatus {
        val kvm = Path("/dev/kvm")
        return when {
            !kvm.exists() -> AcceleratorStatus(
                AcceleratorKind.KVM, false, "/dev/kvm not found",
                "BIOS/UEFI で仮想化支援を有効にし、KVM モジュールをロードしてください（例: sudo modprobe kvm_intel）。",
                "Enable virtualization in BIOS/UEFI and load the KVM module (e.g. sudo modprobe kvm_intel).",
            )
            !Files.isReadable(kvm) || !Files.isWritable(kvm) -> AcceleratorStatus(
                AcceleratorKind.KVM, false, "/dev/kvm permission denied",
                "ユーザーを kvm グループに追加して再ログインしてください: sudo usermod -aG kvm \$USER",
                "Add your user to the kvm group and log in again: sudo usermod -aG kvm \$USER",
            )
            else -> AcceleratorStatus(AcceleratorKind.KVM, true, "/dev/kvm is accessible")
        }
    }

    override fun qemuAccelArgs(status: AcceleratorStatus) =
        if (status.usable) listOf("-accel", "kvm") else listOf("-accel", "tcg")

    override fun qemuCpuModel(status: AcceleratorStatus) = if (status.usable) "host" else "max"

    override fun notes(): List<PlatformNote> = buildList {
        if (host.arch == HostArch.ARM64) add(PlatformNote(
            "Linux ARM64 向けの Google Android Emulator は SDK Repository で配布されていません。QEMU を使用してください。",
            "The SDK Repository publishes no Google Android Emulator for Linux ARM64. Use QEMU instead.",
        ))
    }

    override fun isRiskyPath(path: Path): Boolean = false

    override fun pathRiskNote(paths: List<Path>): PlatformNote? = null

    override fun openInFileManager(path: Path) {
        safeRun("xdg-open", path.toString())
    }

    override fun qemuProvisioner(fetchText: suspend (String) -> String): QemuProvisioner =
        LinuxQemuProvisioner(host, ::findOnPath)
}
