#!/usr/bin/env python3
"""Closed synthetic provenance/admission controls. No GitHub or Google network, no runner or quota."""
import copy,hashlib,importlib.util,io,json,os,re,subprocess,unittest,urllib.parse,zipfile
from pathlib import Path
P=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('main_reuse',P/'verify-android-main-reuse.py')
M=importlib.util.module_from_spec(spec);spec.loader.exec_module(M);G=M.G
BASE='a'*40;HEAD='b'*40;MERGE='c'*40;CHECKOUT='d'*40;TREE='e'*40;WORKER='6fb147f6e7c9e037105afbd2c4a68f5f9914cdbd'
BR='ux/android-daily-closed-fixture';ROSTER=(P/'android-arm-full-phase-roster.txt').read_bytes()
repo={'id':M.REPO,'owner':{'id':M.OWNER}}
def zbytes(m):
    b=io.BytesIO()
    with zipfile.ZipFile(b,'w') as z:
        for k,v in m.items():z.writestr(k,v)
    return b.getvalue()
def js(d):return json.dumps(d,sort_keys=True).encode()
def job(name,conclusion='success'):return {'name':name,'status':'completed','conclusion':conclusion}
def collection(key,items):return {'total_count':len(items),key:items}
def count_rows(roster):return {x:sum(y.startswith(x+'|') for y in roster.decode().splitlines()) for x in ('storage','routing','import','quality','vpn','h1','h4','picker')}
class Mock:
    def __init__(self):
        self.pr={'number':77,'state':'closed','merged':True,'merged_at':'2026-12-31T00:00:00Z','merge_commit_sha':MERGE,'base':{'ref':'main','repo':repo},'head':{'ref':BR,'sha':HEAD,'repo':repo}}
        self.merge={'sha':MERGE,'tree':{'sha':TREE},'parents':[{'sha':BASE},{'sha':HEAD}],'message':'Merge daily'}
        self.virtual={'sha':CHECKOUT,'tree':{'sha':TREE},'parents':[{'sha':BASE},{'sha':HEAD}]}
        self.source={'id':101,'head_sha':HEAD,'head_branch':BR,'repository':repo,'head_repository':repo,'workflow_id':M.WORKFLOW,'event':'pull_request','run_attempt':1,'status':'completed','conclusion':'success'}
        self.native={'id':201,'head_sha':'f'*40,'head_branch':G.BRANCH,'repository':repo,'head_repository':repo,'event':'push','run_attempt':1,'path':G.CALLER,'status':'completed','conclusion':'success'}
        self.jobs=[job(k,v) for k,v in M.JOBS.items()]
        self.native_jobs=[job('probe / pilot')]
        self.signing={'schema':'weave-signing-intake-v1','package':'io.weave.client.next','abi':'arm64-v8a','version':210,'head':HEAD,'tree':TREE,'apk_sha256':'1'*64,'apk_size':20,'source_run':101,'checkout_commit':CHECKOUT,'checkout_parents':[BASE,HEAD]}
        self.compact={'schema':'weave-arm-full-receipt-v4','source_run':101,'source_head':HEAD,'source_tree':TREE,'build_artifact':301,'apk_sha256':'1'*64,'abi':'arm64-v8a','api':36,'matrices':{'ordinary':'matrix-ordinary','picker':'matrix-picker'},'native_run':201,'cases':len(ROSTER.splitlines()),'ordinary_cases':len(ROSTER.splitlines())-2,'picker_cases':2,'failures':0,'errors':0,'skips':0,'roster_sha256':G.sha(ROSTER),'version_code':210,'version_name':'0.8.42','phase_counts':count_rows(ROSTER),'device_model':'MediumPhone.arm','device_form':'VIRTUAL'}
        self.receipt={'status':'MANAGED_ARM_STORAGE_ACTUAL_PASS','native_run':201,'native_artifact':303,'native_archive_sha256':'0'*64,'source_signing_artifact':301,'source_run':101,'case_count':len(ROSTER.splitlines()),'matrices':self.compact['matrices'],'device_model':self.compact['device_model'],'device_form':self.compact['device_form'],'roster_sha256':G.sha(ROSTER),'source_head':HEAD,'source_tree':TREE,'source_checkout':CHECKOUT,'source_checkout_parents':[BASE,HEAD],'source_signing_archive_sha256':'2'*64,'source_signing_manifest':self.signing,'worker_sha':WORKER}
        self.pr_list=[self.pr];self.runs=[self.source];self.expired=False;self.caller=f'jobs:\n  probe:\n    uses: {G.REPO}/{G.WORKER}@{WORKER}\n    with:\n      expected_worker_sha: "{WORKER}"\n      mode: full\n      claim_only: false\n'
        self.bad_gate_binding=False;self.bad_gate_digest=False
        self.artifact_reads=[]
    def artifact_row(self,id,name,source,size,digest):
        return {'id':id,'name':name,'size_in_bytes':size,'digest':'sha256:'+digest,'expired':self.expired and id==302,'workflow_run':{'id':source['id'],'repository_id':M.REPO,'head_repository_id':M.REPO,'head_sha':source['head_sha'],'head_branch':source['head_branch']}}
    def prepare(self):
        self.native_bytes=zbytes({'arm-receipt.json':js(self.compact),'roster.txt':ROSTER})
        self.receipt['native_archive_sha256']=G.sha(self.native_bytes)
        self.gate_bytes=zbytes({'actual-arm-storage-gate.json':js(self.receipt)})
        self.source_artifacts=[self.artifact_row(301,'Weave-Android-ARM64-signing-intake',self.source,200,'2'*64),self.artifact_row(302,'Weave-Android-ARM64-storage-gate',self.source,len(self.gate_bytes),'9'*64 if self.bad_gate_digest else G.sha(self.gate_bytes))]
        if self.bad_gate_binding:self.source_artifacts[1]['workflow_run']['head_sha']='1'*40
        self.native_artifacts=[self.artifact_row(303,'Weave-Android-ARM64-full-signing-receipt',self.native,len(self.native_bytes),G.sha(self.native_bytes))]
    def req(self,p,maxsize=0):
        if p=='/git/commits/'+MERGE:return copy.deepcopy(self.merge)
        if p=='/git/commits/'+CHECKOUT:return copy.deepcopy(self.virtual)
        if p.startswith('/git/commits/'):raise G.Hold('official immutable checkout absent')
        if p.startswith('/commits/') and '/pulls?' in p:return copy.deepcopy(self.pr_list)
        if p.startswith('/pulls/'):return copy.deepcopy(self.pr)
        if p.startswith('/actions/workflows/android.yml/runs?'):return collection('workflow_runs',copy.deepcopy(self.runs))
        if p.startswith('/actions/runs/101/jobs'):return collection('jobs',copy.deepcopy(self.jobs))
        if p=='/actions/runs/101/artifacts':return collection('artifacts',copy.deepcopy(self.source_artifacts))
        if p=='/actions/runs/101':return copy.deepcopy(self.source)
        if p=='/actions/runs/201':return copy.deepcopy(self.native)
        if p.startswith('/actions/runs/201/jobs'):return collection('jobs',copy.deepcopy(self.native_jobs))
        if p=='/actions/runs/201/artifacts':return collection('artifacts',copy.deepcopy(self.native_artifacts))
        if p.startswith('/contents/'):return {'encoding':'base64','size':len(self.caller),'content':__import__('base64').b64encode(self.caller.encode()).decode()}
        raise AssertionError('unexpected path '+p)
    def artifact(self,id,size,digest):
        self.artifact_reads.append(id)
        a={302:self.gate_bytes,303:self.native_bytes}[id]
        G.need(len(a)==size and G.sha(a)==digest,'actual compact ZIP digest')
        return a
class Tests(unittest.TestCase):
    def run_fixture(self,q=None):
        q=q or Mock();q.prepare();return M.prove(q,MERGE,TREE,ROSTER,WORKER,lambda _:None)
    def denied(self,m):
        q=Mock();m(q)
        with self.assertRaises((G.Hold,KeyError,ValueError)):self.run_fixture(q)
    def test_exact_reuse_requires_only_two_compacts_not_apk(self):
        q=Mock();r=self.run_fixture(q);self.assertEqual(r['mode'],'reuse');self.assertEqual(r['source_checkout'],CHECKOUT);self.assertEqual(q.artifact_reads,[302,303]);self.assertFalse(r['duplicate_build_or_device'])
    def test_legacy_direct_non_daily_and_external_fork(self):
        q=Mock();q.merge['parents']=[{'sha':BASE}];self.assertEqual(self.run_fixture(q)['mode'],'legacy')
        q=Mock();q.pr['head']['ref']='ux/other';self.assertEqual(self.run_fixture(q)['mode'],'legacy')
        q=Mock();q.pr['head']['repo']={'id':999};self.assertEqual(self.run_fixture(q)['mode'],'legacy')
    def test_daily_association_fail_closed(self):
        self.denied(lambda q:q.pr.update(merge_commit_sha='1'*40))
        self.denied(lambda q:(q.pr_list.clear(),q.merge.update(message='Merge ux/android-daily-closed-fixture')))
        self.denied(lambda q:q.pr.update(merged=False))
        self.denied(lambda q:q.merge.update(tree={'sha':'1'*40}))
    def test_old_checkout_no_stale_or_schema_reuse(self):
        for k,v in [('source_head','1'*40),('source_tree','1'*40),('source_checkout_parents',['1'*40,HEAD]),('worker_sha','1'*40),('roster_sha256','1'*64),('case_count',530),('source_checkout','1'*40)]:
            self.denied(lambda q,k=k,v=v:q.receipt.update({k:v}))
        self.denied(lambda q:q.receipt.pop('source_signing_manifest'))
    def test_both_linux_native_aggregate_and_no_x86(self):
        for k in M.JOBS:
            self.denied(lambda q,k=k:[j.update(conclusion='failure' if k!='storage-on-disposable-emulator' else 'success') for j in q.jobs if j['name']==k])
    def test_gate_artifact_absent_expired_binding_digest(self):
        for k in ('expired','bad_gate_binding','bad_gate_digest'):self.denied(lambda q,k=k:setattr(q,k,True))
        self.denied(lambda q:q.runs.clear())
    def test_source_official_parent_and_attempt(self):
        self.denied(lambda q:q.virtual.update(tree={'sha':'1'*40}))
        self.denied(lambda q:q.virtual.update(parents=[{'sha':'1'*40},{'sha':HEAD}]))
        self.denied(lambda q:q.source.update(run_attempt=2))
        self.denied(lambda q:q.source.update(conclusion='failure'))
    def test_native_actual_worker_source_version_and_signing(self):
        self.denied(lambda q:q.native.update(conclusion='failure'))
        self.denied(lambda q:q.native_jobs[0].update(conclusion='failure'))
        self.denied(lambda q:q.native.update(run_attempt=2))
        self.denied(lambda q:setattr(q,'caller',q.caller.replace(WORKER,'1'*40)))
        self.denied(lambda q:q.compact.update(source_tree='1'*40))
        self.denied(lambda q:q.compact.update(failures=1))
        self.denied(lambda q:q.signing.update(apk_sha256='0'*64))
    def test_exact_main_event(self):
        env={'GITHUB_ACTIONS':'true','GITHUB_EVENT_NAME':'push','GITHUB_REF':'refs/heads/main','GITHUB_REPOSITORY_ID':str(M.REPO),'GITHUB_REPOSITORY_OWNER_ID':str(M.OWNER),'GITHUB_SHA':MERGE}
        ev={'after':MERGE,'ref':'refs/heads/main','deleted':False,'forced':False,'repository':repo}
        M.event_scope(env,ev,MERGE,TREE)
        for k,v in [('forced',True),('deleted',True),('after',HEAD)]:
            x=copy.deepcopy(ev);x[k]=v
            with self.assertRaises(G.Hold):M.event_scope(env,x,MERGE,TREE)
        for k,v in [('GITHUB_REPOSITORY_OWNER_ID','0'),('GITHUB_EVENT_NAME','pull_request'),('GITHUB_SHA',HEAD)]:
            x=dict(env);x[k]=v
            with self.assertRaises(G.Hold):M.event_scope(x,ev,MERGE,TREE)
    def test_actual_aggregate_shell_old_and_new(self):
        src=(P.parent/'.github/workflows/android.yml').read_text()
        actual=src.split('- name: Require all Android checks',1)[1].split('        run: |\n',1)[1]
        lines=[]
        for l in actual.splitlines():
            if l.startswith('          '):lines.append(l[10:])
            elif l.strip():break
        cmd='\n'.join(lines)
        common={'CHANGE_SCOPE_RESULT':'success','CHANGE_SCOPE_MODE':'full','VERIFY_RESULT':'success','LINUX_RESULT':'success','STORAGE_RESULT':'skipped','MANAGED_RESULT':'success','MAIN_SCOPE':'false','MAIN_ADMISSION_RESULT':'skipped','MAIN_ADMISSION_MODE':'','MANAGED_SCOPE':'true'}
        def check(status,**delta):
            v=dict(common,**delta)
            p=subprocess.run(['bash','-c',cmd],env=dict(os.environ,**v),capture_output=True)
            self.assertEqual(p.returncode,status,(v,p.stdout,p.stderr))
        check(0)
        check(0,MANAGED_SCOPE='false',STORAGE_RESULT='success',MANAGED_RESULT='skipped')
        check(1,MANAGED_RESULT='failure')
        check(1,STORAGE_RESULT='success')
        reuse={'MAIN_SCOPE':'true','MAIN_ADMISSION_RESULT':'success','MAIN_ADMISSION_MODE':'reuse','MANAGED_SCOPE':'false','VERIFY_RESULT':'skipped','LINUX_RESULT':'skipped','STORAGE_RESULT':'skipped','MANAGED_RESULT':'skipped'}
        check(0,**reuse)
        for k in ('VERIFY_RESULT','LINUX_RESULT','STORAGE_RESULT','MANAGED_RESULT','MAIN_ADMISSION_RESULT'):
            for v in ('failure','success') if k!='MAIN_ADMISSION_RESULT' else ('failure','skipped'):
                check(1,**dict(reuse,**{k:v}))
        check(1,**dict(reuse,MAIN_ADMISSION_MODE='unknown'))
        check(0,MAIN_SCOPE='true',MAIN_ADMISSION_RESULT='success',MAIN_ADMISSION_MODE='legacy',MANAGED_SCOPE='false',STORAGE_RESULT='success',MANAGED_RESULT='skipped')
        check(1,MAIN_SCOPE='true',MAIN_ADMISSION_RESULT='failure',MAIN_ADMISSION_MODE='legacy',MANAGED_SCOPE='false',STORAGE_RESULT='success',MANAGED_RESULT='skipped')
if __name__=='__main__':unittest.main(verbosity=2)
