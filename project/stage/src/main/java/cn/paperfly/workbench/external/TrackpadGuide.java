package cn.paperfly.workbench.external;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import cn.paperfly.workbench.model.TrackpadConfig;
import cn.paperfly.workbench.model.TrackpadConfig.SwipeDirection;

/** Local, dismissible guide. Only the middle section scrolls on short landscape displays. */
final class TrackpadGuide extends FrameLayout {
    private static final int INK = 0xFFF2F5FA;
    private static final int MUTED = 0xFFC2CDDC;
    private final TextView preset, drag, two, swipe, warning;

    TrackpadGuide(Context context, Runnable dismiss, Runnable settings) {
        super(context);
        setBackgroundColor(0xBB040609);
        setMotionEventSplittingEnabled(false);
        setClickable(true);
        setAccessibilityPaneTitle("触控板手势");

        LinearLayout card = column(context);
        card.setPadding(dp(18), dp(18), dp(18), dp(16));
        card.setBackground(surface(0xFF1B2029, 24));
        LayoutParams cardParams = new LayoutParams(-1, -2, Gravity.CENTER);
        cardParams.setMargins(dp(14), dp(8), dp(14), dp(8));
        addView(card, cardParams);

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(8));
        header.addView(text("触控板手势", 19, INK, true), new LinearLayout.LayoutParams(0, -2, 1f));
        preset = text("", 12, 0xFFBEE3FF, true);
        preset.setPadding(dp(10), dp(4), dp(10), dp(4));
        preset.setBackground(surface(0xFF25394C, 16));
        header.addView(preset);
        card.addView(header);

        ScrollView viewport = new ScrollView(context);
        LinearLayout body = column(context);
        drag = line(body, "拖移");
        warning = text("", 13, 0xFFFFD39D, false);
        warning.setPadding(dp(10), dp(8), dp(10), dp(8));
        warning.setBackground(surface(0x24FFBA60, 12));
        body.addView(warning);
        line(body, "单指").setText("滑动控制光标，轻点选择，连点两次双击。");
        two = line(body, "双指");
        swipe = line(body, "轻扫");
        line(body, "长按").setText("点「按住」或「拖动锁定」，等内容被抓取后滑到目标窗口，轻点放下。");
        viewport.addView(body);
        card.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout buttons = new LinearLayout(context);
        buttons.setPadding(0, dp(10), 0, 0);
        card.addView(buttons);
        button(buttons, "手势设置", false, settings);
        button(buttons, "知道了", true, dismiss);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        LayoutParams lp = (LayoutParams) getChildAt(0).getLayoutParams();
        int available = MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight()
                - lp.leftMargin - lp.rightMargin;
        lp.width = Math.max(1, Math.min(dp(416), available));
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    static String hint(TrackpadConfig config) {
        String drag = config.preset == TrackpadConfig.Preset.MAC ? "三指拖移" : "双击拖移";
        String swipe = config.preset == TrackpadConfig.Preset.CLASSIC ? "三指轻扫" : "四指轻扫";
        return drag + "  ·  双指滚动  ·  " + swipe;
    }

    void bind(TrackpadConfig config, boolean conflict, boolean canPause) {
        preset.setText(config.preset.label);
        drag.setText(config.preset == TrackpadConfig.Preset.MAC
                ? "光标对准标题栏、侧栏卡片或文字，三指滑动拖移或选字。抬手后 350 毫秒内可续拖，轻点放下。"
                : "对准目标，单指双击，第二下按住并移动，松手放下。");
        two.setText("轻点触发右键，滑动浏览" + (config.pinch ? "，捏合缩放" : "")
                + (config.smartZoom ? "，双击智能缩放" : "") + "。");
        String count = config.preset == TrackpadConfig.Preset.CLASSIC ? "三指" : "四指";
        swipe.setText(count + " ← " + config.action(SwipeDirection.LEFT).label
                + "   → " + config.action(SwipeDirection.RIGHT).label
                + "\n" + count + " ↑ " + config.action(SwipeDirection.UP).label
                + "   ↓ " + config.action(SwipeDirection.DOWN).label);
        warning.setVisibility(conflict && config.preset != TrackpadConfig.Preset.COMPATIBLE ? VISIBLE : GONE);
        if (canPause && config.preset == TrackpadConfig.Preset.MAC) {
            warning.setText(config.dragPriority
                    ? "已开启「三指拖移优先」。使用触控板时暂停手机三指快捷手势，离开后恢复。"
                    : "手机三指快捷手势可能打断拖移。可在下方「手势设置」开启「三指拖移优先」。");
        } else {
            warning.setText("检测到系统三指快捷手势。若被拦截，可选「系统兼容」，用单指双击拖移。");
        }
    }

    private TextView line(LinearLayout parent, String name) {
        LinearLayout row = new LinearLayout(getContext());
        row.setPadding(0, dp(8), 0, dp(8));
        row.addView(text(name, 14, INK, true), new LinearLayout.LayoutParams(dp(48), -2));
        TextView body = text("", 14, MUTED, false);
        row.addView(body, new LinearLayout.LayoutParams(0, -2, 1f));
        parent.addView(row);
        return body;
    }

    private void button(LinearLayout row, String label, boolean primary, Runnable click) {
        TextView button = text(label, 14, primary ? 0xFF131921 : INK, true);
        button.setGravity(Gravity.CENTER);
        button.setBackground(surface(primary ? 0xFFE7EEFB : 0xFF313947, 15));
        button.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        if (primary) lp.leftMargin = dp(10);
        row.addView(button, lp);
    }

    private static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView tv = new TextView(getContext());
        tv.setText(value);
        tv.setTextColor(color);
        tv.setTextSize(size);
        tv.setLineSpacing(0f, 1.12f);
        if (bold) tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
