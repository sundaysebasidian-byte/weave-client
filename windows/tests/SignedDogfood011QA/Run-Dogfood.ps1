# Fresh install of the *same* admitted signed candidate, no old installation,
# synthetic-fault rebuild, previous migration repeat or original signer.
param([Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$ManifestSHA256)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'ExactInstallFunctions.ps1')
. (Join-Path $PSScriptRoot 'ExactK0Functions.ps1')
# The K0 helper also defines compatible Must/Hash, but its Child is deliberately
# single-leaf only; restore the already-reviewed install absolute-child helper.
function Child($p,$root){$v=Safe $p;$r=Safe $root;Must ($v.StartsWith($r+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'outside exact task root';return $v}
$workspace=Safe $env:GITHUB_WORKSPACE;$runner=Safe $env:RUNNER_TEMP
$parent='6050d85bdfb6bbf6fed9044dad9484f16efadcd6';$head=ExactGit $workspace @('rev-parse','HEAD')
Must ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_RUN_ATTEMPT-ceq'1'-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REPOSITORY-ceq'sundaysebasidian-byte/weave-client'-and$env:GITHUB_REF-ceq'refs/heads/windows/qa-signed-dogfood-0101-6050d85-r5'-and$head-ceq$env:GITHUB_SHA-and(ExactGit $workspace @('rev-parse','HEAD^'))-ceq$parent) 'exact disposable signed dogfood job'
$principal=[Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent());Must $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator) 'existing disposable admin required'
$mfile=Join-Path $PSScriptRoot 'admission.json';Must ((Hash $mfile)-ceq$ManifestSHA256) 'exact admission file'
$m=[IO.File]::ReadAllText($mfile)|ConvertFrom-Json -AsHashtable -DateKind String
$input=Child (Join-Path $runner 'weave-signed-dogfood-input') $runner;$out=Child (Join-Path $workspace 'windows/artifacts/signed-dogfood-install') $workspace
$admission=Join-Path $workspace 'windows/artifacts/signed-dogfood-admission/transport-receipt.json';$t=[IO.File]::ReadAllText($admission)|ConvertFrom-Json -DateKind String
Must ($t.head-ceq$head-and$t.run-ceq$env:GITHUB_RUN_ID-and$t.manifestSHA256-ceq$ManifestSHA256-and$t.phase-ceq'complete'-and$t.allPassed-is[bool]-and$t.allPassed-and$t.priorVerified-is[bool]-and$t.priorVerified-and$t.priorRun-eq53038271390) 'actual exact prior migration and current private intake'
$exe=Child (Join-Path $input $m.candidate.file) $input;$feed=Child (Join-Path $input $m.candidate.feedFile) $input
PinFile $exe $m.candidate.bytes $m.candidate.sha256;PinFile $feed $m.candidate.feedBytes $m.candidate.feedSha256
$keyPath=Join-Path $workspace 'windows/src/Weave.Windows/Assets/windows-update-key.der'
PinFile $keyPath 422 $m.candidate.signerKeySha256;$key=[IO.File]::ReadAllBytes($keyPath);$signer=ExactSigner $exe '0.5.11' $key $m.candidate.signerCertSha256
$priorManifest=Join-Path $input 'new-install-manifest.json';$pin=$m.prior.members['signed-upgrade-acceptance/new-install-manifest.json']
PinFile $priorManifest $pin.bytes $pin.sha256;$expected=[IO.File]::ReadAllText($priorManifest)|ConvertFrom-Json -AsHashtable -DateKind String;Must ($expected.Count-eq745) 'exact previously accepted signed installed payload roster'
$install=Safe (Join-Path $env:ProgramFiles 'Weave')
Must (!(Test-Path -LiteralPath $install)-and!(Get-Service WeaveCore -ErrorAction SilentlyContinue)-and!(Test-Path -LiteralPath $out)) 'fresh isolated hosted installation only'
New-Item -ItemType Directory -Path $out|Out-Null
$steps=[Collections.Generic.List[object]]::new();$stage='initial';$dogfoodPassed=$false;$dogfoodError=0;$installedExact=$false;$uninstalled=$false;$clean=$false;$failure=0
try{
 $stage='uninstall-preflight';$aliasPreflight=@(UninstallRoots)
 WriteReceipt (Join-Path $out 'uninstall-alias-preflight.json') ([ordered]@{actualResolvedAliases=@($aliasPreflight);aliasCount=$aliasPreflight.Count;verifiedCanonicalIdentity=$true})
 $stage='fresh-signed-install';InvokeSetup $exe $m.candidate.sha256 'signed-fresh-candidate-install' $true $false
 $new=Installed $install '0.5.11';$actual=Tree $new.release
 Must ($new.name-cmatch ('^'+$parent+'-[0-9a-f]{16}$')-and(SameTree $expected $actual)-and!(Test-Path -LiteralPath (Join-Path $install 'setup-pending.txt'))-and@(Shortcuts $new).Count-eq2) 'exact same previously admitted 745 members and installed candidate'
 WriteReceipt (Join-Path $out 'fresh-install-manifest.json') $actual
 $installedExact=$true
 $stage='actual-fresh-installed-dogfood';$dogfood=Join-Path $workspace 'windows/artifacts/signed-upgrade-dogfood'
 try{& (Join-Path $PSScriptRoot 'Invoke-FirstLaunchDogfood011.ps1') -AppDirectory $new.release -OutputDirectory $dogfood -ExpectedShipping $parent;$dogfoodPassed=$true}catch{$dogfoodError=[int]$_.Exception.HResult}
 $pr=Join-Path $dogfood 'dogfood-parent-terminal.json';$clean=$false
 if(Test-Path -LiteralPath $pr -PathType Leaf){$d=[IO.File]::ReadAllText($pr)|ConvertFrom-Json -DateKind String;$clean=($d.expectedShipping-ceq$parent-and$d.accountRemoved-is[bool]-and$d.accountRemoved-and$d.profileRemoved-is[bool]-and$d.profileRemoved)}
 $liveGui=@(Get-CimInstance Win32_Process -Filter "Name='Weave.Windows.exe'"|Where-Object{!$_.ExecutablePath-or$_.ExecutablePath-ieq$new.gui})
 Must ($clean-and$liveGui.Count-eq0) 'exact dogfood process/account/profile retirement required before uninstall'
 $stage='uninstall';$uninstaller=Child (Join-Path $install 'unins000.exe') $install;$uninstallHash=Hash $uninstaller;InvokeSetup $uninstaller $uninstallHash 'uninstall' $true $false
 Must (!(Get-Service WeaveCore -ErrorAction SilentlyContinue)-and!(Test-Path -LiteralPath $new.gui)) 'real fresh signed uninstall service and GUI absent'
 $uninstalled=$true;$stage='complete'
}catch{$failure=[int]$_.Exception.HResult;throw}finally{
 WriteReceipt (Join-Path $out 'fresh-dogfood-install-terminal.json') ([ordered]@{head=$head;run=$env:GITHUB_RUN_ID;manifestSHA256=$ManifestSHA256;stage=$stage;actualOriginalK0Signer=$signer;exactCandidateSHA256=$m.candidate.sha256;priorManifestSHA256=$pin.sha256;installedExact=$installedExact;actualDogfoodPassed=$dogfoodPassed;dogfoodErrorHResult=$dogfoodError;safeDogfoodRetired=$clean;uninstallVerified=$uninstalled;errorHResult=$failure;steps=$steps.ToArray();noOldMigrationRepeat=$true;noSignerChange=$true})
}
Must ($installedExact-and$uninstalled-and$clean) 'fresh candidate native install/uninstall HOLD'
