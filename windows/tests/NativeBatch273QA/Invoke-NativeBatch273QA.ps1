
param([Parameter(Mandatory)][string]$OrdinaryAppPath,[Parameter(Mandatory)][string]$OutputDirectory,[Parameter(Mandatory)][ValidateSet('Build','Shard')][string]$Segment,[Parameter(Mandatory)][string]$BundleDirectory,[ValidateRange(0,1)][int]$ShardIndex=0)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -cne 'push' -or $env:GITHUB_RUN_ATTEMPT -cne '1' -or
  $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-279-native60-resume1-1230-6623131-v59-effective-nav-peer' -or $env:GITHUB_WORKFLOW -ne 'Windows preview'){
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
    $event.ref -cne 'refs/heads/windows/qa-279-native60-resume1-1230-6623131-v59-effective-nav-peer' -or $event.repository.full_name -cne 'sundaysebasidian-byte/weave-client' -or
    $event.before -cne '6623131d779cbb663ff21cc5066606c47d0126f9' -or $event.after -cne $head -or
    $event.created -isnot [bool] -or $event.created -ne $false -or
    $event.deleted -isnot [bool] -or $event.deleted -ne $false -or
    $event.forced -isnot [bool] -or $event.forced -ne $false){throw 'Not the exact expected non-forced isolated QA ref advancement'}
 return [ordered]@{event='push';runAttempt=1;repository='sundaysebasidian-byte/weave-client';ref='refs/heads/windows/qa-279-native60-resume1-1230-6623131-v59-effective-nav-peer';before=$event.before;after=$head;created=$false;deleted=$false;forced=$false;verified=$true}
}
$pushEvent=Read-ExactPushEvent
$ordinary=Canonical-SafePath (Resolve-Path -LiteralPath (Split-Path $OrdinaryAppPath -Parent)).Path
$expectedRoot=Canonical-SafePath (Join-Path $root 'windows/artifacts/x64')
if($ordinary -cne $expectedRoot -or (Canonical-SafePath $OrdinaryAppPath) -cne (Join-Path $expectedRoot 'Weave.Windows.exe')){throw 'Unexpected ordinary publish root/executable'}
$outputBase=Canonical-SafePath (Resolve-Path -LiteralPath $OutputDirectory).Path
if($outputBase -cne (Canonical-SafePath (Join-Path $root 'windows/artifacts/desktop-interaction'))){throw 'Unexpected existing desktop evidence root'}
$runnerTemp=Canonical-SafePath (Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
if($env:GITHUB_RUN_ID -cnotmatch '^[1-9][0-9]{0,19}$'){throw 'Exact run identity required'}
if(-not (($Segment -ceq 'Build' -and $ShardIndex -eq 0 -and $env:GITHUB_JOB -ceq 'build') -or ($Segment -ceq 'Shard' -and $ShardIndex -eq 1 -and $env:GITHUB_JOB -ceq 'native_shard'))){throw 'Exact segment identity'}
$bundle=Strict-Child $BundleDirectory $runnerTemp
if($bundle -cne (Join-Path $runnerTemp 'weave-native60-shared')){throw 'Exact shared build root'}
if($Segment -ceq 'Build'){if(Test-Path -LiteralPath $bundle){throw 'Fresh shared build root'};New-Item -ItemType Directory -Path $bundle|Out-Null}
else{if(-not(Test-Path -LiteralPath $bundle -PathType Container)){throw 'Missing shared build input'}}
$out=Strict-Child (Join-Path $outputBase 'native-batch-273') $outputBase
if(Test-Path -LiteralPath $out){throw 'QA evidence output must be new'}
New-Item -ItemType Directory -Path $out|Out-Null
$work=Strict-Child (Join-Path $runnerTemp ('weave-native-273-'+[Guid]::NewGuid().ToString('N'))) $runnerTemp
New-Item -ItemType Directory -Path $work|Out-Null
$caseBase=New-Item -ItemType Directory -Path (Join-Path $work 'cases')
$evidenceBase=New-Item -ItemType Directory -Path (Join-Path $work 'case-evidence')
$qaClock=[Diagnostics.Stopwatch]::StartNew();$qaBudgetSeconds=2400
$script:stageTimings=[Collections.Generic.List[object]]::new()
$expectedCases=@('traffic-saturation-zh-compact','traffic-full-en-wide','traffic-full-zh-compact','traffic-localization-en-compact','traffic-localization-zh-wide','traffic-rate-freshness-en-wide','traffic-rate-freshness-zh-compact','traffic-rate-freshness-en-compact','traffic-rate-freshness-zh-wide','typed-selected-all','typed-review-persistence','typed-stale','typed-cancel','typed-observer','typed-reopen-selected-all','typed-reopen-cancel','typed-reopen-observer','typed-share-lifecycle-en-wide','typed-share-lifecycle-zh-compact','typed-status-layout-en-wide','typed-status-layout-en-compact','typed-status-layout-zh-wide','typed-status-layout-zh-compact','typed-network-settings-en-wide','typed-network-reopen-en-wide','typed-network-settings-zh-compact','typed-network-reopen-zh-compact','typed-knot-lifecycle-en-wide','typed-knot-lifecycle-zh-wide','typed-recheck-lifecycle-en-wide','typed-recheck-lifecycle-zh-compact','typed-diagnostics-lifecycle-en-wide','typed-diagnostics-lifecycle-zh-compact','typed-route-editor-en-wide','typed-route-editor-reopen-zh-compact','typed-failed-retry-en-wide','typed-history-owner-zh-compact','typed-connection-draft-en-wide','typed-batch-delete-en-wide','typed-batch-delete-reopen-zh-compact','typed-receive-owner-en-wide','typed-receive-owner-reopen-zh-compact','typed-import-ingress-en-wide','typed-import-ingress-reopen-zh-compact','typed-navigation-visits-zh-compact','typed-inspector-session-lease-en-wide','typed-camera-clipboard-privacy-en-compact','typed-home-applied-exit-member-en-wide','typed-update-installer-lease-zh-compact','typed-reviewed-profile-import-undo-en-wide','typed-reviewed-direct-ingress-en-wide','typed-reviewed-profile-reopen-zh-compact','typed-node-quality-selection-zh-compact','typed-node-selection-intent-zh-compact','typed-proxy-snapshot-en-wide','typed-proxy-recovery-en-wide','typed-domain-rule-recovery-zh-compact','typed-reconnect-stop-lease-en-wide','typed-startup-health-lease-en-wide','typed-network-event-lease-en-wide')
$caseResults=@();$buildPins=@{};$predecessors=@{}
$canonicalCases=@($expectedCases)
$selected=@()
$successful=$false
$shared=$null

# Strict controller unless a proven exact red latches diagnostic-only; after latch terminal RED.
$script:diagnosticOnly=$false;$script:diagnosticContinuationCount=0;$script:ordinaryObservationRedCount=0
# Exact canonical roster and counter contract. Never credit a duplicate/foreign/red result.
function Require-ExactCaseMatrix([object[]]$Expected,[object[]]$Results){
 Must ($Expected.Count -eq 60 -and @($Expected|Sort-Object -CaseSensitive -Unique).Count -eq 60 -and $Results.Count -eq $Expected.Count) 'Native case matrix incomplete/red'
 foreach($name in $Expected){
  $row=@($Results|Where-Object {$_.name -is [string] -and $_.name -ceq $name})
  Must ($row.Count -eq 1 -and $row[0].status -is [string] -and $row[0].status -ceq 'passed') 'Native case identity/disposition incomplete/red'
 }
}
function Write-Matrix{
 $all=@(foreach($name in $expectedCases){
  $r=@($caseResults|Where-Object {$_.name -ceq $name})
  if($r.Count -gt 1){throw 'Duplicate actual case disposition'}
  if($r.Count -eq 1){$r[0]}else{[ordered]@{name=$name;status='not-run'}}
 })
 [ordered]@{schema='pr273-native-qa-v1';expected=$expectedCases;entries=$all;passed=@($all|Where-Object {$_.status -ceq 'passed'}).Count}|ConvertTo-Json -Depth 10|Set-Content -LiteralPath (Join-Path $out 'case-matrix.json') -Encoding utf8
}
function Require-ExactProductGitBinding($Pins){
 foreach($key in @('windowsSourceTree','geodataTree','workflowBlob','qaRecoveryBuildBlob','serviceProbeBlob','base','tree')){
  Must ($Pins.$key -is [string] -and $Pins.$key -cmatch '^[0-9a-f]{40}$') 'Invalid exact manifest Git identity'
 }
 Must ((Git-Value @('rev-parse','HEAD:windows/src')) -ceq $Pins.windowsSourceTree) 'Exact #273 product source drift'
 Must ((Git-Value @('rev-parse','HEAD:app/src/main/assets/geodata')) -ceq $Pins.geodataTree) 'Exact geodata drift'
 Must ((Git-Value @('rev-parse','HEAD:.github/workflows/windows-preview.yml')) -ceq $Pins.workflowBlob) 'Unexpected isolated QA workflow bytes'
 Must ((Git-Value @('rev-parse','HEAD:windows/build.ps1')) -ceq $Pins.qaRecoveryBuildBlob) 'Unexpected isolated recovery build bytes'
 Must ((Git-Value @('rev-parse','HEAD:windows/tests/Weave.ServiceProbe/Program.cs')) -ceq $Pins.serviceProbeBlob) 'Ordinary service fixture drift'
 $parents=@((Git-Value @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)})
 Must ($parents.Count -eq 1 -and $parents[0] -ceq $Pins.base -and (Git-Value @('rev-parse',($parents[0]+'^{tree}'))) -ceq $Pins.tree) 'QA branch single exact saturation-product parent/tree required'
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
 $stageStart=[long]$qaClock.ElapsedMilliseconds
 $remaining=[int][Math]::Floor($qaBudgetSeconds-$qaClock.Elapsed.TotalSeconds)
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
 $child=[ordered]@{started=$false;ownedProcessId=$null;timedOut=$false;treeKillRequested=$false;driverDrained=$false;actualExitCode=$null;stdoutComplete=$false;stderrComplete=$false;
  timingStartMs=$stageStart;requestedMaxSeconds=$MaxSeconds;remainingAtStartSeconds=$remaining;effectiveBudgetMs=$ms;timingEndMs=$null;elapsedMs=$null}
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
  $child.timingEndMs=[long]$qaClock.ElapsedMilliseconds;$child.elapsedMs=$child.timingEndMs-$stageStart
  $script:stageTimings.Add([ordered]@{name=(Split-Path $Log -Leaf);startMs=$child.timingStartMs;endMs=$child.timingEndMs;elapsedMs=$child.elapsedMs;
   requestedMaxSeconds=$child.requestedMaxSeconds;remainingAtStartSeconds=$child.remainingAtStartSeconds;effectiveBudgetMs=$child.effectiveBudgetMs;
   exit=$child.actualExitCode;started=$child.started;timedOut=$child.timedOut;drained=$child.driverDrained})
  $child|ConvertTo-Json|Set-Content -LiteralPath ($Log+'.owned-process.json') -Encoding utf8
 }
}
function Write-QaTiming([string]$Name){
 [ordered]@{schema='actual-native-qa-mono-timing-v1';budgetSeconds=$qaBudgetSeconds;elapsedMs=[long]$qaClock.ElapsedMilliseconds;
  rows=@($script:stageTimings.ToArray())}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $out $Name) -Encoding utf8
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
  $proof.parent -ceq '6623131d779cbb663ff21cc5066606c47d0126f9' -and $proof.tree -ceq '0098c6a1fa153145435b9247b761c4f14bc529f3' -and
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
          (Join-Path $PSScriptRoot 'Test-TrafficUiCase.ps1'),(Join-Path $PSScriptRoot 'Test-TypedRefreshUiCase.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch278Core.ps1'),(Join-Path $PSScriptRoot 'Test-ReviewedProfileUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-NodeQualityUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-ProxyRecoveryUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-DomainRecoveryUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-StartupNetworkUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-KnotLifecycleUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-ShareUiRedDiagnostic.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-ImportPasteFocus.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-CameraPrivacyUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Read-DiagnosticRankFresh.Helpers.ps1'))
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
 $live=$managed.liveTraceShare
 $liveKeys=@('schema','typedDriverSha256','oldReaderBlocksWriter','oldWriterBlocksReadAllBytes','secondWriterBlocked','firstBytes','firstSha256','firstEvents','finalBytes','finalSha256','finalEvents','writerWhileReaderHeld','readerWhileWriterHeld','invalid','fixtureRemoved','result','errorType','hresult')
 Must ($null -ne $live -and @($live.PSObject.Properties.Name).Count -eq $liveKeys.Count -and @($liveKeys|Where-Object {$_ -cnotin $live.PSObject.Properties.Name}).Count -eq 0) 'Exact shared trace proof fields'
 foreach($k in @('schema','typedDriverSha256','firstSha256','finalSha256','result')){Must ($live.$k -is [string]) 'Actual live trace string field'}
 Must ($live.schema -ceq 'qa-live-trace-share-v1' -and $live.result -ceq 'PASS' -and $null -eq $live.errorType -and $null -eq $live.hresult -and
  $live.typedDriverSha256 -ceq (FileHash (Join-Path $PSScriptRoot 'Test-TypedRefreshUiCase.ps1')) -and
  $live.firstSha256 -ceq '493c95eccbfe126d062a7a34671b6697163d20d6ac4f824eed5d753b52b9c6cc' -and $live.finalSha256 -ceq '8cf91fe7e077ee9184e8ac84227c8d4490df17a600bf2ad01c057f68eda51a2b') 'Actual exact shared trace receipt provenance'
 foreach($k in @('oldReaderBlocksWriter','oldWriterBlocksReadAllBytes','secondWriterBlocked')){Must ((Actual-Integer $live.$k) -and $live.$k -eq 32) 'Actual old/second writer sharing denied'}
 foreach($k in @('writerWhileReaderHeld','readerWhileWriterHeld','fixtureRemoved')){Must ($live.$k -is [bool] -and $live.$k -eq $true) 'Actual compatible concurrent handle and cleanup proof'}
 Must ((Actual-Integer $live.firstBytes) -and $live.firstBytes -eq 55 -and (Actual-Integer $live.finalBytes) -and $live.finalBytes -eq 109 -and
  (Actual-Integer $live.firstEvents) -and $live.firstEvents -eq 1 -and (Actual-Integer $live.finalEvents) -and $live.finalEvents -eq 2) 'Actual exact first/final complete trace'
 $invalid=@('incomplete','malformed','invalid-utf8','empty-line','non-object','oversized','empty')
 Must ($live.invalid -is [array] -and $live.invalid.Count -eq $invalid.Count) 'Actual trace negative roster'
 for($i=0;$i -lt $invalid.Count;$i++){Must (@($live.invalid[$i].PSObject.Properties.Name).Count -eq 2 -and 'name' -cin $live.invalid[$i].PSObject.Properties.Name -and 'rejected' -cin $live.invalid[$i].PSObject.Properties.Name -and $live.invalid[$i].name -is [string] -and $live.invalid[$i].name -ceq $invalid[$i] -and $live.invalid[$i].rejected -is [bool] -and $live.invalid[$i].rejected -eq $true) 'Actual bounded trace negative proof'}
 Write-Host 'Reused exact early actual parser, managed and trace sharing proof; no duplicate execution'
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
  $newRateEvidence=@('app-rate-phases.json','app-rate-hover-rate-positive.json','app-rate-hover-ready-rate-positive.json','app-rate-hover-start-rate-positive.json','app-rate-hover-diagnostic-rate-positive.json','rate-hover-delivery.json','app-capture-rate-positive.json','app-viewport-final-rate-positive.json','app-rate-state-rate-positive.json','app-rate-final-rate-positive.json','viewport-probe-rate-positive.json','rate-positive.png','rate-positive.uia.json','red-rate-positive.png','red-rate-positive.uia.json','app-capture-rate-failed.json','app-viewport-final-rate-failed.json','app-rate-state-rate-failed.json','app-rate-final-rate-failed.json','viewport-probe-rate-failed.json','rate-failed.png','rate-failed.uia.json','red-rate-failed.png','red-rate-failed.uia.json','app-capture-rate-zero.json','app-viewport-final-rate-zero.json','app-rate-state-rate-zero.json','app-rate-final-rate-zero.json','viewport-probe-rate-zero.json','rate-zero.png','rate-zero.uia.json','red-rate-zero.png','red-rate-zero.uia.json','app-capture-rate-only.json','app-viewport-final-rate-only.json','app-rate-state-rate-only.json','app-rate-final-rate-only.json','viewport-probe-rate-only.json','rate-only.png','rate-only.uia.json','red-rate-only.png','red-rate-only.uia.json','app-capture-rate-hidden-failure.json','app-viewport-final-rate-hidden-failure.json','app-rate-state-rate-hidden-failure.json','app-rate-final-rate-hidden-failure.json','viewport-probe-rate-hidden-failure.json','rate-hidden-failure.png','rate-hidden-failure.uia.json','red-rate-hidden-failure.png','red-rate-hidden-failure.uia.json','app-capture-rate-minimized-resume.json','app-viewport-final-rate-minimized-resume.json','app-rate-state-rate-minimized-resume.json','app-rate-final-rate-minimized-resume.json','viewport-probe-rate-minimized-resume.json','rate-minimized-resume.png','rate-minimized-resume.uia.json','red-rate-minimized-resume.png','red-rate-minimized-resume.uia.json','app-capture-rate-stale-endpoint.json','app-viewport-final-rate-stale-endpoint.json','app-rate-state-rate-stale-endpoint.json','app-rate-final-rate-stale-endpoint.json','viewport-probe-rate-stale-endpoint.json','rate-stale-endpoint.png','rate-stale-endpoint.uia.json','red-rate-stale-endpoint.png','red-rate-stale-endpoint.uia.json','app-capture-rate-new-endpoint.json','app-viewport-final-rate-new-endpoint.json','app-rate-state-rate-new-endpoint.json','app-rate-final-rate-new-endpoint.json','viewport-probe-rate-new-endpoint.json','rate-new-endpoint.png','rate-new-endpoint.uia.json','red-rate-new-endpoint.png','red-rate-new-endpoint.uia.json')
  $approved=$approved -or ((Split-Path $Target -Leaf) -cmatch '^traffic-rate-freshness-(en|zh)-(wide|compact)$' -and ($newRateEvidence -ccontains $item.Name))
  if((Split-Path $Target -Leaf) -cin @('typed-share-lifecycle-en-wide','typed-share-lifecycle-zh-compact')){
   # No active invitation screenshots, generic red or raw startup/data files.
   $safeShare=@('app-process-final.json','case-exit.txt','case-body-exit.txt','typed-refresh-native-trace.jsonl','app-ready.json','app-case-failed.json','ready.png','ready.uia.json','viewport-initial.json','ipc-signals.json','post-close-durable-hashes.json','share-lifecycle-checks.json','share-revoked-safe.png','share-revoked-safe.uia.json','share-prefix-red-diagnostic.json')
   $approved=$safeShare -ccontains $item.Name
  }
  if($item.Name -ceq 'share-prefix-red-diagnostic.json' -and $item.Length -gt 196608){$approved=$false}
  $caseName=Split-Path $Target -Leaf
  $spec=$extendedRoster.PSObject.Properties[$caseName]
  if($null -ne $spec){$approved=$spec.Value.childAllowed -ccontains $item.Name}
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
  $diagnostics=if((Split-Path $Target -Leaf) -cin @('typed-share-lifecycle-en-wide','typed-share-lifecycle-zh-compact')){@($traceName)}else{@($traceName,'startup.txt')}
  foreach($name in $diagnostics){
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
function Exact-ObservationModal([string]$Name,$O){
 if($null -eq $O -or $O.schema -cne 'owned-readonly-modal-red-v44'){return $false}
 if($Name -ceq 'typed-node-quality-selection-zh-compact'){
  return ($O.mode -ceq 'node-quality-selection' -and $O.kind -ceq 'ranking' -and $O.label -cin @('node-quality-2-filtered-report-modal','node-quality-6-full-report-retire-modal'))
 }
 if($Name -ceq 'typed-proxy-snapshot-en-wide'){
  return ($O.mode -ceq 'proxy-snapshot' -and $O.kind -ceq 'proxy' -and $O.label -cin @('proxy-1-live-opened','proxy-2-read-stale-opened','proxy-3-revision-opened','proxy-4-replacement-opened','proxy-5-close-pending-opened'))
 }
 if($Name -ceq 'typed-proxy-recovery-en-wide'){
  return ($O.mode -ceq 'proxy-recovery' -and $O.kind -ceq 'journal' -and $O.label -ceq 'proxy-6-unexpected-journal')
 }
 return $false
}
function Observation-FrameMatches($Row,$Viewport){
 return ($null -ne $Row -and (Actual-Integer $Row.ownedHwnd) -and $Row.ownedHwnd -eq $Viewport.ownedHwnd -and
   ($Row.frame|ConvertTo-Json -Depth 8 -Compress) -ceq ($Viewport.frame|ConvertTo-Json -Depth 8 -Compress))
}
function Observation-RootPeer($Row,[string]$Kind){
 if($Kind -ceq 'ranking'){return $Row.snapshot.peers[0]}
 return $Row.snapshot[0]
}
function Observation-PeerIdentity($Peer){
 return ([ordered]@{id=$Peer.id;name=$Peer.name;pid=$Peer.pid;type=$Peer.type;enabled=$Peer.enabled;offscreen=$Peer.offscreen;runtimeId=$Peer.runtimeId}|ConvertTo-Json -Compress)
}
function Observation-JournalOwned($Journal,$App,$Viewport,$O){
 if($null -eq $Viewport -or -not(Actual-Integer $Viewport.ownedHwnd) -or $Viewport.ownedHwnd -le 0 -or $Viewport.frame.owner -ne $App.ownedProcessId){return $false}
 $expectedId=switch -CaseSensitive ($O.kind){'ranking'{'NodeQaReportDialog'};'proxy'{'ProxyQaDialog'};'journal'{'ProxyQaJournalDialog'}}
 $expectedTitle=switch -CaseSensitive ($O.kind){'ranking'{'节点质量排行'};'proxy'{'Windows proxy snapshot'};'journal'{'Connection events'}}
 if($O.code -ceq 'initial-timeout'){
  $w=$Journal.initialWindow
  if($w.schema -cne 'dynamic-modal-initial-window-v44' -or $w.id -cne $expectedId -or $w.title -cne $expectedTitle -or $w.ownedPid -ne $App.ownedProcessId -or $w.ownedHwnd -ne $Viewport.ownedHwnd -or
     $w.budgetMs -ne 6000 -or $w.intervalMs -ne 75 -or $w.samples -isnot [array] -or $w.samples.Count -lt 1 -or $w.samples.Count -gt 80 -or $Journal.samples.Count -ne 0 -or
     $null -ne $Journal.before -or $null -ne $Journal.after){return $false}
  $runtime=$null;$named=$false;$last=$w.startMs
  foreach($row in $w.samples){
   if(-not(Observation-FrameMatches $row $Viewport) -or -not [double]::IsFinite([double]$row.elapsedMs) -or $row.elapsedMs -lt $last -or $row.elapsedMs-$w.startMs -gt 6000){return $false}
   $last=$row.elapsedMs;$p=$row.peer
   if($null -eq $p){if($null -ne $runtime -or $row.phase -cne 'missing'){return $false};continue}
   if($row.phase -cne 'unrealized' -or $p.pid -ne $App.ownedProcessId -or $p.id -cne $expectedId -or $p.type -cne 'ControlType.Window' -or $p.offscreen -isnot [bool] -or -not $p.offscreen -or
      $p.runtimeId -isnot [string] -or [string]::IsNullOrWhiteSpace($p.runtimeId) -or ($null -ne $runtime -and $p.runtimeId -cne $runtime) -or
      ($p.name -cne $expectedTitle -and ($p.name -cne '' -or $named))){return $false}
   $runtime=$p.runtimeId;if($p.name -ceq $expectedTitle){$named=$true}
   $empty=$p.left -ceq 'Infinity' -and $p.top -ceq 'Infinity' -and $p.width -ceq '-Infinity' -and $p.height -ceq '-Infinity'
   $finite=$true
   foreach($k in @('left','top','width','height')){if($p.$k -isnot [double] -and $p.$k -isnot [int] -and $p.$k -isnot [long]){$finite=$false;break};if(-not [double]::IsFinite([double]$p.$k)){$finite=$false;break}}
   if(-not $empty -and (-not $finite -or $p.width -le 0 -or $p.height -le 0)){return $false}
  }
  return $true
 }
 if($Journal.initialWindow.complete -isnot [bool] -or -not $Journal.initialWindow.complete -or $Journal.samples -isnot [array] -or $Journal.samples.Count -lt 1 -or $Journal.samples.Count -gt 32){return $false}
 $firstPeer=Observation-RootPeer $Journal.samples[0] $O.kind
 if($firstPeer.id -cne $expectedId -or $firstPeer.name -cne $expectedTitle -or $firstPeer.type -cne 'ControlType.Window' -or $firstPeer.pid -ne $App.ownedProcessId -or
    $firstPeer.offscreen -isnot [bool] -or $firstPeer.offscreen -or $firstPeer.enabled -isnot [bool] -or -not $firstPeer.enabled -or -not $firstPeer.runtimeId){return $false}
 $identity=Observation-PeerIdentity $firstPeer;$last=-1
 $rows=@($Journal.samples);if($null -ne $Journal.before){$rows+=@($Journal.before)};if($null -ne $Journal.after){$rows+=@($Journal.after)}
 foreach($row in $rows){
  if(-not(Observation-FrameMatches $row $Viewport) -or -not [double]::IsFinite([double]$row.elapsedMs) -or $row.elapsedMs -lt $last -or
    (Observation-PeerIdentity (Observation-RootPeer $row $O.kind)) -cne $identity){return $false}
  $last=$row.elapsedMs;$peers=if($O.kind -ceq 'ranking'){@($row.snapshot.peers)+@($row.snapshot.list)}else{@($row.snapshot)}
  if($peers.Count -lt 3 -or $peers.Count -gt 24 -or @($peers.runtimeId|Sort-Object -Unique).Count -ne $peers.Count){return $false}
  foreach($p in $peers){if($p.pid -ne $App.ownedProcessId -or -not $p.runtimeId -or $p.offscreen -isnot [bool] -or $p.offscreen){return $false}}
 }
 if($O.code -ceq 'post-geometry'){
  if(($Journal.before.snapshot|ConvertTo-Json -Depth 20 -Compress) -ceq ($Journal.after.snapshot|ConvertTo-Json -Depth 20 -Compress)){return $false}
  $p1=if($O.kind -ceq 'ranking'){@($Journal.before.snapshot.peers)+@($Journal.before.snapshot.list)}else{@($Journal.before.snapshot)}
  $p2=if($O.kind -ceq 'ranking'){@($Journal.after.snapshot.peers)+@($Journal.after.snapshot.list)}else{@($Journal.after.snapshot)}
  if($p1.Count -ne $p2.Count){return $false}
  for($i=0;$i -lt $p1.Count;$i++){if((Observation-PeerIdentity $p1[$i]) -cne (Observation-PeerIdentity $p2[$i])){return $false}}
 }
 return $true
}
function Verify-ObservationResetReceipt([string]$Name,$App,$Driver,$Journal,$Viewport){
 $r=$App.observationReset
 if($null -eq $r -or $r.schema -cne 'owned-readonly-modal-reset-v44' -or -not(Exact-ObservationModal $Name $r.observation)){return $false}
 $o=$r.observation
 foreach($k in @('attempted','closeAccepted','waitExited','ownerVerified','completed')){if($r.$k -isnot [bool] -or -not $r.$k){return $false}}
 if(-not(Actual-Integer $r.exitCode) -or $r.exitCode -ne 0 -or $null -ne $r.failure){return $false}
 foreach($k in @('started','driverDrained','stdoutComplete','stderrComplete')){if($Driver.$k -isnot [bool] -or -not $Driver.$k){return $false}}
 foreach($k in @('timedOut','treeKillRequested')){if($Driver.$k -isnot [bool] -or $Driver.$k){return $false}}
 foreach($k in @('startAttempted','started','drained','cleanupCompleted','normalClose')){if($App.$k -isnot [bool] -or -not $App.$k){return $false}}
 foreach($k in @('cleanupKillRequested','cleanupKillFailed','unsafeContinuation','bodyCompleted')){if($App.$k -isnot [bool] -or $App.$k){return $false}}
 if(-not(Actual-Integer $Driver.actualExitCode) -or $Driver.actualExitCode -eq 0 -or -not(Actual-Integer $App.actualExitCode) -or $App.actualExitCode -ne 0 -or
    $App.primaryFailure.stage -cne 'case-body' -or $App.primaryFailure.message -cne $o.message -or $App.mode -cne $o.mode -or
    $App.finalizationErrors -isnot [array] -or $App.finalizationErrors.Count -ne 0 -or -not(Verified-ContainedDrain $App $Driver)){return $false}
 if($null -eq $Journal -or $Journal.schema -cne 'dynamic-modal-settle-v37' -or $Journal.label -cne $o.label -or $Journal.kind -cne $o.kind -or
    $Journal.complete -isnot [bool] -or $Journal.complete -or $Journal.captureStarted -isnot [bool] -or $Journal.captureCompleted -isnot [bool] -or -not(Observation-JournalOwned $Journal $App $Viewport $o)){return $false}
 switch -CaseSensitive ($o.code){
  'initial-timeout'{return ($o.message -ceq 'Actual dynamic modal not realized in original six-second discovery budget' -and $Journal.failurePhase -ceq 'initial-window' -and -not $Journal.captureStarted -and -not $Journal.captureCompleted -and $Journal.initialWindow.failure -ceq 'not-realized' -and $Journal.initialWindow.complete -is [bool] -and -not $Journal.initialWindow.complete)}
  'settle-timeout'{return ($o.message -ceq 'Batch A native control: actual dynamic modal layout did not settle within bounded window' -and $Journal.failurePhase -ceq 'settle' -and -not $Journal.captureStarted -and -not $Journal.captureCompleted)}
  'pre-motion-timeout'{return ($o.message -ceq 'Batch A native control: actual dynamic modal pre-capture motion exhausted the same bounded window' -and $Journal.failurePhase -ceq 'before' -and -not $Journal.captureStarted -and -not $Journal.captureCompleted)}
  'post-geometry'{return ($o.message -ceq 'Batch A native control: actual stable complete dynamic modal across the single screenshot' -and $Journal.failurePhase -ceq 'after' -and $Journal.captureStarted -and $Journal.captureCompleted -and $null -ne $Journal.before -and $null -ne $Journal.after)}
  default{return $false}
 }
}
function Test-ObservationPidGone($Pid0){
 if(-not(Actual-Integer $Pid0) -or $Pid0 -le 0){return $false}
 try{$p0=[Diagnostics.Process]::GetProcessById([int]$Pid0);$p0.Dispose();return $false}
 catch [ArgumentException]{return $true}
}
function Confirm-ObservationReset([string]$Name,[string]$CaseRoot,[string]$Target,[string]$Log,$Publish,$QaBefore,$OrdinaryBefore){
 $driver=Read-JSON (Strict-Child ($Log+'.owned-process.json') $out)
 $app=Read-JSON (Strict-Child (Join-Path $Target 'app-process-final.json') $Target)
 if($null -eq $app.observationReset){return $false}
 $o=$app.observationReset.observation
 if(-not(Exact-ObservationModal $Name $o)){return $false}
 $j=Read-JSON (Strict-Child (Join-Path $Target ($o.label+'-modal-settle.json')) $Target)
 $viewport=Read-JSON (Strict-Child (Join-Path $Target 'viewport-initial.json') $Target)
 if(-not(Verify-ObservationResetReceipt $Name $app $driver $j $viewport)){return $false}
 # Independently recheck actual child and driver absence, strict closed-job
 # proof, complete canonical trace, unchanged publication and current product.
 if(-not(Test-ObservationPidGone $driver.ownedProcessId) -or -not(Test-ObservationPidGone $app.ownedProcessId)){return $false}
 $trace=Strict-Child (Join-Path $CaseRoot 'typed-refresh-native-trace.jsonl') $CaseRoot
 $copy=Strict-Child (Join-Path $Target 'typed-refresh-native-trace.jsonl') $Target
 $a=Get-Item -LiteralPath $trace -Force;$b=Get-Item -LiteralPath $copy -Force
 if($a.PSIsContainer -or $b.PSIsContainer -or $a.Length -le 0 -or $a.Length -gt 2MB -or $a.Length -ne $b.Length -or (FileHash $trace) -cne (FileHash $copy)){return $false}
 $ready=Read-JSON (Strict-Child (Join-Path $Target 'app-ready.json') $Target)
 if($ready.mode -cne $o.mode -or $ready.view.forbidden -ne 0 -or $ready.view.traceFailures -ne 0 -or $ready.view.requests -ne 0){return $false}
 if(((Manifest $Publish)|ConvertTo-Json -Depth 5 -Compress) -cne ($QaBefore|ConvertTo-Json -Depth 5 -Compress) -or
    ((Manifest $ordinary)|ConvertTo-Json -Depth 5 -Compress) -cne ($OrdinaryBefore|ConvertTo-Json -Depth 5 -Compress)){return $false}
 & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata windows/tests/Weave.ServiceProbe windows/build.ps1 .github/workflows/windows-preview.yml
 if($LASTEXITCODE -ne 0){return $false}
 return $true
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

# Shared exact public QA publication. No profile, ciphertext or user data crosses hosts.
function Shared-ProofNames {
 @('ordinary-before.json','typed-publish-before.json','traffic-publish-before.json',
 'powershell-parse-proof.json','managed-void-cleanup-control.json','license-preflight.json','LICENSE-Mihomo.txt','early-preflight.json','source-input-pins.json')
}
function Exact-SharedBinding($r,$planSha){
 Must ($null -ne $r -and $r.schema -ceq 'weave-native60-shared-v1' -and
  $r.head -ceq $pushEvent.after -and $r.parent -ceq $pushEvent.before -and $r.repository -ceq $pushEvent.repository -and
  $r.ref -ceq $pushEvent.ref -and $r.runId -ceq $env:GITHUB_RUN_ID -and (Actual-Integer $r.runAttempt) -and $r.runAttempt -eq 1 -and
  $r.planSHA256 -ceq $planSha -and $r.sourceManifestSHA256 -ceq (FileHash (Join-Path $PSScriptRoot 'source-pins.json')) -and
  $r.coreTrxSHA256 -cmatch '^[0-9a-f]{64}$' -and $r.coreTrxBytes -gt 0 -and $r.coreTrxBytes -le 16MB) 'Exact shared source/build identity'
 Must (@($r.PSObject.Properties.Name).Count -eq 13 -and (@($r.buildPins.PSObject.Properties.Name|Sort-Object) -join ':') -ceq 'traffic:typed') 'Exact shared build receipt shape'
 foreach($kind0 in @('typed','traffic')){
  $b=$r.buildPins.$kind0
  Must (@($b.PSObject.Properties.Name).Count -eq 4 -and $b.dll -cmatch '^[0-9a-f]{64}$' -and $b.exe -cmatch '^[0-9a-f]{64}$' -and
   $b.manifest -cmatch '^[0-9a-f]{64}$' -and $b.patch -ceq $inputPins.files.($kind0+'-overlay.patch').sha256) 'Exact shared QA build pins'
 }
 $proofNames=@(Shared-ProofNames)
 Must (@($r.proofs.PSObject.Properties.Name).Count -eq $proofNames.Count -and @($proofNames|Where-Object {$_ -cnotin $r.proofs.PSObject.Properties.Name}).Count -eq 0) 'Exact shared raw proof roster'
 foreach($n in $proofNames){
  $f=Strict-Child (Join-Path $bundle $n) $bundle
  $b=$r.proofs.$n;$info=Get-Item -LiteralPath $f -Force
  Must (-not $info.PSIsContainer -and ($info.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and
   @($b.PSObject.Properties.Name).Count -eq 2 -and (Actual-Integer $b.bytes) -and $b.bytes -gt 0 -and $b.bytes -le 16MB -and
   $info.Length -eq $b.bytes -and $b.sha256 -cmatch '^[0-9a-f]{64}$' -and (FileHash $f) -ceq $b.sha256) 'Exact shared raw proof bytes'
 }
}
function Require-PublicationTransport($manifest0){
 # Existing raw manifests had 737 ordinary and 533 QA files; do not publish
 # hidden data or reparse objects. Hash proof remains complete after download.
 Must (@($manifest0).Count -gt 0 -and @($manifest0).Count -le 2000) 'Bounded complete QA publication'
 foreach($r in $manifest0){
  Must ($r.path -is [string] -and $r.path -cnotmatch '(^|/)\.|[:\\]' -and
   $r.path -notmatch '(^|/)(app-routes\.bin|preferences\.bin|subscriptions\.bin)$') 'No hidden/private publication transport'
 }
}
function Require-SharedDirectoryRoster {
 $actual=@(Get-ChildItem -LiteralPath $bundle -Force|ForEach-Object {$_.Name}|Sort-Object -CaseSensitive)
 $want=@(@(Shared-ProofNames)+@('shared-build.json','typed-publish','traffic-publish')|Sort-Object -CaseSensitive)
 Must (($actual -join '|') -ceq ($want -join '|')) 'Exact shared bundle members'
}

$before=Manifest $ordinary
$before|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'ordinary-before.json') -Encoding utf8
$ordinaryDll=Join-Path $ordinary 'Weave.Windows.dll'
$ordinarySha=FileHash $ordinaryDll
try{
 & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata windows/tests/Weave.ServiceProbe windows/build.ps1 .github/workflows/windows-preview.yml
 Must ($LASTEXITCODE -eq 0) 'Tracked product drift'
 Require-Hash (Join-Path $PSScriptRoot 'source-pins.json') '29430b3c9b88e4f8d3f77c3a134c6ee076f1df4775cd6608a7c2b71ac4713cc4' 247199 'input-manifest'
 $inputPins=Read-JSON (Join-Path $PSScriptRoot 'source-pins.json')
 Require-ExactProductGitBinding $inputPins
 Must ($inputPins.conditional1614Only -is [bool] -and -not $inputPins.conditional1614Only -and $null -ne $inputPins.actualCurrentOrdinaryCore1614) 'Actual ordinary1614 native admission missing; disabled only'
 Must ($inputPins.modernReady -is [bool] -and $inputPins.modernReady) 'Consolidated modern native scope not source-ready; disabled preparation only'
 Must ($inputPins.base -ceq '6623131d779cbb663ff21cc5066606c47d0126f9' -and $inputPins.tree -ceq '0098c6a1fa153145435b9247b761c4f14bc529f3') 'input manifest candidate drift'
 foreach($file in $inputPins.files.PSObject.Properties){Require-Hash (Join-Path $PSScriptRoot $file.Name) $file.Value.sha256 $file.Value.bytes 'qa-file'}
 $extendedRoster=Read-JSON (Join-Path $PSScriptRoot 'extended-raw-roster.json')
 $diagnosticHelper=Join-Path $PSScriptRoot 'Read-DiagnosticRankFresh.Helpers.ps1'
 $diagnosticInfo=Get-Item -LiteralPath $diagnosticHelper -Force
 Must (-not $diagnosticInfo.PSIsContainer -and ($diagnosticInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and
  $diagnosticInfo.Length -eq 7984 -and $diagnosticInfo.Length -le 256KB -and (FileHash $diagnosticHelper) -ceq '32b556d10c2ce19459d1f99d483d3576503fac1eab4b10845466436bb84a1d6f') 'actual exact diagnostic helper input mismatch'
 . $diagnosticHelper
 # Exact separate scope must have its own manifest, checked by unchanged original admission.

 Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'source-pins.json') -Destination (Join-Path $out 'source-input-pins.json')
 # Manifest already hash-checked in the original top-level admission sequence.
 $planPath=Strict-Child (Join-Path $PSScriptRoot 'native-shard-plan.json') $PSScriptRoot
 $planSha=FileHash $planPath;$plan=Read-JSON $planPath
 Must ($inputPins.nativeShardCount -eq 4 -and $inputPins.nativeShardPlanSHA256 -ceq $planSha -and
  $plan.schema -ceq 'weave-native60-shards-plan-v1' -and $plan.product -ceq $inputPins.base -and
  $plan.oldCaseBudgetSeconds -eq 2400 -and $plan.oldIndividualCapsUnchanged -is [bool] -and $plan.oldIndividualCapsUnchanged -and
  ($plan.canonicalRoster -join '|') -ceq ($canonicalCases -join '|') -and $plan.shards.Count -eq 4) 'Exact sharded source plan'
 $allPlan=@($plan.shards|ForEach-Object {$_.ordered})
 Must ($allPlan.Count -eq 60 -and @($allPlan.name|Sort-Object -CaseSensitive -Unique).Count -eq 60 -and
  (@($allPlan.name|Sort-Object -CaseSensitive) -join '|') -ceq (@($canonicalCases|Sort-Object -CaseSensitive) -join '|')) 'Exact all60 planned identities'
 $priorRows=@($plan.originalActualSchedule);Must ($priorRows.Count -eq 60 -and @($priorRows.name|Sort-Object -CaseSensitive -Unique).Count -eq 60) 'Exact original schedule'
 $owner=@{};$position=@{}
 for($i=0;$i -lt 4;$i++){
  $s=$plan.shards[$i]
  Must ($s.shard -eq $i+1 -and $s.caseCount -eq 15 -and $s.ordered.Count -eq 15) 'Exact four disjoint fifteen-case shards'
  for($j=0;$j -lt 15;$j++){
   $r=$s.ordered[$j];$original=@($priorRows|Where-Object {$_.name -ceq $r.name})
   Must ($original.Count -eq 1 -and ($r|ConvertTo-Json -Compress) -ceq ($original[0]|ConvertTo-Json -Compress)) 'Unchanged original tuple and time cap'
   Must ($r.kind -cin @('typed','traffic') -and $r.maxSeconds -in @(50,65,105,155,185) -and -not $owner.ContainsKey($r.name)) 'Exact scenario tuple/cap uniqueness'
   $owner[$r.name]=$s.shard;$position[$r.name]=$j
  }
 }
 Must (@($plan.reopenDependencies.PSObject.Properties.Name).Count -eq 10) 'All ten exact linked predecessors required'
 foreach($p in $plan.reopenDependencies.PSObject.Properties){
  Must ($owner.ContainsKey($p.Name) -and $owner.ContainsKey($p.Value) -and $owner[$p.Name] -eq $owner[$p.Value] -and $position[$p.Value] -lt $position[$p.Name]) 'Reopen predecessor must execute earlier on same host'
 }
 Require-PublicationTransport $before
 # This unique continuation is explicitly the final remaining independent case;
 # no current job can manufacture results for the prior 46.
 $continuation=Read-JSON (Join-Path $PSScriptRoot 'native-continuation-plan.json')
 Must ($continuation.schema-ceq'weave-native60-continuation-v59'-and$continuation.product-ceq$inputPins.base-and
  $continuation.priorRun-eq52696590482-and$continuation.priorHead-ceq'9800765c585b5944451f790506cbc2bec50f62a8'-and
  $continuation.priorSourceManifestSHA256-ceq'bb52bbe9e013c3f33728125776d573c57e1252be7afb31f86fe04fcb33c8265b'-and
  $continuation.priorOriginalPlanSHA256-ceq$planSha-and$continuation.priorOrdinaryArtifactID-eq18218827178-and
  $continuation.priorOrdinaryArtifactSHA256-ceq'0d5ded455ceeed3d0f9cabc916331e5fce7ae018aa06638d9916f07a28188ab6'-and
  $continuation.priorOrdinaryManifestSHA256-ceq'ae57bcb102ab3dfe8c4c5122f9f4b3f1f13ca5165b01f0e185098e5739b4437d'-and
  $continuation.priorRawFullSHA256-ceq'1c06653f99fa79013286864c7b8bbefcf96b247c81bc494595cf930f1834aae0'-and$continuation.shards.Count-eq4) 'Exact immutable prior continuation provenance'
 $carried=[Collections.Generic.List[string]]::new();$remaining=[Collections.Generic.List[string]]::new()
 foreach($i0 in 0..3){
  $c=$continuation.shards[$i0];$full=@($plan.shards[$i0].ordered)
  $n=($c.priorPassed.Count);$m=($c.requiredSuffix.Count)
  Must ($c.shard-eq$i0+1-and$n-in@(10,11,12,13)-and$m-eq15-$n-and$m-eq@(4,2,5,3)[$i0]-and
   (($full[0..($n-1)].name)-join'|')-ceq($c.priorPassed-join'|')-and(($full[$n..14].name)-join'|')-ceq($c.requiredSuffix-join'|')-and
   ($c.originalTuples|ConvertTo-Json -Depth 8 -Compress)-ceq(@($full[$n..14])|ConvertTo-Json -Depth 8 -Compress)) 'Exact prior success/remaining original tuple partition'
  $order=@($c.requiredSuffix[1..($m-1)])+@($c.requiredSuffix[0])
  Must (($c.execute-join'|')-ceq($order-join'|')) 'Exact independently ordered target suffix only'
  foreach($name0 in $c.priorPassed){$carried.Add($name0)}
  foreach($name0 in $c.requiredSuffix){$remaining.Add($name0)}
 }
 Must ($carried.Count-eq46-and$remaining.Count-eq14-and(@($carried.ToArray()+$remaining.ToArray()|Sort-Object -CaseSensitive -Unique).Count-eq60)-and
  ($carried.ToArray()-join'|')-ceq($continuation.priorStrict46-join'|')-and($remaining.ToArray()-join'|')-ceq($continuation.required14-join'|')) 'Exact disjoint continuation inventory'
 foreach($p0 in $plan.reopenDependencies.PSObject.Properties){
  Must ($carried.Contains($p0.Name)-and$carried.Contains([string]$p0.Value)-and$continuation.reopenDependencies.($p0.Name)-ceq$p0.Value) 'Each original linked pair retained in the actual old same-host prefix'
 }
 Must ($continuation.reopenDependencies.PSObject.Properties.Name.Count-eq10) 'Exact inherited ten dependency roster'
 # Preserve distinct prior #332 raw; no earlier case, service or
 # installer is re-executed. Domain's historical original consumer RED
 # remains archived; exact narrow raw replay recovers only that one case.
 Must ($continuation.prior332Run-eq52706599662-and$continuation.prior332Head-ceq'b9f8d590ab97b4b8d0fe8db464b6c67c9a9fed89'-and
  $continuation.prior332SourceManifestSHA256-ceq'fed07f41b41c587317f573a4e0400a28b4ab4176831f686072ea39f8c40ff637'-and$continuation.prior332RawFullSHA256-ceq'bdf155065505adbd9f536eda066bdafde4b550ee7dc9ef609cf13471cbf659a0'-and
  $continuation.prior332RawReplaySHA256-ceq'aa44d644a3e4efb519f1748843ad451bfecde26e29e5139bfc6487e1db1b6b1e'-and$continuation.prior332DomainReplaySHA256-ceq'ca8a2ee414ae66c2483c3a71812cbe9da136aad08a49f7c1dc25f42ade7c18d6'-and
  $continuation.prior332DomainReplayed-ceq'typed-domain-rule-recovery-zh-compact'-and$continuation.prior332ServiceJob-eq163118426237-and
  $continuation.prior332ActualElapsedMs-eq490270-and$continuation.combinedPriorElapsedMs-eq2551551-and$continuation.nextShards.Count-eq1) 'Exact immutable second-run raw and combined prior clocks'
 Must ($continuation.prior333Run-eq52711862118-and$continuation.prior333Head-ceq'bcccfd8c072a4f3e64cc0bf207a99a9b468a1062'-and$continuation.prior333SourceManifestSHA256-ceq'144342c50046c7ed293d2c613b0d60243ce1d5b3cc0bd0120b14932a9afa80e7'-and$continuation.prior333RawFullSHA256-ceq'9bc0eef213891462939a68f62d540a4aca2e919e030a435ee3936997ee9edb19'-and$continuation.prior333RawReplaySHA256-ceq'96d49f510333e62c479bc9bc16d9637c239e5fa6aca096067011ca4de073a62b'-and$continuation.prior333ActualElapsedMs-eq240474-and$continuation.prior333ActualStrictCount-eq0-and$continuation.prior333UnsafeCount-eq4-and$continuation.prior333NotRunCount-eq3-and$continuation.combinedPriorElapsedMs-eq($continuation.prior335ActualElapsedMs+$continuation.prior334ActualElapsedMs+$continuation.priorAllElapsedMs+$continuation.prior332ActualElapsedMs+$continuation.prior333ActualElapsedMs)) 'Exact prior #333 immutable RED elapsed and no credit'
 Must ($continuation.prior334Run-eq52716879965-and$continuation.prior334Head-ceq'0beaa3cc0af7551a4319abe7d8a7912238a4f074'-and$continuation.prior334SourceManifestSHA256-ceq'd94ae96a010e8c156fed5d6ef562431e818a73b887bc3c4c9fbf38252e5e8f9d'-and$continuation.prior334RawFullSHA256-ceq'5b4004f195102fbf3c1731661445ce0a8d3325ae10b47f12444b67ef6e0a042a'-and$continuation.prior334RawReplaySHA256-ceq'17b9f20d4f75c37d17b7178586bda8b8650e0f6cc161f53c9a684579ea3ad9f9'-and$continuation.prior334ActualElapsedMs-eq287241-and$continuation.prior334ActualStrictCount-eq0-and$continuation.prior334UnsafeCount-eq7-and$continuation.prior334NotRunCount-eq0-and$continuation.currentRunBudgetMs-eq2400000-and$continuation.currentRunClockCount-eq2-and$continuation.historicalTimeIsEfficiencyOnly-eq$true) 'Exact #334 seven RED, historical timing receipt and original current run budget'
 Must ($continuation.prior335Run-eq52722520585-and$continuation.prior335Head-ceq'bd3a906708a79df0a7590bc1b991108eff84152a'-and$continuation.prior335SourceManifestSHA256-ceq'4695b928415024297adf041e1cb712d6ae9024a54c7bc5c57d70508446c27d22'-and$continuation.prior335RawFullSHA256-ceq'a25e801399621e2b926f95f4d33a1f295db561765a89c6324a77585febbcaf39'-and$continuation.prior335RawReplaySHA256-ceq'4b4dae04656dce4d8b192e178ad5da6010ca3f13f215951001a1ce1be5d66c0f'-and$continuation.prior335ActualElapsedMs-eq390519-and$continuation.prior335ActualStrictCount-eq6-and$continuation.prior335UnsafeCount-eq1-and$continuation.prior335NotRunCount-eq0) 'Exact #335 six strict and one genuine unsafe actual RED'
 $actual332=@('traffic-full-zh-compact','traffic-localization-zh-wide','typed-node-selection-intent-zh-compact','traffic-saturation-zh-compact','traffic-full-en-wide','traffic-localization-en-compact','typed-domain-rule-recovery-zh-compact')
 Must (($continuation.prior332Strict6-join'|')-ceq(($actual332[0..5])-join'|')-and($continuation.prior332Strict7-join'|')-ceq($actual332-join'|')) 'Exact six original strict successes plus one independent actual domain replay'
 $new7=@($remaining.ToArray()|Where-Object {$_ -cnotin $actual332})
 Must ($new7.Count-eq7-and($new7-join'|')-ceq($continuation.requiredRemaining7-join'|')-and@($actual332|Where-Object {$_ -cin $remaining.ToArray()}).Count-eq7) 'Exact seven remaining original members, no prior successful re-run'
 $actual335=@('typed-navigation-visits-zh-compact','traffic-rate-freshness-zh-compact','typed-inspector-session-lease-en-wide','traffic-rate-freshness-en-compact','traffic-rate-freshness-en-wide','traffic-rate-freshness-zh-wide')
 $actual335Pins=ConvertFrom-Json -InputObject '[{"case":"typed-navigation-visits-zh-compact","shard":1,"artifactId":18229815221,"rawSHA256":"6ab8171fa1b34e7958dc0612180f97c42f3352239fd4350c2a5646f93b5cc031","sourceTrace":"17c09cbf6f6d17c2815fd4c574e245e9421c945bd09daa677ea77e0424936bb0"},{"case":"traffic-rate-freshness-zh-compact","shard":2,"artifactId":18228089070,"rawSHA256":"7fde04ce49a8695c50fc51e09a38577a6c00b8efb51830a3d8e2ffcba00f14f8","sourceTrace":"edf4c3ea0ba1f657cc339a1244a045eb6d1e3f578a141f50ab7a2f623964f00c"},{"case":"typed-inspector-session-lease-en-wide","shard":3,"artifactId":18228698086,"rawSHA256":"19ebf2a7d6514b85b5b0f5ef5d649b068434da1d5e034d3b4c5cd0cbd7c1b307","sourceTrace":"a0d318e65d75ffb3e1f6c9bd1beebd253be847096c2515377ffecd82d4a427f5"},{"case":"traffic-rate-freshness-en-compact","shard":4,"artifactId":18228198312,"rawSHA256":"498b14e46383d8d4bc54214c1cb857ce55e0899997e7ab8021a5ec4abfc67cb1","sourceTrace":"b170425cecf1f7af1d49d7519fcefb230aba1be1642328fc24c325a476668da0"},{"case":"traffic-rate-freshness-en-wide","shard":5,"artifactId":18230115302,"rawSHA256":"87cc026d7190319cabad8dcfed7340729f3997027a4a4c83f116b608a0cfc6c3","sourceTrace":"6bffbaf7049a86c532df73df9febe61697ec24edb727c4a14a43d456b0786511"},{"case":"traffic-rate-freshness-zh-wide","shard":6,"artifactId":18228907162,"rawSHA256":"fedbc0def223e30a5f0401af6a524c67125a5a51703aaacb4ed27c901e510399","sourceTrace":"69e3488725bef4324d913cf7a4d669bb774e08192fe05b61c6213e1137ce7360"}]'
 Must (($continuation.prior335Strict6-join'|')-ceq($actual335-join'|')-and
  ($continuation.prior335StrictPins|ConvertTo-Json -Depth 8 -Compress)-ceq($actual335Pins|ConvertTo-Json -Depth 8 -Compress)-and
  @($actual335|Where-Object {$_ -cin $new7}).Count-eq6) 'Exact independently accepted six actual #335 case artifacts and trace pins'
 $new1=@($new7|Where-Object {$_ -cnotin $actual335})
 Must ($new1.Count-eq1-and($new1-join'|')-ceq($continuation.requiredRemaining1-join'|')-and
  @($carried.ToArray()+$actual332+$actual335+$new1|Sort-Object -CaseSensitive -Unique).Count-eq60) 'Exact prior59 plus sole final original target'
 $nextOrders=[Collections.Generic.List[object]]::new();$nextOrders.Add(@('typed-reviewed-direct-ingress-en-wide'))
 $nextFlat=[Collections.Generic.List[string]]::new()
 foreach($i0 in 0..0){
  $row0=$continuation.nextShards[$i0];$order0=@($nextOrders[$i0])
  Must ($row0.shard-eq$i0+1-and($row0.execute-join'|')-ceq($order0-join'|')-and$row0.originalTuples.Count-eq$order0.Count) 'Exact isolated target execution roster'
  for($j0=0;$j0-lt$order0.Count;$j0++){
   $name0=$order0[$j0];$orig0=@($priorRows|Where-Object {$_.name-ceq$name0})
   Must ($orig0.Count-eq1-and$name0-cin$new1-and($row0.originalTuples[$j0]|ConvertTo-Json -Depth 8 -Compress)-ceq($orig0[0]|ConvertTo-Json -Depth 8 -Compress)) 'Exact unchanged original tuple and cap for remaining target'
   Must (-not$nextFlat.Contains($name0)) 'No duplicate remaining target';$nextFlat.Add($name0)
  }
 }
 Must ($nextFlat.Count-eq1-and@($new1|Where-Object {$_ -cin $nextFlat.ToArray()}).Count-eq1-and
  @($plan.reopenDependencies.PSObject.Properties|Where-Object {$_.Name -cin $new1 -or $_.Value -cin $new1}).Count-eq0) 'Original ten links retained; one independently partitioned final case'
 $priorOrdinary=Read-JSON (Join-Path $PSScriptRoot 'prior-329-ordinary-before.json')
 Must ($priorOrdinary.Count-eq737-and$before.Count-eq737) 'Exact actual original ordinary payload roster'
 $actualMap=@{};foreach($b0 in $before){Must (!$actualMap.ContainsKey($b0.path)) 'Exact unique actual ordinary rows';$actualMap[$b0.path]=$b0}
 foreach($b0 in $priorOrdinary){$found=$actualMap[$b0.path];Must ($null-ne$found-and$found.path-ceq$b0.path-and$found.bytes-eq$b0.bytes-and$found.sha256-ceq$b0.sha256) 'Exact prior ordinary bytes used by each new owned case'}
 if($Segment -ceq 'Build'){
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
  $publish=Strict-Child (Join-Path $bundle ($kind+'-publish')) $bundle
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

  }
  Copy-Item -LiteralPath (Join-Path $root 'windows/artifacts/test-results/core-tests.trx') -Destination (Join-Path $out 'ordinary-core-tests.trx')
 }else{
  $expectedManifest=$env:WEAVE_NATIVE_SHARED_MANIFEST
  $sharedId=$env:WEAVE_NATIVE_SHARED_ARTIFACT_ID;$sharedDigest=$env:WEAVE_NATIVE_SHARED_ARTIFACT_DIGEST
  $ordinaryId=$env:WEAVE_NATIVE_ORDINARY_ARTIFACT_ID;$ordinaryDigest=$env:WEAVE_NATIVE_ORDINARY_ARTIFACT_DIGEST
  Must ($expectedManifest -cmatch '^[0-9a-f]{64}$' -and $sharedId -cmatch '^[1-9][0-9]{0,19}$' -and $ordinaryId -cmatch '^[1-9][0-9]{0,19}$' -and $sharedId -cne $ordinaryId -and
   $sharedDigest -cmatch '^[0-9a-f]{64}$' -and $ordinaryDigest -cmatch '^[0-9a-f]{64}$') 'Exact same-run immutable builder transport IDs/digests'
  Require-SharedDirectoryRoster
  $sharedPath=Strict-Child (Join-Path $bundle 'shared-build.json') $bundle
  Must ((FileHash $sharedPath) -ceq $expectedManifest) 'Exact immutable builder manifest SHA'
  $shared=Read-JSON $sharedPath
  Exact-SharedBinding $shared $planSha
  Must ((FileHash (Join-Path $out 'ordinary-before.json')) -ceq $shared.proofs.'ordinary-before.json'.sha256) 'Downloaded original ordinary publication differs'
  # Preserve the original admission files with their real same-run builder
  # evidence, and recheck all parser-source pins against this local checkout.
  $localEarly=Join-Path $root 'windows/artifacts/setup-boundary-tests/native-batch-273-preflight'
  Must (-not(Test-Path -LiteralPath $localEarly)) 'Fresh local early proof required'
  New-Item -ItemType Directory -Path $localEarly -Force|Out-Null
  foreach($n in @('powershell-parse-proof.json','managed-void-cleanup-control.json','license-preflight.json','LICENSE-Mihomo.txt','early-preflight.json')){
   Copy-Item -LiteralPath (Join-Path $bundle $n) -Destination (Join-Path $localEarly $n)
  }
  Require-EarlyPreflight
  Must ((FileHash (Join-Path $out 'source-input-pins.json')) -ceq $shared.proofs.'source-input-pins.json'.sha256) 'Local source manifest differs from builder'
  foreach($kind in @('typed','traffic')){
   $b=$shared.buildPins.$kind
   $qaManifest=Manifest (Strict-Child (Join-Path $bundle ($kind+'-publish')) $bundle)
   Require-PublicationTransport $qaManifest
   $name0=$kind+'-publish-before.json'
   $qaManifest|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out $name0) -Encoding utf8
   Must ((FileHash (Join-Path $out $name0)) -ceq $shared.proofs.$name0.sha256 -and $shared.proofs.$name0.sha256 -ceq $b.manifest -and
    (FileHash (Join-Path $bundle ($kind+'-publish/Weave.Windows.dll'))) -ceq $b.dll -and
    (FileHash (Join-Path $bundle ($kind+'-publish/Weave.Windows.exe'))) -ceq $b.exe -and $b.dll -cne $ordinarySha -and
    @($qaManifest|Where-Object {$_.path -like '*mihomo.exe' -or $_.path -like '*Weave.Core.Service.exe'}).Count -eq 0) 'Exact same-build QA publication'
   $buildPins[$kind]=[ordered]@{dll=$b.dll;exe=$b.exe;patch=$b.patch;manifest=$b.manifest}
  }
  Must ($buildPins.typed.dll -cne $buildPins.traffic.dll) 'Distinct typed/traffic QA binaries'
  $targetPlan=$continuation.nextShards[$ShardIndex-1]
  $selected=@(foreach($name0 in $targetPlan.execute){$candidate=@($priorRows|Where-Object {$_.name-ceq$name0});Must ($candidate.Count-eq1) 'Exact continuation original member';$candidate[0]})
  $expectedCases=@($selected.name)
  Must ($selected.Count-eq1-and($expectedCases-join'|')-ceq($targetPlan.execute-join'|')) 'Exact local continuation subset'
  [ordered]@{schema='weave-native60-shard-binding-v1';head=$pushEvent.after;parent=$pushEvent.before;repository=$pushEvent.repository;
   ref=$pushEvent.ref;runId=$env:GITHUB_RUN_ID;runAttempt=1;shard=$ShardIndex;planSHA256=$planSha;sourceManifestSHA256=$shared.sourceManifestSHA256;
   sharedManifestSHA256=$expectedManifest;sharedArtifactId=$sharedId;sharedArtifactDigest=$sharedDigest;ordinaryArtifactId=$ordinaryId;ordinaryArtifactDigest=$ordinaryDigest;
   coreTrxSHA256=$shared.coreTrxSHA256;expected=$expectedCases}|ConvertTo-Json -Depth 7|Set-Content -LiteralPath (Join-Path $out 'shard-binding.json') -Encoding utf8

  foreach($planned in $selected){
   $kind=[string]$planned.kind;$entry=[string]$planned.tuple
   $publish=Strict-Child (Join-Path $bundle ($kind+'-publish')) $bundle
   $qaDll=$buildPins[$kind].dll;$qaExe=$buildPins[$kind].exe
   $qaManifest=@(Read-JSON (Join-Path $out ($kind+'-publish-before.json')))
   $caseMode,$locale,$layout,$theme=$entry.Split('|')
   $name=if($kind -ceq 'traffic' -or $caseMode -cin @('share-lifecycle','status-layout','network-settings','network-reopen','knot-lifecycle','recheck-lifecycle','diagnostics-lifecycle','route-editor','route-editor-reopen','failed-retry','history-owner','connection-draft','batch-delete','batch-delete-reopen','receive-owner','receive-owner-reopen','import-ingress','import-ingress-reopen','navigation-visits','inspector-session-lease','camera-clipboard-privacy','home-applied-exit-member','update-installer-lease','reviewed-profile-import-undo','reviewed-direct-ingress','reviewed-profile-reopen','node-quality-selection','node-selection-intent','proxy-snapshot','proxy-recovery','domain-rule-recovery','reconnect-stop-lease','startup-health-lease','network-event-lease')){$kind+'-'+$caseMode+'-'+$locale+'-'+$layout}else{$kind+'-'+$caseMode}
   Must ($expectedCases -ccontains $name -and $name -ceq $planned.name) 'Unexpected QA case/plan binding'
   $caseRoot=Join-Path $caseBase.FullName $name;$caseEvidence=Join-Path $evidenceBase.FullName $name;$target=Join-Path $out $name;$log=Join-Path $out ($name+'-driver')
   Must (-not(Test-Path -LiteralPath $caseRoot) -and -not(Test-Path -LiteralPath $caseEvidence) -and -not(Test-Path -LiteralPath $target)) 'Fresh case roots required'
   $driverScript=if($kind -ceq 'traffic'){'Test-TrafficUiCase.ps1'}else{'Test-TypedRefreshUiCase.ps1'}
   $mode=$caseMode;$extra=@();$prior=$null
   if($kind -ceq 'traffic' -or $caseMode -cin @('status-layout','knot-lifecycle','route-editor','route-editor-reopen')){$extra=@('-Theme',$theme)}
   if($caseMode -ceq 'network-reopen'){
    $sourceMode='network-settings';$sourceName='typed-network-settings-'+$locale+'-'+$layout
    $prior=$predecessors[$sourceName];Must ($null -ne $prior -and $prior.verified -eq $true) 'No actual verified prior network settings drain for reopen'
    $extra=@('-ReopenFrom',$prior.caseRoot,'-ExpectedReopenReceipt',$prior.postClose,'-ExpectedReopenReceiptSha256',$prior.postCloseSHA256,
     '-ExpectedPredecessorMode',$sourceMode,'-ExpectedPredecessorCase',$sourceName)
   }elseif($caseMode -ceq 'route-editor-reopen'){
    $sourceMode='route-editor';$sourceName='typed-route-editor-en-wide'
    $prior=$predecessors[$sourceName];Must ($null -ne $prior -and $prior.verified -eq $true) 'No actual verified prior route edit drain for reopen'
    $extra+=@('-ReopenFrom',$prior.caseRoot,'-ExpectedReopenReceipt',$prior.postClose,'-ExpectedReopenReceiptSha256',$prior.postCloseSHA256,
     '-ExpectedPredecessorMode',$sourceMode,'-ExpectedPredecessorCase',$sourceName)
   }elseif($caseMode -cin @('batch-delete-reopen','receive-owner-reopen','import-ingress-reopen')){
    $sourceMode=$caseMode.Substring(0,$caseMode.Length-7);$sourceName='typed-'+$sourceMode+'-en-wide'
    $prior=$predecessors[$sourceName];Must ($null -ne $prior -and $prior.verified -eq $true) 'No actual verified feature predecessor drain'
    $extra=@('-ReopenFrom',$prior.caseRoot,'-ExpectedReopenReceipt',$prior.postClose,'-ExpectedReopenReceiptSha256',$prior.postCloseSHA256,
     '-ExpectedPredecessorMode',$sourceMode,'-ExpectedPredecessorCase',$sourceName)
   }elseif($caseMode -ceq 'reviewed-profile-reopen'){
    $sourceMode='reviewed-profile-import-undo';$sourceName='typed-reviewed-profile-import-undo-en-wide'
    $prior=$predecessors[$sourceName];Must ($null -ne $prior -and $prior.verified -eq $true) 'No actual verified reviewed import predecessor drain'
    $extra=@('-ReopenFrom',$prior.caseRoot,'-ExpectedReopenReceipt',$prior.postClose,'-ExpectedReopenReceiptSha256',$prior.postCloseSHA256,
     '-ExpectedPredecessorMode',$sourceMode,'-ExpectedPredecessorCase',$sourceName)
   }elseif($caseMode.StartsWith('reopen-')){
    $sourceMode=$caseMode.Substring(7);$sourceName='typed-'+$sourceMode
    $prior=$predecessors[$sourceName];Must ($null -ne $prior -and $prior.verified -eq $true) 'No actual verified prior drain for reopen'
    $mode='reopen'
    $extra=@('-ReopenFrom',$prior.caseRoot,'-ExpectedReopenReceipt',$prior.postClose,'-ExpectedReopenReceiptSha256',$prior.postCloseSHA256,
     '-ExpectedPredecessorMode',$sourceMode,'-ExpectedPredecessorCase',$sourceName)
   }
   $failed=$false;$redCopyComplete=$false
   Must ((FileHash (Join-Path $publish 'Weave.Windows.dll')) -ceq $qaDll -and (FileHash (Join-Path $publish 'Weave.Windows.exe')) -ceq $qaExe) 'QA binary pre-case drift'
   try{
    $max=if($kind -ceq 'traffic' -and $mode -cin @('full','rate-freshness')){185}elseif($mode -cin @('reopen','network-reopen','route-editor-reopen','batch-delete-reopen','receive-owner-reopen','import-ingress-reopen','reviewed-profile-reopen')){50}elseif($mode -cin @('failed-retry','history-owner','connection-draft','batch-delete','batch-delete-reopen','receive-owner','receive-owner-reopen','import-ingress','import-ingress-reopen','navigation-visits','camera-clipboard-privacy','home-applied-exit-member','update-installer-lease','reviewed-profile-import-undo','reviewed-direct-ingress','node-quality-selection','node-selection-intent','proxy-snapshot','proxy-recovery','domain-rule-recovery','reconnect-stop-lease','startup-health-lease','network-event-lease')){155}elseif($kind -ceq 'typed'){105}else{65}
    Must ($max -eq $planned.maxSeconds) 'Original per-case cap/plan binding'
    $driverArgs=@('-NoProfile','-File',(Join-Path $PSScriptRoot $driverScript),'-AppPath',(Join-Path $publish 'Weave.Windows.exe'),'-ExpectedAppSha256',$qaExe,
      '-CaseRoot',$caseRoot,'-EvidenceRoot',$caseEvidence,'-Mode',$mode,'-Locale',$locale,'-Layout',$layout)+$extra
    Run-Owned pwsh $driverArgs $work $log $max
   }catch{
    $failed=$true
    Write-Warning ("Native driver red: "+$name)
   }
   try{
    Copy-CaseEvidence $caseEvidence $target
    $redCopyComplete=$true
    if($failed){throw 'Actual child red or not drained; hard stop, raw diagnostic evidence preserved'}
    $caseProof=Verify-Case $name $kind $caseRoot $target $log
    Must ((FileHash (Join-Path $publish 'Weave.Windows.dll')) -ceq $qaDll -and (FileHash (Join-Path $publish 'Weave.Windows.exe')) -ceq $qaExe) 'QA binary post-case drift'
    if($null -ne $prior){
      [ordered]@{sourceCase=$sourceName;sourceMode=$sourceMode;targetCase=$name;normalDrainVerified=$true;postCloseSHA256=$prior.postCloseSHA256;
        appFinalSHA256=$prior.appFinalSHA256;driverSHA256=$prior.driverSHA256}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $target 'reopen-parent-proof.json') -Encoding utf8
    }
    if($kind -ceq 'typed' -and $mode -cin @('selected-all','cancel','observer','network-settings','route-editor','batch-delete','receive-owner','import-ingress','reviewed-profile-import-undo')){
      $pc=Join-Path $caseEvidence 'post-close-durable-hashes.json';$closed=Read-JSON $pc
      Must ($closed.synthetic -eq $true -and $closed.actualJobDrain -eq $true -and $closed.drained -eq $true -and $closed.mode -ceq $mode -and $closed.caseName -ceq $name) 'actual closed predecessor proof'
      $keys=@($closed.hashes.PSObject.Properties.Name|Sort-Object)
      Must (($keys -join ':') -ceq 'app-routes.bin:preferences.bin:subscriptions.bin') 'exact three synthetic predecessor hash keys'
      foreach($key in $keys){Must ($closed.hashes.$key -is [string] -and $closed.hashes.$key -cmatch '^[0-9a-f]{64}$') 'exact synthetic predecessor hash value'}
      Must ((FileHash $pc) -ceq (FileHash (Join-Path $target 'post-close-durable-hashes.json'))) 'predecessor receipt copy mismatch'
      $predecessors[$name]=[ordered]@{verified=$true;caseRoot=$caseRoot;postClose=$pc;postCloseSHA256=FileHash $pc;
       appFinalSHA256=FileHash (Join-Path $target 'app-process-final.json');driverSHA256=FileHash ($log+'.owned-process.json')}
    }
    $caseResults+=@([ordered]@{name=$name;status=if($script:diagnosticOnly){'diagnostic-only-pass'}else{'passed'}})
   }catch{
    $originalRed=$_
    Preserve-RedDiagnostic $caseRoot $target $log $kind
    $caseResults+=@([ordered]@{name=$name;status='unsafe-stop'})
    Write-Matrix
    # Only one allowlisted, source-audited, independent exact stage2 no-input
    # case may attempt a diagnostic continuation. All other red still stop.
    $continueDiagnostic=$false
    if($failed -and $redCopyComplete -and $kind -ceq 'typed' -and $null -eq $prior -and -not $predecessors.ContainsKey($name) -and $script:ordinaryObservationRedCount -lt 3 -and
       $name -cin @('typed-node-quality-selection-zh-compact','typed-proxy-snapshot-en-wide','typed-proxy-recovery-en-wide')){
     try{
      # These three explicitly independent modes have no reopen dependent.
      # No successful case is ever credited after this first latched RED.
      if(Confirm-ObservationReset $name $caseRoot $target $log $publish $qaManifest $before){
       $caseResults[-1].status='ordinary-red-reset';Write-Matrix
       $script:ordinaryObservationRedCount++;$script:diagnosticOnly=$true;$continueDiagnostic=$true
      }
     }catch{$caseResults[-1].status='unsafe-stop';$continueDiagnostic=$false;Write-Warning 'Owned observation reset unconfirmed; original strict red retained'}
    }
    if(-not $script:diagnosticOnly -and $script:diagnosticContinuationCount -eq 0 -and $failed -and $redCopyComplete -and $kind -ceq 'typed' -and
       $name -ceq 'typed-node-quality-selection-zh-compact' -and $null -eq $prior -and -not $predecessors.ContainsKey($name)){
     try{
      # Actual current source map contains no reopen depending on this case;
      # exact schedule/roster/closure proof is required at reviewed binding.
      $fresh=Read-RankDiagnosticFresh ([ordered]@{diagnosticOnly=$true;strictFinalGate=$false;name=$name;copyComplete=$redCopyComplete;failed=$failed;ordinal=1;
       predecessorCount=0;blockedDependents=@();target=$target;caseRoot=$caseRoot;caseEvidence=$caseEvidence;log=$log;publish=$publish;
       manifestSha='29430b3c9b88e4f8d3f77c3a134c6ee076f1df4775cd6608a7c2b71ac4713cc4';verifiedNoPhysicalPrefixSourceSha='0bb5c0e1a25a6c5ec25af86d08b57a7648b6b8ccd6f284787e78d50a787e188b'})
      $freshPath=Strict-Child (Join-Path $target 'parent-diagnostic-fresh-rank.json') $target
      $decisionPath=Strict-Child (Join-Path $target 'parent-diagnostic-only-decision.json') $target
      Must (-not(Test-Path -LiteralPath $freshPath) -and -not(Test-Path -LiteralPath $decisionPath)) 'fresh independent diagnostic evidence required'
      $fresh|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $freshPath -Encoding utf8
      Run-Owned python @('-X','utf8',(Join-Path $PSScriptRoot 'rank_policy.py'),'--raw',$target,'--driver',($log+'.owned-process.json'),'--fresh',$freshPath,'--output',$decisionPath,'--expected-manifest','29430b3c9b88e4f8d3f77c3a134c6ee076f1df4775cd6608a7c2b71ac4713cc4') $work (Join-Path $out ($name+'-diagnostic-policy')) 15
      $verdict=Read-JSON $decisionPath
      Must ($verdict.decision -ceq 'CONTINUE_DIAGNOSTIC_ONLY' -and $verdict.native60Credit -eq 0 -and $verdict.passedCase -is [bool] -and -not $verdict.passedCase -and
       $verdict.originalRedRetained -eq $true -and $verdict.terminalReleaseGate -ceq 'RED' -and $verdict.nextOnlyUnrelated -eq $true) 'actual strict diagnostic-only scope'
      $script:diagnosticContinuationCount=1;$script:diagnosticOnly=$true;$continueDiagnostic=$true
     }catch{Write-Warning 'Diagnostic continuation HOLD; original strict red retained'}
    }
    if(-not $continueDiagnostic){throw $originalRed}
    Write-Warning 'Only unrelated diagnostic cases may continue; original RED and native60 gate unchanged'
    continue
   }
   Write-Matrix
  }

 }
 # Actual exact both kinds unchanged, even when a shard never uses one.
 foreach($kind in @('typed','traffic')){
  $publish=Strict-Child (Join-Path $bundle ($kind+'-publish')) $bundle
  $afterPublish=Manifest $publish
  $afterPublish|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out ($kind+'-publish-after.json')) -Encoding utf8
  Must ((FileHash (Join-Path $out ($kind+'-publish-before.json'))) -ceq (FileHash (Join-Path $out ($kind+'-publish-after.json')))) 'Exact separate QA publication drift'
 }
 $buildPins|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $out 'qa-build-pins.json') -Encoding utf8
 if($Segment -ceq 'Shard'){
  Write-Matrix
  Must (-not $script:diagnosticOnly) 'Diagnostic-only sibling deliberately terminal RED; no full native60 credit'
  Must ($expectedCases.Count -eq 1 -and $caseResults.Count -eq $expectedCases.Count -and @($caseResults|Where-Object {$_.status -ceq 'passed'}).Count -eq $expectedCases.Count) 'Strict targeted continuation shard incomplete/red'
  for($i=0;$i -lt $expectedCases.Count;$i++){Must ($caseResults[$i].name -ceq $expectedCases[$i]) 'Exact shard order/disposition'}
 }
 $after=Manifest $ordinary
 $after|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $out 'ordinary-after.json') -Encoding utf8
 Must ((FileHash (Join-Path $out 'ordinary-before.json')) -ceq (FileHash (Join-Path $out 'ordinary-after.json'))) 'Ordinary product bytes changed'
 Write-QaTiming 'qa-timing-before-aggregate.json'
 $successful=$true
}finally{
 try{Write-Matrix;Write-QaTiming 'qa-timing-final.json'}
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
# The success receipts are created only after the original finally has finished
# checking product bytes and tracked source. A red shard keeps its raw matrix
# and all existing diagnostics, but never emits this success receipt.
Must $successful 'No complete segment evidence'
if($Segment -ceq 'Build'){
 $proofs=[ordered]@{}
 foreach($n in (Shared-ProofNames)){
  $src=Strict-Child (Join-Path $out $n) $out;$dst=Strict-Child (Join-Path $bundle $n) $bundle
  Copy-Item -LiteralPath $src -Destination $dst
  $proofs[$n]=[ordered]@{sha256=FileHash $src;bytes=(Get-Item -LiteralPath $src).Length}
 }
 foreach($kind in @('typed','traffic')){Require-PublicationTransport @(Read-JSON (Join-Path $out ($kind+'-publish-before.json')))}
 $core=Join-Path $out 'ordinary-core-tests.trx'
 $r=[ordered]@{schema='weave-native60-shared-v1';head=$pushEvent.after;parent=$pushEvent.before;repository=$pushEvent.repository;ref=$pushEvent.ref;
  runId=$env:GITHUB_RUN_ID;runAttempt=1;planSHA256=$planSha;sourceManifestSHA256=FileHash (Join-Path $out 'source-input-pins.json');coreTrxSHA256=FileHash $core;
  coreTrxBytes=(Get-Item -LiteralPath $core).Length;buildPins=$buildPins;proofs=$proofs}
 $sharedPath=Strict-Child (Join-Path $bundle 'shared-build.json') $bundle
 $r|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $sharedPath -Encoding utf8
 Require-SharedDirectoryRoster
 Exact-SharedBinding (Read-JSON $sharedPath) $planSha
 Copy-Item -LiteralPath $sharedPath -Destination (Join-Path $out 'shared-build.json')
 $manifestSha=FileHash $sharedPath
 $outputFile=Strict-Child $env:GITHUB_OUTPUT $runnerTemp
 Must (Test-Path -LiteralPath $outputFile -PathType Leaf) 'Exact Actions step output required'
 Add-Content -LiteralPath $outputFile -Value ('manifest-sha='+$manifestSha) -Encoding utf8
}else{
 $files=@('shard-binding.json','case-matrix.json','ordinary-before.json','ordinary-after.json','ordinary-final.json','qa-build-pins.json','qa-build-pins-final.json',
  'typed-publish-before.json','typed-publish-after.json','traffic-publish-before.json','traffic-publish-after.json','qa-timing-before-aggregate.json','qa-timing-final.json',
  'source-input-pins.json','source-pins.jsonl','early-preflight.json','powershell-parse-proof.json','managed-void-cleanup-control.json','license-preflight.json','LICENSE-Mihomo.txt')
 $pins0=[ordered]@{}
 foreach($n in $files){$f=Strict-Child (Join-Path $out $n) $out;$pins0[$n]=[ordered]@{sha256=FileHash $f;bytes=(Get-Item -LiteralPath $f).Length}}
 [ordered]@{schema='weave-native60-shard-final-v1';shard=$ShardIndex;head=$pushEvent.after;runId=$env:GITHUB_RUN_ID;runAttempt=1;
  sharedManifestSHA256=$expectedManifest;expected=$expectedCases;passed=$expectedCases.Count;files=$pins0;complete=$true}|ConvertTo-Json -Depth 10|Set-Content -LiteralPath (Join-Path $out 'shard-final.json') -Encoding utf8
}
