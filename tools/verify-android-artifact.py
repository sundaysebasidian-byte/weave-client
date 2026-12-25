#!/usr/bin/env python3
"""Inspect APK bytes using installed Android tools; never install or sign an APK."""
import argparse, hashlib, json, os, re, subprocess, tempfile, zipfile
from pathlib import Path

DEVELOPMENT_CERT = '54271ffd8e45ca026f886b96a78a55fa97ff4175c7403f4938310047a4f784c2'
REPOSITORY = Path(__file__).resolve().parents[1]
LEGACY_APP_ID = 'io.weave.client'
NEXT_APP_ID = 'io.weave.client.next'
ALLOWED_PERMISSIONS = {'android.permission.INTERNET', 'android.permission.ACCESS_NETWORK_STATE',
    'android.permission.FOREGROUND_SERVICE', 'android.permission.FOREGROUND_SERVICE_SPECIAL_USE',
    'android.permission.POST_NOTIFICATIONS', 'android.permission.CAMERA',
    'android.permission.RECEIVE_BOOT_COMPLETED', 'io.weave.client.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'}
NEXT_ONLY_PERMISSIONS = {
    'android.permission.ACCESS_COARSE_LOCATION',
    'android.permission.ACCESS_FINE_LOCATION',
    'android.permission.ACCESS_WIFI_STATE',
    'android.permission.REQUEST_INSTALL_PACKAGES',
    'android.permission.PACKAGE_USAGE_STATS',
    # Hotspot sharing: Weave holds the helper's network, and Shizuku asks for its own permission.
    'android.permission.CHANGE_NETWORK_STATE',
    'moe.shizuku.manager.permission.API_V23',
    # The optional app lock asks the system to check a biometric or the screen lock.
    'android.permission.USE_BIOMETRIC',
}

def locked_value(lock, key, pattern):
    prefix = key + '='
    matches = [line[len(prefix):] for line in lock.splitlines() if line.startswith(prefix)]
    if len(matches) != 1 or not re.fullmatch(pattern, matches[0]):
        raise ValueError(f'Missing, duplicate or invalid {key} in core-lock.properties')
    return matches[0]

def expected_packaged_core_hash(sdk):
    lock = (REPOSITORY / 'core-lock.properties').read_text(encoding='utf-8')
    source_hash = locked_value(lock, 'libclash.arm64-v8a.sha256', r'[0-9a-f]{64}')
    ndk = locked_value(lock, 'ndk.version', r'\d+\.\d+\.\d+')
    source = REPOSITORY / 'app/src/main/jniLibs/arm64-v8a/libclash.so'
    if hashlib.sha256(source.read_bytes()).hexdigest() != source_hash:
        raise ValueError('Checkout ARM64 core does not match core-lock.properties')
    tool_name = 'llvm-strip.exe' if os.name == 'nt' else 'llvm-strip'
    tools = list((sdk / 'ndk' / ndk / 'toolchains/llvm/prebuilt').glob(f'*/bin/{tool_name}'))
    if len(tools) != 1:
        raise ValueError(f'Expected one llvm-strip in Android NDK {ndk}')
    # Match Android Gradle Plugin packaging without mutating the pinned input.
    with tempfile.TemporaryDirectory(prefix='weave-core-audit-') as directory:
        stripped = Path(directory) / source.name
        subprocess.run([str(tools[0]), '--strip-unneeded', '-o', str(stripped), str(source)], check=True)
        return hashlib.sha256(stripped.read_bytes()).hexdigest()

def parse_metadata(badging, certificates):
    package = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
    if not package:
        raise ValueError('APK package/version metadata unavailable')
    sdk = re.search(r"(?:minSdkVersion|sdkVersion):'(\d+)'", badging)
    abi = re.search(r'native-code: (.+)', badging)
    signers = re.findall(r'Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})', certificates)
    return {'application_id':package[1], 'version_code':int(package[2]), 'version_name':package[3],
        'min_sdk':int(sdk[1]) if sdk else None, 'debuggable':'application-debuggable' in badging,
        'abis':re.findall(r"'([^']+)'", abi[1]) if abi else [],
        'permissions':sorted(re.findall(r"uses-permission: name='([^']+)'", badging)),
        'signer_sha256':[x.lower() for x in signers], 'debug_signer_dn':'CN=Android Debug' in certificates}

def violations(metadata, channel, expected_version, expected_code, production_certificate=None, expected_application_id=LEGACY_APP_ID):
    errors=[]
    if expected_application_id not in {LEGACY_APP_ID, NEXT_APP_ID} or metadata['application_id'] != expected_application_id:errors.append('Wrong application ID')
    if metadata['version_name'] != expected_version or metadata['version_code'] != expected_code:errors.append('Unexpected application version')
    if metadata['debuggable']:errors.append('APK is debuggable')
    if metadata['abis'] != ['arm64-v8a']:errors.append('Expected exactly one ARM64 ABI')
    if metadata['min_sdk'] != 26:errors.append('Unexpected minimum Android API')
    if len(metadata['signer_sha256']) != 1:errors.append('Expected one verified signer')
    allowed = ALLOWED_PERMISSIONS - {LEGACY_APP_ID + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'}
    allowed.add(expected_application_id + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION')
    if expected_application_id == NEXT_APP_ID:
        allowed.update(NEXT_ONLY_PERMISSIONS)
    if set(metadata['permissions']) - allowed:errors.append('Unexpected Android permission')
    if channel == 'candidate':
        if not re.fullmatch(r'\d+\.\d+\.\d+-rc\d+', expected_version):errors.append('Candidate must carry an RC version')
        if production_certificate and metadata['signer_sha256'] != [production_certificate.lower()]:
            errors.append('Production signer does not match the confirmed certificate')
    else:
        if not re.fullmatch(r'\d+\.\d+\.\d+', expected_version):errors.append('Stable version must not contain a prerelease suffix')
        if not production_certificate or not re.fullmatch(r'[0-9a-fA-F]{64}', production_certificate):errors.append('Confirmed production certificate SHA256 is required')
        elif metadata['signer_sha256'] != [production_certificate.lower()]:errors.append('Production signer does not match the confirmed certificate')
        if DEVELOPMENT_CERT in metadata['signer_sha256'] or metadata['debug_signer_dn']:errors.append('Development signer is not allowed for stable publication')
    return errors

def published_release_violations(release, channel, version, version_code, apk_size, apk_sha256):
    if not isinstance(release, dict) or not isinstance(release.get('assets'), list):
        return ['Expected GitHub release metadata with assets']

    errors = []
    if release.get('draft') is not False or release.get('prerelease') is not (channel == 'candidate'):
        errors.append('GitHub release visibility or channel does not match')
    if release.get('tag_name') != f'weave-next-v{version}':
        errors.append('GitHub release tag does not match the APK version')

    basename = f'Weave-Next-{version}-build{version_code}'
    apk_name = f'{basename}-arm64-v8a.apk'
    expected = (apk_name, f'{basename}-ARM64-Corresponding-Source.zip', f'{basename}-ARM64-Notices.zip')
    assets = [asset for asset in release['assets'] if isinstance(asset, dict)]
    matching_apk = re.compile(rf'Weave-Next-{re.escape(version)}-build[1-9][0-9]*-arm64-v8a\.apk')
    if sum(1 for asset in assets if matching_apk.fullmatch(str(asset.get('name', '')))) > 1:
        errors.append('GitHub release has more than one matching Weave Next ARM64 APK')
    for name in expected:
        entries = [asset for asset in assets if asset.get('name') == name]
        if len(entries) != 1:
            errors.append(f'Expected exactly one GitHub asset named {name}')
            continue
        asset = entries[0]
        size, digest = asset.get('size'), asset.get('digest')
        if (asset.get('state') != 'uploaded' or type(size) is not int or size <= 0
                or not isinstance(digest, str) or not re.fullmatch(r'sha256:[0-9a-f]{64}', digest)):
            errors.append(f'GitHub asset is missing uploaded bytes or a SHA-256 digest: {name}')
        elif name == apk_name and (size != apk_size or digest != f'sha256:{apk_sha256}'):
            errors.append('GitHub APK size or digest does not match the audited file')
    return errors

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk',type=Path);parser.add_argument('--channel',choices=['candidate','stable'],required=True)
    parser.add_argument('--application-id',choices=[LEGACY_APP_ID,NEXT_APP_ID],default=LEGACY_APP_ID)
    parser.add_argument('--version',required=True);parser.add_argument('--version-code',type=int,required=True)
    parser.add_argument('--production-certificate-sha256',help='Public certificate fingerprint only; never pass a private key')
    parser.add_argument('--release-json',type=Path,help='Additionally check the public Weave Next GitHub release metadata')
    parser.add_argument('--sdk',type=Path,default=os.environ.get('ANDROID_HOME'))
    parser.add_argument('--output',type=Path)
    args=parser.parse_args()
    if not args.sdk:parser.error('ANDROID_HOME or --sdk is required')
    if args.release_json and args.application_id != NEXT_APP_ID:
        parser.error('--release-json requires the Weave Next application ID')
    try:
        expected_core_hash = expected_packaged_core_hash(args.sdk)
        release = json.loads(args.release_json.read_text(encoding='utf-8')) if args.release_json else None
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.error(str(error))
    tool_dir=args.sdk/'build-tools/36.0.0'
    def run(name,*options):return subprocess.check_output([str(tool_dir/name),*map(str,options)],text=True,stderr=subprocess.STDOUT)
    badging=run('aapt2','dump','badging',args.apk)
    certificates=run('apksigner','verify','--verbose','--print-certs',args.apk)
    manifest=run('aapt2','dump','xmltree',args.apk,'--file','AndroidManifest.xml')
    metadata=parse_metadata(badging,certificates)
    errors=violations(metadata,args.channel,args.version,args.version_code,args.production_certificate_sha256,args.application_id)
    if re.search(r'android:testOnly[^\n]*0xffffffff',manifest):errors.append('APK is marked testOnly')
    if 'android:allowBackup' not in manifest or re.search(r'android:allowBackup[^\n]*0xffffffff',manifest):errors.append('Android app backup must remain disabled')
    if re.search(r'android:usesCleartextTraffic[^\n]*0xffffffff',manifest):errors.append('App-wide cleartext traffic must remain disabled')
    with zipfile.ZipFile(args.apk) as z:
        names=z.namelist()
        core_hash=hashlib.sha256(z.read('lib/arm64-v8a/libclash.so')).hexdigest()
        if core_hash!=expected_core_hash:errors.append('Packaged native core does not match the locked and stripped core')
        dex=b''.join(z.read(n) for n in names if re.fullmatch(r'classes\d*\.dex',n))
        for contract in ['NativeBridge','NativeCompletion','NativeTunCallback']:
            if ('Lio/weave/client/core/bridge/'+contract+';').encode() not in dex:errors.append('JNI contract missing after R8: '+contract)
        for fixture in ['Build105SubscriptionBaselineKt','HomeStateFixturesKt']:
            if fixture.encode() in dex:errors.append('Debug screen fixtures leaked into APK')
        if any(n.endswith('cache.db') for n in names):errors.append('Runtime cache leaked into APK')
    apk_size = args.apk.stat().st_size
    apk_sha256 = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    if args.release_json:
        errors.extend(published_release_violations(release, args.channel, args.version, args.version_code, apk_size, apk_sha256))
    result={'channel':args.channel,'passed':not errors,'errors':errors,'metadata':metadata,
        'bytes':apk_size,'sha256':apk_sha256,'release_metadata_checked':args.release_json is not None,
        'native_core_sha256':core_hash,'expected_native_core_sha256':expected_core_hash,
        'signature_verified':True,'installed_or_vpn_tested':False}
    if args.output:args.output.write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps(result,indent=2));raise SystemExit(0 if not errors else 1)

if __name__=='__main__':main()
