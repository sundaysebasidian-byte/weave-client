# Called only inside Test-Installer's opt-in same-repository hosted PR lane.
# This regression exercises a real old signed setup and a locally built UNSIGNED candidate;
# it is not an automatic update, Publisher/UAC, feed publishing, or production-signing test.
function Invoke-CrossVersionInstallerFixture {
    param([string] $SuiteRoot, [string] $InstallRoot, [string] $ResultsRoot,
          [string] $Candidate, [string] $FixtureFailure, [string] $Commit)
    $oldVersion = '0.5.1'
    $oldDigest = '50cf8a603abd775dbe22ce85639dab98ba34fd919c06f9332d3e8db1e00199d6'
    $candidateVersion = [Diagnostics.FileVersionInfo]::GetVersionInfo($Candidate).ProductVersion.Trim()
    if ($candidateVersion -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+$' -or
        [version]$candidateVersion -le [version]$oldVersion -or
        (Split-Path $Candidate -Leaf) -cne "Weave-Windows-$candidateVersion-x64-Setup.exe") {
        throw 'Cross-version fixture requires a strictly newer, version-matched installer.'
    }
    if ((Get-AuthenticodeSignature -LiteralPath $Candidate).Status -ne 'NotSigned' -or
        (Get-AuthenticodeSignature -LiteralPath $FixtureFailure).Status -ne 'NotSigned') {
        throw 'Only locally built unsigned test candidates belong in this rehearsal.'
    }
    $candidateHash = (Get-FileHash -LiteralPath $Candidate -Algorithm SHA256).Hash
    $faultHash = (Get-FileHash -LiteralPath $FixtureFailure -Algorithm SHA256).Hash

    $stage = Join-Path $env:RUNNER_TEMP ('weave-cross-version-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $stage | Out-Null
    $old = Join-Path $stage 'Weave-Windows-0.5.1-x64-Setup.exe'
    $pubPath = Join-Path $SuiteRoot 'src\Weave.Windows\Assets\windows-update-key.der'
    $oldFeed = Join-Path $PSScriptRoot 'public-windows-0.5.1-stable.txt'
    $probe = Join-Path $PSScriptRoot 'Weave.UpdateProbe\Weave.UpdateProbe.csproj'
    dotnet run --project $probe --configuration Release -- --stage-public-stable-051 $oldFeed $old $pubPath
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $old -PathType Leaf)) { throw 'Signed old release fetch failed.' }
    if ((Get-Item -LiteralPath $old).Length -ne 105592976 -or
        (Get-FileHash -LiteralPath $old -Algorithm SHA256).Hash.ToLowerInvariant() -cne $oldDigest -or
        [Diagnostics.FileVersionInfo]::GetVersionInfo($old).ProductVersion.Trim() -cne $oldVersion) {
        throw 'The old installer does not match the published stable bytes.'
    }
    # The signed feed plus fixed known digest/length verifies the exact artifact.
    # This confirms the Authenticode signer identity without changing OS trust or
    # accepting any installer other than those bytes. Report OS trust separately.
    $oldAuthenticode = Get-AuthenticodeSignature -LiteralPath $old
    if ($oldAuthenticode.SignatureType -ne 'Authenticode' -or -not $oldAuthenticode.SignerCertificate) {
        throw 'The expected embedded public installer signer was not available.'
    }
    $rsa = [Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPublicKey($oldAuthenticode.SignerCertificate)
    if (-not $rsa) { throw 'The old Authenticode signer is not RSA.' }
    try {
        if ([Convert]::ToBase64String($rsa.ExportSubjectPublicKeyInfo()) -cne
            [Convert]::ToBase64String([IO.File]::ReadAllBytes($pubPath))) {
            throw 'The old installer signer differs from the pinned public key.'
        }
    } finally { $rsa.Dispose() }

    $history = Join-Path $InstallRoot 'setup-history'
    $pending = Join-Path $InstallRoot 'setup-pending.txt'
    $pendingNew = Join-Path $InstallRoot 'setup-pending.new'
    $record = [ordered]@{ scope = 'old-production-bytes-to-unsigned-candidate-machine-transaction-only'; sourceCommit = $Commit;
        githubRun = $env:GITHUB_RUN_ID; githubAttempt = $env:GITHUB_RUN_ATTEMPT; oldVersion = $oldVersion; oldSha256 = $oldDigest;
        oldAuthenticodeStatus = [string]$oldAuthenticode.Status; candidateVersion = $candidateVersion; candidateSha256 = $candidateHash;
        fixtureSha256 = $faultHash; rollbackObserved = $false; upgradeObserved = $false;
        productionFeedUpdateVerified = $false; actualUACOrRelaunchVerified = $false }

    function Assert-NoPendingInstallerTransaction {
        if ((Test-Path -LiteralPath $pending) -or (Test-Path -LiteralPath $pendingNew)) { throw 'Installer left recovery pending.' }
    }
    # Fixed, read-only diagnostics for the disposable cross-version runner only.
    # Artifact records values/types and file digests, never registry exports, file contents, or other profile data.
    function Get-FixedAppsRollbackFacts {
        $result = [ordered]@{ present = $false; values = [ordered]@{}; files = [ordered]@{} }
        $view = [Microsoft.Win32.RegistryKey]::OpenBaseKey([Microsoft.Win32.RegistryHive]::LocalMachine, [Microsoft.Win32.RegistryView]::Registry64)
        try {
            $key = $view.OpenSubKey('SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\{C6EC73B9-A01E-493F-A9E3-BC1747C219F1}_is1', $false)
            if ($key) {
                try {
                    $result.present = $true
                    $names = $key.GetValueNames()
                    foreach ($name in @('DisplayName', 'DisplayVersion', 'Publisher', 'InstallLocation', 'DisplayIcon',
                        'UninstallString', 'QuietUninstallString', 'Inno Setup: App Path', 'Inno Setup: Setup Version',
                        'VersionMajor', 'VersionMinor', 'EstimatedSize', 'NoModify', 'NoRepair', 'NoRemove')) {
                        if ($name -notin $names) { $result.values[$name] = [ordered]@{ state = 'absent' }; continue }
                        $kind = [string]$key.GetValueKind($name)
                        if ($kind -notin @('String', 'ExpandString', 'DWord', 'QWord')) {
                            $result.values[$name] = [ordered]@{ state = 'unsupported'; kind = $kind }; continue
                        }
                        $raw = [string]$key.GetValue($name, $null, [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)
                        if ($raw.Length -gt 4096) { $result.values[$name] = [ordered]@{ state = 'unsupported'; kind = $kind }; continue }
                        $result.values[$name] = [ordered]@{ state = 'present'; kind = $kind; raw = $raw }
                    }
                } finally { $key.Dispose() }
            }
        } finally { $view.Dispose() }

        # Never enumerate unrelated files. Stop before hashing files under redirected ancestors.
        foreach ($parent in @($InstallRoot, (Join-Path $InstallRoot 'setup'))) {
            if (Test-Path -LiteralPath $parent -PathType Container) {
                $parentItem = Get-Item -LiteralPath $parent -Force
                if ($parentItem.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unsafe installer evidence directory.' }
            }
        }
        foreach ($relative in @('unins000.exe', 'unins000.dat', 'unins000.msg', 'setup\Weave.Setup.exe')) {
            $path = Join-Path $InstallRoot $relative
            if (-not (Test-Path -LiteralPath $path)) { $result.files[$relative] = [ordered]@{ state = 'absent' }; continue }
            $item = Get-Item -LiteralPath $path -Force
            if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
                $item.Length -lt 1 -or $item.Length -gt 64MB) {
                $result.files[$relative] = [ordered]@{ state = 'unsupported' }; continue
            }
            $result.files[$relative] = [ordered]@{ state = 'present'; bytes = $item.Length
                sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() }
        }
        return $result
    }

    $appsEvidence = [ordered]@{ schema = 'weave-cross-version-arp-evidence-v1'; sourceCommit = $Commit
        githubRun = $env:GITHUB_RUN_ID; githubAttempt = $env:GITHUB_RUN_ATTEMPT
        baseline = $null; afterVerifiedOldService = $null }
    $appsEvidencePath = Join-Path $ResultsRoot 'cross-version-arp-evidence.json'
    function Save-FixedAppsRollbackFacts {
        $appsEvidence | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $appsEvidencePath
    }
    function Assert-ObservedInstallerFileFacts($Facts) {
        if (-not $Facts.present -or @($Facts.values.Values | Where-Object { $_.state -eq 'unsupported' }).Count -or
            @($Facts.files.Values | Where-Object { $_.state -eq 'unsupported' }).Count) {
            throw 'Cannot prove the typed fixed-AppId and owned uninstall-file rollback scope.'
        }
        foreach ($relative in @('unins000.exe', 'unins000.dat', 'setup\Weave.Setup.exe')) {
            if ($Facts.files[$relative].state -ne 'present') { throw 'A required owned uninstall file was not observed.' }
        }
    }

    function Get-UpgradeAppsSnapshot([string] $Version, [string] $GuiPath) {
        $apps = [Microsoft.Win32.RegistryKey]::OpenBaseKey([Microsoft.Win32.RegistryHive]::LocalMachine, [Microsoft.Win32.RegistryView]::Registry64)
        try {
            $key = $apps.OpenSubKey('SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\{C6EC73B9-A01E-493F-A9E3-BC1747C219F1}_is1')
            if (-not $key) { throw 'Expected Apps registration not found.' }
            try {
                $view = [ordered]@{}
                foreach ($name in @('DisplayName', 'DisplayVersion', 'Publisher', 'InstallLocation', 'DisplayIcon', 'UninstallString', 'QuietUninstallString')) {
                    $view[$name] = [string]$key.GetValue($name, '')
                }
                if ($view.DisplayVersion -cne $Version -or -not $view.DisplayName -or -not $view.InstallLocation -or
                    [IO.Path]::GetFullPath($view.InstallLocation).TrimEnd('\') -ine $InstallRoot.TrimEnd('\')) {
                    throw 'Apps registration is not the expected version or installation root.'
                }
                $icon = ($view.DisplayIcon -replace ',\s*-?\d+\s*$', '').Trim('"')
                if ($icon -ine $GuiPath) { throw 'Apps display icon points to the wrong staged release.' }
                $uninstall = Join-Path $InstallRoot 'unins000.exe'
                if ($view.UninstallString.Trim('"') -ine $uninstall -or -not (Test-Path -LiteralPath $uninstall -PathType Leaf)) {
                    throw 'Apps uninstaller no longer refers to the same installed path.'
                }
                return ($view | ConvertTo-Json -Compress)
            } finally { $key.Dispose() }
        } finally { $apps.Dispose() }
    }
    function Get-ReleasePayloadSnapshot([string] $Dir) {
        return @(Get-ChildItem -LiteralPath $Dir -File -Recurse | Sort-Object FullName |
            ForEach-Object { [string](Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash + ':' + $_.FullName })
    }
    function Assert-SameReceipt($Before, $After, [string] $What) {
        if (($Before | ConvertTo-Json -Compress) -cne ($After | ConvertTo-Json -Compress)) { throw "Cross-version $What changed." }
    }

    # Existing suite already owns the sterile current-user Weave profile sentinel.
    # Add a second fixture with the disposable runner user's DPAPI ciphertext.
    # No real user profile is discovered or opened. There is no GUI/relaunch claim.
    Add-Type -AssemblyName System.Security.Cryptography.ProtectedData
    $vault = Join-Path (Split-Path $sentinel -Parent) 'subscriptions.bin'
    $fixture = [Text.Encoding]::UTF8.GetBytes('[]')
    $crypt = [Security.Cryptography.ProtectedData]::Protect($fixture, $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
    $ownedFile = [IO.File]::Open($vault, [IO.FileMode]::CreateNew)
    try { $ownedFile.Write($crypt, 0, $crypt.Length); $ownedFile.Flush($true) } finally { $ownedFile.Dispose() }
    $vaultHash = (Get-FileHash -LiteralPath $vault -Algorithm SHA256).Hash
    function Assert-CrossVersionProfile {
        Assert-UserData
        if ((Get-FileHash -LiteralPath $vault -Algorithm SHA256).Hash -cne $vaultHash) { throw 'Encrypted profile fixture changed.' }
        $plain = [Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($vault), $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
        try { if ([Text.Encoding]::UTF8.GetString($plain) -cne '[]') { throw 'The old encrypted fixture is no longer readable.' } }
        finally { [Array]::Clear($plain, 0, $plain.Length) }
    }

    try {
        $oldLease = [IO.File]::Open($old, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
        try {
            if ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($oldLease)).ToLowerInvariant() -cne $oldDigest) {
                throw 'Old fixture was changed before launch.'
            }
            Invoke-Setup $old 'cross-stable-old-install'
        } finally { $oldLease.Dispose() }
        Assert-NoPendingInstallerTransaction
        $previous = Service-Image
        $oldRelease = Split-Path (Split-Path $previous.Trim('"') -Parent) -Parent
        $oldId = Split-Path $oldRelease -Leaf
        $oldGui = Join-Path $oldRelease 'Weave.Windows.exe'
        if ([Diagnostics.FileVersionInfo]::GetVersionInfo($oldGui).ProductVersion.Trim().Split('+')[0] -cne $oldVersion) { throw 'Old installed app reports the wrong version.' }
        $appsEvidence['baseline'] = [ordered]@{ activeImage = $previous; activeRelease = $oldId
            facts = (Get-FixedAppsRollbackFacts) }
        Save-FixedAppsRollbackFacts
        if ($env:WEAVE_CROSS_VERSION_NATIVE_READBACK -ceq '1') {
            # Capture-only diagnostic. The existing hosted PR/no-prior-install gate ran before this function.
            Add-Type -Path (Join-Path $PSScriptRoot 'WeaveOwnedBeforeImageFixture.cs')
            $nativeBeforeImage = [WeaveOwnedBeforeImageFixture]::Verify($oldId)
            if ($nativeBeforeImage -cne 'PASS scoped-native-before-image-readback') { throw 'Unexpected native before-image diagnostic status.' }
            $record['nativeBeforeImageReadback'] = $nativeBeforeImage
        }
        $before = Get-UpgradeAppsSnapshot $oldVersion $oldGui
        $beforeShortcuts = @((Shortcut-Hashes $previous) | ForEach-Object Hash)
        $beforeFiles = @(Get-ReleasePayloadSnapshot $oldRelease)
        if ($beforeFiles.Count -eq 0) { throw 'Old staged release has no recorded files.' }
        Assert-CrossVersionProfile
        $priorJournals = @(Get-ChildItem -LiteralPath $history -File | ForEach-Object Name)
        if ($priorJournals.Count -ne 1 -or $priorJournals[0] -cne "$oldId-committed.txt") { throw 'Expected one fresh old install commitment.' }

        if ((Get-FileHash -LiteralPath $FixtureFailure -Algorithm SHA256).Hash -cne $faultHash) { throw 'Failure package changed.' }
        Invoke-Setup $FixtureFailure 'cross-stable-activation-failure' $false -SilentUpdateMode -RequiredExitCode 1
        $newJournals = @(Get-ChildItem -LiteralPath $history -File | Where-Object { $_.Name -cnotin $priorJournals })
        if ($newJournals.Count -ne 1 -or $newJournals[0].Length -gt 1024 -or
            $newJournals[0].Name -cnotmatch ('^' + $Commit + '-[0-9a-f]{16}-rolled-back\.txt$')) {
            throw 'Expected exactly one fresh rolled-back candidate journal.'
        }
        $failedId = $newJournals[0].Name -creplace '-rolled-back\.txt$', ''
        $journal = [IO.File]::ReadAllText($newJournals[0].FullName, [Text.UnicodeEncoding]::new($false, $false, $true))
        $proof = @($journal -csplit '\n')
        if ($proof.Count -ne 6 -or $proof[0] -cne 'weave-setup-v2' -or $proof[1] -cne $failedId -or
            $proof[2] -cne $oldId -or $proof[3] -cne '2' -or $proof[4] -cne '1' -or $proof[5] -cne '') {
            throw 'Rollback journal did not correlate to the exact running old service and staged candidate.'
        }
        Copy-Item -LiteralPath $newJournals[0].FullName -Destination (Join-Path $ResultsRoot 'cross-stable-rollback-journal.txt')
        $lines = @(Get-Content -LiteralPath (Join-Path $ResultsRoot 'cross-stable-activation-failure.log'))
        $matchBegin = @($lines | Select-String -Pattern 'Weave setup begin completed\.$')
        $matchFailure = @($lines | Select-String -Pattern 'Weave setup: (Start core service|Core service rejected the installation|Core service startup timed out)')
        $matchRollback = @($lines | Select-String -Pattern 'Weave setup rollback completed\.$')
        $stagedService = Join-Path $InstallRoot "versions\$failedId\service\Weave.Core.Service.exe"
        $copied = @($lines | Select-String -SimpleMatch $stagedService)
        if ($matchBegin.Count -ne 1 -or $matchFailure.Count -lt 1 -or $matchRollback.Count -ne 1 -or
            $matchBegin[0].LineNumber -ge $matchFailure[0].LineNumber -or $matchFailure[0].LineNumber -ge $matchRollback[0].LineNumber -or
            -not @($copied | Where-Object { $_.LineNumber -gt $matchBegin[0].LineNumber -and $_.LineNumber -lt $matchFailure[0].LineNumber }).Count -or
            @($lines | Select-String -Pattern 'Weave setup (activate|commit) completed\.$').Count) {
            throw 'Setup log does not prove ordered begin, staged candidate, activation failure and rollback. Cancellation is not a pass.'
        }
        Assert-NoPendingInstallerTransaction
        if ((Service-Image) -cne $previous) { throw 'Rollback did not restore and start the old image.' }
        $appsEvidence['afterVerifiedOldService'] = [ordered]@{ activeImage = $previous; activeRelease = $oldId
            failedRelease = $failedId; journalSha256 = (Get-FileHash -LiteralPath $newJournals[0].FullName).Hash.ToLowerInvariant()
            facts = (Get-FixedAppsRollbackFacts) }
        Save-FixedAppsRollbackFacts
        Assert-SameReceipt $before (Get-UpgradeAppsSnapshot $oldVersion $oldGui) 'Apps registration'
        Assert-ObservedInstallerFileFacts $appsEvidence.baseline.facts
        Assert-ObservedInstallerFileFacts $appsEvidence.afterVerifiedOldService.facts
        Assert-SameReceipt $appsEvidence.baseline.facts.values $appsEvidence.afterVerifiedOldService.facts.values 'typed Apps values'
        Assert-SameReceipt $appsEvidence.baseline.facts.files $appsEvidence.afterVerifiedOldService.facts.files 'owned uninstall files'
        Assert-SameReceipt $beforeShortcuts @((Shortcut-Hashes $previous) | ForEach-Object Hash) 'old shortcuts'
        Assert-SameReceipt $beforeFiles @(Get-ReleasePayloadSnapshot $oldRelease) 'old payload'
        Assert-CrossVersionProfile
        $record['rollbackObserved'] = $true
        $record['oldRelease'] = $oldId
        $record['brokenRelease'] = $failedId
        $record['rollbackJournalSha256'] = (Get-FileHash -LiteralPath $newJournals[0].FullName).Hash

        if ((Get-FileHash -LiteralPath $Candidate -Algorithm SHA256).Hash -cne $candidateHash) { throw 'Candidate changed before launch.' }
        Invoke-Setup $Candidate 'cross-stable-candidate-upgrade' -SilentUpdateMode
        Assert-NoPendingInstallerTransaction
        $current = Service-Image
        $currentRelease = Split-Path (Split-Path $current.Trim('"') -Parent) -Parent
        $currentId = Split-Path $currentRelease -Leaf
        if ($currentId -ceq $failedId -or $currentId -cnotmatch ('^' + $Commit + '-[0-9a-f]{16}$') -or
            -not (Test-Path -LiteralPath (Join-Path $history "$currentId-committed.txt") -PathType Leaf)) {
            throw 'The exact new in-place candidate was not committed.'
        }
        $null = Get-UpgradeAppsSnapshot $candidateVersion (Join-Path $currentRelease 'Weave.Windows.exe')
        $null = Shortcut-Hashes $current
        Assert-SameReceipt $beforeFiles @(Get-ReleasePayloadSnapshot $oldRelease) 'retained old payload'
        Assert-CrossVersionProfile
        $record['newRelease'] = $currentId
        $record['upgradeObserved'] = $true
        $steps.Add(@{ name = 'old-signed-to-unsigned-candidate-machine-only'; rollback = $true; upgrade = $true })
    } finally {
        $record | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $ResultsRoot 'cross-version-receipt.json')
        # Retain this runner's evidence on any failure; never repair or sweep a prior installation.
    }
}
