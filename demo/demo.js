"use strict";
// Only fixed sample fixtures are used. Never process visitor addresses, probe endpoints, or persist activity.
const $ = id => document.getElementById(id);
const media = matchMedia("(prefers-color-scheme: dark)");
let themeOverride = null, lang = /^zh/i.test(navigator.language) ? 0 : 1;
const tr = (zh,en) => lang ? en : zh;
const nodes = [
 {name:["东京演示节点","Tokyo demo node"],tag:"NRT",ms:32,rate:18},
 {name:["新加坡演示节点","Singapore demo node"],tag:"SIN",ms:54,rate:12},
 {name:["法兰克福演示节点","Frankfurt demo node"],tag:"FRA",ms:108,rate:9}
];
const sc = [["正常网络","Online"],["受限网络","Limited"],["离线","Offline"]];
const views=[["连接","Connection"],["检测","Checks"],["记录","History"]];
const states={idle:["未连接","Disconnected"],connecting:["正在连接","Connecting"],connected:["已连接","Connected"],lost:["连接中断","Connection lost"]};
const symbols={
 home:'<path d="M4 13h3l2-6 4 11 2-6h5"/>',check:'<path d="M12 3 4 6v6c0 4 4 7 8 9 4-2 8-5 8-9V6z"/><path d="m8.5 12 2.3 2.2 4.8-5"/>',
 history:'<circle cx="12" cy="12" r="8"/><path d="M12 7v5l3 2"/>',sun:'<circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l2 2m10 10 2 2M19 5l-2 2M7 17l-2 2"/>',moon:'<path d="M20 14A8.8 8.8 0 0 1 10 4a8.7 8.7 0 1 0 10 10Z"/>',node:'<path d="M7 15 17 9"/><circle cx="5" cy="16" r="3"/><circle cx="19" cy="8" r="3"/>',ok:'<circle cx="12" cy="12" r="9"/><path d="m8 12 3 3 5-6"/>',fail:'<circle cx="12" cy="12" r="9"/><path d="M12 7v6m0 3v1"/>',none:'<circle cx="12" cy="12" r="9"/><path d="M8 12h8"/>'};
const icon=(name,w=18)=>'<svg class="ico" aria-hidden="true" width="'+w+'" height="'+w+'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">'+symbols[name]+'</svg>';
const N=()=>nodes[s.node], vtext=k=>k[lang], fresh=()=>({view:0,scene:0,node:0,state:"idle",events:[],elapsed:0,picker:false,probe:"ready",sample:[]});
let s=fresh(),timer=null,probeTimer=null;
const clearConn=()=>{clearTimeout(timer);timer=null};
const clearProbe=()=>{clearTimeout(probeTimer);probeTimer=null;s.probe="ready"};
function record(zh,en,dt=1){s.elapsed+=dt;s.events.unshift({at:s.elapsed,text:[zh,en]});s.events.length=Math.min(40,s.events.length)}
const clock=n=>[Math.floor(n/60),n%60].map(x=>String(x).padStart(2,"0")).join(":");
function logRows(limit){return s.events.slice(0,limit).map(e=>'<li class="logitem"><time>'+clock(e.at)+'</time><span>'+vtext(e.text)+'</span></li>').join("")||'<li class="empty">'+tr("还没有连接记录","No activity yet")+'</li>'}
function chooseNode(i){if(i===s.node){s.picker=false;return}clearConn();clearProbe();s.picker=false;s.node=i;s.state="idle";record("选择"+N().name[0],"Selected "+N().name[1]);}
function setScene(i){if(i===s.scene)return;s.scene=i;clearProbe();record("网络："+sc[i][0],"Network: "+sc[i][1]);if(i===2&&["connecting","connected"].includes(s.state)){clearConn();s.state="lost";record("网络离线，连接中断","Network offline; connection lost")}else if(s.state==="lost"&&i!==2){s.state="idle"}else if(s.state==="connected"){s.sample=sample()}}
function connect(){
 if(s.state==="connected"||s.state==="connecting"){let pending=s.state==="connecting";clearConn();clearProbe();s.state="idle";record(pending?"已取消连接":"已断开连接",pending?"Connection cancelled":"Disconnected");return}
 if(s.scene===2){s.state="lost";record("离线，无法连接","Offline; cannot connect");return}
 s.state="connecting";clearProbe();record("正在连接 · "+N().tag,"Connecting · "+N().tag);
 timer=setTimeout(()=>{timer=null;s.state="connected";s.sample=sample();if(s.probe==="needsTunnel")clearProbe();record("已连接 · "+N().tag,"Connected · "+N().tag,2);render();announce(vtext(states.connected))},520)
}
function runChecks(){
 if(s.probe==="running")return;
 if(s.state!=="connected"&&s.scene!==2){
  s.probe="needsTunnel";announce(tr("先连接，再检测","Connect first, then run checks"));return;
 }
 s.probe="running";probeTimer=setTimeout(()=>{probeTimer=null;s.probe="done";record("示例检测已完成","Demo checks complete",2);render();announce(tr("检测完成","Checks complete"))},430)}
const announce=t=>{$("notify").textContent=t};
const el=(id,html)=>{$(id).innerHTML=html};
function sample(){
 if(s.state!=="connected")return Array(22).fill(0);
 let k=s.scene===1?.38:1;
 return [2,1,4,3,6,7,4,8,5,9,8,12,7,11,10,13,9,8,12,10,11,12].map(v=>Math.round(v*N().rate*k/12))
}
const graph=(data)=>{let m=Math.max(5,...data),p=data.map((v,i)=>((i*500)/(data.length-1)).toFixed(1)+" "+(80-v/m*62).toFixed(1)).join(" L");return '<figure class="graph"><figcaption>'+tr("最近一次下载采样 · 示例","Last download sample · demo")+'</figcaption><svg class="chart" aria-hidden="true" viewBox="0 0 500 90" preserveAspectRatio="none"><path class="area" d="M0 85 L'+p+' L500 85Z"/><path d="M'+p+'"/></svg><div class="spark"><span>'+tr("近 20 秒","Last 20 s")+'</span><span>'+tr("峰值 ","Peak ")+Math.max(...data)+' Mb/s</span></div></figure>'};
function strand(){let active=s.state==="connected"||s.state==="connecting";
 let curves=active?["M12 74C70 73 96 111 161 69S229 29 284 75s93 23 134-2 66-2 90 0","M12 74C87 74 99 34 157 65s87 48 128 9 86-33 128-4 69 9 95 3","M12 74C74 72 95 91 153 76s92-42 131-9 95 41 137 11 64-5 87-5"]:["M12 74C82 73 115 121 174 88s75-58 113-30 96 59 142 22 63-11 79-7","M12 74C75 73 107 32 165 60s96 68 143 22 84-53 134-21 52 12 66 12","M12 74C78 71 105 97 157 77s91-34 138-7 97 26 139 3 50-4 74 0"];
 return '<svg class="strand '+s.state+'" viewBox="0 0 520 150" preserveAspectRatio="none" aria-hidden="true"><path class="rail" d="M12 74H508"/>'+curves.map((d,i)=>'<path class="l'+(i+1)+'" d="'+d+'"/>').join("")+'<circle class="endpoint" cx="12" cy="74" r="4"/><circle class="endpoint" cx="508" cy="74" r="4"/></svg>'
}
function connection(){const connected=s.state==="connected",unit=(str,u)=>str+(u?'<small>'+u+'</small>':"");
 const vals=connected?[unit(s.scene===1?N().ms*3:N().ms,"ms"),unit(sample().at(-1),"Mb/s"),unit(s.scene===1?"0.8":"2.4","Mb/s")]:["—","—","—"];
 return '<p class="kicker">'+tr("连接状态","Connection status")+'</p><div class="state '+s.state+'"><span class="indicator"></span><h2 id="viewTitle" tabindex="-1" class="big">'+vtext(states[s.state])+'</h2></div>'+strand()+'<div class="metrics">'+[[tr("延迟","Latency"),vals[0]],[tr("下载","Download"),vals[1]],[tr("上传","Upload"),vals[2]]].map(([a,b])=>'<div class="metric"><span class="label">'+a+'</span><span class="value">'+b+'</span></div>').join("")+'</div><div class="capsule"><button class="choice" id="pick" aria-expanded="'+s.picker+'" aria-controls="nodes">'+icon("node",20)+'<span><span class="label">'+tr("出口节点 · 切换","Exit node · change")+'</span><b>'+vtext(N().name)+'</b></span></button><button class="cta" id="power">'+(connected?tr("断开","Disconnect"):s.state==="connecting"?tr("取消","Cancel"):tr("连接","Connect"))+'</button></div><div class="picker" id="nodes" '+(s.picker?"":"hidden")+'>'+(s.picker?nodes.map((n,i)=>'<button id="n'+i+'" data-node="'+i+'" aria-pressed="'+(i===s.node)+'"><span class="dot"></span>'+vtext(n.name)+'<small>'+n.tag+'</small></button>').join(""):"")+'</div>'
}
function diagnostics(){
 const done=s.probe==="done",needsTunnel=s.probe==="needsTunnel",online=s.scene!==2,limited=s.scene===1,pending=s.probe==="running";
 const wait=tr("未检测","Not checked"),offline=tr("无网络","Offline"),unavailable=tr("不可用","Unavailable");
 const checks=[
 [tr("示例站点可达性","Demo site reachability"),!online?offline:limited?tr("部分可达","Partly reachable"):tr("可达","Reachable"),!online||limited?"fail":"ok"],
 [tr("出口 IPv4","Exit IPv4"),online?"203.0.113.24":unavailable,online?"ok":"none"],
 [tr("DNS 解析","DNS resolution"),!online?unavailable:limited?tr("超时","Timed out"):tr("成功","Resolved"),online?(limited?"fail":"ok"):"none"],
 [tr("内置网页 · WebRTC","In-app page · WebRTC"),!online?unavailable:limited?tr("未能判定","Inconclusive"):tr("未见公网地址","No public address seen"),online&&!limited?"ok":"none"]
 ];return '<div class="sectionhead"><h2 id="viewTitle" tabindex="-1">'+tr("网络与隐私","Network & privacy")+'</h2><button class="cta" id="run" '+(pending?'aria-disabled="true"':"")+'>'+(pending?tr("检测中…","Checking…"):done?tr("再次检测","Run again"):tr("运行检测","Run checks"))+'</button></div><dl class="checks">'+checks.map(([name,result,status])=>'<div class="check"><dt><span class="'+(done?status:"none")+'">'+icon(done?status:"none")+'</span>'+name+'</dt><dd>'+(done?result:pending?tr("进行中","Checking"):needsTunnel?tr("先连接","Connect first"):wait)+'</dd></div>').join("")+'</dl>'
}
function history(){return '<div class="sectionhead"><h2 id="viewTitle" tabindex="-1">'+tr("连接记录","Connection history")+'</h2></div>'+(s.sample.length?graph(s.sample):'<p class="empty">'+tr("暂无下载采样","No download samples yet")+'</p>')+'<ol>'+logRows(40)+'</ol>'}
function render(){
 let focus=document.activeElement?.id, dark=themeOverride??media.matches;
 document.documentElement.lang=lang?"en":"zh-CN";document.documentElement.dataset.mode=dark?"dark":"light";
 document.title=tr("连接工作台 · Weave 在线体验","Connection desk · Weave demo");
 $("badge").textContent=tr("在线体验","Interactive demo");$("skip").textContent=tr("跳至操作区","Skip to controls");
 $("lang").textContent=tr("English","中文");$("lang").lang=tr("en","zh-CN");el("theme",icon(dark?"sun":"moon"));$("theme").setAttribute("aria-label",dark?tr("切换浅色","Use light theme"):tr("切换深色","Use dark theme"));
 $("title").textContent=tr("连接工作台","Connection desk");$("disclosure").textContent=tr("本地模拟 · 不建立 VPN，也不检测你的网络。","Local simulation. No VPN connection or network checks on your device.");
 $("nav").setAttribute("aria-label",tr("体验导航","Demo navigation"));el("nav",views.map((v,i)=>'<button id="v'+i+'" data-view="'+i+'" '+(s.view===i?'aria-current="page"':"")+'>'+icon(["home","check","history"][i])+vtext(v)+'</button>').join(""));
 el("screen",[connection,diagnostics,history][s.view]());$("scenarioTitle").textContent=tr("网络场景","Network scenario");
 el("scenarios",sc.map((v,i)=>'<button class="scn" id="s'+i+'" data-scene="'+i+'" aria-pressed="'+(s.scene===i)+'"><span class="dot"></span>'+vtext(v)+'</button>').join(""));
 $("traceTitle").textContent=tr("本次记录","Session activity");el("recent",logRows(3));$("reset").textContent=tr("重置体验","Reset demo");
 if(focus&&$(focus)&&document.activeElement!== $(focus)&&document.activeElement===document.body)$(focus).focus({preventScroll:true})
}
document.addEventListener("click",e=>{
 const b=e.target.closest("button");if(!b||b.getAttribute("aria-disabled")==="true")return;
 let focus=null;
 if(b.dataset.view!==undefined){s.view=+b.dataset.view;s.picker=false;focus="viewTitle"}
 else if(b.dataset.scene!==undefined){setScene(+b.dataset.scene);announce(vtext(sc[s.scene]))}
 else if(b.dataset.node!==undefined){chooseNode(+b.dataset.node);focus="pick"}
 else switch(b.id){
 case "theme":themeOverride=!(themeOverride??media.matches);break;
 case "lang":lang=1-lang;break;
 case "reset":clearConn();clearProbe();s=fresh();announce(tr("已重置体验","Demo reset"));break;
 case "pick":s.picker=!s.picker;if(s.picker)focus="n"+s.node;break;
 case "power":connect();announce(vtext(states[s.state]));break;
 case "run":runChecks();break;
 }
 render();if(focus&&$(focus))$(focus).focus({preventScroll:true})
});
document.addEventListener("keydown",e=>{if(e.key==="Escape"&&s.picker){s.picker=false;render();$("pick").focus()}});
media.addEventListener("change",()=>{if(themeOverride===null)render()});
render();
