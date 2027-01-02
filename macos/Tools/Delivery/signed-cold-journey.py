"""Extra, independent original-signed 0.5.3 cold witness on the same disposable OTA runner."""
import hashlib,json,os,pathlib,plistlib,re,selectors,statistics,subprocess,sys,time
from pathlib import Path
BID='io.weave.client.macos'
OPT='weave.macos.lightweight-startup'
QUAL='weave.macos.lightweight-qualified-binary'
LEAF='B084291FCB0CB32612587DAE7C7F4E21B7AEF099'
WORKFLOW='macOS 0.5.2 to 0.5.3 public previous-client update'
def require(ok,reason):
    if not ok:raise RuntimeError(reason)
def command(args,timeout=20):
    return subprocess.run(list(map(str,args)),capture_output=True,text=True,timeout=timeout)
def emit(stage,**values):print('SIGNED_COLD '+json.dumps(dict(stage=stage,**values),sort_keys=True),flush=True)
def parse_native(proc):
    row=json.loads(proc.stdout)
    require(proc.returncode==0 and type(row) is dict and row.get('ok') is True,'native observer failed')
    return row
def scalar_census(row):
    # Only fixed numerical/boolean values from the exact native observer; no arbitrary stdout.
    if type(row) is not dict:return {}
    keys=('ok','axTrusted','cgAllowed','singlePress','axResult','readyMain','visibleMain','visibleMini','settingsRailMatches','samples','knownAX','peakMain','peakMini','peakAX','finalAXStatus','finalAXWindows','dockRegular','dockAccessory','regularDockSamples')
    return {k:row[k] for k in keys if k in row and type(row[k]) in (int,bool)}
def actual_pref():
    proc=subprocess.run(['defaults','export',BID,'-'],capture_output=True,timeout=8)
    require(proc.returncode==0,'owned fixture defaults unavailable')
    raw=plistlib.loads(proc.stdout);return {k:raw[k] for k in (OPT,QUAL) if k in raw}
def pids(name):
    proc=command(['pgrep','-x',name],5)
    require(proc.returncode in (0,1),'process census failed')
    result=proc.stdout.split()
    require(all(x.isdigit() and int(x)>1 for x in result),'invalid process census')
    return [int(x) for x in result]
def physical(proc):
    if proc.returncode!=0:return None
    try:row=json.loads(proc.stdout)
    except ValueError:return None
    if not isinstance(row,dict) or row.get('ok') is not True:return None
    if all(type(row.get(k)) is int and 0<row[k]<2**48 for k in ('physicalBytes','residentBytes')):
        return row['physicalBytes']/1048576
    return None
def sha(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def run(out,work,app,expected_sha,original_pid):
    require(os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted' and os.environ.get('GITHUB_REPOSITORY_ID')=='1335945585' and os.environ.get('GITHUB_WORKFLOW')==WORKFLOW and os.environ.get('GITHUB_JOB')=='previous-client','not exact hosted isolated OTA')
    require(app.resolve()==Path(os.environ['RUNNER_TEMP']).resolve()/'old/Weave.app' and not app.is_symlink() and out.resolve()==Path(os.environ['RUNNER_TEMP']).resolve()/'receipt' and work.resolve().parent==Path(os.environ['RUNNER_TEMP']).resolve() and work.name.startswith('weave-ota-052-to-053.'),'owned app/output/work mismatch')
    require(re.fullmatch('[0-9a-f]{64}',expected_sha) and sha(app/'Contents/MacOS/WeaveMac')==expected_sha and plistlib.loads((app/'Contents/Info.plist').read_bytes())['CFBundleShortVersionString']=='0.5.3','not exact installed public 0.5.3')
    verify=command(['codesign','--verify','--deep','--strict','-R',f'=identifier "{BID}" and certificate leaf = H"{LEAF}"',app],20)
    require(verify.returncode==0,'original signer invalid')
    require(pids('WeaveMac')==[original_pid] and not pids('mihomo') and not pids('WeaveCoreServiceHost'),'not inactive exact signed app')
    initial=actual_pref();require(initial.get(OPT,False) is False,'prior opt-in not disabled')
    probe=work/'signed-cold-probe';census=work/'signed-resource-census';src=Path(__file__).resolve().parent
    result=command(['swiftc',src/'signed-cold-probe.swift','-o',probe],60)
    if result.returncode!=0:emit('hold',reason='native-probe-build',exit=result.returncode);return 2
    try:
        comp=command(['clang','-std=gnu11','-O2','-Wall','-Wextra','-Werror',src/'signed-resource-census.c','-o',census],30)
        resource_exit=comp.returncode
    except subprocess.TimeoutExpired:resource_exit=124
    except OSError:resource_exit=127
    have_physical=resource_exit==0 and census.is_file() and not census.is_symlink()
    emit('resource-observer',available=have_physical,exit=resource_exit)
    touched=False;pid=original_pid;status=2;cleanup=True
    def native(action,wanted=None):
        actual=command([probe,action,app,str(pid if wanted is None else wanted)],12)
        try:row=parse_native(actual)
        except (RuntimeError,ValueError):
            try:unverified=json.loads(actual.stdout)
            except ValueError:unverified={}
            emit('native-hold',operation=action,exit=actual.returncode,**scalar_census(unverified))
            raise
        if wanted!=0:require(row.get('pid')==pid,'owned process witness mismatch')
        return row
    def wait_ready():
        deadline=time.monotonic()+18;last={}
        while time.monotonic()<deadline:
            try:
                last=native('ready-main')
                if last.get('readyMain')==1 and last.get('dockRegular') is True:return
            except (RuntimeError,ValueError,subprocess.TimeoutExpired):pass
            time.sleep(.25)
        emit('ready-main-hold',**scalar_census(last))
        raise RuntimeError('real full library rail not reached')
    def sample(stage):
        rss=[];foot=[]
        for _ in range(4):
            require(pids('WeaveMac')==[pid] and not pids('mihomo') and not pids('WeaveCoreServiceHost'),'fixture started an unrelated/connected process')
            native('pid')
            q=command(['ps','-o','rss=','-p',pid],6)
            require(q.returncode==0 and q.stdout.strip().isdigit() and int(q.stdout.strip())>0,'no RSS sample')
            rss.append(int(q.stdout.strip()))
            if have_physical:
                try:
                    f=physical(command([census,pid,app/'Contents/MacOS/WeaveMac'],8))
                    if f is not None:foot.append(f)
                except (OSError,subprocess.TimeoutExpired):pass
            native('pid');time.sleep(.5)
        emit(stage,appOnly=True,coreAndHost=0,samples=4,rssKiBMedian=statistics.median(rss),physicalSamples=len(foot),physicalMiBMedian=statistics.median(foot) if len(foot)==4 else None)
    def quit_owned():
        current=pids('WeaveMac')
        if not current:return
        require(len(current)==1,'ambiguous owned process')
        require(command([work/'window','quit'],8).returncode==0,'ordinary owned quit rejected')
        deadline=time.monotonic()+20
        while time.monotonic()<deadline:
            if not pids('WeaveMac'):return
            time.sleep(.25)
        raise RuntimeError('ordinary owned quit not observed')
    def restore_prefs():
        # Restore only the two test-owned preferences captured before actual UI interaction.
        for k in (OPT,QUAL):
            if k not in initial:
                command(['defaults','delete',BID,k],8)
            else:
                value=initial[k]
                if type(value) is bool:args=['-bool','true' if value else 'false']
                elif type(value) is str:args=['-string',value]
                else:raise RuntimeError('unexpected original fixture preference')
                require(command(['defaults','write',BID,k,*args],8).returncode==0,'fixture preference restore failed')
        require(actual_pref()==initial,'fixture preferences not restored')
    try:
        cap=native('capabilities',0);require(cap.get('axTrusted') is True and cap.get('cgAllowed') is True,'previously granted native observation unavailable')
        wait_ready();sample('signed-ordinary-idle')
        settings=native('settings');require(settings.get('singlePress') is True,'settings not unique')
        touched=True
        opt=native('enable');require(opt.get('singlePress') is True,'opt-in not uniquely dispatched')
        deadline=time.monotonic()+12
        while time.monotonic()<deadline:
            p=actual_pref()
            if p.get(OPT) is True and p.get(QUAL)==expected_sha:break
            time.sleep(.25)
        else:raise RuntimeError('real signed current binary opt-in not qualified')
        emit('actual-opt-in',qualifiedExact=True,singlePress=True)
        quit_owned()
        with subprocess.Popen([str(probe),'watch-cold',str(app),'0'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True) as watcher:
            try:
                with selectors.DefaultSelector() as sel:
                    sel.register(watcher.stdout,selectors.EVENT_READ)
                    require(bool(sel.select(timeout=10)) and watcher.stdout.readline().strip()=='READY','native prelaunch observer not armed')
                require(command(['open','-n',app],15).returncode==0,'owned signed cold launch request failed')
                raw,_=watcher.communicate(timeout=38)
                row=json.loads(raw)
                emit('native-cold-census',exit=watcher.returncode,**scalar_census(row))
                require(watcher.returncode==0 and row.get('ok') is True,'actual cold witness failed')
            finally:
                if watcher.poll() is None:watcher.terminate();watcher.wait(timeout=5)
        pid=row.get('pid');require(type(pid) is int and pid>1 and pid!=original_pid,'cold process not new')
        require(all(type(row.get(k)) is int and row[k]==0 for k in ('peakMain','peakMini','peakAX','finalAXWindows')) and row.get('dockAccessory') is True,'cold constructed owned window or lost Dock accessory policy')
        emit('actual-native-cold',peakMain=row['peakMain'],peakMini=row['peakMini'],peakAX=row['peakAX'],samples=row.get('samples'),knownAX=row.get('knownAX'),dockAccessory=True,regularDockSamples=row.get('regularDockSamples'))
        sample('signed-cold-idle')
        reopen=native('menu-open-main');require(reopen.get('ok') is True,'menu reopen action unavailable')
        wait_ready();require(pids('WeaveMac')==[pid],'reopen created another process')
        emit('actual-menu-reopen',samePID=True,readyMain=True)
        status=0
    except (OSError,ValueError,RuntimeError,subprocess.TimeoutExpired) as error:
        emit('hold',reason=str(error) if isinstance(error,RuntimeError) else type(error).__name__)
    finally:
        if touched:
            try:quit_owned();restore_prefs()
            except (OSError,ValueError,RuntimeError,subprocess.TimeoutExpired):
                cleanup=False
        emit('terminal',actualSignedCold=(status==0 and cleanup),fixturePreferencesRestored=cleanup,cleanup=cleanup)
    return status if cleanup else 3
if __name__=='__main__':
    if len(sys.argv)!=6:sys.exit(64)
    try:
        sys.exit(run(*map(Path,sys.argv[1:4]),sys.argv[4],int(sys.argv[5])))
    except (RuntimeError,ValueError,OSError,subprocess.TimeoutExpired) as error:
        emit('hold',reason=str(error) if isinstance(error,RuntimeError) else type(error).__name__);sys.exit(2)
