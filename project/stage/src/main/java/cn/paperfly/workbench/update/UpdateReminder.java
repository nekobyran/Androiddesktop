package cn.paperfly.workbench.update;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import cn.paperfly.workbench.BuildConfig;
import java.time.LocalDate;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Public releases only. One process-wide lookup survives fast routing to the stage.
 * All preference access is serialized off the main thread. No timer or background job. */
public final class UpdateReminder {
    private static final Executor STORE = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static int generation;
    private static Runnable listener;
    private static Notice current;

    public static final class Notice {
        public final String version, notes;
        private final String confirmed,shown;
        Notice(String version,String notes,String confirmed,String shown) {
            this.version=version; this.notes=notes; this.confirmed=confirmed; this.shown=shown;
        }
    }

    private static SharedPreferences store(Context app) {
        return app.getSharedPreferences("public_update_reminder_v1",Context.MODE_PRIVATE);
    }

    public static void start(Context context,Runnable changed) {
        if (!UpdateClient.usesPublicSources()) return;
        listener=changed;
        Context app=context.getApplicationContext();
        STORE.execute(()->{
            SharedPreferences p=store(app);
            String today=LocalDate.now().toString();
            publish(p);
            if (!ReminderPolicy.due(p.getBoolean("enabled",true),p.getString("checked",""),today)) return;
            p.edit().putString("checked",today).remove("confirmed").apply();
            int request=++generation;
            new Thread(()->{
                try (UpdateClient client=new UpdateClient(app)) {
                    UpdateSource.Result result=client.checkDaily();
                    STORE.execute(()->{ if(request==generation) save(p,result); });
                } catch(Exception ignored) { /* Manual checks remain available when offline. */ }
            },"release-check").start();
        });
    }

    public static void stop(Runnable changed) { if(listener==changed) listener=null; }

    private static void save(SharedPreferences p,UpdateSource.Result result) {
        UpdateRelease r=result.release;
        if(r==null && result.checked!=UpdateSource.AUTO) {
            publish(p); // A single mirror may lag. Keep previously confirmed metadata.
            return;
        }
        p.edit().putString("confirmed",LocalDate.now().toString())
                .putString("version",r==null?"":r.version).putString("notes",r==null?"":r.notes).apply();
        publish(p);
    }

    public static void checkedManually(Context context,UpdateSource.Result result) {
        Context app=context.getApplicationContext();
        STORE.execute(()->{
            generation++;
            SharedPreferences p=store(app);
            p.edit().putString("shown",LocalDate.now().toString()).apply();
            save(p,result);
        });
    }

    private static void publish(SharedPreferences p) {
        String version=p.getString("version","");
        Notice next=ReminderPolicy.available(p.getBoolean("enabled",true),BuildConfig.VERSION_NAME,
                version,p.getString("skipped","")) ?
                new Notice(version,ReminderPolicy.readableNotes(p.getString("notes","")),
                        p.getString("confirmed",""),p.getString("shown","")) : null;
        MAIN.post(()->{ current=next; if(listener!=null) listener.run(); });
    }

    public static boolean available() { return current!=null; }

    public static Notice take(Context context) {
        Notice n=current;
        if(n==null) return null;
        String today=LocalDate.now().toString();
        if(!ReminderPolicy.canPrompt(n.confirmed,n.shown,today)) return null;
        current=new Notice(n.version,n.notes,n.confirmed,today);
        Context app=context.getApplicationContext();
        STORE.execute(()->store(app).edit().putString("shown",today).apply());
        return n;
    }

    public static void skip(Context context,String version) {
        current=null;
        if(listener!=null) listener.run();
        Context app=context.getApplicationContext();
        STORE.execute(()->{
            SharedPreferences p=store(app);
            p.edit().putString("skipped",version).apply();
            publish(p);
        });
    }

    public static void readEnabled(Context context,Consumer<Boolean> callback) {
        Context app=context.getApplicationContext();
        STORE.execute(()->{
            boolean enabled=store(app).getBoolean("enabled",true);
            MAIN.post(()->callback.accept(enabled));
        });
    }

    public static void enable(Context context,boolean enabled) {
        Context app=context.getApplicationContext();
        STORE.execute(()->{
            generation++;
            SharedPreferences p=store(app);
            p.edit().putBoolean("enabled",enabled).apply();
            publish(p);
        });
    }
}
