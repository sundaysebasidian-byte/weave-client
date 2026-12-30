"""Actual native recheck raw controls, no network or Windows invocation.
Parent exact ordinary919, case process/job/IPC/hash gates separately mandatory."""
from pathlib import Path
import json,hashlib
from verify_knot_lifecycle import require,integer,n_eq,yes,no,number,identity,exact,sha,finite_rect,contains,png_dimensions,load_regular
STAGES=("cancel","checker-fault","stale-revision-success","stale-endpoint-success","stale-revision-fault","stale-endpoint-fault","success")
PENDING={"en":"Connectivity unconfirmed","zh":"网络待确认"}
# Exact independently pinned current shipping localization catalog; raw model Status is localized.
MODEL_STATUS={'en': {'reachable': 'Network connectivity verified', 'checking': 'Checking connectivity', 'revision': 'Network changed; waiting to verify connectivity', 'unchecked': 'Core running · Connectivity unconfirmed'}, 'zh': {'reachable': '网络连通性已确认', 'checking': '正在核验网络', 'revision': '网络已变化，等待重新确认', 'unchecked': '内核运行中 · 网络待确认'}}
MESSAGE={
"en":{"cancel":"Cancelled or timed out. For connection timeouts, check the core service and firewall. For subscription timeouts, check your network.","fault":"Network request failed. Check your connection and subscription URL. The original URL is hidden to protect credentials.","success":"Network connectivity verified"},
"zh":{"cancel":"操作已取消或超时。连接超时请检查核心服务及防火墙；订阅超时请检查当前网络。","fault":"网络请求失败，请检查连接与订阅地址。未展示原始请求地址，以保护订阅凭据。","success":"网络连通性已确认"}}
def expected(stage,locale):
    stale_rev=stage.startswith("stale-revision")
    stale_endpoint=stage in ("stale-endpoint-success","stale-endpoint-fault")
    success=stage=="success"
    fault=stage in ("checker-fault","stale-revision-fault","stale-endpoint-fault")
    cancel=stage=="cancel"
    msg=MESSAGE[locale]["cancel" if cancel else "fault" if fault else "success"] if cancel or fault or success else ""
    status=MODEL_STATUS[locale]["reachable" if success else "revision" if stale_rev else "unchecked"]
    return stale_rev,stale_endpoint,success,fault,cancel,msg,status

def check_view(v,owner,hwnd,locale,layout):
    require(n_eq(v["processId"],owner) and n_eq(v["hwnd"],hwnd) and v["locale"]==locale and v["layout"]==layout and v["theme"]=="Dark","exact actual view identity")
    require(integer(v["tick"],1) and integer(v["revision"]) and yes(v["connected"]),"actual synthetic view state")
    for k in ("sameEndpoint","busy","busyVisible","operationPending","operationCancelled","connectEnabled","messageHitTest"):require(type(v[k]) is bool,"actual view flag "+k)
    require(n_eq(v["port"],1),"exact unbound positive synthetic evidence sentinel")
    for k in ("forbidden","requests","traceFailures"):require(n_eq(v[k],0),"closed checker/trace fence")
    require(type(v["statusText"]) is str and v["statusText"] and type(v["message"]) is str and number(v["messageOpacity"]) and v["messageOpacity"] in (0,1),"actual UI message/status schema")
def check_semantics(armed,held,done,row,idx,owner,hwnd,locale,layout,freq,prior_revision=None):
    stage=STAGES[idx-1];sig=f"recheck-{idx}-{stage}"
    stale_rev,stale_ep,success,fault,cancel,msg,model_status=expected(stage,locale)
    for receipt in (armed,held,done):
        require(receipt["stage"]==stage and n_eq(receipt["ordinal"],idx) and n_eq(receipt["frequency"],freq),"exact operation receipt identity")
    require(row["stage"]==stage and row["signal"]==sig,"exact native action sequence")
    a,h,b,f,s=armed["baseline"],held["view"],done["beforeRelease"],done["final"],done["stable"]
    for v in (a,h,b,f,s):check_view(v,owner,hwnd,locale,layout)
    rev=a["revision"]
    if prior_revision is not None:require(rev==prior_revision,"consecutive same synthetic revision ledger")
    require(a["health"]=="Reachable" and a["modelStatus"]==MODEL_STATUS[locale]["reachable"] and yes(a["sameEndpoint"]) and no(a["busy"]) and no(a["operationPending"]) and yes(a["connectEnabled"]) and a["message"]=="","actual prepared baseline")
    require(h["health"]=="Checking" and h["modelStatus"]==MODEL_STATUS[locale]["checking"] and h["revision"]==rev and yes(h["sameEndpoint"]) and yes(h["busy"]) and yes(h["busyVisible"]) and yes(h["operationPending"]) and no(h["operationCancelled"]) and no(h["connectEnabled"]) and h["statusText"]==PENDING[locale],"actual held current checker/UI")
    for k in ("ActionCalls","ModelCalls","CheckerCalls"):require(n_eq(done[k],1),"exact once actual UI/model/checker")
    started,ended,released=done["StartedTick"],done["EndedTick"],done["ReleasedTick"]
    require(integer(started,1) and integer(ended,1) and integer(released) and ended>=started and ended-started<freq*20 and held["startedTick"]==started,"actual finite checker interval")
    for k in ("issuedTick","invokeReturnedTick","resolveTick","ackTick"):require(integer(row[k],1),"driver monotone timing type")
    require(row["issuedTick"]<=a["tick"]<=started<=h["tick"]<=row["resolveTick"]<=b["tick"]<=f["tick"]<=s["tick"]<=row["ackTick"] and row["issuedTick"]<=row["invokeReturnedTick"]<=row["resolveTick"] and ended<=f["tick"],"driver/app causal timestamps")
    terminal="caller-cancelled" if cancel else "fault" if fault else "returned-reachable"
    require(done["Terminal"]==terminal and done["Cancelled"] is cancel and done["EndedCallerCancelled"] is cancel,"exact actual checker outcome/caller token")
    if cancel:
        esc=row["escape"];require(type(esc) is dict and n_eq(esc["h"],hwnd) and n_eq(esc["pid"],owner) and n_eq(esc["frequency"],freq) and integer(esc["startTick"],1) and integer(esc["endTick"],1) and
            started<=h["tick"]<=esc["startTick"]<=ended and esc["startTick"]<=esc["endTick"]<=row["resolveTick"] and esc["startTick"]-started<freq*15 and n_eq(released,0),"actual foreground owned Escape precedes caller cancellation")
    else:
        require(row["escape"] is None and b["tick"]<=released<=ended,"actual controlled checker release")
    expected_health="Reachable" if success else "Unchecked"
    expected_rev=rev+int(stale_rev)
    for v in (f,s):
        require(v["health"]==expected_health and v["modelStatus"]==model_status and v["revision"]==expected_rev and v["sameEndpoint"] is (not stale_ep) and
            no(v["busy"]) and no(v["busyVisible"]) and no(v["operationPending"]) and no(v["operationCancelled"]) and yes(v["connectEnabled"]) and
            v["message"]==msg and number(v["messageOpacity"]) and v["messageOpacity"]==int(bool(msg)) and v["messageHitTest"] is bool(msg),"actual result, retirement, status feedback and busy drain")
        require((v["statusText"]!=PENDING[locale]) if success else (v["statusText"]==PENDING[locale]),"actual status pill current evidence")
    require(s["tick"]-f["tick"]>=freq//10,"actual late publication observation interval")
    if stale_rev or stale_ep:
        require(b["health"]=="Unchecked" and b["modelStatus"]==model_status and b["revision"]==expected_rev and b["sameEndpoint"] is (not stale_ep),"actual stale evidence invalidated before checker release")
    marks=done["statuses"];require(type(marks) is list and len(marks)==2,"exact actual model notification count")
    first,last=marks
    require(integer(first["tick"],1) and a["tick"]<=first["tick"]<=started and first["health"]=="Checking" and first["status"]==MODEL_STATUS[locale]["checking"] and n_eq(first["revision"],rev) and yes(first["sameEndpoint"]),"actual checking notification before checker")
    require(integer(last["tick"],1) and last["tick"]>=h["tick"] and last["tick"]<=f["tick"] and last["health"]==expected_health and last["status"]==model_status and n_eq(last["revision"],expected_rev) and last["sameEndpoint"] is (not stale_ep),"actual final/current notification only")
    if stale_rev or stale_ep:require(last["tick"]<=released,"old checker notified after newer evidence")
    else:require(last["tick"]>=ended,"terminal state notified before actual checker ended")
    return expected_rev

def visible_peer(p,owner,frame,expected_id,expected_type,expected_name=None):
    require(type(p) is dict and n_eq(p["pid"],owner) and identity(p["runtimeId"]) and p["id"]==expected_id and p["type"]==expected_type and no(p["offscreen"]),"actual visible owned semantic peer")
    if expected_name is not None:require(p["name"]==expected_name,"actual exact localized peer")
    require(all(number(p[k]) for k in ("left","top","width","height")) and p["width"]>0 and p["height"]>0 and contains(finite_rect(frame),(p["left"],p["top"],p["left"]+p["width"],p["top"]+p["height"])),"actual peer physically clipped")
def check_peers(proof,v,held,owner,hwnd,frame):
    require(n_eq(proof["ownedHwnd"],hwnd),"same actual recheck HWND")
    visible_peer(proof["status"],owner,frame,"RecheckQaStatus","ControlType.Text",v["statusText"])
    c=proof["connect"];require(n_eq(c["pid"],owner) and identity(c["runtimeId"]) and c["id"]=="TypedQaConnect" and c["type"]=="ControlType.Button" and c["enabled"] is (not held),"actual Connect control enabled state")
    busy=proof["busy"];require(type(busy) is list and len(busy)<=1,"exact BusyBar uniqueness")
    if held:
        require(len(busy)==1,"actual held busy peer absent")
        visible_peer(busy[0],owner,frame,"RecheckQaBusy","ControlType.ProgressBar")
    else:require(all(yes(p["offscreen"]) and n_eq(p["pid"],owner) for p in busy),"actual busy peer remains visible")
    if v["message"]:visible_peer(proof["message"],owner,frame,"TypedQaMessage","ControlType.Text",v["message"])
    else:require(proof["message"] is None,"unexpected actual message peer")
def check_optical(root,label,proof,v,held,owner,hwnd,frame):
    for phase in ("before","after"):check_peers(proof[phase],v,held,owner,hwnd,frame)
    for k in ("status","message"):
        a,b=proof["before"][k],proof["after"][k]
        if a is not None:require(a["runtimeId"]==b["runtimeId"] and all(a[s]==b[s] for s in ("left","top","width","height")),"actual optical anchor drift")
    cap=json.loads(load_regular(root,label+".uia.json",262144).decode("utf-8-sig"))
    raw=load_regular(root,label+".png",20*1024*1024)
    dims=png_dimensions(raw);r=finite_rect(frame)
    require(n_eq(cap["ownedHwnd"],hwnd) and exact(cap["frame"],frame) and n_eq(cap["width"],dims[0]) and n_eq(cap["height"],dims[1]) and dims==(r[2]-r[0],r[3]-r[1]) and cap["sha256"]==sha(raw),"actual full physical screenshot")
    expected=[proof["before"]["status"]]+([proof["before"]["busy"][0]] if held else [])+([proof["before"]["message"]] if v["message"] else [])
    require(exact(cap["peers"],expected),"actual optical peers bound to captured PNG")

def check_case(root,owner,hwnd,locale,layout):
    root=Path(root)
    require(integer(owner,1) and integer(hwnd,1) and locale in MESSAGE and layout in ("wide","compact"),"expected case identity")
    def read(n,maxb=65536):return json.loads(load_regular(root,n,maxb).decode("utf-8-sig"))
    check=read("recheck-lifecycle-checks.json",2097152)
    require(integer(check["frequency"],1) and type(check["rows"]) is list and len(check["rows"])==7,"exact native seven operations")
    freq=check["frequency"]
    initial=read("viewport-initial.json");require(n_eq(initial["ownedHwnd"],hwnd) and n_eq(initial["frame"]["owner"],owner),"initial owned frame");frame=initial["frame"]
    prior_rev=None;prior_tick=0;prev_message="";shots=0
    trace=load_regular(root,"typed-refresh-native-trace.jsonl",2097152).decode("utf-8-sig")
    marks=[x for l in trace.splitlines() if l.strip() for x in [json.loads(l)] if x["kind"] in ("recheck-checker-entered","recheck-checker-ended")]
    require(len(marks)==14,"exact canonical checker trace")
    for i,row in enumerate(check["rows"],1):
        stage=STAGES[i-1];sig=f"recheck-{i}-{stage}"
        armed=read("app-"+sig+"-armed.json");held=read("app-"+sig+"-held.json");done=read("app-"+sig+".json")
        prior_rev=check_semantics(armed,held,done,row,i,owner,hwnd,locale,layout,freq,prior_rev)
        require(row["issuedTick"]>=prior_tick,"actual contiguous action order");prior_tick=row["ackTick"]
        b,a=row["clearPrevious"]["before"],row["clearPrevious"]["after"]
        for v in (b,a):require(n_eq(v["ownedHwnd"],hwnd) and exact(v["frame"],frame) and type(v["messages"]) is list and type(v["dismiss"]) is list and len(v["messages"])<=1 and len(v["dismiss"])<=1,"actual prior feedback clear identity")
        require(all(not p["name"] for p in a["messages"]),"actual previous feedback remains")
        if any(p["name"] for p in b["messages"]):
            require(len(b["messages"])==len(b["dismiss"])==1 and b["messages"][0]["name"]==prev_message and b["messages"][0]["runtimeId"]!=b["dismiss"][0]["runtimeId"] and row["clearPrevious"]["action"]=="InvokeDismiss","actual prior exact toast dismissal")
            visible_peer(b["messages"][0],owner,frame,"TypedQaMessage","ControlType.Text",prev_message)
            visible_peer(b["dismiss"][0],owner,frame,"MessageClose","ControlType.Button","Dismiss" if locale=="en" else "关闭提示")
        else:require(row["clearPrevious"]["action"]=="AlreadyClear","unexpected toast action")
        prev_message=done["stable"]["message"]
        for p in (row["actionPeer"],row["actualInvokePeer"]):visible_peer(p,owner,frame,"RecheckQaButton","ControlType.Button","Recheck network" if locale=="en" else "重新检测网络");require(yes(p["enabled"]),"actual action disabled")
        require(row["actionPeer"]["runtimeId"]==row["actualInvokePeer"]["runtimeId"] and all(row["actionPeer"][k]==row["actualInvokePeer"][k] for k in ("left","top","width","height")),"actual Recheck button changed before invoke")
        check_peers(row["heldPeers"],held["view"],True,owner,hwnd,frame);check_peers(row["finalPeers"],done["stable"],False,owner,hwnd,frame)
        for need,label,key,v,holding in [(stage=="cancel",sig+"-held","heldOptical",held["view"],True),(stage in ("cancel","checker-fault","stale-endpoint-success","success"),sig,"finalOptical",done["stable"],False)]:
            require((row[key] is not None) is need,"exact bounded optical roster")
            if need:check_optical(root,label,row[key],v,holding,owner,hwnd,frame);shots+=1
        enter,end=marks[2*(i-1):2*i]
        require(enter["kind"]=="recheck-checker-entered" and end["kind"]=="recheck-checker-ended","canonical checker trace order")
        ev,ex=enter["value"],end["value"]
        require(ev["stage"]==ex["stage"]==stage and n_eq(ev["ordinal"],i) and n_eq(ex["ordinal"],i) and n_eq(ev["revision"],armed["baseline"]["revision"]) and n_eq(ev["port"],1) and yes(ev["callerPending"]) and n_eq(ev["tick"],done["StartedTick"]) and n_eq(ex["tick"],done["EndedTick"]) and n_eq(ex["releaseTick"],done["ReleasedTick"]) and ex["terminal"]==done["Terminal"] and ex["callerCancelled"] is done["EndedCallerCancelled"],"actual canonical closed-checker trace binds receipt")
    complete=read("app-recheck-lifecycle-complete.json")
    require(exact(complete,check["complete"]) and n_eq(complete["stages"],7) and n_eq(complete["syntheticEvidencePort"],1) and all(n_eq(complete[k],0)for k in ("forbidden","requests","traceFailures")) and shots==5,"actual complete exact recheck gate")
    return {"operations":7,"actualOptical":5,"statusNotifications":14,"callerCancels":1,"staleOperations":4,"noNetwork":True}
if __name__=="__main__":
    import sys
    require(len(sys.argv)==6,"usage: evidence-root process-id hwnd locale layout")
    print(json.dumps(check_case(sys.argv[1],int(sys.argv[2]),int(sys.argv[3]),sys.argv[4],sys.argv[5]),sort_keys=True))
