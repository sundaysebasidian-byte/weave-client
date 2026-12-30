param(
    [Parameter(Mandatory)][string] $AppPath,
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string] $ExpectedAppSha256,
    [Parameter(Mandatory)][string] $CaseRoot,
    [Parameter(Mandatory)][string] $EvidenceRoot,
    [Parameter(Mandatory)][ValidateSet('full','localization')][string] $Mode,
    [Parameter(Mandatory)][ValidateSet('wide','compact')][string] $Layout,
    [Parameter(Mandatory)][ValidateSet('en','zh')][string] $Locale
)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -ne 'workflow_dispatch'){throw 'Disposable QA-only workflow required'}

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
New-Item -ItemType Directory -Path $CaseRoot,$EvidenceRoot -ErrorAction Stop|Out-Null
$null=Canonical-RunnerPath $CaseRoot;$null=Canonical-RunnerPath $EvidenceRoot
function Write-NewUtf8([string]$Path,[string]$Text){
 $safe=Canonical-RunnerPath $Path
 if(Test-Path -LiteralPath $safe){throw 'Preexisting trace/ack destination'}
 $out=[IO.File]::Open($safe,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
 try{$bytes=[Text.UTF8Encoding]::new($false,$true).GetBytes($Text);$out.Write($bytes,0,$bytes.Length)}finally{$out.Dispose()}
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
Write-NewUtf8 (Join-Path $CaseRoot 'weave-traffic-qa.marker') 'isolated-traffic-ui-v1'
$data=New-Item -ItemType Directory -Path (Join-Path $CaseRoot 'data') -ErrorAction Stop
Write-NewUtf8 (Join-Path $data.FullName 'close-behavior.txt') 'exit'
$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_STATE','WEAVE_PREVIEW_WIDE','WEAVE_PREVIEW_COMPACT','WEAVE_PREVIEW_WIDTH','WEAVE_PREVIEW_SWITCH_LANGUAGE','WEAVE_CHART_SAMPLE','WEAVE_PREVIEW_DIAGNOSTICS','WEAVE_PREVIEW_KNOT','WEAVE_PREVIEW_LIBRARY','WEAVE_PREVIEW_MODE','WEAVE_PREVIEW_THEME','WEAVE_MIHOMO_PATH','WEAVE_TEST_TUN','WEAVE_QA_TRAFFIC_ROOT','WEAVE_QA_TRAFFIC_CASE','WEAVE_QA_TRAFFIC_MODE','WEAVE_QA_TRAFFIC_LAYOUT')
$saved=@{}
foreach($n in $envNames){$saved[$n]=[Environment]::GetEnvironmentVariable($n);[Environment]::SetEnvironmentVariable($n,$null)}
$env:WEAVE_DATA_ROOT=$data.FullName
$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $CaseRoot 'startup.txt'
$env:WEAVE_PREVIEW_LANGUAGE=if($Locale -eq 'en'){'en'}else{'zh-CN'}
$env:WEAVE_PREVIEW_PAGE='0'
if($Layout -eq 'compact'){$env:WEAVE_PREVIEW_COMPACT='1'}else{$env:WEAVE_PREVIEW_WIDE='1'}
$env:WEAVE_QA_TRAFFIC_ROOT=$CaseRoot
$env:WEAVE_QA_TRAFFIC_CASE=$Locale
$env:WEAVE_QA_TRAFFIC_MODE=$Mode
$env:WEAVE_QA_TRAFFIC_LAYOUT=$Layout
$script:p=$null;$script:w=$null;$script:unsafeCase=$false;$appStartAttempted=$false;$normalAppClose=$false
$jobHandle=[IntPtr]::Zero
$caseBodyCompleted=$false;$primaryFailure=$null;$finalizationErrors=@()
$jobProof=[ordered]@{attempted=$false;handleCreated=$false;driverAssigned=$false;driverMemberVerified=$false;prelaunchUnavailable=$false;prelaunchCleanupVerified=$false;prelaunchReason=$null;prelaunchFailureCode=$null;prelaunchHadHandle=$false;prelaunchMemberKnownFalse=$false;prelaunchHandleClosed=$false;launchMethod=$null;initialVerified=$false;initial=$null;appMember=$false;launchVerified=$false;launch=$null;final=$null;drainVerified=$false;handleClosed=$false;error='not-attempted';driverPid=$PID}
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
Add-Type -AssemblyName System.Drawing.Common
if(-not ('BatchAWindowCapture' -as [type])){
 Add-Type @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
public static class BatchAWindowCapture {
 [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left,Top,Right,Bottom; }
 [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hwnd,out RECT rect);
 [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hwnd);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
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
   if(Test-Path -LiteralPath (Join-Path $CaseRoot 'case-failed.json')) {throw 'Actual app fixture reported failure'}
   if($script:p.HasExited){throw "QA process exited before $Name ($($script:p.ExitCode))"}
   if(Test-Path -LiteralPath $path -PathType Leaf){
     return ([Text.UTF8Encoding]::new($false,$true).GetString((Read-BoundedRaw $path 65536))|ConvertFrom-Json -ErrorAction Stop)
   }
   Start-Sleep -Milliseconds 40
 }while($timer.Elapsed.TotalSeconds -lt $Seconds)
 throw "Actual app readiness deadline $Name"
}
function Peer-Proof($el){
 Require-Owned $el
 $r=$el.Current.BoundingRectangle
 return [ordered]@{id=$el.Current.AutomationId;name=$el.Current.Name;pid=$el.Current.ProcessId;
  type=$el.Current.ControlType.ProgrammaticName;offscreen=$el.Current.IsOffscreen;runtimeId=($el.GetRuntimeId() -join ':');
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
function Capture-Traffic([string]$Stage,$Expected){
 $proof=Read-CaseJson ("capture-"+$Stage)
 Assert-QA ($proof.name -ceq $Stage -and $proof.lang -ceq $Locale -and $proof.value -ceq $Expected.value -and
    $proof.unit -ceq $Expected.unit -and [string]$proof.total -ceq [string]$Expected.total) "wrong app assertion $Stage"
 Assert-QA ($proof.layout -ceq $Layout -and $proof.compactThresholdDip -eq 720 -and $proof.clientWidthDip -gt 0 -and
   $proof.clientHeightDip -gt 0 -and (($proof.clientWidthDip -lt $proof.compactThresholdDip) -eq ($Layout -eq 'compact'))) 'actual layout DIP threshold'
 $labelExpected=if($Locale -eq 'en'){'Core total'}else{'内核累计'}
 $helpExpected=if($Locale -eq 'en'){"Latest cumulative bytes reported by this connection’s core (includes direct traffic). Not whole-PC usage. — means no reliable cumulative total."}else{'当前连接内核最近报告的累计流量（含直连）；不代表整台电脑用量。无法确认累计数据时显示“—”。'}
 Assert-QA ($proof.label -ceq $labelExpected -and $proof.tooltip -ceq $helpExpected) 'actual source-localized binding'
 $script:p.Refresh();$h=$script:p.MainWindowHandle
 Assert-OwnedSafety ($h -ne 0) 'actual owned HWND absent'
 $script:w=$AE::FromHandle($h);Require-Owned $script:w
 $scroll=Find-Id TrafficQaScroll $script:w 3
 $label=Find-Id TrafficQaLabel $script:w 3
 $value=Find-Id TrafficQaValue $script:w 3
 Ensure-PeerVisible $value $scroll
 # Reacquire after actual scrolling, no stale UIA element coercion.
 $label=Find-Id TrafficQaLabel $script:w 2;$value=Find-Id TrafficQaValue $script:w 2
 $labelPeer=Peer-Proof $label;$valuePeer=Peer-Proof $value
 Assert-QA ($labelPeer.name -ceq $labelExpected -and $valuePeer.name -ceq $Expected.value -and
  -not $labelPeer.offscreen -and -not $valuePeer.offscreen -and $labelPeer.runtimeId -cne $valuePeer.runtimeId) 'unique actual visible label/value peer'
 $unitPeer=$null;$condition=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'TrafficQaUnit')
 $units=@(foreach($e in $script:w.FindAll($Depth,$condition)){if($e.Current.ProcessId -eq $script:p.Id){$e}})
 Assert-QA ($units.Count -le 1) 'ambiguous actual unit peer'
 if($Expected.unit -ne ''){
  Assert-QA ($units.Count -eq 1) 'unit peer missing'
  $unitPeer=Peer-Proof $units[0]
  Assert-QA ($unitPeer.name -ceq $Expected.unit -and -not $unitPeer.offscreen -and $unitPeer.runtimeId -cne $valuePeer.runtimeId) 'actual visible unit'
 }elseif($units.Count -eq 1){
  $unitPeer=Peer-Proof $units[0];Assert-QA ($unitPeer.name -ceq '') 'unexpected unit for dash'
 }

 $ratePeers=@()
 if($Stage -cin @('01b-rate-only-unknown','05a-missing-after-known')){
  Assert-QA ($proof.lastDown -eq 9437184 -and $proof.lastUp -eq 7340032 -and $proof.downloadValue -ceq '9.0' -and
   $proof.downloadUnit -ceq 'MB/s' -and $proof.uploadValue -ceq '7.0' -and $proof.uploadUnit -ceq 'MB/s') 'actual series and positive displayed rates'
  $rateExpected=[ordered]@{TrafficQaDownValue='9.0';TrafficQaDownUnit='MB/s';TrafficQaUpValue='7.0';TrafficQaUpUnit='MB/s'}
  foreach($id in $rateExpected.Keys){
   $e=Find-Id $id $script:w 2
   $peer=Peer-Proof $e
   Assert-QA ($peer.name -ceq $rateExpected[$id] -and -not $peer.offscreen) 'actual rate peer not visible'
   $ratePeers+=@($peer)
  }
  Assert-QA (@($ratePeers.runtimeId|Sort-Object -Unique).Count -eq 4) 'rate peers are not distinct'
 }
 $rect=[BatchAWindowCapture+RECT]::new()
 Assert-QA ([BatchAWindowCapture]::GetWindowRect($h,[ref]$rect)) 'owned frame rectangle'
 $width=$rect.Right-$rect.Left;$height=$rect.Bottom-$rect.Top
 Assert-QA ($width -gt 300 -and $height -gt 300 -and $width -le 4000 -and $height -le 3000) 'owned frame dimensions'
 foreach($peer in ((@($labelPeer,$valuePeer,$unitPeer)+$ratePeers)|Where-Object {$_ -and $_.name -ne ''})){
  Assert-QA ($peer.width -gt 0 -and $peer.height -gt 0 -and $peer.left -ge $rect.Left -and $peer.top -ge $rect.Top -and
    $peer.left+$peer.width -le $rect.Right -and $peer.top+$peer.height -le $rect.Bottom) 'actual semantic peer outside HWND'
 }
 [BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 Start-Sleep -Milliseconds 120
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'owned QA HWND not foreground'
 $bitmap=[System.Drawing.Bitmap]::new($width,$height);$graphics=[System.Drawing.Graphics]::FromImage($bitmap)
 try{
  $graphics.CopyFromScreen($rect.Left,$rect.Top,0,0,$bitmap.Size)
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'owned HWND foreground changed during capture'
  $png=Canonical-RunnerPath (Join-Path $EvidenceRoot ($Stage+'.png'))
  Assert-QA (-not(Test-Path -LiteralPath $png)) 'preexisting screenshot'
  $bitmap.Save($png,[System.Drawing.Imaging.ImageFormat]::Png)
 }finally{$graphics.Dispose();$bitmap.Dispose()}
 # App checkpoint + actual peers + screenshot already preserved. Never ack
 # a missing/ambiguous/offscreen peer; actual optical legibility independent.
 [ordered]@{stage=$Stage;locale=$Locale;layout=$Layout;mode=$Mode;app=$proof;label=$labelPeer;value=$valuePeer;unit=$unitPeer;
  ownedHwnd=[long]$h;windowWidth=$width;windowHeight=$height;ratePeers=$ratePeers;
  screenshotSha256=(Get-FileHash -LiteralPath (Join-Path $EvidenceRoot ($Stage+'.png')) -Algorithm SHA256).Hash.ToLowerInvariant()}|
  ConvertTo-Json -Depth 12|ForEach-Object {Write-NewUtf8 (Join-Path $EvidenceRoot ($Stage+'.uia.json')) $_}
 Write-NewUtf8 (Join-Path $CaseRoot ("capture-"+$Stage+'.ack')) 'capture-complete' 
}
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

 $stages=[ordered]@{
 '01-unknown'=@{total=$null;value='—';unit=''}
 '01b-rate-only-unknown'=@{total=$null;value='—';unit=''}
 '02-zero'=@{total=0;value='0';unit='KB'}
 }
 if($Mode -eq 'localization'){$stages['02b-localization-known']=@{total=3145728;value='3.0';unit='MB'}}
 if($Mode -eq 'full'){
  $stages['03-measured']=@{total=3145728;value='3.0';unit='MB'}
  $stages['04-visible-resume']=@{total=4194304;value='4.0';unit='MB'}
  $stages['05a-missing-after-known']=@{total=$null;value='—';unit=''}
  $stages['05-invalid-frame']=@{total=$null;value='—';unit=''}
  $stages['06a-rising-sum-regression']=@{total=$null;value='—';unit=''}
  $stages['06-regression-latches']=@{total=$null;value='—';unit=''}
  $stages['07-generation-resume']=@{total=9437184;value='9.0';unit='MB'}
  $stages['08-saturation']=@{total=[long]::MaxValue;value='8589934592.00';unit='GB'}
 }
 foreach($stage in $stages.Keys){Capture-Traffic $stage $stages[$stage]}
 $completed=Read-CaseJson 'case-complete'
 Assert-QA ($completed.result -ceq 'PASS' -and $completed.mode -ceq $Mode -and $completed.synthetic -eq $true -and
   $completed.captures -eq $stages.Count -and $completed.disconnectCleared -eq $true -and $completed.samplersDrained -eq $true -and
   $completed.forbiddenRealCalls -eq 0 -and $completed.traceFailures -eq 0 -and $completed.dispatched -eq ($completed.accepted+$completed.rejected)) 'actual app completion'
 if($Mode -eq 'full'){
  Assert-QA ($completed.intervalMs -ge 9500 -and $completed.staleEndpointRejected -eq $true -and
     $completed.staleGenerationRejected -eq $true -and $completed.rejected -eq 2) 'actual sampling lifecycle controls'
 }
 $script:p.Refresh();$script:w=$AE::FromHandle($script:p.MainWindowHandle);Require-Owned $script:w
 Assert-QA ($script:p.CloseMainWindow()) 'owned QA window rejected close'
 Assert-QA ($script:p.WaitForExit(10000)) 'QA process did not exit'
 Assert-QA ($script:p.ExitCode -eq 0) 'QA process abnormal exit'
 $normalAppClose=$true
 $caseBodyCompleted=$true
 'Body completed with actual owned window close; final cleanup/evidence still pending.'|Set-Content (Join-Path $EvidenceRoot 'case-body-exit.txt') -Encoding utf8
}catch{
 $primaryFailure=Failure-Info 'case-body' $_
 # Hard stop on every red; preserve actual owned app receipt(s) and primary error.
 $primaryFailure|ConvertTo-Json -Compress|Write-Output
 throw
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
  $tracePath=Join-Path $CaseRoot 'traffic-native-trace.jsonl'
  if(Test-Path -LiteralPath $tracePath -PathType Leaf){Copy-BoundedRaw $tracePath (Join-Path $EvidenceRoot 'traffic-native-trace.jsonl') 2097152}
  elseif($caseBodyCompleted){throw 'Completed canonical trace absent'}

  $names=@('case-complete','case-failed','capture-01-unknown','capture-01b-rate-only-unknown','capture-02-zero','capture-02b-localization-known','capture-03-measured','capture-04-visible-resume','capture-05a-missing-after-known','capture-05-invalid-frame','capture-06a-rising-sum-regression','capture-06-regression-latches','capture-07-generation-resume','capture-08-saturation')
  foreach($name in $names){
   $source=Join-Path $CaseRoot ($name+'.json')
   if(Test-Path -LiteralPath $source -PathType Leaf){Copy-BoundedRaw $source (Join-Path $EvidenceRoot ('app-'+$name+'.json')) 65536}
  }
  if((Get-FileHash -LiteralPath (Canonical-RunnerPath $AppPath) -Algorithm SHA256).Hash -ine $ExpectedAppSha256){throw 'QA executable hash changed during case'}
  if($caseBodyCompleted -and -not(Test-Path -LiteralPath (Join-Path $CaseRoot 'case-complete.json') -PathType Leaf)){throw 'Completed app trace missing'}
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
  'PASS: owned native QA case and final cleanup completed; independent raw/structural verification pending'|Set-Content -LiteralPath (Join-Path $EvidenceRoot 'case-exit.txt') -Encoding utf8
 }
}
