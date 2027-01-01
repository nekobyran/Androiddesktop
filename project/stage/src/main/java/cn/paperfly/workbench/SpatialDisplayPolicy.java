package cn.paperfly.workbench;

/** Shared by the chooser and shell. Public virtual displays cannot supply a wired sink. */
final class SpatialDisplayPolicy {
    private SpatialDisplayPolicy() {}

    static boolean allowed(int id, boolean on, boolean presentation, boolean privateDisplay,
            String name, boolean wired) {
        return id > 0 && on && presentation && !privateDisplay && wired
                && name != null && !name.isEmpty() && !name.startsWith("OpenWorkbench ");
    }

    static boolean matchesStage(int hostTask, int owner, String hostPackage, int task, int user,
            boolean visible, String packageName, String className) {
        return task >= 0 && task == hostTask && user == owner && visible
                && hostPackage.equals(packageName)
                && "cn.paperfly.workbench.StageActivity".equals(className);
    }
}
