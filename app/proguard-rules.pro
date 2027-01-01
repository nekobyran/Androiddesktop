# JNI symbols are derived from these class and method names, so R8 must not rename them.
-keep class io.github.androiddesktop.StageGeometry { native <methods>; }
-keep class io.github.androiddesktop.DesktopCoreNative { *; }
-keep class io.github.androiddesktop.RemotePairingNative { *; }
-keep class io.github.androiddesktop.HegimiFileToolsNative { native <methods>; }
-keep class io.github.androiddesktop.HegimiCodexFilesNative { native <methods>; }
-keep class io.github.androiddesktop.HegimiGoalsNative { native <methods>; }
-keep class io.github.androiddesktop.HegimiReplyPlugin { native <methods>; }

# Launched by name through app_process.
-keep class io.github.androiddesktop.ShellCoreMain {
    public static void main(java.lang.String[]);
}

# Shizuku is bound through the manifest provider and reflection.
-keep class rikka.shizuku.ShizukuProvider { *; }
-keep class rikka.shizuku.Shizuku { *; }
-keep class io.github.androiddesktop.files.AndroidRestrictedStorageUserService { public <init>(); }

# Conscrypt keeps optional platform adapters for older/other Android runtimes that are
# not part of the compile classpath; they are never loaded on a device we ship to.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl

# The AndroidX test runner shares this transitive runtime with the installed app.
# Keep its tracing entry point so instrumentation can start against the exact signed APK.
-keep class androidx.tracing.Trace { *; }
-keep,includedescriptorclasses class kotlin.LazyKt** { *; }
# The signed PixelCopy fixture invokes this public BlurView boundary directly.
# Keep those entry points while leaving both blur controllers optimized.
-keep,includedescriptorclasses class eightbitlab.com.blurview.BlurView {
    public <init>(android.content.Context);
    public eightbitlab.com.blurview.BlurViewFacade setupWith(eightbitlab.com.blurview.BlurTarget,float,boolean);
    public eightbitlab.com.blurview.BlurViewFacade setBlurEnabled(boolean);
    public eightbitlab.com.blurview.BlurViewFacade setBlurAutoUpdate(boolean);
}
-keep,includedescriptorclasses class eightbitlab.com.blurview.BlurTarget {
    public <init>(android.content.Context);
}
-keep,includedescriptorclasses class eightbitlab.com.blurview.CroppedBlurView {
    public <init>(android.content.Context);
}
-keep interface eightbitlab.com.blurview.BlurViewFacade { *; }

# The signed Dock test minimizes before first layout and inspects that exact window.
-keepclassmembers class io.github.androiddesktop.MainActivity {
    *** windowApps;
    *** columnViews;
    *** previewDockViews;
    *** dockMinimizedThumbs;
    *** dockSharedIconBitmaps;
    void openAppFromChrome(io.github.androiddesktop.DesktopApp, android.view.View);
    void minimizeWindow(int);
}
