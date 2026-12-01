package io.github.androiddesktop

import android.content.Context

/** 首次引导选择桌面时的一次性默认布局。 */
internal class DesktopOnboardingDesktopDefaults(context: Context) {
    private val appContext = context.applicationContext
    private val onboarding = appContext.getSharedPreferences(DesktopOnboardingOverlay.PREFS_NAME, Context.MODE_PRIVATE)
    private val mobileItems = appContext.getSharedPreferences(DesktopItemStore.PREFS_NAME, Context.MODE_PRIVATE)
    private val desktopItems = appContext.getSharedPreferences(
        "${DesktopItemStore.PREFS_NAME}.${DesktopItemStore.PROFILE_DESKTOP}", Context.MODE_PRIVATE,
    )
    private val customization = DesktopCustomizationStore(appContext)

    // Launcher3 也在加载默认图标前记录桌面的创建状态：
    // https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/model/ModelDbController.java
    fun captureFreshEligibility() {
        if (onboarding.contains(KEY_FRESH_ELIGIBLE)) return
        val fresh = onboarding.all.isEmpty() && mobileItems.all.isEmpty() &&
            desktopItems.all.isEmpty() && !customization.hasSavedCustomization()
        check(onboarding.edit().putBoolean(KEY_FRESH_ELIGIBLE, fresh).commit()) {
            "无法保存首次桌面初始化资格"
        }
    }

    fun markComplete(selected: DesktopDisplayMode) {
        val pending = selected == DesktopDisplayMode.Desktop &&
            onboarding.getBoolean(KEY_FRESH_ELIGIBLE, false) && desktopItems.all.isEmpty()
        check(onboarding.edit()
            .putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true)
            .putBoolean(KEY_FRESH_ELIGIBLE, false)
            .putBoolean(KEY_DESKTOP_SEED_PENDING, pending)
            .commit()) { "无法保存引导完成状态" }
    }

    fun seedIfPending(profile: String, seed: () -> Boolean) {
        if (profile != DesktopItemStore.PROFILE_DESKTOP ||
            !onboarding.getBoolean(KEY_DESKTOP_SEED_PENDING, false)) return
        seed()
        check(onboarding.edit()
            .putBoolean(KEY_DESKTOP_SEED_PENDING, false)
            .putBoolean(KEY_DESKTOP_SEEDED, true)
            .commit()) { "无法保存首次桌面初始化状态" }
    }

    private companion object {
        const val KEY_FRESH_ELIGIBLE = "desktop_fresh_eligible_v1"
        const val KEY_DESKTOP_SEED_PENDING = "desktop_onboarding_seed_pending_v1"
        const val KEY_DESKTOP_SEEDED = "desktop_items_seeded_desktop_v1"
    }
}
