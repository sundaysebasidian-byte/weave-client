"""Exact actual pre-final DNS settings ownership evidence (full native60 member).
No alternate diagnostic acceptance path."""
import math
import verify_network_settings as v
FIELDS={'Message':str,'Started':int,'Completed':int,'ModelEntries':int,'Validations':int,'Disconnects':int,'AllowedRuns':int,'Committed':str,'Page':str,'Focus':str,'Connected':bool,'SameEndpoint':bool,'SamplingCancellation':bool,'SamplingEndpoint':bool,'Busy':bool,'Forbidden':int,'Requests':int,'TraceFailures':int}
FOCUS={'Unfocused','Keyboard','Programmatic','Pointer'}
PHASES=['before-layout','after-layout','focus-return','after-focus','before-measure']
KEYS={'stage','ordinal','expectedMessage','wantCommitted','observed','failed','focusBeforeWait','focusWaitMs','endpointPresent','port','dnsIndex','dnsDraft','reveal','tick'}
def require(x,m):
 if not x:raise ValueError(m)
def I(x):return type(x)is int
def bounded(x,n):return type(x)is str and len(x)<=n
def failures(s,i,loc='en'):
 require(type(s)is dict and set(s)==set(FIELDS)and all(type(s[k])is t for k,t in FIELDS.items()),'exact pre-final typed fields')
 require(all(0<=s[k]<=10**6 for k,t in FIELDS.items()if t is int)and bounded(s['Message'],1024)and bounded(s['Committed'],4096)and bounded(s['Page'],16)and s['Focus']in FOCUS,'bounded exact precondition values')
 vals=[
 ('message',s['Message']==v.message(i,loc)),('started',s['Started']==1),('completed',s['Completed']==1),
 ('modelEntries',s['ModelEntries']==int(i==6)),('validations',s['Validations']==int(i==6)),('disconnects',s['Disconnects']==int(i==9)),
 ('allowedRuns',s['AllowedRuns']==int(i>=4)),('committed',s['Committed']==(v.GOOD_RULES if i>=2 else '')),
 ('invalidDnsPageFocus',i not in v.FOCUSED_STAGES or (s['Page']=='3'and s['Focus']!='Unfocused')),
 ('connected',s['Connected']is(i==8)),('sameEndpoint',i!=8 or s['SameEndpoint']),
 ('samplingIdle',not s['SamplingCancellation']and not s['SamplingEndpoint']),('busy',not s['Busy']),
 ('forbidden',s['Forbidden']==0),('requests',s['Requests']==0),('traceFailures',s['TraceFailures']==0)]
 return [k for k,ok in vals if not ok]
def snapshot(x,i,loc='en'):
 require(type(x)is dict and set(x)==KEYS and x['stage']==v.NAMES[i] and I(x['ordinal'])and x['ordinal']==i+1,'exact diagnostic stage scope')
 require(x['expectedMessage']==v.message(i,loc) and x['wantCommitted']==(v.GOOD_RULES if i>=2 else ''),'exact diagnostic expectations')
 bad=failures(x['observed'],i,loc)
 require(type(x['failed'])is list and x['failed']==bad,'exact independent diagnostic failure list')
 require(x['focusBeforeWait']in FOCUS and type(x['focusWaitMs'])in (int,float) and math.isfinite(x['focusWaitMs'])and 0<=x['focusWaitMs']<=20000 and type(x['endpointPresent'])is bool and I(x['port']) and 0<=x['port']<=65535 and I(x['dnsIndex'])and -1<=x['dnsIndex']<=16 and bounded(x['dnsDraft'],512)and I(x['tick'])and x['tick']>0,'strict bounded pre-final diagnostic context')
 reveal_proof(x['reveal'],i,x['tick'])
 return bad

def reveal_proof(reveal,i,tick):
 require(type(reveal)is dict and set(reveal)=={'Rows','Overflow'} and type(reveal['Rows'])is list and len(reveal['Rows'])<=16 and reveal['Overflow']is False,'bounded complete actual focus callback observations')
 prev=0;current=[]
 for r in reveal['Rows']:
  require(type(r)is dict and set(r)=={'OriginStage','Phase','Tick','Owns','Focus','FocusReturned'} and r['OriginStage']in [v.NAMES[k]for k in v.FOCUSED_STAGES if k<=i] and r['Phase']in PHASES and I(r['Tick'])and prev<=r['Tick']<=tick and r['Tick']>0 and type(r['Owns'])is bool and r['Focus']in FOCUS and ((type(r['FocusReturned'])is bool)if r['Phase']=='focus-return'else r['FocusReturned']is None),'actual callback origin/schema/order')
  if r['OriginStage']==v.NAMES[i]:current.append(r)
  else:require(r['Phase']=='before-layout'and r['Owns']is False,'stale prior callback cannot acquire current reveal')
  prev=r['Tick']
 require([r['Phase']for r in current]==PHASES[:len(current)],'actual current-origin callback prefix')
 for j,r in enumerate(current):
  if j in (0,1,3) and not r['Owns']:require(j==len(current)-1,'current-origin callback continued after ownership loss')
 return current

def pre_receipt(pre,act,done,r,x,arm,i,loc):
  must=v.must;integer=v.integer;FOCUSED_STAGES=v.FOCUSED_STAGES
  must(snapshot(pre,i,loc)==[],'all actual pre-final settings predicates')
  obs=pre['observed'];must(obs['Message']==x['message'] and obs['Page']==x['page'] and obs['Connected']is x['connected'] and obs['Committed']==x['committed'] and pre['endpointPresent']is x['connected'] and pre['port']==x['port'] and pre['dnsIndex']==x['dnsIndex'] and pre['dnsDraft']==x['dnsDraft'],'actual pre-final control, endpoint and durable identity')
  must(all(obs[k]==x[j]for k,j in [('Started','actionStarted'),('Completed','actionCompleted'),('ModelEntries','modelEntries'),('Validations','validations'),('Disconnects','disconnects'),('AllowedRuns','allowedRuns')]),'actual pre-final handler counters')
  must(type(act)is dict and set(act)=={'stage','ordinal','input','selected','actualAction','requestObservedTick','invocationReturnedTick'} and act['stage']==v.NAMES[i] and integer(act['ordinal'])and act['ordinal']==i+1 and all(act[k]==r[k]for k in ('stage','input','selected','actualAction','requestObservedTick')) and integer(act['invocationReturnedTick'])and arm['tick']<=act['invocationReturnedTick']<=r['captureTick']and done==r,'exact immutable actual per-stage driver journal')
  must(arm['tick']<=pre['tick']<=x['tick'],'actual pre-final state chronology')
  return pre

def full_receipt(pre,act,done,r,x,arm,i,loc):
  pre_receipt(pre,act,done,r,x,arm,i,loc)
  final=x['revealFinal'];cur=reveal_proof(final,i,x['tick'])
  early=pre['reveal']['Rows']
  v.must(final['Rows'][:len(early)]==early,'actual callback final is immutable extension of precondition prefix')
  if i in v.FOCUSED_STAGES and pre['focusBeforeWait']=='Unfocused':
   v.must([z['Phase']for z in cur]==PHASES and all(z['Owns']is True for z in cur)and cur[2]['FocusReturned']is True,'actual correction acquired focus and retained current-origin ownership')
  # If focus was already present before settling, original actual physical
  # focus/notice/post-ACK checks remain mandatory; no fictitious attempt.
  return pre

def causal_reveal(pre,x,action_begin_tick):
  v.must(I(action_begin_tick) and 0<action_begin_tick<=pre['tick']<=x['tick'],'exact actual same-stage action time')
  initial=pre['reveal']['Rows'];final=x['revealFinal']['Rows']
  v.must(final[:len(initial)]==initial and all(action_begin_tick<=z['Tick']<=x['tick']for z in final) and
      all(pre['tick']<=z['Tick']<=x['tick']for z in final[len(initial):]),'actual entire callback chronology and no pre-snapshot appended replay')
  return True
