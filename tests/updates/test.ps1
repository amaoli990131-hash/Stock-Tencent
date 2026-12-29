$ErrorActionPreference = 'Stop'
$bin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { 'C:\Program Files\Android\Android Studio\jbr\bin' }
$build = Join-Path $PSScriptRoot 'build'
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
$source = Join-Path $PSScriptRoot '..\..\app\src\main\java\cn\investdesk\mobile\UpdateRelease.java'
$status = Join-Path $PSScriptRoot '..\..\app\src\main\java\cn\investdesk\mobile\UpdateStatus.java'
& "$bin\javac.exe" -encoding UTF-8 -Xlint:-options --release 8 -cp $jar -d $build $source $status "$PSScriptRoot\UpdateReleaseTest.java" "$PSScriptRoot\UpdateStatusTest.java"
if ($LASTEXITCODE -ne 0) { throw 'Compilation failed' }
& "$bin\java.exe" -cp "$build;$jar" cn.investdesk.mobile.UpdateReleaseTest $build
if ($LASTEXITCODE -ne 0) { throw 'UpdateReleaseTest failed' }
& "$bin\java.exe" -cp "$build;$jar" cn.investdesk.mobile.UpdateStatusTest
if ($LASTEXITCODE -ne 0) { throw 'UpdateStatusTest failed' }
