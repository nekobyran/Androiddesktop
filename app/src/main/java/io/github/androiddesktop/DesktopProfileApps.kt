package io.github.androiddesktop

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Parcel
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.Log

/** Queries launchable apps in profiles visible to this launcher; all queries run on a worker. */
internal class DesktopProfileApps(
    context: Context,
    private val managedClones: () -> List<DesktopApp>,
) {
    private val appContext = context.applicationContext
    private val launcherApps = requireNotNull(appContext.getSystemService(LauncherApps::class.java))
    private val userManager = requireNotNull(appContext.getSystemService(UserManager::class.java))

    enum class ChangeKind { Added, Changed, Removed, Available, Unavailable, Suspended, Unsuspended }

    data class PackageChange(
        val packageName: String,
        val userId: Int,
        val kind: ChangeKind,
        val replacing: Boolean = false,
    )

    data class Snapshot(
        val apps: List<DesktopApp>,
        // Includes quiet profiles so callers can hide their cached managed entries without deleting them.
        val knownProfileIds: Set<Int>,
    )

    fun loadVisible(): List<DesktopApp> = loadSnapshot().apps

    fun loadSnapshot(): Snapshot {
        val profiles = userManager.userProfiles.filter { it != Process.myUserHandle() }
        val namedClones = managedClones().associateBy { it.packageName to it.userId }
        val apps = LinkedHashMap<Pair<String, Int>, DesktopApp>()
        for (profile in profiles.filter(::isProfileAvailable)) {
            for (activity in activities(profile)) {
                val info = activity.applicationInfo
                val packageName = activity.componentName.packageName
                val userId = info.uid / USER_UID_RANGE
                if (!isLaunchable(activity) || packageName == appContext.packageName) continue
                val key = packageName to userId
                if (key in apps) continue
                val existingClone = namedClones[key]
                val label = existingClone?.label ?: activity.label.toString().trim().ifBlank { packageName }
                apps[key] = DesktopApp(
                    label = label,
                    packageName = packageName,
                    glyph = label.firstOrNull()?.toString().orEmpty(),
                    description = existingClone?.description ?: packageName,
                    userId = userId,
                )
            }
        }
        return Snapshot(apps.values.sortedBy { it.label.lowercase() }, profiles.map(::profileId).toSet())
    }

    /** A profile icon is never written to the current user's shared package PNG. */
    fun loadIcon(app: DesktopApp): Drawable? {
        val activity = launchActivity(app) ?: return null
        return try {
            activity.getBadgedIcon(0)
        } catch (error: Resources.NotFoundException) {
            Log.w(TAG, "Profile icon became unavailable for ${app.packageName}", error)
            null
        } catch (error: SecurityException) {
            Log.w(TAG, "Cannot load profile icon for ${app.packageName}", error)
            null
        }
    }

    fun startNative(app: DesktopApp): Boolean {
        val activity = launchActivity(app) ?: return false
        launcherApps.startMainActivity(activity.componentName, activity.user, null, null)
        return true
    }

    private fun launchActivity(app: DesktopApp): LauncherActivityInfo? {
        val profile = visibleProfiles().firstOrNull { profileId(it) == app.userId } ?: return null
        return activities(profile, app.packageName).firstOrNull {
            it.componentName.packageName == app.packageName &&
                it.applicationInfo.uid / USER_UID_RANGE == app.userId && isLaunchable(it)
        }
    }

    /** The caller registers/unregisters this callback with LauncherApps for its own lifecycle. */
    fun packageCallback(onChanged: (PackageChange) -> Unit): LauncherApps.Callback =
        object : LauncherApps.Callback() {
            private fun emit(packageName: String, user: UserHandle, kind: ChangeKind, replacing: Boolean = false) {
                if (user == Process.myUserHandle()) return
                onChanged(PackageChange(packageName, profileId(user), kind, replacing))
            }

            override fun onPackageAdded(packageName: String, user: UserHandle) =
                emit(packageName, user, ChangeKind.Added)

            override fun onPackageChanged(packageName: String, user: UserHandle) =
                emit(packageName, user, ChangeKind.Changed)

            override fun onPackageRemoved(packageName: String, user: UserHandle) =
                emit(packageName, user, ChangeKind.Removed)

            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                packageNames.forEach { emit(it, user, ChangeKind.Available, replacing) }
            }

            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                packageNames.forEach { emit(it, user, ChangeKind.Unavailable, replacing) }
            }

            override fun onPackagesSuspended(packageNames: Array<out String>, user: UserHandle) {
                packageNames.forEach { emit(it, user, ChangeKind.Suspended) }
            }

            override fun onPackagesUnsuspended(packageNames: Array<out String>, user: UserHandle) {
                packageNames.forEach { emit(it, user, ChangeKind.Unsuspended) }
            }
        }

    private fun visibleProfiles(): List<UserHandle> = userManager.userProfiles.filter { profile ->
        profile != Process.myUserHandle() && isProfileAvailable(profile)
    }

    private fun isProfileAvailable(profile: UserHandle): Boolean =
        try {
            !userManager.isQuietModeEnabled(profile)
        } catch (error: SecurityException) {
            Log.w(TAG, "Cannot inspect profile availability", error)
            false
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Profile disappeared while checking availability", error)
            false
        }

    private fun activities(profile: UserHandle, packageName: String? = null): List<LauncherActivityInfo> =
        try {
            launcherApps.getActivityList(packageName, profile)
        } catch (error: SecurityException) {
            Log.w(TAG, "Cannot query profile launcher activities", error)
            emptyList()
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Profile became unavailable while querying launcher activities", error)
            emptyList()
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Profile disappeared while querying launcher activities", error)
            emptyList()
        }

    private fun isLaunchable(activity: LauncherActivityInfo): Boolean {
        val info = activity.applicationInfo
        return activity.componentName.packageName == info.packageName && info.enabled &&
            (Build.VERSION.SDK_INT < 35 || !info.isArchived) &&
            info.flags and ApplicationInfo.FLAG_INSTALLED != 0 &&
            info.flags and ApplicationInfo.FLAG_SUSPENDED == 0
    }

    // The same public Parcelable representation is used by DesktopAppWidgetController.
    private fun profileId(profile: UserHandle): Int {
        val parcel = Parcel.obtain()
        return try {
            profile.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            parcel.readInt()
        } finally {
            parcel.recycle()
        }
    }

    private companion object {
        const val TAG = "AndroiddesktopProfiles"
        const val USER_UID_RANGE = 100_000
    }
}
