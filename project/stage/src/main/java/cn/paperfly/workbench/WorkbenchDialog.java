package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;

/** Bounded menu/form surface, preserving the host's Dialog focus and back handling contract. */
public final class WorkbenchDialog extends Dialog {
    public void addPromptContent(View content) {
        body.addView(content, new LinearLayout.LayoutParams(-1, -2));
    }

    public void addPromptMessage(CharSequence message) {
        TextView label = WorkbenchUi.text(getContext(), message.toString(), 15, WorkbenchUi.INK);
        label.setPadding(dp(4), dp(8), dp(4), dp(12));
        addPromptContent(label);
    }

    public void addPromptItem(String label, Runnable click) {
        Button button = WorkbenchUi.button(getContext(), label, false);
        button.setOnClickListener(v -> runAfterDismiss(click));
        addPromptContent(button);
    }

    private void enableWindowDrag(Window window) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        setCanceledOnTouchOutside(false);
        headingWords.setOnTouchListener(new View.OnTouchListener() {
            float startX, startY;

            @Override public boolean onTouch(View view, MotionEvent event) {
                if (inHost()) return false;
                WindowManager.LayoutParams attrs = window.getAttributes();
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    startX = event.getRawX() - attrs.x;
                    startY = event.getRawY() - attrs.y;
                } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    Rect bounds = WindowCompat.currentWindowBounds(activity);
                    int dx = Math.max(0, (bounds.width() - panel.getWidth()) / 2);
                    int dy = Math.max(0, (bounds.height() - panel.getHeight()) / 2);
                    attrs.x = Math.max(-dx, Math.min(dx, Math.round(event.getRawX() - startX)));
                    attrs.y = Math.max(-dy, Math.min(dy, Math.round(event.getRawY() - startY)));
                    window.setAttributes(attrs);
                }
                return true;
            }
        });
    }

    final LinearLayout body;
    private final Activity activity;
    private final Panel panel;
    private final LinearLayout heading, headingWords, stickyHeader, footer;
    private final ScrollView scrollView;
    private final View bottomScrollFade;
    private final ImageButton backButton;
    private final TextView breadcrumbView;
    private final int preferredWidth;
    private View anchor;
    private boolean centerAnchor,centerBelowAnchor;
    private Runnable onBack;
    private Runnable inlineBack;
    private HostModalSurface hostSurface;
    private boolean previewPeeking;
    private final java.util.List<View> peekDimmedViews=new java.util.ArrayList<>();
    private final java.util.List<Float> peekOriginalAlphas=new java.util.ArrayList<>();
    private final java.util.List<View> peekClearedBgViews=new java.util.ArrayList<>();
    private final java.util.List<android.graphics.drawable.Drawable> peekOriginalBgs=new java.util.ArrayList<>();
    private android.content.DialogInterface.OnDismissListener dismissed;
    WorkbenchDialog(Activity activity,String title,String subtitle,int widthDp){
        super(activity,R.style.WorkbenchDialogTheme);this.activity=activity;preferredWidth=widthDp;requestWindowFeature(Window.FEATURE_NO_TITLE);
        Context c=getContext();panel=new Panel(c);panel.setAccessibilityPaneTitle(title);panel.setOrientation(LinearLayout.VERTICAL);panel.setPadding(dp(16),dp(16),dp(16),dp(16));
        panel.setBackground(WorkbenchUi.glass(c,26));panel.setClipToOutline(true);
        heading=new LinearLayout(c);heading.setGravity(Gravity.CENTER_VERTICAL);heading.setPadding(dp(4),0,0,dp(12));
        backButton=WorkbenchUi.iconButton(c,WorkbenchIcon.Kind.BACK,"返回上一级");
        backButton.setBackground(WorkbenchUi.touch(c,WorkbenchUi.FIELD,20));
        backButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams backLp=new LinearLayout.LayoutParams(dp(40),dp(40));
        backLp.rightMargin=dp(10);
        heading.addView(backButton,backLp);
        headingWords=WorkbenchUi.column(c);
        headingWords.setPadding(dp(4),0,dp(8),0);
        breadcrumbView=WorkbenchUi.text(c,"",12,WorkbenchUi.SCOPE_INK);
        breadcrumbView.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
        breadcrumbView.setPadding(0,0,0,dp(3));
        breadcrumbView.setVisibility(View.GONE);
        headingWords.addView(breadcrumbView);
        TextView name=WorkbenchUi.text(c,title,19,WorkbenchUi.INK);name.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));headingWords.addView(name);
        if(subtitle!=null&&!subtitle.isEmpty()){TextView detail=WorkbenchUi.text(c,subtitle,12.5f,WorkbenchUi.MUTED_READABLE);detail.setPadding(0,dp(4),dp(4),0);detail.setMaxLines(2);detail.setLineSpacing(0f,1.2f);detail.setEllipsize(android.text.TextUtils.TruncateAt.END);headingWords.addView(detail);}
        heading.addView(headingWords,new LinearLayout.LayoutParams(0,-2,1));ImageButton close=WorkbenchUi.iconButton(c,WorkbenchIcon.Kind.CLOSE,"关闭"+title);close.setBackground(WorkbenchUi.touch(c,WorkbenchUi.FIELD,20));close.setOnClickListener(v->dismiss());heading.addView(close,new LinearLayout.LayoutParams(dp(40),dp(40)));panel.addView(heading);
        stickyHeader=WorkbenchUi.column(c);stickyHeader.setVisibility(View.GONE);panel.addView(stickyHeader,new LinearLayout.LayoutParams(-1,-2));
        FrameLayout scrollContainer=new FrameLayout(c);
        scrollView=new ScrollView(c);scrollView.setFillViewport(false);scrollView.setVerticalScrollBarEnabled(true);scrollView.setScrollbarFadingEnabled(true);scrollView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        body=WorkbenchUi.column(c);scrollView.addView(body);
        scrollContainer.addView(scrollView,new FrameLayout.LayoutParams(-1,-2));
        bottomScrollFade=new View(c);
        bottomScrollFade.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00111318,0xa8111318}));
        bottomScrollFade.setClickable(false);
        bottomScrollFade.setFocusable(false);
        bottomScrollFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bottomScrollFade.setVisibility(View.GONE);
        scrollContainer.addView(bottomScrollFade,new FrameLayout.LayoutParams(-1,dp(16),Gravity.BOTTOM));
        scrollView.setOnScrollChangeListener((v,sx,sy,osx,osy)->updateScrollFade());
        body.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->scrollView.post(this::updateScrollFade));
        scrollView.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->scrollView.post(this::updateScrollFade));
        panel.addView(scrollContainer,new LinearLayout.LayoutParams(-1,-2,1));
        footer=new LinearLayout(c);footer.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);footer.setPadding(0,dp(12),0,0);footer.setVisibility(View.GONE);panel.addView(footer);
        setContentView(panel);setCanceledOnTouchOutside(true);
        Window window=getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);window.setDimAmount(.20f);window.setElevation(dp(24));window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (((WindowPrompt.Host) activity.getApplication()).desktopMode()) enableWindowDrag(window);
        panel.setOnApplyWindowInsetsListener((v,insets)->{panel.post(this::fit);return insets;});
    }
    WorkbenchDialog anchoredTo(View view){anchor=view;centerAnchor=false;centerBelowAnchor=false;return this;}
    WorkbenchDialog anchoredBelowCentered(View view){anchor=view;centerAnchor=false;centerBelowAnchor=true;return this;}
    WorkbenchDialog anchoredCenter(View view){anchor=view;centerAnchor=true;centerBelowAnchor=false;return this;}
    WorkbenchDialog backAction(String parentLabel,Runnable action){
        this.onBack=action;
        if(action==null){
            backButton.setVisibility(View.GONE);
            breadcrumbView.setVisibility(View.GONE);
            return this;
        }
        String label=(parentLabel==null||parentLabel.isEmpty())?"上一级":parentLabel;
        backButton.setContentDescription("返回"+label);
        backButton.setTooltipText("返回"+label);
        backButton.setOnClickListener(v->runAfterDismiss(action));
        backButton.setVisibility(View.VISIBLE);
        breadcrumbView.setText(label+" /");
        breadcrumbView.setVisibility(View.VISIBLE);
        return this;
    }
    WorkbenchDialog panelSurface(){panel.setBackground(WorkbenchUi.panel(getContext(),22));return this;}
    void headingAction(String label,String description,Runnable action){
        Button button=WorkbenchUi.button(getContext(),label,false);
        button.setContentDescription(description);
        button.setPadding(dp(12),0,dp(12),0);
        button.setOnClickListener(v->runAfterDismiss(action));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(40));
        lp.rightMargin=dp(10);
        heading.addView(button,heading.getChildCount()-1,lp);
    }
    WorkbenchDialog customSurface(android.graphics.drawable.Drawable background){panel.setBackground(background);return this;}
    WorkbenchDialog menuSurface(){return menuSurface(WorkbenchUi.menuPanel(getContext(),26),false);}
    WorkbenchDialog stageMenuSurface(boolean compact){return menuSurface(WorkbenchUi.panel(getContext(),26),compact);}
    private WorkbenchDialog menuSurface(android.graphics.drawable.Drawable background,boolean compact){
        panel.setBackground(background);
        int vertical=dp(compact?8:13);
        panel.setPadding(dp(14),vertical,dp(14),vertical);
        heading.setVisibility(View.GONE);
        scrollView.setVerticalScrollBarEnabled(false);
        footer.setPadding(0,dp(compact?7:10),0,0);
        return this;
    }
    void setStickyHeader(View view){
        stickyHeader.removeAllViews();
        if(view==null){
            stickyHeader.setVisibility(View.GONE);
            return;
        }
        stickyHeader.addView(view,new LinearLayout.LayoutParams(-1,-2));
        stickyHeader.setVisibility(View.VISIBLE);
    }
    <T extends View> T findPanelViewWithTag(Object tag){
        return panel.findViewWithTag(tag);
    }
    private void updateScrollFade(){
        boolean canScrollDown=!previewPeeking&&scrollView.canScrollVertically(1);
        int target=canScrollDown?View.VISIBLE:View.GONE;
        if(bottomScrollFade.getVisibility()!=target)bottomScrollFade.setVisibility(target);
    }
    public Button action(String label,boolean primary,Runnable action){Button button=WorkbenchUi.button(getContext(),label,primary);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(48),1);if(footer.getChildCount()>0)lp.leftMargin=dp(10);footer.addView(button,lp);footer.setVisibility(View.VISIBLE);button.setOnClickListener(v->action.run());return button;}
    // Start both host animations in the same frame so the stage never appears between panels.
    void replaceWith(Runnable showNext){
        if(!inHost()){runAfterDismiss(showNext);return;}
        dismiss();
        showNext.run();
    }
    void runAfterDismiss(Runnable action){dismiss();activity.getWindow().getDecorView().post(action);}
    void row(WorkbenchIcon.Kind icon,String label,String detail,boolean arrow,boolean danger,Runnable action){LinearLayout row=WorkbenchUi.row(getContext(),icon,label,detail,arrow,danger);body.addView(row);row.setOnClickListener(v->runAfterDismiss(action));}
    Switch switchRow(WorkbenchIcon.Kind icon,String label,String detail,boolean checked,Runnable action){
        return switchRow(body,icon,label,detail,checked,action);
    }
    Switch switchRow(LinearLayout target,WorkbenchIcon.Kind icon,String label,String detail,boolean checked,Runnable action){
        Context c=getContext();LinearLayout row=WorkbenchUi.row(c,icon,label,detail,false,false);Switch toggle=new Switch(c);toggle.setShowText(false);toggle.setContentDescription(label);toggle.setChecked(checked);
        WorkbenchUi.styleSwitch(toggle);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.leftMargin=dp(12);row.addView(toggle,lp);target.addView(row);
        row.setOnClickListener(v->{if(toggle.isEnabled())toggle.performClick();});
        if(action!=null)toggle.setOnClickListener(v->runAfterDismiss(action));
        return toggle;
    }
    /** Structured section header with spatial scope pill + rounded frosted group card container. */
    LinearLayout settingsGroup(String title,String scopeTag){
        Context c=getContext();
        LinearLayout header=new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4),body.getChildCount()==0?dp(4):dp(14),dp(4),dp(7));
        TextView titleView=WorkbenchUi.text(c,title,13,0xeeedf1f7);
        titleView.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
        header.addView(titleView,new LinearLayout.LayoutParams(0,-2,1));
        if(scopeTag!=null&&!scopeTag.isEmpty()){
            TextView badge=WorkbenchUi.text(c,scopeTag,12,WorkbenchUi.SCOPE_INK);
            badge.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
            badge.setPadding(dp(8),dp(3),dp(8),dp(3));
            badge.setBackground(WorkbenchUi.shape(c,WorkbenchUi.SCOPE_BG,99));
            header.addView(badge,new LinearLayout.LayoutParams(-2,-2));
        }
        body.addView(header,new LinearLayout.LayoutParams(-1,-2));
        return settingsCard();
    }
    LinearLayout settingsCard(){
        Context c=getContext();
        LinearLayout card=WorkbenchUi.column(c);
        android.graphics.drawable.GradientDrawable bg=WorkbenchUi.shape(c,WorkbenchUi.GROUP_CARD,16);
        bg.setStroke(Math.max(1,dp(.75f)),WorkbenchUi.LINE);
        card.setBackground(bg);
        card.setClipToOutline(true);
        body.addView(card,new LinearLayout.LayoutParams(-1,-2));
        return card;
    }
    /** High-readability Level-2 settings row inside a group card, with optional scope/status pill. */
    LinearLayout settingsRow(LinearLayout group,WorkbenchIcon.Kind icon,String title,String subtitle,
                             String statusPill,boolean statusActive,boolean arrow,boolean dividerBelow,
                             boolean dismissOnClick,Runnable action){
        Context c=getContext();
        LinearLayout row=new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(62));
        row.setPadding(dp(12),dp(11),dp(12),dp(11));
        row.setBackground(WorkbenchUi.touch(c,0,12));
        row.setFocusable(true);
        if(icon!=null){
            FrameLayout badge=new FrameLayout(c);
            badge.setBackground(WorkbenchUi.shape(c,statusActive?0x24ffffff:0x16ffffff,11));
            badge.addView(WorkbenchUi.icon(c,icon,statusActive?WorkbenchUi.INK:WorkbenchUi.ACCENT),
                    new FrameLayout.LayoutParams(dp(18),dp(18),Gravity.CENTER));
            LinearLayout.LayoutParams iconLp=new LinearLayout.LayoutParams(dp(36),dp(36));
            iconLp.rightMargin=dp(12);
            row.addView(badge,iconLp);
        }
        LinearLayout words=WorkbenchUi.column(c);
        LinearLayout topLine=new LinearLayout(c);
        topLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView=WorkbenchUi.text(c,title,15,WorkbenchUi.INK);
        titleView.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topLine.addView(titleView,new LinearLayout.LayoutParams(0,-2,1));
        if(statusPill!=null&&!statusPill.isEmpty()){
            TextView pill=WorkbenchUi.text(c,statusPill,12,statusActive?WorkbenchUi.SUCCESS:WorkbenchUi.MUTED_READABLE);
            pill.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
            pill.setPadding(dp(8),dp(3),dp(8),dp(3));
            pill.setBackground(WorkbenchUi.shape(c,statusActive?WorkbenchUi.STATUS_ON_BG:WorkbenchUi.STATUS_OFF_BG,99));
            LinearLayout.LayoutParams pillLp=new LinearLayout.LayoutParams(-2,-2);
            pillLp.leftMargin=dp(8);
            topLine.addView(pill,pillLp);
        }
        words.addView(topLine,new LinearLayout.LayoutParams(-1,-2));
        if(subtitle!=null&&!subtitle.isEmpty()){
            TextView sub=WorkbenchUi.text(c,subtitle,12,WorkbenchUi.MUTED_READABLE);
            sub.setPadding(0,dp(4),0,0);
            sub.setMaxLines(2);
            sub.setLineSpacing(0f,1.22f);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(sub,new LinearLayout.LayoutParams(-1,-2));
        }
        row.addView(words,new LinearLayout.LayoutParams(0,-2,1));
        if(arrow){
            LinearLayout.LayoutParams arrowLp=new LinearLayout.LayoutParams(dp(16),dp(16));
            arrowLp.leftMargin=dp(8);
            row.addView(WorkbenchUi.icon(c,WorkbenchIcon.Kind.NEXT,WorkbenchUi.MUTED_READABLE),arrowLp);
        }
        if(action!=null){
            row.setOnClickListener(v->{
                if(dismissOnClick)runAfterDismiss(action);
                else action.run();
            });
        }
        group.addView(row,new LinearLayout.LayoutParams(-1,-2));
        if(dividerBelow)groupDivider(group);
        return row;
    }
    /** In-place toggle row inside a group card: toggles immediately WITHOUT dismissing the dialog. */
    Switch switchRowLive(LinearLayout group,WorkbenchIcon.Kind icon,String title,String subtitle,
                         boolean checked,boolean dividerBelow,java.util.function.Consumer<Boolean> onToggle){
        return switchRowLive(group,icon,title,subtitle,checked,true,dividerBelow,null,null,onToggle);
    }
    /** Enhanced in-place toggle row that syncs icon badge, status pill, and dynamic subtitle on change. */
    Switch switchRowLive(LinearLayout group,WorkbenchIcon.Kind icon,String title,String subtitle,
                         boolean checked,boolean enabled,boolean dividerBelow,
                         java.util.function.Function<Boolean,String> statusText,
                         java.util.function.Function<Boolean,String> subtitleText,
                         java.util.function.Consumer<Boolean> onToggle){
        Context c=getContext();
        LinearLayout row=new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(62));
        row.setPadding(dp(12),dp(11),dp(12),dp(11));
        row.setBackground(WorkbenchUi.touch(c,0,12));
        row.setFocusable(enabled);
        row.setEnabled(enabled);
        row.setAlpha(enabled?1f:.48f);
        FrameLayout badge=null;
        ImageView iconView=null;
        if(icon!=null){
            badge=new FrameLayout(c);
            iconView=WorkbenchUi.icon(c,icon,WorkbenchUi.ACCENT);
            badge.addView(iconView,new FrameLayout.LayoutParams(dp(18),dp(18),Gravity.CENTER));
            LinearLayout.LayoutParams iconLp=new LinearLayout.LayoutParams(dp(36),dp(36));
            iconLp.rightMargin=dp(12);
            row.addView(badge,iconLp);
        }
        LinearLayout words=WorkbenchUi.column(c);
        LinearLayout topLine=new LinearLayout(c);
        topLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView=WorkbenchUi.text(c,title,15,WorkbenchUi.INK);
        titleView.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topLine.addView(titleView,new LinearLayout.LayoutParams(0,-2,1));
        TextView pillView=null;
        if(statusText!=null){
            pillView=WorkbenchUi.text(c,"",12,WorkbenchUi.MUTED_READABLE);
            pillView.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
            pillView.setPadding(dp(8),dp(3),dp(8),dp(3));
            LinearLayout.LayoutParams pillLp=new LinearLayout.LayoutParams(-2,-2);
            pillLp.leftMargin=dp(8);
            topLine.addView(pillView,pillLp);
        }
        words.addView(topLine,new LinearLayout.LayoutParams(-1,-2));
        String initialSub=subtitleText!=null?subtitleText.apply(checked):subtitle;
        TextView subView=null;
        if(initialSub!=null&&!initialSub.isEmpty()||subtitleText!=null){
            subView=WorkbenchUi.text(c,initialSub==null?"":initialSub,12,WorkbenchUi.MUTED_READABLE);
            subView.setPadding(0,dp(4),0,0);
            subView.setMaxLines(2);
            subView.setLineSpacing(0f,1.22f);
            subView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(subView);
        }
        row.addView(words,new LinearLayout.LayoutParams(0,-2,1));
        Switch toggle=new Switch(c);
        toggle.setShowText(false);
        toggle.setContentDescription(title);
        toggle.setChecked(checked);
        toggle.setEnabled(enabled);
        WorkbenchUi.styleSwitch(toggle);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.leftMargin=dp(12);
        row.addView(toggle,lp);
        final FrameLayout finalBadge=badge;
        final ImageView finalIconView=iconView;
        final TextView finalPillView=pillView;
        final TextView finalSubView=subView;
        java.util.function.Consumer<Boolean> syncVisuals=isChecked->{
            if(finalBadge!=null&&finalIconView!=null){
                finalBadge.setBackground(WorkbenchUi.shape(c,isChecked?WorkbenchUi.STATUS_ON_BG:0x16ffffff,11));
                finalIconView.setImageDrawable(new WorkbenchIcon(icon,isChecked?WorkbenchUi.SUCCESS:WorkbenchUi.ACCENT));
            }
            if(finalPillView!=null&&statusText!=null){
                String text=statusText.apply(isChecked);
                if(text==null||text.isEmpty()){
                    finalPillView.setVisibility(View.GONE);
                }else{
                    finalPillView.setVisibility(View.VISIBLE);
                    finalPillView.setText(text);
                    finalPillView.setTextColor(isChecked?WorkbenchUi.SUCCESS:WorkbenchUi.MUTED_READABLE);
                    finalPillView.setBackground(WorkbenchUi.shape(c,isChecked?WorkbenchUi.STATUS_ON_BG:WorkbenchUi.STATUS_OFF_BG,99));
                }
            }
            if(finalSubView!=null&&subtitleText!=null){
                String text=subtitleText.apply(isChecked);
                finalSubView.setText(text==null?"":text);
                finalSubView.setVisibility(text==null||text.isEmpty()?View.GONE:View.VISIBLE);
            }
        };
        syncVisuals.accept(checked);
        row.setOnClickListener(v->{if(toggle.isEnabled())toggle.performClick();});
        toggle.setOnCheckedChangeListener((buttonView,isChecked)->{
            syncVisuals.accept(isChecked);
            if(onToggle!=null)onToggle.accept(isChecked);
        });
        group.addView(row,new LinearLayout.LayoutParams(-1,-2));
        if(dividerBelow)groupDivider(group);
        return toggle;
    }
    void groupDivider(LinearLayout group){
        View line=new View(getContext());
        line.setBackgroundColor(WorkbenchUi.LINE);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Math.max(1,dp(.65f)));
        lp.setMargins(dp(12),0,dp(12),0);
        group.addView(line,lp);
    }
    void divider(){View line=new View(getContext());line.setBackgroundColor(WorkbenchUi.LINE);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(1));lp.setMargins(dp(12),dp(8),dp(12),dp(8));body.addView(line,lp);}
    /** Stage menus stay in the host window; text editors keep a separate IME-capable window. */
    // An editor can require a separate phone Dialog window, outside the Activity's
    // normal dispatch. Route the mouse only. Fingers and IME interaction stay local.
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        return forwardMouse(event,false)||super.dispatchTouchEvent(event);
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event){
        return forwardMouse(event,true)||super.dispatchGenericMotionEvent(event);
    }
    private boolean forwardMouse(MotionEvent event,boolean generic){
        return activity instanceof StageActivity stage && stage.forwardDialogMouse(event,generic);
    }

    void preferHostSurface(){if(!hasEditor(panel))hostSurface=new HostModalSurface(activity,panel,this::dismiss,this::fit);}
    void preferHostSurface(android.widget.FrameLayout targetHost){
        if(targetHost==null){preferHostSurface();return;}
        if(!hasEditor(panel))hostSurface=new HostModalSurface(targetHost,activity.getCurrentFocus(),panel,this::dismiss,this::fit);
    }
    private static boolean hasEditor(View view){
        if(view instanceof EditText)return true;
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)if(hasEditor(group.getChildAt(i)))return true;}
        return false;
    }
    boolean inHost(){return hostSurface!=null;}
    void setPreviewPeek(boolean active,View keepVisible){
        if(previewPeeking==active)return;
        previewPeeking=active;
        if(hostSurface!=null)hostSurface.setPreviewPeek(active);
        if(active){
            bottomScrollFade.setVisibility(View.GONE);
            peekDimmedViews.clear();
            peekOriginalAlphas.clear();
            peekClearedBgViews.clear();
            peekOriginalBgs.clear();
            applyPeekAlpha(panel,keepVisible,0f);
        }else{
            restorePeekAlpha();
            scrollView.post(this::updateScrollFade);
        }
    }
    private boolean applyPeekAlpha(View view,View target,float hiddenAlpha){
        if(view==target)return true;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            boolean contains=false;
            for(int i=0;i<group.getChildCount();i++){
                if(containsView(group.getChildAt(i),target)){contains=true;break;}
            }
            if(contains){
                android.graphics.drawable.Drawable bg=view.getBackground();
                if(bg!=null){
                    peekClearedBgViews.add(view);
                    peekOriginalBgs.add(bg);
                    view.setBackground(null);
                }
                for(int i=0;i<group.getChildCount();i++)applyPeekAlpha(group.getChildAt(i),target,hiddenAlpha);
                return true;
            }
        }
        peekDimmedViews.add(view);
        peekOriginalAlphas.add(view.getAlpha());
        view.setAlpha(hiddenAlpha);
        return false;
    }
    private static boolean containsView(View root,View target){
        if(root==target)return true;
        if(!(root instanceof ViewGroup))return false;
        ViewGroup group=(ViewGroup)root;
        for(int i=0;i<group.getChildCount();i++)if(containsView(group.getChildAt(i),target))return true;
        return false;
    }
    private void restorePeekAlpha(){
        for(int i=0;i<peekClearedBgViews.size();i++){
            peekClearedBgViews.get(i).setBackground(peekOriginalBgs.get(i));
        }
        peekClearedBgViews.clear();
        peekOriginalBgs.clear();
        for(int i=0;i<peekDimmedViews.size();i++){
            peekDimmedViews.get(i).setAlpha(peekOriginalAlphas.get(i));
        }
        peekDimmedViews.clear();
        peekOriginalAlphas.clear();
    }
    @Override public boolean isShowing(){return inHost()?hostSurface.isShowing():super.isShowing();}
    @Override public void setOnDismissListener(android.content.DialogInterface.OnDismissListener listener){dismissed=listener;super.setOnDismissListener(listener);}
    @Override public void show(){if(inHost()){hostSurface.show();fit();}else{fitWindow();super.show();}}
    @Override public void dismiss(){
        if(previewPeeking)setPreviewPeek(false,null);
        if(!inHost()){super.dismiss();return;}
        if(!isShowing())return;hostSurface.dismiss();if(dismissed!=null)dismissed.onDismiss(this);
    }
    /** Dismiss a temporary in-panel choice before leaving the host dialog. */
    void inlineBackAction(Runnable action){inlineBack=action;}
    void scrollToStart(){scrollView.scrollTo(0,0);}
    @Override public void onBackPressed(){
        if(inlineBack!=null){inlineBack.run();return;}
        if(onBack!=null){runAfterDismiss(onBack);return;}
        if(inHost())dismiss();else super.onBackPressed();
    }
    void fit(){
        if(isShowing())fitWindow();
    }
    private void fitWindow(){
        Rect bounds=WindowCompat.currentWindowBounds(activity);
        WindowInsets metricsInsets=WindowCompat.currentWindowInsets(activity,activity.getWindow().getDecorView());
        Insets safe=WindowCompat.systemBarsAndCutoutInsets(metricsInsets);
        WindowInsets root=panel.getRootWindowInsets();int keyboard=WindowCompat.imeInsets(root).bottom;
        if(inHost()){
            Rect usable=hostSurface.isCustomHost()
                    ?hostSurface.available(bounds,Insets.NONE,0)
                    :hostSurface.available(bounds,safe,keyboard);
            int width=Math.max(dp(240),Math.min(dp(preferredWidth),usable.width()-dp(32)));
            panel.maxHeight=Math.max(dp(160),usable.height()-dp(32));
            panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(panel.maxHeight,View.MeasureSpec.AT_MOST));
            hostSurface.place(width,panel.getMeasuredHeight(),usable,anchor,centerAnchor,centerBelowAnchor);return;
        }
        int available=Math.max(dp(160),bounds.height()-safe.top-Math.max(safe.bottom,keyboard)-dp(32));
        int width=Math.max(dp(240),Math.min(dp(preferredWidth),bounds.width()-safe.left-safe.right-dp(32)));
        boolean resized=panel.maxHeight!=available;panel.maxHeight=available;panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(available,View.MeasureSpec.AT_MOST));
        WindowManager.LayoutParams attrs=getWindow().getAttributes();int gravity=Gravity.CENTER,x=0,y=0;
        if(anchor!=null&&anchor.isAttachedToWindow()){
            int[] location=new int[2];anchor.getLocationOnScreen(location);gravity=Gravity.TOP|Gravity.LEFT;
            if(centerAnchor){
                int cx=location[0]+anchor.getWidth()/2-bounds.left-safe.left;
                int cy=location[1]+anchor.getHeight()/2-bounds.top-safe.top;
                x=Math.max(dp(16),Math.min(cx-width/2,bounds.width()-safe.left-safe.right-width-dp(16)));
                y=Math.max(dp(16),Math.min(cy-panel.getMeasuredHeight()/2,bounds.height()-safe.top-safe.bottom-panel.getMeasuredHeight()-dp(16)));
            }else{
                int rawX=centerBelowAnchor?location[0]+(anchor.getWidth()-width)/2-bounds.left-safe.left:location[0]-bounds.left-safe.left;
                x=Math.max(dp(16),Math.min(rawX,bounds.width()-safe.left-safe.right-width-dp(16)));
                y=Math.max(dp(16),Math.min(location[1]+anchor.getHeight()+dp(8)-bounds.top-safe.top,bounds.height()-safe.top-safe.bottom-panel.getMeasuredHeight()-dp(16)));
            }
        }
        if(attrs.width!=width||attrs.height!=WindowManager.LayoutParams.WRAP_CONTENT||attrs.gravity!=gravity||attrs.x!=x||attrs.y!=y){attrs.width=width;attrs.height=WindowManager.LayoutParams.WRAP_CONTENT;attrs.gravity=gravity;attrs.x=x;attrs.y=y;getWindow().setAttributes(attrs);}
        if(resized)panel.requestLayout();
    }
    private int dp(float value){return WorkbenchUi.dp(getContext(),value);}
    private final class Panel extends LinearLayout {
        int maxHeight=Integer.MAX_VALUE;
        @Override public PointerIcon onResolvePointerIcon(MotionEvent event,int index){
            if(!inHost()&&activity instanceof StageActivity stage){
                PointerIcon icon=stage.dialogMouseIcon(event);
                if(icon!=null)return icon;
            }
            return super.onResolvePointerIcon(event,index);
        }
        Panel(Context c){super(c);}
        @Override protected void onMeasure(int width,int height){int limit=Math.min(maxHeight,View.MeasureSpec.getSize(height));super.onMeasure(width,View.MeasureSpec.makeMeasureSpec(limit,View.MeasureSpec.AT_MOST));}
    }
}
