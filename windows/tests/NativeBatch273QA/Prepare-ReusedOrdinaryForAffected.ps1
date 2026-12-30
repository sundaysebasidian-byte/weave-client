# QA-only: one pinned prior public ordinary build, no desktop build or native60.
[CmdletBinding()]
param()
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$repo='sundaysebasidian-byte/weave-client';$ref='refs/heads/windows/qa-279-affected9-1230-6623131-v54-system-dad'
$parent='6623131d779cbb663ff21cc5066606c47d0126f9';$tree='0098c6a1fa153145435b9247b761c4f14bc529f3';$winTree='9f8eee82c86247deaa55b951652c99d30bf6f0f2'
$oldHead='9800765c585b5944451f790506cbc2bec50f62a8';$oldRef='windows/qa-279-native60-1230-6623131-v53-native-root-corrections';$oldRun=52696590482;$artifact=18218827178;$bytes=154822648
$zipSha='0d5ded455ceeed3d0f9cabc916331e5fce7ae018aa06638d9916f07a28188ab6';$manifestSha='ae57bcb102ab3dfe8c4c5122f9f4b3f1f13ca5165b01f0e185098e5739b4437d';$coreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
$sdk='11.0.101';$originalSdkProof='{"exitCode":0,"rowCount":1,"rowsBounded":true,"rows":["11.0.101"]}'
function Must([bool]$ok,[string]$why){if(!$ok){throw $why}}
function SHA([string]$p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function SafePath([string]$p){
 Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute task path required';$v=[IO.Path]::GetFullPath($p)
 for($a=$v;$a;){if(Test-Path -LiteralPath $a){Must (((Get-Item -LiteralPath $a -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'task path reparse'};$n=[IO.Path]::GetDirectoryName($a);if(!$n-or$n-eq$a){break};$a=$n};return $v
}
function Child([string]$p,[string]$r){$v=SafePath $p;$base=[IO.Path]::TrimEndingDirectorySeparator((SafePath $r));Must ($v.StartsWith($base+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'task path outside owned root';return $v}
function ReadGit([string[]]$arguments){$s=@(& git -C $workspace @arguments);Must ($LASTEXITCODE-eq 0) 'actual exact Git read';return @($s)}
function NewFile([string]$p,[byte[]]$b){
 $p=SafePath $p;$f=[IO.File]::Open($p,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($b,0,$b.Length);$f.Flush($true)}finally{$f.Dispose()}
}
function SafeRelative([string]$p){
 return ($p-cmatch '^[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*$'-and !(@($p.Split('/')|Where-Object {$_-in @('.','..')-or $_.EndsWith('.')-or $_-imatch '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)'}).Count))
}
function Validate-ArtifactMetadata($m){
 Must ($m.id-eq$artifact-and$m.name-ceq 'Weave-Windows-x64-test'-and$m.size_in_bytes-eq$bytes-and$m.digest-ceq ('sha256:'+$zipSha)-and$m.expired-is [bool]-and !$m.expired-and
  $m.workflow_run.id-eq$oldRun-and$m.workflow_run.repository_id-eq1335945585-and$m.workflow_run.head_repository_id-eq1335945585-and
  $m.workflow_run.head_sha-ceq$oldHead-and$m.workflow_run.head_branch-ceq$oldRef) 'exact approved prior ordinary artifact metadata mismatch'
}
function Read-PinnedManifest([string]$p){
 Must ((Get-Item -LiteralPath $p).Length-eq120994-and (SHA $p)-ceq$manifestSha) 'actual prior dual-shard ordinary manifest pin'
 $rows=[IO.File]::ReadAllText($p,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -DateKind String -AsHashtable
 Must (@($rows).Count-eq737) 'exact prior ordinary 737-file roster';$map=[Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal);$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase);[long]$total=0
 foreach($r in $rows){
  Must ($r.Count-eq3-and$r.Contains('path')-and$r.Contains('bytes')-and$r.Contains('sha256')-and(SafeRelative $r.path)-and ($r.bytes-is [int]-or$r.bytes-is [long])-and$r.bytes-ge0-and$r.bytes-le50132992-and$r.sha256-cmatch '^[0-9a-f]{64}$'-and $seen.Add($r.path)) 'strict unique safe ordinary path'
  $total+=$r.bytes;$map.Add($r.path,$r)
 }
 Must ($total-eq379724197-and$map.ContainsKey('Weave.Windows.exe')-and$map.ContainsKey('runtime/mihomo.exe')-and$map['runtime/mihomo.exe'].sha256-ceq$coreSha) 'actual prior exact payload bytes/roles'
 return ,$map
}
function Get-ArtifactZip([string]$output,[string]$token){
 Must ($token.Length-gt 0-and$token.Length-le1024) 'temporary job public artifact read token required'
 $handler=[Net.Http.HttpClientHandler]::new();$handler.AllowAutoRedirect=$false
 $client=[Net.Http.HttpClient]::new($handler);$cts=[Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(150));$phase='metadata'
 try{
  $api=[Uri]("https://api.github.com/repos/$repo/actions/artifacts/$artifact")
  function AuthGet([Uri]$uri){$req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$uri);$req.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$token);$req.Headers.UserAgent.ParseAdd('Weave-Affected-Artifact-Read');$req.Headers.Accept.ParseAdd('application/vnd.github+json');try{return $client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}}
  $res=AuthGet $api;try{Must ([int]$res.StatusCode-eq200-and($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-le65536)) 'bounded artifact metadata response'
   $stream=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$mem=[IO.MemoryStream]::new()
   try{$buf=[byte[]]::new(4096);do{$n=$stream.ReadAsync($buf,0,$buf.Length,$cts.Token).GetAwaiter().GetResult();Must ($mem.Length+$n-le65536) 'metadata byte cap';if($n){$mem.Write($buf,0,$n)}}while($n);$body=$mem.ToArray()}finally{$stream.Dispose();$mem.Dispose()}
   Must ($body.Length-gt0-and$body.Length-le65536) 'metadata bytes bound'
   $m=[Text.UTF8Encoding]::new($false,$true).GetString($body)|ConvertFrom-Json -DateKind String
   Validate-ArtifactMetadata $m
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
# Actual first scoped push and exact source before even read/download.
$workspace=SafePath $env:GITHUB_WORKSPACE;$runner=SafePath $env:RUNNER_TEMP
Must ($env:GITHUB_ACTIONS-ceq 'true'-and$env:RUNNER_OS-ceq 'Windows'-and$env:GITHUB_REPOSITORY-ceq$repo-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REF-ceq$ref-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_WORKFLOW-ceq'Windows preview'-and (SafePath (Join-Path $PSScriptRoot '..\..\..'))-ceq$workspace) 'exact isolated first hosted artifact reuse only'
$ev=Child $env:GITHUB_EVENT_PATH $runner;$e=Get-Item -LiteralPath $ev
Must ($e.Length-gt0-and$e.Length-le1MB) 'exact bounded push event'
$push=[IO.File]::ReadAllText($ev,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -DateKind String
$head=(ReadGit @('rev-parse','HEAD'))-join '';Must ($head-ceq$env:GITHUB_SHA-and$push.repository.full_name-ceq$repo-and$push.ref-ceq$ref-and$push.before-ceq$parent-and$push.after-ceq$head-and$push.created-is [bool]-and !$push.created-and$push.deleted-is [bool]-and !$push.deleted-and$push.forced-is [bool]-and !$push.forced) 'exact nonforce first push'
$ps=@(ReadGit @('rev-list','--parents','-n','1','HEAD'))
Must ($ps.Count-eq1-and$ps[0]-ceq($head+' '+$parent)-and ((ReadGit @('rev-parse',($parent+'^{tree}')))-join '')-ceq$tree-and ((ReadGit @('rev-parse','HEAD:windows/src'))-join '')-ceq$winTree) 'exact sole product parent/tree'
$mp=Join-Path $PSScriptRoot 'source-pins.json';$pins=[IO.File]::ReadAllText($mp,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -AsHashtable -DateKind String
Must ($pins.schema-ceq 'weave-affected9-reuse-v54'-and$pins.parent-ceq$parent-and$pins.productTree-ceq$tree-and$pins.windowsTree-ceq$winTree-and$pins.pushRef-ceq$ref-and$pins.priorHead-ceq$oldHead-and$pins.priorRun-eq$oldRun-and$pins.ordinaryArtifactId-eq$artifact-and$pins.ordinaryArtifactSHA256-ceq$zipSha-and$pins.ordinaryManifestSHA256-ceq$manifestSha-and$pins.sdk-ceq$sdk) 'exact target source pin manifest'
$expected=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal);$null=$expected.Add('windows/tests/NativeBatch273QA/source-pins.json')
foreach($n in $pins.files.Keys){$p=Child (Join-Path $workspace $n) $workspace;Must ($expected.Add($n)-and(Get-Item -LiteralPath $p).Length-eq$pins.files[$n].bytes-and(SHA $p)-ceq$pins.files[$n].sha256) 'exact affected-only tracked input pin'}
$changed=@(ReadGit @('diff','--name-only',$parent,'HEAD'));Must ($changed.Count-eq$expected.Count-and @($changed|Where-Object {!$expected.Contains($_)}).Count-eq0) 'strict affected-only source change roster'
& git -C $workspace diff --quiet HEAD;Must ($LASTEXITCODE-eq0) 'tracked source drift before reuse'
$map=Read-PinnedManifest (Join-Path $PSScriptRoot 'prior-329-ordinary-before.json')
$dotnet=(Get-Command -Name dotnet -CommandType Application -ErrorAction Stop)[0];$rows=@(& $dotnet.Path --version);Must ($LASTEXITCODE-eq0-and$rows.Count-eq1-and$rows[0]-ceq$sdk) 'actual same exact prior .NET SDK'
$work=Child (Join-Path $runner ('weave-v54-reuse-'+[Guid]::NewGuid().ToString('N'))) $runner;New-Item -ItemType Directory -Path $work|Out-Null;$zip=Join-Path $work 'ordinary.zip'
$ordinary=Child (Join-Path $workspace 'windows/artifacts/x64') $workspace
try{
 try{Get-ArtifactZip $zip $env:GITHUB_TOKEN}finally{Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue}
 Expand-ExactOrdinary $zip $ordinary $map
 $runtime=Child (Join-Path $workspace 'windows/src/Weave.Windows/runtime/mihomo.exe') $workspace;Must (!(Test-Path -LiteralPath $runtime)) 'fresh generated runtime path'
 [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($runtime))|Out-Null
 Copy-Item -LiteralPath (Join-Path $ordinary 'runtime/mihomo.exe') -Destination $runtime
 Must ((SHA $runtime)-ceq$coreSha) 'actual reused pinned original core'
 $proof=[Text.UTF8Encoding]::new($false,$true)
 NewFile (Join-Path $runner 'weave-qa-278-ordinary-sdk-version.txt') ($proof.GetBytes($sdk))
 NewFile (Join-Path $runner 'weave-qa-278-ordinary-sdk-probe.json') ($proof.GetBytes($originalSdkProof))
 # Ordinary dependency restore only: original current project package versions,
 # no product build or test re-run. Original affected controller restores its
 # separately archived test-only source exclusively from this cache.
 $project=Join-Path $workspace 'windows/src/Weave.Windows.Core/Weave.Windows.Core.Tests/Weave.Windows.Core.Tests.csproj'
 & $dotnet.Path restore $project --disable-parallel
 Must ($LASTEXITCODE-eq0) 'actual ordinary dependency restore failed'
 & git -C $workspace diff --quiet HEAD;Must ($LASTEXITCODE-eq0) 'tracked source drift after reuse/restore'
 $out=Child (Join-Path $workspace 'windows/artifacts/prior-ordinary-reuse') $workspace
 New-Item -ItemType Directory -Path $out|Out-Null
 $receipt=[ordered]@{schema='weave-affected9-prior-ordinary-reuse-v54';head=$head;parent=$parent;priorRun=$oldRun;priorHead=$oldHead;priorArtifactId=$artifact;priorArtifactBytes=$bytes;priorArtifactSHA256=$zipSha;priorManifestSHA256=$manifestSha;ordinaryFiles=737;ordinaryTotalBytes=379724197;everyFileMatched=$true;priorSDK=$sdk;actualSDK=[string]$rows[0];coreSHA256=$coreSha;dependencyRestoreExit0=$true;trackedSourceUnchanged=$true;noOrdinaryBuildOrNative60=$true}
 NewFile (Join-Path $out 'reuse-receipt.json') ($proof.GetBytes(($receipt|ConvertTo-Json -Compress)))
}finally{
 # Exact task-owned downloaded ZIP, not ordinary payload used by original nine.
 if(Test-Path -LiteralPath $zip){[IO.File]::Delete((Child $zip $work))}
 if(Test-Path -LiteralPath $work){[IO.Directory]::Delete($work,$false)}
}
