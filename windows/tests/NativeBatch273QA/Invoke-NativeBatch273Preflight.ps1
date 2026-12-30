param([Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
if($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_OS -ne 'Windows' -or $env:GITHUB_EVENT_NAME -cne 'push' -or $env:GITHUB_RUN_ATTEMPT -cne '1' -or
  $env:GITHUB_REPOSITORY -cne 'sundaysebasidian-byte/weave-client' -or $env:GITHUB_REF -cne 'refs/heads/windows/qa-055-native1-1230-c661196-neutral-driver-schema' -or $env:GITHUB_WORKFLOW -ne 'Windows preview'){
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
    $event.ref -cne 'refs/heads/windows/qa-055-native1-1230-c661196-neutral-driver-schema' -or $event.repository.full_name -cne 'sundaysebasidian-byte/weave-client' -or
    $event.before -cne 'c66119674a05027ca93d8a3aaf1a6ad178fb78d3' -or $event.after -cne $head -or
    $event.created -isnot [bool] -or $event.created -ne $false -or
    $event.deleted -isnot [bool] -or $event.deleted -ne $false -or
    $event.forced -isnot [bool] -or $event.forced -ne $false){throw 'Not the exact expected non-forced isolated QA ref advancement'}
 return [ordered]@{event='push';runAttempt=1;repository='sundaysebasidian-byte/weave-client';ref='refs/heads/windows/qa-055-native1-1230-c661196-neutral-driver-schema';before=$event.before;after=$head;created=$false;deleted=$false;forced=$false;verified=$true}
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

function Invoke-OfficialMihomoLicenseFetch([string]$Uri,[string]$Target) {
 try {
  $response=Invoke-WebRequest -Uri $Uri -OutFile $Target -PassThru -ConnectionTimeoutSeconds 10 -OperationTimeoutSeconds 10 -MaximumRedirection 2 -ErrorAction Stop
  return [int]$response.StatusCode
 }catch{
  $response=$_.Exception.Response
  if($null -ne $response -and [int]$response.StatusCode -eq 503){return 503}
  throw
 }
}
function Resolve-QAPinnedMihomoLicense([string]$CheckoutLicense,[string]$OwnedOutput,[string]$CheckoutBlob,[scriptblock]$Fetch,[scriptblock]$Delay) {
 $url='https://raw.githubusercontent.com/MetaCubeX/mihomo/v1.19.30/LICENSE'
 $expectedSha='3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986'
 $expectedBlob='f288702d2fa16d3cdf0035b15a9fcbc552cd88e7'
 $expectedBytes=35149
 $checkout=Canonical-SafePath $CheckoutLicense
 $owned=Canonical-SafePath $OwnedOutput
 $sourceMeta=Get-Item -LiteralPath $checkout -Force
 if($CheckoutBlob -cne $expectedBlob -or $sourceMeta.PSIsContainer -or $sourceMeta.Length -ne $expectedBytes -or
    ($sourceMeta.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or (FileHash $checkout) -cne $expectedSha){
  throw 'Exact byte-identical official-tag checkout license required before any fetch.'
 }
 if(-not(Test-Path -LiteralPath $owned -PathType Container)){throw 'Missing owned license evidence root'}
 $dest=Strict-Child (Join-Path $owned 'LICENSE-Mihomo.txt') $owned
 $pending=Strict-Child (Join-Path $owned ('license-'+[Guid]::NewGuid().ToString('N')+'.pending')) $owned
 if((Test-Path -LiteralPath $dest) -or (Test-Path -LiteralPath $pending)){throw 'Fresh QA license evidence destination required'}
 $attempts=@();$source=$null
 try {
  for($i=1;$i -le 3;$i++){
   $status=& $Fetch $url $pending
   if($status -isnot [int] -and $status -isnot [long]){throw 'License fetch did not return an exact HTTP status'}
   $attempts+=@([ordered]@{attempt=$i;status=[int]$status})
   if($status -eq 200){
    $file=Get-Item -LiteralPath (Canonical-SafePath $pending) -Force
    if($file.PSIsContainer -or $file.Length -ne $expectedBytes -or (FileHash $pending) -cne $expectedSha){throw 'Official license bytes mismatch; no fallback on invalid content'}
    $source='official-url';break
   }
   if($status -ne 503){throw 'Only HTTP 503 may be retried or use the verified checkout fallback'}
   if(Test-Path -LiteralPath $pending){
    $file=Get-Item -LiteralPath (Canonical-SafePath $pending) -Force
    if($file.PSIsContainer){throw 'Unexpected pending license directory'}
    Remove-Item -LiteralPath $pending -ErrorAction Stop
   }
   if($i -lt 3){& $Delay $i}
  }
  if($null -eq $source){
   # Fallback is not an alternate text: official tagged LICENSE and the exact
   # existing repository root LICENSE share the same Git blob and bytes.
   Copy-Item -LiteralPath $checkout -Destination $pending -ErrorAction Stop
   $source='verified-checkout-identical'
  }
  $final=Get-Item -LiteralPath (Canonical-SafePath $pending) -Force
  if($final.PSIsContainer -or $final.Length -ne $expectedBytes -or (FileHash $pending) -cne $expectedSha){throw 'Approved exact license materialization mismatch'}
  [IO.File]::Move($pending,$dest,$false)
  return [ordered]@{schema='qa-pinned-mihomo-license-v1';url=$url;upstreamRef='MetaCubeX/mihomo v1.19.30';upstreamBlob=$expectedBlob;
    checkoutBlob=$CheckoutBlob;checkoutSha256=FileHash $checkout;source=$source;attempts=$attempts;bytes=$expectedBytes;sha256=FileHash $dest;result='PASS'}
 }finally{
  if(Test-Path -LiteralPath $pending){
   $file=Get-Item -LiteralPath (Canonical-SafePath $pending) -Force
   if($file.PSIsContainer){throw 'Unexpected pending license directory'}
   Remove-Item -LiteralPath $pending -ErrorAction Stop
  }
 }
}

function Test-LiveTraceSharing{
 $proof=[ordered]@{schema='qa-live-trace-share-v1';typedDriverSha256=$null;oldReaderBlocksWriter=$null;oldWriterBlocksReadAllBytes=$null;secondWriterBlocked=$null;firstBytes=0;firstSha256=$null;firstEvents=0;finalBytes=0;finalSha256=$null;finalEvents=0;writerWhileReaderHeld=$false;readerWhileWriterHeld=$false;invalid=@();fixtureRemoved=$false;result='FAIL';errorType=$null;hresult=$null}
 $case=$null;$path=$null;$created=$false;$oldReader=$null;$reader=$null;$writer=$null
 try{
  Must ($IsWindows -and $env:RUNNER_OS -ceq 'Windows') 'Actual Windows share semantics required'
  $driver=Canonical-SafePath (Join-Path $PSScriptRoot 'Test-TypedRefreshUiCase.ps1')
  $proof.typedDriverSha256=FileHash $driver
  $tok=$null;$err=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile($driver,[ref]$tok,[ref]$err)
  Must (@($err).Count -eq 0) 'Exact parsed live trace reader'
  foreach($n in @('Canonical-RunnerPath','Within','Read-LiveTypedTrace')){
   $defs=@($ast.FindAll({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -ceq $n},$true))
   Must ($defs.Count -eq 1) 'Exact unique live reader function'
   . ([scriptblock]::Create($defs[0].Extent.Text))
  }
  $runner=Canonical-SafePath (Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
  $CaseRoot=Strict-Child (Join-Path $runner ('qa-live-trace-'+[Guid]::NewGuid().ToString('N'))) $runner
  Must (-not(Test-Path -LiteralPath $CaseRoot)) 'Fresh live trace control root required'
  $case=$CaseRoot
  New-Item -ItemType Directory -Path $case -ErrorAction Stop|Out-Null;$created=$true
  $path=Strict-Child (Join-Path $case 'typed-refresh-native-trace.jsonl') $case
  $utf8=[Text.UTF8Encoding]::new($false,$true)
  $one=$utf8.GetBytes('{"kind":"probe","operation":0,"tick":1,"value":"甲"}'+"`r`n")
  $two=$utf8.GetBytes('{"kind":"probe","operation":0,"tick":2,"value":"乙"}'+"`n")
  $initial=[IO.File]::Open($path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  try{$initial.Write($one,0,$one.Length)}finally{$initial.Dispose()}
  function Share-Rejection([scriptblock]$Action){
   try{& $Action;return 0}catch{
    $e=$_.Exception
    while($null -ne $e){if($e -is [IO.IOException]){return [int]($e.HResult -band 65535)};$e=$e.InnerException}
    throw
   }
  }
  # Simulate exactly the-old read flags without timing-dependent scheduling.
  $oldReader=[IO.File]::Open($path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
  $proof.oldReaderBlocksWriter=Share-Rejection {$w=[IO.File]::Open($path,[IO.FileMode]::Append,[IO.FileAccess]::Write,[IO.FileShare]::Read);try{}finally{$w.Dispose()}}
  $oldReader.Dispose();$oldReader=$null
  # Both handles are alive together; writer continues to deny further writers.
  $reader=[IO.File]::Open($path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::ReadWrite)
  $writer=[IO.File]::Open($path,[IO.FileMode]::Append,[IO.FileAccess]::Write,[IO.FileShare]::Read)
  $proof.oldWriterBlocksReadAllBytes=Share-Rejection {$null=[IO.File]::ReadAllBytes($path)}
  $proof.secondWriterBlocked=Share-Rejection {$w=[IO.File]::Open($path,[IO.FileMode]::Append,[IO.FileAccess]::Write,[IO.FileShare]::Read);try{}finally{$w.Dispose()}}
  $first=Read-LiveTypedTrace 600
  $proof.firstBytes=$first.raw.Length;$proof.firstSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($first.raw)).ToLowerInvariant();$proof.firstEvents=@($first.events).Count
  $proof.readerWhileWriterHeld=($proof.firstEvents -eq 1 -and $first.events[0].tick -eq 1 -and $first.events[0].value -ceq '甲' -and $proof.firstSha256 -ceq [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($one)).ToLowerInvariant())
  $writer.Write($two,0,$two.Length);$writer.Flush()
  $both=[byte[]]($one+$two)
  $raw=[byte[]]::new($both.Length);$reader.ReadExactly($raw,0,$raw.Length)
  $proof.writerWhileReaderHeld=([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)) -ceq [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($both)))
  $final=Read-LiveTypedTrace 600
  $proof.finalBytes=$final.raw.Length;$proof.finalSha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($final.raw)).ToLowerInvariant();$proof.finalEvents=@($final.events).Count
  Must ($proof.finalEvents -eq 2 -and $final.events[0].tick -eq 1 -and $final.events[1].tick -eq 2 -and $final.events[1].value -ceq '乙' -and $proof.finalSha256 -ceq [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($both)).ToLowerInvariant()) 'Exact complete shared trace prefix required'
  $writer.Dispose();$writer=$null;$reader.Dispose();$reader=$null
  foreach($test in @(
   @{name='incomplete';bytes=$utf8.GetBytes('{')},
   @{name='malformed';bytes=$utf8.GetBytes('{'+"`n")},
   @{name='invalid-utf8';bytes=[byte[]]@(255,10)},
   @{name='empty-line';bytes=$utf8.GetBytes("`n")},
   @{name='non-object';bytes=$utf8.GetBytes('42'+"`n")},
   @{name='oversized';bytes=[byte[]]::new(2097153)},
   @{name='empty';bytes=[byte[]]::new(0)})){
   [IO.File]::WriteAllBytes($path,$test.bytes)
   $rejected=$false;try{$null=Read-LiveTypedTrace 40}catch{$rejected=$true}
   $proof.invalid+=@([ordered]@{name=$test.name;rejected=$rejected})
  }
  Must ($proof.oldReaderBlocksWriter -eq 32 -and $proof.oldWriterBlocksReadAllBytes -eq 32 -and $proof.secondWriterBlocked -eq 32 -and
   $proof.readerWhileWriterHeld -and $proof.writerWhileReaderHeld -and @($proof.invalid).Count -eq 7 -and @($proof.invalid|Where-Object {-not $_.rejected}).Count -eq 0) 'Actual old/new Windows share and bounded live reader controls'
  $proof.result='PASS'
 }catch{$proof.errorType=$_.Exception.GetType().Name;$proof.hresult=$_.Exception.HResult}
 finally{
  try{
   if($null -ne $writer){$writer.Dispose()}
   if($null -ne $reader){$reader.Dispose()}
   if($null -ne $oldReader){$oldReader.Dispose()}
   if($created){
    if($null -ne $path -and (Test-Path -LiteralPath $path)){$null=Strict-Child $path $case;[IO.File]::Delete($path)}
    $null=Strict-Child $case $runner;[IO.Directory]::Delete($case,$false);$proof.fixtureRemoved=-not(Test-Path -LiteralPath $case)
   }
  }catch{$proof.result='FAIL';$proof.errorType=$_.Exception.GetType().Name;$proof.hresult=$_.Exception.HResult}
 }
 return $proof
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
 $live=Test-LiveTraceSharing
 [ordered]@{schema='batch-a-managed-void-cleanup-v1';powershell=$PSVersionTable.PSVersion.ToString();controls=$controls;liveTraceShare=$live}|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $out 'managed-void-cleanup-control.json') -Encoding utf8
 Must ($controls.Count -eq 2 -and $controls[0].expectSuccess -eq $true -and $controls[0].returned -eq $true -and $controls[0].caught -eq $false -and $controls[0].expectedException -eq $false -and $controls[0].continued -eq $true -and
  $controls[1].expectSuccess -eq $false -and $controls[1].returned -eq $false -and $controls[1].caught -eq $true -and $controls[1].expectedException -eq $true -and $controls[1].continued -eq $true) 'Managed void cleanup call binding/failure evidence not verified'
 Must ($live.result -ceq 'PASS' -and $live.fixtureRemoved -is [bool] -and $live.fixtureRemoved -eq $true) 'Actual Windows live trace sharing controls failed; bounded managed receipt preserved'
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
# Cross-check the *actual driver's literal runtime admission* against the
# independently pinned manifest and real local file bytes BEFORE any build.
# Parse only: no dot-source/execute of driver or helper, no network or app.
function Test-ActualDirectHelperPins([string]$QaPath){
 $dir=Canonical-SafePath $QaPath
 $driverPath=Strict-Child (Join-Path $dir 'Test-TypedRefreshUiCase.ps1') $dir
 $manifestPath=Strict-Child (Join-Path $dir 'source-pins.json') $dir
 foreach($path in @($driverPath,$manifestPath)){
  $fi=Get-Item -LiteralPath $path -Force
  Must (-not $fi.PSIsContainer -and ($fi.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $fi.Length -gt 0 -and $fi.Length -le 256KB) 'bounded actual helper-pin audit source'
 }
 $pins=[Text.UTF8Encoding]::new($false,$true).GetString([IO.File]::ReadAllBytes($manifestPath))|ConvertFrom-Json -Depth 100 -DateKind String -ErrorAction Stop
 $pattern='^Test-[A-Za-z0-9-]+\.Helpers\.ps1$'
 $manifestNames=@($pins.files.PSObject.Properties|Where-Object {$_.Name -cmatch $pattern}|ForEach-Object {$_.Name}|Sort-Object -CaseSensitive)
 $dirNames=@(Get-ChildItem -LiteralPath $dir -Force|Where-Object {$_.Name -cmatch $pattern}|ForEach-Object {$_.Name}|Sort-Object -CaseSensitive)
 Must ($manifestNames.Count -gt 0 -and $manifestNames.Count -le 32 -and @($manifestNames|Sort-Object -CaseSensitive -Unique).Count -eq $manifestNames.Count -and ($manifestNames -join '|') -ceq ($dirNames -join '|')) 'exact manifest and directory helper roster'
 $tok=$null;$errors=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile($driverPath,[ref]$tok,[ref]$errors)
 Must (@($errors).Count -eq 0) 'actual typed helper guardian parses'
 $assign=@($ast.FindAll({param($n)$n -is [System.Management.Automation.Language.AssignmentStatementAst]},$true))
 $commands=@($ast.FindAll({param($n)$n -is [System.Management.Automation.Language.CommandAst]},$true))
 $dot=@($commands|Where-Object {$_.InvocationOperator -eq [System.Management.Automation.Language.TokenKind]::Dot})
 $decl=@()
 foreach($item in $assign){
  $m=[regex]::Match($item.Extent.Text,"^\`$(?<v>[A-Za-z][A-Za-z0-9]*)\s*=\s*Join-Path \`$PSScriptRoot '(?<n>Test-[A-Za-z0-9-]+\.Helpers\.ps1)'$")
  if($m.Success){Must ([object]::ReferenceEquals($item.Parent,$ast.EndBlock)) 'actual helper assignment must be top-level';$decl+=@([ordered]@{name=$m.Groups['n'].Value;variable=$m.Groups['v'].Value;offset=$item.Extent.StartOffset})}
 }
 Must ($decl.Count -eq $manifestNames.Count -and $dot.Count -eq $decl.Count -and @($decl.variable|Sort-Object -CaseSensitive -Unique).Count -eq $decl.Count -and ((@($decl.name|Sort-Object -CaseSensitive)) -join '|') -ceq ($manifestNames -join '|')) 'actual complete direct helper assignments and dot-source roster'
 $rows=@()
 foreach($d in $decl){
  $v=[regex]::Escape('$'+$d.variable);$p=[regex]::Escape($d.name)
  $ipattern='^\$(?<i>[A-Za-z][A-Za-z0-9]*)\s*=\s*Get-Item -LiteralPath '+$v+' -Force$'
  $info=@(foreach($a in $assign){$m=[regex]::Match($a.Extent.Text,$ipattern);if($m.Success){Must ([object]::ReferenceEquals($a.Parent,$ast.EndBlock)) 'actual helper info must be top-level';[ordered]@{name=$m.Groups['i'].Value;offset=$a.Extent.StartOffset}}})
  Must ($info.Count -eq 1) 'actual unique literal-path helper info binding'
  $iv=[regex]::Escape('$'+$info[0].name)
  $gp='^Assert-OwnedSafety \(-not '+$iv+'\.PSIsContainer -and \('+$iv+'\.Attributes -band \[IO\.FileAttributes\]::ReparsePoint\) -eq 0 -and '+$iv+'\.Length -eq (?<bytes>[0-9]+) -and '+$iv+'\.Length -le 256KB -and \(Get-FileHash -LiteralPath '+$v+' -Algorithm SHA256\)\.Hash\.ToLowerInvariant\(\) -ceq ''(?<sha>[0-9a-f]{64})''\) ''actual exact [^'']+ helper(?: input)? mismatch''$'
  $guards=@(foreach($c in $commands){if($c.GetCommandName() -ceq 'Assert-OwnedSafety'){$g=[regex]::Match(([regex]::Replace($c.Extent.Text,'\s+',' ')).Trim(),$gp);if($g.Success){Must ([object]::ReferenceEquals($c.Parent.Parent,$ast.EndBlock)) 'actual helper guard must execute top-level';[ordered]@{bytes=[long]$g.Groups['bytes'].Value;sha=$g.Groups['sha'].Value;offset=$c.Extent.StartOffset}}}})
  $dots=@($dot|Where-Object {$_.Extent.Text -cmatch ('^\.\s+'+$v+'$')})
  Must ($guards.Count -eq 1 -and $dots.Count -eq 1 -and $d.offset -lt $info[0].offset -and $info[0].offset -lt $guards[0].offset -and $guards[0].offset -lt $dots[0].Extent.StartOffset) 'actual unique exact mandatory helper admission before dot-source'
  Must ([object]::ReferenceEquals($dots[0].Parent.Parent,$ast.EndBlock)) 'actual dot-source must execute top-level'
  $g=$guards[0];$file=Get-Item -LiteralPath (Strict-Child (Join-Path $dir $d.name) $dir) -Force
  Must (-not $file.PSIsContainer -and ($file.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $file.Length -gt 0 -and $file.Length -le 256KB) 'actual bounded regular direct helper file'
  $actual=FileHash $file.FullName;$pin=$pins.files.PSObject.Properties[$d.name].Value
  Must ($g.bytes -eq $file.Length -and $g.sha -ceq $actual -and $pin.bytes -eq $file.Length -and $pin.sha256 -ceq $actual) ('Actual inline helper bytes/hash, manifest and file mismatch: '+$d.name)
  $rows+=@([ordered]@{name=$d.name;bytes=$file.Length;sha256=$actual})
 }
 # No ninth dot-source guard, alternate path or stale file may be hidden.
 Must ($rows.Count -eq $manifestNames.Count) 'actual complete direct helper equality proof'
 return ,@($rows)
}

function Test-ActualPowerShellParser{
 $utf8=[Text.UTF8Encoding]::new($false,$true)
 $result=[ordered]@{schema='pr273-powershell-parse-v1';version=$PSVersionTable.PSVersion.ToString();files=@();priorTraffic=$null;oldLiteral=$null;newLiteral=$null;valueMatched=$false;valueSha256=$null;controlError=$null}
 $paths=@((Join-Path $root 'windows/tests/Test-SetupBoundary.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch273Preflight.ps1'),
          (Join-Path $root 'windows/build.ps1'),(Join-Path $root 'windows/tests/Test-DesktopInteraction.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch273QA.ps1'),
          (Join-Path $PSScriptRoot 'Test-TrafficUiCase.ps1'),(Join-Path $PSScriptRoot 'Test-TypedRefreshUiCase.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch278Core.ps1'),(Join-Path $PSScriptRoot 'Test-ReviewedProfileUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-NodeQualityUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-ProxyRecoveryUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-DomainRecoveryUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-StartupNetworkUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-KnotLifecycleUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-ShareUiRedDiagnostic.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-ImportPasteFocus.Helpers.ps1'),(Join-Path $PSScriptRoot 'Test-CameraPrivacyUiCase.Helpers.ps1'),(Join-Path $PSScriptRoot 'Read-DiagnosticRankFresh.Helpers.ps1'),(Join-Path $PSScriptRoot 'Prepare-ReusedOrdinaryForContinuation.ps1'),(Join-Path $PSScriptRoot 'Invoke-NativeBatch278WithIpv6Seed.ps1'))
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
 Must ($null -eq $result.controlError -and $result.files.Count -eq $paths.Count -and $paths.Count -eq 20 -and @($result.files|Where-Object {$_.errorCount -ne 0}).Count -eq 0 -and
   $null -ne $result.priorTraffic -and $result.priorTraffic.errorCount -gt 0 -and $null -ne $result.oldLiteral -and $result.oldLiteral.errorCount -gt 0 -and
   $null -ne $result.newLiteral -and $result.newLiteral.errorCount -eq 0 -and $result.valueMatched -eq $true -and
   $result.valueSha256 -ceq '04644fb060548bd6404073976c19a1e37316c5d5f7e6e42b34a7d64ab6e713dd') 'Actual PowerShell syntax or exact red/green literal gate failed; parser receipt preserved'
 Write-Host ("Actual PowerShell "+$result.version+": all eighteen exact ParseFile inputs green; exact historical full driver and broken literal red; corrected literal exact Unicode green")
}


function Test-AuthoritativeParentGitBinding {
 $parent=Strict-Child (Join-Path $PSScriptRoot 'Invoke-NativeBatch273QA.ps1') $PSScriptRoot
 $manifest=Strict-Child (Join-Path $PSScriptRoot 'source-pins.json') $PSScriptRoot
 foreach($p in @($parent,$manifest)){
  $i=Get-Item -LiteralPath $p -Force
  Must (-not $i.PSIsContainer -and ($i.Attributes -band [IO.FileAttributes]::ReparsePoint) -eq 0 -and $i.Length -gt 0 -and $i.Length -le 256KB) 'Unsafe authoritative source admission input'
  $g=Git-Value @('hash-object',$p)
  Must ($g -ceq (Git-Value @('rev-parse',('HEAD:windows/tests/NativeBatch273QA/'+$i.Name)))) 'Authoritative admission source not exact tracked blob'
 }
 $bytes=[IO.File]::ReadAllBytes($manifest);$info=Get-Item -LiteralPath $manifest -Force
 $manifestDigest=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
 Must ($bytes.Length -eq $info.Length -and $manifestDigest -ceq (FileHash $manifest)) 'Authoritative manifest read changed'
 $pins=[Text.UTF8Encoding]::new($false,$true).GetString($bytes)|ConvertFrom-Json -ErrorAction Stop
 Must ($pins.pushRepo -ceq $pushEvent.repository -and $pins.pushRef -ceq $pushEvent.ref -and $pins.base -ceq $pushEvent.before -and
  ($pins.runAttemptRequired -is [int] -or $pins.runAttemptRequired -is [long]) -and $pins.runAttemptRequired -eq 1 -and $pins.conditional1987Only -is [bool] -and -not $pins.conditional1987Only -and
  $null -ne $pins.actualCurrentOrdinaryCore1987 -and $pins.actualCurrentOrdinaryCore1987.head -ceq $pushEvent.before -and $pins.actualCurrentOrdinaryCore1987.executionCount -eq 1987 -and $pins.actualCurrentOrdinaryCore1987.actual1987UniqueAllPassed -is [bool] -and $pins.actualCurrentOrdinaryCore1987.actual1987UniqueAllPassed -and $pins.modernReady -is [bool] -and $pins.modernReady) 'Authoritative manifest/actual push mismatch'
 $tokens=$null;$errors=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile($parent,[ref]$tokens,[ref]$errors)
 Must (@($errors).Count -eq 0) 'Authoritative parent parser failed'
 $functions=@($ast.FindAll({param($n)$n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -ceq 'Require-ExactProductGitBinding'},$true))
 Must ($functions.Count -eq 1 -and [object]::ReferenceEquals($functions[0].Parent,$ast.EndBlock)) 'Exact top-level authoritative parent binding missing'
 $extent=$functions[0].Extent.Text
 Must ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($extent))).ToLowerInvariant() -ceq 'e5352e04171a037a7bb5df1c44de40f141616ef95072d2c72ef71520af5a8afc') 'Authoritative parent binding source changed'
 $expectedPin='Require-Hash (Join-Path $PSScriptRoot ''source-pins.json'') '''+$manifestDigest+''' '+$info.Length+' ''input-manifest'''
 $expectedLoad='$inputPins=Read-JSON (Join-Path $PSScriptRoot ''source-pins.json'')'
 $expectedCall='Require-ExactProductGitBinding $inputPins'
 $tries=@($ast.EndBlock.Statements|Where-Object {$_ -is [System.Management.Automation.Language.TryStatementAst] -and @($_.Body.Statements|Where-Object {$_.Extent.Text -ceq $expectedCall}).Count -gt 0})
 Must ($tries.Count -eq 1) 'Authoritative parent admission not in exact top-level try'
 $body=@($tries[0].Body.Statements|ForEach-Object {$_.Extent.Text})
 $pi=[array]::IndexOf($body,$expectedPin);$li=[array]::IndexOf($body,$expectedLoad);$ci=[array]::IndexOf($body,$expectedCall)
 Must ($pi -ge 0 -and $li -eq $pi+1 -and $ci -eq $li+1 -and @($body|Where-Object {$_ -ceq $expectedPin}).Count -eq 1 -and @($body|Where-Object {$_ -ceq $expectedCall}).Count -eq 1) 'Exact manifest hash/load/Git admission order changed'
 . ([scriptblock]::Create($extent))
 Require-ExactProductGitBinding $pins
 Write-Host 'ACTUAL_AUTHORITATIVE_PARENT_GIT_BINDING_PASS six exact Git checks / exact manifest and actual Git'
}

# Fail closed until explicitly rebound to actual authorized product commit.
$parents=@((Git-Value @('cat-file','-p','HEAD')) -split "`n"|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)})
Must ($parents.Count -eq 1 -and $parents[0] -ceq 'c66119674a05027ca93d8a3aaf1a6ad178fb78d3' -and (Git-Value @('rev-parse','HEAD:windows/src')) -ceq '63d4cd46ade80f326043e5659b676f2a7b8d3231' -and
 (Git-Value @('rev-parse',($parents[0]+'^{tree}'))) -ceq '45732bd998a8a268123e9420f65116e9046c5569' -and
 (Git-Value @('rev-parse','HEAD:.github/workflows/windows-preview.yml')) -ceq '697d6164563dfd2eb5272d670f404ee04bcd41e4' -and
 (Git-Value @('rev-parse','HEAD:windows/build.ps1')) -ceq '75867631b86bf00432bc645a4ef1130a763dd965') 'Exact authorized saturation product parent/tree/workflow/recovery build required'
Test-AuthoritativeParentGitBinding
Test-ActualPowerShellParser
$actualDirectHelperPins=Test-ActualDirectHelperPins $PSScriptRoot
Write-Host ('ACTUAL_INLINE_HELPER_PINS_MATCH count='+$actualDirectHelperPins.Count)
Test-VoidCleanupCallBinding
$checkoutBlob=Git-Value @('rev-parse','HEAD:LICENSE')
$license=Resolve-QAPinnedMihomoLicense (Join-Path $root 'LICENSE') $out $checkoutBlob {param($uri,$target) Invoke-OfficialMihomoLicenseFetch $uri $target} {param($seconds) Start-Sleep -Seconds $seconds}
$license|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $out 'license-preflight.json') -Encoding utf8
Write-Host ('PINNED_MIHOMO_LICENSE_EARLY_READY source='+$license.source+' sha256='+$license.sha256)
[ordered]@{schema='pr273-early-preflight-push-v1';pushEvent=$pushEvent;parent=$parents[0];head=Git-Value @('rev-parse','HEAD');tree='45732bd998a8a268123e9420f65116e9046c5569';
 startedUtc=$started.ToString('o');completedUtc=[DateTime]::UtcNow.ToString('o');elapsedMs=$timer.ElapsedMilliseconds;
 powershell=$PSVersionTable.PSVersion.ToString();parserSha256=FileHash (Join-Path $out 'powershell-parse-proof.json');
 managedSha256=FileHash (Join-Path $out 'managed-void-cleanup-control.json');licenseReceiptSha256=FileHash (Join-Path $out 'license-preflight.json');licenseSha256=FileHash (Join-Path $out 'LICENSE-Mihomo.txt');result='PASS'}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $out 'early-preflight.json') -Encoding utf8
Write-Host ('EARLY_NATIVE_QA_PARSER_AND_MANAGED_PASS elapsedMs='+$timer.ElapsedMilliseconds)
