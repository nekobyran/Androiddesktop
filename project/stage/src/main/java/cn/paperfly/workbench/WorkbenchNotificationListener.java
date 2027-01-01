package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.UserHandle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import cn.paperfly.workbench.NotificationRoutes.PrefetchStore;
import cn.paperfly.workbench.NotificationRoutes.Route;
import cn.paperfly.workbench.NotificationRoutes.Window;
import cn.paperfly.workbench.model.NotificationTargets.Target;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** System callbacks and route ownership stay on main. Notification IPC is serialized off the UI thread. */
public final class WorkbenchNotificationListener extends NotificationListenerService {
    static final String CHANNEL = "workbench_messages";
    private static final String TAG = "workbench.open";
    private static final String OPEN = "cn.paperfly.workbench.OPEN_NOTIFICATION";
    private static final String TOKEN = "route_token";
    // ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE (API 36, above compileSdk 34).
    private static final int ALLOW_IF_VISIBLE = 4;
    private static final Executor IO = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private static WorkbenchNotificationListener connected;
    private final NotificationRoutes routes = new NotificationRoutes();
    private final PrefetchStore<PendingIntent> prefetches = new PrefetchStore<>();
    private NotificationManager manager;
    private boolean channelCreated;

    @Override public void onListenerConnected() {
        if (Build.VERSION.SDK_INT < 31) return;
        if (connected != null) connected.detach();
        manager = getSystemService(NotificationManager.class);
        connected = this;
        clearOrphans(this);
    }

    // A previous process can die before dismissal. The listener may not have rebound on a cold tap.
    static void clearOrphans(Context context) {
        if (connected != null && !connected.routes.isEmpty()) return;
        NotificationManager notifications = context.getApplicationContext().getSystemService(NotificationManager.class);
        IO.execute(() -> {
            try {
                for (StatusBarNotification own : notifications.getActiveNotifications()) {
                    if (TAG.equals(own.getTag())) notifications.cancel(TAG, own.getId());
                }
            } catch (RuntimeException ignored) { /* access can be revoked during connection */ }
        });
    }

    @Override public void onListenerDisconnected() { detach(); }

    @Override public void onDestroy() {
        detach();
        super.onDestroy();
    }

    private void detach() {
        if (connected != this) return;
        clear();
        connected = null;
    }

    static void clear() {
        if (connected != null) {
            connected.routes.withdraw(route -> true, connected::cancelAndDrop);
            connected.prefetches.clear();
        }
    }

    static boolean discard(Route route) {
        if (connected == null || !connected.routes.remove(route)) return false;
        connected.cancelAndDrop(route);
        return true;
    }

    static void prune(StageActivity stage) {
        if (connected != null && !connected.routes.isEmpty() && stage == StageActivity.notificationHost()) {
            connected.routes.withdraw(route -> !route.matches(stage.notificationWindow(route.target())),
                    connected::cancelAndDrop);
        }
    }

    @Override public void onNotificationPosted(StatusBarNotification source) {
        if (connected != this || source == null || getPackageName().equals(source.getPackageName())) return;
        StageActivity stage = StageActivity.notificationHost();
        if (stage == null) return;
        Target target = stage.notificationTarget(source.getPackageName(), source.getUserId());
        if (target == null) return;
        Window window = stage.notificationWindow(target);
        if (window == null) {
            routes.withdraw(route -> route.target().equals(target), this::cancelAndDrop);
            return;
        }
        if (activityIntent(source, target) == null) {
            routes.withdraw(route -> route.key().equals(source.getKey()), this::cancelAndDrop);
            return;
        }
        Route route = routes.offer(target, window, source.getKey(), source.getPostTime());
        prefetches.prune(r -> routes.find(r.token()) == r);
        IO.execute(() -> publish(route));
    }

    private static PendingIntent activityIntent(StatusBarNotification source, Target target) {
        if (Build.VERSION.SDK_INT < 31 || source.isOngoing() || !source.isClearable()
                || !target.packageName().equals(source.getPackageName()) || source.getUserId() != target.userId()
                || !source.getUser().equals(UserHandle.getUserHandleForUid(source.getUid()))) return null;
        Notification message = source.getNotification();
        if ((message.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_FOREGROUND_SERVICE)) != 0
                || message.fullScreenIntent != null) return null;
        PendingIntent action = message.contentIntent;
        return action != null && action.isActivity() && action.getCreatorUid() == source.getUid()
                && source.getUser().equals(action.getCreatorUserHandle())
                && target.packageName().equals(action.getCreatorPackage()) ? action : null;
    }

    @Override public void onNotificationRemoved(StatusBarNotification source) {
        if (connected != this || source == null || routes.isEmpty()) return;
        if (getPackageName().equals(source.getPackageName())) {
            if (TAG.equals(source.getTag()) && source.getNotification().extras != null) {
                Route dismissed = routes.find(source.getNotification().extras.getString(TOKEN));
                if (dismissed != null) {
                    routes.remove(dismissed);
                    prefetches.cancel(dismissed);
                }
            }
            return;
        }
        routes.withdraw(route -> route.key().equals(source.getKey()) && route.posted() <= source.getPostTime(),
                this::cancelAndDrop);
    }

    private void cancelAndDrop(Route route) {
        prefetches.cancel(route);
        cancel(route);
    }

    private void cancel(Route route) {
        IO.execute(() -> {
            try { manager.cancel(TAG, route.window().id()); }
            catch (RuntimeException ignored) { /* a revoked shortcut cannot be used again */ }
        });
    }

    @SuppressLint("MissingPermission")
    private void publish(Route route) {
        try {
            if (!channelCreated) {
                NotificationChannel channel = new NotificationChannel(CHANNEL, "在工作台打开", NotificationManager.IMPORTANCE_LOW);
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
                channelCreated = true;
            }
            if (!manager.areNotificationsEnabled()) {
                getMainExecutor().execute(() -> {
                    routes.remove(route);
                    prefetches.cancel(route);
                });
                return;
            }
            Intent open = new Intent(this, StageActivity.class).setAction(OPEN).setIdentifier(route.token())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
            PendingIntent click = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
            Bundle extras = new Bundle();
            extras.putString(TOKEN, route.token());
            Notification shortcut = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_tile_workbench)
                    .setContentTitle("在工作台打开 · " + route.window().name())
                    .setContentText("跳到已有窗口，打开最新消息")
                    .setContentIntent(click).addExtras(extras)
                    .setLocalOnly(true).setVisibility(Notification.VISIBILITY_SECRET)
                    .setOnlyAlertOnce(true).setShowWhen(false).build();
            manager.notify(TAG, route.window().id(), shortcut);
        } catch (RuntimeException denied) {
            getMainExecutor().execute(() -> { if (routes.remove(route)) cancelAndDrop(route); });
        }
    }

    static String token(Intent intent) {
        return intent != null && OPEN.equals(intent.getAction()) ? intent.getIdentifier() : null;
    }

    static Route find(String token) {
        return connected == null ? null : connected.routes.find(token);
    }

    /** Starts fetching the source PendingIntent in parallel with rail wake/selection. */
    static void prefetch(Route route) {
        WorkbenchNotificationListener listener = connected;
        if (listener == null || route == null || listener.routes.find(route.token()) != route) return;
        PrefetchStore.Ticket<PendingIntent> ticket = listener.prefetches.begin(route);
        if (ticket == null) return;
        IO.execute(() -> {
            PendingIntent action = listener.resolveCurrent(route);
            listener.getMainExecutor().execute(() -> listener.prefetches.complete(
                    ticket, action,
                    r -> connected == listener && listener.routes.find(r.token()) == r,
                    WorkbenchNotificationListener::discard));
        });
    }

    /** Releases any prefetched PendingIntent for this opening attempt without removing a live route. */
    static void cancelPrefetch(Route route) {
        if (connected != null && route != null) connected.prefetches.cancel(route);
    }

    static void resolve(Route route, Consumer<PendingIntent> done) {
        WorkbenchNotificationListener listener = connected;
        if (listener == null || route == null || listener.routes.find(route.token()) != route) {
            done.accept(null);
            return;
        }
        if (listener.prefetches.resolve(route, done, WorkbenchNotificationListener::discard)) {
            return;
        }
        IO.execute(() -> {
            PendingIntent action = listener.resolveCurrent(route);
            listener.getMainExecutor().execute(() -> {
                boolean live = connected == listener && discard(route);
                done.accept(live ? action : null);
            });
        });
    }

    private PendingIntent resolveCurrent(Route route) {
        try {
            StatusBarNotification[] active = getActiveNotifications(new String[]{route.key()});
            if (active != null && active.length == 1 && route.key().equals(active[0].getKey())
                    && route.posted() == active[0].getPostTime()) return activityIntent(active[0], route.target());
        } catch (RuntimeException ignored) { /* notification access disappeared */ }
        return null;
    }

    @SuppressLint("WrongConstant")
    static boolean send(StageActivity stage, PendingIntent action, int display) {
        if (action == null || display <= 0) return false;
        try {
            ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(display);
            if (Build.VERSION.SDK_INT >= 34) {
                options.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36
                        ? ALLOW_IF_VISIBLE : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            }
            action.send(stage, 0, null, null, null, null, options.toBundle());
            return true;
        } catch (PendingIntent.CanceledException | RuntimeException unavailable) {
            return false;
        }
    }
}
