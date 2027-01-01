"""tools/pages/build_pages.py 的回归测试：用一个最小的更新记录页和假发布数据生成两页，核对关键行为。"""
import contextlib
import importlib.util
import io
import json
import re
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location('build_pages', Path(__file__).with_name('pages') / 'build_pages.py')
pages = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pages)

CHANGELOG = '''<!doctype html><html><head><style>:root{--ink:#000}</style></head><body>
<svg hidden><defs><symbol id="i-right" viewBox="0 0 24 24"><path d="m9 5 7 7-7 7"/></symbol></defs></svg>
<header class="chrome"><a class="brand" href="index.html" aria-label="Weave Next">Weave</a><nav class="navlinks" aria-label="Weave"><a href="old.html">旧页面</a></nav>
<div class="actions"><button class="search-open" id="find">搜索</button><a class="pill primary" href="https://github.com/x/releases/latest">下载</a></div></header>
<section class="hero" aria-labelledby="overview"><h1 id="overview">更新记录</h1></section>
<article id="rc2" class="entry" data-tab="android"><div class="card"><h3>候选版</h3></div></article>
<article id="v1-0-0" class="entry" data-tab="android"><div class="card"><h3>正式版</h3></div></article>
<article id="win-v1-0-0" class="entry" data-tab="windows"><div class="card"><h3>Windows 正式版</h3></div></article>
<article id="mac-v0-1-0" class="entry" data-tab="macos"><div class="card"><h3>macOS 正式版</h3></div></article>
</body></html>'''


def release(tag, when, assets, prerelease=False, draft=False):
    base = 'https://github.com/sundaysebasidian-byte/weave-client/releases/download'
    return {'tag_name': tag, 'published_at': when, 'prerelease': prerelease, 'draft': draft,
            'html_url': f'https://github.com/sundaysebasidian-byte/weave-client/releases/tag/{tag}',
            'assets': [{'name': n, 'size': 21_900_000, 'browser_download_url': f'{base}/{tag}/{n}'} for n in assets]}


RELEASES = [
    release('weave-next-v1.1.0', '2026-12-20T00:00:00Z', ['Weave-Next-1.1.0-build9-arm64-v8a.apk'], draft=True),
    release('weave-next-v1.1.0-rc2', '2026-12-18T00:00:00Z', ['Weave-Next-1.1.0-rc2-build8-arm64-v8a.apk'], prerelease=True),
    release('weave-next-v1.0.0', '2026-12-10T16:30:00Z', ['Weave-Next-1.0.0-build7-arm64-v8a.apk', 'Weave-Next-1.0.0-Notices.zip']),
    release('weave-next-v0.9.0', '2026-11-01T00:00:00Z', ['Weave-Next-0.9.0-build6-arm64-v8a.apk']),
    release('windows-v1.0.0', '2026-12-01T00:00:00Z', ['Weave-Windows-1.0.0-x64-Setup.exe']),
    release('macos-v0.1.0', '2026-12-02T00:00:00Z', ['Weave-macOS-0.1.0-arm64.zip', 'Weave-macOS-0.1.0-arm64.zip.sha256']),
]


class SitePagesTest(unittest.TestCase):
    def build(self, releases_text=None):
        tmp = Path(tempfile.mkdtemp())
        (tmp / 'quality-log.html').write_text(CHANGELOG, encoding='utf-8')
        data = tmp / 'releases.json'
        data.write_text(releases_text or json.dumps(RELEASES), encoding='utf-8')
        with contextlib.redirect_stdout(io.StringIO()):
            missing = pages.main(tmp, data)
        read = lambda name: (tmp / name).read_text(encoding='utf-8')
        return tmp, missing, read

    def test_changelog_ids_match_entry_ids(self):
        cases = {'weave-next-v0.5.2': 'v0-5-2', 'weave-next-v0.4.0-rc15': 'rc15', 'v0.4.0-alpha1': 'alpha1',
                 'v0.4.0-experience-preview5': 'preview5', 'windows-v0.5.1': 'win-v0-5-1', 'windows-v0.5.0-rc2.1': 'win-rc2-1'}
        for tag, expected in cases.items():
            self.assertEqual(expected, pages.changelog_id(tag), tag)

    def test_download_page_offers_latest_stable_per_platform(self):
        _, _, read = self.build()
        index = read('index.html')
        self.assertIn('Weave-Next-1.0.0-build7-arm64-v8a.apk" download', index)
        self.assertIn('Weave-Windows-1.0.0-x64-Setup.exe" download', index)
        self.assertIn('Weave-macOS-0.1.0-arm64.zip" download', index)
        self.assertNotIn('.sha256', index)
        self.assertNotIn('rc2', index)                      # 候选版不上下载页
        self.assertNotIn('1.1.0-build9', index)             # 草稿不公开
        self.assertIn('2026-12-11', index)                  # 日期按北京时间

    def test_releases_page_links_versions_to_changelog(self):
        _, missing, read = self.build()
        rel = read('releases.html')
        self.assertIn('href="quality-log.html#v1-0-0"', rel)
        self.assertIn('href="quality-log.html#rc2"', rel)
        self.assertIn('href="quality-log.html#win-v1-0-0"', rel)
        self.assertIn('href="quality-log.html#mac-v0-1-0"', rel)
        self.assertIn('<span class="ver"><span>v0.9.0</span></span>', rel)   # 没有条目就不加链接
        self.assertEqual(['weave-next-v0.9.0'], missing)
        self.assertNotIn('Notices.zip', rel)                # 只列安装包
        self.assertLess(rel.index('v1.1.0-rc2'), rel.index('v1.0.0'))  # 新版本在前

    def test_retired_harmonyos_tab_is_not_regenerated(self):
        _, _, read = self.build()
        rel = read('releases.html')
        self.assertNotIn('id="tab-harmonyos"', rel)
        self.assertNotIn('id="panel-harmonyos"', rel)
        for platform in ('android', 'windows', 'macos', 'ios', 'linux'):
            self.assertIn(f'id="tab-{platform}"', rel)
        site, _, read = self.build()
        old = read('quality-log.html').replace('</body>',
            '<button id="tab-harmonyos" role="tab">鸿蒙</button>'
            '<section role="tabpanel" aria-labelledby="tab-harmonyos" id="panel-harmonyos">暂无发布</section>'
            '<article id="historical" class="entry">Weave Share 鸿蒙</article></body>')
        (site / 'quality-log.html').write_text(old, encoding='utf-8')
        with contextlib.redirect_stdout(io.StringIO()):
            pages.main(site, site / 'releases.json')
        self.assertNotIn('id="tab-harmonyos"', read('quality-log.html'))
        self.assertNotIn('id="panel-harmonyos"', read('quality-log.html'))
        self.assertIn('<article id="historical" class="entry">Weave Share 鸿蒙</article>', read('quality-log.html'))

    def test_navigation_is_shared_and_rebuild_is_stable(self):
        site, _, read = self.build()
        for name in ('features.html', 'index.html', 'releases.html', 'quality-log.html'):
            doc = read(name)
            self.assertIn('<a class="brand" href="features.html"', doc)   # 标志指向功能页
            self.assertIn('href="index.html"', doc)
            self.assertIn('href="releases.html"', doc)
            self.assertNotIn('old.html', doc)
            self.assertIn(f'<a href="{name}" aria-current="page">', doc)
        first = {n: read(n) for n in ('features.html', 'index.html', 'releases.html', 'quality-log.html')}
        with contextlib.redirect_stdout(io.StringIO()):
            pages.main(site, site / 'releases.json')
        self.assertEqual(first, {n: read(n) for n in first})

    def test_guide_is_linked_bilingual_and_preserves_old_anchors(self):
        _, _, read = self.build()
        for page in ('features.html', 'index.html', 'releases.html', 'quality-log.html'):
            self.assertIn('href="guide/"', read(page))
        for page, lang in [('guide/index.html', 'zh-CN'), ('guide/en.html', 'en')]:
            doc = read(page)
            self.assertIn(f'<html lang="{lang}"', doc)
            self.assertIn('href="../guide/" aria-current="page"', doc)
            for link in ('index.html#get-android', 'features.html', 'quality-log.html', 'demo/'):
                self.assertIn(f'href="../{link}"', doc)
            for section in ('main', 'install', 'import', 'connect', 'modes', 'tools', 'share', 'checks', 'trouble', 'backup'):
                self.assertEqual(doc.count(f'id="{section}"'), 1)
            for step in ('import', 'connect', 'checks'):
                self.assertEqual(doc.count(f'data-step="{step}"'), 1)
            for mode in ('rule', 'global', 'direct'):
                self.assertEqual(doc.count(f'data-route="{mode}"'), 1)
            self.assertIn('第一次连接', doc)
            self.assertIn('Your first connection', doc)
            self.assertNotIn('{{', doc)

    def test_guide_uses_solid_routes_and_one_connected_stroke(self):
        _, _, read = self.build()
        for name in ('guide/index.html', 'guide/en.html'):
            doc = read(name)
            lanes = doc.split('<div class="lanes">', 1)[1].split('</svg>', 1)[0]
            self.assertEqual(lanes.count('<path '), 4)
            # A normalized dash plus non-scaling stroke breaks wide routes in Chromium.
            self.assertNotIn('pathLength', lanes)
            self.assertNotRegex(doc, r'\.lanes path[^{]*\{[^}]*stroke-dasharray')
            self.assertEqual(doc.count('href="#g-strand"'), 2)
            self.assertEqual(doc.count('class="advance"'), 2)
            self.assertIn('class="meter"', doc)

    def test_navigation_hints_are_scoped_and_not_duplicated(self):
        site, _, read = self.build()
        with contextlib.redirect_stdout(io.StringIO()):
            pages.main(site, site / 'releases.json')
        for name in ('index.html', 'features.html', 'releases.html', 'quality-log.html',
                     'guide/index.html', 'guide/en.html'):
            doc = read(name)
            self.assertEqual(doc.count('<!-- weave-navigation -->'), 1)
            self.assertIn('.navlinks a:not([aria-current])', doc)
            self.assertIn('link.origin !== location.origin', doc)
            self.assertIn('network?.saveData', doc)

    def test_guide_and_features_share_motion_and_match_tabs_to_chapters(self):
        _, _, read = self.build()
        for page in ('features.html', 'guide/index.html', 'guide/en.html'):
            doc = read(page)
            self.assertEqual(doc.count('id="fx-loom"'), 1)
            self.assertEqual(doc.count('function buildLoom()'), 1)
            self.assertIn('@keyframes fx-in', doc)
            # pages.css uses .pre for release badges. Reusing it here changes font metrics during a jump.
            self.assertNotIn("classList.add('pre')", doc)
            self.assertEqual('function dnsStep()' in doc, page == 'features.html')
            nav = doc.split('<nav class="fx-nav"', 1)[1].split('</nav>', 1)[0]
            links = re.findall(r'href="#([^"]+)"', nav)
            sections = re.findall(r'<section class="fx-sec" id="([^"]+)"', doc)
            self.assertTrue(links)
            self.assertEqual(links, sections)

    def test_features_page_expands_bilingual_text_and_icons(self):
        _, _, read = self.build()
        doc = read('features.html')
        self.assertNotIn('{{', doc)
        self.assertIn('<span class="zh">连接</span><span class="en" lang="en">Connect</span>', doc)
        self.assertIn('<use href="#i-route"/>', doc)
        self.assertIn('<symbol id="i-route"', doc)
        nav = doc[doc.index('<nav class="navlinks"'):]
        self.assertLess(nav.index('href="features.html"'), nav.index('href="index.html"'))  # 功能在下载前面

    def test_reads_multi_page_api_output(self):
        text = json.dumps(RELEASES[:2]) + '\n' + json.dumps(RELEASES[2:])
        self.assertEqual(RELEASES, pages.parse_releases(text))
        _, _, read = self.build(text)
        self.assertIn('Weave-Windows-1.0.0-x64-Setup.exe', read('releases.html'))


if __name__ == '__main__':
    unittest.main()
