package cn.paperfly.workbench;

import java.util.Locale;

/**
 * Pure-Java battery power/temperature normalization, smoothing, formatting and sampling policy.
 * Kept free of Android dependencies so unit tests and architecture checks verify all edge cases.
 */
final class PowerMonitorPolicy {
    static final long INTERVAL_MS = 2000L;
    static final long NONE = -1L;

    /** BatteryManager.BATTERY_STATUS_* constants mirrored for pure-Java evaluation. */
    static final int STATUS_UNKNOWN = 1;
    static final int STATUS_CHARGING = 2;
    static final int STATUS_DISCHARGING = 3;
    static final int STATUS_NOT_CHARGING = 4;
    static final int STATUS_FULL = 5;

    private static final long IMPOSSIBLE_MILLIAMP_CURRENT = 25_000L;
    private static final long MICROAMP_HOUR_COUNTER_THRESHOLD = 50_000L;
    private static final int MIN_LEVEL_FOR_MILLI_COUNTER = 5;
    private static final int MIN_VOLTAGE_MV = 2500;
    private static final int MAX_VOLTAGE_MV = 16000;
    private static final double MAX_REASONABLE_WATTS = 250.0;
    private static final double WARM_TEMP_C = 39.0;
    private static final double HOT_TEMP_C = 43.0;
    private static final int SMOOTH_WINDOW = 3;

    enum ThermalLevel { NORMAL, WARM, HOT }
    enum PowerState { DISCHARGING, CHARGING, EXTERNAL_POWER, UNKNOWN }
    enum CurrentSource { INSTANT, INSTANT_MA, AVERAGE }
    enum CurrentUnit { UNKNOWN, MICROAMPS, MILLIAMPS }

    static final class RawSample {
        static final RawSample UNAVAILABLE = new RawSample(
                Long.MIN_VALUE, -1, Integer.MIN_VALUE, STATUS_UNKNOWN, -1, -1,
                Long.MIN_VALUE, -1, CurrentSource.INSTANT);

        final long currentRaw;
        final int voltageMv;
        final int temperatureDeciC;
        final int batteryStatus;
        final int plugged;
        final int levelPercent;
        final long chargeCounterRaw;
        final int vendorVoltageMv;
        final CurrentSource source;

        RawSample(long currentRaw, int voltageMv, int temperatureDeciC,
                  int batteryStatus, int plugged, int levelPercent) {
            this(currentRaw, voltageMv, temperatureDeciC, batteryStatus, plugged, levelPercent, Long.MIN_VALUE);
        }

        RawSample(long currentRaw, int voltageMv, int temperatureDeciC,
                  int batteryStatus, int plugged, int levelPercent, long chargeCounterRaw) {
            this(currentRaw, voltageMv, temperatureDeciC, batteryStatus, plugged, levelPercent,
                    chargeCounterRaw, -1, CurrentSource.INSTANT);
        }

        RawSample(long currentRaw, int voltageMv, int temperatureDeciC, int batteryStatus,
                  int plugged, int levelPercent, long chargeCounterRaw, int vendorVoltageMv, CurrentSource source) {
            this.vendorVoltageMv = vendorVoltageMv;
            this.source = source;
            this.currentRaw = currentRaw;
            this.voltageMv = voltageMv;
            this.temperatureDeciC = temperatureDeciC;
            this.batteryStatus = batteryStatus;
            this.plugged = plugged;
            this.levelPercent = levelPercent;
            this.chargeCounterRaw = chargeCounterRaw;
        }
    }

    static final class Snapshot {
        static final Snapshot EMPTY = new Snapshot(
                Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                PowerState.UNKNOWN, ThermalLevel.NORMAL, -1);

        final double smoothedWatts;
        final double instantWatts;
        final double currentMa;
        final double voltageV;
        final double temperatureC;
        final PowerState powerState;
        final ThermalLevel thermalLevel;
        final int levelPercent;

        Snapshot(double smoothedWatts, double instantWatts, double currentMa, double voltageV,
                 double temperatureC, PowerState powerState, ThermalLevel thermalLevel, int levelPercent) {
            this.smoothedWatts = smoothedWatts;
            this.instantWatts = instantWatts;
            this.currentMa = currentMa;
            this.voltageV = voltageV;
            this.temperatureC = temperatureC;
            this.powerState = powerState;
            this.thermalLevel = thermalLevel;
            this.levelPercent = levelPercent;
        }

        boolean hasPower() { return !Double.isNaN(smoothedWatts); }
        boolean hasTemperature() { return !Double.isNaN(temperatureC); }
        boolean hasCurrentAndVoltage() { return !Double.isNaN(currentMa) && !Double.isNaN(voltageV); }
        boolean hasAnyMetric() { return hasPower() || hasTemperature(); }
    }

    private final double[] recentWatts = new double[SMOOTH_WINDOW];
    private int windowCount;
    private int windowCursor;
    private long lastValidPowerTimeMs = Long.MIN_VALUE;
    private PowerState lastState = PowerState.UNKNOWN;
    private final CurrentScale instantScale = new CurrentScale();
    private final CurrentScale averageScale = new CurrentScale();
    private CurrentScale lastScale;
    private Snapshot latest = Snapshot.EMPTY;

    void reset() {
        resetSmoothing();
        lastValidPowerTimeMs = Long.MIN_VALUE;
        lastState = PowerState.UNKNOWN;
        instantScale.reset();
        averageScale.reset();
        lastScale = null;
        latest = Snapshot.EMPTY;
    }

    private void resetSmoothing() {
        windowCount = 0;
        windowCursor = 0;
    }

    Snapshot latest() {
        return latest;
    }

    Snapshot record(RawSample raw) {
        return record(raw, System.nanoTime() / 1_000_000L);
    }

    Snapshot record(RawSample raw, long timeMs) {
        if (raw == null) return latest;
        PowerState state = classifyPowerState(raw.batteryStatus, raw.plugged);
        boolean stateChanged = state != lastState;
        if (stateChanged || state != PowerState.DISCHARGING || raw.plugged != 0) {
            instantScale.clearEvidence();
            averageScale.clearEvidence();
        }
        if (stateChanged) {
            resetSmoothing();
            lastState = state;
        }
        if (raw.chargeCounterRaw >= MICROAMP_HOUR_COUNTER_THRESHOLD) {
            instantScale.rejectRebound(raw.chargeCounterRaw);
            averageScale.rejectRebound(raw.chargeCounterRaw);
        }
        double voltageV = voltageV(raw);
        double currentMa = Double.NaN;
        double instantWatts = Double.NaN;
        if (validCurrent(raw.currentRaw)) {
            CurrentScale scale = raw.source == CurrentSource.AVERAGE ? averageScale : instantScale;
            boolean sourceChanged = lastScale != null && scale != lastScale;
            CurrentUnit previous = scale.unit;
            scale.observe(raw, state, timeMs);
            if (sourceChanged || previous != scale.unit) {
                resetSmoothing();
            }
            lastScale = scale;
            double candidateMa = normalizeCurrentMa(raw.currentRaw, scale.unit);
            if (!Double.isNaN(voltageV) && !Double.isNaN(candidateMa)) {
                double watts = voltageV * (candidateMa / 1000.0);
                if (watts > 0.0 && watts <= MAX_REASONABLE_WATTS) {
                    currentMa = candidateMa;
                    instantWatts = watts;
                }
            } else if (!Double.isNaN(candidateMa)) {
                currentMa = candidateMa;
            }
        }
        double smoothedWatts = Double.NaN;
        if (!Double.isNaN(instantWatts)) {
            if (lastValidPowerTimeMs != Long.MIN_VALUE
                    && (timeMs < lastValidPowerTimeMs || timeMs - lastValidPowerTimeMs > 3 * INTERVAL_MS)) {
                resetSmoothing();
            }
            recentWatts[windowCursor] = instantWatts;
            windowCursor = (windowCursor + 1) % SMOOTH_WINDOW;
            if (windowCount < SMOOTH_WINDOW) windowCount++;
            double sum = 0.0;
            for (int i = 0; i < windowCount; i++) sum += recentWatts[i];
            smoothedWatts = sum / windowCount;
            lastValidPowerTimeMs = timeMs;
        }
        double tempC = normalizeTemperatureC(raw.temperatureDeciC);
        ThermalLevel thermal = classifyThermal(tempC);
        int level = raw.levelPercent >= 0 && raw.levelPercent <= 100 ? raw.levelPercent : -1;
        latest = new Snapshot(smoothedWatts, instantWatts, currentMa, voltageV, tempC, state, thermal, level);
        return latest;
    }

    static boolean active(boolean menuShowing, boolean detailShowing, boolean overlayVisible,
                          boolean paused, boolean stopped, boolean ending) {
        return !paused && !stopped && !ending && (menuShowing || detailShowing || overlayVisible);
    }

    static long nextDelayMs(boolean active, boolean immediate) {
        if (!active) return NONE;
        return immediate ? 0L : INTERVAL_MS;
    }

    static boolean shouldResampleImmediately(boolean stale, boolean active) {
        return stale && active;
    }

    static PowerState classifyPowerState(int batteryStatus, int plugged) {
        if (plugged > 0) {
            if (batteryStatus == STATUS_CHARGING) return PowerState.CHARGING;
            if (batteryStatus == STATUS_FULL || batteryStatus == STATUS_NOT_CHARGING) {
                return PowerState.EXTERNAL_POWER;
            }
        }
        if (batteryStatus == STATUS_DISCHARGING || plugged == 0) {
            return PowerState.DISCHARGING;
        }
        return PowerState.UNKNOWN;
    }

    static double normalizeVoltageV(int voltageMv) {
        if (voltageMv <= 0) return Double.NaN;
        if (voltageMv >= MIN_VOLTAGE_MV * 1000 && voltageMv <= MAX_VOLTAGE_MV * 1000) {
            return voltageMv / 1_000_000.0;
        }
        int mv = voltageMv < 100 ? voltageMv * 1000 : voltageMv;
        if (mv < MIN_VOLTAGE_MV || mv > MAX_VOLTAGE_MV) return Double.NaN;
        return mv / 1000.0;
    }

    private static double voltageV(RawSample raw) {
        double standard = normalizeVoltageV(raw.voltageMv);
        if (raw.vendorVoltageMv >= MIN_VOLTAGE_MV && raw.vendorVoltageMv <= MAX_VOLTAGE_MV
                && (Double.isNaN(standard) || raw.vendorVoltageMv / 1000 == raw.voltageMv)) {
            return raw.vendorVoltageMv / 1000.0;
        }
        return standard;
    }

    static boolean validCurrent(long raw) {
        // Reject unsupported values (including 32-bit sentinels) before latching a unit.
        return raw != 0 && Math.abs((double) raw) <= MAX_REASONABLE_WATTS * 1_000_000_000 / MIN_VOLTAGE_MV;
    }

    // CURRENT_NOW and CURRENT_AVERAGE may have different units on the same device.
    private static final class CurrentScale {
        CurrentUnit unit = CurrentUnit.UNKNOWN;
        private long lastTimeMs, lastCharge;
        private int drops;
        private long usedMicroAh;
        private double predictedMicroAh;

        void reset() {
            unit = CurrentUnit.UNKNOWN;
            clearEvidence();
        }

        void clearEvidence() {
            lastCharge = 0;
            drops = 0;
            usedMicroAh = 0;
            predictedMicroAh = 0;
        }

        void rejectRebound(long chargeCounterRaw) {
            if (lastCharge > 0 && chargeCounterRaw > lastCharge) {
                clearEvidence();
            }
        }

        void observe(RawSample raw, PowerState state, long timeMs) {
            if (!validCurrent(raw.currentRaw)) return;
            long magnitude = Math.abs(raw.currentRaw);
            if (unit == CurrentUnit.MICROAMPS || magnitude >= IMPOSSIBLE_MILLIAMP_CURRENT) {
                unit = CurrentUnit.MICROAMPS;
                return;
            }
            if (unit == CurrentUnit.MILLIAMPS) return;

            // A large uAh counter alone says nothing about the current unit. ColorOS
            // PMX110 reports whole volts + a precise mV extra, mA current and uAh charge.
            if (raw.source == CurrentSource.INSTANT_MA || (raw.chargeCounterRaw > 0
                    && raw.chargeCounterRaw < MICROAMP_HOUR_COUNTER_THRESHOLD
                    && raw.levelPercent >= MIN_LEVEL_FOR_MILLI_COUNTER)) {
                unit = CurrentUnit.MILLIAMPS;
                return;
            }

            // Other mixed-unit HALs: require two independent drops in remaining charge
            // consistent with mA integration. A single low uA reading or counter tick
            // must never be amplified 1000x. Ignore gaps, resets and external power.
            if (state != PowerState.DISCHARGING || raw.plugged != 0) {
                clearEvidence();
                return;
            }
            if (raw.chargeCounterRaw <= 0) {
                // Transiently missing charge counter: preserve evidence across short glitches;
                // long outages are discarded by the elapsed check once readings return.
                return;
            }
            if (raw.chargeCounterRaw < MICROAMP_HOUR_COUNTER_THRESHOLD) {
                clearEvidence();
                return;
            }
            long elapsed = timeMs - lastTimeMs;
            if (elapsed <= 0 || elapsed > 3 * INTERVAL_MS || raw.chargeCounterRaw > lastCharge) {
                clearEvidence();
            }
            if (lastCharge > 0) {
                predictedMicroAh += magnitude * elapsed / 3600.0;
                if (raw.chargeCounterRaw < lastCharge) {
                    usedMicroAh += lastCharge - raw.chargeCounterRaw;
                    drops++;
                    if (drops >= 2 && usedMicroAh >= 100
                            && usedMicroAh >= predictedMicroAh / 3 && usedMicroAh <= predictedMicroAh * 3) {
                        unit = CurrentUnit.MILLIAMPS;
                    }
                }
            }
            lastCharge = raw.chargeCounterRaw;
            lastTimeMs = timeMs;
        }
    }

    /**
     * Normalizes standard Android {@code BATTERY_PROPERTY_CURRENT_NOW} (microamps) into positive milliamps.
     */
    static double normalizeCurrentMa(long currentRaw) {
        return normalizeCurrentMa(currentRaw, CurrentUnit.MICROAMPS);
    }

    static double normalizeCurrentMa(long currentRaw, CurrentUnit unit) {
        if (!validCurrent(currentRaw)) return Double.NaN;
        double abs = Math.abs((double) currentRaw);
        if (unit == CurrentUnit.MILLIAMPS && abs < IMPOSSIBLE_MILLIAMP_CURRENT) {
            return abs;
        }
        return abs / 1000.0;
    }

    static double normalizeTemperatureC(int temperatureDeciC) {
        if (temperatureDeciC <= -500 || temperatureDeciC >= 1500) return Double.NaN;
        return temperatureDeciC / 10.0;
    }

    static ThermalLevel classifyThermal(double temperatureC) {
        if (Double.isNaN(temperatureC)) return ThermalLevel.NORMAL;
        if (temperatureC >= HOT_TEMP_C) return ThermalLevel.HOT;
        if (temperatureC >= WARM_TEMP_C) return ThermalLevel.WARM;
        return ThermalLevel.NORMAL;
    }

    private static String displayPower(Snapshot snapshot, boolean compact) {
        // A real trickle reading can disappear when rounded to one decimal watt.
        // Change the display unit only. Never infer the sensor's unit from a low value.
        double watts = snapshot.smoothedWatts;
        if (watts < 0.001) return compact ? "<1mW" : "<1 mW";
        String value = watts < 0.1
                ? Math.round(watts * 1000) + (compact ? "mW" : " mW")
                : String.format(Locale.ROOT, compact ? "%.1fW" : "%.1f W", watts);
        return snapshot.powerState == PowerState.CHARGING ? "+" + value : value;
    }

    static String formatWattsCompact(Snapshot snapshot) {
        return snapshot == null || !snapshot.hasPower() ? null : displayPower(snapshot, true);
    }

    static String formatTempCompact(Snapshot snapshot) {
        if (snapshot == null || !snapshot.hasTemperature()) return null;
        return String.format(Locale.ROOT, "%.1f℃", snapshot.temperatureC);
    }

    /** Compact text for the floating overlay badge and stage menu header chip. */
    static String compactSummary(Snapshot snapshot) {
        if (snapshot == null || !snapshot.hasAnyMetric()) return null;
        String power = formatWattsCompact(snapshot);
        String temp = formatTempCompact(snapshot);
        if (power != null && temp != null) return power + " · " + temp;
        return power != null ? power : temp;
    }

    static String overlayLabel(Snapshot snapshot) {
        String summary = compactSummary(snapshot);
        return summary != null ? summary : "采样中";
    }

    static String detailPowerValue(Snapshot snapshot) {
        if (snapshot == null || !snapshot.hasPower()) return "暂不可用";
        String watts = displayPower(snapshot, false);
        switch (snapshot.powerState) {
            case CHARGING:
                return watts + "（充电中）";
            case EXTERNAL_POWER:
                return watts + "（外接供电）";
            case DISCHARGING:
                return watts + "（放电）";
            default:
                return watts;
        }
    }

    static String detailTemperatureValue(Snapshot snapshot) {
        if (snapshot == null || !snapshot.hasTemperature()) return "暂不可用";
        String base = String.format(Locale.ROOT, "%.1f ℃", snapshot.temperatureC);
        switch (snapshot.thermalLevel) {
            case HOT:
                return base + " · 偏高";
            case WARM:
                return base + " · 偏热";
            default:
                return base;
        }
    }

    static String detailElectricalValue(Snapshot snapshot) {
        if (snapshot == null || !snapshot.hasCurrentAndVoltage()) return "暂不可用";
        if (snapshot.currentMa < 1) return String.format(Locale.ROOT, "<1 mA · %.2f V", snapshot.voltageV);
        return String.format(Locale.ROOT, "%d mA · %.2f V", Math.round(snapshot.currentMa), snapshot.voltageV);
    }
}
