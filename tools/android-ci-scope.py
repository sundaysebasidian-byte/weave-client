#!/usr/bin/env python3
"""Decide whether Android inputs changed, from complete immutable Git trees.

Only the owner repository's main pushes and same-repository non-daily PRs
can use the unrelated-platform path. Manual, external and daily PRs retain
their original full validation. A failed scope proof never admits a skip.
"""
import argparse
from datetime import date
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

REPO = 1335945585
OWNER = 292981763
ORIGIN = 'https://github.com/sundaysebasidian-byte/weave-client'
WORKFLOW = b'.github/workflows/android.yml'
# One-time bootstrap of this routing change on the previously reviewed
# workflow. Future edits to Android CI or these tools take the full route.
BOOTSTRAP_WORKFLOW = '229cfc14b0d9bf53ae4e39b3aa8c73c23f77877e'
BOOTSTRAP_PATHS = {
    WORKFLOW, b'tools/android-ci-scope.py',
    b'tools/test-android-ci-scope.py', b'tools/test-android-main-reuse.py',
}
PLATFORM_PREFIXES = (b'windows/', b'macos/', b'ios/')
PLATFORM_WORKFLOWS = {
    b'.github/workflows/windows-preview.yml',
    b'.github/workflows/macos.yml', b'.github/workflows/ios.yml',
}


CHANGELOG = b'CHANGELOG.md'
CHANGELOG_HEADINGS = ('## Android（Weave Next）\n', '## Windows\n',
                      '## macOS\n', '## iOS\n')
CHANGELOG_PLATFORMS = {'## Windows\n': 'windows',
                       '## macOS\n': 'macos', '## iOS\n': 'ios'}
TABLE_HEADER = '| 版本 | 日期 | 主要变化 |\n'
TABLE_SEPARATOR = '|---|---|---|\n'


def changelog_projection(raw):
    """Keep every byte-equivalent line except canonical platform release rows.
    The original heading/table structure and Android/shared content must survive.
    Unknown or malformed structures are not an unrelated-platform proof.
    """
    if type(raw) is not bytes or b'\x00' in raw or b'\r' in raw:
        return None
    try:
        text = raw.decode('utf-8', errors='strict')
    except UnicodeDecodeError:
        return None
    lines = text.splitlines(keepends=True)
    if (not lines or lines[0] != '# Changelog\n' or
            any(not line.endswith('\n') for line in lines)):
        return None
    headings = [(i, line) for i, line in enumerate(lines)
                if line.startswith('## ')]
    if tuple(line for _, line in headings) != CHANGELOG_HEADINGS:
        return None
    ignored, rows = set(), {}
    for n, (start, title) in enumerate(headings):
        if title not in CHANGELOG_PLATFORMS:
            continue
        platform = CHANGELOG_PLATFORMS[title]
        end = headings[n + 1][0] if n + 1 < len(headings) else len(lines)
        tables = [i for i in range(start + 1, end) if lines[i] == TABLE_HEADER]
        if not tables:
            continue
        if len(tables) != 1:
            return None
        h = tables[0]
        if h + 2 >= end or lines[h + 1] != TABLE_SEPARATOR:
            return None
        pattern = re.compile(
            r'\| \[v(?P<v>[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.]+)?)\]'
            r'\(https://github\.com/sundaysebasidian-byte/weave-client/releases/tag/'
            + platform + r'-v(?P=v)\) \| (?P<date>[0-9]{4}-[0-9]{2}-[0-9]{2}) \| '
            r'[^|\r\n\x00]+ \|\n')
        platform_rows, versions = [], set()
        i = h + 2
        while i < end and lines[i].startswith('|'):
            m = pattern.fullmatch(lines[i])
            if not m or m['v'] in versions:
                return None
            try:
                date.fromisoformat(m['date'])
            except ValueError:
                return None
            versions.add(m['v'])
            ignored.add(i)
            platform_rows.append(lines[i])
            i += 1
        if not platform_rows:
            return None
        rows[platform] = tuple(platform_rows)
    return tuple(line for i, line in enumerate(lines) if i not in ignored), rows


def platform_changelog_delta(before, after):
    old, new = changelog_projection(before), changelog_projection(after)
    if (old is None or new is None or old[0] != new[0] or
            old[1].keys() != new[1].keys()):
        return ()
    return tuple(sorted(k for k in old[1] if old[1][k] != new[1][k]))


def changelog_delta_from_git(old, new):
    try:
        values = []
        for commit in (old, new):
            # A mode change, symbolic link, removal or missing path is not a
            # release-row edit. Read exactly the regular tracked root file.
            entry = git('ls-tree', commit, '--', CHANGELOG.decode())
            if not re.fullmatch(rb'100644 blob [0-9a-f]{40}\tCHANGELOG\.md\n', entry):
                return ()
            values.append(git('show', commit + ':' + CHANGELOG.decode()))
        return platform_changelog_delta(*values)
    except subprocess.CalledProcessError:
        return ()


def platform_path(p):
    return p.startswith(PLATFORM_PREFIXES) or p in PLATFORM_WORKFLOWS


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique(items):
    result = {}
    for key, value in items:
        require(key not in result, 'duplicate event JSON key')
        result[key] = value
    return result


def git(*args):
    return subprocess.check_output(['git', *args], stderr=subprocess.PIPE)


def sha(value):
    return type(value) is str and re.fullmatch(r'[0-9a-f]{40}', value) is not None


def own_repo(repo):
    return (type(repo) is dict and repo.get('id') == REPO and
            type(repo.get('owner')) is dict and repo['owner'].get('id') == OWNER)


def select_pair(env, event, current, parents, verify_advance=None):
    """Return exact before/after, or None for events requiring full checks."""
    kind = env.get('GITHUB_EVENT_NAME')
    if (env.get('GITHUB_REPOSITORY_ID') != str(REPO) or
            env.get('GITHUB_REPOSITORY_OWNER_ID') != str(OWNER) or
            kind not in ('push', 'pull_request')):
        return None
    require(env.get('GITHUB_ACTIONS') == 'true' and own_repo(event.get('repository')) and
            sha(current) and current == env.get('GITHUB_SHA'), 'exact checkout/event owner')
    if kind == 'push':
        if env.get('GITHUB_REF') != 'refs/heads/main':
            return None
        require(event.get('ref') == 'refs/heads/main' and event.get('after') == current and
                event.get('deleted') is False and event.get('forced') is False,
                'exact non-forced main push event')
        old = event.get('before')
        require(sha(old) and old != '0' * 40, 'actual main before commit')
        return old, current

    pr = event.get('pull_request')
    require(type(pr) is dict, 'actual PR event')
    base, head = pr.get('base', {}), pr.get('head', {})
    if (base.get('ref') != 'main' or not own_repo(base.get('repo')) or
            not own_repo(head.get('repo')) or
            str(head.get('ref', '')).startswith('ux/android-daily-')):
        return None
    require(type(event.get('number')) is int and event['number'] > 0 and
            env.get('GITHUB_REF') == 'refs/pull/%s/merge' % event['number'] and
            sha(base.get('sha')) and sha(head.get('sha')) and
            len(parents) == 2 and all(sha(p) for p in parents) and
            parents[1] == head['sha'] and parents[0] != parents[1],
            'exact two-parent PR checkout and event head')
    if parents[0] == base['sha']:
        return base['sha'], current
    # A queued PR event may retain the previous main SHA while GitHub
    # regenerates its merge ref with a newer first parent. Only recover the
    # skip if the old event base is on the exact new first-parent history.
    # Ambiguous or unavailable history takes the full Android route, never a skip.
    checker = verify_advance or first_parent_advance
    return (parents[0], current) if checker(base['sha'], parents[0]) else None


def mode_for(paths, old_workflow=None, changelog_platforms=()):
    require(type(paths) is set and all(type(p) is bytes and p and b'\x00' not in p
                                       for p in paths), 'exact Git paths')
    if paths == BOOTSTRAP_PATHS and old_workflow == BOOTSTRAP_WORKFLOW:
        return 'routing-bootstrap'
    if paths and all(platform_path(p) or
                     (p == CHANGELOG and bool(changelog_platforms) and
                      type(changelog_platforms) is tuple and
                      all(k in CHANGELOG_PLATFORMS.values() for k in changelog_platforms))
                     for p in paths):
        return 'unrelated-platform'
    return 'full'


def ensure_commit(value):
    require(sha(value), 'exact commit SHA')
    try:
        got = git('rev-parse', '--verify', value + '^{commit}').decode().strip()
    except subprocess.CalledProcessError:
        require(git('remote', 'get-url', 'origin').decode().strip() in
                (ORIGIN, ORIGIN + '.git'), 'exact public origin for missing event base')
        # No persisted credentials in checkout; this is the same public repository.
        git('fetch', '--no-tags', '--depth=1', 'origin', value)
        got = git('rev-parse', '--verify', value + '^{commit}').decode().strip()
    require(got == value, 'exact event commit object')


def first_parent_advance(old, new):
    """Bounded, first-parent-only proof for an immutable same-repo merge ref."""
    if not sha(old) or not sha(new):
        return False
    def contains():
        rows = git('rev-list', '--first-parent', '--max-count=9', new).decode().splitlines()
        return bool(rows) and rows[0] == new and old in rows[1:]
    try:
        if contains():
            return True
        # Checkout keeps only depth 2; fetch at most nine commits of the
        # already observed exact base, with no credentials or new ref target.
        if git('remote', 'get-url', 'origin').decode().strip() not in (ORIGIN, ORIGIN + '.git'):
            return False
        git('fetch', '--no-tags', '--depth=9', 'origin', new)
        return contains()
    except (subprocess.CalledProcessError, OSError, UnicodeError):
        return False


def diff_paths(old, new):
    ensure_commit(old)
    ensure_commit(new)
    # Disable rename pairing: a move across platform roots must include both
    # old and new paths. Git tree-to-tree diff has no API changed-file cap.
    raw = git('diff', '--name-only', '-z', '--no-renames', '--no-ext-diff', old, new, '--')
    require(not raw or raw.endswith(b'\x00'), 'complete NUL-delimited tree diff')
    rows = raw[:-1].split(b'\x00') if raw else []
    require(len(rows) == len(set(rows)) and all(rows), 'unique Git changed paths')
    return set(rows), raw


def evaluate(env, event):
    current = git('rev-parse', 'HEAD').decode().strip()
    parents = git('show', '-s', '--format=%P', 'HEAD').decode().split()
    pair = select_pair(env, event, current, parents)
    result = {'schema': 'weave-android-ci-scope-v1', 'head': current,
              'mode': 'full', 'changes': None, 'tested_android': False}
    if pair is not None:
        old, new = pair
        if env.get('GITHUB_EVENT_NAME') == 'pull_request':
            event_base = event['pull_request']['base']['sha']
            if old != event_base:
                result.update(event_base=event_base, base_advanced=True)
        paths, raw = diff_paths(old, new)
        old_workflow = None
        if paths == BOOTSTRAP_PATHS:
            old_workflow = git('rev-parse', '--verify',
                               old + ':' + WORKFLOW.decode()).decode().strip()
        changelog_platforms = ()
        if CHANGELOG in paths and all(platform_path(p) for p in paths - {CHANGELOG}):
            changelog_platforms = changelog_delta_from_git(old, new)
        result.update(base=old, mode=mode_for(paths, old_workflow, changelog_platforms),
                      changes=len(paths), path_list_sha256=hashlib.sha256(raw).hexdigest(),
                      paths=[p.decode('utf-8', errors='backslashreplace') for p in sorted(paths)])
        if changelog_platforms:
            result['changelog_platforms'] = list(changelog_platforms)
    return result


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--receipt', type=Path, required=True)
    a = p.parse_args()
    event = json.loads(Path(os.environ['GITHUB_EVENT_PATH']).read_bytes(),
                       object_pairs_hook=unique)
    result = evaluate(os.environ, event)
    with a.receipt.open('x', encoding='utf-8') as f:
        f.write(json.dumps(result, sort_keys=True) + '\n')
    with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as f:
        f.write('mode=' + result['mode'] + '\n')
    print(json.dumps(result, sort_keys=True))


if __name__ == '__main__':
    main()
