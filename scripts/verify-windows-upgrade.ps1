# Proves that a new MSI replaces an installed copy in place, the way a user's update does, and that app data survives.
#
# It builds installers under a separate product name and upgrade code, so a real DroidHub installation is never touched.
# Everything is installed per user without elevation and uninstalled at the end. Run from the repository root.
#
#   powershell -ExecutionPolicy Bypass -File scripts\verify-windows-upgrade.ps1
$ErrorActionPreference = 'Stop'

$name = 'DroidHubUpgradeCheck'
$uuid = '0d5b7c54-2f7e-4a0c-9d3b-5f2f8a6e1c77'
$work = Join-Path $PSScriptRoot '..\build\upgrade-check'
$local = $env:LOCALAPPDATA
$dataDir = Join-Path $local $name          # Where the app keeps its data, and where 0.1.0 also put the program.
$programDir = Join-Path $local "${name}App"
$failures = 0

function Check($label, $ok) {
    if ($ok) { Write-Output "PASS  $label" } else { Write-Output "FAIL  $label"; $script:failures++ }
}

function Build-Msi($version, $build, $installPath, $target) {
    & .\gradlew.bat :app:packageMsi "-Pdroidhub.version=$version" "-Pdroidhub.build=$build" "-Pdroidhub.packageName=$name" "-Pdroidhub.upgradeUuid=$uuid" "-Pdroidhub.installPath=$installPath" --console=plain -q
    if ($LASTEXITCODE -ne 0) { throw "Packaging $version.$build failed" }
    Copy-Item "app\build\installers\$version.$build\main\msi\$name-$version.$build.msi" $target -Force
}

function Msi($arguments) {
    return (Start-Process msiexec.exe -ArgumentList $arguments -Wait -PassThru).ExitCode
}

function Installed-Products {
    $installer = New-Object -ComObject WindowsInstaller.Installer
    $found = @()
    foreach ($code in $installer.RelatedProducts("{$uuid}")) { $found += $installer.ProductInfo($code, 'VersionString') }
    return $found
}

function Stop-CheckApp {
    Get-Process -Name $name -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
}

New-Item -ItemType Directory -Force $work | Out-Null
$work = (Resolve-Path $work).Path  # msiexec can't open a path containing "..".
$v1 = Join-Path $work 'v1.msi'; $v2 = Join-Path $work 'v2.msi'; $v3 = Join-Path $work 'v3.msi'; $v4 = Join-Path $work 'v4.msi'

# v1 uses the old layout: the program in the data folder, like the 0.1.0 installers.
Build-Msi '0.1' 0 $name $v1
Build-Msi '0.2' 1 "${name}App" $v2
Build-Msi '0.2' 2 "${name}App" $v3
Build-Msi '0.2' 3 "${name}App" $v4

try {
    Check 'first install of the old layout succeeds' ((Msi "/i `"$v1`" /qn /norestart /l*v `"$work\v1.log`"") -eq 0)
    Check 'version 0.1.0 is registered' (@(Installed-Products) -contains '0.1.0')
    Check 'program is in the old location' (Test-Path "$dataDir\$name.exe")

    Check 'installing a newer version succeeds over 0.1.0' ((Msi "/i `"$v2`" /qn /norestart /l*v `"$work\v2.log`"") -eq 0)
    $products = @(Installed-Products)
    Check 'exactly one copy is registered, the new one' ($products.Count -eq 1 -and $products[0] -eq '0.2.1')
    Check 'program moved to the new location' (Test-Path "$programDir\$name.exe")
    Check 'old program files are gone' (-not (Test-Path "$dataDir\$name.exe") -and -not (Test-Path "$dataDir\app"))

    # From here on the data folder holds only data, as it does for every new-layout install.
    New-Item -ItemType Directory -Force "$dataDir\images" | Out-Null
    Set-Content "$dataDir\images\user-data.txt" 'keep me'

    Check 'a same-location update succeeds' ((Msi "/i `"$v3`" /qn /norestart /l*v `"$work\v3.log`"") -eq 0)
    $products = @(Installed-Products)
    Check 'the update replaced the previous build' ($products.Count -eq 1 -and $products[0] -eq '0.2.2')
    Check 'the updated program is in place' (Test-Path "$programDir\$name.exe")
    Check 'app data survives an update' ((Test-Path "$dataDir\images\user-data.txt") -and (Get-Content "$dataDir\images\user-data.txt") -eq 'keep me')

    # jpackage allows going back to an older build, which is how a bad update gets undone.
    $code = Msi "/i `"$v2`" /qn /norestart /l*v `"$work\downgrade.log`""
    $products = @(Installed-Products)
    Check "an older installer rolls back cleanly (exit $code)" ($code -eq 0 -and $products.Count -eq 1 -and $products[0] -eq '0.2.1')
    Check 'app data survives a rollback' (Test-Path "$dataDir\images\user-data.txt")

    # Updating while the app is open: whatever Windows Installer does, the program must not end up half replaced.
    $running = Start-Process "$programDir\$name.exe" -PassThru
    Start-Sleep -Seconds 10
    $code = Msi "/i `"$v4`" /qn /norestart /l*v `"$work\running.log`""
    Write-Output "NOTE  updating while the app runs: exit $code, registered: $(@(Installed-Products) -join ',')"
    Stop-CheckApp
    Start-Sleep -Seconds 2
    if ($code -ne 0 -and $code -ne 3010) {
        Check 'after the refused update, closing the app and retrying works' ((Msi "/i `"$v4`" /qn /norestart /l*v `"$work\retry.log`"") -eq 0)
    }
    Check 'the update while running ends on the new version' (@(Installed-Products) -contains '0.2.3')
    Check 'the program is still complete' ((Test-Path "$programDir\$name.exe") -and (Test-Path "$programDir\runtime"))
}
finally {
    Stop-CheckApp
    foreach ($msi in @($v4, $v3, $v2, $v1)) { Msi "/x `"$msi`" /qn /norestart" | Out-Null }
}
Check 'uninstalling leaves the app data in place' (Test-Path "$dataDir\images\user-data.txt")
Check 'uninstalling removes the program' (-not (Test-Path "$programDir\$name.exe"))
Check 'nothing stays registered after uninstalling' (@(Installed-Products).Count -eq 0)
Remove-Item -Recurse -Force $dataDir, $programDir -ErrorAction SilentlyContinue

if ($failures -gt 0) { Write-Output "$failures check(s) failed"; exit 1 }
Write-Output 'All upgrade checks passed'
