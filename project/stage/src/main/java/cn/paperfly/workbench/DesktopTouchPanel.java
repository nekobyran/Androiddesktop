package cn.paperfly.workbench;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only a single direct multitouch screen with bounded slots or Type A tracking IDs. */
final class DesktopTouchPanel {
    private static final Pattern DEVICE = Pattern.compile("(?m)^add device [0-9]+: (/dev/input/event[0-9]+)$");
    private static final Pattern AXIS = Pattern.compile(
            "(?m)^\\s*(?:ABS \\(0003\\): )?(002f|0035|0036|0039) +: value -?[0-9]+, min 0, max ([0-9]{1,9}),");
    final String path;
    final int slots, maxX, maxY;
    final boolean typeA;

    private DesktopTouchPanel(String path, int slots, int maxX, int maxY, boolean typeA) {
        this.typeA = typeA;
        this.path = path;
        this.slots = slots;
        this.maxX = maxX;
        this.maxY = maxY;
    }

    static DesktopTouchPanel find(String capabilities, boolean emulator) {
        DesktopTouchPanel result = null;
        Matcher devices = DEVICE.matcher(capabilities);
        while (devices.find()) {
            int next = capabilities.indexOf("\nadd device ", devices.end());
            String block = capabilities.substring(devices.end(), next < 0 ? capabilities.length() : next);
            if (!block.contains("INPUT_PROP_DIRECT")
                    && !(emulator && block.contains("name:     \"virtio_input_multi_touch_1\""))) continue;
            int maxSlot = -1, x = 0, y = 0, tracking = 0;
            Matcher axis = AXIS.matcher(block);
            while (axis.find()) {
                int max = Integer.parseInt(axis.group(2));
                switch (axis.group(1)) {
                    case "002f": maxSlot = max; break;
                    case "0035": x = max; break;
                    case "0036": y = max; break;
                    case "0039": tracking = max; break;
                }
            }
            // Protocol A has no ABS_MT_SLOT. Use its bounded tracking ID as a stable index.
            boolean typeA = maxSlot == -1;
            if (typeA) maxSlot = tracking;
            if (maxSlot < 2 || maxSlot > 31 || x == 0 || y == 0 || tracking == 0) continue;
            if (result != null) return null;
            result = new DesktopTouchPanel(devices.group(1), maxSlot + 1, x, y, typeA);
        }
        return result;
    }
}
