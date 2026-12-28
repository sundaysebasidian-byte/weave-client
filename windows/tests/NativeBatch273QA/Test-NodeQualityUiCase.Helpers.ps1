# Only owned isolated hosted UIA/physical input. No product/system/network
# commands, real clipboard or actual core; never directly invoke an app handler.
function NodeQa-Visible([string]$Id,[string]$Page='Nav1'){
 $e=Find-OwnedUniqueId $Id;$e=Ensure-HeldVisible $e $Id $true
 return [ordered]@{element=$e;peer=(Visible-PeerAtProbe $e $Page $false)}
}
function NodeQa-Button([string]$Id,[string]$Name){
 $r=NodeQa-Visible $Id;Assert-QA ($r.peer.name -ceq $Name -and $r.peer.enabled -and $r.peer.type -ceq 'ControlType.Button') 'actual exact owned node button'
 Invoke-Owned $r.element $Name ([System.Windows.Automation.ControlType]::Button)
 return $r.peer
}
function NodeQa-Physical([string]$Id,[string]$Kind='Left',[string]$Modifier='None'){
 if($Kind -cnotin @('Left','Right') -or $Modifier -cnotin @('None','Ctrl','Shift')){throw 'closed physical input scope'}
 if(-not('NodeQaPointer' -as [type])){
 Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class NodeQaPointer {
 [StructLayout(LayoutKind.Sequential)] public struct POINT {public int X,Y;}
 [DllImport("user32.dll",SetLastError=true)]public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)]public static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")]private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")]private static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 [DllImport("user32.dll")]public static extern void mouse_event(uint flags,uint dx,uint dy,uint data,UIntPtr extra);
 [DllImport("user32.dll")]public static extern void keybd_event(byte vk,byte scan,uint flags,UIntPtr extra);
 public static uint Owner(int x,int y){uint pid;GetWindowThreadProcessId(WindowFromPoint(new POINT{X=x,Y=y}),out pid);return pid;}
}
'@
 }
 $r=NodeQa-Visible $Id;$row=$r.peer
 Assert-QA ($row.enabled -and $row.type -ceq 'ControlType.ListItem') 'actual owned clickable row'
 $x=[int]($row.left+$row.width/2);$y=[int]($row.top+$row.height/2)
 $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 $vk=if($Modifier -ceq 'Ctrl'){17}elseif($Modifier -ceq 'Shift'){16}else{0}
 $down=if($Kind -ceq 'Right'){8}else{2};$up=if($Kind -ceq 'Right'){16}else{4}
 $pressed=$false;$key=$false;$dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [NodeQaPointer]::Owner($x,$y) -eq $script:p.Id -and [NodeQaPointer]::SetCursorPos($x,$y)) 'actual exact foreground owned input target'
  $actual=[NodeQaPointer+POINT]::new();Assert-OwnedSafety ([NodeQaPointer]::GetCursorPos([ref]$actual) -and $actual.X -eq $x -and $actual.Y -eq $y) 'actual exact pointer placement'
  $start=[Diagnostics.Stopwatch]::GetTimestamp()
  if($vk){[NodeQaPointer]::keybd_event([byte]$vk,0,0,[UIntPtr]::Zero);$key=$true}
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [NodeQaPointer]::Owner($x,$y) -eq $script:p.Id) 'actual owned input before mouse down'
  [NodeQaPointer]::mouse_event([uint32]$down,0,0,0,[UIntPtr]::Zero);$pressed=$true;Start-Sleep -Milliseconds 50
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [NodeQaPointer]::Owner($x,$y) -eq $script:p.Id) 'actual owned input before mouse up'
  [NodeQaPointer]::mouse_event([uint32]$up,0,0,0,[UIntPtr]::Zero);$pressed=$false
  $end=[Diagnostics.Stopwatch]::GetTimestamp()
 }finally{try{if($pressed){[NodeQaPointer]::mouse_event([uint32]$up,0,0,0,[UIntPtr]::Zero)};if($key){[NodeQaPointer]::keybd_event([byte]$vk,0,2,[UIntPtr]::Zero)}}finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}}
 return [ordered]@{row=$row;kind=$Kind;modifier=$Modifier;ownedHwnd=[long]$h;ownedPid=$script:p.Id;x=$x;y=$y;start=$start;end=$end}
}
function NodeQa-Passive([string]$Id,[bool]$Enter=$false){
 $r=NodeQa-Visible $Id;$e=$r.element;$sel=$null;Require-Owned $e
 Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'actual passive selection item'
 $p=[System.Windows.Automation.SelectionItemPattern]$sel
 $owner=$p.Current.SelectionContainer;Require-Owned $owner
 $list=Find-OwnedUniqueId TypedQaNodes;Require-Owned $list
 Assert-QA (($owner.GetRuntimeId() -join ':') -ceq ($list.GetRuntimeId() -join ':')) 'actual owned node selection container'
 $p.Select();Assert-QA $p.Current.IsSelected 'actual passive native node selected'
 $key=$null
 if($Enter){
  $e.SetFocus();$focus=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focus
  Assert-QA (($focus.GetRuntimeId()-join ':') -ceq ($e.GetRuntimeId()-join ':')) 'actual exact selected row focused for Enter'
  $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'own foreground Enter'
  $tick=[Diagnostics.Stopwatch]::GetTimestamp();[Windows.Forms.SendKeys]::SendWait('{ENTER}')
  $key=[ordered]@{focus=(Owned-HeldPeerProof $focus);hwnd=[long]$h;pid=$script:p.Id;tick=$tick}
 }
 return [ordered]@{row=$r.peer;owner=(Owned-HeldPeerProof $owner);selected=$true;key=$key}
}
function NodeQa-Progress([string]$Label,[string]$Expected){
 $clock=[Diagnostics.Stopwatch]::StartNew();$p=$null
 do{
  $e=Find-Id NodeQaProgress $script:w 1
  if((Canonical-ReviewText $e.Current.Name) -ceq (Canonical-ReviewText $Expected) -and -not $e.Current.IsOffscreen){break}
  Start-Sleep -Milliseconds 65
 }while($clock.ElapsedMilliseconds -lt 2500)
 $r=NodeQa-Visible NodeQaProgress
 Assert-QA ((Canonical-ReviewText $r.peer.name) -ceq (Canonical-ReviewText $Expected) -and $r.peer.type -ceq 'ControlType.Text') 'actual exact visible progress/result'
 Save-Shot $Label @($r.peer)
 return [ordered]@{label=$Label;peer=$r.peer}
}
function NodeQa-Configured([string]$Label,[string]$Expected){
 $r=NodeQa-Visible NodeQaConfigured
 Assert-QA ($r.peer.name -ceq $Expected -and $r.peer.type -ceq 'ControlType.Text') 'actual visible configured exit'
 Save-Shot $Label @($r.peer);return [ordered]@{label=$Label;peer=$r.peer}
}
function NodeQa-ReportView($Receipt,[bool]$Retired){
 $dlg=CameraQa-Modal NodeQaReportDialog '节点质量排行'
 $context=Find-Id NodeQaReportContext $dlg;Require-Owned $context
 $ctx=Owned-HeldPeerProof $context
 $want=if($Retired){'排行所属的网络、连接或订阅已变化。旧结果已清除；关闭后重新测速。'}else{$Receipt.context}
 Assert-QA ((Canonical-ReviewText $ctx.name) -ceq (Canonical-ReviewText $want) -and $ctx.type -ceq 'ControlType.Text') 'actual exact report context'
 $list=Find-Id NodeQaReportRows $dlg;Require-Owned $list;$items=@()
 foreach($e in $list.FindAll($Depth,$allCondition)){
  Require-Owned $e
  if($e.Current.ControlType -ne [System.Windows.Automation.ControlType]::ListItem){continue}
  $names=@(foreach($n in $e.FindAll($Depth,$allCondition)){Require-Owned $n;if($n.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $n.Current.IsOffscreen){Owned-HeldPeerProof $n}})
  Assert-QA ($names.Count -eq 1 -and -not $e.Current.IsOffscreen) 'actual entire visible ranking row'
  $items+=@([ordered]@{row=(Owned-HeldPeerProof $e);text=$names[0]})
 }
 if($Retired){Assert-QA ($items.Count -eq 0) 'actual retired ranking contains no stale row'}
 else{
  Assert-QA ($items.Count -eq @($Receipt.rows).Count) 'actual exact ranking row roster'
  for($i=0;$i -lt $items.Count;$i++){Assert-QA ((Canonical-ReviewText $items[$i].text.name) -ceq (Canonical-ReviewText $Receipt.rows[$i])) 'actual ranking order/content'}
 }
 $close=Inspector-Button $dlg '关闭' $true;$peers=@((Owned-HeldPeerProof $dlg),$ctx,(Owned-HeldPeerProof $close))
 foreach($item in $items){$peers+=@($item.row,$item.text)}
 CameraQa-InModal $dlg $peers
 return [ordered]@{peers=$peers;context=$ctx;items=$items;close=$close;list=(Owned-HeldPeerProof $list)}
}
function NodeQa-BlockedReport {
 $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'NodeQaReport')
 $all=@($script:w.FindAll($Depth,$cond));Assert-QA ($all.Count -le 1) 'actual exact underlying report control'
 if($all.Count -eq 0){return [ordered]@{kind='UnexposedByActualModal';peer=$null}}
 $e=$all[0];Require-Owned $e;$peer=Owned-HeldPeerProof $e
 Assert-QA (-not $peer.enabled -and $peer.type -ceq 'ControlType.Button') 'actual report button disabled during modal lease'
 $inv=$null;$kind='DisabledNoInvoke'
 if($e.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern,[ref]$inv)){
  try{([System.Windows.Automation.InvokePattern]$inv).Invoke();$kind='DisabledInvokeReturned'}
  catch [System.Windows.Automation.ElementNotEnabledException]{$kind='DisabledInvokeRejected'}
 }
 return [ordered]@{kind=$kind;peer=$peer}
}
function NodeQa-HeldControls {
 $p=@(foreach($id in @('NodeQaTestAll','NodeQaTestFiltered','NodeQaStop')){
  $e=Find-OwnedUniqueId $id;Owned-HeldPeerProof $e
 })
 Assert-QA ($p.Count -eq 3 -and -not $p[0].enabled -and -not $p[1].enabled -and $p[2].enabled) 'actual probe controls own busy/stop'
 return $p
}
function NodeQa-ReportShot([string]$Label,$Receipt,[bool]$Retired){
 $a=NodeQa-ReportView $Receipt $Retired;Save-Shot $Label $a.peers;$b=NodeQa-ReportView $Receipt $Retired
 $before=[ordered]@{peers=$a.peers;context=$a.context;items=$a.items;list=$a.list};$after=[ordered]@{peers=$b.peers;context=$b.context;items=$b.items;list=$b.list}
 Assert-QA (($before|ConvertTo-Json -Depth 12 -Compress) -ceq ($after|ConvertTo-Json -Depth 12 -Compress)) 'actual stable complete ranking modal'
 return [ordered]@{label=$Label;before=$before;after=$after;retired=$Retired}
}
function NodeQa-Coverage([string]$Label,$State){
 $r=NodeQa-Visible TypedQa-good;$row=$r.peer;$record=@($State.history|Where-Object {$_.Name -ceq 'QA Good'})
 Assert-QA ($record.Count -eq 1) 'actual exact profile coverage subject'
 $matches=@(foreach($e in $r.element.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.HelpText -ceq $record[0].help -and -not $e.Current.IsOffscreen){[ordered]@{peer=(Owned-HeldPeerProof $e);help=$e.Current.HelpText}}})
 Assert-QA ($matches.Count -eq 1) 'actual exact visible coverage help peer'
 Require-VisibleShotPeer $matches[0].peer $script:heldInitialViewport.frame
 Save-Shot $Label @($row);return [ordered]@{label=$Label;row=$row;help=$matches[0]}
}
function NodeQa-Menu([string]$Id,[string]$Label){
 $click=NodeQa-Physical $Id 'Right' 'None'
 $set=Find-OwnedUniqueId NodeQaMenuSet;$copy=Find-OwnedUniqueId NodeQaMenuCopy
 $p=Owned-HeldPeerProof $set;$q=Owned-HeldPeerProof $copy
 Assert-QA ($p.name -ceq '设为出口' -and $q.name -ceq '复制名称' -and $p.type -ceq 'ControlType.MenuItem' -and $q.type -ceq 'ControlType.MenuItem' -and $p.runtimeId -cne $q.runtimeId -and $p.enabled -and $q.enabled) 'actual uniquely owned right-click menu'
 Save-Shot $Label @($p,$q)
 return [ordered]@{label=$Label;click=$click;set=$p;copy=$q}
}
function NodeQa-ManagementSelection {
 $e=Find-OwnedUniqueId TypedQaList;Require-Owned $e;$s=$null
 Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$s)) 'actual native management selection'
 return @(foreach($p in ([System.Windows.Automation.SelectionPattern]$s).Current.GetSelection()){Require-Owned $p;Owned-HeldPeerProof $p})
}
function NodeQa-Case {
 $probe=$Mode -ceq 'node-quality-selection'
 $armed=Read-CaseJson 'node-quality-armed' 10
 $stages=if($probe){@('filtered','filtered-report','cancel','stale-worker','full','full-report-retire','invalid')}else{@('passive','right-copy','range','click','enter','menu-aba')}
 Assert-QA (($armed.stages -join '|') -ceq ($stages -join '|')) 'actual exact node quality roster'
 $rows=@();$i=0
 foreach($stage in $stages){
  $sig='node-quality-'+(++$i)+'-'+$stage;Navigate-Owned Nav1
  $setup=$null
  if($probe){
   if($stage -ceq 'invalid'){$setup=NodeQa-Physical TypedQa-bad 'Left'}
   $query=switch -CaseSensitive($stage){'filtered'{'fixed-'}'filtered-report'{'other'}'cancel'{'fixed-main'}'stale-worker'{'fixed-'}'invalid'{'bad-base'}default{''}}
   if($stage -cnotin @('filtered-report','full-report-retire')){$filter=Network-SetInput NodeQaSearch $query}else{$filter=$null}
  }else{$filter=$null}
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $a=Read-CaseJson ($sig+'-armed') 10
  $action=$null;$held=$null;$progress=$null;$second=$null;$modal=$null;$retired=$null;$modalDecision=$null;$blockedReport=$null;$heldControls=$null;$clear=$null;$toast=$null;$menu=$null;$replacement=$null;$selection=$null;$key=$null;$coverage=$null
  if($probe){
   if($stage -cin @('filtered','cancel','stale-worker','full','invalid')){
    $which=if($stage -ceq 'full'){'NodeQaTestAll'}else{'NodeQaTestFiltered'}
    $name=if($stage -ceq 'full'){'测试当前订阅节点'}elseif($stage -cin @('cancel','invalid')){'测试筛选节点（1）'}else{'测试筛选节点（2）'}
    $action=NodeQa-Button $which $name
    if($stage -cin @('filtered','cancel','stale-worker')){
     $held=Read-CaseJson ('node-quality-held-'+$stage) 8;$heldControls=@(NodeQa-HeldControls)
     if($stage -ceq 'filtered'){
      $progress=NodeQa-Progress ($sig+'-held') "筛选时的 2 / 3 个节点（范围已锁定）`n测速进度 1 / 6 次尝试"
      $second=Network-SetInput NodeQaSearch 'other'
      Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8
     }elseif($stage -ceq 'cancel'){
      $progress=NodeQa-Progress ($sig+'-held') "筛选时的 1 / 3 个节点（范围已锁定）`n测速进度 0 / 3 次尝试"
      $second=NodeQa-Button NodeQaStop '停止'
     }else{
      $queued=Read-CaseJson 'node-quality-progress-held' 8
      $progress=NodeQa-Progress ($sig+'-held') "筛选时的 2 / 3 个节点（范围已锁定）`n测速进度 0 / 6 次尝试"
      Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8
     }
    }
   }else{
    $action=NodeQa-Button NodeQaReport '节点质量 / Node quality'
    $m=Read-CaseJson ('node-quality-modal-'+$stage) 8
    Assert-QA ($m.opened -eq $true -and $m.buttonEnabled -eq $false) 'actual single-open quality modal lease'
    $modal=NodeQa-ReportShot ($sig+'-modal') $m $false
    $blockedReport=NodeQa-BlockedReport;$null=NodeQa-ReportView $m $false
    if($stage -ceq 'full-report-retire'){
     Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8;$null=Read-CaseJson 'node-quality-retired' 8
     $retired=NodeQa-ReportShot ($sig+'-retired') $m $true
    }
    $v=NodeQa-ReportView $m ($stage -ceq 'full-report-retire');$modalDecision=Owned-HeldPeerProof $v.close
    $closing=if($retired){$retired}else{$modal};Assert-QA ($modalDecision.runtimeId -ceq $closing.after.peers[2].runtimeId) 'actual same rank dialog close decision'
    Invoke-Owned $v.close '关闭' ([System.Windows.Automation.ControlType]::Button)
   }
  }else{
   switch -CaseSensitive($stage){
    'passive' {$action=NodeQa-Passive NodeQaRow-fixed-chain}
    'right-copy' {
     $menu=NodeQa-Menu NodeQaRow-fixed-chain ($sig+'-menu')
     $e=Find-OwnedUniqueId NodeQaMenuCopy;Assert-QA (($e.GetRuntimeId()-join ':') -ceq $menu.copy.runtimeId) 'actual same copied menu owner'
     Invoke-Owned $e '复制名称' ([System.Windows.Automation.ControlType]::MenuItem)
     $toast=UpdateQa-Toast ($sig+'-copied') '已复制';$clear=UpdateQa-Clear '已复制';$action=@{copied=$true}
    }
    'range' {
     $action=@(NodeQa-Physical TypedQa-bad 'Left' 'Ctrl';NodeQa-Physical TypedQa-local 'Left' 'Shift')
     $selection=@(NodeQa-ManagementSelection)
    }
    'click' {$action=NodeQa-Physical NodeQaRow-fixed-chain 'Left'}
    'enter' {$action=NodeQa-Passive NodeQaRow-other-node $true}
    'menu-aba' {
     $menu=NodeQa-Menu NodeQaRow-fixed-main ($sig+'-old-menu')
     $key=ReviewQa-OwnedEscape;$old=Read-CaseJson 'node-menu-closed-held' 8
     $replacement=NodeQa-Menu NodeQaRow-fixed-chain ($sig+'-new-menu')
     Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8
     $e=Find-OwnedUniqueId NodeQaMenuSet;Assert-QA (($e.GetRuntimeId()-join ':') -ceq $replacement.set.runtimeId) 'actual exact new menu still available after old native close callback'
     Invoke-Owned $e '设为出口' ([System.Windows.Automation.ControlType]::MenuItem);$action=@{set=$true}
    }
    default{throw 'unexpected exact selection stage'}
   }
  }
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.done')) ($sig+'-done')
  $state=Read-CaseJson $sig 18
  Assert-QA ($state.stage -ceq $stage -and $state.ordinal -eq $i -and -not $state.busy -and -not $state.reportOpen -and $state.view.forbidden -eq 0 -and $state.view.traceFailures -eq 0) 'actual settled node quality/selection owner'
  if($probe){
   if($state.progress){$result=NodeQa-Progress ($sig+'-result') $state.progress}else{$result=NodeQa-Configured ($sig+'-result') $state.configured}
   if($stage -cin @('filtered','full')){$coverage=NodeQa-Coverage ($sig+'-coverage') $state}
  }else{$result=NodeQa-Configured ($sig+'-result') $state.configured}
  $rows+=@([ordered]@{stage=$stage;sig=$sig;ordinal=$i;setup=$setup;filter=$filter;action=$action;held=$held;heldControls=$heldControls;progress=$progress;second=$second;modal=$modal;blockedReport=$blockedReport;retired=$retired;modalDecision=$modalDecision;clear=$clear;toast=$toast;menu=$menu;replacement=$replacement;selection=$selection;key=$key;coverage=$coverage;result=$result})
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
 }
 $complete=Read-CaseJson 'node-quality-complete' 10
 Assert-QA ($complete.mode -ceq $Mode -and $complete.stages -eq $stages.Count -and $complete.requests -eq 0 -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0) 'actual closed node scope finished'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'node-quality-checks.json') ([ordered]@{mode=$Mode;rows=$rows;complete=$complete}|ConvertTo-Json -Depth 24)
}

# Inspector-owned noninteractive title parking. Only cursor movement, no click,
# key press, focus change, tooltip suppression, foreign UIA or host settings.
function InspectorQa-InitializePointer {
 if(-not('InspectorQaPointer' -as [type])){
  Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class InspectorQaPointer {
 [StructLayout(LayoutKind.Sequential)] public struct POINT { public int X,Y; }
 public sealed class Probe { public int X,Y; public long Hit,Root,Foreground; public uint Pid; }
 public sealed class MoveProof { public int BeforeX,BeforeY; public Probe Target,After; }
 [DllImport("user32.dll",SetLastError=true)] private static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr h,uint flags);
 [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 private static Probe At(IntPtr hwnd,uint pid,int x,int y) {
  uint owner; var hit=WindowFromPoint(new POINT{X=x,Y=y});var root=GetAncestor(hit,2);var fg=GetForegroundWindow();
  if(hwnd==IntPtr.Zero||hit==IntPtr.Zero||root!=hwnd||fg!=hwnd||GetWindowThreadProcessId(hit,out owner)==0||owner!=pid)
   throw new InvalidOperationException("Inspector parking point not exact owned foreground root/PID");
  return new Probe{X=x,Y=y,Hit=hit.ToInt64(),Root=root.ToInt64(),Foreground=fg.ToInt64(),Pid=owner};
 }
 public static Probe Read(IntPtr hwnd,uint pid,int x,int y) {
  if(!GetCursorPos(out var p)||p.X!=x||p.Y!=y)throw new InvalidOperationException("Inspector parked cursor moved");
  return At(hwnd,pid,p.X,p.Y);
 }
 public static MoveProof Park(IntPtr hwnd,uint pid,int x,int y) {
  if(!GetCursorPos(out var p))throw new InvalidOperationException("Inspector initial cursor unavailable");
  var target=At(hwnd,pid,x,y);
  if(!SetCursorPos(x,y))throw new InvalidOperationException("Inspector cursor parking failed");
  var after=Read(hwnd,pid,x,y);
  if(after.Hit!=target.Hit)throw new InvalidOperationException("Inspector parking hit changed");
  return new MoveProof{BeforeX=p.X,BeforeY=p.Y,Target=target,After=after};
 }
}
'@
 }
}
function InspectorQa-PointerPeer($Probe){
 return [ordered]@{x=$Probe.X;y=$Probe.Y;hit=$Probe.Hit;root=$Probe.Root;foreground=$Probe.Foreground;pid=$Probe.Pid}
}
function InspectorQa-ParkPointer {
 $own=Inspector-ReadShotFrame;$frame=$own.frame;$h=[IntPtr]$own.ownedHwnd
 # Actual underlying title TextBlock sits in the non-hit-testable branding
 # StackPanel of the pinned 48-DIP titlebar, far from caption buttons.
 $cond=[System.Windows.Automation.AndCondition]::new(
  [System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,'Weave'),
  [System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::Text))
 $titles=@(foreach($e in $script:w.FindAll($Depth,$cond)){Require-Owned $e;if(-not $e.Current.IsOffscreen){Owned-HeldPeerProof $e}})
 Assert-OwnedSafety ($titles.Count -eq 1) 'Actual unique visible noninteractive Inspector parking title'
 $title=$titles[0];$dlg=Inspector-Modal 0;$content=Owned-HeldPeerProof (Find-Id 'ContentScrollViewer' $dlg 0)
 Require-VisibleShotPeer $title $frame;Require-VisibleShotPeer $content $frame
 $scale=$frame.dpi/96.0
 Assert-OwnedSafety ($title.name -ceq 'Weave' -and $title.type -ceq 'ControlType.Text' -and $title.enabled -and $content.enabled -and $title.runtimeId -cne $content.runtimeId -and $content.id -ceq 'ContentScrollViewer' -and $content.type -ceq 'ControlType.Pane' -and
  $title.top+$title.height -le $frame.top+48*$scale -and $title.left+$title.width -le $frame.left+150*$scale -and $title.top+$title.height -lt $content.top) 'Actual safe title outside modal content and caption controls'
 $x=[int][Math]::Floor($title.left+$title.width/2);$y=[int][Math]::Floor($title.top+$title.height/2)
 Assert-OwnedSafety ($x -gt $title.left -and $x -lt $title.left+$title.width -and $y -gt $title.top -and $y -lt $title.top+$title.height) 'Actual strict parking point interior'
 $dpi=[BatchAWindowCapture]::EnterPhysicalPixels();$start=[Diagnostics.Stopwatch]::GetTimestamp()
 try{try{$m=[InspectorQaPointer]::Park($h,[uint32]$script:p.Id,$x,$y)}catch{Assert-OwnedSafety $false 'Actual exact owned Inspector pointer parking denied'}}
 finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
 return [ordered]@{ownedHwnd=$own.ownedHwnd;frame=$frame;title=$title;content=$content;startTick=$start;endTick=[Diagnostics.Stopwatch]::GetTimestamp();before=[ordered]@{x=$m.BeforeX;y=$m.BeforeY};target=(InspectorQa-PointerPeer $m.Target);after=(InspectorQa-PointerPeer $m.After)}
}
function InspectorQa-ReadParked($Parking){
 $h=[IntPtr]$Parking.ownedHwnd;$dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{try{$p=InspectorQa-PointerPeer ([InspectorQaPointer]::Read($h,[uint32]$script:p.Id,$Parking.after.x,$Parking.after.y))}
  catch{Assert-OwnedSafety $false 'Actual owned Inspector parked pointer changed'}
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
 Assert-OwnedSafety (($p|ConvertTo-Json -Compress) -ceq ($Parking.after|ConvertTo-Json -Compress)) 'Actual exact owned Inspector parking identity changed'
 return $p
}
