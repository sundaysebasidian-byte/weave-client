package io.weave.client.ui;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.Window;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Test-only real Window pixel capture: a pair of opaque corner pixels proves the drawn phase. */
final class EntranceWindowCapture {
    private static final int RED=0xFFFF0000, GREEN=0xFF00FF00, BLUE=0xFF0000FF;
    private static final int CYAN=0xFF00FFFF, YELLOW=0xFFFFFF00, BLACK=0xFF000000;
    private static final int[] LEFT={RED,GREEN,BLUE,CYAN,YELLOW,BLACK,RED};
    private static final int[] RIGHT={GREEN,BLUE,RED,YELLOW,BLACK,CYAN,BLUE};
    static final int PHASES=6;
    static final int MARKER_SIZE_PX=8;
    private static final long BUDGET=TimeUnit.SECONDS.toNanos(2);
    private static final long POLL=TimeUnit.MILLISECONDS.toNanos(16);
    private EntranceWindowCapture() {}

    static int left(int phase){checkPhase(phase);return LEFT[phase];}
    static int right(int phase){checkPhase(phase);return RIGHT[phase];}
    private static void checkPhase(int phase){
        if(phase<0 || phase>PHASES)throw new AssertionError("Unknown capture phase "+phase);
    }
    static boolean validBounds(int width,int height){return width>=4*MARKER_SIZE_PX && height>=2*MARKER_SIZE_PX;}
    static long deadlineNanos(){return System.nanoTime()+BUDGET;}
    static long remainingMillis(long deadline){
        long left=deadline-System.nanoTime();
        if(left<=0)throw new AssertionError("Entrance frame deadline elapsed");
        return Math.max(1L,TimeUnit.NANOSECONDS.toMillis(left));
    }

    enum Decision { CURRENT, PRIOR_STAMP, NO_DATA, BAD_STATUS, UNKNOWN_OR_FUTURE_STAMP }

    static Decision decide(int status,int expectedPhase,int first,int second){
        checkPhase(expectedPhase);
        if(status==PixelCopy.ERROR_SOURCE_NO_DATA)return Decision.NO_DATA;
        if(status!=PixelCopy.SUCCESS)return Decision.BAD_STATUS;
        if(first==left(expectedPhase)&&second==right(expectedPhase))return Decision.CURRENT;
        for(int i=0;i<expectedPhase;i++){
            if(first==left(i)&&second==right(i))return Decision.PRIOR_STAMP;
        }
        return Decision.UNKNOWN_OR_FUTURE_STAMP;
    }

    static int centerArgb(Window window,Rect source,int phase,long deadline) throws InterruptedException {
        checkPhase(phase);
        if(Looper.myLooper()==Looper.getMainLooper())throw new AssertionError("Window capture must not block the UI thread");
        Rect bounds=new Rect(source);
        if(!validBounds(bounds.width(),bounds.height()))throw new AssertionError("Entrance stage bounds do not separate marker from center");
        remainingMillis(deadline);
        Bitmap frame=Bitmap.createBitmap(bounds.width(),bounds.height(),Bitmap.Config.ARGB_8888);
        Handler main=new Handler(Looper.getMainLooper());
        boolean inFlight=false;
        int attempts=0;
        try {
            while(true){
                long remaining=deadline-System.nanoTime();
                if(remaining<=0)throw new AssertionError("No fresh entrance window pixels in 2s; attempts="+attempts);
                attempts++;
                CountDownLatch done=new CountDownLatch(1);
                AtomicInteger result=new AtomicInteger(-1);
                inFlight=true;
                PixelCopy.request(window,bounds,frame,code->{result.set(code);done.countDown();},main);
                if(!done.await(Math.max(0L,deadline-System.nanoTime()),TimeUnit.NANOSECONDS)){
                    throw new AssertionError("Entrance PixelCopy callback not received in 2s");
                }
                inFlight=false;
                // A late callback cannot extend the single deadline.
                remainingMillis(deadline);
                int status=result.get();
                int first=0,second=0;
                if(status==PixelCopy.SUCCESS){
                    first=frame.getPixel(MARKER_SIZE_PX/2,MARKER_SIZE_PX/2);
                    second=frame.getPixel(MARKER_SIZE_PX+MARKER_SIZE_PX/2,MARKER_SIZE_PX/2);
                }
                Decision decision=decide(status,phase,first,second);
                if(decision==Decision.CURRENT){
                    // Do not look at expected center color here. Caller asserts it exactly once.
                    int center=frame.getPixel(frame.getWidth()/2,frame.getHeight()/2);
                    remainingMillis(deadline);
                    return center;
                }
                if(decision==Decision.BAD_STATUS)throw new AssertionError("Entrance PixelCopy failed: status="+status);
                if(decision==Decision.UNKNOWN_OR_FUTURE_STAMP)throw new AssertionError("Entrance window has no recognized prior/current phase stamp");
                // Only known prior frames or Android's explicit NO_DATA may be polled again.
                remaining=deadline-System.nanoTime();
                if(remaining>0)TimeUnit.NANOSECONDS.sleep(Math.min(POLL,remaining));
            }
        } finally {
            // Exactly one bitmap reused across sequential completed callbacks. Do not recycle
            // a potentially in-flight destination after callback timeout/interruption.
            if(!inFlight)frame.recycle();
        }
    }
}
