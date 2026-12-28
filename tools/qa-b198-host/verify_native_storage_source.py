#!/usr/bin/env python3
"""B198 native roster preflight only. Does not execute Android tests."""
import argparse, collections, hashlib, json, pathlib, re, subprocess
def need(ok,code):
    if not ok:raise ValueError(code)
def git(root,*args):return subprocess.check_output(["git","-C",str(root),*args],text=True).strip()
def verify(root,manifest):
    doc=manifest.read_bytes()
    need(hashlib.sha256(doc).hexdigest()==MANIFEST_SHA,"NATIVE_STORAGE_MANIFEST_PIN")
    rows=[json.loads(x) for x in doc.decode().splitlines()]
    names=[]
    for e in rows:
        p=root/e["path"];need(p.is_file() and not p.is_symlink() and p.resolve().is_relative_to(root.resolve()),"NATIVE_STORAGE_SOURCE_MISSING "+e["path"])
        b=p.read_bytes();h=hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest()
        need(h==e["git"] and git(root,"rev-parse","HEAD:"+e["path"])==h,"NATIVE_STORAGE_SOURCE_PIN "+e["path"])
        actual=re.findall(r"@Test(?:\([^)]*\))?\s*(?:public\s+)?(?:fun|void)\s+(\w+)\s*\(",b.decode())
        need(collections.Counter(actual)==collections.Counter(e["methods"]),"NATIVE_STORAGE_SOURCE_METHODS "+e["class"])
        names.extend(e["class"]+"#"+x for x in actual)
    need(len(rows)==10 and len(names)==len(set(names))==172,"NATIVE_STORAGE_172_SOURCE_ROSTER")
    roster=(root/"tools/android-storage-test-roster.txt").read_text().splitlines()
    need(len(roster)==172 and set(roster)==set(names),"NATIVE_STORAGE_ROSTER_PIN")
    added="io.weave.client.subscription.SubscriptionStoreIntegrationTest#incompleteCounterReceiptKeepsQuotaAlertWhileExpiryAdvances"
    need(roster.count(added)==1,"NATIVE_STORAGE_ADDED_IDENTITY")
    verifier=(root/"tools/verify-android-storage-roster.py").read_text()
    workflow=(root/".github/workflows/android.yml").read_text()
    need(len(re.findall(r"(?m)^EXPECTED_COUNT = 172$",verifier))==1 and workflow.count("expected_storage_tests=172")==1 and "expected_storage_tests=171" not in workflow,"NATIVE_STORAGE_GATE_COUNT")
    runner=(root/"tools/test-android-storage.sh").read_text()
    m=re.search(r"quality_cases=\(\n(.*?)\n\)",runner,re.S);need(m,"NATIVE_QUALITY_CASES")
    quality=[x.strip() for x in m[1].splitlines() if x.strip() and not x.lstrip().startswith("#")]
    need(len(quality)==len(set(quality))==262 and quality.count("io.weave.client.ui.LibraryToolsUiTest#pendingCatalogRetainsComparisonIntentWithoutResurrectingCancelledSelection")==1,"NATIVE_QUALITY_262_ROSTER")
    return {"storageClasses":10,"storageExactMethods":172,"qualitySelectorCount":262,"actualNative":False}
MANIFEST_SHA="9e2d8c19c669af1f50ad0980a554a13900ca5548d88e25f3f4419c6c6579fe43"
if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("root",type=pathlib.Path);p.add_argument("manifest",type=pathlib.Path);a=p.parse_args()
    print("B198_NATIVE_SOURCE_ROSTER",verify(a.root,a.manifest))
