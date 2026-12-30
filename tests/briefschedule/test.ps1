$ErrorActionPreference = 'Stop'
$bin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { 'C:\Program Files\Android\Android Studio\jbr\bin' }
$build = Join-Path $PSScriptRoot 'build'
$source = Join-Path $PSScriptRoot '..\..\app\src\main\java\cn\investdesk\mobile'
New-Item -ItemType Directory -Path $build -Force | Out-Null
# Inject only the two wall-clock reads in the test copies. Keep the production
# calendar, time zone, trigger calculations and receiver code unchanged.
$utf8 = [Text.UTF8Encoding]::new($false)
function Write-ScheduleFixture($file, $old, $replacement) {
    $raw = [IO.File]::ReadAllText((Join-Path $source $file))
    if ($raw.IndexOf($old) -lt 0 -or $raw.IndexOf($old) -ne $raw.LastIndexOf($old)) { throw "Clock source changed: $file" }
    [IO.File]::WriteAllText((Join-Path $build $file), $raw.Replace($old, $replacement), $utf8)
}
Write-ScheduleFixture 'BriefCalendar.java' 'LocalDateTime.now(ZONE)' 'LocalDateTime.ofInstant(ScheduleTest.instant,ZONE)'
Write-ScheduleFixture 'BriefAlarm.java' 'System.currentTimeMillis()' 'ScheduleTest.instant.toEpochMilli()'
$stubs = Get-ChildItem -LiteralPath "$PSScriptRoot\stubs" -Filter '*.java' -File | ForEach-Object { $_.FullName }
& "$bin\javac.exe" -encoding UTF-8 -Xlint:-options --release 8 -d $build @stubs "$build\BriefCalendar.java" "$build\BriefAlarm.java" "$PSScriptRoot\ScheduleTest.java"
if ($LASTEXITCODE) { throw 'Compilation failed' }
& "$bin\java.exe" '-Duser.timezone=America/Los_Angeles' -cp $build cn.investdesk.mobile.ScheduleTest
if ($LASTEXITCODE) { throw 'ScheduleTest failed' }
