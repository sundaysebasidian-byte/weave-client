import copy
import base64
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

here=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location("x86_custody",here/"verify-android-x86-artifacts.py")
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
IDENTITY={"repository":m.REPO,"run":"12345","attempt":"1","checkout":"a"*40,
          "tree":"b"*40,"head":"c"*40,"base":"d"*40}
PAIR={"app_id":"io.weave.client.next","test_id":"io.weave.client.next.test","version":"0.8.37",
      "code":205,"abi":m.ABI,"debug_signer":"a"*64}
PICKER=dict(PAIR,app_id="io.weave.client.next.acceptance",test_id="io.weave.client.next.acceptance.test",
            version="0.8.37-device-test")
RELEASE={"application_id":"io.weave.client.next","code":205,"version":"0.8.37","abi":m.ABI,
         "packaged_core_sha256":"b"*64,"expected_core_sha256":"b"*64,"unsigned":True}


def fixture_metadata(variant, pair, name=None):
    return {"version":3,"artifactType":{"type":"APK","kind":"Directory"},"variantName":variant,
            "applicationId":pair["app_id"],"elements":[
              {"type":"ONE_OF_MANY","filters":[{"filterType":"ABI","value":abi}],"attributes":[],
               "versionCode":pair["code"],"versionName":pair["version"],
               "outputFile":name if abi==m.ABI and name is not None else ("app-"+abi+"-"+variant+("-unsigned" if variant=="release" else "")+".apk")}
              for abi in sorted(m.ABI_FILTERS)],"elementType":"File"}


def fixture_output(variant,pair,size,name=None):
    raw=(json.dumps(fixture_metadata(variant,pair,name),sort_keys=True)+"\n").encode()
    n=m.agp_output_selection(raw,variant,pair["code"],pair["version"],pair["app_id"])
    return {"filename":n,"metadata_b64":base64.b64encode(raw).decode(),"metadata_sha256":hashlib.sha256(raw).hexdigest(),"metadata_bytes":len(raw),"artifact_bytes":size}


class CustodyTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.runner=Path(self.tmp.name)
        self.root=self.runner/"repo"
        self.root.mkdir()
        (self.root/"app").mkdir()
        (self.root/"app/build.gradle.kts").write_text('versionCode = 205\nversionName = "0.8.37"\n')
        for n,data in (("LICENSE",b"license"),("NOTICE",b"notice"),("core-lock.properties",b"core-lock")):
            (self.root/n).write_bytes(data)
        self.early=self.runner/"early";self.picker=self.runner/"picker";self.final=self.runner/"final"
        self.phase(self.early,"ordinary",PAIR)
        self.phase(self.picker,"picker",PICKER)
        self.phase(self.final,"release",PAIR)

    def phase(self,folder,phase,pair):
        folder.mkdir()
        rows={}
        for name in m.INPUTS[phase]:
            data=(name+"-ordinary").encode()
            if phase=="picker":data=(name+"-picker").encode()
            if name in ("LICENSE","NOTICE","core-lock.properties"):data=(self.root/name).read_bytes()
            (folder/name).write_bytes(data)
            rows[name]=m.pin(folder/name)
        value={"phase":phase,"identity":IDENTITY,"files":rows,"debug_pair":pair,
               "release":RELEASE if phase=="release" else None,
               "outputs":{"debug":fixture_output("debug",pair,rows[m.APP]["bytes"]),
                          "release":fixture_output("release",PAIR,rows[m.UNSIGNED]["bytes"]) if phase=="release" else None}}
        self.write(folder,value)

    def data(self,folder):
        return json.loads((folder/m.MANIFEST).read_text())

    def write(self,folder,value):
        (folder/m.MANIFEST).write_text(json.dumps(value))

    def admit(self):
        return m.admit(self.root,self.runner,self.early,self.picker,self.final,IDENTITY)

    def test_exact_stage_equivalence_no_native_or_signed_claim(self):
        r=self.admit()
        self.assertTrue(r["early_final_equal"])
        self.assertFalse(r["native_or_signed_coverage_claimed"])

    def test_same_hash_pinned_byte_tamper(self):
        (self.early/m.APP).write_bytes(b"tampered")
        with self.assertRaises(ValueError):self.admit()

    def test_correlated_final_byte_and_manifest_tamper(self):
        (self.final/m.APP).write_bytes(b"correlated")
        d=self.data(self.final);d["files"][m.APP]=m.pin(self.final/m.APP);d["outputs"]["debug"]["artifact_bytes"]=d["files"][m.APP]["bytes"];self.write(self.final,d)
        with self.assertRaisesRegex(ValueError,"not final-equivalent"):self.admit()

    def test_correlated_final_test_tamper(self):
        (self.final/m.TEST).write_bytes(b"correlated")
        d=self.data(self.final);d["files"][m.TEST]=m.pin(self.final/m.TEST);self.write(self.final,d)
        with self.assertRaises(ValueError):self.admit()

    def test_wrong_run_head_checkout_base_tree_and_attempt(self):
        for key,val in [("run","99"),("attempt","2"),("checkout","e"*40),("tree","e"*40),("head","e"*40),("base","e"*40)]:
            with self.subTest(key=key):
                old=self.data(self.early);d=copy.deepcopy(old);d["identity"][key]=val;self.write(self.early,d)
                with self.assertRaises(ValueError):self.admit()
                self.write(self.early,old)

    def test_same_ordinary_as_picker_rejected_even_with_own_pins(self):
        (self.picker/m.APP).write_bytes((self.early/m.APP).read_bytes())
        d=self.data(self.picker);d["files"][m.APP]=m.pin(self.picker/m.APP);d["outputs"]["debug"]["artifact_bytes"]=d["files"][m.APP]["bytes"];self.write(self.picker,d)
        with self.assertRaisesRegex(ValueError,"not isolated"):self.admit()

    def test_wrong_picker_namespace_cert_and_version(self):
        for k,v in [("app_id",PAIR["app_id"]),("debug_signer","c"*64),("version","0.8.37")]:
            with self.subTest(k=k):
                old=self.data(self.picker);d=copy.deepcopy(old);d["debug_pair"][k]=v;self.write(self.picker,d)
                with self.assertRaises(ValueError):self.admit()
                self.write(self.picker,old)

    def test_x86_release_core_pin_mismatch(self):
        d=self.data(self.final);d["release"]["expected_core_sha256"]="c"*64;self.write(self.final,d)
        with self.assertRaises(ValueError):self.admit()

    def test_wrong_unsigned_release_receipt(self):
        d=self.data(self.final);d["release"]["unsigned"]=False;self.write(self.final,d)
        with self.assertRaises(ValueError):self.admit()

    def test_wrong_checkout_license_despite_correlated_pin(self):
        (self.final/"LICENSE").write_bytes(b"other")
        d=self.data(self.final);d["files"]["LICENSE"]=m.pin(self.final/"LICENSE");self.write(self.final,d)
        with self.assertRaisesRegex(ValueError,"checkout-exact"):self.admit()

    def test_extra_file(self):
        (self.early/"foreign.apk").write_bytes(b"extra")
        with self.assertRaises(ValueError):self.admit()

    def test_missing_file(self):
        (self.early/m.TEST).unlink()
        with self.assertRaises(ValueError):self.admit()

    def test_symlink_file(self):
        (self.early/m.TEST).unlink();(self.early/m.TEST).symlink_to(self.final/m.TEST)
        with self.assertRaises(ValueError):self.admit()

    def test_noncanonical_pin_type_denied(self):
        (self.early/m.APP).write_bytes(b"a")
        d=self.data(self.early);d["files"][m.APP]=m.pin(self.early/m.APP);d["files"][m.APP]["bytes"]=True
        self.write(self.early,d)
        with self.assertRaises(ValueError):self.admit()

    def test_symlink_destination_parent_denied(self):
        target=self.runner/"target";target.mkdir()
        (self.root/"redirect").symlink_to(target,target_is_directory=True)
        with self.assertRaises(ValueError):m.copy_exclusive(self.early/m.APP,self.root/"redirect"/"f")
        self.assertFalse((target/"f").exists())

    def test_duplicate_manifest_key(self):
        original=(self.early/m.MANIFEST).read_text()
        (self.early/m.MANIFEST).write_text('{"phase":"ordinary",'+original[1:])
        with self.assertRaises(ValueError):self.admit()

    def test_wrong_phase(self):
        d=self.data(self.early);d["phase"]="picker";self.write(self.early,d)
        with self.assertRaises(ValueError):self.admit()

    def test_stage_copy_exclusive_real_byte_readback(self):
        dest=self.root/"fresh"/m.APP
        m.copy_exclusive(self.early/m.APP,dest)
        self.assertEqual(m.pin(self.early/m.APP),m.pin(dest))
        with self.assertRaises(ValueError):m.copy_exclusive(self.early/m.APP,dest)

    def test_verify_actual_metadata_mismatch_when_sdk_selected(self):
        with patch.object(m,"debug_pair_metadata",lambda *args: dict(PAIR,debug_signer="d"*64)):
            with self.assertRaisesRegex(ValueError,"actual debug metadata"):
                m.admit(self.root,self.runner,self.early,self.picker,self.final,IDENTITY,sdk=self.root)

    def test_capture_actual_source_copies_with_explicit_unexecuted_sdk_boundary(self):
        # Test real byte copying/manifest; fake SDK metadata is not an APK or device proof.
        folder=self.runner/"capture"
        for n,relative in m.INPUTS["ordinary"].items():
            p=self.root/relative;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes((n+"-ordinary").encode())
        (self.root/"app/build/outputs/apk/debug/output-metadata.json").write_text(json.dumps(fixture_metadata("debug",PAIR)))
        with patch.object(m,"debug_pair_metadata",lambda *args: PAIR):
            m.capture(self.root,self.runner,folder,"ordinary",IDENTITY,self.root)
        self.assertEqual(self.data(folder)["files"],self.data(self.early)["files"])
        with self.assertRaises(ValueError):m.capture(self.root,self.runner,folder,"ordinary",IDENTITY,self.root)


class AgpOutputAndDebugSizeTest(unittest.TestCase):
    setUp=CustodyTest.setUp
    phase=CustodyTest.phase
    data=CustodyTest.data
    write=CustodyTest.write
    admit=CustodyTest.admit
    def test_actual_measured_debug_size_old_red_new_cap_and_release_bound(self):
        p=self.root/"observed-debug.apk"
        with p.open("xb") as f:f.truncate(114444208)
        with self.assertRaisesRegex(ValueError,"actual_bytes=114444208 limit_bytes=100663296"):
            m.regular_under(self.root,Path(p.name))
        self.assertEqual(m.regular_under(self.root,Path(p.name),debug_app=True),p)
        with p.open("r+b") as f:f.truncate(m.DEBUG_APP_LIMIT)
        self.assertEqual(m.regular_under(self.root,Path(p.name),debug_app=True),p)
        with p.open("r+b") as f:f.truncate(m.DEBUG_APP_LIMIT+1)
        with self.assertRaisesRegex(ValueError,"limit_bytes=134217728"):m.regular_under(self.root,Path(p.name),debug_app=True)

    def test_agp_resolution_metadata_not_filename_guess(self):
        d=self.root/"app/build/outputs/apk/debug";d.mkdir(parents=True)
        (d/"x86-64-generated-output.apk").write_bytes(b"actual closed fixture")
        (d/"output-metadata.json").write_text(json.dumps(fixture_metadata("debug",PAIR,"x86-64-generated-output.apk")))
        (d/m.APP).write_bytes(b"wrong unreferenced conventional name")
        r=m.output_record(self.root,"debug",205,"0.8.37",PAIR["app_id"])
        self.assertEqual(r["filename"],"x86-64-generated-output.apk")
        self.assertEqual(r["artifact_bytes"],len(b"actual closed fixture"))

    def test_agp_reject_bad_filter_namespace_variant_and_filename(self):
        old=fixture_metadata("debug",PAIR)
        def check(x):
            with self.assertRaises(ValueError):m.agp_output_selection(json.dumps(x).encode(),"debug",205,"0.8.37",PAIR["app_id"])
        for key,value in (("version",4),("variantName","release"),("applicationId","io.weave.client.next.acceptance"),
                          ("artifactType",{"type":"AAB","kind":"File"})):
            d=copy.deepcopy(old);d[key]=value;check(d)
        for key,value in (("type","UNIVERSAL"),("versionCode",204),("versionName","0.8.36"),
                          ("outputFile","../foreign.apk"),("outputFile","/tmp/foreign.apk"),
                          ("filters",[]),("filters",[{"filterType":"DENSITY","value":"x86_64"}]),
                          ("filters",[{"filterType":"ABI","value":"arm64-v8a"}])):
            d=copy.deepcopy(old);d["elements"][-1][key]=value;check(d)
        d=copy.deepcopy(old);d["elements"].pop();check(d)
        d=copy.deepcopy(old);d["elements"][-1]["outputFile"]=d["elements"][0]["outputFile"].upper();check(d)

    def test_agp_receipt_raw_hash_and_correlated_wrong_filename(self):
        data=self.data(self.early)
        for k,v in (("metadata_sha256","0"*64),("filename","other.apk"),("metadata_bytes",True),("artifact_bytes",True)):
            d=copy.deepcopy(data);d["outputs"]["debug"][k]=v;self.write(self.early,d)
            with self.subTest(key=k),self.assertRaises(ValueError):self.admit()
            self.write(self.early,data)

    def test_final_capture_exact_same_producer_metadata_without_relabeling_other_abis(self):
        d=self.root/"app/build/outputs/apk/debug";d.mkdir(parents=True)
        t=self.root/m.INPUTS["ordinary"][m.TEST];t.parent.mkdir(parents=True)
        rel=self.root/"app/build/outputs/apk/release";rel.mkdir(parents=True)
        mapping=self.root/m.INPUTS["release"]["mapping.txt"];mapping.parent.mkdir(parents=True);mapping.write_bytes(b"mapping")
        name="producer-x86-debug.apk"; rname="producer-x86-release.apk"
        def phase(pair,data,test):
            p=d/name;p.write_bytes(data);t.write_bytes(test)
            (d/"output-metadata.json").write_text(json.dumps(fixture_metadata("debug",pair,name)))
        eo=self.runner/"real-copy-ordinary";ep=self.runner/"real-copy-picker";ef=self.runner/"real-copy-release"
        phase(PAIR,b"synthetic ordinary apk",b"synthetic ordinary test")
        with patch.object(m,"debug_pair_metadata",return_value=PAIR):m.capture(self.root,self.runner,eo,"ordinary",IDENTITY,self.root)
        phase(PICKER,b"synthetic picker apk",b"synthetic picker test")
        with patch.object(m,"debug_pair_metadata",return_value=PICKER):m.capture(self.root,self.runner,ep,"picker",IDENTITY,self.root)
        picker_bytes=(d/"output-metadata.json").read_bytes()
        t.write_bytes(b"synthetic ordinary test")
        self.assertEqual(m.restore_ordinary(self.root,self.runner,eo,ep,IDENTITY)["outputs"]["debug"]["filename"],name)
        self.assertEqual((d/name).read_bytes(),b"synthetic ordinary apk")
        self.assertEqual((d/"output-metadata.json").read_bytes(),picker_bytes)
        (rel/rname).write_bytes(b"synthetic unsigned release")
        (rel/"output-metadata.json").write_text(json.dumps(fixture_metadata("release",PAIR,rname)))
        with patch.object(m,"debug_pair_metadata",return_value=PAIR),patch.object(m,"release_metadata",return_value=RELEASE):
            with self.assertRaises(ValueError):m.capture(self.root,self.runner,ef,"release",IDENTITY,self.root)
            m.capture(self.root,self.runner,ef,"release",IDENTITY,self.root,eo,ep)
        end=m.admit(self.root,self.runner,eo,ep,ef,IDENTITY)
        self.assertTrue(end["early_final_equal"])
        self.assertEqual(end["final"]["outputs"]["release"]["filename"],rname)
        self.assertEqual((d/"output-metadata.json").read_bytes(),picker_bytes)


class ExactLocalGitContextTest(unittest.TestCase):
    def test_actual_two_parent_public_schema_and_denials(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)/"repo";root.mkdir()
            def git(*args,input=None):
                return subprocess.check_output(["git","-C",str(root),"-c","user.name=ABI fixture",
                    "-c","user.email=fixture@example.invalid",*args],input=input,text=True).strip()
            git("init","-q")
            (root/"a").write_text("base\n");git("add","a");git("commit","-qm","base");base=git("rev-parse","HEAD")
            (root/"a").write_text("head\n");git("add","a");git("commit","-qm","head");head=git("rev-parse","HEAD")
            tree=git("rev-parse","HEAD^{tree}")
            merge=git("commit-tree",tree,"-p",base,"-p",head,input="fixture merge\n")
            git("checkout","-q","--detach",merge)
            branch="ux/android-daily-abi-fixture";event=Path(d)/"event.json"
            e={"repository":{"full_name":m.REPO,"id":1335945585,"owner":{"id":292981763}},
               "pull_request":{"number":17,"head":{"repo":{"full_name":m.REPO},"ref":branch,"sha":head},
               "base":{"repo":{"full_name":m.REPO},"sha":base}}}
            env={"GITHUB_ACTIONS":"true","GITHUB_EVENT_NAME":"pull_request","GITHUB_REPOSITORY":m.REPO,
                 "GITHUB_REPOSITORY_ID":"1335945585","GITHUB_REPOSITORY_OWNER_ID":"292981763",
                 "GITHUB_HEAD_REF":branch,"GITHUB_REF":"refs/pull/17/merge","GITHUB_EVENT_PATH":str(event),
                 "GITHUB_SHA":merge,"GITHUB_RUN_ID":"5544","GITHUB_RUN_ATTEMPT":"1"}
            event.write_text(json.dumps(e))
            self.assertEqual(m.context_identity(root,env)["checkout"],merge)
            for key,value in (("GITHUB_SHA",head),("GITHUB_EVENT_NAME","push"),("GITHUB_REF","refs/pull/18/merge"),
                              ("GITHUB_HEAD_REF","other"),("GITHUB_REPOSITORY_ID","1"),("GITHUB_RUN_ATTEMPT","0")):
                with self.subTest(key=key),self.assertRaises(ValueError):m.context_identity(root,dict(env,**{key:value}))
            foreign=copy.deepcopy(e);foreign["pull_request"]["head"]["repo"]["full_name"]="foreign/project"
            event.write_text(json.dumps(foreign))
            with self.assertRaises(ValueError):m.context_identity(root,env)
            event.write_text(json.dumps(e))
            (root/"a").write_text("dirty\n")
            with self.assertRaises(ValueError):m.context_identity(root,env)


class WorkflowContractTest(unittest.TestCase):
    def test_source_captures_before_picker_restores_before_release_and_native_never_builds(self):
        root=here.parent
        w=(root/".github/workflows/android.yml").read_text()
        names=("Debug build","Capture ordinary x86_64 pair before namespace overwrite",
               "Build namespace-isolated ARM64 backup picker APKs","Capture exact namespace-isolated x86_64 picker pair",
               "Restore and verify exact ordinary ARM64 pair","Restore exact x86_64 ordinary APK from its pre-picker receipt",
               "Release build (ABI splits)","Record x86_64 unsigned release and exact early/final equivalence")
        positions=[w.index("- name: "+n) for n in names]
        self.assertEqual(positions,sorted(positions))
        native=w.split("  native-x86_64-acceptance:",1)[1].split("  storage-on-disposable-emulator:",1)[0]
        self.assertNotIn("gradlew",native)
        self.assertNotIn("sudo",native)
        self.assertIn("needs: [linux-verification, linux-build]",native)
        self.assertIn("system-images;android-37.0;google_apis;x86_64",native)
        self.assertIn("X86_REQUIRED",w)
        self.assertIn('test "$X86_RESULT" = success',w)
        runner=(here/"run-android-x86-acceptance.sh").read_text()
        self.assertNotIn("./gradlew",runner)
        self.assertNotIn("sudo ",runner)
        self.assertIn('bash tools/test-android-storage.sh emulator-5580',runner)
        self.assertIn('WEAVE_PREBUILT_X86_PICKER_DIR',runner)
        self.assertLess(runner.index("neutral-settings.txt"),runner.index("bash tools/test-android-storage.sh"))

if __name__=="__main__":unittest.main(verbosity=2)
