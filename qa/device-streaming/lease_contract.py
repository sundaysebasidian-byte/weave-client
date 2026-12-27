#!/usr/bin/env python3
"""Offline schema/command plan only. Does NOT call Google API, adb or create/cancel a session.
Real execution requires freshly authenticated provider receipts and explicit approved owner scope."""
from pathlib import Path
import datetime as dt, hashlib, json, re, sys, urllib.parse
P="weave-arm-qa"; NUMBER="796863346067"; TTL=900; CLEANUP=90
FORWARDER_SHA="2d72b7b56d665703a1e04440aadb1fe558378b84190fc3b64a2af6d8463ac490"
RUNNER="io.weave.qa.armhostprobe.test/io.weave.qa.armhostprobe.ArmHostInstrumentation"
SELECTOR="io.weave.qa.armhostprobe.PlatformPublicPairTest#exactPublicNativeArmVirtualPairKeepsIdentityMarkerAndCurrentCore"
CTRL_SHA="b04934aade6bd696e6fdcfb391bbbc1cc4d29ca070bf482b64d661822c6e4c79"
TEST_SHA="69a324f44e534e76873d273b873165a0c2957e242c3fe65ce4a4efcb826d2a7c"
PAIR=(("weave-public-194.apk",23665287,"6504e1946f91cbe1c6380fd52cfa532cad556b1455aa23031f24c074a5c18f03"),("weave-public-195.apk",23661191,"e49e654c3317c8b0083a47732726027b8583ae9724feed1c871c35da44a05e8e"))
class Hold(Exception):pass
def need(ok,why):
 if not ok:raise Hold(why)
def digest(x):return hashlib.sha256(x).hexdigest()
def instant(s):
 need(isinstance(s,str) and re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?Z",s),"BAD_UTC")
 return dt.datetime.fromisoformat(s.replace("Z","+00:00"))
def file_check(p,size,sha):
 need(p.is_absolute() and p.is_file() and not p.is_symlink() and p.stat().st_size==size,"FILE")
 with p.open("rb") as f:need(hashlib.file_digest(f,"sha256").hexdigest()==sha,"SHA")
def catalog(obj,selected_id):
 need(isinstance(selected_id,str) and re.fullmatch(r"[A-Za-z0-9_.-]{1,80}",selected_id),"CATALOG_ID")
 need(obj.get("name")==f"projects/{P}/locations/global/devices/{selected_id}","CATALOG_PROJECT_ID")
 need(obj.get("manufacturer")=="Google" and obj.get("platform")=="ANDROID" and obj.get("hardwareType")=="PHYSICAL","NON_GOOGLE_PHYSICAL")
 model=obj.get("modelCode");api=obj.get("osVersion")
 need(isinstance(model,str) and re.fullmatch(r"[a-z0-9_-]{1,64}",model) and api in ("35","36"),"MODEL_API")
 abis=obj.get("androidDetails",{}).get("supportedAbis",[])
 need(isinstance(abis,list) and abis and abis[0]=="arm64-v8a" and all(a in {"arm64-v8a","armeabi-v7a","armeabi"} for a in abis),"ABI")
 products=obj.get("supportedProducts",[])
 need(isinstance(products,list) and any(isinstance(x,dict) and isinstance(x.get("deviceStreaming"),dict) for x in products),"STREAMING_PRODUCT")
 lab=obj.get("labInfo",{})
 need(isinstance(lab,dict) and lab.get("displayName","")=="" and obj.get("accessDeniedReasons",[])==[],"PARTNER_OR_DENIED")
 need(obj.get("availability",{}).get("available") in {"AVAILABILITY_LOW","AVAILABILITY_MEDIUM","AVAILABILITY_HIGH"},"NO_CONFIRMED_IDLE_CAPACITY")
 return {"id":selected_id,"model":model,"api":api,"abis":abis}
def authorize_plan(billing,project,remaining_minutes,no_other_active,reviewed_quota_receipt):
 need(project.get("name")=="projects/"+NUMBER and project.get("projectId")==P and project.get("state")=="ACTIVE","PROJECT")
 need(billing.get("name")==f"projects/{P}/billingInfo" and billing.get("projectId")==P and billing.get("billingEnabled") is False and billing.get("billingAccountName","")=="","BILLING_NOT_PROVED_DISABLED")
 # Caller-owned sessions alone do NOT prove project-wide quota. These externally verified
 # inputs must come from current owner/provider evidence. Offline shape is not authentication.
 need(type(remaining_minutes) is int and 15<=remaining_minutes<=30 and no_other_active is True and reviewed_quota_receipt is True,"QUOTA_OR_ACTIVE_RESERVATION_UNVERIFIED")
def session_name(sid):
 need(isinstance(sid,str) and re.fullmatch(r"[a-z][a-z0-9-]{3,62}",sid),"SESSION_ID")
 return f"projects/{P}/deviceSessions/{sid}"
def api_plan(c,sid):
 name=session_name(sid);encoded=urllib.parse.quote(sid,safe="")
 return {"create":{"method":"POST","url":f"https://devicestreaming.googleapis.com/v1/projects/{P}/deviceSessions?deviceSessionId={encoded}",
                   "body":{"androidDevice":{"androidModelId":c["model"],"androidVersionId":c["api"]},"ttl":"900s","clientInfo":{"client":"weave-public-upgrade-qa"}}},
         "get":{"method":"GET","url":"https://devicestreaming.googleapis.com/v1/"+name},
         "cancel_exact":{"method":"POST","url":"https://devicestreaming.googleapis.com/v1/"+name+":cancel","body":"empty"},
         "maxReservations":1,"retryCreate":False,"extend":False,"unknownCreate":"Inspect the exact chosen session resource; never retry creation. Cancel only an authenticated exact owned nonterminal session.","notExecutable":True}
def active_session(obj,c,sid,now):
 name=session_name(sid)
 need(obj.get("name")==name and obj.get("state")=="ACTIVE","SESSION_NOT_EXACT_ACTIVE")
 dev=obj.get("androidDevice",{});need(dev.get("androidModelId")==c["model"] and dev.get("androidVersionId")==c["api"],"SESSION_DEVICE_MISMATCH")
 ct,at,ex=(instant(obj.get(k)) for k in ("createTime","activeStartTime","expireTime"))
 need(ct<=at<=now<ex and 0<(ex-at).total_seconds()<=TTL,"SESSION_DURATION")
 left=int((ex-now).total_seconds())
 budget=min(720,left-CLEANUP)
 need(budget>=480,"TOO_LITTLE_TIME_FOR_FULL_CORE_AND_CLEANUP")
 return {"sessionSHA":digest(name.encode()),"remainingSeconds":left,"instrumentBudgetSeconds":budget,"model":c["model"],"api":c["api"]}
def cleanup_verified(obj,sid):
 need(obj.get("name")==session_name(sid),"CLEANUP_OTHER_SESSION")
 # A terminal readback is required, not just a successful request or local disconnect.
 need(obj.get("state")=="FINISHED","CLEANUP_NOT_FINISHED")
 return True
def inventory(listing,serial):
 m=re.fullmatch(r"(?:localhost|127\.0\.0\.1):([1-9][0-9]{0,4})",serial or "")
 need(m and 1024<=int(m.group(1))<=65535,"LOOPBACK_ENDPOINT")
 rows=[x.split() for x in listing.splitlines() if x.strip() and not x.startswith("List of devices") and not x.startswith("*")]
 need(len(rows)==1 and rows[0][:2]==[serial,"device"],"ADB_NOT_SINGLE_OWNED_ENDPOINT")
def command_plan(adb,port,serial,lease,root,old,new,controller,tester):
 need(isinstance(port,int) and 1024<=port<=65535,"ADB_SERVER_PORT")
 inventory("List of devices attached\n"+serial+" device\n",serial)
 need(adb.is_absolute() and adb.is_file() and not adb.is_symlink() and root.is_absolute(),"ADB_AND_SCRATCH")
 for p,(_,size,sha) in zip((old,new),PAIR):file_check(p,size,sha)
 file_check(controller,29075,CTRL_SHA);file_check(tester,12691,TEST_SHA)
 cmd=[str(adb),"-P",str(port),"-s",serial]
 paths=["/data/local/tmp/"+x[0] for x in PAIR]
 def argv(*a):return cmd+list(a)
 return {"preinstall_readonly":[argv("shell","getprop","ro.product.device"),argv("shell","getprop","ro.product.cpu.abi"),argv("shell","uname","-m"),argv("shell","pm","list","packages","io.weave.client.next"),
                               argv("shell","test","!","-e",paths[0]),argv("shell","test","!","-L",paths[0]),argv("shell","test","!","-e",paths[1]),argv("shell","test","!","-L",paths[1])],
         "owned_staging":[argv("push",str(old),paths[0]),argv("push",str(new),paths[1]),argv("install",str(controller)),argv("install",str(tester))],
         "instrument":[*cmd,"shell","am","instrument","-w","-r","-e","class",SELECTOR,"-e","weaveProviderMode","google-device-streaming-physical",
                       "-e","weaveProviderModel",lease["model"],"-e","weaveProviderApi",lease["api"],"-e","weaveProviderSessionSHA",lease["sessionSHA"],
                       "-e","weaveBudgetSeconds",str(lease["instrumentBudgetSeconds"]),RUNNER],
         "requiresFreshAuthenticatedSessionRecheckImmediatelyBeforeTest":True,"notExecutable":True}
if __name__=="__main__":
 print("SOURCE_ONLY_LEASE_CONTRACT_NO_API_ADB_OR_DEVICE_ACTION")
