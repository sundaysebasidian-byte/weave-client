"""Prospective isolated Core TUN proof, not a runnable hosted activation.
Final integration must bind to actual product commit, exact source and authoritative TRX.
"""
import re,json,copy
def must(x,m):
 if not x: raise ValueError(m)
def unique_json(s):
 def pairs(rows):
  out={}
  for k,v in rows:must(k not in out,'duplicate key');out[k]=v
  return out
 return json.loads(s,object_pairs_hook=pairs,parse_constant=lambda x:(_ for _ in ()).throw(ValueError('nonfinite')))
def exact_one(lines,pattern):
 hits=[(i,re.fullmatch(pattern,line)) for i,line in enumerate(lines) if re.fullmatch(pattern,line)]
 must(len(hits)==1,"missing or duplicate exact record: "+pattern)
 return hits[0]
PREFIX=r"PINNED_LOCAL_TUN_PREFIX_BOUNDARY ipv4Pool=([^ ]+) ipv6Pool=([^ ]+) attachedPrefixes=([1-9][0-9]*) independentRangeDisjoint=true"
BASELINE=r"PINNED_LOCAL_TUN_BASELINE managedIPv6=(eligible-address-observed|none-observed|unknown) osSupportsIPv6=(true|false) requestedIPv6=(true|false)"
EFFECTIVE=r"PINNED_LOCAL_TUN_EFFECTIVE requested=(true|false) state=(NotRequested|NotConfigured|AddressReady|Unknown)"
FAMILY=r"PINNED_LOCAL_TUN_FAMILY family=(IPv4|IPv6) selectedOwnedInterface=true chosenOwnedAddress=true localRelayNonce=true"
RESTORE=r"PINNED_LOCAL_TUN_DUALSTACK_STOP priorBestInterfacesRestored=true namedActiveAdapterGone=true"
CLEANUP=r"PINNED_LOCAL_TUN_CLEANUP (\{.*\})"
def route_proof(lines,requested_v6):
 must(type(requested_v6) is bool,"strict fixture mode")
 must(not any("PINNED_LOCAL_TUN_IPV6_UNCOVERED" in x for x in lines),"strict dualstack unavailable")
 must(not any(x.startswith(("Owned synthetic route restoration unconfirmed:","Owned synthetic session cleanup failed:","Synthetic relay drain:")) for x in lines),"incomplete teardown")
 p,pm=exact_one(lines,PREFIX);b,bm=exact_one(lines,BASELINE);e,em=exact_one(lines,EFFECTIVE)
 r,_=exact_one(lines,RESTORE);c,cm=exact_one(lines,CLEANUP)
 must(any(pm[1]==f"198.19.{i*64}.1/18" and pm[2]==(f"fd57:6561:7665:{i:x}::1/126" if requested_v6 else "none") for i in range(4)),"exact paired product candidate pools")
 req=str(requested_v6).lower();must(bm[3]==req and em[1]==req,"mode mismatch")
 must(em[2]==("AddressReady" if requested_v6 else "NotRequested"),"strict effective state")
 must(not requested_v6 or bm[2]=="true","dualstack OS support")
 family=[(i,m[1])for i,x in enumerate(lines) if (m:=re.fullmatch(FAMILY,x))]
 must([f for _,f in family]==(["IPv4","IPv6"] if requested_v6 else ["IPv4"]),"exact family roster, no no-op or extra")
 must(p<b<e<family[0][0]<=family[-1][0]<r<c,"preconditions/data path/restoration/cleanup order")
 # Any malformed or extra same-prefix record is also contradictory.
 for prefix,n in [('PINNED_LOCAL_TUN_PREFIX_BOUNDARY ',1),('PINNED_LOCAL_TUN_BASELINE ',1),('PINNED_LOCAL_TUN_EFFECTIVE ',1),('PINNED_LOCAL_TUN_FAMILY ',len(family)),('PINNED_LOCAL_TUN_DUALSTACK_STOP ',1),('PINNED_LOCAL_TUN_CLEANUP ',1)]:
  must(sum(x.startswith(prefix) for x in lines)==n,"extra malformed or duplicate "+prefix)
 proof=unique_json(cm[1])
 must(type(proof) is dict and set(proof)=={'processStopped','relayDrained','baselineRead','restored','sessionRemoved'} and all(v is True for v in proof.values()),"exact fully owned teardown")
 return {"requestedIPv6":requested_v6,"effectiveState":em[2],"families":[f for _,f in family],"managedBaseline":bm[1],"cleanup":True}
def fixture(req):
 return [
  'PINNED_LOCAL_TUN_PREFIX_BOUNDARY ipv4Pool=198.19.0.1/18 ipv6Pool='+('fd57:6561:7665:0::1/126' if req else 'none')+' attachedPrefixes=6 independentRangeDisjoint=true',
  'PINNED_LOCAL_TUN_BASELINE managedIPv6=none-observed osSupportsIPv6=true requestedIPv6='+str(req).lower(),
  'PINNED_LOCAL_TUN_EFFECTIVE requested='+str(req).lower()+' state='+('AddressReady' if req else 'NotRequested'),
  'PINNED_LOCAL_TUN_FAMILY family=IPv4 selectedOwnedInterface=true chosenOwnedAddress=true localRelayNonce=true',
  *(['PINNED_LOCAL_TUN_FAMILY family=IPv6 selectedOwnedInterface=true chosenOwnedAddress=true localRelayNonce=true'] if req else []),
  'PINNED_LOCAL_TUN_DUALSTACK_STOP priorBestInterfacesRestored=true namedActiveAdapterGone=true',
  'PINNED_LOCAL_TUN_CLEANUP {"processStopped":true,"relayDrained":true,"baselineRead":true,"restored":true,"sessionRemoved":true}'
 ]
if __name__=='__main__':
 controls=[]
 for req in [False,True]:
  f=fixture(req);route_proof(f,req);controls.append([req,'exact positive',True])
  variants=[]
  for i in range(len(f)):variants.append((f'omit-{i}',f[:i]+f[i+1:]));variants.append((f'duplicate-{i}',f[:i+1]+[f[i]]+f[i+1:]))
  variants += [('wrong mode',fixture(not req)),('wrong effective',f[:2]+[f[2].split(' state=')[0]+' state=NotConfigured']+f[3:]),('uncovered',f+['PINNED_LOCAL_TUN_IPV6_UNCOVERED effectiveNotConfigured=true actualIPv4Only=true']),('wrong order',f[:3]+[f[-2]]+f[3:-2]+[f[-1]]),('none restored',f[:-1]+[f[-1].replace('"restored":true','"restored":false')]),('numeric false positive',f[:-1]+[f[-1].replace('"relayDrained":true','"relayDrained":1')]),('duplicate JSON key',f[:-1]+[f[-1].replace('"restored":true','"restored":false,"restored":true')]),('session retained',f[:-1]+[f[-1].replace('"sessionRemoved":true','"sessionRemoved":false')]),('record contradiction',f+['Owned synthetic route restoration unconfirmed: TimeoutException']),('malformed family',f+['PINNED_LOCAL_TUN_FAMILY family=IPv4 selectedOwnedInterface=false']),('fake pool',f[:1][0].replace('198.19.0.1','198.18.0.1'))]
  for n,v in variants:
   if isinstance(v,str):v=[v]+f[1:]
   try:route_proof(v,req)
   except ValueError: controls.append([req,n,False])
   else: raise AssertionError((req,n))
 print(json.dumps({'scope':'synthetic receipt input shapes only, not actual TUN/hosted evidence','controls':controls,'positives':sum(x[2]for x in controls),'negatives':sum(not x[2]for x in controls)},indent=2))
