package cn.paperfly.workbench;

import java.util.Objects;
import java.util.UUID;

/**
 * Process-local, one-shot, TTL-bound handoff for validated URL scheme commands.
 * Exported Activities only pass an unpredictable random token through Intents, so external
 * callers can never forge internal command/component extras or replay consumed commands across
 * Activity recreation.
 */
final class WorkbenchUriDispatch {
    static final class Pending {
        final String token;
        final WorkbenchUriPolicy.Command command;
        final String referrerPackage;
        final String resolvedComponent;
        final boolean allowDeferredCurrentLookup;
        final long createdAtUptimeMs;

        Pending(String token, WorkbenchUriPolicy.Command command, String referrerPackage,
                String resolvedComponent, boolean allowDeferredCurrentLookup, long createdAtUptimeMs) {
            this.token = Objects.requireNonNull(token, "token");
            this.command = Objects.requireNonNull(command, "command");
            this.referrerPackage = referrerPackage;
            this.resolvedComponent = resolvedComponent;
            this.allowDeferredCurrentLookup = allowDeferredCurrentLookup;
            this.createdAtUptimeMs = createdAtUptimeMs;
        }
    }

    private static final WorkbenchUriDispatch SHARED = new WorkbenchUriDispatch();
    private Pending current;

    WorkbenchUriDispatch() {}

    static WorkbenchUriDispatch shared() {
        return SHARED;
    }

    synchronized String issue(WorkbenchUriPolicy.Command command,
                              String referrerPackage,
                              String resolvedComponent,
                              boolean allowDeferredCurrentLookup,
                              long nowUptimeMs) {
        Objects.requireNonNull(command, "command");
        String token = UUID.randomUUID().toString();
        current = new Pending(token, command, referrerPackage, resolvedComponent,
                allowDeferredCurrentLookup, nowUptimeMs);
        return token;
    }

    synchronized Pending peek(String token, long nowUptimeMs) {
        if (token == null || token.isEmpty() || current == null) return null;
        if (WorkbenchUriPolicy.isExpired(current.createdAtUptimeMs, nowUptimeMs)) {
            current = null;
            return null;
        }
        return token.equals(current.token) ? current : null;
    }

    synchronized Pending consume(String token, long nowUptimeMs) {
        Pending matched = peek(token, nowUptimeMs);
        if (matched == null) return null;
        current = null;
        return matched;
    }

    synchronized void cancel(String token) {
        if (token != null && current != null && token.equals(current.token)) {
            current = null;
        }
    }

    synchronized void clear() {
        current = null;
    }
}
