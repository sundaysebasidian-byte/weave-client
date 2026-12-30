# QA-only: exact prior public ordinary and Core TRX reuse; no ordinary recompilation or old native case replay.
[CmdletBinding()]
param([Parameter(Mandatory)][ValidateSet('Build')][string]$Role)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$repo='sundaysebasidian-byte/weave-client';$ref='refs/heads/windows/qa-055-native1-1230-c661196-neutral-driver-schema'
$parent='c66119674a05027ca93d8a3aaf1a6ad178fb78d3';$tree='45732bd998a8a268123e9420f65116e9046c5569';$winTree='63d4cd46ade80f326043e5659b676f2a7b8d3231'
$oldHead='c66119674a05027ca93d8a3aaf1a6ad178fb78d3';$oldRef='windows/release-055-1230-native-product-repair';$oldRun=52788157054;$artifact=18256996923;$bytes=154962117
$zipSha='91183a91821cb74b39566e496c2b9ca1b7168d2f5363fa89a3c825f455ba6f37';$manifestSha='ccbd18c2f6f423b0226494e7edb7c477686640fb3067278c7420ef793634b731';$coreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
$ordinarySdkInstalled='10.0.405';$ordinarySdkSelected=$null
function Must([bool]$ok,[string]$why){if(!$ok){throw $why}}
function SHA([string]$p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function SafePath([string]$p){
 Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute task path required';$v=[IO.Path]::GetFullPath($p)
 for($a=$v;$a;){if(Test-Path -LiteralPath $a){Must (((Get-Item -LiteralPath $a -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'task path reparse'};$n=[IO.Path]::GetDirectoryName($a);if(!$n-or$n-eq$a){break};$a=$n};return $v
}
function Child([string]$p,[string]$r){$v=SafePath $p;$base=[IO.Path]::TrimEndingDirectorySeparator((SafePath $r));Must ($v.StartsWith($base+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'task path outside owned root';return $v}
function ReadGit([string[]]$arguments){$s=@(& git -C $workspace @arguments);Must ($LASTEXITCODE-eq 0) 'actual exact Git read';return @($s)}
function ReadGitSha([string]$revision){
 # Pipeline output unwraps a single string. Always capture an actual array
 # before indexing and require exactly one complete canonical Git SHA.
 $rows=@(ReadGit @('rev-parse',$revision))
 Must ($rows.Count-eq1-and$rows[0]-is[string]-and$rows[0]-cmatch '^[0-9a-f]{40}$') 'exact one canonical Git SHA row'
 return [string]$rows[0]
}
function NewFile([string]$p,[byte[]]$b){
 $p=SafePath $p;$f=[IO.File]::Open($p,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($b,0,$b.Length);$f.Flush($true)}finally{$f.Dispose()}
}
function SafeRelative([string]$p){
 return ($p-cmatch '^[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*$'-and !(@($p.Split('/')|Where-Object {$_-in @('.','..')-or $_.EndsWith('.')-or $_-imatch '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)'}).Count))
}
function Validate-ArtifactMetadata($m,[long]$artifact,[long]$bytes,[string]$zipSha,[string]$artifactName){
 Must ($m.id-eq$artifact-and$m.name-ceq $artifactName-and$m.size_in_bytes-eq$bytes-and$m.digest-ceq ('sha256:'+$zipSha)-and$m.expired-is [bool]-and !$m.expired-and
  $m.workflow_run.id-eq$oldRun-and$m.workflow_run.repository_id-eq1335945585-and$m.workflow_run.head_repository_id-eq1335945585-and
  $m.workflow_run.head_sha-ceq$oldHead-and$m.workflow_run.head_branch-ceq$oldRef) 'exact approved prior ordinary artifact metadata mismatch'
}
function Read-PinnedManifest([string]$p){
 Must ((Get-Item -LiteralPath $p).Length-eq117308-and (SHA $p)-ceq$manifestSha) 'actual current ordinary exact manifest pin'
 $rows=[IO.File]::ReadAllText($p,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -DateKind String -AsHashtable
 Must (@($rows).Count-eq737) 'exact prior ordinary 737-file roster';$map=[Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal);$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase);[long]$total=0
 foreach($r in $rows){
  Must ($r.Count-eq3-and$r.Contains('path')-and$r.Contains('bytes')-and$r.Contains('sha256')-and(SafeRelative $r.path)-and ($r.bytes-is [int]-or$r.bytes-is [long])-and$r.bytes-ge0-and$r.bytes-le50132992-and$r.sha256-cmatch '^[0-9a-f]{64}$'-and $seen.Add($r.path)) 'strict unique safe ordinary path'
  $total+=$r.bytes;$map.Add($r.path,$r)
 }
 Must ($total-eq380109160-and$map.ContainsKey('Weave.Windows.exe')-and$map.ContainsKey('runtime/mihomo.exe')-and$map['runtime/mihomo.exe'].sha256-ceq$coreSha) 'actual prior exact payload bytes/roles'
 return ,$map
}
function Get-ArtifactZip([string]$output,[string]$token,[long]$artifact,[long]$bytes,[string]$zipSha,[string]$artifactName){
 Must ($token.Length-gt 0-and$token.Length-le1024) 'temporary job public artifact read token required'
 $handler=[Net.Http.HttpClientHandler]::new();$handler.AllowAutoRedirect=$false
 $client=[Net.Http.HttpClient]::new($handler);$cts=[Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(150));$phase='metadata'
 try{
  $api=[Uri]("https://api.github.com/repos/$repo/actions/artifacts/$artifact")
  function AuthGet([Uri]$uri){$req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$uri);$req.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$token);$req.Headers.UserAgent.ParseAdd('Weave-Native-Continuation-Artifact-Read');$req.Headers.Accept.ParseAdd('application/vnd.github+json');try{return $client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}}
  $res=AuthGet $api;try{Must ([int]$res.StatusCode-eq200-and($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-le65536)) 'bounded artifact metadata response'
   $stream=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$mem=[IO.MemoryStream]::new()
   try{$buf=[byte[]]::new(4096);do{$n=$stream.ReadAsync($buf,0,$buf.Length,$cts.Token).GetAwaiter().GetResult();Must ($mem.Length+$n-le65536) 'metadata byte cap';if($n){$mem.Write($buf,0,$n)}}while($n);$body=$mem.ToArray()}finally{$stream.Dispose();$mem.Dispose()}
   Must ($body.Length-gt0-and$body.Length-le65536) 'metadata bytes bound'
   $m=[Text.UTF8Encoding]::new($false,$true).GetString($body)|ConvertFrom-Json -DateKind String
   Validate-ArtifactMetadata $m $artifact $bytes $zipSha $artifactName
  }finally{$res.Dispose()}
  $phase='redirect';$res=AuthGet ([Uri]($api.AbsoluteUri+'/zip'));try{
   Must ([int]$res.StatusCode-eq302-and$null-ne$res.Headers.Location-and$res.Headers.Location.IsAbsoluteUri-and$res.Headers.Location.Scheme-ceq 'https'-and[string]::IsNullOrEmpty($res.Headers.Location.UserInfo)-and$res.Headers.Location.Port-eq443) 'exact authorized HTTPS artifact redirect'
   $location=$res.Headers.Location
  }finally{$res.Dispose()}
  $phase='bytes'
  # Deliberately new request with NO Authorization header and no automatic
  # redirect. Token never crosses api.github.com, URL never logged.
  $req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$location)
  try{$res=$client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}
  try{
   Must ([int]$res.StatusCode-eq200-and($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-eq$bytes)) 'actual exact archive response'
   $stream=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$file=[IO.File]::Open($output,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
   try{$buffer=[byte[]]::new(65536);[long]$n=0;do{$r=$stream.ReadAsync($buffer,0,$buffer.Length,$cts.Token).GetAwaiter().GetResult();$n+=$r;Must ($n-le$bytes) 'archive byte cap';if($r){$file.Write($buffer,0,$r)}}while($r);Must ($n-eq$bytes) 'actual exact archive byte count';$file.Flush($true)}finally{$file.Dispose();$stream.Dispose()}
  }finally{$res.Dispose()}
  Must ((SHA $output)-ceq$zipSha) 'actual prior archive SHA mismatch'
 }catch{throw ('Exact prior artifact transport failed at '+$phase+' HRESULT '+[int]$_.Exception.HResult)}
 finally{$cts.Dispose();$client.Dispose();$handler.Dispose()}
}
function Expand-ExactOrdinary([string]$zip,[string]$destination,$map){
 Must (!(Test-Path -LiteralPath $destination)) 'fresh ordinary payload path'
 $z=[IO.Compression.ZipFile]::OpenRead($zip);$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase);$files=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
 try{
  Must ($z.Entries.Count-ge737-and$z.Entries.Count-le2048) 'bounded exact archive members'
  # Validate the ENTIRE central directory and roster before extracting.
  foreach($e in $z.Entries){
   $n=$e.FullName;$directory=$n.EndsWith('/');if($directory){$n=$n.TrimEnd('/')}
   $type=($e.ExternalAttributes-shr16)-band0xF000;Must ((SafeRelative $n)-and$seen.Add($n)-and(($e.ExternalAttributes-band0x400)-eq0)) 'unsafe archive entry'
   if($directory){Must ($e.Length-eq0-and($type-eq0-or$type-eq0x4000)-and @($map.Keys|Where-Object {$_.StartsWith($n+'/',[StringComparison]::Ordinal)}).Count-gt0) 'unexpected archive directory'}
   else{Must (($type-eq0-or$type-eq0x8000)-and$map.ContainsKey($n)-and$e.Length-eq$map[$n].bytes-and$files.Add($n)) 'exact ordinary archive file mismatch'}
  }
  Must ($files.Count-eq737) 'complete actual ordinary archive roster'
  New-Item -ItemType Directory -Path $destination|Out-Null
  foreach($e in $z.Entries){
   $n=$e.FullName;if($n.EndsWith('/')){continue}
   $out=Child (Join-Path $destination $n) $destination;[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($out))|Out-Null
   $from=$e.Open();$to=[IO.File]::Open($out,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
   try{$from.CopyTo($to);$to.Flush($true)}finally{$to.Dispose();$from.Dispose()}
   $row=$map[$n];Must ((Get-Item -LiteralPath $out).Length-eq$row.bytes-and (SHA $out)-ceq$row.sha256) 'actual original ordinary member digest mismatch'
  }
 }finally{$z.Dispose()}
}
function Expand-ExactCoreTrx([string]$zip,[string]$destination){
 Must (!(Test-Path -LiteralPath $destination)) 'fresh prior actual ordinary Core TRX root'
 $z=[IO.Compression.ZipFile]::OpenRead($zip)
 try{
  Must ($z.Entries.Count-eq1) 'exact prior core artifact one member'
  $e=$z.Entries[0];$type=($e.ExternalAttributes-shr16)-band0xF000
  Must ($e.FullName-ceq'core-tests.trx'-and$e.Length-eq3054056-and($type-eq0-or$type-eq0x8000)-and(($e.ExternalAttributes-band0x400)-eq0)) 'exact original regular Core TRX'
  [IO.Directory]::CreateDirectory($destination)|Out-Null
  $out=Child (Join-Path $destination 'core-tests.trx') $destination;$from=$e.Open();$to=[IO.File]::Open($out,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  try{$from.CopyTo($to);$to.Flush($true)}finally{$to.Dispose();$from.Dispose()}
  Must ((Get-Item -LiteralPath $out).Length-eq3054056-and(SHA $out)-ceq'be63da92d80c00d7150a6bef25c1358f35fe5e8950626ed8cedd40fade093c65') 'actual current Core1987 TRX bytes'
 }finally{$z.Dispose()}
}
# Actual first scoped push and exact source before even read/download.
$workspace=SafePath $env:GITHUB_WORKSPACE;$runner=SafePath $env:RUNNER_TEMP
Must ($env:GITHUB_ACTIONS-ceq 'true'-and$env:RUNNER_OS-ceq 'Windows'-and$env:GITHUB_REPOSITORY-ceq$repo-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REF-ceq$ref-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_WORKFLOW-ceq'Windows preview'-and (SafePath (Join-Path $PSScriptRoot '..\..\..'))-ceq$workspace) 'exact isolated first hosted artifact reuse only'
$job='build'
Must ($env:GITHUB_JOB-ceq$job-and$env:GITHUB_RUN_ID-cmatch '^[1-9][0-9]{0,19}$') 'exact isolated reuse job role'
$ev=Child $env:GITHUB_EVENT_PATH $runner;$e=Get-Item -LiteralPath $ev
Must ($e.Length-gt0-and$e.Length-le1MB) 'exact bounded push event'
$push=[IO.File]::ReadAllText($ev,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -DateKind String
$head=ReadGitSha 'HEAD';Must ($head-ceq$env:GITHUB_SHA-and$push.repository.full_name-ceq$repo-and$push.ref-ceq$ref-and$push.before-ceq$parent-and$push.after-ceq$head-and$push.created-is [bool]-and !$push.created-and$push.deleted-is [bool]-and !$push.deleted-and$push.forced-is [bool]-and !$push.forced) 'exact nonforce first push'
$ps=@(ReadGit @('rev-list','--parents','-n','1','HEAD'))
Must ($ps.Count-eq1-and$ps[0]-ceq($head+' '+$parent)-and (ReadGitSha ($parent+'^{tree}'))-ceq$tree-and (ReadGitSha 'HEAD:windows/src')-ceq$winTree) 'exact sole product parent/tree'
$mp=Join-Path $PSScriptRoot 'source-pins.json';$pins=[IO.File]::ReadAllText($mp,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -AsHashtable -DateKind String
Must ($pins.base-ceq$parent-and$pins.tree-ceq$tree-and$pins.windowsSourceTree-ceq$winTree-and$pins.pushRef-ceq$ref-and$pins.pushRepo-ceq$repo-and$pins.conditional1987Only-is[bool]-and !$pins.conditional1987Only) 'exact target source pin manifest'
Must ((ReadGitSha 'HEAD:.github/workflows/windows-preview.yml')-ceq$pins.workflowBlob-and(ReadGitSha 'HEAD:windows/build.ps1')-ceq$pins.qaRecoveryBuildBlob) 'exact workflow and ordinary build identity'
$expected=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
foreach($n in @('.github/workflows/windows-preview.yml','windows/build.ps1','windows/tests/NativeBatch273QA/Invoke-NativeBatch273QA.ps1','windows/tests/NativeBatch273QA/README.md','windows/tests/NativeBatch273QA/source-pins.json','windows/tests/Test-DesktopInteraction.ps1','windows/tests/Test-SetupBoundary.ps1')){Must ($expected.Add($n)) 'exact fixed QA path'}
Must ((SHA (Child (Join-Path $workspace 'windows/tests/NativeBatch273QA/README.md') $workspace))-ceq'9181d3e78ceea11d5ddfc1d7af341d241bd5bf3a8117c16b38f5b8b670d45dd4') 'unchanged inherited QA wrapper'
Must ((SHA (Child (Join-Path $workspace 'windows/tests/Test-DesktopInteraction.ps1') $workspace))-ceq'1f6d25646af5c9e4f1ec9aff148d14d343efb7c1dbe2fb53950603b5a28c1a1d') 'unchanged inherited QA wrapper'
Must ((SHA (Child (Join-Path $workspace 'windows/tests/Test-SetupBoundary.ps1') $workspace))-ceq'f17398cbf643126a03c51fa6103790e3eaefd3637ec9ef657ea730b6d5c290ba') 'unchanged inherited QA wrapper'
Must ((SHA (Child (Join-Path $workspace 'windows/build.ps1') $workspace))-ceq'9dd4697d6fcdba220b300e749c0db8c1ade156c05f9556b5c0c7c37a1d35f371') 'unchanged inherited QA wrapper'
foreach($n in $pins.files.Keys){
 Must ($n-cmatch '^[A-Za-z0-9_.-]+$') 'exact QA manifest safe leaf'
 $relative='windows/tests/NativeBatch273QA/'+$n;$p=Child (Join-Path $workspace $relative) $workspace
 Must ($expected.Add($relative)-and(Get-Item -LiteralPath $p).Length-eq$pins.files[$n].bytes-and(SHA $p)-ceq$pins.files[$n].sha256) 'exact continuation tracked input pin'
}
$changed=@(ReadGit @('diff','--name-only',$parent,'HEAD'));Must ($changed.Count-eq$expected.Count-and@($changed|Where-Object {!$expected.Contains($_)}).Count-eq0) 'strict continuation QA-only changed roster'
& git -C $workspace diff --quiet HEAD;Must ($LASTEXITCODE-eq0) 'tracked source drift before reuse'
$map=Read-PinnedManifest (Join-Path $PSScriptRoot 'current-055-ordinary-before.json')
# Installed SDK action for the earlier ordinary build is known, its actual
# selected SDK was NOT logged. Probe this *current native builder*, not a
# retrospective guessed command. Both overlay and affected test use this host.
$sealPath=Child (Join-Path $PSScriptRoot 'official-ordinary-seal.json') $PSScriptRoot
$seal=[IO.File]::ReadAllText($sealPath,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -DateKind String
Must ($seal.schema-ceq'weave-055-actual-ordinary-seal-v1'-and$seal.head-ceq$parent-and$seal.tree-ceq$tree-and$seal.runId-eq$oldRun-and$seal.jobId-eq163394150748-and$seal.event-ceq'workflow_dispatch'-and$seal.allOrdinaryStepsSuccessful-is[bool]-and$seal.allOrdinaryStepsSuccessful-and$seal.actualCore1987-is[bool]-and$seal.actualCore1987-and$seal.ordinaryManifestSHA256-ceq$manifestSha-and$seal.ordinarySdkInstalled-ceq$ordinarySdkInstalled-and$null-eq$seal.ordinarySdkSelected-and$seal.ordinaryRootGlobalJsonAbsent-is[bool]-and$seal.ordinaryRootGlobalJsonAbsent-and$seal.actualPortableAndServiceRuntimeTfm-ceq'net10.0') 'exact actual ordinary official seal'
$dotnetApplications=@(Get-Command -Name dotnet.exe -CommandType Application -ErrorAction Stop)
Must ($dotnetApplications.Count-gt0) 'native SDK application missing'
$dotnet=$dotnetApplications[0];$selected=Get-Command -Name dotnet -ErrorAction Stop
Must ($selected.CommandType-eq'Application'-and$selected.Path-ceq$dotnet.Path) 'actual native builder dotnet application identity'
$rows=@(& $dotnet.Path --version);$sdkExit=$LASTEXITCODE
$bounded=$rows.Count-le8;foreach($row in $rows){if($row-isnot[string]-or$row.Length-gt128){$bounded=$false}}
Must ($sdkExit-eq0-and$bounded-and$rows.Count-eq1-and$rows[0]-cmatch '^[1-9][0-9]\.(?:0|[1-9][0-9]?)\.[1-9][0-9]{2}$') 'actual stable native fixture SDK10+'
$nativeSdk=[string]$rows[0]
$probe=[ordered]@{exitCode=$sdkExit;rowCount=$rows.Count;rowsBounded=$bounded;rows=@($rows)}
NewFile (Child (Join-Path $runner 'weave-qa-278-native-sdk-version.txt') $runner) ([Text.UTF8Encoding]::new($false,$true).GetBytes($nativeSdk))
NewFile (Child (Join-Path $runner 'weave-qa-278-native-sdk-probe.json') $runner) ([Text.UTF8Encoding]::new($false,$true).GetBytes(($probe|ConvertTo-Json -Compress)))
$work=Child (Join-Path $runner ('weave-v55-reuse-'+[Guid]::NewGuid().ToString('N'))) $runner;New-Item -ItemType Directory -Path $work|Out-Null;$zip=Join-Path $work 'ordinary.zip';$coreZip=Join-Path $work 'core.zip'
$ordinary=Child (Join-Path $workspace 'windows/artifacts/x64') $workspace
try{
 try{
  Get-ArtifactZip $zip $env:GITHUB_TOKEN $artifact $bytes $zipSha 'Weave-Windows-x64-test'
  if($Role-ceq'Build'){Get-ArtifactZip $coreZip $env:GITHUB_TOKEN 18255619570 537949 'f4bd6e4639d573fc56e634d7f5d3e771534509f581f50df1a55285406f3f495d' 'Weave-Windows-core-test-results'}
 }finally{Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue}
 Expand-ExactOrdinary $zip $ordinary $map
 if($Role-ceq'Build'){Expand-ExactCoreTrx $coreZip (Child (Join-Path $workspace 'windows/artifacts/test-results') $workspace)}
 # The original exact tested ordinary publication supplies the same pinned core
 # executable for the actual isolated affected9 tests. Never re-download or rebuild.
 $runtime=Child (Join-Path $workspace 'windows/src/Weave.Windows/runtime') $workspace
 [IO.Directory]::CreateDirectory($runtime)|Out-Null
 $nativeCore=Child (Join-Path $runtime 'mihomo.exe') $runtime
 Must (!(Test-Path -LiteralPath $nativeCore)) 'native runtime destination unexpectedly exists'
 $coreInput=Child (Join-Path $ordinary 'runtime/mihomo.exe') $ordinary
 Must ((Get-Item -LiteralPath $coreInput).Length-eq50132992-and(SHA $coreInput)-ceq$coreSha) 'original exact portable Mihomo bytes'
 Copy-Item -LiteralPath $coreInput -Destination $nativeCore
 Must ((SHA $nativeCore)-ceq$coreSha) 'exact copied native core'

 # Same actual dependency warmup that closed the original .53 NU1101 RED.
 # The previous artifact token has already been removed. Restore only the
 # pinned ordinary test dependency project, never rebuild or retest ordinary.
 Must ([string]::IsNullOrEmpty($env:GITHUB_TOKEN)) 'artifact credential absent before dependency restore'
 $project=Join-Path $workspace 'windows/src/Weave.Windows.Core/Weave.Windows.Core.Tests/Weave.Windows.Core.Tests.csproj'
 & $dotnet.Path restore $project --source https://api.nuget.org/v3/index.json --disable-parallel
 Must ($LASTEXITCODE-eq0) 'actual ordinary dependency restore failed'
 $deps=[ordered]@{'microsoft.net.test.sdk'='17.12.0';'xunit'='2.9.3';'xunit.runner.visualstudio'='3.0.0'}
 $packageRoot=if($env:NUGET_PACKAGES){SafePath $env:NUGET_PACKAGES}else{SafePath (Join-Path ([Environment]::GetFolderPath('UserProfile')) '.nuget/packages')}
 foreach($dep in $deps.Keys){$installed=Child (Join-Path $packageRoot (Join-Path $dep $deps[$dep])) $packageRoot;Must (Test-Path -LiteralPath $installed -PathType Container) 'actual missing pinned cached direct test dependency'}
 & git -C $workspace diff --quiet HEAD;Must ($LASTEXITCODE-eq0) 'tracked source drift after immutable reuse'
 $out=Child (Join-Path $workspace 'windows/artifacts/prior-ordinary-reuse') $workspace
 New-Item -ItemType Directory -Path $out|Out-Null
 $receipt=[ordered]@{schema='weave-native60-current-ordinary-reuse-055-v1';head=$head;parent=$parent;run=$env:GITHUB_RUN_ID;role=$Role;ordinaryRun=$oldRun;ordinaryHead=$oldHead;portableArtifactId=$artifact;portableArtifactBytes=$bytes;portableArtifactSHA256=$zipSha;ordinaryManifestSHA256=$manifestSha;ordinaryFiles=737;ordinaryTotalBytes=380109160;everyFileMatched=$true;coreSHA256=$coreSha;ordinaryCoreTRX='be63da92d80c00d7150a6bef25c1358f35fe5e8950626ed8cedd40fade093c65';ordinarySdkInstalled=$ordinarySdkInstalled;ordinarySdkSelected=$ordinarySdkSelected;nativeBuilderSdk=$nativeSdk;nativeSdkProbeSHA256=SHA (Join-Path $runner 'weave-qa-278-native-sdk-probe.json');sealSHA256=SHA $sealPath;trackedSourceUnchanged=$true;noOrdinaryBuild=$true;dependencyRestoreExit0=$true;directDependencies=$deps}
 NewFile (Join-Path $out 'reuse-receipt.json') ([Text.UTF8Encoding]::new($false,$true).GetBytes(($receipt|ConvertTo-Json -Compress)))
}finally{
# Exact task-owned downloaded ZIP, not ordinary payload used by original nine.
 foreach($temp in @($zip,$coreZip)){if(Test-Path -LiteralPath $temp){[IO.File]::Delete((Child $temp $work))}}
 if(Test-Path -LiteralPath $work){[IO.Directory]::Delete($work,$false)}
}
