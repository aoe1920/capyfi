param(
    [string]$TaskName = "PortalKeeperAutoReconnect",
    [string]$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
)

$ErrorActionPreference = "Stop"

$VenvPythonW = Join-Path $ProjectRoot ".venv\Scripts\pythonw.exe"
$VenvPython = Join-Path $ProjectRoot ".venv\Scripts\python.exe"
$MainScript = Join-Path $ProjectRoot "main.py"

if (-not (Test-Path $VenvPythonW)) {
    $PythonExe = (Get-Command python).Source
    & $PythonExe -m venv (Join-Path $ProjectRoot ".venv")
    & $VenvPython -m pip install --upgrade pip
    & $VenvPython -m pip install -r (Join-Path $ProjectRoot "requirements.txt")
}

$Action = New-ScheduledTaskAction `
    -Execute $VenvPythonW `
    -Argument "`"$MainScript`" --daemon" `
    -WorkingDirectory $ProjectRoot

$TriggerLogon = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$Settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable `
    -RestartCount 3 `
    -RestartInterval (New-TimeSpan -Minutes 1) `
    -ExecutionTimeLimit (New-TimeSpan -Days 365)

Register-ScheduledTask `
    -TaskName $TaskName `
    -Action $Action `
    -Trigger $TriggerLogon `
    -Settings $Settings `
    -Description "PortalKeeper captive portal auto-reconnect background daemon" `
    -Force | Out-Null

Write-Host "Registered scheduled task '$TaskName' running $VenvPythonW $MainScript --daemon"
