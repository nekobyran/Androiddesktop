package cn.paperfly.workbench;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import cn.paperfly.workbench.model.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Home-only presentation assets. Package reads and rounded icon rasterization stay off the UI thread. */
final class HomeAppAssets implements AutoCloseable {
    static final class Entry {
        final String label;
        final Bitmap icon;
        Entry(String label, Bitmap icon) {
            this.label = label;
            this.icon = icon;
        }
    }

    private final Context context;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int generation;
    private boolean closed;

    HomeAppAssets(Context context) {
        this.context = context.getApplicationContext();
    }

    void load(WorkspaceLibrary library, Consumer<Map<String, Entry>> ready) {
        int request = ++generation;
        worker.execute(() -> {
            Map<String, Entry> result = new HashMap<>();
            List<WorkspaceDefinition> definitions = new ArrayList<>(library.saved);
            definitions.add(library.current);
            int size = Math.max(48, Math.min(192, WorkbenchUi.dp(context, 48)));
            float radius = AppPanelGeometry.iconCornerRadiusPx(size, size);
            Path clipPath = new Path();
            clipPath.addRoundRect(new RectF(0f, 0f, size, size), radius, radius, Path.Direction.CW);
            PackageManager packages = context.getPackageManager();
            for (WorkspaceDefinition definition : definitions) {
                for (WorkspaceCard card : definition.cards) {
                    for (AppTarget app : card.apps) {
                        if (Thread.currentThread().isInterrupted()) return;
                        if (result.containsKey(app.component)) continue;
                        String label = app.packageName + "（暂不可用）";
                        Bitmap bitmap = null;
                        ActivityInfo entry = AppLaunchEntries.find(packages, ComponentName.unflattenFromString(app.component));
                        if (entry != null) {
                            label = AppLaunchEntries.label(packages, entry);
                            try {
                                Drawable icon = entry.loadIcon(packages);
                                if (icon != null) {
                                    Bitmap rendered = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                                    Canvas canvas = new Canvas(rendered);
                                    canvas.clipPath(clipPath);
                                    icon.setBounds(0, 0, size, size);
                                    icon.draw(canvas);
                                    bitmap = rendered;
                                }
                            } catch (RuntimeException ignored) {
                                /* Keep the resolved label if the icon cannot be read. */
                            }
                        }
                        result.put(app.component, new Entry(label, bitmap));
                    }
                }
            }
            main.post(() -> {
                if (!closed && generation == request) {
                    ready.accept(Collections.unmodifiableMap(result));
                }
            });
        });
    }

    @Override
    public void close() {
        closed = true;
        generation++;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
    }
}
