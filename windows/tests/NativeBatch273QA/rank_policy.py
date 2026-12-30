"""Exact scoped rank red diagnostic continuation; never pass or gate credit.
Only the observed no-physical stage2 post-capture geometry failure. Old raw
without fresh post-drain, process, input ownership and identical publish = HOLD.
Every other error, post-stage, semantic failure and unknown remains stop.
This source projection is not admitted to any workflow/ref.
"""
from pathlib import Path
import json,hashlib,sys,copy,base64,re,collections
P=Path(__file__).resolve().parent;V=P if (P/'aggregate-native-raw.py').is_file() else P.parent/'V41-PREP/qa/windows/tests/NativeBatch273QA'
sys.path.insert(0,str(V));import importlib.util
def mod(n,p):
 s=importlib.util.spec_from_file_location(n,p);x=importlib.util.module_from_spec(s);sys.modules[n]=x;s.loader.exec_module(x);return x
agg=mod('agg',V/'aggregate-native-raw.py');import verify_extended_native as ext, verify_proxy_recovery as proxy
import rank_diagnostic_contract as base
CASE='typed-node-quality-selection-zh-compact';LABEL='node-quality-2-filtered-report-modal'
FAIL='Batch A native control: actual stable complete dynamic modal across the single screenshot'
H=lambda b:hashlib.sha256(b).hexdigest();must=base.must;I=base.I
def read(p):
 b=p.read_bytes();must(len(b)<=16*1024*1024,'bounded exact JSON');return base.strict_json(b)
def read_raw(root,n,maxlen):
 p=root/n;must(p.is_file()and not p.is_symlink() and p.stat().st_size>0 and p.stat().st_size<=maxlen and p.parent==root,'actual bounded single owned evidence leaf')
 b=p.read_bytes();must(len(b)==p.stat().st_size,'actual stable leaf byte count');return b
def exact(a,b,msg):must(base.exact_value(a,b),msg)
def bools(j,yes,no):
 must(all(j[k] is True for k in yes) and all(j[k] is False for k in no),'exact boolean scope')

def trace_prefix(trace,a,b,second,m,ready,held):
 must(trace.endswith(b'\n') and 0<len(trace)<=2*1024*1024,'complete bounded trace')
 t=[base.strict_json(l)for l in trace.splitlines()];must(len(t)==32,'exact observed 32-event no-input prefix')
 for i,r in enumerate(t):
  base.exact_obj(r,'kind tick operation value','exact prefix event schema');must(I(r['operation'])and r['operation']==0 and I(r['tick'])and r['tick']>0 and (i==0 or t[i-1]['tick']<=r['tick']),'exact trace chronology')
 exact([(x['kind'],x['value'])for x in t[:3]],[('fresh-synthetic-seed',dict(profiles=3,nodes=6,routes=1,preferences=True)),('initial-system-proxy-recover-skipped',None),('runtime-recovery-skipped',None)],'exact isolated seed/no system recovery')
 ext.node_qa_stage('filtered','probe',b,a,ready,agg)
 d,_=ext.node_qa_state(second,ready,'filtered-report',2,agg);good=d['QA Good'];ids={n['Name']:n['Id']for n in good['nodes']};must(second['counts']==dict(started=0,runs=0,ended=0,modalOpens=0,modalCloses=0,attempts={})and second['endpoint']==b['endpoint']==a['endpoint'] and second['revision']==b['revision']==a['revision'] and second['query']=='other-node','actual no next probe/endpoint mutation')
 exact(second['report'],b['report'],'actual same scope report');exact(m['report'],b['report'],'actual exact modal immutable report');exact(m['rows'],b['report']['rowText'],'actual exact modal text rows');must(m['opened'] is True and m['buttonEnabled']is False and m['context']==b['report']['context'],'actual single owned open modal')
 ext.node_qa_same(a,ready,agg)
 ev=collections.defaultdict(list)
 for i,r in enumerate(t[3:30],3):
  must(r['kind'].startswith('node-qa-')and type(r['value'])is dict and set(r['value'])=={'stage','detail'}and r['value']['stage']=='filtered','only scoped stage1 event')
  ev[r['kind'][8:]].append((i,r['value']['detail']))
 counts={'armed':1,'endpoint':1,'begin':1,'plan':1,'run':1,'progress':7,'attempt-start':6,'attempt-return':6,'release':1,'report-published':1,'end':1}
 exact({k:len(v)for k,v in ev.items()},counts,'exact six closed worker/event scope')
 def one(k):return ev[k][0]
 x,arm=one('armed');ep,e=one('endpoint');y,beg=one('begin');z,plan=one('plan');r,run=one('run');pp,pub=one('report-published');end,done=one('end')
 must(x==3 and x<ep<y<z<r<pp<end==29,'exact original probe scope/order')
 exact(arm,dict(Name='filtered',Action='probe',Query='fixed-'),'fixed prefix arm');exact(e,dict(active=True,id=a['endpoint'],revision=a['revision'],port=0,providers=3),'zero port synthetic endpoint only');exact(beg,dict(filtered=True),'filtered begin');exact(plan,dict(Id=good['Id'],Name='QA Good',filtered=True,query='fixed-',failure='None',catalog=3,nodes=[dict(Id=ids[n],RawName=n)for n in ('fixed-main','fixed-chain')]),'exact closed fixture cohort')
 exact(run,dict(actual=True),'probe run');exact(done,dict(actual=True),'probe end');exact(pub,b['report'],'matched full immutable first report')
 starts={};returns={}
 for i,v in ev['attempt-start']:
  n,k=v['raw'],v['attempt'];must(n in ('fixed-main','fixed-chain')and I(k)and 1<=k<=3 and (n,k)not in starts and r<i<pp,'bounded exact planned starts')
  exact(v,dict(Id=good['Id'],nodeId=ids[n],raw=n,controller='weave-'+good['Id']+'::'+n,attempt=k,endpoint=a['endpoint'],revision=a['revision'],held=n=='fixed-main'and k==1),'closed synthetic request identity')
  starts[n,k]=i
 for i,v in ev['attempt-return']:
  n,k=v['raw'],v['attempt'];must((n,k)in starts and (n,k)not in returns and starts[n,k]<i<pp,'actual returned owned worker')
  exact(v,dict(Id=good['Id'],nodeId=ids[n],raw=n,attempt=k,delay=[20,40,30][k-1]if n=='fixed-main'else None),'actual closed adapter values')
  returns[n,k]=i
 must(len(starts)==len(returns)==6 and set(starts)==set(returns)=={(n,k)for n in ('fixed-main','fixed-chain')for k in range(1,4)},'all workers drained before modal')
 for (n,k),i in starts.items():
  if k>1:must(i>max(returns[m,k-1]for m in ('fixed-main','fixed-chain')),'only after closed prior attempt round')
 rel,v=one('release');exact(v,dict(actual=True),'exact held release');must(starts['fixed-main',1]<rel<returns['fixed-main',1],'held worker released')
 must(held['stage']=='filtered' and held['Id']==good['Id']and held['nodeId']==ids['fixed-main']and held['attempt']==1 and held['endpoint']==a['endpoint']and held['revision']==a['revision'] and I(held['frequency'])and held['frequency']>0,'actual held owner')
 for k,(i,v)in enumerate(ev['progress']):
  must(r<i<pp,'progress inside original probe');exact(v,dict(complete=k,total=6,text=f'筛选时的 2 / 3 个节点（范围已锁定）\n测速进度 {k} / 6 次尝试'),'exact monotonic progress')
 exact(t[30]['kind'],'node-qa-armed','only stage2 armed');exact(t[30]['value'],dict(stage='filtered-report',detail=dict(Name='filtered-report',Action='report',Query='other-node')),'stage2 no later action')
 exact(t[31]['kind'],'node-qa-modal-open','last action only closed rank modal');exact(t[31]['value'],dict(stage='filtered-report',detail=dict(report=b['report']['id'],context=m['context'],rowCount=2)),'actual same stage2 exact modal')
 return t,held['frequency']

def no_input_signals(root):
 s=read(root/'ipc-signals.json');base.exact_obj(s,'rows pending','exact signal schema')
 wanted={'viewport-ready.ack':b'viewport-ready','node-quality-1-filtered.request':b'node-quality-1-filtered','node-quality-1-filtered.done':b'node-quality-1-filtered-done','node-quality-1-filtered.ack':b'node-quality-1-filtered-captured','node-quality-1-filtered.inject':b'node-quality-1-filtered-inject','node-quality-2-filtered-report.request':b'node-quality-2-filtered-report'}
 must(type(s['rows'])is list and len(s['rows'])==len(wanted)and s['pending']==[],'no later stage or physical IPC')
 for row in s['rows']:
  n=row['name'];must(n in wanted,'unknown/physical IPC');raw=wanted.pop(n);exact(row,dict(name=n,bytes=len(raw),sha256=H(raw),base64=base64.b64encode(raw).decode()),'exact no-input prefix signals')
 must(not wanted and not any('node-hit-'in p.name or 'node-physical' in p.name for p in root.iterdir()),'no physical proof/input request')

def raw_rank_geometry(root,app,modal):
 q=read(root/(LABEL+'-modal-settle.json'));base.exact_obj(q,'schema label kind complete captureStarted captureCompleted failurePhase samples rejectedPrechecks before after','exact original settlement scope')
 must(q['label']==LABEL and q['kind']=='ranking' and q['schema']=='dynamic-modal-settle-v37'and q['complete']is False and q['captureStarted']is True and q['captureCompleted']is True and q['failurePhase']=='after','only exact post-single-shot rank RED')
 b=q['before'];a=q['after'];pid=app['ownedProcessId'];v=agg.viewport(root,pid)
 for x in (b,a):
  s=x['snapshot'];must(x['ownedHwnd']==v['ownedHwnd'] and x['frame']==v['frame'] and x['frameBefore']==dict(ownedHwnd=v['ownedHwnd'],frame=v['frame']) and len(s['peers'])==7 and len(s['items'])==2,'actual exact owned visible frame')
  must(s['context']==s['peers'][1]and s['context']['name']==modal['context'],'actual exact context')
  for i,it in enumerate(s['items']):must([it['row'],it['text']]==s['peers'][3+2*i:5+2*i] and it['text']['name']==modal['rows'][i]and it['row']['name']==modal['rows'][i],'exact rank row semantic join')
  mr=s['peers'][0]
  for pe in s['peers']:
   must(pe['pid']==pid and pe['enabled']is True and pe['offscreen']is False,'no unsafe actual visual owner');agg.absolute_peer(pe,x['frame'])
   must(pe['left']>=mr['left']and pe['top']>=mr['top']and pe['left']+pe['width']<=mr['left']+mr['width']and pe['top']+pe['height']<=mr['top']+mr['height'],'no actual modal clipping on either side')
  proxy.rank_list_state(s,pid,agg)
  must(len({k['runtimeId']for k in s['peers']+[s['list']]})==8,'distinct exact owners')
 def sem(x):return [{k:p[k]for k in ('id','name','pid','type','enabled','offscreen','runtimeId')}for p in x['snapshot']['peers']+[x['snapshot']['list']]]
 exact(sem(b),sem(a),'no semantic ownership/drain proof substitution')
 must(b['elapsedMs']<a['elapsedMs'] and b['snapshot']!=a['snapshot'],'genuine geometry-only post difference')
 # Precisely the demonstrated one-row, one-pixel geometry family only.
 # Original strict gate remains red even when all modal geometry is visually safe.
 bs=b['snapshot'];as0=a['snapshot'];bh=bs['items'][1]['row']['height'];ah=as0['items'][1]['row']['height']
 must(abs(bh-ah)==1 and bs['items'][1]['text']['height']==bh and as0['items'][1]['text']['height']==ah,'only exact second-row height 1px delta')
 l=bs['list'];must(bs['items'][0]['row']['top']==l['top'] and bs['items'][0]['row']['top']+bs['items'][0]['row']['height']==bs['items'][1]['row']['top'] and bs['items'][1]['row']['top']+max(bh,ah)==l['top']+l['height'],'one side fully tiled, other 1px short only')
 cl=copy.deepcopy(bs);cl['items'][1]['row']['height']=ah;cl['items'][1]['text']['height']=ah;cl['peers'][5]['height']=ah;cl['peers'][6]['height']=ah
 exact(cl,as0,'only four aliased height fields changed')
 samples=q['samples'];must(type(samples)is list and 3<=len(samples)<=32 and q['rejectedPrechecks']==[] and b['elapsedMs']-samples[0]['elapsedMs']<=2500,'bounded exact no-precheck-rejection observed geometry family')
 for i,row in enumerate(samples):
  must(row['ownedHwnd']==v['ownedHwnd'] and row['frame']==v['frame'] and row['frameBefore']==dict(ownedHwnd=v['ownedHwnd'],frame=v['frame']) and (i==0 or samples[i-1]['elapsedMs']<row['elapsedMs']) and row['elapsedMs']<b['elapsedMs'],'actual unchanged chronological pre-frame')
  exact(sem(row),sem(b),'all original semantic owners unchanged')
  ss=row['snapshot'];must(len(ss['peers'])==7 and len(ss['items'])==2 and ss['context']==ss['peers'][1],'actual complete intermediate rank roster')
  mr=ss['peers'][0]
  for n,it in enumerate(ss['items']):must([it['row'],it['text']]==ss['peers'][3+2*n:5+2*n],'actual intermediate row/text exact join')
  for pe in ss['peers']:
   must(pe['pid']==pid and pe['enabled']is True and pe['offscreen']is False,'no unsafe intermediate owner')
   agg.absolute_peer(pe,row['frame'])
   must(pe['left']>=mr['left']and pe['top']>=mr['top']and pe['left']+pe['width']<=mr['left']+mr['width']and pe['top']+pe['height']<=mr['top']+mr['height'],'no intermediate modal clipping')
  proxy.rank_list_state(ss,pid,agg)

 must(samples[-1]['snapshot']==samples[-2]['snapshot']==samples[-3]['snapshot']==bs and samples[-1]['elapsedMs']-samples[-3]['elapsedMs']>=150,'actual first eligible stable triple plus immediate pre')

 shot=read(root/(LABEL+'.uia.json'));png=read_raw(root,LABEL+'.png',16*1024*1024)
 must(shot['sha256']==H(png) and shot['ownedHwnd']==v['ownedHwnd']and shot['frame']==v['frame'] and shot['peers']==b['snapshot']['peers'],'actual exact single immutable screenshot')
 # No post-red actuation, no stage2 result or ack, and no duplicate capture.
 must(not (root/'app-node-quality-2-filtered-report.json').exists(),'no stage2 completion after red')
 return q

def evaluate(root,driver,fresh=None,expected_manifest=None):
 try:
  must(root.name==CASE,'exact allowlisted case only')
  app=read(root/'app-process-final.json');f=app['primaryFailure']
  must(app['mode']=='node-quality-selection' and app['locale']=='zh' and f==dict(stage='case-body',type='System.Management.Automation.RuntimeException',message=FAIL,errorId=FAIL),'exact first known benign assertion, no generic failure')
  bools(app,('started','startAttempted','cleanupKillRequested','drained','cleanupCompleted'),('cleanupKillFailed','normalClose','unsafeContinuation','bodyCompleted'))
  must(app['actualExitCode']==-1 and app['finalizationErrors']==[],'exact cleanup no additional error')
  bools(driver,('started','driverDrained','stdoutComplete','stderrComplete'),('timedOut','treeKillRequested'));must(driver['actualExitCode']==1,'exact driver red but drained')
  must(all(I(driver[k])for k in ('timingStartMs','timingEndMs','elapsedMs','effectiveBudgetMs','requestedMaxSeconds','remainingAtStartSeconds')) and driver['timingEndMs']-driver['timingStartMs']==driver['elapsedMs'] and 0<driver['elapsedMs']<=driver['effectiveBudgetMs']==min(driver['requestedMaxSeconds'],driver['remainingAtStartSeconds'])*1000,'original deadline unchanged')
  j=app['job'];dp=driver['ownedProcessId'];ap=app['ownedProcessId'];must(I(dp)and I(ap)and dp>0 and ap>0 and dp!=ap and j['driverPid']==dp and j['launchMethod']=='direct-associated' and j['error']=='none','exact real owned job')
  bools(j,('attempted','handleCreated','driverAssigned','driverMemberVerified','initialVerified','appMember','launchVerified','drainVerified','handleClosed'),('prelaunchUnavailable','prelaunchCleanupVerified','prelaunchHadHandle','prelaunchMemberKnownFalse','prelaunchHandleClosed'))
  must(j['prelaunchReason']is None and j['prelaunchFailureCode']is None,'no fallback')
  base.job_row(j['initial'],[dp],1,1);base.job_row(j['launch'],[dp,ap],2,2);base.job_row(j['final'],[dp],1,2)
  t=read_raw(root,'typed-refresh-native-trace.jsonl',2*1024*1024);r=read_raw(root,'parent-red-recovered-typed-refresh-native-trace.jsonl',2*1024*1024);must(t==r,'exact current recovered stable trace')
  pr=read(root/'parent-red-diagnostic.json');must(pr['diagnosticOnly']is True and pr['actualDriverDrained']is True and pr['descendantDrainClaim']is False and pr['reason']=='red-case diagnostic only','actual original strict raw preserved')
  exact(pr['members'][0],dict(name='typed-refresh-native-trace.jsonl',preserved=True,stable=True,reason='diagnostic snapshot',sha256=H(t),bytes=len(t)),'actual stable trace byte proof')
  must(len(pr['members'])==2 and pr['members'][1]['name']=='startup.txt','exact red salvage contract')
  ready=read(root/'app-ready.json');a=read(root/'app-node-quality-1-filtered-armed.json');b=read(root/'app-node-quality-1-filtered.json');second=read(root/'app-node-quality-2-filtered-report-armed.json');m=read(root/'app-node-quality-modal-filtered-report.json');held=read(root/'app-node-quality-held-filtered.json')
  trows,freq=trace_prefix(t,a,b,second,m,ready,held);no_input_signals(root);q=raw_rank_geometry(root,app,m)
  # The historical raw is deliberately insufficient: fresh immediately after red and driver/app drain is a separate real observation.
  base.exact_obj(fresh,'schema diagnosticOnly strictFinalGate sourceContractPinned sourceContractSha sourceHelperSha trackedSourceUnchanged rootsVerified noRealCoreOrService driverPid appPid driverGone appGone matchingAppProcesses controllerPid inputSamples frequency currentTick budgetRemainMs ordinaryBeforeSha ordinaryAfterSha qaBeforeSha qaAfterSha traceSha recoveredTraceSha sourceNoPhysicalPrefix blockedDependents predecessorCount diagnosticRedOrdinal','fresh real controller proof required')
  bools(fresh,('diagnosticOnly','sourceContractPinned','trackedSourceUnchanged','rootsVerified','noRealCoreOrService','driverGone','appGone','sourceNoPhysicalPrefix'),('strictFinalGate',))
  must(fresh['schema']=='diagnostic-rank-postred-v1' and fresh['driverPid']==dp and fresh['appPid']==ap and I(fresh['matchingAppProcesses'])and fresh['matchingAppProcesses']==0 and I(fresh['controllerPid'])and fresh['controllerPid']>0 and fresh['controllerPid']not in (dp,ap),'fresh actual no prior process, same scope')
  must(fresh['blockedDependents']==[] and I(fresh['predecessorCount'])and fresh['predecessorCount']==0 and I(fresh['diagnosticRedOrdinal'])and fresh['diagnosticRedOrdinal']==1,'only first allowlisted independent RED, no predecessor or dependent')
  for k in ('ordinaryBeforeSha','ordinaryAfterSha','qaBeforeSha','qaAfterSha','traceSha','recoveredTraceSha'):must(base.SHA(fresh[k]),'exact fresh immutable hashes')
  must(fresh['ordinaryBeforeSha']==fresh['ordinaryAfterSha']and fresh['qaBeforeSha']==fresh['qaAfterSha']and fresh['traceSha']==fresh['recoveredTraceSha']==H(t),'actual ordinary/QA publication unchanged and trace exact')
  # Independent byte joins: collector booleans/hashes alone are not enough.
  # Exact copies are saved by the real parent outside per-case raw, under
  # its original owned evidence root. Missing or changed bytes HOLD.
  parent=root.parent
  manifest=read_raw(parent,'source-input-pins.json',256*1024)
  must(base.SHA(expected_manifest)and expected_manifest==fresh['sourceContractSha']==H(manifest),'actual reviewed exact source manifest bytes')
  source=base.strict_json(manifest);hp=source['files']['Test-NodeQualityUiCase.Helpers.ps1']
  must(base.SHA(fresh['sourceHelperSha'])and hp['sha256']==fresh['sourceHelperSha'],'source-audited no physical prefix exact manifest member')
  for pre,post,k in [('ordinary-before.json',CASE+'-diagnostic-ordinary-after.json','ordinary'),('typed-publish-before.json',CASE+'-diagnostic-qa-after.json','qa')]:
   before=read_raw(parent,pre,16*1024*1024);after=read_raw(parent,post,16*1024*1024);must(before==after and H(before)==fresh[k+'BeforeSha']==fresh[k+'AfterSha'],'actual complete before and after exact '+k+' manifest bytes')

  must(I(fresh['budgetRemainMs'])and 5000<=fresh['budgetRemainMs']<=driver['remainingAtStartSeconds']*1000-driver['elapsedMs'] and I(fresh['frequency']) and fresh['frequency']==freq and I(fresh['currentTick'])and fresh['currentTick']>trows[-1]['tick'],'same original global deadline/frequency')
  inp=fresh['inputSamples'];must(type(inp)is list and len(inp)==2,'fresh two input observations')
  for x in inp:
   base.exact_obj(x,'tick foregroundPid foregroundThread foregroundHwnd activeDesktopVerified all256Queried pressedCount','exact minimal no-input scope')
   must(I(x['foregroundPid'])and x['foregroundPid']==fresh['controllerPid'] and I(x['foregroundThread'])and x['foregroundThread']>0 and I(x['foregroundHwnd'])and x['foregroundHwnd']>0 and x['activeDesktopVerified']is True and x['all256Queried']is True and I(x['pressedCount'])and x['pressedCount']==0 and I(x['tick'])and trows[-1]['tick']<x['tick']<=fresh['currentTick'],'actual controller already foreground, no foreign/inactive desktop/input')
  exact([inp[0][k]for k in ('foregroundPid','foregroundThread','foregroundHwnd')],[inp[1][k]for k in ('foregroundPid','foregroundThread','foregroundHwnd')],'same existing controller foreground throughout')
  must((inp[1]['tick']-inp[0]['tick'])*1000>=100*freq and (fresh['currentTick']-inp[1]['tick'])*1000<=1000*freq,'fresh separated input samples only')
  return dict(decision='CONTINUE_DIAGNOSTIC_ONLY',native60Credit=0,passedCase=False,originalRedRetained=True,terminalReleaseGate='RED',nextOnlyUnrelated=True)
 except (ValueError,TypeError,KeyError,IndexError,AttributeError,UnicodeError,OSError,AssertionError)as e:return dict(decision='HOLD',why=str(e),native60Credit=0,passedCase=False,originalRedRetained=True,terminalReleaseGate='RED')

if __name__=='__main__':
 import argparse
 cli=argparse.ArgumentParser();cli.add_argument('--raw',type=Path,required=True);cli.add_argument('--driver',type=Path,required=True);cli.add_argument('--fresh',type=Path,required=True);cli.add_argument('--output',type=Path,required=True);cli.add_argument('--expected-manifest',required=True);a=cli.parse_args()
 result=evaluate(a.raw,read(a.driver),read(a.fresh),a.expected_manifest);a.output.write_text(json.dumps(result,indent=2,ensure_ascii=False)+'\n',encoding='utf-8')
 raise SystemExit(0 if result['decision']=='CONTINUE_DIAGNOSTIC_ONLY'else 9)
