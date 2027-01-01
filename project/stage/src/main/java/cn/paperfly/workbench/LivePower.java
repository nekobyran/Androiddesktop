package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;

/** Refreshes only engine-owned display power groups when their live window receives input or focus. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LivePower {
    static final long DEFAULT_ACTIVITY_INTERVAL_MS = 800L;

    interface Backend {
        void activity(int display) throws Exception;
        void wake(int display) throws Exception;
    }
    private final Backend backend;
    private final IntPredicate off;
    private final LongSupplier clock;
    private final long minIntervalMs;
    private final Map<Integer, Long> lastActivityMs = new ConcurrentHashMap<>();
    private final Map<Integer, Long> epochs = new ConcurrentHashMap<>();
    private final Object stateLock = new Object();

    LivePower(Backend backend, IntPredicate off) {
        this(backend, off, () -> 0L, 0L);
    }

    LivePower(Backend backend, IntPredicate off, LongSupplier clock, long minIntervalMs) {
        this.backend = backend;
        this.off = off;
        this.clock = clock;
        this.minIntervalMs = Math.max(0L, minIntervalMs);
    }

    static LivePower create(Context context){
        try{
            IBinder binder=(IBinder)Class.forName("android.os.ServiceManager").getMethod("getService",String.class).invoke(null,"power");
            Object remote=Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface",IBinder.class).invoke(null,binder);
            Method activity=remote.getClass().getMethod("userActivity",int.class,long.class,int.class,int.class);
            Method wake=remote.getClass().getMethod("wakeUpWithDisplayId",long.class,int.class,String.class,String.class,int.class);
            Method interactive=remote.getClass().getMethod("isDisplayInteractive",int.class);
            String packageName=context.getPackageName();
            Backend backend=new Backend(){
                @Override public void activity(int display) throws Exception {
                    activity.invoke(remote,display,SystemClock.uptimeMillis(),1,0);
                }
                @Override public void wake(int display) throws Exception {
                    wake.invoke(remote,SystemClock.uptimeMillis(),0,"OpenWorkbench resume",packageName,display);
                }
            };
            return new LivePower(backend,id->{
                try{return !((Boolean)interactive.invoke(remote,id));}catch(Exception error){throw new RuntimeException(error);}
            },SystemClock::uptimeMillis,DEFAULT_ACTIVITY_INTERVAL_MS);
        }catch(Exception|LinkageError error){Log.w("WorkbenchLive","Per-display power controls unavailable",error);return null;}
    }

    long currentEpoch(int display) {
        synchronized (stateLock) {
            Long value = epochs.get(display);
            return value == null ? 0L : value;
        }
    }

    boolean needsInputRefresh(int display){
        if (minIntervalMs <= 0L) return true;
        Long previous;
        synchronized (stateLock) {
            previous = lastActivityMs.get(display);
        }
        if (previous == null) return true;
        long now = clock.getAsLong();
        return now < previous || now - previous >= minIntervalMs;
    }

    void input(int display){
        inputInternal(display, false, 0L);
    }

    void input(int display, long expectedEpoch){
        inputInternal(display, true, expectedEpoch);
    }

    private void inputInternal(int display, boolean checkEpoch, long expectedEpoch){
        long now = clock.getAsLong();
        synchronized (stateLock) {
            if (checkEpoch && currentEpochLocked(display) != expectedEpoch) return;
            if (minIntervalMs > 0L) {
                Long previous = lastActivityMs.get(display);
                if (previous != null && now - previous >= 0L && now - previous < minIntervalMs) return;
            }
        }
        try {
            backend.activity(display);
            if (minIntervalMs > 0L) {
                synchronized (stateLock) {
                    if (!checkEpoch || currentEpochLocked(display) == expectedEpoch) {
                        lastActivityMs.put(display, now);
                    }
                }
            }
        } catch (Exception | LinkageError ignored) {}
    }

    private long currentEpochLocked(int display) {
        Long value = epochs.get(display);
        return value == null ? 0L : value;
    }
    void focus(int display){
        boolean sleeping;
        try {
            sleeping = off.test(display);
        } catch (Exception | LinkageError ignored) {
            return;
        }
        long now = clock.getAsLong();
        long epoch;
        synchronized (stateLock) {
            epoch = currentEpochLocked(display);
            if (!sleeping && minIntervalMs > 0L) {
                Long previous = lastActivityMs.get(display);
                if (previous != null && now - previous >= 0L && now - previous < minIntervalMs) return;
            }
        }
        try {
            if (sleeping) backend.wake(display);
            backend.activity(display);
            if (minIntervalMs > 0L) {
                synchronized (stateLock) {
                    if (currentEpochLocked(display) == epoch) {
                        lastActivityMs.put(display, now);
                    }
                }
            }
        } catch (Exception | LinkageError ignored) {}
    }
    void forget(int display){
        synchronized (stateLock) {
            lastActivityMs.remove(display);
            epochs.put(display, currentEpochLocked(display) + 1L);
        }
    }
}
