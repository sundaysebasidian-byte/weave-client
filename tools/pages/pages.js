(() => {
'use strict';
const q = (s, r = document) => r.querySelector(s), all = (s, r = document) => [...r.querySelectorAll(s)];
const root = document.documentElement, tabs = all('[role=tab]'), ink = q('.tab-ink');
const store = {
  get(k) { try { return localStorage.getItem('weave-' + k) } catch { return null } },
  set(k, v) { try { localStorage.setItem('weave-' + k, v) } catch {} },
};
const sys = matchMedia('(prefers-color-scheme:dark)'), reduced = matchMedia('(prefers-reduced-motion: reduce)');
let english = false, active = null, inked = false;
const t = (zh, en) => english ? en : zh;

/* 主题：与更新记录页共用 weave-theme，切换时从按钮处圆形展开 */
function theme() {
  root.dataset.theme = store.get('theme') || (sys.matches ? 'dark' : 'light');
  q('#theme').setAttribute('aria-pressed', String(root.dataset.theme === 'dark'));
}
theme(); sys.addEventListener('change', theme);
function swap(update, origin) {
  if (reduced.matches || !document.startViewTransition) { update(); return }
  if (origin) root.classList.add('vt-theme');
  const vt = document.startViewTransition(update);
  if (origin) vt.ready.then(() => {
    const r = origin.getBoundingClientRect(), x = r.left + r.width / 2, y = r.top + r.height / 2;
    const R = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
    root.animate({ clipPath: [`circle(0px at ${x}px ${y}px)`, `circle(${R}px at ${x}px ${y}px)`] },
      { duration: 520, easing: 'cubic-bezier(.2,.7,.2,1)', pseudoElement: '::view-transition-new(root)' });
  }).catch(() => {});
  vt.finished.finally(() => root.classList.remove('vt-theme'));
}
q('#theme').onclick = e => { store.set('theme', root.dataset.theme === 'dark' ? 'light' : 'dark'); swap(theme, e.currentTarget) };

/* 语言：与更新记录页共用 weave-lang */
function setLang(en) {
  english = en; root.lang = en ? 'en' : 'zh-CN';
  document.title = t(root.dataset.titleZh, root.dataset.titleEn) + ' | Weave Next';
  for (const b of all('[data-label-en]')) { const l = en ? b.dataset.labelEn : b.dataset.labelZh; b.setAttribute('aria-label', l); b.title = l }
  q('.tabbar')?.setAttribute('aria-label', t('平台', 'Platforms'));
  placeInk();
}
q('#language').onclick = () => { store.set('lang', english ? 'zh' : 'en'); const next = !english; swap(() => setLang(next)) };

/* 平台标签（所有版本页） */
function placeInk() {
  const tab = tabs.find(x => x.getAttribute('aria-selected') === 'true');
  if (!tab || !ink) return;
  ink.style.width = tab.offsetWidth + 'px';
  ink.style.transform = `translateX(${tab.offsetLeft - 4}px)`;
  if (!inked) { ink.style.transition = 'none'; ink.offsetWidth; ink.style.transition = '' }
}
function choose(id) {
  active = id;
  for (const tab of tabs) {
    const on = tab.id === 'tab-' + id;
    tab.setAttribute('aria-selected', on); tab.tabIndex = on ? 0 : -1;
    q('#' + tab.getAttribute('aria-controls')).hidden = !on;
  }
  placeInk();
}
tabs.forEach((tab, index) => {
  tab.onclick = () => {
    const from = tabs.findIndex(x => x.getAttribute('aria-selected') === 'true'), id = tab.id.slice(4), changed = id !== active;
    choose(id); history.replaceState(null, '', '#' + id); tab.focus();
    if (changed && !reduced.matches) {
      const p = q('#panel-' + id);
      p.style.setProperty('--dir', index < from ? -1 : 1);
      p.classList.remove('enter'); p.offsetWidth; p.classList.add('enter');
      p.addEventListener('animationend', () => p.classList.remove('enter'), { once: true });
    }
  };
  tab.onkeydown = e => {
    const i = ({ ArrowLeft: (index + tabs.length - 1) % tabs.length, ArrowRight: (index + 1) % tabs.length, Home: 0, End: tabs.length - 1 })[e.key];
    if (i !== undefined) { e.preventDefault(); tabs[i].click() }
  };
});
if (tabs.length) new ResizeObserver(placeInk).observe(q('.tabbar'));
document.fonts?.ready.then(placeInk);

/* 下载反馈：点了之后图标变对勾、按钮文字变「已开始下载」，读屏也会播报 */
document.addEventListener('click', e => {
  const a = e.target.closest('a[download]');
  if (!a || e.button !== 0) return;
  a.classList.add('started'); clearTimeout(a.doneTimer);
  a.doneTimer = setTimeout(() => a.classList.remove('started'), 2800);
  q('#live').textContent = t('已开始下载', 'Download started');
});

/* 下载卡片：跟随指针的柔光 */
if (matchMedia('(hover:hover)').matches) {
  let frame = 0, ev = null;
  document.addEventListener('pointermove', e => {
    ev = e;
    if (!frame) frame = requestAnimationFrame(() => {
      frame = 0;
      const c = ev.target.closest?.('.get'); if (!c) return;
      const r = c.getBoundingClientRect();
      c.style.setProperty('--mx', (ev.clientX - r.left).toFixed(0) + 'px');
      c.style.setProperty('--my', (ev.clientY - r.top).toFixed(0) + 'px');
    });
  }, { passive: true });
}

/* 滚动进度条 */
const bar = q('#progress'); let pending = 0;
function progress() { pending = 0; const m = root.scrollHeight - innerHeight; bar?.style.setProperty('--p', m > 0 ? Math.min(1, scrollY / m).toFixed(4) : 0) }
addEventListener('scroll', () => { if (!pending) pending = requestAnimationFrame(progress) }, { passive: true });

/* 初始状态：链接指定的版本或平台 > 访客的系统（该平台有发布时）> Android */
const ua = navigator.userAgent;
let hash = location.hash.slice(1);
try { hash = decodeURIComponent(hash) } catch { /* An incomplete escape is a literal fragment. */ }
const detected = /Windows/.test(ua) ? 'windows' : /Mac OS X/.test(ua) && !/Mobile/.test(ua) ? 'macos' : /iPhone|iPad/.test(ua) ? 'ios'
  : /HarmonyOS|OpenHarmony/.test(ua) ? 'harmonyos' : /Linux/.test(ua) && !/Android/.test(ua) ? 'linux' : 'android';
const has = id => { const b = q('#tab-' + id); return b && !b.hasAttribute('data-empty') };
setLang(root.lang === 'en' || store.get('lang') === 'en');
const mine = q('#get-' + detected); if (mine) mine.parentNode.prepend(mine);
if (tabs.length) {
  const row = hash && document.getElementById(hash)?.closest('.rel');
  if (row) { choose(row.closest('[role=tabpanel]').id.slice(6)); requestAnimationFrame(() => row.scrollIntoView({ block: 'center' })) }
  else choose(tabs.some(x => x.id === 'tab-' + hash) ? hash : has(detected) ? detected : 'android');
}
progress(); requestAnimationFrame(() => { inked = true });
})();
