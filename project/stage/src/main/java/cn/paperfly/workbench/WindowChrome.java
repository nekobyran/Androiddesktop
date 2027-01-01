package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small Aero glass window controls above the live canvas; never owns or replaces its Surface. */
final class WindowChrome extends FrameLayout {
    interface Actions {void focus();void close();void drag(MotionEvent event,boolean resize);}
    private final LinearLayout caption;
    private final ImageButton grip;
    private final TextView title;
    private float titleDownX,titleDownY;
    @android.annotation.SuppressLint("ViewConstructor") // Created only by the scene, never inflated from XML.
    WindowChrome(Context context,String name,Actions actions){
        super(context);setClipChildren(false);setClipToPadding(false);
        caption=new LinearLayout(context);caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setBackground(WorkbenchUi.glass(context,12));
        title=new TextView(context);title.setText(name);title.setTextColor(WorkbenchUi.INK);title.setTextSize(13);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setGravity(Gravity.CENTER_VERTICAL);title.setContentDescription("移动窗口："+name);title.setFocusable(true);
        title.setMaxLines(1);title.setEllipsize(android.text.TextUtils.TruncateAt.END);title.setPadding(dp(12),0,dp(6),0);
        caption.addView(title,new LinearLayout.LayoutParams(0,-1,1));title.setOnClickListener(v->actions.focus());title.setOnTouchListener((v,e)->{
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN){titleDownX=e.getRawX();titleDownY=e.getRawY();}
            actions.drag(e,false);if(e.getActionMasked()==MotionEvent.ACTION_UP&&Math.hypot(e.getRawX()-titleDownX,e.getRawY()-titleDownY)<android.view.ViewConfiguration.get(context).getScaledTouchSlop())v.performClick();return true;});
        ImageButton close=WorkbenchUi.iconButton(context,WorkbenchIcon.Kind.CLOSE,"移出 "+name);
        close.setPadding(dp(7),dp(7),dp(7),dp(7));
        close.setBackground(WorkbenchUi.touch(context,0,10));
        close.setOnClickListener(v->actions.close());
        caption.addView(close,new LinearLayout.LayoutParams(dp(34),-1));
        addView(caption,new FrameLayout.LayoutParams(-1,dp(28),Gravity.TOP));
        grip=WorkbenchUi.iconButton(context,WorkbenchIcon.Kind.RESIZE,"调整窗口大小："+name);
        grip.setPadding(dp(7),dp(7),dp(7),dp(7));
        grip.setBackground(WorkbenchUi.glass(context,10));
        addView(grip,new FrameLayout.LayoutParams(dp(32),dp(32),Gravity.BOTTOM|Gravity.RIGHT));
        grip.setOnClickListener(v->actions.focus());grip.setOnTouchListener((v,e)->{actions.drag(e,true);if(e.getActionMasked()==MotionEvent.ACTION_UP)v.performClick();return true;});
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    void name(String value){title.setText(value);title.setContentDescription("移动窗口："+value);}
    void position(float x,float y,float width,float height,float z){
        FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)getLayoutParams();int w=Math.max(1,Math.round(width)),h=Math.max(dp(60),Math.round(height)+dp(28));
        if(p.width!=w||p.height!=h){p.width=w;p.height=h;setLayoutParams(p);}setTranslationX(x);setTranslationY(y-dp(28));setTranslationZ(z);
    }
    private int dp(float value){return WorkbenchUi.dp(getContext(),value);}
}
