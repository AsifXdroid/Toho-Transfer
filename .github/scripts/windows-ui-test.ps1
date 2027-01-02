param(
  [Parameter(Mandatory=$true)][string]$ExePath,
  [Parameter(Mandatory=$true)][string]$OutDir
)
# Toho Transfer Windows UI test (test branch only, not shipped in app).
# Launches the real EXE on the GitHub windows-latest desktop, clicks
# every page/button with real mouse input, screenshots before+after
# every click (numbered), and simulates a phone over localhost:
# pair with the code -> upload a file -> verify arrival -> forget ->
# re-pair -> unpair. Simulated phone proves protocol + paired/unpaired
# screens; it does NOT prove Wi-Fi discovery, hotspot, USB tethering,
# SmartScreen, or a real phone (those need real hardware).
$ErrorActionPreference = 'Continue'
New-Item -ItemType Directory -Force $OutDir | Out-Null
$script:Shot = 0
$script:Results = @()
$script:CoreFail = @()
$logFile = Join-Path $OutDir 'steps.txt'

function Log([string]$status, [string]$msg, [bool]$core=$false) {
  $line = "[$status] $msg"
  Write-Host $line
  Add-Content $logFile $line
  $script:Results += $line
  if ($core -and $status -eq 'FAIL') { $script:CoreFail += $msg }
}
function Shot([string]$name) {
  $script:Shot++
  $file = Join-Path $OutDir ('{0:D2}-{1}.png' -f $script:Shot, $name)
  try {
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing
    $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size)
    $bmp.Save($file, [System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose(); $bmp.Dispose()
    Log 'SHOT' "$file ($($b.Width)x$($b.Height))"
  } catch {
    Log 'FAIL' "screenshot $name failed: $_" $true
  }
  return $file
}

Add-Type @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public class Win {
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] public static extern bool GetClientRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] public static extern bool ClientToScreen(IntPtr h, ref POINT p);
  [DllImport("user32.dll")] public static extern bool MoveWindow(IntPtr h, int x, int y, int w, int hh, bool repaint);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int cmd);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern void mouse_event(uint flags, uint dx, uint dy, uint data, UIntPtr extra);
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left, Top, Right, Bottom; }
  [StructLayout(LayoutKind.Sequential)] public struct POINT { public int X, Y; }
}
'@

$script:Hwnd = [IntPtr]::Zero
function Find-AppWindow([int]$procId) {
  $script:found = [IntPtr]::Zero
  $cb = [Win+EnumProc]{ param($h, $l)
    $pid2 = 0
    [Win]::GetWindowThreadProcessId($h, [ref]$pid2) | Out-Null
    if ($pid2 -eq $procId) {
      $cls = New-Object System.Text.StringBuilder 256
      [Win]::GetClassName($h, $cls, 256) | Out-Null
      if ($cls.ToString() -eq 'TohoTransferApp') { $script:found = $h; return $false }
    }
    return $true
  }
  [Win]::EnumWindows($cb, [IntPtr]::Zero) | Out-Null
  return $script:found
}
function Bring-Front {
  if ($script:Hwnd -ne [IntPtr]::Zero) {
    [Win]::ShowWindow($script:Hwnd, 5) | Out-Null
    [Win]::MoveWindow($script:Hwnd, 40, 40, 1120, 720, $true) | Out-Null
    [Win]::SetForegroundWindow($script:Hwnd) | Out-Null
    Start-Sleep -Milliseconds 600
  }
}
function Client-Point([int]$cx, [int]$cy) {
  $p = New-Object Win+POINT
  $p.X = $cx; $p.Y = $cy
  [Win]::ClientToScreen($script:Hwnd, [ref]$p) | Out-Null
  return $p
}
function Click-Client([string]$label, [int]$cx, [int]$cy, [int]$waitMs=1200) {
  Shot "before-click-$label" | Out-Null
  Bring-Front
  $p = Client-Point $cx $cy
  [Win]::SetCursorPos($p.X, $p.Y) | Out-Null
  Start-Sleep -Milliseconds 250
  [Win]::mouse_event(0x0002, 0, 0, 0, [UIntPtr]::Zero) # LEFTDOWN
  Start-Sleep -Milliseconds 120
  [Win]::mouse_event(0x0004, 0, 0, 0, [UIntPtr]::Zero) # LEFTUP
  Log 'CLICK' "$label at client($cx,$cy) screen($($p.X),$($p.Y))"
  Start-Sleep -Milliseconds $waitMs
  Shot "after-click-$label" | Out-Null
}
function Click-Screen([string]$label, [int]$sx, [int]$sy, [int]$waitMs=1200) {
  Shot "before-click-$label" | Out-Null
  [Win]::SetCursorPos($sx, $sy) | Out-Null
  Start-Sleep -Milliseconds 250
  [Win]::mouse_event(0x0002, 0, 0, 0, [UIntPtr]::Zero)
  Start-Sleep -Milliseconds 120
  [Win]::mouse_event(0x0004, 0, 0, 0, [UIntPtr]::Zero)
  Log 'CLICK' "$label at screen($sx,$sy)"
  Start-Sleep -Milliseconds $waitMs
  Shot "after-click-$label" | Out-Null
}
function Close-ExplorerFolder {
  try {
    $shell = New-Object -ComObject Shell.Application
    foreach ($w in @($shell.Windows())) {
      try {
        if ($w.LocationURL -like '*PhoneTransfer*') { $w.Quit() }
      } catch {}
    }
  } catch { Log 'NOTE' "closing Explorer folder window failed: $_" }
  Start-Sleep -Milliseconds 800
  Bring-Front
}
function Local-Status {
  try { return Invoke-RestMethod 'http://127.0.0.1:47823/status' -TimeoutSec 5 } catch { return $null }
}
# Simulated phone (same protocol as helper/helper_test.go uploadAll).
function Phone-Call([string]$method, [string]$path, [string]$token, $body, [byte[]]$raw, [hashtable]$headers) {
  $h = @{}
  if ($token) { $h['Authorization'] = "Bearer $token" }
  if ($headers) { foreach ($k in $headers.Keys) { $h[$k] = $headers[$k] } }
  $params = @{
    Method = $method; Uri = "https://127.0.0.1:47821$path"
    Headers = $h; SkipCertificateCheck = $true; TimeoutSec = 20
    SkipHttpErrorCheck = $true
  }
  if ($null -ne $raw) { $params['Body'] = $raw; $params['ContentType'] = 'application/octet-stream' }
  elseif ($null -ne $body) { $params['Body'] = ($body | ConvertTo-Json -Compress); $params['ContentType'] = 'application/json' }
  $resp = Invoke-WebRequest @params
  $json = $null
  try { $json = $resp.Content | ConvertFrom-Json } catch {}
  return @{ Status = [int]$resp.StatusCode; Json = $json; Content = $resp.Content }
}
function Sha256-Hex([byte[]]$bytes) {
  $sha = [System.Security.Cryptography.SHA256]::Create()
  return ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-','').ToLower()
}


function Remove-TohoRules {
  foreach ($n in @('Toho Transfer TCP','Toho Transfer UDP','Toho Transfer Block Test')) {
    & netsh advfirewall firewall delete rule name="$n" 2>&1 | Out-Null
  }
}
function Rule-Text([string]$name) {
  return (& netsh advfirewall firewall show rule name="$name" verbose 2>&1 | Out-String)
}
function Verify-AllowRules([string]$when) {
  $tcp = Rule-Text 'Toho Transfer TCP'; $udp = Rule-Text 'Toho Transfer UDP'
  $okTcp = ($tcp -match '47821') -and ($tcp -match [regex]::Escape($ExePath))
  $okUdp = ($udp -match '47822') -and ($udp -match [regex]::Escape($ExePath))
  Add-Content (Join-Path $OutDir 'firewall-rules.txt') "=== $when TCP ===`n$tcp`n=== $when UDP ===`n$udp"
  if ($okTcp -and $okUdp) { Log 'PASS' "firewall allow rules verified $when : TCP 47821 + UDP 47822, program-scoped to exe" }
  else { Log 'NOTE' "firewall allow rules NOT verified $when (tcp=$okTcp udp=$okUdp) - UAC consent may not be automatable; see firewall-rules.txt" }
  return ($okTcp -and $okUdp)
}
function Click-FirewallAllow([string]$label) {
  Shot "before-click-$label" | Out-Null
  Bring-Front
  $p = Client-Point 840 325
  [Win]::SetCursorPos($p.X, $p.Y) | Out-Null; Start-Sleep -Milliseconds 250
  [Win]::mouse_event(0x0002,0,0,0,[UIntPtr]::Zero); Start-Sleep -Milliseconds 120
  [Win]::mouse_event(0x0004,0,0,0,[UIntPtr]::Zero)
  Log 'CLICK' "$label at client(840,325) - UAC prompt, if any, is on secure desktop and is NOT clicked"
  Start-Sleep -Seconds 3
  Shot "$label-waiting-uac-or-working" | Out-Null
  Start-Sleep -Seconds 14
  Shot "after-click-$label" | Out-Null
}

# ---- launch ----
$root = Join-Path $env:RUNNER_TEMP 'PhoneTransfer'
$data = Join-Path $env:RUNNER_TEMP 'TohoData'
New-Item -ItemType Directory -Force $root, $data | Out-Null

Remove-TohoRules
& netsh advfirewall firewall add rule name='Toho Transfer Block Test' dir=in action=block program="$ExePath" protocol=TCP localport=47821 profile=any 2>&1 | Out-Null
Log 'INFO' 'firewall simulation: removed Toho allow rules, added inbound BLOCK rule for the exe on TCP 47821 (blocked state forced)'
Log 'INFO' "exe=$ExePath root=$root data=$data"
Log 'INFO' "desktop=$([System.Windows.Forms.Screen]::PrimaryScreen.Bounds) user=$env:USERNAME"
$proc = Start-Process $ExePath -ArgumentList @('-root', $root, '-data', $data) `
  -WindowStyle Hidden -PassThru `
  -RedirectStandardOutput (Join-Path $OutDir 'helper-stdout.log') `
  -RedirectStandardError (Join-Path $OutDir 'helper-stderr.log')
Log 'INFO' "started pid=$($proc.Id)"

$deadline = (Get-Date).AddSeconds(30)
$health = $false
while ((Get-Date) -lt $deadline) {
  try {
    $r = Invoke-WebRequest 'http://127.0.0.1:47823/healthz' -TimeoutSec 3
    if ($r.Content -match 'toho-transfer-helper') { $health = $true; break }
  } catch {}
  Start-Sleep -Milliseconds 500
}
if ($health) { Log 'PASS' 'local page healthz responding (47823)' $true }
else { Log 'FAIL' 'local page healthz never responded' $true }

for ($i=0; $i -lt 20 -and $script:Hwnd -eq [IntPtr]::Zero; $i++) {
  $script:Hwnd = Find-AppWindow $proc.Id
  if ($script:Hwnd -eq [IntPtr]::Zero) { Start-Sleep -Milliseconds 500 }
}
if ($script:Hwnd -ne [IntPtr]::Zero) {
  $rc = New-Object Win+RECT
  [Win]::GetClientRect($script:Hwnd, [ref]$rc) | Out-Null
  Log 'PASS' "native app window found hwnd=$script:Hwnd client=$($rc.Right)x$($rc.Bottom) visible=$([Win]::IsWindowVisible($script:Hwnd))" $true
} else {
  Log 'FAIL' 'native app window (class TohoTransferApp) not found' $true
}
Bring-Front
Start-Sleep -Seconds 2
Shot 'home-unpaired-initial' | Out-Null

# config + pairing code created?
$cfgPath = Join-Path $data 'config.json'
$codePath = Join-Path $data 'pairing-code.txt'
if (Test-Path $cfgPath) { Log 'PASS' 'config.json created in data dir' $true } else { Log 'FAIL' 'config.json missing' $true }
$code = ''
if (Test-Path $codePath) {
  $code = (Get-Content $codePath -Raw).Trim()
  Log 'PASS' "pairing-code.txt created (code length $($code.Length))" $true
} else { Log 'FAIL' 'pairing-code.txt missing' $true }
if (-not $proc.HasExited) { Log 'PASS' 'process alive after launch' $true } else { Log 'FAIL' "process exited early code=$($proc.ExitCode)" $true }
$st = Local-Status
Log 'INFO' "local status: $($st | ConvertTo-Json -Compress)"


# ---- firewall simulation phase ----
Shot 'firewall-blocked-card-home' | Out-Null
Click-FirewallAllow 'firewall-allow-from-blocked'
Verify-AllowRules 'after first Allow' | Out-Null
Log 'NOTE' 'if card folded away while BLOCK rule still exists, parser sees allow rule but Windows block wins - check screenshot vs firewall-rules.txt'
Click-Client 'nav-settings-firewall-phase' 114 199
Click-Client 'stop-for-firewall-restart-first' 360 525
Click-Client 'stop-for-firewall-restart-confirm' 360 525 2500
if ($proc.HasExited) { Log 'PASS' 'helper stopped for firewall restart phase' } else { Log 'NOTE' 'helper did not stop via clicks; force-stopping for restart phase'; Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
Remove-TohoRules
Log 'INFO' 'removed allow+block rules; relaunching to screenshot blocked state again'
$script:Hwnd = [IntPtr]::Zero
$proc = Start-Process $ExePath -ArgumentList @('-root', $root, '-data', $data) -WindowStyle Hidden -PassThru `
  -RedirectStandardOutput (Join-Path $OutDir 'helper-stdout2.log') -RedirectStandardError (Join-Path $OutDir 'helper-stderr2.log')
for ($i=0; $i -lt 20 -and $script:Hwnd -eq [IntPtr]::Zero; $i++) {
  $script:Hwnd = Find-AppWindow $proc.Id
  if ($script:Hwnd -eq [IntPtr]::Zero) { Start-Sleep -Milliseconds 500 }
}
Bring-Front; Start-Sleep -Seconds 2
Shot 'firewall-blocked-again-after-rule-removal' | Out-Null
if (-not $proc.HasExited) { Log 'PASS' 'relaunched after rule removal, blocked card should show again' $true } else { Log 'FAIL' 'relaunch after firewall phase failed' $true }
$code = (Get-Content $codePath -Raw).Trim()

# Layout (client coords, scale 1, window forced 1120x720):
# nav Home (114,141) Settings (114,199); content x=272, hero y=150.
# Copy (360,318); Open folder unpaired (360,472); firewall ~(840,325).
# Settings: Check updates (372,386); Forget paired (372,450); Stop unpaired (360,450), paired (360,514).
# Paired Home: Open folder (360,278); Show new code (372,376).

# ---- unpaired clicks ----
Click-Client 'copy-code-unpaired' 360 318
try {
  $clip = (Get-Clipboard -Raw).Trim()
  if ($clip -eq $code) { Log 'PASS' 'Copy code put the pairing code on the clipboard' $true }
  else { Log 'FAIL' "clipboard after Copy does not match code (clip length $($clip.Length))" $true }
} catch { Log 'FAIL' "clipboard read failed: $_" $true }

Click-Client 'open-folder-unpaired' 360 472 2500
Log 'NOTE' 'Explorer should show the PhoneTransfer folder in the after screenshot'
Close-ExplorerFolder
Shot 'back-to-app-after-folder' | Out-Null

# Firewall: detection path only + Allow click if card is expected.
$fwBefore = & netsh advfirewall firewall show rule name='Toho Transfer TCP' 2>&1 | Out-String
$hasRule = $fwBefore -match 'Rule Name'
Log 'INFO' "firewall rule 'Toho Transfer TCP' present before Allow: $hasRule"
if (-not $hasRule) {
  Click-FirewallAllow 'firewall-allow'
  Verify-AllowRules 'after main-flow Allow' | Out-Null
} else {
  Log 'NOTE' 'firewall rule already present; Allow card folded away, nothing to click'
  Shot 'firewall-already-allowed-home' | Out-Null
}

Click-Client 'nav-settings-unpaired' 114 199
Click-Client 'check-for-updates' 372 465 6000
Log 'NOTE' 'check-for-updates result message is in the after screenshot (network to GitHub)'
Click-Client 'nav-home-from-settings' 114 141

# ---- simulated phone: pair ----

Shot 'before-simulated-phone-pair' | Out-Null
$wrong = Phone-Call 'POST' '/v1/pair' '' @{ code='WRONGXXX'; deviceName='SimulatedPhone' } $null $null
if ($wrong.Status -eq 403) { Log 'PASS' 'simulated phone wrong pairing code rejected (403)' $true } else { Log 'FAIL' "wrong code status=$($wrong.Status), want 403" $true }
Shot 'after-wrong-pairing-code' | Out-Null
$pair = Phone-Call 'POST' '/v1/pair' '' @{ code=$code; deviceName='SimulatedPhone' } $null $null
$token = ''
if ($pair.Status -eq 200 -and $pair.Json.token) {
  $token = $pair.Json.token
  Log 'PASS' "simulated phone paired via code over https://127.0.0.1:47821 (device $($pair.Json.deviceId))" $true
} else { Log 'FAIL' "simulated phone pair failed status=$($pair.Status) body=$($pair.Content)" $true }
Start-Sleep -Seconds 2
Bring-Front
Shot 'home-paired-simulated-phone' | Out-Null
$st = Local-Status
if ($st -and $st.devices -ge 1) { Log 'PASS' "paired state: local status devices=$($st.devices) names=$($st.deviceNames -join ',')" $true }
else { Log 'FAIL' "paired state not in local status: $($st | ConvertTo-Json -Compress)" $true }

Click-Client 'open-folder-paired' 360 278 2500
Close-ExplorerFolder
Shot 'back-to-app-after-paired-folder' | Out-Null

Click-Client 'show-new-code-paired' 372 376
Start-Sleep -Milliseconds 800
$code2 = ''
if (Test-Path $codePath) { $code2 = (Get-Content $codePath -Raw).Trim() }
if ($code2 -and $code2 -ne $code) { Log 'PASS' 'Show new code created a fresh pairing code (paired phone kept)' $true }
else { Log 'FAIL' 'Show new code did not create a fresh code file' $true }
Click-Client 'copy-code-after-show-new' 360 318
try {
  $clip2 = (Get-Clipboard -Raw).Trim()
  if ($clip2 -eq $code2) { Log 'PASS' 'Copy after Show new code copied the new code' $true }
  else { Log 'FAIL' 'clipboard after second Copy does not match new code' $true }
} catch { Log 'FAIL' "clipboard read 2 failed: $_" $true }

# ---- simulated phone: send a file ----
$fileName = 'simulated-phone-test.txt'
$fileBytes = [System.Text.Encoding]::UTF8.GetBytes("Hello from the simulated phone.`nToho Transfer Windows test $(Get-Date -Format o)`n")
$fileSha = Sha256-Hex $fileBytes
Shot 'before-simulated-phone-upload' | Out-Null
$init = Phone-Call 'POST' '/v1/uploads' $token @{ name=$fileName; path=''; size=$fileBytes.Length; sha256=$fileSha; modifiedUnix=[DateTimeOffset]::UtcNow.ToUnixTimeSeconds() } $null $null
$uploadId = $init.Json.uploadId
if ($init.Status -eq 200 -and $uploadId) { Log 'PASS' "upload init ok id=$uploadId duplicate=$($init.Json.duplicate)" $true }
else { Log 'FAIL' "upload init failed status=$($init.Status) body=$($init.Content)" $true }
if ($uploadId -and $init.Json.duplicate -ne $true) {
  $chunk = Phone-Call 'PUT' "/v1/uploads/$uploadId/chunks/0" $token $null $fileBytes @{ 'X-Chunk-Sha256' = $fileSha }
  if ($chunk.Status -eq 200) { Log 'PASS' 'upload chunk 0 accepted (sha verified by helper)' $true }
  else { Log 'FAIL' "upload chunk failed status=$($chunk.Status) body=$($chunk.Content)" $true }
  Bring-Front
  Shot 'transfer-uploaded-not-completed' | Out-Null
  $done = Phone-Call 'POST' "/v1/uploads/$uploadId/complete" $token @{} $null $null
  if ($done.Status -eq 200) { Log 'PASS' "upload complete ok path=$($done.Json.path)" $true }
  else { Log 'FAIL' "upload complete failed status=$($done.Status) body=$($done.Content)" $true }
}
Start-Sleep -Seconds 1
Bring-Front
Shot 'after-simulated-phone-upload-complete' | Out-Null
$arrived = Join-Path $root $fileName
if (Test-Path $arrived) {
  $arrivedSha = (Get-FileHash $arrived -Algorithm SHA256).Hash.ToLower()
  if ($arrivedSha -eq $fileSha) { Log 'PASS' "file arrived in PhoneTransfer folder, SHA256 matches ($fileName)" $true }
  else { Log 'FAIL' "arrived file SHA mismatch $arrivedSha vs $fileSha" $true }
} else { Log 'FAIL' "file did not arrive at $arrived" $true }
$files = Phone-Call 'GET' '/v1/files' $token $null $null $null
Log 'INFO' "simulated phone GET /v1/files status=$($files.Status)"

$dup = Phone-Call 'POST' '/v1/uploads' $token @{ name=$fileName; path=''; size=$fileBytes.Length; sha256=$fileSha; modifiedUnix=[DateTimeOffset]::UtcNow.ToUnixTimeSeconds() } $null $null
if ($dup.Json.duplicate -eq $true) { Log 'PASS' 'duplicate send detected at upload init (no re-upload)' $true } else { Log 'FAIL' "duplicate init duplicate=$($dup.Json.duplicate) status=$($dup.Status)" $true }
Shot 'after-duplicate-send-check' | Out-Null
# Get from laptop back to phone: full download + Range (streaming seek)
$dl = Invoke-WebRequest "https://127.0.0.1:47821/v1/download?path=$fileName" -Headers @{Authorization="Bearer $token"} -SkipCertificateCheck -TimeoutSec 20
$dlBytes = [System.Text.Encoding]::UTF8.GetBytes($dl.Content)
if ((Sha256-Hex $dlBytes) -eq $fileSha) { Log 'PASS' 'simulated phone downloaded file back from laptop, SHA256 matches (Get path)' $true } else { Log 'FAIL' 'download-back SHA mismatch' $true }
$range = Invoke-WebRequest "https://127.0.0.1:47821/v1/download?path=$fileName" -Headers @{Authorization="Bearer $token"; Range='bytes=0-4'} -SkipCertificateCheck -TimeoutSec 20 -SkipHttpErrorCheck
if ([int]$range.StatusCode -eq 206) { Log 'PASS' 'Range download works (206, streaming seek path)' $true } else { Log 'FAIL' "Range status=$($range.StatusCode), want 206" $true }
Shot 'after-simulated-phone-get-back' | Out-Null
Click-Client 'open-folder-after-upload'  360 472 2500
Log 'NOTE' "Explorer after screenshot should list $fileName"
Close-ExplorerFolder
Shot 'back-to-app-after-upload-folder' | Out-Null

# ---- forget paired phone via Settings clicks ----
Click-Client 'nav-settings-paired' 114 199
Click-Client 'forget-phone-first-tap' 372 525
Log 'NOTE' 'after screenshot should show tap-again-to-forget confirm state'
Click-Client 'forget-phone-confirm-tap' 372 525 2000
$st = Local-Status
if ($st -and $st.devices -eq 0) { Log 'PASS' 'Forget removed the simulated phone; back to unpaired with new code' $true }
else { Log 'FAIL' "after Forget devices=$($st.devices)" $true }
$afterForget = Phone-Call 'GET' '/v1/status' $token $null $null $null
if ($afterForget.Status -eq 401) { Log 'PASS' 'forgotten phone token now rejected (401)' $true }
else { Log 'FAIL' "forgotten token status=$($afterForget.Status), want 401" $true }
Shot 'home-unpaired-after-forget' | Out-Null

# ---- re-pair, then phone-side disconnect (unpair) ----
$code3 = ''
if (Test-Path $codePath) { $code3 = (Get-Content $codePath -Raw).Trim() }
Shot 'before-simulated-phone-repair' | Out-Null
$pair2 = Phone-Call 'POST' '/v1/pair' '' @{ code=$code3; deviceName='SimulatedPhone' } $null $null
$token2 = $pair2.Json.token
if ($pair2.Status -eq 200 -and $token2) { Log 'PASS' 'simulated phone re-paired with the post-forget code' $true }
else { Log 'FAIL' "re-pair failed status=$($pair2.Status) body=$($pair2.Content)" $true }
Start-Sleep -Seconds 2
Bring-Front
Shot 'home-paired-again' | Out-Null
Shot 'before-simulated-phone-unpair' | Out-Null
$unpair = Phone-Call 'POST' '/v1/unpair' $token2 @{} $null $null
if ($unpair.Status -eq 200) { Log 'PASS' 'simulated phone disconnected itself via /v1/unpair' $true }
else { Log 'FAIL' "unpair failed status=$($unpair.Status) body=$($unpair.Content)" $true }
Start-Sleep -Seconds 2
Bring-Front
Shot 'home-unpaired-after-phone-disconnect' | Out-Null
$st = Local-Status
if ($st -and $st.devices -eq 0) { Log 'PASS' 'unpaired again after phone disconnect, fresh code shown' $true }
else { Log 'FAIL' "after unpair devices=$($st.devices)" $true }

# ---- close hides, reopen, stop ----
Click-Client 'nav-settings-final' 114 199
Click-Client 'stop-first-tap' 360 525
Log 'NOTE' 'after screenshot should show tap-again-to-stop confirm state'
$wr = New-Object Win+RECT
[Win]::GetWindowRect($script:Hwnd, [ref]$wr) | Out-Null
Click-Screen 'close-window-x' ($wr.Right - 24) ($wr.Top + 16) 1500
if (-not $proc.HasExited) { Log 'PASS' 'close (X) hid the window, helper process still running' $true }
else { Log 'FAIL' 'close (X) killed the helper process' $true }
Log 'NOTE' 'tray icon click itself not automated (tray overflow position is not reliable on a runner); reopen tested via second launch, the same show-window path tray/shortcut use'
Shot 'before-reopen-second-launch' | Out-Null
$proc2 = Start-Process $ExePath -ArgumentList @('-show-code','-root',$root,'-data',$data) -WindowStyle Hidden -PassThru
Start-Sleep -Seconds 3
Shot 'after-reopen-second-launch' | Out-Null
if ([Win]::IsWindowVisible($script:Hwnd)) { Log 'PASS' 'second launch reopened the app window' $true }
else { Log 'FAIL' 'window not visible after second launch' $true }
Bring-Front
Shot 'reopened-window-front' | Out-Null

# Stop for real: confirm state may have persisted; click Stop, and if
# the process is still alive click again (first click only arms it).
Click-Client 'stop-confirm-tap' 360 525 2500
if (-not $proc.HasExited) {
  Log 'NOTE' 'process still alive after stop tap (confirm had reset); clicking Stop again'
  Click-Client 'stop-confirm-tap-again' 360 525 2500
}
Start-Sleep -Seconds 2
Shot 'after-stop-desktop' | Out-Null
if ($proc.HasExited) { Log 'PASS' "Stop exited the helper (exit code $($proc.ExitCode))" $true }
else {
  Log 'FAIL' 'helper still running after Stop confirm clicks' $true
  Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
}


# ---- autostart + folder icon + EXE icon (Asif) ----
$runVal = (Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name PhoneTransferHelper -ErrorAction SilentlyContinue).PhoneTransferHelper
if ($runVal -and $runVal -match '-quiet') { Log 'PASS' "autostart Run entry created quiet: $runVal" $true }
else { Log 'FAIL' "autostart Run entry missing/not quiet: $runVal" $true }
$ini = Join-Path $root 'desktop.ini'; $ico = Join-Path $root 'toho-transfer.ico'
if ((Test-Path $ini) -and (Test-Path $ico) -and ((Get-Content $ini -Raw) -match 'IconResource=toho-transfer.ico')) {
  Log 'PASS' 'transfer folder desktop.ini + hidden ico present' $true
} else { Log 'FAIL' 'transfer folder icon files missing' $true }
try {
  Add-Type -AssemblyName System.Drawing
  $exeIcon = [System.Drawing.Icon]::ExtractAssociatedIcon($ExePath)
  if ($exeIcon -and $exeIcon.Width -gt 0) { Log 'PASS' "EXE icon embedded ($($exeIcon.Width)x$($exeIcon.Height))" $true }
  else { Log 'FAIL' 'EXE icon missing' $true }
} catch { Log 'FAIL' "EXE icon check: $_" $true }
# Explorer screenshot: parent folder shows transfer folder with logo.
Start-Process explorer.exe -ArgumentList "/select,`"$root`""
Start-Sleep -Seconds 4
Shot 'explorer-transfer-folder-icon' | Out-Null
Get-Process explorer -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle } | ForEach-Object { $_.CloseMainWindow() | Out-Null }

# ---- collect logs / summary ----
foreach ($f in @('helper.log')) {
  $src = Join-Path $data $f
  if (Test-Path $src) { Copy-Item $src (Join-Path $OutDir $f) -Force }
}
Copy-Item $cfgPath (Join-Path $OutDir 'config-after-test.json') -Force -ErrorAction SilentlyContinue
$summary = [ordered]@{
  screenshots = $script:Shot
  coreFailures = $script:CoreFail
  results = $script:Results
  simulated = 'pair/upload/verify/forget/re-pair/unpair over localhost https 47821; clicks are real mouse input on the runner desktop'
  notProven = 'Wi-Fi UDP discovery, phone hotspot, USB tethering, SmartScreen, UAC consent click, tray icon click, real Android phone'
}
$summary | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $OutDir 'summary.json')
Log 'INFO' "screenshots taken: $($script:Shot); core failures: $($script:CoreFail.Count)"
if ($script:CoreFail.Count -gt 0) { exit 1 }
exit 0
