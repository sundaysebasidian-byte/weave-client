# Postpublication only: real old app manual Check for updates and actual offered released version. No installer invocation or elevation bypass.
param([Parameter(Mandatory)][string]$GuiPath,[Parameter(Mandatory)][string]$OutputDirectory,[Parameter(Mandatory)][string]$ExpectedSid,[Parameter(Mandatory)][string]$ReleasedVersion)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Must([bool]$ok,[string]$reason){if(!$ok){throw $reason}}
function Hash($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function Safe($p){Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute exact path';$v=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($p));for($x=$v;$x;){if(Test-Path -LiteralPath $x){Must (((Get-Item -LiteralPath $x -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'reparse path rejected'};$n=[IO.Path]::GetDirectoryName($x);if(!$n-or $n-eq $x){break};$x=$n};return $v}
function Child($p,$r){$v=Safe $p;$base=Safe $r;Must ($v.StartsWith($base+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'outside exact owned root';return $v}
function FindOwned($window,[string]$id,[int]$ownedPid){$sw=[Diagnostics.Stopwatch]::StartNew();do{$q=$window.FindAll([System.Windows.Automation.TreeScope]::Descendants,[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::AutomationIdProperty,$id));if($q.Count-eq 1){$p=$q[0];Must ($p.Current.ProcessId-eq $ownedPid-and $p.Current.AutomationId-ceq $id-and $p.Current.IsEnabled) 'actual enabled owned exact UI peer required';return $p};Must ($q.Count-le 1) 'ambiguous actual owned UI peer';Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 5000);throw 'exact owned UI peer unavailable'}
function Visible($peer,$window,[int]$ownedPid){
 if(!$peer.Current.IsOffscreen){return}
 $p=$null;if($peer.TryGetCurrentPattern([System.Windows.Automation.ScrollItemPattern]::Pattern,[ref]$p)){([System.Windows.Automation.ScrollItemPattern]$p).ScrollIntoView()}
 else{
  $scroller=FindOwned $window 'ContentScroll' $ownedPid;$walk=[System.Windows.Automation.TreeWalker]::RawViewWalker;$parent=$peer;$owned=$false
  for($i=0;$i-lt 48-and $null-ne $parent;$i++){
   Must ($parent.Current.ProcessId-eq $ownedPid) 'foreign scroll ancestor'
   if([System.Windows.Automation.Automation]::Compare($parent,$scroller)){$owned=$true;break};$parent=$walk.GetParent($parent)
  }
  Must $owned 'target not within exact content scroll root';$sp=$scroller.GetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern);Must $sp.Current.VerticallyScrollable 'real content scroll unavailable'
  for($i=0;$i-lt 5-and $peer.Current.IsOffscreen;$i++){$sp.Scroll([System.Windows.Automation.ScrollAmount]::NoAmount,[System.Windows.Automation.ScrollAmount]::LargeIncrement);Start-Sleep -Milliseconds 120}
 }
 $sw=[Diagnostics.Stopwatch]::StartNew();do{if(!$peer.Current.IsOffscreen){return};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 3000);throw 'actual owned UI peer offscreen'
}
function WriteReceipt($p,$v){Must (!(Test-Path -LiteralPath $p)) 'fresh proof required';$data=[Text.UTF8Encoding]::new($false).GetBytes(($v|ConvertTo-Json -Depth 12 -Compress));$f=[IO.File]::Open($p+'.pending',[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($data);$f.Flush($true)}finally{$f.Dispose()};[IO.File]::Move($p+'.pending',$p,$false)}
function FindName($w,[string[]]$names,[int]$ownedPid,[bool]$button){
 $all=@();foreach($name in $names){$cond=[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::NameProperty,$name);$nodes=$w.FindAll([System.Windows.Automation.TreeScope]::Descendants,$cond);foreach($q in $nodes){Must ($q.Current.ProcessId-eq $ownedPid) 'foreign offer peer';if(!$button-or $q.Current.ControlType-eq [System.Windows.Automation.ControlType]::Button){$all+=@($q)}}};return $all
}
function Offer-Runtime($e){$id=@($e.GetRuntimeId());Must ($id.Count-ge2-and$id.Count-le32-and@($id|Where-Object {$_-isnot[int]}).Count-eq0) 'exact actual UIA runtime identity';return ($id-join ':')}
function Offer-Row($e,$w,[int]$owner){
 Must ($e.Current.ProcessId-eq$owner) 'foreign offer element';$id=Offer-Runtime $e;$main=Offer-Runtime $w;$anc=[Collections.Generic.List[string]]::new()
 $walk=[System.Windows.Automation.TreeWalker]::RawViewWalker;$p=$e
 for($i=0;$i-lt48;$i++){
  $p=$walk.GetParent($p);if($null-eq$p){break};Must ($p.Current.ProcessId-eq$owner) 'foreign offer parent';$q=Offer-Runtime $p
  Must ($q-cne$id-and!$anc.Contains($q)) 'cyclic offer ancestry';$anc.Add($q);if($q-ceq$main){break}
 }
 Must ($anc.Count-gt0-and$anc[$anc.Count-1]-ceq$main) 'offer element outside owned app root'
 $c=$e.Current;$r=$c.BoundingRectangle;$finite=([double]::IsFinite($r.X)-and[double]::IsFinite($r.Y)-and[double]::IsFinite($r.Width)-and[double]::IsFinite($r.Height)-and$r.Width-gt0-and$r.Height-gt0)
 return [ordered]@{id=$id;pid=$owner;role=$c.ControlType.ProgrammaticName;name=$c.Name;enabled=[bool]$c.IsEnabled;visible=(!$c.IsOffscreen-and$finite);bounds=if($finite){@($r.X,$r.Y,$r.Width,$r.Height)}else{$null};ancestors=@($anc)}
}
function Offer-Contains($a,$b){return ($a.Count-eq4-and$b.Count-eq4-and$b[0]-ge$a[0]-1-and$b[1]-ge$a[1]-1-and$b[0]+$b[2]-le$a[0]+$a[2]+1-and$b[1]+$b[3]-le$a[1]+$a[3]+1)}
function Select-OfferRows($titleRows,$primaryRows,$laterRows,[int]$owner,[string[]]$titles){
 $tt=@($titleRows);$pp=@($primaryRows);$ll=@($laterRows);$all=@($tt)+@($pp)+@($ll);$ids=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
 Must ($tt.Count-le2-and$pp.Count-le1-and$ll.Count-le1) 'ambiguous owned modal role roster'
 foreach($x in $all){Must ($x.pid-eq$owner-and$x.id-cmatch'^-?[0-9]+(?::-?[0-9]+)+$'-and$ids.Add($x.id)-and$x.ancestors.Count-gt0-and$x.ancestors.Count-le48-and($x.enabled-is[bool])-and($x.visible-is[bool])) 'exact distinct owned modal role identities'}
 foreach($x in $tt){Must ($x.name-cin$titles-and$x.role-cin@('ControlType.Window','ControlType.Text')) 'unexpected exact title peer role'}
 foreach($x in @($pp)+@($ll)){Must ($x.role-ceq'ControlType.Button') 'unexpected offer action role'}
 if($tt.Count-eq0-or$pp.Count-eq0-or$ll.Count-eq0){return $null}
 $roots=@($tt|Where-Object {$_.role-ceq'ControlType.Window'});$texts=@($tt|Where-Object {$_.role-ceq'ControlType.Text'})
 Must ($roots.Count-eq1-and$texts.Count-le1) 'one actual owned titled ContentDialog window'
 $root=$roots[0];$primary=$pp[0];$later=$ll[0];$lang=[array]::IndexOf($titles,$root.name);Must ($lang-ge0-and$primary.name-ceq@('Download and install','下载并安装')[$lang]-and$later.name-ceq@('Later','稍后')[$lang]) 'exact single-language dialog actions'
 foreach($x in @($texts)+@($primary,$later)){Must ($x.ancestors-ccontains$root.id) 'offer title/action outside exact dialog';$idx=[array]::IndexOf([string[]]$x.ancestors,[string]$root.id);Must ($idx-ge0-and$x.ancestors.Count-$idx-1-eq$root.ancestors.Count) 'exact common owned root trail length';for($j=0;$j-lt$root.ancestors.Count;$j++){Must ($x.ancestors[$idx+1+$j]-ceq$root.ancestors[$j]) 'exact common root ancestor trail'};if($x.role-ceq'ControlType.Text'){Must ($x.name-ceq$root.name) 'duplicate title is not same dialog text'}}
 if(@($all|Where-Object {!$_.visible}).Count){return $null}
 Must ($primary.enabled-and$later.enabled) 'actual enabled exact dialog actions'
 foreach($x in @($texts)+@($primary,$later)){Must (Offer-Contains $root.bounds $x.bounds) 'visible exact action/title outside modal geometry'}
 return [ordered]@{pid=$owner;root=$root;titleText=if($texts.Count){$texts[0]}else{$null};primary=$primary;later=$later}
}
function Read-Offer($w,[string[]]$titles,[int]$owner){
 $te=@(FindName $w $titles $owner $false);$pe=@(FindName $w @('Download and install','下载并安装') $owner $true);$le=@(FindName $w @('Later','稍后') $owner $true)
 $tr=@($te|ForEach-Object {Offer-Row $_ $w $owner});$pr=@($pe|ForEach-Object {Offer-Row $_ $w $owner});$lr=@($le|ForEach-Object {Offer-Row $_ $w $owner})
 $script:lastOfferCensus=[ordered]@{titles=$tr;primary=$pr;later=$lr}
 $selected=Select-OfferRows $tr $pr $lr $owner $titles;if($null-eq$selected){return $null}
 return [ordered]@{proof=$selected;later=$le[0];primary=$pe[0]}
}
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class WeaveOfferNative {
 [StructLayout(LayoutKind.Sequential)] public struct Rect{public int Left,Top,Right,Bottom;}
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h,out uint p);
 [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h,out Rect r);
 [DllImport("user32.dll")] public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr c);
 [StructLayout(LayoutKind.Sequential)] public struct MonitorInfo{public int Size;public Rect Monitor, Work;public uint Flags;}
 [DllImport("user32.dll")] public static extern IntPtr MonitorFromWindow(IntPtr h,uint flags);
 [DllImport("user32.dll",EntryPoint="GetMonitorInfoW",ExactSpelling=true,CharSet=CharSet.Unicode)] public static extern bool GetMonitorInfoW(IntPtr h,ref MonitorInfo info);
 [DllImport("dwmapi.dll")] public static extern int DwmGetWindowAttribute(IntPtr h,uint attribute,out Rect r,uint size);
 [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h,IntPtr insertAfter,int x,int y,int width,int height,uint flags);
}
'@
function Frame-Rect($r){return [ordered]@{left=[int]$r.Left;top=[int]$r.Top;right=[int]$r.Right;bottom=[int]$r.Bottom}}
function Frame-Valid($r){return ($r.right-gt$r.left-and$r.bottom-gt$r.top-and([long]$r.right-$r.left)-le16384-and([long]$r.bottom-$r.top)-le16384)}
function Frame-Contains($a,$b){return ((Frame-Valid $a)-and(Frame-Valid $b)-and$b.left-ge$a.left-and$b.top-ge$a.top-and$b.right-le$a.right-and$b.bottom-le$a.bottom)}
function Frame-Same($a,$b){return (($a|ConvertTo-Json -Depth 6 -Compress)-ceq($b|ConvertTo-Json -Depth 6 -Compress))}
function Frame-SameOwner($a,$b){return ($a.pid-eq$b.pid-and$a.hwnd-eq$b.hwnd-and$a.foreground-eq$b.foreground-and$a.monitorId-eq$b.monitorId-and(Frame-Same $a.monitor $b.monitor)-and(Frame-Same $a.work $b.work))}
function Frame-FitPlan($x){
 Must ((Frame-Valid $x.window)-and(Frame-Contains $x.window $x.frame)-and(Frame-Contains $x.monitor $x.work)-and$x.pid-gt0-and$x.hwnd-gt0-and$x.hwnd-eq$x.foreground-and$x.monitorId-gt0) 'exact owned native window and monitor geometry'
 $wr=$x.window;$fr=$x.frame;$work=$x.work
 if(Frame-Contains $work $fr){return [ordered]@{move=$false;x=$wr.left;y=$wr.top;width=$wr.right-$wr.left;height=$wr.bottom-$wr.top}}
 # Fit the entire outer window within the one actual monitor work area,
 # avoiding border/DPI virtualization and never touching display settings.
 $width=[Math]::Min([long]$wr.right-$wr.left,[long]$work.right-$work.left-32)
 $height=[Math]::Min([long]$wr.bottom-$wr.top,[long]$work.bottom-$work.top-32)
 Must ($width-ge300-and$height-ge200-and$width-le8192-and$height-le8192) 'actual usable owned monitor area'
 $xx=[Math]::Max([long]$work.left+16,[Math]::Min([long]$wr.left,[long]$work.right-16-$width))
 $yy=[Math]::Max([long]$work.top+16,[Math]::Min([long]$wr.top,[long]$work.bottom-16-$height))
 return [ordered]@{move=$true;x=[int]$xx;y=[int]$yy;width=[int]$width;height=[int]$height}
}
function Read-OwnedFrame($proc){
 $prev=[WeaveOfferNative]::SetThreadDpiAwarenessContext([IntPtr](-4));Must ($prev-ne[IntPtr]::Zero) 'exact physical screen coordinate context'
 try{
  $proc.Refresh();Must (!$proc.HasExited) 'actual owned process alive';$h=$proc.MainWindowHandle;$fg=[WeaveOfferNative]::GetForegroundWindow();[uint32]$owner=0
  $tid=[WeaveOfferNative]::GetWindowThreadProcessId($h,[ref]$owner)
  Must ($h-ne[IntPtr]::Zero-and$fg-eq$h-and$tid-gt0-and$owner-eq$proc.Id) 'exact actual foreground app owner before physical geometry'
  $w=[WeaveOfferNative+Rect]::new();$f=[WeaveOfferNative+Rect]::new()
  Must ([WeaveOfferNative]::GetWindowRect($h,[ref]$w)) 'actual outer window rectangle'
  Must ([WeaveOfferNative]::DwmGetWindowAttribute($h,9,[ref]$f,16)-eq0) 'actual physical DWM frame rectangle'
  $mon=[WeaveOfferNative]::MonitorFromWindow($h,2);Must ($mon-ne[IntPtr]::Zero) 'actual nearest monitor'
  $mi=[WeaveOfferNative+MonitorInfo]::new();$mi.Size=[Runtime.InteropServices.Marshal]::SizeOf([type][WeaveOfferNative+MonitorInfo])
  Must ([WeaveOfferNative]::GetMonitorInfoW($mon,[ref]$mi)) 'actual physical monitor and work rect'
  [uint32]$owner2=0;$null=[WeaveOfferNative]::GetWindowThreadProcessId($h,[ref]$owner2);Must ([WeaveOfferNative]::GetForegroundWindow()-eq$h-and$owner2-eq$proc.Id) 'exact same foreground owner after native geometry'
  $x=[ordered]@{pid=[int]$owner;hwnd=$h.ToInt64();foreground=$fg.ToInt64();monitorId=$mon.ToInt64();window=(Frame-Rect $w);frame=(Frame-Rect $f);monitor=(Frame-Rect $mi.Monitor);work=(Frame-Rect $mi.Work)}
  $null=Frame-FitPlan $x;return $x
 }finally{$null=[WeaveOfferNative]::SetThreadDpiAwarenessContext($prev)}
}
function Fit-OwnedWindow($proc,$path){
 $before=$null;$plan=$null;$after=$null;$samples=[Collections.Generic.List[object]]::new();$moveCount=0;$done=$false;$clock=[Diagnostics.Stopwatch]::StartNew()
 try{
  $before=Read-OwnedFrame $proc;$plan=Frame-FitPlan $before
  if($plan.move){
   $fresh=Read-OwnedFrame $proc;Must (Frame-Same $before $fresh) 'exact current owned native frame before sole move'
   $prev=[WeaveOfferNative]::SetThreadDpiAwarenessContext([IntPtr](-4));Must ($prev-ne[IntPtr]::Zero) 'actual native DPI movement context'
   try{
    $h=[IntPtr]$before.hwnd;[uint32]$owner=0;$null=[WeaveOfferNative]::GetWindowThreadProcessId($h,[ref]$owner)
    Must ([WeaveOfferNative]::GetForegroundWindow()-eq$h-and$owner-eq$proc.Id) 'exact same foreground owned move only'
    $moveCount=1;Must ([WeaveOfferNative]::SetWindowPos($h,[IntPtr]::Zero,$plan.x,$plan.y,$plan.width,$plan.height,0x14)) 'one exact owned window fit without activation'
   }finally{$null=[WeaveOfferNative]::SetThreadDpiAwarenessContext($prev)}
  }
  $prior=$null
  for($i=0;$i-lt20-and$clock.ElapsedMilliseconds-le2300;$i++){
   $after=Read-OwnedFrame $proc;Must (Frame-SameOwner $before $after) 'actual same owned monitor during fit'
   $ms=[int]$clock.ElapsedMilliseconds;$samples.Add([ordered]@{ms=$ms;geometry=$after})
   if((Frame-Contains $after.work $after.frame)-and($null-ne$prior)-and(Frame-Same $prior.geometry $after)-and$ms-$prior.ms-ge100){$done=$true;break}
   $prior=$samples[$samples.Count-1];Start-Sleep -Milliseconds 110
  }
  Must ($done-and$clock.ElapsedMilliseconds-le2500) 'actual bounded same-owned physical frame settlement';return $after
 }finally{
  WriteReceipt $path ([ordered]@{scope='one disposable old-app foreground frame fit; no monitor/system changes';before=$before;plan=$plan;after=$after;moveCount=$moveCount;samples=@($samples.ToArray());complete=$done})
 }
}
function CaptureOwned($proc,$path,$fit,$framePath){
 Add-Type -AssemblyName System.Drawing.Common;$prev=[WeaveOfferNative]::SetThreadDpiAwarenessContext([IntPtr](-4));Must ($prev-ne[IntPtr]::Zero) 'exact physical screenshot context'
 $before=$null;$after=$null;$shot=$false
 try{
  $before=Read-OwnedFrame $proc;Must ((Frame-SameOwner $fit $before)-and(Frame-Contains $before.work $before.frame)) 'actual same fitted foreground DWM frame contained'
  $r=$before.frame;$width=$r.right-$r.left;$height=$r.bottom-$r.top;Must ($width-ge300-and$height-ge200-and$width-le8192-and$height-le8192) 'actual exact complete DWM dimensions'
  $bmp=[System.Drawing.Bitmap]::new($width,$height);$g=[System.Drawing.Graphics]::FromImage($bmp)
  try{
   $g.CopyFromScreen($r.left,$r.top,0,0,[System.Drawing.Size]::new($width,$height))
   $after=Read-OwnedFrame $proc;Must (Frame-Same $before $after) 'exact same owned foreground/DWM geometry through sole capture'
   $bmp.Save($path,[System.Drawing.Imaging.ImageFormat]::Png);$shot=$true
  }finally{$g.Dispose();$bmp.Dispose()}
  return [ordered]@{sha256=Hash $path;width=$width;height=$height;physicalOwnedForeground=$true}
 }finally{$null=[WeaveOfferNative]::SetThreadDpiAwarenessContext($prev);WriteReceipt $framePath ([ordered]@{before=$before;after=$after;singleCapture=$shot})}
}
$i=[Security.Principal.WindowsIdentity]::GetCurrent();$principal=[Security.Principal.WindowsPrincipal]::new($i);Must ($i.User.Value-ceq $ExpectedSid-and !$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'exact ordinary disposable postpublication user required';$v=[version]$ReleasedVersion;Must ($v.Build-ge 0-and $v.Revision-eq -1-and $v.ToString()-ceq $ReleasedVersion-and $v-gt [version]'0.5.10') 'exact newer released version';$gui=Child $GuiPath (Join-Path $env:ProgramFiles 'Weave\versions');$out=Safe $OutputDirectory;Must ([Diagnostics.FileVersionInfo]::GetVersionInfo($gui).FileVersion.TrimEnd([char]0x20)-ceq '0.5.10.0') 'actual old installed GUI only'
# Fresh ordinary profile for manual smoke. Disable only this synthetic profile's background update checks (manual checks remain supported). No production/user settings.
$local=Safe ([Environment]::GetFolderPath('LocalApplicationData'));$data=Child (Join-Path $local 'Weave') $local;Must (!(Test-Path -LiteralPath $data)) 'fresh isolated ordinary data path';New-Item -ItemType Directory $data|Out-Null;[IO.File]::WriteAllText((Join-Path $data 'close-behavior.txt'),'exit',[Text.UTF8Encoding]::new($false));[IO.File]::WriteAllBytes((Join-Path $data 'windows-update-preference'),[byte[]](48));$env:WEAVE_DATA_ROOT=$null;$env:WEAVE_UI_SELF_TEST=$null;$env:WEAVE_UI_CAPTURE=Join-Path $out 'old-live-start.png';$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $out 'old-live-start-error.txt'
$proc=$null;$ok=$false;$closed=$false;$shot=$null;$actualTitle=$null;$err=0;$script:lastOfferCensus=$null;$beforeOffer=$null;$afterOffer=$null
try{
 $proc=Start-Process -FilePath $gui -WorkingDirectory (Split-Path $gui -Parent) -PassThru;$sw=[Diagnostics.Stopwatch]::StartNew();do{$proc.Refresh();Must (!$proc.HasExited) 'actual old GUI exited';if((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and $proc.MainWindowHandle-ne 0){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 30000);Must ((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and $proc.MainWindowHandle-ne 0-and !(Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC)-and $proc.MainModule.FileName-ieq $gui) 'actual installed old GUI startup'
 $fit=Fit-OwnedWindow $proc (Join-Path $out 'actual-window-fit.json')
 Add-Type -AssemblyName UIAutomationClient;$w=[System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle);Must ($w.Current.ProcessId-eq $proc.Id) 'old GUI exact owner';$nav=FindOwned $w 'Nav3' $proc.Id;Visible $nav $w $proc.Id;$selection=$nav.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern);$selection.Select();Must $selection.Current.IsSelected 'actual old settings';$manual=FindOwned $w 'ManualWindowsUpdateButton' $proc.Id;Visible $manual $w $proc.Id;$manual.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()

 $titles=@(('Update available: '+$ReleasedVersion),('发现新版本 '+$ReleasedVersion));$sw.Restart();$offer=$null
 do{$offer=Read-Offer $w $titles $proc.Id;if($null-ne$offer){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 60000)
 Must ($null-ne$offer) 'actual old GUI exact owned dialog not visible';$beforeOffer=$offer.proof;$actualTitle=$beforeOffer.root.name
 $capture=Join-Path $out 'actual-old-live-offer.png';Must (!(Test-Path -LiteralPath $capture)) 'one fresh exact offer capture';$shot=CaptureOwned $proc $capture $fit (Join-Path $out 'actual-capture-frame.json')
 $captureFrame=Get-Content -LiteralPath (Join-Path $out 'actual-capture-frame.json') -Raw|ConvertFrom-Json -DateKind String
 $r=$captureFrame.before.frame
 foreach($control in @($beforeOffer.titleText,$beforeOffer.primary,$beforeOffer.later)){if($null-ne$control){$b=$control.bounds;Must ($b[0]-ge$r.left-and$b[1]-ge$r.top-and$b[0]+$b[2]-le$r.right-and$b[1]+$b[3]-le$r.bottom) 'actual complete physical screenshot contains visible action/title'}}
 $fresh=Read-Offer $w $titles $proc.Id;Must ($null-ne$fresh) 'owned modal retired before actual action';$afterOffer=$fresh.proof
 Must (($beforeOffer|ConvertTo-Json -Depth 8 -Compress)-ceq($afterOffer|ConvertTo-Json -Depth 8 -Compress)-and[System.Windows.Automation.Automation]::Compare($offer.later,$fresh.later)) 'exact same visible dialog and later peer before/after capture'
 # Actual Later only, no download/elevation or forged input. Original independent transport and signed upgrade cover the actual package.
 $fresh.later.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke();$sw.Restart();do{if(@(FindName $w $titles $proc.Id $false).Count-eq0){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt5000);Must (@(FindName $w $titles $proc.Id $false).Count-eq0) 'actual old dialog did not close';$ok=$true
 Must ($proc.CloseMainWindow()-and $proc.WaitForExit(10000)-and $proc.ExitCode-eq 0) 'actual old GUI normal close';$closed=$true
}catch{$err=[int]$_.Exception.HResult;throw}finally{if($proc){if(!$proc.HasExited){$proc.Kill($true);$null=$proc.WaitForExit(10000)};$proc.Dispose()};WriteReceipt (Join-Path $out 'old-live-ownership.json') ([ordered]@{scope='actual owned dialog title role and raw ancestry; exact pre/post screen capture';before=$beforeOffer;after=$afterOffer;lastCensus=$script:lastOfferCensus;actualLaterDismissed=$ok});WriteReceipt (Join-Path $out 'old-live-offer.json') ([ordered]@{scope='actual old manual public update offer, later only; no installer invocation, approval bypass or GUI install claim';actualOldVersion='0.5.10';releasedVersion=$ReleasedVersion;actualOfferedTitle=$actualTitle;actualOffer=$ok;actualNormalExit=$closed;ordinaryNonAdmin=$true;ownerMatched=$true;actualCapture=$shot;installerInvoked=$false;errorHResult=$err})}
