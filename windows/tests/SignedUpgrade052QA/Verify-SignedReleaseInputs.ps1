# Read-only verification of content-addressed signed installer inputs. No key/certificate store writes.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$IntakePath,[Parameter(Mandatory)][string]$IntakeSha256,[Parameter(Mandatory)][string]$InputDirectory,[Parameter(Mandatory)][string]$Workspace)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Must([bool]$ok,[string]$msg){if(!$ok){throw $msg}}
function Hex($s,[int]$n){return $s-is [string]-and $s-cmatch ('^[0-9a-f]{'+$n+'}$')}
function Canonical([string]$p){Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute exact task path required';$v=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($p));for($a=$v;$a;){if(Test-Path -LiteralPath $a){Must (((Get-Item -LiteralPath $a -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'reparse path rejected'};$n=[IO.Path]::GetDirectoryName($a);if(!$n-or $n-eq $a){break};$a=$n};return $v}
function Child($root,$name){$r=Canonical $root;Must ($name-cmatch '^[a-zA-Z0-9_.-]+$'-and $name-notin @('.','..')) 'exact safe input name';$v=Canonical (Join-Path $r $name);Must ([IO.Path]::GetDirectoryName($v)-ieq $r) 'exact same-directory input';return $v}
function Hash([string]$p){return (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function BytesHash([byte[]]$b){return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($b)).ToLowerInvariant()}
function IntVal($x){return $x-is [int]-or $x-is [long]}
function PinFile($p,$bytes,$sha){Must ((IntVal $bytes)-and $bytes-gt 0-and $bytes-le 512MB-and (Hex $sha 64)) 'invalid exact file pin';$v=Get-Item -LiteralPath (Canonical $p) -Force;Must (!$v.PSIsContainer-and $v.Length-eq $bytes-and (Hash $p)-ceq $sha) 'exact file byte pin mismatch'}
function ExactFields($v,[string[]]$names){Must ($null-ne $v-and @($v.PSObject.Properties.Name).Count-eq $names.Count-and @($v.PSObject.Properties.Name|Where-Object{$_-cnotin $names}).Count-eq 0) 'exact immutable intake field roster'}
function Read-Intake($path,$sha){
 Must (Hex $sha 64) 'immutable intake digest required';$p=Canonical $path;$f=Get-Item -LiteralPath $p -Force;Must (!$f.PSIsContainer-and $f.Length-gt 0-and $f.Length-le 32768-and (Hash $p)-ceq $sha) 'exact bounded intake required';$raw=[IO.File]::ReadAllText($p,[Text.UTF8Encoding]::new($false,$true));$doc=[Text.Json.JsonDocument]::Parse($raw)
 try{function Scan($el){if($el.ValueKind-eq [Text.Json.JsonValueKind]::Object){$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal);foreach($v in $el.EnumerateObject()){Must ($seen.Add($v.Name)) 'duplicate JSON key';Scan $v.Value}}elseif($el.ValueKind-eq [Text.Json.JsonValueKind]::Array){foreach($v in $el.EnumerateArray()){Scan $v}}};Scan $doc.RootElement}finally{$doc.Dispose()}
 $i=$raw|ConvertFrom-Json -DateKind String;ExactFields $i @('schema','repository','productCommit','productTree','qaRef','version','candidate','failureFixture','sourcePins')
 Must ($i.schema-ceq 'weave-signed-upgrade-intake-v1'-and $i.repository-ceq 'sundaysebasidian-byte/weave-client'-and (Hex $i.productCommit 40)-and (Hex $i.productTree 40)-and $i.qaRef-cmatch '^refs/heads/windows/qa-signed-upgrade-[a-z0-9-]+$'-and $i.version-ceq '0.5.6') 'exact approved release intake identity'
 ExactFields $i.candidate @('file','bytes','sha256','feedFile','feedBytes','feedSha256','signerCertSha256','signerKeySha256','unsignedBuildSha256','ordinaryBuildRunId','signingReceiptSha256','buildCommit','buildTree')
 $c=$i.candidate;Must ($c.file-ceq 'Weave-Windows-0.5.6-x64-Setup.exe'-and $c.feedFile-ceq 'candidate-stable.txt'-and (IntVal $c.bytes)-and $c.bytes-gt 0-and $c.bytes-le 512MB-and (IntVal $c.feedBytes)-and $c.feedBytes-gt 0-and $c.feedBytes-le 4096-and (Hex $c.sha256 64)-and (Hex $c.feedSha256 64)-and (Hex $c.signerCertSha256 64)-and $c.signerKeySha256-ceq '2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873'-and (Hex $c.unsignedBuildSha256 64)-and $c.ordinaryBuildRunId-cmatch '^[0-9]+$'-and (Hex $c.signingReceiptSha256 64)-and $c.buildCommit-ceq'81e8d434278b960d7fe6e63e7125dec0b7148444'-and $c.buildTree-ceq $i.productTree-and $c.buildTree-ceq'55110db98d68fde705919bce7d228f7017d5bb07') 'exact signed candidate/signing receipt identity'
 ExactFields $i.failureFixture @('file','bytes','sha256','productCommit','syntheticOnly');$f=$i.failureFixture;Must ($f.file-ceq 'Weave-Windows-synthetic-failure-test.exe'-and (IntVal $f.bytes)-and $f.bytes-gt 0-and $f.bytes-le 512MB-and (Hex $f.sha256 64)-and $f.productCommit-ceq $i.productCommit-and $f.syntheticOnly-is [bool]-and $f.syntheticOnly) 'exact isolated candidate synthetic failure fixture'
 ExactFields $i.sourcePins @('Verify-SignedReleaseInputs.ps1','Test-SignedReleaseUpgrade.ps1','Probe-ReleaseGui.ps1','verify_release_feed.py','verify_signed_upgrade_raw.py','Test-PairedTheme.ps1','LiveOldGui.ps1','LegacyTrayExit.ps1','OwnerCloseQa.cs','Test-OwnerCloseQa.ps1','Prepare-OwnerCloseQa.ps1','prior-pair-proof.json');foreach($x in $i.sourcePins.PSObject.Properties){Must (Hex $x.Value 64) 'exact reviewed controller pin'}
 return $i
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
function ExactGit($root,[string[]]$argv){$r=@(& git -C $root @argv);Must ($LASTEXITCODE-eq 0-and $r.Count-eq 1-and (Hex $r[0] 40)) 'exact Git object';return [string]$r[0]}
function VerifyInputs($i,$root,$work){
 $old=Child $root 'Weave-Windows-0.5.5-x64-Setup.exe';$oldFeed=Child $root 'old-stable.txt';$new=Child $root $i.candidate.file;$feed=Child $root $i.candidate.feedFile;$fixture=Child $root $i.failureFixture.file;$der=Child $root 'deployed-K0.der'
 PinFile $old 105976560 '5fc1f9742e40821b3f096a2aba04a2b34b71a28d374487377ba0b57a700eaf4e';PinFile $oldFeed 632 '31fd72df5b63d3f84ae0964536f668a52902436dea75d567c1fef159a8be030c';PinFile $der 422 '2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873';PinFile $new $i.candidate.bytes $i.candidate.sha256;PinFile $feed $i.candidate.feedBytes $i.candidate.feedSha256;PinFile $fixture $i.failureFixture.bytes $i.failureFixture.sha256
 $key=[IO.File]::ReadAllBytes($der);$cert=$i.candidate.signerCertSha256;$oldSig=ExactSigner $old '0.5.5' $key $cert;$newSig=ExactSigner $new '0.5.6' $key $cert
 Must ((Get-AuthenticodeSignature -LiteralPath $fixture).Status-ceq 'NotSigned'-and [Diagnostics.FileVersionInfo]::GetVersionInfo($fixture).ProductVersion.TrimEnd([char]0x20)-ceq '0.5.6') 'explicitly unsigned synthetic candidate failure fixture required'
 $actual=Join-Path $work 'windows/src/Weave.Windows.Core/WindowsUpdate.cs';PinFile $actual 7264 '7c9f64e3a79280d0584d37b7c81705b3eb4578d45ecf439d73c308338544501d';Must ((ExactGit $work @('hash-object','--no-filters',$actual))-ceq 'fd09bf1602784ed0b90aeb7b842cbc8100cf9c23') 'actual old/current identical deployed parser'
 $currentDer=Join-Path $work 'windows/src/Weave.Windows/Assets/windows-update-key.der';PinFile $currentDer 422 '2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873'
 # Lightweight exact source-linked probe compile only; no full application rebuild or network restore.
 $sourceNames=@('windows/tests/Weave.UpdateProbe/Weave.UpdateProbe.csproj','windows/tests/Weave.UpdateProbe/Program.cs','windows/src/Weave.Windows.Core/WindowsUpdate.cs','windows/src/Weave.Windows.Core/UpdateFiles.cs','windows/src/Weave.Windows.Core/WindowsUpdatePreference.cs','windows/src/Weave.Windows.Core/AtomicFile.cs')
 foreach($file in $sourceNames){$actualPath=Canonical (Join-Path $work $file);Must ((ExactGit $work @('hash-object','--no-filters',$actualPath))-ceq (ExactGit $work @('rev-parse',('HEAD:'+$file)))) 'exact updater source-linked input'}
 $build=Child (Canonical $env:RUNNER_TEMP) 'weave-signed-upgrade-probe-build'
 Must (!(Test-Path -LiteralPath $build)) 'fresh isolated updater SDK config';New-Item -ItemType Directory -Path $build|Out-Null;$nuget=Child $build 'NuGet.Config';[IO.File]::WriteAllText($nuget,'<configuration><packageSources><clear /></packageSources></configuration>',[Text.UTF8Encoding]::new($false));$project=Canonical (Join-Path $work 'windows/tests/Weave.UpdateProbe/Weave.UpdateProbe.csproj')
 & dotnet restore $project --configfile $nuget --disable-parallel|Out-Host;Must ($LASTEXITCODE-eq 0) 'actual offline source-linked probe restore';& dotnet build $project -c Release --no-restore --no-incremental|Out-Host;Must ($LASTEXITCODE-eq 0) 'actual source-linked probe build';$probe=Join-Path $work 'windows/tests/Weave.UpdateProbe/bin/Release/net10.0/Weave.UpdateProbe.dll';Must (Test-Path -LiteralPath $probe -PathType Leaf) 'actual source-linked build output';$probeSHA=Hash $probe
 foreach($pair in @(@($oldFeed,$old,'0.5.5',105976560),@($feed,$new,'0.5.6',$i.candidate.bytes))){
  # Existing production source-linked exact updater parser+AcquireVerified; no candidate URL override or trust bypass. Run existing built probe under exact product checkout, not a reconstructed parser.
  Must ((Hash $probe)-ceq $probeSHA) 'actual source-linked probe unchanged';$lines=@(& dotnet $probe --verify $pair[0] $pair[1] $der);Must ($LASTEXITCODE-eq 0-and $lines.Count-eq 1-and $lines[0]-ceq ('Verified Windows x64 stable '+$pair[2]+', '+$pair[3]+' bytes.')) 'actual deployed updater parser/package proof failed'
 }
 # The root's independently reviewed release-feed verifier is kept intact for actual public metadata/readback. No fake public release metadata is supplied for a private candidate. Actual deployed parser plus native K0 Authenticode above are both mandatory here.
 return [ordered]@{old=$old;candidate=$new;failure=$fixture;oldSigner=$oldSig;newSigner=$newSig;oldSHA256=Hash $old;newSHA256=Hash $new;oldFeedSHA256=Hash $oldFeed;newFeedSHA256=Hash $feed;candidateParserActual=$true;oldParserActual=$true;sourceIdenticalToDeployed=$true;probeSHA256=$probeSHA;probeSourceExact=$true;syntheticFailureOnly=$true}
}
if($env:GITHUB_ACTIONS-cne 'true'-or $env:RUNNER_OS-cne 'Windows'-or $env:GITHUB_RUN_ATTEMPT-cne '1'-or $env:GITHUB_EVENT_NAME-cne 'push'){throw 'signed upgrade actual input verifier restricted to first disposable hosted Windows QA'}
$root=Canonical $InputDirectory;$work=Canonical $Workspace;Must ($root-ieq (Canonical (Join-Path $env:RUNNER_TEMP 'weave-signed-upgrade-input'))-and $work-ieq (Canonical $env:GITHUB_WORKSPACE)) 'exact isolated roots';$i=Read-Intake $IntakePath $IntakeSha256;Must ($env:GITHUB_REPOSITORY-ceq $i.repository-and $env:GITHUB_REF-ceq $i.qaRef-and (ExactGit $work @('rev-parse','HEAD'))-ceq $env:GITHUB_SHA-and (ExactGit $work @('rev-parse','HEAD^'))-ceq $i.productCommit-and (ExactGit $work @('rev-parse',($i.productCommit+'^{tree}')))-ceq $i.productTree) 'exact actual product/QA branch binding'
VerifyInputs $i $root $work
