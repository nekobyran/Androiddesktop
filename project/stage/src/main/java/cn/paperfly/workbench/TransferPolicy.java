package cn.paperfly.workbench;

import cn.paperfly.workbench.model.TransferPayload;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure Java state rules, geometry predicates and action-menu policy for cross-window transfer. */
final class TransferPolicy {
    enum State {
        IDLE,
        ARMED,
        GRAB_READY,
        SELECTION_BOX,
        CAPTURING,
        DRAGGING,
        ACTION_MENU,
        DELIVERING
    }

    static final class DropTarget {
        enum Kind {
            LIVE_WINDOW,
            PAUSED_RAIL,
            LAZY_RAIL,
            DOCK_APP
        }

        final int instance;
        final Kind kind;
        final String windowId;
        final String launcherComponent;
        final String packageName;
        final int userId;
        final int displayId;
        final String label;
        final float left;
        final float top;
        final float right;
        final float bottom;

        DropTarget(int instance, Kind kind, String windowId, String packageName,
                   int userId, int displayId, String label,
                   float left, float top, float right, float bottom) {
            this(instance, kind, windowId, packageName, userId, displayId, label, left, top, right, bottom, null);
        }

        static DropTarget launcher(String component, String packageName, int userId, String label,
                                   float left, float top, float right, float bottom) {
            return new DropTarget(-1, Kind.DOCK_APP, null, packageName, userId, -1, label,
                    left, top, right, bottom, component);
        }

        private DropTarget(int instance, Kind kind, String windowId, String packageName,
                           int userId, int displayId, String label, float left, float top,
                           float right, float bottom, String launcherComponent) {
            this.launcherComponent = launcherComponent;
            this.instance = instance;
            this.kind = Objects.requireNonNull(kind, "kind");
            this.windowId = windowId;
            this.packageName = Objects.requireNonNull(packageName, "packageName");
            this.userId = userId;
            this.displayId = displayId;
            this.label = label == null ? "" : label;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        boolean acceptsWindow(DropTarget window) {
            return kind == Kind.DOCK_APP && window != null && window.windowId != null
                    && window.kind != Kind.DOCK_APP && userId == window.userId
                    && packageName.equals(window.packageName);
        }

        boolean contains(float x, float y) {
            return x >= left && x <= right && y >= top && y <= bottom;
        }

        float centerX() {
            return (left + right) * 0.5f;
        }

        float centerY() {
            return (top + bottom) * 0.5f;
        }
    }

    static final class ResolvedReceiver {
        final String packageName;
        final String activityClass;
        final String label;
        final String action;
        final String overrideText;

        ResolvedReceiver(String packageName, String activityClass, String label, String action) {
            this(packageName, activityClass, label, action, null);
        }

        ResolvedReceiver(String packageName, String activityClass, String label, String action, String overrideText) {
            this.packageName = Objects.requireNonNull(packageName, "packageName");
            this.activityClass = Objects.requireNonNull(activityClass, "activityClass");
            this.label = label == null ? "" : label.trim();
            this.action = Objects.requireNonNull(action, "action");
            this.overrideText = overrideText;
        }
    }

    static final class ActionOption {
        enum Kind {
            LAUNCH_COMPONENT,
            PASTE_TEXT,
            SYSTEM_CHOOSER
        }

        final Kind kind;
        final String label;
        final String subtitle;
        final String packageName;
        final String activityClass;
        final String action;
        final int userId;
        final String overrideText;

        ActionOption(Kind kind, String label, String subtitle, String packageName,
                     String activityClass, String action, int userId) {
            this(kind, label, subtitle, packageName, activityClass, action, userId, null);
        }

        ActionOption(Kind kind, String label, String subtitle, String packageName,
                     String activityClass, String action, int userId, String overrideText) {
            this.kind = Objects.requireNonNull(kind, "kind");
            this.label = Objects.requireNonNull(label, "label");
            this.subtitle = subtitle == null ? "" : subtitle;
            this.packageName = packageName;
            this.activityClass = activityClass;
            this.action = action;
            this.userId = userId;
            this.overrideText = overrideText;
        }
    }

    static final float EXIT_SLOP_DP = 12f;
    static final float EDGE_SCROLL_ZONE_DP = 56f;
    static final long MAX_SINGLE_FILE_BYTES = 64L * 1024L * 1024L;
    static final long MAX_CACHE_BYTES = 128L * 1024L * 1024L;

    private static final Pattern ACTIVITY_CLASS = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+");
    private static final Pattern MIME = Pattern.compile(
            "[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+*-]+");

    private TransferPolicy() {}

    /**
     * Returns true once the pointer leaves the source window bounds by at least slopPx.
     * Keeping in-window drags untouched preserves app-internal drag reordering.
     */
    static boolean hasExitedSourceBounds(float x, float y,
                                         float left, float top, float right, float bottom,
                                         float slopPx) {
        if (right <= left || bottom <= top) return false;
        float margin = Math.max(0f, slopPx);
        return x < left - margin || x > right + margin || y < top - margin || y > bottom + margin;
    }

    /** Returns -1 for left edge scroll, +1 for right edge scroll, 0 for interior. */
    static int edgeScrollDirection(float x, float sceneWidth, float edgeZonePx) {
        if (sceneWidth <= 0f || edgeZonePx <= 0f) return 0;
        if (x <= edgeZonePx) return -1;
        if (x >= sceneWidth - edgeZonePx) return 1;
        return 0;
    }

    static boolean canImport(String uri, String authority, String hostPackage) {
        if (!OneStepSharePolicy.isSafeShareUri(uri) || authority == null || authority.isEmpty()) return false;
        // Providers use <applicationId>.<suffix>. A sibling app such as .probe.files
        // can share the prefix without owning any of our providers.
        int separator = authority.lastIndexOf('.');
        String owner = separator < 0 ? authority : authority.substring(0, separator);
        return !authority.equals(hostPackage) && !owner.equals(hostPackage)
                && !TaskTerminationPolicy.isProtectedWorkbenchPackage(authority)
                && !TaskTerminationPolicy.isProtectedWorkbenchPackage(owner);
    }

    static boolean isValidActivityClass(String className) {
        return className != null && className.length() <= 300
                && ACTIVITY_CLASS.matcher(className).matches();
    }

    static String sanitizeMimeType(String raw, boolean hasStreams) {
        if (raw == null || raw.isEmpty()) return hasStreams ? "*/*" : "text/plain";
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        int semi = trimmed.indexOf(';');
        if (semi > 0) trimmed = trimmed.substring(0, semi).trim();
        if (trimmed.length() > 255 || !MIME.matcher(trimmed).matches()) {
            return hasStreams ? "*/*" : "text/plain";
        }
        return trimmed;
    }

    /** A mixed batch must never be advertised as the MIME type of just its first member. */
    static String commonMime(String previous, String next) {
        String current = sanitizeMimeType(next, true);
        if (previous == null || previous.equals(current)) return current;
        if (previous.startsWith("image/") && current.startsWith("image/")) return "image/*";
        return "*/*";
    }

    static TransferPayload.Kind classifyKind(List<String> uris, String mimeType, String text) {
        int count = uris == null ? 0 : uris.size();
        if (count == 0) return TransferPayload.Kind.TEXT;
        boolean image = mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/");
        if (image) return count > 1 ? TransferPayload.Kind.IMAGES : TransferPayload.Kind.IMAGE;
        return count > 1 ? TransferPayload.Kind.FILES : TransferPayload.Kind.FILE;
    }

    static String summarize(TransferPayload.Kind kind, String text, int count, String firstDisplayName) {
        if (kind == TransferPayload.Kind.TEXT) {
            String trimmed = text == null ? "" : text.trim().replaceAll("\\s+", " ");
            if (trimmed.length() <= 24) return trimmed.isEmpty() ? "文本内容" : trimmed;
            return trimmed.substring(0, 24) + "…";
        }
        if (count > 1) {
            return kind == TransferPayload.Kind.IMAGES ? (count + " 张图片") : (count + " 个文件");
        }
        if (firstDisplayName != null && !firstDisplayName.trim().isEmpty()) {
            String name = firstDisplayName.trim();
            if (!looksLikeOpaqueHash(name)) {
                return name.length() <= 24 ? name : name.substring(0, 21) + "…";
            }
        }
        return kind == TransferPayload.Kind.IMAGE ? "1 张图片" : "1 个文件";
    }

    private static boolean looksLikeOpaqueHash(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return base.length() >= 18 && base.matches("[0-9a-fA-FuU-]+");
    }

    /** A sender supplies metadata only. Never forward its path or directional overrides. */
    static String safeDisplayName(String raw) {
        if (raw == null || raw.length() > 255) return null;
        String leaf = raw.substring(1 + Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'))).trim();
        if (leaf.isEmpty() || leaf.equals(".") || leaf.equals("..")) return null;
        for (int i = 0; i < leaf.length(); i++) {
            char c = leaf.charAt(i);
            if (Character.isISOControl(c) || (c >= '\u202a' && c <= '\u202e')
                    || (c >= '\u2066' && c <= '\u2069')) return null;
        }
        return leaf;
    }

    static String inferExtension(String mimeType, String displayName) {
        if (displayName != null) {
            int dot = displayName.lastIndexOf('.');
            if (dot > 0 && dot < displayName.length() - 1) {
                String ext = displayName.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (ext.matches("[a-z0-9]{1,8}")) return ext;
            }
        }
        if (mimeType == null) return "bin";
        String lower = mimeType.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "image/jpeg":
            case "image/jpg": return "jpg";
            case "image/png": return "png";
            case "image/webp": return "webp";
            case "image/gif": return "gif";
            case "image/heif":
            case "image/heic": return "heic";
            case "video/mp4": return "mp4";
            case "video/quicktime": return "mov";
            case "audio/mpeg": return "mp3";
            case "audio/mp4": return "m4a";
            case "application/pdf": return "pdf";
            case "text/plain": return "txt";
            case "application/zip": return "zip";
            default:
                if (lower.startsWith("image/")) return "jpg";
                if (lower.startsWith("video/")) return "mp4";
                return "bin";
        }
    }

    static String mimeForFileName(String fileName) {
        if (fileName == null) return "application/octet-stream";
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".heic") || lower.endsWith(".heif")) return "image/heic";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt")) return "text/plain";
        if (lower.endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    /**
     * Builds the ordered drop-action menu (Preference B) for a target window.
     * Pure text offers direct paste first; all exported share activities in the target package
     * are listed with their real labels so multi-entry apps (WeChat/Weibo) are selectable.
     */
    static List<ActionOption> buildMenuOptions(TransferPayload payload, DropTarget target,
                                               List<ResolvedReceiver> receivers) {
        if (payload == null || payload.isEmpty() || target == null) return Collections.emptyList();
        List<ActionOption> options = new ArrayList<>();
        if (payload.isSingleText()) {
            options.add(new ActionOption(
                    ActionOption.Kind.PASTE_TEXT,
                    "直接粘贴到输入框",
                    target.kind == DropTarget.Kind.DOCK_APP ? "打开 " + target.label + " 后尝试粘贴，需有输入焦点"
                            : "复制并尝试粘贴，需先点过目标输入框",
                    target.packageName,
                    null,
                    null,
                    target.userId));
        }
        Set<String> seenActionKeys = new LinkedHashSet<>();
        boolean hasDirectReceiver = false;
        if (receivers != null) {
            // Order: VIEW (URL/Map) -> WEB_SEARCH/SEARCH -> PROCESS_TEXT -> SEND/SEND_MULTIPLE.
            List<ResolvedReceiver> ordered = new ArrayList<>(receivers.size());
            for (ResolvedReceiver r : receivers) {
                if (r != null && isAllowedReceiverForPayload(payload, target, r)) ordered.add(r);
            }
            ordered.sort((a, b) -> Integer.compare(actionPriority(a.action), actionPriority(b.action)));
            for (ResolvedReceiver receiver : ordered) {
                String dedupAction = OneStepSharePolicy.SEARCH.equals(receiver.action)
                        ? OneStepSharePolicy.WEB_SEARCH : receiver.action;
                String key = dedupAction + "#" + receiver.activityClass + "#"
                        + (receiver.overrideText == null ? "" : receiver.overrideText);
                if (!seenActionKeys.add(key)) continue;
                hasDirectReceiver = true;
                String label = receiver.label.isEmpty() ? defaultActionLabel(receiver.action, target.label) : receiver.label;
                options.add(new ActionOption(
                        ActionOption.Kind.LAUNCH_COMPONENT,
                        label,
                        target.kind == DropTarget.Kind.DOCK_APP ? "打开 " + target.label + " 并传入内容"
                                : subtitleForAction(receiver.action, receiver.overrideText),
                        receiver.packageName,
                        receiver.activityClass,
                        receiver.action,
                        target.userId,
                        receiver.overrideText));
            }
        }
        if (options.isEmpty() && payload.hasText()) {
            options.add(new ActionOption(
                    ActionOption.Kind.PASTE_TEXT,
                    "复制并粘贴文本",
                    "尝试粘贴附带文字，需先点过目标输入框",
                    target.packageName,
                    null,
                    null,
                    target.userId));
        }
        if (!hasDirectReceiver || payload.isMultiple()) {
            options.add(new ActionOption(
                    ActionOption.Kind.SYSTEM_CHOOSER,
                    "系统分享…",
                    payload.isMultiple() ? "不支持批量时，也可在暂存架逐项发送" : target.label + " 未公开直接接收入口",
                    target.packageName,
                    null,
                    payload.shareAction(),
                    target.userId));
        }
        return Collections.unmodifiableList(options);
    }

    private static boolean isAllowedReceiverForPayload(TransferPayload payload, DropTarget target,
                                                       ResolvedReceiver receiver) {
        if (!target.packageName.equals(receiver.packageName)) return false;
        if (!isValidActivityClass(receiver.activityClass)) return false;
        if (payload.shareAction().equals(receiver.action)) return true;
        if (payload.isSingleText()) {
            if (OneStepSharePolicy.WEB_SEARCH.equals(receiver.action)
                    || OneStepSharePolicy.SEARCH.equals(receiver.action)
                    || OneStepSharePolicy.PROCESS_TEXT.equals(receiver.action)) {
                return true;
            }
            if (OneStepSharePolicy.VIEW.equals(receiver.action)) {
                String uri = receiver.overrideText != null ? receiver.overrideText : payload.text;
                return OneStepSharePolicy.isSafeViewUri(uri);
            }
        }
        return false;
    }

    private static int actionPriority(String action) {
        if (OneStepSharePolicy.VIEW.equals(action)) return 0;
        if (OneStepSharePolicy.WEB_SEARCH.equals(action) || OneStepSharePolicy.SEARCH.equals(action)) return 1;
        if (OneStepSharePolicy.PROCESS_TEXT.equals(action)) return 2;
        return 3;
    }

    private static String defaultActionLabel(String action, String targetLabel) {
        if (OneStepSharePolicy.VIEW.equals(action)) return "在 " + targetLabel + " 打开";
        if (OneStepSharePolicy.WEB_SEARCH.equals(action) || OneStepSharePolicy.SEARCH.equals(action)) {
            return "用 " + targetLabel + " 搜索";
        }
        if (OneStepSharePolicy.PROCESS_TEXT.equals(action)) return "用 " + targetLabel + " 处理文本";
        return "发送到 " + targetLabel;
    }

    private static String subtitleForAction(String action, String overrideText) {
        if (OneStepSharePolicy.VIEW.equals(action)) {
            if (overrideText != null && overrideText.toLowerCase(Locale.ROOT).startsWith("geo:")) {
                return "在地图窗口中搜索地点";
            }
            return "在当前窗口直接打开链接";
        }
        if (OneStepSharePolicy.WEB_SEARCH.equals(action) || OneStepSharePolicy.SEARCH.equals(action)) {
            return "在当前窗口直接搜索文字";
        }
        if (OneStepSharePolicy.PROCESS_TEXT.equals(action)) {
            return "在当前窗口处理所选文字";
        }
        return "在当前窗口打开";
    }

    /** Selects the best hit target from candidate rectangles, preferring topmost (later in list). */
    static DropTarget hitTest(List<DropTarget> targets, float x, float y, String excludeSourceWindowId) {
        if (targets == null || targets.isEmpty()) return null;
        for (int i = targets.size() - 1; i >= 0; i--) {
            DropTarget candidate = targets.get(i);
            if (candidate == null) continue;
            if (excludeSourceWindowId != null && excludeSourceWindowId.equals(candidate.windowId)) continue;
            if (candidate.contains(x, y)) return candidate;
        }
        return null;
    }
}
