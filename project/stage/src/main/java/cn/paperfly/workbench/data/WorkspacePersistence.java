package cn.paperfly.workbench.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import cn.paperfly.workbench.model.AppDisplayProfile;
import cn.paperfly.workbench.model.ImeWidthCompatChoice;
import cn.paperfly.workbench.model.MenuPreferences;
import cn.paperfly.workbench.model.DesktopGestures;
import cn.paperfly.workbench.model.DesktopShortcuts;
import cn.paperfly.workbench.model.ParallelLayoutPreferences;
import cn.paperfly.workbench.model.ReloadAppPolicy;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import cn.paperfly.workbench.model.WorkspaceLibrary;
import java.io.IOException;
import cn.paperfly.workbench.model.SceneLibrary;
import cn.paperfly.workbench.model.ScenePreset;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** One storage queue per app process. Never shares the input/rendering or PSS sampling queue. */
public final class WorkspacePersistence {
    private static final long SAVE_DEBOUNCE_MS = 350L;
    private static WorkspacePersistence instance;
    private final ExecutorService storage = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WorkspaceRepository repository;
    private final Object pendingLock = new Object();
    private WorkspaceDefinition pendingCurrent;
    private Consumer<String> pendingCurrentFailed;
    private final Runnable flushCurrentTask = this::flushCurrent;

    private WorkspacePersistence(Context context) { repository = new WorkspaceRepository(new AndroidWorkspaceStorage(context)); }

    public static synchronized WorkspacePersistence get(Context context) {
        if (instance == null) instance = new WorkspacePersistence(context.getApplicationContext());
        return instance;
    }

    public void loadCurrent(Consumer<WorkspaceDefinition> loaded, Consumer<String> failed) {
        flushCurrent();
        storage.execute(() -> {
            try {
                WorkspaceDefinition current = repository.load().current;
                main.post(() -> loaded.accept(current));
            } catch (IOException error) { main.post(() -> failed.accept(error.getMessage())); }
        });
    }

    public void saveCurrent(WorkspaceDefinition current, Consumer<String> failed) {
        synchronized (pendingLock) {
            pendingCurrent = current;
            pendingCurrentFailed = failed;
        }
        main.removeCallbacks(flushCurrentTask);
        main.postDelayed(flushCurrentTask, SAVE_DEBOUNCE_MS);
    }

    public void flushCurrent() {
        main.removeCallbacks(flushCurrentTask);
        WorkspaceDefinition current;
        Consumer<String> failed;
        synchronized (pendingLock) {
            current = pendingCurrent;
            failed = pendingCurrentFailed;
            pendingCurrent = null;
            pendingCurrentFailed = null;
        }
        if (current == null) return;
        storage.execute(() -> {
            try { repository.saveCurrent(current); }
            catch (IOException error) {
                if (failed != null) main.post(() -> failed.accept(error.getMessage()));
            }
        });
    }

    private interface Operation<T>{T run()throws IOException;}
    private <T> void submit(Operation<T> operation,Consumer<T> done,Consumer<String> failed){
        flushCurrent();
        storage.execute(()->{try{T value=operation.run();main.post(()->done.accept(value));}
            catch(IOException e){main.post(()->failed.accept(e.getMessage()));}});
    }
    public void library(Consumer<WorkspaceLibrary> done,Consumer<String> failed){submit(repository::load,done,failed);}
    public void updateScenes(java.util.function.UnaryOperator<SceneLibrary> change,
                             Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.updateScenes(change), done, failed);
    }

    public void applyScene(WorkspaceDefinition current, ScenePreset scene,
                           Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.applyScene(current, scene), done, failed);
    }

    public void setPortraitChoice(String packageName, WorkspaceLibrary.PortraitChoice choice,
                                  Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setPortraitChoice(packageName, choice), done, failed);
    }
    public void setDisplayProfile(String packageName, AppDisplayProfile profile,
                                  Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setDisplayProfile(packageName, profile), done, failed);
    }
    public void setImeWidthCompat(String packageName, ImeWidthCompatChoice choice,
                                  Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setImeWidthCompat(packageName, choice), done, failed);
    }
    public void setAutoImportRecentApps(boolean enabled, Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setAutoImportRecentApps(enabled), done, failed);
    }
    public void setDesktopGestures(DesktopGestures gestures, Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setDesktopGestures(gestures), done, failed);
    }
    public void setReloadAppPolicy(ReloadAppPolicy policy, Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setReloadAppPolicy(policy), done, failed);
    }
    public void prepareReloadDraft(Set<String> runningKeys, Consumer<WorkspaceDefinition> done, Consumer<String> failed) {
        Set<String> copy = runningKeys == null ? null : new HashSet<>(runningKeys);
        submit(() -> repository.prepareReloadDraft(copy), done, failed);
    }
    public void setMenuPreferences(MenuPreferences preferences, Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setMenuPreferences(preferences), done, failed);
    }
    public void setDesktopShortcuts(DesktopShortcuts shortcuts, Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setDesktopShortcuts(shortcuts), done, failed);
    }
    public void setParallelLayouts(ParallelLayoutPreferences layouts, Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        submit(() -> repository.setParallelLayouts(layouts), done, failed);
    }
    public void saveCurrentAndParallelLayouts(WorkspaceDefinition current, ParallelLayoutPreferences layouts,
                                              Consumer<WorkspaceLibrary> done, Consumer<String> failed) {
        main.removeCallbacks(flushCurrentTask);
        synchronized (pendingLock) {
            pendingCurrent = null;
            pendingCurrentFailed = null;
        }
        storage.execute(() -> {
            try {
                WorkspaceLibrary updated = repository.saveCurrentAndParallelLayouts(current, layouts);
                main.post(() -> done.accept(updated));
            } catch (IOException error) {
                main.post(() -> failed.accept(error.getMessage()));
            }
        });
    }
    public void saveAs(WorkspaceDefinition current,String name,Consumer<WorkspaceDefinition> done,Consumer<String> failed){submit(()->repository.saveAs(current,name),done,failed);}
    public void activate(String id,Consumer<WorkspaceDefinition> done,Consumer<String> failed){submit(()->repository.activate(id),done,failed);}
    public void enterRecent(java.util.List<String> components, boolean automatic,
                            Consumer<WorkspaceDefinition> done, Consumer<String> failed) {
        java.util.List<String> copy = new java.util.ArrayList<>(components);
        submit(() -> automatic ? repository.enterRecentIfEnabled(copy) : repository.enterRecent(copy), done, failed);
    }
    public void rename(String id,String name,Runnable done,Consumer<String> failed){submit(()->{repository.rename(id,name);return true;},v->done.run(),failed);}
    public void overwrite(String id,WorkspaceDefinition current,Runnable done,Consumer<String> failed){submit(()->{repository.overwrite(id,current);return true;},v->done.run(),failed);}
    public void delete(String id,Runnable done,Consumer<String> failed){submit(()->{repository.delete(id);return true;},v->done.run(),failed);}
}
