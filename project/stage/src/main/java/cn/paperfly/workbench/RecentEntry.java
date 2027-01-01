package cn.paperfly.workbench;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Read-only discovery on its own queue; a stopped entry screen never launches late. */
final class RecentEntry implements AutoCloseable {
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Reads reads=new Reads();
    private final Runnable onTimeout;
    private Runnable timeout;

    RecentEntry(){this(null);}
    RecentEntry(Runnable onTimeout){this.onTimeout=onTimeout;}

    // Leaving Home and timing out both cancel delivery, but neither can stop a
    // Binder call already occupying the sole reader. Stage keeps its normal queue.
    boolean waitingForHelper(){return reads.blockRetry(onTimeout!=null);}

    static final class Reads {
        private int generation;
        private volatile boolean reading;

        synchronized int generation(){return generation;}
        synchronized void cancel(){generation++;}
        boolean blockRetry(boolean timedEntry){return timedEntry&&reading;}

        void runIfCurrent(int request,Runnable read){
            // Serialize only the start decision with cancel(), never the IPC.
            synchronized(this){
                if(request!=generation)return;
                reading=true;
            }
            try{read.run();}
            finally{reading=false;}
        }
    }

    private int begin(){
        cancel();
        int request=reads.generation();
        if(onTimeout!=null){
            timeout=()->{
                if(!complete(request))return;
                onTimeout.run();
            };
            main.postDelayed(timeout,5000);
        }
        return request;
    }
    private boolean complete(int request){
        if(request!=reads.generation())return false;
        cancel();
        return true;
    }
    private void submit(int request,Runnable read){
        reader.execute(()->reads.runIfCurrent(request,read));
    }
    void load(Consumer<List<String>> loaded,Consumer<String> failed){
        int request=begin();
        submit(request,()->{
            try{
                IWorkbenchService service=BridgeState.service();
                if(service==null)throw new IllegalStateException("请先激活工作台");
                Bundle result=service.recentApplications();
                if(result==null||!result.getBoolean("success"))throw new IllegalStateException(result==null?"无法读取最近应用":result.getString("detail","无法读取最近应用"));
                List<String> components=result.getStringArrayList("components");
                if(components==null||components.isEmpty())throw new IllegalStateException("没有可接续的后台应用，可继续上次工作台或手动添加");
                main.post(()->{if(complete(request))loaded.accept(components);});
            }catch(Exception error){main.post(()->{if(complete(request))failed.accept(error.getMessage()==null?"无法读取最近应用":error.getMessage());});}
        });
    }
    void loadRunningBackground(Consumer<Set<String>> loaded, Runnable fallback){
        int request=begin();
        submit(request,()->{
            try{
                IWorkbenchService service=BridgeState.service();
                if(service==null)throw new IllegalStateException("服务未连接");
                Bundle result=service.runningBackgroundApps();
                if(result==null||!result.getBoolean("success"))throw new IllegalStateException("无法读取运行中的后台应用");
                List<String> keys=result.getStringArrayList("keys");
                Set<String> set=keys==null?Collections.emptySet():new HashSet<>(keys);
                main.post(()->{if(complete(request))loaded.accept(set);});
            }catch(Exception|LinkageError error){main.post(()->{if(complete(request))fallback.run();});}
        });
    }
    void cancel(){
        reads.cancel();
        if(timeout!=null){main.removeCallbacks(timeout);timeout=null;}
    }
    @Override public void close(){cancel();reader.shutdown();}
}
