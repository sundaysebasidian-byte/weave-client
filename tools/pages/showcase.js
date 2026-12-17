(() => {
'use strict';
/* 功能页与指南共用首屏织线、分类导航、滚动进场和插图高光。主题、语言、进度条由 pages.js 负责。 */
const q = (s, r = document) => r.querySelector(s), all = (s, r = document) => [...r.querySelectorAll(s)];
const root = document.documentElement, NS = 'http://www.w3.org/2000/svg';
const reduced = matchMedia('(prefers-reduced-motion: reduce)');
const still = reduced.matches;
const quick = root.classList.contains('quick-nav');
const hover = matchMedia('(hover:hover)').matches;
/* 双语的 aria-label（不加 title，避免悬停提示） */
function labels() {
  const en = root.lang === 'en';
  for (const el of all('[data-aria-en]')) el.setAttribute('aria-label', en ? el.dataset.ariaEn : el.dataset.ariaZh);
}

/* ---------- 首屏：三根纬线穿过经线，随指针张开 ---------- */
const loom = q('#fx-loom'), hero = q('.fx-hero');
const THREADS = [
  { c: 'wa', k: 'ka', a: .26, lam: 560, v: 34, ph: 0 },
  { c: 'wb', k: 'kb', a: .22, lam: 640, v: -26, ph: 2.1 },
  { c: 'wc', k: 'kc', a: .17, lam: 480, v: 42, ph: 4.2 },
];
let W = 0, H = 0, warps = [], wefts = [], glows = [], knots = [], px = 0, spx = 0, aim = 0, amp = 0, loomVisible = true, raf = 0;
const mk = (tag, attrs, parent) => { const e = document.createElementNS(NS, tag); for (const k in attrs) e.setAttribute(k, attrs[k]); parent.appendChild(e); return e };

function buildLoom() {
  const w = loom.clientWidth, h = loom.clientHeight;
  if (!w || (w === W && h === H)) return;
  W = w; H = h; loom.setAttribute('viewBox', `0 0 ${W} ${H}`); loom.textContent = '';
  const g = mk('g', {}, loom), step = W < 700 ? 22 : 28;
  warps = [];
  for (let x = step / 2, i = 0; x < W; x += step, i++) {
    const l = mk('line', { class: 'warp', x1: x.toFixed(1), x2: x.toFixed(1), y1: (H * .1).toFixed(1), y2: (H * .9).toFixed(1) }, g);
    l.style.setProperty('--i', i); warps.push({ x, el: l });
  }
  glows = THREADS.map((t, i) => { const p = mk('path', { class: 'glow ' + t.c, pathLength: 1 }, loom); p.style.setProperty('--i', i); return p });
  wefts = THREADS.map((t, i) => { const p = mk('path', { class: 'weft ' + t.c, pathLength: 1 }, loom); p.style.setProperty('--i', i); return p });
  knots = [0, 1, 2, 3, 4].map(i => {
    const th = i % 3, el = mk('circle', { class: 'knot ' + THREADS[th].k, r: th === 2 ? 4.6 : 4 }, loom);
    el.style.setProperty('--i', i); return { el, th, off: i / 5 + .07, v: .028 + .01 * (i % 2) };
  });
  draw(performance.now() / 1000);
}
function yAt(t, x, s) {
  const near = Math.exp(-(((x - spx) / (W * .14)) ** 2)) * amp;
  const A = H * t.a * (.82 + .18 * Math.sin(s * .4 + t.ph) + .55 * near);
  return H / 2 + A * Math.sin(2 * Math.PI * (x - s * t.v) / t.lam + t.ph);
}
function draw(s) {
  THREADS.forEach((t, i) => {
    let d = '';
    for (let x = -8; x <= W + 8; x += 10) d += (d ? 'L' : 'M') + x + ' ' + yAt(t, x, s).toFixed(1);
    wefts[i].setAttribute('d', d); glows[i].setAttribute('d', d);
  });
  for (const k of knots) {
    const x = (((k.off + s * k.v) % 1) + 1) % 1 * W;
    k.el.setAttribute('cx', x.toFixed(1)); k.el.setAttribute('cy', yAt(THREADS[k.th], x, s).toFixed(1));
  }
  if (amp > .01 || draw.lit) {
    for (const w of warps) w.el.style.opacity = (.18 + .55 * Math.exp(-(((w.x - spx) / 90) ** 2)) * amp).toFixed(3);
    draw.lit = amp > .01;
  }
}
function tick(now) {
  raf = 0;
  amp += (aim - amp) * .06; spx += (px - spx) * .12;
  draw(now / 1000);
  runLoom();
}
function runLoom() { if (!reduced.matches && !document.hidden && !raf && loomVisible) raf = requestAnimationFrame(tick) }
if (loom) {
  if (!still && !quick) { loom.classList.add('intro'); setTimeout(() => loom.classList.remove('intro'), 3600) }
  buildLoom();
  new ResizeObserver(() => { buildLoom() }).observe(loom);
  new IntersectionObserver(([e]) => { loomVisible = e.isIntersecting; runLoom() }).observe(loom);
  document.addEventListener('visibilitychange', runLoom);
  reduced.addEventListener('change', runLoom);
  if (hover && !still) {
    hero.addEventListener('pointermove', e => { const r = loom.getBoundingClientRect(); px = e.clientX - r.left; aim = 1; if (!amp) spx = px }, { passive: true });
    hero.addEventListener('pointerleave', () => { aim = 0 });
  }
  runLoom();
}

/* 首屏数字从 0 数上来 */
for (const b of all('[data-count]')) {
  if (still || quick) break;
  const n = +b.dataset.count, t0 = performance.now() + 350;
  b.textContent = '0';
  const step = now => {
    const p = Math.min(1, Math.max(0, (now - t0) / 900));
    b.textContent = Math.round(n * (1 - (1 - p) ** 3));
    if (p < 1) requestAnimationFrame(step);
  };
  requestAnimationFrame(step);
}

/* ---------- 滚动进场：一批进入视口的元素按位置错开 ---------- */
const revealables = all('.fx [data-r], .fx-end');
if (!still && 'IntersectionObserver' in window) {
  revealables.forEach(el => el.classList.add('fx-pending'));
  const io = new IntersectionObserver(entries => {
    const hits = entries.filter(e => e.isIntersecting).map(e => e.target)
      .sort((a, b) => { const r = a.getBoundingClientRect(), s = b.getBoundingClientRect(); return r.top - s.top || r.left - s.left });
    hits.forEach((el, i) => {
      el.style.setProperty('--d', Math.min(i, 8) * 70 + 'ms');
      el.classList.remove('fx-pending'); el.classList.add('show'); io.unobserve(el);
    });
  }, { rootMargin: '0px 0px -8% 0px', threshold: .12 });
  revealables.forEach(el => io.observe(el));
}
const secs = all('.fx-sec');
const secIo = new IntersectionObserver(es => es.forEach(e => { if (e.isIntersecting) e.target.classList.add('in') }), { rootMargin: '0px 0px -20% 0px' });
secs.forEach(s => secIo.observe(s));

/* 插图在屏幕外时暂停（CSS 动画和 SVG 动画都停） */
const visIo = new IntersectionObserver(es => es.forEach(e => {
  e.target.classList.toggle('idle', !e.isIntersecting);
  if (!still) all('svg.fl, svg.sh', e.target).forEach(svg => e.isIntersecting ? svg.unpauseAnimations() : svg.pauseAnimations());
}));
all('.fx-vis').forEach(v => visIo.observe(v));
if (still) all('svg.fl, svg.sh').forEach(s => s.pauseAnimations());

/* ---------- 分类导航：当前分类、墨块、中线进度 ---------- */
const fx = q('.fx'), tabs = q('.fx-tabs'), links = all('.fx-tabs a'), ink = q('.fx-ink', tabs);
let cur = -2, inked = false, pending = 0;
function placeInk() {
  const a = links[cur];
  ink.classList.toggle('on', !!a);
  if (!a) return;
  if (!inked) ink.style.transition = 'none';
  ink.style.width = a.offsetWidth + 'px';
  ink.style.transform = `translateX(${a.offsetLeft}px)`;
  if (!inked) { ink.offsetWidth; ink.style.transition = ''; inked = true }
  if (tabs.scrollWidth > tabs.clientWidth + 2)
    tabs.scrollTo({ left: a.offsetLeft - (tabs.clientWidth - a.offsetWidth) / 2, behavior: reduced.matches ? 'auto' : 'smooth' });
}
function spy() {
  pending = 0;
  const top = parseFloat(getComputedStyle(root).getPropertyValue('--top')) || 61, line = top + 150;
  let i = -1;
  secs.forEach((s, k) => { if (s.getBoundingClientRect().top <= line) i = k });
  if (i >= 0 && innerHeight + scrollY >= root.scrollHeight - 4) i = secs.length - 1;
  if (i !== cur) {
    cur = i;
    links.forEach((a, k) => k === i ? a.setAttribute('aria-current', 'location') : a.removeAttribute('aria-current'));
    secs.forEach((s, k) => s.classList.toggle('cur', k === i));
    placeInk();
  }
  const r = fx.getBoundingClientRect();
  fx.style.setProperty('--fill', Math.min(1, Math.max(0, (innerHeight * .55 - r.top - 70) / (r.height - 260))).toFixed(4));
}
addEventListener('scroll', () => { if (!pending) pending = requestAnimationFrame(spy) }, { passive: true });
// The shared masthead wraps differently with language and window width.
const chrome = q('.chrome');
new ResizeObserver(() => {
  root.style.setProperty('--top', chrome.offsetHeight + 'px');
  spy();
}).observe(chrome);
new ResizeObserver(spy).observe(fx);
addEventListener('resize', () => { inked = false; placeInk(); spy() });
document.fonts?.ready.then(() => { inked = false; placeInk() });
new MutationObserver(() => { labels(); requestAnimationFrame(() => { inked = false; placeInk() }) }).observe(root, { attributes: true, attributeFilter: ['lang'] });

/* ---------- 卡片和插图：跟随指针的柔光 ---------- */
if (hover) {
  let frame = 0, ev = null;
  document.addEventListener('pointermove', e => {
    ev = e;
    if (!frame) frame = requestAnimationFrame(() => {
      frame = 0;
      const c = ev.target.closest?.('.fx-card, .fx-vis'); if (!c) return;
      const r = c.getBoundingClientRect();
      c.style.setProperty('--mx', (ev.clientX - r.left).toFixed(0) + 'px');
      c.style.setProperty('--my', (ev.clientY - r.top).toFixed(0) + 'px');
    });
  }, { passive: true });
}

labels(); spy();
})();
