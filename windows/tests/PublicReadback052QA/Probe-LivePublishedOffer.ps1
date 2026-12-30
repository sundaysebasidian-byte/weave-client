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
function WriteReceipt($p,$v){Must (!(Test-Path -LiteralPath $p)) 'fresh proof required';$data=[Text.UTF8Encoding]::new($false).GetBytes(($v|ConvertTo-Json -Depth 6 -Compress));$f=[IO.File]::Open($p+'.pending',[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($data);$f.Flush($true)}finally{$f.Dispose()};[IO.File]::Move($p+'.pending',$p,$false)}
function FindName($w,[string[]]$names,[int]$ownedPid,[bool]$button){
 $all=@();foreach($name in $names){$cond=[System.Windows.Automation.PropertyCondition]::new([System.Windows.Automation.AutomationElement]::NameProperty,$name);$nodes=$w.FindAll([System.Windows.Automation.TreeScope]::Descendants,$cond);foreach($q in $nodes){Must ($q.Current.ProcessId-eq $ownedPid) 'foreign offer peer';if(!$button-or $q.Current.ControlType-eq [System.Windows.Automation.ControlType]::Button){$all+=@($q)}}};return $all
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
}
'@
function CaptureOwned($proc,$path){
 Add-Type -AssemblyName System.Drawing.Common;Add-Type -AssemblyName System.Windows.Forms;$prev=[WeaveOfferNative]::SetThreadDpiAwarenessContext([IntPtr](-4));Must ($prev-ne [IntPtr]::Zero) 'exact physical screen coordinate context'
 try{$h=$proc.MainWindowHandle;$fg=[WeaveOfferNative]::GetForegroundWindow();[uint32]$p=0;$null=[WeaveOfferNative]::GetWindowThreadProcessId($h,[ref]$p);Must ($h-ne [IntPtr]::Zero-and $fg-eq $h-and $p-eq $proc.Id) 'actual owned foreground offer window';$r=[WeaveOfferNative+Rect]::new();Must ([WeaveOfferNative]::GetWindowRect($h,[ref]$r)) 'actual physical frame';$scr=[System.Windows.Forms.Screen]::FromHandle($h).Bounds;$width=$r.Right-$r.Left;$height=$r.Bottom-$r.Top;Must ($width-ge 300-and $height-ge 200-and $width-le 8192-and $height-le 8192-and $r.Left-ge $scr.Left-and $r.Top-ge $scr.Top-and $r.Right-le $scr.Right-and $r.Bottom-le $scr.Bottom) 'actual contained owned frame'
  $bmp=[System.Drawing.Bitmap]::new($width,$height);$g=[System.Drawing.Graphics]::FromImage($bmp);try{$g.CopyFromScreen($r.Left,$r.Top,0,0,[System.Drawing.Size]::new($width,$height));Must ([WeaveOfferNative]::GetForegroundWindow()-eq $h) 'owned foreground changed during one screenshot';$bmp.Save($path,[System.Drawing.Imaging.ImageFormat]::Png)}finally{$g.Dispose();$bmp.Dispose()};return [ordered]@{sha256=Hash $path;width=$width;height=$height;physicalOwnedForeground=$true}
 }finally{$null=[WeaveOfferNative]::SetThreadDpiAwarenessContext($prev)}
}
$i=[Security.Principal.WindowsIdentity]::GetCurrent();$principal=[Security.Principal.WindowsPrincipal]::new($i);Must ($i.User.Value-ceq $ExpectedSid-and !$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'exact ordinary disposable postpublication user required';$v=[version]$ReleasedVersion;Must ($v.Build-ge 0-and $v.Revision-eq -1-and $v.ToString()-ceq $ReleasedVersion-and $v-gt [version]'0.5.1') 'exact newer released version';$gui=Child $GuiPath (Join-Path $env:ProgramFiles 'Weave\versions');$out=Safe $OutputDirectory;Must ([Diagnostics.FileVersionInfo]::GetVersionInfo($gui).FileVersion.TrimEnd([char]0x20)-ceq '0.5.1.0') 'actual old installed GUI only'
# Fresh ordinary profile for manual smoke. Disable only this synthetic profile's background update checks (manual checks remain supported). No production/user settings.
$local=Safe ([Environment]::GetFolderPath('LocalApplicationData'));$data=Child (Join-Path $local 'Weave') $local;Must (!(Test-Path -LiteralPath $data)) 'fresh isolated ordinary data path';New-Item -ItemType Directory $data|Out-Null;[IO.File]::WriteAllText((Join-Path $data 'close-behavior.txt'),'exit',[Text.UTF8Encoding]::new($false));[IO.File]::WriteAllBytes((Join-Path $data 'windows-update-preference'),[byte[]](48));$env:WEAVE_DATA_ROOT=$null;$env:WEAVE_UI_SELF_TEST=$null;$env:WEAVE_UI_CAPTURE=Join-Path $out 'old-live-start.png';$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $out 'old-live-start-error.txt'
$proc=$null;$ok=$false;$closed=$false;$shot=$null;$actualTitle=$null;$err=0
try{
 $proc=Start-Process -FilePath $gui -WorkingDirectory (Split-Path $gui -Parent) -PassThru;$sw=[Diagnostics.Stopwatch]::StartNew();do{$proc.Refresh();Must (!$proc.HasExited) 'actual old GUI exited';if((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and $proc.MainWindowHandle-ne 0){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 30000);Must ((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and $proc.MainWindowHandle-ne 0-and !(Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC)-and $proc.MainModule.FileName-ieq $gui) 'actual installed old GUI startup'
 Add-Type -AssemblyName UIAutomationClient;$w=[System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle);Must ($w.Current.ProcessId-eq $proc.Id) 'old GUI exact owner';$nav=FindOwned $w 'Nav3' $proc.Id;Visible $nav $w $proc.Id;$selection=$nav.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern);$selection.Select();Must $selection.Current.IsSelected 'actual old settings';$manual=FindOwned $w 'ManualWindowsUpdateButton' $proc.Id;Visible $manual $w $proc.Id;$manual.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
 $titles=@(('Update available: '+$ReleasedVersion),('发现新版本 '+$ReleasedVersion));$sw.Restart();$title=$null;$primary=$null;$later=$null
 do{$t=@(FindName $w $titles $proc.Id $false);$p=@(FindName $w @('Download and install','下载并安装') $proc.Id $true);$l=@(FindName $w @('Later','稍后') $proc.Id $true);Must ($t.Count-le 1-and $p.Count-le 1-and $l.Count-le 1) 'ambiguous owned offer controls';if($t.Count-eq 1-and $p.Count-eq 1-and $l.Count-eq 1){$title=$t[0];$primary=$p[0];$later=$l[0];break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 60000)
 Must ($title-and $primary-and $later-and !$title.Current.IsOffscreen-and !$primary.Current.IsOffscreen-and !$later.Current.IsOffscreen-and $primary.Current.IsEnabled-and $later.Current.IsEnabled) 'actual old GUI exact new release offer not visible';$actualTitle=$title.Current.Name;$capture=Join-Path $out 'actual-old-live-offer.png';Must (!(Test-Path -LiteralPath $capture)) 'one fresh exact offer capture';$shot=CaptureOwned $proc $capture
 # Only dismiss the actual Later action. No click on download/elevation, no fabricated event.
 $later.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke();$sw.Restart();do{if(@(FindName $w $titles $proc.Id $false).Count-eq 0){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 5000);Must (@(FindName $w $titles $proc.Id $false).Count-eq 0) 'actual old dialog did not close';$ok=$true
 Must ($proc.CloseMainWindow()-and $proc.WaitForExit(10000)-and $proc.ExitCode-eq 0) 'actual old GUI normal close';$closed=$true
}catch{$err=[int]$_.Exception.HResult;throw}finally{if($proc){if(!$proc.HasExited){$proc.Kill($true);$null=$proc.WaitForExit(10000)};$proc.Dispose()};WriteReceipt (Join-Path $out 'old-live-offer.json') ([ordered]@{scope='actual old manual public update offer, later only; no installer invocation, approval bypass or GUI install claim';actualOldVersion='0.5.1';releasedVersion=$ReleasedVersion;actualOfferedTitle=$actualTitle;actualOffer=$ok;actualNormalExit=$closed;ordinaryNonAdmin=$true;ownerMatched=$true;actualCapture=$shot;installerInvoked=$false;errorHResult=$err})}
