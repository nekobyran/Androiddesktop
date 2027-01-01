package cn.paperfly.workbench.activation;

/** A normal, approved connection permits one retry on the very same manager. */
final class ShizukuRecovery<T> {
    private T manager;
    private T helper;

    void attached(T owner, T service, boolean retry) {
        manager = retry ? null : owner;
        helper = retry ? null : service;
    }

    void cancel() {
        manager = null;
        helper = null;
    }

    void managerChanged(T current) {
        if (current != manager) cancel();
    }

    boolean claim(T current, T lost) {
        if (lost == null || lost != helper) return false;
        boolean same = manager != null && manager == current;
        cancel();
        return same;
    }
}
