function Guard([bool]$ok,[string]$why){if(!$ok){throw $why}}
function Digest($p){(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant()}
function ExactGit([string[]]$argv){$v=@(& git -C $workspace @argv);Guard ($LASTEXITCODE-eq0-and$v.Count-eq1-and$v[0]-cmatch '^[0-9a-f]{40}$') 'exact git identity';return [string]$v[0]}
function ReadyFile($f,[long]$bytes,[string]$sha){$x=Get-Item -LiteralPath $f -Force;Guard (!$x.PSIsContainer-and!($x.Attributes-band[IO.FileAttributes]::ReparsePoint)-and$x.Length-eq$bytes-and(Digest $f)-ceq$sha) 'exact bounded regular file'}
function Record($p,$v){Guard (!(Test-Path -LiteralPath $p)) 'fresh evidence only';$b=[Text.UTF8Encoding]::new($false).GetBytes(($v|ConvertTo-Json -Depth 16 -Compress));$f=[IO.File]::Open($p+'.pending',[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None);try{$f.Write($b);$f.Flush($true)}finally{$f.Dispose()};[IO.File]::Move($p+'.pending',$p,$false)}
function MetaMatches($m,$pin){return (($m.id-is[long]-or$m.id-is[int])-and($m.size-is[long]-or$m.size-is[int])-and$m.id-eq$pin.id-and$m.name-ceq$pin.name-and$m.size-eq$pin.bytes-and$m.digest-ceq('sha256:'+$pin.sha256)-and$m.state-ceq'uploaded'-and$m.url-ceq("https://api.github.com/repos/$repo/releases/assets/"+$pin.id)-and$m.uploader.login-ceq'sundaysebasidian-byte')}
function AllowedRedirect([Uri]$u){return ($null-ne$u-and$u.IsAbsoluteUri-and$u.Scheme-ceq'https'-and$u.Port-eq443-and[string]::IsNullOrEmpty($u.UserInfo)-and$u.IdnHost-cin @('release-assets.githubusercontent.com','objects.githubusercontent.com')-and[string]::IsNullOrEmpty($u.Fragment))}
function AllowedTokenUri([Uri]$uri){return ($null-ne$uri-and$uri.IsAbsoluteUri-and$uri.Scheme-ceq'https'-and$uri.IdnHost-ceq'api.github.com'-and$uri.Port-eq443-and[string]::IsNullOrEmpty($uri.UserInfo)-and[string]::IsNullOrEmpty($uri.Query)-and[string]::IsNullOrEmpty($uri.Fragment)-and$uri.AbsolutePath-cin @('/repos/sundaysebasidian-byte/weave-client/releases/assets/980125670','/repos/sundaysebasidian-byte/weave-client/releases/assets/980125669','/repos/sundaysebasidian-byte/weave-client/releases/505816233'))}
function SendExact($client,[Uri]$uri,$accept,[string]$bearer,$cts){
 if($bearer){Guard (AllowedTokenUri $uri) 'no token may leave exact three asset and one private draft metadata GET path'}
 $req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,$uri)
 try{$req.Headers.UserAgent.ParseAdd('Weave-SignedUpgrade-Exact/1.0');$req.Headers.Accept.ParseAdd($accept);if($bearer){$req.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$bearer)};return $client.SendAsync($req,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cts.Token).GetAwaiter().GetResult()}finally{$req.Dispose()}
}
function BoundedBody($res,[long]$limit,$cts){
 Guard ($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-le$limit) 'bounded metadata bytes'
 $s=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$m=[IO.MemoryStream]::new()
 try{$b=[byte[]]::new(4096);do{$n=$s.ReadAsync($b,0,$b.Length,$cts.Token).GetAwaiter().GetResult();Guard ($m.Length+$n-le$limit) 'metadata byte cap';if($n){$m.Write($b,0,$n)}}while($n);return ,$m.ToArray()}finally{$s.Dispose();$m.Dispose()}
}
# Distinguish proven anonymous denial from an actual provider rate limit. Generic 403 never passes.
function PrivacyClassification([int]$status,[bool]$noRedirect,[string]$remaining,[bool]$retryAfter,[string]$message){
 if($status-eq404-and$noRedirect){return 'not-found'}
 if(($status-eq403-or$status-eq429)-and$noRedirect-and($remaining-ceq'0'-or$retryAfter)-and$message-match'(?i)rate limit'){return 'rate-limited'}
 return 'hold'
}
function ReadExactPrivateDraft($client,$manifest,$cts,[string]$token){
 $uri=[Uri]("https://api.github.com/repos/$repo/releases/"+$manifest.draftId)
 $res=SendExact $client $uri 'application/vnd.github+json' $token $cts
 try{
  Guard ([int]$res.StatusCode-eq200-and$null-eq$res.Headers.Location) 'actual authenticated draft metadata inaccessible'
  $raw=BoundedBody $res 131072 $cts;$d=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String
  Guard ($d.id-eq505816233-and$d.tag_name-ceq'windows-v0.5.11'-and$d.target_commitish-ceq$parent-and$d.draft-is[bool]-and$d.draft-and$d.prerelease-is[bool]-and!$d.prerelease-and$null-eq$d.published_at-and$d.author.login-ceq'sundaysebasidian-byte'-and@($d.assets).Count-eq2) 'exact current private draft, unpublished'
  $exe=@($d.assets|Where-Object{$_.id-eq$manifest.assets.installer.id});$feed=@($d.assets|Where-Object{$_.id-eq$manifest.assets.feed.id})
  Guard ($exe.Count-eq1-and$feed.Count-eq1-and(MetaMatches $exe[0] $manifest.assets.installer)-and(MetaMatches $feed[0] $manifest.assets.feed)) 'exact currently private two signed assets'
  $script:transport.Add([ordered]@{item='draft';phase='authenticated-private-metadata';status=200;noRedirect=$true;draft=$true;published=$false;releaseId=$d.id;target=$d.target_commitish;installerId=$exe[0].id;feedId=$feed[0].id})
 }finally{$res.Dispose()}
}
function AnonymousPrivacy($client,[string]$label,[Uri]$api,[string]$accept,[Uri]$canonical,$cts){
 $res=SendExact $client $api $accept '' $cts
 try{
  $status=[int]$res.StatusCode;$none=$null-eq$res.Headers.Location
  $remaining=if($res.Headers.Contains('X-RateLimit-Remaining')){@($res.Headers.GetValues('X-RateLimit-Remaining'))-join ','}else{''}
  $retryAfter=$null-ne$res.Headers.RetryAfter;$message=''
  if($status-eq403-or$status-eq429){try{$data=BoundedBody $res 16384 $cts;$o=[Text.UTF8Encoding]::new($false,$true).GetString($data)|ConvertFrom-Json -DateKind String;$message=[string]$o.message}catch{$message=''}}
  $classification=PrivacyClassification $status $none $remaining $retryAfter $message
  $script:transport.Add([ordered]@{item=$label;phase='anonymous-api';status=$status;noRedirect=$none;classification=$classification;remainingZero=($remaining-ceq'0');retryAfter=$retryAfter;rateMessage=($message-match'(?i)rate limit')})
  Guard ($classification-cin@('not-found','rate-limited')) 'anonymous API generic failure is not privacy proof'
 }finally{$res.Dispose()}
 Guard ($canonical.Scheme-ceq'https'-and$canonical.IdnHost-ceq'github.com'-and$canonical.Port-eq443-and[string]::IsNullOrEmpty($canonical.UserInfo)-and[string]::IsNullOrEmpty($canonical.Query)-and[string]::IsNullOrEmpty($canonical.Fragment)) 'fixed no-credential public canonical URI'
 $web=SendExact $client $canonical '*/*' '' $cts
 try{$code=[int]$web.StatusCode;$noRedirect=$null-eq$web.Headers.Location;$script:transport.Add([ordered]@{item=$label;phase='anonymous-canonical-web';status=$code;noRedirect=$noRedirect});Guard ($code-eq404-and$noRedirect) 'actual anonymous canonical release/asset must be 404, never visible'}finally{$web.Dispose()}
}
function AcquireRelease($client,$pin,$dest,$cts,[string]$token,[string]$label){
 $api=[Uri]("https://api.github.com/repos/$repo/releases/assets/"+$pin.id)
 $script:phase=$label+'-metadata';$res=SendExact $client $api 'application/vnd.github+json' $token $cts
 try{$code=[int]$res.StatusCode;$script:transport.Add([ordered]@{item=$label;phase='metadata';status=$code;noRedirect=($null-eq$res.Headers.Location)});Guard ($code-eq200-and$null-eq$res.Headers.Location) 'read-only exact release asset metadata not accessible';$raw=BoundedBody $res 65536 $cts;$m=[Text.UTF8Encoding]::new($false,$true).GetString($raw)|ConvertFrom-Json -DateKind String;Guard (MetaMatches $m $pin) 'exact metadata mismatch'}finally{$res.Dispose()}
 $script:phase=$label+'-binary';$res=SendExact $client $api 'application/octet-stream' $token $cts
 try{
  $code=[int]$res.StatusCode;$script:transport.Add([ordered]@{item=$label;phase='binary';status=$code;noRedirect=($null-eq$res.Headers.Location)})
  if($code-eq302){$location=$res.Headers.Location;Guard (AllowedRedirect $location) 'unexpected release binary redirect';$res.Dispose();$res=$null
   # Absolutely no Authorization and no automatic redirect for storage.
   $res=SendExact $client $location 'application/octet-stream' '' $cts
   $script:transport.Add([ordered]@{item=$label;phase='storage';status=[int]$res.StatusCode;noRedirect=($null-eq$res.Headers.Location)})
  }
  Guard ([int]$res.StatusCode-eq200-and$null-eq$res.Headers.Location-and($null-eq$res.Content.Headers.ContentLength-or$res.Content.Headers.ContentLength-eq$pin.bytes)) 'exact signed input transport status or size'
  $s=$res.Content.ReadAsStreamAsync($cts.Token).GetAwaiter().GetResult();$f=[IO.File]::Open($dest,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
  try{$b=[byte[]]::new(65536);[long]$n=0;do{$r=$s.ReadAsync($b,0,$b.Length,$cts.Token).GetAwaiter().GetResult();$n+=$r;Guard ($n-le$pin.bytes) 'release byte cap';if($r){$f.Write($b,0,$r)}}while($r);Guard ($n-eq$pin.bytes) 'complete release byte count';$f.Flush($true)}finally{$f.Dispose();$s.Dispose()}
  ReadyFile $dest $pin.bytes $pin.sha256
  $script:transport.Add([ordered]@{item=$label;phase='verified';status=200;bytes=$pin.bytes;sha256=$pin.sha256})
 }finally{if($res){$res.Dispose()}}
}
