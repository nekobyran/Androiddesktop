package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.*;

/** One independently accessible handle per adjacent pair; preview is never persisted here. */
@android.annotation.SuppressLint("ViewConstructor")
final class SplitDivider extends FrameLayout {
    interface Actions {
        void begin(WorkspaceCard card);
        void preview(WorkspaceCard card,List<Float> weights);
        void end(WorkspaceCard card,List<Float> weights,boolean commit);
        void releaseTap();
        void edit(WorkspaceCard card,int boundary,boolean horizontal,View anchor);
        void swap(WorkspaceCard card,int boundary);
        void paneMenu(WorkspaceCard card,String windowId,View anchor);
        String paneName(String windowId);
    }
    private final Actions actions;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Handle> handles=new ArrayList<>();
    private final List<PaneButton> paneButtons=new ArrayList<>();
    private StageLayout.SplitArea menuArea;
    private WorkspaceCard menuCard;
    private String menuTarget;
    private float globalLeft,globalRight,globalBottom;
    private int safeTop;
    private StageLayout.Bounds bounds;
    private WorkspaceCard card;
    private List<Float> preview;
    private boolean horizontal,moved;
    private float gap,downX,downY,grabOffset;
    private int active=-1;
    private final int[] origin=new int[2];
    private final int slop;
    private int linkedBoundary=-1;
    private Handle pendingTap;
    private long firstUp;
    private boolean doubleTapEnabled,secondTap;
    private final Runnable openMenu=()->{
        Handle tapped=pendingTap;
        pendingTap=null;
        if(tapped!=null&&!dragging()&&tapped.isShown())tapped.performClick();
    };

    void setLinkedBoundary(int boundary){
        if(linkedBoundary==boundary)return;
        linkedBoundary=boundary;
        for(Handle h:handles){h.describe();h.invalidate();}
    }

    SplitDivider(Context context,Actions actions){
        super(context);this.actions=actions;slop=ViewConfiguration.get(context).getScaledTouchSlop();setWillNotDraw(false);setClipChildren(false);setClipToPadding(false);
        // Handle and pane positions are absolute scene coordinates from the left.
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    void configure(WorkspaceCard value,StageLayout.Bounds area,boolean across,float spacing,WorkspaceMode mode){
        if(mode!=WorkspaceMode.STAGE||resizing())hidePaneMenus();
        boolean allowDoubleTap=DividerActionSpec.supportsDoubleTapSwap(mode);
        if(allowDoubleTap!=doubleTapEnabled){
            cancel();
            doubleTapEnabled=allowDoubleTap;
            for(Handle handle:handles)handle.describe();
        }
        if((dragging()||pendingTap!=null)&&(!value.id.equals(card.id)||!value.apps.equals(card.apps)||!value.weights.equals(card.weights)
                ||across!=horizontal||gap!=spacing||bounds.left!=area.left||bounds.top!=area.top||bounds.right!=area.right||bounds.bottom!=area.bottom))cancel();
        card=value;bounds=area;horizontal=across;gap=spacing;if(!dragging())preview=value.weights;
        while(handles.size()>value.apps.size()-1)removeView(handles.remove(handles.size()-1));
        while(handles.size()<value.apps.size()-1){Handle handle=new Handle(getContext(),handles.size());handles.add(handle);addView(handle,handles.size()-1,new LayoutParams(1,1));}
        position();
    }
    private void hidePaneMenus(){
        if(menuCard==null)return;
        menuCard=null;
        for(PaneButton button:paneButtons)button.setVisibility(GONE);
    }
    void showPaneMenus(StageLayout.SplitArea area,String target,int topInset,View global){
        if(resizing())return;
        boolean reserve=global!=null&&global.getVisibility()==VISIBLE;
        float left=reserve?global.getTranslationX():0;
        float right=reserve?left+global.getLayoutParams().width:0;
        float bottom=reserve?global.getTranslationY()+global.getLayoutParams().height:0;
        if(menuCard==card&&area.sameGeometry(menuArea)&&Objects.equals(menuTarget,target)
                &&safeTop==topInset&&globalLeft==left&&globalRight==right&&globalBottom==bottom)return;
        menuArea=area;menuCard=card;menuTarget=target;safeTop=topInset;
        globalLeft=left;globalRight=right;globalBottom=bottom;
        float density=getResources().getDisplayMetrics().density;
        for(int i=0;i<card.apps.size();i++){
            if(i==paneButtons.size()){
                PaneButton button=new PaneButton(getContext());
                paneButtons.add(button);
                // As in Open Canvas, dots take precedence over invisible divider
                // padding in a stacked layout, but never over the divider itself.
                addView(button,new LayoutParams(1,1));
            }
            PaneButton button=paneButtons.get(i);
            String id=card.apps.get(i).id;
            StageLayout.Bounds box=area.menuTarget(card.weights,i,density,safeTop,left,right,bottom);
            button.bind(id,i,id.equals(target),box);
        }
        for(int i=card.apps.size();i<paneButtons.size();i++)paneButtons.get(i).setVisibility(GONE);
    }
    private final class PaneButton extends View {
        private final WindowHandleRenderer dots=new WindowHandleRenderer();
        private String windowId;
        private int position=-1;
        PaneButton(Context context){
            super(context);
            setFocusable(true);
            setOnClickListener(v->{
                if(!dragging()&&isShown()&&menuCard==card){
                    cancelPendingTap();
                    actions.paneMenu(card,windowId,this);
                }
            });
        }
        void bind(String id,int index,boolean directed,StageLayout.Bounds box){
            if(!id.equals(windowId)||position!=index||directed!=isSelected()){
                cancelPendingInputEvents();
                setPressed(false);
                position=index;windowId=id;setSelected(directed);
                String hint="第 "+(index+1)+" 窗 · "+actions.paneName(id)+(directed?" · 定向切换已开启":"");
                setContentDescription(hint+"，打开窗口菜单");
                setTooltipText(hint);
                invalidate();
            }
            if(box==null){setVisibility(GONE);return;}
            int width=Math.round(box.width()),height=Math.round(box.height());
            LayoutParams lp=(LayoutParams)getLayoutParams();
            if(lp.width!=width||lp.height!=height){
                lp.width=width;lp.height=height;setLayoutParams(lp);
            }
            setTranslationX(box.left);setTranslationY(box.top);
            setVisibility(VISIBLE);
        }
        @Override protected void onDraw(Canvas canvas){
            float density=getResources().getDisplayMetrics().density;
            dots.draw(canvas,getWidth()/2f,Math.min(8*density,getHeight()/2f),density,
                    true,isPressed(),false,isSelected()?StageScrollLink.HIGHLIGHT:0);
        }
    }
    boolean dragging(){return active>=0;}
    boolean resizing(){return active>=0&&moved;}
    int activeBoundary(){return active;}
    void cancelPendingTap(){
        if(pendingTap==null)return;
        removeCallbacks(openMenu);
        pendingTap=null;
    }
    @Override protected void onDetachedFromWindow(){
        cancelPendingTap();
        super.onDetachedFromWindow();
    }
    void cancel(){
        cancelPendingTap();
        if(!dragging())return;
        preview=card.weights;
        finish(false);
    }
    private int dp(float value){return WorkbenchUi.dp(getContext(),value);}
    private float coordinate(int index){return PaneLayout.divider(bounds,preview,index,horizontal,gap);}
    private void position(){
        if(bounds==null)return;float middle=horizontal?(bounds.top+bounds.bottom)/2:(bounds.left+bounds.right)/2;
        int w=dp(horizontal?32:64),h=dp(horizontal?64:32);
        boolean anyChanged=false;
        for(int i=0;i<handles.size();i++){
            Handle handle=handles.get(i);LayoutParams lp=(LayoutParams)handle.getLayoutParams();
            boolean handleChanged=false;
            if(lp.width!=w||lp.height!=h){lp.width=w;lp.height=h;handle.setLayoutParams(lp);handleChanged=true;}
            float tx=(horizontal?coordinate(i):middle)-w/2f,ty=(horizontal?middle:coordinate(i))-h/2f;
            if(Math.abs(handle.getTranslationX()-tx)>0.25f){handle.setTranslationX(tx);handleChanged=true;}
            if(Math.abs(handle.getTranslationY()-ty)>0.25f){handle.setTranslationY(ty);handleChanged=true;}
            boolean isActive=i==active;
            if(handle.lastActive!=isActive||handle.lastHorizontal!=horizontal){
                handle.lastActive=isActive;handle.lastHorizontal=horizontal;handleChanged=true;
            }
            if(handle.getContentDescription()==null){
                handle.describe();
            }
            if(handleChanged){handle.invalidate();anyChanged=true;}
        }
        if(anyChanged||dragging()||moved)invalidate();
    }
    @Override protected void onDraw(Canvas canvas){
        if(!dragging()||!moved)return;
        float middle=horizontal?(bounds.top+bounds.bottom)/2:(bounds.left+bounds.right)/2;
        float x=horizontal?coordinate(active):middle,y=horizontal?middle-dp(38):coordinate(active)-dp(16);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xe616181d);canvas.drawRoundRect(x-dp(62),y-dp(22),x+dp(62),y+dp(10),dp(16),dp(16),paint);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(Math.max(1,dp(.75f)));
        paint.setColor(WorkbenchUi.RIM);canvas.drawRoundRect(x-dp(62),y-dp(22),x+dp(62),y+dp(10),dp(16),dp(16),paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(WorkbenchUi.ACCENT);paint.setTextSize(dp(13));paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(Math.round(preview.get(active)*100)+"% / "+Math.round(preview.get(active+1)*100)+"%",x,y-dp(1),paint);
    }
    private void finish(boolean commit){
        boolean resized=moved;
        WorkspaceCard original=card;List<Float> selected=preview;active=-1;moved=false;position();
        if(resized)actions.end(original,selected,commit);
        else actions.releaseTap();
    }
    private final class Handle extends View {
        final int index;
        boolean lastActive;
        boolean lastHorizontal;
        Handle(Context context,int index){super(context);this.index=index;setFocusable(true);setOnClickListener(v->{if(card!=null&&index+1<card.apps.size())actions.edit(card,index,horizontal,this);});}
        void describe(){
            String hint=(index==linkedBoundary?"双窗同步已开启，":"")+"轻点管理窗口，"
                    +(doubleTapEnabled?"双击交换位置，":"")+"拖动调比例";
            setContentDescription("第 "+(index+1)+" 和第 "+(index+2)+" 个应用的分隔条，"+hint);
            setTooltipText(hint);
        }
        @Override protected void onDraw(Canvas canvas){
            paint.setColor(index==linkedBoundary?StageScrollLink.HIGHLIGHT:index==active?WorkbenchUi.ACCENT:0xddffffff);float x=getWidth()/2f,y=getHeight()/2f;
            canvas.drawRoundRect(x-dp(horizontal?2:22),y-dp(horizontal?22:2),x+dp(horizontal?2:22),y+dp(horizontal?22:2),dp(2),dp(2),paint);
        }
        @Override public boolean performClick(){cancelPendingTap();super.performClick();return true;}
        @Override public boolean onTouchEvent(MotionEvent event){
            int action=event.getActionMasked();SplitDivider.this.getLocationOnScreen(origin);
            float x=event.getRawX()-origin[0],y=event.getRawY()-origin[1];
            if(action==MotionEvent.ACTION_DOWN){
                if(card==null||dragging())return false;
                secondTap=pendingTap==this&&event.getEventTime()-firstUp<=ViewConfiguration.getDoubleTapTimeout();
                cancelPendingTap();
                active=index;preview=card.weights;downX=x;downY=y;grabOffset=(horizontal?x:y)-coordinate(index);moved=false;
                getParent().requestDisallowInterceptTouchEvent(true);position();
                return true;
            }
            if(active!=index)return false;
            if(action==MotionEvent.ACTION_CANCEL||event.getPointerCount()>1){cancel();return true;}
            if(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP){
                // A tap or double tap must not switch input focus or start a resize session.
                if(!moved&&Math.hypot(x-downX,y-downY)>slop){
                    moved=true;
                    actions.begin(card);
                }
                if(moved){List<Float> next=PaneLayout.moveDivider(bounds,card.weights,index,(horizontal?x:y)-grabOffset,horizontal,gap,dp(100));
                    if(!next.equals(preview)){preview=next;actions.preview(card,preview);position();}}
                if(action==MotionEvent.ACTION_UP){
                    boolean tap=!moved;
                    WorkspaceCard touched=card;
                    finish(moved);
                    if(!tap||!isShown())return true;
                    if(!doubleTapEnabled||event.getEventTime()-event.getDownTime()>=ViewConfiguration.getLongPressTimeout()){
                        performClick();
                    }else if(secondTap){
                        actions.swap(touched,index);
                    }else{
                        firstUp=event.getEventTime();
                        pendingTap=this;
                        postDelayed(openMenu,ViewConfiguration.getDoubleTapTimeout());
                    }
                }
            }return true;
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(info);info.setClassName("android.widget.SeekBar");
            float pair=preview.get(index)+preview.get(index+1);
            info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT,0,100,preview.get(index)*100/pair));
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }
        @Override public boolean performAccessibilityAction(int action,Bundle args){
            if(!dragging()&&card!=null&&isShown()&&(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD||action==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)){
                float length=(horizontal?bounds.width():bounds.height())-gap*(preview.size()-1);
                List<Float> next=PaneLayout.moveDivider(bounds,card.weights,index,coordinate(index)+length*.05f*(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD?1:-1),horizontal,gap,dp(100));
                actions.begin(card);actions.preview(card,next);actions.end(card,next,true);return true;
            }return super.performAccessibilityAction(action,args);
        }
    }
}
