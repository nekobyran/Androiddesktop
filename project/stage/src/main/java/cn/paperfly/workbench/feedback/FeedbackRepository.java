package cn.paperfly.workbench.feedback;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import cn.paperfly.workbench.BuildConfig;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Private support data only. Never reads or modifies the workspace or its schema. */
public final class FeedbackRepository {
    private static final Executor IO=Executors.newSingleThreadExecutor();
    private static final Executor NETWORK=new ThreadPoolExecutor(0,1,15,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),r->new Thread(r,"feedback-network"));
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private final Context app;
    private static final class StorageError extends IOException {}

    public FeedbackRepository(Context context){ app=context.getApplicationContext(); }

    private SharedPreferences store(){
        return app.getSharedPreferences("feedback_v1_"+BuildConfig.FEEDBACK_ORIGIN.substring(8),Context.MODE_PRIVATE);
    }

    private String identity() throws StorageError {
        String key=store().getString("identity","");
        if(!key.isEmpty())return key;
        byte[] bytes=new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder hex=new StringBuilder();
        for(byte b:bytes) hex.append(Integer.toHexString(256+(b&255)).substring(1));
        key=hex.toString();
        if(!store().edit().putString("identity",key).commit())throw new StorageError();
        return key;
    }

    public void read(Consumer<JSONObject> ready){
        IO.execute(()->{
            JSONObject draft;
            try { draft=new JSONObject(store().getString("draft","{}")); }
            catch(Exception invalid){ draft=new JSONObject(); }
            JSONObject result=draft;
            MAIN.post(()->ready.accept(result));
        });
    }

    public void save(JSONObject draft){
        IO.execute(()->store().edit().putString("draft",draft.toString()).commit());
    }

    public void submit(JSONObject ticket,Consumer<Long> success,Consumer<String> failure){
        IO.execute(()->{
            try {
                // Persist both the retry nonce and the owner before the first byte leaves the device.
                if(!store().edit().putString("draft",ticket.toString()).commit())throw new StorageError();
                String key=identity();
                NETWORK.execute(()->send(ticket,key,success,failure));
            } catch(StorageError error){
                MAIN.post(()->failure.accept("无法写入本地存储，未发送。请先复制内容。"));
            }
        });
    }

    private void send(JSONObject ticket,String key,Consumer<Long> success,Consumer<String> failure){
        try {
            long id=FeedbackClient.send("/submit",key,ticket).getLong("id");
            if(id<1)throw new IOException();
            IO.execute(()->{
                SharedPreferences p=store();
                if(FeedbackDraft.matches(p.getString("draft","{}"),ticket))p.edit().remove("draft").apply();
                MAIN.post(()->success.accept(id));
            });
        } catch(Exception error){
            String message=FeedbackFailure.submission(error);
            MAIN.post(()->failure.accept(message));
        }
    }

    public void list(long before,Consumer<JSONObject> success,Consumer<String> failure){
        IO.execute(()->{
            try {
                String key=identity();
                NETWORK.execute(()->load(before,key,success,failure));
            } catch(StorageError error){
                MAIN.post(()->failure.accept("无法保存本机凭据，请检查存储空间。"));
            }
        });
    }

    private void load(long before,String key,Consumer<JSONObject> success,Consumer<String> failure){
        try {
            JSONObject result=FeedbackClient.send("/mine",key,new JSONObject().put("before",before));
            result.getJSONArray("tickets");
            MAIN.post(()->success.accept(result));
        } catch(Exception error){
            MAIN.post(()->failure.accept("暂时无法获取反馈，请检查网络后重试。"));
        }
    }
}
