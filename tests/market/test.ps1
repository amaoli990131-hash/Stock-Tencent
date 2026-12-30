param([switch]$Live, [string]$StockList = "$PSScriptRoot\..\..\app\src\main\assets\universe.json")
$ErrorActionPreference = "Stop"
$bin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { 'C:\Program Files\Android\Android Studio\jbr\bin' }
$build = Join-Path $PSScriptRoot 'build'
New-Item -ItemType Directory -Path $build -Force | Out-Null
# The SDK jar only supplies stubs. Use Android's org.json implementation on the test JVM.
$jar = Join-Path $build 'android-json.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar' -OutFile $jar
}
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne 'DFB7BAE2F404CFE0B72B4D23944698CB716B7665171812A0A4D0F5926C0FAC79') {
    throw 'Unexpected android-json dependency checksum'
}
& "$bin\javac.exe" -encoding UTF-8 -Xlint:-options --release 8 -cp $jar -d $build "$PSScriptRoot\..\..\app\src\main\java\cn\investdesk\mobile\Market.java" "$PSScriptRoot\MarketTest.java" "$PSScriptRoot\MarketConcurrencyTest.java"
if ($LASTEXITCODE -ne 0) { throw 'Compilation failed' }
& "$bin\java.exe" -D"stdout.encoding=UTF-8" -cp "$build;$jar" cn.investdesk.mobile.MarketConcurrencyTest
if ($LASTEXITCODE -ne 0) { throw 'MarketConcurrencyTest failed' }
$flags = @()
if ($Live) {
    $flags += '--live'
    if ($StockList) { $flags += (Resolve-Path -LiteralPath $StockList).Path }
}
& "$bin\java.exe" -D"stdout.encoding=UTF-8" -cp "$build;$jar" cn.investdesk.mobile.MarketTest @flags
if ($LASTEXITCODE -ne 0) { throw 'MarketTest failed' }
