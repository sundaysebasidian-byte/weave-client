package io.weave.qa.coverage.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.graphics.Bitmap;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.json.JSONObject;

/** Full ordinary ARM acceptance only. No production signer or public-internet claim. */
public final class OwnedFullArmInstrumentation extends Instrumentation {
 private static final String TARGET="io.weave.qa.coverage.harness", METHOD="testFullArmManagedStorage", RC="__WEAVE_FULL_ARM_EXIT__=";
 private static final String[] PKGS={"io.weave.client.next","io.weave.client.next.test","io.weave.client.next.acceptance","io.weave.client.next.acceptance.test"};
 private static final String[] APK_PATHS={"/data/local/tmp/weave-arm-ordinary-app.apk","/data/local/tmp/weave-arm-ordinary-test.apk","/data/local/tmp/weave-arm-picker-app.apk","/data/local/tmp/weave-arm-picker-test.apk"};
 private static final String RESULT_BASE="/sdcard/Android/data/"+TARGET+"/files/full-arm";
 private static final String[] SETTINGS={"settings","settings-about","settings-dark","settings-search","settings-category-dark"};
 private static final Pattern SHA=Pattern.compile("[0-9a-f]{64}");
 private Bundle args; private Context context; private File results; private UiAutomation ui;
 private String serial,boot,pid,launcher; private boolean admitted=false,offline=false,appop=false; private final boolean[] owned=new boolean[4];
 private int executed=0;private String currentPhase="preflight";
 private static void need(boolean b,String label){if(!b)throw new IllegalStateException(label);}
 @Override public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
 private Bundle status(){Bundle b=new Bundle();b.putString("class",getClass().getName());b.putString("test",METHOD);b.putInt("current",1);b.putInt("numtests",1);return b;}
 @Override public void onStart(){sendStatus(1,status());Throwable failure=null;
  try{perform();}catch(Throwable t){failure=t;}
  if(admitted){
   if(offline)try{setRadio(false,"cleanup-radio");}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
   if(appop)try{setAppOp(false,"cleanup-vpn-appop");}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
   for(int i=3;i>=0;i--)if(owned[i])try{uninstall(i,"cleanup-"+i);}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
   try{for(int i=0;i<4;i++)need(!exists(i,"final-absent-"+i),"owned package remains");sameGuest("final");writeJson("cleanup.json",new JSONObject().put("ordinaryAndPickerAbsent",true).put("radioRestored",!offline).put("vpnAppOpRestored",!appop));}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
  }
  try{if(results!=null)writeJson("terminal.json",new JSONObject().put("status",failure==null?"FULL_ARM_NATIVE_CONTROLLER_ACTUAL_PASS":"HOLD").put("currentPhase",currentPhase).put("nestedExecuted",executed).put("sourceHead",PinnedInputs.SOURCE_HEAD).put("sourceTree",PinnedInputs.SOURCE_TREE).put("ciRun",PinnedInputs.CI_RUN).put("rosterSha",PinnedInputs.ROSTER_SHA).put("productionSignedCoverageClaimed",false).put("publicInternetClaimed",false));}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
  try{if(results!=null)writeEvidenceIndex();}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
  Bundle b=status();if(failure==null){b.putString("stream",".");sendStatus(0,b);}else{b.putString("stack",android.util.Log.getStackTraceString(failure));sendStatus(-2,b);} Bundle end=new Bundle();end.putString("stream",failure==null?"\nOK (1 test)\n":"\nFAILURES!!!\nTests run: 1, Failures: 1\n");finish(failure==null?Activity.RESULT_OK:Activity.RESULT_CANCELED,end);
 }
 private void perform() throws Exception {
  need(args!=null&&"full-arm-native-v1".equals(args.getString("scope")),"explicit full ARM scope required");
  need(PinnedInputs.SOURCE_HEAD.matches("[0-9a-f]{40}")&&PinnedInputs.SOURCE_TREE.matches("[0-9a-f]{40}")&&PinnedInputs.CI_RUN.matches("[1-9][0-9]{8,15}")&&SHA.matcher(PinnedInputs.DEBUG_CERT).matches(),"INERT source identity never admitted");
  need(PinnedInputs.SOURCE_HEAD.equals(args.getString("head"))&&PinnedInputs.SOURCE_TREE.equals(args.getString("tree"))&&PinnedInputs.CI_RUN.equals(args.getString("run"))&&PinnedInputs.ROSTER_SHA.equals(args.getString("rosterSha")),"exact current run source arguments");
  Set<String> distinct=new HashSet<>();for(int i=0;i<4;i++){need(SHA.matcher(PinnedInputs.APKS[i]).matches()&&PinnedInputs.APKS[i].equals(args.getString("apk"+i))&&distinct.add(PinnedInputs.APKS[i])&&(i==1||i==3?PinnedInputs.VERSION_CODES[i]>=0L:PinnedInputs.VERSION_CODES[i]>0L),"literal current exact artifact identity");}
  context=getTargetContext();need(context.getPackageName().equals(TARGET),"wrong harness package");File dir=context.getExternalFilesDir(null);need(dir!=null,"result directory");results=new File(dir,"full-arm");need(results.mkdir(),"fresh full ARM directory");
  ui=getUiAutomation();need(ui!=null,"actual accessibility unavailable");
  need(shell("qemu","getprop ro.kernel.qemu",20).equals("1")&&shell("ftl","settings get system firebase.test.lab",20).equals("true")&&"true".equals(android.provider.Settings.System.getString(context.getContentResolver(), "firebase.test.lab"))&&shell("abi","getprop ro.product.cpu.abi",20).equals("arm64-v8a")&&shell("api","getprop ro.build.version.sdk",20).equals("36")&&shell("hardware","getprop ro.hardware",20).equals("ranchu"),"owned virtual ARM36 only");
  need(shell("radio-original","settings get global airplane_mode_on",20).equals("0"),"unexpected original radio state");
  serial=shell("serial-original","getprop ro.serialno",20);boot=shell("boot-original","cat /proc/sys/kernel/random/boot_id",20);pid=shell("system-original","pidof system_server",20);
  need(serial.matches("[A-Za-z0-9_.:-]{1,128}")&&!serial.equals("unknown")&&boot.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")&&pid.matches("[1-9][0-9]*"),"actual guest identity");
  for(int i=0;i<4;i++){need(!exists(i,"initial-absent-"+i),"product package preexisted; no mutation");need(hash(APK_PATHS[i],"staged-"+i).equals(PinnedInputs.APKS[i]),"staged digest drift");}
  neutral();sameGuest("pre-install");admitted=true;
  // Release accessibility ownership while the real AndroidJUnitRunner takes it in each nested process.
  ui=getUiAutomation(UiAutomation.FLAG_DONT_USE_ACCESSIBILITY);need(ui!=null,"shell-only UiAutomation unavailable");
  currentPhase="install-ordinary";install(0);install(1);registration(0,1);compile(0);compile(1);
  for(int n=0;n<PinnedInputs.ORDER.length;n++){
   currentPhase=PinnedInputs.ORDER[n];sameGuest("before-"+currentPhase);
   if(currentPhase.equals("quality"))shell("remove-old-quality-raw","run-as "+PKGS[0]+" rm -f cache/weave-b197-native-performance.txt",20);
   if(currentPhase.equals("h1")||currentPhase.equals("h4")) {String k=currentPhase.substring(1);shell("remove-old-"+currentPhase,"run-as "+PKGS[0]+" rm -f cache/weave-b197-native-rank-isolated-"+k+".txt",20);}
   if(currentPhase.equals("vpn")){need(shell("vpn-radio","settings get global airplane_mode_on",20).equals("0"),"VPN starts online only");need(defaultAppOp(shell("vpn-appop-original","cmd appops get "+PKGS[0]+" ACTIVATE_VPN",20)),"VPN app-op already changed");setAppOp(true,"vpn-appop-allow");}
   if(currentPhase.equals("picker")){
    setRadio(true,"picker-radio-enable");need(shell("picker-ip4","ip -4 route show default",20).isEmpty()&&shell("picker-ip6","ip -6 route show default",20).isEmpty(),"picker requires no default route");
    need(!exists(2,"picker-app-preinstall")&&!exists(3,"picker-test-preinstall"),"picker preexists");uninstall(1,"remove-ordinary-provider");need(!exists(1,"ordinary-provider-absent"),"ordinary provider remains");install(2);install(3);registration(2,3);compile(2);compile(3);
   }
   StringBuilder command=new StringBuilder("am instrument -w -r");for(String x:PinnedInputs.ARGS[n]){String[] kv=x.split("=",2);need(kv.length==2,"arg shape");command.append(" -e ").append(kv[0]).append(' ').append(kv[1].equals("ACTUAL_GUEST_SERIAL")?serial:kv[1]);}
   // Exactly preserve historical class selectors, not merely explicit method expansion.
   command.append(" -e class ").append(String.join(",",PinnedInputs.SELECTORS[n])).append(' ').append(PinnedInputs.COMPONENTS[n]);
   String raw=shell(PinnedInputs.RAW[n].replace(".txt",""),command.toString(),currentPhase.equals("quality")?900:600);checkTests(raw,PinnedInputs.METHODS[n]);executed+=PinnedInputs.METHODS[n].length;
   if(currentPhase.equals("quality")) collectQuality();
   if(currentPhase.equals("h1")||currentPhase.equals("h4")){String k=currentPhase.substring(1);copyCache("weave-b197-native-rank-isolated-"+k+".txt","isolated-rank-H-"+k+".txt");}
   if(currentPhase.equals("vpn")){setAppOp(false,"vpn-appop-restore");shell("vpn-connectivity-after","dumpsys connectivity",30);shell("vpn-interfaces-after","ip -o link show",20);shell("vpn-service-after","dumpsys activity services "+PKGS[0],30);}
   if(currentPhase.equals("picker"))setRadio(false,"picker-radio-restore");
   sameGuest("after-"+currentPhase);
  }
  need(executed==PinnedInputs.TOTAL,"complete phase method total");currentPhase="complete";
 }
 private static void checkTests(String raw,String[] expected){Set<String> want=new HashSet<>(Arrays.asList(expected));need(want.size()==expected.length,"pinned duplicate");Set<String> starts=new HashSet<>(),passes=new HashSet<>();String c=null,m=null;int summary=0,terminal=0;
  for(String l:raw.split("\\r?\\n")){
   if(l.startsWith("INSTRUMENTATION_STATUS: class=")){need(c==null,"duplicate class");c=l.substring(30);}
   if(l.startsWith("INSTRUMENTATION_STATUS: test=")){need(m==null,"duplicate method");m=l.substring(29);}
   if(l.startsWith("INSTRUMENTATION_STATUS_CODE:")){need(c!=null&&m!=null,"status without identity");String id=c+"#"+m;need(want.contains(id),"unexpected method "+id);String code=l.substring(l.indexOf(':')+1).trim();if(code.equals("1"))need(starts.add(id),"duplicate start");else if(code.equals("0"))need(starts.contains(id)&&passes.add(id),"duplicate/pass without start");else throw new IllegalStateException("unsuccessful status "+code+" "+id);c=null;m=null;}
   if(l.startsWith("INSTRUMENTATION_CODE:")){need(l.equals("INSTRUMENTATION_CODE: -1"),"nonpass instrumentation terminal");terminal++;}
   if(l.equals("OK ("+expected.length+(expected.length==1?" test)":" tests)")))summary++;
  }
  need(c==null&&m==null&&starts.equals(want)&&passes.equals(want)&&summary==1&&terminal==1&&!raw.contains("FAILURES!!!")&&!raw.contains("INSTRUMENTATION_FAILED")&&!raw.contains("INSTRUMENTATION_ABORTED")&&!raw.contains("Process crashed"),"exact phase terminal/identities");
 }
 private void neutral() throws Exception {
  need(shell("neutral-boot-complete","getprop sys.boot_completed",20).equals("1"),"boot incomplete");
  for(int i=0;i<2;i++){String t=shell("neutral-system-ready-"+i,"dumpsys activity -a processes",20);need(t.contains("mProcessesReady=true")&&t.contains("mSystemReady=true")&&t.contains("mBooted=true")&&t.contains("mBooting=false"),"system not truly ready");need(shell("neutral-system-pid-"+i,"pidof system_server",20).equals(pid),"system process drift");need(shell("neutral-platform-package-"+i,"cmd package path android",20).startsWith("package:"),"package unavailable");need(shell("neutral-user-"+i,"am get-current-user",20).matches("[0-9]+"),"user unavailable");SystemClock.sleep(2000);}
  shell("neutral-stayon","svc power stayon true",20);shell("neutral-wake","input keyevent KEYCODE_WAKEUP",20);shell("neutral-dismiss","wm dismiss-keyguard",20);shell("neutral-home","input keyevent KEYCODE_HOME",20);
  String hm=shell("neutral-resolve-home","cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME",20);Matcher mh=Pattern.compile("(?m)^(com\\.android\\.launcher3|com\\.google\\.android\\.apps\\.nexuslauncher)/[A-Za-z0-9_.]+$").matcher(hm);need(mh.find(),"not supported stock launcher");launcher=mh.group(1);waitFocus("neutral-launcher-first",launcher,90);
  String sr=shell("neutral-resolve-settings","cmd package resolve-activity --brief -a android.settings.SETTINGS",20);need(Pattern.compile("(?m)^com\\.android\\.settings/[A-Za-z0-9_.]+$").matcher(sr).find(),"platform Settings not resolved");String launch=shell("neutral-start-settings","am start -W -a android.settings.SETTINGS",25);need(Pattern.compile("(?m)^Status: ok\\s*$").matcher(launch).find(),"platform Settings launch rejected");waitFocus("neutral-settings", "com.android.settings",60);screen("neutral-settings.png");shell("neutral-return-home","input keyevent KEYCODE_HOME",20);waitFocus("neutral-launcher-return",launcher,60);screen("neutral-launcher.png");
 }
 private void waitFocus(String label,String pkg,int secs)throws Exception{long end=SystemClock.elapsedRealtime()+secs*1000L;int stable=0,tick=0;while(SystemClock.elapsedRealtime()<end){String w=shell(label+"-window-"+tick,"dumpsys window",20),a=shell(label+"-activity-"+tick,"dumpsys activity activities",20);need(!w.contains("Application Not Responding: com.android.systemui"),"SystemUI ANR");boolean f=Pattern.compile("(?m)^\\s*mCurrentFocus=.*\\b"+Pattern.quote(pkg)+"/").matcher(w).find();boolean r=Pattern.compile("(?m)^\\s*(?:mResumedActivity|topResumedActivity|ResumedActivity)[:=].*\\b"+Pattern.quote(pkg)+"/").matcher(a).find();AccessibilityNodeInfo node=ui.getRootInActiveWindow();boolean drawn=node!=null&&pkg.contentEquals(node.getPackageName());if(f&&r&&drawn){if(++stable==2)return;}else stable=0;tick++;SystemClock.sleep(1000);}throw new IllegalStateException("neutral actual focus/resume/drawn not stable: "+label);}
 private void screen(String name)throws Exception{Bitmap bmp=ui.takeScreenshot();need(bmp!=null,"neutral actual screen absent");File f=new File(results,name);need(f.createNewFile(),"screen exists");try(FileOutputStream out=new FileOutputStream(f)){need(bmp.compress(Bitmap.CompressFormat.PNG,100,out),"screen encode");}finally{bmp.recycle();}}
 private void sameGuest(String stage)throws Exception{need(serial.equals(shell(stage+"-serial","getprop ro.serialno",20))&&boot.equals(shell(stage+"-boot","cat /proc/sys/kernel/random/boot_id",20))&&pid.equals(shell(stage+"-system","pidof system_server",20)),"same guest drift "+stage);}
 private boolean exists(int i,String label)throws Exception{return Arrays.asList(shell(label,"pm list packages "+PKGS[i],20).split("\\r?\\n")).contains("package:"+PKGS[i]);}
 private void install(int i)throws Exception{need(!exists(i,"install-absent-"+i),"unexpected package already present");need(hash(APK_PATHS[i],"install-stage-"+i).equals(PinnedInputs.APKS[i]),"input changed");owned[i]=true;need(shell("install-"+i,"pm install -t "+APK_PATHS[i],180).equals("Success"),"install failed");String loc=shell("installed-path-"+i,"pm path "+PKGS[i],20);need(loc.matches("package:/data/app/[A-Za-z0-9_/.=~-]+/base\\.apk"),"actual single base APK");need(hash(loc.substring(8),"installed-sha-"+i).equals(PinnedInputs.APKS[i]),"installed bytes mismatch");PackageInfo info=context.getPackageManager().getPackageInfo(PKGS[i],PackageManager.GET_SIGNING_CERTIFICATES);need(info.getLongVersionCode()==PinnedInputs.VERSION_CODES[i]&&info.applicationInfo.uid>0&&info.firstInstallTime>0&&(info.applicationInfo.flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0&&info.signingInfo!=null&&!info.signingInfo.hasMultipleSigners()&&info.signingInfo.getApkContentsSigners().length==1&&hex(MessageDigest.getInstance("SHA-256").digest(info.signingInfo.getApkContentsSigners()[0].toByteArray())).equals(PinnedInputs.DEBUG_CERT),"actual installed debug cert mismatch");writeJson("identity-"+i+".json",new JSONObject().put("package",info.packageName).put("version",info.getLongVersionCode()).put("uid",info.applicationInfo.uid).put("firstInstall",info.firstInstallTime).put("sha256",PinnedInputs.APKS[i]).put("certificate",PinnedInputs.DEBUG_CERT));}
 private void uninstall(int i,String label)throws Exception{if(exists(i,label+"-before"))need(shell(label,"pm uninstall "+PKGS[i],90).equals("Success"),"owned uninstall failed");need(!exists(i,label+"-after"),"owned package not removed");owned[i]=false;}
 private void registration(int app,int test)throws Exception{String r=shell("registration-"+app,"pm list instrumentation "+PKGS[app],20);need(Arrays.asList(r.split("\\r?\\n")).contains("instrumentation:"+PKGS[test]+"/androidx.test.runner.AndroidJUnitRunner (target="+PKGS[app]+")"),"actual instrumentation registry");}
 private void compile(int i)throws Exception{need(shell("art-verify-"+i,"cmd package compile -m verify -f "+PKGS[i],360).equals("Success"),"actual ART verification refused");}
 private static boolean defaultAppOp(String s){return s.equals("No operations.\nDefault mode: ignore");}
 private static boolean restoredAppOp(String s){return defaultAppOp(s)||s.matches("ACTIVATE_VPN: ignore(?:;[^\\r\\n]*)?");}
 private void setAppOp(boolean enabled,String label)throws Exception{if(enabled)appop=true;shell(label,"cmd appops set "+PKGS[0]+" ACTIVATE_VPN "+(enabled?"allow":"ignore"),20);String state=shell(label+"-state","cmd appops get "+PKGS[0]+" ACTIVATE_VPN",20);need(enabled?state.matches("ACTIVATE_VPN: allow(?:;[^\\r\\n]*)?"): restoredAppOp(state),"actual app-op state mismatch");if(!enabled)appop=false;}
 private void setRadio(boolean enabled,String label)throws Exception{if(enabled)offline=true;shell(label,"cmd connectivity airplane-mode "+(enabled?"enable":"disable"),20);need(shell(label+"-state","settings get global airplane_mode_on",20).equals(enabled?"1":"0"),"actual radio state mismatch");if(!enabled)offline=false;}
 private void collectQuality()throws Exception{for(String n:SETTINGS)copyExternal("/sdcard/Android/data/"+PKGS[0]+"/files/qa/settings/managedarmfull/"+n+".png",n+".png");copyExternal("/sdcard/Android/data/"+PKGS[0]+"/files/qa/rc108/after-connection-actions.png","connection-actions.png");copyCache("weave-local-link-history.png","link-history.png");copyCache("ux10-route-search.png","ux10-route-search.png");copyCache("ux10-subscription-search.png","ux10-subscription-search.png");copyCache("weave-b197-native-performance.txt","b197-native-performance.txt");}
 private void copyExternal(String src,String dst)throws Exception{String path=RESULT_BASE+"/"+dst;need(!new File(results,dst).exists(),"fresh output copy");String before=hash(src,"copy-src-"+dst);shell("copy-"+dst,"cp "+src+" "+path,30);need(hash(path,"copy-dst-"+dst).equals(before),"source/copy digest mismatch");}
 private void copyCache(String src,String dst)throws Exception{need(src.matches("[A-Za-z0-9_.-]+")&&dst.matches("[A-Za-z0-9_.-]+"),"fixed cache path");String cmd="run-as "+PKGS[0]+" cat cache/"+src;File f=new File(results,dst);need(f.createNewFile(),"fresh output cache");ParcelFileDescriptor fd=ui.executeShellCommand(cmd);need(fd!=null,"cache shell unavailable");ExecutorService copyReader=Executors.newSingleThreadExecutor();try(final InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd);final OutputStream out=new FileOutputStream(f)){Future<?> task=copyReader.submit(new Callable<Void>(){public Void call()throws Exception{copyBounded(in,out,16*1024*1024);return null;}});try{task.get(30,TimeUnit.SECONDS);}catch(TimeoutException t){task.cancel(true);throw new IllegalStateException("bounded cache copy",t);}}finally{copyReader.shutdownNow();}need(f.length()>0,"cache empty");String value=shell("cache-sha-"+dst,"run-as "+PKGS[0]+" sha256sum cache/"+src,30);String saved=hash(RESULT_BASE+"/"+dst,"cache-copy-sha-"+dst);need(value.split("\\s+")[0].equals(saved),"cache copy digest mismatch");}
 private static void copyBounded(InputStream in,OutputStream out,int limit)throws IOException{byte[] buf=new byte[8192];int n,total=0;while((n=in.read(buf))!=-1){total+=n;need(total<=limit,"raw bound");out.write(buf,0,n);}}
 private static String hex(byte[] bs){StringBuilder b=new StringBuilder();for(byte q:bs)b.append(String.format("%02x",q&255));return b.toString();}
 private String hash(String path,String label)throws Exception{need(path.matches("/[A-Za-z0-9_/.=~-]+")&&!path.contains(".."),"safe exact path");String r=shell(label,"sha256sum "+path,30);Matcher m=Pattern.compile("^([0-9a-f]{64})\\s+"+Pattern.quote(path)+"$").matcher(r);need(m.matches(),"shell SHA unavailable");return m.group(1);}
 private void writeEvidenceIndex()throws Exception{File[] fs=results.listFiles();need(fs!=null&&fs.length>0&&fs.length<1500,"bounded evidence index");Arrays.sort(fs,new Comparator<File>(){public int compare(File a,File b){return a.getName().compareTo(b.getName());}});JSONObject obj=new JSONObject();for(File f:fs){need(f.isFile()&&f.getName().matches("[A-Za-z0-9_.-]+")&&f.length()>0&&f.length()<16*1024*1024,"safe evidence member");MessageDigest h=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)h.update(b,0,n);}obj.put(f.getName(),new JSONObject().put("sha256",hex(h.digest())).put("bytes",f.length()));}writeJson("evidence-index.json",new JSONObject().put("schema","weave-full-arm-evidence-v1").put("files",obj));}
 private void writeJson(String n,JSONObject x)throws Exception{File f=new File(results,n);need(f.createNewFile(),"raw duplicate "+n);try(FileOutputStream o=new FileOutputStream(f)){o.write(x.toString().getBytes(StandardCharsets.UTF_8));}}
 private String shell(String n,String cmd,int timeout)throws Exception{
  need(n.matches("[A-Za-z0-9_.-]+")&&cmd.matches("[A-Za-z0-9_./=~#,: -]+")&&!cmd.contains(".."),"unsafe command construction");
  File f=new File(results,n+".txt");need(f.createNewFile(),"duplicate raw command "+n);
  String raw=shellScript(ui,n,cmd,timeout,16*1024*1024);
  Matcher m=Pattern.compile("(?s)^(.*)\\n"+RC+"([0-9]+)\\s*$").matcher(raw);
  need(m.matches()&&m.group(2).equals("0")&&!m.group(1).contains(RC),"raw shell failed "+n);return m.group(1).trim();
 }

    private static byte[] drainShell(InputStream in,int limit)throws Exception {
        ByteArrayOutputStream captured=new ByteArrayOutputStream();
        byte[] chunk=new byte[8192];int count;
        while((count=in.read(chunk))!=-1){need(captured.size()+count<=limit,"shell output limit");captured.write(chunk,0,count);}
        return captured.toByteArray();
    }
    private String shellScript(UiAutomation bridge,String label,String command,int timeout,int limit)throws Exception {
        // UiAutomationConnection passes the command through Runtime.exec(String): only one
        // literal executable token here. Shell syntax belongs on the actual stdin pipe.
        ParcelFileDescriptor[] pipes=bridge.executeShellCommandRwe("sh");
        need(pipes!=null&&pipes.length==3&&pipes[0]!=null&&pipes[1]!=null&&pipes[2]!=null,"shell bridge unavailable");
        ExecutorService workers=Executors.newFixedThreadPool(3);
        try(InputStream stdout=new ParcelFileDescriptor.AutoCloseInputStream(pipes[0]);
            FileOutputStream stdin=new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]);
            InputStream stderr=new ParcelFileDescriptor.AutoCloseInputStream(pipes[2])) {
            byte[] script=(command+" 2>&1\nx=$?\nprintf '\\n"+RC+"%s\\n' \"$x\"\nexit \"$x\"\n").getBytes(StandardCharsets.UTF_8);
            Future<byte[]> out=workers.submit(new Callable<byte[]>(){public byte[] call()throws Exception{return drainShell(stdout,limit);}});
            Future<byte[]> err=workers.submit(new Callable<byte[]>(){public byte[] call()throws Exception{return drainShell(stderr,65536);}});
            Future<?> writer=workers.submit(new Callable<Void>(){public Void call()throws Exception{stdin.write(script);stdin.flush();stdin.close();return null;}});
            long deadline=SystemClock.elapsedRealtime()+timeout*1000L;
            writer.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            byte[] raw=out.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            byte[] errors=err.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            if(errors.length!=0){
                try(FileOutputStream diag=new FileOutputStream(new File(results,label+".bridge-stderr.txt"),false)){diag.write(errors);}
            }
            String result=new String(raw,StandardCharsets.UTF_8);
            // Save raw even when a missing/failed command marker is discovered by caller.
            try(FileOutputStream save=new FileOutputStream(new File(results,label+".txt"),false)){save.write(raw);}
            need(errors.length==0,"shell bridge stderr "+label);
            return result;
        } catch(TimeoutException t){throw new IllegalStateException("bounded shell timeout "+label,t);}
        finally{workers.shutdownNow();}
    }

}
