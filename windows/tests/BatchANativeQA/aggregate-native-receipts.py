#!/usr/bin/env python3
"""Aggregate actual owned-window overlay evidence only; fail on any missing control."""
from pathlib import Path
from decimal import Decimal
import argparse,hashlib,json
ROOT=Path(__file__).resolve().parent
E=json.loads((ROOT/'fixture-expected.json').read_text());Q=E['lazy']
A_TREE='f2927a7bf978d964018e98956de0872372285419'
def require(ok,message):
 if not ok:raise ValueError(message)
def read(path):
 require(path.is_file(),f'missing {path.name}')
 return json.loads(path.read_text(encoding='utf-8-sig'))
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def requests(value,op):return [r for r in value['requests'] if r['Op']==op]
def state(s):return s['value']
def case(out,kind,mode,locale):
 p=out/f'{kind}-{mode}-{locale}'
 require((p/'case-exit.txt').is_file(),'missing actual owned process exit '+p.name)
 require((p/'case-exit.txt').read_text(encoding='utf-8-sig').startswith('PASS:'),'actual case exit failed')
 driver=read(out/(p.name+'-driver.owned-process.json'))
 require(driver['started'] is True and driver['timedOut'] is False and driver['treeKillRequested'] is False
         and driver['driverDrained'] is True and driver['actualExitCode']==0 and driver['stdoutComplete'] is True
         and driver['stderrComplete'] is True,'owned driver receipt incomplete '+p.name)
 preserved=read(p/'parent-trace-preservation.json')
 trace=p/'native-trace.jsonl'
 require(preserved['sourcePresent'] is True and preserved['preserved'] is True and preserved['file']==trace.name
         and preserved['bytes']==trace.stat().st_size and preserved['sha256']==sha(trace),'parent exact trace verification failed '+p.name)
 traces=[json.loads(line) for line in trace.read_text().splitlines() if line.strip()]
 require(traces and [x['seq'] for x in traces]==list(range(1,len(traces)+1)),'incomplete trace '+p.name)
 require(all(x['mode']==mode and x['locale']==locale for x in traces),'wrong case/language '+p.name)
 return p,traces
def stage(p,n,kind=None):
 s=read(p/(n+'.json'))
 if kind:require(s['kind']==kind,'wrong native event '+n)
 return s
def authentic_stage(p,trace,n,kind=None):
 s=stage(p,n,kind)
 require(s in trace,'stage not raw trace record '+n)
 return s
def lazy_state(s):
 v=state(s)
 return {'visibleIds':v['visibleIds'],'cumulativeFactoryViews':v['newViews'],'cumulativeElements':v['newElements'],'selectedId':v.get('selected')}
def closed(p,trace):
 e=authentic_stage(p,trace,'panel-closed','panel-closed')
 require(not requests(state(e),'unexpected'),'unexpected synthetic controller operand '+p.name)
 return state(e)
def uiapeers(p,groups):
 proof=read(p/'app-peer-shares.json');a=proof['actualBars']
 require(len(proof['actualVisibleRows'])==len(groups),'not all actual app rows realized '+p.name)
 bars=[b for g in groups for b in g['bars']]
 require(len(a)==len(bars),'actual UIA peer bar counts differ '+p.name)
 for b in bars:
  require(any(x['name']==b['name'] and x['value'] is not None and Decimal(str(x['value']))==Decimal(str(b['value'])) and not x['offscreen'] for x in a),'actual realized UIA share absent '+p.name)
 return a
def main(out,ordinary_sha,qa_head):
 pins=read(out/'qa-build-pins.json');candidate=pins['candidate'];base=pins['baseline']
 require(ordinary_sha!=candidate['dll']!=base['dll'] and base['dll']!=ordinary_sha,'ordinary/candidate/baseline binaries not distinct')
 require(base['patch']==sha(ROOT/'baseline-inspector-overlay.patch') and candidate['patch']==sha(ROOT/'candidate-inspector-overlay.patch'),'overlay source mismatch')
 apps=[];all_cases=[];request_evidence={}
 # Old baseline actual misleading bar, not fabricated structural inference.
 bp,bt=case(out,'baseline','apps-zero','en');all_cases.append(bp)
 before=state(authentic_stage(bp,bt,'app-render','apps-render'))
 require(before['observedDownload']==before['observedUpload']==0,'baseline fixture not all zero')
 require(len(before['groups'])==2 and all(len(g['bars'])==1 and g['bars'][0]['value']==0 for g in before['groups']),'baseline false percent not reproduced')
 baseline_bar_count=len(uiapeers(bp,before['groups']));request_evidence[bp.name]=closed(bp,bt)['requests']
 for scenario in ('apps-zero','apps-positive-zero','apps-25-75'):
  for locale in ('en','zh'):
   p,t=case(out,'candidate',scenario,locale);all_cases.append(p)
   v=state(authentic_stage(p,t,'app-render','apps-render'))
   uiapeers(p,v['groups']);request_evidence[p.name]=closed(p,t)['requests']
   require(not requests({'requests':request_evidence[p.name]},'DELETE connection'),'app share case unexpectedly closed connection')
   apps.append({'scenario':scenario,'locale':locale,**v})
 p,t=case(out,'baseline','baseline-lazy','en');all_cases.append(p)
 started=next(x for x in t if x['kind']=='read-start' and x['generation']==1)
 gate=next(x for x in t if x['kind']=='release-first-read')
 b=authentic_stage(p,t,'initial-ten','idle')
 require(started['value']['held'] and started['seq']<gate['seq']<b['seq'],'baseline filter-before-read gate absent')
 lazy={'baselineTen':lazy_state(b)}
 request_evidence[p.name]=closed(p,t)['requests']
 p,t=case(out,'candidate','candidate-lazy','en');all_cases.append(p)
 initial=authentic_stage(p,t,'initial-ten','idle')
 held=next(x for x in t if x['kind']=='read-start' and x['generation']==1)
 released=next(x for x in t if x['kind']=='release-first-read')
 require(held['value']['held'] and held['seq']<released['seq']<initial['seq'],'fresh filter-before-read gate absent')
 keymap={'candidateTen':'selected-ten','candidateRevealAll':'candidateRevealAll','candidateQuarter':'candidateQuarter','candidateHideAll':'candidateHideAll','candidateTenAgain':'candidateTenAgain','candidateTcp':'candidateTcp','candidateTenTcp':'candidateTenTcp'}
 for key,n in keymap.items():lazy[key]=lazy_state(authentic_stage(p,t,n))
 # Stable exact sorting with missing row counter at end, no extra materialization.
 def order(kind):
  rows=Q['rows']
  def key(r):
   d=r['download'] if r['counterMask']&1 else None;u=r['upload'] if r['counterMask']&2 else None
   k={'total':d+u if d is not None and u is not None else None,'download':d,'upload':u}[kind]
   return (k is not None,k or 0)
  return [r['id'] for r in sorted(rows,key=key,reverse=True)]
 for k in ('total','download','upload'):
  v=state(authentic_stage(p,t,'sort-'+k,'sort'))
  require(v['visibleIds']==order(k) and v['newViews']==100 and v['newElements']==400,'actual ordering/factory reuse mismatch '+k)
 v=state(authentic_stage(p,t,'sort-default','sort'))
 require(v['visibleIds']==Q['all'] and v['newViews']==100 and v['newElements']==400,'default order/factory reuse mismatch')
 before=state(authentic_stage(p,t,'before-refresh','selection'))
 lazy['GETsDuringLocalFilters']=len(requests(before,'GET connections'))-len(requests(state(initial),'GET connections'))
 lazy['DELETEsDuringLocalFilters']=[x['SyntheticId'] for x in requests(before,'DELETE connection')]
 for n,k,name in [('candidateTcp','tcp','TCP'),('udp-filter','udp','UDP'),('unknown-filter','unknown','Unknown protocol'),('all-protocol','all','All')]:
  observed=authentic_stage(p,t,n,'filter')
  v=state(observed);require(v['visibleIds']==Q[k],'actual protocol projection '+k)
  peer=read(p/(n+'.protocol-peer.json'))
  require(peer['selectorId']=='ConnectionInspectorProtocol' and peer['name']==name
          and peer['type']=='ControlType.ListItem' and peer['owned'] is True and peer['enabled'] is True
          and peer['offscreen'] is False and peer['selectionPattern'] is True and peer['selected'] is True
          and peer['eventSeq']==observed['seq'],'actual selected owned protocol ListItem proof missing '+k)
 fresh=state(authentic_stage(p,t,'fresh-refresh','idle'))
 require(not fresh['currentNull'] and fresh['selected']==Q['selected'] and fresh['newViews']==100 and fresh['newElements']==400,'fresh same-in-view refresh incorrect')
 lazy['freshRefreshOldViewReferences']=fresh['oldFactoryRefs']+fresh['oldVisibleRefs']
 ended=state(authentic_stage(p,t,'explicit-close','idle'))
 require(len(ended['visibleIds'])==99 and Q['selected'] not in ended['visibleIds'],'fake explicit close did not remove target')
 request_evidence[p.name]=closed(p,t)['requests']
 lazy['validExplicitCloseIds']=[x['SyntheticId'] for x in requests({'requests':request_evidence[p.name]},'DELETE connection')]
 p,t=case(out,'candidate','epoch','en');all_cases.append(p)
 st=authentic_stage(p,t,'held','read-start')
 away=next(x for x in t if x['kind']=='tab-away');back=next(x for x in t if x['kind']=='tab-back-release')
 rv=authentic_stage(p,t,'epoch-returned','idle')
 require(st['value']['held'] and st['seq']<away['seq']<back['seq']<rv['seq'],'actual delayed tab excursion missing')
 lazy['lateTabExcursionRestoredId']=state(rv).get('selected')
 request_evidence[p.name]=closed(p,t)['requests']
 require(len(requests({'requests':request_evidence[p.name]},'GET connections'))==2 and not requests({'requests':request_evidence[p.name]},'DELETE connection'),'epoch read count/DELETE unexpected')
 p,t=case(out,'candidate','cancel','en');all_cases.append(p)
 st=authentic_stage(p,t,'held','read-start');closing=authentic_stage(p,t,'panel-closing','panel-closing')
 signal=authentic_stage(p,t,'panel-cancelled','panel-cancelled')
 cancel=authentic_stage(p,t,'cancelled','read-cancelled');panel_closed=authentic_stage(p,t,'panel-closed','panel-closed')
 require(st['value']['held'] and st['generation']==closing['generation']==signal['generation']==cancel['generation']==panel_closed['generation']==2
         and st['seq']<closing['seq']<cancel['seq']<panel_closed['seq'] and st['seq']<closing['seq']<signal['seq']<panel_closed['seq']
         and cancel['value']['callerTokenCancelled'] is True and signal['value']['callerTokenCancelled'] is True
         and closing['value']['callerTokenCancelled'] is False and closing['value']['readPending'] is True,
         'actual dialog Closing and caller token cancellation before drain not proven')
 start=state(st);before=state(closing);after=state(signal)
 ticks=start['startTicks'];frequency=start['frequency']
 # Actual monotonic start is before controller invocation, so <3s after
 # life.Cancel() returns excludes its independent 4s deadline, even if UI catch queued.
 require(start['readTimingGeneration']==before['readTimingGeneration']==after['readTimingGeneration']==2
         and ticks==before['startTicks']==after['startTicks'] and frequency==before['frequency']==after['frequency']
         and frequency>0 and ticks>0 and ticks<=before['nowTicks']<=after['nowTicks']
         and (after['nowTicks']-ticks)*1000<3000*frequency,
         'caller cancellation completion not strictly before independent deadline')
 require(len([x for x in t if x['generation']==2 and x['kind']=='read-cancelled'])==1,'ambiguous cancellation trace')
 request_evidence[p.name]=closed(p,t)['requests']
 require(not requests({'requests':request_evidence[p.name]},'DELETE connection'),'cancel emitted DELETE')
 require(not any(x['generation']==2 and x['kind'] in ('read-returned','idle') for x in t),'cancelled read published late')
 require(not any(x['kind']=='drain-observed' and x['value'].get('type')=='TimeoutException' for x in t),'cancel drain timed out')
 faults={}
 for mode,typ,locale in [('fault-invalid','InvalidOperationException','en'),('fault-com','COMException','zh')]:
  p,t=case(out,'candidate',mode,locale);all_cases.append(p)
  selected=authentic_stage(p,t,'selected-ten','selection')
  before=authentic_stage(p,t,'before-fault','before-fault')
  caught=next(x for x in t if x['kind']=='fault-caught')
  drained=authentic_stage(p,t,'fault-cleared','fault-cleared')
  fresh=authentic_stage(p,t,'recovered','idle')
  require(selected['seq']<before['seq']<caught['seq']<drained['seq']<fresh['seq'] and caught['value']['type']==typ,'native caught fault type/ordering not actual '+typ)
  b,f,n=state(before),state(drained),state(fresh)
  require(Q['insertBeforeFault'] in b['visibleIds'] and b['inserted'] and b['passed'],'actual row11 not inserted before fault')
  request_evidence[p.name]=closed(p,t)['requests']
  faults[typ]={'selectedBeforeFault':state(selected)['selected'],'insertedBeforeFault':next(x for x in b['visibleIds'] if x==Q['insertBeforeFault']),
             'faultAtId':b['faultAt'],'actualVisibleCountAtFault':b['actualVisibleCount'],'oldSelectionAtFault':b['selected'],
             'afterCurrentNull':f['currentNull'],'afterCacheCount':f['cached'],'afterOrderedCount':f['ordered'],'afterVisibleCount':len(f['visibleIds']),
             'afterSelectedId':f.get('selected'),'afterCloseEnabled':f['canClose'],'DELETEIds':[x['SyntheticId'] for x in requests({'requests':request_evidence[p.name]},'DELETE connection')],
             'afterLocalFilterCloseEnabled':read(p/'after-local-filter.json')['afterLocalFilterCloseEnabled'],'locale':locale,'statusText':f['text'],
             'refreshVisibleIds':n['visibleIds'],'refreshSelectedId':n.get('selected'),'refreshNewViews':n['newViews'],'refreshOldViewReferences':n['oldFactoryRefs']+n['oldVisibleRefs'],'refreshCurrentPresent':not n['currentNull']}
 # All records below are copied or derived from actual raw scoped evidence.
 req=out/'synthetic-controller-requests.json';req.write_text(json.dumps(request_evidence,indent=2)+'\n')
 artifact_list=[]
 def artifact(p,kind):
  require(p.is_file() and p.stat().st_size>0,'missing actual artifact '+p.name)
  artifact_list.append({'path':p.relative_to(out).as_posix(),'kind':kind,'bytes':p.stat().st_size,'sha256':sha(p)})
 ordinary_trx=out/'ordinary-core-tests.trx';artifact(ordinary_trx,'ordinary-core-trx');artifact(req,'synthetic-controller-requests')
 # Exact authenticated staging receipts accompany native evidence; the parent
 # fail-closed guard has already verified raw hash, size and expected absence.
 stage_pins=out/'source-pins.jsonl';policy_file=out/'git-stage-policy.json'
 policy=read(policy_file)
 require(policy=={'coreAutocrlf':False,'coreEol':'lf','coreSafeCrlf':False,'applyWhitespace':'nowarn','isolatedEmptyAttributes':True,'globalConfigChanged':False},'raw patch process policy mismatch')
 raw_pins=[json.loads(line) for line in stage_pins.read_text(encoding='utf-8-sig').splitlines() if line.strip()]
 stages=['baseline-archive-candidate','baseline-reversed','baseline-restored-candidate','baseline-reversed-again',
         'baseline-overlay-applied','baseline-overlay-reversed','baseline-overlay-reapplied','baseline-overlay-post-build',
         'candidate-archive-candidate','candidate-overlay-applied','candidate-overlay-reversed','candidate-overlay-reapplied','candidate-overlay-post-build']
 require(len(raw_pins)==5+5*len(stages) and all(r['matched'] is True for r in raw_pins),'missing or failed exact raw source pins')
 require(sum(r['stage']=='qa-input' for r in raw_pins)==5 and all(sum(r['stage']==stage for r in raw_pins)==5 for stage in stages),'incomplete stage pin sequence')
 input_pins={'A-product-reverse-for-baseline.patch': ('d8bb22a0e4ebb87451e3f55d13b75d12b318bd6c19e38be71d982bfbab668fd0', 16838), 'baseline-inspector-overlay.patch': ('550827fdd954cc9919226b78261948113b8f273257a59e34f49090aa1fc73d68', 14387), 'candidate-inspector-overlay.patch': ('6a5c4d843a256cd88a0e6f3ead8727d742dac894a816d70780b426144a592817', 14591), 'BatchAQaProbe.cs': ('150121cc08fbc86559a0dc9591ac622ef38a46a0e760d69c11ffbb06c667196a', 11300), 'BatchAControllerFixture.cs': ('60e96ba443d21368108d004d844e17b88c973b647aa2c6776d9961ba8eed8420', 6288)}
 source_pins={'MainWindow.Connections.cs': {'candidate': ('db63eff50a49bc7880e9cf612b2efc6edf1ef85b1870f093e1ef574baab20bae', 27963), 'baseline': ('20d85cd488ba654bb347e8bb8404a9172626d9866f23b60a0693a63f41cfbd16', 26492)}, 'AppTrafficObservation.cs': {'candidate': ('b41b5f15c0b4a1e8fd12dc39d4cf22358ba0a960fe1867b9afb0c1cc1488b6a0', 4920), 'baseline': ('5aa9748635756490c75506a93fb544f80dfd51a6332ac660ba930bbe1d028443', 4679)}, 'OrderedFilter.cs': {'candidate': ('97c939b3b2aac2af41b972623e42de0607743a4a35a3c49e9b1854d992d524ec', 2124), 'baseline': ('07f00f8d0b46fc3839257a6be91b973120bf24cc61816dffb0cb94d9f8e2bbfb', 1156)}, 'LazyOrderedFilterTests.cs': {'candidate': ('d6053ee361633456a17efb5aab9d4e9fe78f299fcd139e46c867f8e5c709e3f9', 4737), 'baseline': None}, 'ObservedAppShareTests.cs': {'candidate': ('2b05e96e0556c6011c9fee5aa7c48329cd97ca22d8ed6ee42ab969d06e52476e', 2074), 'baseline': None}}
 inspector_pins={'baseline': ('c7538da24fdd6ab9d7a9b751a9d58a683c94c747353b69bdd4d184abe06a3fe5', 28623), 'candidate': ('afff565c3a77699a17815ed9c81428721e4780332e6ca15e1f73f9e2f1793343', 30187)}
 for stage in ['qa-input',*stages]:
  records=[r for r in raw_pins if r['stage']==stage]
  require(len(records)==len({r['file'] for r in records})==5,'duplicate or missing source leaf at '+stage)
  if stage=='qa-input':expected=input_pins
  else:
   mode='candidate' if stage.startswith('candidate-') or stage.endswith('-candidate') else 'baseline'
   expected={name:values[mode] for name,values in source_pins.items()}
   if stage.endswith(('-overlay-applied','-overlay-reapplied','-overlay-post-build')):
    expected['MainWindow.Connections.cs']=inspector_pins[mode]
  require({r['file'] for r in records}==set(expected),'wrong source leaves at '+stage)
  for r in records:
   pin=expected[r['file']]
   if pin is None:
    require(r.get('expectedAbsent') is True and r['exists'] is False,'unexpected candidate test in baseline')
   else:
    require(r['exists'] is True and (r['actualSha256'],r['actualBytes'])==pin
            and (r['expectedSha256'],r['expectedBytes'])==pin,'raw stage exact hash/size mismatch '+stage)
 artifact(stage_pins,'native-qa-trace');artifact(policy_file,'native-qa-trace')
 for p in all_cases:
  artifact(out/(p.name+'-driver.owned-process.json'),'native-qa-trace')
  for a in sorted(p.iterdir()):
   if a.suffix=='.png':artifact(a,'native-screenshot')
   elif a.name.endswith('.uia.json') or a.name=='app-peer-shares.json':artifact(a,'native-uia')
   elif a.name.endswith('.json') or a.name.endswith('.jsonl') or a.name=='case-exit.txt':artifact(a,'native-qa-trace')
 require(len(all_cases)==13,'incomplete exact case count')
 receipt={'schema':'weave-batch-a-native-receipt-v1','evidenceMode':'native-windows','sourceTree':A_TREE,'qaBranchHead':qa_head,
          'ordinaryBinarySha256':ordinary_sha,'qaBinarySha256':candidate['dll'],'qaOverlaySha256':candidate['patch'],'rawTrxSha256':sha(ordinary_trx),
          'rawArtifacts':artifact_list,'controls':{'apps':apps,'lazy':lazy,'faults':faults},
          'additionalActualChecks':{'baselineZeroBarCount':baseline_bar_count,
             'sorting':'exact source-math order compared with raw actual views; no additional factories',
             'cancel':'actual held read: Closing with uncancelled pending caller, life.Cancel completion <3s since pre-controller monotonic start, caller-token cancellation and wrapper drain; no late idle/returned or DELETE','baselineAndCandidateBuildPins':pins}}
 (out/'native-receipt.json').write_text(json.dumps(receipt,ensure_ascii=False,indent=2)+'\n')
 print('Actual raw case aggregation completed; verify receipt and independent native review still required.')
if __name__=='__main__':
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('out',type=Path);p.add_argument('ordinary_sha');p.add_argument('qa_head');a=p.parse_args();main(a.out.resolve(),a.ordinary_sha,a.qa_head)
