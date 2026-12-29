# Exact QA-only actual owned startup/reconnect and event lifecycle helpers.
function StartupQa-Stages {
 switch -CaseSensitive ($Mode){
 'reconnect-stop-lease'{return @('cancel-connect','cancel-apply','cancel-escape','cancel-tray','fresh')}
 'startup-health-lease'{return @('ready-success','ready-cancel','precheck-retired','health-stale','health-fault')}
 'network-event-lease'{return @('queued-old-event','queued-old-resume','preview','debounce-old','busy-old','gate-old','scheduled-stale-fault','scheduled-fault','scheduled-success','manual-success')}
 default{return @()}
 }
}
function StartupQa-Names {
 $stages=@(StartupQa-Stages);if(!$stages.Count){return @()}
 $names=@('startup-network-armed','startup-network-complete');$i=0
 foreach($s in $stages){
  $sig='startup-network-'+(++$i)+'-'+$s;$names+=@($sig,($sig+'-armed'))
  if($Mode -ceq 'reconnect-stop-lease'){
   $names+=@(($sig+'-stop-held'),($sig+'-stop-phase'))
   if($s -cne 'fresh'){$names+=@(($sig+'-canceled'),($sig+'-cancel-phase'))}
  }elseif($Mode -ceq 'startup-health-lease'){
   $names+=@(($sig+'-ready-held'),($sig+'-ready-phase'))
   if($s -cne 'ready-cancel'){
    $names+=@(($sig+'-check-phase'),$(if($s -ceq 'precheck-retired'){$sig+'-precheck-held'}else{$sig+'-check-held'}))
    if($s -cin @('precheck-retired','health-stale')){$names+=@($sig+'-changed')}
   }
  }elseif($s -cin @('queued-old-event','queued-old-resume','debounce-old','busy-old','gate-old','scheduled-stale-fault')){
   $kind=switch -CaseSensitive($s){'queued-old-event'{'dispatch'}'queued-old-resume'{'dispatch'}'debounce-old'{'debounce'}'busy-old'{'busy'}'gate-old'{'gate'}'scheduled-stale-fault'{'check'}}
   $names+=@(($sig+'-'+$kind+'-held'),($sig+'-changed'))
  }
 };return $names
}
function StartupQa-Signals {
 $signals=@();$i=0
 foreach($s in @(StartupQa-Stages)){
  $sig='startup-network-'+(++$i)+'-'+$s;$signals+=@(($sig+'.request'),($sig+'.ack'))
  if($Mode -ceq 'reconnect-stop-lease'){$signals+=@($sig+'.release');if($s -ceq 'cancel-tray'){$signals+=@($sig+'.tray')}}
  elseif($Mode -ceq 'startup-health-lease' -and $s -cne 'ready-cancel'){$signals+=@($sig+'.ready');if($s -cin @('precheck-retired','health-stale')){$signals+=@($sig+'.change')}else{$signals+=@($sig+'.check')}}
  elseif($Mode -ceq 'network-event-lease' -and $s -cne 'manual-success'){$signals+=@($sig+'.event');if($s -cin @('queued-old-event','queued-old-resume','debounce-old','busy-old','gate-old','scheduled-stale-fault')){$signals+=@($sig+'.change')}}
 };return $signals
}
function StartupQa-Signal([string]$sig,[string]$kind){
 $tick=[Diagnostics.Stopwatch]::GetTimestamp()
 Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.'+$kind)) ($sig+'-'+$kind)
 return $tick
}
function StartupQa-Peer([string]$id,[string]$name,[string]$type,[bool]$enabled,[bool]$scroll){
 $el=Find-OwnedUniqueId $id;$el=Ensure-HeldVisible $el $id $scroll
 $p=Visible-PeerAtProbe $el Nav0 $false
 Assert-QA ($p.type -ceq $type -and $p.name -ceq $name -and $p.enabled -eq $enabled) "actual exact startup UI peer $id"
 return [ordered]@{element=$el;peer=$p}
}
function StartupQa-ControlShot([string]$label,[string]$id,[string]$name,[string]$type,[bool]$enabled,[bool]$scroll){
 $p=StartupQa-Peer $id $name $type $enabled $scroll
 Save-Shot $label @($p.peer)
 return [ordered]@{label=$label;peer=$p.peer}
}
function StartupQa-Invoke([string]$id,[string]$name,[bool]$scroll){
 $p=StartupQa-Peer $id $name 'ControlType.Button' $true $scroll
 Invoke-Owned $p.element $name ([System.Windows.Automation.ControlType]::Button)
 return $p.peer
}
function StartupQa-Phase([string]$sig,[string]$phase,$state,[bool]$apply){
 $message=$null
 if($phase -ceq 'final' -and $state.stage -cin @('cancel-connect','cancel-apply','cancel-escape','cancel-tray','fresh','ready-success','ready-cancel','health-fault','scheduled-fault','manual-success')){
  Assert-QA (-not [string]::IsNullOrWhiteSpace($state.message)) 'actual required completion feedback'
  $message=StartupQa-ControlShot ($sig+'-'+$phase+'-message') StartupQaMessage $state.message 'ControlType.Text' $true $false
 }
 $out=[ordered]@{message=$message;status=(StartupQa-ControlShot ($sig+'-'+$phase+'-status') StartupQaStatus $state.status 'ControlType.Text' $true $false);
   connect=(StartupQa-ControlShot ($sig+'-'+$phase+'-connect') TypedQaConnect $state.connect 'ControlType.Button' $state.connectEnabled $true);apply=$null}
 if($apply){$out.apply=StartupQa-ControlShot ($sig+'-'+$phase+'-apply') StartupQaApply $state.apply 'ControlType.Button' $state.applyEnabled $false}
 return $out
}
function StartupQa-AwaitTray([string]$sig){
 # The actual app-owned native menu is admitted only inside the held stop.
 # Move cursor to a verified physical point of the same foreground owned HWND;
 # no shell tray/other-process click. Actual native PopupMenu is not mocked.
 $h=Own-Window;[void][BatchAWindowCapture]::SetForegroundWindow($h)
 if(-not('StartupQaPointer' -as [type])){
 Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class StartupQaPointer {
 [StructLayout(LayoutKind.Sequential)] public struct POINT {public int X,Y;}
 [DllImport("user32.dll",SetLastError=true)]public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)]public static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")]private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")]private static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 public static uint Owner(int x,int y){uint pid;GetWindowThreadProcessId(WindowFromPoint(new POINT{X=x,Y=y}),out pid);return pid;}
}
'@
 }
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  $frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))
  $x=[int](($frame.left+$frame.right)/2);$y=[int](($frame.top+$frame.bottom)/2-100)
  Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [StartupQaPointer]::Owner($x,$y) -eq $script:p.Id -and [StartupQaPointer]::SetCursorPos($x,$y)) 'exact owned menu location'
  $actual=[StartupQaPointer+POINT]::new();Assert-OwnedSafety ([StartupQaPointer]::GetCursorPos([ref]$actual) -and $actual.X -eq $x -and $actual.Y -eq $y -and [StartupQaPointer]::Owner($x,$y) -eq $script:p.Id) 'actual pointer location'
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
 $issued=StartupQa-Signal $sig 'tray'
 $name='Cancel reconnect';$clock=[Diagnostics.Stopwatch]::StartNew()
 $condition=[System.Windows.Automation.AndCondition]::new([System.Windows.Automation.Condition[]]@(
  [System.Windows.Automation.PropertyCondition]::new($AE::NameProperty,$name),
  [System.Windows.Automation.PropertyCondition]::new($AE::ControlTypeProperty,[System.Windows.Automation.ControlType]::MenuItem)))
 do{
  $found=@{}
  $ownerCondition=[System.Windows.Automation.PropertyCondition]::new($AE::ProcessIdProperty,$script:p.Id)
  foreach($scope in @($script:w)+@($AE::RootElement.FindAll([System.Windows.Automation.TreeScope]::Children,$ownerCondition))){
   Require-Owned $scope
   foreach($el in $scope.FindAll($Depth,$condition)){
    if($el.Current.ProcessId -ne $script:p.Id -or $el.Current.IsOffscreen){continue}
    Require-Owned $el;$id=($el.GetRuntimeId()-join ':');Assert-QA ([bool]$id) 'native menu runtime identity'
    $found[$id]=$el
   }
  }
  if($found.Count -gt 1){throw 'ambiguous actual owned menu item'}
  if($found.Count -eq 1){break}
  Start-Sleep -Milliseconds 40
 }while($clock.Elapsed.TotalSeconds -lt 5)
 Assert-QA ($found.Count -eq 1) 'actual native owned popup cancel item absent'
 $menu=@($found.Values)[0];$p=Owned-HeldPeerProof $menu
 $parent=[System.Windows.Automation.TreeWalker]::ControlViewWalker.GetParent($menu);Require-Owned $parent;$up=Owned-HeldPeerProof $parent
 Assert-QA ($up.type -ceq 'ControlType.Menu' -and -not $up.offscreen -and $up.runtimeId -cne $p.runtimeId) 'actual distinct owned native menu parent'
 Assert-QA ($p.enabled -and -not $p.offscreen -and $p.type -ceq 'ControlType.MenuItem' -and $p.name -ceq $name) 'actual unique native cancel item'
 Save-Shot ($sig+'-tray-menu') @($up,$p)
 Require-Owned $menu;Require-SameShotAnchor $p (Owned-HeldPeerProof $menu)
 Invoke-Owned $menu $name ([System.Windows.Automation.ControlType]::MenuItem)
 return [ordered]@{issuedTick=$issued;ownedHwnd=[long]$h;anchorX=$x;anchorY=$y;menu=$p;parent=$up;candidateCount=$found.Count;invokeTick=[Diagnostics.Stopwatch]::GetTimestamp()}
}
function StartupQa-Case {
 Navigate-Owned Nav0
 $stages=@(StartupQa-Stages);$armed=Read-CaseJson 'startup-network-armed' 10
 Assert-QA (($armed.stages -join ',') -ceq ($stages -join ',')) 'exact startup mode stages'
 $rows=@();$i=0
 foreach($stage in $stages){
  $sig='startup-network-'+(++$i)+'-'+$stage
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $before=Read-CaseJson ($sig+'-armed') 10
  Assert-QA ($before.state.stage -ceq $stage -and $before.state.ordinal -eq $i -and -not $before.state.busy -and -not $before.state.tun) 'actual stage baseline'
  $r=[ordered]@{stage=$stage;signal=$sig;action=$null;stop=$null;cancel=$null;ready=$null;check=$null;final=$null;cancelAction=$null;tray=$null;escape=$null;signals=[ordered]@{}}
  if($Mode -ceq 'reconnect-stop-lease'){
   $r.action=StartupQa-Invoke StartupQaApply 'Reconnect and apply' $false
   $held=Read-CaseJson ($sig+'-stop-held') 10;$phase=Read-CaseJson ($sig+'-stop-phase') 8
   Assert-QA (-not $held.cancellable -and $phase.stopOwned -and $phase.busy -and -not $phase.connected -and $phase.counts.stopReturns -eq 0) 'actual noncancelable old stop pending'
   $r.stop=StartupQa-Phase $sig 'stop' $phase $true
   switch -CaseSensitive ($stage){
    'cancel-connect'{$r.cancelAction=StartupQa-Invoke TypedQaConnect 'Cancel reconnect' $true}
    'cancel-apply'{$r.cancelAction=StartupQa-Invoke StartupQaApply 'Cancel reconnect' $false}
    'cancel-escape'{$h=Own-Window;Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'actual Escape owned HWND'
      $r.escape=[ordered]@{hwnd=[long]$h;pid=$script:p.Id;tick=[Diagnostics.Stopwatch]::GetTimestamp()};[System.Windows.Forms.SendKeys]::SendWait('{ESC}')}
    'cancel-tray'{$r.tray=StartupQa-AwaitTray $sig;$r.signals.tray=$r.tray.issuedTick}
   }
   if($stage -cne 'fresh'){
    $c=Read-CaseJson ($sig+'-canceled') 8;$phase=Read-CaseJson ($sig+'-cancel-phase') 8
    Assert-QA ($c.stopPending -and $c.connectCalls -eq 0 -and $phase.stopCanceled -and -not $phase.connectEnabled -and -not $phase.applyEnabled) 'canceled intent while cleanup still pending'
    $r.cancel=StartupQa-Phase $sig 'cancel' $phase $true
   }
   $r.signals.release=StartupQa-Signal $sig 'release'
  }elseif($Mode -ceq 'startup-health-lease'){
   $r.action=StartupQa-Invoke TypedQaConnect 'Connect' $true
   $held=Read-CaseJson ($sig+'-ready-held') 10;$phase=Read-CaseJson ($sig+'-ready-phase') 8
   Assert-QA ($held.callerPending -and $phase.startOwned -and $phase.busy -and -not $phase.connected) 'actual held ready phase'
   $r.ready=StartupQa-Phase $sig 'ready' $phase $false
   if($stage -ceq 'ready-cancel'){$r.cancelAction=StartupQa-Invoke TypedQaConnect 'Cancel connection' $true}
   else{
    $r.signals.ready=StartupQa-Signal $sig 'ready'
    $kind=if($stage -ceq 'precheck-retired'){'precheck'}else{'check'}
    $null=Read-CaseJson ($sig+'-'+$kind+'-held') 10;$phase=Read-CaseJson ($sig+'-check-phase') 8
    Assert-QA ($phase.health -ceq 'Checking' -and $phase.connected -and $phase.startOwned) 'actual held checking phase'
    $r.check=StartupQa-Phase $sig 'check' $phase $false
    if($stage -cin @('precheck-retired','health-stale')){$r.signals.change=StartupQa-Signal $sig 'change';$null=Read-CaseJson ($sig+'-changed') 8}
    else{$r.signals.check=StartupQa-Signal $sig 'check'}
   }
  }elseif($stage -ceq 'manual-success'){
   $r.action=StartupQa-Invoke RecheckQaButton 'Recheck network' $true
  }else{
   $r.signals.event=StartupQa-Signal $sig 'event'
   if($stage -cin @('queued-old-event','queued-old-resume','debounce-old','busy-old','gate-old','scheduled-stale-fault')){
    $kind=switch -CaseSensitive ($stage){'queued-old-event'{'dispatch'}'queued-old-resume'{'dispatch'}'debounce-old'{'debounce'}'busy-old'{'busy'}'gate-old'{'gate'}'scheduled-stale-fault'{'check'}}
    $null=Read-CaseJson ($sig+'-'+$kind+'-held') 10
    $r.signals.change=StartupQa-Signal $sig 'change';$null=Read-CaseJson ($sig+'-changed') 8
   }
  }
  $done=Read-CaseJson $sig 15
  Assert-QA (-not $done.state.busy -and -not $done.state.stopOwned -and -not $done.state.startOwned -and -not $done.state.networkOwned -and -not $done.state.manualOwned -and -not $done.state.sampled) 'actual all lifecycle owners drained'
  $r.final=StartupQa-Phase $sig 'final' $done.state $false
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
  $rows+=@($r)
 }
 $complete=Read-CaseJson 'startup-network-complete' 10
 Assert-QA ($complete.stages -eq $stages.Count -and $complete.requests -eq 0 -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0) 'exact zero real transport complete'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'startup-network-checks.json') ([ordered]@{frequency=$armed.frequency;rows=$rows;complete=$complete}|ConvertTo-Json -Depth 20)
}
