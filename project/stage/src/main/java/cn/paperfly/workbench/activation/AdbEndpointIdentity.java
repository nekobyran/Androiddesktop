package cn.paperfly.workbench.activation;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Discovery hints can exclude another device, but never replace loopback or ADB authentication. */
final class AdbEndpointIdentity {
    private static final int MAX_API_VERSION_LENGTH = 16;
    private static final Pattern API_VERSION = Pattern.compile("([0-9]+)(?:\\.[0-9]+)?");

    private AdbEndpointIdentity() {}

    static boolean local(boolean localAddress, String deviceModel, int deviceApi,
            String advertisedModel, String advertisedApi) {
        if (!localAddress) return false;
        if (advertisedModel != null && !advertisedModel.trim().isEmpty()
                && !advertisedModel.trim().equalsIgnoreCase(deviceModel)) return false;
        if (advertisedApi == null) return true;
        String api = advertisedApi.trim();
        if (api.isEmpty()) return true;
        if (advertisedApi.length() > MAX_API_VERSION_LENGTH) return false;

        Matcher version = API_VERSION.matcher(api);
        if (!version.matches()) return false;
        try {
            // The local SDK_INT contains only the major version.
            return Integer.parseInt(version.group(1)) == deviceApi;
        } catch (NumberFormatException invalidMajor) {
            return false;
        }
    }
}
