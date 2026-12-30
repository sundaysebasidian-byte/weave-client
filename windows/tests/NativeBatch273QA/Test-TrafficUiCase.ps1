param(
    [Parameter(Mandatory)][string] $AppPath,
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{64}$')][string] $ExpectedAppSha256,
    [Parameter(Mandatory)][string] $CaseRoot,
    [Parameter(Mandatory)][string] $EvidenceRoot,
    [Parameter(Mandatory)][ValidateSet('full','localization','saturation','rate-freshness')][string] $Mode,
    [Parameter(Mandatory)][ValidateSet('wide','compact')][string] $Layout,
    [Parameter(Mandatory)][ValidateSet('en','zh')][string] $Locale,
    [Parameter(Mandatory)][ValidateSet('Light','Dark')][string] $Theme
)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -cne 'push' -or
  $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-055-native1-1230-c661196-closed-tooltip-retire' -or $env:GITHUB_WORKFLOW -cne 'Windows preview'){throw 'Disposable exact QA-only push workflow required'}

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
Write-NewUtf8 (Join-Path $CaseRoot 'weave-traffic-qa.marker') 'isolated-traffic-ui-v1'
$data=New-Item -ItemType Directory -Path (Join-Path $CaseRoot 'data') -ErrorAction Stop
Write-NewUtf8 (Join-Path $data.FullName 'close-behavior.txt') 'exit'
$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_STATE','WEAVE_PREVIEW_WIDE','WEAVE_PREVIEW_COMPACT','WEAVE_PREVIEW_WIDTH','WEAVE_PREVIEW_SWITCH_LANGUAGE','WEAVE_CHART_SAMPLE','WEAVE_PREVIEW_DIAGNOSTICS','WEAVE_PREVIEW_KNOT','WEAVE_PREVIEW_LIBRARY','WEAVE_PREVIEW_MODE','WEAVE_PREVIEW_THEME','WEAVE_MIHOMO_PATH','WEAVE_TEST_TUN','WEAVE_QA_TRAFFIC_ROOT','WEAVE_QA_TRAFFIC_CASE','WEAVE_QA_TRAFFIC_MODE','WEAVE_QA_TRAFFIC_LAYOUT','WEAVE_QA_TRAFFIC_THEME')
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
$env:WEAVE_QA_TRAFFIC_THEME=$Theme
$env:WEAVE_PREVIEW_MODE=$Theme
$script:p=$null;$script:w=$null;$script:unsafeCase=$false;$appStartAttempted=$false;$normalAppClose=$false
$jobHandle=[IntPtr]::Zero
$caseBodyCompleted=$false;$primaryFailure=$null;$finalizationErrors=@();$script:activeStage='startup';$script:activeViewportProgress=$null;$script:activeViewportProbe=$null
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
 [StructLayout(LayoutKind.Sequential)] private struct POINT { public int X,Y; }
 [StructLayout(LayoutKind.Sequential)] private struct MONITORINFO { public uint Size; public RECT Monitor,Work; public uint Flags; }
 public sealed class Frame {
  public RECT Bounds,Monitor,Work; public uint Dpi,Owner;
 }
 [DllImport("user32.dll",SetLastError=true)] private static extern bool GetWindowRect(IntPtr hwnd,out RECT rect);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool GetClientRect(IntPtr hwnd,out RECT rect);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool ClientToScreen(IntPtr hwnd,ref POINT point);
 [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hwnd);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll",SetLastError=true)] private static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr hwnd,uint flags);
 public sealed class PointerProof {
  public int StartX,StartY,X,Y; public long Hit,Root; public uint Owner;
 }
 public static PointerProof MoveOwnedHover(IntPtr hwnd,uint pid,int sx,int sy,int x,int y){
  Owner(hwnd,pid);
  if(GetForegroundWindow()!=hwnd)throw new InvalidOperationException("chart window not foreground");
  if(sx==x&&sy==y)throw new InvalidOperationException("no actual chart pointer movement");
  void CheckPoint(int px,int py){
   Owner(hwnd,pid);var hit=WindowFromPoint(new POINT{X=px,Y=py});uint owner;
   if(hit==IntPtr.Zero||GetAncestor(hit,2)!=hwnd||GetWindowThreadProcessId(hit,out owner)==0||owner!=pid||GetForegroundWindow()!=hwnd)
    throw new InvalidOperationException("chart point is not inside exact foreground fixture root");
  }
  CheckPoint(sx,sy);CheckPoint(x,y);
  if(!SetCursorPos(sx,sy)||!GetCursorPos(out var first)||first.X!=sx||first.Y!=sy)
   throw new Win32Exception(Marshal.GetLastWin32Error(),"owned physical hover start not reached");
  CheckPoint(sx,sy);CheckPoint(x,y);
  if(!SetCursorPos(x,y)||!GetCursorPos(out var last)||last.X!=x||last.Y!=y)
   throw new Win32Exception(Marshal.GetLastWin32Error(),"owned physical hover target not reached");
  CheckPoint(x,y);var actual=WindowFromPoint(last);uint actualOwner;
  if(GetWindowThreadProcessId(actual,out actualOwner)==0||actualOwner!=pid)throw new InvalidOperationException("final hover owner changed");
  return new PointerProof{StartX=sx,StartY=sy,X=x,Y=y,Hit=actual.ToInt64(),Root=GetAncestor(actual,2).ToInt64(),Owner=actualOwner};
 }
 [DllImport("user32.dll")] private static extern short GetAsyncKeyState(int key);
 public sealed class HoverCursor {public int X,Y;public bool Clean;}
 [StructLayout(LayoutKind.Sequential)] private struct MOUSEINPUT {public int dx,dy;public uint data,flags,time;public UIntPtr extra;}
 [StructLayout(LayoutKind.Sequential)] private struct KEYBDINPUT {public ushort vk,scan;public uint flags,time;public UIntPtr extra;}
 [StructLayout(LayoutKind.Explicit)] private struct INPUTUNION {[FieldOffset(0)]public MOUSEINPUT mouse;[FieldOffset(0)]public KEYBDINPUT keyboard;}
 [StructLayout(LayoutKind.Sequential)] private struct INPUT {public uint kind;public INPUTUNION data;}
 [DllImport("user32.dll")] private static extern int GetSystemMetrics(int index);
 [DllImport("user32.dll",SetLastError=true)] private static extern uint SendInput(uint count,INPUT[] inputs,int size);
 public sealed class HoverDesktop {public int Left,Top,Width,Height;}
 public static int NormalizeHoverPixel(int pixel,int origin,int span){
  long index=(long)pixel-origin;if(span<2||span>65536||index<0||index>=span)throw new ArgumentOutOfRangeException("actual physical bounded virtual desktop");
  long low=(index*65536L+span-1)/span;
  long high=((index+1)*65536L+span-1)/span-1;
  return (int)((low+high)/2);
 }
 private static HoverDesktop ReadHoverDesktop()=>new HoverDesktop{Left=GetSystemMetrics(76),Top=GetSystemMetrics(77),Width=GetSystemMetrics(78),Height=GetSystemMetrics(79)};
 private static bool SameHoverDesktop(HoverDesktop a,HoverDesktop b)=>a.Left==b.Left&&a.Top==b.Top&&a.Width==b.Width&&a.Height==b.Height;
 public sealed class HoverMove {public int BeforeX,BeforeY,X,Y,NormalizedX,NormalizedY;public long Hit,Root,Foreground,Begin,SendEnd,End;public uint Owner,InputCount,Flags;public bool Clean;public HoverDesktop Desktop;}
 public static HoverCursor ReadHoverCursor(){
  if(!GetCursorPos(out var p))throw new Win32Exception(Marshal.GetLastWin32Error(),"owned hover cursor read");
  bool clean=true;foreach(int v in new[]{1,2,4,5,6,0x10,0x11,0x12})if((GetAsyncKeyState(v)&0x8000)!=0)clean=false;
  return new HoverCursor{X=p.X,Y=p.Y,Clean=clean};
 }
 public sealed class HoverMotionAttempt {public string Phase;public int BeforeX,BeforeY,X,Y;public int? NormalizedX,NormalizedY,ObservedX,ObservedY;public bool? ObservedClean;public uint? InputCount;public long? Begin,SendEnd;public HoverDesktop Desktop;}
 public static HoverMotionAttempt LastHoverAttempt {get;private set;}
 public static HoverMove MoveOwnedChartPoint(IntPtr hwnd,uint pid,int beforeX,int beforeY,int x,int y){
  var attempt=new HoverMotionAttempt{Phase="pre-admission",BeforeX=beforeX,BeforeY=beforeY,X=x,Y=y};LastHoverAttempt=attempt;
  Owner(hwnd,pid);var before=ReadHoverCursor();attempt.ObservedX=before.X;attempt.ObservedY=before.Y;attempt.ObservedClean=before.Clean;
  if(!before.Clean||before.X!=beforeX||before.Y!=beforeY||(x==beforeX&&y==beforeY))throw new InvalidOperationException("exact fresh chart physical cursor state");
  IntPtr Check(){
   Owner(hwnd,pid);var hit=WindowFromPoint(new POINT{X=x,Y=y});uint owner;
   if(hit==IntPtr.Zero||GetAncestor(hit,2)!=hwnd||GetWindowThreadProcessId(hit,out owner)==0||owner!=pid||GetForegroundWindow()!=hwnd)
    throw new InvalidOperationException("actual chart target is not exact owned main root");
   return hit;
  }
  var hit=Check();var desk=ReadHoverDesktop();
  int nx=NormalizeHoverPixel(x,desk.Left,desk.Width),ny=NormalizeHoverPixel(y,desk.Top,desk.Height);
  attempt.Desktop=desk;attempt.NormalizedX=nx;attempt.NormalizedY=ny;attempt.Phase="abi-and-fresh-owner";
  // Same x64 ABI and normalization proved by prior actual drag/input runs.
  // One real motion in the system input stream, not SetCursorPos, no buttons,
  // no direct app callback, no retries. Require exact cursor and routed events.
  if(IntPtr.Size!=8||Marshal.SizeOf<INPUT>()!=40||Marshal.OffsetOf<INPUT>(nameof(INPUT.data)).ToInt32()!=8||
     Marshal.SizeOf<MOUSEINPUT>()!=32||Marshal.SizeOf<KEYBDINPUT>()!=24||Marshal.SizeOf<INPUTUNION>()!=32)
   throw new InvalidOperationException("unexpected x64 chart INPUT layout");
  var fresh=ReadHoverCursor();
  if(!fresh.Clean||fresh.X!=beforeX||fresh.Y!=beforeY||Check()!=hit||!SameHoverDesktop(desk,ReadHoverDesktop()))
   throw new InvalidOperationException("actual fresh owned chart input admission changed");
  const uint flags=0x0001|0x2000|0x4000|0x8000;
  long begin=System.Diagnostics.Stopwatch.GetTimestamp();attempt.Begin=begin;attempt.Phase="send-once";
  uint count=SendInput(1,new[]{new INPUT{kind=0,data=new INPUTUNION{mouse=new MOUSEINPUT{dx=nx,dy=ny,flags=flags}}}},Marshal.SizeOf<INPUT>());
  long sendEnd=System.Diagnostics.Stopwatch.GetTimestamp();attempt.InputCount=count;attempt.SendEnd=sendEnd;attempt.Phase="physical-placement";
  if(count!=1)throw new Win32Exception(Marshal.GetLastWin32Error(),"actual chart motion input count");
  var settle=System.Diagnostics.Stopwatch.StartNew();HoverCursor after;
  do{
   after=ReadHoverCursor();attempt.ObservedX=after.X;attempt.ObservedY=after.Y;attempt.ObservedClean=after.Clean;
   if(!after.Clean||Check()!=hit||!SameHoverDesktop(desk,ReadHoverDesktop())||
      ((after.X!=x||after.Y!=y)&&(after.X!=beforeX||after.Y!=beforeY)))
    throw new InvalidOperationException("actual chart owner/desktop/cursor changed during single input");
   if(after.X==x&&after.Y==y)break;
   System.Threading.Thread.Sleep(5);
  }while(settle.ElapsedMilliseconds<100);
  if(!after.Clean||after.X!=x||after.Y!=y||Check()!=hit||!SameHoverDesktop(desk,ReadHoverDesktop()))
   throw new InvalidOperationException("actual single chart input not physically placed at exact owned destination");
  attempt.Phase="complete";
  return new HoverMove{BeforeX=beforeX,BeforeY=beforeY,X=x,Y=y,NormalizedX=nx,NormalizedY=ny,Desktop=desk,InputCount=count,Flags=flags,Hit=hit.ToInt64(),Root=hwnd.ToInt64(),Foreground=GetForegroundWindow().ToInt64(),Owner=pid,Clean=after.Clean,Begin=begin,SendEnd=sendEnd,End=System.Diagnostics.Stopwatch.GetTimestamp()};
 }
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
   if(Test-Path -LiteralPath (Join-Path $CaseRoot 'case-failed.json')) {throw 'Actual app fixture reported failure'}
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
  Write-NewUtf8 (Join-Path $EvidenceRoot 'viewport-initial.json') ([ordered]@{ownedHwnd=[long]$h;frame=Frame-Coordinates $frame;stableReads=$stable+1}|ConvertTo-Json -Depth 6)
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
  type=$el.Current.ControlType.ProgrammaticName;offscreen=$el.Current.IsOffscreen;runtimeId=($el.GetRuntimeId() -join ':');
  left=$r.Left;top=$r.Top;width=$r.Width;height=$r.Height}
}
# Geometry, not IsOffscreen alone: WinUI may report a partially clipped TextBlock
# as visible. Reserve a conservative 32-DIP vertical inset for ContentScroll's
# real compact/wide bottom padding (24/28 DIP) and capture only fully contained peers.
function Required-ViewportPeers($Peers,$Expected,[string]$Stage){
 $ids=@('TrafficQaLabel','TrafficQaValue')
 if($Expected.unit -ne ''){$ids+=@('TrafficQaUnit')}
 if($Stage -cin @('01b-rate-only-unknown','05a-missing-after-known')){
  $ids+=@('TrafficQaDownValue','TrafficQaDownUnit','TrafficQaUpValue','TrafficQaUpUnit')
 }elseif($Stage.StartsWith('rate-',[StringComparison]::Ordinal)){
  $ids+=@('TrafficQaDownValue')
  if($Expected.rate.du -cne ''){$ids+=@('TrafficQaDownUnit')}
  $ids+=@('TrafficQaUpValue')
  if($Expected.rate.uu -cne ''){$ids+=@('TrafficQaUpUnit')}
 }
 foreach($id in $ids){
  Assert-QA ($Peers[$id].Count -eq 1) "actual viewport anchor missing or ambiguous $id"
  $Peers[$id][0]
 }
}
function Viewport-Number($n){
 return (($n -is [int] -or $n -is [long] -or $n -is [double] -or $n -is [single] -or $n -is [decimal]) -and
   -not [double]::IsNaN([double]$n) -and -not [double]::IsInfinity([double]$n) -and [Math]::Abs([double]$n) -le 10000000)
}
function Same-PhysicalClient($a,$b){
 return (($a|ConvertTo-Json -Compress) -ceq ($b|ConvertTo-Json -Compress))
}
function Assert-LabelGroupStageBinding($App,$Proof,[bool]$Known){
 $l=$App.labelLayout;$g=$l.group;$b=$l.basis
 # Independent same-stage group actual size and basis, before raster scale.
 foreach($n in @($l.groupActualWidth,$l.groupActualHeight,$Proof.groupWidth,$Proof.groupHeight,$g.x,$g.y,$g.width,$g.height,
   $b.origin.x,$b.origin.y,$b.unitX.x,$b.unitX.y,$b.unitY.x,$b.unitY.y)){
  Assert-QA (Viewport-Number $n) 'finite actual label group transform and independent raw size'
 }
 $tol=.01
 Assert-QA ($l.groupActualWidth -gt 0 -and $l.groupActualHeight -gt 0 -and
  [Math]::Abs($l.groupActualWidth-$Proof.groupWidth) -le $tol -and [Math]::Abs($l.groupActualHeight-$Proof.groupHeight) -le $tol -and
  [Math]::Abs($g.width-$l.groupActualWidth) -le $tol -and [Math]::Abs($g.height-$l.groupActualHeight) -le $tol -and
  [Math]::Abs($g.x-$b.origin.x) -le $tol -and [Math]::Abs($g.y-$b.origin.y) -le $tol -and
  [Math]::Abs($b.unitX.x-$b.origin.x-1) -le $tol -and [Math]::Abs($b.unitX.y-$b.origin.y) -le $tol -and
  [Math]::Abs($b.unitY.x-$b.origin.x) -le $tol -and [Math]::Abs($b.unitY.y-$b.origin.y-1) -le $tol) 'actual group local size matches original capture and translation-only rooted basis'
 $pairs=@(@{id='TrafficQaValue';local=$l.valueLocal;raw=$Proof.valueRect})
 if($Known){$pairs+=@(@{id='TrafficQaUnit';local=$l.unitLocal;raw=$Proof.unitRect})}
 foreach($pair in $pairs){
  $row=@($App.targets|Where-Object {$_.id -ceq $pair.id})
  Assert-QA ($row.Count -eq 1) 'exact rooted value or unit from actual group'
  $root=$row[0].rect;$local=$pair.local;$raw=$pair.raw
  foreach($rect in @($root,$local,$raw)){
   Assert-QA ($null -ne $rect -and (Viewport-Number $rect.x) -and (Viewport-Number $rect.y) -and (Viewport-Number $rect.width) -and (Viewport-Number $rect.height) -and $rect.width -gt 0 -and $rect.height -gt 0) 'finite actual raw local and rooted semantic geometry'
  }
  foreach($k in @('x','y','width','height')){Assert-QA ([Math]::Abs($local[$k]-$raw[$k]) -le $tol) 'actual same local value/unit geometry across held stage'}
  Assert-QA ([Math]::Abs($root.x-($b.origin.x+$local.x)) -le $tol -and [Math]::Abs($root.y-($b.origin.y+$local.y)) -le $tol -and
   [Math]::Abs($root.width-$local.width) -le $tol -and [Math]::Abs($root.height-$local.height) -le $tol) 'actual rooted semantic maps independently measured local rect through group translation'
 }
}
function Actual-AppViewportAnchor($Frame,$Client,$App,$Required,[string]$Stage,[long]$Hwnd,[long]$Generation,[long]$Requested,[bool]$Final){
 Assert-QA ($App.schema -ceq 'qa-actual-xaml-viewport-v1' -and $App.stage -ceq $Stage -and $App.processId -eq $Frame.owner -and $App.hwnd -eq $Hwnd -and
  $App.generation -eq $Generation -and (($Final -and $App.requested -ge $Requested -and $App.requested -le $Requested+1) -or (-not $Final -and $App.requested -eq $Requested)) -and
  $App.requestToken -ceq ('viewport-measure:'+ $Stage + ':' + $Generation.ToString([Globalization.CultureInfo]::InvariantCulture) + ':' + $Requested.ToString([Globalization.CultureInfo]::InvariantCulture)) -and
  $App.layout -ceq $Layout -and $App.theme -ceq $Theme) 'actual app viewport stage/HWND/generation identity'
 Assert-QA ($App.reachedScroll -eq $true -and $App.presenterCount -eq 1 -and $App.presenterType -ceq 'Microsoft.UI.Xaml.Controls.ScrollContentPresenter' -and
  @($App.chain).Count -ge 3 -and @($App.chain).Count -le 24 -and $App.chain[0] -ceq 'Microsoft.UI.Xaml.Controls.StackPanel' -and $App.chain[-1] -ceq 'Microsoft.UI.Xaml.Controls.ScrollViewer' -and
  @($App.chain|Where-Object {$_ -ceq 'Microsoft.UI.Xaml.Controls.ScrollContentPresenter'}).Count -eq 1) 'actual PageStack visual ancestry to exact ContentScroll presenter'
 foreach($n in @($App.xamlWidth,$App.xamlHeight,$App.scale,$App.presenterViewportWidth,$App.presenterViewportHeight,$App.scrollViewportWidth,$App.scrollViewportHeight,
  $App.padding.left,$App.padding.top,$App.padding.right,$App.padding.bottom,$App.zoom,$App.horizontalOffset,$App.verticalOffset,$App.scrollableHeight)){
  Assert-QA (Viewport-Number $n) 'actual finite app viewport geometry'
 }
 Assert-QA ($App.zoom -eq 1 -and $App.horizontalOffset -eq 0 -and $App.verticalOffset -ge 0 -and $App.scrollableHeight -ge 0 -and
  $App.verticalOffset -le $App.scrollableHeight+1 -and $App.scale -gt 0 -and [Math]::Abs([double]$App.scale-[double]$Frame.dpi/96.0) -le .005 -and
  [Math]::Abs($App.xamlWidth*$App.scale-($Client.right-$Client.left)) -le 2 -and [Math]::Abs($App.xamlHeight*$App.scale-($Client.bottom-$Client.top)) -le 2) 'actual XAML scale/content size matches owned physical client'
 foreach($r in @($App.rootRect,$App.scrollRect,$App.presenterRect)){
  Assert-QA ($null -ne $r -and (Viewport-Number $r.x) -and (Viewport-Number $r.y) -and (Viewport-Number $r.width) -and (Viewport-Number $r.height) -and $r.width -gt 0 -and $r.height -gt 0) 'actual app visual transformed rectangle'
 }
 Assert-QA ($App.rootRect.x -ge -1 -and $App.rootRect.y -ge -1 -and $App.rootRect.x+$App.rootRect.width -le $App.xamlWidth+1 -and
  $App.rootRect.y+$App.rootRect.height -le $App.xamlHeight+1 -and $App.presenterViewportWidth -gt 0 -and $App.presenterViewportHeight -gt 0 -and
  $App.scrollViewportWidth -gt 0 -and $App.scrollViewportHeight -gt 0 -and $App.padding.left -ge 0 -and $App.padding.top -ge 0 -and $App.padding.right -ge 0 -and $App.padding.bottom -ge 0) 'actual visual root/presenter/padding bounds'
 $scale=[double]$App.scale
 function Physical-Rect($r){return [ordered]@{left=$Client.left+$r.x*$scale;top=$Client.top+$r.y*$scale;
  right=$Client.left+($r.x+$r.width)*$scale;bottom=$Client.top+($r.y+$r.height)*$scale}}
 $root=Physical-Rect $App.rootRect
 $padded=Physical-Rect ([ordered]@{x=$App.scrollRect.x+$App.padding.left;y=$App.scrollRect.y+$App.padding.top;
  width=$App.scrollRect.width-$App.padding.left-$App.padding.right;height=$App.scrollRect.height-$App.padding.top-$App.padding.bottom})
 $presenter=Physical-Rect ([ordered]@{x=$App.presenterRect.x;y=$App.presenterRect.y;
  width=[Math]::Min([double]$App.presenterRect.width,[Math]::Min([double]$App.presenterViewportWidth,[double]$App.scrollViewportWidth));
  height=[Math]::Min([double]$App.presenterRect.height,[Math]::Min([double]$App.presenterViewportHeight,[double]$App.scrollViewportHeight))})
 $clip=[ordered]@{left=[double](@($Frame.left,$Client.left,$root.left,$padded.left,$presenter.left)|Measure-Object -Maximum).Maximum;
  top=[double](@($Frame.top,$Client.top,$root.top,$padded.top,$presenter.top)|Measure-Object -Maximum).Maximum;
  right=[double](@($Frame.right,$Client.right,$root.right,$padded.right,$presenter.right)|Measure-Object -Minimum).Minimum;
  bottom=[double](@($Frame.bottom,$Client.bottom,$root.bottom,$padded.bottom,$presenter.bottom)|Measure-Object -Minimum).Minimum}
 Assert-QA ($clip.left -lt $clip.right -and $clip.top -lt $clip.bottom) 'actual XAML presenter/scroll/client/DWM intersection empty'
 foreach($peer in $Required){
  $row=@($App.targets|Where-Object {$_.id -ceq $peer.id})
  Assert-QA ($row.Count -eq 1) 'actual unique app semantic viewport target'
  $r=$row[0].rect
  Assert-QA ((Viewport-Number $r.x) -and (Viewport-Number $r.y) -and (Viewport-Number $r.width) -and (Viewport-Number $r.height) -and $r.width -gt 0 -and $r.height -gt 0) 'actual target XAML geometry'
  $physical=Physical-Rect $r
  function Matches-Peer($box){return ([Math]::Abs($box.left-$peer.left) -le 2 -and [Math]::Abs($box.top-$peer.top) -le 2 -and
    [Math]::Abs($box.right-($peer.left+$peer.width)) -le 2 -and [Math]::Abs($box.bottom-($peer.top+$peer.height)) -le 2)}
  $match=Matches-Peer $physical
  if($peer.id -ceq 'TrafficQaLabel'){
   $label=$App.labelLayout
   Assert-QA ($label.parentVerified -is [bool] -and $label.parentVerified -and $label.firstChildVerified -is [bool] -and $label.firstChildVerified -and
    $label.parentType -ceq 'Microsoft.UI.Xaml.Controls.StackPanel' -and $label.alignment -ceq 'Stretch') 'actual named stretched first-child label parent'
   foreach($rr in @($label.group,$label.slot)){
    Assert-QA ($null -ne $rr -and (Viewport-Number $rr.x) -and (Viewport-Number $rr.y) -and (Viewport-Number $rr.width) -and (Viewport-Number $rr.height) -and $rr.width -gt 0 -and $rr.height -gt 0) 'actual finite label allocated slot/group geometry'
   }
   $slot=Physical-Rect $label.slot;$group=Physical-Rect $label.group
   Assert-QA ([Math]::Abs($slot.left-$group.left) -le 2 -and [Math]::Abs($slot.right-$group.right) -le 2 -and
    [Math]::Abs($slot.top-$group.top) -le 2 -and $slot.bottom -le $group.bottom+2 -and
    [Math]::Abs($physical.left-$slot.left) -le 2 -and [Math]::Abs($physical.top-$slot.top) -le 2 -and
    [Math]::Abs($physical.bottom-$slot.bottom) -le 2 -and $physical.right -le $slot.right+2) 'actual rendered label lies in exact first allocated row of its measured group'
   $slotMatch=Matches-Peer $slot
   $match=$match -or $slotMatch
   if($Final -and $slotMatch){
    Assert-QA ($slot.left -ge $clip.left -and $slot.top -ge $clip.top -and $slot.right -le $clip.right -and $slot.bottom -le $clip.bottom) 'final actual allocated label slot is clipped'
   }
  }
  Assert-QA $match 'actual transformed app target does not match owned physical UIA bounds (label rendered or measured slot only)'
  if($Final){
   Assert-QA ($physical.left -ge $clip.left -and $physical.top -ge $clip.top -and $physical.right -le $clip.right -and $physical.bottom -le $clip.bottom) 'final actual rendered app target is clipped'
  }
 }
 return [ordered]@{clip=$clip;client=$Client;scale=$scale;scrollableHeightPx=$App.scrollableHeight*$scale;root=$root;padded=$padded;presenter=$presenter}
}
function Static-AppViewport($App){
 return [ordered]@{schema=$App.schema;stage=$App.stage;requestToken=$App.requestToken;processId=$App.processId;hwnd=$App.hwnd;generation=$App.generation;layout=$App.layout;theme=$App.theme;
  xamlWidth=$App.xamlWidth;xamlHeight=$App.xamlHeight;scale=$App.scale;rootRect=$App.rootRect;scrollRect=$App.scrollRect;chain=$App.chain;
  reachedScroll=$App.reachedScroll;presenterCount=$App.presenterCount;presenterType=$App.presenterType;presenterName=$App.presenterName;presenterRect=$App.presenterRect;
  presenterViewportWidth=$App.presenterViewportWidth;presenterViewportHeight=$App.presenterViewportHeight;scrollViewportWidth=$App.scrollViewportWidth;
  scrollViewportHeight=$App.scrollViewportHeight;padding=$App.padding;zoom=$App.zoom;horizontalOffset=$App.horizontalOffset;scrollableHeight=$App.scrollableHeight}
}
function Label-LayoutMovement($Before,$After,[double]$DyPx,[double]$Scale){
 foreach($k in @('parentVerified','firstChildVerified','parentType','alignment')){if($Before.labelLayout[$k] -cne $After.labelLayout[$k]){return $false}}
 $beforeRender=@($Before.targets|Where-Object {$_.id -ceq 'TrafficQaLabel'})
 $afterRender=@($After.targets|Where-Object {$_.id -ceq 'TrafficQaLabel'})
 if($beforeRender.Count -ne 1 -or $afterRender.Count -ne 1){return $false}
 $pairs=@(@{a=$Before.labelLayout.group;b=$After.labelLayout.group},@{a=$Before.labelLayout.slot;b=$After.labelLayout.slot},@{a=$beforeRender[0].rect;b=$afterRender[0].rect})
 foreach($pair in $pairs){
  $a=$pair.a;$b=$pair.b
  if([Math]::Abs(($b.x-$a.x)*$Scale) -gt 2 -or [Math]::Abs(($b.width-$a.width)*$Scale) -gt 2 -or
    [Math]::Abs(($b.height-$a.height)*$Scale) -gt 2 -or [Math]::Abs(($b.y-$a.y)*$Scale-$DyPx) -gt 2){return $false}
 }
 return $true
}
function App-OffsetBound($App,$Snapshot){
 if($Snapshot.verticallyScrollable){
  Assert-QA ($App.scrollableHeight -gt 0 -and [Math]::Abs($App.verticalOffset/$App.scrollableHeight*100-$Snapshot.verticalPercent) -le 2) 'actual app offset and owned UIA scroll percentage disagree'
 }else{Assert-QA ($App.verticalOffset -eq 0) 'unexpected actual offset in non-scrollable viewport'}
 $edge=$Snapshot.coverage.boundaryRelief
 if($edge -cin @('top','bottom')){
  Assert-QA ($Snapshot.patternAvailable -is [bool] -and $Snapshot.patternAvailable -and $Snapshot.verticallyScrollable -is [bool] -and $Snapshot.verticallyScrollable -and
   (Viewport-Number $Snapshot.verticalPercent) -and $App.scrollableHeight -gt 0 -and
   (($edge -ceq 'top' -and $Snapshot.verticalPercent -eq 0 -and [Math]::Abs([double]$App.verticalOffset) -le .01) -or
    ($edge -ceq 'bottom' -and $Snapshot.verticalPercent -eq 100 -and [Math]::Abs($App.scrollableHeight-$App.verticalOffset) -le .01))) 'actual app offset and UIA exact attainable scroll endpoint disagree'
  $clip=$Snapshot.appClip;$pane=$Snapshot.pane;$client=$Snapshot.client;$scale=[double]$App.scale
  $safe=[ordered]@{left=[Math]::Max([double]$clip.left,[double]$pane.left)+2;top=[Math]::Max([double]$clip.top,[double]$pane.top)+2;
   right=[Math]::Min([double]$clip.right,[double]($pane.left+$pane.width))-2;bottom=[Math]::Min([double]$clip.bottom,[double]($pane.top+$pane.height))-2}
  $boxes=@(foreach($peer in $Snapshot.required){
   $row=@($App.targets|Where-Object {$_.id -ceq $peer.id})
   Assert-QA ($row.Count -eq 1) 'actual endpoint rendered semantic target missing'
   $row[0].rect
   if($peer.id -ceq 'TrafficQaLabel'){$App.labelLayout.slot}
  })
  foreach($r in $boxes){
   Assert-QA ((Viewport-Number $r.x) -and (Viewport-Number $r.y) -and (Viewport-Number $r.width) -and (Viewport-Number $r.height) -and $r.width -gt 0 -and $r.height -gt 0 -and
    $client.left+$r.x*$scale -ge $safe.left -and $client.top+$r.y*$scale -ge $safe.top -and
    $client.left+($r.x+$r.width)*$scale -le $safe.right -and $client.top+($r.y+$r.height)*$scale -le $safe.bottom) 'actual endpoint rendered target/slot lacks full two pixel clip margin'
  }
 }
}
function Measure-TrafficViewport($Frame,$Pane,$Required,$Clip,$PatternAvailable=$false,$Scrollable=$false,$Percent=$null){
 Assert-QA ($Pane.id -ceq 'TrafficQaScroll' -and $Pane.pid -eq $Frame.owner -and $Pane.runtimeId -is [string] -and -not [string]::IsNullOrEmpty($Pane.runtimeId) -and $Pane.type -is [string] -and $Pane.type.StartsWith('ControlType.',[StringComparison]::Ordinal) -and $Pane.name -is [string] -and -not $Pane.offscreen) 'actual owned visible ContentScroll anchor'
 Assert-QA (@($Required).Count -ge 2 -and @($Required.runtimeId|Sort-Object -Unique).Count -eq @($Required).Count) 'distinct exact viewport peers'
 foreach($item in @($Pane)+@($Required)){
  Assert-QA ($item.pid -eq $Frame.owner -and $item.runtimeId -is [string] -and -not [string]::IsNullOrEmpty($item.runtimeId) -and $item.type -is [string] -and $item.type.StartsWith('ControlType.',[StringComparison]::Ordinal) -and $item.name -is [string] -and
   (Viewport-Number $item.left) -and (Viewport-Number $item.top) -and
   (Viewport-Number $item.width) -and (Viewport-Number $item.height) -and $item.width -gt 0 -and $item.height -gt 0) 'actual finite owned viewport peer bounds'
 }
 # The automation provider rectangle is an owned anchor, not an assertion
 # that the entire scrollable content is visible. Intersect the independently
 # measured actual XAML/client clip before requiring every semantic peer.
 foreach($n in @($Clip.left,$Clip.top,$Clip.right,$Clip.bottom)){Assert-QA (Viewport-Number $n) 'finite actual app viewport clip'}
 Assert-QA ($Clip.left -ge $Frame.left -and $Clip.top -ge $Frame.top -and $Clip.right -le $Frame.right -and $Clip.bottom -le $Frame.bottom -and
  $Clip.left -lt $Clip.right -and $Clip.top -lt $Clip.bottom) 'actual app viewport clip outside physical frame'
 $inset=[int][Math]::Ceiling(32.0*[double]$Frame.dpi/96.0)
 $base=[ordered]@{left=[Math]::Max([double]$Clip.left,[double]$Pane.left);top=[Math]::Max([double]$Clip.top,[double]$Pane.top);
  right=[Math]::Min([double]$Clip.right,[double]($Pane.left+$Pane.width));bottom=[Math]::Min([double]$Clip.bottom,[double]($Pane.top+$Pane.height))}
 $safe=[ordered]@{left=$base.left;top=$base.top+$inset;right=$base.right;bottom=$base.bottom-$inset}
 $extent=[ordered]@{left=[double]($Required.left|Measure-Object -Minimum).Minimum;top=[double]($Required.top|Measure-Object -Minimum).Minimum;
  right=[double](@($Required|ForEach-Object {$_.left+$_.width})|Measure-Object -Maximum).Maximum;
  bottom=[double](@($Required|ForEach-Object {$_.top+$_.height})|Measure-Object -Maximum).Maximum}
 # The 32 DIP comfort inset remains mandatory wherever actual scroll can
 # attain it. Only a genuine vertical endpoint can remove an impossible
 # inset at that edge, and all peers still need a 2 physical pixel margin.
 $boundary='none'
 if($PatternAvailable -is [bool] -and $PatternAvailable -and $Scrollable -is [bool] -and $Scrollable -and (Viewport-Number $Percent) -and
  $extent.left -ge $base.left+2 -and $extent.right -le $base.right-2 -and $extent.top -ge $base.top+2 -and $extent.bottom -le $base.bottom-2){
  if($Percent -eq 0 -and $extent.top -lt $safe.top -and $extent.bottom -le $safe.bottom){
   $boundary='top';$safe.top=$base.top+2
  }elseif($Percent -eq 100 -and $extent.bottom -gt $safe.bottom -and $extent.top -ge $safe.top){
   $boundary='bottom';$safe.bottom=$base.bottom-2
  }
 }
 Assert-QA ($safe.top -lt $safe.bottom -and $safe.left -lt $safe.right -and $extent.left -ge $safe.left -and
  $extent.right -le $safe.right -and $extent.bottom-$extent.top -le $safe.bottom-$safe.top) 'actual peer envelope cannot fit safe ContentScroll viewport'
 $direction=if($extent.top -lt $safe.top){'Decrement'}elseif($extent.bottom -gt $safe.bottom){'Increment'}elseif(@($Required|Where-Object {$_.offscreen}).Count -gt 0){'Wait'}else{'Fit'}
 return [ordered]@{insetPx=$inset;boundaryRelief=$boundary;safe=$safe;extent=$extent;direction=$direction}
}
function Read-TrafficViewportSnapshot($Scroll,[IntPtr]$Hwnd,$Peers,$Expected,[string]$Stage){
 Require-Owned $Scroll
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  $frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($Hwnd,[uint32]$script:p.Id))
  $pane=Peer-Proof $Scroll
  $script:activeViewportProbe=[ordered]@{frame=$frame;pane=$pane;client=$null;appViewport=$script:stageAppViewport;required=$null}
  try{
   $c=[BatchAWindowCapture]::ReadOwnedClientFrame($Hwnd,[uint32]$script:p.Id)
   $client=[ordered]@{left=$c.Left;top=$c.Top;right=$c.Right;bottom=$c.Bottom}
   $script:activeViewportProbe.client=$client
   $required=@(Required-ViewportPeers $Peers $Expected $Stage)
   $script:activeViewportProbe.required=$required
  }finally{
   if($null -eq $script:stageAnchor -and -not $script:initialViewportJournaled){
    Write-NewUtf8 (Join-Path $EvidenceRoot ('viewport-probe-'+$Stage+'.json')) ($script:activeViewportProbe|ConvertTo-Json -Depth 18)
    $script:initialViewportJournaled=$true
   }
  }
  if($null -eq $script:stageAnchor){
   $script:stageAnchor=Actual-AppViewportAnchor $frame $client $script:stageAppViewport $required $Stage ([long]$Hwnd) $script:stageGeneration $script:stageRequested $false
  }
  Assert-OwnedSafety (Same-PhysicalClient $client $script:stageAnchor.client) 'actual owned physical client changed'
  $patt=$null;$available=$false;$scrollable=$false;$percent=$null;$viewSize=$null
  if($Scroll.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$patt)){
   $axis=[System.Windows.Automation.ScrollPattern]$patt;$available=$true
   $scrollable=[bool]$axis.Current.VerticallyScrollable
   $percent=[double]$axis.Current.VerticalScrollPercent;$viewSize=[double]$axis.Current.VerticalViewSize
   Assert-QA ((Viewport-Number $percent) -and (Viewport-Number $viewSize) -and $viewSize -ge 0 -and $viewSize -le 100 -and
    (($scrollable -and $percent -ge 0 -and $percent -le 100) -or (-not $scrollable -and $percent -eq -1))) 'actual ScrollPattern numeric range'
  }
  # The first immutable raw probe is already journaled. Keep the latest
  # actual pattern snapshot for red diagnostics as well, even if coverage fails.
  $script:activeViewportProbe['scrollState']=[ordered]@{patternAvailable=$available;verticallyScrollable=$scrollable;verticalPercent=$percent;verticalViewSize=$viewSize}
  $coverage=Measure-TrafficViewport $frame $pane $required $script:stageAnchor.clip $available $scrollable $percent
  $script:activeViewportProbe['coverage']=$coverage
  return [ordered]@{frame=$frame;pane=$pane;client=$client;appClip=$script:stageAnchor.clip;required=$required;coverage=$coverage;patternAvailable=$available;
   verticallyScrollable=$scrollable;verticalPercent=$percent;verticalViewSize=$viewSize}
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
}
function Same-ViewportIdentity($First,$Next){
 foreach($k in @('id','pid','runtimeId','name','type','offscreen')){if($First.pane[$k] -cne $Next.pane[$k]){return $false}}
 return (($First.frame|ConvertTo-Json -Compress) -ceq ($Next.frame|ConvertTo-Json -Compress) -and
  (Same-PhysicalClient $First.client $Next.client) -and
  ($First.appClip|ConvertTo-Json -Compress) -ceq ($Next.appClip|ConvertTo-Json -Compress))
}
function Same-RequiredViewportIdentity($First,$Next){
 if(-not(Same-ViewportIdentity $First $Next) -or $First.required.Count -ne $Next.required.Count -or
   $First.patternAvailable -ne $Next.patternAvailable -or $First.verticallyScrollable -ne $Next.verticallyScrollable -or
   $First.verticalViewSize -ne $Next.verticalViewSize){return $false}
 for($i=0;$i -lt $First.required.Count;$i++){
  $a=$First.required[$i];$b=$Next.required[$i]
  foreach($key in @('id','pid','runtimeId','name','type','width','height')){
   if($a[$key] -cne $b[$key]){return $false}
  }
 }
 return $true
}
function Same-ViewportNoMove($First,$Next){
 if(-not(Same-RequiredViewportIdentity $First $Next) -or ($First.pane|ConvertTo-Json -Compress) -cne ($Next.pane|ConvertTo-Json -Compress) -or $First.verticalPercent -ne $Next.verticalPercent -or
   ($First.coverage.safe|ConvertTo-Json -Compress) -cne ($Next.coverage.safe|ConvertTo-Json -Compress) -or
   ($First.coverage.extent|ConvertTo-Json -Compress) -cne ($Next.coverage.extent|ConvertTo-Json -Compress) -or
   $First.coverage.insetPx -ne $Next.coverage.insetPx -or $First.coverage.boundaryRelief -cne $Next.coverage.boundaryRelief){return $false}
 for($i=0;$i -lt $First.required.Count;$i++){
  if($First.required[$i].left -ne $Next.required[$i].left -or $First.required[$i].top -ne $Next.required[$i].top){return $false}
 }
 return $true # only actual visibility flags may settle without a recorded scroll
}
function Actual-ViewportMovement($Before,$After,[string]$Direction,[double]$ScrollSpanPx){
 if(-not(Same-RequiredViewportIdentity $Before $After) -or -not $Before.patternAvailable -or -not $Before.verticallyScrollable -or
  -not $After.patternAvailable -or -not $After.verticallyScrollable -or $Before.coverage.direction -cne $Direction){return $false}
 if($Direction -ceq 'Increment'){if($After.verticalPercent -le $Before.verticalPercent){return $false}}
 elseif($Direction -ceq 'Decrement'){if($After.verticalPercent -ge $Before.verticalPercent){return $false}}
 else{return $false}
 if(-not(Viewport-Number $ScrollSpanPx) -or $ScrollSpanPx -le 0){return $false}
 $expected=-(($After.verticalPercent-$Before.verticalPercent)/100.0)*$ScrollSpanPx
 # 2 physical pixels for layout rounding plus capped one percentage-point span.
 $tolerance=2.0+[Math]::Min(8.0,$ScrollSpanPx*.01)
 $deltas=@()
 for($i=0;$i -lt $Before.required.Count;$i++){
  $a=$Before.required[$i];$b=$After.required[$i];$dy=$b.top-$a.top
  if($a.left -ne $b.left -or ($Direction -ceq 'Increment' -and $dy -ge 0) -or ($Direction -ceq 'Decrement' -and $dy -le 0) -or [Math]::Abs($dy-$expected) -gt $tolerance){return $false}
  $deltas+=@($dy)
 }
 return (($deltas|Measure-Object -Maximum).Maximum-($deltas|Measure-Object -Minimum).Minimum -le 1)
}
function Ensure-TrafficViewport($Scroll,[IntPtr]$Hwnd,$Expected,[string]$Stage){
 # Independently match the same held actual app token to four consecutive
 # real, unchanged, owned UIA snapshots before authorizing any scroll.
 $preTimer=[Diagnostics.Stopwatch]::StartNew()
 $initial=$null;$script:preScrollStability=@()
 for($sample=0;$sample -lt 4;$sample++){
  if($sample -gt 0){Start-Sleep -Milliseconds 60}
  $seen=Read-TrafficViewportSnapshot $Scroll $Hwnd (Actual-TrafficPeers) $Expected $Stage
  $observedAnchor=Actual-AppViewportAnchor $seen.frame $seen.client $script:stageAppViewport $seen.required $Stage ([long]$Hwnd) $script:stageGeneration $script:stageRequested $false
  App-OffsetBound $script:stageAppViewport $seen
  Assert-OwnedSafety (($observedAnchor|ConvertTo-Json -Depth 10 -Compress) -ceq ($script:stageAnchor|ConvertTo-Json -Depth 10 -Compress)) 'actual independently matched pre-scroll app anchor changed'
  if($null -eq $initial){$initial=$seen}
  $script:preScrollStability+=@([ordered]@{sample=$sample;elapsedMilliseconds=$preTimer.Elapsed.TotalMilliseconds;appToken=$script:stageAppViewport.requestToken;snapshot=$seen})
  Assert-OwnedSafety (Same-ViewportIdentity $initial $seen) 'actual pre-scroll ownership changed'
  Assert-QA (($initial|ConvertTo-Json -Depth 18 -Compress) -ceq ($seen|ConvertTo-Json -Depth 18 -Compress)) 'actual pre-scroll geometry not settled'
 }
 Assert-PreScrollStability $script:preScrollStability $initial $script:stageAppViewport.requestToken
 $timer=[Diagnostics.Stopwatch]::StartNew()
 $current=$initial;$moves=[Collections.Generic.List[object]]::new()
 $script:activeViewportProgress=[ordered]@{initial=$initial;moves=@();settled=$null}
 while($timer.Elapsed.TotalSeconds -lt 5){
  Assert-OwnedSafety (Same-ViewportIdentity $initial $current) 'actual ContentScroll/window identity or bounds changed'
  Assert-QA (Same-RequiredViewportIdentity $initial $current) 'actual required ordered peer identity changed'
  $action=$current.coverage.direction
  if($action -ceq 'Fit' -or $action -ceq 'Wait'){
   Start-Sleep -Milliseconds 80
   $next=Read-TrafficViewportSnapshot $Scroll $Hwnd (Actual-TrafficPeers) $Expected $Stage
   Assert-OwnedSafety (Same-ViewportIdentity $initial $next) 'actual ContentScroll/window identity or bounds changed'
   Assert-QA (Same-ViewportNoMove $current $next) 'actual unrecorded geometry or percentage drift during visibility settle'
   if($action -ceq 'Fit' -and ($current|ConvertTo-Json -Depth 14 -Compress) -ceq ($next|ConvertTo-Json -Depth 14 -Compress)){
    $previousCommitted=if($moves.Count -eq 0){$initial}else{$moves[$moves.Count-1].after}
    Assert-QA (Same-ViewportNoMove $previousCommitted $next) 'actual unrecorded transition before final viewport'
    Assert-QA ($moves.Count -gt 0 -or $initial.coverage.direction -cin @('Fit','Wait')) 'actual clipped initial viewport required a recorded scroll'
    $script:activeViewportProgress=[ordered]@{initial=$initial;moves=@($moves.ToArray());settled=$next}
    return $script:activeViewportProgress
   }
   $current=$next;continue
  }
  Assert-QA ($moves.Count -lt 8 -and $current.patternAvailable -and $current.verticallyScrollable) 'bounded actual owned vertical ScrollPattern unavailable'
  Require-Owned $Scroll
  $axis=[System.Windows.Automation.ScrollPattern]$Scroll.GetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern)
  $before=$current
  $previousCommitted=if($moves.Count -eq 0){$initial}else{$moves[$moves.Count-1].after}
  Assert-QA (Same-ViewportNoMove $previousCommitted $before) 'actual unrecorded transition before scroll movement'
  Assert-QA ($axis.Current.VerticallyScrollable -and [double]$axis.Current.VerticalScrollPercent -eq $before.verticalPercent) 'actual scroll changed before requested movement'
  $amount=if($action -ceq 'Increment'){[System.Windows.Automation.ScrollAmount]::SmallIncrement}else{[System.Windows.Automation.ScrollAmount]::SmallDecrement}
  $axis.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,$amount)
  $progress=[Diagnostics.Stopwatch]::StartNew();$previous=$null;$moved=$false
  do{
   Start-Sleep -Milliseconds 70
   $next=Read-TrafficViewportSnapshot $Scroll $Hwnd (Actual-TrafficPeers) $Expected $Stage
   Assert-OwnedSafety (Same-ViewportIdentity $initial $next) 'actual ContentScroll/window identity or bounds changed while scrolling'
   Assert-QA (Same-RequiredViewportIdentity $initial $next) 'actual required ordered peer identity changed during scroll'
   $moved=Actual-ViewportMovement $before $next $action $script:stageAnchor.scrollableHeightPx
   $stable=$moved -and $null -ne $previous -and ($next|ConvertTo-Json -Depth 14 -Compress) -ceq ($previous|ConvertTo-Json -Depth 14 -Compress)
   $previous=$next
  }while(-not $stable -and $progress.Elapsed.TotalMilliseconds -lt 850 -and $timer.Elapsed.TotalSeconds -lt 5)
  Assert-QA ($moved -and $stable) 'actual owned scroll did not move and settle in requested direction'
  $moves.Add([ordered]@{direction=$action;before=$before;after=$next})
  $current=$next
  $script:activeViewportProgress=[ordered]@{initial=$initial;moves=@($moves.ToArray());settled=$null}
 }
 throw 'Bounded actual ContentScroll peer envelope did not become fully visible'
}

function Actual-TrafficPeers {
 $script:p.Refresh();$h=$script:p.MainWindowHandle
 Assert-OwnedSafety ($h -ne [IntPtr]::Zero) 'Actual owned HWND absent'
 $script:w=$AE::FromHandle($h);Require-Owned $script:w
 $ids=@('TrafficQaLabel','TrafficQaValue','TrafficQaUnit','TrafficQaDownValue','TrafficQaDownUnit','TrafficQaUpValue','TrafficQaUpUnit')
 $proof=[ordered]@{}
 foreach($id in $ids){
  $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,$id)
  $proof[$id]=@(foreach($e in $script:w.FindAll($Depth,$cond)){
    if($e.Current.ProcessId -eq $script:p.Id){Peer-Proof $e}
  })
 }
 return $proof
}
function Exact-VisiblePeer($Peers,[string]$Expected){
 return ($Peers.Count -eq 1 -and $Peers[0].name -ceq $Expected -and -not $Peers[0].offscreen -and
  $Peers[0].width -gt 0 -and $Peers[0].height -gt 0 -and $Peers[0].runtimeId)
}
function Peers-Match($Peers,$Expected,[string]$Stage,[string]$Label){
 if(-not(Exact-VisiblePeer $Peers.TrafficQaLabel $Label) -or -not(Exact-VisiblePeer $Peers.TrafficQaValue $Expected.value)){return $false}
 if($Expected.unit -ne ''){
  if(-not(Exact-VisiblePeer $Peers.TrafficQaUnit $Expected.unit)){return $false}
 }elseif($Peers.TrafficQaUnit.Count -gt 1 -or ($Peers.TrafficQaUnit.Count -eq 1 -and $Peers.TrafficQaUnit[0].name -cne '')){return $false}
 if($Stage -cin @('01b-rate-only-unknown','05a-missing-after-known')){
  foreach($id in @('TrafficQaDownValue','TrafficQaDownUnit','TrafficQaUpValue','TrafficQaUpUnit')){
   $want=@{TrafficQaDownValue='9.0';TrafficQaDownUnit='MB/s';TrafficQaUpValue='7.0';TrafficQaUpUnit='MB/s'}[$id]
   if(-not(Exact-VisiblePeer $Peers[$id] $want)){return $false}
  }
 }elseif($Stage.StartsWith('rate-',[StringComparison]::Ordinal)){
  foreach($id in @('TrafficQaDownValue','TrafficQaDownUnit','TrafficQaUpValue','TrafficQaUpUnit')){
   $value=@{TrafficQaDownValue=$Expected.rate.dv;TrafficQaDownUnit=$Expected.rate.du;TrafficQaUpValue=$Expected.rate.uv;TrafficQaUpUnit=$Expected.rate.uu}[$id]
   if($value -cne ''){if(-not(Exact-VisiblePeer $Peers[$id] $value)){return $false}}
   elseif($Peers[$id].Count -gt 1 -or ($Peers[$id].Count -eq 1 -and $Peers[$id][0].name -cne '')){return $false}
  }
 }
 return $true
}
function Assert-AppRootGeometryStability($Proof){
 $history=@($Proof.geometryHistory)
 Assert-QA ($Proof.geometryStable -is [bool] -and $Proof.geometryStable -and $history.Count -ge 4 -and $history.Count -le 16) 'actual bounded rooted geometry history'
 $previous=-1.0;$priorRequest=[long]$Proof.requested
 $want=($Proof.viewport|ConvertTo-Json -Depth 20 -Compress)
 for($i=0;$i -lt $history.Count;$i++){
  $r=$history[$i];$v=$r.viewport
  Assert-QA ($r.sample -is [long] -or $r.sample -is [int]) 'actual rooted sample index type'
  Assert-QA ($r.sample -eq $i -and (Viewport-Number $r.elapsedMilliseconds) -and $r.elapsedMilliseconds -gt $previous -and $r.elapsedMilliseconds -ge 0 -and
   $r.elapsedMilliseconds -le 2000 -and ($r.observedRequested -is [long] -or $r.observedRequested -is [int]) -and
   $r.observedRequested -ge $priorRequest -and $r.observedRequested -le ([long]$Proof.requested+1) -and
   $v.stage -ceq $Proof.name -and $v.requestToken -ceq $Proof.viewport.requestToken -and $v.generation -eq $Proof.generation -and $v.requested -eq $Proof.requested -and
   $v.processId -eq $Proof.viewport.processId -and $v.hwnd -eq $Proof.viewport.hwnd -and $v.layout -ceq $Proof.layout -and $v.theme -ceq $Proof.theme) 'actual ordered same-token root geometry measurement'
  if($i -ge $history.Count-4){
   Assert-QA (($v|ConvertTo-Json -Depth 20 -Compress) -ceq $want) 'actual whole rooted geometry not consecutively stable'
  }
  $previous=[double]$r.elapsedMilliseconds;$priorRequest=[long]$r.observedRequested
 }
 Assert-QA ($history[-1].elapsedMilliseconds-$history[-4].elapsedMilliseconds -ge 150) 'actual rooted geometry stable interval under 150ms'
}
function Assert-PreScrollStability($Rows,$Initial,[string]$Token){
 $samples=@($Rows);$last=-1.0
 Assert-QA ($samples.Count -eq 4) 'actual four same-token pre-scroll UIA measurements'
 $want=$Initial|ConvertTo-Json -Depth 18 -Compress
 for($i=0;$i -lt 4;$i++){
  $r=$samples[$i]
  Assert-QA (($r.sample -is [int] -or $r.sample -is [long]) -and $r.sample -eq $i -and $r.appToken -ceq $Token -and
   (Viewport-Number $r.elapsedMilliseconds) -and $r.elapsedMilliseconds -gt $last -and $r.elapsedMilliseconds -ge 0 -and $r.elapsedMilliseconds -le 2000 -and
   ($r.snapshot|ConvertTo-Json -Depth 18 -Compress) -ceq $want) 'actual pre-scroll UIA snapshot not same-token stable'
  $last=[double]$r.elapsedMilliseconds
 }
 Assert-QA ($samples[-1].elapsedMilliseconds-$samples[0].elapsedMilliseconds -ge 150) 'actual pre-scroll UIA stable interval under 150ms'
}
function Require-RenderedBounds($Proof,[bool]$Known){
 Assert-QA ($Proof.geometryStable -eq $true -and $Proof.groupWidth -gt 0 -and $Proof.groupHeight -gt 0) 'actual group geometry not settled'
 $rects=@($Proof.valueRect);if($Known){$rects+=@($Proof.unitRect)}
 foreach($r in $rects){
  Assert-QA ($r.width -gt 0 -and $r.height -gt 0 -and $r.x -ge -1 -and $r.y -ge -1 -and
   $r.x+$r.width -le $Proof.groupWidth+1 -and $r.y+$r.height -le $Proof.groupHeight+1) 'actual transformed peer outside session group'
 }
 if($Known){Assert-QA ($Proof.valueRect.x+$Proof.valueRect.width -le $Proof.unitRect.x+1) 'actual transformed number overlaps unit'}
}
# WinUI native dependency-property Single values can widen exactly to Double.
# Only the two exact source representations, type-checked, never epsilon.
function Test-NativeRateOpacity($Actual,[double]$Nominal){
 if($Nominal -ne .3 -and $Nominal -ne .35){return $false}
 if(-not ($Actual -is [double] -or $Actual -is [single] -or $Actual -is [int] -or $Actual -is [long])){return $false}
 $v=[double]$Actual
 return ([double]::IsFinite($v) -and ($v -eq $Nominal -or $v -eq [double][single]$Nominal))
}
function Verify-RateState($R,$Expected,$Stage,$TokenValue,[long]$Hwnd){
 Assert-QA ($R.stage -ceq $Stage -and $R.requestToken -ceq $TokenValue -and $R.capturedRequested -eq $script:stageRequested) 'exact app rate state token'
 $v=$R.state;$c=$v.chart;$e=$Expected.rate
 Assert-QA ($v.processId -eq $script:p.Id -and $v.hwnd -eq $Hwnd -and $v.generation -eq $script:stageGeneration -and
   $v.requested -ge $script:stageRequested -and $v.requested -le $script:stageRequested+1 -and $v.page -ceq '0' -and $v.visible -is [bool] -and $v.visible -and $v.minimized -is [bool] -and -not $v.minimized) 'actual same visible rate stage'
 Assert-QA ([string]$v.down -ceq [string]$e.down -and [string]$v.up -ceq [string]$e.up -and
   $v.downValue -ceq $e.dv -and $v.downUnit -ceq $e.du -and $v.upValue -ceq $e.uv -and $v.upUnit -ceq $e.uu) 'actual exact latest rate evidence/controls'
 Assert-QA ($c.sameSeries -is [bool] -and $c.sameSeries -and $c.active -is [bool] -and $c.active -eq ($null -ne $e.down -and $v.count -gt 0) -and
    $c.count -eq $v.count -and $c.revision -eq $v.revision) 'actual native chart activity and series identity'
 if($null -eq $e.down -or $v.count -lt 2){
  Assert-QA ($c.areaPresent -is [bool] -and -not $c.areaPresent -and $c.upPresent -is [bool] -and -not $c.upPresent -and
   (Test-NativeRateOpacity $c.downOpacity .3) -and $c.headOpacity -eq 0 -and $c.cursorOpacity -eq 0 -and $c.tipOpacity -eq 0 -and $null -eq $c.visibleTip) 'actual inactive chart retains no live cursor/tooltip'
 }else{
  Assert-QA ($c.areaPresent -is [bool] -and $c.areaPresent -and $c.upPresent -is [bool] -and $c.upPresent -and $c.downOpacity -eq 1 -and $c.headOpacity -eq 1) 'actual active native chart curves'
 }
}
function Invoke-RateChartHover($RateFinal,$Anchor,[IntPtr]$Hwnd,$Stage,$TokenValue){
 $b=$RateFinal.state.chart.host;$client=$Anchor.client;$clip=$Anchor.clip;$scale=[double]$Anchor.scale
 Assert-QA ($Stage -ceq 'rate-positive' -and $null -ne $b -and (Viewport-Number $b.x) -and (Viewport-Number $b.y) -and
  (Viewport-Number $b.width) -and (Viewport-Number $b.height) -and $b.width*$scale -ge 280 -and $b.height*$scale -ge 50) 'actual bounded chart host geometry'
 $rect=[ordered]@{left=$client.left+$b.x*$scale;top=$client.top+$b.y*$scale;right=$client.left+($b.x+$b.width)*$scale;bottom=$client.top+($b.y+$b.height)*$scale}
 Assert-QA ($rect.left -ge $clip.left+2 -and $rect.top -ge $clip.top+2 -and $rect.right -le $clip.right-2 -and $rect.bottom -le $clip.bottom-2) 'actual chart is entirely inside same owned physical clip'
 $interior=[ordered]@{left=[int]([Math]::Floor($rect.left)+1);top=[int]([Math]::Floor($rect.top)+1);right=[int]([Math]::Ceiling($rect.right)-1);bottom=[int]([Math]::Ceiling($rect.bottom)-1)}
 $j=[ordered]@{schema='actual-rate-hover-driver-v56';frequency=[Diagnostics.Stopwatch]::Frequency;rect=$rect;interior=$interior;clientReads=@();initial=$null;readyRequest=$null;readyRequestTick=$null;ready=$null;readyReadTick=$null;startMove=$null;start=$null;startReadTick=$null;targetMove=$null;finalRequestTick=$null;finalReadTick=$null;finished=$false;phase='cursor-pre';motionFailure=$null}
 $clock=[Diagnostics.Stopwatch]::StartNew();$prior=[BatchAWindowCapture]::EnterPhysicalPixels();$failed=$null
 function Confirm-HoverClient([string]$Phase){
  $c=[BatchAWindowCapture]::ReadOwnedClientFrame($Hwnd,[uint32]$script:p.Id)
  $v=[ordered]@{left=$c.Left;top=$c.Top;right=$c.Right;bottom=$c.Bottom}
  $j.clientReads+=@([ordered]@{phase=$Phase;client=$v;tick=[Diagnostics.Stopwatch]::GetTimestamp()})
  Assert-OwnedSafety ((Same-PhysicalClient $v $client) -and [BatchAWindowCapture]::GetForegroundWindow() -eq $Hwnd) 'actual same owned client and foreground before/after chart movement'
 }
 try{
  Confirm-HoverClient 'pre-request'
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $Hwnd) 'exact owned foreground before hover' 
  $j.initial=[BatchAWindowCapture]::ReadHoverCursor();Assert-OwnedSafety $j.initial.Clean 'actual no held mouse button/modifier before hover'
  $j.phase='ready-root-hit';$j.readyRequest="hover-ready:${TokenValue}:$($j.initial.X):$($j.initial.Y):$($interior.left):$($interior.top):$($interior.right):$($interior.bottom)"
  $j.readyRequestTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ('rate-hover-ready-'+$Stage+'.request')) $j.readyRequest
  $ready=Read-CaseJson ('rate-hover-ready-'+$Stage) 3;$j.ready=$ready;$j.readyReadTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-OwnedSafety ($ready.stage -ceq $Stage -and $ready.requestToken -ceq $TokenValue -and $ready.capturedRequested -eq $script:stageRequested -and $ready.frequency -eq $j.frequency -and
   $j.readyRequestTick -le $ready.armedTick -and $ready.armedTick -le $j.readyReadTick -and
   $ready.count -eq $RateFinal.state.count -and $ready.revision -eq $RateFinal.state.revision -and $ready.capacity -ge $ready.count -and $ready.Target.sampleIndex -eq $ready.count-1) 'actual independently rooted exact chart points and newest sample arm'
  $g=$ready.Geometry;$c=$g.corners
  Assert-OwnedSafety (($g.host|ConvertTo-Json -Compress) -ceq ($b|ConvertTo-Json -Compress) -and $g.scale -eq $scale -and
    ($g.driverInterior|ConvertTo-Json -Compress) -ceq ($interior|ConvertTo-Json -Compress)) 'actual current chart host and independently measured interior'
  foreach($k in @('left','top','right','bottom')){Assert-OwnedSafety (($c.$k -is [int] -or $c.$k -is [long]) -and (Viewport-Number $c.$k)) 'actual exact bounded app screen corners'}
  Assert-OwnedSafety ($c.left -lt $c.right -and $c.top -lt $c.bottom -and [Math]::Abs($c.right-$c.left-$b.width*$scale) -le 2 -and [Math]::Abs($c.bottom-$c.top-$b.height*$scale) -le 2) 'actual screen extent matches same held host and scale'
  $initialOutside=$j.initial.X -lt $c.left -or $j.initial.X -gt $c.right -or $j.initial.Y -lt $c.top -or $j.initial.Y -gt $c.bottom
  Assert-OwnedSafety ($ready.initialOutside -is [bool] -and $ready.initialOutside -eq $initialOutside) 'actual independently recomputed outside-chart start'
  $common=[ordered]@{left=[Math]::Max($c.left+1,$interior.left);top=[Math]::Max($c.top+1,$interior.top);right=[Math]::Min($c.right-1,$interior.right);bottom=[Math]::Min($c.bottom-1,$interior.bottom)}
  Assert-OwnedSafety ($common.right-$common.left -ge 4 -and $common.bottom -gt $common.top -and ($g.intersection|ConvertTo-Json -Compress) -ceq ($common|ConvertTo-Json -Compress)) 'actual exact two-source chart overlap'
  $x=[int]$common.right;$y=[int][Math]::Round(($common.top+$common.bottom)/2.0);$sx=if($j.initial.X -eq $x-4 -and $j.initial.Y -eq $y){$x-2}else{$x-4};$sy=$y
  Assert-OwnedSafety ($ready.Start.x -eq $sx -and $ready.Start.y -eq $sy -and $ready.Target.x -eq $x -and $ready.Target.y -eq $y -and $sx -ge $common.left -and $y -ge $common.top -and $y -le $common.bottom) 'actual exact deterministic app points in both chart interiors'
  foreach($point in @($ready.Start,$ready.Target)){
   Assert-OwnedSafety ((Viewport-Number $point.localX) -and (Viewport-Number $point.localY) -and $point.localX -gt 0 -and $point.localX -lt $b.width -and $point.localY -gt 0 -and $point.localY -lt $b.height -and
    $point.visualDepth -ge 0 -and $point.visualDepth -le 15 -and $point.sampleIndex -ge 0 -and $point.sampleIndex -lt $ready.count -and $point.sampleIndex -eq ([Math]::Round($point.localX/$b.width*($ready.capacity-1))-($ready.capacity-$ready.count))) 'actual chart interior and recomputed sample bin'
  }
  Assert-OwnedSafety ($clock.Elapsed.TotalMilliseconds -lt 3000) 'original bounded chart hover budget'
  Confirm-HoverClient 'pre-start'
  $j.phase='start-motion';$j.startMove=[BatchAWindowCapture]::MoveOwnedChartPoint($Hwnd,[uint32]$script:p.Id,[int]$j.initial.X,[int]$j.initial.Y,[int]$sx,[int]$sy)
  $j.phase='start-delivery';$start=Read-CaseJson ('rate-hover-start-'+$Stage) 3;$j.start=$start;$j.startReadTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-OwnedSafety ($start.stage -ceq $Stage -and $start.requestToken -ceq $TokenValue -and $start.capturedRequested -eq $script:stageRequested -and $start.frequency -eq $j.frequency -and
   ($start.first.kind -ceq 'moved' -or ($start.first.kind -ceq 'entered')) -and $start.first.valid -eq $true -and $start.first.mouse -eq $true -and $start.first.buttonDown -eq $false -and $start.first.pointerId -gt 0 -and
   $start.first.x -eq $sx -and $start.first.y -eq $sy -and $start.first.sampleIndex -eq $ready.Start.sampleIndex -and
   $j.startMove.Begin -le $start.first.tick -and $start.first.tick -le $start.startReadyTick -and $start.startReadyTick -le $j.startReadTick -and $clock.Elapsed.TotalMilliseconds -lt 3000) 'actual first routed mouse entry or move acknowledged before second point'
  Confirm-HoverClient 'pre-target'
  $j.phase='target-motion';$j.targetMove=[BatchAWindowCapture]::MoveOwnedChartPoint($Hwnd,[uint32]$script:p.Id,[int]$sx,[int]$sy,$x,$y)
  Confirm-HoverClient 'post-target'
  $j.phase='target-delivery';$j.finalRequestTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ('rate-hover-'+$Stage+'.request')) ('hover:'+$TokenValue)
  $hover=Read-CaseJson ('rate-hover-'+$Stage) 3;$j.finalReadTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-QA ($hover.stage -ceq $Stage -and $hover.requestToken -ceq $TokenValue -and $hover.capturedRequested -eq $script:stageRequested -and $hover.state.processId -eq $script:p.Id -and $hover.state.hwnd -eq [long]$Hwnd -and
   $hover.state.chart.visibleTip -ceq 'now   ↓ 9.0 MB/s   ↑ 7.0 MB/s' -and (Test-NativeRateOpacity $hover.state.chart.cursorOpacity .35) -and $hover.state.chart.tipOpacity -eq 1) 'actual native pointer event current tooltip'
  Assert-OwnedSafety ($hover.delivery.detached -eq $true -and $hover.delivery.overflow -eq $false -and $hover.delivery.frequency -eq $j.frequency -and $hover.delivery.armedTick -eq $ready.armedTick -and $hover.delivery.startReadyTick -eq $start.startReadyTick -and
   $hover.delivery.events.Count -ge 2 -and $hover.delivery.events.Count -le 16 -and $clock.Elapsed.TotalMilliseconds -le 3000) 'actual bounded owned routed chart delivery lease'
  $tail=$false;$prev=$ready.armedTick;$ordinal=0
  foreach($e in $hover.delivery.events){
   Assert-OwnedSafety ($e.valid -eq $true -and $e.mouse -eq $true -and $e.buttonDown -eq $false -and $e.pointerId -eq $start.first.pointerId -and $e.tick -ge $prev) 'actual ordered real mouse event'
   if($e.x -eq $x -and $e.y -eq $y){Assert-OwnedSafety ($e.kind -ceq 'moved' -and $e.tick -ge $j.targetMove.Begin -and $e.sampleIndex -eq $ready.Target.sampleIndex) 'actual final newest sample event after native move';$tail=$true}
   else{Assert-OwnedSafety (-not $tail -and ($e.kind -ceq 'moved' -or ($ordinal -eq 0 -and $e.kind -ceq 'entered')) -and $e.x -eq $sx -and $e.y -eq $sy -and $e.tick -ge $j.startMove.Begin -and $e.sampleIndex -eq $ready.Start.sampleIndex) 'actual only first acknowledged chart point'}
   $prev=$e.tick;$ordinal++
  }
  Assert-OwnedSafety $tail 'actual final routed mouse event'
  $j.finished=$true;$j.phase='complete'
  $pointer=[ordered]@{StartX=$sx;StartY=$sy;X=$x;Y=$y;Hit=$j.targetMove.Hit;Root=$j.targetMove.Root;Owner=$j.targetMove.Owner}
  return [ordered]@{chartRect=$rect;pointer=$pointer;actual=$hover;delivery=$j}
 }catch{$failed=$_;if($j.phase -cin @('start-motion','target-motion')){$j.motionFailure=[BatchAWindowCapture]::LastHoverAttempt};throw}finally{
  [BatchAWindowCapture]::LeavePhysicalPixels($prior)
  try{Write-NewUtf8 (Join-Path $EvidenceRoot 'rate-hover-delivery.json') ($j|ConvertTo-Json -Depth 16)}catch{if($null-eq$failed){throw};Write-Warning 'Actual chart delivery receipt unavailable; original failure preserved'}
 }
}
function Capture-Traffic([string]$Stage,$Expected){
 $script:activeStage=$Stage
 $script:activeViewportProgress=$null;$script:activeViewportProbe=$null;$script:stageAnchor=$null;$script:initialViewportJournaled=$false;$script:preScrollStability=@()
 $proof=Read-CaseJson ("capture-"+$Stage)
 $script:stageAppViewport=$proof.viewport;$script:stageGeneration=[long]$proof.generation;$script:stageRequested=[long]$proof.requested
 $labelExpected=if($Locale -eq 'en'){'Core total'}else{'内核累计'}
 $helpExpected=if($Locale -eq 'en'){"Latest cumulative bytes reported by this connection’s core (includes direct traffic). Not whole-PC usage. — means no reliable cumulative total."}else{'当前连接内核最近报告的累计流量（含直连）；不代表整台电脑用量。无法确认累计数据时显示“—”。'}
 Assert-QA ($proof.name -ceq $Stage -and $proof.lang -ceq $Locale -and $proof.value -ceq $Expected.value -and
    $proof.unit -ceq $Expected.unit -and [string]$proof.total -ceq [string]$Expected.total) "wrong app assertion $Stage"
 Assert-QA ($proof.layout -ceq $Layout -and $proof.theme -ceq $Theme -and $proof.compactThresholdDip -eq 720 -and $proof.clientWidthDip -gt 0 -and
   $proof.clientHeightDip -gt 0 -and (($proof.clientWidthDip -lt $proof.compactThresholdDip) -eq ($Layout -eq 'compact'))) 'actual layout/theme'
 Assert-QA ($proof.label -ceq $labelExpected -and $proof.tooltip -ceq $helpExpected) 'actual source-localized binding'
 Require-RenderedBounds $proof ($Expected.unit -ne '')
 Assert-AppRootGeometryStability $proof
 Assert-LabelGroupStageBinding $script:stageAppViewport $proof ($Expected.unit -ne '')
 if($Stage -ceq '08-saturation'){
  Assert-QA ($proof.observedDownload -eq [long]::MaxValue -and $proof.observedUpload -eq 1 -and
   $proof.exactBytesTooltip -ceq '≥9,223,372,036,854,775,808 B') 'actual saturated pair and lower-bound bytes tooltip'
 }elseif($null -eq $Expected.total){Assert-QA ($null -eq $proof.exactBytesTooltip -and $null -eq $proof.observedDownload -and $null -eq $proof.observedUpload) 'unknown pair tooltip'}
 else{
  $want=([long]$Expected.total).ToString('N0',[Globalization.CultureInfo]::InvariantCulture)+' B'
  Assert-QA ($proof.observedDownload -ge 0 -and $proof.observedUpload -ge 0 -and $null -ne $proof.observedDownload -and $null -ne $proof.observedUpload -and
   [decimal]$proof.observedDownload+[decimal]$proof.observedUpload -eq [decimal]$Expected.total -and $proof.exactBytesTooltip -ceq $want) 'actual exact pair tooltip'
 }
 $script:p.Refresh();$h=$script:p.MainWindowHandle
 Assert-OwnedSafety ($h -ne [IntPtr]::Zero) 'actual owned HWND absent'
 $script:w=$AE::FromHandle($h);Require-Owned $script:w
 $scroll=Find-Id TrafficQaScroll $script:w 2
 $null=Find-Id TrafficQaValue $script:w 2
 $scrollProof=Ensure-TrafficViewport $scroll $h $Expected $Stage
 App-OffsetBound $script:stageAppViewport $scrollProof.initial
 # Bounded stable live UIA observations; no new delivered traffic frame.
 $timer=[Diagnostics.Stopwatch]::StartNew();$sig=$null;$stable=0;$peers=$null
 do{
  $peers=Actual-TrafficPeers
  $next=$peers|ConvertTo-Json -Depth 12 -Compress
  $match=Peers-Match $peers $Expected $Stage $labelExpected
  if($match -and $next -ceq $sig){$stable++}else{$stable=0}
  $sig=$next
  if($stable -lt 1){Start-Sleep -Milliseconds 80}
 }while($stable -lt 1 -and $timer.Elapsed.TotalSeconds -lt 3)
 Assert-QA ($stable -ge 1) 'actual visible unique distinct label/value/unit and rate peers did not settle'
 $labelPeer=$peers.TrafficQaLabel[0];$valuePeer=$peers.TrafficQaValue[0]
 $unitPeer=if($peers.TrafficQaUnit.Count -eq 1){$peers.TrafficQaUnit[0]}else{$null}
 $ratePeers=@()
 if($Stage -cin @('01b-rate-only-unknown','05a-missing-after-known')){
  Assert-QA ($proof.lastDown -eq 9437184 -and $proof.lastUp -eq 7340032 -and $proof.downloadValue -ceq '9.0' -and
   $proof.downloadUnit -ceq 'MB/s' -and $proof.uploadValue -ceq '7.0' -and $proof.uploadUnit -ceq 'MB/s') 'actual series and positive displayed rates'
  $ratePeers=@(foreach($id in @('TrafficQaDownValue','TrafficQaDownUnit','TrafficQaUpValue','TrafficQaUpUnit')){$peers[$id][0]})
 }elseif($Stage.StartsWith('rate-',[StringComparison]::Ordinal)){
  Assert-QA ($proof.downloadValue -ceq $Expected.rate.dv -and $proof.downloadUnit -ceq $Expected.rate.du -and
    $proof.uploadValue -ceq $Expected.rate.uv -and $proof.uploadUnit -ceq $Expected.rate.uu) 'actual app native rate controls'
  $ratePeers=@(foreach($id in @('TrafficQaDownValue','TrafficQaDownUnit','TrafficQaUpValue','TrafficQaUpUnit')){
   $want=@{TrafficQaDownValue=$Expected.rate.dv;TrafficQaDownUnit=$Expected.rate.du;TrafficQaUpValue=$Expected.rate.uv;TrafficQaUpUnit=$Expected.rate.uu}[$id]
   if($want -cne ''){$peers[$id][0]}
  })
 }
 $visible=@((@($labelPeer,$valuePeer,$unitPeer)+$ratePeers)|Where-Object {$_ -and $_.name -ne ''})
 Assert-QA (@($visible.runtimeId|Sort-Object -Unique).Count -eq $visible.Count) 'semantic peers not distinct'
 $snapshot=Read-TrafficViewportSnapshot $scroll $h $peers $Expected $Stage
 Assert-QA ($snapshot.coverage.direction -ceq 'Fit' -and ($snapshot|ConvertTo-Json -Depth 14 -Compress) -ceq ($scrollProof.settled|ConvertTo-Json -Depth 14 -Compress)) 'actual peer viewport changed after settled owned scroll'
 # Ask the actual app for a fresh read-only measurement after real UIA scroll,
 # before the normal physical screenshot. Bind exact stage/generation id and
 # original requested counter, no extra sample or actual layout change.
 $tokenValue='viewport-measure:'+ $Stage + ':' + $script:stageGeneration.ToString([Globalization.CultureInfo]::InvariantCulture) + ':' + $script:stageRequested.ToString([Globalization.CultureInfo]::InvariantCulture)
 Write-NewUtf8 (Join-Path $CaseRoot ('capture-'+$Stage+'.viewport-request')) $tokenValue
 $finalAppViewport=Read-CaseJson ('viewport-final-'+$Stage) 3
 Assert-QA ($finalAppViewport.requested -ge $proof.geometryHistory[-1].observedRequested) 'final fresh request counter precedes rooted settle history'
 Assert-LabelGroupStageBinding $finalAppViewport $proof ($Expected.unit -ne '')
 $finalAnchor=Actual-AppViewportAnchor $snapshot.frame $snapshot.client $finalAppViewport $snapshot.required $Stage ([long]$h) $script:stageGeneration $script:stageRequested $true
 Assert-QA (($finalAnchor|ConvertTo-Json -Depth 10 -Compress) -ceq ($script:stageAnchor|ConvertTo-Json -Depth 10 -Compress) -and
  ((Static-AppViewport $finalAppViewport)|ConvertTo-Json -Depth 10 -Compress) -ceq ((Static-AppViewport $script:stageAppViewport)|ConvertTo-Json -Depth 10 -Compress)) 'actual app viewport anchor changed during owned scroll'
 App-OffsetBound $finalAppViewport $snapshot
 $displacement=($script:stageAppViewport.verticalOffset-$finalAppViewport.verticalOffset)*$script:stageAnchor.scale
 Assert-QA (Label-LayoutMovement $script:stageAppViewport $finalAppViewport $displacement $script:stageAnchor.scale) 'actual label rendered/slot/group geometry does not follow measured scroll offset' 
 for($i=0;$i -lt $snapshot.required.Count;$i++){
  Assert-QA ([Math]::Abs(($snapshot.required[$i].top-$scrollProof.initial.required[$i].top)-$displacement) -le 2) 'actual XAML offset and owned physical UIA peer translation disagree'
 }
 $rateState=$null;$rateFinal=$null;$hoverProof=$null
 if($Stage.StartsWith('rate-',[StringComparison]::Ordinal)){
  $rateState=Read-CaseJson ('rate-state-'+$Stage) 3;$rateFinal=Read-CaseJson ('rate-final-'+$Stage) 3
  Verify-RateState $rateState $Expected $Stage $tokenValue ([long]$h)
  Verify-RateState $rateFinal $Expected $Stage $tokenValue ([long]$h)
  if($Stage -ceq 'rate-positive'){$hoverProof=Invoke-RateChartHover $rateFinal $finalAnchor $h $Stage $tokenValue}
 }
 $shot=Save-OwnedFullFrame $Stage $h
 $r=$shot.frame
 $after=Actual-TrafficPeers
 Assert-QA ((Peers-Match $after $Expected $Stage $labelExpected) -and ($after|ConvertTo-Json -Depth 12 -Compress) -ceq $sig) 'actual UIA peers changed across physical screenshot'
 $afterViewport=Read-TrafficViewportSnapshot $scroll $h $after $Expected $Stage
 Assert-QA (($afterViewport|ConvertTo-Json -Depth 14 -Compress) -ceq ($snapshot|ConvertTo-Json -Depth 14 -Compress) -and ($snapshot.frame|ConvertTo-Json -Compress) -ceq ($r|ConvertTo-Json -Compress)) 'actual owned ContentScroll, peer bounds or frame changed across screenshot'
 foreach($peer in $visible){
  Assert-QA ($peer.width -gt 0 -and $peer.height -gt 0 -and $peer.left -ge $r.left -and $peer.top -ge $r.top -and
   $peer.left+$peer.width -le $r.right -and $peer.top+$peer.height -le $r.bottom) 'actual semantic peer outside full frame'
 }
 if($Expected.unit -ne ''){Assert-QA ($valuePeer.left+$valuePeer.width -le $unitPeer.left+1) 'actual visual number overlaps unit'}
 $uiReceipt=[ordered]@{stage=$Stage;locale=$Locale;layout=$Layout;theme=$Theme;mode=$Mode;app=$proof;label=$labelPeer;value=$valuePeer;unit=$unitPeer;
  ownedHwnd=$shot.ownedHwnd;windowWidth=$shot.width;windowHeight=$shot.height;frame=$shot.frame;ratePeers=$ratePeers;stablePeerReads=$stable+1;
  scrollViewport=$scrollProof;preScrollStability=$script:preScrollStability;appViewportAnchor=$script:stageAnchor;appViewportFinal=$finalAppViewport;screenshotSha256=$shot.sha256}
 if($Stage.StartsWith('rate-',[StringComparison]::Ordinal)){$uiReceipt['rateState']=$rateState;$uiReceipt['rateFinal']=$rateFinal;$uiReceipt['hoverProof']=$hoverProof;$uiReceipt['rateRawPeers']=[ordered]@{TrafficQaDownValue=@($peers.TrafficQaDownValue);TrafficQaDownUnit=@($peers.TrafficQaDownUnit);TrafficQaUpValue=@($peers.TrafficQaUpValue);TrafficQaUpUnit=@($peers.TrafficQaUpUnit)}}
 $uiReceipt|ConvertTo-Json -Depth 20|ForEach-Object {Write-NewUtf8 (Join-Path $EvidenceRoot ($Stage+'.uia.json')) $_}
 Write-NewUtf8 (Join-Path $CaseRoot ("capture-"+$Stage+'.ack')) 'capture-complete'
}
function Preserve-TrafficRed {
 # Only task-owned app, no screenshot unless complete foreground DWM frame.
 if($null -eq $script:p -or $script:p.HasExited -or $script:unsafeCase){return}
 $stage=$script:activeStage
 try{
  $peers=Actual-TrafficPeers
  $label='red-'+$stage
  $h=$script:p.MainWindowHandle
  $red=[ordered]@{stage=$stage;failure=$primaryFailure;peers=$peers;scrollViewport=$script:activeViewportProgress;preScrollStability=$script:preScrollStability;lastViewportProbe=$script:activeViewportProbe;shot=$null;captureError=$null}
  try{$red.shot=Save-OwnedFullFrame $label $h}catch{$red.captureError=Failure-Info 'red-viewport' $_}
  Write-NewUtf8 (Join-Path $EvidenceRoot ($label+'.uia.json')) ($red|ConvertTo-Json -Depth 16)
 }catch{Write-Warning 'Owned red GUI diagnostic unavailable; acceptance remains red'}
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
 $stages=[ordered]@{
 '01-unknown'=@{total=$null;value='—';unit=''}
 '01b-rate-only-unknown'=@{total=$null;value='—';unit=''}
 '02-zero'=@{total=0;value='0';unit='KB'}
 }
 if($Mode -eq 'saturation'){$stages=[ordered]@{'08-saturation'=@{total=[long]::MaxValue;value='8.00';unit='EB'}}}
 if($Mode -eq 'localization'){$stages['02b-localization-known']=@{total=3145728;value='3.0';unit='MB'}}
 if($Mode -eq 'full'){
  $stages['03-measured']=@{total=3145728;value='3.0';unit='MB'}
  $stages['04-visible-resume']=@{total=4194304;value='4.0';unit='MB'}
  $stages['05a-missing-after-known']=@{total=$null;value='—';unit=''}
  $stages['05-invalid-frame']=@{total=$null;value='—';unit=''}
  $stages['06a-rising-sum-regression']=@{total=$null;value='—';unit=''}
  $stages['06-regression-latches']=@{total=$null;value='—';unit=''}
  $stages['07-generation-resume']=@{total=9437184;value='9.0';unit='MB'}
  $stages['08-saturation']=@{total=[long]::MaxValue;value='8.00';unit='EB'}
 }
 if($Mode -ceq 'rate-freshness'){
  $positive=@{down=9437184;up=7340032;dv='9.0';du='MB/s';uv='7.0';uu='MB/s'}
  $unknown=@{down=$null;up=$null;dv='—';du='';uv='—';uu=''}
  $zero=@{down=0;up=0;dv='0.0';du='KB/s';uv='0.0';uu='KB/s'}
  $fresh=@{down=5242880;up=4194304;dv='5.0';du='MB/s';uv='4.0';uu='MB/s'}
  $resumeFresh=@{down=6291456;up=4194304;dv='6.0';du='MB/s';uv='4.0';uu='MB/s'}
  $stages=[ordered]@{
   'rate-positive'=@{total=4194304;value='4.0';unit='MB';rate=$positive}
   'rate-failed'=@{total=$null;value='—';unit='';rate=$unknown}
   'rate-zero'=@{total=6291456;value='6.0';unit='MB';rate=$zero}
   'rate-only'=@{total=$null;value='—';unit='';rate=$positive}
   'rate-hidden-failure'=@{total=$null;value='—';unit='';rate=$unknown}
   'rate-minimized-resume'=@{total=8388608;value='8.0';unit='MB';rate=$unknown}
   'rate-resumed-fresh'=@{total=8388608;value='8.0';unit='MB';rate=$resumeFresh}
   'rate-stale-endpoint'=@{total=$null;value='—';unit='';rate=$unknown}
   'rate-new-endpoint'=@{total=0;value='0';unit='KB';rate=$fresh}
  }
 }
 foreach($stage in $stages.Keys){Capture-Traffic $stage $stages[$stage]}
 $completed=Read-CaseJson 'case-complete'
 Assert-QA ($completed.result -ceq 'PASS' -and $completed.mode -ceq $Mode -and $completed.synthetic -eq $true -and
   $completed.captures -eq $stages.Count -and $completed.disconnectCleared -eq $true -and $completed.samplersDrained -eq $true -and
   $completed.forbiddenRealCalls -eq 0 -and $completed.traceFailures -eq 0 -and $completed.dispatched -eq ($completed.accepted+$completed.rejected)) 'actual app completion'
 if($Mode -eq 'full'){
  Assert-QA ($completed.intervalMs -ge 9500 -and $completed.staleEndpointRejected -eq $true -and
     $completed.staleGenerationRejected -eq $true -and $completed.rejected -eq 2) 'actual sampling lifecycle controls'
 }elseif($Mode -ceq 'rate-freshness'){
  Assert-QA ($completed.staleEndpointRejected -is [bool] -and $completed.staleEndpointRejected -and $completed.staleGenerationRejected -is [bool] -and
    $completed.staleGenerationRejected -and $completed.rejected -eq 2) 'actual rate stale callback guards'
  $null=Read-CaseJson 'rate-phases'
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
 Preserve-TrafficRed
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
  if($Mode -ceq 'rate-freshness'){
   $rateNames=@('rate-positive','rate-failed','rate-zero','rate-only','rate-hidden-failure','rate-minimized-resume','rate-resumed-fresh','rate-stale-endpoint','rate-new-endpoint')
   $names+=@($rateNames|ForEach-Object {'capture-'+$_})
   $names+=@($rateNames|ForEach-Object {'rate-state-'+$_;'rate-final-'+$_})
   $names+=@('rate-hover-rate-positive','rate-hover-ready-rate-positive','rate-hover-start-rate-positive','rate-hover-diagnostic-rate-positive','rate-inactive-diagnostic','rate-phases')
  }
  $names+=@($names|Where-Object {$_ -clike 'capture-*'}|ForEach-Object {$_ -creplace '^capture-','viewport-final-'})
  foreach($name in $names){
   $source=Join-Path $CaseRoot ($name+'.json')
   if(Test-Path -LiteralPath $source -PathType Leaf){Copy-BoundedRaw $source (Join-Path $EvidenceRoot ('app-'+$name+'.json')) 65536}
  }
  if($appFinal.drained -and $jobProof.drainVerified -and $jobProof.handleClosed){
   if($Mode -ceq 'rate-freshness'){
    $signals=@('viewport-ready.ack')
    foreach($name in $rateNames){$signals+=@(('capture-'+$name+'.viewport-request'),('capture-'+$name+'.ack'))}
    $signals+=@('rate-hover-ready-rate-positive.request','rate-hover-rate-positive.request')
    Capture-PublishedSignals $signals
   }else{
   Capture-PublishedSignals @('viewport-ready.ack','capture-01-unknown.viewport-request','capture-01-unknown.ack','capture-01b-rate-only-unknown.viewport-request','capture-01b-rate-only-unknown.ack','capture-02-zero.viewport-request','capture-02-zero.ack','capture-02b-localization-known.viewport-request','capture-02b-localization-known.ack','capture-03-measured.viewport-request','capture-03-measured.ack','capture-04-visible-resume.viewport-request','capture-04-visible-resume.ack','capture-05a-missing-after-known.viewport-request','capture-05a-missing-after-known.ack','capture-05-invalid-frame.viewport-request','capture-05-invalid-frame.ack','capture-06a-rising-sum-regression.viewport-request','capture-06a-rising-sum-regression.ack','capture-06-regression-latches.viewport-request','capture-06-regression-latches.ack','capture-07-generation-resume.viewport-request','capture-07-generation-resume.ack','capture-08-saturation.viewport-request','capture-08-saturation.ack')
   }
  }elseif($caseBodyCompleted){throw 'Completed IPC signal capture requires contained drain'}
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
