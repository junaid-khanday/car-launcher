param(
    [switch]$Build,
    [switch]$Offline,
    [switch]$NoHome,
    [string]$Avd = 'CarT5_1280x720',
    [string]$Screenshot = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$sdk = $sdk.Trim().TrimEnd('\', '/')
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$avdmgr = Join-Path $sdk 'cmdline-tools\latest\bin\avdmanager.bat'
$emulator = Join-Path $sdk 'emulator\emulator.exe'
$image = 'system-images;android-37.0;google_apis_playstore;x86_64'

if ($Build) {
    & (Join-Path $root 'build.ps1') $(if ($Offline) { '-Offline' })
}

# Create a compact car-sized AVD (1024x576 @ 160 dpi, landscape) if it does not exist yet
$avdIni = Join-Path $env:USERPROFILE ".android\avd\$Avd.ini"
if (-not (Test-Path $avdIni)) {
    Write-Host "Creating AVD $Avd ..."
    'no' | & $avdmgr create avd -n $Avd -k $image --force | Out-Null
    $cfg = Join-Path $env:USERPROFILE ".android\avd\$Avd.avd\config.ini"
    $text = Get-Content -Raw $cfg
    $text = $text -replace '(?m)^hw\.lcd\.width=.*$', 'hw.lcd.width=1024'
    $text = $text -replace '(?m)^hw\.lcd\.height=.*$', 'hw.lcd.height=576'
    $text = $text -replace '(?m)^hw\.lcd\.density=.*$', 'hw.lcd.density=160'
    $text = $text -replace '(?m)^hw\.initialOrientation=.*$', 'hw.initialOrientation=landscape'
    $text = $text -replace '(?m)^skin\..*$', ''
    [System.IO.File]::WriteAllText($cfg, $text, (New-Object System.Text.UTF8Encoding($false)))
}

$deviceList = (& $adb devices) -join "`n"
if ($deviceList -notmatch '(?m)^emulator-\d+\s+device\b') {
    Write-Host "Starting emulator $Avd ..."
    Start-Process -FilePath $emulator -ArgumentList @('-avd', $Avd, '-scale', '0.85', '-no-snapshot-load', '-no-boot-anim')
}

Write-Host 'Waiting for Android to finish booting...'
& $adb wait-for-device
for ($i = 0; $i -lt 90; $i++) {
    $boot = (& $adb shell getprop sys.boot_completed) -join ''
    if ($boot.Trim() -eq '1') { break }
    Start-Sleep -Seconds 2
}
Start-Sleep -Seconds 4   # let system services (package, notification) come up
& $adb shell input keyevent 82 | Out-Null # unlock if locked

$apk = Join-Path $root $(if ($Offline) { 'car-launcher-offline.apk' } else { 'car-launcher.apk' })
if (-not (Test-Path $apk)) { throw "APK not found: $apk. Run .\build.ps1 first (or -Build)." }

Write-Host "Installing $apk ..."
& $adb install -r $apk
& $adb shell pm grant com.carlauncher android.permission.ACCESS_FINE_LOCATION
& $adb shell cmd notification allow_listener com.carlauncher/com.carlauncher.MediaListenerService
& $adb shell appops set com.carlauncher SYSTEM_ALERT_WINDOW allow | Out-Null

if (-not $NoHome) {
    & $adb shell cmd package set-home-activity com.carlauncher/.MainActivity
    Start-Sleep -Seconds 2
}

& $adb shell am force-stop com.carlauncher
& $adb shell am start -n com.carlauncher/.MainActivity
Start-Sleep -Seconds 3

# Dismiss the first-run guided setup so the launcher shows the home screen
$focus = (& $adb shell dumpsys window | Select-String 'mCurrentFocus') -join ''
if ($focus -match 'SetupActivity') {
    & $adb shell input tap 100 60 | Out-Null
    Start-Sleep -Milliseconds 800
}

if ($Screenshot) {
    $shot = Join-Path $PSScriptRoot $Screenshot
    & $adb shell screencap -p /sdcard/car-launcher-shot.png | Out-Null
    & $adb pull /sdcard/car-launcher-shot.png $shot | Out-Null
    Write-Host "Screenshot saved to $shot" -ForegroundColor Green
}
Write-Host "Screen: $((& $adb shell wm size) -join ' ')" -ForegroundColor DarkGray
Write-Host 'Tips: rotate with [Ctrl+F11/F12] in the emulator, open Settings with: .\tools\install.ps1 -Check' -ForegroundColor DarkGray
