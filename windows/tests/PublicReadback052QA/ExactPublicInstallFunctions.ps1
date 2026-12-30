function Must([bool]$v,[string]$why){if(!$v){throw $why}}
function Hash($f){(Get-FileHash -LiteralPath $f -Algorithm SHA256).Hash.ToLowerInvariant()}
function Safe([string]$p){Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute exact owned path';$v=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($p));for($a=$v;$a;){if(Test-Path -LiteralPath $a){Must (((Get-Item -LiteralPath $a -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'reparse path rejected'};$n=[IO.Path]::GetDirectoryName($a);if(!$n-or $n-eq $a){break};$a=$n};return $v}
function Child($p,$root){$v=Safe $p;$r=Safe $root;Must ($v.StartsWith($r+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'outside exact task root';return $v}
function WriteReceipt($p,$v){Must (!(Test-Path -LiteralPath $p)) 'fresh exact receipt required';$b=[Text.UTF8Encoding]::new($false).GetBytes(($v|ConvertTo-Json -Depth 10));$s=[IO.File]::Open($p+'.pending',[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$s.Write($b);$s.Flush($true)}finally{$s.Dispose()};[IO.File]::Move($p+'.pending',$p,$false)}
function BytesHash([byte[]]$b){return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($b)).ToLowerInvariant()}
function Installed($install,[string]$version){
 $s=Get-CimInstance Win32_Service -Filter "Name='WeaveCore'";Must ($null-ne $s-and $s.State-ceq 'Running'-and $s.StartName-ceq 'LocalSystem'-and $s.PathName-cmatch ('^"'+[regex]::Escape((Join-Path $install 'versions')+'\')+'([0-9a-f]{40}-[0-9a-f]{16})\\service\\Weave.Core.Service.exe"$')) 'actual exact LocalSystem service version image';$image=$s.PathName.Trim('"');$release=Child (Split-Path (Split-Path $image -Parent) -Parent) (Join-Path $install 'versions');$gui=Child (Join-Path $release 'Weave.Windows.exe') $release
 $info=[Diagnostics.FileVersionInfo]::GetVersionInfo($gui);Must ($info.FileVersion.TrimEnd([char]0x20)-ceq ($version+'.0')-and $info.ProductVersion.TrimEnd([char]0x20)-cmatch ('^'+[regex]::Escape($version)+'(?:\+[0-9a-f]{7,40})?$')) 'exact installed old/new GUI version';return [ordered]@{image=$image;release=$release;gui=$gui;version=$version;name=[IO.Path]::GetFileName($release);servicePid=[int]$s.ProcessId}
}
# Inno Setup's official exit-code contract: original EXE can return before
# its TEMP clone deletes it and finishes. Keep all observations within the
# original launch stopwatch; this code never kills or relaunches the clone.
# Direct query-limited process instance observation, no debug privilege,
# no ownership/system modification, no child kill. WindowsId is checked before path.
function UninstallRoots{
 if(-not ('WeaveQaUninstallPath' -as [type])){Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Runtime.InteropServices;
using System.ComponentModel;
using System.Security.Principal;
using Microsoft.Win32.SafeHandles;
public static class WeaveQaUninstallPath {
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 public static extern uint GetShortPathNameW(string path,StringBuilder output,uint capacity);
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 public static extern uint GetLongPathNameW(string path,StringBuilder output,uint capacity);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)]
 static extern SafeProcessHandle OpenProcess(uint access,bool inherit,uint pid);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)]
 static extern bool GetProcessTimes(SafeProcessHandle p,out long created,out long exited,out long kernel,out long user);
 [DllImport("kernel32.dll",ExactSpelling=true,CharSet=CharSet.Unicode,SetLastError=true)]
 static extern bool QueryFullProcessImageNameW(SafeProcessHandle p,uint flags,StringBuilder name,ref uint count);
 [DllImport("advapi32.dll",ExactSpelling=true,SetLastError=true)]
 static extern bool OpenProcessToken(SafeProcessHandle process,uint access,out SafeAccessTokenHandle token);
 [DllImport("kernel32.dll",ExactSpelling=true,SetLastError=true)]
 static extern uint WaitForSingleObject(SafeProcessHandle p,uint milliseconds);
 public sealed class Observed : IDisposable {
  private SafeProcessHandle handle;
  public string ImagePath {get;}
  public DateTime CreationUtc {get;}
  public Observed(SafeProcessHandle p,string path,DateTime created) { handle=p;ImagePath=path;CreationUtc=created; }
  public bool Retired() { uint r=WaitForSingleObject(handle,0);if(r==0)return true;if(r==0x102)return false;throw new Win32Exception(Marshal.GetLastWin32Error(),"child wait failed"); }
  public void Dispose(){handle.Dispose();}
 }
 public static Observed Observe(uint pid,string expectedSid,DateTime cimCreationUtc,DateTime launchUtc) {
  // PROCESS_QUERY_LIMITED_INFORMATION + SYNCHRONIZE; TOKEN_QUERY only.
  var p=OpenProcess(0x00101000,false,pid);if(p.IsInvalid){int error=Marshal.GetLastWin32Error();p.Dispose();throw new Win32Exception(error,"child query handle");}
  try {
   if(!GetProcessTimes(p,out long c,out _,out _,out _))throw new Win32Exception(Marshal.GetLastWin32Error(),"child creation time");
   DateTime created=DateTime.FromFileTimeUtc(c);
   if(created<launchUtc||Math.Abs((created-cimCreationUtc).Ticks)>10000)throw new InvalidOperationException("child creation identity mismatch");
   if(!OpenProcessToken(p,0x0008,out var token))throw new Win32Exception(Marshal.GetLastWin32Error(),"child token query");
   using(token)using(var i=new WindowsIdentity(token.DangerousGetHandle())){
    if(!string.Equals(i.User?.Value,expectedSid,StringComparison.Ordinal))throw new InvalidOperationException("child exact runner SID mismatch");
   }
   uint cap=32768;var b=new StringBuilder((int)cap);
   if(!QueryFullProcessImageNameW(p,0,b,ref cap))throw new Win32Exception(Marshal.GetLastWin32Error(),"child Win32 image path");
   if(cap==0||cap>=32768)throw new InvalidOperationException("child Win32 image path length");
   var result=new Observed(p,b.ToString(),created);p=null;return result;
  }finally{p?.Dispose();}
 }
}
'@}
 # Current runner only: current process TEMP and the exact current token's
 # LocalApplicationData\Temp, whose parent relationship is independently proved.
 $profile=Safe ([Environment]::GetFolderPath('UserProfile'));$local=Safe ([Environment]::GetFolderPath('LocalApplicationData'))
 Must ($local-ieq(Join-Path $profile 'AppData\Local')) 'exact current runner profile LocalApplicationData'
 $candidates=@(@((Safe ([IO.Path]::GetTempPath())),(Safe (Join-Path $local 'Temp')))|Select-Object -Unique);$aliases=[Collections.Generic.List[string]]::new()
 foreach($candidate in $candidates){
  Must (Test-Path -LiteralPath $candidate -PathType Container) 'exact existing runner TEMP root'
  $b=[Text.StringBuilder]::new(32768);$n=[WeaveQaUninstallPath]::GetLongPathNameW($candidate,$b,[uint32]$b.Capacity);Must ($n-gt0-and$n-lt$b.Capacity) 'exact native TEMP long path';$long=Safe $b.ToString()
  $null=$b.Clear();$n=[WeaveQaUninstallPath]::GetShortPathNameW($long,$b,[uint32]$b.Capacity);Must ($n-gt0-and$n-lt$b.Capacity) 'exact native TEMP short path';$short=PreserveUninstallAlias $b.ToString() $long
  foreach($r in @($long,$short)){Must (Test-Path -LiteralPath $r -PathType Container) 'exact existing native TEMP alias';if(@($aliases|Where-Object {$_-ieq$r}).Count-eq0){$aliases.Add($r)}}
 }
 Must ($aliases.Count-ge1-and$aliases.Count-le4) 'bounded exact runner TEMP aliases';return $aliases.ToArray()
}
function NormalizeUninstallPath([string]$p){
 # Only an ordinary local drive DOS path or the equivalent local extended form.
 if($p -cmatch '^\\\\\?\\[A-Za-z]:\\'){$p=$p.Substring(4)}
 Must ($p-match '^[A-Za-z]:\\(?:[A-Za-z0-9_.~ -]+\\)*[A-Za-z0-9_.~ -]+$'-and@($p.Split('\')|Where-Object {$_-in @('.','..')}).Count-eq0) 'second-phase path lexical form'
 return $p
}
function PreserveUninstallAlias([string]$raw,[string]$canonical){
 # Path.GetFullPath inside Safe expands 8.3 names. Verify the actual native
 # alias resolves to the same canonical directory, but do not discard the
 # original alias needed by Inno's process and final log.
 $alias=NormalizeUninstallPath $raw
 Must ((Safe $alias)-ieq$canonical) 'native short TEMP alias does not resolve to exact long root'
 return $alias
}
function OwnUninstallPath([string]$p,[string[]]$roots){
 $v=NormalizeUninstallPath $p
 foreach($r in $roots){if($v.StartsWith($r+'\',[StringComparison]::OrdinalIgnoreCase)){return $v}}
 throw 'uninstaller native image root not an exact preserved owned alias'
}
function ResolveLiveUninstallImage([string]$p,[string[]]$roots){
 # Only after actual owner/parent/creation and owned lexical root checks.
 # Safe canonicalizes any remaining 8.3 component while the image is live.
 $raw=OwnUninstallPath $p $roots;$canonical=Safe $raw
 $key=UninstallChildKey $canonical $roots
 return [ordered]@{raw=$raw;canonical=$canonical;key=$key}
}
function UninstallChildKey([string]$p,[string[]]$roots){
 $v=NormalizeUninstallPath $p
 foreach($r in $roots){if($v.StartsWith($r+'\',[StringComparison]::OrdinalIgnoreCase)){$rel=$v.Substring($r.Length+1);if($rel-imatch '^is-([0-9A-Z]{10})-uninstall\.tmp\\_unins\.tmp$'){return ('is-'+$Matches[1].ToUpperInvariant()+'-uninstall.tmp\_unins.tmp')}}}
 throw 'uninstaller second phase image is not exact current runner TEMP clone'
}
function UninstallChildren{
 # ExecutablePath is SeDebugPrivilege-qualified; do not request or depend on it.
 Get-CimInstance Win32_Process -Filter "Name='_unins.tmp'" -Property ProcessId,ParentProcessId,CreationDate -OperationTimeoutSec 2 -ErrorAction Stop
}
function ObserveUninstallChild($r,[DateTime]$launchUtc){
 $sid=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
 return [WeaveQaUninstallPath]::Observe([uint32]$r.ProcessId,$sid,$r.CreationDate.ToUniversalTime(),$launchUtc)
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

 [int]$parent=$proc.Id;Must ($parent-gt0) 'actual original uninstaller PID';[int]$child=0;$childKey='';$childPath='';$created=[DateTime]::MinValue;[int]$zero=0;[int]$samples=0;[int]$sharing=0;[long]$firstSeen=-1;[long]$lastSeen=-1;[long]$firstAbsent=-1;[long]$parentExited=-1;$observed=$null;$phase='census';$complete=$false
 try{
 while((DrainTime $sw)-lt240000){
  $phase='census';$rows=@(UninstallChildren);$samples++;$now=DrainTime $sw;Must ($now-lt240000-and$rows.Count-le1) 'deadline or multiple second-phase processes'
  if($rows.Count-eq1){$r=$rows[0];$phase='pid-parent-creation';Must ($r.ProcessId-gt0-and$r.ProcessId-ne$parent-and$r.ParentProcessId-eq$parent-and$r.CreationDate-is[DateTime]-and$r.CreationDate.ToUniversalTime()-ge$launchUtc-and$r.CreationDate.ToUniversalTime()-le[DateTime]::UtcNow) 'second-phase PID, parent, creation ownership mismatch'
   if($child-eq0){
    $phase='native-query-owner-creation';$observed=ObserveUninstallChild $r $launchUtc;Must ($null-ne$observed) 'actual direct child query';$phase='native-image-form';$null=NormalizeUninstallPath $observed.ImagePath
    $phase='native-image-owned-root';$image=ResolveLiveUninstallImage $observed.ImagePath $roots;$childPath=$image.canonical;$childKey=$image.key
    $child=[int]$r.ProcessId;$created=$r.CreationDate.ToUniversalTime();$firstSeen=$now
   }else{Must ($child-eq$r.ProcessId-and$created-eq$r.CreationDate.ToUniversalTime()-and$firstAbsent-lt0) 'second-phase process identity changed or resurrected'}
   $lastSeen=$now;$zero=0
  }elseif($child-gt0){$phase='retained-native-handle';Must $observed.Retired() 'child census absent but exact retained process still live';if($firstAbsent-lt0){$firstAbsent=$now};$zero++}
  $phase='original-parent';$parentDone=DrainParent $proc;if($parentDone-and$parentExited-lt0){$parentExited=DrainTime $sw}
  if($parentDone-and$child-gt0-and$zero-ge2){
   $phase='writer-excluding-lease';$b=DrainReadLog $log;if($null-eq$b){$sharing++;DrainWait $sw;continue}
   $phase='actual-log-completion';$digest=UninstallLogProof $b $file $log $roots $childKey
   $phase='final-native-retirement';$final=@(UninstallChildren);$samples++;$elapsed=DrainTime $sw;Must ($final.Count-eq0-and$observed.Retired()-and$elapsed-lt240000) 'actual second-phase retirement changed or deadline'
   $complete=$true
   return [ordered]@{parentPid=$parent;childPid=$child;childParentPid=$parent;childKey=$childKey;childPath=$childPath;tempRoots=@($roots);originalPath=$file;logPath=$log;initialChildren=0;finalChildren=0;observedChild=$true;childRetired=$true;parentRetired=$true;firstSeenMs=$firstSeen;lastSeenMs=$lastSeen;firstAbsentMs=$firstAbsent;parentExitedMs=$parentExited;elapsedMs=$elapsed;zeroSamples=$zero+1;censusSamples=$samples;sharingRetries=$sharing;logBytes=$b.Length;logSHA256=$digest;readLease=$true;completeLog=$true;nativeImageSource='QueryFullProcessImageNameW';nativeSameRunnerSid=$true;nativeCreationMatched=$true;nativeRetainedHandleRetired=$true}
  }
  DrainWait $sw
 }
 throw 'original 240-second uninstall drain deadline; no kill or retry'
 }catch{
 # Bounded typed RED diagnostics only. No image path, process command line,
 # token SID or exception text for an unverified/foreign process.
 if(Test-Path -LiteralPath $out -PathType Container){
  $e=$_.Exception;while($e.InnerException){$e=$e.InnerException};$nativeError=if($e-is[ComponentModel.Win32Exception]){$e.NativeErrorCode}else{0}
  WriteReceipt (Join-Path $out 'uninstall-drain-red.json') ([ordered]@{phase=$phase;hresult=[int]$e.HResult;nativeError=[int]$nativeError;parentPid=$parent;observedExactChild=[bool]($child-gt0);nativeQuerySucceeded=[bool]($null-ne$observed);censusSamples=$samples;elapsedMs=DrainTime $sw;rootAliasCount=$roots.Count})
 }
 throw
 }finally{if($observed){$observed.Dispose()}}
}
function InvokeSetup($path,$sha,$name,[bool]$wantSuccess,[bool]$updateMode){
 $file=Safe $path;Must ((Hash $file)-ceq $sha) 'exact installer unchanged before launch';$log=Child (Join-Path $out ($name+'.log')) $out;Must (!(Test-Path -LiteralPath $log)) 'fresh actual setup log';$setupArgs=@('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART','/SP-',("/LOG=`"$log`""));if($updateMode){$setupArgs+='/WEAVEUPDATE'}
 $roots=$null;if($name-ceq'uninstall'){$roots=@(UninstallRoots);Must ($roots.Count-eq$aliasPreflight.Count-and($roots-join '|')-ceq($aliasPreflight-join '|')) 'actual owned native TEMP aliases unchanged from preflight';Must (@(UninstallChildren).Count-eq0) 'preexisting second-phase process'}
 $lease=[IO.File]::Open($file,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read);$proc=$null;$sw=[Diagnostics.Stopwatch]::StartNew()
 try{$lockedHash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($lease)).ToLowerInvariant();Must ($lockedHash-ceq $sha) 'same exact leased setup bytes';$lease.Position=0;$launchUtc=[DateTime]::UtcNow;$proc=Start-Process -FilePath $file -ArgumentList $setupArgs -PassThru -WorkingDirectory (Split-Path $file -Parent);$drain=$null;if($name-ceq 'uninstall'){$lease.Dispose();$lease=$null;$drain=Wait-UninstallDrain $proc $sw $launchUtc $file $log $roots}else{if(!$proc.WaitForExit(240000)){$proc.Kill($true);$null=$proc.WaitForExit(10000);throw 'bounded actual setup timeout; preserve evidence'}};$proc.Refresh();$code=$proc.ExitCode;$retired=!(Test-Path -LiteralPath $file);$postFileSame=if($retired){$false}else{(Hash $file)-ceq $sha};Must ((($code-eq 0)-eq $wantSuccess)-and (Test-Path -LiteralPath $log -PathType Leaf)-and ($postFileSame-or ($name-ceq 'uninstall'-and $retired))) 'actual setup expected outcome or exact input wrong';if($updateMode){Must (!(Select-String -LiteralPath $log -SimpleMatch 'Weave update relaunch requested' -Quiet)) 'silent or failed update must not claim interactive relaunch'}
  $logHash=if($name-ceq'uninstall'){Must ($drain.elapsedMs-le$sw.ElapsedMilliseconds-and$sw.ElapsedMilliseconds-lt240000) 'same original uninstall deadline';WriteReceipt (Join-Path $out 'uninstall-log-drain.json') $drain;$drain.logSHA256}else{Hash $log}
  $steps.Add([ordered]@{name=$name;exitCode=$code;expectedSuccess=$wantSuccess;updateMode=$updateMode;installerSHA256=$sha;postInstallerFile=if($retired){'retired'}else{'same'};elapsedMs=$sw.ElapsedMilliseconds;logSHA256=$logHash})
 }finally{if($proc){$proc.Dispose()};if($lease){$lease.Dispose()}}
}
if (-not ('WeaveRelease.PeTrust' -as [type])) {
    Add-Type @'
using System;
using System.Runtime.InteropServices;
namespace WeaveRelease {
    public static class PeTrust {
        [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Unicode)]
        struct FileInfo {
            public uint size;
            public string filePath;
            public IntPtr file, subject;
        }
        [StructLayout(LayoutKind.Sequential)]
        struct TrustData {
            public uint size;
            public IntPtr policy, sip;
            public uint ui, revocation, choice;
            public IntPtr fileInfo;
            public uint action;
            public IntPtr state, url;
            public uint flags, context;
            public IntPtr settings;
        }
        [DllImport("wintrust.dll", ExactSpelling=true)]
        static extern uint WinVerifyTrust(IntPtr window, ref Guid action, ref TrustData data);

        public static uint Verify(string path, IntPtr readHandle) {
            var file = new FileInfo {size=(uint)Marshal.SizeOf<FileInfo>(),filePath=path,file=readHandle};
            var ptr=Marshal.AllocHGlobal(Marshal.SizeOf<FileInfo>());
            try {
                Marshal.StructureToPtr(file,ptr,false);
                var data=new TrustData {
                    size=(uint)Marshal.SizeOf<TrustData>(),ui=2,choice=1,fileInfo=ptr,flags=0x1000
                };
                var action=new Guid("00AAC56B-CD44-11D0-8CC2-00C04FC295EE");
                return WinVerifyTrust(new IntPtr(-1), ref action, ref data);
            } finally { Marshal.DestroyStructure<FileInfo>(ptr); Marshal.FreeHGlobal(ptr); }
        }
    }
}
'@
}

function ExactSigner($path,$version,$key,$expectedCert){
 # Original public release verifier policy, read-only. No trust root installed or changed.
 $info=[Diagnostics.FileVersionInfo]::GetVersionInfo($path);Must ($null-ne $info.ProductVersion-and $info.ProductVersion.TrimEnd([char]0x20)-ceq $version) 'installer version resource mismatch'
 $lease=[IO.File]::Open($path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read);$rsa=$null;$cert=$null
 try{$sig=Get-AuthenticodeSignature -LiteralPath $path;Must ($sig.SignatureType-ceq 'Authenticode'-and $null-ne $sig.SignerCertificate) 'Authenticode signer required';$cert=$sig.SignerCertificate;$rsa=[Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPublicKey($cert)
  Must ($rsa-and $rsa.KeySize-eq 3072-and [Convert]::ToBase64String($rsa.ExportSubjectPublicKeyInfo())-ceq [Convert]::ToBase64String($key)) 'same deployed K0 RSA key required';$certHash=BytesHash $cert.RawData;Must ($certHash-ceq $expectedCert) 'same exact production signer certificate required'
  $status=[WeaveRelease.PeTrust]::Verify($path,$lease.SafeFileHandle.DangerousGetHandle());Must ($status-eq 0-or ($status-eq 2148204809-and $cert.Subject-ceq $cert.Issuer)) 'exact valid or matching self-issued untrusted root only'
  return [ordered]@{signatureType='Authenticode';status=[long]$status;keySha256=BytesHash $key;certSha256=$certHash;version=$version;selfIssued=($cert.Subject-ceq $cert.Issuer)}
 }finally{if($rsa){$rsa.Dispose()};if($cert){$cert.Dispose()};$lease.Dispose()}
}
