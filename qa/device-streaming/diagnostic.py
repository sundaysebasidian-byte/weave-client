#!/usr/bin/env python3
"""Only read-only diagnostic calls for dedicated project weave-arm-qa; no session create or cancel."""
from collections import Counter
import json, os, re, urllib.error, urllib.parse, urllib.request
from pathlib import Path
PROJECT="weave-arm-qa"; NUMBER="796863346067"
REPO="sundaysebasidian-byte/weave-client"; REF="refs/heads/weave-ftl-arm-qa"
WORKFLOW=REPO+"/.github/workflows/ftl-native-arm-qa.yml@"+REF
legacy={f"cloudtestservice.devicesession.{verb}" for verb in ("create","get","list","use","cancel","update")}
stream={f"devicestreaming.deviceSessions.{verb}" for verb in ("create","get","list","use","cancel","update")}
required=(stream-{"devicestreaming.deviceSessions.update"}) | {"serviceusage.services.use","devicerun.devices.get","devicerun.devices.list","resourcemanager.projects.get"}
diagnose=legacy|stream|required|{"cloudtestservice.environmentcatalog.get","serviceusage.services.get","serviceusage.quotas.get","resourcemanager.projects.setIamPolicy","serviceusage.services.enable","compute.instances.create","iam.serviceAccounts.create"}
broad={"resourcemanager.projects.setIamPolicy","serviceusage.services.enable","compute.instances.create","iam.serviceAccounts.create"}
urls={
 "billing":"https://cloudbilling.googleapis.com/v1/projects/"+PROJECT+"/billingInfo",
 "project":"https://cloudresourcemanager.googleapis.com/v3/projects/"+PROJECT,
 "iam":"https://cloudresourcemanager.googleapis.com/v1/projects/"+PROJECT+":testIamPermissions",
 "old_catalog":"https://testing.googleapis.com/v1/testEnvironmentCatalog/ANDROID?"+urllib.parse.urlencode({"projectId":PROJECT}),
 "new_catalog":"https://devicerun.googleapis.com/v1alpha/projects/"+PROJECT+"/locations/global/devices?"+urllib.parse.urlencode({"filter":'platform = "ANDROID" AND hardwareType = "PHYSICAL" AND manufacturer = "Google" AND (osVersion = "35" OR osVersion = "36")',"pageSize":100}),
 "sessions":"https://devicestreaming.googleapis.com/v1/projects/"+PROJECT+"/deviceSessions?"+urllib.parse.urlencode({"pageSize":50})
}
class Hold(Exception):pass
def need(ok,why):
 if not ok:raise Hold(why)
def scope(env,event):
 exp={"GITHUB_ACTIONS":"true","GITHUB_REPOSITORY":REPO,"GITHUB_REPOSITORY_ID":"1335945585","GITHUB_REPOSITORY_OWNER_ID":"292981763","GITHUB_REF":REF,"GITHUB_WORKFLOW_REF":WORKFLOW,"GITHUB_EVENT_NAME":"push","GITHUB_RUN_ATTEMPT":"1"}
 need(all(env.get(k)==v for k,v in exp.items()),"SCOPE")
 sha=env.get("GITHUB_SHA","");need(re.fullmatch("[a-f0-9]{40}",sha) and env.get("GITHUB_WORKFLOW_SHA")==sha,"SHA")
 need(event.get("ref")==REF and event.get("after")==sha and isinstance(event.get("before"),str) and re.fullmatch("[a-f0-9]{40}",event["before"]) and event["before"] not in {sha,"0"*40} and all(event.get(x)is False for x in ("created","deleted","forced")),"PUSH")
 repo=event.get("repository");need(isinstance(repo,dict) and repo.get("id")==1335945585 and repo.get("owner",{}).get("id")==292981763,"REPO")
def safe(v,pattern,maxsize=80):
 if isinstance(v,str) and len(v)<=maxsize and re.fullmatch(pattern,v):return v
 return "UNKNOWN"
def error_summary(body,code):
 obj=body.get("error",{}) if isinstance(body,dict) else {}
 obj=obj if isinstance(obj,dict) else {};details=obj.get("details",[])
 rows=[]
 for x in details if isinstance(details,list) else []:
  if not isinstance(x,dict) or x.get("@type")!="type.googleapis.com/google.rpc.ErrorInfo":continue
  m=x.get("metadata",{})
  service=m.get("service") if isinstance(m,dict) else None
  rows.append({"reason":safe(x.get("reason"),r"[A-Z0-9_]+"),"service":safe(service,r"[a-z0-9.-]+\.googleapis\.com",100)})
  if len(rows)>=8:break
 return {"status":safe(obj.get("status"),r"[A-Z0-9_]+"),"http":code,"errorInfo":rows}
def project(obj):
 return {"identityExact":obj.get("name")=="projects/"+NUMBER and obj.get("projectId")==PROJECT and obj.get("state")=="ACTIVE"}
def billing(obj):
 return {"identityExact":obj.get("name")=="projects/"+PROJECT+"/billingInfo" and obj.get("projectId")==PROJECT,
         "billingDisabled":obj.get("billingEnabled") is False and obj.get("billingAccountName","")==""}
def iam(obj):
 p=obj.get("permissions")
 need(isinstance(p,list) and all(isinstance(x,str) for x in p),"IAM_RESPONSE")
 g=set(p)
 return {"newMissing":sorted(required-g),"legacyMissing":sorted(legacy-g),"broadTripwires":sorted(broad&g),"provided":sorted(diagnose&g)}
def valid_abis(abis):
 return isinstance(abis,list) and bool(abis) and abis[0]=="arm64-v8a" and all(isinstance(x,str) and x in {"arm64-v8a","armeabi-v7a","armeabi"} for x in abis)
def old_catalog(obj):
 c=obj.get("androidDeviceCatalog",{});models=c.get("models",[]);versions=c.get("versions",[])
 need(isinstance(models,list) and isinstance(versions,list),"OLD_CATALOG")
 apis={v.get("id"):v.get("apiLevel") for v in versions if isinstance(v,dict) and v.get("id") in ("35","36")}
 rows=[]
 for m in models:
  if not isinstance(m,dict) or m.get("manufacturer")!="Google" or m.get("form")!="PHYSICAL":continue
  tags=m.get("tags",[]);infos=m.get("perVersionInfo",[])
  if not isinstance(tags,list) or "deprecated" in tags or not isinstance(infos,list):continue
  for v in infos:
   if not isinstance(v,dict):continue
   api=v.get("versionId")
   if api not in ("35","36") or apis.get(api)!=int(api) or api not in m.get("supportedVersionIds",[]):continue
   da=v.get("directAccessVersionInfo",{})
   if not isinstance(da,dict) or da.get("directAccessSupported") is not True:continue
   abi=[]
   for a in m.get("supportedAbis",[]):
    if not isinstance(a,str):continue
    if ":" in a:
     before,a=a.split(":",1)
     if before!=api:continue
    if a not in abi:abi.append(a)
   if not valid_abis(abi):continue
   rows.append({"id":safe(m.get("id"),r"[A-Za-z0-9_.-]+"),"codename":safe(m.get("codename"),r"[A-Za-z0-9_-]+"),"api":api,"abis":abi,
      "capacity":safe(v.get("deviceCapacity"),r"[A-Z0-9_]+"),"directAccessSupported":True})
 need(len(rows)<=100,"OLD_CATALOG_ROWS_BOUND")
 return {"legacyPhysicalStreamingCandidates":rows,"catalogIsNotAllocation":True}
def new_catalog(obj):
 models=obj.get("devices",[])
 need(isinstance(models,list),"NEW_CATALOG")
 rows=[];prefix=f"projects/{PROJECT}/locations/global/devices/"
 for m in models:
  if not isinstance(m,dict) or m.get("manufacturer")!="Google" or m.get("platform")!="ANDROID" or m.get("hardwareType")!="PHYSICAL" or m.get("osVersion") not in ("35","36"):continue
  name=m.get("name","");abi=m.get("androidDetails",{}).get("supportedAbis",[])
  if not isinstance(name,str) or not name.startswith(prefix) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,80}",name[len(prefix):]) or not valid_abis(abi):continue
  products=m.get("supportedProducts",[])
  if not isinstance(products,list) or not any(isinstance(p,dict) and isinstance(p.get("deviceStreaming"),dict) for p in products):continue
  # Explicit Google-owned lab marker (empty output name per current schema); reject partner labs.
  lab=m.get("labInfo",{});reasons=m.get("accessDeniedReasons",[])
  if not isinstance(lab,dict) or lab.get("displayName","")!="" or reasons!=[]:continue
  rows.append({"catalogId":name[len(prefix):],"modelCode":safe(m.get("modelCode"),r"[A-Za-z0-9_-]+"),"api":m["osVersion"],"abis":abi,
               "availability":safe(m.get("availability",{}).get("available"),r"[A-Z0-9_]+"),"googleLab":True})
 need(len(rows)<=100,"NEW_CATALOG_ROWS_BOUND")
 return {"newPhysicalStreamingCandidates":rows,"partial":bool(obj.get("nextPageToken")),"catalogIsNotAllocation":True}
def sessions(obj):
 rows=obj.get("deviceSessions",[])
 need(isinstance(rows,list) and all(isinstance(x,dict) for x in rows),"SESSIONS")
 counts=Counter(safe(x.get("state"),r"[A-Z_]+") for x in rows)
 return {"callerOwnedSessionStateCounts":dict(sorted(counts.items())),"partial":bool(obj.get("nextPageToken")),"notProjectQuotaEvidence":True}
class NoRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,*a,**k):raise Hold("REDIRECT")
class Client:
 def __init__(self,token):
  need(20<=len(token)<=8192 and all(32<ord(c)<127 for c in token),"TOKEN")
  self.token=token;self.opener=urllib.request.build_opener(NoRedirect())
 def get(self,label):
  # The sole POST is read-only own permission introspection, not a mutation.
  need(label in urls,"UNAPPROVED_ENDPOINT")
  data=json.dumps({"permissions":sorted(diagnose)}).encode() if label=="iam" else None
  req=urllib.request.Request(urls[label],data=data,headers={"Authorization":"Bearer "+self.token,"Accept":"application/json","Content-Type":"application/json"},method="POST" if data is not None else "GET")
  try:
   with self.opener.open(req,timeout=15) as r:
    raw=r.read(8_000_001);need(len(raw)<=8_000_000,"BODY_LIMIT")
    obj=json.loads(raw);need(isinstance(obj,dict),"BODY_TYPE")
    return 200,obj
  except urllib.error.HTTPError as e:
   try:
    raw=e.read(65_537);obj=json.loads(raw) if len(raw)<=65_536 else {}
   except (ValueError,OSError):obj={}
   return e.code,error_summary(obj,e.code)
def collect(client,report=print):
 for label,parser in [("billing",billing),("project",project),("iam",iam),("old_catalog",old_catalog),("new_catalog",new_catalog),("sessions",sessions)]:
  try:
   status,obj=client.get(label);result=parser(obj) if status==200 else obj
   report("READ_ONLY",label,json.dumps(result,sort_keys=True,separators=(",",":")))
  except (Hold,urllib.error.URLError,TimeoutError,ValueError,TypeError,KeyError,AttributeError):
   report("READ_ONLY",label,'{"status":"READ_FAILED"}')
 report("DIAGNOSTIC_ONLY_NO_SESSION_CREATED_NO_PROJECT_QUOTA_PROOF")
def main():
 scope(os.environ,json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text()))
 client=Client(os.environ.pop("FTL_SHORT_ACCESS_TOKEN",""));collect(client)
if __name__=="__main__":
 try:main()
 except (Hold,ValueError,TypeError,AttributeError,KeyError):
  print("STREAMING_DIAGNOSTIC_SCOPE_HOLD");raise SystemExit(2)
