#!/usr/bin/env python3
"""One owned hosted Intel Android guest; no KVM, permission change, signing or personal device."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import time

PORTS = (5041, 5580, 5581)
NAME = "weave-aosp37-neutral"
SERIAL = "emulator-5580"
GIB = 1024**3
PS = "/bin/ps"
LSOF = "/usr/sbin/lsof"


def need(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def encoded(obj):
    return json.dumps(obj, sort_keys=True, separators=(",", ":")).encode()


def save(path, obj):
    with path.open("xb") as f:
        f.write(encoded(obj) + b"\n")


def command(args, timeout=15):
    return subprocess.run(list(map(str, args)), capture_output=True, timeout=timeout,
                          env=os.environ | {"LC_ALL": "C"}, text=True,
                          errors="strict")


def result_text(r):
    return {"exit": r.returncode, "stdout": r.stdout, "stderr": r.stderr}


def parse_ps(raw):
    """Only five explicit identity fields, no foreign process command lines."""
    rows = {}
    for value in raw.splitlines():
        parts = value.split(maxsplit=4)
        need(len(parts) == 5 and all(v.isascii() and v.isdecimal() for v in parts[:4]),
             "unreadable process identity")
        pid, ppid, pgid, uid = map(int, parts[:4])
        born = " ".join(parts[4].split())
        need(pid >= 0 and pgid >= 0 and pid not in rows and
             re.fullmatch(r"[A-Z][a-z]{2} [A-Z][a-z]{2} [0-9]{1,2} [0-9]{2}:[0-9]{2}:[0-9]{2} [0-9]{4}", born),
             "invalid/repeated process identity")
        rows[pid] = {"pid": pid, "ppid": ppid, "pgid": pgid, "uid": uid, "birth": born}
    need(rows, "empty process census")
    return rows


def census():
    r = command([PS, "-A", "-o", "pid=,ppid=,pgid=,uid=,lstart="])
    need(r.returncode == 0 and not r.stderr.strip(), "process census failed")
    return parse_ps(r.stdout)


def process_marker_census():
    result = command([PS, "-Aww", "-o", "pid=,comm="])
    need(result.returncode == 0 and not result.stderr.strip(), "process command census failed")
    ids = []
    for line in result.stdout.splitlines():
        fields = line.split(maxsplit=1)
        need(len(fields) == 2 and fields[0].isdigit(), "invalid process command record")
        executable = Path(fields[1].strip()).name.lower()
        if re.fullmatch(r"(?:adb|emulator(?:64-x86)?|qemu-system-[a-z0-9_-]+|crashpad_handler)", executable):
            ids.append(int(fields[0]))
    return sorted(ids)


def parse_lsof(exit_code, raw, stderr):
    if exit_code == 1 and not raw.strip() and not stderr.strip():
        return []
    need(exit_code == 0 and not stderr.strip(), "unreadable listener census")
    # Explicit -Fpf gives the same process/file grammar on Darwin lsof 4.91
    # (which emits an f field even for -Fp) and newer lsof releases.
    need(raw.endswith("\n") and len(raw) <= 65536, "invalid listener field framing")
    groups={}; pid=None
    for row in raw[:-1].split("\n"):
        if re.fullmatch(r"p[1-9][0-9]*",row):
            need(pid is None or groups[pid],"listener process without descriptor")
            pid=int(row[1:])
            need(pid not in groups,"repeated listener process identity")
            groups[pid]=set()
        elif re.fullmatch(r"f(?:0|[1-9][0-9]*)",row):
            need(pid is not None,"listener descriptor without process")
            fd=int(row[1:])
            need(fd not in groups[pid],"repeated listener descriptor")
            groups[pid].add(fd)
        else:raise RuntimeError("unexpected lsof listener identity")
    need(groups and pid is not None and groups[pid],"listener process without descriptor")
    return sorted(groups)


def listener_query(port):
    need(type(port) is int and 1 <= port <= 65535,"invalid listener port")
    return command([LSOF, "-nP", "-a", f"-iTCP:{port}", "-sTCP:LISTEN", "-Fpf"])


def listeners(result):
    records = {}
    for port in PORTS:
        r = listener_query(port)
        try:records[str(port)] = parse_lsof(r.returncode, r.stdout, r.stderr)
        except RuntimeError:
            # Only filtered fixed-port field output, not foreign command lines.
            # Keep first failure in bounded evidence; never silently skip fields.
            failure=result/"listener-census-first-RED.json"
            if not failure.exists():
                raw=result_text(r)
                save(failure,{"port":port,"exit":raw["exit"],
                    "stdout":raw["stdout"][:65536],"stderr":raw["stderr"][:65536],
                    "stdout_bytes":len(raw["stdout"].encode()),"stderr_bytes":len(raw["stderr"].encode())})
            raise
    return records


def probe_listener_contract(result):
    """Exercise actual host tool against our own ephemeral loopback socket."""
    with socket.socket(socket.AF_INET,socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1",0));sock.listen(1)
        port=sock.getsockname()[1]
        raw=result_text(listener_query(port))
        save(result/"listener-probe.json",{"port":port,"pid":os.getpid(),"uid":os.getuid(),
             "query":"-nP -a -iTCP:<port> -sTCP:LISTEN -Fpf","raw":raw})
        need(parse_lsof(raw["exit"],raw["stdout"],raw["stderr"])==[os.getpid()],
             "host lsof does not identify exact owned loopback listener")


def check_empty(ports):
    need(set(ports) == {str(p) for p in PORTS} and
         all(isinstance(v, list) and not v for v in ports.values()), "owned ports are not empty")


def owned_leader(rows, pid, uid, parent):
    p = rows.get(pid)
    need(pid>0 and p is not None and p["pid"] == p["pgid"] == pid and p["uid"] == uid and p["ppid"] == parent,
         "new process is not direct owned session leader")
    return p


def token(owner):
    return f'{owner["pid"]}:{owner["uid"]}:{hashlib.sha256(encoded(owner)).hexdigest()}'


def same_leader(rows, owner):
    need(rows.get(owner["pid"]) == owner, "owned leader changed/exited")
    members = [p for p in rows.values() if p["pgid"] == owner["pid"]]
    need(members and all(p["uid"] == owner["uid"] for p in members), "foreign process in owned session")
    return sorted(p["pid"] for p in members)


def bind_listeners(ports, rows, adb, emulator=None):
    adb_members = same_leader(rows, adb)
    need(ports["5041"] == [adb["pid"]], "private ADB listener not exact foreground owner")
    if emulator is None:
        need(not ports["5580"] and not ports["5581"], "emulator ports occupied before launch")
        return
    emu_members = same_leader(rows, emulator)
    need(adb["pid"] != emulator["pid"] and not set(adb_members) & set(emu_members), "owner sessions overlap")
    for port in ("5580", "5581"):
        need(ports[port] and set(ports[port]) <= set(emu_members), "port not bound to exact emulator session")


QA_REF="refs/heads/qa/weave-x86-aosp37-neutral-20261229"
QA_PARENT="c0fcbd437f9b83036f8ef26bd9fe3c60d1844fc1"
QA_FILES={".github/workflows/weave-aosp37-neutral-canary.yml",*(f"tools/qa-aosp37-neutral/{n}" for n in ("owner.py","guest.py","readiness.py","image.py","run.sh","test-owner.py","test-readiness-source.py","test-readiness-historical.py","test-canary.py"))}

def verify_event(scope,event,run,checkout,parent,changed,workspace_head):
    need(type(event) is dict and event.get("ref")==QA_REF and event.get("created") is True and
         event.get("deleted") is False and event.get("before")=="0"*40 and event.get("after")==checkout,
         "only one new dedicated branch creation is admitted")
    repo=event.get("repository",{})
    need(repo.get("full_name")==scope["GITHUB_REPOSITORY"] and repo.get("id")==1335945585 and
         repo.get("owner",{}).get("id")==292981763 and repo.get("private") is False,
         "official pinned repository identity")
    need(re.fullmatch(r"[1-9][0-9]*",run) and re.fullmatch(r"[0-9a-f]{40}",checkout) and
         int(checkout,16)>0 and parent==QA_PARENT and workspace_head==checkout and
         len(changed)==len(QA_FILES) and set(changed)==QA_FILES, "exact sole parent and only reviewed QA files")

def source_scope():
    scope={"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted","RUNNER_OS":"macOS",
           "GITHUB_REPOSITORY":"sundaysebasidian-byte/weave-client","GITHUB_REPOSITORY_ID":"1335945585",
           "GITHUB_REPOSITORY_OWNER_ID":"292981763","GITHUB_EVENT_NAME":"push","GITHUB_REF":QA_REF,
           "GITHUB_RUN_ATTEMPT":"1","GITHUB_WORKFLOW":"Weave AOSP37 neutral canary"}
    need(all(os.environ.get(k)==v for k,v in scope.items()) and os.uname().sysname=="Darwin" and
         os.uname().machine=="x86_64" and os.getuid()>0, "not exact owner standard hosted Intel neutral route")
    ws=Path(os.environ["GITHUB_WORKSPACE"])
    need(ws.is_absolute() and ws.is_dir() and not ws.is_symlink() and Path.cwd().resolve()==ws.resolve(),"exact checkout root")
    event=json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    run=os.environ.get("GITHUB_RUN_ID","");checkout=os.environ.get("GITHUB_SHA","")
    def git(*args):
        r=command(["git","-C",ws,*args]);need(r.returncode==0 and not r.stderr.strip(),"source Git check")
        return r.stdout.strip()
    verify_event(scope,event,run,checkout,git("show","-s","--format=%P","HEAD"),
                 git("diff-tree","--no-commit-id","--name-only","-r","HEAD").splitlines(),git("rev-parse","HEAD"))
    return scope|{"GITHUB_RUN_ID":run,"GITHUB_SHA":checkout,"QA_PARENT":QA_PARENT,"QA_FILES":sorted(QA_FILES)}

def verify_scope(emulator,result):
    scope=source_scope()
    runner=Path(os.environ["RUNNER_TEMP"]); sdk=Path(os.environ["ANDROID_HOME"])
    need(runner.is_absolute() and runner.is_dir() and not runner.is_symlink() and
         result==runner/"weave-aosp37-neutral-results" and result.is_dir() and not result.is_symlink() and
         emulator==sdk/"emulator/emulator" and os.access(emulator,os.X_OK), "owned runner/SDK paths")
    return runner,sdk,scope

def check_accel(info):
    need(info["exit"]==0 and not info["stderr"].strip(), "HVF check failed")
    lines=info["stdout"].splitlines()
    need(lines[0:2]==["accel:","0"] and len(lines)==4 and lines[-1]=="accel" and
         re.fullmatch(r"Hypervisor\.Framework OS X Version [0-9]+(?:\.[0-9]+)+",lines[2]),
         "actual usable Intel Hypervisor.Framework not observed")


def preflight(emulator, result):
    runner,sdk,scope=verify_scope(emulator,result)
    raw=result_text(command([emulator,"-accel-check"],timeout=30))
    save(result/"hvf-preflight.json", {"scope":scope,"uid":os.getuid(),"machine":os.uname().machine,
         "host_memory_bytes":int(command(["/usr/sbin/sysctl","-n","hw.memsize"]).stdout.strip()),
         "runner_free_bytes":shutil.disk_usage(runner).free,"acceleration":raw,"permission_mutation":False})
    (result/"acceleration.txt").write_text(raw["stdout"]+raw["stderr"])
    check_accel(raw)
    h=json.loads((result/"hvf-preflight.json").read_bytes())
    need(h["host_memory_bytes"]>=12*GIB and h["runner_free_bytes"]>=5*GIB,
         "host memory/free workspace insufficient for API37 guest")
    check_empty(listeners(result))
    need(not process_marker_census(), "preexisting ADB/emulator/crash handler; no interaction")
    probe_listener_contract(result)
    print("HOSTED_INTEL_HVF_PREFLIGHT_PASS; no permission mutation",flush=True)


def child_owned(proc, uid, parent, timeout=5):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        need(proc.poll() is None, "owned child exited before identity")
        try:return owned_leader(census(),proc.pid,uid,parent)
        except RuntimeError:time.sleep(.1)
    raise RuntimeError("owned child identity not captured")


def wait_ports(proc, owner, result, other=None, timeout=45):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        need(proc.poll() is None,"owned launch exited before ready listener")
        rows=census();p=listeners(result)
        same_leader(rows, owner)
        if other is None:
            if p["5041"]:
                bind_listeners(p,rows,owner)
                return
            need(not p["5580"] and not p["5581"],"foreign emulator listener")
        else:
            same_leader(rows,other)
            need(p["5041"]==[other["pid"]],"private ADB changed")
            members=same_leader(rows,owner)
            need(all(set(p[k])<=set(members) for k in ("5580","5581")),"foreign emulator listener")
            if p["5580"] and p["5581"]:
                bind_listeners(p,rows,other,owner)
                return
        time.sleep(.5)
    raise RuntimeError("bounded listener readiness expired")


def stop_owned(proc, owner):
    """Signal a minted session iff its exact direct leader token is still present."""
    if proc is None:return None
    if owner is None:
        # No foreign process guessing. A direct, unreaped Popen child is still ours.
        if proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=8)
        return proc.returncode
    if proc.poll() is None:
        same_leader(census(),owner);os.killpg(owner["pid"],signal.SIGTERM)
        try:proc.wait(timeout=8)
        except subprocess.TimeoutExpired:
            same_leader(census(),owner);os.killpg(owner["pid"],signal.SIGKILL);proc.wait(timeout=5)
    return proc.returncode


def stop_proof(ports, rows, owners, markers, launched=()):
    check_empty(ports)
    for owner in owners:
        if owner is not None:
            need(not any(p["pgid"]==owner["pid"] for p in rows.values()),"owned session member remained")
    need(not any(p["pgid"] in launched for p in rows.values()),"unidentified launched-session member remained")
    need(not markers,"ADB/emulator marker remained")


def terminate_signal(sig, frame):
    raise RuntimeError("hosted controller interrupted by signal "+str(sig))


def run(adb, emulator, result, script):
    runner,sdk,scope=verify_scope(emulator,result)
    need(adb==sdk/"platform-tools/adb" and os.access(adb,os.X_OK) and
         script==["python3","tools/qa-aosp37-neutral/guest.py"],"unexpected child command")
    for name,path in (("ANDROID_ADB_SERVER_PORT","5041"),("WEAVE_TEST_ADB_PORT","5041"),("WEAVE_ISOLATED_EMULATOR","1"),
         ("ANDROID_USER_HOME",str(runner/"weave-aosp37-neutral-user")),("ANDROID_EMULATOR_HOME",str(runner/"weave-aosp37-neutral-emulator")),
         ("ANDROID_AVD_HOME",str(runner/"weave-aosp37-neutral-avds")),("ADB_MDNS_AUTO_CONNECT",""),("WEAVE_TEST_RESULTS",str(result))):
        need(os.environ.get(name)==path,"unexpected owned environment "+name)
    check_empty(listeners(result));need(not process_marker_census(),"foreign ADB/emulator marker")
    raw=result_text(command([emulator,"-accel-check"],timeout=30))
    save(result/"hvf-immediately-before-launch.json",raw);check_accel(raw)
    parent=os.getpid();uid=os.getuid()
    before=listeners(result)
    adb_proc=emu_proc=suite=None
    adb_owner=emu_owner=suite_owner=None
    original_exit=1;cleanup_exit=1;failures=[]
    oldhandlers={s:signal.signal(s,terminate_signal) for s in (signal.SIGTERM,signal.SIGINT)}
    try:
        sdk_env=os.environ.copy()
        with (result/"adb-server.log").open("xb") as f:
            adb_proc=subprocess.Popen([str(adb),"-P","5041","--one-device","weave-isolated-no-usb","server","nodaemon"],
                                stdout=f,stderr=subprocess.STDOUT,stdin=subprocess.DEVNULL,start_new_session=True,env=sdk_env)
        adb_owner=child_owned(adb_proc,uid,parent)
        wait_ports(adb_proc,adb_owner,result,timeout=20)
        avd_env=sdk_env.copy()
        with (result/"emulator.log").open("xb") as f:
            emu_proc=subprocess.Popen([str(emulator),"@"+NAME,"-port","5580","-accel","on","-no-window","-no-audio",
                 "-no-boot-anim","-no-snapshot","-no-metrics","-gpu","swiftshader","-memory","4096","-cores","2",
                 "-show-kernel","-camera-back","none","-camera-front","none"],stdout=f,stderr=subprocess.STDOUT,
                 stdin=subprocess.DEVNULL,start_new_session=True,env=avd_env)
        emu_owner=child_owned(emu_proc,uid,parent)
        wait_ports(emu_proc,emu_owner,result,adb_owner)
        rows=census();ports=listeners(result);bind_listeners(ports,rows,adb_owner,emu_owner)
        save(result/"owned-host-start.json",{"schema":"hosted-intel-hvf-aosp37-neutral-v1","parent":parent,"uid":uid,
            "before":before,"adb":adb_owner,"emulator":emu_owner,"listeners":ports,"adb_token":token(adb_owner),
            "emulator_token":token(emu_owner),"guest_memory_mib":4096,"permission_mutation":False})
        (result/"adb-owner.txt").write_text(token(adb_owner)+"\n")
        (result/"emulator-owner.txt").write_text(token(emu_owner)+"\n")
        suite_env=sdk_env|{"WEAVE_TEST_EMULATOR_PID":str(emu_owner["pid"]),"WEAVE_HVF_EMULATOR_OWNER":token(emu_owner)}
        suite=subprocess.Popen(script,stdin=subprocess.DEVNULL,start_new_session=True,env=suite_env)
        suite_owner=child_owned(suite,uid,parent)
        save(result/"owned-host-suite.json",{"schema":"hosted-intel-hvf-aosp37-neutral-v1","suite":suite_owner,"suite_token":token(suite_owner)})
        last=None;sample_index=0
        with (result/"owned-host-observations.jsonl").open("xb") as obs, (result/"host-samples.jsonl").open("xb") as perf:
            while True:
                rows=census();ports=listeners(result);bind_listeners(ports,rows,adb_owner,emu_owner)
                # The suite may have just terminated, but the device/ADB must still be same-owned.
                rc=suite.poll()
                if rc is None:same_leader(rows,suite_owner)
                now={"monotonic_ns":time.monotonic_ns(),"adb":adb_owner,"emulator":emu_owner,
                     "listeners":ports,"adb_members":same_leader(rows,adb_owner),"emulator_members":same_leader(rows,emu_owner),
                     "suite":suite_owner,"suite_exit":rc}
                obs.write(encoded(now)+b"\n");obs.flush();last=now
                if sample_index%10==0:
                    snap={"monotonic_ns":now["monotonic_ns"],"host_load":os.getloadavg(),
                          "emulator_pid":emu_owner["pid"]}
                    try:snap["emulator_rss_kib_cpu_percent"]=result_text(command([PS,"-p",emu_owner["pid"],"-o","rss=,pcpu="],timeout=3))
                    except subprocess.TimeoutExpired:snap["emulator_rss_kib_cpu_percent"]={"timeout":True}
                    perf.write(encoded(snap)+b"\n");perf.flush()
                sample_index+=1
                if rc is not None:
                    need(rc==0,"neutral child exited "+str(rc));break
                time.sleep(2)
        need(last is not None and last["suite_exit"]==0,"neutral terminal missing")
        original_exit=0
    except (Exception,KeyboardInterrupt) as e:
        failures.append(str(e));print("HOSTED_INTEL_NEUTRAL_HOLD: "+str(e),file=sys.stderr,flush=True)
    finally:
        # No unrelated process signals, no adb auto-spawn or global kill-server.
        statuses={}
        for name,proc,owner in (("suite",suite,suite_owner),("emulator",emu_proc,emu_owner),("adb",adb_proc,adb_owner)):
            try:statuses[name]=stop_owned(proc,owner)
            except Exception as e:failures.append(name+" cleanup: "+str(e))
        stopped=False;after=None;remaining=[];markers=None
        launched=[proc.pid for proc in (adb_proc,emu_proc,suite) if proc is not None]
        end=time.monotonic()+12
        while time.monotonic()<end:
            try:
                rows=census();after=listeners(result);markers=process_marker_census()
                remaining=[p["pid"] for p in rows.values() if p["pgid"] in launched]
                stop_proof(after,rows,(adb_owner,emu_owner,suite_owner),markers,launched)
                stopped=True;break
            except Exception:
                time.sleep(.5)
        cleanup_exit=0 if stopped and not any(" cleanup:" in e for e in failures) else 1
        save(result/"owned-host-stop.json",{"schema":"hosted-intel-hvf-aosp37-neutral-v1","start_exists":(result/"owned-host-start.json").is_file(),
            "adb":adb_owner,"emulator":emu_owner,"suite":suite_owner,"child_statuses":statuses,"ports_after":after,
            "launched_session_ids":launched,"session_pids_after":remaining,"marker_pids_after":markers,"closed":stopped,"original_exit":original_exit,"cleanup_exit":cleanup_exit,
            "permission_mutation":False,"failures":failures})
        (result/"hosted-cleanup.txt").write_text(f"CLEANUP original_exit={original_exit} cleanup_exit={cleanup_exit}\n")
        for s,h in oldhandlers.items():signal.signal(s,h)
    return original_exit or cleanup_exit


def main():
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest="mode",required=True)
    sub.add_parser("source")
    q=sub.add_parser("preflight");q.add_argument("emulator",type=Path);q.add_argument("results",type=Path)
    q=sub.add_parser("run");q.add_argument("adb",type=Path);q.add_argument("emulator",type=Path);q.add_argument("results",type=Path);q.add_argument("script",nargs=argparse.REMAINDER)
    a=p.parse_args()
    if a.mode=="source":print(json.dumps(source_scope(),sort_keys=True));return 0
    if a.mode=="preflight":preflight(a.emulator,a.results);return 0
    return run(a.adb,a.emulator,a.results,a.script[1:] if a.script[:1]==["--"] else a.script)


if __name__=="__main__":sys.exit(main())
