# QA-only hosted native affected Core acceptance. Never execute in ordinary product or on a personal device.
param([Parameter(Mandatory)][string]$OrdinaryAppPath)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -cne 'true' -or $env:RUNNER_OS -cne 'Windows' -or $env:GITHUB_RUN_ATTEMPT -cne '1' -or $env:GITHUB_EVENT_NAME -cne 'push' -or
 $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-278-route-health-rate-1227-v1' -or $env:GITHUB_WORKFLOW -cne 'Windows preview'){throw 'Exact isolated first native Core QA push required'}
function Require([bool]$ok,[string]$message){if(-not $ok){throw $message}}
function Canonical([string]$path){
 Require ([IO.Path]::IsPathFullyQualified($path)) 'absolute task path required'
 $v=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($path))
 for($p=$v;$p;){
  if(Test-Path -LiteralPath $p){$i=Get-Item -LiteralPath $p -Force;Require (($i.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) 'task path reparse'}
  $next=[IO.Path]::GetDirectoryName($p);if(-not $next -or $next -ceq $p){break};$p=$next
 };return $v
}
function Child([string]$path,[string]$parent){
 $v=Canonical $path;$b=Canonical $parent;Require ($v.StartsWith($b+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'task path outside owned root';return $v
}
function SHA([string]$p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function Git([string[]]$argsList){$r=& git -C $root @argsList;Require ($LASTEXITCODE -eq 0) 'exact checkout identity unavailable';return ($r -join "`n").Trim()}
$root=Canonical (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\..')).Path
$runner=Canonical (Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
Require ((Canonical $env:GITHUB_WORKSPACE) -ceq $root) 'actual hosted workspace differs'
$eventPath=Child $env:GITHUB_EVENT_PATH $runner;$eventFile=Get-Item -LiteralPath $eventPath -Force
Require (-not $eventFile.PSIsContainer -and $eventFile.Length -gt 0 -and $eventFile.Length -le 2MB) 'bounded actual push event file required'
$eventBytes=[IO.File]::ReadAllBytes($eventPath);Require ($eventBytes.LongLength -eq $eventFile.Length) 'actual push event changed'
$e=[Text.UTF8Encoding]::new($false,$true).GetString($eventBytes)|ConvertFrom-Json -ErrorAction Stop
$parent='c7534e7f6c00416b01c1dfa5c2ad1539248e63ef';$tree='2f37fc63c99f9b449b0b479e68fc51a6bb35c347';$head=Git @('rev-parse','HEAD')
Require ($e.repository.full_name -ceq 'sundaysebasidian-byte/weave-client' -and $e.ref -ceq $env:GITHUB_REF -and $e.before -ceq $parent -and $e.after -ceq $head -and $env:GITHUB_SHA -ceq $head -and $head -cmatch '^[0-9a-f]{40}$' -and
 $e.created -is [bool] -and -not $e.created -and $e.deleted -is [bool] -and -not $e.deleted -and $e.forced -is [bool] -and -not $e.forced) 'actual exact nonforced push required'
$parents=@((Git @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -clike 'parent *'}|ForEach-Object {$_.Substring(7)})
Require ($parents.Count -eq 1 -and $parents[0] -ceq $parent -and (Git @('rev-parse',($parent+'^{tree}'))) -ceq $tree -and
 (Git @('rev-parse','HEAD:windows/src')) -ceq 'dff214a30238a84b09cf9e9685ebd15dde4e06f3') 'exact affected product parent/source'
# Match actual QA source bytes to exact checkout Git objects.
foreach($fileName in @('Invoke-NativeBatch278Core.ps1','verify-affected-native-core.py','NativeAutoHealthQaTests.cs','DualStackTunLocalRouteTests.cs','source-pins.json')){
 $relative='windows/tests/NativeBatch273QA/'+$fileName
 $expectedBlob=Git @('rev-parse',('HEAD:'+$relative))
 $actualBlob=Git @('hash-object','--no-filters',(Canonical (Join-Path $PSScriptRoot $fileName)))
 Require ($expectedBlob -cmatch '^[0-9a-f]{40}$' -and $expectedBlob -ceq $actualBlob) 'actual affected Core QA source file drift'
}
function RequireTrackedProductUnchanged{
 & git -C $root diff --quiet HEAD -- windows/src windows/tests/Weave.ServiceProbe tests/fixtures/network global.json
 Require ($LASTEXITCODE -eq 0) 'tracked ordinary product source changed'
}
RequireTrackedProductUnchanged
$ordinary=Canonical (Join-Path $root 'windows/artifacts/x64')
Require (-not[IO.Path]::IsPathFullyQualified($OrdinaryAppPath)) 'expected repository-relative ordinary app argument'
Require ((Canonical (Join-Path $root $OrdinaryAppPath)) -ceq (Join-Path $ordinary 'Weave.Windows.exe')) 'ordinary app identity'
$core=Child (Join-Path $root 'windows/src/Weave.Windows/runtime/mihomo.exe') $root
Require ((Get-Item -LiteralPath $core).Length -eq 50132992 -and (SHA $core) -ceq 'cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6') 'actual pinned hosted core binary'
$work=Child (Join-Path $runner ('weave-affected-native-core-'+[Guid]::NewGuid().ToString('N'))) $runner
$out=Child (Join-Path $root 'windows/artifacts/affected-native-core-qa') $root
Require (-not(Test-Path -LiteralPath $work) -and -not(Test-Path -LiteralPath $out)) 'fresh exact task roots required'
New-Item -ItemType Directory -Path $work,$out|Out-Null
function WriteJson([string]$name,$v){$p=Child (Join-Path $out $name) $out;Require (-not(Test-Path -LiteralPath $p)) 'fresh raw receipt required';[IO.File]::WriteAllText($p,($v|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))}
function Manifest($v){
 $null=Canonical $v;$rows=@(Get-ChildItem -LiteralPath $v -Force -Recurse)
 Require (@($rows|Where-Object {$_.Attributes -band [IO.FileAttributes]::ReparsePoint}).Count -eq 0) 'ordinary reparse forbidden'
 @(foreach($i in $rows|Where-Object {-not $_.PSIsContainer}|Sort-Object FullName){[ordered]@{path=[IO.Path]::GetRelativePath($v,$i.FullName).Replace('\','/');bytes=$i.Length;sha256=SHA $i.FullName}})
}
$deadline=[DateTime]::UtcNow.AddMinutes(5)
function RunOwned([string]$label,[string]$exe,[string[]]$argumentList,[string]$cwd,[int]$maxSeconds){
 $left=[int][Math]::Floor(($deadline-[DateTime]::UtcNow).TotalSeconds);Require ($left -gt 0) 'affected Core deadline before start'
 $si=[Diagnostics.ProcessStartInfo]::new();$si.FileName=$exe;$si.WorkingDirectory=$cwd;$si.UseShellExecute=$false;$si.RedirectStandardOutput=$true;$si.RedirectStandardError=$true
 foreach($arg in $argumentList){$si.ArgumentList.Add($arg)}
 $p=[Diagnostics.Process]::Start($si);Require ($null -ne $p) 'actual owned process absent'
 $id=$p.Id;$stdout=$p.StandardOutput.ReadToEndAsync();$stderr=$p.StandardError.ReadToEndAsync()
 $finished=$false;$drained=$false;$forced=$false;$code=$null
 try{
  $finished=$p.WaitForExit(1000*[Math]::Min($left,$maxSeconds))
  if(-not $finished){$forced=$true;$p.Kill($true);$null=$p.WaitForExit(5000);throw 'owned affected Core subprocess timed out; stop hosted workflow'}
  $code=$p.ExitCode
  Require ($stdout.Wait(5000) -and $stderr.Wait(5000)) 'owned IO completion uncertain'
  $drained=$true
 }finally{
  try{
   if($stdout.IsCompletedSuccessfully -and $stdout.Result.Length -le 4MB){[IO.File]::WriteAllText((Join-Path $out ($label+'.out.txt')),$stdout.Result,[Text.UTF8Encoding]::new($false))}
   if($stderr.IsCompletedSuccessfully -and $stderr.Result.Length -le 4MB){[IO.File]::WriteAllText((Join-Path $out ($label+'.err.txt')),$stderr.Result,[Text.UTF8Encoding]::new($false))}
   WriteJson ($label+'.process.json') ([ordered]@{pid=$id;naturalExit=$finished;ioComplete=$drained;treeKillRequested=$forced;exitCode=$code})
  }finally{$p.Dispose()}
 }
 Require ($finished -and $drained -and -not $forced -and $code -eq 0) 'affected native subprocess red or uncertain'
}
$priorEnv=@{};foreach($name in @('WEAVE_TEST_TUN','WEAVE_TEST_CORE','WEAVE_QA_AUTO_HEALTH')){$priorEnv[$name]=[Environment]::GetEnvironmentVariable($name)}
try{
 WriteJson 'ordinary-before.json' (Manifest $ordinary)
 $archive=Join-Path $work 'core-source.zip';$source=Join-Path $work 'source'
 RunOwned 'archive' 'git' @('-C',$root,'archive','--format=zip','-o',$archive,'HEAD','global.json','windows/src/Weave.Windows.Core','windows/tests/Weave.ServiceProbe/SyntheticUpstream.cs','windows/tests/Weave.ServiceProbe/SyntheticNetworkSnapshot.cs','tests/fixtures/network') $root 30
 Expand-Archive -LiteralPath $archive -DestinationPath $source
 $tests=Child (Join-Path $source 'windows/src/Weave.Windows.Core/Weave.Windows.Core.Tests') $source
 $pins=[ordered]@{}
 foreach($row in @('NativeAutoHealthQaTests.cs|b5e34fcafdb12a61dc2724593cbac7888df33262cdc35fc8c2a0f3b87c660ed5|28227','DualStackTunLocalRouteTests.cs|71a04e1d1a678dea9d907cba62e798767ee7a603acca95755270e56b21f4f98b|29850')){
  $name,$digest,$length=$row.Split('|');$from=Canonical (Join-Path $PSScriptRoot $name);$to=Child (Join-Path $tests $name) $tests
  Require (-not(Test-Path -LiteralPath $to) -and (Get-Item -LiteralPath $from).Length -eq [long]$length -and (SHA $from) -ceq $digest) 'exact isolated test-only input'
  Copy-Item -LiteralPath $from -Destination $to
  Require ((SHA $to) -ceq $digest) 'actual isolated test-only byte drift'
  $pins[$name]=[ordered]@{sha256=$digest;bytes=[long]$length}
 }
 WriteJson 'source-proof.json' ([ordered]@{head=$head;parent=$parent;tree=$tree;firstHostedAttempt=1;coreSha256=SHA $core;fixtures=$pins;syntheticOnly=$true;ordinarySourceChanged=$false})
 $packageRoot=if($env:NUGET_PACKAGES){Canonical $env:NUGET_PACKAGES}else{Canonical (Join-Path ([Environment]::GetFolderPath('UserProfile')) '.nuget/packages')}
 Require (Test-Path -LiteralPath $packageRoot -PathType Container) 'ordinary dependency cache unavailable; no alternate fetch'
 $project=Child (Join-Path $tests 'Weave.Windows.Core.Tests.csproj') $tests
 RunOwned 'restore' 'dotnet' @('restore',$project,'--source',$packageRoot,'--disable-parallel') $source 75
 $env:WEAVE_TEST_TUN='1';$env:WEAVE_TEST_CORE=$core;$env:WEAVE_QA_AUTO_HEALTH='1'
 $resultDir=Child (Join-Path $work 'results') $work;New-Item -ItemType Directory -Path $resultDir|Out-Null
 $filter='FullyQualifiedName~NativeAutoHealthQaTests|FullyQualifiedName~DualStackTunLocalRouteTests'
 $testNormal=$false
 try{
  RunOwned 'test' 'dotnet' @('test',$project,'-c','Release','--no-restore','--filter',$filter,'--results-directory',$resultDir,'--logger','trx;LogFileName=affected-native.trx') $source 185
  $testNormal=$true
 }finally{
  $trx=Child (Join-Path $resultDir 'affected-native.trx') $resultDir
  if(Test-Path -LiteralPath $trx -PathType Leaf){
   $meta=Get-Item -LiteralPath $trx -Force
   if($meta.Length -gt 0 -and $meta.Length -le 4MB -and ($meta.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0){
    $target=Join-Path $out 'affected-native.trx'
    Copy-Item -LiteralPath $trx -Destination $target
    Require ((SHA $trx) -ceq (SHA $target)) 'isolated TRX diagnostic bytes changed'
   }
  }
 }
 Require ($testNormal -and (Test-Path -LiteralPath (Join-Path $out 'affected-native.trx') -PathType Leaf)) 'actual complete isolated native TRX absent or red'
 foreach($name in $pins.Keys){Require ((SHA (Join-Path $tests $name)) -ceq $pins[$name].sha256) 'actual post-test source drift'}
 Require ((SHA $core) -ceq 'cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6') 'actual core pin changed'
}finally{
 foreach($name in $priorEnv.Keys){[Environment]::SetEnvironmentVariable($name,$priorEnv[$name])}
 RequireTrackedProductUnchanged
 WriteJson 'ordinary-after.json' (Manifest $ordinary)
 Require ((SHA (Join-Path $out 'ordinary-before.json')) -ceq (SHA (Join-Path $out 'ordinary-after.json'))) 'ordinary product bytes changed during isolated test'
}
RunOwned 'check-native' 'python' @('-X','utf8',(Join-Path $PSScriptRoot 'verify-affected-native-core.py'),'--raw',$out) $work 20
