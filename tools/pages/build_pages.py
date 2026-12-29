"""生成 Weave 网站的「使用指南」(guide/) 、「功能」(features.html)、「下载」(index.html) 和「所有版本」(releases.html)，并同步「更新记录」(quality-log.html) 的顶部导航。

发版时用 update-site.sh，它会先从 GitHub 拉发布数据再调用本文件：
  tools/pages/update-site.sh <gh-pages 检出目录>
也可以手动传入发布数据：
  gh api 'repos/sundaysebasidian-byte/weave-client/releases?per_page=100' --paginate > releases.json
  python3 -I tools/pages/build_pages.py <gh-pages 检出目录> releases.json

结构：
  update-site.sh  发版入口：拉发布数据，重新生成页面
  build_pages.py  读取发布数据，拼出各页的 HTML（本文件）
  pages.css       各页共用的样式，追加在更新记录页的样式之后
  pages.js        各页共用的交互：主题、语言、平台标签、下载反馈
  features.html   功能页正文；{{中文|English}} 展开成双语，{{icon:名字}} 展开成图标
  showcase.css / showcase.js   功能页和使用指南共用的排版、织线、分类导航和滚动进场
  features.css / features.js   功能页的专属插图和动效

各页沿用 quality-log.html 的样式变量、页头、主题和语言设置，所以改更新记录页的外观会自动带过来。
每个平台各自取最新正式版，不依赖 GitHub 全仓库唯一的 Latest 标记。重复运行结果相同。
"""
import html
import json
import re
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = 'https://github.com/sundaysebasidian-byte/weave-client'
TZ = timezone(timedelta(hours=8))

# 顶部导航：(文件, 中文, 英文)
NAV = [('features.html', '功能', 'Features'),
       ('index.html', '下载', 'Download'),
       ('guide/', '使用指南', 'Guide'),
       ('releases.html', '所有版本', 'Releases'),
       ('quality-log.html', '更新记录', 'Changelog')]

# 有发布的平台：key -> 显示名、最低系统要求（没有就留空）
PLATFORMS = {
    'android': {'name': 'Android', 'min_os': 'Android 8.0+'},
    'windows': {'name': 'Windows', 'min_os': 'Windows 10 22H2+'},
}
# 还没有发布的平台：标签里显示为灰色
UPCOMING = [('macos', 'macOS', 'macOS'), ('harmonyos', '鸿蒙', 'HarmonyOS'), ('ios', 'iOS', 'iOS'), ('linux', 'Linux', 'Linux')]

# 额外的图标，加进更新记录页的 <defs>（线条图标沿用全站的描边样式）
SYMBOLS = {
    'i-dl': '<path d="M12 4v11M7 10l5 5 5-5M5 20h14"/>',
    'i-ok': '<path d="m5 12.5 4.5 4.5L19 7.5"/>',
    'i-windows': '<path fill="currentColor" stroke="none" d="M3 5.6 10.4 4.6v7H3zM11.6 4.4 21 3v8.6h-9.4zM3 12.6h7.4v7L3 18.6zM11.6 12.6H21V21l-9.4-1.3z"/>',
    'i-android': '<path fill="currentColor" stroke="none" fill-rule="evenodd" d="M2.8 18.5a9.2 9.2 0 0 1 18.4 0z'
                 'M7.2 14.6a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0-2.2 0zM14.6 14.6a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0-2.2 0z"/>'
                 '<path d="m6.6 9.6-1.9-3M17.4 9.6l1.9-3"/>',
}


# ---------- 小工具 ----------
esc = html.escape


def bi(zh, en):
    """中英双语文本，由全站的 .zh/.en 规则按当前语言显示其一。"""
    return f'<span class="zh">{zh}</span><span class="en" lang="en">{en}</span>'


def icon(name, cls='ic'):
    return f'<svg class="{cls}" aria-hidden="true" viewBox="0 0 24 24"><use href="#{name}"/></svg>'


def platform_of(tag):
    return 'windows' if tag.startswith('windows-') else 'android'


def version_label(tag):
    return 'v' + re.sub(r'^(weave-next-|windows-)?v', '', tag)


def changelog_id(tag):
    """更新记录页里该版本条目的 id，例如 v0-5-2、rc15、win-v0-5-1、win-rc2-1。"""
    v = re.sub(r'^(weave-next-|windows-)?v', '', tag)
    prefix = 'win-' if tag.startswith('windows-') else ''
    m = re.search(r'-(rc[\d.]+|alpha\d+|experience-preview\d+)$', v)
    if m:
        return prefix + m.group(1).replace('experience-', '').replace('.', '-')
    return prefix + 'v' + v.replace('.', '-')


def row_id(tag):
    """所有版本页里该行的 id：平台-版本，例如 android-v0-4-24、windows-rc2-1。"""
    return f'{platform_of(tag)}-{changelog_id(tag).removeprefix("win-")}'


def published(r):
    return datetime.fromisoformat(r['published_at'].replace('Z', '+00:00')).astimezone(TZ).strftime('%Y-%m-%d')


def size(b):
    return f'{b / 1e6:.1f} MB' if b >= 1e6 else f'{max(1, round(b / 1e3))} KB'


def installers(r):
    assets = [a for a in r['assets'] if a['name'].lower().endswith(('.apk', 'setup.exe'))]
    if platform_of(r['tag_name']) == 'android':
        def rank(a):
            name = a['name'].lower()
            return (0 if name.endswith('-arm64-v8a.apk') else
                    1 if name.endswith('-x86_64.apk') else 2, name)
        return sorted(assets, key=rank)
    return assets


def arch(name):
    n = name.lower()
    for key, label in (('arm64-v8a', 'ARM64'), ('armeabi-v7a', 'ARMv7'), ('x86_64', 'x86_64'), ('x64', 'x64'), ('x86', 'x86'), ('arm64', 'ARM64')):
        if key in n:
            return label
    return ''


def file_label(plat, name):
    """所有版本页的下载链接文字，例如 Android ARM64 (.apk)。"""
    ext = name.rsplit('.', 1)[-1].lower()
    return ' '.join(x for x in (PLATFORMS[plat]['name'], arch(name)) if x) + f' (.{ext})'


def badge(r, latest):
    if r is latest:
        return f'<span class="latest">{bi("最新", "Latest")}</span>'
    if r['prerelease']:
        return f'<span class="pre">{bi("候选版", "Candidate") if "-rc" in r["tag_name"] else bi("预览版", "Preview")}</span>'
    return ''


# ---------- 读取输入 ----------
def parse_releases(text):
    """gh api --paginate 超过一页时会输出首尾相接的多个 JSON 数组，这里逐个读出来合并。"""
    decoder, out = json.JSONDecoder(), []
    pos = 0
    while True:
        while pos < len(text) and text[pos].isspace():
            pos += 1
        if pos == len(text):
            return out
        page, pos = decoder.raw_decode(text, pos)
        out += page


def load(site_dir, releases_json):
    changelog = (site_dir / 'quality-log.html').read_text(encoding='utf-8')
    releases = [r for r in parse_releases(Path(releases_json).read_text(encoding='utf-8')) if not r['draft']]
    by_plat = {k: sorted((r for r in releases if platform_of(r['tag_name']) == k), key=lambda r: r['published_at'], reverse=True)
               for k in PLATFORMS}
    latest = {k: next((r for r in rs if not r['prerelease']), None) for k, rs in by_plat.items()}
    entry_ids = set(re.findall(r'<article id="([^"]+)" class="entry"', changelog))
    return changelog, by_plat, latest, entry_ids


# ---------- 共用外壳：沿用更新记录页的样式和页头 ----------
def nav_html(current):
    here = ' aria-current="page"'
    links = ''.join(f'<a href="{href}"{here if href == current else ""}>{bi(zh, en)}</a>' for href, zh, en in NAV)
    return f'<nav class="navlinks" aria-label="Weave">{links}</nav>'


def with_nav(doc, current):
    """换掉页头导航，让左上角标志指向功能页、页头的「下载」按钮指向下载页。"""
    doc, n = re.subn(r'<nav class="navlinks" aria-label="Weave">.*?</nav>', nav_html(current), doc, count=1, flags=re.S)
    assert n == 1, '更新记录页里找不到顶部导航'
    doc, n = re.subn(r'<a class="brand" href="[^"]*"', '<a class="brand" href="features.html"', doc, count=1)
    assert n == 1, '更新记录页里找不到左上角标志'
    doc, n = re.subn(r'<a class="pill primary" href="[^"]*">', '<a class="pill primary" href="index.html">', doc, count=1)
    assert n == 1, '更新记录页里找不到页头的下载按钮'
    return doc


def shell(changelog):
    css = changelog[changelog.index('<style>') + 7:changelog.index('</style>')]
    body = changelog[changelog.index('<body>') + 6:]
    head = body[:body.index('<section class="hero"')]
    head = re.sub(r'<button class="search-open".*?</button>', '', head, flags=re.S)  # 两页没有搜索
    extra = ''.join(f'<symbol id="{k}" viewBox="0 0 24 24">{v}</symbol>' for k, v in SYMBOLS.items() if f'id="{k}"' not in head)
    head = head.replace('</defs></svg>', extra + '</defs></svg>', 1)
    return css, head


def page(css, head, *, file, kind, title, desc, main='', body=None, extra_css='', extra_js=''):
    """body 不为空时替换默认的标题和正文区（功能页用）；extra_css / extra_js 追加在共用样式和脚本之后。"""
    zh, en = title
    if body is None:
        body = (f'<section class="hero" aria-labelledby="overview"><div class="headline"><h1 id="overview" tabindex="-1">{bi(zh, en)}</h1></div></section>\n'
                f'<div class="layout"><main id="content">\n{main}\n</main></div>')
    if kind in ('features', 'guide'):
        extra_css = (HERE / 'showcase.css').read_text(encoding='utf-8') + extra_css
        extra_js = (HERE / 'showcase.js').read_text(encoding='utf-8') + extra_js
    script = f'<script>{(HERE / "pages.js").read_text(encoding="utf-8")}</script>' + (f'<script>{extra_js}</script>' if extra_js else '')
    return f'''<!doctype html>
<html lang="zh-CN" class="dl page-{kind}" data-title-zh="{zh}" data-title-en="{en}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>{zh} | Weave Next</title>
<link rel="icon" type="image/png" sizes="32x32" href="./weave-favicon-v1.png">
<meta name="theme-color" content="#f4f6f8" media="(prefers-color-scheme: light)"><meta name="theme-color" content="#0b0e13" media="(prefers-color-scheme: dark)">
<meta name="description" content="{esc(desc)}">
<style>{css}
{(HERE / 'pages.css').read_text(encoding='utf-8')}{extra_css}</style></head>
<body>{with_nav(head, file)}{body}
<p id="live" class="sr-only" aria-live="polite"></p>
{script}</body></html>
'''


# ---------- 功能页：正文写在 features.html，这里只展开双语和图标 ----------
def bilingual_body(template):
    src = (HERE / template).read_text(encoding='utf-8')
    src = re.sub(r'^<!--.*?-->\n', '', src, flags=re.S)
    src = re.sub(r'\{\{icon:([\w-]+)\}\}', lambda m: icon(m.group(1)), src)
    src = re.sub(r'\{\{([^{}|]+)\|([^{}|]+)\}\}', lambda m: bi(m.group(1), m.group(2)), src)
    assert '{{' not in src, f'{template} 里有没展开的双语文本'
    return src.strip()


# ---------- 下载页：每个平台的最新正式版，按钮直接下载 ----------
def download_card(plat, r, i):
    assets = installers(r)
    secondary = ''
    if plat == 'android':
        primary = [a for a in assets if a['name'].lower().endswith('-arm64-v8a.apk')]
        x86 = [a for a in assets if a['name'].lower().endswith('-x86_64.apk')]
        if len(primary) != 1 or len(x86) > 1:
            raise ValueError('Android download must have a unique ARM64 primary and at most one x86_64 APK')
        a = primary[0]
        if x86:
            other = x86[0]
            secondary = (f'<a class="pill get-btn secondary-abi" href="{esc(other["browser_download_url"])}" download>'
                         f'{icon("i-dl", "ic ic-dl")}{icon("i-ok", "ic ic-ok")}'
                         f'<span class="when-idle">x86_64 ({size(other["size"])})</span>'
                         f'<span class="when-done">{bi("已开始下载", "Download started")}</span></a>')
    else:
        a = assets[0]
    specs = ''.join(f'<li>{x}</li>' for x in (arch(a['name']), PLATFORMS[plat]['min_os'], size(a['size'])) if x)
    text = bi('下载安装包', 'Download installer') if a['name'].lower().endswith('.exe') else bi('下载 APK', 'Download APK')
    return (f'<article class="get" id="get-{plat}" style="--i:{i}">'
            f'<h2><span class="os">{icon("i-" + plat)}</span>{PLATFORMS[plat]["name"]}</h2>'
            f'<p class="get-ver"><b>{version_label(r["tag_name"])}</b><time datetime="{published(r)}">{published(r)}</time></p>'
            f'<ul class="specs" role="list">{specs}</ul>'
            f'<a class="pill primary get-btn" href="{esc(a["browser_download_url"])}" download>'
            f'{icon("i-dl", "ic ic-dl")}{icon("i-ok", "ic ic-ok")}'
            f'<span class="when-idle">{text}</span><span class="when-done">{bi("已开始下载", "Download started")}</span></a>{secondary}</article>')


def download_main(latest):
    cards = [download_card(k, r, i) for i, (k, r) in enumerate((k, r) for k, r in latest.items() if r)]
    return f'<div class="gets">{"".join(cards)}</div>'


# ---------- 所有版本页：版本号（链到更新记录）+ 安装包链接 + 日期 ----------
def release_row(plat, r, latest, entry_ids, i):
    tag = r['tag_name']
    cid = changelog_id(tag)
    ver = version_label(tag)
    if cid in entry_ids:
        ver_html = (f'<a class="ver" href="quality-log.html#{cid}" title="{ver}">'
                    f'<span>{ver}</span>{icon("i-right", "ic go")}<span class="sr-only">{bi(" 更新记录", " changelog")}</span></a>')
    else:
        ver_html = f'<span class="ver"><span>{ver}</span></span>'
    links = ''.join(f'<li><a class="file" href="{esc(a["browser_download_url"])}" download>'
                    f'{icon("i-dl", "ic ic-dl")}{icon("i-ok", "ic ic-ok")}<span>{file_label(plat, a["name"])}</span></a></li>'
                    for a in installers(r))
    return (f'<div class="rel" id="{row_id(tag)}" style="--i:{min(i, 14)}"><div class="rel-ver">{ver_html}{badge(r, latest)}</div>'
            f'<ul role="list">{links}</ul><time datetime="{published(r)}">{published(r)}</time></div>')


def releases_main(by_plat, latest, entry_ids):
    tabs, panels = '', ''
    for i, (k, p) in enumerate(PLATFORMS.items()):
        first = i == 0
        tabs += (f'<button id="tab-{k}" role="tab" aria-controls="panel-{k}" aria-selected="{str(first).lower()}" tabindex="{0 if first else -1}">'
                 f'{p["name"]}<span class="tab-count ui-x" aria-hidden="true">{len(by_plat[k])}</span></button>')
        rows = ''.join(release_row(k, r, latest[k], entry_ids, j) for j, r in enumerate(by_plat[k]))
        panels += (f'<section role="tabpanel" aria-labelledby="tab-{k}" id="panel-{k}" tabindex="0"{"" if first else " hidden"}>'
                   f'<h2 class="noscript-platform">{p["name"]}</h2><div class="rel-list">{rows}</div></section>\n')
    for k, zh, en in UPCOMING:
        name = bi(zh, en) if zh != en else zh
        tabs += f'<button id="tab-{k}" role="tab" aria-controls="panel-{k}" aria-selected="false" tabindex="-1" data-empty>{name}</button>'
        panels += (f'<section role="tabpanel" aria-labelledby="tab-{k}" id="panel-{k}" tabindex="0" hidden><h2 class="noscript-platform">{zh}</h2>'
                   f'<p class="release-empty">{bi(f"{zh} 暂无公开发布的版本。", f"No public releases for {en} yet.")}</p></section>\n')
    return (f'<div class="tabbar" role="tablist" aria-label="平台">{tabs}<span class="tab-ink ui-x" aria-hidden="true"></span></div>\n'
            f'{panels}')


# ---------- 入口 ----------
def guide_page(css, head, *, english=False):
    doc = page(css, head, file='guide/', kind='guide', title=('Android 使用指南', 'Android Guide'),
               desc='Weave Next for Android · 安装、订阅、连接、分流、排障与迁移',
               body=bilingual_body('guide.html'), extra_css=(HERE / 'guide.css').read_text(encoding='utf-8'),
               extra_js=(HERE / 'guide.js').read_text(encoding='utf-8'))
    # Guide URLs are one level deeper. Keep in-page anchors and SVG references local.
    doc = re.sub(r'href="(?!#|https?://)(?:\./)?', 'href="../', doc)
    if english:
        doc = doc.replace('<html lang="zh-CN"', '<html lang="en"', 1)
        doc = doc.replace('<title>Android 使用指南', '<title>Android Guide', 1)
    return doc


def main(site_dir, releases_json):
    site_dir = Path(site_dir)
    changelog, by_plat, latest, entry_ids = load(site_dir, releases_json)
    for k, r in latest.items():
        assert r is None or installers(r), f'{k} 最新正式版 {r["tag_name"]} 没有安装包'
    css, head = shell(changelog)

    pages = {
        'features.html': page(css, head, file='features.html', kind='features', title=('功能', 'Features'),
                              desc='Weave 的功能：连接、分流、订阅、检测、共享、外观、备份与更新、隐私和 Windows 版。',
                              body=bilingual_body('features.html'), extra_css=(HERE / 'features.css').read_text(encoding='utf-8'),
                              extra_js=(HERE / 'features.js').read_text(encoding='utf-8')),
        'index.html': page(css, head, file='index.html', kind='download', title=('下载', 'Download'),
                           desc='下载 Weave 各平台的最新正式版。', main=download_main(latest)),
        'releases.html': page(css, head, file='releases.html', kind='releases', title=('所有版本', 'Releases'),
                              desc='Weave 各平台的全部已发布版本。', main=releases_main(by_plat, latest, entry_ids)),
        'guide/index.html': guide_page(css, head),
        'guide/en.html': guide_page(css, head, english=True),
        'quality-log.html': with_nav(changelog, 'quality-log.html'),
    }
    (site_dir / 'guide').mkdir(exist_ok=True)
    navigation = (HERE / 'navigation.html').read_text(encoding='utf-8')
    for name, doc in pages.items():
        # quality-log.html is also the input for subsequent builds.
        doc = re.sub(r'<!-- weave-navigation -->.*?<!-- /weave-navigation -->\n?', '', doc, flags=re.S)
        doc = doc.replace('</head>', navigation + '</head>', 1)
        (site_dir / name).write_text(doc, encoding='utf-8')

    missing = [r['tag_name'] for rs in by_plat.values() for r in rs if changelog_id(r['tag_name']) not in entry_ids]
    print('平台版本数', {k: len(v) for k, v in by_plat.items()},
          '| 最新', {k: version_label(r['tag_name']) for k, r in latest.items() if r},
          '| 更新记录里找不到的版本', missing or '无')
    return missing


if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(*sys.argv[1:])
