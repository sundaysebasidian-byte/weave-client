import hashlib, importlib.util, io, re, struct, tempfile, unittest, zipfile
from pathlib import Path
spec=importlib.util.spec_from_file_location('releasecheck',Path(__file__).with_name('verify-android-artifact.py'));check=importlib.util.module_from_spec(spec);spec.loader.exec_module(check)
class ReleaseArtifactPolicyTest(unittest.TestCase):
    def metadata(self,**changes):
        value={'application_id':'io.weave.client','version_code':107,'version_name':'0.4.0-rc1','min_sdk':26,
            'debuggable':False,'abis':['arm64-v8a'],'permissions':list(check.ALLOWED_PERMISSIONS),
            'signer_sha256':[check.DEVELOPMENT_CERT],'debug_signer_dn':True}
        return value|changes
    def test_valid_optimized_candidate(self):self.assertEqual([],check.violations(self.metadata(),'candidate','0.4.0-rc1',107))
    def test_filename_does_not_hide_debuggable(self):self.assertIn('APK is debuggable',check.violations(self.metadata(debuggable=True),'candidate','0.4.0-rc1',107))
    def test_stable_rejects_developer_certificate(self):self.assertIn('Development signer is not allowed for stable publication',check.violations(self.metadata(version_name='0.4.0'),'stable','0.4.0',107,check.DEVELOPMENT_CERT))
    def test_stable_requires_owner_confirmed_signer(self):self.assertIn('Confirmed production certificate SHA256 is required',check.violations(self.metadata(version_name='0.4.0'),'stable','0.4.0',107))
    def test_stable_rejects_prerelease_suffix(self):self.assertIn('Stable version must not contain a prerelease suffix',check.violations(self.metadata(),'stable','0.4.0-rc1',107))
    def test_stable_accepts_matching_non_debug_signer(self):self.assertEqual([],check.violations(self.metadata(version_name='0.4.0',signer_sha256=['a'*64],debug_signer_dn=False),'stable','0.4.0',107,'a'*64))
    def test_wrong_production_signer_is_rejected(self):self.assertIn('Production signer does not match the confirmed certificate',check.violations(self.metadata(version_name='0.4.0',signer_sha256=['b'*64],debug_signer_dn=False),'stable','0.4.0',107,'a'*64))
    def test_universal_and_wrong_architecture_are_rejected(self):
        for abis in [['arm64-v8a','x86_64'],['x86_64'],[]]:self.assertIn('Expected exactly one ARM64 ABI',check.violations(self.metadata(abis=abis),'candidate','0.4.0-rc1',107))
    def test_added_permission_requires_review(self):self.assertIn('Unexpected Android permission',check.violations(self.metadata(permissions=['android.permission.QUERY_ALL_PACKAGES']),'candidate','0.4.0-rc1',107))
    def test_production_candidate_requires_exact_previous_certificate_when_requested(self):
        self.assertIn('Production signer does not match the confirmed certificate',check.violations(self.metadata(),'candidate','0.4.0-rc1',107,'a'*64))
        self.assertEqual([],check.violations(self.metadata(signer_sha256=['a'*64],debug_signer_dn=False),'candidate','0.4.0-rc1',107,'a'*64))
    def test_package_channels_are_not_interchangeable(self):
        next_permissions=[p.replace(check.LEGACY_APP_ID,check.NEXT_APP_ID) for p in check.ALLOWED_PERMISSIONS]
        next_apk=self.metadata(application_id=check.NEXT_APP_ID,permissions=next_permissions)
        self.assertIn('Wrong application ID',check.violations(next_apk,'candidate','0.4.0-rc1',107))
        self.assertEqual([],check.violations(next_apk,'candidate','0.4.0-rc1',107,expected_application_id=check.NEXT_APP_ID))
        self.assertIn('Wrong application ID',check.violations(self.metadata(),'candidate','0.4.0-rc1',107,expected_application_id=check.NEXT_APP_ID))
        bad_next=next_apk|{'permissions':list(check.ALLOWED_PERMISSIONS)}
        self.assertIn('Unexpected Android permission',check.violations(bad_next,'candidate','0.4.0-rc1',107,expected_application_id=check.NEXT_APP_ID))

    def test_wifi_and_package_installer_permissions_apply_only_to_next(self):
        permissions = list(check.NEXT_ONLY_PERMISSIONS)
        self.assertIn('Unexpected Android permission',
                      check.violations(self.metadata(permissions=permissions), 'candidate', '0.4.0-rc1', 107))
        next_apk = self.metadata(application_id=check.NEXT_APP_ID, permissions=permissions)
        self.assertEqual([], check.violations(next_apk, 'candidate', '0.4.0-rc1', 107,
                                               expected_application_id=check.NEXT_APP_ID))

    def test_manifest_asks_only_for_reviewed_permissions(self):
        # Catch a new permission in review, not after the release has been merged and signed.
        manifest=(Path(__file__).parents[1]/'app/src/main/AndroidManifest.xml').read_text(encoding='utf-8')
        asked=set(re.findall(r'<uses-permission[^>]*android:name="([^"]+)"',manifest))
        self.assertTrue(asked)
        self.assertEqual(set(),asked-check.ALLOWED_PERMISSIONS-check.NEXT_ONLY_PERMISSIONS)
    def test_lock_rejects_missing_duplicate_and_malformed_entries(self):
        key = 'libclash.arm64-v8a.sha256'
        digest = 'a' * 64
        valid = f'{key}={digest}'
        self.assertEqual(digest, check.locked_value(valid, key, r'[0-9a-f]{64}'))
        for content in ('', f'{valid}\n{valid}', f'{key}=invalid'):
            with self.subTest(content=content), self.assertRaises(ValueError):
                check.locked_value(content, key, r'[0-9a-f]{64}')

    def release(self, version='0.4.21', build=143, prerelease=False):
        name = f'Weave-Next-{version}-build{build}'
        return {'draft': False, 'prerelease': prerelease, 'tag_name': f'weave-next-v{version}', 'assets': [
            {'name': name + suffix, 'state': 'uploaded', 'size': 1337, 'digest': 'sha256:' + 'a' * 64}
            for suffix in ('-arm64-v8a.apk', '-ARM64-Corresponding-Source.zip', '-ARM64-Notices.zip')
        ]}

    def test_public_next_release_matches_tag_channel_and_assets(self):
        self.assertEqual([], check.published_release_violations(self.release(), 'stable', '0.4.21', 143, 1337, 'a' * 64))
        candidate = self.release('0.4.22-rc1', 144, prerelease=True)
        self.assertEqual([], check.published_release_violations(candidate, 'candidate', '0.4.22-rc1', 144, 1337, 'a' * 64))

    def test_public_release_rejects_wrong_tag_visibility_and_channel(self):
        for changes in ({'draft': True}, {'prerelease': True}, {'tag_name': 'windows-v0.4.21'}, {'assets': None}):
            with self.subTest(changes=changes):
                self.assertTrue(check.published_release_violations(self.release() | changes, 'stable', '0.4.21', 143, 1337, 'a' * 64))

    def test_public_release_rejects_mismatched_apk_or_missing_source_material(self):
        release = self.release()
        release['assets'][0]['digest'] = 'sha256:' + 'b' * 64
        release['assets'][1]['state'] = 'new'
        release['assets'].pop()
        errors = check.published_release_violations(release, 'stable', '0.4.21', 143, 1337, 'a' * 64)
        self.assertEqual(3, len(errors))
        self.assertIn('GitHub APK size or digest does not match the audited file', errors)
        self.assertTrue(any('Corresponding-Source.zip' in message for message in errors))
        self.assertTrue(any('Notices.zip' in message for message in errors))

    def test_public_release_rejects_multiple_builds_with_the_same_version(self):
        release = self.release()
        release['assets'].append(self.release(build=144)['assets'][0])
        errors = check.published_release_violations(release, 'stable', '0.4.21', 143, 1337, 'a' * 64)
        self.assertEqual(['GitHub release has more than one matching Weave Next ARM64 APK'], errors)
    def test_explicit_x86_policy_keeps_default_arm_guard(self):
        meta=self.metadata(abis=['x86_64'])
        self.assertIn('Expected exactly one ARM64 ABI', check.violations(meta,'candidate','0.4.0-rc1',107))
        self.assertEqual([],check.violations(meta,'candidate','0.4.0-rc1',107,expected_abi='x86_64'))
        self.assertIn('Expected exactly one X86_64 ABI',check.violations(self.metadata(),'candidate','0.4.0-rc1',107,expected_abi='x86_64'))
        self.assertIn('Expected exactly one X86_64 ABI',check.violations(self.metadata(abis=['arm64-v8a','x86_64']),'candidate','0.4.0-rc1',107,expected_abi='x86_64'))

    def test_x86_public_asset_and_arm_stay_separate(self):
        r=self.release()
        r['assets'] += [dict(a, name=a['name'].replace('arm64-v8a','x86_64').replace('ARM64','X86_64'))
                        for a in r['assets']]
        self.assertEqual([], check.published_release_violations(r,'stable','0.4.21',143,1337,'a'*64))
        self.assertEqual([], check.published_release_violations(r,'stable','0.4.21',143,1337,'a'*64,'x86_64'))
        r['assets'].append(dict(r['assets'][3]))
        self.assertEqual([],check.published_release_violations(r,'stable','0.4.21',143,1337,'a'*64))
        self.assertIn('GitHub release has more than one matching Weave Next X86_64 APK',check.published_release_violations(r,'stable','0.4.21',143,1337,'a'*64,'x86_64'))

    def test_native_archive_path_and_elf_machine(self):
        def header(machine):
            b=bytearray(64); b[:7]=bytes((127,69,76,70,2,1,1))
            struct.pack_into('<HHI',b,16,3,machine,1);struct.pack_into('<H',b,52,64)
            return bytes(b)
        def audit(abi, rows):
            data=io.BytesIO()
            with zipfile.ZipFile(data,'w') as z:
                for name, value in rows:z.writestr(name,value)
            data.seek(0)
            with zipfile.ZipFile(data) as z:return check.native_archive_violations(z,abi)
        for abi,machine in check.ABI_MACHINE.items():
            rows=[(f'lib/{abi}/libbridge.so',header(machine)),(f'lib/{abi}/libclash.so',header(machine))]
            self.assertEqual([],audit(abi,rows))
            self.assertTrue(audit(abi,rows[:1]))
            self.assertTrue(audit(abi,[(rows[0][0],header(62 if machine==183 else 183)),rows[1]]))
            self.assertTrue(audit(abi,rows+[('lib/x86/libother.so',header(machine))]))
            self.assertTrue(audit(abi,rows+[('lib/'+abi+'/../libother.so',header(machine))]))
            self.assertTrue(audit(abi,[(rows[0][0],b'short'),rows[1]]))

    def test_dual_material_uses_all_actual_bytes_and_canonical_urls(self):
        version='0.8.37'; code=205;tag='weave-next-v'+version
        names=check.expected_dual_names(version,code)
        with tempfile.TemporaryDirectory() as tmp:
            directory=Path(tmp);assets=[]
            for n in names:
                b=n.encode();(directory/n).write_bytes(b)
                assets.append({'name':n,'size':len(b),'digest':'sha256:'+hashlib.sha256(b).hexdigest(),
                    'state':'uploaded','browser_download_url':f'https://github.com/sundaysebasidian-byte/weave-client/releases/download/{tag}/{n}'})
            release={'tag_name':tag,'draft':False,'prerelease':False,'assets':list(reversed(assets))}
            self.assertEqual([],check.dual_material_violations(release,'stable',version,code,directory))
            for change in ({'digest':'sha256:'+'a'*64},{'size':True},{'browser_download_url':'https://example.invalid/app.apk'},{'state':'new'}):
                wrong=dict(release,assets=[dict(release['assets'][0],**change)]+release['assets'][1:])
                self.assertTrue(check.dual_material_violations(wrong,'stable',version,code,directory))
            self.assertTrue(check.dual_material_violations(dict(release,assets=release['assets'][:5]),'stable',version,code,directory))
            self.assertTrue(check.dual_material_violations(dict(release,assets=[assets[1]]+assets[1:]),'stable',version,code,directory))
            (directory/names[-1]).write_bytes(b'different')
            self.assertTrue(check.dual_material_violations(release,'stable',version,code,directory))

if __name__=='__main__':unittest.main()
