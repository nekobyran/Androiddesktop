package cn.paperfly.workbench;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

/** Looks up effective launch entries while leaving the saved component and window ID intact. */
final class AppLaunchEntries {
    private AppLaunchEntries() {}

    static Intent launcherIntent() {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    }

    static boolean isPublicEntry(ActivityInfo info) {
        return info != null && isPublicEntry(info.packageName, info.name, info.applicationInfo != null, info.exported);
    }

    static boolean isPublicEntry(String packageName, String name, boolean hasApplicationInfo, boolean exported) {
        // PackageManager queries without MATCH_DISABLED_COMPONENTS already exclude
        // genuinely disabled packages and components. Some OEMs (e.g. ColorOS idle
        // app freeze, ofs=2) keep frozen apps queryable and launchable while leaving
        // ApplicationInfo.enabled=false, and dynamic icon aliases can leave
        // ActivityInfo.enabled=false.
        return packageName != null && name != null && hasApplicationInfo && exported;
    }

    static ActivityInfo find(PackageManager packages, ComponentName saved) {
        if (saved == null) return null;
        try {
            try {
                ActivityInfo info = packages.getActivityInfo(saved, 0);
                if (isPublicEntry(info) && info.applicationInfo.enabled) return info;
            } catch (PackageManager.NameNotFoundException unavailable) {
                // Fall through to launcher query (handles retired icon aliases and frozen apps).
            }
            // Confirm via default launcher query so genuinely disabled packages stay unavailable,
            // while OEM idle-frozen (e.g. ColorOS ofs=2) and updated/aliased entries still resolve.
            Intent launchers = launcherIntent().setPackage(saved.getPackageName());
            ActivityInfo fallback = null;
            for (ResolveInfo result : packages.queryIntentActivities(launchers, 0)) {
                ActivityInfo info = result.activityInfo;
                if (!isPublicEntry(info) || !saved.getPackageName().equals(info.packageName)) continue;
                if (saved.equals(component(info))) return info;
                if (fallback == null) fallback = info;
            }
            return fallback;
        } catch (RuntimeException unavailable) {
            // Treat a failed package lookup as temporarily unavailable, including during updates.
        }
        return null;
    }

    static ComponentName component(ActivityInfo info) {
        return new ComponentName(info.packageName, info.name);
    }

    static String label(PackageManager packages, ActivityInfo info) {
        try {
            CharSequence label = info.loadLabel(packages);
            if (label != null && label.length() > 0) return label.toString();
        } catch (RuntimeException unavailable) {
            // Label resources can change while an app is updating.
        }
        return info.packageName;
    }
}
