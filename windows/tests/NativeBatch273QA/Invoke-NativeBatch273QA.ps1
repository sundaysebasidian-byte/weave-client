
param([Parameter(Mandatory)][string]$OrdinaryAppPath,[Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -cne 'push' -or $env:GITHUB_RUN_ATTEMPT -cne '1' -or
  $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-278-route-health-rate-1227-v2-archive-sdk' -or $env:GITHUB_WORKFLOW -ne 'Windows preview'){
 throw 'Native QA requires the one authorized isolated Windows preview push'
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

# No remote token, event body or unrelated payload fields are copied or logged.
# Require the actual single non-forced advancement from the reviewed product
# parent before touching QA source/build/case roots. The workflow job guard
# independently enforces the same route.
function Read-ExactPushEvent {
 $tmp=Canonical-SafePath (Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
 $file=Strict-Child $env:GITHUB_EVENT_PATH $tmp
 $info=Get-Item -LiteralPath $file -Force
 if($info.PSIsContainer -or ($info.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or $info.Length -lt 1 -or $info.Length -gt 2MB){throw 'Unsafe bounded GitHub push event file'}
 $raw=[IO.File]::ReadAllBytes($file)
 if($raw.Length -ne $info.Length){throw 'GitHub event file changed during read'}
 $event=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -ErrorAction Stop
 $head=& git -C $root rev-parse HEAD
 if($LASTEXITCODE -ne 0){throw 'Unable to bind actual checkout HEAD'}
 $head=($head -join "`n").Trim()
 if($head -cnotmatch '^[0-9a-f]{40}$' -or $env:GITHUB_SHA -cne $head -or
    $event.ref -cne 'refs/heads/windows/qa-278-route-health-rate-1227-v2-archive-sdk' -or $event.repository.full_name -cne 'sundaysebasidian-byte/weave-client' -or
    $event.before -cne 'c7534e7f6c00416b01c1dfa5c2ad1539248e63ef' -or $event.after -cne $head -or
    $event.created -isnot [bool] -or $event.created -ne $false -or
    $event.deleted -isnot [bool] -or $event.deleted -ne $false -or
    $event.forced -isnot [bool] -or $event.forced -ne $false){throw 'Not the exact expected non-forced isolated QA ref advancement'}
 return [ordered]@{event='push';runAttempt=1;repository='sundaysebasidian-byte/weave-client';ref='refs/heads/windows/qa-278-route-health-rate-1227-v2-archive-sdk';before=$event.before;after=$head;created=$false;deleted=$false;forced=$false;verified=$true}
}
$pushEvent=Read-ExactPushEvent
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
$expectedCases=@('traffic-saturation-zh-compact','traffic-full-en-wide','traffic-full-zh-compact','traffic-localization-en-compact','traffic-localization-zh-wide','traffic-rate-freshness-en-wide','traffic-rate-freshness-zh-compact','traffic-rate-freshness-en-compact','traffic-rate-freshness-zh-wide','typed-selected-all','typed-review-persistence','typed-stale','typed-cancel','typed-observer','typed-reopen-selected-all','typed-reopen-cancel','typed-reopen-observer')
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
function Read-JSON([string]$File){
 $item=Get-Item -LiteralPath $File -Force
 Must (-not $item.PSIsContainer -and (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) -and $item.Length -gt 0 -and $item.Length -le 16MB) 'unsafe or oversized QA JSON'
 $raw=[IO.File]::ReadAllBytes($File);Must ($raw.Length -eq $item.Length) 'QA JSON length changed'
 [Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -ErrorAction Stop
}

# Exact early gate was executed once in the unchanged workflow's setup
# boundary step. Bind actual raw files to this checkout before using them.
function Require-EarlyPreflight {
 $early=Canonical-SafePath (Join-Path $root 'windows/artifacts/setup-boundary-tests/native-batch-273-preflight')
 $names=@('powershell-parse-proof.json','managed-void-cleanup-control.json','license-preflight.json','LICENSE-Mihomo.txt','early-preflight.json')
 foreach($n in $names){
  $file=Strict-Child (Join-Path $early $n) $early
  $meta=Get-Item -LiteralPath $file -Force
  Must (-not $meta.PSIsContainer -and $meta.Length -gt 0 -and $meta.Length -le 2MB) 'Unsafe early gate evidence file'
  $target=Strict-Child (Join-Path $out $n) $out
  Must (-not(Test-Path -LiteralPath $target)) 'Early proof destination not fresh'
  Copy-Item -LiteralPath $file -Destination $target
  Must ((FileHash $file) -ceq (FileHash $target)) 'Early evidence changed in transfer'
 }
 $proof=Read-JSON (Join-Path $out 'early-preflight.json')
 $parse=Read-JSON (Join-Path $out 'powershell-parse-proof.json')
 $managed=Read-JSON (Join-Path $out 'managed-void-cleanup-control.json')
 Must ($proof.schema -ceq 'pr273-early-preflight-push-v1' -and $proof.result -ceq 'PASS' -and $proof.head -ceq (Git-Value @('rev-parse','HEAD')) -and
  $proof.parent -ceq 'c7534e7f6c00416b01c1dfa5c2ad1539248e63ef' -and $proof.tree -ceq '2f37fc63c99f9b449b0b479e68fc51a6bb35c347' -and
  $proof.parserSha256 -ceq (FileHash (Join-Path $out 'powershell-parse-proof.json')) -and
  $proof.managedSha256 -ceq (FileHash (Join-Path $out 'managed-void-cleanup-control.json')) -and
  $proof.licenseReceiptSha256 -ceq (FileHash (Join-Path $out 'license-preflight.json')) -and
  $proof.licenseSha256 -ceq '3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986' -and
  (FileHash (Join-Path $out 'LICENSE-Mihomo.txt')) -ceq $proof.licenseSha256 -and
  $proof.powershell -ceq $PSVersionTable.PSVersion.ToString() -and $parse.version -ceq $proof.powershell -and $managed.powershell -ceq $proof.powershell) 'Actual bound early proof mismatch'
 $expectedPushKeys=@('event','runAttempt','repository','ref','before','after','created','deleted','forced','verified')
 Must (@($proof.pushEvent.PSObject.Properties.Name).Count -eq $expectedPushKeys.Count) 'Exact early push receipt fields'
 foreach($key in $expectedPushKeys){
  $expected=$pushEvent[$key];$actual=$proof.pushEvent.$key
  if($expected -is [bool]){Must ($actual -is [bool] -and $actual -eq $expected) 'Exact early push Boolean proof'}
  elseif($expected -is [int]){Must ((Actual-Integer $actual) -and $actual -eq $expected) 'Exact early first-attempt integer proof'}
  else{Must ($actual -is [string] -and $actual -ceq $expected) 'Exact early push identity proof'}
 }
 $paths=@((Join-Path $root 'windows/tests/Test-SetupBoundary.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch273Preflight.ps1'),
          (Join-Path $root 'windows/build.ps1'),(Join-Path $root 'windows/tests/Test-DesktopInteraction.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch273QA.ps1'),
          (Join-Path $PSScriptRoot 'Test-TrafficUiCase.ps1'),(Join-Path $PSScriptRoot 'Test-TypedRefreshUiCase.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch278Core.ps1'))
 Must ($parse.files.Count -eq $paths.Count -and $null -eq $parse.controlError -and $parse.valueMatched -eq $true -and
  $parse.priorTraffic.errorCount -gt 0 -and $parse.oldLiteral.errorCount -gt 0 -and $parse.newLiteral.errorCount -eq 0) 'Early parser did not pass'
 for($i=0;$i -lt $paths.Count;$i++){
  $f=Get-Item -LiteralPath (Canonical-SafePath $paths[$i]) -Force;$r=$parse.files[$i]
  Must ($r.name -ceq $f.Name -and $r.errorCount -eq 0 -and @($r.errors).Count -eq 0 -and $r.sha256 -ceq (FileHash $f.FullName) -and
   $r.bytes -eq $f.Length) 'Early parser source changed since gate'
 }
 Must ($managed.schema -ceq 'batch-a-managed-void-cleanup-v1' -and $managed.controls.Count -eq 2 -and
  $managed.controls[0].expectSuccess -eq $true -and $managed.controls[0].returned -eq $true -and $managed.controls[0].caught -eq $false -and
  $managed.controls[0].expectedException -eq $false -and $managed.controls[0].continued -eq $true -and $managed.controls[1].expectSuccess -eq $false -and
  $managed.controls[1].returned -eq $false -and $managed.controls[1].caught -eq $true -and $managed.controls[1].expectedException -eq $true -and
  $managed.controls[1].continued -eq $true) 'Early managed proof mismatch'
 Write-Host 'Reused exact early actual parser and managed proof; no duplicate execution'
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

  $approved=$item.Name -cmatch '^(app-process-final\.json|case-(body-)?exit\.txt|(?:traffic|typed-refresh)-native-trace\.jsonl|app-(?:case-(?:complete|failed)|ready|held-request-[1-3]|operation-[1-3]|operation-failed-[1-3]|(?:capture|viewport-final)-[0-9]{2}[ab]?-[a-z-]+)\.json|(?:[0-9]{2}[ab]?-[a-z-]+|ready|operation-[1-3]|review-[1-3]|hold-(?:library|home|chain|routes|settings|sync)|before-observer-domain-expand|red-(?:case|startup|[0-9]{2}[ab]?-[a-z-]+))\.(?:png|uia\.json)|(?:viewport-initial|viewport-probe-[0-9]{2}[ab]?-[a-z-]+|actual-row-peers|actual-hold-peers|actual-owned-escape|ipc-signals|observer-toast-dismiss|typed-viewport-diagnostic|retired-row-[1-3]|post-close-durable-hashes|domain-expanded-before-hold|domain-expanded-after-hold)\.json)$'
  $newRateEvidence=@('app-rate-phases.json','app-rate-hover-rate-positive.json','app-capture-rate-positive.json','app-viewport-final-rate-positive.json','app-rate-state-rate-positive.json','app-rate-final-rate-positive.json','viewport-probe-rate-positive.json','rate-positive.png','rate-positive.uia.json','red-rate-positive.png','red-rate-positive.uia.json','app-capture-rate-failed.json','app-viewport-final-rate-failed.json','app-rate-state-rate-failed.json','app-rate-final-rate-failed.json','viewport-probe-rate-failed.json','rate-failed.png','rate-failed.uia.json','red-rate-failed.png','red-rate-failed.uia.json','app-capture-rate-zero.json','app-viewport-final-rate-zero.json','app-rate-state-rate-zero.json','app-rate-final-rate-zero.json','viewport-probe-rate-zero.json','rate-zero.png','rate-zero.uia.json','red-rate-zero.png','red-rate-zero.uia.json','app-capture-rate-only.json','app-viewport-final-rate-only.json','app-rate-state-rate-only.json','app-rate-final-rate-only.json','viewport-probe-rate-only.json','rate-only.png','rate-only.uia.json','red-rate-only.png','red-rate-only.uia.json','app-capture-rate-hidden-failure.json','app-viewport-final-rate-hidden-failure.json','app-rate-state-rate-hidden-failure.json','app-rate-final-rate-hidden-failure.json','viewport-probe-rate-hidden-failure.json','rate-hidden-failure.png','rate-hidden-failure.uia.json','red-rate-hidden-failure.png','red-rate-hidden-failure.uia.json','app-capture-rate-minimized-resume.json','app-viewport-final-rate-minimized-resume.json','app-rate-state-rate-minimized-resume.json','app-rate-final-rate-minimized-resume.json','viewport-probe-rate-minimized-resume.json','rate-minimized-resume.png','rate-minimized-resume.uia.json','red-rate-minimized-resume.png','red-rate-minimized-resume.uia.json','app-capture-rate-stale-endpoint.json','app-viewport-final-rate-stale-endpoint.json','app-rate-state-rate-stale-endpoint.json','app-rate-final-rate-stale-endpoint.json','viewport-probe-rate-stale-endpoint.json','rate-stale-endpoint.png','rate-stale-endpoint.uia.json','red-rate-stale-endpoint.png','red-rate-stale-endpoint.uia.json','app-capture-rate-new-endpoint.json','app-viewport-final-rate-new-endpoint.json','app-rate-state-rate-new-endpoint.json','app-rate-final-rate-new-endpoint.json','viewport-probe-rate-new-endpoint.json','rate-new-endpoint.png','rate-new-endpoint.uia.json','red-rate-new-endpoint.png','red-rate-new-endpoint.uia.json')
  $approved=$approved -or ($newRateEvidence -ccontains $item.Name)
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
 Must ((Git-Value @('rev-parse','HEAD:windows/src')) -ceq 'dff214a30238a84b09cf9e9685ebd15dde4e06f3') 'Exact #273 product source drift'
 Must ((Git-Value @('rev-parse','HEAD:app/src/main/assets/geodata')) -ceq '0c774b99cbbb27e05bdfeee872c96c0b0e0cd132') 'Exact geodata drift'
 Must ((Git-Value @('rev-parse','HEAD:.github/workflows/windows-preview.yml')) -ceq '43c4a89ec0510a7d5f699a9f158dd84d4a1486a8') 'Unexpected isolated QA workflow bytes'
 Must ((Git-Value @('rev-parse','HEAD:windows/build.ps1')) -ceq '75867631b86bf00432bc645a4ef1130a763dd965') 'Unexpected isolated recovery build bytes'
 Must ((Git-Value @('rev-parse','HEAD:windows/tests/Weave.ServiceProbe/Program.cs')) -ceq '61532cb370d3e60e21852170ea6077c292edd63d') 'Ordinary service fixture drift'
 $parents=@((Git-Value @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)})
 Must ($parents.Count -eq 1 -and $parents[0] -ceq 'c7534e7f6c00416b01c1dfa5c2ad1539248e63ef' -and (Git-Value @('rev-parse',($parents[0]+'^{tree}'))) -ceq '2f37fc63c99f9b449b0b479e68fc51a6bb35c347') 'QA branch single exact saturation-product parent/tree required'
 & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata windows/tests/Weave.ServiceProbe windows/build.ps1 .github/workflows/windows-preview.yml
 Must ($LASTEXITCODE -eq 0) 'Tracked product drift'
 Require-Hash (Join-Path $PSScriptRoot 'source-pins.json') 'd0f9ec000272a7e411e01025f48f4292a28297b7c43bb526d6e8b008a8a33e6f' 6526 'input-manifest'
 $inputPins=Read-JSON (Join-Path $PSScriptRoot 'source-pins.json')
 Must ($inputPins.base -ceq 'c7534e7f6c00416b01c1dfa5c2ad1539248e63ef' -and $inputPins.tree -ceq '2f37fc63c99f9b449b0b479e68fc51a6bb35c347') 'input manifest candidate drift'
 foreach($file in $inputPins.files.PSObject.Properties){Require-Hash (Join-Path $PSScriptRoot $file.Name) $file.Value.sha256 $file.Value.bytes 'qa-file'}
 Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'source-pins.json') -Destination (Join-Path $out 'source-input-pins.json')
 Require-EarlyPreflight
 Run-Owned python @('-X','utf8',(Join-Path $PSScriptRoot 'aggregate-native-raw.py'),'--self-test','--self-test-license',(Join-Path $root 'LICENSE')) $work (Join-Path $out 'aggregate-pure-preflight') 20
 $archive=Join-Path $work 'exact-product.zip'
 Run-Owned git @('-C',$root,'archive','--format=zip','-o',$archive,'HEAD','windows/src/Weave.Windows','windows/src/Weave.Windows.Core','app/src/main/assets/geodata') $root (Join-Path $out 'archive') 45
 foreach($kind in @('typed','traffic')){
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
   $cases=@('saturation|zh|compact|Dark','full|en|wide|Light','full|zh|compact|Light','localization|en|compact|Dark','localization|zh|wide|Dark','rate-freshness|en|wide|Light','rate-freshness|zh|compact|Dark','rate-freshness|en|compact|Dark','rate-freshness|zh|wide|Light')
  }else{
   $cases=@('observer|en|wide','selected-all|en|wide','review-persistence|zh|compact','stale|en|wide','cancel|zh|compact','reopen-selected-all|en|wide','reopen-cancel|zh|compact','reopen-observer|en|wide')
  }
  foreach($entry in $cases){
   $caseMode,$locale,$layout,$theme=$entry.Split('|')
   $name=if($kind -ceq 'traffic'){$kind+'-'+$caseMode+'-'+$locale+'-'+$layout}else{$kind+'-'+$caseMode}
   Must ($expectedCases -ccontains $name) 'Unexpected QA case'
   $caseRoot=Join-Path $caseBase.FullName $name;$caseEvidence=Join-Path $evidenceBase.FullName $name;$target=Join-Path $out $name;$log=Join-Path $out ($name+'-driver')
   Must (-not(Test-Path -LiteralPath $caseRoot) -and -not(Test-Path -LiteralPath $caseEvidence) -and -not(Test-Path -LiteralPath $target)) 'Fresh case roots required'
   $driverScript=if($kind -ceq 'traffic'){'Test-TrafficUiCase.ps1'}else{'Test-TypedRefreshUiCase.ps1'}
   $mode=$caseMode;$extra=@();$prior=$null
   if($kind -ceq 'traffic'){$extra=@('-Theme',$theme)}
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
    $max=if($kind -ceq 'traffic' -and $mode -cin @('full','rate-freshness')){185}elseif($mode -ceq 'reopen'){50}elseif($kind -ceq 'typed'){105}else{65}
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
 Must ($caseResults.Count -eq 17 -and @($caseResults|Where-Object {$_.status -ceq 'passed'}).Count -eq 17) 'Native case matrix incomplete/red'
 $after=Manifest $ordinary
 $after|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'ordinary-after.json') -Encoding utf8
 Must ((FileHash (Join-Path $out 'ordinary-before.json')) -ceq (FileHash (Join-Path $out 'ordinary-after.json'))) 'Ordinary product bytes changed'
 Run-Owned python @('-X','utf8',(Join-Path $PSScriptRoot 'aggregate-native-raw.py'),'--raw-root',$out,'--manifest-sha256','d0f9ec000272a7e411e01025f48f4292a28297b7c43bb526d6e8b008a8a33e6f','--expected-core',(Join-Path $PSScriptRoot 'expected-core-845.json'),'--output',(Join-Path $out 'native-receipt.json')) $work (Join-Path $out 'strict-aggregate') 60
 Must (Test-Path -LiteralPath (Join-Path $out 'native-receipt.json') -PathType Leaf) 'No actual strict aggregate receipt'
 Run-Owned python @('-X','utf8',(Join-Path $PSScriptRoot 'aggregate-native-raw.py'),'--raw-root',$out,'--manifest-sha256','d0f9ec000272a7e411e01025f48f4292a28297b7c43bb526d6e8b008a8a33e6f','--expected-core',(Join-Path $PSScriptRoot 'expected-core-845.json'),'--output',(Join-Path $out 'native-receipt.json'),'--check') $work (Join-Path $out 'strict-aggregate-replay') 60
}finally{
 try{Write-Matrix}
 finally{
  $buildPins|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $out 'qa-build-pins-final.json') -Encoding utf8
  $final=Manifest $ordinary
  $final|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'ordinary-final.json') -Encoding utf8
  Must ((FileHash (Join-Path $out 'ordinary-before.json')) -ceq (FileHash (Join-Path $out 'ordinary-final.json'))) 'Ordinary product bytes changed in native QA'
  Must ((FileHash $ordinaryDll) -ceq $ordinarySha) 'Ordinary DLL changed'
  & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata windows/tests/Weave.ServiceProbe windows/build.ps1 .github/workflows/windows-preview.yml
  Must ($LASTEXITCODE -eq 0) 'Tracked ordinary product mutated'
 }
}
