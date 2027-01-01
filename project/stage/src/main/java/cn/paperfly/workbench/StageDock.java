package cn.paperfly.workbench;

import android.content.Context;
import android.content.ClipData;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.*;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Content-sized Dock: only app shortcuts scroll; the add action always stays reachable. */
@android.annotation.SuppressLint("ViewConstructor")
final class StageDock extends LinearLayout {
    private static final int ITEM_SIZE_DP=48;
    private static final int ICON_SIZE_DP=34;
    private static final int ICON_TOP_DP=4;
    private static final int ACTIVE_ICON_START_DP=8;
    private static final int NO_POINTER=-1;
    interface DragListener {
        boolean allowDiagonalDrag();
        boolean onStart(Item item, View anchor, float rawX, float rawY);
        void onMove(float rawX, float rawY);
        void onEnd(float rawX, float rawY, boolean commit);
    }
    static final class Drag {final int id;final String component;boolean moved;Drag(Item item){id=item.id;component=item.component;}}
    static final class Item {
        final int id,section,slot,slotMembers;
        final String key,component,name,folderId;
        final Drawable icon;
        final boolean selected,available,running;
        final List<Item> children;
        Item(int id,String component,String name,Drawable icon,boolean selected,int section){
            this(id,component,name,icon,selected,section,true,0,0);
        }
        Item(int id,String component,String name,Drawable icon,boolean selected,int section,int slot,int slotMembers){
            this(id,component,name,icon,selected,section,true,slot,slotMembers);
        }
        Item(int id,String component,String name,Drawable icon,boolean selected,int section,boolean available){
            this(id,component,name,icon,selected,section,available,0,0);
        }
        Item(int id,String component,String name,Drawable icon,boolean selected,int section,boolean available,int slot,int slotMembers){
            this(id>=0?"window:"+id:"app:"+component,id,component,name,icon,selected,section,available,slot,slotMembers);
        }
        Item(String key,int id,String component,String name,Drawable icon,boolean selected,int section,boolean available){
            this(key,id,component,name,icon,selected,section,available,0,0);
        }
        Item(String key,int id,String component,String name,Drawable icon,boolean selected,int section,boolean available,int slot,int slotMembers){
            this.key=key;this.id=id;this.component=component;this.name=name;this.icon=icon;
            this.selected=selected;this.section=section;this.available=available;
            this.slot=slot;this.slotMembers=slotMembers;
            running=id>=0;folderId=null;children=Collections.emptyList();
        }
        Item(String folderId,String name,List<Item> children){
            this.folderId=folderId;this.name=name;this.children=Collections.unmodifiableList(new ArrayList<>(children));
            key="folder:"+folderId;id=-1;component=null;icon=null;section=DockModel.PINNED;available=true;slot=0;slotMembers=0;
            selected=this.children.stream().anyMatch(child->child.selected);
            running=this.children.stream().anyMatch(child->child.running);
        }
        boolean isFolder(){return folderId!=null;}
        boolean expanded(){return false;}
    }
    private final HorizontalScrollView scroll;
    private final LinearLayout row;
    private final FrameLayout separator;
    private final ImageButton addButton,parallelLayout,parallelExit,parallelMenu;
    private final Map<String,Tile> tiles=new LinkedHashMap<>();
    private List<String> structure=Collections.emptyList();
    private BiConsumer<Item,View> select,menu;
    private Runnable beforeDrag=()->{},pressChanged=()->{};
    private DragListener dragListener;
    private Tile pressedTile;
    private String selectedKey;
    private final int chromeDescendantFocusability=getDescendantFocusability();
    private boolean chromeInteractive=true,revealed=true,dragHidden;

    StageDock(Context context){
        this(context,null,null,null);
    }
    StageDock(Context context,Runnable exitParallel,Runnable openParallelMenu){
        this(context,exitParallel,openParallelMenu,null);
    }
    StageDock(Context context,Runnable exitParallel,Runnable openParallelMenu,Runnable openParallelLayout){
        super(context);setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);setPadding(dp(6),dp(4),dp(6),dp(4));
        setBackground(WorkbenchUi.glass(context,22));setClipToOutline(true);setElevation(dp(8));
        int itemSize=dp(ITEM_SIZE_DP);
        scroll=new HorizontalScrollView(context){
            @Override public boolean onInterceptTouchEvent(MotionEvent event){
                // A diagonal pull towards a split can cross horizontal slop before
                // reaching the 14 dp lift threshold. Let the tile arbitrate that move.
                if(event.getActionMasked()==MotionEvent.ACTION_MOVE&&pressedTile!=null
                        &&pressedTile.diagonalPull(event.getRawX()-pressedTile.pressX,event.getRawY()-pressedTile.pressY))
                    return false;
                return super.onInterceptTouchEvent(event);
            }
        };
        scroll.setHorizontalScrollBarEnabled(false);scroll.setOverScrollMode(OVER_SCROLL_NEVER);scroll.setFillViewport(false);
        scroll.setHorizontalFadingEdgeEnabled(true);scroll.setFadingEdgeLength(dp(18));
        row=new LinearLayout(context);row.setGravity(Gravity.CENTER_VERTICAL);scroll.addView(row,new HorizontalScrollView.LayoutParams(-2,itemSize));
        addView(scroll,new LayoutParams(0,itemSize,1));separator=divider();addView(separator,new LayoutParams(dp(10),itemSize));
        addButton=dockIconButton(context,WorkbenchIcon.Kind.PLUS,"添加应用",false,null);
        addView(addButton,new LayoutParams(itemSize,itemSize));
        parallelLayout=dockIconButton(context,WorkbenchIcon.Kind.LAYOUT_GRID,"切换多窗布局",false,openParallelLayout);
        LayoutParams layoutParams=new LayoutParams(itemSize,itemSize);layoutParams.setMarginStart(dp(2));addView(parallelLayout,layoutParams);
        parallelExit=dockIconButton(context,WorkbenchIcon.Kind.MULTITASK,"切换工作台模式",true,exitParallel);
        LayoutParams exitParams=new LayoutParams(itemSize,itemSize);exitParams.setMarginStart(dp(2));addView(parallelExit,exitParams);
        parallelMenu=dockIconButton(context,WorkbenchIcon.Kind.MENU,"多任务菜单",false,openParallelMenu);
        LayoutParams menuParams=new LayoutParams(itemSize,itemSize);menuParams.setMarginStart(dp(2));addView(parallelMenu,menuParams);
        showParallelActions(false,false,false);
    }
    int heightPx(){return getPaddingTop()+dp(ITEM_SIZE_DP)+getPaddingBottom();}
    private int revealOffsetX, revealOffsetY;
    void setRevealDirection(boolean adjacent,boolean right,boolean above){
        revealOffsetX=adjacent?dp(right?14:-14):0;
        revealOffsetY=adjacent?0:dp(above?14:-14);
    }
    void resetReveal(){
        animate().cancel();
        revealed=false;
        setVisibility(GONE);
        setAlpha(1f);
        setTranslationX(0f);
        setTranslationY(0f);
    }
    void applyTransition(boolean visible,float alpha,float translationY){
        animate().cancel();
        revealed=visible;
        setAlpha(alpha);
        setTranslationY(translationY);
        setVisibility(visible?VISIBLE:GONE);
    }
    void setRevealed(boolean visible){
        if(revealed==visible&&(visible?getVisibility()==VISIBLE&&getAlpha()>=0.999f&&Math.abs(getTranslationY())<0.5f:getVisibility()==GONE))return;
        animate().cancel();
        revealed=visible;
        if(visible){
            if(getVisibility()!=VISIBLE){
                setVisibility(VISIBLE);
                setAlpha(0f);
                setTranslationX(revealOffsetX);
                setTranslationY(revealOffsetY);
            }
            animate().alpha(1f).translationX(0f).translationY(0f).setDuration(170)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f)).start();
        }else if(getVisibility()==VISIBLE&&getWidth()>0){
            animate().alpha(0f).translationX(revealOffsetX).translationY(revealOffsetY).setDuration(130)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .withEndAction(()->{if(!revealed)resetReveal();}).start();
        }else resetReveal();
    }
    void showParallelActions(boolean visible,boolean showLayout,boolean showExit){
        boolean show=visible&&parallelMenu.hasOnClickListeners()&&parallelExit.hasOnClickListeners();
        parallelMenu.setVisibility(show?VISIBLE:GONE);
        parallelExit.setVisibility(show&&showExit?VISIBLE:GONE);
        parallelLayout.setVisibility(show&&showLayout&&parallelLayout.hasOnClickListeners()?VISIBLE:GONE);
    }
    View parallelMenuAnchor(){return parallelMenu;}
    View parallelModeAnchor(){return parallelExit;}
    View parallelLayoutAnchor(){return parallelLayout;}
    void render(List<Item> items,Consumer<Item> select,Consumer<Item> menu,Runnable add){
        render(items,(item,view)->select.accept(item),(item,view)->menu.accept(item),add);
    }
    void render(List<Item> items,BiConsumer<Item,View> select,BiConsumer<Item,View> menu,Runnable add){
        this.select=select;this.menu=menu;addButton.setOnClickListener(v->add.run());
        List<String> next=new ArrayList<>();Map<String,Tile> retained=new LinkedHashMap<>();String active=null;int previous=-1;
        for(Item item:items){
            if(previous>=0&&previous!=item.section)next.add("section:"+item.section);previous=item.section;
            String key=item.key;next.add(key);
            Tile tile=tiles.get(key);if(tile==null)tile=new Tile();tile.bind(item);retained.put(key,tile);if(item.selected)active=key;
        }
        if(!next.equals(structure)){
            row.removeAllViews();for(int i=0;i<next.size();i++){String key=next.get(i);Tile tile=retained.get(key);
                LayoutParams lp=new LayoutParams(tile==null?dp(12):tile.widthPx(),dp(ITEM_SIZE_DP));
                if(tile!=null&&i+1<next.size()&&retained.containsKey(next.get(i+1)))lp.rightMargin=dp(4);
                row.addView(tile==null?divider():tile,lp);
            }structure=next;
        }
        for(String key:next){Tile tile=retained.get(key);if(tile!=null){LayoutParams lp=(LayoutParams)tile.getLayoutParams();int width=tile.widthPx();if(lp.width!=width){lp.width=width;tile.setLayoutParams(lp);}}}
        tiles.clear();tiles.putAll(retained);scroll.setVisibility(items.isEmpty()?GONE:VISIBLE);separator.setVisibility(items.isEmpty()?GONE:VISIBLE);
        if(!Objects.equals(selectedKey,active)){selectedKey=active;String focus=active;
            post(()->{if(!Objects.equals(selectedKey,focus))return;Tile tile=tiles.get(focus);if(tile==null)return;
                int x=scroll.getScrollX();if(tile.getLeft()<x)scroll.smoothScrollTo(tile.getLeft(),0);
                else if(tile.getRight()>x+scroll.getWidth())scroll.smoothScrollTo(tile.getRight()-scroll.getWidth(),0);
            });
        }
    }
    void setBeforeDrag(Runnable beforeDrag){this.beforeDrag=beforeDrag;}
    void setDragListener(DragListener dragListener){this.dragListener=dragListener;}
    void setDragHidden(boolean hidden){
        if(dragHidden==hidden)return;
        dragHidden=hidden;
        if(getVisibility()!=VISIBLE)return;
        animate().cancel();
        animate().alpha(hidden?0f:1f).translationY(hidden?dp(44):0f).setDuration(hidden?140:170)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f)).start();
    }
    boolean isDragHidden(){return dragHidden;}
    void setPressChanged(Runnable changed){pressChanged=changed;}
    void setChromeInteractive(boolean value){
        if(chromeInteractive==value)return;
        chromeInteractive=value;
        if(!value)clearFocus();
        setDescendantFocusability(value?chromeDescendantFocusability:FOCUS_BLOCK_DESCENDANTS);
        setImportantForAccessibility(value?IMPORTANT_FOR_ACCESSIBILITY_AUTO:IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){return chromeInteractive&&super.dispatchTouchEvent(event);}
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event){return chromeInteractive&&super.dispatchGenericMotionEvent(event);}
    boolean pressing(){return pressedTile!=null;}
    void cancelPress(){if(pressedTile!=null)pressedTile.abortPress();}
    View tile(String key){return tiles.get(key);}
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int unboundedWidth=MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED);
        int itemHeight=MeasureSpec.makeMeasureSpec(dp(ITEM_SIZE_DP),MeasureSpec.EXACTLY);
        row.measure(unboundedWidth,itemHeight);
        int apps=scroll.getVisibility()==GONE?0:row.getMeasuredWidth()+dp(10);
        int actions=dp(ITEM_SIZE_DP);
        if(parallelLayout.getVisibility()==VISIBLE)actions+=dp(ITEM_SIZE_DP)+dp(2);
        if(parallelMenu.getVisibility()==VISIBLE)actions+=dp(ITEM_SIZE_DP)*2+dp(4);
        int width=resolveSize(getPaddingLeft()+getPaddingRight()+apps+actions,widthSpec);
        super.onMeasure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),heightSpec);
    }
    private ImageButton dockIconButton(Context context,WorkbenchIcon.Kind kind,String description,boolean active,Runnable action){
        ImageButton button=WorkbenchUi.iconButton(context,kind,description);
        button.setImageDrawable(new WorkbenchIcon(kind,active?WorkbenchUi.ON_ACCENT:WorkbenchUi.ACCENT));
        button.setBackground(new InsetDrawable(WorkbenchUi.touchBorder(context,active?WorkbenchUi.ACCENT:WorkbenchUi.FIELD,active?0x66ffffff:WorkbenchUi.LINE,16),dp(3)));
        button.setPadding(dp(13),dp(13),dp(13),dp(13));
        if(action!=null)button.setOnClickListener(v->action.run());
        return button;
    }
    private FrameLayout divider(){FrameLayout holder=new FrameLayout(getContext());View line=new View(getContext());line.setBackground(WorkbenchUi.shape(getContext(),WorkbenchUi.LINE,1));holder.addView(line,new FrameLayout.LayoutParams(dp(1),dp(20),Gravity.CENTER));holder.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);return holder;}
    private Drawable tileBackground(){
        return new InsetDrawable(WorkbenchUi.touch(getContext(),0,16),0,dp(2),0,dp(2));
    }
    private int dp(float n){return WorkbenchUi.dp(getContext(),n);}

    static void bindIcon(ImageView view,Drawable source){
        if(source==null){view.setImageResource(android.R.drawable.sym_def_app_icon);return;}
        Drawable.ConstantState state=source.getConstantState();
        view.setImageDrawable(state==null?source:state.newDrawable(view.getResources()).mutate());
    }

    static boolean menuKey(int code,KeyEvent event){
        return code==KeyEvent.KEYCODE_MENU||code==KeyEvent.KEYCODE_F10&&event.isShiftPressed();
    }

    private final class Tile extends FrameLayout {
        private final ImageView icon;
        private final FrameLayout preview;
        private final ImageView[] thumbnails=new ImageView[4];
        private final TextView label;
        private final View indicator;
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int touchSlop;
        private Item item;
        private Item heldItem;
        private int pointer=NO_POINTER;
        private float pressX,pressY,lastRawX,lastRawY;
        private boolean swallowRelease,dragging;
        Tile(){
            super(StageDock.this.getContext());setFocusable(true);
            touchSlop=ViewConfiguration.get(getContext()).getScaledTouchSlop();
            icon=new ImageView(getContext());icon.setScaleType(ImageView.ScaleType.FIT_CENTER);icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);addView(icon);
            preview=new FrameLayout(getContext());preview.setBackground(WorkbenchUi.field(getContext(),10));
            preview.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);addView(preview);
            for(int i=0;i<thumbnails.length;i++){
                ImageView image=new ImageView(getContext());image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                preview.addView(image,new FrameLayout.LayoutParams(0,0,Gravity.TOP|Gravity.START));
                thumbnails[i]=image;
            }
            label=WorkbenchUi.text(getContext(),"",12,WorkbenchUi.INK);label.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
            label.setMaxLines(1);label.setEllipsize(android.text.TextUtils.TruncateAt.END);label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);addView(label);
            indicator=new View(getContext()){@Override protected void onDraw(Canvas canvas){
                if(item==null||!item.running)return;
                boolean onScreen=item.slot>0;
                paint.setColor(item.selected||onScreen?WorkbenchUi.ACCENT:WorkbenchUi.MUTED);
                paint.setAlpha(item.selected?255:onScreen?210:190);
                float x=getWidth()/2f,y=getHeight()/2f;
                if(item.selected){float half=dp(6f);canvas.drawRoundRect(x-half,y-dp(1.2f),x+half,y+dp(1.2f),dp(1.2f),dp(1.2f),paint);}
                else if(onScreen){float half=dp(3.2f);canvas.drawRoundRect(x-half,y-dp(1f),x+half,y+dp(1f),dp(1f),dp(1f),paint);}
                else canvas.drawCircle(x,y,dp(1.5f),paint);
            }};
            indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);addView(indicator);
            setOnClickListener(v->select.accept(item,this));
            setOnLongClickListener(v->{
                if(pressedTile==this){
                    heldItem=item;
                    pressX=lastRawX;pressY=lastRawY;
                    if(item!=null&&!item.isFolder()&&item.available)pressScale(1.06f,110);
                    ViewParent parent=getParent();if(parent!=null)parent.requestDisallowInterceptTouchEvent(true);
                }
                menu.accept(item,this);
                return true;
            });
            setOnContextClickListener(v->{menu.accept(item,this);return true;});
        }

        private boolean diagonalPull(float x,float y){
            return -y>Math.abs(x)*.75f&&heldItem==null&&item!=null&&!item.isFolder()&&item.available
                    &&dragListener!=null&&dragListener.allowDiagonalDrag();
        }

        @android.annotation.SuppressLint("ClickableViewAccessibility") // View owns ordinary click and long-click dispatch.
        @Override public boolean onTouchEvent(MotionEvent event){
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                if(event.getButtonState()==0||(event.getButtonState()&MotionEvent.BUTTON_PRIMARY)!=0){
                    StageDock.this.cancelPress();
                    pressedTile=this;pointer=event.getPointerId(0);
                    pressX=lastRawX=event.getRawX();pressY=lastRawY=event.getRawY();
                    pressScale(.94f,85);pressChanged.run();
                }
                swallowRelease=false;
                return super.onTouchEvent(event);
            }
            if(action==MotionEvent.ACTION_MOVE&&pressedTile==this){
                int index=event.findPointerIndex(pointer);
                if(index<0){abortPress();return true;}
                float rawX=event.getRawX(index),rawY=event.getRawY(index);
                lastRawX=rawX;lastRawY=rawY;
                if(dragging){
                    if(dragListener!=null)dragListener.onMove(rawX,rawY);
                    return true;
                }
                float x=rawX-pressX,y=rawY-pressY;
                Item candidate=heldItem!=null?heldItem:item;
                boolean startFromHold=heldItem!=null&&Math.hypot(x,y)>=Math.max(touchSlop,dp(10));
                boolean pulling=diagonalPull(x,y);
                boolean startDirectUp=heldItem==null&&-y>=Math.max(touchSlop,dp(14))&&(pulling||-y>Math.abs(x)*1.15f);
                if(candidate!=null&&!candidate.isFolder()&&candidate.available&&(startFromHold||startDirectUp)){
                    swallowRelease=true;
                    cancelLongPress();setPressed(false);
                    ViewParent parent=getParent();if(parent!=null)parent.requestDisallowInterceptTouchEvent(true);
                    beforeDrag.run();
                    if(dragListener!=null&&dragListener.onStart(candidate,this,rawX,rawY)){
                        dragging=true;
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                        setAlpha(.25f);
                        return true;
                    }
                    startDragAndDrop(ClipData.newPlainText("工作台窗口",candidate.name),new View.DragShadowBuilder(this),new Drag(candidate),0);
                    endPress();return true;
                }
                if(heldItem==null&&!pulling&&(Math.abs(x)>touchSlop||y>touchSlop)){
                    // HorizontalScrollView sees MOVE first and takes over horizontal scrolling.
                    abortPress();return true;
                }
            }
            if(action==MotionEvent.ACTION_POINTER_DOWN&&pressedTile==this){if(!dragging)abortPress();return true;}
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                if(dragging){
                    int index=event.findPointerIndex(pointer);
                    float rx=index>=0?event.getRawX(index):pressX,ry=index>=0?event.getRawY(index):pressY;
                    dragging=false;setAlpha(1f);
                    if(dragListener!=null)dragListener.onEnd(rx,ry,action==MotionEvent.ACTION_UP);
                    swallowRelease=false;endPress();return true;
                }
                boolean handled=swallowRelease||super.onTouchEvent(event);
                swallowRelease=false;endPress();return handled;
            }
            return swallowRelease||super.onTouchEvent(event);
        }

        @Override public boolean onKeyDown(int code,KeyEvent event){return menuKey(code,event)||super.onKeyDown(code,event);}

        @Override public boolean onKeyUp(int code,KeyEvent event){
            if(menuKey(code,event)){
                menu.accept(item,this);return true;
            }
            return super.onKeyUp(code,event);
        }

        @Override protected void onDetachedFromWindow(){
            if(pressedTile==this)abortPress();
            super.onDetachedFromWindow();
        }

        private void abortPress(){
            if(dragging){
                dragging=false;setAlpha(1f);
                if(dragListener!=null)dragListener.onEnd(pressX,pressY,false);
            }
            swallowRelease=true;cancelLongPress();setPressed(false);endPress();
        }

        private void endPress(){
            if(pressedTile!=this)return;
            pressedTile=null;pointer=NO_POINTER;heldItem=null;pressScale(1f,105);
            ViewParent parent=getParent();if(parent!=null)parent.requestDisallowInterceptTouchEvent(false);
            // A catalog update may detach a tile while StageDock is rendering its replacement.
            StageDock.this.post(pressChanged);
        }

        private void pressScale(float scale,long duration){
            View visual=item.isFolder()?preview:icon;
            visual.animate().scaleX(scale).scaleY(scale).setDuration(duration).start();
        }

        int widthPx(){return dp(item.expanded()?132:ITEM_SIZE_DP);}

        void bind(Item value){
            Item previous=item;
            if(!value.isFolder()&&(previous==null||previous.icon!=value.icon))bindIcon(icon,value.icon);
            if(value.isFolder())bindPreview(value,previous);
            icon.setAlpha(value.available?1f:.36f);
            if(item==null){
                setBackground(tileBackground());setPadding(0,0,0,0);
            }
            if(item==null||item.selected!=value.selected){
                setSelected(value.selected);
            }
            item=value;
            if(previous==null||previous.expanded()!=value.expanded()||previous.isFolder()!=value.isFolder())layoutContents(value);
            if(previous==null||!Objects.equals(previous.name,value.name))label.setText(value.name);
            String section=item.section==DockModel.PINNED?"固定应用 · ":item.section==DockModel.RECENT?"最近使用 · ":"";
            String description=value.isFolder()?value.name+" · 文件夹 · "+value.children.size()+" 个应用":
                    section+(value.id<0?"打开 ":"切换 ")+value.name+(value.available?"":" · 暂不可用");
            if(!description.contentEquals(getContentDescription()==null?"":getContentDescription()))setContentDescription(description);
            if(previous==null||!Objects.equals(previous.name,value.name)||previous.section!=value.section)setTooltipText(value.isFolder()?value.name:section+value.name);
            if(previous==null||previous.running!=value.running||previous.selected!=value.selected||(previous.slot>0)!=(value.slot>0))indicator.invalidate();
        }

        private void layoutContents(Item value){
            boolean expanded=value.expanded();
            int iconSize=dp(ICON_SIZE_DP);
            FrameLayout.LayoutParams iconParams=new FrameLayout.LayoutParams(iconSize,iconSize,
                    Gravity.TOP|(expanded?Gravity.START:Gravity.CENTER_HORIZONTAL));
            iconParams.setMarginStart(expanded?dp(ACTIVE_ICON_START_DP):0);iconParams.topMargin=dp(ICON_TOP_DP);
            icon.setVisibility(value.isFolder()?GONE:VISIBLE);icon.setLayoutParams(iconParams);
            FrameLayout.LayoutParams previewParams=new FrameLayout.LayoutParams(iconSize,iconSize,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
            previewParams.topMargin=dp(ICON_TOP_DP);preview.setLayoutParams(previewParams);preview.setVisibility(value.isFolder()?VISIBLE:GONE);
            label.setVisibility(expanded?VISIBLE:GONE);
            FrameLayout.LayoutParams labelParams=new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT,Gravity.CENTER_VERTICAL);
            labelParams.setMarginStart(dp(ACTIVE_ICON_START_DP+ICON_SIZE_DP+6));labelParams.setMarginEnd(dp(8));
            label.setLayoutParams(labelParams);
            FrameLayout.LayoutParams indicatorParams=new FrameLayout.LayoutParams(dp(16),dp(4),Gravity.BOTTOM|(expanded?Gravity.START:Gravity.CENTER_HORIZONTAL));
            indicatorParams.setMarginStart(expanded?dp(ACTIVE_ICON_START_DP+(ICON_SIZE_DP-16)/2f):0);
            indicatorParams.bottomMargin=dp(3);indicator.setLayoutParams(indicatorParams);
        }

        private void bindPreview(Item value,Item previous){
            int count=Math.min(thumbnails.length,value.children.size());
            if(previous==null||count!=Math.min(thumbnails.length,previous.children.size()))layoutPreview(count);
            for(int index=0;index<thumbnails.length;index++){
                ImageView image=thumbnails[index];boolean present=index<count;
                image.setVisibility(present?VISIBLE:INVISIBLE);
                if(!present)continue;
                Item child=value.children.get(index);
                if(previous==null||index>=previous.children.size()||previous.children.get(index).icon!=child.icon)
                    bindIcon(image,child.icon);
                image.setAlpha(child.available?1f:.36f);
            }
        }

        private void layoutPreview(int count){
            int columns=count<2?1:2;
            int rows=count<=2?1:2;
            int size=dp(count==1?18:12);
            int gap=dp(2);
            int plate=dp(ICON_SIZE_DP);
            int start=(plate-columns*size-(columns-1)*gap)/2;
            int top=(plate-rows*size-(rows-1)*gap)/2;
            for(int index=0;index<count;index++){
                FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(size,size,Gravity.TOP|Gravity.START);
                params.setMarginStart(start+(index%columns)*(size+gap));
                params.topMargin=top+(index/columns)*(size+gap);
                thumbnails[index].setLayoutParams(params);
            }
        }
    }
}
