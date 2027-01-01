function Must([bool]$ok,[string]$why){if(!$ok){throw $why}}
function SHA([string]$p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function SafePath([string]$p){
 Must ([IO.Path]::IsPathFullyQualified($p)) 'absolute task path required';$v=[IO.Path]::GetFullPath($p)
 for($a=$v;$a;){if(Test-Path -LiteralPath $a){Must (((Get-Item -LiteralPath $a -Force).Attributes-band [IO.FileAttributes]::ReparsePoint)-eq 0) 'task path reparse'};$n=[IO.Path]::GetDirectoryName($a);if(!$n-or$n-eq$a){break};$a=$n};return $v
}
function Child([string]$p,[string]$r){$v=SafePath $p;$base=[IO.Path]::TrimEndingDirectorySeparator((SafePath $r));Must ($v.StartsWith($base+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) 'task path outside owned root';return $v}
function ReadGit([string[]]$arguments){$s=@(& git -C $workspace @arguments);Must ($LASTEXITCODE-eq 0) 'actual exact Git read';return @($s)}
function ReadGitSha([string]$revision){
 # Pipeline output unwraps a single string. Always capture an actual array
 # before indexing and require exactly one complete canonical Git SHA.
 $rows=@(ReadGit @('rev-parse',$revision))
 Must ($rows.Count-eq1-and$rows[0]-is[string]-and$rows[0]-cmatch '^[0-9a-f]{40}$') 'exact one canonical Git SHA row'
 return [string]$rows[0]
}
function NewFile([string]$p,[byte[]]$b){
 $p=SafePath $p;$f=[IO.File]::Open($p,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($b,0,$b.Length);$f.Flush($true)}finally{$f.Dispose()}
}
function SafeRelative([string]$p){
 return ($p-cmatch '^[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*$'-and !(@($p.Split('/')|Where-Object {$_-in @('.','..')-or $_.EndsWith('.')-or $_-imatch '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)'}).Count))
}
function Validate-ArtifactMetadata($m,[long]$artifact,[long]$bytes,[string]$zipSha,[string]$artifactName){
 Must ($m.id-eq$artifact-and$m.name-ceq $artifactName-and$m.size_in_bytes-eq$bytes-and$m.digest-ceq ('sha256:'+$zipSha)-and$m.expired-is [bool]-and !$m.expired-and
  $m.workflow_run.id-eq$oldRun-and$m.workflow_run.repository_id-eq1335945585-and$m.workflow_run.head_repository_id-eq1335945585-and
  $m.workflow_run.head_sha-ceq$oldHead-and$m.workflow_run.head_branch-ceq$oldRef) 'exact approved prior ordinary artifact metadata mismatch'
}
function Read-PinnedManifest([string]$p){
 Must ((Get-Item -LiteralPath $p).Length-eq100644-and (SHA $p)-ceq$manifestSha) 'actual direct ordinary manifest pin'
 $rows=[IO.File]::ReadAllText($p,[Text.UTF8Encoding]::new($false,$true))|ConvertFrom-Json -DateKind String -AsHashtable
 Must (@($rows).Count-eq745) 'exact prior ordinary 745-file roster';$map=[Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal);$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase);[long]$total=0
 foreach($r in $rows){
  Must ($r.Count-eq3-and$r.Contains('path')-and$r.Contains('bytes')-and$r.Contains('sha256')-and(SafeRelative $r.path)-and ($r.bytes-is [int]-or$r.bytes-is [long])-and$r.bytes-ge0-and$r.bytes-le55451648-and$r.sha256-cmatch '^[0-9a-f]{64}$'-and $seen.Add($r.path)) 'strict unique safe ordinary path'
  $total+=$r.bytes;$map.Add($r.path,$r)
 }
 Must ($total-eq436704523-and$map.ContainsKey('Weave.Windows.exe')-and$map.ContainsKey('runtime/mihomo.exe')-and$map['runtime/mihomo.exe'].sha256-ceq$coreSha) 'actual prior exact payload bytes/roles'
 return ,$map
}
function Get-ArtifactZip([string]$output,[string]$token,[long]$artifact,[long]$bytes,[string]$zipSha,[string]$artifactName){
 Must ($token.Length-gt 0-and$token.Length-le1024) 'temporary job public artifact read token required'
 $handler=[Net.Http.HttpClientHandler]::new();$handler.AllowAutoRedirect=$false;$handler.UseCookies=$false;$handler.UseDefaultCredentials=$false
 $client=[Net.Http.HttpClient]::new($handler);$cts=[Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(150));$phase='metadata'
 try{
  $api=[Uri]("https://api.github.com/repos/$repo/actions/artifacts/$artifact")
  function AuthGet([Uri]$uri){$req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$uri);$req.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$token);$req.Headers.UserAgent.ParseAdd('Weave-Native-Continuation-Artifact-Read');$req.Headers.Accept.ParseAdd('application/vnd.github+json');try{return $client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}}
  $res=AuthGet $api;try{Must ([int]$res.StatusCode-eq200-and($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-le65536)) 'bounded artifact metadata response'
   $stream=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$mem=[IO.MemoryStream]::new()
   try{$buf=[byte[]]::new(4096);do{$n=$stream.ReadAsync($buf,0,$buf.Length,$cts.Token).GetAwaiter().GetResult();Must ($mem.Length+$n-le65536) 'metadata byte cap';if($n){$mem.Write($buf,0,$n)}}while($n);$body=$mem.ToArray()}finally{$stream.Dispose();$mem.Dispose()}
   Must ($body.Length-gt0-and$body.Length-le65536) 'metadata bytes bound'
   $m=[Text.UTF8Encoding]::new($false,$true).GetString($body)|ConvertFrom-Json -DateKind String
   Validate-ArtifactMetadata $m $artifact $bytes $zipSha $artifactName
  }finally{$res.Dispose()}
  $phase='redirect';$res=AuthGet ([Uri]($api.AbsoluteUri+'/zip'));try{
   Must ([int]$res.StatusCode-eq302-and$null-ne$res.Headers.Location-and$res.Headers.Location.IsAbsoluteUri-and$res.Headers.Location.Scheme-ceq 'https'-and[string]::IsNullOrEmpty($res.Headers.Location.UserInfo)-and$res.Headers.Location.Port-eq443) 'exact authorized HTTPS artifact redirect'
   $location=$res.Headers.Location
  }finally{$res.Dispose()}
  $phase='bytes'
  # Deliberately new request with NO Authorization header and no automatic
  # redirect. Token never crosses api.github.com, URL never logged.
  $req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$location)
  try{$res=$client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}
  try{
   Must ([int]$res.StatusCode-eq200-and($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-eq$bytes)) 'actual exact archive response'
   $stream=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$file=[IO.File]::Open($output,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
   try{$buffer=[byte[]]::new(65536);[long]$n=0;do{$r=$stream.ReadAsync($buffer,0,$buffer.Length,$cts.Token).GetAwaiter().GetResult();$n+=$r;Must ($n-le$bytes) 'archive byte cap';if($r){$file.Write($buffer,0,$r)}}while($r);Must ($n-eq$bytes) 'actual exact archive byte count';$file.Flush($true)}finally{$file.Dispose();$stream.Dispose()}
  }finally{$res.Dispose()}
  Must ((SHA $output)-ceq$zipSha) 'actual prior archive SHA mismatch'
 }catch{throw ('Exact prior artifact transport failed at '+$phase+' HRESULT '+[int]$_.Exception.HResult)}
 finally{$cts.Dispose();$client.Dispose();$handler.Dispose()}
}
function Expand-ExactOrdinary([string]$zip,[string]$destination,$map){
 Must (!(Test-Path -LiteralPath $destination)) 'fresh ordinary payload path'
 $z=[IO.Compression.ZipFile]::OpenRead($zip);$seen=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase);$files=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
 try{
  Must ($z.Entries.Count-ge745-and$z.Entries.Count-le2048) 'bounded exact archive members'
  # Validate the ENTIRE central directory and roster before extracting.
  foreach($e in $z.Entries){
   $n=$e.FullName;$directory=$n.EndsWith('/');if($directory){$n=$n.TrimEnd('/')}
   $type=($e.ExternalAttributes-shr16)-band0xF000;Must ((SafeRelative $n)-and$seen.Add($n)-and(($e.ExternalAttributes-band0x400)-eq0)) 'unsafe archive entry'
   if($directory){Must ($e.Length-eq0-and($type-eq0-or$type-eq0x4000)-and @($map.Keys|Where-Object {$_.StartsWith($n+'/',[StringComparison]::Ordinal)}).Count-gt0) 'unexpected archive directory'}
   else{Must (($type-eq0-or$type-eq0x8000)-and$map.ContainsKey($n)-and$e.Length-eq$map[$n].bytes-and$files.Add($n)) 'exact ordinary archive file mismatch'}
  }
  Must ($files.Count-eq745) 'complete actual ordinary archive roster'
  New-Item -ItemType Directory -Path $destination|Out-Null
  foreach($e in $z.Entries){
   $n=$e.FullName;if($n.EndsWith('/')){continue}
   $out=Child (Join-Path $destination $n) $destination;[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($out))|Out-Null
   $from=$e.Open();$to=[IO.File]::Open($out,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
   try{$from.CopyTo($to);$to.Flush($true)}finally{$to.Dispose();$from.Dispose()}
   $row=$map[$n];Must ((Get-Item -LiteralPath $out).Length-eq$row.bytes-and (SHA $out)-ceq$row.sha256) 'actual original ordinary member digest mismatch'
  }
 }finally{$z.Dispose()}
}
