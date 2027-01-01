package cn.paperfly.workbench.activation;

import android.app.*;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import android.app.RemoteInput;
import cn.paperfly.workbench.MainActivity;
import cn.paperfly.workbench.R;

/** A user-started pairing session keeps discovery alive while the system pairing dialog is open. */
public final class WirelessActivationService extends Service implements WirelessActivation.Listener {
    public static final String PREPARE="prepare",PAIR="pair",CONNECT="connect",CANCEL="cancel";
    static final String CHANNEL="wireless_activation_v2";
    private static final String LEGACY_CHANNEL="wireless_activation",REPLY="pairing_code";
    private static final int NOTIFICATION=41;
    private final Handler main=new Handler(Looper.getMainLooper());
    private WirelessActivation activation;
    private boolean listening;
    private int alertedPairingPort;
    private final Runnable expire=()->{if(activation!=null)activation.cancel();stopSelf();};
    @Override public void onCreate(){
        super.onCreate();
        NotificationManager notifications=getSystemService(NotificationManager.class);
        notifications.deleteNotificationChannel(LEGACY_CHANNEL);
        NotificationChannel channel=new NotificationChannel(CHANNEL,"无线激活",NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("在系统无线调试配对弹窗打开时输入 6 位配对码");
        notifications.createNotificationChannel(channel);
        activation=WirelessActivation.get(this);
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        startForeground(NOTIFICATION,notification(activation.snapshot()));
        if (!WirelessActivation.primaryUser()) {
            // A stale notification must not start discovery or pair in another user's space.
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if(!listening){listening=true;activation.discover(this,true);activation.observe(this);}
        main.removeCallbacks(expire);main.postDelayed(expire,180000);
        String action=intent==null?PREPARE:intent.getAction();
        if(CANCEL.equals(action)){activation.cancel();stopSelf();return START_NOT_STICKY;}
        if(PAIR.equals(action)){
            android.os.Bundle reply=RemoteInput.getResultsFromIntent(intent);
            String code=reply!=null&&reply.getCharSequence(REPLY)!=null?reply.getCharSequence(REPLY).toString():intent.getStringExtra("code");
            activation.pair(code,intent.getIntExtra("port",0));intent.removeExtra("code");
        }else if(CONNECT.equals(action))activation.activate(intent.getIntExtra("port",0));else activation.prepare();
        return START_NOT_STICKY;
    }
    @Override public void changed(WirelessActivation.Snapshot state){
        if(state.ready&&!state.busy){
            // No ADB session or foreground pairing service is required after bootstrap.
            stopForeground(STOP_FOREGROUND_REMOVE);
            PendingIntent open=PendingIntent.getActivity(this,3,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            getSystemService(NotificationManager.class).notify(42,new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_workbench)
                    .setContentTitle("工作台已激活").setContentText("点击回到纸飞工作台2.0，无需保持调试连接")
                    .setContentIntent(open).setAutoCancel(true).build());stopSelf();
        }else{
            boolean alert=state.pairingPort!=0&&state.pairingPort!=alertedPairingPort;
            if(alert)alertedPairingPort=state.pairingPort;
            else if(state.pairingPort==0)alertedPairingPort=0;
            getSystemService(NotificationManager.class).notify(NOTIFICATION,notification(state,alert));
        }
    }
    private Notification notification(WirelessActivation.Snapshot state){return notification(state,false);}
    private Notification notification(WirelessActivation.Snapshot state,boolean alert){
        Intent open=new Intent(this,WirelessActivationActivity.class).putExtra(WirelessActivationActivity.RETURN_AFTER_ACTIVATION,true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content=PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Intent reply=new Intent(this,WirelessActivationService.class).setAction(PAIR);
        int replyFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) replyFlags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent pairing=PendingIntent.getForegroundService(this,1,reply,replyFlags);
        RemoteInput input=new RemoteInput.Builder(REPLY).setLabel(state.pairingPort!=0?"输入 6 位配对码":"输入配对码，或“端口 配对码”").build();
        Notification.Action action=new Notification.Action.Builder(null,"输入配对码",pairing).addRemoteInput(input).build();
        Intent cancel=new Intent(this,WirelessActivationService.class).setAction(CANCEL);
        PendingIntent stopping=PendingIntent.getService(this,2,cancel,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        boolean canPair=!state.busy&&!state.wirelessOff;
        String detail=canPair&&state.pairingPort!=0?state.message+"\n请保持系统配对弹窗打开，再下拉通知输入配对码。":state.message;
        Notification.Builder builder=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_workbench).setContentTitle("纸飞工作台2.0 · 无线激活")
                .setContentText(state.message).setStyle(new Notification.BigTextStyle().bigText(detail))
                .setContentIntent(content).setCategory(Notification.CATEGORY_STATUS).setOnlyAlertOnce(!alert).setOngoing(true);
        if(canPair)builder.addAction(action);
        if(state.paired&&!state.busy&&state.pairingPort==0){
            Intent connectIntent=new Intent(this,WirelessActivationService.class).setAction(CONNECT);
            PendingIntent connectAction=PendingIntent.getForegroundService(this,4,connectIntent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(null,"连接并继续",connectAction).build());
        }
        return builder.addAction(new Notification.Action.Builder(null,"取消",stopping).build()).build();
    }
    @Override public void onDestroy(){
        main.removeCallbacks(expire);if(listening){activation.unobserve(this);activation.discover(this,false);}super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
