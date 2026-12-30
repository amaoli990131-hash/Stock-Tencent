param()
$ErrorActionPreference = 'Stop'
$javaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "$env:ProgramFiles\Android\Android Studio\jbr" }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$android = Join-Path $sdk 'platforms\android-36\android.jar'
$build = Join-Path $PSScriptRoot 'build'
$app = Join-Path $PSScriptRoot '..\..\app\src\main'
$source = Join-Path $app 'java\cn\investdesk\mobile'
New-Item -ItemType Directory -Path $build -Force | Out-Null
$jar = Join-Path $PSScriptRoot '..\market\build\android-json.jar'
if (!(Test-Path -LiteralPath $jar)) {
    $jar = Join-Path $build 'android-json.jar'
    if (!(Test-Path -LiteralPath $jar)) {
        Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar' -OutFile $jar
    }
}
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne 'DFB7BAE2F404CFE0B72B4D23944698CB716B7665171812A0A4D0F5926C0FAC79') {
    throw 'Unexpected android-json dependency checksum'
}
$files = 'Daily','BriefCalendar','BriefHistory','BriefDisclosure','BriefBulletin','BriefNews' | ForEach-Object { Join-Path $source "$_.java" }
& "$javaHome\bin\javac.exe" -encoding UTF-8 -Xlint:-options --release 8 -cp "$jar;$android" -d $build @files "$PSScriptRoot\BriefNewsTest.java"
if ($LASTEXITCODE -ne 0) { throw 'Compilation failed' }
& "$javaHome\bin\java.exe" -cp "$build;$jar;$android" cn.investdesk.mobile.BriefNewsTest
if ($LASTEXITCODE -ne 0) { throw 'BriefNewsTest failed' }
