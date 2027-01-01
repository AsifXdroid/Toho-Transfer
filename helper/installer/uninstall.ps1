# Toho Transfer Helper uninstaller. Idempotent: safe to re-run.
# Removes program, auto-start, and firewall rules.
# KEEPS the dedicated folder (%USERPROFILE%\PhoneTransfer) and its files.
param([switch]$FirewallOnly)

$ErrorActionPreference = 'Continue'
$InstallDir = Join-Path $env:LOCALAPPDATA 'PhoneTransfer'
$Folder     = Join-Path $env:USERPROFILE 'PhoneTransfer'

function Test-Admin {
    $id = [Security.Principal.WindowsIdentity]::GetCurrent()
    $p  = New-Object Security.Principal.WindowsPrincipal($id)
    return $p.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Remove-FirewallRules {
    netsh advfirewall firewall delete rule name="PhoneTransfer Helper TCP" | Out-Null
    netsh advfirewall firewall delete rule name="PhoneTransfer Helper UDP" | Out-Null
}

if ($FirewallOnly) {
    Remove-FirewallRules
    exit 0
}

# Stop the helper.
Get-Process -Name 'PhoneTransferHelper' -ErrorAction SilentlyContinue |
    Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 500

# Remove auto-start.
Remove-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' `
    -Name 'PhoneTransferHelper' -ErrorAction SilentlyContinue

# Firewall rules need admin -> one elevation prompt.
try {
    if (Test-Admin) {
        Remove-FirewallRules
    } else {
        $proc = Start-Process powershell.exe -Verb RunAs -Wait -PassThru -ArgumentList @(
            '-NoProfile', '-ExecutionPolicy', 'Bypass',
            '-File', "`"$PSCommandPath`"", '-FirewallOnly')
        if ($proc.ExitCode -ne 0) { throw "firewall step exit $($proc.ExitCode)" }
    }
} catch {
    Write-Host "WARNING: firewall rules may still exist ($($_.Exception.Message))." -ForegroundColor Yellow
}

# Remove shortcuts.
Remove-Item -Path (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs\Toho Transfer.lnk') -Force -ErrorAction SilentlyContinue
Remove-Item -Path (Join-Path ([Environment]::GetFolderPath('Desktop')) 'Toho Transfer.lnk') -Force -ErrorAction SilentlyContinue

# Remove the program. The transfer folder and its files are kept.
if (Test-Path $InstallDir) {
    Remove-Item -Path $InstallDir -Recurse -Force -ErrorAction SilentlyContinue
}

Write-Host ''
Write-Host 'Toho Transfer Helper removed.'
Write-Host "Your files are kept in: $Folder"
Write-Host '(Delete that folder yourself if you no longer want them.)'
