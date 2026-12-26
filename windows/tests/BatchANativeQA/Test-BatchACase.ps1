param(
    [Parameter(Mandatory)][string] $AppPath,
    [Parameter(Mandatory)][string] $CaseRoot,
    [Parameter(Mandatory)][string] $EvidenceRoot,
    [Parameter(Mandatory)][ValidateSet('baseline-lazy','candidate-lazy','fault-invalid','fault-com','cancel','epoch','apps-zero','apps-positive-zero','apps-25-75')][string] $Mode,
    [Parameter(Mandatory)][ValidateSet('en','zh')][string] $Locale
)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -ne 'workflow_dispatch'){throw 'Disposable QA-only workflow required'}
if(Test-Path -LiteralPath $CaseRoot){throw 'QA case root must be new'}
New-Item -ItemType Directory -Path $CaseRoot,$EvidenceRoot -ErrorAction Stop | Out-Null
$CaseRoot=(Resolve-Path -LiteralPath $CaseRoot).Path
$EvidenceRoot=(Resolve-Path -LiteralPath $EvidenceRoot).Path
$AppPath=(Resolve-Path -LiteralPath $AppPath).Path
$runner=(Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
if(-not $CaseRoot.StartsWith($runner+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase) -or
   -not $AppPath.StartsWith($runner+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'QA executable/data must be disposable runner temp'}
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'controller-fixtures.json') -Destination $CaseRoot
$data=New-Item -ItemType Directory -Path (Join-Path $CaseRoot 'data')
Set-Content -LiteralPath (Join-Path $data.FullName 'close-behavior.txt') -Value 'exit'
$trace=Join-Path $CaseRoot 'native-trace.jsonl'
$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_STATE','WEAVE_PREVIEW_WIDE','WEAVE_PREVIEW_COMPACT','WEAVE_PREVIEW_WIDTH','WEAVE_PREVIEW_SWITCH_LANGUAGE','WEAVE_CHART_SAMPLE','WEAVE_PREVIEW_DIAGNOSTICS','WEAVE_PREVIEW_KNOT','WEAVE_PREVIEW_LIBRARY','WEAVE_PREVIEW_MODE','WEAVE_PREVIEW_THEME','WEAVE_MIHOMO_PATH','WEAVE_TEST_TUN','WEAVE_BATCH_A_QA_ROOT','WEAVE_BATCH_A_QA_MODE')
$saved=@{}
foreach($n in $envNames){$saved[$n]=[Environment]::GetEnvironmentVariable($n);[Environment]::SetEnvironmentVariable($n,$null)}
$env:WEAVE_DATA_ROOT=$data.FullName
$env:WEAVE_UI_CAPTURE=Join-Path $CaseRoot 'startup.png'
$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $CaseRoot 'startup.txt'
$env:WEAVE_PREVIEW_LANGUAGE=if($Locale -eq 'en'){'en'}else{'zh-CN'}
$env:WEAVE_PREVIEW_PAGE='3'
if($Locale -eq 'zh'){$env:WEAVE_PREVIEW_COMPACT='1'}else{$env:WEAVE_PREVIEW_WIDE='1'}
$env:WEAVE_BATCH_A_QA_ROOT=$CaseRoot
$env:WEAVE_BATCH_A_QA_MODE=$Mode
$script:p=$null;$script:w=$null;$script:unsafeCase=$false;$appStartAttempted=$false;$normalAppClose=$false
$jobHandle=[IntPtr]::Zero
$caseBodyCompleted=$false;$primaryFailure=$null;$finalizationErrors=@()
$jobProof=[ordered]@{attempted=$false;handleCreated=$false;driverAssigned=$false;driverMemberVerified=$false;prelaunchUnavailable=$false;prelaunchCleanupVerified=$false;prelaunchReason=$null;prelaunchFailureCode=$null;prelaunchHadHandle=$false;prelaunchMemberKnownFalse=$false;prelaunchHandleClosed=$false;launchMethod=$null;initialVerified=$false;initial=$null;appMember=$false;launchVerified=$false;launch=$null;final=$null;drainVerified=$false;handleClosed=$false;error='not-attempted';driverPid=$PID}
$redRecovery=[ordered]@{attempted=$false;panelClosedSeq=$null;mainCloseRequested=$false;exitCode=$null;wrapperNoDrainFault=$false;verified=$false;reason='not-attempted'}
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
function Get-Trace {
 if(-not(Test-Path -LiteralPath $trace)){return}
 $lines=@(Get-Content -LiteralPath $trace -ErrorAction Stop)
 for($i=0;$i -lt $lines.Count;$i++){
  if([string]::IsNullOrWhiteSpace($lines[$i])){continue}
  try{$lines[$i]|ConvertFrom-Json -ErrorAction Stop}
  catch{if($i -ne $lines.Count-1){throw}}
 }
}
function Last-Seq { $a=@(Get-Trace);if($a.Count){return [int]$a[-1].seq};return 0 }
function Wait-Event([scriptblock]$Pred,[int]$After=0,[int]$Seconds=9) {
 $until=[DateTime]::UtcNow.AddSeconds($Seconds)
 do{
  if($script:p.HasExited){throw "QA process exited before trace event ($($script:p.ExitCode))"}
  foreach($e in @(Get-Trace)){if($e.seq -gt $After -and (& $Pred $e)){return $e}}
  Start-Sleep -Milliseconds 40
 }while([DateTime]::UtcNow -lt $until)
 throw 'Timed out waiting for actual QA trace'
}
function Save-Stage([string]$Name,$Event){$Event|ConvertTo-Json -Depth 40|Set-Content -LiteralPath (Join-Path $EvidenceRoot ($Name+'.json')) -Encoding utf8}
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
function Invoke-Button($x){Require-Owned $x;Assert-QA ($x.Current.IsEnabled -and -not $x.Current.IsOffscreen) 'disabled/hidden action';([System.Windows.Automation.InvokePattern]$x.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)).Invoke()}
function Select-Item($x){
 Require-Owned $x
 $patt=$null
 if($x.Current.IsOffscreen -and $x.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$patt)){
  ([System.Windows.Automation.ScrollItemPattern]$patt).ScrollIntoView()
  $until=[DateTime]::UtcNow.AddSeconds(2)
  while($x.Current.IsOffscreen -and [DateTime]::UtcNow -lt $until){Start-Sleep -Milliseconds 50}
 }
 Require-Owned $x
 Assert-QA ($x.Current.IsEnabled -and -not $x.Current.IsOffscreen) 'selection target still hidden or disabled'
 ([System.Windows.Automation.SelectionItemPattern]$x.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)).Select()
}
function Open-VisibleConnections {
 $id='OpenConnections';$button=Find-Id $id
 Require-Owned $button
 if($button.Current.IsOffscreen){
  $scrollItem=$null
  if($button.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$scrollItem)){
   ([System.Windows.Automation.ScrollItemPattern]$scrollItem).ScrollIntoView()
   Start-Sleep -Milliseconds 100
  }
  if($button.Current.IsOffscreen){
   # Exact target is below the settings heading in compact view. Use only an
   # owned realized UIA scroll ancestor, never coordinate input or forced invoke.
   $walker=[System.Windows.Automation.TreeWalker]::ControlViewWalker
   $ancestor=$walker.GetParent($button);$scroll=$null
   for($i=0;$i -lt 12 -and $null -ne $ancestor;$i++){
    if($ancestor.Current.ProcessId -ne $script:p.Id){break}
    $candidate=$null
    if($ancestor.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$candidate) -and
       ([System.Windows.Automation.ScrollPattern]$candidate).Current.VerticallyScrollable){$scroll=$candidate;break}
    $ancestor=$walker.GetParent($ancestor)
   }
   Assert-QA ($null -ne $scroll) 'offscreen OpenConnections has no owned scroll ancestor'
   for($i=0;$i -lt 12 -and $button.Current.IsOffscreen;$i++){
    if(([System.Windows.Automation.ScrollPattern]$scroll).Current.VerticalScrollPercent -ge 100){break}
    ([System.Windows.Automation.ScrollPattern]$scroll).Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,[System.Windows.Automation.ScrollAmount]::SmallIncrement)
    Start-Sleep -Milliseconds 100
    $button=Find-Id $id $script:w 1
    Require-Owned $button
   }
  }
 }
 Invoke-Button $button
}
function Set-Filter([string]$Value){
 $f=Find-Id BatchAFilter (Find-Id BatchADialog)
 $pattern=[System.Windows.Automation.ValuePattern]$f.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern)
 $pattern.SetValue($Value)
 Assert-QA ($pattern.Current.Value -eq $Value) 'actual native filter text differs'
}
function Select-Row5 { Select-Item (Find-Id 'BatchA-row-00000000-0000-0000-0000-000000000005' (Find-Id BatchAList (Find-Id BatchADialog))) }
function Close-Panel {
 $dialog=Find-Id BatchADialog
 $label=if($Locale -eq 'en'){'Close'}else{'关闭面板'}
 $button=Find-Id CloseButton $dialog
 Require-Owned $button
 Assert-QA ($button.Current.ControlType -eq [System.Windows.Automation.ControlType]::Button -and $button.Current.Name -ceq $label) 'actual CloseButton label/type mismatch'
 Invoke-Button $button
}
function Read-UIA($Scope){
 Require-Owned $Scope
 foreach($x in $Scope.FindAll($Depth,$allCondition)){
  if($x.Current.ProcessId -ne $script:p.Id){continue}
  $v=$null;$num=$null
  if($x.TryGetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern,[ref]$v)){$num=([System.Windows.Automation.RangeValuePattern]$v).Current.Value}
  [ordered]@{id=$x.Current.AutomationId;name=$x.Current.Name;type=$x.Current.ControlType.ProgrammaticName;enabled=$x.Current.IsEnabled;offscreen=$x.Current.IsOffscreen;value=$num;runtimeId=($x.GetRuntimeId() -join ':')}
 }
}
function Capture([string]$Label){
 $dialog=Find-Id BatchADialog
 @(Read-UIA $dialog)|ConvertTo-Json -Depth 6|Set-Content (Join-Path $EvidenceRoot ($Label+'.uia.json')) -Encoding utf8
 Require-Owned $script:w
 $rect=[BatchAWindowCapture+RECT]::new()
 Assert-QA ([BatchAWindowCapture]::GetWindowRect($script:p.MainWindowHandle,[ref]$rect)) 'window rect'
 $width=$rect.Right-$rect.Left;$height=$rect.Bottom-$rect.Top
 Assert-QA ($width -gt 300 -and $height -gt 300 -and $width -le 4000 -and $height -le 3000) 'owned frame dimensions'
 $ownedHwnd=$script:p.MainWindowHandle
 [BatchAWindowCapture]::SetForegroundWindow($ownedHwnd)|Out-Null
 Start-Sleep -Milliseconds 120
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $ownedHwnd) 'owned QA window not foreground; no desktop pixels captured'
 $bmp=[System.Drawing.Bitmap]::new($width,$height);$graphics=[System.Drawing.Graphics]::FromImage($bmp)
 try{
  $graphics.CopyFromScreen($rect.Left,$rect.Top,0,0,$bmp.Size)
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $ownedHwnd) 'foreground owner changed; screenshot not saved'
  $bmp.Save((Join-Path $EvidenceRoot ($Label+'.png')),[System.Drawing.Imaging.ImageFormat]::Png)
 }finally{$graphics.Dispose();$bmp.Dispose()}
}
function Stage-Filter([string]$Label,[string]$Value,[int]$Count){
 $after=Last-Seq;Set-Filter $Value
 $e=Wait-Event {param($t) $t.kind -eq 'filter' -and $t.value.term -eq $Value -and @($t.value.visibleIds).Count -eq $Count} $after
 Save-Stage $Label $e
 return $e
}
function Find-ProtocolPeer([string]$Name,$Scope,[int]$Seconds=6){
 Require-Owned $Scope
 Assert-OwnedSafety ($Scope.Current.AutomationId -eq 'ConnectionInspectorProtocol') 'unexpected protocol selector scope'
 # Actual V4 native tree exposed both ListItem and child PART_TextVisual
 # with name TCP. The selectable peer must be the owned ListItem, not text.
 $condition=[System.Windows.Automation.AndCondition]::new(
  [System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$Name),
  [System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ListItem))
 $until=[DateTime]::UtcNow.AddSeconds($Seconds)
 do{
  $owned=@(foreach($x in $Scope.FindAll($Depth,$condition)){
   if($x.Current.ProcessId -eq $script:p.Id -and $x.Current.IsEnabled -and -not $x.Current.IsOffscreen){$x}
  })
  if($owned.Count -gt 1){throw "Ambiguous visible owned protocol ListItem $Name"}
  if($owned.Count -eq 1){
   $peer=$owned[0];Require-Owned $peer
   $selectionPattern=$null
   Assert-QA ($peer.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$selectionPattern)) 'protocol peer lacks actual SelectionItem pattern'
   return $peer
  }
  if($script:p.HasExited){throw 'QA application exited while locating protocol peer'}
  Start-Sleep -Milliseconds 50
 }while([DateTime]::UtcNow -lt $until)
 throw "Missing visible owned protocol ListItem $Name"
}
function Select-Protocol([string]$Name,[int]$Count,[string]$Label){
 $after=Last-Seq;$selector=Find-Id ConnectionInspectorProtocol (Find-Id BatchADialog)
 $peer=Find-ProtocolPeer $Name $selector
 Select-Item $peer
 $e=Wait-Event {param($t) $t.kind -eq 'filter' -and @($t.value.visibleIds).Count -eq $Count} $after
 Save-Stage $Label $e
 # Re-resolve after the genuine filter event; verify actual selected native peer,
 # not merely a name match before click or an inferred selection from row counts.
 $selectedDeadline=[DateTime]::UtcNow.AddSeconds(3)
 do{
  $selector=Find-Id ConnectionInspectorProtocol (Find-Id BatchADialog)
  $peer=Find-ProtocolPeer $Name $selector
  $selection=[System.Windows.Automation.SelectionItemPattern]$peer.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)
  if($selection.Current.IsSelected){break}
  Start-Sleep -Milliseconds 50
 }while([DateTime]::UtcNow -lt $selectedDeadline)
 Assert-QA ($selection.Current.IsSelected) 'actual protocol ListItem not selected after filter event'
 [ordered]@{selectorId=$selector.Current.AutomationId;name=$peer.Current.Name;type=$peer.Current.ControlType.ProgrammaticName;owned=($peer.Current.ProcessId -eq $script:p.Id);enabled=$peer.Current.IsEnabled;offscreen=$peer.Current.IsOffscreen;selectionPattern=$true;selected=$selection.Current.IsSelected;eventSeq=$e.seq}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $EvidenceRoot ($Label+'.protocol-peer.json')) -Encoding utf8
}
function Same-UIA($Left,$Right){
 if($null -eq $Left -or $null -eq $Right){return $false}
 return [System.Windows.Automation.Automation]::Compare($Left,$Right)
}
function Anchored-Container($Container,$Combo){
 if($null -eq $Container){return $false}
 $walker=[System.Windows.Automation.TreeWalker]::ControlViewWalker;$a=$Container
 for($i=0;$i -lt 16 -and $null -ne $a;$i++){
  if($a.Current.ProcessId -ne $script:p.Id){return $false}
  if(Same-UIA $a $Combo){return $true}
  $a=$walker.GetParent($a)
 }
 return $false
}
function Describe-SortPeer($Peer,$Combo,[string]$Source){
 Require-Owned $Peer
 $pattern=$null;$selectionContainer=$null;$anchored=$false;$selected=$false
 $has=$Peer.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$pattern)
 if($has){
  $sel=[System.Windows.Automation.SelectionItemPattern]$pattern
  $selectionContainer=$sel.Current.SelectionContainer;$selected=$sel.Current.IsSelected
  $anchored=Anchored-Container $selectionContainer $Combo
 }
 $ancestry=@();$walker=[System.Windows.Automation.TreeWalker]::ControlViewWalker;$a=$Peer
 for($i=0;$i -lt 12 -and $null -ne $a;$i++){
  if($a.Current.ProcessId -ne $script:p.Id){break}
  $ancestry+=@([ordered]@{id=$a.Current.AutomationId;type=$a.Current.ControlType.ProgrammaticName;runtimeId=($a.GetRuntimeId() -join ':')})
  if(Same-UIA $a $Combo){break}
  $a=$walker.GetParent($a)
 }
 $containerProof=$null;$containerPath=@()
 if($null -ne $selectionContainer -and $selectionContainer.Current.ProcessId -eq $script:p.Id){
  $containerProof=[ordered]@{id=$selectionContainer.Current.AutomationId;type=$selectionContainer.Current.ControlType.ProgrammaticName;runtimeId=($selectionContainer.GetRuntimeId() -join ':')}
  $c=$selectionContainer
  for($i=0;$i -lt 16 -and $null -ne $c;$i++){
   if($c.Current.ProcessId -ne $script:p.Id){break}
   $containerPath+=@([ordered]@{id=$c.Current.AutomationId;type=$c.Current.ControlType.ProgrammaticName;runtimeId=($c.GetRuntimeId() -join ':')})
   if(Same-UIA $c $Combo){break}
   $c=$walker.GetParent($c)
  }
 }
 $proof=[ordered]@{source=$Source;name=$Peer.Current.Name;type=$Peer.Current.ControlType.ProgrammaticName;runtimeId=($Peer.GetRuntimeId() -join ':');owned=$true;enabled=$Peer.Current.IsEnabled;offscreen=$Peer.Current.IsOffscreen;selectionPattern=$has;selected=$selected;containerAnchored=$anchored;container=$containerProof;containerPath=$containerPath;ancestry=$ancestry}
 return [pscustomobject]@{Peer=$Peer;Proof=$proof}
}
function Eligible-SortPeer($Entry,[string]$Name,[bool]$RequireVisible=$true){
 $proof=$Entry.Proof
 return ($proof.name -ceq $Name -and $proof.type -eq 'ControlType.ListItem' -and $proof.owned -and $proof.enabled -and
         (-not $RequireVisible -or -not $proof.offscreen) -and $proof.selectionPattern -and $proof.containerAnchored -and $null -ne $proof.container -and
         -not [string]::IsNullOrWhiteSpace($proof.runtimeId) -and -not [string]::IsNullOrWhiteSpace($proof.container.runtimeId))
}
function Select-Sort([string]$Name,[string]$Label){
 $after=Last-Seq;$combo=Find-Id ConnectionInspectorSort (Find-Id BatchADialog)
 Require-Owned $combo
 Assert-QA ($combo.Current.ControlType -eq [System.Windows.Automation.ControlType]::ComboBox -and $combo.Current.IsEnabled -and -not $combo.Current.IsOffscreen) 'sort ComboBox unavailable'
 $comboId=($combo.GetRuntimeId() -join ':');$initialCombo=$combo
 $diag=[ordered]@{name=$Name;comboId='ConnectionInspectorSort';comboRuntimeId=$comboId;rawMatches=@();rawCount=0;eligibleCount=0;canonical='not-used';canonicalUnique=$false;result='unresolved';selected=$null}
 $diagPath=Join-Path $EvidenceRoot ($Label+'.sort-candidates.json')
 try{
  $pat=[System.Windows.Automation.ExpandCollapsePattern]$combo.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
  if($pat.Current.ExpandCollapseState -ne [System.Windows.Automation.ExpandCollapseState]::Expanded){$pat.Expand()}
  $condition=[System.Windows.Automation.AndCondition]::new(
   [System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$Name),
   [System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ListItem))
  $until=[DateTime]::UtcNow.AddSeconds(6);$chosen=$null;$method=$null
  do{
   Assert-QA (-not $script:p.HasExited) 'sort application exited'
   # A popup may be reached through multiple UIA routes; only actual
   # SelectionItem containers anchored to the exact ComboBox are eligible.
   $raw=@();$diag.rawMatches=@();$diag.rawCount=0
   if($pat.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded){
    foreach($scopeEntry in @([pscustomobject]@{element=$combo;label='combo-descendant'},[pscustomobject]@{element=$script:w;label='owned-window'})){
     foreach($x in $scopeEntry.element.FindAll($Depth,$condition)){
      if($x.Current.ProcessId -ne $script:p.Id){continue}
      $diag.rawCount++
      Assert-QA ($diag.rawCount -le 32) 'sort peer discovery exceeds bounded diagnostic count'
      $desc=Describe-SortPeer $x $combo $scopeEntry.label
      $raw+=@($desc);$diag.rawMatches+=@($desc.Proof)
     }
    }
   }
   $diag.rawCount=$raw.Count
   Assert-QA ($raw.Count -le 32) 'sort peer discovery exceeds bounded diagnostic count'
   $eligible=@()
   foreach($entry in $raw){
    if(-not(Eligible-SortPeer $entry $Name)){continue}
    $duplicate=$false
    foreach($seen in $eligible){if(Same-UIA $entry.Peer $seen.Peer){$duplicate=$true;break}}
    if(-not $duplicate){$eligible+=@($entry)}
   }
   $diag.eligibleCount=$eligible.Count
   if($eligible.Count -eq 1){$chosen=$eligible[0];$method='unique-anchored-peer';break}
   if($eligible.Count -ne 1 -and $pat.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded){
    # Missing or distinct visual peers can only be resolved by the exact combo's
    # canonical logical item provider, not a global first match.
    $ic=$null
    if($combo.TryGetCurrentPattern([System.Windows.Automation.ItemContainerPattern]::Pattern,[ref]$ic)){
     try{
      $items=[System.Windows.Automation.ItemContainerPattern]$ic
      $one=$items.FindItemByProperty($null,$AE::NameProperty,$Name)
      if($null -ne $one){
       $two=$items.FindItemByProperty($one,$AE::NameProperty,$Name)
       if($null -eq $two -and $one.Current.ProcessId -eq $script:p.Id){
        $candidate=Describe-SortPeer $one $combo 'canonical-item-provider'
        $diag.canonical=$candidate.Proof;$diag.canonicalUnique=$true
        if(Eligible-SortPeer $candidate $Name){$chosen=$candidate;$method='unique-canonical-item';break}
       }else{$diag.canonical='nonunique-or-not-owned'}
      }else{$diag.canonical='not-found'}
     }catch{if($script:unsafeCase){throw};$diag.canonical='canonical-provider-error'}
    }else{$diag.canonical='pattern-unavailable'}
   }
   Start-Sleep -Milliseconds 50
  }while([DateTime]::UtcNow -lt $until)
  Assert-QA ($null -ne $chosen) "Sort option not uniquely anchored: $Name"
  $diag.selected=$chosen.Proof;$diag.result='preselection-proven'
  $diag|ConvertTo-Json -Depth 15|Set-Content -LiteralPath $diagPath -Encoding utf8
  Select-Item $chosen.Peer
  if($pat.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded){$pat.Collapse()}
  $e=Wait-Event {param($t) $t.kind -eq 'sort'} $after;Save-Stage $Label $e
  $end=[DateTime]::UtcNow.AddSeconds(3);$post=$null
  do{
   $combo=Find-Id ConnectionInspectorSort (Find-Id BatchADialog) 1
   Require-Owned $combo
   Assert-OwnedSafety (Same-UIA $combo $initialCombo) 'sort control changed during native selection'
   $selection=$null
   if($combo.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$selection)){
    $selectedItems=@(([System.Windows.Automation.SelectionPattern]$selection).Current.GetSelection())
    if($selectedItems.Count -eq 1 -and $selectedItems[0].Current.ProcessId -eq $script:p.Id){
     $actual=Describe-SortPeer $selectedItems[0] $combo 'combo-actual-selected'
     if((Eligible-SortPeer $actual $Name $false) -and $actual.Proof.selected){$post=$actual.Proof;break}
    }
   }
   Start-Sleep -Milliseconds 50
  }while([DateTime]::UtcNow -lt $end)
  Assert-QA ($null -ne $post) 'actual ComboBox native selection not proven after sort'
  [ordered]@{comboId=$combo.Current.AutomationId;preComboRuntimeId=$comboId;postComboRuntimeId=($combo.GetRuntimeId() -join ':');method=$method;before=$chosen.Proof;after=$post;eventSeq=$e.seq}|ConvertTo-Json -Depth 15|Set-Content -LiteralPath (Join-Path $EvidenceRoot ($Label+'.sort-peer.json')) -Encoding utf8
  $diag.result='postselection-proven'
 }finally{
  $diag|ConvertTo-Json -Depth 15|Set-Content -LiteralPath $diagPath -Encoding utf8
 }
}
function Exact-AppPeers($Bars,$VisibleRows,$ExpectedBars,[int]$GroupCount){
 if($Bars.Count -ne $ExpectedBars.Count -or $VisibleRows.Count -ne $GroupCount){return $false}
 if(@($VisibleRows|Where-Object {[string]::IsNullOrWhiteSpace($_.runtimeId) -or $_.offscreen}).Count -ne 0){return $false}
 if(@($VisibleRows|ForEach-Object {$_.runtimeId}|Select-Object -Unique).Count -ne $VisibleRows.Count){return $false}
 if(@($Bars|Where-Object {[string]::IsNullOrWhiteSpace($_.runtimeId) -or $_.offscreen -or $null -eq $_.value}).Count -ne 0){return $false}
 if(@($Bars|ForEach-Object {$_.runtimeId}|Select-Object -Unique).Count -ne $Bars.Count){return $false}
 $remaining=[Collections.Generic.List[object]]::new()
 foreach($bar in $Bars){$remaining.Add($bar)}
 foreach($expected in $ExpectedBars){
  $index=-1
  for($i=0;$i -lt $remaining.Count;$i++){
   $peer=$remaining[$i]
   if($peer.name -ceq $expected.name -and [double]$peer.value -eq [double]$expected.value){$index=$i;break}
  }
  if($index -lt 0){return $false}
  $remaining.RemoveAt($index)
 }
 return $remaining.Count -eq 0
}
function Preserve-FailureUIA{
 $status=[ordered]@{available=$false;owned=$false;count=0;records=@();reason='not-ready'}
 try{
  if($null -ne $script:w -and $null -ne $script:p -and -not $script:p.HasExited){
   Require-Owned $script:w;$status.owned=$true
   $status.records=@(Read-UIA $script:w|Select-Object -First 400)
   $status.count=$status.records.Count;$status.available=$true;$status.reason='bounded-owned-tree'
  }
 }catch{$status.reason='owned-tree-unavailable'}
 $status|ConvertTo-Json -Depth 12|Set-Content -LiteralPath (Join-Path $EvidenceRoot 'failure-owned-uia.json') -Encoding utf8
}
function Job-View($Snapshot){
 return [ordered]@{limitFlags=$Snapshot.LimitFlags;totalProcesses=$Snapshot.TotalProcesses;activeProcesses=$Snapshot.ActiveProcesses;processIds=@($Snapshot.ProcessIds)}
}
function Job-ExactPids($Snapshot,[long[]]$Expected){
 return ($Snapshot.limitFlags -eq 0 -and $Snapshot.activeProcesses -eq $Expected.Count -and
         @($Snapshot.processIds).Count -eq $Expected.Count -and
         (($Snapshot.processIds|Sort-Object) -join ':') -ceq (($Expected|Sort-Object) -join ':'))
}
function Try-GracefulRedRecovery{
 $proof=[ordered]@{attempted=$false;panelClosedSeq=$null;mainCloseRequested=$false;exitCode=$null;wrapperNoDrainFault=$false;verified=$false;reason='unsafe-or-no-running-app'}
 if($script:unsafeCase -or $null -eq $script:p -or $script:p.HasExited -or $null -eq $script:w){return $proof}
 $proof.attempted=$true;$proof.reason='unconfirmed-graceful-exit'
 try{
  Require-Owned $script:w
  $prior=@(Get-Trace|Where-Object {$_.kind -eq 'panel-closed'})
  Assert-QA ($prior.Count -le 1) 'ambiguous prior actual panel close'
  if($prior.Count -eq 1){$proof.panelClosedSeq=$prior[0].seq}
  else{
   $dialog=Find-Id BatchADialog $script:w 1
   # If an unsuccessful sort lookup left its popup open, close only the
   # exact dialog-owned sort ComboBox before invoking the actual CloseButton.
   $condition=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'ConnectionInspectorSort')
   $combos=@(foreach($x in $dialog.FindAll($Depth,$condition)){if($x.Current.ProcessId -eq $script:p.Id){$x}})
   Assert-QA ($combos.Count -le 1) 'ambiguous cleanup sort combo'
   if($combos.Count -eq 1){
    Require-Owned $combos[0]
    Assert-OwnedSafety ($combos[0].Current.ControlType -eq [System.Windows.Automation.ControlType]::ComboBox) 'unexpected cleanup combo type'
    $collapse=$null
    if($combos[0].TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$collapse)){
     $expanded=[System.Windows.Automation.ExpandCollapsePattern]$collapse
     if($expanded.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded){$expanded.Collapse()}
    }
   }
   $before=Last-Seq;Close-Panel
   $closed=Wait-Event {param($t) $t.kind -eq 'panel-closed'} $before 4
   $proof.panelClosedSeq=$closed.seq
  }
  $proof.wrapperNoDrainFault=(@(Get-Trace|Where-Object {$_.kind -ceq 'drain-observed'}).Count -eq 0)
  Require-Owned $script:w
  Assert-QA (-not $script:p.HasExited) 'app exited before explicit graceful recovery'
  $proof.mainCloseRequested=$script:p.CloseMainWindow()
  Assert-QA $proof.mainCloseRequested 'owned app rejected graceful cleanup close'
  Assert-QA ($script:p.WaitForExit(6000)) 'graceful cleanup app exit deadline'
  $proof.exitCode=$script:p.ExitCode
  Assert-QA ($proof.exitCode -eq 0) 'graceful cleanup app exit abnormal'
  $proof.verified=$proof.wrapperNoDrainFault
  $proof.reason=if($proof.verified){'actual-panel-and-main-graceful-exit'}else{'actual-wrapper-drain-fault'}
 }catch{$proof.reason='graceful-cleanup-not-proven'}
 return $proof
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
  Assert-OwnedSafety ($jobProof.prelaunchUnavailable -and $jobProof.prelaunchCleanupVerified -and $jobHandle -eq [IntPtr]::Zero) 'explicit unassociated prelaunch fallback not proven'
  $jobProof.launchMethod='original-unassociated'
  $appStartAttempted=$true
  $script:p=Start-Process -FilePath $AppPath -WorkingDirectory (Split-Path $AppPath -Parent) -PassThru
 }
 $limit=[DateTime]::UtcNow.AddSeconds(30)
 do{$script:p.Refresh();if($script:p.HasExited){throw "QA startup exit $($script:p.ExitCode)"};if((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready')) -and $script:p.MainWindowHandle -ne 0){break};Start-Sleep -Milliseconds 80}while([DateTime]::UtcNow -lt $limit)
 Assert-QA ((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready')) -and $script:p.MainWindowHandle -ne 0) 'actual frame deadline'
 $script:w=$AE::FromHandle($script:p.MainWindowHandle);Require-Owned $script:w
 Open-VisibleConnections
 if($Mode.StartsWith('apps-')){
  $initial=Wait-Event {param($t) $t.kind -eq 'read-returned' -and -not $t.value.apps}
  $after=$initial.seq
  Select-Item (Find-Id ObservedAppTrafficView (Find-Id BatchADialog))
  $event=Wait-Event {param($t) $t.kind -eq 'apps-render'} $after
  Save-Stage app-render $event
  $expectedBars=@(foreach($group in $event.value.groups){foreach($bar in @($group.bars)){$bar}})
  $apps=Find-Id BatchAApps (Find-Id BatchADialog)
  $limit=[DateTime]::UtcNow.AddSeconds(5);$realized=$false
  do{
   $nodes=@(Read-UIA $apps)
   $uia=@($nodes|Where-Object {$_.type -eq 'ControlType.ProgressBar'})
   $visibleRows=@($nodes|Where-Object {$_.type -eq 'ControlType.ListItem' -and -not $_.offscreen})
   $realized=Exact-AppPeers $uia $visibleRows $expectedBars (@($event.value.groups).Count)
   if(-not $realized){Start-Sleep -Milliseconds 100}
  }while(-not $realized -and [DateTime]::UtcNow -lt $limit)
  Assert-QA $realized 'actual realized app rows/UIA share bar name and value'
  [ordered]@{actualBars=$uia;actualVisibleRows=$visibleRows;expectedFromNative=$expectedBars}|ConvertTo-Json -Depth 10|Set-Content (Join-Path $EvidenceRoot 'app-peer-shares.json') -Encoding utf8
  Capture apps-render
  Close-Panel
 }else{
  $start=Wait-Event {param($t) $t.kind -eq 'read-start' -and $t.value.held -and $t.generation -eq 1} 0 5
  Set-Filter 'take-'
  $initial=Wait-Event {param($t) $t.kind -eq 'idle' -and $t.generation -eq 1 -and @($t.value.visibleIds).Count -eq 10} $start.seq
  Save-Stage initial-ten $initial;Capture initial-ten
  if($Mode -eq 'baseline-lazy'){
   Close-Panel
  }else{
   $before=Last-Seq;Select-Row5
   $selected=Wait-Event {param($t) $t.kind -eq 'selection' -and $t.value.selected -eq '00000000-0000-0000-0000-000000000005'} $before
   Save-Stage selected-ten $selected
   if($Mode -in @('fault-invalid','fault-com')){
    $before=Last-Seq;Set-Filter ''
    $fault=Wait-Event {param($t) $t.kind -eq 'before-fault' -and $t.value.passed} $before
    Save-Stage before-fault $fault
    $cleared=Wait-Event {param($t) $t.kind -eq 'fault-cleared'} $fault.seq
    Save-Stage fault-cleared $cleared
    Assert-QA (-not (Find-Id BatchAClose (Find-Id BatchADialog)).Current.IsEnabled) 'fault leaves close active'
    Capture fault-cleared
    $before=Last-Seq;Set-Filter 'quarter'
    $postFilter=Wait-Event {param($t) $t.kind -eq 'filter-return' -and $t.value.term -eq 'quarter'} $before
    Save-Stage after-local-filter-return $postFilter
    $disabled=-not (Find-Id BatchAClose (Find-Id BatchADialog)).Current.IsEnabled
    [ordered]@{afterLocalFilterCloseEnabled=(-not $disabled);eventSeq=$postFilter.seq}|ConvertTo-Json|Set-Content (Join-Path $EvidenceRoot 'after-local-filter.json') -Encoding utf8
    Assert-QA ($disabled -and $postFilter.value.currentNull -and -not $postFilter.value.canClose -and @($postFilter.value.visibleIds).Count -eq 0) 'completed filter handler restored stale close'
    $before=Last-Seq;Set-Filter ''
    $clearedFilter=Wait-Event {param($t) $t.kind -eq 'filter-return' -and $t.value.term -eq ''} $before
    Save-Stage before-explicit-refresh $clearedFilter
    Assert-QA ($clearedFilter.value.currentNull -and -not $clearedFilter.value.canClose -and @($clearedFilter.value.visibleIds).Count -eq 0) 'pre-refresh filter resurrected stale rows'
    $before=Last-Seq;Invoke-Button (Find-Id BatchARefresh (Find-Id BatchADialog))
    $recover=Wait-Event {param($t) $t.kind -eq 'idle' -and $t.generation -eq 2 -and @($t.value.visibleIds).Count -eq 100} $before
    Save-Stage recovered $recover;Capture recovered
    Close-Panel
   }elseif($Mode -eq 'cancel' -or $Mode -eq 'epoch'){
    $before=Last-Seq;Invoke-Button (Find-Id BatchARefresh (Find-Id BatchADialog))
    $held=Wait-Event {param($t) $t.kind -eq 'read-start' -and $t.generation -eq 2 -and $t.value.held} $before
    Save-Stage held $held
    if($Mode -eq 'cancel'){
     Close-Panel
     $closing=Wait-Event {param($t) $t.kind -eq 'panel-closing' -and $t.generation -eq 2} $held.seq
     Save-Stage panel-closing $closing
     $signal=Wait-Event {param($t) $t.kind -eq 'panel-cancelled' -and $t.generation -eq 2 -and $t.value.callerTokenCancelled} $closing.seq
     Save-Stage panel-cancelled $signal
     $cancelled=Wait-Event {param($t) $t.kind -eq 'read-cancelled' -and $t.generation -eq 2 -and $t.value.callerTokenCancelled} $closing.seq
     Save-Stage cancelled $cancelled
    }else{
     Select-Item (Find-Id ObservedAppTrafficView (Find-Id BatchADialog))
     Select-Item (Find-Id LiveConnectionsView (Find-Id BatchADialog))
     $r=Wait-Event {param($t) $t.kind -eq 'idle' -and $t.generation -eq 2 -and @($t.value.visibleIds).Count -eq 10} $held.seq
     Save-Stage epoch-returned $r;Capture epoch-returned;Close-Panel
    }
   }else{
    $null=Stage-Filter candidateRevealAll '' 100
    $null=Stage-Filter candidateQuarter 'quarter' 25
    $null=Stage-Filter candidateHideAll 'NO-MATCH' 0
    $null=Stage-Filter candidateTenAgain 'take-' 10
    $null=Stage-Filter all-again '' 100
    Select-Protocol TCP 34 candidateTcp
    $null=Stage-Filter candidateTenTcp 'take-' 4
    $null=Stage-Filter tcp-all '' 34
    Select-Protocol UDP 33 udp-filter
    Select-Protocol $(if($Locale -eq 'en'){'Unknown protocol'}else{'未知协议'}) 33 unknown-filter
    Select-Protocol $(if($Locale -eq 'en'){'All'}else{'全部'}) 100 all-protocol
    if($Locale -eq 'en'){
     Select-Sort 'Sort: Total bytes' sort-total;Select-Sort 'Sort: Download' sort-download;Select-Sort 'Sort: Upload' sort-upload;Select-Sort 'Sort: Default' sort-default
    }else{
     Select-Sort '排序：总字节' sort-total;Select-Sort '排序：下载字节' sort-download;Select-Sort '排序：上传字节' sort-upload;Select-Sort '排序：默认顺序' sort-default
    }
    $before=Last-Seq;Select-Row5
    $s=Wait-Event {param($t) $t.kind -eq 'selection' -and $t.value.selected -eq '00000000-0000-0000-0000-000000000005'} $before
    Save-Stage before-refresh $s
    $before=Last-Seq;Invoke-Button (Find-Id BatchARefresh (Find-Id BatchADialog))
    $fresh=Wait-Event {param($t) $t.kind -eq 'idle' -and $t.generation -eq 2 -and @($t.value.visibleIds).Count -eq 100} $before
    Save-Stage fresh-refresh $fresh
    Assert-QA ($fresh.value.selected -eq '00000000-0000-0000-0000-000000000005') 'in-view refresh lost selected GUID'
    $before=Last-Seq;Invoke-Button (Find-Id BatchAClose (Find-Id BatchADialog))
    $ended=Wait-Event {param($t) $t.kind -eq 'idle' -and $t.generation -eq 3 -and @($t.value.visibleIds).Count -eq 99} $before
    Save-Stage explicit-close $ended;Close-Panel
   }
  }
 }
 $closed=Wait-Event {param($t) $t.kind -eq 'panel-closed'} 0 10
 Save-Stage panel-closed $closed
 Assert-QA ($script:p.CloseMainWindow()) 'owned QA window rejected close'
 Assert-QA ($script:p.WaitForExit(10000)) 'QA process did not exit'
 Assert-QA ($script:p.ExitCode -eq 0) 'QA process abnormal exit'
 $normalAppClose=$true
 $caseBodyCompleted=$true
 'Body completed with actual owned window close; final cleanup/evidence still pending.'|Set-Content (Join-Path $EvidenceRoot 'case-body-exit.txt') -Encoding utf8
}catch{
 $primaryFailure=Failure-Info 'case-body' $_
 # Best-effort diagnostics are only the synthetic owned app. Preserve the
 # original exception if the diagnostic tree cannot be read.
 try{Preserve-FailureUIA}catch{}
 # Red is not PASS. A real graceful cleanup may allow a separate later
 # fixture only when the parent also verifies full contained job drain.
 $redRecovery=Try-GracefulRedRecovery
 throw
}finally{
 $appFinal=[ordered]@{mode=$Mode;locale=$Locale;startAttempted=$appStartAttempted;started=($null -ne $script:p);ownedProcessId=$null;cleanupKillRequested=$false;cleanupKillFailed=$false;drained=$false;actualExitCode=$null;normalClose=$normalAppClose;cleanupCompleted=$false;unsafeContinuation=$script:unsafeCase;redRecovery=$redRecovery;job=$jobProof;bodyCompleted=$caseBodyCompleted;primaryFailure=$primaryFailure;finalizationErrors=@()}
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
  if(-not (Test-Path -LiteralPath $trace -PathType Leaf)){throw 'Canonical child trace absent at finalization'}
  Copy-Item -LiteralPath $trace -Destination $EvidenceRoot
 }catch{
  $script:unsafeCase=$true;$finalizationErrors+=@(Failure-Info 'canonical-trace-copy' $_)
 }
 foreach($n in $envNames){
  try{[Environment]::SetEnvironmentVariable($n,$saved[$n])}catch{
   $script:unsafeCase=$true;$finalizationErrors+=@(Failure-Info 'child-environment-restore' $_)
  }
 }
 $appFinal.unsafeContinuation=$script:unsafeCase;$appFinal.job=$jobProof;$appFinal.redRecovery=$redRecovery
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
