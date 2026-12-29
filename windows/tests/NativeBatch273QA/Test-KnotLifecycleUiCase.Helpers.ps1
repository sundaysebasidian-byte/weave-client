# Exact original owned Knot lifecycle helpers moved out of the bounded main driver.
# Same-generation, full-frame immutable capture remains fail-closed.
function Knot-WindowPeer {
 $h=Own-Window
 Assert-OwnedSafety ([long]$h -eq [long]$script:heldInitialViewport.ownedHwnd) 'Actual Knot window identity changed'
 Require-Owned $script:w
 return $script:w
}
function Knot-WindowState([string]$Wanted,[bool]$Perform){
 $el=Knot-WindowPeer
 $patt=$null
 Assert-QA ($el.TryGetCurrentPattern([System.Windows.Automation.WindowPattern]::Pattern,[ref]$patt)) 'Owned actual WindowPattern unavailable'
 $window=[System.Windows.Automation.WindowPattern]$patt
 $before=$window.Current.WindowVisualState.ToString()
 if($Perform){
  if($Wanted -ceq 'Minimized'){Assert-QA $window.Current.CanMinimize 'Actual owned window cannot minimize'}
  $enum=[System.Windows.Automation.WindowVisualState]$Wanted
  $window.SetWindowVisualState($enum)
 }
 $clock=[Diagnostics.Stopwatch]::StartNew()
 do{
  Start-Sleep -Milliseconds 50
  $again=Knot-WindowPeer
  $raw=$null;Assert-QA ($again.TryGetCurrentPattern([System.Windows.Automation.WindowPattern]::Pattern,[ref]$raw)) 'Owned actual WindowPattern lost'
  $after=([System.Windows.Automation.WindowPattern]$raw).Current.WindowVisualState.ToString()
 }while($after -cne $Wanted -and $clock.Elapsed.TotalSeconds -lt 3)
 Assert-QA ($after -ceq $Wanted) 'Actual window state not observed'
 return [ordered]@{before=$before;after=$after;performed=$Perform;owner=$again.Current.ProcessId;runtimeId=($again.GetRuntimeId()-join ':');hwnd=[long]$script:heldInitialViewport.ownedHwnd}
}
function Knot-Geometry {
 $el=Knot-WindowPeer
 $h=[IntPtr]$script:heldInitialViewport.ownedHwnd
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  $f=[BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id)
  $c=[BatchAWindowCapture]::ReadOwnedClientFrame($h,[uint32]$script:p.Id)
  $patt=$null
  $r=$el.Current.BoundingRectangle
  return [ordered]@{frame=Frame-Coordinates $f;client=[ordered]@{left=$c.Left;top=$c.Top;right=$c.Right;bottom=$c.Bottom};
   owner=$el.Current.ProcessId;runtimeId=($el.GetRuntimeId()-join ':');hwnd=[long]$h;uia=[ordered]@{left=$r.Left;top=$r.Top;width=$r.Width;height=$r.Height}}
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
}
function Knot-Resize([double]$Width,[double]$Height){
 $el=Knot-WindowPeer
 $before=Knot-Geometry;$patt=$null
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels()
 try{
  Require-Owned $el
  Assert-QA ($Width -gt 300 -and $Width -lt 4000 -and $Height -gt 300 -and $Height -lt 3000 -and
     $el.TryGetCurrentPattern([System.Windows.Automation.TransformPattern]::Pattern,[ref]$patt)) 'Actual owned TransformPattern unavailable'
  $transform=[System.Windows.Automation.TransformPattern]$patt
  Assert-QA $transform.Current.CanResize 'Actual owned window cannot resize'
  $transform.Resize($Width,$Height)
 }finally{[BatchAWindowCapture]::LeavePhysicalPixels($prior)}
 $clock=[Diagnostics.Stopwatch]::StartNew();$last=$null;$stable=0
 do{
  Start-Sleep -Milliseconds 80
  $after=Knot-Geometry
  $encoded=$after|ConvertTo-Json -Compress -Depth 6
  if($encoded -ceq $last){$stable++}else{$stable=0}
  $last=$encoded
 }while($stable -lt 2 -and $clock.Elapsed.TotalSeconds -lt 3)
 Assert-QA ($stable -ge 2 -and $before.hwnd -eq $after.hwnd -and $before.runtimeId -ceq $after.runtimeId -and
  $before.frame.dpi -eq $after.frame.dpi -and [Math]::Abs($after.uia.width-$Width) -le 2 -and [Math]::Abs($after.uia.height-$Height) -le 2) 'Actual same-owned-window resize/settle unverified'
 return [ordered]@{before=$before;after=$after;targetWidth=$Width;targetHeight=$Height;stableReads=$stable+1}
}
function Knot-ActualBox($Box,$Geometry){
 Assert-QA ($null -ne $Box -and (Actual-HeldNumber $Box.x) -and (Actual-HeldNumber $Box.y) -and
  (Actual-HeldNumber $Box.width) -and (Actual-HeldNumber $Box.height) -and $Box.width -gt 0 -and $Box.height -gt 0) 'Actual Knot XAML rect invalid'
 $scale=$Geometry.frame.dpi/96.0
 return [ordered]@{left=$Geometry.client.left+$Box.x*$scale;top=$Geometry.client.top+$Box.y*$scale;
  right=$Geometry.client.left+($Box.x+$Box.width)*$scale;bottom=$Geometry.client.top+($Box.y+$Box.height)*$scale}
}
function Knot-ViewportProof($View,$Geometry){
 Assert-QA ($View.hwnd -eq $Geometry.hwnd -and $View.processId -eq $Geometry.owner -and
   (Actual-HeldNumber $View.scale) -and [Math]::Abs($View.scale-$Geometry.frame.dpi/96.0) -lt 0.001) 'Actual same-window XAML physical scale'
 $root=Knot-ActualBox $View.root $Geometry
 foreach($key in @('left','top','right','bottom')){Assert-QA ([Math]::Abs($root[$key]-$Geometry.client[$key]) -le 2) 'Actual XAML root/client geometry mismatch'}
 if($View.page -ceq '0' -and -not $View.compact){
  Assert-QA ($View.scrollAncestor -eq $true -and $View.presenterCount -eq 1 -and $View.element -ceq 'Visible') 'Actual Knot/presenter ancestry'
  $rendered=Knot-ActualBox $View.knot $Geometry
  $presenter=Knot-ActualBox $View.presenter $Geometry
  $clip=[ordered]@{left=[Math]::Max([Math]::Max($Geometry.frame.left,$Geometry.client.left),$presenter.left);
   top=[Math]::Max([Math]::Max($Geometry.frame.top,$Geometry.client.top),$presenter.top);
   right=[Math]::Min([Math]::Min($Geometry.frame.right,$Geometry.client.right),$presenter.right);
   bottom=[Math]::Min([Math]::Min($Geometry.frame.bottom,$Geometry.client.bottom),$presenter.bottom)}
  Assert-QA ($rendered.left -ge $clip.left+1 -and $rendered.top -ge $clip.top+1 -and $rendered.right -le $clip.right-1 -and $rendered.bottom -le $clip.bottom-1) 'Actual entire rendered Knot is clipped'
  return [ordered]@{root=$root;knot=$rendered;presenter=$presenter;clip=$clip}
 }
 Assert-QA ($null -eq $View.knot -and $null -eq $View.presenter -and $View.presenterCount -eq 0 -and $View.scrollAncestor -eq $false) 'Unexpected exposed Knot geometry on actual hidden page or compact'
 return [ordered]@{root=$root;knot=$null;presenter=$null;clip=$null}
}
# Same stage/generation binding is carried from the app; UIA itself does
# not expose the renderer generation. The fresh app post-ACK independently
# samples it. Never infer optical stability from app-only geometry.
function Knot-AppLayoutKey($Sample){
 return ([ordered]@{viewport=$Sample.viewport;anchor=$Sample.anchor;generation=$Sample.state.generation;target=$Sample.state.target}|ConvertTo-Json -Depth 12 -Compress)
}
function Knot-ReadShotSample($Actual){
 $geometry=Knot-Geometry
 $anchorId=if($Actual.viewport.page -ceq '1'){'TypedQaList'}else{'KnotQaHero'}
 $anchor=Find-OwnedUniqueId $anchorId 1;Require-Owned $anchor
 $peer=Owned-HeldPeerProof $anchor
 return [ordered]@{signal=$Actual.signal;ordinal=$Actual.ordinal;generation=$Actual.observed.generation;tick=[Diagnostics.Stopwatch]::GetTimestamp();geometry=$geometry;peer=$peer}
}
function Knot-ValidateShotSample($Sample,$Actual){
 $anchorId=if($Actual.viewport.page -ceq '1'){'TypedQaList'}else{'KnotQaHero'}
 Assert-QA ($Sample.signal -ceq $Actual.signal -and $Sample.ordinal -eq $Actual.ordinal -and
  $Sample.generation -eq $Actual.observed.generation -and $Sample.geometry.hwnd -eq $Actual.viewport.hwnd -and
  $Sample.geometry.owner -eq $script:p.Id -and $Sample.peer.id -ceq $anchorId) 'Actual same-stage owned Knot screenshot anchor'
 Require-VisibleShotPeer $Sample.peer $Sample.geometry.frame
 return (Knot-ViewportProof $Actual.viewport $Sample.geometry)
}
function Knot-ShotKey($Sample){
 return ([ordered]@{geometry=$Sample.geometry;peer=$Sample.peer}|ConvertTo-Json -Depth 12 -Compress)
}
function Knot-SaveOptical([string]$Signal,$Actual){
 $samples=[Collections.Generic.List[object]]::new()
 $diagnostic=[ordered]@{signal=$Signal;ordinal=$Actual.ordinal;generation=$Actual.observed.generation;settle=$null;before=$null;after=$null;shot=$null;error=$null}
 $clock=[Diagnostics.Stopwatch]::StartNew();$last=$null;$stable=0;$stableStart=0
 try{
  Assert-QA ($Actual.layoutSettle.Count -ge 3 -and $Actual.layoutSettle.Count -le 20 -and
   $Actual.layoutSettle[-1].signal -ceq $Signal -and $Actual.layoutSettle[-1].ordinal -eq $Actual.ordinal -and
   $Actual.layoutSettle[-1].state.generation -eq $Actual.observed.generation) 'Actual app Knot layout settlement missing'
  do{
   $current=Knot-ReadShotSample $Actual;$samples.Add($current);$diagnostic.settle=@($samples.ToArray())
   $null=Knot-ValidateShotSample $current $Actual
   Assert-QA ((Same-HeldIdentity $samples[0].peer $current.peer) -and
    ($samples[0].geometry|ConvertTo-Json -Depth 12 -Compress) -ceq ($current.geometry|ConvertTo-Json -Depth 12 -Compress)) 'Actual owned Knot window/anchor identity changed during settlement'
   $key=Knot-ShotKey $current
   if($key -ceq $last){$stable++}else{$stable=1;$stableStart=$current.tick}
   $last=$key
   if($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150){break}
   Start-Sleep -Milliseconds 75
  }while($samples.Count -lt 20 -and $clock.Elapsed.TotalMilliseconds -le 1600)
  Assert-QA ($stable -ge 3 -and ($current.tick-$stableStart)*1000.0/[Diagnostics.Stopwatch]::Frequency -ge 150 -and
   ($current.tick-$samples[0].tick)*1000.0/[Diagnostics.Stopwatch]::Frequency -le 1600 -and
   $clock.Elapsed.TotalMilliseconds -le 1600) 'Actual same-stage physical Knot anchor did not settle'
  $before=Knot-ReadShotSample $Actual;$diagnostic.before=$before
  $mapped=Knot-ValidateShotSample $before $Actual
  Assert-QA ((Knot-ShotKey $before) -ceq (Knot-ShotKey $current)) 'Actual immutable Knot anchor changed after settlement before screenshot'
  $geometry=$before.geometry;$peer=$before.peer
  $shot=Save-OwnedFullFrame $Signal ([IntPtr]$geometry.hwnd);$diagnostic.shot=$shot
  $afterSample=Knot-ReadShotSample $Actual;$diagnostic.after=$afterSample
  $null=Knot-ValidateShotSample $afterSample $Actual
  $after=$afterSample.geometry;$afterPeer=$afterSample.peer
  # The original actual exact rectangle and full frame predicates remain.
  Require-SameShotAnchor $peer $afterPeer
  Require-VisibleShotPeer $afterPeer $shot.frame
  Assert-QA ((Knot-ShotKey $before) -ceq (Knot-ShotKey $afterSample)) 'Actual immutable Knot screenshot geometry/anchor identity changed'
  Assert-QA (($geometry|ConvertTo-Json -Compress -Depth 6) -ceq ($after|ConvertTo-Json -Compress -Depth 6) -and
   ($geometry.frame|ConvertTo-Json -Compress) -ceq ($shot.frame|ConvertTo-Json -Compress) -and $shot.ownedHwnd -eq $geometry.hwnd) 'Actual Knot physical frame/client changed around capture'
  $proof=[ordered]@{geometry=$geometry;after=$after;mapped=$mapped;peer=$peer;afterPeer=$afterPeer;shot=$shot;
   settle=@($samples.ToArray());beforeCapture=$before;afterCapture=$afterSample}
  Write-NewUtf8 (Join-Path $EvidenceRoot ($Signal+'.uia.json')) ($proof|ConvertTo-Json -Depth 14)
  return $proof
 }catch{
  $diagnostic.error=$_.Exception.Message
  # Preserve the actual immediate prior/after anchors and all waiting samples,
  # even when same-rectangle or identity throws after PNG publication.
  Write-NewUtf8 (Join-Path $EvidenceRoot 'red-knot-shot.json') ($diagnostic|ConvertTo-Json -Depth 14)
  throw
 }
}
function Knot-LifecycleCase {
 Assert-QA ($Layout -ceq 'wide' -and $ready.frequency -eq [Diagnostics.Stopwatch]::Frequency) 'Actual wide starting Knot case'
 $wide=Knot-Geometry;$rows=@();$i=0
 foreach($stage in @('connecting','page-hidden','page-return','minimized','restored','compact','wide','hidden-transition','connected-return','idle')){
  $i++;$sig='knot-'+$i+'-'+$stage;$resize=$null
  $performedNavigation=$null;$window=$null
  switch -CaseSensitive ($stage){
   'connecting' {Navigate-Owned 'Nav0';$performedNavigation='Nav0'}
   'page-hidden' {Navigate-Owned 'Nav1';$performedNavigation='Nav1'}
   'page-return' {Navigate-Owned 'Nav0';$performedNavigation='Nav0'}
   'minimized' {$window=Knot-WindowState 'Minimized' $true;Assert-QA ($window.before -ceq 'Normal') 'Actual prior normal window'}
   'restored' {$window=Knot-WindowState 'Normal' $true;Assert-QA ($window.before -ceq 'Minimized') 'Actual prior minimized window'}
   'compact' {$resize=Knot-Resize ([Math]::Round(640*$wide.frame.dpi/96.0)) $wide.uia.height}
   'wide' {$resize=Knot-Resize $wide.uia.width $wide.uia.height}
   'hidden-transition' {Navigate-Owned 'Nav1';$performedNavigation='Nav1'}
   'connected-return' {Navigate-Owned 'Nav0';$performedNavigation='Nav0'}
  }
  if($null -eq $window){$window=Knot-WindowState 'Normal' $false}
  $issued=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.request')) $sig
  $actual=Read-CaseJson $sig 15
  Assert-QA ($actual.stage -ceq $stage -and $actual.ordinal -eq $i -and $actual.signal -ceq $sig -and
   $actual.frequency -eq $ready.frequency -and $actual.viewport.processId -eq $script:p.Id -and
   $actual.viewport.hwnd -eq $wide.hwnd -and $actual.viewport.theme -ceq $Theme -and $actual.viewport.locale -ceq $Locale -and
   $actual.viewport.minimized -eq ($stage -ceq 'minimized') -and $actual.viewport.compact -eq ($stage -ceq 'compact') -and
   $actual.viewport.threshold -eq 720 -and $actual.port -eq 0 -and $actual.requests -eq 0 -and $actual.forbidden -eq 0 -and $actual.traceFailures -eq 0) 'Actual native Knot receipt identity/state'
  $optical=$null
  if($stage -cne 'minimized'){$optical=Knot-SaveOptical $sig $actual}
  $confirmed=Knot-WindowState $(if($stage -ceq 'minimized'){'Minimized'}else{'Normal'}) $false
  Assert-QA ($confirmed.hwnd -eq $window.hwnd -and $confirmed.runtimeId -ceq $window.runtimeId -and $confirmed.owner -eq $window.owner) 'Actual owned window identity across stage'
  $ack=[Diagnostics.Stopwatch]::GetTimestamp()
  Write-NewUtf8 (Join-Path $CaseRoot ($sig+'.ack')) ($sig+'-captured')
  $post=$null
  if($stage -cne 'minimized'){
   $post=Read-CaseJson ($sig+'-post') 3
   Assert-QA ($post.signal -ceq $sig -and $post.ordinal -eq $i -and $post.state.tick -ge $ack -and
    $post.state.generation -eq $actual.observed.generation -and
    (Knot-AppLayoutKey $post) -ceq (Knot-AppLayoutKey $actual.layoutSettle[-1])) 'Actual Knot post-ACK layout or generation changed'
  }
  $rows+=@([ordered]@{stage=$stage;signal=$sig;issuedTick=$issued;ackTick=$ack;navigation=$performedNavigation;window=$window;confirmedWindow=$confirmed;
   resized=$resize;optical=if($null -ne $optical){$optical.shot.sha256}else{$null};post=if($null -ne $post){$post.state.tick}else{$null}})
 }
 $done=Read-CaseJson 'knot-lifecycle-complete' 10
 Assert-QA ($done.stages -eq 10 -and $done.syntheticPortZero -eq $true -and $done.requests -eq 0 -and $done.forbidden -eq 0 -and $done.traceFailures -eq 0) 'Actual complete Knot lifecycle'
 Write-NewUtf8 (Join-Path $EvidenceRoot 'knot-lifecycle-checks.json') ([ordered]@{frequency=$ready.frequency;initial=$wide;rows=$rows;complete=$done}|ConvertTo-Json -Depth 14)
}

