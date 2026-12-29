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
# Modal pre-read only. Exact same owned scope as Find-OwnedUniqueId, but
# one read per sample: a single shared original six-second lookup budget.
function CameraQa-SampleModal([string]$Id){
 $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,$Id)
 $root=$AE::RootElement
 $ownerCond=[System.Windows.Automation.PropertyCondition]::new($AE::ProcessIdProperty,$script:p.Id)
 $found=@{};$scopes=@($script:w)+@($root.FindAll([System.Windows.Automation.TreeScope]::Children,$ownerCond))
 foreach($scope in $scopes){
  Require-Owned $scope
  foreach($e in $scope.FindAll($Depth,$cond)){
   Require-Owned $e
   $rid=($e.GetRuntimeId() -join ':')
   Assert-OwnedSafety (-not [string]::IsNullOrWhiteSpace($rid)) 'camera modal runtime identity absent'
   $found[$rid]=$e
  }
 }
 Assert-OwnedSafety ($found.Count -le 1) 'ambiguous owned camera modal identity'
 if($found.Count -eq 1){$el=@($found.Values)[0];Require-Owned $el;return $el}
 return $null
}
function CameraQa-ModalSamplePhase($Peer,[string]$Id,[string]$Title,[int]$OwnerPid,$Frame,$State){
 if($null -eq $Peer){if($null -ne $State.runtime){return 'reject'};return 'missing'}
 if($Peer.pid -ne $OwnerPid -or $Peer.id -cne $Id -or $Peer.type -cne 'ControlType.Window' -or
    $Peer.runtimeId -isnot [string] -or [string]::IsNullOrWhiteSpace($Peer.runtimeId) -or $Peer.runtimeId.Length -gt 256 -or
    $Peer.enabled -isnot [bool] -or $Peer.offscreen -isnot [bool]){return 'reject'}
 if($null -ne $State.runtime -and $Peer.runtimeId -cne $State.runtime){return 'reject'}
 if($Peer.name -cne $Title -and ($Peer.name -cne '' -or $State.named)){return 'reject'}
 $State.runtime=$Peer.runtimeId
 if($Peer.name -ceq $Title){$State.named=$true}
 $finite=Actual-HeldRect $Peer
 if($Peer.offscreen){
  # Only initial hidden realization, never a visibility reversal. Rect.Empty
  # sentinel is recognized precisely; arbitrary invalid dimensions fail.
  $empty=([double]::IsPositiveInfinity([double]$Peer.left) -and [double]::IsPositiveInfinity([double]$Peer.top) -and
    [double]::IsNegativeInfinity([double]$Peer.width) -and [double]::IsNegativeInfinity([double]$Peer.height))
  if($State.visible -or (-not $finite -and -not $empty)){return 'reject'}
  return 'unrealized'
 }
 if($Peer.name -cne $Title -or -not $Peer.enabled -or -not $finite -or
    $Peer.left -lt $Frame.left -or $Peer.top -lt $Frame.top -or
    $Peer.left+$Peer.width -gt $Frame.right -or $Peer.top+$Peer.height -gt $Frame.bottom){return 'reject'}
 $State.visible=$true;return 'visible'
}
function CameraQa-SettleModal([string]$Kind,[string]$Label){
 $spec=@{
  'camera-first'=@('camera','CameraQaDialog','Scan QR code');'camera-fresh'=@('camera','CameraQaDialog','Scan QR code');
  'privacy-consent-denied'=@('consent','PrivacyQaConsent','Start the browser privacy lab?');'privacy-consent-granted'=@('consent','PrivacyQaConsent','Start the browser privacy lab?');
  'privacy-browser-held'=@('browser','PrivacyQaBrowser','Browser privacy · Local lab');'privacy-consent-reopened'=@('consent','PrivacyQaConsent','Start the browser privacy lab?')
 }
 Assert-QA ($Mode -ceq 'camera-clipboard-privacy' -and $spec.ContainsKey($Label) -and $spec[$Label][0] -ceq $Kind) 'exact camera modal settlement scope'
 $id=$spec[$Label][1];$title=$spec[$Label][2];$frequency=[Diagnostics.Stopwatch]::Frequency;$start=[Diagnostics.Stopwatch]::GetTimestamp()
 $r=[ordered]@{schema='camera-modal-settle-v41';kind=$Kind;label=$Label;id=$id;title=$title;ownedPid=$script:p.Id;ownedHwnd=[long]$script:heldInitialViewport.ownedHwnd;frequency=$frequency;startTick=$start;endTick=$null;budgetMs=6000;intervalMs=75;minimumSpanMs=150;requiredStable=3;samples=@();first=$null;last=$null;complete=$false;failure='pre-read'}
 $state=@{runtime=$null;named=$false;visible=$false};$stable=0;$stableStart=0;$priorJson=$null;$original=$null;$answer=$null
 try{
  for($i=0;$i -lt 80;$i++){
   $h=Own-Window
   Assert-OwnedSafety ([long]$h -eq $r.ownedHwnd -and [BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'camera modal same owned foreground'
   $dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
   try{
    $frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))
    Assert-OwnedSafety (($frame|ConvertTo-Json -Compress) -ceq ($script:heldInitialViewport.frame|ConvertTo-Json -Compress)) 'camera modal original physical frame'
    $el=CameraQa-SampleModal $id;$peer=if($null -ne $el){Owned-HeldPeerProof $el}else{$null}
   }finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
   Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'camera modal owner after sample'
   $tick=[Diagnostics.Stopwatch]::GetTimestamp()
   $phase=CameraQa-ModalSamplePhase $peer $id $title $script:p.Id $frame $state
   # Read only the expected owned modal. Preserve known exact/empty title and
   # redact any unexpected owned semantic content, even on adverse raw.
   $safe=$null
   if($null -ne $peer){$safe=[ordered]@{};foreach($k in $peer.Keys){$safe[$k]=$peer[$k]};if($safe.name -cne '' -and $safe.name -cne $title){$safe.name='<other>'};if($safe.id -cne $id){$safe.id='<other>'};if($safe.type -cne 'ControlType.Window'){$safe.type='<other>'};if($safe.runtimeId -isnot [string] -or $safe.runtimeId.Length -gt 256 -or [string]::IsNullOrWhiteSpace($safe.runtimeId)){$safe.runtimeId='<invalid>'}}
   $row=[ordered]@{tick=$tick;hwnd=[long]$h;frame=$frame;phase=$phase;peer=$safe};$r.samples+=@($row);if($null -eq $r.first){$r.first=$row};$r.last=$row
   Assert-QA ($phase -cne 'reject') 'actual exact camera/privacy modal realization'
   if(($tick-$start)*1000.0/$frequency -gt 6000){break}
   if($phase -ceq 'visible'){
    $json=$peer|ConvertTo-Json -Depth 9 -Compress
    if($stable -eq 0 -or $json -cne $priorJson){$stable=0;$stableStart=$tick}
    $stable++;$priorJson=$json
    if($stable -ge 3 -and ($tick-$stableStart)*1000.0/$frequency -ge 150){$answer=[ordered]@{element=$el;peer=$peer};$r.complete=$true;$r.failure=$null;break}
   }else{$stable=0;$priorJson=$null}
   $remaining=6000-([Diagnostics.Stopwatch]::GetTimestamp()-$start)*1000.0/$frequency
   if($remaining -lt 75){break};Start-Sleep -Milliseconds 75
  }
  if(-not $r.complete){$r.failure='not-settled';throw 'Actual camera/privacy modal did not settle in original six-second budget'}
  return $answer
 }catch{$original=$_;if($r.failure -ceq 'pre-read'){$r.failure='adverse-pre-read'};throw}
 finally{
  $r.endTick=[Diagnostics.Stopwatch]::GetTimestamp()
  if($r.complete -and ($r.endTick-$start)*1000.0/$frequency -gt 6000){$r.complete=$false;$r.failure='not-settled';$original=$null}
  try{Write-NewUtf8 (Join-Path $EvidenceRoot ('camera-modal-settle-'+$Label+'.json')) ($r|ConvertTo-Json -Depth 16)}catch{if($null -eq $original){throw}}
  if(-not $r.complete -and $null -eq $original){throw 'Actual camera/privacy modal expired before proof publication'}
 }
}
function CameraQa-InitialModal($Initial,[string]$Id,[string]$Title){
 $d=$Initial.element;Require-Owned $d
 Assert-QA ($d.Current.AutomationId -ceq $Id -and $d.Current.ControlType -eq [System.Windows.Automation.ControlType]::Window -and $d.Current.Name -ceq $Title -and -not $d.Current.IsOffscreen) 'actual exact camera/privacy pre-capture modal'
 $now=Owned-HeldPeerProof $d
 Assert-QA (($now|ConvertTo-Json -Depth 9 -Compress) -ceq ($Initial.peer|ConvertTo-Json -Depth 9 -Compress)) 'actual final settled camera modal changed before original peer read'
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
function CameraQa-ModalPeers([string]$Kind,$Initial=$null){
 if($Kind -ceq 'camera'){
  $d=if($null -eq $Initial){CameraQa-Modal CameraQaDialog 'Scan QR code'}else{CameraQa-InitialModal $Initial CameraQaDialog 'Scan QR code'}
  $preview=Find-Id CameraQaPreview $d;$help=Find-Id CameraQaHelp $d;$cancel=Inspector-Button $d 'Cancel' $true
  $p=@(foreach($e in @($d,$preview,$help,$cancel)){Owned-HeldPeerProof $e})
  Assert-QA ($p[1].type -ceq 'ControlType.Image' -and $p[1].name -ceq 'Synthetic camera preview' -and $p[2].type -ceq 'ControlType.Text' -and $p[2].name -ceq 'Point at a subscription or Weave transfer QR code. Images are processed locally, never saved or uploaded.') 'actual complete camera preview/help semantics'
 }elseif($Kind -ceq 'consent'){
  $d=if($null -eq $Initial){CameraQa-Modal PrivacyQaConsent 'Start the browser privacy lab?'}else{CameraQa-InitialModal $Initial PrivacyQaConsent 'Start the browser privacy lab?'}
  $help=CameraQa-VisibleText $d 'HTTPS exit checks contact ipify. WebRTC sends packets to Google / Cloudflare STUN servers and may reveal your direct public address. Fingerprint features are calculated locally, not uploaded. Results apply only to this built-in browser, not your regular browser.'
  $cancel=Inspector-Button $d 'Cancel' $true;$allow=Inspector-Button $d 'Allow this test' $true
  $p=@(foreach($e in @($d,$help,$cancel,$allow)){Owned-HeldPeerProof $e})
 }elseif($Kind -ceq 'browser'){
  $d=if($null -eq $Initial){CameraQa-Modal PrivacyQaBrowser 'Browser privacy · Local lab'}else{CameraQa-InitialModal $Initial PrivacyQaBrowser 'Browser privacy · Local lab'}
  $body=Find-Id PrivacyQaHeldBody $d;$close=Inspector-Button $d 'Close and clear' $true
  $p=@(foreach($e in @($d,$body,$close)){Owned-HeldPeerProof $e})
  Assert-QA ($p[1].type -ceq 'ControlType.Text' -and $p[1].name -ceq 'Synthetic browser creation held') 'actual closed-browser placeholder not a real WebView result'
 }else{throw 'unknown camera/privacy modal kind'}
 CameraQa-InModal $d $p
 if($null -ne $Initial){Assert-QA (($p[0]|ConvertTo-Json -Depth 9 -Compress) -ceq ($Initial.peer|ConvertTo-Json -Depth 9 -Compress)) 'actual settled modal exact before original screenshot'}
 return ,$p
}
function CameraQa-ModalShot([string]$Kind,[string]$Label){
 $initial=CameraQa-SettleModal $Kind $Label
 $before=CameraQa-ModalPeers $Kind $initial;Save-Shot $Label $before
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

