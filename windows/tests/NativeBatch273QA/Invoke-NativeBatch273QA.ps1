
param([Parameter(Mandatory)][string]$OrdinaryAppPath,[Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -ne 'workflow_dispatch' -or $env:GITHUB_WORKFLOW -ne 'Windows preview'){
 throw 'Native QA requires explicitly manually dispatched existing disposable Windows preview workflow'
}
function Canonical-SafePath([string]$Path){
 if([string]::IsNullOrWhiteSpace($Path) -or -not [IO.Path]::IsPathFullyQualified($Path)){throw 'Absolute owned QA path required'}
 $full=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($Path))
 for($p=$full;$p;){
  if(Test-Path -LiteralPath $p){
   $item=Get-Item -LiteralPath $p -Force
   if(($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0){throw 'Reparse point in owned QA path'}
  }
  $next=[IO.Path]::GetDirectoryName($p)
  if([string]::IsNullOrEmpty($next) -or $next -eq $p){break};$p=$next
 }
 return $full
}
function Strict-Child([string]$Path,[string]$Base){
 $p=Canonical-SafePath $Path;$b=Canonical-SafePath $Base
 if(-not $p.StartsWith($b+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'QA path outside exact owned root'}
 return $p
}
$root=Canonical-SafePath (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\..')).Path
$ordinary=Canonical-SafePath (Resolve-Path -LiteralPath (Split-Path $OrdinaryAppPath -Parent)).Path
$expectedRoot=Canonical-SafePath (Join-Path $root 'windows/artifacts/x64')
if($ordinary -cne $expectedRoot -or (Canonical-SafePath $OrdinaryAppPath) -cne (Join-Path $expectedRoot 'Weave.Windows.exe')){throw 'Unexpected ordinary publish root/executable'}
$outputBase=Canonical-SafePath (Resolve-Path -LiteralPath $OutputDirectory).Path
if($outputBase -cne (Canonical-SafePath (Join-Path $root 'windows/artifacts/desktop-interaction'))){throw 'Unexpected existing desktop evidence root'}
$runnerTemp=Canonical-SafePath (Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
$out=Strict-Child (Join-Path $outputBase 'native-batch-273') $outputBase
if(Test-Path -LiteralPath $out){throw 'QA evidence output must be new'}
New-Item -ItemType Directory -Path $out|Out-Null
$work=Strict-Child (Join-Path $runnerTemp ('weave-native-273-'+[Guid]::NewGuid().ToString('N'))) $runnerTemp
New-Item -ItemType Directory -Path $work|Out-Null
$caseBase=New-Item -ItemType Directory -Path (Join-Path $work 'cases')
$evidenceBase=New-Item -ItemType Directory -Path (Join-Path $work 'case-evidence')
$deadline=[DateTime]::UtcNow.AddMinutes(10)
$expectedCases=@('traffic-full-en-wide','traffic-full-zh-compact','traffic-localization-en-compact','traffic-localization-zh-wide','typed-selected-all','typed-review-persistence','typed-stale','typed-cancel','typed-observer','typed-reopen-selected-all','typed-reopen-cancel','typed-reopen-observer')
$caseResults=@();$buildPins=@{};$predecessors=@{}
function Write-Matrix{
 $all=@(foreach($name in $expectedCases){
  $r=@($caseResults|Where-Object {$_.name -ceq $name})
  if($r.Count -gt 1){throw 'Duplicate actual case disposition'}
  if($r.Count -eq 1){$r[0]}else{[ordered]@{name=$name;status='not-run'}}
 })
 [ordered]@{schema='pr273-native-qa-v1';expected=$expectedCases;entries=$all;passed=@($all|Where-Object {$_.status -ceq 'passed'}).Count}|ConvertTo-Json -Depth 10|Set-Content -LiteralPath (Join-Path $out 'case-matrix.json') -Encoding utf8
}
function FileHash($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
$sourcePinLog=Join-Path $out 'source-pins.jsonl'
$emptyAttributes=Join-Path $work 'empty-git-attributes'
[IO.File]::WriteAllBytes($emptyAttributes,[byte[]]::new(0))
# git archive copies only source/geodata subtrees, so repo-root eol=lf rules are
# absent in the disposable patch target. Override only child Git commands.
$gitPatchFlags=@('-c','core.autocrlf=false','-c','core.eol=lf','-c','core.safecrlf=false','-c','apply.whitespace=nowarn','-c',("core.attributesFile="+$emptyAttributes),'apply','--whitespace=nowarn')
[ordered]@{coreAutocrlf=$false;coreEol='lf';coreSafeCrlf=$false;applyWhitespace='nowarn';isolatedEmptyAttributes=$true;globalConfigChanged=$false}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $out 'git-stage-policy.json') -Encoding utf8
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
  [ordered]@{started=$false;ownedProcessId=$null;timedOut=$false;treeKillRequested=$false;driverDrained=$false;actualExitCode=$null;stdoutComplete=$false;stderrComplete=$false;reason='global deadline before start'}|ConvertTo-Json|Set-Content -LiteralPath ($Log+'.owned-process.json') -Encoding utf8
  throw 'Bounded QA segment expired; incomplete native gate'
 }
 $ms=[Math]::Min($remaining,$MaxSeconds)*1000
 $si=[Diagnostics.ProcessStartInfo]::new()
 $si.FileName=$File;$si.WorkingDirectory=$At;$si.UseShellExecute=$false
 $si.RedirectStandardOutput=$true;$si.RedirectStandardError=$true
 foreach($a in $ArgumentVector){$si.ArgumentList.Add($a)}
 $p=$null
 $child=[ordered]@{started=$false;ownedProcessId=$null;timedOut=$false;treeKillRequested=$false;driverDrained=$false;actualExitCode=$null;stdoutComplete=$false;stderrComplete=$false}
 try{
  $p=[Diagnostics.Process]::Start($si);$child.started=$true;$child.ownedProcessId=$p.Id
  $stdout=$p.StandardOutput.ReadToEndAsync();$stderr=$p.StandardError.ReadToEndAsync()
  $finished=$p.WaitForExit($ms);$child.timedOut=-not $finished
  if(-not $finished){
   if(-not $p.HasExited){$child.treeKillRequested=$true;$p.Kill($true)}
   if(-not $p.WaitForExit(10000)){throw "Owned QA child driver did not drain after stop"}
  }
  $child.driverDrained=$p.HasExited
  if($p.HasExited){$child.actualExitCode=$p.ExitCode}
  if($stdout.Wait(2000)){
   [IO.File]::WriteAllText($Log+'.stdout.txt',$stdout.GetAwaiter().GetResult(),[Text.UTF8Encoding]::new($false));$child.stdoutComplete=$true
  }
  if($stderr.Wait(2000)){
   [IO.File]::WriteAllText($Log+'.stderr.txt',$stderr.GetAwaiter().GetResult(),[Text.UTF8Encoding]::new($false));$child.stderrComplete=$true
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
function Actual-Integer($v){return ($v -is [int] -or $v -is [long])}
function Exact-JobSnapshot($Snapshot,[long[]]$Pids){
 if($null -eq $Snapshot -or -not(Actual-Integer $Snapshot.limitFlags) -or -not(Actual-Integer $Snapshot.activeProcesses) -or
    -not(Actual-Integer $Snapshot.totalProcesses) -or $Snapshot.processIds -isnot [array]){return $false}
 foreach($id in $Snapshot.processIds){if(-not(Actual-Integer $id)){return $false}}
 return ($Snapshot.limitFlags -eq 0 -and $Snapshot.activeProcesses -eq $Pids.Count -and
         @($Snapshot.processIds).Count -eq $Pids.Count -and
         (($Snapshot.processIds|Sort-Object) -join ':') -ceq (($Pids|Sort-Object) -join ':'))
}
function Verified-ContainedDrain($App,$Driver){
 $job=$App.job
 if($null -eq $job -or -not(Actual-Integer $Driver.ownedProcessId) -or -not(Actual-Integer $App.ownedProcessId) -or
    -not(Actual-Integer $job.driverPid) -or $Driver.ownedProcessId -le 0 -or $App.ownedProcessId -le 0 -or
    $Driver.ownedProcessId -eq $App.ownedProcessId -or $job.driverPid -ne $Driver.ownedProcessId){return $false}
 foreach($k in @('attempted','handleCreated','driverAssigned','driverMemberVerified','initialVerified','appMember','launchVerified','drainVerified','handleClosed',
                  'prelaunchUnavailable','prelaunchCleanupVerified','prelaunchHadHandle','prelaunchMemberKnownFalse','prelaunchHandleClosed')){
  if($job.$k -isnot [bool]){return $false}
 }
 return ($job.attempted -eq $true -and $job.handleCreated -eq $true -and $job.driverAssigned -eq $true -and
    $job.driverMemberVerified -eq $true -and $job.prelaunchUnavailable -eq $false -and $job.prelaunchCleanupVerified -eq $false -and
    $null -eq $job.prelaunchReason -and $null -eq $job.prelaunchFailureCode -and $job.prelaunchHadHandle -eq $false -and
    $job.prelaunchMemberKnownFalse -eq $false -and $job.prelaunchHandleClosed -eq $false -and $job.error -ceq 'none' -and $job.launchMethod -ceq 'direct-associated' -and
    $job.initialVerified -eq $true -and $job.appMember -eq $true -and
    $job.launchVerified -eq $true -and $job.drainVerified -eq $true -and $job.handleClosed -eq $true -and
    (Exact-JobSnapshot $job.initial @([long]$Driver.ownedProcessId)) -and $job.initial.totalProcesses -eq 1 -and
    (Exact-JobSnapshot $job.launch @([long]$Driver.ownedProcessId,[long]$App.ownedProcessId)) -and $job.launch.totalProcesses -eq 2 -and
    (Exact-JobSnapshot $job.final @([long]$Driver.ownedProcessId)) -and $job.final.totalProcesses -ge $job.launch.totalProcesses)
}
function Test-VoidCleanupCallBinding{
 if(-not ('BatchAVoidCleanupCallControl' -as [type])){
  Add-Type @'
using System;
public static class BatchAVoidCleanupCallControl {
 public static void CloseOwnedJobOrThrow(IntPtr marker) {
  if(marker==IntPtr.Zero)throw new InvalidOperationException("batch-a-expected-managed-close-failure");
 }
}
'@
 }
 $controls=@(foreach($expectSuccess in @($true,$false)){
  $proof=[ordered]@{expectSuccess=$expectSuccess;returned=$false;caught=$false;expectedException=$false;continued=$false}
  $marker=if($expectSuccess){[IntPtr]1}else{[IntPtr]::Zero}
  try{}finally{
   try{
    [BatchAVoidCleanupCallControl]::CloseOwnedJobOrThrow($marker)
    $proof.returned=$true
   }catch{
    $proof.caught=$true;$cause=$_.Exception
    while($null -ne $cause){
     if($cause -is [InvalidOperationException] -and $cause.Message -ceq 'batch-a-expected-managed-close-failure'){
      $proof.expectedException=$true;break
     }
     $cause=$cause.InnerException
    }
   }finally{$proof.continued=$true}
  }
  $proof
 })
 [ordered]@{schema='batch-a-managed-void-cleanup-v1';powershell=$PSVersionTable.PSVersion.ToString();controls=$controls}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $out 'managed-void-cleanup-control.json') -Encoding utf8
 Must ($controls.Count -eq 2 -and $controls[0].expectSuccess -eq $true -and $controls[0].returned -eq $true -and $controls[0].caught -eq $false -and $controls[0].expectedException -eq $false -and $controls[0].continued -eq $true -and
  $controls[1].expectSuccess -eq $false -and $controls[1].returned -eq $false -and $controls[1].caught -eq $true -and $controls[1].expectedException -eq $true -and $controls[1].continued -eq $true) 'Managed void cleanup call binding/failure evidence not verified'
}

function Read-JSON([string]$File){
 $item=Get-Item -LiteralPath $File -Force
 Must (-not $item.PSIsContainer -and (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) -and $item.Length -gt 0 -and $item.Length -le 16MB) 'unsafe or oversized QA JSON'
 $raw=[IO.File]::ReadAllBytes($File);Must ($raw.Length -eq $item.Length) 'QA JSON length changed'
 [Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -ErrorAction Stop
}

# Actual parser-only gate. Never execute a driver to validate its syntax.
# Record all four scripts before failing, with bounded diagnostics even on red.
function Parse-ErrorRows($Errors){
 foreach($issue in @($Errors|Select-Object -First 16)){
  $message=[string]$issue.Message;$extentText=[string]$issue.Extent.Text
  if($message.Length -gt 512){$message=$message.Substring(0,512)}
  if($extentText.Length -gt 96){$extentText=$extentText.Substring(0,96)}
  [ordered]@{id=[string]$issue.ErrorId;message=$message;
    startLine=[int]$issue.Extent.StartLineNumber;startColumn=[int]$issue.Extent.StartColumnNumber;
    endLine=[int]$issue.Extent.EndLineNumber;endColumn=[int]$issue.Extent.EndColumnNumber;extent=$extentText}
 }
}
function Test-ActualPowerShellParser{
 $utf8=[Text.UTF8Encoding]::new($false,$true)
 $result=[ordered]@{schema='pr273-powershell-parse-v1';version=$PSVersionTable.PSVersion.ToString();files=@();priorTraffic=$null;oldLiteral=$null;newLiteral=$null;valueMatched=$false;valueSha256=$null;controlError=$null}
 $paths=@((Join-Path $root 'windows/tests/Test-DesktopInteraction.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch273QA.ps1'),
          (Join-Path $PSScriptRoot 'Test-TrafficUiCase.ps1'),(Join-Path $PSScriptRoot 'Test-TypedRefreshUiCase.ps1'))
 try{
  foreach($f in $paths){
   $file=Get-Item -LiteralPath (Canonical-SafePath $f) -Force
   Must (-not $file.PSIsContainer -and $file.Length -gt 0 -and $file.Length -le 256KB) 'bounded exact parser source required'
   $tokens=$null;$parseErrors=$null
   $null=[System.Management.Automation.Language.Parser]::ParseFile($file.FullName,[ref]$tokens,[ref]$parseErrors)
   $result.files+=@([ordered]@{name=$file.Name;sha256=FileHash $file.FullName;bytes=$file.Length;
      errorCount=@($parseErrors).Count;errors=@(Parse-ErrorRows $parseErrors)})
  }
  # Reconstruct exactly the historical full traffic source using only the
  # two delimiter bytes changed by this patch. Verify the actual #223 pin.
  # Build the smart apostrophe as a char, never inside a single-quoted literal.
  $tip='Latest cumulative bytes reported by this connection'+[char]0x2019+'s core (includes direct traffic). Not whole-PC usage. — means no reliable cumulative total.'
  $oldText=[string][char]39+$tip+[char]39
  $fixedText=[string][char]34+$tip+[char]34
  $currentPath=Canonical-SafePath (Join-Path $PSScriptRoot 'Test-TrafficUiCase.ps1')
  $current=$utf8.GetString([IO.File]::ReadAllBytes($currentPath))
  $idx=$current.IndexOf($fixedText,[StringComparison]::Ordinal)
  Must ($idx -ge 0 -and $idx -eq $current.LastIndexOf($fixedText,[StringComparison]::Ordinal)) 'exact unique corrected tooltip literal'
  $prior=$current.Substring(0,$idx)+$oldText+$current.Substring($idx+$fixedText.Length)
  $priorBytes=$utf8.GetBytes($prior)
  $priorSha=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($priorBytes)).ToLowerInvariant()
  Must ($priorBytes.Length -eq 33110 -and $priorSha -ceq '128e9c53f0d93516d96e6b8d7a93861ecb544a947a2799e5241e4cc1b9b5f480') 'exact historical full driver reconstruction'
  $tokens=$null;$parseErrors=$null
  $null=[System.Management.Automation.Language.Parser]::ParseInput($prior,[ref]$tokens,[ref]$parseErrors)
  $result.priorTraffic=[ordered]@{sha256=$priorSha;bytes=$priorBytes.Length;errorCount=@($parseErrors).Count;errors=@(Parse-ErrorRows $parseErrors)}
  $tokens=$null;$parseErrors=$null
  $null=[System.Management.Automation.Language.Parser]::ParseInput($oldText,[ref]$tokens,[ref]$parseErrors)
  $result.oldLiteral=[ordered]@{errorCount=@($parseErrors).Count;errors=@(Parse-ErrorRows $parseErrors)}
  $tokens=$null;$parseErrors=$null
  $fixedAst=[System.Management.Automation.Language.Parser]::ParseInput($fixedText,[ref]$tokens,[ref]$parseErrors)
  $result.newLiteral=[ordered]@{errorCount=@($parseErrors).Count;errors=@(Parse-ErrorRows $parseErrors)}
  # Inspect actual literal AST, not execution or string reconstruction alone.
  if($fixedAst.EndBlock.Statements.Count -eq 1 -and $fixedAst.EndBlock.Statements[0] -is [System.Management.Automation.Language.PipelineAst] -and
     $fixedAst.EndBlock.Statements[0].PipelineElements.Count -eq 1){
   $element=$fixedAst.EndBlock.Statements[0].PipelineElements[0]
   if($element -is [System.Management.Automation.Language.CommandExpressionAst]){
    $expr=$element.Expression
    if($expr -is [System.Management.Automation.Language.StringConstantExpressionAst] -or
       ($expr -is [System.Management.Automation.Language.ExpandableStringExpressionAst] -and $expr.NestedExpressions.Count -eq 0)){
     $result.valueMatched=($expr.Value -ceq $tip)
     $result.valueSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($utf8.GetBytes($expr.Value))).ToLowerInvariant()
    }
   }
  }
 }catch{
  $message=[string]$_.Exception.Message;if($message.Length -gt 512){$message=$message.Substring(0,512)}
  $result.controlError=$message
 }finally{
  $result|ConvertTo-Json -Depth 12|Set-Content -LiteralPath (Join-Path $out 'powershell-parse-proof.json') -Encoding utf8
  foreach($entry in $result.files){
   foreach($issue in $entry.errors){Write-Host ("PowerShell parser {0}: {1}:{2} {3}: {4}" -f $entry.name,$issue.startLine,$issue.startColumn,$issue.id,$issue.message)}
  }
  if($null -ne $result.priorTraffic){foreach($issue in $result.priorTraffic.errors){Write-Host ("Expected HISTORICAL RED {0}:{1} {2}: {3}" -f $issue.startLine,$issue.startColumn,$issue.id,$issue.message)}}
 }
 Must ($null -eq $result.controlError -and $result.files.Count -eq 4 -and @($result.files|Where-Object {$_.errorCount -ne 0}).Count -eq 0 -and
   $null -ne $result.priorTraffic -and $result.priorTraffic.errorCount -gt 0 -and $null -ne $result.oldLiteral -and $result.oldLiteral.errorCount -gt 0 -and
   $null -ne $result.newLiteral -and $result.newLiteral.errorCount -eq 0 -and $result.valueMatched -eq $true -and
   $result.valueSha256 -ceq '04644fb060548bd6404073976c19a1e37316c5d5f7e6e42b34a7d64ab6e713dd') 'Actual PowerShell syntax or exact red/green literal gate failed; parser receipt preserved'
 Write-Host ("Actual PowerShell "+$result.version+": all four ParseFile inputs green; exact historical full driver and broken literal red; corrected literal exact Unicode green")
}

function Require-OverlayPins([string]$Copy,$kind,[bool]$Applied,[string]$Stage){
 foreach($pin in $inputPins.overlays.$kind.pins){
  $path=Join-Path $Copy $pin.path
  if($Applied){Require-Hash $path $pin.newSHA256 $pin.newBytes $Stage}
  elseif($null -eq $pin.oldSHA256){Must (-not(Test-Path -LiteralPath $path)) 'QA-only file remains in reversed product copy';Add-SourcePin ([ordered]@{stage=$Stage;file=$pin.path;expectedAbsent=$true;exists=$false;matched=$true})}
  else{Require-Hash $path $pin.oldSHA256 $pin.oldBytes $Stage}
 }
}
function Copy-CaseEvidence([string]$Source,[string]$Target){
 $null=Strict-Child $Source $evidenceBase.FullName;$null=Strict-Child $Target $out
 if(-not (Test-Path -LiteralPath $Source -PathType Container)){return}
 Must (-not(Test-Path -LiteralPath $Target)) 'case evidence destination not fresh'
 New-Item -ItemType Directory -Path $Target|Out-Null

 $base=(Get-Item -LiteralPath $Source -Force);Must (($base.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) 'reparse case evidence root'
 $unexpected=@()
 foreach($item in (Get-ChildItem -LiteralPath $Source -Force)){

  $approved=$item.Name -cmatch '^(app-process-final\.json|case-(body-)?exit\.txt|(?:traffic|typed-refresh)-native-trace\.jsonl|app-(?:case-(?:complete|failed)|ready|held-request-[1-3]|operation-[1-3]|operation-failed-[1-3]|capture-[0-9]{2}[ab]?-[a-z-]+)\.json|(?:[0-9]{2}[ab]?-[a-z-]+|ready|operation-[1-3]|review-[1-3]|hold-(?:library|home|chain|routes|settings|sync)|before-observer-domain-expand)\.(?:png|uia\.json)|(?:actual-row-peers|actual-hold-peers|actual-owned-escape|retired-row-[1-3]|post-close-durable-hashes|domain-expanded-before-hold|domain-expanded-after-hold)\.json)$'
  if(-not $approved -or $item.PSIsContainer -or (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) -or $item.Length -gt 16MB){$unexpected+=@($item.Name);continue}

  $bytes=[IO.File]::ReadAllBytes($item.FullName);Must ($bytes.LongLength -eq $item.Length) 'case evidence changed while copying'
  $targetPath=Join-Path $Target $item.Name
  $stream=[IO.File]::Open($targetPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  try{$stream.Write($bytes,0,$bytes.Length)}finally{$stream.Dispose()}
  Must ((FileHash $targetPath) -ceq (FileHash $item.FullName)) 'case evidence copy mismatch'
 }
 Must ($unexpected.Count -eq 0) 'Unexpected evidence member withheld (no upload); native gate red'
}
# Red-only bounded salvage. Proven main-driver drain is NOT proof its app or
# descendants drained. No raw data root or arbitrary file is read, no success credit.
function Preserve-RedDiagnostic([string]$CaseRoot,[string]$Target,[string]$Log,[string]$Kind){
 $info=[ordered]@{diagnosticOnly=$true;actualDriverDrained=$false;descendantDrainClaim=$false;members=@();reason='driver drain not proved'}
 try{
  $driver=Read-JSON (Strict-Child ($Log+'.owned-process.json') $out)
  if($driver.started -isnot [bool] -or -not $driver.started -or $driver.driverDrained -isnot [bool] -or -not $driver.driverDrained -or -not(Actual-Integer $driver.ownedProcessId) -or $driver.ownedProcessId -le 0){return}
  $info.actualDriverDrained=$true;$info.reason='red-case diagnostic only'
  $null=Strict-Child $CaseRoot $caseBase.FullName
  if(-not (Test-Path -LiteralPath $CaseRoot -PathType Container)){return}
  $null=Strict-Child $Target $out
  if(-not(Test-Path -LiteralPath $Target)){New-Item -ItemType Directory -Path $Target|Out-Null}
  $traceName=if($Kind -ceq 'traffic'){'traffic-native-trace.jsonl'}else{'typed-refresh-native-trace.jsonl'}
  foreach($name in @($traceName,'startup.txt')){
   $record=[ordered]@{name=$name;preserved=$false;stable=$false;reason='not present'}
   try{
    $path=Strict-Child (Join-Path $CaseRoot $name) $CaseRoot
    if(Test-Path -LiteralPath $path -PathType Leaf){
     $i=Get-Item -LiteralPath $path -Force
     $cap=if($name -ceq 'startup.txt'){64KB}else{2MB}
     Must (-not $i.PSIsContainer -and $i.Length -gt 0 -and $i.Length -le $cap -and (($i.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0)) 'unsafe red diagnostic'
     # A bounded stream read prevents an actively growing file from escaping the cap;
     # a second bounded read checks stability, not final app/descendant drain.
     $raw=[IO.FileStream]::new($path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::ReadWrite)
     try{
      $size=$raw.Length;Must ($size -gt 0 -and $size -le $cap) 'red diagnostic size changed'
      $bytes=[byte[]]::new([int]$size);$raw.ReadExactly($bytes,0,$bytes.Length)
      $sameLength=$raw.Length -eq $size
      $raw.Position=0;$second=[byte[]]::new([int]$size);$raw.ReadExactly($second,0,$second.Length)
      $stable=$sameLength -and $raw.Length -eq $size -and ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)) -ceq [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($second)))
     }finally{$raw.Dispose()}
     $dest=Strict-Child (Join-Path $Target ('parent-red-recovered-'+$name)) $Target
     $stream=[IO.File]::Open($dest,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
     try{$stream.Write($bytes,0,$bytes.Length)}finally{$stream.Dispose()}
     $sha=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
     Must ((FileHash $dest) -ceq $sha) 'red diagnostic copy mismatch'
     $record.preserved=$true;$record.stable=[bool]$stable;$record.reason='diagnostic snapshot';$record['sha256']=$sha;$record['bytes']=$size
    }
   }catch{$record.reason='withheld, incomplete, or unsafe diagnostic'}
   $info.members+=@($record)
  }
 }catch{$info.reason='red diagnostic unavailable or uncertain'}
 finally{
  try{
   $null=Strict-Child $Target $out
   if(-not(Test-Path -LiteralPath $Target)){New-Item -ItemType Directory -Path $Target|Out-Null}
   $report=Strict-Child (Join-Path $Target 'parent-red-diagnostic.json') $Target
   $raw=[Text.UTF8Encoding]::new($false).GetBytes(($info|ConvertTo-Json -Depth 8))
   $stream=[IO.File]::Open($report,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
   try{$stream.Write($raw,0,$raw.Length)}finally{$stream.Dispose()}
  }catch{Write-Warning 'Red diagnostic receipt unavailable; failure remains red'}
 }
}
function Verify-Case([string]$Name,[string]$Kind,[string]$CaseRoot,[string]$Target,[string]$Log){
 $driver=Read-JSON ($Log+'.owned-process.json');$app=Read-JSON (Join-Path $Target 'app-process-final.json')
 foreach($k in @('started','driverDrained','stdoutComplete','stderrComplete')){Must ($driver.$k -is [bool] -and $driver.$k -eq $true) 'driver drain proof'}
 foreach($k in @('timedOut','treeKillRequested')){Must ($driver.$k -is [bool] -and $driver.$k -eq $false) 'driver timeout/kill not acceptable'}
 foreach($k in @('startAttempted','started','drained','cleanupCompleted','normalClose','bodyCompleted')){Must ($app.$k -is [bool] -and $app.$k -eq $true) 'app final proof'}
 foreach($k in @('cleanupKillRequested','cleanupKillFailed','unsafeContinuation')){Must ($app.$k -is [bool] -and $app.$k -eq $false) 'app kill/uncertain not acceptable'}
 Must ((Actual-Integer $driver.actualExitCode) -and (Actual-Integer $app.actualExitCode) -and $driver.actualExitCode -eq 0 -and $app.actualExitCode -eq 0 -and $null -eq $app.primaryFailure -and $app.finalizationErrors -is [array] -and $app.finalizationErrors.Count -eq 0 -and (Verified-ContainedDrain $app $driver)) 'actual full contained no-fallback drain'
 Must (([IO.File]::ReadAllText((Join-Path $Target 'case-exit.txt'),[Text.Encoding]::UTF8)).StartsWith('PASS:')) 'actual complete case marker'
 $traceName=if($Kind -ceq 'traffic'){'traffic-native-trace.jsonl'}else{'typed-refresh-native-trace.jsonl'}
 $source=Strict-Child (Join-Path $CaseRoot $traceName) $CaseRoot;$copy=Strict-Child (Join-Path $Target $traceName) $Target
 $a=Get-Item -LiteralPath $source -Force;$b=Get-Item -LiteralPath $copy -Force
 Must (($a.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and ($b.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and
     $a.Length -gt 0 -and $a.Length -le 2MB -and $a.Length -eq $b.Length -and (FileHash $source) -ceq (FileHash $copy)) 'actual canonical trace missing/mismatch'
 [ordered]@{case=$Name;normalDrainVerified=$true;canonicalTraceMatched=$true;canonicalTraceSHA256=FileHash $copy;sourceTraceSHA256=FileHash $source;traceBytes=$a.Length}|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $Target 'parent-case-proof.json') -Encoding utf8
 return [ordered]@{app=$app;driver=$driver}
}

$before=Manifest $ordinary
$before|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'ordinary-before.json') -Encoding utf8
$ordinaryDll=Join-Path $ordinary 'Weave.Windows.dll'
$ordinarySha=FileHash $ordinaryDll
try{
 Must ((Git-Value @('rev-parse','HEAD:windows/src')) -ceq '883b3bb78fc6a2eb72983c10bd6e9129d1a45b2a') 'Exact #273 product source drift'
 Must ((Git-Value @('rev-parse','HEAD:app/src/main/assets/geodata')) -ceq '0c774b99cbbb27e05bdfeee872c96c0b0e0cd132') 'Exact geodata drift'
 Must ((Git-Value @('rev-parse','HEAD:.github/workflows/windows-preview.yml')) -ceq '78fe541f69903ab02f2672f5cd195af07e761510') 'Workflow mutation forbidden'
 Must ((Git-Value @('rev-parse','HEAD:windows/tests/Weave.ServiceProbe/Program.cs')) -ceq '61532cb370d3e60e21852170ea6077c292edd63d') 'Ordinary service fixture drift'
 $parents=@((Git-Value @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)})
 Must ($parents.Count -eq 1 -and $parents[0] -ceq '9f73d7a94516d6adcc727b60dc7aac6ba3f3fc15') 'QA branch single exact #273 parent required'
 & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata windows/tests/Weave.ServiceProbe .github/workflows/windows-preview.yml
 Must ($LASTEXITCODE -eq 0) 'Tracked product drift'
 Require-Hash (Join-Path $PSScriptRoot 'source-pins.json') '46dc1923591dde7410350250481ef1d89a9ef143e6262d4d372e3f9249126ebc' 4660 'input-manifest'
 $inputPins=Read-JSON (Join-Path $PSScriptRoot 'source-pins.json')
 Must ($inputPins.base -ceq '9f73d7a94516d6adcc727b60dc7aac6ba3f3fc15' -and $inputPins.tree -ceq 'acf6a023f9f0841f88b1e3bf2e6ba892e57cd73e') 'input manifest candidate drift'
 foreach($file in $inputPins.files.PSObject.Properties){Require-Hash (Join-Path $PSScriptRoot $file.Name) $file.Value.sha256 $file.Value.bytes 'qa-file'}
 Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'source-pins.json') -Destination (Join-Path $out 'source-input-pins.json')
 Test-ActualPowerShellParser
 Test-VoidCleanupCallBinding
 Run-Owned python @('-X','utf8',(Join-Path $PSScriptRoot 'aggregate-native-raw.py'),'--self-test') $work (Join-Path $out 'aggregate-pure-preflight') 20
 $archive=Join-Path $work 'exact-product.zip'
 Run-Owned git @('-C',$root,'archive','--format=zip','-o',$archive,'HEAD','windows/src/Weave.Windows','windows/src/Weave.Windows.Core','app/src/main/assets/geodata') $root (Join-Path $out 'archive') 45
 foreach($kind in @('traffic','typed')){
  $copy=Join-Path $work ($kind+'-source');Expand-Archive -LiteralPath $archive -DestinationPath $copy
  $ui=Join-Path $copy 'windows/src/Weave.Windows';$patch=Join-Path $PSScriptRoot $inputPins.overlays.$kind.patch
  Require-OverlayPins $copy $kind $false ($kind+'-candidate-archive')
  Run-GitApply @('--check',$patch) $copy (Join-Path $out ($kind+'-overlay-check'))
  Run-GitApply @($patch) $copy (Join-Path $out ($kind+'-overlay-apply'))
  Require-OverlayPins $copy $kind $true ($kind+'-overlay-applied')
  Run-GitApply @('-R','--check',$patch) $copy (Join-Path $out ($kind+'-overlay-reverse-check'))
  Run-GitApply @('-R',$patch) $copy (Join-Path $out ($kind+'-overlay-reverse'))
  Require-OverlayPins $copy $kind $false ($kind+'-overlay-reversed')
  Run-GitApply @('--check',$patch) $copy (Join-Path $out ($kind+'-overlay-reapply-check'))
  Run-GitApply @($patch) $copy (Join-Path $out ($kind+'-overlay-reapply'))
  Require-OverlayPins $copy $kind $true ($kind+'-overlay-reapplied')
  Must (-not(Test-Path -LiteralPath (Join-Path $ui 'runtime/mihomo.exe'))) 'Unexpected real core in QA source'
  $publish=Join-Path $work ($kind+'-publish')
  Run-Owned dotnet @('msbuild',(Join-Path $ui 'Weave.Windows.csproj'),'/restore','/t:Publish','/p:Configuration=Release','/p:Platform=x64','/p:RuntimeIdentifier=win-x64','/p:SelfContained=true',("/p:PublishDir="+$publish+[IO.Path]::DirectorySeparatorChar)) $copy (Join-Path $out ($kind+'-build')) 235
  Require-OverlayPins $copy $kind $true ($kind+'-post-build')
  Run-GitApply @('-R','--check',$patch) $copy (Join-Path $out ($kind+'-post-build-reverse-check'))
  Run-GitApply @('-R',$patch) $copy (Join-Path $out ($kind+'-post-build-reverse'))
  Require-OverlayPins $copy $kind $false ($kind+'-post-build-reversed')
  $qaDll=FileHash (Join-Path $publish 'Weave.Windows.dll');$qaExe=FileHash (Join-Path $publish 'Weave.Windows.exe')
  Must ($qaDll -cne $ordinarySha) 'QA DLL equals ordinary product'
  $qaManifest=Manifest $publish
  Must (@($qaManifest|Where-Object {$_.path -like '*mihomo.exe' -or $_.path -like '*Weave.Core.Service.exe'}).Count -eq 0) 'Unexpected real core/service in QA publish'
  $qaManifest|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out ($kind+'-publish-before.json')) -Encoding utf8
  $buildPins[$kind]=[ordered]@{dll=$qaDll;exe=$qaExe;patch=FileHash $patch;manifest=FileHash (Join-Path $out ($kind+'-publish-before.json'))}
  if($kind -ceq 'traffic'){
   $cases=@('full|en|wide','full|zh|compact','localization|en|compact','localization|zh|wide')
  }else{
   $cases=@('selected-all|en|wide','review-persistence|zh|compact','stale|en|wide','cancel|zh|compact','observer|en|wide','reopen-selected-all|en|wide','reopen-cancel|zh|compact','reopen-observer|en|wide')
  }
  foreach($entry in $cases){
   $caseMode,$locale,$layout=$entry.Split('|')
   $name=if($kind -ceq 'traffic'){$kind+'-'+$caseMode+'-'+$locale+'-'+$layout}else{$kind+'-'+$caseMode}
   Must ($expectedCases -ccontains $name) 'Unexpected QA case'
   $caseRoot=Join-Path $caseBase.FullName $name;$caseEvidence=Join-Path $evidenceBase.FullName $name;$target=Join-Path $out $name;$log=Join-Path $out ($name+'-driver')
   Must (-not(Test-Path -LiteralPath $caseRoot) -and -not(Test-Path -LiteralPath $caseEvidence) -and -not(Test-Path -LiteralPath $target)) 'Fresh case roots required'
   $driverScript=if($kind -ceq 'traffic'){'Test-TrafficUiCase.ps1'}else{'Test-TypedRefreshUiCase.ps1'}
   $mode=$caseMode;$extra=@();$prior=$null
   if($caseMode.StartsWith('reopen-')){
    $sourceMode=$caseMode.Substring(7);$sourceName='typed-'+$sourceMode
    $prior=$predecessors[$sourceName];Must ($null -ne $prior -and $prior.verified -eq $true) 'No actual verified prior drain for reopen'
    $mode='reopen'
    $extra=@('-ReopenFrom',$prior.caseRoot,'-ExpectedReopenReceipt',$prior.postClose,'-ExpectedReopenReceiptSha256',$prior.postCloseSHA256,
     '-ExpectedPredecessorMode',$sourceMode,'-ExpectedPredecessorCase',$sourceName)
   }
   $failed=$false
   Must ((FileHash (Join-Path $publish 'Weave.Windows.dll')) -ceq $qaDll -and (FileHash (Join-Path $publish 'Weave.Windows.exe')) -ceq $qaExe) 'QA binary pre-case drift'
   try{
    $max=if($kind -ceq 'traffic' -and $mode -ceq 'full'){185}elseif($mode -ceq 'reopen'){50}elseif($kind -ceq 'typed'){105}else{65}
    $driverArgs=@('-NoProfile','-File',(Join-Path $PSScriptRoot $driverScript),'-AppPath',(Join-Path $publish 'Weave.Windows.exe'),'-ExpectedAppSha256',$qaExe,
      '-CaseRoot',$caseRoot,'-EvidenceRoot',$caseEvidence,'-Mode',$mode,'-Locale',$locale,'-Layout',$layout)+$extra
    Run-Owned pwsh $driverArgs $work $log $max
   }catch{
    $failed=$true
    Write-Warning ("Native driver red: "+$name)
   }
   try{
    Copy-CaseEvidence $caseEvidence $target
    if($failed){throw 'Actual child red or not drained; hard stop, raw diagnostic evidence preserved'}
    $caseProof=Verify-Case $name $kind $caseRoot $target $log
    Must ((FileHash (Join-Path $publish 'Weave.Windows.dll')) -ceq $qaDll -and (FileHash (Join-Path $publish 'Weave.Windows.exe')) -ceq $qaExe) 'QA binary post-case drift'
    if($null -ne $prior){
      [ordered]@{sourceCase=$sourceName;sourceMode=$sourceMode;targetCase=$name;normalDrainVerified=$true;postCloseSHA256=$prior.postCloseSHA256;
        appFinalSHA256=$prior.appFinalSHA256;driverSHA256=$prior.driverSHA256}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $target 'reopen-parent-proof.json') -Encoding utf8
    }
    if($kind -ceq 'typed' -and $mode -cin @('selected-all','cancel','observer')){
      $pc=Join-Path $caseEvidence 'post-close-durable-hashes.json';$closed=Read-JSON $pc
      Must ($closed.synthetic -eq $true -and $closed.actualJobDrain -eq $true -and $closed.drained -eq $true -and $closed.mode -ceq $mode -and $closed.caseName -ceq $name) 'actual closed predecessor proof'
      $keys=@($closed.hashes.PSObject.Properties.Name|Sort-Object)
      Must (($keys -join ':') -ceq 'app-routes.bin:preferences.bin:subscriptions.bin') 'exact three synthetic predecessor hash keys'
      foreach($key in $keys){Must ($closed.hashes.$key -is [string] -and $closed.hashes.$key -cmatch '^[0-9a-f]{64}$') 'exact synthetic predecessor hash value'}
      Must ((FileHash $pc) -ceq (FileHash (Join-Path $target 'post-close-durable-hashes.json'))) 'predecessor receipt copy mismatch'
      $predecessors[$name]=[ordered]@{verified=$true;caseRoot=$caseRoot;postClose=$pc;postCloseSHA256=FileHash $pc;
       appFinalSHA256=FileHash (Join-Path $target 'app-process-final.json');driverSHA256=FileHash ($log+'.owned-process.json')}
    }
    $caseResults+=@([ordered]@{name=$name;status='passed'})
   }catch{
    Preserve-RedDiagnostic $caseRoot $target $log $kind
    $caseResults+=@([ordered]@{name=$name;status='unsafe-stop'})
    Write-Matrix
    throw
   }
   Write-Matrix
  }
  $afterPublish=Manifest $publish
  $afterPublish|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out ($kind+'-publish-after.json')) -Encoding utf8
  Must ((FileHash (Join-Path $out ($kind+'-publish-before.json'))) -ceq (FileHash (Join-Path $out ($kind+'-publish-after.json')))) 'Exact separate QA publication drift'
 }
 $buildPins|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $out 'qa-build-pins.json') -Encoding utf8
 Copy-Item -LiteralPath (Join-Path $root 'windows/artifacts/test-results/core-tests.trx') -Destination (Join-Path $out 'ordinary-core-tests.trx')
 Write-Matrix
 Must ($caseResults.Count -eq 12 -and @($caseResults|Where-Object {$_.status -ceq 'passed'}).Count -eq 12) 'Native case matrix incomplete/red'
 $after=Manifest $ordinary
 $after|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'ordinary-after.json') -Encoding utf8
 Must ((FileHash (Join-Path $out 'ordinary-before.json')) -ceq (FileHash (Join-Path $out 'ordinary-after.json'))) 'Ordinary product bytes changed'
 Run-Owned python @('-X','utf8',(Join-Path $PSScriptRoot 'aggregate-native-raw.py'),'--raw-root',$out,'--manifest-sha256','46dc1923591dde7410350250481ef1d89a9ef143e6262d4d372e3f9249126ebc','--expected-core',(Join-Path $PSScriptRoot 'expected-core-796.json'),'--output',(Join-Path $out 'native-receipt.json')) $work (Join-Path $out 'strict-aggregate') 60
 Must (Test-Path -LiteralPath (Join-Path $out 'native-receipt.json') -PathType Leaf) 'No actual strict aggregate receipt'
 Run-Owned python @('-X','utf8',(Join-Path $PSScriptRoot 'aggregate-native-raw.py'),'--raw-root',$out,'--manifest-sha256','46dc1923591dde7410350250481ef1d89a9ef143e6262d4d372e3f9249126ebc','--expected-core',(Join-Path $PSScriptRoot 'expected-core-796.json'),'--output',(Join-Path $out 'native-receipt.json'),'--check') $work (Join-Path $out 'strict-aggregate-replay') 60
}finally{
 try{Write-Matrix}
 finally{
  $buildPins|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $out 'qa-build-pins-final.json') -Encoding utf8
  $final=Manifest $ordinary
  $final|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'ordinary-final.json') -Encoding utf8
  Must ((FileHash (Join-Path $out 'ordinary-before.json')) -ceq (FileHash (Join-Path $out 'ordinary-final.json'))) 'Ordinary product bytes changed in native QA'
  Must ((FileHash $ordinaryDll) -ceq $ordinarySha) 'Ordinary DLL changed'
  & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata windows/tests/Weave.ServiceProbe .github/workflows/windows-preview.yml
  Must ($LASTEXITCODE -eq 0) 'Tracked ordinary product mutated'
 }
}
