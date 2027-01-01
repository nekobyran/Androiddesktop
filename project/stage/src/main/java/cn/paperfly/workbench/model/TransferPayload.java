package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Immutable payload representing content dragged or relayed between live workspace windows. */
public final class TransferPayload {
    public enum Kind {
        TEXT,
        IMAGE,
        IMAGES,
        FILE,
        FILES
    }

    public static final int MAX_URIS = 9;
    public static final int MAX_TEXT_LENGTH = 128 * 1024;
    public static final String ACTION_SEND = "android.intent.action.SEND";
    public static final String ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE";

    public final String id;
    public final Kind kind;
    public final String mimeType;
    public final String text;
    public final List<String> uris;
    public final String summary;
    public final String sourcePackage;
    public final String sourceWindowId;

    public TransferPayload(String id, Kind kind, String mimeType, String text,
                           List<String> uris, String summary,
                           String sourcePackage, String sourceWindowId) {
        this.id = Objects.requireNonNull(id, "id");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.mimeType = mimeType == null || mimeType.isEmpty() ? "*/*" : mimeType;
        this.text = text;
        if (uris == null || uris.isEmpty()) {
            this.uris = Collections.emptyList();
        } else {
            int limit = Math.min(uris.size(), MAX_URIS);
            List<String> copy = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                String u = uris.get(i);
                if (u != null && !u.isEmpty()) copy.add(u);
            }
            this.uris = Collections.unmodifiableList(copy);
        }
        this.summary = summary == null ? "" : summary;
        this.sourcePackage = sourcePackage;
        this.sourceWindowId = sourceWindowId;
    }

    public boolean hasStreams() {
        return !uris.isEmpty();
    }

    public boolean hasText() {
        return text != null && !text.trim().isEmpty();
    }

    public boolean isSingleText() {
        return !hasStreams() && hasText();
    }

    public boolean isMultiple() {
        return uris.size() > 1;
    }

    public int itemCount() {
        return hasStreams() ? uris.size() : (hasText() ? 1 : 0);
    }

    public String shareAction() {
        return isMultiple() ? ACTION_SEND_MULTIPLE : ACTION_SEND;
    }

    public String[] uriArray() {
        return uris.isEmpty() ? new String[0] : uris.toArray(new String[0]);
    }

    public boolean isEmpty() {
        return !hasStreams() && !hasText();
    }
}
