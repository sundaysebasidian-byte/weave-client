"""Actual native diagnostic evidence checker (source only, no Windows/network).
Parent retains exact ordinary919, full contained case/drain/IPC/viewport gates."""
import json,re
from pathlib import Path
from verify_knot_lifecycle import require,integer,n_eq,yes,no,identity,number,exact,sha,finite_rect,contains,png_dimensions,load_regular
from verify_recheck import visible_peer
STAGES=("consent-denied","split","dual-timeout","proxy-auth","stop","stale")
NAMES=("代理出口 IPv4","代理出口 IPv6","Google","YouTube","ChatGPT","Claude","X","TikTok","Netflix","Facebook","Disney+")
LABELS={
 "en":{"denied":"Allow access to the test websites first.","split":"The IPv4 proxy exit was confirmed; IPv6 was not. At least one website check passed. Both exit lookups use the same local proxy, not independent Windows IPv4/IPv6 tests.",
 "dual-timeout":"Neither exit IP was confirmed and no website check passed. Check the current proxy connection first; these are not independent tests of Windows IPv4 and IPv6.",
 "proxy-auth":"The proxy requires authentication before it can open an HTTPS tunnel. Check the active proxy configuration. Websites and exit addresses are unverified.",
 "stopped":"Test stopped. Unfinished checks have no conclusion.","historical":"Historical results: network or node changed. Run a new test.","incomplete":"Incomplete test","measured":"Measured at",
 "verified":"Verified","review":"Review needed","pending":"Not tested yet","ipv4":"Proxy exit IPv4","ipv6":"Proxy exit IPv6","timeout":"Connection timed out","connection":"Connection failed","auth":"Proxy authentication required","google":"Reachable · HTTP 204","redirect":"HTTP 302 · Redirect received; final service not verified","deniedHttp":"Server responded HTTP 403; access is not confirmed",
 "run":"Run tests","stop":"Stop","consent":"Allow this test to contact ipify and the listed websites","preview":"Preview redacted summary","summary":"Redacted diagnostic summary","cancel":"Cancel"},
 "zh":{"denied":"请先允许本次检测访问测试网站","split":"代理出口 IPv4 已确认，IPv6 未确认，且有网站通过检测。两项共用本地代理，不代表系统双栈状态。",
 "dual-timeout":"两个出口 IP 都未确认，且没有网站通过检测。请先检查当前代理连接；这不是对系统 IPv4 和 IPv6 的独立测试。",
 "proxy-auth":"代理需要身份验证，未建立 HTTPS 隧道。请检查当前代理配置；网站和出口状态仍未确认。",
 "stopped":"检测已停止，未完成项不作结论","historical":"历史结果：网络或节点已变化，请重新检测","incomplete":"检测未完成","measured":"检测时间",
 "verified":"已确认","review":"需复核","pending":"尚未检测","ipv4":"代理出口 IPv4","ipv6":"代理出口 IPv6","timeout":"连接超时","connection":"连接失败","auth":"代理要求身份验证","google":"可达 · HTTP 204","redirect":"HTTP 302 · 发生重定向，最终服务尚未验证","deniedHttp":"服务器已响应 HTTP 403，不代表解锁",
 "run":"开始检测","stop":"停止","consent":"允许本次访问 ipify 及下方网站进行检测","preview":"预览脱敏摘要","summary":"脱敏检测摘要","cancel":"取消"},
}
def check_rows(rows,stage,locale):
    L=LABELS[locale]
    if stage=="consent-denied":require(rows==[],"consent denied must not create evidence");return
    require(type(rows) is list and len(rows)==11 and [r["name"]for r in rows]==list(NAMES),"exact fixed diagnostic roster")
    for i,r in enumerate(rows):
        title=L["ipv4"] if i==0 else L["ipv6"] if i==1 else NAMES[i]
        pending=stage in ("stop","stale") and i!=0
        ev=(stage in ("split","stop","stale") and i==0)
        web=(stage=="split" and i==2)
        http=204 if web else (302 if stage=="split" and i==3 else 403 if stage=="split" and i>=4 else None)
        fail=None;detail=""
        if pending:detail="—"
        elif ev:detail="8.8.8.8"
        elif stage=="proxy-auth":fail="ProxyAuthentication";detail=L["auth"]
        elif (stage=="split" and i==1) or (stage=="dual-timeout" and i<2):fail="Timeout";detail=L["timeout"]
        elif stage=="dual-timeout":fail="Connection";detail=L["connection"]
        elif http==204:detail=L["google"]
        elif http==302:detail=L["redirect"]
        elif http==403:detail=L["deniedHttp"]
        else:raise ValueError("unexpected fixture row")
        require(r["title"]==title and r["pending"] is pending and r["exitVerified"] is ev and r["endpointVerified"] is web and
          (r["http"] is None if http is None else n_eq(r["http"],http)) and r["failure"]==fail and
          r["evidence"]==L["pending" if pending else "verified" if ev or web else "review"],"typed actual diagnostic row "+NAMES[i])
        require(type(r["details"]) is str and (r["details"]==detail if pending else bool(re.fullmatch(re.escape(detail)+r" · [0-9]+ ms",r["details"]))),"actual row detail text "+NAMES[i])
def view(v,owner,hwnd,locale,layout):
    require(n_eq(v["processId"],owner) and n_eq(v["hwnd"],hwnd) and v["locale"]==locale and v["layout"]==layout and v["theme"]=="Dark" and yes(v["connected"]) and yes(v["sameEndpoint"]),"actual contained diagnostic view")
    require(integer(v["tick"],1) and integer(v["rev"]),"actual time/revision")
    for k in ("historical","measured","consent","busy","active","tokenCancelled","runEnabled","stopEnabled","messageHitTest"):require(type(v[k]) is bool,"actual view flag "+k)
    for k in ("forbidden","requests","traceFailures"):require(n_eq(v[k],0),"actual closed diagnostic guard")
def check_summary(s,stage,locale):
    stale=stage=="stale"
    require(stage in ("split","stale") and s["stage"]==stage and s["historical"] is stale and s["measured"] is (not stale) and s["state"]==("Incomplete" if stale else "Completed") and integer(s["tick"],1),"actual safe summary state")
    text=s["text"].replace("\r\n","\n")
    require("8.8.8.8"not in text and "QA Good"not in text and "https://"not in text and "synthetic-"not in text,"actual safe summary raw private data leaked")
    lines=text.splitlines();header=["Weave Windows · diagnostic summary v2","historical="+("True" if stale else "False"),"historical_scope=at_preview"]
    require(lines[:3]==header and lines[3].startswith("previewed_at_utc=") and lines[4].startswith("completed_at_utc=") and (lines[4]=="completed_at_utc=unknown")==stale and lines[5]=="run_state="+s["state"] and lines[6]=="probe_path=shared_local_proxy; independent_system_ipv4_ipv6_test=False","actual safe summary metadata")
    require(re.fullmatch(r"ipv4_measured=True; present=True; failure=none; ms=[0-9]+",lines[7]) is not None,"actual summary v4 measured")
    require(lines[8]=="ipv6_measured=False; present=False; failure=none; ms=unknown" if stale else re.fullmatch(r"ipv6_measured=True; present=False; failure=Timeout; ms=[0-9]+",lines[8]) is not None,"actual summary v6 semantics")
    if stale:require(len(lines)==10,"pending rows in stopped historical summary")
    else:
        require(len(lines)==19,"completed summary website roster")
        for i,name in enumerate(NAMES[2:]):
            expected=f"{name}: "+("VERIFIED; http=204" if i==0 else "UNCONFIRMED; http=302" if i==1 else "UNCONFIRMED; http=403")
            require(re.fullmatch(re.escape(expected)+r"; ms=[0-9]+; failure=none",lines[9+i]) is not None,"actual safe website summary "+name)
    require(lines[-1]=="Snapshot only. No IP addresses, node/subscription names, credentials, fingerprints or raw errors. Not proof of leak-free networking.","actual summary scope disclaimer")

def check_stage(armed,done,row,ix,owner,hwnd,locale,layout,freq,prior_revision=None):
    stage=STAGES[ix-1];sig=f"diagnostic-{ix}-{stage}";L=LABELS[locale];partial=stage in ("stop","stale");denied=stage=="consent-denied";stale=stage=="stale"
    for o in (armed,done):require(o["stage"]==stage and n_eq(o["ordinal"],ix) and n_eq(o["frequency"],freq),"exact diagnostic operation identity")
    require(row["signal"]==sig and row["stage"]==stage,"exact stage action")
    a,f,stable=armed["view"],done["final"],done["stable"];view(a,owner,hwnd,locale,layout);view(f,owner,hwnd,locale,layout);view(stable,owner,hwnd,locale,layout)
    require(stable["tick"]-f["tick"]>=freq//10 and exact({k:v for k,v in f.items()if k!="tick"},{k:v for k,v in stable.items()if k!="tick"}),"actual late evidence observation")
    if prior_revision is not None:require(a["rev"]==prior_revision,"diagnostic revision continuity")
    require(no(a["consent"]) and no(a["active"]) and no(a["busy"]) and yes(a["runEnabled"]) and no(a["stopEnabled"]) and a["message"]=="","actual fresh consent/reset ready")
    require(no(f["consent"]) and no(f["active"]) and no(f["busy"]) and no(f["tokenCancelled"]) and yes(f["runEnabled"]) and no(f["stopEnabled"]) and f["rev"]==a["rev"]+int(stale),"actual final consent/control/caller drain")
    require(f["runState"]==("NotRun" if denied else "Incomplete" if partial else "Completed") and f["historical"] is stale and f["measured"] is (not partial and not denied),"actual diagnostic state")
    check_rows(f["rows"],stage,locale)
    require(f["message"]==(L["denied"] if denied else L["stopped"] if partial else "") and f["messageHitTest"] is bool(f["message"]) and number(f["messageOpacity"]) and f["messageOpacity"]==int(bool(f["message"])),"actual diagnostic message")
    if not denied:require(f["progress"]==L["stopped" if partial else stage],"actual user-facing diagnostic inference")
    if stale:require(f["evidence"]==L["historical"],"actual historical warning")
    elif partial:require(f["evidence"]==L["incomplete"],"actual incomplete evidence warning")
    elif not denied:require(f["evidence"].startswith(L["measured"]+" · "),"actual measured timestamp")
    require(n_eq(done["Actions"],0 if denied else 1) and n_eq(done["Runs"],0 if denied else 1) and n_eq(done["Active"],0) and n_eq(done["IndependentCancel"],0) and done["OuterCancelled"] is partial,"actual closed handler counts / outer cancellation")
    seen=done["seen"];require(type(seen) is list and len(set(seen))==len(seen) and set(seen)<=set(NAMES),"exact synthetic URI set")
    for k in ("issuedTick","invokeReturnedTick","ackTick"):require(integer(row[k],1),"driver timing schema")
    action=row["action"]
    require(integer(action["invokeStartTick"],1) and integer(action["invokeEndTick"],1) and row["issuedTick"]<=a["tick"]<=action["invokeStartTick"]<=action["invokeEndTick"]<=row["invokeReturnedTick"]<=row["ackTick"] and stable["tick"]<=row["ackTick"],"actual run action timestamps")
    if denied:
        require(seen==[] and n_eq(done["StartedTick"],0) and n_eq(done["EndedTick"],0) and n_eq(done["Held"],0) and n_eq(done["Cancelled"],0) and row["consent"] is None,"consent denial no actual request")
    else:
        started,ended=done["StartedTick"],done["EndedTick"]
        require(integer(started,1) and integer(ended,1) and action["invokeStartTick"]<=started<=ended<=f["tick"],"actual exact closed run interval")
        require(type(row["consent"]) is dict and row["consent"]["before"]=="Off" and row["consent"]["after"]=="On","actual explicit per-run consent")
        if partial:
            held=row["held"];require(type(held) is dict and held["stage"]==stage and n_eq(held["ordinal"],ix) and n_eq(held["frequency"],freq) and n_eq(held["StartedTick"],started),"actual held request identity")
            h=held["view"];view(h,owner,hwnd,locale,layout)
            check_rows(h["rows"],stage,locale)
            require(h["runState"]=="Running" and yes(h["busy"]) and yes(h["active"]) and yes(h["consent"]) and no(h["tokenCancelled"]) and yes(h["stopEnabled"]) and no(h["runEnabled"]) and n_eq(h["rev"],a["rev"]),"actual live held/partial state")
            require(integer(done["Held"],2) and done["Held"]<=3 and done["Held"]==done["Cancelled"]==len(seen)-1 and "代理出口 IPv4"in seen and integer(held["held"],2) and held["held"]<=done["Held"],"actual already held caller cancellations")
            resolve=row["resolveTick"]
            require(integer(resolve,1) and started<=h["tick"]<=resolve and resolve-started<freq*6 and ended-started<freq*7,"actual stop/invalidate before independent 8s IP deadline")
            if stale:
                require(row["stop"] is None and integer(done["invalidateBeforeTick"],1) and integer(done["invalidateAfterTick"],1) and resolve<=done["invalidateBeforeTick"]<=done["invalidateAfterTick"]<=f["tick"] and done["invalidateBeforeTick"]<=ended,"actual invalidate before stale caller cancellation")
            else:
                stop=row["stop"];require(type(stop) is dict and integer(stop["invokeStartTick"],1) and integer(stop["invokeEndTick"],1) and h["tick"]<=stop["invokeStartTick"]<=stop["invokeEndTick"]<=resolve and stop["invokeStartTick"]<=ended,"actual owned Stop precedes caller cancellation")
        else:
            require(row["held"] is None and row["stop"] is None and row["resolveTick"] is None and set(seen)==set(NAMES) and n_eq(done["Held"],0) and n_eq(done["Cancelled"],0),"complete exact eleven synthetic requests")
    if not stale:require(n_eq(done["invalidateBeforeTick"],0) and n_eq(done["invalidateAfterTick"],0),"unexpected invalidation")
    return f["rev"]

def action_peer(p,id,name,owner,frame):
    for v in (p["peer"],p["actual"]):visible_peer(v,owner,frame,id,"ControlType.Button",name);require(yes(v["enabled"]),"actual button disabled")
    require(p["peer"]["runtimeId"]==p["actual"]["runtimeId"] and all(p["peer"][k]==p["actual"][k]for k in ("left","top","width","height")),"actual button changed")
def shot(root,label,owner,hwnd,frame,expected_peer=None):
    p=json.loads(load_regular(root,label+".uia.json",262144).decode("utf-8-sig"))
    s=p.get("shot",p);raw=load_regular(root,label+".png",20*1024*1024);dims=png_dimensions(raw);r=finite_rect(frame)
    require(n_eq(s["ownedHwnd"],hwnd) and exact(s["frame"],frame) and n_eq(s["width"],dims[0]) and n_eq(s["height"],dims[1]) and dims==(r[2]-r[0],r[3]-r[1]) and s["sha256"]==sha(raw),"actual owned full screenshot")
    if expected_peer is not None:require(exact(p["peers"],[expected_peer]),"actual optical anchor bound")
    return p

def check_case(root,owner,hwnd,locale,layout):
    root=Path(root);L=LABELS[locale]
    def read(n,maxb=65536):return json.loads(load_regular(root,n,maxb).decode("utf-8-sig"))
    clock=read("diagnostic-lifecycle-checks.json",2097152);freq=clock["frequency"]
    require(integer(freq,1) and type(clock["rows"])is list and len(clock["rows"])==6,"exact diagnostic case roster")
    initial=read("viewport-initial.json");require(n_eq(initial["ownedHwnd"],hwnd) and n_eq(initial["frame"]["owner"],owner),"actual initial window")
    frame=initial["frame"];prior=None;prev_tick=0;prev_message="";shots=0
    lines=load_regular(root,"typed-refresh-native-trace.jsonl",2097152).decode("utf-8-sig").splitlines()
    trace=[x for l in lines if l.strip()for x in [json.loads(l)] if x["kind"] in ("actual-diagnostic-request","actual-diagnostic-request-end")]
    claimed=0
    for ix,row in enumerate(clock["rows"],1):
        stage=STAGES[ix-1];sig=f"diagnostic-{ix}-{stage}";a=read("app-"+sig+"-armed.json");done=read("app-"+sig+".json");f=done["final"]
        if stage in ("stop","stale"):require(exact(row["held"],read("app-"+sig+"-held.json")),"exact held app receipt")
        prior=check_stage(a,done,row,ix,owner,hwnd,locale,layout,freq,prior)
        require(row["issuedTick"]>=prev_tick,"ordered native operations");prev_tick=row["ackTick"]
        # Actual prior feedback dismissal uses the exact existing scoped UIA
        # receipt, no synthetic opacity override.
        clear=row["clearPrevious"];b,e=clear["before"],clear["after"]
        for x in (b,e):require(n_eq(x["ownedHwnd"],hwnd) and exact(x["frame"],frame) and len(x["messages"])<=1 and len(x["dismiss"])<=1,"actual prior feedback clear")
        require(all(not x["name"]for x in e["messages"]),"actual previous feedback remains")
        if any(p["name"]for p in b["messages"]):
            require(len(b["messages"])==len(b["dismiss"])==1 and b["messages"][0]["name"]==prev_message and b["messages"][0]["runtimeId"]!=b["dismiss"][0]["runtimeId"] and clear["action"]=="InvokeDismiss","actual exact prior message dismissal")
            visible_peer(b["messages"][0],owner,frame,"TypedQaMessage","ControlType.Text",prev_message)
            visible_peer(b["dismiss"][0],owner,frame,"MessageClose","ControlType.Button","Dismiss" if locale=="en" else "关闭提示")
        else:require(clear["action"]=="AlreadyClear","unnecessary toast action")
        prev_message=f["message"]
        action_peer(row["action"],"DiagnosticQaRun",L["run"],owner,frame)
        if row["consent"] is not None:visible_peer(row["consent"]["peer"],owner,frame,"DiagnosticQaConsent","ControlType.CheckBox",L["consent"])
        if row["stop"] is not None:action_peer(row["stop"],"DiagnosticQaStop",L["stop"],owner,frame)
        if stage=="consent-denied":
            require(row["rows"]==[] and row["progress"] is None,"consent denial no fake rows")
            visible_peer(row["message"],owner,frame,"TypedQaMessage","ControlType.Text",f["message"]);shot(root,sig,owner,hwnd,frame,row["message"]);shots+=1
        else:
            require(row["message"] is None and len(row["rows"])==3,"actual three key UIA diagnostic rows")
            visible_peer(row["progress"],owner,frame,"DiagnosticQaProgress","ControlType.Text",f["progress"]);shot(root,sig,owner,hwnd,frame,row["progress"]);shots+=1
            for i,p in enumerate(row["rows"]):
                require(n_eq(p["index"],i),"actual diagnostic row index")
                visible_peer(p["row"],owner,frame,f"DiagnosticQaRow-{i}","ControlType.ListItem")
                require(type(p["row"].get("viewportProof"))is dict and len(p["texts"])==3,"actual owned page scroll/three texts")
                bounds=p["row"];r=(bounds["left"],bounds["top"],bounds["left"]+bounds["width"],bounds["top"]+bounds["height"])
                for text,key in zip(p["texts"],("title","details","evidence")):
                    require(n_eq(text["pid"],owner) and text["type"]=="ControlType.Text" and no(text["offscreen"]) and identity(text["runtimeId"]) and text["name"]==f["rows"][i][key] and all(number(text[k])for k in ("left","top","width","height")) and text["width"]>0 and text["height"]>0 and contains(r,(text["left"],text["top"],text["left"]+text["width"],text["top"]+text["height"])),"actual row child text/physical clip")
                require(len(set(t["runtimeId"]for t in p["texts"]))==3,"actual row peers alias")
        if stage in ("split","stale"):
            summary=read("app-"+sig+"-summary.json",65536);check_summary(summary,stage,locale)
            require(exact(summary,row["summary"]["actual"]) and yes(row["summary"]["cancelInvoked"]),"actual summary closed with Cancel")
            pp=shot(root,sig+"-summary",owner,hwnd,frame);shots+=1
            action_peer(pp["open"],"DiagnosticQaPreview",L["preview"],owner,frame)
            for phase in ("before","after"):
                k=pp[phase];visible_peer(k["dialog"],owner,frame,"DiagnosticQaSummaryDialog","ControlType.Window",L["summary"])
                visible_peer(k["cancel"],owner,frame,k["cancel"]["id"],"ControlType.Button",L["cancel"])
                b=k["content"];require(n_eq(b["pid"],owner) and identity(b["runtimeId"]) and b["id"]=="DiagnosticQaSummaryText" and b["type"]=="ControlType.Text" and no(b["offscreen"]) and b["name"].replace("\r\n","\n")==summary["text"].replace("\r\n","\n") and len({k["dialog"]["runtimeId"],k["cancel"]["runtimeId"],b["runtimeId"]})==3,"exact owned full summary text")
            require(all(pp["before"][k]["runtimeId"]==pp["after"][k]["runtimeId"] and all(pp["before"][k][v]==pp["after"][k][v]for v in ("left","top","width","height"))for k in ("dialog","content","cancel")),"actual modal identity stable")
        else:require(row["summary"] is None,"unexpected summary preview")
        # Bind actual request/terminal marks per unique target. No claim a
        # simulated timeout consumed eight seconds; only true outer caller stop.
        events=[x for x in trace if x["value"]["stage"]==stage]
        require(len(events)==2*len(done["seen"]),"actual closed request trace count");claimed+=len(events)
        for name in done["seen"]:
            ev=[x for x in events if x["value"]["target"]==name]
            require(len(ev)==2 and ev[0]["kind"]=="actual-diagnostic-request" and ev[1]["kind"]=="actual-diagnostic-request-end","actual request order")
            st,en=ev[0]["value"],ev[1]["value"];held=stage in ("stop","stale") and name!="代理出口 IPv4"
            require(n_eq(st["ordinal"],ix) and n_eq(en["ordinal"],ix) and st["held"] is held and en["held"] is held and yes(st["outerPending"]) and en["outerCancelled"] is held and integer(st["begin"],1) and integer(en["tick"],1) and done["StartedTick"]<=st["begin"]<=en["tick"]<=done["EndedTick"],"actual synthetic request terminal timing/token")
    complete=read("app-diagnostic-lifecycle-complete.json")
    require(exact(complete,clock["complete"]) and n_eq(complete["stages"],6) and yes(complete["syntheticHttpOnly"]) and all(n_eq(complete[k],0)for k in ("forbidden","requests","traceFailures")) and claimed==len(trace) and shots==8,"actual full diagnostic evidence")
    return {"stages":6,"screenshots":8,"canonicalRequestEvents":claimed,"simulatedNetworkOnly":True}
if __name__=="__main__":
    import sys
    require(len(sys.argv)==6,"usage: actual-evidence-root pid hwnd locale layout")
    print(json.dumps(check_case(sys.argv[1],int(sys.argv[2]),int(sys.argv[3]),sys.argv[4],sys.argv[5]),sort_keys=True))
