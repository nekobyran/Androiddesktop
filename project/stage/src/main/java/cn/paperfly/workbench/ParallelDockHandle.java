package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Draggable Monochrome Silver glass button (default bottom-left) that auto-snaps to left/right screen edge. */
@SuppressLint("ViewConstructor")
final class ParallelDockHandle extends FrameLayout {
    private static final long LONG_PRESS_SCRUB_MS = 350L;
    private static final long DOUBLE_TAP_WINDOW_MS = 220L;

    interface QuickNavHost {
        boolean canScrub();
        boolean canFoldOverview();
        boolean onScrubStart(float anchorCenterX, float anchorTopY, float anchorBottomY, float startFingerX);
        void onScrubMove(float localX, float rawY);
        void onScrubEnd(boolean commit);
        void onDoubleTap();
    }

    private final Runnable reveal;
    private final Runnable restoreLayout, expandInput;
    private final TextView restore;
    private final int touchSlop;
    private final DecelerateInterpolator decel = new DecelerateInterpolator(1.6f);
    private QuickNavHost quickNav;
    private final int[] hostLocation = new int[2];
    private float downRawX, downRawY, startTx, startTy, hostOriginX;
    private boolean dragging, scrubbing, snappedRight;
    private boolean awaitingSecondTap, secondTapCandidate, gestureCancelled;
    private boolean typingAction, typingRestore;
    private float preferredTy, imeLeft, imeRight, imeTop;
    private final Runnable longPressTask = this::enterScrubMode;
    private final Runnable singleTapTask = () -> {
        awaitingSecondTap = false;
        performClick();
    };

    ParallelDockHandle(Context context, Runnable reveal, Runnable restoreLayout, Runnable expandInput) {
        super(context);
        this.reveal = reveal;
        this.restoreLayout = restoreLayout;
        this.expandInput = expandInput;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setBackground(WorkbenchUi.glass(context, 20));
        setElevation(WorkbenchUi.dp(context, 8));
        setClipToOutline(true);
        setFocusable(true);
        setContentDescription("显示多任务 Dock 与窗口控制");
        setTooltipText("轻点唤出 Dock · 拖动贴边 · 长按快滑 · 双击全景");
        ImageView icon = WorkbenchUi.icon(context, WorkbenchIcon.Kind.DOCK, WorkbenchUi.INK);
        int iconSize = WorkbenchUi.dp(context, 19);
        LayoutParams glyph = new LayoutParams(iconSize, iconSize, Gravity.CENTER_VERTICAL | Gravity.START);
        glyph.setMarginStart((WorkbenchUi.dp(context, 40) - iconSize) / 2);
        addView(icon, glyph);
        restore = WorkbenchUi.text(context, "回到原布局", 13, WorkbenchUi.ON_ACCENT);
        restore.setGravity(Gravity.CENTER);
        restore.setSingleLine();
        restore.setPadding(WorkbenchUi.dp(context, 12), 0, WorkbenchUi.dp(context, 12), 0);
        restore.setBackground(WorkbenchUi.touch(context, WorkbenchUi.ACCENT, 17));
        restore.setVisibility(GONE);
        restore.setOnClickListener(v -> {
            if (typingAction) this.expandInput.run();
            else this.restoreLayout.run();
        });
        LayoutParams label = new LayoutParams(LayoutParams.WRAP_CONTENT, WorkbenchUi.dp(context, 34),
                Gravity.CENTER_VERTICAL | Gravity.START);
        label.setMarginStart(WorkbenchUi.dp(context, 39));
        label.setMarginEnd(WorkbenchUi.dp(context, 3));
        addView(restore, label);
    }

    void setQuickNavHost(QuickNavHost quickNav) {
        this.quickNav = quickNav;
    }

    boolean isScrubbing() { return scrubbing; }

    /** Called by the host when an external event (e.g. Back key or snapshot invalidation) ends scrubbing. */
    void finishScrubFromHost() {
        removeCallbacks(longPressTask);
        removeCallbacks(singleTapTask);
        awaitingSecondTap = false;
        secondTapCandidate = false;
        if (scrubbing) {
            scrubbing = false;
            gestureCancelled = true;
            snapToBounds(true);
        }
    }

    void cancelGesture() {
        removeCallbacks(longPressTask);
        removeCallbacks(singleTapTask);
        awaitingSecondTap = false;
        secondTapCandidate = false;
        gestureCancelled = true;
        if (scrubbing) {
            scrubbing = false;
            if (quickNav != null) quickNav.onScrubEnd(false);
            snapToBounds(true);
        } else if (dragging) {
            dragging = false;
            snapToBounds(true);
        } else {
            animate().scaleX(1f).scaleY(1f).setDuration(110).start();
        }
    }

    @Override protected void onDetachedFromWindow() {
        cancelGesture();
        super.onDetachedFromWindow();
    }

    private void enterScrubMode() {
        if (gestureCancelled || dragging || scrubbing || quickNav == null || !quickNav.canScrub()) return;
        removeCallbacks(singleTapTask);
        awaitingSecondTap = false;
        secondTapCandidate = false;
        float centerX = getLeft() + getTranslationX() + getWidth() * 0.5f;
        float topY = getTop() + getTranslationY();
        float bottomY = topY + getHeight();
        float localFingerX = downRawX - hostOriginX;
        if (!quickNav.onScrubStart(centerX, topY, bottomY, localFingerX)) return;
        scrubbing = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        animate().scaleX(1.10f).scaleY(1.10f).setDuration(100).start();
    }

    void avoidPane(StageLayout.Bounds pane) {
        if (pane == null || dragging || scrubbing) return;
        imeLeft = pane.left;
        imeRight = pane.right;
        imeTop = pane.bottom;
        snapToBounds(false);
    }

    void showActions(boolean restoring, boolean offerInput, boolean inputExpanded,
                     float paneLeft, float paneRight, float keyboardTop) {
        boolean show = restoring || offerInput;
        boolean labelChanged = typingAction != offerInput || typingRestore != inputExpanded;
        boolean moved = imeLeft != paneLeft || imeRight != paneRight || imeTop != keyboardTop;
        imeLeft = paneLeft;
        imeRight = paneRight;
        imeTop = keyboardTop;
        if (labelChanged) {
            restore.cancelPendingInputEvents();
            typingAction = offerInput;
            typingRestore = inputExpanded;
            restore.setText(offerInput ? "放大输入" : inputExpanded ? "还原分屏" : "回到原布局");
        }
        if (show == (restore.getVisibility() == VISIBLE)) {
            if (moved && !dragging && !scrubbing) snapToBounds(false);
            return;
        }
        restore.setVisibility(show ? VISIBLE : GONE);
        android.view.ViewGroup.LayoutParams params = getLayoutParams();
        params.width = show ? LayoutParams.WRAP_CONTENT : WorkbenchUi.dp(getContext(), 40);
        setLayoutParams(params);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed && !dragging && !scrubbing) snapToBounds(false);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            animate().cancel();
            removeCallbacks(longPressTask);
            // Cancel any pending single-tap timer immediately so holding the second press
            // for a drag, long-press, or slow double-tap can never fire the first single-tap.
            if (awaitingSecondTap) {
                removeCallbacks(singleTapTask);
                awaitingSecondTap = false;
                secondTapCandidate = true;
            } else {
                secondTapCandidate = false;
            }
            gestureCancelled = false;
            downRawX = event.getRawX();
            downRawY = event.getRawY();
            startTx = getTranslationX();
            startTy = getTranslationY();
            ViewParent parent = getParent();
            if (parent instanceof View) {
                ((View) parent).getLocationOnScreen(hostLocation);
                hostOriginX = hostLocation[0];
            } else {
                hostOriginX = 0f;
            }
            dragging = false;
            scrubbing = false;
            animate().scaleX(.92f).scaleY(.92f).setDuration(80).start();
            if (quickNav != null && quickNav.canScrub()) {
                postDelayed(longPressTask, LONG_PRESS_SCRUB_MS);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelGesture();
            return true;
        }
        if (gestureCancelled) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                gestureCancelled = false;
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            float dx = event.getRawX() - downRawX;
            float dy = event.getRawY() - downRawY;
            if (scrubbing) {
                if (quickNav != null) {
                    quickNav.onScrubMove(event.getRawX() - hostOriginX, event.getRawY());
                }
                ViewParent parent = getParent();
                if (parent instanceof View) {
                    View host = (View) parent;
                    int margin = WorkbenchUi.dp(getContext(), 16);
                    float maxTx = Math.max(0f, host.getWidth() - getWidth() - margin * 2f);
                    setTranslationX(Math.max(0f, Math.min(maxTx, startTx + dx)));
                }
                return true;
            }
            if (!dragging && Math.hypot(dx, dy) >= touchSlop) {
                removeCallbacks(longPressTask);
                removeCallbacks(singleTapTask);
                awaitingSecondTap = false;
                secondTapCandidate = false;
                dragging = true;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                animate().scaleX(1.08f).scaleY(1.08f).setDuration(100).start();
            }
            if (dragging) {
                ViewParent parent = getParent();
                if (parent instanceof View) {
                    View host = (View) parent;
                    int margin = WorkbenchUi.dp(getContext(), 16);
                    float maxTx = Math.max(0f, host.getWidth() - getWidth() - margin * 2f);
                    float minTy = -(Math.max(0f, host.getHeight() - getHeight() - margin * 2f));
                    setTranslationX(Math.max(0f, Math.min(maxTx, startTx + dx)));
                    setTranslationY(Math.max(minTy, Math.min(0f, startTy + dy)));
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(longPressTask);
            if (scrubbing) {
                scrubbing = false;
                if (quickNav != null) quickNav.onScrubEnd(action == MotionEvent.ACTION_UP);
                snapToBounds(true);
                return true;
            }
            boolean wasDragging = dragging;
            boolean wasSecondTap = secondTapCandidate;
            dragging = false;
            secondTapCandidate = false;
            if (wasDragging) {
                ViewParent parent = getParent();
                if (parent instanceof View) {
                    View host = (View) parent;
                    float centerX = getLeft() + getTranslationX() + getWidth() / 2f;
                    snappedRight = centerX > host.getWidth() / 2f;
                    preferredTy = getTranslationY();
                }
                snapToBounds(true);
            } else {
                animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                if (action == MotionEvent.ACTION_UP) {
                    if (quickNav != null && quickNav.canFoldOverview()) {
                        if (wasSecondTap) {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            quickNav.onDoubleTap();
                        } else {
                            awaitingSecondTap = true;
                            postDelayed(singleTapTask, DOUBLE_TAP_WINDOW_MS);
                        }
                    } else {
                        performClick();
                    }
                } else {
                    removeCallbacks(singleTapTask);
                    awaitingSecondTap = false;
                }
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override public boolean performClick() {
        super.performClick();
        reveal.run();
        return true;
    }

    private void snapToBounds(boolean animateMove) {
        ViewParent parent = getParent();
        if (!(parent instanceof View)) return;
        View host = (View) parent;
        if (host.getWidth() == 0 || host.getHeight() == 0 || getWidth() == 0) return;
        int margin = WorkbenchUi.dp(getContext(), 16);
        float maxTx = Math.max(0f, host.getWidth() - getWidth() - margin * 2f);
        float minTy = -(Math.max(0f, host.getHeight() - getHeight() - margin * 2f));
        float targetTx = snappedRight ? maxTx : 0f;
        float targetTy = Math.max(minTy, Math.min(0f, preferredTy));
        if (imeRight > imeLeft) {
            // Temporary avoidance must not change the edge or height chosen by dragging.
            float left = HyperImeLayout.handleLeft(getLeft() + targetTx, getLeft(),
                    Math.max(getLeft(), host.getWidth() - getLeft() - getWidth()), getWidth(), imeLeft, imeRight);
            targetTx = left - getLeft();
            targetTy = HyperImeLayout.handleTop(getTop() + targetTy, getTop() + minTy, getHeight(),
                    left, getWidth(), imeLeft, imeRight, imeTop, WorkbenchUi.dp(getContext(), 56)) - getTop();
        }
        if (animateMove) {
            animate().translationX(targetTx).translationY(targetTy).scaleX(1f).scaleY(1f)
                    .setDuration(220).setInterpolator(decel).start();
        } else {
            animate().cancel();
            setTranslationX(targetTx);
            setTranslationY(targetTy);
            setScaleX(1f);
            setScaleY(1f);
        }
    }
}
