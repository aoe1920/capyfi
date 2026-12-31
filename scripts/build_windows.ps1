param(
    [string]$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path,
    [string]$PythonExe = "C:\Users\aoe\AppData\Local\Python\bin\python.exe"
)

$ErrorActionPreference = "Stop"

Set-Location $ProjectRoot

if (-not (Test-Path $PythonExe)) {
    $PythonExe = (Get-Command python).Source
}

$BuildDir = Join-Path $ProjectRoot "build"
$DistDir = Join-Path $ProjectRoot "dist\PortalKeeper"
if (Test-Path $BuildDir) {
    Remove-Item -Recurse -Force $BuildDir
}
if (Test-Path $DistDir) {
    Remove-Item -Recurse -Force $DistDir
}

& $PythonExe -m PyInstaller `
    --noconfirm `
    --clean `
    --onedir `
    --noconsole `
    --name PortalKeeper `
    --icon "assets\portal_keeper.ico" `
    --exclude-module playwright `
    --exclude-module numpy `
    --hidden-import pystray._win32 `
    --hidden-import PIL._tkinter_finder `
    main.py
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

Copy-Item -Recurse -Force (Join-Path $ProjectRoot "config") $DistDir
New-Item -ItemType Directory -Force -Path (Join-Path $DistDir "assets") | Out-Null
Copy-Item -Force (Join-Path $ProjectRoot "assets\tray_*.png") (Join-Path $DistDir "assets")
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
    & $Iscc (Join-Path $ProjectRoot "installer\portal_keeper.iss")
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
    Write-Host "Built installer in dist\installer\PortalKeeper-Setup.exe"
} else {
    Write-Host "PyInstaller bundle ready at $DistDir"
    Write-Host "Install Inno Setup 6 and run iscc installer\portal_keeper.iss to build PortalKeeper-Setup.exe"
}
