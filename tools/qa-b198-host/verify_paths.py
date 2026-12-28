#!/usr/bin/env python3
"""Predeclared Kotlin-host diagnostic parser. No native/release result from this file alone."""
import argparse,json,pathlib,re,statistics,sys
ROSTERS={
 "observe":{"observe-0-empty":120,"observe-1-day":120,"observe-12-month":120,"observe-128-mixed":40,"observe-2000-actual":10},
 "encode":{"encode-0":256,"encode-1":256,"encode-12":256,"encode-128":64,"encode-512":16},
 "map":{"map-0-gap":256,"map-1-valid":256,"map-48-valid":64,"map-4096-gap":1,"map-4096-original":1}}
TARGETS={"observe-2000-actual","encode-128","map-4096-original"}
WORKER=re.compile(r"B198-PATH-WORKER scope=(observe|encode|map) warmup=(20|152) fork=([123]) worker=(\d+) pid=(\d+) start=(\d+)")
ROW=re.compile(r"B198-PATH ([a-z0-9-]+) calls=(\d+) old=([0-9,;-]+) new=([0-9,;-]+)")
def rows(s):
 r=[tuple(map(int,x.split(','))) for x in s.split(';')]
 if len(r)!=40 or any(len(x)!=5 or min(x[:2])<=0 or min(x[2:4])<0 or x[4]<-1 for x in r):raise ValueError("raw pair shape")
 return r
def one(text):
 headers=[WORKER.fullmatch(l) for l in text.splitlines() if l.startswith("B198-PATH-WORKER")]
 if len(headers)!=1 or not headers[0]:raise ValueError("exact worker receipt")
 scope,w,f,worker,pid,start=headers[0].groups();w,f,worker,pid,start=map(int,(w,f,worker,pid,start))
 if min(worker,pid,start)<=0:raise ValueError("worker identity")
 results={};hold=[]
 for line in text.splitlines():
  if not line.startswith("B198-PATH "):continue
  m=ROW.fullmatch(line)
  if not m:raise ValueError("malformed raw")
  l,c,a,b=m.groups()
  if l in results or ROSTERS[scope].get(l)!=int(c):raise ValueError("exact label/calls")
  a,b=rows(a),rows(b);v={}
  for view,idx in (("all",list(range(40))),("noGC",[i for i in range(40) if a[i][3]==b[i][3]==0])):
   if len(idx)<20:raise ValueError("noGC minimum")
   stats={}
   for j,metric in enumerate(("cpu","wall","allocatedBytes")):
    zeroPlus=sum(a[i][j]==0 and b[i][j]>0 for i in idx)
    ratios=[b[i][j]/a[i][j] for i in idx if a[i][j]>0]
    ratio=statistics.median(ratios) if ratios else (1.0 if not zeroPlus else None)
    stats[metric]={"ratio":ratio,"priorMedian":statistics.median(a[i][j] for i in idx),
     "currentMedian":statistics.median(b[i][j] for i in idx),"currentWins":sum(b[i][j]<a[i][j] for i in idx),"zeroBaselinePositiveCurrent":zeroPlus}
    if ratio is None or ratio>1 or zeroPlus:hold.append({"label":l,"view":view,"metric":metric,"reason":"adverse"})
   if l in TARGETS and (stats["allocatedBytes"]["ratio"] is None or stats["allocatedBytes"]["ratio"]>.90 or
           not any(stats[m]["ratio"] is not None and stats[m]["ratio"]<=.90 for m in ("cpu","wall"))):
    hold.append({"label":l,"view":view,"reason":"target-not-material"})
   v[view]={"pairs":len(idx),"metrics":stats}
  results[l]=v
 if set(results)!=set(ROSTERS[scope]):raise ValueError("incomplete scope")
 return (scope,w,f),(pid,start),{"worker":worker,"results":results,"holds":hold,"native":False}
def aggregate(texts,scope):
 expected={(s,w,f) for s in (ROSTERS if scope=="all" else [scope]) for w in (20,152) for f in (1,2,3)}
 data={};workers=set()
 for t in texts:
  k,p,v=one(t)
  if k in data or p in workers:raise ValueError("duplicate worker/scope")
  data[k]=v;workers.add(p)
 if set(data)!=expected:raise ValueError("incomplete or extraneous worker roster")
 return {"scope":scope,"workers":len(workers),"allPassed":all(not v["holds"] for v in data.values()),
         "actualNative":False,"releaseReady":False,"results":{"|".join(map(str,k)):v for k,v in sorted(data.items())}}
def controls():
 def fake(s="observe",w=20,f=1,p=1,gain=80,gc=0,amount=40):
  a=";".join(["100,100,100,0,0"]*amount);b=";".join([f"{gain},{gain},{gain},{gc},0"]*amount)
  return f"B198-PATH-WORKER scope={s} warmup={w} fork={f} worker=1 pid={p} start=1\n"+"\n".join(f"B198-PATH {l} calls={c} old={a} new={b}" for l,c in ROSTERS[s].items())
 good=fake();assert not one(good)[2]["holds"]
 assert one(fake(gain=95))[2]["holds"]
 assert one(fake(gain=101))[2]["holds"]
 for bad in [good+"\n"+good,fake(amount=39),fake(gc=1),good.replace("calls=120","calls=119",1),good.rsplit("\n",1)[0]]:
  try:one(bad)
  except ValueError:pass
  else:raise AssertionError("false acceptance")
 ts=[fake(s,w,f,i+1) for i,(s,w,f) in enumerate((s,w,f) for s in ROSTERS for w in (20,152) for f in (1,2,3))]
 assert aggregate(ts,"all")["allPassed"]
 for bad in [ts[:-1],ts+[ts[0]]]:
  try:aggregate(bad,"all")
  except ValueError:pass
  else:raise AssertionError("false complete roster")
 print("SYNTHETIC CONTROLLER controls=11 PASS; not actual Kotlin or performance")
if __name__=="__main__":
 p=argparse.ArgumentParser();p.add_argument("--selftest",action="store_true");p.add_argument("--scope",choices=("all","observe","encode","map"),default="all");p.add_argument("logs",type=pathlib.Path,nargs="*");a=p.parse_args()
 if a.selftest:controls()
 else:
  r=aggregate([f.read_text() for f in a.logs],a.scope);print(json.dumps(r,sort_keys=True,indent=2));sys.exit(0 if r["allPassed"] else 1)
