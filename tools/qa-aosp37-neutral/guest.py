"""Only an owned disposable x86 stock system UI diagnostic; no APK commands."""
import hashlib,json,os,re,struct,subprocess,sys,binascii
from pathlib import Path
from owner import source_scope,need
import readiness
PNG_SIG=b"\x89PNG\r\n\x1a\n"
def png_valid(b):
 if not 33<=len(b)<=8*1024*1024 or b[:8]!=PNG_SIG:return False
 pos=8;seen_idat=False;first=True
 while pos+12<=len(b):
  n=struct.unpack(">I",b[pos:pos+4])[0];k=b[pos+4:pos+8];end=pos+12+n
  if end>len(b):return False
  data=b[pos+8:pos+8+n];crc=struct.unpack(">I",b[pos+8+n:end])[0]
  if binascii.crc32(k+data)!=crc:return False
  if first:
   if k!=b"IHDR" or n!=13 or not all(0<x<=4096 for x in struct.unpack(">II",data[:8])):return False
   first=False
  elif k==b"IHDR":return False
  if k==b"IDAT" and n>0:seen_idat=True
  if k==b"IEND":return n==0 and end==len(b) and seen_idat
  pos=end
 return False
def result_pin(b):return {"bytes":len(b),"sha256":hashlib.sha256(b).hexdigest()}
def write_json(p,x):
 with p.open("x") as f:json.dump(x,f,sort_keys=True,indent=2)
def run(argv,timeout=12,maximum=512*1024):
 try:
  p=subprocess.run(argv,capture_output=True,timeout=timeout,check=False)
  if len(p.stdout)+len(p.stderr)>maximum: return 125,b"",b"output limit"
  return p.returncode,p.stdout,p.stderr
 except subprocess.TimeoutExpired:return 124,b"",b"command timed out"
def main():
 scope=source_scope()
 out=Path(os.environ["WEAVE_TEST_RESULTS"]);runner=Path(os.environ["RUNNER_TEMP"]);sdk=Path(os.environ["ANDROID_HOME"])
 need(out==runner/"weave-aosp37-neutral-results" and out.is_dir() and not out.is_symlink(),"owned result")
 owner=os.environ.get("WEAVE_HVF_EMULATOR_OWNER","");pid=os.environ.get("WEAVE_TEST_EMULATOR_PID","")
 need(os.environ.get("WEAVE_ISOLATED_EMULATOR")=="1" and os.environ.get("WEAVE_TEST_ADB_PORT")=="5041" and
      os.environ.get("WEAVE_TEST_BOOT_TIMEOUT")=="840" and os.environ.get("WEAVE_TEST_STOCK_LAUNCHER")=="com.android.launcher3" and
      re.fullmatch(r"[1-9][0-9]*:[1-9][0-9]*:[0-9a-f]{64}",owner) and owner.split(":")[0]==pid,
      "exact owned neutral child contract")
 start=json.loads((out/"owned-host-start.json").read_text());need(start["emulator_token"]==owner and start["emulator"]["pid"]==int(pid),"exact parent-minted emulator token")
 adb=str(sdk/"platform-tools/adb");target=[adb,"-P","5041","-s","emulator-5580"]
 identity=False;passed=False;error=None;diagnostics={}
 def query(label,*cmd,timeout=12,maximum=512*1024):
  code,b,e=run(target+list(cmd),timeout,maximum)
  (out/(label+".stdout")).open("xb").write(b)
  (out/(label+".stderr")).open("xb").write(e)
  diagnostics[label]={"exit":code,"stdout":result_pin(b),"stderr":result_pin(e)}
  return code,b,e
 try:
  # Preserve exact original boot deadline, no pre-boot Binder traffic or retry.
  with (out/"guest-readiness.txt").open("x") as f:
   import contextlib
   with contextlib.redirect_stdout(f):readiness.wait_ready(adb,"emulator-5580",5041,840,int(pid))
  code,b,e=run([adb,"-P","5041","devices"]);need(code==0 and not e and re.findall(rb"^([^\s]+)\s+device\s*$",b,re.M)==[b"emulator-5580"],"sole exact private guest")
  (out/"adb-devices.txt").open("xb").write(b)
  for name,key,expected in (("qemu","ro.kernel.qemu",b"1"),("abi","ro.product.cpu.abi",b"x86_64"),("sdk","ro.build.version.sdk",b"37")):
   c,o,e=query("guest-"+name,"shell","getprop",key);need(c==0 and not e and o.strip()==expected,"guest architecture/version identity")
  identity=True
  c,b,e=query("preexisting-weave-packages","shell","pm","list","packages","io.weave.client")
  need(c==0 and not e and not b.strip(),"no preexisting Weave APKs on fresh guest")
  # Exact previous Settings focus/resume twice and stock launcher return, no weakening.
  readiness.check_guest_ui(adb,"emulator-5580",5041,out/"neutral-settings.txt","com.android.launcher3")
  c,b,e=query("post-weave-packages","shell","pm","list","packages","io.weave.client")
  need(c==0 and not e and not b.strip(),"no Weave APK after neutral UI check")
  passed=True
 except Exception as e:
  error=type(e).__name__+": "+str(e)
 finally:
  if identity:
   # Capture after original terminal decision, while the same private owner remains alive.
   name="neutral-returned-launcher" if passed else "neutral-failed"
   c,b,e=query(name,"exec-out","screencap","-p",timeout=15,maximum=8*1024*1024)
   if c==0 and not e and png_valid(b):(out/(name+".png")).open("xb").write(b)
   else:
    if passed:passed=False;error="neutral screenshot invalid after genuine launcher return"
   for label,cmd in (("logcat-platform",("shell","logcat","-d","-t","1500","-v","threadtime","-s","ActivityTaskManager","ActivityManager","WindowManager","AndroidRuntime","SurfaceFlinger")),
             ("settings-process-memory",("shell","dumpsys","meminfo","com.android.settings")),
             ("guest-cpu",("shell","dumpsys","cpuinfo"))):
    query(label,*cmd)
  write_json(out/"neutral-terminal.json",{"schema":"aosp37-neutral-only-v1","scope":scope,"emulator_token":owner,
        "guest_identity":identity,"neutral_pass":passed,"error":error,"diagnostics":diagnostics,"app_install_count":0,"app_instrumentation_count":0,"signed_or_release_acceptance":False})
 return 0 if passed else 1
if __name__=="__main__":sys.exit(main())
