#!/bin/bash
# Builds an app whose TUN service works, signed with a certificate made for this build and
# thrown away with it. It changes the keychain search list, so it only runs on a CI runner.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo 'Disposable CI runner only'; exit 64; }
macos_root="$(cd "$(dirname "$0")" && pwd)"
output="${1:?usage: build-trial.sh OUTPUT_DIRECTORY}"
w="$(mktemp -d)"
keychain="$w/trial.keychain"
password="$(openssl rand -hex 16)"
previous=()
while IFS= read -r line; do
  line="${line#*\"}"
  previous+=("${line%\"*}")
done < <(security list-keychains -d user)
cleanup() {
  security list-keychains -d user -s "${previous[@]}" || true
  security delete-keychain "$keychain" || true
  rm -rf "$w"
}
trap cleanup EXIT

security create-keychain -p "$password" "$keychain"
security set-keychain-settings "$keychain"
security unlock-keychain -p "$password" "$keychain"
security list-keychains -d user -s "$keychain" "${previous[@]}"
cat > "$w/certificate.cnf" <<CNF
[req]
distinguished_name=d
x509_extensions=e
prompt=no
[d]
CN=Weave trial build
[e]
basicConstraints=critical,CA:false
keyUsage=critical,digitalSignature
extendedKeyUsage=critical,codeSigning
CNF
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -keyout "$w/key.pem" -out "$w/cert.pem" -config "$w/certificate.cnf" 2>/dev/null
openssl pkcs12 -export -legacy -inkey "$w/key.pem" -in "$w/cert.pem" -out "$w/identity.p12" -passout "pass:$password" 2>/dev/null ||
  openssl pkcs12 -export -inkey "$w/key.pem" -in "$w/cert.pem" -out "$w/identity.p12" -passout "pass:$password"
security import "$w/identity.p12" -k "$keychain" -P "$password" -T /usr/bin/codesign >/dev/null
security set-key-partition-list -S apple-tool:,apple: -s -k "$password" "$keychain" >/dev/null
identity="$(openssl x509 -in "$w/cert.pem" -outform der | shasum | cut -d' ' -f1 | tr a-f A-F)"

WEAVE_MAC_SIGN_IDENTITY="$identity" WEAVE_MAC_OUTPUT_ROOT="$output" bash "$macos_root/build-app.sh"
