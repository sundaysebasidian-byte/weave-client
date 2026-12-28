#!/usr/bin/env python3
"""Fail before Gradle if any required qualification XML's actual source is absent or drifted."""
import argparse, hashlib, pathlib, re, subprocess
import read_profiles as R
def need(ok,reason):
    if not ok:raise ValueError(reason)
def git(root,*args):
    return subprocess.check_output(["git","-C",str(root),*args],text=True).strip()
def blob(data):
    return hashlib.sha1(b"blob "+str(len(data)).encode()+b"\0"+data).hexdigest()
def verify_file(root,path,expected):
    p=root/path
    need(path.startswith("app/src/test/java/") and not p.is_symlink() and p.is_file(),"SOURCE_MISSING "+path)
    need(p.resolve().is_relative_to(root.resolve()),"SOURCE_ESCAPE "+path)
    need(git(root,"ls-files","--",path)==path,"SOURCE_NOT_TRACKED "+path)
    content=p.read_bytes();actual=blob(content)
    need(actual==expected and git(root,"rev-parse","HEAD:"+path)==expected,"SOURCE_BLOB_DRIFT "+path)
    return content.decode("utf-8","strict")
def method_present(text,name):
    return bool(re.search(r"\b(?:fun|void)\s+(?:"+re.escape(name)+"|`"+re.escape(name)+r"`)\s*\(",text))
def verify(root,m):
    p=m["qualificationWrapperPath"];w=verify_file(root,p,m["profileSourceGit"])
    classes=re.findall(r"(?m)^class (B198Q\d{3})\s*\{",w)
    need(len(classes)==87 and len(set(classes))==87 and set(classes)=={x["class"].split(".")[-1] for x in m["profiles"]},"WRAPPER_SOURCE_ROSTER")
    need(len(re.findall(r"@Test\s+fun runExactProfile\(",w))==87,"WRAPPER_METHOD_ROSTER")
    entries=m["parityClasses"]+m["delegateClasses"]
    need(len(m["parityClasses"])==17 and sum(len(x["methods"]) for x in m["parityClasses"])==75 and len(m["delegateClasses"])==8 and sum(len(x["methods"]) for x in m["delegateClasses"])==9,"EXPECTED_SOURCE_ROSTER")
    need({x["delegate"] for x in m["profiles"]}=={x["class"]+"#"+method for x in m["delegateClasses"] for method in x["methods"]},"DELEGATE_SOURCE_ROSTER")
    for e in entries:
        t=verify_file(root,e["path"],e["git"]);name=e["class"].split(".")[-1]
        need(re.search(r"\bclass\s+"+re.escape(name)+r"\b",t),"CLASS_SOURCE "+name)
        for method in e["methods"]:
            need(method_present(t,method),"METHOD_SOURCE "+name+"#"+method)
    return {"wrappers":87,"parityClasses":17,"parityMethods":75,"delegateClasses":8,"delegateMethods":9}
if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("root",type=pathlib.Path);p.add_argument("manifest",type=pathlib.Path);a=p.parse_args()
    print("B198_EXPECTED_SOURCE_ROSTER",verify(a.root,R.load(a.manifest)))
