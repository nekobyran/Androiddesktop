package cn.paperfly.workbench.activation;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import cn.paperfly.workbench.ActivationHost;
import cn.paperfly.stageadb.AdbConnection;
import cn.paperfly.stageadb.AdbStream;
import cn.paperfly.stageadb.PairingConnectionCtx;
import java.io.Closeable;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** User-initiated local ADB bootstrap. Window operations continue exclusively through the Binder. */
public final class WirelessActivation {
    static boolean primaryUser() {
        return android.os.Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(0));
    }
    public interface Listener{void changed(Snapshot snapshot);}
    public static final class Snapshot {
        public final String message;public final boolean busy,ready,paired,wirelessOff;public final int pairingPort,connectPort;
        Snapshot(String message,boolean busy,boolean paired,int pairing,int connect,boolean wirelessOff){
            this.busy=busy;this.paired=paired;pairingPort=pairing;connectPort=connect;ready=ActivationHost.ready();
            this.wirelessOff=AdbPrerequisites.showWirelessOff(wirelessOff,ready,pairing,connect);
            this.message=this.wirelessOff&&busy?"无线调试已关闭。请在系统设置中开启，等待期间会自动继续连接。":message;
        }
    }
    private static WirelessActivation instance;
    public static synchronized WirelessActivation get(Context context){if(instance==null)instance=new WirelessActivation(context.getApplicationContext());return instance;}
    private final Context context;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Set<Listener> listeners=new HashSet<>();
    private final Set<Object> discoveryOwners=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Object ports=new Object();
    private final LocalAdbDiscovery discovery;
    private final ActivationDiagnostics diagnostics;
    private volatile int pairingPort,connectPort,generation;
    private volatile AdbEndpointCatalog.Endpoint[] connectCandidates=new AdbEndpointCatalog.Endpoint[0];
    private volatile Closeable current;
    private boolean busy,wirelessOff;
    private int diagnosticGeneration;
    private String lastDebugState;
    private volatile String phase="idle";
    private String message="开启系统无线调试后，可在本机配对并激活";
    private WirelessActivation(Context context){
        this.context=context;diagnostics=ActivationDiagnostics.get(context);discovery=new LocalAdbDiscovery(context,(pairing,connect)->{
            pairingPort=pairing;connectCandidates=connect;connectPort=connect.length==0?0:connect[0].port;
            synchronized(ports){ports.notifyAll();}publish();},diagnostics);
        ActivationHost.observe(()->{if(ActivationHost.ready())wirelessOff=false;
        if(!busy){
            if(ActivationHost.shizukuReady())message="已激活 · 工作台通过 Shizuku 运行";
            else if(ActivationHost.rootReady())message="已激活 · 工作台通过 Root 服务运行";
            else message=ActivationHost.ready()?"已激活 · 工作台通过本机服务运行":"尚未激活或服务已停止，请选择激活方式";
        }publish();});
    }
    public void observe(Listener listener){listeners.add(listener);listener.changed(snapshot());}
    public void unobserve(Listener listener){listeners.remove(listener);}
    public void discover(Object owner,boolean enabled){
        if(enabled)discoveryOwners.add(owner);else discoveryOwners.remove(owner);
        diagnostics.record("owner "+owner.getClass().getSimpleName()+" enabled="+enabled+" count="+discoveryOwners.size());
        if(discoveryOwners.isEmpty())discovery.stop();else discovery.start();
    }
    private boolean paired(){return context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).getBoolean("paired",false);}
    public Snapshot snapshot(){return snapshot(paired());}
    private Snapshot snapshot(boolean paired){return new Snapshot(message,busy,paired,pairingPort,connectPort,wirelessOff);}
    void recheckWirelessOff(){
        if(busy||!wirelessOff)return;
        int token=generation;
        worker.execute(()->{
            AdbDebugState debug=AdbDebugState.read(context);
            main.post(()->{
                if(token!=generation||busy||!wirelessOff||debug.wireless==0)return;
                wirelessOff=false;
                message=debug.connectionHint(paired());
                publish();
            });
        });
    }
    public void prepare(){
        if(!busy){
            wirelessOff=false;
            message="请在系统「无线调试」中选「使用配对码配对设备」，再从通知输入。"
                    +"若设置页直接返回，请先启用开发者选项并连上可信 Wi-Fi，再点配对。";
            publish();
        }
    }
    public void pair(String input,int explicitPort){
        PairingInput parsed;try{parsed=PairingInput.parse(input,explicitPort);}catch(IllegalArgumentException error){message=error.getMessage();publish();return;}
        if(!begin("正在与本机安全配对…"))return;int token=generation;
        worker.execute(()->{
            String peer=null;
            try{
                phase="pairing";readDebugState(token);
                int port=parsed.port!=0?parsed.port:awaitPort(true,token);AdbIdentity identity=AdbIdentity.load(context);check(token);
                byte[] password=parsed.code.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                try(PairingConnectionCtx pairing=new PairingConnectionCtx("127.0.0.1",port,password,identity.key,identity.certificate,"OpenWorkbench")){
                    current=pairing;check(token);pairing.start();peer=pairing.getPairedDeviceGuid();check(token);
                }finally{Arrays.fill(password,(byte)0);current=null;}
                context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit().putBoolean("paired",true).apply();
                diagnostics.record("paired peer="+ActivationDiagnostics.fingerprint(peer)+" port="+port);
                update(token,"配对成功，正在启动本机工作台服务…");start(identity,0,token,peer);
            }catch(Throwable error){fail(token,error,true,parsed.code,peer);}
            finally{ActivationAttempt.release();}
        });
    }
    public void activate(int explicitPort){
        if(explicitPort<0||explicitPort>65535){message="连接端口无效";publish();return;}
        if(ActivationHost.ready()){message="已经激活，可以直接进入工作台";publish();return;}
        if(!begin("正在连接本机无线调试…"))return;int token=generation;
        worker.execute(()->{
            try{start(AdbIdentity.load(context),explicitPort,token,null);}
            catch(Throwable error){fail(token,error,false);}
            finally{ActivationAttempt.release();}
        });
    }
    private void start(AdbIdentity identity,int explicitPort,int token,String expectedPeer)throws Exception{
        phase="connect";
        try(AdbConnection connection=connect(identity,explicitPort,token,expectedPeer)){
            phase="launch";try(AdbStream stream=connection.open("shell,v2,raw:"+ActivationHost.startupCommand(context))){
                String output=ShellV2Result.read(stream.openInputStream());check(token);
                saveStartupOutputSafely(output);
            }
            phase="binder";long deadline=SystemClock.elapsedRealtime()+12000;
            while(!ActivationHost.shellReady()&&SystemClock.elapsedRealtime()<deadline){check(token);Thread.sleep(150);}
            if(!ActivationHost.shellReady())throw new IOException("本机服务未连接");
        }finally{current=null;}
        // Success requires the authenticated Binder to survive closing the ADB transport.
        Thread.sleep(600);check(token);if(!ActivationHost.shellReady())throw new IOException("本机服务随调试连接断开，请重新激活");
        try{
            context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit().putString("method","wireless")
                    .putLong("activated_at",System.currentTimeMillis()).putInt("service_uid",2000).putBoolean("adb_connection_closed",true)
                    .remove("last_error_type").remove("last_error_phase").remove("last_error_detail").apply();
        }catch(Throwable ignored){}
        main.post(()->{if(token==generation){busy=false;wirelessOff=false;message="无线激活成功 · 调试连接已断开，可以进入工作台";publish();}});
    }
    private AdbDebugState readDebugState(int token){
        AdbDebugState debug=AdbDebugState.read(context);
        String state=debug.diagnostic();
        if(token!=diagnosticGeneration||!state.equals(lastDebugState)){
            diagnosticGeneration=token;
            lastDebugState=state;
            diagnostics.record("debug state "+state);
        }
        return debug;
    }
    private AdbConnection connect(AdbIdentity identity,int explicitPort,int token,String expectedPeer)throws Exception{
        Set<Integer> triedOnce=new LinkedHashSet<>(),exhausted=new LinkedHashSet<>();
        Map<Integer,Integer> portAttempts=new LinkedHashMap<>();
        int totalAttempts=0,maxAttempts=expectedPeer!=null?6:4,maxPerPort=expectedPeer!=null?3:1;
        Exception failure=null;
        diagnostics.record("connect begin expected="+ActivationDiagnostics.fingerprint(expectedPeer));
        context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit()
                .putString("connection_mode",explicitPort==0?"automatic":"manual").putBoolean("paired_peer_filter",expectedPeer!=null)
                .putInt("connection_attempts",0).putString("attempted_ports","").remove("connected_port")
                .remove("startup_output").putBoolean("adb_connection_closed",false).apply();
        long deadline=SystemClock.elapsedRealtime()+20000;
        String observed=null;
        if(explicitPort!=0)readDebugState(token);
        long nextEnvironmentCheck=0;
        boolean prompted=false;
        while(totalAttempts<maxAttempts){
            check(token);int port=explicitPort;
            if(port==0){
                synchronized(ports){
                    while(port==0){
                        long now=SystemClock.elapsedRealtime();
                        if(now>=nextEnvironmentCheck){
                            AdbDebugState debug=readDebugState(token);
                            boolean disabled=AdbPrerequisites.waitingForWireless(debug.wireless,pairingPort!=0||connectCandidates.length!=0,totalAttempts,expectedPeer!=null);
                            if(disabled!=prompted){prompted=disabled;setWirelessOff(token,disabled);}
                            nextEnvironmentCheck=now+1000;
                        }
                        String candidates=ActivationDiagnostics.candidates(connectCandidates);
                        if(!candidates.equals(observed)){observed=candidates;diagnostics.record("connect candidates="+candidates);}
                        check(token);
                        port=AdbEndpointCatalog.nextPort(connectCandidates,expectedPeer,triedOnce);
                        if(port==0&&expectedPeer!=null)port=AdbEndpointCatalog.nextPort(connectCandidates,expectedPeer,exhausted);
                        long remaining=deadline-SystemClock.elapsedRealtime();
                        if(port!=0||remaining<=0)break;
                        ports.wait(Math.min(remaining,250));
                    }
                }
            }
            if(port==0||SystemClock.elapsedRealtime()>=deadline)break;
            if(prompted){prompted=false;setWirelessOff(token,false);}
            int count=portAttempts.getOrDefault(port,0)+1;
            portAttempts.put(port,count);
            triedOnce.add(port);
            if(count>=maxPerPort)exhausted.add(port);
            totalAttempts++;
            AdbConnection connection=null;boolean connected=false;
            diagnostics.record("connect attempt port="+port+" try="+count);
            context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit()
                    .putString("attempted_ports",portAttempts.keySet().toString()).putInt("connection_attempts",totalAttempts).apply();
            try{
                connection=new AdbConnection.Builder("127.0.0.1",port).setApi(Build.VERSION.SDK_INT)
                        .setPrivateKey(identity.key).setCertificate(identity.certificate).setDeviceName("OpenWorkbench").build();
                current=connection;check(token);
                long timeout=Math.min(12000,Math.max(1,deadline-SystemClock.elapsedRealtime()));
                if(!connection.connect(timeout,TimeUnit.MILLISECONDS,true))throw new IOException("连接超时");
                check(token);connected=true;
                context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit()
                        .putInt("connected_port",port).putInt("connection_attempts",totalAttempts).apply();
                return connection;
            }catch(InterruptedException error){throw error;}
            catch(Exception error){failure=error;
                diagnostics.record("connect failed port="+port+" try="+count+" type="+error.getClass().getSimpleName());
                if(explicitPort!=0)throw error;
                update(token,expectedPeer!=null?"配对已生效，正在等待本机调试服务就绪并重试…":"正在更新本机调试端口并重试…");
                if(expectedPeer!=null&&count<maxPerPort){
                    long waitMs=Math.min(700L*count,Math.max(0,deadline-SystemClock.elapsedRealtime()));
                    if(waitMs>0){synchronized(ports){ports.wait(waitMs);}}
                }
            }finally{if(!connected){if(connection!=null)try{connection.close();}catch(Exception ignored){}current=null;}}
        }
        if(failure!=null)throw failure;
        diagnostics.record("connect exhausted candidates="+ActivationDiagnostics.candidates(connectCandidates));
        throw new IOException("未发现连接端口");
    }
    private int awaitPort(boolean pairing,int token)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+10000;
        synchronized(ports){for(;;){check(token);int port=pairing?pairingPort:connectPort;if(port!=0)return port;
            long remaining=deadline-SystemClock.elapsedRealtime();if(remaining<=0)throw new IOException(pairing?"未发现配对端口":"未发现连接端口");ports.wait(Math.min(remaining,250));}}
    }
    private boolean begin(String status){if(busy)return false;
        if(!ActivationAttempt.acquire()){message="已有激活操作正在处理，请稍候。";publish();return false;}
        busy=true;wirelessOff=false;generation++;diagnostics.record("begin operation="+generation);
        context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit().putLong("operation_started_at",System.currentTimeMillis())
                .remove("last_error_type").remove("last_error_phase").remove("last_error_detail").remove("last_error_at").apply();
        message=status;publish();return true;}
    public void cancel(){generation++;Closeable c=current;if(c!=null)new Thread(()->{try{c.close();}catch(Exception ignored){}},"wireless-cancel").start();busy=false;wirelessOff=false;message="已取消无线激活";synchronized(ports){ports.notifyAll();}publish();}
    private void setWirelessOff(int token,boolean disabled){
        main.post(()->{if(token==generation&&busy){wirelessOff=disabled;publish();}});
    }
    private void check(int token)throws InterruptedException{if(token!=generation)throw new InterruptedException("Cancelled");}
    private void update(int token,String value){main.post(()->{if(token==generation){message=value;publish();}});}
    private void saveStartupOutputSafely(String output){
        try{
            context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit()
                    .putString("startup_output",ShellV2Result.sanitizeOutput(output)).apply();
        }catch(Throwable ignored){}
    }
    private static String safeErrorType(Throwable error){
        if(error==null)return "Throwable";
        try{String type=error.getClass().getSimpleName();return type.isEmpty()?error.getClass().getName():type;}
        catch(Throwable ignored){return "Throwable";}
    }
    private static String safeErrorMessage(Throwable error){
        if(error==null)return null;
        try{return error.getMessage();}
        catch(Throwable ignored){return null;}
    }
    private void fail(int token,Throwable error,boolean pairing,String... sensitiveValues){
        String failedPhase=phase;
        String errorMessage=safeErrorMessage(error);
        AdbDebugState missingPort="connect".equals(failedPhase)&&error instanceof IOException&&"未发现连接端口".equals(errorMessage)
                ?AdbDebugState.read(context):null;
        String errorType=safeErrorType(error);
        String formattedDetail;
        try{formattedDetail=DiagnosticRedactor.formatThrowableDetail(error,sensitiveValues);}
        catch(Throwable ignored){formattedDetail=errorType;}
        final String detail=formattedDetail;
        main.post(()->{if(token!=generation)return;busy=false;wirelessOff=missingPort!=null&&missingPort.wireless==0;
        try{
            String event="failed phase="+failedPhase+" type="+errorType;
            if(error instanceof ShellV2Result.ExitException)event+=" exit="+((ShellV2Result.ExitException)error).exitCode;
            try{diagnostics.record(event);diagnostics.freezeFailure();}catch(Throwable ignored){}
            message=pairing?"配对或启动未完成。请保持系统配对弹窗打开，检查配对码；已显示配对成功时可直接点“连接并继续”。":"激活未完成。请开启无线调试；首次使用先配对，也可在高级选项手动填写连接端口。";
            if(pairing&&!"pairing".equals(failedPhase))message="配对已完成，但连接或启动服务未完成。无需重复输入配对码，可点“连接并继续”重试，或在高级选项中填写系统显示的连接端口。";
            else if(error instanceof cn.paperfly.stageadb.AdbPairingRequiredException)
                message="本机调试连接未接受当前配对。请核对系统显示的连接端口；端口正确时，请重新配对授权。";
            if(error instanceof IOException&&errorMessage!=null&&errorMessage.startsWith("未发现"))message=errorMessage+"。可在高级选项填写系统显示的端口重试。";
            if(missingPort!=null)message=missingPort.connectionHint(paired());
            if("launch".equals(failedPhase)&&error instanceof ShellV2Result.ExitException){
                ShellV2Result.ExitException exit=(ShellV2Result.ExitException)error;
                String hint=AdbPrerequisites.launchFailureHint(exit.exitCode,exit.output,primaryUser());
                if(hint!=null)message=hint;
            }
            try{
                context.getSharedPreferences("wireless_activation",Context.MODE_PRIVATE).edit().putString("last_error_type",errorType)
                        .putString("last_error_phase",failedPhase).putString("last_error_detail",detail).putLong("last_error_at",System.currentTimeMillis()).apply();
            }catch(Throwable ignored){}
        }finally{publish();}});}
    private void publish(){
        boolean paired=paired();
        if(wirelessOff&&(pairingPort!=0||connectPort!=0)){
            wirelessOff=false;
            if(!busy)message=ActivationPresentation.discoveredHint(pairingPort!=0,paired);
        }
        Snapshot snapshot=snapshot(paired);
        for(Listener listener:new ArrayList<>(listeners))listener.changed(snapshot);
    }
}
