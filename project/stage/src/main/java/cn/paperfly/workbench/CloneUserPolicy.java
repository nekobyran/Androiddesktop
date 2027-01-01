package cn.paperfly.workbench;

import java.util.Locale;

final class CloneUserPolicy {
    static final int NO_PROFILE_GROUP_ID = -10000;
    static final String USER_TYPE_PROFILE_CLONE = "android.os.usertype.profile.CLONE";

    private static final String USER_TYPE_PROFILE_MANAGED = "android.os.usertype.profile.MANAGED";
    private static final String USER_TYPE_PROFILE_PRIVATE = "android.os.usertype.profile.PRIVATE";
    private static final String USER_TYPE_SAMSUNG_DUALAPP = "com.samsung.android.usertype.profile.DUALAPP";
    private static final String USER_TYPE_VIVO_DOUBLEAPP = "android.os.usertype.profile.DOUBLE_APP";

    private static final int FLAG_GUEST = 0x00000004;
    private static final int FLAG_RESTRICTED = 0x00000008;
    private static final int FLAG_MANAGED_PROFILE = 0x00000020;
    private static final int FLAG_DISABLED = 0x00000040;
    private static final int FLAG_DEMO = 0x00000200;
    private static final int FLAG_SYSTEM = 0x00000800;
    private static final int DISALLOWED_FLAGS =
            FLAG_GUEST | FLAG_RESTRICTED | FLAG_MANAGED_PROFILE | FLAG_DISABLED | FLAG_DEMO | FLAG_SYSTEM;

    /** Huawei/Honor (EMUI/MagicOS/HarmonyOS) and ColorOS clone flag. */
    private static final int FLAG_CLONED_PROFILE = 0x04000000;
    /** Xiaomi MIUI/HyperOS XSpace dual-app flag (typically user 999). */
    private static final int FLAG_XSPACE_PROFILE = 0x00800000;
    /** Samsung Dual Messenger / some OEM dual-app flag. */
    private static final int FLAG_OEM_DUAL_APP = 0x20000000;

    private static final int OEM_DUAL_APP_USER_ID = 999;
    private static final int SAMSUNG_DUAL_APP_USER_ID = 95;

    private CloneUserPolicy() {}

    static boolean isClone(int ownerUser, int userId, int flags) {
        return isClone(ownerUser, userId, flags, null, null, NO_PROFILE_GROUP_ID);
    }

    static boolean isClone(int ownerUser, int userId, int flags, String userType, String name, int profileGroupId) {
        if (userId <= 0 || userId == ownerUser) return false;
        if ((flags & DISALLOWED_FLAGS) != 0) return false;
        if (profileGroupId >= 0 && profileGroupId != ownerUser && profileGroupId != userId) return false;
        if (isDisallowedUserType(userType)) return false;

        if (USER_TYPE_PROFILE_CLONE.equals(userType)
                || USER_TYPE_SAMSUNG_DUALAPP.equals(userType)
                || USER_TYPE_VIVO_DOUBLEAPP.equals(userType)) {
            return true;
        }
        if ((flags & FLAG_CLONED_PROFILE) != 0) return true;
        if ((flags & FLAG_XSPACE_PROFILE) != 0 && userId == OEM_DUAL_APP_USER_ID) return true;
        if ((flags & FLAG_OEM_DUAL_APP) != 0
                && (userId == SAMSUNG_DUAL_APP_USER_ID || userId == OEM_DUAL_APP_USER_ID)) {
            return true;
        }
        return userId == OEM_DUAL_APP_USER_ID && isKnownCloneProfileName(name);
    }

    static String displayName(String rawName) {
        if (rawName == null) return "分身";
        String trimmed = rawName.trim();
        if (trimmed.isEmpty()) return "分身";
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if ("xspace".equals(lower) || "multiapp".equals(lower) || "doubleapp".equals(lower)
                || "dual_app".equals(lower) || "dualapp".equals(lower) || "cloneapp".equals(lower)
                || "parallelspace".equals(lower)) {
            return "分身";
        }
        return trimmed;
    }

    private static boolean isDisallowedUserType(String userType) {
        if (userType == null || userType.isEmpty()) return false;
        if (USER_TYPE_PROFILE_MANAGED.equals(userType) || USER_TYPE_PROFILE_PRIVATE.equals(userType)) return true;
        return userType.startsWith("android.os.usertype.full.GUEST")
                || userType.startsWith("android.os.usertype.full.RESTRICTED")
                || userType.startsWith("android.os.usertype.full.DEMO")
                || userType.startsWith("android.os.usertype.full.SYSTEM");
    }

    private static boolean isKnownCloneProfileName(String name) {
        if (name == null) return false;
        String trimmed = name.trim();
        if (trimmed.isEmpty()) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return "xspace".equals(lower)
                || "multiapp".equals(lower)
                || "doubleapp".equals(lower)
                || "dual_app".equals(lower)
                || "dualapp".equals(lower)
                || "cloneapp".equals(lower)
                || "parallelspace".equals(lower)
                || "应用分身".equals(trimmed)
                || "应用双开".equals(trimmed)
                || "分身应用".equals(trimmed);
    }
}
