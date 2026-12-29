#!/usr/bin/env python3
"""GitHub Linux build-time synthetic wrapper. No signing key except a new synthetic per-run key."""
import argparse,hashlib,importlib.util,json,os,re,secrets,subprocess,zipfile
from pathlib import Path
P=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('roster',P/'derive-roster.py');R=importlib.util.module_from_spec(spec);spec.loader.exec_module(R)
PACKAGES=['io.weave.client.next','io.weave.client.next.test','io.weave.client.next.acceptance','io.weave.client.next.acceptance.test']
PROD='db8942893e99bc290f7853685542876b62b0d8aca967db6aa1c40071d283320e'
TOOL_SHA={'android.jar':'bf1b4387cc7ca94fc6ef684f040d9d16fbf16248e181819f020736ea2053f177','ecj-3.42.0.jar':'29f6d3918ee02db4400c103bc25dd90a22491c3a395867d9393070cb96a7dd29','d8.jar':'4097ff9c46c185c6e7214da7fe9b1befb5adeea5cc9ca349270e0249904f9240'}
def need(x,m):
 if not x:raise ValueError(m)
def sha(p):
 with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def pin(p):return {'bytes':p.stat().st_size,'sha256':sha(p)}
def run(args,cwd=None,env=None):
 q=subprocess.run(list(map(str,args)),cwd=cwd,env=env,capture_output=True,timeout=180);need(q.returncode==0,'fixed command failed: '+str(args[0]));return q.stdout.decode(errors='strict')+q.stderr.decode(errors='strict')
def tree(source):
 raw=run(['git','ls-tree','-r','-l','-z','HEAD'],source);rows=[]
 for line in raw.rstrip('\0').split('\0'):
  m=re.fullmatch(r'(100644|100755|120000) blob ([0-9a-f]{40}) +([0-9]+)\t([^\x00]+)',line);need(m,'unsupported source leaf');rows.append({'mode':m[1],'type':'blob','sha':m[2],'size':int(m[3]),'path':m[4]})
 return rows
def check_roster(current,minimum):
 need(current['order']==minimum['order'] and current['prior_owner_keyboard_order_preserved'],'phase order/current owner selector');need(current['all_exec_count']<=minimum['all_exec_count']+80,'bounded additional cases')
 for k,q in minimum['phases'].items():
  v=current['phases'][k];need(set(q['explicit_methods'])<=set(v['explicit_methods']) and q['args']==v['args'] and q['component']==v['component'],'historical scope lost '+k)
 return True
def java_literals(roster,bound):
 def jt(v):return json.dumps(v,ensure_ascii=True)
 def arr(xs):return 'new String[]{'+','.join(jt(x) for x in xs)+'}'
 l=['package io.weave.qa.coverage.test;','final class PinnedInputs {']
 for k,v in [('SOURCE_TREE',bound['tree']),('SOURCE_HEAD',bound['head']),('CI_RUN',bound['run']),('DEBUG_CERT',bound['debug_cert']),('ROSTER_SHA',bound['rosterSha'])]:l.append('static final String '+k+'='+jt(v)+';')
 l+=['static final String[] APKS='+arr([x['sha256'] for x in bound['apks']])+';','static final long[] VERSION_CODES={'+','.join(str(x['version'])+'L' for x in bound['apks'])+'};','static final String[] ORDER='+arr(roster['order'])+';','static final int TOTAL='+str(roster['all_exec_count'])+';']
 for key,kind in [('SELECTORS','selector'),('METHODS','explicit_methods'),('ARGS','args')]:
  l+=['static final String[][] '+key+'={']
  for name in roster['order']:
   vals=roster['phases'][name][kind];l.append(arr([k+'='+v for k,v in vals.items()] if kind=='args' else vals)+',')
  l+=['};']
 l+=['static final String[] RAW='+arr([roster['phases'][x]['raw'] for x in roster['order']])+';','static final String[] COMPONENTS='+arr([roster['phases'][x]['component'] for x in roster['order']])+';','}'];return '\n'.join(l)+'\n'
def apk_info(p,aapt,signer,align,expect):
 e=os.environ|{'LD_LIBRARY_PATH':str(aapt.parent/'lib64')}; b=run([aapt,'dump','badging',p],env=e);m=re.search(r"^package: name='([^']+)' versionCode='([0-9]*)'",b,re.M);need(m and m[1]==expect and 'application-debuggable' in b and (bool(m[2]) or expect in ('io.weave.client.next.test','io.weave.client.next.acceptance.test')),'exact debug package')
 wrapper=expect.startswith('io.weave.qa.coverage.'); c=run(['java','-jar',signer,'verify','--min-sdk-version','36' if wrapper else '26','--verbose','--print-certs',p]);cert=re.findall(r'^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-f]{64})$',c,re.M);need(len(cert)==1 and cert[0]!=PROD and (('Verified using v3 scheme (APK Signature Scheme v3): true' if wrapper else 'Verified using v2 scheme (APK Signature Scheme v2): true') in c),'debug cert and schemes')
 run([align,'-c','-P','16','-v','4',p],env=e);return {'package':expect,'version':(int(m[2]) if m[2] else 0),**pin(p),'certificate':cert[0]}
def main():
 a=argparse.ArgumentParser();a.add_argument('--source',type=Path,required=True);a.add_argument('--head',required=True);a.add_argument('--run',required=True);a.add_argument('--counts',required=True);a.add_argument('--apk',type=Path,action='append',required=True);a.add_argument('--tools',type=Path,required=True);a.add_argument('--work',type=Path,required=True);a.add_argument('--out',type=Path,required=True);x=a.parse_args();need(len(x.apk)==4 and re.fullmatch(r'[0-9a-f]{40}',x.head) and re.fullmatch(r'[1-9][0-9]{8,15}',x.run),'source identity');need(os.getenv('GITHUB_ACTIONS')=='true' and os.getenv('GITHUB_RUN_ATTEMPT')=='1' and os.getenv('GITHUB_RUN_ID')==x.run,'official first attempt only');checkout=run(['git','rev-parse','HEAD'],x.source).strip();tree_sha=run(['git','rev-parse','HEAD^{tree}'],x.source).strip();parents=run(['git','show','-s','--format=%P','HEAD'],x.source).split();need(len(parents)==2 and parents[1]==x.head,'official merge checkout');need(re.fullmatch(r'[0-9a-f]{40}',tree_sha),'official tree')
 x.work.mkdir(mode=0o700);x.out.mkdir(mode=0o700);tools=x.tools;aapt=tools/'aapt2';signer=tools/'apksigner.jar';align=tools/'zipalign'
 for name,digest in TOOL_SHA.items():need(sha(tools/name)==digest,'fixed Android compiler/tool mismatch')
 fixed_tool_rows=json.loads((P/'tool-pins.json').read_text());need(all(pin(tools/name)==value for name,value in fixed_tool_rows.items()),'all tool inputs fixed')
 apk_rows=[apk_info(p,aapt,signer,align,expect) for p,expect in zip(x.apk,PACKAGES)];certs={r['certificate'] for r in apk_rows};need(len(certs)==1,'same debug certificate');cert=certs.pop()
 counts=json.loads(x.counts);need(set(counts)==set(json.loads((P/'minimum-roster.json').read_text())['phases']) and all(type(v) is int and v>0 for v in counts.values()),'exact bounded expected counts');ro=R.derive(x.source,tree(x.source),x.head,tree_sha,counts);check_roster(ro,json.loads((P/'minimum-roster.json').read_text()));(x.out/'roster.json').write_text(json.dumps(ro,indent=2)+'\n');b={'head':x.head,'base':parents[0],'checkout':checkout,'tree':tree_sha,'run':x.run,'debug_cert':cert,'rosterSha':sha(x.out/'roster.json'),'apks':apk_rows,'controller_source_sha256':sha(P/'OwnedFullArmInstrumentation.java')};(x.out/'bound.json').write_text(json.dumps(b,sort_keys=True,separators=(',',':'))+'\n')
 (x.work/'PinnedInputs.java').write_text(java_literals(ro,b));env=os.environ|{'FIXTURE_PASS':secrets.token_urlsafe(32),'LD_LIBRARY_PATH':str(tools/'lib64')};key=x.work/'synthetic-only.p12';run(['keytool','-genkeypair','-storetype','PKCS12','-keystore',key,'-storepass:env','FIXTURE_PASS','-keypass:env','FIXTURE_PASS','-alias','arm-managed-only','-dname','CN=Weave Managed ARM Synthetic Harness','-keyalg','RSA','-keysize','2048','-validity','365','-noprompt'],env=env);key.chmod(0o600)
 rows={}
 for name,sources,manifest in [('harness',[P/'MainActivity.java'],'harness-manifest.xml'),('test',[P/'OwnedFullArmInstrumentation.java',x.work/'PinnedInputs.java'],'test-manifest.xml')]:
  c=x.work/(name+'-classes');c.mkdir();d=x.work/(name+'-dex');d.mkdir();j=x.work/(name+'.jar');u=x.work/(name+'-unsigned.apk');al=x.work/(name+'-aligned.apk');final=x.out/(name+'.apk');run(['java','-jar',tools/'ecj-3.42.0.jar','-source','8','-target','8','-bootclasspath',tools/'android.jar','-d',c,*sources]);
  with zipfile.ZipFile(j,'w',zipfile.ZIP_STORED) as z:
   for q in sorted(c.rglob('*.class')):z.write(q,q.relative_to(c).as_posix())
  run(['java','-cp',tools/'d8.jar','com.android.tools.r8.D8','--min-api','36','--lib',tools/'android.jar','--output',d,j]);run([aapt,'link','-I',tools/'android.jar','--manifest',P/manifest,'--min-sdk-version','36','--target-sdk-version','36','-o',u],env=env)
  with zipfile.ZipFile(u,'a',zipfile.ZIP_STORED) as z:z.write(d/'classes.dex','classes.dex')
  run([align,'-f','-P','16','4',u,al],env=env);run(['java','-jar',signer,'sign','--min-sdk-version','36','--ks',key,'--ks-key-alias','arm-managed-only','--ks-pass','env:FIXTURE_PASS','--key-pass','env:FIXTURE_PASS','--out',final,al],env=env)
  rows[name]=apk_info(final,aapt,signer,align,'io.weave.qa.coverage.'+name);need(rows[name]['certificate']!=cert,'separate synthetic signer only')
 need(rows['harness']['certificate']==rows['test']['certificate'],'one synthetic wrapper cert');need(set(v.name for v in x.out.iterdir())=={'harness.apk','test.apk','roster.json','bound.json'},'exact wrapper outputs');receipt={'schema':'arm-full-controller-build-v1','checkout':checkout,'head':x.head,'base':parents[0],'tree':tree_sha,'run':x.run,'attempt':1,'input_pins':apk_rows,'fixed_sources':{q.name:pin(q) for q in sorted(P.iterdir()) if q.is_file() and q.name!='__pycache__'},'rendered_java':pin(x.work/'PinnedInputs.java'),'outputs':rows,'roster':pin(x.out/'roster.json'),'bound':pin(x.out/'bound.json'),'production_key_accessed':False,'native_actual':False};(x.out/'controller-build.json').write_text(json.dumps(receipt,indent=2)+'\n');print(json.dumps({'wrapper':rows,'source_head':x.head,'source_tree':tree_sha,'actual_native':False},sort_keys=True))
if __name__=='__main__':main()
