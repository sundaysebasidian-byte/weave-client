# Exact manifest-bound helper: only real owned UIA actions and bounded
# synthetic fixture source. No production/network/system interaction.
function ReviewQa-Menu([string]$Tag,[string]$Id,[string]$Name){
 Select-Profile $Tag
 $tools=Find-Id TypedQaTools;if($Mode -ceq 'reviewed-profile-reopen'){$tools=Ensure-HeldVisible $tools 'TypedQaTools' $true};Invoke-Owned $tools (Local 'Subscription tools' '订阅工具') ([System.Windows.Automation.ControlType]::Button)
 $item=Find-OwnedUniqueId $Id;$peer=Owned-HeldPeerProof $item
 Invoke-Owned $item $Name ([System.Windows.Automation.ControlType]::MenuItem)
 return $peer
}
function ReviewQa-Form([string]$Name,[string]$Url,[string]$Kind){
 Navigate-Owned Nav1
 $already=$false
 try{$e=Find-Id FeatureImportName $script:w 1;$e=Ensure-HeldVisible $e 'FeatureImportName' $true;$already=(-not $e.Current.IsOffscreen -and $e.Current.IsEnabled)}catch{if($script:unsafeCase){throw}}
 if(-not $already){$null=Feature-Button TypedQaAdd 'Import subscription'}
 $n=Network-SetInput FeatureImportName $Name
 if($Kind -ceq 'url'){
  $u=Network-SetInput CameraQaUrl $Url
  $b=Feature-Button ReviewQaUrlImport 'Import link'
  return [ordered]@{name=$n;url=$u;button=$b;kind=$Kind}
 }
 $b=Feature-Button ReviewQaFileImport 'File / Client export'
 return [ordered]@{name=$n;button=$b;kind=$Kind}
}
function ReviewQa-Choice([string]$Id){
 Navigate-Owned Nav0
 $a=Dashboard-Select $Id
 Navigate-Owned Nav1
 return $a
}
function ReviewQa-TextCandidate($Dialog,[string]$Expected){
 $desc=@($Dialog.FindAll($Depth,$allCondition));Assert-QA ($desc.Count -le 160) 'bounded owned review descendants'
 $all=@(foreach($e in $desc){
  Require-Owned $e
  if((Canonical-ReviewText $e.Current.Name) -ceq $Expected){Owned-HeldPeerProof $e}
 })
 $body=Select-ReviewContentProof $all $script:p.Id $Expected
 return [ordered]@{body=$body;candidates=$all}
}
function ReviewQa-ReviewView([string]$Expected,[string]$Button,[int]$Target){
 $dlg=Find-OwnedUniqueId 'TypedQaActualReviewDialog';Require-Owned $dlg
 Assert-QA ($dlg.Current.ControlType -eq [System.Windows.Automation.ControlType]::Window -and -not $dlg.Current.IsOffscreen) 'actual owned review ContentDialog'
 $title='Review subscription update'
 $titles=@(foreach($e in $dlg.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and $e.Current.Name -ceq $title -and -not $e.Current.IsOffscreen){Owned-HeldPeerProof $e}})
 Assert-QA ($dlg.Current.Name -ceq $title -or $titles.Count -eq 1) 'actual review title'
 $scroll=Find-Id ReviewQaScroll $dlg;Require-Owned $scroll;$pat=$null
 $can=$scroll.TryGetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern,[ref]$pat)
 $scrollable=$false;$pct=-1.0;$viewSize=100.0
 if($can){
  $axis=[System.Windows.Automation.ScrollPattern]$pat;$scrollable=$axis.Current.VerticallyScrollable
  if($scrollable){
   if([math]::Abs($axis.Current.VerticalScrollPercent-$Target)-gt 0.1){$axis.SetScrollPercent([System.Windows.Automation.ScrollPattern]::NoScroll,$Target)}
   $clock=[Diagnostics.Stopwatch]::StartNew()
   do{Start-Sleep -Milliseconds 65;$pct=$axis.Current.VerticalScrollPercent}while([math]::Abs($pct-$Target)-gt 0.1 -and $clock.ElapsedMilliseconds -lt 1700)
   $viewSize=$axis.Current.VerticalViewSize
   Assert-QA ([math]::Abs($pct-$Target)-le 0.1 -and $viewSize -gt 0 -and $viewSize -lt 100) 'actual bounded review scroll position'
  }
 }
 $raw=ReviewQa-TextCandidate $dlg $Expected
 $cancel=Inspector-Button $dlg 'Cancel' $true;$approve=Inspector-Button $dlg 'Confirm replacement' $true
 $d=Owned-HeldPeerProof $dlg;$pane=Owned-HeldPeerProof $scroll
 $p=@($d,$pane,(Owned-HeldPeerProof $cancel),(Owned-HeldPeerProof $approve))
 CameraQa-InModal $dlg $p
 # The whole Text peer must fit when no scroll is necessary. When it is
 # larger, preserve real scroll geometry & exact semantic body plus two
 # full frames, never pretend an offscreen block was wholly visible.
 if(-not $scrollable){
  Require-VisibleShotPeer $raw.body $script:heldInitialViewport.frame
  Assert-QA ($raw.body.left -ge $pane.left -and $raw.body.top -ge $pane.top -and $raw.body.left+$raw.body.width -le $pane.left+$pane.width+2 -and $raw.body.top+$raw.body.height -le $pane.top+$pane.height+2) 'actual unscrollable review text clipping'
  $p+=@($raw.body)
 }
 return [ordered]@{peers=$p;body=$raw.body;candidates=$raw.candidates;title=$title;titlePeers=$titles;scrollable=$scrollable;percent=$pct;viewSize=$viewSize;decision=if($Button -ceq 'Cancel'){$cancel}else{$approve}}
}
function ReviewQa-ReviewShot([string]$Label,[string]$Expected,[string]$Button,[int]$Target){
 $a=ReviewQa-ReviewView $Expected $Button $Target
 Save-Shot $Label $a.peers
 $b=ReviewQa-ReviewView $Expected $Button $Target
 $ra=[ordered]@{};$rb=[ordered]@{}
 foreach($k in @('peers','body','candidates','title','titlePeers','scrollable','percent','viewSize')){$ra[$k]=$a[$k];$rb[$k]=$b[$k]}
 Assert-QA (($ra|ConvertTo-Json -Depth 12 -Compress) -ceq ($rb|ConvertTo-Json -Depth 12 -Compress)) 'actual stable complete review peers and viewport'
 return [ordered]@{label=$Label;before=$ra;after=$rb}
}
function ReviewQa-Decision([string]$Stage,[bool]$Approve,[string]$Inject=''){
 $name=if($Stage -ceq 'legacy-named-update'){'feature-named-review'}else{'review-body-'+$Stage}
 $app=Read-CaseJson $name 10
 $expected=Canonical-ReviewText $app.text
 Assert-QA ($expected.Length -gt 40 -and -not $expected.Contains('qa-private-marker') -and -not $expected.Contains('192.0.2.') -and -not $expected.Contains('https://')) 'actual redacted review body'
 $button=if($Approve){'Confirm replacement'}else{'Cancel'}
 $top=ReviewQa-ReviewShot ('reviewed-'+$Stage+'-top') $expected $button 0
 $bottom=ReviewQa-ReviewShot ('reviewed-'+$Stage+'-bottom') $expected $button 100
 Assert-QA ($top.after.peers[0].runtimeId -ceq $bottom.after.peers[0].runtimeId -and $top.after.peers[1].runtimeId -ceq $bottom.after.peers[1].runtimeId -and $top.after.body.runtimeId -ceq $bottom.after.body.runtimeId -and $top.after.scrollable -eq $bottom.after.scrollable) 'actual same modal and complete body across scrolling'
 if($top.after.scrollable){
  $p=$top.after.peers[1];$b0=$top.after.body;$b1=$bottom.after.body;$dy=$b0.top-$b1.top
  # Full optical coverage requires the actual body to move, fit horizontal
  # bounds and have overlapping top/bottom visible regions. No synthetic viewport.
  Assert-QA ($dy -gt 0 -and $dy -le $p.height+2 -and $b0.top -ge $p.top-2 -and $b1.top+$b1.height -le $p.top+$p.height+2 -and
   $b0.height -eq $b1.height -and $b0.width -eq $b1.width -and $b0.left -ge $p.left-2 -and $b0.left+$b0.width -le $p.left+$p.width+2) 'actual review two-frame coverage unconfirmed'
 }
 if($Inject){
  Write-NewUtf8 (Join-Path $CaseRoot ($Inject+'.inject')) ($Inject+'-inject')
  $null=Read-CaseJson ($Inject+'-injected') 8
 }
 $last=ReviewQa-ReviewView $expected $button 100
 Assert-QA ($last.peers[0].runtimeId -ceq $bottom.after.peers[0].runtimeId -and $last.body.runtimeId -ceq $bottom.after.body.runtimeId) 'same reviewed body before actual decision'
 $p=Owned-HeldPeerProof $last.decision
 Assert-QA (@($bottom.after.peers|Where-Object {$_.runtimeId -ceq $p.runtimeId -and $_.name -ceq $button}).Count -eq 1) 'same exact reviewed decision peer'
 Invoke-Owned $last.decision $button ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{stage=$Stage;app=$app;top=$top;bottom=$bottom;decision=$p;approved=$Approve;injected=[bool]$Inject}
}
function ReviewQa-Undo([string]$Stage,[bool]$Approve,[string]$Inject=''){
 $menu=ReviewQa-Menu 'good' ReviewQaUndo 'Undo refresh'
 $app=Read-CaseJson ('review-undo-'+$Stage) 8
 $dlg=CameraQa-Modal ReviewQaUndoDialog 'Undo last profile update'
 $expected=Canonical-ReviewText $app.text
 $content=(ReviewQa-TextCandidate $dlg $expected).body
 $cancel=Inspector-Button $dlg 'Cancel' $true;$restore=Inspector-Button $dlg 'Restore' $true
 $peers=@((Owned-HeldPeerProof $dlg),$content,(Owned-HeldPeerProof $cancel),(Owned-HeldPeerProof $restore));CameraQa-InModal $dlg $peers
 Save-Shot ('undo-'+$Stage) $peers
 if($Inject){Write-NewUtf8 (Join-Path $CaseRoot ($Inject+'.inject')) ($Inject+'-inject');$null=Read-CaseJson ($Inject+'-injected') 8}
 $d=CameraQa-Modal ReviewQaUndoDialog 'Undo last profile update';$b=Inspector-Button $d $(if($Approve){'Restore'}else{'Cancel'}) $true
 $after=@((Owned-HeldPeerProof $d),(ReviewQa-TextCandidate $d $expected).body,(Owned-HeldPeerProof (Inspector-Button $d 'Cancel' $true)),(Owned-HeldPeerProof (Inspector-Button $d 'Restore' $true)))
 Assert-QA (($after|ConvertTo-Json -Depth 12 -Compress) -ceq ($peers|ConvertTo-Json -Depth 12 -Compress)) 'actual same undo dialog'
 $action=Owned-HeldPeerProof $b;Invoke-Owned $b $(if($Approve){'Restore'}else{'Cancel'}) ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{menu=$menu;app=$app;before=$peers;after=$after;decision=$action;approved=$Approve;injected=[bool]$Inject}
}
function ReviewQa-Edit {
 $menu=ReviewQa-Menu 'bad' ReviewQaEdit 'Edit'
 $dlg=CameraQa-Modal ReviewQaEditDialog 'Edit subscription'
 $input=Find-Id ReviewQaEditUrl $dlg;Require-Owned $input;$vp=$null
 Assert-QA ($input.TryGetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern,[ref]$vp) -and $input.Current.IsEnabled -and -not $input.Current.IsOffscreen) 'actual editable subscription URL'
 $v=[System.Windows.Automation.ValuePattern]$vp;Assert-QA ($v.Current.Value -ceq 'https://refresh-qa.invalid/bad') 'exact old synthetic source';$v.SetValue('https://refresh-qa.invalid/moved')
 Assert-QA ($v.Current.Value -ceq 'https://refresh-qa.invalid/moved') 'actual moved source edit'
 $button=Inspector-Button $dlg 'Save' $true;$peers=@((Owned-HeldPeerProof $dlg),(Owned-HeldPeerProof $input),(Owned-HeldPeerProof $button))
 CameraQa-InModal $dlg $peers;Save-Shot 'direct-move-edit' $peers
 Invoke-Owned $button 'Save' ([System.Windows.Automation.ControlType]::Button)
 return [ordered]@{menu=$menu;peers=$peers;value='https://refresh-qa.invalid/moved'}
}
function ReviewQa-OwnedEscape {
 $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [long]$h -eq $script:heldInitialViewport.ownedHwnd) 'actual owned Escape'
 $focus=[System.Windows.Automation.AutomationElement]::FocusedElement;Require-Owned $focus
 $tick=[Diagnostics.Stopwatch]::GetTimestamp();[Windows.Forms.SendKeys]::SendWait('{ESC}')
 return [ordered]@{ownedHwnd=[long]$h;ownedPid=$script:p.Id;focus=(Peer-Proof $focus);tick=$tick}
}
function ReviewQa-Drag {
 # One closed synthetic drag source inside the same actual app. Only the
 # owned foreground process is touched; no Explorer or external app.
 $source=Find-OwnedUniqueId ReviewQaDragSource;$source=Ensure-HeldVisible $source 'ReviewQaDragSource' $true
 $p=Visible-PeerAtProbe $source 'Nav1' $false
 $target=Find-OwnedUniqueId Nav1;$q=Owned-HeldPeerProof $target
 Require-VisibleShotPeer $q $script:heldInitialViewport.frame
 $h=Own-Window;[BatchAWindowCapture]::SetForegroundWindow($h)|Out-Null
 Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h) 'actual owned drag foreground'
 if(-not ('ReviewQaPointer' -as [type])){
 Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class ReviewQaPointer {
 [StructLayout(LayoutKind.Sequential)] public struct POINT {public int X,Y;}
 [DllImport("user32.dll",SetLastError=true)] public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)] public static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 [DllImport("user32.dll")] public static extern void mouse_event(uint flags,uint dx,uint dy,uint data,UIntPtr extra);
 public static uint Owner(int x,int y){uint pid;GetWindowThreadProcessId(WindowFromPoint(new POINT{X=x,Y=y}),out pid);return pid;}
}
'@
 }
 $sx=[int]($p.left+$p.width/2);$sy=[int]($p.top+$p.height/2);$tx=[int]($q.left+$q.width/2);$ty=[int]($q.top+$q.height/2)
 Assert-OwnedSafety ([ReviewQaPointer]::Owner($sx,$sy) -eq $script:p.Id -and [ReviewQaPointer]::Owner($tx,$ty) -eq $script:p.Id -and ([math]::Abs($tx-$sx)+[math]::Abs($ty-$sy) -gt 20)) 'actual same owner source and drop target'
 $moveRows=@();$pressed=$false;$dpi=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  Assert-OwnedSafety ([ReviewQaPointer]::SetCursorPos($sx,$sy)) 'actual start pointer'
  [ReviewQaPointer]::mouse_event(2,0,0,0,[UIntPtr]::Zero);$pressed=$true
  for($i=1;$i -le 12;$i++){
   $x=[int]($sx+($tx-$sx)*$i/12);$y=[int]($sy+($ty-$sy)*$i/12)
   Assert-OwnedSafety ([BatchAWindowCapture]::GetForegroundWindow() -eq $h -and [ReviewQaPointer]::Owner($x,$y) -eq $script:p.Id -and [ReviewQaPointer]::SetCursorPos($x,$y)) 'actual same owned drag path'
   $actual=[ReviewQaPointer+POINT]::new();Assert-OwnedSafety ([ReviewQaPointer]::GetCursorPos([ref]$actual) -and $actual.X -eq $x -and $actual.Y -eq $y) 'actual pointer placement'
   $moveRows+=@([ordered]@{x=$x;y=$y;pid=$script:p.Id;hwnd=[long]$h});Start-Sleep -Milliseconds 65
  }
 }finally{try{if($pressed){[ReviewQaPointer]::mouse_event(4,0,0,0,[UIntPtr]::Zero)}}finally{[BatchAWindowCapture]::LeavePhysicalPixels($dpi)}}
 return [ordered]@{source=$p;target=$q;ownedHwnd=[long]$h;path=$moveRows;actualPhysicalDrag=$true}
}
function ReviewQa-ResultShot([string]$Label,$State,[string]$HttpTag=''){
 $peer=$null;$http=$null
 # A completed stage cannot leave either reviewed dialog still visible.
 $visibleModals=@(foreach($aid in @('TypedQaActualReviewDialog','ReviewQaUndoDialog','ReviewQaEditDialog')){
  $cond=[System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty,$aid)
  foreach($el in $script:w.FindAll($Depth,$cond)){Require-Owned $el;if(-not $el.Current.IsOffscreen){Owned-HeldPeerProof $el}}
 })
 Assert-QA ($visibleModals.Count -eq 0) 'actual reviewed modal closed before result evidence'
 if($HttpTag){
  $row=Find-Id ('TypedQa-'+$HttpTag);$record=@($State.rowsHttp|Where-Object {$_.Name -ceq $(if($HttpTag -ceq 'good'){'QA Good'}else{'QA Bad'})})
  Assert-QA ($record.Count -eq 1) 'actual unique typed HTTP row'
  $meta=@(foreach($e in $row.FindAll($Depth,$allCondition)){Require-Owned $e;if($e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and $e.Current.Name -ceq $record[0].Meta -and -not $e.Current.IsOffscreen){$e}})
  Assert-QA ($meta.Count -eq 1 -and (Canonical-ReviewText $meta[0].Current.HelpText) -ceq (Canonical-ReviewText $record[0].accessible)) 'actual exact accessible safe HTTP label/detail'
  $peer=Owned-HeldPeerProof $meta[0];$http=[ordered]@{row=(Owned-HeldPeerProof $row);meta=$peer;help=$meta[0].Current.HelpText}
 }else{
  $el=Find-OwnedUniqueId Nav1;$peer=Owned-HeldPeerProof $el
 }
 Require-VisibleShotPeer $peer $script:heldInitialViewport.frame;Save-Shot $Label @($peer)
 return [ordered]@{label=$Label;peer=$peer;http=$http;visibleModals=$visibleModals}
}
function ReviewQa-Case {
 $isReview=$Mode -ceq 'reviewed-profile-import-undo'
 $armed=Read-CaseJson 'review-import-armed' 10
 $stages=if($isReview){@('http-all','http-429','http-503','too-large','deadline','caller-cancel','decline','approve','undo-protected','undo-stale','undo-decline','undo-restore','ack-hold')}else{@('url-unchanged','url-decline','url-confirm','paste-unchanged','file-add','file-change','drop-review','url-stale','move-bad','collision-add')}
 Assert-QA (($armed.stages -join '|') -ceq ($stages -join '|')) 'actual exact staged reviewed import roster'
 $rows=@();$i=0
 foreach($stage in $stages){
  $sig=$(if($isReview){'review'}else{'direct'})+'-'+(++$i)+'-'+$stage
  Navigate-Owned Nav1
  $preDraft=$null
  if($stage -ceq 'undo-protected'){$draft=ReviewQa-Choice ReviewQaExtra}elseif($stage -ceq 'undo-stale'){$draft=ReviewQa-Choice ReviewQaFixedMain}else{$draft=$null}
  if($stage -ceq 'drop-review'){
   # File add selected the new file. Restore the actual Good/fixed choice
   # before the review so route/entry/exit impact is not an assumed draft.
   Navigate-Owned Nav0;$preDraft=@(Feature-SelectCombo TypedQaExitSubscription 'QA Good';Dashboard-Select ReviewQaFixedMain);Navigate-Owned Nav1
  }
  if($stage -ceq 'paste-unchanged'){
   # The closed clipboard provider is exactly GoodUrl. Select that one
   # current owned library record before the app's armed state is recorded.
   Assert-QA ($Mode -ceq 'reviewed-direct-ingress') 'Exact direct reviewed paste mode'
   $item=Find-OwnedUniqueId TypedQa-good
   $null=Ensure-HeldVisible $item 'TypedQa-good' $true
   Select-Profile 'good'
  }
  if($stage -ceq 'collision-add'){
   Navigate-Owned Nav0;$preDraft=@(Feature-SelectCombo TypedQaExitSubscription 'QA File');Navigate-Owned Nav1
  }
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $base=Read-CaseJson ($sig+'-armed') 10
  $action=$null;$decision=$null;$held=$null;$escape=$null
  switch -CaseSensitive($stage){
   'http-all' {Refresh-All;$action=@{refreshAll=$true}}
   {$_ -cin @('http-429','http-503','too-large','deadline','caller-cancel','decline','approve')} {
    Refresh-Selected 'good';$action=@{selected='good'}
    if($stage -ceq 'caller-cancel'){$held=Read-CaseJson 'review-http-held-caller-cancel' 8;$escape=ReviewQa-OwnedEscape}
    if($stage -cin @('decline','approve')){$decision=ReviewQa-Decision $stage ($stage -ceq 'approve')}
   }
   {$_ -cin @('undo-protected','undo-stale','undo-decline','undo-restore')} {$action=@{undo=$true};$decision=ReviewQa-Undo $stage ($stage -cne 'undo-decline') $(if($stage -ceq 'undo-stale'){$sig}else{''})}
   {$_ -cin @('ack-hold','url-unchanged','url-decline','url-confirm','url-stale')} {
    $action=ReviewQa-Form '' 'https://refresh-qa.invalid/good' 'url'
    if($stage -cne 'url-unchanged'){$decision=ReviewQa-Decision $stage ($stage -cne 'url-decline') $(if($stage -ceq 'url-stale'){$sig}else{''})}
   }
   'paste-unchanged' {
    Assert-QA ($null -ne $base.pasteSelection -and @($base.pasteSelection.selectedRows).Count -eq 1) 'Actual one armed reviewed paste row'
    $expected=@($base.durable.records|Where-Object {$_.Name -ceq 'QA Good'})
    Assert-QA ($expected.Count -eq 1 -and $base.pasteSelection.selectedRows[0] -ceq $expected[0].Id) 'Exact armed current Good stable profile identity'
    $action=Feature-OwnedPaste TypedQaList 'TypedQa-good'
   }
   'file-add' {$action=ReviewQa-Form 'QA File' '' 'file'}
   'file-change' {$action=ReviewQa-Form 'QA File' '' 'file';$decision=ReviewQa-Decision $stage $true}
   'drop-review' {
    # Open actual import surface if required to expose QA drag source.
    $open=$false;try{$drag=Find-Id ReviewQaDragSource $script:w 1;$open=-not $drag.Current.IsOffscreen}catch{if($script:unsafeCase){throw}}
    if(-not $open){$null=Feature-Button TypedQaAdd 'Import subscription'}
    $action=ReviewQa-Drag;$decision=ReviewQa-Decision $stage $false
   }
   'move-bad' {$action=ReviewQa-Edit;$decision=ReviewQa-Decision $stage $true}
   'collision-add' {
    $action=ReviewQa-Form 'QA Reimported' 'https://refresh-qa.invalid/bad' 'url'
    $held=Read-CaseJson 'review-http-held-collision-add' 8
    Navigate-Owned Nav0;$draft=Feature-SelectCombo TypedQaExitSubscription 'QA Good';Assert-QA (-not $draft.alreadySelected) 'actual different draft while request held'
    Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.inject')) ($sig+'-inject');$null=Read-CaseJson ($sig+'-injected') 8
    Navigate-Owned Nav1
   }
   default{throw 'unexpected exact review stage'}
  }
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.done')) ($sig+'-done')
  $state=Read-CaseJson $sig 18
  Assert-QA ($state.stage -ceq $stage -and $state.ordinal -eq $i -and $state.counts.started -eq 1 -and $state.counts.run -eq 1 -and $state.counts.ended -eq 1 -and -not $state.view.busy -and $state.view.forbidden -eq 0 -and $state.view.traceFailures -eq 0) 'actual completed reviewed import stage'
  $shot=ReviewQa-ResultShot ($sig+'-result') $state $(if($stage -cin @('http-all','http-429','http-503')){'good'}else{''})
  $extra=$null;if($stage -ceq 'http-all'){$extra=ReviewQa-ResultShot ($sig+'-bad') $state 'bad'}
  $hold=$null
  if($stage -ceq 'ack-hold'){
   $hold=@()
   foreach($id in @('CameraQaUrl','ReviewQaUrlImport','TypedQaList')){
    $el=Find-OwnedUniqueId $id;$el=Ensure-HeldVisible $el $id $true
    $heldPeer=Visible-PeerAtProbe $el 'Nav1' $true
    Save-Shot ('review-hold-'+$id) @($heldPeer)
    $hold+=@($heldPeer)
   }
  }
  $rows+=@([ordered]@{stage=$stage;sig=$sig;ordinal=$i;action=$action;decision=$decision;held=$held;escape=$escape;draft=$draft;preDraft=$preDraft;shot=$shot;extra=$extra;hold=$hold})
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
 }
 $complete=Read-CaseJson 'review-import-complete' 10
 Assert-QA ($complete.stages -eq $stages.Count -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0) 'actual reviewed import complete'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'review-import-checks.json') ([ordered]@{mode=$Mode;rows=$rows}|ConvertTo-Json -Depth 24)
}

function ReviewQa-ReopenReadRow([string]$Id,[string]$Name,[string]$Label,$Meta=$null){
 $el=Find-OwnedUniqueId $Id;$el=Ensure-HeldVisible $el $Id $true
 $p=Visible-PeerAtProbe $el 'Nav1' $false
 Assert-QA ($p.enabled -and $p.type -ceq 'ControlType.ListItem') 'actual visible readable reopened row'
 $desc=@($el.FindAll($Depth,$allCondition))
 Assert-QA ($desc.Count -le 128) 'bounded actual reopened row descendants'
 $names=@(foreach($e in $desc){Require-Owned $e;if($e.Current.Name -ceq $Name -and $e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen){Owned-HeldPeerProof $e}})
 Assert-QA ($names.Count -eq 1) 'actual unique visible reopened row name'
 Require-VisibleShotPeer $names[0] $script:heldInitialViewport.frame
 $metaProof=$null
 if($null -ne $Meta){
  $mm=@(foreach($e in $desc){Require-Owned $e;if($e.Current.Name -ceq $Meta -and $e.Current.ControlType -eq [System.Windows.Automation.ControlType]::Text -and -not $e.Current.IsOffscreen){[ordered]@{peer=(Owned-HeldPeerProof $e);help=$e.Current.HelpText}}})
  Assert-QA ($mm.Count -eq 1 -and $mm[0].help -ceq '') 'actual reopened row metadata has no HTTP mistake or stale help'
  Require-VisibleShotPeer $mm[0].peer $script:heldInitialViewport.frame;$metaProof=$mm[0]
 }
 Save-Shot $Label @($p)
 return [ordered]@{row=$p;name=$names[0];meta=$metaProof;label=$Label}
}
function ReviewQa-ReopenCase($Ready){
 Assert-QA ($Mode -ceq 'reviewed-profile-reopen' -and $Locale -ceq 'zh' -and $Layout -ceq 'compact') 'exact fresh reviewed predecessor mode'
 foreach($n in @('subscriptions.bin','app-routes.bin','preferences.bin')){Assert-QA ($Ready.durable.hashes.$n -ceq $reopenHashes.$n) 'actual fresh reviewed predecessor ciphertext'}
 $armed=Read-CaseJson 'review-reopen-armed' 8
 $good=Durable-Row $Ready 'QA Good';$prefs=$Ready.durable.preferences
 Assert-QA ((@($good.nodes.Name) -join '|') -ceq 'fixed-main|fixed-chain|extra-node') 'actual exact successful reviewed durable nodes'
 Assert-QA ($Ready.view.usable -eq $true -and $Ready.view.requiresReopen -eq $false -and $null -eq $armed.undoId -and
  $prefs.subscriptionId -ceq $good.Id -and $prefs.nodeId -ceq $good.nodes[0].Id -and $prefs.chainSubscriptionId -ceq $good.Id -and $prefs.chainNodeId -ceq $good.nodes[1].Id -and
  $Ready.view.selected -ceq $good.Id -and $Ready.view.fixedNode -ceq $good.nodes[0].Id -and $Ready.view.chainSubscription -ceq $good.Id -and $Ready.view.chainNode -ceq $good.nodes[1].Id -and $armed.chainOn) 'actual fresh hold retired; fixed/chain restored; undo not persisted'
 Navigate-Owned Nav1
 $profiles=@()
 foreach($tag in @('bad','local','good')){
  $name='QA '+$tag.Substring(0,1).ToUpperInvariant()+$tag.Substring(1)
  $r=@($armed.rowsHttp|Where-Object {$_.Name -ceq $name})
  Assert-QA ($r.Count -eq 1 -and $null -eq $r[0].help -and $r[0].accessible -ceq '' -and ($r[0].Meta -split ' · ').Count -eq 2) 'actual ephemeral refresh/HTTP reports absent on reopen'
  $profiles+=@(ReviewQa-ReopenReadRow ('TypedQa-'+$tag) $name $(if($tag -ceq 'good'){'review-reopen-profile'}else{'review-reopen-profile-'+$tag}) $r[0].Meta)
 }
 Select-Profile 'good'
 $nodes=@()
 foreach($pair in @(@('fixed-main','main'),@('fixed-chain','chain'),@('extra-node','extra'))){
  $nodes+=@(ReviewQa-ReopenReadRow ('TypedQa-node-'+$pair[0]) $pair[0] ('review-reopen-node-'+$pair[1]))
 }
 # An earlier acknowledged undo exists only in the previous process memory.
 # Invoke the real existing menu only to verify the no-entry response;
 # this branch must return before acquiring any write/network action.
 $null=Ensure-HeldVisible (Find-OwnedUniqueId TypedQa-good) 'TypedQa-good' $true
 $undo=ReviewQa-Menu 'good' ReviewQaUndo '撤销刷新'
 $expected='本次运行没有可撤销的订阅更新'
 $toast=UpdateQa-Toast 'review-reopen-undo' $expected
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-undo.request') 'review-reopen-undo'
 $undoReceipt=Read-CaseJson 'review-reopen-undo' 8
 Assert-QA ($null -eq $undoReceipt.undoId -and $undoReceipt.view.message -ceq $expected) 'actual reopened undo not persisted'
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-undo.ack') 'review-reopen-undo-captured'
 $clear=UpdateQa-Clear $expected
 Navigate-Owned Nav0
 $combo=Find-OwnedUniqueId TypedQaExitSubscription;$combo=Ensure-HeldVisible $combo 'TypedQaExitSubscription' $true
 $exit=Route-Selected $combo;$exitPeer=Visible-PeerAtProbe $combo 'Nav0' $false
 Assert-QA ($exit.peer.name -ceq 'QA Good') 'actual reopened visible exit profile'
 Save-Shot 'review-reopen-exit' @($exitPeer)
 # Exact real current QuickNodes selection, no Select() call.
 $fixed=Find-OwnedUniqueId ReviewQaFixedMain;$fixed=Ensure-HeldVisible $fixed 'ReviewQaFixedMain' $true
 $sel=$null;Require-Owned $fixed
 Assert-QA ($fixed.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern,[ref]$sel)) 'actual fixed node selection provider'
 $pat=[System.Windows.Automation.SelectionItemPattern]$sel;$owner=$pat.Current.SelectionContainer;Require-Owned $owner
 $list=Find-OwnedUniqueId TypedQaQuickNodes;Require-Owned $list
 Assert-QA ($pat.Current.IsSelected -and ($owner.GetRuntimeId() -join ':') -ceq ($list.GetRuntimeId() -join ':')) 'actual current reopened fixed node'
 $fixedSelected=$pat.Current.IsSelected;$fixedSelectionContainer=($owner.GetRuntimeId() -join ':');$fixedOwner=Owned-HeldPeerProof $owner;$fixedPeer=Visible-PeerAtProbe $fixed 'Nav0' $false
 Save-Shot 'review-reopen-fixed' @($fixedPeer)
 $chainButton=Feature-Button FeatureChainFlyout '链式代理'
 $toggle=Find-OwnedUniqueId TypedQaChain;$entry=Find-OwnedUniqueId TypedQaChainSubscription;$node=Find-OwnedUniqueId TypedQaChainNode
 $tp=$null;Require-Owned $toggle
 Assert-QA ($toggle.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern,[ref]$tp) -and ([System.Windows.Automation.TogglePattern]$tp).Current.ToggleState -eq [System.Windows.Automation.ToggleState]::On) 'actual reopened entry chain enabled'
 $chainEnabled=([System.Windows.Automation.TogglePattern]$tp).Current.ToggleState -eq [System.Windows.Automation.ToggleState]::On
 $entrySelection=Route-Selected $entry;$nodeSelection=Route-Selected $node
 $chainPeers=@((Owned-HeldPeerProof $toggle),(Owned-HeldPeerProof $entry),(Owned-HeldPeerProof $node))
 Assert-QA ($entrySelection.peer.name -ceq 'QA Good' -and $nodeSelection.peer.name -ceq 'fixed-chain') 'actual reopened current entry choice'
 Save-Shot 'review-reopen-chain' $chainPeers
 Feature-CloseFlyout
 Navigate-Owned Nav2
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-route.request') 'review-reopen-route'
 $route=Read-CaseJson 'review-reopen-route' 8
 $labelExpected='固定节点：fixed-main / QA Good'
 Assert-QA ($route.label.rowProcess -ceq 'fixture.exe' -and $route.label.actualRow -eq $true -and $route.label.locale -ceq 'zh' -and $route.label.text -ceq $labelExpected -and $route.label.tooltip -ceq $labelExpected) 'actual reopened route label and bound tooltip'
 $label=Find-OwnedUniqueId RouteQaTargetLabel;$label=Ensure-HeldVisible $label 'RouteQaTargetLabel' $true
 $labelPeer=Visible-PeerAtProbe $label 'Nav2' $false
 Assert-QA ($labelPeer.name -ceq $labelExpected -and $labelPeer.type -ceq 'ControlType.Text') 'actual reopened visible exact fixed-route label'
 Save-Shot 'review-reopen-route' @($labelPeer)
 Write-NewUtf8 (Join-Path $CaseRoot 'review-reopen-route.ack') 'review-reopen-route-captured'
 $complete=Read-CaseJson 'review-reopen-complete' 8
 Assert-QA ($complete.mode -ceq $Mode -and $complete.requests -eq 0 -and $complete.forbidden -eq 0 -and $complete.traceFailures -eq 0 -and $complete.undoAbsent) 'actual reopened complete and no requests'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'review-reopen-checks.json') ([ordered]@{mode=$Mode;predecessorHashes=$reopenHashes;profiles=$profiles;nodes=$nodes;undo=$undo;toast=$toast;clear=$clear;
  exitPeer=$exitPeer;exitSelection=$exit;fixedPeer=$fixedPeer;fixedOwner=$fixedOwner;fixedSelectionContainer=$fixedSelectionContainer;fixedSelected=$fixedSelected;chainButton=$chainButton;chainPeers=$chainPeers;
  chainEnabled=$chainEnabled;entrySelection=$entrySelection;nodeSelection=$nodeSelection;routePeer=$labelPeer;complete=$complete}|ConvertTo-Json -Depth 22)
}
