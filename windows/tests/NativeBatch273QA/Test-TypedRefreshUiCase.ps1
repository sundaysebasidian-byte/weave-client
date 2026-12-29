param(
    [Parameter(Mandatory)][string] $AppPath,
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string] $ExpectedAppSha256,
    [Parameter(Mandatory)][string] $CaseRoot,
    [Parameter(Mandatory)][string] $EvidenceRoot,
    [Parameter(Mandatory)][ValidateSet('selected-all','review-persistence','stale','cancel','observer','reopen','share-lifecycle','status-layout','network-settings','network-reopen','knot-lifecycle','recheck-lifecycle','diagnostics-lifecycle','route-editor','route-editor-reopen','failed-retry','history-owner','connection-draft','batch-delete','batch-delete-reopen','receive-owner','receive-owner-reopen','import-ingress','import-ingress-reopen','navigation-visits','inspector-session-lease','camera-clipboard-privacy','home-applied-exit-member','update-installer-lease','reviewed-profile-import-undo','reviewed-direct-ingress','reviewed-profile-reopen','node-quality-selection','node-selection-intent','proxy-snapshot','proxy-recovery','domain-rule-recovery','reconnect-stop-lease','startup-health-lease','network-event-lease')][string] $Mode,
    [string] $ReopenFrom='',
    [string] $ExpectedReopenReceipt='',
    [string] $ExpectedReopenReceiptSha256='',
    [string] $ExpectedPredecessorMode='',
    [string] $ExpectedPredecessorCase='',
    [Parameter(Mandatory)][ValidateSet('wide','compact')][string] $Layout,
    [Parameter(Mandatory)][ValidateSet('en','zh')][string] $Locale,
    [ValidateSet('Light','Dark')][string] $Theme='Dark'
)
$ErrorActionPreference='Stop'
if($Mode -cnotin @('status-layout','knot-lifecycle','route-editor','route-editor-reopen') -and $Theme -cne 'Dark'){throw 'Existing typed cases require exact Dark theme'}
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -cne 'push' -or
  $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-279-native60-1229-7d6e1c9-v38-seven-gesture-root-proof' -or $env:GITHUB_WORKFLOW -cne 'Windows preview' -or $env:GITHUB_RUN_ATTEMPT -cne '1'){throw 'Disposable exact QA-only push workflow required'}

if(-not [IO.Path]::IsPathFullyQualified($env:RUNNER_TEMP)){throw 'Runner temp missing or relative'}
$runner=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($env:RUNNER_TEMP))
function Canonical-RunnerPath([string]$Path){
 if(-not [IO.Path]::IsPathFullyQualified($Path)){throw 'Relative QA path forbidden'}
 $full=[IO.Path]::GetFullPath($Path)
 if(-not $full.StartsWith($runner+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'QA path out of disposable runner temp'}
 $current=$full
 while($current){
  if(Test-Path -LiteralPath $current){
   $item=Get-Item -LiteralPath $current -Force
   if(($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0){throw 'Reparse ancestor or destination forbidden in QA'}
  }
  $parent=[IO.Path]::GetDirectoryName($current)
  if([string]::IsNullOrEmpty($parent) -or $parent -ceq $current){break}
  $current=$parent
 }
 return $full
}
function Within([string]$Path,[string]$Directory){
 return $Path.StartsWith([IO.Path]::TrimEndingDirectorySeparator($Directory)+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)
}
$CaseRoot=Canonical-RunnerPath $CaseRoot
$EvidenceRoot=Canonical-RunnerPath $EvidenceRoot
$AppPath=Canonical-RunnerPath $AppPath
if((Test-Path -LiteralPath $CaseRoot) -or (Test-Path -LiteralPath $EvidenceRoot) -or
  $CaseRoot.Equals($EvidenceRoot,[StringComparison]::OrdinalIgnoreCase) -or
  (Within $CaseRoot $EvidenceRoot) -or (Within $EvidenceRoot $CaseRoot) -or
  (Within $AppPath $CaseRoot) -or (Within $AppPath $EvidenceRoot) -or -not(Test-Path -LiteralPath $AppPath -PathType Leaf)){
 throw 'Case/evidence must be distinct fresh runner roots and executable a separate existing file'
}
if((Get-FileHash -LiteralPath $AppPath -Algorithm SHA256).Hash -ine $ExpectedAppSha256){throw 'QA executable hash mismatch before launch'}
$existing=@(Get-Process -Name ([IO.Path]::GetFileNameWithoutExtension($AppPath)) -ErrorAction SilentlyContinue)
if($existing.Count -ne 0){throw 'Existing same executable process: no QA launch or activation'}
New-Item -ItemType Directory -Path $CaseRoot,$EvidenceRoot -ErrorAction Stop|Out-Null
$null=Canonical-RunnerPath $CaseRoot;$null=Canonical-RunnerPath $EvidenceRoot
function Write-NewUtf8([string]$Path,[string]$Text){
 $safe=Canonical-RunnerPath $Path
 $pending=Canonical-RunnerPath ($safe+'.pending')
 if((Test-Path -LiteralPath $safe) -or (Test-Path -LiteralPath $pending)){throw 'Preexisting trace/ack destination or stage'}
 # Publish only complete, closed bytes by same-directory, no-overwrite
 # rename. File.Exists(final) is the app's readiness predicate; creating
 # final before writing exposes a zero-length ready marker to that reader.
 $bytes=[Text.UTF8Encoding]::new($false,$true).GetBytes($Text)
 $ownedStage=$false
 try{
  $out=[IO.File]::Open($pending,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  $ownedStage=$true
  try{$out.Write($bytes,0,$bytes.Length)}finally{$out.Dispose()}
  $null=Canonical-RunnerPath $pending;$null=Canonical-RunnerPath $safe
  [IO.File]::Move($pending,$safe)
  $ownedStage=$false
 }finally{
  # Never remove a preexisting stage/final or overwrite another publisher.
  # A failed own publication must not leave a false readiness file.
  if($ownedStage){
   $owned=Canonical-RunnerPath $pending
   if(Test-Path -LiteralPath $owned){
    if(-not(Test-Path -LiteralPath $owned -PathType Leaf)){throw 'Uncertain owned IPC stage cleanup'}
    [IO.File]::Delete($owned)
   }
  }
 }
}
function Capture-PublishedSignals([string[]]$Names){
 # Call only after proved contained app/job drain. All names are from the
 # finite known synthetic signal roster; never read data/profile contents.
 $rows=@();$pending=@()
 foreach($name in $Names){
  $source=Canonical-RunnerPath (Join-Path $CaseRoot $name)
  $stage=Canonical-RunnerPath ($source+'.pending')
  if(Test-Path -LiteralPath $stage){$pending+=@($name)}
  if(-not(Test-Path -LiteralPath $source)){continue}
  if(-not(Test-Path -LiteralPath $source -PathType Leaf)){throw 'Unexpected IPC signal type'}
  $stream=[IO.File]::Open($source,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
  try{
   $length=$stream.Length
   if($length -lt 0 -or $length -gt 128){throw 'Oversized synthetic IPC signal'}
   [byte[]]$raw=[byte[]]::new([int]$length)
   $stream.ReadExactly($raw,0,$raw.Length)
   if($stream.Length -ne $length){throw 'Synthetic IPC signal changed'}
  }finally{$stream.Dispose()}
  $rows+=@([ordered]@{name=$name;bytes=$raw.LongLength;sha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant();base64=[Convert]::ToBase64String($raw)})
 }
 Write-NewUtf8 (Join-Path $EvidenceRoot 'ipc-signals.json') ([ordered]@{rows=$rows;pending=$pending}|ConvertTo-Json -Depth 7)
 if($pending.Count -ne 0){throw 'Unfinished synthetic IPC publication remains'}
}
function Read-BoundedRaw([string]$Path,[long]$Max){
 $safe=Canonical-RunnerPath $Path
 if(-not(Within $safe $CaseRoot) -or -not(Test-Path -LiteralPath $safe -PathType Leaf)){throw 'Missing or out of case raw file'}
 $info=Get-Item -LiteralPath $safe -Force
 if(($info.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or $info.Length -lt 1 -or $info.Length -gt $Max){throw 'Unsafe or oversized case raw file'}
 $bytes=[IO.File]::ReadAllBytes($safe)
 if($bytes.LongLength -ne $info.Length -or $bytes.LongLength -gt $Max){throw 'Case raw file changed or exceeded bounded read'}
 return ,$bytes
}
function Copy-BoundedRaw([string]$Source,[string]$Target,[long]$Max){
 $bytes=Read-BoundedRaw $Source $Max
 $targetPath=Canonical-RunnerPath $Target
 if(-not(Within $targetPath $EvidenceRoot) -or (Test-Path -LiteralPath $targetPath)){throw 'Raw copy destination not fresh evidence'}
 $stream=[IO.File]::Open($targetPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
 try{$stream.Write($bytes,0,$bytes.Length)}finally{$stream.Dispose()}
}
Write-NewUtf8 (Join-Path $CaseRoot 'typed-refresh-qa.marker') 'typed-refresh-qa-v1'
if($Mode -ceq 'share-lifecycle'){Write-NewUtf8 (Join-Path $CaseRoot 'share-phase.txt') 'empty';$shareInitialPhaseTick=[Diagnostics.Stopwatch]::GetTimestamp()}
$data=New-Item -ItemType Directory -Path (Join-Path $CaseRoot 'data') -ErrorAction Stop

Write-NewUtf8 (Join-Path $data.FullName 'close-behavior.txt') 'exit'
$featureModes=@('failed-retry','history-owner','connection-draft','batch-delete','batch-delete-reopen','receive-owner','receive-owner-reopen','import-ingress','import-ingress-reopen','navigation-visits')
$featureReopen=@('batch-delete-reopen','receive-owner-reopen','import-ingress-reopen')
$privateFeature=$Mode -cin @('receive-owner','import-ingress')
$reopenHashes=$null
if($Mode -cin (@('reopen','network-reopen','route-editor-reopen','reviewed-profile-reopen')+$featureReopen)){
  $sourceModeAllowed=if($Mode -ceq 'network-reopen'){$ExpectedPredecessorMode -ceq 'network-settings'}elseif($Mode -ceq 'route-editor-reopen'){$ExpectedPredecessorMode -ceq 'route-editor'}elseif($Mode -ceq 'reviewed-profile-reopen'){$ExpectedPredecessorMode -ceq 'reviewed-profile-import-undo'}elseif($Mode -cin $featureReopen){$ExpectedPredecessorMode -ceq $Mode.Substring(0,$Mode.Length-7)}else{$ExpectedPredecessorMode -cin @('selected-all','cancel','observer')}
  $sourceCaseExpected=if($Mode -ceq 'network-reopen'){'typed-network-settings-'+$Locale+'-'+$Layout}elseif($Mode -ceq 'route-editor-reopen'){'typed-route-editor-en-wide'}elseif($Mode -ceq 'reviewed-profile-reopen'){'typed-reviewed-profile-import-undo-en-wide'}elseif($Mode -cin $featureReopen){'typed-'+$ExpectedPredecessorMode+'-en-wide'}else{'typed-'+$ExpectedPredecessorMode}
  $ReopenFrom=Canonical-RunnerPath $ReopenFrom
  $expectedFile=Canonical-RunnerPath $ExpectedReopenReceipt
  if($ReopenFrom.Equals($CaseRoot,[StringComparison]::OrdinalIgnoreCase) -or (Within $ReopenFrom $CaseRoot) -or
     (Within $CaseRoot $ReopenFrom) -or -not(Test-Path -LiteralPath $expectedFile -PathType Leaf)){throw 'Invalid separate reopened source'}
  $ei=Get-Item -LiteralPath $expectedFile -Force
  if($ei.Length -lt 1 -or $ei.Length -gt 65536 -or ($ei.Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Unsafe reopen receipt file'}

  $expectedBytes=[IO.File]::ReadAllBytes($expectedFile)
  $expectedDigest=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($expectedBytes)).ToLowerInvariant()
  if($ExpectedReopenReceiptSha256 -cnotmatch '^[0-9a-f]{64}$' -or $expectedDigest -cne $ExpectedReopenReceiptSha256 -or
     $expectedBytes.Length -ne $ei.Length -or -not $sourceModeAllowed -or
     $ExpectedPredecessorCase -cne $sourceCaseExpected -or
     (Split-Path $ReopenFrom -Leaf) -cne $ExpectedPredecessorCase -or
     (Split-Path (Split-Path $expectedFile -Parent) -Leaf) -cne $ExpectedPredecessorCase -or
     (Split-Path $expectedFile -Leaf) -cne 'post-close-durable-hashes.json'){
   throw 'Parent predecessor mode/case/exact closed-receipt hash mismatch'
  }
  $expected=[Text.UTF8Encoding]::new($false,$true).GetString($expectedBytes)|ConvertFrom-Json
  if($expected.mode -cne $ExpectedPredecessorMode -or $expected.caseName -cne $ExpectedPredecessorCase -or $expected.actualJobDrain -ne $true){throw 'Source case did not carry actual closed job proof'}

  if($expected.drained -ne $true -or $expected.synthetic -ne $true){throw 'No actual closed fixture receipt'}
  if($expected.mode -cne $ExpectedPredecessorMode -or -not $sourceModeAllowed){throw 'Reopen source is not exact prior successful mode'}
  if($Mode -ceq 'reviewed-profile-reopen' -and ($expected.synthetic -isnot [bool] -or $expected.drained -isnot [bool] -or $expected.actualJobDrain -isnot [bool])){throw 'Strict reviewed predecessor boolean proof'}
  $reopenHashes=$expected.hashes
  if(@($reopenHashes.PSObject.Properties.Name).Count -ne 3){throw 'Expected exact three predecessor hash pins'}
  foreach($name in @('subscriptions.bin','app-routes.bin','preferences.bin')){
   $source=Canonical-RunnerPath (Join-Path $ReopenFrom ('data/'+$name))
   $item=Get-Item -LiteralPath $source -Force
   if($item.PSIsContainer -or $item.Length -lt 1 -or $item.Length -gt 4MB -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Unexpected synthetic ciphertext file'}
   $bytes=[IO.File]::ReadAllBytes($source)
   $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
   if($bytes.Length -ne $item.Length -or $hash -cne $reopenHashes.$name){throw 'Exact prior ciphertext pin mismatch'}
   $target=Canonical-RunnerPath (Join-Path $data.FullName $name)
   $stream=[IO.File]::Open($target,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
   try{$stream.Write($bytes,0,$bytes.Length)}finally{$stream.Dispose();[Security.Cryptography.CryptographicOperations]::ZeroMemory($bytes)}
   if((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ine $hash){throw 'Copied task ciphertext hash mismatch'}
  }
  Write-NewUtf8 (Join-Path $CaseRoot 'reopen-pins.json') ($reopenHashes|ConvertTo-Json -Compress)
}elseif($ReopenFrom -ne '' -or $ExpectedReopenReceipt -ne '' -or $ExpectedReopenReceiptSha256 -ne '' -or $ExpectedPredecessorMode -ne '' -or $ExpectedPredecessorCase -ne ''){throw 'Unexpected reopen operands'}

$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_STATE','WEAVE_PREVIEW_WIDE','WEAVE_PREVIEW_COMPACT','WEAVE_PREVIEW_WIDTH','WEAVE_PREVIEW_SWITCH_LANGUAGE','WEAVE_CHART_SAMPLE','WEAVE_PREVIEW_DIAGNOSTICS','WEAVE_PREVIEW_KNOT','WEAVE_PREVIEW_LIBRARY','WEAVE_PREVIEW_MODE','WEAVE_PREVIEW_THEME','WEAVE_MIHOMO_PATH','WEAVE_TEST_TUN','WEAVE_QA_TYPED_ROOT','WEAVE_QA_TYPED_MODE','WEAVE_QA_TYPED_LAYOUT','WEAVE_QA_TYPED_LOCALE')
$saved=@{}
foreach($n in $envNames){$saved[$n]=[Environment]::GetEnvironmentVariable($n);[Environment]::SetEnvironmentVariable($n,$null)}
$env:WEAVE_DATA_ROOT=$data.FullName
$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $CaseRoot 'startup.txt'
$env:WEAVE_PREVIEW_LANGUAGE=if($Locale -eq 'en'){'en'}else{'zh-CN'}
$env:WEAVE_PREVIEW_PAGE='1'
if($Layout -eq 'compact'){$env:WEAVE_PREVIEW_COMPACT='1'}else{$env:WEAVE_PREVIEW_WIDE='1'}
$env:WEAVE_QA_TYPED_ROOT=$CaseRoot
$env:WEAVE_QA_TYPED_MODE=$Mode
$env:WEAVE_QA_TYPED_LAYOUT=$Layout
$env:WEAVE_QA_TYPED_LOCALE=$Locale
$env:WEAVE_PREVIEW_MODE=$Theme
$script:p=$null;$script:w=$null;$script:unsafeCase=$false;$appStartAttempted=$false;$normalAppClose=$false
$jobHandle=[IntPtr]::Zero
$script:activeHeldProbe=$null;$script:lastHeldProbe=$null;$script:activeHeldClock=$null;$script:heldInitialViewport=$null;$script:activeHeldShot=$null
$caseBodyCompleted=$false;$primaryFailure=$null;$finalizationErrors=@();$lastOperation=0;$finalHashes=$null;$script:activeReviewCandidates=@();$script:activeReviewOperation=0
$jobProof=[ordered]@{attempted=$false;handleCreated=$false;driverAssigned=$false;driverMemberVerified=$false;prelaunchUnavailable=$false;prelaunchCleanupVerified=$false;prelaunchReason=$null;prelaunchFailureCode=$null;prelaunchHadHandle=$false;prelaunchMemberKnownFalse=$false;prelaunchHandleClosed=$false;launchMethod=$null;initialVerified=$false;initial=$null;appMember=$false;launchVerified=$false;launch=$null;final=$null;drainVerified=$false;handleClosed=$false;error='not-attempted';driverPid=$PID}
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
Add-Type -AssemblyName System.Drawing.Common
Add-Type -AssemblyName System.Windows.Forms
if(-not ('BatchAWindowCapture' -as [type])){
 Add-Type @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
public static class BatchAWindowCapture {
 [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left,Top,Right,Bottom; }
 [StructLayout(LayoutKind.Sequential)] private struct POINT { public int X,Y; }
 [StructLayout(LayoutKind.Sequential)] private struct MONITORINFO { public uint Size; public RECT Monitor,Work; public uint Flags; }
 public sealed class Frame {
  public RECT Bounds,Monitor,Work; public uint Dpi,Owner;
 }
 [DllImport("user32.dll",SetLastError=true)] private static extern bool GetClientRect(IntPtr hwnd,out RECT rect);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool ClientToScreen(IntPtr hwnd,ref POINT point);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool GetWindowRect(IntPtr hwnd,out RECT rect);
 [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hwnd);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll",SetLastError=true)] private static extern uint GetWindowThreadProcessId(IntPtr hwnd,out uint pid);
 [DllImport("user32.dll")] private static extern IntPtr MonitorFromWindow(IntPtr hwnd,uint flags);
 [DllImport("user32.dll",EntryPoint="GetMonitorInfoW",SetLastError=true)] private static extern bool GetMonitorInfo(IntPtr monitor,ref MONITORINFO info);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool SetWindowPos(IntPtr hwnd,IntPtr after,int x,int y,int w,int h,uint flags);
 [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr hwnd);
 [DllImport("user32.dll",SetLastError=true)] private static extern IntPtr SetThreadDpiAwarenessContext(IntPtr context);
 [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr hwnd,uint attribute,out RECT rect,uint size);
 public static IntPtr EnterPhysicalPixels() {
  IntPtr prior=SetThreadDpiAwarenessContext(new IntPtr(-4));
  if(prior==IntPtr.Zero)throw new Win32Exception(Marshal.GetLastWin32Error(),"Physical screenshot DPI context unavailable");
  return prior;
 }
 public static void LeavePhysicalPixels(IntPtr prior) {
  if(prior==IntPtr.Zero || SetThreadDpiAwarenessContext(prior)==IntPtr.Zero)
   throw new Win32Exception(Marshal.GetLastWin32Error(),"Could not restore driver DPI context");
 }
 private static void Owner(IntPtr hwnd,uint pid) {
  uint owner;
  if(hwnd==IntPtr.Zero || GetWindowThreadProcessId(hwnd,out owner)==0 || owner!=pid)
   throw new InvalidOperationException("Window is not exact fixture process");
 }
 private static MONITORINFO MonitorInfo(IntPtr hwnd) {
  var monitor=MonitorFromWindow(hwnd,2);var info=new MONITORINFO { Size=(uint)Marshal.SizeOf<MONITORINFO>() };
  if(monitor==IntPtr.Zero || !GetMonitorInfo(monitor,ref info))throw new Win32Exception(Marshal.GetLastWin32Error(),"Monitor bounds unavailable");
  return info;
 }
 public static void FitOwnedWindow(IntPtr hwnd,uint pid) {
  Owner(hwnd,pid);
  var m=MonitorInfo(hwnd);
  RECT r;if(!GetWindowRect(hwnd,out r))throw new Win32Exception(Marshal.GetLastWin32Error());
  int w=Math.Min(r.Right-r.Left,m.Work.Right-m.Work.Left-16),h=Math.Min(r.Bottom-r.Top,m.Work.Bottom-m.Work.Top-16);
  if(w<320 || h<320)throw new InvalidOperationException("No sufficient owned viewport");
  int x=Math.Max(m.Work.Left+8,Math.Min(r.Left,m.Work.Right-8-w));
  int y=Math.Max(m.Work.Top+8,Math.Min(r.Top,m.Work.Bottom-8-h));
  Owner(hwnd,pid);
  if((x!=r.Left || y!=r.Top || w!=r.Right-r.Left || h!=r.Bottom-r.Top) &&
   !SetWindowPos(hwnd,IntPtr.Zero,x,y,w,h,0x0014))throw new Win32Exception(Marshal.GetLastWin32Error(),"Owned window fit failed");
 }
 // Read-only physical screen origin and exclusive client rectangle, owner
 // verified before and after. Caller has already entered PMv2 context.
 public static RECT ReadOwnedClientFrame(IntPtr hwnd,uint pid) {
  Owner(hwnd,pid);RECT r;
  if(!GetClientRect(hwnd,out r))throw new Win32Exception(Marshal.GetLastWin32Error(),"Owned client rectangle unavailable");
  if(r.Left!=0||r.Top!=0||r.Right<=0||r.Bottom<=0||r.Right>4000||r.Bottom>3000)
   throw new InvalidOperationException("Unexpected owned client coordinates");
  var a=new POINT {X=r.Left,Y=r.Top};var b=new POINT {X=r.Right,Y=r.Bottom};
  if(!ClientToScreen(hwnd,ref a)||!ClientToScreen(hwnd,ref b))throw new Win32Exception(Marshal.GetLastWin32Error(),"Owned physical client origin unavailable");
  if(b.X-a.X!=r.Right-r.Left||b.Y-a.Y!=r.Bottom-r.Top)
   throw new InvalidOperationException("Owned physical client dimensions changed");
  Owner(hwnd,pid);return new RECT {Left=a.X,Top=a.Y,Right=b.X,Bottom=b.Y};
 }
 public static Frame ReadOwnedFullFrame(IntPtr hwnd,uint pid) {
  Owner(hwnd,pid);var m=MonitorInfo(hwnd);
  RECT r;int hr=DwmGetWindowAttribute(hwnd,9,out r,(uint)Marshal.SizeOf<RECT>());
  if(hr!=0)throw new InvalidOperationException("DWM full frame query failed: "+hr.ToString("X8"));
  uint dpi=GetDpiForWindow(hwnd);
  if(dpi==0 || r.Left<m.Monitor.Left || r.Top<m.Monitor.Top || r.Right>m.Monitor.Right || r.Bottom>m.Monitor.Bottom ||
   r.Left<m.Work.Left || r.Top<m.Work.Top || r.Right>m.Work.Right || r.Bottom>m.Work.Bottom ||
   r.Right-r.Left<=300 || r.Bottom-r.Top<=300 || r.Right-r.Left>4000 || r.Bottom-r.Top>3000)
   throw new InvalidOperationException("Complete physical DWM frame not on one monitor");
  Owner(hwnd,pid);
  return new Frame {Bounds=r,Monitor=m.Monitor,Work=m.Work,Dpi=dpi,Owner=pid};
 }
}
// Unnamed job, no limit flags and no breakaway allowance. The disposable
// driver is associated before using its unchanged normal Start-Process.
// A failed optional association forbids red continuation; no privilege or
// host configuration changes, no kill-on-close on a job containing the driver.
public static class BatchACaseJob {
 [StructLayout(LayoutKind.Sequential)] private struct Accounting {
  public long TotalUserTime, TotalKernelTime, ThisPeriodTotalUserTime, ThisPeriodTotalKernelTime;
  public uint TotalPageFaultCount, TotalProcesses, ActiveProcesses, TotalTerminatedProcesses;
 }
 [StructLayout(LayoutKind.Sequential)] private struct BasicLimits {
  public long PerProcessUserTimeLimit, PerJobUserTimeLimit;
  public uint LimitFlags;
  public UIntPtr MinimumWorkingSetSize, MaximumWorkingSetSize;
  public uint ActiveProcessLimit;
  public UIntPtr Affinity;
  public uint PriorityClass, SchedulingClass;
 }
 public sealed class Snapshot {
  public uint LimitFlags {get;set;}
  public uint TotalProcesses {get;set;}
  public uint ActiveProcesses {get;set;}
  public long[] ProcessIds {get;set;}
 }
 [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true, EntryPoint="CreateJobObjectW", ExactSpelling=true)]
 private static extern IntPtr CreateJobObject(IntPtr attributes, string name);
 [DllImport("kernel32.dll", SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)]
 private static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
 [DllImport("kernel32.dll")] private static extern IntPtr GetCurrentProcess();
 [DllImport("kernel32.dll", SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)]
 private static extern bool IsProcessInJob(IntPtr process, IntPtr job, [MarshalAs(UnmanagedType.Bool)] out bool member);
 [DllImport("kernel32.dll", SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)]
 private static extern bool QueryInformationJobObject(IntPtr job, int informationClass, IntPtr info, uint bytes, out uint returned);
 [DllImport("kernel32.dll", SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)]
 private static extern bool CloseHandle(IntPtr handle);
 public sealed class SetupCleanupException : Exception {
  public SetupCleanupException(Exception primary,int nativeError) : base("Owned job initialization handle release failed.",new AggregateException(primary,new Win32Exception(nativeError))) {}
 }
 public sealed class PrelaunchUnavailableException : Exception {
  public string Reason {get;private set;}
  public int NativeErrorCode {get;private set;}
  public bool HadHandle {get;private set;}
  public bool MemberKnownFalse {get;private set;}
  public bool HandleClosed {get;private set;}
  public PrelaunchUnavailableException(string reason,int code,bool hadHandle,bool knownFalse,bool closed)
   : base(reason,new Win32Exception(code)) {Reason=reason;NativeErrorCode=code;HadHandle=hadHandle;MemberKnownFalse=knownFalse;HandleClosed=closed;}
 }
 public static IntPtr Begin() {
  IntPtr job=CreateJobObject(IntPtr.Zero,null);
  if(job==IntPtr.Zero)throw new PrelaunchUnavailableException("create-failed-no-handle",Marshal.GetLastWin32Error(),false,false,false);
  bool assigned;
  try { assigned=AssignProcessToJobObject(job,GetCurrentProcess()); }
  catch(Exception error) {
   if(!CloseHandle(job))throw new SetupCleanupException(error,Marshal.GetLastWin32Error());
   throw;
  }
  // Return the retained handle immediately after ASSIGN success. There is
  // no membership/query catch here that could incorrectly permit fallback.
  if(assigned)return job;
  int code=Marshal.GetLastWin32Error();
  bool known=false,member=false;
  try { known=IsProcessInJob(GetCurrentProcess(),job,out member); }
  finally {
   if(!CloseHandle(job))throw new SetupCleanupException(new Win32Exception(code),Marshal.GetLastWin32Error());
  }
  if(!known || member)throw new InvalidOperationException("Failed job association cannot be proven unassigned.");
  throw new PrelaunchUnavailableException("assign-failed-proven-unassigned-closed",code,true,true,true);
 }
 public static void RequireDriverMemberOrThrow(IntPtr job) { RequireMemberOrThrow(job,GetCurrentProcess()); }
 public static void RequireMemberOrThrow(IntPtr job, IntPtr process) {
  bool value;
  if(!IsProcessInJob(process,job,out value))throw new Win32Exception(Marshal.GetLastWin32Error());
  if(!value)throw new InvalidOperationException("Actual process is not a member of the owned job.");
 }
 private static T ReadStruct<T>(IntPtr job,int kind) where T:struct {
  int bytes=Marshal.SizeOf(typeof(T)); IntPtr mem=Marshal.AllocHGlobal(bytes);
  try {
   uint returned;
   if(!QueryInformationJobObject(job,kind,mem,(uint)bytes,out returned))throw new Win32Exception(Marshal.GetLastWin32Error());
   if(returned!=(uint)bytes)throw new InvalidOperationException("Unexpected job accounting struct length.");
   return Marshal.PtrToStructure<T>(mem);
  } finally { Marshal.FreeHGlobal(mem); }
 }
 public static Snapshot Read(IntPtr job) {
  if(IntPtr.Size!=8 || Marshal.SizeOf(typeof(Accounting))!=48 || Marshal.SizeOf(typeof(BasicLimits))!=64)
   throw new InvalidOperationException("Unexpected x64 job accounting layout.");
  var acct=ReadStruct<Accounting>(job,1); var limits=ReadStruct<BasicLimits>(job,2);
  const int maxProcesses=64;
  int bytes=8+IntPtr.Size*maxProcesses; IntPtr mem=Marshal.AllocHGlobal(bytes);
  try {
   uint returned;
   if(!QueryInformationJobObject(job,3,mem,(uint)bytes,out returned))throw new Win32Exception(Marshal.GetLastWin32Error());
   int assigned=Marshal.ReadInt32(mem,0), listed=Marshal.ReadInt32(mem,4);
   if(listed<0 || listed>maxProcesses || assigned!=listed || returned<8+listed*IntPtr.Size || returned>(uint)bytes)
    throw new InvalidOperationException("Incomplete bounded owned-job PID list.");
   var ids=new long[listed];
   for(int i=0;i<listed;i++)ids[i]=Marshal.ReadIntPtr(mem,8+i*IntPtr.Size).ToInt64();
   return new Snapshot {LimitFlags=limits.LimitFlags,TotalProcesses=acct.TotalProcesses,ActiveProcesses=acct.ActiveProcesses,ProcessIds=ids};
  } finally { Marshal.FreeHGlobal(mem); }
 }
 public static void CloseOwnedJobOrThrow(IntPtr job) {
  if(job==IntPtr.Zero)throw new InvalidOperationException("Missing owned job handle.");
  if(!CloseHandle(job))throw new Win32Exception(Marshal.GetLastWin32Error(),"Owned job handle close failed.");
 }
}
'@
}
$AE=[System.Windows.Automation.AutomationElement];$Depth=[System.Windows.Automation.TreeScope]::Descendants
$allCondition=[System.Windows.Automation.Condition]::TrueCondition
function Assert-QA([bool]$Ok,[string]$Msg){if(-not $Ok){throw "Batch A native control: $Msg"}}
function Failure-Info([string]$Stage,$Failure){
 [ordered]@{stage=$Stage;type=$Failure.Exception.GetType().FullName;errorId=$Failure.FullyQualifiedErrorId;message=$Failure.Exception.Message}
}
function Assert-OwnedSafety([bool]$Ok,[string]$Message){
 if(-not $Ok){$script:unsafeCase=$true;throw "Unsafe QA continuation: $Message"}
}
function Require-Owned($el){Assert-OwnedSafety ($null -ne $el -and $el.Current.ProcessId -eq $script:p.Id) 'UIA target is not the owned QA process'}
function Find-Id([string]$Id,$Scope=$script:w,[int]$Seconds=6){
 $condition=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,$Id)
 $deadline=[DateTime]::UtcNow.AddSeconds($Seconds)
 do{
  $list=$Scope.FindAll($Depth,$condition)
  $owned=@(foreach($e in $list){if($e.Current.ProcessId -eq $script:p.Id){$e}})
  if($owned.Count -eq 1){Require-Owned $owned[0];return $owned[0]}
  if($owned.Count -gt 1){throw "Ambiguous QA automation id $Id"}
  if($script:p.HasExited){throw 'QA app exited'}
  Start-Sleep -Milliseconds 50
 }while([DateTime]::UtcNow -lt $deadline)
 throw "Missing owned QA automation id $Id"
}
function Job-View($Snapshot){
 return [ordered]@{limitFlags=$Snapshot.LimitFlags;totalProcesses=$Snapshot.TotalProcesses;activeProcesses=$Snapshot.ActiveProcesses;processIds=@($Snapshot.ProcessIds)}
}
function Job-ExactPids($Snapshot,[long[]]$Expected){
 return ($Snapshot.limitFlags -eq 0 -and $Snapshot.activeProcesses -eq $Expected.Count -and
         @($Snapshot.processIds).Count -eq $Expected.Count -and
         (($Snapshot.processIds|Sort-Object) -join ':') -ceq (($Expected|Sort-Object) -join ':'))
}

function Read-CaseJson([string]$Name,[int]$Seconds=25) {
 $path=Join-Path $CaseRoot ($Name+'.json')
 $timer=[Diagnostics.Stopwatch]::StartNew()
 do {
   if((Test-Path -LiteralPath (Join-Path $CaseRoot 'case-failed.json')) -or @(Get-ChildItem -LiteralPath $CaseRoot -File -Filter 'operation-failed-*.json').Count -ne 0){throw 'Actual typed app fixture reported failure'}
   if($script:p.HasExited){throw "QA process exited before $Name ($($script:p.ExitCode))"}
   if(Test-Path -LiteralPath $path -PathType Leaf){
     return ([Text.UTF8Encoding]::new($false,$true).GetString((Read-BoundedRaw $path 65536))|ConvertFrom-Json -DateKind String -ErrorAction Stop)
   }
   Start-Sleep -Milliseconds 40
 }while($timer.Elapsed.TotalSeconds -lt $Seconds)
 throw "Actual app readiness deadline $Name"
}

function Frame-Coordinates($f){
 $r=$f.Bounds;$m=$f.Monitor;$w=$f.Work
 [ordered]@{owner=[long]$f.Owner;dpi=[long]$f.Dpi;left=$r.Left;top=$r.Top;right=$r.Right;bottom=$r.Bottom;
  monitorLeft=$m.Left;monitorTop=$m.Top;monitorRight=$m.Right;monitorBottom=$m.Bottom;
  workLeft=$w.Left;workTop=$w.Top;workRight=$w.Right;workBottom=$w.Bottom}
}
function Frame-Equal($a,$b){return ((Frame-Coordinates $a|ConvertTo-Json -Compress) -ceq (Frame-Coordinates $b|ConvertTo-Json -Compress))}
function Initialize-OwnedViewport {
 $timer=[Diagnostics.Stopwatch]::StartNew();$h=[IntPtr]::Zero
 while($timer.Elapsed.TotalSeconds -lt 15){
  $script:p.Refresh();if($script:p.HasExited){throw 'Owned fixture exited before viewport'}
  $h=$script:p.MainWindowHandle
  if($h -ne [IntPtr]::Zero){break}
  Start-Sleep -Milliseconds 100
 }
 Assert-OwnedSafety ($h -ne [IntPtr]::Zero) 'No actual owned app window for viewport'
 $script:w=$AE::FromHandle($h);Require-Owned $script:w
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  [BatchAWindowCapture]::FitOwnedWindow($h,[uint32]$script:p.Id)
  $settle=[Diagnostics.Stopwatch]::StartNew();$previous=$null;$stable=0;$frame=$null
  do {
   Start-Sleep -Milliseconds 80
   $frame=[BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id)
   if($null -ne $previous -and (Frame-Equal $previous $frame)){$stable++}else{$stable=0}
   $previous=$frame
  }while($stable -lt 2 -and $settle.Elapsed.TotalSeconds -lt 3)
  Assert-QA ($stable -ge 2) 'Actual owned full viewport did not settle'
  $script:heldInitialViewport=[ordered]@{ownedHwnd=[long]$h;frame=Frame-Coordinates $frame;stableReads=$stable+1}
  Write-NewUtf8 (Join-Path $EvidenceRoot 'viewport-initial.json') ($script:heldInitialViewport|ConvertTo-Json -Depth 6)
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
 Write-NewUtf8 (Join-Path $CaseRoot 'viewport-ready.ack') 'viewport-ready'
}
function Save-OwnedFullFrame([string]$Label,[IntPtr]$Hwnd){
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try {
  [BatchAWindowCapture]::SetForegroundWindow($Hwnd)|Out-Null
  Start-Sleep -Milliseconds 120
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $Hwnd) 'Owned QA HWND not foreground'
  $f=[BatchAWindowCapture]::ReadOwnedFullFrame($Hwnd,[uint32]$script:p.Id)
  $r=$f.Bounds;$width=$r.Right-$r.Left;$height=$r.Bottom-$r.Top
  $bmp=[System.Drawing.Bitmap]::new($width,$height);$g=[System.Drawing.Graphics]::FromImage($bmp)
  try {
   $g.CopyFromScreen($r.Left,$r.Top,0,0,$bmp.Size)
   Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $Hwnd) 'Owned HWND foreground changed during capture'
   $after=[BatchAWindowCapture]::ReadOwnedFullFrame($Hwnd,[uint32]$script:p.Id)
   Assert-QA (Frame-Equal $f $after) 'Owned physical frame changed during capture'
   $png=Canonical-RunnerPath (Join-Path $EvidenceRoot ($Label+'.png'))
   Assert-QA (-not(Test-Path -LiteralPath $png)) 'Preexisting screenshot'
   $bmp.Save($png,[System.Drawing.Imaging.ImageFormat]::Png)
   return [ordered]@{ownedHwnd=[long]$Hwnd;width=$width;height=$height;frame=Frame-Coordinates $f;sha256=(Get-FileHash -LiteralPath $png -Algorithm SHA256).Hash.ToLowerInvariant()}
  }finally{$g.Dispose();$bmp.Dispose()}
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
}

function Peer-Proof($el){
 Require-Owned $el
 $r=$el.Current.BoundingRectangle
 return [ordered]@{id=$el.Current.AutomationId;name=$el.Current.Name;pid=$el.Current.ProcessId;
  type=$el.Current.ControlType.ProgrammaticName;enabled=$el.Current.IsEnabled;offscreen=$el.Current.IsOffscreen;runtimeId=($el.GetRuntimeId() -join ':');
  left=$r.Left;top=$r.Top;width=$r.Width;height=$r.Height}
}
function Ensure-PeerVisible($el,$scroll){
 Require-Owned $el;Require-Owned $scroll
 $patt=$null
 if($el.Current.IsOffscreen -and $el.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$patt)){
  ([System.Windows.Automation.ScrollItemPattern]$patt).ScrollIntoView()
 }
 $deadline=[Diagnostics.Stopwatch]::StartNew()
 while($el.Current.IsOffscreen -and $deadline.Elapsed.TotalSeconds -lt 2){
  $patt=$null
  if(-not $scroll.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$patt)){break}
  $axis=[System.Windows.Automation.ScrollPattern]$patt
  if(-not $axis.Current.VerticallyScrollable){break}
  $prior=$axis.Current.VerticalScrollPercent
  if($prior -ge 100){break}
  $axis.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,[System.Windows.Automation.ScrollAmount]::SmallIncrement)
  Start-Sleep -Milliseconds 75
 }
 Require-Owned $el
 Assert-QA (-not $el.Current.IsOffscreen) "actual peer remains hidden $($el.Current.AutomationId)"
}

function Local([string]$English,[string]$Chinese){if($Locale -eq 'en'){return $English};return $Chinese}
function Own-Window(){
 $script:p.Refresh();$h=$script:p.MainWindowHandle
 Assert-OwnedSafety ($h -ne 0) 'actual typed app HWND absent'
 $script:w=$AE::FromHandle($h);Require-Owned $script:w
 return $h
}
function Find-OwnedUniqueId([string]$Id,[int]$Seconds=6){
 $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,$Id)
 $root=$AE::RootElement
 $ownerCond=[System.Windows.Automation.PropertyCondition]::new($AE::ProcessIdProperty,$script:p.Id)
 $clock=[Diagnostics.Stopwatch]::StartNew()
 do{
  $found=@{};$scopes=@($script:w)+@($root.FindAll([System.Windows.Automation.TreeScope]::Children,$ownerCond))
  foreach($scope in $scopes){
   Require-Owned $scope
   foreach($e in $scope.FindAll($Depth,$cond)){
    if($e.Current.ProcessId -ne $script:p.Id){continue}
    $idKey=($e.GetRuntimeId() -join ':')
    if([string]::IsNullOrWhiteSpace($idKey)){throw 'UIA runtime identity missing'}
    $found[$idKey]=$e
   }
  }
  if($found.Count -eq 1){$el=@($found.Values)[0];Require-Owned $el;return $el}
  if($found.Count -gt 1){throw "Ambiguous owned UIA identity $Id"}
  Start-Sleep -Milliseconds 45
 }while($clock.Elapsed.TotalSeconds -lt $Seconds)
 throw "Missing exact owned popup/control $Id"
}
function Invoke-Owned($el,[string]$Name,$Type){
 Require-Owned $el
 Assert-QA ($el.Current.Name -ceq $Name -and $el.Current.ControlType -eq $Type -and $el.Current.IsEnabled -and -not $el.Current.IsOffscreen) 'unexpected actual invoke peer'
 $patt=$null
 Assert-QA ($el.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern,[ref]$patt)) 'actual InvokePattern absent'
 ([System.Windows.Automation.InvokePattern]$patt).Invoke()
}
function Select-Profile([string]$Tag){
 $row=Find-Id ('TypedQa-'+$Tag)
 Require-Owned $row
 Assert-QA ($row.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem -and -not $row.Current.IsOffscreen -and $row.Current.IsEnabled) 'actual selected row unavailable'
 $patt=$null
 Assert-QA ($row.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$patt)) 'row selection pattern absent'
 $select=[System.Windows.Automation.SelectionItemPattern]$patt
 $select.Select()
 Assert-QA $select.Current.IsSelected 'actual profile selection failed'
 $list=Find-Id TypedQaList
 $container=$select.Current.SelectionContainer;Require-Owned $container
 Assert-QA (($container.GetRuntimeId() -join ':') -ceq ($list.GetRuntimeId() -join ':')) 'selection belongs to different list'
}
function Refresh-Selected([string]$Tag){
 Select-Profile $Tag
 $tools=Find-Id TypedQaTools
 # Tools has existing localized name. The exact app automation ID and real
 # Button InvokePattern, not invented shortcut, anchor menu ownership.
 Invoke-Owned $tools (Local 'Subscription tools' '订阅工具') ([System.Windows.Automation.ControlType]::Button)
 $item=Find-OwnedUniqueId TypedQaRefreshSelected
 Invoke-Owned $item (Local 'Refresh' '更新所选') ([System.Windows.Automation.ControlType]::MenuItem)
}
function Refresh-All(){
 $all=Find-Id TypedQaRefreshAll
 Invoke-Owned $all (Local 'Refresh all remote subscriptions' '刷新所有远程订阅') ([System.Windows.Automation.ControlType]::Button)
}
function Expected-ReviewContent {
 # Exact actual production ProfileReviewDiff output for fixed synthetic QA Good.
 # Whole normalized text is still compared; never accept a clipped/partial body.
 return (Local (@('QA Good','2 → 3','Added nodes: 1','+ extra-node','Removed nodes: 0','','App rules referencing removed nodes: 0','Retained nodes with changed configuration or display information: 0','','App rules using these retained nodes: 0','Up to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.','') -join ([char]10)) (@('QA Good','2 → 3','新增节点: 1','+ extra-node','移除节点: 0','','引用已移除节点的应用规则: 0','保留节点配置或显示信息有变化: 0','','引用这些保留节点的应用规则: 0','仅列出前 40 个变化名称。确认后保存，当前连接仍使用旧配置，重新连接后生效。','') -join ([char]10)))
}
function Canonical-ReviewText([string]$Text){return $Text.Replace("`r`n","`n")}
function Select-ReviewContentProof($Candidates,[long]$Owner,[string]$Expected){
 $rows=@($Candidates)
 Assert-QA ($rows.Count -gt 0 -and $rows.Count -le 128) 'actual review content candidate roster'
 $seen=@();$eligible=@()
 foreach($row in $rows){
  Assert-QA (($row.pid -is [int] -or $row.pid -is [long]) -and $row.pid -eq $Owner -and
   $row.runtimeId -is [string] -and $row.runtimeId -ne '' -and $row.runtimeId -cnotin $seen -and
   $row.type -is [string] -and $row.enabled -is [bool] -and $row.offscreen -is [bool] -and
   $row.name -is [string] -and (Canonical-ReviewText $row.name) -ceq $Expected) 'actual exact owned complete review content candidate'
  $seen+=@($row.runtimeId)
  # Every visible semantic Text peer participates in uniqueness, even if
  # disabled. Only AFTER exact uniqueness require the sole peer enabled.
  if($row.type -ceq 'ControlType.Text' -and -not $row.offscreen){$eligible+=@($row)}
 }
 Assert-QA ($eligible.Count -eq 1) 'actual unique visible semantic Text review content absent/ambiguous'
 Assert-QA $eligible[0].enabled 'actual sole visible semantic Text review content disabled'
 return $eligible[0]
}
function Read-LiveTypedTrace([int]$Ms){
 # Single app writer allows read; live reader must also share write.
 # All atomic, private, and final raw reads retain their existing semantics.
 $safe=Canonical-RunnerPath (Join-Path $CaseRoot 'typed-refresh-native-trace.jsonl')
 if(-not(Within $safe $CaseRoot) -or -not(Test-Path -LiteralPath $safe -PathType Leaf)){throw 'Missing live synthetic trace'}
 $clock=[Diagnostics.Stopwatch]::StartNew()
 do{
  $info=Get-Item -LiteralPath $safe -Force
  if(($info.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or $info.Length -gt 2MB){throw 'Unsafe live synthetic trace'}
  $stream=[IO.File]::Open($safe,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::ReadWrite)
  try{
   $n=$stream.Length
   if($n -lt 1 -or $n -gt 2MB){throw 'Invalid live trace length'}
   [byte[]]$raw=[byte[]]::new([int]$n);$stream.ReadExactly($raw,0,$raw.Length)
   $after=$stream.Length
   if($after -lt $n -or $after -gt 2MB){throw 'Live trace shrank or exceeded bound'}
  }finally{$stream.Dispose()}
  if($after -eq $n -and $raw[-1] -eq 10){
   $text=[Text.UTF8Encoding]::new($false,$true).GetString($raw)
   $events=@(foreach($line in ($text.Substring(0,$text.Length-1) -split "`n")){
    if([string]::IsNullOrWhiteSpace($line)){throw 'Empty live JSONL record'}
    $doc=[System.Text.Json.JsonDocument]::Parse($line)
    try{if($doc.RootElement.ValueKind -ne [System.Text.Json.JsonValueKind]::Object){throw 'Invalid live JSONL object'}}finally{$doc.Dispose()}
    $row=$line|ConvertFrom-Json -NoEnumerate -ErrorAction Stop
    if($row -isnot [pscustomobject]){throw 'Invalid live JSONL object'}
    $row
   })
   return [ordered]@{raw=$raw;events=$events}
  }
  if($clock.ElapsedMilliseconds -ge $Ms){throw 'Bounded live trace changed or incomplete'}
  Start-Sleep -Milliseconds ([Math]::Min(35,[Math]::Max(1,$Ms-[int]$clock.ElapsedMilliseconds)))
 }while($true)
}
function Review-PhaseProof([int]$Operation){
 # Exact complete live prefix; final raw independently binds its hash.
 $live=Read-LiveTypedTrace 600
 $raw=$live.raw;$events=$live.events
 $last=$events[-1]
 Assert-QA ($events.Count -gt 0 -and $last.kind -ceq 'review-phase' -and
  ($last.operation -is [int] -or $last.operation -is [long]) -and $last.operation -eq $Operation -and
  ($last.tick -is [int] -or $last.tick -is [long]) -and $last.tick -gt 0 -and
  $last.value.name -ceq 'QA Good' -and ($last.value.before -is [int] -or $last.value.before -is [long]) -and ($last.value.after -is [int] -or $last.value.after -is [long]) -and $last.value.before -eq 2 -and $last.value.after -eq 3 -and
  @($events|Where-Object {$_.operation -eq $Operation -and $_.kind -ceq 'review-phase'}).Count -eq 1 -and
  @($events|Where-Object {$_.operation -eq $Operation -and $_.kind -ceq 'actual-review-decision'}).Count -eq 0) 'actual current operation pending review identity'
 return [ordered]@{operation=$Operation;prefixBytes=$raw.LongLength;prefixSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant();phase=$last}
}
function Review-Snapshot([bool]$Confirm){
 $dlg=Find-OwnedUniqueId TypedQaActualReviewDialog;Require-Owned $dlg
 $dialogProof=Peer-Proof $dlg
 Assert-QA ($dialogProof.id -ceq 'TypedQaActualReviewDialog' -and $dialogProof.type -ceq 'ControlType.Window' -and $dialogProof.enabled -and -not $dialogProof.offscreen) 'actual owned visible review dialog'
 $title=Local 'Review subscription update' '订阅更新预览'
 $titleCond=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$title)
 $titlePeers=@(foreach($e in $dlg.FindAll($Depth,$titleCond)){
  if($e.Current.Name -ceq $title){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen){Peer-Proof $e}}
 })
 Assert-QA ($dialogProof.name -ceq $title -or $titlePeers.Count -eq 1) 'actual visible review title absent/ambiguous'
 $titleProof=[ordered]@{expected=$title;dialogName=$dialogProof.name;visibleTitlePeers=$titlePeers}
 $want=if($Confirm){Local 'Confirm replacement' '确认替换'}else{Local 'Cancel' '取消'}
 $nameCond=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$want)
 $typeCond=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::Button)
 $and=[System.Windows.Automation.AndCondition]::new($nameCond,$typeCond)
 $choices=@(foreach($e in $dlg.FindAll($Depth,$and)){if($e.Current.ProcessId -eq $script:p.Id -and $e.Current.IsEnabled -and -not $e.Current.IsOffscreen){$e}})
 Assert-QA ($choices.Count -eq 1) 'actual dialog decision button ambiguous/missing'
 $expected=Expected-ReviewContent
 $descendants=@(foreach($descendant in $dlg.FindAll($Depth,$allCondition)){$descendant})
 Assert-QA ($descendants.Count -le 128) 'actual bounded dialog descendant roster'
 $candidates=@(foreach($e in $descendants){
  if((Canonical-ReviewText $e.Current.Name) -ceq $expected){Require-Owned $e;Peer-Proof $e}
 })
 # Record both Pane and Text provider aliases rather than choose first.
 $script:activeReviewCandidates=$candidates
 $content=Select-ReviewContentProof $candidates $script:p.Id $expected
 $choice=Peer-Proof $choices[0]
 Assert-QA (@($dialogProof.runtimeId,$choice.runtimeId,$content.runtimeId|Sort-Object -Unique).Count -eq 3) 'actual distinct review dialog decision and Text peer'
 return [ordered]@{peers=@($dialogProof,$choice,$content);candidates=$candidates;titleProof=$titleProof;decision=$choices[0]}
}
function Review-Decision([bool]$Confirm){
 $op=$lastOperation+1;$script:activeReviewOperation=$op
 $first=Review-Snapshot $Confirm
 $phase=Review-PhaseProof $op
 $label="review-"+$op;$h=Own-Window
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{$before=[BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id)}finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
 $frame=Frame-Coordinates $before
 foreach($peer in @($first.peers)+@($first.titleProof.visibleTitlePeers)){Require-VisibleShotPeer $peer $frame}
 $shot=Save-OwnedFullFrame $label $h
 Assert-QA (($frame|ConvertTo-Json -Compress) -ceq ($shot.frame|ConvertTo-Json -Compress)) 'actual review screenshot frame changed'
 $after=Review-Snapshot $Confirm;$afterPhase=Review-PhaseProof $op
 Assert-QA (($first.peers|ConvertTo-Json -Depth 12 -Compress) -ceq ($after.peers|ConvertTo-Json -Depth 12 -Compress) -and
  ($phase|ConvertTo-Json -Depth 12 -Compress) -ceq ($afterPhase|ConvertTo-Json -Depth 12 -Compress) -and
  ($first.titleProof|ConvertTo-Json -Depth 12 -Compress) -ceq ($after.titleProof|ConvertTo-Json -Depth 12 -Compress)) 'actual same review operation/semantic peers changed across screenshot'
 foreach($peer in @($after.peers)+@($after.titleProof.visibleTitlePeers)){Require-VisibleShotPeer $peer $shot.frame}
 Write-NewUtf8 (Join-Path $EvidenceRoot ($label+'.uia.json')) ([ordered]@{label=$label;peers=$first.peers;ownedHwnd=$shot.ownedHwnd;width=$shot.width;height=$shot.height;frame=$shot.frame;sha256=$shot.sha256;
  reviewProof=[ordered]@{operation=$op;phase=$phase;afterPhase=$afterPhase;candidates=$first.candidates;afterCandidates=$after.candidates;afterPeers=$after.peers;titleProof=$first.titleProof;afterTitleProof=$after.titleProof}}|ConvertTo-Json -Depth 16)
 $want=if($Confirm){Local 'Confirm replacement' '确认替换'}else{Local 'Cancel' '取消'}
 Invoke-Owned $after.decision $want ([System.Windows.Automation.ControlType]::Button)
 $script:activeReviewCandidates=@();$script:activeReviewOperation=0
}

function Require-VisibleShotPeer($Peer,$Frame){
 Assert-QA ($null -ne $Peer -and $Peer.pid -eq $script:p.Id -and $Peer.offscreen -is [bool] -and -not $Peer.offscreen -and
   $Peer.runtimeId) 'Actual typed screenshot peer ownership/visibility'
 foreach($key in @('left','top','width','height')){
  $v=$Peer.$key
  Assert-QA (($v -is [double] -or $v -is [single] -or $v -is [int] -or $v -is [long]) -and
    [double]::IsFinite([double]$v) -and [Math]::Abs([double]$v) -le 10000000) 'Actual typed screenshot peer finite numeric rectangle'
 }
 Assert-QA ($Peer.width -gt 0 -and $Peer.height -gt 0 -and $Peer.left -ge $Frame.left -and $Peer.top -ge $Frame.top -and
   $Peer.left+$Peer.width -le $Frame.right -and $Peer.top+$Peer.height -le $Frame.bottom) 'Actual typed screenshot peer outside full physical frame'
}
function Require-SameShotAnchor($Peer,$Actual){
 foreach($key in @('left','top','width','height')){
  Assert-QA ($Peer.$key -eq $Actual.$key) 'Actual stable typed screenshot anchor rectangle changed'
 }
}
function Read-ObserverToast($Clock){
 $h=Own-Window;$prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  $frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))
  Assert-QA ([long]$h -eq $script:heldInitialViewport.ownedHwnd -and ($frame|ConvertTo-Json -Compress) -ceq ($script:heldInitialViewport.frame|ConvertTo-Json -Compress)) 'actual observer toast owner/full frame changed'
  $mcond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'TypedQaMessage')
  $bcond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'MessageClose')
  $messages=@(foreach($el in $script:w.FindAll($Depth,$mcond)){Require-Owned $el;Peer-Proof $el})
  $buttons=@($script:w.FindAll($Depth,$bcond));$buttonPeers=@(foreach($el in $buttons){Require-Owned $el;Peer-Proof $el})
  Assert-QA ($messages.Count -le 1 -and $buttons.Count -le 1) 'ambiguous actual observer toast controls'
  foreach($peer in @($messages)+@($buttonPeers)){
   Assert-QA ($peer.name -is [string] -and $peer.runtimeId -is [string] -and $peer.runtimeId -and $peer.pid -eq $script:p.Id -and
    $peer.enabled -is [bool] -and $peer.offscreen -is [bool] -and
    (($peer.id -ceq 'TypedQaMessage' -and $peer.type -ceq 'ControlType.Text') -or ($peer.id -ceq 'MessageClose' -and $peer.type -ceq 'ControlType.Button'))) 'malformed actual toast control identity'
  }
  Assert-QA ($messages.Count -ne 1 -or $buttonPeers.Count -ne 1 -or
   $messages[0].runtimeId -cne $buttonPeers[0].runtimeId) 'actual observer toast Text and Dismiss runtime identities aliased'
  $raw=[ordered]@{elapsedMilliseconds=$Clock.Elapsed.TotalMilliseconds;ownedHwnd=[long]$h;frame=$frame;messages=$messages;dismiss=$buttonPeers}
  return [ordered]@{raw=$raw;element=if($buttons.Count -eq 1){$buttons[0]}else{$null}}
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
}
function Observer-ToastClear($Row){
 # Product hides MessageBar by opacity/hit testing, not by collapsing its
 # UIA children. An empty or absent exact MessageText is expected; the
 # button may remain in the accessibility tree. Full optical still required.
 return ($Row.messages.Count -le 1 -and @($Row.messages|Where-Object {-not [string]::IsNullOrEmpty($_.name)}).Count -eq 0)
}
function Dismiss-ObserverToast($Operation){
 Assert-QA ($Mode -ceq 'observer' -and $script:lastOperation -eq 1 -and $Operation.operation -eq 1 -and $Operation.view.requiresReopen -eq $true -and $Operation.view.usable -eq $false) 'observer hold and operation1 required before toast dismissal'
 $path=Canonical-RunnerPath (Join-Path $EvidenceRoot 'operation-1.uia.json')
 $file=Get-Item -LiteralPath $path -Force;Assert-QA (-not $file.PSIsContainer -and $file.Length -gt 0 -and $file.Length -le 65536) 'bounded actual operation1 shot proof'
 $shot=[IO.File]::ReadAllText($path,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -AsHashtable
 Assert-QA ($shot.label -ceq 'operation-1' -and $shot.peers.Count -eq 1 -and $shot.peers[0].id -ceq 'TypedQaMessage' -and $shot.peers[0].name -ceq $Operation.view.message) 'actual operation1 observer toast shot required'
 $clock=[Diagnostics.Stopwatch]::StartNew()
 $first=Read-ObserverToast $clock;$action='AlreadyClear'
 if(-not(Observer-ToastClear $first.raw)){
  Assert-QA ($first.raw.messages.Count -eq 1 -and (Same-HeldIdentity $first.raw.messages[0] $shot.peers[0]) -and $first.raw.messages[0].name -ceq $Operation.view.message) 'actual pending toast differs from recorded observer operation1'
  $action='WaitClear'
  if($first.raw.dismiss.Count -eq 1){
   $button=$first.raw.dismiss[0];$name=Local 'Dismiss' '关闭提示'
   if($button.id -ceq 'MessageClose' -and $button.name -ceq $name -and $button.type -ceq 'ControlType.Button' -and $button.enabled -and -not $button.offscreen -and (Actual-HeldRect $button) -and
    $button.left -ge $first.raw.frame.left -and $button.top -ge $first.raw.frame.top -and
    $button.left+$button.width -le $first.raw.frame.right -and $button.top+$button.height -le $first.raw.frame.bottom){
    Require-VisibleShotPeer $button $first.raw.frame
    Invoke-Owned $first.element $name ([System.Windows.Automation.ControlType]::Button)
    $action='InvokeDismiss'
   }
  }
 }
 $last=$first.raw
 if($action -cne 'AlreadyClear'){
  do{
   Start-Sleep -Milliseconds 80
   $last=(Read-ObserverToast $clock).raw
   if(Observer-ToastClear $last){break}
  }while($clock.Elapsed.TotalMilliseconds -lt 2000)
 }
 # Preserve observed state before fail closed, including the actual UIA
 # action and distinct post-action raw; no programmatic product dismissal.
 $proof=[ordered]@{operation=1;operationShotSha256=(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant();action=$action;before=$first.raw;after=$last}
 Write-NewUtf8 (Join-Path $EvidenceRoot 'observer-toast-dismiss.json') ($proof|ConvertTo-Json -Depth 10)
 Assert-QA ((Observer-ToastClear $last) -and $last.elapsedMilliseconds -ge $first.raw.elapsedMilliseconds -and $last.elapsedMilliseconds -le 2100) 'actual observer toast still present or bounded dismissal did not complete'
}
function Save-Shot([string]$Label,$Peers){
 $h=Own-Window;$script:activeHeldShot=$null
 if($Peers.Count -eq 1 -and $Peers[0].id -and $Peers[0].visibleAtProbe -eq $true){
  $script:activeHeldShot=[ordered]@{label=$Label;expected=$Peers[0];pre=$null;post=$null;preRow=$null;postRow=$null;frameBefore=$null;frameAfter=$null}
  $proof=$Peers[0].viewportProof
  Assert-QA ($null -ne $proof -and $null -ne $proof.probeRow -and $null -ne $script:activeHeldClock) 'Actual screenshot settled owner proof absent'
  $script:activeHeldProbe=$proof
  $anchor=Find-OwnedUniqueId $Peers[0].id 2
  Require-Owned $anchor
  $fresh=Read-HeldView $anchor $Peers[0].id $proof.allowPageScroll $script:activeHeldClock 'shotPreRaw'
  $script:activeHeldShot.preRow=$fresh.row;$script:activeHeldShot.pre=$fresh.row.peer
  Require-FreshHeldRow $proof.rows[$proof.finalIndex] $fresh.row $proof.probeRow
  Assert-QA ($fresh.row.ownedHwnd -eq [long]$h) 'Actual screenshot HWND changed'
  Require-SameShotAnchor $Peers[0] $fresh.row.peer
 }
 # Every expected receipt peer is an actual visible owned peer, not merely a
 # nonempty rectangle. Bind its absolute extents to the same physical frame
 # immediately before and after the unchanged foreground screenshot.
 Assert-QA ($Peers.Count -gt 0) 'Actual typed screenshot anchor missing'
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{$before=[BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id)}finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
 $frameBefore=Frame-Coordinates $before
 if($null -ne $script:activeHeldShot){
  $script:activeHeldShot.frameBefore=$frameBefore
  Assert-QA (($frameBefore|ConvertTo-Json -Compress) -ceq ($script:activeHeldShot.preRow.frame|ConvertTo-Json -Compress)) 'Actual held screenshot pre-frame changed'
 }
 foreach($peer in $Peers){Require-VisibleShotPeer $peer $frameBefore}
 $checkToast=$Label.StartsWith('hold-',[StringComparison]::Ordinal) -and $Mode -ceq 'observer'
 $toastBefore=$null;$toastAfter=$null;$toastClock=$null
 if($checkToast){
  $toastClock=[Diagnostics.Stopwatch]::StartNew();$toastBefore=(Read-ObserverToast $toastClock).raw
  $script:activeHeldShot['toastBefore']=$toastBefore
  Assert-QA ((Observer-ToastClear $toastBefore) -and $toastBefore.ownedHwnd -eq [long]$h -and ($toastBefore.frame|ConvertTo-Json -Compress) -ceq ($frameBefore|ConvertTo-Json -Compress)) 'actual observer toast obscures held screenshot before capture'
 }
 $shot=Save-OwnedFullFrame $Label $h
 if($null -ne $script:activeHeldShot){$script:activeHeldShot.frameAfter=$shot.frame}
 Assert-QA (($frameBefore|ConvertTo-Json -Compress) -ceq ($shot.frame|ConvertTo-Json -Compress)) 'Typed screenshot frame changed since peer proof'
 foreach($peer in $Peers){Require-VisibleShotPeer $peer $shot.frame}
 if($Peers.Count -eq 1 -and $Peers[0].id -and $Peers[0].visibleAtProbe -eq $true){
  $anchor=Find-OwnedUniqueId $Peers[0].id 2
  Require-Owned $anchor
  $fresh=Read-HeldView $anchor $Peers[0].id $proof.allowPageScroll $script:activeHeldClock 'shotPostRaw'
  $script:activeHeldShot.postRow=$fresh.row;$script:activeHeldShot.post=$fresh.row.peer
  Require-FreshHeldRow $proof.rows[$proof.finalIndex] $fresh.row $script:activeHeldShot.preRow
  Assert-QA ($fresh.row.ownedHwnd -eq [long]$shot.ownedHwnd -and ($fresh.row.frame|ConvertTo-Json -Compress) -ceq ($shot.frame|ConvertTo-Json -Compress)) 'Actual held screenshot post-frame/HWND changed'
  Require-SameShotAnchor $Peers[0] $fresh.row.peer
  Require-VisibleShotPeer $fresh.row.peer $shot.frame
 }
 if($checkToast){
  $toastAfter=(Read-ObserverToast $toastClock).raw;$script:activeHeldShot['toastAfter']=$toastAfter
  Assert-QA ((Observer-ToastClear $toastAfter) -and $toastAfter.ownedHwnd -eq [long]$h -and ($toastAfter.frame|ConvertTo-Json -Compress) -ceq ($shot.frame|ConvertTo-Json -Compress) -and
    $toastAfter.elapsedMilliseconds -ge $toastBefore.elapsedMilliseconds -and $toastAfter.elapsedMilliseconds -le 3000) 'actual observer toast obscures held screenshot after capture'
 }
 $receipt=[ordered]@{label=$Label;peers=$Peers;ownedHwnd=$shot.ownedHwnd;width=$shot.width;height=$shot.height;frame=$shot.frame;sha256=$shot.sha256}
 if($null -ne $script:activeHeldShot){$receipt['holdAnchorProof']=$script:activeHeldShot}
 Write-NewUtf8 (Join-Path $EvidenceRoot ($Label+'.uia.json')) ($receipt|ConvertTo-Json -Depth 18)
}
function Preserve-TypedRed {
 if($Mode -ceq 'share-lifecycle' -or $privateFeature){return} # no live invite screenshot or UIA dump even on failure
 if($null -eq $script:p -or $script:p.HasExited -or $script:unsafeCase){return}
 try{
  $h=Own-Window;$shot=$null;$captureError=$null
  $peers=@(foreach($e in $script:w.FindAll($Depth,$allCondition)|Select-Object -First 160){
   if($e.Current.ProcessId -eq $script:p.Id){Peer-Proof $e}
  })
  try{$shot=Save-OwnedFullFrame 'red-case' $h}catch{$captureError=Failure-Info 'red-viewport' $_}
  Write-NewUtf8 (Join-Path $EvidenceRoot 'red-case.uia.json') ([ordered]@{failure=$primaryFailure;peers=$peers;reviewOperation=$script:activeReviewOperation;reviewCandidates=$script:activeReviewCandidates;heldViewport=$script:activeHeldProbe;heldShot=$script:activeHeldShot;shot=$shot;captureError=$captureError}|ConvertTo-Json -Depth 20)
 }catch{Write-Warning 'Owned red GUI diagnostic unavailable; acceptance remains red'}
}

function Require-Hashes($Proof){
 $hashes=$Proof.durable.hashes
 Assert-QA ($null -ne $hashes -and @($hashes.PSObject.Properties.Name).Count -eq 3) 'exact three synthetic ciphertext keys'
 foreach($name in @('subscriptions.bin','app-routes.bin','preferences.bin')){Assert-QA ($hashes.$name -is [string] -and $hashes.$name -cmatch '^[0-9a-f]{64}$') 'synthetic SHA missing/invalid'}
}
function Require-Layout($Proof){
 $v=$Proof.view
 Assert-QA ($v.locale -ceq $Locale -and $v.layout -ceq $Layout -and $v.theme -ceq $Theme -and $v.clientWidthDip -gt 0 -and $v.clientHeightDip -gt 0 -and $v.compactThresholdDip -eq 720 -and
   (($v.clientWidthDip -lt $v.compactThresholdDip) -eq ($Layout -eq 'compact'))) 'actual native typed locale/layout/theme'
}
function Check-HashSame($Before,$After,[string]$Name){
 Require-Hashes $Before;Require-Hashes $After
 Assert-QA ($Before.durable.hashes.$Name -ceq $After.durable.hashes.$Name) "synthetic $Name unexpectedly changed"
}
function Check-HashChanged($Before,$After,[string]$Name){
 Require-Hashes $Before;Require-Hashes $After
 Assert-QA ($Before.durable.hashes.$Name -cne $After.durable.hashes.$Name) "synthetic $Name did not change"
}
function Current-Row($Proof,[string]$Name){
 $list=@($Proof.view.rows|Where-Object {$_.Name -ceq $Name})
 # app JsonSerializer default preserves r.Name casing; ConvertFrom-Json property
 # lookup is case insensitive. Require exactly one, never choose first ambiguous.
 Assert-QA ($list.Count -eq 1) 'exact current synthetic row missing/ambiguous'
 return $list[0]
}
function Durable-Row($Proof,[string]$Name){
 $list=@($Proof.durable.records|Where-Object {$_.Name -ceq $Name})
 Assert-QA ($list.Count -eq 1) 'exact durable synthetic row missing/ambiguous'
 return $list[0]
}
function Check-RowMeta($Proof,[string]$Name,[string]$Suffix){
 $row=Current-Row $Proof $Name
 Assert-QA ($row.meta.EndsWith(' · '+$Suffix,[StringComparison]::Ordinal)) 'actual model row UI label did not match outcome'
 $tag=switch($Name){'QA Bad'{'bad'};'QA Good'{'good'};'QA Local'{'local'};default{throw 'unknown row'}}
 $peer=Find-Id ('TypedQa-'+$tag)
 $matches=@(foreach($e in $peer.FindAll($Depth,$allCondition)){if($e.Current.ProcessId -eq $script:p.Id -and -not $e.Current.IsOffscreen -and $e.Current.Name.EndsWith(' · '+$Suffix,[StringComparison]::Ordinal)){$e}})
 Assert-QA ($matches.Count -eq 1) 'actual visible UIA row status peer missing/ambiguous'
 return Peer-Proof $matches[0]
}
function Read-Operation([int]$N,[string]$Expected,[int]$Requests){
 $result=Read-CaseJson ('operation-'+$N) 30
 Require-Hashes $result;Require-Layout $result
 Assert-QA ($result.operation -eq $N -and $result.mode -ceq $Mode -and $result.view.message -ceq $Expected -and
    $result.view.requests -eq $Requests -and $result.view.forbidden -eq 0 -and $result.view.traceFailures -eq 0 -and $result.view.busy -eq $false) 'actual typed operation outcome mismatch'
 $null=Own-Window
 $message=Find-Id TypedQaMessage
 $peer=Peer-Proof $message
 Assert-QA ($peer.name -ceq $Expected -and -not $peer.offscreen) 'actual visible UIA MessageText mismatch'
 Save-Shot ('operation-'+$N) @($peer)

 if(($Mode -ceq 'review-persistence' -and $N -ge 2) -or $Mode -cin @('stale','cancel','observer')){
  $row=Check-RowNoTerminal $result 'QA Good'
  Write-NewUtf8 (Join-Path $EvidenceRoot ("retired-row-"+$N+'.json')) ($row|ConvertTo-Json -Depth 8)
 }
 $script:lastOperation=$N
 return $result
}
function Summary([int]$Updated,[int]$Unchanged,[int]$Skipped,[int]$Failed){
 if($Locale -eq 'en'){return "Updated $Updated · Unchanged $Unchanged · Skipped $Skipped · Failed $Failed"}
 return "已更新 $Updated · 无变化 $Unchanged · 跳过 $Skipped · 失败 $Failed"
}
function Cancel-Message([int]$Saved){
 if($Locale -eq 'en'){return "Subscription refresh was cancelled. $Saved saves were confirmed; refreshes without a result were not counted as failures."}
 return "订阅刷新已取消。已确认保存 $Saved 份；未获得结果的刷新未记为失败。"
}

function Wait-ActualRequest([int]$Id){
 $held=Read-CaseJson ('held-request-'+$Id) 8
 Assert-QA ($held.id -eq $Id -and $held.operation -eq 1 -and $held.tag -ceq 'good' -and $held.callerPending -eq $true -and
  $held.startedTick -gt 0 -and $held.frequency -eq [Diagnostics.Stopwatch]::Frequency -and $held.deadlineMs -eq 15000) 'actual pending caller-owned request marker'
 return $held
}
function Check-RowNoTerminal($Proof,[string]$Name){
 $row=Current-Row $Proof $Name
 Assert-QA (($row.meta -split ' · ').Count -eq 2) 'unexpected stale/terminal UI label'
 $tag=switch($Name){'QA Bad'{'bad'};'QA Good'{'good'};'QA Local'{'local'};default{throw 'unknown row'}}
 $parent=Find-Id ('TypedQa-'+$tag)
 $matches=@(foreach($e in $parent.FindAll($Depth,$allCondition)){if($e.Current.ProcessId -eq $script:p.Id -and -not $e.Current.IsOffscreen -and $e.Current.Name -ceq $row.meta){$e}})
 Assert-QA ($matches.Count -eq 1) 'actual visible retired row status peer missing/ambiguous'
 return Peer-Proof $matches[0]
}
function Navigate-Owned([string]$Id){
 $nav=Find-Id $Id;Require-Owned $nav
 Assert-QA ($nav.Current.IsEnabled -and -not $nav.Current.IsOffscreen) 'actual nav unavailable'
 $sel=$null;Assert-QA ($nav.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'nav selection unavailable'
 ([System.Windows.Automation.SelectionItemPattern]$sel).Select()
 Assert-QA (([System.Windows.Automation.SelectionItemPattern]$sel).Current.IsSelected) 'actual nav selection not applied'
 Start-Sleep -Milliseconds 120
}

function Owned-HeldPeerProof($El){
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{return (Peer-Proof $El)}finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
}
function Actual-HeldNumber($v){
 return (($v -is [double] -or $v -is [single] -or $v -is [int] -or $v -is [long]) -and
  [double]::IsFinite([double]$v) -and [Math]::Abs([double]$v) -le 10000000)
}
function Actual-HeldRect($Peer){
 foreach($key in @('left','top','width','height')){if(-not(Actual-HeldNumber $Peer.$key)){return $false}}
 return ($Peer.width -gt 0 -and $Peer.height -gt 0)
}
function Same-HeldIdentity($a,$b){
 return ($a.id -ceq $b.id -and $a.name -ceq $b.name -and $a.type -ceq $b.type -and $a.pid -eq $b.pid -and
  $a.runtimeId -ceq $b.runtimeId -and $a.enabled -eq $b.enabled -and $a.runtimeId)
}
function Held-Coverage($Peer,$Frame,$Pane,[bool]$PageScroll){
 # ContentScroll XAML exact Padding bottom 28 DIP. Raw UIA pane may report
 # scroll extent beyond the visible window; conservative frame/pane bound
 # accounts for that padding (plus 2 physical px), not a claim this is the
 # actual XAML presenter clip. Full foreground optical screenshot is required.
 $left=[double]$Frame.left;$right=[double]$Frame.right;$top=[double]$Frame.top;$bottom=[double]$Frame.bottom
 if($PageScroll){
  Assert-QA ((Actual-HeldRect $Pane) -and $Pane.pid -eq $Frame.owner -and $Pane.id -ceq 'TypedQaScroll' -and $Pane.type -ceq 'ControlType.Pane' -and -not $Pane.offscreen) 'actual owned scroll pane bounds'
  $left=[Math]::Max($left,[double]$Pane.left);$right=[Math]::Min($right,[double]($Pane.left+$Pane.width))
  $top=[Math]::Max($top,[double]$Pane.top);$bottom=[Math]::Min($bottom-[Math]::Ceiling(28*[double]$Frame.dpi/96)-2,[double]($Pane.top+$Pane.height))
 }
 Assert-QA ($left -lt $right -and $top -lt $bottom) 'empty conservative typed physical window region'
 $direction='Fit'
 if(-not(Actual-HeldRect $Peer)){
  Assert-QA $Peer.offscreen 'actual visible peer rectangle invalid'
  $direction='Unrealized'
 }elseif($Peer.left -lt $left -or $Peer.left+$Peer.width -gt $right){$direction='Horizontal'}
 elseif($Peer.height -gt $bottom-$top){$direction='TooTall'}
 elseif($Peer.top -lt $top){$direction='Decrement'}
 elseif($Peer.top+$Peer.height -gt $bottom){$direction='Increment'}
 elseif($Peer.offscreen){$direction='Unrealized'}
 return [ordered]@{direction=$direction;left=$left;top=$top;right=$right;bottom=$bottom}
}
function Same-HeldRow($a,$b){
 # Exact numeric/identity/frame/scroll snapshot, not an enlarged tolerance.
 return (($a.peer|ConvertTo-Json -Compress) -ceq ($b.peer|ConvertTo-Json -Compress) -and
   ($a.frame|ConvertTo-Json -Compress) -ceq ($b.frame|ConvertTo-Json -Compress) -and
   ($a.pane|ConvertTo-Json -Compress) -ceq ($b.pane|ConvertTo-Json -Compress) -and
   $a.ownedHwnd -eq $b.ownedHwnd -and $a.descendantMatches -eq $b.descendantMatches -and
   $a.scrollable -eq $b.scrollable -and $a.percent -eq $b.percent -and
   ($a.coverage|ConvertTo-Json -Compress) -ceq ($b.coverage|ConvertTo-Json -Compress))
}
function Read-HeldView($El,[string]$Id,[bool]$AllowPageScroll,$Clock,[string]$RawKey='lastRawProbe'){
 $h=Own-Window
 if($Id -ne ''){$El=Find-OwnedUniqueId $Id 2}
 Require-Owned $El
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  $frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))
  $peer=Peer-Proof $El;$pane=$null;$axis=$null;$scrollable=$false;$percent=$null;$descendantMatches=$null
  $script:activeHeldProbe[$RawKey]=[ordered]@{ownedHwnd=[long]$h;peer=$peer;frame=$frame;pane=$pane;descendantMatches=$descendantMatches;scrollable=$scrollable;percent=$percent}
  Assert-QA ($null -ne $script:heldInitialViewport -and [long]$h -eq $script:heldInitialViewport.ownedHwnd -and
    ($frame|ConvertTo-Json -Compress) -ceq ($script:heldInitialViewport.frame|ConvertTo-Json -Compress)) 'actual held probe differs from initial owned HWND/full physical monitor viewport'
  if($AllowPageScroll){
   $scroll=Find-Id TypedQaScroll;Require-Owned $scroll
   $pane=Peer-Proof $scroll
   # The actual target belongs to the exact owned scroll subtree; do not
   # scroll a page for a different popup/control sharing an AutomationId.
   $desc=@(foreach($item in $scroll.FindAll($Depth,$allCondition)){
    if($item.Current.ProcessId -eq $script:p.Id -and ($item.GetRuntimeId() -join ':') -ceq $peer.runtimeId){$item}
   })
   $descendantMatches=$desc.Count
   $script:activeHeldProbe[$RawKey]=[ordered]@{ownedHwnd=[long]$h;peer=$peer;frame=$frame;pane=$pane;descendantMatches=$descendantMatches;scrollable=$scrollable;percent=$percent}
   Assert-QA ($descendantMatches -eq 1) 'actual target not uniquely within owned scroll subtree'
   $pattern=$null
   if($scroll.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$pattern)){
    $axis=[System.Windows.Automation.ScrollPattern]$pattern;$scrollable=$axis.Current.VerticallyScrollable
    $percent=[double]$axis.Current.VerticalScrollPercent
    Assert-QA ((Actual-HeldNumber $percent) -and $(if($scrollable){$percent -ge 0 -and $percent -le 100}else{$percent -eq -1})) 'actual owned scroll percentage'
   }
  }
  $script:activeHeldProbe[$RawKey]=[ordered]@{ownedHwnd=[long]$h;peer=$peer;frame=$frame;pane=$pane;descendantMatches=$descendantMatches;scrollable=$scrollable;percent=$percent}
  $coverage=Held-Coverage $peer $frame $pane $AllowPageScroll
  $row=[ordered]@{elapsedMilliseconds=$Clock.Elapsed.TotalMilliseconds;ownedHwnd=[long]$h;peer=$peer;frame=$frame;pane=$pane;descendantMatches=$descendantMatches;scrollable=$scrollable;percent=$percent;coverage=$coverage}
  return [ordered]@{element=$El;axis=$axis;row=$row}
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
}
function Held-LargeDirection($Row,[bool]$LargeDisabled){
 # Only a finite, fully vertically disjoint target on the same conservative
 # owned clip can justify a page-size action. A partial clip or unrealized
 # target keeps the previous small-step/reset policy. If a large move
 # overshoots to the opposite deficit, use only small corrections thereafter.
 if(-not $LargeDisabled -and (Actual-HeldRect $Row.peer)){
  if($Row.coverage.direction -ceq 'Increment' -and $Row.peer.top -ge $Row.coverage.bottom){return 'LargeIncrement'}
  if($Row.coverage.direction -ceq 'Decrement' -and $Row.peer.top+$Row.peer.height -le $Row.coverage.top){return 'LargeDecrement'}
 }
 return $Row.coverage.direction
}
function Held-MoveObserved($before,$after,[string]$Direction){
 if($null -eq $before){return $true}
 if($Direction -ceq 'ResetTop'){return ($after.percent -eq 0 -and $before.percent -gt 0)}
 $finite=(Actual-HeldRect $before.peer) -and (Actual-HeldRect $after.peer)
 if($Direction -ceq 'LargeIncrement'){return ($finite -and $after.percent -gt $before.percent -and $after.peer.top -lt $before.peer.top)}
 if($Direction -ceq 'LargeDecrement'){return ($finite -and $after.percent -lt $before.percent -and $after.peer.top -gt $before.peer.top)}
 if($Direction -ceq 'Increment'){return ($after.percent -gt $before.percent -and (-not $finite -or $after.peer.top -lt $before.peer.top))}
 if($Direction -ceq 'Decrement'){return ($after.percent -lt $before.percent -and (-not $finite -or $after.peer.top -gt $before.peer.top))}
 return $false
}
function Wait-HeldStable($El,[string]$Id,[bool]$AllowPageScroll,$Clock,$Proof,$Identity,$MoveBefore=$null,[string]$MoveDirection=''){
 $begin=$Proof.rows.Count;$stable=0;$stableStart=$begin;$last=$null;$result=$null
 $span=[Diagnostics.Stopwatch]::StartNew()
 do{
  $result=Read-HeldView $El $Id $AllowPageScroll $Clock
  $row=$result.row;$Proof.rows+=@($row)
  # Record observed raw before validating identity/geometry. It is available
  # for red even where a control changes while animation is in flight.
  Assert-QA (Same-HeldIdentity $Identity $row.peer) 'owned held peer semantic identity changed'
  if($null -ne $last -and (Same-HeldRow $last $row)){$stable++}else{$stable=1;$stableStart=$Proof.rows.Count-1}
  $last=$row
  if($stable -ge 4 -and $row.elapsedMilliseconds-$Proof.rows[$stableStart].elapsedMilliseconds -ge 150 -and
    (Held-MoveObserved $MoveBefore $row $MoveDirection)){break}
  Start-Sleep -Milliseconds 80
 }while($span.Elapsed.TotalSeconds -lt 2 -and $Clock.Elapsed.TotalSeconds -lt 8 -and $Proof.rows.Count -lt 128)
 $end=$Proof.rows.Count-1
 $Proof.groups+=@([ordered]@{start=$begin;end=$end;stableStart=$stableStart;stableReads=$stable})
 Assert-QA ($stable -ge 4 -and $last.elapsedMilliseconds-$Proof.rows[$stableStart].elapsedMilliseconds -ge 150 -and
  $span.Elapsed.TotalSeconds -le 2.1 -and $Clock.Elapsed.TotalSeconds -le 8.1 -and (Held-MoveObserved $MoveBefore $last $MoveDirection)) 'actual held peer/frame/scroll rectangle failed bounded consecutive settle'
 return $result
}
function Require-HeldMove($before,$after,[string]$Direction,[bool]$LargeDisabled){
 Assert-QA (($before.frame|ConvertTo-Json -Compress) -ceq ($after.frame|ConvertTo-Json -Compress) -and
  (Same-HeldIdentity $before.peer $after.peer) -and (Same-HeldIdentity $before.pane $after.pane) -and
  $before.ownedHwnd -eq $after.ownedHwnd -and $before.descendantMatches -eq 1 -and $after.descendantMatches -eq 1 -and
  $before.scrollable -and $after.scrollable) 'actual owned scroll identity/frame changed'
 if($Direction -ceq 'ResetTop'){
  Assert-QA ($before.coverage.direction -ceq 'Unrealized' -and $before.percent -gt 0 -and $after.percent -eq 0) 'actual reset top not witnessed'
 }elseif($Direction -cin @('Increment','LargeIncrement','Decrement','LargeDecrement')){
  $expected=Held-LargeDirection $before $LargeDisabled
  Assert-QA ($Direction -ceq $expected -or ($before.coverage.direction -ceq 'Unrealized' -and $Direction -ceq 'Increment')) 'actual held scroll amount inconsistent with whole-target physical clip'
  Assert-QA (Held-MoveObserved $before $after $Direction) 'actual held scroll did not move percentage and finite peer in requested direction'
 }else{throw 'Unknown actual held scroll action'}
}
function Ensure-HeldVisible($El,[string]$Id,[bool]$AllowPageScroll){
 Require-Owned $El
 $identity=Owned-HeldPeerProof $El;$clock=[Diagnostics.Stopwatch]::StartNew()
 $proof=[ordered]@{schema='typed-owned-hold-viewport-v1';allowPageScroll=$AllowPageScroll;identity=$identity;rows=@();groups=@();moves=@();finalIndex=$null}
 $script:activeHeldProbe=$proof;$script:lastHeldProbe=$null;$script:activeHeldClock=$clock
 $r=Wait-HeldStable $El $Id $AllowPageScroll $clock $proof $identity
 $reset=$false;$largeDisabled=$false
 while($r.row.coverage.direction -cne 'Fit'){
  Assert-QA ($AllowPageScroll -and $r.row.scrollable -and $null -ne $r.axis -and
    $proof.moves.Count -lt 12 -and $clock.Elapsed.TotalSeconds -lt 8) 'actual held target remains outside visible physical region'
  $direction=$r.row.coverage.direction
  Assert-QA ($direction -cin @('Increment','Decrement','Unrealized')) 'actual held target cannot fit by vertical scrolling'
  if($direction -ceq 'Unrealized'){
   if(-not $reset -and $r.row.percent -gt 0){$direction='ResetTop';$reset=$true}else{$direction='Increment'}
  }else{$direction=Held-LargeDirection $r.row $largeDisabled}
  $beforeIndex=$proof.rows.Count-1
  Assert-QA ($direction -ceq 'ResetTop' -or ($direction -cin @('Increment','LargeIncrement') -and $r.row.percent -lt 100) -or ($direction -cin @('Decrement','LargeDecrement') -and $r.row.percent -gt 0)) 'actual held target clipped at scroll endpoint'
  $move=[ordered]@{direction=$direction;beforeIndex=$beforeIndex;afterIndex=$null}
  $proof.moves+=@($move)
  if($direction -ceq 'ResetTop'){$r.axis.SetScrollPercent([System.Windows.Automation.ScrollPattern]::NoScroll,0)}
  else{
   $amount=switch -CaseSensitive ($direction){
    'Increment'{[System.Windows.Automation.ScrollAmount]::SmallIncrement}
    'Decrement'{[System.Windows.Automation.ScrollAmount]::SmallDecrement}
    'LargeIncrement'{[System.Windows.Automation.ScrollAmount]::LargeIncrement}
    'LargeDecrement'{[System.Windows.Automation.ScrollAmount]::LargeDecrement}
    default{throw 'Unknown held scroll amount'}
   }
   $r.axis.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,$amount)
  }
  $next=Wait-HeldStable $r.element $Id $AllowPageScroll $clock $proof $identity $r.row $direction
  $move.afterIndex=$proof.rows.Count-1
  Require-HeldMove $r.row $next.row $direction $largeDisabled
  if(($direction -ceq 'LargeIncrement' -and $next.row.coverage.direction -ceq 'Decrement') -or
    ($direction -ceq 'LargeDecrement' -and $next.row.coverage.direction -ceq 'Increment')){$largeDisabled=$true}
  $r=$next
 }
 $proof.finalIndex=$proof.rows.Count-1;$script:lastHeldProbe=$proof
 Require-Owned $r.element
 return $r.element
}
function Require-FreshHeldRow($Stable,$Fresh,$Earlier){
 Assert-QA ((Same-HeldRow $Stable $Fresh) -and $Fresh.coverage.direction -ceq 'Fit' -and -not $Fresh.peer.offscreen -and
  $Fresh.elapsedMilliseconds -ge $Earlier.elapsedMilliseconds -and $Fresh.elapsedMilliseconds-$Earlier.elapsedMilliseconds -le 3000) 'actual fresh held viewport/pane/scroll/peer changed since stable probe'
}
function Visible-PeerAtProbe($El,[string]$Page,[bool]$RequireDisabled=$true){
 Require-Owned $El
 $proof=$script:lastHeldProbe
 Assert-QA ($null -ne $proof -and $null -ne $proof.finalIndex -and $null -ne $script:activeHeldClock -and $proof.rows[$proof.finalIndex].coverage.direction -ceq 'Fit') 'actual settled owned held peer proof missing'
 $script:activeHeldProbe=$proof
 # Fresh real whole owned snapshot, not only the stale rectangle. Keep
 # distinct raw records before comparisons so failure does not erase cause.
 $fresh=Read-HeldView $El $proof.identity.id $proof.allowPageScroll $script:activeHeldClock 'probeRaw'
 $proof['probeRow']=$fresh.row
 $proof['probePeer']=$fresh.row.peer;$proof['probeFrame']=$fresh.row.frame
 $r=[ordered]@{};foreach($key in $fresh.row.peer.Keys){$r[$key]=$fresh.row.peer[$key]}
 Require-FreshHeldRow $proof.rows[$proof.finalIndex] $fresh.row $proof.rows[$proof.finalIndex]
 Require-SameShotAnchor $proof.rows[$proof.finalIndex].peer $r
 if($RequireDisabled){Assert-QA (-not $r.enabled) "actual held write control enabled $($r.id)"}
 Require-VisibleShotPeer $r $fresh.row.frame
 $r['page']=$Page;$r['visibleAtProbe']=$true;$r['probeTick']=[Diagnostics.Stopwatch]::GetTimestamp()
 $r['viewportProof']=$proof
 $script:lastHeldProbe=$null
 return $r
}
function Disabled-Peers([string[]]$Ids,[string]$Page,[bool]$Scroll=$true){
 $all=@()
 foreach($id in $Ids){
  $el=Find-OwnedUniqueId $id
  $el=Ensure-HeldVisible $el $id $Scroll
  $all+=@(Visible-PeerAtProbe $el $Page)
 }
 return $all
}

function Prepare-ObserverDomain {
 Navigate-Owned Nav2
 $exp=Find-OwnedUniqueId TypedQaDomainExpander
 $exp=Ensure-HeldVisible $exp TypedQaDomainExpander $true
 Require-Owned $exp
 Assert-QA ($exp.Current.Name -ceq (Local 'Custom domain / IP rules' '自订域名 / IP 规则') -and $exp.Current.IsEnabled) 'actual enabled domain Expander/header'
 $pat=$null
 Assert-QA ($exp.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$pat)) 'actual domain Expander pattern absent'
 $expand=[System.Windows.Automation.ExpandCollapsePattern]$pat
 $before=$expand.Current.ExpandCollapseState.ToString()
 Assert-QA ($before -ceq 'Collapsed' -or $before -ceq 'Expanded') 'unexpected prior domain expansion state'
 if($before -ceq 'Collapsed'){$expand.Expand()}
 Assert-QA ($expand.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded) 'actual domain pre-hold expansion did not occur'
 $expProof=Peer-Proof $exp
 $inners=@()
 foreach($id in @('TypedQaDomainInput','TypedQaDomainSave')){
  $el=Ensure-HeldVisible (Find-OwnedUniqueId $id) $id $true
  Assert-QA $el.Current.IsEnabled 'actual domain inner control not enabled before observer'
  $inners+=@(Visible-PeerAtProbe $el Nav2 $false)
 }
 Save-Shot 'before-observer-domain-expand' @($inners[-1])
 $script:domainExpanderBefore=[ordered]@{prior=$before;expanded='Expanded';expander=$expProof;inners=$inners;page='Nav2'}
 Write-NewUtf8 (Join-Path $EvidenceRoot 'domain-expanded-before-hold.json') ($script:domainExpanderBefore|ConvertTo-Json -Depth 10)
 Navigate-Owned Nav1
}
function Hold-Controls {
 # The disabled ContentControl parent's actual IsEnabled is separately in
 # app receipt; UIA proof covers actual list/actions, not a non-action panel.
 $library=@(Disabled-Peers @('TypedQaList','TypedQaRefreshAll','TypedQaTools','TypedQaAdd') Nav1)
 Save-Shot 'hold-library' @($library[-1])
 Navigate-Owned Nav0
 $homePeers=@(Disabled-Peers @('TypedQaConnect','TypedQaExitSubscription','TypedQaQuickNodes','TypedQaRoutingMode','TypedQaTun') Nav0)
 Save-Shot 'hold-home' @($homePeers[-1])
 # Actual non-writing opener of chain flyout. Scope by exact owned name/type;
 # if content is initially below the page fold, make it visible first.
 $name=Local 'Proxy chain' '链式代理'
 $a=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$name)
 $b=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::Button)
 $cond=[System.Windows.Automation.AndCondition]::new($a,$b)
 $chain=@(foreach($item in $script:w.FindAll($Depth,$cond)){if($item.Current.ProcessId -eq $script:p.Id){$item}})
 Assert-QA ($chain.Count -eq 1) 'actual chain flyout opener absent/ambiguous'
 $opener=Ensure-HeldVisible $chain[0] '' $true
 Invoke-Owned $opener $name ([System.Windows.Automation.ControlType]::Button)
 $chainPeers=@(Disabled-Peers @('TypedQaChain','TypedQaChainSubscription','TypedQaChainNode') Nav0 $false)
 Save-Shot 'hold-chain' @($chainPeers[-1])
 $h=Own-Window
 [BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'owned chain popup dismiss'
 [System.Windows.Forms.SendKeys]::SendWait('{ESC}')
 Navigate-Owned Nav2

 # Existing actual Expander was expanded while enabled before refresh.
 # Never try to expand a disabled/routes-held control now.
 $exp=Find-OwnedUniqueId TypedQaDomainExpander
 $exp=Ensure-HeldVisible $exp TypedQaDomainExpander $true
 $pat=$null
 Assert-QA ($null -ne $script:domainExpanderBefore -and -not $exp.Current.IsEnabled -and ($exp.GetRuntimeId() -join ':') -ceq $script:domainExpanderBefore.expander.runtimeId -and
   $exp.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$pat)) 'actual same disabled domain Expander identity'
 Assert-QA (([System.Windows.Automation.ExpandCollapsePattern]$pat).Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded) 'actual prior domain expansion not preserved'
 $post=[ordered]@{expanded='Expanded';expander=(Peer-Proof $exp);page='Nav2'}
 Write-NewUtf8 (Join-Path $EvidenceRoot 'domain-expanded-after-hold.json') ($post|ConvertTo-Json -Depth 10)
 $routes=@(Disabled-Peers @('TypedQaChooseExecutable','TypedQaRouteSave','TypedQaDomainExpander','TypedQaDomainInput','TypedQaDomainSave') Nav2)
 Save-Shot 'hold-routes' @($routes[-1])
 Navigate-Owned Nav3
 $settings=@(Disabled-Peers @('TypedQaChinaDirect','TypedQaIpv6','TypedQaDns','TypedQaCustomDns','TypedQaStun') Nav3)
 Save-Shot 'hold-settings' @($settings[-1])
 Navigate-Owned Nav5
 $sync=@(Disabled-Peers @('TypedQaReceive') Nav5)
 Save-Shot 'hold-sync' @($sync[-1])
 Navigate-Owned Nav1
 return [ordered]@{library=$library;home=$homePeers;chain=$chainPeers;routes=$routes;settings=$settings;sync=$sync}
}

# Exact Share helper declarations, same scope before any Share action.
$shareHelper=Join-Path $PSScriptRoot 'Test-ShareUiRedDiagnostic.Helpers.ps1'
$shareInfo=Get-Item -LiteralPath $shareHelper -Force
Assert-OwnedSafety (-not $shareInfo.PSIsContainer -and ($shareInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $shareInfo.Length -eq 20717 -and $shareInfo.Length -le 256KB -and (Get-FileHash -LiteralPath $shareHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq '4dd6f4e55a0f9a9c972fb908bc0617cfc70639dd931ef632412cad7334e7a543') 'actual exact Share red diagnostic helper mismatch'
. $shareHelper

function Network-NormalizeText([string]$Text){return $Text.Replace("`r`n","`n").Replace("`r","`n")}
function Network-SetInput([string]$Id,[string]$Text){
 $e=Find-OwnedUniqueId $Id;$e=Ensure-HeldVisible $e $Id $true;Require-Owned $e
 $v=$null;Assert-QA ($e.Current.IsEnabled -and -not $e.Current.IsOffscreen -and $e.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$v)) 'Actual settings input ValuePattern unavailable'
 $p=[System.Windows.Automation.ValuePattern]$v
 Assert-QA (-not $p.Current.IsReadOnly) 'actual settings field readonly'
 $p.SetValue($Text)
 Assert-QA ((Network-NormalizeText $p.Current.Value) -ceq (Network-NormalizeText $Text)) 'actual settings input differs after UIA edit'
 return [ordered]@{peer=Peer-Proof $e;value=(Network-NormalizeText $p.Current.Value)}
}
function Network-OpenDomain {
 Navigate-Owned Nav2
 $e=Find-OwnedUniqueId TypedQaDomainExpander;$e=Ensure-HeldVisible $e TypedQaDomainExpander $true
 Assert-QA ($e.Current.Name -ceq (Local 'Custom domain / IP rules' '自订域名 / IP 规则') -and $e.Current.IsEnabled) 'actual domain expander'
 $pat=$null;Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$pat)) 'actual expansion pattern'
 $p=[System.Windows.Automation.ExpandCollapsePattern]$pat
 if($p.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Collapsed){$p.Expand()}
 Assert-QA ($p.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded) 'actual user domain expansion failed'
}
function Network-SelectCustomDns {
 $combo=Find-OwnedUniqueId TypedQaDns;$combo=Ensure-HeldVisible $combo TypedQaDns $true;Require-Owned $combo
 $cp=Peer-Proof $combo
 $selection=$null;Assert-QA ($combo.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$selection)) 'actual DNS ComboBox selection provider'
 $name=Local 'Custom DNS' '自订 DNS'
 $current=@(([System.Windows.Automation.SelectionPattern]$selection).Current.GetSelection())
 if($current.Count -eq 1 -and $current[0].Current.Name -ceq $name){Require-Owned $current[0];return [ordered]@{combo=$cp;selected=Peer-Proof $current[0];alreadySelected=$true}}
 $ex=$null;Assert-QA ($combo.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$ex)) 'actual DNS ComboBox expansion provider'
 ([System.Windows.Automation.ExpandCollapsePattern]$ex).Expand()
 $nameCond=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$name)
 $typeCond=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ListItem)
 $cond=[System.Windows.Automation.AndCondition]::new($nameCond,$typeCond)
 $clock=[Diagnostics.Stopwatch]::StartNew();$found=@{}
 do{
  $found=@{}
  foreach($candidate in $script:w.FindAll($Depth,$cond)){
   if($candidate.Current.ProcessId -ne $script:p.Id -or $candidate.Current.IsOffscreen){continue}
   Require-Owned $candidate
   $pattern=$null
   if(-not $candidate.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$pattern)){continue}
   $p=[System.Windows.Automation.SelectionItemPattern]$pattern;$owner=$p.Current.SelectionContainer
   if($null -eq $owner){continue}
   Require-Owned $owner
   if(($owner.GetRuntimeId() -join ':') -cne $cp.runtimeId){continue}
   $rid=$candidate.GetRuntimeId() -join ':'
   Assert-QA ([bool]$rid) 'actual DNS selected RuntimeId missing'
   $found[$rid]=[ordered]@{element=$candidate;pattern=$p}
  }
  if($found.Count -gt 1){throw 'Ambiguous exact owned DNS selectable peers'}
  if($found.Count -eq 1){break}
  Start-Sleep -Milliseconds 50
 }while($clock.ElapsedMilliseconds -lt 2000)
 Assert-QA ($found.Count -eq 1) 'actual exact owned DNS selectable peer absent'
 $chosen=@($found.Values)[0]
 Assert-QA $chosen.element.Current.IsEnabled 'actual selected DNS choice disabled'
 $p0=Peer-Proof $chosen.element;$chosen.pattern.Select()
 $current=@(([System.Windows.Automation.SelectionPattern]$selection).Current.GetSelection())
 Assert-QA ($current.Count -eq 1 -and $current[0].Current.Name -ceq $name) 'actual DNS current selection mismatch'
 Require-Owned $current[0]
 Assert-QA (($current[0].GetRuntimeId() -join ':') -ceq $p0.runtimeId) 'actual selected DNS peer replaced'
 return [ordered]@{combo=$cp;selected=$p0;alreadySelected=$false}
}
function Feature-SelectCombo([string]$Id,[string]$Name,[bool]$PageScroll=$true){
 $combo=Find-OwnedUniqueId $Id;if($PageScroll){$combo=Ensure-HeldVisible $combo $Id $true};Require-Owned $combo
 $cp=Peer-Proof $combo
 $selection=$null;Assert-QA ($combo.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$selection)) 'actual DNS ComboBox selection provider'
 $current=@(([System.Windows.Automation.SelectionPattern]$selection).Current.GetSelection())
 if($current.Count -eq 1 -and $current[0].Current.Name -ceq $name){Require-Owned $current[0];return [ordered]@{combo=$cp;selected=Peer-Proof $current[0];alreadySelected=$true}}
 $ex=$null;Assert-QA ($combo.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$ex)) 'actual DNS ComboBox expansion provider'
 ([System.Windows.Automation.ExpandCollapsePattern]$ex).Expand()
 $nameCond=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$name)
 $typeCond=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ListItem)
 $cond=[System.Windows.Automation.AndCondition]::new($nameCond,$typeCond)
 $clock=[Diagnostics.Stopwatch]::StartNew();$found=@{}
 do{
  $found=@{}
  foreach($candidate in $script:w.FindAll($Depth,$cond)){
   if($candidate.Current.ProcessId -ne $script:p.Id -or $candidate.Current.IsOffscreen){continue}
   Require-Owned $candidate
   $pattern=$null
   if(-not $candidate.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$pattern)){continue}
   $p=[System.Windows.Automation.SelectionItemPattern]$pattern;$owner=$p.Current.SelectionContainer
   if($null -eq $owner){continue}
   Require-Owned $owner
   if(($owner.GetRuntimeId() -join ':') -cne $cp.runtimeId){continue}
   $rid=$candidate.GetRuntimeId() -join ':'
   Assert-QA ([bool]$rid) 'actual DNS selected RuntimeId missing'
   $found[$rid]=[ordered]@{element=$candidate;pattern=$p}
  }
  if($found.Count -gt 1){throw 'Ambiguous exact owned DNS selectable peers'}
  if($found.Count -eq 1){break}
  Start-Sleep -Milliseconds 50
 }while($clock.ElapsedMilliseconds -lt 2000)
 Assert-QA ($found.Count -eq 1) 'actual exact owned DNS selectable peer absent'
 $chosen=@($found.Values)[0]
 Assert-QA $chosen.element.Current.IsEnabled 'actual selected DNS choice disabled'
 $p0=Peer-Proof $chosen.element;$chosen.pattern.Select()
 $current=@(([System.Windows.Automation.SelectionPattern]$selection).Current.GetSelection())
 Assert-QA ($current.Count -eq 1 -and $current[0].Current.Name -ceq $name) 'actual DNS current selection mismatch'
 Require-Owned $current[0]
 Assert-QA (($current[0].GetRuntimeId() -join ':') -ceq $p0.runtimeId) 'actual selected DNS peer replaced'
 return [ordered]@{combo=$cp;selected=$p0;alreadySelected=$false}
}
# Actual user path: Settings, Connections, select and refresh; never invoke
# an app handler directly. Same full-frame capture and owned Job as legacy.
function Inspector-Open {
 Navigate-Owned Nav3
 $entry=Find-Id OpenConnections
 $entry=Ensure-HeldVisible $entry 'OpenConnections' $true
 $proof=Visible-PeerAtProbe $entry '3' $false
 Invoke-Owned $entry 'Connections' ([System.Windows.Automation.ControlType]::Button)
 return $proof
}
function Inspector-Modal([int]$Seconds=6) {
 $dlg=Find-OwnedUniqueId 'InspectorQaDialog' $Seconds;Require-Owned $dlg
 $d=Owned-HeldPeerProof $dlg
 Assert-QA ($d.type -ceq 'ControlType.Window' -and $d.name -ceq 'Connections' -and -not $d.offscreen) 'Actual Connections modal identity'
 return $dlg
}
function Inspector-Button($Dlg,[string]$Name,[bool]$Enabled){
 $conditions=[System.Windows.Automation.AndCondition]::new(
  [System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$Name),
  [System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::Button))
 $matches=@(foreach($e in $Dlg.FindAll($Depth,$conditions)){Require-Owned $e;if(-not $e.Current.IsOffscreen){$e}})
 Assert-QA ($matches.Count -eq 1 -and $matches[0].Current.IsEnabled -eq $Enabled) 'Actual unique visible Inspector decision peer'
 return $matches[0]
}
function Inspector-Select([string]$Id){
 $dlg=Inspector-Modal
 $row=Find-Id ('InspectorQaRow-'+$Id) $dlg
 $list=Find-Id InspectorQaRows $dlg
 Require-Owned $row;Require-Owned $list
 $s=$null
 Assert-QA ($row.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem -and $row.Current.IsEnabled -and -not $row.Current.IsOffscreen -and $row.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$s)) 'Actual fresh Inspector selectable row'
 ([System.Windows.Automation.SelectionItemPattern]$s).Select()
 $owner=([System.Windows.Automation.SelectionItemPattern]$s).Current.SelectionContainer;Require-Owned $owner
 Assert-QA (([System.Windows.Automation.SelectionItemPattern]$s).Current.IsSelected -and ($owner.GetRuntimeId() -join ':') -ceq ($list.GetRuntimeId() -join ':')) 'Actual Inspector selection ownership'
}
function Inspector-Snapshot([string]$Phase,[string]$Guid,[string]$HostText){
 $dlg=Inspector-Modal 0
 $status=Find-Id InspectorQaStatus $dlg 0;$refresh=Find-Id InspectorQaRefresh $dlg 0;$end=Find-Id InspectorQaEnd $dlg 0
 $dismiss=Inspector-Button $dlg 'Close' $true
 $peers=@(foreach($e in @($dlg,$status,$refresh,$end,$dismiss)){Owned-HeldPeerProof $e})
 $retired=$Phase -cin @('endpoint-retired','revision-retired')
 $empty=$Phase -ceq 'closed-fresh-row'
 $expect=if($retired){'The connection session or network changed. The old snapshot was cleared. Close and reopen to see current connections.'}elseif($empty){"No active connections.`nCore total (includes direct): 128 B downloaded, 64 B uploaded"}else{"Showing 1 of 1 connections`nCore total (includes direct): 128 B downloaded, 64 B uploaded"}
 $statusName=$peers[1].name.Replace("`r`n","`n")
 Assert-QA ($peers[1].type -ceq 'ControlType.Text' -and $statusName -ceq $expect -and $peers[2].type -ceq 'ControlType.Button' -and $peers[2].name -ceq 'Refresh' -and
  $peers[3].type -ceq 'ControlType.Button' -and $peers[3].name -ceq 'End selected connection' -and $peers[2].enabled -eq (-not $retired) -and $peers[3].enabled -eq (-not($retired -or $empty))) 'Actual Inspector status and actions'
 $tabs=Find-Id 'ConnectionInspectorViews' $dlg 0;$sort=Find-Id 'ConnectionInspectorSort' $dlg 0;$protocol=Find-Id 'ConnectionInspectorProtocol' $dlg 0;$filter=Find-Id 'InspectorQaFilter' $dlg 0
 $controls=@(foreach($e in @($tabs,$sort,$protocol,$filter)){Owned-HeldPeerProof $e})
 foreach($p in $controls){Assert-QA ($p.enabled -eq (-not $retired)) 'Actual retired filter/navigation disabled'}
 $rows=@(foreach($e in $dlg.FindAll($Depth,$allCondition)){
  Require-Owned $e
  if($e.Current.AutomationId.StartsWith('InspectorQaRow-',[StringComparison]::Ordinal)){Owned-HeldPeerProof $e}
 })
 $selection=$null
 if($retired -or $empty){Assert-QA ($rows.Count -eq 0) 'Actual retired/closed rows still retained'}
 else{
  Assert-QA ($rows.Count -eq 1 -and $rows[0].id -ceq ('InspectorQaRow-'+$Guid) -and $rows[0].type -ceq 'ControlType.ListItem' -and $rows[0].enabled -and -not $rows[0].offscreen) 'Actual exact current row roster'
  $row=Find-Id ('InspectorQaRow-'+$Guid) $dlg 0;$list=Find-Id InspectorQaRows $dlg 0;$sel=$null
  Assert-QA ($row.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'Actual row owner/selection pattern'
  $owner=([System.Windows.Automation.SelectionItemPattern]$sel).Current.SelectionContainer;Require-Owned $owner
  $ownerId=$owner.GetRuntimeId() -join ':'
  Assert-QA (([System.Windows.Automation.SelectionItemPattern]$sel).Current.IsSelected -and $ownerId -ceq ($list.GetRuntimeId() -join ':')) 'Actual row still selected in own list'
  $names=@(foreach($el in $row.FindAll($Depth,$allCondition)){
   Require-Owned $el
   if($el.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and $el.Current.Name -ceq $HostText -and -not $el.Current.IsOffscreen){Owned-HeldPeerProof $el}
  })
  Assert-QA ($names.Count -eq 1) 'Actual row target Text absent/ambiguous'
  $peers+=@($rows[0],$names[0]);$selection=[ordered]@{selected=$true;ownerId=$ownerId;list=(Owned-HeldPeerProof $list);host=$names[0]}
 }
 $all=@($peers)+@($controls)
 Assert-QA (@($all.runtimeId|Sort-Object -Unique).Count -eq $all.Count) 'Actual Inspector peer identity alias'
 foreach($p in $peers){
  Require-VisibleShotPeer $p $script:heldInitialViewport.frame
  if($p.runtimeId -cne $peers[0].runtimeId){Assert-QA ($p.left -ge $peers[0].left -and $p.top -ge $peers[0].top -and $p.left+$p.width -le $peers[0].left+$peers[0].width -and $p.top+$p.height -le $peers[0].top+$peers[0].height) 'Actual Inspector visible target outside dialog'}
 }
 return [ordered]@{phase=$Phase;peers=$peers;controls=$controls;rows=$rows;selection=$selection}
}
# Read only actual owned ToolTip UIA peers, including owned popup scopes.
# Do not export any tooltip text or unrelated process data. Independent full
# optical review is still required even when a visual popup lacks a UIA peer.
function Inspector-ReadTooltips {
 $root=$AE::RootElement;$owner=[System.Windows.Automation.PropertyCondition]::new($AE::ProcessIdProperty,$script:p.Id)
 $cond=[System.Windows.Automation.AndCondition]::new($owner,[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ToolTip))
 $found=@{};$scopes=@($script:w)+@($root.FindAll([System.Windows.Automation.TreeScope]::Children,$owner))
 foreach($scope in $scopes){
  Require-Owned $scope;$peers=@($scope.FindAll($Depth,$cond));if($scope.Current.ControlType -eq [System.Windows.Automation.ControlType]::ToolTip){$peers+=@($scope)}
  foreach($e in $peers){
   Require-Owned $e;if($e.Current.IsOffscreen){continue}
   $p=Owned-HeldPeerProof $e;Assert-QA ($p.runtimeId -is [string] -and $p.runtimeId -and $p.type -ceq 'ControlType.ToolTip' -and $p.offscreen -eq $false) 'Actual visible owned Inspector tooltip identity'
   $geo=if(Actual-HeldRect $p){[ordered]@{left=$p.left;top=$p.top;width=$p.width;height=$p.height}}else{$null}
   $found[$p.runtimeId]=[ordered]@{runtimeId=$p.runtimeId;pid=$p.pid;type=$p.type;offscreen=$p.offscreen;enabled=$p.enabled;geometry=$geo}
  }
 }
 return @($found.GetEnumerator()|Sort-Object Key -CaseSensitive|ForEach-Object {$_.Value})
}
function Inspector-ReadShotFrame {
 $h=Own-Window;$prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{$frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))}finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
 Assert-OwnedSafety ([long]$h -eq $script:heldInitialViewport.ownedHwnd -and ($frame|ConvertTo-Json -Compress) -ceq ($script:heldInitialViewport.frame|ConvertTo-Json -Compress)) 'Actual same Inspector owner/full physical frame'
 return [ordered]@{ownedHwnd=[long]$h;frame=$frame}
}
function Inspector-ReadSample([string]$Phase,[string]$Guid,[string]$HostText,$Clock){
 $before=Inspector-ReadShotFrame;$snapshot=Inspector-Snapshot $Phase $Guid $HostText;$tips=@(Inspector-ReadTooltips);$after=Inspector-ReadShotFrame
 Assert-OwnedSafety (($before|ConvertTo-Json -Compress) -ceq ($after|ConvertTo-Json -Compress)) 'Actual Inspector frame changed while reading sample'
 Assert-QA ($tips.Count -le 16) 'Actual bounded visible Inspector tooltip roster'
 return [ordered]@{valid=$true;tick=[Diagnostics.Stopwatch]::GetTimestamp();elapsedMilliseconds=$Clock.Elapsed.TotalMilliseconds;ownedHwnd=$after.ownedHwnd;frame=$after.frame;snapshot=$snapshot;tooltips=$tips}
}
# Only the two actually observed Group peers may report UIA Rect.Empty during
# realization. This is an incomplete pre-settle observation, never stable.
function Inspector-ControlsCoherent($Sample,$Realized){
 $s=$Sample.snapshot;$ids=@('ConnectionInspectorViews','ConnectionInspectorSort','ConnectionInspectorProtocol','InspectorQaFilter');$types=@('ControlType.Group','ControlType.ComboBox','ControlType.Group','ControlType.Edit')
 Assert-QA ($s.controls.Count -eq 4) 'Actual Inspector exact control roster'
 $ready=$true;$dlg=$s.peers[0]
 for($i=0;$i -lt 4;$i++){
  $p=$s.controls[$i];Assert-QA ($p.id -ceq $ids[$i] -and $p.type -ceq $types[$i] -and $p.pid -eq $script:p.Id -and $p.runtimeId -and $p.offscreen -is [bool]) 'Actual Inspector control semantic ownership'
  if($p.offscreen){
   Assert-QA ($i -in @(0,2) -and $p.left -is [double] -and $p.top -is [double] -and $p.width -is [double] -and $p.height -is [double] -and [double]::IsPositiveInfinity($p.left) -and [double]::IsPositiveInfinity($p.top) -and [double]::IsNegativeInfinity($p.width) -and [double]::IsNegativeInfinity($p.height)) 'Actual Inspector known Group offscreen Rect.Empty only during realization'
   Assert-QA (-not $Realized.ContainsKey($p.id)) 'Actual Inspector Group became unrealized after first visible realization'
   $ready=$false;continue
  }
  Require-VisibleShotPeer $p $Sample.frame
  Assert-QA ($p.left -ge $dlg.left -and $p.top -ge $dlg.top -and $p.left+$p.width -le $dlg.left+$dlg.width -and $p.top+$p.height -le $dlg.top+$dlg.height) 'Actual Inspector visible control outside dialog'
  if($i -in @(0,2)){$Realized[$p.id]=$true}
 }
 return $ready
}
function Inspector-SampleIdentity($Sample){
 $s=$Sample.snapshot;$peers=@($s.peers)+@($s.controls);if($null -ne $s.selection){$peers+=@($s.selection.list)}
 return ([ordered]@{owner=$Sample.ownedHwnd;frame=$Sample.frame;peers=@(for($i=0;$i -lt $peers.Count;$i++){$p=$peers[$i];$off=$p.offscreen;if($i -eq $s.peers.Count -or $i -eq $s.peers.Count+2){$off=$null};[ordered]@{id=$p.id;name=$p.name;pid=$p.pid;type=$p.type;runtimeId=$p.runtimeId;enabled=$p.enabled;offscreen=$off}})}|ConvertTo-Json -Depth 12 -Compress)
}
function Inspector-SampleKey($Sample){
 return ([ordered]@{ownedHwnd=$Sample.ownedHwnd;frame=$Sample.frame;snapshot=$Sample.snapshot;tooltips=$Sample.tooltips}|ConvertTo-Json -Depth 16 -Compress)
}
function Inspector-Shot([string]$Phase,[string]$Guid='', [string]$HostText=''){
 $clock=[Diagnostics.Stopwatch]::StartNew();$samples=[Collections.Generic.List[object]]::new();$stable=0;$stableStart=0;$last=$null;$identity=$null;$current=$null;$failed=$null;$realized=@{}
 $label='inspector-'+$Phase
 $proof=[ordered]@{schema='inspector-physical-settle-v23-1';phase=$Phase;frequency=[Diagnostics.Stopwatch]::Frequency;samples=$null;before=$null;after=$null;shot=$label;captureStarted=$false;captureCompleted=$false;complete=$false}
 try{
  do{
   $current=$null
   try{$current=Inspector-ReadSample $Phase $Guid $HostText $clock}catch{if($script:unsafeCase){throw};$current=[ordered]@{valid=$false;tick=[Diagnostics.Stopwatch]::GetTimestamp();elapsedMilliseconds=$clock.Elapsed.TotalMilliseconds}}
   $samples.Add($current)
   if($current.valid){
    $controlsReady=Inspector-ControlsCoherent $current $realized;$currentIdentity=Inspector-SampleIdentity $current
    if($null -eq $identity){$identity=$currentIdentity}else{Assert-QA ($identity -ceq $currentIdentity) 'Actual Inspector semantic peer/owner changed during settlement'}
    if($controlsReady -and $current.tooltips.Count -eq 0){$key=Inspector-SampleKey $current;if($key -ceq $last){$stable++}else{$stable=1;$stableStart=$current.tick};$last=$key}
    else{$stable=0;$stableStart=0;$last=$null}
   }else{$stable=0;$stableStart=0;$last=$null}
   if($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150){break}
   Start-Sleep -Milliseconds 75
  }while($samples.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds -lt 2500)
  Assert-QA ($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150 -and $clock.Elapsed.TotalMilliseconds -le 2500) 'Actual whole Inspector semantic/geometry snapshot did not settle within original 2.5s'
  $before=Inspector-ReadSample $Phase $Guid $HostText $clock;$proof.before=$before
  Assert-QA ($clock.Elapsed.TotalMilliseconds -le 2500 -and (Inspector-ControlsCoherent $before $realized) -and $before.tooltips.Count -eq 0 -and (Inspector-SampleKey $before) -ceq (Inspector-SampleKey $current)) 'Actual stable Inspector snapshot changed before screenshot'
  $proof.captureStarted=$true;Save-Shot $label @($before.snapshot.peers);$proof.captureCompleted=$true
  $after=Inspector-ReadSample $Phase $Guid $HostText $clock;$proof.after=$after
  # The original exact full snapshot equality remains mandatory; no recapture
  # or retry if any actual post-capture state/geometry changes.
  Assert-QA ((Inspector-ControlsCoherent $after $realized) -and $after.tooltips.Count -eq 0 -and (Inspector-SampleKey $before) -ceq (Inspector-SampleKey $after) -and ($before.snapshot|ConvertTo-Json -Depth 12 -Compress) -ceq ($after.snapshot|ConvertTo-Json -Depth 12 -Compress)) 'Actual exact Inspector state and peers changed across screenshot'
  $proof.complete=$true
  return [ordered]@{before=$before.snapshot;after=$after.snapshot;shot=$label}
 }catch{$failed=$_;throw}finally{
  $proof.samples=@($samples.ToArray())
  try{Write-NewUtf8 (Join-Path $EvidenceRoot ($label+'-settle.json')) ($proof|ConvertTo-Json -Depth 20)}catch{if($null -eq $failed){throw};Write-Warning 'Actual Inspector settle diagnostic unavailable; original red preserved'}
 }
}
function Inspector-Close([int]$Ordinal){
 $dlg=Inspector-Modal;$b=Inspector-Button $dlg 'Close' $true
 $peer=Owned-HeldPeerProof $b
 Invoke-Owned $b 'Close' ([System.Windows.Automation.ControlType]::Button)
 $result=Read-CaseJson ('inspector-closed-'+$Ordinal) 8
 Assert-QA ($result.ordinal -eq $Ordinal -and $result.readDrained -eq $true -and $result.unsubscribed -eq $true -and $result.closed -eq $true -and $result.canceled -eq $true -and $result.counts.activeReads -eq 0) 'Actual owned Inspector close/drain/subscription removal'
 return [ordered]@{peer=$peer;result=$result}
}
function Inspector-Case {
 $base=Read-CaseJson 'inspector-armed' 10
 Assert-QA ($base.generation -eq 1 -and $base.port -eq 1 -and $base.frequency -eq $ready.frequency) 'Actual isolated Inspector endpoint setup'
 $ids=@('00000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000003')
 $open1=Inspector-Open;Inspector-Select $ids[0];$one=Inspector-Shot 'old-current' $ids[0] 'old.qa.invalid'
 $dlg=Inspector-Modal;$b=Find-Id InspectorQaRefresh $dlg
 $refresh=Owned-HeldPeerProof $b
 Invoke-Owned $b 'Refresh' ([System.Windows.Automation.ControlType]::Button)
 $held=Read-CaseJson 'inspector-held' 3
 $replaceTick=[Diagnostics.Stopwatch]::GetTimestamp()
 Assert-QA ($held.ordinal -eq 2 -and $held.callerCancelled -eq $false -and $held.frequency -eq $base.frequency -and $replaceTick -ge $held.tick -and ($replaceTick-$held.tick)*1000.0/$held.frequency -lt 2500) 'Actual held request must retire before underlying controller deadline'
 Write-NewUtf8 (Join-Path $CaseRoot 'inspector-replace.request') 'inspector-replace'
 $retired1=Read-CaseJson 'inspector-retired-1' 6;$stale1=Inspector-Shot 'endpoint-retired'
 $close1=Inspector-Close 1
 $open2=Inspector-Open;Inspector-Select $ids[1];$two=Inspector-Shot 'second-current' $ids[1] 'second.qa.invalid'
 $reviseTick=[Diagnostics.Stopwatch]::GetTimestamp()
 Write-NewUtf8 (Join-Path $CaseRoot 'inspector-revise.request') 'inspector-revise'
 $retired2=Read-CaseJson 'inspector-retired-2' 6;$stale2=Inspector-Shot 'revision-retired'
 $close2=Inspector-Close 2
 $open3=Inspector-Open;Inspector-Select $ids[2];$three=Inspector-Shot 'fresh-current' $ids[2] 'fresh.qa.invalid'
 $dlg=Inspector-Modal;$b=Find-Id InspectorQaEnd $dlg
 $end=Owned-HeldPeerProof $b
 Invoke-Owned $b 'End selected connection' ([System.Windows.Automation.ControlType]::Button)
 $empty=Inspector-Shot 'closed-fresh-row'
 InspectorHelp-Case $empty
 $close3=Inspector-Close 3
 Write-NewUtf8 (Join-Path $CaseRoot 'inspector-finish.request') 'inspector-finish'
 $complete=Read-CaseJson 'inspector-complete' 6
 Assert-QA ($complete.closedHttpOnly -eq $true -and $complete.counts.generation -eq 2 -and $complete.counts.gets -eq 5 -and $complete.counts.deletes -eq 1 -and
  $complete.counts.activeReads -eq 0 -and $complete.counts.opens -eq 3 -and $complete.counts.closes -eq 3 -and $complete.counts.retired -eq 2 -and $complete.forbidden -eq 0 -and $complete.requests -eq 0 -and $complete.traceFailures -eq 0) 'Actual complete Inspector gate'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'inspector-session-lease-checks.json') ([ordered]@{frequency=$base.frequency;opens=@($open1,$open2,$open3);shots=@($one,$stale1,$two,$stale2,$three,$empty);closes=@($close1,$close2,$close3);refresh=$refresh;end=$end;replaceTick=$replaceTick;reviseTick=$reviseTick}|ConvertTo-Json -Depth 20)
}

function UpdateQa-Manual([bool]$Enabled,[string]$Shot=''){
 $el=Find-OwnedUniqueId UpdateQaManual;$el=Ensure-HeldVisible $el 'UpdateQaManual' $true
 $peer=Visible-PeerAtProbe $el 'Nav3' $false
 Assert-QA ($peer.type -ceq 'ControlType.Button' -and $peer.name -ceq '检查更新' -and $peer.enabled -eq $Enabled) 'actual updater manual admission control'
 if($Shot){Save-Shot $Shot @($peer)}
 return [ordered]@{element=$el;peer=$peer}
}
function UpdateQa-Busy([string]$Label){
 $clock=[Diagnostics.Stopwatch]::StartNew();$before=(Read-ObserverToast $clock).raw
 Assert-QA (Observer-ToastClear $before) 'actual pending updater must not report installation success'
 $peer=(UpdateQa-Manual $false $Label).peer
 $after=(Read-ObserverToast $clock).raw
 Assert-QA (Observer-ToastClear $after) 'actual pending updater must remain silent across screenshot'
 return [ordered]@{peer=$peer;before=$before;after=$after}
}
function UpdateQa-Toggle([bool]$On){
 $el=Find-OwnedUniqueId UpdateQaAutomatic;$el=Ensure-HeldVisible $el 'UpdateQaAutomatic' $true
 $peer=Visible-PeerAtProbe $el 'Nav3' $false
 $tp=$null;Assert-QA ($peer.name -ceq '自动检查更新' -and $peer.enabled -and $el.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern,[ref]$tp)) 'actual update preference control'
 $pattern=[System.Windows.Automation.TogglePattern]$tp
 $before=$pattern.Current.ToggleState.ToString()
 Assert-QA ($before -ceq $(if($On){'Off'}else{'On'})) 'actual prior automatic update choice'
 $pattern.Toggle()
 $after=$pattern.Current.ToggleState.ToString();$post=Owned-HeldPeerProof $el
 Assert-QA ($after -ceq $(if($On){'On'}else{'Off'}) -and $peer.runtimeId -ceq $post.runtimeId) 'actual changed update preference'
 return [ordered]@{peer=$peer;post=$post;before=$before;after=$after}
}
function UpdateQa-ModalPeers([string]$Kind){
 if($Kind -ceq 'confirm'){
  $d=CameraQa-Modal UpdateQaConfirm '发现新版本 65000.0.1'
  $cancel=Inspector-Button $d '稍后' $true;$ok=Inspector-Button $d '下载并安装' $true
  $peers=@(foreach($e in @($d,$cancel,$ok)){Owned-HeldPeerProof $e})
 }else{
  Assert-QA ($Kind -ceq 'download') 'unknown update modal'
  $d=CameraQa-Modal UpdateQaDownload '正在下载安装包'
  $cancel=Inspector-Button $d '取消下载' $true;$bar=Find-Id UpdateQaProgress $d
  $peers=@(foreach($e in @($d,$cancel,$bar)){Owned-HeldPeerProof $e})
  Assert-QA ($peers[2].type -ceq 'ControlType.ProgressBar') 'actual held download progress peer'
 }
 CameraQa-InModal $d $peers
 return ,$peers
}
function UpdateQa-ModalAction([int]$Op,[string]$Kind,[string]$Button){
 $before=UpdateQa-ModalPeers $Kind;$label='update-'+$Kind+'-'+$Op
 Save-Shot $label $before
 $after=UpdateQa-ModalPeers $Kind
 Assert-QA (($before|ConvertTo-Json -Depth 10 -Compress) -ceq ($after|ConvertTo-Json -Depth 10 -Compress)) 'actual stable full updater modal'
 $id=if($Kind -ceq 'confirm'){'UpdateQaConfirm'}else{'UpdateQaDownload'}
 $d=Find-OwnedUniqueId $id;$b=Inspector-Button $d $Button $true;$p=Owned-HeldPeerProof $b
 Assert-QA (@($after|Where-Object {$_.runtimeId -ceq $p.runtimeId -and $_.type -ceq 'ControlType.Button' -and $_.name -ceq $Button}).Count -eq 1) 'actual same visible update decision'
 Invoke-Owned $b $Button ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{op=$Op;kind=$Kind;label=$label;before=$before;after=$after;action=$p}
}
function UpdateQa-Toast([string]$Label,[string]$Expected,[long]$Sequence=0){
 $clock=[Diagnostics.Stopwatch]::StartNew()
 if($Sequence){
  $rows=@();$id='';$key='';$count=0;$start=0;$ok=$false
  try{
   do{
    $b=(Read-ObserverToast $clock).raw;$rows+=@($b)
    Assert-QA ($rows.Count -le 32 -and $b.elapsedMilliseconds -le 2200) 'blocked toast budget'
    $p=$null
    if($b.messages.Count){
     $p=$b.messages[0];Assert-QA ((!$id -or $id -ceq $p.runtimeId) -and (!$p.name -or $p.name -ceq $Expected)) 'blocked toast changed identity/text'
     $id=$p.runtimeId
    }else{Assert-QA (!$id) 'blocked toast identity lost'}
    if($null -ne $p -and $p.name -ceq $Expected -and !$p.offscreen -and $p.enabled){
     Require-VisibleShotPeer $p $b.frame;$k=$p|ConvertTo-Json -Compress
     if($key -cne $k){$key=$k;$count=1;$start=$b.elapsedMilliseconds}else{$count++}
     $ok=($count -ge 3 -and ($b.elapsedMilliseconds-$start) -ge 150)
    }else{Assert-QA ($count -eq 0) 'blocked toast readiness reversed'}
    if(!$ok){Start-Sleep -Milliseconds 75}
   }while(!$ok -and $clock.Elapsed.TotalMilliseconds -lt 2200)
   Assert-QA $ok 'blocked toast realization deadline'
  }finally{Write-NewUtf8 (Join-Path $EvidenceRoot 'update-blocked-settle.json') ([ordered]@{sequence=$Sequence;complete=$ok;rows=$rows}|ConvertTo-Json -Depth 10)}
 }else{$b=(Read-ObserverToast $clock).raw}
 Assert-QA ($b.messages.Count -eq 1 -and $b.messages[0].name -ceq $Expected -and -not $b.messages[0].offscreen) 'actual updater toast missing or inaccurate'
 $p=$b.messages[0];Require-VisibleShotPeer $p $b.frame;Save-Shot $Label @($p)
 $a=(Read-ObserverToast $clock).raw
 Assert-QA (($a.messages|ConvertTo-Json -Compress) -ceq ($b.messages|ConvertTo-Json -Compress) -and ($a.frame|ConvertTo-Json -Compress) -ceq ($b.frame|ConvertTo-Json -Compress)) 'actual updater toast changed across full screenshot'
 return [ordered]@{label=$Label;before=$b;after=$a}
}
function UpdateQa-Clear([string]$Expected){
 $clock=[Diagnostics.Stopwatch]::StartNew();$f=Read-ObserverToast $clock;$b=$f.raw;$action='AlreadyClear'
 if(-not(Observer-ToastClear $b)){
  Assert-QA ($b.messages.Count -eq 1 -and $b.messages[0].name -ceq $Expected) 'unexpected updater toast'
  if($b.dismiss.Count -eq 1 -and $b.dismiss[0].enabled -and -not $b.dismiss[0].offscreen -and $b.dismiss[0].name -ceq '关闭提示'){
   Require-VisibleShotPeer $b.dismiss[0] $b.frame
   Invoke-Owned $f.element '关闭提示' ([System.Windows.Automation.ControlType]::Button);$action='InvokeDismiss'
  }else{$action='WaitClear'}
 }
 do{$a=(Read-ObserverToast $clock).raw;if(-not(Observer-ToastClear $a)){Start-Sleep -Milliseconds 65}}while(-not(Observer-ToastClear $a)-and $clock.ElapsedMilliseconds -lt 2200)
 Assert-QA ((Observer-ToastClear $a) -and $a.elapsedMilliseconds -le 2300) 'actual updater toast clear'
 return [ordered]@{before=$b;after=$a;action=$action;expected=$Expected}
}
function UpdateQa-RequireNotice($R,[int]$Op,[string]$Message,[string]$Kind){
 $n=$R.rendered
 if(-not $Message){Assert-QA ($null -eq $n) 'actual empty updater has no rendered notice';return}
 $keys=@('op','sequence','beginSequence','text','kind','brush','visible','hitTest','scheduled','repeating','intervalMs')
 Assert-QA ($null -ne $n -and @($n.PSObject.Properties.Name).Count -eq $keys.Count -and @($keys|Where-Object {$_ -cnotin $n.PSObject.Properties.Name}).Count -eq 0) 'actual rendered updater exact schema'
 $brush=if($Kind -ceq 'Warning'){'#FFE8C77A'}else{'#FFE6B2A8'};$ms=if($Kind -ceq 'Warning'){9000}else{5000}
 Assert-QA (($n.op -is [int] -or $n.op -is [long]) -and $n.op -eq $Op -and ($n.sequence -is [int] -or $n.sequence -is [long]) -and ($n.beginSequence -is [int] -or $n.beginSequence -is [long]) -and $n.sequence -gt $n.beginSequence -and $n.beginSequence -ge 0 -and $n.text -ceq $Message -and $n.kind -ceq $Kind -and $n.brush -ceq $brush -and $n.visible -is [bool] -and $n.visible -and $n.hitTest -is [bool] -and $n.hitTest -and $n.scheduled -is [bool] -and $n.scheduled -and $n.repeating -is [bool] -and -not $n.repeating -and ($n.intervalMs -is [int] -or $n.intervalMs -is [long]) -and $n.intervalMs -eq $ms) 'actual applied updater brush/visibility/timer/kind'
}
function UpdateQa-Result([int]$Op,[string]$Message,[string]$Kind){
 $r=Read-CaseJson ('update-result-'+$Op) 10
 Assert-QA ($r.op -eq $Op -and $r.message -ceq $Message -and $r.enabled -eq $true -and $r.inFlight -eq $false -and $r.stage -eq ($Op -eq 7) -and $r.unconfirmed -eq ($Op -eq 7)) 'actual completed updater state'
 if($Message){Assert-QA ($r.messageKind -ceq $Kind) 'actual result severity'}
 UpdateQa-RequireNotice $r $Op $Message $Kind
 return $r
}
function UpdateInstaller-Case {
 $armed=Read-CaseJson 'update-armed' 10;Assert-QA ($armed.enabled -eq $true -and $armed.actualInstall -eq $false) 'actual fresh auto update policy'
 Navigate-Owned Nav3
 $toggles=@(UpdateQa-Toggle $false)
 Write-NewUtf8 (Join-Path $CaseRoot 'update-autoskip.request') 'update-autoskip'
 $skip=Read-CaseJson 'update-auto-skipped' 8
 Assert-QA ($skip.op -eq 0 -and $skip.reason -ceq 'automatic-disabled' -and $skip.counts.feeds -eq 0 -and $skip.counts.launchAttempts -eq 0) 'actual disabled automatic check made no request'
 $toggles+=@(UpdateQa-Toggle $true)
 Write-NewUtf8 (Join-Path $CaseRoot 'update-autostart.request') 'update-autostart'
 $heldAuto=Read-CaseJson 'update-http-held-1' 7
 $autoBusy=UpdateQa-Busy 'update-auto-held'
 $toggles+=@(UpdateQa-Toggle $false)
 $results=@(UpdateQa-Result 1 '' '')
 $actions=@();$modals=@();$held=@();$busy=@();$toasts=@();$clears=@()
 $messages=@('','','','已取消下载','安装程序已退出。请从开始菜单重新打开 Weave，确认当前版本。','安装未报告成功，可能已取消或失败。请按安装程序提示处理后重试。','已取消安装','安装程序可能仍在运行，尚未确认结束。请先处理已打开的安装程序，结束后重新打开 Weave。')
 for($i=2;$i -le 7;$i++){
  $a=UpdateQa-Manual $true;$actions+=@($a.peer);Invoke-Owned $a.element '检查更新' ([System.Windows.Automation.ControlType]::Button)
  $choice=if($i -eq 2){'稍后'}else{'下载并安装'}
  $modals+=@(UpdateQa-ModalAction $i 'confirm' $choice)
  if($i -eq 3){
   $h=Read-CaseJson 'update-http-held-3' 7;$held+=@($h)
   $modals+=@(UpdateQa-ModalAction $i 'download' '取消下载')
  }
  if($i -in 4,5,7){
   $h=Read-CaseJson ('update-wait-held-'+$i) 10;$held+=@($h)
   $busy+=@(UpdateQa-Busy ('update-wait-'+$i))
   $sig='update-release-'+$i;Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  }
  $kind=if($i -in 5,7){'Warning'}else{'Info'}
  $results+=@(UpdateQa-Result $i $messages[$i] $kind)
  if($messages[$i]){
   $toasts+=@(UpdateQa-Toast ('update-feedback-'+$i) $messages[$i])
   $clears+=@(UpdateQa-Clear $messages[$i])
  }
 }
 $a=UpdateQa-Manual $true;$actions+=@($a.peer);Invoke-Owned $a.element '检查更新' ([System.Windows.Automation.ControlType]::Button)
 $blocked=Read-CaseJson 'update-blocked' 6
 Assert-QA ($blocked.reason -ceq 'unconfirmed' -and $blocked.unconfirmed -eq $true -and $blocked.message -ceq $messages[7] -and $blocked.counts.feeds -eq 7 -and $blocked.counts.launchAttempts -eq 4) 'actual reentry blocked without feed or launch'
 Assert-QA ($blocked.rendered.sequence -gt $results[-1].rendered.sequence) 'fresh blocked notice'
 $toasts+=@(UpdateQa-Toast 'update-blocked-feedback' $messages[7] $blocked.rendered.sequence)
 $clears+=@(UpdateQa-Clear $messages[7])
 Write-NewUtf8 (Join-Path $CaseRoot 'update-finish.request') 'update-finish'
 $complete=Read-CaseJson 'update-complete' 8
 Assert-QA ($complete.closedOnly -eq $true -and $complete.counts.op -eq 7 -and $complete.counts.feeds -eq 7 -and $complete.counts.packages -eq 5 -and $complete.counts.feedCanceled -eq 1 -and $complete.counts.packageCanceled -eq 1 -and $complete.counts.verified -eq 4 -and $complete.counts.launchAttempts -eq 4 -and $complete.counts.acquired -eq 3 -and $complete.counts.waits -eq 3 -and $complete.counts.exitReads -eq 2 -and $complete.counts.disposed -eq 3 -and $complete.counts.blocked -eq 1 -and $complete.forbidden -eq 0 -and $complete.requests -eq 0 -and $complete.traceFailures -eq 0) 'actual updater closed lifecycle'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'update-installer-checks.json') ([ordered]@{toggles=$toggles;skip=$skip;heldAuto=$heldAuto;autoBusy=$autoBusy;actions=$actions;modals=$modals;held=$held;busy=$busy;results=$results;toasts=$toasts;clears=$clears;blocked=$blocked}|ConvertTo-Json -Depth 24)
}
function UpdateQa-PostClose {
 # Only after actual owned App+Job drain. Export exact synthetic bytes' digest,
 # never an executable/ciphertext or an arbitrary path.
 $root=Canonical-RunnerPath (Join-Path $CaseRoot 'update-staging')
 $base=Get-Item -LiteralPath $root -Force
 Assert-QA ($base.PSIsContainer -and ($base.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) 'actual retained owned stage root'
 $dirs=@(Get-ChildItem -LiteralPath $root -Force)
 Assert-QA ($dirs.Count -eq 1 -and $dirs[0].PSIsContainer -and $dirs[0].Name -cmatch '^[0-9a-f]{32}$' -and ($dirs[0].Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) 'actual exact single retained stage'
 $dir=Canonical-RunnerPath $dirs[0].FullName;$files=@(Get-ChildItem -LiteralPath $dir -Force)
 Assert-QA ($files.Count -eq 1 -and $files[0].Name -ceq 'Weave-Setup.exe' -and -not $files[0].PSIsContainer -and $files[0].Length -eq 46 -and ($files[0].Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) 'actual exact non-executable synthetic stage'
 $raw=Read-BoundedRaw $files[0].FullName 46
 $sha=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant()
 Assert-QA ($sha -ceq 'b5a438a9c33f18b64a0bd647c7ea37843e0e38ab3a8fb01dc273f96d56aa80af') 'actual retained stage bytes changed'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'post-close-retained-update.json') ([ordered]@{actualJobDrain=$true;actualNormalExit=$true;synthetic=$true;stageCount=1;fileCount=1;basename='Weave-Setup.exe';bytes=46;sha256=$sha;actualInstallerRan=$false}|ConvertTo-Json -Depth 5)
}

function Dashboard-Shot([string]$Label,[string]$Id,[string]$Page,[string]$Text){
 $el=Find-OwnedUniqueId $Id
 $el=Ensure-HeldVisible $el $Id $true
 $peer=Visible-PeerAtProbe $el $Page $false
 Assert-QA ($peer.type -ceq 'ControlType.Text' -and $peer.name.Replace("`r`n","`n") -ceq $Text.Replace("`r`n","`n")) 'Actual dashboard text differs'
 Save-Shot $Label @($peer)
 return $peer
}
function Dashboard-Home([string]$Stage,[string]$Kind){
 $a=Read-CaseJson ('dashboard-'+$Stage) 8
 Assert-QA ($a.source -ceq 'Applied' -and $a.kind -ceq $Kind -and $a.stage -ceq $Stage -and
  $a.title.Length -gt 0 -and $a.eyebrow -ceq $(if($Kind -ceq 'Fixed'){'Applied default exit · fixed-chain'}else{'Applied default exit · AUTO · QA Good'})) 'Actual applied exit changed with draft'
 $title=Dashboard-Shot ('dashboard-'+$Stage+'-title') 'DashboardQaTitle' 'Nav0' $a.title
 $eyebrow=Dashboard-Shot ('dashboard-'+$Stage+'-eyebrow') 'DashboardQaEyebrow' 'Nav0' $a.eyebrow
 $latency=$null;$visibleLatencyCount=$null
 if($Kind -ceq 'Fixed'){
  Assert-QA ($a.latency -ceq '77 ms' -and $a.latencyVisibility -ceq 'Visible' -and $a.nodeId -ceq $a.slowId -and $a.latencyHelp -ceq 'Last recorded node test, not live connection latency.') 'Actual fixed applied historical evidence'
  $latency=Dashboard-Shot ('dashboard-'+$Stage+'-latency') 'DashboardQaLatency' 'Nav0' '77 ms'
 }else{
  Assert-QA ($a.title -ceq 'Auto' -and $null -eq $a.nodeId -and $a.latency -ceq '' -and $a.latencyVisibility -ceq 'Collapsed' -and $null -eq $a.latencyHelp) 'Applied Auto incorrectly presents historical/live delay'
  $visible=@(foreach($el in $script:w.FindAll($Depth,$allCondition)){Require-Owned $el;if($el.Current.AutomationId -ceq 'DashboardQaLatency' -and -not $el.Current.IsOffscreen){Owned-HeldPeerProof $el}})
  $visibleLatencyCount=$visible.Count
  Assert-QA ($visibleLatencyCount -eq 0) 'Actual applied Auto latency UIA visible'
 }
 return [ordered]@{stage=$Stage;actual=$a;title=$title;eyebrow=$eyebrow;latency=$latency;visibleLatencyCount=$visibleLatencyCount}
}
function Dashboard-Select([string]$Id){
 $el=Find-OwnedUniqueId $Id;$el=Ensure-HeldVisible $el $Id $true
 $peer=Visible-PeerAtProbe $el 'Nav0' $false;$s=$null
 Assert-QA ($peer.enabled -and $el.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$s)) 'Actual quick choice unavailable'
 $pat=[System.Windows.Automation.SelectionItemPattern]$s
 $owner=$pat.Current.SelectionContainer;Require-Owned $owner
 $list=Find-OwnedUniqueId 'TypedQaQuickNodes';Require-Owned $list
 Assert-QA (($owner.GetRuntimeId() -join ':') -ceq ($list.GetRuntimeId() -join ':') -and -not $pat.Current.IsSelected) 'Actual draft choice ownership/initial choice'
 $beforeOwner=Owned-HeldPeerProof $owner
 $pat.Select()
 $selected=$pat.Current.IsSelected;$postOwner=$pat.Current.SelectionContainer;Require-Owned $postOwner
 $post=Owned-HeldPeerProof $el;$afterOwner=Owned-HeldPeerProof $postOwner
 Assert-QA ($selected -and $post.runtimeId -ceq $peer.runtimeId -and $afterOwner.runtimeId -ceq $beforeOwner.runtimeId) 'Actual quick option did not select on same owner'
 return [ordered]@{peer=$peer;owner=$beforeOwner;post=$post;postOwner=$afterOwner;selected=$selected}
}
function Dashboard-ReadAction {
 $b=Find-OwnedUniqueId 'ReadAutomaticMember';$b=Ensure-HeldVisible $b 'ReadAutomaticMember' $true
 $peer=Visible-PeerAtProbe $b 'Nav4' $false
 Invoke-Owned $b 'View automatic exit' ([System.Windows.Automation.ControlType]::Button)
 return $peer
}
function Dashboard-Result([int]$Op){
 $a=Read-CaseJson ('dashboard-result-'+$Op) 8
 $expected=switch($Op){
  0{'Connect using a default automatic group to read its current member.'}
  1{'Default automatic group member at read time: QA Good / fixed-chain · HTTP'}
  2{'The connection changed. Read the automatic exit again.'}
  3{'The connection changed. Read the automatic exit again.'}
  4{'Cannot verify the default automatic group member. An older service or core may not support this read. No speed test or node switch was performed.'}
  5{'Default automatic group member at read time: QA Good / fixed-main · HTTP'}
 }
 Assert-QA ($a.op -eq $Op -and $a.result -ceq $expected -and $a.tooltip -ceq $expected -and $a.readEnabled -eq $true -and $a.busy -eq $false -and $a.resultVisible -ceq 'Visible') 'Actual completed automatic member result'
 $peer=Dashboard-Shot ('dashboard-read-'+$Op) 'AutomaticMemberResult' 'Nav4' $expected
 $help=$null;$visibleHelpCount=$null
 if($Op -in 1,5){
  Assert-QA ($a.helpVisible -ceq 'Visible' -and $a.help -cmatch '^Read at · .+\nThis is a local selection snapshot, not proof of every traffic route or node reachability\. Automatic selection may change afterward\.$') 'Actual automatic member scope/time'
  $help=Dashboard-Shot ('dashboard-help-'+$Op) 'AutomaticMemberHelp' 'Nav4' $a.help
 }else{
  Assert-QA ($a.help -ceq '' -and $a.helpVisible -ceq 'Collapsed' -and $null -eq $a.member) 'Actual stale/unknown member leaked'
  $visible=@(foreach($el in $script:w.FindAll($Depth,$allCondition)){Require-Owned $el;if($el.Current.AutomationId -ceq 'AutomaticMemberHelp' -and -not $el.Current.IsOffscreen){Owned-HeldPeerProof $el}})
  $visibleHelpCount=$visible.Count
  Assert-QA ($visibleHelpCount -eq 0) 'Actual stale/unknown help still visible'
 }
 return [ordered]@{actual=$a;peer=$peer;help=$help;visibleHelpCount=$visibleHelpCount}
}
function Dashboard-Case {
 Navigate-Owned 'Nav0';$fixed=Dashboard-Home 'fixed' 'Fixed';$autoChoice=Dashboard-Select 'DashboardQaAutoChoice'
 Write-NewUtf8 (Join-Path $CaseRoot 'dashboard-draft-auto.request') 'dashboard-draft-auto'
 $fixedDraft=Dashboard-Home 'fixed-draft-auto' 'Fixed'
 Navigate-Owned 'Nav4';$a0=Dashboard-ReadAction;$r0=Dashboard-Result 0
 Write-NewUtf8 (Join-Path $CaseRoot 'dashboard-apply-auto.request') 'dashboard-apply-auto'
 Navigate-Owned 'Nav0';$automatic=Dashboard-Home 'automatic' 'Automatic';$fixedChoice=Dashboard-Select 'DashboardQaFixedMain'
 Write-NewUtf8 (Join-Path $CaseRoot 'dashboard-draft-fixed.request') 'dashboard-draft-fixed'
 $autoDraft=Dashboard-Home 'automatic-draft-fixed' 'Automatic'
 Navigate-Owned 'Nav4';$actions=@($a0);$results=@($r0);$held=@()
 for($i=1;$i -le 5;$i++){
  $actions+=@(Dashboard-ReadAction)
  if($i -in 2,3){
   $h=Read-CaseJson ('dashboard-held-'+$i) 3
   $signal=if($i -eq 2){'dashboard-revise'}else{'dashboard-replace'}
   $tick=[Diagnostics.Stopwatch]::GetTimestamp()
   Assert-QA ($h.op -eq $i -and $h.callerCancelled -eq $false -and $h.frequency -eq $ready.frequency -and $tick -ge $h.begin -and ($tick-$h.begin)*1000.0/$h.frequency -lt 2000) 'Real held automatic request before controller deadline'
   Write-NewUtf8 (Join-Path $CaseRoot ($signal+'.request')) $signal
   $held+=@([ordered]@{actual=$h;triggerTick=$tick;signal=$signal})
  }
  $results+=@(Dashboard-Result $i)
 }
 Write-NewUtf8 (Join-Path $CaseRoot 'dashboard-finish.request') 'dashboard-finish'
 $complete=Read-CaseJson 'dashboard-complete' 8
 Assert-QA ($complete.closedTransportOnly -eq $true -and $complete.counts.generation -eq 3 -and $complete.counts.reads -eq 5 -and $complete.counts.gets -eq 7 -and $complete.counts.active -eq 0 -and $complete.counts.cancelled -eq 2 -and $complete.counts.returned -eq 3 -and $complete.forbidden -eq 0 -and $complete.requests -eq 0 -and $complete.traceFailures -eq 0) 'Actual closed automatic read matrix'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'dashboard-auto-checks.json') ([ordered]@{homes=@($fixed,$fixedDraft,$automatic,$autoDraft);choices=@($autoChoice,$fixedChoice);actions=$actions;results=$results;held=$held}|ConvertTo-Json -Depth 24)
}

function CameraQa-PageAction([string]$Id,[string]$Name,[string]$Page){
 $e=Find-Id $Id;$e=Ensure-HeldVisible $e $Id $true
 $peer=Visible-PeerAtProbe $e $Page $false
 Invoke-Owned $e $Name ([System.Windows.Automation.ControlType]::Button)
 return $peer
}
function CameraQa-Modal([string]$Id,[string]$Title){
 $d=Find-OwnedUniqueId $Id;Require-Owned $d
 Assert-QA ($d.Current.ControlType -eq [System.Windows.Automation.ControlType]::Window -and $d.Current.Name -ceq $Title -and -not $d.Current.IsOffscreen) 'actual exact camera/privacy modal'
 return $d
}
function CameraQa-VisibleText($Modal,[string]$Text){
 $matches=@(foreach($e in $Modal.FindAll($Depth,$allCondition)){
  Require-Owned $e
  if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and $e.Current.Name -ceq $Text -and -not $e.Current.IsOffscreen){$e}
 })
 Assert-QA ($matches.Count -eq 1) 'actual unique visible full privacy/camera semantic text'
 return $matches[0]
}
function CameraQa-InModal($Modal,$Peers){
 $d=Owned-HeldPeerProof $Modal
 Assert-QA (@($Peers.runtimeId|Sort-Object -Unique).Count -eq $Peers.Count -and $d.runtimeId -ceq $Peers[0].runtimeId) 'actual modal distinct owner peer roster'
 foreach($e in $Peers){
  Require-VisibleShotPeer $e $script:heldInitialViewport.frame
  Assert-QA ($e.left -ge $d.left -and $e.top -ge $d.top -and $e.left+$e.width -le $d.left+$d.width -and $e.top+$e.height -le $d.top+$d.height) 'actual camera/privacy full peer inside modal bounds'
 }
}
function CameraQa-ModalPeers([string]$Kind){
 if($Kind -ceq 'camera'){
  $d=CameraQa-Modal CameraQaDialog 'Scan QR code'
  $preview=Find-Id CameraQaPreview $d;$help=Find-Id CameraQaHelp $d;$cancel=Inspector-Button $d 'Cancel' $true
  $p=@(foreach($e in @($d,$preview,$help,$cancel)){Owned-HeldPeerProof $e})
  Assert-QA ($p[1].type -ceq 'ControlType.Image' -and $p[1].name -ceq 'Synthetic camera preview' -and $p[2].type -ceq 'ControlType.Text' -and $p[2].name -ceq 'Point at a subscription or Weave transfer QR code. Images are processed locally, never saved or uploaded.') 'actual complete camera preview/help semantics'
 }elseif($Kind -ceq 'consent'){
  $d=CameraQa-Modal PrivacyQaConsent 'Start the browser privacy lab?'
  $help=CameraQa-VisibleText $d 'HTTPS exit checks contact ipify. WebRTC sends packets to Google / Cloudflare STUN servers and may reveal your direct public address. Fingerprint features are calculated locally, not uploaded. Results apply only to this built-in browser, not your regular browser.'
  $cancel=Inspector-Button $d 'Cancel' $true;$allow=Inspector-Button $d 'Allow this test' $true
  $p=@(foreach($e in @($d,$help,$cancel,$allow)){Owned-HeldPeerProof $e})
 }elseif($Kind -ceq 'browser'){
  $d=CameraQa-Modal PrivacyQaBrowser 'Browser privacy · Local lab'
  $body=Find-Id PrivacyQaHeldBody $d;$close=Inspector-Button $d 'Close and clear' $true
  $p=@(foreach($e in @($d,$body,$close)){Owned-HeldPeerProof $e})
  Assert-QA ($p[1].type -ceq 'ControlType.Text' -and $p[1].name -ceq 'Synthetic browser creation held') 'actual closed-browser placeholder not a real WebView result'
 }else{throw 'unknown camera/privacy modal kind'}
 CameraQa-InModal $d $p
 return ,$p
}
function CameraQa-ModalShot([string]$Kind,[string]$Label){
 $before=CameraQa-ModalPeers $Kind;Save-Shot $Label $before
 $after=CameraQa-ModalPeers $Kind
 Assert-QA (($before|ConvertTo-Json -Depth 9 -Compress) -ceq ($after|ConvertTo-Json -Depth 9 -Compress)) 'actual stable camera/privacy modal across full screenshot'
 return [ordered]@{kind=$Kind;label=$Label;before=$before;after=$after}
}
function CameraQa-Decision([string]$Id,[string]$Title,[string]$Name){
 $dlg=CameraQa-Modal $Id $Title;$b=Inspector-Button $dlg $Name $true;$peer=Owned-HeldPeerProof $b
 Invoke-Owned $b $Name ([System.Windows.Automation.ControlType]::Button)
 return $peer
}
function CameraQa-ReadValue([string]$Id){
 $e=Find-Id $Id;$e=Ensure-HeldVisible $e $Id $true
 $peer=Visible-PeerAtProbe $e '1' $false;$vp=$null
 Assert-QA ($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Edit -and $e.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$vp)) 'actual QR prefill ValuePattern'
 return [ordered]@{peer=$peer;value=([System.Windows.Automation.ValuePattern]$vp).Current.Value}
}
function CameraQa-Copy([int]$Ordinal,[string]$Fixed){
 Navigate-Owned Nav1;Select-Profile 'good'
 $row=Find-Id 'TypedQa-node-fixed-chain'
 $row=Ensure-HeldVisible $row 'TypedQa-node-fixed-chain' $true
 $peer=Visible-PeerAtProbe $row '1' $false;Require-Owned $row
 $sel=$null;Assert-QA ($row.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem -and $row.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'actual node context row selection item'
 ([System.Windows.Automation.SelectionItemPattern]$sel).Select()
 $list=Find-Id TypedQaNodes;$container=([System.Windows.Automation.SelectionItemPattern]$sel).Current.SelectionContainer;Require-Owned $container
 Assert-QA (([System.Windows.Automation.SelectionItemPattern]$sel).Current.IsSelected -and ($container.GetRuntimeId() -join ':') -ceq ($list.GetRuntimeId() -join ':')) 'actual selected context target belongs to owned nodes list'
 $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null;$row.SetFocus()
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'own HWND required for actual node context key'
 $focused=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focused
 $focusId=$focused.GetRuntimeId() -join ':'
 $fids=@($row.GetRuntimeId() -join ':')+@(foreach($e in $row.FindAll($Depth,$allCondition)){Require-Owned $e;$e.GetRuntimeId() -join ':'})
 Assert-QA ($fids -ccontains $focusId) 'actual keyboard focus belongs to selected node'
 [System.Windows.Forms.SendKeys]::SendWait('+{F10}')
 $item=Find-OwnedUniqueId CameraQaCopyNode
 $menu=Owned-HeldPeerProof $item;Require-VisibleShotPeer $menu $script:heldInitialViewport.frame
 Assert-QA ($menu.type -ceq 'ControlType.MenuItem' -and $menu.name -ceq 'Copy name' -and $menu.enabled -eq $true) 'actual owned node context Copy action'
 Save-Shot ('camera-copy-menu-'+$Ordinal) @($menu)
 Invoke-Owned $item 'Copy name' ([System.Windows.Automation.ControlType]::MenuItem)
 $result=Read-CaseJson ('camera-clipboard-'+$Ordinal) 6
 $want=if($Ordinal -eq 1){'Copied'}else{'Could not copy. Please try again.'}
 $message=Find-Id TypedQaMessage;$m=Owned-HeldPeerProof $message
 Assert-QA ($result.ordinal -eq $Ordinal -and $result.copied -eq ($Ordinal -eq 1) -and $result.fixedNode -ceq $Fixed -and $result.message -ceq $want -and $m.name -ceq $want) 'actual clipboard feedback matches exact ACK, no exit selection change'
 Save-Shot ('camera-copy-result-'+$Ordinal) @($m)
 return [ordered]@{row=$peer;container=($container.GetRuntimeId() -join ':');focusId=$focusId;focusRoster=$fids;menu=$menu;message=$m;result=$result}
}
function Camera-PrivacyCase($Ready){
 Navigate-Owned Nav5
 $open1=CameraQa-PageAction CameraQaShareScan 'Camera scan' '5'
 $null=Read-CaseJson 'camera-start-held' 7;$null=Read-CaseJson 'camera-preview-1' 7
 $camera1=CameraQa-ModalShot 'camera' 'camera-first'
 $cancel=CameraQa-Decision CameraQaDialog 'Scan QR code' 'Cancel'
 $held=Read-CaseJson 'camera-dispose-held' 7
 Assert-QA ($held.ordinal -eq 1 -and $held.callerCanceled -eq $true -and $held.counts.scannerDisposed -eq 0) 'actual first scan canceled before release'
 $blocked=CameraQa-PageAction CameraQaShareScan 'Camera scan' '5'
 $block=Read-CaseJson 'camera-blocked' 5
 Assert-QA ($block.ordinal -eq 1 -and $block.stillDisposing -eq $true -and $block.counts.cameraBegun -eq 1 -and $block.counts.scannerCreated -eq 1) 'actual no new scanner while disposal held'
 Write-NewUtf8 (Join-Path $CaseRoot 'camera-release-stale.request') 'camera-release-stale'
 $first=Read-CaseJson 'camera-ended-1' 7
 Assert-QA ($first.drained -eq $true -and $first.counts.foundAccepted -eq 0 -and $first.counts.scannerDisposed -eq 1) 'actual canceled scan callback and ownership drained'
 $open2=CameraQa-PageAction CameraQaShareScan 'Camera scan' '5'
 $null=Read-CaseJson 'camera-fresh-started' 7;$null=Read-CaseJson 'camera-preview-2' 7
 $camera2=CameraQa-ModalShot 'camera' 'camera-fresh'
 Write-NewUtf8 (Join-Path $CaseRoot 'camera-fresh-result.request') 'camera-fresh-result'
 $second=Read-CaseJson 'camera-ended-2' 7
 Assert-QA ($second.drained -eq $true -and $second.counts.foundAccepted -eq 1 -and $second.counts.scannerDisposed -eq 2) 'actual fresh opened owner accepted only after disposal'
 $prefill=CameraQa-ReadValue CameraQaUrl
 Assert-QA ($prefill.value -ceq 'https://camera-qa.invalid/fresh') 'actual fresh QR prefilled, no import'
 Save-Shot 'camera-qr-prefill' @($prefill.peer)
 $prefillAfter=CameraQa-ReadValue CameraQaUrl
 Assert-QA ($prefillAfter.value -ceq $prefill.value -and $prefillAfter.peer.runtimeId -ceq $prefill.peer.runtimeId) 'actual same QR prefill after optical capture'
 $clearQr=Recheck-ClearMessage 'Subscription link recognized. Review it, then select Import link.'
 $fixed=$Ready.view.fixedNode
 Assert-QA ($fixed -is [string] -and $fixed) 'actual initial fixed exit identity'
 $copy1=CameraQa-Copy 1 $fixed
 $clearFirst=Recheck-ClearMessage 'Copied'
 $copy2=CameraQa-Copy 2 $fixed
 $clearSecond=Recheck-ClearMessage 'Could not copy. Please try again.'
 Write-NewUtf8 (Join-Path $CaseRoot 'privacy-arm.request') 'privacy-arm'
 $privacyArmed=Read-CaseJson 'privacy-armed' 7
 Assert-QA ($privacyArmed.port -eq 1 -and $privacyArmed.frequency -eq $Ready.frequency) 'actual no-transport privacy endpoint'
 Navigate-Owned Nav4
 $privacyOpen1=CameraQa-PageAction PrivacyQaBrowserOpen 'WebRTC / Fingerprint' '4'
 $consent1=CameraQa-ModalShot 'consent' 'privacy-consent-denied'
 $deny1=CameraQa-Decision PrivacyQaConsent 'Start the browser privacy lab?' 'Cancel'
 $closed1=Read-CaseJson 'privacy-closed-1' 6
 Assert-QA ($closed1.retired -eq $true -and $closed1.inactive -eq $true -and $closed1.counts.browserCreated -eq 0) 'actual consent denial no browser'
 $privacyOpen2=CameraQa-PageAction PrivacyQaBrowserOpen 'WebRTC / Fingerprint' '4'
 $consent2=CameraQa-ModalShot 'consent' 'privacy-consent-granted'
 $allow=CameraQa-Decision PrivacyQaConsent 'Start the browser privacy lab?' 'Allow this test'
 $browserHeld=Read-CaseJson 'privacy-browser-held' 8
 $browser=CameraQa-ModalShot 'browser' 'privacy-browser-held'
 Write-NewUtf8 (Join-Path $CaseRoot 'privacy-retire.request') 'privacy-retire'
 $closed2=Read-CaseJson 'privacy-closed-2' 8
 Assert-QA ($closed2.retired -eq $true -and $closed2.inactive -eq $true -and $closed2.counts.browserCreated -eq 1 -and $closed2.counts.browserNavigation -eq 0 -and $closed2.counts.browserContinued -eq 1) 'actual stale creation cannot navigate'
 $privacyOpen3=CameraQa-PageAction PrivacyQaBrowserOpen 'WebRTC / Fingerprint' '4'
 $consent3=CameraQa-ModalShot 'consent' 'privacy-consent-reopened'
 $deny3=CameraQa-Decision PrivacyQaConsent 'Start the browser privacy lab?' 'Cancel'
 $closed3=Read-CaseJson 'privacy-closed-3' 6
 Write-NewUtf8 (Join-Path $CaseRoot 'camera-privacy-finish.request') 'camera-privacy-finish'
 $complete=Read-CaseJson 'camera-privacy-complete' 6
 Assert-QA ($complete.closedPlatformOnly -eq $true -and $complete.forbidden -eq 0 -and $complete.requests -eq 0 -and $complete.traceFailures -eq 0 -and $complete.counts.cameraBegun -eq 2 -and $complete.counts.copies -eq 2 -and $complete.counts.privacyClosed -eq 3 -and $complete.counts.browserNavigation -eq 0) 'actual closed camera clipboard privacy complete'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'camera-privacy-checks.json') ([ordered]@{cameraActions=@($open1,$blocked,$open2);cameraShots=@($camera1,$camera2);cancel=$cancel;prefill=$prefill;prefillAfter=$prefillAfter;clears=@($clearQr,$clearFirst,$clearSecond);copies=@($copy1,$copy2);privacyActions=@($privacyOpen1,$privacyOpen2,$privacyOpen3);privacyShots=@($consent1,$consent2,$browser,$consent3);decisions=@($deny1,$allow,$deny3)}|ConvertTo-Json -Depth 20)
}

function Feature-Stages {
 switch -CaseSensitive ($Mode){
  'failed-retry' {return @('first-failure','hidden-retry','stale-offer','new-failure','recover')}
  'history-owner' {return @('probe-good','switch-bad','probe-bad','held-supersede','obsolete-blocked','reconnect-probe','delete-bad')}
  'connection-draft' {return @('dirty-domain','missing-chain','save-fault','unconfirmed-stop','late-draft','valid')}
  'batch-delete' {return @('referenced','review-cancel','stale-review','locked-vault','acknowledged-observer')}
  'receive-owner' {return @('held-old','preview-new','discard','preview-final','confirm-final')}
  'import-ingress' {return @('form-anonymous','paste-distinct','paste-repeat','named-first','named-update','invitation','editable-paste')}
  'navigation-visits' {return @('seed-routes','seed-settings','rapid-switch','return-routes','return-settings','return-library')}
  {$_ -cin $featureReopen} {return @('fresh-reopen')}
  default {throw 'Unexpected feature mode'}
 }
}
function Feature-Button([string]$Id,[string]$Name,[bool]$PageScroll=$true){
 $e=Find-OwnedUniqueId $Id
 if($PageScroll){$e=Ensure-HeldVisible $e $Id $true}
 Require-Owned $e
 $peer=Peer-Proof $e
 Invoke-Owned $e $Name ([System.Windows.Automation.ControlType]::Button)
 return $peer
}
function Feature-RowSelection([string[]]$Tags){
 Navigate-Owned Nav1
 Select-Profile $Tags[0]
 $list=Find-Id TypedQaList
 $sp=$null;Assert-QA ($list.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$sp)) 'Actual library selection'
 $rids=@()
 foreach($tag in $Tags){
  $e=Find-Id ('TypedQa-'+$tag);Require-Owned $e
  $sel=$null;Assert-QA ($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem -and $e.Current.IsEnabled -and -not $e.Current.IsOffscreen -and $e.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'Actual distinct library row selection'
  $p=[System.Windows.Automation.SelectionItemPattern]$sel
  Require-Owned $p.Current.SelectionContainer
  Assert-QA (($p.Current.SelectionContainer.GetRuntimeId()-join ':') -ceq ($list.GetRuntimeId()-join ':')) 'Actual library row container'
  if(-not $p.Current.IsSelected){$p.AddToSelection()}
  Assert-QA $p.Current.IsSelected 'Selected actual library row'
  $rids+=@($e.GetRuntimeId()-join ':')
 }
 $peers=@(foreach($item in ([System.Windows.Automation.SelectionPattern]$sp).Current.GetSelection()){Require-Owned $item;Peer-Proof $item})
 Assert-QA ($peers.Count -eq $Tags.Count -and @($peers|Where-Object {$_.runtimeId -cnotin $rids}).Count -eq 0 -and @($rids|Select-Object -Unique).Count -eq $Tags.Count) 'Exact selected library row set'
 return ,$peers
}
function Feature-Delete([string]$Signal,[string[]]$Tags,[bool]$Confirm,[bool]$Inject){
 $selected=Feature-RowSelection $Tags
 $tools=Find-Id TypedQaTools
 Invoke-Owned $tools (Local 'Subscription tools' '订阅工具') ([System.Windows.Automation.ControlType]::Button)
 $item=Find-OwnedUniqueId FeatureDelete
 Invoke-Owned $item (Local 'Delete' '删除') ([System.Windows.Automation.ControlType]::MenuItem)
 $dialog=Find-OwnedUniqueId FeatureDeleteDialog;Require-Owned $dialog
 $names=@($selected|ForEach-Object {$_.name})
 $title=if($Tags.Count -eq 1){Local 'Delete subscription?' '删除订阅？'}else{Local 'Delete 2 subscriptions?' '删除 2 份订阅？'}
 $body=if($Tags.Count -eq 1){Local 'Remove “QA Bad” and its encrypted contents from this device.' '将从本机删除“QA Bad”及其加密内容。'}else{Local '2 subscriptions and their encrypted contents will be deleted from this device.' '将从本机删除 2 份订阅及其加密内容。'}
 $titleRows=@(foreach($x in $dialog.FindAll($Depth,[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$title))){Require-Owned $x;if($x.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $x.Current.IsOffscreen){Peer-Proof $x}})
 $bodyRows=@(foreach($x in $dialog.FindAll($Depth,[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$body))){Require-Owned $x;if($x.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $x.Current.IsOffscreen){Peer-Proof $x}})
 Assert-QA ($titleRows.Count -eq 1 -and $bodyRows.Count -eq 1 -and $titleRows[0].runtimeId -cne $bodyRows[0].runtimeId) 'Unique visible actual delete review title and body'
 $decision=if($Confirm){Local 'Delete' '删除'}else{Local 'Cancel' '取消'}
 $button=Route-ModalButton $dialog $decision
 $decisionPeer=Peer-Proof $button
 Save-Shot ($Signal+'-review') @($titleRows[0],$bodyRows[0],$decisionPeer)
 if($Inject){
  Write-NewUtf8 (Join-Path $CaseRoot ($Signal+'.inject')) ($Signal+'-inject')
  $null=Read-CaseJson ($Signal+'-injected') 8
 }
 Invoke-Owned $button $decision ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{selected=$selected;title=$titleRows[0];body=$bodyRows[0];decision=$decisionPeer;confirm=$Confirm}
}
# Exact actual V16 proven owned current-selected paste focus helper; no diagnostic state.
$pasteFocusHelper=Join-Path $PSScriptRoot 'Test-ImportPasteFocus.Helpers.ps1'
$pasteFocusInfo=Get-Item -LiteralPath $pasteFocusHelper -Force
Assert-OwnedSafety (-not $pasteFocusInfo.PSIsContainer -and ($pasteFocusInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $pasteFocusInfo.Length -eq 10862 -and $pasteFocusInfo.Length -le 256KB -and (Get-FileHash -LiteralPath $pasteFocusHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq '4a9fdd4309acac8dd31179fa335787cfa1d1797f063a98443195ae1ee3ffc422') 'actual exact import paste focus helper mismatch'
. $pasteFocusHelper

function Feature-ImportForm([string]$Name,[string]$Text,$Armed){
 $open=Feature-EnsureImportOpen $Armed
 $null=Share-Expand FeaturePasteExpander
 $n=Network-SetInput FeatureImportName $Name
 $t=Network-SetInput FeatureImportText $Text
 $b=Feature-Button FeatureImportButton (Local 'Import text' '导入粘贴内容')
 return [ordered]@{name=$n;text=$t;button=$b;formOpen=$open}
}
function Feature-ExpandRouteForScroll {
 $e=Find-OwnedUniqueId TypedQaDomainExpander
 $e=Ensure-HeldVisible $e TypedQaDomainExpander $true;Require-Owned $e
 Assert-QA ($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Button -and $e.Current.Name -ceq (Local 'Custom domain / IP rules' '自订域名 / IP 规则') -and $e.Current.IsEnabled -and -not $e.Current.IsOffscreen) 'Exact owned visible domain expander for route navigation fixture'
 $peer=Visible-PeerAtProbe $e '2' $false
 $pat=$null;Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$pat)) 'Exact domain expander pattern'
 $p=[System.Windows.Automation.ExpandCollapsePattern]$pat
 $before=[string]$p.Current.ExpandCollapseState
 Assert-QA ($before -cin @('Collapsed','Expanded')) 'Exact actual domain initial expansion state'
 if($before -ceq 'Collapsed'){$p.Expand()}
 Require-Owned $e
 $after=[string]$p.Current.ExpandCollapseState
 Assert-QA ($after -ceq 'Expanded' -and ((Peer-Proof $e).runtimeId -ceq $peer.runtimeId)) 'Actual same owned route expander expanded'
 return [ordered]@{peer=$peer;before=$before;after=$after}
}
function Feature-SetNavScroll([string]$Id,[double]$Percent){
 Assert-QA (($Id -ceq 'Nav2' -and $Percent -eq 60) -or ($Id -ceq 'Nav3' -and $Percent -eq 40)) 'Exact existing two navigation seed stages'
 Navigate-Owned $Id
 $expanded=$null
 if($Id -ceq 'Nav2'){$expanded=Feature-ExpandRouteForScroll}
 $e=Find-OwnedUniqueId TypedQaScroll;Require-Owned $e
 $sp=$null;Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$sp)) 'Actual page scroll pattern'
 $p=[System.Windows.Automation.ScrollPattern]$sp
 # Real ScrollViewer layout can settle after the actual Expander opens.
 # Share the exact existing two-second scroll-settlement budget, never
 # fabricate a nonzero span or scroll pct and never change the window.
 $clock=[Diagnostics.Stopwatch]::StartNew()
 while(-not $p.Current.VerticallyScrollable -and $clock.ElapsedMilliseconds -lt 2000){Start-Sleep -Milliseconds 70;Require-Owned $e}
 $pane=Peer-Proof $e
 $before=$p.Current.VerticalScrollPercent
 $pre=[ordered]@{stage=if($Id -ceq 'Nav2'){'seed-routes'}else{'seed-settings'};pane=$pane;requested=$Percent;scrollable=[bool]$p.Current.VerticallyScrollable;observedBefore=$before;expansion=$expanded}
 # Preserve the actual adverse/success seed observation before the original predicate.
 Write-NewUtf8 (Join-Path $EvidenceRoot ('feature-nav-'+$pre.stage+'-preflight.json')) ($pre|ConvertTo-Json -Depth 18)
 Assert-QA ($p.Current.VerticallyScrollable -and $Percent -gt 0 -and $Percent -lt 100 -and $pane.type -ceq 'ControlType.Pane' -and $pane.enabled -and -not $pane.offscreen -and (Actual-HeldRect $pane) -and ($null -eq $expanded -or $expanded.peer.viewportProof.probeRow.pane.runtimeId -ceq $pane.runtimeId) -and (Actual-HeldNumber $before) -and $before -ge 0 -and $before -le 100 -and $clock.ElapsedMilliseconds -lt 2000) 'Real nontrivial scroll required'
 $p.SetScrollPercent(-1,$Percent)
 do{Start-Sleep -Milliseconds 70;$value=$p.Current.VerticalScrollPercent}while([math]::Abs($value-$Percent) -gt 1 -and $clock.ElapsedMilliseconds -lt 2000)
 $actual=Peer-Proof $e
 Assert-QA ([math]::Abs($value-$Percent) -le 1 -and $p.Current.VerticallyScrollable -and $actual.runtimeId -ceq $pane.runtimeId -and $actual.enabled -and -not $actual.offscreen) 'Actual scroll percent did not settle'
 return [ordered]@{pane=$actual;requested=$Percent;observed=$value;preflight=$pre}
}
function Feature-ReadNavScroll {
 $e=Find-OwnedUniqueId TypedQaScroll;Require-Owned $e
 $sp=$null;Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$sp)) 'Actual page scroll pattern on return'
 $p=[System.Windows.Automation.ScrollPattern]$sp
 return [ordered]@{pane=Peer-Proof $e;observed=$p.Current.VerticalScrollPercent;scrollable=[bool]$p.Current.VerticallyScrollable}
}
function Feature-SelectExit([string]$Name,[string]$Tag){
 Navigate-Owned Nav0
 $r=Feature-SelectCombo TypedQaExitSubscription $Name
 Navigate-Owned Nav1
 Select-Profile $Tag
 return $r
}
function Feature-SetToggle([string]$Id,[bool]$Want,[bool]$PageScroll=$true){
 $e=Find-OwnedUniqueId $Id;if($PageScroll){$e=Ensure-HeldVisible $e $Id $true};Require-Owned $e
 $p=$null;Assert-QA ($e.Current.IsEnabled -and $e.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern,[ref]$p)) 'Actual toggle pattern'
 $p=[System.Windows.Automation.TogglePattern]$p
 if(($p.Current.ToggleState -eq [System.Windows.Automation.ToggleState]::On) -ne $Want){$p.Toggle()}
 Assert-QA (($p.Current.ToggleState -eq [System.Windows.Automation.ToggleState]::On) -eq $Want) 'Actual toggled value'
 return [ordered]@{peer=Peer-Proof $e;on=$Want}
}
function Feature-CloseFlyout {
 $h=Own-Window
 [BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'Actual owned chain flyout Escape'
 [System.Windows.Forms.SendKeys]::SendWait('{ESC}')
 Start-Sleep -Milliseconds 120
}
function Feature-ReceiveInputs($Link,$Code){
 Navigate-Owned Nav5;$null=Share-Expand FeatureReceiveSection
 Share-SetSecret FeatureReceiveLink $Link;Share-SetSecret FeatureReceiveCode $Code
 Assert-QA ((Share-SecretValue FeatureReceiveLink) -ceq $Link -and (Share-SecretValue FeatureReceiveCode) -ceq $Code) 'Actual owned receive input matching'
 # Never retain raw link/code or UIA receipt containing either value.
 return [ordered]@{linkLength=$Link.Length;codeLength=$Code.Length}
}
function Feature-Case($Ready){
 $rows=[Collections.Generic.List[object]]::new();$ix=0;$prior=$Ready
 if($Mode -cin $featureReopen){foreach($key in @('subscriptions.bin','app-routes.bin','preferences.bin')){Assert-QA ($Ready.durable.hashes.$key -ceq $reopenHashes.$key) 'Exact drained fresh predecessor bytes'}}
 $anonA='proxies: [{name: anon-a, type: http, server: 192.0.2.11, port: 8041}]'
 $anonB='proxies: [{name: anon-b, type: http, server: 192.0.2.12, port: 8042}]'
 $namedA='proxies: [{name: named-node, type: http, server: 192.0.2.13, port: 8043}]'
 $namedB='proxies: [{name: named-node, type: http, server: 192.0.2.14, port: 8044}]'
 foreach($st in (Feature-Stages)){
  $ix++;$sig='feature-'+$ix+'-'+$st
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $armed=Read-CaseJson ($sig+'-armed') 15
  Assert-QA ($armed.stage -ceq $st -and $armed.ordinal -eq $ix) 'Actual feature stage identity'
  Require-Hashes $armed;Require-Layout $armed
  $action=$null;$anchor='Nav1'
  switch -CaseSensitive ($st){
   'first-failure' {Navigate-Owned Nav1;Refresh-Selected bad;$action=@{selected='bad'}}
   'hidden-retry' {Navigate-Owned Nav1;$filter=Network-SetInput FeatureSearch 'QA Good';$b=Feature-Button FeatureRetry (Local 'Retry only 1 failed subscriptions' '仅重试 1 份失败订阅');$action=@{filter=$filter;button=$b}}
   'stale-offer' {Navigate-Owned Nav1;$action=@{noCurrentOffer=$true}}
   'new-failure' {Navigate-Owned Nav1;$filter=Network-SetInput FeatureSearch '';Start-Sleep -Milliseconds 180;Refresh-Selected bad;$action=@{filter=$filter;selected='bad'}}
   'recover' {Navigate-Owned Nav1;$b=Feature-Button FeatureRetry (Local 'Retry only 1 failed subscriptions' '仅重试 1 份失败订阅');$action=@{button=$b}}
   'probe-good' {$exit=Feature-SelectExit 'QA Good' good;$b=Feature-Button FeatureTestNodes (Local 'Test nodes' '测试当前订阅节点');$action=@{exit=$exit;button=$b}}
   'switch-bad' {$exit=Feature-SelectExit 'QA Bad' bad;$action=@{exit=$exit}}
   {$_ -cin @('probe-bad','held-supersede','obsolete-blocked','reconnect-probe')} {
    Navigate-Owned Nav1;$b=Feature-Button FeatureTestNodes (Local 'Test nodes' '测试当前订阅节点')
    if($st -ceq 'held-supersede'){$held=Read-CaseJson 'feature-held-probe' 8;Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8}
    $action=@{button=$b}
   }
   'delete-bad' {$action=Feature-Delete $sig @('bad') $true $false}
   'referenced' {$action=Feature-Delete $sig @('good','bad') $true $false}
   'review-cancel' {$action=Feature-Delete $sig @('bad','local') $false $false}
   'stale-review' {$action=Feature-Delete $sig @('bad','local') $true $true}
   {$_ -cin @('locked-vault','acknowledged-observer')} {$action=Feature-Delete $sig @('bad','local') $true $false}
   'dirty-domain' {
    Navigate-Owned Nav3;$dns=Feature-SelectCombo TypedQaDns (Local 'Custom DNS' '自订 DNS')
    $v=Network-SetInput TypedQaCustomDns 'https://dns.example.invalid/dns-query';Network-OpenDomain
    $d0=Network-SetInput TypedQaDomainInput 'DOMAIN-SUFFIX,example.invalid,DIRECT'
    $b=Feature-Button FeatureReconnect (Local 'Reconnect and apply' '重新连接并应用') $false;$action=@{dns=$dns;value=$v;domain=$d0;button=$b};$anchor='Nav2'
   }
   'missing-chain' {
    Network-OpenDomain;$d0=Network-SetInput TypedQaDomainInput '';Navigate-Owned Nav0
    $null=Feature-Button FeatureChainFlyout (Local 'Proxy chain' '链式代理');$on=Feature-SetToggle TypedQaChain $true $false;$entry=Feature-SelectCombo TypedQaChainSubscription 'QA Bad' $false;Feature-CloseFlyout
    $b=Feature-Button FeatureReconnect (Local 'Reconnect and apply' '重新连接并应用') $false;$action=@{domain=$d0;chain=$on;entry=$entry;button=$b};$anchor='Nav0'
   }
   {$_ -cin @('save-fault','unconfirmed-stop','late-draft')} {
    Navigate-Owned Nav0;$null=Feature-Button FeatureChainFlyout (Local 'Proxy chain' '链式代理');$entry=Feature-SelectCombo TypedQaChainSubscription 'QA Good' $false;$node=Feature-SelectCombo TypedQaChainNode 'fixed-chain' $false;Feature-CloseFlyout
    Navigate-Owned Nav3;$v=Network-SetInput TypedQaCustomDns 'https://dns.example.invalid/dns-query'
    $b=Feature-Button FeatureReconnect (Local 'Reconnect and apply' '重新连接并应用') $false
    $late=$null
    if($st -ceq 'late-draft'){
     $null=Read-CaseJson 'feature-held-stop' 8
     $late=Network-SetInput TypedQaCustomDns 'https://[::1]foo'
     Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8
    }
    $action=@{entry=$entry;node=$node;value=$v;button=$b;late=$late};$anchor='Nav3'
   }
   'valid' {Navigate-Owned Nav3;$v=Network-SetInput TypedQaCustomDns 'https://dns.example.invalid/dns-query';Navigate-Owned Nav0;$b=Feature-Button TypedQaConnect (Local 'Connect' '连接');$action=@{value=$v;button=$b};$anchor='Nav0'}
   'held-old' {
    $private=Read-CaseJson 'private-receive-invites'
    $old=Feature-ReceiveInputs $private.oldLink $private.oldCode
    $b=Feature-Button TypedQaReceive (Local 'Receive and preview' '接收并预览')
    $null=Read-CaseJson 'feature-held-receive' 10
    $new=Feature-ReceiveInputs $private.newLink $private.newCode
    Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 10
    $action=@{old=$old;new=$new;button=$b};$private=$null
   }
   'preview-new' {Navigate-Owned Nav5;$null=Share-Expand FeatureReceiveSection;$b=Feature-Button TypedQaReceive (Local 'Receive and preview' '接收并预览');$action=@{button=$b}}
   'discard' {Navigate-Owned Nav5;$b=Feature-Button FeatureDiscardReceive (Local 'Discard preview' '丢弃接收预览');$action=@{button=$b}}
   'preview-final' {
    $private=Read-CaseJson 'private-final-invite'
    $new=Feature-ReceiveInputs $private.link $private.code
    $b=Feature-Button TypedQaReceive (Local 'Receive and preview' '接收并预览');$action=@{input=$new;button=$b};$private=$null
   }
   'confirm-final' {Navigate-Owned Nav5;$b=Feature-Button FeatureConfirmReceive (Local 'Import selected subscriptions' '确认导入勾选订阅');$action=@{button=$b}}
   'form-anonymous' {$action=Feature-ImportForm '' $anonA $armed}
   'paste-distinct' {Navigate-Owned Nav1;$action=Feature-OwnedPaste TypedQaList 'TypedQa-anon-a'}
   'paste-repeat' {Navigate-Owned Nav1;$action=Feature-OwnedPaste TypedQaList 'TypedQa-anon-b'}
   'named-first' {$action=Feature-ImportForm 'QA Named' $namedA $armed}
   'named-update' {$action=Feature-ImportForm 'QA Named' $namedB $armed;$action['review']=ReviewQa-Decision 'legacy-named-update' $true}
   'invitation' {Navigate-Owned Nav1;$action=Feature-OwnedPaste TypedQaList 'TypedQa-named'}
   'editable-paste' {
    $open=Feature-EnsureImportOpen $armed
    $null=Share-Expand FeaturePasteExpander
    $null=Network-SetInput FeatureImportText ''
    $action=Feature-OwnedPaste FeatureImportText
    Start-Sleep -Milliseconds 180;$e=Find-OwnedUniqueId FeatureImportText;$p=$null
    Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$p) -and ([System.Windows.Automation.ValuePattern]$p).Current.Value -ceq $anonB) 'Ordinary actual focused text paste'
    $action['formOpen']=$open
    $action['actualEditableValueMatched']=$true
   }
   'seed-routes' {$action=Feature-SetNavScroll Nav2 60;$anchor='Nav2'}
   'seed-settings' {$action=Feature-SetNavScroll Nav3 40;$anchor='Nav3'}
   'rapid-switch' {Navigate-Owned Nav2;Navigate-Owned Nav3;Navigate-Owned Nav2;Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8;$action=@{visits=@('2','3','2')};$anchor='Nav2'}
   'return-routes' {$action=Feature-ReadNavScroll;$anchor='Nav2'}
   'return-settings' {Navigate-Owned Nav3;Start-Sleep -Milliseconds 200;$action=Feature-ReadNavScroll;$anchor='Nav3'}
   'return-library' {Navigate-Owned Nav1;$action=@{visit='1'}}
   'fresh-reopen' {Navigate-Owned Nav1;$action=@{reopened=$true}}
   default {throw 'Unexpected feature stage'}
  }
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.done')) ($sig+'-done')
  $actual=Read-CaseJson $sig 25;Require-Hashes $actual;Require-Layout $actual
  Assert-QA ($actual.stage -ceq $st -and $actual.ordinal -eq $ix -and $actual.action -ceq $armed.action -and $actual.view.forbidden -eq 0 -and $actual.view.traceFailures -eq 0 -and -not $actual.view.busy) 'Actual completed exact feature stage'
  # For live invitations and receive codes never retain raw frame or UIA tree.
  # Return by actual navigation to a safe page before full-frame capture.
  $resultPeer=$null
  if($Mode -ceq 'receive-owner' -and $st -cin @('preview-new','preview-final')){
   Assert-QA ($actual.view.receiveLinkLength -eq 0 -and $actual.view.receiveCodeLength -eq 0 -and (Share-SecretValue FeatureReceiveLink) -ceq '' -and (Share-SecretValue FeatureReceiveCode) -ceq '') 'Only secret-cleared owned preview may be captured'
   $e=Find-OwnedUniqueId FeatureReceivePreview;$null=Ensure-HeldVisible $e FeatureReceivePreview $true;$e=Find-OwnedUniqueId FeatureReceivePreview
   $resultPeer=Visible-PeerAtProbe $e '5' $false
   Save-Shot ($sig+'-result') @($resultPeer);$anchor='Nav5'
  }elseif($Mode -ceq 'receive-owner' -or $st -ceq 'invitation'){Navigate-Owned Nav1;$anchor='Nav1'}
  elseif($Mode -ceq 'failed-retry' -and $st -cin @('first-failure','hidden-retry','new-failure')){
   $e=Find-OwnedUniqueId FeatureRetry;$null=Ensure-HeldVisible $e FeatureRetry $true;$e=Find-OwnedUniqueId FeatureRetry
   $resultPeer=Visible-PeerAtProbe $e '1' $false
   Save-Shot ($sig+'-result') @($resultPeer)
  }
  $e=Find-Id $anchor;Require-Owned $e;$peer=Peer-Proof $e
  $sel=$null;Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel) -and ([System.Windows.Automation.SelectionItemPattern]$sel).Current.IsSelected) 'Actual observation page selected'
  if($Mode -ceq 'navigation-visits'){$scroll=Feature-ReadNavScroll}else{$scroll=$null}
  Save-Shot $sig @($peer)
  $rows.Add([ordered]@{signal=$sig;stage=$st;ordinal=$ix;action=$action;anchor=$peer;scroll=$scroll;resultPeer=$resultPeer})
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
  $prior=$actual
 }
 $complete=Read-CaseJson 'feature-complete' 10
 Assert-QA ($complete.mode -ceq $Mode -and $complete.stages -eq $ix -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0) 'Actual feature final completion'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'feature-checks.json') ([ordered]@{mode=$Mode;rows=@($rows.ToArray())}|ConvertTo-Json -Depth 18)
}

function Network-ActualPeerBox($p){
 return [ordered]@{left=$p.left;top=$p.top;right=$p.left+$p.width;bottom=$p.top+$p.height}
}
function Network-Inside($outer,$inner,[double]$inset=0){
 return ($inner.left -ge $outer.left+$inset -and $inner.top -ge $outer.top+$inset -and
  $inner.right -le $outer.right-$inset -and $inner.bottom -le $outer.bottom-$inset)
}
function Network-FocusPhysicalFit($Sample,$Actual){
 $v=$Actual.focusSettle[-1];$g=$Sample.geometry;$frame=$g.frame;$client=$g.client
 Assert-QA ($v.signal -ceq $Sample.signal -and $v.ordinal -eq $Sample.ordinal -and $v.hwnd -eq $g.hwnd -and
  $v.processId -eq $script:p.Id -and [Math]::Abs($v.scale-$frame.dpi/96.0) -lt 0.001 -and
  $v.scrollAncestor -eq $true -and $v.presenterCount -eq 1 -and [Math]::Abs($v.zoom-1) -lt 0.001 -and
  $Sample.view.ownedHwnd -eq $g.hwnd -and ($Sample.view.frame|ConvertTo-Json -Compress) -ceq ($frame|ConvertTo-Json -Compress)) 'Actual same-stage owned DNS app/physical window/presenter'
 $root=Knot-ActualBox $v.root $g
 foreach($k in @('left','top','right','bottom')){Assert-QA ([Math]::Abs($root[$k]-$client[$k]) -le 2) 'Actual DNS XAML root/client mapping'}
 $presenter=Knot-ActualBox $v.presenter $g
 $clip=[ordered]@{left=[Math]::Max([Math]::Max($frame.left,$client.left),$presenter.left);top=[Math]::Max([Math]::Max($frame.top,$client.top),$presenter.top);
  right=[Math]::Min([Math]::Min($frame.right,$client.right),$presenter.right);bottom=[Math]::Min([Math]::Min($frame.bottom,$client.bottom),$presenter.bottom)}
 $editor=Knot-ActualBox $v.editor $g;$toast=Knot-ActualBox $v.toast $g;$actualMessage=Knot-ActualBox $v.messageText $g;$actualDismiss=Knot-ActualBox $v.dismiss $g
 $peer=Network-ActualPeerBox $Sample.view.peer;$mp=Network-ActualPeerBox $Sample.message;$dismiss=Network-ActualPeerBox $Sample.dismiss
 $mapped=[ordered]@{root=$root;presenter=$presenter;clip=$clip;editor=$editor;toast=$toast;messageText=$actualMessage;dismiss=$actualDismiss}
 $Sample.mapped=$mapped
 $editorMatches=@(@('left','top','right','bottom')|Where-Object {[Math]::Abs($editor[$_]-$peer[$_]) -gt 2}).Count -eq 0
 $scrollMatches=if($v.scrollableHeight -gt 0){$Sample.view.scrollable -eq $true -and [Math]::Abs($v.offset/$v.scrollableHeight*100-$Sample.view.percent) -le 2}else{-not $Sample.view.scrollable -and $v.offset -eq 0 -and ($null -eq $Sample.view.percent -or $Sample.view.percent -eq -1)}
 $fit=$Sample.view.coverage.direction -ceq 'Fit' -and -not $Sample.view.peer.offscreen -and $v.toastVisible -eq $true -and $editorMatches -and $scrollMatches -and
  (Network-Inside $clip $editor 2) -and (Network-Inside $clip $peer 2) -and
  (Network-Inside $frame $toast) -and (Network-Inside $toast $actualMessage) -and (Network-Inside $toast $actualDismiss) -and
  (Network-Inside $toast $mp) -and (Network-Inside $toast $dismiss) -and $editor.bottom+2 -le $toast.top -and $peer.bottom+2 -le $toast.top
 $Sample.fit=$fit
 return $fit
}
function Network-FocusProof($Actual,$Clock){
 # No scroll, click or focus repair. Observe actual product operation only.
 # Red-only last attempted probe; archive before each identity/value assertion.
 $script:dnsFocusLastProbe=[ordered]@{signal=('settings-'+$Actual.ordinal+'-'+$Actual.stage);ordinal=$Actual.ordinal;tick=[Diagnostics.Stopwatch]::GetTimestamp();expected=$Actual.message;editor=$null;focusedRuntimeId=$null;value=$null;message=$null;dismiss=$null;geometry=$null}
 $e=Find-OwnedUniqueId TypedQaCustomDns;Require-Owned $e
 $sampled=Read-HeldView $e TypedQaCustomDns $true $Clock 'settingsDpiFocus';$view=$sampled.row;$e=$sampled.element;$script:dnsFocusLastProbe.editor=$view.peer
 Require-Owned $e
 Assert-QA (($e.GetRuntimeId() -join ':') -ceq $view.peer.runtimeId) 'actual same DNS value provider as physical focus peer'
 $focus=[System.Windows.Automation.AutomationElement]::FocusedElement
 Require-Owned $focus
 Assert-QA $focus.Current.HasKeyboardFocus 'actual UIA focused element does not confirm keyboard focus'
 $focusedRuntime=($focus.GetRuntimeId() -join ':');$script:dnsFocusLastProbe.focusedRuntimeId=$focusedRuntime
 $focusChain=@();$ok=$false
 for($n=0;$n -lt 20 -and $null -ne $focus;$n++){
  Require-Owned $focus
  $info=Owned-HeldPeerProof $focus;$focusChain+=@($info)
  if($info.runtimeId -ceq $view.peer.runtimeId){$ok=$true;break}
  $focus=[System.Windows.Automation.TreeWalker]::RawViewWalker.GetParent($focus)
 }
 Assert-QA $ok 'actual keyboard focused element is not the owned invalid field or its descendant'
 $vp=$null
 Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$vp)) 'actual focused DNS field value provider'
 $value=([System.Windows.Automation.ValuePattern]$vp).Current.Value;$script:dnsFocusLastProbe.value=$value
 $message=Find-OwnedUniqueId TypedQaMessage 1;Require-Owned $message;$mp=Owned-HeldPeerProof $message;$script:dnsFocusLastProbe.message=$mp
 $dismiss=Find-OwnedUniqueId MessageClose 1;Require-Owned $dismiss;$dp=Owned-HeldPeerProof $dismiss;$script:dnsFocusLastProbe.dismiss=$dp
 $geometry=Knot-Geometry;$script:dnsFocusLastProbe.geometry=$geometry
 Assert-QA ($value -ceq $Actual.dnsDraft -and $mp.name -ceq $Actual.message -and $mp.type -ceq 'ControlType.Text' -and
  $dp.name -ceq (Local 'Dismiss' '关闭提示') -and $dp.type -ceq 'ControlType.Button' -and $dp.enabled -eq $true -and
  $mp.runtimeId -cne $dp.runtimeId -and $mp.runtimeId -cne $view.peer.runtimeId -and $dp.runtimeId -cne $view.peer.runtimeId) 'actual exact distinct input/error/toast dismiss'
 Require-VisibleShotPeer $mp $geometry.frame;Require-VisibleShotPeer $dp $geometry.frame
 $sample=[ordered]@{view=$view;chain=$focusChain;actualFocused=$true;focusedRuntimeId=$focusedRuntime;signal=('settings-'+$Actual.ordinal+'-'+$Actual.stage);
  ordinal=$Actual.ordinal;value=$value;message=$mp;dismiss=$dp;geometry=$geometry;tick=[Diagnostics.Stopwatch]::GetTimestamp();mapped=$null;fit=$false}
 $null=Network-FocusPhysicalFit $sample $Actual
 return $sample
}
function Network-SameFocus($a,$b){
 return ((Same-HeldRow $a.view $b.view) -and ($a.chain|ConvertTo-Json -Depth 12 -Compress) -ceq ($b.chain|ConvertTo-Json -Depth 12 -Compress) -and
  ($a.geometry|ConvertTo-Json -Depth 12 -Compress) -ceq ($b.geometry|ConvertTo-Json -Depth 12 -Compress) -and
  ($a.message|ConvertTo-Json -Compress) -ceq ($b.message|ConvertTo-Json -Compress) -and ($a.dismiss|ConvertTo-Json -Compress) -ceq ($b.dismiss|ConvertTo-Json -Compress) -and
  $a.focusedRuntimeId -ceq $b.focusedRuntimeId -and $a.value -ceq $b.value -and $a.signal -ceq $b.signal -and $a.ordinal -eq $b.ordinal -and
  ($a.mapped|ConvertTo-Json -Compress -Depth 12) -ceq ($b.mapped|ConvertTo-Json -Compress -Depth 12) -and $a.fit -eq $b.fit)
}
function Network-CaptureFocusedDns([string]$Signal,$Actual){
 $clock=[Diagnostics.Stopwatch]::StartNew();$samples=[Collections.Generic.List[object]]::new()
 $diagnostic=[ordered]@{signal=$Signal;ordinal=$Actual.ordinal;settle=$null;before=$null;after=$null;error=$null;lastProbe=$null};$script:dnsFocusLastProbe=$null
 $script:activeHeldProbe=[ordered]@{};$stable=0;$stableStart=0;$prior=$null
 try{
  do{
   $current=Network-FocusProof $Actual $clock;$samples.Add($current);$diagnostic.settle=@($samples.ToArray())
   Assert-QA ((Same-HeldIdentity $samples[0].view.peer $current.view.peer) -and (Same-HeldIdentity $samples[0].message $current.message) -and
    (Same-HeldIdentity $samples[0].dismiss $current.dismiss) -and $samples[0].focusedRuntimeId -ceq $current.focusedRuntimeId -and
    ($samples[0].geometry|ConvertTo-Json -Depth 12 -Compress) -ceq ($current.geometry|ConvertTo-Json -Depth 12 -Compress)) 'Actual same physical DNS focus/window identities'
   if(-not $current.fit){$stable=0;$stableStart=0}
   elseif($null -ne $prior -and $prior.fit -and (Network-SameFocus $prior $current)){$stable++}
   else{$stable=1;$stableStart=$current.tick}
   $prior=$current
   if($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150){break}
   if($samples.Count -ge 20 -or $clock.Elapsed.TotalMilliseconds+75 -gt 1600){break}
   Start-Sleep -Milliseconds 75
  }while($samples.Count -lt 20 -and $clock.Elapsed.TotalMilliseconds -le 1600)
  Assert-QA ($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150 -and
   $clock.Elapsed.TotalMilliseconds -le 1600) 'Actual invalid DNS field/whole toast physical layout did not settle visibly without overlap'
  $before=Network-FocusProof $Actual $clock;$diagnostic.before=$before
  Assert-QA ($before.fit -and (Network-SameFocus $current $before)) 'Actual DNS focus/layout changed before immutable screenshot'
  Save-Shot $Signal @($before.message,$before.view.peer,$before.dismiss)
  $after=Network-FocusProof $Actual $clock;$diagnostic.after=$after
  Assert-QA ($after.fit -and (Network-SameFocus $before $after)) 'Actual invalid DNS focus/viewport/toast changed around screenshot'
  return [ordered]@{settle=@($samples.ToArray());before=$before;after=$after}
 }catch{
  $diagnostic.error=$_.Exception.Message;$diagnostic.lastProbe=$script:dnsFocusLastProbe
  Write-NewUtf8 (Join-Path $EvidenceRoot 'red-settings-focus.json') ($diagnostic|ConvertTo-Json -Depth 16)
  throw
 }
}

function Route-ModalButton($Dialog,[string]$Name){
 $n=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$Name)
 $t=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::Button)
 $c=[System.Windows.Automation.AndCondition]::new($n,$t)
 $items=@(foreach($e in $Dialog.FindAll($Depth,$c)){Require-Owned $e;if(-not $e.Current.IsOffscreen){$e}})
 Assert-QA ($items.Count -eq 1) 'actual unique visible modal decision'
 return $items[0]
}
function Route-Selected($Combo){
 Require-Owned $Combo;$p=$null
 Assert-QA ($Combo.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$p)) 'actual route selection provider'
 $selected=@(([System.Windows.Automation.SelectionPattern]$p).Current.GetSelection())
 Assert-QA ($selected.Count -eq 1) 'actual single modal selection'
 Require-Owned $selected[0];$sel=$null
 Assert-QA ($selected[0].TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'actual selection item'
 $owner=([System.Windows.Automation.SelectionItemPattern]$sel).Current.SelectionContainer
 Require-Owned $owner
 Assert-QA ((($owner.GetRuntimeId() -join ':') -ceq ($Combo.GetRuntimeId() -join ':')) -and ([System.Windows.Automation.SelectionItemPattern]$sel).Current.IsSelected) 'actual selected combo ownership'
 return [ordered]@{peer=Owned-HeldPeerProof $selected[0];selectionContainer=($owner.GetRuntimeId() -join ':');selected=$true}
}
function Route-ModalState([string]$ExpectedNode,[bool]$CanSave){
 $dlg=Find-OwnedUniqueId 'SavedRouteEditDialog';Require-Owned $dlg
 $d=Owned-HeldPeerProof $dlg
 Assert-QA ($d.type -ceq 'ControlType.Window' -and $d.name -ceq (Local 'Edit route' '编辑分流规则')) 'actual saved route modal'
 $mode=Find-Id 'SavedRouteMode' $dlg;$sub=Find-Id 'SavedRouteSubscription' $dlg;$node=Find-Id 'SavedRouteNode' $dlg
 $process=Find-Id 'SavedRouteProcess' $dlg;$status=Find-Id 'SavedRouteStatus' $dlg
 $save=Route-ModalButton $dlg (Local 'Save rule' '保存规则');$cancel=Route-ModalButton $dlg (Local 'Cancel' '取消')
 $peers=@(foreach($e in @($mode,$sub,$node,$process,$status,$save,$cancel)){Owned-HeldPeerProof $e})
 foreach($row in @($d)+$peers){Require-VisibleShotPeer $row $script:heldInitialViewport.frame}
 foreach($row in $peers){Assert-QA ($row.left -ge $d.left -and $row.top -ge $d.top -and $row.left+$row.width -le $d.left+$d.width -and $row.top+$row.height -le $d.top+$d.height) 'actual editor peer clipped by modal'}
 Assert-QA (@($peers.runtimeId|Sort-Object -Unique).Count -eq 7 -and $peers[3].name -ceq 'fixture.exe' -and
   $peers[5].enabled -eq $CanSave -and $peers[6].enabled -eq $true) 'actual process identity and decision state'
 $m=Route-Selected $mode;$s=Route-Selected $sub;$n=Route-Selected $node
 Assert-QA ($m.peer.name -ceq (Local 'Specific node' '固定节点') -and $s.peer.name -ceq 'QA Good' -and $n.peer.name -ceq $ExpectedNode) 'actual exact stable modal selection labels'
 return [ordered]@{dialog=$d;peers=$peers;mode=$m;subscription=$s;node=$n;canSave=$CanSave}
}
function Route-ModalShot([string]$Label,[string]$ExpectedNode,[bool]$CanSave){
 $before=Route-ModalState $ExpectedNode $CanSave
 Save-Shot $Label (@($before.dialog)+@($before.peers))
 $after=Route-ModalState $ExpectedNode $CanSave
 Assert-QA (($before|ConvertTo-Json -Depth 12 -Compress) -ceq ($after|ConvertTo-Json -Depth 12 -Compress)) 'actual stable same route modal/selection and peers across full screenshot'
 return [ordered]@{before=$before;after=$after;label=$Label}
}
function Route-SelectSecond([string]$FirstLabel,[string]$SecondLabel){
 $dlg=Find-OwnedUniqueId 'SavedRouteEditDialog';$combo=Find-Id 'SavedRouteNode' $dlg
 $cp=Owned-HeldPeerProof $combo
 $expand=$null;Assert-QA ($combo.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$expand)) 'actual route node popup provider'
 ([System.Windows.Automation.ExpandCollapsePattern]$expand).Expand()
 $selected=@{};$probes=@()
 foreach($name in @($FirstLabel,$SecondLabel)){
  $n=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$name)
  $t=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ListItem)
  $condition=[System.Windows.Automation.AndCondition]::new($n,$t)
  $clock=[Diagnostics.Stopwatch]::StartNew();$found=@{}
  do{
   $found=@{}
   foreach($item in $script:w.FindAll($Depth,$condition)){
    if($item.Current.ProcessId -ne $script:p.Id -or $item.Current.IsOffscreen){continue}
    Require-Owned $item;$pattern=$null
    if(-not $item.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$pattern)){continue}
    $sel=[System.Windows.Automation.SelectionItemPattern]$pattern;$container=$sel.Current.SelectionContainer
    if($null -eq $container){continue}
    Require-Owned $container
    if(($container.GetRuntimeId() -join ':') -cne $cp.runtimeId){continue}
    $rid=$item.GetRuntimeId() -join ':'
    Assert-QA (-not [string]::IsNullOrWhiteSpace($rid)) 'actual node popup runtime ID'
    $found[$rid]=[ordered]@{element=$item;pattern=$sel}
   }
   if($found.Count -gt 1){throw 'Ambiguous exact visible route node choice'}
   if($found.Count -eq 1){break}
   Start-Sleep -Milliseconds 45
  }while($clock.ElapsedMilliseconds -lt 2000)
  Assert-QA ($found.Count -eq 1) 'actual duplicate-label node peer absent'
  $chosen=@($found.Values)[0]
  Assert-QA $chosen.element.Current.IsEnabled 'actual node option disabled'
  $selected[$name]=$chosen
  $probes+=@([ordered]@{peer=Owned-HeldPeerProof $chosen.element;selectionContainer=$cp.runtimeId})
 }
 Assert-QA ($probes[0].peer.runtimeId -cne $probes[1].peer.runtimeId) 'actual two distinct node identities'
 $selectTick=[Diagnostics.Stopwatch]::GetTimestamp();$selected[$SecondLabel].pattern.Select()
 $actual=Route-Selected $combo
 Assert-QA ($actual.peer.name -ceq $SecondLabel -and $actual.peer.runtimeId -ceq $probes[1].peer.runtimeId) 'actual chosen duplicate-display node identity'
 return [ordered]@{combo=$cp;choices=$probes;actual=$actual;selectTick=$selectTick}
}
function Route-FocusAfterModal {
 $focused=$AE::FocusedElement;Require-Owned $focused
 Assert-QA $focused.Current.HasKeyboardFocus 'actual focus not restored after modal'
 $chain=@();$good=$false
 for($i=0;$i -lt 20 -and $null -ne $focused;$i++){
  Require-Owned $focused;$p=Owned-HeldPeerProof $focused;$chain+=@($p)
  if($p.id -ceq 'fixture.exe' -or $p.id -ceq 'RouteQaList'){$good=$true;break}
  $focused=[System.Windows.Automation.TreeWalker]::RawViewWalker.GetParent($focused)
 }
 Assert-QA $good 'actual focus not restored to current route owner/list'
 return [ordered]@{actualFocused=$true;focusedRuntimeId=$chain[0].runtimeId;chain=$chain}
}
function Route-EditorCase($Ready){
 Navigate-Owned Nav2
 $good=Durable-Row $Ready 'QA Good'
 Assert-QA (@($good.nodes).Count -eq 2 -and $good.nodes[0].Name -ceq 'Same QA node' -and $good.nodes[1].Name -ceq 'Same QA node' -and $good.nodes[0].Id -cne $good.nodes[1].Id) 'actual importer distinct raw nodes with identical display names'
 $first='['+$good.nodes[0].Id+'] Same QA node';$second='['+$good.nodes[1].Id+'] Same QA node'
 $stages=if($Mode -ceq 'route-editor-reopen'){@('reopen-inspect')}else{@('invalid-add','cancel','stale','save')}
 if($Mode -ceq 'route-editor-reopen'){
  foreach($n in @('subscriptions.bin','app-routes.bin','preferences.bin')){Assert-QA ($Ready.durable.hashes.$n -ceq $reopenHashes.$n) 'actual reopened exact predecessor bytes'}
 }
 $rows=@();$ix=0
 foreach($stage in $stages){
  $ix++;$sig='route-edit-'+$ix+'-'+$stage
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $armed=Read-CaseJson ($sig+'-armed') 15
  Assert-QA ($armed.stage -ceq $stage -and $armed.ordinal -eq $ix) 'actual scoped route stage armed'
  $source=$null;$initial=$null;$selection=$null;$changed=$null;$stale=$null;$focus=$null;$input=$null;$shot=$null;$decision=$null;$sourceTick=$null;$decisionTick=$null;$resolveTick=$null
  if($stage -ceq 'invalid-add'){
   $input=Network-SetInput 'RouteQaDraftProcess' '.exe'
   $save=Ensure-HeldVisible (Find-OwnedUniqueId TypedQaRouteSave) TypedQaRouteSave $true
   $source=Visible-PeerAtProbe $save 'Nav2' $false
   $sourceTick=[Diagnostics.Stopwatch]::GetTimestamp()
   Invoke-Owned $save (Local 'Save rule' '保存规则') ([System.Windows.Automation.ControlType]::Button)
  }else{
   $button=Ensure-HeldVisible (Find-OwnedUniqueId 'fixture.exe') 'fixture.exe' $true
   $source=Visible-PeerAtProbe $button 'Nav2' $false
   $sourceTick=[Diagnostics.Stopwatch]::GetTimestamp()
   Invoke-Owned $button (Local 'Edit route for fixture.exe' '编辑 fixture.exe 的分流规则') ([System.Windows.Automation.ControlType]::Button)
   $opened=Read-CaseJson ($sig+'-opened') 15
   $orig=if($stage -ceq 'reopen-inspect'){$second}else{$first}
   Assert-QA ($opened.process -ceq 'fixture.exe' -and $opened.subscriptionId -ceq $good.Id -and $opened.nodeId -ceq $(if($orig -ceq $second){$good.nodes[1].Id}else{$good.nodes[0].Id}) -and $opened.primaryEnabled -eq $false) 'actual product opened correct route target'
   $initial=Route-ModalShot ($sig+'-initial') $orig $false
   if($stage -cne 'reopen-inspect'){
    $selection=Route-SelectSecond $first $second
    $actualSelected=Read-CaseJson ($sig+'-selection') 15
    Assert-QA ($actualSelected.nodeId -ceq $good.nodes[1].Id -and $actualSelected.subscriptionId -ceq $good.Id -and $actualSelected.primaryEnabled -eq $true) 'actual product accepted selected stable node'
    $changed=Route-ModalShot ($sig+'-changed') $second $true
   }
   if($stage -ceq 'stale'){
    $resolveTick=[Diagnostics.Stopwatch]::GetTimestamp()
    Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.resolve')) ($sig+'-resolve')
    $stale=Read-CaseJson ($sig+'-stale') 15
    Assert-QA ($stale.oldReferenceRetired -eq $true -and $stale.newReferenceCurrent -eq $true -and $stale.noDurableWrite -eq $true) 'actual scoped same-value reference superseded'
   }
   $dlg=Find-OwnedUniqueId 'SavedRouteEditDialog'
   $primary=$stage -cin @('stale','save')
   $name=if($primary){Local 'Save rule' '保存规则'}else{Local 'Cancel' '取消'}
   $actual=Route-ModalButton $dlg $name
   $decision=Owned-HeldPeerProof $actual
   $decisionTick=[Diagnostics.Stopwatch]::GetTimestamp()
   Invoke-Owned $actual $name ([System.Windows.Automation.ControlType]::Button)
  }
  $result=Read-CaseJson $sig 20
  Assert-QA ($result.stage -ceq $stage -and $result.ordinal -eq $ix -and $result.connected -eq $false -and $result.dirty -eq $false) 'actual route editor action result'
  if($stage -ceq 'invalid-add'){
   $expected=Local 'Enter a Windows .exe process name without commas, such as chrome.exe.' '请输入不含逗号的 Windows .exe 进程名，例如 chrome.exe'
   Assert-QA ($result.message -ceq $expected) 'actual invalid route validation feedback'
   $msg=Find-OwnedUniqueId TypedQaMessage;$peer=Owned-HeldPeerProof $msg
   Assert-QA ($peer.name -ceq $expected) 'actual visible localized validation message'
   Save-Shot ($sig+'-result') @($peer);$shot=$peer
  }else{
   $focus=Route-FocusAfterModal
   if($stage -cin @('stale','save')){
    $expected=if($stage -ceq 'stale'){Local 'The rule or its target changed. Nothing was saved. Open Edit again.' '当前规则已变化，未保存。请重新打开编辑。'}else{Local 'Route saved for fixture.exe. Reconnect to apply.' '已保存 fixture.exe 的分流规则；重新连接后生效'}
    Assert-QA ($result.message -ceq $expected) 'actual localized route outcome'
    $peer=Owned-HeldPeerProof (Find-OwnedUniqueId TypedQaMessage)
    Assert-QA ($peer.name -ceq $expected) 'actual visible localized route outcome'
    Save-Shot ($sig+'-result') @($peer);$shot=$peer
   }
  }
  $expectedNode=if($stage -ceq 'save' -or $Mode -ceq 'route-editor-reopen'){$second}else{$first}
  $expectedLabel=(Local 'Specific node: ' '固定节点：')+$expectedNode+' / QA Good'
  Assert-QA ($result.label.rowProcess -ceq 'fixture.exe' -and $result.label.actualRow -eq $true -and $result.label.locale -ceq $Locale -and $result.label.text -ceq $expectedLabel -and $result.label.tooltip -ceq $expectedLabel) 'Actual stable row label and bound full tooltip'
  $labelElement=Find-OwnedUniqueId RouteQaTargetLabel;$null=Ensure-HeldVisible $labelElement RouteQaTargetLabel $true;$labelElement=Find-OwnedUniqueId RouteQaTargetLabel
  $labelPeer=Visible-PeerAtProbe $labelElement 'Nav2' $false
  Assert-QA ($labelPeer.name -ceq $expectedLabel -and $labelPeer.type -ceq 'ControlType.Text') 'Actual localized visible row label'
  Save-Shot ($sig+'-label') @($labelPeer)
  $rows+=@([ordered]@{signal=$sig;stage=$stage;ordinal=$ix;source=$source;sourceTick=$sourceTick;decisionTick=$decisionTick;resolveTick=$resolveTick;input=$input;initial=$initial;selection=$selection;changed=$changed;stale=$stale;decision=$decision;focus=$focus;resultPeer=$shot;labelPeer=$labelPeer})
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
 }
 $done=Read-CaseJson 'route-editor-complete' 15
 Assert-QA ($done.mode -ceq $Mode -and $done.stages -eq $stages.Count -and $done.requests -eq 0 -and $done.forbidden -eq 0 -and $done.traceFailures -eq 0) 'actual scoped route editor complete'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'route-editor-checks.json') ([ordered]@{mode=$Mode;rows=$rows;complete=$done}|ConvertTo-Json -Depth 22)
}

function Network-ReopenCase($Ready) {
 foreach($n in @('subscriptions.bin','app-routes.bin','preferences.bin')){
  Assert-QA ($Ready.durable.hashes.$n -ceq $reopenHashes.$n) 'actual fresh settings process reopened exact prior encrypted bytes'
 }
 $want='https://resolver.invalid/dns%3Fquery%23tag'
 $rules="IP-CIDR,192.0.2.7/24,DIRECT`nIP-CIDR6,2001:db8::7/64,PROXY,no-resolve"
 $prefs=$Ready.durable.preferences
 $good=Durable-Row $Ready 'QA Good'
 Assert-QA ($Ready.view.usable -eq $true -and $Ready.view.requiresReopen -eq $false -and @($good.nodes).Count -eq 2 -and
  $prefs.dns -eq 3 -and $prefs.customDns -ceq $want -and (Network-NormalizeText $prefs.domainRules) -ceq $rules) 'actual fresh valid durable DNS and CIDR'
 Navigate-Owned Nav3
 $combo=Ensure-HeldVisible (Find-OwnedUniqueId TypedQaDns) 'TypedQaDns' $true
 $sel=$null;Require-Owned $combo
 Assert-QA ($combo.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$sel)) 'actual fresh DNS selected peer provider'
 $chosen=@(([System.Windows.Automation.SelectionPattern]$sel).Current.GetSelection())
 Assert-QA ($chosen.Count -eq 1 -and $chosen[0].Current.Name -ceq (Local 'Custom DNS' '自订 DNS')) 'actual fresh DNS selected custom'
 Require-Owned $chosen[0]
 $selectionProof=[ordered]@{combo=Peer-Proof $combo;selected=Peer-Proof $chosen[0]}
 $input=Ensure-HeldVisible (Find-OwnedUniqueId TypedQaCustomDns) 'TypedQaCustomDns' $true
 $val=$null;Require-Owned $input
 Assert-QA ($input.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$val)) 'actual fresh DNS input provider'
 $value=([System.Windows.Automation.ValuePattern]$val).Current.Value
 Assert-QA ($value -ceq $want) 'actual fresh visible DNS field not restored'
 $dns=Visible-PeerAtProbe $input 'Nav3' $false
 Save-Shot 'network-reopen-dns' @($dns)
 Network-OpenDomain
 $el=Ensure-HeldVisible (Find-OwnedUniqueId TypedQaDomainInput) 'TypedQaDomainInput' $true
 $valuePattern=$null;Require-Owned $el
 Assert-QA ($el.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$valuePattern)) 'actual fresh CIDR input provider'
 $ruleValue=Network-NormalizeText ([System.Windows.Automation.ValuePattern]$valuePattern).Current.Value
 Assert-QA ($ruleValue -ceq $rules) 'actual fresh visible valid CIDR text not restored'
 $cidr=Visible-PeerAtProbe $el 'Nav2' $false
 Save-Shot 'network-reopen-cidr' @($cidr)
 Write-NewUtf8 (Join-Path $EvidenceRoot 'network-reopen-checks.json') ([ordered]@{mode='network-reopen';selection=$selectionProof;dnsValue=$value;dnsPeer=$dns;cidrValue=$ruleValue;cidrPeer=$cidr;predecessorHashes=$reopenHashes}|ConvertTo-Json -Depth 16)
}

function Network-SettingsCase {
 $goodRules="IP-CIDR,192.0.2.7/24,DIRECT`nIP-CIDR6,2001:db8::7/64,PROXY,no-resolve"
 $stages=@(
  [ordered]@{stage='cidr-short-v4';value='IP-CIDR,127.1/8,DIRECT'},
  [ordered]@{stage='cidr-scoped-v6';value='IP-CIDR6,fe80::1%3/64,DIRECT'},
  [ordered]@{stage='cidr-valid-pair';value=$goodRules},
  [ordered]@{stage='cidr-after-valid';value='IP-CIDR,192.0.2.1/+24,DIRECT'},
  [ordered]@{stage='dns-query';value='https://resolver.invalid/dns-query?discarded=1'},
  [ordered]@{stage='dns-bracket';value='https://[::1]foo'},
  [ordered]@{stage='dns-valid';value='  https://resolver.invalid/dns%3Fquery%23tag  '},
  [ordered]@{stage='dns-zone';value='tls://[fe80::1%25bad%2fzone]'},
  [ordered]@{stage='dns-reconnect';value='https://resolver.invalid/%zz'},
  [ordered]@{stage='dns-disconnect';value=$null})
 Network-OpenDomain
 $rows=@();$i=0
 foreach($entry in $stages){
  $i++;$stage=$entry.stage;$sig='settings-'+$i+'-'+$stage
  $issued=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $armed=Read-CaseJson ($sig+'-armed') 15
  Assert-QA ($armed.stage -ceq $stage -and $armed.ordinal -eq $i -and $armed.syntheticPort -eq 0) 'actual owned settings stage arm'
  $input=$null;$selected=$null;$beforeFocus=$null;$afterFocus=$null;$focusSettle=$null;$focusPostTick=$null
  if($stage.StartsWith('cidr',[StringComparison]::Ordinal)){
   $input=Network-SetInput 'TypedQaDomainInput' $entry.value
   $button=Find-OwnedUniqueId TypedQaDomainSave;$button=Ensure-HeldVisible $button TypedQaDomainSave $true
   $action=Peer-Proof $button
   Invoke-Owned $button (Local 'Validate and save' '检查并保存规则') ([System.Windows.Automation.ControlType]::Button)
  }elseif($stage -ceq 'dns-disconnect'){
   Navigate-Owned Nav0
   $button=Find-OwnedUniqueId TypedQaConnect;$button=Ensure-HeldVisible $button TypedQaConnect $true
   $action=Peer-Proof $button
   Invoke-Owned $button (Local 'Disconnect' '断开连接') ([System.Windows.Automation.ControlType]::Button)
  }else{
   # Restore previous exact valid domain draft via actual UIA, without a
   # second save, so invalid DNS cannot be masked by a different UI guard.
   if($stage -ceq 'dns-query'){$restored=Network-SetInput 'TypedQaDomainInput' $goodRules;Assert-QA ($restored.value -ceq $goodRules) 'actual saved CIDR draft restore'}
   Navigate-Owned Nav3
   $selected=Network-SelectCustomDns
   $input=Network-SetInput 'TypedQaCustomDns' $entry.value
   if($stage -ceq 'dns-reconnect'){
    $button=Find-OwnedUniqueId NetworkQaReconnect;$button=Ensure-HeldVisible $button NetworkQaReconnect $false
    $action=Peer-Proof $button
    Invoke-Owned $button (Local 'Reconnect and apply' '重新连接并应用') ([System.Windows.Automation.ControlType]::Button)
   }else{
    Navigate-Owned Nav0
    $button=Find-OwnedUniqueId TypedQaConnect;$button=Ensure-HeldVisible $button TypedQaConnect $true
    $action=Peer-Proof $button
    Invoke-Owned $button (Local 'Connect' '连接') ([System.Windows.Automation.ControlType]::Button)
   }
  }
  $invoked=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $EvidenceRoot ($sig+'-driver-action.json')) ([ordered]@{stage=$stage;ordinal=$i;input=$input;selected=$selected;actualAction=$action;requestObservedTick=$issued;invocationReturnedTick=$invoked}|ConvertTo-Json -Depth 12)
  $actual=Read-CaseJson $sig 20
  Assert-QA ($actual.stage -ceq $stage -and $actual.ordinal -eq $i -and $actual.actionStarted -eq 1 -and
   $actual.actionCompleted -eq 1 -and $actual.port -eq 0 -and -not $actual.sampling -and -not $actual.busy) 'actual completed settings stage'
  $invalidDns=$stage -cin @('dns-query','dns-bracket','dns-zone','dns-reconnect')
  $message=Find-OwnedUniqueId TypedQaMessage;Require-Owned $message
  $mp=Peer-Proof $message
  Assert-QA ($mp.name -ceq $actual.message -and -not $mp.offscreen) 'actual localized settings message unavailable'
  if($invalidDns){
   $focus=Network-CaptureFocusedDns $sig $actual
   $focusSettle=$focus.settle;$beforeFocus=$focus.before;$afterFocus=$focus.after
  }else{Save-Shot $sig @($mp)}
  $captured=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
  if($invalidDns){
   $post=Read-CaseJson ($sig+'-focus-post') 3
   Assert-QA ($post.signal -ceq $sig -and $post.ordinal -eq $i -and $post.tick -ge $captured -and
    $post.draft -ceq $actual.dnsDraft -and $post.message -ceq $actual.message -and $post.toastVisible -eq $true) 'actual same invalid DNS post-ACK focus receipt'
   $focusPostTick=$post.tick
  }
  $rows+=@([ordered]@{stage=$stage;input=$input;selected=$selected;actualAction=$action;beforeFocus=$beforeFocus;afterFocus=$afterFocus;focusSettle=$focusSettle;focusPostTick=$focusPostTick;requestObservedTick=$issued;captureTick=$captured})
  Write-NewUtf8 (Join-Path $EvidenceRoot ($sig+'-driver-complete.json')) ($rows[-1]|ConvertTo-Json -Depth 18)
 }
 $done=Read-CaseJson 'network-settings-complete' 15
 Assert-QA ($done.stages -eq 10 -and $done.actualClosedLoop -eq $true -and $done.forbidden -eq 0 -and $done.requests -eq 0) 'actual complete settings proof'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'network-settings-checks.json') ([ordered]@{frequency=[Diagnostics.Stopwatch]::Frequency;rows=$rows;complete=$done}|ConvertTo-Json -Depth 18)
}

# Same native contained app and proven full-frame capture. No new executable
# or system setting; only actual selected app UI Automation actions.
function Diagnostic-SelectConsent {
 $el=Find-Id 'DiagnosticQaConsent';$el=Ensure-HeldVisible $el 'DiagnosticQaConsent' $true
 $pre=Visible-PeerAtProbe $el '4' $false
 Assert-QA ($pre.type -ceq 'ControlType.CheckBox' -and $pre.enabled -and $pre.name -ceq (Local 'Allow this test to contact ipify and the listed websites' '允许本次访问 ipify 及下方网站进行检测')) 'actual diagnostic consent peer'
 $patt=$null;Require-Owned $el
 Assert-QA ($el.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern,[ref]$patt)) 'actual consent TogglePattern'
 $toggle=[System.Windows.Automation.TogglePattern]$patt
 Assert-QA ($toggle.Current.ToggleState -eq [System.Windows.Automation.ToggleState]::Off) 'fresh consent is not off'
 $toggle.Toggle()
 Assert-QA ($toggle.Current.ToggleState -eq [System.Windows.Automation.ToggleState]::On) 'actual consent did not toggle'
 return [ordered]@{peer=$pre;before='Off';after='On'}
}
function Diagnostic-Button([string]$Id,[string]$English,[string]$Chinese){
 $el=Find-Id $Id;$el=Ensure-HeldVisible $el $Id $true
 $peer=Visible-PeerAtProbe $el '4' $false
 $actual=Find-Id $Id;Require-Owned $actual
 $current=Owned-HeldPeerProof $actual
 Assert-QA (Same-HeldIdentity $peer $current) 'actual diagnostic button identity changed before invoke'
 Require-SameShotAnchor $peer $current
 $start=[Diagnostics.Stopwatch]::GetTimestamp()
 Invoke-Owned $actual (Local $English $Chinese) ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{peer=$peer;actual=$current;invokeStartTick=$start;invokeEndTick=[Diagnostics.Stopwatch]::GetTimestamp()}
}
function Diagnostic-Progress($View,[string]$Label,[bool]$Capture){
 $el=Find-Id 'DiagnosticQaProgress';$el=Ensure-HeldVisible $el 'DiagnosticQaProgress' $true
 $peer=Visible-PeerAtProbe $el '4' $false
 Assert-QA ($peer.type -ceq 'ControlType.Text' -and $peer.name -ceq $View.progress) 'actual diagnostic explanatory progress text'
 if($Capture){Save-Shot $Label @($peer)}
 return $peer
}
function Diagnostic-Row($Expected,[int]$Index){
 $id='DiagnosticQaRow-'+$Index
 $el=Find-Id $id;$el=Ensure-HeldVisible $el $id $true
 $row=Visible-PeerAtProbe $el '4' $false
 Assert-QA ($row.type -ceq 'ControlType.ListItem') 'actual diagnostic result row'
 $names=@($Expected.title,$Expected.details,$Expected.evidence)
 $peers=@()
 foreach($name in $names){
  $matches=@(foreach($child in (Find-Id $id).FindAll($Depth,$allCondition)){
   Require-Owned $child
   if($child.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $child.Current.IsOffscreen -and $child.Current.Name -ceq $name){
    Owned-HeldPeerProof $child
   }
  })
  Assert-QA ($matches.Count -eq 1) 'actual unique visible diagnostic row text'
  Require-VisibleShotPeer $matches[0] $script:heldInitialViewport.frame
  $textPeer=$matches[0]
  Assert-QA ($textPeer.left -ge $row.left -and $textPeer.top -ge $row.top -and $textPeer.left+$textPeer.width -le $row.left+$row.width -and $textPeer.top+$textPeer.height -le $row.top+$row.height) 'actual diagnostic row text clipped by row'
  $peers+=@($textPeer)
 }
 Assert-QA (@($peers.runtimeId|Sort-Object -Unique).Count -eq 3) 'actual diagnostic title/details/evidence identities aliased'
 return [ordered]@{index=$Index;row=$row;texts=$peers}
}
function Diagnostic-SummaryState($Expected){
 $dialog=Find-OwnedUniqueId 'DiagnosticQaSummaryDialog';Require-Owned $dialog
 $dp=Owned-HeldPeerProof $dialog
 Require-VisibleShotPeer $dp $script:heldInitialViewport.frame
 Assert-QA ($dp.type -ceq 'ControlType.Window' -and $dp.name -ceq (Local 'Redacted diagnostic summary' '脱敏检测摘要')) 'actual diagnostic summary modal'
 $contentCond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'DiagnosticQaSummaryText')
 $matches=@(foreach($child in $dialog.FindAll($Depth,$contentCond)){
  Require-Owned $child
  if($child.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $child.Current.IsOffscreen){Owned-HeldPeerProof $child}
 })
 Assert-QA ($matches.Count -eq 1 -and (Canonical-ReviewText $matches[0].name) -ceq (Canonical-ReviewText $Expected.text)) 'actual exact owned summary body text (scroll may be longer than visible frame)'
 $name=Local 'Cancel' '取消'
 $ncond=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$name)
 $tcond=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::Button)
 $cond=[System.Windows.Automation.AndCondition]::new($ncond,$tcond)
 $cancel=@(foreach($child in $dialog.FindAll($Depth,$cond)){Require-Owned $child;if(-not $child.Current.IsOffscreen -and $child.Current.Name -ceq $name){$child}})
 Assert-QA ($cancel.Count -eq 1 -and $cancel[0].Current.IsEnabled) 'actual unique visible summary cancel'
 $cp=Owned-HeldPeerProof $cancel[0];Require-VisibleShotPeer $cp $script:heldInitialViewport.frame
 Assert-QA (@($dp.runtimeId,$matches[0].runtimeId,$cp.runtimeId|Sort-Object -Unique).Count -eq 3) 'summary peers runtime identity alias'
 return [ordered]@{dialog=$dp;content=$matches[0];cancel=$cp;button=$cancel[0]}
}
function Diagnostic-Summary([string]$Sig){
 $open=Diagnostic-Button 'DiagnosticQaPreview' 'Preview redacted summary' '预览脱敏摘要'
 $actual=Read-CaseJson ($Sig+'-summary') 8
 $before=Diagnostic-SummaryState $actual
 $shot=Save-OwnedFullFrame ($Sig+'-summary') (Own-Window)
 $after=Diagnostic-SummaryState $actual
 foreach($key in @('dialog','content','cancel')){
  Assert-QA (Same-HeldIdentity $before[$key] $after[$key]) 'actual summary identity changed during screenshot'
  Require-SameShotAnchor $before[$key] $after[$key]
 }
 Require-VisibleShotPeer $after.dialog $shot.frame;Require-VisibleShotPeer $after.cancel $shot.frame
 # Body may be taller than actual dialog scroll viewport. Exact full UIA
 # text is proved; optical screenshot is whole physical window, not claim
 # of all body lines being simultaneously visible.
 Write-NewUtf8 (Join-Path $EvidenceRoot ($Sig+'-summary.uia.json')) ([ordered]@{open=$open;before=[ordered]@{dialog=$before.dialog;content=$before.content;cancel=$before.cancel};after=[ordered]@{dialog=$after.dialog;content=$after.content;cancel=$after.cancel};shot=$shot}|ConvertTo-Json -Depth 14)
 Invoke-Owned $after.button (Local 'Cancel' '取消') ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{actual=$actual;cancelInvoked=$true;sha256=$shot.sha256}
}
function Diagnostic-LifecycleCase {
 Navigate-Owned 'Nav4'
 $rows=@();$i=0;$previous=''
 foreach($stage in @('consent-denied','split','dual-timeout','proxy-auth','stop','stale')){
  $i++;$sig='diagnostic-'+$i+'-'+$stage
  $clear=Recheck-ClearMessage $previous
  $issued=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $armed=Read-CaseJson ($sig+'-armed') 8
  Assert-QA ($armed.stage -ceq $stage -and $armed.ordinal -eq $i -and $armed.frequency -eq $ready.frequency -and
    $armed.view.connected -eq $true -and $armed.view.consent -eq $false -and $armed.view.active -eq $false -and $armed.view.runEnabled -eq $true) 'actual armed diagnostic control'
  $consent=$null
  if($stage -cne 'consent-denied'){$consent=Diagnostic-SelectConsent}
  $action=Diagnostic-Button 'DiagnosticQaRun' 'Run tests' '开始检测'
  $invoked=[Diagnostics.Stopwatch]::GetTimestamp()
  $held=$null;$stop=$null;$resolve=$null
  if($stage -cin @('stop','stale')){
   $held=Read-CaseJson ($sig+'-held') 5
   Assert-QA ($held.view.runState -ceq 'Running' -and $held.view.active -eq $true -and $held.view.stopEnabled -eq $true -and
    $held.view.runEnabled -eq $false -and $held.held -ge 2 -and @($held.view.rows|Where-Object {-not $_.pending}).Count -eq 1) 'actual held diagnostic rows/current consent'
   # The actual stop action/invalidating event must be before the Core IP
   # eight-second independent deadline; don't spend that budget on screenshots.
   if($stage -ceq 'stop'){$stop=Diagnostic-Button 'DiagnosticQaStop' 'Stop' '停止'}
   $resolve=[Diagnostics.Stopwatch]::GetTimestamp()
   Assert-QA (($resolve-[long]$held.StartedTick)/$held.frequency -lt 6) 'actual stop/invalidation before independent IP deadline'
   Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.resolve')) ($sig+'-resolve')
  }
  $done=Read-CaseJson $sig 12;$view=$done.final
  Assert-QA ($done.stage -ceq $stage -and $done.ordinal -eq $i -and $done.frequency -eq $ready.frequency -and $view.processId -eq $script:p.Id -and
    $view.hwnd -eq $script:heldInitialViewport.ownedHwnd -and $view.active -eq $false -and $view.consent -eq $false -and $view.runEnabled -eq $true -and $view.stopEnabled -eq $false) 'actual final diagnostic UI and consent reset'
  $rowProofs=@();$progress=$null;$message=$null;$summary=$null
  if($stage -ceq 'consent-denied'){
   $m=Find-Id 'TypedQaMessage';Require-Owned $m
   $message=Owned-HeldPeerProof $m
   Require-VisibleShotPeer $message $script:heldInitialViewport.frame
   Assert-QA ($message.name -ceq $view.message -and $view.messageOpacity -eq 1) 'actual denied consent feedback'
   Save-Shot $sig @($message)
  }else{
   # Actual full completion/progress statement is unique visible UIA text.
   $progress=Diagnostic-Progress $view $sig $true
   # Keep visible native evidence for the concrete user issue: both exit
   # rows and the expected-204 website; all eleven model rows checked by
   # independent receipt, do not fabricate co-visible optics.
   foreach($ix in @(0,1,2)){$rowProofs+=@(Diagnostic-Row $view.rows[$ix] $ix)}
   if($stage -cin @('split','stale')){$summary=Diagnostic-Summary $sig}
  }
  $ack=[Diagnostics.Stopwatch]::GetTimestamp();$previous=$view.message
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
  $rows+=@([ordered]@{stage=$stage;signal=$sig;issuedTick=$issued;invokeReturnedTick=$invoked;resolveTick=$resolve;ackTick=$ack;
   clearPrevious=$clear;consent=$consent;action=$action;stop=$stop;held=$held;progress=$progress;message=$message;rows=$rowProofs;summary=$summary})
 }
 $complete=Read-CaseJson 'diagnostic-lifecycle-complete' 10
 Assert-QA ($complete.stages -eq 6 -and $complete.syntheticHttpOnly -eq $true -and $complete.forbidden -eq 0 -and $complete.requests -eq 0 -and $complete.traceFailures -eq 0) 'actual complete closed diagnostic lifecycle'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'diagnostic-lifecycle-checks.json') ([ordered]@{frequency=$ready.frequency;rows=$rows;complete=$complete}|ConvertTo-Json -Depth 18)
}

function Recheck-ViewPeers($View,[bool]$Held){
 $h=Own-Window
 Assert-OwnedSafety ([long]$h -eq $script:heldInitialViewport.ownedHwnd -and $View.processId -eq $script:p.Id -and $View.hwnd -eq [long]$h) 'Actual same recheck app'
 $status=Owned-HeldPeerProof (Find-Id 'RecheckQaStatus')
 Require-VisibleShotPeer $status $script:heldInitialViewport.frame
 Assert-QA ($status.type -ceq 'ControlType.Text' -and $status.name -ceq $View.statusText) 'Actual recheck status peer'
 $button=Owned-HeldPeerProof (Find-Id 'TypedQaConnect')
 Assert-QA ($button.type -ceq 'ControlType.Button' -and $button.enabled -is [bool] -and $button.enabled -eq (-not $Held)) 'Actual recheck connect control state'
 $pc=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'RecheckQaBusy')
 $busy=@(foreach($el in $script:w.FindAll($Depth,$pc)){Require-Owned $el;Owned-HeldPeerProof $el})
 Assert-QA ($busy.Count -le 1) 'Actual busy bar uniqueness'
 if($Held){
  Assert-QA ($busy.Count -eq 1 -and $busy[0].type -ceq 'ControlType.ProgressBar') 'Actual held native progress bar absent'
  Require-VisibleShotPeer $busy[0] $script:heldInitialViewport.frame
 }else{
  Assert-QA (@($busy|Where-Object {-not $_.offscreen}).Count -eq 0) 'Actual busy UI still visible'
 }
 $message=$null
 if($View.message){
  $message=Owned-HeldPeerProof (Find-Id 'TypedQaMessage')
  Require-VisibleShotPeer $message $script:heldInitialViewport.frame
  Assert-QA ($message.type -ceq 'ControlType.Text' -and $message.name -ceq $View.message -and $View.messageOpacity -eq 1 -and $View.messageHitTest -eq $true) 'Actual recheck feedback peer'
 }
 return [ordered]@{status=$status;connect=$button;busy=$busy;message=$message;ownedHwnd=[long]$h}
}
function Recheck-SaveOptical([string]$Label,$View,[bool]$Held){
 $prior=Recheck-ViewPeers $View $Held
 $anchors=@($prior.status)
 if($Held){$anchors+=@($prior.busy[0])}
 if($null -ne $prior.message){$anchors+=@($prior.message)}
 Save-Shot $Label $anchors
 $after=Recheck-ViewPeers $View $Held
 foreach($k in @('status','message')){
  if($null -eq $prior[$k]){Assert-QA ($null -eq $after[$k]) 'Actual feedback appeared during optical capture';continue}
  Assert-QA (Same-HeldIdentity $prior[$k] $after[$k]) 'Actual recheck screenshot peer identity changed'
  Require-SameShotAnchor $prior[$k] $after[$k]
 }
 if($Held){
  Assert-QA (Same-HeldIdentity $prior.busy[0] $after.busy[0]) 'Actual busy bar identity changed'
  Require-SameShotAnchor $prior.busy[0] $after.busy[0]
 }
 return [ordered]@{before=$prior;after=$after}
}
function Recheck-ClearMessage([string]$Expected){
 $clock=[Diagnostics.Stopwatch]::StartNew()
 $first=Read-ObserverToast $clock
 $action='AlreadyClear'
 if(-not(Observer-ToastClear $first.raw)){
  Assert-QA ($Expected -and $first.raw.messages.Count -eq 1 -and $first.raw.messages[0].name -ceq $Expected -and $first.raw.dismiss.Count -eq 1) 'Actual prior recheck message/dismiss exact identity'
  $button=$first.raw.dismiss[0];$name=Local 'Dismiss' '关闭提示'
  Require-VisibleShotPeer $first.raw.messages[0] $first.raw.frame
  Require-VisibleShotPeer $button $first.raw.frame
  Invoke-Owned $first.element $name ([System.Windows.Automation.ControlType]::Button)
  $action='InvokeDismiss'
 }
 do{
  Start-Sleep -Milliseconds 60
  $last=(Read-ObserverToast $clock).raw
 }while(-not(Observer-ToastClear $last) -and $clock.Elapsed.TotalSeconds -lt 2)
 Assert-QA (Observer-ToastClear $last) 'Actual prior recheck feedback not cleared'
 return [ordered]@{before=$first.raw;after=$last;action=$action}
}
function Recheck-LifecycleCase {
 Assert-QA ($ready.frequency -eq [Diagnostics.Stopwatch]::Frequency) 'Actual recheck monotonic clock'
 Navigate-Owned 'Nav0'
 $rows=@();$i=0;$previous=''
 foreach($stage in @('cancel','checker-fault','stale-revision-success','stale-endpoint-success','stale-revision-fault','stale-endpoint-fault','success')){
  $i++;$sig='recheck-'+$i+'-'+$stage
  $clear=Recheck-ClearMessage $previous
  $button=Find-Id 'RecheckQaButton'
  $button=Ensure-HeldVisible $button 'RecheckQaButton' $true
  $actionPeer=Visible-PeerAtProbe $button '0' $false
  $issued=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $armed=Read-CaseJson ($sig+'-armed') 10
  Assert-QA ($armed.stage -ceq $stage -and $armed.ordinal -eq $i -and $armed.frequency -eq $ready.frequency -and $armed.baseline.health -ceq 'Reachable' -and
    $armed.baseline.sameEndpoint -eq $true -and $armed.baseline.port -eq 1 -and $armed.baseline.busy -eq $false) 'Actual synthetic recheck armed'
  $button=Find-Id 'RecheckQaButton';Require-Owned $button
  $actual=Owned-HeldPeerProof $button
  Assert-QA (Same-HeldIdentity $actionPeer $actual) 'Actual recheck button changed before invoke'
  Require-SameShotAnchor $actionPeer $actual
  Invoke-Owned $button (Local 'Recheck network' '重新检测网络') ([System.Windows.Automation.ControlType]::Button)
  $invoked=[Diagnostics.Stopwatch]::GetTimestamp()
  $held=Read-CaseJson ($sig+'-held') 10
  Assert-QA ($held.stage -ceq $stage -and $held.ordinal -eq $i -and $held.frequency -eq $ready.frequency -and
    $held.view.health -ceq 'Checking' -and $held.view.modelStatus -ceq (Local 'Checking connectivity' '正在核验网络') -and $held.view.operationPending -eq $true -and
    $held.view.operationCancelled -eq $false -and $held.view.busy -eq $true -and $held.view.busyVisible -eq $true) 'Actual held recheck'
  $heldPeers=Recheck-ViewPeers $held.view $true
  $heldShot=$null
  if($stage -ceq 'cancel'){$heldShot=Recheck-SaveOptical ($sig+'-held') $held.view $true}
  $escape=$null
  if($stage -ceq 'cancel'){
   $h=Own-Window
   [BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
   Start-Sleep -Milliseconds 80
   Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'Actual owned recheck Escape target'
   $start=[Diagnostics.Stopwatch]::GetTimestamp()
   Assert-QA ($start -ge [long]$held.startedTick -and ($start-[long]$held.startedTick)/$held.frequency -lt 15) 'Actual Escape before pending caller deadline'
   [System.Windows.Forms.SendKeys]::SendWait('{ESC}')
   $escape=[ordered]@{startTick=$start;endTick=[Diagnostics.Stopwatch]::GetTimestamp();h=[long]$h;pid=$script:p.Id;frequency=$ready.frequency}
  }
  $resolve=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.resolve')) ($sig+'-resolve')
  $done=Read-CaseJson $sig 12
  Assert-QA ($done.stage -ceq $stage -and $done.ordinal -eq $i -and $done.frequency -eq $ready.frequency -and
    $done.ActionCalls -eq 1 -and $done.ModelCalls -eq 1 -and $done.CheckerCalls -eq 1 -and
    $done.final.busy -eq $false -and $done.final.busyVisible -eq $false -and $done.final.operationPending -eq $false) 'Actual recheck final drain'
  $finishPeers=Recheck-ViewPeers $done.stable $false
  $finalShot=$null
  if($stage -cin @('cancel','checker-fault','stale-endpoint-success','success')){$finalShot=Recheck-SaveOptical $sig $done.stable $false}
  $previous=$done.stable.message
  $ack=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
  $rows+=@([ordered]@{stage=$stage;signal=$sig;issuedTick=$issued;invokeReturnedTick=$invoked;resolveTick=$resolve;ackTick=$ack;
   clearPrevious=$clear;actionPeer=$actionPeer;actualInvokePeer=$actual;heldPeers=$heldPeers;heldOptical=$heldShot;escape=$escape;finalPeers=$finishPeers;finalOptical=$finalShot})
 }
 $complete=Read-CaseJson 'recheck-lifecycle-complete' 10
 Assert-QA ($complete.stages -eq 7 -and $complete.syntheticEvidencePort -eq 1 -and $complete.requests -eq 0 -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0) 'Actual complete recheck lifecycle'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'recheck-lifecycle-checks.json') ([ordered]@{frequency=$ready.frequency;rows=$rows;complete=$complete}|ConvertTo-Json -Depth 18)
}

function Status-LayoutCase {
 # Real owned top-level navigation and existing actual automatic row selection.
 Navigate-Owned 'Nav0'
 $auto=Find-OwnedUniqueId 'StatusQaAutoChoice';$auto=Ensure-HeldVisible $auto 'StatusQaAutoChoice' $true
 $pattern=$null;Require-Owned $auto
 Assert-QA ($auto.Current.IsEnabled -and -not $auto.Current.IsOffscreen -and $auto.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$pattern)) 'Actual visible auto choice unavailable'
 $selection=[System.Windows.Automation.SelectionItemPattern]$pattern;$selection.Select()
 Assert-QA $selection.Current.IsSelected 'Actual automatic choice not selected'
 $rows=@();$i=0
 foreach($stage in @('unavailable','unknown','ready','notrequested','systemproxy','disconnected','settings')){
  $i++;$signal='status-'+$i+'-'+$stage
  if($stage -ceq 'settings'){Navigate-Owned 'Nav3'}
  else{
   # Real page scroll to make the actual header and hero fully visible. No
   # setting or model override; status itself stays outside the ScrollViewer.
   $title=Find-OwnedUniqueId 'StatusQaHeroTitle'
   $null=Ensure-HeldVisible $title 'StatusQaHeroTitle' $true
  }
  $issued=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($signal+'.request')) $signal
  $actual=Read-CaseJson $signal 15
  Assert-QA ($actual.stage -ceq $stage -and $actual.ordinal -eq $i -and $actual.signal -ceq $signal -and $actual.processId -eq $script:p.Id -and
   $actual.hwnd -eq $script:heldInitialViewport.ownedHwnd -and $actual.locale -ceq $Locale -and $actual.layout -ceq $Layout -and $actual.theme -ceq $Theme -and
   $actual.sampling -eq $false -and $actual.port -eq 0 -and $actual.forbidden -eq 0 -and $actual.requests -eq 0 -and $actual.traceFailures -eq 0) 'Actual status/layout provenance'
  $anchorId=if($stage -ceq 'settings'){'StatusQaCloseLabel'}else{'StatusQaPillText'}
  $anchor=Find-OwnedUniqueId $anchorId;$anchor=Ensure-HeldVisible $anchor $anchorId ($stage -ceq 'settings')
  $peer=Visible-PeerAtProbe $anchor $actual.page $false
  $want=if($stage -ceq 'settings'){$actual.closeLabel.text}else{$actual.status.text}
  Assert-QA ($peer.type -ceq 'ControlType.Text' -and $peer.name -ceq $want) 'Actual status/close exact owned semantic text'
  if($stage -cne 'settings'){
   # Anchor optical full frame on status, and independently prove both
   # actual hero text peers visible and exact before capture.
   $hero=@()
   foreach($id in @('StatusQaHeroTitle','StatusQaHeroEyebrow')){
    $el=Find-OwnedUniqueId $id;Require-Owned $el
    $pr=Owned-HeldPeerProof $el
    Require-VisibleShotPeer $pr $script:heldInitialViewport.frame
    $text=if($id -ceq 'StatusQaHeroTitle'){$actual.heroTitle.text}else{$actual.heroEyebrow.text}
    Assert-QA ($pr.type -ceq 'ControlType.Text' -and $pr.name -ceq $text) 'Actual visible natural-case hero text'
    $hero+=@($pr)
   }
  }else{$hero=@()}
  Save-Shot $signal @($peer)
  if($stage -cne 'settings'){
   $after=@(foreach($id in @('StatusQaHeroTitle','StatusQaHeroEyebrow')){Owned-HeldPeerProof (Find-OwnedUniqueId $id)})
   foreach($pr in $after){Require-VisibleShotPeer $pr $script:heldInitialViewport.frame}
   Assert-QA (($after|ConvertTo-Json -Compress) -ceq ($hero|ConvertTo-Json -Compress)) 'Actual hero peer identity/geometry drift around optical capture'
  }else{$after=@()}
  $completed=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($signal+'.ack')) ($signal+'-captured')
  $post=Read-CaseJson ($signal+'-post') 15
  Assert-QA ($post.signal -ceq $signal -and $post.processId -eq $script:p.Id -and $post.hwnd -eq $script:heldInitialViewport.ownedHwnd) 'Exact postcapture owner'
  $rows+=@([ordered]@{stage=$stage;signal=$signal;requestObservedTick=$issued;captureTick=$completed;postObservedTick=[Diagnostics.Stopwatch]::GetTimestamp();heroBefore=$hero;heroAfter=$after})
 }
 $done=Read-CaseJson 'status-layout-complete' 15
 Assert-QA ($done.stages -eq 7 -and $done.syntheticPortZero -eq $true -and $done.forbidden -eq 0 -and $done.requests -eq 0) 'Actual complete status layout lifecycle'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'status-layout-checks.json') ([ordered]@{frequency=[Diagnostics.Stopwatch]::Frequency;rows=$rows;complete=$done}|ConvertTo-Json -Depth 10)
}

function Share-Case {
 ShareDiag-Start
 Assert-QA ($ready.frequency -eq [Diagnostics.Stopwatch]::Frequency) 'exact same actual monotonic clock frequency'
 Share-PhaseReceipt '' 'empty' $shareInitialPhaseTick
 ShareDiag-Step 'initial-phase'
 Select-Profile 'good'
 ShareDiag-Step 'profile-selected'
 $tools=Find-Id TypedQaTools;Invoke-Owned $tools (Local 'Subscription tools' '订阅工具') ([System.Windows.Automation.ControlType]::Button)
 ShareDiag-Step 'tools-invoked'
 $item=Find-OwnedUniqueId ShareQaLibrarySend
 Mark-ShareAction 'ShareQaLibrarySend' $item
 Invoke-Owned $item (Local 'Send to phone' '同步到手机') ([System.Windows.Automation.ControlType]::MenuItem)
 ShareDiag-Step 'library-send-returned'
 $null=Wait-ShareState 'generate-returned' {param($s) (Share-Closed $s 0) -and $s.page -ceq '5' -and @($s.candidates).Count -eq 0} 'cross-page-empty'
 ShareDiag-Step 'cross-page-empty'
 Set-SharePhase both
 ShareDiag-Step 'phase-both-end'
 Share-Action ShareQaAddressRefresh 'Refresh addresses' '刷新网络地址'
 $null=Wait-ShareState 'refresh' {param($s) (Share-Closed $s 0) -and $s.requireExplicit -and $null -eq $s.selected -and @($s.candidates).Count -eq 2} 'ambiguous-no-auto'
 ShareDiag-Finish
 Share-Action ShareQaGenerate 'Generate one-time link' '生成一次性链接'
 $null=Wait-ShareState 'generate-returned' {param($s) (Share-Closed $s 0) -and $null -eq $s.selected} 'ambiguous-no-listener'
 Share-Address '127.0.0.1 (QA adapter A)'
 Share-Action ShareQaGenerate 'Generate one-time link' '生成一次性链接'
 $first=Wait-ShareState 'generate-returned' {param($s) (Share-Active $s 1 'synthetic-A') -and $s.selected -ceq 'synthetic-A'} 'publish-A'
 Share-VerifyQrBounds 'publish-A'
 Share-Action ShareQaCopy 'Copy link' '复制链接'
 $null=Wait-ShareState 'copy' {param($s) (Share-Active $s 1 'synthetic-A') -and $s.transport.copies -eq 1 -and $s.transport.lastCopySha256 -ceq $first.linkSha256} 'copy-current-hash-only'
 Share-Address '127.0.0.2 (QA adapter B)'
 Share-Action ShareQaAddressRefresh 'Refresh addresses' '刷新网络地址'
 $null=Wait-ShareState 'refresh' {param($s) (Share-Active $s 1 'synthetic-A') -and $s.selected -ceq 'synthetic-B' -and $s.revision -eq $first.revision -and $s.linkSha256 -ceq $first.linkSha256} 'different-valid-picker-retains-A'
 Set-SharePhase duplicate
 Share-Action ShareQaCopy 'Copy link' '复制链接'
 $null=Wait-ShareState 'copy' {param($s) Share-DuplicateRevoked $s $first.linkSha256} 'duplicate-copy-revokes-no-clipboard'
 $null=Share-Drained 1 'A-drained'
 Set-SharePhase moved
 Share-Action ShareQaAddressRefresh 'Refresh addresses' '刷新网络地址'
 $null=Wait-ShareState 'refresh' {param($s) (Share-Closed $s 1) -and @($s.candidates|Where-Object {$_.owner -ceq 'synthetic-C'}).Count -eq 1} 'moved-owner'
 Share-Address '127.0.0.1 (QA adapter C)'
 Share-Action ShareQaGenerate 'Generate one-time link' '生成一次性链接'
 $second=Wait-ShareState 'generate-returned' {param($s) (Share-Active $s 2 'synthetic-C') -and $s.revision -gt $first.revision -and $s.linkSha256 -cne $first.linkSha256} 'publish-new-C'
 Share-VerifyQrBounds 'publish-new-C'
 # Do NOT use raw UIA enumeration/screenshots or stdout while active. Exact live
 # link and confirmation code are transferred only in this process memory via
 # actual owned UIA controls, consumed by actual app receiver, never archived.
 $invite=$null;$shortCode=$null
 try{
  $invite=Share-SecretValue 'ShareQaLink'
  Assert-QA ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($invite))).ToLowerInvariant() -ceq $second.linkSha256) 'actual invite hash mismatch'
  $codePeer=Find-Id 'ShareQaCode';Require-Owned $codePeer;$null=Ensure-HeldVisible $codePeer 'ShareQaCode' $true
  $codePeer=Find-Id 'ShareQaCode';Require-Owned $codePeer
  $match=[regex]::Match($codePeer.Current.Name,'([0-9]{6})$')
  Assert-QA $match.Success 'actual sender confirmation code unavailable';$shortCode=$match.Groups[1].Value
  Share-Expand 'ShareQaReceiveSection'
  Share-SetSecret 'ShareQaReceiveLink' $invite
  Share-SetSecret 'ShareQaReceiveCode' $shortCode
  Share-Action ShareQaReceive 'Receive and preview' '接收并预览'
 }finally{$invite=$null;$shortCode=$null;$match=$null}
 $null=Wait-ShareState 'receive-preview' {param($s) $s.receivedExactSynthetic -and $s.receivePreviewCount -eq 1 -and $s.receiveConfirmVisible -and $s.inputLinkCleared -and $s.inputCodeCleared -and $s.transport.receiveAttempts -eq 1} 'actual-encrypted-one-time-preview'
 Share-Expand 'ShareQaSendSection'
 $null=Share-Drained 2 'C-natural-drain'
 Set-SharePhase single
 Share-Action ShareQaAddressRefresh 'Refresh addresses' '刷新网络地址'
 $null=Wait-ShareState 'refresh' {param($s) (Share-Closed $s 2)} 'A-new-pick'
 Share-Address '127.0.0.1 (QA adapter A)'
 Share-Action ShareQaGenerate 'Generate one-time link' '生成一次性链接'
 $third=Wait-ShareState 'generate-returned' {param($s) (Share-Active $s 3 'synthetic-A') -and $s.revision -gt $second.revision -and $s.linkSha256 -cne $second.linkSha256} 'publish-A-again'
 Share-VerifyQrBounds 'publish-A-again'
 Set-SharePhase unexpected-read-fault
 Share-Action ShareQaCopy 'Copy link' '复制链接'
 $null=Wait-ShareState 'copy' {param($s) (Share-Closed $s 3) -and $s.readFailed -and $s.transport.copies -eq 1 -and $s.codeEmpty} 'unexpected-read-fault-revokes'
 $final=Share-Drained 3 'all-owned-listeners-drained'
 Assert-QA ($final.inputLinkCleared -and $final.inputCodeCleared -and $final.transport.receiveAttempts -eq 1) 'secret-free final state'
 # Actual full frame AFTER all known invitations cleared; no live invite pixels.
 $status=Find-Id ShareQaStatus;Require-Owned $status;$status=Ensure-HeldVisible $status 'ShareQaStatus' $true
 $peer=Visible-PeerAtProbe $status '5' $false
 $toastBefore=Share-SafeToastClear
 Save-Shot 'share-revoked-safe' @($peer)
 $clock=[Diagnostics.Stopwatch]::StartNew();$toastAfter=(Read-ObserverToast $clock).raw
 Assert-QA ((Observer-ToastClear $toastAfter) -and $toastAfter.ownedHwnd -eq $toastBefore.ownedHwnd -and ($toastAfter.frame|ConvertTo-Json -Compress) -ceq ($toastBefore.frame|ConvertTo-Json -Compress)) 'Actual unobstructed revoked viewport post-capture proof'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'share-lifecycle-checks.json') ([ordered]@{frequency=[Diagnostics.Stopwatch]::Frequency;checks=@($script:shareChecks.ToArray());actions=@($script:shareActions.ToArray());phases=@($script:sharePhases.ToArray());qrBounds=@($script:shareQrBounds.ToArray());finalToastBefore=$toastBefore;finalToastAfter=$toastAfter}|ConvertTo-Json -Depth 15)
}

$knotHelper=Join-Path $PSScriptRoot 'Test-KnotLifecycleUiCase.Helpers.ps1'
$knotInfo=Get-Item -LiteralPath $knotHelper -Force
Assert-OwnedSafety (-not $knotInfo.PSIsContainer -and ($knotInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $knotInfo.Length -eq 14757 -and $knotInfo.Length -le 256KB -and (Get-FileHash -LiteralPath $knotHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq '8c05728be793ff2bb5be7a973d662c9215089537f767aa245cb8e37fcb2f434a') 'actual exact Knot lifecycle helper mismatch'
. $knotHelper
$reviewHelper=Join-Path $PSScriptRoot 'Test-ReviewedProfileUiCase.Helpers.ps1'
$reviewHelperInfo=Get-Item -LiteralPath $reviewHelper -Force
Assert-OwnedSafety (-not $reviewHelperInfo.PSIsContainer -and ($reviewHelperInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and
 $reviewHelperInfo.Length -eq 42624 -and $reviewHelperInfo.Length -le 256KB -and
 (Get-FileHash -LiteralPath $reviewHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq 'd73d6d8c8e649da677e7ad005017251da984c93b984e7c00ea3ef45f3b446a1a') 'actual exact reviewed helper input mismatch'
. $reviewHelper
$nodeQualityHelper=Join-Path $PSScriptRoot 'Test-NodeQualityUiCase.Helpers.ps1'
$nodeQualityInfo=Get-Item -LiteralPath $nodeQualityHelper -Force
Assert-OwnedSafety (-not $nodeQualityInfo.PSIsContainer -and ($nodeQualityInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and
 $nodeQualityInfo.Length -eq 65797 -and $nodeQualityInfo.Length -le 256KB -and
 (Get-FileHash -LiteralPath $nodeQualityHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq '104c937c2aefb46175c7dba5084bfd8c8118b79946580e6c72093055f16bab7f') 'actual exact node-quality helper input mismatch'
. $nodeQualityHelper
$proxyHelper=Join-Path $PSScriptRoot 'Test-ProxyRecoveryUiCase.Helpers.ps1'
$proxyInfo=Get-Item -LiteralPath $proxyHelper -Force
Assert-OwnedSafety (-not $proxyInfo.PSIsContainer -and ($proxyInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $proxyInfo.Length -eq 9009 -and $proxyInfo.Length -le 256KB -and (Get-FileHash -LiteralPath $proxyHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq '89d0ff44aa6326ada371810c5dfc5379acf590b2a0d55a2f3e4bf6a93881c9c0') 'actual exact proxy helper input mismatch'
. $proxyHelper
$domainHelper=Join-Path $PSScriptRoot 'Test-DomainRecoveryUiCase.Helpers.ps1'
$domainInfo=Get-Item -LiteralPath $domainHelper -Force
Assert-OwnedSafety (-not $domainInfo.PSIsContainer -and ($domainInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $domainInfo.Length -eq 10551 -and $domainInfo.Length -le 256KB -and (Get-FileHash -LiteralPath $domainHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq '864d23b85ded31ff64bcec493113edb49b1ced9060bf956047dbe88fbc797225') 'actual exact domain helper input mismatch'
. $domainHelper
$startupHelper=Join-Path $PSScriptRoot 'Test-StartupNetworkUiCase.Helpers.ps1'
$startupInfo=Get-Item -LiteralPath $startupHelper -Force
Assert-OwnedSafety (-not $startupInfo.PSIsContainer -and ($startupInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $startupInfo.Length -eq 13247 -and $startupInfo.Length -le 256KB -and (Get-FileHash -LiteralPath $startupHelper -Algorithm SHA256).Hash.ToLowerInvariant() -ceq '3f9f22196f16fbef0dfa6c4f8bd5788507bf83858489a00189bace4ad6246e4c') 'actual exact startup helper input mismatch'
. $startupHelper

try{
 # Only a proved prelaunch-unassociated failure permits the old normal
 # startup. Once assignment succeeds, retain the handle and require every
 # initial/app/final job identity query; never fall back after association.
 $jobProof.attempted=$true
 try{
  $jobHandle=[BatchACaseJob]::Begin()
  $jobProof.handleCreated=$true;$jobProof.driverAssigned=$true
 }catch{
  $cause=$_.Exception;$unavailable=$null
  while($null -ne $cause){
   if($cause -is [BatchACaseJob+PrelaunchUnavailableException]){$unavailable=$cause;break}
   $cause=$cause.InnerException
  }
  if($null -eq $unavailable){$script:unsafeCase=$true;$jobProof.error='prelaunch-association-uncertain';throw}
  $jobProof.prelaunchUnavailable=$true;$jobProof.prelaunchCleanupVerified=$true
  $jobProof.prelaunchReason=$unavailable.Reason;$jobProof.prelaunchFailureCode=$unavailable.NativeErrorCode
  $jobProof.prelaunchHadHandle=$unavailable.HadHandle;$jobProof.prelaunchMemberKnownFalse=$unavailable.MemberKnownFalse;$jobProof.prelaunchHandleClosed=$unavailable.HandleClosed
  $jobProof.error='proved-prelaunch-unassociated'
 }
 if($jobProof.driverAssigned){
  try{
   [BatchACaseJob]::RequireDriverMemberOrThrow($jobHandle)
   $jobProof.driverMemberVerified=$true
   Assert-OwnedSafety $jobProof.driverMemberVerified 'initial driver job membership not proven'
   $jobProof.initial=Job-View ([BatchACaseJob]::Read($jobHandle))
   $jobProof.initialVerified=((Job-ExactPids $jobProof.initial @([long]$PID)) -and $jobProof.initial.totalProcesses -eq 1)
   Assert-OwnedSafety $jobProof.initialVerified 'initial assigned driver accounting not exact'
  }catch{$script:unsafeCase=$true;$jobProof.error='assigned-driver-query-failed';throw}
  $jobProof.error='none'
  # Direct executable launch has the same exact file/cwd/no arguments and
  # inherited child environment; avoids a shell-broker launch out of job.
  $startInfo=[Diagnostics.ProcessStartInfo]::new()
  $startInfo.FileName=$AppPath;$startInfo.WorkingDirectory=(Split-Path $AppPath -Parent)
  $startInfo.UseShellExecute=$false
  $jobProof.launchMethod='direct-associated'
  $appStartAttempted=$true
  $script:p=[Diagnostics.Process]::Start($startInfo)
  Assert-OwnedSafety ($null -ne $script:p) 'contained app launch did not return process'
  try{
   [BatchACaseJob]::RequireMemberOrThrow($jobHandle,$script:p.Handle)
   $jobProof.appMember=$true
   Assert-OwnedSafety $jobProof.appMember 'actual app not contained in assigned job'
   $jobProof.launch=Job-View ([BatchACaseJob]::Read($jobHandle))
   $jobProof.launchVerified=($jobProof.initialVerified -and (Job-ExactPids $jobProof.launch @([long]$PID,[long]$script:p.Id)) -and $jobProof.launch.totalProcesses -eq 2)
   Assert-OwnedSafety $jobProof.launchVerified 'assigned job launch accounting not exact'
  }catch{$script:unsafeCase=$true;$jobProof.error='assigned-app-query-failed';throw}
 }else{
  throw 'Traffic UI QA requires contained driver/app; pre-launch job unavailable'
 }


 Initialize-OwnedViewport
 $ready=Read-CaseJson 'ready' 30
 Require-Hashes $ready;Require-Layout $ready
 Assert-QA ($ready.mode -ceq $Mode -and $ready.view.requests -eq 0 -and $ready.view.forbidden -eq 0 -and $ready.view.traceFailures -eq 0 -and
    (@($ready.durable.records).Count -eq 3 -or $Mode -cin $featureReopen) -and @($ready.durable.routes).Count -eq 1) 'actual synthetic startup fixture'
 $null=Own-Window
 Save-Shot 'ready' @((Peer-Proof (Find-Id TypedQaList)))
 if($Mode -cin $featureModes){Feature-Case $ready}
 elseif($Mode -cin @('route-editor','route-editor-reopen')){Route-EditorCase $ready}
 elseif($Mode -ceq 'network-reopen'){Network-ReopenCase $ready}
 elseif($Mode -ceq 'reviewed-profile-reopen'){ReviewQa-ReopenCase $ready}
 elseif($Mode -cin @('node-quality-selection','node-selection-intent')){NodeQa-Case}
 elseif($Mode -cin @('proxy-snapshot','proxy-recovery')){ProxyQa-Case}
 elseif($Mode -ceq 'domain-rule-recovery'){DomainQa-Case}
 elseif(@(StartupQa-Stages).Count){StartupQa-Case}
 elseif($Mode -ceq 'reopen'){
  foreach($n in @('subscriptions.bin','app-routes.bin','preferences.bin')){Assert-QA ($ready.durable.hashes.$n -ceq $reopenHashes.$n) 'actual fresh process reopened exact prior bytes'}

  $good=Durable-Row $ready 'QA Good'
  $prefs=$ready.durable.preferences
  Assert-QA (@($good.nodes).Count -eq 3 -and $ready.view.usable -eq $true -and $ready.view.requiresReopen -eq $false) 'fresh reopen did not restore updated library'
  Assert-QA ($prefs.subscriptionId -ceq $good.Id -and $prefs.nodeId -ceq $good.nodes[0].Id -and $prefs.chainSubscriptionId -ceq $good.Id -and
   $prefs.chainNodeId -ceq $good.nodes[1].Id -and $ready.view.selected -ceq $prefs.subscriptionId -and $ready.view.fixedNode -ceq $prefs.nodeId -and
   $ready.view.chainSubscription -ceq $prefs.chainSubscriptionId -and $ready.view.chainNode -ceq $prefs.chainNodeId) 'actual decoded and visible fixed/chain reopen'

 }else{
  $before=Durable-Row $ready 'QA Good'
  Assert-QA (@($before.nodes).Count -eq 2 -and $ready.view.usable -eq $true -and $ready.view.requiresReopen -eq $false) 'fresh base record'
  if($Mode -ceq 'camera-clipboard-privacy'){Camera-PrivacyCase $ready}
  elseif($Mode -ceq 'inspector-session-lease'){Inspector-Case}
  elseif($Mode -ceq 'home-applied-exit-member'){Dashboard-Case}
  elseif($Mode -ceq 'update-installer-lease'){UpdateInstaller-Case}
  elseif($Mode -cin @('reviewed-profile-import-undo','reviewed-direct-ingress')){ReviewQa-Case}
  elseif($Mode -ceq 'network-settings'){Network-SettingsCase}
  elseif($Mode -ceq 'status-layout'){Status-LayoutCase}
  elseif($Mode -ceq 'knot-lifecycle'){Knot-LifecycleCase}
  elseif($Mode -ceq 'recheck-lifecycle'){Recheck-LifecycleCase}
  elseif($Mode -ceq 'diagnostics-lifecycle'){Diagnostic-LifecycleCase}
  elseif($Mode -ceq 'share-lifecycle'){Share-Case}
  elseif($Mode -ceq 'selected-all'){
   Refresh-Selected 'bad'
   $one=Read-Operation 1 (Summary 0 0 0 1) 1
   $p1=Check-RowMeta $one 'QA Bad' (Local 'Invalid profile' '配置无效')
   Check-HashSame $ready $one 'subscriptions.bin';Check-HashSame $ready $one 'app-routes.bin'
   Select-Profile 'good'
   # Explicit actual UIA node selection is mandatory before all. If tag is
   # not realized on this newly selected list, fail rather than force model state.
   $node=Find-Id 'TypedQa-node-fixed-main' $script:w 4
   Require-Owned $node
   $sel=$null
   Assert-QA ($node.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem -and $node.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'actual fixed node selection'
   ([System.Windows.Automation.SelectionItemPattern]$sel).Select()
   Assert-QA (([System.Windows.Automation.SelectionItemPattern]$sel).Current.IsSelected) 'actual fixed node not selected'
   $nodeList=Find-Id TypedQaNodes
   $container=([System.Windows.Automation.SelectionItemPattern]$sel).Current.SelectionContainer;Require-Owned $container
   Assert-QA (($container.GetRuntimeId() -join ':') -ceq ($nodeList.GetRuntimeId() -join ':')) 'actual fixed node belongs to different control'
   Refresh-All
   Review-Decision $true
   $two=Read-Operation 2 (Summary 1 0 0 1) 3
   $p2=Check-RowMeta $two 'QA Bad' (Local 'Invalid profile' '配置无效')
   $p3=Check-RowMeta $two 'QA Good' (Local 'Updated' '已更新')
   $after=Durable-Row $two 'QA Good'
   Assert-QA ($before.Id -ceq $after.Id -and @($after.nodes).Count -eq 3 -and $two.view.selected -ceq $before.Id -and
     $two.view.fixedNode -ceq $before.nodes[0].Id -and $two.view.chainSubscription -ceq $before.Id -and $two.view.chainNode -ceq $before.nodes[1].Id) 'fixed and chain exact identity preserved'
   foreach($nodeBefore in $before.nodes){Assert-QA (@($after.nodes|Where-Object {$_.Id -ceq $nodeBefore.Id -and $_.Name -ceq $nodeBefore.Name}).Count -eq 1) 'stable node lost'}
   Check-HashChanged $one $two 'subscriptions.bin';Check-HashSame $ready $two 'app-routes.bin'
   Write-NewUtf8 (Join-Path $EvidenceRoot 'actual-row-peers.json') (@($p1,$p2,$p3)|ConvertTo-Json -Depth 8)
  }elseif($Mode -ceq 'review-persistence'){
   Refresh-Selected 'good';Review-Decision $false
   $one=Read-Operation 1 (Summary 0 0 1 0) 1
   $declined=Check-RowMeta $one 'QA Good' (Local 'Kept current' '保留原配置')
   Refresh-Selected 'good'
   $two=Read-Operation 2 (Local 'The subscription update review could not be completed. Saving has not started.' '订阅更新预览未能完成，尚未开始保存。') 2
   Refresh-Selected 'good';Review-Decision $true
   $three=Read-Operation 3 (Local 'Could not confirm that the local subscription save completed. Reopen Weave and verify it before continuing; do not retry blindly.' '无法确认本地订阅保存阶段完成。请重新打开 Weave 核对后再继续，不要直接重试。') 3
   foreach($res in @($one,$two,$three)){Check-HashSame $ready $res 'subscriptions.bin';Check-HashSame $ready $res 'app-routes.bin';Check-HashSame $ready $res 'preferences.bin'}
   foreach($res in @($two,$three)){
    $row=Current-Row $res 'QA Good'
    Assert-QA (-not $row.meta.EndsWith(' · '+(Local 'Network unavailable' '网络不可用')) -and -not $row.meta.EndsWith(' · '+(Local 'Kept current' '保留原配置'))) 'stale or false remote label after local phase'
   }
   Write-NewUtf8 (Join-Path $EvidenceRoot 'actual-row-peers.json') ($declined|ConvertTo-Json -Depth 8)
  }elseif($Mode -ceq 'stale'){
   Refresh-Selected 'good'
   $one=Read-Operation 1 (Local 'The subscription changed during review. Load it again.' '订阅在预览期间已变化，请重新读取') 1
   Check-HashSame $ready $one 'subscriptions.bin';Check-HashSame $ready $one 'app-routes.bin'
   Assert-QA (@((Current-Row $one 'QA Good').nodes).Count -eq 2) 'stale replacement reached new nodes'
  }elseif($Mode -ceq 'cancel'){
   Refresh-Selected 'good';$held=Wait-ActualRequest 1
   $h=Own-Window
   [BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
   Start-Sleep -Milliseconds 80
   Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'own HWND required for actual Escape'

   $escapeStart=[Diagnostics.Stopwatch]::GetTimestamp()
   Assert-QA ((($escapeStart-[long]$held.startedTick)*1000.0/$held.frequency) -ge 0 -and (($escapeStart-[long]$held.startedTick)*1000.0/$held.frequency) -lt 15000) 'actual Escape must precede pending request deadline'
   [System.Windows.Forms.SendKeys]::SendWait('{ESC}')
   $escapeEnd=[Diagnostics.Stopwatch]::GetTimestamp()
   Write-NewUtf8 (Join-Path $EvidenceRoot 'actual-owned-escape.json') ([ordered]@{requestId=1;startTick=$escapeStart;endTick=$escapeEnd;frequency=[Diagnostics.Stopwatch]::Frequency;ownedPid=$script:p.Id;ownedHwnd=[long]$h;held=$held}|ConvertTo-Json -Depth 10)
   $one=Read-Operation 1 (Cancel-Message 0) 1
   Check-HashSame $ready $one 'subscriptions.bin';Check-HashSame $ready $one 'app-routes.bin'
   Refresh-Selected 'good';Review-Decision $true
   $two=Read-Operation 2 (Cancel-Message 1) 2
   Check-HashChanged $one $two 'subscriptions.bin';Check-HashSame $ready $two 'app-routes.bin'
   Assert-QA (@((Durable-Row $two 'QA Good').nodes).Count -eq 3 -and @((Current-Row $two 'QA Good').nodes).Count -eq 3 -and $two.view.usable -eq $true) 'acknowledged cancel suppressed durable publication'
  }elseif($Mode -ceq 'observer'){
   Prepare-ObserverDomain
   Refresh-Selected 'good';Review-Decision $true
   $one=Read-Operation 1 (Local 'The subscription library did not fully refresh. The subscriptions were saved. Exit Weave and reopen it. Connecting and changes to subscriptions, routing, and connection preferences are paused until then. You can still disconnect an active session.' '订阅列表未完整刷新。已保存的数据仍在；请退出并重新打开 Weave。重新打开前不能连接或修改订阅、分流和连接偏好，已连接的会话仍可断开。') 1
   Check-HashChanged $ready $one 'subscriptions.bin';Check-HashSame $ready $one 'app-routes.bin'
   Assert-QA (@((Durable-Row $one 'QA Good').nodes).Count -eq 3 -and $one.view.usable -eq $false -and $one.view.requiresReopen -eq $true) 'durable observer failure did not enter hold'

   Dismiss-ObserverToast $one
   $hold=Hold-Controls
   Write-NewUtf8 (Join-Path $EvidenceRoot 'actual-hold-peers.json') ($hold|ConvertTo-Json -Depth 10)

  }
 }
 $null=Own-Window
 Assert-QA ($script:p.CloseMainWindow()) 'owned typed app rejected close'
 Assert-QA ($script:p.WaitForExit(10000)) 'owned typed app did not drain'
 Assert-QA ($script:p.ExitCode -eq 0) 'owned typed app abnormal exit'
 $normalAppClose=$true;$caseBodyCompleted=$true
 'Body completed; final cleanup/evidence pending.'|Set-Content -LiteralPath (Join-Path $EvidenceRoot 'case-body-exit.txt') -Encoding utf8
}catch{
 if($Mode -ceq 'share-lifecycle'){ShareDiag-Caught $_}
 $primaryFailure=if($Mode -ceq 'share-lifecycle' -or $privateFeature){[ordered]@{stage='case-body';type=$_.Exception.GetType().Name;errorId='share-native-control-failed';message='Owned Share control failed; see sanitized actual trace.'}}else{Failure-Info 'case-body' $_}
 Preserve-TypedRed
 $primaryFailure|ConvertTo-Json -Compress|Write-Output
 if($Mode -ceq 'share-lifecycle' -or $privateFeature){throw 'Owned private synthetic case failed; sanitized receipt only'}else{throw}
}finally{
 $appFinal=[ordered]@{mode=$Mode;locale=$Locale;startAttempted=$appStartAttempted;started=($null -ne $script:p);ownedProcessId=$null;cleanupKillRequested=$false;cleanupKillFailed=$false;drained=$false;actualExitCode=$null;normalClose=$normalAppClose;cleanupCompleted=$false;unsafeContinuation=$script:unsafeCase;job=$jobProof;bodyCompleted=$caseBodyCompleted;primaryFailure=$primaryFailure;finalizationErrors=@()}
 # Each fallible stage has its own boundary: failure is retained and unsafe,
 # but must not suppress later handle/trace/child-environment cleanup.
 try{
  if($script:p){
   $appFinal.ownedProcessId=$script:p.Id
   if(-not $script:p.HasExited){
    $appFinal.cleanupKillRequested=$true
    try{$script:p.Kill($true)}catch{$appFinal.cleanupKillFailed=$true;throw}
    if(-not $script:p.WaitForExit(10000)){throw 'Owned app process cleanup did not drain'}
   }
   $appFinal.drained=$script:p.HasExited
   if($appFinal.drained){$appFinal.actualExitCode=$script:p.ExitCode;$appFinal.cleanupCompleted=$true}
  }
 }catch{
  $script:unsafeCase=$true;$appFinal.cleanupCompleted=$false
  $finalizationErrors+=@(Failure-Info 'owned-app-drain' $_)
 }
 if($script:p){
  try{$script:p.Dispose()}catch{
   $script:unsafeCase=$true;$appFinal.cleanupCompleted=$false
   $finalizationErrors+=@(Failure-Info 'owned-app-dispose' $_)
  }
 }
 # No further process launch follows final job accounting/closure. The
 # managed void call validates the native Boolean inside C#, avoiding an
 # assignment of a static Boolean DLR return in PowerShell cleanup.
 if($jobHandle -ne [IntPtr]::Zero){
  try{
   $end=[DateTime]::UtcNow.AddSeconds(3)
   do{
    $jobProof.final=Job-View ([BatchACaseJob]::Read($jobHandle))
    $jobProof.drainVerified=($jobProof.launchVerified -and (Job-ExactPids $jobProof.final @([long]$PID)) -and
     $jobProof.final.totalProcesses -ge $jobProof.launch.totalProcesses)
    if($jobProof.drainVerified -or -not $jobProof.launchVerified){break}
    Start-Sleep -Milliseconds 50
   }while([DateTime]::UtcNow -lt $end)
   if(-not $jobProof.drainVerified){
    $jobProof.error='contained-job-drain-not-proven';$script:unsafeCase=$true
    $finalizationErrors+=@([ordered]@{stage='owned-job-drain';type='Unverified';errorId='contained-job-drain-not-proven';message='No exact final sole-driver accounting proof.'})
   }
  }catch{
   $jobProof.error='final-job-query-failed';$script:unsafeCase=$true
   $finalizationErrors+=@(Failure-Info 'owned-job-final-query' $_)
  }finally{
   try{
    [BatchACaseJob]::CloseOwnedJobOrThrow($jobHandle)
    $jobProof.handleClosed=$true
   }catch{
    $jobProof.handleClosed=$false;$jobProof.error='owned-job-handle-close-failed';$script:unsafeCase=$true
    $finalizationErrors+=@(Failure-Info 'owned-job-handle-close' $_)
   }finally{$jobHandle=[IntPtr]::Zero}
  }
 }
 try{
  $tracePath=Join-Path $CaseRoot 'typed-refresh-native-trace.jsonl'
  if(Test-Path -LiteralPath $tracePath -PathType Leaf){Copy-BoundedRaw $tracePath (Join-Path $EvidenceRoot 'typed-refresh-native-trace.jsonl') 2097152}
  elseif($caseBodyCompleted){throw 'Completed canonical trace absent'}


  $names=@('ready','case-failed','held-request-1','operation-1','operation-2','operation-3','operation-failed-1','operation-failed-2','operation-failed-3')
  if($Mode -ceq 'network-settings'){$names+=@('network-settings-complete','settings-focus-failed');$ix=0;foreach($st in @('cidr-short-v4','cidr-scoped-v6','cidr-valid-pair','cidr-after-valid','dns-query','dns-bracket','dns-valid','dns-zone','dns-reconnect','dns-disconnect')){$ix++;$sig='settings-'+$ix+'-'+$st;$names+=@($sig,($sig+'-armed'),($sig+'-precondition'));if($st -cin @('dns-query','dns-bracket','dns-zone','dns-reconnect')){$names+=@($sig+'-focus-post')}}}
  if($Mode -ceq 'status-layout'){$sigs=@('status-1-unavailable','status-2-unknown','status-3-ready','status-4-notrequested','status-5-systemproxy','status-6-disconnected','status-7-settings');$names+=@('status-layout-red','status-layout-complete')+$sigs+@($sigs|ForEach-Object{$_+'-post'})}
  if($Mode -ceq 'knot-lifecycle'){
   $names+=@('knot-lifecycle-complete','knot-close','knot-close-failed','knot-layout-failed')
   $ix=0;foreach($st in @('connecting','page-hidden','page-return','minimized','restored','compact','wide','hidden-transition','connected-return','idle')){$ix++;$sig='knot-'+$ix+'-'+$st;$names+=@($sig);if($st -cne 'minimized'){$names+=@($sig+'-post')}}
   $ledger=Join-Path $CaseRoot 'knot-render-ledger.json'
   if(Test-Path -LiteralPath $ledger -PathType Leaf){Copy-BoundedRaw $ledger (Join-Path $EvidenceRoot 'app-knot-render-ledger.json') 2097152}
   if($caseBodyCompleted -and (-not(Test-Path -LiteralPath $ledger -PathType Leaf) -or -not(Test-Path -LiteralPath (Join-Path $CaseRoot 'knot-close.json') -PathType Leaf) -or (Test-Path -LiteralPath (Join-Path $CaseRoot 'knot-close-failed.json')))){throw 'Actual Knot close renderer ledger/fence missing or failed'}
  }
  if($Mode -ceq 'recheck-lifecycle'){
   $names+=@('recheck-lifecycle-complete');$ix=0;foreach($st in @('cancel','checker-fault','stale-revision-success','stale-endpoint-success','stale-revision-fault','stale-endpoint-fault','success')){$ix++;$sig='recheck-'+$ix+'-'+$st;$names+=@($sig,($sig+'-armed'),($sig+'-held'))}
  }
  if($Mode -cin @('route-editor','route-editor-reopen')){
   $names+=@('route-editor-complete');$ix=0;$stages=if($Mode -ceq 'route-editor'){@('invalid-add','cancel','stale','save')}else{@('reopen-inspect')}
   foreach($st in $stages){$ix++;$sig='route-edit-'+$ix+'-'+$st;$names+=@($sig,($sig+'-armed'))
    if($st -cne 'invalid-add'){$names+=@($sig+'-opened')}
    if($st -cin @('cancel','stale','save')){$names+=@($sig+'-selection')}
    if($st -ceq 'stale'){$names+=@($sig+'-stale')}}
  }
  if($Mode -ceq 'diagnostics-lifecycle'){
   $names+=@('diagnostic-lifecycle-complete');$ix=0;foreach($st in @('consent-denied','split','dual-timeout','proxy-auth','stop','stale')){$ix++;$sig='diagnostic-'+$ix+'-'+$st;$names+=@($sig,($sig+'-armed'),($sig+'-held'),($sig+'-summary'))}
  }
  if($Mode -ceq 'camera-clipboard-privacy'){$names+=@('camera-start-held','camera-preview-1','camera-dispose-held','camera-blocked','camera-ended-1','camera-fresh-started','camera-preview-2','camera-ended-2','camera-clipboard-1','camera-clipboard-2','privacy-armed','privacy-browser-held','privacy-closed-1','privacy-closed-2','privacy-closed-3','camera-privacy-complete')}
  if($Mode -cin @('reviewed-profile-import-undo','reviewed-direct-ingress')){
   $pre=if($Mode -ceq 'reviewed-profile-import-undo'){'review'}else{'direct'}
   $rs=if($pre -ceq 'review'){@('http-all','http-429','http-503','too-large','deadline','caller-cancel','decline','approve','undo-protected','undo-stale','undo-decline','undo-restore','ack-hold')}else{@('url-unchanged','url-decline','url-confirm','paste-unchanged','file-add','file-change','drop-review','url-stale','move-bad','collision-add')}
   $names+=@('review-import-armed','review-import-complete');$ix=0
   foreach($st in $rs){$sig=$pre+'-'+(++$ix)+'-'+$st;$names+=@($sig,($sig+'-armed'))
    if($st -cin @('undo-stale','url-stale','collision-add')){$names+=@($sig+'-injected')}
    if($st -cin @('decline','approve','ack-hold','url-decline','url-confirm','file-change','drop-review','url-stale','move-bad')){$names+=@('review-body-'+$st)}
    if($st.StartsWith('undo-')){$names+=@('review-undo-'+$st)}
    if($st -cin @('caller-cancel','collision-add')){$names+=@('review-http-held-'+$st)}}
   if($pre -ceq 'review'){for($i=4;$i -le 8;$i++){$names+=@(('operation-'+$i),('operation-failed-'+$i))}}
   else{$names+=@('review-drag-capability','review-drag-press','review-drag-start')}
  }
  if($Mode -ceq 'import-ingress'){$names+=@('feature-named-review')}
  if($Mode -ceq 'reviewed-profile-reopen'){$names+=@('review-reopen-armed','review-reopen-undo','review-reopen-route','review-reopen-complete')}
  if($Mode -cin @('node-quality-selection','node-selection-intent')){
   $qs=if($Mode -ceq 'node-quality-selection'){@('filtered','filtered-report','cancel','stale-worker','full','full-report-retire','invalid')}else{@('passive','right-copy','range','click','enter','menu-aba')}
   $names+=@('node-quality-armed','node-quality-complete')+@(NodeQa-VisualNames $Mode);$ix=0
   foreach($st in $qs){$sig='node-quality-'+(++$ix)+'-'+$st;$names+=@($sig,($sig+'-armed'))
    if($st -cin @('filtered','stale-worker','full-report-retire','menu-aba')){$names+=@($sig+'-injected')}
    if($st -cin @('filtered','cancel','stale-worker')){$names+=@('node-quality-held-'+$st)}
    if($st -cin @('filtered-report','full-report-retire')){$names+=@('node-quality-modal-'+$st)}
    if($st -ceq 'stale-worker'){$names+=@('node-quality-progress-held')}
    if($st -ceq 'full-report-retire'){$names+=@('node-quality-retired')}
    if($st -ceq 'menu-aba'){$names+=@('node-menu-closed-held')}}
  }
  if($Mode -cin @('proxy-snapshot','proxy-recovery')){
   $pss=if($Mode -ceq 'proxy-snapshot'){@('live','read-stale','revision','replacement','close-pending')}else{@('local-retry','broker-retry','both-fail','foreign','unconfirmed','unexpected')}
   $names+=@('proxy-armed','proxy-complete');$ix=0
   foreach($st in $pss){$sig='proxy-'+(++$ix)+'-'+$st;$names+=@($sig,($sig+'-armed'))
    if($Mode -ceq 'proxy-snapshot'){$names+=@(($sig+'-opened'),($sig+'-closed'));if($st -cne 'read-stale'){$names+=@($sig+'-probe-drained')};if($st -cne 'live'){$names+=@($sig+'-held')};if($st -cin @('read-stale','revision','replacement')){$names+=@($sig+'-injected')};if($st -cin @('revision','replacement')){$names+=@($sig+'-retired')}}}
  }
  $names+=@(StartupQa-Names)
  if($Mode -ceq 'domain-rule-recovery'){
   $names+=@('domain-recovery-armed','domain-recovery-complete');$ix=0
   foreach($st in @('initial-save','invalid-save','dirty-connect','restore-decline','restore-stale','restore-accept','unchanged-save','save-active','save-inactive','save-applied-rule','dirty-reconnect')){$sig='domain-recovery-'+(++$ix)+'-'+$st;$names+=@($sig,($sig+'-armed'));if($st.StartsWith('restore-',[StringComparison]::Ordinal)){$names+=@($sig+'-modal')};if($st -ceq 'restore-stale'){$names+=@($sig+'-injected')}}
  }
  if($Mode -ceq 'update-installer-lease'){$names+=@('update-armed','update-auto-skipped','update-blocked','update-complete','update-http-held-1','update-http-held-3','update-result-1','update-result-2','update-result-3','update-result-4','update-result-5','update-result-6','update-result-7','update-wait-held-4','update-wait-held-5','update-wait-held-7')}
  if($Mode -ceq 'home-applied-exit-member'){$names+=@('dashboard-fixed','dashboard-fixed-draft-auto','dashboard-automatic','dashboard-automatic-draft-fixed','dashboard-complete','dashboard-held-2','dashboard-held-3','dashboard-result-0','dashboard-result-1','dashboard-result-2','dashboard-result-3','dashboard-result-4','dashboard-result-5')}
  if($Mode -ceq 'inspector-session-lease'){$names+=@('inspector-armed','inspector-held','inspector-retired-1','inspector-retired-2','inspector-closed-1','inspector-closed-2','inspector-closed-3','inspector-complete')}
  if($Mode -ceq 'failed-retry'){$names+=@('operation-4','operation-failed-4')}
  if($Mode -cin $featureModes){
   $names+=@('feature-complete');$ix=0
   foreach($st in (Feature-Stages)){
    $ix++;$sig='feature-'+$ix+'-'+$st;$names+=@($sig,($sig+'-armed'))
    if($st -cin @('stale-review','held-supersede','late-draft','held-old','rapid-switch')){$names+=@($sig+'-injected')}
    if($st -ceq 'held-supersede'){$names+=@('feature-held-probe')}
    if($st -ceq 'late-draft'){$names+=@('feature-held-stop')}
    if($st -ceq 'held-old'){$names+=@('feature-held-receive')}
   }
  }
  foreach($name in $names){
   $source=Join-Path $CaseRoot ($name+'.json')
   if(Test-Path -LiteralPath $source -PathType Leaf){Copy-BoundedRaw $source (Join-Path $EvidenceRoot ('app-'+$name+'.json')) 65536}
  }
  if($appFinal.drained -and $jobProof.drainVerified -and $jobProof.handleClosed){
   $signals=@('viewport-ready.ack')
   if($Mode -ceq 'camera-clipboard-privacy'){$signals+=@('camera-release-stale.request','camera-fresh-result.request','privacy-arm.request','privacy-retire.request','camera-privacy-finish.request')}
   if($Mode -cin @('reviewed-profile-import-undo','reviewed-direct-ingress')){
    $pre=if($Mode -ceq 'reviewed-profile-import-undo'){'review'}else{'direct'}
    $rs=if($pre -ceq 'review'){@('http-all','http-429','http-503','too-large','deadline','caller-cancel','decline','approve','undo-protected','undo-stale','undo-decline','undo-restore','ack-hold')}else{@('url-unchanged','url-decline','url-confirm','paste-unchanged','file-add','file-change','drop-review','url-stale','move-bad','collision-add')};$ix=0
    foreach($st in $rs){$sig=$pre+'-'+(++$ix)+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.done'),($sig+'.ack'))
     if($st -cin @('undo-stale','url-stale','collision-add')){$signals+=@($sig+'.inject')}}
   }
   if($Mode -ceq 'reviewed-profile-reopen'){$signals+=@('review-reopen-undo.request','review-reopen-undo.ack','review-reopen-route.request','review-reopen-route.ack')}
   if($Mode -cin @('node-quality-selection','node-selection-intent')){
    $signals+=@(NodeQa-VisualSignals $Mode);$qs=if($Mode -ceq 'node-quality-selection'){@('filtered','filtered-report','cancel','stale-worker','full','full-report-retire','invalid')}else{@('passive','right-copy','range','click','enter','menu-aba')};$ix=0
    foreach($st in $qs){$sig='node-quality-'+(++$ix)+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.done'),($sig+'.ack'));if($st -cin @('filtered','stale-worker','full-report-retire','menu-aba')){$signals+=@($sig+'.inject')}}
   }
   if($Mode -cin @('proxy-snapshot','proxy-recovery')){
    $pss=if($Mode -ceq 'proxy-snapshot'){@('live','read-stale','revision','replacement','close-pending')}else{@('local-retry','broker-retry','both-fail','foreign','unconfirmed','unexpected')};$ix=0
    foreach($st in $pss){$sig='proxy-'+(++$ix)+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.ack'));if($st -cin @('read-stale','revision','replacement','unexpected')){$signals+=@($sig+'.inject')}}
   }
   $signals+=@(StartupQa-Signals)
   if($Mode -ceq 'domain-rule-recovery'){
    $ix=0;foreach($st in @('initial-save','invalid-save','dirty-connect','restore-decline','restore-stale','restore-accept','unchanged-save','save-active','save-inactive','save-applied-rule','dirty-reconnect')){$sig='domain-recovery-'+(++$ix)+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.ack'));if($st -ceq 'restore-stale'){$signals+=@($sig+'.inject')}}
   }
   if($Mode -ceq 'update-installer-lease'){$signals+=@('update-autoskip.request','update-autostart.request','update-release-4.request','update-release-5.request','update-release-7.request','update-finish.request')}
   if($Mode -ceq 'home-applied-exit-member'){$signals+=@('dashboard-draft-auto.request','dashboard-apply-auto.request','dashboard-draft-fixed.request','dashboard-revise.request','dashboard-replace.request','dashboard-finish.request')}
   if($Mode -ceq 'inspector-session-lease'){$signals+=@('inspector-replace.request','inspector-revise.request','inspector-finish.request')}
   if($Mode -ceq 'network-settings'){$ix=0;foreach($st in @('cidr-short-v4','cidr-scoped-v6','cidr-valid-pair','cidr-after-valid','dns-query','dns-bracket','dns-valid','dns-zone','dns-reconnect','dns-disconnect')){$ix++;$sig='settings-'+$ix+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.ack'))}}
   if($Mode -ceq 'status-layout'){$ix=0;foreach($state in @('unavailable','unknown','ready','notrequested','systemproxy','disconnected','settings')){$ix++;$sig='status-'+$ix+'-'+$state;$signals+=@(($sig+'.request'),($sig+'.ack'))}}
   if($Mode -ceq 'knot-lifecycle'){$ix=0;foreach($st in @('connecting','page-hidden','page-return','minimized','restored','compact','wide','hidden-transition','connected-return','idle')){$ix++;$sig='knot-'+$ix+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.ack'))}}
   if($Mode -ceq 'recheck-lifecycle'){$ix=0;foreach($st in @('cancel','checker-fault','stale-revision-success','stale-endpoint-success','stale-revision-fault','stale-endpoint-fault','success')){$ix++;$sig='recheck-'+$ix+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.resolve'),($sig+'.ack'))}}
   if($Mode -ceq 'diagnostics-lifecycle'){$ix=0;foreach($st in @('consent-denied','split','dual-timeout','proxy-auth','stop','stale')){$ix++;$sig='diagnostic-'+$ix+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.ack'));if($st -cin @('stop','stale')){$signals+=@($sig+'.resolve')}}}
   if($Mode -cin @('route-editor','route-editor-reopen')){
    $ix=0;$stages=if($Mode -ceq 'route-editor'){@('invalid-add','cancel','stale','save')}else{@('reopen-inspect')}
    foreach($st in $stages){$ix++;$sig='route-edit-'+$ix+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.ack'));if($st -ceq 'stale'){$signals+=@($sig+'.resolve')}}
   }
   if($Mode -cin $featureModes){
    $ix=0;foreach($st in (Feature-Stages)){
     $ix++;$sig='feature-'+$ix+'-'+$st;$signals+=@(($sig+'.request'),($sig+'.done'),($sig+'.ack'))
     if($st -cin @('stale-review','held-supersede','late-draft','held-old','rapid-switch')){$signals+=@($sig+'.inject')}
    }
   }
   Capture-PublishedSignals $signals
  }elseif($caseBodyCompleted){throw 'Completed IPC signal capture requires contained drain'}
  if($Mode -cne 'share-lifecycle' -and -not $privateFeature -and $null -ne $primaryFailure -and ($null -ne $script:activeHeldProbe -or $null -ne $script:activeHeldShot)){
   Write-NewUtf8 (Join-Path $EvidenceRoot 'typed-viewport-diagnostic.json') ([ordered]@{diagnosticOnly=$true;heldViewport=$script:activeHeldProbe;heldShot=$script:activeHeldShot}|ConvertTo-Json -Depth 20)
  }
  if((Get-FileHash -LiteralPath (Canonical-RunnerPath $AppPath) -Algorithm SHA256).Hash -ine $ExpectedAppSha256){throw 'QA executable hash changed during case'}
  if($caseBodyCompleted -and -not(Test-Path -LiteralPath (Join-Path $CaseRoot 'ready.json') -PathType Leaf)){throw 'Completed typed app ready receipt missing'}
 }catch{
  $script:unsafeCase=$true;$finalizationErrors+=@(Failure-Info 'canonical-trace-copy' $_)
 }
 foreach($n in $envNames){
  try{[Environment]::SetEnvironmentVariable($n,$saved[$n])}catch{
   $script:unsafeCase=$true;$finalizationErrors+=@(Failure-Info 'child-environment-restore' $_)
  }
 }
 $appFinal.unsafeContinuation=$script:unsafeCase;$appFinal.job=$jobProof
 $appFinal.finalizationErrors=@($finalizationErrors)
 # Receipt I/O failure prevents the positive marker; parent still salvages
 # available trace and bounded driver outcome for diagnosis.
 $appFinal|ConvertTo-Json -Depth 12|Set-Content -LiteralPath (Join-Path $EvidenceRoot 'app-process-final.json') -Encoding utf8
 if($finalizationErrors.Count -ne 0 -or $script:unsafeCase){
  throw 'QA finalization failed or unsafe; preserved available stage receipts and trace; no continuation'
 }
 if($caseBodyCompleted -and $null -eq $primaryFailure){
  Assert-QA ($jobProof.driverAssigned -eq $true -and $jobProof.drainVerified -eq $true -and $jobProof.handleClosed -eq $true -and $appFinal.actualExitCode -eq 0) 'post-close fixture hash capture requires actual contained normal drain'
  $finalHashes=[ordered]@{}
  foreach($name in @('subscriptions.bin','app-routes.bin','preferences.bin')){
    $path=Canonical-RunnerPath (Join-Path $CaseRoot ('data/'+$name))
    $item=Get-Item -LiteralPath $path -Force
    Assert-QA (-not $item.PSIsContainer -and $item.Length -gt 0 -and $item.Length -le 4MB) 'bounded task ciphertext'
    $finalHashes[$name]=(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
  }
  # No ciphertext copied into evidence artifacts. Only exact hash, synthetic
  # mode, proven normal exit and parent-controlled source path association.
  Write-NewUtf8 (Join-Path $EvidenceRoot 'post-close-durable-hashes.json') ([ordered]@{synthetic=$true;drained=$true;actualJobDrain=$true;mode=$Mode;caseName=(Split-Path $CaseRoot -Leaf);hashes=$finalHashes}|ConvertTo-Json -Depth 4)
  if($Mode -ceq 'update-installer-lease'){UpdateQa-PostClose}
  'PASS: owned native QA case and final cleanup completed; independent raw/structural verification pending'|Set-Content -LiteralPath (Join-Path $EvidenceRoot 'case-exit.txt') -Encoding utf8
 }
}
