"""Actual local GTK/AT-SPI catalog journey. Only isolated synthetic labels."""
import importlib.util
from pathlib import Path
import base64, hashlib, json, os, stat, subprocess, sys, time, statistics
import pyatspi

spec=importlib.util.spec_from_file_location("baseline_native_a11y",Path(__file__).with_name("test-a11y.py"))
qa=importlib.util.module_from_spec(spec);spec.loader.exec_module(qa)
window,work,out,mode=sys.argv[1:]
work=Path(work).resolve();out=Path(out).resolve()
assert work.name.startswith("catalog-actual-") and Path(os.environ["HOME"]).resolve()==work/"home"
assert Path(os.environ["XDG_CONFIG_HOME"]).resolve()==work/"config"
assert os.environ.get("DISPLAY") and os.environ.get("WEAVE_UI_SMOKE") is None
catalog=work/"config/weave-linux-prototype/catalog-data/catalog"
previous=catalog.with_name("catalog.previous")
records=[]
def read_pair():return catalog.read_bytes(),previous.read_bytes()
def sha(raw):return hashlib.sha256(raw).hexdigest()
def durable(raw):
    s=raw.decode().splitlines();assert s[0]=="WEAVE_LOCAL_CATALOG_V1"
    return int(s[1]),[(int(line.split("\t",1)[0]),line.split("\t",1)[1]) for line in s[2:]]
def assert_modes():
    assert stat.S_IMODE(catalog.stat().st_mode)==stat.S_IMODE(previous.stat().st_mode)==0o600
def log(stage,**extra):
    records.append({"stage":stage,**extra})
    print("ACTUAL_CATALOG",json.dumps(records[-1],ensure_ascii=False,sort_keys=True),flush=True)
def capture(label):
    p=out/f"{mode}-{label}.png"
    subprocess.run(["import","-window",window,str(p)],check=True,timeout=12)
    dims=subprocess.check_output(["identify","-format","%wx%h",str(p)],text=True,timeout=10).strip()
    assert len(p.read_bytes())>1000
    log("capture",label=label,sha256=sha(p.read_bytes()),dimensions=dims,bytes=p.stat().st_size)
def text_for(name):
    node=qa.wait_for(lambda:qa.match(name),"actual accessible entry "+name)
    t=node.queryText()
    return t.getText(0,t.characterCount)
def edit(name,value):
    node=qa.wait_for(lambda:qa.match(name),"actual accessible entry "+name)
    assert qa.state(node,pyatspi.STATE_EDITABLE),name
    assert node.queryEditableText().setTextContents(value),name
    qa.wait_for(lambda:text_for(name)==value,"actual text observed "+name)
def count(expected,limit=8):
    return qa.wait_for(lambda:qa.match(expected),expected,limit)
def visible_button(name):
    # Scroll only the single known owned window if the card extends beyond its
    # viewport. Avoid looking at another process/display or invoking a hidden button.
    b=qa.match(name,pyatspi.ROLE_PUSH_BUTTON)
    if b:return b
    subprocess.run(["xdotool","mousemove","--window",window,"540","510"],check=True)
    for _ in range(9):
        subprocess.run(["xdotool","click","5"],check=True)
        time.sleep(.11);b=qa.match(name,pyatspi.ROLE_PUSH_BUTTON)
        if b:return b
    return qa.button(name)
def press(name):
    visible_button(name);qa.activate(name)
def catalog_row(name):
    # The actual named selectable item, not its nested label or filtered index.
    rows=[n for n in qa.nodes() if n.getRole()==pyatspi.ROLE_LIST_ITEM
          and n.name==name and qa.showing(n)]
    assert len(rows)<=1, "ambiguous visible native row "+name
    return rows[0] if rows else None

def selected_row(name):
    row=catalog_row(name)
    if row is None:return None
    selected=qa.state(row,pyatspi.STATE_SELECTED)
    if not selected:
        try:
            sel=row.parent.querySelection()
            selected=any(sel.getSelectedChild(i).name==name and
                         sel.getSelectedChild(i).getRole()==pyatspi.ROLE_LIST_ITEM
                         for i in range(sel.nSelectedChildren))
        except Exception:pass
    entry=qa.match("本地展示名称",pyatspi.ROLE_TEXT)
    rename=qa.match("重命名",pyatspi.ROLE_PUSH_BUTTON)
    remove=qa.match("移除选中",pyatspi.ROLE_PUSH_BUTTON)
    if not (selected and entry is not None and rename is not None and remove is not None):return None
    value=entry.queryText()
    if (value.getText(0,value.characterCount)==name and
        qa.state(rename,pyatspi.STATE_SENSITIVE) and qa.state(remove,pyatspi.STATE_SENSITIVE)):
        return row
    return None

def observed_selected(name, seconds=1.0):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        try:
            row=selected_row(name)
            if row is not None:return row
        except Exception:pass
        time.sleep(.08)
    return None

def rect(node, coords=pyatspi.DESKTOP_COORDS):
    r=node.queryComponent().getExtents(coords)
    return (r.x,r.y,r.width,r.height)

def window_rect():
    got=subprocess.check_output(["xdotool","getwindowgeometry","--shell",window],text=True,timeout=5)
    values=dict(x.split("=",1) for x in got.splitlines() if "=" in x)
    assert values["WINDOW"]==window
    return tuple(int(values[k]) for k in ("X","Y","WIDTH","HEIGHT"))

def overlap(a,b):
    x=max(a[0],b[0]);y=max(a[1],b[1])
    r=min(a[0]+a[2],b[0]+b[2]);d=min(a[1]+a[3],b[1]+b[3])
    return (x,y,r-x,d-y) if r>x and d>y else None

def row_point(name):
    row=catalog_row(name)
    if row is None:return None
    bounds=rect(row);win=window_rect()
    if bounds[2]<=0 or bounds[3]<=0:return None
    area=overlap(bounds,win)
    parent=row.parent
    # The item and scroll viewport must both contain the proposed point.
    while parent is not None and parent.getRole() not in (pyatspi.ROLE_FRAME,pyatspi.ROLE_WINDOW):
        if parent.getRole()==pyatspi.ROLE_SCROLL_PANE:
            area=overlap(area,rect(parent)) if area else None
            break
        parent=parent.parent
    if not area or min(area[2:])<8:return None
    x=area[0]+area[2]//2;y=area[1]+area[3]//2
    return (bounds,win,area,(x-win[0],y-win[1]))

def focused_named_row(name):
    actual=qa.focused()
    while actual is not None:
        if actual.getRole()==pyatspi.ROLE_LIST_ITEM:
            return actual.name==name
        if actual.getRole() in (pyatspi.ROLE_FRAME,pyatspi.ROLE_WINDOW):break
        actual=actual.parent
    return False

def select_label(name):
    row=qa.wait_for(lambda:catalog_row(name),"actual named selectable native row "+name)
    assert qa.state(row,pyatspi.STATE_SELECTABLE),name
    if selected_row(name) is not None:return
    method=None
    try:
        # Native accessible selection; acceptance still requires observed
        # exact row, entry value and actual edit actions.
        row.parent.querySelection().selectChild(row.getIndexInParent())
    except Exception:pass
    if observed_selected(name):method="AT-SPI selection"
    if method is None:
        # Wait for the new filter's real rendered row geometry, including
        # the actual private window and scroll clipping. Never use a stale
        # nested label center, hard-coded index or off-window click.
        deadline=time.monotonic()+2.0
        previous=None
        while time.monotonic()<deadline:
            try:point=row_point(name)
            except Exception:point=None
            if point is not None and point==previous:
                bounds,win,area,local=point
                log("row_native_pointer",name=name,bounds=bounds,window=win,visible=area,relative=local)
                subprocess.run(["xdotool","windowfocus",window],check=True,timeout=5)
                subprocess.run(["xdotool","mousemove","--window",window,str(local[0]),str(local[1]),"click","1"],check=True,timeout=5)
                if observed_selected(name):method="native pointer"
                break
            previous=point;time.sleep(.14)
    if method is None:
        # Focus only the actual named row; a real keyboard action may select
        # it. Never send activation to an unverified focused control.
        row=catalog_row(name)
        if row is not None:
            try:row.queryComponent().grabFocus()
            except Exception:pass
        time.sleep(.15)
        if not focused_named_row(name):
            search=qa.match("筛选本地展示名称",pyatspi.ROLE_TEXT)
            if search is not None:
                try:search.queryComponent().grabFocus()
                except Exception:pass
            for _ in range(24):
                if focused_named_row(name):break
                qa.key(window,"Tab");time.sleep(.09)
        if focused_named_row(name):
            for key in ("space","Return"):
                if not focused_named_row(name):break
                qa.key(window,key)
                if observed_selected(name):method="native keyboard";break
    row=qa.wait_for(lambda:selected_row(name),"selected native identity "+name)
    assert row.name==name and row.getRole()==pyatspi.ROLE_LIST_ITEM
    log("actual_named_row_selected",name=name,method=method or "observed native state",
        role=row.getRoleName(),entryExact=True,editActionsEnabled=True)

def query(value,expected):
    began=time.monotonic()
    edit("筛选本地展示名称",value);count(expected)
    return (time.monotonic()-began)*1000
def open_library():
    qa.wait_for(qa.root_window,"actual GTK window")
    qa.key(window,"alt+4");qa.nav_current("本地资料")
    qa.wait_for(lambda:qa.match("筛选本地展示名称"),"accessible separate name filter")
def assert_action_disabled(name):
    qa.expect_sensitive(name,False)
def preview_previous(expected,line):
    press("预览恢复上一版本")
    # Wait for real worker + visible confirmation; counts are native labels.
    visible_button("确认恢复上一版本")
    count(expected)
    qa.wait_for(lambda:qa.match(line),line)
def phase1():
    open_library()
    assert not catalog.exists() and not previous.exists()
    press("导入与导出")
    labels=["Alpha","Beta","Gamma"]+[f"Sample {i:02}" for i in range(61)]
    incoming="WEAVE_LOCAL_LABELS_V1\n"+"\n".join(labels)+"\n"
    edit("本地标签导入文本",incoming)
    press("预览导入");count("将新增 64 项，跳过 0 项；尚未保存。")
    assert not catalog.exists()
    press("确认保存");count("已完整保存本地资料")
    nextid,entries=durable(catalog.read_bytes());assert nextid==1064
    assert entries==list(enumerate(labels,1000));assert_modes()
    press("资料列表");count("共 64 项本地展示名称")
    pristine=read_pair()
    timings=[]
    for q,n in [("sample","显示 61 / 共 64 项本地展示名称"),("alpha","显示 1 / 共 64 项本地展示名称"),
                ("not-present","无匹配名称（共 64 项）；原资料未改变。"),("Sample 01","显示 1 / 共 64 项本地展示名称"),
                ("Sample 0","显示 10 / 共 64 项本地展示名称"),("BETA","显示 1 / 共 64 项本地展示名称"),
                ("","共 64 项本地展示名称"),("gamma","显示 1 / 共 64 项本地展示名称"),
                ("sample","显示 61 / 共 64 项本地展示名称"),("not-present","无匹配名称（共 64 项）；原资料未改变。")]:
        t=query(q,n);timings.append(round(t,3));assert read_pair()==pristine
    capture("no-match")
    log("actual_64_label_filter",count=10,observedUpperBoundMs=timings,p50=statistics.median(timings),max=max(timings),durableUnchanged=True)
    query("beta","显示 1 / 共 64 项本地展示名称")
    assert qa.match("Beta") and qa.match("Alpha") is None
    select_label("Beta")
    edit("本地展示名称","Beta Updated");press("重命名");count("已重命名")
    actual=durable(catalog.read_bytes())[1];assert actual==[(i,"Beta Updated" if i==1001 else n) for i,n in entries]
    assert qa.match("Beta Updated")
    press("移除选中");qa.wait_for(lambda:qa.match("确认移除"),"explicit remove pending")
    stable=read_pair();query("alpha","显示 1 / 共 64 项本地展示名称")
    assert_action_disabled("移除选中");assert_action_disabled("重命名");assert read_pair()==stable
    capture("hidden-selection")
    query("beta","显示 1 / 共 64 项本地展示名称");select_label("Beta Updated")
    press("移除选中");qa.wait_for(lambda:qa.match("确认移除"),"fresh remove confirm after filter")
    assert read_pair()==stable
    press("确认移除");count("已移除选中资料")
    assert durable(catalog.read_bytes())[1]==[(i,n) for i,n in actual if i!=1001]
    count("无匹配名称（共 63 项）；原资料未改变。")
    removed=read_pair();log("stable_identity_remove",removedId=1001,filterRetiredConfirmation=True,exactOtherRows=True)
    preview_previous("将恢复 1 项、移除 0 项、改名 0 项。尚未改变资料。","恢复：Beta Updated")
    assert read_pair()==removed;capture("restore-preview")
    press("取消恢复");count("已取消恢复；原资料未改变。");assert read_pair()==removed
    preview_previous("将恢复 1 项、移除 0 项、改名 0 项。尚未改变资料。","恢复：Beta Updated")
    press("确认恢复上一版本");count("已恢复所审阅的上一版本；恢复前版本已保留。")
    assert durable(catalog.read_bytes())[1]==actual and previous.read_bytes()==removed[0]
    assert durable(catalog.read_bytes())[0]==1064
    count("显示 1 / 共 64 项本地展示名称");assert qa.match("Beta Updated")
    capture("restored")
    log("reviewed_restore",cancelPreservedBytes=True,sameRestoredId=1001,retainedPreRestore=sha(removed[0]),current=sha(catalog.read_bytes()))
def phase2():
    open_library()
    assert not catalog.exists() and previous.exists()
    prior=previous.read_bytes()
    count("当前资料缺失，发现上一份完好备份；请明确恢复")
    assert_action_disabled("添加");assert_action_disabled("重命名")
    capture("missing-current")
    press("预览完好备份")
    count("当前资料缺失；备份包含 63 项。无法重建缺失的较新变更。尚未改变资料。")
    qa.wait_for(lambda:qa.match("备份中：Alpha"),"visible backup label")
    assert not catalog.exists() and previous.read_bytes()==prior
    press("取消恢复");count("已取消恢复；原资料未改变。")
    assert not catalog.exists() and previous.read_bytes()==prior
    press("预览完好备份")
    count("当前资料缺失；备份包含 63 项。无法重建缺失的较新变更。尚未改变资料。")
    # Actual separate synthetic disk edit after review, before confirmation.
    # The stale readable prior must not replace missing data.
    substituted=prior.replace(b"\tAlpha\n",b"\tAlpha External Recovery\n")
    assert substituted!=prior
    previous.write_bytes(substituted)
    press("确认恢复所审阅备份");count("资料已变化，请刷新后重试")
    assert not catalog.exists() and previous.read_bytes()==substituted
    assert_action_disabled("添加")
    press("刷新资料");count("当前资料缺失，发现上一份完好备份；请明确恢复")
    press("预览完好备份");count("当前资料缺失；备份包含 63 项。无法重建缺失的较新变更。尚未改变资料。")
    qa.wait_for(lambda:qa.match("备份中：Alpha External Recovery"),"fresh substituted prior explicitly shown")
    press("取消恢复");assert not catalog.exists() and previous.read_bytes()==substituted
    # Return our test fixture to the original known backup for the existing
    # successful recovery and valid-previous journey; never touch user files.
    previous.write_bytes(prior)
    press("刷新资料");count("当前资料缺失，发现上一份完好备份；请明确恢复")
    press("预览完好备份")
    count("当前资料缺失；备份包含 63 项。无法重建缺失的较新变更。尚未改变资料。")
    press("确认恢复所审阅备份");count("已恢复上一份完好备份；缺失的较新变更无法从该备份重建。")
    log("unreadable_recovery_stale_prior",noUnreviewedRestore=True,freshReviewedNamesObserved=True)
    assert read_pair()==(prior,prior)
    assert not any(x.name.startswith("catalog.corrupt-") for x in catalog.parent.iterdir())
    log("missing_current_native_recovery",exactBothVersions=True,noFictitiousCorruptArchive=True)
    before=durable(prior);assert len(before[1])==63
    edit("本地展示名称","新建标签");press("添加");count("已添加本地展示名称")
    valid=read_pair();new=durable(valid[0])
    assert new[1][-1]==(1064,"新建标签") and new[0]==1065
    preview_previous("将恢复 0 项、移除 1 项、改名 0 项。尚未改变资料。","移除：新建标签")
    edited=valid[1].replace(b"\tAlpha\n",b"\tAlpha External\n")
    assert edited!=valid[1];previous.write_bytes(edited);assert_modes()
    press("确认恢复上一版本");count("资料已变化，请刷新后重试")
    assert read_pair()==(valid[0],edited)
    assert_action_disabled("添加");capture("stale-review")
    press("刷新资料");count("本地资料已读取")
    assert read_pair()==(valid[0],edited)
    log("external_prior_change_refused",exactCurrentPreserved=True,exactChangedBackupPreserved=True,reviewInvalidated=True,newIdentity=1064)
    # A genuinely changed synthetic catalog after the UI loaded its snapshot.
    # Explicit export must not replace an existing import draft with stale data.
    press("导入与导出")
    draft="WEAVE_LOCAL_LABELS_V1\nUncommitted draft\n"
    edit("本地标签导入文本",draft)
    changed=valid[0].replace(b"\tAlpha\n",b"\tAlpha Newer Export\n")
    assert changed!=valid[0];catalog.write_bytes(changed);assert_modes()
    press("显示导出文本");count("资料已变化，请刷新后重试")
    assert text_for("本地标签导入文本")==draft
    assert read_pair()==(changed,edited)
    assert_action_disabled("显示导出文本")
    press("资料列表");press("刷新资料");count("本地资料已读取")
    press("导入与导出");press("显示导出文本")
    count("已显示导出文本，未发送到任何位置。")
    assert text_for("本地标签导入文本").startswith("WEAVE_LOCAL_LABELS_V1\nAlpha Newer Export\n")
    assert read_pair()==(changed,edited)
    log("checked_export_stale_draft",staleTextRefused=True,uncommittedDraftPreserved=True,freshTextContainsNewerLabel=True,exactBothVersions=True)


done=False
try:
    if mode=="phase1":phase1()
    elif mode=="phase2":phase2()
    else:raise AssertionError("unknown test phase")
    done=True
except Exception:
    try:
        capture("failure");qa.dump()
        # Synthetic isolated fixture only, like the existing native chooser
        # failure witness. Keep a bounded actual visual problem report.
        shot=subprocess.run(["import","-window",window,"-resize","900x700","-strip","-quality","78","jpeg:-"],capture_output=True,timeout=12)
        if shot.returncode==0 and 0<len(shot.stdout)<=200000:
            print("WEAVE_CATALOG_FAILURE_SCREEN_BEGIN",flush=True)
            print(base64.b64encode(shot.stdout).decode("ascii"),flush=True)
            print("WEAVE_CATALOG_FAILURE_SCREEN_END",flush=True)
    except Exception:pass
    raise
finally:
    (out/f"{mode}-receipt.json").write_text(json.dumps({"actual":True,"passed":done,"rows":records},ensure_ascii=False,indent=2,sort_keys=True)+"\n")
print("WEAVE_CATALOG_REVIEW_NATIVE_PASS",mode,flush=True)
