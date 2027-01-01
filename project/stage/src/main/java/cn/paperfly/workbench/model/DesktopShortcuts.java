package cn.paperfly.workbench.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** PC launcher icons are independent of window instances, the Dock and saved workspaces. */
public final class DesktopShortcuts {
    public static final DesktopShortcuts EMPTY = new DesktopShortcuts(Collections.emptyList());
    public final List<Pin> pins;

    public static final class Pin {
        public final AppTarget app;
        public final int column, row;

        public Pin(AppTarget app, int column, int row) {
            if (app == null || app.additionalInstance() || column < 0 || row < 0)
                throw new IllegalArgumentException("Invalid desktop shortcut");
            WorkspaceLibrary.validatePackageName(app.packageName);
            this.app = app;
            this.column = column;
            this.row = row;
        }
    }

    public DesktopShortcuts(List<Pin> pins) {
        Set<String> apps = new HashSet<>();
        Set<Long> positions = new HashSet<>();
        for (Pin pin : pins) {
            if (!apps.add(identity(pin.app)) || !positions.add(((long) pin.column << 32) | pin.row))
                throw new IllegalArgumentException("Duplicate desktop shortcut or position");
        }
        this.pins = Collections.unmodifiableList(new ArrayList<>(pins));
    }

    private static String identity(AppTarget app) { return app.userId + ":" + app.packageName; }

    /** Menu targets survive a grid rebuild, including an app changing its launcher alias. */
    public Pin find(AppTarget app) {
        for (Pin pin : pins) {
            if (pin.app.userId == app.userId && pin.app.packageName.equals(app.packageName)) return pin;
        }
        return null;
    }

    public DesktopShortcuts remove(Pin pin) {
        List<Pin> changed = new ArrayList<>(pins);
        return changed.remove(pin) ? new DesktopShortcuts(changed) : this;
    }

    /** Column-first projection. A smaller display borrows empty cells without rewriting saved positions. */
    public final class Grid {
        public final int rows, columns, pageSize, pageCount, addCell;
        private final Pin[] cells;

        public Grid(int columns, int rows) { this(columns, rows, true); }

        public Grid(int columns, int rows, boolean showAdd) {
            if (columns < 1 || rows < 1 || columns * rows < 3)
                throw new IllegalArgumentException("Desktop grid too small");
            this.columns = columns;
            this.rows = rows;
            int capacity = columns * rows;
            int needed = pins.size() + (showAdd ? 1 : 0);
            pageSize = needed <= capacity ? capacity : capacity - 1;
            pageCount = Math.max(1, (needed + pageSize - 1) / pageSize);
            cells = new Pin[pageCount * pageSize];
            List<Pin> overflow = new ArrayList<>();
            for (Pin pin : pins) {
                if (pin.row < rows && (long) pin.column * rows + pin.row < cells.length)
                    cells[pin.column * rows + pin.row] = pin;
                else overflow.add(pin);
            }
            int free = 0;
            for (Pin pin : overflow) {
                while (cells[free] != null) free++;
                cells[free++] = pin;
            }
            while (free < cells.length && cells[free] != null) free++;
            addCell = free;
        }

        public Pin at(int index) { return cells[index]; }

        public DesktopShortcuts add(List<AppTarget> apps) {
            Set<String> seen = new HashSet<>();
            Set<Long> used = new HashSet<>();
            for (Pin pin : pins) {
                seen.add(identity(pin.app));
                if (pin.row < rows) used.add((long) pin.column * rows + pin.row);
            }
            List<Pin> changed = new ArrayList<>(pins);
            int next = addCell;
            for (AppTarget app : apps) {
                if (!seen.add(identity(app))) continue;
                while ((next < cells.length && cells[next] != null) || !used.add((long) next)) next++;
                changed.add(new Pin(app, next / rows, next % rows));
                next++;
            }
            return changed.size() == pins.size() ? DesktopShortcuts.this : new DesktopShortcuts(changed);
        }

        public DesktopShortcuts move(int from, int to) {
            if (from == to || cells[from] == null) return DesktopShortcuts.this;
            Pin app = cells[from], displaced = cells[to];
            List<Pin> changed = new ArrayList<>(pins);
            int column = to / rows, row = to % rows;
            if (displaced != null) {
                changed.set(pins.indexOf(displaced), new Pin(displaced.app, from / rows, from % rows));
            }
            changed.set(pins.indexOf(app), new Pin(app.app, column, row));
            return new DesktopShortcuts(changed);
        }
    }
}
