(() => {
'use strict';
const q = selector => document.querySelector(selector);
const all = selector => [...document.querySelectorAll(selector)];
const root = document.documentElement;
const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
const hover = matchMedia('(hover:hover)').matches;
const every = (ms, el, fn) => setInterval(() => { if (!document.hidden && !el.classList.contains('idle')) fn() }, ms);

for (const sel of ['.df-src li', '.dn-kinds li', '.nt li', '.wn-nodes path', '.st li'])
  all(sel).forEach((el, i) => el.style.setProperty('--i', i));

/* ---------- 01 网络场景：三种网络轮流亮起 ---------- */
const scVis = q('.vis-scenes'), scItems = all('.sc-list li'), scBase = all('.sc-lines path:not(.p)'), scRun = all('.sc-lines .p');
let sc = 0;
function scene(n) { sc = n; [scItems, scBase, scRun].forEach(set => set.forEach((el, k) => el.classList.toggle('on', k === n))) }
scene(0);
if (!still) every(2600, scVis, () => scene((sc + 1) % 3));
scItems.forEach((li, k) => li.addEventListener('pointerenter', () => scene(k)));

/* ---------- 04 连续观察 DNS：12 个点依次亮起 ---------- */
const dnVis = q('.vis-dns'), dnTrack = q('.dn-track'), dnDots = all('.dn-track li');
let dn = 0, dnHold = 0;
function dnsStep() {
  if (dn >= 12) { if (++dnHold < 4) return; dnHold = 0; dn = 0; dnTrack.classList.add('reset'); dnDots.forEach(d => d.classList.remove('on')); dnTrack.style.setProperty('--s', 0); return }
  dnTrack.classList.remove('reset');
  dnDots[dn].classList.add('on'); dn++;
  dnTrack.style.setProperty('--s', ((dn - 1) / 11).toFixed(3));
}
if (still) { dnDots.forEach(d => d.classList.add('on')); dnTrack.style.setProperty('--s', 1) }
else every(520, dnVis, dnsStep);

/* ---------- 06 主题：自动轮播，指到哪个换哪个 ---------- */
const thVis = q('.vis-themes'), screen = q('.th-screen'), swatches = all('.th-sw');
let th = root.dataset.theme === 'dark' ? 1 : 0, thPause = 0;
function pick(n) {
  th = n;
  swatches.forEach((b, k) => b.setAttribute('aria-pressed', String(k === n)));
  const s = swatches[n].style;
  screen.style.setProperty('--p', s.getPropertyValue('--p')); screen.style.setProperty('--n', s.getPropertyValue('--n'));
}
pick(th);
swatches.forEach((b, k) => {
  const hold = () => { pick(k); thPause = Date.now() + 8000 };
  b.addEventListener('click', hold); b.addEventListener('focus', hold);
  if (hover) b.addEventListener('pointerenter', hold);
});
if (!still) every(2400, thVis, () => { if (Date.now() > thPause) pick((th + 1) % swatches.length) });

/* ---------- 07 更新：下载 → 核验 → 安装 ---------- */
const stVis = q('.vis-steps'), st = q('.st'), stItems = all('.st li');
const STATES = [[0, 0], [1, 0], [1, .5], [2, .5], [2, 1], [3, 1], [3, 1], [3, 1], [3, 1]];
let sp = 0;
function steps() {
  const [done, s] = STATES[sp];
  st.classList.toggle('reset', sp === 0);
  stItems.forEach((li, k) => li.classList.toggle('done', k < done));
  st.style.setProperty('--s', s);
  sp = (sp + 1) % STATES.length;
}
if (still) { stItems.forEach(li => li.classList.add('done')); st.style.setProperty('--s', 1) }
else every(950, stVis, steps);

/* ---------- 09 Windows：示意的流量曲线和节点趋势线 ---------- */
const wave = x => 64 - 20 * Math.sin(2 * Math.PI * x / 300) - 11 * Math.sin(2 * Math.PI * 2 * x / 300 + 1.3) - 6 * Math.sin(2 * Math.PI * 5 * x / 300 + .4);
let line = '';
for (let x = 0; x <= 600; x += 5) line += (line ? 'L' : 'M') + x + ' ' + wave(x).toFixed(1);
q('.wn-wave .l')?.setAttribute('d', line);
q('.wn-wave .a')?.setAttribute('d', line + 'L600 120L0 120Z');
all('.wn-nodes path').forEach((p, i) => {
  let d = '', seed = i * 7 + 3;
  for (let k = 0; k <= 8; k++) { seed = (seed * 9301 + 49297) % 233280; d += (d ? 'L' : 'M') + k * 10 + ' ' + (4 + 16 * seed / 233280).toFixed(1) }
  p.setAttribute('d', d); p.setAttribute('pathLength', 1);
});
})();
