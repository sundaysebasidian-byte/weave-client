# QA-only hosted native affected Core acceptance. Never execute in ordinary product or on a personal device.
param([Parameter(Mandatory)][string]$OrdinaryAppPath)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -cne 'true' -or $env:RUNNER_OS -cne 'Windows' -or $env:GITHUB_RUN_ATTEMPT -cne '1' -or $env:GITHUB_EVENT_NAME -cne 'push' -or
 $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-055-native1-1230-c661196-neutral-driver-schema' -or $env:GITHUB_WORKFLOW -cne 'Windows preview'){throw 'Exact isolated first native Core QA push required'}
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
function Resolve-QaApplication([string]$name){
 $commands=@(Get-Command -Name $name -CommandType Application -ErrorAction Stop)
 Require ($commands.Count -gt 0) 'exact application missing'
 # PowerShell lists every PATH match with -CommandType Application. Select
 # the actual first PATH-order application, not a case-insensitive function.
 $cmd=$commands[0]
 Require ($cmd -is [System.Management.Automation.ApplicationInfo] -and [IO.Path]::IsPathFullyQualified($cmd.Path)) 'exact application path unavailable'
 $path=Canonical $cmd.Path;Require (Test-Path -LiteralPath $path -PathType Leaf) 'exact application missing';return $path
}
function Read-QaGit([string[]]$argsList){$r=& $gitExe -C $root @argsList;Require ($LASTEXITCODE -eq 0) 'exact checkout identity unavailable';return ($r -join "`n").Trim()}
$root=Canonical (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\..')).Path
$runner=Canonical (Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
Require ((Canonical $env:GITHUB_WORKSPACE) -ceq $root) 'actual hosted workspace differs'
$gitExe=Resolve-QaApplication 'git.exe';$dotnetExe=Resolve-QaApplication 'dotnet.exe'
$actualDotnet=Get-Command -Name dotnet -ErrorAction Stop
Require ($actualDotnet.CommandType -eq 'Application' -and (Canonical $actualDotnet.Path) -ceq $dotnetExe) 'native builder dotnet path differs'
Require (-not (Test-Path -LiteralPath (Join-Path $root 'global.json'))) 'ordinary root global.json unexpectedly exists'
$eventPath=Child $env:GITHUB_EVENT_PATH $runner;$eventFile=Get-Item -LiteralPath $eventPath -Force
Require (-not $eventFile.PSIsContainer -and $eventFile.Length -gt 0 -and $eventFile.Length -le 2MB) 'bounded actual push event file required'
$eventBytes=[IO.File]::ReadAllBytes($eventPath);Require ($eventBytes.LongLength -eq $eventFile.Length) 'actual push event changed'
$e=[Text.UTF8Encoding]::new($false,$true).GetString($eventBytes)|ConvertFrom-Json -ErrorAction Stop
$parent='c66119674a05027ca93d8a3aaf1a6ad178fb78d3';$tree='45732bd998a8a268123e9420f65116e9046c5569';$head=Read-QaGit @('rev-parse','HEAD')
Require ($e.repository.full_name -ceq 'sundaysebasidian-byte/weave-client' -and $e.ref -ceq $env:GITHUB_REF -and $e.before -ceq $parent -and $e.after -ceq $head -and $env:GITHUB_SHA -ceq $head -and $head -cmatch '^[0-9a-f]{40}$' -and
 $e.created -is [bool] -and -not $e.created -and $e.deleted -is [bool] -and -not $e.deleted -and $e.forced -is [bool] -and -not $e.forced) 'actual exact nonforced push required'
$parents=@((Read-QaGit @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -clike 'parent *'}|ForEach-Object {$_.Substring(7)})
Require ($parents.Count -eq 1 -and $parents[0] -ceq $parent -and (Read-QaGit @('rev-parse',($parent+'^{tree}'))) -ceq $tree -and
 (Read-QaGit @('rev-parse','HEAD:windows/src')) -ceq '63d4cd46ade80f326043e5659b676f2a7b8d3231') 'exact affected product parent/source'
# Match actual QA source bytes to exact checkout Git objects.
foreach($fileName in @('Invoke-NativeBatch278Core.ps1','verify-affected-native-core.py','verify_tun_route_proof.py','NativeAutoHealthQaTests.cs','DualStackTunLocalRouteTests.cs','source-pins.json')){
 $relative='windows/tests/NativeBatch273QA/'+$fileName
 $expectedBlob=Read-QaGit @('rev-parse',('HEAD:'+$relative))
 $actualBlob=Read-QaGit @('hash-object','--no-filters',(Canonical (Join-Path $PSScriptRoot $fileName)))
 Require ($expectedBlob -cmatch '^[0-9a-f]{40}$' -and $expectedBlob -ceq $actualBlob) 'actual affected Core QA source file drift'
}
function RequireTrackedProductUnchanged{
 & $gitExe -C $root diff --quiet HEAD -- windows/src windows/tests/Weave.ServiceProbe tests/fixtures/network
 Require ($LASTEXITCODE -eq 0) 'tracked ordinary product source changed'
 Require (-not (Test-Path -LiteralPath (Join-Path $root 'global.json'))) 'ordinary root must remain without generated SDK pin'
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
function Read-NativeFixtureSdkVersion([string]$file){
 $v=Child $file $runner;$item=Get-Item -LiteralPath $v -Force
 Require (-not $item.PSIsContainer -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $item.Length -gt 0 -and $item.Length -le 32) 'actual native builder SDK version proof missing or unsafe'
 $bytes=[IO.File]::ReadAllBytes($v);Require ($bytes.LongLength -eq $item.Length) 'native builder SDK proof changed'
 $text=[Text.UTF8Encoding]::new($false,$true).GetString($bytes)
 Require ($text -cmatch '^[1-9][0-9]\.(?:0|[1-9][0-9]?)\.[1-9][0-9]{2}$') 'actual native builder SDK version must be stable SDK 10 or later';return $text
}
function Read-NativeFixtureSdkProbe([string]$file,[string]$version){
 $v=Child $file $runner;$item=Get-Item -LiteralPath $v -Force
 Require (-not $item.PSIsContainer -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $item.Length -gt 0 -and $item.Length -le 2048) 'actual native builder SDK probe missing or unsafe'
 $bytes=[IO.File]::ReadAllBytes($v);Require ($bytes.LongLength -eq $item.Length) 'actual native builder SDK probe changed'
 $p=[Text.UTF8Encoding]::new($false,$true).GetString($bytes)|ConvertFrom-Json -AsHashtable -ErrorAction Stop
 $expected=@('exitCode','rowCount','rowsBounded','rows')
 Require ($p -is [System.Collections.IDictionary] -and $p.Count -eq 4 -and @($p.Keys|Where-Object {$expected -cnotcontains $_}).Count -eq 0) 'exact native builder SDK probe schema'
 Require (($p.exitCode -is [int] -or $p.exitCode -is [long]) -and $p.exitCode -eq 0 -and ($p.rowCount -is [int] -or $p.rowCount -is [long]) -and $p.rowCount -eq 1 -and $p.rowsBounded -is [bool] -and $p.rowsBounded -and $p.rows -is [array] -and @($p.rows).Count -eq 1 -and $p.rows[0] -is [string] -and $p.rows[0] -ceq $version) 'actual native builder SDK probe version/exit/row mismatch'
 return $v
}
function Write-IsolatedSdkPin([string]$source,[string]$version){
 Require ($version -cmatch '^[1-9][0-9]\.(?:0|[1-9][0-9]?)\.[1-9][0-9]{2}$') 'invalid native builder SDK pin'
 $pin=Child (Join-Path $source 'global.json') $source
 Require (-not (Test-Path -LiteralPath $pin)) 'unexpected archived global.json'
 $json=([ordered]@{sdk=[ordered]@{version=$version;rollForward='disable'}}|ConvertTo-Json -Compress)
 $bytes=[Text.UTF8Encoding]::new($false,$true).GetBytes($json)
 $stream=[IO.File]::Open($pin,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
 try{$stream.Write($bytes,0,$bytes.Length)}finally{$stream.Dispose()}
 return $pin
}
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
 RunOwned 'archive' $gitExe @('-C',$root,'archive','--format=zip','-o',$archive,'HEAD','windows/src/Weave.Windows.Core','windows/tests/Weave.ServiceProbe/SyntheticUpstream.cs','windows/tests/Weave.ServiceProbe/SyntheticNetworkSnapshot.cs','tests/fixtures/network') $root 30
 Expand-Archive -LiteralPath $archive -DestinationPath $source
 $nativeSdkFile=Child (Join-Path $runner 'weave-qa-278-native-sdk-version.txt') $runner
 $nativeVersion=Read-NativeFixtureSdkVersion $nativeSdkFile
 $nativeProbeFile=Read-NativeFixtureSdkProbe (Join-Path $runner 'weave-qa-278-native-sdk-probe.json') $nativeVersion
 $pinnedGlobal=Write-IsolatedSdkPin $source $nativeVersion
 RunOwned 'sdk-isolated' $dotnetExe @('--version') $source 15
 $sdkOutput=Child (Join-Path $out 'sdk-isolated.out.txt') $out
 $sdkMeta=Get-Item -LiteralPath $sdkOutput -Force
 Require (-not $sdkMeta.PSIsContainer -and $sdkMeta.Length -gt 0 -and $sdkMeta.Length -le 64) 'actual isolated SDK output missing or oversized'
 $isolatedVersion=[Text.UTF8Encoding]::new($false,$true).GetString([IO.File]::ReadAllBytes($sdkOutput)).TrimEnd("`r","`n")
 Require ($isolatedVersion -ceq $nativeVersion -and (Read-NativeFixtureSdkVersion $nativeSdkFile) -ceq $nativeVersion) 'isolated SDK differs from actual native builder SDK'
 Copy-Item -LiteralPath $nativeSdkFile -Destination (Join-Path $out 'native-sdk-version.txt')
 Copy-Item -LiteralPath $nativeProbeFile -Destination (Join-Path $out 'native-sdk-probe.json')
 Require ((SHA $nativeProbeFile) -ceq (SHA (Join-Path $out 'native-sdk-probe.json')) -and (Read-NativeFixtureSdkProbe $nativeProbeFile $nativeVersion) -ceq $nativeProbeFile) 'actual native builder SDK probe bytes changed'
 Copy-Item -LiteralPath $pinnedGlobal -Destination (Join-Path $out 'isolated-global.json')
 Require ((SHA $nativeSdkFile) -ceq (SHA (Join-Path $out 'native-sdk-version.txt')) -and (SHA $pinnedGlobal) -ceq (SHA (Join-Path $out 'isolated-global.json'))) 'actual SDK proof copy changed'
 WriteJson 'sdk-proof.json' ([ordered]@{scope='current-native-builder';ordinarySelected=$null;ordinaryInstalled='10.0.405';nativeVersion=$nativeVersion;isolatedVersion=$isolatedVersion;rollForward='disable';globalJsonSha256=SHA $pinnedGlobal;nativeVersionSha256=SHA $nativeSdkFile;nativeProbeSha256=SHA $nativeProbeFile})
 $tests=Child (Join-Path $source 'windows/src/Weave.Windows.Core/Weave.Windows.Core.Tests') $source
 $pins=[ordered]@{}
 foreach($row in @('NativeAutoHealthQaTests.cs|b5e34fcafdb12a61dc2724593cbac7888df33262cdc35fc8c2a0f3b87c660ed5|28227','DualStackTunLocalRouteTests.cs|b21dbad5efd7a0af241d1a9b6f2d53cde918d50b6e0a31b7b76a15e472d1cdcc|37796')){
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
 RunOwned 'restore' $dotnetExe @('restore',$project,'--source',$packageRoot,'--disable-parallel') $source 75
 $env:WEAVE_TEST_TUN='1';$env:WEAVE_TEST_CORE=$core;$env:WEAVE_QA_AUTO_HEALTH='1'
 $resultDir=Child (Join-Path $work 'results') $work;New-Item -ItemType Directory -Path $resultDir|Out-Null
 $filter='FullyQualifiedName~NativeAutoHealthQaTests|FullyQualifiedName~DualStackTunLocalRouteTests'
 $testNormal=$false
 try{
  RunOwned 'test' $dotnetExe @('test',$project,'-c','Release','--no-restore','--filter',$filter,'--results-directory',$resultDir,'--logger','trx;LogFileName=affected-native.trx') $source 185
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
 Require ((SHA $pinnedGlobal) -ceq (SHA (Join-Path $out 'isolated-global.json'))) 'isolated SDK pin changed during tests'
 Require ((SHA $nativeProbeFile) -ceq (SHA (Join-Path $out 'native-sdk-probe.json')) -and (SHA $nativeSdkFile) -ceq (SHA (Join-Path $out 'native-sdk-version.txt'))) 'native builder SDK proof changed during tests'
}finally{
 foreach($name in $priorEnv.Keys){[Environment]::SetEnvironmentVariable($name,$priorEnv[$name])}
 RequireTrackedProductUnchanged
 WriteJson 'ordinary-after.json' (Manifest $ordinary)
 Require ((SHA (Join-Path $out 'ordinary-before.json')) -ceq (SHA (Join-Path $out 'ordinary-after.json'))) 'ordinary product bytes changed during isolated test'
}
RunOwned 'check-native' 'python' @('-X','utf8',(Join-Path $PSScriptRoot 'verify-affected-native-core.py'),'--raw',$out) $work 20
