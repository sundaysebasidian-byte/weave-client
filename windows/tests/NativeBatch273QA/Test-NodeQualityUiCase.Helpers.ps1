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
# V34 target-only app visual proof: external native ownership and exact
# current managed row remain mandatory; app topmost proof and passive actual
# pointer receipts replace the *failed* external proxy HitTest in this target.
function NodeQa-VisualInt($Value){return ($Value -is [int] -or $Value -is [long] -or $Value -is [uint32] -or $Value -is [uint64])}
function NodeQa-VisualSchema($Value,[string[]]$Keys){
 Assert-OwnedSafety ($null -ne $Value -and @($Value.PSObject.Properties.Name).Count -eq $Keys.Count -and @($Keys|Where-Object{$_ -cnotin $Value.PSObject.Properties.Name}).Count -eq 0) 'exact bounded app visual proof schema'
}
function NodeQa-ReadVisualProof([string]$Suffix){
 Assert-OwnedSafety ($Suffix -cin @('before','after-park','events','diagnostic-finished')) 'exact isolated app visual receipt suffix'
 $name='node-quality-7-invalid-hit-'+$Suffix
 $null=Read-CaseJson $name 2
 $path=Canonical-RunnerPath (Join-Path $CaseRoot ($name+'.json'))
 [byte[]]$raw=Read-BoundedRaw $path 65536
 $p=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String -ErrorAction Stop
 return [ordered]@{receipt=$p;sha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant()}
}
function NodeQa-FreshVisualManaged($El,$Row){
 Require-Owned $El;$now=Owned-HeldPeerProof $El
 Assert-OwnedSafety ((Same-HeldIdentity $Row $now) -and -not $now.offscreen -and $now.enabled -and $now.id -ceq 'TypedQa-bad' -and $now.type -ceq 'ControlType.ListItem' -and $El.Current.ControlType.Id -eq 50007) 'actual same current exact owned Bad ListItem'
 Require-SameShotAnchor $Row $now;Require-VisibleShotPeer $now $script:heldInitialViewport.frame
 return $now
}
function NodeQa-ValidateAppVisualHit($Proof,$Row,[long]$Hwnd,[int]$X,[int]$Y){
 NodeQa-VisualSchema $Proof @('schema','caseId','stage','tag','ownerToken','phase','errorHResult','proved','sameCurrentReference','evidence')
 Assert-OwnedSafety ($Proof.schema -ceq 'qa-owned-app-visual-hit-v1' -and $Proof.caseId -ceq 'typed-node-quality-selection-zh-compact' -and (NodeQa-VisualInt $Proof.stage) -and $Proof.stage -eq 7 -and $Proof.tag -ceq 'TypedQa-bad' -and $Proof.ownerToken -is [string] -and $Proof.ownerToken -cmatch '^[0-9a-f]{32}$' -and $Proof.phase -ceq 'matched' -and $null -eq $Proof.errorHResult -and $Proof.proved -is [bool] -and $Proof.proved -and $Proof.sameCurrentReference -is [bool] -and $Proof.sameCurrentReference) 'actual current app-owned topmost proof not established'
 $v=$Proof.evidence
 NodeQa-VisualSchema $v @('recordId','pid','hwnd','scale','left','top','right','bottom','x','y','localX','localY','rowX','rowY','rowWidth','rowHeight','visualDepth','tick','frequency')
 Assert-OwnedSafety ($v.recordId -is [string] -and $v.recordId.Length -ge 1 -and $v.recordId.Length -le 128) 'actual exact synthetic current record identity'
 foreach($k in @('pid','hwnd','left','top','right','bottom','x','y','visualDepth','tick','frequency')){Assert-OwnedSafety (NodeQa-VisualInt $v.$k) 'actual app visual integer field'}
 foreach($k in @('scale','localX','localY','rowX','rowY','rowWidth','rowHeight')){Assert-OwnedSafety (Actual-HeldNumber $v.$k) 'actual app visual finite geometry'}
 Assert-OwnedSafety ($v.pid -eq $script:p.Id -and $v.hwnd -eq $Hwnd -and $v.scale -gt 0 -and $v.rowWidth -gt 0 -and $v.rowHeight -gt 0 -and $v.x -eq $X -and $v.y -eq $Y -and $v.visualDepth -ge 0 -and $v.visualDepth -lt 16 -and $v.frequency -eq [Diagnostics.Stopwatch]::Frequency -and $v.tick -gt 0 -and $v.tick -le [Diagnostics.Stopwatch]::GetTimestamp()) 'actual app visual owned coordinates, depth and stopwatch'
 Assert-OwnedSafety ($v.left -eq [Math]::Round([double]$Row.left,[MidpointRounding]::ToEven) -and $v.top -eq [Math]::Round([double]$Row.top,[MidpointRounding]::ToEven) -and $v.right -eq [Math]::Round([double]($Row.left+$Row.width),[MidpointRounding]::ToEven) -and $v.bottom -eq [Math]::Round([double]($Row.top+$Row.height),[MidpointRounding]::ToEven) -and $X -gt $v.left -and $X -lt $v.right -and $Y -gt $v.top -and $Y -lt $v.bottom -and $v.localX -gt $v.rowX -and $v.localX -lt ($v.rowX+$v.rowWidth) -and $v.localY -gt $v.rowY -and $v.localY -lt ($v.rowY+$v.rowHeight)) 'actual same app/UIA rounded physical rectangle and strict interior'
}
function NodeQa-ValidateVisualEventPair($Proof,$AfterPark,$Physical){
 NodeQa-VisualSchema $Proof @('schema','ownerToken','pid','hwnd','stage','detached','detachConfirmed','complete','unsafeObserved','firstFailure','failureHResult','postReleaseTerminalEvents','frequency','endTick','events')
 $v=$AfterPark.evidence
 Assert-OwnedSafety ($Proof.schema -ceq 'qa-owned-app-visual-events-v1' -and $Proof.ownerToken -ceq $AfterPark.ownerToken -and (NodeQa-VisualInt $Proof.pid) -and $Proof.pid -eq $Physical.ownedPid -and (NodeQa-VisualInt $Proof.hwnd) -and $Proof.hwnd -eq $Physical.ownedHwnd -and (NodeQa-VisualInt $Proof.stage) -and $Proof.stage -eq 7 -and $Proof.detached -is [bool] -and $Proof.detached -and $Proof.detachConfirmed -is [bool] -and $Proof.detachConfirmed -and $Proof.complete -is [bool] -and $Proof.complete -and $Proof.unsafeObserved -is [bool] -and -not $Proof.unsafeObserved -and $null -eq $Proof.firstFailure -and $null -eq $Proof.failureHResult -and (NodeQa-VisualInt $Proof.postReleaseTerminalEvents) -and $Proof.postReleaseTerminalEvents -ge 0 -and $Proof.postReleaseTerminalEvents -le 4 -and (NodeQa-VisualInt $Proof.frequency) -and $Proof.frequency -eq $v.frequency -and (NodeQa-VisualInt $Proof.endTick) -and $Proof.events -is [array] -and $Proof.events.Count -eq 2) 'actual complete passive event observation/detach'
 $keys=@('Kind','PointerId','Mouse','Left','Right','Ctrl','Shift','Alt','X','Y','Tick','SourceDepth','SameCurrentRow','Valid')
 foreach($event in $Proof.events){
  NodeQa-VisualSchema $event $keys
  foreach($k in @('PointerId','X','Y','Tick','SourceDepth')){Assert-OwnedSafety (NodeQa-VisualInt $event.$k) 'actual app pointer numeric event'}
  foreach($k in @('Mouse','Left','Right','Ctrl','Shift','Alt','SameCurrentRow','Valid')){Assert-OwnedSafety ($event.$k -is [bool]) 'actual app pointer event Boolean'}
  Assert-OwnedSafety ($event.PointerId -gt 0 -and $event.X -eq $v.x -and $event.Y -eq $v.y -and $event.SourceDepth -ge 0 -and $event.SourceDepth -lt 16 -and $event.Mouse -and -not $event.Right -and -not $event.Ctrl -and -not $event.Shift -and -not $event.Alt -and $event.SameCurrentRow -and $event.Valid) 'actual app pointer same exact owned reference/coordinate/device/modifiers'
 }
 $p=$Proof.events[0];$u=$Proof.events[1]
 Assert-OwnedSafety ($p.Kind -ceq 'pressed' -and $u.Kind -ceq 'released' -and $p.Left -and -not $u.Left -and $p.PointerId -eq $u.PointerId -and $v.tick -le $Physical.down.tick -and $Physical.down.tick -le $p.Tick -and $p.Tick -le $Physical.up.tick -and $Physical.up.tick -le $u.Tick -and $p.Tick -lt $u.Tick -and $u.Tick -le $Proof.endTick -and $Proof.endTick -le [Diagnostics.Stopwatch]::GetTimestamp() -and (($Physical.down.tick-$v.tick)*1000.0/$v.frequency) -le 500 -and (($Proof.endTick-$v.tick)*1000.0/$v.frequency) -le 1000) 'actual original physical down/up and in-app press/release chronology'
}

# V35 separate diagnostic only: original application proof is matched or
# adverse; neither result ever authorizes stage7 physical input.
function NodeQa-V35PhaseNames {
 return @('scope','root-get','root-host-visible','root-content','root-list','record','record-items','container-find','container-owner','container-loaded','container-enabled','container-hit-test','container-visible','container-root','container-tag','geometry-scale','geometry-transform','geometry-width','geometry-height','geometry-bounds','geometry-converter','geometry-screen-bounds','geometry-center','geometry-local','geometry-roundtrip','popup-query','popup-count','topmost-query','topmost-enumerate','topmost-ancestry','ancestry-root','ancestry-parent','window','matched')
}
function NodeQa-V35InspectBefore($Proof,$Row,[long]$Hwnd,[int]$X,[int]$Y){
 NodeQa-VisualSchema $Proof @('schema','caseId','stage','tag','ownerToken','phase','errorHResult','proved','sameCurrentReference','evidence')
 Assert-OwnedSafety ($Proof.schema -ceq 'qa-owned-app-visual-hit-v1' -and $Proof.caseId -ceq 'typed-node-quality-selection-zh-compact' -and (NodeQa-VisualInt $Proof.stage) -and $Proof.stage -eq 7 -and $Proof.tag -ceq 'TypedQa-bad' -and $Proof.ownerToken -is [string] -and $Proof.ownerToken -cmatch '^[0-9a-f]{32}$' -and $Proof.phase -is [string] -and $Proof.proved -is [bool] -and $Proof.sameCurrentReference -is [bool]) 'actual exact original visual phase receipt'
 if($Proof.proved){
  NodeQa-ValidateAppVisualHit $Proof $Row $Hwnd $X $Y
  return 'original-single-proof-matched'
 }
 Assert-OwnedSafety (-not $Proof.sameCurrentReference -and $null -eq $Proof.evidence -and $Proof.phase -cne 'matched') 'actual adverse original proof remains denied'
 $phases=NodeQa-V35PhaseNames
 if($Proof.phase.StartsWith('capture-exception-',[StringComparison]::Ordinal)){
  $site=$Proof.phase.Substring('capture-exception-'.Length)
  Assert-OwnedSafety ($site -cin $phases -and (NodeQa-VisualInt $Proof.errorHResult) -and $Proof.errorHResult -ge [int]::MinValue -and $Proof.errorHResult -lt 0) 'actual exact failed API phase and HRESULT'
  return 'original-proof-api-exception'
 }
 Assert-OwnedSafety ($Proof.phase -cin @('scope','root-get','root-host-visible','root-content','root-list','record','record-items','container-find','container-owner','container-loaded','container-enabled','container-hit-test','container-visible','container-root','container-tag','geometry-bounds','geometry-screen-bounds','geometry-local','geometry-roundtrip','popup-count','topmost-ancestry','ancestry-root','ancestry-parent','window') -and $null -eq $Proof.errorHResult) 'actual exact original predicate adverse without exception'
 return 'original-proof-predicate-denied'
}
function NodeQa-V35ReadOnlyRow {
 $el=Find-OwnedUniqueId TypedQa-bad;Require-Owned $el
 $identity=Owned-HeldPeerProof $el;$clock=[Diagnostics.Stopwatch]::StartNew()
 $proof=[ordered]@{schema='typed-owned-hold-viewport-v1';allowPageScroll=$true;identity=$identity;rows=@();groups=@();moves=@();finalIndex=$null}
 $script:activeHeldProbe=$proof;$script:lastHeldProbe=$null;$script:activeHeldClock=$clock
 # The exact previous #294/#295/#296 raw starts outside the clip and
 # performed one original owned LargeDecrement. This sole inherited fixture
 # preparation is permitted, not authorization for a physical input action.
 $r=Wait-HeldStable $el 'TypedQa-bad' $true $clock $proof $identity
 if($r.row.coverage.direction -cne 'Fit'){
  Assert-OwnedSafety ($r.row.coverage.direction -ceq 'Decrement' -and (Held-LargeDirection $r.row $false) -ceq 'LargeDecrement' -and $r.row.scrollable -and $null -ne $r.axis -and $r.row.percent -gt 0 -and $proof.moves.Count -eq 0 -and $clock.Elapsed.TotalSeconds -lt 8) 'only exact original one owned LargeDecrement fixture preparation'
  $move=[ordered]@{direction='LargeDecrement';beforeIndex=$proof.rows.Count-1;afterIndex=$null}
  $proof.moves+=@($move)
  $r.axis.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,[System.Windows.Automation.ScrollAmount]::LargeDecrement)
  $next=Wait-HeldStable $r.element 'TypedQa-bad' $true $clock $proof $identity $r.row 'LargeDecrement'
  $move.afterIndex=$proof.rows.Count-1
  Require-HeldMove $r.row $next.row 'LargeDecrement' $false
  $r=$next
 }
 Assert-OwnedSafety ($r.row.coverage.direction -ceq 'Fit' -and $proof.moves.Count -le 1) 'actual read-only probe full row after zero or one prior owned scroll only'
 $proof.finalIndex=$proof.rows.Count-1;$script:lastHeldProbe=$proof
 Require-Owned $r.element
 return [ordered]@{element=$r.element;peer=(Visible-PeerAtProbe $r.element 'Nav1' $false)}
}
function NodeQa-V35ReadCursor {
 $p=[ReviewQaPointer28+POINT]::new();$ok=[ReviewQaPointer28]::GetCursorPos([ref]$p)
 $v=[ordered]@{read=$ok;x=$p.X;y=$p.Y;left=[ReviewQaPointer28]::Held(1);right=[ReviewQaPointer28]::Held(2);ctrl=[ReviewQaPointer28]::Held(17);shift=[ReviewQaPointer28]::Held(16);alt=[ReviewQaPointer28]::Held(18)}
 Assert-OwnedSafety ($v.read -and -not $v.left -and -not $v.right -and -not $v.ctrl -and -not $v.shift -and -not $v.alt) 'actual read-only diagnostic clean physical state'
 return $v
}
function NodeQa-V35ReadOnlyProof {
 $j=[ordered]@{schema='node-app-visual-phase-driver-v35';caseId='typed-node-quality-selection-zh-compact';stage=7;driverFrequency=[Diagnostics.Stopwatch]::Frequency;ownedPid=$script:p.Id;ownedHwnd=$null;row=$null;x=$null;y=$null;nativeBefore=$null;managedBefore=$null;cursorBefore=$null;requestTick=$null;beforeSHA256=$null;beforeReadTick=$null;ownerToken=$null;originalPhase=$null;originalErrorHResult=$null;originalProofOutcome=$null;nativeAfter=$null;managedAfter=$null;cursorAfter=$null;ackTick=$null;finishedSHA256=$null;finishReadTick=$null;physicalInputAuthorized=$false;completed=$false}
 $dpi=$null;$primary=$null
 try{
  Assert-OwnedSafety ($Mode -ceq 'node-quality-selection' -and $script:nodeQaPhysicalOrdinal -eq 0) 'sole isolated read-only V35 stage7 scope'
  $r=NodeQa-V35ReadOnlyRow;$row=$r.peer
  Assert-OwnedSafety ($row.id -ceq 'TypedQa-bad' -and $row.type -ceq 'ControlType.ListItem' -and $row.enabled -and -not $row.offscreen) 'actual exact already visible owned Bad row'
  $j.row=$row;$x=[int]($row.left+$row.width/2);$y=[int]($row.top+$row.height/2);$j.x=$x;$j.y=$y
  $h=Own-Window
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'actual already foreground root; no activation'
  $j.ownedHwnd=[long]$h
  ReviewQa-EnsurePhysicalInput
  $dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
  $j.nativeBefore=[ReviewQaPointer28]::At($x,$y)
  Assert-OwnedSafety ($j.nativeBefore.pid -eq $script:p.Id -and $j.nativeBefore.root -eq [long]$h -and $j.nativeBefore.foreground -eq [long]$h -and $j.nativeBefore.hit -gt 0) 'actual exact read-only native point/root owner'
  $j.managedBefore=NodeQa-FreshVisualManaged $r.element $row
  $j.cursorBefore=NodeQa-V35ReadCursor
  $ready=Read-CaseJson 'ready' 2;Assert-OwnedSafety ((NodeQa-VisualInt $ready.frequency) -and $ready.frequency -eq $j.driverFrequency) 'actual readiness exact stopwatch frequency'
  $sig='node-quality-7-invalid-hit-before';$j.requestTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $read=NodeQa-ReadVisualProof 'before';$j.beforeSHA256=$read.sha256;$j.beforeReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$proof=$read.receipt
  $j.originalProofOutcome=NodeQa-V35InspectBefore $proof $row ([long]$h) $x $y
  $j.ownerToken=$proof.ownerToken;$j.originalPhase=$proof.phase;$j.originalErrorHResult=$proof.errorHResult
  if($proof.proved){Assert-OwnedSafety ($proof.evidence.tick -ge $j.requestTick -and $proof.evidence.tick -le $j.beforeReadTick) 'actual original visual receipt after exact request and before read'}
  # No pointer move, no keyboard, no focus, no Select, no Invoke, no fake
  # event, and no fallback authorization even when original proof matched.
  $j.managedAfter=NodeQa-FreshVisualManaged $r.element $row
  $j.nativeAfter=[ReviewQaPointer28]::At($x,$y)
  foreach($k in @('x','y','hit','root','foreground','pid')){Assert-OwnedSafety ($j.nativeAfter.$k -eq $j.nativeBefore.$k) 'actual same read-only native anchors'}
  $j.cursorAfter=NodeQa-V35ReadCursor
  foreach($k in @('read','x','y','left','right','ctrl','shift','alt')){Assert-OwnedSafety ($j.cursorAfter.$k -eq $j.cursorBefore.$k) 'actual unchanged physical cursor and button/key state across read-only proof'}
  $sig='node-quality-7-invalid-hit-diagnostic-ack';$j.ackTick=[Diagnostics.Stopwatch]::GetTimestamp();Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $doneRead=NodeQa-ReadVisualProof 'diagnostic-finished';$j.finishedSHA256=$doneRead.sha256;$j.finishReadTick=[Diagnostics.Stopwatch]::GetTimestamp();$done=$doneRead.receipt
  NodeQa-VisualSchema $done @('schema','caseId','stage','ownerToken','pid','phase','errorHResult','proved','physicalInputAuthorized','handlersArmed','frequency','endTick')
  Assert-OwnedSafety ($done.schema -ceq 'qa-owned-app-visual-phase-readonly-v35' -and $done.caseId -ceq $j.caseId -and (NodeQa-VisualInt $done.stage) -and $done.stage -eq 7 -and $done.ownerToken -ceq $j.ownerToken -and (NodeQa-VisualInt $done.pid) -and $done.pid -eq $j.ownedPid -and $done.phase -ceq $j.originalPhase -and (($null -eq $done.errorHResult -and $null -eq $j.originalErrorHResult) -or ((NodeQa-VisualInt $done.errorHResult) -and (NodeQa-VisualInt $j.originalErrorHResult) -and $done.errorHResult -eq $j.originalErrorHResult)) -and $done.proved -is [bool] -and $done.proved -eq $proof.proved -and $done.physicalInputAuthorized -is [bool] -and -not $done.physicalInputAuthorized -and $done.handlersArmed -is [bool] -and -not $done.handlersArmed -and (NodeQa-VisualInt $done.frequency) -and $done.frequency -eq $j.driverFrequency -and (NodeQa-VisualInt $done.endTick) -and $j.requestTick -le $j.beforeReadTick -and $j.beforeReadTick -le $j.ackTick -and $j.ackTick -le $done.endTick -and $done.endTick -le $j.finishReadTick) 'actual same owner one original proof and acknowledged read-only finish; no action authorization'
  $j.completed=$true
 }catch{$primary=$_;throw}
 finally{
  if($null -ne $dpi){[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}
  try{
   $raw=$j|ConvertTo-Json -Depth 20 -Compress
   Assert-OwnedSafety ([Text.Encoding]::UTF8.GetByteCount($raw) -le 65536) 'actual bounded read-only diagnostic driver receipt'
   Write-NewUtf8 (Join-Path $EvidenceRoot 'node-v35-visual-phase-driver.json') $raw
  }catch{if($null -eq $primary){throw};Write-Warning 'Original read-only diagnostic failure retained; structured journal may be incomplete'}
 }
}

function NodeQa-Physical([string]$Id,[string]$Kind='Left',[string]$Modifier='None'){
 if($Mode -ceq 'node-quality-selection'){throw 'V35 read-only diagnostic forbids every original stage7 physical action'}
 if($Kind -cnotin @('Left','Right') -or $Modifier -cnotin @('None','Ctrl','Shift')){throw 'closed physical input scope'}
 $script:nodeQaPhysicalOrdinal++;$ordinal=$script:nodeQaPhysicalOrdinal
 $j=[ordered]@{schema='node-native-input-v28';ordinal=$ordinal;phase='locate';completed=$false;failurePhase=$null;kind=$Kind;modifier=$Modifier;ownedPid=$script:p.Id;ownedHwnd=$null;row=$null;nativeHit=$null;peerHit=$null;initial=$null;modifierDown=$null;down=$null;up=$null;modifierUp=$null;action=$null;cleanup=$null}
 $pressed=$false;$key=$false;$dpi=$null;$primary=$null;$hitJournal=$null
 $vk=if($Modifier -ceq 'Ctrl'){17}elseif($Modifier -ceq 'Shift'){16}else{0};$right=$Kind -ceq 'Right';$button=if($right){2}else{1}
 try{
  $r=NodeQa-Visible $Id;$row=$r.peer
  Assert-QA ($row.enabled -and $row.type -ceq 'ControlType.ListItem') 'actual owned clickable row'
  $j.row=$row;$x=[int]($row.left+$row.width/2);$y=[int]($row.top+$row.height/2)
  $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'actual exact owned node foreground root'
  $j.ownedHwnd=[long]$h
  ReviewQa-EnsurePhysicalInput;Add-Type -AssemblyName WindowsBase
  $dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
  $j.phase='hit';$j.nativeHit=[ReviewQaPointer28]::At($x,$y)
  Assert-OwnedSafety ($j.nativeHit.pid -eq $script:p.Id -and $j.nativeHit.root -eq [long]$h -and $j.nativeHit.foreground -eq [long]$h) 'actual node input root/pid/foreground'
  Assert-OwnedSafety ($Mode -ceq 'node-quality-selection' -and $Id -ceq 'TypedQa-bad' -and $Kind -ceq 'Left' -and $Modifier -ceq 'None' -and $ordinal -eq 1 -and $j.nativeHit.hit -gt 0) 'exact isolated app visual target only'
  $hitJournal=[ordered]@{schema='node-app-visual-hit-driver-v1';driverFrequency=[Diagnostics.Stopwatch]::Frequency;ownedPid=$script:p.Id;ownedHwnd=[long]$h;x=$x;y=$y;nativeBefore=$j.nativeHit;managedBefore=$null;beforeSHA256=$null;nativeAfterPark=$null;managedAfterPark=$null;afterParkSHA256=$null;eventsSHA256=$null;phase='before';beforeInputProved=$false;completed=$false}
  $hitJournal.managedBefore=NodeQa-FreshVisualManaged $r.element $row
  $sig='node-quality-7-invalid-hit-before';Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $beforeRead=NodeQa-ReadVisualProof 'before';$hitJournal.beforeSHA256=$beforeRead.sha256;$appBefore=$beforeRead.receipt
  NodeQa-ValidateAppVisualHit $appBefore $row ([long]$h) $x $y
  $j.phase='initial'
  Assert-OwnedSafety ([ReviewQaPointer28]::SetCursorPos($x,$y)) 'actual node physical pointer placement'
  $actual=[ReviewQaPointer28+POINT]::new();$read=[ReviewQaPointer28]::GetCursorPos([ref]$actual)
  $j.initial=[ordered]@{x=$actual.X;y=$actual.Y;read=$read;left=[ReviewQaPointer28]::Held(1);right=[ReviewQaPointer28]::Held(2);ctrl=[ReviewQaPointer28]::Held(17);shift=[ReviewQaPointer28]::Held(16);alt=[ReviewQaPointer28]::Held(18)}
  Assert-OwnedSafety ($read -and $actual.X -eq $x -and $actual.Y -eq $y -and -not $j.initial.left -and -not $j.initial.right -and -not $j.initial.ctrl -and -not $j.initial.shift -and -not $j.initial.alt) 'actual fresh node pointer/modifier state'
  $j.phase='hit-after-park';$hitJournal.phase='after-park'
  $sig='node-quality-7-invalid-hit-after-park';Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $afterRead=NodeQa-ReadVisualProof 'after-park';$hitJournal.afterParkSHA256=$afterRead.sha256;$appAfter=$afterRead.receipt
  NodeQa-ValidateAppVisualHit $appAfter $row ([long]$h) $x $y
  $a=$appBefore.evidence;$b=$appAfter.evidence
  Assert-OwnedSafety ($appBefore.ownerToken -ceq $appAfter.ownerToken -and $a.recordId -ceq $b.recordId -and $a.tick -le $b.tick -and (($b.tick-$a.tick)*1000.0/$b.frequency) -le 500) 'actual same fresh app visual owner/record lease'
  foreach($k in @('pid','hwnd','scale','left','top','right','bottom','x','y','localX','localY','rowX','rowY','rowWidth','rowHeight','frequency')){Assert-OwnedSafety ($a.$k -eq $b.$k) 'actual same current app visual rectangle/root/point'}
  $hitJournal.managedAfterPark=NodeQa-FreshVisualManaged $r.element $row
  $hitJournal.nativeAfterPark=[ReviewQaPointer28]::At($x,$y)
  foreach($k in @('x','y','hit','root','foreground','pid')){Assert-OwnedSafety ($hitJournal.nativeAfterPark.$k -eq $j.nativeHit.$k) 'actual same original owned native hit after pointer park'}
  $hitJournal.beforeInputProved=$true;$hitJournal.phase='before-input'
  $j.peerHit=[ordered]@{proofKind='app-visual-v1';id=$row.id;runtimeId=$row.runtimeId;pid=$script:p.Id;hwnd=[long]$h;x=$x;y=$y;visualDepth=$b.visualDepth;ownerToken=$appAfter.ownerToken}
  $start=[Diagnostics.Stopwatch]::GetTimestamp()
  if($vk){
   $j.phase='modifier-down';$tick=[Diagnostics.Stopwatch]::GetTimestamp();$n=[ReviewQaPointer28]::Key($vk,$false);$key=$n -eq 1
   $j.modifierDown=[ordered]@{vk=$vk;tick=$tick;inputCount=$n;held=$false}
   Assert-OwnedSafety ($key) 'actual node modifier-down SendInput count'
   $clock=[Diagnostics.Stopwatch]::StartNew();do{$held=[ReviewQaPointer28]::Held($vk);if(-not $held){Start-Sleep -Milliseconds 5}}while(-not $held -and $clock.ElapsedMilliseconds -lt 100)
   $j.modifierDown.held=$held;Assert-OwnedSafety ($held) 'actual owned modifier held'
  }
  $j.phase='down';$j.down=[ordered]@{tick=$null;inputCount=$null;held=$false;state=$null}
  $j.down.state=ReviewQa-PhysicalState $x $y;ReviewQa-RequirePhysicalState $j.down.state $x $y ([long]$h) $script:p.Id $false $false ($vk -eq 17) ($vk -eq 16)
  $tick=[Diagnostics.Stopwatch]::GetTimestamp();Assert-OwnedSafety ($hitJournal.beforeInputProved -and $b.tick -le $tick -and (($tick-$b.tick)*1000.0/$b.frequency) -le 500) 'actual fresh app visual lease before real physical down';$j.down.tick=$tick;$n=[ReviewQaPointer28]::Down($right);$pressed=$n -eq 1;$j.down.inputCount=$n
  Assert-OwnedSafety ($pressed) 'actual node button-down SendInput count'
  $clock=[Diagnostics.Stopwatch]::StartNew();do{$held=[ReviewQaPointer28]::Held($button);if(-not $held){Start-Sleep -Milliseconds 5}}while(-not $held -and $clock.ElapsedMilliseconds -lt 100)
  $j.down.held=$held;Assert-OwnedSafety ($held) 'actual node button held';Start-Sleep -Milliseconds 50
  $j.phase='up';$j.up=[ordered]@{tick=$null;inputCount=$null;released=$false;state=$null;keysAfter=$null}
  $j.up.state=ReviewQa-PhysicalState $x $y;ReviewQa-RequirePhysicalState $j.up.state $x $y ([long]$h) $script:p.Id (-not $right) $right ($vk -eq 17) ($vk -eq 16)
  $tick=[Diagnostics.Stopwatch]::GetTimestamp();$j.up.tick=$tick;$n=[ReviewQaPointer28]::Up($right);$j.up.inputCount=$n
  Assert-OwnedSafety ($n -eq 1) 'actual node button-up SendInput count'
  $clock=[Diagnostics.Stopwatch]::StartNew();do{$released=-not [ReviewQaPointer28]::Held($button);if(-not $released){Start-Sleep -Milliseconds 5}}while(-not $released -and $clock.ElapsedMilliseconds -lt 100)
  $j.up.released=$released;$j.up.keysAfter=ReviewQa-PhysicalKeys;if($released){$pressed=$false};Assert-OwnedSafety ($released -and -not $j.up.keysAfter.left -and -not $j.up.keysAfter.right -and $j.up.keysAfter.ctrl -eq ($vk -eq 17) -and $j.up.keysAfter.shift -eq ($vk -eq 16) -and -not $j.up.keysAfter.alt) 'actual node button released and expected modifier preserved'
  if($vk){
   $j.phase='modifier-up';$tick=[Diagnostics.Stopwatch]::GetTimestamp();$n=[ReviewQaPointer28]::Key($vk,$true)
   $j.modifierUp=[ordered]@{vk=$vk;tick=$tick;inputCount=$n;released=$false;keysAfter=$null}
   Assert-OwnedSafety ($n -eq 1) 'actual node modifier-up SendInput count'
   $clock=[Diagnostics.Stopwatch]::StartNew();do{$released=-not [ReviewQaPointer28]::Held($vk);if(-not $released){Start-Sleep -Milliseconds 5}}while(-not $released -and $clock.ElapsedMilliseconds -lt 100)
   $j.modifierUp.released=$released;$j.modifierUp.keysAfter=ReviewQa-PhysicalKeys;if($released){$key=$false};Assert-OwnedSafety ($released -and -not $j.modifierUp.keysAfter.left -and -not $j.modifierUp.keysAfter.right -and -not $j.modifierUp.keysAfter.ctrl -and -not $j.modifierUp.keysAfter.shift -and -not $j.modifierUp.keysAfter.alt) 'actual owned modifier released'
  }
  $end=[Diagnostics.Stopwatch]::GetTimestamp()
  $j.phase='app-events';$hitJournal.phase='app-events'
  $sig='node-quality-7-invalid-hit-finished';Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $eventsRead=NodeQa-ReadVisualProof 'events';$hitJournal.eventsSHA256=$eventsRead.sha256
  NodeQa-ValidateVisualEventPair $eventsRead.receipt $appAfter $j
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
     if([Text.Encoding]::UTF8.GetByteCount($raw) -gt 16384 -or $ordinal -ne 1){throw 'bounded actual app visual hit journal'}
     Write-NewUtf8 (Join-Path $EvidenceRoot 'node-app-visual-hit-driver.json') $raw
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
function DynamicModal-Read([scriptblock]$Reader,[string]$Kind,$Clock){
 $first=DynamicModal-Frame;$view=& $Reader;$last=DynamicModal-Frame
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
function DynamicModal-Capture([string]$Label,[string]$Kind,[scriptblock]$Reader,$RetiredPrior=$null){
 $proof=[ordered]@{schema='dynamic-modal-settle-v37';label=$Label;kind=$Kind;complete=$false;captureStarted=$false;captureCompleted=$false;failurePhase=$null;samples=@();rejectedPrechecks=@();before=$null;after=$null}
 if($null -ne $RetiredPrior){$proof['retiredPrior']=$RetiredPrior}
 $samples=[System.Collections.Generic.List[object]]::new();$rejected=[System.Collections.Generic.List[int]]::new();$clock=[Diagnostics.Stopwatch]::StartNew();$phase='initial';$failed=$null
 try{
  # Preserve the original initial readiness/semantic read (which may have
  # its own existing discovery wait). Only subsequent settling gets 2.5s;
  # parent/app timeouts are unchanged. Every in-bound read must be valid.
  $read=DynamicModal-Read $Reader $Kind $clock;$samples.Add($read.row);DynamicModal-RequireSample $read.row $Kind $RetiredPrior
  $start=$read.row.elapsedMs;$identity=DynamicModal-Identity $read.row $Kind;$key=DynamicModal-Key $read.row;$stable=1;$stableStart=$read.row.elapsedMs
  # A first eligible stable triple is a candidate, not capture admission.
  # The mandatory immediate pre-read must match; a geometry-only change
  # before any shot starts is a real new sample in the same original budget.
  # Semantic/owner/clip changes still fail immediately. No captured retry.
  while($true){
   $phase='settle'
   while($stable -lt 3 -or $read.row.elapsedMs-$stableStart -lt 150){
    Assert-QA ($samples.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds-$start -lt 2500) 'actual dynamic modal layout did not settle within bounded window'
    Start-Sleep -Milliseconds 80
    $read=DynamicModal-Read $Reader $Kind $clock;$samples.Add($read.row);DynamicModal-RequireSample $read.row $Kind $RetiredPrior
    Assert-QA ($read.row.elapsedMs-$start -le 2500 -and (DynamicModal-Identity $read.row $Kind) -ceq $identity) 'actual dynamic modal semantic identity changed or settlement expired'
    $next=DynamicModal-Key $read.row
    if($next -ceq $key){$stable++}else{$stable=1;$key=$next;$stableStart=$read.row.elapsedMs}
   }
   $phase='before';$pre=DynamicModal-Read $Reader $Kind $clock;$proof.before=$pre.row;DynamicModal-RequireSample $pre.row $Kind $RetiredPrior
   Assert-QA ($pre.row.elapsedMs-$start -le 2500 -and (DynamicModal-Identity $pre.row $Kind) -ceq $identity) 'actual dynamic modal semantic identity or deadline changed before capture'
   $next=DynamicModal-Key $pre.row
   if($next -ceq $key){break}
   Assert-QA ($samples.Count -lt 32 -and $clock.Elapsed.TotalMilliseconds-$start -lt 2500) 'actual dynamic modal pre-capture motion exhausted the same bounded window'
   $samples.Add($pre.row);$rejected.Add($samples.Count-1)
   $read=$pre;$key=$next;$stable=1;$stableStart=$pre.row.elapsedMs;$proof.before=$null
  }
  $phase='capture';$proof.captureStarted=$true
  $peers=if($Kind -ceq 'ranking'){@($pre.row.snapshot.peers)}else{@($pre.row.snapshot)}
  Save-Shot $Label $peers
  $proof.captureCompleted=$true;$phase='after'
  $post=DynamicModal-Read $Reader $Kind $clock;$proof.after=$post.row;DynamicModal-RequireSample $post.row $Kind $RetiredPrior
  Assert-QA ((DynamicModal-Identity $post.row $Kind) -ceq $identity -and (DynamicModal-Key $post.row) -ceq (DynamicModal-Key $proof.before)) 'actual stable complete dynamic modal across the single screenshot'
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
  $v=NodeQa-ReportView $Receipt $Retired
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
  if($probe -and $stage -ceq 'invalid'){
   Assert-OwnedSafety ($i -eq 7 -and $rows.Count -eq 6 -and $script:nodeQaPhysicalOrdinal -eq 0) 'exact original six stages before read-only phase probe'
   NodeQa-V35ReadOnlyProof
   $i--
   break
  }
  Navigate-Owned Nav1
  $setup=$null
  if($probe){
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
 Assert-QA ($complete.mode -ceq $Mode -and $complete.stages -eq $(if($probe){6}else{$stages.Count}) -and $complete.requests -eq 0 -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0) 'actual closed node scope finished'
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
function InspectorHelp-State($Expected,$Focus,$Move,$Clock,[string]$Help,$Realized){
 $sample=Inspector-ReadSample 'closed-fresh-row' '' '' $Clock
 Assert-QA ((Inspector-ControlsCoherent $sample $Realized) -and (InspectorHelp-Same $sample.snapshot $Expected)) 'Actual original final Inspector snapshot unchanged during local help'
 $pointerBefore=InspectorHelp-CurrentPointer $Move
 $dlg=Inspector-Modal 0;$null=InspectorHelp-AccessibleFilter $dlg $Expected.controls[3] $Help
 $focusProof=InspectorHelp-FocusProof $Focus $sample
 $tip=InspectorHelp-ReadExactTip $sample.tooltips $Help $sample.frame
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
 $proof=[ordered]@{schema='inspector-local-help-v25';frequency=[Diagnostics.Stopwatch]::Frequency;originalShot='inspector-closed-fresh-row';ownedHwnd=$frame.ownedHwnd;frame=$frame.frame;initialCloseFocus=$null;beforeFocus=$null;away=$null;key=$null;shortcutSamples=$null;afterFocus=$null;hover=$null;showSamples=$null;before=$null;after=$null;closeFocus=$null;clearMove=$null;clearSamples=$null;clearBefore=$null;clearAfter=$null;complete=$false}
 $shown=[Collections.Generic.List[object]]::new();$cleared=[Collections.Generic.List[object]]::new();$failed=$null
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
   $s=InspectorHelp-State $expected $expected.peers[4] $proof.clearMove $clock $help $reals;$cleared.Add($s)
   if($s.sample.tooltips.Count -eq 0 -and $null -eq $s.tip){if($stable -eq 0){$since=$s.sample.tick};$stable++}else{$stable=0;$since=0}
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
  $proof.showSamples=@($shown.ToArray());$proof.clearSamples=@($cleared.ToArray())
  try{Write-NewUtf8 (Join-Path $EvidenceRoot 'inspector-intentional-filter-help.json') ($proof|ConvertTo-Json -Depth 24)}catch{if($null -eq $failed){throw};Write-Warning 'Actual Inspector intentional-help diagnostic unavailable; original red preserved'}
 }
}
