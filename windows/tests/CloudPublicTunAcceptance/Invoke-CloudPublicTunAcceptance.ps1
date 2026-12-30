[CmdletBinding()]
param([ValidateSet('Orchestrate','Guardian')][string]$Mode='Orchestrate',[string]$PlanPath,[string]$PlanSha)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$Repo='sundaysebasidian-byte/weave-client'
$Ref='refs/heads/windows/qa-cloud-tun-scoped-1229-e80a363-v1-3'
$Parent='e80a363dee8dbf3ab238d546b7c5a63f85de9ff6'
$CoreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
function Must([bool]$ok,[string]$why){if(!$ok){throw $why}}
function Utc {[DateTimeOffset]::UtcNow.ToString('o')}
function HashFile($path){(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()}
function HashJson($value){[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes(($value|ConvertTo-Json -Depth 12 -Compress)))).ToLowerInvariant()}
function SafePath([string]$path){
 Must ([IO.Path]::IsPathFullyQualified($path)) 'absolute owned path required';$f=[IO.Path]::GetFullPath($path)
 for($p=$f;$p;){if(Test-Path -LiteralPath $p){Must (((Get-Item -LiteralPath $p -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)-eq 0) 'owned path reparse'};$n=[IO.Path]::GetDirectoryName($p);if(!$n-or $n-eq $p){break};$p=$n}
 return $f
}
function Child($path,$root){$p=SafePath $path;$r=[IO.Path]::TrimEndingDirectorySeparator((SafePath $root));Must ($p.StartsWith($r+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'path outside owned root';return $p}
function Write-NewJson($path,$value){
 $b=[Text.UTF8Encoding]::new($false,$true).GetBytes(($value|ConvertTo-Json -Depth 10 -Compress));Must ($b.Length-gt 0-and $b.Length-le 65536) 'bounded JSON required'
 $final=SafePath $path;Must (!(Test-Path -LiteralPath $final)) 'owned receipt already exists'
 $tmp=Child ($final+'.'+[Guid]::NewGuid().ToString('N')+'.pending') ([IO.Path]::GetDirectoryName($final))
 try{
  $s=[IO.File]::Open($tmp,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  try{$s.Write($b,0,$b.Length);$s.Flush($true)}finally{$s.Dispose()}
  [IO.File]::Move($tmp,$final,$false)
 }finally{if(Test-Path -LiteralPath $tmp){[IO.File]::Delete($tmp)}}
}
function Read-Json($path,[string]$ExpectedHash=''){
 $p=SafePath $path;$i=Get-Item -LiteralPath $p -Force;Must (!$i.PSIsContainer-and $i.Length-gt 0-and $i.Length-le 65536) 'owned JSON bound'
 $b=[IO.File]::ReadAllBytes($p);Must ($b.Length-eq $i.Length) 'owned receipt changed'
 if($ExpectedHash){Must (([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($b)).ToLowerInvariant())-ceq $ExpectedHash) 'exact owned receipt hash changed'}
 return [Text.UTF8Encoding]::new($false,$true).GetString($b)|ConvertFrom-Json -DateKind String -ErrorAction Stop
}
function Wait-File($p,[int]$ms){
 $w=[Diagnostics.Stopwatch]::StartNew()
 while($w.ElapsedMilliseconds -lt $ms){if(Test-Path -LiteralPath $p){return Read-Json $p};Start-Sleep -Milliseconds 80}
 throw 'bounded owned receipt wait expired'
}
function ExactAdmin {
 $identity=[Security.Principal.WindowsIdentity]::GetCurrent()
 Must ([Security.Principal.WindowsPrincipal]::new($identity).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'existing disposable administrator required'
 return $identity.User.Value
}
function DefaultSnapshot {
 $rows=@(& {foreach($fam in 'IPv4','IPv6'){
   Get-NetRoute -AddressFamily $fam -PolicyStore ActiveStore -ErrorAction Stop | Where-Object {$_.DestinationPrefix -cin @('0.0.0.0/0','::/0')} | ForEach-Object {
     [ordered]@{family=$fam;interface=[int]$_.InterfaceIndex;prefix=[string]$_.DestinationPrefix;nextHop=[string]$_.NextHop;metric=[int]$_.RouteMetric;protocol=[string]$_.Protocol}
   }
 }}|Sort-Object {$_.family},{$_.interface},{$_.prefix},{$_.nextHop},{$_.metric},{$_.protocol})
 Must (@($rows|Where-Object {$_.family-ceq 'IPv4'}).Count-ge 1) 'actual physical IPv4 default route absent'
 return [ordered]@{hash=HashJson $rows;ipv4=@($rows|Where-Object {$_.family-ceq 'IPv4'}).Count;ipv6=@($rows|Where-Object {$_.family-ceq 'IPv6'}).Count}
}
function DnsProxyHash([int]$OwnedIndex=0) {
 $dns=@(Get-DnsClientServerAddress -ErrorAction Stop | Where-Object {$OwnedIndex-eq 0-or $_.InterfaceIndex-ne $OwnedIndex} | Sort-Object InterfaceIndex,AddressFamily | ForEach-Object {
  [ordered]@{interface=[int]$_.InterfaceIndex;family=[string]$_.AddressFamily;servers=@($_.ServerAddresses|Sort-Object)}
 })
 $key=Get-Item -LiteralPath 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction Stop
 $proxy=@(foreach($n in 'ProxyEnable','ProxyServer','ProxyOverride','AutoConfigURL'){
  if($key.GetValueNames() -contains $n){[ordered]@{name=$n;kind=[string]$key.GetValueKind($n);value=$key.GetValue($n,$null,[Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)}}
  else{[ordered]@{name=$n;kind=$null;value=$null}}
 })
 return HashJson ([ordered]@{dns=$dns;proxy=$proxy})
}
function OwnedAdapter {
 return @(Get-NetAdapter -IncludeHidden -ErrorAction Stop|Where-Object {$_.Name -ieq 'WeaveTun'})
}
# Only this one neutral public host route on the owned TUN adapter. No
# wildcard, default route, physical adapter/config, DNS or WFP mutation.
function ScopedRoutes {
 return @(Get-NetRoute -AddressFamily IPv4 -PolicyStore ActiveStore -ErrorAction Stop|
  Where-Object {$_.DestinationPrefix-ceq '1.1.1.1/32'})
}
function SafePublicTarget([int]$OwnedIndex=0){
 $dns=@(Get-DnsClientServerAddress -ErrorAction Stop|Where-Object {$OwnedIndex-eq 0-or $_.InterfaceIndex-ne $OwnedIndex})
 Must (@($dns | Where-Object {$_.ServerAddresses -contains '1.1.1.1'}).Count-eq 0) 'neutral public target is a physical DNS server; no route mutation'
 $active=@(Get-NetTCPConnection -ErrorAction Stop|Where-Object {$_.RemoteAddress-ceq '1.1.1.1'-and [string]$_.State-cnotin @('TimeWait','Closed','DeleteTCB')})
 Must ($active.Count-eq 0) 'existing unrelated public target TCP connection; no route mutation'
 Must (@(ScopedRoutes).Count-eq 0) 'preexisting exact public destination route; no mutation'
}
function ExactRouteLease($p,$r,$sha){
 Must ((SameReceipt $r $p $sha)-and $r.ownedIndex-is [long]-and $r.ownedIndex-gt 0-and
  $r.adapterId-is [string]-and $r.ipv4-is [string]-and $r.ipv4-cmatch '^198\.19\.(0|64|128|192)\.1$'-and
  $r.gateway-ceq ($r.ipv4.Substring(0,$r.ipv4.Length-1)+'2')) 'exact owned route request mismatch'
 $guid=[Guid]::Empty;Must ([Guid]::TryParse($r.adapterId,[ref]$guid)-and $guid-ne [Guid]::Empty) 'owned adapter GUID absent'
 $adapters=@(OwnedAdapter)
 Must ($adapters.Count-eq 1-and $adapters[0].ifIndex-eq $r.ownedIndex-and $adapters[0].Status-eq 'Up'-and [Guid]$adapters[0].InterfaceGuid-eq $guid) 'exact current owned adapter mismatch'
 $ips=@(Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $r.ownedIndex -ErrorAction Stop|Where-Object {$_.IPAddress-ceq $r.ipv4-and $_.PrefixLength-eq 30-and [string]$_.AddressState-ceq 'Preferred'})
 Must ($ips.Count-eq 1) 'exact preferred owned /30 missing'
 Must ([DateTimeOffset]::UtcNow-lt [DateTimeOffset]::Parse($p.absoluteExpiryUtc)-and (DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash $r.ownedIndex)-ceq $p.dnsProxyHash) 'physical default/DNS/proxy control already changed'
 SafePublicTarget $r.ownedIndex
 return [ordered]@{nonce=$p.nonce;planSha=$sha;ownedIndex=[int]$r.ownedIndex;adapterId=$guid.ToString();ipv4=$r.ipv4;gateway=$r.gateway;prefix='1.1.1.1/32';metric=1}
}
function ExactScopedRoute($lease){
 $rows=@(ScopedRoutes)
 if($rows.Count-eq 0){return $null}
 Must ($null-ne $lease-and $rows.Count-eq 1) 'ambiguous or unowned public route; do not touch'
 $route=$rows[0]
 Must ($route.DestinationPrefix-ceq $lease.prefix-and $route.InterfaceIndex-eq $lease.ownedIndex-and $route.NextHop-ceq $lease.gateway-and $route.RouteMetric-eq $lease.metric) 'public route identity drift; do not touch'
 return $route
}

function GuardArgs($p,$sha){'-NoLogo -NoProfile -NonInteractive -File "'+$p.source+'" -Mode Guardian -PlanPath "'+$p.plan+'" -PlanSha '+$sha}
# Same canonical exact Windows SID check as the actual successful hosted
# app-control guardian. Task Scheduler may return the user as an NT account
# name even when registration used a canonical account/SID.
function CanonicalTaskSid([string]$value){
 try{return [Security.Principal.SecurityIdentifier]::new($value).Value}
 catch{return ([Security.Principal.NTAccount]::new($value)).Translate([Security.Principal.SecurityIdentifier]).Value}
}
function TaskBinding($t,$p,$sha){
 $v=[ordered]@{schema='weave-scoped-tun-task-binding-v2';nonce=$p.nonce;planSha=$sha;uniqueTask=(@($t).Count-eq 1);uniqueAction=$false;principalResolved=$false;principalMatches=$false;executableMatches=$false;argumentsMatch=$false;workingDirectoryMatches=$false;interactiveMatches=$false;highestMatches=$false}
 if($v.uniqueTask){
  $one=@($t)[0]
  try{$v.uniqueAction=@($one.Actions).Count-eq 1}catch{}
  try{$canonical=CanonicalTaskSid ([string]$one.Principal.UserId);$v.principalResolved=![string]::IsNullOrEmpty($canonical);$v.principalMatches=$canonical-ceq $p.sid}catch{}
  try{$v.interactiveMatches=[string]$one.Principal.LogonType-ceq 'Interactive'}catch{}
  try{$v.highestMatches=[string]$one.Principal.RunLevel-ceq 'Highest'}catch{}
  if($v.uniqueAction){
   $a=@($one.Actions)[0]
   try{$v.executableMatches=$a.Execute-ieq $p.pwsh}catch{}
   try{$v.argumentsMatch=$a.Arguments-ceq (GuardArgs $p $sha)}catch{}
   try{$v.workingDirectoryMatches=$a.WorkingDirectory-ieq $p.root}catch{}
  }
 }
 return $v
}
function ExactTask($p,$sha,[string]$EvidencePath=''){
 $t=@(Get-ScheduledTask -TaskName $p.taskName -TaskPath '\' -ErrorAction SilentlyContinue)
 if($t.Count-eq 0-and !$EvidencePath){return $null}
 $v=TaskBinding $t $p $sha
 # Bounded booleans only, no SID, username, task arguments or filesystem
 # details. Preserve first registration readback even when admission is RED.
 if($EvidencePath){Write-NewJson $EvidencePath $v}
 Must ($v.uniqueTask-and $v.uniqueAction-and $v.principalResolved-and $v.principalMatches-and $v.executableMatches-and $v.argumentsMatch-and $v.workingDirectoryMatches-and $v.interactiveMatches-and $v.highestMatches) 'guardian task identity drift; do not touch'
 return $t[0]
}
function ExactPlan($path,$sha){
 Must ($sha-cmatch '^[a-f0-9]{64}$') 'plan digest absent'
 $p=Read-Json $path $sha
 Must ($p.schema-ceq 'weave-cloud-scoped-tun-v1'-and $p.repo-ceq $Repo-and $p.ref-ceq $Ref-and $p.parent-ceq $Parent-and $p.head-cmatch '^[a-f0-9]{40}$'-and $p.run-cmatch '^[0-9]+$'-and $p.nonce-cmatch '^[a-f0-9]{32}$'-and $p.sid-ceq (ExactAdmin)-and $p.user-ceq [Security.Principal.WindowsIdentity]::GetCurrent().Name-and $p.machine-ceq $env:COMPUTERNAME) 'plan identity mismatch'
 $root=Child $p.root $p.temp;Must ([IO.Path]::GetDirectoryName($root)-ieq $p.temp-and [IO.Path]::GetFileName($root)-ceq ('weave-cloud-tun-'+$p.nonce)-and $root-ieq $p.root) 'plan root mismatch'
 foreach($pair in @(@('plan','plan.json'),@('source','guardian.ps1'),@('core',('weave-cloud-tun-'+$p.nonce+'.exe')),@('session','session'))){
  Must ((Child $p.($pair[0]) $root)-ieq (Join-Path $root $pair[1])) 'plan child mismatch'
 }
 $workspace=SafePath $p.workspace
 Must ((& git -C $workspace rev-parse HEAD)-ceq $p.head-and (& git -C $workspace rev-parse HEAD^)-ceq $p.parent) 'guardian exact isolated checkout identity mismatch'
 Must ($path-ieq $p.plan-and $p.taskName-ceq ('WeavePublicTunGuardian-'+$p.run+'-'+$p.nonce)-and (HashFile $p.source)-ceq $p.sourceSha-and (HashFile $p.core)-ceq $CoreSha-and (Get-Item -LiteralPath $p.core).Length-eq 50132992) 'plan core/script binding mismatch'
 Must ([DateTimeOffset]::UtcNow-lt [DateTimeOffset]::Parse($p.absoluteExpiryUtc)-and $p.guardSeconds-eq 75) 'plan expired or deadline changed'
 return $p
}
function ExactMutator($p,$r){
 Must ($r.nonce-ceq $p.nonce-and $r.planSha-cmatch '^[a-f0-9]{64}$'-and $r.pid-is [long]-and $r.pid-ne $PID-and $r.path-ieq $p.dotnet) 'mutator record mismatch'
 $x=Get-Process -Id $r.pid -ErrorAction SilentlyContinue
 if($null-eq $x){return $null}
 Must ($x.Path-ieq $p.dotnet-and $x.StartTime.ToUniversalTime().ToString('o')-ceq $r.birthUtc) 'mutator PID reused or image changed; do not touch'
 return $x
}
function ExactCore($p,$armed){
 $rows=@(Get-Process -Name ('weave-cloud-tun-'+$p.nonce) -ErrorAction SilentlyContinue)
 Must ($rows.Count-le 1) 'ambiguous owned core; do not touch'
 if(!$rows.Count){return $null}
 $x=$rows[0]
 Must ($x.Path-ieq $p.core-and $x.StartTime.ToUniversalTime()-ge [DateTimeOffset]::Parse($armed.armedUtc).UtcDateTime-and (HashFile $p.core)-ceq $CoreSha) 'core path/birth mismatch; do not touch'
 return $x
}
function SameReceipt($v,$p,$sha){return $v.nonce-ceq $p.nonce-and $v.planSha-ceq $sha}
function Guardian($p,$sha){
 Must ($null-ne (ExactTask $p $sha)) 'independent scheduled task no longer exact'
 $start=[DateTimeOffset]::UtcNow;$deadline=$start.AddSeconds($p.guardSeconds)
 Must ((DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash)-ceq $p.dnsProxyHash-and @(OwnedAdapter).Count-eq 0-and $null-eq (ExactCore $p @{armedUtc=$start.ToString('o')})) 'baseline changed before guardian arm'
 $arm=[ordered]@{nonce=$p.nonce;planSha=$sha;sameUser=$true;guardianPid=$PID;guardianBirthUtc=(Get-Process -Id $PID).StartTime.ToUniversalTime().ToString('o');armedUtc=$start.ToString('o');deadlineUtc=$deadline.ToString('o')}
 Write-NewJson (Join-Path $p.root 'armed.json') $arm
 $handled=$false;$timedOut=$false;$killedMutator=$false;$killedCore=$false;$failure=$null;$done=$null;$routeLease=$null;$routeAdded=$false;$routeRemoved=$false
 try{
  while([DateTimeOffset]::UtcNow-lt $deadline){
   if(!$handled-and (Test-Path -LiteralPath (Join-Path $p.root 'tun-ready.json'))){
    $r=Read-Json (Join-Path $p.root 'tun-ready.json');$routeLease=ExactRouteLease $p $r $sha
    # The plan, live independent guardian, mutator birth, adapter GUID and
    # preexisting route absence are proven before this sole mutation.
    Must (([DateTimeOffset]::UtcNow.AddSeconds(12))-lt $deadline) 'guardian deadline too close for route'
    $m=Read-Json (Join-Path $p.root 'mutator.json');Must ((SameReceipt $m $p $sha)-and $null-ne (ExactMutator $p $m)) 'current test mutator unavailable'
    Write-NewJson (Join-Path $p.root 'route-admission.json') $routeLease
    $null=New-NetRoute -DestinationPrefix $routeLease.prefix -InterfaceIndex $routeLease.ownedIndex -NextHop $routeLease.gateway -RouteMetric $routeLease.metric -PolicyStore ActiveStore -ErrorAction Stop -Confirm:$false
    $routeAdded=$true
    $ownedRoute=ExactScopedRoute $routeLease
    $adapters=@(OwnedAdapter);$def=DefaultSnapshot;$match=$adapters.Count-eq 1-and $adapters[0].ifIndex-eq $r.ownedIndex-and [Guid]$adapters[0].InterfaceGuid-eq [Guid]$routeLease.adapterId-and $adapters[0].Status-eq 'Up'
    $physicalDns=(DnsProxyHash $routeLease.ownedIndex)-ceq $p.dnsProxyHash
    Write-NewJson (Join-Path $p.root 'during.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;ownedIndex=$r.ownedIndex;ownedAdapterExact=$match;ownedRouteExact=($null-ne $ownedRoute);defaultRoutesUnchanged=($def.hash-ceq $p.defaultsHash);physicalDnsProxyUnchanged=$physicalDns;utc=Utc})
    $handled=$true
    Must ($null-ne $ownedRoute-and $match-and $def.hash-ceq $p.defaultsHash-and $physicalDns) 'actual independent during route proof failed'
   }
   if(Test-Path -LiteralPath (Join-Path $p.root 'finished.json')){$done=Read-Json (Join-Path $p.root 'finished.json');Must (SameReceipt $done $p $sha) 'finished receipt mismatch';break}
   Start-Sleep -Milliseconds 80
  }
  $timedOut=$null-eq $done
 }catch{$failure=$_.Exception.GetType().Name}
 # Retirement marker before any owned cleanup. Each cleanup phase is
 # independent: an unknown route or malformed mutator must never prevent a
 # still-exact owned core from being stopped. All adverse phases latch RED.
 $faults=[System.Collections.Generic.List[string]]::new()
 if($failure){$faults.Add($failure)}
 try{Write-NewJson (Join-Path $p.root 'retired.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;utc=Utc})}
 catch{$faults.Add('retirement-marker-'+$_.Exception.GetType().Name)}
 try{
  if(Test-Path -LiteralPath (Join-Path $p.root 'mutator.json')){
   $m=Read-Json (Join-Path $p.root 'mutator.json');Must (SameReceipt $m $p $sha) 'mutator plan binding mismatch';$x=ExactMutator $p $m
   if($null-ne $x){$faults.Add('active-mutator-needed-cleanup');$x.Kill($true);Must ($x.WaitForExit(5000)) 'owned mutator did not exit';$killedMutator=$true}
  }elseif($timedOut){$faults.Add('mutator identity absent')}
 }catch{$faults.Add('mutator-cleanup-'+$_.Exception.GetType().Name)}
 try{
  # Normal adapter retirement already removes the route. Only a still
  # exact one previously admitted route may be removed, never a changed
  # or foreign route. An unknown route independently latches RED.
  $route=ExactScopedRoute $routeLease
  if($route){Remove-NetRoute -InputObject $route -Confirm:$false -ErrorAction Stop;$routeRemoved=$true}
  Must ($null-eq (ExactScopedRoute $routeLease)) 'exact scoped route retained'
 }catch{$faults.Add('route-cleanup-'+$_.Exception.GetType().Name)}
 try{
  $core=ExactCore $p $arm
  if($core){$core.Kill($true);Must ($core.WaitForExit(5000)) 'owned core did not exit';$killedCore=$true;$faults.Add('emergency-owned-core-cleanup')}
 }catch{$faults.Add('core-cleanup-'+$_.Exception.GetType().Name)}
 $same=$false;$routeAbsent=$false
 try{
  $w=[Diagnostics.Stopwatch]::StartNew()
  do{
   $adapters=@(OwnedAdapter);$routeAbsent=@(ScopedRoutes).Count-eq 0
   $same=$adapters.Count-eq 0-and (DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash)-ceq $p.dnsProxyHash-and $null-eq (ExactCore $p $arm)-and $routeAbsent
   if(!$same){Start-Sleep -Milliseconds 250}
  }while(!$same-and $w.ElapsedMilliseconds-lt 8000)
  if(!$same){$faults.Add('exact cleanup/route/DNS proof failed')}
 }catch{$faults.Add('recovery-proof-'+$_.Exception.GetType().Name)}
 $failure=if($faults.Count){$faults -join ';'}else{$null}
 Write-NewJson (Join-Path $p.root 'guardian-final.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;guardianPid=$PID;duringObserved=$handled;timedOut=$timedOut;killedMutator=$killedMutator;killedCore=$killedCore;routeAdded=$routeAdded;routeRemovedByGuardian=$routeRemoved;routeAbsent=$routeAbsent;restored=$same;failure=$failure;retiredUtc=Utc})
 if(!$same-or $failure){throw 'Independent guardian cleanup HOLD'}
}
function Can-RetireGuardianTask($p,$sha,$arm,$g,$proc) {
 # A registered but unarmed task may be retired only before any potential
 # mutator was admitted. A completed guardian may be retired after exact
 # restore even when its operation remains RED; no emergency gets credit.
 if($null-eq $arm){
  if($null-ne $proc-or (Test-Path -LiteralPath (Join-Path $p.root 'armed.json'))-or
     (Test-Path -LiteralPath (Join-Path $p.root 'mutator.json'))){return $false}
 }else{
  if($null-eq $g-or !(SameReceipt $g $p $sha)-or $g.guardianPid-ne $arm.guardianPid-or $g.restored-ne $true){return $false}
 }
 $when=if($arm){$arm.armedUtc}else{Utc}
 return ($null-eq (ExactCore $p @{armedUtc=$when})-and @(OwnedAdapter).Count-eq 0-and
  @(ScopedRoutes).Count-eq 0-and (DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash)-ceq $p.dnsProxyHash)
}
function DirectIpv6($out,$defaults){
 $curl=Join-Path $env:SystemRoot 'System32\curl.exe';Must (Test-Path -LiteralPath $curl -PathType Leaf) 'system curl absent'
 $body=Join-Path $out 'ipv6-response.tmp';$uri='https://[2606:4700:4700::1111]/dns-query?name=example.com&type=A'
 $line=& $curl -q --noproxy '*' --ipv6 --connect-timeout 3 --max-time 8 --max-filesize 65536 --silent --output $body --write-out '%{http_code}|%{remote_ip}|%{ssl_verify_result}' -H 'Accept: application/dns-json' $uri 2>$null
 $exit=$LASTEXITCODE;$m=[regex]::Match(($line -join '').Trim(),'^(\d{3})\|([^|]*)\|(\d+)$');Must $m.Success 'IPv6 footer malformed'
 $remote=$m.Groups[2].Value;$exact=$remote-and [Net.IPAddress]::Parse($remote).Equals([Net.IPAddress]::Parse('2606:4700:4700::1111'))
 $good=$false
 if($exit-eq 0-and $m.Groups[1].Value-ceq '200'-and $m.Groups[3].Value-ceq '0'-and $exact){
  $i=Get-Item -LiteralPath $body;Must ($i.Length-gt 0-and $i.Length-le 65536) 'IPv6 response cap'
  $j=Get-Content -LiteralPath $body -Raw|ConvertFrom-Json; $good=$j.Status-eq 0-and @($j.Question).Count-eq 1-and $j.Question[0].name.TrimEnd('.')-ceq 'example.com'-and $j.Question[0].type-eq 1-and @($j.Answer|Where-Object {$_.type-eq 1}).Count-ge 1
 }
 if(Test-Path -LiteralPath $body){[IO.File]::Delete($body)}
 $r=[ordered]@{scope='actual direct IPv6 capability only, not product public IPv6';defaultRoutes=$defaults.ipv6;exit=$exit;http=[int]$m.Groups[1].Value;tls=[int]$m.Groups[3].Value;exactRemote=[bool]$exact;publicIpv6Direct=[bool]$good}
 Write-NewJson (Join-Path $out 'public-ipv6-preflight.json') $r
 return [bool]$good
}
if($Mode-eq 'Guardian'){Guardian (ExactPlan $PlanPath $PlanSha) $PlanSha;exit}
# Only official disposable Windows host. All generated files stay runner temp.
Must ($IsWindows-and $env:GITHUB_ACTIONS-ceq 'true'-and $env:RUNNER_OS-ceq 'Windows'-and $env:GITHUB_REPOSITORY-ceq $Repo-and $env:GITHUB_REF-ceq $Ref-and $env:GITHUB_EVENT_NAME-ceq 'push'-and $env:GITHUB_RUN_ATTEMPT-ceq '1') 'exact hosted entry required'
$sid=ExactAdmin;$user=[Security.Principal.WindowsIdentity]::GetCurrent().Name;$workspace=SafePath $env:GITHUB_WORKSPACE;$temp=SafePath $env:RUNNER_TEMP
Must ((& git -C $workspace rev-parse HEAD)-ceq $env:GITHUB_SHA-and (& git -C $workspace rev-parse HEAD^)-ceq $Parent) 'exact product parent required'
$nonce=[Guid]::NewGuid().ToString('N');$root=Child (Join-Path $temp ('weave-cloud-tun-'+$nonce)) $temp;Must (!(Test-Path -LiteralPath $root)) 'preexisting root'
$out=Child (Join-Path $temp 'weave-cloud-public-tun-evidence') $temp;Must (!(Test-Path -LiteralPath $out)) 'preexisting output'
New-Item -ItemType Directory -Path $root,$out|Out-Null
$base=DefaultSnapshot;Must (@(OwnedAdapter).Count-eq 0) 'preexisting TUN adapter, no mutation';SafePublicTarget
$dns= DnsProxyHash;$v6=DirectIpv6 $out $base
$core=Join-Path $root ('weave-cloud-tun-'+$nonce+'.exe');$pinned=Child $env:WEAVE_TEST_CORE $workspace
Must ((HashFile $pinned)-ceq $CoreSha-and (Get-Item -LiteralPath $pinned).Length-eq 50132992) 'pinned core bytes'
Copy-Item -LiteralPath $pinned -Destination $core;Must ((HashFile $core)-ceq $CoreSha) 'copied exact core'
$source=Join-Path $root 'guardian.ps1';Copy-Item -LiteralPath $PSCommandPath -Destination $source
$dotnet=(Get-Command dotnet -CommandType Application|Select-Object -First 1).Source
$pwsh=(Get-Process -Id $PID).Path
$plan=[ordered]@{schema='weave-cloud-scoped-tun-v1';repo=$Repo;ref=$Ref;parent=$Parent;head=$env:GITHUB_SHA;run=$env:GITHUB_RUN_ID;sid=$sid;user=$user;machine=$env:COMPUTERNAME;nonce=$nonce;temp=$temp;workspace=$workspace;root=$root;plan=Join-Path $root 'plan.json';source=$source;sourceSha=HashFile $source;core=$core;session=Join-Path $root 'session';dotnet=$dotnet;pwsh=$pwsh;taskName='WeavePublicTunGuardian-'+$env:GITHUB_RUN_ID+'-'+$nonce;defaultsHash=$base.hash;dnsProxyHash=$dns;ipv6BaselineProved=$v6;guardSeconds=75;absoluteExpiryUtc=[DateTimeOffset]::UtcNow.AddMinutes(3).ToString('o')}
Write-NewJson $plan.plan $plan;$sha=HashFile $plan.plan;$p=ExactPlan $plan.plan $sha
$taskCreated=$false;$taskLeaseAdmitted=$false;$proc=$null;$arm=$null;$g=$null;$removed=$false;$exit=1
try{
 Must ($null-eq (ExactTask $p $sha)) 'guardian task existed';$taskLeaseAdmitted=$true
 $action=New-ScheduledTaskAction -Execute $p.pwsh -Argument (GuardArgs $p $sha) -WorkingDirectory $p.root
 $principal=New-ScheduledTaskPrincipal -UserId $p.user -LogonType Interactive -RunLevel Highest
 $settings=New-ScheduledTaskSettingsSet -ExecutionTimeLimit (New-TimeSpan -Minutes 2) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
 Register-ScheduledTask -TaskName $p.taskName -TaskPath '\' -Action $action -Principal $principal -Settings $settings|Out-Null;$taskCreated=$true
 $null=ExactTask $p $sha (Join-Path $out 'guardian-task-binding.json')
 Start-ScheduledTask -TaskName $p.taskName -TaskPath '\'
 $arm=Wait-File (Join-Path $root 'armed.json') 12000;Must ((SameReceipt $arm $p $sha)-and $arm.sameUser-and $arm.guardianPid-ne $PID-and $null-ne (ExactTask $p $sha)-and [DateTimeOffset]::UtcNow.AddSeconds(50)-lt [DateTimeOffset]::Parse($arm.deadlineUtc)) 'independent guardian not ready'
 Write-NewJson (Join-Path $out 'guardian-arm.json') $arm
 $i=[Diagnostics.ProcessStartInfo]::new();$i.FileName=$p.dotnet;$i.WorkingDirectory=$workspace;$i.UseShellExecute=$false;$i.CreateNoWindow=$true;$i.RedirectStandardOutput=$true;$i.RedirectStandardError=$true
 foreach($arg in @('test','windows/src/Weave.Windows.Core/Weave.Windows.Core.Tests/Weave.Windows.Core.Tests.csproj','-c','Release','--no-build','--no-restore','--filter','FullyQualifiedName~CloudPublicTunTransitTests','--logger','trx;LogFileName=cloud-public-tun.trx','--results-directory',$out)){$i.ArgumentList.Add($arg)}
 $i.Environment['WEAVE_CLOUD_PUBLIC_TUN']='1';$i.Environment['WEAVE_TEST_CORE']=$p.core;$i.Environment['WEAVE_CLOUD_TUN_ROOT']=$p.root;$i.Environment['WEAVE_CLOUD_TUN_PLAN_SHA']=$sha
 $proc=[Diagnostics.Process]::Start($i);Must ($null-ne $proc-and !$proc.HasExited) 'mutator did not start'
 $stdout=$proc.StandardOutput.ReadToEndAsync();$stderr=$proc.StandardError.ReadToEndAsync()
 Write-NewJson (Join-Path $root 'mutator.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;pid=[long]$proc.Id;path=$p.dotnet;birthUtc=$proc.StartTime.ToUniversalTime().ToString('o')})
 if(!$proc.WaitForExit(100000)){throw 'mutator retained after independent guardian budget'}
 $exit=$proc.ExitCode
 [IO.File]::WriteAllText((Join-Path $out 'mutator.stdout.txt'),$stdout.GetAwaiter().GetResult())
 [IO.File]::WriteAllText((Join-Path $out 'mutator.stderr.txt'),$stderr.GetAwaiter().GetResult())
 if(!(Test-Path -LiteralPath (Join-Path $root 'retired.json'))){Write-NewJson (Join-Path $root 'finished.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;exit=$exit;utc=Utc})}
 $g=Wait-File (Join-Path $root 'guardian-final.json') 30000
 Must ((SameReceipt $g $p $sha)-and $g.guardianPid-eq $arm.guardianPid-and $g.restored-and !$g.failure) 'guardian final cleanup HOLD'
 Must ($exit-eq 0-and $g.duringObserved-and $g.routeAdded-and $g.routeAbsent-and !$g.routeRemovedByGuardian-and !$g.timedOut-and !$g.killedMutator-and !$g.killedCore) 'actual product TUN test failed or needed emergency guardian'
}finally{
 # Even an early body failure preserves a late independent arm or cleanup.
 # No unarmed task can be unregistered while a mutator could exist.
 if($taskLeaseAdmitted-and !$arm-and (Test-Path -LiteralPath (Join-Path $root 'armed.json'))){
  try{$late=Read-Json (Join-Path $root 'armed.json');if((SameReceipt $late $p $sha)-and $late.sameUser-and $late.guardianPid-ne $PID){$arm=$late}}catch{}
 }
 if($taskLeaseAdmitted-and $arm-and !$g){try{$g=Wait-File (Join-Path $root 'guardian-final.json') 85000}catch{}}
 foreach($n in 'route-admission.json','during.json','retired.json','guardian-final.json'){if(Test-Path -LiteralPath (Join-Path $root $n)){Copy-Item -LiteralPath (Join-Path $root $n) -Destination (Join-Path $out $n)}}
 if($taskLeaseAdmitted){
  $taskDeadline=[Diagnostics.Stopwatch]::StartNew()
  do{$task=ExactTask $p $sha;if($null-eq $task-or $task.State-ne 'Running'){break};Start-Sleep -Milliseconds 80}
  while($taskDeadline.ElapsedMilliseconds-lt 5000)
  if(($null-eq $task-or $task.State-ne 'Running')-and (Can-RetireGuardianTask $p $sha $arm $g $proc)){
   if($null-ne $task){Unregister-ScheduledTask -TaskName $p.taskName -TaskPath '\' -Confirm:$false -ErrorAction Stop}
   $removed=$null-eq (ExactTask $p $sha)
  }
 }
 $finalScope=[ordered]@{scope='same-host independent timed guardian; not independent guest';nonce=$p.nonce;planSha=$sha;taskAbsent=$removed;actualCoreAbsent=($null-eq (ExactCore $p (@{armedUtc=if($arm){$arm.armedUtc}else{Utc}})));actualAdapterAbsent=(@(OwnedAdapter).Count-eq 0);scopedRouteAbsent=(@(ScopedRoutes).Count-eq 0);defaultRoutesRestored=((DefaultSnapshot).hash-ceq $p.defaultsHash);physicalDnsProxyRestored=((DnsProxyHash)-ceq $p.dnsProxyHash);externalManagementInterrupted='not-exercised';publicIpv6Tun=$false}
 Write-NewJson (Join-Path $out 'scope-cleanup.json') $finalScope
 Must ($finalScope.taskAbsent-and $finalScope.actualCoreAbsent-and $finalScope.actualAdapterAbsent-and $finalScope.scopedRouteAbsent-and $finalScope.defaultRoutesRestored-and $finalScope.physicalDnsProxyRestored) 'actual final scoped restore HOLD'
}
Must ($removed) 'exact owned guardian retirement not confirmed'
