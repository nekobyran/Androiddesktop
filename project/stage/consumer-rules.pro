# app_process loads both entry points by their fully qualified names.
-keep class cn.paperfly.workbench.StandaloneServer { public static void main(java.lang.String[]); }
-keep class cn.paperfly.workbench.MouseRouteGuard { public static void main(java.lang.String[]); }
-keep class cn.paperfly.workbench.ShizukuWorkbenchService { public <init>(android.content.Context); }
-keepclasseswithmembernames class cn.paperfly.workbench.ParallelLayout { native <methods>; }
# Android dispatches these callbacks outside the application call graph.
-keepclassmembers class * extends android.window.WindowInfosListener {
    public void onWindowInfosChanged(...);
}
