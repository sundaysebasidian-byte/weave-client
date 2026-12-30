"""Fixed GitHub OIDC-only claim comparator. Never exchanges with Google or prints token."""
import base64,json,os,re,sys,urllib.parse,urllib.request
REPO="sundaysebasidian-byte/weave-client"
REF="refs/heads/weave-ftl-cloud-qa"
CALLER=REPO+"/.github/workflows/ftl-spark-dispatch.yml@"+REF
WORKER=REPO+"/.github/workflows/ftl-arm64-release-worker.yml@"
AUD="weave-ftl-reusable-claim-probe-inert-v1"
SUB="repo:sundaysebasidian-byte@292981763/weave-client@1335945585:ref:"+REF
GIT=re.compile(r"[0-9a-f]{40}")
def need(ok):
    if not ok:raise ValueError("exact reusable OIDC context denied")
def unique(items):
    d={}
    for k,v in items:need(k not in d);d[k]=v
    return d
def expected_claims(worker,env):
    need(type(worker) is str and GIT.fullmatch(worker))
    sha=env.get("GITHUB_SHA","");run=env.get("GITHUB_RUN_ID","")
    need(GIT.fullmatch(sha) and re.fullmatch(r"[1-9][0-9]{0,19}",run))
    return {"iss":"https://token.actions.githubusercontent.com","aud":AUD,"sub":SUB,"repository_owner_id":"292981763",
            "repository_id":"1335945585","repository":REPO,"ref":REF,"ref_type":"branch","event_name":"push",
            "sha":sha,"workflow_sha":sha,"workflow_ref":CALLER,"run_id":run,"run_attempt":"1",
            "runner_environment":"github-hosted","job_workflow_ref":WORKER+worker,"job_workflow_sha":worker}
def compare(payload,worker,env):
    expected=expected_claims(worker,env)
    result={key+"_exact":type(payload.get(key)) is str and payload.get(key)==value for key,value in expected.items()}
    result.update({"github_job_release":env.get("GITHUB_JOB") in ("release_claim","release_publish"),"github_workflow_ref_caller":env.get("GITHUB_WORKFLOW_REF")==CALLER,
                   "github_workflow_sha_caller":env.get("GITHUB_WORKFLOW_SHA")==env.get("GITHUB_SHA"),
                   "legacy_subject_absent":payload.get("sub")!="repo:"+REPO+":ref:"+REF,
                   "debug_off":not any(env.get(k,"").lower() in ("true","1") for k in ("RUNNER_DEBUG","ACTIONS_RUNNER_DEBUG","ACTIONS_STEP_DEBUG"))})
    return result
def decode_token(raw):
    need(type(raw) is str and 0<len(raw)<32768)
    parts=raw.split(".");need(len(parts)==3 and all(re.fullmatch(r"[A-Za-z0-9_-]+",x) for x in parts))
    payload=base64.urlsafe_b64decode(parts[1]+"="*((-len(parts[1]))%4));need(len(payload)<24576)
    o=json.loads(payload,object_pairs_hook=unique);need(type(o) is dict);return o
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*a,**k):return None
def direct_claim_request():
    uri=os.environ.pop("ACTIONS_ID_TOKEN_REQUEST_URL")
    request_token=os.environ.pop("ACTIONS_ID_TOKEN_REQUEST_TOKEN")
    p=urllib.parse.urlsplit(uri)
    need(p.scheme=="https" and p.hostname and p.hostname.endswith(".actions.githubusercontent.com") and p.port in (None,443)
         and p.username is None and p.password is None and not p.fragment)
    query=urllib.parse.parse_qsl(p.query,keep_blank_values=True);need(not any(k=="audience" for k,v in query))
    url=urllib.parse.urlunsplit((p.scheme,p.netloc,p.path,urllib.parse.urlencode(query+[("audience",AUD)]),""))
    req=urllib.request.Request(url,headers={"Authorization":"Bearer "+request_token,"Accept":"application/json"})
    with urllib.request.build_opener(NoRedirect).open(req,timeout=15) as result:
        need(result.status==200);data=result.read(65537);need(0<len(data)<=65536)
    payload=json.loads(data,object_pairs_hook=unique);need(type(payload) is dict and "value" in payload)
    return decode_token(payload["value"])
def main():
    try:
        worker=os.environ.pop("EXPECTED_WORKER_SHA")
        expected_claims(worker,os.environ)
        result=compare(direct_claim_request(),worker,os.environ)
        print(json.dumps({"claim_booleans":result,"google_exchange":False,"token_printed":False},sort_keys=True),flush=True)
        need(all(result.values()))
    except Exception:
        print("REUSABLE_PINNED_CLAIMS_HOLD",file=sys.stderr);return 1
    return 0
if __name__=="__main__":sys.exit(main())
