# Install the prebuilt QingPing debug APK to a connected Android device.
# Usage: powershell -ExecutionPolicy Bypass -File .\install-apk.ps1
$ErrorActionPreference = 'Stop'

$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$apk = Join-Path $PSScriptRoot 'app\build\outputs\apk\debug\app-debug.apk'

if (-not (Test-Path $adb)) { throw "adb.exe not found at $adb" }
if (-not (Test-Path $apk)) { throw "APK not found at $apk" }

& $adb start-server | Out-Null
$devices = @(& $adb devices | Where-Object { $_ -match "`tdevice$" })

if ($devices.Count -eq 0) {
    Write-Host 'No authorized device found.'
    Write-Host 'On the phone: Settings > About phone > tap Build number 7 times > Developer options > USB debugging.'
    Write-Host 'Then connect by USB and accept the "Allow USB debugging" RSA prompt.'
    Write-Host 'Wireless (Android 11+): adb pair <ip:port> then adb connect <ip:port>'
    exit 1
}

Write-Host "Device(s): $($devices -join ', ')"
$installOut = (& $adb install -r $apk 2>&1 | Out-String)
Write-Host $installOut.Trim()

if ($LASTEXITCODE -ne 0 -and $installOut -notmatch 'INSTALL_FAILED_USER_RESTRICTED') {
    throw "adb install failed."
}
if ($LASTEXITCODE -ne 0) {
    # MIUI / HyperOS blocks the USB install channel with INSTALL_FAILED_USER_RESTRICTED.
    # pm install from /data/local/tmp does not go through that confirmation flow.
    Write-Host 'Direct adb install was blocked. Trying shell pm install fallback...'
    & $adb push $apk /data/local/tmp/qingping.apk | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "APK push failed." }
    $fallback = (& $adb shell pm install -r /data/local/tmp/qingping.apk 2>&1 | Out-String)
    & $adb shell rm -f /data/local/tmp/qingping.apk | Out-Null
    Write-Host $fallback.Trim()
    if ($fallback -notmatch 'Success') { throw "Both install methods failed." }
}

Write-Host ''
Write-Host 'Installed. Next steps on the phone:'
Write-Host '  1. Open QingPing and tap "Enable accessibility service".'
Write-Host '  2. Android 13+: if "Restricted settings" appears, go to App info > (...) > Allow restricted settings first.'
Write-Host '  3. Grant notification permission, disable battery optimization, allow auto-start, lock the app in Recents.'
