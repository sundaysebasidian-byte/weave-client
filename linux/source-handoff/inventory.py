"""Private source handoff inventory, not a legal-compliance determination.
Only official locked Cargo vendored packages and project source are admitted.
"""
import hashlib
import json
from pathlib import Path
import sys

def require(ok,detail):
    if not ok:
        raise RuntimeError(detail)

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def relative_file(path,root):
    resolved=path.resolve()
    require(path.is_file() and not path.is_symlink(),"inventory file type not admitted")
    require(resolved.is_relative_to(root),"inventory file outside admitted package")
    return resolved

def evidence(path,root):
    path=relative_file(path,root)
    return {"path":path.relative_to(root).as_posix(),"bytes":path.stat().st_size,"sha256":sha(path)}

def run(stage,all_metadata,default_metadata,source_sha,target,toolchain,output):
    stage=stage.resolve()
    vendor=stage/"vendor"
    all_meta=json.loads(all_metadata.read_text())
    default_meta=json.loads(default_metadata.read_text())
    active={node["id"] for node in default_meta["resolve"]["nodes"]}
    require(active and not any("weave-linux-core-runtime-check" in p["name"] and p["id"] in active for p in all_meta["packages"]),"default graph contains isolated runtime")
    known=set()
    vendored=set()
    items=[]
    missing_text=0
    for p in all_meta["packages"]:
        manifest=Path(p["manifest_path"])
        require(manifest.is_file() and not manifest.is_symlink(),"missing manifest")
        manifest=manifest.resolve()
        base=manifest.parent
        source=p.get("source")
        ident=(p["name"],p["version"],source)
        require(ident not in known,"duplicate package identity")
        known.add(ident)
        if source is None:
            require(base.is_relative_to(stage/"linux"),"unexpected local package path")
            kind="project"
        else:
            require(source=="registry+https://github.com/rust-lang/crates.io-index","unexpected non-crates.io source")
            require(base.parent==vendor,"registry package is not in portable vendor directory")
            require(base.name==f'{p["name"]}-{p["version"]}',"non-versioned vendor directory")
            vendored.add(base.name)
            kind="vendored"
        declared=p.get("license")
        declared_file=p.get("license_file")
        require(bool(declared) or bool(declared_file),"package license metadata absent: "+p["name"])
        files=set()
        for item in base.iterdir():
            upper=item.name.upper()
            if upper.startswith(("LICENSE","LICENCE","COPYING","NOTICE","COPYRIGHT")):
                if item.is_file(): files.add(relative_file(item,base))
                elif item.is_dir() and not item.is_symlink():
                    for child in item.rglob("*"):
                        if child.is_file(): files.add(relative_file(child,base))
        explicit=None
        if declared_file:
            explicit=Path(declared_file)
            if not explicit.is_absolute(): explicit=base/explicit
            explicit=relative_file(explicit,base)
            files.add(explicit)
        if kind=="project":
            texts=[evidence(stage/"LICENSE",stage)]+[evidence(f,stage) for f in sorted(files)]
        else:
            texts=[evidence(f,stage) for f in sorted(files)]
        if not texts:
            missing_text+=1
        row={"name":p["name"],"version":p["version"],"kind":kind,
            "default_native_graph":p["id"] in active,"source":source,
            "manifest":evidence(manifest,stage),"license_expression":declared,
            "declared_license_file":explicit.relative_to(stage).as_posix() if explicit else None,
            "license_text_evidence":texts}
        if kind=="vendored":
            row["vendor_checksum_manifest"]=evidence(base/".cargo-checksum.json",stage)
        items.append(row)
    actual={item.name for item in vendor.iterdir() if item.is_dir() and not item.is_symlink()}
    require(actual==vendored,"vendored lock package roster not fully inventoried")
    require(all(item.is_dir() and not item.is_symlink() for item in vendor.iterdir()),"unexpected vendor top-level file")
    require(active<=set(p["id"] for p in all_meta["packages"]),"default graph inventory missing")
    require(len(vendored)>0,"empty vendor closure")
    inventory={"format":"weave-private-source-inventory-v1","source":source_sha,
        "target":target,"toolchain":toolchain.read_text().strip(),
        "ui_lock":evidence(stage/"linux/ui/Cargo.lock",stage),
        "vendored_packages":len(vendored),"default_native_packages":len(active),
        "declared_without_local_license_text":missing_text,
        "packages":sorted(items,key=lambda p:(p["name"],p["version"],p["kind"]))}
    output.write_text(json.dumps(inventory,sort_keys=True,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
    print(f"WEAVE_SOURCE_INVENTORY_OK vendored={len(vendored)} default_native={len(active)} inventory_packages={len(items)} declared_without_local_text={missing_text} sha256={sha(output)}",flush=True)

if __name__=="__main__":
    require(len(sys.argv)==8,"expected fixed source inventory arguments")
    stage,all_meta,active_meta,source,target,toolchain,output=sys.argv[1:]
    run(Path(stage),Path(all_meta),Path(active_meta),source,target,Path(toolchain),Path(output))
