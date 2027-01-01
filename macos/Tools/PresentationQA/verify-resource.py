"""Raw per-PID benchmark verification; actual native inputs are mandatory for a claim."""
import math,statistics,json
def percentile(v,p):
    v=sorted(v);assert v and 0<p<=1
    return v[math.ceil(len(v)*p)-1]
def verify(rows):
    assert rows and all(r.get("seconds",0)>0 for r in rows)
    results={}
    for row in rows:
        label=row['label'];assert label not in results
        points=row['samples'];assert len(points)>=3
        expected=set(row['owners']);assert 'WeaveMac' in expected
        if row['connected']:assert 'mihomo' in expected and row['tun'] and row['mode']=='tun'
        if row['tun'] and row['connected']:assert 'WeaveCoreServiceHost' in expected
        if not row['connected']:assert 'mihomo' not in expected and 'WeaveCoreServiceHost' not in expected
        pids=list(row['owners'].values());assert len(pids)==len(set(pids)) and all(isinstance(pid,int) and pid>1 for pid in pids)
        time=[p['t'] for p in points];assert all(b>a for a,b in zip(time,time[1:]))
        assert abs((time[-1]-time[0])-row['seconds'])<.02
        tick=row['tick_ns'];assert math.isfinite(tick) and tick>0
        for p in points:
            assert set(p['procs'])==expected
            assert all(len(samples)==6 and all(isinstance(v,int) and v>=0 for v in samples) and samples[0]>0 and samples[1]>0 for samples in p['procs'].values())
        proc={};series={name:[p['procs'][name] for p in points] for name in sorted(expected)}
        series['all']=[[sum(p['procs'][k][i] for k in expected) for i in range(6)] for p in points]
        for name,values in series.items():
            assert all(all(b[i]>=a[i] for i in range(2,6)) for a,b in zip(values,values[1:]))
            elapsed=time[-1]-time[0];avg=[statistics.mean(x[i] for x in values) for i in range(2)]
            proc[name]=dict(footprintMB=round(avg[0]/1e6,3),rssMB=round(avg[1]/1e6,3),
               footprintMiB=round(avg[0]/(1<<20),3),rssMiB=round(avg[1]/(1<<20),3),
               footprintP95MB=round(percentile([x[0]/1e6 for x in values],.95),3),
               rssP95MB=round(percentile([x[1]/1e6 for x in values],.95),3),
               footprintPeakMB=round(max(x[0] for x in values)/1e6,3),rssPeakMB=round(max(x[1] for x in values)/1e6,3),
               footprintFirstMB=round(values[0][0]/1e6,3),footprintLastMB=round(values[-1][0]/1e6,3),
               rssFirstMB=round(values[0][1]/1e6,3),rssLastMB=round(values[-1][1]/1e6,3),
               cpuPct=round((values[-1][2]-values[0][2])*tick*1e-7/elapsed,4),
               irqPerSec=round((values[-1][3]-values[0][3])/elapsed,4),
               idleWakePerSec=round((values[-1][4]-values[0][4])/elapsed,4),
               writeBytesPerSec=round((values[-1][5]-values[0][5])/elapsed,3))
        timings=row['transferMs'];assert row['requests']==len(timings) and row['transferErrors']==0
        assert all(math.isfinite(t) and t>0 for t in timings)
        assert row['windowOwnerCount']>=0
        if row['compact'] or not row['mainVisible']:assert row['onscreenMainCount']==0 and row['onscreenMiniCount']==0
        if row['compact']:assert row['axWindowCount']==0 and row['cgMainMiniCount']==0 and row['mainWindowCount']==0 and row['miniWindowCount']==0
        if row['connected']:assert row['probeBefore'] is True and row['probeAfter'] is True and row['transferErrors']==0
        results[label]={"processes":proc,"mode":row['mode'],"compact":row['compact'],"samples":len(points),
                        "duration":row['seconds'],"networkLedgerDelta":row['ledgerDelta'],
                        "requests":len(timings),"localThroughputMBps":round(len(timings)*524288/row["seconds"]/1e6,3) if timings else None,
                        "localP95ms":round(percentile(timings,.95),3) if timings else None,
                        "measurementBoundary":"RSS sums can double-count shared pages; physical footprint separately reported."}
    return results
def summarize(results):
    labels=set()
    for variant in ("old","candidate"):
      labels.update(variant+"-"+mode+"-"+str(order)+"-"+phase for mode in ("tun",) for order in (1,2)
                    for phase in ("home","all-pages-home","capacity","background-capacity","idle-closed"))
      labels.update(variant+"-"+mode+"-1-32-active-connections" for mode in ("tun",))
      labels.update([variant+"-disconnected",variant+"-paused-tun",variant+"-paused-idle",
                     variant+"-large-home",variant+"-large-all-pages-5min",
                     variant+("-large-compact-idle" if variant=="candidate" else "-large-background")])
    labels.update("candidate-"+mode+"-"+phase for mode in ("tun",) for phase in ("compact-live","compact-cold"))
    missing=sorted(labels-results.keys());unexpected=sorted(results.keys()-labels)
    pairs={}
    keys=("footprintMB","rssMB","footprintP95MB","rssP95MB","footprintPeakMB","rssPeakMB","cpuPct","idleWakePerSec")
    for label,after in results.items():
      if not label.startswith("candidate-"):continue
      old_label="old-"+label[len("candidate-"):]
      if old_label not in results:continue
      before=results[old_label];a=after["processes"]["all"];b=before["processes"]["all"]
      pairs[label]={"before":old_label,"totalDelta":{key:round(a[key]-b[key],3) for key in keys}}
    goals={}
    for label,row in results.items():
      if not label.startswith("candidate-"):continue
      limit=50 if row["compact"] else 100
      total=row["processes"]["all"];app=row["processes"]["WeaveMac"]
      fields=("footprintMB","rssMB","footprintP95MB","rssP95MB","footprintPeakMB","rssPeakMB")
      goals[label]={"limitMB":limit,"total":{key:total[key]<limit for key in fields},
                    "appOnly":{key:app[key]<limit for key in fields}}
    return {"actualExpectedLabels":len(labels),"actualObservedLabels":len(results),
            "coverageComplete":not missing and not unexpected,"missing":missing,"unexpected":unexpected,
            "pairedObservedTotals":pairs,"declaredTargetNotAdmissionGate":goals,"measurements":results}
def selftest():
    import copy
    row=dict(label="fixture",seconds=2.0,tick_ns=1.0,owners={"WeaveMac":2,"mihomo":3,"WeaveCoreServiceHost":4},connected=True,tun=True,compact=True,
             mainVisible=False,mainWindowCount=0,miniWindowCount=0,windowOwnerCount=0,axWindowCount=0,cgMainMiniCount=0,onscreenMainCount=0,onscreenMiniCount=0,
             probeBefore=True,probeAfter=True,transferErrors=0,requests=0,transferMs=[],ledgerDelta={"upload":0,"download":0},mode="tun",
             samples=[{"t":float(i),"procs":{"WeaveMac":[20_000_000,80_000_000,i*7,2*i,i,0],"mihomo":[15_000_000,40_000_000,i*5,4*i,2*i,0],"WeaveCoreServiceHost":[1_000_000,2_000_000,0,0,0,0]}} for i in range(3)])
    a=verify([row])["fixture"]["processes"]["all"];assert a["footprintMB"]==36 and a["rssMB"]==122
    controls=[]
    for name,change in [
      ('missing core',lambda r:r['samples'][0]['procs'].pop('mihomo')),
      ('connected system proxy out of scope',lambda r:r.update(tun=False,mode='proxy')),
      ('missing TUN service',lambda r:r['owners'].pop('WeaveCoreServiceHost')),
      ('unknown helper',lambda r:r['samples'][0]['procs'].update(helper=[1,1,0,0,0,0])),
      ('duplicate PIDs',lambda r:r['owners'].update(mihomo=2)),
      ('fake zero',lambda r:r['samples'][1]['procs']['WeaveMac'].__setitem__(0,0)),
      ('counter reversed',lambda r:r['samples'][1]['procs']['mihomo'].__setitem__(3,99)),
      ('compact retained UI',lambda r:r.update(mainWindowCount=1)),
      ('real flow missing',lambda r:r.update(probeAfter=False))]:
        v=copy.deepcopy(row);change(v)
        try:verify([v])
        except (AssertionError,KeyError,ValueError,TypeError):controls.append(name);continue
        raise AssertionError(name)
    reduced=summarize({"candidate-tun-1-home":verify([row])["fixture"]})
    assert not reduced["coverageComplete"] and reduced["actualExpectedLabels"]==36 and reduced["actualObservedLabels"]==1
    assert not reduced["declaredTargetNotAdmissionGate"]["candidate-tun-1-home"]["total"]["rssMB"]
    return {"arithmeticOnly":True,"passed":True,"adverse":controls+["incomplete roster is not complete","footprint target does not imply RSS target"]}
if __name__=='__main__':
    import sys
    if sys.argv[1:]==['--selftest']:print(json.dumps(selftest()))
    else:
        with open(sys.argv[1]) as f: result=summarize(verify([json.loads(l) for l in f]))
        print(json.dumps(result,indent=2))
        if not result["coverageComplete"]:sys.exit(3)
