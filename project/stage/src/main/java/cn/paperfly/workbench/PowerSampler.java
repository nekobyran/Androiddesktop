package cn.paperfly.workbench;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;

/**
 * App-layer read-only battery power and temperature sampler using public Android APIs.
 * Intended to run on a background executor so sticky-intent IPC never touches the UI thread.
 */
final class PowerSampler {
    private PowerSampler() {}

    private static long property(BatteryManager manager, int id) {
        try {
            return manager.getLongProperty(id);
        } catch (RuntimeException ignored) {
            return Long.MIN_VALUE;
        }
    }

    static PowerMonitorPolicy.RawSample sample(Context context) {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        long currentRaw = Long.MIN_VALUE;
        long chargeCounterRaw = Long.MIN_VALUE;
        // The Find X10 Pro Max reports CURRENT_NOW in mA even with a uAh counter.
        // Do not generalize this exception to every ColorOS device or CURRENT_AVERAGE.
        PowerMonitorPolicy.CurrentSource source = "PMX110".equalsIgnoreCase(Build.MODEL)
                ? PowerMonitorPolicy.CurrentSource.INSTANT_MA : PowerMonitorPolicy.CurrentSource.INSTANT;
        BatteryManager manager = null;
        try {
            manager = app.getSystemService(BatteryManager.class);
        } catch (RuntimeException ignored) {}
        if (manager != null) {
            currentRaw = property(manager, BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            if (!PowerMonitorPolicy.validCurrent(currentRaw)) {
                long averageRaw = property(manager, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE);
                if (PowerMonitorPolicy.validCurrent(averageRaw)) {
                    currentRaw = averageRaw;
                    source = PowerMonitorPolicy.CurrentSource.AVERAGE;
                }
            }
            chargeCounterRaw = property(manager, BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        }

        int vendorVoltageMv = -1;
        int voltageMv = -1;
        int tempDeciC = Integer.MIN_VALUE;
        int status = PowerMonitorPolicy.STATUS_UNKNOWN;
        int plugged = -1;
        int levelPercent = -1;
        try {
            Intent battery = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                voltageMv = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                tempDeciC = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, PowerMonitorPolicy.STATUS_UNKNOWN);
                plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) {
                    levelPercent = Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
                }
                // ColorOS may truncate EXTRA_VOLTAGE to whole volts in this same broadcast.
                vendorVoltageMv = battery.getIntExtra("battery_now_voltage_type", -1);
            }
        } catch (RuntimeException ignored) {}

        return new PowerMonitorPolicy.RawSample(
                currentRaw, voltageMv, tempDeciC, status, plugged, levelPercent, chargeCounterRaw,
                vendorVoltageMv, source);
    }
}
