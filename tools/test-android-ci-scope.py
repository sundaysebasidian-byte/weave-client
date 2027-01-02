#!/usr/bin/env python3
"""Offline real-Git and actual workflow aggregate controls; no device or network."""
import copy
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

P = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('scope', P / 'android-ci-scope.py')
S = importlib.util.module_from_spec(spec)
spec.loader.exec_module(S)
A, B, C = 'a' * 40, 'b' * 40, 'c' * 40
REPO = {'id': S.REPO, 'owner': {'id': S.OWNER}}
BASE_ENV = {'GITHUB_ACTIONS': 'true', 'GITHUB_REPOSITORY_ID': str(S.REPO),
            'GITHUB_REPOSITORY_OWNER_ID': str(S.OWNER), 'GITHUB_SHA': C}
MAIN_ENV = dict(BASE_ENV, GITHUB_EVENT_NAME='push', GITHUB_REF='refs/heads/main')
MAIN = {'repository': REPO, 'ref': 'refs/heads/main', 'before': A, 'after': C,
        'deleted': False, 'forced': False}
PR_ENV = dict(BASE_ENV, GITHUB_EVENT_NAME='pull_request', GITHUB_REF='refs/pull/11/merge')
PR = {'number': 11, 'repository': REPO, 'pull_request': {
    'base': {'ref': 'main', 'sha': A, 'repo': REPO},
    'head': {'ref': 'fix/windows', 'sha': B, 'repo': REPO}}}


class PolicyTests(unittest.TestCase):
    def test_exact_main_and_pr(self):
        self.assertEqual(S.select_pair(MAIN_ENV, MAIN, C, [B]), (A, C))
        self.assertEqual(S.select_pair(PR_ENV, PR, C, [A, B]), (A, C))

    def test_manual_external_daily_always_full(self):
        for env in [dict(BASE_ENV, GITHUB_EVENT_NAME='workflow_dispatch'),
                    dict(PR_ENV, GITHUB_REPOSITORY_ID='999'),
                    dict(PR_ENV, GITHUB_REPOSITORY_OWNER_ID='999')]:
            self.assertIsNone(S.select_pair(env, PR, C, [A, B]))
        for key, value in [('ref', 'ux/android-daily-2026-12-31'), ('repo', {'id': 999})]:
            e = copy.deepcopy(PR)
            e['pull_request']['head'][key] = value
            self.assertIsNone(S.select_pair(PR_ENV, e, C, [A, B]))
        e = copy.deepcopy(PR)
        e['pull_request']['base']['ref'] = 'feature'
        self.assertIsNone(S.select_pair(PR_ENV, e, C, [A, B]))

    def test_bad_main_event_cannot_skip(self):
        for key, value in [('after', A), ('forced', True), ('deleted', True),
                           ('before', '0' * 40), ('before', '--help'),
                           ('ref', 'refs/heads/other'), ('repository', {})]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                S.select_pair(MAIN_ENV, dict(MAIN, **{key: value}), C, [B])
        with self.assertRaises(ValueError):
            S.select_pair(dict(MAIN_ENV, GITHUB_SHA=A), MAIN, C, [B])

    def test_bad_pr_ancestry_cannot_skip(self):
        for parents in ([A], [B, A], [A, C], [A, B, C]):
            with self.assertRaises(ValueError):
                S.select_pair(PR_ENV, PR, C, parents)
        with self.assertRaises(ValueError):
            S.select_pair(dict(PR_ENV, GITHUB_REF='refs/pull/12/merge'), PR, C, [A, B])

    def test_stale_base_can_only_skip_with_exact_first_parent_advance(self):
        d = 'd' * 40
        seen = []
        def proven(old, new):
            seen.append((old, new))
            return (old, new) == (A, d)
        self.assertEqual(S.select_pair(PR_ENV, PR, C, [d, B], proven), (d, C))
        self.assertEqual(seen, [(A, d)])
        self.assertIsNone(S.select_pair(PR_ENV, PR, C, [d, B], lambda *a: False))
        with self.assertRaises(ValueError):
            S.select_pair(PR_ENV, PR, C, [d, A], proven)
        with self.assertRaises(ValueError):
            S.select_pair(PR_ENV, PR, C, [B, B], proven)

    def test_shallow_ancestry_fetch_is_bounded_and_fails_closed(self):
        d = 'd' * 40
        calls = []
        fetched = False
        def fake(*args):
            nonlocal fetched
            calls.append(args)
            if args == ('rev-list', '--first-parent', '--max-count=9', d):
                return ((d + '\n' + A + '\n') if fetched else d + '\n').encode()
            if args == ('remote', 'get-url', 'origin'):
                return (S.ORIGIN + '\n').encode()
            if args == ('fetch', '--no-tags', '--depth=9', 'origin', d):
                fetched = True
                return b''
            self.fail(f'Unexpected git invocation: {args}')
        with patch.object(S, 'git', side_effect=fake):
            self.assertTrue(S.first_parent_advance(A, d))
        self.assertEqual(calls.count(('fetch', '--no-tags', '--depth=9', 'origin', d)), 1)
        with patch.object(S, 'git', side_effect=[(d+'\n').encode(), b'https://other.invalid/repo\n']) as blocked:
            self.assertFalse(S.first_parent_advance(A, d))
            self.assertEqual(blocked.call_count, 2)

    def test_unrelated_platform_paths_and_unknowns(self):
        self.assertEqual(S.mode_for({b'windows/src/a.cs', b'windows/tests/b.ps1'}),
                         'unrelated-platform')
        self.assertEqual(S.mode_for({b'macos/file', b'ios/file', b'.github/workflows/windows-preview.yml'}),
                         'unrelated-platform')
        # An allowlist, not an Android path denylist: new/shared/unfamiliar inputs take full.
        for item in [b'app/src/a.kt', b'core-patches/a.patch', b'gradle.properties', b'native/foo',
                     b'tools/new.py', b'CHANGELOG.md', b'NOTICE', b'.github/workflows/android.yml',
                     b'.github/workflows/windows-preview.yml.bak', b'windows-file/evil', b'Windows/foo',
                     b'weave-future-platform/a', b'windows', b'gradle/wrapper/gradle-wrapper.jar']:
            self.assertEqual(S.mode_for({b'windows/test', item}), 'full', item)
        self.assertEqual(S.mode_for(set()), 'full')

    def test_bootstrap_only_exact_old_workflow_and_exact_paths(self):
        self.assertEqual(S.mode_for(S.BOOTSTRAP_PATHS, S.BOOTSTRAP_WORKFLOW), 'routing-bootstrap')
        for paths, old in [(S.BOOTSTRAP_PATHS, 'a' * 40),
                           (S.BOOTSTRAP_PATHS - {S.WORKFLOW}, S.BOOTSTRAP_WORKFLOW),
                           (S.BOOTSTRAP_PATHS | {b'app/build.gradle.kts'}, S.BOOTSTRAP_WORKFLOW),
                           (S.BOOTSTRAP_PATHS | {b'windows/file'}, S.BOOTSTRAP_WORKFLOW)]:
            self.assertEqual(S.mode_for(paths, old), 'full')

    def test_duplicate_json_key_denied(self):
        with self.assertRaises(ValueError):
            json.loads('{"after":1,"after":2}', object_pairs_hook=S.unique)


def release_row(platform, version, text='notes', day='2026-12-31'):
    return ('| [v' + version + '](https://github.com/sundaysebasidian-byte/'
            'weave-client/releases/tag/' + platform + '-v' + version + ') | '
            + day + ' | ' + text + ' |\n')


def changelog_fixture():
    return ('# Changelog\n\nShared policies unchanged.\n\n'
            '## Android（Weave Next）\n\nAndroid row X\n\n'
            '## Windows\n\nWindows guidance.\n\n' +
            S.TABLE_HEADER + S.TABLE_SEPARATOR + release_row('windows', '0.5.7') +
            '\n## macOS\n\nMac guidance.\n\n' +
            S.TABLE_HEADER + S.TABLE_SEPARATOR + release_row('macos', '0.2.0') +
            '\n## iOS\n\nNot released.\n')


class ChangelogTests(unittest.TestCase):
    def test_canonical_windows_mac_and_standalone_updates(self):
        src = changelog_fixture()
        win = release_row('windows', '0.5.7')
        mac = release_row('macos', '0.2.0')
        old = src.encode()
        new = src.replace(win, release_row('windows', '0.5.8') + win).encode()
        self.assertEqual(S.platform_changelog_delta(old, new), ('windows',))
        new = src.replace(mac, release_row('macos', '0.3.0') + mac).encode()
        self.assertEqual(S.platform_changelog_delta(old, new), ('macos',))
        new = src.replace(win, release_row('windows', '0.5.7', 'date correction')).encode()
        self.assertEqual(S.platform_changelog_delta(old, new), ('windows',))
        for paths in ({S.CHANGELOG}, {S.CHANGELOG, b'windows/releases/stable.txt'}):
            self.assertEqual(S.mode_for(paths, changelog_platforms=('windows',)),
                             'unrelated-platform')
        self.assertEqual(S.mode_for({S.CHANGELOG, b'tests/fixtures/https/server.py'},
                                    changelog_platforms=('macos',)), 'full')

    def test_unrelated_rows_cannot_hide_other_content(self):
        src = changelog_fixture()
        win = release_row('windows', '0.5.7')
        changed = src.replace(win, release_row('windows', '0.5.8') + win)
        for new in (changed.replace('Android row X', 'Android row Y'),
                    changed.replace('Shared policies unchanged.', 'Shared policy changed.'),
                    changed.replace('## Windows', '## Unknown'),
                    changed.replace('## iOS', '## New platform'),
                    changed.replace('Mac guidance.', 'Mac guidance changed.'),
                    changed.replace(S.TABLE_SEPARATOR, '| --- | --- | --- |\n', 1),
                    changed.replace('Not released.', S.TABLE_HEADER + S.TABLE_SEPARATOR +
                                    release_row('ios', '0.1.0')).rstrip() + '\n'):
            with self.subTest(new=new):
                self.assertEqual(S.platform_changelog_delta(src.encode(), new.encode()), ())

    def test_malformed_unknown_rows_and_invalid_encoding_full(self):
        src = changelog_fixture()
        win = release_row('windows', '0.5.7')
        for bad in (release_row('windows', '0.5.8').replace('windows-v0.5.8','macos-v0.5.8'),
                    release_row('windows', '0.5.8', day='2026-02-30'),
                    release_row('windows', '0.5.8').replace('https://github.com','https://other.invalid'),
                    win, release_row('windows', '0.5.8').replace('notes', 'bad | cell')):
            self.assertEqual(S.platform_changelog_delta(src.encode(),
                             src.replace(win, bad + win).encode()), ())
        for bad in (b'\xff', src.encode()[:-1], src.encode().replace(b'\n', b'\r\n'),
                    src.encode() + b'\x00'):
            self.assertEqual(S.platform_changelog_delta(src.encode(), bad), ())


class ActualGitTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.original = os.getcwd()
        os.chdir(self.tmp.name)
        subprocess.run(['git', 'init', '-q'], check=True)
        subprocess.run(['git', 'config', 'user.name', 'Scope fixture'], check=True)
        subprocess.run(['git', 'config', 'user.email', 'scope@example.invalid'], check=True)
        self.write('app/src/old.kt', 'old')
        self.write('windows/old.cs', 'old')
        self.base = self.commit('base')

    def tearDown(self):
        os.chdir(self.original)
        self.tmp.cleanup()

    def write(self, p, body):
        p = Path(p)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(body)

    def commit(self, message):
        subprocess.run(['git', 'add', '-A'], check=True)
        subprocess.run(['git', 'commit', '-qm', message], check=True)
        return S.git('rev-parse', 'HEAD').decode().strip()

    def actual(self, head, old=None):
        old = old or self.base
        return S.evaluate(dict(MAIN_ENV, GITHUB_SHA=head), dict(MAIN, before=old, after=head))

    def test_real_stale_base_uses_actual_parent_and_never_skips_android_changes(self):
        subprocess.run(['git','checkout','-qb','pr'], check=True)
        self.write('windows/pending.cs','new')
        pr_head=self.commit('windows-only PR')
        subprocess.run(['git','checkout','-q','--detach',self.base],check=True)
        self.write('app/src/old.kt','already on main')
        advancing=self.commit('main advanced with Android')
        subprocess.run(['git','merge','--no-ff','--no-edit',pr_head],check=True, stdout=subprocess.PIPE)
        merge=S.git('rev-parse','HEAD').decode().strip()
        event=copy.deepcopy(PR); event['pull_request']['base']['sha']=self.base
        event['pull_request']['head']['sha']=pr_head
        actual=S.evaluate(dict(PR_ENV,GITHUB_SHA=merge),event)
        self.assertEqual(actual['base'],advancing)
        self.assertEqual(actual['event_base'],self.base)
        self.assertTrue(actual['base_advanced'])
        self.assertEqual(actual['mode'],'unrelated-platform')
        self.assertEqual(actual['paths'],['windows/pending.cs'])
        # A commit carried on the second-parent branch is not an approved base advance.
        self.assertFalse(S.first_parent_advance(pr_head, merge))
        # A genuine Android change in the PR is still full despite a newer base.
        subprocess.run(['git','checkout','-qb','pr2',self.base],check=True)
        self.write('app/src/new.kt','requires Android')
        pr2=self.commit('Android PR')
        subprocess.run(['git','checkout','-q','--detach',advancing],check=True)
        subprocess.run(['git','merge','--no-ff','--no-edit',pr2],check=True,stdout=subprocess.PIPE)
        merge2=S.git('rev-parse','HEAD').decode().strip();event['pull_request']['head']['sha']=pr2
        self.assertEqual(S.evaluate(dict(PR_ENV,GITHUB_SHA=merge2),event)['mode'],'full')

    def test_real_multi_commit_push_windows_then_android(self):
        self.write('windows/x.cs', 'new')
        one = self.commit('windows')
        self.assertEqual(self.actual(one)['mode'], 'unrelated-platform')
        self.write('app/src/old.kt', 'edited')
        two = self.commit('android')
        result = self.actual(two)
        self.assertEqual(result['mode'], 'full')
        self.assertEqual(result['paths'], ['app/src/old.kt', 'windows/x.cs'])

    def test_real_cross_root_rename_is_not_unrelated(self):
        Path('app/src/old.kt').rename('windows/moved.kt')
        head = self.commit('move')
        self.assertEqual(self.actual(head)['paths'], ['app/src/old.kt', 'windows/moved.kt'])
        self.assertEqual(self.actual(head)['mode'], 'full')

    def test_real_deletion_and_odd_name(self):
        Path('windows/old.cs').unlink()
        self.write('windows/space\nline.cs', 'safe')
        head = self.commit('unrelated delete/add')
        self.assertEqual(self.actual(head)['mode'], 'unrelated-platform')
        self.assertEqual(self.actual(head)['changes'], 2)
        Path('app/src/old.kt').unlink()
        head = self.commit('android deletion')
        self.assertEqual(self.actual(head)['mode'], 'full')

    def test_real_more_than_300_changed_paths(self):
        for i in range(340):
            self.write(f'windows/x{i}.cs', str(i))
        self.write('zz-new-shared-file', 'late')
        head = self.commit('341 paths')
        result = self.actual(head)
        self.assertEqual(result['changes'], 341)
        self.assertEqual(result['mode'], 'full')
        self.assertFalse(result['tested_android'])

    def test_real_pr_merge_checkout(self):
        branch = S.git('branch', '--show-current').decode().strip()
        subprocess.run(['git', 'checkout', '-qb', 'candidate'], check=True)
        self.write('windows/new.cs', 'safe')
        head = self.commit('candidate')
        subprocess.run(['git', 'checkout', '-q', branch], check=True)
        subprocess.run(['git', 'merge', '--no-ff', '-qm', 'virtual merge', 'candidate'], check=True)
        merge = S.git('rev-parse', 'HEAD').decode().strip()
        pr = copy.deepcopy(PR)
        pr['pull_request']['base']['sha'] = self.base
        pr['pull_request']['head']['sha'] = head
        result = S.evaluate(dict(PR_ENV, GITHUB_SHA=merge), pr)
        self.assertEqual(result['mode'], 'unrelated-platform')
        self.assertEqual(result['paths'], ['windows/new.cs'])


    def test_real_changelog_release_and_cross_platform_shared_fixture(self):
        src = changelog_fixture()
        self.write('CHANGELOG.md', src)
        base = self.commit('changelog baseline')
        changed = src.replace(release_row('windows', '0.5.7'),
                              release_row('windows', '0.5.8') + release_row('windows', '0.5.7'))
        self.write('CHANGELOG.md', changed)
        self.write('windows/releases/stable.txt', 'new')
        one = self.commit('windows release')
        actual = self.actual(one, base)
        self.assertEqual(actual['mode'], 'unrelated-platform')
        self.assertEqual(actual['changelog_platforms'], ['windows'])
        self.write('tests/fixtures/https/server.py', 'shared changed')
        two = self.commit('shared fixture changed')
        actual = self.actual(two, base)
        self.assertEqual(actual['mode'], 'full')
        self.assertNotIn('changelog_platforms', actual)

    def test_real_changelog_symlink_mode_or_deletion_full(self):
        src = changelog_fixture()
        self.write('CHANGELOG.md', src)
        base = self.commit('changelog baseline')
        changed = src.replace(release_row('windows', '0.5.7'),
                              release_row('windows', '0.5.8') + release_row('windows', '0.5.7'))
        self.write('CHANGELOG.md', changed)
        os.chmod('CHANGELOG.md', 0o755)
        executable = self.commit('changed executable mode')
        self.assertEqual(self.actual(executable, base)['mode'], 'full')
        Path('CHANGELOG.md').unlink()
        Path('CHANGELOG.md').symlink_to('windows/old.cs')
        symlink = self.commit('changed symlink')
        self.assertEqual(self.actual(symlink, base)['mode'], 'full')
        Path('CHANGELOG.md').unlink()
        deleted = self.commit('deleted root changelog')
        self.assertEqual(self.actual(deleted, base)['mode'], 'full')


class WorkflowTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflow = (P.parent / '.github/workflows/android.yml').read_text()
        tail = cls.workflow.split('- name: Require all Android checks', 1)[1].split('        run: |\n', 1)[1]
        cls.cmd = '\n'.join(x[10:] for x in tail.splitlines() if x.startswith('          '))

    def run_aggregate(self, expected, **delta):
        env = {'CHANGE_SCOPE_RESULT': 'success', 'CHANGE_SCOPE_MODE': 'unrelated-platform',
               'VERIFY_RESULT': 'skipped', 'LINUX_RESULT': 'skipped',
               'STORAGE_RESULT': 'skipped', 'MANAGED_RESULT': 'skipped',
               'MAIN_SCOPE': 'false', 'MAIN_ADMISSION_RESULT': 'skipped',
               'MAIN_ADMISSION_MODE': '', 'MANAGED_SCOPE': 'false'}
        env.update(delta)
        result = subprocess.run(['bash', '-e', '-c', self.cmd], env=dict(os.environ, **env),
                                capture_output=True)
        self.assertEqual(result.returncode, expected, (env, result.stdout, result.stderr))

    def test_inert_route_positive_and_failure_controls(self):
        for mode in ('unrelated-platform', 'routing-bootstrap'):
            self.run_aggregate(0, CHANGE_SCOPE_MODE=mode)
            self.run_aggregate(0, CHANGE_SCOPE_MODE=mode, MAIN_SCOPE='true',
                               MAIN_ADMISSION_RESULT='success', MAIN_ADMISSION_MODE='legacy')
            self.run_aggregate(0, CHANGE_SCOPE_MODE=mode, MAIN_SCOPE='true',
                               MAIN_ADMISSION_RESULT='success', MAIN_ADMISSION_MODE='reuse')
            for k, v in [('CHANGE_SCOPE_RESULT', 'failure'), ('CHANGE_SCOPE_RESULT', 'skipped'),
                         ('CHANGE_SCOPE_RESULT', 'cancelled'), ('MANAGED_SCOPE', 'true'),
                         ('MAIN_SCOPE', ''), ('MAIN_ADMISSION_RESULT', 'failure')]:
                self.run_aggregate(1, **dict({'CHANGE_SCOPE_MODE': mode}, **{k: v}))
            for k in ('VERIFY_RESULT', 'LINUX_RESULT', 'STORAGE_RESULT', 'MANAGED_RESULT'):
                for v in ('failure', 'success', 'cancelled'):
                    self.run_aggregate(1, CHANGE_SCOPE_MODE=mode, **{k: v})
            self.run_aggregate(1, CHANGE_SCOPE_MODE=mode, MAIN_SCOPE='true',
                               MAIN_ADMISSION_RESULT='success', MAIN_ADMISSION_MODE='unknown')
        self.run_aggregate(1, CHANGE_SCOPE_MODE='unknown')
        self.run_aggregate(1, CHANGE_SCOPE_MODE='full')

    def test_actual_job_guard_wiring(self):
        sections = {}
        current = None
        for line in self.workflow.splitlines():
            if line.startswith('  ') and not line.startswith('   ') and line.endswith(':') and not line.lstrip().startswith('#'):
                current = line[2:-1]
                sections[current] = []
            elif current:
                sections[current].append(line)
        for name in ('linux-verification', 'linux-build', 'storage-on-disposable-emulator'):
            job = '\n'.join(sections[name])
            cond = next(x for x in sections[name] if x.startswith('    if: '))
            self.assertIn('needs: [main-admission, android-change-scope]', job)
            self.assertIn("always() && needs.android-change-scope.result == 'success' && needs.android-change-scope.outputs.mode == 'full' &&", cond)
        self.assertIn('needs: [linux-verification, linux-build]', '\n'.join(sections['storage-on-managed-arm64']))
        self.assertIn('needs.linux-verification.result == \'success\' && needs.linux-build.result == \'success\'', '\n'.join(sections['storage-on-managed-arm64']))
        self.assertNotIn('android-change-scope', '\n'.join(sections['main-admission']))
        self.assertIn('needs: [main-admission, android-change-scope, linux-verification, linux-build, storage-on-disposable-emulator, storage-on-managed-arm64]', '\n'.join(sections['test-and-build']))
        scope = '\n'.join(sections['android-change-scope'])
        self.assertIn('python3 -I -B tools/test-android-ci-scope.py', scope)
        self.assertIn('python3 -I -B tools/test-android-main-reuse.py', scope)
        self.assertIn('persist-credentials: false', scope)
        self.assertNotIn('secrets.', scope)


if __name__ == '__main__':
    unittest.main(verbosity=2)
