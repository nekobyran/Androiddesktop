package cn.paperfly.workbench;

import java.util.function.Predicate;

/** Where Android should render the keyboard. The app always owns the input connection. */
enum LiveImePolicy {
    SYSTEM(-1), LOCAL(0), PHONE(1);

    // The service may update some displays and fail on others in the same session.
    static final int CHANGED = 1;
    static final int FAILED = 2;
    static final int SYSTEM_MANAGED = 4;
    // An older helper can return an empty parcel (read as 0) for an unknown AIDL transaction.
    static final int ROUTE_SUPPORTED = 8;
    final int value;

    LiveImePolicy(int value) {
        this.value = value;
    }

    static LiveImePolicy forDisplay(boolean trusted, boolean stableCanvas, boolean extended) {
        if (!trusted) return SYSTEM;
        return stableCanvas || extended ? PHONE : LOCAL;
    }

    // Both new windows and replacement displays are configured before a task can bind input.
    static LiveImePolicy configure(boolean trusted, boolean extended, Predicate<LiveImePolicy> apply) {
        LiveImePolicy policy = forDisplay(trusted, false, extended);
        if (policy == SYSTEM || apply.test(policy)) return policy;
        if (policy == PHONE) apply.test(LOCAL);
        return LOCAL;
    }

    LiveImePolicy observed(int actual) {
        if (this == SYSTEM) return SYSTEM;
        if (actual == LOCAL.value) return LOCAL;
        if (actual == PHONE.value) return PHONE;
        return this;
    }

    int change(boolean stableCanvas, boolean onPhone, Predicate<LiveImePolicy> apply) {
        return change(stableCanvas, onPhone, -1, apply);
    }

    int change(boolean stableCanvas, boolean onPhone, int actual, Predicate<LiveImePolicy> apply) {
        LiveImePolicy next = forDisplay(this != SYSTEM, stableCanvas, onPhone);
        // Unknown (-1) means the getter is unavailable. A reported HIDE (2) needs repair
        // even if the last successful route is still cached.
        if (next == SYSTEM || (next == this && (actual < 0 || actual == next.value))) return 0;
        return apply.test(next) ? CHANGED : FAILED;
    }

    boolean systemManaged(boolean onPhone) {
        return this == SYSTEM || (this == PHONE && !onPhone);
    }

    boolean phoneImeFailed(boolean extended) {
        return extended && this == LOCAL;
    }

    static boolean needsRebind(int result, boolean extended) {
        // Even a rejected restore can leave the phone keyboard over the local workspace.
        return (result & CHANGED) != 0 || (!extended && (result & FAILED) != 0);
    }

    int keyboardDisplay(int appDisplay) {
        return this == PHONE ? 0 : appDisplay;
    }

    int layoutDisplay(int appDisplay, boolean extended) {
        // The phone keyboard never covers content on the external monitor.
        return extended ? appDisplay : keyboardDisplay(appDisplay);
    }

    boolean settleFocus(boolean extended) {
        // A touchpad tap also transfers shared focus from the phone back to the app.
        return this == LOCAL || extended;
    }
}
