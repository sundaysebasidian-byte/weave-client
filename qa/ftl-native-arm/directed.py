#!/usr/bin/env python3
"""One trusted existing-branch push, exact approved identity and diagnosed catalog ID; fail-closed."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request

HERE = Path(__file__).resolve().parent
REPO = "sundaysebasidian-byte/weave-client"
REF = "refs/heads/weave-ftl-arm-qa"
WORKFLOW = REPO + "/.github/workflows/ftl-native-arm-qa.yml@" + REF
API = "36"
PINNED_MODEL_ID = "MediumPhone.arm"
SELECTOR = "io.weave.qa.armhostprobe.PlatformPublicPairTest#exactPublicNativeArmVirtualPairKeepsIdentityMarkerAndCurrentCore"
RUNNER = "io.weave.qa.armhostprobe.ArmHostInstrumentation"
PUBLIC = {
    "old-public-build194.apk": (
        "https://github.com/" + REPO + "/releases/download/weave-next-v0.8.26/Weave-Next-0.8.26-build194-arm64-v8a.apk",
        23665287, "6504e1946f91cbe1c6380fd52cfa532cad556b1455aa23031f24c074a5c18f03"),
    "public-build195.apk": (
        "https://github.com/" + REPO + "/releases/download/weave-next-v0.8.27/Weave-Next-0.8.27-build195-arm64-v8a.apk",
        23661191, "e49e654c3317c8b0083a47732726027b8583ae9724feed1c871c35da44a05e8e"),
}
CONTROLLER = {
    "controller.apk": (29075, "53e643384396e6bfcb8ca0e25f635b4406700fdeb2735965093d09d560410e4e"),
    "tester.apk": (12691, "46399a0ad025b9adc569eae463f578edc498a55545ba88f3b08526cc78c0f759"),
}
# Test own effective permissions, not roles or ability to modify another identity.
REQ = {"resourcemanager.projects.get", "cloudtestservice.environmentcatalog.get",
       "cloudtestservice.matrices.create", "cloudtestservice.matrices.get", "cloudtoolresults.settings.get"}
# Negative breadth tripwires, not an exhaustive role-audit substitute.
FORBIDDEN = {"resourcemanager.projects.setIamPolicy", "resourcemanager.projects.delete",
             "resourcemanager.projects.update", "serviceusage.services.enable",
             "compute.instances.create", "iam.serviceAccounts.create"}
BUCKET_REQ = {"storage.objects.get", "storage.objects.list", "storage.objects.create"}

class Hold(Exception):
    pass

def need(ok, reason):
    if not ok:
        raise Hold(reason)

def digest(obj):
    return hashlib.sha256(json.dumps(obj, sort_keys=True, separators=(",",":"), ensure_ascii=True).encode()).hexdigest()

def check_file(path, size, sha):
    need(path.is_file() and path.stat().st_size == size, "INPUT_SIZE_OR_FILE")
    with path.open("rb") as f:
        need(hashlib.file_digest(f, "sha256").hexdigest() == sha, "INPUT_HASH")

def validate_scope(env,event):
    for key, value in {
        "GITHUB_ACTIONS":"true", "GITHUB_REPOSITORY":REPO, "GITHUB_REPOSITORY_ID":"1335945585",
        "GITHUB_REPOSITORY_OWNER_ID":"292981763", "GITHUB_REF":REF, "GITHUB_WORKFLOW_REF":WORKFLOW,
        "GITHUB_EVENT_NAME":"push", "GITHUB_RUN_ATTEMPT":"1"
    }.items():
        need(env.get(key) == value, "FORBIDDEN_DISPATCH_SCOPE")
    sha = env.get("GITHUB_SHA","")
    need(re.fullmatch(r"[a-f0-9]{40}",sha) and env.get("GITHUB_WORKFLOW_SHA") == sha, "WORKFLOW_REF_SHA_MISMATCH")
    need(isinstance(event,dict) and event.get("ref")==REF and event.get("after")==sha and
         isinstance(event.get("before"),str) and re.fullmatch(r"[a-f0-9]{40}",event["before"]) and
         event["before"] not in {sha,"0"*40} and
         event.get("created") is False and event.get("deleted") is False and event.get("forced") is False,
         "NOT_EXACT_EXISTING_NONFORCE_BRANCH_PUSH")
    repository=event.get("repository",{})
    need(repository.get("id")==1335945585 and repository.get("owner",{}).get("id")==292981763,"EVENT_REPO_OWNER_MISMATCH")

def tuple_values(env):
    return {key:env.get("FTL_"+key.upper(),"") for key in ("project_id","project_number","wif_provider","service_account","model_name")}

def validate_config(env, config, event):
    validate_scope(env,event)
    need(config == {"schema":"weave-ftl-short-lived-existing-push-v2","enabled":True,
                    "authorized_tuple_sha256":config.get("authorized_tuple_sha256"),"authorized_mode":config.get("authorized_mode")}, "UNAPPROVED_IDENTITY_CONFIG")
    approved = config.get("authorized_tuple_sha256")
    need(isinstance(approved,str) and re.fullmatch(r"[a-f0-9]{64}",approved) and approved != "0"*64, "UNAPPROVED_IDENTITY_CONFIG")
    t=tuple_values(env)
    need(re.fullmatch(r"[a-z][a-z0-9-]{4,28}[a-z0-9]",t["project_id"]) and re.fullmatch(r"[1-9][0-9]{5,19}",t["project_number"]), "PROJECT_FORMAT")
    provider = r"projects/"+re.escape(t["project_number"])+r"/locations/global/workloadIdentityPools/[a-z0-9-]{4,32}/providers/[a-z0-9-]{4,32}"
    need(re.fullmatch(provider,t["wif_provider"]), "PROVIDER_FORMAT_OR_PROJECT_MISMATCH")
    need(re.fullmatch(r"[a-z][a-z0-9-]{4,28}[a-z0-9]@"+re.escape(t["project_id"])+r"\.iam\.gserviceaccount\.com",t["service_account"]), "SERVICE_ACCOUNT_FORMAT_OR_PROJECT_MISMATCH")
    need(t["model_name"]=="Medium Phone (Arm)", "NOT_EXACT_OBSERVED_ARM_MODEL_NAME")
    need(digest(t)==approved, "WRONG_APPROVED_IDENTITY_TUPLE")
    mode=env.get("FTL_MODE","")
    prior=env.get("FTL_PRIOR_PREFLIGHT_SHA","")
    need(mode in {"preflight","preflight-then-submit"} and mode==config.get("authorized_mode") and prior=="", "MODE_NOT_PINNED_IN_THIS_EXACT_PUSH_EVENT")
    return t,mode,prior

def fresh_gcloud(require_submit=False):
    path=shutil.which("gcloud")
    if not path:
        print("READ_ONLY_HOLD_GCLOUD_UNAVAILABLE")
        return None
    bare_env={k:v for k,v in os.environ.items() if not k.startswith("CLOUDSDK_") and k not in {"GOOGLE_APPLICATION_CREDENTIALS","FTL_SHORT_ACCESS_TOKEN"}}
    bare_env["CLOUDSDK_CORE_DISABLE_PROMPTS"]="1"
    bare_env["CLOUDSDK_CORE_DISABLE_USAGE_REPORTING"]="true"
    with tempfile.TemporaryDirectory(prefix="ftl-sdk-local-",dir=os.environ.get("RUNNER_TEMP")) as td:
        bare_env["CLOUDSDK_CONFIG"]=td
        ver=subprocess.run([path,"--version"],env=bare_env,capture_output=True,text=True,timeout=15)
        if ver.returncode!=0 or not re.search(r"^Google Cloud SDK [0-9.]+$",ver.stdout,re.M):
            print("READ_ONLY_HOLD_GCLOUD_VERSION_UNREADABLE")
            return None
        if require_submit:
            help_result=subprocess.run([path,"firebase","test","android","run","--help"],env=bare_env,capture_output=True,text=True,timeout=20)
            global_help=subprocess.run([path,"--help"],env=bare_env,capture_output=True,text=True,timeout=20)
            if help_result.returncode or global_help.returncode:
                print("READ_ONLY_HOLD_GCLOUD_HELP_UNAVAILABLE");return None
            docs=help_result.stdout+global_help.stdout
            for opt in ("--other-files","--test-runner-class","--test-targets","--environment-variables","--num-flaky-test-attempts","--async","--access-token-file"):
                if opt not in docs:
                    print("READ_ONLY_HOLD_GCLOUD_REQUIRED_FLAG_UNAVAILABLE")
                    return None
    print("TOOL_GCLOUD", re.search(r"^Google Cloud SDK [0-9.]+$",ver.stdout,re.M).group())
    return path

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise Hold("GOOGLE_API_REDIRECT")

class Client:
    """Only Google HTTPS read-only endpoints, plus explicitly read-only testIamPermissions POST."""
    def __init__(self, token):
        need(isinstance(token,str) and 20<=len(token)<=8192 and all(32<ord(c)<127 for c in token), "TOKEN_UNAVAILABLE")
        self.token=token
        self.opener=urllib.request.build_opener(NoRedirect())
    def request(self, url, body=None):
        u=urllib.parse.urlsplit(url)
        need(u.scheme=="https" and u.hostname in {"cloudresourcemanager.googleapis.com","cloudbilling.googleapis.com","testing.googleapis.com","toolresults.googleapis.com","storage.googleapis.com"} and not u.username and not u.password, "FORBIDDEN_API_DESTINATION")
        need(body is None or (u.hostname=="cloudresourcemanager.googleapis.com" and u.path.endswith(":testIamPermissions")), "FORBIDDEN_API_MUTATION")
        req=urllib.request.Request(url,data=None if body is None else json.dumps(body).encode(),headers={"Authorization":"Bearer "+self.token,"Accept":"application/json","Content-Type":"application/json"},method="GET" if body is None else "POST")
        try:
            with self.opener.open(req,timeout=15) as r:
                raw=r.read(8_000_001)
                need(len(raw)<=8_000_000,"API_RESPONSE_BOUND")
                obj=json.loads(raw)
                need(isinstance(obj,dict),"API_RESPONSE_TYPE")
                return obj
        except urllib.error.HTTPError as e:
            # No raw API errors, signed URLs, bearer tokens or API bodies in public job logs.
            raise Hold("HTTP_"+str(e.code)) from None
        except (urllib.error.URLError,TimeoutError,ValueError):
            raise Hold("API_READ_FAILED") from None

def check_permissions(obj):
    granted=obj.get("permissions",[])
    need(isinstance(granted,list) and all(isinstance(x,str) for x in granted), "IAM_RESPONSE")
    g=set(granted)
    need(not FORBIDDEN.intersection(g), "UNAPPROVED_BROAD_EFFECTIVE_PERMISSIONS")
    need(REQ<=g, "REQUIRED_TEST_READ_CREATE_PERMISSIONS_MISSING")
    return sorted(REQ)

def check_project(obj,t):
    need(obj.get("name")=="projects/"+t["project_number"] and obj.get("projectId")==t["project_id"] and obj.get("state")=="ACTIVE","PROJECT_ID_NUMBER_STATE_MISMATCH")
    return True

def check_billing(obj,t):
    need(obj.get("name")=="projects/"+t["project_id"]+"/billingInfo" and obj.get("projectId")==t["project_id"],"BILLING_PROJECT_MISMATCH")
    need(obj.get("billingEnabled") is False and obj.get("billingAccountName","")=="","BILLING_LINK_PRESENT_OR_UNVERIFIED")
    return False

def check_catalog(obj,t):
    cat=obj.get("androidDeviceCatalog",{})
    models=cat.get("models",[])
    versions=cat.get("versions",[])
    need(isinstance(models,list) and isinstance(versions,list),"CATALOG_RESPONSE")
    api=[v for v in versions if v.get("id")==API]
    need(len(api)==1 and api[0].get("apiLevel")==36,"CATALOG_API_MISSING")
    need(sum(1 for m in models if isinstance(m,dict) and m.get("id")==PINNED_MODEL_ID)==1,
         "UNIQUE_APPROVED_ARM_CATALOG_MODEL_NOT_FOUND")
    eligible=[]
    for m in models:
        # Diagnostic run found the actual exact ID. Never choose a sibling, alias or name match.
        if not isinstance(m,dict) or m.get("id")!=PINNED_MODEL_ID:continue
        tags=m.get("tags",[])
        versions=m.get("supportedVersionIds",[])
        if not (m.get("form")=="VIRTUAL" and isinstance(versions,list) and API in versions and
                isinstance(tags,list) and all(isinstance(x,str) for x in tags) and
                "deprecated" not in {x.lower() for x in tags}):continue
        abis=m.get("supportedAbis",[])
        if not(isinstance(abis,list) and all(isinstance(x,str) for x in abis)):continue
        filtered=[]
        for a in abis:
            if ":" in a:
                prefix,abi=a.split(":",1)
                if prefix!=API:continue
            else:abi=a
            if abi not in filtered:filtered.append(abi)
        if filtered and filtered[0]=="arm64-v8a" and set(filtered)<={"arm64-v8a","armeabi-v7a","armeabi"}:
            eligible.append({"id":PINNED_MODEL_ID,"api":36,"form":"VIRTUAL","abis":filtered})
    need(len(eligible)==1,"UNIQUE_APPROVED_ARM_CATALOG_MODEL_NOT_FOUND")
    return eligible[0]

def check_default_bucket(obj,t):
    need(obj.get("name")=="projects/"+t["project_id"]+"/settings","TOOLRESULTS_SETTINGS_PROJECT_MISMATCH")
    bucket=obj.get("defaultBucket")
    need(isinstance(bucket,str) and re.fullmatch(r"test-lab-[a-z0-9-]{8,54}",bucket),"NO_VERIFIED_EXISTING_DEFAULT_MANAGED_BUCKET")
    return bucket

def check_bucket_permissions(obj):
    p=obj.get("permissions",[])
    need(isinstance(p,list) and all(isinstance(x,str) for x in p) and BUCKET_REQ<=set(p),"DEFAULT_BUCKET_OBJECT_CREATE_READ_LIST_MISSING")
    return sorted(BUCKET_REQ)

def preflight(t,client,report=print):
    pr=t["project_id"]; issues=[]; record={}
    def stage(name, fn):
        try:
            value=fn()
            record[name]=value
            report("READ_ONLY_PASS_"+name)
            return value
        except Hold as h:
            issues.append((name,str(h)))
            report("READ_ONLY_HOLD_"+name+" "+str(h))
            return None
        except (KeyError,TypeError,AttributeError,ValueError):
            issues.append((name,"UNEXPECTED_RESPONSE"))
            report("READ_ONLY_HOLD_"+name+" UNEXPECTED_RESPONSE")
            return None
    q=urllib.parse.quote
    selected=stage("catalog",lambda:check_catalog(client.request("https://testing.googleapis.com/v1/testEnvironmentCatalog/ANDROID?"+urllib.parse.urlencode({"projectId":pr})),t))
    if selected:report("PINNED_PUBLIC_CATALOG_MODEL "+selected["id"]+" API36 ARM64 VIRTUAL")
    stage("project",lambda:check_project(client.request("https://cloudresourcemanager.googleapis.com/v3/projects/"+q(pr,safe="")),t))
    stage("billing",lambda:check_billing(client.request("https://cloudbilling.googleapis.com/v1/projects/"+q(pr,safe="")+"/billingInfo"),t))
    stage("own_iam",lambda:check_permissions(client.request("https://cloudresourcemanager.googleapis.com/v1/projects/"+q(pr,safe="")+":testIamPermissions",{"permissions":sorted(REQ|FORBIDDEN)})))
    bucket=stage("default_bucket",lambda:check_default_bucket(client.request("https://toolresults.googleapis.com/toolresults/v1beta3/projects/"+q(pr,safe="")+"/settings"),t))
    if bucket:
        # Hash-only receipt. Do not print managed bucket name, list objects or create any object.
        record["default_bucket"]=hashlib.sha256(bucket.encode()).hexdigest()
        stage("bucket_iam",lambda:check_bucket_permissions(client.request("https://storage.googleapis.com/storage/v1/b/"+q(bucket,safe="")+"/iam/testPermissions?"+urllib.parse.urlencode([("permissions",x) for x in sorted(BUCKET_REQ)]))))
    else:
        report("READ_ONLY_HOLD_bucket_iam NO_EXISTING_DEFAULT_BUCKET")
    if issues or not bucket:
        raise Hold("MINIMAL_ROLE_PREFLIGHT_INCOMPLETE_NO_SUBMISSION")
    return digest({"schema":"weave-ftl-read-only-preflight-v1","tuple":digest(t),"checks":record}), selected["id"]

def build_run_argv(gcloud,t,model,token_path,dirpath):
    need(model==PINNED_MODEL_ID,"SUBMIT_MODEL_NOT_CATALOG_BOUND")
    # Explicitly use the one ephemeral token and exact project, not any runner default identity.
    paths={n:str((dirpath/n).resolve()) for n in PUBLIC}
    for path in paths.values(): need("," not in path and "=" not in path and "\n" not in path,"UNSAFE_STAGE_PATH")
    other="/data/local/tmp/weave-public-194.apk="+paths["old-public-build194.apk"]+",/data/local/tmp/weave-public-195.apk="+paths["public-build195.apk"]
    return [gcloud,"--quiet","--project="+t["project_id"],"--access-token-file="+str(token_path),
            "firebase","test","android","run","--type=instrumentation",
            "--app="+str(HERE/"controller.apk"),"--test="+str(HERE/"tester.apk"),
            "--device=model="+model+",version=36,locale=en_US,orientation=portrait",
            "--test-runner-class="+RUNNER,"--test-targets=class "+SELECTOR,
            "--environment-variables=weaveProviderMode=ftl-arm-virtual,weaveProviderModel="+model+",weaveProviderApi=36",
            "--other-files="+other,"--timeout=16m","--num-flaky-test-attempts=0","--no-use-orchestrator","--no-auto-google-login","--no-record-video","--no-performance-metrics","--async","--format=json"]

def stage_public(dirpath):
    for n,(url,size,sha) in PUBLIC.items():
        p=dirpath/n
        need(not p.exists(),"UNEXPECTED_PREEXISTING_STAGE_FILE")
        # One download of each already-public exact asset, only after all preflight gates.
        r=subprocess.run(["curl","--fail","--silent","--show-error","--location","--max-redirs","3","--proto","=https","--proto-redir","=https","--max-time","90","--retry","0","--output",str(p),url],capture_output=True,timeout=95)
        need(r.returncode==0,"PUBLIC_RELEASE_DOWNLOAD_FAILED")
        check_file(p,size,sha)

def launch_once(t,model,gcloud,token,dirpath):
    need(gcloud is not None,"GCLOUD_REQUIRED_FOR_SUBMISSION")
    for n,(_,size,sha) in PUBLIC.items(): check_file(dirpath/n,size,sha)
    for n,(size,sha) in CONTROLLER.items(): check_file(HERE/n,size,sha)
    # Existing non-forced push event + exact commit WIF pin protects separate jobs; also reserve local invocation.
    try:
        fd=os.open(dirpath/"submission-attempted",os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600);os.close(fd)
    except FileExistsError: raise Hold("SUBMISSION_ALREADY_ATTEMPTED_IN_JOB") from None
    with tempfile.TemporaryDirectory(prefix="sdk-single-use-",dir=dirpath) as tmp:
        token_file=Path(tmp)/"short-token"
        fd=os.open(token_file,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,"w") as f: f.write(token+"\n")
        env={k:v for k,v in os.environ.items() if not k.startswith("CLOUDSDK_") and k not in {"GOOGLE_APPLICATION_CREDENTIALS","FTL_SHORT_ACCESS_TOKEN"}}
        env.update({"CLOUDSDK_CONFIG":tmp,"CLOUDSDK_CORE_DISABLE_PROMPTS":"1","CLOUDSDK_CORE_DISABLE_USAGE_REPORTING":"true"})
        print("ONE_PUBLIC_PAIR_SUBMISSION_ATTEMPTED_NO_RETRY",flush=True)
        try:
            r=subprocess.run(build_run_argv(gcloud,t,model,token_file,dirpath),capture_output=True,timeout=115,env=env)
        except subprocess.TimeoutExpired:
            raise Hold("SUBMISSION_STATE_UNKNOWN_DO_NOT_RETRY") from None
        print("SUBMISSION_OUTPUT_SHA256",hashlib.sha256(r.stdout+b"\0"+r.stderr).hexdigest())
        if r.returncode!=0:
            raise Hold("SUBMISSION_EXIT_NONZERO_CHECK_AUTHORIZED_CONSOLE_NOT_RETRY")
        print("SUBMISSION_CLI_ACCEPTED_NOT_RUNTIME_PASS")

def sandbox_path(env):
    path=Path(env.get("RUNNER_TEMP","")).resolve()
    need(path.is_dir() and env.get("RUNNER_TEMP") and path!=Path("/"),"RUNNER_TEMP_UNAVAILABLE")
    return path/"weave-ftl-public-only"

def run():
    need(len(sys.argv)==2 and sys.argv[1] in {"prepare","directed"},"EXACT_PHASE_REQUIRED")
    cfg=json.loads((HERE/"authorized-identity.json").read_text())
    event_path=Path(os.environ.get("GITHUB_EVENT_PATH",""))
    need(event_path.is_file(),"TRUSTED_EVENT_MISSING")
    event=json.loads(event_path.read_text())
    t,mode,prior=validate_config(os.environ,cfg,event)
    dirpath=sandbox_path(os.environ)
    for n,(size,sha) in CONTROLLER.items(): check_file(HERE/n,size,sha)
    gcloud=fresh_gcloud(require_submit=mode=="preflight-then-submit")
    if sys.argv[1]=="prepare":
        # No public APK download for the permissions-only dispatch.
        dirpath.mkdir(mode=0o700,exist_ok=False)
        print("STATIC_IDENTITY_AND_CONTROLLER_PINS_GO_NO_FTL_ACTION")
        return
    need(dirpath.is_dir(),"PREPARE_MISSING")
    token=os.environ.pop("FTL_SHORT_ACCESS_TOKEN","")
    cli=Client(token)
    proof,model=preflight(t,cli)
    print("READ_ONLY_PREFLIGHT_GO_NOT_TEST_PASS",proof)
    if mode=="preflight-then-submit":
        need(gcloud is not None,"GCLOUD_REQUIRED_FOR_SUBMISSION")
        stage_public(dirpath)
        # After potential public fetch delays, recheck exact no-linked billing just before submission.
        check_billing(cli.request("https://cloudbilling.googleapis.com/v1/projects/"+urllib.parse.quote(t["project_id"],safe="")+"/billingInfo"),t)
        launch_once(t,model,gcloud,token,dirpath)
    else: print("PREFLIGHT_ONLY_NO_MATRIX_CREATED")

if __name__=="__main__":
    try:
        run()
    except Hold as e:
        print("HOLD",str(e))
        sys.exit(1)
    except (OSError,ValueError,TypeError,subprocess.SubprocessError):
        print("HOLD LOCAL_OR_PROTOCOL_FAILURE_NO_AUTOMATIC_RETRY")
        sys.exit(1)
