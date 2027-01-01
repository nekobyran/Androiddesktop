package cn.paperfly.workbench.model;

/**
 * Per-IME width compatibility preference for local-IME virtual displays.
 *
 * <p>Stored globally on {@link WorkspaceLibrary} keyed by IME package name so user overrides
 * apply across drafts and saved recipes without mutating recipe cards or styles.
 */
public enum ImeWidthCompatChoice {
    /** Follow built-in IME compatibility rules and runtime overflow detection. */
    AUTO,
    /** Force virtual display width alignment to physical width for this IME. */
    ALIGN_WIDTH,
    /** Disable width alignment and keep 1:1 native pixel rendering for this IME. */
    NATIVE_1_1
}
