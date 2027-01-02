param(
  [Parameter(Mandatory=$true)][string]$ExePath,
  [Parameter(Mandatory=$true)][string]$OutDir
)
# Update-card test: EXE is stamped 1.3.24 so the real GitHub latest
# release (1.3.25+) triggers the update card. Clicks Update, verifies
# download+SHA+swap+restart, screenshots every step. Test branch only.
$ErrorActionPreference = 'Continue'
New-Item -ItemType Directory -Force $OutDir | Out-Null
$script:Shot = 0; $script:Fail = @()
function Log([string]$s,[string]$m,[bool]$core=$false){
  Write-Host "[$s] $m"; Add-Content (Join-Path $OutDir 'steps.txt') "[$s] $m"
  if($core -and $s -eq 'FAIL'){$script:Fail += $m}
}
function Shot([string]$name){
  $script:Shot++
  $file = Join-Path $OutDir ('{0:D2}-{1}.png' -f $script:Shot,$name)
  try{
    Add-Type -AssemblyName System.Windows.Forms; Add-Type -AssemblyName System.Drawing
    $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $bmp=New-Object System.Drawing.Bitmap $b.Width,$b.Height
    $g=[System.Drawing.Graphics]::FromImage($bmp)
    $g.CopyFromScreen($b.Location,[System.Drawing.Point]::Empty,$b.Size)
    $bmp.Save($file,[System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose();$bmp.Dispose(); Log 'SHOT' $file
  }catch{ Log 'FAIL' "screenshot $name : $_" $true }
}
Add-Type @'
using System; using System.Runtime.InteropServices; using System.Text;
public class WinU {
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll")] public static extern bool MoveWindow(IntPtr h,int x,int y,int w,int hh,bool r);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h,int c);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool ClientToScreen(IntPtr h, ref POINT p);
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x,int y);
  [DllImport("user32.dll")] public static extern void mouse_event(uint f,uint dx,uint dy,uint d,UIntPtr e);
  [StructLayout(LayoutKind.Sequential)] public struct POINT{public int X,Y;}
}
'@
function Find-Window([int]$procId){
  $script:found=[IntPtr]::Zero
  $cb=[WinU+EnumProc]{param($h,$l)
    $p2=0; [WinU]::GetWindowThreadProcessId($h,[ref]$p2)|Out-Null
    if($p2 -eq $procId){
      $cls=New-Object System.Text.StringBuilder 256
      [WinU]::GetClassName($h,$cls,256)|Out-Null
      if($cls.ToString() -eq 'TohoTransferApp'){$script:found=$h;return $false}
    }; return $true}
  [WinU]::EnumWindows($cb,[IntPtr]::Zero)|Out-Null
  return $script:found
}
$root=Join-Path $env:RUNNER_TEMP 'PhoneTransferUpdate'
$data=Join-Path $env:RUNNER_TEMP 'TohoDataUpdate'
New-Item -ItemType Directory -Force $root,$data|Out-Null
# Copy exe to a writable temp dir: self-update swaps this file.
$exe=Join-Path $env:RUNNER_TEMP 'TohoTransfer-Laptop.exe'
Copy-Item $ExePath $exe -Force
$verBefore = & $exe -version 2>&1 | Out-String
Log 'INFO' "version before: $($verBefore.Trim())"
$proc=Start-Process $exe -ArgumentList @('-root',$root,'-data',$data) -WindowStyle Hidden -PassThru `
  -RedirectStandardOutput (Join-Path $OutDir 'helper-stdout.log') -RedirectStandardError (Join-Path $OutDir 'helper-stderr.log')
$hwnd=[IntPtr]::Zero
for($i=0;$i -lt 20 -and $hwnd -eq [IntPtr]::Zero;$i++){$hwnd=Find-Window $proc.Id; if($hwnd -eq [IntPtr]::Zero){Start-Sleep -Milliseconds 500}}
if($hwnd -ne [IntPtr]::Zero){Log 'PASS' 'app window found (old version)' $true}else{Log 'FAIL' 'app window not found' $true}
[WinU]::ShowWindow($hwnd,5)|Out-Null; [WinU]::MoveWindow($hwnd,40,40,1120,720,$true)|Out-Null; [WinU]::SetForegroundWindow($hwnd)|Out-Null
Start-Sleep -Seconds 2; Shot 'home-old-version-checking-update'
# Wait for auto-check to find the update.
$avail=$false; $latest=''
for($i=0;$i -lt 30;$i++){
  try{
    $st=Invoke-RestMethod 'http://127.0.0.1:47823/status' -TimeoutSec 5
    if($st.update.updateAvailable){$avail=$true;$latest=$st.update.latest;break}
  }catch{}
  Start-Sleep -Seconds 2
}
if($avail){Log 'PASS' "update card triggered: latest=$latest" $true}else{Log 'FAIL' 'update never became available (auto-check)' $true}
[WinU]::SetForegroundWindow($hwnd)|Out-Null; Start-Sleep -Milliseconds 800
Shot 'home-update-card-ready'
# Find the white Update pill by pixels (right column, solid white run),
# not guessed coordinates: window size/DPI/firewall card shift it, and a
# guessed click missed the button in run 53291724608 (no applying state,
# no error, version unchanged).
function Find-UpdateButton {
  Add-Type -AssemblyName System.Windows.Forms; Add-Type -AssemblyName System.Drawing
  $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds
  $bmp=New-Object System.Drawing.Bitmap $b.Width,$b.Height
  $g=[System.Drawing.Graphics]::FromImage($bmp)
  $g.CopyFromScreen($b.Location,[System.Drawing.Point]::Empty,$b.Size)
  $g.Dispose()
  $x0=[int]($b.Width*0.55); $y0=[int]($b.Height*0.30); $y1=[int]($b.Height*0.92)
  $best=$null
  for($y=$y0;$y -lt $y1;$y+=2){
    $run=0; $runStart=0
    for($x=$x0;$x -lt $b.Width;$x+=2){
      $c=$bmp.GetPixel($x,$y)
      if($c.R -gt 240 -and $c.G -gt 240 -and $c.B -gt 240){
        if($run -eq 0){$runStart=$x}; $run+=2
        if($run -ge 60 -and ($null -eq $best -or $y -gt $best.Y)){
          $best=@{X=[int]($runStart+$run/2); Y=$y}
        }
      } else { $run=0 }
    }
  }
  $bmp.Dispose()
  return $best
}
function Click-Update {
  $btn=Find-UpdateButton
  if($null -eq $btn){ Log 'FAIL' 'Update pill not found by pixel search' $true; return $false }
  Log 'INFO' "Update pill found at screen($($btn.X),$($btn.Y))"
  Shot 'before-click-update'
  [WinU]::SetCursorPos($btn.X,$btn.Y)|Out-Null; Start-Sleep -Milliseconds 250
  [WinU]::mouse_event(0x0002,0,0,0,[UIntPtr]::Zero); Start-Sleep -Milliseconds 120
  [WinU]::mouse_event(0x0004,0,0,0,[UIntPtr]::Zero)
  Log 'CLICK' "update at screen($($btn.X),$($btn.Y))"
  return $true
}
[void](Click-Update)
# Confirm the click landed: applying=true, an error, or old process exit.
# If none within 12s the click missed; scan and click once more.
$landed=$false
for($i=0;$i -lt 6 -and -not $landed;$i++){
  Start-Sleep -Seconds 2
  if($proc.HasExited){$landed=$true;break}
  try{
    $st=Invoke-RestMethod 'http://127.0.0.1:47823/status' -TimeoutSec 3
    if($st.update.applying -or $st.update.applyError){$landed=$true}
  }catch{ $landed=$true }
}
if(-not $landed){
  Log 'INFO' 'first Update click did not land (no applying/error); retrying'
  [WinU]::SetForegroundWindow($hwnd)|Out-Null; Start-Sleep -Milliseconds 800
  [void](Click-Update)
}
# Progress bar proof: poll fast, log every stage/percent seen,
# screenshot each stage change (download % -> verify -> install).
$seenStages=@{}; $sawPercent=$false; $pollEnd=(Get-Date).AddSeconds(60)
while((Get-Date)-lt $pollEnd -and -not $proc.HasExited){
  try{
    $st=Invoke-RestMethod 'http://127.0.0.1:47823/status' -TimeoutSec 2
    $stage=[string]$st.update.stage; $pct=$st.update.percent
    if($stage){
      if($null -ne $pct -and $pct -ge 0){$sawPercent=$true}
      if(-not $seenStages.ContainsKey($stage)){
        $seenStages[$stage]=$true
        Log 'INFO' "update progress stage=$stage percent=$pct downloaded=$($st.update.downloaded) total=$($st.update.total)"
        Shot ("update-progress-"+$stage)
      }
    }
    if($stage -eq 'restarting'){break}
  }catch{}
  Start-Sleep -Milliseconds 200
}
if($seenStages.Count -gt 0){Log 'PASS' "update progress stages seen: $($seenStages.Keys -join ',')" $true}
else{Log 'FAIL' 'no update progress stage reported in /status' $true}
if($sawPercent){Log 'PASS' 'download percent reported in /status' $true}
else{Log 'INFO' 'percent not captured (download too fast to poll)'}
Shot 'update-downloading-or-restarting'
# Old process should exit and a new helper (updated exe) take over.
$deadline=(Get-Date).AddSeconds(90); $back=$false
while((Get-Date)-lt $deadline){
  Start-Sleep -Seconds 3
  try{
    $h=Invoke-WebRequest 'http://127.0.0.1:47823/healthz' -TimeoutSec 3
    if($h.Content -match 'toho' -and $proc.HasExited){$back=$true;break}
  }catch{}
}
Shot 'after-update-restart'
if($back){Log 'PASS' 'helper restarted after update and healthz responds' $true}
else{Log 'FAIL' "restart after update not confirmed (old exited=$($proc.HasExited))" $true}
# Stop whatever helper is running now, then check exe version on disk.
try{
  $st=Invoke-RestMethod 'http://127.0.0.1:47823/status' -TimeoutSec 5
  Log 'INFO' "status after update: $($st|ConvertTo-Json -Compress)"
}catch{}
Get-Process | Where-Object { $_.Path -eq $exe } | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 2
Shot 'after-stop-updated-helper'
$verAfter = & $exe -version 2>&1 | Out-String
Log 'INFO' "version after: $($verAfter.Trim())"
if($verAfter -match [regex]::Escape($latest) -and $latest){Log 'PASS' "exe on disk is now $latest (self-update swap verified)" $true}
else{Log 'FAIL' "exe version after update does not match latest $latest" $true}
$bak = Get-ChildItem "$exe*" -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Name
Log 'INFO' "exe files after update: $($bak -join ', ')"
Copy-Item (Join-Path $data 'helper.log') (Join-Path $OutDir 'helper.log') -Force -ErrorAction SilentlyContinue
@{screenshots=$script:Shot;coreFailures=$script:Fail;latest=$latest}|ConvertTo-Json|Set-Content (Join-Path $OutDir 'summary.json')
if($script:Fail.Count -gt 0){exit 1}
exit 0
