#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == Linux && "${GITHUB_REPOSITORY:-}" == sundaysebasidian-byte/weave-client && "${GITHUB_EVENT_NAME:-}" == push && "${GITHUB_REF:-}" == refs/heads/windows/qa-053-synthetic-pe-1230-ossl216 && "${GITHUB_RUN_ATTEMPT:-}" == 1 ]]
parent=99214d6860c18e53525acc8e801bd50cf4ed0320
[[ "$(git rev-parse HEAD^)" == "$parent" && "$(git rev-parse HEAD)" == "$GITHUB_SHA" && "$(git rev-parse "$parent^{tree}")" == d177397b3ede0c84ba91ac15d25cd6fe09a54af4 ]]
[[ "$(git rev-list --parents -n1 HEAD)" == "$GITHUB_SHA $parent" ]]
mapfile -t changes < <(git diff --name-only "$parent" HEAD)
[[ "${#changes[@]}" == 5 ]]
for file in .github/workflows/windows-synthetic-pe-pilot.yml windows/tests/CloudSigningPilot/{pe_payload.py,create-fixtures.sh,sign-pilot.sh,verify-native.ps1}; do
  printf '%s\n' "${changes[@]}" | grep -Fxq "$file"
  [[ "$(git rev-parse "HEAD:$file")" == "$(git hash-object --no-filters "$file")" ]]
done
git diff --quiet HEAD
python3 - <<'PY'
import os,json
p=json.load(open(os.environ['GITHUB_EVENT_PATH']))
assert p['repository']['full_name']=='sundaysebasidian-byte/weave-client' and p['ref']==os.environ['GITHUB_REF'] and p['before']=='99214d6860c18e53525acc8e801bd50cf4ed0320' and p['after']==os.environ['GITHUB_SHA'] and p['created']is False and p['deleted']is False and p['forced']is False
PY
script="$GITHUB_WORKSPACE/windows/tests/CloudSigningPilot"
work=$(mktemp -d "$RUNNER_TEMP/weave-synthetic-sign.XXXXXXXX")
out="$RUNNER_TEMP/weave-synthetic-pe-public"
[[ ! -e "$out" && ! -L "$out" ]];mkdir "$out"
trap 'if [[ "$work" == "$RUNNER_TEMP"/weave-synthetic-sign.* && -d "$work" && ! -L "$work" ]];then rm -rf -- "$work";fi' EXIT
cd "$work"
url=https://github.com/mtrojnar/osslsigncode/releases/download/2.16
fetch(){ curl --proto '=https' --proto-redir '=https' --tlsv1.2 -fLSs --connect-timeout 15 --max-time 40 --max-filesize "$2" "$1" -o "$3"; }
fetch "$url/osslsigncode-2.16-linux-amd64.tar.gz" 4000000 tool.tar.gz
fetch "$url/osslsigncode-2.16-linux-amd64.tar.gz.asc" 3000 tool.tar.gz.asc
fetch "$url/SHA256SUMS.txt" 3000 SHA256SUMS.txt
fetch "$url/SHA256SUMS.txt.asc" 3000 SHA256SUMS.txt.asc
fetch 'https://www.stunnel.org/pgp.asc' 200000 publisher-public.asc
printf '%s  %s\n' 109c711ac07fc2ce1e3756d6247d92bbf23e55c4aa809a4b34cca3c4f2913fc6 tool.tar.gz 127a2f22d1e18b93d9efa03550bebe5ea5603103508051c0d0b2f95f89172c56 tool.tar.gz.asc 387b3be4f1e72acd6a6074e2759cf4068722afe5d88a013a470dd42a58744543 SHA256SUMS.txt 822e0f898c28c6ebed34c8b4226adbb6414ce22499b38efccc9ae48b387e3a2e SHA256SUMS.txt.asc|sha256sum -c -
expected=AC915EA30645D9D3D4DAE4FEB1048932DD3AAAA3
mkdir -m 700 gpg
gpg --homedir "$work/gpg" --batch --with-colons --show-keys publisher-public.asc > key-list.txt
python3 - <<'PY'
from pathlib import Path
rows=[l.split(':')for l in Path('key-list.txt').read_text().splitlines()];p=[i for i,l in enumerate(rows)if l[0]=='pub'];assert len(p)==1 and rows[p[0]+1][0]=='fpr' and rows[p[0]+1][9]=='AC915EA30645D9D3D4DAE4FEB1048932DD3AAAA3'
PY
gpg --homedir "$work/gpg" --batch --import publisher-public.asc
gpg --homedir "$work/gpg" --batch --status-fd 1 --verify SHA256SUMS.txt.asc SHA256SUMS.txt > manifest-gpg.txt
gpg --homedir "$work/gpg" --batch --status-fd 1 --verify tool.tar.gz.asc tool.tar.gz > archive-gpg.txt
python3 - <<'PY'
from pathlib import Path
import tarfile
fpr='AC915EA30645D9D3D4DAE4FEB1048932DD3AAAA3'
for n in ('manifest-gpg.txt','archive-gpg.txt'):
 rows=[l.split()for l in Path(n).read_text().splitlines()];good=[r for r in rows if r[:2]==['[GNUPG:]','VALIDSIG']];assert len(good)==1 and (good[0][2]==fpr or good[0][-1]==fpr) and not any(len(r)>1 and r[1]in ('BADSIG','ERRSIG','REVKEYSIG','EXPKEYSIG','EXPSIG')for r in rows)
a=Path('SHA256SUMS.txt').read_text();assert sum('osslsigncode-2.16-linux-amd64.tar.gz'in l and l.split()[0]=='109c711ac07fc2ce1e3756d6247d92bbf23e55c4aa809a4b34cca3c4f2913fc6'for l in a.splitlines())==1
with tarfile.open('tool.tar.gz','r:gz')as z:
 ms=z.getmembers();assert len(ms)==4 and all(m.isdir()or m.isfile()for m in ms)
 m=z.getmember('osslsigncode-2.16-linux-amd64/osslsigncode');assert m.isfile() and 100000<m.size<10000000
 Path('osslsigncode').write_bytes(z.extractfile(m).read())
PY
chmod 700 osslsigncode
tool_version=$(./osslsigncode --version)
printf "%s\n" "$tool_version"
[[ "$tool_version" == *"2.16"* ]]
bash "$script/create-fixtures.sh" "$work"
# Disposable certificate and private key confined to the owner-only temp root.
openssl req -x509 -newkey rsa:3072 -nodes -days 2 -subj '/CN=Weave synthetic QA only' -addext 'keyUsage=critical,digitalSignature' -addext 'extendedKeyUsage=codeSigning' -keyout dummy-key.pem -out dummy-cert.pem > /dev/null 2>&1
openssl x509 -in dummy-cert.pem -outform DER -out "$out/public-cert.der"
openssl pkey -in dummy-key.pem -pubout -outform DER -out "$out/public-key.der"
openssl pkey -in dummy-key.pem -pubout -out pub.pem
certHash=$(sha256sum "$out/public-cert.der"|cut -d' ' -f1)
# Recoverability of a disposable encrypted backup only. Neither backup,
# decrypted temporary key, nor random passphrase survives the owned temp root.
openssl rand -hex 48 > dummy-backup-pass
openssl pkcs8 -topk8 -v2 aes-256-cbc -iter 200000 -in dummy-key.pem -out dummy-encrypted-backup.pem -passout file:dummy-backup-pass
openssl pkey -in dummy-encrypted-backup.pem -passin file:dummy-backup-pass -pubout -outform DER -out recovered-public.der
cmp recovered-public.der "$out/public-key.der"
for n in 1 2; do
  version="0.0.900$n"; cp "unsigned-$n.exe" "$out/unsigned-$n.exe"
  ./osslsigncode sign -certs dummy-cert.pem -key dummy-key.pem -h sha256 -n 'Weave harmless synthetic PE' -in "unsigned-$n.exe" -out "$out/signed-$n.exe"
  ./osslsigncode verify -in "$out/signed-$n.exe" -CAfile dummy-cert.pem -require-leaf-hash "sha256:$certHash"
  python3 "$script/pe_payload.py" pair "unsigned-$n.exe" "$out/signed-$n.exe" > "pair-$n.json"
  python3 "$script/pe_payload.py" tamper "$out/signed-$n.exe" "tampered-$n.exe"
  if ./osslsigncode verify -in "tampered-$n.exe" -CAfile dummy-cert.pem -require-leaf-hash "sha256:$certHash" > /dev/null 2>&1;then exit 52;fi
  if ./osslsigncode verify -in "$out/signed-$n.exe" -CAfile dummy-cert.pem -require-leaf-hash "sha256:$(printf '%064d' 0)" > /dev/null 2>&1;then exit 53;fi
  if ./osslsigncode verify -in "unsigned-$n.exe" -CAfile dummy-cert.pem > /dev/null 2>&1;then exit 54;fi
  sz=$(stat -c '%s' "$out/signed-$n.exe");hash=$(sha256sum "$out/signed-$n.exe"|cut -d' ' -f1)
  printf 'WEAVE-WINDOWS-UPDATE/1\nstable\nwin-x64\n%s\n%s\n%s\n' "$version" "$sz" "$hash" > "body-$n"
  openssl dgst -sha256 -sign dummy-key.pem -out "sig-$n" "body-$n"
  openssl dgst -sha256 -verify pub.pem -signature "sig-$n" "body-$n"
  { cat "body-$n"; base64 -w0 "sig-$n"; printf '\n'; } > "$out/feed-$n.txt"
done
python3 - "$out" <<'PY'
import json,hashlib,sys,os
from pathlib import Path
o=Path(sys.argv[1]);H=lambda b:hashlib.sha256(b).hexdigest()
items=[]
for n in (1,2):
 a=json.loads(Path(f'pair-{n}.json').read_text());a.update(index=n,version=f'0.0.900{n}',feedSHA256=H((o/f'feed-{n}.txt').read_bytes()),linuxVerify=True,tamperedDenied=True,wrongCertDenied=True,unsignedDenied=True);items.append(a)
assert items[0]['unsignedSha256']!=items[1]['unsignedSha256'] and items[0]['signedSha256']!=items[1]['signedSha256']
receipt={'schema':'weave-synthetic-cloud-pe-linux-v1','scope':'disposable same synthetic key only, no production keys, fixtures not executed','head':os.environ['GITHUB_SHA'],'runId':os.environ['GITHUB_RUN_ID'],'authenticatedUpstreamArchiveSHA256':'109c711ac07fc2ce1e3756d6247d92bbf23e55c4aa809a4b34cca3c4f2913fc6','publisherPrimaryFingerprint':'AC915EA30645D9D3D4DAE4FEB1048932DD3AAAA3','manifestAndArchiveGpgVerified':True,'certificateSHA256':H((o/'public-cert.der').read_bytes()),'spkiSHA256':H((o/'public-key.der').read_bytes()),'encryptedDisposableBackupRecoveryPublicKeyExact':True,'fixtures':items}
(o/'linux-receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
PY
[[ $(find "$out" -mindepth 1 -maxdepth 1 -type f|wc -l) == 9 ]]
# Explicit success-path retirement, with the existing trap still armed for
# every error. The private disposable key, passphrase and encrypted dummy
# backup must be absent before the next artifact upload step.
cd "$RUNNER_TEMP"
[[ "$work" == "$RUNNER_TEMP"/weave-synthetic-sign.* && -d "$work" && ! -L "$work" ]]
rm -rf -- "$work"
[[ ! -e "$work" && ! -L "$work" ]]
trap - EXIT
python3 - "$out/linux-receipt.json" <<'PYRETIRED'
import sys,json
from pathlib import Path
p=Path(sys.argv[1]);a=json.loads(p.read_text());a['disposablePrivateTempRetired']=True;p.write_text(json.dumps(a,indent=2)+'\n')
PYRETIRED
