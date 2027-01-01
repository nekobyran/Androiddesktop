package cn.paperfly.workbench;

/** Identifies the shell-only Xiaomi input restriction without guessing when the property is unavailable. */
final class LiveInputCompatibility {
    static final String SECURE_INPUT_PROPERTY="persist.security.adbinput";
    static final String SECURE_INPUT_BLOCKED="secureInputBlocked";
    static final String SECURE_INPUT_NOT_NEEDED="secureInputNotNeeded";

    private LiveInputCompatibility() {}

    static boolean mayNeedSecureInputGuide(String manufacturer,int serviceUid){
        return "xiaomi".equalsIgnoreCase(manufacturer)&&serviceUid==2000;
    }

    static boolean needsSecureInputGuide(String manufacturer,int serviceUid,String property,boolean securityRejected){
        if(!mayNeedSecureInputGuide(manufacturer,serviceUid))return false;
        return securityRejected||"0".equals(property)||"false".equalsIgnoreCase(property);
    }

    static boolean isSecurityRejection(Throwable error){
        while(error!=null){
            if(error instanceof SecurityException)return true;
            error=error.getCause();
        }
        return false;
    }
}
