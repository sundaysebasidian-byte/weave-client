param([Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -cne 'push' -or $env:GITHUB_RUN_ATTEMPT -cne '1' -or
  $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-typed-traffic-1226-v4-saturation' -or $env:GITHUB_WORKFLOW -ne 'Windows preview'){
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
    $event.ref -cne 'refs/heads/windows/qa-typed-traffic-1226-v4-saturation' -or $event.repository.full_name -cne 'sundaysebasidian-byte/weave-client' -or
    $event.before -cne '1c141ec1b3ff07cf0fdcced7b244f8ea050dad4e' -or $event.after -cne $head -or
    $event.created -isnot [bool] -or $event.created -ne $false -or
    $event.deleted -isnot [bool] -or $event.deleted -ne $false -or
    $event.forced -isnot [bool] -or $event.forced -ne $false){throw 'Not the exact expected non-forced isolated QA ref advancement'}
 return [ordered]@{event='push';runAttempt=1;repository='sundaysebasidian-byte/weave-client';ref='refs/heads/windows/qa-typed-traffic-1226-v4-saturation';before=$event.before;after=$head;created=$false;deleted=$false;forced=$false;verified=$true}
}
$pushEvent=Read-ExactPushEvent
function FileHash($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function Git-Value([string[]]$A){$v=& git -C $root @A;if($LASTEXITCODE -ne 0){throw "Git preflight failed"};return ($v -join "`n").Trim()}
function Must([bool]$ok,[string]$why){if(-not $ok){throw $why}}
$base=Canonical-SafePath (Join-Path $root 'windows/artifacts/setup-boundary-tests')
$out=Strict-Child $OutputDirectory $base
Must ($out -ceq (Join-Path $base 'native-batch-273-preflight') -and (Test-Path -LiteralPath $base -PathType Container) -and -not(Test-Path -LiteralPath $out)) 'Exact fresh early preflight evidence directory required'
New-Item -ItemType Directory -Path $out|Out-Null
$started=[DateTime]::UtcNow
$timer=[Diagnostics.Stopwatch]::StartNew()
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
 $paths=@((Join-Path $root 'windows/tests/Test-SetupBoundary.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch273Preflight.ps1'),
          (Join-Path $root 'windows/tests/Test-DesktopInteraction.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch273QA.ps1'),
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
  $currentPath=Canonical-SafePath (Join-Path $PSScriptRoot 'HistoricalTrafficDriverV3.txt')
  Must ((FileHash $currentPath) -ceq '626d3f3cb91027170217f3f9b09891ee6228d44de73e7fa2260c8410528463bc' -and (Get-Item -LiteralPath $currentPath).Length -eq 33110) 'Exact frozen historical corrected source' 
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
 Must ($null -eq $result.controlError -and $result.files.Count -eq 6 -and @($result.files|Where-Object {$_.errorCount -ne 0}).Count -eq 0 -and
   $null -ne $result.priorTraffic -and $result.priorTraffic.errorCount -gt 0 -and $null -ne $result.oldLiteral -and $result.oldLiteral.errorCount -gt 0 -and
   $null -ne $result.newLiteral -and $result.newLiteral.errorCount -eq 0 -and $result.valueMatched -eq $true -and
   $result.valueSha256 -ceq '04644fb060548bd6404073976c19a1e37316c5d5f7e6e42b34a7d64ab6e713dd') 'Actual PowerShell syntax or exact red/green literal gate failed; parser receipt preserved'
 Write-Host ("Actual PowerShell "+$result.version+": all six ParseFile inputs green; exact historical full driver and broken literal red; corrected literal exact Unicode green")
}


# Fail closed until explicitly rebound to actual authorized product commit.
$parents=@((Git-Value @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)})
Must ($parents.Count -eq 1 -and $parents[0] -ceq '1c141ec1b3ff07cf0fdcced7b244f8ea050dad4e' -and (Git-Value @('rev-parse','HEAD:windows/src')) -ceq '1cd733c7a9ee80f5c3a9b6a6881ad8358f654e07' -and
 (Git-Value @('rev-parse',($parents[0]+'^{tree}'))) -ceq 'edaed74b9185e56996643a9c840895e637644157' -and
 (Git-Value @('rev-parse','HEAD:.github/workflows/windows-preview.yml')) -ceq '6a7e98287be97cf8a1cc4093f20b1ea6e1c299e0') 'Exact authorized saturation product parent/tree/workflow required'
Test-ActualPowerShellParser
Test-VoidCleanupCallBinding
[ordered]@{schema='pr273-early-preflight-push-v1';pushEvent=$pushEvent;parent=$parents[0];head=Git-Value @('rev-parse','HEAD');tree='edaed74b9185e56996643a9c840895e637644157';
 startedUtc=$started.ToString('o');completedUtc=[DateTime]::UtcNow.ToString('o');elapsedMs=$timer.ElapsedMilliseconds;
 powershell=$PSVersionTable.PSVersion.ToString();parserSha256=FileHash (Join-Path $out 'powershell-parse-proof.json');
 managedSha256=FileHash (Join-Path $out 'managed-void-cleanup-control.json');result='PASS'}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $out 'early-preflight.json') -Encoding utf8
Write-Host ('EARLY_NATIVE_QA_PARSER_AND_MANAGED_PASS elapsedMs='+$timer.ElapsedMilliseconds)
