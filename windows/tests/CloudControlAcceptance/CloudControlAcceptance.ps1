[CmdletBinding()]
param([ValidateSet('Orchestrate','Mutate','Restore')][string]$Mode='Orchestrate',[string]$PlanPath,[string]$ExpectedPlanSha)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$script:ExpectedRepo='sundaysebasidian-byte/weave-client'
$script:ExpectedRef='refs/heads/windows/qa-cloud-control-recovery-1229-5eb194c-v2-atomic-dns'
$script:ExpectedParent='5eb194cf0fa2b77d79eca996fee937b9d8226d2b'
function Must([bool]$ok,[string]$message){if(!$ok){throw $message}}
function HashFile([string]$path){(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()}
function Utc {[DateTimeOffset]::UtcNow.ToString('o')}
function SafePath([string]$path){
 Must ([IO.Path]::IsPathFullyQualified($path)) 'absolute owned path required';$f=[IO.Path]::GetFullPath($path)
 for($p=$f;$p;){if(Test-Path -LiteralPath $p){Must (((Get-Item -LiteralPath $p -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)-eq 0) 'owned path reparse'};$n=[IO.Path]::GetDirectoryName($p);if(!$n-or $n-eq $p){break};$p=$n}
 return $f
}
function Child($path,$root){$p=SafePath $path;$r=[IO.Path]::TrimEndingDirectorySeparator((SafePath $root));Must ($p.StartsWith($r+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'path outside owned root';return $p}
function Write-NewJson($path,$value){
 $b=[Text.UTF8Encoding]::new($false,$true).GetBytes(($value|ConvertTo-Json -Depth 10 -Compress));Must ($b.Length-gt 0-and $b.Length-le 256KB) 'bounded JSON required'
 # Publish only a complete flushed file. The guardian and controller may
 # race; CreateNew on the final name previously exposed length zero.
 $final=SafePath $path;Must (!(Test-Path -LiteralPath $final)) 'owned receipt already exists'
 $tmp=Child ($final+'.'+[Guid]::NewGuid().ToString('N')+'.pending') ([IO.Path]::GetDirectoryName($final))
 try{
  $s=[IO.File]::Open($tmp,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  try{$s.Write($b,0,$b.Length);$s.Flush($true)}finally{$s.Dispose()}
  [IO.File]::Move($tmp,$final,$false)
 }finally{if(Test-Path -LiteralPath $tmp){[IO.File]::Delete($tmp)}}
}
function Read-Json($path){
 $p=SafePath $path;$i=Get-Item -LiteralPath $p -Force;Must (!$i.PSIsContainer-and $i.Length-gt 0-and $i.Length-le 256KB) 'owned JSON bound'
 $b=[IO.File]::ReadAllBytes($p);Must ($b.Length-eq $i.Length) 'owned receipt changed';return [Text.UTF8Encoding]::new($false,$true).GetString($b)|ConvertFrom-Json -DateKind String -ErrorAction Stop
}
function Test-PublicIPv4([string]$text){
 $ip=$null;if(![Net.IPAddress]::TryParse($text,[ref]$ip)-or $ip.AddressFamily-ne [Net.Sockets.AddressFamily]::InterNetwork){return $false};$b=$ip.GetAddressBytes()
 if($b[0]-in 0,10,127-or $b[0]-ge 224-or ($b[0]-eq 100-and $b[1]-ge 64-and $b[1]-le 127)-or ($b[0]-eq 169-and $b[1]-eq 254)-or ($b[0]-eq 172-and $b[1]-ge 16-and $b[1]-le 31)-or ($b[0]-eq 192-and $b[1]-eq 168)-or ($b[0]-eq 192-and $b[1]-eq 0-and $b[2]-in 0,2)-or ($b[0]-eq 198-and $b[1]-in 18,19)-or ($b[0]-eq 198-and $b[1]-eq 51-and $b[2]-eq 100)-or ($b[0]-eq 203-and $b[1]-eq 0-and $b[2]-eq 113)){return $false}
 return $ip.ToString()-ceq $text
}
function Curl-Proof([int]$exit,[string]$output,[string]$expected,[string]$family){
 $m=[regex]::Match($output.Trim(),'^(\d{3})\|([^|]*)\|(\d+)\|([0-9]+(?:\.[0-9]+)?)$');Must $m.Success 'unexpected curl footer'
 $http=[int]$m.Groups[1].Value;$remote=$m.Groups[2].Value;$tls=[int]$m.Groups[3].Value;$seconds=[double]::Parse($m.Groups[4].Value,[Globalization.CultureInfo]::InvariantCulture);Must ($seconds-ge 0-and $seconds-le 9) 'bounded curl elapsed'
 $ip=$null;$af=$null;$exact=$false
 if($remote){Must ([Net.IPAddress]::TryParse($remote,[ref]$ip)) 'invalid remote';$af=if($ip.AddressFamily-eq [Net.Sockets.AddressFamily]::InterNetwork){'IPv4'}else{'IPv6'};$exact=$ip.Equals([Net.IPAddress]::Parse($expected))-and $af-ceq $family}
 return [ordered]@{exit=$exit;http=$http;tls=$tls;elapsedMs=[int]($seconds*1000);remoteFamily=$af;requestedRemote=$expected;observedRemote=$remote;exactRemote=$exact;success=($exit-eq 0-and $http-eq 200-and $tls-eq 0-and $exact);connectionDenied=($exit-in 7,28-and $http-eq 0-and !$remote)}
}
function Test-RuleShape($v,$p){
 return ($v.name-ceq $p.ruleName-and $v.description-ceq ('Weave isolated cloud control '+$p.nonce)-and $v.direction-ceq 'Outbound'-and $v.action-ceq 'Block'-and $v.enabled-ceq 'True'-and $v.profile-ceq 'Any'-and $v.program-ieq $p.program-and $v.protocol-in 'TCP','6'-and @($v.remoteAddress).Count-eq 1-and $v.remoteAddress[0]-cin @($p.ip,($p.ip+'/32'))-and @($v.localAddress).Count-eq 1-and $v.localAddress[0]-ceq 'Any'-and @($v.remotePort).Count-eq 1-and [string]$v.remotePort[0]-ceq '443'-and @($v.localPort).Count-eq 1-and [string]$v.localPort[0]-ceq 'Any')
}
function Get-OwnedRule($p){
 $rs=@(Get-NetFirewallRule -PolicyStore PersistentStore -ErrorAction Stop|Where-Object {$_.Name -ceq $p.ruleName});if(!$rs.Count){return $null};Must ($rs.Count-eq 1) 'ambiguous firewall rule'
 $r=$rs[0];$a=@($r|Get-NetFirewallApplicationFilter);$n=@($r|Get-NetFirewallAddressFilter);$t=@($r|Get-NetFirewallPortFilter);Must ($a.Count-eq 1-and $n.Count-eq 1-and $t.Count-eq 1) 'ambiguous rule filters'
 $v=[pscustomobject]@{name=[string]$r.Name;description=[string]$r.Description;direction=[string]$r.Direction;action=[string]$r.Action;enabled=[string]$r.Enabled;profile=[string]$r.Profile;program=[string]$a[0].Program;protocol=[string]$t[0].Protocol;remoteAddress=@($n[0].RemoteAddress);localAddress=@($n[0].LocalAddress);remotePort=@($t[0].RemotePort);localPort=@($t[0].LocalPort)}
 Must (Test-RuleShape $v $p) 'foreign/altered firewall rule; no use or removal';return $v
}
function Remove-OwnedRule($p){if($null-eq (Get-OwnedRule $p)){return $false};Remove-NetFirewallRule -PolicyStore PersistentStore -Name $p.ruleName -ErrorAction Stop;Must ($null-eq (Get-OwnedRule $p)) 'owned rule removal not observed';return $true}
function Test-PlanIdentity($p,$ref,$parent,$repo){
 if(!($p.attempt-is [int]-or $p.attempt-is [long])-or !($p.port-is [int]-or $p.port-is [long])-or !($p.guardSeconds-is [int]-or $p.guardSeconds-is [long])){return $false}
 return ($p.schema-ceq 'weave-cloud-control-plan-v1'-and $p.repo-ceq $repo-and $p.ref-ceq $ref-and $p.parent-ceq $parent-and $p.head-cmatch '^[0-9a-f]{40}$'-and $p.run-cmatch '^[1-9][0-9]{6,15}$'-and $p.nonce-cmatch '^[0-9a-f]{32}$'-and $p.attempt-eq 1-and $p.sourceSha-cmatch '^[0-9a-f]{64}$'-and $p.programSha-cmatch '^[0-9a-f]{64}$'-and (Test-PublicIPv4 $p.ip)-and $p.ruleName-ceq ('WeaveCloudControl-'+$p.run+'-'+$p.nonce)-and $p.taskName-ceq ('WeaveCloudGuardian-'+$p.run+'-'+$p.nonce)-and $p.host-ceq 'api.github.com'-and $p.port-eq 443-and $p.guardSeconds-eq 30)
}
function Assert-Runner {
 Must ($IsWindows-and $env:GITHUB_ACTIONS-ceq 'true'-and $env:RUNNER_OS-ceq 'Windows'-and $env:RUNNER_ARCH-ceq 'X64'-and $env:GITHUB_EVENT_NAME-ceq 'push'-and $env:GITHUB_RUN_ATTEMPT-ceq '1'-and $env:GITHUB_REPOSITORY-ceq $script:ExpectedRepo-and $env:GITHUB_REF-ceq $script:ExpectedRef-and $env:GITHUB_WORKFLOW-ceq 'Windows preview') 'exact disposable hosted Windows required'
 $root=SafePath $env:GITHUB_WORKSPACE;$temp=SafePath $env:RUNNER_TEMP;$ev=Child $env:GITHUB_EVENT_PATH $temp;$j=Read-Json $ev;$head=(& git -C $root rev-parse HEAD).Trim()
 Must ($head-ceq $env:GITHUB_SHA-and $j.ref-ceq $script:ExpectedRef-and $j.repository.full_name-ceq $script:ExpectedRepo-and $j.before-ceq $script:ExpectedParent-and $j.after-ceq $head-and $j.created-is [bool]-and !$j.created-and $j.deleted-is [bool]-and !$j.deleted-and $j.forced-is [bool]-and !$j.forced) 'first nonforce scoped push required'
 $parents=@((& git -C $root cat-file -p HEAD)|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)});Must ($LASTEXITCODE-eq 0-and $parents.Count-eq 1-and $parents[0]-ceq $script:ExpectedParent) 'sole product parent required'
 $id=[Security.Principal.WindowsIdentity]::GetCurrent();Must ([Security.Principal.WindowsPrincipal]::new($id).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'existing hosted admin required (no elevation)'
 return [ordered]@{root=$root;temp=$temp;head=$head;sid=$id.User.Value;user=$id.Name}
}
function Read-Plan($path,$sha){
 Must ($IsWindows-and $sha-cmatch '^[0-9a-f]{64}$') 'exact child plan required';$path=SafePath $path;$i=Get-Item -LiteralPath $path -Force;Must (!$i.PSIsContainer-and $i.Length-gt 0-and $i.Length-le 256KB) 'bounded owned plan file';$raw=[IO.File]::ReadAllBytes($path);Must ($raw.Length-eq $i.Length) 'bounded owned plan bytes';$rawSha=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($raw)).ToLowerInvariant();$p=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String -ErrorAction Stop
 Must ($rawSha-ceq $sha-and (Test-PlanIdentity $p $script:ExpectedRef $script:ExpectedParent $script:ExpectedRepo)) 'immutable child plan mismatch'
 $root=SafePath $p.root;Must ((SafePath $path)-ieq (Join-Path $root 'plan.json')-and (SafePath $PSCommandPath)-ieq (Join-Path $root 'cloud-control.ps1')-and (HashFile $PSCommandPath)-ceq $p.sourceSha-and (SafePath $p.program)-ieq (Join-Path $root 'control-probe.exe')-and (HashFile $p.program)-ceq $p.programSha) 'exact copied child source/program required'
 Must ((Child $root $p.runnerTemp)-ieq $root-and [IO.Path]::GetFileName($root)-ceq ('weave-cloud-control-'+$p.nonce)-and [IO.Path]::GetFileName($p.runnerTemp)-ceq '_temp') 'exact disposable runner temp required'
 Must ((SafePath $p.systemCurl)-ieq (SafePath (Join-Path $env:WINDIR 'System32/curl.exe'))-and (HashFile $p.systemCurl)-ceq $p.programSha-and (SafePath $p.pwsh)-ieq (SafePath (Join-Path $PSHOME 'pwsh.exe'))) 'fixed same-system curl and PowerShell required'
 $id=[Security.Principal.WindowsIdentity]::GetCurrent();Must ($id.User.Value-ceq $p.sid-and $env:COMPUTERNAME-ceq $p.machine-and [Security.Principal.WindowsPrincipal]::new($id).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'same existing guardian identity required'
 $workspace=SafePath $p.workspace;Must ((SafePath (Join-Path $workspace '..'))-ieq (SafePath (Join-Path $p.runnerTemp '../weave-client'))-and [IO.Path]::GetFileName($workspace)-ceq 'weave-client') 'same exact hosted project workspace required'
 $head=(& git -C $workspace rev-parse HEAD).Trim();Must ($LASTEXITCODE-eq 0-and $head-ceq $p.head) 'actual copied guardian checkout drift'
 $parents=@((& git -C $workspace cat-file -p HEAD)|Where-Object {$_ -match '^parent '}|ForEach-Object {$_.Substring(7)});Must ($LASTEXITCODE-eq 0-and $parents.Count-eq 1-and $parents[0]-ceq $p.parent) 'guardian exact sole parent required'
 $rel='windows/tests/CloudControlAcceptance/CloudControlAcceptance.ps1';$tracked=SafePath (Join-Path $workspace $rel)
 $blob=(& git -C $workspace rev-parse ('HEAD:'+$rel)).Trim();Must ($LASTEXITCODE-eq 0-and $blob-cmatch '^[0-9a-f]{40}$') 'guardian tracked source missing'
 $actual=(& git -C $workspace hash-object $tracked).Trim();Must ($LASTEXITCODE-eq 0-and $actual-ceq $blob-and (HashFile $tracked)-ceq $p.sourceSha) 'guardian source is not exact tracked hosted source'
 $created=[DateTimeOffset]::Parse($p.createdUtc);$expires=[DateTimeOffset]::Parse($p.absoluteExpiryUtc);$now=[DateTimeOffset]::UtcNow
 Must ($created-le $now-and $expires-gt $now-and ($expires-$created).TotalSeconds-eq 180) 'expired or unbounded child plan';return $p
}
function Invoke-CurlProof($exe,$address,$family,[ValidateSet('control','doh')]$target,$bodyPath){
 $hostName=if($target-ceq 'control'){'api.github.com'}else{'cloudflare-dns.com'};$url=if($target-ceq 'control'){'https://api.github.com/'}else{'https://cloudflare-dns.com/dns-query?name=example.com&type=A'}
 $af=if($family-ceq 'IPv4'){'-4'}else{'-6'};$literal=if($family-ceq 'IPv4'){$address}else{'['+$address+']'}
 $sink=if($target-ceq 'control'){'NUL'}else{$bodyPath}
 $argv=@('-q',$af,'--noproxy','*','--proto','=https','--tlsv1.2','--connect-timeout','3','--max-time','7','--max-filesize','65536','--silent','--output',$sink,'--write-out','%{http_code}|%{remote_ip}|%{ssl_verify_result}|%{time_total}','--user-agent','Weave-owned-cloud-validation/1','--resolve',($hostName+':443:'+$literal))
 if($target-ceq 'doh'){$argv+=@('--header','accept: application/dns-json')};$argv+=$url
 $raw=(& $exe @argv 2>$null)-join [char]10;$code=$LASTEXITCODE;return Curl-Proof $code $raw $address $family
}
function Test-RecoveryReceipt($r){
 foreach($v in @($r.baseline.success,$r.blocked.connectionDenied,$r.independentControl.success,$r.after.success,$r.guardian.sameUser,$r.guardian.removed,$r.guardian.mutatorExited,$r.guardian.ruleAbsent,$r.guardian.retirementLeaseVerified,$r.activeRuleAfterExit,$r.ruleShapeExact,$r.taskAbsent,$r.emergencyCleanupUsed,$r.actualMutatorExited,$r.independentGuestControlClaim,$r.githubRunnerControlInterrupted,$r.productVpnClaim)){if($v-isnot [bool]){return $false}}
 return ($r.actualMutatorExited-and $r.guardian.elapsedMs-ge 30000-and $r.guardian.elapsedMs-le 45000-and $null-eq $r.guardian.failure-and $r.guardian.pid-ne $r.mutatorPid-and !$r.independentGuestControlClaim-and !$r.githubRunnerControlInterrupted-and !$r.productVpnClaim-and $r.scope-ceq 'owned-guest-management-surrogate'-and $r.baseline.success-eq $true-and $r.blocked.connectionDenied-eq $true-and $r.independentControl.success-eq $true-and $r.after.success-eq $true-and $r.guardian.sameUser-eq $true-and $r.guardian.removed-eq $true-and $r.guardian.mutatorExited-eq $true-and $r.guardian.ruleAbsent-eq $true-and $r.guardian.retirementLeaseVerified-eq $true-and $r.activeRuleAfterExit-eq $true-and $r.ruleShapeExact-eq $true-and $r.taskAbsent-eq $true-and $r.emergencyCleanupUsed-eq $false-and [DateTimeOffset]::Parse($r.armedUtc)-lt [DateTimeOffset]::Parse($r.appliedUtc)-and [DateTimeOffset]::Parse($r.appliedUtc)-le [DateTimeOffset]::Parse($r.deniedUtc)-and [DateTimeOffset]::Parse($r.deniedUtc)-le [DateTimeOffset]::Parse($r.mutatorExitObservedUtc)-and [DateTimeOffset]::Parse($r.mutatorExitObservedUtc)-lt [DateTimeOffset]::Parse($r.guardian.retiredUtc)-and [DateTimeOffset]::Parse($r.guardian.retiredUtc)-le [DateTimeOffset]::Parse($r.guardian.restoredUtc)-and [DateTimeOffset]::Parse($r.guardian.restoredUtc)-lt [DateTimeOffset]::Parse($r.recoveredUtc))
}
function Task-Args($p,$sha,[ValidateSet('Mutate','Restore')]$mode){
 return ('-NoProfile -NonInteractive -File "'+(Join-Path $p.root 'cloud-control.ps1')+'" -Mode '+$mode+' -PlanPath "'+(Join-Path $p.root 'plan.json')+'" -ExpectedPlanSha '+$sha)
}
function Get-OwnedTask($p,$sha){
 $t=@(Get-ScheduledTask -ErrorAction Stop|Where-Object {$_.TaskName-ceq $p.taskName-and $_.TaskPath-ceq '\'})
 if(!$t.Count){return $null};Must ($t.Count-eq 1-and @($t[0].Actions).Count-eq 1-and @($t[0].Triggers|Where-Object {$null-ne $_}).Count-eq 0) 'ambiguous owned guardian task'
 $a=$t[0].Actions[0]
 $principalSid=try{[Security.Principal.SecurityIdentifier]::new([string]$t[0].Principal.UserId).Value}catch{([Security.Principal.NTAccount]::new([string]$t[0].Principal.UserId)).Translate([Security.Principal.SecurityIdentifier]).Value}
 Must ($principalSid-ceq $p.sid-and $a.Execute-ieq $p.pwsh-and $a.Arguments-ceq (Task-Args $p $sha Restore)-and $a.WorkingDirectory-ieq $p.root-and [string]$t[0].Principal.LogonType-ceq 'Interactive'-and [string]$t[0].Principal.RunLevel-ceq 'Highest') 'guardian task changed; do not touch'
 return $t[0]
}
function Remove-OwnedTask($p,$sha){if($null-eq (Get-OwnedTask $p $sha)){return};Unregister-ScheduledTask -TaskName $p.taskName -TaskPath '\' -Confirm:$false -ErrorAction Stop}
function Wait-File($path,[int]$ms){
 $clock=[Diagnostics.Stopwatch]::StartNew();while($clock.ElapsedMilliseconds-lt $ms){if(Test-Path -LiteralPath $path -PathType Leaf){try{return Read-Json $path}catch [IO.IOException] {}};Start-Sleep -Milliseconds 100}
 throw 'timed out waiting for owned local journal'
}
function Get-MutatorGone($p){
 $path=Join-Path $p.root 'mutator-start.json';if(!(Test-Path -LiteralPath $path)){return $false}
 $x=Read-Json $path;Must ($x.nonce-ceq $p.nonce-and ($x.pid-is [long]-or $x.pid-is [int])-and $x.pid-gt 0) 'invalid mutator identity'
 $native=@(Get-CimInstance Win32_Process -Filter ('ProcessId='+[int]$x.pid) -ErrorAction Stop)
 if(!$native.Count){return $true};Must ($native.Count-eq 1) 'ambiguous mutator identity'
 $process=Get-Process -Id $x.pid -ErrorAction Stop
 # A reused PID cannot be adopted or terminated. Only original birth is live.
 return $process.StartTime.ToUniversalTime().ToString('o')-cne $x.birthUtc
}
# A fixed owned lock protects publication of the sole application-specific
# firewall rule. The guardian retires under the same lease before removal.
# No new rule may be created after retirement, including a delayed mutator.
function Open-MutationLease($p,[int]$ms){
 Must ($ms-ge 1-and $ms-le 12000) 'bounded mutation lease wait'
 $path=Child (Join-Path $p.root 'mutation.lock') $p.root
 $i=Get-Item -LiteralPath $path -Force;Must (!$i.PSIsContainer-and $i.Length-eq 0) 'exact empty owned lease file'
 $clock=[Diagnostics.Stopwatch]::StartNew()
 while($clock.ElapsedMilliseconds-lt $ms){
  try{return [IO.File]::Open($path,[IO.FileMode]::Open,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)}
  catch [IO.IOException] {Start-Sleep -Milliseconds 50}
 }
 throw 'owned mutation lease unavailable'
}
function Test-MutationAdmission($p,$a,$guardian,[DateTimeOffset]$now){
 return (!(Test-Path -LiteralPath (Join-Path $p.root 'guardian-retired.json'))-and $now.AddSeconds(17)-lt [DateTimeOffset]::Parse($a.deadlineUtc)-and !$guardian.HasExited)
}
function Retire-Mutation($p,$sha){
 $lease=Open-MutationLease $p 12000
 try{
  $x=Child (Join-Path $p.root 'guardian-retired.json') $p.root
  if(Test-Path -LiteralPath $x){
   $old=Read-Json $x;Must ($old.nonce-ceq $p.nonce-and $old.planSha-ceq $sha-and $old.pid-eq $PID) 'foreign retirement marker'
  }else{Write-NewJson $x ([ordered]@{nonce=$p.nonce;planSha=$sha;pid=$PID;retiredUtc=Utc})}
  return (Remove-OwnedRule $p)
 }finally{$lease.Dispose()}
}
function Invoke-Restore($p,$sha){
 $task=Get-OwnedTask $p $sha;Must ($null-ne $task) 'actual owned independent scheduled task required'
 Must ($null-eq (Get-OwnedRule $p)) 'owned rule existed before guardian arm'
 $clock=[Diagnostics.Stopwatch]::StartNew();$armedUtc=Utc;$deadline=[DateTimeOffset]::UtcNow.AddSeconds($p.guardSeconds).ToString('o')
 $me=Get-Process -Id $PID
 Write-NewJson (Join-Path $p.root 'armed.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;pid=$PID;birthUtc=$me.StartTime.ToUniversalTime().ToString('o');armedUtc=$armedUtc;deadlineUtc=$deadline;sameUser=$true})
 $removed=$false;$gone=$false;$failure=$null
 try {
  while($clock.ElapsedMilliseconds-lt $p.guardSeconds*1000){Start-Sleep -Milliseconds 100}
  # Independent guardian, never needs GitHub/network to remove its single rule.
  $removed=Retire-Mutation $p $sha
  $until=[Diagnostics.Stopwatch]::StartNew()
  while($until.ElapsedMilliseconds-lt 10000){$gone=Get-MutatorGone $p;if($gone){break};Start-Sleep -Milliseconds 100}
  if($null-ne (Get-OwnedRule $p)){$removed=(Retire-Mutation $p $sha)-or $removed}
  Must $gone 'mutator still live/unknown at cleanup'
 }catch{$failure=$_.Exception.Message}
 finally{
  $retired=$false;$retiredUtc=$null
  try{
   if(!(Test-Path -LiteralPath (Join-Path $p.root 'guardian-retired.json'))-or $null-ne (Get-OwnedRule $p)){$removed=(Retire-Mutation $p $sha)-or $removed}
   $marker=Read-Json (Join-Path $p.root 'guardian-retired.json')
   $retired=$marker.nonce-ceq $p.nonce-and $marker.planSha-ceq $sha-and $marker.pid-eq $PID
   if($retired){$retiredUtc=$marker.retiredUtc}
   $absent=$retired-and $null-eq (Get-OwnedRule $p)
  }catch{$absent=$false;if(!$failure){$failure='exact guardian cleanup unconfirmed'}}
  Write-NewJson (Join-Path $p.root 'rollback.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;pid=$PID;sameUser=$true;removed=$removed;mutatorExited=$gone;ruleAbsent=$absent;retirementLeaseVerified=$retired;retiredUtc=$retiredUtc;restoredUtc=Utc;elapsedMs=$clock.ElapsedMilliseconds;failure=$failure})
  # Only after retirement is durably owned and no late creation possible.
  if($retired-and $absent){try{Remove-OwnedTask $p $sha}catch{}}
 }
 if($failure-or !$absent-or !$gone-or !$removed){throw 'guardian cleanup proof HOLD'}
}
function Invoke-Mutate($p,$sha){
 $a=Read-Json (Join-Path $p.root 'armed.json');Must ($a.nonce-ceq $p.nonce-and $a.planSha-ceq $sha-and $a.sameUser-eq $true-and $a.pid-ne $PID-and [DateTimeOffset]::UtcNow.AddSeconds(17)-lt [DateTimeOffset]::Parse($a.deadlineUtc)) 'fresh independent guardian required'
 $gp=Get-Process -Id $a.pid -ErrorAction Stop;Must ($gp.Path-ieq $p.pwsh-and $gp.StartTime.ToUniversalTime().ToString('o')-ceq $a.birthUtc-and $null-ne (Get-OwnedTask $p $sha)) 'guardian birth/owner no longer running'
 $me=Get-Process -Id $PID;Write-NewJson (Join-Path $p.root 'mutator-start.json') ([ordered]@{nonce=$p.nonce;pid=$PID;birthUtc=$me.StartTime.ToUniversalTime().ToString('o');startedUtc=Utc})
 $lease=Open-MutationLease $p 1000
 try{
  Must (Test-MutationAdmission $p $a $gp ([DateTimeOffset]::UtcNow)) 'guardian lease retired, expired or gone; no mutation'
  Must ($null-eq (Get-OwnedRule $p)) 'firewall name not fresh'
  # Exactly one test-copy program, one public resolver-proved IP and TCP443; no other firewall/default/DNS/runner control changes.
  New-NetFirewallRule -PolicyStore PersistentStore -Name $p.ruleName -DisplayName $p.ruleName -Description ('Weave isolated cloud control '+$p.nonce) -Direction Outbound -Action Block -Enabled True -Profile Any -Program $p.program -Protocol TCP -RemoteAddress $p.ip -RemotePort 443 -ErrorAction Stop|Out-Null
  if([DateTimeOffset]::UtcNow-ge [DateTimeOffset]::Parse($a.deadlineUtc)){[void](Remove-OwnedRule $p);throw 'late mutation forcibly retired'}
  Must ($null-ne (Get-OwnedRule $p)) 'owned rule shape not observed';$applied=Utc
 }finally{$lease.Dispose()}
 $blocked=Invoke-CurlProof $p.program $p.ip 'IPv4' control $null;$denied=Utc
 $unaffected=Invoke-CurlProof $p.systemCurl $p.ip 'IPv4' control $null
 Must ($null-ne (Get-OwnedRule $p)) 'owned rule not retained throughout control sample'
 Write-NewJson (Join-Path $p.root 'mutation.json') ([ordered]@{nonce=$p.nonce;pid=$PID;ruleShapeExact=$true;appliedUtc=$applied;deniedUtc=$denied;blocked=$blocked;independentControl=$unaffected})
 # Intentional normal child exit while owned rule ACTIVE; only guardian removes it.
 Must ($blocked.connectionDenied-and $unaffected.success) 'actual controlled block or independent public link not observed'
}
function Get-HostCapabilities {
 $os=Get-CimInstance Win32_OperatingSystem;$cpu=@(Get-CimInstance Win32_Processor);$cs=Get-CimInstance Win32_ComputerSystem
 $v4=$null;$v6=$null;try{$v4=@(Get-NetRoute -AddressFamily IPv4 -ErrorAction Stop|Where-Object {$_.DestinationPrefix-ceq '0.0.0.0/0'}).Count}catch{};try{$v6=@(Get-NetRoute -AddressFamily IPv6 -ErrorAction Stop|Where-Object {$_.DestinationPrefix-ceq '::/0'}).Count}catch{}
 $hv='unknown';try{$hv=[string](Get-WindowsOptionalFeature -Online -FeatureName Microsoft-Hyper-V-All -ErrorAction Stop).State}catch{}
 return [ordered]@{os=[string]$os.Caption;version=[string]$os.Version;build=[string]$os.BuildNumber;processArchitecture=[string][Runtime.InteropServices.RuntimeInformation]::ProcessArchitecture;osArchitecture=[string][Runtime.InteropServices.RuntimeInformation]::OSArchitecture;hypervisorPresent=[bool]$cs.HypervisorPresent;virtualizationFirmware=@($cpu|ForEach-Object {$_.VirtualizationFirmwareEnabled});vmMonitorExtensions=@($cpu|ForEach-Object {$_.VMMonitorModeExtensions});slat=@($cpu|ForEach-Object {$_.SecondLevelAddressTranslationExtensions});hyperVFeatureReadOnly=$hv;hyperVGetVMAvailable=[bool](Get-Command Get-VM -ErrorAction SilentlyContinue);defaultIpv4Count=$v4;defaultIpv6Count=$v6;nestedGuestNotAttempted=$true;physicalWindows11Claim=$false}
}
# DNS wire labels are case-insensitive; JSON resolvers can present the
# identical absolute DNS question either with or without the terminal dot.
# No broad suffix/prefix acceptance. Preserve bounded public-only raw fields.
function Test-NeutralDnsName($name){
 return ($name-is [string]-and ($name-ieq 'example.com'-or $name-ieq 'example.com.'))
}
function Read-NeutralDnsProof($j){
 $status=$null;$questionName=$null;$questionType=$null;$answers=@();$records=@();$questionCount=0
 $s=$j.PSObject.Properties['Status'];if($null-ne $s-and ($s.Value-is [int]-or $s.Value-is [long])){$status=$s.Value}
 $q=$j.PSObject.Properties['Question'];if($null-ne $q){$qs=@($q.Value);$questionCount=$qs.Count
  if($qs.Count-eq 1){
   $n=$qs[0].PSObject.Properties['name'];$ty=$qs[0].PSObject.Properties['type']
   if($null-ne $n){$questionName=if(Test-NeutralDnsName $n.Value){$n.Value}else{'<other>'}}
   if($null-ne $ty-and ($ty.Value-is [int]-or $ty.Value-is [long])){$questionType=$ty.Value}
  }
 }
 $answer=$j.PSObject.Properties['Answer']
 if($null-ne $answer){
  $as=@($answer.Value);Must ($as.Count-le 128) 'bounded neutral DNS response'
  foreach($v in $as){
   $n=$v.PSObject.Properties['name'];$ty=$v.PSObject.Properties['type'];$data=$v.PSObject.Properties['data']
   $nm=if($null-ne $n-and (Test-NeutralDnsName $n.Value)){$n.Value}else{'<other>'}
   $tp=if($null-ne $ty-and ($ty.Value-is [int]-or $ty.Value-is [long])){$ty.Value}else{$null}
   $ip=if($null-ne $data-and $tp-eq 1-and $data.Value-is [string]-and (Test-PublicIPv4 $data.Value)){$data.Value}else{$null}
   $records+=@([ordered]@{name=$nm;type=$tp;publicAddress=$ip})
   if((Test-NeutralDnsName $nm)-and $tp-eq 1-and $null-ne $ip){$answers+=@($ip)}
  }
 }
 return [ordered]@{dnsStatus=$status;questionName=$questionName;questionType=$questionType;questionCount=$questionCount;answerRecords=$records;publicAnswerCount=$answers.Count;publicAnswers=@($answers|Sort-Object -Unique);neutralDnsAnswer=($status-eq 0-and $questionCount-eq 1-and (Test-NeutralDnsName $questionName)-and $questionType-eq 1-and $answers.Count-gt 0)}
}
function Invoke-Doh($exe,$owned,$family,$ip){
 $body=Join-Path $owned ('neutral-doh-'+$family+'.json')
 $proof=$null;try{$proof=Invoke-CurlProof $exe $ip $family doh $body}catch{return [ordered]@{family=$family;https=$null;dnsResponse=$null;actualPublicPath=$false;probeGap='bounded direct family request unavailable';notProductVpnProof=$true}}
 $dns=$null
 if($proof.success-and (Test-Path -LiteralPath $body -PathType Leaf)){$dns=Read-NeutralDnsProof (Read-Json $body)}
 return [ordered]@{family=$family;https=$proof;dnsResponse=$dns;actualPublicPath=($proof.success-and $null-ne $dns-and $dns.neutralDnsAnswer);notProductVpnProof=$true}
}
function Invoke-Orchestrate{
 $hostProof=Assert-Runner
 $out=Child (Join-Path $hostProof.temp 'weave-cloud-control-public-evidence') $hostProof.temp;Must (!(Test-Path -LiteralPath $out)) 'fresh exact public receipt root';New-Item -ItemType Directory -Path $out|Out-Null
 $phase='read-only';$p=$null;$sha=$null;$child=$null;$emergency=$false;$receipt=$null
 try{
  $cap=Get-HostCapabilities;Write-NewJson (Join-Path $out 'host-capabilities.json') $cap
  $systemCurl=SafePath (Join-Path $env:WINDIR 'System32/curl.exe');$sig=Get-AuthenticodeSignature -LiteralPath $systemCurl
  Must ($sig.Status-eq 'Valid'-and $null-ne $sig.SignerCertificate-and $sig.SignerCertificate.Subject-match 'Microsoft') 'existing Microsoft system curl identity unavailable'
  $nonce=[Guid]::NewGuid().ToString('N');$owned=Child (Join-Path $hostProof.temp ('weave-cloud-control-'+$nonce)) $hostProof.temp;Must (!(Test-Path -LiteralPath $owned)) 'fresh owned root';New-Item -ItemType Directory -Path $owned|Out-Null
  $program=Join-Path $owned 'control-probe.exe';$source=Join-Path $owned 'cloud-control.ps1';Copy-Item -LiteralPath $systemCurl -Destination $program;Copy-Item -LiteralPath $PSCommandPath -Destination $source
  Must ((HashFile $program)-ceq (HashFile $systemCurl)-and (HashFile $source)-ceq (HashFile $PSCommandPath)-and $program-ine $systemCurl) 'exact dedicated probe/source copy'
  $dns=@(Resolve-DnsName 'api.github.com' -Type A -DnsOnly -NoHostsFile -QuickTimeout -ErrorAction Stop|Where-Object {$_.Type-eq 'A'-and (Test-PublicIPv4 $_.IPAddress)}|Select-Object -ExpandProperty IPAddress -Unique)
  Must ($dns.Count-gt 0) 'public neutral management DNS baseline absent'
  $ip=[string]($dns|Sort-Object|Select-Object -First 1)
  $v4=Invoke-Doh $systemCurl $owned IPv4 '1.1.1.1';$v6=Invoke-Doh $systemCurl $owned IPv6 '2606:4700:4700::1111'
  Write-NewJson (Join-Path $out 'public-direct-ip-and-dns.json') ([ordered]@{scope='public Internet HTTPS+neutral DoH, direct pre-VPN';ipv4=$v4;ipv6=$v6;localDnsPublicA=$dns.Count;localDnsAnswers=@($dns|Sort-Object);neutralControlTarget=$ip;independentGuestControlClaim=$false})
  $baseline=Invoke-CurlProof $program $ip IPv4 control $null;Must $baseline.success 'actual neutral management baseline unavailable; no mutation'
  $pwsh=SafePath (Join-Path $PSHOME 'pwsh.exe')
  $lock=[IO.File]::Open((Join-Path $owned 'mutation.lock'),[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);$lock.Dispose()
  $created=[DateTimeOffset]::UtcNow
  $p=[pscustomobject][ordered]@{schema='weave-cloud-control-plan-v1';repo=$script:ExpectedRepo;ref=$script:ExpectedRef;parent=$script:ExpectedParent;head=$hostProof.head;run=$env:GITHUB_RUN_ID;attempt=1;nonce=$nonce;ruleName='WeaveCloudControl-'+$env:GITHUB_RUN_ID+'-'+$nonce;taskName='WeaveCloudGuardian-'+$env:GITHUB_RUN_ID+'-'+$nonce;root=$owned;runnerTemp=$hostProof.temp;workspace=$hostProof.root;program=$program;programSha=HashFile $program;sourceSha=HashFile $source;systemCurl=$systemCurl;pwsh=$pwsh;sid=$hostProof.sid;machine=$env:COMPUTERNAME;ip=$ip;host='api.github.com';port=443;guardSeconds=30;createdUtc=$created.ToString('o');absoluteExpiryUtc=$created.AddMinutes(3).ToString('o')}
  Must (Test-PlanIdentity $p $script:ExpectedRef $script:ExpectedParent $script:ExpectedRepo) 'fixed plan identity';$plan=Join-Path $owned 'plan.json';Write-NewJson $plan $p;$sha=HashFile $plan
  Must ($null-eq (Get-OwnedRule $p)-and $null-eq (Get-OwnedTask $p $sha)) 'fresh exact task and firewall name required'
  $phase='guardian'
  $act=New-ScheduledTaskAction -Execute $pwsh -Argument (Task-Args $p $sha Restore) -WorkingDirectory $owned
  $principal=New-ScheduledTaskPrincipal -UserId $hostProof.user -LogonType Interactive -RunLevel Highest
  $settings=New-ScheduledTaskSettingsSet -ExecutionTimeLimit (New-TimeSpan -Minutes 2) -MultipleInstances IgnoreNew -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
  Register-ScheduledTask -TaskName $p.taskName -TaskPath '\' -Action $act -Principal $principal -Settings $settings -ErrorAction Stop|Out-Null
  Must ($null-ne (Get-OwnedTask $p $sha)) 'exact registered scheduler task missing';Start-ScheduledTask -TaskName $p.taskName -TaskPath '\'
  $phase='guardian-arm';$a=Wait-File (Join-Path $owned 'armed.json') 12000;Must ($a.nonce-ceq $nonce-and $a.planSha-ceq $sha-and $a.sameUser-eq $true-and $a.pid-ne $PID) 'guardian not actually independent/armed'
  Write-NewJson (Join-Path $out 'guardian-arm.json') ([ordered]@{nonce=$a.nonce;planSha=$a.planSha;pid=$a.pid;birthUtc=$a.birthUtc;armedUtc=$a.armedUtc;deadlineUtc=$a.deadlineUtc;sameUser=$a.sameUser})
  $phase='owned-mutator';$child=Start-Process -FilePath $pwsh -ArgumentList (Task-Args $p $sha Mutate) -WorkingDirectory $owned -PassThru -NoNewWindow
  Must ($child.WaitForExit(22000)) 'owned mutation child did not exit within cap';Must ($child.ExitCode-eq 0) 'owned mutation child RED';$mutatorExitObservedUtc=Utc
  $m=Read-Json (Join-Path $owned 'mutation.json');Must ($m.nonce-ceq $nonce-and $m.pid-eq $child.Id-and $m.ruleShapeExact-and $null-ne (Get-OwnedRule $p)) 'actual abandoned child leaves exact owned active rule required'
  $phase='guardian-rollback';$g=Wait-File (Join-Path $owned 'rollback.json') 45000;Must ($g.nonce-ceq $nonce-and $g.planSha-ceq $sha-and $g.pid-eq $a.pid-and $null-eq $g.failure-and $null-eq (Get-OwnedRule $p)) 'guardian rollback failed'
  $taskClock=[Diagnostics.Stopwatch]::StartNew();while($null-ne (Get-OwnedTask $p $sha)-and $taskClock.ElapsedMilliseconds-lt 5000){Start-Sleep -Milliseconds 100}
  $after=Invoke-CurlProof $program $ip IPv4 control $null;$recovered=Utc
  $receipt=[ordered]@{scope='owned-guest-management-surrogate';baseline=$baseline;blocked=$m.blocked;independentControl=$m.independentControl;after=$after;guardian=$g;ruleShapeExact=$m.ruleShapeExact;taskAbsent=($null-eq (Get-OwnedTask $p $sha));emergencyCleanupUsed=$false;armedUtc=$a.armedUtc;appliedUtc=$m.appliedUtc;deniedUtc=$m.deniedUtc;recoveredUtc=$recovered;actualMutatorExited=$true;mutatorPid=$child.Id;mutatorExitObservedUtc=$mutatorExitObservedUtc;activeRuleAfterExit=$true;guardDeadlineUtc=$a.deadlineUtc;copiedSystemCurlSHA256=$p.programSha;independentGuestControlClaim=$false;githubRunnerControlInterrupted=$false;productVpnClaim=$false}
  Must (Test-RecoveryReceipt ([pscustomobject]$receipt)) 'actual surrogate recovery receipt RED'
  Write-NewJson (Join-Path $out 'control-recovery.json') $receipt
 }catch{
  Write-NewJson (Join-Path $out 'failure.json') ([ordered]@{phase=$phase;type=$_.Exception.GetType().Name;message=$_.Exception.Message;utc=Utc;pass=$false})
  throw
 }finally{
  if($null-ne $p-and $null-ne $sha){
   try{
    # Never disarm the independent guardian while the original child could
    # still publish a rule. A normal receipt already proves retirement.
    if($null-ne $child-and !$child.HasExited){[void]$child.WaitForExit(25000)}
    $knownGone=$null-eq $child-or $child.HasExited
    if($knownGone){
     if($null-ne (Get-OwnedRule $p)){$emergency=Remove-OwnedRule $p}
     if($null-ne (Get-OwnedTask $p $sha)){Remove-OwnedTask $p $sha;$emergency=$true}
    }
    $absent=$knownGone-and $null-eq (Get-OwnedRule $p)-and $null-eq (Get-OwnedTask $p $sha)
   }catch{$absent=$false;$knownGone=$false}
   Write-NewJson (Join-Path $out 'final-cleanup.json') ([ordered]@{ownedRuleAndTaskAbsent=$absent;emergencyCleanupUsed=$emergency;mutatorKnownGone=$knownGone;guardianRetainedIfUncertain=(!$knownGone);utc=Utc})
   Must ($absent-and !$emergency-and $null-ne $receipt) 'final cleanup HOLD / no automatic recovery credit'
  }
 }
}
switch($Mode){
 'Orchestrate'{Invoke-Orchestrate}
 'Mutate'{Invoke-Mutate (Read-Plan $PlanPath $ExpectedPlanSha) $ExpectedPlanSha}
 'Restore'{Invoke-Restore (Read-Plan $PlanPath $ExpectedPlanSha) $ExpectedPlanSha}
}
