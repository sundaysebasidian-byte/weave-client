"use strict";
const D=document, screen=D.getElementById("screen"), dock=D.getElementById("dock"), sheet=D.getElementById("sheet"), root=D.documentElement, notice=D.getElementById("notice");
const paths={home:"M3 11 12 3l9 8v9a1 1 0 0 1-1 1h-5v-7H9v7H4a1 1 0 0 1-1-1z",route:"M6 6a2 2 0 1 0 0 .1M18 18a2 2 0 1 0 0 .1M6 8v7a3 3 0 0 0 6 0V9a3 3 0 0 1 6 0v7",stack:"M4 4h16v6H4zM4 14h16v6H4zM7 7h.01M7 17h.01",gear:"m9 2-.8 3-2 .9L3 5.2 1.5 8l2.2 2v4l-2.2 2L3 19l3.2-.8 2 .9.8 3h4l.8-3 2-.9 3.2.8 1.5-3-2.2-2v-4l2.2-2L19 5.2l-3.2.7-2-.9-.8-3zM14 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0",globe:"M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0zM2 12h20M12 2c5 5 5 15 0 20-5-5-5-15 0-20z",spark:"M12 2l2.6 6.4L21 11l-6.4 2.6L12 20l-2.6-6.4L3 11l6.4-2.6zM20 2v4m-2-2h4",more:"M5 12h.01M12 12h.01M19 12h.01",power:"M12 2v10M7 5a8 8 0 1 0 10 0",chev:"m9 5 7 7-7 7",down:"m6 9 6 6 6-6",back:"M19 12H5m7 7-7-7 7-7",next:"M5 12h14m-7-7 7 7-7 7",plus:"M12 5v14M5 12h14",search:"M16 10a6 6 0 1 1-12 0 6 6 0 0 1 12 0m-1 5 5 5",wifi:"M2 8a16 16 0 0 1 20 0M5 12a11 11 0 0 1 14 0m-11 4a5 5 0 0 1 8 0m-4 4h.01",lock:"M6 10h12v10H6zM9 10V6a3 3 0 0 1 6 0v4m-3 4v2",arrows:"M4 8h15l-3-3m4 11H5l3 3",shield:"M12 2 4 5v7c0 5 3.5 8 8 10 4.5-2 8-5 8-10V5zM12 3v18M4 11h16",meter:"M5 18a9 9 0 1 1 14 0zM12 14l4-5",log:"M4 5h16M4 12h16M4 19h16M9 3v4m6 3v4m-7 3v4",history:"M4 12a8 8 0 1 0 4-7L4 8m0-5v5h5m3 0v5l3 2",check:"m5 12 4 4L19 6",eye:"M2 12s4-7 10-7 10 7 10 7-4 7-10 7-10-7-10-7zm13 0a3 3 0 1 1-6 0 3 3 0 0 1 6 0",cloud:"M6 19a4 4 0 0 1-1-8 6 6 0 0 1 11-3 5 5 0 0 1 0 11zm6-8v5m-3-2 3 3 3-3",phone:"M6 2h12v20H6zM11 18h2",code:"M8 5 2 12l6 7m8-14 6 7-6 7",close:"m6 6 12 12M18 6 6 18"};
const ico=(key)=>'<svg class="icon" aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="'+(key==="more"?"3":"2")+'" stroke-linecap="round" stroke-linejoin="round"><path d="'+paths[key]+'"/></svg>';
const nav=[["home","Connect","连接","home"],["routes","Routing","分流","route"],["subs","Subscriptions","订阅","stack"],["settings","Settings","设置","gear"]];
const modes={rule:["Rule","规则","route"],direct:["Direct","直连","next"],global:["Global","全局","globe"]};
const skins=[["light","Minimal · Light mode","极简风 · 浅色模式","#fafafa","#2d4757"],["green","Minimal · White green","极简风 · 白绿","#f9fff9","#286422"],["dark","Minimal · Dark mode","极简风 · 深色模式","#141b21","#c1d8e8"],["ink","Minimal · Ink","极简风 · 水墨","#fff","#18191a"],["paper","Minimal · Paper","极简风 · 素纸","#f1e9dc","#d8947c"]];
const languages={en:["English","English"],zh:["Simplified Chinese","简体中文"]};
const samples=[["Tokyo 01","🇯🇵",74],["Singapore 01","🇸🇬",51],["Los Angeles 01","🇺🇸",138]];
const defaults=()=>({view:"home",detail:null,mode:"direct",connection:"off",node:null,imported:false,skin:"light",lang:navigator.language.toLowerCase().startsWith("zh")?"zh":"en",reduce:false,langChoice:false,diag:"idle",diagTab:"overview",record:false,rules:{proxy:[],direct:[],block:[]},dns:0,ip:0,strategy:0,events:[],links:[],settingsQuery:""});
let s=defaults(), modal=null, modalBack=null, connectionTimer=0, diagnosticTimer=0, noticeTimer=0;
const tr=(en,zh)=>s.lang==="zh"?zh:en;
const esc=(x)=>String(x).replace(/[&<>"']/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[c]));
const modeLabel=()=>tr(...modes[s.mode].slice(0,2)), skin=()=>skins.find(x=>x[0]===s.skin), selected=()=>s.node===null?null:samples[s.node];
const scriptAction=(act,nds="")=>' data-action="'+act+'" '+nds;
const tile=(key,cl="")=>'<span class="tile '+cl+'">'+ico(key)+'</span>';
const round=(key,label,act)=>'<button class="round" type="button" aria-label="'+esc(label)+'"'+scriptAction(act)+'>'+ico(key)+'</button>';
function row(key,title,act,opt={}){const a=esc(title), sub=opt.sub?'<small class="sub">'+esc(opt.sub)+'</small>':"", right=opt.end?'<span class="end">'+esc(opt.end)+'</span>':"", end=opt.tail??'<span class="chev">'+ico("chev")+'</span>', badge=key?tile(key,opt.tone??"faint"):"";return '<button type="button" class="row" '+scriptAction(act,opt.attr??"")+'>'+badge+'<span class="grow">'+a+sub+'</span>'+right+end+'</button>'}
const primary=(title,act,icon,unavailable=false)=>
 '<button type="button" class="primary"'+scriptAction(act)+(unavailable?' aria-disabled="true"':"")+'>'+
 (icon?ico(icon):"")+esc(title)+'</button>';
const txt=(title,act)=>'<button type="button" class="text-action"'+scriptAction(act)+'>'+esc(title)+'</button>';
function exitText(){return s.mode==="direct"?tr("Direct","直连"):selected()?.[0]??tr("No exit selected","尚未选择出口")}
function exitSub(){return s.mode==="direct"?tr("Not used in direct mode","直连模式下不使用出口"):selected()?tr("Example subscription","示例订阅"):tr("Choose an exit","选择出口")}
function weave(){const status=s.connection;return '<div class="weave '+(status==="on"?"is-on":status==="pending"?"connecting":"")+'" aria-hidden="true"><svg viewBox="0 0 390 215" preserveAspectRatio="none"><defs><pattern id="weave-grid" width="13" height="200" patternUnits="userSpaceOnUse"><path d="M1 0v200" fill="none" stroke="currentColor" opacity=".055"/></pattern><linearGradient id="weave-fade" x2="0" y2="1"><stop stop-color="white" stop-opacity="0"/><stop offset=".26" stop-color="white"/><stop offset=".76" stop-color="white"/><stop offset="1" stop-color="white" stop-opacity="0"/></linearGradient><mask id="weave-mask"><rect width="390" height="215" fill="url(#weave-fade)"/></mask></defs><rect width="390" height="215" mask="url(#weave-mask)" fill="url(#weave-grid)"/><path class="thread" d="M0 112 C63 151 112 77 190 94 S285 139 390 104"/><path class="thread" d="M0 103 C54 85 76 138 138 118 S195 93 229 103 S296 143 390 103"/><path class="thread" d="M0 129 C105 118 139 80 222 85 S332 110 390 124"/></svg></div>'}
function metric(labels,values,units=[]){return '<div class="metrics">'+labels.map((l,i)=>'<div><span class="name">'+l+'</span><strong>'+values[i]+(units[i]?' <small>'+units[i]+'</small>':"")+'</strong></div>').join("")+'</div>'}
function home(){
const on=s.connection==="on", pending=s.connection==="pending", word=on?tr("Connected","已连接"):pending?tr("Connecting","连接中"):tr("Disconnected","未连接"), detail=on?tr("Demo connected","示例连接"):pending?tr("Starting","正在启动"):tr("Ready","准备就绪"), act=on?tr("Disconnect","断开"):pending?tr("Cancel connection","取消连接"):tr("Connect","连接");
return '<header class="appbar"><b>Weave</b>'+round("more",tr("Connection actions","连接操作"),"actions")+'</header><div class="hero '+(on?"is-on":"")+'" aria-live="polite"><div class="eyebrow"><i class="dot"></i>'+detail+'</div><h1>'+word+'</h1><p class="hero-exit">'+esc(exitText())+'</p></div>'+weave()+metric([tr("Download","下载"),tr("Upload","上传"),tr("Latency","延迟")],on?["2.4","0.6",selected()?.[2]??31]:["—","—","—"],on?["MB/s","MB/s","ms"]:[])+'<div class="panel home-check">'+row("globe",tr("Network & privacy checks","网络与隐私检测"),"diagnostics")+'</div><div class="capsule"><button type="button" class="exit" data-action="exit" aria-label="'+tr("Choose exit","选择出口")+'">'+tile("route")+'<span><strong>'+esc(exitText())+'</strong><small class="sub">'+esc(exitSub())+'</small></span></button><button type="button" class="chip" data-action="mode" aria-label="'+tr("Routing mode","线路模式")+'">'+ico(modes[s.mode][2])+modeLabel()+'</button><span class="sep"></span><button type="button" class="power" data-action="power" aria-label="'+act+'" data-state="'+s.connection+'">'+ico("power")+'</button></div>'
}
function top(en,zh,tools=""){return '<div class="appbar"><span></span><div class="tools">'+tools+'</div></div><div class="titleline"><h1 class="page-title">'+tr(en,zh)+'</h1></div>'}
const ruleNames={proxy:["Proxy","代理"],direct:["Direct","直连"],block:["Block","阻止"]}, appNames=["Browser","Video","Mail"];
function ruleGroup(k,primary){
const head=row(null,tr(...ruleNames[k]),"rule:"+k,{end:primary&&s.rules[k].length===0?"":String(s.rules[k].length),tail:ico("plus")});
const records=s.rules[k].map(x=>'<div class="record">'+esc(x)+'</div>').join("");
return primary?'<div class="panel routegroup primary-group">'+head+'</div>'+records:head+records
}
function routes(){
let detail=s.mode==="direct"?'<div class="panel">'+row("next",tr("App rules are off in direct mode","直连模式下不使用应用规则"),"use-rules",{end:tr("Use rules","切回规则"),tail:"",tone:"bold"})+'</div>':"";
return '<section class="page"><div class="appbar"><span></span><div class="tools">'+round("eye",tr("Routing overview","分流概览"),"route-info")+round("plus",tr("Add rule","添加规则"),"rule")+'</div></div><div class="titleline"><h1 class="page-title">'+tr("Routing","分流")+'</h1><button class="chip blue" data-action="mode">'+modeLabel()+ico("down")+'</button></div><div class="content"><div class="panel">'+row("route",tr("Default exit","默认出口"),"exit",{sub:exitSub(),tail:s.mode==="direct"?'<span class="inactive-circle" aria-hidden="true"></span>':undefined})+'</div>'+metric(Object.values(ruleNames).map(x=>'<i class="dot"></i>'+tr(...x)),Object.values(s.rules).map(x=>x.length)).replace('class="metrics"','class="metrics route-count"')+detail+'<div class="panel">'+row("plus",tr("Add rule","添加规则"),"rule",{tail:""})+'</div>'+ruleGroup("proxy",true)+'<div class="panel routegroup secondary-group">'+ruleGroup("direct",false)+ruleGroup("block",false)+'</div>'+'</div></section>'
}
function subs(){
let title=tr("Add subscription","添加订阅"), list=s.imported?'<div class="panel">'+row("stack",tr("Example subscription","示例订阅"),"sub-detail",{sub:tr("3 nodes","3 个节点")})+'</div>':"";
return '<section class="page">'+top("Subscriptions","订阅",txt(tr("New SOCKS5 node","新建 SOCKS5 节点"),"manual"))+'<div class="content">'+list+'<div class="panel pad intro">'+tile("cloud")+'<h2 class="itemtitle">'+(s.imported?title:tr("No subscriptions yet","还没有订阅"))+'</h2><span class="sub">'+tr("Add a subscription link, file or QR code","通过链接、文件或二维码添加订阅")+'</span>'+primary(title,"import","plus")+'<hr><p class="label">'+tr("Other ways to import","其他导入方式")+'</p>'+row("arrows",tr("Migrate from another client","从其他客户端迁移"),"migrate",{tone:"sage"})+row("wifi",tr("Transfer subscriptions","传输订阅"),"transfer",{tone:"sage"})+'</div><p class="footnote">'+ico("lock")+tr("Sample data only. No subscription URLs are collected.","仅用示例数据，不收集订阅链接。")+'</p></div></section>'
}
const choices={dns:[["Mainland privacy","国内隐私"],["System DNS","系统 DNS"],["Encrypted DNS","加密 DNS"]],ip:[["IPv4 + IPv6","IPv4 + IPv6"],["IPv4 only","仅 IPv4"],["IPv6 only","仅 IPv6"]],strategy:[["Lowest latency","最低延迟"],["Stable first","优先稳定"],["Manual","手动选择"]]};
function swatches(){return '<div class="swatches">'+skins.map(([k,en,zh,a,b])=>'<button data-action="skin:'+k+'" aria-label="'+tr(en,zh)+'" aria-pressed="'+(s.skin===k)+'"><i style="--a:'+a+';--b:'+b+'"></i></button>').join("")+'</div>'}
function settingsGroups(){
const filter=(entries)=>entries.filter(e=>!s.settingsQuery||e.slice(1,3).some(v=>v.toLowerCase().includes(s.settingsQuery.toLowerCase())));
const groups=[
[["Appearance & language","外观与语言"],[
["spark","Appearance","外观","appearance",{end:tr(skin()[1],skin()[2])},swatches()],
["arrows","Exchange appearance","交换外观","exchange",{}],
["globe","Language","语言","language",{end:s.langChoice?tr(...languages[s.lang]):tr("Follow system · English","跟随系统 · 简体中文")}],
["spark","Reduce guide motion","减弱引导动画","motion",{sub:tr("Use instant transitions in the guide","引导页面使用即时转场"),tail:'<span class="switch '+(s.reduce?"on":"")+'"><i></i></span>',attr:'aria-pressed="'+s.reduce+'"'}]]],
[["DNS & connection","DNS 与连接"],[
["stack","DNS","DNS","dns",{end:tr(...choices.dns[s.dns])}],["globe","IPv4 / IPv6","IPv4 / IPv6","ip",{end:tr(...choices.ip[s.ip])}],["meter","Automatic node strategy","自动选节点策略","strategy",{sub:tr(...choices.strategy[s.strategy])}],["shield","Always-on VPN","始终开启 VPN","always",{}]]],
[["Tools","工具"],[
["globe","Network & privacy checks","网络与隐私检测","diagnostics",{}],["history","Recovery center","恢复中心","recovery",{}],["log","About","关于","about",{end:"v0.4.9"}]]]
];
let html=groups.map(([g,es])=>{es=filter(es);return es.length?'<h2 class="label">'+tr(...g)+'</h2><div class="panel">'+es.map(([ic,en,zh,act,opt,extra])=>row(ic,tr(en,zh),act,opt)+(extra??"")).join("")+'</div>':""}).join("");
D.getElementById("settings-groups").innerHTML=html||'<p class="label">'+tr("No matching settings","没有匹配的设置")+'</p>'
}
function settings(){return '<section class="page">'+top("Settings","设置")+'<div class="content"><label class="search">'+ico("search")+'<input id="search-settings" type="search" placeholder="'+tr("Search settings","搜索设置")+'" value="'+esc(s.settingsQuery)+'"></label><div id="settings-groups"></div></div></section>'}
const categories=[["shield","Local policy","本地策略"],["globe","IP egress","出口 IP"],["eye","Browser","浏览器"],["stack","Sites","站点"],["route","DNS","DNS"]];
function ev(title,result,width=0,act){return '<div class="panel evidence">'+(act?'<button class="evhead row" style="padding:0;min-height:40px" data-action="'+act+'">':'<div class="evhead">')+'<strong>'+esc(title)+'</strong><span class="sub">'+esc(result)+'</span>'+(act?'</button>':'</div>')+(width?'<div class="bar" aria-hidden="true"><b style="--measure:'+width+'%"></b></div>':"")+'</div>'}
function detailHead(title){return '<div class="detailbar"><button data-action="back" aria-label="'+tr("Back","返回")+'">'+ico("back")+'</button><h1>'+title+'</h1></div>'}
function diagnostics(){
let ready=s.diag==="ready", running=s.diag==="running";
let tabs=[["overview","Overview","概览"],["history","Link history","链路记录"],["policy","Local policy","本地策略"],["exit","IP egress","出口 IP"],["sites","Sites","站点"],["browser","Browser","浏览器"],["dns","DNS","DNS"]];
let parts='<div role="group" aria-label="'+tr("Diagnostic sections","检测分页")+'" class="diag-tabs">'+tabs.map(([k,e,z])=>'<button class="chip '+(s.diagTab===k?'blue':'')+'" data-action="diag-tab:'+k+'" aria-pressed="'+(s.diagTab===k)+'">'+tr(e,z)+'</button>').join("")+'</div>';
if(s.diagTab==="overview"){
parts+='<p class="sub diag-note">'+tr("Network results below use sample data. The browser does not make any test requests.","下方结果使用示例数据，网页不会发起网络检测。")+'</p>'+primary(running?tr("Checking…","检测中…"):tr("Run full check","运行完整检测"),"check",null,running)+ '<h2 class="sectionhead">'+tr("Evidence status","检测证据")+'</h2>'+categories.map(([ic,en,zh],i)=>ev(tr(en,zh),!ready?(i===0?"0/9":tr("Not tested","未检测")):[tr("8/9 clear","8/9 正常"),"203.0.113.24",tr("Inconclusive","未能判定"),tr("3 reachable","3 个可达"),tr("Resolved","解析成功")][i],ready?[88,100,0,82,100][i]:0,ready?"evidence:"+i:null)).join("")+'<button class="outline" data-action="summary">'+tr("Preview redacted summary","预览脱敏摘要")+'</button>'
}else if(s.diagTab==="history"){
parts+='<div class="panel">'+row("history",tr("Record on this device","记录在此设备"),"record",{tail:'<span class="switch '+(s.record?'on':'')+'"><i></i></span>',attr:'aria-pressed="'+s.record+'"'})+'</div>'+ (s.record&&s.links.length?'<h2 class="sectionhead">'+tr("Recent observations","最近记录")+'</h2>'+s.links.map(e=>'<p class="record">'+esc(tr(...e))+'</p>').join("")+txt(tr("Clear all history","清空记录"),"clear"):'<p class="sub">'+tr("No link observations yet","暂无链路记录")+'</p>')
}else if(s.diagTab==="policy"){
parts+='<h2 class="sectionhead">'+tr("Local policy","本地策略")+'</h2>'+ev(tr("Routing mode","线路模式"),modeLabel())+ev(tr("DNS configuration","DNS 配置"),tr(...choices.dns[s.dns]))+ev(tr("Always-on VPN","始终开启 VPN"),tr("Android only","仅限 Android"))
}
if(["exit","sites","browser","dns"].includes(s.diagTab)){
const labels={exit:["Exit IPv4","出口 IPv4"],sites:["Example sites","示例站点"],browser:["In-app browser","内置浏览器"],dns:["DNS resolution","DNS 解析"]};
const values={exit:"203.0.113.24",sites:tr("3 reachable","3 个可达"),browser:tr("Inconclusive","未能判定"),dns:tr("Resolved · 24 ms","解析成功 · 24 毫秒")};
parts+=ev(tr(...labels[s.diagTab]),ready?values[s.diagTab]:tr("Not tested","未检测"),ready&&s.diagTab!=="browser"?90:0);
}
return parts
}
const simple={connections:["Active connections","活跃连接"],logs:["Core log","核心日志"],recovery:["Recovery center","恢复中心"],about:["About","关于"]};
const detailViews={home:["connections","logs","recovery"],settings:["recovery","about"]};
let returningToParent=false;

function routeFragment(view,detail){
 if(detail)return `#${view}/${detail}`;
 return view==="home"?"":`#${view}`;
}
function writeRoute(view,detail,replace=false){
 const url=location.pathname+location.search+routeFragment(view,detail);
 if(replace)history.replaceState(null,"",url);
 else {
  // Only a detail opened here has a known parent entry to return to.
  const parent=detail&&!s.detail&&s.view===view?view:null;
  history.pushState({weaveDemoParent:parent},"",url);
 }
}
function showRoute(view,detail,focus=true){
 shut();
 if(view!==s.view)s.settingsQuery="";
 s.view=view;
 s.detail=detail;
 if(detail)s.diagTab="overview";
 render(focus);
}
function navigateTo(view,detail=null,replace=false){
 if(view!==s.view||detail!==s.detail)writeRoute(view,detail,replace);
 showRoute(view,detail);
}
function restoreRoute(initial=false){
 returningToParent=false;
 let [view,detail,extra]=location.hash.slice(1).split("/");
 if(!nav.some(([id])=>id===view)||extra!==undefined||(detail!==undefined&&!detailViews[view]?.includes(detail))){
  view="home";
  detail=null;
 }
 detail??=null;
 if(location.hash!==routeFragment(view,detail))writeRoute(view,detail,true);
 if(initial||view!==s.view||detail!==s.detail)showRoute(view,detail,!initial);
}

function details(){
let words=simple[s.detail], on=s.connection==="on", title=tr(...words), body="";
if(s.detail==="connections")body=ev(tr("Demo connection","示例连接"),on?exitText():tr("Not connected","尚未连接"));
if(s.detail==="logs")body=s.events.length?s.events.map(e=>'<p class="record">'+esc(tr(...e))+'</p>').join(""):'<p class="sub">'+tr("No log entries","暂无日志")+'</p>';
if(s.detail==="recovery")body=ev(tr("Connection state","连接状态"),on?tr("Connected","已连接"):tr("Disconnected","未连接"))+primary(tr("Network & privacy checks","网络与隐私检测"),"diagnostics");
if(s.detail==="about")body='<div class="panel pad"><strong>Weave Next</strong><p class="sub">v0.4.9 · Android demo</p></div>';
return detailHead(title)+'<div class="detailbody">'+body+'</div>'
}
function render(change=false){
let y=change?0:screen.scrollTop, focus=D.activeElement?.dataset.action;
root.dataset.theme=s.skin==="dark"?"dark":"light";root.dataset.skin=s.skin;root.dataset.reduced=s.reduce;
root.lang=tr("en","zh-CN");D.title=tr("Weave · Android demo","Weave · 安卓体验");
D.getElementById("disclosure").textContent=tr("Interactive demo · Sample data only","交互体验 · 仅用示例数据");
D.getElementById("reset").textContent=tr("Reset","重置");
dock.innerHTML=nav.map(([id,en,zh,ic])=>'<button data-action="nav:'+id+'" '+(s.view===id?'aria-current="page"':"")+'>'+ico(ic)+'<span>'+tr(en,zh)+'</span></button>').join("");
screen.dataset.view=s.detail?"detail":s.view;
screen.innerHTML=s.detail?details():({home,routes,subs,settings})[s.view]();
if(s.view==="settings"&&!s.detail)settingsGroups();
screen.scrollTop=y;
if(!modal){if(change)screen.focus({preventScroll:true});else if(focus){let b=[...D.querySelectorAll("[data-action]")].find(e=>e.dataset.action===focus&&!sheet.contains(e));b?.focus({preventScroll:true})}}
}
const bubble=(words)=>{clearTimeout(noticeTimer);notice.textContent=words;noticeTimer=setTimeout(()=>{notice.textContent=""},2500)};
function showModal(which,from){if(!modal)modalBack=from??D.activeElement;modal=which;renderSheet();if(!sheet.open)sheet.showModal();sheet.querySelector("button")?.focus()}
function shut(){if(sheet.open)sheet.close();modal=null;if(modalBack?.isConnected)modalBack.focus({preventScroll:true});modalBack=null}
let pickPane="subs", pendingRule="proxy", pickedApp="Browser";
const listChoice=(label,selected,act,key)=>row(key,label,act,{tail:selected?ico("check"):"",attr:'aria-pressed="'+selected+'"'});
function focusSheetAction(action){
 if(!action)return;
 const button=[...sheet.querySelectorAll("button[data-action]")].find(el=>el.dataset.action===action);
 button?.focus({preventScroll:true});
}
function renderSheet(){
const focusedAction=sheet.contains(D.activeElement)?D.activeElement.dataset.action:null;
let title="", body="", last=tr("Cancel","取消"), parts=modal.split(":"), key=parts[0];
sheet.dataset.kind=key;
if(key==="actions"){
title=tr("Connection actions","连接操作");last=tr("Close","关闭");
body=row("route",tr("Change exit","切换出口"),"exit")+row("shield",tr("Network & privacy checks","网络与隐私检测"),"diagnostics")+row("arrows",tr("Active connections","活跃连接"),"connections",{sub:s.connection!=="on"?tr("Connect to view active connections.","连接后查看活跃连接。"):"",attr:s.connection!=="on"?"disabled":""})+row("log",tr("Core log","核心日志"),"logs")+row("history",tr("Recovery center","恢复中心"),"recovery")
}else if(key==="diagnostics"){
title=tr("Network & privacy checks","网络与隐私检测");body=diagnostics();last=tr("Done","完成")
}else if(key==="exit"){
title=tr("Default exit","默认出口");
body='<div class="segment"><button data-action="exit-pane:subs" aria-pressed="'+(pickPane==="subs")+'">'+tr("Subscriptions","订阅")+'</button><button data-action="exit-pane:policy" aria-pressed="'+(pickPane==="policy")+'">'+tr("Local policy","本地策略")+'</button></div>';
if(pickPane==="policy")body+=listChoice(tr("Direct","直连"),s.mode==="direct","set-mode:direct","next");
else if(!s.imported)body+='<p class="label">'+tr("Choose subscription","选择订阅")+'</p><p class="sub">'+tr("No usable subscription; import one or choose direct access first","没有可用订阅，请先导入或使用直连。")+'</p>'+txt(tr("Add example subscription","添加示例订阅"),"sample-exit");
else body+='<p class="label">'+tr("Example subscription","示例订阅")+'</p>'+samples.map(([n,f,ms],i)=>row("route",f+"  "+n,"node:"+i,{end:ms+" ms",tail:s.node===i?ico("check"):""})).join("")
}else if(key==="mode"){
title=tr("Routing mode","线路模式");body=Object.entries(modes).map(([k,[e,z,i]])=>listChoice(tr(e,z),s.mode===k,"set-mode:"+k,i)).join("")
}else if(key==="consent"){
title=tr("Connection request","连接请求");last=tr("Cancel","取消");body='<p class="sub">'+tr("Try the connection flow with sample data. No VPN will be started.","使用示例数据体验连接，不会启动 VPN。")+'</p>'+primary(tr("Connect","连接"),"confirm-connect","power")
}else if(key==="import"||key==="migrate"||key==="transfer"||key==="manual"){
title={import:tr("Add subscription","添加订阅"),migrate:tr("Migrate from another client","从其他客户端迁移"),transfer:tr("Transfer subscriptions","传输订阅"),manual:tr("New SOCKS5 node","新建 SOCKS5 节点")}[key];
body='<p class="sub">'+tr("Use the sample to try this screen. No files, QR codes, or server addresses are sent.","用示例体验此流程，不会发送文件、二维码或服务器地址。")+'</p>'+row("globe",tr("Subscription link","订阅链接"),"sample-preview")+row("stack",tr("Local file","本地文件"),"sample-preview")+row("code",tr("QR code","二维码"),"sample-preview")+primary(tr("Use example","使用示例"),"sample")
}else if(key==="sample-preview"){
title=tr("Import preview","导入预览");body='<p class="sub">'+tr("Example subscription · 3 nodes","示例订阅 · 3 个节点")+'</p>'+samples.map(([n,f,m])=>'<div class="record">'+f+" "+n+" · "+m+' ms</div>').join("")+primary(tr("Add subscription","添加订阅"),"sample")
}else if(key==="appearance"){
title=tr("Appearance","外观");body=skins.map(([k,e,z])=>listChoice(tr(e,z),s.skin===k,"skin:"+k,"spark")).join("")
}else if(key==="language"){
title=tr("Language","语言");body=Object.entries(languages).map(([k,v])=>listChoice(tr(...v),s.lang===k,"lang:"+k,"globe")).join("")
}else if(Object.hasOwn(choices,key)){
title={dns:"DNS",ip:"IPv4 / IPv6",strategy:tr("Automatic node strategy","自动选节点策略")}[key];
body=choices[key].map((v,i)=>listChoice(tr(...v),s[key]===i,"setting:"+key+":"+i,"check")).join("")
}else if(key==="rule"){
title=tr("Add rule","添加规则");body='<div class="segment">'+Object.entries(ruleNames).map(([k,n])=>'<button data-action="rule-kind:'+k+'" aria-pressed="'+(pendingRule===k)+'">'+tr(...n)+'</button>').join("")+'</div>'+appNames.map((app,i)=>listChoice(tr(app,["浏览器","视频","邮件"][i]),pickedApp===app,"rule-app:"+i,"phone")).join("")+primary(tr("Save rule","保存规则"),"save-rule")
}else if(key==="route-info"){
title=tr("Routing overview","分流概览");body=Object.entries(ruleNames).map(([k,v])=>row(null,tr(...v),"rule:"+k,{end:String(s.rules[k].length)})).join("")
}else if(key==="sub-detail"){
title=tr("Example subscription","示例订阅");body=samples.map(([n,f,m],i)=>row("route",f+"  "+n,"node:"+i,{end:m+" ms"})).join("")+txt(tr("Remove sample subscription","移除示例订阅"),"remove-sample")
}else if(key==="always"||key==="exchange"){
title=key==="always"?tr("Always-on VPN","始终开启 VPN"):tr("Exchange appearance","交换外观");
body='<p class="sub">'+(key==="always"?tr("Android system setting. Not changed by this demo.","这是 Android 系统设置，网页体验不会修改。"):tr("Appearance transfers are available in the Android app.","可在 Android 应用内传输外观。"))+'</p>'
}else if(key==="evidence"){
last=tr("Back","返回");
const id=Number(parts[1]);title=tr(...categories[id].slice(1));body='<p class="sub">'+tr("Simulated result","模拟结果")+'</p>'+[ev(tr("Checks passed","通过"),"8/9",88),ev(tr("Exit IPv4","出口 IPv4"),"203.0.113.24"),ev(tr("Browser scope","浏览器范围"),tr("Inconclusive","未能判定")),ev(tr("Reachability","可达性"),"3/3",100),ev(tr("DNS resolution","DNS 解析"),"24 ms",72)][id]
}else if(key==="summary"){
title=tr("Redacted summary","脱敏摘要");last=tr("Back","返回");
let unknown=tr("Not tested","未检测"), ready=s.diag==="ready";
body=ev(tr("Egress address","出口地址"),ready?tr("Redacted","已隐藏"):unknown)+ev(tr("Network tests","网络检测"),ready?"3/3":unknown,ready?100:0)+ev(tr("Browser scope","浏览器范围"),ready?tr("Inconclusive","未能判定"):unknown)
}
sheet.innerHTML='<h2 id="sheet-title">'+title+'</h2><div class="sheetchoices">'+body+'</div><footer>'+txt(last,"close")+'</footer>';
focusSheetAction(focusedAction);
}
function missingExit(){return s.mode!=="direct"&&!selected()}
function stopIfExitMissing(){
 if(!missingExit()||s.connection==="off")return;
 clearTimeout(connectionTimer);
 s.connection="off";
 s.events.unshift(["Demo connection stopped · no exit selected","示例连接已停止 · 尚未选择出口"]);
}
function setMode(k){s.mode=k;stopIfExitMissing();shut();render()}
function connected(){clearTimeout(connectionTimer);s.connection="pending";render();connectionTimer=setTimeout(()=>{s.connection="on";s.events.unshift(["Demo connection established","示例连接已建立"]);render()},610)}
function sampleAdded(exit){s.imported=true;if(exit){pickPane="subs";renderSheet();return}shut();render();bubble(tr("Example subscription added","已添加示例订阅"))}
function runAction(raw,el){
if(returningToParent)return;
let [k,v,w]=raw.split(":");
switch(k){
case "nav":s.settingsQuery="";navigateTo(v);break;
case "reset":clearTimeout(connectionTimer);clearTimeout(diagnosticTimer);clearTimeout(noticeTimer);shut();pickPane="subs";let lang=s.lang,langChoice=s.langChoice;s=defaults();s.lang=lang;s.langChoice=langChoice;writeRoute(s.view,s.detail,true);render(true);bubble(tr("Demo reset","体验已重置"));break;
case "close":
 if(modal==="summary"||modal?.startsWith("evidence:")){
  const opener=modal;
  showModal("diagnostics");
  focusSheetAction(opener);
 }else shut();
 break;
case "back":
 if(history.state?.weaveDemoParent===s.view){
  returningToParent=true;
  history.back();
 }else navigateTo(s.view,null,true);
 break;
case "actions":case "exit":case "mode":case "import":case "manual":case "migrate":case "transfer":case "appearance":case "language":case "dns":case "ip":case "strategy":case "route-info":case "sub-detail":case "summary":case "always":case "exchange":case "sample-preview":case "evidence":showModal(raw,el);break;
case "exit-pane":pickPane=v;renderSheet();sheet.querySelector('[data-action="'+raw+'"]').focus();break;
case "sample":sampleAdded(false);break;
case "sample-exit":sampleAdded(true);break;
case "remove-sample":s.imported=false;s.node=null;stopIfExitMissing();shut();render();break;
case "node":s.node=Number(v);if(s.mode==="direct")s.mode="rule";shut();render();break;
case "set-mode":setMode(v);break;
case "use-rules":setMode("rule");break;
case "power":if(s.connection==="off"){if(missingExit())showModal("exit",el);else showModal("consent",el)}else{let on=s.connection==="on";clearTimeout(connectionTimer);s.connection="off";if(on)s.events.unshift(["Demo disconnected","示例连接已断开"]);render()}break;
case "confirm-connect":shut();connected();break;
case "diagnostics":s.diagTab="overview";showModal("diagnostics",el);break;
case "connections":case "logs":case "recovery":case "about":navigateTo(s.view,k);break;
case "diag-tab":{const old=sheet.querySelector(".diag-tabs")?.scrollLeft??0;s.diagTab=v;renderSheet();const tabs=sheet.querySelector(".diag-tabs");tabs.scrollLeft=old;const active=tabs.querySelector('[aria-pressed="true"]');active?.focus({preventScroll:true});active?.scrollIntoView({block:"nearest",inline:"nearest"});break}
case "check":if(s.diag==="running")break;s.diag="running";renderSheet();diagnosticTimer=setTimeout(()=>{s.diag="ready";if(s.record)s.links.unshift(["Wi-Fi · Validated (sample)","Wi-Fi · 已验证（示例）"]);if(modal==="diagnostics")renderSheet()},500);break;
case "record":s.record=!s.record;if(!s.record)s.links=[];renderSheet();break;
case "clear":s.links=[];renderSheet();break;
case "skin":s.skin=v;shut();render();break;
case "lang":s.lang=v;s.langChoice=true;shut();render();break;
case "motion":s.reduce=!s.reduce;render();break;
case "setting":s[v]=Number(w);shut();render();break;
case "rule":pendingRule=v??"proxy";pickedApp="Browser";showModal("rule",el);break;
case "rule-kind":pendingRule=v;renderSheet();sheet.querySelector('[data-action="'+raw+'"]').focus();break;
case "rule-app":pickedApp=appNames[Number(v)];renderSheet();sheet.querySelector('[data-action="'+raw+'"]').focus();break;
case "save-rule":for(const g of Object.keys(s.rules))s.rules[g]=s.rules[g].filter(a=>a!==pickedApp);s.rules[pendingRule].push(pickedApp);setMode("rule");break;
}
}
D.addEventListener("click",e=>{const t=e.target.closest("[data-action]");if(t){runAction(t.dataset.action,t);return}if(e.target===sheet){const r=sheet.getBoundingClientRect();if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)shut()}});
sheet.addEventListener("cancel",e=>{e.preventDefault();shut()});
D.addEventListener("input",e=>{if(e.target.id==="search-settings"){s.settingsQuery=e.target.value;settingsGroups()}});
window.addEventListener("popstate",()=>restoreRoute());
window.addEventListener("hashchange",()=>restoreRoute());
restoreRoute(true);

// Android uses a horizontal pager and a draggable bottom dock. Preserve native vertical scroll.
let drag=null, muteClickUntil=0;
D.addEventListener("pointerdown",e=>{
 if(sheet.open||s.detail||e.button!==0||e.target.closest("input,.swatches"))return;
 const zone=e.target.closest("#dock")?"dock":e.target.closest("#screen")?"screen":null;
 if(zone)drag={id:e.pointerId,zone,x:e.clientX,y:e.clientY};
},{passive:true});
D.addEventListener("pointercancel",e=>{if(drag?.id===e.pointerId)drag=null},{passive:true});
D.addEventListener("pointerup",e=>{
 if(drag?.id!==e.pointerId)return;
 const d=drag;drag=null;
 const dx=e.clientX-d.x,dy=e.clientY-d.y, current=nav.findIndex(x=>x[0]===s.view);
 if(Math.abs(dx)<(d.zone==="dock"?20:64)||Math.abs(dx)<Math.abs(dy)*1.35)return;
 let ix=d.zone==="dock"?Math.floor((e.clientX-dock.getBoundingClientRect().left)/dock.clientWidth*nav.length):current+(dx<0?1:-1);
 ix=Math.max(0,Math.min(nav.length-1,ix));muteClickUntil=performance.now()+180;
 if(ix!==current)runAction("nav:"+nav[ix][0]);
},{passive:true});
D.addEventListener("click",e=>{if(e.detail!==0&&performance.now()<muteClickUntil&&e.target.closest("#screen,#dock")){e.preventDefault();e.stopImmediatePropagation()}},true);
