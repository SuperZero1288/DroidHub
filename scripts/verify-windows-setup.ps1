# Checks the real single-file setup end to end: install, reinstall, an update held back by a running copy, the app
# starting from the installed folder, uninstall, and moving over from an MSI install.
#
# Everything runs under a separate name (DROIDHUB_INSTALL_ID), with its own folders and registration, so a real
# DroidHub installation is never touched. The MSI part builds a test MSI under that same separate name.
#
#   powershell -ExecutionPolicy Bypass -File scripts\verify-windows-setup.ps1 [-SkipMsi]
param([switch]$SkipMsi)
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

$id = 'DroidHubSetupCheck'
$uuid = '5e3c9a1d-7b2f-4c86-a0d4-1f6e8b2c9d35'
$setup = Get-ChildItem 'app\build\installers' -Recurse -Filter 'DroidHub-Setup-*.exe' | Sort-Object LastWriteTime | Select-Object -Last 1
if (-not $setup) { throw 'Build the setup first: gradlew :app:packageSetup' }
$version = $setup.BaseName.Substring('DroidHub-Setup-'.Length)
$key = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\$id"
$failures = 0
function Check($label, $ok) { if ($ok) { "PASS  $label" } else { "FAIL  $label"; $script:failures++ } }

$sandbox = Join-Path ([IO.Path]::GetTempPath()) 'droidhub-setup-check'
if (Test-Path $sandbox) { Remove-Item $sandbox -Recurse -Force }
$saved = @{ LOCALAPPDATA = $env:LOCALAPPDATA; APPDATA = $env:APPDATA; TEMP = $env:TEMP; TMP = $env:TMP }
$desktop = [Environment]::GetFolderPath('Desktop')

function Use-Sandbox($realLocal) {
    New-Item -ItemType Directory -Force "$sandbox\local", "$sandbox\roaming", "$sandbox\temp" | Out-Null
    $env:DROIDHUB_INSTALL_ID = $id
    if (-not $realLocal) { $env:LOCALAPPDATA = "$sandbox\local" }
    $env:APPDATA = "$sandbox\roaming"
    $env:TEMP = "$sandbox\temp"
    $env:TMP = "$sandbox\temp"
}
function Leave-Sandbox {
    Remove-Item Env:\DROIDHUB_INSTALL_ID -ErrorAction SilentlyContinue
    foreach ($k in $saved.Keys) { Set-Item "Env:\$k" $saved[$k] }
}
function Run($file, $arguments) { (Start-Process $file -ArgumentList $arguments -Wait -PassThru).ExitCode }
function Quiet-Uninstall {
    $command = (Get-ItemProperty $key).QuietUninstallString
    $exe = $command.Substring(1, $command.IndexOf('"', 1) - 1)
    Run $exe @('--uninstall', '--quiet') | Out-Null
}
function Wait-Until($seconds, $condition) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) { if (& $condition) { return $true }; Start-Sleep -Milliseconds 500 }
    return $false
}
function Start-Installed($dir) {
    $p = Start-Process (Join-Path $dir 'DroidHub.exe') -PassThru
    Start-Sleep -Seconds 20
    return $p
}

# The real installation, to prove afterwards that nothing here changed it.
$real = Get-ChildItem 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall', 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall' -ErrorAction SilentlyContinue |
    ForEach-Object { Get-ItemProperty $_.PSPath } | Where-Object { $_.DisplayName -in 'DroidLab', 'DroidHub' } | ForEach-Object { "$($_.PSChildName)=$($_.DisplayVersion)" }

try {
    "--- Fresh install of $($setup.Name), in a sandbox"
    Use-Sandbox $false
    $program = "$sandbox\local\${id}App"
    Check 'the setup ends without error' ((Run $setup.FullName '--quiet') -eq 0)
    Check 'the app is in its folder' (Test-Path "$program\DroidHub.exe")
    Check "registered as version $version" ((Get-ItemProperty $key -ErrorAction SilentlyContinue).DisplayVersion -eq $version)
    Check 'a Start menu shortcut exists' (Test-Path "$sandbox\roaming\Microsoft\Windows\Start Menu\Programs\$id.lnk")
    Check 'no desktop shortcut without asking for one' (-not (Test-Path (Join-Path $desktop "$id.lnk")))
    Check 'the unpacked setup was cleaned up' (-not (Get-ChildItem "$sandbox\temp" -Filter 'DroidHub-Setup-*' -ErrorAction SilentlyContinue))

    $app = Start-Installed $program
    Check 'the installed app starts and keeps running' (-not $app.HasExited)
    $log = "$sandbox\local\DroidHub\Logs\droidhub.log"
    Check 'and logs no crash' (-not ((Test-Path $log) -and (Select-String -LiteralPath $log -Pattern 'ERROR Crash' -Quiet)))

    "--- An update while the app runs is held back"
    Check 'the setup reports failure' ((Run $setup.FullName '--quiet') -ne 0)
    Check 'and the running copy is untouched' ((Test-Path "$program\DroidHub.exe") -and -not (Test-Path "$program.new"))
    Stop-Process -Id $app.Id -Force
    $app.WaitForExit(10000) | Out-Null
    Start-Sleep -Seconds 2

    "--- Installing again over it"
    (Get-Item "$program\app").LastWriteTime | Out-Null
    Set-Content "$program\app\left-over.txt" 'old'
    Check 'the setup ends without error' ((Run $setup.FullName '--quiet') -eq 0)
    Check 'files of the old copy are gone' (-not (Test-Path "$program\app\left-over.txt"))
    Check 'no staging or old folder remains' (-not (Test-Path "$program.new") -and -not (Test-Path "$program.old"))

    "--- Uninstall from its registration"
    Quiet-Uninstall
    Check 'the program folder is removed' (Wait-Until 60 { -not (Test-Path $program) })
    Check 'the registration is removed' (-not (Test-Path $key))
    Check 'the Start menu shortcut is removed' (-not (Test-Path "$sandbox\roaming\Microsoft\Windows\Start Menu\Programs\$id.lnk"))
    Check 'data stays without --remove-data' (Test-Path "$sandbox\local\DroidHub")
    Check 'the uninstaller copy removes itself' (Wait-Until 20 { -not (Get-ChildItem "$sandbox\temp" -Filter "$id-Uninstall-*" -ErrorAction SilentlyContinue) })
    Leave-Sandbox

    "--- Taking over an install under an earlier name"
    Use-Sandbox $false
    $env:DROIDHUB_INSTALL_ID = "${id}Old"
    Check 'the earlier-named copy installs' ((Run $setup.FullName '--quiet') -eq 0)
    $oldProgram = "$sandbox\local\${id}OldApp"
    Check 'and is there' (Test-Path "$oldProgram\DroidHub.exe")
    $env:DROIDHUB_INSTALL_ID = $id
    $env:DROIDHUB_LEGACY_ID = "${id}Old"
    Check 'the setup under the new name ends without error' ((Run $setup.FullName '--quiet') -eq 0)
    Check 'the new copy is in place' (Test-Path "$sandbox\local\${id}App\DroidHub.exe")
    Check 'the old program is gone' (-not (Test-Path $oldProgram))
    Check 'the old registration is gone' (-not (Test-Path "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\${id}Old"))
    Check 'the old Start menu shortcut is gone' (-not (Test-Path "$sandbox\roaming\Microsoft\Windows\Start Menu\Programs\${id}Old.lnk"))
    Remove-Item Env:\DROIDHUB_LEGACY_ID
    Quiet-Uninstall
    Check 'uninstalled again' (Wait-Until 60 { -not (Test-Path "$sandbox\local\${id}App") -and -not (Test-Path $key) })
    Leave-Sandbox

    if (-not $SkipMsi) {
        "--- Moving over from an MSI install of the same name"
        & .\gradlew.bat :app:packageMsi '-Pdroidhub.version=0.2' '-Pdroidhub.build=9001' "-Pdroidhub.packageName=$id" "-Pdroidhub.upgradeUuid=$uuid" "-Pdroidhub.installPath=${id}App" --console=plain -q
        if ($LASTEXITCODE -ne 0) { throw 'Building the test MSI failed' }
        $msi = "app\build\installers\0.2.9001\main\msi\$id-0.2.9001.msi"
        Check 'the test MSI installs' ((Run 'msiexec.exe' @('/i', "`"$((Resolve-Path $msi).Path)`"", '/qn', '/norestart')) -eq 0)
        $installer = New-Object -ComObject WindowsInstaller.Installer
        Check 'Windows Installer has it' (@($installer.RelatedProducts("{$uuid}")).Count -eq 1)

        Use-Sandbox $true
        $program = Join-Path $saved.LOCALAPPDATA "${id}App"
        Check 'the setup ends without error' ((Run $setup.FullName '--quiet') -eq 0)
        Check 'the MSI install is gone from Windows Installer' (@($installer.RelatedProducts("{$uuid}")).Count -eq 0)
        Check 'the setup copy is in the same folder' (Test-Path "$program\DroidHub.exe")
        Check 'and registered by the setup' ((Get-ItemProperty $key -ErrorAction SilentlyContinue).DisplayVersion -eq $version)
        Quiet-Uninstall
        Check 'uninstalled again' (Wait-Until 60 { -not (Test-Path $program) -and -not (Test-Path $key) })
        Leave-Sandbox
    }
} finally {
    Leave-Sandbox
    Get-Process DroidHub -ErrorAction SilentlyContinue | Where-Object { $_.Path -like "*${id}App*" } | Stop-Process -Force -ErrorAction SilentlyContinue
}

$after = Get-ChildItem 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall', 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall' -ErrorAction SilentlyContinue |
    ForEach-Object { Get-ItemProperty $_.PSPath } | Where-Object { $_.DisplayName -in 'DroidLab', 'DroidHub' } | ForEach-Object { "$($_.PSChildName)=$($_.DisplayVersion)" }
Check "the real DroidLab / DroidHub installation is unchanged ($real)" ("$real" -eq "$after")
if (Test-Path $sandbox) { Remove-Item $sandbox -Recurse -Force -ErrorAction SilentlyContinue }
"$failures failure(s)"
exit $failures
