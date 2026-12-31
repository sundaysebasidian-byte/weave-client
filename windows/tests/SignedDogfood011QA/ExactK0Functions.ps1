function Must([bool]$ok,[string]$msg){if(!$ok){throw $msg}}
function Hex($s,[int]$n){return $s-is [string]-and $s-cmatch ('^[0-9a-f]{'+$n+'}$')}
function Canonical([string]$p){Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute exact task path required';$v=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($p));for($a=$v;$a;){if(Test-Path -LiteralPath $a){Must (((Get-Item -LiteralPath $a -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'reparse path rejected'};$n=[IO.Path]::GetDirectoryName($a);if(!$n-or $n-eq $a){break};$a=$n};return $v}
function Child($root,$name){$r=Canonical $root;Must ($name-cmatch '^[a-zA-Z0-9_.-]+$'-and $name-notin @('.','..')) 'exact safe input name';$v=Canonical (Join-Path $r $name);Must ([IO.Path]::GetDirectoryName($v)-ieq $r) 'exact same-directory input';return $v}
function Hash([string]$p){return (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function BytesHash([byte[]]$b){return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($b)).ToLowerInvariant()}
function IntVal($x){return $x-is [int]-or $x-is [long]}
function PinFile($p,$bytes,$sha){Must ((IntVal $bytes)-and $bytes-gt 0-and $bytes-le 512MB-and (Hex $sha 64)) 'invalid exact file pin';$v=Get-Item -LiteralPath (Canonical $p) -Force;Must (!$v.PSIsContainer-and $v.Length-eq $bytes-and (Hash $p)-ceq $sha) 'exact file byte pin mismatch'}
function ExactFields($v,[string[]]$names){Must ($null-ne $v-and @($v.PSObject.Properties.Name).Count-eq $names.Count-and @($v.PSObject.Properties.Name|Where-Object{$_-cnotin $names}).Count-eq 0) 'exact immutable intake field roster'}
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
