#!/usr/bin/env python3
"""Same-run x86_64 artifact custody. No build, signing, install or network calls."""
import argparse
import base64
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

ABI = "x86_64"
REPO = "sundaysebasidian-byte/weave-client"
APP = "app-x86_64-debug.apk"
TEST = "app-debug-androidTest.apk"
UNSIGNED = "app-x86_64-release-unsigned.apk"
ROOT = Path(__file__).resolve().parents[1]
INPUTS = {
    "ordinary": {APP: "app/build/outputs/apk/debug/" + APP,
                 TEST: "app/build/outputs/apk/androidTest/debug/" + TEST},
    "picker": {APP: "app/build/outputs/apk/debug/" + APP,
               TEST: "app/build/outputs/apk/androidTest/debug/" + TEST},
    "release": {APP: "app/build/outputs/apk/debug/" + APP,
                TEST: "app/build/outputs/apk/androidTest/debug/" + TEST,
                UNSIGNED: "app/build/outputs/apk/release/" + UNSIGNED,
                "mapping.txt": "app/build/outputs/mapping/release/mapping.txt",
                "LICENSE": "LICENSE", "NOTICE": "NOTICE", "core-lock.properties": "core-lock.properties"},
}
MANIFEST = "weave-x86-custody.json"
# Actual official B205 ARM64 debug app is 114,444,208 bytes, and x86_64's raw
# locked core is 4,433,312 bytes larger. The old 96 MiB generic bound was too
# small for the debug application. Only this debug app role has a 128 MiB bound.
APK_LIMIT = 96 * 1024**2
DEBUG_APP_LIMIT = 128 * 1024**2
AGP_METADATA_LIMIT = 16 * 1024
ABI_FILTERS = {"arm64-v8a","armeabi-v7a","x86","x86_64"}
APK_BASENAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]*\.apk")
SHA = re.compile(r"[0-9a-f]{64}")
GIT = re.compile(r"[0-9a-f]{40}")
spec = importlib.util.spec_from_file_location("release_audit", ROOT / "tools/verify-android-artifact.py")
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def strict_object(pairs):
    result = {}
    for k, v in pairs:
        require(k not in result, "duplicate JSON key")
        result[k] = v
    return result


def read_json(path, max_bytes=131072):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= max_bytes,
            "invalid JSON input: " + str(path))
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=strict_object)


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True, timeout=20).strip()


def context_identity(root, env):
    """Exact owner daily PR merge checkout, not a branch-name-only admission."""
    require(env.get("GITHUB_ACTIONS") == "true" and env.get("GITHUB_EVENT_NAME") == "pull_request" and
            env.get("GITHUB_REPOSITORY") == REPO and env.get("GITHUB_REPOSITORY_ID") == "1335945585" and
            env.get("GITHUB_REPOSITORY_OWNER_ID") == "292981763", "not exact owner GitHub PR")
    event = read_json(Path(env["GITHUB_EVENT_PATH"]), 2 * 1024 * 1024)
    pr = event["pull_request"]
    head = pr["head"]; base = pr["base"]
    require(event["repository"]["full_name"] == REPO and type(event["repository"]["id"]) is int and
            event["repository"]["id"] == 1335945585 and event["repository"]["owner"]["id"] == 292981763 and
            head["repo"]["full_name"] == base["repo"]["full_name"] == REPO and
            head["ref"] == env.get("GITHUB_HEAD_REF") and head["ref"].startswith("ux/android-daily-") and
            re.fullmatch(r"refs/pull/[1-9][0-9]*/merge", env.get("GITHUB_REF", "")) and
            env["GITHUB_REF"] == "refs/pull/" + str(pr["number"]) + "/merge", "wrong PR source/ref")
    checkout = git(root, "rev-parse", "HEAD")
    tree = git(root, "rev-parse", "HEAD^{tree}")
    parents = re.findall(r"^parent ([0-9a-f]{40})$", git(root, "cat-file", "-p", checkout), re.M)
    require(GIT.fullmatch(checkout) and GIT.fullmatch(tree) and checkout == env.get("GITHUB_SHA") and
            parents == [base["sha"], head["sha"]], "wrong checkout/ordered parents")
    run, attempt = env.get("GITHUB_RUN_ID", ""), env.get("GITHUB_RUN_ATTEMPT", "")
    require(re.fullmatch(r"[1-9][0-9]*", run) and re.fullmatch(r"[1-9][0-9]*", attempt), "invalid run identity")
    require(not git(root, "status", "--porcelain", "--untracked-files=no"), "tracked checkout modified")
    return {"repository": REPO, "run": run, "attempt": attempt, "checkout": checkout,
            "tree": tree, "head": head["sha"], "base": base["sha"]}


def regular_under(base, path, *, debug_app=False):
    require(base.is_dir() and not base.is_symlink() and not path.is_absolute() and ".." not in path.parts, "invalid artifact path root")
    target = base.joinpath(path)
    cur = target
    while cur != base:
        require(not cur.is_symlink(), "symlink in input path: " + str(cur))
        cur = cur.parent
    require(target.is_file(), "missing or nonregular artifact: " + str(target))
    size = target.stat().st_size
    limit = DEBUG_APP_LIMIT if debug_app else (APK_LIMIT if target.name.endswith(".apk") else 512 * 1024**2)
    require(0 < size <= limit, f"invalid artifact size: {target} actual_bytes={size} limit_bytes={limit}")
    return target


def agp_output_selection(raw, variant, code, version, app_id):
    """Read the locked AGP BuiltArtifacts format, not a guessed APK basename."""
    require(0 < len(raw) <= AGP_METADATA_LIMIT, "AGP metadata size")
    data = json.loads(raw.decode("utf-8"), object_pairs_hook=strict_object)
    require(type(data) is dict and type(data.get("version")) is int and data["version"] == 3 and
            data.get("artifactType") == {"type":"APK","kind":"Directory"} and
            data.get("variantName") == variant and data.get("applicationId") == app_id,
            "wrong AGP metadata version/variant/namespace")
    elements = data.get("elements")
    require(type(elements) is list and len(elements) == len(ABI_FILTERS), "unexpected AGP split roster")
    seen_abis = set(); seen_names = set(); chosen = None
    for entry in elements:
        require(type(entry) is dict and entry.get("type") == "ONE_OF_MANY" and
                type(entry.get("versionCode")) is int and entry["versionCode"] == code and entry.get("versionName") == version,
                "wrong AGP split type/version")
        filters = entry.get("filters")
        require(type(filters) is list and len(filters) == 1 and type(filters[0]) is dict and
                set(filters[0]) == {"filterType","value"} and filters[0]["filterType"] == "ABI" and
                type(filters[0]["value"]) is str and filters[0]["value"] in ABI_FILTERS,
                "ambiguous/non-ABI AGP filter")
        abi = filters[0]["value"]
        name = entry.get("outputFile")
        require(type(name) is str and APK_BASENAME.fullmatch(name) and name.lower() not in seen_names and abi not in seen_abis,
                "unsafe or duplicate AGP output")
        seen_abis.add(abi); seen_names.add(name.lower())
        if abi == ABI:
            chosen = name
    require(seen_abis == ABI_FILTERS and chosen is not None, "required x86_64 AGP output absent")
    return chosen


def output_record(root, variant, code, version, app_id):
    folder = Path("app/build/outputs/apk") / variant
    # Emit observed regular output names/bytes even if metadata is absent or invalid.
    files=[]
    if (root/folder).is_dir() and not (root/folder).is_symlink():
        for p in (root/folder).iterdir():
            if p.suffix == ".apk":
                files.append({"name":p.name,"bytes":p.stat().st_size if p.is_file() and not p.is_symlink() else None})
    print("AGP_OUTPUT_CENSUS "+json.dumps({"variant":variant,"files":sorted(files,key=lambda x:x["name"])},
          sort_keys=True),file=sys.stderr,flush=True)
    meta = regular_under(root,folder/"output-metadata.json")
    require(meta.stat().st_size <= AGP_METADATA_LIMIT,"AGP metadata exceeds bounded size")
    raw=meta.read_bytes()
    name=agp_output_selection(raw,variant,code,version,app_id)
    selected=regular_under(root,folder/name,debug_app=variant=="debug")
    print(f"AGP_X86_SELECTED variant={variant} file={name} actual_bytes={selected.stat().st_size} metadata_sha256={hashlib.sha256(raw).hexdigest()}",
          file=sys.stderr,flush=True)
    return {"filename":name,"metadata_b64":base64.b64encode(raw).decode("ascii"),
            "metadata_sha256":hashlib.sha256(raw).hexdigest(),"metadata_bytes":len(raw),
            "artifact_bytes":selected.stat().st_size}


def verified_output_record(record, variant, code, version, app_id, file_pin):
    require(type(record) is dict and set(record)=={"filename","metadata_b64","metadata_sha256","metadata_bytes","artifact_bytes"} and
            type(record["metadata_bytes"]) is int and 0 < record["metadata_bytes"] <= AGP_METADATA_LIMIT and
            type(record["metadata_b64"]) is str and len(record["metadata_b64"]) <= 4*((AGP_METADATA_LIMIT+2)//3) and
            type(record["metadata_sha256"]) is str and SHA.fullmatch(record["metadata_sha256"]) and
            type(record["artifact_bytes"]) is int and record["artifact_bytes"] == file_pin["bytes"],"AGP output receipt fields")
    raw=base64.b64decode(record["metadata_b64"],validate=True)
    require(base64.b64encode(raw).decode("ascii")==record["metadata_b64"] and len(raw)==record["metadata_bytes"] and
            hashlib.sha256(raw).hexdigest()==record["metadata_sha256"],"AGP metadata raw pin")
    require(agp_output_selection(raw,variant,code,version,app_id)==record["filename"],"AGP selected output receipt")
    return record["filename"]


def pin(path):
    with path.open("rb") as f:
        return {"bytes": path.stat().st_size, "sha256": hashlib.file_digest(f, "sha256").hexdigest()}


def recorded_version(root):
    text = (root / "app/build.gradle.kts").read_text(encoding="utf-8")
    codes = re.findall(r"^\s*versionCode\s*=\s*([1-9]\d*)\s*$", text, re.M)
    versions = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', text, re.M)
    require(len(codes) == len(versions) == 1, "ambiguous version metadata")
    return int(codes[0]), versions[0]


def run_tool(sdk, name, *args):
    return subprocess.check_output([str(sdk / "build-tools/36.0.0" / name), *map(str, args)],
                                   stderr=subprocess.STDOUT, text=True, timeout=90)


def app_metadata(sdk, apk, certs):
    return audit.parse_metadata(run_tool(sdk, "aapt2", "dump", "badging", apk), certs)


def debug_pair_metadata(sdk, folder, phase, code, version):
    apk, test = folder / APP, folder / TEST
    app_id = "io.weave.client.next" + (".acceptance" if phase == "picker" else "")
    app_version = version + ("-device-test" if phase == "picker" else "")
    certs = run_tool(sdk, "apksigner", "verify", "--verbose", "--print-certs", apk)
    test_certs = run_tool(sdk, "apksigner", "verify", "--verbose", "--print-certs", test)
    meta = app_metadata(sdk, apk, certs)
    test_id = run_tool(sdk, "aapt2", "dump", "packagename", test).strip()
    test_signers = [x.lower() for x in re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})", test_certs)]
    require(meta["application_id"] == app_id and meta["version_code"] == code and
            meta["version_name"] == app_version and meta["debuggable"] and meta["abis"] == [ABI],
            "wrong debug package/version/ABI")
    require(test_id == app_id + ".test" and len(meta["signer_sha256"]) == 1 and
            test_signers == meta["signer_sha256"] and meta["debug_signer_dn"] and
            "CN=Android Debug" in test_certs, "wrong paired debug certificates/target")
    xml = run_tool(sdk, "aapt2", "dump", "xmltree", test, "--file", "AndroidManifest.xml")
    require(len(re.findall(r"android:targetPackage[^\n]*\"" + re.escape(app_id) + r"\"", xml)) == 1,
            "wrong instrumentation manifest target")
    with zipfile.ZipFile(apk) as z:
        require(not audit.native_archive_violations(z, ABI) and z.testzip() is None,
                "debug native library/CRC failure")
    return {"app_id": app_id, "test_id": app_id + ".test", "version": app_version, "code": code,
            "abi": ABI, "debug_signer": meta["signer_sha256"][0]}


def release_metadata(sdk, folder, code, version):
    apk = folder / UNSIGNED
    meta = app_metadata(sdk, apk, "")
    require(meta["application_id"] == "io.weave.client.next" and meta["version_code"] == code and
            meta["version_name"] == version and not meta["debuggable"] and meta["abis"] == [ABI],
            "wrong unsigned release package/version/ABI")
    with zipfile.ZipFile(apk) as z:
        require(not audit.native_archive_violations(z, ABI) and z.testzip() is None, "release native library/CRC failure")
        require(not any(re.fullmatch(r"META-INF/[^/]+\.(?:SF|RSA|DSA|EC)", n, re.I) for n in z.namelist()),
                "release artifact contains signature entries")
        with z.open("lib/x86_64/libclash.so") as f:
            packaged = hashlib.file_digest(f, "sha256").hexdigest()
    unsigned = subprocess.run([str(sdk / "build-tools/36.0.0/apksigner"), "verify", apk],
                              capture_output=True, timeout=90)
    require(unsigned.returncode != 0, "release artifact unexpectedly signed")
    expected = audit.expected_packaged_core_hash(sdk, ABI)
    require(packaged == expected, "x86_64 packaged core not locked/stripped native material")
    return {"application_id": meta["application_id"], "code": code, "version": version, "abi": ABI,
            "packaged_core_sha256": packaged, "expected_core_sha256": expected, "unsigned": True}


def directory_under_runner(path, runner):
    require(path.is_absolute() and runner.is_absolute() and runner.is_dir() and not runner.is_symlink() and
            path.parent == runner and not path.is_symlink(), "artifact directory not directly under private RUNNER_TEMP")


def capture(root, runner, folder, phase, identity, sdk, early=None, picker=None):
    directory_under_runner(folder, runner)
    require(phase in INPUTS and not folder.exists(), "capture directory exists or phase unknown")
    code, version = recorded_version(root)
    app_id="io.weave.client.next"
    phase_app_id=app_id+(".acceptance" if phase=="picker" else "")
    phase_version=version+("-device-test" if phase=="picker" else "")
    if phase=="release":
        require(early is not None and picker is not None,"actual early/picker receipts required for final capture")
        directory_under_runner(early,runner);directory_under_runner(picker,runner)
        original=inspect_phase(early,"ordinary",identity);last_picker=inspect_phase(picker,"picker",identity)
        # Debug metadata legitimately still describes the picker build; only ARM64/x86 ordinary
        # APKs and common test were restored. Do not pretend other ABI picker outputs are ordinary.
        debug=original["outputs"]["debug"]
        current=output_record(root,"debug",code,version+"-device-test",app_id+".acceptance")
        require(current["metadata_sha256"]==last_picker["outputs"]["debug"]["metadata_sha256"] and
                current["filename"]==debug["filename"]==last_picker["outputs"]["debug"]["filename"],
                "debug output metadata/picker location drift after restore")
        restored=regular_under(root,Path("app/build/outputs/apk/debug")/debug["filename"],debug_app=True)
        require(pin(restored)==original["files"][APP],"ordinary debug source not exact after restore")
        release_output=output_record(root,"release",code,version,app_id)
    else:
        require(early is None and picker is None,"unexpected predecessor on ordinary/picker capture")
        debug=output_record(root,"debug",code,phase_version,phase_app_id)
        release_output=None
    folder.mkdir(mode=0o700)
    rows = {}
    for name, relative in INPUTS[phase].items():
        if name==APP:
            relative=Path(relative).parent/debug["filename"]
        elif name==UNSIGNED:
            relative=Path(relative).parent/release_output["filename"]
        source = regular_under(root, Path(relative),debug_app=name==APP)
        shutil.copyfile(source, folder / name)
        rows[name] = pin(folder / name)
        require(rows[name] == pin(source), "copied bytes differ")
    pair = debug_pair_metadata(sdk, folder, "picker" if phase == "picker" else "ordinary", code, version)
    release = release_metadata(sdk, folder, code, version) if phase == "release" else None
    value = {"phase": phase, "identity": identity, "files": rows, "debug_pair": pair, "release": release,
             "outputs":{"debug":debug,"release":release_output}}
    (folder / MANIFEST).write_text(json.dumps(value, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return value


def inspect_phase(folder, phase, identity):
    require(phase in INPUTS and not folder.is_symlink() and folder.is_dir(), "invalid artifact phase directory")
    expected = set(INPUTS[phase])
    require({p.name for p in folder.iterdir()} == expected | {MANIFEST}, "artifact roster mismatch")
    data = read_json(folder / MANIFEST)
    require(type(data) is dict and set(data) == {"phase", "identity", "files", "debug_pair", "release", "outputs"} and
            data["phase"] == phase and data["identity"] == identity and
            type(data["files"]) is dict and set(data["files"]) == expected, "artifact identity/pins mismatch")
    for name in expected:
        saved = data["files"][name]
        require(type(saved) is dict and set(saved) == {"bytes","sha256"} and
                type(saved["bytes"]) is int and saved["bytes"] > 0 and
                type(saved["sha256"]) is str and SHA.fullmatch(saved["sha256"]) and
                saved == pin(regular_under(folder, Path(name),debug_app=name==APP)), "artifact hash/size mismatch: " + name)
    pair = data["debug_pair"]
    require(type(pair) is dict and set(pair) == {"app_id","test_id","version","code","abi","debug_signer"} and
            pair["abi"] == ABI and type(pair["code"]) is int and pair["code"] > 0 and
            type(pair["version"]) is str and bool(pair["version"]) and
            type(pair["debug_signer"]) is str and SHA.fullmatch(pair["debug_signer"]), "invalid debug-pair receipt")
    app_id = "io.weave.client.next" + (".acceptance" if phase == "picker" else "")
    require(pair["app_id"] == app_id and pair["test_id"] == app_id + ".test", "wrong receipt namespace")
    outputs=data["outputs"]
    require(type(outputs) is dict and set(outputs)=={"debug","release"},"AGP output receipt roster")
    verified_output_record(outputs["debug"],"debug",pair["code"],pair["version"],app_id,data["files"][APP])
    if phase == "release":
        verified_output_record(outputs["release"],"release",pair["code"],pair["version"],app_id,data["files"][UNSIGNED])
        r = data["release"]
        require(type(r) is dict and set(r) == {"application_id","code","version","abi","packaged_core_sha256","expected_core_sha256","unsigned"} and
                r["application_id"] == "io.weave.client.next" and r["abi"] == ABI and r["unsigned"] is True and
                type(r["code"]) is int and r["code"] == pair["code"] and r["version"] == pair["version"] and
                type(r["packaged_core_sha256"]) is str and SHA.fullmatch(r["packaged_core_sha256"]) and
                r["packaged_core_sha256"] == r["expected_core_sha256"], "invalid release receipt")
    else:
        require(data["release"] is None and outputs["release"] is None, "unexpected release receipt")
    return data


def admit(root, runner, early, picker, final, identity, sdk=None):
    for folder in (early,picker,final):
        directory_under_runner(folder, runner)
    old = inspect_phase(early, "ordinary", identity)
    pick = inspect_phase(picker, "picker", identity)
    end = inspect_phase(final, "release", identity)
    require(all(old["files"][n] == end["files"][n] for n in (APP, TEST)), "early ordinary pair not final-equivalent")
    require(old["debug_pair"] == end["debug_pair"] and old["outputs"]["debug"]==end["outputs"]["debug"],
            "ordinary metadata not final-equivalent")
    require(all(old["files"][n] != pick["files"][n] for n in (APP,TEST)), "picker bytes not isolated")
    a,b = old["debug_pair"],pick["debug_pair"]
    code,version = recorded_version(root)
    require(a["code"] == b["code"] == code and a["version"] == version and
            b["version"] == version + "-device-test" and a["debug_signer"] == b["debug_signer"],
            "cross-phase version/cert mismatch")
    for n in ("LICENSE","NOTICE","core-lock.properties"):
        require(end["files"][n] == pin(regular_under(root,Path(n))), "release source material not checkout-exact")
    if sdk is not None:
        for folder, phase, data in ((early,"ordinary",old),(picker,"picker",pick),(final,"ordinary",end)):
            require(debug_pair_metadata(sdk,folder,phase,code,version) == data["debug_pair"], "actual debug metadata differs from receipt")
    return {"identity":identity, "ordinary":old,"picker":pick,"final":end,
            "early_final_equal":True,"native_or_signed_coverage_claimed":False}


def copy_exclusive(source, destination):
    require(not any(parent.is_symlink() for parent in destination.parents), "symlink destination ancestor")
    require(not destination.exists() and not destination.is_symlink(), "refusing to replace: " + str(destination))
    current = destination.parent
    while not current.exists():
        require(not current.is_symlink(), "symlink destination parent")
        current = current.parent
    require(not current.is_symlink() and current.is_dir(), "invalid destination ancestor")
    destination.parent.mkdir(parents=True, exist_ok=True)
    with source.open("rb") as src, destination.open("xb") as dst:
        shutil.copyfileobj(src, dst)
    require(pin(destination) == pin(source), "stage readback mismatch")


def restore_ordinary(root, runner, early, picker, identity):
    directory_under_runner(early,runner)
    data=inspect_phase(early,"ordinary",identity)
    directory_under_runner(picker,runner)
    pre=inspect_phase(picker,"picker",identity)
    # Only restore exact x86 ordinary APK after the original ARM script restored the ordinary test.
    test=regular_under(root,Path(INPUTS["ordinary"][TEST]))
    require(pin(test)==data["files"][TEST],"restored ordinary test mismatch")
    code,version=recorded_version(root)
    observed=output_record(root,"debug",code,version+"-device-test","io.weave.client.next.acceptance")
    require(observed==pre["outputs"]["debug"] and observed["filename"]==data["outputs"]["debug"]["filename"],
            "picker AGP output location not exact")
    target=regular_under(root,Path(INPUTS["ordinary"][APP]).parent/observed["filename"],debug_app=True)
    require(pin(target)==pre["files"][APP] and pin(target)!=data["files"][APP],"expected exact picker APK before restore")
    shutil.copyfile(early/APP,target)
    require(pin(target)==data["files"][APP],"restored ordinary x86 APK mismatch")
    return data


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("mode",choices=("capture","verify","restore","stage","verify-picker"))
    p.add_argument("--phase",choices=tuple(INPUTS))
    p.add_argument("--output",type=Path)
    p.add_argument("--early",type=Path)
    p.add_argument("--picker",type=Path)
    p.add_argument("--final",type=Path)
    a=p.parse_args()
    runner=Path(os.environ["RUNNER_TEMP"])
    sdk=Path(os.environ["ANDROID_HOME"])
    identity=context_identity(ROOT,os.environ)
    if a.mode=="capture":
        require(a.output is not None and a.phase is not None, "phase/output required")
        result=capture(ROOT,runner,a.output,a.phase,identity,sdk,a.early,a.picker)
    elif a.mode=="restore":
        result=restore_ordinary(ROOT,runner,a.early,a.picker,identity)
    elif a.mode=="verify-picker":
        directory_under_runner(a.picker,runner)
        result=inspect_phase(a.picker,"picker",identity)
        code,version=recorded_version(ROOT)
        require(debug_pair_metadata(sdk,a.picker,"picker",code,version)==result["debug_pair"],"picker actual identity mismatch")
    else:
        result=admit(ROOT,runner,a.early,a.picker,a.final,identity,sdk)
        if a.mode=="stage":
            for name in (APP,TEST):
                copy_exclusive(a.early/name,ROOT/INPUTS["ordinary"][name])
    print(json.dumps(result,indent=2,sort_keys=True))


if __name__ == "__main__":
    main()
