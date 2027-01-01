#Requires -Version 7.4
# PowerShell 7.4+. Use only on the authorized Windows signing machine, after signing and testing the final installer.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Installer,
    [Parameter(Mandatory)][string]$Version,
    [Parameter(Mandatory)][ValidatePattern('^[a-fA-F0-9]{40}$')][string]$Thumbprint,
    [Parameter(Mandatory)][string]$Output,
    # The key installed builds verify with. The legacy stable.txt needs ../src/Weave.Windows/Assets/windows-update-key.der.
    [string]$PublicKey = (Join-Path $PSScriptRoot '../src/Weave.Windows/Assets/windows-update-key-v2.der'),
    # Authenticode publisher of the installer, when it is not the feed signer (the one release that moves between keys).
    [ValidatePattern('^[a-fA-F0-9]{40}$')][string]$InstallerThumbprint = $Thumbprint
)
$ErrorActionPreference = 'Stop'
$installerFile = Get-Item -LiteralPath $Installer
$parsed = [version]$Version
if ($parsed.ToString(3) -cne $Version -or $parsed.Revision -ne -1 -or $parsed.Major -gt 65534 -or $parsed.Minor -gt 65534 -or $parsed.Build -gt 65534) { throw 'Expected canonical major.minor.patch' }
if ($installerFile.Name -cne "Weave-Windows-$Version-x64-Setup.exe" -or $installerFile.Length -le 0 -or $installerFile.Length -gt 512MB) { throw 'Wrong installer name or size' }
# Get-AuthenticodeSignature can collapse unrelated WinVerifyTrust failures into UnknownError.
# Only an intact PE with a matching embedded signer and the precise self-issued-root result is eligible.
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
$outPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Output)
if ([IO.File]::Exists($outPath)) { throw 'Output already exists; use a new staging path.' }
$cert = Get-Item -LiteralPath "Cert:\CurrentUser\My\$Thumbprint"
$pub = $null
$inputLease = $null
$tmpPath = $null
try {
    if (-not $cert.HasPrivateKey -or $cert.NotAfter -le (Get-Date) -or $cert.NotBefore -gt (Get-Date)) { throw 'Unavailable or expired signer' }
    $pin = [IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $PublicKey).ProviderPath)
    $pub = [Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPublicKey($cert)
    if (-not $pub -or $pub.KeySize -lt 2048 -or [Convert]::ToBase64String($pub.ExportSubjectPublicKeyInfo()) -cne [Convert]::ToBase64String($pin)) { throw 'Signer does not match deployed Windows update key' }

    # Keep the verified input bytes stable while signing their digest. Never install a trust root.
    $inputLease = [IO.File]::Open($installerFile.FullName, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
    if ($inputLease.Length -le 0 -or $inputLease.Length -gt 512MB) { throw 'Invalid installer size' }
    # Inno Setup pads its version-string resource with literal ASCII spaces.
    $productVersion = [Diagnostics.FileVersionInfo]::GetVersionInfo($installerFile.FullName).ProductVersion
    if ($null -eq $productVersion -or -not [string]::Equals($productVersion.TrimEnd([char]0x20), $Version, [StringComparison]::Ordinal)) { throw 'Installer version resource disagrees with feed' }
    $signature = Get-AuthenticodeSignature -LiteralPath $installerFile.FullName
    if ($signature.SignatureType -ne 'Authenticode' -or $signature.SignerCertificate.Thumbprint -ne $InstallerThumbprint) { throw 'Expected installer already Authenticode-signed by the enrolled publisher' }
    $status = [WeaveRelease.PeTrust]::Verify($installerFile.FullName,$inputLease.SafeFileHandle.DangerousGetHandle())
    if ($status -ne 0 -and ($status -ne 2148204809 -or $signature.SignerCertificate.Subject -cne $signature.SignerCertificate.Issuer)) {
        throw ('Windows rejected the installer signature (0x{0:X8})' -f $status)
    }
    $inputLease.Position = 0
    $digest = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($inputLease)).ToLowerInvariant()
    $size = $inputLease.Length.ToString([Globalization.CultureInfo]::InvariantCulture)
    $body = "WEAVE-WINDOWS-UPDATE/1`nstable`nwin-x64`n$Version`n$size`n$digest`n"
    $data = [Text.Encoding]::ASCII.GetBytes($body)
    $algo = [Security.Cryptography.HashAlgorithmName]::SHA256
    $padding = [Security.Cryptography.RSASignaturePadding]::Pkcs1
    $private = [Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($cert)
    try { $sig = $private.SignData($data, $algo, $padding) } finally { $private.Dispose() }
    if (-not $pub.VerifyData($data,$sig,$algo,$padding)) { throw 'Signed feed failed self-verification' }
    $tmpPath = Join-Path ([IO.Path]::GetDirectoryName($outPath)) ('.weave-feed-' + [Guid]::NewGuid().ToString('N') + '.tmp')
    $bytes = [Text.Encoding]::ASCII.GetBytes($body+[Convert]::ToBase64String($sig)+"`n")
    $out = [IO.FileStream]::new($tmpPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try { $out.Write($bytes); $out.Flush($true) } finally { $out.Dispose() }
    [IO.File]::Move($tmpPath,$outPath)
} finally {
    if ($tmpPath) { [IO.File]::Delete($tmpPath) }
    if ($inputLease) { $inputLease.Dispose() }
    if ($pub) { $pub.Dispose() }
    $cert.Dispose()
}
