package cn.paperfly.workbench;

import java.util.Objects;

/**
 * Pure-Java classification and prompt state machine for FLAG_SECURE / privacy-protected
 * windows rendered black on non-secure workbench virtual displays.
 */
final class SecureWindowPolicy {
    enum DisplaySecurityState {
        VERIFIED_CLEAR,
        PROTECTED,
        UNAVAILABLE
    }

    static final int FLAG_SECURE = 0x00002000;

    static final int KIND_NONE = 0;
    static final int KIND_APP_WINDOW = 1;
    static final int KIND_SECURE_IME = 2;

    static final int TYPE_FIRST_APPLICATION_WINDOW = 1;
    static final int TYPE_LAST_APPLICATION_WINDOW = 99;
    static final int TYPE_FIRST_SUB_WINDOW = 1000;
    static final int TYPE_LAST_SUB_WINDOW = 1999;
    static final int TYPE_PHONE = 2002;
    static final int TYPE_SYSTEM_ALERT = 2003;
    static final int TYPE_TOAST = 2005;
    static final int TYPE_SYSTEM_DIALOG = 2008;
    static final int TYPE_INPUT_METHOD = 2011;
    static final int TYPE_INPUT_METHOD_DIALOG = 2012;
    static final int TYPE_APPLICATION_OVERLAY = 2038;

    private SecureWindowPolicy() {}

    /**
     * Classify a single window handle reported by SurfaceFlinger on an owned non-secure
     * virtual display. Returns {@link #KIND_NONE} for Display 0, invisible/zero-sized windows,
     * internal SurfaceFlinger/system chrome layers, or unprotected windows.
     */
    static int classifyWindow(int displayId, int inputConfig, int layoutParamsFlags,
                              int layoutParamsType, float alpha, int frameWidth, int frameHeight,
                              int notVisibleFlag, int sensitiveForPrivacyFlag) {
        if (displayId <= 0) return KIND_NONE;
        if (notVisibleFlag != 0 && (inputConfig & notVisibleFlag) != 0) return KIND_NONE;
        if (alpha <= 0f) return KIND_NONE;
        if (frameWidth <= 0 || frameHeight <= 0) return KIND_NONE;
        boolean protectedWindow = (layoutParamsFlags & FLAG_SECURE) != 0
                || (sensitiveForPrivacyFlag != 0 && (inputConfig & sensitiveForPrivacyFlag) != 0);
        if (!protectedWindow) return KIND_NONE;
        if (isImeWindowType(layoutParamsType)) return KIND_SECURE_IME;
        if (isProtectedAppWindowType(layoutParamsType)) return KIND_APP_WINDOW;
        return KIND_NONE;
    }

    /** Combine multiple window classifications on the same display; app window takes precedence over IME. */
    static int mergeKind(int current, int incoming) {
        if (current == KIND_APP_WINDOW || incoming == KIND_APP_WINDOW) return KIND_APP_WINDOW;
        if (current == KIND_SECURE_IME || incoming == KIND_SECURE_IME) return KIND_SECURE_IME;
        return KIND_NONE;
    }

    static boolean isProtected(int kind) {
        return kind == KIND_APP_WINDOW || kind == KIND_SECURE_IME;
    }

    static boolean isImeWindowType(int type) {
        return type == TYPE_INPUT_METHOD || type == TYPE_INPUT_METHOD_DIALOG;
    }

    static boolean isProtectedAppWindowType(int type) {
        if (type >= TYPE_FIRST_APPLICATION_WINDOW && type <= TYPE_LAST_APPLICATION_WINDOW) return true;
        if (type >= TYPE_FIRST_SUB_WINDOW && type <= TYPE_LAST_SUB_WINDOW) return true;
        return type == TYPE_PHONE
                || type == TYPE_SYSTEM_ALERT
                || type == TYPE_TOAST
                || type == TYPE_SYSTEM_DIALOG
                || type == TYPE_APPLICATION_OVERLAY;
    }

    /**
     * Parses {@code dumpsys window windows} output for a specific owned virtual display.
     * Strictly fails closed ({@link DisplaySecurityState#UNAVAILABLE}) when the dump is truncated,
     * any visible matching window lacks complete attributes/visibility fields, or no visible window
     * on {@code displayId} can be verified.
     */
    static DisplaySecurityState inspectWindowDumpForDisplay(String dump, int displayId) {
        return inspectWindowDumpForDisplay(dump, displayId, false);
    }

    static DisplaySecurityState inspectWindowDumpForDisplay(String dump, int displayId, boolean truncated) {
        if (displayId <= 0 || dump == null || dump.isEmpty()) return DisplaySecurityState.UNAVAILABLE;
        boolean effectiveTruncated = truncated || dump.contains("已截断]");
        String displayToken = "mDisplayId=" + displayId;
        String[] blocks = dump.split("(?m)^\\s*Window #\\d+ ");
        int verifiedVisible = 0;
        boolean unparseableVisible = false;
        for (int i = 1; i < blocks.length; i++) {
            String block = blocks[i];
            int idx = block.indexOf(displayToken);
            if (idx < 0) continue;
            int afterIdx = idx + displayToken.length();
            if (afterIdx < block.length() && Character.isDigit(block.charAt(afterIdx))) continue;
            if (block.contains("mHasSurface=false") || block.contains("isVisible=false")
                    || block.contains("mViewVisibility=0x8") || block.contains("mViewVisibility=0x4")) {
                continue;
            }
            boolean explicitlyVisible = block.contains("mHasSurface=true")
                    || block.contains("isVisible=true")
                    || block.contains("mViewVisibility=0x0");
            if (!explicitlyVisible) {
                unparseableVisible = true;
                continue;
            }
            String attrs = extractCompleteAttrsBlock(block);
            if (attrs == null) {
                if (block.contains("FLAG_SECURE") || block.contains("isSecure=true")) {
                    return DisplaySecurityState.PROTECTED;
                }
                unparseableVisible = true;
                continue;
            }
            if (block.contains("isSecure=true") || attrsContainsSecure(attrs)) {
                return DisplaySecurityState.PROTECTED;
            }
            verifiedVisible++;
        }
        if (effectiveTruncated || unparseableVisible) return DisplaySecurityState.UNAVAILABLE;
        return verifiedVisible > 0 ? DisplaySecurityState.VERIFIED_CLEAR : DisplaySecurityState.UNAVAILABLE;
    }

    /** Extracts the full multi-line {@code mAttrs={...}} block, or null if missing or unclosed. */
    private static String extractCompleteAttrsBlock(String block) {
        int start = block.indexOf("mAttrs={");
        if (start < 0) return null;
        int depth = 0;
        for (int i = start + "mAttrs=".length(); i < block.length(); i++) {
            char c = block.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return block.substring(start, i + 1);
            }
        }
        return null;
    }

    private static boolean attrsContainsSecure(String attrs) {
        if (attrs.contains("FLAG_SECURE")) return true;
        // Scan all hex flag fields (fl=#... or fl=0x...) across every line inside mAttrs={...}.
        int pos = 0;
        while (pos < attrs.length()) {
            int hashIdx = attrs.indexOf("fl=#", pos);
            int hexIdx = attrs.indexOf("fl=0x", pos);
            int flIdx;
            int prefixLen;
            if (hashIdx >= 0 && (hexIdx < 0 || hashIdx < hexIdx)) {
                flIdx = hashIdx;
                prefixLen = 4;
            } else if (hexIdx >= 0) {
                flIdx = hexIdx;
                prefixLen = 5;
            } else {
                break;
            }
            int start = flIdx + prefixLen;
            int end = start;
            while (end < attrs.length() && isHexDigit(attrs.charAt(end))) end++;
            if (end > start) {
                try {
                    long flags = Long.parseLong(attrs.substring(start, end), 16);
                    if ((flags & FLAG_SECURE) != 0) return true;
                } catch (NumberFormatException ignored) {}
            }
            pos = end;
        }
        // Check standalone symbolic SECURE token (e.g. "fl=LAYOUT_IN_SCREEN\n  SECURE") without matching substrings.
        int len = attrs.length();
        int idx = 0;
        while ((idx = attrs.indexOf("SECURE", idx)) >= 0) {
            boolean leftBoundary = idx == 0 || !isTokenChar(attrs.charAt(idx - 1));
            int rightPos = idx + 6;
            boolean rightBoundary = rightPos == len || !isTokenChar(attrs.charAt(rightPos));
            if (leftBoundary && rightBoundary) return true;
            idx += 6;
        }
        return false;
    }

    private static boolean isTokenChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    /**
     * Per-window banner state tracker. Remembers user dismissal for the current protected
     * screen/activity, and re-arms automatically once the window leaves the protected state,
     * navigates to another activity, or returns from a physical-display handoff.
     */
    static final class Tracker {
        private int kind = KIND_NONE;
        private String component = "";
        private boolean dismissed;
        private String dismissedComponent = "";
        // Only the UI thread issues tickets or changes protection. A worker may
        // check its ticket without reading the rest of this UI-owned tracker.
        private volatile long previewGeneration;

        long previewTicket() {
            return isProtected(kind) ? -1L : previewGeneration;
        }

        boolean permitsPreview(long ticket) {
            return ticket >= 0 && ticket == previewGeneration;
        }

        void observe(int observedKind, String observedComponent) {
            int normalizedKind = isProtected(observedKind) ? observedKind : KIND_NONE;
            if (normalizedKind != kind) previewGeneration++;
            String normalizedComponent = observedComponent == null ? "" : observedComponent;
            if (normalizedKind == KIND_NONE) {
                kind = KIND_NONE;
                component = normalizedComponent;
                dismissed = false;
                dismissedComponent = "";
                return;
            }
            // Dismissing a keyboard warning must not silence a subsequently protected
            // application page in the same activity (or the reverse).
            if (dismissed && (normalizedKind != kind
                    || (!normalizedComponent.isEmpty() && !dismissedComponent.isEmpty()
                    && !Objects.equals(normalizedComponent, dismissedComponent)))) {
                dismissed = false;
                dismissedComponent = "";
            }
            kind = normalizedKind;
            component = normalizedComponent;
        }

        void dismiss() {
            if (!isProtected(kind)) return;
            dismissed = true;
            dismissedComponent = component;
        }

        void onHandoffTriggered() {
            previewGeneration++;
            kind = KIND_NONE;
            dismissed = false;
            dismissedComponent = "";
        }

        void onReclaimed() {
            previewGeneration++;
            kind = KIND_NONE;
            dismissed = false;
            dismissedComponent = "";
        }

        void reset() {
            previewGeneration++;
            kind = KIND_NONE;
            component = "";
            dismissed = false;
            dismissedComponent = "";
        }

        int kind() {
            return kind;
        }

        boolean shouldShow() {
            return isProtected(kind) && !dismissed;
        }
    }
}
