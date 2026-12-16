// 设置里的二级页面和弹窗。文字、选项和顺序取自 Android 0.5.4（模拟器截图与 app 字符串表）。
// 由 demo.js 调用 install(api)，共用它的状态、渲染和弹层。
export function install(api) {
  const { T, ico, row, sw, esc, dlg, openLayer, closeLayer, toast, render, go, state, layer, screen, tLabel, NODES, APPS, MODES, $, $$ } = api;
  const S = () => state().set;

  /* ---------- 选项表 ---------- */
  const DNS_P = [
    ["cnpriv", "国内隐私", "Mainland privacy", "阿里 DNS + 腾讯 DNS 双上游，不主动过滤内容", "Ali DNS + Tencent DNS dual upstreams; no active content filtering", 24],
    ["ali", "阿里 DNS", "Ali DNS", "国内网络友好，使用阿里加密 DoH / DoT", "Mainland-friendly network; uses Ali encrypted DoH / DoT", 21],
    ["tencent", "腾讯 DNS", "Tencent DNS", "国内网络友好，使用腾讯加密 DoH / DoT", "Mainland-friendly network; uses Tencent encrypted DoH / DoT", 29],
    ["cloudflare", "Cloudflare", "Cloudflare", "海外隐私导向解析；中国大陆网络可能较慢", "Privacy-oriented overseas resolver; may be slow from mainland China", 186],
    ["google", "Google Public DNS", "Google Public DNS", "全球通用解析；中国大陆网络可能不可达", "Global resolver; may be unreachable from mainland China", 0],
    ["quad9", "Quad9 Secure", "Quad9 Secure", "带恶意域名拦截的安全解析，不记录完整查询日志", "Secure resolver with malicious-domain blocking; does not keep complete query logs", 238],
    ["mullvad", "Mullvad DNS", "Mullvad DNS", "隐私导向解析；不主动过滤广告内容", "Privacy-oriented resolver; does not actively filter ads", 264],
    ["ads", "屏蔽广告", "Block ads", "AdGuard DNS + 本地规则：过滤广告、跟踪器与恶意域名", "AdGuard DNS + local rules: blocks ads, trackers and malicious domains", 205],
    ["family", "家庭过滤", "Family filter", "AdGuard Family + 本地规则：广告、跟踪器与成人内容过滤", "AdGuard Family + local rules: filters ads, trackers and adult content", 212],
    ["custom", "自定义", "Custom", "填写自己的加密 DoH 或 DoT 地址", "Enter your own encrypted DoH or DoT address", -1],
  ];
  const PROTO = [["DoH", "DoH", "DoH", "通过 HTTPS 加密解析，兼容性更好", "Encrypted resolution over HTTPS with broad compatibility"],
    ["DoT", "DoT", "DoT", "通过 TLS 加密解析，协议边界更清晰", "Encrypted resolution over TLS with a clear protocol boundary"]];
  const POLICY = [["single", "统一解析", "Single resolver", "所有域名使用当前选择的加密 DNS", "Use the selected encrypted DNS for every domain"],
    ["smart", "国内 / 海外分流", "Mainland / overseas split", "国内域名优先国内上游，海外域名使用隐私上游", "Use a mainland upstream for mainland domains and a privacy upstream overseas"]];
  const STRAT = [["latency", "最低延迟", "Lowest latency", "定时探测订阅内节点，自动选择延迟最低的可用节点", "Probe subscription nodes periodically and choose the lowest-latency available node"],
    ["failover", "故障切换", "Failover", "优先使用订阅中的首个可用节点，故障时自动切换", "Prefer the first available subscription node and fail over on errors"],
    ["balance", "负载均衡", "Load balancing", "按一致性哈希把不同连接分配到多个可用节点", "Distribute connections across available nodes using consistent hashing"]];
  const IPS = [["dual", "IPv4 + IPv6", "IPv4 + IPv6", "完整接管 IPv4 与 IPv6 流量", "Take over IPv4 and IPv6 traffic"],
    ["v4", "仅 IPv4", "IPv4 only", "停用 IPv6 解析并在隧道内拒绝 IPv6，防止旁路", "Disable IPv6 resolution and reject IPv6 in the tunnel to prevent bypasses"],
    ["v6", "仅 IPv6", "IPv6 only", "仅接管 IPv6，阻止应用 IPv4 流量并停用应用绕过", "Route IPv6, block app IPv4 traffic, and disable app bypass"]];
  const SCOPES = [["sub", "按订阅独立", "Per subscription", "每个订阅维护自己的自动节点组，资源占用更低", "Maintain an automatic node group per subscription with lower resource use"],
    ["cross", "跨订阅自动", "Cross-subscription", "把当前加载的多个订阅放入同一个测速与故障切换组", "Place loaded subscriptions in one probe and failover group"]];
  const PLAIN = () => T("明文，仅解析 DoH/DoT 服务器域名", "plaintext; only resolves DoH/DoT server names");
  const BOOTS = [["cn", "中国大陆（阿里 / 腾讯）", "Mainland China (Alibaba / Tencent)", () => "223.5.5.5 · 119.29.29.29 · " + PLAIN()],
    ["global", "海外（Cloudflare / Quad9）", "Global (Cloudflare / Quad9)", () => "1.1.1.1 · 9.9.9.9 · " + PLAIN()],
    ["tls", "加密引导（Cloudflare）", "Encrypted bootstrap (Cloudflare)", () => "tls://1.1.1.1 · tls://1.0.0.1 · " + T("加密，仅解析 DoH/DoT 服务器域名", "encrypted; only resolves DoH/DoT server names")]];
  const UPD = [[0, "关闭", "Off"], [6, "6 小时", "6 hours"], [12, "12 小时", "12 hours"], [24, "24 小时", "24 hours"]];
  const name = (list, k) => { const r = list.find(x => x[0] === k); return r ? T(r[1], r[2]) : "" };
  const desc = (r) => typeof r[3] === "function" ? r[3]() : T(r[3], r[4]);

  api.labels = {
    dns: () => name(DNS_P, S().dns), strategy: () => name(STRAT, S().strategy), ip: () => name(IPS, S().ip), scope: () => name(SCOPES, S().scope),
    boot: () => name(BOOTS, S().boot), upd: () => S().upd ? T(`每 ${S().upd} 小时`, `Every ${S().upd} h`) : T("未开启", "Off"),
    notify: () => S().notify ? T("在通知栏显示连接状态与断开操作。", "Shown in the notification drawer, with a disconnect action.") : T("通知已关闭。隧道仍可运行，但通知栏可能无法显示状态和断开操作。", "Notifications are off. The tunnel can run, but its status and disconnect action may be hidden."),
  };

  /* ---------- 小部件 ---------- */
  const check = `<span class="tick-on" aria-hidden="true">${ico("check")}</span>`;
  const opt = (sel, title, sub, attrs) => `<button type="button" class="row opt ${sel ? "sel" : ""}" ${attrs} aria-pressed="${sel}"><span class="t"><b>${title}</b>${sub ? `<small>${sub}</small>` : ""}</span>${sel ? check : '<span class="radio" aria-hidden="true"></span>'}</button>`;
  const choose = (key, list, extra = {}) => list.map(r => opt(S()[key] === r[0], T(r[1], r[2]), desc(r), `data-act="m-pick" data-key="${key}" data-v="${r[0]}" ${extra.keep ? 'data-keep="1"' : ""}`)).join("");
  const sec = (title, text) => `<section class="bar-sec"><h3>${title}</h3><p>${text}</p></section>`;
  const swRow = (title, key, sub, obj = "set") => `<button type="button" class="row plain" data-act="m-sw" data-key="${key}" data-obj="${obj}" role="switch" aria-checked="${!!S()[key]}"><span class="t"><b>${title}</b>${sub ? `<small>${sub}</small>` : ""}</span>${sw(S()[key])}</button>`;
  const chipGroup = (key, list, act = "m-chip") => `<div class="chips" role="group">${list.map(([k, z, e]) => `<button type="button" class="chip ${S()[key] === k ? "on" : ""}" data-act="${act}" data-key="${key}" data-v="${k}" aria-pressed="${S()[key] === k}">${T(z, e)}</button>`).join("")}</div>`;
  const head = (title, sub = "", tools = "") => `<div class="head sub-head"><button class="back" type="button" data-act="pageback" aria-label="${T("返回", "Back")}">${ico("back")}</button><div class="hd"><h1>${title}</h1>${sub ? `<p>${sub}</p>` : ""}</div>${tools}</div>`;
  const empty = (title, text, act) => `<div class="empty"><button type="button" class="empty-plus" data-act="${act}" aria-label="${title}">${ico("plus")}</button><b>${title}</b><p>${text}</p></div>`;
  const nofile = () => toast(T("在线体验不使用相机和文件", "The demo doesn’t use your camera or files"));
  const nosys = () => toast(T("在线体验无法打开 Android 设置", "The demo can’t open Android settings"));
  const noNet = () => toast(T("在线体验不会联网", "The demo stays offline"));
  const qr = (seed) => { let r = seed, c = ""; const rnd = () => (r = (r * 9301 + 49297) % 233280) / 233280;
    const fin = (x, y) => `<rect x="${x}" y="${y}" width="7" height="7" fill="none" stroke="currentColor" stroke-width="1"/><rect x="${x + 2}" y="${y + 2}" width="3" height="3"/>`;
    for (let y = 0; y < 25; y++) for (let x = 0; x < 25; x++) { if ((x < 8 && y < 8) || (x > 16 && y < 8) || (x < 8 && y > 16)) continue; if (rnd() > .52) c += `<rect x="${x}" y="${y}" width="1" height="1"/>` }
    return `<svg class="qr" viewBox="-1 -1 27 27" aria-hidden="true">${fin(0, 0)}${fin(18, 0)}${fin(0, 18)}${c}</svg>` };

  /* ---------- 弹窗 ---------- */
  let cur = null;
  const DLG = {};
  api.showDlg = (k, ...a) => { cur = k; DLG.args = a; openLayer(DLG[k](...a), { onClose: () => { cur = null } }) };
  function redraw() {
    if (!cur) return;
    const a = D.activeElement, b = layer.querySelector(".body"), top = b?.scrollTop || 0;
    const sel = a?.dataset?.act ? `[data-act="${a.dataset.act}"]${a.dataset.v != null ? `[data-v="${a.dataset.v}"]` : ""}${a.dataset.key ? `[data-key="${a.dataset.key}"]` : ""}` : null;
    const val = a?.tagName === "INPUT" ? [a.id, a.value, a.selectionStart] : null;
    layer.innerHTML = DLG[cur](...(DLG.args || []));
    const h = layer.querySelector("h2"); if (h) h.id = "dlg-title";
    const nb = layer.querySelector(".body"); if (nb) nb.scrollTop = top;
    if (val && val[0]) { const i = layer.querySelector("#" + val[0]); if (i) { i.focus(); i.setSelectionRange(val[2], val[2]); return } }
    (sel && layer.querySelector(sel) || layer.querySelector(".body button, button"))?.focus();
  }
  api.redrawDlg = redraw;
  const D = document;

  DLG.strategy = () => dlg(T("自动节点策略", "Automatic node strategy"), choose("strategy", STRAT), `<button type="button" data-act="close">${T("取消", "Cancel")}</button>`);
  DLG.ip = () => { const st = state(), applied = st.conn === "on" ? name(IPS, S().ipApplied || S().ip) : T("暂不可查", "unavailable");
    return dlg(T("IP 协议", "IP protocol"), choose("ip", IPS), `<button type="button" data-act="close">${T("取消", "Cancel")}</button>`,
      `${T("已保存的设置：", "Saved setting: ")}${name(IPS, S().ip)}<br>${T("Android VPN 已应用：", "Installed in Android VPN: ")}${applied}`) };
  DLG.scope = () => dlg(T("策略组范围", "Strategy group scope"), choose("scope", SCOPES), `<button type="button" data-act="close">${T("取消", "Cancel")}</button>`);
  DLG.boot = () => dlg(T("引导 DNS", "Bootstrap DNS"), choose("boot", BOOTS), `<button type="button" data-act="close">${T("取消", "Cancel")}</button>`);
  DLG.upd = () => { const d = S().updDraft ?? S().upd;
    return dlg(T("自动更新订阅", "Auto-update subscriptions"),
      UPD.map(([k, z, e]) => `<button type="button" class="row opt radio-row" data-act="m-upd" data-v="${k}" aria-pressed="${d === k}"><span class="radio ${d === k ? "on" : ""}" aria-hidden="true"></span><span class="t"><b>${T(z, e)}</b></span></button>`).join("") +
      swRow(T("仅在不计流量的网络", "Only on unmetered networks"), "unmetered", T("通常是 Wi‑Fi；避免消耗移动数据", "Usually Wi‑Fi; avoids using mobile data")),
      `<button type="button" data-act="close">${T("取消", "Cancel")}</button><button type="button" data-act="m-upd-save">${T("保存", "Save")}</button>`,
      T("只刷新 HTTPS 远程订阅。节点变化通过安全审计后才会生效；影响已固定出口的更新会保留旧版本并提醒你预览。", "Only HTTPS subscriptions are refreshed. Node changes apply after the safety audit; updates that affect pinned exits keep the old version and ask you to preview.")) };

  // DNS：一个弹窗里分几层，和 app 的 DnsSettingsDialog 一样
  DLG.dns = () => {
    const s = S(), v = s.dnsView || "main", d = s.dnsDraft || (s.dnsDraft = { dns: s.dns, proto: s.proto, policy: s.policy, fake: s.fake });
    const back = `<button type="button" data-act="m-dnsview" data-v="main">${T("返回", "Back")}</button>`;
    if (v === "proto" || v === "policy") {
      const list = v === "proto" ? PROTO : POLICY, key = v;
      return dlg(v === "proto" ? T("选择协议", "Choose protocol") : T("选择解析策略", "Choose resolution strategy"),
        list.map(r => opt(d[key] === r[0], T(r[1], r[2]), T(r[3], r[4]), `data-act="m-dnsset" data-key="${key}" data-v="${r[0]}"`)).join(""), back);
    }
    if (v === "probe") {
      const res = s.dnsTest;
      const rows = DNS_P.filter(r => r[5] >= 0).map(r => {
        const st = !res ? `<span class="sub">${T("尚未检测", "Not tested yet")}</span>` : res === "run" ? '<span class="spin"></span>' : r[5] ? `<span class="lat ${r[5] < 100 ? "g" : r[5] > 200 ? "w" : ""}">${r[5]} ms</span>` : `<span class="lat w">${T("不可达", "Unreachable")}</span>`;
        return `<button type="button" class="row opt ${d.dns === r[0] ? "sel" : ""}" data-act="m-dnsset" data-key="dns" data-v="${r[0]}" ${res && res !== "run" && !r[5] ? 'aria-disabled="true"' : ""}><span class="t"><b>${T(r[1], r[2])}</b><small>${d.proto}</small></span>${st}</button>`;
      }).join("");
      return dlg(T("DNS 端点检测", "DNS endpoint test"), `<p class="note">${T("耗时包括加密连接和 DNS 回包。只有收到有效地址才算通过。", "Time includes the encrypted connection and DNS response. A valid address is required to pass.")}${res && res !== "run" ? "<br>" + T("点击可达解析器即可直接应用", "Tap a reachable resolver to use it") : ""}</p>${rows}`,
        `${back}<button type="button" data-act="m-dnsprobe">${res === "run" ? T("取消检测", "Cancel test") : T("检测全部 DNS", "Test all DNS")}</button>`);
    }
    const path = `<div class="card flow"><p class="label" style="margin:0 0 8px">${T("解析路径", "Resolution path")}</p>
      <p class="mono">${T("引导 DNS", "Bootstrap DNS")} → ${name(POLICY, d.policy)} → ${d.proto}</p>
      <p class="mono">${d.fake ? "Fake-IP · " : ""}${d.policy === "smart" ? "2 DNS" : "1 DNS"}</p>
      ${d.policy === "smart" ? `<p class="mono">geosite:cn,private → 2 DNS</p><p class="mono">geosite:proxy → 3 DNS</p>` : ""}
      <div class="btns"><button type="button" class="tonal" data-act="m-dnslive">${T("检测当前解析", "Test active resolution")}</button><button type="button" class="tonal" data-act="m-hosts">${T("私有 Hosts 预览", "Private Hosts preview")}</button></div></div>`;
    const fake = `<button type="button" class="row plain" data-act="m-dnsfake" role="switch" aria-checked="${d.fake}"><span class="t"><b>Fake-IP</b>${S().ip === "v6" ? `<small>${T("需要启用 IPv4 协议", "Requires IPv4")}</small>` : ""}</span>${sw(d.fake)}</button>`;
    const profiles = DNS_P.map(r => opt(d.dns === r[0], T(r[1], r[2]), T(r[3], r[4]), `data-act="m-dnsset" data-key="dns" data-v="${r[0]}"`)).join("");
    const custom = d.dns === "custom" ? `<label class="search field"><input id="dnscustom" value="${esc(s.dnsCustom || "")}" placeholder="https://dns.example/dns-query" aria-label="${T("自定义 DNS", "Custom DNS")}"></label><p class="note" style="padding-top:4px">${T("每行一个加密 DNS 地址，最多 6 个。支持 DoH、DoT 和 DoQ。", "One encrypted DNS address per line, up to 6. DoH, DoT and DoQ are supported.")}</p>` : "";
    const go2 = (k, title, val) => `<button type="button" class="row" data-act="m-dnsview" data-v="${k}"><span class="t"><b>${title}</b><small>${T("当前：", "Current: ")}${val}</small></span>${ico("chev", "chev")}</button>`;
    return dlg("DNS", path + fake + `<p class="sec">${T("DNS 方案", "DNS profile")}</p>` + profiles + custom +
      go2("proto", T("解析协议", "Resolution protocol"), d.dns === "custom" ? T("由地址前缀决定", "From the address prefix") : d.proto) + go2("policy", T("解析策略", "Resolution strategy"), name(POLICY, d.policy)) +
      `<p class="sec">${T("测速与可用性", "Probe & availability")}</p><p class="note" style="padding-top:2px">${T("检测使用当前物理网络，只向受测 DNS 发送 example.com", "The test uses your current physical network and sends only example.com to each tested DNS service.")}</p>
       <button type="button" class="row" data-act="m-dnsview" data-v="probe"><span class="t"><b>${T("检测 DNS", "Test DNS")}</b></span>${ico("chev", "chev")}</button>`,
      `<button type="button" data-act="m-dnscancel">${T("取消", "Cancel")}</button><button type="button" data-act="m-dnssave">${T("保存", "Save")}</button>`);
  };

  DLG.share = () => {
    const s = S(), st = state(), tab = s.shareTab;
    const tabs = [["pair", "配对", "Pair"], ["dev", "设备", "Devices"], ["trust", "可信 Wi-Fi", "Trusted Wi-Fi"]].map(([k, z, e]) => `<button type="button" role="tab" data-act="m-chip" data-key="shareTab" data-v="${k}" aria-selected="${tab === k}">${T(z, e)}</button>`).join("");
    let body = "";
    if (tab === "pair") {
      body = swRow(T("开启共享", "Share"), "share", s.share ? (s.hotspot ? T("请先在系统设置中打开个人热点。获取到热点地址后即可配对。", "Turn on the personal Wi-Fi hotspot in Android settings. Sharing waits until its address is available.") : T("已获取局域网地址，请在接收设备上测试代理。", "LAN address available. Test the proxy on the receiving device.")) : T("共享已关闭。", "Sharing is off."));
      if (s.shareWarn) body += `<p class="note warn">${T("请先连接 Weave，再使用共享。", "Connect Weave to start sharing.")}</p>`;
      body += swRow(T("仅共享到我的热点", "Share only on my hotspot"), "hotspot");
      if (s.share && !s.hotspot) {
        body += `<div class="row"><span class="t"><b>${T("地址", "Address")}</b><small class="mono">192.168.1.23:7890</small></span></div>`;
        body += s.pairing ? `<div class="pair">${qr(7)}<p class="note">${T("另一台设备：Weave → 订阅 → 添加 → 扫描二维码。选择导入的节点并连接。请勿转发此码。", "On the other device: Weave → Subscriptions → Add → Scan QR. Select the imported node and connect. Only share this code with that device.")}</p>
            <p class="note" style="padding-top:0">${T("授权 30 分钟 · 每台设备限速 1024 KiB/s", "Access: 30 min · 1024 KiB/s per device")}</p><button type="button" class="tonal wide" data-act="m-pairing">${T("撤销授权", "Revoke access")}</button></div>`
          : `<button type="button" class="tonal wide" data-act="m-pairing">${T("配对设备", "Pair a device")}</button>`;
      }
      body += `<p class="note">${T("两台设备加入同一 Wi-Fi，主机连接 Weave。访客可使用临时授权。在接收端的代理客户端扫码，或手动填写主机、端口、用户名和密码。", "Join the same Wi-Fi and connect Weave on the host. For a guest, create a temporary grant. In a compatible proxy client, scan its QR code or enter the host, port, user name and password.")}</p>`;
    } else if (tab === "dev") {
      body = `<div class="row"><span class="t"><b>${T(`活跃连接：${s.share && s.pairing ? 1 : 0} · ↑ — · ↓ —`, `Active connections: ${s.share && s.pairing ? 1 : 0} · ↑ — · ↓ —`)}</b><small>${T("仅统计活跃连接。「—」表示数据不完整。", "Active connections only. A dash means incomplete data.")}</small></span></div>`;
    } else {
      body = `<p class="note">${T("仅在可信网络共享。代理登录不会加密局域网连接；用完请关闭。", "Share only on a trusted network. Proxy sign-in does not encrypt the local connection. Turn sharing off when done.")}</p>
        <button type="button" class="row plain" data-act="m-sw" data-key="trustWifi" role="switch" aria-checked="${!!s.trustWifi}">${ico("wifi", "lead")}<span class="t"><b>AndroidWifi</b></span>${sw(s.trustWifi)}</button>`;
    }
    void st;
    return dlg("Weave Share", `<div class="tabs dlg-tabs" role="tablist">${tabs}</div>${body}`, `<button type="button" data-act="close">${T("完成", "Done")}</button>`);
  };

  DLG.notify = () => `<div class="dlg sys"><h2>${T("要允许“Weave Next”发送通知吗？", "Allow Weave Next to send you notifications?")}</h2>
    <div class="acts col"><button type="button" data-act="m-notify" data-v="1">${T("允许", "Allow")}</button><button type="button" data-act="m-notify" data-v="0">${T("不允许", "Don’t allow")}</button></div></div>`;

  // 路由方案：A / B 两套，只含四项设置
  DLG.presets = () => {
    const s = S(), slot = s.slot, p = s.slots[slot];
    const chips = (key, list) => `<div class="chips" role="group">${list.map(([k, z, e]) => `<button type="button" class="chip ${p[key] === k ? "on" : ""}" data-act="m-slot" data-key="${key}" data-v="${k}" aria-pressed="${p[key] === k}">${T(z, e)}</button>`).join("")}</div>`;
    if (s.compare) {
      const rowc = (t, f) => `<div class="cmp"><span>${t}</span><b>${f(s.slots.A)}</b><b>${f(s.slots.B)}</b></div>`;
      return dlg(T("对照预览", "Side-by-side preview"), `<div class="cmp head"><span></span><b>A</b><b>B</b></div>` +
        rowc(T("运行模式", "Routing mode"), x => T(...MODES[x.mode])) + rowc(T("国内智能直连", "Mainland smart direct"), x => x.smart === "on" ? T("已开启", "On") : T("未开启", "Off")) +
        rowc(T("自动节点策略", "Automatic node strategy"), x => name(STRAT, x.strategy)) + rowc(T("策略组范围", "Strategy group scope"), x => name(SCOPES, x.scope)),
        `<button type="button" data-act="m-compare">${T("返回", "Back")}</button><button type="button" data-act="m-slotapply">${T("应用", "Apply")} ${slot}</button>`);
    }
    return dlg(T("路由方案", "Routing presets"),
      `<div class="btns"><button type="button" class="tonal" data-act="m-nofile">${T("导入 Clash 路由", "Import Clash routes")}</button><button type="button" class="tonal" data-act="m-nofile">${T("检查路由 YAML", "Check routing YAML")}</button></div>
       <p class="note">${T("仅保存下列四项设置，不包含节点、密钥或完整配置。", "Saves only the four settings below, without nodes, keys or a full configuration.")}</p>
       <div class="chips" role="group">${["A", "B"].map(k => `<button type="button" class="chip ${slot === k ? "on" : ""}" data-act="m-chip" data-key="slot" data-v="${k}" aria-pressed="${slot === k}">${k}</button>`).join("")}</div>
       <p class="sec">${T("运行模式", "Routing mode")}</p>${chips("mode", [["rule", "规则", "Rules"], ["global", "全局", "Global"], ["direct", "直连", "Direct"]])}
       <p class="sec">${T("国内智能直连", "Mainland smart direct")}</p>${chips("smart", [["on", "已开启", "On"], ["off", "未开启", "Off"]])}
       <p class="sec">${T("自动节点策略", "Automatic node strategy")}</p>${chips("strategy", STRAT.map(r => r.slice(0, 3)))}
       <p class="sec">${T("策略组范围", "Strategy group scope")}</p>${chips("scope", SCOPES.map(r => r.slice(0, 3)))}`,
      `<button type="button" data-act="close">${T("取消", "Cancel")}</button><button type="button" data-act="m-compare">${T("对照预览", "Side-by-side preview")}</button>`);
  };

  // 本地域名 / IP 规则
  const LTYPES = [["domain", "完整域名", "Full domain", "DOMAIN", "example.com"], ["suffix", "域名后缀", "Domain suffix", "DOMAIN-SUFFIX", "google.com"], ["keyword", "域名关键词", "Domain keyword", "DOMAIN-KEYWORD", "github"],
    ["v4", "IPv4 网段", "IPv4 CIDR", "IP-CIDR", "192.0.2.0/24"], ["v6", "IPv6 网段", "IPv6 CIDR", "IP-CIDR6", "2001:db8::/32"], ["geosite", "域名服务", "Domain service", "GEOSITE", "github"], ["logic", "组合规则", "Rule expression", "AND", "((DST-PORT,443),(NETWORK,UDP))"]];
  const LTO = [["follow", "跟随默认出口", "Follow default exit"], ["direct", "直连", "Direct"], ["block", "阻止", "Block"]];
  const valid = (t, v) => ({ domain: /^(?=.{3,253}$)([a-z0-9-]+\.)+[a-z]{2,}$/i, suffix: /^(?=.{3,253}$)([a-z0-9-]+\.)+[a-z]{2,}$/i, keyword: /^[a-z0-9.-]{2,}$/i,
    v4: /^(\d{1,3}\.){3}\d{1,3}\/(\d|[12]\d|3[0-2])$/, v6: /^[0-9a-f:]+\/\d{1,3}$/i, geosite: /^[a-z0-9!@-]{2,}$/i, logic: /^\(\(.+\)\)$/ }[t].test(v));
  DLG.local = () => { const s = S(), t = LTYPES.find(x => x[0] === s.ltype);
    const list = s.locals.length ? s.locals.map((r, i) => `<div class="row"><span class="t"><b class="mono">${esc(r.v)}</b><small>${T(...LTYPES.find(x => x[0] === r.t).slice(1, 3))}</small></span><span class="rule-tag ${r.to === "follow" ? "proxy" : r.to}">${T(...LTO.find(x => x[0] === r.to).slice(1))}</span><button type="button" class="back" data-act="m-localdel" data-v="${i}" aria-label="${T("删除", "Delete")}">${ico("close")}</button></div>`).join("")
      : `<p class="note">${T("添加域名或 IP 网段，再选择直连、代理或阻止。", "Add a domain or IP range, then choose Direct, Proxy or Block.")}</p>`;
    return dlg(T("本地域名 / IP 规则", "Local domain / IP rules"),
      `<p class="note" style="padding-top:0">${T("规则按列表从上到下匹配。域名和 CIDR 会在连接前编译为 Mihomo 规则，不解析、不上传输入内容。", "Rules match from top to bottom. Domains and CIDRs are compiled into Mihomo rules before connection; inputs are not resolved or uploaded.")}</p>
       <p class="sec">${T("规则类型", "Rule type")}</p>${chipGroup("ltype", LTYPES.map(r => r.slice(0, 3)))}
       <p class="sec">${T("命中后", "When matched")}</p>${chipGroup("lto", LTO)}
       <label class="search field"><input id="localv" placeholder="${T("例如", "e.g.")} ${t[4]}" aria-label="${T(t[1], t[2])}" autocomplete="off" spellcheck="false"></label>
       <button type="button" class="tonal wide" data-act="m-localadd">${ico("plus")}${T("添加规则", "Add rule")}</button>${list}`,
      `<button type="button" data-act="close">${T("完成", "Done")}</button>`, T("只在本机生效；应用规则优先于这里的规则", "Applies on this device only; app rules take priority over these rules")) };

  DLG.offline = () => { const p = S().pack;
    return dlg(T("离线策略包", "Offline policy packs"),
      `<button type="button" class="tonal wide" data-act="m-pack">${T("导入 .weave-policy JSON", "Import .weave-policy JSON")}</button>` +
      (p ? `<div class="row"><span class="t"><b>${T("示例策略包", "Sample policy pack")}</b><small>v1 · 12 ${T("条规则", "rules")} · SHA-256 ✓</small></span><span class="rule-tag block">${T("需复核", "Needs review")}</span></div>`
        : `<p class="note">${T("尚未导入策略包。策略包必须包含格式、版本、规则和 SHA-256；无签名包会标记为需复核。", "No policy pack imported. A pack must include format, version, rules and SHA-256; unsigned packs are marked for review.")}</p>`),
      `<button type="button" data-act="close">${T("完成", "Done")}</button>`, T("规则只在本机保存和编译，不依赖远程规则服务器", "Rules are stored and compiled locally; no remote rule server is required.")) };

  const shield = `<svg class="guard-art" viewBox="0 0 60 60" aria-hidden="true"><path d="M30 6 10 13v14c0 13 8.5 22.5 20 27 11.5-4.5 20-14 20-27V13z" fill="var(--sv)" stroke="var(--ink)" stroke-width="1.6"/><path d="M19 31c3-6 7-6 11 0s8 6 11 0M19 31c3 6 7 6 11 0s8-6 11 0" fill="none" stroke="var(--ink)" stroke-width="1.8" stroke-linecap="round"/></svg>`;
  DLG.guard = () => { const s = S();
    const g = (t, end, act) => `<button type="button" class="row plain" data-act="${act}"><span class="t"><b>${t}</b></span><span class="end">${end}</span>${ico("chev", "chev")}</button>`;
    const vendors = [["在系统 VPN 设置中选择 Weave，优先开启始终连接。若没有此选项，可在应用信息中允许后台用电。", "Select Weave in VPN settings and enable Always-on. If unavailable, allow background battery use in App info."],
      ["将 Weave 的省电策略设为无限制，允许后台自启动，并在最近任务中锁定应用。", "Set battery use to No restrictions, allow background auto-start and lock Weave in Recents."],
      ["在应用启动管理中手动管理 Weave，开启自启动和后台活动。", "Manage Weave manually in App launch. Allow auto-launch and background activity."],
      ["在 Weave 的耗电管理中允许后台活动，并在应用启动管理中允许自启动。", "Allow background activity in battery settings and auto-launch in app management."],
      ["在电池设置中允许 Weave 后台高耗电，允许自启动，并在最近任务中锁定应用。", "Allow high background power use and auto-start for Weave. Lock it in Recents."],
      ["在电池的后台使用限制中，将 Weave 加入从不休眠的应用。", "Add Weave to Never sleeping apps under Background usage limits."]];
    const names = ["Android", "Xiaomi", "Huawei", "OPPO", "vivo", "Samsung"];
    return `<div class="dlg"><div class="guard-head"><div><h2 style="padding:0">${T("连接守护", "Connection guard")}</h2><p class="sub">Google · Android 16</p></div>${shield}</div><div class="body">
      ${g(T("始终开启 VPN", "Always-on VPN"), T("去确认", "Check"), "m-nosys")}${g(T("系统后台限制", "Background limits"), T("未限制", "Unrestricted"), "m-nosys")}${g(T("电池优化", "Battery optimization"), T("系统管理", "System managed"), "m-nosys")}
      ${swRow(T("重启解锁后尝试重连", "Try to reconnect after reboot and unlock"), "reconnect")}
      <button type="button" class="row tonal-row" data-act="m-flag" data-key="guardGuide" aria-expanded="${!!s.guardGuide}"><span class="t"><b>${T("后台设置指南", "Background settings")}</b></span>${ico(s.guardGuide ? "down" : "chev", "chev")}</button>
      ${s.guardGuide ? vendors.map((v, i) => sec(names[i], T(...v))).join("") + `<p class="note">${T("厂商选项需手动核对。Android 14 及以上确认更新中断了连接后会尝试重连。仅系统的「无 VPN 时阻止连接」可阻止断线时直连。", "Check vendor options manually. On Android 14 and later, Weave tries to reconnect after a confirmed update interruption. Only the system option to block connections without VPN prevents direct traffic during an outage.")}</p>` : ""}
      </div><div class="acts"><button type="button" data-act="close">${T("完成", "Done")}</button></div></div>` };

  DLG.privacy = () => dlg(T("安全与隐私", "Security & privacy"), [
    ["本机存储", "Local storage", "订阅地址和正文使用 Android Keystore AES-256-GCM 加密；敏感文件不参与系统备份。", "Subscription URLs and payloads use Android Keystore AES-256-GCM encryption; sensitive files are excluded from system backup."],
    ["运行时", "Runtime", "配置只在应用私有目录中短期解密，断开或失败后清理。应用不启用外部控制端口。", "Configuration is decrypted briefly in the app-private directory, then cleared after disconnect or failure; no external control port is enabled."],
    ["网络", "Network", "订阅只接受 HTTPS 或你主动选择的本地文件；DNS 使用 DoH/DoT，应用自发的 53、853 和已知公共 DoH 旁路会被拒绝。", "Subscriptions accept HTTPS or a local file you choose; DNS uses DoH/DoT and app-initiated port 53, 853 and known public DoH bypasses are rejected."],
    ["系统断网保护", "System kill switch", "在 Android 的 VPN 设置中开启「始终开启」和「阻止无 VPN 连接」。", "In Android VPN settings, enable Always-on VPN and Block connections without VPN."],
    ["遥测", "Telemetry", "当前版本没有广告、统计或第三方崩溃上报 SDK，也不上传访问域名、节点地址和应用规则。", "This version has no ads, analytics or third-party crash-reporting SDK, and uploads no visited domains, node addresses or app rules."],
    ["本地发行边界", "Local release boundary", "Weave 不运营账号、云端控制、节点中继或遥测。Weave Next 可查询 GitHub 公开发布，不自行下载安装。第三方端点可能收到完成请求所需的数据。", "Weave has no account service, cloud control, relay or telemetry. Weave Next can check public GitHub releases but does not download or install them on its own. Third-party endpoints may receive data needed to complete a request."],
    ["责任边界", "Responsibility boundary", "你选择的订阅提供方和代理节点仍可能看到来源 IP、连接时间与部分流量元数据。", "The subscription provider and proxy nodes you choose may still see your source IP, connection times and some traffic metadata."],
  ].map(([a, b, c, d]) => sec(T(a, b), T(c, d))).join(""), `<button type="button" data-act="close">${T("完成", "Done")}</button>`);

  DLG.tasker = () => dlg(T("Tasker 连接状态", "Tasker connection status"), `<p class="note">${T("允许已安装的 Tasker（net.dinglisch.android.taskerm）读取 VPN 状态。它不能修改配置或连接。只给你信任的应用授权。", "Allow the installed Tasker app (net.dinglisch.android.taskerm) to read only the VPN status. It cannot change profiles or connections. Only allow an app you trust.")}</p><p class="note">${T("未安装 Tasker。", "Tasker is not installed.")}</p>`,
    `<button type="button" data-act="close">${T("完成", "Done")}</button>`);

  DLG.exchange = () => { const s = S(), v = s.exch || "home";
    const cancel = `<button type="button" data-act="close">${T("取消", "Cancel")}</button>`;
    if (v === "send") return dlg(T("发送本机配色", "Send my palette"), `<p class="note" style="padding-top:0">${T("粘贴接收方发来的请求，只对当前配色签名。", "Paste a request from the receiver. Only the current color palette is signed.")}</p>
      <label class="search field area"><textarea id="exreq" rows="3" placeholder="${T("接收方请求", "Request from receiver")}" aria-label="${T("接收方请求", "Request from receiver")}">${esc(s.exreq || "")}</textarea></label>
      ${s.exsigned ? `<p class="note">${T("把回复交给接收方。请直接核对两台设备上的指纹，不要通过转发回复的消息核对。", "Give the receiver the reply. Compare the fingerprint directly on both devices, not through the message carrying the reply.")}</p><div class="card"><div class="log">weave-look:v1:${state().palette}:9F3C·A71E·52D0·C4B8</div></div>` : ""}`,
      `${cancel}<button type="button" data-act="${s.exsigned ? "m-clip" : "m-exsign"}">${s.exsigned ? T("复制回复", "Copy reply") : T("签名回复", "Sign reply")}</button>`);
    if (v === "receive") return dlg(T("接收配色", "Receive a palette"), `<p class="note" style="padding-top:0">${T("把请求发给发送方并保持此窗口开启，再将签名回复粘贴到这里。", "Copy your request to the sender and keep this dialog open. Paste the signed reply here.")}</p>
      <button type="button" class="tonal wide" data-act="m-clip">${T("复制一次性请求", "Copy single-use request")}</button>
      <label class="search field area"><textarea id="exresp" rows="3" placeholder="${T("签名回复", "Signed reply")}" aria-label="${T("签名回复", "Signed reply")}">${esc(s.exresp || "")}</textarea></label>
      ${s.exerr ? `<p class="note warn">${T("交换未完成，请检查代码或发起新请求。", "Could not finish the exchange. Check the code or start a new request.")}</p>` : ""}`,
      `${cancel}<button type="button" data-act="m-excheck">${T("预览回复", "Preview reply")}</button>`);
    return dlg(T("交换配色", "Exchange appearance"), `<p class="note" style="padding-top:0">${T("只手动交换配色。回复有签名，但没有加密，收到回复的人能看到配色和签名公钥。", "Manually exchange a color palette. Replies are signed, not encrypted. A reply reveals the palette and its signing key.")}</p>
      <button type="button" class="tonal wide" data-act="m-exch" data-v="receive">${T("接收配色", "Receive a palette")}</button><button type="button" class="tonal wide" data-act="m-exch" data-v="send">${T("发送本机配色", "Send my palette")}</button>`, cancel) };

  const LANGS = [["follow", "跟随系统", "Follow system", "使用手机的系统语言；也可在系统“应用语言”中单独设置", "Use the phone’s language. You can also set it per app in system settings."],
    ["zh", "简体中文", "简体中文", "简体中文界面", "Simplified Chinese interface"], ["zh-Hant", "繁體中文", "繁體中文", "繁體中文介面", "繁體中文介面"], ["en", "English", "English", "English interface", "English interface"],
    ["ja", "日本語", "日本語", "日本語インターフェース", "日本語インターフェース"], ["fr", "Français", "Français", "Interface française", "Interface française"], ["de", "Deutsch", "Deutsch", "Deutsche Oberfläche", "Deutsche Oberfläche"],
    ["ar", "العربية (مصر)", "العربية (مصر)"], ["es", "Español (México)", "Español (México)"], ["ko", "한국어 (대한민국)", "한국어 (대한민국)"], ["ru", "Русский", "Русский"], ["hi", "हिन्दी", "हिन्दी"]];
  DLG.lang = () => { const cur = state().langFollow ? "follow" : state().lang;
    return dlg(T("语言", "Language"), LANGS.map(r => opt(cur === r[0], T(r[1], r[2]), r[3] ? T(r[3], r[4]) : "", `data-act="m-lang" data-v="${r[0]}" ${["follow", "zh", "en"].includes(r[0]) ? "" : 'data-off="1"'}`)).join(""),
      `<button type="button" data-act="close">${T("取消", "Cancel")}</button>`) };

  DLG.guide = () => { const step = (n, t) => `<li><span>${n}</span>${t}</li>`;
    const card = (icon, t, d, act) => `<button type="button" class="row guide-card" data-act="${act}"><span class="tile">${ico(icon)}</span><span class="t"><b>${t}</b><small>${d}</small></span>${ico("chev", "chev")}</button>`;
    return dlg(T("使用指南", "User guide"), `<div class="card steps"><b>${T("三步完成连接", "Connect in three steps")}</b><ol>${step(1, T("导入订阅链接、文件或二维码。", "Import a subscription link, file or QR code."))}${step(2, T("在连接页选择出口，或保持自动选择。", "Pick an exit on the connection screen, or leave it on automatic."))}${step(3, T("点击连接，并允许 Android 建立 VPN。", "Tap connect and allow the Android VPN prompt."))}</ol></div>` +
      card("power", T("连接", "Connect"), T("导入订阅，在连接页选择出口，点击连接并允许 Android 建立 VPN。", "Import a subscription, choose an exit on the connection screen, then connect and approve the Android VPN prompt."), "m-goto-connect") +
      card("route", T("分流", "Rules"), T("在规则模式下长按类别即可添加应用。长按已有应用可沿用它的具体出口。轻点应用可以修改规则。", "In rule mode, hold a category to add an app. Hold an existing app to reuse its exact exit. Tap an app to edit its rule."), "m-goto-routing") +
      card("eye", T("网络与隐私检测", "Network & privacy checks"), T("连接后运行完整检测，点开分类查看结果。换网络或节点后请重测。", "Connect, run a full check and tap a category. Retest after switching networks or nodes."), "checks") +
      card("wifi", "Weave Share", T("两台设备加入同一 Wi-Fi，主机连接 Weave。访客可使用临时授权。在接收端的代理客户端扫码，或手动填写主机、端口、用户名和密码。", "Join the same Wi-Fi and connect Weave on the host. For a guest, create a temporary grant. In a compatible proxy client, scan its QR code or enter the host, port, user name and password."), "m-open-share") +
      card("globe", "DNS", T("选择 DNS 方案和协议。测试解析器，保留应答最快的一个。", "Pick a DNS profile and protocol. Test the resolvers and keep the fastest one that answers."), "m-open-dns") +
      card("data", T("备份与恢复", "Backup & restore"), T("换手机前导出加密备份，在新设备上恢复。", "Export an encrypted backup before changing phones, and restore it on the new device."), "m-goto-backup"),
      `<button type="button" data-act="close">${T("完成", "Done")}</button>`) };

  DLG.update = () => { const s = S();
    return dlg(T("应用更新", "App updates"), `<p class="note" style="padding-top:0"><b class="mono">Weave Next 0.5.4 · Build 155</b></p>${swRow(T("自动检查更新", "Check automatically"), "autoCheck", T("只在打开应用时检查，每 24 小时最多一次。", "Checks only when you open the app, at most once every 24 hours."))}
      <p class="note">${s.checking ? '<span class="spin"></span>' : T("当前已是最新版本。", "You’re up to date.")}</p>`,
      `<button type="button" data-act="close">${T("关闭", "Close")}</button><button type="button" data-act="m-checkupd">${T("检查更新", "Check for updates")}</button>`) };

  DLG.licenses = () => dlg("Weave 0.5.4", `<section class="bar-sec"><h3>${T("内核版本", "Core version")}</h3><p>${T("内置 Mihomo 源码版本", "Bundled source pin: Mihomo")}</p><p class="mono small">e26714a181ac0e2fa803453c0a8e9a9ce94e31cb</p>
      <button type="button" class="tonal" data-act="m-corever">${T("读取运行版本", "Read from running core")}</button><p>${T("请先连接 Weave，再读取运行版本。", "Connect Weave to read the running core.")} ${T("版本号由运行中的内核报告，未校验二进制文件。", "Version reported by the running core; binary integrity is not checked here.")}</p></section>` +
    [["Weave", "GPL-3.0-or-later。你可以运行、研究、修改和重新分发；本软件不提供任何担保。", "GPL-3.0-or-later. You may run, study, modify and redistribute this software; it comes without warranty."],
      ["CMFA / Mihomo", "GPL-3.0。发行内核来自仓库锁定的源码提交，并记录构建补丁与 SHA-256。", "GPL-3.0. The released core comes from the repository-pinned source commit with build patches and SHA-256 recorded."],
      ["AndroidX", "Apache-2.0。用于 Android UI、生命周期和系统兼容。", "Apache-2.0. Used for Android UI, lifecycle and platform compatibility."],
      [T("系统相机 / ZXing", "System camera / ZXing"), "相机扫码使用系统相机预览；二维码内容由随包 ZXing 本机识别，Weave 不把二维码内容发送到自己的服务器。", "QR scanning uses the system camera preview; bundled ZXing decodes it locally and Weave never sends the QR content to its servers."],
      [T("对应源码", "Source commit"), "每个公开发行版应在同一 GitHub Release 附近提供对应源码、构建说明、校验和与第三方清单。", "Each public release should provide matching source, build instructions, checksums and the third-party inventory near the same GitHub Release."],
      [T("发行配置", "Release profile"), "Android ARM64 版从 GitHub 检查更新，可在「应用更新」中关闭自动检查。安装包需手动下载，并在系统中确认安装。", "The Android ARM64 edition checks GitHub for updates. Turn off automatic checks in App updates. Download manually and confirm installation in Android."]]
      .map(([a, b, c]) => sec(a, T(b, c))).join(""), `<button type="button" data-act="close">${T("完成", "Done")}</button>`);

  DLG.datapath = () => dlg(T("VPN 数据路径说明", "VPN data path"), `<p class="note" style="padding-top:0">${T("Weave 会建立本地 VPN 接口，以便把设备流量交给你选择的规则和代理节点。", "Weave creates a local VPN interface so device traffic can follow your selected rules and proxy nodes.")}</p><ul class="bullets">` +
    [["服务边界", "Service boundary", "Weave 只提供本地客户端，不提供节点、线路、账号、托管 VPN 或集中式控制服务。", "Weave is a local client; it does not provide nodes, lines, accounts, hosted VPN access or a centralized control service."],
      ["本机访问", "Local access", "为执行按应用分流，Weave 会在设备内读取连接所属应用、DNS 请求和路由元数据。", "To route per app, Weave reads the owning app, DNS requests and routing metadata on the device."],
      ["不会上传", "Not uploaded", "当前版本不把访问域名、应用规则、节点凭据或流量记录发送到 Weave 服务器。", "This version does not send visited domains, app rules, node credentials or traffic records to Weave servers."],
      ["第三方可见性", "Third-party visibility", "你选择的订阅提供方、代理节点和目标网站仍可能看到连接所必需的元数据。", "The subscription provider, proxy nodes and sites you choose may still see the metadata a connection needs."]]
      .map(([a, b, c, d]) => `<li><b>${T(a, b)}</b><span>${T(c, d)}</span></li>`).join("") + "</ul>", `<button type="button" data-act="close">${T("关闭", "Close")}</button>`);

  DLG.hosts = () => dlg(T("私有 Hosts 预览", "Private Hosts preview"), `<div class="card"><div class="log">localhost        127.0.0.1
localhost        ::1
*.lan            ${T("跟随系统", "Follow system")}
router.lan       192.168.1.1</div></div>`);
  DLG.dnslive = () => dlg(T("检测当前解析", "Test active resolution"), state().conn === "on"
    ? `<div class="card"><div class="log">example.com  A     198.18.0.12  Fake-IP\nexample.com  AAAA  —\n${T("上游", "Upstream")}  ${name(DNS_P, S().dns)} · ${S().proto}</div></div>`
    : `<p class="note">${T("当前连接未返回结果", "The current connection returned no result")}</p>`);

  DLG.addRemote = () => { const s = S();
    return dlg(T("添加规则集", "Add rule set"), `<label class="search field"><input id="remoteurl" value="${esc(s.remoteUrl || "https://")}" inputmode="url" aria-label="URL" spellcheck="false"></label>
      ${chipGroup("rkind", [["domain", "域名列表", "Domain list"], ["ip", "IP 网段列表", "IP range list"], ["classic", "经典规则", "Classic rules"]])}
      ${chipGroup("rto", [["direct", "直连", "Direct"], ["proxy", "代理", "Proxy"], ["block", "阻止", "Block"]])}
      <p class="note">${T("你添加的 HTTPS 规则集，下载后逐条校验并记录 SHA-256；只在手动刷新时联网。", "HTTPS rule sets you add are validated entry by entry with a recorded SHA-256; they only go online when you refresh manually.")}</p>`,
      `<button type="button" data-act="close">${T("取消", "Cancel")}</button><button type="button" data-act="m-remoteadd">${T("添加规则集", "Add rule set")}</button>`) };

  DLG.addGroup = () => { const s = S(), g = s.gdraft;
    return dlg(T("新建策略组", "New group"), `<label class="search field"><input id="gname" value="${esc(g.name)}" placeholder="${T("名称（可选）", "Name (optional)")}" aria-label="${T("名称（可选）", "Name (optional)")}"></label>
      <p class="sec">${T("成员节点", "Member nodes")}</p>${NODES.map(n => `<button type="button" class="row opt" data-act="m-gmem" data-v="${esc(n.name)}" aria-pressed="${g.members.includes(n.name)}"><span class="box ${g.members.includes(n.name) ? "on" : ""}">${ico("check")}</span><span class="t"><b>${esc(n.name)}</b><small><span class="proto">${n.proto}</span></small></span></button>`).join("")}
      <p class="sec">${T("入口节点", "Entry node")}</p>${["", ...NODES.map(n => n.name)].map(n => `<button type="button" class="row opt radio-row" data-act="m-gentry" data-v="${esc(n)}" aria-pressed="${g.entry === n}"><span class="radio ${g.entry === n ? "on" : ""}"></span><span class="t"><b>${n ? esc(n) : T("不使用（普通策略组）", "None (plain group)")}</b></span></button>`).join("")}`,
      `<button type="button" data-act="close">${T("取消", "Cancel")}</button><button type="button" data-act="m-gsave" ${g.members.length ? "" : 'aria-disabled="true"'}>${T("保存", "Save")}</button>`) };

  /* ---------- 整页 ---------- */
  const PAGES = api.PAGES;
  PAGES.scenes = () => { const s = S(), k = s.scene, sc = s.scenes[k];
    const tabs = [["scene", "场景", "Scenes"], ["apps", "应用", "Apps"], ["dns", "DNS", "DNS"], ["test", "测速", "Tests"]].map(([t, z, e]) => `<button type="button" role="tab" data-act="m-chip" data-key="sceneTab" data-v="${t}" aria-selected="${s.sceneTab === t}">${T(z, e)}</button>`).join("");
    let body = "";
    if (s.sceneTab === "scene") body = `<div class="card">${`<button type="button" class="row plain" data-act="m-scene-on" role="switch" aria-checked="${sc.on}"><span class="t"><b>${T("启用此场景", "Use this scene")}</b><small>${T("仅连接期间生效，原设置保持不变。", "Applies while connected. Leaves your base settings intact.")}</small></span>${sw(sc.on)}</button>`}</div>`;
    else if (s.sceneTab === "apps") body = `<div class="card">${APPS.slice(0, 7).map(([n, p]) => { const v = sc.apps[p] || "follow";
      return `<button type="button" class="row" data-act="m-scene-app" data-v="${p}"><span class="avatar sm">${n[0]}</span><span class="t"><b>${n}</b><small>${p}</small></span><span class="rule-tag ${v === "follow" ? "proxy" : v}">${T(...LTO.find(x => x[0] === v).slice(1))}</span></button>` }).join("")}</div>`;
    else if (s.sceneTab === "dns") body = `<div class="card pad">${DNS_P.slice(0, 9).map(r => opt(sc.dns === r[0], T(r[1], r[2]), T(r[3], r[4]), `data-act="m-scene-set" data-key="dns" data-v="${r[0]}"`)).join("")}</div>`;
    else body = `<div class="card pad">${STRAT.map(r => opt(sc.strategy === r[0], T(r[1], r[2]), T(r[3], r[4]), `data-act="m-scene-set" data-key="strategy" data-v="${r[0]}"`)).join("")}</div>`;
    return `<div class="pg">${head(T("网络场景", "Network scenes"), "", `<button type="button" class="chip on" data-act="m-scene-save">${T("保存", "Save")}</button>`)}
      <div class="chips" role="group">${[["wifi", "Wi-Fi", "Wi-Fi"], ["mobile", "移动数据", "Mobile data"], ["metered", "计费 Wi-Fi", "Metered Wi-Fi"]].map(([t, z, e]) => `<button type="button" class="chip ${k === t ? "on" : ""}" data-act="m-chip" data-key="scene" data-v="${t}" aria-pressed="${k === t}">${T(z, e)}${s.scenes[t].on ? " ·" : ""}</button>`).join("")}</div>
      <div class="tabs" role="tablist">${tabs}</div>${body}</div>` };

  PAGES.remote = () => { const s = S();
    const list = s.remotes.map((r, i) => `<div class="row"><span class="tile">${ico("cloud")}</span><span class="t"><b>${esc(r.host)}</b><small>${T(...{ domain: ["域名列表", "Domain list"], ip: ["IP 网段列表", "IP range list"], classic: ["经典规则", "Classic rules"] }[r.kind])} · ${tLabel(r.to)} · ${T("未刷新", "Not refreshed")}</small></span><button type="button" class="back" data-act="m-remotedel" data-v="${i}" aria-label="${T("删除", "Delete")}">${ico("close")}</button></div>`).join("");
    return `<div class="pg">${head(T("远程规则集", "Remote rule sets"), T("仅为明确开启的签名集合自动刷新", "Only signed rule sets you select update automatically"),
      `<button class="round" type="button" data-act="m-nonet" aria-label="${T("全部刷新", "Refresh all")}">${ico("restore")}</button><button class="round" type="button" data-act="m-addremote" aria-label="${T("添加规则集", "Add rule set")}">${ico("plus")}</button>`)}
      ${list ? `<div class="card">${list}</div>` : empty(T("还没有规则集", "No rule sets yet"), T("添加 HTTPS 地址的域名列表、IP 网段列表或经典规则，选择直连、代理或阻止。应用规则仍然优先。", "Add a domain list, IP range list or classic rules from an HTTPS address and choose direct, proxy or block. App rules still come first."), "m-addremote")}</div>` };

  PAGES.groups = () => { const s = S();
    const list = s.groups.map((g, i) => `<div class="card group"><div class="row"><span class="tile">${ico("route")}</span><span class="t"><b>${esc(g.name)}</b><small>${g.entry ? T("链式代理", "Proxy chain") : T("策略组", "Group")} · ${g.members.length} ${T("个节点", "nodes")}</small></span><button type="button" class="back" data-act="m-gdel" data-v="${i}" aria-label="${T("删除", "Delete")}">${ico("close")}</button></div>
      <p class="chain mono">${[T("本机", "Device"), g.entry, g.members.join(" / "), T("网站", "Site")].filter(Boolean).map(esc).join(" → ")}</p></div>`).join("");
    return `<div class="pg">${head("Weave Chain", T("跨订阅组合节点；设置入口节点后成为链式代理", "Combine nodes across subscriptions; add an entry node to make a proxy chain"), `<button class="round" type="button" data-act="m-addgroup" aria-label="${T("新建策略组", "New group")}">${ico("plus")}</button>`)}
      ${list || empty(T("还没有自定义策略组", "No custom groups yet"), T("本机 → 入口节点 → 成员节点 → 网站。创建后可选作默认出口或用于应用分流。", "Device → entry node → member node → site. Use the group as your default exit or in an app rule."), "m-addgroup")}</div>` };

  PAGES.usage = () => { const remote = state().subs.filter(x => x.remote);
    const card = (x, i) => { const used = [18.4, 42.7, 7.9][i % 3], total = 100, left = total - used;
      return `<div class="card usage"><div class="row"><span class="tile">${ico("cloud")}</span><span class="t"><b>${esc(T(x.zh, x.en))}</b><small>${T("到期", "Expires")} 2027-0${i + 3}-01</small></span></div>
        <div class="meter"><i style="width:${used}%"></i></div><p class="note" style="padding-top:8px">${T("已用", "Used")} ${used} GB · ${T("剩余", "Remaining")} ${left.toFixed(1)} GB / ${total} GB</p></div>` };
    return `<div class="pg">${head(T("订阅用量", "Subscription usage"), "", remote.length ? `<button class="round" type="button" data-act="m-usagerefresh" aria-label="${T("刷新用量", "Refresh usage")}">${ico("restore")}</button>` : "")}
      ${remote.length ? remote.map(card).join("") : `<p class="note">${T("暂无远程订阅", "No remote subscriptions")}</p>`}</div>` };

  PAGES.backup = () => `<div class="pg">${head(T("备份与恢复", "Backup & restore"), T("PBKDF2 + AES-256-GCM 加密；Weave 无法找回忘记的密码", "PBKDF2 + AES-256-GCM encryption; Weave cannot recover a forgotten password"))}
    <div class="card pad"><label class="search field"><input id="bk1" type="password" autocomplete="new-password" placeholder="${T("备份密码", "Backup password")}" aria-label="${T("备份密码", "Backup password")}"></label>
      <p class="note" style="padding:4px 16px 0">${T("至少 8 个字符", "At least 8 characters")}</p>
      <label class="search field"><input id="bk2" type="password" autocomplete="new-password" placeholder="${T("再次输入（导出时）", "Repeat (for export)")}" aria-label="${T("再次输入（导出时）", "Repeat (for export)")}"></label>
      <div class="btns"><button type="button" class="primary half" data-act="m-export">${T("导出备份", "Export backup")}</button><button type="button" class="tonal half" data-act="m-nofile">${T("读取备份", "Open backup")}</button></div></div>
    <ul class="bullets card">${[["包含订阅、应用分流、默认出口、DNS 与路由设置、本地规则、远程规则集、自定义策略组和离线策略包。系统 HTTP 代理和局域网共享需要重新开启。", "Includes subscriptions, app routes, default exit, DNS and routing settings, local rules, remote rule sets, custom groups and offline policy packs. Re-enable the system HTTP proxy and LAN sharing separately."],
      ["已固定的规则集不随备份迁移。", "Pinned rule sets are not included in backups."], ["包含网络场景与域名策略，不迁移临时例外和受信任 Wi-Fi 标识。", "Includes network scenes and domain overrides. Temporary exceptions and trusted Wi-Fi identities stay on this device."]].map(x => `<li><span>${T(...x)}</span></li>`).join("")}</ul>
    <p class="label">WebDAV</p><div class="card">${row("cloud", "WebDAV", { plain: true, cls: "plain", act: "m-nonet" })}</div></div>`;

  PAGES.onboard = () => { const s = S(), st = state(), n = s.onboard;
    const steps = [["导入", "Import"], ["节点", "Node"], ["连接", "Connect"]].map(([z, e], i) => `<li class="${i + 1 <= n ? "on" : ""}"><i></i>${T(z, e)}</li>`).join("");
    const loom = `<svg class="ob-loom" viewBox="0 0 320 70" aria-hidden="true"><path d="M10 35c30-34 50-34 75 0s45 34 75 0 45-34 75 0 45 34 75 0" fill="none" stroke="currentColor" stroke-width="2"/><path d="M10 35c30 34 50 34 75 0s45-34 75 0 45 34 75 0 45-34 75 0" fill="none" stroke="currentColor" stroke-width="2"/>${[48, 122, 198, 272].map((x, i) => `<circle cx="${x}" cy="35" r="${i === n - 1 ? 7 : 6}" fill="${i < n ? "var(--primary)" : "var(--paper)"}" stroke="currentColor" stroke-width="2"/>`).join("")}</svg>`;
    let body;
    if (n === 1) body = `<p class="ob-n">01 / 03</p><h2 class="ob-h">${T("订阅已准备好", "Your subscription is ready")}</h2><p class="sub">${T("已有可用节点，可以继续。", "Usable nodes are ready. Continue when you like.")}</p>
      <p class="ok-pill">${ico("check")}${T("已有可用节点", "Usable nodes available")}</p>
      <div class="adds"><button class="tile-btn" type="button" data-act="addsub">${ico("link")}${T("链接", "Link")}</button><button class="tile-btn" type="button" data-act="nofile">${ico("qr")}${T("二维码", "QR code")}</button><button class="tile-btn" type="button" data-act="nofile">${ico("file")}${T("文件", "File")}</button></div>
      <div class="ob-foot"><button class="primary" type="button" data-act="m-ob" data-v="2">${T("下一步", "Next")}</button><button class="link" type="button" data-act="addsub">${T("导入其他订阅", "Import another subscription")}</button></div>`;
    else if (n === 2) { const has = st.auto || st.node;
      body = `<p class="ob-n">02 / 03</p><h2 class="ob-h">${T("选择一个节点", "Choose a node")}</h2><p class="sub">${T("选一条代理线路，之后随时可以更换。", "Choose a proxy route. You can change it anytime.")}</p>
      <div class="card">${row(has ? "check" : "exitRoute", has ? esc(api.exitName()) : T("还没有选择节点", "No node selected yet"), { act: "exit" })}</div>
      <p class="note"><b>${T("不确定选哪个？", "Not sure which one?")}</b><br>${T("也可以使用自动选择。", "Automatic selection works too.")}</p>
      <div class="ob-foot"><button class="primary" type="button" data-act="${has ? "m-ob" : "exit"}" data-v="3">${has ? T("下一步", "Next") : T("选择节点", "Choose node")}</button></div>` }
    else body = `<p class="ob-n">03 / 03</p><h2 class="ob-h">${T("准备连接", "Ready to connect")}</h2><p class="sub">${T("点击连接时，按需确认系统 VPN 授权。", "Tap Connect to confirm system VPN access when needed.")}</p>
      <div class="card"><div class="row"><span class="tile">${ico("shield")}</span><span class="t"><b>${T("权限在使用时确认", "Permissions when needed")}</b><small>${T("VPN 用于连接；相机仅扫码；通知可稍后设置。", "VPN for connections; camera only for scanning. Notifications can wait.")}</small></span></div></div>
      <div class="ob-foot"><button class="primary" type="button" data-act="m-obconnect">${T("连接", "Connect")}</button></div>`;
    return `<div class="pg onboard ${s.reduceMotion ? "still" : ""}"><div class="head ob-top">${n > 1 ? `<button class="back" type="button" data-act="m-ob" data-v="${n - 1}" aria-label="${T("返回", "Back")}">${ico("back")}</button>` : "<span></span>"}<button type="button" class="link" data-act="m-obskip">${T("跳过", "Skip")}</button></div>
      <ol class="ob-steps" aria-label="${T(`快速开始进度：第 ${n} 步，共 3 步`, `Quick start progress: step ${n} of 3`)}">${steps}</ol><div class="card ob-art">${loom}</div>${body}
      <button type="button" class="row plain ob-motion" data-act="m-sw" data-key="reduceMotion" role="switch" aria-checked="${s.reduceMotion}"><span class="t"><b>${T("减少动效", "Reduce motion")}</b></span>${sw(s.reduceMotion)}</button></div>` };

  /* ---------- 操作 ---------- */
  const redrawAll = () => { if (cur) redraw(); if (api.inSettings()) api.refreshCat(); else render() };
  Object.assign(api.ACT, {
    "m-open": e => api.showDlg(e.dataset.k),
    "m-page": e => go(state().tab, e.dataset.k),
    "m-pick": e => { S()[e.dataset.key] = e.dataset.v; if (e.dataset.key === "ip" && state().conn === "on") S().ipApplied = e.dataset.v; if (!e.dataset.keep) closeLayer(); redrawAll() },
    "m-chip": e => { S()[e.dataset.key] = e.dataset.v; if (e.dataset.key === "slot") S().compare = false; redrawAll() },
    "m-sw": e => { const k = e.dataset.key, s = S();
      if (k === "share" && !s.share && state().conn !== "on") { s.shareWarn = true; redraw(); return }
      s[k] = !s[k]; if (k === "share") { s.shareWarn = false; if (!s.share) s.pairing = false } redrawAll() },
    "m-flag": e => { S()[e.dataset.key] = !S()[e.dataset.key]; redraw() },
    "m-upd": e => { S().updDraft = +e.dataset.v; redraw() },
    "m-upd-save": () => { const s = S(); if (s.updDraft != null) s.upd = s.updDraft; s.updDraft = null; closeLayer(); redrawAll() },
    "m-notify": e => { S().notify = e.dataset.v === "1"; closeLayer(); redrawAll() },
    "m-nosys": nosys, "m-nofile": nofile, "m-nonet": noNet,
    "m-clip": () => toast(T("在线体验不会写入剪贴板", "The demo doesn’t write to the clipboard")),
    "m-dnsview": e => { S().dnsView = e.dataset.v; redraw() },
    "m-dnsset": e => { if (e.getAttribute("aria-disabled") === "true") return; S().dnsDraft[e.dataset.key] = e.dataset.v; if (e.dataset.key !== "dns" || S().dnsView === "probe") S().dnsView = "main"; redraw() },
    "m-dnsfake": () => { const d = S().dnsDraft; d.fake = !d.fake; redraw() },
    "m-dnsprobe": () => { const s = S(); if (s.dnsTest === "run") { clearTimeout(s.dnsTimer); s.dnsTest = null; redraw(); return } s.dnsTest = "run"; redraw(); s.dnsTimer = setTimeout(() => { s.dnsTest = "done"; if (cur === "dns") redraw() }, 1400) },
    "m-dnscancel": () => { const s = S(); s.dnsDraft = null; s.dnsView = "main"; closeLayer() },
    "m-dnssave": () => { const s = S(), d = s.dnsDraft;
      if (d.dns === "custom") { const v = ($("#dnscustom", layer)?.value || "").trim(); if (!/^(https|tls|quic):\/\/[^\s/]+/.test(v)) { toast(T("自定义 DNS 地址格式无效", "Invalid custom DNS address")); return } s.dnsCustom = v }
      Object.assign(s, { dns: d.dns, proto: d.proto, policy: d.policy, fake: d.fake }); s.dnsDraft = null; s.dnsView = "main"; closeLayer(); redrawAll() },
    "m-dnslive": () => api.showDlg("dnslive"), "m-hosts": () => api.showDlg("hosts"),
    "m-pairing": () => { S().pairing = !S().pairing; redraw() },
    "m-slot": e => { const s = S(); s.slots[s.slot][e.dataset.key] = e.dataset.v; redraw() },
    "m-compare": () => { S().compare = !S().compare; redraw() },
    "m-slotapply": () => { const s = S(), p = s.slots[s.slot], st = state();
      st.mode = p.mode; st.toggles.smart = p.smart === "on"; s.strategy = p.strategy; s.scope = p.scope; s.compare = false; closeLayer(); redrawAll();
      toast(T(`已应用方案 ${s.slot}`, `Preset ${s.slot} applied`)) },
    "m-localadd": () => { const s = S(), i = $("#localv", layer), v = i.value.trim();
      if (!valid(s.ltype, v)) { toast(T("请检查输入格式", "Check the format")); i.focus(); return }
      s.locals.push({ t: s.ltype, v, to: s.lto }); redraw(); $("#localv", layer)?.focus() },
    "m-localdel": e => { S().locals.splice(+e.dataset.v, 1); redraw() },
    "m-pack": () => { S().pack = true; redraw(); toast(T("已导入示例策略包", "Sample policy pack imported")) },
    "m-exch": e => { Object.assign(S(), { exch: e.dataset.v, exsigned: false, exerr: false }); redraw() },
    "m-exsign": () => { const s = S(), v = ($("#exreq", layer)?.value || "").trim(); s.exreq = v; if (v.length < 8) { s.exerr = true; toast(T("交换未完成，请检查代码或发起新请求。", "Could not finish the exchange. Check the code or start a new request.")); return } s.exsigned = true; redraw() },
    "m-excheck": () => { const s = S(); s.exresp = ($("#exresp", layer)?.value || ""); s.exerr = true; redraw() },
    "m-lang": e => { const v = e.dataset.v, st = state();
      if (e.dataset.off) { toast(T("在线体验只提供简体中文和英文", "The demo is available in Simplified Chinese and English only")); return }
      closeLayer(); api.setLang(v) },
    "m-checkupd": () => { const s = S(); s.checking = true; redraw(); setTimeout(() => { s.checking = false; if (cur === "update") redraw() }, 900) },
    "m-corever": () => toast(state().conn === "on" ? T("在线体验没有运行中的内核", "The demo has no running core") : T("请先连接 Weave，再读取运行版本。", "Connect Weave to read the running core.")),
    "m-goto-connect": () => { closeLayer(); go("connect") }, "m-goto-routing": () => { closeLayer(); go("routing") },
    "m-goto-backup": () => { closeLayer(); go(state().tab, "backup") },
    "m-open-share": () => { closeLayer(); api.showDlg("share") }, "m-open-dns": () => { closeLayer(); api.showDlg("dns") },
    "m-addremote": () => { Object.assign(S(), { rkind: S().rkind || "domain", rto: S().rto || "direct", remoteUrl: "https://" }); api.showDlg("addRemote") },
    "m-remoteadd": () => { const s = S(), v = ($("#remoteurl", layer)?.value || "").trim(); let u;
      try { u = new URL(v) } catch { u = null } if (!u || u.protocol !== "https:" || !u.hostname.includes(".")) { s.remoteUrl = v; toast(T("只接受 HTTPS 地址", "HTTPS addresses only")); return }
      s.remotes.push({ host: u.hostname + u.pathname.replace(/\/$/, ""), kind: s.rkind, to: s.rto }); closeLayer(); render() },
    "m-remotedel": e => { S().remotes.splice(+e.dataset.v, 1); render() },
    "m-addgroup": () => { S().gdraft = { name: "", members: [], entry: "" }; api.showDlg("addGroup") },
    "m-gmem": e => { const g = S().gdraft, v = e.dataset.v; g.name = $("#gname", layer)?.value || g.name; g.members = g.members.includes(v) ? g.members.filter(x => x !== v) : [...g.members, v]; redraw() },
    "m-gentry": e => { const g = S().gdraft; g.name = $("#gname", layer)?.value || g.name; g.entry = e.dataset.v; redraw() },
    "m-gsave": e => { if (e.getAttribute("aria-disabled") === "true") return; const s = S(), g = s.gdraft; g.name = ($("#gname", layer)?.value || "").trim() || `Chain ${s.groups.length + 1}`;
      g.members = g.members.filter(m => m !== g.entry); if (!g.members.length) { toast(T("至少选择一个成员节点", "Choose at least one member node")); return } s.groups.push(g); closeLayer(); render() },
    "m-gdel": e => { S().groups.splice(+e.dataset.v, 1); render() },
    "m-scene-on": () => { const s = S(); s.scenes[s.scene].on = !s.scenes[s.scene].on; render() },
    "m-scene-set": e => { const s = S(); s.scenes[s.scene][e.dataset.key] = e.dataset.v; render() },
    "m-scene-app": e => { const s = S(), a = s.scenes[s.scene].apps, order = ["follow", "direct", "block"]; a[e.dataset.v] = order[(order.indexOf(a[e.dataset.v] || "follow") + 1) % 3]; render() },
    "m-scene-save": () => toast(T("已保存", "Saved")),
    "m-usagerefresh": () => toast(T("未获取到服务商用量，已保留原数据。", "No usage returned. Previous figures kept.")),
    "m-export": () => { const a = $("#bk1").value, b = $("#bk2").value;
      if (a.length < 8) { toast(T("备份密码至少 8 个字符", "The backup password needs at least 8 characters")); $("#bk1").focus(); return }
      if (a !== b) { toast(T("两次输入的密码不一致", "The passwords don’t match")); $("#bk2").focus(); return }
      toast(T("在线体验不会生成文件", "The demo doesn’t create files")) },
    "m-ob": e => { S().onboard = +e.dataset.v; render(true, false) },
    "m-obskip": () => { S().onboard = 1; go("connect") },
    "m-obconnect": () => { S().onboard = 1; go("connect"); if (state().conn === "off") api.ACT.power() },
  });
  return api;
}
