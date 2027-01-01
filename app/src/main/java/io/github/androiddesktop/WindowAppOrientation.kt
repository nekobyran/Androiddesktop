package io.github.androiddesktop

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Process

enum class WindowAppOrientation {
    Auto, Portrait, Landscape;

    companion object {
        fun detect(context: Context, app: DesktopApp): WindowAppOrientation =
            detect(context, app.packageName, app.userId)

        internal fun detect(context: Context, packageName: String, userId: Int): WindowAppOrientation {
            val pm = context.packageManager
            val entry = if (userId == Process.myUid() / 100_000) {
                val intent = pm.getLaunchIntentForPackage(packageName)
                    ?: pm.getLeanbackLaunchIntentForPackage(packageName)
                intent?.resolveActivityInfo(pm, 0)
            } else {
                if (android.os.Build.VERSION.SDK_INT < 31) return Auto
                val launcher = context.getSystemService(android.content.pm.LauncherApps::class.java) ?: return Auto
                val profile = android.os.UserHandle.getUserHandleForUid(userId * 100_000)
                if (profile !in launcher.profiles) return Auto
                launcher.getActivityList(packageName, profile).firstOrNull()?.activityInfo
            } ?: return Auto
            val target = entry.targetActivity
            val activity = if (target == null || userId != Process.myUid() / 100_000) entry else try {
                pm.getActivityInfo(ComponentName(entry.packageName, target), 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return Auto
            }
            return when (activity.screenOrientation) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> Portrait
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> Landscape
                else -> Auto
            }
        }
    }
}
