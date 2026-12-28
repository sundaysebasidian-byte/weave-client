"""Strict synthetic-settings native raw gate. No actual runner output is
manufactured; self-test uses pure shapes only."""
import copy, math
from verify_knot_lifecycle import geometry, box_to_screen, finite_rect, contains, equal_rect, stable_layout_suffix, exact, number, identity
NAMES=['cidr-short-v4','cidr-scoped-v6','cidr-valid-pair','cidr-after-valid','dns-query','dns-bracket','dns-valid','dns-zone','dns-reconnect','dns-disconnect']
GOOD_RULES='IP-CIDR,192.0.2.7/24,DIRECT\nIP-CIDR6,2001:db8::7/64,PROXY,no-resolve'
GOOD_DNS='https://resolver.invalid/dns%3Fquery%23tag'
VALUES=['IP-CIDR,127.1/8,DIRECT','IP-CIDR6,fe80::1%3/64,DIRECT',GOOD_RULES,'IP-CIDR,192.0.2.1/+24,DIRECT',
        'https://resolver.invalid/dns-query?discarded=1','https://[::1]foo','  '+GOOD_DNS+'  ','tls://[fe80::1%25bad%2fzone]','https://resolver.invalid/%zz',None]
def must(x,m):
 if not x:raise ValueError(m)
def integer(x):return type(x)is int
def normalize(s):
 must(type(s)is str,'actual text');return s.replace('\r\n','\n').replace('\r','\n')
def action(i):return 'domain-save' if i<4 else 'reconnect' if i==8 else 'disconnect' if i==9 else 'connect'
def message(i,loc):
 en=loc=='en'
 if i==2:return 'Saved 2 rules. Reconnect to apply.' if en else '已保存 2 条规则，重新连接后生效'
 if i<4:return 'Line 1: Invalid rule IP subnet.' if en else '第 1 行：规则 IP 网段无效'
 if i==6:return 'Synthetic transport fenced after actual DNS validation.'
 if i==9:return 'Local core stopped. Check that system networking has recovered.' if en else '已停止本地内核。请确认系统网络已恢复。'
 return 'Custom DNS must be a valid HTTPS or TLS address.' if en else '自订 DNS 必须是有效的 HTTPS 或 TLS 地址'
def stageproof(x,i,loc):
 must(x['stage']==NAMES[i] and integer(x['ordinal'])and x['ordinal']==i+1 and x['action']==action(i)and x['message']==message(i,loc),'exact actual settings operation')
 must(x['committed']==(GOOD_RULES if i>=2 else '') and x['cidrDraft']==(VALUES[i] if i<4 else GOOD_RULES),'actual committed vs draft CIDR')
 want_dns=(VALUES[i] if 4<=i<=8 else VALUES[8] if i==9 else '')
 must(integer(x['dnsIndex']) and x['dnsIndex']==(3 if i>=4 else 0) and x['dnsDraft']==want_dns,'actual UI DNS selection/draft')
 must(x['connected'] is (i==8) and x['sameEndpoint']is(i==8) and integer(x['port'])and x['port']==0 and x['sampling']is False and x['busy']is False,'actual preserved owned reconnect endpoint / closed transport')
 e={'actionStarted':1,'actionCompleted':1,'modelEntries':int(i==6),'validations':int(i==6),'disconnects':int(i==9),'allowedRuns':int(i>=4)}
 for k,v in e.items():must(integer(x[k])and x[k]==v,'actual exact handler/fence count '+k)
 must(x['page']==('2' if i<4 else '0' if i in (6,9) else '3'),'actual UI navigation')
 if i in (4,5,7,8):must(x['focused'] in ('Programmatic','Keyboard','Pointer'),'actual focus state')
 v=x['view'];must(v['message']==x['message'] and v['busy']is False and all(integer(v[k]) and v[k]==0 for k in ('requests','forbidden','traceFailures')) and integer(x['tick'])and x['tick']>0,'actual safe app observation')
 pref=x['durable']['preferences']
 must(integer(pref['dns']) and pref['dns']==(3 if i>=6 else 0) and pref['customDns']==(GOOD_DNS if i>=6 else '') and normalize(pref['domainRules'])==(GOOD_RULES if i>=2 else ''),'actual durable committed settings vs invalid draft')
 return e
FOCUSED_STAGES={4,5,7,8}
def box(b):
 must(type(b)is dict and set(b)=={'x','y','width','height'} and all(number(b[k])for k in b) and b['width']>0 and b['height']>0,'actual finite DNS XAML box')
 return (b['x'],b['y'],b['x']+b['width'],b['y']+b['height'])
def app_key(s):return {k:v for k,v in s.items()if k!='tick'}
def app_focus_sample(s,x,sig,pid,initial):
 must(type(s)is dict and set(s)=={'signal','ordinal','tick','processId','hwnd','page','sameVisit','dnsIndex','draft','focus','message','toastVisible','scale','zoom','offset','scrollableHeight','scrollAncestor','presenterCount','root','presenter','editor','toast','messageText','dismiss'} and
     s['signal']==sig and integer(s['ordinal'])and s['ordinal']==x['ordinal'] and integer(s['tick'])and s['tick']>0 and integer(s['processId'])and s['processId']==pid and
     integer(s['hwnd'])and s['hwnd']==initial['ownedHwnd'] and s['page']=='3' and s['sameVisit']is True and integer(s['dnsIndex'])and s['dnsIndex']==3 and s['draft']==x['dnsDraft'] and
     s['focus']in ('Keyboard','Programmatic','Pointer') and s['message']==x['message'] and s['toastVisible']is True,'actual same invalid draft, focus, visible toast, visit and stage token')
 must(number(s['scale'])and s['scale']>0 and number(s['zoom'])and abs(s['zoom']-1)<.001 and number(s['offset']) and number(s['scrollableHeight']) and
      0<=s['offset']<=s['scrollableHeight'] and s['scrollAncestor']is True and integer(s['presenterCount'])and s['presenterCount']==1,'actual unique unzoomed DNS scroll presenter and offset')
 r,p,e,t,m,d=(box(s[k])for k in ('root','presenter','editor','toast','messageText','dismiss'))
 clip=(max(r[0],p[0]),max(r[1],p[1]),min(r[2],p[2]),min(r[3],p[3]));inset=2/s['scale']
 return (clip[0]<clip[2] and clip[1]<clip[3] and contains(clip,e,inset) and contains(r,t) and contains(t,m) and contains(t,d) and e[3]+inset<=t[1])
def check_app_focus(x,row,post,sig,pid,initial,freq):
 samples=x['focusSettle'];must(type(samples)is list and 3<=len(samples)<=20,'actual DNS app focus settle roster')
 for v in samples:app_focus_sample(v,x,sig,pid,initial)
 end=stable_layout_suffix(samples,app_key,lambda v:v['tick'],freq)
 must(app_focus_sample(end,x,sig,pid,initial)and end['tick']<=x['tick'],'actual settled visible editor fully clear of visible error toast')
 must(app_focus_sample(post,x,sig,pid,initial)and exact(app_key(end),app_key(post)) and integer(row['focusPostTick'])and row['focusPostTick']==post['tick'] and
      post['tick']>=row['captureTick'],'actual same app field, focus, visible toast and layout after ACK')
 return end
def peer_box(p):
 must(all(number(p[k])for k in ('left','top','width','height')) and p['width']>0 and p['height']>0,'actual DNS physical peer extent')
 return (p['left'],p['top'],p['left']+p['width'],p['top']+p['height'])
def focus_key(f,agg):
 return {**{k:v for k,v in f.items()if k not in ('tick','view')},'view':agg.held_row_signature(f['view'])}
def driver_focus_sample(f,x,sig,pid,initial,app,agg):
 must(type(f)is dict and set(f)=={'view','chain','actualFocused','focusedRuntimeId','signal','ordinal','value','message','dismiss','geometry','tick','mapped','fit'}and
      f['actualFocused']is True and type(f['chain'])is list and 1<=len(f['chain'])<=20 and f['signal']==sig and integer(f['ordinal'])and f['ordinal']==x['ordinal'] and
      f['value']==x['dnsDraft'] and integer(f['tick'])and f['tick']>0 and type(f['fit'])is bool,'actual keyboard focus ancestor chain')
 view=f['view'];peer=view['peer'];mp=f['message'];dismiss=f['dismiss'];g=f['geometry']
 must(peer['id']=='TypedQaCustomDns'and peer['type']=='ControlType.Edit'and peer['pid']==pid and view['ownedHwnd']==initial['ownedHwnd']and exact(view['frame'],initial['frame'])and
      peer['enabled']is True,'actual original owned DNS input')
 agg.held_row_check(view,peer,True,pid)
 must(f['chain'][0]['runtimeId']==f['focusedRuntimeId']and f['chain'][-1]['runtimeId']==peer['runtimeId']and all(q['pid']==pid and identity(q['runtimeId'])for q in f['chain'])and
      len({q['runtimeId']for q in f['chain']})==len(f['chain']),'actual keyboard focus descends from owned input')
 must(mp['id']=='TypedQaMessage' and mp['type']=='ControlType.Text'and mp['name']==x['message']and dismiss['id']=='MessageClose'and dismiss['type']=='ControlType.Button'and
      dismiss['name']==('Dismiss'if x['message']==message(x['ordinal']-1,'en')else'关闭提示') and dismiss['enabled']is True and len({peer['runtimeId'],mp['runtimeId'],dismiss['runtimeId']})==3,'actual distinct message and dismiss')
 frame,client,scale=geometry(g,pid,initial['ownedHwnd'])
 must(exact(g['frame'],view['frame'])and abs(app['scale']-scale)<.001,'actual sampled DNS HWND/DPI/physical frame')
 for p in (mp,dismiss):must(p['pid']==pid and identity(p['runtimeId'])and p['offscreen']is False and contains(frame,peer_box(p)),'actual visible owned message/dismiss')
 root=box_to_screen(app['root'],client,scale);must(equal_rect(root,client,2),'actual XAML root maps to owned client')
 presenter,editor,toast,msg,close=(box_to_screen(app[k],client,scale)for k in ('presenter','editor','toast','messageText','dismiss'))
 clip=(max(frame[0],client[0],presenter[0]),max(frame[1],client[1],presenter[1]),min(frame[2],client[2],presenter[2]),min(frame[3],client[3],presenter[3]))
 derived=dict(root=root,presenter=presenter,clip=clip,editor=editor,toast=toast,messageText=msg,dismiss=close)
 must(set(f['mapped'])==set(derived)and all(equal_rect(finite_rect(f['mapped'][k]),v)for k,v in derived.items()),'actual complete measured DNS/whole toast physical rectangles')
 p=peer_box(peer);m=peer_box(mp);d=peer_box(dismiss)
 scroll=(view['scrollable']is True and abs(app['offset']/app['scrollableHeight']*100-view['percent'])<=2)if app['scrollableHeight']>0 else (view['scrollable']is False and app['offset']==0 and view['percent']in (None,-1))
 fit=(view['coverage']['direction']=='Fit' and peer['offscreen']is False and app['toastVisible']is True and equal_rect(editor,p,2)and scroll and
      contains(clip,editor,2)and contains(clip,p,2)and contains(frame,toast)and contains(toast,msg)and contains(toast,close)and contains(toast,m)and contains(toast,d)and
      editor[3]+2<=toast[1] and p[3]+2<=toast[1])
 must(f['fit']is fit,'actual independently recomputed current whole editor / whole visible toast separation')
 return fit
def check_driver_focus(x,row,shot,sig,pid,initial,app,freq,agg):
 samples=row['focusSettle'];must(type(samples)is list and 3<=len(samples)<=20,'actual no-input physical focus settle roster')
 for v in samples:driver_focus_sample(v,x,sig,pid,initial,app,agg)
 a=samples[0]
 for z in samples[1:]:
  must(all(agg.held_identity(a[k],z[k],pid)for k in ('message','dismiss'))and agg.held_identity(a['view']['peer'],z['view']['peer'],pid)and
       exact(a['geometry'],z['geometry'])and a['focusedRuntimeId']==z['focusedRuntimeId'],'actual same owned focus and physical window identities during settlement')
 end=stable_layout_suffix(samples,lambda v:focus_key(v,agg),lambda v:v['tick'],freq)
 b,c=row['beforeFocus'],row['afterFocus']
 for v in (end,b,c):must(driver_focus_sample(v,x,sig,pid,initial,app,agg),'actual entire DNS edit is visible, focused and clear of unchanged visible whole toast')
 must(exact(focus_key(end,agg),focus_key(b,agg))and exact(focus_key(b,agg),focus_key(c,agg))and
      exact(b['view']['peer'],shot['peers'][1])and exact(b['message'],shot['peers'][0])and exact(b['dismiss'],shot['peers'][2])and
      exact(b['geometry']['frame'],shot['frame']),'actual unchanged field/error/focus/viewport around immutable full-frame screenshot')
 must(app['tick']<=x['tick']<=a['tick']<=end['tick']<=b['tick']<=c['tick']<=row['captureTick']<=row['focusPostTick'],'actual app -> no-input UIA settle -> original ACK -> same app focus post chronology')
def verify(root,case,pid,loc,layout,agg):
 from verify_network_settings_preconditions import full_receipt as check_full_precondition,causal_reveal
 ready=agg.read(root,'app-ready.json');base=agg.hashmap(ready);before=ready
 agg.records(ready,'durable');agg.records(ready,'view');agg.pref_semantics(ready);agg.typed_ready_peer(root,pid)
 v=ready['view'];must(ready['mode']=='network-settings' and v['theme']=='Dark' and v['layout']==layout and v['locale']==loc and (v['clientWidthDip']<720)==(layout=='compact') and v['clientHeightDip']>0 and all(integer(v[k])and v[k]==0 for k in ('requests','forbidden','traceFailures')),'actual fresh closed ready')
 initial=agg.viewport(root,pid)
 summary=agg.read(root,'network-settings-checks.json');must(set(summary)=={'frequency','rows','complete'} and integer(summary['frequency']) and summary['frequency']==ready['frequency'] and type(summary['rows'])is list and len(summary['rows'])==10,'actual exact settings driver ledger')
 rows=summary['rows'];sigs={'viewport-ready.ack':b'viewport-ready'};sources=[];arms=[];preconditions=[]
 for i,stage in enumerate(NAMES):
  sig=f'settings-{i+1}-{stage}';x=agg.read(root,'app-'+sig+'.json');counts=stageproof(x,i,loc);sources.append(x)
  r=rows[i];arm=agg.read(root,'app-'+sig+'-armed.json');arms.append(arm)
  must(type(r)is dict and set(r)=={'stage','input','selected','actualAction','beforeFocus','afterFocus','focusSettle','focusPostTick','requestObservedTick','captureTick'} and r['stage']==stage and
    integer(r['requestObservedTick'])and integer(r['captureTick']) and integer(arm['tick'])and 0<r['requestObservedTick']<=arm['tick']<=x['tick']<=r['captureTick'] and
    (i==0 or (rows[i-1]['focusPostTick'] if rows[i-1]['focusPostTick']is not None else rows[i-1]['captureTick'])<r['requestObservedTick']),'actual command, action, state and capture chronology')
  must(arm['stage']==stage and integer(arm['ordinal'])and arm['ordinal']==i+1 and arm['expectedAction']==action(i) and arm['connected']is(i in (8,9))and integer(arm['syntheticPort'])and arm['syntheticPort']==0,'actual scoped stage arm')
  p=r['actualAction'];wantId='TypedQaDomainSave'if i<4 else 'NetworkQaReconnect'if i==8 else 'TypedQaConnect'
  wantName=('Validate and save'if loc=='en'else '检查并保存规则')if i<4 else ('Reconnect and apply'if loc=='en'else'重新连接并应用')if i==8 else ('Disconnect'if loc=='en'else '断开连接')if i==9 else ('Connect'if loc=='en'else'连接')
  must(p['id']==wantId and p['name']==wantName and p['type']=='ControlType.Button' and p['pid']==pid and p['enabled']is True and p['offscreen']is False and type(p['runtimeId'])is str and bool(p['runtimeId']),'actual exact visible owned invoked action')
  if i==9:must(r['input']is None and r['selected']is None,'no fabricated final edits')
  else:
   q=r['input'];must(set(q)=={'peer','value'} and q['value']==VALUES[i],'actual exact owned entered value')
   ip=q['peer'];must(ip['id']==('TypedQaDomainInput'if i<4 else'TypedQaCustomDns') and ip['type']=='ControlType.Edit' and ip['pid']==pid and ip['enabled']is True and ip['offscreen']is False and type(ip['runtimeId'])is str and bool(ip['runtimeId']),'actual entered UI field')
   if i<4:must(r['selected']is None,'domain action did not alter DNS selection')
   else:
    q=r['selected'];must(set(q)=={'combo','selected','alreadySelected'} and type(q['alreadySelected'])is bool,'actual exact selection proof')
    combo=q['combo'];sel=q['selected']
    must(combo['id']=='TypedQaDns' and combo['pid']==sel['pid']==pid and combo['type']=='ControlType.ComboBox' and sel['name']==('Custom DNS'if loc=='en'else'自订 DNS') and
      type(combo['runtimeId'])is str and bool(combo['runtimeId']) and type(sel['runtimeId'])is str and bool(sel['runtimeId']) and combo['runtimeId']!=sel['runtimeId'],'actual exact custom DNS selected item')
    if not q['alreadySelected']:must(sel['type']=='ControlType.ListItem' and sel['enabled']is True and sel['offscreen']is False,'actual newly selected owned visible ListItem')
  # Immutable pre-final evidence supplements the original full raw gate.
  preconditions.append(check_full_precondition(agg.read(root,'app-'+sig+'-precondition.json'),
      agg.read(root,sig+'-driver-action.json'),agg.read(root,sig+'-driver-complete.json'),r,x,arm,i,loc))
  curr=agg.hashmap(x);prior=agg.hashmap(before)
  for f in ('subscriptions.bin','app-routes.bin'):must(curr[f]==prior[f],'actual no vault/routes mutation')
  must((curr['preferences.bin']!=prior['preferences.bin'])==(i in (2,6)),'only actual explicit valid rule/DNS operation changed encrypted preferences')
  for n,obj in agg.records(ready,'durable').items():must(agg.durable_identity(obj)==agg.durable_identity(agg.records(x,'durable')[n]),'actual unchanged subscription durable identity')
  must(x['durable']['routes']==ready['durable']['routes'],'actual unchanged route records')
  # All unrelated actual preference keys remain fixed, including route/chain.
  for k,val in ready['durable']['preferences'].items():
   if k not in ('dns','customDns','domainRules'):must(x['durable']['preferences'][k]==val,'actual unrelated preference preserved '+k)
  before=x
  shot=agg.read(root,sig+'.uia.json');must(shot['label']==sig and shot['ownedHwnd']==initial['ownedHwnd'],'actual exact safe optical frame')
  frame=agg.typed_shot_frame(root,pid,shot);agg.png(root,sig+'.png',shot['sha256'],shot['width'],shot['height'])
  focused=i in FOCUSED_STAGES;must(len(shot['peers'])==(3 if focused else 1),'actual exact settings screenshot peer set')
  mp=shot['peers'][0];must(mp['id']=='TypedQaMessage' and mp['type']=='ControlType.Text' and mp['name']==x['message']and mp['pid']==pid and mp['offscreen']is False,'actual localized message optical anchor')
  if focused:
   post=agg.read(root,'app-'+sig+'-focus-post.json')
   app=check_app_focus(x,r,post,sig,pid,initial,summary['frequency'])
   check_driver_focus(x,r,shot,sig,pid,initial,app,summary['frequency'],agg)
  else:must(x['focusSettle']==[] and r['beforeFocus'] is None and r['afterFocus'] is None and r['focusSettle']is None and r['focusPostTick']is None and not(root/('app-'+sig+'-focus-post.json')).exists(),'no fabricated field focus')
  sigs[sig+'.request']=sig.encode('ascii');sigs[sig+'.ack']=(sig+'-captured').encode('ascii')
 must(not(root/'app-settings-focus-failed.json').exists() and not(root/'red-settings-focus.json').exists(),'red DNS focus diagnostic cannot count as native pass')
 complete=agg.read(root,'app-network-settings-complete.json')
 must(complete==summary['complete'] and set(complete)=={'stages','actualClosedLoop','forbidden','requests'} and integer(complete['stages']) and complete['stages']==10 and complete['actualClosedLoop']is True and all(integer(complete[k])and complete[k]==0 for k in ('forbidden','requests')),'actual complete closed settings matrix')
 tr=agg.trace(root,'typed-refresh-native-trace.jsonl')
 allowed={'fresh-synthetic-seed','initial-system-proxy-recover-skipped','runtime-recovery-skipped','ambient-network-check-suppressed','disconnect-system-proxy-recover-skipped','closed-http-handler','network-settings-armed','network-settings-action-begin','network-settings-action-complete','native-dns-validation-fence','network-settings-actual-disconnect','network-settings-actual'}
 must(all(set(e)=={'kind','tick','operation','value'}and e['kind']in allowed and integer(e['operation'])and e['operation']==0 for e in tr),'strict no unexpected actual request')
 events=[e for e in tr if e['kind'].startswith('network-settings-') or e['kind']=='native-dns-validation-fence']
 cursor=0
 for i,stage in enumerate(NAMES):
  e=events[cursor:cursor+2];must(len(e)==2 and [z['kind']for z in e]==['network-settings-armed','network-settings-action-begin'] and all(z['value']['stage']==stage for z in e) and e[0]['value']['expectedAction']==action(i) and e[1]['value']['action']==action(i) and e[0]['tick']<=arms[i]['tick']<=e[1]['tick'],'actual arm/action start chronology');beginTick=e[1]['tick'];cursor+=2
  if i==6:
   q=events[cursor];must(q['kind']=='native-dns-validation-fence' and q['value']=={'stage':stage,'profile':'Custom','endpoint':GOOD_DNS,'transportStarted':False},'actual production parser crossed exact closed synthetic fence');cursor+=1
  if i==9:
   q=events[cursor];must(q['kind']=='network-settings-actual-disconnect' and q['value']=={'stage':stage,'connected':True,'transportAbsent':True},'actual explicit synthetic disconnect');cursor+=1
  e=events[cursor:cursor+2];must(len(e)==2 and [z['kind']for z in e]==['network-settings-action-complete','network-settings-actual'] and all(z['value']['stage']==stage for z in e) and e[0]['value']['action']==action(i) and e[0]['tick']<=sources[i]['tick']<=e[1]['tick']<=rows[i]['captureTick'],'actual handler completion and raw state timing');cursor+=2
  pre=preconditions[i];must(e[0]['tick']<=pre['tick']<=sources[i]['tick']and causal_reveal(pre,sources[i],beginTick),'actual validation pre-final receipt follows handler completion and callback clock')
  c=e[1]['value']['counts'];a=sources[i];must(e[1]['value']['ordinal']==i+1 and e[1]['value']['connected']is(i==8) and all(integer(c[k])and c[k]==a[j] for k,j in [('Started','actionStarted'),('Completed','actionCompleted'),('ModelEntries','modelEntries'),('Validations','validations'),('Disconnects','disconnects'),('AllowedRuns','allowedRuns')]),'actual raw counts bind UI and handler')
 must(cursor==len(events),'exact complete actual event roster')
 for k,n in [('fresh-synthetic-seed',1),('initial-system-proxy-recover-skipped',1),('runtime-recovery-skipped',1),('disconnect-system-proxy-recover-skipped',2),('closed-http-handler',1)]:
  q=[e for e in tr if e['kind']==k];must(len(q)==n,'actual exact lifecycle '+k)
  if k=='fresh-synthetic-seed':must(q[0]['value']=={'profiles':3,'nodes':4,'routes':1,'preferences':True},'exact synthetic seed')
  else:must(all(e['value']is None for e in q),'no raw lifecycle payload')
 must(all(e['value']is None for e in tr if e['kind']=='ambient-network-check-suppressed'),'actual ambient suppression')
 # Canonical actual post-close DPAPI exact hashes, no write of invalid edited DNS.
 close=agg.read(root,'post-close-durable-hashes.json')
 must(close['synthetic']is True and close['drained']is True and close['actualJobDrain']is True and close['caseName']==case and close['mode']=='network-settings' and close['hashes']==agg.hashmap(before),'actual unchanged normal-close ciphertext after invalid active draft')
 agg.check_ipc_signals(root,sigs)
 return {'actualStages':10,'nativeLocalValidationOnly':True,'actualSettingsWriteStages':[3,7],'actualPhysicalFocusStages':[5,6,8,9],'actualSyntheticConnectFence':1,'actualSyntheticManualDisconnect':1,'actualExternalNetwork':False}

def verify_reopen(root,case,pid,loc,layout,agg,origin,origin_root,origin_driver):
 """Exact actual predecessor -> new process data and read-only current UI."""
 ready=agg.read(root,'app-ready.json');hashes=agg.hashmap(ready);view=ready["view"]
 must(ready['mode']=='network-reopen' and view['locale']==loc and view['layout']==layout and view['theme']=='Dark' and
      (view['clientWidthDip']<720)==(layout=='compact') and view['clientHeightDip']>0 and
      view['usable']is True and view['requiresReopen']is False and all(integer(view[k])and view[k]==0 for k in ('requests','forbidden','traceFailures')),'actual fresh reopen correct ready state')
 source='typed-network-settings-'+loc+'-'+layout;must(case=='typed-network-reopen-'+loc+'-'+layout,'exact distinct reopen case')
 prev=agg.read(origin_root,'post-close-durable-hashes.json')
 bind=agg.read(root,'reopen-parent-proof.json')
 must(bind['sourceCase']==source and bind['sourceMode']=='network-settings' and bind['targetCase']==case and bind['normalDrainVerified']is True and
      bind['postCloseSHA256']==agg.digest(agg.safe_file(origin_root,'post-close-durable-hashes.json')) and
      bind['appFinalSHA256']==agg.digest(agg.safe_file(origin_root,'app-process-final.json')) and
      bind['driverSHA256']==agg.digest(origin_driver),'actual exact predecessor verified normal-drained raw hashes')
 must(prev['synthetic']is True and prev['actualJobDrain']is True and prev['drained']is True and prev['caseName']==source and prev['mode']=='network-settings' and hashes==prev['hashes'],'actual same exact closed source ciphertext')
 last=agg.read(origin_root,'app-settings-10-dns-disconnect.json')
 must(hashes==agg.hashmap(last) and ready['durable']['preferences']==last['durable']['preferences'] and
      ready['durable']['routes']==last['durable']['routes'],'actual fresh decoded unchanged durable settings')
 for n,obj in agg.records(last,'durable').items():must(agg.durable_identity(obj)==agg.durable_identity(agg.records(ready,'durable')[n]),'actual fresh durable subscription identity')
 pref=ready['durable']['preferences'];good=agg.records(ready,'durable')['QA Good']
 must(len(good['nodes'])==2 and integer(pref['dns'])and pref['dns']==3 and pref['customDns']==GOOD_DNS and normalize(pref['domainRules'])==GOOD_RULES and
      view['selected']==good['Id'] and view['fixedNode']==good['nodes'][0]['Id'],'actual successful settings reopen, no import or implicit node change')
 agg.typed_ready_peer(root,pid);initial=agg.viewport(root,pid)
 p=agg.read(root,'network-reopen-checks.json')
 must(set(p)=={'mode','selection','dnsValue','dnsPeer','cidrValue','cidrPeer','predecessorHashes'} and p['mode']=='network-reopen' and
      p['predecessorHashes']==hashes and p['dnsValue']==GOOD_DNS and p['cidrValue']==GOOD_RULES,'actual visible restored settings prove field contents')
 q=p['selection'];must(set(q)=={'combo','selected'} and q['combo']['id']=='TypedQaDns' and q['combo']['type']=='ControlType.ComboBox' and q['selected']['name']==('Custom DNS'if loc=='en'else'自订 DNS') and q['combo']['pid']==q['selected']['pid']==pid and q['combo']['runtimeId'] and q['selected']['runtimeId'] and q['combo']['runtimeId']!=q['selected']['runtimeId'],'actual restored DNS combobox current selection')
 for name,k,id,nav in [('network-reopen-dns','dnsPeer','TypedQaCustomDns','Nav3'),('network-reopen-cidr','cidrPeer','TypedQaDomainInput','Nav2')]:
  peer=p[k];must(peer['id']==id and peer['type']=='ControlType.Edit' and peer['pid']==pid and peer['page']==nav and peer['enabled']is True and peer['offscreen']is False and peer['visibleAtProbe']is True,'actual restored visible field peer')
  shot=agg.read(root,name+'.uia.json')
  must(shot['label']==name and shot['peers']==[peer],'actual exact restored optical anchor')
  agg.held_screenshot_proof(shot,peer,pid,True,initial);agg.typed_shot_frame(root,pid,shot);agg.png(root,name+'.png',shot['sha256'],shot['width'],shot['height'])
 tr=agg.trace(root,'typed-refresh-native-trace.jsonl');allowed={'initial-system-proxy-recover-skipped','runtime-recovery-skipped','ambient-network-check-suppressed','disconnect-system-proxy-recover-skipped','closed-http-handler'}
 must(all(set(e)=={'kind','operation','value','tick'}and e['kind']in allowed and integer(e['operation'])and e['operation']==0 and e['value']is None for e in tr),'fresh process: no seed, write, fetch or external action')
 for kind in allowed-{'ambient-network-check-suppressed'}:must(sum(e['kind']==kind for e in tr)==1,'actual exact read-only fresh lifecycle')
 close=agg.read(root,'post-close-durable-hashes.json')
 must(close['caseName']==case and close['mode']=='network-reopen' and close['synthetic']is True and close['drained']is True and close['actualJobDrain']is True and close['hashes']==hashes,'actual read-only fresh reopen preserved all three bytes')
 agg.check_ipc_signals(root,{'viewport-ready.ack':b'viewport-ready'})
 return {'actualFreshPredecessorDPAPI':True,'actualRestoredDnsAndCidrUi':True,'nativeExternalNetwork':False}

def fixture(i,loc):
 return {'stage':NAMES[i],'ordinal':i+1,'action':action(i),'message':message(i,loc),'committed':GOOD_RULES if i>=2 else '',
  'cidrDraft':VALUES[i]if i<4 else GOOD_RULES,'dnsIndex':3 if i>=4 else 0,'dnsDraft':VALUES[i]if 4<=i<=8 else VALUES[8]if i==9 else '',
  'connected':i==8,'sameEndpoint':i==8,'port':0,'sampling':False,'busy':False,'actionStarted':1,'actionCompleted':1,
  'modelEntries':int(i==6),'validations':int(i==6),'disconnects':int(i==9),'allowedRuns':int(i>=4),
  'page':'2'if i<4 else '0'if i in(6,9)else'3','focused':'Programmatic' if i in(4,5,7,8)else'Unfocused',
  'view':{'message':message(i,loc),'busy':False,'requests':0,'forbidden':0,'traceFailures':0},'tick':100+i,
  'durable':{'preferences':{'dns':3 if i>=6 else 0,'customDns':GOOD_DNS if i>=6 else'','domainRules':GOOD_RULES if i>=2 else''}}}
if __name__=='__main__':
 good=bad=0
 for loc in ('en','zh'):
  for i in range(10):
   x=fixture(i,loc);stageproof(x,i,loc);good+=1
   for key,v in [('actionStarted',True),('actionCompleted',0),('modelEntries',9),('validations',9),('disconnects',9),('allowedRuns',9),('port',42),('sampling',True),('connected','true'),('sameEndpoint',1),('message','wrong'),('committed','bad'),('cidrDraft','bad'),('dnsDraft','wrong'),('page','other'),('ordinal',False),('dnsIndex',False)]:
    y=copy.deepcopy(x);y[key]=v
    try:stageproof(y,i,loc)
    except ValueError:bad+=1
    else:raise AssertionError((i,loc,key))
   for k,b in [('dns',-1),('customDns','wrong'),('domainRules','wrong')]:
    y=copy.deepcopy(x);y['durable']['preferences'][k]=b
    try:stageproof(y,i,loc)
    except ValueError:bad+=1
    else:raise AssertionError('actual invalid durable settings')
 print(good,'positive synthetic stage shapes,',bad,'negative (no actual native)')
