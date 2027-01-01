package cn.paperfly.workbench.model;

/**
 * Controls which draft applications are loaded when re-entering the workbench
 * (cold start or after explicit exit; warm Home resume and explicit saved recipe
 * launches are unaffected).
 */
public enum ReloadAppPolicy {
    /** Keep only draft apps whose background tasks are still alive in the system. */
    KEEP_RUNNING,
    /** Always start with an empty workspace while preserving saved recipes and Dock entries. */
    START_EMPTY,
    /** Always restore all cards from the last saved draft, cold-launching killed apps if needed. */
    RESTORE_LAST;

    public static final ReloadAppPolicy DEFAULT = KEEP_RUNNING;
}
