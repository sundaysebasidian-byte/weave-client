param(
    [Parameter(Mandatory)][string] $AppPath,
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string] $ExpectedAppSha256,
    [Parameter(Mandatory)][string] $CaseRoot,
    [Parameter(Mandatory)][string] $EvidenceRoot,
    [Parameter(Mandatory)][ValidateSet('selected-all','review-persistence','stale','cancel','observer','reopen')][string] $Mode,
    [string] $ReopenFrom='',
    [string] $ExpectedReopenReceipt='',
    [string] $ExpectedReopenReceiptSha256='',
    [string] $ExpectedPredecessorMode='',
    [string] $ExpectedPredecessorCase='',
    [Parameter(Mandatory)][ValidateSet('wide','compact')][string] $Layout,
    [Parameter(Mandatory)][ValidateSet('en','zh')][string] $Locale
)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -cne 'push' -or
  $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-typed-traffic-1226-v18-1-toast-runtime-unique' -or $env:GITHUB_WORKFLOW -cne 'Windows preview'){throw 'Disposable exact QA-only push workflow required'}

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
$data=New-Item -ItemType Directory -Path (Join-Path $CaseRoot 'data') -ErrorAction Stop

Write-NewUtf8 (Join-Path $data.FullName 'close-behavior.txt') 'exit'
$reopenHashes=$null
if($Mode -ceq 'reopen'){
  $ReopenFrom=Canonical-RunnerPath $ReopenFrom
  $expectedFile=Canonical-RunnerPath $ExpectedReopenReceipt
  if($ReopenFrom.Equals($CaseRoot,[StringComparison]::OrdinalIgnoreCase) -or (Within $ReopenFrom $CaseRoot) -or
     (Within $CaseRoot $ReopenFrom) -or -not(Test-Path -LiteralPath $expectedFile -PathType Leaf)){throw 'Invalid separate reopened source'}
  $ei=Get-Item -LiteralPath $expectedFile -Force
  if($ei.Length -lt 1 -or $ei.Length -gt 65536 -or ($ei.Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Unsafe reopen receipt file'}

  $expectedBytes=[IO.File]::ReadAllBytes($expectedFile)
  $expectedDigest=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($expectedBytes)).ToLowerInvariant()
  if($ExpectedReopenReceiptSha256 -cnotmatch '^[0-9a-f]{64}$' -or $expectedDigest -cne $ExpectedReopenReceiptSha256 -or
     $expectedBytes.Length -ne $ei.Length -or $ExpectedPredecessorMode -cnotin @('selected-all','cancel','observer') -or
     $ExpectedPredecessorCase -cne ('typed-'+$ExpectedPredecessorMode) -or
     (Split-Path $ReopenFrom -Leaf) -cne $ExpectedPredecessorCase -or
     (Split-Path (Split-Path $expectedFile -Parent) -Leaf) -cne $ExpectedPredecessorCase -or
     (Split-Path $expectedFile -Leaf) -cne 'post-close-durable-hashes.json'){
   throw 'Parent predecessor mode/case/exact closed-receipt hash mismatch'
  }
  $expected=[Text.UTF8Encoding]::new($false,$true).GetString($expectedBytes)|ConvertFrom-Json
  if($expected.mode -cne $ExpectedPredecessorMode -or $expected.caseName -cne $ExpectedPredecessorCase -or $expected.actualJobDrain -ne $true){throw 'Source case did not carry actual closed job proof'}

  if($expected.drained -ne $true -or $expected.synthetic -ne $true){throw 'No actual closed fixture receipt'}
  if($expected.mode -cnotin @('selected-all','cancel','observer')){throw 'Reopen source is not a prior successful mutation case'}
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
$env:WEAVE_PREVIEW_MODE='Dark'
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
 [StructLayout(LayoutKind.Sequential)] private struct MONITORINFO { public uint Size; public RECT Monitor,Work; public uint Flags; }
 public sealed class Frame {
  public RECT Bounds,Monitor,Work; public uint Dpi,Owner;
 }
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
     return ([Text.UTF8Encoding]::new($false,$true).GetString((Read-BoundedRaw $path 65536))|ConvertFrom-Json -ErrorAction Stop)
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
 # The exact actual synthetic QA Good review body. Normalize only CRLF to LF
 # (not whitespace, case, or individual semantic fields).
 return (@('QA Good','2 → 3',((Local 'Added nodes' '新增节点')+': 1'),'+ extra-node',((Local 'Removed nodes' '移除节点')+': 0'),'',
  ((Local 'Affected app rules' '受影响的应用规则')+': 0'),
  (Local 'Up to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.' '仅列出前 40 个变化名称。确认后保存，当前连接仍使用旧配置，重新连接后生效。'),'') -join "`n")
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
function Review-PhaseProof([int]$Operation){
 # Actual app trace must be at the exact current operation review before any
 # decision. Canonical final raw verification independently checks this prefix.
 $raw=$null;$timer=[Diagnostics.Stopwatch]::StartNew()
 do{
  try{$raw=Read-BoundedRaw (Join-Path $CaseRoot 'typed-refresh-native-trace.jsonl') 2097152}
  catch [IO.IOException]{if($timer.Elapsed.TotalMilliseconds -ge 600){throw};Start-Sleep -Milliseconds 40}
 }while($null -eq $raw -and $timer.Elapsed.TotalMilliseconds -lt 600)
 Assert-QA ($null -ne $raw) 'actual review trace prefix unavailable'
 $text=[Text.UTF8Encoding]::new($false,$true).GetString($raw)
 Assert-QA $text.EndsWith("`n",[StringComparison]::Ordinal) 'actual review trace prefix incomplete'
 $events=@(foreach($line in ($text -split "`r?`n")){if($line.Length -ne 0){$line|ConvertFrom-Json -ErrorAction Stop}})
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
 Assert-QA ($v.locale -ceq $Locale -and $v.layout -ceq $Layout -and $v.theme -ceq 'Dark' -and $v.clientWidthDip -gt 0 -and $v.clientHeightDip -gt 0 -and $v.compactThresholdDip -eq 720 -and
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
    @($ready.durable.records).Count -eq 3 -and @($ready.durable.routes).Count -eq 1) 'actual synthetic startup fixture'
 $null=Own-Window
 Save-Shot 'ready' @((Peer-Proof (Find-Id TypedQaList)))
 if($Mode -ceq 'reopen'){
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
  if($Mode -ceq 'selected-all'){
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
 $primaryFailure=Failure-Info 'case-body' $_
 Preserve-TypedRed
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
  $tracePath=Join-Path $CaseRoot 'typed-refresh-native-trace.jsonl'
  if(Test-Path -LiteralPath $tracePath -PathType Leaf){Copy-BoundedRaw $tracePath (Join-Path $EvidenceRoot 'typed-refresh-native-trace.jsonl') 2097152}
  elseif($caseBodyCompleted){throw 'Completed canonical trace absent'}


  $names=@('ready','case-failed','held-request-1','operation-1','operation-2','operation-3','operation-failed-1','operation-failed-2','operation-failed-3')
  foreach($name in $names){
   $source=Join-Path $CaseRoot ($name+'.json')
   if(Test-Path -LiteralPath $source -PathType Leaf){Copy-BoundedRaw $source (Join-Path $EvidenceRoot ('app-'+$name+'.json')) 65536}
  }
  if($appFinal.drained -and $jobProof.drainVerified -and $jobProof.handleClosed){
   Capture-PublishedSignals @('viewport-ready.ack')
  }elseif($caseBodyCompleted){throw 'Completed IPC signal capture requires contained drain'}
  if($null -ne $primaryFailure -and ($null -ne $script:activeHeldProbe -or $null -ne $script:activeHeldShot)){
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
  'PASS: owned native QA case and final cleanup completed; independent raw/structural verification pending'|Set-Content -LiteralPath (Join-Path $EvidenceRoot 'case-exit.txt') -Encoding utf8
 }
}
