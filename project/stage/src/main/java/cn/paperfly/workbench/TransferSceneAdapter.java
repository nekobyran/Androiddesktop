package cn.paperfly.workbench;

import android.graphics.RectF;
import android.graphics.drawable.Drawable;

import cn.paperfly.workbench.model.TransferPayload;

import java.util.List;
import java.util.function.Consumer;

/**
 * Mode-agnostic contract bridging TransferDragController with all workspace modes.
 */
interface TransferSceneAdapter {
    /** Returns the displayId of the window currently receiving an active finger touch, or -1. */
    int activeTouchDisplayId();

    /** Returns the screen bounds (in scene coordinates) of the source window, or null if absent. */
    RectF sourceWindowBounds(String windowId);

    /** Returns the live canvas pixel size (width, height) of the source display, or null if absent. */
    int[] sourceCanvasSize(int displayId);

    /** Collects all drop targets currently available in the active workspace mode (topmost last). */
    List<TransferPolicy.DropTarget> collectTargets(String excludeSourceWindowId);

    /** Returns the bottom of an exposed transfer header and fills its shelf key, or zero. */
    float transferHeaderBottom(RectF shelf);

    /** Bind an unopened launcher icon to a real window only after an action was chosen. */
    TransferPolicy.DropTarget openLauncherTarget(TransferPolicy.DropTarget icon);

    /** Hit-tests drop targets at scene coordinates (x, y). */
    TransferPolicy.DropTarget hitTest(float x, float y, String excludeSourceWindowId);

    /** Called during active drag to drive hover feedback or mode-specific edge auto-scroll. */
    void onHover(TransferPolicy.DropTarget target, float x, float y);

    /** Called when dragging ends or cancels so edge scroll / hover timers stop cleanly. */
    void onDragEnded();

    /** Ensures the chosen target window is live, visible and resumed before delivering payload. */
    void prepareTarget(TransferDelivery delivery, Runnable onReady, Consumer<String> onFailed);

    /** Unsubscribe only the selection and callbacks belonging to this request. */
    void cancelPreparation(TransferDelivery delivery);

    /** Injects synthetic MOVE + UP on the source display so the catcher receives DROP. */
    void completeSyntheticDropOnSource(String windowId, int displayId, float x, float y);

    /** Terminate only the original pointer when a capture is interrupted before its synthetic UP. */
    void cancelSourceTouch(String windowId, int displayId);

    /** Writes text to clipboard, focuses target display and injects KEYCODE_PASTE. */
    void pasteTextToTarget(TransferDelivery delivery, String text, Consumer<String> onDone);

    /** Dispatches an explicit share action/component to target display via privileged service. */
    void dispatchShareToTarget(TransferDelivery delivery, TransferPolicy.ActionOption option,
                               TransferPayload payload, Consumer<String> onDone);

    /** Opens standard Android system share chooser as fallback. */
    void openSystemChooser(TransferPayload payload);

    /** Resolves an icon drawable for the given target window/app. */
    Drawable iconForTarget(TransferPolicy.DropTarget target);

    /** Displays a concise user-facing status notice. */
    void showNotice(String message);

    /** Shares the existing text/image grab preference with the shortcuts panel. */
    void setContentGrabEnabled(boolean enabled);

    /** Inspects the live UI hierarchy at canvas coordinates (canvasX, canvasY) on a worker thread. */
    void inspectWindowContent(int displayId, String windowId, int canvasX, int canvasY,
                              Consumer<android.os.Bundle> onResult);

    /** Maps a canvas-pixel rectangle inside source windowId to scene coordinates, or null if absent. */
    RectF mapCanvasRectToScene(String windowId, int left, int top, int right, int bottom);

    /** Asynchronously crops a canvas-pixel rectangle from the source window's live SurfaceTexture. */
    void captureWindowImageRect(String windowId, int left, int top, int right, int bottom,
                                Consumer<android.graphics.Bitmap> onBitmap);

    /** Writes plain text to the host clipboard and reports status. */
    void copyTextToClipboard(String text, Consumer<String> onDone);

    /** Returns the user-visible label of a window, or empty string if unknown. */
    String windowLabel(String windowId);

    /** Returns the current canvas revision for a window (changes on resize/recreate), or -1 if absent. */
    int windowCanvasRevision(String windowId);

    /**
     * Re-verifies window ownership, display binding, canvas revision, and non-secure status
     * off the UI thread right before entering active grab/takeover.
     */
    void verifyWindowClearForGrab(String windowId, int displayId, int expectedCanvasRevision,
                                  Consumer<Boolean> onResult);
}
