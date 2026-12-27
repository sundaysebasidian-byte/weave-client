#!/usr/bin/env python3
"""Read-only diagnostic of a single exact approved project; never submits a test matrix."""
import json, os, re, urllib.error, urllib.request
from pathlib import Path

PROJECT="weave-arm-qa"
REPO="sundaysebasidian-byte/weave-client"
REF="refs/heads/weave-ftl-arm-qa"
WORKFLOW=REPO+"/.github/workflows/ftl-native-arm-qa.yml@"+REF
URLS={
 "catalog":"https://testing.googleapis.com/v1/testEnvironmentCatalog/ANDROID?projectId="+PROJECT,
 "billing":"https://cloudbilling.googleapis.com/v1/projects/"+PROJECT+"/billingInfo",
 "settings":"https://toolresults.googleapis.com/toolresults/v1beta3/projects/"+PROJECT+"/settings",
}
class Hold(Exception):pass
def exact_scope(env,event):
 expected={"GITHUB_ACTIONS":"true","GITHUB_REPOSITORY":REPO,"GITHUB_REPOSITORY_ID":"1335945585","GITHUB_REPOSITORY_OWNER_ID":"292981763","GITHUB_REF":REF,"GITHUB_WORKFLOW_REF":WORKFLOW,"GITHUB_EVENT_NAME":"push","GITHUB_RUN_ATTEMPT":"1"}
 if any(env.get(k)!=v for k,v in expected.items()):raise Hold("DIAG_SCOPE")
 sha=env.get("GITHUB_SHA","")
 if not re.fullmatch("[a-f0-9]{40}",sha) or env.get("GITHUB_WORKFLOW_SHA")!=sha:raise Hold("DIAG_SHA")
 if event.get("ref")!=REF or event.get("after")!=sha or event.get("created") is not False or event.get("deleted") is not False or event.get("forced") is not False:raise Hold("DIAG_PUSH_EVENT")
 repo=event.get("repository",{})
 if repo.get("id")!=1335945585 or repo.get("owner",{}).get("id")!=292981763:raise Hold("DIAG_REPO")
def safe(value,pattern,maxlen):
 if isinstance(value,str) and len(value)<=maxlen and re.fullmatch(pattern,value):return value
 return "UNKNOWN"
def parse_error(body,code):
 error=body.get("error",{}) if isinstance(body,dict) else {}
 if not isinstance(error,dict):error={}
 records=[]
 for item in error.get("details",[]) if isinstance(error.get("details"),list) else []:
  if not isinstance(item,dict) or item.get("@type")!="type.googleapis.com/google.rpc.ErrorInfo":continue
  meta=item.get("metadata",{})
  records.append({"reason":safe(item.get("reason"),"[A-Z0-9_]+",80),"service":safe(meta.get("service") if isinstance(meta,dict) else None,"[a-z0-9.-]+\\.googleapis\\.com",100)})
  if len(records)==8:break
 return {"http":code,"status":safe(error.get("status"),"[A-Z0-9_]+",40),"errorInfo":records}
def medium_models(obj):
 cat=obj.get("androidDeviceCatalog",{}) if isinstance(obj,dict) else {}
 models=cat.get("models",[]) if isinstance(cat,dict) else []
 versions=cat.get("versions",[]) if isinstance(cat,dict) else []
 if not isinstance(models,list) or not isinstance(versions,list):raise Hold("CATALOG_SHAPE")
 rows=[]
 for m in models:
  if not isinstance(m,dict):continue
  name=m.get("name");model=m.get("id")
  if not any(isinstance(x,str) and re.search(r"medium[ _-]*phone",x,re.I) for x in (name,model)):continue
  def getlist(field,pat):
   x=m.get(field)
   if not isinstance(x,list) or len(x)>200:return ["UNKNOWN"]
   return [safe(y,pat,60) for y in x]
  rows.append({"name":safe(name,r"[A-Za-z0-9 ()_.-]+",80),"id":safe(model,r"[A-Za-z0-9_.-]+",80),
               "form":safe(m.get("form"),r"[A-Z_]+",30),
               "supportedVersionIds":getlist("supportedVersionIds",r"[0-9]+"),
               "supportedAbis":getlist("supportedAbis",r"[A-Za-z0-9_:.+-]+"),
               "tags":getlist("tags",r"[A-Za-z0-9_.-]+")})
 if len(rows)>30:raise Hold("CATALOG_ROWS_BOUND")
 api=[{"id":safe(v.get("id"),r"[0-9]+",10),"apiLevel":v.get("apiLevel") if isinstance(v.get("apiLevel"),int) else None} for v in versions if isinstance(v,dict) and str(v.get("id"))=="36"]
 return {"mediumModels":rows,"api36":api,"modelCount":len(models)}
class NoRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,*args,**kwargs):raise Hold("DIAG_REDIRECT")
def get(opener,url,token):
 req=urllib.request.Request(url,headers={"Authorization":"Bearer "+token,"Accept":"application/json"},method="GET")
 try:
  with opener.open(req,timeout=15) as response:
   raw=response.read(8_000_001)
   if len(raw)>8_000_000:raise Hold("DIAG_BODY_LIMIT")
   return 200,json.loads(raw)
 except urllib.error.HTTPError as e:
  try:
   raw=e.read(65537)
   obj=json.loads(raw) if len(raw)<=65536 else {}
  except (ValueError,OSError):obj={}
  return e.code,parse_error(obj,e.code)
def run():
 exact_scope(os.environ,json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text()))
 token=os.environ.pop("FTL_SHORT_ACCESS_TOKEN","")
 if not (20<=len(token)<=8192 and all(32<ord(c)<127 for c in token)):raise Hold("DIAG_TOKEN")
 opener=urllib.request.build_opener(NoRedirect())
 for label,url in URLS.items():
  try:
   status,data=get(opener,url,token)
   if status!=200:result=data
   elif label=="catalog":result=medium_models(data)
   elif label=="billing":result={"http":200,"billingEnabled":data.get("billingEnabled") is True,"linkedAccountPresent":bool(data.get("billingAccountName"))}
   else:result={"http":200,"defaultBucketPresent":bool(data.get("defaultBucket"))}
   print("READ_ONLY_DIAG",label,json.dumps(result,sort_keys=True,separators=(",",":")))
  except (Hold,urllib.error.URLError,TimeoutError,ValueError,TypeError,AttributeError):
   print("READ_ONLY_DIAG",label,'{"status":"READ_FAILED"}')
 print("READ_ONLY_DIAG_COMPLETE_NO_MATRIX")
if __name__=="__main__":
 try:run()
 except (Hold,ValueError,TypeError,AttributeError,KeyError):
  print("READ_ONLY_DIAG_SCOPE_HOLD")
  raise SystemExit(2)
