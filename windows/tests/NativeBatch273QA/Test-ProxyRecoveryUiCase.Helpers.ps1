# Actual owned UIA application interactions, no system proxy, registry, broker,
# real transport or command surface. Modal/physical frames are all retained.
function ProxyQa-PageButton([string]$Id,[string]$Name,[string]$Page){
 $e=Find-OwnedUniqueId $Id;$e=Ensure-HeldVisible $e $Id $true
 $p=Visible-PeerAtProbe $e $Page $false
 Assert-QA ($p.type -ceq 'ControlType.Button' -and $p.enabled -and $p.name -ceq $Name) 'actual exact owned proxy action'
 Invoke-Owned $e $Name ([System.Windows.Automation.ControlType]::Button)
 return $p
}
function ProxyQa-ModalProof($Receipt,[bool]$Pending,$Initial=$null){
 $d=if($null -eq $Initial){CameraQa-Modal ProxyQaDialog 'Windows proxy snapshot'}else{CameraQa-InitialModal $Initial ProxyQaDialog 'Windows proxy snapshot'};$peers=@((Owned-HeldPeerProof $d))
 $fields=[ordered]@{Comparison=$Receipt.comparison;Time=$Receipt.time;Tun=$Receipt.tun;Automatic=$Receipt.automatic;Caveat=$Receipt.caveat;Result=$Receipt.result}
 if($Pending){$fields.Result=[pscustomobject]@{visible=$true;text='Testing local port…'}}
 foreach($k in $fields.Keys){
  $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,('ProxyQa'+$k))
  $all=@(foreach($e in $d.FindAll($Depth,$cond)){Require-Owned $e;if(-not $e.Current.IsOffscreen){$e}})
  $value=$fields[$k]
  if($null -eq $value -or -not $value.visible){Assert-QA ($all.Count -eq 0) 'actual no stale visible snapshot observation';continue}
  Assert-QA ($all.Count -eq 1) 'actual unique visible snapshot text'
  $p=Owned-HeldPeerProof $all[0]
  Assert-QA ($p.type -ceq 'ControlType.Text' -and (Canonical-ReviewText $p.name) -ceq (Canonical-ReviewText $value.text)) 'actual exact visible snapshot field'
  $peers+=@($p)
 }
 $test=$null
 if($Receipt.primary){
  $test=Inspector-Button $d 'Test local proxy port' (-not $Pending -and $Receipt.enabled)
  $peers+=@((Owned-HeldPeerProof $test))
 }else{
  $buttons=@(foreach($e in $d.FindAll($Depth,$allCondition)){Require-Owned $e;if(-not $e.Current.IsOffscreen -and $e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Button -and $e.Current.Name -ceq 'Test local proxy port'){$e}})
  Assert-QA ($buttons.Count -eq 0) 'stale initial observation must not offer test'
 }
 $close=Inspector-Button $d 'Close' $true;$peers+=@((Owned-HeldPeerProof $close))
 CameraQa-InModal $d $peers
 return [ordered]@{peers=$peers;test=$test;close=$close}
}
function ProxyQa-ModalShot([string]$Label,$Receipt,[bool]$Pending=$false){
 $proof=DynamicModal-Capture $Label 'proxy' {
  param($Initial)
  $v=ProxyQa-ModalProof $Receipt $Pending $Initial
  return [ordered]@{snapshot=@($v.peers);close=$v.close}
 }
 return [ordered]@{label=$Label;before=$proof.before;after=$proof.after;pending=$Pending}
}
function ProxyQa-StatusShot([string]$Label,$State,[bool]$Message){
 $ids=if($Message){@('ProxyQaStatus','TypedQaMessage')}else{@('ProxyQaStatus')}
 $peers=@(foreach($id in $ids){
  $e=Find-OwnedUniqueId $id;Require-Owned $e;$p=Owned-HeldPeerProof $e
  $expected=if($id -ceq 'ProxyQaStatus'){$State.status}else{$State.message}
  Assert-QA ($p.name -ceq $expected -and $p.type -ceq 'ControlType.Text') 'actual exact visible recovery status/feedback'
  Require-VisibleShotPeer $p $script:heldInitialViewport.frame;$p
 })
 Save-Shot $Label $peers
 $after=@(foreach($id in $ids){Owned-HeldPeerProof (Find-OwnedUniqueId $id)})
 Assert-QA (($peers|ConvertTo-Json -Depth 12 -Compress) -ceq ($after|ConvertTo-Json -Depth 12 -Compress)) 'actual stable recovery feedback'
 return [ordered]@{label=$Label;before=$peers;after=$after}
}
function ProxyQa-JournalProof($Initial=$null){
    $d=if($null -eq $Initial){CameraQa-Modal ProxyQaJournalDialog 'Connection events'}else{CameraQa-InitialModal $Initial ProxyQaJournalDialog 'Connection events'}
    $list=Find-Id ProxyQaJournalRows $d;Require-Owned $list
    $items=@(foreach($e in $list.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::ListItem -and -not $e.Current.IsOffscreen){$e}})
    Assert-QA ($items.Count -ge 1) 'actual visible ordered session-event rows'
    $first=$items[0]
    $p=@(foreach($e in $first.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen -and $e.Current.Name -cmatch '^\d{2}:\d{2}:\d{2}    Core stopped\. System proxy recovery failed; check Windows Settings\.$'){Owned-HeldPeerProof $e}})
    Assert-QA ($p.Count -eq 1) 'actual unique visible journal failure row'
    $closeJournal=Inspector-Button $d 'Close' $true
    $peers=@((Owned-HeldPeerProof $d),(Owned-HeldPeerProof $first),$p[0],(Owned-HeldPeerProof $closeJournal))
    CameraQa-InModal $d $peers
    return [ordered]@{peers=$peers;close=$closeJournal}
}
function ProxyQa-Case {
 $snapshot=$Mode -ceq 'proxy-snapshot'
 $stages=if($snapshot){@('live','read-stale','revision','replacement','close-pending')}else{@('local-retry','broker-retry','both-fail','foreign','unconfirmed','unexpected')}
 $armed=Read-CaseJson 'proxy-armed' 12
 Assert-QA ($armed.mode -ceq $Mode -and ($armed.stages -join ',') -ceq ($stages -join ',')) 'actual exact proxy stage roster'
 $rows=@();$i=0
 foreach($stage in $stages){
  $sig='proxy-'+(++$i)+'-'+$stage
  if($snapshot){Navigate-Owned Nav4}else{Navigate-Owned Nav0}
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $a=Read-CaseJson ($sig+'-armed') 8
  Assert-QA ($a.stage -ceq $stage -and $a.ordinal -eq $i -and $a.connected -and -not $a.preview -and $a.port -eq 1) 'actual owned synthetic proxy generation'
  $action=$null;$opened=$null;$held=$null;$test=$null;$during=$null;$injected=$null;$final=$null;$close=$null;$status=$null;$journal=$null
  if($snapshot){
   $action=ProxyQa-PageButton CheckWindowsProxy 'Check Windows proxy' Nav4
   if($stage -ceq 'read-stale'){
    $held=Read-CaseJson ($sig+'-held') 6
    Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$injected=Read-CaseJson ($sig+'-injected') 6
   }
   $q=Read-CaseJson ($sig+'-opened') 8
   $opened=ProxyQa-ModalShot ($sig+'-opened') $q
   $view=ProxyQa-ModalProof $q $false
   if($stage -cne 'read-stale'){
    $test=Owned-HeldPeerProof $view.test
    Invoke-Owned $view.test 'Test local proxy port' ([System.Windows.Automation.ControlType]::Button)
    if($stage -ceq 'live'){
     $f=Read-CaseJson ($sig+'-probe-drained') 8;$final=ProxyQa-ModalShot ($sig+'-result') $f
     $view=ProxyQa-ModalProof $f $false
    }else{
     $held=Read-CaseJson ($sig+'-held') 8;$during=ProxyQa-ModalShot ($sig+'-pending') $q $true
     if($stage -cin @('revision','replacement')){
      Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$injected=Read-CaseJson ($sig+'-injected') 8
      $f=Read-CaseJson ($sig+'-retired') 8;$null=Read-CaseJson ($sig+'-probe-drained') 8
      $final=ProxyQa-ModalShot ($sig+'-retired') $f;$view=ProxyQa-ModalProof $f $false
     }else{$view=ProxyQa-ModalProof $q $true}
    }
   }
   $close=Owned-HeldPeerProof $view.close
   Invoke-Owned $view.close 'Close' ([System.Windows.Automation.ControlType]::Button)
   $null=Read-CaseJson ($sig+'-closed') 8
  }elseif($stage -ceq 'unexpected'){
   Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject')
  }else{$action=ProxyQa-PageButton ProxyQaConnect 'Disconnect' Nav0}
  $state=Read-CaseJson $sig 12
  Assert-QA ($state.stage -ceq $stage -and $state.ordinal -eq $i -and -not $state.modalOpen -and $state.probeCleared -and $state.requests -eq 0 -and $state.forbidden -eq 0) 'actual settled proxy state'
  if(-not $snapshot){
   $status=ProxyQa-StatusShot ($sig+'-status') $state ($stage -cne 'unexpected')
   if($stage -ceq 'unexpected'){
    Navigate-Owned Nav3
    $open=ProxyQa-PageButton OpenSessionEvents 'Session events' Nav3
    $proof=DynamicModal-Capture ($sig+'-journal') 'journal' {
     param($Initial)
     $v=ProxyQa-JournalProof $Initial
     return [ordered]@{snapshot=@($v.peers);close=$v.close}
    }
    $journal=[ordered]@{open=$open;label=$sig+'-journal';peers=$proof.before;after=$proof.after}
    Invoke-Owned $proof.close 'Close' ([System.Windows.Automation.ControlType]::Button)
    $clock=[Diagnostics.Stopwatch]::StartNew()
    do{$visible=@(foreach($e in $script:w.FindAll($Depth,[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,'ProxyQaJournalDialog'))){Require-Owned $e;if(-not $e.Current.IsOffscreen){$e}});if($visible.Count){Start-Sleep -Milliseconds 60}}while($visible.Count -and $clock.ElapsedMilliseconds -lt 1800)
    Assert-QA ($visible.Count -eq 0) 'actual journal closed'
   }
  }
  $rows+=@([ordered]@{stage=$stage;ordinal=$i;sig=$sig;action=$action;opened=$opened;held=$held;test=$test;during=$during;injected=$injected;final=$final;close=$close;status=$status;journal=$journal})
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
 }
 $done=Read-CaseJson 'proxy-complete' 10
 Assert-QA ($done.mode -ceq $Mode -and $done.stages -eq $stages.Count -and $done.requests -eq 0 -and $done.forbidden -eq 0 -and $done.traceFailures -eq 0) 'actual complete proxy QA with closed boundaries'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'proxy-recovery-checks.json') ([ordered]@{mode=$Mode;rows=$rows;complete=$done}|ConvertTo-Json -Depth 24)
}
