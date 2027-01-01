# Toho Transfer Helper installer. Idempotent: safe to re-run.
# One elevation prompt, only for the firewall rules.
param([switch]$FirewallOnly)

$ErrorActionPreference = 'Stop'
$AppName   = 'PhoneTransfer'
$ExeName   = 'PhoneTransferHelper.exe'
$InstallDir = Join-Path $env:LOCALAPPDATA $AppName
$DestExe    = Join-Path $InstallDir $ExeName
$Folder     = Join-Path $env:USERPROFILE $AppName   # dedicated transfer folder

function Test-Admin {
    $id = [Security.Principal.WindowsIdentity]::GetCurrent()
    $p  = New-Object Security.Principal.WindowsPrincipal($id)
    return $p.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Add-FirewallRules {
    # Program-scoped + localsubnet + any profile: paired phone on Wi-Fi,
    # hotspot, or USB tethering gets through; the internet does not.
    foreach ($rule in @(
        @{ Name = 'PhoneTransfer Helper TCP'; Protocol = 'TCP'; Port = 47821 },
        @{ Name = 'PhoneTransfer Helper UDP'; Protocol = 'UDP'; Port = 47822 }
    )) {
        netsh advfirewall firewall delete rule name="$($rule.Name)" | Out-Null
        netsh advfirewall firewall add rule name="$($rule.Name)" dir=in action=allow `
            program="$DestExe" protocol=$($rule.Protocol) localport=$($rule.Port) `
            remoteip=localsubnet profile=any | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Failed to add firewall rule $($rule.Name)" }
    }
}

if ($FirewallOnly) {
    Add-FirewallRules
    exit 0
}

# Find the helper exe: beside this script, or in ..\dist (dev layout).
$SourceExe = Join-Path $PSScriptRoot $ExeName
if (-not (Test-Path $SourceExe)) {
    $alt = Join-Path (Split-Path $PSScriptRoot -Parent) "dist\$ExeName"
    if (Test-Path $alt) { $SourceExe = $alt }
}
if (-not (Test-Path $SourceExe)) {
    Write-Host "ERROR: $ExeName not found next to Install.bat." -ForegroundColor Red
    exit 1
}

New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
New-Item -ItemType Directory -Force -Path $Folder | Out-Null

# Stop a running copy so re-install can overwrite the exe.
Get-Process -Name 'PhoneTransferHelper' -ErrorAction SilentlyContinue |
    Where-Object { $_.Path -eq $DestExe } |
    Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 500

Copy-Item -Path $SourceExe -Destination $DestExe -Force

# Auto-start after login (HKCU Run, no admin needed).
$runKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
New-Item -Path $runKey -Force | Out-Null
Set-ItemProperty -Path $runKey -Name 'PhoneTransferHelper' `
    -Value "`"$DestExe`" -quiet -root `"$Folder`""

# Firewall rules: the only step needing admin -> one elevation prompt.
try {
    if (Test-Admin) {
        Add-FirewallRules
    } else {
        Write-Host 'Windows will ask for permission once (firewall rule)...'
        $proc = Start-Process powershell.exe -Verb RunAs -Wait -PassThru -ArgumentList @(
            '-NoProfile', '-ExecutionPolicy', 'Bypass',
            '-File', "`"$PSCommandPath`"", '-FirewallOnly')
        if ($proc.ExitCode -ne 0) { throw "firewall step exit $($proc.ExitCode)" }
    }
} catch {
    Write-Host "WARNING: firewall rules were not added ($($_.Exception.Message))." -ForegroundColor Yellow
    Write-Host 'The phone may not reach the laptop until Install.bat is re-run and approved.'
}

# Shortcuts: Start menu + Desktop "Toho Transfer" opens the pairing-code /
# status window (relaunch with -show-code; single-instance safe, never
# starts a second helper). This is how the user finds the code later
# without any hassle, since the helper itself runs quietly.
# Shortcut icon (same Toho Transfer mark), if shipped beside the installer.
$IconSource = Join-Path $PSScriptRoot 'toho-transfer.ico'
$IconDest = Join-Path $InstallDir 'toho-transfer.ico'
if (Test-Path $IconSource) { Copy-Item -Path $IconSource -Destination $IconDest -Force }
$shell = New-Object -ComObject WScript.Shell
foreach ($linkPath in @(
    (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs\Toho Transfer.lnk'),
    (Join-Path ([Environment]::GetFolderPath('Desktop')) 'Toho Transfer.lnk')
)) {
    $link = $shell.CreateShortcut($linkPath)
    $link.TargetPath = $DestExe
    $link.Arguments = "-show-code -root `"$Folder`""
    $link.WorkingDirectory = $InstallDir
    $link.Description = 'Show the Toho Transfer pairing code and status'
    if (Test-Path $IconDest) { $link.IconLocation = $IconDest }
    $link.Save()
}

# Start the helper now: it opens the Toho Transfer page in the browser
# (pairing code inside). Autostart above uses -quiet, so no page on login.
Start-Process -FilePath $DestExe -ArgumentList @('-root', "`"$Folder`"") -WindowStyle Hidden

# Wait for the pairing code file the helper writes on first run.
$codeFile = Join-Path $Folder '.phonetransfer\pairing-code.txt'
$code = $null
for ($i = 0; $i -lt 50; $i++) {
    if (Test-Path $codeFile) {
        $code = (Get-Content $codeFile -Raw).Trim()
        if ($code) { break }
    }
    Start-Sleep -Milliseconds 200
}

Write-Host ''
Write-Host '=================================================='
Write-Host '  Toho Transfer is installed.'
Write-Host "  Files from the phone will land in: $Folder"
if ($code) {
    $grouped = if ($code.Length -eq 8) { $code.Substring(0,4) + '-' + $code.Substring(4,4) } else { $code }
    Write-Host ''
    Write-Host '  PAIRING CODE'
    Write-Host ''
    Write-Host "        $grouped" -ForegroundColor White
    Write-Host ''
    Write-Host '  Type this code in the phone app - only once.'
    Write-Host '  After pairing, the phone connects by itself'
    Write-Host '  and never asks again.'
    Write-Host ''
    Write-Host '  Need the code again later? Click the Toho Transfer'
    Write-Host '  icon near the clock, or open "Toho Transfer" from'
    Write-Host '  the Start menu / Desktop.'
    Write-Host ''
} else {
    Write-Host '  Already paired before - no new code needed.'
    Write-Host '  A new phone can get a code from the paired phone app.'
}
Write-Host '  You can close this window. The helper runs by'
Write-Host '  itself every time the laptop starts.'
Write-Host '=================================================='
