import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class FixtureCloseRace {
    static int count(boolean atomicGate) throws Exception {
        var stop = new CountDownLatch(1);
        var count = new AtomicInteger();
        var once = new AtomicBoolean();
        var bothAtClose = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Void> disconnect = () -> {
                // Force both callers to observe the old non-atomic precondition before release.
                boolean stillOpen = stop.getCount() != 0;
                bothAtClose.await(5, TimeUnit.SECONDS);
                if (atomicGate ? once.compareAndSet(false, true) : stillOpen) {
                    stop.countDown();
                    count.incrementAndGet();
                }
                return null;
            };
            Future<Void> a = pool.submit(disconnect), b = pool.submit(disconnect);
            a.get(5, TimeUnit.SECONDS); b.get(5, TimeUnit.SECONDS);
            return count.get();
        } finally {
            pool.shutdownNow();
        }
    }
    public static void main(String[] ignored) throws Exception {
        for (int i=0;i<100;i++) {
            if (count(false)!=2 || count(true)!=1) throw new AssertionError("run " + i);
        }
        System.out.println("100/100 controlled interleavings: prior check+release counted 2; atomic gate counted 1.");
    }
}
