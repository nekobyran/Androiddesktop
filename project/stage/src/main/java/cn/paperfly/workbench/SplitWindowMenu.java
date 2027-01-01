package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.List;

/** On-demand actions for the two windows adjacent to a divider; no persistent canvas controls. */
final class SplitWindowMenu {
    static final class Item {
        final String name,position;
        final Drawable icon;
        final Runnable detach,close;
        Item(String name,String position,Drawable icon,Runnable detach,Runnable close){
            this.name=name;this.position=position;this.icon=icon;this.close=close;
            this.detach=detach;
        }
    }

    static WorkbenchDialog create(Activity activity,View anchor,List<Item> items,Runnable layout){
        WorkbenchDialog dialog=new WorkbenchDialog(activity,"分屏操作","拖动分隔条调比例，拆分后保留为独立应用",400).anchoredTo(anchor);
        Context c=dialog.getContext();
        boolean stacked=stackActions(c);
        for(Item item:items){
            LinearLayout row=new LinearLayout(c);row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(c,8),dp(c,8),dp(c,4),stacked?dp(c,6):dp(c,8));
            ImageView icon=new ImageView(c);icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if(item.icon==null)icon.setImageResource(android.R.drawable.sym_def_app_icon);
            else{Drawable.ConstantState state=item.icon.getConstantState();icon.setImageDrawable(state==null?item.icon:state.newDrawable(c.getResources()).mutate());}
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(icon,new LinearLayout.LayoutParams(dp(c,32),dp(c,32)));
            LinearLayout words=WorkbenchUi.column(c);
            TextView name=WorkbenchUi.text(c,item.name,15,WorkbenchUi.INK);name.setMaxLines(1);name.setEllipsize(TextUtils.TruncateAt.END);words.addView(name);
            TextView position=WorkbenchUi.text(c,item.position,12,WorkbenchUi.MUTED);position.setPadding(0,dp(c,5),0,0);words.addView(position);
            LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(0,-2,1);wp.leftMargin=dp(c,10);wp.rightMargin=dp(c,stacked?4:8);row.addView(words,wp);
            Button detach=actionButton(c,"拆分",false,"拆分 "+item.name+" 为独立应用");
            detach.setOnClickListener(v->dialog.runAfterDismiss(item.detach));
            Button close=actionButton(c,"关闭",true,"关闭 "+item.name+" 窗口");
            close.setOnClickListener(v->dialog.runAfterDismiss(item.close));
            if(stacked){
                LinearLayout entry=WorkbenchUi.column(c);
                entry.addView(row);
                LinearLayout actions=new LinearLayout(c);actions.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
                actions.setPadding(dp(c,4),0,dp(c,4),dp(c,8));
                LinearLayout.LayoutParams detachLp=new LinearLayout.LayoutParams(0,dp(c,48),1);detachLp.rightMargin=dp(c,8);
                actions.addView(detach,detachLp);
                actions.addView(close,new LinearLayout.LayoutParams(0,dp(c,48),1));
                entry.addView(actions);
                dialog.body.addView(entry);
            }else{
                LinearLayout.LayoutParams detachLp=new LinearLayout.LayoutParams(-2,dp(c,48));detachLp.rightMargin=dp(c,6);
                row.addView(detach,detachLp);
                row.addView(close,new LinearLayout.LayoutParams(-2,dp(c,48)));
                dialog.body.addView(row);
            }
        }
        dialog.divider();dialog.row(WorkbenchIcon.Kind.SPLIT,"调整分屏布局",null,true,false,layout);
        return dialog;
    }
    private static boolean stackActions(Context c){
        android.content.res.Configuration config=c.getResources().getConfiguration();
        return config.fontScale>1.15f||config.screenWidthDp>0&&config.screenWidthDp<420;
    }
    private static Button actionButton(Context c,String label,boolean danger,String description){
        Button button=WorkbenchUi.button(c,label,false);
        if(danger)button.setTextColor(WorkbenchUi.DANGER);
        button.setSingleLine(true);
        button.setPadding(dp(c,12),dp(c,10),dp(c,12),dp(c,10));
        button.setMinWidth(dp(c,58));
        button.setMinimumWidth(dp(c,58));
        button.setContentDescription(description);
        return button;
    }
    private static int dp(Context c,int value){return WorkbenchUi.dp(c,value);}
}
