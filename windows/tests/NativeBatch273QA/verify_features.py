"""Strict raw verification for the ten new disabled synthetic GUI cases.
No shipping source, native execution, external network or release claim."""
from collections import Counter
import re

SPECS={
 'failed-retry':('en','wide','Dark', [('first-failure','refresh'),('hidden-retry','refresh'),('stale-offer','none'),('new-failure','refresh'),('recover','refresh')]),
 'history-owner':('zh','compact','Dark',[('probe-good','node-probe'),('switch-bad','none'),('probe-bad','node-probe'),('held-supersede','node-probe'),('obsolete-blocked','node-probe'),('reconnect-probe','node-probe'),('delete-bad','delete')]),
 'connection-draft':('en','wide','Dark',[('dirty-domain','reconnect'),('missing-chain','reconnect'),('save-fault','reconnect'),('unconfirmed-stop','reconnect'),('late-draft','reconnect'),('valid','connect')]),
 'batch-delete':('en','wide','Dark',[('referenced','delete'),('review-cancel','delete'),('stale-review','delete'),('locked-vault','delete'),('acknowledged-observer','delete')]),
 'batch-delete-reopen':('zh','compact','Dark',[('fresh-reopen','none')]),
 'receive-owner':('en','wide','Dark',[('held-old','receive'),('preview-new','receive'),('discard','discard-receive'),('preview-final','receive'),('confirm-final','confirm-receive')]),
 'receive-owner-reopen':('zh','compact','Dark',[('fresh-reopen','none')]),
 'import-ingress':('en','wide','Dark',[('form-anonymous','import-form'),('paste-distinct','import-paste'),('paste-repeat','import-paste'),('named-first','import-form'),('named-update','import-form'),('invitation','import-paste'),('editable-paste','none')]),
 'import-ingress-reopen':('zh','compact','Dark',[('fresh-reopen','none')]),
 'navigation-visits':('zh','compact','Dark',[('seed-routes','none'),('seed-settings','none'),('rapid-switch','none'),('return-routes','none'),('return-settings','none'),('return-library','none')]),
}
CONCURRENT={'held-supersede','late-draft','held-old','stale-review','rapid-switch'}
HELD={'held-supersede':'probe','late-draft':'stop','held-old':'receive'}
DELETE={'referenced','review-cancel','stale-review','locked-vault','acknowledged-observer','delete-bad'}
REOPEN={m for m in SPECS if m.endswith('-reopen')}
BASE={'QA Good','QA Bad','QA Local'}
HEX=set('0123456789abcdef')

def sigs(mode):
 e={'viewport-ready.ack':b'viewport-ready'}
 for i,(s,_) in enumerate(SPECS[mode][3],1):
  sig=f'feature-{i}-{s}'
  for suffix,payload in [('request',sig),('done',sig+'-done'),('ack',sig+'-captured')]+([('inject',sig+'-inject')]if s in CONCURRENT else []):
   e[sig+'.'+suffix]=payload.encode('ascii')
 if mode=='navigation-visits':
  e.update({x+'.request':x.encode('ascii') for x in ('feature-nav-park','feature-nav-park-settled','feature-nav-hover-probe','feature-nav-hover-recheck')})
 return e

def roster(mode):
 common={'app-process-final.json','app-ready.json','case-body-exit.txt','case-exit.txt','ipc-signals.json','parent-case-proof.json','post-close-durable-hashes.json','ready.png','ready.uia.json','typed-refresh-native-trace.jsonl','viewport-initial.json','app-feature-complete.json','feature-checks.json'}
 if mode in REOPEN: common.add('reopen-parent-proof.json')
 for i,(stage,_) in enumerate(SPECS[mode][3],1):
  sig=f'feature-{i}-{stage}'
  common|={f'app-{sig}.json',f'app-{sig}-armed.json',sig+'.png',sig+'.uia.json'}
  if stage in CONCURRENT:common.add(f'app-{sig}-injected.json')
  if stage in HELD:common.add(f'app-feature-held-{HELD[stage]}.json')
  if stage in DELETE:common|={sig+'-review.png',sig+'-review.uia.json'}
  if mode=='receive-owner' and stage in ('preview-new','preview-final') or mode=='failed-retry' and stage in ('first-failure','hidden-retry','new-failure'):common|={sig+'-result.png',sig+'-result.uia.json'}
 # No credentials or private invitation files; private case red screenshots are also forbidden.
 allowed=common-{'parent-case-proof.json','reopen-parent-proof.json'}|{'app-case-failed.json'}
 if mode not in ('receive-owner','import-ingress'):allowed|={'red-case.png','red-case.uia.json','red-startup.png','red-startup.uia.json','typed-viewport-diagnostic.json'}
 if mode=='import-ingress':
  reviewed={'app-feature-named-review.json','reviewed-legacy-named-update-top.png','reviewed-legacy-named-update-top.uia.json','reviewed-legacy-named-update-bottom.png','reviewed-legacy-named-update-bottom.uia.json'};common|=reviewed;allowed|=reviewed
 if mode=='navigation-visits':
  pre={'feature-nav-seed-routes-preflight.json','feature-nav-seed-settings-preflight.json','feature-nav-shortcut.json','app-feature-nav-hover-probe.json','app-feature-nav-hover-recheck.json','app-feature-nav-park.json','app-feature-nav-park-settled.json','feature-6-return-library-shortcut-hover.png','feature-6-return-library-shortcut-hover.uia.json'};common|=pre;allowed|=pre
 if mode=='failed-retry':
  ops={f'app-operation-{i}.json' for i in range(1,5)}
  common|=ops;allowed|=ops|{f'app-operation-failed-{i}.json' for i in range(1,5)}
 return sorted(common),sorted(allowed)

def hash64(s):return type(s)is str and len(s)==64 and set(s)<=HEX

def rows(p,area,agg):
 x=p[area]['records' if area=='durable' else 'rows']
 agg.must(type(x)is list and 1<=len(x)<=6 and len({r['Id'] for r in x})==len(x),'exact finite distinct profile records')
 for r in x:
  agg.must(type(r['Id'])is str and len(r['Id'])>0 and type(r['Name'])is str and len(r['Name'])>0 and hash64(r['providerSha256']) and hash64(r['payloadSha256']) and
    type(r['nodes'])is list and 1<=len(r['nodes'])<=2 and len({n['Id']for n in r['nodes']})==len(r['nodes'])and
    all(type(n['Id'])is str and n['Id'] and type(n['Name'])is str and n['Name'] for n in r['nodes']),'actual synthetic profile/node identity')
 return {r['Id']:r for r in x}

def by_name(p,name,agg):
 found=[r for r in rows(p,'durable',agg).values()if r['Name']==name]
 agg.must(len(found)==1,'exact unique named fixture '+name)
 return found[0]

def by_raw(p,name,agg):
 found=[r for r in rows(p,'durable',agg).values()if len(r['nodes'])==1 and r['nodes'][0]['Name']==name]
 agg.must(len(found)==1,'exact unique payload node fixture '+name)
 return found[0]

def rowset(p,agg):return {r['Name']for r in rows(p,'durable',agg).values()}
def same(a,b,agg,fields=('subscriptions.bin','app-routes.bin','preferences.bin')):
 ha=agg.hashmap(a);hb=agg.hashmap(b)
 for name in fields:agg.eq(ha[name],hb[name],'actual no write '+name)

def trueint(x,n,agg,label):agg.must(agg.int_is(x) and x==n,label)
def boolval(x,w,agg,label):agg.must((agg.yes(x)if w else agg.no(x)),label)
def exact_counts(p,n,agg):
 for k,v in n.items():trueint(p[k],v,agg,'actual '+k)
def state(p,mode,loc,layout,theme,agg,allow_hold=False):
 v=p['view'];agg.must(v['locale']==loc and v['layout']==layout and v['theme']==theme and all(agg.finite_coord(v[k])for k in ('clientWidthDip','clientHeightDip','compactThresholdDip')) and
  v['clientWidthDip']>0 and v['clientHeightDip']>0 and v['compactThresholdDip']==720 and (v['clientWidthDip']<720)==(layout=='compact'),'exact real locale/layout/theme')
 for k in ('forbidden','traceFailures'):trueint(v[k],0,agg,'no forbidden/trace failure')
 agg.hashmap(p);d=rows(p,'durable',agg);r=rows(p,'view',agg)
 if not allow_hold:
  boolval(v['usable'],True,agg,'library usable');boolval(v['requiresReopen'],False,agg,'library not blocked')
  agg.eq({k:agg.identity(x)for k,x in d.items()},{k:agg.identity(x)for k,x in r.items()},'actual published and durable identities')
 good=by_name(p,'QA Good',agg)
 agg.eq(p['durable']['routes'],[{'ProcessName':'fixture.exe','DisplayName':'Fixture','Kind':1,'SubscriptionId':good['Id'],'NodeId':good['nodes'][0]['Id']}],'unchanged actual fixed process rule')
 return v

def safe_peer(p,pid,agg,id=None):
 agg.must(agg.int_is(p['pid']) and p['pid']==pid and type(p['runtimeId'])is str and p['runtimeId'] and agg.no(p['offscreen']) and type(p['type'])is str,'owned visible actual peer')
 if id:agg.eq(p['id'],id,'exact actual UIA id')

def selected_paste_geometry(d,root,pid,expected_tag,agg):
 must=agg.must
 import math
 must(type(d)is dict and set(d)=={'peer','ownedHwnd','startTick','endTick','focusProof'},'exact actual selected row paste proof')
 q=d['focusProof'];must(type(q)is dict and set(q)=={'list','selected','selectionContainerRuntime','selectedBeforeFocusRuntime','selectedAfterFocusRuntime','focusedChain','focusedChainBeforeSend','keyboardFocusable','actualKeyboardFocus','nonEditable','frame','pane','ownedHwnd'},'exact sanitized focus schema')
 for k in ('keyboardFocusable','actualKeyboardFocus','nonEditable'):must(q[k]is True,'actual verified '+k)
 def peer(row,id,typ):
  must(type(row)is dict and set(row)=={'id','type','pid','runtimeId','enabled','offscreen','left','top','width','height'} and row['id']==id and row['type']==typ and type(row['pid'])is int and row['pid']==pid and row['enabled']is True and row['offscreen']is False and type(row['runtimeId'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){1,31}',row['runtimeId']) is not None,'exact bounded owned semantic focus geometry')
  agg.peer_geometry(row)
 li=q['list'];row=q['selected'];pane=q['pane']
 peer(li,'TypedQaList','ControlType.List');peer(row,expected_tag,'ControlType.ListItem');peer(pane,'TypedQaScroll','ControlType.Pane')
 must(len({li['runtimeId'],row['runtimeId'],pane['runtimeId']})==3 and q['selectionContainerRuntime']==li['runtimeId'] and q['selectedBeforeFocusRuntime']==q['selectedAfterFocusRuntime']==row['runtimeId'],'exact current selected identity and actual owner relationship')
 original=d['peer'];safe_peer(original,pid,agg,'TypedQaList')
 must(original['type']=='ControlType.List' and original['runtimeId']==li['runtimeId'] and original['enabled']is True,'original actual list anchor and focus proof same identity')
 vp=agg.viewport(root,pid);frame=q['frame']
 must(agg.geometry_exact(frame,vp['frame']) and type(q['ownedHwnd'])is int and q['ownedHwnd']==d['ownedHwnd']==vp['ownedHwnd'],'same actual full physical HWND/frame before keyboard')
 for x in (li,row):agg.absolute_peer(x,frame)
 left=max(frame['left'],pane['left']);top=max(frame['top'],pane['top']);right=min(frame['right'],pane['left']+pane['width']);bottom=min(frame['bottom']-math.ceil(28*frame['dpi']/96)-2,pane['top']+pane['height'])
 must(left<right and top<bottom and all(left<=x['left'] and top<=x['top'] and x['left']+x['width']<=right and x['top']+x['height']<=bottom for x in (li,row)),'actual list and row completely within conservative real physical clip')
 must(li['left']<=row['left'] and li['top']<=row['top'] and row['left']+row['width']<=li['left']+li['width'] and row['top']+row['height']<=li['top']+li['height'],'actual complete row within list viewport')
 chain=q['focusedChain'];must(type(chain)is list and 1<=len(chain)<=20 and agg.geometry_exact(chain,q['focusedChainBeforeSend']),'exact focused row ancestry stable before actual key')
 seen=set()
 for f in chain:
  must(type(f)is dict and set(f)=={'type','pid','runtimeId'} and type(f['pid'])is int and f['pid']==pid and f['type']in {'ControlType.ListItem','ControlType.Text','ControlType.Custom','ControlType.Pane','ControlType.Group','ControlType.Image','ControlType.Button'} and type(f['runtimeId'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){1,31}',f['runtimeId']) is not None and f['runtimeId']not in seen,'actual bounded noneditable focus identity')
  seen.add(f['runtimeId'])
 must(chain[-1]=={'type':'ControlType.ListItem','pid':pid,'runtimeId':row['runtimeId']} and li['runtimeId']not in seen and pane['runtimeId']not in seen,'actual noneditable focus reaches precisely selected owned row')
 return True

def import_selected_paste_proof(d,root,pid,stage,armed,completed,tr,agg):
 must=agg.must
 tags={"paste-distinct":"TypedQa-anon-a","paste-repeat":"TypedQa-anon-b","invitation":"TypedQa-named"}
 must(stage in tags,"exact three existing noneditable library paste stages")
 # Exact known fixture identity from each actual armed decrypted model row;
 # selected UIA tag is not a Name lookup or arbitrary first row.
 expected=(by_name(armed,'QA Named',agg) if stage=='invitation' else by_raw(armed,'anon-a' if stage=='paste-distinct' else 'anon-b',agg))['Id'];must(armed['view']['selectedRows']==[expected],'exact actual armed current selected provider')
 selected_paste_geometry(d,root,pid,tags[stage],agg)
 # Bind live keyboard actor to the existing exact real trace/armed
 # event, not a screenshot or staged input alone. SendWait may return
 # before a different process's handler finishes; do not invent ordering.
 start=event(tr,stage,'action-begin',agg)
 clip=event(tr,stage,'clipboard-armed',agg)
 c=clip['value']['detail']
 must(type(c)is dict and set(c)=={'characters','sha256'} and type(c['characters'])is int and 1<=c['characters']<=4096 and hash64(c['sha256']) and clip['tick']<=armed['tick'],'actual bounded synthetic clipboard setup receipt')
 if stage!='invitation':must(c=={'characters':69,'sha256':'4943015c75d4374cc032f48a35547e0afc1a9bff698dded9d1868247dfd7e043'},'exact synthetic anonymous clipboard hash')
 must(all(type(n)is int for n in (armed['tick'],completed['tick'],d['startTick'],d['endTick'],start['tick'])) and 0<armed['tick']<=d['startTick']<=d['endTick']<=completed['tick'] and d['startTick']<=start['tick']<=completed['tick'],'actual owned real Ctrl+V before existing handler/completion')
 return True


def import_form_open_proof(d,root,pid,stage,a,b,tr,agg):
 must=agg.must;p=d['formOpen'];initial=agg.viewport(root,pid)
 must(type(p)is dict and set(p)=={'alreadyOpen','button','name'} and type(a['view']['importOpen'])is bool and p['alreadyOpen'] is a['view']['importOpen'] and b['view']['importOpen']is True,'exact actual form was open or deliberately opened, stays open')
 name=p['name'];safe_peer(name,pid,agg,'FeatureImportName');must(name['type']=='ControlType.Edit' and name['enabled']is True,'actual owned import-name Edit')
 agg.held_viewport_proof(name,pid,True,initial)
 if p['alreadyOpen']:must(p['button']is None,'no already-hidden Add invocation')
 else:
  q=p['button'];must(type(q)is dict and set(q)=={'id','type','pid','runtimeId','enabled','offscreen','left','top','width','height'},'actual bounded Add proof')
  safe_peer(q,pid,agg,'TypedQaAdd');must(q['enabled']is True and q['type']=='ControlType.Button' and q['runtimeId']!=name['runtimeId'],'actual distinct owned Add for closed form');agg.absolute_peer(q,initial['frame'])
 if stage=='editable-paste':
  must(set(d)=={'peer','ownedHwnd','startTick','endTick','formOpen','actualEditableValueMatched'} and d['actualEditableValueMatched']is True,'actual ordinary focused editable ValuePattern exact proof')
  e=d['peer'];safe_peer(e,pid,agg,'FeatureImportText');must(e['type']=='ControlType.Edit' and e['enabled']is True and e['runtimeId']!=name['runtimeId'] and type(d['ownedHwnd'])is int and d['ownedHwnd']==initial['ownedHwnd'],'exact actual owned editable target/HWND')
  agg.absolute_peer(e,initial['frame'])
  c=event(tr,stage,'clipboard-armed',agg);must(c['value']['detail']=={'characters':69,'sha256':'4943015c75d4374cc032f48a35547e0afc1a9bff698dded9d1868247dfd7e043'} and c['tick']<=a['tick'],'actual synthetic editable clipboard exact arm')
  must(all(type(x)is int for x in (a['tick'],b['tick'],d['startTick'],d['endTick'])) and a['tick']<=d['startTick']<=d['endTick']<=b['tick'],'actual owned editable key within stage')
 return True

def nav_closing_tooltip(pre,q):
 a=pre['popupGuard'];g=q['popupGuard']
 return (a['allowed']is True and a['popupCount']==1 and a['childType']=='ToolTip'and a['popupToken']is not None and pre['popupChildToken']is not None and
  g['allowed']is False and g['phase']=='popup-interactivity'and g['popupCount']==1 and g['popupToken']==a['popupToken']and q['popupChildToken']==pre['popupChildToken']and
  g['childType']=='ToolTip'and g['observedType']=='Microsoft.UI.Xaml.Controls.ToolTip'and
  all(g[k]is True for k in ('popupRoot','childRoot','popupOpen','childLoaded','childVisible','contentString'))and
  all(g[k]is False for k in ('childOpen','hitTestVisible','tabStop','lightDismiss'))and g['peerType']=='None'and
  all(g[k]is None for k in ('peerFocusable','peerHasFocus','visualBounds','peerBounds','unionBounds','errorHResult'))and
  all(g[k]==a[k]for k in ('target','parkX','parkY','focusInTarget')))
def navigation_neutral_park(j,root,peer,pid,initial,armed,agg):
 return owned_neutral_park(j['park'],root,peer,pid,initial['ownedHwnd'],j['frame'],j['frequency'],armed['view']['navGeneration'],armed['tick'],j['probe']['requestTick'],'feature-nav-park',agg)
def owned_neutral_park(p,root,peer,pid,h,frame,f,visit,armed_tick,next_tick,signal,agg):
 from verify_app_visual_hit import popup_guard,focus_same
 from verify_extended_native import review_physical_keys,review_physical_state
 must=agg.must;integer=agg.int_is
 exact=lambda v,k:must(type(v)is dict and set(v)==set(k.split()),'exact neutral park schema')
 must(signal in ('feature-nav-park','review-drag-park'),'exact two authorized neutral preparation contexts')
 direct=signal=='review-drag-park'
 exact(p,'schema frequency pre settled cursorBefore nativeBefore moveCount moveTick moveSucceeded afterMove afterSettle complete'+(' motion'if direct else ''))
 must(p['schema']==('review-drag-neutral-driver-v58'if direct else 'nav-neutral-driver-v52')and p['complete']is True and integer(p['frequency'])and p['frequency']==f,'exact completed cursor-only neutral park')
 def raw(which):
  d=p[which];exact(d,'requestTick readTick sha256 receipt')
  path='app-'+signal+('-settled'if which=='settled'else '')+'.json'
  must(hash64(d['sha256'])and agg.digest(agg.safe_file(root,path,65536))==d['sha256'],'exact immutable neutral park receipt bytes')
  q=agg.read(root,path,65536);must(agg.held_json_equal(q,d['receipt'])and all(integer(d[k])for k in ('requestTick','readTick'))and d['requestTick']<=d['readTick'],'exact raw park receipt chronology')
  return d,q
 d,a=raw('pre');e,s=raw('settled')
 exact(a,'schema moveOnly physicalInputAuthorized evidence');exact(s,'schema moveOnly physicalInputAuthorized complete startTick endTick frequency samples')
 must(a['schema']=='qa-nav-neutral-park-v52'and a['moveOnly']is True and a['physicalInputAuthorized']is False and
      s['schema']=='qa-nav-neutral-park-settled-v52'and s['moveOnly']is True and s['physicalInputAuthorized']is False and s['complete']is True and integer(s['frequency'])and s['frequency']==f and type(s['samples'])is list and 3<=len(s['samples'])<=32,'actual neutral cursor-only, never physical action authorization')
 def evidence(q,pre=None):
  exact(q,'ownerToken pid hwnd visit scale titleX titleY titleWidth titleHeight x y localX localY topmost titleBounds frequency tick popupGuard popupChildToken')
  must(type(q['ownerToken'])is str and re.fullmatch('[0-9a-f]{32}',q['ownerToken'])and integer(q['pid'])and q['pid']==pid and integer(q['hwnd'])and q['hwnd']==h and integer(q['visit'])and q['visit']==visit and integer(q['frequency'])and q['frequency']==f and integer(q['tick'])and q['topmost']in ('TitleBarContent','AppTitleBar'),'exact same owned title root visit and frequency')
  must(all(agg.finite_coord(q[k])for k in ('scale','titleX','titleY','titleWidth','titleHeight','localX','localY'))and q['scale']>0 and q['titleWidth']>=64 and abs(q['titleHeight']-48)<=1 and q['titleX']+16<q['localX']<q['titleX']+32 and q['titleY']+8<q['localY']<q['titleY']+q['titleHeight']-8,'actual exact neutral title local geometry')
  b=q['titleBounds'];exact(b,'left top right bottom')
  must(all(integer(b[k])for k in b)and integer(q['x'])and integer(q['y'])and frame['left']<=b['left']<q['x']<b['right']<=frame['right']and frame['top']<=b['top']<q['y']<b['bottom']<=frame['bottom']and b['bottom']<peer['top'] and frame['left']<q['x']<frame['left']+80*q['scale'] and frame['top']<q['y']<frame['top']+49*q['scale'],'actual full-frame neutral title separate from navigation target')
  g=q['popupGuard'];allowed=popup_guard(g,b,(q['x'],q['y']),agg,neutral_move_only=True)
  must(allowed or pre is not None and nav_closing_tooltip(pre,q),'actual strict owned title popup disjoint or exact previously safe closing tooltip, no click or interaction')
  must((g['popupCount']==0 and q['popupChildToken'] is None)or(g['popupCount']==1 and type(q['popupChildToken'])is str and re.fullmatch('[0-9a-f]{32}',q['popupChildToken'])),'exact known old popup child token')
  return q
 v=evidence(a['evidence']);x,y=v['x'],v['y']
 n=p['nativeBefore'];c=p['cursorBefore'];exact(n,'x y hit root foreground pid');exact(c,'x y read keys')
 must(all(integer(n[k])for k in n)and n['hit']>0 and(n['x'],n['y'],n['root'],n['foreground'],n['pid'])==(x,y,h,h,pid)and all(integer(c[k])for k in ('x','y'))and c['read']is True,'exact main-root native target before cursor movement')
 review_physical_keys(c['keys'],agg);moved=(c['x'],c['y'])!=(x,y)
 must(integer(p['moveCount'])and p['moveCount']==int(moved)and(v['popupGuard']['popupCount']==0 or moved),'one real move if old popup present')
 must(integer(armed_tick)and armed_tick<=d['requestTick']<=v['tick']<=d['readTick']<=e['requestTick'] and (not moved or integer(p['moveTick'])and d['readTick']<=p['moveTick']<=e['requestTick'] and (p['moveTick']-v['tick'])*1000<=500*f),'fresh actual cursor-only move chronology')
 must((p['moveSucceeded']is True if moved else p['moveSucceeded']is None and p['moveTick']is None),'actual cursor motion only')
 if direct:
  if moved:
   # Same exact actual SendInput projection, not fake coordinate/semantic action.
   navigation_motion_proof(dict(moveTick=p['moveTick'],sampleStartTick=e['requestTick'],moveCount=p['moveCount'],moveSucceeded=p['moveSucceeded'],motion=p['motion']),c,x,y,frame,f,agg)
  else:must(p['motion']is None,'actual no movement when already parked and no popup')
 for key in ('afterMove','afterSettle'):review_physical_state(p[key],x,y,h,pid,agg)
 must(all(integer(s[k])for k in ('startTick','endTick'))and e['requestTick']<=s['startTick']<=s['endTick']<=e['readTick']<=next_tick and integer(next_tick),'actual neutral retirement before original unchanged candidate')
 cleared=v['popupGuard']['popupCount']==0;closing=False;stable=0;since=0;last=s['startTick']
 for i,q in enumerate(s['samples']):
  evidence(q,v);g=q['popupGuard'];old=v['popupGuard'];retiring=nav_closing_tooltip(v,q)
  must(all(agg.held_json_equal(v[k],q[k])for k in ('ownerToken','pid','hwnd','visit','scale','titleX','titleY','titleWidth','titleHeight','x','y','localX','localY','topmost','titleBounds','frequency'))and focus_same(old,g)and old['focusInTarget']is g['focusInTarget'],'actual exact unchanged neutral title anchor and focus')
  must(last<=q['tick']<=s['endTick'] and(q['tick']-s['startTick'])*1000<=1500*f,'strict bounded actual neutral samples')
  if g['popupCount']==0:
   cleared=True
   if stable==0:since=q['tick']
   stable+=1
  else:
   must(not cleared and g['popupToken']==old['popupToken'] and q['popupChildToken']==v['popupChildToken'] and (not closing or retiring),'only exact earlier tooltip may retire, no reappearance or reopening')
   closing=closing or retiring;stable=0
  eligible=stable>=3 and(q['tick']-since)*1000>=150*f
  must(eligible is(i==len(s['samples'])-1),'actual first exact stable zero-popup group')
  last=q['tick']
 return True

def navigation_candidate_proof(j,root,peer,pid,initial,armed,agg):
 # Strict independent consumer for the two immutable app QPC reads.
 from verify_app_visual_hit import external_box,popup_guard,focus_same
 import math
 must=agg.must;integer=agg.int_is
 exact=lambda v,k:must(type(v)is dict and set(v)==set(k.split()),'exact owned nav candidate schema')
 h=initial['ownedHwnd'];f=j['frequency'];target=external_box(peer)
 l,t,r,b=(target[k]for k in ('left','top','right','bottom'))
 cx,cy=(l+r)//2,(t+b)//2;qx,qy=(r-l)//4,(b-t)//4
 must(qx>=4 and qy>=4,'finite fixed interior grid')
 grid=[(cx,cy),(cx-qx,cy),(cx+qx,cy),(cx,cy-qy),(cx,cy+qy)]
 snaps=[]
 def native(n,x,y):
  exact(n,'x y hit root rootOwner owner foreground pid rootPid hitClass rootClass')
  must(all(integer(n[k])and n[k]>=0 for k in ('hit','root','rootOwner','owner','foreground','pid','rootPid'))and integer(n['x'])and integer(n['y'])and(n['x'],n['y'])==(x,y),'actual native diagnostic physical point')
  owned=n['pid']==n['rootPid']==pid
  for k in ('hitClass','rootClass'):must(n[k] is None or owned and type(n[k])is str and 0<len(n[k])<95 and all(32<=ord(c)<=126 for c in n[k]),'never retain foreign semantic window class')
  if not owned:must(n['rootOwner']==n['owner']==0 and n['hitClass'] is n['rootClass'] is None,'no foreign ownership enumeration')
  return n['hit']>0 and n['root']==n['foreground']==h and owned
 for phase in ('probe','recheck'):
  d=j[phase];exact(d,'requestTick readTick sha256 receipt native');fn='app-feature-nav-hover-'+phase+'.json'
  must(hash64(d['sha256'])and agg.digest(agg.safe_file(root,fn,65536))==d['sha256'],'actual immutable app candidate bytes')
  q=agg.read(root,fn,65536);must(agg.held_json_equal(q,d['receipt']),'actual exact app receipt readback')
  exact(q,'schema phase stage control ownerToken pid hwnd visit scale target localRect frequency tick rows')
  must(q['schema']=='qa-owned-nav-hover-candidates-v47' and q['phase']==phase and integer(q['stage'])and q['stage']==6 and q['control']=='Nav1'and type(q['ownerToken'])is str and re.fullmatch('[0-9a-f]{32}',q['ownerToken'])and integer(q['pid'])and q['pid']==pid and integer(q['hwnd'])and q['hwnd']==h and integer(q['visit'])and q['visit']==armed['view']['navGeneration']and integer(q['frequency'])and q['frequency']==f and q['target']==target,'actual exact current Nav1 generation/window/frame')
  must(all(integer(x)for x in (armed['tick'],d['requestTick'],q['tick'],d['readTick']))and armed['tick']<=d['requestTick']<=q['tick']<=d['readTick'],'actual request and read of app-owned pre input proof')
  rect=q['localRect'];exact(rect,'x y width height')
  must(all(agg.finite_coord(v)for v in rect.values())and rect['width']>0 and rect['height']>0 and agg.finite_coord(q['scale'])and q['scale']>0,'actual positive app-local geometry and scale')
  must(type(q['rows'])is type(d['native'])is list and len(q['rows'])==len(d['native'])==5,'exact bounded app/native candidate count')
  accepted=[]
  for i,((x,y),row,n) in enumerate(zip(grid,q['rows'],d['native']),1):
   exact(row,'ordinal x y localX localY roundTrip inside visualDepth hitPhase popupGuard proved')
   must(integer(row['ordinal'])and row['ordinal']==i and integer(row['x'])and integer(row['y'])and(row['x'],row['y'])==(x,y)and peer['left']<x<peer['left']+peer['width']and peer['top']<y<peer['top']+peer['height'],'no arbitrary candidate coordinates')
   must(all(type(row[k])is bool for k in ('inside','roundTrip','proved'))and all(agg.finite_coord(row[k])for k in ('localX','localY')),'typed app candidate bounds')
   inside=rect['x']<row['localX']<rect['x']+rect['width'] and rect['y']<row['localY']<rect['y']+rect['height']
   must(row['inside']is inside,'actual app-local interior independently recomputed')
   matched=row['visualDepth'] is not None
   must(row['hitPhase']==('matched' if matched else ('topmost' if inside and row['roundTrip']else 'geometry'))and(not matched or inside and row['roundTrip']and integer(row['visualDepth'])and 0<=row['visualDepth']<=15),'actual first root hit ancestry or explicit nonproof')
   safe=popup_guard(row['popupGuard'],target,(x,y),agg,neutral_move_only=True)
   ok=inside and row['roundTrip'] and matched and safe
   must(row['proved']is ok,'exact app joint visual proof')
   native_ok=native(n,x,y)
   accepted.append(ok and native_ok)
  snaps.append((d,q,accepted))
 a,b=snaps
 for k in ('schema','stage','control','ownerToken','pid','hwnd','visit','scale','target','localRect','frequency'):
  must(a[1][k]==b[1][k],'actual same exact app control/reference and geometry')
 must(a[0]['readTick']<=b[0]['requestTick']<=b[1]['tick']<=b[0]['readTick']<=j['moveTick'] and (j['moveTick']-b[1]['tick'])*1000<=750*f,'actual fresh second proof before one physical hover')
 chosen=None
 half=math.ceil(46*b[1]['scale'])
 for i in (2,0,3,4,1):
  u,v=a[1]['rows'][i],b[1]['rows'][i]
  if v['x']-half<initial['frame']['left']+2 or v['x']+half>initial['frame']['right']-2:continue
  if a[2][i] and b[2][i] and a[0]['native'][i]==b[0]['native'][i] and all(u[k]==v[k]for k in ('x','y','localX','localY','visualDepth')) and focus_same(u['popupGuard'],v['popupGuard']):
   chosen=i;break
 must(chosen is not None and integer(j['candidateOrdinal'])and j['candidateOrdinal']==chosen+1,'first jointly proven exact main-root candidate in measured-width right-quarter preference; no foreign fallback')
 n=b[0]['native'][chosen];must(all(j['nativeBefore'][k]==n[k]for k in ('x','y','hit','root','foreground','pid')),'same native selected candidate immediately before hover')
 return grid[chosen]

def navigation_motion_proof(j,c,x,y,frame,f,agg):
 from verify_extended_native import review_physical_keys
 must=agg.must;integer=agg.int_is
 def exact(v,keys):must(type(v)is dict and set(v)==set(keys.split()),'exact native navigation motion schema')
 review_physical_keys(c['keys'],agg);moved=(c['x'],c['y'])!=(x,y)
 must(moved and integer(j['moveCount'])and j['moveCount']==1 and j['moveSucceeded']is True,'actual distinct genuine one intentional movement; no click or fallback')
 motion=j['motion'];exact(motion,'desk normalX normalY flags inputCount cursor endTick')
 d=motion['desk'];exact(d,'left top width height dragX dragY')
 must(all(integer(v)for v in d.values()) and 2<=d['width']<=65536 and 2<=d['height']<=65536 and d['dragX']>0 and d['dragY']>0 and d['left']<=frame['monitorLeft']<frame['monitorRight']<=d['left']+d['width'] and d['top']<=frame['monitorTop']<frame['monitorBottom']<=d['top']+d['height'],'actual bounded physical virtual desktop')
 def normalized(point,origin,span):
  i=point-origin;must(0<=i<span,'actual physical destination inside native desktop')
  return ((i*65536+span-1)//span+((i+1)*65536+span-1)//span-1)//2
 must(all(integer(motion[k])for k in ('normalX','normalY','flags','inputCount','endTick')) and motion['flags']==57345 and motion['inputCount']==1 and motion['normalX']==normalized(x,d['left'],d['width'])and motion['normalY']==normalized(y,d['top'],d['height']),'actual exact absolute virtual-desktop SendInput mapping/count')
 v=motion['cursor'];exact(v,'x y exact')
 must(integer(v['x'])and integer(v['y'])and(v['x'],v['y'])==(x,y)and v['exact']is True and integer(j['moveTick'])and integer(j['sampleStartTick'])and j['moveTick']<=motion['endTick']<=j['sampleStartTick'] and (motion['endTick']-j['moveTick'])*1000<=100*f,'actual exact bounded physical motion readback')
 return True

def navigation_shortcut_proof(root,pid,initial,armed,done,action,anchor,agg):
 from verify_extended_native import review_physical_keys,review_physical_state
 j=agg.read(root,'feature-nav-shortcut.json')
 must=agg.must;integer=agg.int_is
 def exact(v,keys):must(type(v)is dict and set(v)==set(keys.split()),'exact navigation shortcut receipt schema')
 exact(j,'schema motion park probe recheck candidateOrdinal completed frequency ownedHwnd ownedPid frame peer accelerator selectedBefore selectedAfter before nativeBefore initialTips moveTick moveCount moveSucceeded afterMove sampleStartTick samples tipBeforeShot tipAfterShot shotBeforeTick shotAfterTick keyFocus keyBegin keyEnd keyAfter selectionTick')
 h=initial['ownedHwnd'];f=j['frequency'];p=j['peer'];frame=j['frame']
 must(j['schema']=='nav-shortcut-native-v57' and j['completed']is True and integer(h)and h>0 and integer(j['ownedHwnd'])and j['ownedHwnd']==h and integer(j['ownedPid'])and j['ownedPid']==pid and integer(f)and f>0 and f==agg.read(root,'app-ready.json')['frequency']and agg.geometry_exact(frame,initial['frame']),'actual same owned navigation window and frequency')
 safe_peer(p,pid,agg,'Nav1');must(p['type']=='ControlType.RadioButton'and p['enabled']is True and p['name']=='订阅' and j['accelerator']=='Ctrl+3'and j['selectedBefore']is False and j['selectedAfter']is True and action=={'visit':'1','shortcut':'Ctrl+3'},'actual localized accessible shortcut, not previously selected, actually selected')
 agg.absolute_peer(p,frame);must(agg.held_json_equal(p,anchor),'same actual navigation peer in original observation screenshot')
 must(navigation_neutral_park(j,root,p,pid,initial,armed,agg),'exact neutral title proof before original hover')
 x,y=navigation_candidate_proof(j,root,p,pid,initial,armed,agg)
 must(p['left']<x<p['left']+p['width'] and p['top']<y<p['top']+p['height'],'actual strict interior navigation hover point')
 c=j['before'];n=j['nativeBefore'];exact(c,'x y read keys');exact(n,'x y hit root foreground pid')
 must(all(integer(c[k])for k in ('x','y'))and c['read']is True and all(integer(n[k])for k in n)and(n['x'],n['y'],n['root'],n['foreground'],n['pid'])==(x,y,h,h,pid)and n['hit']>0,'actual same owned native point and cursor before motion')
 navigation_motion_proof(j,c,x,y,frame,f,agg)
 for key in ('afterMove','keyAfter'):review_physical_state(j[key],x,y,h,pid,agg)
 def tip(v):
  exact(v,'runtimeId pid type offscreen geometry nameMatches textMatches text')
  must(integer(v['pid'])and v['pid']==pid and v['type']=='ControlType.ToolTip' and v['offscreen']is False and type(v['runtimeId'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){0,31}',v['runtimeId']) and type(v['nameMatches'])is bool and type(v['textMatches'])is bool and(v['nameMatches']or v['textMatches'])and v['text']=='订阅 (Ctrl+3)','actual unique visible localized navigation ToolTip')
  g=v['geometry'];exact(g,'left top width height')
  must(all(agg.finite_coord(g[k])for k in g)and g['width']>0 and g['height']>0 and frame['left']<=g['left'] and frame['top']<=g['top'] and g['left']+g['width']<=frame['right'] and g['top']+g['height']<=frame['bottom'],'actual full finite same-frame tooltip bounds')
 def visible_tips(rows):
  must(type(rows)is list and len(rows)<=1,'at most one actual owned visible tooltip')
  for q in rows:
   exact(q,'runtimeId pid type offscreen enabled geometry')
   must(type(q['runtimeId'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){0,31}',q['runtimeId']) and integer(q['pid'])and q['pid']==pid and q['type']=='ControlType.ToolTip'and q['offscreen']is False and q['enabled']is True,'actual owned initial or current visible tooltip')
   if q['geometry']is not None:
    exact(q['geometry'],'left top width height');must(all(agg.finite_coord(v)for v in q['geometry'].values()) and q['geometry']['width']>0 and q['geometry']['height']>0,'actual finite recorded tooltip geometry')
  return rows[0] if rows else None
 initial_tip=visible_tips(j['initialTips']);retiring=initial_tip['runtimeId'] if initial_tip else None
 samples=j['samples'];must(type(samples)is list and 3<=len(samples)<=32,'bounded actual navigation tooltip samples')
 old=j['sampleStartTick'];must(integer(j['moveTick'])and integer(old)and armed['tick']<=j['moveTick']<=old,'actual hover after original stage arm and sample start')
 stability=0;since=0;last=None
 for i,r in enumerate(samples):
  exact(r,'tick state after visibleTips tip');tick=r['tick'];must(integer(tick)and old<=tick and (tick-j['sampleStartTick'])*1000<=2500*f,'actual bounded chronological nav hover samples')
  for k in ('state','after'):review_physical_state(r[k],x,y,h,pid,agg)
  v=r['tip'];visible=visible_tips(r['visibleTips'])
  if v is None:
   must(visible is None or retiring is not None and visible['runtimeId']==retiring,'only the exact prior tooltip may be pending; new unknown never accepted')
   if visible is None:retiring=None
   stability=0
  else:
   tip(v);must(visible is not None and visible['runtimeId']==v['runtimeId']and visible['geometry']==v['geometry'],'actual visible tooltip and exact positive proof agree')
   retiring=None
   if stability==0 or v!=last:since=tick;stability=0
   stability+=1
  eligible=stability>=3 and(tick-since)*1000>=150*f
  must(eligible is(i==len(samples)-1),'actual first stable intentional tooltip, no false positive')
  old=tick;last=v
 for k in ('tipBeforeShot','tipAfterShot'):tip(j[k]);must(j[k]==last,'exact unchanged tooltip through single optical capture')
 q=j['keyFocus'];exact(q,'pid runtimeId keyboardFocus hwnd');must(integer(q['pid'])and q['pid']==pid and integer(q['hwnd'])and q['hwnd']==h and q['keyboardFocus']is True and type(q['runtimeId'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){0,31}',q['runtimeId']),'actual owned keyboard focus immediately before real shortcut')
 seq=[old,j['shotBeforeTick'],j['shotAfterTick'],j['keyBegin'],j['keyEnd'],j['selectionTick'],done['tick']]
 must(all(integer(k)for k in seq)and seq==sorted(seq)and(j['selectionTick']-j['keyEnd'])*1000<=1500*f,'actual hover/capture/key/selected and original app completion chronology')
 shot(root,'feature-6-return-library-shortcut-hover',pid,agg,p)


def shot(root,sig,pid,agg,expected=None):
 p=agg.read(root,sig+'.uia.json');agg.eq(p['label'],sig,'shot identity')
 agg.typed_shot_frame(root,pid,p)
 agg.png(root,sig+'.png',p['sha256'],p['width'],p['height'])
 if expected is not None:agg.must(expected in p['peers'],'exact captured anchor')
 return p

def history(p,name,node,agg):
 r=by_name(p,name,agg);nodes=[x for x in r['nodes']if x['Name']==node];agg.must(len(nodes)==1,'exact history fixture node')
 h=[x for x in p['view']['history']if x['id']==r['Id']];agg.must(len(h)==1,'exact profile history owner')
 a=[x for x in h[0]['nodes'] if x['id']==nodes[0]['Id']];agg.must(len(a)==1,'exact history node ID')
 return a[0]

def events(tr,stage,kind):return [e for e in tr if e['kind']==kind and type(e.get('value'))is dict and e['value'].get('stage')==stage]
def event(tr,stage,kind,agg):
 e=events(tr,stage,'feature-'+kind)
 agg.must(len(e)==1,'exact feature event '+stage+'/'+kind)
 return e[0]
def validate_actions(tr,mode,stage,action,a,b,agg):
 armed=event(tr,stage,'arm',agg)
 agg.must(armed['value']=={'stage':stage,'action':action} and armed['tick']<=a['tick']<=b['tick'],'actual arm and completion chronology')
 c=b['counts'];agg.must(set(c)=={'started','ended','runs'},'exact actual action count fields')
 n=0 if action=='none' else 1
 exact_counts(c,{'started':n,'ended':n},agg)
 if not n:
  agg.must(not events(tr,stage,'feature-action-begin') and not events(tr,stage,'feature-action-end') and not events(tr,stage,'feature-run-gate'),'no invented user busy action')
  trueint(c['runs'],0,agg,'no actual busy run')
 else:
  start=event(tr,stage,'action-begin',agg);end=event(tr,stage,'action-end',agg)
  agg.must(a['tick']<=start['tick']<=end['tick']<=b['tick'] and start['value']==end['value']=={'stage':stage,'action':action},'exact actual handler action')
  runs=0 if stage in ('review-cancel','obsolete-blocked','discard') else 1
  trueint(c['runs'],runs,agg,'actual busy owner count')
  gate=events(tr,stage,'feature-run-gate')
  agg.must(len(gate)==runs and all(start['tick']<=e['tick']<=end['tick']and e['value']==start['value']for e in gate),'actual gated operation')

def verify_semantics(mode,stage,a,b,prior,ready,tr,agg):
 v=b['view'];before=a['view'];d=rows(b,'durable',agg);r0=rows(ready,'durable',agg)
 if mode=='failed-retry':
  expected={'first-failure':(1,1),'hidden-retry':(2,1),'stale-offer':(2,0),'new-failure':(3,1),'recover':(4,0)}
  requests,retry=expected[stage];trueint(v['requests'],requests,agg,'exact cumulative closed failed-only requests')
  trueint(v['retryCount'],retry,agg,'actual failed offer size')
  boolval(v['retryVisible'],bool(retry),agg,'actual failed-only visibility')
  boolval(v['retryEnabled'],bool(retry),agg,'actual failed-only action enabled')
  if retry:agg.eq(v['retryText'],'Retry only 1 failed subscriptions','exact failed-only button label')
  if stage=='hidden-retry':
   agg.must(by_name(b,'QA Bad',agg)['Id'] not in v['visibleRows'] and by_name(b,'QA Good',agg)['Id'] in v['visibleRows'],'actual hidden failure not dropped')
  if stage=='stale-offer':trueint(before['retryCount'],0,agg,'old retry retired on exact refreshed identity')
  if stage!='recover':same(ready,b,agg,('subscriptions.bin','app-routes.bin'))
  else:agg.eq(agg.identity(by_name(b,'QA Bad',agg)),agg.identity(by_name(ready,'QA Bad',agg)),'actual recovered same provider')
 elif mode=='history-owner':
  names={x['Name']for x in d.values()}
  agg.eq(names,BASE-({'QA Bad'}if stage=='delete-bad' else set()),'actual retained profile roster')
  good=history(b,'QA Good','fixed-main',agg)
  boolval(good['tested'],True,agg,'Good actual history remains tested');trueint(good['last'],33,agg,'Good actual retained result')
  if stage!='delete-bad':
   bad=history(b,'QA Bad','fixed-main',agg)
   agg.eq(good['id'],bad['id'],'actual colliding node IDs')
   if stage in ('probe-bad','held-supersede','obsolete-blocked','reconnect-probe'):
    if stage in ('held-supersede','obsolete-blocked'):boolval(bad['tested'],False,agg,'new reference cannot inherit history');agg.eq(bad['last'],None,'no invented obsolete result')
    else:boolval(bad['tested'],True,agg,'Bad actual result');trueint(bad['last'],77,agg,'Bad actual distinct history')
   else:boolval(bad['tested'],False,agg,'other subscription remains untested')
  want={'probe-good':6,'switch-bad':0,'probe-bad':3,'held-supersede':1,'obsolete-blocked':0,'reconnect-probe':3,'delete-bad':0}[stage]
  trueint(v['transport']['probes'],want,agg,'exact actual probe call count')
  if stage!='delete-bad':same(a,b,agg,('subscriptions.bin','app-routes.bin'))
  else:agg.must(set(d)==set(r0)-{by_name(ready,'QA Bad',agg)['Id']},'deleted exact Bad only')
 elif mode=='connection-draft':
  expected={'dirty-domain':(0,0,True),'missing-chain':(0,0,True),'save-fault':(0,0,True),'unconfirmed-stop':(1,0,True),'late-draft':(1,0,False),'valid':(0,1,True)}
  stop,connect,connected=expected[stage];exact_counts(v['transport'],{'stops':stop,'connects':connect,'probes':0},agg)
  boolval(v['connected'],connected,agg,'actual local endpoint state')
  trueint(v['port'],0,agg,'no real core port')
  boolval(v['sameInitialEndpoint'],stage not in ('late-draft','valid'),agg,'same actual previous synthetic endpoint unless completed stop')
  if stage in ('dirty-domain','missing-chain','save-fault'):same(a,b,agg)
  same(ready,b,agg,('subscriptions.bin','app-routes.bin'))
  if stage=='valid':agg.eq(b['durable']['preferences']['customDns'],'https://dns.example.invalid/dns-query','valid saved exact DNS')
 elif mode=='batch-delete':
  if stage!='acknowledged-observer':
   same(a,b,agg);agg.eq(set(d),set(r0),'no partial deletion')
   boolval(v['requiresReopen'],False,agg,'failed or canceled delete does not enter hold')
   agg.must(not events(tr,stage,'feature-delete-durable-ack'),'no acknowledged durable deletion on red/cancel/stale')
  else:
   agg.eq({x['Name']for x in d.values()},{'QA Good'},'exact atomic two-profile removal')
   boolval(v['requiresReopen'],True,agg,'post-ack observer failure blocks further writes')
   boolval(v['usable'],False,agg,'actual old view not usable')
   agg.must(agg.hashmap(a)['subscriptions.bin']!=agg.hashmap(b)['subscriptions.bin'],'actual one durable batch write')
   ack=event(tr,stage,'delete-durable-ack',agg);obs=event(tr,stage,'delete-observer-injected',agg)
   agg.must(ack['tick']<=obs['tick'] and {x['Name']for x in ack['value']['detail']['subjects']}=={'QA Bad','QA Local'},'exact acknowledged subjects before observer fault')
   same(a,b,agg,('app-routes.bin','preferences.bin'))
 elif mode=='receive-owner':
  expected={'held-old':(0,False,False),'preview-new':(1,True,True),'discard':(0,False,False),'preview-final':(1,True,True),'confirm-final':(0,False,False)}
  count,owned,confirm=expected[stage]
  trueint(v['receivePreviewCount'],count,agg,'actual receive preview count')
  boolval(v['receivePreviewOwned'],owned,agg,'actual preview reference owner')
  boolval(v['receiveConfirm'],confirm,agg,'actual preview confirmation enablement')
  trueint(v['receiveSelected'],count,agg,'actual selected receive preview')
  boolval(v['receiveBusy'],False,agg,'actual old caller completed')
  if stage=='held-old':
   boolval(v['receiveInputCorrectNew'],True,agg,'new invitation survives late old result')
   agg.must(v['receiveLinkLength']>0 and v['receiveCodeLength']==6 and hash64(v['receiveLinkSha256']),'sanitized current invite values')
   event(tr,stage,'receive-old-caller-cancel',agg)
  elif stage in ('preview-new','preview-final'):trueint(v['receiveLinkLength'],0,agg,'actual receive secret cleared');trueint(v['receiveCodeLength'],0,agg,'actual code cleared')
  if stage!='confirm-final':same(ready,b,agg);agg.eq(set(d),set(r0),'receive unconfirmed leaves vault unchanged')
  else:
   agg.eq({x['Name']for x in d.values()},BASE|{'QA Received'},'exact selected received provider')
   agg.eq(by_name(b,'QA Received',agg)['nodes'][0]['Name'],'received-node','actual received node')
   same(ready,b,agg,('app-routes.bin','preferences.bin'))
 elif mode=='import-ingress':
  desired={'form-anonymous':4,'paste-distinct':5,'paste-repeat':5,'named-first':6,'named-update':6,'invitation':6,'editable-paste':6}
  agg.must(len(d)==desired[stage] and set(r0)<=set(d),'actual additive imports retain every original provider')
  for k,v0 in r0.items():agg.eq(agg.durable_identity(d[k]),agg.durable_identity(v0),'import must not replace prior records')
  anonA=by_raw(b,'anon-a',agg)
  if stage!='form-anonymous':anonB=by_raw(b,'anon-b',agg);agg.must(anonA['Id']!=anonB['Id'],'actual distinct anonymous payload identities')
  if stage in ('named-first','named-update','invitation','editable-paste'):
   named=by_name(b,'QA Named',agg);agg.eq(named['nodes'][0]['Name'],'named-node','explicit upsert retained named identity')
  if stage=='named-update':
   old=by_name(a,'QA Named',agg);agg.eq(old['Id'],named['Id'],'explicit named import same identity')
   agg.must(old['payloadSha256']!=named['payloadSha256'],'actual named payload changed')
  if stage in ('paste-repeat','invitation','editable-paste'):same(a,b,agg);agg.eq(v['selected'],a['view']['selected'],'no unrelated exit selection')
  if stage=='invitation':agg.must(v['page']=='5' and v['receiveLinkLength']>0 and v['receiveCodeLength']==0 and v['receivePreviewCount']==0 and v['requests']==0,'invitation only opens actual receive input')
  if stage=='editable-paste':boolval(v['focusEditable'],True,agg,'actual ordinary focused paste')
 elif mode=='navigation-visits':
  expected={'seed-routes':'2','seed-settings':'3','rapid-switch':'2','return-routes':'2','return-settings':'3','return-library':'1'}
  agg.eq(v['page'],expected[stage],'actual page visit')
  same(a,b,agg)
  if stage in ('seed-routes','seed-settings'):
   agg.must(v['scrollable']>0 and v['vertical']>0 and abs(v['vertical']/v['scrollable']*100-(60 if stage=='seed-routes' else 40))<=1,'actual nontrivial native scroll')
  if stage=='rapid-switch':
   held=events(tr,stage,'feature-nav-dispatch-held')
   agg.eq([e['value']['detail']['count']for e in held],[1,2,3],'actual three held native callbacks')
   release=event(tr,stage,'nav-dispatch-release',agg);trueint(release['value']['detail']['count'],3,agg,'actual three release callbacks')
   changes=events(tr,stage,'feature-nav-change-view')
   agg.must(len(changes)==1 and changes[0]['value']['detail']['page']=='2','only current visit restores native viewport')
 elif mode in REOPEN:
  same(ready,b,agg);agg.eq(set(rows(ready,'durable',agg)),set(d),'fresh actual decoded predecessor')
  if mode=='batch-delete-reopen':agg.eq(rowset(b,agg),{'QA Good'},'fresh exact post-ack atomic deletion')
  elif mode=='receive-owner-reopen':agg.eq(rowset(b,agg),BASE|{'QA Received'},'fresh exactly received profile only')
  else:agg.must(len(d)==6 and by_raw(b,'anon-a',agg)['Id']!=by_raw(b,'anon-b',agg)['Id'] and by_name(b,'QA Named',agg)['nodes'][0]['Name']=='named-node','fresh exact add-only anonymous and named library')

def expected_reopened_preferences(mode,origin,ready,closed,agg):
 previous=origin['durable']['preferences'];expected=dict(previous)
 if mode=='import-ingress-reopen':
  v=origin['view'];fresh=ready['view'];named=by_name(origin,'QA Named',agg)
  agg.must(len(named['nodes'])==1 and named['nodes'][0]['Name']=='named-node' and v['selected']==named['Id'] and v['selectedRows']==[named['Id']] and v['fixedNode'] is None,'exact intended previously imported live exit selection (not stale stored choice)')
  agg.eq((fresh['selected'],fresh['fixedNode']),(v['selected'],v['fixedNode']),'exact restored prior live exit selectors')
  expected['subscriptionId']=v['selected'];expected['nodeId']=v['fixedNode']
  oldHash=agg.hashmap(origin)['preferences.bin']
  if previous['subscriptionId']!=expected['subscriptionId'] or previous['nodeId']!=expected['nodeId']:
   agg.must(closed['hashes']['preferences.bin']!=oldHash,'actual intended changed preference selection durably saved at normal close')
  # Actual close reads the live selector; prior chain and every non-exit
  # preference remain byte-semantically strict in this isolated import case.
  agg.eq((v['chainSubscription'],v['chainNode']),(previous['chainSubscriptionId'],previous['chainNodeId']),'prior live chain unchanged')
  agg.eq((fresh['chainSubscription'],fresh['chainNode']),(previous['chainSubscriptionId'],previous['chainNodeId']),'fresh live chain unchanged')
 agg.eq(ready['durable']['preferences'],expected,'actual exact reopened prior preferences, including only intended live exit selection at close')
 return True

def navigation_seed_proof(stage,row,a,b,root,pid,agg):
 must=agg.must;action=row['action'];v=b['view'];pre=action['preflight'];s=row['scroll'];want=60 if stage=='seed-routes' else 40
 must(type(action)is dict and set(action)=={'pane','requested','observed','preflight'} and type(pre)is dict and set(pre)=={'stage','pane','requested','scrollable','observedBefore','expansion'},'exact native seed and bounded preflight schema')
 agg.eq(pre,agg.read(root,'feature-nav-'+stage+'-preflight.json'),'exact actual pre-assert seed raw observation')
 must(pre['stage']==stage and pre['requested']==action['requested']==want and pre['scrollable'] is True and s['scrollable'] is True and agg.finite_coord(pre['observedBefore']) and 0<=pre['observedBefore']<=100,'actual real vertically scrollable seed, not invented span')
 for p in (pre['pane'],action['pane'],s['pane']):
  safe_peer(p,pid,agg,'TypedQaScroll');must(p['type']=='ControlType.Pane' and p['enabled']is True,'actual owned enabled common page ScrollViewer');agg.peer_geometry(p)
 must(len({p['runtimeId'] for p in (pre['pane'],action['pane'],s['pane'])})==1 and agg.finite_coord(action['observed']) and abs(action['observed']-want)<=1,'same actual pane and settled requested percent')
 if stage=='seed-routes':
  e=pre['expansion'];must(type(e)is dict and set(e)=={'peer','before','after'} and e['before']in ('Collapsed','Expanded') and e['after']=='Expanded','actual existing route expander opened or already expanded')
  q=e['peer'];safe_peer(q,pid,agg,'TypedQaDomainExpander');must(q['type']=='ControlType.Button' and q['enabled']is True and q['name']=='自订域名 / IP 规则' and q['runtimeId']!=pre['pane']['runtimeId'],'exact owned localized semantic domain expander')
  hp=agg.held_viewport_proof(q,pid,True,agg.viewport(root,pid));must(hp['probeRow']['pane']['runtimeId']==pre['pane']['runtimeId'],'exact expanded target belongs to same seed ScrollViewer')
  must(a['view']['domainExpanded'] is (e['before']=='Expanded') and v['domainExpanded'] is True,'actual same app-owned WinUI expansion state')
 else:must(pre['expansion'] is None and v['domainExpanded'] is True,'no unrelated expansion action, prior route expander preserved')
 must(agg.finite_coord(v['scrollable']) and agg.finite_coord(v['vertical']) and v['scrollable']>0 and v['vertical']>0 and abs(v['vertical']/v['scrollable']*100-want)<=1,'actual app nonzero span and offset independently match UIA')
 return True

def measured_navigation_trace(tr,stage_proofs,agg):
 must=agg.must
 visits=[e for e in tr if e['kind']=='feature-nav-visit']
 must(type(visits)is list and [e['value']['detail']['generation']for e in visits]==list(range(1,len(visits)+1)) and all(type(e['value']['detail']['generation'])is int for e in visits),'exact actual reference-monotonic navigation visits')
 wantStages={'':'1','seed-routes':'2','seed-settings':'3','rapid-switch':'2','return-settings':'3','return-library':'1'}
 wantVisit=[('', '1'),('seed-routes','2'),('seed-settings','3'),('rapid-switch','2'),('rapid-switch','3'),('rapid-switch','2'),('return-settings','3'),('return-library','1')]
 must([(e['value']['stage'],e['value']['detail']['page'])for e in visits]==wantVisit,'actual exactly original navigation sequence')
 byStage={}
 for e in visits:
  detail=e['value']['detail'];must(type(detail)is dict and set(detail)=={'page','offset','generation'}and agg.finite_coord(detail['offset']) and detail['offset']>=0,'actual bounded stored offset/reference')
  byStage[e['value']['stage']]=e
 must(byStage['rapid-switch']['value']['detail']['offset']==stage_proofs['seed-routes']['view']['vertical'] and byStage['return-settings']['value']['detail']['offset']==stage_proofs['seed-settings']['view']['vertical'],'actual exact restored prior measured seed offsets (not wrong prior page range)')
 checks=[e for e in tr if e['kind']=='feature-nav-layout-measured'];changes=[e for e in tr if e['kind']=='feature-nav-change-view'];acks=[e for e in tr if e['kind']=='feature-nav-restore-ack']
 must(len(changes)==len(acks)==len(byStage)==6 and [e['value']['stage']for e in changes]==list(wantStages) and [e['value']['stage']for e in acks]==list(wantStages),'actual one measured change and real offset acknowledgement per current visit')
 for stage,page in wantStages.items():
  visit=byStage[stage];v=visit['value']['detail'];gen=v['generation']
  mm=[e for e in checks if e['value']['stage']==stage]
  must(1<=len(mm)<=3 and [e['value']['detail']['check']for e in mm]==list(range(1,len(mm)+1)),'actual bounded layout-only retries')
  for i,e in enumerate(mm):
   q=e['value']['detail'];must(type(q)is dict and set(q)=={'page','generation','check','ready','pageVisible','contentIsStack','ownsVisit','requested','target','pageHeight','stackHeight','extentHeight','viewportHeight','scrollableHeight','verticalPadding','zoom'} and q['page']==page and type(q['generation'])is int and q['generation']==gen and type(q['check'])is int and q['check']==i+1 and type(q['ready'])is bool and all(type(q[k])is bool for k in ('pageVisible','contentIsStack','ownsVisit')) and all(agg.finite_coord(q[k])for k in ('requested','pageHeight','stackHeight','extentHeight','viewportHeight','scrollableHeight','verticalPadding','zoom')) and q['requested']==v['offset'],'exact actual current visit and independently measured layout values')
   coherent=(q['pageVisible'] is True and q['contentIsStack'] is True and q['ownsVisit'] is True and q['pageHeight']>0 and q['stackHeight']>0 and q['extentHeight']>=0 and q['viewportHeight']>0 and q['scrollableHeight']>=0 and q['verticalPadding']>=0 and abs(q['zoom']-1)<=.001 and min(abs(q['stackHeight']-q['pageHeight']),abs(q['stackHeight']-max(q['pageHeight'],q['viewportHeight'])))<=1 and abs(max(0,q['extentHeight']-q['viewportHeight'])-q['scrollableHeight'])<=1 and min(abs(q['extentHeight']-q['stackHeight']),abs(q['extentHeight']-max(q['stackHeight'],q['viewportHeight'])))<=q['verticalPadding']+1)
   must(q['ready'] is coherent,'actual ready result equals every independently recomputed coherent sample')
   must(q['ready'] is (i==len(mm)-1),'actual exactly final coherent ready measurement only')
   if q['ready']:must(coherent and agg.finite_coord(q['target']) and q['target']==min(q['requested'],q['scrollableHeight']),'exact measured current new span and coherent clamped target')
   else:must(q['target'] is None,'no fabricated earlier target')
  if stage=='rapid-switch':
   held=[e for e in tr if e['kind']=='feature-nav-dispatch-held' and e['value']['stage']==stage];release=event(tr,stage,'nav-dispatch-release',agg)
   must(len(held)==3 and [e['value']['detail']['count'] for e in held]==[1,2,3] and held[0]['tick']<=held[1]['tick']<=held[2]['tick']<=release['tick']<=mm[0]['tick'],'actual three held visits all released before owned current measured restore')
  final=mm[-1]['value']['detail'];c=next(e for e in changes if e['value']['stage']==stage);a=next(e for e in acks if e['value']['stage']==stage)
  cd=c['value']['detail'];ad=a['value']['detail']
  must(type(cd)is dict and set(cd)=={'page','generation','offset','requested','before','measuredSpan','currentSpan'} and cd['page']==page and type(cd['generation'])is int and cd['generation']==gen and all(agg.finite_coord(cd[k])for k in ('offset','requested','before','measuredSpan','currentSpan')) and cd['requested']==v['offset'] and cd['offset']==final['target'] and cd['measuredSpan']==final['scrollableHeight'] and abs(cd['currentSpan']-cd['measuredSpan'])<=1,'actual requested ChangeView based on same measured current span, not stale range')
  must(type(ad)is dict and set(ad)=={'page','generation','target','observed','span','unmatchedFinalViews'} and ad['page']==page and type(ad['unmatchedFinalViews'])is int and 0<=ad['unmatchedFinalViews']<=4 and type(ad['generation'])is int and ad['generation']==gen and all(agg.finite_coord(ad[k])for k in ('target','observed','span')) and ad['target']==cd['offset'] and abs(ad['observed']-ad['target'])<=.5 and abs(ad['span']-cd['currentSpan'])<=1 and visit['tick']<=mm[0]['tick']<=mm[-1]['tick']<=c['tick']<=a['tick'],'actual acknowledged current real target and same span in causal order')
  if stage in ('rapid-switch','return-settings','return-library'):
   q=stage_proofs[stage]['view'];must(q['navGeneration']==gen and type(q['navGeneration'])is int and q['navRestorePending'] is False and abs(q['vertical']-ad['observed'])<=.5 and abs(q['scrollable']-ad['span'])<=1,'actual final app stage measures current acknowledged viewport')
 must(sum(len([e for e in checks if e['value']['stage']==stage])for stage in wantStages)==len(checks),'no stale/unrelated measured restore')
 for stage,p in stage_proofs.items():
  gen=byStage['rapid-switch' if stage=='return-routes' else stage]['value']['detail']['generation']
  must(type(p['view']['navGeneration'])is int and p['view']['navGeneration']==gen and p['view']['navRestorePending'] is False,'exact final current generation, no pending automatic restoration')
 return True

def check(root,case,pid,mode,loc,layout,theme,agg):
 ready=agg.read(root,'app-ready.json');v=state(ready,mode,loc,layout,theme,agg)
 agg.eq(ready['mode'],mode,'actual mode ready')
 initial=agg.viewport(root,pid)
 agg.typed_ready_peer(root,pid)
 if mode not in REOPEN:
  agg.eq(rowset(ready,agg),BASE,'fresh three synthetic fixture profiles')
  if mode=='history-owner':
   a=by_name(ready,'QA Good',agg);b=by_name(ready,'QA Bad',agg);agg.must(a['Id']!=b['Id'] and a['nodes'][0]['Id']==b['nodes'][0]['Id'],'deliberately shared node identity but distinct profile identity')
  else:agg.pref_semantics(ready)
 else:
  source='typed-'+mode[:-7]+'-en-wide';source_root=root.parent/source
  proof=agg.read(root,'reopen-parent-proof.json')
  agg.must(proof['sourceCase']==source and proof['targetCase']==case and proof['sourceMode']==mode[:-7] and agg.yes(proof['normalDrainVerified']),'actual verified predecessor identity')
  for k,n in [('postCloseSHA256','post-close-durable-hashes.json'),('appFinalSHA256','app-process-final.json')]:
   agg.eq(proof[k],agg.digest(agg.safe_file(source_root,n)),'actual exact predecessor proof bytes')
  agg.eq(proof['driverSHA256'],agg.digest(agg.safe_file(root.parent,source+'-driver.owned-process.json')),'actual predecessor driver drain bytes')
  final_signal=f'feature-{len(SPECS[mode[:-7]][3])}-{SPECS[mode[:-7]][3][-1][0]}'
  origin=agg.read(source_root,'app-'+final_signal+'.json')
  closed=agg.read(source_root,'post-close-durable-hashes.json')
  agg.eq(agg.hashmap(ready),closed['hashes'],'fresh exact three encrypted prior pins')
  agg.eq({k:agg.durable_identity(r)for k,r in rows(ready,'durable',agg).items()},{k:agg.durable_identity(r)for k,r in rows(origin,'durable',agg).items()},'actual reopened all predecessor profile contents')
  expected_reopened_preferences(mode,origin,ready,closed,agg)
  agg.eq(ready['durable']['routes'],origin['durable']['routes'],'actual reopened prior decoded rules')
 tr=agg.trace(root,'typed-refresh-native-trace.jsonl')
 agg.must(type(tr)is list and tr and all(type(e)is dict and set(e)=={'kind','tick','operation','value'}and agg.int_is(e['operation'])and agg.int_is(e['tick'])for e in tr),'exact actual feature trace schema')
 lifecycle={'fresh-synthetic-seed','initial-system-proxy-recover-skipped','runtime-recovery-skipped','disconnect-system-proxy-recover-skipped','closed-http-handler','ambient-network-check-suppressed'}
 actionKinds={'feature-arm','feature-action-begin','feature-action-end','feature-run-gate','feature-delete-reviewed','feature-delete-decision','feature-delete-ui-result','feature-delete-durable-ack','feature-delete-observer-injected','feature-probe-entered','feature-probe-returned','feature-synthetic-endpoint','feature-node-session-ready','feature-model-connect-entry','feature-model-stop-entry','feature-model-stop-released','feature-connect-validated','feature-receive-listener-created','feature-receive-fetch-entered','feature-receive-decrypted','feature-receive-old-caller-cancel','feature-receive-listeners-drained','feature-clipboard-armed','feature-nav-visit','feature-nav-view-changed','feature-nav-change-view','feature-nav-dispatch-held','feature-nav-dispatch-release','feature-nav-layout-measured','feature-nav-restore-ack'}
 # Old closed refresh events must also remain actual typed refresh evidence.
 refreshKinds={'refresh-begin','request-start','request-returned','review-phase','real-vault-replacement-acknowledged','actual-row-report-retired','actual-row-report','actual-review-decision'}
 # The retry operation uses the actual existing named trace kinds; all other modes remain transport-free except exact owned loopback/probe hooks above.
 for e in tr:
  agg.must(e['kind'] in lifecycle|actionKinds|(refreshKinds if mode=='failed-retry' else {'review-phase','actual-review-decision','real-vault-replacement-acknowledged','feature-actual-named-review'} if mode=='import-ingress' else set())|({'actual-reference-superseded-by-fresh-vault-reread'} if mode in ('failed-retry','history-owner','batch-delete') else set()),'unknown feature trace event '+e['kind'])
 agg.must(not any(e['kind']=='forbidden-real-call' for e in tr),'no real ambient transport')
 for k in ('initial-system-proxy-recover-skipped','runtime-recovery-skipped','closed-http-handler'):
  agg.must(sum(e['kind']==k for e in tr)==1,'actual lifecycle '+k)
 if mode not in REOPEN:agg.must(sum(e['kind']=='fresh-synthetic-seed'for e in tr)==1,'fresh actual synthetic seed')
 else:agg.must(not any(e['kind']=='fresh-synthetic-seed'for e in tr),'no reseeding reopened profile')
 check=agg.read(root,'feature-checks.json');agg.eq(check['mode'],mode,'driver mode')
 stages=SPECS[mode][3];ledger=check['rows'];agg.must(type(ledger)is list and len(ledger)==len(stages),'all actual driver stage entries')
 prior=ready;stage_proofs={}
 for i,((stage,action),row) in enumerate(zip(stages,ledger),1):
  sig=f'feature-{i}-{stage}'
  agg.must(row['stage']==stage and row['signal']==sig and agg.int_is(row['ordinal']) and row['ordinal']==i and type(row['action'])is dict and row['action'],'actual driver action evidence')
  a=agg.read(root,'app-'+sig+'-armed.json');b=agg.read(root,'app-'+sig+'.json')
  for p in (a,b):
   agg.must(p['stage']==stage and p['action']==action and agg.int_is(p['ordinal']) and p['ordinal']==i and agg.int_is(p['tick']) and p['tick']>0,'exact app stage/ordinal/real tick')
   state(p,mode,loc,layout,theme,agg,stage=='acknowledged-observer' and p is b)
  agg.must(a['tick']<=b['tick'],'actual action timeline')
  boolval(b['view']['busy'],False,agg,'actual no unfinished busy owner')
  validate_actions(tr,mode,stage,action,a,b,agg)
  verify_semantics(mode,stage,a,b,prior,ready,tr,agg)
  if mode=='import-ingress' and stage in ('paste-distinct','paste-repeat','invitation'):
   import_selected_paste_proof(row['action'],root,pid,stage,a,b,tr,agg)
  if mode=='import-ingress' and stage in ('form-anonymous','named-first','named-update','editable-paste'):
   import_form_open_proof(row['action'],root,pid,stage,a,b,tr,agg)
  if mode=="import-ingress" and stage=="named-update":
   from verify_extended_native import check_review_capture
   c=check_review_capture(root,row["action"]["review"],"legacy-named-update",pid,by_name(a,"QA Named",agg),by_name(b,"QA Named",agg),agg)
   phase=[(i,e)for i,e in enumerate(tr)if e["kind"]=="review-phase"]
   actual=[(i,e)for i,e in enumerate(tr)if e["kind"]=="feature-actual-named-review"]
   decision=[(i,e)for i,e in enumerate(tr)if e["kind"]=="actual-review-decision"]
   ack=[(i,e)for i,e in enumerate(tr)if e["kind"]=="real-vault-replacement-acknowledged"]
   agg.must(all(len(x)==1 for x in (phase,actual,decision,ack))and phase[0][0]<actual[0][0]<decision[0][0]<ack[0][0] and phase[0][1]["value"]=={"name":"QA Named","before":1,"after":1}and agg.held_json_equal(actual[0][1]["value"],c)and decision[0][1]["value"]=={"name":"QA Named","confirmed":True}and ack[0][1]["value"]=={"Id":by_name(b,"QA Named",agg)["Id"],"Name":"QA Named"},"actual exact mandatory named replacement review, choice and durable acknowledgement")
  safe_peer(row['anchor'],pid,agg)
  shot(root,sig,pid,agg,row['anchor'])
  expected_result='FeatureReceivePreview' if mode=='receive-owner' and stage in ('preview-new','preview-final') else 'FeatureRetry' if mode=='failed-retry' and stage in ('first-failure','hidden-retry','new-failure')else None
  if expected_result:
   rp=row['resultPeer'];safe_peer(rp,pid,agg,expected_result);rs=shot(root,sig+'-result',pid,agg,rp);agg.held_viewport_proof(rp,pid,True,initial);agg.held_screenshot_proof(rs,rp,pid,True,initial)
  else:agg.eq(row['resultPeer'],None,'no invented result screenshot')
  if stage in CONCURRENT:
   inject=agg.read(root,'app-'+sig+'-injected.json')
   agg.must(inject['stage']==stage and agg.int_is(inject['tick'])and a['tick']<=inject['tick']<=b['tick'],'actual bounded concurrent injected action')
  if stage in HELD:
   held=agg.read(root,'app-feature-held-'+HELD[stage]+'.json')
   agg.must(held['stage']==stage and agg.int_is(held['tick']) and a['tick']<=held['tick']<=inject['tick'],'actual real interleaving entered before release')
  if stage in DELETE:
   ac=row['action'];agg.must(type(ac['selected'])is list and len(ac['selected'])==(1 if stage=='delete-bad' else 2) and len({p['runtimeId']for p in ac['selected']})==len(ac['selected']),'exact distinct visible selected delete subjects')
   for p in ac['selected']+ [ac['title'],ac['body'],ac['decision']]:safe_peer(p,pid,agg)
   agg.must(ac['title']['type']==ac['body']['type']=='ControlType.Text' and ac['decision']['type']=='ControlType.Button','actual semantic review peers')
   boolval(ac['confirm'],stage!='review-cancel',agg,'actual reviewed decision')
   rev=shot(root,sig+'-review',pid,agg)
   agg.eq(rev['peers'],[ac['title'],ac['body'],ac['decision']],'actual exact visible delete review')
   reviewed=event(tr,stage,'delete-reviewed',agg)['value']['detail']['subjects']
   names={'QA Bad'}if stage=='delete-bad'else {'QA Good','QA Bad'}if stage=='referenced'else {'QA Bad','QA Local'}
   agg.eq({x['Name']for x in reviewed},names,'actual selected submitted delete subjects')
   agg.eq({x['Id']for x in reviewed},{by_name(a,n,agg)['Id']for n in names},'actual selected stable delete identity')
   boolval(event(tr,stage,'delete-decision',agg)['value']['detail']['confirmed'],stage!='review-cancel',agg,'actual modal confirmation')
  if mode=='navigation-visits':
   if stage=='return-library':navigation_shortcut_proof(root,pid,initial,a,b,row['action'],row['anchor'],agg)
   s=row['scroll'];safe_peer(s['pane'],pid,agg,'TypedQaScroll')
   agg.must(type(s)is dict and set(s)=={'pane','observed','scrollable'} and type(s['scrollable'])is bool and s['pane']['type']=='ControlType.Pane' and s['pane']['enabled']is True,'actual current page scroll provider')
   if stage in ('seed-routes','seed-settings'):navigation_seed_proof(stage,row,a,b,root,pid,agg)
   if stage in ('seed-routes','return-routes','rapid-switch','seed-settings','return-settings'):
    want=60 if stage in ('seed-routes','return-routes','rapid-switch')else 40
    agg.must(s['scrollable'] is True and agg.finite_coord(s['observed'])and abs(s['observed']-want)<=1,'actual UIA restored page-specific scroll')
    agg.must(b['view']['domainExpanded'] is True and agg.finite_coord(b['view']['scrollable']) and agg.finite_coord(b['view']['vertical']) and b['view']['scrollable']>0 and b['view']['vertical']>0 and abs(b['view']['vertical']/b['view']['scrollable']*100-want)<=1,'actual app restored actual expanded geometry and exact per-page scroll ratio')
  else:agg.eq(row['scroll'],None,'no unrelated scroll claim')
  stage_proofs[stage]=b;prior=b
 if mode=='navigation-visits':measured_navigation_trace(tr,stage_proofs,agg)
 if mode=='receive-owner':
  x=event(tr,'confirm-final','receive-listeners-drained',agg)
  agg.must(x['value']['detail']=={'count':3,'allDrained':True},'exact owned receive servers drained')
  for k in ('receive-listener-created','receive-fetch-entered','receive-decrypted'):
   agg.must(sum(e['kind']=='feature-'+k for e in tr)==3,'exact three owned loopback '+k)
 if mode=='failed-retry':
  for i in range(1,5):
   op=agg.read(root,f'app-operation-{i}.json')
   agg.must(op['operation']==i and op['view']['requests']==i,'actual original refresh receipt retained')
 complete=agg.read(root,'app-feature-complete.json')
 agg.eq(complete['mode'],mode,'exact feature final mode')
 exact_counts(complete,{'stages':len(stages),'forbidden':0,'traceFailures':0,'requests':4 if mode=='failed-retry'else 0},agg)
 closed=agg.read(root,'post-close-durable-hashes.json')
 agg.must(closed['caseName']==case and closed['mode']==mode and agg.yes(closed['synthetic'])and agg.yes(closed['drained'])and agg.yes(closed['actualJobDrain'])and set(closed['hashes'])==set(agg.FILES)and all(hash64(x)for x in closed['hashes'].values()),'actual normal close and safe durable proof')
 for k in ('subscriptions.bin','app-routes.bin'):agg.eq(closed['hashes'][k],agg.hashmap(prior)[k],'actual final closed vault and route unchanged after recorded stage')
 agg.check_ipc_signals(root,sigs(mode))
 return {'mode':mode,'stages':len(stages),'requests':complete['requests'],'exactOwnedFrames':len(stages),'privatePayloadFilesExported':0}

def self_test(agg):
 import copy
 # Independently exercise actual validator functions against synthetic proof
 # shapes; never call these native GUI or actual user validation.
 cases=[('failed-retry','first-failure','refresh',1),('history-owner','obsolete-blocked','node-probe',0),
 ('connection-draft','late-draft','reconnect',1),('batch-delete','review-cancel','delete',0),('receive-owner','discard','discard-receive',0),
 ('import-ingress','editable-paste','none',0),('navigation-visits','rapid-switch','none',0)]
 negatives=0
 def reject(call):
  nonlocal negatives
  try:call()
  except (ValueError,KeyError,TypeError,IndexError):negatives+=1;return
  raise AssertionError('strict feature control false pass')
 for mode,stage,action,runs in cases:
  value={'stage':stage,'action':action}
  n=0 if action=='none'else 1
  tr=[{'kind':'feature-arm','tick':10,'value':value}]+([{'kind':'feature-action-begin','tick':22,'value':value}]+([{'kind':'feature-run-gate','tick':23,'value':value}]if runs else [])+[{'kind':'feature-action-end','tick':24,'value':value}]if n else [])
  a={'tick':20};b={'tick':30,'counts':{'started':n,'ended':n,'runs':runs}}
  validate_actions(tr,mode,stage,action,a,b,agg)
  for k in b['counts']:
   bad=copy.deepcopy(b);bad['counts'][k]=bool(b['counts'][k]);reject(lambda:validate_actions(tr,mode,stage,action,a,bad,agg))
   bad=copy.deepcopy(b);bad['counts'][k]+=1;reject(lambda:validate_actions(tr,mode,stage,action,a,bad,agg))
  bad=copy.deepcopy(tr);bad[0]['tick']=31;reject(lambda:validate_actions(bad,mode,stage,action,a,b,agg))
  bad=copy.deepcopy(tr);bad.append(copy.deepcopy(bad[0]));reject(lambda:validate_actions(bad,mode,stage,action,a,b,agg))
  bad=copy.deepcopy(tr);bad[0]['value']={'stage':'wrong','action':action};reject(lambda:validate_actions(bad,mode,stage,action,a,b,agg))
 for m,spec in SPECS.items():
  required,allowed=roster(m);agg.must(len(required)==len(set(required)) and len(allowed)==len(set(allowed))and set(required)-{'parent-case-proof.json','reopen-parent-proof.json'}<=set(allowed),'exact finite feature copy roster')
  agg.must(not any('private-'in n or n.endswith(('.bin','.pending'))for n in allowed),'no private fixture data in exported receipt')
  signals=sigs(m);agg.must(len(signals)==1+3*len(spec[3])+sum(s in CONCURRENT for s,_ in spec[3])+(4 if m=='navigation-visits' else 0),'exact feature IPC roster')
 print(f'FEATURE STRICT SYNTHETIC CONTROLS PASS; {len(cases)} positive action shapes, {negatives} negatives, 10 finite rosters; native unexecuted')
