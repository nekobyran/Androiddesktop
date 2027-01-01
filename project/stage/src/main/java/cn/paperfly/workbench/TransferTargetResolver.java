package cn.paperfly.workbench;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import cn.paperfly.workbench.model.TransferPayload;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Queries exported ACTION_SEND / ACTION_SEND_MULTIPLE plus rich text actions
 * (ACTION_VIEW for URLs/geo addresses, ACTION_WEB_SEARCH / ACTION_SEARCH, ACTION_PROCESS_TEXT)
 * inside a target app so dropping content triggers real in-app behaviors.
 */
final class TransferTargetResolver {
    static final class Result {
        final List<TransferPolicy.ResolvedReceiver> receivers;
        final Map<String, Drawable> icons;
        final Drawable targetIcon;
        Result(List<TransferPolicy.ResolvedReceiver> receivers, Map<String, Drawable> icons, Drawable targetIcon) {
            this.receivers = receivers;
            this.icons = icons;
            this.targetIcon = targetIcon;
        }
    }

    private static final ExecutorService IO = new ThreadPoolExecutor(
            0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "workbench-transfer-resolve");
        t.setDaemon(true);
        return t;
    });

    private final PackageManager pm;
    private final Handler main = new Handler(Looper.getMainLooper());

    TransferTargetResolver(Context context) {
        this.pm = context.getPackageManager();
    }

    /** Runs PackageManager queries and icon loads off the UI thread so drop gestures never jank. */
    void resolveAsync(String packageName, TransferPayload payload, Consumer<Result> onResult) {
        IO.execute(() -> {
            Result resolved = resolve(packageName, payload);
            main.post(() -> onResult.accept(resolved));
        });
    }

    /** Loads an uncached application icon off the UI thread for Selection Box tiles. */
    void loadAppIconAsync(String packageName, Consumer<Drawable> onIcon) {
        if (packageName == null || packageName.isEmpty() || onIcon == null) return;
        IO.execute(() -> {
            Drawable icon = null;
            try {
                icon = pm.getApplicationIcon(packageName);
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {}
            final Drawable loaded = icon;
            main.post(() -> onIcon.accept(loaded));
        });
    }

    Result resolve(String packageName, TransferPayload payload) {
        List<TransferPolicy.ResolvedReceiver> receivers = new ArrayList<>();
        Map<String, Drawable> icons = new HashMap<>();
        if (packageName == null || packageName.isEmpty() || payload == null || payload.isEmpty()) {
            return new Result(receivers, icons, null);
        }
        Drawable appIcon = null;
        try {
            appIcon = pm.getApplicationIcon(packageName);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {}
        String primaryAction = payload.shareAction();
        String mime = TransferPolicy.sanitizeMimeType(payload.mimeType, payload.hasStreams());
        Set<String> seen = new LinkedHashSet<>();

        // Rich actions for pure text payloads: open URL, search map address, web/in-app search, process text.
        if (payload.isSingleText()) {
            String url = ContentGrabPolicy.extractFirstUrl(payload.text);
            if (url != null && OneStepSharePolicy.isSafeViewUri(url)) {
                Intent viewUrl = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(packageName);
                collectIntent(packageName, viewUrl, Intent.ACTION_VIEW, url, "打开链接", null, seen, receivers, icons);
            }
            String address = ContentGrabPolicy.detectAddress(payload.text);
            if (address != null) {
                String geoUri = "geo:0,0?q=" + Uri.encode(address);
                if (OneStepSharePolicy.isSafeViewUri(geoUri)) {
                    Intent viewGeo = new Intent(Intent.ACTION_VIEW, Uri.parse(geoUri)).setPackage(packageName);
                    collectIntent(packageName, viewGeo, Intent.ACTION_VIEW, geoUri, "在地图中搜索", null, seen, receivers, icons);
                }
            }
            Intent webSearch = new Intent(Intent.ACTION_WEB_SEARCH).setPackage(packageName);
            int beforeSearch = receivers.size();
            collectIntent(packageName, webSearch, Intent.ACTION_WEB_SEARCH, null, "搜索文字", null, seen, receivers, icons);
            if (receivers.size() == beforeSearch) {
                Intent appSearch = new Intent(Intent.ACTION_SEARCH).setPackage(packageName);
                collectIntent(packageName, appSearch, Intent.ACTION_SEARCH, null, "应用内搜索", null, seen, receivers, icons);
            }
            Intent processText = new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage(packageName);
            collectIntent(packageName, processText, Intent.ACTION_PROCESS_TEXT, null, null, null, seen, receivers, icons);
        }

        // Standard ACTION_SEND / ACTION_SEND_MULTIPLE receivers.
        // The platform treats a wildcard query as matching narrowly typed receivers too.
        // A mixed batch needs a receiver whose actual filter covers every known stream.
        Set<String> types = new LinkedHashSet<>();
        if (payload.isMultiple() && mime.endsWith("/*")) {
            for (String uri : payload.uris) {
                String type = TransferFileProvider.storedType(uri);
                if (type != null && !type.equals("*/*")) types.add(type);
            }
        }
        Intent shareIntent = new Intent(primaryAction).setPackage(packageName).setType(mime);
        collectIntent(packageName, shareIntent, primaryAction, null, null, types, seen, receivers, icons);
        return new Result(receivers, icons, appIcon);
    }

    private void collectIntent(String packageName, Intent intent, String action,
                               String overrideText, String labelPrefix, Set<String> types,
                               Set<String> seen, List<TransferPolicy.ResolvedReceiver> out,
                               Map<String, Drawable> icons) {
        List<ResolveInfo> list;
        try {
            boolean searchAction = Intent.ACTION_WEB_SEARCH.equals(action) || Intent.ACTION_SEARCH.equals(action);
            int flags = searchAction ? 0 : PackageManager.MATCH_DEFAULT_ONLY;
            if (types != null && !types.isEmpty()) flags |= PackageManager.GET_RESOLVED_FILTER;
            list = pm.queryIntentActivities(intent, flags);
        } catch (RuntimeException ignored) {
            return;
        }
        if (list == null) return;
        for (ResolveInfo info : list) {
            ActivityInfo ai = info.activityInfo;
            if (ai == null || !packageName.equals(ai.packageName)) continue;
            if (!AppLaunchEntries.isPublicEntry(ai)) continue;
            if (ai.permission != null && !ai.permission.isEmpty()) continue;
            if (!TransferPolicy.isValidActivityClass(ai.name)) continue;
            if (types != null && !types.isEmpty()
                    && (info.filter == null || !types.stream().allMatch(info.filter::hasDataType))) continue;
            String dedupKey = action + "#" + ai.name + "#" + (overrideText == null ? "" : overrideText);
            if (!seen.add(dedupKey)) continue;
            CharSequence rawLabel = info.loadLabel(pm);
            String appLabel = rawLabel == null ? "" : rawLabel.toString().trim();
            String finalLabel;
            if (labelPrefix != null) {
                finalLabel = appLabel.isEmpty() ? labelPrefix : (labelPrefix + " · " + appLabel);
            } else {
                finalLabel = appLabel;
            }
            out.add(new TransferPolicy.ResolvedReceiver(packageName, ai.name, finalLabel, action, overrideText));
            if (!icons.containsKey(ai.name)) {
                try {
                    Drawable icon = info.loadIcon(pm);
                    if (icon != null) icons.put(ai.name, icon);
                } catch (RuntimeException ignored) {}
            }
        }
    }
}
