# QA-only hosted seed wrapper. No shipping/device settings, external target, default route, or DNS/proxy writes.
[CmdletBinding()]
param([ValidateSet('Orchestrate','Guardian')][string]$Mode='Orchestrate',[string]$OrdinaryAppPath,[string]$PlanPath,[string]$PlanSha)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
$Repo='sundaysebasidian-byte/weave-client'
$Ref='refs/heads/windows/qa-279-native60-resume7-1230-6623131-v57-owned-input-retirement'
$Parent='6623131d779cbb663ff21cc5066606c47d0126f9';$Tree='0098c6a1fa153145435b9247b761c4f14bc529f3';$WindowsTree='9f8eee82c86247deaa55b951652c99d30bf6f0f2'
$CoreSha='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
$SeedV4='192.0.2.201';$SeedV6='fd9a:cc85:7e4b:6d12::1';$GuardSeconds=365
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
function GuardArgs($p,$sha){'-NoLogo -NoProfile -NonInteractive -File "'+$p.source+'" -Mode Guardian -PlanPath "'+$p.plan+'" -PlanSha '+$sha}
# Same canonical exact Windows SID check as the actual successful hosted
# app-control guardian. Task Scheduler may return the user as an NT account
# name even when registration used a canonical account/SID.
function CanonicalTaskSid([string]$value){
 try{return [Security.Principal.SecurityIdentifier]::new($value).Value}
 catch{return ([Security.Principal.NTAccount]::new($value)).Translate([Security.Principal.SecurityIdentifier]).Value}
}
function TaskBinding($t,$p,$sha){
 $v=[ordered]@{schema='weave-ipv6-seed-task-binding-v1';nonce=$p.nonce;planSha=$sha;uniqueTask=(@($t).Count-eq 1);uniqueAction=$false;principalResolved=$false;principalMatches=$false;executableMatches=$false;argumentsMatch=$false;workingDirectoryMatches=$false;interactiveMatches=$false;highestMatches=$false}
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
function ExactGit([string]$workspace,[string[]]$argv){$rows=@(& git -C $workspace @argv);Must ($LASTEXITCODE-eq 0-and $rows.Count-eq 1-and $rows[0]-cmatch '^[0-9a-f]{40}$') 'exact Git object required';return [string]$rows[0]}
function SameReceipt($v,$p,$sha){return $v.nonce-ceq $p.nonce-and $v.planSha-ceq $sha}
function RequireHosted([string]$workspace,[string]$runner){
 Must ($env:GITHUB_ACTIONS-ceq 'true'-and $env:RUNNER_OS-ceq 'Windows'-and $env:GITHUB_RUN_ATTEMPT-ceq '1'-and $env:GITHUB_EVENT_NAME-ceq 'push'-and $env:GITHUB_REPOSITORY-ceq $Repo-and $env:GITHUB_REF-ceq $Ref-and $env:GITHUB_WORKFLOW-ceq 'Windows preview'-and $env:GITHUB_RUN_ID-cmatch '^[0-9]+$') 'isolated first hosted QA push required'
 $head=ExactGit $workspace @('rev-parse','HEAD');Must ($head-ceq $env:GITHUB_SHA-and (ExactGit $workspace @('rev-parse','HEAD^'))-ceq $Parent-and (ExactGit $workspace @('rev-parse',($Parent+'^{tree}')))-ceq $Tree-and (ExactGit $workspace @('rev-parse','HEAD:windows/src'))-ceq $WindowsTree) 'exact product/head binding'
 $parents=@(& git -C $workspace cat-file -p HEAD|Where-Object{$_-clike 'parent *'});Must ($LASTEXITCODE-eq 0-and $parents.Count-eq 1-and $parents[0]-ceq ('parent '+$Parent)) 'sole product parent required'
 $ev=Child $env:GITHUB_EVENT_PATH $runner;$eventFile=Get-Item -LiteralPath $ev -Force;Must (!$eventFile.PSIsContainer-and $eventFile.Length-gt 0-and $eventFile.Length-le 1MB) 'bounded exact event';$v=[IO.File]::ReadAllText($ev,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -DateKind String -ErrorAction Stop
 Must ($v.repository.full_name-ceq $Repo-and $v.ref-ceq $Ref-and $v.before-ceq $Parent-and $v.after-ceq $head-and $v.created-is [bool]-and !$v.created-and $v.deleted-is [bool]-and !$v.deleted-and $v.forced-is [bool]-and !$v.forced) 'exact prior nonforce push required'
 $qa=Join-Path $workspace 'windows/tests/NativeBatch273QA'
 foreach($name in @('Invoke-NativeBatch278WithIpv6Seed.ps1','Invoke-NativeBatch278Core.ps1','source-pins.json','DualStackTunLocalRouteTests.cs','verify-affected-native-core.py','verify_tun_route_proof.py','verify_ipv6_seed.py')){
  $relative='windows/tests/NativeBatch273QA/'+$name;$path=Child (Join-Path $qa $name) $workspace
  Must ((ExactGit $workspace @('rev-parse',('HEAD:'+$relative)))-ceq (ExactGit $workspace @('hash-object','--no-filters',$path))) 'exact affected/seed QA bytes required'
 }
 & git -C $workspace diff --quiet HEAD -- windows/src windows/tests/Weave.ServiceProbe tests/fixtures/network
 Must ($LASTEXITCODE-eq 0-and !(Test-Path -LiteralPath (Join-Path $workspace 'global.json'))) 'tracked product or ordinary SDK drift'
 return $head
}
function AddressOverlap([Net.IPAddress]$a,[int]$ap,[Net.IPAddress]$b,[int]$bp){
 if($a.AddressFamily-ne $b.AddressFamily){return $false}
 $x=$a.GetAddressBytes();$y=$b.GetAddressBytes();$max=$x.Length*8
 Must ($ap-ge 0-and $bp-ge 0-and $ap-le $max-and $bp-le $max) 'attached prefix invalid'
 $n=[Math]::Min($ap,$bp)
 for($i=0;$i-lt $n;$i++){$j=[int][Math]::Floor($i/8);$bit=7-($i%8);if((($x[$j]-shr $bit)-band 1)-ne (($y[$j]-shr $bit)-band 1)){return $false}}
 return $true
}
function NoIPv6Bypass {Must ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable('SKIP_SYSTEM_IPV6_CHECK'))) 'no core IPv6 bypass environment allowed'}
function EligibleIPv6([Net.IPAddress]$address){
 return $address.AddressFamily-eq [Net.Sockets.AddressFamily]::InterNetworkV6-and !$address.IsIPv4MappedToIPv6-and !$address.Equals([Net.IPAddress]::IPv6Any)-and ![Net.IPAddress]::IsLoopback($address)-and !$address.IsIPv6LinkLocal-and !$address.IsIPv6Multicast
}
function ManagedEligibleCount {
 $n=0;foreach($adapter in [Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()){foreach($row in $adapter.GetIPProperties().UnicastAddresses){if(EligibleIPv6 $row.Address){$n++}}};return $n
}
function SeedAdapter($p){return @(Get-NetAdapter -IncludeHidden -ErrorAction Stop|Where-Object {$_.Name -ieq $p.adapter})}
function AllAddressRows([string]$store){return @(Get-NetIPAddress -PolicyStore $store -ErrorAction Stop)}
function AddressEqual([string]$actual,[string]$expected){$a=[Net.IPAddress]::Parse($actual);return $a.Equals([Net.IPAddress]::Parse($expected))}
function ExactSeedAddressRow($row,$lease){return $null-ne $lease-and (AddressEqual ([string]$row.IPAddress) $SeedV6)-and ($row.InterfaceIndex-is [uint32]-or $row.InterfaceIndex-is [int]-or $row.InterfaceIndex-is [long])-and $row.InterfaceIndex-eq $lease.index-and ($row.PrefixLength-is [byte]-or $row.PrefixLength-is [int]-or $row.PrefixLength-is [long])-and $row.PrefixLength-eq 128-and $row.SkipAsSource-is [bool]-and $row.SkipAsSource}
function Check-NoOverlap {
 $v4=[Net.IPAddress]::Parse($SeedV4);$v6=[Net.IPAddress]::Parse($SeedV6)
 foreach($store in @('ActiveStore','PersistentStore')){
  foreach($row in (AllAddressRows $store)){
   $ip=[Net.IPAddress]::Parse([string]$row.IPAddress)
   Must (!(AddressOverlap $v4 30 $ip $row.PrefixLength)-and !(AddressOverlap $v6 128 $ip $row.PrefixLength)) 'seed address/prefix intersects existing interface'
  }
 }
 foreach($dnsRow in @(Get-DnsClientServerAddress -ErrorAction Stop)){foreach($server in $dnsRow.ServerAddresses){$ip=[Net.IPAddress]::Parse([string]$server);if($ip.IsIPv4MappedToIPv6){$ip=$ip.MapToIPv4()};$bits=$ip.GetAddressBytes().Length*8;Must (!(AddressOverlap $v4 30 $ip $bits)-and !(AddressOverlap $v6 128 $ip $bits)) 'seed address/prefix intersects actual DNS server'}}
 foreach($tcp in @(Get-NetTCPConnection -ErrorAction Stop|Where-Object{[string]$_.State-cnotin @('TimeWait','Closed','DeleteTCB')})){foreach($literal in @($tcp.LocalAddress,$tcp.RemoteAddress)){$ip=[Net.IPAddress]::Parse([string]$literal);if($ip.IsIPv4MappedToIPv6){$ip=$ip.MapToIPv4()};$bits=$ip.GetAddressBytes().Length*8;Must (!(AddressOverlap $v4 30 $ip $bits)-and !(AddressOverlap $v6 128 $ip $bits)) 'seed address/prefix intersects active TCP endpoint'}}
 foreach($route in @(Get-NetRoute -PolicyStore ActiveStore -ErrorAction Stop)){
  $parts=([string]$route.DestinationPrefix).Split('/');Must ($parts.Count-eq 2) 'actual route prefix invalid'
  $len=[int]$parts[1];if($len-eq 0){continue};$ip=[Net.IPAddress]::Parse($parts[0]);Must (!(AddressOverlap $v4 30 $ip $len)-and !(AddressOverlap $v6 128 $ip $len)) 'seed address/prefix intersects existing nondefault route'
 }
}
function ConfigText([string]$adapter){
 Must ($adapter-cmatch '^WeaveSeed[0-9a-f]{12}$') 'exact new seed device name required'
 return @"
port: 0
socks-port: 0
mixed-port: 0
redir-port: 0
tproxy-port: 0
allow-lan: false
mode: rule
log-level: silent
ipv6: false
geo-auto-update: false
external-controller: ''
ntp:
  enable: false
dns:
  enable: false
  ipv6: false
  enhanced-mode: redir-host
  fake-ip-range: '$SeedV4/30'
  default-nameserver: ['127.0.0.1']
  nameserver: ['127.0.0.1']
  fallback-filter:
    geoip: false
profile:
  store-selected: false
  store-fake-ip: false
tun:
  enable: true
  device: '$adapter'
  stack: mixed
  auto-route: false
  strict-route: false
  auto-detect-interface: true
  inet6-address: []
  dns-hijack: []
rules:
  - MATCH,REJECT
"@ + "`n"
}
function ExactPlan($path,$sha){
 Must ($sha-cmatch '^[a-f0-9]{64}$') 'exact lease digest required';$p=Read-Json $path $sha
 Must ($p.schema-ceq 'weave-owned-ipv6-seed-v1'-and $p.repo-ceq $Repo-and $p.ref-ceq $Ref-and $p.parent-ceq $Parent-and $p.head-cmatch '^[a-f0-9]{40}$'-and $p.run-cmatch '^[0-9]+$'-and $p.nonce-cmatch '^[0-9a-f]{32}$'-and $p.sid-ceq (ExactAdmin)-and $p.user-ceq [Security.Principal.WindowsIdentity]::GetCurrent().Name-and $p.machine-ceq $env:COMPUTERNAME-and $p.guardSeconds-eq $GuardSeconds) 'exact guardian lease identity'
 $root=Child $p.root $p.temp;Must ($root-ieq $p.root-and [IO.Path]::GetDirectoryName($root)-ieq $p.temp-and [IO.Path]::GetFileName($root)-ceq ('weave-ipv6-seed-'+$p.nonce)) 'exact fresh task lease root'
 foreach($pair in @(@('plan','plan.json'),@('source','guardian.ps1'),@('core',('weave-seed-'+$p.nonce+'.exe')),@('session','session'),@('config','seed.yaml'))){Must ((Child $p.($pair[0]) $root)-ieq (Join-Path $root $pair[1])) 'exact lease paths'}
 Must ($path-ieq $p.plan-and $p.taskName-ceq ('WeaveIPv6SeedGuardian-'+$p.run+'-'+$p.nonce)-and $p.adapter-ceq ('WeaveSeed'+$p.nonce.Substring(0,12))-and $p.v4-ceq $SeedV4-and $p.v6-ceq $SeedV6-and (HashFile $p.source)-ceq $p.sourceSha-and (HashFile $p.core)-ceq $CoreSha-and (Get-Item -LiteralPath $p.core).Length-eq 50132992-and [IO.File]::ReadAllText($p.config)-ceq (ConfigText $p.adapter)) 'exact immutable core/config/seed lease'
 Must ((ExactGit $p.workspace @('rev-parse','HEAD'))-ceq $p.head-and (ExactGit $p.workspace @('rev-parse','HEAD^'))-ceq $Parent-and (ExactGit $p.workspace @('rev-parse','HEAD:windows/src'))-ceq $WindowsTree-and [DateTimeOffset]::UtcNow-lt [DateTimeOffset]::Parse($p.absoluteExpiryUtc)) 'exact checkout/expiry'
 return $p
}
function CheckAdapter($p,$before){
 $rows=@(SeedAdapter $p);if(!$rows.Count){return $null};Must ($rows.Count-eq 1) 'ambiguous seed device'
 $a=$rows[0];$guid=[Guid]::Empty;Must ([Guid]::TryParse([string]$a.InterfaceGuid,[ref]$guid)-and $guid-ne [Guid]::Empty-and $before-cnotcontains $guid.ToString('D')-and [int]$a.ifIndex-gt 0) 'seed device is not a fresh owned adapter'
 if([string]$a.Status-cne 'Up'){return $null}
 $ip=@(AllAddressRows 'ActiveStore'|Where-Object{$_.InterfaceIndex-eq $a.ifIndex-and (AddressEqual ([string]$_.IPAddress) $SeedV4)});if(!$ip.Count){return $null}
 Must ($ip.Count-eq 1-and $ip[0].PrefixLength-eq 30) 'seed exact IPv4 prefix mismatch'
 if([string]$ip[0].AddressState-cne 'Preferred'){return $null}
 return [ordered]@{guid=$guid.ToString('D');index=[int]$a.ifIndex}
}
function RequireAdapterLease($p,$lease){
 $a=@(SeedAdapter $p);Must ($a.Count-eq 1-and ([Guid]$a[0].InterfaceGuid).ToString('D')-ceq $lease.guid-and [int]$a[0].ifIndex-eq $lease.index-and [string]$a[0].Status-ceq 'Up') 'current exact seed GUID/index required';return $a[0]
}
function ExactCore($p,$born,[bool]$fast=$false){
 $rows=@(Get-Process -Name ('weave-seed-'+$p.nonce) -ErrorAction SilentlyContinue);Must ($rows.Count-le 1) 'ambiguous seed core';if(!$rows.Count){return $null}
 $x=$rows[0];Must ($x.Path-ieq $p.core-and $x.StartTime.ToUniversalTime()-ge [DateTimeOffset]::Parse($born).UtcDateTime-and ($fast-or (HashFile $p.core)-ceq $CoreSha)) 'seed core identity drift';return $x
}
# Diagnostic rows expose only counts, booleans and fixed phases for the
# sole known synthetic seed. No other interface names/addresses are persisted.
function New-PreferredObservation([long]$elapsed){
 return [ordered]@{elapsedMs=$elapsed;phase='core';lease=$null;activeCount=$null;activeExact=$null;persistentCount=$null;cimState=$null;
  managedGuidCount=$null;byteMatches=$null;equalMatches=$null;prefixMatches=$null;preferredMatches=$null;eligibleMatch=$null;globalEligible=$null;defaultStable=$null;physicalDnsProxyStable=$null;accepted=$false}
}
function CheckSeedAddress($p,$lease,$observation=$null){
 if($null-ne$observation){$observation.phase='adapter-lease'}
 $null=RequireAdapterLease $p $lease
 if($null-ne$observation){$observation.lease=$true;$observation.phase='active-store'}
 $rows=@(AllAddressRows 'ActiveStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)})
 if($null-ne$observation){$observation.activeCount=$rows.Count}
 if(!$rows.Count){return $false}
 $exact=$rows.Count-eq 1-and (ExactSeedAddressRow $rows[0] $lease)
 if($null-ne$observation){$observation.activeExact=$exact}
 Must $exact 'exact ActiveStore skip-source seed IPv6 required'
 if($null-ne$observation){$observation.phase='persistent-store'}
 $pc=@(AllAddressRows 'PersistentStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count
 if($null-ne$observation){$observation.persistentCount=$pc}
 Must ($pc-eq 0) 'persistent seed address unexpected'
 $state=[string]$rows[0].AddressState
 if($null-ne$observation){$observation.phase='cim-dad';$observation.cimState=if($state-cin @('Preferred','Tentative','Duplicate','Deprecated','Invalid')){$state}else{'Other'}}
 if($state-cne 'Preferred'){return $false}
 if($null-ne$observation){$observation.phase='managed-guid'}
 $managed=@([Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()|Where-Object {try{([Guid]$_.Id).ToString('D')-ceq $lease.guid}catch{$false}})
 if($null-ne$observation){$observation.managedGuidCount=$managed.Count}
 if($managed.Count-ne 1){return $false}
 if($null-ne$observation){$observation.phase='managed-address'}
 $seed=[Net.IPAddress]::Parse($SeedV6);$rows=@($managed[0].GetIPProperties().UnicastAddresses)
 $equal=@($rows|Where-Object{$_.Address.Equals($seed)})
 $prefix=@($equal|Where-Object{$_.PrefixLength-eq 128})
 $unicast=@($prefix|Where-Object{$_.DuplicateAddressDetectionState-eq [Net.NetworkInformation.DuplicateAddressDetectionState]::Preferred})
 $eligible=$unicast.Count-eq 1-and (EligibleIPv6 $unicast[0].Address)
 if($null-ne$observation){
  $bytes=[Convert]::ToHexString($seed.GetAddressBytes())
  $observation.byteMatches=@($rows|Where-Object{[Convert]::ToHexString($_.Address.GetAddressBytes())-ceq $bytes}).Count
  $observation.equalMatches=$equal.Count;$observation.prefixMatches=$prefix.Count;$observation.preferredMatches=$unicast.Count;$observation.eligibleMatch=$eligible
 }
 return $eligible
}
function Guardian($p,$sha){
 NoIPv6Bypass
 Must ($null-ne (ExactTask $p $sha)) 'exact independent scheduled task required'
 $start=[DateTimeOffset]::UtcNow;$deadline=$start.AddSeconds($GuardSeconds);$armUtc=$start.ToString('o')
 $baselineGuids=@(Get-NetAdapter -IncludeHidden -ErrorAction Stop|ForEach-Object {([Guid]$_.InterfaceGuid).ToString('D')});Must ($baselineGuids.Count-gt 0-and $baselineGuids.Count-eq @($baselineGuids|Sort-Object -Unique).Count) 'exact baseline adapter identities'
 Must ((DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash)-ceq $p.dnsProxyHash-and @(SeedAdapter $p).Count-eq 0-and $null-eq (ExactCore $p $armUtc)-and (ManagedEligibleCount)-eq 0-and [Net.Sockets.Socket]::OSSupportsIPv6) 'baseline changed before seed arm';Check-NoOverlap
 $arm=[ordered]@{nonce=$p.nonce;planSha=$sha;sameUser=$true;guardianPid=$PID;guardianBirthUtc=(Get-Process -Id $PID).StartTime.ToUniversalTime().ToString('o');armedUtc=$armUtc;deadlineUtc=$deadline.ToString('o')}
 Write-NewJson (Join-Path $p.root 'armed.json') $arm
 $proc=$null;$stdout=$null;$stderr=$null;$lease=$null;$ready=$false;$done=$null;$stage='config-test';$errorType=0;$cleanError=0;$addressMutated=$false;$addressAbsent=$false;$coreGone=$false;$adapterGone=$false;$defaultRestored=$false;$dnsRestored=$false;$timedOut=$false;$drained=$false;$preferredFirst=$null;$preferredLast=$null;$preferredPolls=0
 try{
  # Actual pinned core configuration preflight, before TUN startup. It is itself lease-owned and bounded; no raw stdout/stderr is persisted.
  $ci=[Diagnostics.ProcessStartInfo]::new($p.core);$ci.WorkingDirectory=$p.session;$ci.UseShellExecute=$false;$ci.CreateNoWindow=$true;$ci.RedirectStandardOutput=$true;$ci.RedirectStandardError=$true
  foreach($arg in @('-t','-d',$p.session,'-f',$p.config)){$ci.ArgumentList.Add($arg)}
  $check=[Diagnostics.Process]::new();$check.StartInfo=$ci
  try{Must ($check.Start()) 'actual seed core config test could not start';$co=$check.StandardOutput.ReadToEndAsync();$ce=$check.StandardError.ReadToEndAsync();if(!$check.WaitForExit(8000)){$check.Kill($true);$null=$check.WaitForExit(5000);throw 'actual seed config check cap'};Must ($check.ExitCode-eq 0-and $co.Wait(2000)-and $ce.Wait(2000)) 'actual seed config check failed'}finally{$check.Dispose()}
  Must ($null-eq (ExactCore $p $armUtc)-and @(SeedAdapter $p).Count-eq 0-and (DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash)-ceq $p.dnsProxyHash-and (ManagedEligibleCount)-eq 0) 'config test modified actual baseline'
  $stage='core-start'
  $si=[Diagnostics.ProcessStartInfo]::new($p.core);$si.WorkingDirectory=$p.session;$si.UseShellExecute=$false;$si.CreateNoWindow=$true;$si.RedirectStandardOutput=$true;$si.RedirectStandardError=$true
  foreach($arg in @('-d',$p.session,'-f',$p.config)){$si.ArgumentList.Add($arg)}
  $proc=[Diagnostics.Process]::new();$proc.StartInfo=$si;Must ($proc.Start()) 'seed core failed to start';$stdout=$proc.StandardOutput.ReadToEndAsync();$stderr=$proc.StandardError.ReadToEndAsync()
  $stage='adapter';$sw=[Diagnostics.Stopwatch]::StartNew();do{$current=ExactCore $p $armUtc $true;Must ($null-ne $current-and $current.Id-eq $proc.Id-and !$proc.HasExited) 'owned seed core exited';$lease=CheckAdapter $p $baselineGuids;if($lease){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 12000)
  Must ($null-ne $lease) 'seed adapter readiness cap';$null=RequireAdapterLease $p $lease
  Must ((DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash $lease.index)-ceq $p.dnsProxyHash-and @(AllAddressRows 'ActiveStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0-and @(AllAddressRows 'PersistentStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0) 'seed adapter or network baseline drift before address'
  $stage='address-add';Must ([DateTimeOffset]::UtcNow.AddSeconds(320)-lt $deadline) 'seed lease insufficient for unchanged actual affected test'
  # Sole networking mutation: this unique fresh synthetic Wintun adapter. No gateway/default/physical adapter, DNS, proxy, WFP or persistent store mutation.
  $null=RequireAdapterLease $p $lease
  New-NetIPAddress -InterfaceIndex $lease.index -AddressFamily IPv6 -IPAddress $SeedV6 -PrefixLength 128 -SkipAsSource $true -PolicyStore ActiveStore -PreferredLifetime (New-TimeSpan -Seconds 410) -ValidLifetime (New-TimeSpan -Seconds 420) -ErrorAction Stop|Out-Null
  $addressMutated=$true;$stage='preferred';$sw.Restart();$ok=$false
  do{
   $preferredLast=New-PreferredObservation $sw.ElapsedMilliseconds;$preferredPolls++;if($null-eq$preferredFirst){$preferredFirst=$preferredLast}
   $current=ExactCore $p $armUtc $true;Must ($null-ne $current-and $current.Id-eq $proc.Id) 'seed process gone'
   $ok=CheckSeedAddress $p $lease $preferredLast;if($ok){break};Start-Sleep -Milliseconds 100
  }while($sw.ElapsedMilliseconds-lt 12000)
  if($ok){
   $preferredLast.phase='global-eligible';$preferredLast.globalEligible=ManagedEligibleCount
   if($preferredLast.globalEligible-eq 1){
    $preferredLast.phase='default-baseline';$preferredLast.defaultStable=(DefaultSnapshot).hash-ceq $p.defaultsHash
    if($preferredLast.defaultStable){$preferredLast.phase='dns-proxy-baseline';$preferredLast.physicalDnsProxyStable=(DnsProxyHash $lease.index)-ceq $p.dnsProxyHash}
   }
   $preferredLast.accepted=$preferredLast.globalEligible-eq 1-and $preferredLast.defaultStable-eq $true-and $preferredLast.physicalDnsProxyStable-eq $true
  }
  Must ($ok-and $preferredLast.accepted) 'seed IPv6 preferred/baseline proof unavailable'
  $current=ExactCore $p $armUtc;Must ($current-and $current.Id-eq $proc.Id) 'actual exact seed binary binding before ready';$ready=$true;$stage='await-original';Write-NewJson (Join-Path $p.root 'ready.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;guardianPid=$PID;corePid=$proc.Id;freshAdapter=$true;configValidated=$true;adapterGuid=$lease.guid;adapterIndex=$lease.index;ipv4Prefix=30;ipv6Prefix=128;preferred=$true;skipAsSource=$true;managedEligible=1;defaultStable=$true;physicalDnsProxyStable=$true;activeStoreOnly=$true;utc=Utc})
  while([DateTimeOffset]::UtcNow-lt $deadline){
   if(Test-Path -LiteralPath (Join-Path $p.root 'done.json')){$done=Read-Json (Join-Path $p.root 'done.json');Must ((SameReceipt $done $p $sha)-and $done.originalPassed-is [bool]-and $done.sourceBound-is [bool]-and $done.sourceBound) 'exact original-test terminal receipt';break}
   $current=ExactCore $p $armUtc $true;Must ($null-ne $current-and $current.Id-eq $proc.Id) 'owned seed process went away';$null=RequireAdapterLease $p $lease
   Start-Sleep -Milliseconds 750
  }
  if(!$done){$timedOut=$true};$stage=if($done){'done'}else{'timeout'}
 }catch{$errorType=[int]$_.Exception.HResult}
 finally{
  # Only remove exact lease-bound address, if it exists. If the address appeared but the add call failed, the pre-arm absence and current exact GUID/index/attributes still govern. No broad network reset.
  try{
   $rows=@(AllAddressRows 'ActiveStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)})
   if($rows.Count){Must ($lease-and $rows.Count-eq 1-and (ExactSeedAddressRow $rows[0] $lease)) 'unknown address cannot be removed';$null=RequireAdapterLease $p $lease;Remove-NetIPAddress -InputObject $rows[0] -Confirm:$false -ErrorAction Stop}
  }catch{$cleanError=[int]$_.Exception.HResult}
  try{
   $current=ExactCore $p $armUtc;if($current){if($proc-and $stdout){Must ($current.Id-eq $proc.Id) 'owned core handle identity changed'};$current.Kill($true);Must ($current.WaitForExit(6000)) 'owned seed core stop timeout'}
   if($proc){if(!$proc.HasExited){throw 'owned seed core uncertain'};$drained=$null-ne $stdout-and $null-ne $stderr-and $stdout.Wait(3000)-and $stderr.Wait(3000);$proc.Dispose()}
   $coreGone=$null-eq (ExactCore $p $armUtc)
  }catch{if(!$cleanError){$cleanError=[int]$_.Exception.HResult}}
  try{
   $sw=[Diagnostics.Stopwatch]::StartNew();do{$adapterGone=@(SeedAdapter $p).Count-eq 0;if($adapterGone){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 10000)
   $addressAbsent=@(AllAddressRows 'ActiveStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0-and @(AllAddressRows 'PersistentStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0
   $defaultRestored=(DefaultSnapshot).hash-ceq $p.defaultsHash;$dnsRestored=(DnsProxyHash)-ceq $p.dnsProxyHash
  }catch{if(!$cleanError){$cleanError=[int]$_.Exception.HResult}}
  $r=[ordered]@{nonce=$p.nonce;planSha=$sha;guardianPid=$PID;stage=$stage;ready=$ready;addressMutated=$addressMutated;actualOriginalDone=[bool]$done;originalPassed=if($done){$done.originalPassed}else{$false};timedOut=$timedOut;addressAbsent=$addressAbsent;coreGone=$coreGone;adapterGone=$adapterGone;defaultRestored=$defaultRestored;physicalDnsProxyRestored=$dnsRestored;streamsDrained=$drained;errorHResult=$errorType;cleanupHResult=$cleanError;utc=Utc}
  # Red-only, bounded first/last actual source observation, outside proof.
  # Preserve the original guardian terminal even if this diagnostic cannot be written.
  if($stage-ceq 'preferred'-and !$ready-and $null-ne$preferredLast){
   try{Write-NewJson (Join-Path $p.root 'preferred-red.json') ([ordered]@{schema='weave-owned-ipv6-preferred-red-v53';nonce=$p.nonce;planSha=$sha;guardianPid=$PID;polls=$preferredPolls;first=$preferredFirst;last=$preferredLast;errorHResult=$errorType;diagnosticOnly=$true})}catch{}
  }
  Write-NewJson (Join-Path $p.root 'guardian-final.json') $r
 }
 Must ($ready-and $done-and !$timedOut-and !$errorType-and !$cleanError-and $addressAbsent-and $coreGone-and $adapterGone-and $defaultRestored-and $dnsRestored-and $drained) 'seed or independent cleanup HOLD'
}
function CanRetire($p,$sha,$arm,$g){
 # Guardian writes durable armed.json BEFORE its core starts: a completed no-arm task can never have started the seed.
 if(!$arm){if((Test-Path -LiteralPath (Join-Path $p.root 'armed.json'))-or (Test-Path -LiteralPath (Join-Path $p.root 'ready.json'))){return $false}}
 elseif(!$g-or !(SameReceipt $g $p $sha)-or $g.guardianPid-ne $arm.guardianPid-or !$g.coreGone-or !$g.adapterGone-or !$g.addressAbsent-or !$g.defaultRestored-or !$g.physicalDnsProxyRestored){return $false}
 $when=if($arm){$arm.armedUtc}else{Utc};return ($null-eq (ExactCore $p $when)-and @(SeedAdapter $p).Count-eq 0-and @(AllAddressRows 'ActiveStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0-and @(AllAddressRows 'PersistentStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0-and (DefaultSnapshot).hash-ceq $p.defaultsHash-and (DnsProxyHash)-ceq $p.dnsProxyHash)
}
function OwnedRootTree([string]$directory){
 $d=SafePath $directory;$queue=[Collections.Generic.Queue[string]]::new();$queue.Enqueue($d);$names=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase);[long]$bytes=0;[int]$files=0;[int]$dirs=0
 while($queue.Count){$parent=$queue.Dequeue();$dirs++;Must ($dirs-le 128) 'bounded owned directory count';foreach($member in Get-ChildItem -LiteralPath $parent -Force){
  Must (!(($member.Attributes-band [IO.FileAttributes]::ReparsePoint))) 'no reparse in owned root';$null=Child $member.FullName $d
  $relative=[IO.Path]::GetRelativePath($d,$member.FullName).Replace([IO.Path]::DirectorySeparatorChar,[char]'/');Must ($relative-cmatch '^[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)*$'-and !(@($relative.Split('/')|Where-Object {$_-in @('.','..')-or $_.EndsWith('.')-or $_-imatch '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)'}).Count)-and $names.Add($relative)) 'exact regular unique owned path'
  if($member.PSIsContainer){$queue.Enqueue($member.FullName);continue};$files++;$bytes+=$member.Length;Must ($files-le 500-and $bytes-le 268435456) 'bounded owned file tree'
 }}
 return [ordered]@{files=$files;bytes=$bytes;directories=$dirs}
}
if($Mode-ceq 'Guardian'){$p=ExactPlan $PlanPath $PlanSha;Guardian $p $PlanSha;return}
# This admission and exact task-root binding happens before any mutation, inside one GitHub disposable runner only.
$workspace=SafePath $env:GITHUB_WORKSPACE;$temp=SafePath $env:RUNNER_TEMP;$head=RequireHosted $workspace $temp;$sid=ExactAdmin;NoIPv6Bypass
Must ($OrdinaryAppPath-ceq 'windows/artifacts/x64/Weave.Windows.exe'-and [Net.Sockets.Socket]::OSSupportsIPv6) 'exact original affected app and OS IPv6 required'
$qa=Child (Join-Path $workspace 'windows/tests/NativeBatch273QA') $workspace;$original=Child (Join-Path $qa 'Invoke-NativeBatch278Core.ps1') $qa
$out=Child (Join-Path $workspace 'windows/artifacts/ipv6-seed-QA') $workspace;Must (!(Test-Path -LiteralPath $out)) 'fresh seed proof directory required';New-Item -ItemType Directory -Path $out|Out-Null
$defaults=DefaultSnapshot;$dns=DnsProxyHash;$eligible=ManagedEligibleCount
Write-NewJson (Join-Path $out 'admission.json') ([ordered]@{schema='weave-owned-ipv6-seed-admission-v1';head=$head;run=$env:GITHUB_RUN_ID;osSupportsIpv6=$true;eligibleBefore=$eligible;ipv4Defaults=$defaults.ipv4;ipv6Defaults=$defaults.ipv6;productParent=$Parent;sourceBound=$true;noIpv6Bypass=$true})
if($eligible-gt 0){
 $originalPassed=$false
 try{& $original -OrdinaryAppPath $OrdinaryAppPath;$originalPassed=$true}
 finally{Write-NewJson (Join-Path $out 'final.json') ([ordered]@{schema='weave-owned-ipv6-seed-final-v1';mode='existing';seedApplied=$false;eligibleBefore=$eligible;originalPassed=$originalPassed;defaultRestored=(DefaultSnapshot).hash-ceq $defaults.hash;physicalDnsProxyRestored=(DnsProxyHash)-ceq $dns;head=$head;run=$env:GITHUB_RUN_ID;noIpv6Bypass=$true})}
 Must ($originalPassed-and (DefaultSnapshot).hash-ceq $defaults.hash-and (DnsProxyHash)-ceq $dns) 'original affected/physical baseline HOLD';return
}
Check-NoOverlap
$nonce=[Guid]::NewGuid().ToString('N');$root=Child (Join-Path $temp ('weave-ipv6-seed-'+$nonce)) $temp;Must (!(Test-Path -LiteralPath $root)) 'fresh seed root required';New-Item -ItemType Directory -Path $root|Out-Null
$source=Child (Join-Path $root 'guardian.ps1') $root;$core=Child (Join-Path $root ('weave-seed-'+$nonce+'.exe')) $root;$session=Child (Join-Path $root 'session') $root;$config=Child (Join-Path $root 'seed.yaml') $root;$plan=Child (Join-Path $root 'plan.json') $root
$adapter='WeaveSeed'+$nonce.Substring(0,12);$pinned=Child (Join-Path $workspace 'windows/src/Weave.Windows/runtime/mihomo.exe') $workspace
Must ((HashFile $pinned)-ceq $CoreSha-and (Get-Item -LiteralPath $pinned).Length-eq 50132992) 'exact pinned Mihomo required';Copy-Item -LiteralPath $pinned -Destination $core;Copy-Item -LiteralPath $PSCommandPath -Destination $source;New-Item -ItemType Directory -Path $session|Out-Null
[IO.File]::WriteAllText($config,(ConfigText $adapter),[Text.UTF8Encoding]::new($false))
$pwsh=(Get-Process -Id $PID).Path;$user=[Security.Principal.WindowsIdentity]::GetCurrent().Name
$p=[ordered]@{schema='weave-owned-ipv6-seed-v1';repo=$Repo;ref=$Ref;parent=$Parent;head=$head;run=$env:GITHUB_RUN_ID;sid=$sid;user=$user;machine=$env:COMPUTERNAME;nonce=$nonce;root=$root;temp=$temp;workspace=$workspace;plan=$plan;source=$source;sourceSha=HashFile $source;core=$core;session=$session;config=$config;adapter=$adapter;v4=$SeedV4;v6=$SeedV6;pwsh=$pwsh;defaultsHash=$defaults.hash;dnsProxyHash=$dns;guardSeconds=$GuardSeconds;absoluteExpiryUtc=[DateTimeOffset]::UtcNow.AddMinutes(8).ToString('o');taskName=('WeaveIPv6SeedGuardian-'+$env:GITHUB_RUN_ID+'-'+$nonce)}
Must (@(SeedAdapter $p).Count-eq 0-and (HashFile $core)-ceq $CoreSha-and (HashFile $source)-ceq (HashFile $PSCommandPath)-and $null-eq (ExactTask $p 'none')) 'preexisting seed task/adapter or source drift';Write-NewJson $plan $p;$sha=HashFile $plan
$taskAdmitted=$false;$started=$false;$arm=$null;$ready=$null;$g=$null;$taskAbsent=$false;$originalPassed=$false
try{
 $action=New-ScheduledTaskAction -Execute $p.pwsh -Argument (GuardArgs $p $sha) -WorkingDirectory $root
 $principal=New-ScheduledTaskPrincipal -UserId $p.user -LogonType Interactive -RunLevel Highest
 $settings=New-ScheduledTaskSettingsSet -ExecutionTimeLimit (New-TimeSpan -Minutes 8) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
 Register-ScheduledTask -TaskName $p.taskName -TaskPath '\' -Action $action -Principal $principal -Settings $settings -ErrorAction Stop|Out-Null
 $null=ExactTask $p $sha (Join-Path $out 'task-binding.json');$taskAdmitted=$true;Start-ScheduledTask -TaskName $p.taskName -TaskPath '\' -ErrorAction Stop;$started=$true
 $arm=Wait-File (Join-Path $root 'armed.json') 15000;Must ((SameReceipt $arm $p $sha)-and $arm.sameUser-and $arm.guardianPid-ne $PID-and ([DateTimeOffset]::Parse($arm.deadlineUtc)-[DateTimeOffset]::Parse($arm.armedUtc)).TotalSeconds-eq $GuardSeconds) 'independent guardian arm required'
 $ready=Wait-File (Join-Path $root 'ready.json') 30000;Must ((SameReceipt $ready $p $sha)-and $ready.guardianPid-eq $arm.guardianPid-and $ready.freshAdapter-and $ready.configValidated-and $ready.preferred-and $ready.skipAsSource-and $ready.activeStoreOnly-and $ready.managedEligible-eq 1-and $ready.defaultStable-and $ready.physicalDnsProxyStable-and $ready.ipv4Prefix-eq 30-and $ready.ipv6Prefix-eq 128) 'actual guardian seed ready proof'
 $lease=@{guid=$ready.adapterGuid;index=$ready.adapterIndex};$x=ExactCore $p $arm.armedUtc;Must ($x-and $x.Id-eq $ready.corePid-and (CheckSeedAddress $p $lease)-and (ManagedEligibleCount)-eq 1-and (DefaultSnapshot).hash-ceq $defaults.hash-and (DnsProxyHash $lease.index)-ceq $dns-and [DateTimeOffset]::UtcNow.AddSeconds(300)-lt [DateTimeOffset]::Parse($arm.deadlineUtc)) 'actual independent parent seed/remaining lease proof'
 # The original 9 affected tests, their real IPv4/IPv6 packets, exact roster and existing controller remain byte-identical except immutable branch/workflow pins.
 & $original -OrdinaryAppPath $OrdinaryAppPath;$originalPassed=$true
}finally{
 if($taskAdmitted-and !$arm-and (Test-Path -LiteralPath (Join-Path $root 'armed.json'))){try{$late=Read-Json (Join-Path $root 'armed.json');if((SameReceipt $late $p $sha)-and $late.sameUser-and $late.guardianPid-ne $PID){$arm=$late}}catch{}}
 if($arm){try{Write-NewJson (Join-Path $root 'done.json') ([ordered]@{nonce=$p.nonce;planSha=$sha;originalPassed=$originalPassed;sourceBound=$true;utc=Utc})}catch{};try{$g=Wait-File (Join-Path $root 'guardian-final.json') 400000}catch{}}
 foreach($name in @('armed.json','ready.json','done.json','guardian-final.json','preferred-red.json')){if(Test-Path -LiteralPath (Join-Path $root $name)){Copy-Item -LiteralPath (Join-Path $root $name) -Destination (Join-Path $out $name)}}
 if($taskAdmitted){
  $sw=[Diagnostics.Stopwatch]::StartNew();do{$task=ExactTask $p $sha;if(!$task-or $task.State-ne 'Running'){break};Start-Sleep -Milliseconds 100}while($sw.ElapsedMilliseconds-lt 5000)
  $retire=(!$task-or $task.State-ne 'Running')-and (CanRetire $p $sha $arm $g)
  if($retire){if($task){Unregister-ScheduledTask -TaskName $p.taskName -TaskPath '\' -Confirm:$false -ErrorAction Stop};$taskAbsent=$null-eq (ExactTask $p $sha)}
 }
 $rootRetired=$false;$rootTree=$null
 if($taskAbsent-and (CanRetire $p $sha $arm $g)){try{$rootTree=OwnedRootTree $root;Must ((HashFile $plan)-ceq $sha-and (HashFile $source)-ceq $p.sourceSha-and (HashFile $core)-ceq $CoreSha) 'owned root immutable inputs';Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction Stop;$rootRetired=!(Test-Path -LiteralPath $root)}catch{}}
 $actualAbsent=@(SeedAdapter $p).Count-eq 0-and @(AllAddressRows 'ActiveStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0-and @(AllAddressRows 'PersistentStore'|Where-Object{(AddressEqual ([string]$_.IPAddress) $SeedV6)}).Count-eq 0
 $final=[ordered]@{schema='weave-owned-ipv6-seed-final-v1';mode='seeded';nonce=$nonce;planSha=$sha;head=$head;run=$env:GITHUB_RUN_ID;eligibleBefore=$eligible;seedApplied=[bool]$ready;originalPassed=$originalPassed;taskAbsent=$taskAbsent;rootRetired=$rootRetired;rootTree=$rootTree;coreAdapterAddressAbsent=($actualAbsent-and $null-eq (ExactCore $p $(if($arm){$arm.armedUtc}else{Utc})));defaultRestored=(DefaultSnapshot).hash-ceq $defaults.hash;physicalDnsProxyRestored=(DnsProxyHash)-ceq $dns;actualGuardianReady=[bool]$ready;actualGuardianFinal=[bool]$g;noIpv6Bypass=$true}
 Write-NewJson (Join-Path $out 'final.json') $final
}
Must ($originalPassed-and $taskAbsent-and $rootRetired-and $final.coreAdapterAddressAbsent-and $final.defaultRestored-and $final.physicalDnsProxyRestored-and $g-and (SameReceipt $g $p $sha)-and $g.ready-and $g.addressMutated-and $g.actualOriginalDone-and $g.originalPassed-and !$g.timedOut-and $g.streamsDrained-and !$g.errorHResult-and !$g.cleanupHResult) 'actual seed/original nine native tests/retirement HOLD'
