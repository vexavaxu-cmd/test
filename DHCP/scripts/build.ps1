$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$OutMain = Join-Path $RootDir "out\main"
$OutTest = Join-Path $RootDir "out\test"

if (Test-Path (Join-Path $RootDir "out")) {
    Remove-Item -Recurse -Force (Join-Path $RootDir "out")
}
New-Item -ItemType Directory -Force -Path $OutMain, $OutTest | Out-Null

$MainSources = Get-ChildItem -Path (Join-Path $RootDir "src\main\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
$TestSources = Get-ChildItem -Path (Join-Path $RootDir "src\test\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }

Write-Host "Compiling $($MainSources.Count) main source file(s)..."
& javac --release 17 -Xlint:all -d $OutMain $MainSources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "Compiling $($TestSources.Count) test source file(s)..."
& javac --release 17 -Xlint:all -cp $OutMain -d $OutTest $TestSources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "Running unit tests..."
& java -cp "$OutMain;$OutTest" com.dhcp.SelfTestRunner
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
