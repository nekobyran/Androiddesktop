package cn.paperfly.workbench.activation;

/** Manufacturer-specific guidance only; never changes system settings or disables authentication. */
final class AdbPrerequisites {
    static final String PRIMARY_USER_HINT = "请切回系统主空间，安装并打开纸飞工作台。"
            + "系统分身、第二空间或其他用户中的工作台无法连接主空间的服务，重复配对也无法解决。";

    static boolean wirelessSupported(boolean systemSupportsPairing, boolean primaryUser) {
        return primaryUser && systemSupportsPairing;
    }
    static boolean needsChargingGuide(String manufacturer){return "HONOR".equalsIgnoreCase(manufacturer)||"HUAWEI".equalsIgnoreCase(manufacturer);}
    static boolean needsXiaomiSecurityGuide(String manufacturer){return "XIAOMI".equalsIgnoreCase(manufacturer)||"REDMI".equalsIgnoreCase(manufacturer)||"POCO".equalsIgnoreCase(manufacturer);}
    static boolean needsSecureInputGuide(String manufacturer){return needsXiaomiSecurityGuide(manufacturer);}
    static boolean waitingForWireless(int wireless,boolean hasCandidates,int attempts,boolean afterPairing){
        return wireless==0&&!hasCandidates&&attempts==0&&!afterPairing;
    }
    static boolean showWirelessOff(boolean disabled,boolean ready,int pairingPort,int connectPort){
        return disabled&&!ready&&pairingPort==0&&connectPort==0;
    }
    static String connectionHint(String manufacturer,int usb,int wireless,int charging,boolean paired){
        if(!paired)return (wireless==0?"系统无线调试已关闭，请先开启。":"未发现本机连接端口。")
                +"首次使用请点“开始首次配对”，已配对过请点“已配对过？直接连接”。";
        if(wireless==0)return "系统无线调试已关闭，请开启后点“连接并继续”。";
        if(needsChargingGuide(manufacturer)&&(usb==0||charging==0))
            return "配对信息已保留。请在开发者选项开启“仅充电模式下允许 ADB 调试”和“USB 调试”，再关闭并重新开启“无线调试”，返回点“连接并继续”。无需连接电脑或重复配对。";
        if(needsXiaomiSecurityGuide(manufacturer))
            return "配对信息已保留，但尚未发现本机连接端口。小米 / MIUI 请在开发者选项开启“USB 调试”和“USB 调试（安全设置）”，关闭并重新开启“无线调试”，再点“连接并继续”；也可在高级选项填写系统显示的连接端口。";
        return "配对信息已保留，但尚未发现本机连接端口。请关闭并重新开启无线调试，再点“连接并继续”；也可在高级选项填写系统显示的连接端口。";
    }
    static String launchFailureHint(int exitCode,String output,boolean primaryUser){
        String text=output==null?"":output;
        if(exitCode==41||text.contains("Use a standard ADB shell")){
            if(text.contains("uid=0)")||text.contains("uid=0 ")||text.endsWith("uid=0"))
                return "当前无线调试以 Root 身份（UID 0）运行，无法通过普通 ADB 方式启动。请关闭开发者选项中的“Root 调试”或停用 ADB Root 模块后重试（Android 14+ 也可选择 Root 激活）。";
            return "当前 ADB Shell 不是标准 shell 身份（UID 2000），请关闭 Root 调试或使用标准无线调试后重试。";
        }
        if(exitCode==42||text.contains("OpenWorkbench is not installed")){
            if(!primaryUser)
                return "当前位于手机分身、应用双开或辅助用户空间，无线激活仅支持在主用户中安装并启动纸飞工作台2.0。";
            return "本机包管理器未找到纸飞工作台2.0安装包，请确认已在主用户正常安装后重试。";
        }
        if(exitCode==43||text.contains("app_process is unavailable"))
            return "当前系统缺少 app_process 运行环境，无法启动本机工作台服务。";
        if(exitCode==44)
            return "工作台助手未能持续运行。请保持设备解锁，在工作台首页重试连接，或改用电脑 USB 激活。";
        return null;
    }
}
