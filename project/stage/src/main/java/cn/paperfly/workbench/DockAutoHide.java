package cn.paperfly.workbench;
import android.os.*;
import java.util.function.Consumer;

/** Auto-hide affects only host views. It never schedules app canvas changes. */
final class DockAutoHide implements AutoCloseable {
    private final Handler main=new Handler(Looper.getMainLooper());private final Consumer<Boolean> changed;
    private boolean enabled=true,automatic,visible=true,held;
    private final Runnable hide=()->{if(shouldAutoHide()&&!held)set(false);};
    DockAutoHide(Consumer<Boolean> changed){this.changed=changed;}
    void configure(boolean enabled,boolean automatic){if(this.enabled==enabled&&this.automatic==automatic)return;this.enabled=enabled;this.automatic=automatic;main.removeCallbacks(hide);set(enabled);if(shouldAutoHide())later();}
    boolean visible(){return visible;}boolean revealAvailable(){return enabled&&automatic&&!visible;}
    // Only an explicit hub action may temporarily show a disabled Dock.
    void revealFromHub(){set(true);later();}
    void reveal(){if(enabled)revealFromHub();}
    private boolean shouldAutoHide(){return visible&&(!enabled||automatic);}
    void interact(){if(shouldAutoHide())later();}
    void hold(boolean value){if(held==value)return;held=value;main.removeCallbacks(hide);if(!value)later();}
    private void later(){main.removeCallbacks(hide);if(shouldAutoHide()&&!held)main.postDelayed(hide,2500);}
    private void set(boolean value){if(visible==value)return;visible=value;changed.accept(value);}
    @Override public void close(){main.removeCallbacksAndMessages(null);}
}
