param(
    [string]$Ip = '',
    [switch]$WatchMcu,
    [string]$Out = 'device-report.txt'
)

$ErrorActionPreference = 'Stop'
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk.Trim().TrimEnd('\', '/') 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

if ($Ip) {
    Write-Host "Connecting to $Ip`:5555 ..."
    & $adb connect "$Ip`:5555" | Out-Host
}

$report = New-Object System.Collections.Generic.List[string]
function Add([string]$header, [string[]]$body) {
    $report.Add("=== $header ===")
    foreach ($l in $body) { $report.Add($l) }
    $report.Add('')
}
function Sh([string]$cmd) {
    return @(& $adb shell $cmd 2>&1 | ForEach-Object { $_.ToString().TrimEnd() })
}

Write-Host 'Collecting Topway T5 device report...'
Add 'ADB devices' @(& $adb devices -l 2>&1 | ForEach-Object { $_.ToString() })
Add 'Version / hardware properties' (Sh "getprop | grep -iE 'ro\.build\.version|ro\.product\.(model|brand|name|device)|ro\.hardware|ro\.board|ro\.chipset|persist\.adb|ro\.build\.display|ro\.build\.id'")
Add 'Screen' ((Sh 'wm size') + (Sh 'wm density'))
Add 'User-installed packages (pm list packages -3)' (Sh 'pm list packages -3')
Add 'Vendor / car packages' (Sh "pm list packages | grep -iE 'tw|topway|mcu|car|radio|tuner|music|bt|bluetooth|navi|map|zlink|carplay|eq|dsp|setting|launcher|dofun|fyt|syu|mcu'" )
Add 'Default home activity' (Sh 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME')
Add 'Current focused activity' (Sh 'dumpsys activity activities | grep -i mResumedActivity')
Add 'Serial / socket devices' (Sh 'ls -l /dev/ttyS* /dev/ttyUSB* /dev/socket 2>/dev/null')
Add 'Enabled notification listeners' (Sh 'settings get secure enabled_notification_listeners')
Add 'Audio / display settings' ((Sh 'settings get system screen_brightness') + (Sh 'settings get system screen_brightness_mode'))

$utf8 = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllLines((Join-Path $PSScriptRoot $Out), $report, $utf8)
$report | ForEach-Object { Write-Host $_ }
Write-Host "Saved report to $(Join-Path $PSScriptRoot $Out)" -ForegroundColor Green

if ($WatchMcu) {
    Write-Host ''
    Write-Host 'Clear logcat, then press steering wheel buttons / change gear / toggle headlights,' -ForegroundColor Yellow
    Write-Host 'then come back here and press ENTER (wait up to ~15 seconds while pressing).' -ForegroundColor Yellow
    & $adb logcat -c | Out-Null
    Read-Host 'Press ENTER when done'
    Write-Host 'Capturing recent logcat + broadcast history...'
    $cap = New-Object System.Collections.Generic.List[string]
    $cap.Add('=== logcat (MCU/key/broadcast lines) ===')
    $log = & $adb logcat -d -v time -t 6000 2>&1 | ForEach-Object { $_.ToString() }
    foreach ($l in $log) {
        if ($l -match '(?i)mcu|keycode|gear|rpm|illum|acc|steering|topway|com\.tw\.|broadcast|Intent|dumpsys') {
            $cap.Add($l)
        }
    }
    $cap.Add('')
    $cap.Add('=== dumpsys activity broadcasts (filtered) ===')
    $bc = Sh 'dumpsys activity broadcasts'
    foreach ($l in $bc) {
        if ($l -match '(?i)mcu|topway|com\.tw\.|key|gear|rpm|illum') { $cap.Add($l) }
    }
    $capFile = Join-Path $PSScriptRoot 'mcu-capture.txt'
    [System.IO.File]::WriteAllLines($capFile, $cap, $utf8)
    Write-Host "Saved MCU capture to $capFile" -ForegroundColor Green
    $cap | Select-Object -First 80 | ForEach-Object { Write-Host $_ }
}
