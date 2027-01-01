package cn.paperfly.workbench;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Main-thread only. Sample live views after the current event and the last moving frame. */
final class SceneDiagnosticsQueue implements Runnable {
    private final Consumer<Runnable> post, cancel;
    private final BooleanSupplier animating;
    private final Runnable snapshot;
    private boolean dirty, posted;

    SceneDiagnosticsQueue(Consumer<Runnable> post, Consumer<Runnable> cancel,
                          BooleanSupplier animating, Runnable snapshot) {
        this.post=post;
        this.cancel=cancel;
        this.animating=animating;
        this.snapshot=snapshot;
    }

    void request() {
        dirty=true;
        scheduleIfIdle();
    }

    void scheduleIfIdle() {
        if(!dirty||posted||animating.getAsBoolean())return;
        posted=true;
        post.accept(this);
    }

    @Override public void run() {
        posted=false;
        // A gesture can start an animation between requesting and running this callback.
        if(!animating.getAsBoolean())flush();
    }

    void flush() {
        if(!dirty)return;
        if(posted){
            cancel.accept(this);
            posted=false;
        }
        dirty=false;
        snapshot.run();
    }
}
