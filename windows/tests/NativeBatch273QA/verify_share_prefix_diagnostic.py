"""Strict targeted diagnostic only. Never credit any full native case.
Raw trace and ordered prefix journal are sanitized; no link, code, clipboard, arbitrary names or screenshot collected.
"""
import argparse,json,hashlib,pathlib,sys,importlib.util,math,re
P=pathlib.Path(__file__).resolve().parent
def must(x,msg):
 if not x:raise ValueError(msg)
def integer(x):return type(x)is int
def number(x):return type(x)in (int,float) and math.isfinite(x) and abs(x)<=1e7
def keys(x,ks):must(type(x)is dict and set(x)==set(ks.split()),'exact schema '+ks)
def rid(x):return type(x)is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){1,31}',x)is not None
def read(root,name):
 p=root/name;must(p.is_file() and not p.is_symlink() and p.stat().st_size<=2*1024*1024,'bounded '+name)
 def pairs(items):
  o={}
  for k,v in items:must(k not in o,'duplicate JSON field');o[k]=v
  return o
 return json.loads(p.read_bytes(),object_pairs_hook=pairs,parse_constant=lambda v:(_ for _ in ()).throw(ValueError(v)))
def hashfile(path):return hashlib.sha256(path.read_bytes()).hexdigest()
steps='start initial-phase profile-selected tools-invoked library-send-returned cross-page-empty phase-begin phase-prior-matched phase-stage-written phase-prior-rechecked phase-move-returned phase-both-end refresh-find-begin refresh-held-begin refresh-held-end refresh-refind-end refresh-invoke-begin refresh-invoke-end prefix-complete'.split()
def peer(x,id,pid):
 keys(x,'id type pid runtimeId enabled offscreen left top width height');must(x['id']==id and x['type']==('ControlType.Pane'if id=='TypedQaScroll'else'ControlType.Button')and integer(x['pid'])and x['pid']==pid and rid(x['runtimeId']) and type(x['enabled'])is bool and type(x['offscreen'])is bool,'owned peer')
 # A red may show a clipped/unrealized rectangle. Null or nonfinite is
 # diagnostic-incomplete, never a geometrically valid control.
 must(all(number(x[k])for k in ('left','top','width','height')),'bounded peer geometry')
def held(x,pid,hwnd):
 keys(x,'identity rows groups moves last finalIndex')
 peer(x['identity'],'ShareQaAddressRefresh',pid)
 must(type(x['rows'])is list and len(x['rows'])<=128 and type(x['groups'])is list and len(x['groups'])<=13 and type(x['moves'])is list and len(x['moves'])<=12,'bounded settle proof')
 for v in x['rows']+([x['last']]if x['last']is not None else[]):
  keys(v,'elapsedMilliseconds ownedHwnd peer pane frame descendantMatches scrollable percent coverage')
  must(integer(v['ownedHwnd'])and v['ownedHwnd']>0 and (hwnd is None or hwnd==v['ownedHwnd']),'actual owned frame')
  peer(v['peer'],'ShareQaAddressRefresh',pid)
  if v['pane']is not None:peer(v['pane'],'TypedQaScroll',pid)
  keys(v['frame'],'owner left top right bottom dpi')
  must(integer(v['frame']['owner'])and v['frame']['owner']==pid and all(number(v['frame'][k])for k in ('left','top','right','bottom','dpi')),'owned finite frame')
  must(v['elapsedMilliseconds']is None or(number(v['elapsedMilliseconds'])and v['elapsedMilliseconds']>=0),'elapsed')
  must(v['descendantMatches']is None or(integer(v['descendantMatches'])and v['descendantMatches']>=0),'descendant count')
  must(type(v['scrollable'])is bool and (v['percent']is None or number(v['percent'])),'scroll')
  c=v['coverage']
  if c is not None:
   keys(c,'direction left top right bottom');must(c['direction']in ('Fit','Horizontal','TooTall','Decrement','Increment','Unrealized')and all(number(c[k])for k in ('left','top','right','bottom')),'coverage')
 for u in x['groups']:
  keys(u,'start end stableStart stableReads');must(all(integer(v)and v>=0 for v in u.values()),'group indices')
 for u in x['moves']:
  keys(u,'direction beforeIndex afterIndex');must(u['direction']in ('Increment','Decrement','LargeIncrement','LargeDecrement','ResetTop')and integer(u['beforeIndex'])and u['beforeIndex']>=0 and(u['afterIndex']is None or integer(u['afterIndex'])),'move indices')
 must(x['finalIndex']is None or(integer(x['finalIndex'])and 0<=x['finalIndex']<len(x['rows'])),'settle final index')
def closed(x):
 return (integer(x['transport']['constructors']) and x['transport']['constructors']==0 and integer(x['linkLength']) and x['linkLength']==0 and x['codeEmpty']is True and all(x[k]is False for k in ('owned','active','copyEnabled','codeVisible','qrVisible','qrSource')))
def verify_journal(j,rows,pid,mode,source):
 keys(j,'schema diagnosticOnly frequency tick ownedPid failed assertion siteLines steps checks actions phases held')
 must(j['schema']=='share-prefix-diagnostic-v1' and j['diagnosticOnly']is True and integer(j['frequency'])and j['frequency']>0 and integer(j['tick'])and j['tick']>0 and integer(pid)and pid>0 and j['ownedPid']==pid and type(j['failed'])is bool,'prefix ownership')
 ss=j['steps'];must(type(ss)is list and 1<=len(ss)<=len(steps)and [q['stage']for q in ss]==steps[:len(ss)],'exact prefix checkpoint sequence')
 prev=0
 for row in ss:
  keys(row,'stage tick phase cursor actionTick')
  must(integer(row['tick'])and prev<=row['tick']<=j['tick']and integer(row['cursor'])and 0<=row['cursor']<=len(rows)and integer(row['actionTick'])and 0<=row['actionTick']<=row['tick'] and row['phase']in ('empty','both'),'checkpoint causal ticks')
  prev=row['tick']
 a=j['actions'];must(type(a)is list and 0<=len(a)<=2,'two actual allowed action receipts')
 for i,v in enumerate(a):
  keys(v,'id pid hwnd tick runtimeId type');must(v['id']==('ShareQaLibrarySend','ShareQaAddressRefresh')[i]and v['type']==('ControlType.MenuItem','ControlType.Button')[i] and integer(v['pid'])and v['pid']==pid and integer(v['hwnd'])and v['hwnd']>0 and integer(v['tick'])and ss[0]['tick']<=v['tick']<=j['tick']and rid(v['runtimeId']),'actual owned action')
 if len(a)==2:must(a[0]['hwnd']==a[1]['hwnd']and a[0]['tick']<a[1]['tick']and a[0]['runtimeId']!=a[1]['runtimeId'],'same actual window distinct actions')
 ps=j['phases'];must(type(ps)is list and 0<=len(ps)<=2,'exact owned synthetic phase prefix')
 for i,v in enumerate(ps):
  keys(v,'previous phase tick bytes sha256');p=('empty','both')[i]
  must(v['previous']==('','empty')[i]and v['phase']==p and integer(v['tick'])and 0<v['tick']<=j['tick']and v['bytes']==len(p)and v['sha256']==hashlib.sha256(p.encode()).hexdigest(),'exact phase bytes')
 if len(ps)==2:must(ps[0]['tick']<ps[1]['tick'],'phase tick order')
 cs=j['checks'];must(type(cs)is list and 0<=len(cs)<=2 and len(cs)<=len(a),'bounded original prefix checks')
 last=-1
 for i,v in enumerate(cs):
  keys(v,'label phase index tick actionTick');must(v['label']==('cross-page-empty','ambiguous-no-auto')[i]and v['phase']==('empty','both')[i]and integer(v['index'])and last<v['index']<len(rows) and v['tick']==rows[v['index']]['tick'] and v['actionTick']==a[i]['tick'] and a[i]['tick']<=v['tick']<=j['tick'],'exact actual trace action bound')
  x=rows[v['index']]['value'];must(closed(x)and x['page']=='5' and x['selected']is None and x['busy']is False and x['forbidden']==x['requests']==x['traceFailures']==0,'original closed prefix')
  if i==0:must(x['stage']=='generate-returned'and x['candidates']==[],'original cross-page empty')
  else:must(x['stage']=='refresh'and x['requireExplicit']is True and x['candidates']==[{'owner':'synthetic-A','host':'127.0.0.1'},{'owner':'synthetic-B','host':'127.0.0.2'}],'original no-auto refresh')
  last=v['index']
 for i,r in enumerate(ss):
  stage=r['stage'];wantphase='both'if i>=steps.index('phase-both-end')else'empty';must(r['phase']==wantphase,'phase checkpoint binding')
  cursor=0 if i<steps.index('cross-page-empty')else cs[0]['index']+1 if cs else -1
  if stage=='prefix-complete':cursor=cs[1]['index']+1 if len(cs)==2 else -1
  must(r['cursor']==cursor,'trace cursor checkpoint binding')
  at=0 if i<steps.index('library-send-returned')else a[0]['tick']if a else -1
  if i>=steps.index('refresh-invoke-begin'):at=a[1]['tick']if len(a)==2 else -1
  must(r['actionTick']==at,'action checkpoint binding')
 if len(ss)>steps.index('initial-phase'):must(len(ps)>=1 and ps[0]['tick']<=ss[steps.index('initial-phase')]['tick'],'initial phase readback bound')
 if len(ss)>steps.index('phase-both-end'):must(len(ps)==2 and ss[steps.index('phase-move-returned')]['tick']<=ps[1]['tick']<=ss[steps.index('phase-both-end')]['tick'],'both phase readback bound')
 if len(ss)>steps.index('library-send-returned'):must(len(a)>=1 and a[0]['tick']<=ss[steps.index('library-send-returned')]['tick'],'actual library action bound')
 if len(ss)>steps.index('refresh-invoke-begin'):must(len(a)==2 and ss[steps.index('refresh-refind-end')]['tick']<=a[1]['tick']<=ss[steps.index('refresh-invoke-begin')]['tick'],'refresh owned invocation bound')
 must(type(j['siteLines'])is list and len(j['siteLines'])<=64 and all(integer(x)and 1<=x<=len(source)for x in j['siteLines']),'safe exact source line stack')
 if j['assertion']is not None:
  z=j['assertion'];keys(z,'kind line');must(z['kind']in ('qa','safety')and integer(z['line'])and 1<=z['line']<=len(source) and ('Assert-QA' in source[z['line']-1] or 'Assert-OwnedSafety'in source[z['line']-1]),'exact assertion caller source')
 if j['held']is not None:held(j['held'],pid,a[0]['hwnd']if a else None)
 if mode=='green':must(j['failed']is False,'green prefix cannot contain failure')
 if mode=='green' or not j['failed']:
  must(len(ss)==len(steps)and len(a)==len(cs)==len(ps)==2 and j['assertion']is None and j['siteLines']==[]and j['held']is not None and j['held']['finalIndex']is not None,'complete original causal prefix proof')
  h=j['held'];r=h['rows'][h['finalIndex']];must(r['coverage']['direction']=='Fit'and not r['peer']['offscreen'] and r['descendantMatches']==1 and r['ownedHwnd']==a[1]['hwnd'] and r['peer']['runtimeId']==a[1]['runtimeId'],'actual settled nonsecret refresh target')
  must(h['groups'],'actual stable group');g=h['groups'][-1]
  must(g['end']==h['finalIndex'] and 0<=g['start']<=g['stableStart']<=g['end'] and g['stableReads']==g['end']-g['stableStart']+1 and g['stableReads']>=4,'actual four stable reads')
  stable=h['rows'][g['stableStart']:g['end']+1];must(all(number(x['elapsedMilliseconds'])for x in stable) and stable[-1]['elapsedMilliseconds']-stable[0]['elapsedMilliseconds']>=150 and all(stable[i]['elapsedMilliseconds']<=stable[i+1]['elapsedMilliseconds']for i in range(len(stable)-1)),'actual bounded stable span')
  same=lambda x:{k:v for k,v in x.items()if k!='elapsedMilliseconds'}
  must(all(same(x)==same(r)for x in stable),'actual immutable stable nonsecret anchors')
 else:must(j['siteLines'] or j['assertion'],'actual first safe failed source predicate unavailable')
 return dict(failed=j['failed'],lastStep=ss[-1]['stage'],firstAssertion=j['assertion'],sourceSiteLines=j['siteLines'],actualSelectedChecks=len(cs),actualActionReceipts=len(a),actualPhaseReceipts=len(ps),heldGeometry=j['held']is not None)
def verify(root,mode,agg,source):
 case='typed-share-lifecycle-zh-compact';c=root/case
 matrix=read(root,'case-matrix.json');roster=list(agg.TRAFFIC)+list(agg.TYPED)+list(agg.load_roster(agg))
 must(matrix['schema']=='pr273-share-prefix-diagnostic-only-v1'and matrix['diagnosticOnly']is True and matrix['expected']==roster and len(roster)==60 and matrix['passed']==0 and [x['name']for x in matrix['entries']]==roster,'original full60 non-credit roster')
 must(all(x['status']==('diagnostic-prefix-complete' if mode=='green'else'unsafe-stop')if x['name']==case else x['status']=='not-run'for x in matrix['entries']),'exact sole prefix only')
 a=read(root,'diagnostic-admission.json');must(a==dict(schema='share-prefix-diagnostic-admission-v1',diagnosticOnly=True,productParent='a790886d8fbbfd458abc0fe3d32962f9ab22f968',ordinaryDllSha256='a2ab2d60cc996201b13be417269a631100e415f946836120353c0915aa93f232',target=case,requiredEntireFinalGate=60,ordinaryCorePreviouslyVerified=1596,noAcceptanceCredit=True),'exact admission')
 proc=read(c,'app-process-final.json');driver=read(root,case+'-driver.owned-process.json');pid=proc['ownedProcessId'];must(proc['mode']=='share-lifecycle'and proc['locale']=='zh'and integer(pid)and pid>0,'actual exact owned app')
 trace=c/'typed-refresh-native-trace.jsonl';must(trace.is_file()and not trace.is_symlink()and 0<trace.stat().st_size<=2*1024*1024,'bounded actual trace')
 events=[agg.parse(x)for x in trace.read_bytes().splitlines()]
 must(1<=len(events)<=64 and all(integer(x['tick'])and x['tick']>0 and x['operation']==0 for x in events)and all(events[i]['tick']<=events[i+1]['tick']for i in range(len(events)-1)),'actual trace ordering')
 must(not any(x['kind']in ('share-state-evidence-failed','forbidden-real-call')for x in events),'actual unexpected external action')
 rows=[x for x in events if x['kind']=='share-actual-state'];must(1<=len(rows)<=16 and all(closed(x['value'])and x['value']['requests']==x['value']['forbidden']==x['value']['traceFailures']==0 and x['value']['transport']['copies']==x['value']['transport']['receiveAttempts']==0 for x in rows),'no invite generation, copy, receive or real external action')
 j=read(c,'share-prefix-diagnostic.json');v=verify_journal(j,rows,pid,mode,source)
 if mode=='green':
  must(j['failed']is False and agg.jobproof(proc,driver)==pid,'actual normal contained drain')
  must(sum(x['kind']=='closed-http-handler'for x in events)==1 and events[-1]['kind']=='closed-http-handler','actual closed fixture HTTP handler trace')
  proof=read(c,'parent-case-proof.json');must(proof['case']==case and proof['normalDrainVerified']is True and proof['canonicalTraceMatched']is True and proof['canonicalTraceSHA256']==proof['sourceTraceSHA256']==hashfile(c/'typed-refresh-native-trace.jsonl'),'canonical owned trace')
  must((c/'case-exit.txt').read_text(encoding='utf-8-sig').startswith('DIAGNOSTIC PREFIX ONLY:'),'no full acceptance marker')
 else:must(proc['primaryFailure']is not None or proc['bodyCompleted']is not True or driver['actualExitCode']!=0,'actual prefix/cleanup red')
 return dict(schema='share-prefix-diagnostic-receipt-v1',diagnosticOnly=True,fullNativeCredit=0,requiredFullNativeCases=60,mode=mode,actualTraceSHA256=hashfile(c/'typed-refresh-native-trace.jsonl'),actualJournalSHA256=hashfile(c/'share-prefix-diagnostic.json'),actualOwnerPid=pid,scope=v)
def main():
 p=argparse.ArgumentParser();p.add_argument('--raw-root',type=pathlib.Path,required=True);p.add_argument('--mode',choices=['red','green'],required=True);a=p.parse_args()
 sp=importlib.util.spec_from_file_location('diagnostic_agg',P/'aggregate-native-raw.py');agg=importlib.util.module_from_spec(sp);sys.modules[sp.name]=agg;sp.loader.exec_module(agg)
 result=verify(a.raw_root,a.mode,agg,(P/'Test-TypedRefreshUiCase.ps1').read_text().splitlines());out=a.raw_root/'share-prefix-diagnostic-receipt.json'
 with out.open('x',encoding='utf-8')as f:json.dump(result,f,indent=2);f.write('\n')
 print(json.dumps(result,sort_keys=True))
if __name__=='__main__':main()
