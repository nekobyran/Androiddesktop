package cn.paperfly.workbench.activation;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import cn.paperfly.workbench.BuildConfig;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Locale;

/** Bounded private lifecycle evidence. Never pass codes, keys, credentials or command input here. */
final class ActivationDiagnostics {
    private static ActivationDiagnostics instance;
    private final SharedPreferences preferences;
    private final ArrayDeque<String> events=new ArrayDeque<>();
    private ActivationDiagnostics(Context context){preferences=context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE);}
    static synchronized ActivationDiagnostics get(Context context){
        if(instance==null)instance=new ActivationDiagnostics(context.getApplicationContext());
        return instance;
    }
    synchronized void record(String event){
        events.addLast(SystemClock.elapsedRealtime()+" "+event);
        while(events.size()>80)events.removeFirst();
        try{preferences.edit().putString("activation_trace",String.join("\n",events)).apply();}
        catch(Throwable ignored){}
    }
    synchronized void freezeFailure(){
        try{preferences.edit().putString("failure_trace",String.join("\n",events)).apply();}
        catch(Throwable ignored){}
    }
    String exportReport(Context context){
        NotificationManager nm=context.getSystemService(NotificationManager.class);
        boolean notifEnabled=nm!=null&&nm.areNotificationsEnabled();
        NotificationChannel channel=nm==null?null:nm.getNotificationChannel(WirelessActivationService.CHANNEL);
        int channelImportance=channel==null?-1:channel.getImportance();
        StringBuilder out=new StringBuilder();
        out.append("OpenWorkbench ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        out.append("device=").append(Build.MANUFACTURER).append(" / ").append(Build.MODEL)
                .append(" sdk=").append(Build.VERSION.SDK_INT).append(" (").append(Build.VERSION.RELEASE)
                .append(") user=").append(android.os.Process.myUid()/100000).append('\n');
        out.append("notifications=").append(notifEnabled).append(" channel_importance=").append(channelImportance).append('\n');
        out.append("debug=").append(AdbDebugState.read(context).diagnostic()).append('\n');
        out.append("paired=").append(preferences.getBoolean("paired",false))
                .append(" method=").append(preferences.getString("method","none"))
                .append(" mode=").append(preferences.getString("connection_mode","none"))
                .append(" attempts=").append(preferences.getInt("connection_attempts",0))
                .append(" ports=").append(preferences.getString("attempted_ports",""))
                .append(" connected=").append(preferences.getInt("connected_port",0)).append('\n');
        String phase=preferences.getString("last_error_phase",null);
        String type=preferences.getString("last_error_type",null);
        String detail=DiagnosticRedactor.sanitizeDetail(preferences.getString("last_error_detail",null));
        if(phase!=null||type!=null)out.append("last_error=").append(phase).append(" / ").append(type).append('\n');
        if(!detail.isEmpty())out.append("detail=").append(detail).append('\n');
        String endpoints=preferences.getString("discovery_endpoints",null);
        if(endpoints!=null&&!endpoints.isEmpty())out.append("endpoints=").append(endpoints).append('\n');
        String trace=preferences.getString("failure_trace",null);
        if(trace==null||trace.isEmpty())trace=preferences.getString("activation_trace","");
        if(!trace.isEmpty())out.append("trace:\n").append(trace);
        return out.toString();
    }
    static String fingerprint(String service){
        if(service==null)return "none";
        try{byte[] hash=MessageDigest.getInstance("SHA-256").digest(service.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder();for(int i=0;i<6;i++)result.append(String.format(Locale.ROOT,"%02x",hash[i]));return result.toString();
        }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    static String candidates(AdbEndpointCatalog.Endpoint[] endpoints){
        StringBuilder out=new StringBuilder();for(AdbEndpointCatalog.Endpoint endpoint:endpoints){
            if(out.length()>400)break;out.append(fingerprint(endpoint.service)).append(':').append(endpoint.port).append(' ');
        }return out.toString();
    }
}
