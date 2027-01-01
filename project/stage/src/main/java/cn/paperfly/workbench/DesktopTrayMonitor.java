package cn.paperfly.workbench;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.input.InputManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;

import java.util.ArrayList;
import java.util.List;

import cn.paperfly.workbench.DesktopTrayPolicy.BluetoothState;

/**
 * Permission-free event-driven monitor for PC tray media volume and connected Bluetooth
 * audio/input peripherals. Registers listeners only while the corresponding tray items are active.
 */
final class DesktopTrayMonitor {
    private static final String ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String ACTION_STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION";
    // API 31+ AudioDeviceInfo BLE audio constants (compileSdk 34, safe to compare by int).
    private static final int TYPE_BLE_HEADSET = 26;
    private static final int TYPE_BLE_SPEAKER = 27;
    private static final int TYPE_BLE_BROADCAST = 30;
    private static final int[] EXTERNAL_PERIPHERAL_SOURCES = {
            InputDevice.SOURCE_MOUSE,
            InputDevice.SOURCE_KEYBOARD,
            InputDevice.SOURCE_TOUCHPAD,
            InputDevice.SOURCE_GAMEPAD,
            InputPolicy.SOURCE_BLUETOOTH_STYLUS
    };

    interface Listener {
        void onVolumeChanged(int percent, boolean muted);
        void onBluetoothChanged(BluetoothState state);
    }

    private final Context appContext;
    private final AudioManager audioManager;
    private final InputManager inputManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Listener listener;

    private boolean listeningBluetooth;
    private boolean listeningVolume;
    private boolean volumeReceiverRegistered;
    private int cachedMaxVolume = -1;
    private int lastVolumeIndex = -1;
    private int lastVolumePercent = -1;
    private boolean lastMuted;
    private BluetoothState lastBluetooth = BluetoothState.NONE;
    private boolean bluetoothDispatched;

    private final AudioDeviceCallback audioDeviceCallback = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) { refreshBluetooth(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) { refreshBluetooth(); }
    };

    private final InputManager.InputDeviceListener inputDeviceListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { refreshBluetooth(); }
        @Override public void onInputDeviceRemoved(int deviceId) { refreshBluetooth(); }
        @Override public void onInputDeviceChanged(int deviceId) { refreshBluetooth(); }
    };

    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            refreshVolume();
        }
    };

    DesktopTrayMonitor(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.audioManager = appContext.getSystemService(AudioManager.class);
        this.inputManager = appContext.getSystemService(InputManager.class);
        this.listener = listener;
    }

    void setListening(boolean bluetooth, boolean volume) {
        if (bluetooth != listeningBluetooth) {
            listeningBluetooth = bluetooth;
            if (bluetooth) registerBluetooth();
            else unregisterBluetooth();
        }
        if (volume != listeningVolume) {
            listeningVolume = volume;
            if (volume) registerVolume();
            else unregisterVolume();
        }
    }

    void release() {
        setListening(false, false);
    }

    int volumePercent() {
        return lastVolumePercent < 0 ? readVolumePercent() : lastVolumePercent;
    }

    boolean muted() {
        return lastVolumePercent < 0 ? readMuted() : lastMuted;
    }

    BluetoothState bluetoothState() {
        return bluetoothDispatched ? lastBluetooth : queryBluetooth();
    }

    void setMediaVolumePercent(int percent) {
        if (audioManager == null) return;
        try {
            int max = maxVolume();
            if (max <= 0) return;
            int target = DesktopTrayPolicy.volumeIndexForPercent(percent, max);
            boolean needUnmute = target > 0 && lastMuted;
            if (target == lastVolumeIndex && !needUnmute) return;
            if (needUnmute) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
            }
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            lastVolumeIndex = target;
            lastMuted = target == 0;
            lastVolumePercent = DesktopTrayPolicy.volumePercent(target, max, lastMuted);
            listener.onVolumeChanged(lastVolumePercent, lastMuted);
        } catch (RuntimeException ignored) {
        }
    }

    void syncVolumeNow() {
        if (audioManager == null) return;
        int max = maxVolume();
        int cur = readVolumeIndex();
        boolean mute = readMuted() || cur <= 0;
        int pct = DesktopTrayPolicy.volumePercent(cur, max, mute);
        lastVolumeIndex = cur;
        lastVolumePercent = pct;
        lastMuted = mute;
        listener.onVolumeChanged(pct, mute);
    }

    void toggleMute() {
        if (audioManager == null) return;
        try {
            int max = maxVolume();
            boolean currentlyMuted = readMuted() || readVolumeIndex() == 0;
            if (currentlyMuted) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                if (readVolumeIndex() == 0 && max > 0) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(1, max / 3), 0);
                }
            } else {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
            }
            syncVolumeNow();
        } catch (RuntimeException ignored) {
        }
    }

    void refreshNow() {
        if (listeningBluetooth) refreshBluetooth();
        if (listeningVolume) refreshVolume();
    }

    private void registerBluetooth() {
        try {
            if (audioManager != null) audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler);
        } catch (RuntimeException ignored) {
        }
        try {
            if (inputManager != null) inputManager.registerInputDeviceListener(inputDeviceListener, mainHandler);
        } catch (RuntimeException ignored) {
        }
        refreshBluetooth();
    }

    private void unregisterBluetooth() {
        try {
            if (audioManager != null) audioManager.unregisterAudioDeviceCallback(audioDeviceCallback);
        } catch (RuntimeException ignored) {
        }
        try {
            if (inputManager != null) inputManager.unregisterInputDeviceListener(inputDeviceListener);
        } catch (RuntimeException ignored) {
        }
    }

    private void registerVolume() {
        if (!volumeReceiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_VOLUME_CHANGED);
            filter.addAction(ACTION_STREAM_MUTE_CHANGED);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED);
                } else {
                    appContext.registerReceiver(volumeReceiver, filter);
                }
                volumeReceiverRegistered = true;
            } catch (RuntimeException ignored) {
                volumeReceiverRegistered = false;
            }
        }
        refreshVolume();
    }

    private void unregisterVolume() {
        if (volumeReceiverRegistered) {
            volumeReceiverRegistered = false;
            try {
                appContext.unregisterReceiver(volumeReceiver);
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void refreshVolume() {
        int max = maxVolume();
        int cur = readVolumeIndex();
        boolean mute = readMuted() || cur <= 0;
        int pct = DesktopTrayPolicy.volumePercent(cur, max, mute);
        if (cur == lastVolumeIndex && pct == lastVolumePercent && mute == lastMuted) return;
        lastVolumeIndex = cur;
        lastVolumePercent = pct;
        lastMuted = mute;
        listener.onVolumeChanged(pct, mute);
    }

    private int maxVolume() {
        if (cachedMaxVolume > 0 || audioManager == null) return Math.max(0, cachedMaxVolume);
        try {
            cachedMaxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        } catch (RuntimeException ignored) {
            cachedMaxVolume = 0;
        }
        return Math.max(0, cachedMaxVolume);
    }

    private int readVolumeIndex() {
        if (audioManager == null) return 0;
        try {
            return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    private int readVolumePercent() {
        int max = maxVolume();
        return DesktopTrayPolicy.volumePercent(readVolumeIndex(), max, readMuted());
    }

    private boolean readMuted() {
        if (audioManager == null) return false;
        try {
            return audioManager.isStreamMute(AudioManager.STREAM_MUSIC);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void refreshBluetooth() {
        BluetoothState next = queryBluetooth();
        if (bluetoothDispatched && next.equals(lastBluetooth)) return;
        bluetoothDispatched = true;
        lastBluetooth = next;
        listener.onBluetoothChanged(next);
    }

    private BluetoothState queryBluetooth() {
        List<String> audioNames = new ArrayList<>();
        if (audioManager != null) {
            try {
                AudioDeviceInfo[] outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                for (AudioDeviceInfo info : outputs) {
                    if (isBluetoothAudio(info.getType())) {
                        CharSequence name = info.getProductName();
                        if (name != null) audioNames.add(name.toString());
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        List<String> inputNames = new ArrayList<>();
        if (inputManager != null) {
            try {
                int[] ids = inputManager.getInputDeviceIds();
                for (int id : ids) {
                    InputDevice device = inputManager.getInputDevice(id);
                    if (isExternalBluetoothLikePeripheral(device)) {
                        inputNames.add(device.getName());
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        return DesktopTrayPolicy.resolveBluetooth(audioNames, inputNames);
    }

    private static boolean isBluetoothAudio(int type) {
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || type == AudioDeviceInfo.TYPE_HEARING_AID
                || type == TYPE_BLE_HEADSET
                || type == TYPE_BLE_SPEAKER
                || type == TYPE_BLE_BROADCAST;
    }

    private static boolean isExternalBluetoothLikePeripheral(InputDevice device) {
        if (device == null || device.isVirtual()) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !device.isExternal()) return false;
        boolean matchedSource = false;
        for (int source : EXTERNAL_PERIPHERAL_SOURCES) {
            if (device.supportsSource(source)) {
                matchedSource = true;
                break;
            }
        }
        if (!matchedSource) return false;
        String name = device.getName();
        return name != null && !name.trim().isEmpty();
    }
}
