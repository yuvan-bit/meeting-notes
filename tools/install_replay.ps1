param(
    [Parameter(Mandatory = $true)][string]$ApkPath,
    [Parameter(Mandatory = $true)][string]$SdkPath,
    [string]$Serial = 'emulator-5554',
    [switch]$Launch
)

$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-\d+$') {
    throw 'UI replay installation requires an Android emulator serial.'
}
$adbPath = Join-Path $SdkPath 'platform-tools/adb.exe'
$buildTools = Get-ChildItem -LiteralPath (Join-Path $SdkPath 'build-tools') -Directory |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (!$buildTools) { throw 'Android SDK build-tools were not found.' }
$aaptPath = Join-Path $buildTools.FullName 'aapt.exe'
$sourceApk = (Resolve-Path -LiteralPath $ApkPath).Path
# aapt on Windows cannot reliably open a path containing Chinese characters.
$stagedApk = Join-Path ([IO.Path]::GetTempPath()) ('meeting-replay-' + [guid]::NewGuid().ToString('N') + '.apk')
try {
    Copy-Item -LiteralPath $sourceApk -Destination $stagedApk
    $badging = & $aaptPath dump badging $stagedApk
    if ($LASTEXITCODE -ne 0 -or !($badging -match "^package: name='com\.meetingnotes\.app\.replay' ")) {
        throw 'Refusing installation: APK package must be com.meetingnotes.app.replay. Build with -PisolatedReplay=true -PemulatorTest=true.'
    }
    $emulatorFlag = & $adbPath -s $Serial shell getprop ro.kernel.qemu
    if ($LASTEXITCODE -ne 0 -or ($emulatorFlag -join '').Trim() -ne '1') {
        throw 'Refusing installation: the selected device is not an emulator.'
    }
    & $adbPath -s $Serial install -r $stagedApk
    if ($LASTEXITCODE -ne 0) { throw 'Replay APK installation failed.' }
    if ($Launch) {
        & $adbPath -s $Serial shell am start -n 'com.meetingnotes.app.replay/com.meetingnotes.app.MainActivity'
        if ($LASTEXITCODE -ne 0) { throw 'Replay app launch failed.' }
    }
} finally {
    Remove-Item -LiteralPath $stagedApk -Force -ErrorAction SilentlyContinue
}
