package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Layout controls independent of session ownership and live displays. */
final class WindowArrangementPanel {
    interface Actions {void split();void freeform();void tile();void cascade();}
    static WorkbenchDialog create(Activity activity,boolean freeform,Actions actions){
        WorkbenchDialog dialog=new WorkbenchDialog(activity,"布局方式","选择当前多应用卡片的排列方式",480);Context c=dialog.getContext();
        LinearLayout modes=new LinearLayout(c);modes.setBaselineAligned(false);
        modes.addView(modeCard(dialog,"分屏","并排平铺，可拖动分隔条调整比例",false,!freeform,actions::freeform),modeParams(c,false));
        modes.addView(modeCard(dialog,"自由","自由移动、缩放，也可整理或层叠",true,freeform,actions::freeform),modeParams(c,true));
        dialog.body.addView(modes);
        if(freeform){
            WorkbenchUi.section(dialog.body,"自由模式");
            dialog.row(WorkbenchIcon.Kind.APPS,"整理为网格","按行列整齐排列当前组应用",false,false,actions::tile);
            dialog.row(WorkbenchIcon.Kind.COLLECTION,"层叠排列","错开叠放当前组应用，便于切换",false,false,actions::cascade);
            dialog.row(WorkbenchIcon.Kind.SPLIT,"管理组内应用","添加或拆分当前组内应用",true,false,actions::split);
        }else{
            WorkbenchUi.section(dialog.body,"分屏模式");
            dialog.row(WorkbenchIcon.Kind.SPLIT,"分屏比例与方向","调整占比，选择自动、左右或上下排列",true,false,actions::split);
        }
        return dialog;
    }
    private static LinearLayout.LayoutParams modeParams(Context c,boolean trailing){
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);if(trailing)params.leftMargin=WorkbenchUi.dp(c,12);return params;
    }
    private static LinearLayout modeCard(WorkbenchDialog dialog,String label,String description,boolean freeform,boolean selected,Runnable select){
        Context c=dialog.getContext();LinearLayout card=WorkbenchUi.column(c);card.setMinimumHeight(WorkbenchUi.dp(c,184));card.setPadding(WorkbenchUi.dp(c,14),WorkbenchUi.dp(c,14),WorkbenchUi.dp(c,14),WorkbenchUi.dp(c,14));
        card.setBackground(WorkbenchUi.touch(c,selected?WorkbenchUi.TILE:0x381c2128,18));
        GradientDrawable outline=WorkbenchUi.shape(c,0,18);outline.setStroke(WorkbenchUi.dp(c,selected?1.5f:1),selected?WorkbenchUi.ACCENT:WorkbenchUi.LINE);card.setForeground(outline);
        card.setSelected(selected);card.setFocusable(true);card.setContentDescription(label+"，"+(selected?"当前模式":"点按切换")+"。 "+description);card.setTooltipText(description);
        LinearLayout heading=new LinearLayout(c);heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=WorkbenchUi.text(c,label,17,WorkbenchUi.INK);title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));heading.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        TextView state=WorkbenchUi.text(c,selected?"当前":"切换",11,selected?WorkbenchUi.ACCENT:WorkbenchUi.MUTED);state.setGravity(Gravity.CENTER);state.setPadding(WorkbenchUi.dp(c,8),WorkbenchUi.dp(c,4),WorkbenchUi.dp(c,8),WorkbenchUi.dp(c,4));
        if(selected)state.setBackground(WorkbenchUi.shape(c,0x38ffffff,10));heading.addView(state);
        card.addView(heading);
        ImageView preview=new ImageView(c);preview.setImageDrawable(new WindowArrangementPreview(freeform));preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams previewParams=new LinearLayout.LayoutParams(-1,WorkbenchUi.dp(c,64));previewParams.topMargin=WorkbenchUi.dp(c,12);previewParams.bottomMargin=WorkbenchUi.dp(c,12);card.addView(preview,previewParams);
        TextView detail=WorkbenchUi.text(c,description,12,WorkbenchUi.MUTED);detail.setMaxLines(3);detail.setLineSpacing(0,1.12f);card.addView(detail);
        if(!selected)card.setOnClickListener(v->dialog.runAfterDismiss(select));return card;
    }
}
