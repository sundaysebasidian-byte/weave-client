# Exact first free hosted prepublication transport and runtime synthetic fixture.
[CmdletBinding()]
param([Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$ManifestSHA256)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$repo='sundaysebasidian-byte/weave-client';$parent='6623131d779cbb663ff21cc5066606c47d0126f9';$tree='0098c6a1fa153145435b9247b761c4f14bc529f3';$winTree='9f8eee82c86247deaa55b951652c99d30bf6f0f2'
$ref='refs/heads/windows/qa-signed-upgrade-1230-6623131-v6-preserve-native-alias';$oldRun=52696590482;$oldHead='9800765c585b5944451f790506cbc2bec50f62a8';$oldRef='windows/qa-279-native60-1230-6623131-v53-native-root-corrections'
$manifestSha='ae57bcb102ab3dfe8c4c5122f9f4b3f1f13ca5165b01f0e185098e5739b4437d';$coreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
function Guard([bool]$ok,[string]$why){if(!$ok){throw $why}}
function Digest($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function ExactGit([string[]]$argv){$v=@(& git -C $workspace @argv);Guard ($LASTEXITCODE-eq0-and$v.Count-eq1-and$v[0]-cmatch '^[0-9a-f]{40}$') 'exact git identity';return [string]$v[0]}
function ReadyFile($f,[long]$bytes,[string]$sha){$x=Get-Item -LiteralPath $f -Force;Guard (!$x.PSIsContainer-and!($x.Attributes-band[IO.FileAttributes]::ReparsePoint)-and$x.Length-eq$bytes-and(Digest $f)-ceq$sha) 'exact bounded regular file'}
function Record($p,$v){Guard (!(Test-Path -LiteralPath $p)) 'fresh evidence only';$b=[Text.UTF8Encoding]::new($false).GetBytes(($v|ConvertTo-Json -Depth 16 -Compress));$f=[IO.File]::Open($p+'.pending',[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($b);$f.Flush($true)}finally{$f.Dispose()};[IO.File]::Move($p+'.pending',$p,$false)}
function MetaMatches($m,$pin){return (($m.id-is[long]-or$m.id-is[int])-and($m.size-is[long]-or$m.size-is[int])-and$m.id-eq$pin.id-and$m.name-ceq$pin.name-and$m.size-eq$pin.bytes-and$m.digest-ceq('sha256:'+$pin.sha256)-and$m.state-ceq'uploaded'-and$m.url-ceq("https://api.github.com/repos/$repo/releases/assets/"+$pin.id)-and$m.uploader.login-ceq'sundaysebasidian-byte')}
function AllowedRedirect([Uri]$u){return ($null-ne$u-and$u.IsAbsoluteUri-and$u.Scheme-ceq'https'-and$u.Port-eq443-and[string]::IsNullOrEmpty($u.UserInfo)-and$u.IdnHost-cin @('release-assets.githubusercontent.com','objects.githubusercontent.com')-and[string]::IsNullOrEmpty($u.Fragment))}
function AllowedTokenUri([Uri]$uri){return ($null-ne$uri-and$uri.IsAbsoluteUri-and$uri.Scheme-ceq'https'-and$uri.IdnHost-ceq'api.github.com'-and$uri.Port-eq443-and[string]::IsNullOrEmpty($uri.UserInfo)-and[string]::IsNullOrEmpty($uri.Query)-and[string]::IsNullOrEmpty($uri.Fragment)-and$uri.AbsolutePath-cin @('/repos/sundaysebasidian-byte/weave-client/releases/assets/970978947','/repos/sundaysebasidian-byte/weave-client/releases/assets/970978948','/repos/sundaysebasidian-byte/weave-client/releases/assets/838915492'))}
function SendExact($client,[Uri]$uri,$accept,[string]$bearer,$cts){
 if($bearer){Guard (AllowedTokenUri $uri) 'no token may leave fixed three GitHub release asset GET paths'}
 $req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$uri)
 try{$req.Headers.UserAgent.ParseAdd('Weave-SignedUpgrade-Exact/1.0');$req.Headers.Accept.ParseAdd($accept);if($bearer){$req.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$bearer)};return $client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}
}
function BoundedBody($res,[long]$limit,$cts){
 Guard ($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-le$limit) 'bounded metadata bytes'
 $s=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$m=[IO.MemoryStream]::new()
 try{$b=[byte[]]::new(4096);do{$n=$s.ReadAsync($b,0,$b.Length,$cts.Token).GetAwaiter().GetResult();Guard ($m.Length+$n-le$limit) 'metadata byte cap';if($n){$m.Write($b,0,$n)}}while($n);return ,$m.ToArray()}finally{$s.Dispose();$m.Dispose()}
}
function Anonymous404($client,[string]$label,[Uri]$uri,[string]$accept,$cts){
 $res=SendExact $client $uri $accept '' $cts
 try{$status=[int]$res.StatusCode;$none=$null-eq$res.Headers.Location;$script:transport.Add([ordered]@{item=$label;phase='anonymous';status=$status;noRedirect=$none});Guard ($status-eq404-and$none) 'draft privacy not proven'}finally{$res.Dispose()}
}
function AcquireRelease($client,$pin,$dest,$cts,[string]$token,[string]$label){
 $api=[Uri]("https://api.github.com/repos/$repo/releases/assets/"+$pin.id)
 $script:phase=$label+'-metadata';$res=SendExact $client $api 'application/vnd.github+json' $token $cts
 try{$code=[int]$res.StatusCode;$script:transport.Add([ordered]@{item=$label;phase='metadata';status=$code;noRedirect=($null-eq$res.Headers.Location)});Guard ($code-eq200-and$null-eq$res.Headers.Location) 'read-only exact release asset metadata not accessible';$raw=BoundedBody $res 65536 $cts;$m=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String;Guard (MetaMatches $m $pin) 'exact metadata mismatch'}finally{$res.Dispose()}
 $script:phase=$label+'-binary';$res=SendExact $client $api 'application/octet-stream' $token $cts
 try{
  $code=[int]$res.StatusCode;$script:transport.Add([ordered]@{item=$label;phase='binary';status=$code;noRedirect=($null-eq$res.Headers.Location)})
  if($code-eq302){$location=$res.Headers.Location;Guard (AllowedRedirect $location) 'unexpected release binary redirect';$res.Dispose();$res=$null
   # Absolutely no Authorization and no automatic redirect for storage.
   $res=SendExact $client $location 'application/octet-stream' '' $cts
   $script:transport.Add([ordered]@{item=$label;phase='storage';status=[int]$res.StatusCode;noRedirect=($null-eq$res.Headers.Location)})
  }
  Guard ([int]$res.StatusCode-eq200-and$null-eq$res.Headers.Location-and($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-eq$pin.bytes)) 'exact signed input transport status or size'
  $s=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$f=[IO.File]::Open($dest,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  try{$b=[byte[]]::new(65536);[long]$n=0;do{$r=$s.ReadAsync($b,0,$b.Length,$cts.Token).GetAwaiter().GetResult();$n+=$r;Guard ($n-le$pin.bytes) 'release byte cap';if($r){$f.Write($b,0,$r)}}while($r);Guard ($n-eq$pin.bytes) 'complete release byte count';$f.Flush($true)}finally{$f.Dispose();$s.Dispose()}
  ReadyFile $dest $pin.bytes $pin.sha256
  $script:transport.Add([ordered]@{item=$label;phase='verified';status=200;bytes=$pin.bytes;sha256=$pin.sha256})
 }finally{if($res){$res.Dispose()}}
}
# Immutable source manifest and actual event binding before dot-sourcing any reused function or reading external bytes.
Guard ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REPOSITORY-ceq$repo-and$env:GITHUB_REF-ceq$ref-and$env:GITHUB_WORKFLOW-ceq'Windows signed upgrade prepublication' -and$env:GITHUB_JOB-ceq'signed_upgrade') 'exact first disposable hosted job'
$workspace=[IO.Path]::GetFullPath($env:GITHUB_WORKSPACE);$runner=[IO.Path]::GetFullPath($env:RUNNER_TEMP)
$head=ExactGit @('rev-parse','HEAD');$parents=@(& git -C $workspace cat-file -p HEAD|Where-Object{$_-clike 'parent *'});Guard ($head-ceq$env:GITHUB_SHA-and$parents.Count-eq1-and$parents[0]-ceq('parent '+$parent)-and(ExactGit @('rev-parse',($parent+'^{tree}')))-ceq$tree-and(ExactGit @('rev-parse','HEAD:windows/src'))-ceq$winTree) 'exact sole shipping parent'
$event=[IO.File]::ReadAllText($env:GITHUB_EVENT_PATH)|ConvertFrom-Json -DateKind String
Guard ($event.repository.full_name-ceq$repo-and$event.repository.id-eq1335945585-and$event.ref-ceq$ref-and$event.before-ceq$parent-and$event.after-ceq$head-and$event.created-is[bool]-and!$event.created-and$event.deleted-is[bool]-and!$event.deleted-and$event.forced-is[bool]-and!$event.forced) 'exact first nonforce push'
$mp=Join-Path $PSScriptRoot 'admission-manifest.json';Guard ((Digest $mp)-ceq$ManifestSHA256) 'exact trusted immutable admission manifest'
$m=[IO.File]::ReadAllText($mp)|ConvertFrom-Json -AsHashtable -DateKind String
Guard ($m.schema-ceq'weave-windows-signed-upgrade-admission-v1'-and$m.parent-ceq$parent-and$m.productTree-ceq$tree-and$m.ref-ceq$ref-and$m.draftId-eq503760726-and$m.sourceFiles.Count-eq11-and$m.candidate.sha256-ceq'dfc8137007221c4d6367c36ea01ba9e88420f1c3eda48a62ff2db70c8c40b7d2') 'exact scope manifest'
$expected=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
$prefix='windows/tests/SignedUpgrade052QA/';$null=$expected.Add('.github/workflows/windows-signed-upgrade-qa.yml');$null=$expected.Add($prefix+'admission-manifest.json')
foreach($n in $m.sourceFiles.Keys){Guard ($n-cmatch'^[A-Za-z0-9_.-]+$'-and$expected.Add($prefix+$n)) 'exact independent source roster';$p=Join-Path $PSScriptRoot $n;ReadyFile $p $m.sourceFiles[$n].bytes $m.sourceFiles[$n].sha256;Guard ((ExactGit @('hash-object','--no-filters',$p))-ceq(ExactGit @('rev-parse',('HEAD:'+$prefix+$n)))) 'tracked QA source exact'}
# The immutable installer was built on the officially verified PR virtual merge, not the PR head string. The two exact trees are identical.
$buildProof=[IO.File]::ReadAllText((Join-Path $PSScriptRoot 'signed-installer-build-provenance.json'))|ConvertFrom-Json -DateKind String
Guard ($m.candidate.buildCommit-ceq'0052335cb9bb85616fb674024d5faad17fbff715'-and$m.candidate.buildTree-ceq$tree-and$buildProof.officialOrdinaryRun-eq52662325365-and$buildProof.officialJob-eq162973453326-and$buildProof.shipping-ceq$parent-and$buildProof.base-ceq'cef701e965ff57d5a6eb2690bfa2d7fc9156d826'-and$buildProof.officialVirtualMergeSHA-ceq$m.candidate.buildCommit-and$buildProof.exactTree-ceq$tree-and$buildProof.virtualTree-ceq$tree-and@($buildProof.virtualParents).Count-eq2-and$buildProof.virtualParents[0]-ceq$buildProof.base-and$buildProof.virtualParents[1]-ceq$parent-and$buildProof.ordinaryTreeExact-is[bool]-and$buildProof.ordinaryTreeExact-and@($buildProof.zeroFileCompare.files).Count-eq0-and$buildProof.zeroFileCompare.base-ceq$parent-and$buildProof.zeroFileCompare.head-ceq$m.candidate.buildCommit-and$buildProof.zeroFileCompare.ahead_by-eq1-and$buildProof.zeroFileCompare.behind_by-eq0) 'exact original signed installer build provenance'
foreach($n in $m.productBlobs.Keys){$p=Join-Path $workspace $n;Guard ((ExactGit @('hash-object','--no-filters',$p))-ceq$m.productBlobs[$n]-and(ExactGit @('rev-parse',($parent+':'+$n)))-ceq$m.productBlobs[$n]) 'exact unchanged shipping source'}
$changed=@(& git -C $workspace diff --name-only $parent HEAD);Guard ($LASTEXITCODE-eq0-and$changed.Count-eq$expected.Count-and@($changed|Where-Object{!$expected.Contains($_)}).Count-eq0) 'only approved QA paths'
& git -C $workspace diff --quiet HEAD;Guard ($LASTEXITCODE-eq0) 'tracked checkout clean'
. (Join-Path $PSScriptRoot 'ExactPriorArtifactFunctions.ps1')
$input=Child (Join-Path $runner 'weave-signed-upgrade-input') $runner;$out=Child (Join-Path $workspace 'windows/artifacts/signed-upgrade-admission') $workspace
Guard (!(Test-Path -LiteralPath $input)-and!(Test-Path -LiteralPath $out)) 'fresh isolated intake/evidence only'
New-Item -ItemType Directory -Path $input,$out|Out-Null
$transport=[Collections.Generic.List[object]]::new();$phase='start';$ok=$false;$errorHResult=0;$fixture=$null;$fixtureBytes=$null;$fixtureSHA=$null;$compiled=$false;$payload=$false;$inputSHA=$null
$handler=[Net.Http.HttpClientHandler]::new();$handler.AllowAutoRedirect=$false;$handler.UseCookies=$false;$handler.UseDefaultCredentials=$false;$client=[Net.Http.HttpClient]::new($handler);$cts=[Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(240))
try{
 $token=$env:GITHUB_TOKEN;Guard ($token-is[string]-and$token.Length-gt0-and$token.Length-le1024) 'ephemeral same-repo read credential required'
 $phase='draft-anonymous';Anonymous404 $client 'draft' ([Uri]("https://api.github.com/repos/$repo/releases/"+$m.draftId)) 'application/vnd.github+json' $cts
 foreach($pair in @(@('installer',$m.assets.installer),@('feed',$m.assets.feed))){Anonymous404 $client $pair[0] ([Uri]("https://api.github.com/repos/$repo/releases/assets/"+$pair[1].id)) 'application/octet-stream' $cts}
 AcquireRelease $client $m.assets.installer (Child (Join-Path $input $m.candidate.file) $input) $cts $token 'candidate-installer'
 AcquireRelease $client $m.assets.feed (Child (Join-Path $input $m.candidate.feedFile) $input) $cts $token 'candidate-feed'
 AcquireRelease $client $m.assets.old (Child (Join-Path $input 'Weave-Windows-0.5.1-x64-Setup.exe') $input) $cts $token 'public-old-installer'
 foreach($n in @('old-stable.txt','deployed-K0.der')){[IO.File]::Copy((Join-Path $PSScriptRoot $n),(Child (Join-Path $input $n) $input),$false)}
 $phase='exact-prior-ordinary-payload';$ordinaryZip=Child (Join-Path $input 'ordinary.zip') $input
 try{Get-ArtifactZip $ordinaryZip $token 18218827178 154822648 '0d5ded455ceeed3d0f9cabc916331e5fce7ae018aa06638d9916f07a28188ab6' 'Weave-Windows-x64-test';$map=Read-PinnedManifest (Join-Path $PSScriptRoot 'prior-ordinary-manifest.json');Expand-ExactOrdinary $ordinaryZip (Child (Join-Path $workspace 'windows/artifacts/x64') $workspace) $map;$payload=$true}
 finally{if(Test-Path -LiteralPath $ordinaryZip){[IO.File]::Delete($ordinaryZip)}}
 # Auth bearer is absent before any compiler or application starts.
 $token=$null;Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue
 $phase='native-setup-helper';& (Join-Path $workspace 'windows/setup/Build-Setup.ps1')|Out-Host
 $setup=Child (Join-Path $workspace 'windows/artifacts/setup/Weave.Setup.exe') $workspace;Guard (Test-Path -LiteralPath $setup -PathType Leaf) 'actual fresh native setup helper'
 $setupSHA=Digest $setup
 $phase='synthetic-fixture-compile';$compiler=Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6/ISCC.exe';Guard (Test-Path -LiteralPath $compiler -PathType Leaf) 'existing hosted Inno Setup compiler unavailable'
 $fixtureSource=Child (Join-Path $workspace 'windows/artifacts/installer/Weave-Windows-synthetic-failure-test.exe') $workspace;Guard (!(Test-Path -LiteralPath $fixtureSource)) 'fresh fixture build only'
 $log=Join-Path $out 'synthetic-compile.log';& $compiler "/DBuildId=$parent" '/DSyntheticServiceFailure=1' (Join-Path $workspace 'windows/installer.iss') 2>&1|Tee-Object -FilePath $log|Out-Host
 Guard ($LASTEXITCODE-eq0-and(Test-Path -LiteralPath $fixtureSource -PathType Leaf)-and(Select-String -LiteralPath $log -SimpleMatch 'Compiler engine version: Inno Setup 6.7.1' -Quiet)) 'actual original Inno 6.7.1 synthetic fixture compile'
 $fixture=Child (Join-Path $input 'Weave-Windows-synthetic-failure-test.exe') $input
 [IO.File]::Copy($fixtureSource,$fixture,$false);$fixtureBytes=(Get-Item -LiteralPath $fixture).Length;$fixtureSHA=Digest $fixture;ReadyFile $fixtureSource $fixtureBytes $fixtureSHA
 Guard ((Get-AuthenticodeSignature -LiteralPath $fixture).Status.ToString()-ceq'NotSigned'-and[Diagnostics.FileVersionInfo]::GetVersionInfo($fixture).ProductVersion.TrimEnd([char]0x20)-ceq'0.5.2') 'explicitly unsigned isolated synthetic fixture only'
 $compiled=$true
 $phase='derived-intake';$sourcePins=[ordered]@{};foreach($n in @('Verify-SignedReleaseInputs.ps1','Test-SignedReleaseUpgrade.ps1','Probe-ReleaseGui.ps1','verify_release_feed.py','verify_signed_upgrade_raw.py')){$sourcePins[$n]=$m.sourceFiles[$n].sha256}
 $derived=[ordered]@{schema='weave-signed-upgrade-intake-v1';repository=$repo;productCommit=$parent;productTree=$tree;qaRef=$ref;version='0.5.2';candidate=$m.candidate;failureFixture=[ordered]@{file='Weave-Windows-synthetic-failure-test.exe';bytes=$fixtureBytes;sha256=$fixtureSHA;productCommit=$parent;syntheticOnly=$true};sourcePins=$sourcePins}
 Record (Join-Path $input 'intake.json') $derived;[IO.File]::Copy((Join-Path $input 'intake.json'),(Join-Path $out 'intake.json'),$false);$inputSHA=Digest (Join-Path $input 'intake.json')
 Record (Join-Path $out 'fixture-recipe.json') ([ordered]@{schema='weave-synthetic-installer-recipe-v1';shipping=$parent;priorArtifactId=18218827178;priorArtifactSHA256='0d5ded455ceeed3d0f9cabc916331e5fce7ae018aa06638d9916f07a28188ab6';payloadFiles=737;payloadManifestSHA256=$manifestSha;setupHelperSHA256=$setupSHA;recipeGit=$m.productBlobs['windows/installer.iss'];compiler='Inno Setup 6.7.1';define='SyntheticServiceFailure=1';fixtureBytes=$fixtureBytes;fixtureSHA256=$fixtureSHA;intakeSHA256=$inputSHA;unsigned=$true})
 & git -C $workspace diff --quiet HEAD;Guard ($LASTEXITCODE-eq0) 'tracked shipping unchanged'
 $phase='complete';$ok=$true
}catch{$errorHResult=[int]$_.Exception.HResult;throw ('Signed upgrade intake HOLD at '+$phase+' HRESULT '+$errorHResult)}
finally{
 $token=$null;Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue;$cts.Dispose();$client.Dispose();$handler.Dispose()
 Record (Join-Path $out 'transport-receipt.json') ([ordered]@{schema='weave-signed-upgrade-transport-v1';head=$head;run=$env:GITHUB_RUN_ID;manifestSHA256=$ManifestSHA256;draftId=$m.draftId;phase=$phase;allPassed=$ok;errorHResult=$errorHResult;observed=$transport.ToArray();exactPriorPayload=$payload;syntheticCompiled=$compiled;fixtureBytes=$fixtureBytes;fixtureSHA256=$fixtureSHA;intakeSHA256=$inputSHA;noKeyAccess=$true;noTrustChange=$true;noPublicPublish=$true})
}
Guard $ok 'exact hosted private input gate HOLD'
