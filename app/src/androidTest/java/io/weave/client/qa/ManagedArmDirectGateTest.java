package io.weave.client.qa;

import android.app.Instrumentation;
import android.app.Activity;
import android.app.UiAutomation;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import java.net.Inet4Address;
import java.net.Inet6Address;
import org.json.JSONArray;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import org.json.JSONObject;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Direct AndroidJUnitRunner + service-owned Orchestrator per-phase lifecycle.
 * No nested Android instrumentation, custom Orchestrator shell capability, or re-registration
 * of UiAutomation. Only current app/test pair on a disposable approved managed ARM36 guest.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public final class ManagedArmDirectGateTest {
    private static final String BASE="io.weave.client.next";
    private static final String SCOPE="weave-managed-direct-arm36-v1";
    private static final String RC="__WEAVE_DIRECT_ARM_EXIT__=";
    private static final Pattern SHA=Pattern.compile("[0-9a-f]{64}"),GIT=Pattern.compile("[0-9a-f]{40}");
    private static final String[] SETTINGS={"settings","settings-about","settings-dark","settings-search","settings-category-dark"};
    private Instrumentation instrumentation; private UiAutomation ui; private Context context; private File root,dir;
    private Bundle original;private String serial,boot,system,head,tree,run,appSha,testSha,cert,pkg,deviceModel,deviceForm;
    private boolean vpnOwned=false,radioOwned=false;
    @Test public void phase00Storage()throws Throwable{execute(0);}
    @Test public void phase01Routing()throws Throwable{execute(1);}
    @Test public void phase02Import()throws Throwable{execute(2);}
    @Test public void phase03Quality()throws Throwable{execute(3);}
    @Test public void phase04Vpn()throws Throwable{execute(4);}
    @Test public void phase05H1()throws Throwable{execute(5);}
    @Test public void phase06H4()throws Throwable{execute(6);}
    @Test public void phase07Picker()throws Throwable{execute(7);}
    private static void need(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
    private static String required(Bundle a,String k,Pattern p){String v=a.getString(k);need(v!=null&&p.matcher(v).matches(),"exact source identity "+k);return v;}
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.ROOT,"%02x",x&255));return s.toString();}
    private static String sha(File p)throws Exception{need(p.isFile()&&p.length()>0,"actual file required");MessageDigest h=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(p)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)h.update(b,0,n);}return hex(h.digest());}
    private static byte[] read(InputStream in,int limit)throws Exception{ByteArrayOutputStream o=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){need(o.size()+n<=limit,"bounded actual read");o.write(b,0,n);}return o.toByteArray();}
    private File fresh(String n)throws Exception{need(n.matches("[A-Za-z0-9_.-]+")&&!n.equals(".")&&!n.equals(".."),"fixed owned output path");File f=new File(dir,n);need(f.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile())&&f.createNewFile(),"fresh owned raw file "+n);return f;}
    private void write(String n,JSONObject j)throws Exception{try(OutputStream o=new FileOutputStream(fresh(n))){o.write(j.toString().getBytes(StandardCharsets.UTF_8));}}
    private JSONObject load(File f)throws Exception{need(f.isFile()&&f.length()>0&&f.length()<500000,"bounded predecessor receipt");try(InputStream in=new FileInputStream(f)){return new JSONObject(new String(read(in,500000),StandardCharsets.UTF_8));}}
    private String shell(String n,String cmd,int seconds)throws Exception{
        need(cmd.matches("[A-Za-z0-9_./=~#,: -]+")&&!cmd.contains("..")&&seconds>0&&seconds<=360,"bounded literal shell");
        File dest=fresh(n+".txt");
        ParcelFileDescriptor[] pipes=ui.executeShellCommandRwe("sh");
        need(pipes!=null&&pipes.length==3&&pipes[0]!=null&&pipes[1]!=null&&pipes[2]!=null,"actual UiAutomation shell bridge");
        ExecutorService workers=Executors.newFixedThreadPool(3);
        try(InputStream stdout=new ParcelFileDescriptor.AutoCloseInputStream(pipes[0]);
            OutputStream stdin=new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]);
            InputStream stderr=new ParcelFileDescriptor.AutoCloseInputStream(pipes[2])){
            byte[] script=(cmd+" 2>&1\nx=$?\nprintf '\\n"+RC+"%s\\n' \"$x\"\nexit \"$x\"\n").getBytes(StandardCharsets.UTF_8);
            Future<byte[]> out=workers.submit(new Callable<byte[]>(){public byte[] call()throws Exception{return read(stdout,16*1024*1024);}});
            Future<byte[]> err=workers.submit(new Callable<byte[]>(){public byte[] call()throws Exception{return read(stderr,65536);}});
            Future<?> writer=workers.submit(new Callable<Void>(){public Void call()throws Exception{stdin.write(script);stdin.flush();stdin.close();return null;}});
            long deadline=SystemClock.elapsedRealtime()+seconds*1000L;
            writer.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            byte[] bytes=out.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            byte[] errors=err.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            try(OutputStream o=new FileOutputStream(dest)){o.write(bytes);}
            if(errors.length!=0)try(OutputStream o=new FileOutputStream(fresh(n+".bridge-stderr.txt"))){o.write(errors);}
            String raw=new String(bytes,StandardCharsets.UTF_8);
            Matcher m=Pattern.compile("(?s)^(.*)\\n"+RC+"([0-9]+)\\s*$").matcher(raw);
            need(errors.length==0&&m.matches()&&m.group(2).equals("0")&&!m.group(1).contains(RC),"actual shell command failed "+n);
            return m.group(1).trim();
        }finally{workers.shutdownNow();}
    }
    private String hash(String n,String path)throws Exception{
        need(path.matches("/[A-Za-z0-9_/.=~-]+")&&!path.contains(".."),"exact installed APK path");
        Matcher m=Pattern.compile("^([0-9a-f]{64})\\s+"+Pattern.quote(path)+"$").matcher(shell(n,"sha256sum "+path,40));
        need(m.matches(),"actual device SHA");return m.group(1);
    }
    private void packageIdentity(String packageName,String digest,String n)throws Exception{
        String path=shell("package-"+n,"pm path "+packageName,20);
        need(path.matches("package:/data/app/[A-Za-z0-9_/.=~-]+/base\\.apk")&&hash("apk-sha-"+n,path.substring(8)).equals(digest),"actual exact installed APK bytes");
        Context owner=n.equals("test")?instrumentation.getContext():context;
        PackageInfo i=owner.getPackageManager().getPackageInfo(packageName,PackageManager.GET_SIGNING_CERTIFICATES);
        need(i.packageName.equals(packageName)&&i.applicationInfo.uid>0&&i.firstInstallTime>0&&i.signingInfo!=null&&!i.signingInfo.hasMultipleSigners()&&i.signingInfo.getApkContentsSigners().length==1&&cert.equals(hex(MessageDigest.getInstance("SHA-256").digest(i.signingInfo.getApkContentsSigners()[0].toByteArray())))&&(i.applicationInfo.flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0,"actual debug identity");
        write("identity-"+n+".json",new JSONObject().put("package",packageName).put("version",i.getLongVersionCode()).put("uid",i.applicationInfo.uid).put("firstInstall",i.firstInstallTime).put("sha256",digest).put("certificate",cert));
    }
    private void checkGuest(String label)throws Exception{
        need(shell(label+"-serial","getprop ro.serialno",20).equals(serial)&&shell(label+"-boot","cat /proc/sys/kernel/random/boot_id",20).equals(boot)&&shell(label+"-system","pidof system_server",20).equals(system),"actual same guest drift");
    }
    private String rootOwner(){AccessibilityNodeInfo n=ui.getRootInActiveWindow();return n==null||n.getPackageName()==null?"":n.getPackageName().toString();}
    private boolean focus(String label,String p)throws Exception{
        String w=shell(label+"-window","dumpsys window",20),a=shell(label+"-activity","dumpsys activity activities",20);
        need(!w.contains("Application Not Responding: com.android.systemui"),"actual SystemUI ANR");
        boolean f=Pattern.compile("(?m)^\\s*mCurrentFocus=.*\\b"+Pattern.quote(p)+"/").matcher(w).find(),r=Pattern.compile("(?m)^\\s*(?:mResumedActivity|topResumedActivity|ResumedActivity)[:=].*\\b"+Pattern.quote(p)+"/").matcher(a).find(),d=false;String actualRoot=rootOwner();d=p.equals(actualRoot);
        write(label+"-drawn.json",new JSONObject().put("package",p).put("focus",f).put("resumed",r).put("actualAccessibilityRootPackage",actualRoot).put("actualAccessibilityRootOwner",d));
        return f&&r&&d;
    }
    private void waitFocus(String label,String p,int sec)throws Exception{
        long end=SystemClock.elapsedRealtime()+sec*1000L;int stable=0,tick=0;
        while(SystemClock.elapsedRealtime()<end){if(focus(label+"-"+tick++,p)){if(++stable==2)return;}else stable=0;SystemClock.sleep(1000);}
        throw new IllegalStateException("neutral platform owner not stable "+label);
    }
    private void screenshot(String name,String owner)throws Exception{
        Bitmap b=ui.takeScreenshot();need(b!=null&&b.getWidth()>10&&b.getHeight()>10,"actual neutral screenshot");
        try(OutputStream o=new FileOutputStream(fresh(name+".png"))){need(b.compress(Bitmap.CompressFormat.PNG,100,o),"neutral screenshot encode");}finally{b.recycle();}
        need(focus(name+"-post",owner),"neutral screenshot post owner");
    }
    private void neutral()throws Exception{
        need(shell("neutral-boot-complete","getprop sys.boot_completed",20).equals("1"),"boot incomplete");
        for(int i=0;i<2;i++){String a=shell("neutral-system-ready-"+i,"dumpsys activity -a processes",20);need(a.contains("mProcessesReady=true")&&a.contains("mSystemReady=true")&&a.contains("mBooted=true")&&a.contains("mBooting=false"),"actual system not ready");need(shell("neutral-system-pid-"+i,"pidof system_server",20).equals(system)&&shell("neutral-platform-package-"+i,"cmd package path android",20).startsWith("package:")&&shell("neutral-user-"+i,"am get-current-user",20).matches("[0-9]+"),"actual framework services");SystemClock.sleep(2000);}
        shell("neutral-stayon","svc power stayon true",20);shell("neutral-wake","input keyevent KEYCODE_WAKEUP",20);shell("neutral-dismiss","wm dismiss-keyguard",20);shell("neutral-home","input keyevent KEYCODE_HOME",20);
        Matcher m=Pattern.compile("(?m)^(com\\.android\\.launcher3|com\\.google\\.android\\.apps\\.nexuslauncher)/[A-Za-z0-9_.]+$").matcher(shell("neutral-resolve-home","cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME",20));need(m.find(),"actual stock launcher identity");String launcher=m.group(1);waitFocus("neutral-launcher-first",launcher,90);
        need(Pattern.compile("(?m)^com\\.android\\.settings/[A-Za-z0-9_.]+$").matcher(shell("neutral-resolve-settings","cmd package resolve-activity --brief -a android.settings.SETTINGS",20)).find(),"neutral Settings resolve");
        need(Pattern.compile("(?m)^Status: ok\\s*$").matcher(shell("neutral-start-settings","am start -W -a android.settings.SETTINGS",25)).find(),"neutral Settings start");waitFocus("neutral-settings","com.android.settings",60);screenshot("neutral-settings","com.android.settings");shell("neutral-return-home","input keyevent KEYCODE_HOME",20);waitFocus("neutral-launcher-return",launcher,60);screenshot("neutral-launcher",launcher);
    }
    private static boolean physicalQemu(String value){return "".equals(value)||"0".equals(value);}
    private static boolean physicalHardware(String value){return value!=null&&value.matches("[A-Za-z0-9_.-]{1,64}")&&!value.toLowerCase(Locale.ROOT).contains("ranchu")&&!value.toLowerCase(Locale.ROOT).contains("goldfish")&&!value.equalsIgnoreCase("unknown");}
    private boolean physical(){return "shiba".equals(deviceModel)&&"PHYSICAL".equals(deviceForm);}
    private void admit(int n)throws Exception{
        instrumentation=InstrumentationRegistry.getInstrumentation();original=InstrumentationRegistry.getArguments();
        need(instrumentation.getClass().getName().equals("androidx.test.runner.AndroidJUnitRunner")&&SCOPE.equals(original.getString("weaveDirectScope")),"exact approved direct runner scope");
        context=instrumentation.getTargetContext();pkg=BASE+(n==7?".acceptance":"");
        need(pkg.equals(context.getPackageName())&&instrumentation.getContext().getPackageName().equals(pkg+".test")&&(context.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0,"exact debug QA package");
        head=required(original,"weaveDirectHead",GIT);tree=required(original,"weaveDirectTree",GIT);run=required(original,"weaveDirectRun",Pattern.compile("[1-9][0-9]{8,15}"));appSha=required(original,"weaveDirectAppSha",SHA);testSha=required(original,"weaveDirectTestSha",SHA);cert=required(original,"weaveDirectCert",SHA);
        need(!appSha.equals(testSha)&&!cert.equals("db8942893e99bc290f7853685542876b62b0d8aca967db6aa1c40071d283320e")&&ManagedArmDirectRoster.SHA.equals(original.getString("weaveDirectRosterSha"))&&!"true".equals(original.getString("clearPackageData")),"exact source/fixture identity; persistent phase data required");
        deviceModel=original.getString("weaveDirectDeviceModel");deviceForm=original.getString("weaveDirectDeviceForm");
        need(physical()||"MediumPhone.arm".equals(deviceModel)&&"VIRTUAL".equals(deviceForm),"exact approved device model/form");
        need(Build.VERSION.SDK_INT==36&&Build.SUPPORTED_ABIS.length>0&&Build.SUPPORTED_ABIS[0].equals("arm64-v8a")&&(physical()?physicalHardware(Build.HARDWARE)&&Build.DEVICE.equals("shiba")&&Build.MODEL.equals("Pixel 8"):Build.HARDWARE.equals("ranchu"))&&"true".equals(android.provider.Settings.System.getString(context.getContentResolver(),"firebase.test.lab")),"managed guest before any evidence directory or shell mutation");
        // Never use shellExecKey, never print instrumentation arguments.
        ui=instrumentation.getUiAutomation();need(ui!=null,"actual current instrumentation UiAutomation");
        File outer=context.getExternalFilesDir(null);need(outer!=null,"owned external result root");File qa=new File(outer,"qa");need(qa.isDirectory()||qa.mkdir(),"owned QA directory");root=new File(qa,"managed-direct-arm");
        if(n==0||n==7)need(root.mkdir(),"fresh managed result root");else need(root.isDirectory(),"actual prior phase receipts required");
        dir=new File(root,ManagedArmDirectRoster.ORDER[n]);need(dir.mkdir(),"fresh phase directory");
        String qemu=shell("qemu","getprop ro.kernel.qemu",20);
        need((physical()?physicalQemu(qemu):qemu.equals("1"))&&shell("ftl","settings get system firebase.test.lab",20).equals("true")&&"true".equals(android.provider.Settings.System.getString(context.getContentResolver(),"firebase.test.lab"))&&shell("abi","getprop ro.product.cpu.abi",20).equals("arm64-v8a")&&shell("api","getprop ro.build.version.sdk",20).equals("36")&&shell("hardware","getprop ro.hardware",20).equals(Build.HARDWARE),"actual approved managed ARM36 exact device");
        if(physical()){
            need(shell("device","getprop ro.product.device",20).equals("shiba")&&shell("model","getprop ro.product.model",20).equals("Pixel 8"),"actual physical Pixel8 identity");
            write("physical-build.json",new JSONObject().put("device",Build.DEVICE).put("model",Build.MODEL).put("hardware",Build.HARDWARE).put("api",Build.VERSION.SDK_INT).put("abi",Build.SUPPORTED_ABIS[0]));
        }
        need(shell("radio-original","settings get global airplane_mode_on",20).equals("0"),"unexpected original radio");
        serial=shell("serial-original","getprop ro.serialno",20);boot=shell("boot-original","cat /proc/sys/kernel/random/boot_id",20);system=shell("system-original","pidof system_server",20);
        need(serial.matches("[A-Za-z0-9_.:-]{1,128}")&&!serial.equals("unknown")&&boot.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")&&system.matches("[1-9][0-9]*"),"actual guest identity");
        Set<Long> priorPids=new HashSet<>();long now=SystemClock.elapsedRealtime();
        for(int i=0;n!=7&&i<n;i++){
            JSONObject p=load(new File(new File(root,ManagedArmDirectRoster.ORDER[i]),"phase-receipt.json"));
            need(p.getString("status").equals("PASS")&&p.getInt("phase")==i&&p.getString("scope").equals(SCOPE)&&p.getString("deviceModel").equals(deviceModel)&&p.getString("deviceForm").equals(deviceForm)&&p.getString("serial").equals(serial)&&p.getString("boot").equals(boot)&&p.getString("system").equals(system)&&p.getString("head").equals(head)&&p.getString("tree").equals(tree)&&p.getString("run").equals(run)&&p.getString("appSha").equals(appSha)&&p.getString("testSha").equals(testSha)&&p.getString("rosterSha").equals(ManagedArmDirectRoster.SHA)&&p.getInt("count")==ManagedArmDirectRoster.METHODS[i].length&&p.getLong("endElapsedMs")<=now&&priorPids.add(p.getLong("pid")),"actual strict predecessor/guest/process order");
        }
        need(!priorPids.contains((long)android.os.Process.myPid()),"fresh phase instrumentation process required");
        packageIdentity(pkg,appSha,"app");packageIdentity(pkg+".test",testSha,"test");
        String other=n==7?BASE:BASE+".acceptance";
        need(!Arrays.asList(shell("other-app-absent","pm list packages "+other,20).split("\\r?\\n")).contains("package:"+other)&&!Arrays.asList(shell("other-test-absent","pm list packages "+other+".test",20).split("\\r?\\n")).contains("package:"+other+".test"),"competing test provider/app absent");
        if(n==0||n==7){neutral();need(shell("art-verify-app","cmd package compile -m verify -f "+pkg,360).equals("Success")&&shell("art-verify-test","cmd package compile -m verify -f "+pkg+".test",360).equals("Success"),"actual installed ART verification");}
        checkGuest("before-test");
    }
    private static boolean defaultAppOp(String s){return s.equals("No operations.\nDefault mode: ignore");}
    private static boolean restoredAppOp(String s){return defaultAppOp(s)||s.matches("ACTIVATE_VPN: ignore(?:;[^\\r\\n]*)?");}
    private void allowVpn()throws Exception{need(defaultAppOp(shell("vpn-appop-original","cmd appops get "+pkg+" ACTIVATE_VPN",20)),"VPN app-op originally default");vpnOwned=true;shell("vpn-appop-allow","cmd appops set "+pkg+" ACTIVATE_VPN allow",20);need(shell("vpn-appop-state","cmd appops get "+pkg+" ACTIVATE_VPN",20).matches("ACTIVATE_VPN: allow(?:;[^\\r\\n]*)?"),"actual VPN app-op allow");}
    private void restoreVpn()throws Exception{shell("vpn-appop-restore","cmd appops set "+pkg+" ACTIVATE_VPN ignore",20);need(restoredAppOp(shell("vpn-appop-restored","cmd appops get "+pkg+" ACTIVATE_VPN",20)),"actual VPN app-op restored");vpnOwned=false;shell("vpn-connectivity-after","dumpsys connectivity",30);shell("vpn-interfaces-after","ip -o link show",20);shell("vpn-service-after","dumpsys activity services "+pkg,30);}
    private static String networkId(Network network){return network==null?"":network.toString();}
    private boolean pickerNetwork(String label,boolean online)throws Exception{
        ConnectivityManager cm=context.getSystemService(ConnectivityManager.class);need(cm!=null,"actual app network service");
        Network before=cm.getActiveNetwork();
        String ipv4=shell(label+"-ip4-all","ip -4 route show table all",20),ipv6=shell(label+"-ip6-all","ip -6 route show table all",20);
        String conn=shell(label+"-connectivity","dumpsys connectivity",30);
        String rules4=shell(label+"-rules4","ip -4 rule show",20),rules6=shell(label+"-rules6","ip -6 rule show",20);
        need(Pattern.compile("(?m)^\\s*[0-9]+:").matcher(rules4).find()&&Pattern.compile("(?m)^\\s*[0-9]+:").matcher(rules6).find(),"actual both policy rule tables");
        String radio=shell(label+"-radio","settings get global airplane_mode_on",20);
        // Independently retain actual framework route/capability observations made
        // with the target app UID. Never issue a socket, DNS or Internet probe.
        List<ManagedPickerNetworkGate.Row> rows=new ArrayList<>();JSONArray evidence=new JSONArray();boolean complete=true;
        Network[] all=cm.getAllNetworks();Arrays.sort(all,new Comparator<Network>(){public int compare(Network a,Network b){return networkId(a).compareTo(networkId(b));}});
        for(Network n:all){
            NetworkCapabilities caps=cm.getNetworkCapabilities(n);LinkProperties links=cm.getLinkProperties(n);
            if(caps==null||links==null){complete=false;continue;}
            boolean v4=false,v6=false;
            for(RouteInfo route:links.getRoutes())if(route.isDefaultRoute()&&route.getType()==RouteInfo.RTN_UNICAST){
                v4|=route.getDestination().getAddress() instanceof Inet4Address;
                v6|=route.getDestination().getAddress() instanceof Inet6Address;
            }
            String id=networkId(n),iface=links.getInterfaceName()==null?"":links.getInterfaceName();
            boolean internet=caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),notVpn=caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),vpn=caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            ManagedPickerNetworkGate.Row row=new ManagedPickerNetworkGate.Row(id,iface,internet,notVpn,vpn,v4,v6);rows.add(row);
            evidence.put(new JSONObject().put("id",id).put("iface",iface).put("internet",internet).put("notVpn",notVpn).put("vpn",vpn).put("ipv4",v4).put("ipv6",v6));
        }
        Network after=cm.getActiveNetwork();
        write(label+"-framework.json",new JSONObject().put("scope","picker-policy-routing-v1").put("complete",complete).put("activeBefore",networkId(before)).put("activeAfter",networkId(after)).put("networks",evidence));
        return radio.equals(online?"0":"1")&&ManagedPickerNetworkGate.qualifies(online,complete,networkId(before),networkId(after),rows,new ManagedPickerNetworkGate.RouteTables(ipv4,ipv6,rules4,rules6),ManagedPickerNetworkGate.defaultNetwork(conn));
    }
    private void waitPickerNetwork(String label,boolean online,int seconds)throws Exception{
        long end=SystemClock.elapsedRealtime()+seconds*1000L;int stable=0,tick=0;
        while(SystemClock.elapsedRealtime()<end&&tick<16){
            boolean sample=pickerNetwork(label+"-"+tick++,online);
            if(SystemClock.elapsedRealtime()>=end)break;
            if(sample){if(++stable==2)return;}else stable=0;
            SystemClock.sleep(1000);
        }
        throw new IllegalStateException("actual target app/Android policy route not stable "+label);
    }
    private String pickerCaseLabel(String method,String edge){
        String[] exact=ManagedArmDirectRoster.METHODS[7];
        need(exact.length==2&&(edge.equals("before")||edge.equals("after")),"actual exact picker roster boundary");
        for(int i=0;i<exact.length;i++)if(exact[i].equals(method))return "picker-case-"+i+"-"+edge;
        throw new IllegalStateException("foreign picker method");
    }
    private void disconnect()throws Exception{
        waitPickerNetwork("picker-original",true,45);
        radioOwned=true;shell("picker-airplane-enable","cmd connectivity airplane-mode enable",20);
        need(shell("picker-radio-state","settings get global airplane_mode_on",20).equals("1"),"actual picker airplane");
        waitPickerNetwork("picker-offline",false,45);
    }
    private void reconnect()throws Exception{
        shell("picker-airplane-restore","cmd connectivity airplane-mode disable",20);
        need(shell("picker-radio-restored","settings get global airplane_mode_on",20).equals("0"),"actual picker radio restored");
        waitPickerNetwork("picker-restored",true,60);radioOwned=false;
    }
    private void copy(File source,String name)throws Exception{
        need(source.isFile()&&source.length()>0&&source.length()<16*1024*1024,"actual original product raw missing "+name);String before=sha(source);long bytes=source.length();File dst=fresh(name);
        try(InputStream in=new FileInputStream(source);OutputStream o=new FileOutputStream(dst)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)o.write(b,0,n);}
        need(dst.length()==bytes&&before.equals(sha(dst))&&before.equals(sha(source)),"actual source/copy digest mismatch");
        write("copy-"+name+".json",new JSONObject().put("source",source.getAbsolutePath()).put("bytes",bytes).put("sha256",before));
    }
    private void collectQuality()throws Exception{
        File qa=new File(context.getExternalFilesDir(null),"qa");
        for(String n:SETTINGS)copy(new File(qa,"settings/managedarmfull/"+n+".png"),n+".png");
        copy(new File(qa,"rc108/after-connection-actions.png"),"connection-actions.png");
        for(String n:new String[]{"ux10-route-search.png","ux10-subscription-search.png","weave-b197-native-performance.txt"})copy(new File(context.getCacheDir(),n),n);
        copy(new File(context.getCacheDir(),"weave-local-link-history.png"),"link-history.png");
    }
    // The stock runner normally finishes activities between individual JUnit tests.
    // In-process phase execution must retain this behavior using only public AndroidX
    // lifecycle monitoring. The app has no remote-process activities; the test APK
    // has one dedicated traffic fixture Activity, checked separately after its actual test.
    private int activityBoundary(boolean finish)throws Exception {
        Handler main=new Handler(Looper.getMainLooper());CountDownLatch done=new CountDownLatch(1);
        final int[] active={0};final Throwable[] error={null};
        Runnable task=new Runnable(){public void run(){try{
            Set<Activity> all=new HashSet<>(),running=new HashSet<>();
            for(Stage st:EnumSet.range(Stage.CREATED,Stage.STOPPED))all.addAll(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(st));
            for(Stage st:Arrays.asList(Stage.STARTED,Stage.RESUMED,Stage.PAUSED))running.addAll(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(st));
            active[0]=running.size();
            if(finish)for(Activity a:all){need(a.getPackageName().equals(pkg)||a.getPackageName().equals(pkg+".test"),"non-owned activity in instrumentation monitor");if(!a.isFinishing())a.finish();}
        }catch(Throwable t){error[0]=t;}finally{done.countDown();}}};
        need(main.post(task),"actual main lifecycle request");if(!done.await(2,TimeUnit.SECONDS)){main.removeCallbacks(task);throw new IllegalStateException("actual activity finisher timed out");}need(error[0]==null,"actual activity-finisher failure");return active[0];
    }
    private void settleActivities(String id,String when,PrintWriter lifecycle)throws Exception {
        int before=activityBoundary(true),active;long end=SystemClock.elapsedRealtime()+2000;
        do{active=activityBoundary(false);if(active==0)break;SystemClock.sleep(50);}while(SystemClock.elapsedRealtime()<end);
        lifecycle.println(id+"|"+when+"|"+before+"|"+active);lifecycle.flush();need(active==0&&!lifecycle.checkError(),"actual activity boundary did not settle");
        if(when.equals("after")&&id.equals("io.weave.client.core.engine.AppControlVpnTest#limitsFollowTheScreenAndTheCounterWithoutAReconnectAndCaptureHoldsOneApp")){
            String w=shell("traffic-fixture-after-window","dumpsys window",20),a=shell("traffic-fixture-after-activity","dumpsys activity activities",20);
            need(!Pattern.compile("(?m)^\\s*mCurrentFocus=.*ScreenFixtureActivity").matcher(w).find()&&!Pattern.compile("(?m)^\\s*(?:mResumedActivity|topResumedActivity|ResumedActivity)[:=].*ScreenFixtureActivity").matcher(a).find(),"actual remote test fixture still focused/resumed");
        }
    }
    private void index(boolean success)throws Exception {
        File[] inputs=dir.listFiles();need(inputs!=null&&inputs.length>0&&inputs.length<1000,"bounded phase raw index");
        Arrays.sort(inputs,new Comparator<File>(){public int compare(File a,File b){return a.getName().compareTo(b.getName());}});
        JSONObject files=new JSONObject();
        for(File f:inputs){
            need(f.isFile()&&f.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile())&&f.getName().matches("[A-Za-z0-9_.-]+")&&f.length()<16*1024*1024&&(!success||f.length()>0),"actual phase evidence member");
            MessageDigest h=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] bytes=new byte[8192];int n;while((n=in.read(bytes))!=-1)h.update(bytes,0,n);}
            files.put(f.getName(),new JSONObject().put("bytes",f.length()).put("sha256",hex(h.digest())));
        }
        write("phase-index.json",new JSONObject().put("schema","weave-managed-direct-phase-index-v1").put("success",success).put("files",files));
    }
    private void execute(int n)throws Throwable{
        Throwable failure=null;long start=SystemClock.elapsedRealtime();int count=0;
        try{
            admit(n);
            if(n==4)allowVpn();
            if(n==7)disconnect();
            if(n==3)need(!new File(context.getCacheDir(),"weave-b197-native-performance.txt").exists(),"fresh ordinary benchmark raw");
            if(n==5||n==6)need(!new File(context.getCacheDir(),"weave-b197-native-rank-isolated-"+(n==5?1:4)+".txt").exists(),"fresh isolated H raw");
            // Use only original source phase args, not a union. AndroidX's public registry
            // holds a copy; the same actual Instrumentation/UI monitor is retained.
            Bundle actual=new Bundle();for(String row:ManagedArmDirectRoster.ARGS[n]){String[] kv=row.split("=",2);actual.putString(kv[0],"ACTUAL_GUEST_SERIAL".equals(kv[1])?serial:kv[1]);}
            JSONObject argsReceipt=new JSONObject();for(String k:actual.keySet())argsReceipt.put(k,actual.getString(k));write("phase-arguments.json",argsReceipt);
            InstrumentationRegistry.registerInstance(instrumentation,actual);
            try(OutputStream raw=new FileOutputStream(fresh(ManagedArmDirectRoster.RAW[n]));PrintWriter life=new PrintWriter(new OutputStreamWriter(new FileOutputStream(fresh("phase-lifecycle.txt")),StandardCharsets.UTF_8),true)){count=ExactPhaseJUnit.run(ManagedArmDirectRoster.METHODS[n],raw,new ExactPhaseJUnit.Hooks(){public void before(String id)throws Exception{settleActivities(id,"before",life);if(n==7)need(pickerNetwork(pickerCaseLabel(id,"before"),false),"actual offline original picker case before");}public void after(String id)throws Exception{settleActivities(id,"after",life);if(n==7)need(pickerNetwork(pickerCaseLabel(id,"after"),false),"actual offline original picker case after");}}).getRunCount();}
            finally{InstrumentationRegistry.registerInstance(instrumentation,original);}
            need(count==ManagedArmDirectRoster.METHODS[n].length,"actual exact phase count");
            if(n==3)collectQuality();
            if(n==5||n==6){String k=n==5?"1":"4";copy(new File(context.getCacheDir(),"weave-b197-native-rank-isolated-"+k+".txt"),"isolated-rank-H-"+k+".txt");}
        }catch(Throwable t){failure=t;}
        if(vpnOwned)try{restoreVpn();}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
        if(radioOwned)try{reconnect();}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
        if(dir!=null&&serial!=null)try{checkGuest("after-test");need(!vpnOwned&&!radioOwned,"owned cleanup incomplete");}catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
        if(dir!=null)try{
            JSONObject phaseProof=new JSONObject().put("scope",SCOPE).put("status",failure==null?"PASS":"HOLD").put("phase",n).put("deviceModel",deviceModel).put("deviceForm",deviceForm).put("count",count).put("serial",serial).put("boot",boot).put("system",system).put("pid",android.os.Process.myPid()).put("startElapsedMs",start).put("endElapsedMs",SystemClock.elapsedRealtime()).put("head",head).put("tree",tree).put("run",run).put("rosterSha",ManagedArmDirectRoster.SHA).put("appSha",appSha).put("testSha",testSha).put("vpnRestored",!vpnOwned).put("radioRestored",!radioOwned).put("platformPreinstalled",true).put("productionSignedCoverageClaimed",false);
            write("phase-receipt.json",phaseProof);index(failure==null);
        }catch(Throwable t){if(failure==null)failure=t;else failure.addSuppressed(t);}
        // No nested instrumentation or direct UiAutomation disconnect. The existing
        // AndroidJUnitRunner owns framework test completion and device teardown.
        if(failure!=null)throw failure;
    }
}
