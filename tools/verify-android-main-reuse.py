#!/usr/bin/env python3
"""Read-only post-merge admission: reuse a completed exact daily Android PR, not a second device/build."""
import argparse,base64,importlib.util,json,os,re,subprocess,sys,time,urllib.parse
from pathlib import Path
P=Path(__file__).resolve().parent
s=importlib.util.spec_from_file_location("managed_gate",P/"verify-managed-pr-gate.py")
G=importlib.util.module_from_spec(s);s.loader.exec_module(G)
need=G.need
REPO=1335945585;OWNER=292981763;WORKFLOW=335580837;DAILY='ux/android-daily-'
JOBS={'linux-verification':'success','linux-build':'success','storage-on-managed-arm64':'success','storage-on-disposable-emulator':'skipped','test-and-build':'success'}
def event_scope(env,ev,head,tree):
    need(env.get('GITHUB_ACTIONS')=='true' and env.get('GITHUB_EVENT_NAME')=='push' and env.get('GITHUB_REF')=='refs/heads/main' and env.get('GITHUB_REPOSITORY_ID')==str(REPO) and env.get('GITHUB_REPOSITORY_OWNER_ID')==str(OWNER),'exact own main push only')
    need(G.is_git(head) and G.is_git(tree) and env.get('GITHUB_SHA')==head and ev['after']==head and ev['ref']=='refs/heads/main' and ev.get('deleted') is False and ev.get('forced') is False and ev['repository']['id']==REPO and ev['repository']['owner']['id']==OWNER,'exact own immutable main event')
def repo_id(value):
    return value.get('repo',{}).get('id') if isinstance(value.get('repo'),dict) else None
def daily_hint(pr,head):
    return pr.get('base',{}).get('ref')=='main' and str(pr.get('head',{}).get('ref','')).startswith(DAILY) and repo_id(pr.get('head',{}))==REPO and pr.get('head',{}).get('sha')==head
def association(g,head,tree,sleep=time.sleep):
    merge=g.req('/git/commits/'+head)
    need(merge['sha']==head and merge['tree']['sha']==tree,'official post-merge commit/tree')
    parents=[p['sha'] for p in merge['parents']];need(all(G.is_git(p) for p in parents),'official merge parents')
    # A regular direct commit is not a PR merge. Preserve existing legacy checks.
    if len(parents)!=2:return None
    seen_daily=False
    for attempt in range(3):
        groups=[g.req('/commits/'+c+'/pulls?per_page=100') for c in (head,parents[1])]
        need(all(type(q)==list and len(q)<100 for q in groups),'complete associated PR list')
        candidates={}
        for group in groups:
            for p in group:
                need(type(p.get('number')) is int and p['number']>0,'typed associated PR')
                candidates[p['number']]=p
                seen_daily=seen_daily or daily_hint(p,parents[1])
        matching=[]
        for n,p in candidates.items():
            # Do not trust a list projection as the final merge relation.
            if p.get('merge_commit_sha')==head or daily_hint(p,parents[1]):
                q=g.req('/pulls/'+str(n))
                need(q['number']==n,'actual associated PR')
                if q.get('merge_commit_sha')==head:matching.append(q)
                seen_daily=seen_daily or daily_hint(q,parents[1])
        need(len(matching)<=1,'ambiguous merged PR')
        if matching:
            pr=matching[0]
            need(pr.get('state')=='closed' and pr.get('merged') is True and bool(pr.get('merged_at')) and pr['base']['ref']=='main' and repo_id(pr['base'])==REPO and pr['head']['sha']==parents[1],'official merged PR ancestry')
            if not daily_hint(pr,parents[1]):return None
            need(repo_id(pr['head'])==REPO,'same-repository daily PR')
            return pr,parents
        if attempt<2:sleep(4)
    # If the provider shows a daily relation but no exact merged commit yet, never run the legacy path.
    need(not seen_daily and DAILY not in merge.get('message',''),'daily merge association not proven; no legacy fallback')
    return None
def whole_jobs(g,run):
    d=g.req('/actions/runs/'+str(run)+'/jobs?filter=latest&per_page=30')
    rows=d['jobs'];need(d['total_count']==len(rows)<30,'complete prior job roster')
    names={x['name']:x for x in rows};need(len(names)==len(rows),'duplicate prior job')
    return all(k in names and names[k]['status']=='completed' and names[k]['conclusion']==v for k,v in JOBS.items())
def receipt_scope(r,source,parents,head,tree,roster,worker):
    keys={'status','native_run','native_artifact','native_archive_sha256','source_signing_artifact','source_run','case_count','matrices','device_model','device_form','roster_sha256','source_head','source_tree','source_checkout','source_checkout_parents','source_signing_archive_sha256','source_signing_manifest','worker_sha'}
    need(type(r) is dict and set(r)==keys and r['status']=='MANAGED_ARM_STORAGE_ACTUAL_PASS','exact current prior managed gate receipt schema')
    if r['source_head']!=head or r['source_tree']!=tree or r['source_checkout_parents']!=parents:return False
    rows=roster.decode('ascii').splitlines()
    need(len(rows)==len(set(rows))>0 and r['source_run']==source['id'] and G.is_git(r['source_checkout']) and r['worker_sha']==worker and r['roster_sha256']==G.sha(roster) and type(r['case_count']) is int and r['case_count']==len(rows),'exact prior gate and current native roster')
    need(all(type(r[k]) is int and r[k]>0 for k in ('native_run','native_artifact','source_signing_artifact')) and G.is_sha(r['native_archive_sha256']) and G.is_sha(r['source_signing_archive_sha256']),'exact prior artifact provenance')
    return True
def source_runs(g,pr,head):
    query=urllib.parse.urlencode({'head_sha':head,'event':'pull_request','status':'success','per_page':30})
    v=g.req('/actions/workflows/android.yml/runs?'+query);rows=v['workflow_runs']
    need(v['total_count']==len(rows)<30,'complete prior matching workflow runs')
    out=[]
    for x in rows:
        if x['workflow_id']!=WORKFLOW or x['head_sha']!=head or x['head_branch']!=pr['head']['ref']:continue
        need(x['repository']['id']==x['head_repository']['id']==REPO and x['event']=='pull_request','official prior same repo Android run')
        if x['status']=='completed' and x['conclusion']=='success' and x['run_attempt']==1:out.append(x)
    return out
def prove(g,head,tree,roster,worker,sleep=time.sleep):
    a=association(g,head,tree,sleep)
    if a is None:return {'mode':'legacy','status':'NO_DAILY_MERGE_LEASE','head':head,'tree':tree}
    pr,parents=a;ph=parents[1]
    candidates=[]
    for source in source_runs(g,pr,ph):
        if not whole_jobs(g,source['id']):continue
        d=g.req('/actions/runs/'+str(source['id'])+'/artifacts')
        need(d['total_count']==len(d['artifacts']),'complete prior source artifacts')
        if not any(x['name']=='Weave-Android-ARM64-storage-gate' and x['expired'] is False for x in d['artifacts']):continue
        art=G.exact_art(d['artifacts'],'Weave-Android-ARM64-storage-gate',source)
        need(art['size_in_bytes']<250_000,'bounded prior compact gate')
        blob=g.artifact(art['id'],art['size_in_bytes'],art['digest'][7:])
        r=G.load(G.extract(blob,['actual-arm-storage-gate.json'],250_000)['actual-arm-storage-gate.json'])
        if not receipt_scope(r,source,parents,ph,tree,roster,worker):continue
        candidates.append((source,art,r))
    need(len(candidates)==1,'no unique exact completed managed daily PR; no duplicate or legacy fallback')
    source,art,r=candidates[0]
    verified,arts,actual_parents=G.current_source(g,source['id'],ph,tree,r['source_checkout'])
    need(actual_parents==parents and verified['status']=='completed' and verified['conclusion']=='success','actual prior tested virtual tree and both parents match merge')
    si=G.exact_art(arts,'Weave-Android-ARM64-signing-intake',verified)
    need(si['id']==r['source_signing_artifact'] and si['digest']=='sha256:'+r['source_signing_archive_sha256'],'unchanged official prior signing intake; no APK re-download')
    sm=r['source_signing_manifest']
    need(sm['checkout_parents']==parents and sm['checkout_commit']==r['source_checkout'] and type(sm['apk_size']) is int and 0<sm['apk_size']<100_000_000,'actual prior checked signing manifest')
    native=g.req('/actions/runs/'+str(r['native_run']))
    need(native['id']==r['native_run'] and G.is_git(native['head_sha']),'official native run identity')
    blob=g.req('/contents/'+G.CALLER+'?ref='+native['head_sha'])
    need(blob['encoding']=='base64' and blob['size']<65536,'exact caller')
    G.official_worker(native,base64.b64decode(blob['content']).decode(),worker)
    js=g.req('/actions/runs/'+str(native['id'])+'/jobs?per_page=20');need(js['total_count']==len(js['jobs'])==1 and js['jobs'][0]['status']=='completed' and js['jobs'][0]['conclusion']=='success','actual prior managed job')
    nd=g.req('/actions/runs/'+str(native['id'])+'/artifacts');need(nd['total_count']==len(nd['artifacts']),'complete prior native artifacts')
    na=G.exact_art(nd['artifacts'],'Weave-Android-ARM64-full-signing-receipt',native)
    need(na['id']==r['native_artifact'] and na['digest']=='sha256:'+r['native_archive_sha256'] and na['size_in_bytes']<1_000_000,'exact prior native compact artifact')
    data=G.extract(g.artifact(na['id'],na['size_in_bytes'],na['digest'][7:]),['arm-receipt.json','roster.txt'],1_000_000)
    q=G.load(data['arm-receipt.json'])
    G.verify_compact(q,data['roster.txt'],sm,verified,native,si['id'],ph,tree,r['roster_sha256'])
    need(data['roster.txt']==roster and all(q[k]==r[k] for k in ('matrices','device_model','device_form')) and q['cases']==r['case_count'],'exact independent prior compact/native checks')
    return {'mode':'reuse','status':'EXACT_MERGED_DAILY_PR_REUSED','head':head,'tree':tree,'merge_parents':parents,'pr':pr['number'],'source_run':source['id'],'source_checkout':r['source_checkout'],'native_run':native['id'],'gate_artifact':art['id'],'gate_archive_sha256':art['digest'][7:],'native_artifact':na['id'],'native_archive_sha256':na['digest'][7:],'roster_sha256':r['roster_sha256'],'cases':r['case_count'],'duplicate_build_or_device':False}
def main():
    a=argparse.ArgumentParser();a.add_argument('--worker-sha',required=True);a.add_argument('--roster',type=Path,required=True);a.add_argument('--receipt',type=Path,required=True);x=a.parse_args()
    head=subprocess.check_output(['git','rev-parse','HEAD'],text=True).strip();tree=subprocess.check_output(['git','rev-parse','HEAD^{tree}'],text=True).strip()
    env=os.environ;ev=G.load(Path(env['GITHUB_EVENT_PATH']).read_bytes());event_scope(env,ev,head,tree);need(G.is_git(x.worker_sha),'exact pinned worker')
    g=G.Git(env.pop('GH_TOKEN'));r=prove(g,head,tree,x.roster.read_bytes(),x.worker_sha)
    with x.receipt.open('x') as f:f.write(json.dumps(r,sort_keys=True)+'\n')
    with open(env['GITHUB_OUTPUT'],'a') as f:f.write('mode='+r['mode']+'\n')
    print(json.dumps(r,sort_keys=True))
if __name__=='__main__':
    try:main()
    except Exception as e:
        print('MAIN_ADMISSION_HOLD: '+str(e) if isinstance(e,G.Hold) else 'MAIN_ADMISSION_HOLD: '+type(e).__name__,file=sys.stderr)
        sys.exit(1)
