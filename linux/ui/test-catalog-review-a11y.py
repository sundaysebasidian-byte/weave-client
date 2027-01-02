"""Actual local GTK/AT-SPI catalog journey. Only isolated synthetic labels."""
import importlib.util
from pathlib import Path
import hashlib, json, os, stat, subprocess, sys, time, statistics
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
def select_label(name):
    label=qa.wait_for(lambda:qa.match(name),f"actual visible label row {name}")
    # Use the row's actual screen extents, only on this task's private X server.
    role=label
    while role.parent is not None and role.getRole()!=pyatspi.ROLE_LIST_ITEM:
        if role.getRole() in (pyatspi.ROLE_LIST,pyatspi.ROLE_FRAME,pyatspi.ROLE_WINDOW):break
        role=role.parent
    selected=None
    if role.getRole()==pyatspi.ROLE_LIST_ITEM:
        try:
            selected=role.parent.querySelection().selectChild(role.getIndexInParent())
        except Exception:pass
    if not selected or text_for("本地展示名称")!=name:
        c=label.queryComponent().getExtents(pyatspi.DESKTOP_COORDS)
        assert c.width>0 and c.height>0
        subprocess.run(["xdotool","mousemove",str(c.x+c.width//2),str(c.y+c.height//2),"click","1"],check=True)
    qa.wait_for(lambda:text_for("本地展示名称")==name,"selected native identity "+name)
    qa.expect_sensitive("重命名",True)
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
    try:capture("failure");qa.dump()
    except Exception:pass
    raise
finally:
    (out/f"{mode}-receipt.json").write_text(json.dumps({"actual":True,"passed":done,"rows":records},ensure_ascii=False,indent=2,sort_keys=True)+"\n")
print("WEAVE_CATALOG_REVIEW_NATIVE_PASS",mode,flush=True)
