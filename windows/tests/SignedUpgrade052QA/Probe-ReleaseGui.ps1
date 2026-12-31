# Isolated ordinary-user real installed GUI probe. No fake update input; actual UIA toggles the old app preference once.
param([Parameter(Mandatory)][ValidateSet('seed-old','reopened-old','opened-new')][string]$Mode,[Parameter(Mandatory)][string]$GuiPath,[Parameter(Mandatory)][string]$OutputDirectory,[Parameter(Mandatory)][string]$ExpectedSid,[string]$ExpectedSentinelHash)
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
$identity=[Security.Principal.WindowsIdentity]::GetCurrent();$principal=[Security.Principal.WindowsPrincipal]::new($identity);Must ($identity.User.Value-ceq $ExpectedSid-and !$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'designated ordinary test user only'
# Parent passes exact task-owned result directory beneath its checked private CI root; this process cannot write elsewhere.
$out=Safe $OutputDirectory;Must (Test-Path -LiteralPath $out -PathType Container) 'owned result directory missing';$gui=Child $GuiPath (Join-Path $env:ProgramFiles 'Weave\versions');Must ([IO.Path]::GetFileName($gui)-ceq 'Weave.Windows.exe'-and (Test-Path -LiteralPath $gui -PathType Leaf)) 'exact installed GUI executable';$want=if($Mode-ceq 'opened-new'){'0.5.11'}else{'0.5.10'};$info=[Diagnostics.FileVersionInfo]::GetVersionInfo($gui);Must ($info.FileVersion.TrimEnd([char]0x20)-ceq ($want+'.0')-and $info.ProductVersion.TrimEnd([char]0x20)-cmatch ('^'+[regex]::Escape($want)+'(?:\+[0-9a-f]{7,40})?$')) 'installed exact target version'
$local=Safe ([Environment]::GetFolderPath('LocalApplicationData'));$data=Child (Join-Path $local 'Weave') $local;$sentinel=Join-Path $data 'installer-acceptance.txt';$pref=Join-Path $data 'windows-update-preference';$close=Join-Path $data 'close-behavior.txt'
if($Mode-ceq 'seed-old'){
 Must (!(Test-Path -LiteralPath $data)) 'fresh isolated ordinary data profile required';New-Item -ItemType Directory -Path $data|Out-Null
 [IO.File]::WriteAllText($sentinel,[Guid]::NewGuid().ToString('N'),[Text.UTF8Encoding]::new($false));[IO.File]::WriteAllText($close,'exit',[Text.UTF8Encoding]::new($false));$ExpectedSentinelHash=Hash $sentinel
}else{Must ($ExpectedSentinelHash-cmatch '^[a-f0-9]{64}$'-and (Hash $sentinel)-ceq $ExpectedSentinelHash-and (Hash $pref)-ceq '5feceb66ffc86f38d952786c6d696c79c2dbc239dd4e91b46729d73a27fb57e9'-and [IO.File]::ReadAllText($close)-ceq 'exit') 'exact restored ordinary profile data before actual reopening'}
$env:WEAVE_DATA_ROOT=$null;$env:WEAVE_UI_SELF_TEST=$null;$env:WEAVE_UI_CAPTURE=Join-Path $out ($Mode+'.png');$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $out ($Mode+'-startup-error.txt');Must (!(Test-Path $env:WEAVE_UI_CAPTURE)-and !(Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and !(Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC)) 'fresh actual startup receipts'
$process=$null;$ready=$false;$closed=$false;$toggleBefore='';$toggleAfter='';$version='';$errorHResult=0
try{
 $process=Start-Process -FilePath $gui -WorkingDirectory (Split-Path $gui -Parent) -PassThru
 $sw=[Diagnostics.Stopwatch]::StartNew();do{$process.Refresh();Must (!$process.HasExited) 'installed ordinary GUI exited';if((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and $process.MainWindowHandle-ne 0){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 30000)
 Must ((Test-Path ($env:WEAVE_UI_CAPTURE+'.ready'))-and $process.MainWindowHandle-ne 0-and !(Test-Path $env:WEAVE_STARTUP_DIAGNOSTIC)-and $process.MainModule.FileName-ieq $gui-and (Test-Path (Join-Path $data 'desktop-instance.lock'))) 'real installed ordinary GUI startup/profile proof';$ready=$true
 Add-Type -AssemblyName UIAutomationClient;$w=[System.Windows.Automation.AutomationElement]::FromHandle($process.MainWindowHandle);Must ($w.Current.ProcessId-eq $process.Id) 'exact installed window owner'
 $nav=FindOwned $w 'Nav3' $process.Id;Visible $nav $w $process.Id;$sel=$nav.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern);$sel.Select();Must $sel.Current.IsSelected 'actual settings page selection'
 $p=FindOwned $w 'AutomaticWindowsUpdates' $process.Id;Visible $p $w $process.Id;$toggle=$p.GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern);$toggleBefore=[string]$toggle.Current.ToggleState
 if($Mode-ceq 'seed-old'){Must ($toggleBefore-ceq 'On'-and !(Test-Path -LiteralPath $pref)) 'actual old default update enabled';$toggle.Toggle();$sw.Restart();do{$toggleAfter=[string]$toggle.Current.ToggleState;if($toggleAfter-ceq 'Off'-and (Test-Path -LiteralPath $pref)){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 5000)}else{$toggleAfter=$toggleBefore}
 Must ($toggleAfter-ceq 'Off'-and (Hash $pref)-ceq '5feceb66ffc86f38d952786c6d696c79c2dbc239dd4e91b46729d73a27fb57e9'-and [IO.File]::ReadAllBytes($pref).Length-eq 1-and (Hash $sentinel)-ceq $ExpectedSentinelHash) 'actual ordinary setting persisted in old/new real GUI'
 Must ($process.CloseMainWindow()-and $process.WaitForExit(10000)-and $process.ExitCode-eq 0) 'installed GUI normal close/exit preference';$closed=$true;$version=$want
}catch{$errorHResult=[int]$_.Exception.HResult;throw}finally{
 if($process){if(!$process.HasExited){$process.Kill($true);$null=$process.WaitForExit(10000)};$pidSeen=$process.Id;$process.Dispose()}else{$pidSeen=0}
 $capture=$env:WEAVE_UI_CAPTURE;$captureHash=if(Test-Path -LiteralPath $capture){Hash $capture}else{$null};$prefHash=if(Test-Path -LiteralPath $pref){Hash $pref}else{$null};$sentinelHash=if(Test-Path -LiteralPath $sentinel){Hash $sentinel}else{$null}
 WriteReceipt (Join-Path $out ($Mode+'.json')) ([ordered]@{scope='actual installed ordinary GUI; no prepublication live OTA claim';mode=$Mode;version=$version;ownedPid=$pidSeen;ordinarySidMatches=$true;ordinaryNonAdmin=$true;actualReady=$ready;normalExit=$closed;toggleBefore=$toggleBefore;toggleAfter=$toggleAfter;sentinelHash=$sentinelHash;preferenceHash=$prefHash;captureSHA256=$captureHash;errorHResult=$errorHResult})
}
