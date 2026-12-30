$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Must([bool]$ok,[string]$why){if(!$ok){throw $why}}
function HashBytes([byte[]]$b){return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($b)).ToLowerInvariant()}
function HashFile([string]$p){return (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
$parent='99214d6860c18e53525acc8e801bd50cf4ed0320'
Must ($env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_REPOSITORY-ceq'sundaysebasidian-byte/weave-client'-and$env:GITHUB_EVENT_NAME-ceq'push'-and$env:GITHUB_REF-ceq'refs/heads/windows/qa-053-synthetic-pe-1230-ossl216'-and$env:GITHUB_RUN_ATTEMPT-ceq'1') 'isolated first hosted native test only'
$ws=(Resolve-Path -LiteralPath $env:GITHUB_WORKSPACE).Path;$runner=(Resolve-Path -LiteralPath $env:RUNNER_TEMP).Path
$row=@(& git -C $ws rev-list --parents -n1 HEAD);Must ($LASTEXITCODE-eq0-and$row.Count-eq1-and$row[0]-ceq($env:GITHUB_SHA+' '+$parent)) 'exact sole parent'
$wantFiles=@('.github/workflows/windows-synthetic-pe-pilot.yml','windows/tests/CloudSigningPilot/create-fixtures.sh','windows/tests/CloudSigningPilot/pe_payload.py','windows/tests/CloudSigningPilot/sign-pilot.sh','windows/tests/CloudSigningPilot/verify-native.ps1')
$files=@(& git -C $ws diff --name-only $parent HEAD);Must ($LASTEXITCODE-eq0-and$files.Count-eq5-and(@($files|Sort-Object -CaseSensitive)-join'|')-ceq(@($wantFiles|Sort-Object -CaseSensitive)-join'|')) 'exact isolated source paths'
foreach($f in $files){$a=@(& git -C $ws rev-parse ('HEAD:'+$f));$b=@(& git -C $ws hash-object --no-filters (Join-Path $ws $f));Must ($LASTEXITCODE-eq0-and$a.Count-eq1-and$b.Count-eq1-and$a[0]-ceq$b[0]) 'tracked fixture code exact'}
$ev=Get-Content -LiteralPath $env:GITHUB_EVENT_PATH -Raw|ConvertFrom-Json -DateKind String
Must ($ev.repository.full_name-ceq$env:GITHUB_REPOSITORY-and$ev.ref-ceq$env:GITHUB_REF-and$ev.before-ceq$parent-and$ev.after-ceq$env:GITHUB_SHA-and$ev.created-is[bool]-and!$ev.created-and$ev.deleted-is[bool]-and!$ev.deleted-and$ev.forced-is[bool]-and!$ev.forced) 'exact nonforce event'
$fixtureRoot=Join-Path $runner 'weave-synthetic-pe-received';$out=Join-Path $runner 'weave-synthetic-pe-native-result'
Must ((Test-Path -LiteralPath $fixtureRoot -PathType Container)-and!((Get-Item -LiteralPath $fixtureRoot -Force).Attributes-band[IO.FileAttributes]::ReparsePoint)-and!(Test-Path -LiteralPath $out)) 'fresh exact owned fixture roots'
$children=@(Get-ChildItem -LiteralPath $fixtureRoot -Force);$names=@('unsigned-1.exe','unsigned-2.exe','signed-1.exe','signed-2.exe','public-cert.der','public-key.der','feed-1.txt','feed-2.txt','linux-receipt.json')
Must ($children.Count-eq9-and(@($children.Name|Sort-Object -CaseSensitive)-join'|')-ceq(@($names|Sort-Object -CaseSensitive)-join'|')-and@($children|Where-Object {$_.PSIsContainer-or($_.Attributes-band[IO.FileAttributes]::ReparsePoint)-or$_.Length-le0-or$_.Length-gt512KB}).Count-eq0) 'exact bounded public-only members'
$receipt=Get-Content -LiteralPath (Join-Path $fixtureRoot 'linux-receipt.json') -Raw|ConvertFrom-Json -DateKind String
Must ($receipt.schema-ceq'weave-synthetic-cloud-pe-linux-v1'-and$receipt.head-ceq$env:GITHUB_SHA-and$receipt.runId-ceq$env:GITHUB_RUN_ID-and$receipt.authenticatedUpstreamArchiveSHA256-ceq'109c711ac07fc2ce1e3756d6247d92bbf23e55c4aa809a4b34cca3c4f2913fc6'-and$receipt.publisherPrimaryFingerprint-ceq'AC915EA30645D9D3D4DAE4FEB1048932DD3AAAA3'-and$receipt.manifestAndArchiveGpgVerified-is[bool]-and$receipt.manifestAndArchiveGpgVerified-and$receipt.encryptedDisposableBackupRecoveryPublicKeyExact-is[bool]-and$receipt.encryptedDisposableBackupRecoveryPublicKeyExact-and$receipt.disposablePrivateTempRetired-is[bool]-and$receipt.disposablePrivateTempRetired-and$receipt.fixtures.Count-eq2) 'exact same run Linux synthetic receipt'
$certBytes=[IO.File]::ReadAllBytes((Join-Path $fixtureRoot 'public-cert.der'));$keyBytes=[IO.File]::ReadAllBytes((Join-Path $fixtureRoot 'public-key.der'));$cert=[Security.Cryptography.X509Certificates.X509Certificate2]::new($certBytes)
Must ((HashBytes $certBytes)-ceq$receipt.certificateSHA256-and(HashBytes $keyBytes)-ceq$receipt.spkiSHA256-and$cert.Subject-ceq$cert.Issuer-and$cert.Subject-ceq'CN=Weave synthetic QA only'-and$cert.NotBefore-le(Get-Date)-and$cert.NotAfter-gt(Get-Date)) 'disposable public cert/SPKI exact'
$key=[Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPublicKey($cert)
Must ($key.KeySize-eq3072-and(HashBytes ($key.ExportSubjectPublicKeyInfo()))-ceq$receipt.spkiSHA256) 'exact RSA3072 synthetic cert/key'
# Same query-only WinVerifyTrust ABI as existing release controller; no
# trust store mutation and no fixture execution.
Add-Type @'
using System;
using System.Runtime.InteropServices;
namespace WeaveSyntheticNative {
    public static class PeTrust {
        [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Unicode)]
        struct FileInfo { public uint size; public string filePath; public IntPtr file, subject; }
        [StructLayout(LayoutKind.Sequential)]
        struct TrustData {
            public uint size; public IntPtr policy, sip; public uint ui, revocation, choice;
            public IntPtr fileInfo; public uint action; public IntPtr state, url;
            public uint flags, context; public IntPtr settings;
        }
        [DllImport("wintrust.dll", ExactSpelling=true)]
        static extern uint WinVerifyTrust(IntPtr window, ref Guid action, ref TrustData data);
        public static uint Verify(string path, IntPtr readHandle) {
            var file=new FileInfo {size=(uint)Marshal.SizeOf<FileInfo>(),filePath=path,file=readHandle};
            var ptr=Marshal.AllocHGlobal(Marshal.SizeOf<FileInfo>());
            try {
                Marshal.StructureToPtr(file,ptr,false);
                var data=new TrustData {size=(uint)Marshal.SizeOf<TrustData>(),ui=2,choice=1,fileInfo=ptr,flags=0x1000};
                var action=new Guid("00AAC56B-CD44-11D0-8CC2-00C04FC295EE");
                return WinVerifyTrust(new IntPtr(-1),ref action,ref data);
            } finally {Marshal.DestroyStructure<FileInfo>(ptr);Marshal.FreeHGlobal(ptr);}
        }
    }
}
'@
function TestNativeTrust([string]$path){
 $f=[IO.File]::Open($path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
 try{return [WeaveSyntheticNative.PeTrust]::Verify($path,$f.SafeFileHandle.DangerousGetHandle())}finally{$f.Dispose()}
}
function CheckFeed([string]$p,[string]$version,[long]$size,[string]$digest,$rsa){
 $raw=[IO.File]::ReadAllBytes($p);Must ($raw.Length-le4096-and@($raw|Where-Object {$_-ne10-and($_-lt32-or$_-gt126)}).Count-eq0) 'exact canonical printable ASCII'
 $txt=[Text.Encoding]::ASCII.GetString($raw);$l=$txt.Split("`n")
 Must ($l.Count-eq8-and$l[7]-ceq''-and$l[0]-ceq'WEAVE-WINDOWS-UPDATE/1'-and$l[1]-ceq'stable'-and$l[2]-ceq'win-x64'-and$l[3]-ceq$version-and$l[4]-ceq$size.ToString([Globalization.CultureInfo]::InvariantCulture)-and$l[5]-ceq$digest) 'exact synthetic feed binds signed PE'
 $sig=[Convert]::FromBase64String($l[6]);Must ($sig.Length-eq384-and[Convert]::ToBase64String($sig)-ceq$l[6]) 'canonical signature'
 $body=[Text.Encoding]::ASCII.GetBytes(($l[0..5]-join"`n")+"`n")
 Must ($rsa.VerifyData($body,$sig,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)) 'actual exact synthetic feed cryptographic signature'
 $body[0]=$body[0]-bxor1;Must (!$rsa.VerifyData($body,$sig,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)) 'modified feed rejected'
}
New-Item -ItemType Directory -Path $out|Out-Null
$temp=Join-Path $runner ('weave-pe-native-'+[Guid]::NewGuid().ToString('N'));New-Item -ItemType Directory -Path $temp|Out-Null
$rows=[Collections.Generic.List[object]]::new()
try{
 for($i=1;$i-le2;$i++){
  $row=$receipt.fixtures[$i-1];$v="0.0.900$i";$un=Join-Path $fixtureRoot "unsigned-$i.exe";$sg=Join-Path $fixtureRoot "signed-$i.exe"
  Must ($row.index-eq$i-and$row.version-ceq$v-and$row.linuxVerify-is[bool]-and$row.linuxVerify-and$row.tamperedDenied-is[bool]-and$row.tamperedDenied-and$row.wrongCertDenied-is[bool]-and$row.wrongCertDenied-and$row.unsignedDenied-is[bool]-and$row.unsignedDenied-and$row.actualPayloadUnchanged-is[bool]-and$row.actualPayloadUnchanged-and(HashFile $un)-ceq$row.unsignedSha256-and(HashFile $sg)-ceq$row.signedSha256-and(Get-Item -LiteralPath $un).Length-eq$row.unsignedBytes-and(Get-Item -LiteralPath $sg).Length-eq$row.signedBytes) 'exact signed and unsigned public fixture bytes'
  Must ([Diagnostics.FileVersionInfo]::GetVersionInfo($un).ProductVersion-ceq$v-and[Diagnostics.FileVersionInfo]::GetVersionInfo($sg).ProductVersion-ceq$v) 'actual native version resources unchanged'
  $pair=@(& python -X utf8 (Join-Path $PSScriptRoot 'pe_payload.py') pair $un $sg);Must ($LASTEXITCODE-eq0-and$pair.Count-eq1) 'independent actual unchanged PE payload'
  $p=$pair[0]|ConvertFrom-Json;Must ($p.normalizedPayloadSHA256-ceq$row.normalizedPayloadSHA256-and$p.certificateOffset-eq$row.certificateOffset-and$p.certificateTableBytes-eq$row.certificateTableBytes) 'actual independent exact normalized PE digest'
  $signature=Get-AuthenticodeSignature -LiteralPath $sg
  Must ($signature.SignatureType-ceq'Authenticode'-and$null-ne$signature.SignerCertificate-and(HashBytes $signature.SignerCertificate.RawData)-ceq$receipt.certificateSHA256) 'actual Authenticode leaf same public disposable certificate'
  $valid=TestNativeTrust $sg;Must ($valid-eq0-or$valid-eq[uint32]2148204809) 'actual native WinVerifyTrust intact or exact self-issued untrusted root only'
  $bad=Join-Path $temp "tampered-$i.exe";& python -X utf8 (Join-Path $PSScriptRoot 'pe_payload.py') tamper $sg $bad;Must ($LASTEXITCODE-eq0-and(Test-Path -LiteralPath $bad)) 'actual fixture tamper generated'
  $badNative=TestNativeTrust $bad;$unsignedNative=TestNativeTrust $un
  Must ($badNative-ne0-and$badNative-ne[uint32]2148204809-and$unsignedNative-ne0-and$unsignedNative-ne[uint32]2148204809) 'actual native rejects tampered and unsigned'
  $feed=Join-Path $fixtureRoot "feed-$i.txt";Must ((HashFile $feed)-ceq$row.feedSHA256) 'actual exact feed digest'
  CheckFeed $feed $v $row.signedBytes $row.signedSha256 $key
  $rows.Add([ordered]@{index=$i;version=$v;unsignedSha256=$row.unsignedSha256;signedSha256=$row.signedSha256;normalizedPayloadSHA256=$p.normalizedPayloadSHA256;certificateSHA256=$receipt.certificateSHA256;winVerifyTrust=[long]$valid;tamperedNative=[long]$badNative;unsignedNative=[long]$unsignedNative;authenticodeSameLeaf=$true;feedValid=$true;tamperedFeedDenied=$true;sourcePEUnchanged=$true})
 }
 Must ($rows.Count-eq2-and$rows[0].signedSha256-cne$rows[1].signedSha256) 'two distinct synthetic fixtures actual native'
}
finally{
 $key.Dispose();$cert.Dispose();foreach($n in @('tampered-1.exe','tampered-2.exe')){$p=Join-Path $temp $n;if(Test-Path -LiteralPath $p){[IO.File]::Delete($p)}};[IO.Directory]::Delete($temp,$false)
}
[ordered]@{schema='weave-synthetic-cloud-pe-native-v1';scope='actual native verification of two disposable synthetic PE fixtures, never run, no production trust';head=$env:GITHUB_SHA;runId=$env:GITHUB_RUN_ID;linuxReceiptSHA256=HashFile (Join-Path $fixtureRoot 'linux-receipt.json');certificateSHA256=$receipt.certificateSHA256;SPKISHA256=$receipt.spkiSHA256;fixtures=$rows;actualNativeTwo=$true;noTrustStoreMutation=$true;noFixtureExecution=$true}|ConvertTo-Json -Depth 8|Set-Content -LiteralPath (Join-Path $out 'native-receipt.json') -Encoding utf8
