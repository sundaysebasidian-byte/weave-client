# Exact first free hosted prepublication transport and runtime synthetic fixture.
[CmdletBinding()]
param([Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$ManifestSHA256)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$repo='sundaysebasidian-byte/weave-client';$parent='ab7c1bee2f9ea065c6e3b1b8f7d7e8c6b402640f';$tree='8fcca63f961482c84c32a3dcc20cb3c31aee066c';$winTree='f900ffc5c4dc9c3dce4feb0a65aaef1fbd16c41d'
$ref='refs/heads/windows/qa-signed-upgrade-0101-ab7c1be-original-k0';$oldRun=53064398231;$oldHead='ab7c1bee2f9ea065c6e3b1b8f7d7e8c6b402640f';$oldRef='windows/named-policy-013-0101'
$manifestSha='7c55afc125d2f78b8cff769e4540b1b8f784099dd6231f9bcb9e14bec61ae23b';$coreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
function Guard([bool]$ok,[string]$why){if(!$ok){throw $why}}
function Digest($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function ExactGit([string[]]$argv){$v=@(& git -C $workspace @argv);Guard ($LASTEXITCODE-eq0-and$v.Count-eq1-and$v[0]-cmatch '^[0-9a-f]{40}$') 'exact git identity';return [string]$v[0]}
function ReadyFile($f,[long]$bytes,[string]$sha){$x=Get-Item -LiteralPath $f -Force;Guard (!$x.PSIsContainer-and!($x.Attributes-band[IO.FileAttributes]::ReparsePoint)-and$x.Length-eq$bytes-and(Digest $f)-ceq$sha) 'exact bounded regular file'}
function Record($p,$v){Guard (!(Test-Path -LiteralPath $p)) 'fresh evidence only';$b=[Text.UTF8Encoding]::new($false).GetBytes(($v|ConvertTo-Json -Depth 16 -Compress));$f=[IO.File]::Open($p+'.pending',[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($b);$f.Flush($true)}finally{$f.Dispose()};[IO.File]::Move($p+'.pending',$p,$false)}
function MetaMatches($m,$pin){return (($m.id-is[long]-or$m.id-is[int])-and($m.size-is[long]-or$m.size-is[int])-and$m.id-eq$pin.id-and$m.name-ceq$pin.name-and$m.size-eq$pin.bytes-and$m.digest-ceq('sha256:'+$pin.sha256)-and$m.state-ceq'uploaded'-and$m.url-ceq("https://api.github.com/repos/$repo/releases/assets/"+$pin.id)-and$m.uploader.login-ceq'sundaysebasidian-byte')}
function AllowedRedirect([Uri]$u){return ($null-ne$u-and$u.IsAbsoluteUri-and$u.Scheme-ceq'https'-and$u.Port-eq443-and[string]::IsNullOrEmpty($u.UserInfo)-and$u.IdnHost-cin @('release-assets.githubusercontent.com','objects.githubusercontent.com')-and[string]::IsNullOrEmpty($u.Fragment))}
function AllowedTokenUri([Uri]$uri){return ($null-ne$uri-and$uri.IsAbsoluteUri-and$uri.Scheme-ceq'https'-and$uri.IdnHost-ceq'api.github.com'-and$uri.Port-eq443-and[string]::IsNullOrEmpty($uri.UserInfo)-and[string]::IsNullOrEmpty($uri.Query)-and[string]::IsNullOrEmpty($uri.Fragment)-and$uri.AbsolutePath-cin @('/repos/sundaysebasidian-byte/weave-client/releases/assets/981126127','/repos/sundaysebasidian-byte/weave-client/releases/assets/981126120','/repos/sundaysebasidian-byte/weave-client/releases/assets/980561341','/repos/sundaysebasidian-byte/weave-client/releases/506003689'))}
function SendExact($client,[Uri]$uri,$accept,[string]$bearer,$cts){
 if($bearer){Guard (AllowedTokenUri $uri) 'no token may leave exact three asset and one private draft metadata GET path'}
 $req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$uri)
 try{$req.Headers.UserAgent.ParseAdd('Weave-SignedUpgrade-Exact/1.0');$req.Headers.Accept.ParseAdd($accept);if($bearer){$req.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$bearer)};return $client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}
}
function BoundedBody($res,[long]$limit,$cts){
 Guard ($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-le$limit) 'bounded metadata bytes'
 $s=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$m=[IO.MemoryStream]::new()
 try{$b=[byte[]]::new(4096);do{$n=$s.ReadAsync($b,0,$b.Length,$cts.Token).GetAwaiter().GetResult();Guard ($m.Length+$n-le$limit) 'metadata byte cap';if($n){$m.Write($b,0,$n)}}while($n);return ,$m.ToArray()}finally{$s.Dispose();$m.Dispose()}
}
# Distinguish proven anonymous denial from an actual provider rate limit. Generic 403 never passes.
function PrivacyClassification([int]$status,[bool]$noRedirect,[string]$remaining,[bool]$retryAfter,[string]$message){
 if($status-eq404-and$noRedirect){return 'not-found'}
 if(($status-eq403-or$status-eq429)-and$noRedirect-and($remaining-ceq'0'-or$retryAfter)-and$message-match'(?i)rate limit'){return 'rate-limited'}
 return 'hold'
}
function ReadExactPrivateDraft($client,$manifest,$cts,[string]$token){
 $uri=[Uri]("https://api.github.com/repos/$repo/releases/"+$manifest.draftId)
 $res=SendExact $client $uri 'application/vnd.github+json' $token $cts
 try{
  Guard ([int]$res.StatusCode-eq200-and$null-eq$res.Headers.Location) 'actual authenticated draft metadata inaccessible'
  $raw=BoundedBody $res 131072 $cts;$d=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String
  Guard ($d.id-eq506003689-and$d.tag_name-ceq'windows-v0.5.13'-and$d.target_commitish-ceq$parent-and$d.draft-is[bool]-and$d.draft-and$d.prerelease-is[bool]-and!$d.prerelease-and$null-eq$d.published_at-and$d.author.login-ceq'sundaysebasidian-byte'-and@($d.assets).Count-eq2) 'exact current private draft, unpublished'
  $exe=@($d.assets|Where-Object{$_.id-eq$manifest.assets.installer.id});$feed=@($d.assets|Where-Object{$_.id-eq$manifest.assets.feed.id})
  Guard ($exe.Count-eq1-and$feed.Count-eq1-and(MetaMatches $exe[0] $manifest.assets.installer)-and(MetaMatches $feed[0] $manifest.assets.feed)) 'exact currently private two signed assets'
  $script:transport.Add([ordered]@{item='draft';phase='authenticated-private-metadata';status=200;noRedirect=$true;draft=$true;published=$false;releaseId=$d.id;target=$d.target_commitish;installerId=$exe[0].id;feedId=$feed[0].id})
 }finally{$res.Dispose()}
}
function AnonymousPrivacy($client,[string]$label,[Uri]$api,[string]$accept,[Uri]$canonical,$cts){
 $res=SendExact $client $api $accept '' $cts
 try{
  $status=[int]$res.StatusCode;$none=$null-eq$res.Headers.Location
  $remaining=if($res.Headers.Contains('X-RateLimit-Remaining')){@($res.Headers.GetValues('X-RateLimit-Remaining'))-join ','}else{''}
  $retryAfter=$null-ne$res.Headers.RetryAfter;$message=''
  if($status-eq403-or$status-eq429){try{$data=BoundedBody $res 16384 $cts;$o=[Text.UTF8Encoding]::new($false,$true).GetString($data)|ConvertFrom-Json -DateKind String;$message=[string]$o.message}catch{$message=''}}
  $classification=PrivacyClassification $status $none $remaining $retryAfter $message
  $script:transport.Add([ordered]@{item=$label;phase='anonymous-api';status=$status;noRedirect=$none;classification=$classification;remainingZero=($remaining-ceq'0');retryAfter=$retryAfter;rateMessage=($message-match'(?i)rate limit')})
  Guard ($classification-cin@('not-found','rate-limited')) 'anonymous API generic failure is not privacy proof'
 }finally{$res.Dispose()}
 Guard ($canonical.Scheme-ceq'https'-and$canonical.IdnHost-ceq'github.com'-and$canonical.Port-eq443-and[string]::IsNullOrEmpty($canonical.UserInfo)-and[string]::IsNullOrEmpty($canonical.Query)-and[string]::IsNullOrEmpty($canonical.Fragment)) 'fixed no-credential public canonical URI'
 $web=SendExact $client $canonical '*/*' '' $cts
 try{$code=[int]$web.StatusCode;$noRedirect=$null-eq$web.Headers.Location;$script:transport.Add([ordered]@{item=$label;phase='anonymous-canonical-web';status=$code;noRedirect=$noRedirect});Guard ($code-eq404-and$noRedirect) 'actual anonymous canonical release/asset must be 404, never visible'}finally{$web.Dispose()}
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
Guard ($m.schema-ceq'weave-windows-signed-upgrade-admission-v1'-and$m.parent-ceq$parent-and$m.productTree-ceq$tree-and$m.ref-ceq$ref-and$m.draftId-eq506003689-and$m.sourceFiles.Count-eq15-and$m.candidate.sha256-ceq'9e3f196a303dd7b7f90bbde735152d246307c01a5a00c0c67f2bf82d77da790f') 'exact scope manifest'
$expected=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
$prefix='windows/tests/SignedUpgrade052QA/';$null=$expected.Add('.github/workflows/windows-signed-upgrade-qa.yml');$null=$expected.Add($prefix+'admission-manifest.json')
foreach($n in $m.sourceFiles.Keys){Guard ($n-cmatch'^[A-Za-z0-9_.-]+$'-and$expected.Add($prefix+$n)) 'exact independent source roster';$p=Join-Path $PSScriptRoot $n;ReadyFile $p $m.sourceFiles[$n].bytes $m.sourceFiles[$n].sha256;Guard ((ExactGit @('hash-object','--no-filters',$p))-ceq(ExactGit @('rev-parse',('HEAD:'+$prefix+$n)))) 'tracked QA source exact'}
# Actual .53 ordinary workflow_dispatch checked out exact shipping, not a PR virtual merge.
$buildProof=[IO.File]::ReadAllText((Join-Path $PSScriptRoot 'signed-installer-build-provenance.json'))|ConvertFrom-Json -DateKind String
Guard ($m.candidate.buildCommit-ceq$parent-and$m.candidate.buildTree-ceq$tree-and$buildProof.officialOrdinaryRun-eq53064398231-and$buildProof.officialJob-eq164316806038-and$buildProof.shipping-ceq$parent-and$buildProof.event-ceq'workflow_dispatch'-and$buildProof.officialCheckoutSHA-ceq$parent-and$buildProof.exactTree-ceq$tree-and$buildProof.checkoutTree-ceq$tree-and$buildProof.ordinaryTreeExact-is[bool]-and$buildProof.ordinaryTreeExact-and$buildProof.actualOrdinaryAllStepsSuccessful-is[bool]-and$buildProof.actualOrdinaryAllStepsSuccessful-and$buildProof.installerArtifactId-eq18372450236-and$buildProof.installerUnsignedSHA256-ceq$m.candidate.unsignedBuildSha256-and$buildProof.checkoutLines.Count-eq2) 'exact original direct signed installer build provenance'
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
 $phase='exact-pinned-ordinary-manifest';$map=Read-PinnedManifest (Join-Path $PSScriptRoot 'prior-ordinary-manifest.json')
 $phase='local-account-parameter-preflight'
 $cmd=Get-Command New-LocalUser -CommandType Cmdlet -ErrorAction Stop
 foreach($row in @(@('Name','WeaveUpgrade00000000',20),@('Name','Weave000000000000',20),@('Description','Disposable signed Weave upgrade acceptance',48),@('Description','Weave isolated first-launch QA',48))){
  $parameter=$cmd.Parameters[$row[0]];Guard ($null-ne$parameter-and$row[1].Length-le$row[2]) 'exact synthetic local account input length'
  foreach($validator in @($parameter.Attributes|Where-Object{$_-is[Management.Automation.ValidateLengthAttribute]})){Guard ($row[1].Length-ge$validator.MinLength-and$row[1].Length-le$validator.MaxLength) 'actual cmdlet local account bounds'}
 }
 $token=$env:GITHUB_TOKEN;Guard ($token-is[string]-and$token.Length-gt0-and$token.Length-le1024) 'ephemeral same-repo read credential required'
 $phase='draft-current-private-metadata';ReadExactPrivateDraft $client $m $cts $token
 $phase='draft-anonymous';AnonymousPrivacy $client 'draft' ([Uri]("https://api.github.com/repos/$repo/releases/"+$m.draftId)) 'application/vnd.github+json' ([Uri]'https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.13') $cts
 foreach($pair in @(@('installer',$m.assets.installer),@('feed',$m.assets.feed))){$phase=$pair[0]+'-anonymous';AnonymousPrivacy $client $pair[0] ([Uri]("https://api.github.com/repos/$repo/releases/assets/"+$pair[1].id)) 'application/octet-stream' ([Uri]("https://github.com/sundaysebasidian-byte/weave-client/releases/download/windows-v0.5.13/"+$pair[1].name)) $cts}
 AcquireRelease $client $m.assets.installer (Child (Join-Path $input $m.candidate.file) $input) $cts $token 'candidate-installer'
 AcquireRelease $client $m.assets.feed (Child (Join-Path $input $m.candidate.feedFile) $input) $cts $token 'candidate-feed'
 AcquireRelease $client $m.assets.old (Child (Join-Path $input 'Weave-Windows-0.5.12-x64-Setup.exe') $input) $cts $token 'public-old-installer'
 foreach($n in @('old-stable.txt','deployed-K0.der')){[IO.File]::Copy((Join-Path $PSScriptRoot $n),(Child (Join-Path $input $n) $input),$false)}
 $phase='exact-prior-ordinary-payload';$ordinaryZip=Child (Join-Path $input 'ordinary.zip') $input
 try{Get-ArtifactZip $ordinaryZip $token 18371755551 175113767 '674170d84b82c320e81a99210d4f9862f72d6ddde7fd5806d31a46d725620125' 'Weave-Windows-x64-test';$phase='exact-prior-ordinary-extract';Expand-ExactOrdinary $ordinaryZip (Child (Join-Path $workspace 'windows/artifacts/x64') $workspace) $map;$payload=$true}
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
 Guard ((Get-AuthenticodeSignature -LiteralPath $fixture).Status.ToString()-ceq'NotSigned'-and[Diagnostics.FileVersionInfo]::GetVersionInfo($fixture).ProductVersion.TrimEnd([char]0x20)-ceq'0.5.13') 'explicitly unsigned isolated synthetic fixture only'
 $compiled=$true
 $phase='derived-intake';$sourcePins=[ordered]@{};foreach($n in @('Verify-SignedReleaseInputs.ps1','Test-SignedReleaseUpgrade.ps1','Probe-ReleaseGui.ps1','verify_release_feed.py','verify_signed_upgrade_raw.py','Invoke-FirstLaunchDogfood013.ps1','Test-FirstLaunchDogfood013.ps1','verify-dogfood013.py','Test-NamedGroupInstalled013.ps1')){$sourcePins[$n]=$m.sourceFiles[$n].sha256}
 $derived=[ordered]@{schema='weave-signed-upgrade-intake-v1';repository=$repo;productCommit=$parent;productTree=$tree;qaRef=$ref;version='0.5.13';candidate=$m.candidate;failureFixture=[ordered]@{file='Weave-Windows-synthetic-failure-test.exe';bytes=$fixtureBytes;sha256=$fixtureSHA;productCommit=$parent;syntheticOnly=$true};sourcePins=$sourcePins}
 Record (Join-Path $input 'intake.json') $derived;[IO.File]::Copy((Join-Path $input 'intake.json'),(Join-Path $out 'intake.json'),$false);$inputSHA=Digest (Join-Path $input 'intake.json')
 Record (Join-Path $out 'fixture-recipe.json') ([ordered]@{schema='weave-synthetic-installer-recipe-v1';shipping=$parent;priorArtifactId=18371755551;priorArtifactSHA256='674170d84b82c320e81a99210d4f9862f72d6ddde7fd5806d31a46d725620125';payloadFiles=745;payloadManifestSHA256=$manifestSha;setupHelperSHA256=$setupSHA;recipeGit=$m.productBlobs['windows/installer.iss'];compiler='Inno Setup 6.7.1';define='SyntheticServiceFailure=1';fixtureBytes=$fixtureBytes;fixtureSHA256=$fixtureSHA;intakeSHA256=$inputSHA;unsigned=$true})
 & git -C $workspace diff --quiet HEAD;Guard ($LASTEXITCODE-eq0) 'tracked shipping unchanged'
 $phase='complete';$ok=$true
}catch{$errorHResult=[int]$_.Exception.HResult;throw ('Signed upgrade intake HOLD at '+$phase+' HRESULT '+$errorHResult)}
finally{
 $token=$null;Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue;$cts.Dispose();$client.Dispose();$handler.Dispose()
 Record (Join-Path $out 'transport-receipt.json') ([ordered]@{schema='weave-signed-upgrade-transport-v1';head=$head;run=$env:GITHUB_RUN_ID;manifestSHA256=$ManifestSHA256;draftId=$m.draftId;phase=$phase;allPassed=$ok;errorHResult=$errorHResult;observed=$transport.ToArray();exactPriorPayload=$payload;syntheticCompiled=$compiled;fixtureBytes=$fixtureBytes;fixtureSHA256=$fixtureSHA;intakeSHA256=$inputSHA;noKeyAccess=$true;noTrustChange=$true;noPublicPublish=$true})
}
Guard $ok 'exact hosted private input gate HOLD'
