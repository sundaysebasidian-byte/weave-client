param([Parameter(Mandatory)][string]$Parent,[Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Gate([bool]$x,[string]$w){if(!$x){throw $w}}
function SHA($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
Gate ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_REPOSITORY-ceq'sundaysebasidian-byte/weave-client'-and$Parent-ceq'81e8d434278b960d7fe6e63e7125dec0b7148444') 'exact disposable hosted test only'
$out=[IO.Path]::GetFullPath($OutputDirectory);Gate ($out.StartsWith([IO.Path]::GetFullPath($env:GITHUB_WORKSPACE)+'\',[StringComparison]::OrdinalIgnoreCase)-and!(Test-Path -LiteralPath $out)) 'fresh evidence root';New-Item -ItemType Directory -Path $out|Out-Null
$tmp=Join-Path $env:RUNNER_TEMP 'weave-owner-close-qa-source';Gate (!(Test-Path -LiteralPath $tmp)) 'fresh throwaway build only'
$zip=Join-Path $env:RUNNER_TEMP 'weave-owner-close-qa-exact.zip';Gate (!(Test-Path -LiteralPath $zip)) 'fresh exact source archive'
& git -C $env:GITHUB_WORKSPACE archive --format=zip "--output=$zip" $Parent;Gate ($LASTEXITCODE-eq0) 'exact git parent source archive';Expand-Archive -LiteralPath $zip -DestinationPath $tmp
$project=Join-Path $tmp 'windows/src/Weave.Windows/Weave.Windows.csproj';$test=Join-Path $tmp 'windows/src/Weave.Windows/MainWindow.InteractionTests.cs';$prior=SHA $test;Gate ($prior-ceq'3422ffbc42b7038f396fdb92ba83445e9807ad2d7ff2f7d5f39e9206877d91f0') 'exact original isolated product test source'
$orig=[IO.File]::ReadAllText($test);$needle='        if (Environment.GetEnvironmentVariable("WEAVE_UI_SELF_TEST") != "1") return;'
Gate ($orig.IndexOf($needle)-ge0-and$orig.IndexOf($needle)-eq$orig.LastIndexOf($needle)) 'sole exact test-only hook anchor'
# Input is exact source text. Insertion reverses exactly to old text.
$insert="`n"+'        if (Environment.GetEnvironmentVariable("WEAVE_OWNER_CLOSE_QA") == "1") { PrepareActualOwnerCloseQa(capture); return; }'
$next=$orig.Replace($needle,$needle+$insert)
Gate ($next.Replace($insert,'')-ceq$orig) 'only QA hook exact reversal'
[IO.File]::WriteAllText($test,$next,[Text.UTF8Encoding]::new($false))
$qa=Join-Path (Split-Path $test -Parent) 'OwnerCloseQa.cs';[IO.File]::Copy((Join-Path $PSScriptRoot 'OwnerCloseQa.cs'),$qa,$false)
$portable=Join-Path $env:GITHUB_WORKSPACE 'windows/artifacts/x64'
foreach($name in @('GeoIP.dat','GeoSite.dat')){
 $src=Join-Path $portable ('geodata/'+$name);$dst=Join-Path $tmp ('app/src/main/assets/geodata/'+$name);Gate (Test-Path -LiteralPath $src -PathType Leaf) 'exact already verified ordinary geodata';[IO.Directory]::CreateDirectory((Split-Path $dst -Parent))|Out-Null;[IO.File]::Copy($src,$dst,$true);Gate ((SHA $dst)-ceq(SHA $src)) 'same exact real geodata'
}
$runtime=Join-Path (Split-Path $project -Parent) 'runtime';[IO.Directory]::CreateDirectory($runtime)|Out-Null;[IO.File]::Copy((Join-Path $portable 'runtime/mihomo.exe'),(Join-Path $runtime 'mihomo.exe'),$true);Gate ((SHA (Join-Path $runtime 'mihomo.exe'))-ceq'cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6') 'exact prior ordinary core payload'
$pub=Join-Path $tmp 'owner-close-output'
& dotnet msbuild $project /restore /t:Publish /p:Configuration=Release /p:Platform=x64 /p:RuntimeIdentifier=win-x64 /p:SelfContained=true "/p:PublishDir=$pub\" *>&1|Tee-Object -FilePath (Join-Path $out 'actual-qa-compile.log')
Gate ($LASTEXITCODE-eq0) 'QA-only exact product clone compile';$gui=Join-Path $pub 'Weave.Windows.exe';Gate (Test-Path -LiteralPath $gui -PathType Leaf) 'actual QA-only executable'
$prefRoot=Join-Path $tmp 'isolated-owner-close-profile';New-Item -ItemType Directory -Path $prefRoot|Out-Null
$pref=Join-Path $prefRoot 'close-behavior.txt';$marker=Join-Path $prefRoot 'acceptance.txt';[IO.File]::WriteAllText($pref,'tray',[Text.UTF8Encoding]::new($false));[IO.File]::WriteAllText($marker,'isolated close control',[Text.UTF8Encoding]::new($false));$prefSHA=SHA $pref;$markerSHA=SHA $marker
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class WeaveCloseQaNative {
 [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
 [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
}
'@
$envNames=@('WEAVE_DATA_ROOT','WEAVE_UI_CAPTURE','WEAVE_STARTUP_DIAGNOSTIC','WEAVE_PREVIEW_LANGUAGE','WEAVE_PREVIEW_PAGE','WEAVE_UI_SELF_TEST','WEAVE_OWNER_CLOSE_QA','WEAVE_APPEARANCE_UPDATE_SELF_TEST');$oldEnv=@{};foreach($n in $envNames){$oldEnv[$n]=[Environment]::GetEnvironmentVariable($n)}
$capture=Join-Path $out 'actual-close.png';$p=$null;$child=$null;$arm=$null;$exit=$null;$stage='startup';$pass=$false;$facts=[ordered]@{parent=$Parent;sourceOriginal=$prior;sourceTestOnly=SHA $test;newTestOnly=SHA $qa;binarySHA256=SHA $gui;shippingChanged=$false;actualIdleClose=$false;actualActiveClose=$false}
try{
 $env:WEAVE_DATA_ROOT=$prefRoot;$env:WEAVE_UI_CAPTURE=$capture;$env:WEAVE_STARTUP_DIAGNOSTIC=Join-Path $out 'actual-start-error.txt';$env:WEAVE_PREVIEW_LANGUAGE='en';$env:WEAVE_PREVIEW_PAGE='0';$env:WEAVE_UI_SELF_TEST='1';$env:WEAVE_OWNER_CLOSE_QA='1';$env:WEAVE_APPEARANCE_UPDATE_SELF_TEST=$null
 $p=Start-Process -FilePath $gui -WorkingDirectory $pub -PassThru;$clock=[Diagnostics.Stopwatch]::StartNew()
 do{$p.Refresh();if($p.HasExited){throw 'actual QA GUI early exit'};if((Test-Path ($capture+'.ready'))-and(Test-Path ($capture+'.owner-idle.json'))-and$p.MainWindowHandle-ne0){break};Start-Sleep -Milliseconds 100}while($clock.ElapsedMilliseconds-lt30000)
 $idle=Get-Content -LiteralPath ($capture+'.owner-idle.json') -Raw|ConvertFrom-Json;$h=$p.MainWindowHandle;[uint32]$observed=0;$null=[WeaveCloseQaNative]::GetWindowThreadProcessId($h,[ref]$observed)
 Gate ((Test-Path ($capture+'.ready'))-and$p.MainModule.FileName-ieq$gui-and$idle.pid-eq$p.Id-and$idle.closeToTray-and$idle.trayAvailable-and!$idle.activeOwner-and!$idle.requiresExit-and$observed-eq$p.Id-and[WeaveCloseQaNative]::IsWindowVisible($h)) 'actual exact idle default-tray app'
 $facts.pid=$p.Id;$facts.birthUTC=$p.StartTime.ToUniversalTime().ToString('o');$facts.hwnd=$h.ToInt64()
 $arm=[Threading.EventWaitHandle]::OpenExisting($idle.armName);$stage='ordinary-idle-close';Gate $p.CloseMainWindow() 'actual native WM_CLOSE idle'
 $clock.Restart();do{if($p.HasExited){throw 'ordinary idle default tray unexpectedly exited'};if(![WeaveCloseQaNative]::IsWindowVisible($h)){break};Start-Sleep -Milliseconds 50}while($clock.ElapsedMilliseconds-lt5000)
 Gate (!$p.HasExited-and![WeaveCloseQaNative]::IsWindowVisible($h)-and(SHA $pref)-ceq$prefSHA) 'actual ordinary close hides, preference unchanged';$facts.actualIdleClose=$true
 $stage='arm-exact-owner';$null=$arm.Set();$clock.Restart();do{if($p.HasExited){throw 'actual candidate quit before active control'};if((Test-Path ($capture+'.owner-active.json'))-and[WeaveCloseQaNative]::IsWindowVisible($h)){break};Start-Sleep -Milliseconds 100}while($clock.ElapsedMilliseconds-lt15000)
 $active=Get-Content -LiteralPath ($capture+'.owner-active.json') -Raw|ConvertFrom-Json -DateKind String;Gate ($active.pid-eq$p.Id-and$active.closeToTray-and$active.trayAvailable-and$active.activeOwner-and$active.requiresExit-and$active.hiddenAfterIdle-and[WeaveCloseQaNative]::IsWindowVisible($h)) 'actual active owner/default tray'
 $child=Get-Process -Id $active.childPid -ErrorAction Stop;Gate (!$child.HasExited-and$child.StartTime.ToUniversalTime().ToString('o')-ceq$active.childBirthUtc-and$child.MainModule.FileName-ieq(Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell/v1.0/powershell.exe').Replace('/','\')) 'exact actual local candidate-owned child'
 $facts.childPid=$child.Id;$facts.childBirthUTC=$active.childBirthUtc;$exit=[Threading.EventWaitHandle]::OpenExisting($active.exitName);$stage='active-close';$p.Refresh();Gate ($p.MainWindowHandle-eq$h-and$p.CloseMainWindow()) 'second actual WM_CLOSE with exact retained owner'
 Gate ($p.WaitForExit(20000)-and$p.ExitCode-eq0-and!$child.HasExited-and(SHA $pref)-ceq$prefSHA-and(SHA $marker)-ceq$markerSHA) 'actual live updater owner allows normal exit, profile unchanged and child not killed'
 $facts.actualActiveClose=$true;$facts.normalAppExit=$true;$facts.ownedChildAliveAfterAppExit=$true;$facts.markerAndTrayUnchanged=$true
 $null=$exit.Set();Gate ($child.WaitForExit(15000)-and$child.ExitCode-eq0) 'owned child separately signaled normal exit';$facts.ownedChildNormalExit=$true;$pass=$true;$stage='complete'
}finally{
 if($exit){$null=$exit.Set();$exit.Dispose()};if($arm){$arm.Dispose()};if($p){$p.Dispose()};if($child){$child.Dispose()};foreach($n in $envNames){[Environment]::SetEnvironmentVariable($n,$oldEnv[$n])}
 $facts.stage=$stage;$facts.passed=$pass;$facts.forcedTermination=$false;$facts.scope='QA-only clone exact product logic with genuine local child and two actual native WM_CLOSE requests, no real installer execution'
 $facts|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $out 'actual-owner-close-terminal.json') -Encoding utf8NoBOM
}
Gate $pass 'actual owner close QA HOLD'
