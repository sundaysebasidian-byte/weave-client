"""Strict reader of the real isolated ordinary installed-app dogfood output.
Not a product or native runner; never accept synthetic evidence as actual."""
from pathlib import Path
import argparse, hashlib, json, re, struct, zlib
EXPECTED_SHA='825ff2557eacbcd605a695bc3d925bb9432d09f8a2b214fbe00d6879e49f6cff'
EXPECTED_STATES=('first-launch','import-real-ui','group-two-members','group-reopen-exact','actual-public-connected','actual-public-failed-no-direct-fallback','actual-public-recovered','session-events-opened','normal-exit','ordinary-reopen-persisted-group','reopened-normal-exit','exact-relay-retirement')
FRAMES={'first-launch':'first-launch','import-real-ui':'import','group-two-members':'group-two-members','group-reopen-exact':'group-reopened','actual-public-connected':'connected','actual-public-failed-no-direct-fallback':'failed','actual-public-recovered':'recovered','session-events-opened':'session-events','ordinary-reopen-persisted-group':'restart-group'}
OUTCOMES={'Reachable','ProxyUnconfirmed','TunUnconfirmed','NetworkUnconfirmed','Failed','CancelledOrDeadline'}
def need(x, msg):
 if not x:raise ValueError(msg)
def png_actual(raw, expected_width, expected_height):
 # Stock hosted Python only: fully decode bounded GDI+ PNG IDAT raster,
 # all chunk CRCs and scanline/filter structure. Independent PIL+human
 # visual review is still done from the original raw optical artifact.
 need(33<=len(raw)<=16*1024*1024 and raw[:8]==b'\x89PNG\r\n\x1a\n','bounded native PNG signature')
 offset=8;rows=[];width=height=channels=0;header=False;final=False
 while offset<len(raw):
  need(offset+12<=len(raw),'truncated PNG chunk header')
  size=struct.unpack_from('>I',raw,offset)[0];typ=raw[offset+4:offset+8]
  end=offset+12+size;need(end<=len(raw),'truncated PNG chunk')
  dat=raw[offset+8:offset+8+size]
  need(zlib.crc32(typ+dat)==struct.unpack_from('>I',raw,offset+8+size)[0],'PNG chunk CRC')
  if not header:
   need(typ==b'IHDR' and size==13,'first unique PNG header')
   width,height,depth,color,compression,filtermethod,interlace=struct.unpack('>IIBBBBB',dat)
   need((width,height)==(expected_width,expected_height) and 200<=width<=4096 and 200<=height<=4096 and depth==8 and color in (2,6) and compression==filtermethod==interlace==0,'exact bounded native RGB/RGBA raster')
   channels=3 if color==2 else 4;header=True
  elif typ==b'IHDR':raise ValueError('duplicate PNG header')
  elif typ==b'IDAT':rows.append(dat)
  elif typ==b'IEND':
   need(size==0 and end==len(raw),'exact terminal PNG chunk');final=True
  offset=end
 need(header and final and rows,'complete native PNG data')
 stride=1+width*channels;expected=stride*height
 d=zlib.decompressobj();pixels=d.decompress(b''.join(rows),expected+1)
 need(len(pixels)==expected and d.eof and not d.unused_data and not d.unconsumed_tail and all(pixels[i]<=4 for i in range(0,len(pixels),stride)),'bounded complete native PNG scanlines')
 return [width,height]
def validate(rows,terminal,parent,relays,shipping,root=None):
 need(re.fullmatch('[a-f0-9]{40}',shipping),'exact shipping commit')
 need(terminal['passed'] is True and terminal['exactProxyUnchanged'] is True and terminal['rows']==len(rows),'actual child result incomplete')
 need(parent['passed'] is True and parent['nativePassed'] is True and parent['accountRemoved'] is True and parent['profileRemoved'] is True and parent['expectedShipping']==shipping and re.fullmatch('[a-f0-9]{64}',parent['relaySHA256']),'actual parent signed provenance/retirement')
 need(tuple(r['stage'] for r in rows)==EXPECTED_STATES,'exact actual user journey roster/order')
 by={r['stage']:r for r in rows}
 need(type(by['first-launch']['pid']) is int and by['first-launch']['pid']>0 and by['first-launch']['actualImportControl']is True and by['import-real-ui']['vaultWritten']is True,'actual first-launch/import owner')
 need(by['group-reopen-exact']['selectedCount']==2 and by['group-reopen-exact']['otherExcluded']is True,'actual two curated selections')
 for name in ('actual-public-connected','actual-public-recovered'):
  r=by[name];need(r['bytes']==16339 and r['sha256']==EXPECTED_SHA and r['actualJournalOutcome']=='Reachable','actual fixed TLS content and typed outcome '+name)
 need(by['actual-public-connected']['status']==200 and by['actual-public-connected']['proxyUnchanged']is True,'actual initial local-only ownership')
 bad=by['actual-public-failed-no-direct-fallback'];need(bad['actualFetchGood']is False and bad['journalOutcome']=='ProxyUnconfirmed','actual negative no direct fallback')
 need(by['session-events-opened']['actualRecentDiagnostic']is True,'actual diagnostic interaction')
 for name in ('normal-exit','reopened-normal-exit'):
  need(by[name]['exitCode']==0 and by[name]['proxyUnchanged']is True,'actual normal owned exit preservation')
 reopen=by['ordinary-reopen-persisted-group']
 need(reopen['previousPid']==by['first-launch']['pid'] and type(reopen['ownPid'])is int and reopen['ownPid']>0 and reopen['ownPid']!=reopen['previousPid'] and reopen['selectedCount']==2,'new ordinary lifetime exact persisted group')
 need(len(relays)==3 and {r['name'] for r in relays}==set('ABC'),'three exact fixture identities')
 for r in relays:
  need(r['normalExit']is True and all(type(r[k])is int and r[k]>=0 for k in ('accepted','attempted','forwarded','rejected','otherDenied')),'actual correct relay retirement/count types')
  need(r['accepted']>=r['attempted'] and r['attempted']>=r['forwarded']+r['rejected'],'actual observed socket/data order')
 a,b,c=[next(r for r in relays if r['name']==n)for n in 'ABC']
 good=a['forwarded']+b['forwarded']
 need(good>=2 and a['rejected']==b['rejected']==0 and c['rejected']>0 and c['forwarded']==0,'actual selected relay, no direct substitution')
 r=by['exact-relay-retirement'];need(r['actualAllowedForwards']==good and r['actualDenied']==c['rejected'],'exact raw comparator')
 visual=[]
 for stage,name in FRAMES.items():
  v=by[stage]['frame']
  need(type(v['observed'])is bool,'typed real optics')
  if v['observed']:
   need(re.fullmatch('[a-f0-9]{64}',v['sha256']) and v['width']>=200 and v['height']>=200,'claimed image pin')
   if root is not None:
    p=root/f'dogfood-{name}.png';raw=p.read_bytes();need(hashlib.sha256(raw).hexdigest()==v['sha256'],'actual PNG digest')
    png_actual(raw,v['width'],v['height'])
  else:need(v.get('reason')in{'owned-window-not-foreground','native-capture-failed'},'explicit optical limitation')
  visual.append({'stage':stage,**v})
 return {'actualFunctionalJourney':True,'stages':len(rows),'originalSignedShippingSource':shipping,'allowForwards':good,'rejectCount':c['rejected'],'actualVisualObserved':sum(v['observed']for v in visual),'visualTotal':len(visual),'visual':visual}
def main():
 p=argparse.ArgumentParser();p.add_argument('raw',type=Path);p.add_argument('--shipping',required=True);args=p.parse_args()
 j=lambda name:json.loads((args.raw/name).read_bytes())
 out=validate(j('dogfood-012-rows.json'),j('dogfood-012-terminal.json'),j('dogfood-parent-terminal.json'),j('dogfood-relays.json'),args.shipping,args.raw)
 fields=j('dogfood-input-readbacks.json')
 need([x['field']for x in fields]==['SubscriptionNameBox','SubscriptionTextBox','ExitSearchBox'],'exact ordinary native input roster')
 for x in fields:
  need(x['matched']is True and x['multiline']is (x['field']=='SubscriptionTextBox') and x['readback']in ('value','text-pattern') and type(x['expectedChars'])is int and x['expectedChars']>0 and x['actualChars']==x['expectedChars'] and re.fullmatch('[0-9a-f]{64}',x['expectedSHA256']) and x['actualSHA256']==x['expectedSHA256'],'exact fresh UIA field canonical readback')
 out['exactInputFields']=len(fields)
 menu=j('dogfood-capture-menu.json')
 need(menu['name']=='Local proxy only · Configure apps manually' and menu['ownedPid']==j('dogfood-012-rows.json')[0]['pid'] and menu['method']=='native-invoke' and menu['invokeSupported']is True and menu['invoked']is True and type(menu['layoutAttempts'])is int and 1<=menu['layoutAttempts']<=100 and any('Invoke' in p for p in menu['providerPatterns']),'actual native InvokePattern for standard capture menu')
 out['actualOwnedCaptureMenu']=True
 p=j('dogfood-profile-retirement.json')
 need(set(p)=={'exactOwnedIdentity','nativeChildExited','profilePolls','loadedPolls','waitMs','profilePathObserved','profileRemovedByCim','profileAbsent','accountAbsent','errorHResult','normalUnloadOnly','profileBeforeAccount'},'exact actual profile retirement record')
 need(all(p[k] is True for k in ('exactOwnedIdentity','nativeChildExited','profileAbsent','accountAbsent','normalUnloadOnly','profileBeforeAccount')) and p['errorHResult']==0,'actual safe profile and user retirement')
 need(type(p['profilePolls']) is int and 1<=p['profilePolls']<=181 and type(p['loadedPolls']) is int and 0<=p['loadedPolls']<=p['profilePolls'] and type(p['waitMs']) is int and 0<=p['waitMs']<=75000,'bounded normal policy unload observations')
 need(type(p['profilePathObserved']) is bool and type(p['profileRemovedByCim']) is bool and (not p['profileRemovedByCim'] or p['profilePathObserved']),'actual profile disposition')
 out['actualSafeProfileRetirement']=p
 group=args.raw/'named-group'
 def read_group(name):return json.loads((group/name).read_bytes())
 t=read_group('named-group-terminal.json');rows=read_group('named-group-rows.json');inputs=read_group('named-group-input-readbacks.json')
 need(t['allPassed'] is True and t['steps']==len(rows)==6 and t['stage']=='complete' and t['ownedProcessesRetired'] is True and t['forcedRetirement'] is False and t['syntheticRootRemoved'] is True and t['syntheticOnly'] is True,'actual installed named group terminal')
 need([r['stage'] for r in rows]==['two-imports','actual-group-edit','actual-home-group','actual-saved-named-route','actual-restored-group','normal-exit'],'actual installed named-group interaction roster')
 a,b,c,d,e,f=rows
 need(b['settingsRowEnabledAfterImports'] is True,'Actual installed ordinary settings row availability after imports')
 for r in (b,e):need(r['manualSelected']=='B' and r['memberA'] is True and r['Btop']<r['Atop'],'actual ordered B and A')
 for h in (a['firstVaultSHA256'],a['secondVaultSHA256'],c['storeSHA256'],d['routeStoreSHA256']):need(re.fullmatch(r'[a-f0-9]{64}',h),'actual encrypted digest')
 need(a['firstVaultSHA256']!=a['secondVaultSHA256'] and e['storeSHA256']==c['storeSHA256'] and e['routeStoreSHA256']==d['routeStoreSHA256'] and e['oldPid']!=e['newPid'] and min(e['oldPid'],e['newPid'])>0 and f['exitCode']==0,'actual ordinary group/route retained across normal process lifetimes')
 from collections import Counter
 need(Counter(r['field'] for r in inputs)=={'SubscriptionNameBox':2,'SubscriptionTextBox':2,'NamedGroupName':1,'ProcessNameBox':1} and all(r['matched'] is True and re.fullmatch('[a-f0-9]{64}',r['actualSHA256']) and r['actualSHA256']==r['expectedSHA256'] and r['actualChars']==r['expectedChars']>0 for r in inputs),'actual ordinary native field readback')
 group_photos=[]
 for row,shot in ((b,'manual-group'),(c,'home-policy-group'),(d,'named-route'),(e,'reopened-group')):
  frame=row['frame']
  if frame['observed']:
   raw=(group/('named-group-'+shot+'.png')).read_bytes()
   need(hashlib.sha256(raw).hexdigest()==frame['sha256'],'actual installed named group PNG digest')
   group_photos.append({'name':shot,'sha256':frame['sha256'],'size':png_actual(raw,frame['width'],frame['height'])})
  else:need(row is c or row is d,'required actual installed group edit and reopen optical proof')
 modes=read_group('named-group-route-mode-readbacks.json');combos=read_group('named-group-combo-readbacks.json');peers=read_group('named-group-peer-readbacks.json') if (group/'named-group-peer-readbacks.json').is_file() else []
 want_modes=[('fixed-before',False),('named-first',True),('fixed-return',False),('named-return',True)]
 need(len(modes)==4 and all(x['step']==step and x['named'] is named and x['groupVisible'] is named and x['subscriptionVisible'] is (not named) and x['nodeVisible'] is (not named) and x['correct'] is True for x,(step,named) in zip(modes,want_modes)),'actual ordinary alternating route picker visibility')
 want_combos=[('NamedGroupStrategy','Manual'),('RouteTargetModeComboBox','Specific node'),('RouteTargetModeComboBox','Policy group'),('RouteTargetModeComboBox','Specific node'),('RouteTargetModeComboBox','Policy group'),('RouteNamedGroupComboBox','QA cross policy')]
 need(len(combos)==len(want_combos) and all((x['field'],x['expected'])==k and x['observed']==k[1] and x['matched'] is True for x,k in zip(combos,want_combos)),'actual ordinary route combo readbacks')
 need(all(x['candidateCount']>=2 and x['mode'] in ('same-runtime-identity','coincident-owned-physical-hit') and x['shape']['pid']>0 and x['shape']['enabled'] is True and not x['shape']['offscreen'] for x in peers),'actual ordinary UIA owned alias resolution')
 out['actualInstalledNamedGroups']={'terminal':t,'rows':rows,'inputs':inputs,'photos':group_photos,'routeModes':modes,'selectedCombos':combos,'peerOwnership':peers}



 print(json.dumps(out,ensure_ascii=False,indent=2))
if __name__=='__main__':main()
