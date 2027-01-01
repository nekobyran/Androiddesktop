package cn.paperfly.workbench;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Converts a user's drop into a typed delivery plan. Also defines the service's input allowlist. */
final class OneStepSharePolicy {
    static final String SEND = "android.intent.action.SEND";
    static final String SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE";
    static final String WEB_SEARCH = "android.intent.action.WEB_SEARCH";
    static final String SEARCH = "android.intent.action.SEARCH";
    static final String PROCESS_TEXT = "android.intent.action.PROCESS_TEXT";
    static final String VIEW = "android.intent.action.VIEW";

    private static final int MAX_URI_LENGTH = 4096;
    private static final String ANY_MIME = "*/*";
    private static final String TEXT_MIME = "text/plain";
    private static final String IMAGE_MIME = "image/*";
    private static final String TOKEN = "[A-Za-z0-9!#$%&'+.^_`{|}~-]{1,127}";
    private static final Pattern MIME_TYPE = Pattern.compile(TOKEN + "/(?:" + TOKEN + "|\\*)");
    private static final Pattern CONTENT_AUTHORITY = Pattern.compile("[A-Za-z0-9_.-]+");

    enum DeliveryMode { INTENT_SEND, INTENT_SEND_MULTIPLE, INTENT_WEB_SEARCH, CLIPBOARD_PASTE, SYSTEM_CHOOSER }
    enum TargetKind { APP, PRIMARY_WINDOW, ACTION_PASTE, ACTION_SYSTEM_SHARE }

    static final class TargetAppCapability {
        final String packageName;
        final String label;
        final int userId;
        final boolean supportsSendText;
        final boolean supportsSendImage;
        final boolean supportsSendMultipleImages;
        final boolean supportsSendFile;
        final boolean supportsWebSearch;

        TargetAppCapability(String packageName, String label, int userId, boolean supportsSendText,
                            boolean supportsSendImage, boolean supportsSendMultipleImages,
                            boolean supportsSendFile, boolean supportsWebSearch) {
            this.packageName = packageName;
            this.label = label;
            this.userId = userId;
            this.supportsSendText = supportsSendText;
            this.supportsSendImage = supportsSendImage;
            this.supportsSendMultipleImages = supportsSendMultipleImages;
            this.supportsSendFile = supportsSendFile;
            this.supportsWebSearch = supportsWebSearch;
        }
    }

    static final class DeliveryPlan {
        final DeliveryMode primaryMode;
        final DeliveryMode fallbackMode;
        final String intentAction;
        final String mimeType;
        final String text;
        final List<String> uris;
        final String actionLabel;
        final boolean needsUriGrant;
        final boolean focusTargetAfter;

        private DeliveryPlan(DeliveryMode primaryMode, DeliveryMode fallbackMode, String intentAction,
                             String mimeType, String text, List<String> uris, String actionLabel) {
            this.primaryMode = primaryMode;
            this.fallbackMode = fallbackMode;
            this.intentAction = intentAction;
            this.mimeType = mimeType;
            this.text = text;
            this.uris = Collections.unmodifiableList(new ArrayList<>(uris));
            this.actionLabel = actionLabel;
            needsUriGrant = !uris.isEmpty() && primaryMode != DeliveryMode.CLIPBOARD_PASTE;
            focusTargetAfter = primaryMode != DeliveryMode.SYSTEM_CHOOSER;
        }
    }

    static DeliveryPlan plan(List<OneStepTrayState.TrayItem> items, TargetKind targetKind,
                             TargetAppCapability target, boolean preferPaste) {
        if (items == null || items.isEmpty() || targetKind == null) return null;

        Map<String, OneStepTrayState.TrayItem> streams = new LinkedHashMap<>();
        List<String> texts = new ArrayList<>();
        for (OneStepTrayState.TrayItem item : items) {
            if (item == null) continue;
            if (isSafeShareUri(item.contentUri)) streams.putIfAbsent(item.contentUri, item);
            if (item.hasText() && !item.text.trim().isEmpty()) texts.add(item.text);
        }
        if (streams.isEmpty() && texts.isEmpty()) return null;

        String text = texts.isEmpty() ? null : String.join("\n", texts);
        List<String> uris = new ArrayList<>(streams.keySet());
        boolean imagesOnly = !uris.isEmpty();
        for (OneStepTrayState.TrayItem item : streams.values()) imagesOnly &= item.isVisual();
        String mimeType = uris.isEmpty() ? TEXT_MIME : imagesOnly ? IMAGE_MIME
                : uris.size() == 1 ? sanitizeMimeType(streams.values().iterator().next().mimeType) : ANY_MIME;

        String label = targetLabel(target);
        boolean primary = targetKind == TargetKind.PRIMARY_WINDOW;
        if (targetKind == TargetKind.ACTION_SYSTEM_SHARE) return chooser(mimeType, text, uris);
        if (preferPaste || targetKind == TargetKind.ACTION_PASTE) {
            return paste(mimeType, text, uris, label, primary, null);
        }
        if (target == null) {
            return primary ? paste(mimeType, text, uris, label, true, null) : chooser(mimeType, text, uris);
        }

        if (uris.isEmpty() && !primary && prefersSearch(target, label)) {
            return new DeliveryPlan(DeliveryMode.INTENT_WEB_SEARCH, DeliveryMode.CLIPBOARD_PASTE,
                    WEB_SEARCH, TEXT_MIME, text, uris, "用 " + label + " 搜索");
        }

        String sendLabel = primary ? "发送到当前应用" : appSendLabel(target, label);
        if (uris.size() > 1 && imagesOnly && target.supportsSendMultipleImages) {
            return new DeliveryPlan(DeliveryMode.INTENT_SEND_MULTIPLE, DeliveryMode.SYSTEM_CHOOSER,
                    SEND_MULTIPLE, mimeType, text, uris, sendLabel);
        }

        boolean supportsSingle = uris.isEmpty() ? target.supportsSendText
                : imagesOnly ? target.supportsSendImage : uris.size() == 1 && target.supportsSendFile;
        if (supportsSingle) {
            DeliveryMode fallback = uris.size() > 1 ? DeliveryMode.SYSTEM_CHOOSER : DeliveryMode.CLIPBOARD_PASTE;
            List<String> sentUris = uris.size() > 1 ? uris.subList(0, 1) : uris;
            return new DeliveryPlan(DeliveryMode.INTENT_SEND, fallback, SEND, mimeType, text, sentUris, sendLabel);
        }

        if (!primary && uris.size() > 1) return chooser(mimeType, text, uris);
        return paste(mimeType, text, uris, label, primary,
                uris.isEmpty() ? null : DeliveryMode.SYSTEM_CHOOSER);
    }

    private static DeliveryPlan chooser(String mimeType, String text, List<String> uris) {
        return new DeliveryPlan(DeliveryMode.SYSTEM_CHOOSER, null, uris.size() > 1 ? SEND_MULTIPLE : SEND,
                mimeType, text, uris, "系统分享");
    }

    private static DeliveryPlan paste(String mimeType, String text, List<String> uris, String label,
                                      boolean primary, DeliveryMode fallback) {
        String caption = primary ? "粘贴到输入框" : label.isEmpty() ? "复制并粘贴" : "粘贴到 " + label;
        return new DeliveryPlan(DeliveryMode.CLIPBOARD_PASTE, fallback, null, mimeType, text, uris, caption);
    }

    private static String targetLabel(TargetAppCapability target) {
        if (target == null) return "";
        if (target.label != null && !target.label.trim().isEmpty()) return target.label.trim();
        return target.packageName != null ? target.packageName : "";
    }

    private static boolean prefersSearch(TargetAppCapability target, String label) {
        if (!target.supportsWebSearch) return false;
        return !target.supportsSendText || containsAny(semantics(target, label), "浏览器", "搜索", "夸克", "百度",
                "豆包", "通义", "browser", "chrome", "firefox", "microsoft.emmx", "samsung.android.sbrowser",
                "opera", "duckduckgo", "brave", "quark", "search", "perplexity", "chatgpt", "deepseek", "gemini", "claude");
    }

    private static String appSendLabel(TargetAppCapability target, String label) {
        boolean save = containsAny(semantics(target, label), "笔记", "便签", "备忘录", "notepad", "notion",
                "onenote", "obsidian", "evernote", "goodnotes", "google.android.keep", ".notes", " notes");
        return (save ? "保存到 " : "发送到 ") + label;
    }

    private static String semantics(TargetAppCapability target, String label) {
        return (" " + label + " " + target.packageName).toLowerCase(Locale.ROOT);
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) return true;
        }
        return false;
    }

    static boolean isAllowedShareAction(String action) {
        return SEND.equals(action) || SEND_MULTIPLE.equals(action) || WEB_SEARCH.equals(action);
    }

    static boolean isAllowedTransferAction(String action, String text, String[] uris) {
        if (isAllowedShareAction(action)) return true;
        int count = uris == null ? 0 : uris.length;
        if (count != 0) return false;
        if (SEARCH.equals(action) || PROCESS_TEXT.equals(action)) {
            return text != null && !text.trim().isEmpty();
        }
        if (VIEW.equals(action)) {
            return isSafeViewUri(text);
        }
        return false;
    }

    static boolean isSafeViewUri(String raw) {
        if (raw == null || raw.length() > MAX_URI_LENGTH) return false;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.isWhitespace(c) || Character.isSpaceChar(c))) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("geo:")) {
            return trimmed.length() > 4 && !lower.contains("javascript:");
        }
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        try {
            URI parsed = new URI(trimmed);
            String host = parsed.getHost();
            return host != null && !host.isEmpty();
        } catch (URISyntaxException invalid) {
            return false;
        }
    }

    static boolean isSafeShareUri(String uri) {
        if (uri == null || uri.length() > MAX_URI_LENGTH || !uri.startsWith("content://")) return false;
        if (uri.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.isWhitespace(c) || Character.isSpaceChar(c))) return false;
        try {
            URI parsed = new URI(uri);
            String authority = parsed.getRawAuthority();
            // Android treats a user prefix in an authority as a cross-user provider reference.
            return authority != null && CONTENT_AUTHORITY.matcher(authority).matches()
                    && !hasControl(parsed.getPath()) && !hasControl(parsed.getQuery()) && !hasControl(parsed.getFragment());
        } catch (URISyntaxException invalid) {
            return false;
        }
    }

    private static boolean hasControl(String value) {
        return value != null && value.codePoints().anyMatch(Character::isISOControl);
    }

    static String sanitizeMimeType(String mimeType) {
        if (mimeType == null || mimeType.length() > 255) return ANY_MIME;
        if (ANY_MIME.equals(mimeType)) return ANY_MIME;
        return MIME_TYPE.matcher(mimeType).matches() ? mimeType.toLowerCase(Locale.ROOT) : ANY_MIME;
    }
}
