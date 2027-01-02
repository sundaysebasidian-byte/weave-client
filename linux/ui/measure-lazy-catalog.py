"""Paired exact normal release binary measurements in isolated native GTK.
No smoke mode, no network test or user files; ordinary no-execution desktop. Both fixtures
get the same 24 synthetic local labels and same X11/Cairo environment."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
os.environ.update(GTK_A11Y="atspi",NO_AT_BRIDGE="0")
import pyatspi

# This test belongs only to the disposable standard native UI runner.
assert os.environ.get("GITHUB_ACTIONS")=="true"
assert os.environ.get("GITHUB_REPOSITORY")=="sundaysebasidian-byte/weave-client"
assert os.getuid()!=0
BIN=Path(os.environ["RUNNER_TEMP"])/"weave-paired-perf"
BASE=BIN/"baseline"
CANDIDATE=BIN/"candidate"
assert all(p.is_file() and not p.is_symlink() and p.stat().st_uid==os.getuid() for p in (BASE,CANDIDATE))
ROWS=24
CATALOG=("WEAVE_LOCAL_CATALOG_V1\n"+str(1000+ROWS)+"\n"+"".join(f"{1000+i}\t资料{i+1:03d}\n" for i in range(ROWS))).encode()

def call(*args):
    return subprocess.run(args,check=True,text=True,capture_output=True,timeout=3).stdout.strip()
def poll(check,deadline,detail):
    while time.monotonic()<deadline:
        try:
            result=check()
            if result:
                return result
        except Exception:
            pass
        time.sleep(.03)
    dump_accessible()
    raise RuntimeError(detail)

def window(pid):
    found=subprocess.run(["xdotool","search","--onlyvisible","--name","^Weave Linux$"],capture_output=True,text=True,timeout=3)
    windows=found.stdout.splitlines()
    for item in windows:
        if call("xdotool","getwindowpid",item)==str(pid):
            if len(windows)!=1:
                raise RuntimeError("nonunique native window")
            return item
    return None

def walk(node,depth=0):
    if depth>18:
        return
    yield node
    try:
        for index in range(min(node.childCount,200)):
            child=node[index]
            if child is not None:
                yield from walk(child,depth+1)
    except Exception:
        return

def showing(node):
    s=node.getState()
    return s.contains(pyatspi.STATE_SHOWING) and s.contains(pyatspi.STATE_VISIBLE)

def root_window():
    # Use the already native-validated GTK accessibility frame lookup.
    # Top-level frame STATE_SHOWING is not a descendant visibility witness.
    for app in pyatspi.Registry.getDesktop(0):
        for node in walk(app):
            try:
                if node.name=="Weave Linux" and node.getRole() in (pyatspi.ROLE_FRAME,pyatspi.ROLE_WINDOW):
                    return node
            except Exception:
                continue
    return None

def nodes():
    root=root_window()
    return list(walk(root)) if root is not None else []

def match(name,role=None):
    for node in nodes():
        try:
            if node.name==name and showing(node) and (role is None or node.getRole()==role):
                return node
        except Exception:
            continue
    return None

def status_match():
    for group in nodes():
        try:
            if group.getRole()!=pyatspi.ROLE_STATUS_BAR or not showing(group):
                continue
            for node in walk(group):
                try:
                    if node.getRole()==pyatspi.ROLE_LABEL and node.name=="未连接" and showing(node):
                        return True
                except Exception:
                    continue
        except Exception:
            continue
    return False

def nav_current(name):
    btn=match(name,pyatspi.ROLE_PUSH_BUTTON)
    return btn is not None and btn.description=="当前页面"

def home_visible():
    return nav_current("连接") and status_match()

def catalog_visible():
    return nav_current("本地资料") and match("本地展示名称") is not None and match("资料001") is not None

def dump_accessible():
    all_nodes=nodes()
    print("WEAVE_LAZY_ATSPI_NODE_COUNT",len(all_nodes),flush=True)
    for node in all_nodes[:100]:
        try:
            print("WEAVE_LAZY_ATSPI",node.getRoleName(),repr(node.name),repr(node.description),"showing",showing(node),"children",node.childCount,flush=True)
        except Exception as exc:
            print("WEAVE_LAZY_ATSPI_READ_ERROR",type(exc).__name__,flush=True)

def mem(pid):
    data=Path(f"/proc/{pid}/smaps_rollup").read_text()
    result={}
    for line in data.splitlines():
        if line.startswith(("Pss:","Rss:")):
            label,value,*_=line.split()
            result[label.rstrip(":")]=int(value)
    assert set(result)=={"Pss","Rss"}
    return result["Pss"],result["Rss"]

def ticks(pid):
    data=Path(f"/proc/{pid}/stat").read_text()
    fields=data[data.rfind(")")+2:].split()
    return int(fields[11])+int(fields[12])

def idle(pid):
    before=ticks(pid)
    time.sleep(2)
    return (*mem(pid),ticks(pid)-before)

def navigate(wid,shortcut):
    call("xdotool","windowfocus",wid)
    call("xdotool","key","--clearmodifiers",shortcut)

def trial(label,binary,index):
    root=Path(tempfile.mkdtemp(prefix="weave-paired-perf-"))
    process=None
    try:
        os.chmod(root,0o700)
        config=root/"config"
        catalog_dir=config/"weave-linux-prototype"/"catalog-data"
        catalog_dir.mkdir(parents=True)
        os.chmod(config,0o700)
        os.chmod(config/"weave-linux-prototype",0o700)
        os.chmod(catalog_dir,0o700)
        data=catalog_dir/"catalog"
        data.write_bytes(CATALOG);os.chmod(data,0o600)
        for part in ("home","cache","data"):
            (root/part).mkdir(mode=0o700)
        env=os.environ.copy()
        for key in ("WEAVE_UI_SMOKE","WEAVE_UI_CORE_FIXTURE","WEAVE_UI_INSTALLED_FIXTURE"):
            env.pop(key,None)
        env.update(HOME=str(root/"home"),XDG_CONFIG_HOME=str(config),XDG_CACHE_HOME=str(root/"cache"),
                   XDG_DATA_HOME=str(root/"data"),
                   GDK_BACKEND="x11",GSK_RENDERER="cairo",GSETTINGS_BACKEND="memory")
        with (root/"app.log").open("wb") as output:
            start=time.monotonic_ns()
            process=subprocess.Popen([str(binary)],env=env,stdout=output,stderr=output)
            wid=poll(lambda: window(process.pid),time.monotonic()+15,"native normal window not visible")
            visible=(time.monotonic_ns()-start)/1e6
            # Wait until real accessibility exposes the initial connection page,
            # exactly the same readiness criterion for both binaries.
            poll(home_visible,time.monotonic()+10,"normal Home not accessible")
            time.sleep(.3)
            pss,rss,cpu=idle(process.pid)
            first=time.monotonic_ns()
            navigate(wid,"alt+4")
            poll(catalog_visible,time.monotonic()+10,"first catalog widgets/seeded row not visible")
            first_ms=(time.monotonic_ns()-first)/1e6
            navigate(wid,"alt+1")
            poll(home_visible,time.monotonic()+10,"Home not visible after catalog visit")
            time.sleep(.3)
            hidden_pss,hidden_rss,hidden_cpu=idle(process.pid)
            navigate(wid,"alt+4")
            poll(catalog_visible,time.monotonic()+10,"retained catalog inaccessible after revisit")
            navigate(wid,"ctrl+q")
            process.wait(timeout=8)
            if process.returncode!=0:raise RuntimeError(f"owned app close status {process.returncode}")
            assert data.read_bytes()==CATALOG
            assert data.stat().st_mode&0o777==0o600
            print(f"WEAVE_LAZY_PERF_PAIR variant={label} trial={index} visible_ms={visible:.1f} first_nav_ms={first_ms:.1f} initial_pss_kib={pss} initial_rss_kib={rss} initial_idle_ticks_2s={cpu} hidden_pss_kib={hidden_pss} hidden_rss_kib={hidden_rss} hidden_idle_ticks_2s={hidden_cpu} seeded_rows={ROWS} unchanged=1",flush=True)
    finally:
        if process is not None and process.poll() is None:
            process.terminate()
            try:process.wait(timeout=2)
            except subprocess.TimeoutExpired:
                process.kill();process.wait(timeout=2)
        if process is not None and process.returncode!=0 and (root/"app.log").exists():
            print((root/"app.log").read_text(errors="replace")[-4000:])
        shutil.rmtree(root)

print(f"WEAVE_LAZY_PERF_INPUT baseline_sha256={hashlib.sha256(BASE.read_bytes()).hexdigest()} candidate_sha256={hashlib.sha256(CANDIDATE.read_bytes()).hexdigest()}",flush=True)
for index,(first,second) in enumerate((("baseline","candidate"),("candidate","baseline"),("baseline","candidate")),1):
    for variant in (first,second):
        trial(variant,BASE if variant=="baseline" else CANDIDATE,index)
print("WEAVE_LAZY_PERF_NATIVE_GREEN paired-three normal-cairo visible-first-nav idle-and-retained-hidden exact-seeded-no-write",flush=True)
