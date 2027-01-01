package cn.paperfly.workbench.data;

import cn.paperfly.workbench.model.AppDisplayProfile;
import cn.paperfly.workbench.model.DraftReloadFilter;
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
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.List;
import java.util.Set;

/** Synchronous, serialized repository. The Android facade runs all calls on its storage executor. */
public final class WorkspaceRepository {
    private final WorkspaceStorage storage;
    private final WorkspaceCodec codec = new WorkspaceCodec();
    private WorkspaceLibrary library;
    private String committed;

    public WorkspaceRepository(WorkspaceStorage storage) { this.storage = storage; }

    public synchronized WorkspaceLibrary load() throws IOException {
        if (library != null) return library;
        String existing = storage.read();
        WorkspaceLibrary loaded = existing == null
                ? codec.migrateLegacy(storage.legacyComponents(), storage.legacyParallelPresets())
                : codec.decode(existing, storage::legacyParallelPresets);
        String encoded = codec.encode(loaded);
        if (existing == null || !existing.equals(encoded)) storage.write(encoded); // Commit migrations before publishing the cache.
        library = loaded;
        committed = encoded;
        return library;
    }

    public synchronized void saveCurrent(WorkspaceDefinition current) throws IOException {
        commit(load().withCurrent(current));
    }
    public synchronized WorkspaceLibrary updateScenes(java.util.function.UnaryOperator<SceneLibrary> change)
            throws IOException {
        WorkspaceLibrary previous = load();
        try { commit(previous.withScenes(change.apply(previous.scenes))); }
        catch (IllegalArgumentException error) { throw new IOException("场景设置无效", error); }
        return library;
    }

    public synchronized WorkspaceLibrary applyScene(WorkspaceDefinition current, ScenePreset scene) throws IOException {
        WorkspaceLibrary previous = load();
        try {
            WorkspaceDefinition next = scene.applyTo(current);
            ScenePreset active = new ScenePreset(scene.id, scene.name, scene.kind, scene.slots, scene.percent,
                    next.cards.subList(0, scene.slots));
            commit(previous.withCurrent(next).withScenes(previous.scenes.withActive(active))
                    .withMenuPreferences(previous.menuPreferences.withWorkspaceMode(WorkspaceMode.PARALLEL)));
        } catch (IllegalArgumentException error) {
            throw new IOException("场景与现有分屏冲突，请为每个格位选择不同的完整卡片", error);
        }
        return library;
    }

    public synchronized WorkspaceLibrary setPortraitChoice(String packageName, WorkspaceLibrary.PortraitChoice choice)
            throws IOException {
        WorkspaceLibrary current = load();
        WorkspaceLibrary updated;
        try { updated = current.withPortraitChoice(packageName, choice); }
        catch (IllegalArgumentException invalid) { throw new IOException("应用标识无效", invalid); }
        commit(updated);
        return library;
    }
    public synchronized WorkspaceLibrary setDisplayProfile(String packageName, AppDisplayProfile profile)
            throws IOException {
        WorkspaceLibrary current = load();
        WorkspaceLibrary updated;
        try { updated = current.withDisplayProfile(packageName, profile); }
        catch (IllegalArgumentException invalid) { throw new IOException("应用标识无效", invalid); }
        commit(updated);
        return library;
    }
    public synchronized WorkspaceLibrary setImeWidthCompat(String packageName, ImeWidthCompatChoice choice)
            throws IOException {
        WorkspaceLibrary current = load();
        WorkspaceLibrary updated;
        try { updated = current.withImeWidthCompat(packageName, choice); }
        catch (IllegalArgumentException invalid) { throw new IOException("输入法标识无效", invalid); }
        commit(updated);
        return library;
    }
    public synchronized WorkspaceLibrary setAutoImportRecentApps(boolean enabled) throws IOException {
        commit(load().withAutoImportRecentApps(enabled));
        return library;
    }
    public synchronized WorkspaceLibrary setDesktopGestures(DesktopGestures gestures) throws IOException {
        if (gestures == null) throw new IOException("桌面手势设置无效");
        commit(load().withDesktopGestures(gestures));
        return library;
    }
    public synchronized WorkspaceLibrary setReloadAppPolicy(ReloadAppPolicy policy) throws IOException {
        if (policy == null) throw new IOException("启动加载策略无效");
        commit(load().withReloadAppPolicy(policy));
        return library;
    }
    public synchronized WorkspaceDefinition prepareReloadDraft(Set<String> runningKeys) throws IOException {
        WorkspaceLibrary current = load();
        WorkspaceDefinition filtered = DraftReloadFilter.apply(current.current, current.reloadAppPolicy, runningKeys);
        if (filtered != current.current) saveCurrent(filtered);
        return filtered;
    }
    public synchronized WorkspaceLibrary setMenuPreferences(MenuPreferences preferences) throws IOException {
        if (preferences == null) throw new IOException("菜单设置无效");
        commit(load().withMenuPreferences(preferences));
        return library;
    }
    public synchronized WorkspaceLibrary setDesktopShortcuts(DesktopShortcuts shortcuts) throws IOException {
        if (shortcuts == null) throw new IOException("桌面快捷方式无效");
        commit(load().withDesktopShortcuts(shortcuts));
        return library;
    }
    public synchronized WorkspaceLibrary setParallelLayouts(ParallelLayoutPreferences layouts) throws IOException {
        if (layouts == null) throw new IOException("多任务布局设置无效");
        commit(load().withParallelLayouts(layouts));
        return library;
    }
    public synchronized WorkspaceLibrary saveCurrentAndParallelLayouts(
            WorkspaceDefinition current, ParallelLayoutPreferences layouts) throws IOException {
        if (current == null || layouts == null) throw new IOException("工作台配置无效");
        commit(load().withCurrent(current).withParallelLayouts(layouts));
        return library;
    }
    synchronized WorkspaceDefinition enterRecentIfEnabled(List<String> components) throws IOException {
        WorkspaceLibrary current = load();
        return current.shouldAutoImportRecentApps() ? enterRecent(components) : current.current;
    }
    public synchronized WorkspaceDefinition enterRecent(List<String> components)throws IOException{
        WorkspaceDefinition current=cn.paperfly.workbench.model.RecentWorkspace.merge(load().current,components);
        saveCurrent(current);return current;
    }
    public synchronized WorkspaceDefinition saveAs(WorkspaceDefinition current,String name) throws IOException {
        if(name==null||name.trim().isEmpty())throw new IOException("请输入组合名称");
        WorkspaceDefinition saved=current.withOptions(current.options.recipe()).named(java.util.UUID.randomUUID().toString(),name.trim());
        java.util.List<WorkspaceDefinition> list=new java.util.ArrayList<>(load().saved);list.add(saved);
        commit(load().withSaved(list));return saved;
    }
    public synchronized WorkspaceDefinition activate(String id) throws IOException {
        WorkspaceDefinition saved=find(id);
        WorkspaceDefinition current=saved.named(WorkspaceDefinition.CURRENT_ID,saved.name);
        commit(load().withCurrent(current).withScenes(load().scenes.withActive(null)));return current;
    }
    public synchronized void rename(String id,String name) throws IOException {
        if(name==null||name.trim().isEmpty())throw new IOException("请输入组合名称");
        WorkspaceDefinition saved=find(id);java.util.List<WorkspaceDefinition> list=new java.util.ArrayList<>(load().saved);
        list.set(list.indexOf(saved),saved.named(saved.id,name.trim()));
        commit(load().withSaved(list));
    }
    public synchronized void overwrite(String id,WorkspaceDefinition current) throws IOException {
        WorkspaceDefinition saved=find(id);java.util.List<WorkspaceDefinition> list=new java.util.ArrayList<>(load().saved);
        list.set(list.indexOf(saved),current.withOptions(current.options.recipe()).named(saved.id,saved.name));
        commit(load().withSaved(list));
    }
    public synchronized void delete(String id) throws IOException {
        WorkspaceDefinition saved=find(id);java.util.List<WorkspaceDefinition> list=new java.util.ArrayList<>(load().saved);list.remove(saved);
        commit(load().withSaved(list));
    }
    private WorkspaceDefinition find(String id)throws IOException {
        for(WorkspaceDefinition saved:load().saved)if(saved.id.equals(id))return saved;
        throw new IOException("这个工作台组合已删除");
    }
    private void commit(WorkspaceLibrary updated)throws IOException {
        String encoded=codec.encode(updated);if(encoded.equals(committed))return;
        storage.write(encoded);library=updated;committed=encoded;
    }
}
