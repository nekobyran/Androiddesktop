package cn.paperfly.workbench.activation;

final class ActivationPresentation {
    enum Method { WIRELESS, USB, SHIZUKU, ROOT }
    private ActivationPresentation(){}

    static Method initialMethod(String restored, boolean usbGuide, boolean wirelessSupported, Method connected) {
        if (restored != null) {
            for (Method method : Method.values()) if (method.name().equals(restored)) return method;
        }
        if (usbGuide) return Method.USB;
        if (connected != null) return connected;
        return wirelessSupported ? Method.WIRELESS : Method.USB;
    }

    /** The foreground pairing service owns its own request, independent of the selected panel. */
    static boolean needsDiscovery(Method selected, boolean wirelessSupported, boolean connected) {
        return selected == Method.WIRELESS && wirelessSupported && !connected;
    }

    /** Never paired and not connected another way: lead with pairing instead of reconnecting. */
    static boolean firstPairing(boolean paired,boolean ready){return !paired&&!ready;}
    static String discoveredHint(boolean pairingPortFound,boolean paired){
        if(pairingPortFound)return "已发现配对端口，请在通知中输入配对码。";
        return paired?"已发现连接端口，可以直接连接。"
                :"已发现连接端口。首次使用请点“开始首次配对”，已配对过可直接连接。";
    }
}
