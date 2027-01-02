param(
    [switch]$Offline,   # build without INTERNET permission (no weather feature)
    [switch]$Clean
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$sdk = $sdk.Trim().TrimEnd('\', '/')

$androidJar = Join-Path $sdk 'platforms\android-37.0\android.jar'
$buildTools = Join-Path $sdk 'build-tools\37.0.0'
$aapt2      = Join-Path $buildTools 'aapt2.exe'
$d8         = Join-Path $buildTools 'd8.bat'
$zipalign   = Join-Path $buildTools 'zipalign.exe'
$apksigner  = Join-Path $buildTools 'apksigner.bat'
$adb        = Join-Path $sdk 'platform-tools\adb.exe'

foreach ($tool in @($androidJar, $aapt2, $d8, $zipalign, $apksigner)) {
    if (-not (Test-Path $tool)) { throw "Missing Android SDK component: $tool" }
}

$javaBin = Split-Path (Get-Command javac -ErrorAction Stop).Source
if (-not (Test-Path (Join-Path $javaBin 'jar.exe'))) {
    $fallback = 'C:\Program Files\Java\jdk-17\bin'
    if (Test-Path (Join-Path $fallback 'jar.exe')) { $javaBin = $fallback }
    else { throw 'Cannot locate jar.exe / keytool.exe (JDK bin directory)' }
}
$jar = Join-Path $javaBin 'jar.exe'
$keytool = Join-Path $javaBin 'keytool.exe'

$build = Join-Path $root 'build'
if ($Clean -and (Test-Path $build)) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force -Path $build | Out-Null
$gen = Join-Path $build 'gen'
$classes = Join-Path $build 'classes'
New-Item -ItemType Directory -Force -Path $gen, $classes | Out-Null

# 1. Manifest (optionally strip INTERNET)
$manifest = Join-Path $build 'AndroidManifest.xml'
$manifestText = Get-Content -Raw (Join-Path $root 'app\AndroidManifest.xml')
if ($Offline) {
    $manifestText = $manifestText -replace '(?m)^\s*<!-- OFFLINE_BUILD[^\n]*\n', ''
    $manifestText = $manifestText -replace '(?m)^\s*<uses-permission android:name="android.permission.INTERNET"\s*/>\s*\n', ''
}
[System.IO.File]::WriteAllText($manifest, $manifestText, (New-Object System.Text.UTF8Encoding($false)))

# 2. Resources
$resZip = Join-Path $build 'res.zip'
& $aapt2 compile --dir (Join-Path $root 'app\res') -o $resZip
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

$baseApk = Join-Path $build 'base.apk'
$assetsArg = @()
$assetsDir = Join-Path $root 'app\assets'
if (Test-Path $assetsDir) { $assetsArg = @('-A', $assetsDir) }
& $aapt2 link -o $baseApk -I $androidJar --manifest $manifest @assetsArg `
    --java $gen --auto-add-overlay --min-sdk-version 26 --target-sdk-version 33 $resZip
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

# 3. Java
$sources = @(Get-ChildItem -Recurse -Filter '*.java' (Join-Path $root 'app\java') | ForEach-Object { $_.FullName })
$sources += (Get-ChildItem -Recurse -Filter 'R.java' $gen | ForEach-Object { $_.FullName })
$sourcesFile = Join-Path $build 'sources.txt'
[System.IO.File]::WriteAllLines($sourcesFile, $sources, (New-Object System.Text.UTF8Encoding($false)))

& javac -encoding UTF-8 --release 8 -Xlint:-options -cp $androidJar -d $classes "@$sourcesFile"
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

# 4. Dex
$classesJar = Join-Path $build 'classes.jar'
& $jar cf $classesJar -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'jar failed' }

$dexDir = Join-Path $build 'dex'
New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
$r8Jar = Get-ChildItem (Join-Path $sdk 'cmdline-tools\latest\lib\external\com\android\tools\r8') -Recurse -Filter 'r8-*.jar' -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
$pgConf = Join-Path $root 'app\proguard.pro'
if ($r8Jar -and (Test-Path $pgConf)) {
    & java -cp $r8Jar com.android.tools.r8.R8 --release --min-api 26 --lib $androidJar --pg-conf $pgConf --output $dexDir $classesJar
    if ($LASTEXITCODE -ne 0) { throw 'r8 failed' }
} else {
    & $d8 --release --min-api 26 --lib $androidJar --output $dexDir $classesJar
    if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }
}

# 5. Normalize any Windows backslashes in asset paths and add classes.dex (leaving resources.arsc untouched as STORE)
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open($baseApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    $toRename = @($archive.Entries | Where-Object { $_.FullName -like '*\*' })
    foreach ($old in $toRename) {
        $newName = $old.FullName -replace '\\', '/'
        $ms = New-Object System.IO.MemoryStream
        $in = $old.Open()
        try { $in.CopyTo($ms) } finally { $in.Dispose() }
        $bytes = $ms.ToArray()
        $ms.Dispose()
        $old.Delete()
        $ne = $archive.CreateEntry($newName, [System.IO.Compression.CompressionLevel]::NoCompression)
        $out = $ne.Open()
        try { $out.Write($bytes, 0, $bytes.Length) } finally { $out.Dispose() }
    }
    $existing = $archive.GetEntry('classes.dex')
    if ($existing) { $existing.Delete() }
    $entry = $archive.CreateEntry('classes.dex', [System.IO.Compression.CompressionLevel]::NoCompression)
    $dexStream = [System.IO.File]::OpenRead((Join-Path $dexDir 'classes.dex'))
    try {
        $out = $entry.Open()
        try { $dexStream.CopyTo($out) } finally { $out.Dispose() }
    } finally { $dexStream.Dispose() }
} finally { $archive.Dispose() }

$aligned = Join-Path $build 'aligned.apk'
& $zipalign -p -f 4 $baseApk $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

# 6. Sign with a persistent local key so updates install cleanly
$keyDir = Join-Path $env:USERPROFILE '.carlauncher'
New-Item -ItemType Directory -Force -Path $keyDir | Out-Null
$keystore = Join-Path $keyDir 'debug.keystore'
if (-not (Test-Path $keystore)) {
    & $keytool -genkeypair -keystore $keystore -storepass carlauncher -keypass carlauncher `
        -alias carlauncher -keyalg RSA -keysize 2048 -validity 10000 `
        -dname 'CN=CarLauncher Lite, O=Local, C=XX' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}

$outApk = Join-Path $root ('car-launcher' + $(if ($Offline) { '-offline' } else { '' }) + '.apk')
& $apksigner sign --ks $keystore --ks-pass pass:carlauncher --key-pass pass:carlauncher `
    --out $outApk $aligned
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }
& $apksigner verify --print-certs $outApk | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'apksigner verify failed' }

$sizeKb = [math]::Round((Get-Item $outApk).Length / 1KB, 1)
Write-Host "Built $outApk ($sizeKb KB)" -ForegroundColor Green
if (Test-Path $adb) { Write-Host "ADB: $adb" -ForegroundColor DarkGray }
