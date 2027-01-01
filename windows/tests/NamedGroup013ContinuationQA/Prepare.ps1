# Exact one-time QA-only continuation; no build or signing of the portable app.
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$repo='sundaysebasidian-byte/weave-client';$oldRun=53061332006;$oldHead='d3779579fe2a6b5a0b1008c8c0775657d1c57649';$oldRef='windows/named-policy-013-0101';$tree='6109795a19bbd88f5c7f40ac0614aa6ad8b4a0c2';$winTree='813c4610994f8dd3f4ed6725c5edccd52bca119a';$ref='refs/heads/windows/named-policy-013-r5-continuation-r7-0101';$manifestSha='a13bce38fba795efca224db8713c1110e5c028a5b33e5ec943d96d6de1067111';$coreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
function Check([bool]$ok,[string]$message){if(!$ok){throw $message}}
function GitOne([string[]]$a){$r=@(& git -C $workspace @a);Check ($LASTEXITCODE-eq0-and$r.Count-eq1-and$r[0]-cmatch'^[a-f0-9]{40}$') 'Exact Git identity';return [string]$r[0]}
Check ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REPOSITORY-ceq$repo-and$env:GITHUB_REF-ceq$ref-and$env:GITHUB_WORKFLOW-ceq'Windows named policy 013 continuation'-and$env:GITHUB_JOB-cin@('group_journey','continue_native')) 'Exact disposable first continuation job'
$workspace=[IO.Path]::GetFullPath($env:GITHUB_WORKSPACE);$runner=[IO.Path]::GetFullPath($env:RUNNER_TEMP);$head=GitOne @('rev-parse','HEAD')
$parents=@(& git -C $workspace cat-file -p HEAD|Where-Object{$_-clike'parent *'})
Check ($head-ceq$env:GITHUB_SHA-and$parents.Count-eq1-and$parents[0]-ceq('parent '+$oldHead)-and(GitOne @('rev-parse',($oldHead+'^{tree}')))-ceq$tree-and(GitOne @('rev-parse','HEAD:windows/src'))-ceq$winTree) 'Exact R5 parent and product bytes'
$event=[IO.File]::ReadAllText($env:GITHUB_EVENT_PATH)|ConvertFrom-Json -DateKind String
Check ($event.repository.full_name-ceq$repo-and$event.repository.id-eq1335945585-and$event.ref-ceq$ref-and$event.before-ceq$oldHead-and$event.after-ceq$head-and$event.created-is[bool]-and!$event.created-and$event.deleted-is[bool]-and!$event.deleted-and$event.forced-is[bool]-and!$event.forced) 'Exact nonforce QA push'
$expected=@('.github/workflows/windows-named-group-013-continuation.yml','windows/tests/Test-NamedGroupJourney.ps1','windows/tests/NamedGroup013ContinuationQA/ExactPriorArtifactFunctions.ps1','windows/tests/NamedGroup013ContinuationQA/Prepare.ps1','windows/tests/NamedGroup013ContinuationQA/portable-manifest.json')
$changed=@(& git -C $workspace diff --name-only $oldHead HEAD);Check ($LASTEXITCODE-eq0-and$changed.Count-eq$expected.Count-and@($changed|Where-Object{$_-cnotin$expected}).Count-eq0) 'Only exact QA continuation paths'
& git -C $workspace diff --quiet HEAD;Check ($LASTEXITCODE-eq0) 'Clean exact checkout'
. (Join-Path $PSScriptRoot 'ExactPriorArtifactFunctions.ps1')
$destination=Child (Join-Path $workspace 'windows/artifacts/x64') $workspace;$out=Child (Join-Path $workspace 'windows/artifacts/r5-continuation-intake') $workspace;$inputRoot=Child (Join-Path $runner 'weave-013-r5-continuation-input') $runner
Check (!(Test-Path -LiteralPath $destination)-and!(Test-Path -LiteralPath $out)-and!(Test-Path -LiteralPath $inputRoot)) 'Fresh exact isolated continuation dirs'
New-Item -ItemType Directory -Path $out,$inputRoot|Out-Null
$token=$env:GITHUB_TOKEN;$zip=Child (Join-Path $inputRoot 'prior.zip') $inputRoot;$success=$false
try{
 $map=Read-PinnedManifest (Join-Path $PSScriptRoot 'portable-manifest.json')
 Get-ArtifactZip $zip $token 18370221847 175113107 'a8405101cd4a4c9f1584ee2136109445c911fc1376872660e8516d4148c20fc1' 'Weave-Windows-x64-test'
 Add-Type -AssemblyName System.IO.Compression.FileSystem
 Expand-ExactOrdinary $zip $destination $map
 $success=$true
}finally{
 [Environment]::SetEnvironmentVariable('GITHUB_TOKEN',$null)
 if(Test-Path -LiteralPath $zip){Remove-Item -LiteralPath $zip -Force}
 if(Test-Path -LiteralPath $inputRoot){Remove-Item -LiteralPath $inputRoot -Force}
 [ordered]@{sourceCommit=$oldHead;sourceTree=$tree;windowsSourceTree=$winTree;qaCommit=$head;qaJob=$env:GITHUB_JOB;originalRun=$oldRun;originalJob=164306818453;artifactId=18370221847;archiveBytes=175113107;archiveSHA256='a8405101cd4a4c9f1584ee2136109445c911fc1376872660e8516d4148c20fc1';manifestSHA256=$manifestSha;portableFiles=745;portableBytes=436704523;passed=$success;originalCore=2251;originalOverallConclusion='failure';originalFailedStage='Validate actual authored policy group journey';appRebuilt=$false}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $out 'exact-intake.json')
}
Check $success 'Exact R5 intake HOLD'
