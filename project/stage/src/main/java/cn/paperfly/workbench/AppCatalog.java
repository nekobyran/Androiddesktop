package cn.paperfly.workbench;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.icu.text.Transliterator;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Process-local launcher directory. Labels, search keys, and visible icons publish independently. */
final class AppCatalog {
    interface Observer {
        void directoryChanged(Snapshot snapshot);
        void iconChanged(String component);
        void installDatesChanged();
    }

    enum State { LOADING, READY, FAILED }

    static final class Entry {
        final String name, component, packageName, nameKey, section, searchKey, key;
        final int userId;

        Entry(String name, String component, String packageName, String romanized) {
            this(name,component,packageName,romanized,0);
        }

        Entry(String name, String component, String packageName, String romanized, int userId) {
            this.name = name;
            this.component = component;
            this.packageName = packageName;
            this.userId = userId;
            key = userId + ":" + component;
            nameKey = romanized.toUpperCase(Locale.ROOT).trim();
            section = !nameKey.isEmpty() && nameKey.charAt(0) >= 'A' && nameKey.charAt(0) <= 'Z'
                    ? nameKey.substring(0, 1) : "#";
            searchKey = AppSearchIndex.buildSearchKey(name, packageName, nameKey);
        }
    }

    static boolean appendDistinct(List<Entry> entries, Set<String> seen, Entry entry) {
        if (!seen.add(entry.userId + ":" + entry.packageName + "\0" + entry.name)) return false;
        entries.add(entry);
        return true;
    }

    static final class Snapshot {
        final List<Entry> entries;
        final State state;
        final boolean indexing;

        Snapshot(List<Entry> entries, State state, boolean indexing) {
            this.entries = entries;
            this.state = state;
            this.indexing = indexing;
        }

        Snapshot withoutClones() {
            List<Entry> kept = new ArrayList<>(entries);
            kept.removeIf(entry -> entry.userId > 0);
            return new Snapshot(Collections.unmodifiableList(kept), State.LOADING, false);
        }
    }

    static final long REFRESH_COOLDOWN_MS = 1_500L;

    enum RefreshScope { NONE, OWNERS_ONLY, CLONES_ONLY, OWNERS_AND_CLONES }

    static final class RefreshPlan {
        final int generation;
        final RefreshScope scope;

        RefreshPlan(int generation, RefreshScope scope) {
            this.generation = generation;
            this.scope = scope;
        }

        boolean refreshOwners() {
            return scope == RefreshScope.OWNERS_ONLY || scope == RefreshScope.OWNERS_AND_CLONES;
        }

        boolean refreshClones() {
            return scope == RefreshScope.CLONES_ONLY || scope == RefreshScope.OWNERS_AND_CLONES;
        }
    }

    static final class RefreshOutcome {
        final Snapshot updated;
        final boolean followUpOwners;
        final boolean followUpClones;

        RefreshOutcome(Snapshot updated, boolean followUpOwners, boolean followUpClones) {
            this.updated = updated;
            this.followUpOwners = followUpOwners;
            this.followUpClones = followUpClones;
        }
    }

    // Only the main thread advances the generation or mutates fields. Workers read generation to abandon stale work.
    static final class DirectoryQueries {
        private final long cooldownMs;
        private volatile int generation;
        private Object serviceToken;
        private RefreshScope inFlight = RefreshScope.NONE;
        private boolean pendingOwnerRefresh;
        private boolean pendingCloneRefresh;
        private boolean hasOwnerTimestamp;
        private long lastOwnerSuccessAtMs;
        private boolean hasCloneTimestamp;
        private long lastCloneSuccessAtMs;
        private boolean cloneRetryNeeded;

        DirectoryQueries() { this(REFRESH_COOLDOWN_MS); }

        DirectoryQueries(long cooldownMs) { this.cooldownMs = Math.max(0L, cooldownMs); }

        int generation() { return generation; }

        Object serviceToken() { return serviceToken; }

        Snapshot profileRemoved(Snapshot current) {
            generation++;
            inFlight = RefreshScope.NONE;
            pendingOwnerRefresh = false;
            pendingCloneRefresh = false;
            hasCloneTimestamp = false;
            cloneRetryNeeded = false;
            return current.withoutClones();
        }

        Snapshot reload(Snapshot current, Object binder) {
            generation++;
            inFlight = RefreshScope.NONE;
            pendingOwnerRefresh = false;
            pendingCloneRefresh = false;
            boolean changed = serviceToken != binder;
            serviceToken = binder;
            if (changed) {
                hasCloneTimestamp = false;
                cloneRetryNeeded = false;
            }
            return changed ? current.withoutClones() : new Snapshot(current.entries, State.LOADING, false);
        }

        void markFullLoadFinished(int version, long nowMs, boolean clonesQueried, boolean clonesFailed) {
            if (version != generation) return;
            hasOwnerTimestamp = true;
            lastOwnerSuccessAtMs = nowMs;
            if (clonesQueried) {
                if (clonesFailed) {
                    cloneRetryNeeded = true;
                } else {
                    hasCloneTimestamp = true;
                    lastCloneSuccessAtMs = nowMs;
                    cloneRetryNeeded = false;
                }
            }
        }

        void markFullLoadFailed(int version) {
            if (version != generation) return;
            hasOwnerTimestamp = false;
        }

        RefreshPlan beginRefresh(Snapshot current, boolean supportsClones, long nowMs) {
            if (current.state != State.READY || current.indexing) return null;
            boolean canRefreshClones = supportsClones && serviceToken != null;
            boolean ownerDue = isOwnerDue(nowMs);
            if (inFlight != RefreshScope.NONE) {
                if (canRefreshClones && inFlight == RefreshScope.OWNERS_ONLY) {
                    pendingCloneRefresh = true;
                } else if (ownerDue && inFlight == RefreshScope.CLONES_ONLY) {
                    pendingOwnerRefresh = true;
                }
                return null;
            }
            boolean clonesDue = canRefreshClones && (cloneRetryNeeded
                    || !hasCloneTimestamp || elapsedSince(nowMs, lastCloneSuccessAtMs) >= cooldownMs);
            RefreshScope scope;
            if (ownerDue && clonesDue) scope = RefreshScope.OWNERS_AND_CLONES;
            else if (ownerDue) scope = RefreshScope.OWNERS_ONLY;
            else if (clonesDue) scope = RefreshScope.CLONES_ONLY;
            else return null;
            inFlight = scope;
            if (scope != RefreshScope.CLONES_ONLY) pendingOwnerRefresh = false;
            if (scope != RefreshScope.OWNERS_ONLY) pendingCloneRefresh = false;
            return new RefreshPlan(generation, scope);
        }

        long remainingOwnerCooldownMs(Snapshot current, long nowMs) {
            if (current.state == State.LOADING || current.indexing
                    || inFlight == RefreshScope.OWNERS_ONLY || inFlight == RefreshScope.OWNERS_AND_CLONES
                    || pendingOwnerRefresh) {
                return 0L;
            }
            if (current.state == State.FAILED || !hasOwnerTimestamp) return 0L;
            long elapsed = elapsedSince(nowMs, lastOwnerSuccessAtMs);
            return elapsed >= cooldownMs ? 0L : cooldownMs - elapsed;
        }

        RefreshOutcome finishRefresh(RefreshPlan plan, Snapshot current, boolean ownerSucceeded,
                                     List<Entry> changedOwners, boolean clonesSucceeded,
                                     List<Entry> changedClones, long nowMs) {
            if (plan == null || plan.generation != generation || inFlight != plan.scope) {
                return new RefreshOutcome(null, false, false);
            }
            inFlight = RefreshScope.NONE;
            boolean followUpOwners = pendingOwnerRefresh;
            boolean followUpClones = pendingCloneRefresh;
            pendingOwnerRefresh = false;
            pendingCloneRefresh = false;
            if (plan.refreshOwners()) {
                if (ownerSucceeded) {
                    hasOwnerTimestamp = true;
                    lastOwnerSuccessAtMs = nowMs;
                } else {
                    hasOwnerTimestamp = false;
                }
            }
            if (plan.refreshClones()) {
                if (clonesSucceeded) {
                    hasCloneTimestamp = true;
                    lastCloneSuccessAtMs = nowMs;
                    cloneRetryNeeded = false;
                } else {
                    cloneRetryNeeded = true;
                }
            }
            if (changedOwners == null && changedClones == null) {
                return new RefreshOutcome(null, followUpOwners, followUpClones);
            }
            List<Entry> merged = new ArrayList<>();
            if (changedOwners != null) {
                merged.addAll(changedOwners);
            } else {
                for (Entry entry : current.entries) if (entry.userId == 0) merged.add(entry);
            }
            if (changedClones != null) {
                merged.addAll(changedClones);
            } else {
                for (Entry entry : current.entries) if (entry.userId > 0) merged.add(entry);
            }
            generation++;
            return new RefreshOutcome(
                    new Snapshot(Collections.unmodifiableList(merged), State.READY, false),
                    followUpOwners, followUpClones);
        }

        private boolean isOwnerDue(long nowMs) {
            return !hasOwnerTimestamp || elapsedSince(nowMs, lastOwnerSuccessAtMs) >= cooldownMs;
        }

        private long elapsedSince(long nowMs, long thenMs) {
            long delta = nowMs - thenMs;
            return delta < 0L ? cooldownMs : delta;
        }
    }

    enum IconState { LOADING, READY, MISSING }

    static final class IconLookup {
        static final IconLookup LOADING = new IconLookup(IconState.LOADING, null);
        static final IconLookup MISSING = new IconLookup(IconState.MISSING, null);
        final IconState state;
        final Drawable drawable;

        IconLookup(IconState state, Drawable drawable) {
            this.state = state;
            this.drawable = drawable;
        }
    }

    private static final class Icon {
        final Bitmap bitmap;
        final int sizeKb;

        Icon(Bitmap bitmap) {
            this.bitmap = bitmap;
            sizeKb = bitmap == null ? 1 : Math.max(1, bitmap.getAllocationByteCount() / 1024);
        }
    }

    private static final class LifoTaskQueue extends LinkedBlockingDeque<Runnable> {
        @Override public boolean offer(Runnable runnable) { return offerFirst(runnable); }
    }

    static int iconCacheBudgetKb(long maxMemoryBytes) {
        long targetKb = Math.max(0L, maxMemoryBytes) / 16L / 1024L;
        return (int) Math.max(8 * 1024L, Math.min(24 * 1024L, targetKb));
    }

    static int targetIconSizePx(float density) {
        float safeDensity = density > 0f ? density : 1f;
        return Math.max(48, Math.min(192, Math.round(48f * safeDensity)));
    }

    static boolean keyMatchesPackage(String key, String packageName) {
        if (key == null || packageName == null || packageName.isEmpty()) return false;
        int colon = key.indexOf(':');
        if (colon < 0 || colon + 1 >= key.length()) return false;
        int slash = key.indexOf('/', colon + 1);
        String keyPackage = slash > colon ? key.substring(colon + 1, slash) : key.substring(colon + 1);
        return packageName.equals(keyPackage);
    }

    static boolean shouldSkipIconRebind(boolean force, boolean sameKey, IconState renderedState,
                                        int renderedVersion, int currentVersion) {
        return !force && sameKey && renderedVersion == currentVersion
                && renderedState != null && renderedState != IconState.LOADING;
    }

    private static AppCatalog instance;

    static synchronized AppCatalog get(Context context) {
        if (instance == null) instance = new AppCatalog(context.getApplicationContext());
        return instance;
    }

    private final String ownPackage;
    private final Resources resources;
    private final PackageManager packages;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService directoryWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService iconWorker = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new LifoTaskQueue());
    private final Set<Observer> observers = new LinkedHashSet<>();
    private final LruCache<String, Icon> icons = new LruCache<String, Icon>(
            iconCacheBudgetKb(Runtime.getRuntime().maxMemory())) {
        @Override protected int sizeOf(String key, Icon value) { return value.sizeKb; }
    };
    private final Map<String, Integer> pendingIcons = new HashMap<>();
    private final DirectoryQueries queries = new DirectoryQueries();
    private final LongSupplier clock = SystemClock::elapsedRealtime;
    private volatile int iconGeneration;
    private int iconVersion;
    private int iconTaskSequence;
    private Snapshot snapshot = new Snapshot(Collections.emptyList(), State.LOADING, false);
    private String locale;
    private boolean started;
    private boolean dirty;
    private boolean readingInstalls;
    private boolean hasInstallDates;
    private Map<String, Long> installDates = Collections.emptyMap();
    private Transliterator latin;

    private AppCatalog(Context context) {
        ownPackage = context.getPackageName();
        resources = context.getResources();
        packages = context.getPackageManager();
        // Both observers live for the process so editors outside Stage share the same cache.
        new PackageEvents(context, this::invalidatePackage);
        BroadcastReceiver directoryChanges = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                if (Build.VERSION.SDK_INT >= 34 && Intent.ACTION_PROFILE_REMOVED.equals(intent.getAction())) {
                    // A deferred reload or a failed query must not restore a deleted profile.
                    snapshot = queries.profileRemoved(snapshot);
                }
                invalidateAll();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_LOCALE_CHANGED);
        if (Build.VERSION.SDK_INT >= 34) {
            filter.addAction(Intent.ACTION_PROFILE_ADDED);
            filter.addAction(Intent.ACTION_PROFILE_REMOVED);
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(directoryChanges, filter, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(directoryChanges, filter);
    }

    Snapshot current() { return snapshot; }

    IWorkbenchService prewarm() {
        String currentLocale = resources.getConfiguration().getLocales().toLanguageTags();
        IWorkbenchService service = BridgeState.service();
        android.os.IBinder binder = service == null ? null : service.asBinder();
        if (started && !dirty && currentLocale.equals(locale) && queries.serviceToken() == binder) return service;
        locale = currentLocale;
        dirty = false;
        reload(service);
        return service;
    }

    int iconVersion() { return iconVersion; }

    private void invalidatePackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            invalidateAll();
            return;
        }
        iconVersion++;
        Set<String> invalidatedKeys = new LinkedHashSet<>();
        for (String key : icons.snapshot().keySet()) {
            if (keyMatchesPackage(key, packageName)) {
                icons.remove(key);
                invalidatedKeys.add(key);
            }
        }
        Iterator<String> pending = pendingIcons.keySet().iterator();
        while (pending.hasNext()) {
            String key = pending.next();
            if (keyMatchesPackage(key, packageName)) {
                pending.remove();
                invalidatedKeys.add(key);
            }
        }
        for (Entry entry : snapshot.entries) {
            if (packageName.equals(entry.packageName)) invalidatedKeys.add(entry.key);
        }
        for (String key : invalidatedKeys) {
            for (Observer observer : new ArrayList<>(observers)) observer.iconChanged(key);
        }
        if (!started) return;
        if (observers.isEmpty()) {
            // Defer full launcher query, clone IPC, and Pinyin indexing until an observer opens.
            dirty = true;
            return;
        }
        dirty = false;
        locale = resources.getConfiguration().getLocales().toLanguageTags();
        reload();
    }

    private void invalidateAll() {
        iconGeneration++;
        iconVersion++;
        icons.evictAll();
        pendingIcons.clear();
        if (!started) return;
        if (observers.isEmpty()) {
            dirty = true;
            return;
        }
        dirty = false;
        locale = resources.getConfiguration().getLocales().toLanguageTags();
        reload();
    }

    void retry() { reload(); }

    void observe(Observer observer) { observe(observer, false); }

    void observe(Observer observer, boolean supportsClones) {
        observers.add(observer);
        observer.directoryChanged(snapshot);
        IWorkbenchService service = prewarm();
        if (snapshot.state == State.FAILED || (snapshot.state == State.READY && snapshot.entries.isEmpty())) {
            reload(service);
        } else {
            maybeRefreshDirectory(service, supportsClones);
        }
    }

    /**
     * Requests a throttled background directory check while keeping cached entries visible.
     * Returns 0 if an owner refresh/reload is now active (or queued), or remaining owner cooldown ms (> 0).
     */
    long refreshIfNeeded(boolean supportsClones) {
        IWorkbenchService service = prewarm();
        if (snapshot.state == State.LOADING) return 0L;
        long nowMs = clock.getAsLong();
        if (snapshot.state == State.FAILED || (snapshot.state == State.READY && snapshot.entries.isEmpty())) {
            long delay = queries.remainingOwnerCooldownMs(snapshot, nowMs);
            if (delay > 0L) return delay;
            reload(service);
            return 0L;
        }
        RefreshPlan plan = maybeRefreshDirectory(service, supportsClones);
        if (plan != null && plan.refreshOwners()) return 0L;
        return queries.remainingOwnerCooldownMs(snapshot, nowMs);
    }

    private RefreshPlan maybeRefreshDirectory(IWorkbenchService service, boolean supportsClones) {
        RefreshPlan plan = queries.beginRefresh(snapshot, supportsClones, clock.getAsLong());
        if (plan == null) return null;
        refreshDirectory(plan, service);
        return plan;
    }

    void removeObserver(Observer observer) { observers.remove(observer); }

    private void reload() { reload(BridgeState.service()); }

    private void reload(IWorkbenchService service) {
        started = true;
        Snapshot loading = queries.reload(snapshot, service == null ? null : service.asBinder());
        int version = queries.generation();
        List<Entry> previous = loading.entries;
        installDates = Collections.emptyMap();
        hasInstallDates = false;
        readingInstalls = false;
        publish(loading);
        directoryWorker.execute(() -> loadDirectory(version, service, previous));
    }

    private void loadDirectory(int version, IWorkbenchService service, List<Entry> previous) {
        if (version != queries.generation()) return;
        List<Entry> entries = new ArrayList<>();
        List<Integer> failed;
        try {
            Set<String> seen = new HashSet<>();
            if (!loadOwnerEntries(version, entries, seen)) return;
            failed = loadClones(version, service, entries, seen);
            if (version != queries.generation()) return;
            restoreUnavailableClones(entries, previous, failed);
        } catch (RuntimeException error) {
            Log.w("AppCatalog", "Launcher query failed", error);
            main.post(() -> {
                if (version == queries.generation()) {
                    queries.markFullLoadFailed(version);
                    publish(new Snapshot(snapshot.entries, State.FAILED, false));
                }
            });
            return;
        }
        List<Entry> labels = Collections.unmodifiableList(entries);
        boolean clonesQueried = service != null;
        boolean clonesFailed = clonesQueried && (failed == null || !failed.isEmpty());
        int ownerCount = 0;
        for (Entry entry : labels) if (entry.userId == 0) ownerCount++;
        final int finalOwnerCount = ownerCount;
        final int finalCloneCount = labels.size() - ownerCount;
        main.post(() -> {
            if (version != queries.generation()) return;
            queries.markFullLoadFinished(version, clock.getAsLong(), clonesQueried, clonesFailed);
            if (BuildConfig.DEBUG) {
                Log.d("AppCatalog", "full_load owners=" + finalOwnerCount
                        + " clones=" + finalCloneCount + " clones_failed=" + clonesFailed);
            }
            List<String> evicted = evictMissingIcons(snapshot.entries, labels);
            publish(new Snapshot(labels, State.READY, !labels.isEmpty()));
            notifyIconChanges(evicted);
        });
        if (labels.isEmpty() || version != queries.generation()) return;
        List<Entry> indexed = index(version, labels);
        main.post(() -> {
            if (version == queries.generation()) publish(new Snapshot(indexed, State.READY, false));
        });
    }

    private boolean loadOwnerEntries(int version, List<Entry> entries, Set<String> seen) {
        Intent launchers = AppLaunchEntries.launcherIntent();
        for (ResolveInfo result : packages.queryIntentActivities(launchers, 0)) {
            if (version != queries.generation()) return false;
            ActivityInfo activity = result.activityInfo;
            if (!AppLaunchEntries.isPublicEntry(activity)
                    || ownPackage.equals(activity.packageName)
                    || TaskTerminationPolicy.isProtectedWorkbenchPackage(activity.packageName)) continue;
            String component = AppLaunchEntries.component(activity).flattenToString();
            String name = activity.packageName;
            try {
                CharSequence label = result.loadLabel(packages);
                if (label != null && label.length() != 0) name = label.toString();
            } catch (RuntimeException missingLabel) {
                Log.d("AppCatalog", "Launcher label unavailable for " + component, missingLabel);
            }
            appendDistinct(entries, seen, new Entry(name, component, activity.packageName, name));
        }
        return version == queries.generation();
    }

    private List<Entry> index(int version, List<Entry> entries) {
        List<Entry> indexed = new ArrayList<>(entries.size());
        try {
            if (latin == null) latin = Transliterator.getInstance("Han-Latin; Latin-ASCII");
            for (Entry entry : entries) {
                if (version != queries.generation()) return Collections.emptyList();
                indexed.add(new Entry(entry.name, entry.component, entry.packageName,
                        latin.transliterate(AppSearchIndex.prepareForTransliteration(entry.name)), entry.userId));
            }
        } catch (RuntimeException error) {
            Log.w("AppCatalog", "Pinyin index unavailable", error);
            return Collections.unmodifiableList(entries);
        }
        return Collections.unmodifiableList(indexed);
    }

    private List<Entry> mergeAndIndex(int version, List<Entry> previous, List<Entry> fresh,
                                      boolean clones, int[] reindexedCount) {
        boolean[] pinyinFailed = {false};
        return mergeIndexed(previous, fresh, clones, entry -> {
            if (version != queries.generation()) return null;
            reindexedCount[0]++;
            if (pinyinFailed[0]) return entry;
            try {
                if (latin == null) latin = Transliterator.getInstance("Han-Latin; Latin-ASCII");
                return new Entry(entry.name, entry.component, entry.packageName,
                        latin.transliterate(AppSearchIndex.prepareForTransliteration(entry.name)), entry.userId);
            } catch (RuntimeException error) {
                pinyinFailed[0] = true;
                Log.w("AppCatalog", "Pinyin index unavailable", error);
                return entry;
            }
        });
    }

    // Reconciles the cached directory in the background without blanking the UI or re-indexing
    // unchanged entries. Recovers transient partial owner returns and missed clone installs.
    private void refreshDirectory(RefreshPlan plan, IWorkbenchService service) {
        int version = plan.generation;
        List<Entry> previous = snapshot.entries;
        directoryWorker.execute(() -> {
            if (version != queries.generation()) return;
            boolean ownerSucceeded = false;
            List<Entry> changedOwners = null;
            int ownerCount = 0;
            boolean clonesSucceeded = false;
            List<Entry> changedClones = null;
            int cloneCount = 0;
            int[] reindexed = {0};

            if (plan.refreshOwners()) {
                List<Entry> freshOwners = new ArrayList<>();
                try {
                    if (!loadOwnerEntries(version, freshOwners, new HashSet<>())) return;
                    ownerSucceeded = true;
                    ownerCount = freshOwners.size();
                    if (!sameEntries(previous, freshOwners, false)) {
                        changedOwners = mergeAndIndex(version, previous, freshOwners, false, reindexed);
                        if (changedOwners == null) return;
                    }
                } catch (RuntimeException error) {
                    Log.w("AppCatalog", "Background launcher refresh failed", error);
                }
            }

            if (plan.refreshClones()) {
                if (version != queries.generation()) return;
                List<Entry> freshClones = new ArrayList<>();
                List<Integer> failed = loadClones(version, service, freshClones, new HashSet<>());
                if (version != queries.generation()) return;
                clonesSucceeded = failed != null && failed.isEmpty();
                restoreUnavailableClones(freshClones, previous, failed);
                cloneCount = freshClones.size();
                if (!sameEntries(previous, freshClones, true)) {
                    changedClones = mergeAndIndex(version, previous, freshClones, true, reindexed);
                    if (changedClones == null) return;
                }
            }

            final boolean finalOwnerOk = ownerSucceeded;
            final List<Entry> finalChangedOwners = changedOwners;
            final boolean finalClonesOk = clonesSucceeded;
            final List<Entry> finalChangedClones = changedClones;
            final int finalOwners = ownerCount;
            final int finalClones = cloneCount;
            final int finalReindexed = reindexed[0];
            main.post(() -> {
                long nowMs = clock.getAsLong();
                List<Entry> before = snapshot.entries;
                RefreshOutcome outcome = queries.finishRefresh(plan, snapshot, finalOwnerOk,
                        finalChangedOwners, finalClonesOk, finalChangedClones, nowMs);
                if (BuildConfig.DEBUG) {
                    Log.d("AppCatalog", "bg_refresh scope=" + plan.scope
                            + " owners=" + finalOwners + " clones=" + finalClones
                            + " owner_ok=" + finalOwnerOk + " clones_ok=" + finalClonesOk
                            + " changed=" + (outcome.updated != null)
                            + " reindexed=" + finalReindexed);
                }
                if (outcome.updated != null) {
                    List<String> evicted = evictMissingIcons(before, outcome.updated.entries);
                    installDates = Collections.emptyMap();
                    hasInstallDates = readingInstalls = false;
                    publish(outcome.updated);
                    notifyIconChanges(evicted);
                }
                if ((outcome.followUpOwners || outcome.followUpClones) && !observers.isEmpty()) {
                    IWorkbenchService currentService = prewarm();
                    if (snapshot.state == State.READY) maybeRefreshDirectory(currentService, outcome.followUpClones);
                }
            });
        });
    }

    static boolean sameEntries(List<Entry> previous, List<Entry> fresh, boolean clones) {
        Map<String, String> prevNames = new HashMap<>();
        int prevCount = 0;
        for (Entry entry : previous) {
            if ((entry.userId > 0) != clones) continue;
            prevCount++;
            prevNames.put(entry.key, entry.name);
        }
        if (prevCount != fresh.size() || prevNames.size() != fresh.size()) return false;
        Set<String> seenKeys = new HashSet<>(fresh.size());
        for (Entry entry : fresh) {
            if (!seenKeys.add(entry.key)) return false;
            String oldName = prevNames.get(entry.key);
            if (oldName == null || !oldName.equals(entry.name)) return false;
        }
        return true;
    }

    static List<Entry> mergeIndexed(List<Entry> previous, List<Entry> fresh, boolean clones,
                                    Function<Entry, Entry> indexer) {
        Map<String, Entry> reusable = new HashMap<>();
        for (Entry entry : previous) {
            if ((entry.userId > 0) == clones) reusable.put(entry.key, entry);
        }
        List<Entry> merged = new ArrayList<>(fresh.size());
        for (Entry entry : fresh) {
            Entry cached = reusable.get(entry.key);
            if (cached != null && cached.name.equals(entry.name)) {
                merged.add(cached);
            } else {
                Entry indexed = indexer.apply(entry);
                if (indexed == null) return null;
                merged.add(indexed);
            }
        }
        return merged;
    }

    static Set<String> changedOrAddedKeys(List<Entry> previous, List<Entry> updated) {
        Map<String, String> prevNames = new HashMap<>(previous.size());
        for (Entry entry : previous) prevNames.put(entry.key, entry.name);
        Set<String> changed = new LinkedHashSet<>();
        for (Entry entry : updated) {
            String prevName = prevNames.get(entry.key);
            if (prevName == null || !prevName.equals(entry.name)) changed.add(entry.key);
        }
        return changed;
    }

    static boolean sameClones(List<Entry> previous, List<Entry> clones) {
        return sameEntries(previous, clones, true);
    }

    static boolean evictUnavailableIconKey(String key, boolean cachedMissing,
                                           Map<String, Integer> pending, Runnable removeCached) {
        boolean removedPending = pending.remove(key) != null;
        if (cachedMissing) removeCached.run();
        return cachedMissing || removedPending;
    }

    static boolean acceptCompletedIconTask(int taskVersion, int currentVersion, int taskId,
                                           String key, Map<String, Integer> pending) {
        if (taskVersion != currentVersion || !Integer.valueOf(taskId).equals(pending.get(key))) return false;
        pending.remove(key);
        return true;
    }

    private List<String> evictMissingIcons(List<Entry> previous, List<Entry> updated) {
        Set<String> keys = changedOrAddedKeys(previous, updated);
        if (keys.isEmpty()) return Collections.emptyList();
        List<String> evicted = null;
        for (String key : keys) {
            Icon cached = icons.get(key);
            boolean cachedMissing = cached != null && cached.bitmap == null;
            if (evictUnavailableIconKey(key, cachedMissing, pendingIcons, () -> icons.remove(key))) {
                if (evicted == null) evicted = new ArrayList<>();
                evicted.add(key);
            }
        }
        if (evicted != null) iconVersion++;
        return evicted == null ? Collections.emptyList() : evicted;
    }

    private void notifyIconChanges(List<String> keys) {
        if (keys.isEmpty()) return;
        for (String key : keys) {
            for (Observer observer : new ArrayList<>(observers)) observer.iconChanged(key);
        }
    }

    // Null means the entire clone query failed. A successful empty result is authoritative.
    // Only reuse display entries from this service. Opening a window still revalidates the target.
    static void restoreUnavailableClones(List<Entry> entries, List<Entry> previous, List<Integer> failed) {
        if (failed != null && failed.isEmpty()) return;
        entries.removeIf(entry -> entry.userId > 0 && (failed == null || failed.contains(entry.userId)));
        for (Entry entry : previous) {
            if (entry.userId > 0 && (failed == null || failed.contains(entry.userId))) entries.add(entry);
        }
    }

    private List<Integer> loadClones(int version, IWorkbenchService service, List<Entry> entries, Set<String> seen) {
        if (service == null) return Collections.emptyList();
        try {
            android.os.Bundle result = service.cloneApplications();
            if (result == null || !result.getBoolean("success")) return null;
            List<String> components = result.getStringArrayList("components"), labels = result.getStringArrayList("labels");
            List<String> profiles = result.getStringArrayList("profiles");
            List<Integer> users = result.getIntegerArrayList("users");
            if (components == null || labels == null || profiles == null || users == null
                    || components.size() != labels.size() || components.size() != profiles.size()
                    || components.size() != users.size()) return null;
            for (int i = 0; i < components.size(); i++) {
                if (version != queries.generation()) return null;
                ComponentName name = ComponentName.unflattenFromString(components.get(i));
                int userId = users.get(i);
                if (name == null || userId <= 0 || ownPackage.equals(name.getPackageName())
                        || TaskTerminationPolicy.isProtectedWorkbenchPackage(name.getPackageName())) continue;
                String label = labels.get(i), profile = profiles.get(i);
                appendDistinct(entries, seen, new Entry(label + " · " + profile,
                        name.flattenToString(), name.getPackageName(), label, userId));
            }
            // Older services return only the successful directory arrays.
            List<Integer> failed = result.getIntegerArrayList("failedUsers");
            return failed == null ? Collections.emptyList() : failed;
        } catch (Exception error) {
            Log.w("AppCatalog", "Clone launcher query failed", error);
            return null;
        }
    }

    private void publish(Snapshot changed) {
        snapshot = changed;
        for (Observer observer : new ArrayList<>(observers)) observer.directoryChanged(changed);
    }

    IconLookup lookupIcon(String key, String component, Resources resources, boolean request) {
        Icon cached = icons.get(key);
        if (cached != null) {
            return cached.bitmap == null
                    ? IconLookup.MISSING
                    : new IconLookup(IconState.READY, new BitmapDrawable(resources, cached.bitmap));
        }
        if (!request) return IconLookup.LOADING;
        int version = iconGeneration;
        if (!pendingIcons.containsKey(key)) {
            int taskId = ++iconTaskSequence;
            int targetSize = targetIconSizePx(resources.getDisplayMetrics().density);
            pendingIcons.put(key, taskId);
            iconWorker.execute(() -> {
                if (version != iconGeneration) return;
                Bitmap bitmap = rasterize(loadIconDrawable(component), targetSize);
                Icon icon = new Icon(bitmap);
                main.post(() -> {
                    if (!acceptCompletedIconTask(version, iconGeneration, taskId, key, pendingIcons)) return;
                    icons.put(key, icon);
                    for (Observer observer : new ArrayList<>(observers)) observer.iconChanged(key);
                });
            });
        }
        return IconLookup.LOADING;
    }

    private Drawable loadIconDrawable(String component) {
        Drawable drawable = null;
        ComponentName name = ComponentName.unflattenFromString(component);
        if (name != null) {
            try {
                drawable = packages.getActivityIcon(name);
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                // Frozen entries or retired icon aliases may require launcher lookup.
            }
            if (drawable == null) {
                ActivityInfo resolved = AppLaunchEntries.find(packages, name);
                if (resolved != null) {
                    try {
                        drawable = resolved.loadIcon(packages);
                    } catch (RuntimeException ignored) {
                        // Fall through to application icon.
                    }
                }
            }
            if (drawable == null) {
                try {
                    drawable = packages.getApplicationIcon(name.getPackageName());
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                    // A package can disappear while a cached entry is still onscreen.
                }
            }
        }
        return drawable;
    }

    private static Bitmap rasterize(Drawable drawable, int size) {
        if (drawable == null || size <= 0) return null;
        try {
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            int intrinsicW = drawable.getIntrinsicWidth();
            int intrinsicH = drawable.getIntrinsicHeight();
            int left = 0, top = 0, width = size, height = size;
            if (intrinsicW > 0 && intrinsicH > 0 && intrinsicW != intrinsicH) {
                if (intrinsicW > intrinsicH) {
                    height = Math.max(1, Math.round(size * (intrinsicH / (float) intrinsicW)));
                    top = (size - height) / 2;
                } else {
                    width = Math.max(1, Math.round(size * (intrinsicW / (float) intrinsicH)));
                    left = (size - width) / 2;
                }
            }
            drawable.setBounds(left, top, left + width, top + height);
            drawable.draw(canvas);
            return bitmap;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    Map<String, Long> installDates() { return installDates; }

    boolean readingInstallDates() { return readingInstalls; }

    void loadInstallDates() {
        if (snapshot.state != State.READY || snapshot.entries.isEmpty() || hasInstallDates || readingInstalls) return;
        int version = queries.generation();
        List<Entry> entries = snapshot.entries;
        readingInstalls = true;
        directoryWorker.execute(() -> {
            Map<String, Long> dates = new HashMap<>();
            for (Entry entry : entries) {
                if (version != queries.generation()) return;
                try {
                    dates.put(entry.packageName, packages.getPackageInfo(entry.packageName, 0).firstInstallTime);
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                    // Unknown dates fall back to name order.
                }
            }
            main.post(() -> {
                if (version != queries.generation()) return;
                installDates = Collections.unmodifiableMap(dates);
                readingInstalls = false;
                hasInstallDates = true;
                for (Observer observer : new ArrayList<>(observers)) observer.installDatesChanged();
            });
        });
    }
}
