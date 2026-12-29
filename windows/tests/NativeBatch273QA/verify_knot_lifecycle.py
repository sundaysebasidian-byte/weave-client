"""Strict standalone affected native raw verifier. Parent still gates exact
ordinary919, actual app/driver Job/normal-close, complete IPC and other modes.
No invocation of Windows APIs and no fabricated native evidence."""
from pathlib import Path
import hashlib,json,math,struct,zlib
from collections import Counter,defaultdict

STAGES=("connecting","page-hidden","page-return","minimized","restored","compact","wide","hidden-transition","connected-return","idle")
HIDDEN={"page-hidden","minimized","compact","hidden-transition"}
RESUME={"page-return","restored","wide"}
FRAMES={"request","dequeue","start","finish","publish","reject"}
KINDS=FRAMES|{"timer","visible","hidden","unloaded","sealed"}
CATS=("request","dequeue","start","finish","publish","reject","timer")
def require(ok,msg):
    if not ok:raise ValueError(msg)
def integer(v,minv=0):return type(v) is int and v>=minv
def number(v):return type(v) in (int,float) and math.isfinite(v) and abs(v)<=10_000_000
def same_number(a,b,tolerance=.000001):return number(a) and number(b) and abs(a-b)<=tolerance
def identity(s):return type(s) is str and bool(s) and len(s)<=256
def yes(v):return v is True
def no(v):return v is False
def n_eq(v,w):return integer(v) and v==w
def sha(b):return hashlib.sha256(b).hexdigest()
def exact(a,b):return json.dumps(a,sort_keys=True,separators=(",",":"))==json.dumps(b,sort_keys=True,separators=(",",":"))

def check_ledger(ledger):
    freq=ledger["frequency"]; events=ledger["events"]
    require(integer(freq,1) and type(events) is list and 1<=len(events)<=8192,"ledger bounds/frequency")
    frame_rows={}; last_tick=0;last_id=0;last_ui_gen=0;sealed=None
    for i,e in enumerate(events,1):
        require(type(e) is dict and set(e)=={"seq","tick","kind","generation","frameId","frameGeneration","pixels","state","progress"},"exact event schema")
        require(n_eq(e["seq"],i) and integer(e["tick"],1) and e["tick"]>=last_tick and integer(e["generation"]),"event time/identity")
        last_tick=e["tick"];k=e["kind"];g=e["generation"];f=e["frameId"];fg=e["frameGeneration"]
        require(k in KINDS,"actual renderer fault or unexpected event")
        if k not in {"start","finish"}:
            require(g>=last_ui_gen,"UI generation regressed");last_ui_gen=g
        if sealed is not None:require(k in {"start","finish","reject"},"work after actual permanent close fence")
        if k in FRAMES:
            require(integer(f,1) and integer(fg) and fg<=g and integer(e["pixels"],160) and e["pixels"]<=1100 and
                    e["state"] in {"Idle","Connecting","Connected"} and number(e["progress"]) and 0<=e["progress"]<=1.01,"frame schema")
            payload=(fg,e["pixels"],e["state"],e["progress"])
            if k=="request":
                require(f==last_id+1 and f not in frame_rows and g==fg,"exact request identity");last_id=f
                frame_rows[f]=[payload,[k]]
            else:
                require(f in frame_rows and frame_rows[f][0]==payload,"unrequested or changed frame payload")
                row=frame_rows[f][1]
                expected=["request","dequeue","start","finish"]
                if k in {"dequeue","start","finish"}:
                    require(row==expected[:expected.index(k)],"frame order/duplicate")
                    if k in {"dequeue","start","finish"}:require(g==fg,"captured request generation")
                else:
                    require(row==expected,"terminal frame event before actual raster")
                    if k=="publish":require(g==fg,"stale generation published")
                row.append(k)
        else:
            require(n_eq(f,0) and type(fg) is int and fg==-1 and n_eq(e["pixels"],0) and e["state"] is None and e["progress"] is None,"nonframe event schema")
            if k=="sealed":require(sealed is None,"duplicate permanent fence");sealed=i
    require(sealed is not None,"actual permanent fence marker absent")
    require(all(len(row[1]) in (1,5) for row in frame_rows.values()),"dequeued raster not terminally drained")
    return freq,events

def snapshot(s,events):
    require(type(s) is dict and integer(s["eventCount"]) and s["eventCount"]<=len(events) and integer(s["tick"],1) and integer(s["generation"]),"snapshot bounds")
    prefix=events[:s["eventCount"]]
    if prefix:require(prefix[-1]["tick"]<=s["tick"],"snapshot precedes recorded event")
    if len(prefix)<len(events):require(s["tick"]<=events[len(prefix)]["tick"],"snapshot after missing ledger event")
    counts=Counter(e["kind"] for e in prefix)
    for k in CATS:require(n_eq(s[k],counts[k]),"snapshot counter differs from actual ledger: "+k)
    require(n_eq(s["fault"],0),"renderer fault")
    for k in ("visible","canRender","unloaded","sealedForClose","pending","worker","timerRunning","paintedPaletteCurrent","bitmap","animations"):
        require(type(s[k]) is bool,"snapshot flag type "+k)
    require(s["canRender"]==(s["visible"] and not s["unloaded"] and not s["sealedForClose"]),"effective render predicate")
    require(s["target"] in ("Idle","Connecting","Connected") and s["state"] in ("Idle","Connecting","Connected") and number(s["progress"]),"snapshot target")
    first=next((e for e in prefix if e["kind"]=="request" and e["generation"]==s["generation"]),None)
    last=next((e for e in reversed(prefix) if e["kind"]=="publish"),None)
    require(exact(s["firstRequest"],first) and exact(s["lastPublish"],last),"first/last actual frame marker mismatch")
    if s["paintedState"] is not None:
        require(last is not None and s["paintedState"]==last["state"] and n_eq(s["paintedGeneration"],last["frameGeneration"]),"painted frame provenance")
    else:require(type(s["paintedGeneration"]) is int and s["paintedGeneration"]>=-1,"paint generation schema")

def hidden_interval(begin,settled,observed,events,freq):
    for s in (begin,settled,observed):
        snapshot(s,events)
        require(no(s["visible"]) and no(s["canRender"]) and no(s["pending"]) and no(s["timerRunning"]),"hidden renderer still scheduled")
    require(begin["eventCount"]<=settled["eventCount"]<=observed["eventCount"] and begin["tick"]<=settled["tick"]<=observed["tick"],"hidden snapshot chronological order")
    for k in ("request","dequeue","publish","timer"):require(begin[k]==settled[k]==observed[k],"new hidden work")
    for k in ("start","finish","reject"):require(0<=settled[k]-begin[k]<=1,"more than one previously dequeued worker")
    require(no(settled["worker"]) and no(observed["worker"]) and observed["eventCount"]==settled["eventCount"] and observed["tick"]-settled["tick"]>=freq*3//10,"actual quiet interval not proved")
    # Every event after observed until the actual next effective visibility
    # transition must also be quiet. It cannot be manufactured between stage snapshots.
    for e in events[observed["eventCount"]:]:
        if e["kind"] in {"visible","unloaded","sealed"}:break
        require(e["kind"] not in FRAMES|{"timer"},"hidden work between receipts")

def view_contract(v,stage,owner,hwnd,locale,theme):
    hidden=stage in HIDDEN;compact=stage=="compact";mini=stage=="minimized";page="1" if stage in {"page-hidden","hidden-transition"} else "0"
    require(n_eq(v["processId"],owner) and n_eq(v["hwnd"],hwnd) and v["locale"]==locale and v["theme"]==theme and v["page"]==page,"owned actual page/theme/locale")
    require(v["compact"] is compact and v["minimized"] is mini and v["trackedMinimized"] is mini and v["dashboardVisible"] is (not mini and page=="0"),"actual lifecycle state")
    require(number(v["width"]) and v["width"]>0 and number(v["height"]) and v["height"]>0 and same_number(v["threshold"],720) and (v["width"]<720)==compact and number(v["scale"]) and v["scale"]>0,"actual compact threshold")
    require(v["element"]==("Collapsed" if compact else "Visible"),"actual element Visibility")
    if not hidden:
        require(yes(v["scrollAncestor"]) and n_eq(v["presenterCount"],1) and type(v["knot"]) is dict and type(v["presenter"]) is dict,"real Knot/ScrollViewer ancestry")
    else:require(no(v["scrollAncestor"]) and n_eq(v["presenterCount"],0) and v["knot"] is None and v["presenter"] is None,"hidden Knot rectangle unexpected")

def check_stage(app,row,i,events,freq,owner,hwnd,locale,theme):
    stage=STAGES[i-1];sig=f"knot-{i}-{stage}"; hidden=stage in HIDDEN
    target="Connected" if stage in {"hidden-transition","connected-return"} else "Idle" if stage=="idle" else "Connecting"
    require(app["stage"]==row["stage"]==stage and app["signal"]==row["signal"]==sig and n_eq(app["ordinal"],i) and n_eq(app["frequency"],freq),"exact stage identity")
    require(app["target"]==target and app["hidden"] is hidden and app["connected"] is (target=="Connected") and app["syntheticConnecting"] is (target=="Connecting"),"synthetic actual target/state")
    for k in ("port","forbidden","requests","traceFailures"):require(n_eq(app[k],0),"transport or trace fence")
    view_contract(app["viewport"],stage,owner,hwnd,locale,theme)
    before,begin,obs=app["before"],app["begin"],app["observed"]
    for s in (before,begin,obs):snapshot(s,events);require(yes(s["animations"]),"actual animation settings unavailable")
    require(integer(row["issuedTick"],1) and integer(row["ackTick"],1) and row["issuedTick"]<=before["tick"]<=begin["tick"]<=obs["tick"]<=row["ackTick"],"same actual monotonic driver/app stage clock")
    require(before["eventCount"]<=begin["eventCount"]<=obs["eventCount"] and begin["target"]==obs["target"]==target,"stage snapshot chronology/target")
    if hidden:
        hidden_interval(begin,app["settled"],obs,events,freq)
        if stage=="hidden-transition":require(before["request"]==obs["request"] and before["publish"]==obs["publish"],"hidden desired target published frame")
    else:
        require(app["settled"] is None and yes(obs["visible"]) and yes(obs["canRender"]) and yes(obs["bitmap"]) and yes(obs["paintedPaletteCurrent"]) and
                obs["state"]==obs["paintedState"]==target and obs["paintedGeneration"]==obs["generation"],"current actual visible paint absent")
        expected_pixels=max(160,min(1100,math.ceil(min(app["viewport"]["knotWidth"],app["viewport"]["knotHeight"])*app["viewport"]["scale"])))
        require(number(app["viewport"]["knotWidth"]) and app["viewport"]["knotWidth"]>0 and number(app["viewport"]["knotHeight"]) and app["viewport"]["knotHeight"]>0 and
                n_eq(obs["lastPublish"]["pixels"],expected_pixels),"actual rendered raster resolution not bound to current Knot")
        if target=="Connecting":
            require(yes(obs["timerRunning"]) and obs["publish"]-begin["publish"]>=2 and obs["start"]-begin["start"]>=2 and obs["timer"]>begin["timer"],"actual ongoing animation not shown")
        else:require(no(obs["timerRunning"]),"nonconnecting actual motion timer")
        if stage in RESUME:
            require(obs["firstRequest"] is not None and obs["firstRequest"]["state"]=="Connecting" and same_number(obs["firstRequest"]["progress"],.7),"actual first restored frame is not settled connecting progress")
    expected_nav={"connecting":"Nav0","page-hidden":"Nav1","page-return":"Nav0","hidden-transition":"Nav1","connected-return":"Nav0"}.get(stage)
    require(row["navigation"]==expected_nav,"native navigation action roster")
    w,c=row["window"],row["confirmedWindow"]; wanted="Minimized" if stage=="minimized" else "Normal"
    for x in (w,c):
        require(n_eq(x["owner"],owner) and n_eq(x["hwnd"],hwnd) and identity(x["runtimeId"]) and x["after"]==wanted,"actual WindowPattern identity/state")
    require(w["runtimeId"]==c["runtimeId"] and no(c["performed"]) and w["performed"] is (stage in {"minimized","restored"}),"actual WindowPattern action provenance")
    if stage in {"minimized","restored"}:require(w["before"]==("Normal" if stage=="minimized" else "Minimized"),"actual prior window state")
    else:require(w["before"]==wanted,"unexpected window state transition")
    return obs

def finite_rect(r):
    require(type(r) is dict and all(number(r[k]) for k in ("left","top","right","bottom")) and r["right"]>r["left"] and r["bottom"]>r["top"],"physical geometry")
    return tuple(r[k] for k in ("left","top","right","bottom"))
def equal_rect(a,b,tol=.000001):return all(abs(x-y)<=tol for x,y in zip(a,b))
def contains(outer,inner,inset=0):return inner[0]>=outer[0]+inset and inner[1]>=outer[1]+inset and inner[2]<=outer[2]-inset and inner[3]<=outer[3]-inset
def geometry(g,owner,hwnd):
    require(n_eq(g["owner"],owner) and n_eq(g["hwnd"],hwnd) and identity(g["runtimeId"]),"owned physical geometry")
    f=g["frame"]; c=finite_rect(g["client"]);r=finite_rect(f)
    require(n_eq(f["owner"],owner) and integer(f["dpi"],1),"owned physical frame DPI")
    for prefix in ("monitor","work"):
        outer=tuple(f[prefix+x] for x in ("Left","Top","Right","Bottom"))
        require(all(number(x) for x in outer) and contains(outer,r),"full physical frame outside single monitor/work")
    require(contains(r,c,0),"physical client outside DWM frame")
    u=g["uia"]; require(all(number(u[k]) for k in ("left","top","width","height")) and u["width"]>0 and u["height"]>0,"actual window UIA extent")
    return r,c,f["dpi"]/96

def box_to_screen(b,c,scale):
    require(type(b) is dict and all(number(b[k]) for k in ("x","y","width","height")) and b["width"]>0 and b["height"]>0,"actual XAML box")
    return (c[0]+b["x"]*scale,c[1]+b["y"]*scale,c[0]+(b["x"]+b["width"])*scale,c[1]+(b["y"]+b["height"])*scale)
def mapped_geometry(view,g,owner,hwnd):
    r,c,s=geometry(g,owner,hwnd)
    require(same_number(view["scale"],s,.001),"physical XAML DPI")
    root=box_to_screen(view["root"],c,s);require(equal_rect(root,c,2),"actual root/client geometry")
    if view["knot"] is None:return (root,None,None,None)
    k=box_to_screen(view["knot"],c,s);p=box_to_screen(view["presenter"],c,s)
    require(same_number(view["knotWidth"]*s,k[2]-k[0],2) and same_number(view["knotHeight"]*s,k[3]-k[1],2),"actual rendered Knot dimensions")
    clip=(max(r[0],c[0],p[0]),max(r[1],c[1],p[1]),min(r[2],c[2],p[2]),min(r[3],c[3],p[3]))
    require(contains(clip,k,1),"actual complete Knot viewport clipped")
    return root,k,p,clip

def png_dimensions(raw):
    require(32<len(raw)<=20*1024*1024 and raw[:8]==b'\x89PNG\r\n\x1a\n',"bounded actual PNG")
    off=8;dim=None;end=False;saw_data=False
    while off+12<=len(raw):
        n=struct.unpack_from(">I",raw,off)[0];tag=raw[off+4:off+8];data=raw[off+8:off+8+n];stop=off+12+n
        require(stop<=len(raw) and len(data)==n and zlib.crc32(tag+data)&0xffffffff==struct.unpack_from(">I",raw,off+8+n)[0],"PNG chunk CRC")
        if tag==b'IHDR':
            require(off==8 and n==13,"PNG IHDR");dim=struct.unpack_from(">II",data)
        elif tag==b'IDAT':saw_data=True
        elif tag==b'IEND':
            require(n==0 and stop==len(raw),"PNG trailing bytes");end=True;break
        off=stop
    require(dim and end and saw_data and 300<dim[0]<=4000 and 300<dim[1]<=3000,"full frame PNG dimensions");return dim

def stable_layout_suffix(rows,key,tick,freq):
    require(type(rows) is list and 3<=len(rows)<=20 and integer(freq,1),"bounded actual layout settlement samples")
    ticks=[tick(v) for v in rows]
    require(all(integer(t,1) for t in ticks) and all(a<b for a,b in zip(ticks,ticks[1:])),"actual strictly increasing capture settle QPC")
    require((ticks[-1]-ticks[0])*1000<=1600*freq,"actual capture settle deadline")
    i=len(rows)-1
    while i>0 and exact(key(rows[i-1]),key(rows[-1])):i-=1
    require(len(rows)-i>=3 and (ticks[-1]-ticks[i])*1000>=150*freq,"actual three same layout samples over at least 150ms")
    return rows[-1]

def app_layout_key(sample):
    return (sample["viewport"],sample["anchor"],sample["state"]["generation"],sample["state"]["target"])
def check_app_layout_sample(sample,app,events,owner,hwnd,locale,theme):
    require(type(sample) is dict and set(sample)=={"signal","ordinal","viewport","anchor","state"} and
        sample["signal"]==app["signal"] and n_eq(sample["ordinal"],app["ordinal"]),"same actual app stage capture token")
    v=sample["viewport"];view_contract(v,app["stage"],owner,hwnd,locale,theme)
    for name in ("root","knot","presenter"):
        box=v[name]
        if name=="root" or box is not None:
            require(type(box) is dict and set(box)=={"x","y","width","height"} and all(number(box[k]) for k in box) and
                box["width"]>0 and box["height"]>0,"actual finite XAML sample box "+name)
    require(same_number(v["root"]["width"],v["width"],2) and same_number(v["root"]["height"],v["height"],2) and
        all(number(v[k]) and v[k]>=0 for k in ("knotWidth","knotHeight")),"actual root/sample extent relationship")
    state=sample["state"];snapshot(state,events)
    require(n_eq(state["generation"],app["observed"]["generation"]) and state["target"]==app["target"] and
        state["visible"] is (not app["hidden"]) and state["canRender"] is (not app["hidden"]) and yes(state["animations"]) and
        state["eventCount"]>=app["observed"]["eventCount"] and state["tick"]>=app["observed"]["tick"],"actual same renderer generation/target, not stale layout")
    if not app["hidden"]:
        require(state["paintedGeneration"]==state["generation"] and state["paintedState"]==state["target"] and
            yes(state["paintedPaletteCurrent"]) and yes(state["bitmap"]),"actual current painted generation at each visible capture sample")
    anchor=sample["anchor"];require(type(anchor) is dict and set(anchor)=={"id","visibility","x","y","width","height"} and anchor["visibility"]=="Visible" and
        anchor["id"]==("TypedQaList" if v["page"]=="1" else "KnotQaHero") and
        all(number(anchor[k]) for k in ("x","y","width","height")) and anchor["width"]>0 and anchor["height"]>0,"actual named realized XAML anchor")
def check_app_layout(app,row,post,events,freq,owner,hwnd,locale,theme):
    samples=app["layoutSettle"]
    require(type(samples) is list and 3<=len(samples)<=20,"actual pre-capture app sample roster")
    for v in samples:check_app_layout_sample(v,app,events,owner,hwnd,locale,theme)
    end=stable_layout_suffix(samples,app_layout_key,lambda v:v["state"]["tick"],freq)
    snapshots=[x["state"] for x in samples]
    require(all(a["eventCount"]<=b["eventCount"] for a,b in zip(snapshots,snapshots[1:])) and
        exact(end["viewport"],app["viewport"]),"actual chronological app layout bound to stage final viewport")
    check_app_layout_sample(post,app,events,owner,hwnd,locale,theme)
    require(exact(app_layout_key(end),app_layout_key(post)) and n_eq(row["post"],post["state"]["tick"]) and
        post["state"]["tick"]>=row["ackTick"] and post["state"]["eventCount"]>=end["state"]["eventCount"],"actual immutable post-ACK app layout/target/generation")
    return end

def driver_layout_key(s):return (s["geometry"],s["peer"])
def check_driver_layout_sample(sample,app,owner,hwnd):
    require(type(sample) is dict and set(sample)=={"signal","ordinal","generation","tick","geometry","peer"} and
       sample["signal"]==app["signal"] and n_eq(sample["ordinal"],app["ordinal"]) and
       n_eq(sample["generation"],app["observed"]["generation"]) and integer(sample["tick"],1),"actual driver same stage token/generation binding")
    g=sample["geometry"];r,c,scale=geometry(g,owner,hwnd);p=sample["peer"]
    require(type(p) is dict and set(p)=={"id","name","pid","type","enabled","offscreen","runtimeId","left","top","width","height"} and
        p["id"]==("TypedQaList" if app["viewport"]["page"]=="1" else "KnotQaHero") and
        p["type"]==("ControlType.List" if app["viewport"]["page"]=="1" else "ControlType.Text") and
        type(p["name"]) is str and type(p["enabled"]) is bool and n_eq(p["pid"],owner) and identity(p["runtimeId"]) and no(p["offscreen"]) and
        all(number(p[k]) for k in ("left","top","width","height")) and p["width"]>0 and p["height"]>0 and
        contains(r,(p["left"],p["top"],p["left"]+p["width"],p["top"]+p["height"])),"actual visible owned screenshot anchor")
    mapped_geometry(app["viewport"],g,owner,hwnd)
def check_driver_layout(app,row,shot,app_end,owner,hwnd,freq):
    samples=shot["settle"]
    require(type(samples) is list and 3<=len(samples)<=20,"actual driver physical settle roster")
    for x in samples:check_driver_layout_sample(x,app,owner,hwnd)
    keys=("id","name","pid","type","enabled","runtimeId")
    require(all(exact(x["geometry"],samples[0]["geometry"]) and all(x["peer"][k]==samples[0]["peer"][k] for k in keys) for x in samples),"actual same physical window/anchor identity across settle")
    end=stable_layout_suffix(samples,driver_layout_key,lambda x:x["tick"],freq)
    before,after=shot["beforeCapture"],shot["afterCapture"]
    for x in (before,after):check_driver_layout_sample(x,app,owner,hwnd)
    require(exact(driver_layout_key(end),driver_layout_key(before)) and exact(driver_layout_key(before),driver_layout_key(after)) and
        exact(before["geometry"],shot["geometry"]) and exact(after["geometry"],shot["after"]) and
        exact(before["peer"],shot["peer"]) and exact(after["peer"],shot["afterPeer"]),"actual immutable settled capture anchors/geometry including pre/post")
    require(app_end["state"]["tick"]<=samples[0]["tick"]<=end["tick"]<=before["tick"]<=after["tick"]<=row["ackTick"]<=row["post"],"causal actual app settlement -> driver capture -> ACK -> app post")
    r,c,scale=geometry(before["geometry"],owner,hwnd)
    require(contains(r,box_to_screen(app_end["anchor"],c,scale)),"actual complete rendered XAML anchor inside same frame")

def check_optical(app,row,shot,raw,owner,hwnd):
    g=shot["geometry"];after=shot["after"];require(exact(g,after),"actual client/frame changed during screenshot")
    expected=mapped_geometry(app["viewport"],g,owner,hwnd)
    for key,wanted in zip(("root","knot","presenter","clip"),expected):
        actual=shot["mapped"][key]
        require((actual is None if wanted is None else equal_rect(finite_rect(actual),wanted)),"derived full physical rectangle mismatch "+key)
    r,_,_=geometry(g,owner,hwnd)
    peer=shot["peer"];after_peer=shot["afterPeer"]
    for v in (peer,after_peer):
        require(n_eq(v["pid"],owner) and identity(v["runtimeId"]) and no(v["offscreen"]) and type(v["id"]) is str and
          v["id"]==("TypedQaList" if app["viewport"]["page"]=="1" else "KnotQaHero"),"actual owned visible screenshot anchor")
        actual=(v["left"],v["top"],v["left"]+v["width"],v["top"]+v["height"])
        require(all(number(x) for x in actual) and v["width"]>0 and v["height"]>0 and contains(r,actual),"anchor clipped")
    require(exact(peer,after_peer),"actual exact screenshot anchor changed")
    s=shot["shot"];dim=png_dimensions(raw)
    require(n_eq(s["ownedHwnd"],hwnd) and exact(s["frame"],g["frame"]) and n_eq(s["width"],dim[0]) and n_eq(s["height"],dim[1]) and
      equal_rect((0,0,*dim),(0,0,r[2]-r[0],r[3]-r[1])) and s["sha256"]==row["optical"]==sha(raw),"complete owned physical PNG provenance")
    
def load_regular(root,name,maxbytes=65536):
    p=root/name
    require(p.is_file() and not p.is_symlink() and p.stat().st_size<=maxbytes,"missing/unsafe raw "+name)
    return p.read_bytes()
def read_json(root,name,maxbytes=65536):return json.loads(load_regular(root,name,maxbytes).decode("utf-8-sig"))
def check_case(root,owner,hwnd,locale,theme):
    root=Path(root)
    require(integer(owner,1) and integer(hwnd,1) and locale in {"en","zh"} and theme in {"Light","Dark"},"expected owned provenance")
    ledger=read_json(root,"app-knot-render-ledger.json",2097152)
    freq,events=check_ledger(ledger)
    clock=read_json(root,"knot-lifecycle-checks.json",262144)
    require(n_eq(clock["frequency"],freq) and type(clock["rows"]) is list and len(clock["rows"])==10,"exact ten native stages")
    initial=clock["initial"];geometry(initial,owner,hwnd)
    previous_tick=0;previous_obs=None;resize_count=0
    for i,row in enumerate(clock["rows"],1):
        stage=STAGES[i-1];sig=f"knot-{i}-{stage}"
        app=read_json(root,"app-"+sig+".json")
        obs=check_stage(app,row,i,events,freq,owner,hwnd,locale,theme)
        require(row["issuedTick"]>=previous_tick,"ordered stage timing")
        if previous_obs is not None:
            require(obs["eventCount"]>=previous_obs["eventCount"],"ledger replay stage regressed")
            if stage in RESUME:require(obs["generation"]>previous_obs["generation"],"actual restored generation did not advance")
        previous_obs=obs;previous_tick=row["ackTick"]
        if stage in {"compact","wide"}:
            rz=row["resized"];require(type(rz) is dict and integer(rz["stableReads"],3),"actual resize receipt absent")
            a,b=rz["before"],rz["after"];geometry(a,owner,hwnd);geometry(b,owner,hwnd)
            require(a["runtimeId"]==b["runtimeId"]==initial["runtimeId"] and a["frame"]["dpi"]==b["frame"]["dpi"]==initial["frame"]["dpi"],"same actual resized HWND/DPI")
            target=round(640*initial["frame"]["dpi"]/96) if stage=="compact" else initial["uia"]["width"]
            require(same_number(rz["targetWidth"],target) and same_number(rz["targetHeight"],initial["uia"]["height"]) and
              same_number(b["uia"]["width"],target,2) and same_number(b["uia"]["height"],initial["uia"]["height"],2),"actual requested resize geometry")
            require((b["uia"]["width"]<a["uia"]["width"]) if stage=="compact" else (b["uia"]["width"]>a["uia"]["width"]),"actual width did not cross direction")
            resize_count+=1
        else:require(row["resized"] is None,"unexpected window resize")
        if stage=="minimized":
            require(app["layoutSettle"]==[] and row["post"] is None and row["optical"] is None and not (root/("app-"+sig+"-post.json")).exists() and not (root/(sig+".png")).exists() and not (root/(sig+".uia.json")).exists(),"minimized screenshot not authentic foreground")
        else:
            post=read_json(root,"app-"+sig+"-post.json")
            app_end=check_app_layout(app,row,post,events,freq,owner,hwnd,locale,theme)
            shot=read_json(root,sig+".uia.json");raw=load_regular(root,sig+".png",20*1024*1024)
            check_driver_layout(app,row,shot,app_end,owner,hwnd,freq)
            check_optical(app,row,shot,raw,owner,hwnd)
            previous_tick=row["post"]
            if stage in {"compact","wide"}:require(exact(shot["geometry"],row["resized"]["after"]),"actual resize frame not bound to optical")
    require(resize_count==2,"exact native resizes")
    done=read_json(root,"app-knot-lifecycle-complete.json")
    require(exact(done,clock["complete"]) and n_eq(done["stages"],10) and yes(done["syntheticPortZero"]),"actual complete stage roster")
    for k in ("requests","forbidden","traceFailures"):require(n_eq(done[k],0),"complete transport fence")
    require(not(root/"app-knot-close-failed.json").exists() and not(root/"app-knot-layout-failed.json").exists() and not(root/"red-knot-shot.json").exists(),"actual Knot close/optical/layout failure")
    close=read_json(root,"app-knot-close.json")
    require(n_eq(close["processId"],owner) and n_eq(close["hwnd"],hwnd),"real close owner")
    for k in ("requests","forbidden","traceFailures"):require(n_eq(close[k],0),"close transport fence")
    before,final=close["before"],close["final"]
    for v in (before,final):
        snapshot(v,events);require(yes(v["sealedForClose"]) and no(v["canRender"]) and no(v["pending"]) and no(v["timerRunning"]),"actual shutdown fence")
    for k in ("request","dequeue","publish","timer"):require(before[k]==final[k],"new work after close")
    require(before["tick"]>=previous_tick and final["tick"]>=before["tick"] and no(final["worker"]) and final["eventCount"]==len(events),"actual owned final drain")
    return {"stages":10,"screenshots":9,"resizes":2,"events":len(events),"requests":final["request"],"actualRaster":final["finish"],"published":final["publish"],"staleRejected":final["reject"],"noNetwork":True}

if __name__=="__main__":
    import sys
    require(len(sys.argv)==6,"usage: verifier evidence-root owner hwnd locale theme")
    print(json.dumps(check_case(sys.argv[1],int(sys.argv[2]),int(sys.argv[3]),sys.argv[4],sys.argv[5]),sort_keys=True))
