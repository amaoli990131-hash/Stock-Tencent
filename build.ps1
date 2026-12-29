# Run in PowerShell on Windows. Keep the personal signing key separate from the source and APK.
param([switch] $Offline)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!$env:JAVA_HOME) { $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr" }
if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
$dir = Join-Path $env:LOCALAPPDATA 'InvestDeskMobile\signing'
New-Item -ItemType Directory -Force -Path $dir, 'dist' | Out-Null
$env:INVEST_STORE = Join-Path $dir 'mobile.p12'
$secret = Join-Path $dir 'pass.dpapi'
try {
    if (!(Test-Path $env:INVEST_STORE)) {
        $bytes = New-Object byte[] 32
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        $rng.GetBytes($bytes)
        $rng.Dispose()
        $env:INVEST_PASS = [Convert]::ToBase64String($bytes)
        ConvertTo-SecureString $env:INVEST_PASS -AsPlainText -Force | ConvertFrom-SecureString | Set-Content $secret
        & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore $env:INVEST_STORE -storetype PKCS12 -storepass:env INVEST_PASS -keypass:env INVEST_PASS -alias investdesk -keyalg RSA -keysize 3072 -validity 10950 -dname "CN=InvestDesk Personal Build"
        if ($LASTEXITCODE) { throw 'Signing key creation failed' }
    } else {
        $cred = New-Object System.Net.NetworkCredential('key', (Get-Content $secret | ConvertTo-SecureString))
        $env:INVEST_PASS = $cred.Password
    }
    $opts = @('assembleRelease','--console=plain')
    if ($Offline) { $opts += '--offline' }
    & .\gradlew.bat @opts
    if ($LASTEXITCODE) { throw 'Gradle build failed' }
    $metadata = Get-Content -Raw app\build\outputs\apk\release\output-metadata.json | ConvertFrom-Json
    $version = $metadata.elements[0].versionName
    if ($version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Expected a numeric x.y.z version' }
    $apk = "dist\InvestDesk-$version.apk"
    Copy-Item app\build\outputs\apk\release\app-release.apk $apk -Force
    Get-FileHash $apk
} finally {
    Remove-Item Env:INVEST_PASS, Env:INVEST_STORE -ErrorAction SilentlyContinue
}
