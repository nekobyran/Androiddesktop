package cn.paperfly.workbench;

import cn.paperfly.workbench.model.NotificationTargets.Target;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Main-thread, session-only index. One shortcut per app/user, no message bodies or launch intents. */
final class NotificationRoutes {
    record Window(int id, int display, String name) {}
    record Route(Target target, Window window, String key, long posted, String token) {
        boolean matches(Window current) {
            return current != null && current.id == window.id && current.display == window.display;
        }
    }
    /** A selection can finish before its window has entered the viewport or resumed. */
    static final class Opening {
        private enum Phase { WAITING_FOR_HOST, SELECTING, WAITING_FOR_FOCUS, RESOLVING }
        private static final int MAX_SELECTION_RETRIES = 2;
        final Route route;
        private Phase phase = Phase.WAITING_FOR_HOST;
        private int selectionRetries;
        private int selectionAttempt;

        Opening(Route route) { this.route = route; }

        boolean isWaitingForHost() {
            return phase == Phase.WAITING_FOR_HOST;
        }

        int selectionAttempt() {
            return selectionAttempt;
        }

        boolean matchesSelectionAttempt(int attempt) {
            return attempt > 0 && attempt == selectionAttempt;
        }

        boolean beginSelection() {
            if (phase != Phase.WAITING_FOR_HOST) return false;
            phase = Phase.SELECTING;
            selectionAttempt++;
            return true;
        }

        boolean resetSelection() {
            if (phase != Phase.SELECTING || selectionRetries >= MAX_SELECTION_RETRIES) return false;
            selectionRetries++;
            phase = Phase.WAITING_FOR_HOST;
            return true;
        }

        boolean onHostPaused() {
            return phase != Phase.SELECTING || resetSelection();
        }

        void selected() {
            if (phase == Phase.SELECTING) phase = Phase.WAITING_FOR_FOCUS;
        }

        boolean beginResolve(int focusedId, int display) {
            if (phase != Phase.WAITING_FOR_FOCUS || route.window.id != focusedId
                    || route.window.display != display) return false;
            phase = Phase.RESOLVING;
            return true;
        }
    }

    /**
     * Main-thread-only prefetch coordinator keyed by route token. Supports cancelling an in-flight
     * or completed prefetch when an opening attempt ends without touching the underlying route.
     */
    static final class PrefetchStore<T> {
        static final class Ticket<T> {
            final Route route;
            boolean done;
            boolean canceled;
            T value;
            Consumer<T> waiter;

            Ticket(Route route) { this.route = route; }
        }

        private final Map<String, Ticket<T>> entries = new HashMap<>();

        /** Returns a new ticket if a fetch should be launched, or null if one is already active/ready. */
        Ticket<T> begin(Route route) {
            if (route == null) return null;
            Ticket<T> existing = entries.get(route.token());
            if (existing != null && existing.route == route && !existing.canceled) return null;
            Ticket<T> created = new Ticket<>(route);
            entries.put(route.token(), created);
            return created;
        }

        /** Completes a previously created ticket on the main thread. */
        void complete(Ticket<T> ticket, T value, Predicate<Route> stillLive, Predicate<Route> consumeRoute) {
            if (ticket == null) return;
            ticket.done = true;
            ticket.value = value;
            if (ticket.canceled || entries.get(ticket.route.token()) != ticket) {
                entries.remove(ticket.route.token(), ticket);
                return;
            }
            if (ticket.waiter != null) {
                Consumer<T> waiter = ticket.waiter;
                ticket.waiter = null;
                entries.remove(ticket.route.token(), ticket);
                boolean live = stillLive.test(ticket.route) && consumeRoute.test(ticket.route);
                waiter.accept(live ? value : null);
                return;
            }
            if (!stillLive.test(ticket.route)) {
                entries.remove(ticket.route.token(), ticket);
            }
        }

        /**
         * Consumes a completed prefetch immediately or attaches {@code done} to an in-flight fetch.
         * Returns {@code true} if handled, or {@code false} if caller should fall back to a fresh fetch.
         */
        boolean resolve(Route route, Consumer<T> done, Predicate<Route> consumeRoute) {
            if (route == null) return false;
            Ticket<T> ticket = entries.get(route.token());
            if (ticket == null || ticket.route != route || ticket.canceled) return false;
            if (ticket.done) {
                entries.remove(route.token(), ticket);
                boolean live = consumeRoute.test(route);
                done.accept(live ? ticket.value : null);
            } else {
                Consumer<T> previous = ticket.waiter;
                ticket.waiter = done;
                if (previous != null) previous.accept(null);
            }
            return true;
        }

        /** Cancels and releases any prefetch for {@code route} without removing the route itself. */
        void cancel(Route route) {
            if (route == null) return;
            Ticket<T> ticket = entries.remove(route.token());
            if (ticket != null) cancelTicket(ticket);
        }

        void prune(Predicate<Route> stillLive) {
            if (entries.isEmpty()) return;
            Iterator<Map.Entry<String, Ticket<T>>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                Ticket<T> ticket = it.next().getValue();
                if (!stillLive.test(ticket.route)) {
                    it.remove();
                    cancelTicket(ticket);
                }
            }
        }

        void clear() {
            if (entries.isEmpty()) return;
            Iterator<Map.Entry<String, Ticket<T>>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                Ticket<T> ticket = it.next().getValue();
                it.remove();
                cancelTicket(ticket);
            }
        }

        boolean isEmpty() { return entries.isEmpty(); }

        private void cancelTicket(Ticket<T> ticket) {
            ticket.canceled = true;
            ticket.value = null;
            if (ticket.waiter != null) {
                Consumer<T> waiter = ticket.waiter;
                ticket.waiter = null;
                waiter.accept(null);
            }
        }
    }

    private final Map<Target, Route> routes = new HashMap<>();

    Route offer(Target target, Window window, String key, long posted) {
        Route route = new Route(target, window, key, posted, UUID.randomUUID().toString());
        routes.put(target, route);
        return route;
    }

    Route find(String token) {
        for (Route route : routes.values()) if (route.token.equals(token)) return route;
        return null;
    }

    boolean remove(Route route) {
        return routes.remove(route.target, route);
    }

    void withdraw(Predicate<Route> condition, Consumer<Route> cancel) {
        routes.values().removeIf(route -> {
            if (!condition.test(route)) return false;
            cancel.accept(route);
            return true;
        });
    }

    boolean isEmpty() { return routes.isEmpty(); }
}
