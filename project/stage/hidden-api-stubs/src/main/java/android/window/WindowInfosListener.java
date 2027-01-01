package android.window;

import android.view.InputWindowHandle;

/**
 * Compile-only stub for AOSP hidden WindowInfosListener (API 33+); never packaged into the APK.
 * register()/unregister() are intentionally omitted here so callers invoke them reflectively and
 * stay compatible across API 33 (void register()) and API 34+ (Pair register()).
 * Subclasses MUST NOT declare methods named register() or unregister(), or reflective
 * Method.invoke(this) virtual dispatch will recurse instead of invoking the framework superclass.
 */
public abstract class WindowInfosListener {
    public static final class DisplayInfo {}

    public WindowInfosListener() {}

    public abstract void onWindowInfosChanged(
            InputWindowHandle[] windowHandles,
            DisplayInfo[] displayInfos);
}
