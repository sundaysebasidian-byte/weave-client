"""Run against a dedicated, seeded emulator currently displaying the target scrollable list."""
import argparse, csv, json, math, re, statistics, subprocess, time


def nearest(xs,q):
    return sorted(xs)[max(0, math.ceil(q*len(xs))-1)] if xs else None


def frames(raw):
    times, late, seen = [], [], set()
    for block in raw.split('---PROFILEDATA---')[1::2]:
        for row in csv.DictReader(block.strip().splitlines()):
            try:
                a,b=int(row['IntendedVsync']),int(row['FrameCompleted'])
                if int(row['Flags']) or not 0 < a < b or b-a > 5_000_000_000 or (a,b) in seen: continue
                seen.add((a,b)); times.append((b-a)/1e6)
                d=int(row.get('FrameDeadline') or 0)
                if a < d < a+1_000_000_000: late.append(b>d)
            except (KeyError,TypeError,ValueError): continue
    return dict(frames=len(times),p50_ms=nearest(times,.5),p95_ms=nearest(times,.95),p99_ms=nearest(times,.99),deadline_samples=len(late),missed_deadline_pct=100*sum(late)/len(late) if late else None)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for flag in ['serial','build-id','fixture-id','screen','package']: p.add_argument('--'+flag,required=True)
    p.add_argument('--repeats',type=int,default=7); a=p.parse_args()
    if not re.fullmatch(r'emulator-[0-9]+',a.serial) or not re.fullmatch(r'io\.weave\.client\.next(?:\.acceptance)?',a.package): p.error('dedicated local Weave emulator only')
    if a.repeats<1: p.error('repeats must be positive')
    def adb(*args):
        return subprocess.check_output(['adb','-s',a.serial,'shell',*args],text=True,timeout=90)
    if adb('getprop','ro.kernel.qemu').strip()!='1': p.error('not emulator')
    def foreground():
        if not any(a.package+'/' in line and ('mCurrentFocus' in line or 'mFocusedApp' in line) for line in adb('dumpsys','window','windows').splitlines()): raise RuntimeError('Weave must be foreground')
    def mem():
        match=re.search(r'TOTAL PSS:\s*([0-9]+)',adb('dumpsys','meminfo',a.package)); return int(match[1]) if match else None
    def cpu(pid):
        try:
            raw=adb('cat','/proc/'+pid+'/stat'); fields=raw.rsplit(')',1)[1].split(); return int(fields[11])+int(fields[12])
        except (IndexError, ValueError, subprocess.CalledProcessError): return None
    foreground(); size=re.findall(r'(\d+)x(\d+)',adb('wm','size')); w,h=map(int,size[-1]); hz=adb('getconf','CLK_TCK').strip()
    result={'config':vars(a),'fingerprint':adb('getprop','ro.build.fingerprint').strip(),'size':[w,h],'workload':'eight alternating 250ms vertical swipes; main process only','runs':[]}
    for _ in range(a.repeats):
        foreground(); pid=adb('pidof','-s',a.package).strip()
        if not pid.isdigit():raise RuntimeError('no PID')
        pss0=mem(); adb('dumpsys','gfxinfo',a.package,'reset'); start=cpu(pid); t=time.monotonic()
        steps=['input swipe %d %d %d %d 250'%(w//2,int(h*y),w//2,int(h*z)) for y,z in [(0.72,.32),(.32,.72)]*4]
        adb('; '.join(steps)); time.sleep(.4); end=cpu(pid); elapsed=time.monotonic()-t
        stats=frames(adb('dumpsys','gfxinfo',a.package,'framestats')); foreground()
        if adb('pidof','-s',a.package).strip()!=pid:raise RuntimeError('process restarted')
        stats.update(pss_before_kib=pss0,pss_after_kib=mem(),cpu_pct_one_core=(100*(end-start)/int(hz)/elapsed if start is not None and end is not None and hz.isdigit() and int(hz)>0 else None),wall_s=elapsed);result['runs'].append(stats)
    print(json.dumps(result,indent=2))
if __name__=='__main__':main()
