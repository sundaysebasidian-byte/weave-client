"""Independent first-open observation on a fresh GitHub macOS guest. No consent clicks."""
import hashlib,json,os,pathlib,subprocess,time
assert os.environ['RUNNER_ENVIRONMENT']=='github-hosted' and os.environ['GITHUB_REPOSITORY_ID']=='1335945585'
work=pathlib.Path(os.environ['RUNNER_TEMP'])/'first-open'
work.mkdir()
os.chdir(work)
def command(*args,ok=True,limit=30):
    return subprocess.run(list(map(str,args)),text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=limit,check=ok)
url="https://github.com/"+os.environ['REPO']+"/releases/download/macos-v0.4.0/Weave-macOS-0.4.0-arm64.zip"
command('curl','-fsSL','--retry','2','--max-time','100','-o','Weave.zip',url,limit=230)
sha=hashlib.sha256(pathlib.Path('Weave.zip').read_bytes()).hexdigest()
assert sha==os.environ['RELEASE_SHA']
# curl does not normally model a browser download. Add a quarantine marker only
# to this guest's fresh copy, never remove it or change execution policy.
stamp=format(int(time.time()),'x')
quarantine='0083;'+stamp+';WeaveFirstOpenCheck;'
command('xattr','-w','com.apple.quarantine',quarantine,'Weave.zip')
command('ditto','-x','-k','--qtn','Weave.zip','.')
app=work/'Weave.app'
command('codesign','--verify','--deep','--strict','-R','=identifier "io.weave.client.macos" and certificate leaf = H"B084291FCB0CB32612587DAE7C7F4E21B7AEF099"',app)
if command('xattr','-p','com.apple.quarantine',app,ok=False).returncode:
    command('xattr','-w','com.apple.quarantine',quarantine,app)
assert command('xattr','-p','com.apple.quarantine',app).stdout.strip()
status=command('spctl','--status',ok=False).stdout.strip()
assessment=command('spctl','--assess','--type','execute','--verbose=3',app,ok=False)
result=dict(zipSHA256=sha,quarantine='test marker on anonymous copy',system=status,exit=assessment.returncode,
            assessment=assessment.stdout.replace(str(work),'guest')[:350],consentClicks=0)
print('FIRST-OPEN-POLICY',json.dumps(result))
assert command('pgrep','-x','WeaveMac',ok=False).returncode
opener=subprocess.Popen(['open','-n',app],stdout=subprocess.PIPE,stderr=subprocess.PIPE)
time.sleep(7)
result['openExit']=opener.poll()
result['running']=command('pgrep','-x','WeaveMac',ok=False).returncode==0
# Restrict the accessibility read to Weave-related warning text. No top-level screenshot.
script="""tell application "System Events"
    repeat with p in (every application process whose name is "CoreServicesUIAgent" or name is "XProtect" or name is "syspolicyd")
        repeat with win in windows of p
            try
                set msg to value of every static text of win as text
                if msg contains "Weave" then return msg
            end try
        end repeat
    end repeat
    return ""
end tell"""
try:
    ui=command('osascript','-e',script,ok=False,limit=8)
    result['warning']=ui.stdout.strip()[:350] if ui.returncode==0 and "Weave" in ui.stdout else None
except subprocess.TimeoutExpired: result['warning']=None
print('FIRST-OPEN',json.dumps(result,ensure_ascii=False))
if opener.poll() is None:opener.terminate()
