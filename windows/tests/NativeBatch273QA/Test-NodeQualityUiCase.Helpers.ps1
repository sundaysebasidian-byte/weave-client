# Only owned isolated hosted UIA/physical input. No product/system/network
# commands, real clipboard or actual core; never directly invoke an app handler.
function NodeQa-Visible([string]$Id,[string]$Page='Nav1',[bool]$ContextMenuClearance=$false){
 $e=Find-OwnedUniqueId $Id;$e=Ensure-HeldVisible $e $Id $true $ContextMenuClearance
 return [ordered]@{element=$e;peer=(Visible-PeerAtProbe $e $Page $false)}
}
function NodeQa-Button([string]$Id,[string]$Name){
 $r=NodeQa-Visible $Id;Assert-QA ($r.peer.name -ceq $Name -and $r.peer.enabled -and $r.peer.type -ceq 'ControlType.Button') 'actual exact owned node button'
 Invoke-Owned $r.element $Name ([System.Windows.Automation.ControlType]::Button)
 return $r.peer
}
# V38 exact seven original gestures app visual proof: external native ownership and exact
# current managed row remain mandatory; app topmost proof and passive actual
# pointer receipts replace the *failed* external proxy HitTest in this target.
function NodeQa-VisualInt($Value){return ($Value -is [int] -or $Value -is [long] -or $Value -is [uint32] -or $Value -is [uint64])}
function NodeQa-VisualSchema($Value,[string[]]$Keys){
 Assert-OwnedSafety ($null -ne $Value -and @($Value.PSObject.Properties.Name).Count -eq $Keys.Count -and @($Keys|Where-Object{$_ -cnotin $Value.PSObject.Properties.Name}).Count -eq 0) 'exact bounded app visual proof schema'
}
function NodeQa-ExactGesture([string]$Mode,[int]$Ordinal,[string]$Id,[string]$Kind,[string]$Modifier){
 $rows=@(if($Mode -ceq 'node-quality-selection'){@('7|TypedQa-bad|Left|None')}elseif($Mode -ceq 'node-selection-intent'){@('2|NodeQaRow-fixed-chain|Right|None','3|TypedQa-bad|Left|Ctrl','3|TypedQa-local|Left|Shift','4|NodeQaRow-fixed-chain|Left|None','6|NodeQaRow-fixed-main|Right|None','6|NodeQaRow-fixed-chain|Right|None')}else{throw 'exact two original node QA modes only'})
 Assert-OwnedSafety ($Ordinal -ge 1 -and $Ordinal -le $rows.Count) 'exact original node physical ordinal'
 $r=$rows[$Ordinal-1].Split('|')
 Assert-OwnedSafety ($Id -ceq $r[1] -and $Kind -ceq $r[2] -and $Modifier -ceq $r[3]) 'no arbitrary row/button/modifier physical action'
 return [ordered]@{caseId=('typed-'+$Mode+'-zh-compact');stage=[int]$r[0];ordinal=$Ordinal;tag=$Id;kind=$Kind;modifier=$Modifier;signature=('node-hit-'+$Ordinal)}
}
function NodeQa-ReadVisualProof($Gesture,[string]$Suffix){
 Assert-OwnedSafety ($Suffix -cin @('neutral','neutral-settled','before','after-park','arm','pressed','released','events')) 'exact isolated app visual receipt suffix'
 $name=$Gesture.signature+'-'+$Suffix
 $null=Read-CaseJson $name 2
 $path=Canonical-RunnerPath (Join-Path $CaseRoot ($name+'.json'))
 [byte[]]$raw=Read-BoundedRaw $path 65536
 $p=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String -ErrorAction Stop
 return [ordered]@{receipt=$p;sha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant()}
}
function NodeQa-FreshVisualManaged($El,$Row,$Gesture){
 Require-Owned $El;$now=Owned-HeldPeerProof $El
 Assert-OwnedSafety ((Same-HeldIdentity $Row $now) -and -not $now.offscreen -and $now.enabled -and $now.id -ceq $Gesture.tag -and $now.type -ceq 'ControlType.ListItem' -and $El.Current.ControlType.Id -eq 50007) 'actual same current exact owned target ListItem'
 Require-SameShotAnchor $Row $now;Require-VisibleShotPeer $now $script:heldInitialViewport.frame
 return $now
}
function NodeQa-VerifyKnownSubject($v,$Gesture,$Ready){
 $want=if($Gesture.tag -ceq 'TypedQa-bad'){'QA Bad'}elseif($Gesture.tag -ceq 'TypedQa-local'){'QA Local'}else{'QA Good'}
 $records=@($Ready.durable.records|Where-Object {$_.Name -ceq $want})
 Assert-OwnedSafety ($records.Count -eq 1 -and $records[0].Id -ceq $v.recordId) 'actual exact app proof record ID from original durable raw fixture'
 if($Gesture.tag.StartsWith('NodeQaRow-',[StringComparison]::Ordinal)){
  $name=$Gesture.tag.Substring('NodeQaRow-'.Length);$nodes=@($records[0].nodes|Where-Object {$_.Name -ceq $name})
  Assert-OwnedSafety ($nodes.Count -eq 1 -and $nodes[0].Id -ceq $v.nodeId) 'actual exact app proof node ID from original durable raw fixture'
 }
}
function NodeQa-ValidateBox($b){
 NodeQa-VisualSchema $b @('left','top','right','bottom')
 foreach($k in @('left','top','right','bottom')){Assert-OwnedSafety ((NodeQa-VisualInt $b.$k) -and $b.$k -ge [int]::MinValue -and $b.$k -le [int]::MaxValue) 'actual finite integer physical box'}
 Assert-OwnedSafety ($b.left -lt $b.right -and $b.top -lt $b.bottom) 'actual nonempty physical box'
}
function NodeQa-BoxSame($a,$b){
 if($null -eq $a -or $null -eq $b){return ($null -eq $a -and $null -eq $b)}
 return ($a.left -eq $b.left -and $a.top -eq $b.top -and $a.right -eq $b.right -and $a.bottom -eq $b.bottom)
}
function NodeQa-ExternalBox($Row){
 return [ordered]@{left=[int][Math]::Round([double]$Row.left,[MidpointRounding]::ToEven);top=[int][Math]::Round([double]$Row.top,[MidpointRounding]::ToEven);right=[int][Math]::Round([double]($Row.left+$Row.width),[MidpointRounding]::ToEven);bottom=[int][Math]::Round([double]($Row.top+$Row.height),[MidpointRounding]::ToEven)}
}
function NodeQa-PopupFocusSame($a,$b){return ($a.focusKind -cne 'invalid' -and $a.focusKind -ceq $b.focusKind -and $a.focusToken -ceq $b.focusToken)}
function NodeQa-PopupStable($a,$b){
 return ($null -ne $a -and $a.allowed -and $b.allowed -and (NodeQa-PopupFocusSame $a $b) -and (NodeQa-BoxSame $a.target $b.target) -and $a.parkX -eq $b.parkX -and $a.parkY -eq $b.parkY -and $a.popupCount -eq $b.popupCount -and $a.popupToken -ceq $b.popupToken -and (NodeQa-BoxSame $a.visualBounds $b.visualBounds) -and (NodeQa-BoxSame $a.peerBounds $b.peerBounds) -and (NodeQa-BoxSame $a.unionBounds $b.unionBounds))
}
function NodeQa-ValidatePopupGuard($g,$target,[int]$parkX,[int]$parkY,[switch]$NeutralMoveOnly){
 NodeQa-VisualSchema $g @('schema','phase','allowed','popupCount','focusKind','focusToken','focusInTarget','target','parkX','parkY','popupToken','childType','observedType','popupRoot','childRoot','popupOpen','childOpen','childLoaded','childVisible','hitTestVisible','tabStop','lightDismiss','contentString','peerType','peerFocusable','peerHasFocus','visualBounds','peerBounds','unionBounds','errorHResult')
 Assert-OwnedSafety ($g.schema -ceq 'qa-owned-node-popup-guard-v40' -and $g.allowed -is [bool] -and (NodeQa-VisualInt $g.popupCount) -and $g.popupCount -ge -1 -and $g.popupCount -le 16 -and $g.focusKind -cin @('none','root-content','invalid') -and $g.focusInTarget -is [bool] -and (NodeQa-VisualInt $g.parkX) -and (NodeQa-VisualInt $g.parkY) -and $g.parkX -eq $parkX -and $g.parkY -eq $parkY -and $g.childType -cin @('None','NoChild','Other','ForeignRoot','ToolTip') -and $g.peerType -cin @('None','Other','ToolTip')) 'actual popup schema and owned point'
 Assert-OwnedSafety (($g.focusKind -ceq 'root-content' -and $g.focusToken -is [string] -and $g.focusToken -cmatch '^[0-9a-f]{32}$') -or ($g.focusKind -cne 'root-content' -and $null -eq $g.focusToken -and -not $g.focusInTarget)) 'actual bounded exact focus owner'
 Assert-OwnedSafety ($null -eq $g.popupToken -or ($g.popupToken -is [string] -and $g.popupToken -cmatch '^[0-9a-f]{32}$')) 'actual popup identity token'
 Assert-OwnedSafety ($null -eq $g.observedType -or ($g.observedType -is [string] -and $g.observedType.Length -ge 1 -and $g.observedType.Length -le 160)) 'actual bounded same-root observed CLR type; never name-only admission'
 $bools=@('popupRoot','childRoot','popupOpen','childOpen','childLoaded','childVisible','hitTestVisible','tabStop','lightDismiss','contentString','peerFocusable','peerHasFocus')
 foreach($k in $bools){Assert-OwnedSafety ($null -eq $g.$k -or $g.$k -is [bool]) 'actual nullable popup Boolean'}
 Assert-OwnedSafety ($null -eq $g.errorHResult -or (NodeQa-VisualInt $g.errorHResult)) 'actual nullable popup failure HRESULT'
 NodeQa-ValidateBox $g.target;Assert-OwnedSafety (NodeQa-BoxSame $g.target $target) 'actual exact entire target row screen box'
 foreach($k in @('visualBounds','peerBounds','unionBounds')){if($null -ne $g.$k){NodeQa-ValidateBox $g.$k}}
 $ok=$false;$phase='no-popups'
 if($g.focusKind -cne 'invalid' -and $null -eq $g.errorHResult){
  if($g.popupCount -eq 0){
   $ok=$g.childType -ceq 'None' -and $null -eq $g.observedType -and $g.peerType -ceq 'None' -and $null -eq $g.popupToken -and $null -eq $g.visualBounds -and $null -eq $g.peerBounds -and $null -eq $g.unionBounds -and @($bools|Where-Object {$null -ne $g.$_}).Count -eq 0
  }elseif($g.popupCount -eq 1 -and $g.childType -ceq 'ToolTip' -and $g.observedType -ceq 'Microsoft.UI.Xaml.Controls.ToolTip' -and $g.peerType -ceq 'ToolTip' -and $null -ne $g.popupToken -and $g.popupRoot -eq $true -and $g.childRoot -eq $true -and $g.popupOpen -eq $true -and $g.childOpen -eq $true -and $g.childLoaded -eq $true -and $g.childVisible -eq $true -and $g.hitTestVisible -eq $false -and $g.tabStop -eq $false -and $g.lightDismiss -eq $false -and $g.contentString -eq $true -and $g.peerFocusable -eq $false -and $g.peerHasFocus -eq $false -and $null -ne $g.visualBounds -and $null -ne $g.peerBounds -and $null -ne $g.unionBounds){
   $a=$g.visualBounds;$b=$g.peerBounds;$u=$g.unionBounds
   $agrees=@(@('left','top','right','bottom')|Where-Object {[Math]::Abs([long]$a.$_-[long]$b.$_) -gt 2}).Count -eq 0
   $sameExtent=[Math]::Abs(([long]$a.right-$a.left)-([long]$b.right-$b.left)) -le 2 -and [Math]::Abs(([long]$a.bottom-$a.top)-([long]$b.bottom-$b.top)) -le 2
   $ok=($agrees -or ($NeutralMoveOnly.IsPresent -and $sameExtent)) -and $u.left -eq [Math]::Min($a.left,$b.left) -and $u.top -eq [Math]::Min($a.top,$b.top) -and $u.right -eq [Math]::Max($a.right,$b.right) -and $u.bottom -eq [Math]::Max($a.bottom,$b.bottom) -and ($u.right -lt $target.left -or $u.left -gt $target.right -or $u.bottom -lt $target.top -or $u.top -gt $target.bottom) -and ($parkX -lt $u.left -or $parkX -gt $u.right -or $parkY -lt $u.top -or $parkY -gt $u.bottom)
   $phase=if($agrees){'known-safe-tooltip'}else{'known-safe-tooltip-neutral-move-only'}
  }
 }
 Assert-OwnedSafety ($g.allowed -eq $ok -and $(if($ok){$g.phase -ceq $phase}else{$g.phase -cmatch '^(focus|popup-(query|count|root|child|interactivity|visual-bounds|peer|peer-bounds|geometry-agreement|overlap)|popup-exception-(focus|popup-(query|count|root|child|interactivity|visual-bounds|peer|peer-bounds|geometry-agreement|overlap)))$'})) 'actual independently recomputed nonblocking tooltip guard, no arbitrary popup'
 return $ok
}
function NodeQa-ValidateAppVisualHit($Proof,$Row,[long]$Hwnd,[int]$X,[int]$Y,$Gesture,$Ready,$Neutral){
 NodeQa-VisualSchema $Proof @('schema','caseId','stage','ordinal','tag','kind','modifier','ownerToken','phase','errorHResult','proved','sameCurrentReference','popupGuard','evidence')
 Assert-OwnedSafety ($Proof.schema -ceq 'qa-owned-app-visual-hit-v40' -and $Proof.caseId -ceq $Gesture.caseId -and (NodeQa-VisualInt $Proof.stage) -and $Proof.stage -eq $Gesture.stage -and (NodeQa-VisualInt $Proof.ordinal) -and $Proof.ordinal -eq $Gesture.ordinal -and $Proof.tag -ceq $Gesture.tag -and $Proof.kind -ceq $Gesture.kind -and $Proof.modifier -ceq $Gesture.modifier -and $Proof.ownerToken -is [string] -and $Proof.ownerToken -cmatch '^[0-9a-f]{32}$' -and $Proof.phase -ceq 'matched' -and $null -eq $Proof.errorHResult -and $Proof.proved -is [bool] -and $Proof.proved -and $Proof.sameCurrentReference -is [bool] -and $Proof.sameCurrentReference) 'actual current app-owned topmost proof not established'
 $v=$Proof.evidence
 NodeQa-VisualSchema $v @('recordId','nodeId','pid','hwnd','scale','left','top','right','bottom','x','y','localX','localY','rowX','rowY','rowWidth','rowHeight','visualDepth','tick','frequency')
 Assert-OwnedSafety ($v.recordId -is [string] -and $v.recordId.Length -ge 1 -and $v.recordId.Length -le 128) 'actual exact synthetic current record identity'
 Assert-OwnedSafety ($(if($Gesture.tag.StartsWith('NodeQaRow-',[StringComparison]::Ordinal)){$v.nodeId -is [string] -and $v.nodeId.Length -ge 1 -and $v.nodeId.Length -le 128}else{$null -eq $v.nodeId})) 'actual exact node identity or management row only'
 NodeQa-VerifyKnownSubject $v $Gesture $Ready
 foreach($k in @('pid','hwnd','left','top','right','bottom','x','y','visualDepth','tick','frequency')){Assert-OwnedSafety (NodeQa-VisualInt $v.$k) 'actual app visual integer field'}
 foreach($k in @('scale','localX','localY','rowX','rowY','rowWidth','rowHeight')){Assert-OwnedSafety (Actual-HeldNumber $v.$k) 'actual app visual finite geometry'}
 Assert-OwnedSafety ($v.pid -eq $script:p.Id -and $v.hwnd -eq $Hwnd -and $v.scale -gt 0 -and $v.rowWidth -gt 0 -and $v.rowHeight -gt 0 -and $v.x -eq $X -and $v.y -eq $Y -and $v.visualDepth -ge 0 -and $v.visualDepth -lt 16 -and $v.frequency -eq [Diagnostics.Stopwatch]::Frequency -and $v.tick -gt 0 -and $v.tick -le [Diagnostics.Stopwatch]::GetTimestamp()) 'actual app visual owned coordinates, depth and stopwatch'
 Assert-OwnedSafety ($v.left -eq [Math]::Round([double]$Row.left,[MidpointRounding]::ToEven) -and $v.top -eq [Math]::Round([double]$Row.top,[MidpointRounding]::ToEven) -and $v.right -eq [Math]::Round([double]($Row.left+$Row.width),[MidpointRounding]::ToEven) -and $v.bottom -eq [Math]::Round([double]($Row.top+$Row.height),[MidpointRounding]::ToEven) -and $X -gt $v.left -and $X -lt $v.right -and $Y -gt $v.top -and $Y -lt $v.bottom -and $v.localX -gt $v.rowX -and $v.localX -lt ($v.rowX+$v.rowWidth) -and $v.localY -gt $v.rowY -and $v.localY -lt ($v.rowY+$v.rowHeight)) 'actual same app/UIA rounded physical rectangle and strict interior'
 Assert-OwnedSafety ((NodeQa-ValidatePopupGuard $Proof.popupGuard (NodeQa-ExternalBox $Row) $Neutral.parkX $Neutral.parkY) -and $Proof.popupGuard.focusKind -ceq $Neutral.focusKind -and $Proof.popupGuard.focusToken -ceq $Neutral.focusToken) 'actual unchanged focus and independently safe popup before physical input'
}
function NodeQa-ValidateSingleEvent($Event,$AfterPark,$Gesture,[string]$Which){
 $keys=@('Kind','PointerId','Mouse','Left','Right','Ctrl','Shift','Alt','X','Y','Tick','SourceDepth','SameCurrentRow','Valid')
 NodeQa-VisualSchema $Event $keys
 foreach($k in @('PointerId','X','Y','Tick','SourceDepth')){Assert-OwnedSafety (NodeQa-VisualInt $Event.$k) 'actual app pointer numeric event'}
 foreach($k in @('Mouse','Left','Right','Ctrl','Shift','Alt','SameCurrentRow','Valid')){Assert-OwnedSafety ($Event.$k -is [bool]) 'actual app pointer event Boolean'}
 $v=$AfterPark.evidence;$right=$Which -ceq 'pressed' -and $Gesture.kind -ceq 'Right';$left=$Which -ceq 'pressed' -and $Gesture.kind -ceq 'Left'
 Assert-OwnedSafety ($Event.Kind -ceq $Which -and $Event.PointerId -gt 0 -and $Event.X -eq $v.x -and $Event.Y -eq $v.y -and $Event.SourceDepth -ge 0 -and $Event.SourceDepth -lt 16 -and $Event.Mouse -and $Event.Left -eq $left -and $Event.Right -eq $right -and $Event.Ctrl -eq ($Gesture.modifier -ceq 'Ctrl') -and $Event.Shift -eq ($Gesture.modifier -ceq 'Shift') -and -not $Event.Alt -and $Event.SameCurrentRow -and $Event.Valid) 'actual exact owned row/coordinate/device/button/modifier routed event'
}
function NodeQa-ValidateCheckpoint($Proof,$AfterPark,$Gesture,[string]$Which){
 NodeQa-VisualSchema $Proof @('schema','caseId','stage','ordinal','ownerToken','frequency','eventRow','popupGuard')
 Assert-OwnedSafety ($Proof.schema -ceq 'qa-owned-app-visual-checkpoint-v40' -and $Proof.caseId -ceq $Gesture.caseId -and (NodeQa-VisualInt $Proof.stage) -and $Proof.stage -eq $Gesture.stage -and (NodeQa-VisualInt $Proof.ordinal) -and $Proof.ordinal -eq $Gesture.ordinal -and $Proof.ownerToken -ceq $AfterPark.ownerToken -and (NodeQa-VisualInt $Proof.frequency) -and $Proof.frequency -eq $AfterPark.evidence.frequency) 'actual exact per-gesture routed checkpoint'
 if($Which -ceq 'pressed'){
  $a=$AfterPark.popupGuard;$b=$Proof.popupGuard
  Assert-OwnedSafety ((NodeQa-ValidatePopupGuard $b $a.target $a.parkX $a.parkY) -and ((NodeQa-PopupFocusSame $a $b) -or $b.focusInTarget)) 'actual press popup safe and focus unchanged or exact owned target'
 }else{Assert-OwnedSafety ($null -eq $Proof.popupGuard) 'release retains original event-only semantics'}
 NodeQa-ValidateSingleEvent $Proof.eventRow $AfterPark $Gesture $Which
}
function NodeQa-ValidateVisualEventPair($Proof,$AfterPark,$Physical,$Gesture,$Press,$Release,$Journal){
 NodeQa-VisualSchema $Proof @('schema','caseId','ordinal','ownerToken','pid','hwnd','stage','detached','detachConfirmed','complete','unsafeObserved','firstFailure','failureHResult','postReleaseTerminalEvents','frequency','endTick','events','lastPopupGuard')
 $v=$AfterPark.evidence
 Assert-OwnedSafety ($Proof.schema -ceq 'qa-owned-app-visual-events-v40' -and $Proof.caseId -ceq $Gesture.caseId -and (NodeQa-VisualInt $Proof.ordinal) -and $Proof.ordinal -eq $Gesture.ordinal -and $Proof.ownerToken -ceq $AfterPark.ownerToken -and (NodeQa-VisualInt $Proof.pid) -and $Proof.pid -eq $Physical.ownedPid -and (NodeQa-VisualInt $Proof.hwnd) -and $Proof.hwnd -eq $Physical.ownedHwnd -and (NodeQa-VisualInt $Proof.stage) -and $Proof.stage -eq $Gesture.stage -and $Proof.detached -is [bool] -and $Proof.detached -and $Proof.detachConfirmed -is [bool] -and $Proof.detachConfirmed -and $Proof.complete -is [bool] -and $Proof.complete -and $Proof.unsafeObserved -is [bool] -and -not $Proof.unsafeObserved -and $null -eq $Proof.firstFailure -and $null -eq $Proof.failureHResult -and (NodeQa-VisualInt $Proof.postReleaseTerminalEvents) -and $Proof.postReleaseTerminalEvents -ge 0 -and $Proof.postReleaseTerminalEvents -le 4 -and (NodeQa-VisualInt $Proof.frequency) -and $Proof.frequency -eq $v.frequency -and (NodeQa-VisualInt $Proof.endTick) -and $Proof.events -is [array] -and $Proof.events.Count -eq 2) 'actual complete passive event observation/detach'
 Assert-OwnedSafety (($Proof.lastPopupGuard|ConvertTo-Json -Depth 12 -Compress) -ceq ($Press.popupGuard|ConvertTo-Json -Depth 12 -Compress)) 'actual final exact immutable pressed popup guard'
 $p=$Proof.events[0];$u=$Proof.events[1]
 NodeQa-ValidateSingleEvent $p $AfterPark $Gesture 'pressed';NodeQa-ValidateSingleEvent $u $AfterPark $Gesture 'released'
 Assert-OwnedSafety ((($p|ConvertTo-Json -Depth 6 -Compress) -ceq ($Press.eventRow|ConvertTo-Json -Depth 6 -Compress)) -and (($u|ConvertTo-Json -Depth 6 -Compress) -ceq ($Release.eventRow|ConvertTo-Json -Depth 6 -Compress))) 'actual immutable checkpoint events exactly match final journal'
 Assert-OwnedSafety ($p.PointerId -eq $u.PointerId -and $v.tick -le $Physical.down.tick -and $Physical.down.tick -le $p.Tick -and $p.Tick -le $Journal.pressedReadTick -and $Journal.pressedReadTick -le $Physical.up.tick -and $Physical.up.tick -le $u.Tick -and $u.Tick -le $Journal.releasedReadTick -and $Journal.releasedReadTick -le $Journal.finishRequestTick -and $Journal.finishRequestTick -le $Proof.endTick -and $Proof.endTick -le $Journal.finishReadTick -and $p.Tick -lt $u.Tick -and (($Physical.down.tick-$v.tick)*1000.0/$v.frequency) -le 500 -and (($p.Tick-$v.tick)*1000.0/$v.frequency) -le 500 -and (($Proof.endTick-$v.tick)*1000.0/$v.frequency) -le 1000) 'actual original physical down/up and app checkpoint chronology'
 if($Gesture.modifier -cne 'None'){Assert-OwnedSafety ($Journal.releasedReadTick -le $Physical.modifierUp.tick) 'actual modifier remains held until routed release checkpoint'}
}

# Neutral move only, before the unchanged original full-root no-popup
# proof/physical gesture. The preparation cannot authorize a button or key.
function NodeQa-NeutralEvidence($v,$g,$ready,[long]$h){
 NodeQa-VisualSchema $v @('recordId','nodeId','pid','hwnd','scale','titleX','titleY','titleWidth','titleHeight','x','y','localX','localY','topmost','popupCount','tick','frequency')
 NodeQa-VerifyKnownSubject $v $g $ready
 foreach($k in @('pid','hwnd','x','y','popupCount','tick','frequency')){Assert-OwnedSafety (NodeQa-VisualInt $v.$k) 'actual neutral integer fields'}
 foreach($k in @('scale','titleX','titleY','titleWidth','titleHeight','localX','localY')){Assert-OwnedSafety (Actual-HeldNumber $v.$k) 'actual finite neutral title geometry'}
 $frame=$script:heldInitialViewport.frame
 Assert-OwnedSafety ($v.pid -eq $script:p.Id -and $v.hwnd -eq $h -and $v.scale -gt 0 -and $v.titleWidth -ge 64 -and [Math]::Abs($v.titleHeight-48) -le 1 -and $v.topmost -cin @('TitleBarContent','AppTitleBar') -and $v.popupCount -ge 0 -and $v.popupCount -le 16 -and $v.tick -gt 0 -and $v.frequency -eq [Diagnostics.Stopwatch]::Frequency -and $v.localX -gt $v.titleX+16 -and $v.localX -lt $v.titleX+32 -and $v.localY -gt $v.titleY+8 -and $v.localY -lt ($v.titleY+$v.titleHeight-8) -and $v.x -gt $frame.left -and $v.x -lt ($frame.left+80*$v.scale) -and $v.y -gt $frame.top -and $v.y -lt ($frame.top+49*$v.scale)) 'actual exact noninteractive owned left title point; never caption or arbitrary location'
}
function NodeQa-NeutralSame($a,$b){
 foreach($k in @('recordId','nodeId','pid','hwnd','scale','titleX','titleY','titleWidth','titleHeight','x','y','localX','localY','topmost','frequency')){Assert-OwnedSafety ($a.$k -ceq $b.$k) 'same exact app neutral owner/geometry'}
}
function NodeQa-NeutralReadCursor {
 $p=[ReviewQaPointer28+POINT]::new()
 $read=[ReviewQaPointer28]::GetCursorPos([ref]$p);$keys=ReviewQa-PhysicalKeys
 Assert-OwnedSafety ($read -and -not $keys.left -and -not $keys.right -and -not $keys.ctrl -and -not $keys.shift -and -not $keys.alt) 'actual clean cursor/buttons before neutral movement'
 return [ordered]@{x=$p.X;y=$p.Y;read=$read;keys=$keys}
}
function NodeQa-PendingNeutralPopup($g,$childToken){
 return (-not $g.allowed -and $g.phase -ceq 'popup-interactivity' -and $g.popupCount -eq 1 -and $g.focusKind -cne 'invalid' -and
  $g.childType -ceq 'ToolTip' -and $g.observedType -ceq 'Microsoft.UI.Xaml.Controls.ToolTip' -and $g.popupToken -cmatch '^[0-9a-f]{32}$' -and $childToken -cmatch '^[0-9a-f]{32}$' -and
  $g.popupRoot -eq $true -and $g.childRoot -eq $true -and $g.popupOpen -eq $true -and $g.childOpen -eq $true -and $g.childLoaded -eq $false -and
  $g.childVisible -eq $true -and $g.hitTestVisible -eq $false -and $g.tabStop -eq $false -and $g.lightDismiss -eq $false -and $g.contentString -eq $true -and
  $g.peerType -ceq 'None' -and $null -eq $g.peerFocusable -and $null -eq $g.peerHasFocus -and $null -eq $g.visualBounds -and $null -eq $g.peerBounds -and $null -eq $g.unionBounds -and $null -eq $g.errorHResult)
}
function NodeQa-ClosingNeutralPopup($g,$childToken){
 return (-not $g.allowed -and $g.phase -ceq 'popup-interactivity' -and $g.popupCount -eq 1 -and $g.focusKind -cne 'invalid' -and
  $g.childType -ceq 'ToolTip' -and $g.observedType -ceq 'Microsoft.UI.Xaml.Controls.ToolTip' -and $g.popupToken -cmatch '^[0-9a-f]{32}$' -and $childToken -cmatch '^[0-9a-f]{32}$' -and
  $g.popupRoot -eq $true -and $g.childRoot -eq $true -and $g.popupOpen -eq $true -and $g.childOpen -eq $false -and $g.childLoaded -eq $true -and
  $g.childVisible -eq $true -and $g.hitTestVisible -eq $false -and $g.tabStop -eq $false -and $g.lightDismiss -eq $false -and $g.contentString -eq $true -and
  $g.peerType -ceq 'None' -and $null -eq $g.peerFocusable -and $null -eq $g.peerHasFocus -and $null -eq $g.visualBounds -and $null -eq $g.peerBounds -and $null -eq $g.unionBounds -and $null -eq $g.errorHResult)
}
function NodeQa-QuietObserve($state,$g,$child,$firstPopup,$firstChild,[long]$tick){
 if($g.popupCount -eq 0){
  if(-not $g.allowed -or $null -ne $g.popupToken -or $null -ne $child){return $false}
  $state.cleared=$true
  if($null -ne $state.pendingPopup){$state.pendingRetired=$true}
  if($state.zero -eq 0){$state.zero=$tick}
  return $true
 }
 $state.zero=0L
 $closing=NodeQa-ClosingNeutralPopup $g $child
 if(-not $state.cleared){
  if($null -eq $firstPopup -or $null -eq $firstChild -or $g.popupToken -cne $firstPopup -or $child -cne $firstChild){return $false}
  if($closing){$state.oldClosing=$true;return $true}
  return (-not $state.oldClosing -and $g.allowed)
 }
 if($state.pendingRetired -or (-not $closing -and -not (NodeQa-PendingNeutralPopup $g $child)) -or ($state.pendingClosing -and -not $closing)){return $false}
 if($null -eq $state.pendingPopup){
  if($g.popupToken -ceq $firstPopup -or $child -ceq $firstChild){return $false}
  $state.pendingPopup=$g.popupToken;$state.pendingChild=$child
 }
 if($g.popupToken -cne $state.pendingPopup -or $child -cne $state.pendingChild){return $false}
 if($closing){$state.pendingClosing=$true}
 return $true
}
function NodeQa-VerifyPassiveNeutral($p,$g,$ready,[long]$h,$target,$n){
 $v=$p.passive
 NodeQa-VisualSchema $v @('attempted','startTick','endTick','frequency','samples')
 Assert-OwnedSafety ($v.attempted -is [bool] -and (NodeQa-VisualInt $v.startTick) -and (NodeQa-VisualInt $v.endTick) -and (NodeQa-VisualInt $v.frequency) -and
  $v.frequency -eq $p.evidence.frequency -and $n.requestTick -le $v.startTick -and $v.startTick -le $v.endTick -and $v.endTick -le $n.readTick -and
  $v.samples -is [array] -and $v.samples.Count -ge 1 -and $v.samples.Count -le 21) 'actual bounded passive pre-input neutral readiness'
 $first=$v.samples[0];$lastTick=$v.startTick
 for($i=0;$i -lt $v.samples.Count;$i++){
  $s=$v.samples[$i];NodeQa-VisualSchema $s @('evidence','popupGuard','childToken')
  $q=$s.evidence;$guard=$s.popupGuard
  NodeQa-NeutralEvidence $q $g $ready $h;NodeQa-NeutralSame $first.evidence $q
  $allowed=NodeQa-ValidatePopupGuard $guard $target $q.x $q.y -NeutralMoveOnly
  Assert-OwnedSafety ($lastTick -le $q.tick -and $q.tick -le $v.endTick -and $q.popupCount -eq $guard.popupCount -and
   (NodeQa-PopupFocusSame $first.popupGuard $guard) -and $first.popupGuard.focusInTarget -eq $guard.focusInTarget -and
   ($null -eq $s.childToken -or ($s.childToken -is [string] -and $s.childToken -cmatch '^[0-9a-f]{32}$'))) 'actual passive same subject/root/focus and chronological receipt'
  if($i -eq 0){
   Assert-OwnedSafety ($v.attempted -eq (-not $allowed -and (NodeQa-PendingNeutralPopup $guard $s.childToken))) 'only exact previously observed unloaded ToolTip allows passive retry'
  }
  if($v.attempted){
   Assert-OwnedSafety ((($q.tick-$v.startTick)*1000.0/$v.frequency) -le 1000) 'existing IPC passive bound'
   $same=$guard.popupCount -eq 1 -and $guard.popupToken -ceq $first.popupGuard.popupToken -and $s.childToken -ceq $first.childToken
   $retired=$guard.popupCount -eq 0 -and $null -eq $guard.popupToken -and $null -eq $s.childToken
   if($i -eq $v.samples.Count-1){Assert-OwnedSafety ($allowed -and ($same -or $retired)) 'same tooltip becomes genuinely safe or retires before movement'}
   else{Assert-OwnedSafety ($same -and -not $allowed -and (NodeQa-PendingNeutralPopup $guard $s.childToken)) 'only exact same unloaded popup while waiting'}
  }else{Assert-OwnedSafety ($v.samples.Count -eq 1 -and $allowed -and (($guard.popupCount -eq 0 -and $null -eq $s.childToken) -or ($guard.popupCount -eq 1 -and $null -ne $s.childToken))) 'no retry for originally ready or unrelated popup'}
  $lastTick=$q.tick
 }
 $last=$v.samples[-1];Assert-OwnedSafety (($last.evidence|ConvertTo-Json -Depth 12 -Compress) -ceq ($p.evidence|ConvertTo-Json -Depth 12 -Compress) -and
  ($last.popupGuard|ConvertTo-Json -Depth 12 -Compress) -ceq ($p.popupGuard|ConvertTo-Json -Depth 12 -Compress)) 'exact passive final original neutral proof'
}
function NodeQa-VerifyNeutralSettlement($p,$z,$g,$ready,[long]$h,$target,$n){
 $a=$p.evidence
 NodeQa-VisualSchema $z @('schema','caseId','stage','ordinal','ownerToken','phase','errorHResult','complete','moveOnly','physicalInputAuthorized','handlersArmed','startTick','endTick','frequency','samples','popupGuard','evidence')
 Assert-OwnedSafety ($z.schema -ceq 'qa-owned-node-neutral-settled-v40' -and $z.caseId -ceq $g.caseId -and (NodeQa-VisualInt $z.stage) -and $z.stage -eq $g.stage -and (NodeQa-VisualInt $z.ordinal) -and $z.ordinal -eq $g.ordinal -and $z.ownerToken -ceq $p.ownerToken -and $z.phase -ceq 'neutral-settled' -and $null -eq $z.errorHResult -and $z.complete -is [bool] -and $z.complete -and $z.moveOnly -is [bool] -and $z.moveOnly -and $z.physicalInputAuthorized -is [bool] -and -not $z.physicalInputAuthorized -and $z.handlersArmed -is [bool] -and -not $z.handlersArmed -and (NodeQa-VisualInt $z.frequency) -and $z.frequency -eq $a.frequency -and (NodeQa-VisualInt $z.startTick) -and (NodeQa-VisualInt $z.endTick) -and $n.settleRequestTick -le $z.startTick -and $z.startTick -le $z.endTick -and $z.endTick -le $n.settleReadTick -and $z.samples -is [array] -and $z.samples.Count -ge 3 -and $z.samples.Count -le 32) 'actual bounded neutral settlement only; no physical authorization'
 $b=$z.evidence;NodeQa-NeutralEvidence $b $g $ready $h;NodeQa-NeutralSame $a $b
 $stable=0;$stableStart=0L;$prev=$z.startTick;$priorPopup=$null
 $expectQuiet=$g.caseId -ceq "typed-node-selection-intent-zh-compact" -and $g.stage -eq 2 -and $g.ordinal -eq 1;$quiet=[ordered]@{cleared=($a.popupCount -eq 0);pendingPopup=$null;pendingChild=$null;pendingRetired=$false;oldClosing=$false;pendingClosing=$false;zero=0L};$firstChild=$p.passive.samples[-1].childToken
 for($i=0;$i -lt $z.samples.Count;$i++){
  $r=$z.samples[$i];$fields=if($expectQuiet){@('tick','popupCount','popupGuard','childToken')}else{@('tick','popupCount','popupGuard')};NodeQa-VisualSchema $r $fields
  Assert-OwnedSafety ((NodeQa-VisualInt $r.tick) -and (NodeQa-VisualInt $r.popupCount) -and $r.popupCount -ge 0 -and $r.popupCount -le 16 -and $prev -le $r.tick -and $r.tick -le $z.endTick -and (($r.tick-$z.startTick)*1000.0/$z.frequency) -le 1500) 'actual chronological bounded neutral popup samples'
  $allowed=NodeQa-ValidatePopupGuard $r.popupGuard $target $a.x $a.y
  Assert-OwnedSafety ($r.popupCount -eq $r.popupGuard.popupCount -and (NodeQa-PopupFocusSame $p.popupGuard $r.popupGuard)) 'actual same neutral owned focus and popup count'
  if($expectQuiet){
   Assert-OwnedSafety ($null -eq $r.childToken -or ($r.childToken -is [string] -and $r.childToken -cmatch '^[0-9a-f]{32}$')) 'exact owned quiet popup child identity'
   Assert-OwnedSafety (NodeQa-QuietObserve $quiet $r.popupGuard $r.childToken $p.popupGuard.popupToken $firstChild $r.tick) 'actual same-token known passive transient only; loaded/open/foreign/reopened popup denied'
  }
  if($allowed){if($stable -eq 0 -or -not(NodeQa-PopupStable $priorPopup $r.popupGuard)){$stableStart=$r.tick;$stable=0};$stable++}else{$stable=0}
  $priorPopup=$r.popupGuard
  $eligible=$stable -ge 3 -and (($r.tick-$stableStart)*1000.0/$z.frequency) -ge 150 -and (-not $expectQuiet -or ($r.popupCount -eq 0 -and $quiet.zero -gt 0 -and (($r.tick-$quiet.zero)*1000.0/$z.frequency) -ge 750))
  Assert-OwnedSafety ($eligible -eq ($i -eq $z.samples.Count-1)) 'actual stop at first stable safe-popup group'
  $prev=$r.tick
 }
 Assert-OwnedSafety ((NodeQa-ValidatePopupGuard $z.popupGuard $target $a.x $a.y) -and $b.popupCount -eq $z.popupGuard.popupCount -and $b.tick -eq $prev -and ($z.popupGuard|ConvertTo-Json -Depth 12 -Compress) -ceq ($priorPopup|ConvertTo-Json -Depth 12 -Compress)) 'actual neutral settlement final exact proven safe popup'
}
function NodeQa-PrepareNeutral($g,$ready,[long]$h,$journal,$Row){
 $n=[ordered]@{schema='node-neutral-driver-v40';requestTick=$null;readTick=$null;sha256=$null;moveCount=0;moveTick=$null;moveSucceeded=$null;cursorBefore=$null;nativeBefore=$null;afterMove=$null;settleRequestTick=$null;settleReadTick=$null;settledSHA256=$null;afterSettle=$null;complete=$false}
 $journal.neutral=$n
 $sig=$g.signature+'-neutral';$n.requestTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
 $prepRead=NodeQa-ReadVisualProof $g 'neutral';$n.sha256=$prepRead.sha256;$n.readTick=[Diagnostics.Stopwatch]::GetTimestamp();$p=$prepRead.receipt
 NodeQa-VisualSchema $p @('schema','caseId','stage','ordinal','ownerToken','phase','errorHResult','proved','moveOnly','physicalInputAuthorized','handlersArmed','popupGuard','evidence','passive')
 Assert-OwnedSafety ($p.schema -ceq 'qa-owned-node-neutral-prep-v51' -and $p.caseId -ceq $g.caseId -and (NodeQa-VisualInt $p.stage) -and $p.stage -eq $g.stage -and (NodeQa-VisualInt $p.ordinal) -and $p.ordinal -eq $g.ordinal -and $p.ownerToken -cmatch '^[0-9a-f]{32}$' -and $p.phase -ceq 'neutral-matched' -and $null -eq $p.errorHResult -and $p.proved -is [bool] -and $p.proved -and $p.moveOnly -is [bool] -and $p.moveOnly -and $p.physicalInputAuthorized -is [bool] -and -not $p.physicalInputAuthorized -and $p.handlersArmed -is [bool] -and -not $p.handlersArmed) 'actual neutral move-only positive proof'
 $a=$p.evidence;NodeQa-NeutralEvidence $a $g $ready $h
 $target=NodeQa-ExternalBox $Row
 NodeQa-VerifyPassiveNeutral $p $g $ready $h $target $n
 Assert-OwnedSafety ((NodeQa-ValidatePopupGuard $p.popupGuard $target $a.x $a.y -NeutralMoveOnly) -and $p.popupGuard.popupCount -eq $a.popupCount) 'actual safe neutral move-only popup/focus proof'
 Assert-OwnedSafety ($n.requestTick -le $a.tick -and $a.tick -le $n.readTick) 'neutral app receipt after exact request'
 $n.nativeBefore=[ReviewQaPointer28]::At([int]$a.x,[int]$a.y)
 Assert-OwnedSafety ($n.nativeBefore.pid -eq $script:p.Id -and $n.nativeBefore.root -eq $h -and $n.nativeBefore.foreground -eq $h -and $n.nativeBefore.hit -gt 0 -and $n.nativeBefore.x -eq $a.x -and $n.nativeBefore.y -eq $a.y) 'actual neutral native owner before move'
 $n.cursorBefore=NodeQa-NeutralReadCursor
 if($p.popupGuard.phase -ceq 'known-safe-tooltip-neutral-move-only'){
  Assert-OwnedSafety ($n.cursorBefore.x -ne $a.x -or $n.cursorBefore.y -ne $a.y) 'actual disagreeing tooltip bounds only authorize a genuine neutral cursor move'
 }
 Assert-OwnedSafety (([Diagnostics.Stopwatch]::GetTimestamp()-$a.tick)*1000.0/$a.frequency -le 500) 'actual fresh neutral app proof before any movement'
 if($n.cursorBefore.x -ne $a.x -or $n.cursorBefore.y -ne $a.y){
  $n.moveCount=1;$n.moveTick=[Diagnostics.Stopwatch]::GetTimestamp()
  $n.moveSucceeded=[ReviewQaPointer28]::SetCursorPos([int]$a.x,[int]$a.y)
  Assert-OwnedSafety $n.moveSucceeded 'actual once-only neutral cursor move (no click)'
 }
 $n.afterMove=ReviewQa-PhysicalState $a.x $a.y;ReviewQa-RequirePhysicalState $n.afterMove $a.x $a.y $h $script:p.Id $false $false $false $false
 $sig=$g.signature+'-neutral-settled';$n.settleRequestTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
 $last=NodeQa-ReadVisualProof $g 'neutral-settled';$n.settledSHA256=$last.sha256;$n.settleReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$z=$last.receipt
 NodeQa-VerifyNeutralSettlement $p $z $g $ready $h $target $n
 $n.afterSettle=ReviewQa-PhysicalState $a.x $a.y;ReviewQa-RequirePhysicalState $n.afterSettle $a.x $a.y $h $script:p.Id $false $false $false $false
 $n.complete=$true
 return [ordered]@{ownerToken=$p.ownerToken;recordId=$a.recordId;nodeId=$a.nodeId;endTick=$z.endTick;parkX=$a.x;parkY=$a.y;focusKind=$z.popupGuard.focusKind;focusToken=$z.popupGuard.focusToken}
}

function NodeQa-Physical([string]$Id,[string]$Kind='Left',[string]$Modifier='None'){
 if($Kind -cnotin @('Left','Right') -or $Modifier -cnotin @('None','Ctrl','Shift')){throw 'closed physical input scope'}
 $script:nodeQaPhysicalOrdinal++;$ordinal=$script:nodeQaPhysicalOrdinal
 $g=NodeQa-ExactGesture $Mode $ordinal $Id $Kind $Modifier
 $j=[ordered]@{schema='node-native-input-v28';ordinal=$ordinal;phase='locate';completed=$false;failurePhase=$null;kind=$Kind;modifier=$Modifier;ownedPid=$script:p.Id;ownedHwnd=$null;row=$null;nativeHit=$null;peerHit=$null;initial=$null;modifierDown=$null;down=$null;up=$null;modifierUp=$null;action=$null;cleanup=$null}
 $pressed=$false;$key=$false;$dpi=$null;$primary=$null;$hitJournal=$null
 $vk=if($Modifier -ceq 'Ctrl'){17}elseif($Modifier -ceq 'Shift'){16}else{0};$right=$Kind -ceq 'Right';$button=if($right){2}else{1}
 try{
  $r=NodeQa-Visible $Id Nav1 $right;$row=$r.peer
  Assert-QA ($row.enabled -and $row.type -ceq 'ControlType.ListItem') 'actual owned clickable row'
  $j.row=$row;$x=[int]($row.left+$row.width/2);$y=[int]($row.top+$row.height/2)
  $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'actual exact owned node foreground root'
  $j.ownedHwnd=[long]$h
  ReviewQa-EnsurePhysicalInput;Add-Type -AssemblyName WindowsBase
  $dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
  $j.phase='hit';$j.nativeHit=[ReviewQaPointer28]::At($x,$y)
  Assert-OwnedSafety ($j.nativeHit.pid -eq $script:p.Id -and $j.nativeHit.root -eq [long]$h -and $j.nativeHit.foreground -eq [long]$h) 'actual node input root/pid/foreground'
  Assert-OwnedSafety ($j.nativeHit.hit -gt 0 -and $row.id -ceq $g.tag) 'exact owned target app visual only'
  $hitJournal=[ordered]@{schema='node-app-visual-hit-driver-v50';caseId=$g.caseId;stage=$g.stage;ordinal=$ordinal;driverFrequency=[Diagnostics.Stopwatch]::Frequency;ownedPid=$script:p.Id;ownedHwnd=[long]$h;x=$x;y=$y;nativeBefore=$j.nativeHit;managedBefore=$null;beforeRequestTick=$null;beforeSHA256=$null;beforeReadTick=$null;nativeAfterPark=$null;managedAfterPark=$null;afterParkRequestTick=$null;afterParkSHA256=$null;afterParkReadTick=$null;managedAtArm=$null;armPhysicalState=$null;armRequestTick=$null;armSHA256=$null;armReadTick=$null;pressedSHA256=$null;pressedReadTick=$null;releasedSHA256=$null;releasedReadTick=$null;finishRequestTick=$null;eventsSHA256=$null;finishReadTick=$null;neutral=$null;phase='before';beforeInputProved=$false;completed=$false}
  $ready=Read-CaseJson 'ready' 2;Assert-OwnedSafety ((NodeQa-VisualInt $ready.frequency) -and $ready.frequency -eq $hitJournal.driverFrequency) 'actual readiness exact stopwatch frequency'
  $j.phase='neutral';$hitJournal.phase='neutral'
  $neutral=NodeQa-PrepareNeutral $g $ready ([long]$h) $hitJournal $row
  # The original physical-target proof begins AFTER non-click preparation.
  $j.phase='hit';$hitJournal.phase='before'
  $j.nativeHit=[ReviewQaPointer28]::At($x,$y)
  Assert-OwnedSafety ($j.nativeHit.pid -eq $script:p.Id -and $j.nativeHit.root -eq [long]$h -and $j.nativeHit.foreground -eq [long]$h -and $j.nativeHit.hit -gt 0) 'actual fresh original target native owner after neutral preparation'
  $hitJournal.nativeBefore=$j.nativeHit
  $hitJournal.managedBefore=NodeQa-FreshVisualManaged $r.element $row $g
  $sig=$g.signature+'-before';$hitJournal.beforeRequestTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $beforeRead=NodeQa-ReadVisualProof $g 'before';$hitJournal.beforeSHA256=$beforeRead.sha256;$hitJournal.beforeReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$appBefore=$beforeRead.receipt
  NodeQa-ValidateAppVisualHit $appBefore $row ([long]$h) $x $y $g $ready $neutral
  Assert-OwnedSafety ($hitJournal.beforeRequestTick -le $appBefore.evidence.tick -and $appBefore.evidence.tick -le $hitJournal.beforeReadTick) 'actual current proof after exact request'
  Assert-OwnedSafety ($neutral.ownerToken -ceq $appBefore.ownerToken -and $neutral.recordId -ceq $appBefore.evidence.recordId -and $neutral.nodeId -ceq $appBefore.evidence.nodeId -and $neutral.endTick -le $hitJournal.beforeRequestTick) 'actual same target current subject after neutral move-only proof'
  $j.phase='initial'
  Assert-OwnedSafety ([ReviewQaPointer28]::SetCursorPos($x,$y)) 'actual node physical pointer placement'
  $actual=[ReviewQaPointer28+POINT]::new();$read=[ReviewQaPointer28]::GetCursorPos([ref]$actual)
  $j.initial=[ordered]@{x=$actual.X;y=$actual.Y;read=$read;left=[ReviewQaPointer28]::Held(1);right=[ReviewQaPointer28]::Held(2);ctrl=[ReviewQaPointer28]::Held(17);shift=[ReviewQaPointer28]::Held(16);alt=[ReviewQaPointer28]::Held(18)}
  Assert-OwnedSafety ($read -and $actual.X -eq $x -and $actual.Y -eq $y -and -not $j.initial.left -and -not $j.initial.right -and -not $j.initial.ctrl -and -not $j.initial.shift -and -not $j.initial.alt) 'actual fresh node pointer/modifier state'
  $j.phase='hit-after-park';$hitJournal.phase='after-park'
  $sig=$g.signature+'-after-park';$hitJournal.afterParkRequestTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $afterRead=NodeQa-ReadVisualProof $g 'after-park';$hitJournal.afterParkSHA256=$afterRead.sha256;$hitJournal.afterParkReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$appAfter=$afterRead.receipt
  NodeQa-ValidateAppVisualHit $appAfter $row ([long]$h) $x $y $g $ready $neutral
  $a=$appBefore.evidence;$b=$appAfter.evidence
  Assert-OwnedSafety ($appBefore.ownerToken -ceq $appAfter.ownerToken -and $a.recordId -ceq $b.recordId -and $a.nodeId -ceq $b.nodeId -and $a.tick -le $hitJournal.beforeReadTick -and $hitJournal.beforeReadTick -le $hitJournal.afterParkRequestTick -and $hitJournal.afterParkRequestTick -le $b.tick -and $b.tick -le $hitJournal.afterParkReadTick -and (($b.tick-$a.tick)*1000.0/$b.frequency) -le 500) 'actual same fresh app visual owner/record lease'
  foreach($k in @('pid','hwnd','scale','left','top','right','bottom','x','y','localX','localY','rowX','rowY','rowWidth','rowHeight','frequency')){Assert-OwnedSafety ($a.$k -eq $b.$k) 'actual same current app visual rectangle/root/point'}
  $hitJournal.managedAfterPark=NodeQa-FreshVisualManaged $r.element $row $g
  $hitJournal.nativeAfterPark=[ReviewQaPointer28]::At($x,$y)
  foreach($k in @('x','y','hit','root','foreground','pid')){Assert-OwnedSafety ($hitJournal.nativeAfterPark.$k -eq $j.nativeHit.$k) 'actual same original owned native hit after pointer park'}
  $hitJournal.phase='modifier-preparation'
  foreach($suffix in @('arm','pressed','released','events')){Assert-OwnedSafety (-not(Test-Path -LiteralPath (Join-Path $CaseRoot ($g.signature+'-'+$suffix+'.json')))) 'no stale final arm or routed receipt before preparation'}
  $start=[Diagnostics.Stopwatch]::GetTimestamp()
  if($vk){
   $j.phase='modifier-down';$tick=[Diagnostics.Stopwatch]::GetTimestamp();$n=[ReviewQaPointer28]::Key($vk,$false);$key=$n -eq 1
   $j.modifierDown=[ordered]@{vk=$vk;tick=$tick;inputCount=$n;held=$false}
   Assert-OwnedSafety ($key) 'actual node modifier-down SendInput count'
   $clock=[Diagnostics.Stopwatch]::StartNew();do{$held=[ReviewQaPointer28]::Held($vk);if(-not $held){Start-Sleep -Milliseconds 5}}while(-not $held -and $clock.ElapsedMilliseconds -lt 100)
   $j.modifierDown.held=$held;Assert-OwnedSafety ($held) 'actual owned modifier held'
  }
  # Finish all potentially slow external UIA and keyboard preparation before
  # the final fresh app arm. No additional modifier, click, scroll or focus.
  $j.phase='arm';$hitJournal.phase='arm'
  $hitJournal.managedAtArm=NodeQa-FreshVisualManaged $r.element $row $g
  $hitJournal.armPhysicalState=ReviewQa-PhysicalState $x $y
  ReviewQa-RequirePhysicalState $hitJournal.armPhysicalState $x $y ([long]$h) $script:p.Id $false $false ($vk -eq 17) ($vk -eq 16)
  foreach($k in @('x','y','hit','root','foreground','pid')){Assert-OwnedSafety ($hitJournal.armPhysicalState.native.$k -eq $j.nativeHit.$k) 'actual exact same native target before final arm'}
  foreach($suffix in @('arm','pressed','released','events')){Assert-OwnedSafety (-not(Test-Path -LiteralPath (Join-Path $CaseRoot ($g.signature+'-'+$suffix+'.json')))) 'no stale final arm or routed receipt before arm'}
  $sig=$g.signature+'-arm';$hitJournal.armRequestTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-OwnedSafety ($hitJournal.afterParkReadTick -le $hitJournal.armRequestTick -and (($hitJournal.armRequestTick-$b.tick)*1000.0/$b.frequency) -le 1000) 'actual bounded preparation before one final arm'
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $armRead=NodeQa-ReadVisualProof $g 'arm';$hitJournal.armSHA256=$armRead.sha256;$hitJournal.armReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$appArm=$armRead.receipt
  NodeQa-ValidateAppVisualHit $appArm $row ([long]$h) $x $y $g $ready $neutral
  $c=$appArm.evidence
  Assert-OwnedSafety ($appArm.ownerToken -ceq $appAfter.ownerToken -and $b.recordId -ceq $c.recordId -and $b.nodeId -ceq $c.nodeId -and $hitJournal.afterParkReadTick -le $hitJournal.armRequestTick -and $hitJournal.armRequestTick -le $c.tick -and $c.tick -le $hitJournal.armReadTick -and (($c.tick-$b.tick)*1000.0/$c.frequency) -le 1000) 'actual same bounded fresh final app arm'
  foreach($k in @('pid','hwnd','scale','left','top','right','bottom','x','y','localX','localY','rowX','rowY','rowWidth','rowHeight','frequency')){Assert-OwnedSafety ($b.$k -eq $c.$k) 'actual same original current app visual rectangle/root/point at final arm'}
  if($vk){Assert-OwnedSafety ($j.modifierDown.tick -le $hitJournal.armRequestTick) 'actual already verified original modifier before final arm'}
  $hitJournal.beforeInputProved=$true;$hitJournal.phase='before-input'
  $j.peerHit=[ordered]@{proofKind='app-visual-v40';id=$row.id;runtimeId=$row.runtimeId;pid=$script:p.Id;hwnd=[long]$h;x=$x;y=$y;visualDepth=$c.visualDepth;ownerToken=$appArm.ownerToken}
  $j.phase='down';$j.down=[ordered]@{tick=$null;inputCount=$null;held=$false;state=$null}
  foreach($suffix in @('pressed','released','events')){Assert-OwnedSafety (-not(Test-Path -LiteralPath (Join-Path $CaseRoot ($g.signature+'-'+$suffix+'.json')))) 'no stale routed physical receipt before original down'}
  $j.down.state=ReviewQa-PhysicalState $x $y;ReviewQa-RequirePhysicalState $j.down.state $x $y ([long]$h) $script:p.Id $false $false ($vk -eq 17) ($vk -eq 16)
  $tick=[Diagnostics.Stopwatch]::GetTimestamp();Assert-OwnedSafety ($hitJournal.beforeInputProved -and $hitJournal.armReadTick -le $tick -and (($tick-$c.tick)*1000.0/$c.frequency) -le 500) 'actual fresh app visual lease before real physical down';$j.down.tick=$tick;$n=[ReviewQaPointer28]::Down($right);$pressed=$n -eq 1;$j.down.inputCount=$n
  Assert-OwnedSafety ($pressed) 'actual node button-down SendInput count'
  $clock=[Diagnostics.Stopwatch]::StartNew();do{$held=[ReviewQaPointer28]::Held($button);if(-not $held){Start-Sleep -Milliseconds 5}}while(-not $held -and $clock.ElapsedMilliseconds -lt 100)
  $j.down.held=$held;Assert-OwnedSafety ($held) 'actual node button held';Start-Sleep -Milliseconds 50
  $j.phase='pressed-checkpoint';$hitJournal.phase='pressed-checkpoint'
  $pressRead=NodeQa-ReadVisualProof $g 'pressed';$hitJournal.pressedSHA256=$pressRead.sha256;$hitJournal.pressedReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$press=$pressRead.receipt
  NodeQa-ValidateCheckpoint $press $appArm $g 'pressed'
  Assert-OwnedSafety ($j.down.tick -le $press.eventRow.Tick -and $press.eventRow.Tick -le $hitJournal.pressedReadTick -and (($hitJournal.pressedReadTick-$c.tick)*1000.0/$c.frequency) -lt 1000) 'actual routed press before physical release'
  $j.phase='up';$j.up=[ordered]@{tick=$null;inputCount=$null;released=$false;state=$null;keysAfter=$null}
  $j.up.state=ReviewQa-PhysicalState $x $y;ReviewQa-RequirePhysicalState $j.up.state $x $y ([long]$h) $script:p.Id (-not $right) $right ($vk -eq 17) ($vk -eq 16)
  $tick=[Diagnostics.Stopwatch]::GetTimestamp();$j.up.tick=$tick;$n=[ReviewQaPointer28]::Up($right);$j.up.inputCount=$n
  Assert-OwnedSafety ($n -eq 1) 'actual node button-up SendInput count'
  $clock=[Diagnostics.Stopwatch]::StartNew();do{$released=-not [ReviewQaPointer28]::Held($button);if(-not $released){Start-Sleep -Milliseconds 5}}while(-not $released -and $clock.ElapsedMilliseconds -lt 100)
  $j.up.released=$released;$j.up.keysAfter=ReviewQa-PhysicalKeys;if($released){$pressed=$false};Assert-OwnedSafety ($released -and -not $j.up.keysAfter.left -and -not $j.up.keysAfter.right -and $j.up.keysAfter.ctrl -eq ($vk -eq 17) -and $j.up.keysAfter.shift -eq ($vk -eq 16) -and -not $j.up.keysAfter.alt) 'actual node button released and expected modifier preserved'
  $j.phase='released-checkpoint';$hitJournal.phase='released-checkpoint'
  $releaseRead=NodeQa-ReadVisualProof $g 'released';$hitJournal.releasedSHA256=$releaseRead.sha256;$hitJournal.releasedReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$release=$releaseRead.receipt
  NodeQa-ValidateCheckpoint $release $appArm $g 'released'
  Assert-OwnedSafety ($j.up.tick -le $release.eventRow.Tick -and $release.eventRow.Tick -le $hitJournal.releasedReadTick -and $release.eventRow.PointerId -eq $press.eventRow.PointerId -and (($hitJournal.releasedReadTick-$c.tick)*1000.0/$c.frequency) -lt 1000) 'actual routed release before modifier cleanup'
  if($vk){
   $j.phase='modifier-up';$tick=[Diagnostics.Stopwatch]::GetTimestamp();$n=[ReviewQaPointer28]::Key($vk,$true)
   $j.modifierUp=[ordered]@{vk=$vk;tick=$tick;inputCount=$n;released=$false;keysAfter=$null}
   Assert-OwnedSafety ($n -eq 1) 'actual node modifier-up SendInput count'
   $clock=[Diagnostics.Stopwatch]::StartNew();do{$released=-not [ReviewQaPointer28]::Held($vk);if(-not $released){Start-Sleep -Milliseconds 5}}while(-not $released -and $clock.ElapsedMilliseconds -lt 100)
   $j.modifierUp.released=$released;$j.modifierUp.keysAfter=ReviewQa-PhysicalKeys;if($released){$key=$false};Assert-OwnedSafety ($released -and -not $j.modifierUp.keysAfter.left -and -not $j.modifierUp.keysAfter.right -and -not $j.modifierUp.keysAfter.ctrl -and -not $j.modifierUp.keysAfter.shift -and -not $j.modifierUp.keysAfter.alt) 'actual owned modifier released'
  }
  $end=[Diagnostics.Stopwatch]::GetTimestamp()
  $j.phase='app-events';$hitJournal.phase='app-events'
  $sig=$g.signature+'-finished';$hitJournal.finishRequestTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $eventsRead=NodeQa-ReadVisualProof $g 'events';$hitJournal.eventsSHA256=$eventsRead.sha256;$hitJournal.finishReadTick=[Diagnostics.Stopwatch]::GetTimestamp()
  NodeQa-ValidateVisualEventPair $eventsRead.receipt $appArm $j $g $press $release $hitJournal
  $hitJournal.completed=$true;$hitJournal.phase='matched'
  $j.action=[ordered]@{row=$row;kind=$Kind;modifier=$Modifier;ownedHwnd=[long]$h;ownedPid=$script:p.Id;x=$x;y=$y;start=$start;end=$end};$j.phase='delivered';$j.completed=$true
 }catch{$primary=$_;$j.failurePhase=$j.phase;if($null -ne $hitJournal -and -not $hitJournal.completed){$j['failureAppVisual']=$hitJournal};throw}
 finally{
  try{
   if($pressed -or $key){
    $j.cleanup=[ordered]@{button=$null;modifier=$null}
    if($pressed){$n=[ReviewQaPointer28]::Up($right);$j.cleanup.button=[ordered]@{inputCount=$n;released=(-not [ReviewQaPointer28]::Held($button))}}
    if($key){$n=[ReviewQaPointer28]::Key($vk,$true);$j.cleanup.modifier=[ordered]@{inputCount=$n;released=(-not [ReviewQaPointer28]::Held($vk))}}
   }
  }finally{
   if($null -ne $dpi){[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
   try{Write-NewUtf8 (Join-Path $EvidenceRoot ('node-physical-'+$ordinal+'.json')) ($j|ConvertTo-Json -Depth 12 -Compress)}catch{if($null -eq $primary){throw}}
   if($null -ne $hitJournal){
    try{
     $raw=$hitJournal|ConvertTo-Json -Depth 10 -Compress
     if([Text.Encoding]::UTF8.GetByteCount($raw) -gt 16384){throw 'bounded actual app visual hit journal'}
     Write-NewUtf8 (Join-Path $EvidenceRoot ('node-app-visual-hit-driver-'+$ordinal+'.json')) $raw
    }catch{if($null -eq $primary){throw};Write-Warning 'Safe app visual journal unavailable; original physical red retained'}
   }
  }
 }
 return $j.action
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
  $focus=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focus
  Assert-OwnedSafety ($focus.Current.HasKeyboardFocus -and ($focus.GetRuntimeId()-join ':') -ceq ($e.GetRuntimeId()-join ':') -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'fresh actual Enter row focus and owner'
  ReviewQa-EnsurePhysicalInput
  $pre=ReviewQa-PhysicalKeys;Assert-OwnedSafety (-not ($pre.left -or $pre.right -or $pre.ctrl -or $pre.shift -or $pre.alt)) 'fresh unmodified Enter no mouse down'
  $key=[ordered]@{focus=(Owned-HeldPeerProof $focus);hwnd=[long]$h;pid=$script:p.Id;tick=[Diagnostics.Stopwatch]::GetTimestamp();end=$null;frequency=[Diagnostics.Stopwatch]::Frequency;keyboardFocus=$true;keysBefore=$pre;keysAfter=$null}
  [Windows.Forms.SendKeys]::SendWait('{ENTER}');$key.end=[Diagnostics.Stopwatch]::GetTimestamp();$key.keysAfter=ReviewQa-PhysicalKeys
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and -not ($key.keysAfter.left -or $key.keysAfter.right -or $key.keysAfter.ctrl -or $key.keysAfter.shift -or $key.keysAfter.alt)) 'actual Enter owner and released physical buttons/modifiers'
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
function NodeQa-ReportView($Receipt,[bool]$Retired,$Initial=$null){
 $dlg=if($null -eq $Initial){CameraQa-Modal NodeQaReportDialog '节点质量排行'}else{CameraQa-InitialModal $Initial NodeQaReportDialog '节点质量排行'}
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

# Dynamic-layout modals (ranking, proxy fields, and event journal) share one
# strict owned read-only capture protocol. Original semantic readers and
# Save-Shot stay authoritative; only coherent geometry may move before settle.
function DynamicModal-Peers($Snapshot,[string]$Kind){
 if($Kind -ceq 'ranking'){
  Assert-QA ($Snapshot.peers.Count -eq 3+2*$Snapshot.items.Count -and $null -ne $Snapshot.list) 'actual full rank snapshot structure'
  return ,(@($Snapshot.peers)+@($Snapshot.list))
 }
 Assert-QA ($Kind -cin @('proxy','journal')) 'unknown dynamic modal capture kind'
 return ,@($Snapshot)
}
function DynamicModal-Identity($Row,[string]$Kind){
 $p=DynamicModal-Peers $Row.snapshot $Kind
 $id=@(foreach($q in $p){
  [ordered]@{id=$q.id;name=$q.name;pid=$q.pid;type=$q.type;enabled=$q.enabled;offscreen=$q.offscreen;runtimeId=$q.runtimeId}
 })
 return ([ordered]@{ownedHwnd=$Row.ownedHwnd;frame=$Row.frame;identity=$id}|ConvertTo-Json -Depth 12 -Compress)
}
function DynamicModal-Key($Row){
 return ([ordered]@{ownedHwnd=$Row.ownedHwnd;frame=$Row.frame;snapshot=$Row.snapshot}|ConvertTo-Json -Depth 14 -Compress)
}
function DynamicModal-Frame {
 $h=Own-Window;$dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  $f=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))
  return [ordered]@{ownedHwnd=[long]$h;frame=$f}
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
}
# The original Find-OwnedUniqueId had a six-second discovery bound, then
# asserted the first realized Window immediately. Only newly opened dynamic
# modals use the same bound to wait for initial exact visibility, with no
# post-capture tolerance. Existing held/retired same-modal reads stay strict.
function DynamicModal-OpenSpec([string]$Kind,[string]$Label,[string]$CaseMode,$RetiredPrior){
 if($Kind -ceq 'ranking' -and $CaseMode -ceq 'node-quality-selection' -and $null -eq $RetiredPrior -and
    $Label -cin @('node-quality-2-filtered-report-modal','node-quality-6-full-report-retire-modal')){
  return @('NodeQaReportDialog','节点质量排行')
 }
 if($Kind -ceq 'proxy' -and $CaseMode -ceq 'proxy-snapshot' -and $null -eq $RetiredPrior -and
    $Label -cin @('proxy-1-live-opened','proxy-2-read-stale-opened','proxy-3-revision-opened','proxy-4-replacement-opened','proxy-5-close-pending-opened')){
  return @('ProxyQaDialog','Windows proxy snapshot')
 }
 if($Kind -ceq 'journal' -and $CaseMode -ceq 'proxy-recovery' -and $null -eq $RetiredPrior -and $Label -ceq 'proxy-6-unexpected-journal'){
  return @('ProxyQaJournalDialog','Connection events')
 }
 return $null
}
function DynamicModal-ObservationRed($Proof,[string]$Code,[string]$Message){
 # On the narrow, closed new-open cases only, make known read-only
 # timing/geometry assertion failure distinguishable from an unknown error.
 # The original driver failure still throws and must remain terminal RED.
 if($null -ne (DynamicModal-OpenSpec $Proof.kind $Proof.label $Mode $null) -and -not $script:unsafeCase){
  $script:diagnosticObservation=[ordered]@{schema='owned-readonly-modal-red-v44';mode=$Mode;kind=$Proof.kind;label=$Proof.label;code=$Code;message=$Message}
 }
 throw $Message
}
function DynamicModal-OpenWindow($Spec,$Clock,$Proof){
 $id=$Spec[0];$title=$Spec[1];$frequency=[Diagnostics.Stopwatch]::Frequency
 $start=$Clock.Elapsed.TotalMilliseconds
 $r=[ordered]@{schema='dynamic-modal-initial-window-v44';id=$id;title=$title;ownedPid=$script:p.Id;ownedHwnd=[long]$script:heldInitialViewport.ownedHwnd;frequency=$frequency;startMs=$start;endMs=$null;budgetMs=6000;intervalMs=75;samples=@();complete=$false;failure='initial-window'}
 $Proof['initialWindow']=$r
 $state=@{runtime=$null;named=$false;visible=$false}
 try{
  for($i=0;$i -lt 80;$i++){
   $h=Own-Window
   Assert-OwnedSafety ([long]$h -eq $r.ownedHwnd -and [BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'dynamic modal initial exact owned foreground'
   $dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
   try{
    $frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))
    Assert-OwnedSafety (($frame|ConvertTo-Json -Compress) -ceq ($script:heldInitialViewport.frame|ConvertTo-Json -Compress)) 'dynamic modal initial exact owned frame'
    $el=CameraQa-SampleModal $id;$peer=if($null -ne $el){Owned-HeldPeerProof $el}else{$null}
   }finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
   Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'dynamic modal initial same foreground after sample'
   $ms=$Clock.Elapsed.TotalMilliseconds
   $phase=CameraQa-ModalSamplePhase $peer $id $title $script:p.Id $frame $state
   # Only fixed scoped names are retained in RED. No foreign semantic read.
   $safe=$null
   if($null -ne $peer){
    $safe=[ordered]@{};foreach($k in $peer.Keys){$safe[$k]=$peer[$k]}
    if($safe.name -cne '' -and $safe.name -cne $title){$safe.name='<other>'}
    if($safe.id -cne $id){$safe.id='<other>'}
    if($safe.type -cne 'ControlType.Window'){$safe.type='<other>'}
    if($safe.runtimeId -isnot [string] -or [string]::IsNullOrWhiteSpace($safe.runtimeId) -or $safe.runtimeId.Length -gt 256){$safe.runtimeId='<invalid>'}
   }
   $r.samples+=@([ordered]@{elapsedMs=$ms;ownedHwnd=[long]$h;frame=$frame;phase=$phase;peer=$safe})
   Assert-QA ($phase -cne 'reject') 'actual exact dynamic modal initial realization'
   if($ms-$start -gt 6000){break}
   if($phase -ceq 'visible'){
    $r.complete=$true;$r.failure=$null
    return [ordered]@{element=$el;peer=$peer}
   }
   if(6000-($Clock.Elapsed.TotalMilliseconds-$start) -lt 75){break}
   Start-Sleep -Milliseconds 75
  }
  $r.failure='not-realized';DynamicModal-ObservationRed $Proof 'initial-timeout' 'Actual dynamic modal not realized in original six-second discovery budget'
 }finally{
  $r.endMs=$Clock.Elapsed.TotalMilliseconds
  if($r.complete -and $r.endMs-$start -gt 6000){$r.complete=$false;$r.failure='expired';throw 'Actual dynamic modal initial realization expired before handoff'}
 }
}
function DynamicModal-Read([scriptblock]$Reader,[string]$Kind,$Clock,$Initial=$null){
 $first=DynamicModal-Frame;$view=if($null -eq $Initial){& $Reader}else{& $Reader $Initial};$last=DynamicModal-Frame
 return [ordered]@{row=[ordered]@{elapsedMs=$Clock.Elapsed.TotalMilliseconds;ownedHwnd=$last.ownedHwnd;frame=$last.frame;frameBefore=$first;snapshot=$view.snapshot};close=$view.close}
}
function DynamicModal-RequireSample($Row,[string]$Kind,$RetiredPrior=$null){
 Assert-OwnedSafety ($Row.frameBefore.ownedHwnd -eq $Row.ownedHwnd -and ($Row.frameBefore.frame|ConvertTo-Json -Compress) -ceq ($Row.frame|ConvertTo-Json -Compress)) 'actual dynamic modal owned full frame changed while reading'
 $p=DynamicModal-Peers $Row.snapshot $Kind
 Assert-QA ($p.Count -ge 3 -and $p.Count -le 24 -and @($p.runtimeId|Sort-Object -Unique).Count -eq $p.Count -and
  $Row.ownedHwnd -eq $script:heldInitialViewport.ownedHwnd -and ($Row.frame|ConvertTo-Json -Compress) -ceq ($script:heldInitialViewport.frame|ConvertTo-Json -Compress)) 'actual distinct complete dynamic modal owner roster'
 $modal=$p[0];Assert-QA ($modal.type -ceq 'ControlType.Window' -and $modal.enabled) 'actual dynamic modal root'
 $shown=if($Kind -ceq 'ranking'){@($Row.snapshot.peers)}else{@($p)}
 foreach($q in $shown){
  Require-VisibleShotPeer $q $Row.frame
  Assert-QA ($q.left -ge $modal.left -and $q.top -ge $modal.top -and $q.left+$q.width -le $modal.left+$modal.width -and $q.top+$q.height -le $modal.top+$modal.height) 'actual dynamic modal peer clipped'
 }
 if($Kind -ceq 'ranking'){
  # The list is NOT a capture anchor. A live report always requires its
  # original finite visible list. Retirement clears ItemsSource, so the same
  # list is allowed the actual UIA Rect.Empty sentinel only in the exact
  # zero-row retired view of the previous proved live modal.
  $list=$Row.snapshot.list
  Assert-QA ($list.pid -eq $script:p.Id -and $list.id -ceq 'NodeQaReportRows' -and $list.type -ceq 'ControlType.List' -and $list.runtimeId -and $list.offscreen -is [bool]) 'actual distinct owned ranking list'
  if($null -ne $RetiredPrior){
   $old=$RetiredPrior.list
   Assert-QA ($Row.snapshot.items.Count -eq 0 -and $shown.Count -eq 3 -and $RetiredPrior.items.Count -gt 0 -and $RetiredPrior.peers.Count -ge 5 -and $old.offscreen -is [bool] -and -not $old.offscreen) 'actual same prior live report now has no stale ranking rows'
   foreach($k in @('left','top','width','height')){Assert-QA (Actual-HeldNumber $old.$k) 'actual prior live ranking list finite geometry'}
   Assert-QA ($old.width -ge 0 -and $old.height -ge 0) 'actual prior live list nonnegative geometry'
   foreach($k in @('id','name','pid','type','enabled','runtimeId')){Assert-QA ($old.$k -ceq $list.$k) 'actual retired list exact prior semantic owner'}
   for($i=0;$i -lt 3;$i++){
    foreach($k in @('id','pid','type','enabled','runtimeId')){Assert-QA ($RetiredPrior.peers[$i].$k -ceq $shown[$i].$k) 'actual same retired dialog/context/close owner'}
   }
  }
  if($list.offscreen){
   Assert-QA ($null -ne $RetiredPrior -and $list.left -is [double] -and $list.top -is [double] -and $list.width -is [double] -and $list.height -is [double] -and
     [double]::IsPositiveInfinity($list.left) -and [double]::IsPositiveInfinity($list.top) -and [double]::IsNegativeInfinity($list.width) -and [double]::IsNegativeInfinity($list.height)) 'actual exact retired empty-list Rect.Empty sentinel only'
  }else{
   foreach($k in @('left','top','width','height')){Assert-QA (Actual-HeldNumber $list.$k) 'actual ranking list finite geometry'}
   Assert-QA ($list.width -ge 0 -and $list.height -ge 0) 'actual ranking list nonnegative geometry'
  }
 }else{Assert-QA ($null -eq $RetiredPrior) 'no retired ranking owner in unrelated modal'}
}
# The only live ranking capture fixtures contain 2 or 3 complete rows in a
# non-scrolling default vertical ItemsStackPanel. Actual #305 kept a stable
# 107/108 pixel union until after the shot. Earlier actual complete captures
# tiled the full same owned list exactly. Treat physical gaps/overlap during
# entrance as NOT READY, never as capture success. No timer assumption.
# The original safety/semantic reader has already rejected wrong owners,
# offscreen or out-of-modal peers. Retired Rect.Empty and other dialogs retain
# the exact earlier readiness behavior.
function DynamicModal-RankCoverage($Snapshot){
 Assert-QA ($Snapshot.items.Count -in @(2,3) -and $Snapshot.peers.Count -eq 3+2*$Snapshot.items.Count) 'actual fixed live ranking fixture roster'
 $list=$Snapshot.list;$modal=$Snapshot.peers[0]
 if($list.width -le 0 -or $list.height -le 0 -or $list.left -lt $modal.left -or $list.top -lt $modal.top -or
  $list.left+$list.width -gt $modal.left+$modal.width -or $list.top+$list.height -gt $modal.top+$modal.height){return $false}
 $edge=$list.top
 foreach($item in $Snapshot.items){
  $row=$item.row;$txt=$item.text
  if($row.left -ne $list.left -or $row.width -ne $list.width -or $row.top -ne $edge -or
    $row.top+$row.height -gt $list.top+$list.height -or $txt.left -lt $row.left -or $txt.top -lt $row.top -or
    $txt.left+$txt.width -gt $row.left+$row.width -or $txt.top+$txt.height -gt $row.top+$row.height){return $false}
  $edge=$row.top+$row.height
 }
 return ($edge -eq $list.top+$list.height)
}
function DynamicModal-Ready($Row,[string]$Kind,$RetiredPrior){
 if($Kind -ceq 'ranking' -and $null -eq $RetiredPrior){return (DynamicModal-RankCoverage $Row.snapshot)}
 return $true
}
function DynamicModal-Capture([string]$Label,[string]$Kind,[scriptblock]$Reader,$RetiredPrior=$null){
 $proof=[ordered]@{schema='dynamic-modal-settle-v37';label=$Label;kind=$Kind;complete=$false;captureStarted=$false;captureCompleted=$false;failurePhase=$null;samples=@();rejectedPrechecks=@();before=$null;after=$null}
 if($null -ne $RetiredPrior){$proof['retiredPrior']=$RetiredPrior}
 $samples=[System.Collections.Generic.List[object]]::new();$rejected=[System.Collections.Generic.List[int]]::new();$clock=[Diagnostics.Stopwatch]::StartNew();$phase='initial';$failed=$null
 try{
  # Preserve the original initial readiness/semantic read (which may have
  # its own existing discovery wait). Only subsequent settling gets 2.5s;
  # parent/app timeouts are unchanged. Every in-bound read must be valid.
  $spec=DynamicModal-OpenSpec $Kind $Label $Mode $RetiredPrior
  $initial=if($null -ne $spec){$phase='initial-window';DynamicModal-OpenWindow $spec $clock $proof}else{$null}
  $phase='initial';$read=DynamicModal-Read $Reader $Kind $clock $initial;$samples.Add($read.row);DynamicModal-RequireSample $read.row $Kind $RetiredPrior
  if($null -ne $initial){
   $p=DynamicModal-Peers $read.row.snapshot $Kind
   Assert-QA (($p[0]|ConvertTo-Json -Depth 9 -Compress) -ceq ($initial.peer|ConvertTo-Json -Depth 9 -Compress)) 'actual exact initial modal and full original peer join'
  }
  $start=$read.row.elapsedMs;$identity=DynamicModal-Identity $read.row $Kind;$key=DynamicModal-Key $read.row;$stable=if(DynamicModal-Ready $read.row $Kind $RetiredPrior){1}else{0};$stableStart=$read.row.elapsedMs
  # A first eligible stable triple is a candidate, not capture admission.
  # The mandatory immediate pre-read must match; a geometry-only change
  # before any shot starts is a real new sample in the same original budget.
  # Semantic/owner/clip changes still fail immediately. No captured retry.
  while($true){
   $phase='settle'
   while($stable -lt 3 -or $read.row.elapsedMs-$stableStart -lt 150){
    if(-not ($samples.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds-$start -lt 2500)){
     DynamicModal-ObservationRed $proof 'settle-timeout' 'Batch A native control: actual dynamic modal layout did not settle within bounded window'
    }
    Start-Sleep -Milliseconds 80
    $read=DynamicModal-Read $Reader $Kind $clock;$samples.Add($read.row);DynamicModal-RequireSample $read.row $Kind $RetiredPrior
    Assert-QA ($read.row.elapsedMs-$start -le 2500 -and (DynamicModal-Identity $read.row $Kind) -ceq $identity) 'actual dynamic modal semantic identity changed or settlement expired'
    $next=DynamicModal-Key $read.row
    if(-not (DynamicModal-Ready $read.row $Kind $RetiredPrior)){$stable=0;$key=$next;$stableStart=$read.row.elapsedMs}
    elseif($next -ceq $key -and $stable -gt 0){$stable++}else{$stable=1;$key=$next;$stableStart=$read.row.elapsedMs}
   }
   $phase='before';$pre=DynamicModal-Read $Reader $Kind $clock;$proof.before=$pre.row;DynamicModal-RequireSample $pre.row $Kind $RetiredPrior
   Assert-QA ($pre.row.elapsedMs-$start -le 2500 -and (DynamicModal-Identity $pre.row $Kind) -ceq $identity) 'actual dynamic modal semantic identity or deadline changed before capture'
   $next=DynamicModal-Key $pre.row
   if($next -ceq $key -and (DynamicModal-Ready $pre.row $Kind $RetiredPrior)){break}
   if(-not ($samples.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds-$start -lt 2500)){
    DynamicModal-ObservationRed $proof 'pre-motion-timeout' 'Batch A native control: actual dynamic modal pre-capture motion exhausted the same bounded window'
   }
   $samples.Add($pre.row);$rejected.Add($samples.Count-1)
   $read=$pre;$key=$next;$stable=if(DynamicModal-Ready $pre.row $Kind $RetiredPrior){1}else{0};$stableStart=$pre.row.elapsedMs;$proof.before=$null
  }
  $phase='capture';$proof.captureStarted=$true
  $peers=if($Kind -ceq 'ranking'){@($pre.row.snapshot.peers)}else{@($pre.row.snapshot)}
  Save-Shot $Label $peers
  $proof.captureCompleted=$true;$phase='after'
  $post=DynamicModal-Read $Reader $Kind $clock;$proof.after=$post.row;DynamicModal-RequireSample $post.row $Kind $RetiredPrior
  Assert-QA ((DynamicModal-Identity $post.row $Kind) -ceq $identity) 'actual stable complete dynamic modal across the single screenshot'
  if((DynamicModal-Key $post.row) -cne (DynamicModal-Key $proof.before)){
   DynamicModal-ObservationRed $proof 'post-geometry' 'Batch A native control: actual stable complete dynamic modal across the single screenshot'
  }
  $proof.complete=$true
  return [ordered]@{before=$proof.before.snapshot;after=$proof.after.snapshot;close=$post.close}
 }catch{$failed=$_;$proof.failurePhase=$phase;throw}finally{
  $proof.samples=@($samples.ToArray());$proof.rejectedPrechecks=@($rejected.ToArray())
  try{Write-NewUtf8 (Join-Path $EvidenceRoot ($Label+'-modal-settle.json')) ($proof|ConvertTo-Json -Depth 20)}catch{if($null -eq $failed){throw};Write-Warning 'Actual dynamic modal settle diagnostic unavailable; original red preserved'}
 }
}

function NodeQa-ReportShot([string]$Label,$Receipt,[bool]$Retired,$RetiredPrior=$null){
 Assert-QA ($Retired -eq ($null -ne $RetiredPrior)) 'actual retired ranking requires the prior proved live snapshot only'
 $proof=DynamicModal-Capture $Label 'ranking' {
  param($Initial)
  $v=NodeQa-ReportView $Receipt $Retired $Initial
  return [ordered]@{snapshot=[ordered]@{peers=$v.peers;context=$v.context;items=$v.items;list=$v.list};close=$v.close}
 } $RetiredPrior
 return [ordered]@{label=$Label;before=$proof.before;after=$proof.after;retired=$Retired}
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
 $script:nodeQaPhysicalOrdinal=0
 $probe=$Mode -ceq 'node-quality-selection'
 $armed=Read-CaseJson 'node-quality-armed' 10
 $stages=if($probe){@('filtered','filtered-report','cancel','stale-worker','full','full-report-retire','invalid')}else{@('passive','right-copy','range','click','enter','menu-aba')}
 Assert-QA (($armed.stages -join '|') -ceq ($stages -join '|')) 'actual exact node quality roster'
 $rows=@();$i=0
 foreach($stage in $stages){
  $sig='node-quality-'+(++$i)+'-'+$stage
  Navigate-Owned Nav1
  $setup=$null
  if($probe){
   if($stage -ceq 'invalid'){$setup=NodeQa-Physical TypedQa-bad 'Left'}
   $query=switch -CaseSensitive($stage){'filtered'{'fixed-'}'filtered-report'{'other-node'}'cancel'{'fixed-main'}'stale-worker'{'fixed-'}'invalid'{'bad-base'}default{''}}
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
      $second=Network-SetInput NodeQaSearch 'other-node'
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
     $retired=NodeQa-ReportShot ($sig+'-retired') $m $true $modal.after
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

# Disabled local source draft; only after the six unmanipulated original
# Inspector-Shot receipts. Never move the cursor during an original shot.
# Static, synthetic fixture help only; no arbitrary tooltip text is retained.
function InspectorHelp-InitializePointer {
 if(-not('InspectorHelpPointer' -as [type])){
 Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class InspectorHelpPointer {
 [StructLayout(LayoutKind.Sequential)] public struct POINT { public int X,Y; }
 public sealed class Probe { public int X,Y; public long Hit,Root,Foreground; public uint Pid; }
 [DllImport("user32.dll",SetLastError=true)] private static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)] private static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr h,uint flags);
 [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 public static Probe At(IntPtr hwnd,uint pid,int x,int y) {
  var hit=WindowFromPoint(new POINT{X=x,Y=y}); var root=GetAncestor(hit,2); var fg=GetForegroundWindow();
  if(hwnd==IntPtr.Zero||hit==IntPtr.Zero||root!=hwnd||fg!=hwnd||GetWindowThreadProcessId(hit,out var owner)==0||owner!=pid)
   throw new InvalidOperationException("Inspector local help point not exact owned foreground root/PID");
  return new Probe{X=x,Y=y,Hit=hit.ToInt64(),Root=root.ToInt64(),Foreground=fg.ToInt64(),Pid=owner};
 }
 public static Probe Move(IntPtr hwnd,uint pid,int x,int y) {
  var target=At(hwnd,pid,x,y);
  if(!SetCursorPos(x,y)||!GetCursorPos(out var p)||p.X!=x||p.Y!=y)throw new InvalidOperationException("Inspector intentional hover could not be placed");
  var actual=At(hwnd,pid,p.X,p.Y);
  if(actual.Hit!=target.Hit)throw new InvalidOperationException("Inspector local help target changed");
  return actual;
 }
 public static Probe Read(IntPtr hwnd,uint pid,int x,int y) {
  if(!GetCursorPos(out var p)||p.X!=x||p.Y!=y)throw new InvalidOperationException("Inspector local-help pointer moved");
  return At(hwnd,pid,p.X,p.Y);
 }
}
'@
 }
}
function InspectorHelp-Same($A,$B){return (($A|ConvertTo-Json -Depth 20 -Compress) -ceq ($B|ConvertTo-Json -Depth 20 -Compress))}
function InspectorHelp-ExactPeer($Dlg,[string]$Id,$Expected){
 $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,$Id)
 $peers=@(foreach($e in $Dlg.FindAll($Depth,$cond)){Require-Owned $e;if(-not $e.Current.IsOffscreen){$e}})
 Assert-QA ($peers.Count -eq 1 -and (InspectorHelp-Same (Owned-HeldPeerProof $peers[0]) $Expected)) 'Actual unique visible exact current Inspector help target'
 return $peers[0]
}
function InspectorHelp-AccessibleFilter($Dlg,$Expected,[string]$Help){
 $f=InspectorHelp-ExactPeer $Dlg 'InspectorQaFilter' $Expected
 $vp=$null
 Assert-QA ($f.Current.HelpText -ceq $Help -and $f.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$vp)) 'Actual exact localized filter accessible HelpText and value provider'
 Assert-QA (([System.Windows.Automation.ValuePattern]$vp).Current.Value -ceq '' -and -not ([System.Windows.Automation.ValuePattern]$vp).Current.IsReadOnly) 'Actual live Inspector filter draft remains empty and editable'
 return $f
}
function InspectorHelp-CurrentPointer($Move){
 $dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{try{$p=[InspectorHelpPointer]::Read([IntPtr]$Move.ownedHwnd,[uint32]$script:p.Id,$Move.x,$Move.y)}catch{Assert-OwnedSafety $false 'Actual same owned foreground pointer not present'}}finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
 Assert-OwnedSafety ($p.Hit -eq $Move.hit -and $p.Root -eq $Move.root -and $p.Foreground -eq $Move.foreground -and $p.Pid -eq $Move.pid) 'Actual same intentional pointer hit owner'
 return [ordered]@{x=$p.X;y=$p.Y;hit=$p.Hit;root=$p.Root;foreground=$p.Foreground;pid=$p.Pid}
}
function InspectorHelp-FocusProof($Expected,$Frame){
 $focus=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focus
 Assert-QA ($focus.Current.HasKeyboardFocus -and $focus.Current.IsKeyboardFocusable -and (InspectorHelp-Same (Owned-HeldPeerProof $focus) $Expected)) 'Actual exact owned keyboard focus for Inspector local help'
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq [IntPtr]$Frame.ownedHwnd) 'Actual Inspector focus foreground owner'
 return [ordered]@{peer=$Expected;keyboardFocus=$true;focusable=$true;ownedHwnd=$Frame.ownedHwnd;tick=[Diagnostics.Stopwatch]::GetTimestamp()}
}
function InspectorHelp-WaitShortcut($Expected,$Before,$Frame,$Clock){
 # Real shortcut once. Allow asynchronous focus dispatch only while exact
 # previous Close peer is still focused; never focus the filter ourselves.
 $rows=[Collections.Generic.List[object]]::new()
 do{
  $focus=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focus
  $p=Owned-HeldPeerProof $focus
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq [IntPtr]$Frame.ownedHwnd) 'Actual same foreground waiting shortcut focus'
  Assert-QA ($focus.Current.HasKeyboardFocus -and $focus.Current.IsKeyboardFocusable -and ((InspectorHelp-Same $p $Expected) -or (InspectorHelp-Same $p $Before))) 'Actual shortcut focus cannot move to unrelated or stale peer'
  $row=[ordered]@{peer=$p;keyboardFocus=$true;focusable=$true;ownedHwnd=$Frame.ownedHwnd;tick=[Diagnostics.Stopwatch]::GetTimestamp();elapsedMilliseconds=$Clock.Elapsed.TotalMilliseconds}
  $rows.Add($row)
  if(InspectorHelp-Same $p $Expected){break}
  Start-Sleep -Milliseconds 50
 }while($rows.Count -lt 32 -and $Clock.Elapsed.TotalMilliseconds -lt 1500)
 Assert-QA ((InspectorHelp-Same $row.peer $Expected) -and $Clock.Elapsed.TotalMilliseconds -le 1500) 'Actual Ctrl+F did not focus live filter'
 return ,$rows.ToArray()
}
function InspectorHelp-Move($Expected,$Frame){
 # Hover is a deliberate additional user action, never a clean-image aid.
 $actualFrame=Inspector-ReadShotFrame
 Assert-OwnedSafety (InspectorHelp-Same $actualFrame $Frame) 'Actual current same Inspector physical frame before intentional hover'
 $dlg=Inspector-Modal 0
 Assert-QA ($Expected.id -cin @('InspectorQaStatus','InspectorQaFilter')) 'Only actual current local filter or status hover target'
 $actualPeer=InspectorHelp-ExactPeer $dlg $Expected.id $Expected
 Require-VisibleShotPeer (Owned-HeldPeerProof $actualPeer) $Frame.frame
 $x=[int][Math]::Floor($Expected.left+$Expected.width/2);$y=[int][Math]::Floor($Expected.top+$Expected.height/2)
 Assert-OwnedSafety ($x -gt $Expected.left -and $x -lt $Expected.left+$Expected.width -and $y -gt $Expected.top -and $y -lt $Expected.top+$Expected.height) 'Actual strict local help point interior'
 $begin=[Diagnostics.Stopwatch]::GetTimestamp();$dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  try{
   $target=[InspectorHelpPointer]::At([IntPtr]$Frame.ownedHwnd,[uint32]$script:p.Id,$x,$y)
   $actual=[InspectorHelpPointer]::Move([IntPtr]$Frame.ownedHwnd,[uint32]$script:p.Id,$x,$y)
  }catch{Assert-OwnedSafety $false 'Actual exact intentional owned hover denied'}
  Assert-OwnedSafety ($target.Hit -eq $actual.Hit) 'Actual intentional help target HWND changed'
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
 return [ordered]@{peer=$Expected;ownedHwnd=$Frame.ownedHwnd;begin=$begin;end=[Diagnostics.Stopwatch]::GetTimestamp();x=$x;y=$y;hit=$actual.Hit;root=$actual.Root;foreground=$actual.Foreground;pid=$actual.Pid}
}
function InspectorHelp-ReadExactTip($Tips,[string]$Expected,$Frame){
 if($Tips.Count -eq 0){return $null}
 Assert-QA ($Tips.Count -eq 1 -and $Tips[0].enabled -eq $true) 'Actual only one enabled intentional Inspector local tooltip'
 $rid=$Tips[0].runtimeId;$root=$AE::RootElement;$owner=[System.Windows.Automation.PropertyCondition]::new($AE::ProcessIdProperty,$script:p.Id)
 $cond=[System.Windows.Automation.AndCondition]::new($owner,[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ToolTip))
 $found=@{};$scopes=@($script:w)+@($root.FindAll([System.Windows.Automation.TreeScope]::Children,$owner))
 foreach($scope in $scopes){
  Require-Owned $scope;$peers=@($scope.FindAll($Depth,$cond));if($scope.Current.ControlType -eq [System.Windows.Automation.ControlType]::ToolTip){$peers+=@($scope)}
  foreach($e in $peers){Require-Owned $e;if(-not $e.Current.IsOffscreen){$k=($e.GetRuntimeId()-join ':');$found[$k]=$e}}
 }
 if($found.Count -ne 1 -or -not $found.ContainsKey($rid)){return $null} # transition, never a completed proof
 $tip=$found[$rid];$name=$tip.Current.Name
 $texts=@(foreach($e in $tip.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen){$e.Current.Name}})
 # Exact underlying static message. A name-only or one exact Text child
 # is valid UIA exposure; duplicates of the same raw name + Text are not
 # a second tooltip. Never save unexpected names or any unrelated text.
 Assert-QA (($name -ceq $Expected -or ($name -ceq '' -and $texts.Count -eq 1 -and $texts[0] -ceq $Expected)) -and ($texts.Count -eq 0 -or ($texts.Count -eq 1 -and $texts[0] -ceq $Expected))) 'Actual exact intentional static local tooltip text'
 $peer=Owned-HeldPeerProof $tip;Require-VisibleShotPeer $peer $Frame
 $geometry=[ordered]@{left=$peer.left;top=$peer.top;width=$peer.width;height=$peer.height}
 Assert-QA ((InspectorHelp-Same $geometry $Tips[0].geometry) -and $peer.runtimeId -ceq $rid) 'Actual same intentional tooltip peer geometry'
 return [ordered]@{runtimeId=$rid;pid=$peer.pid;type=$peer.type;offscreen=$peer.offscreen;geometry=$geometry;nameMatches=($name -ceq $Expected);textMatches=($texts.Count -eq 1);text=$Expected}
}
function InspectorHelp-KnownHide($Known,$First,$Second){
 # Exact previously photographed RuntimeId, PID and ToolTip are required
 # in both actual samples. A hide transition is not a visible proof,
 # never a cleared sample, and never admitted for a foreign/unknown peer.
 Assert-QA ($null -ne $Known -and $null -ne $First -and $null -ne $Second -and
  $Known.runtimeId -is [string] -and $Known.runtimeId -and $Known.type -ceq 'ControlType.ToolTip' -and
  $Known.offscreen -eq $false -and $Known.pid -eq $script:p.Id -and
  $First.runtimeId -ceq $Known.runtimeId -and $Second.runtimeId -ceq $Known.runtimeId -and
  $First.pid -eq $Known.pid -and $Second.pid -eq $Known.pid -and
  $First.type -ceq $Known.type -and $Second.type -ceq $Known.type -and
  $First.offscreen -is [bool] -and -not $First.offscreen -and $Second.offscreen -is [bool] -and
  $Second.enabled -is [bool] -and $Second.enabled -and $First.tick -gt 0 -and $Second.tick -ge $First.tick) 'Actual exact previously captured tooltip identity across clear observation'
 return [bool]$Second.offscreen
}
function InspectorHelp-RetiringProxy($Known,$First,$Second,$Rows){
 # #332 witnessed one prior same-known visible result in the query;
 # #334 immediately after the intentional photo/leave returned ONLY this
 # exact twice-read same-owner disabled blank Custom proxy. It is not an
 # identity match or a valid zero, merely one bounded INVALID observation.
 if($null -eq $Known -or $null -eq $First -or $null -eq $Second -or $Rows.Count -lt 1){return $false}
 if($Known.pid -ne $script:p.Id -or $Known.type -cne 'ControlType.ToolTip' -or -not $Known.runtimeId -or $Known.offscreen -ne $false -or
    $Known.text -cne 'Press Ctrl+F to focus search. Filter by destination, protocol or rule.' -or
    $Known.nameMatches -isnot [bool] -or $Known.textMatches -isnot [bool] -or (-not $Known.nameMatches -and -not $Known.textMatches) -or
    $null -eq $Known.geometry){return $false}
 $prior=@($Rows|Select-Object -First ($Rows.Count-1))
 foreach($r in $prior){
  if($r.transition -isnot [bool] -or $r.first.runtimeId -cne $Known.runtimeId -or $r.second.runtimeId -cne $Known.runtimeId -or
     $r.first.type -cne $Known.type -or $r.second.type -cne $Known.type -or $r.first.pid -ne $Known.pid -or $r.second.pid -ne $Known.pid -or
     $r.first.offscreen -ne $false -or $r.second.offscreen -isnot [bool] -or $r.transition -ne $r.second.offscreen -or
     $r.second.enabled -ne $true -or $r.second.tick -gt $First.tick){return $false}
 }
 return ($First.runtimeId -is [string] -and $Second.runtimeId -is [string] -and $First.runtimeId -ceq '' -and $Second.runtimeId -ceq '' -and
   $First.type -ceq 'ControlType.Custom' -and $Second.type -ceq 'ControlType.Custom' -and $First.pid -eq $Known.pid -and $Second.pid -eq $Known.pid -and
   $First.offscreen -is [bool] -and -not $First.offscreen -and $Second.offscreen -is [bool] -and -not $Second.offscreen -and
   $Second.enabled -is [bool] -and -not $Second.enabled -and $First.tick -gt 0 -and $Second.tick -ge $First.tick)
}
function InspectorHelp-State($Expected,$Focus,$Move,$Clock,[string]$Help,$Realized,$ClearKnown=$null,$ClearWitness=$null){
 $sample=Inspector-ReadSample 'closed-fresh-row' '' '' $Clock $ClearKnown $ClearWitness
 Assert-QA ((Inspector-ControlsCoherent $sample $Realized) -and (InspectorHelp-Same $sample.snapshot $Expected)) 'Actual original final Inspector snapshot unchanged during local help'
 $pointerBefore=InspectorHelp-CurrentPointer $Move
 $dlg=Inspector-Modal 0;$null=InspectorHelp-AccessibleFilter $dlg $Expected.controls[3] $Help
 $focusProof=InspectorHelp-FocusProof $Focus $sample
 $tip=$null
 if($sample.valid){
  if($null -eq $ClearKnown){$tip=InspectorHelp-ReadExactTip $sample.tooltips $Help $sample.frame}
  else{
   foreach($v in $sample.tooltips){Assert-OwnedSafety ($v.runtimeId -ceq $ClearKnown.runtimeId -and $v.pid -eq $ClearKnown.pid -and $v.type -ceq $ClearKnown.type -and $v.offscreen -eq $false -and $v.enabled -eq $true) 'Actual only the previously verified visible tooltip may be retiring'}
   # Presence is disqualifying for clear regardless of retiring text. Do not
   # read its automation Name/children a third time after a witnessed identity.
  }
 }
 else{Assert-QA ($null -ne $ClearWitness -and $ClearWitness.incomplete -eq $true -and $sample.tooltips.Count -eq 0) 'Actual incomplete tooltip enumeration is not a clear observation'}
 $current=Inspector-ReadShotFrame
 Assert-OwnedSafety ($current.ownedHwnd -eq $sample.ownedHwnd -and (InspectorHelp-Same $current.frame $sample.frame)) 'Actual same physical frame/foreground/pointer after intentional help sample'
 $pointerAfter=InspectorHelp-CurrentPointer $Move
 return [ordered]@{sample=$sample;focus=$focusProof;helpText=$Help;filterValueEmpty=$true;pointerCurrent=$true;pointerBefore=$pointerBefore;pointerAfter=$pointerAfter;tip=$tip;endTick=[Diagnostics.Stopwatch]::GetTimestamp()}

}
function InspectorHelp-Case($Original){
 # This original case is English wide, and deliberately tests live
 # connections filter. App tab/localization closed-source tests are separate.
 Assert-QA ($Mode -ceq 'inspector-session-lease' -and $Locale -ceq 'en' -and $Layout -ceq 'wide') 'Exact intentional local help test case'
 $help='Press Ctrl+F to focus search. Filter by destination, protocol or rule.'
 $expected=$Original.after;$frame=Inspector-ReadShotFrame
 $proof=[ordered]@{schema='inspector-local-help-v56';frequency=[Diagnostics.Stopwatch]::Frequency;originalShot='inspector-closed-fresh-row';ownedHwnd=$frame.ownedHwnd;frame=$frame.frame;initialCloseFocus=$null;beforeFocus=$null;away=$null;key=$null;shortcutSamples=$null;afterFocus=$null;hover=$null;showSamples=$null;before=$null;after=$null;closeFocus=$null;clearMove=$null;clearSamples=$null;clearWitnesses=$null;clearBefore=$null;clearAfter=$null;complete=$false}
 $shown=[Collections.Generic.List[object]]::new();$cleared=[Collections.Generic.List[object]]::new();$witnesses=[Collections.Generic.List[object]]::new();$failed=$null
 $reals=@{'ConnectionInspectorViews'=$true;'ConnectionInspectorProtocol'=$true}
 try{
  $dlg=Inspector-Modal 0
  $filter=InspectorHelp-AccessibleFilter $dlg $expected.controls[3] $help
  $button=Inspector-Button $dlg 'Close' $true
  Assert-QA ((InspectorHelp-Same (Owned-HeldPeerProof $button) $expected.peers[4]) -and $filter.Current.HelpText -ceq $help -and $button.Current.IsKeyboardFocusable) 'Actual current owned help and Close controls'
  InspectorHelp-InitializePointer
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq [IntPtr]$frame.ownedHwnd) 'Actual own foreground before initial deliberate Close focus'
  $button.SetFocus();$proof.initialCloseFocus=InspectorHelp-FocusProof $expected.peers[4] $frame
  $proof.away=InspectorHelp-Move $expected.peers[1] $frame
  Assert-QA (@(Inspector-ReadTooltips).Count -eq 0) 'Actual no extra tooltip before real shortcut'
  $null=InspectorHelp-CurrentPointer $proof.away
  $proof.beforeFocus=InspectorHelp-FocusProof $expected.peers[4] $frame
  $proof.key=[ordered]@{key='Ctrl+F';begin=[Diagnostics.Stopwatch]::GetTimestamp();end=$null}
  [System.Windows.Forms.SendKeys]::SendWait('^f');$proof.key.end=[Diagnostics.Stopwatch]::GetTimestamp()
  $keyClock=[Diagnostics.Stopwatch]::StartNew()
  $proof.shortcutSamples=InspectorHelp-WaitShortcut $expected.controls[3] $expected.peers[4] $frame $keyClock
  $proof.afterFocus=InspectorHelp-FocusProof $expected.controls[3] $frame
  $null=InspectorHelp-AccessibleFilter (Inspector-Modal 0) $expected.controls[3] $help
  $proof.hover=InspectorHelp-Move $expected.controls[3] $frame
  Assert-QA ($proof.hover.x -ne $proof.away.x -or $proof.hover.y -ne $proof.away.y) 'Actual intentional local hover moves from distinct status point'
  $clock=[Diagnostics.Stopwatch]::StartNew()
  do{$s=InspectorHelp-State $expected $expected.controls[3] $proof.hover $clock $help $reals;$shown.Add($s);if($null -ne $s.tip){break};Start-Sleep -Milliseconds 75}while($shown.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds -lt 2500)
  Assert-QA ($null -ne $s.tip -and $clock.Elapsed.TotalMilliseconds -le 2500) 'Actual intentional localized tooltip visible within original optical bound'
  $proof.before=InspectorHelp-State $expected $expected.controls[3] $proof.hover $clock $help $reals
  Assert-QA ($clock.Elapsed.TotalMilliseconds -le 2500 -and $null -ne $proof.before.tip -and (InspectorHelp-Same $s.tip $proof.before.tip)) 'Actual intentional tooltip unchanged before screenshot'
  Save-Shot 'inspector-intentional-filter-help' @($expected.peers+@($expected.controls[3]))
  $proof.after=InspectorHelp-State $expected $expected.controls[3] $proof.hover $clock $help $reals
  Assert-QA ((InspectorHelp-Same $proof.before.tip $proof.after.tip) -and (InspectorHelp-Same $proof.before.sample.snapshot $proof.after.sample.snapshot)) 'Actual same visible intentional tooltip across screenshot, no recapture'
  $dlg=Inspector-Modal 0;$button=Inspector-Button $dlg 'Close' $true
  Assert-QA (InspectorHelp-Same (Owned-HeldPeerProof $button) $expected.peers[4]) 'Actual same Close peer before intentional leave'
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq [IntPtr]$frame.ownedHwnd) 'Actual own foreground before final deliberate Close focus'
  $button.SetFocus();$proof.closeFocus=InspectorHelp-FocusProof $expected.peers[4] $frame
  $proof.clearMove=InspectorHelp-Move $expected.peers[1] $frame
  $clock=[Diagnostics.Stopwatch]::StartNew();$stable=0;$since=0
  do{
   $witness=[ordered]@{ordinal=$cleared.Count+1;startTick=[Diagnostics.Stopwatch]::GetTimestamp();rows=[Collections.Generic.List[object]]::new();complete=$false;incomplete=$false};$witnesses.Add($witness)
   $s=InspectorHelp-State $expected $expected.peers[4] $proof.clearMove $clock $help $reals $proof.after.tip $witness
   $witness.complete=$true;$cleared.Add($s)
   # A known visible-to-offscreen transition resets stability even if the
   # current visible list is empty. Only three subsequent clean samples
   # within the unchanged original budget can authorize the single shot.
   $transitions=@($witness.rows|Where-Object {$_.transition -eq $true})
   if($s.sample.valid -and -not $witness.incomplete -and $s.sample.tooltips.Count -eq 0 -and $null -eq $s.tip -and $transitions.Count -eq 0){if($stable -eq 0){$since=$s.sample.tick};$stable++}else{$stable=0;$since=0}
   if($stable -ge 3 -and ($s.sample.tick-$since)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150){break}
   Start-Sleep -Milliseconds 75
  }while($cleared.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds -lt 2500)
  Assert-QA ($stable -ge 3 -and ($s.sample.tick-$since)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150 -and $clock.Elapsed.TotalMilliseconds -le 2500) 'Actual intentional tooltip cleared leaving filter; persistent tooltip remains RED'
  $proof.clearBefore=InspectorHelp-State $expected $expected.peers[4] $proof.clearMove $clock $help $reals
  Assert-QA ($clock.Elapsed.TotalMilliseconds -le 2500 -and $proof.clearBefore.sample.tooltips.Count -eq 0 -and $null -eq $proof.clearBefore.tip) 'Actual cleared tooltip absent before clean extra screenshot'
  Save-Shot 'inspector-intentional-filter-help-cleared' @($expected.peers+@($expected.controls[3]))
  $proof.clearAfter=InspectorHelp-State $expected $expected.peers[4] $proof.clearMove $clock $help $reals
  Assert-QA ($proof.clearAfter.sample.tooltips.Count -eq 0 -and $null -eq $proof.clearAfter.tip -and (InspectorHelp-Same $proof.clearBefore.sample.snapshot $proof.clearAfter.sample.snapshot)) 'Actual same clean modal and tooltip absent across extra capture, no recapture'
  $proof.complete=$true
 }catch{$failed=$_;throw}finally{
  $proof.showSamples=@($shown.ToArray());$proof.clearSamples=@($cleared.ToArray());$proof.clearWitnesses=@($witnesses.ToArray())
  try{Write-NewUtf8 (Join-Path $EvidenceRoot 'inspector-intentional-filter-help.json') ($proof|ConvertTo-Json -Depth 24)}catch{if($null -eq $failed){throw};Write-Warning 'Actual Inspector intentional-help diagnostic unavailable; original red preserved'}
 }
}

function NodeQa-VisualNames([string]$Mode){
 $n=if($Mode -ceq 'node-quality-selection'){1}elseif($Mode -ceq 'node-selection-intent'){6}else{throw 'exact node visual receipt modes'}
 for($i=1;$i -le $n;$i++){foreach($s in @('neutral','neutral-settled','before','after-park','arm','pressed','released','events')){'node-hit-'+$i+'-'+$s}}
}
function NodeQa-VisualSignals([string]$Mode){
 $n=if($Mode -ceq 'node-quality-selection'){1}elseif($Mode -ceq 'node-selection-intent'){6}else{throw 'exact node visual signal modes'}
 for($i=1;$i -le $n;$i++){foreach($s in @('neutral','neutral-settled','before','after-park','arm','finished')){'node-hit-'+$i+'-'+$s+'.request'}}
}


# Original navigation-visits return-library now exercises the actual root
# Ctrl+3 accelerator, preceded by deliberate owned Nav1 tooltip discovery.
# All original stage/count/durable/scroll/screenshot assertions still run.
function NavShortcut-Current($expected,$frame,[int]$x,[int]$y,[bool]$selected){
 $current=Inspector-ReadShotFrame
 Assert-OwnedSafety (InspectorHelp-Same $current $frame) 'Actual exact stable navigation frame'
 $nav=Find-OwnedUniqueId Nav1 2;Require-Owned $nav;$p=Owned-HeldPeerProof $nav
 Assert-QA ((InspectorHelp-Same $p $expected) -and $nav.Current.AcceleratorKey -ceq 'Ctrl+3') 'Actual same localized owned navigation shortcut peer'
 $selection=$null
 Assert-QA ($nav.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$selection) -and ([System.Windows.Automation.SelectionItemPattern]$selection).Current.IsSelected -eq $selected) 'Actual navigation selected state'
 $state=ReviewQa-PhysicalState $x $y
 ReviewQa-RequirePhysicalState $state $x $y $frame.ownedHwnd $script:p.Id $false $false $false $false
 return $state
}
function NavShortcut-ReadExactTip($Tips,[string]$Expected,$Frame,[string]$RetiringRuntime){
 if($Tips.Count -eq 0){return $null}
 Assert-QA ($Tips.Count -eq 1 -and $Tips[0].enabled -eq $true) 'Actual only one enabled intentional Inspector local tooltip'
 $rid=$Tips[0].runtimeId;$root=$AE::RootElement;$owner=[System.Windows.Automation.PropertyCondition]::new($AE::ProcessIdProperty,$script:p.Id)
 $cond=[System.Windows.Automation.AndCondition]::new($owner,[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ToolTip))
 $found=@{};$scopes=@($script:w)+@($root.FindAll([System.Windows.Automation.TreeScope]::Children,$owner))
 foreach($scope in $scopes){
  Require-Owned $scope;$peers=@($scope.FindAll($Depth,$cond));if($scope.Current.ControlType -eq [System.Windows.Automation.ControlType]::ToolTip){$peers+=@($scope)}
  foreach($e in $peers){Require-Owned $e;if(-not $e.Current.IsOffscreen){$k=($e.GetRuntimeId()-join ':');$found[$k]=$e}}
 }
 if($found.Count -ne 1 -or -not $found.ContainsKey($rid)){return $null} # transition, never a completed proof
 $tip=$found[$rid];$name=$tip.Current.Name
 $texts=@(foreach($e in $tip.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen){$e.Current.Name}})
 # Exact underlying static message. A name-only or one exact Text child
 # is valid UIA exposure; duplicates of the same raw name + Text are not
 # a second tooltip. Never save unexpected names or any unrelated text.
 $matches=(($name -ceq $Expected -or ($name -ceq '' -and $texts.Count -eq 1 -and $texts[0] -ceq $Expected)) -and ($texts.Count -eq 0 -or ($texts.Count -eq 1 -and $texts[0] -ceq $Expected)))
 if(-not $matches -and $RetiringRuntime -and $rid -ceq $RetiringRuntime){return $null}
 Assert-QA $matches 'Actual exact deliberate navigation tooltip text; only original observed retiring runtime may be pending'
 $peer=Owned-HeldPeerProof $tip;Require-VisibleShotPeer $peer $Frame
 $geometry=[ordered]@{left=$peer.left;top=$peer.top;width=$peer.width;height=$peer.height}
 Assert-QA ((InspectorHelp-Same $geometry $Tips[0].geometry) -and $peer.runtimeId -ceq $rid) 'Actual same intentional tooltip peer geometry'
 return [ordered]@{runtimeId=$rid;pid=$peer.pid;type=$peer.type;offscreen=$peer.offscreen;geometry=$geometry;nameMatches=($name -ceq $Expected);textMatches=($texts.Count -eq 1);text=$Expected}
}
# Bounded read-only native diagnostics. A same-process popup is NOT main
# root ownership. Read no foreign title/name/class; never use this to move.
function NavQa-InitializeNativeProbe {
 if(-not ('NavQaNativeProbe47' -as [type])){
 Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Runtime.InteropServices;
public static class NavQaNativeProbe47 {
 [StructLayout(LayoutKind.Sequential)] public struct POINT {public int X,Y;}
 public sealed class Row {public int x,y;public long hit,root,rootOwner,owner,foreground;public uint pid,rootPid;public string hitClass,rootClass;}
 [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr h,uint flags);
 [DllImport("user32.dll")] private static extern IntPtr GetWindow(IntPtr h,uint flag);
 [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)] private static extern int GetClassName(IntPtr h,StringBuilder text,int max);
 static string OwnClass(IntPtr h,uint expected) {
  if(h==IntPtr.Zero||GetWindowThreadProcessId(h,out var p)==0||p!=expected)return null;
  var q=new StringBuilder(96);int n=GetClassName(h,q,q.Capacity);
  if(n<1||n>=q.Capacity-1)return null;string s=q.ToString();
  foreach(char c in s)if(c<32||c>126)return null;return s;
 }
 public static Row Read(int x,int y,uint expected){
  var h=WindowFromPoint(new POINT{X=x,Y=y});var root=h==IntPtr.Zero?IntPtr.Zero:GetAncestor(h,2);
  uint pid=0,rpid=0;if(h!=IntPtr.Zero)GetWindowThreadProcessId(h,out pid);
  if(root!=IntPtr.Zero)GetWindowThreadProcessId(root,out rpid);
  bool owned=pid==expected&&rpid==expected&&expected>0;
  return new Row{x=x,y=y,hit=h.ToInt64(),root=root.ToInt64(),foreground=GetForegroundWindow().ToInt64(),pid=pid,rootPid=rpid,
    rootOwner=owned?GetAncestor(h,3).ToInt64():0,owner=owned?GetWindow(root,4).ToInt64():0,
    hitClass=owned?OwnClass(h,expected):null,rootClass=owned?OwnClass(root,expected):null};
 }
}
'@
 }
}
function NavQa-NativeMain($n,[long]$hwnd,[int]$OwnedPid) {
 return ($n.hit -gt 0 -and $n.root -eq $hwnd -and $n.foreground -eq $hwnd -and $n.pid -eq $OwnedPid -and $n.rootPid -eq $OwnedPid)
}
function NavQa-ReadCandidates([string]$phase,$peer,$frame,$journal){
 $signal='feature-nav-hover-'+$phase
 $start=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($signal+'.request')) $signal
 $null=Read-CaseJson $signal 5
 [byte[]]$raw=Read-BoundedRaw (Canonical-RunnerPath (Join-Path $CaseRoot ($signal+'.json'))) 65536
 $q=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String -ErrorAction Stop
 $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant();$read=[Diagnostics.Stopwatch]::GetTimestamp()
 $snap=[ordered]@{requestTick=$start;readTick=$read;sha256=$hash;receipt=$q;native=@()}
 $journal[$phase]=$snap
 NodeQa-VisualSchema $q @('schema','phase','stage','control','ownerToken','pid','hwnd','visit','scale','target','localRect','frequency','tick','rows')
 Assert-OwnedSafety ($q.schema -ceq 'qa-owned-nav-hover-candidates-v47' -and $q.phase -ceq $phase -and $q.stage -eq 6 -and $q.control -ceq 'Nav1' -and $q.ownerToken -cmatch '^[0-9a-f]{32}$' -and $q.pid -eq $script:p.Id -and $q.hwnd -eq $frame.ownedHwnd -and $q.frequency -eq $journal.frequency -and $q.visit -gt 0 -and $start -le $q.tick -and $q.tick -le $read) 'Actual exact current app navigation proof scope/time'
 $target=NodeQa-ExternalBox $peer
 NodeQa-VisualSchema $q.localRect @('x','y','width','height')
 foreach($k in @('x','y','width','height')){Assert-OwnedSafety (Actual-HeldNumber $q.localRect.$k) 'Finite actual navigation local rectangle'}
 Assert-OwnedSafety ($q.localRect.width -gt 0 -and $q.localRect.height -gt 0 -and (Actual-HeldNumber $q.scale) -and $q.scale -gt 0) 'Actual local geometry and scale positive'
 Assert-OwnedSafety (InspectorHelp-Same $target $q.target) 'Actual app and independent UIA navigation physical bounds exact'
 $rx=[int][Math]::Floor(($target.right-$target.left)/4);$ry=[int][Math]::Floor(($target.bottom-$target.top)/4)
 $cx=[int][Math]::Floor(($target.left+$target.right)/2);$cy=[int][Math]::Floor(($target.top+$target.bottom)/2)
 $want=@(@($cx,$cy),@(($cx-$rx),$cy),@(($cx+$rx),$cy),@($cx,($cy-$ry)),@($cx,($cy+$ry)))
 Assert-OwnedSafety ($rx -ge 4 -and $ry -ge 4 -and $q.rows.Count -eq 5 -and $q.scale -gt 0) 'Exact fixed five finite navigation candidate grid'
 for($i=0;$i -lt 5;$i++){
  $r=$q.rows[$i];NodeQa-VisualSchema $r @('ordinal','x','y','localX','localY','roundTrip','inside','visualDepth','hitPhase','popupGuard','proved')
  Assert-OwnedSafety ($r.ordinal -eq $i+1 -and $r.x -eq $want[$i][0] -and $r.y -eq $want[$i][1] -and $r.x -gt $peer.left -and $r.x -lt $peer.left+$peer.width -and $r.y -gt $peer.top -and $r.y -lt $peer.top+$peer.height -and $r.proved -is [bool]) 'Exact no arbitrary coordinate candidate'
  Assert-OwnedSafety ($r.inside -is [bool] -and $r.roundTrip -is [bool] -and (Actual-HeldNumber $r.localX) -and (Actual-HeldNumber $r.localY)) 'Actual exact typed candidate coordinates and geometry'
  $inside=$r.localX -gt $q.localRect.x -and $r.localX -lt ($q.localRect.x+$q.localRect.width) -and $r.localY -gt $q.localRect.y -and $r.localY -lt ($q.localRect.y+$q.localRect.height)
  Assert-OwnedSafety ($r.inside -eq $inside) 'Actual local interior recomputed from candidate geometry'
  $guard=NodeQa-ValidatePopupGuard $r.popupGuard $target $r.x $r.y -NeutralMoveOnly
  $matched=$r.inside -eq $true -and $r.roundTrip -eq $true -and $r.hitPhase -ceq 'matched' -and $null -ne $r.visualDepth -and (NodeQa-VisualInt $r.visualDepth) -and $r.visualDepth -ge 0 -and $r.visualDepth -le 15 -and $guard
  Assert-OwnedSafety ($r.proved -eq $matched) 'Same exact app full-root hit and safe popup candidate'
  $n=[NavQaNativeProbe47]::Read([int]$r.x,[int]$r.y,[uint32]$script:p.Id);$snap.native+=@($n)
 }
 return $snap
}
function NavQa-ChooseCandidate($a,$b,$peer,$frame,$journal){
 foreach($k in @('schema','stage','control','ownerToken','pid','hwnd','visit','scale','target','localRect','frequency')){Assert-OwnedSafety (InspectorHelp-Same $a.receipt.$k $b.receipt.$k) 'Actual same app current Nav1 and visit/geometry on independent recheck'}
 $pick=$null
 # Actual #334 compact tooltip 92 px at 96 DPI, centered on current
 # pointer; its leftmost 9px lay outside the app frame. Choose the original
 # right quarter BEFORE any input and only if the known width can fit.
 # This is a preparation constraint, never a substitute for actual tooltip.
 $half=[math]::Ceiling(46*$b.receipt.scale)
 foreach($i in @(2,0,3,4,1)){
  $x=$a.receipt.rows[$i];$y=$b.receipt.rows[$i];$pre=$a.native[$i];$post=$b.native[$i]
  if($y.x-$half -lt $frame.frame.left+2 -or $y.x+$half -gt $frame.frame.right-2){continue}
  # No owner/root-owner fallback. Strict original main root on BOTH reads.
  if($x.proved -and $y.proved -and (NavQa-NativeMain $pre $frame.ownedHwnd $script:p.Id) -and (NavQa-NativeMain $post $frame.ownedHwnd $script:p.Id) -and
     (InspectorHelp-Same $pre $post) -and $x.x -eq $y.x -and $x.y -eq $y.y -and $x.localX -eq $y.localX -and $x.localY -eq $y.localY -and $x.visualDepth -eq $y.visualDepth -and
     $x.popupGuard.focusKind -ceq $y.popupGuard.focusKind -and $x.popupGuard.focusToken -ceq $y.popupGuard.focusToken){$pick=$i+1;break}
 }
 Assert-OwnedSafety ($null -ne $pick) 'No exact jointly proved owned main-root Nav1 hover candidate with measured tooltip-width room (no cursor movement)'
 $journal.candidateOrdinal=$pick
 return $b.receipt.rows[$pick-1]
}
function NavQa-ParkRead([string]$signal,$d){
 $d.requestTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($signal+'.request')) $signal
 $null=Read-CaseJson $signal 5
 [byte[]]$raw=Read-BoundedRaw (Canonical-RunnerPath (Join-Path $CaseRoot ($signal+'.json'))) 65536
 $d.receipt=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String -ErrorAction Stop
 $d.sha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant();$d.readTick=[Diagnostics.Stopwatch]::GetTimestamp()
 return $d.receipt
}
# Only the exact previously admitted, closing, noninteractive neutral-title
# tooltip may be observed during settlement. This never authorizes input.
function NavQa-ClosingTooltip($pre,$s){
 $a=$pre.popupGuard;$g=$s.popupGuard
 return ($a.allowed -eq $true -and $a.popupCount -eq 1 -and $a.childType -ceq 'ToolTip' -and $null -ne $a.popupToken -and $null -ne $pre.popupChildToken -and
  $g.allowed -eq $false -and $g.phase -ceq 'popup-interactivity' -and $g.popupCount -eq 1 -and $g.popupToken -ceq $a.popupToken -and $s.popupChildToken -ceq $pre.popupChildToken -and
  $g.childType -ceq 'ToolTip' -and $g.observedType -ceq 'Microsoft.UI.Xaml.Controls.ToolTip' -and $g.popupRoot -eq $true -and $g.childRoot -eq $true -and
  $g.popupOpen -eq $true -and $g.childOpen -eq $false -and $g.childLoaded -eq $true -and $g.childVisible -eq $true -and $g.contentString -eq $true -and
  $g.hitTestVisible -eq $false -and $g.tabStop -eq $false -and $g.lightDismiss -eq $false -and $g.peerType -ceq 'None' -and
  $null -eq $g.peerFocusable -and $null -eq $g.peerHasFocus -and $null -eq $g.visualBounds -and $null -eq $g.peerBounds -and $null -eq $g.unionBounds -and $null -eq $g.errorHResult -and
  (NodeQa-BoxSame $g.target $a.target) -and $g.parkX -eq $a.parkX -and $g.parkY -eq $a.parkY -and $g.focusInTarget -eq $a.focusInTarget)
}
function NavQa-ParkEvidence($v,$frame,$peer,[long]$ExpectedVisit,$j,$prior=$null){
 NodeQa-VisualSchema $v @('ownerToken','pid','hwnd','visit','scale','titleX','titleY','titleWidth','titleHeight','x','y','localX','localY','topmost','titleBounds','frequency','tick','popupGuard','popupChildToken')
 Assert-OwnedSafety ($v.ownerToken -cmatch '^[0-9a-f]{32}$' -and $v.pid -eq $script:p.Id -and $v.hwnd -eq $frame.ownedHwnd -and (NodeQa-VisualInt $v.visit) -and $v.visit -eq $ExpectedVisit -and $v.frequency -eq $j.frequency -and $v.topmost -cin @('TitleBarContent','AppTitleBar')) 'Exact same owned neutral title scope'
 foreach($k in @('scale','titleX','titleY','titleWidth','titleHeight','localX','localY')){Assert-OwnedSafety (Actual-HeldNumber $v.$k) 'Actual finite neutral title geometry'}
 $q=$v.titleBounds;NodeQa-VisualSchema $q @('left','top','right','bottom')
 Assert-OwnedSafety ($v.scale -gt 0 -and $v.titleWidth -ge 64 -and [Math]::Abs($v.titleHeight-48) -le 1 -and
  $v.localX -gt $v.titleX+16 -and $v.localX -lt $v.titleX+32 -and $v.localY -gt $v.titleY+8 -and $v.localY -lt ($v.titleY+$v.titleHeight-8) -and
  (NodeQa-VisualInt $v.x) -and (NodeQa-VisualInt $v.y) -and (NodeQa-VisualInt $v.tick) -and
  $q.left -ge $frame.frame.left -and $q.top -ge $frame.frame.top -and $q.right -le $frame.frame.right -and $q.bottom -le $frame.frame.bottom -and
  $q.right -gt $q.left -and $q.bottom -gt $q.top -and $v.x -gt $q.left -and $v.x -lt $q.right -and $v.y -gt $q.top -and $v.y -lt $q.bottom -and
  $q.bottom -lt $peer.top -and $v.x -gt $frame.frame.left -and $v.x -lt $frame.frame.left+80*$v.scale -and $v.y -gt $frame.frame.top -and $v.y -lt $frame.frame.top+49*$v.scale) 'Actual noninteractive neutral title distinct from navigation target'
 $allowed=NodeQa-ValidatePopupGuard $v.popupGuard $q $v.x $v.y -NeutralMoveOnly
 Assert-OwnedSafety (($allowed -or ($null -ne $prior -and (NavQa-ClosingTooltip $prior $v))) -and
  (($v.popupGuard.popupCount -eq 0 -and $null -eq $v.popupChildToken) -or ($v.popupGuard.popupCount -eq 1 -and $v.popupChildToken -cmatch '^[0-9a-f]{32}$'))) 'Exact safe known neutral-title popup only'
}
function NavQa-VerifyParkSettled($a,$s,$frame,$peer,[long]$ExpectedVisit,$j){
 NodeQa-VisualSchema $s @('schema','moveOnly','physicalInputAuthorized','complete','startTick','endTick','frequency','samples')
 Assert-OwnedSafety ($s.schema -ceq 'qa-nav-neutral-park-settled-v52' -and $s.moveOnly -eq $true -and $s.physicalInputAuthorized -eq $false -and $s.complete -eq $true -and $s.frequency -eq $j.frequency -and $s.samples.Count -ge 3 -and $s.samples.Count -le 32 -and
  $j.settled.requestTick -le $s.startTick -and $s.startTick -le $s.endTick -and $s.endTick -le $j.settled.readTick) 'Actual bounded neutral settlement'
 $cleared=$a.popupGuard.popupCount -eq 0;$closing=$false;$stable=0;$since=0L;$prev=$s.startTick
 for($i=0;$i -lt $s.samples.Count;$i++){
  $q=$s.samples[$i];NavQa-ParkEvidence $q $frame $peer $ExpectedVisit $j $a
  $retiring=NavQa-ClosingTooltip $a $q
  foreach($k in @('ownerToken','pid','hwnd','visit','scale','titleX','titleY','titleWidth','titleHeight','x','y','localX','localY','topmost','titleBounds','frequency')){Assert-OwnedSafety (InspectorHelp-Same $a.$k $q.$k) 'Actual same neutral title geometry/visit'}
  Assert-OwnedSafety ((NodeQa-PopupFocusSame $a.popupGuard $q.popupGuard) -and $a.popupGuard.focusInTarget -eq $q.popupGuard.focusInTarget -and $prev -le $q.tick -and $q.tick -le $s.endTick -and (($q.tick-$s.startTick)*1000.0/$s.frequency) -le 1500) 'Actual unchanged focus and bounded time'
  if($q.popupGuard.popupCount -eq 0){$cleared=$true;if($stable -eq 0){$since=$q.tick};$stable++}
  else{Assert-OwnedSafety (-not $cleared -and $q.popupGuard.popupToken -ceq $a.popupGuard.popupToken -and $q.popupChildToken -ceq $a.popupChildToken -and (-not $closing -or $retiring)) 'Only exact original tooltip may retire without reopening';$closing=$closing -or $retiring;$stable=0}
  $eligible=$stable -ge 3 -and (($q.tick-$since)*1000.0/$s.frequency) -ge 150
  Assert-OwnedSafety ($eligible -eq ($i -eq $s.samples.Count-1)) 'Stop at first exact zero-popup stable group'
  $prev=$q.tick
 }
}
function NavQa-ParkBeforeProbe($frame,$peer,$armed,$journal){
 $j=[ordered]@{schema='nav-neutral-driver-v52';frequency=$journal.frequency;pre=[ordered]@{requestTick=$null;readTick=$null;sha256=$null;receipt=$null};settled=[ordered]@{requestTick=$null;readTick=$null;sha256=$null;receipt=$null};cursorBefore=$null;nativeBefore=$null;moveCount=0;moveTick=$null;moveSucceeded=$null;afterMove=$null;afterSettle=$null;complete=$false}
 $journal.park=$j
 $p=NavQa-ParkRead 'feature-nav-park' $j.pre
 NodeQa-VisualSchema $p @('schema','moveOnly','physicalInputAuthorized','evidence')
 Assert-OwnedSafety ($p.schema -ceq 'qa-nav-neutral-park-v52' -and $p.moveOnly -eq $true -and $p.physicalInputAuthorized -eq $false) 'Only neutral cursor movement authorized'
 $a=$p.evidence;NavQa-ParkEvidence $a $frame $peer $armed.view.navGeneration $j
 Assert-OwnedSafety ($j.pre.requestTick -le $a.tick -and $a.tick -le $j.pre.readTick) 'Actual exact pre park chronology'
 $x=[int]$a.x;$y=[int]$a.y;$j.nativeBefore=[ReviewQaPointer28]::At($x,$y);$n=$j.nativeBefore
 Assert-OwnedSafety ($n.x -eq $x -and $n.y -eq $y -and $n.hit -gt 0 -and $n.root -eq $frame.ownedHwnd -and $n.foreground -eq $frame.ownedHwnd -and $n.pid -eq $script:p.Id) 'Exact native owned main root at neutral point'
 $j.cursorBefore=NodeQa-NeutralReadCursor
 $mustMove=$j.cursorBefore.x -ne $x -or $j.cursorBefore.y -ne $y
 Assert-OwnedSafety ($a.popupGuard.popupCount -eq 0 -or $mustMove) 'Actual prior popup can only be retired by real disjoint cursor motion'
 Assert-OwnedSafety (([Diagnostics.Stopwatch]::GetTimestamp()-$a.tick)*1000.0/$a.frequency -le 500) 'Fresh neutral proof before motion'
 if($mustMove){
  $j.moveCount=1;$j.moveTick=[Diagnostics.Stopwatch]::GetTimestamp();$j.moveSucceeded=[ReviewQaPointer28]::SetCursorPos($x,$y)
  Assert-OwnedSafety $j.moveSucceeded 'Actual one title cursor motion only'
 }
 $j.afterMove=ReviewQa-PhysicalState $x $y;ReviewQa-RequirePhysicalState $j.afterMove $x $y $frame.ownedHwnd $script:p.Id $false $false $false $false
 $s=NavQa-ParkRead 'feature-nav-park-settled' $j.settled
 NavQa-VerifyParkSettled $a $s $frame $peer $armed.view.navGeneration $j
 $j.afterSettle=ReviewQa-PhysicalState $x $y;ReviewQa-RequirePhysicalState $j.afterSettle $x $y $frame.ownedHwnd $script:p.Id $false $false $false $false
 Assert-OwnedSafety (InspectorHelp-Same (Inspector-ReadShotFrame) $frame) 'Actual unchanged owned frame after neutral title'
 $j.complete=$true
}
function NavShortcut-ReturnLibrary($Armed) {
 Assert-QA ($Mode -ceq 'navigation-visits' -and $Locale -ceq 'zh' -and $Layout -ceq 'compact') 'Exact original compact navigation case only'
 ReviewQa-EnsurePhysicalInput
 $frame=Inspector-ReadShotFrame
 $priorDpi=[BatchAWindowCapture]::EnterPhysicalPixels();$failed=$null
 $proof=[ordered]@{schema='nav-shortcut-native-v57';motion=$null;park=$null;probe=$null;recheck=$null;candidateOrdinal=$null;completed=$false;frequency=[Diagnostics.Stopwatch]::Frequency;ownedHwnd=$frame.ownedHwnd;ownedPid=$script:p.Id;frame=$frame.frame;peer=$null;accelerator=$null;selectedBefore=$null;selectedAfter=$null;before=$null;nativeBefore=$null;initialTips=$null;moveTick=$null;moveCount=0;moveSucceeded=$null;afterMove=$null;sampleStartTick=$null;samples=@();tipBeforeShot=$null;tipAfterShot=$null;shotBeforeTick=$null;shotAfterTick=$null;keyFocus=$null;keyBegin=$null;keyEnd=$null;keyAfter=$null;selectionTick=$null}
 $samples=[Collections.Generic.List[object]]::new()
 try{
  $nav=Find-OwnedUniqueId Nav1 2;Require-Owned $nav;$peer=Owned-HeldPeerProof $nav;$proof.peer=$peer
  $accelerator=$nav.Current.AcceleratorKey;$proof.accelerator=$accelerator
  Assert-QA ($peer.id -ceq 'Nav1' -and $peer.name -ceq '订阅' -and $peer.type -ceq 'ControlType.RadioButton' -and $peer.enabled -and -not $peer.offscreen -and $accelerator -ceq 'Ctrl+3') 'Actual localized navigation tooltip anchor with accessible shortcut'
  Require-VisibleShotPeer $peer $frame.frame
  $selection=$null;Assert-QA ($nav.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$selection)) 'Actual nav selection pattern'
  $proof.selectedBefore=[bool]([System.Windows.Automation.SelectionItemPattern]$selection).Current.IsSelected
  Assert-QA (-not $proof.selectedBefore) 'Actual prior settings visit, target not yet selected'
  NavQa-InitializeNativeProbe
  NavQa-ParkBeforeProbe $frame $peer $Armed $proof
  $a=NavQa-ReadCandidates 'probe' $peer $frame $proof
  $latest=Find-OwnedUniqueId Nav1 2;Require-Owned $latest
  Assert-OwnedSafety (InspectorHelp-Same (Owned-HeldPeerProof $latest) $peer) 'Actual same current external nav peer before app recheck'
  $b=NavQa-ReadCandidates 'recheck' $peer $frame $proof
  $chosen=NavQa-ChooseCandidate $a $b $peer $frame $proof
  Assert-OwnedSafety ($Armed.view.page -ceq '3' -and $b.receipt.visit -eq $Armed.view.navGeneration) 'Actual exact armed navigation visit and page'
  $x=[int]$chosen.x;$y=[int]$chosen.y
  Require-Owned $latest
  Assert-OwnedSafety (InspectorHelp-Same (Owned-HeldPeerProof $latest) $peer) 'Actual same current external nav peer immediately before movement'
  $proof.before=NodeQa-NeutralReadCursor;$proof.nativeBefore=[ReviewQaPointer28]::At($x,$y)
  $nativeSelected=$b.native[$proof.candidateOrdinal-1]
  Assert-OwnedSafety ($proof.nativeBefore.hit -eq $nativeSelected.hit -and $proof.nativeBefore.root -eq $nativeSelected.root -and $proof.nativeBefore.foreground -eq $nativeSelected.foreground -and $proof.nativeBefore.pid -eq $nativeSelected.pid -and ([Diagnostics.Stopwatch]::GetTimestamp()-$b.receipt.tick)*1000.0/$b.receipt.frequency -le 750) 'Actual fresh app visual and native selected point before hover' 
  Assert-OwnedSafety ($proof.nativeBefore.pid -eq $script:p.Id -and $proof.nativeBefore.root -eq $frame.ownedHwnd -and $proof.nativeBefore.foreground -eq $frame.ownedHwnd -and $proof.nativeBefore.hit -gt 0 -and $proof.nativeBefore.x -eq $x -and $proof.nativeBefore.y -eq $y) 'Actual same owned foreground at explicit navigation hover'
  $proof.initialTips=@(Inspector-ReadTooltips)
  Assert-QA ($proof.initialTips.Count -le 1) 'Actual at most one prior observed tooltip may retire'
  $retiring=if($proof.initialTips.Count -eq 1){$proof.initialTips[0].runtimeId}else{$null}
  $cursorFinal=NodeQa-NeutralReadCursor;$nativeFinal=[ReviewQaPointer28]::At($x,$y)
  Assert-OwnedSafety ((InspectorHelp-Same $cursorFinal $proof.before) -and (InspectorHelp-Same $nativeFinal $proof.nativeBefore)) 'Actual exact native/physical target and clean cursor unchanged immediately before sole move'
  $proof.before=$cursorFinal;$proof.nativeBefore=$nativeFinal
  $proof.moveTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-OwnedSafety (($proof.moveTick-$b.receipt.tick)*1000.0/$b.receipt.frequency -le 750) 'Actual app proof still fresh at physical hover boundary'
  Assert-OwnedSafety ($proof.before.x -ne $x -or $proof.before.y -ne $y) 'Actual distinct prior parked point before one genuine navigation hover'
  $desk=[ReviewQaPointer28]::GetDesk()
  $proof.motion=[ordered]@{desk=$desk;normalX=[ReviewQaPointer28]::Normalize($x,$desk.left,$desk.width);normalY=[ReviewQaPointer28]::Normalize($y,$desk.top,$desk.height);flags=57345;inputCount=$null;cursor=$null;endTick=$null}
  $cursorLatest=NodeQa-NeutralReadCursor;$nativeLatest=[ReviewQaPointer28]::At($x,$y)
  Assert-OwnedSafety ((InspectorHelp-Same $cursorLatest $proof.before) -and (InspectorHelp-Same $nativeLatest $proof.nativeBefore)) 'Actual fresh exact clean cursor and native endpoint after desktop preparation'
  $proof.before=$cursorLatest;$proof.nativeBefore=$nativeLatest
  $proof.moveTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-OwnedSafety (($proof.moveTick-$b.receipt.tick)*1000.0/$b.receipt.frequency -le 750) 'Actual proof still fresh at exact SendInput dispatch' 
  $proof.moveCount=1;$proof.motion.inputCount=[ReviewQaPointer28]::Move($x,$y,$desk)
  $proof.moveSucceeded=$proof.motion.inputCount -eq 1
  Assert-OwnedSafety $proof.moveSucceeded 'Actual exactly one SendInput navigation pointer movement'
  $cursor=[ReviewQaPointer28+POINT]::new();$clock=[Diagnostics.Stopwatch]::StartNew()
  do{$ok=[ReviewQaPointer28]::GetCursorPos([ref]$cursor) -and $cursor.X -eq $x -and $cursor.Y -eq $y
   if(-not $ok){Start-Sleep -Milliseconds 5}
  }while(-not $ok -and $clock.ElapsedMilliseconds -lt 100)
  $proof.motion.cursor=[ordered]@{x=$cursor.X;y=$cursor.Y;exact=$ok};$proof.motion.endTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-OwnedSafety ($ok -and ($proof.motion.endTick-$proof.moveTick)*1000.0/$proof.frequency -le 100) 'Actual exact navigation hover physical readback within bounded input dispatch'
  $proof.afterMove=NavShortcut-Current $peer $frame $x $y $false
  $proof.sampleStartTick=[Diagnostics.Stopwatch]::GetTimestamp();$clock=[Diagnostics.Stopwatch]::StartNew();$stable=0;$since=0;$old=$null
  do{
   $state=NavShortcut-Current $peer $frame $x $y $false
   $tips=@(Inspector-ReadTooltips)
   # A prior hover tooltip can still be retiring. Do not treat unrelated
   # text or a foreign/unknown tooltip as affirmative evidence. Only the
   # exact locale string, owner and visible peer can complete this stage.
   $tip=NavShortcut-ReadExactTip $tips '订阅 (Ctrl+3)' $frame.frame $retiring
   if($null -ne $tip -or $tips.Count -eq 0){$retiring=$null}
   $after=NavShortcut-Current $peer $frame $x $y $false
   $tick=[Diagnostics.Stopwatch]::GetTimestamp()
   $row=[ordered]@{tick=$tick;state=$state;after=$after;visibleTips=$tips;tip=$tip};$samples.Add($row)
   if($null -ne $tip){if($stable -eq 0 -or -not(InspectorHelp-Same $old $tip)){$since=$tick;$stable=0};$stable++}else{$stable=0}
   $old=$tip
   if($stable -ge 3 -and ($tick-$since)*1000.0/$proof.frequency -ge 150){break}
   Start-Sleep -Milliseconds 75
  }while($samples.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds -lt 2500)
  Assert-QA ($stable -ge 3 -and ($tick-$since)*1000.0/$proof.frequency -ge 150 -and $clock.Elapsed.TotalMilliseconds -le 2500) 'Actual deliberate navigation tooltip discoverability'
  $proof.tipBeforeShot=NavShortcut-ReadExactTip @(Inspector-ReadTooltips) '订阅 (Ctrl+3)' $frame.frame $null
  Assert-QA ($null -ne $proof.tipBeforeShot -and (InspectorHelp-Same $old $proof.tipBeforeShot)) 'Actual same exact intentional navigation tooltip before capture'
  $null=NavShortcut-Current $peer $frame $x $y $false
  $proof.shotBeforeTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Save-Shot 'feature-6-return-library-shortcut-hover' @($peer)
  $proof.shotAfterTick=[Diagnostics.Stopwatch]::GetTimestamp()
  $null=NavShortcut-Current $peer $frame $x $y $false
  $proof.tipAfterShot=NavShortcut-ReadExactTip @(Inspector-ReadTooltips) '订阅 (Ctrl+3)' $frame.frame $null
  Assert-QA (InspectorHelp-Same $proof.tipBeforeShot $proof.tipAfterShot) 'Actual same tooltip before/after one optical capture'
  # Actual user shortcut. No application handler invocation and no
  # programmatic selection fallback. Original app stage must record the
  # corresponding real page visit and original screenshots/durable state.
  $null=NavShortcut-Current $peer $frame $x $y $false
  $focus=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focus
  Assert-OwnedSafety ($focus.Current.HasKeyboardFocus -and [BatchAWindowCapture]::GetForegroundWindow() -eq [IntPtr]$frame.ownedHwnd) 'Actual owned keyboard focus immediately before shortcut'
  $proof.keyFocus=[ordered]@{pid=$focus.Current.ProcessId;runtimeId=($focus.GetRuntimeId()-join ':');keyboardFocus=[bool]$focus.Current.HasKeyboardFocus;hwnd=$frame.ownedHwnd}
  $proof.keyBegin=[Diagnostics.Stopwatch]::GetTimestamp()
  [System.Windows.Forms.SendKeys]::SendWait('^3')
  $proof.keyEnd=[Diagnostics.Stopwatch]::GetTimestamp()
  $proof.keyAfter=ReviewQa-PhysicalState $x $y
  ReviewQa-RequirePhysicalState $proof.keyAfter $x $y $frame.ownedHwnd $script:p.Id $false $false $false $false
  $wait=[Diagnostics.Stopwatch]::StartNew()
  do{
   $nav=Find-OwnedUniqueId Nav1 2;Require-Owned $nav
   Assert-QA ((InspectorHelp-Same $peer (Owned-HeldPeerProof $nav)) -and $nav.Current.AcceleratorKey -ceq 'Ctrl+3') 'Same actual navigation peer after shortcut'
   $selection=$null;Assert-QA ($nav.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$selection)) 'Actual nav pattern after key'
   $proof.selectedAfter=[bool]([System.Windows.Automation.SelectionItemPattern]$selection).Current.IsSelected
   if($proof.selectedAfter){break};Start-Sleep -Milliseconds 50
  }while($wait.Elapsed.TotalMilliseconds -lt 1500)
  Assert-QA ($proof.selectedAfter -and $wait.Elapsed.TotalMilliseconds -le 1500) 'Actual Ctrl+3 selected library, no fallback'
  $null=NavShortcut-Current $peer $frame $x $y $true;$proof.selectionTick=[Diagnostics.Stopwatch]::GetTimestamp()
  $proof.completed=$true
 }catch{$failed=$_;throw}finally{
  [BatchAWindowCapture]::LeavePhysicalPixels($priorDpi)
  $proof.samples=@($samples.ToArray())
  try{Write-NewUtf8 (Join-Path $EvidenceRoot 'feature-nav-shortcut.json') ($proof|ConvertTo-Json -Depth 20)}catch{if($null -eq $failed){throw};Write-Warning 'Actual shortcut evidence unavailable; original failure preserved'}
 }
 return [ordered]@{visit='1';shortcut='Ctrl+3'}
}
