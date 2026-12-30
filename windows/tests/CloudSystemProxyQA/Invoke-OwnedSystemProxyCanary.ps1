param([Parameter(Mandatory)][string]$PublishDirectory,[Parameter(Mandatory)][string]$CorePath)
$ErrorActionPreference='Stop';$ProgressPreference='SilentlyContinue'
# Exact single-use hosted Windows only. No system/user device changes. The
# only account/ACL changes below are for one freshly generated local task
# identity and one new ProgramData directory on the disposable runner.
$Parent='6623131d779cbb663ff21cc5066606c47d0126f9';$Ref='refs/heads/windows/qa-279-cloud-systemproxy-1230-6623131-v7-root-cleanup'
$Repo='sundaysebasidian-byte/weave-client';$ExeName='Weave.Windows.Core.Tests.exe';$DllName='Weave.Windows.Core.Tests.dll'
function Must([bool]$Ok,[string]$Why){if(-not $Ok){throw [InvalidOperationException]::new($Why)}}
function Exact-Sid([string]$Value){
 if($Value -cnotmatch '^S-1-5-21-(0|[1-9][0-9]{0,9})-(0|[1-9][0-9]{0,9})-(0|[1-9][0-9]{0,9})-(0|[1-9][0-9]{0,9})$'){return $false}
 foreach($n in $Value.Substring(9).Split('-')){[uint32]$v=0;if(-not [uint32]::TryParse($n,[Globalization.NumberStyles]::None,[Globalization.CultureInfo]::InvariantCulture,[ref]$v)){return $false}}
 return $true
}
function Same-MachineSid([string]$One,[string]$Two){return (Exact-Sid $One) -and (Exact-Sid $Two) -and $One -cne $Two -and $One.Substring(0,$One.LastIndexOf('-')) -ceq $Two.Substring(0,$Two.LastIndexOf('-'))}
function Regular-Ancestors([string]$Path){
 for($d=[IO.DirectoryInfo]::new([IO.Path]::GetFullPath($Path));$null-ne$d;$d=$d.Parent){Must ($d.Exists -and -not ($d.Attributes -band [IO.FileAttributes]::ReparsePoint)) 'directory ancestry'}
}
function Hash-File([string]$Path,[long]$Cap,[bool]$AllowEmpty=$false){
 Regular-Ancestors ([IO.Path]::GetDirectoryName($Path));$f=[IO.FileInfo]::new($Path)
 Must ($f.Exists -and ($f.Length -gt 0 -or $AllowEmpty) -and $f.Length -le $Cap -and -not ($f.Attributes -band [IO.FileAttributes]::ReparsePoint)) 'regular bounded file'
 return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}
function Canonical-TaskRelative([string]$Relative,[char]$Separator=[IO.Path]::DirectorySeparatorChar){
 # .NET GetRelativePath returns the OS separator. Normalize the Windows
 # separator only; on Unix a literal backslash in a filename is not a
 # separator and must remain denied. Preserve closed regular relative names.
 Must ($Separator-in@([char]'/',[char]'\') -and -not[string]::IsNullOrWhiteSpace($Relative)) 'closed relative path input'
 $relative=if($Separator-eq[char]'\'){$Relative.Replace([char]'\',[char]'/')}else{$Relative}
 Must ($relative-cmatch'^[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*$') 'closed canonical relative member'
 foreach($part in $relative.Split('/')){
  Must ($part-cne'.' -and $part-cne'..' -and -not$part.EndsWith('.') -and
        $part-cnotmatch'^(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)') 'closed canonical regular path segment'
 }
 return $relative
}
function Regular-Tree([string]$Directory,[int]$MaxFiles=500,[long]$MaxBytes=268435456){
 Regular-Ancestors $Directory;$queue=[Collections.Generic.Queue[string]]::new();$queue.Enqueue($Directory);$out=[ordered]@{};[long]$bytes=0;[int]$dirs=0
 while($queue.Count){
  $parent=$queue.Dequeue();$dirs++;Must ($dirs -le 128) 'bounded directory count'
  foreach($member in Get-ChildItem -LiteralPath $parent -Force){
   Must (-not ($member.Attributes -band [IO.FileAttributes]::ReparsePoint)) 'no reparse task tree'
   if($member.PSIsContainer){$queue.Enqueue($member.FullName);continue}
   $relative=Canonical-TaskRelative ([IO.Path]::GetRelativePath($Directory,$member.FullName));Must (-not $out.Contains($relative)) 'closed unique member path'
   $bytes+=$member.Length;Must ($out.Count -lt $MaxFiles -and $bytes -le $MaxBytes) 'bounded file tree'
   $out[$relative]=[ordered]@{bytes=[long]$member.Length;sha256=(Hash-File $member.FullName $MaxBytes $true)}
  }
 }
 return $out
}
function Same-Tree($One,$Two){
 if($One.Count-ne$Two.Count){return $false}
 foreach($name in $One.Keys){if(-not $Two.Contains($name)-or$One[$name].bytes-ne$Two[$name].bytes-or$One[$name].sha256-cne$Two[$name].sha256){return $false}}
 return $true
}
function Exact-Json([string]$Path,[string[]]$Fields){
 $null=Hash-File $Path 65536;$raw=[IO.File]::ReadAllText($Path,[Text.UTF8Encoding]::new($false,$true));$doc=[System.Text.Json.JsonDocument]::Parse($raw)
 try {
  Must ($doc.RootElement.ValueKind -eq [System.Text.Json.JsonValueKind]::Object) 'flat typed receipt'
  $seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
  foreach($p in $doc.RootElement.EnumerateObject()){
   Must ($seen.Add($p.Name) -and $p.Value.ValueKind -in @([System.Text.Json.JsonValueKind]::String,[System.Text.Json.JsonValueKind]::Number,[System.Text.Json.JsonValueKind]::True,[System.Text.Json.JsonValueKind]::False)) 'unique scalar receipt fields'
  }
  Must ($seen.SetEquals($Fields)) 'exact typed receipt roster'
 }finally{$doc.Dispose()}
 return ($raw|ConvertFrom-Json -AsHashtable -Depth 12)
}
function Int-Value($Value){return ($Value -is [int] -or $Value -is [long])}
function True-Fields($Record,[string[]]$Yes,[string[]]$No){
 foreach($field in $Yes){if($Record[$field] -isnot [bool] -or -not $Record[$field]){return $false}}
 foreach($field in $No){if($Record[$field] -isnot [bool] -or $Record[$field]){return $false}}
 return $true
}
function Same-ProcessReceipt($Receipt,[string]$PidKey,[string]$TicksKey,$Process,[string]$Nonce){
 return $Receipt.nonce -is [string] -and $Receipt.nonce -ceq $Nonce -and (Int-Value $Receipt[$PidKey]) -and (Int-Value $Receipt[$TicksKey]) -and $Receipt[$PidKey] -eq $Process.Id -and $Receipt[$TicksKey] -eq $Process.CreationTicks
}
function Worker-Measurements($r){
 foreach($k in @('directBeforeHttp','proxyHttp','afterDirectHttp')){
  if(-not(Int-Value $r[$k])-or$r[$k]-ne200){return $false}
 }
 foreach($k in @('directBeforeMs','proxyMs','afterDirectMs')){
  if(-not(Int-Value $r[$k])-or$r[$k]-lt0-or$r[$k]-gt30000){return $false}
 }
 return $true
}
function Manager-Measurements($r){
 foreach($k in @('relaySent','relayReceived','coreUploadDelta','coreDownloadDelta')){
  if(-not(Int-Value $r[$k])-or$r[$k]-le0-or$r[$k]-gt1048576){return $false}
 }
 return $r.relaySent-eq$r.coreUploadDelta -and $r.relayReceived-eq$r.coreDownloadDelta
}
function Can-Retire([bool]$AllExited,[bool]$BackupAbsent,[bool]$AckSeen,[bool]$EnabledSeen,[bool]$GuardianCleanup){
 return $AllExited -and $BackupAbsent -and $(if($AckSeen-or$EnabledSeen){$GuardianCleanup}else{$true})
}
function New-SafeDirectory([string]$Path,[string]$Role,[Security.Principal.SecurityIdentifier]$Runner,[Security.Principal.SecurityIdentifier]$Test){
 Must ($Role -cin @('root','bin','control','data') -and -not (Test-Path -LiteralPath $Path)) 'fresh exact task ACL path'
 $ds=[Security.AccessControl.DirectorySecurity]::new();$ds.SetOwner($Runner);$ds.SetAccessRuleProtection($true,$false)
 $sys=[Security.Principal.SecurityIdentifier]::new('S-1-5-18');$inherit=[Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit';$none=[Security.AccessControl.PropagationFlags]::None
 $allow=[Security.AccessControl.AccessControlType]::Allow
 foreach($id in @($Runner,$sys)){$ds.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($id,[Security.AccessControl.FileSystemRights]::FullControl,$inherit,$none,$allow))}
 $tr=if($Role-ceq'data'){[Security.AccessControl.FileSystemRights]::Modify}else{[Security.AccessControl.FileSystemRights]::ReadAndExecute}
 $ti=if($Role-ceq'root'){[Security.AccessControl.InheritanceFlags]::None}else{$inherit}
 $ds.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($Test,$tr,$ti,$none,$allow))
 $null=[IO.FileSystemAclExtensions]::Create([IO.DirectoryInfo]::new($Path),$ds)
 if($Role-ceq'root'){$script:rootCreated=$true}
 $acl=Get-Acl -LiteralPath $Path;Must $acl.AreAccessRulesProtected 'actual protected task-only ACL'
 $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]));Must ($rules.Count-eq3) 'actual only three scoped principals'
 foreach($id in @($Runner,$sys,$Test)){
  $r=@($rules|Where-Object{$_.IdentityReference.Value-ceq$id.Value})
  Must ($r.Count-eq1 -and -not $r[0].IsInherited -and $r[0].AccessControlType-eq$allow) 'actual ACL exact principal'
  if($id.Value-ceq$Test.Value){
   $expect=[int]($tr -bor [Security.AccessControl.FileSystemRights]::Synchronize)
   Must (([int]$r[0].FileSystemRights -eq $expect -or [int]$r[0].FileSystemRights-eq[int]$tr) -and $r[0].InheritanceFlags-eq$ti -and $r[0].PropagationFlags-eq$none) 'actual limited test-only rights'
  }else{Must ($r[0].FileSystemRights-eq[Security.AccessControl.FileSystemRights]::FullControl -and $r[0].InheritanceFlags-eq$inherit) 'actual only control identities own full task rights'}
 }
}
function New-EphemeralSecret {
 $secret=[Security.SecureString]::new();$raw=[Security.Cryptography.RandomNumberGenerator]::GetBytes(40);$set='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'
 try{foreach($c in 'aA1!'.ToCharArray()){$secret.AppendChar($c)};foreach($v in $raw){$secret.AppendChar($set[$v%$set.Length])};$secret.MakeReadOnly();return $secret}
 finally{[Array]::Clear($raw,0,$raw.Length)}
}
function Exact-SystemProgramData([string]$Known,[string]$SystemValue,[string]$Root,[string]$Nonce){
 # .NET v10 Environment.GetFolderPath(CommonApplicationData) uses the
 # ProgramData Known Folder, falling back to only the ProgramData environment
 # variable if SHGetKnownFolderPath fails. The child previously scrubbed it.
 # Never import an arbitrary environment path: both parent identities must
 # independently agree, and the exact generated task root must match.
 Must ($Nonce-cmatch'^[0-9a-f]{32}$' -and -not[string]::IsNullOrWhiteSpace($Known) -and -not[string]::IsNullOrWhiteSpace($SystemValue) -and
  [IO.Path]::IsPathFullyQualified($Known) -and [IO.Path]::IsPathFullyQualified($SystemValue) -and [IO.Path]::IsPathFullyQualified($Root)) 'exact system ProgramData inputs'
 $a=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($Known));$b=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($SystemValue))
 Must ([string]::Equals($a,$b,[StringComparison]::OrdinalIgnoreCase) -and [string]::Equals([IO.Path]::GetFullPath($Root),[IO.Path]::Combine($a,('WeaveProxyQA-'+$Nonce)),[StringComparison]::OrdinalIgnoreCase)) 'exact system ProgramData/task root mismatch'
 Regular-Ancestors $a;return $a
}
function New-ChildStartInfo([string]$Role,[string]$Exe,[string]$Root,[string]$Nonce,[string]$TestSid,[string]$RunnerSid,[string]$ExeHash,[string]$ManagedHash,[string]$Name,[Security.SecureString]$Secret) {
 Must ($Role -cin @('manager','guardian','worker')) 'closed role'
 $psi=[Diagnostics.ProcessStartInfo]::new();$psi.FileName=$Exe;$psi.WorkingDirectory=[IO.Path]::GetDirectoryName($Exe);$psi.UseShellExecute=$false;$psi.CreateNoWindow=$true;$psi.RedirectStandardOutput=$true;$psi.RedirectStandardError=$true
 foreach($a in @($Role,$Root,$Nonce,$TestSid,$RunnerSid,$ExeHash)){$psi.ArgumentList.Add($a)}
 $psi.Environment.Clear() # never inherit runner tokens, git creds or CI secrets
 $programData=Exact-SystemProgramData ([Environment]::GetFolderPath([Environment+SpecialFolder]::CommonApplicationData)) ([Environment]::GetEnvironmentVariable('ProgramData')) $Root $Nonce
 $whitelist=[ordered]@{SystemRoot=$env:SystemRoot;WINDIR=$env:WINDIR;ProgramData=$programData;PATH=(Join-Path $env:SystemRoot 'System32');TEMP=(Join-Path $Root 'data/temp');TMP=(Join-Path $Root 'data/temp');GITHUB_ACTIONS='true';RUNNER_OS='Windows';GITHUB_REPOSITORY=$Repo;GITHUB_REF=$Ref;GITHUB_EVENT_NAME='push';GITHUB_RUN_ATTEMPT='1';WEAVE_CLOUD_SYSTEM_PROXY='1';WEAVE_SYSTEM_PROXY_MANAGED_SHA256=$ManagedHash}
 foreach($k in $whitelist.Keys){Must (-not [string]::IsNullOrWhiteSpace([string]$whitelist[$k])) 'exact necessary environment';$psi.Environment[$k]=[string]$whitelist[$k]}
 if($Role-ceq'manager'){$psi.Environment['GITHUB_WORKSPACE']=$env:GITHUB_WORKSPACE;$psi.Environment['WEAVE_TEST_CORE']=$CorePath}
 else{$psi.Domain=$env:COMPUTERNAME;$psi.UserName=$Name;$psi.Password=$Secret;$psi.LoadUserProfile=$true}
 return $psi
}
function Start-OwnedChild($psi,[string]$Sid,[string]$Exe,[string]$Role){
 $p=[Diagnostics.Process]::Start($psi);Must ($null-ne$p) 'actual child started'
 $script:children[$Role]=[ordered]@{Process=$p;Id=$p.Id;CreationTicks=[long]0;OwnerVerified=$false;Stdout=$null;Stderr=$null}
 $state=$script:children[$Role];$state.Stdout=[WeaveProxyBoundedOutput]::DrainAsync($p.StandardOutput);$state.Stderr=[WeaveProxyBoundedOutput]::DrainAsync($p.StandardError);$state.CreationTicks=$p.StartTime.ToUniversalTime().Ticks
 $native=@(Get-CimInstance -ClassName Win32_Process -Filter ("ProcessId="+$p.Id))
 Must ($native.Count-eq1 -and $native[0].ExecutablePath -is [string] -and [IO.Path]::GetFullPath($native[0].ExecutablePath) -ieq $Exe -and -not $p.HasExited) 'actual exact live executable identity'
 $own=Invoke-CimMethod -InputObject $native[0] -MethodName GetOwnerSid
 Must ($own.ReturnValue-eq0 -and $own.Sid-ceq$Sid -and -not $p.HasExited) 'actual exact tested process owner'
 $state.OwnerVerified=$true
 return $state
}
function Wait-OwnedReceipt([string]$Path,$Process,[int]$Seconds){
 $clock=[Diagnostics.Stopwatch]::StartNew()
 do{if(Test-Path -LiteralPath $Path -PathType Leaf){return};Must (-not $Process.HasExited) 'owner exited without required receipt';Start-Sleep -Milliseconds 100}while($clock.Elapsed.TotalSeconds-lt$Seconds)
 throw 'bounded owned receipt deadline'
}
function Await-Children($States,[int]$Seconds){
 $clock=[Diagnostics.Stopwatch]::StartNew()
 do{
  $all=$true;foreach($c in $States.Values){if(-not $c.Process.HasExited){$all=$false}}
  if($all){return $true};Start-Sleep -Milliseconds 100
 }while($clock.Elapsed.TotalSeconds-lt$Seconds)
 return $false
}
# Only pinned own child stdout/stderr is drained. Capture cap is fixed,
# continued draining avoids child blockage; arbitrary lines never printed.
function Install-BoundedCapture {
 Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Text;
using System.Threading.Tasks;
public sealed class WeaveProxyBoundedOutput {
 public string Text {get;}
 public bool Overflow {get;}
 public long Count {get;}
 private WeaveProxyBoundedOutput(string text,bool overflow,long count){Text=text;Overflow=overflow;Count=count;}
 public static async Task<WeaveProxyBoundedOutput> DrainAsync(StreamReader r) {
  const int cap=16384;var b=new char[1024];var s=new StringBuilder();long count=0;
  while(true){int n=await r.ReadAsync(b.AsMemory()).ConfigureAwait(false);if(n==0)break;
   count=checked(count+n);int keep=Math.Min(n,Math.Max(0,cap-s.Length));if(keep>0)s.Append(b,0,keep);
  }
  return new WeaveProxyBoundedOutput(s.ToString(),count>cap,count);
 }
}
'@
}
function Closed-ManagerOutput([string]$Payload){
 $doc=[System.Text.Json.JsonDocument]::Parse($Payload)
 $bools=@('baselineDirect','during','after','control','authed','remote','traffic','stopped','closed','cleaned','workerOk','guardianOk','coreCreated','mixedAllocated','cleanupProven','normal')
 $ints=@('sent','received','upDelta','downDelta');$out=[ordered]@{}
 try{
  Must ($doc.RootElement.ValueKind-eq[System.Text.Json.JsonValueKind]::Object) 'closed child manager output'
  foreach($k in $doc.RootElement.EnumerateObject()){
   Must (-not $out.Contains($k.Name) -and $k.Name -cin ($bools+$ints)) 'closed unique child manager field'
   if($k.Name -cin $bools){Must ($k.Value.ValueKind-in @([System.Text.Json.JsonValueKind]::True,[System.Text.Json.JsonValueKind]::False)) 'actual child Boolean';$out[$k.Name]=$k.Value.GetBoolean()}
   else{[long]$value=0;Must ($k.Value.TryGetInt64([ref]$value) -and $value-ge0 -and $value-le1048576) 'actual bounded child count';$out[$k.Name]=$value}
  }
  Must ($out.Count-eq($bools.Count+$ints.Count)) 'exact child manager roster'
 }finally{$doc.Dispose()}
 return $out
}
function Closed-RoleFailureState([string]$Role,[string]$Payload){
 Must ($Role-cin@('worker','guardian') -and $Payload.Length-le2048) 'bounded exact RED child state'
 $bools=if($Role-ceq'worker'){@('handshake','before','proxied','via','after','restored','backupGone','normal','other','mutationAdmitted','userInteractive')}else{@('ack','challenge','workerExited','emergency','restored','backupGone','cleanup','userInteractive')}
 $numbers=if($Role-ceq'worker'){@('probeStatus','probeFlags','probeElapsedMs')}else{@()}
 $nullableBools=if($Role-ceq'worker'){@('sessionZero','directEnableSame','directServerSame','directOverrideSame','directPacSame','directGuardianLive','warmEnableSame','warmServerSame','warmOverrideSame','warmPacSame')}else{@('sessionZero')}
 $doc=[System.Text.Json.JsonDocument]::Parse($Payload)
 $out=[ordered]@{}
 try{
  Must ($doc.RootElement.ValueKind-eq[System.Text.Json.JsonValueKind]::Object) 'actual RED state object'
  foreach($k in $doc.RootElement.EnumerateObject()){
   Must (-not $out.Contains($k.Name) -and $k.Name -cin ($bools+$numbers+$nullableBools)) 'exact RED state field'
   if($k.Name-cin$bools){Must ($k.Value.ValueKind-in@([System.Text.Json.JsonValueKind]::True,[System.Text.Json.JsonValueKind]::False)) 'actual typed failure Boolean';$out[$k.Name]=$k.Value.GetBoolean()}
   elseif($k.Name-cin$nullableBools){
    Must ($k.Value.ValueKind-in@([System.Text.Json.JsonValueKind]::True,[System.Text.Json.JsonValueKind]::False,[System.Text.Json.JsonValueKind]::Null)) 'actual nullable service-context bit'
    $out[$k.Name]=if($k.Value.ValueKind-eq[System.Text.Json.JsonValueKind]::Null){$null}else{$k.Value.GetBoolean()}
   }else{
    if($k.Value.ValueKind-eq[System.Text.Json.JsonValueKind]::Null){$out[$k.Name]=$null}
    else {[long]$v=0;Must ($k.Value.TryGetInt64([ref]$v)-and $v-ge0-and $v-le4294967295) 'bounded numeric native observation';$out[$k.Name]=$v}
   }
  }
  Must ($out.Count-eq($bools.Count+$numbers.Count+$nullableBools.Count)) 'exact complete typed RED state roster'
  if($Role-ceq'worker'){
   $present=@($numbers|Where-Object {$null-ne$out[$_]})
   Must ($present.Count-in@(0,3)) 'actual native result fields all captured together or absent'
   if($present.Count){Must ($out.probeStatus-le999-and$out.probeElapsedMs-le180000) 'actual bounded HTTP status and elapsed observation'}
   $comparison=@($nullableBools|Where-Object {$_-clike'direct*' -and $null-ne$out[$_]});Must ($comparison.Count-in@(0,5)) 'actual post-arm exact four-field and guardian comparison all present or absent';$warmComparison=@($nullableBools|Where-Object {$_-clike'warm*' -and $null-ne$out[$_]});Must ($warmComparison.Count-in@(0,4)) 'actual initial-to-warmed four-field equality all present or absent'
  }
 }finally{$doc.Dispose()}
 return $out
}
function Child-Evidence([string]$Role,$State){
 $out=[ordered]@{role=$Role;ownerVerified=$State.OwnerVerified;exited=$false;exitCode=$null;captureComplete=$false;overflow=$false;unknownLines=0;stderrChars=0;stages=@();denied=$null;red=@();manager=$null}
 if(-not $State.OwnerVerified-or-not $State.Process.HasExited){return $out};$out.exited=$true;$out.exitCode=$State.Process.ExitCode
 try{
  $both=[Threading.Tasks.Task]::WhenAll([Threading.Tasks.Task[]]@($State.Stdout,$State.Stderr))
  if(-not $both.Wait(1500)){return $out}
  $std=$State.Stdout.GetAwaiter().GetResult();$err=$State.Stderr.GetAwaiter().GetResult()
  $out.overflow=$std.Overflow-or$err.Overflow;$out.stderrChars=[Math]::Min(16385,$err.Count)
  if($out.overflow){return $out}
  $basePhases=@('arguments','basic','directory','managed-path','managed-hash','identity','dispatch','terminal')
  $directoryRed=@('directory-platform','directory-root-normalize','directory-knownfolder','directory-knownfolder-empty','directory-knownfolder-relative','directory-root-mismatch','directory-root-ancestry','directory-root-missing','directory-root-reparse','directory-control-ancestry','directory-control-missing','directory-control-reparse','directory-data-ancestry','directory-data-missing','directory-data-reparse','directory-bin-ancestry','directory-bin-missing','directory-bin-reparse','directory-exe-path','directory-exe-ancestry','directory-exe-ancestor-missing','directory-exe-ancestor-reparse','directory-exe-file','directory-exe-file-missing','directory-exe-file-reparse','directory-exe-file-size')
  $managerPhases=@('core-admission','fixture-listeners','control-baseline','direct-baseline','config-build','config-validate','core-start','core-counters','manager-ready','guardian-arm','worker-lease','guardian-ack','worker-enabled','control-during','relay-transit','worker-final','guardian-final','relay-counters','core-stop','core-closed','control-after','core-cleanup','manager-final')
  $phases=$basePhases;if($Role-ceq'manager'){$phases+=$managerPhases}
  $roleRed=if($Role-ceq'worker'){@('worker-prewarm-before','worker-prewarm-direct','worker-prewarm-baseline','worker-prewarm-write','worker-prewarm-manager','warm-platform','warm-session','warm-timeout','warm-fixed-url','warm-status','warm-media','warm-body','warm-read','warm-flags','warm-validate','warm-response-status','warm-response-media','warm-response-flags-unknown','warm-response-proxy-mismatch','warm-dns-answer','worker-ack','worker-ack-proof','worker-after-probe','worker-applied-state','worker-baseline','worker-challenge','worker-clean-profile','worker-direct-gate','worker-direct-probe','worker-enabled-write','worker-final-state','worker-guardian-arm','worker-guardian-dpapi','worker-guardian-handle','worker-lease','worker-lease-write','worker-manager-permit','worker-manager-proof','worker-manager-ready','worker-normal-recover','worker-normal-restored','worker-permit-proof','worker-proxy-enable','worker-proxy-gate','worker-proxy-probe','worker-receipt','worker-recovery','after-body','after-dns-answer','after-fixed-url','after-flags','after-media','after-platform','after-read','after-response-flags-unknown','after-response-media','after-response-proxy-mismatch','after-response-status','after-session','after-status','after-timeout','after-validate','direct-body','direct-dns-answer','direct-fixed-url','direct-flags','direct-media','direct-platform','direct-read','direct-response-flags-unknown','direct-response-media','direct-response-proxy-mismatch','direct-response-status','direct-session','direct-status','direct-timeout','direct-validate','proxy-body','proxy-dns-answer','proxy-fixed-url','proxy-flags','proxy-media','proxy-platform','proxy-read','proxy-response-flags-unknown','proxy-response-media','proxy-response-proxy-mismatch','proxy-response-status','proxy-session','proxy-status','proxy-timeout','proxy-validate')}elseif($Role-ceq'guardian'){@('guardian-prewarm','guardian-ack-write','guardian-arm-write','guardian-baseline','guardian-challenge','guardian-clean-profile','guardian-normal-recover','guardian-normal-restored','guardian-receipt','guardian-recovery','guardian-worker-dpapi','guardian-worker-exit','guardian-worker-handle','guardian-worker-lease','guardian-worker-wait')}else{@()}
  $nativeRed=[Collections.Generic.List[object]]::new();$failureState=$null
  $stages=[Collections.Generic.List[string]]::new();$red=[Collections.Generic.List[object]]::new()
  $reader=[IO.StringReader]::new($std.Text)
  try{while($null-ne($line=$reader.ReadLine())){
   if($line.Length-eq0){continue}
   if($line -cmatch '^SYSTEM_PROXY_CHILD_(STAGE|DENIED|RED) (manager|guardian|worker) ([a-z-]{1,32})(?: (-?[0-9]{1,10}))?$' -and $Matches[2]-ceq$Role -and ($Matches[3]-cin$phases -or ($Matches[1]-ceq'RED' -and $Matches[3]-cin($directoryRed+$roleRed)))){
    $kind=$Matches[1];$phase=$Matches[3];$hr=$Matches[4]
    if($kind-ceq'STAGE' -and -not $hr -and -not $stages.Contains($phase) -and $stages.Count-lt40){$stages.Add($phase);continue}
    if($kind-ceq'DENIED' -and -not $hr -and $null-eq$out.denied){$out.denied=$phase;continue}
    [int]$code=0
    if($kind-ceq'RED' -and $hr -and [int]::TryParse($hr,[ref]$code) -and $red.Count-lt4){$red.Add([ordered]@{phase=$phase;hresult=$code});continue}
   }
   if($Role-cin@('worker','guardian')-and $line-cmatch'^SYSTEM_PROXY_NATIVE_RED (guardian|worker) ([a-z-]{1,32}) ([0-9]{1,10})$' -and $Matches[1]-ceq$Role -and $Matches[2]-cin$roleRed){
    $phase=$Matches[2];[int]$code=0
    if([int]::TryParse($Matches[3],[ref]$code)-and $code-ge0 -and $nativeRed.Count-lt4 -and @($red|Where-Object {$_.phase-ceq$phase}).Count-eq1 -and @($nativeRed|Where-Object {$_.phase-ceq$phase}).Count-eq0){$nativeRed.Add([ordered]@{phase=$phase;code=$code});continue}
   }
   if($Role-cin@('worker','guardian') -and $null-eq$failureState){
    $prefix='SYSTEM_PROXY_FAILURE_STATE '+$Role+' '
    if($line.StartsWith($prefix,[StringComparison]::Ordinal)){
     try{$failureState=Closed-RoleFailureState $Role $line.Substring($prefix.Length);continue}catch{}
    }
   }
   if($Role-ceq'manager' -and $line.StartsWith('SYSTEM_PROXY_MANAGER ',[StringComparison]::Ordinal) -and $null-eq$out.manager){
    try{$out.manager=Closed-ManagerOutput $line.Substring(21);continue}catch{}
   }
   # Only generic count. Never echo unknown or stderr text.
   $out.unknownLines++;if($out.unknownLines-ge128){break}
  }
  }finally{$reader.Dispose()}
  $out.stages=@($stages.ToArray());$out.red=@($red.ToArray());if($nativeRed.Count){$out.nativeRed=@($nativeRed.ToArray())};if($null-ne$failureState){$out.failureState=$failureState};$out.captureComplete=$true
 }catch{}
 return $out
}
function Complete-ChildEvidence([string]$Role,$E){
 $base=@('arguments','basic','directory','managed-path','managed-hash','identity','dispatch')
 $manager=@('core-admission','fixture-listeners','control-baseline','direct-baseline','config-build','config-validate','core-start','core-counters','manager-ready','guardian-arm','worker-lease','guardian-ack','worker-enabled','control-during','relay-transit','worker-final','guardian-final','relay-counters','core-stop','core-closed','control-after','core-cleanup')
 $want=$base;if($Role-ceq'manager'){$want+=$manager};$want+=@('terminal')
 if($E.role-cne$Role -or -not$E.ownerVerified -or -not$E.exited -or $E.exitCode-ne0 -or -not$E.captureComplete -or $E.overflow -or $E.unknownLines-ne0 -or $E.stderrChars-ne0 -or $null-ne$E.denied -or $E.red.Count-ne0 -or $E.Contains("nativeRed") -or $E.Contains("failureState") -or $E.stages.Count-ne$want.Count){return $false}
 for($i=0;$i-lt$want.Count;$i++){if($E.stages[$i]-cne$want[$i]){return $false}}
 if($Role-cne'manager'){return $null-eq$E.manager}
 $m=$E.manager
 return $null-ne$m -and (True-Fields $m @('baselineDirect','during','after','control','authed','remote','traffic','stopped','closed','cleaned','workerOk','guardianOk','coreCreated','mixedAllocated','cleanupProven','normal') @()) -and
  (Int-Value $m.sent) -and (Int-Value $m.received) -and $m.sent-gt0 -and $m.received-gt0 -and $m.sent-eq$m.upDelta -and $m.received-eq$m.downDelta
}
# Entry preflight before account, ACL, process or network mutation.
Must ($IsWindows -and [Environment]::Is64BitProcess -and $env:GITHUB_ACTIONS-ceq'true' -and $env:RUNNER_OS-ceq'Windows' -and $env:GITHUB_REPOSITORY-ceq$Repo -and $env:GITHUB_REF-ceq$Ref -and $env:GITHUB_EVENT_NAME-ceq'push' -and $env:GITHUB_RUN_ATTEMPT-ceq'1' -and $env:WEAVE_CLOUD_SYSTEM_PROXY-ceq'1') 'only exact hosted invocation'
$event=Get-Content -LiteralPath $env:GITHUB_EVENT_PATH -Raw|ConvertFrom-Json
Must ($event.before-ceq$Parent -and $event.after-ceq$env:GITHUB_SHA -and $event.ref-ceq$Ref -and $event.created-is[bool] -and -not $event.created -and $event.deleted-is[bool] -and -not $event.deleted -and $event.forced-is[bool] -and -not $event.forced) 'exact nonforce single push'
Must ((git rev-parse HEAD)-ceq$env:GITHUB_SHA -and (git rev-parse HEAD^)-ceq$Parent -and $LASTEXITCODE-eq0) 'exact hosted head'
$identity=[Security.Principal.WindowsIdentity]::GetCurrent();$runner=$identity.User;Must ($null-ne$runner -and (Exact-Sid $runner.Value) -and ([Security.Principal.WindowsPrincipal]::new($identity)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'actual local privileged disposable fixture manager only'
$managerUser=Get-LocalUser -SID $runner -ErrorAction Stop;Must ($managerUser.Enabled) 'actual existing local runner principal'
$publish=[IO.Path]::GetFullPath($PublishDirectory);$expectedPublish=Join-Path $env:RUNNER_TEMP 'weave-system-proxy-publish'
Must ($publish-ieq[IO.Path]::GetFullPath($expectedPublish)) 'exact generated publish folder'
$core=[IO.Path]::GetFullPath($CorePath);$wantCore=Join-Path $env:GITHUB_WORKSPACE 'windows/src/Weave.Windows/runtime/mihomo.exe'
Must ($core-ieq[IO.Path]::GetFullPath($wantCore) -and (Hash-File $core 50132992)-ceq'cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6' -and [IO.FileInfo]::new($core).Length-eq50132992) 'exact public pinned product core'
$src=Regular-Tree $publish;Must ($src.Contains($ExeName) -and $src.Contains($DllName) -and $src.Count -ge 20) 'actual self-contained build file roster'
$nonce=[Guid]::NewGuid().ToString('N');$name='WV'+$nonce.Substring(0,12)
$base=[Environment]::GetFolderPath([Environment+SpecialFolder]::CommonApplicationData);Regular-Ancestors $base
$root=Join-Path $base ('WeaveProxyQA-'+$nonce)
$null=Exact-SystemProgramData $base ([Environment]::GetEnvironmentVariable('ProgramData')) $root $nonce
Must (-not (Test-Path -LiteralPath $root) -and $null-eq(Get-LocalUser -Name $name -ErrorAction SilentlyContinue)) 'one unique task root/account only'
Install-BoundedCapture
$secure=$null;$account=$null;$testSid=$null;$rootCreated=$false;$script:children=[ordered]@{};$phase='account';$failure=$null
$rootCleanup=[ordered]@{phase='not-admitted';pathExact=$false;regularTree=$false;fileCount=$null;removalAttempted=$false;retired=$false}
$final=[ordered]@{schema='weave-cloud-system-proxy-v1';hostedOnly=$true;oneAccount=$false;nonAdmin=$false;taskAcl=$false;exactBuild=$false;managerOwner=$false;guardianOwner=$false;workerOwner=$false;normalWorker=$false;normalGuardian=$false;normalManager=$false;managerCleanup=$false;allExited=$false;backupAbsent=$false;accountRetired=$false;profileRetired=$false;rootRetired=$false;http=$null;wininetMilliseconds=$null;relayBytes=$null;coreDeltaBytes=$null;runnerDirect=$null;runnerNetworkUnchanged=$false;phase='account';error=$null;complete=$false}
try {
 $secure=New-EphemeralSecret
 $account=New-LocalUser -Name $name -Password $secure -AccountExpires ([DateTime]::Now.AddMinutes(8)) -UserMayNotChangePassword -Description 'Disposable isolated Weave QA fixture'
 $testSid=$account.SID;Must ($account.Enabled -and (Same-MachineSid $testSid.Value $runner.Value) -and $account.Name-ceq$name -and $null-ne$account.AccountExpires) 'exact newly created local test identity';$final.oneAccount=$true
 $users=Get-LocalGroup -SID ([Security.Principal.SecurityIdentifier]::new('S-1-5-32-545'));$admins=Get-LocalGroup -SID ([Security.Principal.SecurityIdentifier]::new('S-1-5-32-544'))
 $members=@(Get-LocalGroupMember -Group $users);if(-not ($members|Where-Object{$_.SID.Value-ceq$testSid.Value})){Add-LocalGroupMember -Group $users -Member $account}
 Must (@(Get-LocalGroupMember -Group $users|Where-Object{$_.SID.Value-ceq$testSid.Value}).Count-eq1 -and @(Get-LocalGroupMember -Group $admins|Where-Object{$_.SID.Value-ceq$testSid.Value}).Count-eq0) 'actual nonadmin only normal Users group'
 $final.nonAdmin=$true
 $phase='acl';New-SafeDirectory $root root $runner $testSid;$rootCreated=$true
 foreach($role in @('bin','control','data')){New-SafeDirectory (Join-Path $root $role) $role $runner $testSid}
 foreach($q in @('data/proxy-backup','data/temp')){[void][IO.Directory]::CreateDirectory((Join-Path $root $q))}
 $final.taskAcl=$true
 $phase='build';$bin=Join-Path $root 'bin'
 foreach($rel in $src.Keys){$dst=Join-Path $bin $rel;[void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($dst));[IO.File]::Copy((Join-Path $publish $rel),$dst,$false)}
 Must (Same-Tree $src (Regular-Tree $bin)) 'actual byte-identical compiled fixture';$final.exactBuild=$true
 $exe=Join-Path $bin $ExeName;$exeHash=$src[$ExeName].sha256;$managedHash=$src[$DllName].sha256
 $control=Join-Path $root 'control';$data=Join-Path $root 'data'
 $phase='worker';$psi=New-ChildStartInfo worker $exe $root $nonce $testSid.Value $runner.Value $exeHash $managedHash $name $secure
 $worker=Start-OwnedChild $psi $testSid.Value $exe worker;$final.workerOwner=$worker.OwnerVerified
 Wait-OwnedReceipt (Join-Path $data 'worker-prewarm.json') $worker.Process 35
 $warm=Exact-Json (Join-Path $data 'worker-prewarm.json') @('nonce','sid','baselineHash','workerPid','workerTicks','http','flags','elapsedMs','direct','beforeCompatible','afterCompatible','stableSamples','enableSame','serverSame','overrideSame','pacSame')
 Must ((Same-ProcessReceipt $warm workerPid workerTicks $worker $nonce) -and $warm.sid-ceq$testSid.Value -and $warm.baselineHash-cmatch'^[0-9a-f]{64}$' -and
     (Int-Value $warm.http) -and $warm.http-eq200 -and (Int-Value $warm.flags) -and $warm.flags-in@(0,64) -and
     (Int-Value $warm.elapsedMs) -and $warm.elapsedMs-ge0 -and $warm.elapsedMs-le30000 -and (Int-Value $warm.stableSamples) -and $warm.stableSamples-eq3 -and
     (True-Fields $warm @('direct','beforeCompatible','afterCompatible') @()) -and
     $warm.enableSame-is[bool] -and $warm.serverSame-is[bool] -and $warm.overrideSame-is[bool] -and $warm.pacSame-is[bool]) 'exact independent initial direct prewarm and actual stable clean task profile'
 $warmEvidence=[ordered]@{http=$warm.http;flags=$warm.flags;elapsedMs=$warm.elapsedMs;direct=$warm.direct;beforeCompatible=$warm.beforeCompatible;afterCompatible=$warm.afterCompatible;stableSamples=$warm.stableSamples;
     enableSame=$warm.enableSame;serverSame=$warm.serverSame;overrideSame=$warm.overrideSame;pacSame=$warm.pacSame}
 Write-Output ('SYSTEM_PROXY_PREWARM '+($warmEvidence|ConvertTo-Json -Compress))
 $phase='manager';$psi=New-ChildStartInfo manager $exe $root $nonce $testSid.Value $runner.Value $exeHash $managedHash $name $secure
 $manager=Start-OwnedChild $psi $runner.Value $exe manager;$final.managerOwner=$manager.OwnerVerified
 Wait-OwnedReceipt (Join-Path $control 'manager-ready.json') $manager.Process 35
 $ready=Exact-Json (Join-Path $control 'manager-ready.json') @('nonce','mixedPort')
 Must ($ready.nonce-ceq$nonce -and (Int-Value $ready.mixedPort) -and $ready.mixedPort-ge1 -and $ready.mixedPort-le65535) 'actual manager mixed ready'
 $phase='guardian';$psi=New-ChildStartInfo guardian $exe $root $nonce $testSid.Value $runner.Value $exeHash $managedHash $name $secure
 $guardian=Start-OwnedChild $psi $testSid.Value $exe guardian;$final.guardianOwner=$guardian.OwnerVerified
 Wait-OwnedReceipt (Join-Path $data 'guardian-arm.json') $guardian.Process 25
 $arm=Exact-Json (Join-Path $data 'guardian-arm.json') @('nonce','sid','baselineHash','challengeHash','guardianPid','guardianTicks')
 Must ((Same-ProcessReceipt $arm guardianPid guardianTicks $guardian $nonce) -and $arm.sid-ceq$testSid.Value -and $arm.baselineHash-cmatch'^[0-9a-f]{64}$' -and $arm.baselineHash-ceq$warm.baselineHash -and $arm.challengeHash-cmatch'^[0-9a-f]{64}$') 'actual independently started guardian identity'
 $secure.Dispose();$secure=$null
 Wait-OwnedReceipt (Join-Path $data 'worker-lease.json') $worker.Process 25
 $lease=Exact-Json (Join-Path $data 'worker-lease.json') @('nonce','sid','baselineHash','challengeHash','exeHash','pid','creationTicks','guardianChallengeVerified')
 Must ((Same-ProcessReceipt $lease pid creationTicks $worker $nonce) -and $lease.sid-ceq$testSid.Value -and $lease.baselineHash-ceq$arm.baselineHash -and $lease.exeHash-ceq$exeHash -and (True-Fields $lease @('guardianChallengeVerified') @())) 'actual started worker and DPAPI lease'
 $phase='native';Must (Await-Children $script:children 155) 'all independent exact handles terminal'
 $workerReceipt=Exact-Json (Join-Path $data 'worker-final.json') @('nonce','workerPid','workerTicks','guardianChallengeVerified','directBefore','proxyActual','actualViaProxy','afterDirect','baselineRestored','backupAbsent','normal','manualFieldsExact','directBeforeHttp','proxyHttp','afterDirectHttp','directBeforeMs','proxyMs','afterDirectMs')
 $guardianReceipt=Exact-Json (Join-Path $data 'guardian-final.json') @('nonce','ackSent','workerChallengeVerified','workerExited','emergencyKill','baselineRestored','backupAbsent','cleanupConfirmed')
 $managerReceipt=Exact-Json (Join-Path $control 'manager-final.json') @('nonce','baselineDirect','duringDirect','afterDirect','controlUnchanged','relayAuthenticated','relayExactDestination','trafficIncreased','coreStopped','mixedClosed','folderAbsent','workerVerified','guardianVerified','coreCreated','mixedAllocated','cleanupProven','normal','relaySent','relayReceived','coreUploadDelta','coreDownloadDelta')
 $final.normalWorker=(Same-ProcessReceipt $workerReceipt workerPid workerTicks $worker $nonce) -and $worker.Process.ExitCode-eq0 -and (True-Fields $workerReceipt @('guardianChallengeVerified','directBefore','proxyActual','actualViaProxy','afterDirect','baselineRestored','backupAbsent','normal','manualFieldsExact') @()) -and (Worker-Measurements $workerReceipt)
 $final.normalGuardian=$guardianReceipt.nonce-ceq$nonce -and $guardian.Process.ExitCode-eq0 -and (True-Fields $guardianReceipt @('ackSent','workerChallengeVerified','workerExited','baselineRestored','backupAbsent','cleanupConfirmed') @('emergencyKill'))
 $final.normalManager=$managerReceipt.nonce-ceq$nonce -and $manager.Process.ExitCode-eq0 -and (True-Fields $managerReceipt @('baselineDirect','duringDirect','afterDirect','controlUnchanged','relayAuthenticated','relayExactDestination','trafficIncreased','coreStopped','mixedClosed','folderAbsent','workerVerified','guardianVerified','coreCreated','mixedAllocated','cleanupProven','normal') @()) -and (Manager-Measurements $managerReceipt)
 if($final.normalWorker){$final.http=@($workerReceipt.directBeforeHttp,$workerReceipt.proxyHttp,$workerReceipt.afterDirectHttp);$final.wininetMilliseconds=@($workerReceipt.directBeforeMs,$workerReceipt.proxyMs,$workerReceipt.afterDirectMs)}
 if($final.normalManager){$final.relayBytes=@($managerReceipt.relaySent,$managerReceipt.relayReceived);$final.coreDeltaBytes=@($managerReceipt.coreUploadDelta,$managerReceipt.coreDownloadDelta);$final.runnerDirect=@($managerReceipt.baselineDirect,$managerReceipt.duringDirect,$managerReceipt.afterDirect);$final.runnerNetworkUnchanged=$managerReceipt.controlUnchanged}
 Must ($final.normalWorker -and $final.normalGuardian -and $final.normalManager) 'actual normal independent proof all scopes'
 $phase='cleanup'
}catch{$failure=$_.Exception.GetType().Name}
finally {
 if($null-ne$secure){$secure.Dispose()}
 # Never terminate a process from the controller: worker/guardian retain their
 # exact independent bounded cleanup. Await only the owned Process handles.
 try{
  $final.allExited=Await-Children $script:children 170
  $backup=Join-Path $root 'data/proxy-backup/system-proxy-backup.bin'
  $final.backupAbsent=-not(Test-Path -LiteralPath $backup)
  $ack=Test-Path -LiteralPath (Join-Path $root 'data/guardian-ack.json')
  $enabled=Test-Path -LiteralPath (Join-Path $root 'data/worker-enabled.json')
  $guardianClean=$false
  $gf=Join-Path $root 'data/guardian-final.json'
  if(Test-Path -LiteralPath $gf -PathType Leaf){
   $g=Exact-Json $gf @('nonce','ackSent','workerChallengeVerified','workerExited','emergencyKill','baselineRestored','backupAbsent','cleanupConfirmed')
   $guardianClean=$g.nonce-ceq$nonce -and (True-Fields $g @('ackSent','workerChallengeVerified','workerExited','baselineRestored','backupAbsent','cleanupConfirmed') @())
  }
  $safe=Can-Retire $final.allExited $final.backupAbsent $ack $enabled $guardianClean
  if($null-ne$account -and $safe){
   $current=Get-LocalUser -Name $name;Must ($current.SID.Value-ceq$testSid.Value -and $current.Name-ceq$name) 'exact same new account before retirement'
   $profileClock=[Diagnostics.Stopwatch]::StartNew()
   do{$profiles=@(Get-CimInstance -ClassName Win32_UserProfile -Filter ("SID='"+$testSid.Value+"'"));if($profiles.Count-eq0 -or ($profiles.Count-eq1-and-not$profiles[0].Loaded)){break};Start-Sleep -Milliseconds 200}while($profileClock.Elapsed.TotalSeconds-lt12)
   Must ($profiles.Count-le1 -and ($profiles.Count-eq0 -or ($profiles[0].SID-ceq$testSid.Value -and -not $profiles[0].Loaded -and -not $profiles[0].Special))) 'exact unloaded created profile only'
   if($profiles.Count-eq1){Remove-CimInstance -InputObject $profiles[0]}
   $final.profileRetired=@(Get-CimInstance -ClassName Win32_UserProfile -Filter ("SID='"+$testSid.Value+"'")).Count-eq0
   Must $final.profileRetired 'actual test profile absence'
   Remove-LocalUser -SID $testSid
   $final.accountRetired=$null-eq(Get-LocalUser -Name $name -ErrorAction SilentlyContinue)
   Must $final.accountRetired 'actual task local account absence'
  }
  $managerCleanup=-not $script:children.Contains('manager')
  $mf=Join-Path $root 'control/manager-final.json'
  if(Test-Path -LiteralPath $mf -PathType Leaf){
   $m=Exact-Json $mf @('nonce','baselineDirect','duringDirect','afterDirect','controlUnchanged','relayAuthenticated','relayExactDestination','trafficIncreased','coreStopped','mixedClosed','folderAbsent','workerVerified','guardianVerified','coreCreated','mixedAllocated','cleanupProven','normal','relaySent','relayReceived','coreUploadDelta','coreDownloadDelta')
   $managerCleanup=$m.nonce-ceq$nonce -and (True-Fields $m @('folderAbsent','cleanupProven') @()) -and
      $m.coreCreated-is[bool] -and $m.mixedAllocated-is[bool] -and
      (-not $m.coreCreated -or (True-Fields $m @('coreStopped') @())) -and
      (-not $m.mixedAllocated -or (True-Fields $m @('mixedClosed') @()))
  }
  $final.managerCleanup=$managerCleanup
  if($rootCreated -and $safe -and $managerCleanup -and ($null-eq$account-or($final.accountRetired-and$final.profileRetired)) -and -not(Test-Path -LiteralPath (Join-Path $root 'core'))){
   # Verify the exact owned root and a regular non-reparse tree before deleting
   # only this task's generated files; no foreign directory traversal.
   $rootCleanup.phase='exact-root'
   Must ([IO.Path]::GetFullPath($root)-ieq(Join-Path $base ('WeaveProxyQA-'+$nonce))) 'exact root retirement'
   $rootCleanup.pathExact=$true;$rootCleanup.phase='regular-tree'
   $tree=Regular-Tree $root 1000 536870912
   $rootCleanup.fileCount=$tree.Count;$rootCleanup.regularTree=$true;$rootCleanup.phase='remove'
   $rootCleanup.removalAttempted=$true
   Remove-Item -LiteralPath $root -Recurse -Force
   $rootCleanup.phase='verify-absence'
   $final.rootRetired=-not(Test-Path -LiteralPath $root)
   $rootCleanup.retired=$final.rootRetired
   if($rootCleanup.retired){$rootCleanup.phase='retired'}
  }
 }catch{if($null-eq$failure){$failure=$_.Exception.GetType().Name}}
 Write-Output ('SYSTEM_PROXY_ROOT_CLEANUP '+($rootCleanup|ConvertTo-Json -Compress))
 $allChildEvidence=$script:children.Count-eq3
 foreach($role in $script:children.Keys){
  $c=$script:children[$role]
  try{
   $observed=Child-Evidence $role $c
   if(-not(Complete-ChildEvidence $role $observed)){$allChildEvidence=$false}
   # Print only strictly typed, allowlisted observations from the exact
   # independently owned exited process. Unknown output remains private.
   $manager=$observed.manager;$observed.Remove('manager')
   Write-Output ('SYSTEM_PROXY_CHILD '+($observed|ConvertTo-Json -Compress -Depth 6))
   if($null-ne$manager){Write-Output ('SYSTEM_PROXY_MANAGER '+($manager|ConvertTo-Json -Compress))}
  }catch{$allChildEvidence=$false;Write-Output ('SYSTEM_PROXY_CHILD_UNAVAILABLE '+$role)}
  $c.Process.Dispose()
 }
 if(-not $allChildEvidence -and $null-eq$failure){$failure='ChildReceiptIncomplete'}
 $identity.Dispose()
}
$final.phase=$phase;$final.error=$failure
$final.complete=$null-eq$failure -and (True-Fields $final @('hostedOnly','oneAccount','nonAdmin','taskAcl','exactBuild','managerOwner','guardianOwner','workerOwner','normalWorker','normalGuardian','normalManager','managerCleanup','runnerNetworkUnchanged','allExited','backupAbsent','accountRetired','profileRetired','rootRetired') @())
Write-Output ('SYSTEM_PROXY_ACTUAL '+($final|ConvertTo-Json -Compress))
if(-not $final.complete){exit 33}
