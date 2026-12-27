#!/usr/bin/env python3
"""Preparation only: exact public .26 -> .27 signed upgrade on one hosted emulator."""
import argparse, hashlib, json, os, pathlib, re, subprocess, sys, time, zipfile
from xml.etree import ElementTree as ET

HERE = pathlib.Path(__file__).resolve().parent
M = json.loads((HERE / "pilot-manifest.json").read_text())
PKG, SERIAL, PORT = M["package"], M["serial"], str(M["serverPort"])
class Hold(ValueError):
    pass
def need(ok, stage):
    if not ok:
        raise Hold(stage)
def digest(p):
    with open(p, "rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()
def run(args, seconds=30):
    c = subprocess.run([str(x) for x in args], stdout=subprocess.PIPE,
                       stderr=subprocess.PIPE, timeout=seconds, check=False)
    need(c.returncode == 0, "command failed: " + pathlib.Path(str(args[0])).name + " (" + str(c.returncode) + ")")
    return c.stdout.decode("utf-8", "strict")
def sig_check(out):
    need(re.search(r"^Verifies$", out, re.M), "signature not verified")
    for scheme in (2, 3):
        need(re.search(rf"^Verified using v{scheme} scheme .*: true$", out, re.M),
             "required signature scheme absent")
    need(re.findall(r"^Number of signers: (\d+)$", out, re.M) == ["1"], "wrong signer count")
    need(re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$", out, re.M) == [M["signer"]],
         "wrong signing certificate")
def badging_check(out, spec):
    found = re.findall(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", out, re.M)
    need(found == [(PKG, str(spec["code"]), spec["version"])], "wrong package/version")
    need(re.findall(r"^targetSdkVersion:'([^']+)'$",out,re.M)==["36"], "wrong target SDK")
    need(re.findall(r"^native-code: (.*)$",out,re.M)==["'arm64-v8a'"], "APK not ARM64-only")
def static_apk(path, spec, tools):
    need(path.is_file() and not path.is_symlink(), "APK is not ordinary file")
    need(path.stat().st_size == spec["size"] and digest(path) == spec["sha256"], "APK size/digest mismatch")
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        need(len(names)==len(set(names)), "duplicate ZIP members")
        libs = [n for n in names if n.startswith("lib/") and n.endswith(".so")]
        need(len(libs)==5 and all(n.startswith("lib/arm64-v8a/") for n in libs), "wrong library layout")
        need({"libbridge.so","libclash.so"} <= {n.rsplit("/",1)[1] for n in libs}, "missing native core/bridge")
        for n in libs:
            with z.open(n) as f:
                h=f.read(20)
            need(h[:6]==b"\x7fELF\x02\x01" and int.from_bytes(h[18:20],"little")==183,
                 "native library is not AArch64 ELF")
    sig = run(["java","-jar",tools/"lib/apksigner.jar","verify","--verbose","--print-certs",path],90)
    badging = run([tools/"aapt2","dump","badging",path],30)
    sig_check(sig); badging_check(badging,spec)
    return {"size":path.stat().st_size,"sha256":digest(path),"version":spec["version"],"code":spec["code"],
            "signer":M["signer"],"elfMachine":183,"nativeLibraries":sorted(libs)}
def environment_check(env, ev):
    expected_ref="refs/heads/"+M["branch"]
    need(env.get("GITHUB_ACTIONS")=="true" and env.get("RUNNER_ENVIRONMENT")=="github-hosted" and
         env.get("RUNNER_OS")=="Linux" and env.get("GITHUB_REPOSITORY")==M["repository"] and
         env.get("GITHUB_EVENT_NAME")=="push" and env.get("GITHUB_REF")==expected_ref and
         env.get("GITHUB_RUN_ATTEMPT")=="1", "not the authorized hosted pilot branch")
    need(ev.get("ref")==expected_ref and ev.get("created") is True and ev.get("deleted") is False and
         ev.get("forced") is False and ev.get("before")=="0"*40 and
         ev.get("repository",{}).get("full_name")==M["repository"] and
         ev.get("repository",{}).get("private") is False and
         ev.get("after")==env.get("GITHUB_SHA") and re.fullmatch("[0-9a-f]{40}",ev.get("after","")) and
         ev["after"]!="0"*40, "unexpected push event")
def host_workflow_scope(env):
    expected_ref="refs/heads/"+M["branch"]
    expected_workflow=M["repository"]+"/.github/workflows/weave-public-signed-arm64-upgrade-pilot.yml@"+expected_ref
    need(env.get("GITHUB_WORKFLOW_SHA")==env.get("GITHUB_SHA") and env.get("GITHUB_WORKFLOW_REF")==expected_workflow,"unexpected workflow identity")
def host_scope_check():
    ev=json.loads(pathlib.Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
    environment_check(os.environ,ev)
    host_workflow_scope(os.environ)
    need(os.getuid()!=0, "root runner not allowed")
    need(run(["git","rev-parse","HEAD"]).strip()==os.environ["GITHUB_SHA"], "checkout is not event SHA")
    need(run(["git","rev-list","--parents","-n","1","HEAD"]).split()==[os.environ["GITHUB_SHA"],M["base"]],
         "unexpected direct parent")
    expected = {
        "A\t.github/workflows/weave-public-signed-arm64-upgrade-pilot.yml",
        "A\ttools/weave-public-upgrade-pilot/pilot-manifest.json",
        "A\ttools/weave-public-upgrade-pilot/pilot.py",
        "A\ttools/weave-public-upgrade-pilot/launch.sh",
    }
    need(set(run(["git","diff","--name-status","--no-renames",M["base"],"HEAD"]).splitlines())==expected,
         "unexpected files changed")
def kvm_acl_eligible(lines):
    base={"user::rw-","group::rw-","other::---"}
    return len(lines)==len(set(lines)) and set(lines) in (base,base|{"mask::rw-"})
def kvm_classify(present,char_node,symlink,metadata,accessible,acl):
    if not present: return "KVM_DEVICE_ABSENT"
    if symlink or not char_node or metadata!="660 root kvm": return "KVM_DEVICE_UNEXPECTED"
    if accessible: return "KVM_DEVICE_PRESENT_ACCESSIBLE"
    if kvm_acl_eligible(acl): return "KVM_DEVICE_PRESENT_INACCESSIBLE_ELIGIBLE"
    return "KVM_DEVICE_PRESENT_INACCESSIBLE_UNEXPECTED_ACL"
def host_kvm():
    import stat
    dev=pathlib.Path("/dev/kvm")
    present=dev.exists() or dev.is_symlink()
    if not present: return kvm_classify(False,False,False,"",False,[])
    char_node=stat.S_ISCHR(dev.lstat().st_mode)
    symlink=dev.is_symlink()
    if symlink or not char_node: return kvm_classify(True,char_node,symlink,"",False,[])
    meta=run(["stat","-c","%a %U %G","/dev/kvm"],5).strip()
    accessible=os.access(dev,os.R_OK|os.W_OK)
    acl=[]
    if not accessible and meta=="660 root kvm":
        try: acl=[x for x in run(["getfacl","-cpn","--","/dev/kvm"],5).splitlines() if x]
        except (Hold,OSError,subprocess.TimeoutExpired): return "KVM_DEVICE_PRESENT_INACCESSIBLE_ACL_UNAVAILABLE"
    return kvm_classify(True,char_node,symlink,meta,accessible,acl)
def host_check():
    host_scope_check()
    k=host_kvm()
    need(k=="KVM_DEVICE_PRESENT_ACCESSIBLE",k+"; HOLD before boot")
def acl_lines():
    return [s for s in run(["getfacl","-cpn","--","/dev/kvm"],5).splitlines() if s]
def identity():
    import stat
    x=pathlib.Path("/dev/kvm").lstat()
    need(stat.S_ISCHR(x.st_mode) and not stat.S_ISLNK(x.st_mode),"KVM device identity changed")
    need(run(["stat","-c","%a %U %G","/dev/kvm"],5).strip()=="660 root kvm","KVM ownership/mode changed")
    return [x.st_dev,x.st_ino,x.st_rdev,x.st_uid,x.st_gid,stat.S_IMODE(x.st_mode)]
def expected_acl(before,uid):
    need(kvm_acl_eligible(before) and type(uid) is int and uid>0,"unexpected original ACL/UID")
    return set(before)|{"user:"+str(uid)+":rw-","mask::rw-"}
def restore_decision(before,uid,current):
    need(len(current)==len(set(current)),"ambiguous current ACL")
    if set(current)==set(before): return "ALREADY_ORIGINAL"
    exact=expected_acl(before,uid)
    if set(current)==exact or ("mask::rw-" not in before and set(current)==set(before)|{"mask::rw-"}):
        return "RESTORE_EXACT"
    raise Hold("unexpected concurrent ACL change; no broad restore")
def own_state_paths():
    parent=pathlib.Path(os.environ["RUNNER_TEMP"])
    need(parent.is_dir() and not parent.is_symlink() and parent.stat().st_uid==os.getuid(),"unexpected runner temp")
    d=parent/"weave-public-pilot-kvm-acl-state"
    return d,d/"state.json",d/"before.acl"
def safe_local_file(p):
    need(p.is_file() and not p.is_symlink() and p.stat().st_uid==os.getuid() and p.stat().st_mode&0o077==0,"unsafe ACL state receipt")
def grant_acl():
    host_scope_check()
    k=host_kvm()
    need(k in ("KVM_DEVICE_PRESENT_ACCESSIBLE","KVM_DEVICE_PRESENT_INACCESSIBLE_ELIGIBLE"),k+"; HOLD before boot")
    if k=="KVM_DEVICE_PRESENT_ACCESSIBLE":
        return {"state":"KVM_EXISTING_ACCESS_NO_GRANT"}
    before=acl_lines(); uid=os.getuid()
    expected=expected_acl(before,uid); dev=identity()
    d,p,b=own_state_paths(); d.mkdir(mode=0o700)
    # Write the intent/original state before the one authorized mutation so cleanup can handle partial failure.
    content=("\n".join(before)+"\n").encode()
    with open(b,"xb",opener=lambda path,flags:os.open(path,flags,0o600)) as f: f.write(content)
    data={"uid":uid,"device":dev,"before":before,"beforeSHA":hashlib.sha256(content).hexdigest(),
          "head":os.environ["GITHUB_SHA"],"runId":os.environ["GITHUB_RUN_ID"]}
    with open(p,"x",opener=lambda path,flags:os.open(path,flags,0o600)) as f: json.dump(data,f,sort_keys=True)
    need(identity()==dev and set(acl_lines())==set(before) and not os.access("/dev/kvm",os.R_OK|os.W_OK),"KVM pre-grant state changed")
    # Only approved execution on the single exact disposable runner branch; no other elevation.
    run(["timeout","--kill-after=2s","10s","sudo","-n","setfacl","-n","-m",f"u:{uid}:rw","--","/dev/kvm"],14)
    need(identity()==dev and set(acl_lines())==expected and os.access("/dev/kvm",os.R_OK|os.W_OK),"unexpected post-grant ACL/access")
    return {"state":"KVM_ONE_UID_GRANTED","uid":uid,"before":before,"after":sorted(expected),"deviceMode":"660 root kvm"}
def restore_acl():
    host_scope_check()
    d,p,b=own_state_paths()
    if not d.exists() and not d.is_symlink():
        return {"state":"KVM_NO_ACL_STATE_NO_WRITE"}
    need(d.is_dir() and not d.is_symlink() and d.stat().st_uid==os.getuid() and d.stat().st_mode&0o077==0,"unsafe ACL state directory")
    # No state receipt means the mutation could not have started (write-before-grant ordering).
    if not p.exists() and not p.is_symlink():
        return {"state":"KVM_NO_GRANT_INTENT_NO_WRITE"}
    safe_local_file(p); safe_local_file(b)
    data=json.loads(p.read_text())
    uid=os.getuid()
    need(data["uid"]==uid and data["head"]==os.environ["GITHUB_SHA"] and data["runId"]==os.environ["GITHUB_RUN_ID"],"ACL receipt scope changed")
    need(identity()==data["device"],"KVM device replaced; do not restore another node")
    before=data["before"]; expected_acl(before,uid)
    raw=b.read_bytes()
    need(raw==("\n".join(before)+"\n").encode() and hashlib.sha256(raw).hexdigest()==data["beforeSHA"],"original ACL receipt invalid")
    current=acl_lines()
    decision=restore_decision(before,uid,current)
    if decision=="RESTORE_EXACT":
        # This replaces only the exact earlier validated base ACL on this node, after verifying only this job's added entry/mask exists.
        run(["timeout","--kill-after=2s","10s","sudo","-n","setfacl","-n","--set="+",".join(before),"--","/dev/kvm"],14)
    need(identity()==data["device"] and set(acl_lines())==set(before) and not os.access("/dev/kvm",os.R_OK|os.W_OK),"ACL exact restore/access verification failed")
    return {"state":"KVM_ORIGINAL_ACL_RESTORED","decision":decision,"uid":uid,"before":before,"after":acl_lines(),"deviceMode":"660 root kvm"}
def device_check(listing, props):
    devices=[s.split() for s in listing.splitlines() if s and not s.startswith("List of devices") and not s.startswith("*")]
    need(len(devices)==1 and devices[0][:2]==[SERIAL,"device"], "not exactly one expected emulator")
    for k,v in {"ro.kernel.qemu":"1","sys.boot_completed":"1","ro.build.version.sdk":"36",
                "ro.product.cpu.abi":"x86_64","ro.dalvik.vm.isa.arm64":"x86_64","ro.enable.native.bridge.exec":"1","ro.build.fingerprint":M["guestFingerprint"]}.items():
        need(props.get(k)==v, "unexpected emulator property "+k)
    for k in ("ro.product.cpu.abilist","ro.product.cpu.abilist64"):
        need(set(props.get(k,"").split(",")) >= {"x86_64","arm64-v8a"}, "missing bridge ABI advertisement")
    need(props.get("ro.dalvik.vm.native.bridge") not in (None,"","0","false"), "native bridge not configured")
def package_check(report,spec):
    need(re.findall(r"^\s*versionCode=(\d+)(?:\s|$)",report,re.M)==[str(spec["code"])], "installed versionCode mismatch")
    need(re.findall(r"^\s*versionName=(\S+)\s*$",report,re.M)==[spec["version"]], "installed versionName mismatch")
    need(re.findall(r"^\s*primaryCpuAbi=(\S+)\s*$",report,re.M)==["arm64-v8a"], "installed ABI mismatch")
    times=re.findall(r"^\s*firstInstallTime=(.+)$",report,re.M)
    need(len(times)==1 and bool(re.fullmatch(r"\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}",times[0].strip())), "firstInstallTime absent")
    return times[0].strip()
def text_values(node):
    return {node.get("text",""),node.get("content-desc",""),node.get("resource-id","")}
def bounds(node):
    m=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",node.get("bounds",""))
    if not m: return None
    a,b,c,d=map(int,m.groups())
    return (a,b,c,d) if a<c and b<d else None
class Tree:
    def __init__(self,raw):
        need(len(raw.encode())<=2_000_000, "unexpected UI dump size")
        self.root=ET.fromstring(raw)
        need(self.root.tag=="hierarchy", "invalid UI hierarchy")
        self.nodes=list(self.root.iter("node"))
        self.parent={b:a for a in self.root.iter() for b in a}
    def matches(self,values,pkg=PKG,scope=None):
        def names(n):
            if scope == "text": return {n.get("text","")}
            if scope == "desc": return {n.get("content-desc","")}
            return text_values(n)
        return [n for n in self.nodes if n.get("package")==pkg and bounds(n) and names(n)&set(values)]
    def target(self,values,pkg=PKG,field=False,scope=None,klass=None):
        targets=set()
        for n in self.matches(values,pkg,scope):
            while n is not None and n.get("package")==pkg:
                if field:
                    edit=[x for x in n.iter("node") if x.get("class")=="android.widget.EditText" and
                          x.get("enabled")=="true" and bounds(x)]
                    if len(edit)==1:
                        targets.add(bounds(edit[0])); break
                    if len(edit)>1: break
                elif n.get("clickable")=="true" and n.get("enabled")=="true" and (klass is None or n.get("class")==klass):
                    targets.add(bounds(n)); break
                n=self.parent.get(n)
        if len(targets)!=1: return None
        return next(iter(targets))
    def stamp(self):
        statuses=[]
        for n in self.nodes:
            if n.get("package")!=PKG or not bounds(n): continue
            for s in text_values(n):
                m=re.fullmatch(r"Runtime reports ([0-9a-f]{7}|[0-9a-f]{40}); matches the bundle pin\.",s)
                if m: statuses.append(m.group(1))
                need(not re.fullmatch(r"Runtime reports .*; differs from the bundle pin\.|Runtime revision unavailable\.|Connect Weave to read the running core\.",s), "negative/inactive runtime evidence")
        valid={x for x in statuses if M["core"].startswith(x)}
        need(bool(statuses) and len(valid)==1 and set(statuses)==valid and bool(self.matches([M["core"]])),
             "no exact current runtime/core-pin match in public UI")
        return next(iter(valid))
class Pilot:
    def __init__(self,adb,receipt):
        self.adb=adb; self.receipt=receipt; self.receipt.mkdir(mode=0o700)
        self.captures=[]; self.count=0
    def call(self,*args,seconds=30):
        return run([self.adb,"-P",PORT,"-s",SERIAL,*args],seconds)
    def shell(self,*args,seconds=30): return self.call("shell",*args,seconds=seconds)
    def snap(self,label=None):
        # A fresh exact guest path prevents stale XML mistaken for a live receipt.
        where="/data/local/tmp/weave-public-pilot-uidump.xml"
        self.shell("rm","-f",where)
        self.shell("uiautomator","dump",where,seconds=20)
        raw=self.shell("cat",where,seconds=10)
        self.shell("rm","-f",where)
        t=Tree(raw); self.count+=1
        if label:
            need(re.fullmatch("[a-z0-9-]+",label),"bad receipt label")
            p=self.receipt/(label+".xml")
            need(not p.exists(),"duplicate receipt label")
            p.write_text(raw,encoding="utf-8")
            self.captures.append({"label":label,"sha256":digest(p)})
        return t
    def retry(self,fn,stage,seconds=70):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            try:
                r=fn()
                if r is not None and r is not False: return r
            except (Hold,ET.ParseError,subprocess.TimeoutExpired):
                pass
            time.sleep(1)
        raise Hold(stage)
    def tap(self,b):
        a,c,d,e=b
        self.shell("input","tap",str((a+d)//2),str((c+e)//2))
    def click(self,values,pkg=PKG,field=False,seconds=50,scope=None,klass=None):
        self.tap(self.retry(lambda:self.snap().target(values,pkg,field,scope,klass),"missing/ambiguous UI target: "+"/".join(values),seconds))
    def maybe(self,values,pkg=PKG,seconds=7):
        try: self.click(values,pkg,seconds=seconds); return True
        except Hold: return False
    def visible(self,values,label=None):
        self.retry(lambda:bool(self.snap().matches(values)), "missing public UI marker: "+"/".join(values))
        if label:
            t=self.snap(label)
            need(t.matches(values),"marker disappeared during capture")
    def back(self): self.shell("input","keyevent","4")
    def enter(self,labels,value):
        need(re.fullmatch("[A-Za-z0-9_.-]+",value),"unexpected non-synthetic input")
        self.click(labels,field=True)
        self.shell("input","text",value)
    def click_scroll(self,values,seconds=85):
        # Move only in an actually visible unique app scroll container, never a guessed screen location.
        end=time.monotonic()+seconds
        for _ in range(6):
            if time.monotonic()>=end: break
            t=self.snap()
            b=t.target(values)
            if b: self.tap(b); return
            scroll={bounds(n) for n in t.nodes if n.get("package")==PKG and n.get("scrollable")=="true" and bounds(n)}
            need(len(scroll)==1,"missing/ambiguous app scroll container")
            x1,y1,x2,y2=next(iter(scroll)); x=(x1+x2)//2
            self.shell("input","swipe",str(x),str(y1+4*(y2-y1)//5),str(x),str(y1+(y2-y1)//5),"450")
            time.sleep(1)
        raise Hold("scroll target not found: "+"/".join(values))
    def launch(self):
        out=self.shell("cmd","package","resolve-activity","--brief","-a","android.intent.action.MAIN",
                       "-c","android.intent.category.LAUNCHER",PKG).strip().splitlines()
        need(bool(out) and re.fullmatch(re.escape(PKG)+r"/[A-Za-z0-9_.$]+",out[-1]),"unexpected launcher component")
        self.shell("am","start","-W","-n",out[-1])
        self.maybe(["Skip","跳过"])
    def assert_apk(self,spec):
        paths=self.shell("pm","path",PKG).strip().splitlines()
        need(len(paths)==1 and re.fullmatch(r"package:/data/app/[A-Za-z0-9_./~+=-]+/base\.apk",paths[0]),"unexpected split/install path")
        h=self.shell("sha256sum",paths[0][8:]).split()
        need(len(h)>=2 and h[0]==spec["sha256"],"installed APK digest mismatch/unreadable")
        return package_check(self.shell("dumpsys","package",PKG,seconds=30),spec)
    def subscriptions(self):
        self.click(["Subscriptions","订阅"],scope="text")
    def old_marker(self):
        self.subscriptions()
        # The full visible empty-state CTA is distinct from the icon description when merged semantics exist.
        self.click(["Add subscription","添加订阅"],scope="text")
        self.click_scroll(["New node","新建节点"])
        self.enter(["Node name","节点名称"],M["marker"])
        self.enter(["Server hostname or IPv4","Server domain or IPv4","服务器域名或 IPv4"],M["host"])
        self.enter(["Port","端口"],M["port"])
        # Hide only the current soft keyboard using normal Back IF keyboard is visible.
        if re.search(r"mInputShown=true|isInputViewShown=true",self.shell("dumpsys","input_method")):
            self.back()
        self.click_scroll(["Save","保存"])
        self.visible([M["marker"]],"old-created-local-node")
        need(not self.snap().matches(["New node","新建节点"]),"editor still visible after save")
    def go_home(self):
        self.click(["Connection","Connect","Home","连接"],scope="text")
    def direct(self):
        self.go_home()
        # The mode chip's text is the single current mode. Never start when mode is unknown.
        t=self.snap()
        if not t.target(["Direct","直连"],scope="text",klass="android.widget.Button"):
            self.click(["Rule","Rules","规则","Global","全局"],scope="text",klass="android.widget.Button")
            self.click(["Direct","直连"],scope="text")
        self.retry(lambda:self.snap().target(["Direct","直连"],scope="text",klass="android.widget.Button"),"DIRECT mode chip not visible")
    def runtime(self,label):
        self.direct()
        # Prefer primary action content description; source localizes this exact label, as opposed to navigation.
        self.click(["Connect","连接"],scope="desc",klass="android.widget.Button")
        self.maybe(["Understand and continue","I understand and continue","理解并继续"],seconds=15)
        # Only the genuine OS VPN consent screen may be handled; never adb appops/pm grant.
        try:
            t=self.retry(lambda:(a if a.matches(["Connection request","连接请求"],"com.android.vpndialogs")
                                else None) if (a:=self.snap()) else None,"no OS VPN consent",seconds=12)
        except Hold:
            t=None
        if t is not None:
            self.click(["OK","确定"],"com.android.vpndialogs")
        self.retry(lambda:self.snap().target(["Disconnect","断开"],scope="desc",klass="android.widget.Button"),"running connection not present",seconds=90)
        self.click(["Settings","设置"],scope="text")
        self.click_scroll(["About","关于"])
        self.click_scroll(["Open-source licenses and third-party components","Open source licenses and third-party components","开源许可与第三方组件"])
        self.visible(["Core version"])
        need(not any("matches the bundle pin." in x for n in self.snap().nodes if n.get("package")==PKG for x in text_values(n)), "stale core evidence before explicit read")
        self.click_scroll(["Read from running core"])
        self.retry(lambda:self.snap().stamp(),"running core did not report matching revision",seconds=75)
        stamp=self.snap(label).stamp()
        pids=self.shell("pidof",PKG+":vpn").split()
        need(len(pids)==1 and pids[0].isdigit(),"no unique VPN process")
        self.back()
        self.go_home()
        self.click(["Disconnect","断开"],scope="desc",klass="android.widget.Button")
        def disconnected():
            t=self.snap()
            return t.target(["Connect","连接"],scope="desc",klass="android.widget.Button") if not t.target(["Disconnect","断开"],scope="desc",klass="android.widget.Button") else None
        self.retry(disconnected,"VPN UI did not return to disconnected state")
        return {"stamp":stamp,"vpnPid":int(pids[0])}
    def execute(self,old,new):
        listing=run([self.adb,"-P",PORT,"devices","-l"])
        # First validate inventory before any shell, even read-only.
        entries=[x.split() for x in listing.splitlines() if x and not x.startswith("List of devices") and not x.startswith("*")]
        need(len(entries)==1 and entries[0][:2]==[SERIAL,"device"],"unexpected attached device")
        keys=("ro.kernel.qemu","sys.boot_completed","ro.build.version.sdk","ro.product.cpu.abi",
              "ro.product.cpu.abilist","ro.product.cpu.abilist64","ro.dalvik.vm.isa.arm64",
              "ro.enable.native.bridge.exec","ro.dalvik.vm.native.bridge","ro.build.fingerprint")
        props={k:self.shell("getprop",k).strip() for k in keys}
        device_check(listing,props)
        need(not self.shell("pm","list","packages",PKG).strip(),"pilot package already installed on guest")
        self.call("install","--abi","arm64-v8a",str(old),seconds=120)
        first=self.assert_apk(M["old"])
        self.launch(); self.old_marker()
        # Prove persisted old state after a genuine process recreation; no data clear.
        self.shell("am","force-stop",PKG); self.launch(); self.subscriptions()
        self.visible([M["marker"]],"old-reopened-local-node")
        old_run=self.runtime("old-runtime-current")
        self.shell("am","force-stop",PKG)
        self.call("install","-r","--abi","arm64-v8a",str(new),seconds=120)
        after=self.assert_apk(M["new"]); need(first==after,"first-install timestamp changed")
        self.launch(); self.subscriptions()
        self.visible([M["marker"]],"new-retained-local-node")
        new_run=self.runtime("new-runtime-current")
        return {"guestProperties":props,"firstInstallTime":first,"oldRuntime":old_run,"newRuntime":new_run,
                "publicUiMarker":M["marker"],"capturePins":self.captures,"installUpgrade":"install -r; no clear/uninstall"}
def main():
    p=argparse.ArgumentParser();p.add_argument("mode",choices=["static","scope-only","scope-preflight","host-preflight","acl-grant","acl-restore","run"])
    p.add_argument("--old",type=pathlib.Path);p.add_argument("--new",type=pathlib.Path)
    p.add_argument("--tools",type=pathlib.Path);p.add_argument("--adb",type=pathlib.Path)
    p.add_argument("--receipt",type=pathlib.Path)
    a=p.parse_args()
    try:
        if a.mode=="acl-grant":
            print(json.dumps(grant_acl(),sort_keys=True)); return 0
        if a.mode=="acl-restore":
            print(json.dumps(restore_acl(),sort_keys=True)); return 0
        if a.mode=="scope-only":
            host_scope_check(); print(json.dumps({"state":"HOST_SCOPE_GO"})); return 0
        if a.mode=="scope-preflight":
            host_scope_check(); state=host_kvm()
            need(state in ("KVM_DEVICE_PRESENT_ACCESSIBLE","KVM_DEVICE_PRESENT_INACCESSIBLE_ELIGIBLE"),state+"; HOLD before boot")
            print(json.dumps({"state":state})); return 0
        if a.mode=="host-preflight":
            host_check(); print(json.dumps({"state":"HOST_PREFLIGHT_GO"})); return 0
        if a.mode=="run": host_check()
        need(a.old and a.new and a.tools,"missing exact public APK/tools arguments")
        static={"old":static_apk(a.old,M["old"],a.tools),"new":static_apk(a.new,M["new"],a.tools)}
        need(static["new"]["code"]==static["old"]["code"]+1,"not direct version successor")
        if a.mode=="static":
            print(json.dumps({"state":"STATIC_PUBLIC_PAIR_GO","static":static},sort_keys=True));return 0
        need(a.adb and a.receipt,"missing isolated adb/receipt path")
        result=Pilot(a.adb,a.receipt).execute(a.old.resolve(),a.new.resolve())
        print(json.dumps({"state":"SIGNED_UPGRADE_NATIVE_GO","static":static,"runtime":result},sort_keys=True));return 0
    except (Hold,KeyError,ValueError,ET.ParseError,OSError,subprocess.TimeoutExpired,zipfile.BadZipFile) as e:
        print(json.dumps({"state":"HOLD","reason":str(e)},sort_keys=True)); return 1
if __name__=="__main__": sys.exit(main())
