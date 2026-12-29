# Prospective Share case functions. Secrets only in memory, never raw traces/screens/screenshots while active.
$script:shareCursor=0
$script:sharePhase='empty'
$script:shareChecks=[Collections.Generic.List[object]]::new()
$script:shareActions=[Collections.Generic.List[object]]::new()
$script:shareQrBounds=[Collections.Generic.List[object]]::new()
$script:sharePhases=[Collections.Generic.List[object]]::new()

$script:shareDiagActive=$false
$script:shareDiagStarted=$false
$script:shareDiagPrefixComplete=$false
$script:shareDiagSnapshot=$null
$script:shareDiagSteps=[Collections.Generic.List[object]]::new()
$script:shareDiagIncomplete=$false
function ShareDiag-Step([string]$Stage){
 if(-not $script:shareDiagActive){return}
 try{
  if($Stage -cnotin @('start','initial-phase','profile-selected','tools-invoked','library-send-returned','cross-page-empty','phase-begin','phase-prior-matched','phase-stage-written','phase-prior-rechecked','phase-move-returned','phase-both-end','refresh-find-begin','refresh-held-begin','refresh-held-end','refresh-refind-end','refresh-invoke-begin','refresh-invoke-end','prefix-complete')){$script:shareDiagIncomplete=$true;return}
  if($script:shareDiagSteps.Count -ge 19){$script:shareDiagIncomplete=$true;return}
  $script:shareDiagSteps.Add([ordered]@{stage=$Stage;tick=[Diagnostics.Stopwatch]::GetTimestamp();phase=$(if($script:sharePhase -cin @('empty','both')){$script:sharePhase}else{'other'});cursor=$script:shareCursor;actionTick=$script:shareActionStart})
 }catch{$script:shareDiagIncomplete=$true}
}
function ShareDiag-Start {
 $script:shareDiagStarted=$true;$script:shareDiagActive=$true;ShareDiag-Step 'start'
}
function ShareDiag-Peer($Peer){
 if($null -eq $Peer){return $null}
 $rid=if($Peer.runtimeId -is [string] -and $Peer.runtimeId -cmatch '^-?[0-9]+(?::-?[0-9]+){1,31}$'){$Peer.runtimeId}else{$null}
 $id=if($Peer.id -cin @('ShareQaAddressRefresh','TypedQaScroll')){$Peer.id}else{'other'}
 $type=if($Peer.type -cin @('ControlType.Button','ControlType.Pane')){$Peer.type}else{'other'}
 return [ordered]@{id=$id;type=$type;pid=$Peer.pid;runtimeId=$rid;enabled=$Peer.enabled;offscreen=$Peer.offscreen;left=$Peer.left;top=$Peer.top;width=$Peer.width;height=$Peer.height}
}
function ShareDiag-Row($Row){
 if($null -eq $Row){return $null}
 $frame=$Row.frame;$coverage=$Row.coverage
 return [ordered]@{elapsedMilliseconds=$Row.elapsedMilliseconds;ownedHwnd=$Row.ownedHwnd;peer=(ShareDiag-Peer $Row.peer);pane=(ShareDiag-Peer $Row.pane);frame=[ordered]@{owner=$frame.owner;left=$frame.left;top=$frame.top;right=$frame.right;bottom=$frame.bottom;dpi=$frame.dpi};descendantMatches=$Row.descendantMatches;scrollable=$Row.scrollable;percent=$Row.percent;coverage=$(if($null -ne $coverage){[ordered]@{direction=$coverage.direction;left=$coverage.left;top=$coverage.top;right=$coverage.right;bottom=$coverage.bottom}}else{$null})}
}

function Get-ShareDiagPrefix {
 $proof=$null
 if($script:shareDiagSteps.Count -gt 0 -and $script:shareDiagSteps[-1].stage -cin @('refresh-held-begin','refresh-held-end','refresh-refind-end','refresh-invoke-begin','refresh-invoke-end','prefix-complete')){
  $p=$script:activeHeldProbe
  if($null -ne $p -and $p.identity.id -ceq 'ShareQaAddressRefresh'){
   $proof=[ordered]@{identity=(ShareDiag-Peer $p.identity);rows=@(foreach($r in $p.rows){ShareDiag-Row $r});groups=@(foreach($z in $p.groups){[ordered]@{start=$z.start;end=$z.end;stableStart=$z.stableStart;stableReads=$z.stableReads}});moves=@(foreach($z in $p.moves){[ordered]@{direction=$z.direction;beforeIndex=$z.beforeIndex;afterIndex=$z.afterIndex}});last=(ShareDiag-Row $p.lastRawProbe);finalIndex=$p.finalIndex}
  }
 }
 $actions=@(foreach($x in ($script:shareActions|Select-Object -First 2)){
  [ordered]@{id=$(if($x.id -cin @('ShareQaLibrarySend','ShareQaAddressRefresh')){$x.id}else{'other'});pid=$x.pid;hwnd=$x.hwnd;tick=$x.tick;runtimeId=$(if($x.runtimeId -is [string] -and $x.runtimeId -cmatch '^-?[0-9]+(?::-?[0-9]+){1,31}$'){$x.runtimeId}else{$null});type=$(if($x.type -cin @('ControlType.MenuItem','ControlType.Button')){$x.type}else{'other'})}
 })
 $checks=@(foreach($x in ($script:shareChecks|Select-Object -First 2)){[ordered]@{label=$(if($x.label -cin @('cross-page-empty','ambiguous-no-auto')){$x.label}else{'other'});phase=$(if($x.phase -cin @('empty','both')){$x.phase}else{'other'});index=$x.index;tick=$x.tick;actionTick=$x.actionTick}})
 $phases=@(foreach($x in ($script:sharePhases|Select-Object -First 2)){[ordered]@{previous=$(if($x.previous -cin @('','empty')){$x.previous}else{'other'});phase=$(if($x.phase -cin @('empty','both')){$x.phase}else{'other'});tick=$x.tick;bytes=$x.bytes;sha256=$(if($x.sha256 -is [string] -and $x.sha256 -cmatch '^[a-f0-9]{64}$'){$x.sha256}else{$null})}})
 return [ordered]@{steps=@($script:shareDiagSteps.ToArray());checks=$checks;actions=$actions;phases=$phases;held=$proof}
}
function ShareDiag-Finish {
 # Memory-only snapshot before first Generate. Failure to journal can NEVER
 # cause a new case red or suppress the original path. No file, wait or UI action.
 ShareDiag-Step 'prefix-complete'
 $script:shareDiagPrefixComplete=$true
 try{$script:shareDiagSnapshot=Get-ShareDiagPrefix}catch{$script:shareDiagIncomplete=$true}
 finally{$script:shareDiagActive=$false}
}
function ShareDiag-Caught($Failure){
 # Only original caught RED; no arbitrary exception text, actual Name,
 # content, clipboard, code, link, secret-bearing UIA, screenshot or data root.
 try{
  if($script:shareDiagPrefixComplete){$prefix=$script:shareDiagSnapshot}
  elseif($script:shareDiagStarted){$prefix=Get-ShareDiagPrefix}
  else{$prefix=$null}
  $sites=@()
  foreach($m in [regex]::Matches([string]$Failure.ScriptStackTrace,'(?m)^at [^,\r\n]+, [^\r\n]*(Test-TypedRefreshUiCase\.ps1|Test-ShareUiRedDiagnostic\.Helpers\.ps1): line ([0-9]{1,5})\r?$')){
   if($sites.Count -ge 64){$script:shareDiagIncomplete=$true;break}
   $sites+=@([ordered]@{file=$m.Groups[1].Value;line=[int]$m.Groups[2].Value})
  }
  $lastAction=if($script:shareActions.Count){$script:shareActions[-1].id}else{$null}
  if($null -ne $lastAction -and $lastAction -cnotin @('ShareQaLibrarySend','ShareQaAddressRefresh','ShareQaGenerate','ShareQaAddress.Selection','ShareQaCopy','ShareQaReceive','ShareQaReceiveSection','ShareQaSendSection')){$lastAction='other'}
  $lastCheck=if($script:shareChecks.Count){$script:shareChecks[-1].label}else{$null}
  if($null -ne $lastCheck -and $lastCheck -cnotin @('cross-page-empty','ambiguous-no-auto','ambiguous-no-listener','publish-A','copy-current-hash-only','different-valid-picker-retains-A','duplicate-copy-revokes-no-clipboard','A-drained','moved-owner','publish-new-C','actual-encrypted-one-time-preview','C-natural-drain','A-new-pick','publish-A-again','unexpected-read-fault-revokes','all-owned-listeners-drained')){$lastCheck='other'}
  $phase=if($script:sharePhase -cin @('empty','both','single','missing','duplicate','moved','read-fault','unexpected-read-fault')){$script:sharePhase}else{'other'}
  $result=[ordered]@{schema='share-red-diagnostic-v13';diagnosticOnly=$true;locale=$Locale;layout=$Layout;frequency=[Diagnostics.Stopwatch]::Frequency;tick=[Diagnostics.Stopwatch]::GetTimestamp();ownedPid=$(if($script:p){$script:p.Id}else{$null});prefixStarted=$script:shareDiagStarted;prefixComplete=$script:shareDiagPrefixComplete;incomplete=$script:shareDiagIncomplete;prefix=$prefix;siteLines=$sites;lastAction=$lastAction;lastCheck=$lastCheck;phase=$phase;actionTick=$script:shareActionStart;cursor=$script:shareCursor}
  $text=$result|ConvertTo-Json -Depth 18
  if([Text.Encoding]::UTF8.GetByteCount($text) -gt 196608){throw 'Bounded Share red diagnostic exceeded'}
  Write-NewUtf8 (Join-Path $EvidenceRoot 'share-prefix-red-diagnostic.json') $text
 }catch{Write-Warning 'Safe Share red journal unavailable; original native failure remains red'}
}
function Share-PhaseReceipt([string]$Previous,[string]$Phase,[long]$Tick){
 $path=Canonical-RunnerPath (Join-Path $CaseRoot 'share-phase.txt')
 $bytes=Read-BoundedRaw $path 32
 Assert-QA ([Text.UTF8Encoding]::new($false,$true).GetString($bytes) -ceq $Phase) 'actual phase atomic readback'
 $script:sharePhases.Add([ordered]@{previous=$Previous;phase=$Phase;tick=$Tick;bytes=$bytes.Length;sha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()})
}

[long]$script:shareActionStart=0
function Mark-ShareAction([string]$Id,$El){
 Require-Owned $El
 # Only nonsecret action Button/ComboBox/Expander/menu/item peers use this helper.
 $h=Own-Window
 $now=[Diagnostics.Stopwatch]::GetTimestamp()
 $script:shareActions.Add([ordered]@{id=$Id;pid=$script:p.Id;hwnd=[long]$h;tick=$now;runtimeId=($El.GetRuntimeId()-join ':');type=$El.Current.ControlType.ProgrammaticName})
 Assert-QA (-not [string]::IsNullOrWhiteSpace($script:shareActions[-1].runtimeId)) 'actual Share action runtime ID missing'
 $script:shareActionStart=$now
}

function Set-SharePhase([ValidateSet('empty','both','single','missing','duplicate','moved','read-fault','unexpected-read-fault')][string]$Phase){
 ShareDiag-Step 'phase-begin'
 $target=Canonical-RunnerPath (Join-Path $CaseRoot 'share-phase.txt')
 $prior=[Text.UTF8Encoding]::new($false,$true).GetString((Read-BoundedRaw $target 32))
 Assert-QA ($prior -ceq $script:sharePhase) 'synthetic phase ownership mismatch'
 ShareDiag-Step 'phase-prior-matched'
 $stage=Canonical-RunnerPath (Join-Path $CaseRoot 'share-phase.next')
 Write-NewUtf8 $stage $Phase
 ShareDiag-Step 'phase-stage-written'
 Assert-QA ([Text.UTF8Encoding]::new($false,$true).GetString((Read-BoundedRaw $target 32)) -ceq $script:sharePhase) 'synthetic phase changed'
 ShareDiag-Step 'phase-prior-rechecked'
 [IO.File]::Move($stage,$target,$true)
 ShareDiag-Step 'phase-move-returned'
 Share-PhaseReceipt $script:sharePhase $Phase ([Diagnostics.Stopwatch]::GetTimestamp())
 $script:sharePhase=$Phase
}
function Read-ShareTrace {
 return ,@((Read-LiveTypedTrace 1500).events)
}
function Wait-ShareState([string[]]$Stage,[scriptblock]$Test,[string]$Label){
 $clock=[Diagnostics.Stopwatch]::StartNew()
 do {
  $all=Read-ShareTrace
  Assert-QA (@($all|Where-Object {$_.kind -ceq 'share-state-evidence-failed' -or $_.kind -ceq 'forbidden-real-call'}).Count -eq 0) 'Share evidence or forbidden external call failure'
  $rows=@($all|Where-Object {$_.kind -ceq 'share-actual-state'})
  Assert-QA ($rows.Count -ge $script:shareCursor) 'Share trace truncated'
  $candidates=@(for($i=$script:shareCursor;$i -lt $rows.Count;$i++){
    $e=$rows[$i];if($e.value.stage -cin $Stage -and $e.tick -ge $script:shareActionStart -and (& $Test $e.value)){[ordered]@{index=$i;event=$e}}
  })
  if($candidates.Count -ge 1){
    # Latest matching state, and all raw events since prior cursor remain in final trace.
    $selected=$candidates[-1];$script:shareCursor=1+$selected.index
    $s=$selected.event.value
    Assert-QA ($s.forbidden -eq 0 -and $s.requests -eq 0 -and $s.traceFailures -eq 0) 'No external importer/system call for Share'
    $script:shareChecks.Add([ordered]@{label=$Label;phase=$script:sharePhase;index=$selected.index;tick=$selected.event.tick;actionTick=$script:shareActionStart;state=$s})
    return $s
  }
  Start-Sleep -Milliseconds 70
 }while($clock.ElapsedMilliseconds -lt 7000)
 throw "Actual Share stage missing: $Label"
}
function Share-Action([string]$Id,[string]$English,[string]$Chinese){
 ShareDiag-Step 'refresh-find-begin'
 $el=Find-Id $Id;Require-Owned $el
 ShareDiag-Step 'refresh-held-begin'
 # Existing strict owned viewport/scroll constraints, no coordinates or force click.
 $null=Ensure-HeldVisible $el $Id $true
 ShareDiag-Step 'refresh-held-end'
 $el=Find-Id $Id;Require-Owned $el
 ShareDiag-Step 'refresh-refind-end'
 Mark-ShareAction $Id $el
 ShareDiag-Step 'refresh-invoke-begin'
 Invoke-Owned $el (Local $English $Chinese) ([System.Windows.Automation.ControlType]::Button)
 ShareDiag-Step 'refresh-invoke-end'
}
function Share-Address([string]$VisibleName){
 $combo=Find-Id 'ShareQaAddress';Require-Owned $combo
 $null=Ensure-HeldVisible $combo 'ShareQaAddress' $true
 $combo=Find-Id 'ShareQaAddress'
 Assert-QA ($combo.Current.ControlType -eq [System.Windows.Automation.ControlType]::ComboBox -and $combo.Current.IsEnabled -and -not $combo.Current.IsOffscreen) 'actual Share address combo'
 $expand=$null;Assert-QA ($combo.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$expand)) 'actual address expand pattern'
 ([System.Windows.Automation.ExpandCollapsePattern]$expand).Expand()
 $ownerCond=[System.Windows.Automation.PropertyCondition]::new($AE::ProcessIdProperty,$script:p.Id)
 $typeCond=[System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::ListItem)
 $nameCond=[System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$VisibleName)
 $cond=[System.Windows.Automation.AndCondition]::new([System.Windows.Automation.Condition[]]@($typeCond,$nameCond))
 $deadline=[Diagnostics.Stopwatch]::StartNew();$found=@{}
 do{
  $found=@{};$scopes=@($script:w)+@($AE::RootElement.FindAll([System.Windows.Automation.TreeScope]::Children,$ownerCond))
  foreach($scope in $scopes){
   Require-Owned $scope
   foreach($item in $scope.FindAll($Depth,$cond)){
    Require-Owned $item
    if($item.Current.IsOffscreen){continue}
    $pattern=$null;if(-not $item.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$pattern)){continue}
    $sel=[System.Windows.Automation.SelectionItemPattern]$pattern;$container=$sel.Current.SelectionContainer;Require-Owned $container
    if(($container.GetRuntimeId()-join ':') -cne ($combo.GetRuntimeId()-join ':')){continue}
    $key=($item.GetRuntimeId()-join ':');Assert-QA (-not [string]::IsNullOrWhiteSpace($key)) 'owned Share dropdown runtime identity'
    $found[$key]=$item
   }
  }
  if($found.Count -gt 1){throw 'Ambiguous actual Share dropdown item'}
  if($found.Count -eq 1){break}
  Start-Sleep -Milliseconds 45
 }while($deadline.ElapsedMilliseconds -lt 2500)
 Assert-QA ($found.Count -eq 1) 'unique actual Share dropdown item required'
 $item=@($found.Values)[0];Require-Owned $item;Assert-QA ($item.Current.IsEnabled -and -not $item.Current.IsOffscreen) 'actual dropdown peer disabled'
 $pattern=$null;Assert-QA ($item.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$pattern)) 'actual Share selection pattern'
 $sel=[System.Windows.Automation.SelectionItemPattern]$pattern;Mark-ShareAction "ShareQaAddress.Selection" $item;$sel.Select()
 Assert-QA ($sel.Current.IsSelected) 'actual Share selected item'
}
function Share-Closed($s,[int]$Constructors){
 return ($s.transport.constructors -eq $Constructors -and -not $s.owned -and -not $s.active -and -not $s.copyEnabled -and
  $s.linkLength -eq 0 -and $s.codeEmpty -eq $true -and -not $s.codeVisible -and -not $s.qrVisible -and -not $s.qrSource)
}
function Share-Active($s,[int]$Constructors,[string]$Owner){
 return ($s.owner -ceq $Owner -and $s.transport.constructors -eq $Constructors -and $s.owned -and $s.active -and
  $s.copyEnabled -and $s.linkLength -gt 0 -and $s.linkSha256 -cmatch '^[0-9a-f]{64}$' -and $s.linkMatches -and $s.codeMatches -and
  $s.codeVisible -and $s.qrVisible -and $s.qrSource -and $s.statusMatches -and $s.publishedHost -ceq '127.0.0.1')
}
function Share-DuplicateRevoked($s,[string]$PriorCopySha256){
 # Previously explicitly selected B survives reconciliation; published A is
 # a different snapshot. No automatic switch, stale copy or retained owner.
 return ((Share-Closed $s 1) -and $s.requireExplicit -is [bool] -and -not $s.requireExplicit -and $s.readFailed -is [bool] -and -not $s.readFailed -and
  $s.selected -ceq 'synthetic-B' -and $s.selectedHost -ceq '127.0.0.2' -and @($s.candidates).Count -eq 1 -and
  $s.candidates[0].owner -ceq 'synthetic-B' -and $s.candidates[0].host -ceq '127.0.0.2' -and
  $null -eq $s.owner -and $null -eq $s.revision -and $null -eq $s.publishedHost -and $null -eq $s.linkSha256 -and
  $s.transport.copies -eq 1 -and $s.transport.lastCopySha256 -ceq $PriorCopySha256 -and
  $s.statusKey -ceq '旧分享地址已改变或无法确认，旧链接已撤销。请确认网络后重新生成。')
}
function Share-Drained([int]$N,[string]$Label){
 # Explicit real Refresh action after the previous revocation/receive. Never
 # fake asynchronous close state or accept a later new generation.
 Share-Action 'ShareQaAddressRefresh' 'Refresh addresses' '刷新网络地址'
 return (Wait-ShareState @('refresh','address-retirement-drained','completion-drained') {param($s) (Share-Closed $s $N) -and $s.transport.completedSuccessfully -eq $N -and $s.transport.drained -eq $N -and $s.transport.failedDisposals -eq 0} $Label)
}
function Share-SecretValue([string]$Id){
 $el=Find-Id $Id;Require-Owned $el;$null=Ensure-HeldVisible $el $Id $true;$el=Find-Id $Id;Require-Owned $el
 $pattern=$null;Assert-QA ($el.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$pattern)) 'actual Share secret value pattern unavailable'
 try{return ([System.Windows.Automation.ValuePattern]$pattern).Current.Value}catch{throw 'Read of owned synthetic invite failed'}
}
function Share-SetSecret([string]$Id,[string]$Value){
 $el=Find-Id $Id;Require-Owned $el;$null=Ensure-HeldVisible $el $Id $true;$el=Find-Id $Id;Require-Owned $el
 $pattern=$null;Assert-QA ($el.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$pattern)) 'actual owned Share input pattern unavailable'
 try{([System.Windows.Automation.ValuePattern]$pattern).SetValue($Value)}catch{throw 'Set of owned synthetic invite input failed'}
}
function Share-Expand([string]$Id){
 $el=Find-Id $Id;Require-Owned $el;$null=Ensure-HeldVisible $el $Id $true;$el=Find-Id $Id;Require-Owned $el
 $pattern=$null;Assert-QA ($el.TryGetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern,[ref]$pattern)) 'actual Share expander pattern'
 $p=[System.Windows.Automation.ExpandCollapsePattern]$pattern
 Mark-ShareAction $Id $el
 if($p.Current.ExpandCollapseState -ne [System.Windows.Automation.ExpandCollapseState]::Expanded){$p.Expand()}
 Assert-QA ($p.Current.ExpandCollapseState -eq [System.Windows.Automation.ExpandCollapseState]::Expanded) 'actual Share expanded state'
}
function Share-VerifyQrBounds([string]$Label){
 # Sensitive live invitation: no Save-Shot and no UIA Name/value export.
 $el=Find-Id ShareQaQr;Require-Owned $el;$el=Ensure-HeldVisible $el 'ShareQaQr' $true
 $p=Visible-PeerAtProbe $el '5' $false
 Assert-QA ($p.id -ceq 'ShareQaQr' -and $p.type -ceq 'ControlType.Image' -and -not $p.offscreen -and (Actual-HeldRect $p)) 'actual owned visible QR image'
 $probe=$p.viewportProof.probeRow;$frame=$probe.frame
 # Actual fresh same owned pane and coverage after real scroll settlement.
 # Export only safe physical geometry and identity, not whole UIA names.
 Require-VisibleShotPeer $p $frame
 $script:shareQrBounds.Add([ordered]@{label=$Label;pid=$script:p.Id;hwnd=[long]$probe.ownedHwnd;id=$p.id;runtimeId=$p.runtimeId;type=$p.type;left=$p.left;top=$p.top;width=$p.width;height=$p.height;frame=$frame;coverage=$probe.coverage;pane=[ordered]@{id=$probe.pane.id;pid=$probe.pane.pid;runtimeId=$probe.pane.runtimeId;type=$probe.pane.type;offscreen=$probe.pane.offscreen;left=$probe.pane.left;top=$probe.pane.top;width=$probe.pane.width;height=$probe.pane.height};descendantMatches=$probe.descendantMatches;probeTick=$p.probeTick})
}
function Share-SafeToastClear {
 $clock=[Diagnostics.Stopwatch]::StartNew();$first=(Read-ObserverToast $clock)
 $row=$first.raw
 if(-not(Observer-ToastClear $row)){
  $safe=@((Local 'The previous share address changed or could not be confirmed. Its link was revoked; check the network and generate a new link.' '旧分享地址已改变或无法确认，旧链接已撤销。请确认网络后重新生成。'),(Local 'Could not read network interfaces.' '无法读取网络接口'))
  Assert-QA ($row.messages.Count -eq 1 -and $row.messages[0].name -cin $safe) 'Unexpected Share status toast; no live diagnostic capture'
  if($row.dismiss.Count -eq 1){
   $b=$row.dismiss[0];$name=Local 'Dismiss' '关闭提示'
   if($b.enabled -and -not $b.offscreen -and $b.name -ceq $name -and (Actual-HeldRect $b)){
    Require-VisibleShotPeer $b $row.frame
    Invoke-Owned $first.element $name ([System.Windows.Automation.ControlType]::Button)
   }
  }
  do{Start-Sleep -Milliseconds 70;$row=(Read-ObserverToast $clock).raw}while(-not(Observer-ToastClear $row) -and $clock.ElapsedMilliseconds -lt 2100)
 }
 Assert-QA ((Observer-ToastClear $row) -and $row.elapsedMilliseconds -le 2200) 'Actual Share final toast not clear for safe optical proof'
 return $row
}

