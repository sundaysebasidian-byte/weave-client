#!/usr/bin/env python3
"""Exact direct ARM source/roster and APK producer, after the existing two real debug builds; no extra compilation or signing."""
import argparse,hashlib,importlib.util,json,os,re,zipfile
from pathlib import Path
P=Path(__file__).resolve().parent
def module(n,p):
 s=importlib.util.spec_from_file_location(n,p);m=importlib.util.module_from_spec(s);s.loader.exec_module(m);return m
C=module('checkout',P/'arm-managed-controller/checkout-provenance.py');B=module('build_helpers',P/'arm-managed-controller/build-full-harness.py');R=B.R
need=B.need;pin=B.pin
PHASES=['storage','routing','import','quality','vpn','h1','h4','picker']
COUNTS=dict(storage=180,routing=66,**{'import':3},quality=275,vpn=4,h1=1,h4=1,picker=2)
JAVA='app/src/androidTest/java/io/weave/client/qa/'
FILES=[JAVA+'ManagedArmDirectRoster.java',JAVA+'ManagedArmDirectGateTest.java',JAVA+'ExactPhaseJUnit.java','tools/make-managed-direct-roster.py','tools/android-arm-full-phase-roster.txt','tools/arm-managed-controller/derive-roster.py','tools/arm-managed-controller/checkout-provenance.py','app/src/main/AndroidManifest.xml','app/src/debug/AndroidManifest.xml','app/src/deviceTest/AndroidManifest.xml','app/src/androidTest/AndroidManifest.xml']
def render_roster(ro,digest):
 f=['package io.weave.client.qa;','/** Generated exact current 532 phase-qualified source methods; never a count-only gate. */','final class ManagedArmDirectRoster {',' static final String SHA="'+digest+'";',' static final String[] ORDER={'+','.join(json.dumps(x) for x in ro['order'])+'};',' static final String[][] METHODS={']
 for n in ro['order']:f+=['  {'+','.join(json.dumps(x) for x in ro['phases'][n]['explicit_methods'])+'},']
 f+=[' };',' static final String[][] ARGS={']
 for n in ro['order']:f+=['  {'+','.join(json.dumps(k+'='+v) for k,v in ro['phases'][n]['args'].items())+'},']
 f+=[' };',' static final String[] RAW={'+','.join(json.dumps(ro['phases'][n]['raw']) for n in ro['order'])+'};','}'];return ('\n'.join(f)+'\n').encode()
def source_roster(source,rows,head,tree):
 ro=R.derive(source,rows,head,tree,COUNTS);need(ro['all_exec_count']==532 and ro['distinct_count']==531 and ro['order']==PHASES and ro['prior_owner_keyboard_order_preserved'] and ro['cross_phase_duplicates']=={'io.weave.client.ui.LargeNodePickerIntegrationTest#narrowPrefixSurvivesAHealthReorderWithoutFlashingAnEmptyList':2},'exact current full roster')
 txt=''.join(p+'|'+n+'\n' for p in PHASES for n in ro['phases'][p]['explicit_methods']).encode('ascii');need((source/FILES[4]).read_bytes()==txt and (source/FILES[0]).read_bytes()==render_roster(ro,hashlib.sha256(txt).hexdigest()),'exact compiled Java phase roster and native phase-qualified text')
 by={r['path']:r for r in rows};fixed={}
 for f in FILES:
  b=(source/f).read_bytes();q=R.pin(b);need(by[f]['type']=='blob' and by[f]['sha']==q['git'] and by[f]['size']==q['bytes'],'exact official direct controller source '+f);fixed[f]=q
 return ro,fixed,hashlib.sha256(txt).hexdigest()
def validate_apks(apks,bt):
 need(len(apks)==4 and all(p.is_file() and not p.is_symlink() for p in apks),'four actual existing outputs')
 packages=['io.weave.client.next','io.weave.client.next.test','io.weave.client.next.acceptance','io.weave.client.next.acceptance.test'];aapt=bt/'aapt2';align=bt/'zipalign';signer=bt/'lib/apksigner.jar'
 if not signer.is_file():signer=bt/'apksigner.jar' # exact local official toolkit layout, standard CI uses lib/
 rows=[B.apk_info(p,aapt,signer,align,expected) for p,expected in zip(apks,packages)];need(len({x['certificate'] for x in rows})==1 and len({x['sha256'] for x in rows})==4 and rows[0]['version']==rows[2]['version']==206,'exact debug package/version/cert')
 for i in (0,2):
  with zipfile.ZipFile(apks[i]) as z:
   names=z.namelist();need(len(names)==len(set(names)) and z.testzip() is None,'actual debug APK CRC')
   libs=[n for n in names if n.startswith('lib/') and n.endswith('.so')];need(len(libs)==5 and all(re.fullmatch(r'lib/arm64-v8a/[^/]+\.so',n) for n in libs),'five actual ARM64 debug libraries')
   rows[i]['elf']={}
   for n in libs:
    with z.open(n) as f:
     h=f.read(20);need(h[:6]==b'\x7fELF\x02\x01' and int.from_bytes(h[18:20],'little')==183,'actual AArch64 ELF');v=hashlib.sha256(h)
     while q:=f.read(1<<20):v.update(q)
    rows[i]['elf'][n]=v.hexdigest()
 need(rows[0]['elf']==rows[2]['elf'],'same actual managed ordinary/picker native libraries')
 return rows
def main():
 a=argparse.ArgumentParser();a.add_argument('--source',type=Path,required=True);a.add_argument('--head',required=True);a.add_argument('--apk',type=Path,action='append',required=True);a.add_argument('--out',type=Path,required=True);x=a.parse_args();checkout,tree,parents=C.verify_checkout(x.source,x.head,os.environ);rows=B.tree(x.source);ro,fixed,roster_sha=source_roster(x.source,rows,x.head,tree)
 apks=validate_apks(x.apk,Path(os.environ['ANDROID_HOME'])/'build-tools/36.0.0')
 x.out.mkdir(mode=0o700);p=x.out/'roster.json';p.write_text(json.dumps(ro,indent=2)+'\n');r={'schema':'weave-managed-direct-source-v1','head':x.head,'base':parents[0],'checkout':checkout,'tree':tree,'run':int(os.environ['GITHUB_RUN_ID']),'attempt':1,'phase_counts':COUNTS,'roster_sha256':roster_sha,'roster':pin(p),'fixed_sources':fixed,'apks':apks,'actual_native':False,'production_key_accessed':False};(x.out/'direct-source.json').write_text(json.dumps(r,sort_keys=True)+'\n');need(set(q.name for q in x.out.iterdir())=={'roster.json','direct-source.json'},'exact direct producer output roster');print(json.dumps({'actual_native':False,'source_tree':tree,'case_count':532,'ordinary_picker_exact':True,'no_extra_compile_sign':True},sort_keys=True))
if __name__=='__main__':main()
