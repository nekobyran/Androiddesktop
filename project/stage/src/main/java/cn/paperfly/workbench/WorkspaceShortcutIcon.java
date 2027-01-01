package cn.paperfly.workbench;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** A launcher may overlay its own publisher badge in the lower right. Keep that corner free. */
final class WorkspaceShortcutIcon {
    private static final int LIMIT = 3;

    private WorkspaceShortcutIcon() {}

    static <T> List<T> members(WorkspaceDefinition saved, Function<AppTarget, T> lookup) {
        List<T> members = new ArrayList<>(LIMIT);
        Set<String> seen = new HashSet<>();
        for (WorkspaceCard card : saved.cards) {
            for (AppTarget target : card.apps) {
                String identity = target.userId + ":" + target.packageName;
                if (seen.contains(identity)) continue;
                T icon = lookup.apply(target);
                if (icon == null) continue;
                seen.add(identity);
                members.add(icon);
                if (members.size() == LIMIT) return members;
            }
        }
        return members;
    }

    static Icon create(Context context, WorkspaceDefinition saved, int maxSize) {
        int size = Math.min(192, Math.max(1, maxSize));
        PackageManager packages = context.getPackageManager();
        List<Drawable> icons = members(saved, app -> {
            ActivityInfo entry = AppLaunchEntries.find(packages, ComponentName.unflattenFromString(app.component));
            try {
                return entry == null ? null : entry.loadIcon(packages);
            } catch (RuntimeException unavailable) {
                return null;
            }
        });
        if (icons.isEmpty()) return Icon.createWithResource(context, R.drawable.ic_workbench);

        Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result);
        Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
        background.setColor(0xff222831);
        float radius = AppPanelGeometry.iconCornerRadiusPx(size, size);
        canvas.drawRoundRect(0, 0, size, size, radius, radius, background);
        int count = icons.size();
        int side = Math.round((count == 1 ? .72f : .39f) * size);
        for (int i = 0; i < count; i++) {
            int x = count == 1 ? (size - side) / 2 : Math.round(size * (i == 1 ? .53f : .08f));
            int y = count < 3 ? (size - side) / 2 : Math.round(size * (i == 2 ? .53f : .08f));
            Drawable icon = icons.get(i);
            icon.setBounds(x, y, x + side, y + side);
            icon.draw(canvas);
        }
        return Icon.createWithBitmap(result);
    }
}
