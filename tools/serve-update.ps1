param([int]$Port = 8765)

$root = Split-Path $PSScriptRoot -Parent
$ips = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
    Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } |
    Select-Object -ExpandProperty IPAddress

$listener = New-Object System.Net.HttpListener
$listener.Prefixes.Add("http://+:$Port/")
try {
    $listener.Start()
} catch {
    $listener = New-Object System.Net.HttpListener
    $listener.Prefixes.Add("http://localhost:$Port/")
    $listener.Start()
}

Write-Host "CarLauncher local update server running on port $Port"
foreach ($ip in $ips) { Write-Host "  Enter in Update source on phone: http://$ip`:$Port" }
Write-Host "Press Ctrl+C to stop."

while ($listener.IsListening) {
    $ctx = $listener.GetContext()
    $path = $ctx.Request.Url.AbsolutePath
    $file = switch ($path) {
        '/app/AndroidManifest.xml' { Join-Path $root 'app\AndroidManifest.xml' }
        '/car-launcher.apk'        { Join-Path $root 'car-launcher.apk' }
        default                    { $null }
    }
    if ($file -and (Test-Path $file)) {
        $bytes = [System.IO.File]::ReadAllBytes($file)
        $ctx.Response.ContentLength64 = $bytes.Length
        $ctx.Response.ContentType = if ($path.EndsWith('.apk')) { 'application/vnd.android.package-archive' } else { 'application/xml' }
        $ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
    } else {
        $ctx.Response.StatusCode = 404
    }
    $ctx.Response.Close()
}
