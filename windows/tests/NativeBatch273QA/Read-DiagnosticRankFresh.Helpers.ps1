# Source-only review projection. Not dot-sourced by the original strict
# controller. All parameters belong to its previously verified exact owned
# standard GitHub workflow; no invocation on personal Windows.
function Diagnostic-ProcessGone([int]$Id){
 if($Id -le 0){return $false}
 try{$p=[Diagnostics.Process]::GetProcessById($Id);$p.Dispose();return $false}
 catch [ArgumentException]{return $true}
}
function Diagnostic-ExactManifest($Publish,$Before,$After){
 # Uses original Manifest: reject reparse entries and hash every regular file.
 $now=Manifest $Publish
 $now|ConvertTo-Json -Depth 5|Set-Content -LiteralPath $After -Encoding utf8
 Must ((FileHash $After) -ceq (FileHash $Before)) 'fresh complete publication bytes changed'
 return [ordered]@{hash=FileHash $After;members=@($now).Count;rows=@($now)}
}
function Read-RankDiagnosticFresh($Context){
 # No flag in live production/normal strict gate; this is exact separate
 # diagnostic sibling only. Context literals must be source-bound by reviewed
 # controller and supplied only after successful original Copy-CaseEvidence.
 $case='typed-node-quality-selection-zh-compact'
 Must ($Context.diagnosticOnly -is [bool] -and $Context.diagnosticOnly -and $Context.strictFinalGate -is [bool] -and -not $Context.strictFinalGate -and
  $Context.name -ceq $case -and $Context.copyComplete -is [bool] -and $Context.copyComplete -and $Context.failed -is [bool] -and $Context.failed -and $Context.ordinal -eq 1 -and
  $Context.predecessorCount -eq 0 -and $Context.blockedDependents.Count -eq 0) 'exact diagnostic-only isolated no-dependent first RED'
 $target=Strict-Child $Context.target $out
 $caseRoot=Strict-Child $Context.caseRoot $caseBase.FullName
 $caseEvidence=Strict-Child $Context.caseEvidence $evidenceBase.FullName
 Must ((Split-Path $target -Leaf) -ceq $case -and (Split-Path $caseRoot -Leaf) -ceq $case -and (Split-Path $caseEvidence -Leaf) -ceq $case) 'exact owned fresh fixture paths'
 foreach($x in @($target,$caseRoot,$caseEvidence)){
  $i=Get-Item -LiteralPath $x -Force;Must ($i.PSIsContainer -and ($i.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0) 'verified owned fixture roots only'
 }
 $driver=Read-JSON (Strict-Child ($Context.log+'.owned-process.json') $out)
 $app=Read-JSON (Strict-Child (Join-Path $target 'app-process-final.json') $target)
 Must ($app.primaryFailure.message -ceq 'Batch A native control: actual stable complete dynamic modal across the single screenshot' -and
   $app.primaryFailure.stage -ceq 'case-body' -and $app.mode -ceq 'node-quality-selection' -and $app.locale -ceq 'zh' -and
   $driver.actualExitCode -eq 1 -and $driver.driverDrained -eq $true -and $app.unsafeContinuation -eq $false -and (Verified-ContainedDrain $app $driver) -and
   $app.job.final.totalProcesses -eq 2 -and $app.finalizationErrors.Count -eq 0) 'only known benign owned rank stage2 geometry after drain'
 $source=Strict-Child (Join-Path $PSScriptRoot 'source-pins.json') $PSScriptRoot
 Must (($Context.manifestSha -cmatch '^[0-9a-f]{64}$') -and (FileHash $source) -ceq $Context.manifestSha) 'exact diagnostic sibling source manifest'
 $pins=Read-JSON $source
 foreach($entry in $pins.files.PSObject.Properties){Require-Hash (Strict-Child (Join-Path $PSScriptRoot $entry.Name) $PSScriptRoot) $entry.Value.sha256 $entry.Value.bytes 'diagnostic-fresh-bound'}
 # Exact scope manifest must include all three new inert helper files and
 # the source-projected node helper, verifier, driver. No caller booleans.
 foreach($n in @('DiagnosticInputRead.cs','rank_policy.py','rank_diagnostic_contract.py','Read-DiagnosticRankFresh.Helpers.ps1','Test-NodeQualityUiCase.Helpers.ps1','Test-TypedRefreshUiCase.ps1','verify_proxy_recovery.py')){
  Must ($null -ne $pins.files.PSObject.Properties[$n]) 'missing diagnostic-source contract member'
 }
 Must ($Context.verifiedNoPhysicalPrefixSourceSha -ceq (FileHash (Join-Path $PSScriptRoot 'Test-NodeQualityUiCase.Helpers.ps1'))) 'exact source audited stage1/2 no physical input'
 # Existing tracked-source diff and both publications, no changes to real
 # settings or process desktop, and no real core/service executable.
 & git -C $root diff --quiet HEAD -- windows/src app/src/main/assets/geodata windows/tests/Weave.ServiceProbe windows/build.ps1 .github/workflows/windows-preview.yml
 Must ($LASTEXITCODE -eq 0) 'tracked shipping or workflow source drift'
 $ordinaryAfter=Strict-Child (Join-Path $out ($case+'-diagnostic-ordinary-after.json')) $out
 $qaAfter=Strict-Child (Join-Path $out ($case+'-diagnostic-qa-after.json')) $out
 Must (-not(Test-Path -LiteralPath $ordinaryAfter) -and -not(Test-Path -LiteralPath $qaAfter)) 'diagnostic fresh publication receipts must be new'
 $om=Diagnostic-ExactManifest $ordinary (Join-Path $out 'ordinary-before.json') $ordinaryAfter
 $qm=Diagnostic-ExactManifest $Context.publish (Join-Path $out 'typed-publish-before.json') $qaAfter
 $current=@($qm.rows)
 Must (@($current|Where-Object {$_.path -like '*mihomo.exe' -or $_.path -like '*Weave.Core.Service.exe'}).Count -eq 0) 'no real QA core/service'
 # Original parent exact trace/strict copied proof; no app/driver process
 # is allowed to survive or PID reused, no foreground manipulation.
 $a=Join-Path $target 'typed-refresh-native-trace.jsonl';$b=Join-Path $target 'parent-red-recovered-typed-refresh-native-trace.jsonl'
 $trace=Strict-Child (Join-Path $caseRoot 'typed-refresh-native-trace.jsonl') $caseRoot
 Must ((FileHash $a) -ceq (FileHash $b) -and (FileHash $trace) -ceq (FileHash $a)) 'actual exact stable original/copy/recovered red trace'
 $dp=[int]$driver.ownedProcessId;$ap=[int]$app.ownedProcessId
 Must ((Diagnostic-ProcessGone $dp) -and (Diagnostic-ProcessGone $ap)) 'both actual prior PIDs absent or re-used HOLD'
 $all=[Diagnostics.Process]::GetProcessesByName('Weave.Windows')
 try{$matched=$all.Length}finally{foreach($p in $all){$p.Dispose()}}
 Must ($matched -eq 0) 'no matching app processes remain'
 # Native C# query only: preexisting controller-owned foreground & active
 # desktop or return null HOLD. Never switch desktop or force focus.
 Add-Type -Path (Join-Path $PSScriptRoot 'DiagnosticInputRead.cs')
 $clock=[Diagnostics.Stopwatch]::StartNew()
 $first=[WeaveDiagnosticOnly.Collector]::NativeSnapshot()
 Must ($null -ne $first -and $first.pressedCount -eq 0) 'actual already-owned input desktop absent or keys held'
 Start-Sleep -Milliseconds 120
 $second=[WeaveDiagnosticOnly.Collector]::NativeSnapshot()
 Must ($null -ne $second -and $second.pressedCount -eq 0 -and $clock.Elapsed.TotalMilliseconds -le 3000) 'actual second fresh no-input sample unavailable'
 $now=[Diagnostics.Stopwatch]::GetTimestamp()
 $remain=[int][Math]::Floor(($qaBudgetSeconds-$qaClock.Elapsed.TotalSeconds)*1000)
 Must ($remain -ge 5000 -and (Diagnostic-ProcessGone $dp) -and (Diagnostic-ProcessGone $ap)) 'fresh original deadline and process drain still true'
 $all=[Diagnostics.Process]::GetProcessesByName('Weave.Windows');try{$matched=$all.Length}finally{foreach($p in $all){$p.Dispose()}}
 Must ($matched -eq 0) 'no matching app process after both input samples'
 $fresh=[ordered]@{schema='diagnostic-rank-postred-v1';diagnosticOnly=$true;strictFinalGate=$false;sourceContractPinned=$true;sourceContractSha=FileHash $source;sourceHelperSha=$Context.verifiedNoPhysicalPrefixSourceSha;trackedSourceUnchanged=$true;rootsVerified=$true;noRealCoreOrService=$true;
  driverPid=$dp;appPid=$ap;driverGone=$true;appGone=$true;matchingAppProcesses=$matched;controllerPid=$PID;inputSamples=@($first,$second);frequency=[Diagnostics.Stopwatch]::Frequency;currentTick=$now;budgetRemainMs=$remain;
  ordinaryBeforeSha=FileHash (Join-Path $out 'ordinary-before.json');ordinaryAfterSha=FileHash $ordinaryAfter;qaBeforeSha=FileHash (Join-Path $out 'typed-publish-before.json');qaAfterSha=FileHash $qaAfter;
  traceSha=FileHash $a;recoveredTraceSha=FileHash $b;sourceNoPhysicalPrefix=$true;blockedDependents=@();predecessorCount=0;diagnosticRedOrdinal=1}
 return $fresh
}
