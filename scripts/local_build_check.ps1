# Copyright 2026 Max97k
# SPDX-License-Identifier: Apache-2.0
[CmdletBinding()]
param(
    [switch]$BundleRelease,
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ((Test-Path "D:\Android\jdk-21\bin\java.exe") -and (-not $env:JAVA_HOME -or $env:JAVA_HOME -match "jdk-17")) {
    $env:JAVA_HOME = "D:\Android\jdk-21"
}

$tasks = @(
    ":app:spotlessCheck",
    ":app:licenseeAndroidRelease",
    ":app:cyclonedxDirectBom"
)
if (-not $SkipTests) {
    $tasks += ":app:testDebugUnitTest"
}
$tasks += ":app:lintDebug"
if ($BundleRelease) {
    $tasks += ":app:bundleRelease"
}

Push-Location $repoRoot
try {
    Write-Host "Running local build & compliance checks (JAVA_HOME=$env:JAVA_HOME)..."
    & .\gradlew.bat @tasks --console=plain
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle tasks failed with exit code $LASTEXITCODE"
    }
    Write-Host "All local checks succeeded. SBOM: app\build\reports\sbom.json"
}
finally {
    Pop-Location
}
