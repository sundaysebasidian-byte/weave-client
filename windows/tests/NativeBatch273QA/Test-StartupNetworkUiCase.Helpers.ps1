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
   if($s -ceq 'cancel-tray'){$names+=@(($sig+'-tray-native-open'),($sig+'-tray-native-highlight'),($sig+'-tray-native-return'),($sig+'-tray-native-red'))}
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
function StartupQa-NativeMenuSame($a,$b){
 foreach($k in @('pid','thread','hwnd','menu','popup','popupClass','owner','foreground','count','id','position','label','item','outer','x','y')){
  Assert-OwnedSafety (InspectorHelp-Same $a.$k $b.$k) 'Actual same native HMENU/popup/item geometry'
 }
 Assert-OwnedSafety (($a.menuMode -band 0x14)-eq0x14 -and ($b.menuMode -band 0x14)-eq0x14 -and ($a.menuMode -band 0xA)-eq0 -and ($b.menuMode -band 0xA)-eq0 -and ($a.flags -band 0x913)-eq0 -and ($b.flags -band 0x913)-eq0) 'Actual exact owned popup menu mode/item state'
}
function StartupQa-NativeMenuState($p,$frame){
 $q=[StartupQaNativeMenu52]::Read([long]$p.hwnd,[long]$p.menu,[long]$p.popup,[uint32]$script:p.Id)
 StartupQa-NativeMenuSame $p $q
 Assert-OwnedSafety ($q.outer.left -ge $frame.left -and $q.outer.top -ge $frame.top -and $q.outer.right -le $frame.right -and $q.outer.bottom -le $frame.bottom -and
  $q.x -gt $q.item.left -and $q.x -lt $q.item.right -and $q.y -gt $q.item.top -and $q.y -lt $q.item.bottom) 'Actual native popup and item fully in original owned frame'
 return $q
}
function StartupQa-AwaitTray([string]$sig){
 # Exact owned native popup may not have managed UIA peers on the hosted
 # desktop. Use the actual app-created HMENU and independent native item
 # inspection, not a manufactured UIA element or direct handler.
 $h=Own-Window;[void][BatchAWindowCapture]::SetForegroundWindow($h);ReviewQa-EnsurePhysicalInput
 if(-not('StartupQaNativeMenu52' -as [type])){
 Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Runtime.InteropServices;
public static class StartupQaNativeMenu52 {
 [StructLayout(LayoutKind.Sequential)] public struct POINT{public int X,Y;}
 [StructLayout(LayoutKind.Sequential)] public struct RECT{public int left,top,right,bottom;}
 [StructLayout(LayoutKind.Sequential)] private struct GUITHREAD{public uint size,flags;public IntPtr active,focus,capture,menuOwner,moveSize,caret;public RECT caretRect;}
 public sealed class Proof{
  public uint pid,thread,menuMode,id,position,flags;
  public long hwnd,menu,popup,owner,foreground;
  public int count,x,y;
  public string popupClass,label;
  public RECT item,outer;
 }
 [DllImport("user32.dll",SetLastError=true)] private static extern int GetMenuItemCount(IntPtr m);
 [DllImport("user32.dll",SetLastError=true)] private static extern uint GetMenuItemID(IntPtr m,int i);
 [DllImport("user32.dll",SetLastError=true)] private static extern uint GetMenuState(IntPtr m,uint i,uint f);
 [DllImport("user32.dll",CharSet=CharSet.Unicode,EntryPoint="GetMenuStringW",SetLastError=true)] private static extern int GetMenuString(IntPtr m,uint i,StringBuilder s,int n,uint f);
 [DllImport("user32.dll",SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)] private static extern bool GetMenuItemRect(IntPtr w,IntPtr m,uint i,out RECT r);
 [DllImport("user32.dll",SetLastError=true)] private static extern int MenuItemFromPoint(IntPtr w,IntPtr m,POINT p);
 [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT p);
 [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr w,out uint pid);
 [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] [return:MarshalAs(UnmanagedType.Bool)] private static extern bool IsWindowVisible(IntPtr w);
 [DllImport("user32.dll",SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)] private static extern bool GetWindowRect(IntPtr w,out RECT r);
 [DllImport("user32.dll",CharSet=CharSet.Unicode,EntryPoint="GetClassNameW",SetLastError=true)] private static extern int GetClassName(IntPtr w,StringBuilder s,int n);
 [DllImport("user32.dll",SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)] private static extern bool GetGUIThreadInfo(uint t,ref GUITHREAD g);
 [DllImport("user32.dll",SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)] public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll",SetLastError=true)] [return:MarshalAs(UnmanagedType.Bool)] public static extern bool GetCursorPos(out POINT p);
 [DllImport("user32.dll")] private static extern short GetAsyncKeyState(int key);
 public static bool ExtraClean(){foreach(int k in new[]{4,5,6})if((GetAsyncKeyState(k)&0x8000)!=0)return false;return true;}
 public static Proof Read(long window,long menu,long popup,uint expected){
  IntPtr w=new IntPtr(window),m=new IntPtr(menu),p=new IntPtr(popup);
  uint t=GetWindowThreadProcessId(w,out uint pid);
  if(t==0||pid!=expected||expected==0||w==IntPtr.Zero||m==IntPtr.Zero||p==IntPtr.Zero||p==w||GetForegroundWindow()!=w||
     GetWindowThreadProcessId(p,out uint pp)!=t||pp!=expected||!IsWindowVisible(p))throw new InvalidOperationException("actual independent exact native menu window identity denied");
  var g=new GUITHREAD{size=(uint)Marshal.SizeOf<GUITHREAD>()};
  if(!GetGUIThreadInfo(t,ref g)||g.menuOwner!=w||(g.flags&0x14)!=0x14||(g.flags&0xA)!=0)throw new InvalidOperationException("actual independent native menu thread owner denied");
  var cls=new StringBuilder(32);if(GetClassName(p,cls,cls.Capacity)!=6||cls.ToString()!="#32768")throw new InvalidOperationException("actual exact own native popup class denied");
  int count=GetMenuItemCount(m);uint id=GetMenuItemID(m,3),flags=GetMenuState(m,3,0x400);var name=new StringBuilder(128);
  if(count!=6||id!=3||flags==uint.MaxValue||(flags&0x913)!=0||GetMenuString(m,3,name,name.Capacity,0x400)!=16||name.ToString()!="Cancel reconnect")
   throw new InvalidOperationException("actual independently read exact enabled menu item denied");
  if(!GetMenuItemRect(IntPtr.Zero,m,3,out RECT item)||!GetWindowRect(p,out RECT o)||item.right<=item.left||item.bottom<=item.top||o.right<=o.left||o.bottom<=o.top||
   item.left<o.left||item.top<o.top||item.right>o.right||item.bottom>o.bottom)throw new InvalidOperationException("actual independently read exact menu item geometry denied");
  POINT q=new POINT{X=item.left+(item.right-item.left)/2,Y=item.top+(item.bottom-item.top)/2};
  if(WindowFromPoint(q)!=p||MenuItemFromPoint(IntPtr.Zero,m,q)!=3||GetForegroundWindow()!=w)throw new InvalidOperationException("actual independently read native menu exact item hit denied");
  return new Proof{pid=pid,thread=t,hwnd=window,menu=menu,popup=popup,popupClass="#32768",owner=g.menuOwner.ToInt64(),foreground=GetForegroundWindow().ToInt64(),menuMode=g.flags,
   count=count,id=id,position=3,flags=flags,label="Cancel reconnect",item=item,outer=o,x=q.X,y=q.Y};
 }
}
'@
 }
 $j=[ordered]@{schema='startup-native-tray-driver-v52';frequency=[Diagnostics.Stopwatch]::Frequency;ownedHwnd=[long]$h;anchorX=$null;anchorY=$null;anchorNative=$null;anchorKeys=$null;anchorCursor=$null;issuedTick=$null;open=$null;before=$null;moveTick=$null;moveSucceeded=$null;afterMove=$null;highlight=$null;shot=$null;beforeDown=$null;keyBefore=$null;downTick=$null;downReturned=$null;downObserved=$null;downState=$null;upTick=$null;upReturned=$null;upObserved=$null;upCursor=$null;result=$null;complete=$false;phase='anchor'}
 $prior=[BatchAWindowCapture]::EnterPhysicalPixels();$ownedDown=$false;$failed=$null
 try{
  $frame=Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))
  $x=[int](($frame.left+$frame.right)/2);$y=[int](($frame.top+$frame.bottom)/2-100);$j.anchorX=$x;$j.anchorY=$y
  $anchor=[ReviewQaPointer28]::At($x,$y);$j.anchorNative=$anchor
  Assert-OwnedSafety ($anchor.root-eq$h-and$anchor.foreground-eq$h-and$anchor.pid-eq$script:p.Id-and[StartupQaNativeMenu52]::ExtraClean()) 'actual exact owned main-root native menu anchor'
  $keys=ReviewQa-PhysicalKeys;$j.anchorKeys=$keys;Assert-OwnedSafety (-not($keys.Values -contains $true)) 'actual clean physical menu anchor'
  Assert-OwnedSafety ([StartupQaNativeMenu52]::SetCursorPos($x,$y)) 'actual cursor positioning to own window'
  $cursor=[StartupQaNativeMenu52+POINT]::new();Assert-OwnedSafety ([StartupQaNativeMenu52]::GetCursorPos([ref]$cursor)-and$cursor.X-eq$x-and$cursor.Y-eq$y) 'actual cursor anchor'
  $j.anchorCursor=[ordered]@{x=$cursor.X;y=$cursor.Y;read=$true}
  $clock=[Diagnostics.Stopwatch]::StartNew();$j.phase='open';$j.issuedTick=StartupQa-Signal $sig 'tray'
  $app=Read-CaseJson ($sig+'-tray-native-open') 5;$j.open=$app
  Assert-OwnedSafety ($app.schema-ceq'qa-native-tray-menu-v52'-and$app.pid-eq$script:p.Id-and$app.hwnd-eq$h-and$app.owner-eq$h-and$app.foreground-eq$h-and$app.thread-gt0-and$app.menu-gt0-and$app.popup-gt0-and$app.popupClass-ceq'#32768'-and$app.frequency-eq$j.frequency-and$j.issuedTick-le$app.initTick-and$app.initTick-le$app.tick-and$app.tick-le[Diagnostics.Stopwatch]::GetTimestamp()-and$app.count-eq6-and$app.id-eq3-and$app.position-eq3-and$app.label-ceq'Cancel reconnect') 'actual exact app native popup menu command'
  $j.before=StartupQa-NativeMenuState $app $frame
  Assert-OwnedSafety ($j.before.x-ne$x-or$j.before.y-ne$y) 'actual new physical target, not anchor'
  $j.phase='move';$j.moveTick=[Diagnostics.Stopwatch]::GetTimestamp()
  Assert-OwnedSafety ($clock.Elapsed.TotalMilliseconds-lt5000 -and [StartupQaNativeMenu52]::ExtraClean() -and -not((ReviewQa-PhysicalKeys).Values -contains $true)) 'actual same original bounded menu gesture'
  $j.moveSucceeded=[StartupQaNativeMenu52]::SetCursorPos([int]$app.x,[int]$app.y);Assert-OwnedSafety $j.moveSucceeded 'actual one native popup item cursor move'
  $j.afterMove=StartupQa-NativeMenuState $app $frame
  $cursor=[StartupQaNativeMenu52+POINT]::new();Assert-OwnedSafety ([StartupQaNativeMenu52]::GetCursorPos([ref]$cursor)-and$cursor.X-eq$app.x-and$cursor.Y-eq$app.y) 'actual selected physical popup point'
  $j.phase='highlight';$highlight=Read-CaseJson ($sig+'-tray-native-highlight') 5;$j.highlight=$highlight
  Assert-OwnedSafety ($highlight.schema-ceq'qa-native-tray-highlight-v52'-and$highlight.pid-eq$script:p.Id-and$highlight.thread-eq$app.thread-and$highlight.hwnd-eq$h-and$highlight.menu-eq$app.menu-and$highlight.id-eq3-and($highlight.flags-band0x8013)-eq0x8000-and$highlight.frequency-eq$j.frequency-and$j.moveTick-le$highlight.tick-and$highlight.tick-le[Diagnostics.Stopwatch]::GetTimestamp()) 'actual native WM_MENUSELECT mouse highlight exact command'
  # Capture actual foreground screen once without reactivating the owner (which
  # can dismiss a popup). Independently read the same menu before and after.
  $j.phase='optical';$pre=StartupQa-NativeMenuState $app $frame
  $f=[BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id);Assert-OwnedSafety (InspectorHelp-Same (Frame-Coordinates $f) $frame) 'actual unchanged screen frame before tray popup'
  $width=$frame.right-$frame.left;$height=$frame.bottom-$frame.top
  $bmp=[System.Drawing.Bitmap]::new($width,$height);$graphics=[System.Drawing.Graphics]::FromImage($bmp)
  try{
   $preTick=[Diagnostics.Stopwatch]::GetTimestamp();$graphics.CopyFromScreen($frame.left,$frame.top,0,0,$bmp.Size)
   $post=StartupQa-NativeMenuState $app $frame;$postTick=[Diagnostics.Stopwatch]::GetTimestamp()
   Assert-OwnedSafety (InspectorHelp-Same (Frame-Coordinates ([BatchAWindowCapture]::ReadOwnedFullFrame($h,[uint32]$script:p.Id))) $frame) 'actual unchanged screen frame after tray popup'
   $png=Canonical-RunnerPath (Join-Path $EvidenceRoot ($sig+'-tray-menu.png'));Assert-QA (-not(Test-Path -LiteralPath $png)) 'one exact tray popup optical frame'
   $bmp.Save($png,[System.Drawing.Imaging.ImageFormat]::Png)
   $j.shot=[ordered]@{frame=$frame;sha256=(Get-FileHash -LiteralPath $png -Algorithm SHA256).Hash.ToLowerInvariant();width=$width;height=$height;pre=$pre;post=$post;preTick=$preTick;postTick=$postTick}
   Write-NewUtf8 (Join-Path $EvidenceRoot ($sig+'-tray-menu-native.json')) ($j.shot|ConvertTo-Json -Depth 12)
  }finally{$graphics.Dispose();$bmp.Dispose()}
  $j.phase='physical';$j.beforeDown=StartupQa-NativeMenuState $app $frame;$j.keyBefore=ReviewQa-PhysicalKeys
  $cursor=[StartupQaNativeMenu52+POINT]::new()
  Assert-OwnedSafety ($clock.Elapsed.TotalMilliseconds-lt5000-and[StartupQaNativeMenu52]::ExtraClean()-and-not($j.keyBefore.Values-contains$true)-and[StartupQaNativeMenu52]::GetCursorPos([ref]$cursor)-and$cursor.X-eq$app.x-and$cursor.Y-eq$app.y) 'actual still-correct native popup point before physical click'
  $j.downTick=[Diagnostics.Stopwatch]::GetTimestamp();$j.downReturned=[ReviewQaPointer28]::Down();$ownedDown=$j.downReturned-eq1
  Assert-OwnedSafety $ownedDown 'actual one physical menu click down'
  $edgeClock=[Diagnostics.Stopwatch]::StartNew();do{$j.downObserved=[ReviewQaPointer28]::LeftDown();if(-not$j.downObserved){Start-Sleep -Milliseconds 5}}while(-not$j.downObserved-and$edgeClock.ElapsedMilliseconds-lt100);Assert-OwnedSafety $j.downObserved 'actual own physical down observed'
  $j.downState=StartupQa-NativeMenuState $app $frame
  $j.upTick=[Diagnostics.Stopwatch]::GetTimestamp();$j.upReturned=[ReviewQaPointer28]::Up();if($j.upReturned-eq1){$ownedDown=$false}
  Assert-OwnedSafety ($j.upReturned-eq1) 'actual physical menu click release'
  $edgeClock=[Diagnostics.Stopwatch]::StartNew();do{$j.upObserved=-not[ReviewQaPointer28]::LeftDown();if(-not$j.upObserved){Start-Sleep -Milliseconds 5}}while(-not$j.upObserved-and$edgeClock.ElapsedMilliseconds-lt100);Assert-OwnedSafety $j.upObserved 'actual own click fully released'
  $cursor=[StartupQaNativeMenu52+POINT]::new();$read=[StartupQaNativeMenu52]::GetCursorPos([ref]$cursor);$j.upCursor=[ordered]@{x=$cursor.X;y=$cursor.Y;read=$read};Assert-OwnedSafety ($read-and$cursor.X-eq$app.x-and$cursor.Y-eq$app.y) 'actual cursor unchanged through release'
  $j.phase='return';$result=Read-CaseJson ($sig+'-tray-native-return') 5;$j.result=$result
  Assert-QA ($result.schema-ceq'qa-native-tray-return-v52'-and$result.pid-eq$script:p.Id-and$result.hwnd-eq$h-and$result.menu-eq$app.menu-and$result.selected-eq3-and$result.openObserved-eq$true-and$result.highlightObserved-eq$true-and$result.frequency-eq$j.frequency-and$result.tick-ge$j.upTick) 'actual native TrackPopupMenu return command3, not direct handler'
  $j.complete=$true;$j.phase='complete'
  return $j
 }catch{$failed=$_;throw}finally{
  if($ownedDown){try{$j.upTick=[Diagnostics.Stopwatch]::GetTimestamp();$j.upReturned=[ReviewQaPointer28]::Up();$j.upObserved=-not[ReviewQaPointer28]::LeftDown()}catch{}}
  [BatchAWindowCapture]::LeavePhysicalPixels($prior)
  try{Write-NewUtf8 (Join-Path $EvidenceRoot ($sig+'-tray-native-driver.json')) ($j|ConvertTo-Json -Depth 16)}catch{if($null-eq$failed){throw};Write-Warning 'Actual native tray driver receipt unavailable; original failure preserved'}
 }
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
