param(
    [string]$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
)

$ErrorActionPreference = "Stop"

$CargoExe = (Get-Command cargo -ErrorAction SilentlyContinue).Source
if (-not $CargoExe) {
    $CargoExe = Join-Path $env:USERPROFILE ".cargo\bin\cargo.exe"
}
if (-not (Test-Path $CargoExe)) {
    throw "cargo not found. Install Rust toolchain first."
}

$NativeDir = Join-Path $ProjectRoot "native"
$DistDir = Join-Path $ProjectRoot "dist\PortalKeeperNative"

Set-Location $NativeDir
& $CargoExe build --release
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

if (Test-Path $DistDir) {
    Remove-Item -Recurse -Force $DistDir
}
New-Item -ItemType Directory -Force -Path $DistDir | Out-Null
Copy-Item -Force (Join-Path $NativeDir "target\release\portal-keeper.exe") (Join-Path $DistDir "PortalKeeper.exe")
Copy-Item -Recurse -Force (Join-Path $ProjectRoot "config") $DistDir
New-Item -ItemType Directory -Force -Path (Join-Path $DistDir "assets") | Out-Null
Copy-Item -Force (Join-Path $ProjectRoot "assets\portal_keeper.ico") (Join-Path $DistDir "assets")
New-Item -ItemType Directory -Force -Path (Join-Path $DistDir "logs") | Out-Null

$Iscc = (Get-Command iscc -ErrorAction SilentlyContinue).Source
if (-not $Iscc) {
    $Candidates = @(
        "C:\Program Files (x86)\Inno Setup 6\ISCC.exe",
        (Join-Path $env:LOCALAPPDATA "Programs\Inno Setup 6\ISCC.exe")
    )
    $Iscc = $Candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
}

if ($Iscc) {
    Set-Location $ProjectRoot
    & $Iscc (Join-Path $ProjectRoot "installer\portal_keeper_native.iss")
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
    Write-Host "Built native installer in dist\installer\PortalKeeper-Native-Setup.exe"
}
