# Exact one-shot signed dogfood continuation; prior migration verified separately.
param([Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$ManifestSHA256)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$repo='sundaysebasidian-byte/weave-client';$parent='6050d85bdfb6bbf6fed9044dad9484f16efadcd6';$tree='5cb135c261f32138bd52598eacb68c80c0667856';$ref='refs/heads/windows/qa-signed-dogfood-0101-6050d85-r4'
$oldRun=53038271390;$oldHead='8d41fe576ee88147bd724df7880227d9cc310e94';$oldRef='windows/qa-signed-upgrade-0101-6050d85-original-k0-r3'
. (Join-Path $PSScriptRoot 'ExactPrivateTransport.ps1')
. (Join-Path $PSScriptRoot 'ExactPriorArtifactFunctions.ps1')
Guard ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REPOSITORY-ceq$repo-and$env:GITHUB_REF-ceq$ref-and$env:GITHUB_WORKFLOW-ceq'Windows signed installed dogfood' -and$env:GITHUB_JOB-ceq'dogfood') 'exact first disposable hosted job'
$workspace=SafePath $env:GITHUB_WORKSPACE;$runner=SafePath $env:RUNNER_TEMP
$head=ExactGit @('rev-parse','HEAD');$parents=@(& git -C $workspace cat-file -p HEAD|Where-Object{$_-clike 'parent *'})
Guard ($head-ceq$env:GITHUB_SHA-and$parents.Count-eq1-and$parents[0]-ceq('parent '+$parent)-and(ExactGit @('rev-parse',($parent+'^{tree}')))-ceq$tree-and(ExactGit @('rev-parse','HEAD:windows/src'))-ceq'ad85e2d8160c4b51e41e5c407c46986c802c06cc') 'exact sole unchanged shipping parent'
$event=[IO.File]::ReadAllText($env:GITHUB_EVENT_PATH)|ConvertFrom-Json -DateKind String
Guard ($event.repository.full_name-ceq$repo-and$event.repository.id-eq1335945585-and$event.ref-ceq$ref-and$event.before-ceq$parent-and$event.after-ceq$head-and$event.created-is[bool]-and!$event.created-and$event.deleted-is[bool]-and!$event.deleted-and$event.forced-is[bool]-and!$event.forced) 'exact first nonforce push'
$mp=Join-Path $PSScriptRoot 'admission.json';Guard ((Digest $mp)-ceq$ManifestSHA256) 'exact immutable admission'
$m=[IO.File]::ReadAllText($mp)|ConvertFrom-Json -AsHashtable -DateKind String
Guard ($m.schema-ceq'weave-windows-first-launch-dogfood-v1'-and$m.parent-ceq$parent-and$m.productTree-ceq$tree-and$m.ref-ceq$ref-and$m.draftId-eq505816233-and$m.sourceFiles.Count-eq9-and$m.prior.run-eq$oldRun-and$m.prior.head-ceq$oldHead-and$m.prior.headBranch-ceq$oldRef-and$m.prior.artifactId-eq18358824104-and$m.candidate.sha256-ceq'0404fee18469c3b58b79940fe65148bb907bee83746fc3928b31b1bd3f7f1852') 'exact domain and prior accepted migration'
$prefix='windows/tests/SignedDogfood011QA/';$expected=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal);$null=$expected.Add('.github/workflows/windows-signed-dogfood-qa.yml');$null=$expected.Add($prefix+'admission.json')
foreach($n in $m.sourceFiles.Keys){Guard ($n-cmatch'^[A-Za-z0-9_.-]+$'-and$expected.Add($prefix+$n)) 'exact source roster';$p=Join-Path $PSScriptRoot $n;ReadyFile $p $m.sourceFiles[$n].bytes $m.sourceFiles[$n].sha256;Guard ((ExactGit @('hash-object','--no-filters',$p))-ceq(ExactGit @('rev-parse',('HEAD:'+$prefix+$n)))) 'exact tracked source'}
$changed=@(& git -C $workspace diff --name-only $parent HEAD);Guard ($LASTEXITCODE-eq0-and$changed.Count-eq$expected.Count-and@($changed|Where-Object{!$expected.Contains($_)}).Count-eq0) 'only exact QA paths'
& git -C $workspace diff --quiet HEAD;Guard ($LASTEXITCODE-eq0) 'tracked checkout clean'
$input=Child (Join-Path $runner 'weave-signed-dogfood-input') $runner;$out=Child (Join-Path $workspace 'windows/artifacts/signed-dogfood-admission') $workspace
Guard (!(Test-Path -LiteralPath $input)-and!(Test-Path -LiteralPath $out)) 'fresh isolated intake only'
New-Item -ItemType Directory -Path $input,$out|Out-Null
$transport=[Collections.Generic.List[object]]::new();$phase='start';$ok=$false;$errorHResult=0;$priorVerified=$false
$handler=[Net.Http.HttpClientHandler]::new();$handler.AllowAutoRedirect=$false;$handler.UseCookies=$false;$handler.UseDefaultCredentials=$false;$client=[Net.Http.HttpClient]::new($handler);$cts=[Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(180))
try{
 $phase='exact-local-account-argument-preflight';$cmd=Get-Command New-LocalUser -CommandType Cmdlet -ErrorAction Stop;$d=@($cmd.Parameters['Description'].Attributes|Where-Object{$_-is[Management.Automation.ValidateLengthAttribute]});Guard ($d.Count-eq1-and$d[0].MaxLength-eq48-and'Weave isolated first-launch QA'.Length-le$d[0].MaxLength) 'exact host account bound'
 $token=$env:GITHUB_TOKEN;Guard ($token-is[string]-and$token.Length-gt0-and$token.Length-le1024) 'ephemeral exact scoped job credential'
 $phase='prior-native-artifact';$archive=Child (Join-Path $input 'prior.zip') $input
 Get-ArtifactZip $archive $token $m.prior.artifactId $m.prior.artifactBytes $m.prior.artifactSHA256 $m.prior.artifactName
 $z=[IO.Compression.ZipFile]::OpenRead($archive)
 try{
  Guard ($z.Entries.Count-eq45) 'exact accepted R3 raw roster'
  foreach($n in $m.prior.members.Keys){
   $entry=@($z.Entries|Where-Object{$_.FullName-ceq$n});$pin=$m.prior.members[$n]
   Guard ($entry.Count-eq1-and$entry[0].Length-eq$pin.bytes-and$pin.bytes-le131072) 'exact prior raw proof entry'
   $stream=$entry[0].Open();$mem=[IO.MemoryStream]::new();try{$stream.CopyTo($mem);$bytes=$mem.ToArray()}finally{$stream.Dispose();$mem.Dispose()}
   Guard ($bytes.Length-eq$pin.bytes-and[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()-ceq$pin.sha256) 'exact accepted prior proof digest'
   NewFile (Child (Join-Path $input ([IO.Path]::GetFileName($n))) $input) $bytes
  }
 }finally{$z.Dispose();[IO.File]::Delete($archive)}
 $strict=[IO.File]::ReadAllText((Join-Path $input 'strict-result.json'))|ConvertFrom-Json -DateKind String
 Guard ($strict.head-ceq$oldHead-and$strict.run-ceq[string]$oldRun-and$strict.newSignedInstallerSHA256-ceq$m.candidate.sha256-and$strict.oldFiles-eq745-and$strict.newFiles-eq745-and$strict.actualFourTransactions-is[bool]-and$strict.actualFourTransactions-and$strict.actualUninstallSecondPhaseRetired-is[bool]-and$strict.actualUninstallSecondPhaseRetired-and$strict.actualThreeOrdinaryGuiReopens-is[bool]-and$strict.actualThreeOrdinaryGuiReopens-and$strict.actualRollbackPayloadUnchanged-is[bool]-and$strict.actualRollbackPayloadUnchanged-and$strict.actualOrdinaryProfileRetired-is[bool]-and$strict.actualOrdinaryProfileRetired) 'exact prior actual signed migration GREEN'
 $priorVerified=$true
 $phase='draft-current-private-metadata';ReadExactPrivateDraft $client $m $cts $token
 $phase='draft-anonymous';AnonymousPrivacy $client 'draft' ([Uri]("https://api.github.com/repos/$repo/releases/"+$m.draftId)) 'application/vnd.github+json' ([Uri]'https://github.com/sundaysebasidian-byte/weave-client/releases/tag/windows-v0.5.11') $cts
 foreach($pair in @(@('installer',$m.assets.installer),@('feed',$m.assets.feed))){$phase=$pair[0]+'-anonymous';AnonymousPrivacy $client $pair[0] ([Uri]("https://api.github.com/repos/$repo/releases/assets/"+$pair[1].id)) 'application/octet-stream' ([Uri]("https://github.com/sundaysebasidian-byte/weave-client/releases/download/windows-v0.5.11/"+$pair[1].name)) $cts}
 AcquireRelease $client $m.assets.installer (Child (Join-Path $input $m.candidate.file) $input) $cts $token 'candidate-installer'
 AcquireRelease $client $m.assets.feed (Child (Join-Path $input $m.candidate.feedFile) $input) $cts $token 'candidate-feed'
 $token=$null;Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue
 $phase='complete';$ok=$true
}catch{$errorHResult=[int]$_.Exception.HResult;throw ('Exact signed dogfood transport HOLD at '+$phase+' HRESULT '+$errorHResult)}
finally{
 $token=$null;Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue;$cts.Dispose();$client.Dispose();$handler.Dispose()
 Record (Join-Path $out 'transport-receipt.json') ([ordered]@{schema='weave-signed-dogfood-transport-v1';head=$head;run=$env:GITHUB_RUN_ID;manifestSHA256=$ManifestSHA256;draftId=$m.draftId;phase=$phase;allPassed=$ok;errorHResult=$errorHResult;priorVerified=$priorVerified;priorRun=$oldRun;priorArtifactSHA256=$m.prior.artifactSHA256;priorStrictSHA256=$m.prior.members['signed-upgrade-admission/strict-result.json'].sha256;observed=$transport.ToArray();noKeyAccess=$true;noPublicPublish=$true})
}
Guard $ok 'exact signed dogfood transport HOLD'
