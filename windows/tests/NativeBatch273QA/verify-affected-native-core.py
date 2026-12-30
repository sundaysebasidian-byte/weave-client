"""Exact hosted affected-Core synthetic QA verifier. No user/private or Internet data."""
import argparse,hashlib,json,pathlib,re,xml.etree.ElementTree as ET,datetime
from verify_tun_route_proof import route_proof as strict_route_proof
SHA="cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6"
P="72bc94111e488b46426f0dcb11cedc35bdc8a83f"
T="7f32d36b64bebc64e6f13ea43d20d132fcf7be59"
pins={
 "NativeAutoHealthQaTests.cs":{"sha256":"b5e34fcafdb12a61dc2724593cbac7888df33262cdc35fc8c2a0f3b87c660ed5","bytes":28227},
 "DualStackTunLocalRouteTests.cs":{"sha256":"b21dbad5efd7a0af241d1a9b6f2d53cde918d50b6e0a31b7b76a15e472d1cdcc","bytes":37796},
}
base="Weave.Windows.Core.Tests."
pure={
 base+"DualStackTunLocalRouteTests.ExactOwnedAddressAndManagedIPv6BaselineRejectFalseReady":"d7728497-1c89-ece3-0869-d3b295c5da5c",
 base+"DualStackTunLocalRouteTests.HostedTunCoreGateRequiresExactDisposableRunnerInputsAndBundledFile":"76b37e8b-f9d1-2074-81da-533e9eeba852",
 base+"DualStackTunLocalRouteTests.DocumentationSockaddrUsesExactNativeWindowsLayoutAndRejectsOtherTargets":"3da8cca2-9165-f2a9-ecf8-c886dcde2a6b",
 base+"DualStackTunLocalRouteTests.IndependentPrefixRangeOracleHandlesAttachedPoolOverlapAndBoundary":"b3d7b8da-9846-25e4-783c-aba15b753540",
 base+"NativeAutoHealthQaTests.LocalHealthRewritePreservesExactEnabledStatusAndProviderGroupIdentity":"6d20e78c-a342-91ab-59bb-a3f4e588e018",
}
auto=base+"NativeAutoHealthQaTests.HostedActualAutomaticInitialAndPeriodicHealthChooseGoodNodeAndDoNotProbeFixed"
chain=base+"NativeAutoHealthQaTests.HostedChainOnlyDoesNotStartProviderHealthSchedules"
tun=base+"DualStackTunLocalRouteTests.NoExplicitProxyIpv4AndIpv6UseSameActualTunAndLocalRelay"
tun4=base+"DualStackTunLocalRouteTests.NoExplicitProxyIpv4OnlyUsesActualTunAndLocalRelay"
def must(x,m):
 if not x:raise ValueError(m)
def strict_int(v):return type(v) is int
def sha(b):return hashlib.sha256(b).hexdigest()
def uniqpairs(xs):
 out={}
 for k,v in xs:
  must(k not in out,"duplicate JSON key");out[k]=v
 return out
def parse(b):
 return json.loads(b.decode("utf-8-sig"),object_pairs_hook=uniqpairs,parse_constant=lambda x:(_ for _ in ()).throw(ValueError("nonfinite JSON")))
def raw(root,n,cap=4*1024*1024):
 p=root/n;must(not root.is_symlink() and root.is_dir() and not p.is_symlink() and p.is_file() and p.resolve().is_relative_to(root.resolve()),"unsafe raw file")
 count=p.stat().st_size;must(0<count<=cap,"bounded raw file");b=p.read_bytes();must(len(b)==count,"raw file changed");return b
def json_read(root,n):return parse(raw(root,n))
def good_process(p):
 must(set(p)=={"pid","naturalExit","ioComplete","treeKillRequested","exitCode"} and strict_int(p["pid"]) and p["pid"]>0 and p["naturalExit"] is True and
      p["ioComplete"] is True and p["treeKillRequested"] is False and strict_int(p["exitCode"]) and p["exitCode"]==0,"actual owned process normal exit")
def sentinel(lines,tag):
 rows=[x for x in lines if x.startswith(tag+" ")]
 must(len(rows)==1,"missing/duplicate actual "+tag)
 return parse(rows[0][len(tag)+1:].encode("utf-8"))
def health(row,alive):
 must(type(row) is dict and set(row)=={"Alive","Hist","Last","Delay"} and row["Alive"] is alive and strict_int(row["Hist"]) and row["Hist"]>0 and
      strict_int(row["Delay"]) and row["Delay"]>=0 and isinstance(row["Last"],str),"actual health observation")
 dt=datetime.datetime.fromisoformat(row["Last"]);must(dt.tzinfo is not None,"actual aware health timestamp");return dt
def noncepin(p):
 must(p["ownedCoreSha"]==SHA.upper() and isinstance(p["nonce"],str) and re.fullmatch("[0-9a-f]{32}",p["nonce"]),"actual pinned fixture core and synthetic nonce")
def auto_proof(p):
 must(set(p)=={"initialBad","initialGood","periodicBad","periodicGood","bad","good","fixedHealth","fixedRequests","actualGoodPayloadCount","ownedCoreSha","nonce"},"actual auto evidence schema")
 noncepin(p)
 for tag,alive in (("Bad",False),("Good",True)):
  a,b=p["initial"+tag],p["periodic"+tag];must(health(b,alive)>health(a,alive),"actual later periodic health for "+tag)
 must(p["fixedHealth"] is None and strict_int(p["fixedRequests"]) and p["fixedRequests"]==0 and strict_int(p["actualGoodPayloadCount"]) and p["actualGoodPayloadCount"]==2,"fixed-only no probes or fallback")
 for label,status in (("bad",403),("good",204)):
  rows=p[label];must(type(rows) is list and len(rows)>=2,"actual controlled peer records")
  prior=-1;num=0;health_count=0
  for q in rows:
   must(type(q) is dict and set(q)=={"Node","Kind","Status","Tick"} and q["Node"]==label and strict_int(q["Status"]) and strict_int(q["Tick"]) and q["Tick"]>=prior and q["Tick"]>0,"actual peer identity/time")
   prior=q["Tick"]
   if q["Kind"]=="health":must(q["Status"]==status,"actual exact expected HTTP status");health_count+=1
   else:must(label=="good" and q["Kind"]=="data" and q["Status"]==200,"only live good peer receives actual data");num+=1
  must(health_count>=2 and num==(2 if label=="good" else 0),"initial+periodic and two selected data payloads")
def chain_proof(p):
 must(set(p)=={"observations","milliseconds","entryRequests","exitRequests","ownedCoreSha","nonce"},"actual chain evidence roster")
 noncepin(p)
 must(strict_int(p["observations"]) and p["observations"]>=2 and type(p["milliseconds"]) in (int,float) and 7000<=p["milliseconds"]<=25000 and
      strict_int(p["entryRequests"]) and p["entryRequests"]==0 and strict_int(p["exitRequests"]) and p["exitRequests"]==0,"actual two intervals and zero chain scheduling probes")
def route_proof(lines):
 patterns=[r"PINNED_LOCAL_TUN_PREFIX_BOUNDARY ipv4Pool=[^ ]+ ipv6Pool=[^ ]+ attachedPrefixes=[1-9][0-9]* independentRangeDisjoint=true",
 "PINNED_LOCAL_TUN_FAMILY family=IPv4 selectedOwnedInterface=true chosenOwnedAddress=true localRelayNonce=true",
 "PINNED_LOCAL_TUN_FAMILY family=IPv6 selectedOwnedInterface=true chosenOwnedAddress=true localRelayNonce=true",
 "PINNED_LOCAL_TUN_DUALSTACK_STOP priorBestInterfacesRestored=true namedActiveAdapterGone=true"]
 indexes=[]
 for pat in patterns:
  found=[i for i,line in enumerate(lines) if re.fullmatch(pat,line)]
  must(len(found)==1,"missing actual local TUN sentinel "+pat);indexes.append(found[0])
 must(indexes[0]<min(indexes[1:3]) and max(indexes[1:3])<indexes[3],"actual local TUN preflight→both families→restore order")
 prefix=re.fullmatch(r"PINNED_LOCAL_TUN_PREFIX_BOUNDARY ipv4Pool=([^ ]+) ipv6Pool=([^ ]+) attachedPrefixes=([1-9][0-9]*) independentRangeDisjoint=true",lines[indexes[0]])
 v4,v6=prefix.group(1),prefix.group(2)
 must(any(v4==f"198.19.{i*64}.1/18" and v6==f"fd57:6561:7665:{i:x}::1/126" for i in range(4)),"exact paired product candidate pools")

def trx_proof(b):
 root=ET.fromstring(b);results=root.findall(".//{*}UnitTestResult");names={r.get("testName") for r in results}
 must(len(results)==len(names)==9 and names==set(pure)|{auto,chain,tun,tun4},"exact nine actual isolated Core identities")
 ids={}
 for r in results:
  n,i=r.get("testName"),r.get("testId");must(r.get("outcome")=="Passed" and isinstance(i,str) and re.fullmatch("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",i),"actual test PASS and ID")
  ids[n]=i.lower()
  if n in pure:must(ids[n]==pure[n],"exact prior local pure ID")
  if n in (auto,chain,tun,tun4):
   s=r.find(".//{*}StdOut");must(s is not None and s.text,"native body cannot be no-op")
   lines=[x.strip() for x in s.text.splitlines() if x.strip()]
   if n==auto:auto_proof(sentinel(lines,"NATIVE_AUTO_HEALTH_LOCAL"))
   elif n==chain:chain_proof(sentinel(lines,"NATIVE_CHAIN_NO_HEALTH_LOCAL"))
   else:strict_route_proof(lines,n==tun)
 must(len(set(ids.values()))==9,"distinct actual test IDs")
 counters=root.find(".//{*}Counters");must(counters is not None and all(counters.get(k)==v for k,v in (("total","9"),("executed","9"),("passed","9"),("failed","0"))),"exact actual total counters")
 return ids
def sdk_proof(root):
 p=json_read(root,"sdk-proof.json")
 must(type(p) is dict and set(p)=={"scope","ordinarySelected","ordinaryInstalled","nativeVersion","isolatedVersion","rollForward","globalJsonSha256","nativeVersionSha256","nativeProbeSha256"} and p["scope"]=="current-native-builder" and p["ordinarySelected"]is None and p["ordinaryInstalled"]=="10.0.405","exact affected SDK proof schema")
 v=p["nativeVersion"]
 must(type(v) is str and re.fullmatch(r"[1-9][0-9]\.(?:0|[1-9][0-9]?)\.[1-9][0-9]{2}",v) and type(p["isolatedVersion"]) is str and p["isolatedVersion"]==v and p["rollForward"]=="disable","actual same stable native builder/isolated SDK")
 before=raw(root,"native-sdk-version.txt",32)
 must(before.decode("utf-8")==v and sha(before)==p["nativeVersionSha256"],"actual native version bytes")
 probe=raw(root,"native-sdk-probe.json",2048)
 q=parse(probe)
 must(sha(probe)==p["nativeProbeSha256"] and type(q) is dict and set(q)=={"exitCode","rowCount","rowsBounded","rows"} and strict_int(q["exitCode"]) and q["exitCode"]==0 and strict_int(q["rowCount"]) and q["rowCount"]==1 and q["rowsBounded"] is True and type(q["rows"]) is list and q["rows"]==[v],"actual bounded native SDK probe version/exit/row")
 pin=raw(root,"isolated-global.json",512)
 must(parse(pin)=={"sdk":{"version":v,"rollForward":"disable"}} and sha(pin)==p["globalJsonSha256"],"exact isolated generated SDK pin")
 after=raw(root,"sdk-isolated.out.txt",64)
 must(after.decode("utf-8").splitlines()==[v],"actual isolated SDK command output")
 good_process(json_read(root,"sdk-isolated.process.json"))
 return v
def verify(root):
 pre,post=raw(root,"ordinary-before.json",32*1024*1024),raw(root,"ordinary-after.json",32*1024*1024)
 must(pre==post,"exact ordinary binary bytes unchanged");rows=parse(pre)
 must(type(rows) is list and len(rows)==737 and len({x["path"] for x in rows})==737 and all(set(x)=={"path","sha256","bytes"} and strict_int(x["bytes"]) and x["bytes"]>=0 and re.fullmatch("[0-9a-f]{64}",x["sha256"]) for x in rows),"actual ordinary manifest roster")
 p=json_read(root,"source-proof.json")
 must(set(p)=={"head","parent","tree","firstHostedAttempt","coreSha256","fixtures","syntheticOnly","ordinarySourceChanged"} and re.fullmatch("[0-9a-f]{40}",p["head"]) and p["parent"]==P and p["tree"]==T and
      strict_int(p["firstHostedAttempt"]) and p["firstHostedAttempt"]==1 and p["coreSha256"]==SHA and p["fixtures"]==pins and p["syntheticOnly"] is True and p["ordinarySourceChanged"] is False,"exact hosted candidate/fixture source proof")
 for name in ("archive","restore","test"):good_process(json_read(root,name+".process.json"))
 sdk=sdk_proof(root)
 b=raw(root,"affected-native.trx");ids=trx_proof(b)
 return {"result":"PASS","actualNativeBodies":4,"actualPureBodies":5,"head":p["head"],"trxSha256":sha(b),"ordinaryManifestSha256":sha(pre),"actualTestIDs":ids,"actualSameNativeFixtureDotnetSdk":sdk,"syntheticLoopbackOnly":True,"genuineInternetFamilyBrowser":False}
if __name__=="__main__":
 ap=argparse.ArgumentParser();ap.add_argument("--raw",type=pathlib.Path,required=True);ns=ap.parse_args()
 print(json.dumps(verify(ns.raw),ensure_ascii=False,indent=2))
