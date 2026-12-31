# Postpublication only: additionally actual primary Download and install from own old GUI on existing disposable hosted administrator.
param([Parameter(Mandatory)][string]$GuiPath,[Parameter(Mandatory)][string]$OutputDirectory,[Parameter(Mandatory)][string]$ReleasedVersion,[Parameter(Mandatory)][string]$ExpectedSHA256,[Parameter(Mandatory)][long]$ExpectedBytes,[Parameter(Mandatory)][string]$ExpectedHead)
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
# One actual hosted administrator run of the OLD GUI's real Download and install path.
# It uses the existing disposable elevated runner, never changes UAC or impersonates consent.
# Only the exact newly launched signed staged installer or verified descendants may receive UIA input.
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
Must ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_REPOSITORY-ceq'sundaysebasidian-byte/weave-client'-and$env:GITHUB_RUN_ATTEMPT-ceq'1') 'exact disposable hosted interactive test only'
$identity=[Security.Principal.WindowsIdentity]::GetCurrent();$principal=[Security.Principal.WindowsPrincipal]::new($identity)
Must ($principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'existing disposable elevated runner only; no elevation bypass permitted'
Must ($ExpectedSHA256-cmatch'^[a-f0-9]{64}$'-and$ExpectedBytes-gt100000000-and$ExpectedHead-cmatch'^[a-f0-9]{40}$'-and$ReleasedVersion-ceq'0.5.12') 'exact released signed input'
$gui=Child $GuiPath (Join-Path $env:ProgramFiles 'Weave\versions');$oldRelease=Split-Path $gui -Parent;Must ([Diagnostics.FileVersionInfo]::GetVersionInfo($gui).FileVersion.TrimEnd([char]0x20)-ceq'0.5.11.0') 'actual old installed GUI'
$out=Safe $OutputDirectory;Must (!(Test-Path -LiteralPath $out)) 'fresh interactive-only proof directory';New-Item -ItemType Directory -Path $out|Out-Null
$runnerRoot=Safe $env:RUNNER_TEMP;$data=Child (Join-Path $runnerRoot 'weave-public-primary-012-profile') $runnerRoot;Must (!(Test-Path -LiteralPath $data)) 'fresh separate admin-owned profile, not ordinary-account writable evidence root';New-Item -ItemType Directory -Path $data|Out-Null
$marker=Join-Path $data 'interactive-acceptance.txt';$pref=Join-Path $data 'close-behavior.txt'
[IO.File]::WriteAllText($marker,'exact disposable OTA interactive profile',[Text.UTF8Encoding]::new($false));[IO.File]::WriteAllText($pref,'tray',[Text.UTF8Encoding]::new($false));[IO.File]::WriteAllBytes((Join-Path $data 'windows-update-preference'),[byte[]](48));$markerSHA=Hash $marker;$prefSHA=Hash $pref
$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_SELF_TEST','WEAVE_APPEARANCE_UPDATE_SELF_TEST','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE');$saved=@{};foreach($n in $envNames){$saved[$n]=[Environment]::GetEnvironmentVariable($n)}
$env:WEAVE_DATA_ROOT=$data;$env:WEAVE_UI_SELF_TEST=$null;$env:WEAVE_APPEARANCE_UPDATE_SELF_TEST=$null;$env:WEAVE_UI_CAPTURE=Join-Path $out 'actual-old-start.png';$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $out 'old-start-error.txt';$env:WEAVE_PREVIEW_LANGUAGE='en';$env:WEAVE_PREVIEW_PAGE='0'
$proc=$null;$oldNative=$null;$installer=$null;$held=[Collections.Generic.List[object]]::new();$actions=[Collections.Generic.List[object]]::new();$admitted=$false;$primaryClicked=$false;$stageVerified=$false;$actualInstallerStarted=$false;$committed=$false;$oldExited=$false;$legacyExit=$false;$normalSetupExit=$false;$closed=$false;$errorType=$null;$stage='startup';$offerProof=$null;$installerProof=$null;$afterProof=$null;$clock=[Diagnostics.Stopwatch]::StartNew()
function UninstallRoots{
 if(-not ('WeaveQaUninstallPath' -as [type])){Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Runtime.InteropServices;
using System.ComponentModel;
using System.Security.Principal;
using Microsoft.Win32.SafeHandles;
public static class WeaveQaUninstallPath {
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 public static extern uint GetShortPathNameW(string path,StringBuilder output,uint capacity);
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 public static extern uint GetLongPathNameW(string path,StringBuilder output,uint capacity);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)]
 static extern SafeProcessHandle OpenProcess(uint access,bool inherit,uint pid);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)]
 static extern bool GetProcessTimes(SafeProcessHandle p,out long created,out long exited,out long kernel,out long user);
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 static extern bool QueryFullProcessImageNameW(SafeProcessHandle p,uint flags,StringBuilder name,ref uint count);
 [DllImport("advapi32.dll",ExactSpelling=true,SetLastError=true)]
 static extern bool OpenProcessToken(SafeProcessHandle process,uint access,out SafeAccessTokenHandle token);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)]
 static extern uint WaitForSingleObject(SafeProcessHandle p,uint milliseconds);
 public sealed class Observed : IDisposable {
  private SafeProcessHandle handle;
  public string ImagePath {get;}
  public DateTime CreationUtc {get;}
  public Observed(SafeProcessHandle p,string path,DateTime created) { handle=p;ImagePath=path;CreationUtc=created; }
  public bool Retired() { uint r=WaitForSingleObject(handle,0);if(r==0)return true;if(r==0x102)return false;throw new Win32Exception(Marshal.GetLastWin32Error(),"child wait failed"); }
  public void Dispose(){handle.Dispose();}
 }
 public static Observed Observe(uint pid,string expectedSid,DateTime cimCreationUtc,DateTime launchUtc) {
  // PROCESS_QUERY_LIMITED_INFORMATION + SYNCHRONIZE; TOKEN_QUERY only.
  var p=OpenProcess(0x00101000,false,pid);if(p.IsInvalid){int error=Marshal.GetLastWin32Error();p.Dispose();throw new Win32Exception(error,"child query handle");}
  try {
   if(!GetProcessTimes(p,out long c,out _,out _,out _))throw new Win32Exception(Marshal.GetLastWin32Error(),"child creation time");
   DateTime created=DateTime.FromFileTimeUtc(c);
   if(created<launchUtc||Math.Abs((created-cimCreationUtc).Ticks)>10000)throw new InvalidOperationException("child creation identity mismatch");
   if(!OpenProcessToken(p,0x0008,out var token))throw new Win32Exception(Marshal.GetLastWin32Error(),"child token query");
   using(token)using(var i=new WindowsIdentity(token.DangerousGetHandle())){
    if(!string.Equals(i.User?.Value,expectedSid,StringComparison.Ordinal))throw new InvalidOperationException("child exact runner SID mismatch");
   }
   uint cap=32768;var b=new StringBuilder((int)cap);
   if(!QueryFullProcessImageNameW(p,0,b,ref cap))throw new Win32Exception(Marshal.GetLastWin32Error(),"child Win32 image path");
   if(cap==0||cap>=32768)throw new InvalidOperationException("child Win32 image path length");
   var result=new Observed(p,b.ToString(),created);p=null;return result;
  }finally{p?.Dispose();}
 }
}
'@}
 # Current runner only: current process TEMP and the exact current token's
 # LocalApplicationData\Temp, whose parent relationship is independently proved.
 $profile=Safe ([Environment]::GetFolderPath('UserProfile'));$local=Safe ([Environment]::GetFolderPath('LocalApplicationData'))
 Must ($local-ieq(Join-Path $profile 'AppData\Local')) 'exact current runner profile LocalApplicationData'
 $candidates=@(@((Safe ([IO.Path]::GetTempPath())),(Safe (Join-Path $local 'Temp')))|Select-Object -Unique);$aliases=[Collections.Generic.List[string]]::new()
 foreach($candidate in $candidates){
  Must (Test-Path -LiteralPath $candidate -PathType Container) 'exact existing runner TEMP root'
  $b=[Text.StringBuilder]::new(32768);$n=[WeaveQaUninstallPath]::GetLongPathNameW($candidate,$b,[uint32]$b.Capacity);Must ($n-gt0-and$n-lt$b.Capacity) 'exact native TEMP long path';$long=Safe $b.ToString()
  $null=$b.Clear();$n=[WeaveQaUninstallPath]::GetShortPathNameW($long,$b,[uint32]$b.Capacity);Must ($n-gt0-and$n-lt$b.Capacity) 'exact native TEMP short path';$short=PreserveUninstallAlias $b.ToString() $long
  foreach($r in @($long,$short)){Must (Test-Path -LiteralPath $r -PathType Container) 'exact existing native TEMP alias';if(@($aliases|Where-Object {$_-ieq$r}).Count-eq0){$aliases.Add($r)}}
 }
 Must ($aliases.Count-ge1-and$aliases.Count-le4) 'bounded exact runner TEMP aliases';return $aliases.ToArray()
}
function NormalizeUninstallPath([string]$p){
 # Only an ordinary local drive DOS path or the equivalent local extended form.
 if($p -cmatch '^\\\\\?\\[A-Za-z]:\\'){$p=$p.Substring(4)}
 Must ($p-match '^[A-Za-z]:\\(?:[A-Za-z0-9_.~ -]+\\)*[A-Za-z0-9_.~ -]+$'-and@($p.Split('\')|Where-Object {$_-in @('.','..')}).Count-eq0) 'second-phase path lexical form'
 return $p
}
function PreserveUninstallAlias([string]$raw,[string]$canonical){
 # Path.GetFullPath inside Safe expands 8.3 names. Verify the actual native
 # alias resolves to the same canonical directory, but do not discard the
 # original alias needed by Inno's process and final log.
 $alias=NormalizeUninstallPath $raw
 Must ((Safe $alias)-ieq$canonical) 'native short TEMP alias does not resolve to exact long root'
 return $alias
}
# Retain a verified read-only kernel handle at admission; external Process.ExitCode may become null after an otherwise proven exit (actual V5 control).
if(-not ('WeavePublicSetupExitV2' -as [type])){Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.Principal;
using Microsoft.Win32.SafeHandles;
public sealed class WeavePublicSetupExitV2 : IDisposable {
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)] static extern SafeProcessHandle OpenProcess(uint access,bool inherit,uint pid);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)] static extern bool GetProcessTimes(SafeProcessHandle h,out long c,out long e,out long k,out long u);
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)] static extern bool QueryFullProcessImageNameW(SafeProcessHandle h,uint flags,StringBuilder b,ref uint n);
 [DllImport("advapi32.dll",ExactSpelling=true,SetLastError=true)] static extern bool OpenProcessToken(SafeProcessHandle h,uint access,out SafeAccessTokenHandle token);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)] static extern uint WaitForSingleObject(SafeProcessHandle h,uint ms);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)] static extern bool GetExitCodeProcess(SafeProcessHandle h,out uint code);
 private SafeProcessHandle handle;
 public string Image {get;}
 public DateTime BirthUTC {get;}
 public uint Pid {get;}
 private WeavePublicSetupExitV2(SafeProcessHandle h,uint pid,string image,DateTime birth){handle=h;Pid=pid;Image=image;BirthUTC=birth;}
 public static WeavePublicSetupExitV2 Admit(uint pid,DateTime birth,string sid){
  var h=OpenProcess(0x00101000,false,pid);if(h.IsInvalid){int e=Marshal.GetLastWin32Error();h.Dispose();throw new Win32Exception(e,"setup process query handle");}
  try {
   if(!GetProcessTimes(h,out long c,out _,out _,out _))throw new Win32Exception(Marshal.GetLastWin32Error(),"setup process birth");
   var actual=DateTime.FromFileTimeUtc(c);if(actual!=birth)throw new InvalidOperationException("setup process birth changed");
   if(!OpenProcessToken(h,0x0008,out var token))throw new Win32Exception(Marshal.GetLastWin32Error(),"setup process token query");
   using(token)using(var i=new WindowsIdentity(token.DangerousGetHandle())){if(!string.Equals(i.User?.Value,sid,StringComparison.Ordinal))throw new InvalidOperationException("setup process exact runner SID");}
   uint n=32768;var b=new StringBuilder((int)n);if(!QueryFullProcessImageNameW(h,0,b,ref n)||n==0||n>=32768)throw new Win32Exception(Marshal.GetLastWin32Error(),"setup process image query");
   if(WaitForSingleObject(h,0)!=0x102)throw new InvalidOperationException("setup already retired at admission");
   var r=new WeavePublicSetupExitV2(h,pid,b.ToString(),actual);h=null;return r;
  } finally{h?.Dispose();}
 }
 public bool Retired(){uint r=WaitForSingleObject(handle,0);if(r==0)return true;if(r==0x102)return false;throw new Win32Exception(Marshal.GetLastWin32Error(),"setup native wait");}
 public DateTime ExitUtc(){if(!Retired())throw new InvalidOperationException("setup still active");if(!GetProcessTimes(handle,out _,out long e,out _,out _)||e==0)throw new Win32Exception(Marshal.GetLastWin32Error(),"setup native exit time");return DateTime.FromFileTimeUtc(e);}
 public uint ExitCode(){if(!Retired())throw new InvalidOperationException("setup is not retired");if(!GetExitCodeProcess(handle,out uint n))throw new Win32Exception(Marshal.GetLastWin32Error(),"setup native exit code");return n;}
 public void Dispose(){handle.Dispose();}
}
'@}
# Real exact owned top-level native windows; no reading unrelated window titles.
if(-not ('WeavePublicInstallerWindows' -as [type])){Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public static class WeavePublicInstallerWindows {
 delegate bool EnumWindow(IntPtr h,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumWindows(EnumWindow cb,IntPtr p);
 [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
 [DllImport("user32.dll")] public static extern bool IsWindowEnabled(IntPtr h);
 [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr h,StringBuilder s,int n);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern int GetWindowText(IntPtr h,StringBuilder s,int n);
 [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
 [DllImport("user32.dll")] public static extern IntPtr GetAncestor(IntPtr h,uint flag);
 public sealed class Row {public IntPtr Hwnd{get;set;} public uint Pid{get;set;} public uint Thread{get;set;} public bool Enabled{get;set;} public string Class{get;set;} public string Title{get;set;}}
 public static Row[] Owned(uint[] pids){
  var own=new HashSet<uint>(pids);var rows=new List<Row>();EnumWindow cb=(h,_)=>{uint p;uint t=GetWindowThreadProcessId(h,out p);if(!own.Contains(p)||t==0||!IsWindowVisible(h))return true;
   var c=new StringBuilder(128);var n=new StringBuilder(256);GetClassName(h,c,c.Capacity);GetWindowText(h,n,n.Capacity);
   rows.Add(new Row{Hwnd=h,Pid=p,Thread=t,Class=c.ToString(),Title=n.ToString(),Enabled=IsWindowEnabled(h)});return true;};EnumWindows(cb,IntPtr.Zero);return rows.ToArray();
 }
}
'@}
$script:childCensus=[Collections.Generic.List[object]]::new();$script:windowCensus=[Collections.Generic.List[object]]::new();$script:focusCensus=[Collections.Generic.List[object]]::new();$script:windowSignature='';$script:focusCounts=@{}
function Keep-OwnedRow($p,$native,[string]$path,[int]$parent){
 $canonical=Safe $path;$birth=$p.StartTime.ToUniversalTime();Must ($native.Pid-eq$p.Id-and$native.BirthUTC-eq$birth-and(Safe $native.Image)-ieq$canonical-and!$native.Retired()) 'independent held native process identity'
 $row=[ordered]@{process=$p;native=$native;pid=$p.Id;birthUTC=$birth.ToString('o');image=$canonical;nativeImage=$native.Image;parent=$parent}
 Must ($held.Count-lt16-and!@($held|Where-Object{$_.pid-eq$row.pid}).Count) 'bounded exact unique setup owners';$held.Add($row);return $row
}
function Add-SetupOwner($p,[string]$path,[int]$parent){
 $native=$null
 try{
  $p.Refresh();Must (!$p.HasExited-and(Safe $p.MainModule.FileName)-ieq(Safe $path)) 'exact outer setup image retained'
  $native=[WeavePublicSetupExitV2]::Admit([uint32]$p.Id,$p.StartTime.ToUniversalTime(),$identity.User.Value)
  $row=Keep-OwnedRow $p $native $path $parent;$native=$null;return $row
 }finally{if($native){$native.Dispose()}}
}
function Find-HeldOwner([int]$id){
 foreach($r in $held){if($r.pid-eq$id){try{$r.process.Refresh();if(!$r.native.Retired()-and!$r.process.HasExited-and$r.process.StartTime.ToUniversalTime().ToString('o')-ceq$r.birthUTC){return $r}}catch{}}};return $null
}
function TempSetupImage([string]$image){
 $raw=NormalizeUninstallPath $image;$path=Safe $raw
 foreach($root in $script:actualSetupTempRoots){if(($raw.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase)-or$path.StartsWith($root+'\',[StringComparison]::OrdinalIgnoreCase))-and[IO.Path]::GetFileName($path)-match'(?i)^(Weave-Setup|Weave-Windows-0\.5\.12-x64-Setup|setup|_setup)\.tmp$'){return $path}}
 return $null
}
function Discover-SetupChildren{
 foreach($r in @($held.ToArray())){
  # A retained exited parent still proves its instance and its exact lifetime.
  # A child created after that actual exit cannot be admitted via reused PID.
  $parentGone=$r.native.Retired();$parentExit=if($parentGone){$r.native.ExitUtc()}else{$null};$parentBirth=[datetime]::Parse($r.birthUTC).ToUniversalTime()
  foreach($c in @(Get-CimInstance Win32_Process -Filter ("ParentProcessId="+$r.pid) -Property ProcessId,ParentProcessId,CreationDate,Name -OperationTimeoutSec 2 -ErrorAction SilentlyContinue)){
   if($c.ProcessId-le0-or$c.ParentProcessId-ne$r.pid-or@($held|Where-Object{$_.pid-eq$c.ProcessId}).Count){continue}
   if($c.Name-notmatch'(?i)^(Weave-Setup|Weave-Windows-0\.5\.12-x64-Setup|setup|_setup)\.tmp$'){if($script:childCensus.Count-lt120-and!@($script:childCensus|Where-Object{$_.pid-eq$c.ProcessId-and$_.reason-ceq'name-not-setup-temp'}).Count){$script:childCensus.Add([ordered]@{pid=[int]$c.ProcessId;parent=$r.pid;name=[string]$c.Name;admitted=$false;reason='name-not-setup-temp'})};continue}
   $p=$null;$native=$null;$keep=$false;$reason='process-query';$image=$null;$birthUTC=$null
   try{
    $p=Get-Process -Id $c.ProcessId -ErrorAction Stop;$birth=$p.StartTime.ToUniversalTime();$birthUTC=$birth.ToString('o');$ct=$c.CreationDate.ToUniversalTime();$reason='cim-native-birth-or-parent-lifetime';Must ([Math]::Abs(($birth-$ct).Ticks)-le10000-and$birth-ge$parentBirth-and$birth-ge$clickUTC-and(!$parentGone-or$birth-le$parentExit)) 'exact native setup child birth and actual parent lifetime'
    $reason='native-query-sid-path';$native=[WeavePublicSetupExitV2]::Admit([uint32]$p.Id,$birth,$identity.User.Value);$image=$native.Image
    $reason='not-exact-owned-temp';$path=TempSetupImage $native.Image;Must ($null-ne$path) 'exact current runner TEMP setup image'
    # Recheck parent retirement time if it changed during native admission.
    $reason='parent-retired-before-child';Must (!$r.native.Retired()-or$birth-le$r.native.ExitUtc()) 'actual child born during exact retained parent'
    $null=Keep-OwnedRow $p $native $path $r.pid;$keep=$true;$reason='retained-native-child'
   }catch{$reason=$reason}finally{
    if($script:childCensus.Count-lt120-and!@($script:childCensus|Where-Object{$_.pid-eq$c.ProcessId-and$_.reason-ceq$reason}).Count){$script:childCensus.Add([ordered]@{pid=[int]$c.ProcessId;parent=$r.pid;name=[string]$c.Name;birthUTC=$birthUTC;nativeImage=$image;admitted=$keep;reason=$reason})}
    if(!$keep){if($native){$native.Dispose()};if($p){$p.Dispose()}}
   }
  }
 }
}
# Exact observed native T independently from actual V8 and the shipped AppVerName.
function Test-ExactSetupWizardTitle([string]$title){return ($title -iin @('Setup','Setup - Weave','Weave Setup','Setup - Weave Windows 0.5.12'))}
function Test-ExactSetupInfoTitle([string]$title){return ($title -iin @('Setup','Setup - Weave','Weave','Information','Setup - Weave Windows 0.5.12','Weave Windows 0.5.12'))}
function Observe-ExactSetupWindows([bool]$committed){
 $active=@($held|Where-Object{!$_.native.Retired()});$ids=[uint32[]]@($active|ForEach-Object{[uint32]$_.pid});$fg=[WeaveOfferNative]::GetForegroundWindow();[uint32]$fgPid=0;if($fg-ne[IntPtr]::Zero){$null=[WeaveOfferNative]::GetWindowThreadProcessId($fg,[ref]$fgPid)}
 $rows=@([WeavePublicInstallerWindows]::Owned($ids));$summary=@($rows|ForEach-Object{[ordered]@{pid=[int]$_.Pid;hwnd=$_.Hwnd.ToInt64();thread=[int]$_.Thread;class=$_.Class;title=$_.Title;enabled=$_.Enabled;foreground=($_.Hwnd-eq$fg)}})
 $sig=([ordered]@{active=@($ids);foregroundPID=$fgPid;ownedWindows=$summary;committed=$committed}|ConvertTo-Json -Depth 6 -Compress)
 if($sig-cne$script:windowSignature-and$script:windowCensus.Count-lt120){$script:windowSignature=$sig;$script:windowCensus.Add([ordered]@{elapsedMS=$clock.ElapsedMilliseconds;active=@($ids);foregroundPID=$fgPid;ownedWindows=$summary;committed=$committed})}
 $wizard=@($rows|Where-Object{$_.Enabled-and$_.Class-ceq'TWizardForm'-and(Test-ExactSetupWizardTitle $_.Title)})
 $info=@($rows|Where-Object{$committed-and$_.Enabled-and$_.Class-ceq'#32770'-and(Test-ExactSetupInfoTitle $_.Title)})
 $wanted=if($info.Count){$info}else{$wizard};if(@($wanted).Count-ne1){return $null};$q=@($wanted)[0];$owner=Find-HeldOwner ([int]$q.Pid);if(!$owner){return $null}
 if($fg-ne$q.Hwnd){
  $key=$q.Hwnd.ToInt64();$n=if($script:focusCounts.ContainsKey($key)){[int]$script:focusCounts[$key]}else{0}
  if($n-ge2){return $null};$script:focusCounts[$key]=$n+1
  $ok=[WeavePublicInstallerWindows]::SetForegroundWindow($q.Hwnd);Start-Sleep -Milliseconds 100
  if([WeaveOfferNative]::GetForegroundWindow()-ne$q.Hwnd){try{ $w=[System.Windows.Automation.AutomationElement]::FromHandle($q.Hwnd);if($w.Current.ProcessId-eq$owner.pid){$w.SetFocus()}}catch{};Start-Sleep -Milliseconds 100}
  $actual=[WeaveOfferNative]::GetForegroundWindow();$script:focusCensus.Add([ordered]@{pid=$owner.pid;birthUTC=$owner.birthUTC;hwnd=$key;normalForegroundReturn=$ok;expectedForeground=($actual-eq$q.Hwnd);attempt=$n+1});if($actual-ne$q.Hwnd){return $null}
 }
 [uint32]$now=0;$null=[WeavePublicInstallerWindows]::GetWindowThreadProcessId($q.Hwnd,[ref]$now);if($now-ne$owner.pid-or[WeaveOfferNative]::GetForegroundWindow()-ne$q.Hwnd-or!$q.Enabled){return $null}
 $w=[System.Windows.Automation.AutomationElement]::FromHandle($q.Hwnd);if($w.Current.ProcessId-ne$owner.pid-or$w.Current.IsOffscreen){return $null}
 return [ordered]@{window=$w;owner=$owner;class=$q.Class;title=$q.Title;hwnd=$q.Hwnd}
}
function Current-NewInstall{
 $sv=Get-CimInstance Win32_Service -Filter "Name='WeaveCore'" -ErrorAction SilentlyContinue
 if(!$sv-or$sv.State-cne'Running'){return $null}
 $path=[string]$sv.PathName
 if($path.StartsWith('"')-and$path.EndsWith('"')){$path=$path.Substring(1,$path.Length-2)}
 $base=Join-Path $env:ProgramFiles 'Weave\versions';$prefix=$base+[IO.Path]::DirectorySeparatorChar+$ExpectedHead+'-'
 if(!$path.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase)-or!$path.EndsWith('\service\Weave.Core.Service.exe',[StringComparison]::OrdinalIgnoreCase)){return $null}
 $release=Split-Path (Split-Path $path -Parent) -Parent
 $candidate=Child (Join-Path $release 'Weave.Windows.exe') $base
 if(!(Test-Path -LiteralPath $candidate -PathType Leaf)-or[Diagnostics.FileVersionInfo]::GetVersionInfo($candidate).FileVersion.TrimEnd([char]0x20)-cne'0.5.12.0'){return $null}
 return [ordered]@{version='0.5.12';servicePath=$path;serviceRunning=$true;newGui=$candidate;newGuiSHA256=(Hash $candidate);oldPayloadPresent=(Test-Path -LiteralPath $gui -PathType Leaf)}
}
# Isolated disposable hosted fallback for no actual actionable UIA peer. Exact process, visible native child, caption and foreground are re-read before one physical click.
if(-not ('WeavePublicNativeButton58' -as [type])){Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public static class WeavePublicNativeButton58 {
 [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left,Top,Right,Bottom; }
 [StructLayout(LayoutKind.Sequential)] public struct Point { public int X,Y; }
 delegate bool EnumWindow(IntPtr h,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumChildWindows(IntPtr h,EnumWindow f,IntPtr p);
 [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
 [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr h,uint flag);
 [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
 [DllImport("user32.dll")] static extern bool IsWindowEnabled(IntPtr h);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr h,StringBuilder s,int n);
 [DllImport("user32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr SendMessageTimeout(IntPtr h,uint msg,UIntPtr w,StringBuilder s,uint flags,uint time,out UIntPtr bytes);
 [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h,out Rect r);
 [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] static extern IntPtr WindowFromPoint(Point p);
 [DllImport("user32.dll")] static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll")] static extern void mouse_event(uint f,uint x,uint y,uint b,UIntPtr extra);
 [DllImport("user32.dll")] static extern IntPtr SetThreadDpiAwarenessContext(IntPtr c);
 public static string Caption(string s) => s.Replace("&","").Trim();
 public static bool ButtonClass(string s)=> s=="TNewButton"||s=="TButton"||s=="Button";
 public sealed class Row {
  public long Hwnd{get;set;} public uint Pid{get;set;} public uint Thread{get;set;}
  public string Class{get;set;} public string Caption{get;set;} public bool Enabled{get;set;}
  public int Left{get;set;} public int Top{get;set;} public int Right{get;set;} public int Bottom{get;set;}
 }
 public static Row[] Owned(IntPtr top,uint owner) {
  if(owner==0||top==IntPtr.Zero||GetWindowThreadProcessId(top,out uint rootPid)==0||rootPid!=owner||GetForegroundWindow()!=top||!IsWindowVisible(top)||!IsWindowEnabled(top))return Array.Empty<Row>();
  var rows=new List<Row>();IntPtr prev=SetThreadDpiAwarenessContext(new IntPtr(-4));
  try{
   EnumChildWindows(top,(h,_)=>{
    uint tid=GetWindowThreadProcessId(h,out uint p);
    if(tid==0||p!=owner||GetAncestor(h,2)!=top||!IsWindowVisible(h)||rows.Count>=96)return true;
    var c=new StringBuilder(128);GetClassName(h,c,c.Capacity);if(!ButtonClass(c.ToString()))return true;
    var n=new StringBuilder(256);if(SendMessageTimeout(h,0x000D,new UIntPtr(256),n,2,80,out UIntPtr length)==IntPtr.Zero||length.ToUInt64()>=256)return true;
    if(!GetWindowRect(h,out Rect r))return true;
    rows.Add(new Row{Hwnd=h.ToInt64(),Pid=p,Thread=tid,Class=c.ToString(),Caption=Caption(n.ToString()),Enabled=IsWindowEnabled(h),Left=r.Left,Top=r.Top,Right=r.Right,Bottom=r.Bottom});
    return true;
   },IntPtr.Zero);return rows.ToArray();
  }finally{if(prev!=IntPtr.Zero)SetThreadDpiAwarenessContext(prev);}
 }
 public static string Message(string s)=> string.Join(" ",s.Split((char[])null,StringSplitOptions.RemoveEmptyEntries));
 public static Row[] OwnedDialogText(IntPtr top,uint owner) {
  if(owner==0||top==IntPtr.Zero||GetWindowThreadProcessId(top,out uint rootPid)==0||rootPid!=owner||GetForegroundWindow()!=top||!IsWindowVisible(top)||!IsWindowEnabled(top))return Array.Empty<Row>();
  var cls=new StringBuilder(128);GetClassName(top,cls,cls.Capacity);if(cls.ToString()!="#32770")return Array.Empty<Row>();
  var rows=new List<Row>();bool overflow=false;IntPtr prev=SetThreadDpiAwarenessContext(new IntPtr(-4));
  try{
   EnumChildWindows(top,(h,_)=>{
    uint tid=GetWindowThreadProcessId(h,out uint pid);
    if(tid==0||pid!=owner||GetAncestor(h,2)!=top||!IsWindowVisible(h))return true;
    var c=new StringBuilder(128);GetClassName(h,c,c.Capacity);if(c.ToString()!="Static")return true;
    if(rows.Count>=32){overflow=true;return false;}
    var n=new StringBuilder(512);if(SendMessageTimeout(h,0x000D,new UIntPtr(512),n,2,80,out UIntPtr length)==IntPtr.Zero||length.ToUInt64()>=512)return true;
    if(!GetWindowRect(h,out Rect r))return true;
    rows.Add(new Row{Hwnd=h.ToInt64(),Pid=pid,Thread=tid,Class=c.ToString(),Caption=Message(n.ToString()),Enabled=IsWindowEnabled(h),Left=r.Left,Top=r.Top,Right=r.Right,Bottom=r.Bottom});return true;
   },IntPtr.Zero);return overflow?Array.Empty<Row>():rows.ToArray();
  }finally{if(prev!=IntPtr.Zero)SetThreadDpiAwarenessContext(prev);}
 }
 public static bool Click(IntPtr top,uint owner,Row target,string[] allowed){
  if(target==null||target.Pid!=owner||!target.Enabled||!ButtonClass(target.Class)||Array.IndexOf(allowed,target.Caption)<0)return false;
  var prev=SetThreadDpiAwarenessContext(new IntPtr(-4));
  try{
   var current=Array.FindAll(Owned(top,owner),x=>x.Enabled&&Array.IndexOf(allowed,x.Caption)>=0);
   if(current.Length!=1)return false;var a=current[0];
   if(a.Hwnd!=target.Hwnd||a.Pid!=target.Pid||a.Thread!=target.Thread||a.Class!=target.Class||a.Caption!=target.Caption||a.Left!=target.Left||a.Top!=target.Top||a.Right!=target.Right||a.Bottom!=target.Bottom||a.Right-a.Left<4||a.Bottom-a.Top<4)return false;
   if(!GetWindowRect(top,out Rect r)||a.Left<r.Left||a.Top<r.Top||a.Right>r.Right||a.Bottom>r.Bottom)return false;
   int x=a.Left+(a.Right-a.Left)/2,y=a.Top+(a.Bottom-a.Top)/2;var pt=new Point{X=x,Y=y};var h=new IntPtr(a.Hwnd);
   if(GetForegroundWindow()!=top||WindowFromPoint(pt)!=h||GetWindowThreadProcessId(h,out uint p)==0||p!=owner||GetAncestor(h,2)!=top||!IsWindowVisible(h)||!IsWindowEnabled(h)||!SetCursorPos(x,y)||GetForegroundWindow()!=top||WindowFromPoint(pt)!=h)return false;
   mouse_event(2,0,0,0,UIntPtr.Zero);mouse_event(4,0,0,0,UIntPtr.Zero);return true;
  }finally{if(prev!=IntPtr.Zero)SetThreadDpiAwarenessContext(prev);}
 }
}

'@}

if(-not ('WeaveLegacyTrayNativeV5' -as [type])){Add-Type @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public static class WeaveLegacyTrayNativeV5 {
 [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left,Top,Right,Bottom; }
 [StructLayout(LayoutKind.Sequential)] public struct Point { public int X,Y; }
 [StructLayout(LayoutKind.Sequential)] public struct GuiThreadInfo { public int Size,Flags; public IntPtr Active,Focus,Capture,MenuOwner,MoveSize,Caret; public Rect CaretRect; }
 [StructLayout(LayoutKind.Sequential)] public struct MenuBarInfo { public int Size; public Rect Bounds; public IntPtr Menu,MenuWindow; public int Flags; }
 delegate bool WindowEnum(IntPtr h,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumWindows(WindowEnum fn,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumThreadWindows(uint thread,WindowEnum fn,IntPtr p);
 [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h,out uint p);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr h,StringBuilder n,int len);
 [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
 [DllImport("user32.dll")] public static extern bool GetGUIThreadInfo(uint t,ref GuiThreadInfo i);
 [DllImport("user32.dll",EntryPoint="PostMessageW",ExactSpelling=true)] public static extern bool PostMessage(IntPtr h,uint m,UIntPtr w,IntPtr l);
 [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h,out Rect r);
 [DllImport("user32.dll")] public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr c);
 [DllImport("user32.dll")] public static extern IntPtr WindowFromPoint(Point p);
 [DllImport("user32.dll")] public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll")] public static extern void mouse_event(uint f,uint x,uint y,uint data,UIntPtr extra);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] public static extern bool GetMenuBarInfo(IntPtr h,int objectId,int item,ref MenuBarInfo info);
 [DllImport("user32.dll")] public static extern int GetMenuItemCount(IntPtr menu);
 [DllImport("user32.dll")] public static extern uint GetMenuItemID(IntPtr menu,int pos);
 [DllImport("user32.dll")] public static extern uint GetMenuState(IntPtr menu,uint pos,uint flags);
 [DllImport("user32.dll",EntryPoint="GetMenuStringW",ExactSpelling=true,CharSet=CharSet.Unicode)] public static extern int GetMenuString(IntPtr menu,uint pos,StringBuilder text,int cap,uint flags);
 [DllImport("user32.dll")] public static extern bool GetMenuItemRect(IntPtr h,IntPtr menu,uint item,out Rect r);
 public static GuiThreadInfo ReadThread(uint thread) {
  var i=new GuiThreadInfo{Size=Marshal.SizeOf<GuiThreadInfo>()};if(!GetGUIThreadInfo(thread,ref i))i.Size=0;return i;
 }
 public static bool ActiveMenu(uint thread,IntPtr owner) {
  var i=ReadThread(thread);return i.Size!=0&&(i.Flags&(4|16))!=0&&i.MenuOwner==owner;
 }
 public static bool IsOwnedPopup(IntPtr h,uint pid,uint thread) {
  uint p;var t=GetWindowThreadProcessId(h,out p);if(p!=pid||t!=thread||!IsWindowVisible(h))return false;
  var n=new StringBuilder(32);GetClassName(h,n,n.Capacity);return n.ToString()=="#32768";
 }
 public static IntPtr[] Menus(uint pid,uint thread) {
  var result=new HashSet<IntPtr>();
  WindowEnum cb=(h,_)=>{if(IsOwnedPopup(h,pid,thread))result.Add(h);return true;};
  EnumThreadWindows(thread,cb,IntPtr.Zero);EnumWindows(cb,IntPtr.Zero);var a=new IntPtr[result.Count];result.CopyTo(a);return a;
 }
 public static MenuBarInfo PopupInfo(IntPtr h) {
  var m=new MenuBarInfo{Size=Marshal.SizeOf<MenuBarInfo>()};if(!GetMenuBarInfo(h,-4,0,ref m))m.Size=0;return m;
 }
}
'@}
$script:nativeButtonCensus=[Collections.Generic.List[object]]::new();$script:buttonSignature=""
function Invoke-NativeOwnedWizardButton($window,$owner,[string[]]$allowed){
 $before=[WeaveOfferNative]::GetForegroundWindow();[uint32]$pidNow=0;$null=[WeaveOfferNative]::GetWindowThreadProcessId($before,[ref]$pidNow)
 if($before-eq[IntPtr]::Zero-or$pidNow-ne$owner.pid-or$window.Current.ProcessId-ne$owner.pid-or$owner.native.Retired()){return $false}
 $rows=@([WeavePublicNativeButton58]::Owned($before,[uint32]$owner.pid))
 $nativeRows=@($rows|ForEach-Object{[ordered]@{hwnd=$_.Hwnd;pid=$_.Pid;thread=$_.Thread;class=$_.Class;caption=$_.Caption;enabled=$_.Enabled;bounds=@($_.Left,$_.Top,$_.Right,$_.Bottom)}})
 $sig=([ordered]@{pid=$owner.pid;hwnd=$before.ToInt64();rows=$nativeRows;allowed=$allowed}|ConvertTo-Json -Compress -Depth 5)
 if($sig-cne$script:buttonSignature-and$script:nativeButtonCensus.Count-lt120){$script:buttonSignature=$sig;$script:nativeButtonCensus.Add([ordered]@{topHwnd=$before.ToInt64();pid=$owner.pid;birthUTC=$owner.birthUTC;foreground=$true;rows=$nativeRows;allowed=$allowed})}
 $wanted=@($rows|Where-Object{$_.Enabled-and$_.Caption-cin$allowed});if($wanted.Count-ne1){return $false}
 $peer=$wanted[0];$name=$peer.Caption;$prior=@($actions|Where-Object{$_.name-ceq$name})
 if(($name-ceq'Install'-or$name-ceq'Finish'-or$name-ceq'OK')-and$prior.Count){return $false}
 if(($name-ceq'Next'-or$name-ceq'Next >')-and@($actions|Where-Object{$_.name-cin@('Next','Next >')}).Count-ge3){return $false}
 $item=[ordered]@{name=$name;pid=$owner.pid;birthUTC=$owner.birthUTC;ownerClass=$window.Current.ClassName;ownerTitle=$window.Current.Name;hwnd=$before.ToInt64();elapsedMs=$clock.ElapsedMilliseconds;kind='exact-owned native button physical click';nativeButton=[ordered]@{hwnd=$peer.Hwnd;pid=$peer.Pid;thread=$peer.Thread;class=$peer.Class;caption=$peer.Caption;enabled=$peer.Enabled;bounds=@($peer.Left,$peer.Top,$peer.Right,$peer.Bottom)}}
 if($actions.Count-eq0-or$name-cin@('Finish','OK')){
  $shotName=if($actions.Count-eq0){'actual-first-wizard.png'}elseif($name-ceq'Finish'){'actual-finish-wizard.png'}else{'actual-update-complete-message.png'};$shot=Join-Path $out $shotName;Must (!(Test-Path -LiteralPath $shot)) 'fresh actual wizard shot'
  $dpi=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext([IntPtr](-4));$bitmap=$null;$graphics=$null
  try{
   $rect=[WeaveLegacyTrayNativeV5+Rect]::new();Must ([WeaveLegacyTrayNativeV5]::GetWindowRect($before,[ref]$rect)-and$before-eq[WeaveOfferNative]::GetForegroundWindow()-and$rect.Right-$rect.Left-ge100-and$rect.Bottom-$rect.Top-ge100-and$rect.Right-$rect.Left-le2400-and$rect.Bottom-$rect.Top-le1600) 'actual bounded exact owned setup window capture'
   $bitmap=[Drawing.Bitmap]::new(($rect.Right-$rect.Left),($rect.Bottom-$rect.Top));$graphics=[Drawing.Graphics]::FromImage($bitmap);$graphics.CopyFromScreen($rect.Left,$rect.Top,0,0,$bitmap.Size);[uint32]$again=0;$null=[WeaveOfferNative]::GetWindowThreadProcessId($before,[ref]$again);Must ($before-eq[WeaveOfferNative]::GetForegroundWindow()-and$again-eq$owner.pid) 'same exact owner throughout actual wizard capture';$bitmap.Save($shot,[Drawing.Imaging.ImageFormat]::Png)
   $item.capture=[ordered]@{name=$shotName;sha256=(Hash $shot);width=$bitmap.Width;height=$bitmap.Height}
  }finally{if($graphics){$graphics.Dispose()};if($bitmap){$bitmap.Dispose()};if($dpi-ne[IntPtr]::Zero){$null=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext($dpi)}}
 }
 Must (!$owner.native.Retired()-and[WeavePublicNativeButton58]::Click($before,[uint32]$owner.pid,$peer,$allowed)) 'same exact enabled native child rechecked after physical capture and before single click'
 $actions.Add($item);return $true
}

$script:modalCensus=[Collections.Generic.List[object]]::new();$script:modalSignature=''
function Observe-ActualCompletionMessage($selected,$owner){
 $top=$selected.hwnd;[uint32]$pidNow=0;$null=[WeavePublicInstallerWindows]::GetWindowThreadProcessId($top,[ref]$pidNow)
 $expected='Weave was updated. Open it again from the Start menu.'
 Must ($selected.class-ceq'#32770'-and(Test-ExactSetupInfoTitle $selected.title)-and$pidNow-eq$owner.pid-and!$owner.native.Retired()-and[WeaveOfferNative]::GetForegroundWindow()-eq$top) 'same exact foreground owned completion dialog'
 $uia=@()
 try{$uia=@($selected.window.FindAll([System.Windows.Automation.TreeScope]::Descendants,[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::ControlTypeProperty,[System.Windows.Automation.ControlType]::Text))|Where-Object{$_.Current.ProcessId-eq$owner.pid-and!$_.Current.IsOffscreen-and[WeavePublicNativeButton58]::Message([string]$_.Current.Name)-ceq$expected})}catch{}
 $native=@([WeavePublicNativeButton58]::OwnedDialogText($top,[uint32]$owner.pid));$rows=@($native|ForEach-Object{[ordered]@{hwnd=$_.Hwnd;pid=$_.Pid;class=$_.Class;text=$_.Caption;bounds=@($_.Left,$_.Top,$_.Right,$_.Bottom)}})
 $matches=@($rows|Where-Object{$_.text-ceq$expected-and$_.pid-eq$owner.pid-and$_.class-ceq'Static'})
 $source=if($uia.Count-eq1){'actual UIA Text'}elseif($uia.Count-eq0-and$matches.Count-eq1){'actual native Static text'}else{'unresolved'}
 $ob=[ordered]@{pid=$owner.pid;birthUTC=$owner.birthUTC;topHwnd=$top.ToInt64();class=$selected.class;title=$selected.title;foreground=$true;canonicalMessage=$expected;uiaExactCount=$uia.Count;nativeExactCount=$matches.Count;nativeRows=$rows;source=$source;messageMatched=($source-cne'unresolved')}
 $sig=$ob|ConvertTo-Json -Depth 5 -Compress
 if($sig-cne$script:modalSignature-and$script:modalCensus.Count-lt40){$script:modalSignature=$sig;$script:modalCensus.Add($ob)}
 return ($source-cne'unresolved')
}

function Invoke-OwnedWizardButton($window,$owner,[string[]]$allowed){
 $walk=$window.FindAll([System.Windows.Automation.TreeScope]::Descendants,[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::ControlTypeProperty,[System.Windows.Automation.ControlType]::Button))
 $eligible=@()
 foreach($e in $walk){if($e.Current.ProcessId-ne$owner.pid-or$e.Current.IsOffscreen-or!$e.Current.IsEnabled){continue};$name=([string]$e.Current.Name).Replace('&','').Trim();if($name-cin$allowed){$eligible+=@([ordered]@{e=$e;name=$name})}}
 if($eligible.Count-eq0){return (Invoke-NativeOwnedWizardButton $window $owner $allowed)}
 if($eligible.Count-ne1){return $false}
 $before=[WeaveOfferNative]::GetForegroundWindow();[uint32]$ownerNow=0;$null=[WeaveOfferNative]::GetWindowThreadProcessId($before,[ref]$ownerNow)
 Must ($ownerNow-eq$owner.pid-and$before-ne[IntPtr]::Zero-and$window.Current.ProcessId-eq$owner.pid-and$eligible[0].e.Current.ProcessId-eq$owner.pid) 'exact current owned installer window, no global input'
 $name=$eligible[0].name
 $prior=@($actions|Where-Object{$_.name-ceq$name});if(($name-ceq'Install'-or$name-ceq'Finish'-or$name-ceq'OK')-and$prior.Count){return $false}
 if(($name-ceq'Next'-or$name-ceq'Next >')-and@($actions|Where-Object{$_.name-cin@('Next','Next >')}).Count-ge3){return $false}
 $item=[ordered]@{name=$name;pid=$owner.pid;birthUTC=$owner.birthUTC;ownerClass=$window.Current.ClassName;ownerTitle=$window.Current.Name;hwnd=$before.ToInt64();elapsedMs=$clock.ElapsedMilliseconds;kind='UIA.Invoke'}
 $peer=$eligible[0].e;$pattern=$null
 if($actions.Count-eq0-or$name-cin@('Finish','OK')){
  $shotName=if($actions.Count-eq0){'actual-first-wizard.png'}elseif($name-ceq'Finish'){'actual-finish-wizard.png'}else{'actual-update-complete-message.png'};$shot=Join-Path $out $shotName;Must (!(Test-Path -LiteralPath $shot)) 'fresh actual wizard shot'
  $dpi=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext([IntPtr](-4));$bitmap=$null;$graphics=$null
  try{
   $rect=[WeaveLegacyTrayNativeV5+Rect]::new();Must ([WeaveLegacyTrayNativeV5]::GetWindowRect($before,[ref]$rect)-and$before-eq[WeaveOfferNative]::GetForegroundWindow()-and$rect.Right-$rect.Left-ge100-and$rect.Bottom-$rect.Top-ge100-and$rect.Right-$rect.Left-le2400-and$rect.Bottom-$rect.Top-le1600) 'actual bounded exact owned setup window capture'
   $bitmap=[Drawing.Bitmap]::new(($rect.Right-$rect.Left),($rect.Bottom-$rect.Top));$graphics=[Drawing.Graphics]::FromImage($bitmap);$graphics.CopyFromScreen($rect.Left,$rect.Top,0,0,$bitmap.Size);[uint32]$again=0;$null=[WeaveOfferNative]::GetWindowThreadProcessId($before,[ref]$again);Must ($before-eq[WeaveOfferNative]::GetForegroundWindow()-and$again-eq$owner.pid) 'same exact owner throughout actual wizard capture';$bitmap.Save($shot,[Drawing.Imaging.ImageFormat]::Png)
   $item.capture=[ordered]@{name=$shotName;sha256=(Hash $shot);width=$bitmap.Width;height=$bitmap.Height}
  }finally{if($graphics){$graphics.Dispose()};if($bitmap){$bitmap.Dispose()};if($dpi-ne[IntPtr]::Zero){$null=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext($dpi)}}
  Must ($before-eq[WeaveOfferNative]::GetForegroundWindow()-and$peer.Current.ProcessId-eq$owner.pid-and$peer.Current.IsEnabled-and!$peer.Current.IsOffscreen-and([string]$peer.Current.Name).Replace('&','').Trim()-ceq$name) 'same exact actual wizard peer after capture'
 }
 if($peer.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern,[ref]$pattern)){([System.Windows.Automation.InvokePattern]$pattern).Invoke()}
 else{
  $rect=$peer.Current.BoundingRectangle;Must ([double]::IsFinite($rect.X)-and[double]::IsFinite($rect.Y)-and[double]::IsFinite($rect.Width)-and[double]::IsFinite($rect.Height)-and$rect.Width-gt2-and$rect.Height-gt2) 'actual finite enabled owned button bounds'
  $dpi=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext([IntPtr](-4));try{
   $pt=[WeaveLegacyTrayNativeV5+Point]::new();$pt.X=[int][Math]::Floor($rect.X+$rect.Width/2);$pt.Y=[int][Math]::Floor($rect.Y+$rect.Height/2);$at=[WeaveLegacyTrayNativeV5]::WindowFromPoint($pt);[uint32]$hit=0;$null=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($at,[ref]$hit)
   Must ($before-eq[WeaveOfferNative]::GetForegroundWindow()-and$hit-eq$owner.pid-and[WeavePublicInstallerWindows]::GetAncestor($at,2)-eq$before-and$peer.Current.IsEnabled-and!$peer.Current.IsOffscreen-and$peer.Current.ProcessId-eq$owner.pid-and([string]$peer.Current.Name).Replace('&','').Trim()-ceq$name) 'actual exact UIA button point within same owned foreground installer'
   $item.kind='exact-owned physical click';Must ([WeaveLegacyTrayNativeV5]::SetCursorPos($pt.X,$pt.Y)) 'exact disposable wizard button pointer';[WeaveLegacyTrayNativeV5]::mouse_event(2,0,0,0,[UIntPtr]::Zero);[WeaveLegacyTrayNativeV5]::mouse_event(4,0,0,0,[UIntPtr]::Zero)
  }finally{if($dpi-ne[IntPtr]::Zero){$null=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext($dpi)}}
 }
 $actions.Add($item);return $true
}
function Assert-LiveOldClosed($live){
 $p=$live.process;Must ($p.Id-eq$live.pid-and$p.StartTime.ToUniversalTime().ToString('o')-ceq$live.birthUTC) 'exact old primary GUI identity'
 $exited=$p.WaitForExit(15000);$code=if($exited){$p.ExitCode}else{$null};$markers=((Hash $live.marker)-ceq$live.before-and(Hash $live.close)-ceq$live.prefBefore)
 WriteReceipt (Join-Path $live.root 'after.json') ([ordered]@{pid=$live.pid;birthUTC=$live.birthUTC;exited=$exited;exitCode=$code;markerAndTrayPreferenceUnchanged=$markers;actualLegacyExplicitTrayExit=$true})
 Must ($exited-and$code-eq0-and$markers) 'actual legacy primary GUI normal exit, unchanged data'
 $live.verifiedExit=$true
}
# Disposable hosted actual old native menu. V4 UIA dropdown census was nonrepresentative.
# Use documented GUITHREADINFO popup state + GetMenuBarInfo OBJID_CLIENT + exact item ID/label/geometry.
function Exit-LiveOldViaTray($live){
 Must ($env:GITHUB_ACTIONS-ceq'true'-and$env:GITHUB_WORKFLOW-ceq'Windows public update readback') 'disposable legacy menu only'
 $p=$live.process;$p.Refresh();$b=Get-Content -LiteralPath (Join-Path $live.root 'before.json') -Raw|ConvertFrom-Json -DateKind String
 Must (!$p.HasExited-and$p.Id-eq$live.pid-and$p.StartTime.ToUniversalTime().ToString('o')-ceq$live.birthUTC-and$p.MainModule.FileName-ieq$b.exe-and(Hash $b.exe)-ceq$b.sha256-and$p.MainWindowHandle.ToInt64()-eq$b.hwnd-and$live.prefBefore-ceq(Hash $live.close)-and[IO.File]::ReadAllText($live.close)-ceq'tray') 'exact live old GUI default tray and file'
 Add-Type -AssemblyName System.Drawing
 if(-not ('WeaveLegacyTrayNativeV5' -as [type])){Add-Type @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public static class WeaveLegacyTrayNativeV5 {
 [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left,Top,Right,Bottom; }
 [StructLayout(LayoutKind.Sequential)] public struct Point { public int X,Y; }
 [StructLayout(LayoutKind.Sequential)] public struct GuiThreadInfo { public int Size,Flags; public IntPtr Active,Focus,Capture,MenuOwner,MoveSize,Caret; public Rect CaretRect; }
 [StructLayout(LayoutKind.Sequential)] public struct MenuBarInfo { public int Size; public Rect Bounds; public IntPtr Menu,MenuWindow; public int Flags; }
 delegate bool WindowEnum(IntPtr h,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumWindows(WindowEnum fn,IntPtr p);
 [DllImport("user32.dll")] static extern bool EnumThreadWindows(uint thread,WindowEnum fn,IntPtr p);
 [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h,out uint p);
 [DllImport("user32.dll",CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr h,StringBuilder n,int len);
 [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
 [DllImport("user32.dll")] public static extern bool GetGUIThreadInfo(uint t,ref GuiThreadInfo i);
 [DllImport("user32.dll",EntryPoint="PostMessageW",ExactSpelling=true)] public static extern bool PostMessage(IntPtr h,uint m,UIntPtr w,IntPtr l);
 [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h,out Rect r);
 [DllImport("user32.dll")] public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr c);
 [DllImport("user32.dll")] public static extern IntPtr WindowFromPoint(Point p);
 [DllImport("user32.dll")] public static extern bool SetCursorPos(int x,int y);
 [DllImport("user32.dll")] public static extern void mouse_event(uint f,uint x,uint y,uint data,UIntPtr extra);
 [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
 [DllImport("user32.dll")] public static extern bool GetMenuBarInfo(IntPtr h,int objectId,int item,ref MenuBarInfo info);
 [DllImport("user32.dll")] public static extern int GetMenuItemCount(IntPtr menu);
 [DllImport("user32.dll")] public static extern uint GetMenuItemID(IntPtr menu,int pos);
 [DllImport("user32.dll")] public static extern uint GetMenuState(IntPtr menu,uint pos,uint flags);
 [DllImport("user32.dll",EntryPoint="GetMenuStringW",ExactSpelling=true,CharSet=CharSet.Unicode)] public static extern int GetMenuString(IntPtr menu,uint pos,StringBuilder text,int cap,uint flags);
 [DllImport("user32.dll")] public static extern bool GetMenuItemRect(IntPtr h,IntPtr menu,uint item,out Rect r);
 public static GuiThreadInfo ReadThread(uint thread) {
  var i=new GuiThreadInfo{Size=Marshal.SizeOf<GuiThreadInfo>()};if(!GetGUIThreadInfo(thread,ref i))i.Size=0;return i;
 }
 public static bool ActiveMenu(uint thread,IntPtr owner) {
  var i=ReadThread(thread);return i.Size!=0&&(i.Flags&(4|16))!=0&&i.MenuOwner==owner;
 }
 public static bool IsOwnedPopup(IntPtr h,uint pid,uint thread) {
  uint p;var t=GetWindowThreadProcessId(h,out p);if(p!=pid||t!=thread||!IsWindowVisible(h))return false;
  var n=new StringBuilder(32);GetClassName(h,n,n.Capacity);return n.ToString()=="#32768";
 }
 public static IntPtr[] Menus(uint pid,uint thread) {
  var result=new HashSet<IntPtr>();
  WindowEnum cb=(h,_)=>{if(IsOwnedPopup(h,pid,thread))result.Add(h);return true;};
  EnumThreadWindows(thread,cb,IntPtr.Zero);EnumWindows(cb,IntPtr.Zero);var a=new IntPtr[result.Count];result.CopyTo(a);return a;
 }
 public static MenuBarInfo PopupInfo(IntPtr h) {
  var m=new MenuBarInfo{Size=Marshal.SizeOf<MenuBarInfo>()};if(!GetMenuBarInfo(h,-4,0,ref m))m.Size=0;return m;
 }
}
'@}
 $h=$p.MainWindowHandle;[uint32]$owner=0;$thread=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($h,[ref]$owner)
 Must ($owner-eq$p.Id-and$thread-gt0-and[WeaveLegacyTrayNativeV5]::IsWindowVisible($h)) 'actual visible exact old main owner'
 # Keep the actual pointer inside the verified old foreground window before posting the real tray callback.
 # No guessed screen coordinate: the popup opens at this known owned position.
 $dpi=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext([IntPtr](-4));$bitmap=$null;$g=$null
 $census=[Collections.Generic.List[object]]::new();$menuH=[IntPtr]::Zero;$menu=[IntPtr]::Zero;$quitPos=-1;$quitLabel='';$found=$false
 try{
  $r=[WeaveLegacyTrayNativeV5+Rect]::new();Must ([WeaveLegacyTrayNativeV5]::GetWindowRect($h,[ref]$r)-and$r.Right-$r.Left-ge200-and$r.Bottom-$r.Top-ge200) 'actual old window geometry'
  $pt=[WeaveLegacyTrayNativeV5+Point]::new();$pt.X=$r.Left+50;$pt.Y=$r.Top+70;[uint32]$pointerOwner=0;$at=[WeaveLegacyTrayNativeV5]::WindowFromPoint($pt);$null=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($at,[ref]$pointerOwner)
  if($pointerOwner-eq$owner){$null=[WeaveLegacyTrayNativeV5]::SetCursorPos($pt.X,$pt.Y)}
  Must ([WeaveLegacyTrayNativeV5]::PostMessage($h,0x805a,[UIntPtr]90,[IntPtr]0x205)) 'actual exact old TrayIcon callback'
  $clock=[Diagnostics.Stopwatch]::StartNew()
  do{
   $info=[WeaveLegacyTrayNativeV5]::ReadThread($thread);$popups=@([WeaveLegacyTrayNativeV5]::Menus($owner,$thread));$active=[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)
   Must ($popups.Count-le1) 'ambiguous native old popup'
   $row=[ordered]@{ms=$clock.ElapsedMilliseconds;flags=$info.Flags;menuOwnerMatch=($info.MenuOwner-eq$h);threadInfoOk=($info.Size-ne0);popupCount=$popups.Count;nativeMenuCount=0;exactQuitCount=0}
   if($active){
    $valid=[Collections.Generic.List[object]]::new()
    foreach($q in @($h)+$popups){
     $mi=[WeaveLegacyTrayNativeV5]::PopupInfo($q);if($mi.Size-eq0-or$mi.Menu-eq[IntPtr]::Zero){continue}
     $nativeH=$mi.MenuWindow;if($nativeH-eq[IntPtr]::Zero-and$popups.Count-eq1){$nativeH=$popups[0]}
     if(![WeaveLegacyTrayNativeV5]::IsOwnedPopup($nativeH,$owner,$thread)){continue}
     $count=[WeaveLegacyTrayNativeV5]::GetMenuItemCount($mi.Menu);if($count-lt1-or$count-gt20){continue};$row.nativeMenuCount=$count
     for($i=0;$i-lt$count;$i++){
      $text=[Text.StringBuilder]::new(256);$n=[WeaveLegacyTrayNativeV5]::GetMenuString($mi.Menu,[uint32]$i,$text,$text.Capacity,0x400)
      if($n-gt0-and$text.ToString()-cin@('Disconnect and quit','断开并退出')-and[WeaveLegacyTrayNativeV5]::GetMenuItemID($mi.Menu,$i)-eq2){
       $state=[WeaveLegacyTrayNativeV5]::GetMenuState($mi.Menu,[uint32]$i,0x400);if($state-ne[uint32]::MaxValue-and($state-band3)-eq0){
        if(!@($valid|Where-Object {$_.menu-eq$mi.Menu-and$_.pos-eq$i}).Count){$valid.Add([ordered]@{menu=$mi.Menu;popup=$nativeH;pos=$i;label=$text.ToString()})}
       }
      }
     }
    }
    $row.exactQuitCount=$valid.Count;Must ($valid.Count-le1) 'ambiguous actual native quit ID/label'
    if($valid.Count-eq1){$f=$valid[0];$menu=$f.menu;$menuH=$f.popup;$quitPos=$f.pos;$quitLabel=$f.label;$found=$true}
   }
   if($census.Count-lt100){$census.Add($row)}
   if($found){break};Start-Sleep -Milliseconds 80
  }while($clock.ElapsedMilliseconds-lt7000-and!$p.HasExited)
  WriteReceipt (Join-Path $live.root 'legacy-native-menu-census.json') ([ordered]@{scope='actual old exact popup state and documented native menu lookup; V4 UIA RED retained';pid=$owner;birthUTC=$live.birthUTC;thread=$thread;found=$found;rows=$census.ToArray()})
  Must ($found-and[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)-and[WeaveLegacyTrayNativeV5]::IsOwnedPopup($menuH,$owner,$thread)) 'actual old popup native owner and exact quit item unavailable'
  $r=[WeaveLegacyTrayNativeV5+Rect]::new();$ir=[WeaveLegacyTrayNativeV5+Rect]::new()
  Must ([WeaveLegacyTrayNativeV5]::GetWindowRect($menuH,[ref]$r)-and[WeaveLegacyTrayNativeV5]::GetMenuItemRect([IntPtr]::Zero,$menu,[uint32]$quitPos,[ref]$ir)-and$r.Right-$r.Left-ge40-and$r.Bottom-$r.Top-ge40-and$r.Right-$r.Left-le1200-and$r.Bottom-$r.Top-le1200-and$ir.Left-ge$r.Left-2-and$ir.Top-ge$r.Top-2-and$ir.Right-le$r.Right+2-and$ir.Bottom-le$r.Bottom+2-and$ir.Right-gt$ir.Left-and$ir.Bottom-gt$ir.Top) 'actual popup and exact native quit item rectangle'
  $shot=Join-Path $live.root 'actual-legacy-tray-menu.png';$bitmap=[Drawing.Bitmap]::new($r.Right-$r.Left,$r.Bottom-$r.Top);$g=[Drawing.Graphics]::FromImage($bitmap);$g.CopyFromScreen($r.Left,$r.Top,0,0,$bitmap.Size);$bitmap.Save($shot,[Drawing.Imaging.ImageFormat]::Png)
  $pt=[WeaveLegacyTrayNativeV5+Point]::new();$pt.X=[int][Math]::Floor(($ir.Left+$ir.Right)/2);$pt.Y=[int][Math]::Floor(($ir.Top+$ir.Bottom)/2)
  $label=[Text.StringBuilder]::new(256);$n=[WeaveLegacyTrayNativeV5]::GetMenuString($menu,[uint32]$quitPos,$label,$label.Capacity,0x400)
  [uint32]$at=0;$clicked=[WeaveLegacyTrayNativeV5]::WindowFromPoint($pt);$null=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($clicked,[ref]$at)
  Must ($clicked-eq$menuH-and$at-eq$owner-and[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)-and[WeaveLegacyTrayNativeV5]::GetMenuItemID($menu,$quitPos)-eq2-and$n-gt0-and$label.ToString()-ceq$quitLabel) 'exact actual native quit item and owned point still live'
  # Parenthesized native arithmetic fixes the actual V5 receipt failure BEFORE waiting for normal exit.
  $actionRow=[ordered]@{pid=$owner;birthUTC=$live.birthUTC;hwnd=$h.ToInt64();popup=$menuH.ToInt64();thread=$thread;menuClass='#32768';item=$quitLabel;itemId=2;action='actual exact owned native menu click';oldDefaultTray=$true;nativeCallback='actual old TrayIcon WM_RBUTTONUP';captureSHA256=(Hash $shot);captureWidth=$bitmap.Width;captureHeight=$bitmap.Height;bounds=@($ir.Left,$ir.Top,($ir.Right-$ir.Left),($ir.Bottom-$ir.Top));noPreferenceMutation=$true}
  WriteReceipt (Join-Path $live.root 'legacy-tray-admission.json') $actionRow
  # Recheck same active owned native menu after receipt before irreversible actual test click.
  $label.Clear()|Out-Null;$n=[WeaveLegacyTrayNativeV5]::GetMenuString($menu,[uint32]$quitPos,$label,$label.Capacity,0x400);$clicked=[WeaveLegacyTrayNativeV5]::WindowFromPoint($pt);$null=[WeaveLegacyTrayNativeV5]::GetWindowThreadProcessId($clicked,[ref]$at)
  Must ($clicked-eq$menuH-and$at-eq$owner-and[WeaveLegacyTrayNativeV5]::ActiveMenu($thread,$h)-and[WeaveLegacyTrayNativeV5]::GetMenuItemID($menu,$quitPos)-eq2-and$n-gt0-and$label.ToString()-ceq$quitLabel) 'same exact native popup after pre-action receipt'
  Must ([WeaveLegacyTrayNativeV5]::SetCursorPos($pt.X,$pt.Y)) 'disposable owned exact menu point';[WeaveLegacyTrayNativeV5]::mouse_event(2,0,0,0,[UIntPtr]::Zero);[WeaveLegacyTrayNativeV5]::mouse_event(4,0,0,0,[UIntPtr]::Zero)
  WriteReceipt (Join-Path $live.root 'legacy-tray-action.json') $actionRow
 }finally{if($g){$g.Dispose()};if($bitmap){$bitmap.Dispose()};if($dpi-ne[IntPtr]::Zero){$null=[WeaveLegacyTrayNativeV5]::SetThreadDpiAwarenessContext($dpi)}}
 Assert-LiveOldClosed $live
}

try{
 $tests=@(
  [ordered]@{title='Setup - Weave Windows 0.5.12';wizard=$true;info=$true},[ordered]@{title='Setup';wizard=$true;info=$true},[ordered]@{title='Setup - Weave';wizard=$true;info=$true},[ordered]@{title='Weave Setup';wizard=$true;info=$false},[ordered]@{title='Information';wizard=$false;info=$true},[ordered]@{title='Weave Windows 0.5.12';wizard=$false;info=$true},[ordered]@{title='Setup - Weave Windows 0.5.11';wizard=$false;info=$false},[ordered]@{title='Setup - Weave Windows 0.5.120';wizard=$false;info=$false},[ordered]@{title='Setup - Weave Windows 0.5.12 (Other)';wizard=$false;info=$false},[ordered]@{title='Other Setup - Weave Windows 0.5.12';wizard=$false;info=$false},[ordered]@{title='Setup - Weave Windows 0x5y12';wizard=$false;info=$false},[ordered]@{title='';wizard=$false;info=$false})
 $checks=@($tests|ForEach-Object{$w=Test-ExactSetupWizardTitle $_.title;$i=Test-ExactSetupInfoTitle $_.title;Must ($w-eq$_.wizard-and$i-eq$_.info) 'exact observed version-bound installer title matcher control';[ordered]@{title=$_.title;wizard=$w;info=$i}})
 WriteReceipt (Join-Path $out 'setup-title-match-controls.json') ([ordered]@{scope='exact executed same native wizard/info title predicates with prior actual V8 title';controls=$checks})
 $script:actualSetupTempRoots=@(UninstallRoots);WriteReceipt (Join-Path $out 'setup-native-alias-preflight.json') ([ordered]@{actualResolvedAliases=$script:actualSetupTempRoots;verifiedCanonicalIdentity=$true})
 $clock.Restart();$proc=Start-Process -FilePath $gui -WorkingDirectory $oldRelease -PassThru
 do{$proc.Refresh();Must (!$proc.HasExited) 'actual old GUI alive';if((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and$proc.MainWindowHandle-ne0){break};Start-Sleep -Milliseconds 100}while($clock.ElapsedMilliseconds-lt30000)
 Must ((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and$proc.MainWindowHandle-ne0-and$proc.MainModule.FileName-ieq$gui-and!(Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC)) 'actual exact old GUI rendered'
 $oldNative=[WeavePublicSetupExitV2]::Admit([uint32]$proc.Id,$proc.StartTime.ToUniversalTime(),$identity.User.Value)
 Must ((Safe $oldNative.Image)-ieq$gui-and!$oldNative.Retired()) 'same exact actual original .11 GUI before any update action'
 WriteReceipt (Join-Path $out 'old-primary-owner-before.json') ([ordered]@{pid=$proc.Id;birthUTC=$oldNative.BirthUTC.ToString('o');image=(Safe $oldNative.Image);imageSHA256=(Hash $gui);markerSHA256=$markerSHA;closeSHA256=$prefSHA;defaultTray=$true;manualQuitInvoked=$false})
 $admitted=$true;$fit=Fit-OwnedWindow $proc (Join-Path $out 'actual-window-fit.json')
 Add-Type -AssemblyName UIAutomationClient
 $w=[System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle);Must ($w.Current.ProcessId-eq$proc.Id) 'exact old GUI owner'
 $nav=FindOwned $w 'Nav3' $proc.Id;Visible $nav $w $proc.Id;$sel=$nav.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern);$sel.Select();Must $sel.Current.IsSelected 'actual settings visible'
 $manual=FindOwned $w 'ManualWindowsUpdateButton' $proc.Id;Visible $manual $w $proc.Id;$manual.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
 $stage='public-offer';$titles=@(('Update available: '+$ReleasedVersion),('发现新版本 '+$ReleasedVersion));$sw=[Diagnostics.Stopwatch]::StartNew();$offer=$null
 do{$offer=Read-Offer $w $titles $proc.Id;if($null-ne$offer){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt60000)
 Must ($null-ne$offer) 'actual old GUI exact public modal not visible'
 $shot=CaptureOwned $proc (Join-Path $out 'actual-primary-offer.png') $fit (Join-Path $out 'actual-capture-frame.json')
 $fresh=Read-Offer $w $titles $proc.Id;Must ($null-ne$fresh-and($offer.proof|ConvertTo-Json -Depth 8 -Compress)-ceq($fresh.proof|ConvertTo-Json -Depth 8 -Compress)-and[System.Windows.Automation.Automation]::Compare($offer.primary,$fresh.primary)) 'same actual visible primary action and owner'
 $offerProof=[ordered]@{oldPid=$proc.Id;birthUTC=$proc.StartTime.ToUniversalTime().ToString('o');actualOffer=$fresh.proof;capture=$shot;exactPrimary=$fresh.proof.primary.name}
 $stage='actual-primary-download';$clickUTC=[datetime]::UtcNow;$clock.Restart();$fresh.primary.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke();$primaryClicked=$true
 $cache=Join-Path $data 'windows-updates';$stagePath=$null
 do{
  if(Test-Path -LiteralPath $cache){
   $dirs=@(Get-ChildItem -LiteralPath (Child $cache $data) -Directory -ErrorAction Stop);Must ($dirs.Count-le1) 'only one exact updater staged directory'
   if($dirs.Count-eq1){
    Must ($dirs[0].Name-cmatch'^[a-f0-9]{32}$') 'actual unique updater staging directory'
    $stagePath=Child (Join-Path $dirs[0].FullName 'Weave-Setup.exe') $data
    if(!$stageVerified-and(Test-Path -LiteralPath $stagePath -PathType Leaf)){try{if((Get-Item -LiteralPath $stagePath).Length-eq$ExpectedBytes-and(Hash $stagePath)-ceq$ExpectedSHA256){$stageVerified=$true}}catch{}}
    if($stageVerified){
     foreach($c in @(Get-CimInstance Win32_Process -Filter "Name='Weave-Setup.exe'" -ErrorAction SilentlyContinue)){
      if($c.ExecutablePath-and(Safe ([string]$c.ExecutablePath))-ieq$stagePath-and([string]$c.CommandLine)-match'(?i)(?:^|\s)/WEAVEUPDATE(?:\s|$)'){
        $p=$null;$keep=$false;try{$p=Get-Process -Id $c.ProcessId -ErrorAction Stop;if($p.StartTime.ToUniversalTime()-ge$clickUTC){$installer=Add-SetupOwner $p $stagePath ([int]$c.ParentProcessId);$keep=$true;break}}catch{}finally{if($p-and!$keep){$p.Dispose()}}
      }
     }
    }
   }
  }
  if($installer){break};Start-Sleep -Milliseconds 150
 }while($clock.ElapsedMilliseconds-lt180000)
 Must ($stageVerified-and$null-ne$installer) 'actual exact staged public installer launch not observed; no UAC bypass or guessed process'
 $actualInstallerStarted=$true;$installerProof=[ordered]@{pid=$installer.pid;birthUTC=$installer.birthUTC;sha256=$ExpectedSHA256;bytes=$ExpectedBytes;actualStagePath=$stagePath;actualUpdateMode=$true;downloadMS=$clock.ElapsedMilliseconds;parentGuiPid=$proc.Id;observedParentPid=$installer.parent}
 WriteReceipt (Join-Path $out 'actual-primary-stage.json') ([ordered]@{offer=$offerProof;installer=$installerProof;primaryClicked=$true;exactStageSHA=$true;existingHostedAdmin=$true;uacPolicyChanged=$false})
 # .11 supports actual automatic installer shutdown; do not pre-close it or invoke the legacy tray action. The retained old native handle proves normal retirement.
 $stage='actual-owned-installer-wizard';$finishSeen=$false;$wizardAdmissionClock=[Diagnostics.Stopwatch]::StartNew()
 do{
  Discover-SetupChildren
  $state=Current-NewInstall
  if($state){$committed=$true;$afterProof=$state}
  $selected=Observe-ExactSetupWindows $committed
  if($selected){
   $owner=$selected.owner;$win=$selected.window
   if($win.Current.ProcessId-eq$owner.pid-and!$win.Current.IsOffscreen){
    $class=$selected.class;$title=$selected.title
    if($class-ceq'TWizardForm'-and(Test-ExactSetupWizardTitle $title)){
     if($committed){if(Invoke-OwnedWizardButton $win $owner @('Finish')){$finishSeen=$true;Start-Sleep -Milliseconds 500;continue}}
     else{if(Invoke-OwnedWizardButton $win $owner @('Install','Next','Next >')){Start-Sleep -Milliseconds 500;continue}}
    }elseif($committed-and$class-ceq'#32770'-and(Test-ExactSetupInfoTitle $title)){
     if(Observe-ActualCompletionMessage $selected $owner){$null=Invoke-OwnedWizardButton $win $owner @('OK')}
    }
   }
  }
  $remaining=@($held|Where-Object{!$_.native.Retired()})
  if($actions.Count-eq0-and($wizardAdmissionClock.ElapsedMilliseconds-gt90000-or$remaining.Count-eq0)){break}
  if($committed-and$remaining.Count-eq0){break}
  Start-Sleep -Milliseconds 250
 }while($clock.ElapsedMilliseconds-lt420000)
 $stage='actual-install-readback'
 Must ($committed-and$afterProof.oldPayloadPresent-and@($actions|Where-Object{$_.name-ceq'Install'}).Count-eq1-and$finishSeen-and@($held|Where-Object{!$_.native.Retired()}).Count-eq0) 'actual exact interactive upgrade did not commit and close owned wizard'
 $terminalOwners=@($held|ForEach-Object{[ordered]@{pid=$_.pid;birthUTC=$_.birthUTC;image=$_.image;nativeImage=$_.nativeImage;parent=$_.parent;retired=$_.native.Retired();nativeExitCode=$_.native.ExitCode()}})
 WriteReceipt (Join-Path $out 'setup-native-owner-terminal.json') ([ordered]@{scope='actual retained read-only QUERY_LIMITED_INFORMATION + SYNCHRONIZE normal exit; no force';primaryPID=$installer.pid;actualOwners=$terminalOwners;ownedRetired=$true;noForce=$true})
 $normalSetupExit=$installer.native.Retired()-and$installer.native.ExitCode()-eq0
 $oldWait=[Diagnostics.Stopwatch]::StartNew();while(!$oldNative.Retired()-and$oldWait.ElapsedMilliseconds-lt15000){Start-Sleep -Milliseconds 100}
 $normalOld=$oldNative.Retired()-and$oldNative.ExitCode()-eq0
 WriteReceipt (Join-Path $out 'old-primary-owner-after.json') ([ordered]@{pid=$oldNative.Pid;birthUTC=$oldNative.BirthUTC.ToString('o');retired=$oldNative.Retired();exitCode=if($oldNative.Retired()){$oldNative.ExitCode()}else{$null};sameImageSHA256=(Hash $gui);markerUnchanged=((Hash $marker)-ceq$markerSHA);trayPreferenceUnchanged=((Hash $pref)-ceq$prefSHA);manualQuitInvoked=$false})
 Must ($normalSetupExit-and$normalOld-and(Hash $marker)-ceq$markerSHA-and(Hash $pref)-ceq$prefSHA) 'actual old GUI and setup normal exit, exact profile markers'
 $oldExited=$true;$closed=$true;$stage='complete'
} catch { $errorType=$_.Exception.GetType().Name; throw }
finally{
 # Preserve actual owner/window census even on RED; distinguish no wizard, no child, and failed foreground.
 $endOwners=@($held|ForEach-Object{[ordered]@{pid=$_.pid;birthUTC=$_.birthUTC;image=$_.image;nativeImage=$_.nativeImage;parent=$_.parent;retired=$_.native.Retired();nativeExitCode=if($_.native.Retired()){$_.native.ExitCode()}else{$null}}})
 WriteReceipt (Join-Path $out 'setup-window-owner-census.json') ([ordered]@{scope='bounded actual query-limited direct children, exact owned visible top-level windows and normal foreground attempts only';actualPrimaryPID=if($installer){$installer.pid}else{$null};children=$script:childCensus.ToArray();windowChanges=$script:windowCensus.ToArray();focusAttempts=$script:focusCensus.ToArray();endOwners=$endOwners;noForce=$true})
 WriteReceipt (Join-Path $out 'setup-native-completion-modal-census.json') ([ordered]@{scope='actual external completion notice observed in same exact owned foreground modal; no guessed button or altered production text';rows=$script:modalCensus.ToArray()})
 WriteReceipt (Join-Path $out 'setup-native-button-census.json') ([ordered]@{scope='actual same-owner visible native child fallback; no cross-process input';rows=$script:nativeButtonCensus.ToArray()})
 if($oldNative){$oldNative.Dispose()}
 foreach($r in $held){$r.native.Dispose();$r.process.Dispose()}
 if($proc){if(!$proc.HasExited-and!$actualInstallerStarted){$null=$proc.CloseMainWindow()};$proc.Dispose()}
 foreach($n in $envNames){[Environment]::SetEnvironmentVariable($n,$saved[$n])}
 WriteReceipt (Join-Path $out 'interactive-terminal.json') ([ordered]@{scope='actual old GUI public primary download and owned installer wizard on existing elevated disposable runner; no UAC bypass or ordinary-user relaunch claim';stage=$stage;allPassed=$closed;admitted=$admitted;primaryClicked=$primaryClicked;stageVerified=$stageVerified;actualInstallerStarted=$actualInstallerStarted;actualOffer=$offerProof;actualInstaller=$installerProof;actualCommit=$afterProof;actualOwnerActions=$actions.ToArray();actualNewInstalled=$committed;actualOldNormalExit=$oldExited;actualLegacyExplicitTrayExit=$legacyExit;actualInstallerNormalExit=$normalSetupExit;markerAndTrayPreferenceUnchanged=((Hash $marker)-ceq$markerSHA-and(Hash $pref)-ceq$prefSHA);uacPolicyChanged=$false;actualOrdinaryUacConsentTested=$false;errorType=$errorType})
}
Must $closed 'actual public interactive installation HOLD'
