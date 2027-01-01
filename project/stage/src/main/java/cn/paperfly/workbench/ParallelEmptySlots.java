package cn.paperfly.workbench;

import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.util.function.IntConsumer;

/** Host-only placeholders behind live apps and divider handles. */
final class ParallelEmptySlots {
    private final View[] cards = new View[ParallelSession.MAX_VISIBLE];
    private final IntConsumer add;

    ParallelEmptySlots(IntConsumer add) { this.add = add; }

    private View create(FrameLayout scene, int slot) {
        var context = scene.getContext();
        FrameLayout card = new FrameLayout(context);
        card.setBackground(WorkbenchUi.touchBorder(context, 0x54202731, 0x55ffffff, 16));
        card.setFocusable(true);
        card.setContentDescription("第 " + (slot + 1) + " 格，添加应用");
        card.setOnClickListener(v -> add.accept(slot));
        ImageView plus = WorkbenchUi.icon(context, WorkbenchIcon.Kind.PLUS, 0xeeffffff);
        int size = WorkbenchUi.dp(context, 36);
        card.addView(plus, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        scene.addView(card, new FrameLayout.LayoutParams(1, 1));
        card.setTranslationZ(WorkbenchUi.dp(context, 1));
        return card;
    }

    void update(FrameLayout scene, ParallelLayout layout) {
        for (int slot = 0; slot < cards.length; slot++) {
            int index = layout == null ? -1 : layout.emptyIndex(slot);
            View card = cards[slot];
            if (index < 0) {
                if (card != null) card.setVisibility(View.GONE);
                continue;
            }
            if (card == null) cards[slot] = card = create(scene, slot);
            StageLayout.Bounds bounds = layout.tile(index);
            int width = Math.max(1, Math.round(bounds.width()));
            int height = Math.max(1, Math.round(bounds.height()));
            var params = card.getLayoutParams();
            if (params.width != width || params.height != height) {
                params.width = width;
                params.height = height;
                card.setLayoutParams(params);
            }
            card.setTranslationX(bounds.left);
            card.setTranslationY(bounds.top);
            card.setVisibility(View.VISIBLE);
        }
    }
}
