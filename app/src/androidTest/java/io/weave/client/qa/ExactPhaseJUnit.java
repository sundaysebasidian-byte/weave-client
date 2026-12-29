package io.weave.client.qa;

import java.io.*;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.runner.*;
import org.junit.runner.manipulation.Filter;
import org.junit.runner.notification.*;

/** Actual JUnit4 execution inside the current Android instrumentation, never a second instrumentation. */
final class ExactPhaseJUnit {
    private static final Pattern ID=Pattern.compile("[A-Za-z0-9_.$]+#[A-Za-z0-9_$]+");
    private static void need(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
    static String id(Description d){return d.getClassName()+"#"+d.getMethodName();}
    static void leaves(Description d,List<String> out) {
        if(d.isTest()){out.add(id(d));return;}
        for(Description c:d.getChildren())leaves(c,out);
    }
    interface Hooks {void before(String id)throws Exception;void after(String id)throws Exception;}
    static Result run(String[] exact,OutputStream raw)throws Exception {return run(exact,raw,new Hooks(){public void before(String id){}public void after(String id){}});}
    static Result run(String[] exact,OutputStream raw,Hooks hooks)throws Exception {
        Set<String> want=new LinkedHashSet<>(Arrays.asList(exact));
        need(want.size()==exact.length&&!want.isEmpty(),"exact source phase roster");
        Set<Class<?>> classes=new LinkedHashSet<>();
        for(String name:want){need(ID.matcher(name).matches(),"invalid source method");classes.add(Class.forName(name.substring(0,name.indexOf('#'))));}
        Filter filter=new Filter(){
            public boolean shouldRun(Description d){if(d.isTest())return want.contains(id(d));for(Description child:d.getChildren())if(shouldRun(child))return true;return false;}
            public String describe(){return "exact source-selected phase methods";}
        };
        Runner runner=Request.classes(classes.toArray(new Class<?>[0])).filterWith(filter).getRunner();
        List<String> discovered=new ArrayList<>();leaves(runner.getDescription(),discovered);
        need(discovered.size()==want.size()&&new LinkedHashSet<>(discovered).equals(want),"actual test runner discovery differs from exact source");
        final Set<String> starts=new LinkedHashSet<>(),passes=new LinkedHashSet<>(),bad=new LinkedHashSet<>();
        final List<String> errors=new ArrayList<>();
        PrintWriter out=new PrintWriter(new OutputStreamWriter(raw,java.nio.charset.StandardCharsets.UTF_8),true);
        class Events extends RunListener {
            private void event(Description d,int code){
                String n=id(d);
                if(!want.contains(n)){errors.add("foreign JUnit identity");return;}
                out.println("INSTRUMENTATION_STATUS: class="+d.getClassName());
                out.println("INSTRUMENTATION_STATUS: test="+d.getMethodName());
                out.println("INSTRUMENTATION_STATUS_CODE: "+code);
            }
            @Override public synchronized void testStarted(Description d){String n=id(d);if(!want.contains(n)||!starts.add(n))errors.add("unexpected or duplicate JUnit start");else {event(d,1);try{hooks.before(n);}catch(Exception e){bad.add(n);errors.add("actual before-test lifecycle failed "+e.getClass().getName());}}}
            @Override public synchronized void testFailure(Failure f){String n=id(f.getDescription());bad.add(n);errors.add("actual JUnit failure: "+f.getException().getClass().getName());event(f.getDescription(),-2);}
            @Override public synchronized void testAssumptionFailure(Failure f){bad.add(id(f.getDescription()));errors.add("actual assumption skipped");event(f.getDescription(),-4);}
            @Override public synchronized void testIgnored(Description d){bad.add(id(d));errors.add("actual JUnit ignored");event(d,-3);}
            @Override public synchronized void testFinished(Description d){String n=id(d);if(starts.contains(n))try{hooks.after(n);}catch(Exception e){bad.add(n);errors.add("actual after-test lifecycle failed "+e.getClass().getName());}if(bad.contains(n))return;if(!starts.contains(n)||!passes.add(n))errors.add("unexpected or duplicate JUnit finish");else event(d,0);}
        }
        JUnitCore core=new JUnitCore();core.addListener(new Events());
        Result r=core.run(runner);
        boolean pass=r.wasSuccessful()&&r.getRunCount()==want.size()&&r.getIgnoreCount()==0&&r.getAssumptionFailureCount()==0&&starts.equals(want)&&passes.equals(want)&&bad.isEmpty()&&errors.isEmpty()&&!out.checkError();
        if(pass){out.println("OK ("+want.size()+(want.size()==1?" test)":" tests)"));out.println("INSTRUMENTATION_CODE: -1");}
        else{out.println("FAILURES!!!");out.println("INSTRUMENTATION_CODE: 0");for(String error:errors)out.println("actual JUnit event error: "+error);}
        out.flush();need(pass&&!out.checkError(),"actual phase JUnit result differed");return r;
    }
}
