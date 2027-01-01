package cn.paperfly.workbench.model;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Global PC taskbar right-side extended tray item visibility preferences. */
public final class DesktopTrayPreferences {
    public enum Item {
        BLUETOOTH, VOLUME, POWER, MEMORY, SCREENSHOT
    }

    public enum Placement {
        BAR, TRAY, HIDDEN
    }

    public static final DesktopTrayPreferences DEFAULT = new DesktopTrayPreferences(defaultPlacements());

    public final Map<Item, Placement> placements;
    private final boolean anyEnabled;
    private final boolean anyOnBar;

    public DesktopTrayPreferences(Map<Item, Placement> placements) {
        Objects.requireNonNull(placements, "Missing desktop tray placements");
        EnumMap<Item, Placement> copy = new EnumMap<>(Item.class);
        boolean enabled = false;
        boolean onBar = false;
        for (Item item : Item.values()) {
            Placement placement = placements.get(item);
            Placement safe = Objects.requireNonNull(placement, "Missing tray placement for " + item);
            copy.put(item, safe);
            if (safe != Placement.HIDDEN) enabled = true;
            if (safe == Placement.BAR) onBar = true;
        }
        this.placements = Collections.unmodifiableMap(copy);
        this.anyEnabled = enabled;
        this.anyOnBar = onBar;
    }

    private static Map<Item, Placement> defaultPlacements() {
        EnumMap<Item, Placement> map = new EnumMap<>(Item.class);
        map.put(Item.BLUETOOTH, Placement.BAR);
        map.put(Item.VOLUME, Placement.BAR);
        map.put(Item.POWER, Placement.TRAY);
        map.put(Item.MEMORY, Placement.TRAY);
        map.put(Item.SCREENSHOT, Placement.TRAY);
        return map;
    }

    public Placement placement(Item item) {
        return placements.get(Objects.requireNonNull(item));
    }

    public DesktopTrayPreferences with(Item item, Placement placement) {
        Objects.requireNonNull(item);
        Objects.requireNonNull(placement);
        if (placements.get(item) == placement) return this;
        EnumMap<Item, Placement> next = new EnumMap<>(placements);
        next.put(item, placement);
        return new DesktopTrayPreferences(next);
    }

    public boolean anyEnabled() {
        return anyEnabled;
    }

    public boolean anyOnBar() {
        return anyOnBar;
    }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof DesktopTrayPreferences that
                && placements.equals(that.placements);
    }

    @Override public int hashCode() {
        return placements.hashCode();
    }
}
