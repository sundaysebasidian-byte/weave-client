#!/usr/bin/env python3
"""Inspect APK bytes using installed Android tools; never install or sign an APK."""
import argparse, hashlib, json, os, re, struct, subprocess, tempfile, zipfile
from pathlib import Path

DEVELOPMENT_CERT = '54271ffd8e45ca026f886b96a78a55fa97ff4175c7403f4938310047a4f784c2'
REPOSITORY = Path(__file__).resolve().parents[1]
LEGACY_APP_ID = 'io.weave.client'
NEXT_APP_ID = 'io.weave.client.next'
ABI_LABEL = {'arm64-v8a':'ARM64', 'x86_64':'X86_64'}
ABI_MACHINE = {'arm64-v8a':183, 'x86_64':62}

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

def expected_packaged_core_hash(sdk, abi='arm64-v8a'):
    if abi not in ABI_LABEL: raise ValueError('Unsupported release ABI')
    lock = (REPOSITORY / 'core-lock.properties').read_text(encoding='utf-8')
    source_hash = locked_value(lock, f'libclash.{abi}.sha256', r'[0-9a-f]{64}')
    ndk = locked_value(lock, 'ndk.version', r'\d+\.\d+\.\d+')
    source = REPOSITORY / 'app/src/main/jniLibs' / abi / 'libclash.so'
    if hashlib.sha256(source.read_bytes()).hexdigest() != source_hash:
        raise ValueError(f'Checkout {ABI_LABEL[abi]} core does not match core-lock.properties')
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

def violations(metadata, channel, expected_version, expected_code, production_certificate=None, expected_application_id=LEGACY_APP_ID, expected_abi='arm64-v8a'):
    errors=[]
    if expected_application_id not in {LEGACY_APP_ID, NEXT_APP_ID} or metadata['application_id'] != expected_application_id:errors.append('Wrong application ID')
    if metadata['version_name'] != expected_version or metadata['version_code'] != expected_code:errors.append('Unexpected application version')
    if metadata['debuggable']:errors.append('APK is debuggable')
    if expected_abi not in ABI_LABEL:errors.append('Unsupported release ABI')
    elif metadata['abis'] != [expected_abi]:errors.append(f'Expected exactly one {ABI_LABEL[expected_abi]} ABI')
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

def published_release_violations(release, channel, version, version_code, apk_size, apk_sha256, abi='arm64-v8a'):
    if abi not in ABI_LABEL: return ['Unsupported release ABI']
    if not isinstance(release, dict) or not isinstance(release.get('assets'), list):
        return ['Expected GitHub release metadata with assets']

    errors = []
    if release.get('draft') is not False or release.get('prerelease') is not (channel == 'candidate'):
        errors.append('GitHub release visibility or channel does not match')
    if release.get('tag_name') != f'weave-next-v{version}':
        errors.append('GitHub release tag does not match the APK version')

    basename = f'Weave-Next-{version}-build{version_code}'
    apk_name = f'{basename}-{abi}.apk'
    label = ABI_LABEL[abi]
    expected = (apk_name, f'{basename}-{label}-Corresponding-Source.zip', f'{basename}-{label}-Notices.zip')
    assets = [asset for asset in release['assets'] if isinstance(asset, dict)]
    matching_apk = re.compile(rf'Weave-Next-{re.escape(version)}-build[1-9][0-9]*-{re.escape(abi)}\.apk')
    if sum(1 for asset in assets if matching_apk.fullmatch(str(asset.get('name', '')))) > 1:
        errors.append(f'GitHub release has more than one matching Weave Next {label} APK')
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

def native_archive_violations(z, abi):
    """Static native path and ELF shape checks in addition to APK signature and locked core."""
    if abi not in ABI_MACHINE: return ['Unsupported release ABI']
    errors = []
    entries = z.infolist()
    names = [e.filename for e in entries]
    if len(names) != len(set(names)): errors.append('Duplicate APK ZIP member')
    selected = set()
    for entry in entries:
        name = entry.filename
        if entry.is_dir(): continue
        if not name.lower().startswith('lib/'): continue
        match = re.fullmatch(r'lib/([^/]+)/lib[A-Za-z0-9_.+-]+\.so', name)
        if not match or match[1] != abi:
            errors.append('Unexpected native library path: ' + name)
            continue
        selected.add(name)
        with z.open(entry) as file:
            header = file.read(64)
        if (len(header) != 64 or header[:7] != b'\x7fELF\x02\x01\x01'
                or struct.unpack_from('<HHI', header, 16) != (3, ABI_MACHINE[abi], 1)
                or struct.unpack_from('<H', header, 52)[0] != 64):
            errors.append('Wrong native ELF ABI: ' + name)
    for library in ('libbridge.so', 'libclash.so'):
        if f'lib/{abi}/{library}' not in selected:
            errors.append('Missing native library: ' + library)
    return errors


def expected_dual_names(version, code):
    if not re.fullmatch(r'(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})(?:-rc[1-9][0-9]{0,5})?', version) or type(code) is not int or not 1 <= code <= 2147483647:
        raise ValueError('Noncanonical Weave Next version/build')
    basename = f'Weave-Next-{version}-build{code}'
    return tuple(name for abi, label in ABI_LABEL.items() for name in
                 (f'{basename}-{abi}.apk', f'{basename}-{label}-Corresponding-Source.zip',
                  f'{basename}-{label}-Notices.zip'))


def dual_material_violations(release, channel, version, code, directory):
    """Hash actual local six-file material and compare exact public release roster.
    Run the complete APK audit separately for each ABI, and independently inspect legal contents."""
    expected = expected_dual_names(version, code)
    if not isinstance(release, dict) or not isinstance(release.get('assets'), list):
        return ['Expected GitHub release metadata with assets']
    errors = []
    if release.get('draft') is not False or release.get('prerelease') is not (channel == 'candidate') or release.get('tag_name') != f'weave-next-v{version}':
        errors.append('GitHub dual release visibility, channel or tag does not match')
    assets = release['assets']
    if len(assets) != len(expected) or any(not isinstance(a, dict) for a in assets):
        return errors + ['Expected exactly six dual-ABI GitHub assets']
    if directory.is_symlink() or not directory.is_dir():
        return errors + ['Expected an ordinary dedicated dual material directory']
    if {p.name for p in directory.iterdir()} != set(expected):
        return errors + ['Local dual material roster must be exactly six files']
    for name in expected:
        matches = [a for a in assets if a.get('name') == name]
        local = directory / name
        if len(matches) != 1:
            errors.append('Expected exactly one dual asset: ' + name)
            continue
        if local.is_symlink() or not local.is_file():
            errors.append('Missing ordinary local dual material: ' + name)
            continue
        a = matches[0]
        with local.open('rb') as f:
            digest = hashlib.file_digest(f, 'sha256').hexdigest()
        size = local.stat().st_size
        url = f'https://github.com/sundaysebasidian-byte/weave-client/releases/download/weave-next-v{version}/{name}'
        if (a.get('state') != 'uploaded' or type(a.get('size')) is not int or size <= 0 or
                a['size'] != size or a.get('digest') != 'sha256:' + digest or a.get('browser_download_url') != url):
            errors.append('Dual material byte/digest/URL mismatch: ' + name)
    return errors


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk',type=Path);parser.add_argument('--channel',choices=['candidate','stable'],required=True)
    parser.add_argument('--application-id',choices=[LEGACY_APP_ID,NEXT_APP_ID],default=LEGACY_APP_ID)
    parser.add_argument('--version',required=True);parser.add_argument('--version-code',type=int,required=True)
    parser.add_argument('--production-certificate-sha256',help='Public certificate fingerprint only; never pass a private key')
    parser.add_argument('--abi',choices=tuple(ABI_LABEL),default='arm64-v8a',help='Audit the explicitly selected ABI; historical default remains ARM64')
    parser.add_argument('--release-json',type=Path,help='Additionally check the public Weave Next GitHub release metadata')
    parser.add_argument('--dual-material-dir',type=Path,help='Compare all six actual dual-release local assets with the public release metadata; audit each APK separately')
    parser.add_argument('--sdk',type=Path,default=os.environ.get('ANDROID_HOME'))
    parser.add_argument('--output',type=Path)
    args=parser.parse_args()
    if not args.sdk:parser.error('ANDROID_HOME or --sdk is required')
    if args.release_json and args.application_id != NEXT_APP_ID:
        parser.error('--release-json requires the Weave Next application ID')
    if args.abi != 'arm64-v8a' and args.application_id != NEXT_APP_ID:parser.error('x86_64 is for Weave Next only')
    if args.dual_material_dir and not args.release_json:parser.error('--dual-material-dir requires --release-json')
    try:
        expected_core_hash = expected_packaged_core_hash(args.sdk, args.abi)
        release = json.loads(args.release_json.read_text(encoding='utf-8')) if args.release_json else None
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.error(str(error))
    tool_dir=args.sdk/'build-tools/36.0.0'
    def run(name,*options):return subprocess.check_output([str(tool_dir/name),*map(str,options)],text=True,stderr=subprocess.STDOUT)
    badging=run('aapt2','dump','badging',args.apk)
    certificates=run('apksigner','verify','--verbose','--print-certs',args.apk)
    manifest=run('aapt2','dump','xmltree',args.apk,'--file','AndroidManifest.xml')
    metadata=parse_metadata(badging,certificates)
    errors=violations(metadata,args.channel,args.version,args.version_code,args.production_certificate_sha256,args.application_id,args.abi)
    if re.search(r'android:testOnly[^\n]*0xffffffff',manifest):errors.append('APK is marked testOnly')
    if 'android:allowBackup' not in manifest or re.search(r'android:allowBackup[^\n]*0xffffffff',manifest):errors.append('Android app backup must remain disabled')
    if re.search(r'android:usesCleartextTraffic[^\n]*0xffffffff',manifest):errors.append('App-wide cleartext traffic must remain disabled')
    with zipfile.ZipFile(args.apk) as z:
        names=z.namelist()
        errors.extend(native_archive_violations(z, args.abi))
        path=f'lib/{args.abi}/libclash.so'
        core_hash=hashlib.sha256(z.read(path)).hexdigest() if path in names else None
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
        errors.extend(published_release_violations(release, args.channel, args.version, args.version_code, apk_size, apk_sha256, args.abi))
    if args.dual_material_dir:
        errors.extend(dual_material_violations(release, args.channel, args.version, args.version_code, args.dual_material_dir))
        local_apk=args.dual_material_dir / f'Weave-Next-{args.version}-build{args.version_code}-{args.abi}.apk'
        if local_apk.is_symlink() or not local_apk.is_file() or hashlib.sha256(local_apk.read_bytes()).hexdigest()!=apk_sha256:
            errors.append('Audited APK is not the selected dual material')
    result={'channel':args.channel,'passed':not errors,'errors':errors,'metadata':metadata,
        'bytes':apk_size,'sha256':apk_sha256,'release_metadata_checked':args.release_json is not None,
        'abi':args.abi,'dual_material_checked':args.dual_material_dir is not None,
        'native_core_sha256':core_hash,'expected_native_core_sha256':expected_core_hash,
        'signature_verified':True,'installed_or_vpn_tested':False}
    if args.output:args.output.write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps(result,indent=2));raise SystemExit(0 if not errors else 1)

if __name__=='__main__':main()
