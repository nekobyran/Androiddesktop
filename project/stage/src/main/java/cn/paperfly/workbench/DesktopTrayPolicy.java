package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import cn.paperfly.workbench.model.DesktopTrayPreferences;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Item;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Placement;

/** Pure-Java formatting, narrow-width folding and monitoring rules for the PC extended tray. */
final class DesktopTrayPolicy {
    private DesktopTrayPolicy() {}

    /**
     * Separates confirmed Bluetooth audio devices from transport-agnostic external input peripherals
     * so wired/USB keyboards or mice are never mislabeled as connected Bluetooth devices.
     */
    record BluetoothState(int bluetoothCount, int peripheralCount, String summary) {
        static final BluetoothState NONE = new BluetoothState(0, 0, "");
        boolean bluetoothConnected() { return bluetoothCount > 0; }
        boolean hasAnyDevice() { return bluetoothCount > 0 || peripheralCount > 0; }
    }

    record MemoryBrief(String primary, String secondary) {
        static final MemoryBrief UNAVAILABLE = new MemoryBrief("--", "暂不可用");
    }

    record PowerBrief(String primary, String secondary) {
        static final PowerBrief UNAVAILABLE = new PowerBrief("--", "功耗");
    }

    static Placement effectivePlacement(DesktopTrayPreferences prefs, Item item, boolean barCollapsed) {
        Placement raw = prefs.placement(item);
        if (barCollapsed && raw == Placement.BAR) return Placement.TRAY;
        return raw;
    }

    static boolean showChevron(DesktopTrayPreferences prefs) {
        return prefs.anyEnabled();
    }

    static boolean needsPowerSampling(DesktopTrayPreferences prefs, boolean popupOpen, boolean barCollapsed) {
        Placement placement = prefs.placement(Item.POWER);
        if (placement == Placement.HIDDEN) return false;
        return popupOpen || (placement == Placement.BAR && !barCollapsed);
    }

    static boolean needsMemorySampling(DesktopTrayPreferences prefs, boolean popupOpen, boolean barCollapsed) {
        Placement placement = prefs.placement(Item.MEMORY);
        if (placement == Placement.HIDDEN) return false;
        return popupOpen || (placement == Placement.BAR && !barCollapsed);
    }

    static boolean needsBluetoothMonitor(DesktopTrayPreferences prefs, boolean popupOpen, boolean barCollapsed) {
        Placement placement = prefs.placement(Item.BLUETOOTH);
        if (placement == Placement.HIDDEN) return false;
        return popupOpen || (placement == Placement.BAR && !barCollapsed);
    }

    static boolean needsVolumeMonitor(DesktopTrayPreferences prefs, boolean popupOpen, boolean barCollapsed) {
        Placement placement = prefs.placement(Item.VOLUME);
        if (placement == Placement.HIDDEN) return false;
        return popupOpen || (placement == Placement.BAR && !barCollapsed);
    }

    /** Deduplicates and formats confirmed Bluetooth audio devices separately from external peripherals. */
    static BluetoothState resolveBluetooth(List<String> bluetoothAudioDevices, List<String> externalInputDevices) {
        List<String> btList = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        collectNames(bluetoothAudioDevices, btList, seen);
        List<String> inputList = new ArrayList<>();
        collectNames(externalInputDevices, inputList, seen);
        int btCount = btList.size();
        int inputCount = inputList.size();
        if (btCount == 0 && inputCount == 0) return BluetoothState.NONE;
        String summary;
        if (btCount > 0 && inputCount == 0) {
            summary = joinLimited(btList);
        } else if (btCount == 0) {
            summary = "外设：" + joinLimited(inputList);
        } else {
            summary = joinLimited(btList) + " · 外设：" + inputList.get(0)
                    + (inputCount > 1 ? " 等" : "");
        }
        return new BluetoothState(btCount, inputCount, summary);
    }

    private static String joinLimited(List<String> items) {
        int count = items.size();
        if (count == 1) return items.get(0);
        if (count == 2) return items.get(0) + " · " + items.get(1);
        return items.get(0) + " · " + items.get(1) + " 等 " + count + " 台";
    }

    private static void collectNames(List<String> source, List<String> out, Set<String> seen) {
        if (source == null) return;
        for (String raw : source) {
            if (raw == null) continue;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            String normalized = trimmed.toLowerCase(Locale.ROOT);
            if (seen.add(normalized)) out.add(trimmed);
        }
    }

    static int volumePercent(int current, int max, boolean muted) {
        if (muted || max <= 0 || current <= 0) return 0;
        return Math.max(0, Math.min(100, Math.round(current * 100f / max)));
    }

    static int volumeIndexForPercent(int percent, int max) {
        if (max <= 0) return 0;
        int clamped = Math.max(0, Math.min(100, percent));
        return Math.max(0, Math.min(max, Math.round(clamped * max / 100f)));
    }

    static MemoryBrief formatMemory(long availableKb, long totalKb) {
        if (availableKb < 0 || totalKb <= 0 || availableKb > totalKb) return MemoryBrief.UNAVAILABLE;
        long usedKb = totalKb - availableKb;
        int percent = (int) Math.max(0L, Math.min(100L, Math.round(usedKb * 100.0 / totalKb)));
        return new MemoryBrief(percent + "%", formatGigabytes(usedKb) + "/" + formatGigabytes(totalKb) + "G");
    }

    private static String formatGigabytes(long kb) {
        double gb = kb / (1024.0 * 1024.0);
        if (gb >= 10.0) return String.format(Locale.US, "%.0f", gb);
        return String.format(Locale.US, "%.1f", gb);
    }

    static PowerBrief formatPower(PowerMonitorPolicy.Snapshot snap) {
        if (snap == null || !snap.hasAnyMetric()) return PowerBrief.UNAVAILABLE;
        String primary;
        if (snap.hasPower()) {
            double watts = Math.abs(snap.smoothedWatts);
            String prefix = snap.powerState == PowerMonitorPolicy.PowerState.CHARGING ? "+" : "";
            primary = watts >= 10.0
                    ? String.format(Locale.US, "%s%.0fW", prefix, watts)
                    : String.format(Locale.US, "%s%.1fW", prefix, watts);
        } else {
            primary = String.format(Locale.US, "%.0f°C", snap.temperatureC);
        }
        String secondary = snap.hasTemperature()
                ? String.format(Locale.US, "%.1f°C", snap.temperatureC)
                : (snap.powerState == PowerMonitorPolicy.PowerState.CHARGING ? "充电中" : "功耗");
        return new PowerBrief(primary, secondary);
    }
}
