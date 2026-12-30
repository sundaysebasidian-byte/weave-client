param([Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$ManifestSHA256)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$repo='sundaysebasidian-byte/weave-client';$parent='81e8d434278b960d7fe6e63e7125dec0b7148444';$tree='55110db98d68fde705919bce7d228f7017d5bb07';$winTree='bf239b7e725d67f6bea7c5789f4f66496b1a4169';$ref='refs/heads/windows/qa-signed-upgrade-1231-81e8d43-native-menu-owner-separate-k0'
$oldRun=52858755375;$oldHead=$parent;$oldRef='fix/windows-056-theme-update-1231';$manifestSha='9f66f6fa46e0a0ba9aafe486a056cb64e141e9be894302d73a927eab595c6c3d';$coreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
function Check([bool]$v,[string]$why){if(!$v){throw $why}}
function Digest($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
Check ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REPOSITORY-ceq$repo-and$env:GITHUB_REF-ceq$ref-and$env:GITHUB_JOB-ceq'owner_close') 'exact one separate hosted QA owner-close job'
$workspace=[IO.Path]::GetFullPath($env:GITHUB_WORKSPACE);$runner=[IO.Path]::GetFullPath($env:RUNNER_TEMP);$mp=Join-Path $PSScriptRoot 'admission-manifest.json'
Check ((Digest $mp)-ceq$ManifestSHA256) 'exact shared source manifest';$m=Get-Content -LiteralPath $mp -Raw|ConvertFrom-Json -AsHashtable -DateKind String
Check ($m.parent-ceq$parent-and$m.productTree-ceq$tree-and$m.ref-ceq$ref-and$m.sourceFiles.Count-eq18) 'exact unchanged product/intake'
$expected=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal);$prefix='windows/tests/SignedUpgrade052QA/';$null=$expected.Add('.github/workflows/windows-signed-upgrade-qa.yml');$null=$expected.Add($prefix+'admission-manifest.json')
foreach($n in $m.sourceFiles.Keys){Check ($n-cmatch'^[A-Za-z0-9_.-]+$'-and$expected.Add($prefix+$n)) 'approved QA path';$p=Join-Path $PSScriptRoot $n;Check ((Get-Item -LiteralPath $p).Length-eq$m.sourceFiles[$n].bytes-and(Digest $p)-ceq$m.sourceFiles[$n].sha256) 'exact source pin'}
$actual=@(& git -C $workspace diff --name-only $parent HEAD);Check ($LASTEXITCODE-eq0-and$actual.Count-eq$expected.Count-and@($actual|Where-Object{!$expected.Contains($_)}).Count-eq0) 'only exact QA files added'
$head=(& git -C $workspace rev-parse HEAD);Check ($LASTEXITCODE-eq0-and$head-ceq$env:GITHUB_SHA) 'exact actual QA head';$p=(& git -C $workspace rev-parse "$parent^{tree}");Check ($LASTEXITCODE-eq0-and$p-ceq$tree) 'exact actual parent tree';$wt=(& git -C $workspace rev-parse HEAD:windows/src);Check ($LASTEXITCODE-eq0-and$wt-ceq$winTree) 'exact unchanged product Windows source'
$ev=Get-Content -LiteralPath $env:GITHUB_EVENT_PATH -Raw|ConvertFrom-Json -DateKind String
Check ($ev.before-ceq$parent-and$ev.after-ceq$head-and$ev.ref-ceq$ref-and$ev.created-is[bool]-and!$ev.created-and$ev.deleted-is[bool]-and!$ev.deleted-and$ev.forced-is[bool]-and!$ev.forced) 'exact once nonforce event'
. (Join-Path $PSScriptRoot 'ExactPriorArtifactFunctions.ps1')
$zip=Child (Join-Path $runner 'weave-owner-close-ordinary.zip') $runner
Check (!(Test-Path -LiteralPath $zip)) 'fresh exact ordinary artifact'
try{
 $token=$env:GITHUB_TOKEN;Get-ArtifactZip $zip $token 18286207248 154980674 '68efcb0251bc09a543dc3d44fb22671e756b007bb742bc778873659c904f8b82' 'Weave-Windows-x64-test'
 $map=Read-PinnedManifest (Join-Path $PSScriptRoot 'prior-ordinary-manifest.json');Expand-ExactOrdinary $zip (Child (Join-Path $workspace 'windows/artifacts/x64') $workspace) $map
}finally{$token=$null;Remove-Item Env:GITHUB_TOKEN -ErrorAction SilentlyContinue;if(Test-Path -LiteralPath $zip){[IO.File]::Delete($zip)}}
[ordered]@{head=$head;parent=$parent;manifestSHA256=$ManifestSHA256;exact737OrdinaryFiles=$true;portableManifestSHA256=$manifestSha;readOnlyActionsScope=$true;noPrivateDraftOrSigning=$true}|ConvertTo-Json -Compress|Set-Content -LiteralPath (Join-Path $workspace 'windows/artifacts/owner-close-intake.json') -Encoding utf8NoBOM
