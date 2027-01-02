#!/usr/bin/env python3
"""Read-only owner-side source-bound Android pre-sign evidence check.

No network, signer, device, APK download or policy change. Supply fresh official
GitHub readbacks and exact existing compact native receipt bytes; this is only
a fail-fast source/receipt check, not release or signing admission.
"""
import argparse,hashlib,io,json,re,zipfile
from pathlib import Path

REPO_ID=1335945585
OWNER_ID=292981763
PINS=set("head checkout tree parents main version_code source_run producer_job artifact_id artifact_sha256 artifact_bytes apk_sha256 native_run native_compact_sha256 native_compact_bytes roster_sha256 previous_release_id previous_asset_id previous_asset_sha256 previous_asset_bytes".split())
OBSERVED=set("head checkout main main_ref source_run source_job artifact latest_release".split())

def require(ok,message):
 if not ok:raise ValueError(message)
def hexn(v,n):return type(v) is str and re.fullmatch("[a-f0-9]{"+str(n)+"}",v) is not None
def positive(v,limit=10**15):return type(v) is int and 0<v<limit
def sha(b):return hashlib.sha256(b).hexdigest()
def unique(rows):
 d={}
 for k,v in rows:
  require(k not in d,"duplicate JSON field");d[k]=v
 return d
def decode(raw):return json.loads(raw,object_pairs_hook=unique)
def compact(raw):
 require(0<len(raw)<=2_000_000,"compact native ZIP byte bound")
 with zipfile.ZipFile(io.BytesIO(raw)) as z:
  rows=z.infolist();require(len(rows)==2 and {x.filename for x in rows}=={"arm-receipt.json","roster.txt"},"exact compact receipt members")
  require(sum(x.file_size for x in rows)<=2_000_000 and all(0<x.file_size<=2_000_000 for x in rows),"compact native ZIP expansion bound")
  require(z.testzip() is None,"compact native CRC")
  return decode(z.read("arm-receipt.json")),z.read("roster.txt")

def check_metadata(evidence):
 """Return independent failure codes from already-observed public metadata."""
 require(type(evidence) is dict and set(evidence)=={"schema","pin","observed"} and evidence["schema"]=="weave-android-pre-sign-source-v1","exact evidence schema")
 p=evidence["pin"];o=evidence["observed"]
 require(type(p) is dict and set(p)==PINS and type(o) is dict and set(o)==OBSERVED,"exact pin and observed fields")
 require(all(hexn(p[k],40) for k in ("head","checkout","tree","main")) and all(hexn(p[k],64) for k in ("artifact_sha256","apk_sha256","native_compact_sha256","roster_sha256","previous_asset_sha256")),"exact hash pins")
 require(type(p["parents"]) is list and len(p["parents"])==2 and all(hexn(x,40) for x in p["parents"]) and p["parents"][0]!=p["parents"][1] and p["parents"][1]==p["head"],"exact ordered merge-parent pins")
 require(206<=p["version_code"]<=999 and type(p["version_code"]) is int and all(positive(p[k]) for k in ("source_run","producer_job","artifact_id","native_run","previous_release_id","previous_asset_id")) and all(positive(p[k],100_000_001) for k in ("artifact_bytes","previous_asset_bytes")) and positive(p["native_compact_bytes"],2_000_001),"exact bounded numeric pins")
 errors=[]
 def ck(ok,code):
  if not ok:errors.append(code)
 h,c,m,ref=(o[k] for k in ("head","checkout","main","main_ref"))
 ck(h["sha"]==p["head"],"HEAD_IDENTITY")
 ck(c["sha"]==p["checkout"],"CHECKOUT_IDENTITY")
 ck(h["tree"]["sha"]==p["tree"],"HEAD_TREE_MISMATCH")
 ck(c["tree"]["sha"]==p["tree"],"CHECKOUT_TREE_MISMATCH")
 ck(h["tree"]["sha"]==c["tree"]["sha"],"HEAD_CHECKOUT_TREE_MISMATCH")
 ck([x["sha"] for x in c["parents"]]==p["parents"],"ORDERED_PARENT_MISMATCH")
 ck(ref["ref"]=="refs/heads/main" and ref["object"]["type"]=="commit" and ref["object"]["sha"]==p["main"],"MAIN_REF_MOVED")
 ck(m["sha"]==ref["object"]["sha"] and m["tree"]["sha"]==p["tree"],"CURRENT_MAIN_TREE_MISMATCH")
 r,j,a=(o[k] for k in ("source_run","source_job","artifact"))
 ck(r["id"]==p["source_run"] and r["head_sha"]==p["head"] and r["run_attempt"]==1 and r["event"]=="pull_request" and r["path"].split("@")[0]==".github/workflows/android.yml" and r["repository"]["id"]==REPO_ID and r["head_repository"]["id"]==REPO_ID and r["repository"]["owner"]["id"]==OWNER_ID and r["status"]=="completed" and r["conclusion"]=="success","OFFICIAL_SOURCE_RUN_MISMATCH")
 ck(j["id"]==p["producer_job"] and j["run_id"]==p["source_run"] and j["head_sha"]==p["head"] and j["name"]=="linux-build" and j["status"]=="completed" and j["conclusion"]=="success","PRODUCER_JOB_MISMATCH")
 ck(type(a) is dict and a.get("id")==p["artifact_id"] and a.get("name")=="Weave-Android-ARM64-signing-intake" and a.get("expired") is False and a.get("digest")=="sha256:"+p["artifact_sha256"] and a.get("size_in_bytes")==p["artifact_bytes"] and a.get("workflow_run",{}).get("id")==p["source_run"] and a.get("workflow_run",{}).get("repository_id")==REPO_ID and a.get("workflow_run",{}).get("head_sha")==p["head"],"SOURCE_ARTIFACT_MISSING_OR_MISMATCH")
 rel=o["latest_release"];version="0.8."+str(p["version_code"]-169)
 ck(rel["id"]==p["previous_release_id"] and rel["tag_name"]=="weave-next-v"+version and rel["draft"] is False and rel["prerelease"] is False and bool(rel["published_at"]),"LATEST_RELEASE_NOT_ADJACENT")
 asset_name=f"Weave-Next-{version}-build{p['version_code']-1}-arm64-v8a.apk"
 matches=[x for x in rel["assets"] if x["name"]==asset_name]
 ck(len(matches)==1 and matches[0]["id"]==p["previous_asset_id"] and matches[0]["digest"]=="sha256:"+p["previous_asset_sha256"] and matches[0]["size"]==p["previous_asset_bytes"] and matches[0]["state"]=="uploaded","PREVIOUS_PUBLIC_ASSET_MISMATCH")
 return errors

def check_native(p,raw):
 errors=[]
 if len(raw)!=p["native_compact_bytes"] or sha(raw)!=p["native_compact_sha256"]:
  return ["NATIVE_COMPACT_BYTES_MISMATCH"]
 a,roster=compact(raw)
 require(type(a) is dict,"exact native receipt object")
 if not(type(a) is dict and a.get("schema")=="weave-arm-full-receipt-v4" and a.get("source_head")==p["head"] and a.get("source_tree")==p["tree"] and a.get("source_run")==p["source_run"] and a.get("build_artifact")==p["artifact_id"] and a.get("native_run")==p["native_run"] and a.get("apk_sha256")==p["apk_sha256"] and a.get("version_code")==p["version_code"] and a.get("version_name")=="0.8."+str(p["version_code"]-168) and a.get("abi")=="arm64-v8a"):
  errors.append("NATIVE_RECEIPT_SOURCE_MISMATCH")
 if not(type(a.get("cases")) is int and a["cases"]>0 and type(a.get("ordinary_cases")) is int and type(a.get("picker_cases")) is int and a["ordinary_cases"]+a["picker_cases"]==a["cases"] and all(type(a.get(k)) is int and a[k]==0 for k in ("failures","errors","skips"))):
  errors.append("NATIVE_RECEIPT_NOT_GREEN")
 if not(a.get("roster_sha256")==p["roster_sha256"] and sha(roster)==p["roster_sha256"] and len(roster.splitlines())==a.get("cases")):
  errors.append("NATIVE_ROSTER_MISMATCH")
 return errors

def read_bound(path,limit):
 require(path.is_file() and not path.is_symlink(),"expected explicit regular input")
 with path.open("rb") as f:raw=f.read(limit+1)
 require(len(raw)<=limit,"bounded input")
 return raw
def main():
 ap=argparse.ArgumentParser(description=__doc__)
 ap.add_argument("--evidence",type=Path,required=True);ap.add_argument("--native-compact",type=Path,required=True)
 a=ap.parse_args()
 try:
  ev=decode(read_bound(a.evidence,4_000_000));errors=check_metadata(ev)
  errors+=check_native(ev["pin"],read_bound(a.native_compact,2_000_000))
 except (ValueError,KeyError,TypeError,OSError,RuntimeError,NotImplementedError,AttributeError,OverflowError,zipfile.BadZipFile):
  print("PRE_SIGN_SOURCE_HOLD MALFORMED_OR_UNREADABLE_EVIDENCE");return 1
 if errors:
  print("PRE_SIGN_SOURCE_HOLD "+",".join(errors));return 1
 print("PRE_SIGN_SOURCE_MATCH read-only metadata and compact receipt only; independent signer and release gates still required");return 0
if __name__=="__main__":raise SystemExit(main())
