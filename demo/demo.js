// Weave 在线体验：按 Android 0.5.4 的界面重画，只用示例数据，不发任何网络请求。
"use strict";
import { install } from "./more.js?v=next-2";
const D = document, root = D.documentElement;
const $ = (s, r = D) => r.querySelector(s), $$ = (s, r = D) => [...r.querySelectorAll(s)];
const device = $("#device"), screen = $("#screen"), dock = $("#dock"), nodebar = $("#nodebar"), layer = $("#layer"), toastEl = $("#toast");
const reduce = matchMedia("(prefers-reduced-motion: reduce)");
const sysDark = matchMedia("(prefers-color-scheme: dark)");
const store = {
  get(k) { try { return localStorage.getItem("weave-" + k) } catch { return null } },
  set(k, v) { try { localStorage.setItem("weave-" + k, v) } catch {} },
};

/* ---------- 图标 ---------- */
const P = {
  home: "M4 10.5 12 4l8 6.5V19a1.5 1.5 0 0 1-1.5 1.5H5.5A1.5 1.5 0 0 1 4 19z",
  route: "M6 4.5a2 2 0 1 0 0 4 2 2 0 0 0 0-4zM18 15.5a2 2 0 1 0 0 4 2 2 0 0 0 0-4zM6 8.5v11M6 13c0-3 2-4.5 6-4.5s6 1.5 6 7",
  layers: "m12 3.5 9 4.5-9 4.5L3 8zM3 12.5l9 4.5 9-4.5M3 16.5l9 4.5 9-4.5",
  tune: "M4 7h9M17 7h3M4 17h3M11 17h9M15 4.5v5M9 14.5v5",
  more: "M6 12h.01M12 12h.01M18 12h.01",
  power: "M12 3.5v8M7.2 6.4a7.5 7.5 0 1 0 9.6 0",
  globe: "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0zM3 12h18M12 3c3 3.2 3 14.8 0 18M12 3c-3 3.2-3 14.8 0 18",
  chev: "m9 5.5 6.5 6.5L9 18.5",
  down: "m6.5 9.5 5.5 5.5 5.5-5.5",
  back: "M19 12H5.5M11.5 5.5 5 12l6.5 6.5",
  plus: "M12 5v14M5 12h14",
  eye: "M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12zM15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0z",
  search: "M16.5 10.5a6 6 0 1 1-12 0 6 6 0 0 1 12 0zM15 15l5 5",
  swap: "M7 5v14M7 5 4 8M7 5l3 3M17 19V5M17 19l-3-3M17 19l3-3",
  exitRoute: "M6.5 5a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3zM17.5 16a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3zM6.5 8v6.5a3 3 0 0 0 5.5 1.7M17.5 16V9.5a3 3 0 0 0-5.5-1.7",
  modeArrow: "M4 6v12M8 12h12M16 8l4 4-4 4",
  shield: "M12 3 5 6v5.5c0 4.4 3 7.8 7 9.5 4-1.7 7-5.1 7-9.5V6zM12 3v18M5 11.5h14",
  arrows: "M4 8h14l-3-3M20 16H6l3 3",
  log: "M5 7h14M5 12h14M5 17h9",
  restore: "M4.5 12a7.5 7.5 0 1 0 2.2-5.3L4.5 9M4.5 4.5V9H9",
  link: "M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1",
  qr: "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h2v2h-2zM18 18h2v2h-2zM14 18h2M18 14h2",
  file: "M6 3.5h8l4 4V20.5H6zM14 3.5v4h4",
  cloud: "M7 18.5a4.5 4.5 0 0 1-.6-9A6 6 0 0 1 18 8.5a5 5 0 0 1-1 10z",
  wifi: "M3 9a13.5 13.5 0 0 1 18 0M6 12.5a9 9 0 0 1 12 0M9 16a4.5 4.5 0 0 1 6 0M12 19.5h.01",
  check: "m5 12.5 4.5 4.5L19.5 7",
  close: "M6 6l12 12M18 6 6 18",
  star: "m12 3.5 2.6 5.4 5.9.8-4.3 4.1 1 5.8L12 16.8l-5.2 2.8 1-5.8-4.3-4.1 5.9-.8z",
  spark: "M12 3c.7 4.6 2.4 6.3 7 7-4.6.7-6.3 2.4-7 7-.7-4.6-2.4-6.3-7-7 4.6-.7 6.3-2.4 7-7zM19 3v4M17 5h4",
  pulse: "M3 12h4l2.5-6 5 12 2.5-6h4",
  palette: "M12 3.5a8.5 8.5 0 0 0 0 17c1.2 0 1.8-.8 1.8-1.7 0-1.3-1-1.6-1-2.7 0-1 .8-1.6 1.8-1.6h2c2 0 3.9-1.5 3.9-4.2 0-3.9-3.8-6.8-8.5-6.8zM7.5 12h.01M9.5 8h.01M14.5 8h.01",
  data: "M5 6c0-1.4 3.1-2.5 7-2.5s7 1.1 7 2.5-3.1 2.5-7 2.5S5 7.4 5 6zM5 6v12c0 1.4 3.1 2.5 7 2.5s7-1.1 7-2.5V6M5 12c0 1.4 3.1 2.5 7 2.5s7-1.1 7-2.5",
  help: "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0zM9.5 9.5a2.5 2.5 0 1 1 3.5 2.3c-.6.3-1 .9-1 1.6v.6M12 17h.01",
  grid: "M5 5h.01M12 5h.01M19 5h.01M5 12h.01M12 12h.01M19 12h.01M5 19h.01M12 19h.01M19 19h.01",
  server: "M4 5h16v5H4zM4 14h16v5H4zM7.5 7.5h.01M7.5 16.5h.01",
  bell: "M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 1.5h-15zM10 20.5a2 2 0 0 0 4 0",
  sort: "M7 4v16M7 20l-3-3M7 20l3-3M17 20V4M17 4l-3 3M17 4l3 3",
  github: "M9 19c-4 1.3-4-2-6-2.5M15 21v-3.5a3 3 0 0 0-.8-2.3c2.7-.3 5.5-1.3 5.5-6a4.6 4.6 0 0 0-1.3-3.2 4.3 4.3 0 0 0-.1-3.2s-1-.3-3.4 1.3a11.6 11.6 0 0 0-6 0C6.5 2.5 5.5 2.8 5.5 2.8a4.3 4.3 0 0 0-.1 3.2A4.6 4.6 0 0 0 4 9.2c0 4.7 2.8 5.7 5.5 6a3 3 0 0 0-.8 2.3V21",
  direct: "M4 12h15M14 7l5 5-5 5",
  proxyArrow: "M3 12h5M14 12h7M18 9l3 3-3 3M11 9.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5z",
  block: "M12 3.5a8.5 8.5 0 1 0 0 17 8.5 8.5 0 0 0 0-17zM6 6l12 12",
  brand: "M2 15c4 0 5-9 9-9s4 12 8 12c1.3 0 2.4-1 3-2M2 9c3 0 4 9 8 9s5-12 9-12c1.3 0 2.4 1 3 2",
};
const ico = (k, cls = "") => `<svg class="ic ${cls}" viewBox="0 0 24 24" aria-hidden="true"><path d="${P[k]}"/></svg>`;

/* ---------- 主题：取自 Theme.kt ---------- */
const hex = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16));
const mix = (a, b, w) => "#" + hex(a).map((x, i) => Math.round(x * (1 - w) + hex(b)[i] * w).toString(16).padStart(2, "0")).join("");
const tok = (canvas, paper, ink, muted, accent, good, coral, lav) => ({ canvas, paper, ink, muted, accent, good, coral, lav });
const PAL = {
  light: { zh: "浅色模式", en: "Light mode", art: "p1", l: tok("#F4F6F8", "#FBFCFD", "#1D252D", "#56616E", "#3F596F", "#3D6F63", "#9B6254", "#E8EDF1"),
    fixed: { primary: "#2F4858", onPrimary: "#FFFFFF", container: "#DCE7EE", onContainer: "#132B38", sv: "#E9EDF1", line: "#D9DFE4", outline: "#6F7D89", glow1: "#FBDDA8", glow2: "#8FD0E8" } },
  green: { zh: "白绿", en: "White & green", art: "p2", l: tok("#FFFFFF", "#F9FAF8", "#151813", "#60665C", "#2C6E16", "#2C6E16", "#A94E40", "#EAF2E6"),
    fixed: { primary: "#2C6E16", onPrimary: "#FFFFFF", container: "#E6F0DF", onContainer: "#204F11", sv: "#F1F3F0", line: "#E0E5DC", outline: "#858D7F", glow1: "#E3F0B8", glow2: "#9CCB8E" } },
  dark: { zh: "深色模式", en: "Dark mode", art: "p3", dark: true, l: tok("#0C0D10", "#17181C", "#ECEEF1", "#A3A9B3", "#E4E8ED", "#8FD0B7", "#E6B2A8", "#262A31"),
    fixed: { primary: "#E4E8ED", onPrimary: "#17181C", container: "#2A2D33", onContainer: "#ECEEF1", sv: "#212328", line: "#2B2D33", outline: "#555960", glow1: "#DCE6F2", glow2: "#7A98B4" } },
  paper: { zh: "素纸", en: "Plain paper", art: "p4", l: tok("#FFFFFF", "#FAFAFA", "#171717", "#606060", "#252525", "#353535", "#555555", "#F0F0F0"),
    fixed: { primary: "#252525", onPrimary: "#FFFFFF", container: "#ECECEC", onContainer: "#171717", sv: "#F2F2F2", line: "#E2E2E2", outline: "#767676", glow1: "#EDEDED", glow2: "#BDBDBD" } },
  sunrise: { zh: "日出·印象", en: "Impression · Sunrise", art: "p5",
    l: tok("#F2ECE2", "#FFF9F0", "#3E5875", "#747986", "#A0BAB1", "#527C74", "#DF9A7D", "#B8AAC5"), d: tok("#172333", "#203047", "#EAE9E2", "#B5BDCB", "#8FBAB1", "#8CB9AE", "#F2A893", "#B9ABD0") },
  lilies: { zh: "睡莲", en: "Water Lilies", art: "p6",
    l: tok("#EDF1EE", "#FAFCF8", "#405D6B", "#6D7A83", "#97BDB5", "#4F7D75", "#D7A09A", "#AAA1C3"), d: tok("#17282B", "#203B40", "#EAF1ED", "#B7C6C7", "#8AB7AF", "#83B8AE", "#E7AAA3", "#B6ABD0") },
  poppy: { zh: "罂粟田", en: "Poppy Field", art: "p7",
    l: tok("#F3ECE3", "#FFF9F0", "#5A5260", "#7D7475", "#AAB8A0", "#647B67", "#D88970", "#B8A5BD"), d: tok("#28231F", "#3A302B", "#F4EDE2", "#C5B9AE", "#AFC39F", "#A6BE9A", "#E8A088", "#C7B2C8") },
  twilight: { zh: "暮色花园", en: "Twilight Garden", art: "p8",
    l: tok("#F0EBF0", "#FCF8F1", "#3C456E", "#76758A", "#9CAFC0", "#5B7780", "#D8947C", "#B59DBC"), d: tok("#1C2031", "#292F49", "#EFEAF2", "#BEC1D1", "#9FB4CC", "#9FBAC4", "#E9A18A", "#C3AED0") },
};
function themeVars() {
  const dark = isDark();
  let key = s.palette;
  if (s.match && (key === "light" || key === "dark")) key = dark ? "dark" : "light";
  const pal = PAL[key], t = pal.d && dark && s.match ? pal.d : pal.l, darkUI = !!pal.dark || (pal.d && dark && s.match);
  const v = { ...t };
  if (pal.fixed) Object.assign(v, pal.fixed);
  else if (darkUI) Object.assign(v, { primary: t.accent, onPrimary: t.canvas, container: mix(t.canvas, t.accent, .3), onContainer: t.ink, sv: mix(t.paper, t.accent, .12),
    line: mix(t.paper, t.muted, .22), outline: mix(t.paper, t.muted, .6), glow1: mix(t.coral, "#FFFFFF", .35), glow2: t.accent });
  else Object.assign(v, { primary: t.ink, onPrimary: t.paper, container: mix(t.canvas, t.accent, .55), onContainer: t.ink, sv: mix(t.canvas, t.accent, .2),
    line: mix(t.paper, t.ink, .1), outline: mix(t.paper, t.muted, .7), glow1: t.coral, glow2: t.accent });
  const sh = darkUI ? ["0 1px 2px #0006,0 6px 18px -8px #0008", "0 10px 28px -10px #000c"] : ["0 1px 2px #1d253014,0 6px 18px -10px #1d253033", "0 12px 30px -12px #1d253040,0 2px 6px #1d25301a"];
  const css = { canvas: v.canvas, paper: v.paper, ink: v.ink, muted: v.muted, good: v.good, coral: v.coral, primary: v.primary, "on-primary": v.onPrimary,
    container: v.container, "on-container": v.onContainer, sv: v.sv, line: v.line, outline: v.outline, glow1: v.glow1, glow2: v.glow2, sh1: sh[0], sh2: sh[1] };
  for (const [k, x] of Object.entries(css)) device.style.setProperty("--" + k, x);
  const secondary = key === "light" ? "#4C6A61" : key === "green" ? "#2C6E16" : key === "paper" ? t.accent : key === "dark" ? t.good : darkUI ? t.lav : t.good;
  Object.assign(WC, { primary: v.primary, secondary, ink: v.ink, ground: v.canvas, dark: darkUI, live: lifted(secondary, darkUI), reach: lifted(v.primary, darkUI) });
  device.dataset.dark = darkUI ? "1" : "0";
  root.classList.toggle("dark-stage", dark);
}
const isDark = () => { const t = store.get("theme"); return t ? t === "dark" : sysDark.matches };

/* ---------- 示例数据 ---------- */
const NODES = [
  { name: "Frankfurt 01", proto: "vless", ms: 212 },
  { name: "Hong Kong 01", proto: "vmess", ms: 41 },
  { name: "Los Angeles 01", proto: "ss", ms: 156 },
  { name: "Singapore 01", proto: "trojan", ms: 92 },
  { name: "Tokyo 01", proto: "vless", ms: 68 },
  { name: "Tokyo 02", proto: "hysteria2", ms: 74 },
];
const SECOND = [
  { name: "Seoul 01", proto: "vless", ms: 58 },
  { name: "Taipei 01", proto: "trojan", ms: 47 },
  { name: "London 01", proto: "hysteria2", ms: 198 },
  { name: "Sydney 01", proto: "ss", ms: 171 },
];
const APPS = [["Calendar", "com.google.android.calendar"], ["Camera", "com.android.camera2"], ["Chrome", "com.android.chrome"], ["Clock", "com.google.android.deskclock"],
  ["Contacts", "com.google.android.contacts"], ["Drive", "com.google.android.apps.docs"], ["Files", "com.google.android.documentsui"], ["Gmail", "com.google.android.gm"],
  ["Maps", "com.google.android.apps.maps"], ["Photos", "com.google.android.apps.photos"], ["YouTube", "com.google.android.youtube"]];
const MODES = { global: ["全局", "Global"], rule: ["规则", "Rule"], direct: ["直连", "Direct"] };
const PRESETS = [["大陆直连 · 海外代理", "Mainland direct · overseas proxy"], ["全部代理", "Proxy all traffic"]];

function freshSet() {
  const slot = { mode: "rule", smart: "on", strategy: "latency", scope: "sub" };
  const scene = () => ({ on: false, dns: "cnpriv", strategy: "latency", apps: {} });
  return { dns: "cnpriv", proto: "DoH", policy: "smart", fake: true, dnsView: "main", dnsDraft: null, dnsTest: null, strategy: "latency", ip: "dual", scope: "sub", boot: "cn",
    upd: 0, updDraft: null, unmetered: true, notify: false, reconnect: false, autoCheck: true, share: false, shareTab: "pair", hotspot: false, pairing: false,
    slot: "A", slots: { A: { ...slot }, B: { ...slot, mode: "global", smart: "off" } }, compare: false, scene: "wifi", sceneTab: "scene", scenes: { wifi: scene(), mobile: scene(), metered: scene() },
    ltype: "suffix", lto: "follow", locals: [], remotes: [], rkind: "domain", rto: "direct", groups: [], gdraft: null, pack: false, onboard: 1, reduceMotion: false };
}
const fresh = () => ({
  tab: "connect", page: null, cat: "more", lang: (store.get("lang") || (navigator.language || "").toLowerCase()).startsWith("zh") ? "zh" : "en",
  palette: "light", match: true, conn: "off", since: 0, verified: false, mode: "rule", node: { sub: 0, i: 1 }, auto: false,
  subs: [{ zh: "示例订阅", en: "Sample subscription", remote: true, nodes: NODES.map(n => ({ ...n })), updated: Date.now() }],
  tested: false, fav: new Set(["Hong Kong 01"]), rules: [], preset: 0, toggles: { bypass: false, http: false, stun: false, smart: true, reduceGuide: false },
  source: "all", q: "", checks: null, history: [], dl: 0, ul: 0, lat: 0, langFollow: !store.get("lang"), set: freshSet(),
});
let s = fresh();
const T = (zh, en) => s.lang === "zh" ? zh : en;
const esc = x => String(x).replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const curNode = () => s.auto ? null : s.subs[s.node?.sub]?.nodes[s.node.i] ?? null;
const bestNode = () => s.subs[0].nodes.reduce((a, b) => a.ms < b.ms ? a : b);
const exitName = () => s.auto ? T("自动选择", "Automatic") : curNode()?.name ?? T("尚未选择出口", "No exit selected");
const initials = n => n.split(/\s+/).filter(w => /^[A-Za-z]/.test(w)).slice(0, 2).map(w => w[0]).join("").toUpperCase();
const totalNodes = () => s.subs.reduce((a, x) => a + x.nodes.length, 0);

/* ---------- 共用片段 ---------- */
const row = (icon, title, opt = {}) => `<button type="button" class="row ${opt.cls || ""}" ${opt.act ? `data-act="${opt.act}"` : ""} ${opt.attr || ""}>` +
  (icon ? (opt.plain ? ico(icon, "lead") : `<span class="tile ${opt.tone || ""}">${ico(icon)}</span>`) : "") +
  `<span class="t"><b>${title}</b>${opt.sub ? `<small>${opt.sub}</small>` : ""}</span>` + (opt.end ? `<span class="end">${opt.end}</span>` : "") +
  (opt.tail ?? ico("chev", "chev")) + `</button>`;
const sw = on => `<span class="switch ${on ? "on" : ""}" aria-hidden="true"></span>`;
const toggleRow = (icon, title, key, sub) => row(icon, title, { plain: true, cls: "plain", act: "toggle", attr: `data-key="${key}" role="switch" aria-checked="${!!s.toggles[key]}"`, sub, tail: sw(s.toggles[key]) });

/* ---------- 连接页 ---------- */
function heroText() {
  if (s.conn === "connecting") return [T("正在连接", "Connecting"), T("正在建立隧道", "Establishing tunnel"), "progress"];
  if (s.conn === "on") return [T("已连接", "Connected"), s.verified ? T("出口已验证", "Exit verified") : T("连通性未检测", "Reachability not checked"), s.verified ? "ok" : "progress-still"];
  return [T("未连接", "Disconnected"), T("准备就绪", "Ready"), ""];
}
function fmtRate(kb) { return kb >= 1024 ? [(kb / 1024).toFixed(kb >= 10240 ? 0 : 1), "MB/s"] : [Math.round(kb), "KB/s"] }
function metricsHTML() {
  if (s.conn !== "on") return `<div><span>${T("下载", "Download")}</span><b>—</b></div><div><span>${T("上传", "Upload")}</span><b>—</b></div><div><span>${T("延迟", "Latency")}</span><b>—</b></div>`;
  const d = fmtRate(s.dl), u = fmtRate(s.ul);
  return `<div><span>${T("下载", "Download")}</span><b>${d[0]}<small>${d[1]}</small></b></div><div><span>${T("上传", "Upload")}</span><b>${u[0]}<small>${u[1]}</small></b></div>` +
    `<div><span>${T("延迟", "Latency")}</span><b>${s.lat}<small>ms</small></b></div>`;
}
function connectPage() {
  const [h, d, tone] = heroText();
  return `<div class="home-col">
    <div class="head" style="margin-top:8px;min-height:64px"><span class="brand">${ico("brand")}Weave</span><span style="flex:1"></span><button class="round" type="button" data-act="actions" aria-label="${T("连接操作", "Connection actions")}">${ico("more")}</button></div>
    <p class="state ${tone === "progress" ? "progress" : tone === "ok" ? "ok" : ""}" id="h-state"><i></i><span>${d}</span></p>
    <h1 class="hero" id="h-hero"><span>${h}</span></h1><div class="enso" id="enso" aria-label="${T("本次总流量", "Session total")}"><canvas></canvas><span class="enso-t"><b id="enso-n">0</b><small id="enso-u">MB</small></span></div>
    <p class="route-line">${esc(exitName())} · ${T(...MODES[s.mode])}</p>
    <div class="weave" id="weave"><canvas aria-hidden="true"></canvas></div>
    <div class="metrics" id="metrics">${metricsHTML()}</div>
    <div class="card home-check">${row("globe", T("网络与隐私检测", "Network & privacy checks"), { act: "checks" })}</div>
    <div class="home-gap"></div></div>`;
}
function nodebarHTML() {
  const n = curNode(), direct = s.mode === "direct";
  const av = s.auto ? ico("spark") : n ? initials(n.name) : ico("plus");
  const sub = direct ? T("直连模式下不使用出口", "Not used in direct mode") : s.auto ? T("自动 · 最低延迟", "Automatic · lowest latency") : n ? T("固定节点", "Fixed node") : T("选择出口", "Choose an exit");
  const live = s.conn === "on", busy = s.conn === "connecting";
  return `<button class="nb-node" type="button" data-act="exit"><span class="avatar">${av}</span><span class="t"><b>${esc(exitName())}</b><small>${sub}</small></span></button>
    <button class="mode-chip" type="button" data-act="mode" aria-haspopup="dialog">${ico("modeArrow")}${T(...MODES[s.mode])}</button><span class="nb-sep"></span>
    <button class="power ${live ? "live" : ""} ${busy ? "busy" : ""}" type="button" data-act="power" aria-label="${live || busy ? T("断开", "Disconnect") : T("连接", "Connect")}" aria-pressed="${live}">${ico("power")}</button>`;
}

/* 编织线：移植自 HomeWeaveField.kt（WeaveStrands）、WeaveStrandGeometry.kt 与 HomeAtmosphere.kt（LightWaves）。
   未连接时三根浅线飘动；连接时两根主线带着梭子织过页面，在中心拉紧打结、回弹并发光，
   之后按流量加快摆动；两根主线在交叉处轮流压过对方。 */
const WC = { primary: "#2F4858", secondary: "#4C6A61", ink: "#1D252D", ground: "#F4F6F8", dark: false, live: "#4C6A61", reach: "#2F4858" };
function lifted(h, dark) {
  let [r, g, b] = hex(h).map(x => x / 255);
  const mx = Math.max(r, g, b), mn = Math.min(r, g, b), d = mx - mn;
  let hue = 0, sat = mx ? d / mx : 0, val = mx;
  if (sat < .06) return h; // 灰色配色没有色相可提，保持中性
  if (d) hue = mx === r ? ((g - b) / d + 6) % 6 : mx === g ? (b - r) / d + 2 : (r - g) / d + 4;
  sat = Math.max(sat, dark ? .4 : .5);
  val = dark ? Math.max(val, .84) : Math.min(.58, Math.max(.46, val));
  const f = n => { const k = (n + hue) % 6; return val - val * sat * Math.max(0, Math.min(k, 4 - k, 1)) };
  return "#" + [f(5), f(3), f(1)].map(x => Math.round(x * 255).toString(16).padStart(2, "0")).join("");
}
const rgba = (h, a) => { const [r, g, b] = hex(h); return `rgba(${r},${g},${b},${Math.max(0, Math.min(1, a)).toFixed(3)})` };
const lerpHex = (a, b, w) => mix(a, b, Math.max(0, Math.min(1, w)));
const bez = (x1, y1, x2, y2) => {
  const cx = 3 * x1, bx = 3 * (x2 - x1) - cx, ax = 1 - cx - bx, cy = 3 * y1, by = 3 * (y2 - y1) - cy, ay = 1 - cy - by;
  return x => {
    if (x <= 0) return 0; if (x >= 1) return 1;
    let t = x;
    for (let i = 0; i < 8; i++) { const e = ((ax * t + bx) * t + cx) * t - x, d = (3 * ax * t + 2 * bx) * t + cx; if (Math.abs(e) < 1e-5 || Math.abs(d) < 1e-6) break; t -= e / d }
    t = Math.max(0, Math.min(1, t)); return ((ay * t + by) * t + cy) * t;
  };
};
const E_WEAVE = bez(.45, .05, .3, 1), E_FOS = bez(.4, 0, .2, 1);
class Tw {
  constructor(v) { this.a = this.b = v; this.t0 = 0; this.d = 0; this.e = E_FOS }
  to(v, d, e, now) { if (v === this.b) return; this.a = this.val(now); this.b = v; this.t0 = now; this.d = reduce.matches ? 0 : d; this.e = e }
  snap(v) { this.a = this.b = v; this.d = 0 }
  val(now) { if (!this.d) return this.b; const p = Math.min(1, (now - this.t0) / this.d); return this.a + (this.b - this.a) * this.e(p) }
}
const TAU = Math.PI * 2;
const W = { stage: "idle", progress: new Tw(0), tension: new Tw(0), speed: new Tw(.35), liveB: new Tw(0),
  pull: 0, pullV: 0, pullT0: -1, ready: false, clock: 0, boost: 0, last: 0 };
const stageOf = () => s.conn === "on" ? "woven" : s.conn === "connecting" ? "weaving" : "idle";
function weaveStep(now) {
  const st = stageOf();
  if (st !== W.stage) {
    W.stage = st;
    W.progress.to(st === "idle" ? 0 : 1, st === "idle" ? 900 : 1700, st === "idle" ? E_FOS : E_WEAVE, now);
    W.tension.to(st === "idle" ? 0 : st === "weaving" ? .78 : 1, 1400, E_WEAVE, now);
    W.speed.to(st === "idle" ? .35 : st === "weaving" ? 1.7 : 1, 1600, E_FOS, now);
    W.liveB.to(st === "woven" ? 1 : 0, 700, E_FOS, now);
  }
  const ready = st === "woven" && W.progress.val(now) > .98;
  if (ready && !W.ready && !reduce.matches) { // 打结的一刻：一下拉紧、弹性回放
    W.pullT0 = now; W.pull = 0; W.pullV = 0;
  }
  W.ready = ready;
  const dt = W.last ? Math.min(.05, (now - W.last) / 1000) : 0; W.last = now;
  if (W.pullT0 >= 0) {
    const e = now - W.pullT0;
    if (e < 190) W.pull = E_FOS(e / 190);
    else { // spring(dampingRatio = 0.3, stiffness = 150) 回到 0
      if (!W.spring) { W.spring = true; W.pull = 1; W.pullV = 0 }
      for (let left = dt; left > 0; left -= .004) { const h = Math.min(.004, left), acc = -150 * W.pull - 2 * .3 * Math.sqrt(150) * W.pullV; W.pullV += acc * h; W.pull += W.pullV * h }
      if (Math.abs(W.pull) < 1e-3 && Math.abs(W.pullV) < 1e-2) { W.pull = 0; W.pullV = 0; W.pullT0 = -1; W.spring = false }
    }
  }
  if (!reduce.matches) {
    const rate = st === "woven" ? (s.dl + s.ul) * 1024 : 0;
    const target = Math.max(0, Math.min(1, Math.log10(1 + rate / 1024) / 4));
    W.boost += (target - W.boost) * Math.min(1, dt * 1.2);
    W.clock = (W.clock + dt * (W.speed.val(now) + W.boost * 1.4)) % 100;
  }
}
function fitCanvas(cv, w, h) {
  const r = cv.getBoundingClientRect(), bw = Math.max(1, Math.round(r.width * devicePixelRatio)), bh = Math.max(1, Math.round(r.height * devicePixelRatio));
  if (cv.width !== bw || cv.height !== bh) { cv.width = bw; cv.height = bh }
  const ctx = cv.getContext("2d"); ctx.setTransform(bw / w, 0, 0, bh / h, 0, 0); ctx.clearRect(0, 0, w, h);
  return [ctx, bw / w];
}
/* 一笔：一根书法线横过画面；连接时从左往右写出来，在中间绕一个圈，交叉处一上一下；
   连上后一小段强调色沿线走，流量越大走得越快。右上的圆相是本次总流量。 */
const smooth = (a, b, x) => { const t = Math.max(0, Math.min(1, (x - a) / (b - a))); return t * t * (3 - 2 * t) };
function brushPoly(ctx, pts, ws, i0 = 0, i1 = pts.length - 1, extra = 0) {
  const L = [], R = [];
  for (let i = i0; i <= i1; i++) {
    const a = pts[Math.max(0, i - 1)], b = pts[Math.min(pts.length - 1, i + 1)];
    let nx = -(b[1] - a[1]), ny = b[0] - a[0]; const m = Math.hypot(nx, ny) || 1; nx /= m; ny /= m;
    const hw = ws[i] / 2 + extra;
    L.push([pts[i][0] + nx * hw, pts[i][1] + ny * hw]); R.push([pts[i][0] - nx * hw, pts[i][1] - ny * hw]);
  }
  ctx.beginPath(); L.forEach(([x, y], i) => i ? ctx.lineTo(x, y) : ctx.moveTo(x, y));
  for (let i = R.length - 1; i >= 0; i--) ctx.lineTo(R[i][0], R[i][1]);
  ctx.closePath();
}
function brush(ctx, pts, ws, color, i0, i1, extra) { if (pts.length < 2) return; brushPoly(ctx, pts, ws, i0, i1, extra); ctx.fillStyle = color; ctx.fill() }
const taper = (n, wMax, wMin = 0, pow = .6) => Array.from({ length: n }, (_, i) => wMin + (wMax - wMin) * Math.pow(Math.sin(Math.PI * i / (n - 1)), pow));
// 交叉处：上面那根先描一圈底色再描自己，下面那根就断开了
function over(ctx, pts, ws, i, span, ink, ground, dp) {
  const i0 = Math.max(0, i - span), i1 = Math.min(pts.length - 1, i + span);
  brush(ctx, pts, ws, ground, i0, i1, 1.4 * dp); brush(ctx, pts, ws, ink, i0, i1);
}
function normals(P) {
  return P.map((p, i) => { const a = P[Math.max(0, i - 1)], b = P[Math.min(P.length - 1, i + 1)]; let nx = -(b[1] - a[1]), ny = b[0] - a[0]; const m = Math.hypot(nx, ny) || 1; return [nx / m, ny / m] });
}
// 伴线：沿主线法向偏移，在 knotU 处收拢、往两端散开，缓慢起伏
function companions(ctx, P, dp, t, ink, knotU, k = [[-1, .46, .0], [1, .34, 1.7], [-1.9, .2, 3.1]], amount = 1, hole = null) {
  const N = normals(P), n = P.length;
  k.forEach(([s, al, ph]) => {
    ctx.beginPath();
    for (let i = 0; i < n; i++) {
      const u = i / (n - 1), spread = 11 * dp * smooth(0, .3, Math.abs(u - knotU)) * amount * (1 + .35 * Math.sin(TAU * (.07 * t + u * 1.3) + ph));
      const x = P[i][0] + N[i][0] * s * spread, y = P[i][1] + N[i][1] * s * spread;
      i ? ctx.lineTo(x, y) : ctx.moveTo(x, y);
    }
    const g = ctx.createLinearGradient(P[0][0], 0, P[n - 1][0], 0);
    g.addColorStop(0, rgba(ink, 0)); g.addColorStop(.18, rgba(ink, al));
    if (hole) { // 伴线在进结之前淡出，像纤维并进主线
      const X0 = P[0][0], span = (P[n - 1][0] - X0) || 1, f = x => Math.max(.19, Math.min(.81, (x - X0) / span));
      g.addColorStop(f(hole[0] - hole[2]), rgba(ink, al)); g.addColorStop(f(hole[0]), rgba(ink, 0));
      g.addColorStop(f(hole[1]), rgba(ink, 0)); g.addColorStop(f(hole[1] + hole[2]), rgba(ink, al));
    }
    g.addColorStop(.82, rgba(ink, al)); g.addColorStop(1, rgba(ink, 0));
    ctx.strokeStyle = g; ctx.lineWidth = .6 * dp; ctx.lineCap = "round"; ctx.stroke();
  });
}
// 流光：一段强调色沿主线走，按路径长度定位
function glint(ctx, P, ws, dp, pos, color, strength) {
  if (strength <= .01) return;
  const n = P.length, L = [0]; for (let i = 1; i < n; i++) L.push(L[i - 1] + Math.hypot(P[i][0] - P[i - 1][0], P[i][1] - P[i - 1][1]));
  const total = L[n - 1], c = pos * total, half = total * .09;
  for (let i = 1; i < n; i++) {
    const d = Math.abs(L[i] - c); if (d > half) continue;
    const a = strength * Math.pow(Math.cos(Math.PI / 2 * d / half), 2);
    brush(ctx, P, ws.map(w => w * 1.5 + .6 * dp), rgba(color, a), i - 1, i);
  }
}
function warpField(ctx, w, h, dp, px, alpha) {
  const g = ctx.createLinearGradient(0, 0, 0, h), c = rgba(WC.ink, alpha);
  g.addColorStop(0, rgba(WC.ink, 0)); g.addColorStop(.3, c); g.addColorStop(.7, c); g.addColorStop(1, rgba(WC.ink, 0));
  ctx.beginPath(); for (let x = 9 * dp; x < w; x += 18 * dp) { ctx.moveTo(x, 0); ctx.lineTo(x, h) }
  ctx.strokeStyle = g; ctx.lineWidth = 1 / px; ctx.stroke();
}
const glintPos = () => ((W.clock * .12) % 1.5) - .25;


/* 圆相：本次总流量。一笔写成的圆，粗的一段是下载、细的一段是上传；有新流量时一点光沿着圆走一圈。 */
const ENSO = { total: 0, last: 0, beat: 0, prev: 0, spin: 0, share: null };
function drawEnso(now) {
  const box = $("#enso"), cv = box?.firstElementChild; if (!cv) return;
  const on = s.conn === "on", dt = ENSO.last ? Math.min(.05, (now - ENSO.last) / 1000) : 0; ENSO.last = now;
  if (on) ENSO.total += (s.dl + s.ul) * dt; else ENSO.total = 0;
  const kb = ENSO.total + (on ? 18432 : 0); // 示例：连接前已有一段会话
  const [val, unit] = kb >= 1048576 ? [(kb / 1048576).toFixed(2), "GB"] : [(kb / 1024).toFixed(kb >= 102400 ? 0 : 1), "MB"];
  const nEl = $("#enso-n"), uEl = $("#enso-u"); if (nEl && nEl.textContent !== val) nEl.textContent = val; if (uEl) uEl.textContent = unit;
  const w = box.clientWidth, h = box.clientHeight, [ctx] = fitCanvas(cv, w, h), dp = 1 / .76, ink = WC.primary, live = WC.live;
  const c = [w / 2, h / 2], R = w / 2 - 5 * dp, share = s.dl / Math.max(1, s.dl + s.ul);
  ENSO.spin += dt; // 只用于极缓的呼吸，不整圈转动，保证"粗的是下载"始终可读
  const cyc = (now / 3200) % 1, gp = smooth(0, .75, cyc); ENSO.beat = cyc < .75 ? Math.sin(Math.PI * gp) * .85 : 0; ENSO.gpos = gp; // 每 3.2 秒一道光走过
  const a0 = -Math.PI / 2 - .2 + .035 * Math.sin(ENSO.spin * .5), sweep = TAU * .92, n = 180, P = [], ws = [];
  ENSO.share = ENSO.share == null ? share : ENSO.share + (share - ENSO.share) * Math.min(1, dt * 1.5);
  const sh = .12 + .76 * ENSO.share; // 份额映射到弧上，两段都留得出形
  for (let i = 0; i < n; i++) {
    const u = i / (n - 1), a = a0 + sweep * u, wob = 1 + .012 * Math.sin(u * 7 + 1.3) + .006 * Math.sin(u * 19); // 手写的微小起伏
    P.push([c[0] + R * wob * Math.cos(a), c[1] + R * wob * Math.sin(a)]);
    // 下载：起笔顿一下，饱满；到份额处一笔提起转成细线（上传）；收笔飞白
    const head = .55 + .45 * Math.min(1, u / .04), lift = 1 - smooth(sh - .035, sh + .02, u);
    const heavy = 3.1 * head * (.86 + .14 * Math.sin(Math.PI * Math.min(1, u / sh))), thin = .75;
    const tail = Math.pow(Math.min(1, (1 - u) / .14), .8);
    ws.push(dp * (thin + (heavy - thin) * lift) * (lift > .5 ? 1 : tail));
  }
  brush(ctx, P, ws, ink);
  if (on && ENSO.beat > .02) glint(ctx, P, ws, dp, ENSO.gpos, WC.dark ? live : lerpHex(live, "#ffffff", .2), ENSO.beat);
}

function drawStrands(now) {
  const box = $("#weave"), cv = box?.firstElementChild; if (!cv) return drawEnso(now);
  const w = box.clientWidth, h = box.clientHeight; if (!w || !h) return drawEnso(now);
  const [ctx, px] = fitCanvas(cv, w, h), dp = 1 / .76; // 画布在缩放 0.76 的屏幕里：1dp = 1/0.76 个单位
  ctx.lineCap = "round"; ctx.lineJoin = "round";
  const ink = WC.primary, ground = WC.ground, live = WC.live, cy = h / 2, t = W.clock;
  const ten = W.tension.val(now), rev = W.progress.val(now), x0 = w * .06, x1 = w * .94, n = 260;
  const r = Math.min(h * .24, 54 * dp) * ten * (1 + .025 * Math.sin(TAU * t / 10)) * (1 - .2 * W.pull), win = Math.min(.3, 2 * Math.min(h * .24, 54 * dp) / (x1 - x0));
  const base = cy + .62 * r; // 圈向上长，整体重心放回画布中间
  warpField(ctx, w, h, dp, px, .035);
  const P = [];
  for (let i = 0; i < n; i++) {
    const u = i / (n - 1); let x = x0 + (x1 - x0) * u;
    let y = base + 5 * dp * Math.sin(TAU * (u * .8 - .06 * t)) * Math.sin(Math.PI * u) * (1 - .8 * ten);
    const q = (u - (.5 - win / 2)) / win;
    if (q > 0 && q < 1) { const phi = TAU * q; x += r * Math.sin(phi); y += -r * (1 - Math.cos(phi)) * .7 }
    P.push([x, y]);
  }
  const m = Math.max(2, Math.round(n * Math.min(1, .02 + rev * 1.02)));
  const writing = rev > .001 && W.stage !== "idle" && rev < .995;
  const Lp = writing ? P.slice(0, m) : P;
  const ws = taper(Lp.length, 2.3 * dp, .25 * dp, .5);
  const xm = x0 + (x1 - x0) * .5, hw = (x1 - x0) * win / 2;
  if (Lp.length > 3) companions(ctx, Lp, dp, t, ink, .5, undefined, writing ? rev : 1, [xm - r * .85, xm + r * .85, w * .07]);
  brush(ctx, Lp, ws, ink);
  if (ten > .5 && Lp.length > n * .62) {
    let bj = 0, bd = 1e9;
    for (let i = Math.round(n * .3); i < n * .5; i++) for (let j = Math.round(n * .5); j < Math.min(Lp.length, n * .7); j++) { const dd = Math.hypot(Lp[i][0] - Lp[j][0], Lp[i][1] - Lp[j][1]); if (dd < bd) { bd = dd; bj = j } }
    if (bd < 3 * dp) over(ctx, Lp, ws, bj, 6, ink, ground, dp);
  }
  if (W.stage === "woven") glint(ctx, Lp, ws, dp, glintPos(), WC.dark ? live : lerpHex(live, "#ffffff", .25), W.liveB.val(now));
  drawEnso(now);
}

let raf = 0;
function drawWeave(now) {
  raf = 0;
  weaveStep(now);
  const home = s.tab === "connect" && !s.page;
  if (home) drawStrands(now);
  const moving = home && !reduce.matches;
  if (moving && !D.hidden) raf = requestAnimationFrame(drawWeave);
  else W.last = 0;
}
const startWeave = () => { if (!raf) raf = requestAnimationFrame(drawWeave) };

/* ---------- 分流页 ---------- */
function routingPage() {
  const by = k => s.rules.filter(r => r.to === k).length;
  const fan = (() => {
    const cols = [["var(--primary)", 1 / 6], ["var(--good)", .5], ["var(--coral)", 5 / 6]];
    let p = ""; cols.forEach(([c, fx], j) => { for (let i = 0; i < 9; i++) { const o = (i - 4) * 1.4; p += `<path d="M${200 + o} 0 C ${200 + o * 3} 60, ${fx * 400 + o * 2} 40, ${fx * 400} 112" stroke="${c}" stroke-opacity="${.25 + i * .05}"/>` } p += `<circle cx="${fx * 400}" cy="112" r="5" fill="${c}" class="d"/>` });
    return `<svg viewBox="0 0 400 118" preserveAspectRatio="none" aria-hidden="true">${p}</svg>`;
  })();
  const rules = s.rules.length ? `<div class="card rules">${s.rules.map((r, i) => `<button type="button" class="row" data-act="unrule" data-i="${i}"><span class="avatar" style="width:44px;height:44px;font-size:15px">${esc(r.app[0])}</span><span class="t"><b>${esc(r.app)}</b><small>${esc(r.pkg)}</small></span><span class="rule-tag ${r.to}">${tLabel(r.to)}</span>${ico("close", "chev")}</button>`).join("")}</div>` : "";
  return `<div class="pg"><div class="head"><h1>${T("分流", "Routing")}</h1>
      <button class="round" type="button" data-act="explain" aria-label="${T("路由解释", "Route explanation")}">${ico("eye")}</button>
      <button class="round" type="button" data-act="addrule" aria-label="${T("添加规则", "Add rule")}">${ico("plus")}</button></div>
    <button class="chip on preset" type="button" data-act="preset">${T(...PRESETS[s.preset])}${ico("down")}</button>
    <div class="card exit-card">${row("exitRoute", T("默认出口", "Default exit"), { act: "exit", sub: esc(exitName()) })}</div>
    <div class="fan">${fan}</div>
    <div class="buckets">
      <button class="bucket p" type="button" data-act="addrule" data-to="proxy">${ico("proxyArrow")}<span class="n">${by("proxy") ? by("proxy") : ico("plus")} ${T("代理", "Proxy")}</span></button>
      <button class="bucket" type="button" data-act="addrule" data-to="direct">${ico("direct")}<span class="n">${by("direct") ? by("direct") : ico("plus")} ${T("直连", "Direct")}</span></button>
      <button class="bucket b" type="button" data-act="addrule" data-to="block">${ico("block")}<span class="n">${by("block") ? by("block") : ico("plus")} ${T("阻止", "Block")}</span></button>
    </div>${rules}
    <div class="card add-rule"><button type="button" class="row" data-act="addrule">${ico("plus", "lead")}<span class="t"><b>${T("添加规则", "Add rule")}</b></span></button></div></div>`;
}
const tLabel = k => ({ proxy: T("代理", "Proxy"), direct: T("直连", "Direct"), block: T("阻止", "Block") }[k]);

/* ---------- 订阅页 ---------- */
const ago = t => { const m = Math.floor((Date.now() - t) / 60000); return m < 1 ? T("刚刚更新", "Updated just now") : T(`${m} 分钟前更新`, `Updated ${m} min ago`) };
function subsPage() {
  const list = s.subs.map((x, i) => ({ x, i })).filter(({ x }) => (s.source === "all" || (s.source === "remote") === x.remote) && T(x.zh, x.en).toLowerCase().includes(s.q.toLowerCase()));
  const orbit = `<svg class="orbit" viewBox="0 0 58 58" aria-hidden="true"><g><ellipse cx="29" cy="29" rx="25" ry="10"/><ellipse cx="29" cy="29" rx="25" ry="10" transform="rotate(60 29 29)"/><ellipse cx="29" cy="29" rx="25" ry="10" transform="rotate(-60 29 29)"/><circle class="n" cx="6" cy="31" r="2"/><circle class="c" cx="46" cy="22" r="2.2"/><circle class="n" cx="37" cy="48" r="1.8"/><circle class="c" cx="18" cy="12" r="1.6"/></g></svg>`;
  return `<div class="pg"><div class="head"><h1>${T("订阅", "Subscriptions")}</h1><button class="round fill" type="button" data-act="addsub" aria-label="${T("添加订阅", "Add subscription")}">${ico("plus")}</button></div>
    <button class="chip" type="button" data-act="newnode">${T("新建节点", "New node")}</button>
    <p class="count">${T(`${s.subs.length} 个订阅 · 共 ${totalNodes()} 个节点`, `${s.subs.length} subscription${s.subs.length > 1 ? "s" : ""} · ${totalNodes()} nodes total`)}</p>
    <label class="search">${ico("search")}<input id="subq" type="search" value="${esc(s.q)}" placeholder="${T("搜索订阅名称", "Search subscription names")}" aria-label="${T("搜索订阅名称", "Search subscription names")}"></label>
    <div class="chips" role="group">${[["all", "全部来源", "All sources"], ["remote", "远程来源", "Remote"], ["local", "本地来源", "Local"]].map(([k, z, e]) => `<button type="button" class="chip ${s.source === k ? "on" : ""}" data-act="source" data-k="${k}" aria-pressed="${s.source === k}">${T(z, e)}</button>`).join("")}</div>
    ${list.map(({ x, i }) => `<div class="card sub-card">${row(x.remote ? "cloud" : "file", esc(T(x.zh, x.en)), { act: "subnodes", attr: `data-i="${i}"`, sub: `${T(`${x.nodes.length} 个节点`, `${x.nodes.length} nodes`)} · ${ago(x.updated)}`, end: orbit })}</div>`).join("") || `<p class="note">${T("没有匹配的订阅", "No matching subscriptions")}</p>`}
    <p class="label">${T("添加方式", "Add from")}</p>
    <div class="adds"><button class="tile-btn" type="button" data-act="addsub">${ico("link")}${T("链接", "Link")}</button><button class="tile-btn" type="button" data-act="nofile">${ico("qr")}${T("二维码", "QR code")}</button><button class="tile-btn" type="button" data-act="nofile">${ico("file")}${T("文件", "File")}</button></div>
    <div class="card more-list">${row("swap", T("从其他客户端迁移", "Migrate from another client"), { act: "migrate", tone: "good" })}${row("wifi", T("订阅互传", "Transfer subscriptions"), { act: "transfer", tone: "good" })}</div></div>`;
}

/* ---------- 设置页 ---------- */
const CATS = [["more", "tune", "连接进阶", "More connection options"], ["routing", "route", "路由与规则", "Routing & rules"], ["protect", "shield", "安全保护", "Protection"],
  ["diag", "pulse", "诊断", "Diagnostics"], ["look", "palette", "外观与语言", "Appearance & language"], ["data", "data", "数据管理", "Data management"], ["help", "help", "帮助", "Help"]];
const ART = {
  dns: `<svg viewBox="0 0 58 58"><circle cx="29" cy="29" r="24"/><ellipse cx="29" cy="29" rx="11" ry="24"/><path d="M5 29h48M9 17h40M9 41h40"/><circle cx="40" cy="15" r="2.5" fill="var(--coral)" stroke="none"/></svg>`,
  strat: `<svg viewBox="0 0 58 58">${Array.from({ length: 9 }, (_, i) => `<path d="M4 ${8 + i * 5.2}C26 ${8 + i * 5.2} 30 29 54 29"/>`).join("")}<circle cx="52" cy="29" r="2.5" fill="var(--ink)" stroke="none"/></svg>`,
  share: `<svg viewBox="0 0 58 58"><path d="M10 24a27 27 0 0 1 38 0M16 31a18 18 0 0 1 26 0M22 38a9 9 0 0 1 14 0"/><circle cx="29" cy="44" r="2.4" fill="var(--ink)" stroke="none"/></svg>`,
  upd: `<svg viewBox="0 0 58 58">${Array.from({ length: 30 }, (_, i) => { const a = i / 30 * Math.PI * 2; return `<path d="M${29 + Math.cos(a) * 17} ${29 + Math.sin(a) * 17}L${29 + Math.cos(a) * 24} ${29 + Math.sin(a) * 24}"/>` }).join("")}<rect x="24" y="22" width="3.5" height="14" rx="1" fill="var(--ink)" stroke="none"/><rect x="30.5" y="22" width="3.5" height="14" rx="1" fill="var(--ink)" stroke="none"/></svg>`,
};
function settingsPage() {
  const cats = CATS.map(([k, i, z, e]) => `<button type="button" data-act="cat" data-k="${k}" aria-pressed="${s.cat === k}" aria-label="${T(z, e)}" title="${T(z, e)}" class="${k === "routing" ? "dot" : ""}">${ico(i)}</button>`).join("");
  return `<div class="pg"><div class="head set-head"><h1>${T("设置", "Settings")}</h1><label class="search">${ico("search")}<input id="setq" type="search" placeholder="${T("搜索设置", "Search settings")}" aria-label="${T("搜索设置", "Search settings")}"></label></div>
    <div class="cats" role="group">${cats}</div><div id="catbody">${catBody()}</div></div>`;
}
const off = () => T("未开启", "Off"), on_ = () => T("已开启", "On");
const open = (icon, title, k, end) => row(icon, title, { plain: !!icon, cls: icon ? "plain" : "", act: "m-open", attr: `data-k="${k}"`, end });
const page = (icon, title, k) => row(icon, title, { plain: !!icon, cls: icon ? "plain" : "", act: "m-page", attr: `data-k="${k}"` });
function catBody() {
  switch (s.cat) {
    case "more": return `<div class="quad">
        <div class="quad-i"><button type="button" data-act="m-open" data-k="dns"><b>DNS</b><small>${M.labels.dns()}</small>${ART.dns}</button></div>
        <div class="quad-i"><button type="button" data-act="m-open" data-k="strategy"><b>${T("自动节点策略", "Automatic node strategy")}</b><small>${M.labels.strategy()}</small>${ART.strat}</button></div>
        <div class="quad-i"><button type="button" data-act="m-open" data-k="share"><b>Weave Share</b><small>${s.set.share ? on_() : off()}</small>${ART.share}</button></div>
        <div class="quad-i"><button type="button" data-act="m-open" data-k="upd"><b>${T("自动更新订阅", "Auto-update subscriptions")}</b><small>${M.labels.upd()}</small>${ART.upd}</button></div></div>
      <div class="card">${row("globe", "IPv4 / IPv6", { plain: true, cls: "plain", act: "m-open", attr: 'data-k="ip"', end: M.labels.ip() })}${row("sort", T("策略组范围", "Strategy group scope"), { plain: true, cls: "plain", act: "m-open", attr: 'data-k="scope"', end: M.labels.scope() })}
        ${row("server", T("引导 DNS", "Bootstrap DNS"), { plain: true, cls: "plain", act: "m-open", attr: 'data-k="boot"', sub: M.labels.boot() })}
        ${toggleRow("grid", T("直连应用绕过 VPN", "Direct apps bypass the VPN"), "bypass")}${toggleRow("globe", T("系统 HTTP 代理", "System HTTP proxy"), "http")}</div>
      <div class="card">${row("bell", T("连接通知", "Connection notification"), { plain: true, act: s.set.notify ? "m-nosys" : "m-open", attr: 'data-k="notify"', sub: M.labels.notify(), end: s.set.notify ? T("管理通知", "Manage notifications") : "" })}</div>`;
    case "routing": return `<p class="label">${T("高级路由", "Advanced routing")}</p><div class="card">${open("tune", T("路由方案", "Routing presets"), "presets")}${toggleRow("arrows", T("国内智能直连", "Mainland smart direct"), "smart")}${page("globe", T("网络场景", "Network scenes"), "scenes")}${open("sort", T("本地域名 / IP 规则", "Local domain / IP rules"), "local")}${page("cloud", T("远程规则集", "Remote rule sets"), "remote")}${page("route", T("自定义策略组与链式代理", "Custom groups & proxy chains"), "groups")}${open("shield", T("离线策略包", "Offline policy packs"), "offline")}</div>`;
    case "protect": return `<div class="card">${row(null, T("网络与隐私检测", "Network & privacy checks"), { act: "checks" })}${open(null, T("连接守护", "Connection guard"), "guard")}${open(null, T("安全与隐私", "Security & privacy"), "privacy")}${toggleRow(null, T("阻止 UDP STUN", "Block UDP STUN"), "stun")}</div>`;
    case "diag": return `<div class="card">${row(null, T("实时连接", "Live connections"), { act: "live" })}${row(null, T("内核日志", "Core log"), { act: "log" })}${row(null, T("恢复中心", "Recovery center"), { act: "recovery" })}${open(null, T("Tasker 连接状态", "Tasker connection status"), "tasker")}</div>`;
    case "look": return `<div class="pals">${Object.entries(PAL).map(([k, p]) => `<button type="button" class="pal" data-act="pal" data-k="${k}" aria-pressed="${s.palette === k}" style="--pal-ink:${p.dark ? "#ECEEF1" : (p.l.ink)};${p.dark ? "background:#17181C" : `background:${p.l.paper}`}"><img src="art/${p.art}.jpg" alt="" width="446" height="166"><b>${T(p.zh, p.en)}</b>${s.palette === k ? ico("check") : ""}</button>`).join("")}</div>
      <div class="card">${row("swap", T("交换配色", "Exchange appearance"), { plain: true, cls: "plain", act: "m-open", attr: 'data-k="exchange"' })}${row("globe", T("语言", "Language"), { plain: true, cls: "plain", act: "langs", end: s.langFollow ? T("跟随系统", "Follow system") + " · " + (s.lang === "zh" ? "简体中文" : "English") : s.lang === "zh" ? "简体中文" : "English" })}${row("spark", T("跟随系统外观", "Match system"), { plain: true, cls: "plain", act: "match", attr: `role="switch" aria-checked="${s.match}"`, tail: sw(s.match) })}</div>`;
    case "data": return `<div class="card">${page(null, T("订阅用量", "Subscription usage"), "usage")}${page(null, T("备份与恢复", "Backup & restore"), "backup")}${row(null, T("订阅互传", "Transfer subscriptions"), { act: "transfer" })}</div>`;
    case "help": return `<div class="card">${page(null, T("新手引导", "Quick start guide"), "onboard")}${toggleRow(null, T("减弱引导动画", "Reduce guide motion"), "reduceGuide")}${open(null, T("使用指南", "User guide"), "guide")}${open(null, T("应用更新", "App updates"), "update")}
      ${open(null, T("开源许可与第三方组件", "Open-source licenses and third-party components"), "licenses", "Weave 0.5.4")}${open(null, T("VPN 数据路径说明", "VPN data path"), "datapath")}
      <a class="row" href="https://github.com/sundaysebasidian-byte/weave-client" target="_blank" rel="noopener">${ico("github", "lead")}<span class="t"><b>GitHub</b><small>${T("查看项目仓库，欢迎点 Star 支持", "View the repository; a Star helps")}</small></span>${ico("chev", "chev")}</a></div>`;
  }
  return "";
}

/* ---------- 子页面：检测、日志、实时连接 ---------- */
const AREAS = [["policy", "本地策略", "Local policy"], ["ip", "IP 出口", "IP egress"], ["browser", "浏览器", "Browser"], ["sites", "站点", "Sites"], ["dns", "DNS", "DNS"]];
function checkResult(k) {
  const n = curNode(), on = s.conn === "on";
  return {
    policy: s.toggles.stun ? [T("已复核", "Reviewed"), "ok"] : [T("1 项需复核", "1 to review"), "warn"],
    ip: on ? [T(`出口 203.0.113.${n ? 40 + NODES.indexOf(NODES.find(x => x.name === n.name)) : 44} · 与出口一致`, `Exit 203.0.113.${n ? 40 + NODES.findIndex(x => x.name === n.name) : 44} · matches the exit`), "ok"] : [T("未连接：显示的是本机网络", "Not connected: shows this network"), "warn"],
    browser: s.toggles.stun ? [T("WebRTC 未暴露本机地址", "WebRTC does not expose local addresses"), "ok"] : [T("WebRTC 可能暴露本机地址", "WebRTC may expose local addresses"), "warn"],
    sites: on ? [T("6/6 可达 · 中位 182 ms", "6/6 reachable · median 182 ms"), "ok"] : [T("6/6 可达 · 直连", "6/6 reachable · direct"), "ok"],
    dns: [T("12 次查询 · 无异常", "12 lookups · no anomalies"), "ok"],
  }[k];
}
function checksPage() {
  const c = s.checks || { tab: "overview", state: {} }; s.checks = c;
  const done = AREAS.filter(([k]) => c.state[k] && c.state[k] !== "run").length;
  const running = AREAS.some(([k]) => c.state[k] === "run");
  const tabs = [["overview", "概览", "Overview"], ["history", "连接历史", "Link history"], ["policy", "本地策略", "Local policy"], ["ipx", "IP 出口", "IP egress"]].map(([k, z, e]) => `<button type="button" role="tab" data-act="ctab" data-k="${k}" aria-selected="${c.tab === k}">${T(z, e)}</button>`).join("");
  let body = "";
  if (c.tab === "overview") {
    body = `<button class="primary" type="button" data-act="runcheck" ${running ? 'aria-disabled="true"' : ""}>${running ? `<span class="spin" style="border-top-color:var(--on-primary)"></span>` : ico("pulse")}${T("运行完整检测", "Run full check")}</button>
      <div class="card ev" style="margin-top:14px"><span class="big">${done}/5</span><span class="sub" style="flex:none">${T(`5 项中有 ${done} 项已有最新结果`, `${done} of 5 areas have current results`)}</span><span class="bar2" style="--p:${done * 20}%"><i></i></span></div>
      <div class="card">${AREAS.map(([k, z, e]) => { const st = c.state[k]; const r = st && st !== "run" ? checkResult(k) : null;
        return row(null, T(z, e), { act: k === "policy" ? "ctab" : "", attr: k === "policy" ? 'data-k="policy"' : "", sub: st === "run" ? `<span class="res run">${T("检测中…", "Checking…")}</span>` : r ? `<span class="res ${r[1]}">${r[0]}</span>` : T("未检测", "Not tested"), tail: st === "run" ? '<span class="spin"></span>' : k === "policy" ? ico("chev", "chev") : "" }) }).join("")}</div>
      <div class="card">${row(null, T("预览脱敏摘要", "Preview redacted summary"), { act: "redacted" })}${row(null, T("检测会联系哪些服务", "What the check contacts"), { act: "contacts" })}</div>`;
  } else if (c.tab === "history") {
    body = s.history.length ? `<div class="card">${s.history.map(h => row(null, h.time, { sub: `${esc(h.exit)} · ${h.ok}/5`, tail: "" })).join("")}</div>` : `<p class="note">${T("运行一次完整检测后，这里会列出每次的结果。", "Results appear here after you run a full check.")}</p>`;
  } else if (c.tab === "ipx") {
    const r = c.state.ip && c.state.ip !== "run" ? checkResult("ip") : null;
    body = `<div class="card">${row(null, T("IP 出口", "IP egress"), { sub: r ? `<span class="res ${r[1]}">${r[0]}</span>` : T("未检测", "Not tested"), tail: "" })}</div>`;
  } else {
    body = `<div class="card">${toggleRow("shield", T("阻止 UDP STUN", "Block UDP STUN"), "stun", T("避免浏览器通过 WebRTC 暴露本机地址", "Keeps WebRTC from exposing local addresses"))}</div>`;
  }
  return `<div class="pg"><div class="head" style="min-height:60px"><button class="back" type="button" data-act="pageback" aria-label="${T("返回", "Back")}">${ico("back")}</button><h1 style="font:600 22px var(--sans)">${T("网络与隐私检测", "Network & privacy checks")}</h1></div>
    <div class="tabs" role="tablist">${tabs}</div>${body}</div>`;
}
const HOSTS = [["Chrome", "www.example.com:443", "proxy"], ["YouTube", "video.example.net:443", "proxy"], ["Maps", "maps.example.cn:443", "direct"], ["Gmail", "mail.example.com:443", "proxy"], ["Photos", "upload.example.org:443", "proxy"], ["Clock", "time.example.cn:123", "direct"]];
function livePage() {
  const body = s.conn === "on" ? `<div class="card">${HOSTS.map(([a, h, to], i) => row(null, esc(h), { sub: `${a} · ${tLabel(to)}${to === "proxy" ? " · " + esc(exitName()) : ""}`, tail: `<span class="end lat">${(((i * 37 + (Date.now() / 1000 | 0)) % 90) / 10 + .4).toFixed(1)} MB</span>`, act: "" })).join("")}</div>`
    : `<p class="note">${T("连接后可查看实时连接。", "Connect to view live connections.")}</p>`;
  return `<div class="pg"><div class="head" style="min-height:60px"><button class="back" type="button" data-act="pageback" aria-label="${T("返回", "Back")}">${ico("back")}</button><h1 style="font:600 22px var(--sans)">${T("实时连接", "Live connections")}</h1></div>${body}</div>`;
}
function logPage() {
  const lines = s.conn === "on" ? [["info", `[TUN] started, stack mixed`], ["info", `[DNS] bootstrap ready`], ["info", `[Rule] example.com → ${s.mode === "direct" ? "DIRECT" : esc(exitName())}`], ["debug", `[TCP] ***.***.***.***:51022 → video.example.net:443`], ["warning", `[UDP] STUN ${s.toggles.stun ? "blocked" : "allowed"}`], ["info", `[Rule] maps.example.cn → DIRECT (GEOSITE,cn)`]]
    .map(([l, m]) => `<span class="lv">${l.padEnd(7)}</span> ${l === "warning" ? `<span class="w">${m}</span>` : m}`).join("\n") : null;
  return `<div class="pg"><div class="head" style="min-height:60px"><button class="back" type="button" data-act="pageback" aria-label="${T("返回", "Back")}">${ico("back")}</button><h1 style="font:600 22px var(--sans)">${T("内核日志", "Core log")}</h1></div>
    <p class="sub" style="margin:0 4px 12px">${T("只在内存中保留最近 500 行；关闭后清除", "Keeps the last 500 lines in memory only; cleared on close")}</p>
    <div class="chips" style="margin-top:0">${["debug", "info", "warning", "error"].map(l => `<span class="chip ${l === "info" ? "on" : ""}">${l}</span>`).join("")}</div>
    <div class="card">${lines ? `<div class="log">${lines}</div>` : `<p class="note">${T("无法读取内核日志；请确认 VPN 已连接。", "Can’t read the core log. Make sure the VPN is connected.")}</p>`}</div></div>`;
}

/* ---------- 渲染 ---------- */
const TABS = [["connect", "home", "连接", "Connect"], ["routing", "route", "分流", "Routing"], ["subscriptions", "layers", "订阅", "Subscriptions"], ["settings", "tune", "设置", "Settings"]];
function render(focus, keep = true) {
  const top = screen.scrollTop;
  themeVars();
  root.lang = s.lang === "zh" ? "zh-CN" : "en";
  D.title = T("Weave · 在线体验", "Weave · Live demo");
  $("#disclosure").textContent = T("示例数据，不会联网", "Sample data, offline");
  $("#lang").textContent = s.lang === "zh" ? "English" : "中文";
  $("#reset").textContent = T("重置", "Reset");
  device.dataset.tab = s.page ? "page" : s.tab;
  device.classList.toggle("on", s.conn === "on");
  const html = PAGES[s.page] ? PAGES[s.page]() : s.page === "checks" ? checksPage() : s.page === "live" ? livePage() : s.page === "log" ? logPage()
    : s.tab === "connect" ? connectPage() : s.tab === "routing" ? routingPage() : s.tab === "subscriptions" ? subsPage() : settingsPage();
  screen.innerHTML = html;
  if (keep) screen.scrollTop = top;
  nodebar.innerHTML = s.tab === "connect" && !s.page ? nodebarHTML() : "";
  dock.hidden = !!s.page;
  dock.innerHTML = TABS.map(([k, i, z, e]) => `<button type="button" data-act="tab" data-k="${k}" ${s.tab === k ? 'aria-current="page"' : ""}>${ico(i)}<span>${T(z, e)}</span></button>`).join("");
  dock.setAttribute("aria-label", T("Weave 导航", "Weave navigation"));
  if (s.tab === "connect" && !s.page) startWeave();
  if (focus) screen.focus({ preventScroll: true });
}
function refreshConnect() {
  if (s.tab !== "connect" || s.page) { if (s.page === "live" || s.page === "log") render(); return }
  const [h, d, tone] = heroText();
  const st = $("#h-state"), hero = $("#h-hero");
  if (st) { st.className = "state " + (tone === "progress" ? "progress" : tone === "ok" ? "ok" : ""); st.lastElementChild.textContent = d }
  if (hero && hero.textContent !== h) hero.innerHTML = `<span>${h}</span>`;
  const m = $("#metrics"); if (m) m.innerHTML = metricsHTML();
  const rl = $(".route-line"); if (rl) rl.textContent = `${exitName()} · ${T(...MODES[s.mode])}`;
  nodebar.innerHTML = nodebarHTML(); startWeave();
  device.classList.toggle("on", s.conn === "on");
}

/* ---------- 路由（浏览器地址） ---------- */
const frag = () => "#" + (s.page || (s.tab === "settings" && s.cat !== "more" ? "settings/" + s.cat : s.tab));
function go(tab, page = null, push = true) {
  s.tab = tab; s.page = page;
  if (push && location.hash !== frag()) { history.pushState(null, "", frag()); depth++ }
  render(true, false);
}
function readHash() {
  const [a, b] = location.hash.slice(1).split("/");
  if (["checks", "live", "log"].includes(a) || PAGES[a]) { s.page = a; return }
  s.page = null;
  if (TABS.some(t => t[0] === a)) s.tab = a;
  else if (!a) s.tab = "connect";
  if (a === "settings") s.cat = CATS.some(c => c[0] === b) ? b : "more";
}

/* ---------- 弹层 ---------- */
let lastFocus = null, layerClose = null, depth = 0;
function openLayer(html, { dial = false, onClose } = {}) {
  lastFocus = D.activeElement; layerClose = onClose || null;
  layer.innerHTML = html; layer.hidden = false; layer.classList.toggle("dim-low", dial);
  layer.setAttribute("role", "dialog"); layer.setAttribute("aria-modal", "true");
  const h = layer.querySelector("h2, .dial-name"); if (h) { h.id = "dlg-title"; layer.setAttribute("aria-labelledby", "dlg-title") }
  (layer.querySelector("[data-autofocus]") || layer.querySelector("button, input"))?.focus();
}
function closeLayer() {
  if (layer.hidden) return;
  layer.hidden = true; layer.innerHTML = ""; const f = layerClose; layerClose = null; f?.();
  if (lastFocus && D.contains(lastFocus)) lastFocus.focus(); else screen.focus();
}
const dlg = (title, body, acts, lead = "") => `<div class="dlg">${title ? `<h2>${title}</h2>` : ""}${lead ? `<p class="dlg-lead">${lead}</p>` : ""}<div class="body">${body}</div><div class="acts">${acts ?? `<button type="button" data-act="close">${T("关闭", "Close")}</button>`}</div></div>`;
let toastTimer = 0;
function toast(msg) { toastEl.textContent = msg; toastEl.classList.add("show"); clearTimeout(toastTimer); toastTimer = setTimeout(() => toastEl.classList.remove("show"), 2200) }

function actionsDialog() {
  const live = s.conn === "on";
  openLayer(dlg(T("连接操作", "Connection actions"),
    row("exitRoute", T("更换出口", "Change exit"), { act: "exit" }) + row("shield", T("网络与隐私检测", "Network & privacy checks"), { act: "checks" }) +
    row("arrows", T("实时连接", "Live connections"), { act: "live", sub: live ? "" : T("连接后可查看实时连接。", "Connect to view live connections."), attr: live ? "" : 'aria-disabled="true"' }) +
    row("tune", T("内核日志", "Core log"), { act: "log" }) + row("restore", T("恢复中心", "Recovery center"), { act: "recovery" })));
}
function exitDialog(q = "", favOnly = false) {
  const sub = s.subs[s.node?.sub ?? 0];
  const nodes = sub.nodes.map((n, i) => ({ n, i })).filter(({ n }) => n.name.toLowerCase().includes(q.toLowerCase()) && (!favOnly || s.fav.has(n.name)));
  const lat = n => !s.tested ? `<span class="sub">${T("未测速", "Not tested")}</span>` : `<span class="lat ${n.ms < 100 ? "g" : n.ms > 180 ? "w" : ""}">${n.ms} ms</span>`;
  const list = nodes.map(({ n, i }) => {
    const sel = !s.auto && s.node?.i === i && s.subs[s.node.sub] === sub;
    return `<div class="row" style="padding-left:6px"><button type="button" class="back" data-act="fav" data-name="${esc(n.name)}" aria-pressed="${s.fav.has(n.name)}" aria-label="${T("收藏节点", "Favorite node")}">${ico("star", "star" + (s.fav.has(n.name) ? " on" : ""))}</button>
      <button type="button" class="t" style="text-align:left" data-act="pick" data-i="${i}"><b>${esc(n.name)}</b><small><span class="proto">${n.proto}</span>${lat(n)}</small></button><span class="radio ${sel ? "on" : ""}" aria-hidden="true"></span></div>`;
  }).join("");
  openLayer(dlg(T("默认出口", "Default exit"),
    `<label class="search" style="margin:0 2px 4px">${ico("search")}<input id="nodeq" value="${esc(q)}" placeholder="${T("搜索节点", "Search nodes")}" aria-label="${T("搜索节点", "Search nodes")}"></label>
     <div class="chips" style="margin:10px 2px 2px"><button type="button" class="chip ${favOnly ? "on" : ""}" data-act="favonly" aria-pressed="${favOnly}">${ico("star")}${T("仅看收藏", "Favorites only")}</button></div>
     <p class="sec">${T("出口", "Exit")}</p>
     <button type="button" class="row" data-act="pickauto">${ico("spark", "lead")}<span class="t"><b>${T("自动选择", "Automatic")}</b><small>${T(`从 ${sub.nodes.length} 个节点中自动选择`, `Choose automatically from ${sub.nodes.length} nodes`)}</small></span><span class="radio ${s.auto ? "on" : ""}"></span></button>
     <p class="sec" style="display:flex;justify-content:space-between;align-items:center">${T("手动选择节点", "Choose nodes manually")}<button type="button" class="chip" style="height:32px;font-size:13.5px" data-act="testlat">${ico("pulse")}${T("测速", "Test")}</button></p>${list || `<p class="note">${T("没有匹配的节点", "No matching nodes")}</p>`}`,
    `${s.subs.length > 1 ? `<button type="button" data-act="chgsub">${T("更换订阅", "Change subscription")}</button>` : ""}<button type="button" data-act="close">${T("取消", "Cancel")}</button>`, esc(T(sub.zh, sub.en))));
  layer.dataset.q = q; layer.dataset.fav = favOnly ? "1" : "";
  const inp = $("#nodeq", layer); if (q) { inp.focus(); inp.setSelectionRange(q.length, q.length) }
}
function modeDial() {
  const ang = { global: 180, rule: 90, direct: 0 }[s.mode];
  const pt = a => [118 + Math.cos(a * Math.PI / 180) * 92, 112 - Math.sin(a * Math.PI / 180) * 92];
  const [kx, ky] = pt(ang);
  let ticks = ""; for (let a = 4; a < 180; a += 6) { const [x1, y1] = [118 + Math.cos(a * Math.PI / 180) * 74, 112 - Math.sin(a * Math.PI / 180) * 74], [x2, y2] = [118 + Math.cos(a * Math.PI / 180) * 79, 112 - Math.sin(a * Math.PI / 180) * 79]; ticks += `<path class="tick" d="M${x1} ${y1}L${x2} ${y2}"/>` }
  const arcFrom = Math.min(ang + 16, 180), arcTo = Math.max(ang - 16, 0), [ax, ay] = pt(arcFrom), [bx, by] = pt(arcTo);
  openLayer(`<div class="dial"><svg viewBox="0 0 236 130" aria-hidden="true"><path class="track" d="M26 112A92 92 0 0 1 210 112"/>${ticks}<path class="arm" d="M${ax} ${ay}A92 92 0 0 1 ${bx} ${by}"/><circle class="knob" cx="${kx}" cy="${ky}" r="4"/></svg>
    <div class="dial-opts">${[["global", 9, 112], ["rule", 50, 14], ["direct", 91, 112]].map(([k, x, y]) => `<button type="button" data-act="setmode" data-k="${k}" aria-pressed="${s.mode === k}" style="left:${x}%;top:${y}px;transform:translateX(-50%)">${T(...MODES[k])}</button>`).join("")}</div>
    <p class="dial-name">${T(...MODES[s.mode])}</p></div>`, { dial: true });
  layer.setAttribute("aria-label", T("运行模式", "Routing mode"));
}
function addRuleDialog(to = "proxy", q = "") {
  const apps = APPS.filter(([n, p]) => (n + p).toLowerCase().includes(q.toLowerCase()));
  openLayer(dlg(T("选择应用", "Choose app"),
    `<div class="chips" style="margin:0 2px 10px" role="group">${["proxy", "direct", "block"].map(k => `<button type="button" class="chip ${to === k ? "on" : ""}" data-act="ruleto" data-k="${k}" aria-pressed="${to === k}">${tLabel(k)}</button>`).join("")}</div>
     <label class="search" style="margin:0 2px 6px">${ico("search")}<input id="appq" value="${esc(q)}" placeholder="${T("搜索应用或包名", "Search app or package")}" aria-label="${T("搜索应用或包名", "Search app or package")}"></label>
     ${apps.map(([n, p]) => { const has = s.rules.find(r => r.pkg === p);
       return `<div class="row"><span class="avatar" style="width:44px;height:44px;font-size:15px">${n[0]}</span><span class="t"><b>${n}</b><small>${p}</small></span>${has ? `<span class="rule-tag ${has.to}">${tLabel(has.to)}</span>` : `<button type="button" class="round" style="width:44px;height:44px;box-shadow:none;background:var(--sv)" data-act="addapp" data-n="${n}" data-p="${p}" aria-label="${T("添加", "Add")} ${n}">${ico("plus")}</button>`}</div>` }).join("")}`));
  layer.dataset.to = to;
  const inp = $("#appq", layer); if (q) { inp.focus(); inp.setSelectionRange(q.length, q.length) }
}
function explainDialog(res = "") {
  openLayer(dlg(T("路由解释", "Route explanation"),
    `<label class="search" style="margin:4px 2px">${T("域名", "Domain")}<input id="exdom" value="example.com" aria-label="${T("域名", "Domain")}"></label>
     <label class="search" style="margin:10px 2px">${T("端口", "Port")}<input id="export" value="443" inputmode="numeric" aria-label="${T("端口", "Port")}"></label>
     <div class="chips" style="margin:10px 2px">${T("协议", "Protocol")}&nbsp;${["TCP", "UDP"].map(p => `<button type="button" class="chip ${p === "TCP" ? "on" : ""}" data-act="proto" aria-pressed="${p === "TCP"}">${p}</button>`).join("")}</div>
     <button class="primary" type="button" data-act="doexplain" style="margin:6px 0 10px">${T("解释这条连接", "Explain this connection")}</button><div id="exres">${res}</div>`,
    `<button type="button" data-act="close">${T("完成", "Done")}</button>`, T("只模拟本机规则，不执行网络请求", "Simulates local rules only; no network request is made")));
}
function explain(dom) {
  dom = dom.trim().toLowerCase() || "example.com";
  let hit, to;
  if (s.mode === "global") { hit = T("全局模式", "Global mode"); to = "proxy" }
  else if (s.mode === "direct") { hit = T("直连模式", "Direct mode"); to = "direct" }
  else if (s.preset === 1) { hit = "MATCH"; to = "proxy" }
  else if (/\.cn$|(^|\.)(baidu|qq|bilibili|taobao|163|weibo)\.com$/.test(dom)) { hit = "GEOSITE,cn"; to = "direct" }
  else { hit = "MATCH"; to = "proxy" }
  return `<div class="card" style="margin:0 2px 4px;padding:16px 18px;display:grid;gap:6px"><span class="sub">${T("命中规则", "Matched rule")}</span><b style="font:600 16px var(--mono)">${esc(hit)}</b>
    <span style="font-size:16px">${esc(dom)} → <span class="rule-tag ${to}">${tLabel(to)}</span>${to === "proxy" ? " · " + esc(exitName()) : ""}</span></div>`;
}

/* ---------- 连接模拟 ---------- */
let connTimer = 0, tick = 0;
function power() {
  if (s.conn === "off") {
    if (s.mode !== "direct" && !s.auto && !curNode()) { exitDialog(); return }
    s.conn = "connecting"; s.verified = false; refreshConnect();
    connTimer = setTimeout(() => { s.conn = "on"; s.since = Date.now(); s.dl = 820; s.ul = 96; s.lat = (s.auto ? bestNode() : curNode() || { ms: 18 }).ms; refreshConnect(); startTick() }, reduce.matches ? 200 : 1500);
  } else { clearTimeout(connTimer); stopTick(); s.conn = "off"; s.verified = false; refreshConnect() }
}
function startTick() {
  stopTick();
  tick = setInterval(() => {
    if (s.conn !== "on") return stopTick();
    s.dl = Math.max(60, Math.min(24000, s.dl * (.7 + Math.random() * .7) + Math.random() * 900));
    s.ul = Math.max(8, Math.min(3000, s.ul * (.7 + Math.random() * .6) + Math.random() * 80));
    const base = (s.mode === "direct" ? { ms: 18 } : s.auto ? bestNode() : curNode() || { ms: 50 }).ms;
    s.lat = Math.max(8, Math.round(base + (Math.random() - .5) * base * .25));
    if (s.tab === "connect" && !s.page) { const m = $("#metrics"); if (m) m.innerHTML = metricsHTML() }
    else if (s.page === "live") render();
  }, 1000);
}
const stopTick = () => { clearInterval(tick); tick = 0 };
function runChecks() {
  const c = s.checks; if (AREAS.some(([k]) => c.state[k] === "run")) return;
  c.state = {}; AREAS.forEach(([k]) => c.state[k] = "run"); render();
  AREAS.forEach(([k], i) => setTimeout(() => {
    c.state[k] = "done";
    if (i === AREAS.length - 1) {
      const ok = AREAS.filter(([x]) => checkResult(x)[1] === "ok").length;
      s.history.unshift({ time: new Date().toLocaleTimeString(s.lang === "zh" ? "zh-CN" : "en-US", { hour: "2-digit", minute: "2-digit" }), exit: s.conn === "on" ? exitName() : T("未连接", "Disconnected"), ok });
      if (s.conn === "on" && checkResult("ip")[1] === "ok") s.verified = true;
    }
    if (s.page === "checks") render();
  }, (reduce.matches ? 60 : 650) * (i + 1)));
}

/* ---------- 事件 ---------- */
const ACT = {
  tab: e => { closeLayer(); if (s.tab === e.dataset.k && !s.page) { screen.scrollTo({ top: 0, behavior: "smooth" }); return } go(e.dataset.k) },
  power, actions: actionsDialog,
  exit: () => { closeLayer(); exitDialog() },
  mode: modeDial,
  setmode: e => { const k = e.dataset.k; if (k === s.mode) return closeLayer(); s.mode = k; if (k === "direct" && s.conn !== "off") s.lat = 18; closeLayer(); modeDial(); refreshConnect(); setTimeout(closeLayer, reduce.matches ? 0 : 650) },
  checks: () => { closeLayer(); s.checks ??= { tab: "overview", state: {} }; s.checks.tab = "overview"; go(s.tab, "checks") },
  live: e => { if (e.getAttribute("aria-disabled") === "true") return; closeLayer(); go(s.tab, "live") },
  log: () => { closeLayer(); go(s.tab, "log") },
  recovery: () => { closeLayer(); openLayer(dlg(T("恢复中心", "Recovery center"), `<p class="note">${T("没有启动成功的记录。", "No successful start recorded.")}<br>${T("连续失败：0 次", "Consecutive failures: 0")}</p><p class="note">${T("恢复中心不保存订阅 URL、节点凭据或明文配置；解除安全模式后需要你主动重新连接。", "The recovery center keeps no subscription URLs, node credentials or plain configuration. After leaving safe mode you reconnect yourself.")}</p>
      <button class="primary" type="button" data-act="diagsum" style="margin:4px 0 8px">${T("复制诊断摘要", "Copy diagnostic summary")}</button><p class="note" style="padding-top:0">${T("仅包含版本、系统 API、恢复状态和错误代码；不包含原始日志、地址或订阅数据。", "Contains only the version, system API, recovery state and error codes; no raw logs, addresses or subscription data.")}</p>`,
      `<button type="button" data-act="close">${T("完成", "Done")}</button>`)) },
  diagsum: () => toast(T("在线体验不会写入剪贴板", "The demo doesn’t write to the clipboard")),
  close: closeLayer,
  proto: e => $$('[data-act=proto]', layer).forEach(b => { const on = b === e; b.classList.toggle("on", on); b.setAttribute("aria-pressed", on) }),
  pageback: () => { if (depth > 0) history.back(); else { s.page = null; history.replaceState(null, "", frag()); render(true, false) } },
  pick: e => { s.auto = false; s.node = { sub: s.subs.indexOf(s.subs[s.node?.sub ?? 0]), i: +e.dataset.i }; closeLayer(); afterExit() },
  pickauto: () => { s.auto = true; closeLayer(); afterExit() },
  fav: e => { const n = e.dataset.name; s.fav.has(n) ? s.fav.delete(n) : s.fav.add(n); exitDialog(layer.dataset.q, !!layer.dataset.fav) },
  favonly: () => exitDialog(layer.dataset.q, !layer.dataset.fav),
  testlat: () => { s.tested = true; s.subs.forEach(x => x.nodes.forEach(n => n.ms = Math.max(20, Math.round(n.ms * (.85 + Math.random() * .3))))); exitDialog(layer.dataset.q, !!layer.dataset.fav) },
  chgsub: () => { s.node = { sub: ((s.node?.sub ?? 0) + 1) % s.subs.length, i: 0 }; s.auto = false; exitDialog() },
  preset: () => openLayer(dlg(T("路由方案", "Routing presets"), PRESETS.map((p, i) => `<button type="button" class="row" data-act="setpreset" data-i="${i}"><span class="t"><b>${T(...p)}</b></span><span class="radio ${s.preset === i ? "on" : ""}"></span></button>`).join(""))),
  setpreset: e => { s.preset = +e.dataset.i; closeLayer(); render() },
  addrule: e => addRuleDialog(e.dataset.to || "proxy"),
  ruleto: e => addRuleDialog(e.dataset.k, $("#appq", layer)?.value || ""),
  addapp: e => { s.rules.push({ app: e.dataset.n, pkg: e.dataset.p, to: layer.dataset.to }); addRuleDialog(layer.dataset.to, $("#appq", layer)?.value || ""); render() },
  unrule: e => { const r = s.rules.splice(+e.dataset.i, 1)[0]; render(); toast(T(`已移除 ${r.app} 的规则`, `Removed the rule for ${r.app}`)) },
  explain: () => explainDialog(),
  doexplain: () => { $("#exres", layer).innerHTML = explain($("#exdom", layer).value) },
  source: e => { s.source = e.dataset.k; render() },
  subnodes: e => { const x = s.subs[+e.dataset.i]; openLayer(dlg(esc(T(x.zh, x.en)), x.nodes.map(n => row(null, esc(n.name), { sub: `<span class="proto">${n.proto}</span>${s.tested ? `<span class="lat">${n.ms} ms</span>` : T("未测速", "Not tested")}`, tail: "" })).join(""), undefined, T(`${x.nodes.length} 个节点 · 已在本机加密`, `${x.nodes.length} nodes · encrypted locally`))) },
  addsub: () => openLayer(dlg(T("添加订阅", "Add subscription"), `<label class="search" style="margin:4px 2px">${ico("link")}<input id="suburl" value="https://example.com/sub/weave" aria-label="URL"></label><p class="note">${T("在线体验只导入示例节点，不会访问这个地址。", "The demo imports sample nodes and never opens this address.")}</p>`,
    `<button type="button" data-act="close">${T("取消", "Cancel")}</button><button type="button" class="solid" data-act="doimport">${T("导入订阅", "Import subscription")}</button>`)),
  doimport: () => { const n = s.subs.length + 1; s.subs.push({ zh: `示例订阅 ${n}`, en: `Sample subscription ${n}`, remote: true, nodes: SECOND.map(x => ({ ...x })), updated: Date.now() }); closeLayer(); render(); toast(T(`已导入 ${SECOND.length} 个节点`, `Imported ${SECOND.length} nodes`)) },
  nofile: () => toast(T("在线体验不使用相机和文件", "The demo doesn’t use your camera or files")),
  newnode: () => toast(T("在线体验中不能新建节点", "Creating nodes isn’t available in the demo")),
  migrate: () => openLayer(dlg(T("从其他客户端迁移", "Migrate from another client"), `<p class="note">${T("导入 CMFA、Clash、Karing 等客户端的兼容文件、链接和二维码。", "Import compatible files, links and QR codes from CMFA, Clash, Karing and other clients.")}</p>`)),
  transfer: () => openLayer(dlg(T("订阅互传", "Transfer subscriptions"), `<p class="note">${T("勾选订阅，生成一次性二维码或链接，接收端核对六位确认码后导入。", "Select subscriptions and create a one-time QR code or link. The receiver imports after matching a six-digit code.")}</p>`)),
  cat: e => { s.cat = e.dataset.k; history.replaceState(null, "", frag()); $("#catbody").innerHTML = catBody(); $$(".cats button").forEach(b => b.setAttribute("aria-pressed", b.dataset.k === s.cat)) },
  toggle: e => { const k = e.dataset.key; s.toggles[k] = !s.toggles[k]; if (s.page) render(); else if (s.tab === "settings") { $("#catbody").innerHTML = catBody(); $(`[data-key="${k}"]`)?.focus() } },
  pal: e => { s.palette = e.dataset.k; if (s.palette === "light" || s.palette === "dark") { s.match = false } render(); $(`[data-k="${s.palette}"]`)?.focus() },
  match: () => { s.match = !s.match; render(); $('[data-act="match"]')?.focus() },
  langs: () => M.showDlg("lang"),
  update: () => openLayer(dlg(T("应用更新", "App updates"), `<p class="note">Weave 0.5.4<br>${T("已是最新版本。", "You’re on the latest version.")}</p>`)),
  ctab: e => { s.checks.tab = e.dataset.k; render() },
  runcheck: runChecks,
  redacted: () => openLayer(dlg(T("预览脱敏摘要", "Preview redacted summary"), `<div class="log">Weave 0.5.4 · Android 16\n${T("出口", "Exit")}: ${s.conn === "on" ? "203.0.113.***" : "—"}\nDNS: ${s.checks?.state.dns ? "12/12" : "—"}\nWebRTC: ${s.toggles.stun ? "blocked" : "allowed"}</div>`)),
  contacts: () => openLayer(dlg(T("检测会联系哪些服务", "What the check contacts"), `<p class="note">${T("本次检测只在内存中运行。WebRTC 会向 stun.l.google.com:19302 发送一次 ICE 探测；不上传检测报告。", "This test runs only in memory. WebRTC sends one ICE probe to stun.l.google.com:19302; the report is not uploaded.")}</p>`)),
};
function afterExit() {
  refreshConnect(); if (s.tab === "routing" || s.page === "onboard") render();
  toast(T(`出口：${exitName()}`, `Exit: ${exitName()}`));
  if (s.conn === "on") { s.lat = (s.auto ? bestNode() : curNode()).ms; s.verified = false; refreshConnect() }
}
function setLang(l) {
  if (l === "follow") { s.langFollow = true; try { localStorage.removeItem("weave-lang") } catch {} l = (navigator.language || "").toLowerCase().startsWith("zh") ? "zh" : "en" }
  else { s.langFollow = false; store.set("lang", l) }
  s.lang = l; render(); if (s.tab === "connect") startWeave();
}

const PAGES = {};
const M = install({
  T, ico, row, sw, esc, dlg, openLayer, closeLayer, toast, render, go, layer, screen, tLabel, NODES, APPS, MODES, $, $$, ACT, PAGES, setLang, exitName,
  state: () => s,
  inSettings: () => s.tab === "settings" && !s.page,
  refreshCat() {
    const a = D.activeElement, sel = a?.dataset?.act ? `#catbody [data-act="${a.dataset.act}"]${a.dataset.k ? `[data-k="${a.dataset.k}"]` : ""}${a.dataset.key ? `[data-key="${a.dataset.key}"]` : ""}` : null;
    $("#catbody").innerHTML = catBody(); if (sel && layer.hidden) $(sel)?.focus();
  },
});

D.addEventListener("click", e => {
  const el = e.target.closest("[data-act]");
  if (!el) { if (e.target === layer) closeLayer(); return }
  const f = ACT[el.dataset.act]; if (f) { e.preventDefault(); f(el) }
});
layer.addEventListener("pointerdown", e => { if (e.target === layer) closeLayer() });
D.addEventListener("input", e => {
  if (e.target.id === "subq") { s.q = e.target.value; const pos = e.target.selectionStart; render(); const i = $("#subq"); i.focus(); i.setSelectionRange(pos, pos) }
  if (e.target.id === "nodeq") exitDialog(e.target.value, !!layer.dataset.fav);
  if (e.target.id === "appq") addRuleDialog(layer.dataset.to, e.target.value);
  if (e.target.id === "setq") {
    const q = e.target.value.trim().toLowerCase();
    $$("#catbody .row, #catbody .quad-i").forEach(r => r.hidden = q && !r.textContent.toLowerCase().includes(q));
  }
});
D.addEventListener("keydown", e => {
  if (layer.hidden) return;
  if (e.key === "Escape") { e.preventDefault(); closeLayer() }
  if (e.key === "Tab") {
    const f = $$("button, input, a[href]", layer).filter(x => !x.disabled && x.offsetParent);
    if (!f.length) return;
    if (e.shiftKey && D.activeElement === f[0]) { e.preventDefault(); f.at(-1).focus() }
    else if (!e.shiftKey && D.activeElement === f.at(-1)) { e.preventDefault(); f[0].focus() }
  }
  if (e.key === "Enter" && e.target.id === "exdom") ACT.doexplain();
});
$("#lang").addEventListener("click", () => setLang(s.lang === "zh" ? "en" : "zh"));
$("#reset").addEventListener("click", () => { clearTimeout(connTimer); stopTick(); closeLayer(); const l = s.lang; s = fresh(); s.lang = l; history.replaceState(null, "", "#connect"); render(true) });
addEventListener("popstate", () => { depth = Math.max(0, depth - 1); closeLayer(); readHash(); render(true, false) });
addEventListener("storage", e => { if (e.key === "weave-lang" && e.newValue && e.newValue !== s.lang) { s.lang = e.newValue; render() } if (e.key === "weave-theme") render() });
sysDark.addEventListener("change", () => render());
D.addEventListener("visibilitychange", () => { if (!D.hidden && s.tab === "connect") startWeave() });

/* 手机外框按窗口高度缩放 */
function fit() {
  if (innerWidth <= 560) { device.style.removeProperty("--s"); return }
  const h = $("#holder").clientHeight - 36, w = innerWidth - 40;
  device.style.setProperty("--s", Math.min(1, h / 924, w / 436).toFixed(3));
}
addEventListener("resize", fit);
function clock() { const d = new Date(); $("#clock").textContent = d.getHours() + ":" + String(d.getMinutes()).padStart(2, "0") }
setInterval(clock, 20000); clock();

readHash(); render(); fit();
