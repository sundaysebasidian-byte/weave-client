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
$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_UI_SELF_TEST','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_PREVIEW_DEMO','WEAVE_PREVIEW_STATE','WEAVE_PREVIEW_WIDE','WEAVE_PREVIEW_COMPACT','WEAVE_PREVIEW_WIDTH','WEAVE_PREVIEW_SWITCH_LANGUAGE','WEAVE_MIHOMO_PATH','WEAVE_TEST_TUN','WEAVE_BATCH_A_QA_ROOT','WEAVE_BATCH_A_QA_MODE')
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
$script:p=$null;$script:w=$null
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
Add-Type -AssemblyName System.Drawing.Common
if(-not ('BatchAWindowCapture' -as [type])){
 Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class BatchAWindowCapture {
 [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left,Top,Right,Bottom; }
 [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hwnd,out RECT rect);
 [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hwnd);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
}
'@
}
$AE=[System.Windows.Automation.AutomationElement];$Depth=[System.Windows.Automation.TreeScope]::Descendants
$allCondition=[System.Windows.Automation.Condition]::TrueCondition
function Assert-QA([bool]$Ok,[string]$Msg){if(-not $Ok){throw "Batch A native control: $Msg"}}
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
function Require-Owned($el){Assert-QA ($null -ne $el -and $el.Current.ProcessId -eq $script:p.Id) 'UIA target is not the owned QA process'}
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
function Find-Name([string]$Name,$Scope=$script:w,[int]$Seconds=6){
 $cond=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$Name)
 $end=[DateTime]::UtcNow.AddSeconds($Seconds)
 do{
  $owned=@(foreach($x in $Scope.FindAll($Depth,$cond)){if($x.Current.ProcessId -eq $script:p.Id -and -not $x.Current.IsOffscreen){$x}})
  if($owned.Count -eq 1){return $owned[0]}
  if($owned.Count -gt 1){throw "Ambiguous owned UIA name $Name"}
  Start-Sleep -Milliseconds 50
 }while([DateTime]::UtcNow -lt $end)
 throw "Missing visible owned UIA name $Name"
}
function Invoke-Button($x){Require-Owned $x;Assert-QA ($x.Current.IsEnabled -and -not $x.Current.IsOffscreen) 'disabled/hidden action';([System.Windows.Automation.InvokePattern]$x.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)).Invoke()}
function Select-Item($x){
 Require-Owned $x
 $patt=$null
 if($x.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$patt)){([System.Windows.Automation.ScrollItemPattern]$patt).ScrollIntoView()}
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
 Invoke-Button (Find-Name $label $dialog)
}
function Read-UIA($Scope){
 Require-Owned $Scope
 foreach($x in $Scope.FindAll($Depth,$allCondition)){
  if($x.Current.ProcessId -ne $script:p.Id){continue}
  $v=$null;$num=$null
  if($x.TryGetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern,[ref]$v)){$num=([System.Windows.Automation.RangeValuePattern]$v).Current.Value}
  [ordered]@{id=$x.Current.AutomationId;name=$x.Current.Name;type=$x.Current.ControlType.ProgrammaticName;enabled=$x.Current.IsEnabled;offscreen=$x.Current.IsOffscreen;value=$num}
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
 Assert-QA ([BatchAWindowCapture]::GetForegroundWindow() -eq $ownedHwnd) 'owned QA window not foreground; no desktop pixels captured'
 $bmp=[System.Drawing.Bitmap]::new($width,$height);$graphics=[System.Drawing.Graphics]::FromImage($bmp)
 try{
  $graphics.CopyFromScreen($rect.Left,$rect.Top,0,0,$bmp.Size)
  Assert-QA ([BatchAWindowCapture]::GetForegroundWindow() -eq $ownedHwnd) 'foreground owner changed; screenshot not saved'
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
 Assert-QA ($Scope.Current.AutomationId -eq 'ConnectionInspectorProtocol') 'unexpected protocol selector scope'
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
function Select-Sort([string]$Name,[string]$Label){
 $after=Last-Seq;$combo=Find-Id ConnectionInspectorSort (Find-Id BatchADialog)
 $pat=[System.Windows.Automation.ExpandCollapsePattern]$combo.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
 if($pat.Current.ExpandCollapseState -ne [System.Windows.Automation.ExpandCollapseState]::Expanded){$pat.Expand()}
 $condition=[System.Windows.Automation.AndCondition]::new(
  [System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$Name),
  [System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ListItem))
 $until=[DateTime]::UtcNow.AddSeconds(6);$item=$null
 do{
  $items=@(foreach($x in $script:w.FindAll($Depth,$condition)){if($x.Current.ProcessId -eq $script:p.Id -and -not $x.Current.IsOffscreen){$x}})
  if($items.Count -eq 1){$item=$items[0];break}
  if($items.Count -gt 1){throw "Ambiguous sort option $Name"}
  Start-Sleep -Milliseconds 50
 }while([DateTime]::UtcNow -lt $until)
 Assert-QA ($null -ne $item) "Sort option absent: $Name";Select-Item $item
 if($pat.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded){$pat.Collapse()}
 $e=Wait-Event {param($t) $t.kind -eq 'sort'} $after;Save-Stage $Label $e
}
try{
 $script:p=Start-Process -FilePath $AppPath -WorkingDirectory (Split-Path $AppPath -Parent) -PassThru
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
   $realized=($uia.Count -eq $expectedBars.Count -and $visibleRows.Count -eq @($event.value.groups).Count)
   if($realized){
    foreach($bar in $expectedBars){
     $match=@($uia|Where-Object {$_.name -eq $bar.name -and $null -ne $_.value -and [double]$_.value -eq [double]$bar.value -and -not $_.offscreen})
     if($match.Count -lt 1){$realized=$false;break}
    }
   }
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
    Set-Filter 'quarter'
    $disabled=-not (Find-Id BatchAClose (Find-Id BatchADialog)).Current.IsEnabled
    [ordered]@{afterLocalFilterCloseEnabled=(-not $disabled)}|ConvertTo-Json|Set-Content (Join-Path $EvidenceRoot 'after-local-filter.json') -Encoding utf8
    Assert-QA $disabled 'filter restored stale close'
    Set-Filter ''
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
 'PASS: owned native QA case completed; independent raw/structural verification pending'|Set-Content (Join-Path $EvidenceRoot 'case-exit.txt') -Encoding utf8
}finally{
 if($script:p){
  if(-not $script:p.HasExited){$script:p.Kill();$script:p.WaitForExit(10000)|Out-Null}
  $script:p.Dispose()
 }
 if(Test-Path -LiteralPath $trace){Copy-Item -LiteralPath $trace -Destination $EvidenceRoot}
 foreach($n in $envNames){[Environment]::SetEnvironmentVariable($n,$saved[$n])}
}
