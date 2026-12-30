param(
    [string]$Ip = '',
    [switch]$Check,
    [switch]$Offline,
    [switch]$NoHome,
    [switch]$Undo
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk.Trim().TrimEnd('\', '/') 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

if ($Ip) { & $adb connect "$Ip`:5555" | Out-Host }

if ($Check) {
    & $adb devices -l
    Write-Host 'Android: ' (& $adb shell getprop ro.build.version.release)
    Write-Host 'Model:   ' (& $adb shell getprop ro.product.model)
    Write-Host 'Screen:  ' (& $adb shell wm size)
    exit 0
}

if ($Undo) {
    Write-Host 'Removing CarLauncher Lite (stock home returns automatically)...'
    & $adb uninstall com.carlauncher
    exit $LASTEXITCODE
}

$apk = Join-Path $root $(if ($Offline) { 'car-launcher-offline.apk' } else { 'car-launcher.apk' })
if (-not (Test-Path $apk)) { throw "APK not found: $apk. Run .\build.ps1 first." }

Write-Host "Installing $apk ..."
& $adb install -r $apk
if ($LASTEXITCODE -ne 0) { throw 'adb install failed' }

Write-Host 'Granting GPS permission...'
& $adb shell pm grant com.carlauncher android.permission.ACCESS_FINE_LOCATION | Out-Null
Write-Host 'Granting media / now-playing listener...'
& $adb shell cmd notification allow_listener com.carlauncher/com.carlauncher.MediaListenerService | Out-Null
Write-Host 'Allowing floating < BACK button over other apps...'
& $adb shell appops set com.carlauncher SYSTEM_ALERT_WINDOW allow | Out-Null

if (-not $NoHome) {
    Write-Host 'Setting CarLauncher Lite as default Home...'
    & $adb shell cmd package set-home-activity com.carlauncher/.MainActivity
    Start-Sleep -Seconds 2
    Write-Host 'Current home:'
    & $adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
    Write-Host ''
    Write-Host 'Wait ~10 seconds before rebooting so Android saves the Home choice.' -ForegroundColor Yellow
} else {
    Write-Host 'Open "CarLauncher Lite" from the app drawer to test it first (Home not changed).'
}

Write-Host ''
Write-Host 'To undo: .\tools\install.ps1 -Undo   (or Android Settings > Default apps > Home app)' -ForegroundColor DarkGray
