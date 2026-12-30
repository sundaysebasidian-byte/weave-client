# Actual owned route editor/restore/Connect/Apply controls. No real transport.
function DomainQa-Button([string]$Id,[string]$Name,[string]$Page='Nav2',[bool]$PageScroll=$true){
 $e=Find-OwnedUniqueId $Id;$e=Ensure-HeldVisible $e $Id $PageScroll
 $p=Visible-PeerAtProbe $e $Page $false
 Assert-QA ($p.type -ceq 'ControlType.Button' -and $p.name -ceq $Name -and $p.enabled) 'actual exact owned domain action'
 Invoke-Owned $e $Name ([System.Windows.Automation.ControlType]::Button);return $p
}
function DomainQa-OpenEditor {
 Navigate-Owned Nav2
 $e=Find-OwnedUniqueId TypedQaDomainExpander;Require-Owned $e
 Assert-QA ($e.Current.Name -ceq '自订域名 / IP 规则' -and $e.Current.IsEnabled) 'actual exact domain expander identity'
 $pat=$null;Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$pat)) 'actual domain expansion pattern'
 $p=[System.Windows.Automation.ExpandCollapsePattern]$pat
 $before=$p.Current.ExpandCollapseState.ToString()
 if($before -ceq 'Collapsed'){
  $e=Ensure-HeldVisible $e TypedQaDomainExpander $true;Require-Owned $e
  $pat=$null;Assert-QA ($e.Current.Name -ceq '自订域名 / IP 规则' -and $e.Current.IsEnabled -and $e.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$pat)) 'fresh exact expanded control'
  $p=[System.Windows.Automation.ExpandCollapsePattern]$pat
  Assert-QA ($p.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Collapsed) 'no invented expansion state'
  $p.Expand()
 }
 Assert-QA ($p.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded) 'actual domain expanded'
 return [ordered]@{id=$e.Current.AutomationId;pid=$e.Current.ProcessId;runtimeId=($e.GetRuntimeId()-join ':');before=$before;after='Expanded'}
}
function DomainQa-SelectedMode([string]$Name){
 Navigate-Owned Nav0
 $e=Find-OwnedUniqueId TypedQaRoutingMode;$e=Ensure-HeldVisible $e TypedQaRoutingMode $true
 $container=Visible-PeerAtProbe $e Nav0 $false;$sp=$null
 Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern,[ref]$sp)) 'actual routing mode selection'
 $items=@(([System.Windows.Automation.SelectionPattern]$sp).Current.GetSelection())
 Assert-QA ($items.Count -eq 1) 'single actual selected route mode'
 $item=$items[0];Require-Owned $item;$s=$null
 Assert-QA ($item.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$s)) 'actual selected mode item'
 $owner=([System.Windows.Automation.SelectionItemPattern]$s).Current.SelectionContainer;Require-Owned $owner
 $selected=Owned-HeldPeerProof $item;Assert-QA ($selected.name -ceq $Name -and ($owner.GetRuntimeId()-join ':') -ceq $container.runtimeId -and -not $selected.offscreen) 'actual current exact selected routing mode'
 return [ordered]@{container=$container;selected=$selected}
}
function DomainQa-ControlShot([string]$Label,[string]$Id,[string]$Text,[string]$Kind,[bool]$Enabled=$true,[bool]$PageScroll=$true){
 $e=Find-OwnedUniqueId $Id;$e=Ensure-HeldVisible $e $Id $PageScroll
 $p=Visible-PeerAtProbe $e Nav2 $false
 Assert-QA ($p.type -ceq $Kind -and $p.enabled -eq $Enabled) 'actual exact domain control type'
 if($Kind -ceq 'ControlType.Edit'){
  $v=$null;Assert-QA ($e.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$v)) 'actual editor value provider'
  $value=([System.Windows.Automation.ValuePattern]$v).Current.Value
  Assert-QA ((Network-NormalizeText $value) -ceq (Network-NormalizeText $Text)) 'actual exact current editor text'
 }else{Assert-QA ((Canonical-ReviewText $p.name) -ceq (Canonical-ReviewText $Text)) 'actual exact domain status/action name';$value=$null}
 Save-Shot $Label @($p)
 return [ordered]@{label=$Label;peer=$p;value=$value}
}
function DomainQa-RestoreModal($Receipt){
 $d=CameraQa-Modal DomainQaRestoreDialog '恢复已保存规则？'
 $body=CameraQa-VisibleText $d $Receipt.content
 $primary=Inspector-Button $d '恢复已保存文本' $true;$close=Inspector-Button $d '取消' $true
 $peers=@((Owned-HeldPeerProof $d),(Owned-HeldPeerProof $body),(Owned-HeldPeerProof $primary),(Owned-HeldPeerProof $close));CameraQa-InModal $d $peers
 return [ordered]@{peers=$peers;primary=$primary;close=$close}
}
function DomainQa-FocusProof($Clock,$Diagnostic,[string]$Phase) {
 # Read only: retain first/last raw view even if a strict predicate fails.
 $probe=[ordered]@{phase=$Phase;tick=[Diagnostics.Stopwatch]::GetTimestamp();raw=$null;view=$null;focusedRuntimeId=$null;chain=@()}
 $Diagnostic.lastProbe=$probe;$script:activeHeldProbe=[ordered]@{}
 try {
  $e=Find-OwnedUniqueId TypedQaDomainInput 1;Require-Owned $e
  $view=(Read-HeldView $e TypedQaDomainInput $true $Clock 'domainFocus').row;$probe.view=$view
  Assert-QA ($view.peer.id -ceq 'TypedQaDomainInput' -and $view.peer.type -ceq 'ControlType.Edit' -and $view.peer.enabled -and (Actual-HeldRect $view.peer) -and $view.coverage.direction -cin @('Fit','Increment','Decrement','Unrealized')) 'actual same finite owned domain editor viewport'
  $f=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $f
  Assert-QA $f.Current.HasKeyboardFocus 'actual keyboard focus required'
  $first=($f.GetRuntimeId()-join ':');$probe.focusedRuntimeId=$first;$chain=@();$ok=$false
  for($n=0;$n -lt 20 -and $null -ne $f;$n++){
   Require-Owned $f;$p=Owned-HeldPeerProof $f;$chain+=@($p);$probe.chain=$chain
   if($p.runtimeId -ceq $view.peer.runtimeId){$ok=$true;break}
   $f=[System.Windows.Automation.TreeWalker]::RawViewWalker.GetParent($f)
  }
  Assert-QA $ok 'actual product focus must belong to exact owned domain editor or descendant'
  $fit=$view.coverage.direction -ceq 'Fit' -and -not $view.peer.offscreen
  return [ordered]@{view=$view;chain=$chain;actualFocused=$true;focusedRuntimeId=$first;tick=[Diagnostics.Stopwatch]::GetTimestamp();fit=$fit}
 }finally{
  if($script:activeHeldProbe.Contains('domainFocus')){$probe.raw=$script:activeHeldProbe['domainFocus']}
 }
}
function DomainQa-SameFocusIdentity($a,$b) {
 if(-not (Same-HeldIdentity $a.view.peer $b.view.peer) -or -not (Same-HeldIdentity $a.view.pane $b.view.pane) -or
    $a.view.ownedHwnd -ne $b.view.ownedHwnd -or ($a.view.frame|ConvertTo-Json -Compress) -cne ($b.view.frame|ConvertTo-Json -Compress) -or
    $a.focusedRuntimeId -cne $b.focusedRuntimeId -or $a.chain.Count -ne $b.chain.Count){return $false}
 for($i=0;$i -lt $a.chain.Count;$i++){if(-not (Same-HeldIdentity $a.chain[$i] $b.chain[$i])){return $false}}
 return $true
}
function DomainQa-SameFocus($a,$b) {
 return ((DomainQa-SameFocusIdentity $a $b) -and (Same-HeldRow $a.view $b.view) -and
         ($a.chain|ConvertTo-Json -Depth 12 -Compress) -ceq ($b.chain|ConvertTo-Json -Depth 12 -Compress) -and $a.fit -eq $b.fit)
}
function DomainQa-CaptureFocus([string]$Label) {
 # Original actual focus/whole-editor Fit and exact pre/post equality are
 # still required. A bounded read-only pre-settle handles actual layout
 # motion; never scroll, focus, retry a screenshot or repeat the action.
 $clock=[Diagnostics.Stopwatch]::StartNew();$samples=[Collections.Generic.List[object]]::new()
 $d=[ordered]@{label=$Label;frequency=[Diagnostics.Stopwatch]::Frequency;settle=@();before=$null;after=$null;complete=$false;error=$null;lastProbe=$null}
 $stable=0;$stableStart=0;$prior=$null
 try {
  do {
   $current=DomainQa-FocusProof $clock $d 'settle';$samples.Add($current);$d.settle=@($samples.ToArray())
   Assert-QA (DomainQa-SameFocusIdentity $samples[0] $current) 'actual same owned domain editor, pane and keyboard focus chain while layout settles'
   if(-not $current.fit){$stable=0;$stableStart=0}
   elseif($null -ne $prior -and $prior.fit -and (DomainQa-SameFocus $prior $current)){$stable++}
   else{$stable=1;$stableStart=$current.tick}
   $prior=$current
   if($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/$d.frequency -ge 150){break}
   if($samples.Count -ge 20 -or $clock.Elapsed.TotalMilliseconds+75 -gt 1600){break}
   Start-Sleep -Milliseconds 75
  }while($samples.Count -lt 20 -and $clock.Elapsed.TotalMilliseconds -le 1600)
  Assert-QA ($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/$d.frequency -ge 150 -and $clock.Elapsed.TotalMilliseconds -le 1600) 'actual product brought domain editor fully into view'
  $before=DomainQa-FocusProof $clock $d 'before';$d.before=$before
  Assert-QA ($before.fit -and (DomainQa-SameFocus $current $before)) 'actual domain focus/viewport changed before immutable screenshot'
  Save-Shot $Label @($before.view.peer)
  $after=DomainQa-FocusProof $clock $d 'after';$d.after=$after
  Assert-QA ($after.fit -and (DomainQa-SameFocus $before $after)) 'actual focus/viewport unchanged across full frame'
  $d.complete=$true
  return $d
 }catch{$d.error=$_.Exception.GetType().Name;throw}
 finally{
  Write-NewUtf8 (Join-Path $EvidenceRoot ($Label+'-proof.json')) ($d|ConvertTo-Json -Depth 20)
 }
}
function DomainQa-Case {
 $stages=@('initial-save','invalid-save','dirty-connect','restore-decline','restore-stale','restore-accept','unchanged-save','save-active','save-inactive','save-applied-rule','dirty-reconnect')
 $texts=@('DOMAIN-SUFFIX,saved.qa.invalid,DIRECT','IP-CIDR,192.0.2.1/33,DIRECT','IP-CIDR,192.0.2.1/33,DIRECT','IP-CIDR,192.0.2.1/33,DIRECT','IP-CIDR,192.0.2.1/33,DIRECT','DOMAIN-SUFFIX,later.qa.invalid,PROXY','DOMAIN-SUFFIX,saved.qa.invalid,DIRECT','DOMAIN-SUFFIX,active.qa.invalid,PROXY','DOMAIN-SUFFIX,inactive.qa.invalid,DIRECT','DOMAIN-SUFFIX,applied.qa.invalid,PROXY','IP-CIDR,192.0.2.1/33,DIRECT')
 $armed=Read-CaseJson 'domain-recovery-armed' 10;Assert-QA (($armed.stages -join ',') -ceq ($stages -join ',')) 'actual exact domain stage roster'
 $rows=@();$i=0
 foreach($stage in $stages){
  $sig='domain-recovery-'+(++$i)+'-'+$stage
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $before=Read-CaseJson ($sig+'-armed') 10
  Assert-QA ($before.stage -ceq $stage -and $before.ordinal -eq $i -and -not $before.busy) 'actual fresh domain action baseline'
  $mode=$null;if($stage -cin @('save-active','save-inactive','save-applied-rule','dirty-reconnect')){$mode=DomainQa-SelectedMode $(if($before.selected -eq 2){'直连'}else{'规则'})}
  $expander=DomainQa-OpenEditor
  $input=Network-SetInput TypedQaDomainInput $texts[$i-1]
  $action=$null;$modal=$null;$decision=$null;$injected=$null;$focus=$null
  if($stage -ceq 'dirty-connect'){
   Navigate-Owned Nav0;$action=DomainQa-Button TypedQaConnect '连接' Nav0
  }elseif($stage -ceq 'dirty-reconnect'){
   $action=DomainQa-Button DomainQaApply '重新连接并应用' Nav2 $false
  }elseif($stage.StartsWith('restore-',[StringComparison]::Ordinal)){
   $action=DomainQa-Button DomainQaRestore '恢复已保存文本'
   $receipt=Read-CaseJson ($sig+'-modal') 8
   $b=DomainQa-RestoreModal $receipt;Save-Shot ($sig+'-modal') $b.peers;$a=DomainQa-RestoreModal $receipt
   Assert-QA (($b.peers|ConvertTo-Json -Depth 12 -Compress) -ceq ($a.peers|ConvertTo-Json -Depth 12 -Compress)) 'actual stable restore consent body'
   $modal=[ordered]@{label=$sig+'-modal';before=$b.peers;after=$a.peers}
   if($stage -ceq 'restore-stale'){
    Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$injected=Read-CaseJson ($sig+'-injected') 8
    $a=DomainQa-RestoreModal $receipt;Assert-QA (($b.peers|ConvertTo-Json -Depth 12 -Compress) -ceq ($a.peers|ConvertTo-Json -Depth 12 -Compress)) 'actual consent not replaced after draft supersession'
   }
   $choose=if($stage -ceq 'restore-decline'){$a.close}else{$a.primary}
   $decision=Owned-HeldPeerProof $choose
   Invoke-Owned $choose $(if($stage -ceq 'restore-decline'){'取消'}else{'恢复已保存文本'}) ([System.Windows.Automation.ControlType]::Button)
  }else{$action=DomainQa-Button TypedQaDomainSave '检查并保存规则'}
  $state=Read-CaseJson $sig 15
  Assert-QA ($state.stage -ceq $stage -and $state.ordinal -eq $i -and -not $state.busy -and -not $state.restoreOpen -and $state.page -ceq '2' -and $state.expanded -and $state.forbidden -eq 0 -and $state.requests -eq 0) 'actual settled domain editor'
  if($stage -cin @('invalid-save','dirty-connect','restore-accept','dirty-reconnect')){
   $focus=DomainQa-CaptureFocus ($sig+'-focus')
  }
  $feedback=$null;$clear=$null
  if($stage -cne 'restore-decline'){$feedback=UpdateQa-Toast ($sig+'-feedback') $state.message;$clear=UpdateQa-Clear $state.message}
  $editor=DomainQa-ControlShot ($sig+'-editor') TypedQaDomainInput $state.draft 'ControlType.Edit'
  $status=DomainQa-ControlShot ($sig+'-status') DomainQaStatus $state.status 'ControlType.Text'
  $validation=$null;if($state.validationVisible){$validation=DomainQa-ControlShot ($sig+'-validation') DomainQaValidation $state.validation 'ControlType.Text'}
  $restore=DomainQa-ControlShot ($sig+'-restore') DomainQaRestore '恢复已保存文本' 'ControlType.Button' $state.restoreEnabled
  $apply=$null;if($state.applyOpen){$apply=DomainQa-ControlShot ($sig+'-apply') DomainQaApply '重新连接并应用' 'ControlType.Button' $true $false}
  $rows+=@([ordered]@{stage=$stage;ordinal=$i;sig=$sig;mode=$mode;expander=$expander;input=$input;action=$action;modal=$modal;decision=$decision;injected=$injected;focus=$focus;feedback=$feedback;clear=$clear;editor=$editor;status=$status;validation=$validation;restore=$restore;apply=$apply})
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
 }
 $done=Read-CaseJson 'domain-recovery-complete' 10
 Assert-QA ($done.stages -eq $stages.Count -and $done.requests -eq 0 -and $done.forbidden -eq 0 -and $done.traceFailures -eq 0) 'actual completed domain recovery case'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'domain-recovery-checks.json') ([ordered]@{rows=$rows;complete=$done}|ConvertTo-Json -Depth 24)
}
