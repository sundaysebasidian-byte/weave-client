#!/usr/bin/env python3
"""Offline exact Git-object and source-bound metadata preflight regression."""
import copy,hashlib,importlib.util,io,json,os,subprocess,tempfile,unittest,zipfile
from pathlib import Path
from unittest.mock import patch

def load_at(name,path):
 spec=importlib.util.spec_from_file_location(name,path)
 module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module);return module
P=load_at("checkout_provenance",Path(__file__).resolve().parent/"arm-managed-controller"/"checkout-provenance.py")
C=load_at("pre_sign",Path(__file__).resolve().parent/"check-android-pre-sign-source.py")

TREE="1"*40
BASE="2"*40

def object_bytes(tree,parents=(),message="synthetic commit"):
 raw=("tree "+tree+"\n"+"".join("parent "+p+"\n" for p in parents)+"author Test <test@example.invalid> 0 +0000\ncommitter Test <test@example.invalid> 0 +0000\n\n"+message+"\n").encode()
 return hashlib.sha1(b"commit "+str(len(raw)).encode()+b"\0"+raw).hexdigest(),raw

class ReleaseTrees(unittest.TestCase):
 def test_raw_head_exact_same_tree_distinct_commit(self):
  head,hraw=object_bytes(TREE,(BASE,))
  check,craw=object_bytes(TREE,(BASE,head))
  with patch.object(P,"read_git",side_effect=lambda source,*args:{head:hraw,check:craw}[args[-1]]):
   self.assertEqual(P.raw_commit(".",check),(TREE,[BASE,head]))
   with patch.object(P,"verify_checkout",return_value=(check,TREE,[BASE,head])) as old:
    self.assertEqual(P.verify_release_checkout(".",head,{}),(check,TREE,[BASE,head]))
    old.assert_called_once_with(".",head,{})
 def test_integrated_tree_diff_rejects_even_exact_ordered_parents(self):
  head,hraw=object_bytes("3"*40,(BASE,))
  check,craw=object_bytes(TREE,(BASE,head))
  with patch.object(P,"read_git",side_effect=lambda source,*args:{head:hraw,check:craw}[args[-1]]):
   self.assertEqual(P.raw_commit(".",check),(TREE,[BASE,head]))
   with patch.object(P,"verify_checkout",return_value=(check,TREE,[BASE,head])):
    with self.assertRaisesRegex(ValueError,"head tree differs"):P.verify_release_checkout(".",head,{})
 def test_missing_or_wrong_raw_head_cannot_pass(self):
  head,hraw=object_bytes(TREE,(BASE,))
  check,_=object_bytes(TREE,(BASE,head))
  with patch.object(P,"verify_checkout",return_value=(check,TREE,[BASE,head])):
   with patch.object(P,"read_git",return_value=hraw+b"changed"):
    with self.assertRaisesRegex(ValueError,"hash mismatch"):P.verify_release_checkout(".",head,{})
   with patch.object(P,"read_git",side_effect=OSError("missing")):
    with self.assertRaises(OSError):P.verify_release_checkout(".",head,{})
 def test_duplicate_tree_rejected_with_matching_object_hash(self):
  raw=(f"tree {TREE}\ntree {TREE}\n\nmessage\n").encode()
  commit=hashlib.sha1(b"commit "+str(len(raw)).encode()+b"\0"+raw).hexdigest()
  with patch.object(P,"read_git",return_value=raw):
   with self.assertRaisesRegex(ValueError,"raw commit tree"):P.raw_header(".",commit)
 def test_only_full_exact_tree_equality(self):
  self.assertEqual(P.require_release_tree(TREE,TREE),TREE)
  for a,b in [(TREE,"9"*40),(TREE,TREE.upper()[:-1]),(None,TREE)]:
   with self.assertRaises(ValueError):P.require_release_tree(a,b)

def zip_receipt(receipt,roster):
 out=io.BytesIO()
 with zipfile.ZipFile(out,"w",compression=zipfile.ZIP_DEFLATED) as z:
  z.writestr("arm-receipt.json",json.dumps(receipt,sort_keys=True));z.writestr("roster.txt",roster)
 return out.getvalue()
def evidence():
 head,checkout,main="3"*40,"4"*40,"5"*40
 roster=b"one\ntwo\nthree\n"
 pin={"head":head,"checkout":checkout,"tree":TREE,"parents":[BASE,head],"main":main,"version_code":250,
      "source_run":100,"producer_job":101,"artifact_id":102,"artifact_sha256":"6"*64,"artifact_bytes":1000,
      "apk_sha256":"7"*64,"native_run":103,"native_compact_sha256":"0"*64,"native_compact_bytes":1,
      "roster_sha256":hashlib.sha256(roster).hexdigest(),"previous_release_id":104,"previous_asset_id":105,
      "previous_asset_sha256":"8"*64,"previous_asset_bytes":1001}
 receipt={"schema":"weave-arm-full-receipt-v4","source_head":head,"source_tree":TREE,"source_run":100,"build_artifact":102,
          "native_run":103,"apk_sha256":pin["apk_sha256"],"version_code":250,"version_name":"0.8.82","abi":"arm64-v8a",
          "cases":3,"ordinary_cases":2,"picker_cases":1,"failures":0,"errors":0,"skips":0,"roster_sha256":pin["roster_sha256"]}
 raw=zip_receipt(receipt,roster);pin["native_compact_sha256"]=hashlib.sha256(raw).hexdigest();pin["native_compact_bytes"]=len(raw)
 repo={"id":C.REPO_ID,"owner":{"id":C.OWNER_ID}}
 commit=lambda sha:{"sha":sha,"tree":{"sha":TREE},"parents":[{"sha":BASE},{"sha":head}]}
 observed={"head":commit(head),"checkout":commit(checkout),"main":commit(main),
           "main_ref":{"ref":"refs/heads/main","object":{"type":"commit","sha":main}},
           "source_run":{"id":100,"head_sha":head,"run_attempt":1,"event":"pull_request","path":".github/workflows/android.yml",
                         "repository":repo,"head_repository":repo,"status":"completed","conclusion":"success"},
           "source_job":{"id":101,"run_id":100,"head_sha":head,"name":"linux-build","status":"completed","conclusion":"success"},
           "artifact":{"id":102,"name":"Weave-Android-ARM64-signing-intake","expired":False,
                       "digest":"sha256:"+pin["artifact_sha256"],"size_in_bytes":1000,
                       "workflow_run":{"id":100,"repository_id":C.REPO_ID,"head_sha":head}},
           "latest_release":{"id":104,"tag_name":"weave-next-v0.8.81","draft":False,"prerelease":False,"published_at":"synthetic",
                            "assets":[{"id":105,"name":"Weave-Next-0.8.81-build249-arm64-v8a.apk","digest":"sha256:"+pin["previous_asset_sha256"],"size":1001,"state":"uploaded"}]}}
 return {"schema":"weave-android-pre-sign-source-v1","pin":pin,"observed":observed},raw,receipt,roster

class EvidenceTests(unittest.TestCase):
 def test_exact_all(self):
  e,raw,_,_=evidence()
  self.assertEqual(C.check_metadata(e),[])
  self.assertEqual(C.check_native(e["pin"],raw),[])
 def test_independent_head_tree_and_main_drift(self):
  e,raw,_,_=evidence();e["observed"]["head"]["tree"]["sha"]="9"*40
  self.assertEqual(C.check_metadata(e),["HEAD_TREE_MISMATCH","HEAD_CHECKOUT_TREE_MISMATCH"])
  e["observed"]["main_ref"]["object"]["sha"]="a"*40;e["observed"]["main"]["sha"]="a"*40
  self.assertIn("MAIN_REF_MOVED",C.check_metadata(e))
  self.assertEqual(C.check_native(e["pin"],raw),[])
 def test_producer_archive_expired_or_misbound(self):
  for key,value in [("expired",True),("digest","sha256:"+"9"*64),("size_in_bytes",998)]:
   e,_,_,_=evidence();e["observed"]["artifact"][key]=value
   self.assertIn("SOURCE_ARTIFACT_MISSING_OR_MISMATCH",C.check_metadata(e))
  e,_,_,_=evidence();e["observed"]["artifact"]=None
  self.assertIn("SOURCE_ARTIFACT_MISSING_OR_MISMATCH",C.check_metadata(e))
 def test_parent_order_and_adjacent_release(self):
  e,_,_,_=evidence();e["observed"]["checkout"]["parents"].reverse()
  self.assertIn("ORDERED_PARENT_MISMATCH",C.check_metadata(e))
  e["pin"]["version_code"]=251
  self.assertIn("LATEST_RELEASE_NOT_ADJACENT",C.check_metadata(e))
 def test_native_bytes_and_binding_are_separate(self):
  e,raw,receipt,roster=evidence()
  self.assertEqual(C.check_native(e["pin"],raw+b"x"),["NATIVE_COMPACT_BYTES_MISMATCH"])
  receipt["source_tree"]="9"*40;changed=zip_receipt(receipt,roster)
  e["pin"]["native_compact_sha256"]=hashlib.sha256(changed).hexdigest();e["pin"]["native_compact_bytes"]=len(changed)
  self.assertIn("NATIVE_RECEIPT_SOURCE_MISMATCH",C.check_native(e["pin"],changed))
 def test_roster_and_red_receipt(self):
  e,_,receipt,roster=evidence();receipt["failures"]=1
  changed=zip_receipt(receipt,b"one\ntwo\nwrong\n")
  e["pin"]["native_compact_sha256"]=hashlib.sha256(changed).hexdigest();e["pin"]["native_compact_bytes"]=len(changed)
  self.assertEqual(C.check_native(e["pin"],changed),["NATIVE_RECEIPT_NOT_GREEN","NATIVE_ROSTER_MISMATCH"])

class RealGitReleaseCheckout(unittest.TestCase):
 def test_actual_local_merge_checkout_rejects_unintegrated_head_and_accepts_integrated_head(self):
  # Entirely synthetic private temp Git repo, no remote or signing.
  with tempfile.TemporaryDirectory(prefix="weave-source-preflight-") as directory:
   root=Path(directory)
   env=os.environ|{"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":"/dev/null","GIT_CONFIG_COUNT":"0",
       "GIT_AUTHOR_NAME":"Synthetic","GIT_AUTHOR_EMAIL":"synthetic@example.invalid",
       "GIT_COMMITTER_NAME":"Synthetic","GIT_COMMITTER_EMAIL":"synthetic@example.invalid"}
   def git(*args):
    return subprocess.check_output(["git","-c","core.hooksPath=/dev/null","-c","commit.gpgsign=false",*args],cwd=root,env=env,stderr=subprocess.STDOUT,timeout=20).decode().strip()
   git("init","--initial-branch=main")
   (root/"app").mkdir()
   gradle=root/"app/build.gradle.kts"
   base_gradle='versionCode = 250\nversionName = "0.8.82"\n'
   gradle.write_text(base_gradle);git("add",".");git("commit","-m","base")
   git("checkout","-b","candidate")
   gradle.write_text(base_gradle+"// candidate change\n");git("add",".");git("commit","-m","candidate")
   head=git("rev-parse","HEAD")
   git("checkout","main");(root/"unrelated-platform.txt").write_text("approved newer base\n")
   git("add",".");git("commit","-m","base platform update");base=git("rev-parse","HEAD")
   git("merge","--no-ff","candidate","-m","synthetic tested PR merge")
   checkout=git("rev-parse","HEAD")
   event_path=root/"event.json"
   def official(h,c):
    event={"number":1,"repository":{"id":C.REPO_ID,"owner":{"id":C.OWNER_ID}},
       "pull_request":{"number":1,"head":{"ref":"ux/android-daily-0.8.82-b250-0102","sha":h,"repo":{"id":C.REPO_ID}},
       "base":{"ref":"main","sha":base,"repo":{"id":C.REPO_ID}}}}
    event_path.write_text(json.dumps(event))
    return {"GITHUB_ACTIONS":"true","GITHUB_RUN_ATTEMPT":"1","GITHUB_EVENT_NAME":"pull_request","GITHUB_RUN_ID":"123456789",
            "GITHUB_SHA":c,"GITHUB_EVENT_PATH":str(event_path),"GITHUB_REF":"refs/pull/1/merge"}
   off=official(head,checkout)
   valid=P.verify_checkout(root,head,off)
   self.assertEqual(valid[2],[base,head])
   with self.assertRaisesRegex(ValueError,"head tree differs"):P.verify_release_checkout(root,head,off)
   # Candidate now includes the whole approved base. Its head and tested
   # no-ff integration commit are different IDs with the same exact tree.
   git("checkout","--detach",base);git("checkout","-b","integrated")
   gradle.write_text(base_gradle+"// candidate change\n");git("add",str(gradle.relative_to(root)));git("commit","-m","integrated candidate")
   head=git("rev-parse","HEAD")
   git("checkout","--detach",base);git("merge","--no-ff",head,"-m","synthetic exact integration")
   checkout=git("rev-parse","HEAD")
   self.assertNotEqual(head,checkout)
   # The event fixture lives in the temp worktree but is never staged.
   actual=P.verify_release_checkout(root,head,official(head,checkout))
   self.assertEqual(actual,(checkout,git("rev-parse",head+"^{tree}"),[base,head]))

if __name__=="__main__":unittest.main()

