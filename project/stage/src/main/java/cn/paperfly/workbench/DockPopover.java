package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Dock controls in the Stage scene, with a transparent outside-touch target. */
final class DockPopover {
    private static final int PANEL_PADDING_DP=6;
    private static final int FOLDER_HORIZONTAL_PADDING_DP=11;
    private static final int FOLDER_VERTICAL_PADDING_DP=10;
    private static final int FOLDER_RADIUS_DP=22;
    private static final int FOLDER_CELL_DP=96;
    private static final int MIN_FOLDER_CELL_DP=90;
    private static final int FOLDER_ICON_DP=44;
    private static final int MAX_FOLDER_COLUMNS=3;
    private static final int VISIBLE_FOLDER_ROWS=2;

    static final class Action {
        final WorkbenchIcon.Kind icon;
        final String label;
        final boolean danger,dismiss;
        final Runnable run;
        Action(WorkbenchIcon.Kind icon,String label,Runnable run){this(icon,label,false,run);}
        Action(WorkbenchIcon.Kind icon,String label,boolean danger,Runnable run){this(icon,label,danger,true,run);}
        Action(WorkbenchIcon.Kind icon,String label,boolean danger,boolean dismiss,Runnable run){
            this.icon=icon;this.label=label;this.danger=danger;this.dismiss=dismiss;this.run=run;
        }
    }

    private final StageScene scene;
    private final FrameLayout overlay;
    private final DesktopTaskbarRightClick.SecondaryClick overlayRightClick=new DesktopTaskbarRightClick.SecondaryClick();
    private final Runnable onDismiss;
    private final Rect anchorBounds=new Rect(),sceneBounds=new Rect();
    private final Map<View,Integer> accessibility=new LinkedHashMap<>();
    private final ViewTreeObserver.OnPreDrawListener trackAnchor=this::followAnchor;
    private ViewTreeObserver observed;
    private View previousFocus,anchor;
    private LinearLayout panel;
    private View exitingPanel;
    private TextView title;
    private FolderGrid folderGrid;
    private int measuredWidth,measuredLimit,contentHeight;

    DockPopover(StageScene scene,Runnable onDismiss){
        this.scene=scene;this.onDismiss=onDismiss;
        overlay=new FrameLayout(scene.getContext()){
            @android.annotation.SuppressLint("ClickableViewAccessibility")
            @Override public boolean onTouchEvent(MotionEvent event){
                DesktopTaskbarRightClick.Outcome outcome=switch(event.getActionMasked()){
                    case MotionEvent.ACTION_DOWN->overlayRightClick.onDown(
                            event.isButtonPressed(MotionEvent.BUTTON_SECONDARY),
                            event.isButtonPressed(MotionEvent.BUTTON_PRIMARY));
                    case MotionEvent.ACTION_MOVE->overlayRightClick.onMove();
                    case MotionEvent.ACTION_UP->overlayRightClick.onUp(
                            event.getX(),event.getY(),getWidth(),getHeight(),
                            (event.getFlags()&MotionEvent.FLAG_CANCELED)!=0);
                    case MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN->overlayRightClick.onCancel();
                    default->DesktopTaskbarRightClick.Outcome.PASS;
                };
                if(outcome==DesktopTaskbarRightClick.Outcome.TRIGGER){
                    dismiss();
                    return true;
                }
                return outcome==DesktopTaskbarRightClick.Outcome.CONSUME||super.onTouchEvent(event);
            }
            @Override protected void onDetachedFromWindow(){
                overlayRightClick.reset();
                super.onDetachedFromWindow();
            }
        };
        overlay.setClipChildren(false);overlay.setClipToPadding(false);
        overlay.setTranslationZ(dp(100));
        overlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        overlay.setOnClickListener(view->dismiss());
        overlay.setOnContextClickListener(view->{
            if(overlayRightClick.onContextClick()==DesktopTaskbarRightClick.Outcome.TRIGGER)dismiss();
            return true;
        });
    }

    boolean isShowing(){return panel!=null;}
    View anchor(){return anchor;}

    void showMenu(View anchor,String headline,List<Action> actions){
        showMenu(anchor,headline,null,actions);
    }

    void showMenu(View anchor,String headline,Drawable icon,List<Action> actions){
        if(actions.isEmpty())return;
        Context context=scene.getContext();
        ScrollView scroll=new ScrollView(context);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list=WorkbenchUi.column(context);
        scroll.addView(list,new FrameLayout.LayoutParams(-1,-2));
        boolean previousDanger=false;
        for(Action action:actions){
            if(action.danger&&!previousDanger&&list.getChildCount()>0)addSeparator(list);
            LinearLayout row=WorkbenchUi.menuRow(context,action.icon,action.label,action.danger);
            row.setOnClickListener(view->{if(action.dismiss)dismiss();action.run.run();});
            list.addView(row,new LinearLayout.LayoutParams(-1,-2));
            previousDanger=action.danger;
        }
        show(anchor,headline,icon,scroll,null);
    }

    void showFolder(View anchor,StageDock.Item folder,Consumer<StageDock.Item> select,BiConsumer<StageDock.Item,View> menu){
        FolderGrid grid=new FolderGrid(folder,select,menu);
        show(anchor,folder.name,null,grid.scroll,grid);
    }

    void refreshFolder(StageDock.Item folder){
        if(folderGrid==null||!folderGrid.folderId.equals(folder.folderId))return;
        if(!folder.name.contentEquals(title.getText())){
            title.setText(folder.name);
            panel.setAccessibilityPaneTitle(folder.name);
            measuredWidth=0;
        }
        if(folderGrid.bind(folder))measuredWidth=0;
    }

    @android.annotation.SuppressLint("RtlHardcoded") // Anchor bounds and the resulting left margin use physical coordinates.
    private void show(View source,String label,Drawable icon,View contents,FolderGrid grid){
        if(source==null||!source.isAttachedToWindow()||!source.isShown())return;
        boolean first=!isShowing();
        if(exitingPanel!=null){
            exitingPanel.animate().cancel();overlay.removeView(exitingPanel);exitingPanel=null;
            if(overlay.getParent()==scene)scene.removeView(overlay);
        }
        if(first){
            previousFocus=scene.findFocus();
            for(int i=0;i<scene.getChildCount();i++){
                View child=scene.getChildAt(i);
                accessibility.put(child,child.getImportantForAccessibility());
                child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
            scene.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
            observed=scene.getViewTreeObserver();observed.addOnPreDrawListener(trackAnchor);
        }else{
            scene.clearFolderBackdrop(overlay);
            panel.animate().cancel();overlay.removeView(panel);
        }
        anchor=source;folderGrid=grid;measuredWidth=0;
        Context context=scene.getContext();
        final boolean interceptMenuSecondary=grid==null;
        final DesktopTaskbarRightClick.SecondaryClick panelRightClick=new DesktopTaskbarRightClick.SecondaryClick();
        panel=new LinearLayout(context){
            @Override public boolean onInterceptTouchEvent(MotionEvent event){
                if(interceptMenuSecondary){
                    int action=event.getActionMasked();
                    if(action==MotionEvent.ACTION_DOWN&&DesktopTaskbarRightClick.isSecondaryDown(
                            event.isButtonPressed(MotionEvent.BUTTON_SECONDARY),
                            event.isButtonPressed(MotionEvent.BUTTON_PRIMARY))){
                        return true;
                    }
                    if(action==MotionEvent.ACTION_POINTER_DOWN&&panelRightClick.isTracking())return true;
                }
                return super.onInterceptTouchEvent(event);
            }
            @android.annotation.SuppressLint("ClickableViewAccessibility")
            @Override public boolean onTouchEvent(MotionEvent event){
                if(interceptMenuSecondary){
                    DesktopTaskbarRightClick.Outcome outcome=switch(event.getActionMasked()){
                        case MotionEvent.ACTION_DOWN->panelRightClick.onDown(
                                event.isButtonPressed(MotionEvent.BUTTON_SECONDARY),
                                event.isButtonPressed(MotionEvent.BUTTON_PRIMARY));
                        case MotionEvent.ACTION_MOVE->panelRightClick.onMove();
                        case MotionEvent.ACTION_UP->panelRightClick.onUp(
                                event.getX(),event.getY(),getWidth(),getHeight(),
                                (event.getFlags()&MotionEvent.FLAG_CANCELED)!=0);
                        case MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN->panelRightClick.onCancel();
                        default->DesktopTaskbarRightClick.Outcome.PASS;
                    };
                    if(outcome!=DesktopTaskbarRightClick.Outcome.PASS)return true;
                }
                return super.onTouchEvent(event);
            }
            @Override protected void onDetachedFromWindow(){
                panelRightClick.reset();
                super.onDetachedFromWindow();
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        int padding=panelPadding();
        int verticalPadding=grid==null?padding:dp(FOLDER_VERTICAL_PADDING_DP);
        panel.setPadding(padding,verticalPadding,padding,verticalPadding);
        panel.setClickable(true);panel.setFocusableInTouchMode(true);
        panel.setOnContextClickListener(view->true);
        panel.setAccessibilityPaneTitle(label);
        panel.setBackground(grid==null?WorkbenchUi.panel(context,16):folderBackground(context));
        panel.setElevation(dp(grid==null?9:8));panel.setClipToOutline(true);
        title=WorkbenchUi.text(context,label,grid==null?15:14,WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);
        title.setAccessibilityHeading(true);
        if(grid==null){
            addMenuHeading(context,icon);
        }else{
            title.setGravity(Gravity.CENTER);
            title.setMinimumHeight(dp(20));
            LinearLayout.LayoutParams headingSize=new LinearLayout.LayoutParams(-1,-2);
            headingSize.bottomMargin=dp(2);
            panel.addView(title,headingSize);
        }
        panel.addView(contents,new LinearLayout.LayoutParams(-1,-2));
        overlay.addView(panel,new FrameLayout.LayoutParams(1,1,Gravity.TOP|Gravity.LEFT));
        if(!position()){dismiss();return;}
        panel.requestFocus();
        if(!first)return;
        float startScale=grid==null?.96f:.94f;
        panel.setAlpha(grid==null?.5f:.68f);panel.setScaleX(startScale);panel.setScaleY(startScale);
        panel.setTranslationY(dp(5));
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0).setDuration(grid==null?125:145)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private Drawable folderBackground(Context context){
        Drawable tint=WorkbenchUi.glassPanel(context,FOLDER_RADIUS_DP,true);
        Drawable fallback=WorkbenchUi.glassPanel(context,FOLDER_RADIUS_DP,false);
        return new LayerDrawable(new Drawable[]{tint,fallback}){
            @Override public void draw(Canvas canvas){
                if(scene.hasFolderBackdrop(canvas)){
                    scene.drawFolderBackdrop(canvas);
                    tint.draw(canvas);
                }else fallback.draw(canvas);
            }
        };
    }

    private void addMenuHeading(Context context,Drawable icon){
        LinearLayout heading=new LinearLayout(context);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPaddingRelative(dp(10),0,dp(10),0);
        if(icon!=null){
            ImageView badge=new ImageView(context);
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            badge.setScaleType(ImageView.ScaleType.FIT_CENTER);
            StageDock.bindIcon(badge,icon);
            heading.addView(badge,new LinearLayout.LayoutParams(dp(20),dp(20)));
        }
        LinearLayout.LayoutParams titleSize=new LinearLayout.LayoutParams(0,-2,1);
        if(icon!=null)titleSize.setMarginStart(dp(10));
        heading.addView(title,titleSize);
        panel.addView(heading,new LinearLayout.LayoutParams(-1,dp(38)));
        addSeparator(panel);
    }

    private void addSeparator(LinearLayout target){
        View line=new View(scene.getContext());
        line.setBackgroundColor(WorkbenchUi.FIELD);
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,dp(1));
        size.setMargins(dp(10),dp(3),dp(10),dp(3));
        target.addView(line,size);
    }

    boolean dismiss(){
        if(!isShowing())return false;
        if(observed!=null&&observed.isAlive())observed.removeOnPreDrawListener(trackAnchor);
        observed=null;
        scene.clearFolderBackdrop(overlay);
        LinearLayout closing=panel;
        closing.animate().cancel();
        closing.setClickable(false);
        for(Map.Entry<View,Integer> entry:accessibility.entrySet())entry.getKey().setImportantForAccessibility(entry.getValue());
        accessibility.clear();
        View focus=previousFocus;
        panel=null;anchor=null;previousFocus=null;folderGrid=null;title=null;
        if(focus!=null&&focus.isAttachedToWindow()&&focus.isShown())focus.requestFocus();
        if(closing.isAttachedToWindow()){
            exitingPanel=closing;
            closing.animate().alpha(0f).scaleX(.95f).scaleY(.95f).translationY(dp(4)).setDuration(110)
                    .setInterpolator(new DecelerateInterpolator()).withEndAction(()->{
                        if(exitingPanel==closing){
                            exitingPanel=null;
                            overlay.removeView(closing);
                            if(panel==null&&overlay.getParent()==scene)scene.removeView(overlay);
                        }
                    }).start();
        }else{
            scene.removeView(overlay);overlay.removeView(closing);
        }
        onDismiss.run();
        return true;
    }

    private boolean followAnchor(){
        if(isShowing()&&!position())dismiss();
        return true;
    }

    private boolean position(){
        if(!anchor.isAttachedToWindow()||!anchor.isShown()||!anchor.getGlobalVisibleRect(anchorBounds)
                ||!scene.getGlobalVisibleRect(sceneBounds))return false;
        int edge=dp(8);
        int preferredWidth=folderGrid==null?dp(220):folderGrid.preferredWidth();
        int width=Math.min(preferredWidth,sceneBounds.width()-2*edge);
        int gap=dp(folderGrid==null?7:11);
        int bottom=Math.min(sceneBounds.height()-edge,anchorBounds.top-sceneBounds.top-gap);
        if(width<=0||bottom<=edge)return false;
        int limit=bottom-edge;
        if(measuredWidth!=width||measuredLimit!=limit){
            if(folderGrid!=null)folderGrid.fitColumns(width-2*panelPadding());
            panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(limit,View.MeasureSpec.AT_MOST));
            measuredWidth=width;measuredLimit=limit;contentHeight=panel.getMeasuredHeight();
        }
        int center=anchorBounds.centerX()-sceneBounds.left;
        int left=Math.max(edge,Math.min(center-width/2,sceneBounds.width()-edge-width));
        int height=contentHeight;
        int top=bottom-height;
        panel.setPivotX(Math.min(width,Math.max(0,center-left)));panel.setPivotY(height);
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)panel.getLayoutParams();
        if(params.width!=width||params.height!=height||params.leftMargin!=left||params.topMargin!=top){
            params.width=width;params.height=height;params.leftMargin=left;params.topMargin=top;
            panel.setLayoutParams(params);
            if(folderGrid!=null)scene.setFolderBackdrop(overlay,left,top,width,height);
        }
        return true;
    }

    private int dp(float value){return WorkbenchUi.dp(scene.getContext(),value);}
    private int panelPadding(){return dp(folderGrid==null?PANEL_PADDING_DP:FOLDER_HORIZONTAL_PADDING_DP);}

    private static final class FolderScroll extends ScrollView {
        private final LinearLayout rows;
        FolderScroll(LinearLayout rows){
            super(rows.getContext());
            this.rows=rows;
            setOverScrollMode(OVER_SCROLL_NEVER);
            setScrollBarSize(WorkbenchUi.dp(getContext(),2));
            setVerticalScrollbarThumbDrawable(WorkbenchUi.shape(getContext(),WorkbenchUi.LINE,1));
            addView(rows,new FrameLayout.LayoutParams(-1,-2));
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            super.onMeasure(widthSpec,heightSpec);
            if(MeasureSpec.getMode(heightSpec)==MeasureSpec.EXACTLY)return;
            int leadingRowsHeight=0;
            for(int i=0;i<Math.min(rows.getChildCount(),VISIBLE_FOLDER_ROWS);i++){
                leadingRowsHeight+=rows.getChildAt(i).getMeasuredHeight();
            }
            setMeasuredDimension(getMeasuredWidthAndState(),Math.min(getMeasuredHeight(),leadingRowsHeight));
        }
    }

    private final class FolderGrid {
        private final String folderId;
        private final FolderScroll scroll;
        private final LinearLayout rows;
        private final Consumer<StageDock.Item> select;
        private final BiConsumer<StageDock.Item,View> menu;
        private Map<String,FolderTile> tiles=new LinkedHashMap<>();
        private List<String> order=new ArrayList<>();
        private int columns,cellWidth;

        FolderGrid(StageDock.Item folder,Consumer<StageDock.Item> select,BiConsumer<StageDock.Item,View> menu){
            folderId=folder.folderId;this.select=select;this.menu=menu;
            rows=WorkbenchUi.column(scene.getContext());
            scroll=new FolderScroll(rows);
            bind(folder);
        }

        boolean bind(StageDock.Item folder){
            List<String> next=new ArrayList<>();
            Map<String,FolderTile> retained=new LinkedHashMap<>();
            boolean labelsChanged=false;
            for(StageDock.Item app:folder.children){
                FolderTile tile=tiles.get(app.key);
                if(tile==null)tile=new FolderTile();
                labelsChanged|=tile.bind(app);
                next.add(app.key);retained.put(app.key,tile);
            }
            tiles=retained;
            if(next.equals(order))return labelsChanged;
            order=next;cellWidth=0;return true;
        }

        int preferredWidth(){
            return Math.max(dp(140),preferredColumns()*dp(FOLDER_CELL_DP)+2*dp(FOLDER_HORIZONTAL_PADDING_DP));
        }

        private int preferredColumns(){
            return order.size()==4?2:Math.max(1,Math.min(MAX_FOLDER_COLUMNS,order.size()));
        }

        void fitColumns(int contentWidth){
            int count=Math.max(1,Math.min(preferredColumns(),contentWidth/dp(MIN_FOLDER_CELL_DP)));
            int width=Math.max(1,Math.min(dp(FOLDER_CELL_DP),contentWidth/count));
            if(columns==count&&cellWidth==width)return;
            columns=count;cellWidth=width;
            layoutRows();
        }

        private void layoutRows(){
            for(int i=0;i<rows.getChildCount();i++)((LinearLayout)rows.getChildAt(i)).removeAllViews();
            rows.removeAllViews();
            for(int start=0;start<order.size();start+=columns){
                LinearLayout row=new LinearLayout(scene.getContext());
                row.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
                for(int index=start;index<Math.min(start+columns,order.size());index++){
                    row.addView(tiles.get(order.get(index)),new LinearLayout.LayoutParams(cellWidth,-2));
                }
                rows.addView(row,new LinearLayout.LayoutParams(-1,-2));
            }
        }

        private final class FolderTile extends LinearLayout {
            private final ImageView icon;
            private final TextView label;
            private final View indicator;
            private StageDock.Item item;
            FolderTile(){
                super(scene.getContext());
                setOrientation(VERTICAL);setGravity(Gravity.CENTER_HORIZONTAL);setFocusable(true);
                setPadding(dp(4),dp(4),dp(4),dp(5));
                setBackground(WorkbenchUi.touch(getContext(),0,16));
                icon=new ImageView(getContext());icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                addView(icon,new LinearLayout.LayoutParams(dp(FOLDER_ICON_DP),dp(FOLDER_ICON_DP)));
                indicator=new View(getContext());
                indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                indicator.setBackground(WorkbenchUi.shape(getContext(),WorkbenchUi.ACCENT,1));
                LinearLayout.LayoutParams indicatorSize=new LinearLayout.LayoutParams(dp(9),dp(2));
                indicatorSize.topMargin=dp(3);
                addView(indicator,indicatorSize);
                label=WorkbenchUi.text(getContext(),"",11,WorkbenchUi.INK);
                label.setSingleLine(true);label.setEllipsize(TextUtils.TruncateAt.END);
                label.setGravity(Gravity.CENTER);
                label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=dp(3);
                addView(label,params);
                setOnClickListener(v->{if(item.available){dismiss();select.accept(item);}});
                setOnLongClickListener(v->{menu.accept(item,this);return true;});
                setOnContextClickListener(v->{menu.accept(item,this);return true;});
            }

            @Override public boolean onKeyDown(int code,KeyEvent event){
                return StageDock.menuKey(code,event)||super.onKeyDown(code,event);
            }

            @Override public boolean onKeyUp(int code,KeyEvent event){
                if(!StageDock.menuKey(code,event))return super.onKeyUp(code,event);
                menu.accept(item,this);return true;
            }

            boolean bind(StageDock.Item value){
                if(item==null||item.icon!=value.icon)StageDock.bindIcon(icon,value.icon);
                if(item==null||item.selected!=value.selected){
                    setSelected(value.selected);
                    indicator.setVisibility(value.selected?VISIBLE:INVISIBLE);
                }
                if(item==null||item.available!=value.available){
                    icon.setAlpha(value.available?1f:.35f);
                    label.setTextColor(value.available?WorkbenchUi.INK:WorkbenchUi.MUTED);
                }
                boolean labelChanged=item==null||!item.name.equals(value.name);
                if(labelChanged)label.setText(value.name);
                if(labelChanged||item.available!=value.available){
                    setContentDescription(value.name+(value.available?"":" · 暂不可用"));
                }
                item=value;
                return labelChanged;
            }
        }
    }
}
