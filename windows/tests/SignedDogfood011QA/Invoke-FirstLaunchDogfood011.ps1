# Future exact signed-QA-only native test. Parent must already verify the
# private signed candidate and retain the real predecessor profile evidence.
# Existing disposable GitHub Windows runner, no external permissions/keys.
#Requires -Version 7.4
param(
 [Parameter(Mandatory)][string]$AppDirectory,
 [Parameter(Mandatory)][string]$OutputDirectory,
 [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{40}$')][string]$ExpectedShipping
)
$ErrorActionPreference='Stop';Set-StrictMode -Version Latest
function Need([bool]$ok,[string]$why){if(!$ok){throw $why}}
function Safe([string]$path){
 Need ([IO.Path]::IsPathFullyQualified($path)-and!$path.StartsWith('\\')) 'Expected absolute local owned path'
 $v=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($path))
 for($p=$v;$p;){if(Test-Path -LiteralPath $p){Need (!((Get-Item -LiteralPath $p -Force).Attributes.HasFlag([IO.FileAttributes]::ReparsePoint))) 'Reparse path refused'};$n=[IO.Path]::GetDirectoryName($p);if(!$n-or$n-eq$p){break};$p=$n};return $v
}
function Child($p,$r){$v=Safe $p;$base=Safe $r;Need ($v.StartsWith($base+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'Outside exact task-owned root';$v}
$identity=[Security.Principal.WindowsIdentity]::GetCurrent()
$principal=[Security.Principal.WindowsPrincipal]::new($identity)
Need ($principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)-and$env:GITHUB_ACTIONS-ceq'true'-and$env:RUNNER_OS-ceq'Windows'-and$env:GITHUB_REPOSITORY-ceq'sundaysebasidian-byte/weave-client'-and$env:GITHUB_RUN_ATTEMPT-ceq'1') 'Disposable first-attempt native release QA host required'
$workspace=Safe (git rev-parse --show-toplevel)
Need ($LASTEXITCODE-eq0-and(git rev-parse HEAD^)-ceq$ExpectedShipping) 'Exact shipping parent of QA-only commit required'
$source=Child (Join-Path $workspace 'windows/tests/Weave.ServiceProbe/PublicPathFixture.cs') $workspace
Need ((git hash-object $source)-ceq'f3766f876a19d93659cc0f5b5cd98c425f2a102d') 'Exact frozen R5 public relay liveness and destination policy'
$helper=Child (Join-Path $PSScriptRoot 'Test-FirstLaunchDogfood011.ps1') $workspace
$tokens=$null;$errors=$null
$null=[Management.Automation.Language.Parser]::ParseFile($helper,[ref]$tokens,[ref]$errors)
Need ($errors.Count-eq 0) 'Real PowerShell parse failed before ordinary user or network'
$install=Child $AppDirectory (Join-Path $env:ProgramFiles 'Weave\versions')
$out=Child $OutputDirectory (Join-Path $workspace 'windows/artifacts')
Need (!(Test-Path -LiteralPath $out)) 'Fresh dogfood result directory only'
$admins=[Security.Principal.SecurityIdentifier]::new('S-1-5-32-544');$system=[Security.Principal.SecurityIdentifier]::new('S-1-5-18');$users=[Security.Principal.SecurityIdentifier]::new('S-1-5-32-545')
$suffix=[Guid]::NewGuid().ToString('N').Substring(0,12)
$name='Weave'+$suffix
$description='Weave isolated first-launch QA'
Need ($name -cmatch '^Weave[0-9a-f]{12}$' -and $name.Length -le 20 -and $description.Length -le 48) 'Exact local-account constructor bounds'
$staging=Child (Join-Path $env:ProgramFiles ('Weave-CI-'+$suffix)) $env:ProgramFiles
Need (!(Test-Path -LiteralPath $staging)-and!(Get-LocalUser -Name $name -ErrorAction SilentlyContinue)) 'New exact dogfood account and executable location absent'
$user=$null;$process=$null;$password=$null;$removedUser=$false;$removedProfile=$false;$nativePassed=$false;$receipt=$null;$stage='preflight'
try{
 $stage='local-relay-build'
 New-Item -ItemType Directory -Path $out,$staging|Out-Null
 # Existing exact test project; framework-dependent only on host's official
 # .NET 10 SDK/runtime, not a production rebuild or new runner.
 dotnet publish (Join-Path $workspace 'windows/tests/Weave.ServiceProbe/Weave.ServiceProbe.csproj') -c Release -r win-x64 --self-contained false -o $staging
 Need ($LASTEXITCODE-eq0) 'Build exact R5 test relay'
 $relay=Child (Join-Path $staging 'Weave.PublicRelay.exe') $staging
 Copy-Item -LiteralPath (Join-Path $staging 'Weave.ServiceProbe.exe') -Destination $relay
 $relaySHA=(Get-FileHash -LiteralPath $relay -Algorithm SHA256).Hash.ToLowerInvariant()
 # Administrator-owned immutable disposable binary directory, as in Test-Service.
 $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetOwner($admins);$acl.SetAccessRuleProtection($true,$false)
 foreach($sid in @($admins,$system)){$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))}
 $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($users,'ReadAndExecute','ContainerInherit,ObjectInherit','None','Allow'))
 Set-Acl -LiteralPath $staging -AclObject $acl
 foreach($entry in Get-ChildItem -LiteralPath $staging -Recurse -Force){$childAcl=Get-Acl -LiteralPath $entry.FullName;$childAcl.SetOwner($admins);Set-Acl -LiteralPath $entry.FullName -AclObject $childAcl}
 $stage='fresh-ordinary-account'
 $password=ConvertTo-SecureString ('Weave!'+[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))) -AsPlainText -Force
 $user=New-LocalUser -Name $name -Password $password -AccountExpires (Get-Date).AddHours(2) -PasswordNeverExpires -Description $description
 Add-LocalGroupMember -SID $users -Member $user
 $sid=$user.Sid
 $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetOwner($admins);$acl.SetAccessRuleProtection($true,$false)
 foreach($id in @($admins,$system)){$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($id,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))}
 $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'Modify','ContainerInherit,ObjectInherit','None','Allow'))
 Set-Acl -LiteralPath $out -AclObject $acl
 $stage='actual-first-launch-dogfood'
 $si=[Diagnostics.ProcessStartInfo]::new((Join-Path $PSHOME 'pwsh.exe'))
 $si.UseShellExecute=$false;$si.CreateNoWindow=$true;$si.RedirectStandardOutput=$true;$si.RedirectStandardError=$true
 $si.Domain=$env:COMPUTERNAME;$si.UserName=$name;$si.Password=$password;$si.LoadUserProfile=$true;$si.WorkingDirectory=$install
 # Never transfer Actions runtime tokens/credentials or admin environment.
 # The child resolves actual ordinary user profile folders by OS API.
 $si.Environment.Clear()
 foreach($k in @('SystemRoot','WINDIR','ProgramFiles','ProgramFiles(x86)','ProgramData','COMPUTERNAME','SystemDrive')){$value=[Environment]::GetEnvironmentVariable($k);if($value){$si.Environment[$k]=$value}}
 $si.Environment['GITHUB_ACTIONS']='true';$si.Environment['WEAVE_ISOLATED_SERVICE_TEST']='1';$si.Environment['TEMP']=$out;$si.Environment['TMP']=$out
 $si.Environment['PATH']=(Join-Path $env:SystemRoot 'System32')+';'+$PSHOME
 foreach($arg in @('-NoLogo','-NoProfile','-NonInteractive','-File',$helper,'-AppDirectory',$install,'-OutputDirectory',$out,'-ExpectedSid',$sid.Value,'-RelayExecutable',$relay,'-RelaySHA256',$relaySHA)){$si.ArgumentList.Add($arg)}
 $process=[Diagnostics.Process]::Start($si)
 $stdout=$process.StandardOutput.ReadToEndAsync();$stderr=$process.StandardError.ReadToEndAsync()
 if(!$process.WaitForExit(480000)){$process.Kill($true);$null=$process.WaitForExit(10000);throw 'Ordinary actual task journey exceeded bounded runtime'}
 [IO.File]::WriteAllText((Join-Path $out 'dogfood-launch.out.txt'),$stdout.GetAwaiter().GetResult())
 [IO.File]::WriteAllText((Join-Path $out 'dogfood-launch.err.txt'),$stderr.GetAwaiter().GetResult())
 $terminal=Join-Path $out 'dogfood-011-terminal.json'
 Need ($process.ExitCode-eq0-and(Test-Path -LiteralPath $terminal -PathType Leaf)) 'Real ordinary hosted dogfood RED'
 $receipt=Get-Content -LiteralPath $terminal -Raw|ConvertFrom-Json
 Need ($receipt.passed-is[bool]-and$receipt.passed-and$receipt.exactProxyUnchanged-is[bool]-and$receipt.exactProxyUnchanged-and$receipt.rows-ge 10) 'Actual ordinary task trajectory incomplete'
 $nativePassed=$true
}finally{
 if($process){if(!$process.HasExited){$process.Kill($true);$null=$process.WaitForExit(10000)};$process.Dispose()}
 if($password){$password.Dispose()}
 if($user){
  $exact=Get-LocalUser -SID $user.Sid -ErrorAction SilentlyContinue
  if($exact-and$exact.Name-ceq$name){Remove-LocalUser -SID $user.Sid}
  $removedUser=$null-eq(Get-LocalUser -SID $user.Sid -ErrorAction SilentlyContinue)
  $profile=Get-CimInstance Win32_UserProfile -Filter "SID='$($user.Sid.Value)'"
  if($profile-and$profile.SID-ceq$user.Sid.Value-and!$profile.Special-and!$profile.Loaded){$profile|Remove-CimInstance}
  $removedProfile=$null-eq(Get-CimInstance Win32_UserProfile -Filter "SID='$($user.Sid.Value)'")
 }
 if(!$user-and$null-eq(Get-LocalUser -Name $name -ErrorAction SilentlyContinue)){$removedUser=$true;$removedProfile=$true}
 if(Test-Path -LiteralPath $staging){
  $actual=Child $staging $env:ProgramFiles
  Need ($actual-ceq$staging-and(Split-Path $actual -Leaf)-ceq('Weave-CI-'+$suffix)) 'Exact generated relay cleanup path'
  # The runner owns these disposable immutable binaries; preserve no duplicate.
  Remove-Item -LiteralPath $actual -Recurse -Force
 }
 if(Test-Path -LiteralPath $out -PathType Container){
  [ordered]@{scope='independent isolated ordinary user installed dogfood';passed=($nativePassed-and$removedUser-and$removedProfile);nativePassed=$nativePassed;accountRemoved=$removedUser;profileRemoved=$removedProfile;stage=$stage;expectedShipping=$ExpectedShipping;relaySHA256=if(Test-Path variable:relaySHA){$relaySHA}else{''}}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $out 'dogfood-parent-terminal.json')
 }
}
Need ($nativePassed-and$removedUser-and$removedProfile) 'Actual dogfood or test account retirement HOLD'
