package cn.paperfly.workbench;

import android.app.*;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import cn.paperfly.workbench.data.WorkspacePersistence;
import cn.paperfly.workbench.model.*;
import java.util.*;
import java.util.function.Consumer;

/** Saved recipes have explicit save/overwrite actions; opening copies into the current draft. */
final class WorkspaceManager {
    private final Activity activity;
    private final WorkspacePersistence store;
    private final Consumer<Dialog> show;
    private final Consumer<WorkspaceDefinition> open;
    private final WorkspaceDefinition current;
    private final View anchor;
    private final Runnable onBack;
    private final String backLabel;
    WorkspaceManager(Activity activity,WorkspaceDefinition current,Consumer<Dialog> show,Consumer<WorkspaceDefinition> open){
        this(activity,null,current,show,open,null,null);
    }
    WorkspaceManager(Activity activity,View anchor,WorkspaceDefinition current,Consumer<Dialog> show,Consumer<WorkspaceDefinition> open,Runnable onBack,String backLabel){
        this.activity=activity;this.anchor=anchor;this.current=current;this.show=show;this.open=open;this.onBack=onBack;this.backLabel=backLabel;store=WorkspacePersistence.get(activity);
    }
    void display(){store.library(library->{
        if(activity.isFinishing())return;
        WorkbenchDialog dialog=new WorkbenchDialog(activity,"应用组合","保存常用的应用列表，下次一键打开",500).panelSurface();
        if(anchor!=null)dialog.anchoredTo(anchor);
        if(onBack!=null)dialog.backAction(backLabel==null?"主菜单":backLabel,onBack);
        Context c=dialog.getContext();
        LinearLayout quickRow=new LinearLayout(c);quickRow.setBaselineAligned(false);
        addQuickCard(dialog,quickRow,WorkbenchIcon.Kind.PLUS,"新建应用组合","自由挑选应用保存",
                ()->new ApplicationSetEditor(activity,current.style,show,this::display).display());
        addQuickCard(dialog,quickRow,WorkbenchIcon.Kind.SAVE,"保存当前组合",WorkspaceLabels.summary(activity,current),
                ()->name("保存应用组合",current.name,name->store.saveAs(current,name,saved->{toast("组合已保存");display();},this::toast)));
        dialog.body.addView(quickRow);

        WorkbenchUi.section(dialog.body,"已保存组合 · "+library.saved.size());
        if(library.saved.isEmpty()){
            LinearLayout emptyCard=WorkbenchUi.column(c);
            emptyCard.setBackground(WorkbenchUi.groupCard(c,16));
            emptyCard.setPadding(WorkbenchUi.dp(c,16),WorkbenchUi.dp(c,18),WorkbenchUi.dp(c,16),WorkbenchUi.dp(c,18));
            TextView empty=WorkbenchUi.text(c,"还没有已保存的组合。点击上方新建组合，或直接保存当前工作台应用。",13,WorkbenchUi.MUTED);
            empty.setGravity(Gravity.CENTER);
            emptyCard.addView(empty);
            dialog.body.addView(emptyCard);
        }else{
            LinearLayout list=WorkbenchUi.column(c);
            list.setBackground(WorkbenchUi.groupCard(c,16));
            list.setPadding(WorkbenchUi.dp(c,10),WorkbenchUi.dp(c,6),WorkbenchUi.dp(c,10),WorkbenchUi.dp(c,6));
            for(int i=0;i<library.saved.size();i++){
                WorkspaceDefinition definition=library.saved.get(i);
                addSavedRow(dialog,list,definition,i+1<library.saved.size());
            }
            dialog.body.addView(list);
        }
        WorkbenchUi.space(dialog.body,10);
        LinearLayout blankBox=WorkbenchUi.column(c);blankBox.setBackground(WorkbenchUi.groupCard(c,14));blankBox.setPadding(WorkbenchUi.dp(c,6),WorkbenchUi.dp(c,2),WorkbenchUi.dp(c,6),WorkbenchUi.dp(c,2));
        LinearLayout blankRow=WorkbenchUi.row(c,WorkbenchIcon.Kind.APPS,"创建空白工作台","清空当前应用列表重新开始",false,false);
        blankRow.setOnClickListener(v->dialog.runAfterDismiss(()->{WorkspaceDefinition empty=new WorkspaceDefinition(WorkspaceDefinition.CURRENT_ID,"新建工作台",Collections.emptyList(),current.style);store.saveCurrent(empty,this::toast);open.accept(empty);}));
        blankBox.addView(blankRow);dialog.body.addView(blankBox);
        if(onBack!=null){
            dialog.action("返回"+(backLabel==null?"主菜单":backLabel),false,()->dialog.runAfterDismiss(onBack));
        }else{
            dialog.action("完成",false,dialog::dismiss);
        }
        show.accept(dialog);
    },this::toast);}

    private void addQuickCard(WorkbenchDialog dialog,LinearLayout row,WorkbenchIcon.Kind icon,String title,String subtitle,Runnable action){
        Context c=dialog.getContext();
        LinearLayout card=WorkbenchUi.column(c);
        card.setBackground(WorkbenchUi.touchBorder(c,WorkbenchUi.TILE,WorkbenchUi.LINE,16));
        card.setPadding(WorkbenchUi.dp(c,14),WorkbenchUi.dp(c,12),WorkbenchUi.dp(c,14),WorkbenchUi.dp(c,12));
        card.setFocusable(true);
        LinearLayout header=new LinearLayout(c);header.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout badge=new FrameLayout(c);badge.setBackground(WorkbenchUi.shape(c,0x1cffffff,10));
        badge.addView(WorkbenchUi.icon(c,icon,WorkbenchUi.ACCENT),new FrameLayout.LayoutParams(WorkbenchUi.dp(c,17),WorkbenchUi.dp(c,17),Gravity.CENTER));
        header.addView(badge,new LinearLayout.LayoutParams(WorkbenchUi.dp(c,30),WorkbenchUi.dp(c,30)));
        TextView label=WorkbenchUi.text(c,title,14,WorkbenchUi.INK);
        label.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        label.setSingleLine(true);label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=WorkbenchUi.dp(c,10);
        header.addView(label,lp);card.addView(header);
        TextView sub=WorkbenchUi.text(c,subtitle,12,WorkbenchUi.MUTED);
        sub.setMaxLines(1);sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0,WorkbenchUi.dp(c,6),0,0);
        card.addView(sub);
        card.setOnClickListener(v->dialog.runAfterDismiss(action));
        LinearLayout.LayoutParams cardLp=new LinearLayout.LayoutParams(0,-2,1);
        if(row.getChildCount()>0)cardLp.leftMargin=WorkbenchUi.dp(c,10);
        row.addView(card,cardLp);
    }

    private void addSavedRow(WorkbenchDialog dialog,LinearLayout list,WorkspaceDefinition definition,boolean divider){
        Context c=dialog.getContext();
        int count=WorkspaceLabels.apps(activity,definition).size();
        LinearLayout row=new LinearLayout(c);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(WorkbenchUi.dp(c,60));
        row.setPadding(WorkbenchUi.dp(c,6),WorkbenchUi.dp(c,8),WorkbenchUi.dp(c,4),WorkbenchUi.dp(c,8));
        row.setBackground(WorkbenchUi.touch(c,0,12));row.setFocusable(true);

        FrameLayout badge=new FrameLayout(c);badge.setBackground(WorkbenchUi.shape(c,WorkbenchUi.FIELD,11));
        badge.addView(WorkbenchUi.icon(c,WorkbenchIcon.Kind.COLLECTION,WorkbenchUi.ACCENT),
                new FrameLayout.LayoutParams(WorkbenchUi.dp(c,19),WorkbenchUi.dp(c,19),Gravity.CENTER));
        row.addView(badge,new LinearLayout.LayoutParams(WorkbenchUi.dp(c,36),WorkbenchUi.dp(c,36)));

        LinearLayout words=WorkbenchUi.column(c);
        LinearLayout titleRow=new LinearLayout(c);titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView name=WorkbenchUi.text(c,definition.name,15,WorkbenchUi.INK);
        name.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        name.setMaxLines(1);name.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(name,new LinearLayout.LayoutParams(-2,-2));
        TextView pill=WorkbenchUi.text(c,count+" 应用",12,WorkbenchUi.MUTED_READABLE);
        pill.setPadding(WorkbenchUi.dp(c,7),WorkbenchUi.dp(c,1),WorkbenchUi.dp(c,7),WorkbenchUi.dp(c,1));
        pill.setBackground(WorkbenchUi.shape(c,WorkbenchUi.FIELD,99));
        LinearLayout.LayoutParams pillLp=new LinearLayout.LayoutParams(-2,-2);pillLp.leftMargin=WorkbenchUi.dp(c,8);
        titleRow.addView(pill,pillLp);
        words.addView(titleRow);
        TextView summary=WorkbenchUi.text(c,WorkspaceLabels.summary(activity,definition),12,WorkbenchUi.MUTED);
        summary.setMaxLines(1);summary.setEllipsize(TextUtils.TruncateAt.END);summary.setPadding(0,WorkbenchUi.dp(c,3),0,0);
        words.addView(summary);
        LinearLayout.LayoutParams wordsLp=new LinearLayout.LayoutParams(0,-2,1);wordsLp.leftMargin=WorkbenchUi.dp(c,10);
        row.addView(words,wordsLp);

        Button openBtn=WorkbenchUi.button(c,"打开",true);
        openBtn.setTextSize(12);openBtn.setMinHeight(WorkbenchUi.dp(c,34));openBtn.setMinimumHeight(WorkbenchUi.dp(c,34));
        openBtn.setPadding(WorkbenchUi.dp(c,14),0,WorkbenchUi.dp(c,14),0);
        openBtn.setBackground(WorkbenchUi.touch(c,WorkbenchUi.ACCENT,17));
        openBtn.setOnClickListener(v->dialog.runAfterDismiss(()->store.activate(definition.id,open,this::toast)));
        LinearLayout.LayoutParams openLp=new LinearLayout.LayoutParams(-2,WorkbenchUi.dp(c,34));openLp.leftMargin=WorkbenchUi.dp(c,8);
        row.addView(openBtn,openLp);

        ImageButton more=WorkbenchUi.iconButton(c,WorkbenchIcon.Kind.MORE,"管理 "+definition.name);
        more.setBackground(WorkbenchUi.touch(c,0,12));more.setPadding(WorkbenchUi.dp(c,8),WorkbenchUi.dp(c,8),WorkbenchUi.dp(c,8),WorkbenchUi.dp(c,8));
        more.setOnClickListener(v->dialog.runAfterDismiss(()->options(definition)));
        LinearLayout.LayoutParams moreLp=new LinearLayout.LayoutParams(WorkbenchUi.dp(c,36),WorkbenchUi.dp(c,36));moreLp.leftMargin=WorkbenchUi.dp(c,4);
        row.addView(more,moreLp);

        row.setOnClickListener(v->dialog.runAfterDismiss(()->options(definition)));
        list.addView(row);
        if(divider){
            View line=new View(c);line.setBackgroundColor(WorkbenchUi.LINE);
            list.addView(line,new LinearLayout.LayoutParams(-1,Math.max(1,WorkbenchUi.dp(c,.6f))));
        }
    }

    private void options(WorkspaceDefinition definition){
        WorkbenchDialog dialog=new WorkbenchDialog(activity,definition.name,WorkspaceLabels.summary(activity,definition),400);
        dialog.row(WorkbenchIcon.Kind.APPS,"打开组合",null,false,false,()->store.activate(definition.id,open,this::toast));
        dialog.row(WorkbenchIcon.Kind.RENAME,"重命名",null,true,false,()->name("重命名",definition.name,name->store.rename(definition.id,name,()->{WorkspaceShortcuts.refresh(activity,definition.named(definition.id,name));display();},this::toast)));
        dialog.row(WorkbenchIcon.Kind.SAVE,"用当前工作台覆盖",null,true,false,()->confirm("覆盖组合","将当前应用、分屏配置及样式保存到「"+definition.name+"」。","覆盖",false,()->store.overwrite(definition.id,current,()->{
            WorkspaceShortcuts.refresh(activity,current.named(definition.id,definition.name));
            toast("已覆盖保存");
            display();
        },this::toast)));
        dialog.row(WorkbenchIcon.Kind.SHORTCUT,"添加桌面快捷方式",null,false,false,()->WorkspaceShortcuts.pin(activity,definition));dialog.divider();
        dialog.row(WorkbenchIcon.Kind.TRASH,"删除组合",null,false,true,()->confirm("删除组合","删除「"+definition.name+"」？当前正在使用的工作台会保留。","删除",true,()->store.delete(definition.id,()->{WorkspaceShortcuts.disable(activity,definition.id);display();},this::toast)));
        show.accept(dialog);
    }
    private void confirm(String title,String message,String action,boolean danger,Runnable done){
        WorkbenchDialog dialog=new WorkbenchDialog(activity,title,null,400);TextView text=WorkbenchUi.text(dialog.getContext(),message,15,WorkbenchUi.MUTED);text.setPadding(WorkbenchUi.dp(activity,8),WorkbenchUi.dp(activity,8),WorkbenchUi.dp(activity,8),WorkbenchUi.dp(activity,16));dialog.body.addView(text);
        dialog.action("取消",false,dialog::dismiss);Button positive=dialog.action(action,true,()->dialog.runAfterDismiss(done));if(danger)positive.setBackground(WorkbenchUi.touch(dialog.getContext(),WorkbenchUi.DANGER,14));show.accept(dialog);
    }
    private void name(String title,String initial,Consumer<String> done){
        WorkbenchDialog dialog=new WorkbenchDialog(activity,title,"为这组应用起一个名字",400);EditText input=WorkbenchUi.input(dialog.getContext(),"例如：办公、阅读、学习");input.setText(initial);input.setContentDescription("应用组合名称");dialog.body.addView(input);
        dialog.action("取消",false,dialog::dismiss);dialog.action("保存",true,()->{String name=input.getText().toString().trim();if(name.isEmpty()){input.setError("请输入名称");return;}dialog.runAfterDismiss(()->done.accept(name));});show.accept(dialog);
    }
    private void toast(String message){if(!activity.isFinishing())Toast.makeText(activity,message,Toast.LENGTH_LONG).show();}
}
