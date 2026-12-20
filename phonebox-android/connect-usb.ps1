# Connect HP 7 Plus (Android 4.2.2 API 17) over wired USB via ADB forward
# Note: Android 4.2.2 supports `adb forward` (PC -> Tablet) but not `adb reverse`.
# PhoneBox Native runs a local TCP bridge on tablet port 8783 when USB mode is active.

$ErrorActionPreference = "Stop"
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) {
    $sdkAdb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    if (Test-Path $sdkAdb) { $adb = $sdkAdb }
}
if (-not $adb) {
    Write-Error "adb.exe was not found on PATH or at %LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
}

$devices = & $adb devices | Select-String -Pattern "\tdevice$"
if (-not $devices) {
    Write-Host "No authorized USB Android device found. Enable USB Debugging on your HP 7 Plus and plug in Micro-USB." -ForegroundColor Yellow
    & $adb devices
    exit 1
}

Write-Host "Setting up ADB forward tcp:8783 -> tablet:8783 ..."
& $adb forward tcp:8783 tcp:8783

Write-Host "Launching PhoneBox Native on tablet..."
& $adb shell am start -n com.phonebox.lite/.MainActivity | Out-Null

Start-Sleep -Seconds 1
Write-Host "Linking Windows Companion -> USB TCP bridge..."
$resp = Invoke-RestMethod -Uri "http://127.0.0.1:8780/api/local/usb-connect" -Method Post
$resp | ConvertTo-Json -Compress
