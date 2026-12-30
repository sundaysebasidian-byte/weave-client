# Inert until exact root-reviewed content-addressed signing intake and guarded hosted QA branch are bound.
param([Parameter(Mandatory)][string]$IntakePath,[Parameter(Mandatory)][string]$IntakeSha256,[Parameter(Mandatory)][string]$InputDirectory)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Must([bool]$v,[string]$why){if(!$v){throw $why}}
function Hash($f){(Get-FileHash -LiteralPath $f -Algorithm SHA256).Hash.ToLowerInvariant()}
function Safe([string]$p){Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute exact owned path';$v=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($p));for($a=$v;$a;){if(Test-Path -LiteralPath $a){Must (((Get-Item -LiteralPath $a -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'reparse path rejected'};$n=[IO.Path]::GetDirectoryName($a);if(!$n-or $n-eq $a){break};$a=$n};return $v}
function Child($p,$root){$v=Safe $p;$r=Safe $root;Must ($v.StartsWith($r+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'outside exact task root';return $v}
function WriteReceipt($p,$v){Must (!(Test-Path -LiteralPath $p)) 'fresh exact receipt required';$b=[Text.UTF8Encoding]::new($false).GetBytes(($v|ConvertTo-Json -Depth 10));$s=[IO.File]::Open($p+'.pending',[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$s.Write($b);$s.Flush($true)}finally{$s.Dispose()};[IO.File]::Move($p+'.pending',$p,$false)}
function ExactGit($w,[string[]]$argv){$v=@(& git -C $w @argv);Must ($LASTEXITCODE-eq 0-and $v.Count-eq 1-and $v[0]-cmatch '^[0-9a-f]{40}$') 'exact git identity';return [string]$v[0]}
function Tree($root){
 $r=Safe $root;$q=[Collections.Generic.Queue[string]]::new();$q.Enqueue($r);$dict=[ordered]@{};[int]$dirs=0;[long]$total=0
 while($q.Count){$p=$q.Dequeue();$dirs++;Must ($dirs-le 200) 'bounded installed directory count';foreach($f in Get-ChildItem -LiteralPath $p -Force){Must (!(($f.Attributes-band [IO.FileAttributes]::ReparsePoint))) 'actual release tree reparse';$null=Child $f.FullName $r;if($f.PSIsContainer){$q.Enqueue($f.FullName);continue};$n=[IO.Path]::GetRelativePath($r,$f.FullName).Replace([IO.Path]::DirectorySeparatorChar,[char]'/');Must ($n-cmatch '^[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)*$'-and !$dict.Contains($n)) 'exact safe unique installed member';$total+=$f.Length;Must ($dict.Count-lt 2000-and $total-le 2GB) 'bounded installed release manifest';$dict[$n]=[ordered]@{bytes=[long]$f.Length;sha256=Hash $f.FullName}}}
 return $dict
}
function SameTree($a,$b){if($a.Count-ne $b.Count){return $false};foreach($k in $a.Keys){if(!$b.Contains($k)-or $a[$k].bytes-ne $b[$k].bytes-or $a[$k].sha256-cne $b[$k].sha256){return $false}};return $true}
function NewUpgradeBoundary($old,$new,$oldFiles,$oldAfterUpgrade,[string[]]$newLinks,$install,[string]$BuildCommit){
 # Evaluate EVERY independent actual post-install predicate before the shared hard gate.
 Must ($BuildCommit-ceq'0052335cb9bb85616fb674024d5faad17fbff715') 'exact signed installer original virtual BuildId'
 $imageDistinct=$new.image-ine$old.image;$exactBuild=($new.name-cmatch ('^'+[regex]::Escape($BuildCommit)+'-[0-9a-f]{16}$'));$oldExact=SameTree $oldFiles $oldAfterUpgrade;$pendingAbsent=!(Test-Path -LiteralPath (Join-Path $install 'setup-pending.txt'));$version=$new.version-ceq'0.5.2'
 return [ordered]@{oldRelease=$old.name;newRelease=$new.name;observedVersion=$new.version;expectedBuildId=$BuildCommit;newServiceImageDistinct=[bool]$imageDistinct;exactSignedBuildId=[bool]$exactBuild;oldPayloadExact=[bool]$oldExact;newShortcutCount=$newLinks.Count;newShortcutHashes=@($newLinks);noPendingRecovery=[bool]$pendingAbsent;exactNewVersion=[bool]$version}
}
function NewUpgradeBoundaryPass($b){return ($b.newServiceImageDistinct-is[bool]-and$b.newServiceImageDistinct-and$b.exactSignedBuildId-is[bool]-and$b.exactSignedBuildId-and$b.oldPayloadExact-is[bool]-and$b.oldPayloadExact-and($b.newShortcutCount-is[int]-or$b.newShortcutCount-is[long])-and$b.newShortcutCount-eq2-and@($b.newShortcutHashes).Count-eq2-and@($b.newShortcutHashes|Where-Object {$_-cnotmatch'^[0-9a-f]{64}$'}).Count-eq0-and$b.noPendingRecovery-is[bool]-and$b.noPendingRecovery-and$b.exactNewVersion-is[bool]-and$b.exactNewVersion)}
function Installed($install,[string]$version){
 $s=Get-CimInstance Win32_Service -Filter "Name='WeaveCore'";Must ($null-ne $s-and $s.State-ceq 'Running'-and $s.StartName-ceq 'LocalSystem'-and $s.PathName-cmatch ('^"'+[regex]::Escape((Join-Path $install 'versions')+'\')+'([0-9a-f]{40}-[0-9a-f]{16})\\service\\Weave.Core.Service.exe"$')) 'actual exact LocalSystem service version image';$image=$s.PathName.Trim('"');$release=Child (Split-Path (Split-Path $image -Parent) -Parent) (Join-Path $install 'versions');$gui=Child (Join-Path $release 'Weave.Windows.exe') $release
 $info=[Diagnostics.FileVersionInfo]::GetVersionInfo($gui);Must ($info.FileVersion.TrimEnd([char]0x20)-ceq ($version+'.0')-and $info.ProductVersion.TrimEnd([char]0x20)-cmatch ('^'+[regex]::Escape($version)+'(?:\+[0-9a-f]{7,40})?$')) 'exact installed old/new GUI version';return [ordered]@{image=$image;release=$release;gui=$gui;version=$version;name=[IO.Path]::GetFileName($release);servicePid=[int]$s.ProcessId}
}
function Shortcuts($installed){
 $links=@((Join-Path ([Environment]::GetFolderPath('CommonPrograms')) 'Weave\Weave.lnk'),(Join-Path ([Environment]::GetFolderPath('CommonDesktopDirectory')) 'Weave.lnk'));$shell=New-Object -ComObject WScript.Shell
 try{$result=@(foreach($p in $links){$null=Safe $p;Must (Test-Path -LiteralPath $p -PathType Leaf) 'actual installed shortcut absent';$l=$shell.CreateShortcut($p);try{Must ($l.TargetPath-ieq $installed.gui-and !$l.Arguments) 'actual shortcut not target version';Hash $p}finally{[Runtime.InteropServices.Marshal]::FinalReleaseComObject($l)|Out-Null}});return $result}finally{[Runtime.InteropServices.Marshal]::FinalReleaseComObject($shell)|Out-Null}
}
function ProfileData($user,$sentinelHash){
 $sid=$user.Sid.Value;$p=Get-CimInstance Win32_UserProfile -Filter "SID='$sid'";Must ($null-ne $p-and $p.SID-ceq $sid-and !$p.Special) 'exact fresh ordinary user profile';$root=Safe $p.LocalPath;$data=Child (Join-Path $root 'AppData\Local\Weave') $root;$pref=Child (Join-Path $data 'windows-update-preference') $data;$sentinel=Child (Join-Path $data 'installer-acceptance.txt') $data;$close=Child (Join-Path $data 'close-behavior.txt') $data
 Must ((Hash $sentinel)-ceq $sentinelHash-and (Hash $pref)-ceq '5feceb66ffc86f38d952786c6d696c79c2dbc239dd4e91b46729d73a27fb57e9'-and [IO.File]::ReadAllBytes($pref).Length-eq 1-and [IO.File]::ReadAllText($close)-ceq 'exit') 'ordinary actual update-off and close preference continuity';return [ordered]@{sentinelHash=Hash $sentinel;preferenceHash=Hash $pref;closeHash=Hash $close;exactProfile=$true}
}
# Inno Setup's official exit-code contract: original EXE can return before
# its TEMP clone deletes it and finishes. Keep all observations within the
# original launch stopwatch; this code never kills or relaunches the clone.
function UninstallRoots{
 $root=Safe ([IO.Path]::GetTempPath());Must (Test-Path -LiteralPath $root -PathType Container) 'exact existing uninstaller TEMP'
 if(-not ('WeaveQaUninstallPath' -as [type])){Add-Type -TypeDefinition @'
using System.Text;
using System.Runtime.InteropServices;
public static class WeaveQaUninstallPath {
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 public static extern uint GetShortPathNameW(string path,StringBuilder output,uint capacity);
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 public static extern uint GetLongPathNameW(string path,StringBuilder output,uint capacity);
}
'@}
 $b=[Text.StringBuilder]::new(32768);$n=[WeaveQaUninstallPath]::GetLongPathNameW($root,$b,[uint32]$b.Capacity);Must ($n-gt0-and$n-lt$b.Capacity) 'exact native TEMP long path resolution';$root=Safe $b.ToString();$null=$b.Clear();$n=[WeaveQaUninstallPath]::GetShortPathNameW($root,$b,[uint32]$b.Capacity)
 Must ($n-gt 0-and$n-lt$b.Capacity) 'exact native TEMP short path resolution';$short=Safe $b.ToString()
 Must (Test-Path -LiteralPath $short -PathType Container) 'exact native TEMP alias';return @(@($root,$short)|Select-Object -Unique)
}
function UninstallChildKey([string]$p,[string[]]$roots){
 foreach($r in $roots){if($p.StartsWith($r+'\',[StringComparison]::OrdinalIgnoreCase)){$rel=$p.Substring($r.Length+1);if($rel-cmatch '^is-[0-9A-Z]{10}-uninstall\.tmp\\_unins\.tmp$'){return $rel}}}
 throw 'uninstaller second phase path outside exact owned TEMP clone'
}
function UninstallChildren{
 # No command-line/semantic reads from unrelated processes.
 Get-CimInstance Win32_Process -Filter "Name='_unins.tmp'" -Property ProcessId,ParentProcessId,ExecutablePath,CreationDate -OperationTimeoutSec 2 -ErrorAction Stop
}
function DrainTime($sw){return [long]$sw.ElapsedMilliseconds}
function DrainWait($sw){$remaining=240000-(DrainTime $sw);Must ($remaining-gt 0) 'original uninstall deadline';Start-Sleep -Milliseconds ([int][Math]::Min(100,$remaining))}
function DrainParent($proc){$proc.Refresh();return [bool]$proc.HasExited}
function IsUninstallSharingFailure($e){while($e.InnerException){$e=$e.InnerException};return ($e-is[IO.IOException]-and$e.HResult-in @(-2147024864,-2147024863))}
function DrainReadLog([string]$log){
 # FileShare.Read permits this reader and excludes an existing/new writer
 # or delete. Only the specific sharing/locking HRESULTs are retryable.
 $s=$null
 try{$s=[IO.File]::Open($log,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)}
 catch{if(IsUninstallSharingFailure $_.Exception){return $null};throw}
 try{Must ($s.Length-gt 0-and$s.Length-le 16MB) 'bounded actual uninstall log';$b=[byte[]]::new([int]$s.Length);$s.ReadExactly($b,0,$b.Length);Must ($s.Position-eq$s.Length) 'complete exact leased log bytes';return ,$b}finally{$s.Dispose()}
}
function UninstallLogProof([byte[]]$bytes,[string]$file,[string]$log,[string[]]$roots,[string]$childKey){
 $t=[Text.UTF8Encoding]::new($false,$true).GetString($bytes).TrimStart([char]0xFEFF);$lines=@($t -split '\r?\n'|Where-Object {$_-ne''})
 $prefix='^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}   ';$original=@($lines|Where-Object {$_-cmatch ($prefix+'Original Uninstall EXE: ')});$current=@($lines|Where-Object {$_-cmatch ($prefix+'Current Uninstall EXE: ')});$command=@($lines|Where-Object {$_-cmatch ($prefix+'Uninstall command line: ')})
 Must ($original.Count-eq1-and$current.Count-eq1-and$command.Count-eq1) 'exact one two-phase Inno log origin'
 Must (($original[0]-replace ($prefix+'Original Uninstall EXE: '),'')-ieq$file) 'original uninstaller log path mismatch'
 $observed=UninstallChildKey ($current[0]-replace ($prefix+'Current Uninstall EXE: '),'') $roots
 Must ($observed-ceq$childKey) 'actual log clone key differs from observed process'
 $argLine=$command[0]-replace ($prefix+'Uninstall command line: '),''
 Must ($argLine -imatch ('^/SECONDPHASE="'+[regex]::Escape($file)+'" /FIRSTPHASEWND=\$[0-9A-F]+ /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP- /LOG="'+[regex]::Escape($log)+'"$')) 'actual log exact original and output command binding'
 $markers=@('Weave setup uninstall completed.','Uninstallation process succeeded.','Removed all? Yes','Need to restart Windows? No','Log closed.');$last=-1
 foreach($marker in $markers){$indices=@(for($ix=0;$ix-lt$lines.Count;$ix++){if($lines[$ix]-cmatch ($prefix+[regex]::Escape($marker)+'$')){$ix}});Must ($indices.Count-eq1-and$indices[0]-gt$last) 'actual uninstall completion marker absent, duplicate or unordered';$last=$indices[0]}
 Must ($last-eq$lines.Count-1) 'actual Inno log final closure'
 return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
}
function Wait-UninstallDrain($proc,$sw,[DateTime]$launchUtc,[string]$file,[string]$log,[string[]]$roots){
 [int]$parent=$proc.Id;Must ($parent-gt0) 'actual original uninstaller PID';[int]$child=0;$childKey='';$childPath='';$created=[DateTime]::MinValue;[int]$zero=0;[int]$samples=0;[int]$sharing=0;[long]$firstSeen=-1;[long]$lastSeen=-1;[long]$firstAbsent=-1;[long]$parentExited=-1
 while((DrainTime $sw)-lt240000){
  $rows=@(UninstallChildren);$samples++;$now=DrainTime $sw;Must ($now-lt240000-and$rows.Count-le1) 'deadline or multiple second-phase processes'
  if($rows.Count-eq1){$r=$rows[0];Must ($r.ProcessId-gt0-and$r.ProcessId-ne$parent-and$r.ParentProcessId-eq$parent-and$r.CreationDate-is[DateTime]-and$r.CreationDate.ToUniversalTime()-ge$launchUtc-and$r.CreationDate.ToUniversalTime()-le[DateTime]::UtcNow) 'second-phase PID, parent, creation ownership mismatch'
   $key=UninstallChildKey ([string]$r.ExecutablePath) $roots;$null=Safe ([string]$r.ExecutablePath)
   if($child-eq0){$child=[int]$r.ProcessId;$childKey=$key;$childPath=[string]$r.ExecutablePath;$created=$r.CreationDate.ToUniversalTime();$firstSeen=$now}
   else{Must ($child-eq$r.ProcessId-and$key-ceq$childKey-and$created-eq$r.CreationDate.ToUniversalTime()-and$firstAbsent-lt0) 'second-phase process identity changed or resurrected'}
   $lastSeen=$now;$zero=0
  }elseif($child-gt0){if($firstAbsent-lt0){$firstAbsent=$now};$zero++}
  $parentDone=DrainParent $proc;if($parentDone-and$parentExited-lt0){$parentExited=DrainTime $sw}
  if($parentDone-and$child-gt0-and$zero-ge2){
   $b=DrainReadLog $log;if($null-eq$b){$sharing++;DrainWait $sw;continue}
   $digest=UninstallLogProof $b $file $log $roots $childKey
   $final=@(UninstallChildren);$samples++;$elapsed=DrainTime $sw;Must ($final.Count-eq0-and$elapsed-lt240000) 'actual second-phase retirement changed or deadline'
   return [ordered]@{parentPid=$parent;childPid=$child;childParentPid=$parent;childKey=$childKey;childPath=$childPath;tempRoots=@($roots);originalPath=$file;logPath=$log;initialChildren=0;finalChildren=0;observedChild=$true;childRetired=$true;parentRetired=$true;firstSeenMs=$firstSeen;lastSeenMs=$lastSeen;firstAbsentMs=$firstAbsent;parentExitedMs=$parentExited;elapsedMs=$elapsed;zeroSamples=$zero+1;censusSamples=$samples;sharingRetries=$sharing;logBytes=$b.Length;logSHA256=$digest;readLease=$true;completeLog=$true}
  }
  DrainWait $sw
 }
 throw 'original 240-second uninstall drain deadline; no kill or retry'
}
function InvokeSetup($path,$sha,$name,[bool]$wantSuccess,[bool]$updateMode){
 $file=Safe $path;Must ((Hash $file)-ceq $sha) 'exact installer unchanged before launch';$log=Child (Join-Path $out ($name+'.log')) $out;Must (!(Test-Path -LiteralPath $log)) 'fresh actual setup log';$setupArgs=@('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART','/SP-',("/LOG=`"$log`""));if($updateMode){$setupArgs+='/WEAVEUPDATE'}
 $roots=$null;if($name-ceq'uninstall'){$roots=@(UninstallRoots);Must (@(UninstallChildren).Count-eq0) 'preexisting second-phase process'}
 $lease=[IO.File]::Open($file,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read);$proc=$null;$sw=[Diagnostics.Stopwatch]::StartNew()
 try{$lockedHash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($lease)).ToLowerInvariant();Must ($lockedHash-ceq $sha) 'same exact leased setup bytes';$lease.Position=0;$launchUtc=[DateTime]::UtcNow;$proc=Start-Process -FilePath $file -ArgumentList $setupArgs -PassThru -WorkingDirectory (Split-Path $file -Parent);$drain=$null;if($name-ceq 'uninstall'){$lease.Dispose();$lease=$null;$drain=Wait-UninstallDrain $proc $sw $launchUtc $file $log $roots}else{if(!$proc.WaitForExit(240000)){$proc.Kill($true);$null=$proc.WaitForExit(10000);throw 'bounded actual setup timeout; preserve evidence'}};$proc.Refresh();$code=$proc.ExitCode;$retired=!(Test-Path -LiteralPath $file);$postFileSame=if($retired){$false}else{(Hash $file)-ceq $sha};Must ((($code-eq 0)-eq $wantSuccess)-and (Test-Path -LiteralPath $log -PathType Leaf)-and ($postFileSame-or ($name-ceq 'uninstall'-and $retired))) 'actual setup expected outcome or exact input wrong';if($updateMode){Must (!(Select-String -LiteralPath $log -SimpleMatch 'Weave update relaunch requested' -Quiet)) 'silent or failed update must not claim interactive relaunch'}
  $logHash=if($name-ceq'uninstall'){Must ($drain.elapsedMs-le$sw.ElapsedMilliseconds-and$sw.ElapsedMilliseconds-lt240000) 'same original uninstall deadline';WriteReceipt (Join-Path $out 'uninstall-log-drain.json') $drain;$drain.logSHA256}else{Hash $log}
  $steps.Add([ordered]@{name=$name;exitCode=$code;expectedSuccess=$wantSuccess;updateMode=$updateMode;installerSHA256=$sha;postInstallerFile=if($retired){'retired'}else{'same'};elapsedMs=$sw.ElapsedMilliseconds;logSHA256=$logHash})
 }finally{if($proc){$proc.Dispose()};if($lease){$lease.Dispose()}}
}
function Gui($mode,$installed,$credential,$user,[string]$expected){
 $helper=Child (Join-Path $PSScriptRoot 'Probe-ReleaseGui.ps1') $workspace;$receipt=Child (Join-Path $out ($mode+'.json')) $out;Must (!(Test-Path -LiteralPath $receipt)) 'fresh actual installed GUI receipt';$a=@('-NoLogo','-NoProfile','-NonInteractive','-File',('"'+$helper+'"'),'-Mode',$mode,'-GuiPath',('"'+$installed.gui+'"'),'-OutputDirectory',('"'+$out+'"'),'-ExpectedSid',$user.Sid.Value);if($expected){$a+=@('-ExpectedSentinelHash',$expected)}
 $launcher=Start-Process (Join-Path $PSHOME 'pwsh.exe') -Credential $credential -LoadUserProfile -UseNewEnvironment -PassThru -WorkingDirectory $installed.release -ArgumentList $a -RedirectStandardOutput (Join-Path $out ($mode+'-launcher.out.txt')) -RedirectStandardError (Join-Path $out ($mode+'-launcher.err.txt'))
 try{if(!$launcher.WaitForExit(65000)){$launcher.Kill($true);$null=$launcher.WaitForExit(10000);throw 'actual ordinary GUI probe timeout'};Must ($launcher.ExitCode-eq 0-and (Test-Path -LiteralPath $receipt -PathType Leaf)) 'actual ordinary GUI probe RED';$v=[IO.File]::ReadAllText($receipt)|ConvertFrom-Json;Must ($v.mode-ceq $mode-and $v.version-ceq $installed.version-and $v.ownedPid-gt 0-and $v.ordinarySidMatches-is [bool]-and $v.ordinarySidMatches-and $v.ordinaryNonAdmin-and $v.actualReady-and $v.normalExit-and $v.toggleAfter-ceq 'Off'-and $v.errorHResult-eq 0-and $v.captureSHA256-ceq (Hash (Join-Path $out ($mode+'.png')))-and $v.sentinelHash-cmatch '^[a-f0-9]{64}$') 'strict actual installed ordinary GUI state';if($expected){Must ($v.sentinelHash-ceq $expected-and $v.toggleBefore-ceq 'Off') 'real preference continuity on ordinary reopen'}else{Must ($v.toggleBefore-ceq 'On') 'real old default then actual UI toggle'};return $v}
 finally{$launcher.Dispose()}
}
# Exactly one root-bound public-repo disposable runner, no change on a user machine.
Must ($env:GITHUB_ACTIONS-ceq 'true'-and $env:RUNNER_OS-ceq 'Windows'-and $env:GITHUB_RUN_ATTEMPT-ceq '1'-and $env:GITHUB_EVENT_NAME-ceq 'push'-and $env:GITHUB_REPOSITORY-ceq 'sundaysebasidian-byte/weave-client') 'isolated approved hosted Windows push only'
$workspace=Safe $env:GITHUB_WORKSPACE;$runner=Safe $env:RUNNER_TEMP;$input=Child $InputDirectory $runner;$intake=Child $IntakePath $input;Must ($IntakeSha256-cmatch '^[0-9a-f]{64}$'-and (Hash $intake)-ceq $IntakeSha256) 'root-pinned signed intake';$i=[IO.File]::ReadAllText($intake)|ConvertFrom-Json -DateKind String
$head=ExactGit $workspace @('rev-parse','HEAD');$parents=@(& git -C $workspace cat-file -p HEAD|Where-Object{$_-clike 'parent *'});Must ($head-ceq $env:GITHUB_SHA-and $parents.Count-eq 1-and $parents[0]-ceq ('parent '+$i.productCommit)-and $env:GITHUB_REF-ceq $i.qaRef-and (ExactGit $workspace @('rev-parse',($i.productCommit+'^{tree}')))-ceq $i.productTree) 'actual guarded sole product parent'
$event=Child $env:GITHUB_EVENT_PATH $runner;$em=Get-Item -LiteralPath $event;Must (!$em.PSIsContainer-and $em.Length-gt 0-and $em.Length-le 1MB) 'bounded event';$e=[IO.File]::ReadAllText($event)|ConvertFrom-Json -DateKind String;Must ($e.repository.full_name-ceq $i.repository-and $e.ref-ceq $i.qaRef-and $e.before-ceq $i.productCommit-and $e.after-ceq $head-and $e.created-is [bool]-and !$e.created-and $e.deleted-is [bool]-and !$e.deleted-and $e.forced-is [bool]-and !$e.forced) 'exact nonforce existing branch activation'
$expectedSources=@('Verify-SignedReleaseInputs.ps1','Test-SignedReleaseUpgrade.ps1','Probe-ReleaseGui.ps1','verify_release_feed.py','verify_signed_upgrade_raw.py');Must (@($i.sourcePins.PSObject.Properties.Name).Count-eq $expectedSources.Count-and @($i.sourcePins.PSObject.Properties.Name|Where-Object{$_-cnotin $expectedSources}).Count-eq 0) 'exact approved QA source roster'
foreach($f in $i.sourcePins.PSObject.Properties){$p=Child (Join-Path $PSScriptRoot $f.Name) $workspace;Must ((Hash $p)-ceq $f.Value-and (ExactGit $workspace @('hash-object','--no-filters',$p))-ceq (ExactGit $workspace @('rev-parse',('HEAD:'+([IO.Path]::GetRelativePath($workspace,$p).Replace([IO.Path]::DirectorySeparatorChar,[char]'/')))))) 'actual reviewed controller byte pin'}
$principal=[Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent());Must $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator) 'existing disposable admin required'
$install=Safe (Join-Path $env:ProgramFiles 'Weave');Must (!(Test-Path -LiteralPath $install)-and !(Get-Service WeaveCore -ErrorAction SilentlyContinue)) 'no existing installed Weave service or root may be modified'
# Preflight exact signed input and actual deployed parser BEFORE installing/creating any account.
$verify=Child (Join-Path $PSScriptRoot 'Verify-SignedReleaseInputs.ps1') $workspace;$v=& $verify -IntakePath $intake -IntakeSha256 $IntakeSha256 -InputDirectory $input -Workspace $workspace
Must ($v.candidateParserActual-and $v.oldParserActual-and $v.sourceIdenticalToDeployed-and $v.syntheticFailureOnly) 'actual signed package/deployed parser gate'
$out=Child (Join-Path $workspace 'windows/artifacts/signed-upgrade-acceptance') $workspace;Must (!(Test-Path -LiteralPath $out)) 'fresh signed upgrade results';New-Item -ItemType Directory -Path $out|Out-Null
WriteReceipt (Join-Path $out 'signed-inputs.json') ([ordered]@{scope='actual exact signed old/new and deployed parser; no public candidate metadata or OTA claim';head=$head;run=$env:GITHUB_RUN_ID;intakeSHA256=$IntakeSha256;oldSHA256=$v.oldSHA256;newSHA256=$v.newSHA256;oldFeedSHA256=$v.oldFeedSHA256;newFeedSHA256=$v.newFeedSHA256;oldSigner=$v.oldSigner;newSigner=$v.newSigner;oldParserActual=$v.oldParserActual;newParserActual=$v.candidateParserActual;sourceIdenticalToDeployed=$v.sourceIdenticalToDeployed;probeSHA256=$v.probeSHA256;probeSourceExact=$v.probeSourceExact;syntheticFailureSHA256=$i.failureFixture.sha256})
$steps=[Collections.Generic.List[object]]::new();$user=$null;$credential=$null;$ordinaryHash=$null;$old=$null;$new=$null;$oldFiles=$null;$oldLinks=$null;$all=$false;$removedUser=$false;$removedProfile=$false;$uninstallVerified=$false;$stage='account';$errorHResult=0
try{
 $name='WeaveUpgrade'+[Guid]::NewGuid().ToString('N').Substring(0,8);Must (!(Get-LocalUser -Name $name -ErrorAction SilentlyContinue)) 'fresh ordinary account';$password=ConvertTo-SecureString ('Weave!'+[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))) -AsPlainText -Force
 $user=New-LocalUser -Name $name -Password $password -AccountExpires (Get-Date).AddHours(2) -Description 'Disposable signed Weave upgrade acceptance' -ErrorAction Stop;Add-LocalGroupMember -SID ([Security.Principal.SecurityIdentifier]::new('S-1-5-32-545')) -Member $user -ErrorAction Stop;$credential=[PSCredential]::new("$env:COMPUTERNAME\$name",$password);$acl=Get-Acl $out;$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($user.Sid,'Modify','ContainerInherit,ObjectInherit','None','Allow'));Set-Acl -LiteralPath $out -AclObject $acl
 $stage='old-install';InvokeSetup $v.old $v.oldSHA256 'signed-old-install' $true $false;$old=Installed $install '0.5.1';$oldFiles=Tree $old.release;$oldLinks=@(Shortcuts $old);Must (!(Test-Path -LiteralPath (Join-Path $install 'setup-pending.txt'))-and $oldFiles.Count-gt 0-and $oldLinks.Count-eq 2) 'actual old installed state';WriteReceipt (Join-Path $out 'old-install-manifest.json') $oldFiles
 $stage='old-gui';$seed=Gui 'seed-old' $old $credential $user '';$ordinaryHash=$seed.sentinelHash;$oldData=ProfileData $user $ordinaryHash
 $stage='old-rollback';InvokeSetup $v.failure $i.failureFixture.sha256 'synthetic-candidate-activation-failure' $false $true;$restored=Installed $install '0.5.1';$rollbackFiles=Tree $old.release;$rollbackLinks=@(Shortcuts $restored);WriteReceipt (Join-Path $out 'rollback-restore-manifest.json') $rollbackFiles;Must ($restored.image-ieq $old.image-and (SameTree $oldFiles $rollbackFiles)-and ($rollbackLinks-join '|')-ceq ($oldLinks-join '|')-and !(Test-Path -LiteralPath (Join-Path $install 'setup-pending.txt'))) 'actual cross-version failure did not restore exact old service/payload/shortcuts';$rollbackData=ProfileData $user $ordinaryHash;$null=Gui 'reopened-old' $restored $credential $user $ordinaryHash
 $stage='new-upgrade';InvokeSetup $v.candidate $v.newSHA256 'signed-candidate-upgrade' $true $true;$new=Installed $install '0.5.2';$oldAfterUpgrade=Tree $old.release;$newLinks=@(Shortcuts $new);WriteReceipt (Join-Path $out 'old-after-upgrade-manifest.json') $oldAfterUpgrade;$upgradeBoundary=NewUpgradeBoundary $old $new $oldFiles $oldAfterUpgrade $newLinks $install $i.candidate.buildCommit;WriteReceipt (Join-Path $out 'new-upgrade-boundary.json') $upgradeBoundary;Must (NewUpgradeBoundaryPass $upgradeBoundary) 'actual candidate version, original rollback payload, recovery state';$newFiles=Tree $new.release;WriteReceipt (Join-Path $out 'new-install-manifest.json') $newFiles;$newBeforeData=ProfileData $user $ordinaryHash
 $stage='new-gui';$null=Gui 'opened-new' $new $credential $user $ordinaryHash;$newData=ProfileData $user $ordinaryHash
 $stage='uninstall';$uninstaller=Child (Join-Path $install 'unins000.exe') $install;$uninstallHash=Hash $uninstaller;InvokeSetup $uninstaller $uninstallHash 'uninstall' $true $false;Must (!(Get-Service WeaveCore -ErrorAction SilentlyContinue)-and !(Test-Path -LiteralPath $new.gui)-and !(Test-Path -LiteralPath $old.gui)) 'actual uninstall service and both known installed executable retirement';$postData=ProfileData $user $ordinaryHash;$uninstallVerified=$true
 WriteReceipt (Join-Path $out 'continuity.json') ([ordered]@{oldVersion=$old.version;newVersion=$new.version;oldRelease=$old.name;newRelease=$new.name;oldPayloadFiles=$oldFiles.Count;newPayloadFiles=$newFiles.Count;oldRollbackExact=$true;oldPayloadPreservedAfterUpgrade=$true;oldShortcutsRestored=$true;newShortcutsTargetNew=$true;oldShortcutHashes=$oldLinks;rollbackShortcutHashes=$rollbackLinks;newShortcutHashes=$newLinks;oldData=$oldData;rollbackData=$rollbackData;newBeforeData=$newBeforeData;newData=$newData;postUninstallData=$postData;uninstallServiceAbsent=$true;uninstallKnownExecutableAbsent=$true;actualInteractiveRelaunch=$false;actualExternalLiveOta=$false})
 $all=$true;$stage='complete'
}catch{$errorHResult=[int]$_.Exception.HResult;throw}finally{
 # Retire only this task's exact newly-created nonadmin identity/profile AFTER
 # verified normal GUI exits. Never sweep unknown installers/services/other accounts after RED.
 if($user){try{$local=Get-LocalUser -Name $user.Name -ErrorAction Stop;Must ($local.Sid.Value-ceq $user.Sid.Value) 'exact own user retirement';$prof=Get-CimInstance Win32_UserProfile -Filter "SID='$($user.Sid.Value)'";if($prof){Must ($prof.SID-ceq $user.Sid.Value-and !$prof.Special-and !$prof.Loaded) 'owned profile not safely unloaded';Remove-CimInstance -InputObject $prof -ErrorAction Stop};$removedProfile=$null-eq (Get-CimInstance Win32_UserProfile -Filter "SID='$($user.Sid.Value)'");Remove-LocalUser -SID $user.Sid -ErrorAction Stop;$removedUser=$null-eq (Get-LocalUser -Name $user.Name -ErrorAction SilentlyContinue)}catch{}}
 WriteReceipt (Join-Path $out 'terminal.json') ([ordered]@{scope='actual signed 0.5.1→0.5.2 install/rollback/reopen; prepublication no live OTA';head=$head;run=$env:GITHUB_RUN_ID;intakeSHA256=$IntakeSha256;stage=$stage;allPassed=$all;uninstallVerified=$uninstallVerified;ownedOrdinaryAccountRetired=$removedUser;ownedOrdinaryProfileRetired=$removedProfile;actualInteractiveRelaunch=$false;actualExternalLiveOta=$false;errorHResult=$errorHResult;steps=$steps.ToArray()})
}
Must ($all-and $uninstallVerified-and $removedUser-and $removedProfile) 'actual signed upgrade/rollback/ordinary identity retirement HOLD'
