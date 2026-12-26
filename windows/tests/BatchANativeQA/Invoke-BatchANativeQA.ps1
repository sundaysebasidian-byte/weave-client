param([Parameter(Mandatory)][string]$OrdinaryAppPath,[Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or
   $env:GITHUB_EVENT_NAME -ne 'workflow_dispatch' -or $env:GITHUB_WORKFLOW -ne 'Windows preview'){
 throw 'Batch A QA must run on explicitly dispatched existing disposable workflow, never ordinary PR or host'
}
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$ordinary=(Resolve-Path (Split-Path $OrdinaryAppPath -Parent)).Path
$expectedRoot=(Resolve-Path (Join-Path $root 'windows/artifacts/x64')).Path
if($ordinary -ne $expectedRoot){throw 'Unexpected ordinary publish root'}
$out=Join-Path (Resolve-Path -LiteralPath $OutputDirectory).Path 'batch-a-native'
if(Test-Path $out){throw 'QA evidence output must be new'}
New-Item -ItemType Directory $out|Out-Null
$work=Join-Path (Resolve-Path $env:RUNNER_TEMP).Path ('weave-batch-a-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $work|Out-Null
$deadline=[DateTime]::UtcNow.AddMinutes(10)
function FileHash($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
$sourcePinLog=Join-Path $out 'source-pins.jsonl'
$emptyAttributes=Join-Path $work 'empty-git-attributes'
[IO.File]::WriteAllBytes($emptyAttributes,[byte[]]::new(0))
# git archive copies only source/geodata subtrees, so repo-root eol=lf rules are
# absent in the disposable patch target. Override only child Git commands.
$gitPatchFlags=@('-c','core.autocrlf=false','-c','core.eol=lf','-c','core.safecrlf=false','-c','apply.whitespace=nowarn','-c',("core.attributesFile="+$emptyAttributes),'apply','--whitespace=nowarn')
[ordered]@{coreAutocrlf=$false;coreEol='lf';coreSafeCrlf=$false;applyWhitespace='nowarn';isolatedEmptyAttributes=$true;globalConfigChanged=$false}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $out 'git-stage-policy.json') -Encoding utf8
$productCopyPins=@(
 [ordered]@{path='windows/src/Weave.Windows/MainWindow.Connections.cs';candidateSha='db63eff50a49bc7880e9cf612b2efc6edf1ef85b1870f093e1ef574baab20bae';candidateBytes=27963;baselineSha='20d85cd488ba654bb347e8bb8404a9172626d9866f23b60a0693a63f41cfbd16';baselineBytes=26492}
 [ordered]@{path='windows/src/Weave.Windows.Core/AppTrafficObservation.cs';candidateSha='b41b5f15c0b4a1e8fd12dc39d4cf22358ba0a960fe1867b9afb0c1cc1488b6a0';candidateBytes=4920;baselineSha='5aa9748635756490c75506a93fb544f80dfd51a6332ac660ba930bbe1d028443';baselineBytes=4679}
 [ordered]@{path='windows/src/Weave.Windows.Core/OrderedFilter.cs';candidateSha='97c939b3b2aac2af41b972623e42de0607743a4a35a3c49e9b1854d992d524ec';candidateBytes=2124;baselineSha='07f00f8d0b46fc3839257a6be91b973120bf24cc61816dffb0cb94d9f8e2bbfb';baselineBytes=1156}
 [ordered]@{path='windows/src/Weave.Windows.Core/Weave.Windows.Core.Tests/LazyOrderedFilterTests.cs';candidateSha='d6053ee361633456a17efb5aab9d4e9fe78f299fcd139e46c867f8e5c709e3f9';candidateBytes=4737;baselineSha=$null;baselineBytes=$null}
 [ordered]@{path='windows/src/Weave.Windows.Core/Weave.Windows.Core.Tests/ObservedAppShareTests.cs';candidateSha='2b05e96e0556c6011c9fee5aa7c48329cd97ca22d8ed6ee42ab969d06e52476e';candidateBytes=2074;baselineSha=$null;baselineBytes=$null}
)
$overlayPins=@{
 baseline=[ordered]@{sha='c7538da24fdd6ab9d7a9b751a9d58a683c94c747353b69bdd4d184abe06a3fe5';bytes=28623}
 candidate=[ordered]@{sha='afff565c3a77699a17815ed9c81428721e4780332e6ca15e1f73f9e2f1793343';bytes=30187}
}
function Add-SourcePin($entry){$entry|ConvertTo-Json -Compress|Add-Content -LiteralPath $sourcePinLog -Encoding utf8}
function Require-Hash([string]$Path,[string]$Expected,[long]$ExpectedBytes,[string]$Stage){
 $leaf=Split-Path $Path -Leaf
 if(-not(Test-Path -LiteralPath $Path -PathType Leaf)){
  Add-SourcePin ([ordered]@{stage=$Stage;file=$leaf;expectedSha256=$Expected;expectedBytes=$ExpectedBytes;exists=$false;matched=$false})
  throw "Exact QA source pin missing: $leaf at $Stage"
 }
 if((Get-Item -LiteralPath $Path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint){throw "Unexpected QA source reparse file: $leaf"}
 $raw=[IO.File]::ReadAllBytes($Path)
 $actual=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant()
 $lf=0;$crlf=0
 for($i=0;$i -lt $raw.Length;$i++){
  if($raw[$i] -eq 10){$lf++;if($i -gt 0 -and $raw[$i-1] -eq 13){$crlf++}}
 }
 $matched=$actual -eq $Expected -and $raw.Length -eq $ExpectedBytes
 Add-SourcePin ([ordered]@{stage=$Stage;file=$leaf;expectedSha256=$Expected;expectedBytes=$ExpectedBytes;actualSha256=$actual;actualBytes=$raw.Length;lf=$lf;crlf=$crlf;exists=$true;matched=$matched})
 if(-not $matched){throw "Exact QA source pin mismatch: $leaf at $Stage (actual $actual, $($raw.Length) bytes, CRLF $crlf; expected $Expected, $ExpectedBytes bytes)"}
}
function Require-CopyPins([string]$Copy,[string]$Kind,[string]$Stage,[bool]$WithOverlay=$false){
 Must ($Kind -in @('baseline','candidate')) 'Unexpected copy kind'
 foreach($entry in $productCopyPins){
  $path=Join-Path $Copy $entry.path
  if($Kind -eq 'baseline' -and $null -eq $entry.baselineSha){
   $present=Test-Path -LiteralPath $path
   Add-SourcePin ([ordered]@{stage=$Stage;file=(Split-Path $path -Leaf);expectedAbsent=$true;exists=$present;matched=(-not $present)})
   Must (-not $present) "Baseline contains candidate-only test at $Stage"
  }elseif($WithOverlay -and $entry.path -eq 'windows/src/Weave.Windows/MainWindow.Connections.cs'){
   Require-Hash $path ($overlayPins[$Kind].sha) ($overlayPins[$Kind].bytes) $Stage
  }elseif($Kind -eq 'baseline'){
   Require-Hash $path $entry.baselineSha $entry.baselineBytes $Stage
  }else{
   Require-Hash $path $entry.candidateSha $entry.candidateBytes $Stage
  }
 }
}
function Git-Value([string[]]$A){$v=& git -C $root @A;if($LASTEXITCODE -ne 0){throw "Git preflight failed"};return ($v -join "`n").Trim()}
function Must([bool]$ok,[string]$why){if(-not $ok){throw $why}}
function Manifest($dir){
 if((Get-Item -LiteralPath $dir).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Unexpected ordinary publication reparse root'}
 $items=@(Get-ChildItem -LiteralPath $dir -Recurse -Force)
 if(@($items|Where-Object {$_.Attributes -band [IO.FileAttributes]::ReparsePoint}).Count){throw 'Ordinary publication reparse item'}
 @($items|Where-Object {-not $_.PSIsContainer}|Sort-Object FullName|ForEach-Object {
  [ordered]@{path=[IO.Path]::GetRelativePath($dir,$_.FullName).Replace('\','/');bytes=$_.Length;sha256=FileHash $_.FullName}
 })
}
function Run-Owned([string]$File,[string[]]$ArgumentVector,[string]$At,[string]$Log,[int]$MaxSeconds){
 $remaining=[int][Math]::Floor(($deadline-[DateTime]::UtcNow).TotalSeconds)
 if($remaining -lt 5){
  [ordered]@{started=$false;timedOut=$false;treeKillRequested=$false;driverDrained=$false;actualExitCode=$null;stdoutComplete=$false;stderrComplete=$false;reason='global deadline before start'}|ConvertTo-Json|Set-Content -LiteralPath ($Log+'.owned-process.json') -Encoding utf8
  throw 'Bounded QA segment expired; incomplete native gate'
 }
 $ms=[Math]::Min($remaining,$MaxSeconds)*1000
 $si=[Diagnostics.ProcessStartInfo]::new()
 $si.FileName=$File;$si.WorkingDirectory=$At;$si.UseShellExecute=$false
 $si.RedirectStandardOutput=$true;$si.RedirectStandardError=$true
 foreach($a in $ArgumentVector){$si.ArgumentList.Add($a)}
 $p=$null
 $child=[ordered]@{started=$false;timedOut=$false;treeKillRequested=$false;driverDrained=$false;actualExitCode=$null;stdoutComplete=$false;stderrComplete=$false}
 try{
  $p=[Diagnostics.Process]::Start($si);$child.started=$true
  $stdout=$p.StandardOutput.ReadToEndAsync();$stderr=$p.StandardError.ReadToEndAsync()
  $finished=$p.WaitForExit($ms);$child.timedOut=-not $finished
  if(-not $finished){
   if(-not $p.HasExited){$child.treeKillRequested=$true;$p.Kill($true)}
   if(-not $p.WaitForExit(10000)){throw "Owned QA child driver did not drain after stop"}
  }
  $child.driverDrained=$p.HasExited
  if($p.HasExited){$child.actualExitCode=$p.ExitCode}
  if($stdout.Wait(2000)){
   [IO.File]::WriteAllText($Log+'.stdout.txt',$stdout.GetAwaiter().GetResult());$child.stdoutComplete=$true
  }
  if($stderr.Wait(2000)){
   [IO.File]::WriteAllText($Log+'.stderr.txt',$stderr.GetAwaiter().GetResult());$child.stderrComplete=$true
  }
  if(-not $finished){throw 'Owned QA child exceeded bounded deadline'}
  if(-not ($child.stdoutComplete -and $child.stderrComplete)){throw 'Owned QA child stream drain incomplete'}
  if($p.ExitCode -ne 0){throw "Owned QA child failed exit $($p.ExitCode)"}
 }finally{
  if($p){
   $child.driverDrained=$p.HasExited
   if($p.HasExited){$child.actualExitCode=$p.ExitCode}
   $p.Dispose()
  }
  $child|ConvertTo-Json|Set-Content -LiteralPath ($Log+'.owned-process.json') -Encoding utf8
 }
}
function Run-GitApply([string[]]$PatchArgs,[string]$At,[string]$Log){
 Run-Owned git ($gitPatchFlags+$PatchArgs) $At $Log 30
}
function Preserve-CaseTrace([string]$CaseRoot,[string]$CaseEvidence){
 # The only fallback file is the known synthetic trace; never copy profiles/QA binaries.
 $result=[ordered]@{sourcePresent=$false;preserved=$false;file=$null;bytes=$null;sha256=$null;status='trace-absent'}
 try{
  $raw=Join-Path $CaseRoot 'native-trace.jsonl'
  if(Test-Path -LiteralPath $raw -PathType Leaf){
   $result.sourcePresent=$true
   $rootItem=Get-Item -LiteralPath $CaseRoot -Force;$item=Get-Item -LiteralPath $raw -Force
   Must (-not ($rootItem.Attributes -band [IO.FileAttributes]::ReparsePoint)) 'Unexpected case reparse root'
   Must (-not ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) 'Unexpected trace reparse file'
   Must ($item.Length -le 32MB) 'Synthetic trace exceeds preservation cap'
   New-Item -ItemType Directory -Force -Path $CaseEvidence|Out-Null
   $target=Join-Path $CaseEvidence 'native-trace.jsonl'
   $sourceHash=FileHash $raw
   if(Test-Path -LiteralPath $target){
    Must (-not ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) 'Unexpected existing trace reparse file'
    if((FileHash $target) -ne $sourceHash){$target=Join-Path $CaseEvidence 'parent-recovered-native-trace.jsonl'}
   }
   if(-not (Test-Path -LiteralPath $target)){Copy-Item -LiteralPath $raw -Destination $target}
   Must ((FileHash $target) -eq $sourceHash) 'Recovered trace changed or copy mismatch'
   $result.preserved=$true;$result.file=Split-Path $target -Leaf;$result.bytes=(Get-Item -LiteralPath $target).Length
   $result.sha256=$sourceHash;$result.status='preserved-exact-observed-bytes'
  }
 }finally{
  New-Item -ItemType Directory -Force -Path $CaseEvidence|Out-Null
  $result|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $CaseEvidence 'parent-trace-preservation.json') -Encoding utf8
 }
}
$before=Manifest $ordinary
$before|ConvertTo-Json -Depth 5|Set-Content (Join-Path $out 'ordinary-before.json') -Encoding utf8
$appDll=Join-Path $ordinary 'Weave.Windows.dll'
$ordinarySha=FileHash $appDll
$buildPins=@{}
try{
 Must ((Git-Value @('rev-parse','HEAD:windows/src')) -eq '2c91a0426c89e24f12ed94fdfb8ce38b68809074') 'Product subtree is not exact #271'
 Must ((Git-Value @('rev-parse','HEAD:app/src/main/assets/geodata')) -eq '0c774b99cbbb27e05bdfeee872c96c0b0e0cd132') 'Geodata tree drift'
 Must ((Git-Value @('rev-parse','HEAD:.github/workflows/windows-preview.yml')) -eq '78fe541f69903ab02f2672f5cd195af07e761510') 'Workflow change forbidden'
 $parents=@((Git-Value @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)})
 Must ($parents.Count -eq 1 -and $parents[0] -eq '0f0a9e75c2fb4563b9a3048e49cf1563de8fd6a4') 'QA branch must be one commit over exact reviewed #271 head'
 & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata
 Must ($LASTEXITCODE -eq 0) 'Tracked product working tree drift'
 $syntax=@(Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.ps1' -File)
 foreach($p in $syntax){
  $tokens=$null;$errors=$null
  [System.Management.Automation.Language.Parser]::ParseFile($p.FullName,[ref]$tokens,[ref]$errors)|Out-Null
  Must (@($errors).Count -eq 0) "QA PowerShell syntax failed: $($p.Name)"
 }
 Require-Hash (Join-Path $PSScriptRoot 'A-product-reverse-for-baseline.patch') 'd8bb22a0e4ebb87451e3f55d13b75d12b318bd6c19e38be71d982bfbab668fd0' 16838 'qa-input'
 Require-Hash (Join-Path $PSScriptRoot 'baseline-inspector-overlay.patch') '550827fdd954cc9919226b78261948113b8f273257a59e34f49090aa1fc73d68' 14387 'qa-input'
 Require-Hash (Join-Path $PSScriptRoot 'candidate-inspector-overlay.patch') '6a5c4d843a256cd88a0e6f3ead8727d742dac894a816d70780b426144a592817' 14591 'qa-input'
 Require-Hash (Join-Path $PSScriptRoot 'BatchAQaProbe.cs') '150121cc08fbc86559a0dc9591ac622ef38a46a0e760d69c11ffbb06c667196a' 11300 'qa-input'
 Require-Hash (Join-Path $PSScriptRoot 'BatchAControllerFixture.cs') '60e96ba443d21368108d004d844e17b88c973b647aa2c6776d9961ba8eed8420' 6288 'qa-input'
 # Shallow checkout safe: archive actual verified QA HEAD's unchanged product paths.
 $archive=Join-Path $work 'product.zip'
 Run-Owned git @('-C',$root,'archive','--format=zip','-o',$archive,'HEAD','windows/src/Weave.Windows','windows/src/Weave.Windows.Core','app/src/main/assets/geodata') $root (Join-Path $out 'archive') 45
 foreach($kind in @('baseline','candidate')){
  $copy=Join-Path $work $kind;Expand-Archive -LiteralPath $archive -DestinationPath $copy
  $ui=Join-Path $copy 'windows/src/Weave.Windows';$connection=Join-Path $ui 'MainWindow.Connections.cs'
  $patch=Join-Path $PSScriptRoot ($kind+'-inspector-overlay.patch')
  Require-CopyPins $copy 'candidate' ($kind+'-archive-candidate')
  if($kind -eq 'baseline'){
   $reverse=Join-Path $PSScriptRoot 'A-product-reverse-for-baseline.patch'
   Run-GitApply @('-R','--check',$reverse) $copy (Join-Path $out 'baseline-reverse-check')
   Run-GitApply @('-R',$reverse) $copy (Join-Path $out 'baseline-reverse')
   Require-CopyPins $copy 'baseline' 'baseline-reversed'
   Run-GitApply @('--check',$reverse) $copy (Join-Path $out 'baseline-restore-check')
   Run-GitApply @($reverse) $copy (Join-Path $out 'baseline-restore')
   Require-CopyPins $copy 'candidate' 'baseline-restored-candidate'
   Run-GitApply @('-R','--check',$reverse) $copy (Join-Path $out 'baseline-reverse-again-check')
   Run-GitApply @('-R',$reverse) $copy (Join-Path $out 'baseline-reverse-again')
   Require-CopyPins $copy 'baseline' 'baseline-reversed-again'
  }
  Run-GitApply @('--check',$patch) $copy (Join-Path $out ($kind+'-overlay-check'))
  Run-GitApply @($patch) $copy (Join-Path $out ($kind+'-overlay'))
  $expectedOverlay=$overlayPins[$kind].sha
  Require-CopyPins $copy $kind ($kind+'-overlay-applied') $true
  Run-GitApply @('-R','--check',$patch) $copy (Join-Path $out ($kind+'-overlay-reverse-check'))
  Run-GitApply @('-R',$patch) $copy (Join-Path $out ($kind+'-overlay-reverse'))
  Require-CopyPins $copy $kind ($kind+'-overlay-reversed')
  Run-GitApply @('--check',$patch) $copy (Join-Path $out ($kind+'-overlay-reapply-check'))
  Run-GitApply @($patch) $copy (Join-Path $out ($kind+'-overlay-reapply'))
  Require-CopyPins $copy $kind ($kind+'-overlay-reapplied') $true
  Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'BatchAQaProbe.cs'),(Join-Path $PSScriptRoot 'BatchAControllerFixture.cs') -Destination $ui
  # Archive excludes ordinary downloaded runtime. No service/core process in QA.
  Must (-not(Test-Path (Join-Path $ui 'runtime/mihomo.exe'))) 'Unexpected real core in QA copy'
  $publish=Join-Path $work ($kind+'-publish')
  Run-Owned dotnet @('msbuild',(Join-Path $ui 'Weave.Windows.csproj'),'/restore','/t:Publish','/p:Configuration=Release','/p:Platform=x64','/p:RuntimeIdentifier=win-x64','/p:SelfContained=true',("/p:PublishDir="+$publish+[IO.Path]::DirectorySeparatorChar)) $copy (Join-Path $out ($kind+'-build')) 235
  Require-CopyPins $copy $kind ($kind+'-overlay-post-build') $true
  $qaDll=Join-Path $publish 'Weave.Windows.dll'
  $qaSha=FileHash $qaDll
  Must ($qaSha -ne $ordinarySha) 'QA DLL equals ordinary product'
  $buildPins[$kind]=[ordered]@{source=$expectedOverlay;patch=FileHash $patch;dll=$qaSha;exe=FileHash (Join-Path $publish 'Weave.Windows.exe')}
  # Use explicit case objects, avoid PowerShell array flattening.
  if($kind -eq 'baseline'){$caseNames=@('baseline-lazy|en','apps-zero|en')}
  else{$caseNames=@('candidate-lazy|en','fault-invalid|en','fault-com|zh','cancel|en','epoch|en','apps-zero|en','apps-zero|zh','apps-positive-zero|en','apps-positive-zero|zh','apps-25-75|en','apps-25-75|zh')}
  foreach($entry in $caseNames){
   $mode,$locale=$entry.Split('|')
   $name=$kind+'-'+$mode+'-'+$locale
   $caseEvidence=Join-Path $out $name
   $caseRoot=Join-Path $work $name
   try{
    Run-Owned pwsh @('-NoProfile','-File',(Join-Path $PSScriptRoot 'Test-BatchACase.ps1'),'-AppPath',(Join-Path $publish 'Weave.Windows.exe'),'-CaseRoot',$caseRoot,'-EvidenceRoot',$caseEvidence,'-Mode',$mode,'-Locale',$locale) $work (Join-Path $out ($name+'-driver')) $(if($mode -eq 'candidate-lazy'){90}else{55})
   }finally{
    Preserve-CaseTrace $caseRoot $caseEvidence
   }
  }
 }
 $buildPins|ConvertTo-Json -Depth 8|Set-Content (Join-Path $out 'qa-build-pins.json') -Encoding utf8
 Copy-Item (Join-Path $root 'windows/artifacts/test-results/core-tests.trx') (Join-Path $out 'ordinary-core-tests.trx')
 Run-Owned python @((Join-Path $PSScriptRoot 'aggregate-native-receipts.py'),$out,$ordinarySha,(Git-Value @('rev-parse','HEAD'))) $work (Join-Path $out 'qa-aggregate') 45
 Run-Owned python @((Join-Path $PSScriptRoot 'check-native-receipt.py'),'--receipt',(Join-Path $out 'native-receipt.json'),'--raw-root',$out) $work (Join-Path $out 'qa-comparator') 45
}finally{
 $buildPins|ConvertTo-Json -Depth 8|Set-Content (Join-Path $out 'qa-build-pins-final.json') -Encoding utf8
 $after=Manifest $ordinary
 $after|ConvertTo-Json -Depth 5|Set-Content (Join-Path $out 'ordinary-after.json') -Encoding utf8
 Must ((FileHash (Join-Path $out 'ordinary-before.json')) -eq (FileHash (Join-Path $out 'ordinary-after.json'))) 'Ordinary published file bytes changed during QA'
 Must ((FileHash $appDll) -eq $ordinarySha) 'Ordinary DLL changed during QA'
 # Product tracked sources must be unchanged by test-only copies.
 & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata
 Must ($LASTEXITCODE -eq 0) 'Ordinary tracked product source changed'
}
