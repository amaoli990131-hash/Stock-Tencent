param([switch] $Live)
$ErrorActionPreference='Stop'
$javaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "$env:ProgramFiles\Android\Android Studio\jbr" }
$build = Join-Path $PSScriptRoot 'build'
$source = Join-Path $PSScriptRoot '..\..\app\src\main\java\cn\investdesk\mobile'
New-Item -ItemType Directory -Path $build -Force | Out-Null
$jar=Join-Path $PSScriptRoot '..\market\build\android-json.jar'
if (!(Test-Path -LiteralPath $jar)) {
    $jar=Join-Path $build 'android-json.jar'
    if (!(Test-Path -LiteralPath $jar)) {
        Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar' -OutFile $jar
    }
}
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne 'DFB7BAE2F404CFE0B72B4D23944698CB716B7665171812A0A4D0F5926C0FAC79') {
    throw 'Unexpected android-json dependency checksum'
}
& "$javaHome\bin\javac.exe" -encoding UTF-8 -Xlint:-options --release 8 -cp "$jar" -d $build "$source\BriefCalendar.java" "$source\BriefBulletin.java" "$PSScriptRoot\BriefBulletinTest.java"
if ($LASTEXITCODE -ne 0) { throw 'Compilation failed' }
$flags=@()
if ($Live) { $flags+='live' }
& "$javaHome\bin\java.exe" -D"stdout.encoding=UTF-8" -Xmx64m -cp "$build;$jar" cn.investdesk.mobile.BriefBulletinTest @flags
if ($LASTEXITCODE -ne 0) { throw 'BriefBulletinTest failed' }
