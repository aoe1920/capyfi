param(
    [string]$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path,
    [string]$Version = "0.2.1"
)

$ErrorActionPreference = "Stop"

$CargoExe = (Get-Command cargo -ErrorAction SilentlyContinue).Source
if (-not $CargoExe) {
    $CargoExe = Join-Path $env:USERPROFILE ".cargo\bin\cargo.exe"
}
if (-not (Test-Path $CargoExe)) {
    throw "cargo not found. Install Rust toolchain first."
}

$env:DOTNET_ROOT = Join-Path $env:LOCALAPPDATA "Microsoft\dotnet"
$env:PATH = "$env:DOTNET_ROOT;$env:USERPROFILE\.dotnet\tools;$env:PATH"
$VpkExe = (Get-Command vpk -ErrorAction SilentlyContinue).Source
if (-not $VpkExe) {
    $VpkExe = Join-Path $env:USERPROFILE ".dotnet\tools\vpk.exe"
}
if (-not (Test-Path $VpkExe)) {
    throw "vpk not found. Run: dotnet tool install -g vpk"
}

$NativeDir = Join-Path $ProjectRoot "native"
$StageDir = Join-Path $ProjectRoot "dist\PortalKeeperNative"
$OutDir = Join-Path $ProjectRoot "dist\velopack"

Set-Location $NativeDir
& $CargoExe build --release
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

if (Test-Path $StageDir) {
    Remove-Item -Recurse -Force $StageDir
}
New-Item -ItemType Directory -Force -Path $StageDir | Out-Null
Copy-Item -Force (Join-Path $NativeDir "target\release\portal-keeper.exe") (Join-Path $StageDir "PortalKeeper.exe")
Copy-Item -Recurse -Force (Join-Path $ProjectRoot "config") $StageDir
New-Item -ItemType Directory -Force -Path (Join-Path $StageDir "assets") | Out-Null
Copy-Item -Force (Join-Path $ProjectRoot "assets\portal_keeper.ico") (Join-Path $StageDir "assets")
New-Item -ItemType Directory -Force -Path (Join-Path $StageDir "logs") | Out-Null

if (Test-Path $OutDir) {
    Remove-Item -Recurse -Force $OutDir
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

Set-Location $ProjectRoot
& $VpkExe pack `
    --packId "PortalKeeper" `
    --packVersion $Version `
    --packDir $StageDir `
    --mainExe "PortalKeeper.exe" `
    --packTitle "PortalKeeper" `
    --packAuthors "aoe1920" `
    --runtime "win-x64" `
    --icon (Join-Path $ProjectRoot "assets\portal_keeper.ico") `
    --outputDir $OutDir
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

Write-Host "Built Velopack release in $OutDir"
