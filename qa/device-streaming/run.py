#!/usr/bin/env python3
"""One owner-approved public signed pair on one Google physical ARM rental; fail closed."""
import asyncio, datetime as dt, hashlib, importlib.metadata, importlib.util, inspect, json, logging, os, platform, re, shutil, signal, socket, subprocess, sys, time, urllib.error, urllib.request, zipfile
from pathlib import Path
import lease_contract as C

P=C.P; NUMBER=C.NUMBER
REPO="sundaysebasidian-byte/weave-client"; REF="refs/heads/weave-ftl-arm-qa"
WORKFLOW=REPO+"/.github/workflows/ftl-native-arm-qa.yml@"+REF
PARENT="b063eb4faf82a9df4a37340c7edc7672eb35331a"
HERE=Path(__file__).resolve().parent
# The real gateway rejected device_session_id during JSON binding. Official
# documented default lets the service generate a new canonical resource ID.
# Bind this run to its unique caller tag, creation time and complete prior list.
PROJECT_PREFIXES=(f"projects/{P}/deviceSessions/",f"projects/{NUMBER}/deviceSessions/")
CATALOG_ID="frankel-36"; MODEL="frankel"; API="36"
STREAM="https://devicestreaming.googleapis.com/v1/"
CATALOG="https://devicerun.googleapis.com/v1alpha/projects/"+P+"/locations/global/devices/"+CATALOG_ID
BILLING="https://cloudbilling.googleapis.com/v1/projects/"+P+"/billingInfo"
PROJECT="https://cloudresourcemanager.googleapis.com/v3/projects/"+P
IAM="https://cloudresourcemanager.googleapis.com/v1/projects/"+P+":testIamPermissions"
SESSIONS=STREAM+"projects/"+P+"/deviceSessions"
CREATE=SESSIONS
REQUIRED={"resourcemanager.projects.get","serviceusage.services.use","devicerun.devices.get"}|{f"devicestreaming.deviceSessions.{x}" for x in ("create","get","list","use","cancel")}
WIDE={"resourcemanager.projects.setIamPolicy","serviceusage.services.enable","compute.instances.create","iam.serviceAccounts.create","resourcemanager.projects.delete"}
CLIENT_NAME="weave-public-upgrade-qa"
FREEZE_RECEIPT={"project":P,"projectNumber":NUMBER,"ownerCheckedUtc":"2026-12-27T16:11:00Z","usedMinutes":0,"availableMinutes":30,"billingEnabled":False,"oneApprovedLeaseSeconds":900,"ownerNoOtherKnownReservation":True}
PUBLIC={
 "weave-public-194.apk":("https://github.com/"+REPO+"/releases/download/weave-next-v0.8.26/Weave-Next-0.8.26-build194-arm64-v8a.apk",23665287,C.PAIR[0][2]),
 "weave-public-195.apk":("https://github.com/"+REPO+"/releases/download/weave-next-v0.8.27/Weave-Next-0.8.27-build195-arm64-v8a.apk",23661191,C.PAIR[1][2]),
}
TOOLS=("https://dl.google.com/android/repository/platform-tools_r37.0.3-linux.zip",9571024,"214548146cadb2ca3508143d8a1d4be4c59de5bb837253e3ede89ed74cf450d1")
ADB_SHA="7c8042370cb04ad0f6ead179174d8cc52f119ffbcafdefe6db9a4db49b731f95"
ADB_SIZE=11114880
LOCK_SHA="fa1d741c1231391753cb3d7a67fdff579d837a7abca4784b6e6345b07f153b7d"
PROD_SIGNER="db8942893e99bc290f7853685542876b62b0d8aca967db6aa1c40071d283320e"
CORE="af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0"
EXPIRED_ROLE=dt.datetime(2026,12,27,18,15,tzinfo=dt.timezone.utc)
ACTIVE_STATES={"REQUESTED","PENDING","ACTIVE"}
TERMINAL={"FINISHED","EXPIRED","UNAVAILABLE","ERROR"}
class Hold(Exception):pass
def need(ok,why):
 if not ok:raise Hold(why)
def now():return dt.datetime.now(dt.timezone.utc)
def safe_reason(e):return str(e) if isinstance(e,(Hold,C.Hold)) and re.fullmatch(r"[A-Z0-9_]{1,100}",str(e)) else type(e).__name__
def emit(label,**data):print(label,json.dumps(data,sort_keys=True,separators=(",",":")),flush=True)
def digest(b):return hashlib.sha256(b).hexdigest()
def sha(path): 
 with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def scope(env,event):
 exp={"GITHUB_ACTIONS":"true","GITHUB_REPOSITORY":REPO,"GITHUB_REPOSITORY_ID":"1335945585","GITHUB_REPOSITORY_OWNER_ID":"292981763","GITHUB_REF":REF,"GITHUB_WORKFLOW_REF":WORKFLOW,"GITHUB_EVENT_NAME":"push","GITHUB_RUN_ATTEMPT":"1","RUNNER_OS":"Linux","RUNNER_ARCH":"X64"}
 need(all(env.get(k)==v for k,v in exp.items()),"SCOPE")
 h=env.get("GITHUB_SHA","");run=env.get("GITHUB_RUN_ID","")
 need(re.fullmatch("[a-f0-9]{40}",h) and env.get("GITHUB_WORKFLOW_SHA")==h and re.fullmatch("[1-9][0-9]{4,20}",run),"SHA_RUN")
 need(isinstance(event,dict) and event.get("ref")==REF and event.get("after")==h and event.get("before")==PARENT and h!=PARENT and all(event.get(x)is False for x in ("created","deleted","forced")),"PUSH")
 need(event.get("repository",{}).get("id")==1335945585 and event.get("repository",{}).get("owner",{}).get("id")==292981763,"REPO")
 return run
def env_scope():
 return scope(os.environ,json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text()))
def stage_dir(run):
 root=Path(os.environ["RUNNER_TEMP"]);need(root.is_absolute() and root.is_dir() and not root.is_symlink(),"RUNNER_TEMP")
 d=root/("weave-google-stream-"+run)
 need(not d.is_symlink(),"STAGE_SYMLINK")
 return d
def local_pins():
 C.file_check(HERE/"controller.apk",29075,C.CTRL_SHA)
 C.file_check(HERE/"tester.apk",12691,C.TEST_SHA)
 need(sha(HERE/"official-demo-adb-forwarder.py")==C.FORWARDER_SHA,"FORWARDER_PIN")
 need(sha(HERE/"requirements.lock")==LOCK_SHA,"LOCK_PIN")
 need(json.loads((HERE/"owner-receipt.json").read_text())==FREEZE_RECEIPT,"OWNER_RECEIPT")
class PublicRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,req,fp,code,msg,headers,newurl):
  from urllib.parse import urlsplit
  u=urlsplit(newurl)
  need(u.scheme=="https" and u.hostname in {"github.com","release-assets.githubusercontent.com","objects.githubusercontent.com","dl.google.com"} and not u.username and not u.password,"PUBLIC_REDIRECT")
  return super().redirect_request(req,fp,code,msg,headers,newurl)
def download(url,path,size,expected):
 op=urllib.request.build_opener(PublicRedirect())
 with op.open(urllib.request.Request(url,headers={"User-Agent":"Weave-public-pair-QA"}),timeout=25) as response,path.open("xb") as out:
  count=0;h=hashlib.sha256()
  while chunk:=response.read(65536):
   count+=len(chunk);need(count<=size,"PUBLIC_DOWNLOAD_SIZE");h.update(chunk);out.write(chunk)
 need(count==size and h.hexdigest()==expected,"PUBLIC_DOWNLOAD_PIN")
def stage(run):
 need(sys.version_info[:2]==(3,12) and platform.machine()=="x86_64","PYTHON_312_X64")
 local_pins()
 d=stage_dir(run);d.mkdir(mode=0o700)
 for name,(url,size,expected) in PUBLIC.items():download(url,d/name,size,expected)
 z=d/"platform-tools.zip";download(TOOLS[0],z,TOOLS[1],TOOLS[2])
 # Google SDK repository stable archive exact SHA1 as second receipt, then exact SHA256 and member pin.
 need(hashlib.sha1(z.read_bytes()).hexdigest()=="e1579b288a7ae4e9bc28dedec6a154d78b3c04ed","ADB_SDK_MANIFEST_SHA1")
 with zipfile.ZipFile(z) as f:
  need(f.read("platform-tools/source.properties").splitlines().count(b"Pkg.Revision=37.0.3")==1,"ADB_REVISION")
  b=f.read("platform-tools/adb");need(len(b)==ADB_SIZE and digest(b)==ADB_SHA,"ADB_MEMBER_PIN")
  adb=d/"adb";adb.write_bytes(b);adb.chmod(0o700)
 version=subprocess.run([str(adb),"version"],capture_output=True,text=True,timeout=10,check=True).stdout
 need(re.search(r"^Version 37\.0\.3-16887417$",version,re.M),"ADB_REAL_VERSION")
 emit("PUBLIC_PRESTAGE_GO",publicPins=[x[2] for x in PUBLIC.values()],adbVersion="37.0.3-16887417",platformArchiveSHA=TOOLS[2],controllerSHA=C.CTRL_SHA,testerSHA=C.TEST_SHA)
def dependency_check():
 need(sys.version_info[:2]==(3,12),"PYTHON_312")
 for line in (HERE/"requirements.lock").read_text().splitlines():
  name,version=line.split(" --hash=")[0].split("==")
  need(importlib.metadata.version(name)==version,"DEPENDENCY_VERSION")
 spec=importlib.util.spec_from_file_location("weave_official_forwarder",HERE/"official-demo-adb-forwarder.py")
 module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
 from google.cloud import devicestreaming_v1 as sdk
 sig=inspect.signature(module.AdbForwarder)
 need("access_token" in sig.parameters and "resource_name" in sig.parameters and "timeout" in sig.parameters,"FORWARDER_API")
 rpc=inspect.signature(sdk.DirectAccessServiceAsyncClient.adb_connect)
 need({"requests","metadata","timeout","retry"}<=set(rpc.parameters) and "Awaitable" in str(rpc.return_annotation),"SDK_ADB_API")
 return module
def checked_stage(run):
 local_pins();d=stage_dir(run)
 C.file_check(d/"adb",ADB_SIZE,ADB_SHA)
 for name,(_,size,expected) in PUBLIC.items():C.file_check(d/name,size,expected)
 return d
class NoRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,*a,**k):raise Hold("API_REDIRECT")
def errtag(body,code):
 e=body.get("error",{}) if isinstance(body,dict) else {}
 details=e.get("details",[]) if isinstance(e,dict) else []
 def safe(v,pat):return v if isinstance(v,str) and re.fullmatch(pat,v) else "UNKNOWN"
 rows=[]
 for x in details if isinstance(details,list) else []:
  if isinstance(x,dict) and x.get("@type")=="type.googleapis.com/google.rpc.ErrorInfo":
   rows.append({"reason":safe(x.get("reason"),r"[A-Z0-9_]{1,80}"),"service":safe(x.get("metadata",{}).get("service"),r"[a-z0-9.-]{1,90}\.googleapis\.com")})
 message=e.get("message","") if isinstance(e,dict) else ""
 msg=message.lower() if isinstance(message,str) else ""
 # Fixed diagnostic classifications only; do not emit raw messages or request/response bodies.
 categories=[k for k,phrases in {"RESOURCE_NAME":("resource name","session name"),"SESSION_ID":("session id","session identifier","devicesessionid","device_session_id"),"PROJECT":("project id","project number"),"NOT_FOUND_WORDING":("not found","does not exist"),"QUOTA":("quota","resource exhausted")}.items() if any(x in msg for x in phrases)]
 return {"http":code,"status":safe(e.get("status") if isinstance(e,dict) else None,r"[A-Z0-9_]{1,60}"),"errorInfo":rows[:4],"messageCategories":categories}
class Client:
 def __init__(self,token):
  need(isinstance(token,str) and 20<=len(token)<=8192 and all(32<ord(c)<127 for c in token),"TOKEN")
  self.token=token;self.opener=urllib.request.build_opener(NoRedirect())
  self.bound_name=None;self.create_sent=False;self.cancel_sent=False
 def bind(self,name):
  resource_id(name)
  need(self.create_sent and self.bound_name in (None,name),"SESSION_BIND_SCOPE")
  self.bound_name=name
 def call(self,label,method,url,body=None):
  allowed={("GET",BILLING),("GET",PROJECT),("POST",IAM),("GET",CATALOG),("GET",SESSIONS+"?pageSize=100"),("POST",CREATE)}
  if self.bound_name is not None:
   allowed|={("GET",STREAM+self.bound_name),("POST",STREAM+self.bound_name+":cancel")}
  need((method,url) in allowed,"API_ENDPOINT")
  if (method,url)==("POST",CREATE):
   need(not self.create_sent,"CREATE_ALREADY_ATTEMPTED")
   self.create_sent=True
  if self.bound_name is not None and (method,url)==("POST",STREAM+self.bound_name+":cancel"):
   need(not self.cancel_sent,"CANCEL_ALREADY_ATTEMPTED")
   self.cancel_sent=True
  data=json.dumps(body,separators=(",",":")).encode() if body is not None else None
  if method=="POST" and body is None:data=b""
  req=urllib.request.Request(url,data=data,method=method,headers={"Authorization":"Bearer "+self.token,"x-goog-user-project":P,"Accept":"application/json","Content-Type":"application/json"})
  try:
   with self.opener.open(req,timeout=8 if label.startswith(("CLEANUP","CANCEL")) else 12) as r:
    raw=r.read(1_048_577);need(len(raw)<=1_048_576,"API_BODY_LIMIT")
    obj=json.loads(raw or b"{}");need(isinstance(obj,dict),"API_BODY_TYPE")
    return r.status,obj
  except urllib.error.HTTPError as e:
   try:
    raw=e.read(65537);obj=json.loads(raw) if len(raw)<=65536 else {}
   except Exception:obj={}
   emit("API_DENIAL",step=label,**errtag(obj,e.code))
   return e.code,{}
  except (urllib.error.URLError,TimeoutError,OSError,ValueError) as e:
   emit("API_UNKNOWN",step=label,error=type(e).__name__);return 0,{}
def get200(client,label,url,method="GET",body=None):
 status,obj=client.call(label,method,url,body);need(status==200,f"{label}_HTTP_{status}")
 return obj
def resource_id(name):
 need(isinstance(name,str),"SESSION_LIST_NAME")
 for prefix in PROJECT_PREFIXES:
  if name.startswith(prefix):
   suffix=name[len(prefix):]
   need(re.fullmatch(r"[a-z0-9-]{4,63}",suffix) is not None,"SESSION_LIST_ID")
   return suffix
 raise Hold("SESSION_LIST_PROJECT")
def complete_list(c,label):
 obj=get200(c,label,SESSIONS+"?pageSize=100")
 rows=obj.get("deviceSessions",[])
 need(isinstance(rows,list) and not obj.get("nextPageToken") and len(rows)<=100 and all(isinstance(x,dict) and x.get("state") in ACTIVE_STATES|TERMINAL for x in rows),"SESSION_LIST_INCOMPLETE")
 ids=[resource_id(x.get("name")) for x in rows]
 need(len(ids)==len(set(ids)),"SESSION_LIST_DUPLICATE_ID")
 return rows,ids
def run_tag(run):
 need(isinstance(run,str) and re.fullmatch(r"[1-9][0-9]{4,20}",run),"SESSION_RUN_TAG")
 return CLIENT_NAME+"-gh-"+run
def own_tag(obj,run):
 ci=obj.get("clientInfo")
 return isinstance(ci,dict) and ci.get("client")==run_tag(run)
def preflight(c,run,clock=now):
 t=clock();checked=C.instant(FREEZE_RECEIPT["ownerCheckedUtc"])
 need(checked<=t<checked+dt.timedelta(hours=2) and t+dt.timedelta(seconds=1200)<EXPIRED_ROLE,"OWNER_QUOTA_OR_PERMISSION_EXPIRED")
 project=get200(c,"PROJECT",PROJECT);billing=get200(c,"BILLING",BILLING)
 C.authorize_plan(billing,project,30,True,True)
 iam=get200(c,"IAM",IAM,"POST",{"permissions":sorted(REQUIRED|WIDE)})
 perms=iam.get("permissions");need(isinstance(perms,list) and all(isinstance(x,str) for x in perms),"IAM_RESPONSE")
 missing=REQUIRED-set(perms);broad=WIDE&set(perms)
 # Exact GET is authoritative on the actual catalog resource even if project-level get probe is absent.
 need(not (missing-{"devicerun.devices.get"}) and not broad,"IAM_MINIMUM_OR_BREADTH")
 emit("IAM_READBACK",missing=sorted(missing),broad=sorted(broad))
 obj=get200(c,"CATALOG_FRANKEL_36",CATALOG);cat=C.catalog(obj,CATALOG_ID)
 need(cat["model"]==MODEL and cat["api"]==API and obj.get("lifecycle",{}).get("state")=="ACTIVE","CATALOG_EXACT_ACTIVE")
 rows,ids=complete_list(c,"SESSIONS")
 need(all(x["state"] in TERMINAL for x in rows),"OTHER_ACTIVE_OR_UNCHECKABLE_SESSIONS")
 need(not any(own_tag(x,run) for x in rows),"SESSION_RUN_TAG_ALREADY_IN_COMPLETE_LIST")
 prior_ids=frozenset(ids)
 emit("LEASE_PREFLIGHT_GO",project=P,billingDisabled=True,ownerUsage=0,ownerLimit=30,catalog=CATALOG_ID,model=MODEL,api=API,googlePhysical=True,availability=obj["availability"]["available"],activeCallerSessions=0,callerListComplete=True,callerListedSessions=len(rows),newRunTagAbsent=True,serverGeneratedId=True)
 return cat,prior_ids
def owned(obj,run,created_after,clock=now,expected_name=None,prior_ids=frozenset()):
 name=obj.get("name");sid=resource_id(name)
 need(sid not in prior_ids and (expected_name is None or name==expected_name),"SESSION_IDENTITY")
 ci=obj.get("clientInfo",{});need(own_tag(obj,run) and ci.get("version","gh-"+run)=="gh-"+run,"SESSION_CLIENT_IDENTITY")
 created=C.instant(obj.get("createTime"));need(created_after-dt.timedelta(seconds=3)<=created<=clock()+dt.timedelta(seconds=3),"SESSION_CREATION_TIME")
 need(obj.get("state") in ACTIVE_STATES|TERMINAL,"SESSION_STATE")
 return obj
def identity(obj,run,created_after,clock=now,expected_name=None,prior_ids=frozenset()):
 owned(obj,run,created_after,clock,expected_name,prior_ids)
 need(obj.get("androidDevice",{}).get("androidModelId")==MODEL and obj.get("androidDevice",{}).get("androidVersionId")==API,"SESSION_MODEL")
 return obj
def active_receipt(obj,cat,clock=now):
 name=obj.get("name");resource_id(name)
 # Equivalent to the frozen offline ACTIVE/time/model checks, but validate
 # provider-generated IDs with the documented full character set including
 # digit-leading IDs. Never reconstruct or substitute the authenticated name.
 need(obj.get("state")=="ACTIVE","SESSION_NOT_EXACT_ACTIVE")
 dev=obj.get("androidDevice",{})
 need(dev.get("androidModelId")==cat["model"] and dev.get("androidVersionId")==cat["api"],"SESSION_DEVICE_MISMATCH")
 ct,at,ex=(C.instant(obj.get(k)) for k in ("createTime","activeStartTime","expireTime"))
 t=clock()
 need(ct<=at<=t<ex and 0<(ex-at).total_seconds()<=C.TTL,"SESSION_DURATION")
 left=int((ex-t).total_seconds());budget=min(720,left-C.CLEANUP)
 need(budget>=480,"TOO_LITTLE_TIME_FOR_FULL_CORE_AND_CLEANUP")
 return {"resourceName":name,"sessionSHA":digest(name.encode()),"remainingSeconds":left,"instrumentBudgetSeconds":budget,"model":cat["model"],"api":cat["api"]}
def summary_session(obj):
 return {"sessionSHA":digest(obj["name"].encode()),"state":obj["state"]}
def cleanup(c,run,created,prior_ids,known_name=None,clock=now,sleep=time.sleep):
 # Bind exactly one newly generated resource only after authenticated ownership,
 # complete prior-list difference, unique client tag and bounded creation time.
 obj=None;until=clock()+dt.timedelta(seconds=75)
 if known_name is not None:
  resource_id(known_name)
  status,o=c.call("CLEANUP_EXACT_GET","GET",STREAM+known_name)
  if status==200:obj=owned(o,run,created,clock,known_name,prior_ids)
 # Unknown submission or unavailable exact read: require unique matching new tag
 # in a complete caller list. Count before checking age/version to reject ambiguity.
 if obj is None:
  for i in range(3):
   if clock()>=until:break
   rows,ids=complete_list(c,"CLEANUP_OWNED_LIST")
   matches=[row for row in rows if own_tag(row,run)]
   need(len(matches)<=1,"CLEANUP_AMBIGUOUS_RUN_TAG")
   if matches:
    obj=owned(matches[0],run,created,clock,known_name,prior_ids)
    c.bind(obj["name"]);break
   if i<2:sleep(3)
 if obj is None:
  emit("CLEANUP_NO_MATCH_IN_COMPLETE_CALLER_LIST",returnConfirmed=False);return False
 name=obj["name"];sha_name=digest(name.encode())
 if obj["state"]!="FINISHED":
  status,_=c.call("CANCEL_EXACT_ONCE","POST",STREAM+name+":cancel")
  emit("CANCEL_RECEIPT",http=status,sessionSHA=sha_name)
  cancel_ok=status==200
 else:
  emit("SESSION_ALREADY_FINISHED_NO_CANCEL_NEEDED",sessionSHA=sha_name);cancel_ok=False
 for _ in range(9):
  if clock()>=until:break
  status,o=c.call("CLEANUP_FINISHED_GET","GET",STREAM+name)
  if status==200:
   o=owned(o,run,created,clock,name,prior_ids)
   if o["state"]=="FINISHED":
    emit("CLEANUP_FINISHED",sessionSHA=sha_name,cancelAcknowledged=cancel_ok);return cancel_ok
  sleep(3)
 emit("CLEANUP_NOT_CONFIRMED",sessionSHA=sha_name)
 return False
def lifecycle(c,run,exercise,clock=now,sleep=time.sleep):
 cat,prior_ids=preflight(c,run,clock);created=clock();create_attempted=False
 tested=False;returned=False;known_name=None
 try:
  # Mark before request so timeout/unknown result still triggers exact cleanup.
  # NO query parameters: the supported gateway generates a resource ID.
  create_attempted=True
  status,o=c.call("CREATE_EXACT_ONCE","POST",CREATE,{"androidDevice":{"androidModelId":MODEL,"androidVersionId":API},"ttl":"900s","clientInfo":{"client":run_tag(run),"version":"gh-"+run}})
  emit("CREATE_RECEIPT",http=status,serverGeneratedId=True,runTagSHA=digest(run_tag(run).encode()))
  need(status in (200,201),"CREATE_NOT_CONFIRMED")
  owned(o,run,created,clock,prior_ids=prior_ids);c.bind(o["name"]);known_name=o["name"]
  identity(o,run,created,clock,known_name,prior_ids)
  emit("CREATE_BOUND_NEW_CANONICAL",**summary_session(o),priorListExcluded=True)
  for _ in range(24):
   status,o=c.call("GET_EXACT_ALLOCATION","GET",STREAM+known_name);need(status==200,"ALLOCATION_READ_FAILED")
   identity(o,run,created,clock,known_name,prior_ids)
   if o["state"]=="ACTIVE":
    lease=active_receipt(o,cat,clock);emit("ACTIVE_DEVICE_RECEIPT",model=MODEL,api=API,**summary_session(o),remaining=lease["remainingSeconds"]);break
   need(o["state"] in {"REQUESTED","PENDING"},"ALLOCATION_TERMINAL")
   need(clock()<created+dt.timedelta(seconds=115),"ALLOCATION_DEADLINE")
   sleep(5)
  else:raise Hold("ALLOCATION_TIMEOUT")
  exercise(c,run,created,cat,lease)
  tested=True
 except BaseException as problem:
  emit("LEASE_OR_RUNTIME_HOLD",reason=safe_reason(problem))
  raise
 finally:
  if create_attempted:
   try:returned=cleanup(c,run,created,prior_ids,known_name,clock,sleep)
   except BaseException as problem:emit("CLEANUP_HOLD",reason=safe_reason(problem))
 need(tested and returned,"RUNTIME_OR_RETURN_INCOMPLETE")
 emit("PUBLIC_PAIR_REAL_ARM_CORE_GATE_GO",sessionSHA=digest(known_name.encode()),model=MODEL,api=API,cleanup="FINISHED",old="0.8.26",new="0.8.27")

def parse_instrument(text):
 need(isinstance(text,str) and len(text)<=1_000_000,"INSTRUMENT_SIZE")
 lines=text.replace("\r\n","\n").splitlines()
 need(not any(re.search(r"(?:FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Error=|DISCOVERY_ONLY_NO_RUNTIME|shortMsg=|longMsg=|Process crashed)",x,re.I) for x in lines),"INSTRUMENT_NEGATIVE")
 marks=[];fields={};finished=False;result=False
 expected={"id":"WeaveArmHostInstrumentation","numtests":"1","current":"1","class":C.SELECTOR.split("#")[0],"test":C.SELECTOR.split("#")[1]}
 for i,line in enumerate(lines):
  if line.startswith("INSTRUMENTATION_STATUS: "):
   need(not result and not finished,"INSTRUMENT_TRAILING_STATUS")
   key,sep,val=line[len("INSTRUMENTATION_STATUS: "):].partition("=")
   need(sep and key not in fields,"INSTRUMENT_STATUS_DUPLICATE")
   fields[key]=val
  elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
   need(not result and not finished and all(fields.get(k)==v for k,v in expected.items()) and set(fields)<=set(expected)|{"stream"},"INSTRUMENT_STATUS_ID")
   code=line.split(": ",1)[1];marks.append(code);fields={}
  elif line.startswith("INSTRUMENTATION_RESULT: "):
   need(marks==["1","0"] and not fields and not result and line.startswith("INSTRUMENTATION_RESULT: stream="),"INSTRUMENT_RESULT")
   result=True
  elif line.startswith("INSTRUMENTATION_CODE: "):
   need(result and not finished and line=="INSTRUMENTATION_CODE: -1" and all(not l.strip() for l in lines[i+1:]),"INSTRUMENT_FINAL")
   finished=True
  elif line.startswith("INSTRUMENTATION_"):
   raise Hold("INSTRUMENT_UNEXPECTED_DIRECTIVE")
 need(marks==["1","0"] and finished and result and not fields and sum(l.strip()=="OK (1 test)" for l in lines)==1,"INSTRUMENT_EXACT_ONE")
 ok_index=next(i for i,l in enumerate(lines) if l.strip()=="OK (1 test)")
 result_index=next(i for i,l in enumerate(lines) if l.startswith("INSTRUMENTATION_RESULT: "))
 final_index=next(i for i,l in enumerate(lines) if l=="INSTRUMENTATION_CODE: -1")
 need(result_index<ok_index<final_index,"INSTRUMENT_RESULT_ORDER")
def parse_marker(text,session_sha,budget):
 marker="PUBLIC_GOOGLE_STREAM_PHYSICAL_CORE_UPGRADE_GO"
 rows=[l for l in text.replace("\r\n","\n").splitlines() if marker in l]
 need(len(rows)==1 and rows[0].startswith(marker+" "), "LIVE_MARKER_UNIQUE")
 state=r"State\[versionCode=(\d+), version=([0-9.]+), uid=(\d+), firstInstallTime=(\d+), signer=([a-f0-9]{64}), abi=(arm64-v8a), baseSha=([a-f0-9]{64})\]"
 proof=r"RuntimeProof\[stamp=([a-f0-9]{7}|[a-f0-9]{40}), pid=(\d+), samples=(\d+), stableMs=(\d+), disconnected=(true)\]"
 exp=marker+r" selection=Lease\[model=frankel, api=36, sessionSHA="+re.escape(session_sha)+r", seconds="+str(budget)+r"\] fingerprintSHA=([a-f0-9]{64}) old="+state+r" new="+state+r" oldCore="+proof+r" newCore="+proof+r" bootSHA=([a-f0-9]{64}) marker=WeavePilotLocal194"
 m=re.fullmatch(exp,rows[0]);need(m is not None,"LIVE_MARKER_FORMAT")
 g=m.groups();fingerprint=g[0];old=g[1:8];new=g[8:15];a=g[15:20];b=g[20:25];boot=g[25]
 need(old[0:2]==("194","0.8.26") and new[0:2]==("195","0.8.27") and old[2:4]==new[2:4] and int(old[2])>0 and int(old[3])>0,"INSTALL_IDENTITY")
 need(old[4:]==(PROD_SIGNER,"arm64-v8a",C.PAIR[0][2]) and new[4:]==(PROD_SIGNER,"arm64-v8a",C.PAIR[1][2]),"INSTALLED_PAIR")
 for x in (a,b):need(CORE.startswith(x[0]) and int(x[1])>0 and int(x[2])>=3 and int(x[3])>=10000,"LIVE_CORE_PROOF")
 need(fingerprint!="0"*64 and boot!="0"*64,"DEVICE_FINGERPRINT_BOOT")
 return {"uidRetained":True,"firstInstallRetained":True,"exactProductionSigner":True,"oldSha":old[-1],"newSha":new[-1],"oldCore":a[0],"newCore":b[0],"oldSamples":int(a[2]),"newSamples":int(b[2]),"oldStableMs":int(a[3]),"newStableMs":int(b[3]),"oldDisconnected":True,"newDisconnected":True,"fingerprintSHA":fingerprint,"bootSHA":boot,"marker":"WeavePilotLocal194"}
class LocalAdb:
 def __init__(self,d):
  self.d=d;self.adb=d/"adb";self.proc=None
  need(re.fullmatch(r"/[A-Za-z0-9_./-]+",str(d)) and not d.is_symlink(),"PRIVATE_ADB_PATH")
  home=d/"adb-home";home.mkdir(mode=0o700)
  bind=socket.socket();bind.bind(("127.0.0.1",0));self.port=bind.getsockname()[1];bind.close()
  self.env={k:v for k,v in os.environ.items() if not any(k.startswith(x) for x in ("ADB_","ANDROID_ADB_","ANDROID_SERIAL","ACTIONS_ID_TOKEN_","GOOGLE_APPLICATION_CREDENTIALS","CLOUDSDK_")) and k not in {"STREAM_ACCESS_TOKEN","FTL_SHORT_ACCESS_TOKEN","GITHUB_TOKEN","HOME","ANDROID_USER_HOME"}}
  self.env.update(HOME=str(home),ANDROID_USER_HOME=str(home),ADB_MDNS_AUTO_CONNECT="0",ADB_MDNS_OPENSCREEN="0",ADB_LIBUSB="0")
  w=d/"forwarder-path";w.mkdir(mode=0o700)
  wrapper=w/"adb"
  # Only the exact official forwarder's connect/disconnect call is accepted. No default server.
  wrapper.write_text("#!/bin/bash\nset -eu\n[ \"$#\" = 2 ]\ncase \"$1\" in connect|disconnect);;*)exit 9;;esac\n[[ \"$2\" =~ ^localhost:[0-9]{1,5}$ ]]\nexec timeout 15s \""+str(self.adb)+"\" -H 127.0.0.1 -P "+str(self.port)+" \"$@\"\n")
  wrapper.chmod(0o700)
  self.env["PATH"]=str(w)+":"+os.environ.get("PATH","/usr/bin:/bin")
  self.original_env={}
 def open(self):
  self.proc=subprocess.Popen([str(self.adb),"-L","tcp:localhost:"+str(self.port),"server","nodaemon"],env=self.env,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
  for _ in range(40):
   need(self.proc.poll() is None,"PRIVATE_ADB_CHILD_EXIT")
   try:
    with socket.create_connection(("127.0.0.1",self.port),timeout=.2):break
   except OSError:time.sleep(.1)
  else:raise Hold("PRIVATE_ADB_LISTENER")
  # Linux SDK only accepts literal localhost as an explicit listening host. Independently
  # verify this exact spawned PID owns the smartsocket and it is not a wildcard listener.
  procdir=Path("/proc")/str(self.proc.pid)
  owned_inodes=set()
  for fd in (procdir/"fd").iterdir():
   try:m=re.fullmatch(r"socket:\[(\d+)\]",os.readlink(fd))
   except OSError:continue
   if m:owned_inodes.add(m.group(1))
  listeners=[]
  for name in ("tcp","tcp6"):
   for row in (procdir/"net"/name).read_text().splitlines()[1:]:
    fields=row.split()
    address,port=fields[1].split(":")
    if int(port,16)==self.port and fields[3]=="0A":
     listeners.append((address,fields[9]))
  need(listeners and all(address in {"0100007F","00000000000000000000000001000000"} and inode in owned_inodes for address,inode in listeners),"PRIVATE_ADB_LISTENER_OWNERSHIP")
  listing=subprocess.run(self.argv("devices","-l"),env=self.env,text=True,capture_output=True,timeout=8)
  need(listing.returncode==0 and listing.stdout.strip()=="List of devices attached" and self.proc.poll() is None,"PRIVATE_ADB_NOT_EMPTY")
  # Official forwarder subprocess inherits the exact wrapper; credentials are not in env.
  for k in ("PATH","HOME","ANDROID_USER_HOME","ADB_MDNS_AUTO_CONNECT","ADB_MDNS_OPENSCREEN","ADB_LIBUSB"):
   self.original_env[k]=os.environ.get(k);os.environ[k]=self.env[k]
  emit("PRIVATE_ADB_TOOL_GO",version="37.0.3-16887417",empty=True)
 def argv(self,*a):return [str(self.adb),"-H","127.0.0.1","-P",str(self.port),*a]
 async def command(self,*args,timeout=15):
  need(self.proc is not None and self.proc.poll() is None,"PRIVATE_ADB_CHILD_EXIT")
  proc=await asyncio.create_subprocess_exec(*self.argv(*args),env=self.env,stdout=asyncio.subprocess.PIPE,stderr=asyncio.subprocess.PIPE)
  try:out,err=await asyncio.wait_for(proc.communicate(),timeout)
  except BaseException:
   if proc.returncode is None:proc.kill()
   try:await asyncio.wait_for(proc.wait(),3)
   except Exception:pass
   raise
  need(self.proc.poll() is None and len(out)+len(err)<=1_000_000,"ADB_CHILD_OR_OUTPUT")
  need(proc.returncode==0,"ADB_COMMAND_FAILED")
  return out.decode("utf-8",errors="strict").replace("\r\n","\n"),err.decode("utf-8",errors="replace")
 def close(self):
  for k,v in self.original_env.items():
   if v is None:os.environ.pop(k,None)
   else:os.environ[k]=v
  if self.proc and self.proc.poll() is None:
   self.proc.terminate()
   try:self.proc.wait(timeout=4)
   except subprocess.TimeoutExpired:self.proc.kill();self.proc.wait(timeout=3)
  emit("PRIVATE_ADB_LOCAL_STOPPED",ownedChildStarted=self.proc is not None,ownedChildStopped=self.proc is not None and self.proc.poll() is not None)
async def device_test(c,run,created,cat,lease,adb,module,d):
 resource_name=lease.get("resourceName");resource_id(resource_name);need(resource_name==c.bound_name,"FORWARDER_CANONICAL_NAME")
 f=module.AdbForwarder(resource_name,access_token=c.token,endpoint="devicestreaming.googleapis.com",timeout=float(lease["remainingSeconds"]))
 try:
  stage_deadline=time.monotonic()+lease["remainingSeconds"]-590
  need(stage_deadline-time.monotonic()>=30,"INSUFFICIENT_INITIAL_TIME")
  await asyncio.wait_for(f.start(),min(25,max(1,stage_deadline-time.monotonic())))
  need(isinstance(f.port,int) and 1024<=f.port<=65535 and f.server is not None and f.receive_task is not None and not f.receive_task.done(),"FORWARDER_NOT_LIVE")
  serial=None
  for i in range(12):
   need(time.monotonic()<stage_deadline,"STAGE_DEADLINE")
   out,_=await adb.command("devices","-l",timeout=min(5,max(1,stage_deadline-time.monotonic())))
   rows=[x.split() for x in out.splitlines() if x.strip() and not x.startswith("List of devices")]
   if rows:
    need(len(rows)==1 and rows[0][0] in {f"localhost:{f.port}",f"127.0.0.1:{f.port}"},"UNEXPECTED_ADB_TRANSPORT")
    if rows[0][1]=="device":serial=rows[0][0];C.inventory(out,serial);break
   need(not f.receive_task.done(),"FORWARDER_STREAM_ENDED")
   await asyncio.sleep(1)
  need(serial is not None,"NO_EXACT_ADB_DEVICE")
  staging=True
  async def cmd(*a,timeout=15):
   need(not f.receive_task.done(),"FORWARDER_STREAM_ENDED")
   if staging:
    need(time.monotonic()<stage_deadline,"STAGE_DEADLINE")
    timeout=min(timeout,max(1,stage_deadline-time.monotonic()))
   return (await adb.command("-s",serial,*a,timeout=timeout))[0]
  async def prop(k):return (await cmd("shell","getprop",k,timeout=8)).strip()
  # Actual transport, not claim inferred from a successful localhost connect.
  need((await cmd("get-state",timeout=5)).strip()=="device","ADB_STATE")
  physical={}
  for k in ("ro.product.manufacturer","ro.product.device","ro.build.version.sdk","ro.product.cpu.abi","ro.product.cpu.abilist","ro.product.cpu.abilist64","ro.kernel.qemu","ro.dalvik.vm.native.bridge","ro.enable.native.bridge.exec","ro.dalvik.vm.isa.arm64","sys.boot_completed"):
   physical[k]=await prop(k)
  need(physical["ro.product.manufacturer"].lower()=="google" and physical["ro.product.device"]==MODEL and physical["ro.build.version.sdk"]==API and physical["ro.product.cpu.abi"]=="arm64-v8a" and re.fullmatch(r"arm64-v8a(,armeabi-v7a)?(,armeabi)?",physical["ro.product.cpu.abilist"]) and physical["ro.product.cpu.abilist64"]=="arm64-v8a" and physical["ro.kernel.qemu"] in ("","0") and all(physical[k] in ("","0","false") for k in ("ro.dalvik.vm.native.bridge","ro.enable.native.bridge.exec")) and physical["ro.dalvik.vm.isa.arm64"] in ("","arm64") and physical["sys.boot_completed"]=="1" and (await cmd("shell","uname","-m",timeout=8)).strip()=="aarch64","LIVE_NOT_EXACT_NATIVE_GOOGLE_ARM")
  for pkg in ("io.weave.client.next","io.weave.qa.armhostprobe","io.weave.qa.armhostprobe.test"):
   need(not (await cmd("shell","pm","list","packages",pkg,timeout=8)).strip(),"DEVICE_NOT_FRESH")
  for name,(_,size,expected) in PUBLIC.items():
   remote="/data/local/tmp/"+name
   await cmd("shell","test","!","-e",remote,timeout=8);await cmd("shell","test","!","-L",remote,timeout=8)
   await cmd("push",str(d/name),remote,timeout=50)
   need((await cmd("shell","stat","-c","%s",remote,timeout=8)).strip()==str(size),"REMOTE_PUBLIC_SIZE")
   line=(await cmd("shell","sha256sum",remote,timeout=20)).strip()
   need(re.fullmatch(re.escape(expected)+r"\s+\*?"+re.escape(remote),line),"REMOTE_PUBLIC_SHA")
  for name in ("controller.apk","tester.apk"):
   out=await cmd("install","--no-streaming",str(HERE/name),timeout=50)
   need(sum(x.strip()=="Success" for x in out.splitlines())==1 and not re.search(r"Failure|Error",out,re.I),"QA_INSTALL_RECEIPT")
  # Rebind provider receipt and inventory immediately before the actual exact single-test instrumentation.
  status,obj=await asyncio.to_thread(c.call,"PREINSTRUMENT_EXACT_ACTIVE","GET",STREAM+resource_name)
  need(status==200,"PREINSTRUMENT_SESSION");identity(obj,run,created,now,resource_name)
  fresh=active_receipt(obj,cat,now);budget=min(720,fresh["remainingSeconds"]-110)
  need(budget>=480,"INSUFFICIENT_TEST_TIME_AFTER_STAGING")
  staging=False
  out,_=await adb.command("devices","-l",timeout=5);C.inventory(out,serial)
  emit("PHYSICAL_DEVICE_BOUND",model=MODEL,api=API,nativeArm64=True,physical=True,exactPublicStaged=2,qaApksInstalled=2,sessionSHA=fresh["sessionSHA"],budget=budget)
  out=await cmd("shell","am","instrument","-w","-r","-e","class",C.SELECTOR,"-e","weaveProviderMode","google-device-streaming-physical","-e","weaveProviderModel",MODEL,"-e","weaveProviderApi",API,"-e","weaveProviderSessionSHA",fresh["sessionSHA"],"-e","weaveBudgetSeconds",str(budget),C.RUNNER,timeout=budget+8)
  parse_instrument(out)
  log=await cmd("shell","logcat","-d","-v","raw","-s","WeaveArmHostProbe:I",timeout=12)
  result=parse_marker(log,fresh["sessionSHA"],budget)
  # The physical instrumentation removes exactly its own staged public pair; verify independently.
  for name in PUBLIC:
   await cmd("shell","test","!","-e","/data/local/tmp/"+name,timeout=5)
   await cmd("shell","test","!","-L","/data/local/tmp/"+name,timeout=5)
  emit("PHYSICAL_EXACT_ONE_RUNTIME_PASS",selector=C.SELECTOR,sessionSHA=fresh["sessionSHA"],**result)
 finally:
  try:await asyncio.wait_for(f.stop(),8)
  except BaseException:emit("LOCAL_FORWARDER_STOP_BOUNDED",providerCancelStillRequired=True)
def execute(run):
 d=checked_stage(run);module=dependency_check()
 token=os.environ.pop("STREAM_ACCESS_TOKEN","")
 # No raw auth/provider body, no ADC file, and no token in subprocess environment.
 need(not os.environ.get("GOOGLE_APPLICATION_CREDENTIALS"),"UNEXPECTED_CREDENTIAL_FILE")
 for k in tuple(os.environ):
  if k.startswith(("ACTIONS_ID_TOKEN_","ADB_","ANDROID_ADB_")) or k in {"GITHUB_TOKEN","ACTIONS_RUNTIME_TOKEN","FTL_SHORT_ACCESS_TOKEN","ANDROID_SERIAL","ANDROID_USER_HOME"}:os.environ.pop(k,None)
 logging.disable(logging.CRITICAL)
 from absl import logging as absl_logging
 absl_logging.set_verbosity(absl_logging.FATAL)
 client=Client(token);adb=LocalAdb(d)
 try:
  adb.open()
  lifecycle(client,run,lambda c,r,t,cat,lease:asyncio.run(device_test(c,r,t,cat,lease,adb,module,d)))
 finally:adb.close()
def main():
 run=env_scope();mode=sys.argv[1] if len(sys.argv)==2 else ""
 need(mode in {"stage","tools","execute"},"MODE")
 if mode=="stage":stage(run)
 elif mode=="tools":
  checked_stage(run);dependency_check();emit("PINNED_DEPENDENCIES_AND_ADB_GO",wheels=21,python="3.12",noApiCall=True)
 else:
  def terminate(signum,frame):raise Hold("SIGNAL_TERMINATION")
  signal.signal(signal.SIGTERM,terminate);signal.signal(signal.SIGINT,terminate)
  execute(run)
if __name__=="__main__":
 try:main()
 except BaseException as e:
  # Only fixed Hold reason codes (no raw errors, response bodies, environment or tokens).
  emit("PHYSICAL_PUBLIC_PAIR_HOLD",reason=safe_reason(e))
  raise SystemExit(2)
