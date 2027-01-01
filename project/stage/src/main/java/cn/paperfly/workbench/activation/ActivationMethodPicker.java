package cn.paperfly.workbench.activation;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import cn.paperfly.workbench.PlatformCapabilities;
import cn.paperfly.workbench.R;
import cn.paperfly.workbench.activation.ActivationPresentation.Method;
import java.util.EnumMap;
import java.util.function.Consumer;

/** All methods remain discoverable, including those whose prerequisites aren't met. */
final class ActivationMethodPicker extends LinearLayout {
    private final EnumMap<Method, Option> options = new EnumMap<>(Method.class);
    private Consumer<Method> onSelect;

    ActivationMethodPicker(Context context) {
        super(context);
        boolean wirelessSupported = PlatformCapabilities.supportsWirelessPairing(android.os.Build.VERSION.SDK_INT);
        setOrientation(VERTICAL);
        LinearLayout first = row();
        addOption(first, Method.WIRELESS, R.drawable.activation_wireless, "无线调试",
                wirelessSupported ? "无需电脑" : "需 Android 11+");
        addOption(first, Method.USB, R.drawable.activation_usb, "USB 激活", "连接电脑");
        LinearLayout second = row();
        addOption(second, Method.SHIZUKU, R.drawable.activation_shizuku, "Shizuku", "兼容 Stellar");
        addOption(second, Method.ROOT, R.drawable.activation_root, "Root",
                RootActivation.supported() ? "管理器授权" : "查看使用条件");
    }

    void setOnSelectListener(Consumer<Method> listener) {
        onSelect = listener;
    }

    void select(Method selected) {
        options.forEach((method, option) -> option.highlight(method == selected));
    }

    void shizukuHint(String hint) {
        Option option = options.get(Method.SHIZUKU);
        if (!hint.contentEquals(option.detail.getText())) option.detail.setText(hint);
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(getContext());
        LayoutParams params = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        if (getChildCount() > 0) params.topMargin = dp(10);
        addView(row, params);
        return row;
    }

    private void addOption(LinearLayout row, Method method, int icon, String label, String hint) {
        Option option = new Option(getContext(), icon, label, hint);
        option.setOnClickListener(view -> { if (onSelect != null) onSelect.accept(method); });
        LayoutParams params = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1);
        if (row.getChildCount() > 0) params.setMarginStart(dp(10));
        row.addView(option, params);
        options.put(method, option);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class Option extends LinearLayout {
        final TextView title, detail;
        final GradientDrawable surface = new GradientDrawable();

        Option(Context context, int icon, String label, String hint) {
            super(context);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(78));
            setPadding(dp(14), dp(12), dp(12), dp(12));
            setFocusable(true);
            setScreenReaderFocusable(true);
            surface.setCornerRadius(dp(18));
            setBackground(new RippleDrawable(ColorStateList.valueOf(0x28778090), surface, null));
            title = new TextView(context);
            title.setText(label);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextSize(16);
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
            title.setCompoundDrawablePadding(dp(8));
            title.setGravity(Gravity.CENTER_VERTICAL);
            addView(title);
            detail = new TextView(context);
            detail.setText(hint);
            detail.setTextSize(13);
            detail.setPadding(0, dp(4), 0, 0);
            addView(detail);
        }

        @Override public CharSequence getAccessibilityClassName() {
            return android.widget.Button.class.getName();
        }

        void highlight(boolean selected) {
            setSelected(selected);
            surface.setColor(selected ? 0xff22272e : Color.WHITE);
            title.setTextColor(selected ? Color.WHITE : 0xff181c22);
            title.setCompoundDrawableTintList(ColorStateList.valueOf(selected ? 0xff9aebcd : 0xff384452));
            detail.setTextColor(selected ? 0xffcdd6df : 0xff606670);
        }
    }
}
