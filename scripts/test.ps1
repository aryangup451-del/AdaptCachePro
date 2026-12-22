# Compile and run the JUnit 5 test suite on Windows PowerShell.
$ErrorActionPreference = "Stop"
Set-Location (Split-Path $PSScriptRoot -Parent)

$JUnitJar = "lib\junit-platform-console-standalone-1.11.4.jar"
if (!(Test-Path $JUnitJar)) {
    New-Item -ItemType Directory -Force -Path "lib" | Out-Null
    Write-Host "[test] Downloading $JUnitJar..."
    curl.exe -sL -o $JUnitJar "https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.11.4/junit-platform-console-standalone-1.11.4.jar"
}

New-Item -ItemType Directory -Force -Path "out\production\AdaptiveCache", "out\test" | Out-Null
$prodSources = Get-ChildItem -Path "src" -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
javac --release 21 -Xlint:all -d "out\production\AdaptiveCache" $prodSources

$testSources = Get-ChildItem -Path "test" -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
javac --release 21 -Xlint:all -cp "$JUnitJar;out\production\AdaptiveCache" -d "out\test" $testSources

java -jar $JUnitJar execute --class-path "out\production\AdaptiveCache;out\test" --scan-class-path --details tree
