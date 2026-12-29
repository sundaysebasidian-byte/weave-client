#!/usr/bin/env python3
"""Read exact source pinned roster; fail closed on omitted/replaced/unknown methods."""
import argparse, collections, hashlib,json,re
from pathlib import Path
P=Path(__file__).resolve().parent
TEST=re.compile(r'[A-Za-z0-9_.$]+#[A-Za-z0-9_$]+');SELECTOR=re.compile(r'[A-Za-z0-9_.$]+(?:#[A-Za-z0-9_$]+)?')
def need(ok,m):
 if not ok:raise ValueError(m)
def git(b): return hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()
def pin(b):return {'git':git(b),'bytes':len(b),'sha256':hashlib.sha256(b).hexdigest()}
def unique(rows):
 d={}
 for k,v in rows:need(k not in d,'duplicate key');d[k]=v
 return d
def load(p):return json.loads(p.read_bytes(),object_pairs_hook=unique)
def derive(source,pinrows,head,tree,expected_counts):
 pins={x['path']:x for x in pinrows};need(len(pins)==len(pinrows),'duplicate leaf')
 checked={}
 def read(n):
  r=pins.get(n);need(r is not None and r['type']=='blob','source leaf missing '+n);p=source/n;need(p.is_file() and not p.is_symlink(),'source file missing/alias '+n);b=p.read_bytes();q=pin(b);need((q['git'],q['bytes'])==(r['sha'],r['size']),'source leaf drift '+n);checked[n]=q;return b.decode('utf8')
 script=read('tools/test-android-storage.sh');picker=read('tools/test-android-backup-picker.sh');read('tools/read-android-b197-benchmarks.py');read('tools/wait-android-ready.py');read('tools/verify-android-test-code.py');read('tools/verify-android-storage-roster.py');read('tools/android-storage-test-roster.txt')
 def selectors(key):
  start=re.findall(r'^'+key+r'=(.*)$',script,re.M);need(len(start)==1,'exact base selector '+key)
  allrows=start+re.findall(r'^'+key+r'\+=,(.*)$',script,re.M);out=[x for row in allrows for x in row.split(',')];need(len(out)==len(set(out)) and all(SELECTOR.fullmatch(x) for x in out),'selector shape '+key);return out
 q=re.findall(r'(?ms)^quality_cases=\(\n(.*?)\n\)$',script);need(len(q)==1,'quality selector');quality=[x.strip().strip("'") for x in q[0].splitlines()];need(all(TEST.fullmatch(x) for x in quality),'quality method shape')
 prefix=re.findall(r'^prefix=([A-Za-z0-9_.$]+)$',picker,re.M);need(len(prefix)==1,'picker class')
 picker_sel=[]
 for k in ('a','b'):
  m=re.findall(r'^'+k+r'=([A-Za-z0-9_$]+)$',picker,re.M);need(len(m)==1,'picker method');picker_sel.append(prefix[0]+'#'+m[0])
 imports=re.findall(r'am instrument -w -r -e class (io\.weave\.client\.subscription\.ExternalImportDispatchTest)\s*\\',script);need(len(imports)==1,'exact import selector')
 h='io.weave.client.core.vpn.Android197NativeBenchmarkTest#';h1=h+'isolatedRankingOneFreshProcess';h4=h+'isolatedRankingFourFreshProcess'
 selected={'storage':selectors('classes'),'routing':selectors('routing_classes'),'import':imports,'quality':quality,'vpn':selectors('vpn_classes'),'h1':[h1],'h4':[h4],'picker':picker_sel}
 classpins={};classes={}
 def methods(cls):
  if cls not in classes:
   name='app/src/androidTest/java/'+cls.replace('.','/')+'.kt';s=read(name);ann=re.findall(r'^[ \t]*@(?:org\.junit\.)?Test\b',s,re.M);m=re.findall(r'^[ \t]*@(?:org\.junit\.)?Test(?:\([^\n]*\))?[ \t\r\n]+(?:public[ \t]+)?fun[ \t]+([A-Za-z0-9_$]+)[ \t]*\(',s,re.M)
   need(s.count('class '+cls.rsplit('.',1)[-1])>=1 and len(ann)==len(m)>0 and len(set(m))==len(m),'unsupported/missing source test '+cls);need(not re.search(r'^[ \t]*@(?:org\.junit\.)?Ignore\b',s,re.M),'ignored source test '+cls);classes[cls]=m;classpins[cls]={'path':name,**checked[name]}
  return classes[cls]
 phases={};flatten=[]
 for phase,sel in selected.items():
  need(len(sel)==len(set(sel)),'duplicate selectors '+phase); names=[]
  for x in sel:
   cls,sep,method=x.partition('#');m=methods(cls);need(not sep or method in m,'unknown explicit method '+x);names.extend(cls+'#'+a for a in ([method] if sep else m))
  need(len(names)==len(set(names))==expected_counts[phase],'phase count/duplicate '+phase+' '+str(len(names))); flatten.extend(names)
  args={'storage':{'weaveIsolatedEmulator':'1'},'routing':{'isolatedRoutingTest':'true'},'import':{},'quality':{'isolatedLocalHistoryTest':'true','captureUi':'true','weaveQaRun':'managedarmfull'},'vpn':{'isolatedVpnTest':'true'},'h1':{},'h4':{},'picker':{'weaveDedicatedBackupSerial':'ACTUAL_GUEST_SERIAL'}}[phase]
  # Existing host timing envelope was previously used for hosted native lanes.
  if phase in ('storage','routing','quality','vpn'):args['weaveHostedSlowTiming']='1'
  phases[phase]={'selector':sel,'explicit_methods':names,'count':len(names),'args':args,'component':'io.weave.client.next'+('.acceptance' if phase=='picker' else '')+'.test/androidx.test.runner.AndroidJUnitRunner','raw':{'storage':'instrumentation.txt','routing':'routing-instrumentation.txt','import':'import-dispatch-instrumentation.txt','quality':'quality-regressions.txt','vpn':'vpn-instrumentation.txt','h1':'isolated-rank-H-1-instrumentation.txt','h4':'isolated-rank-H-4-instrumentation.txt','picker':'backup-picker.txt'}[phase]}
 old_names=read('tools/android-storage-test-roster.txt').splitlines();need(len(old_names)==len(set(old_names))>=177 and set(old_names)<=set(phases['storage']['explicit_methods']),'historical pinned storage roster not strict subset')
 duplicates={k:v for k,v in collections.Counter(flatten).items() if v>1}
 return {'schema':'weave-arm-managed-full-source-roster-v1','source_head':head,'source_tree':tree,'leaf_count':len(pins),'phases':phases,'order':['storage','routing','import','quality','vpn','h1','h4','picker'],'all_exec_count':len(flatten),'distinct_count':len(set(flatten)),'cross_phase_duplicates':duplicates,'source_selected_classes':len(classpins),'class_pins':classpins,'all_source_pins':checked,'storage_prior_missing_exact':sorted(set(phases['storage']['explicit_methods'])-set(old_names)),'prior_owner_keyboard_order_preserved':quality.index('io.weave.client.ui.MeasureUiTest#onlyAnEmptyTargetTakesTheKeyboardWhenParametersOpen')==quality.index('io.weave.client.ui.MeasureUiTest#certificateProblemsAreNamed')+1,'actual_native':False}
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--source',type=Path,required=True);p.add_argument('--leaf-pins',type=Path,required=True);p.add_argument('--head',required=True);p.add_argument('--tree',required=True);p.add_argument('--out',type=Path,required=True);a=p.parse_args()
 x=derive(a.source,load(a.leaf_pins),a.head,a.tree,dict(storage=180,routing=65,**{'import':3},quality=270,vpn=4,h1=1,h4=1,picker=2));need(x['prior_owner_keyboard_order_preserved'],'owner keyboard order changed');a.out.write_text(json.dumps(x,indent=2)+'\n');print({k:v for k,v in x.items() if k not in ('phases','class_pins','all_source_pins')})
