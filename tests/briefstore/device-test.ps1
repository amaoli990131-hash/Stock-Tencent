# Standalone debug APK. Run with -Serial emulator-XXXX on a disposable
# emulator to exercise real SQLite and the system folder picker.
param([ValidatePattern('^emulator-[0-9]+$')][string]$Serial, [switch]$SupplementOnly)
$ErrorActionPreference = 'Stop'
if (!$env:JAVA_HOME) { $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr" }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$tools = "$sdk\build-tools\36.0.0"
$platform = "$sdk\platforms\android-36\android.jar"
$bin = "$env:JAVA_HOME\bin"
$src = Join-Path $PSScriptRoot '..\..\app\src\main\java\cn\investdesk\mobile'
$stage = Join-Path $PSScriptRoot 'build\device'
New-Item -Path "$stage\classes","$stage\out" -ItemType Directory -Force | Out-Null
$java = 'BriefStore','BriefArchive','BriefBackup','BriefReview','BriefCalendar','Daily','Market' |
    ForEach-Object { Join-Path $src "$_.java" }
$java += @("$PSScriptRoot\BriefStoreTest.java", "$PSScriptRoot\device\StoreInstrument.java",
    "$PSScriptRoot\device\PickTreeActivity.java")
& "$bin\javac.exe" -encoding UTF-8 --release 8 -Xlint:-options -cp $platform -d "$stage\classes" @java
if ($LASTEXITCODE) { throw 'Test compilation failed' }
& "$bin\jar.exe" cf "$stage\all.jar" -C "$stage\classes" .
if ($LASTEXITCODE) { throw 'Test jar failed' }
& "$tools\d8.bat" --min-api 26 --lib $platform --output "$stage\out" "$stage\all.jar"
if ($LASTEXITCODE) { throw 'D8 failed' }
& "$tools\aapt2.exe" link -o "$stage\test.apk" --manifest "$PSScriptRoot\device\AndroidManifest.xml" -I $platform
if ($LASTEXITCODE) { throw 'AAPT2 failed' }
& "$bin\jar.exe" uf "$stage\test.apk" -C "$stage\out" classes.dex
if ($LASTEXITCODE) { throw 'Test packaging failed' }
& "$tools\apksigner.bat" sign --ks "$HOME\.android\debug.keystore" --ks-pass pass:android --out "$stage\signed.apk" "$stage\test.apk"
if ($LASTEXITCODE) { throw 'Debug signing failed' }
if (!$Serial) { Write-Output 'Test APK built. Supply -Serial emulator-XXXX to run.'; return }
$adb = "$sdk\platform-tools\adb.exe"
$pkg = 'cn.investdesk.briefstoretest'
$folder = 'BriefTest-' + [guid]::NewGuid().ToString('N')
if (& $adb -s $Serial shell pm path $pkg) { throw 'A test APK is already installed. Use a fresh emulator.' }
if (!$SupplementOnly) {
    & $adb -s $Serial shell mkdir -p "/sdcard/Documents/$folder"
    if ($LASTEXITCODE) { throw 'Unable to prepare a new test folder' }
}
& $adb -s $Serial install "$stage\signed.apk"
if ($LASTEXITCODE) { throw 'Test installation failed' }
try {
    if ($SupplementOnly) { $folder = 'supplement-only' }
    else { Write-Output "In the system picker, select only the temporary folder Documents/$folder." }
    $result = & $adb -s $Serial shell am instrument -w -e folder $folder "$pkg/cn.investdesk.mobile.StoreInstrument"
    $result
    if (!($result -match 'result=PASS ')) { throw 'Device test failed' }
} finally {
    & $adb -s $Serial uninstall $pkg
    if (!$SupplementOnly) { Write-Output "Synthetic test files are in Documents/$folder on the disposable emulator." }
}
