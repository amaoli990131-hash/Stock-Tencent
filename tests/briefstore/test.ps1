param()
$ErrorActionPreference = 'Stop'
$bin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { 'C:\Program Files\Android\Android Studio\jbr\bin' }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$build = Join-Path $PSScriptRoot 'build'
$source = Join-Path $PSScriptRoot '..\..\app\src\main\java\cn\investdesk\mobile'
New-Item -ItemType Directory -Path $build -Force | Out-Null
$jar = Join-Path $PSScriptRoot '..\market\build\android-json.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    $jar = Join-Path $build 'android-json.jar'
    if (-not (Test-Path -LiteralPath $jar)) {
        Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar' -OutFile $jar
    }
}
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne 'DFB7BAE2F404CFE0B72B4D23944698CB716B7665171812A0A4D0F5926C0FAC79') {
    throw 'Unexpected android-json dependency checksum'
}
$cp = "$jar;$sdk\platforms\android-36\android.jar"
$inputs = 'BriefCalendar','BriefStore','BriefBackup','BriefReview','BriefArchive','Daily','Market' | ForEach-Object { Join-Path $source "$_.java" }
& "$bin\javac.exe" -encoding UTF-8 -Xlint:-options --release 8 -cp $cp -d $build @inputs "$PSScriptRoot\BriefStoreTest.java"
if ($LASTEXITCODE -ne 0) { throw 'Compilation failed' }
& "$bin\java.exe" -cp "$build;$cp" cn.investdesk.mobile.BriefStoreTest
if ($LASTEXITCODE -ne 0) { throw 'BriefStoreTest failed' }

# Only this second JVM loads the D4 synthetic calendar in place of BriefCalendar.
$stress = Join-Path $build 'stress'
New-Item -ItemType Directory -Path $stress -Force | Out-Null
& "$bin\javac.exe" -encoding UTF-8 -Xlint:-options --release 8 -cp "$build;$cp" -d $stress "$PSScriptRoot\stress\BriefStressTest.java"
if ($LASTEXITCODE -ne 0) { throw 'D4 compilation failed' }
& "$bin\java.exe" -Xmx128m -cp "$stress;$build;$cp" cn.investdesk.mobile.BriefStressTest
if ($LASTEXITCODE -ne 0) { throw 'D4 archive stress test failed' }
