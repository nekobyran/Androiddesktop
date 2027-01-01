package cn.paperfly.workbench;

import cn.paperfly.workbench.model.AppTarget;
import java.util.UUID;

/** The exported launcher can forward a ticket, never choose an app or replay a previous entry. */
final class GestureEntry {
    private static final long MAX_AGE_MS = 10_000;
    private String ticket;
    private AppTarget app;
    private long issuedAt;

    synchronized String prepare(String component, long now) {
        // A subsequent desktop gesture also supersedes any unconsumed app request.
        app = component == null ? null : new AppTarget(component);
        issuedAt = now;
        ticket = app == null ? null : UUID.randomUUID().toString();
        return ticket;
    }

    synchronized AppTarget take(String requested, long now) {
        if (ticket == null || !ticket.equals(requested)) return null;
        AppTarget result = app;
        ticket = null;
        app = null;
        return now >= issuedAt && now - issuedAt <= MAX_AGE_MS ? result : null;
    }
}
