package cn.paperfly.workbench;

import android.app.Activity;
import android.graphics.Insets;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;

/** A modal surface in the existing window; never changes wallpaper or live Surface ownership. */
final class HostModalSurface {
    /** A drawn control may occupy just a small part of the anchor view. */
    interface MenuAnchor { void menuBounds(Rect local); }
    private final FrameLayout host;
    private final boolean customHost;
    private final FrameLayout overlay;
    private final View panel;
    private final View previousFocus;
    private final List<View> hidden=new ArrayList<>();
    private final List<Integer> accessibility=new ArrayList<>();
    private final Rect placedSafe=new Rect();
    private boolean showing,exiting,positioned,previewPeek;
    private final int scrim;

    HostModalSurface(Activity activity,View panel,Runnable dismiss,Runnable fit){
        this(activity.findViewById(android.R.id.content),false,activity.getCurrentFocus(),panel,dismiss,fit);
    }
    HostModalSurface(FrameLayout targetHost,View previousFocus,View panel,Runnable dismiss,Runnable fit){
        this(targetHost,true,previousFocus,panel,dismiss,fit);
    }
    private HostModalSurface(FrameLayout targetHost,boolean customHost,View previousFocus,View panel,Runnable dismiss,Runnable fit){
        host=targetHost;this.customHost=customHost;this.panel=panel;this.previousFocus=previousFocus;
        boolean desktop = ((WindowPrompt.Host) host.getContext().getApplicationContext()).desktopMode();
        scrim = desktop ? 0 : 0x5e080a0e;
        overlay = new FrameLayout(host.getContext());
        overlay.setBackgroundColor(scrim);
        overlay.setClickable(true);overlay.setOnClickListener(v->dismiss.run());
        if(customHost)overlay.setOnGenericMotionListener((v,event)->true);
        overlay.setTranslationZ(WorkbenchUi.dp(panel.getContext(),100));
        overlay.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(showing&&(r-l!=or-ol||b-t!=ob-ot))fit.run();});
        overlay.setOnApplyWindowInsetsListener((v,insets)->{if(showing)overlay.post(fit);return insets;});
        panel.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(showing&&(r-l!=or-ol||b-t!=ob-ot))overlay.post(fit);});
    }
    @android.annotation.SuppressLint("RtlHardcoded")
    void show(){
        if(showing)return;
        if(exiting)finishExit();
        showing=true;
        if(panel.getParent()!=null)((ViewGroup)panel.getParent()).removeView(panel);
        for(int i=0;i<host.getChildCount();i++){
            View child=host.getChildAt(i);hidden.add(child);accessibility.add(child.getImportantForAccessibility());
            child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        panel.setClickable(true);panel.setFocusableInTouchMode(true);
        panel.setElevation(WorkbenchUi.dp(panel.getContext(),24));
        // Fade the group once, without multiplying the panel and scrim alpha curves.
        panel.setScaleX(.975f);panel.setScaleY(.975f);panel.setTranslationY(WorkbenchUi.dp(panel.getContext(),5));
        // place() computes a physical left margin even in right-to-left locales.
        overlay.addView(panel,new FrameLayout.LayoutParams(1,1,Gravity.TOP|Gravity.LEFT));
        overlay.setAlpha(0);host.addView(overlay,new FrameLayout.LayoutParams(-1,-1));panel.requestFocus();
        overlay.animate().alpha(1).setDuration(150).setInterpolator(new DecelerateInterpolator()).start();
        panel.animate().scaleX(1).scaleY(1).translationY(0).setDuration(165).setInterpolator(new DecelerateInterpolator(1.6f)).start();
    }
    boolean isShowing(){return showing;}
    void setPreviewPeek(boolean active){
        if(previewPeek==active)return;
        previewPeek=active;
        overlay.setBackgroundColor(active ? 0 : scrim);
        panel.setElevation(active?0f:WorkbenchUi.dp(panel.getContext(),24));
    }
    boolean isCustomHost(){return customHost;}
    int hostWidth(){return host.getWidth();}
    int hostHeight(){return host.getHeight();}
    Rect available(Rect screen,Insets safe,int keyboard){
        if(customHost){
            int w=host.getWidth()>0?host.getWidth():screen.width();
            int h=host.getHeight()>0?host.getHeight():screen.height();
            return new Rect(0,0,w,h);
        }
        int[] origin=new int[2];host.getLocationOnScreen(origin);
        int w=host.getWidth()>0?host.getWidth():screen.width(),h=host.getHeight()>0?host.getHeight():screen.height();
        return new Rect(Math.max(0,screen.left+safe.left-origin[0]),Math.max(0,screen.top+safe.top-origin[1]),
                Math.min(w,screen.right-safe.right-origin[0]),Math.min(h,screen.bottom-Math.max(safe.bottom,keyboard)-origin[1]));
    }
    void placeCentered(int width,int height){
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)panel.getLayoutParams();
        if(lp.width==width&&lp.height==height&&lp.gravity==android.view.Gravity.CENTER)return;
        lp.width=width;lp.height=height;lp.gravity=android.view.Gravity.CENTER;
        panel.setLayoutParams(lp);
    }
    void place(int width,int height,Rect safe,View anchor){
        place(width,height,safe,anchor,false,false);
    }
    void place(int width,int height,Rect safe,View anchor,boolean centerAnchor){
        place(width,height,safe,anchor,centerAnchor,false);
    }
    void place(int width,int height,Rect safe,View anchor,boolean centerAnchor,boolean centerBelowAnchor){
        int gap=WorkbenchUi.dp(panel.getContext(),16);
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)panel.getLayoutParams();
        int x,y;
        if(positioned&&placedSafe.equals(safe)){
            x=Math.max(safe.left+gap,Math.min(lp.leftMargin,safe.right-width-gap));
            y=Math.max(safe.top+gap,Math.min(lp.topMargin,safe.bottom-height-gap));
        }else{
            x=safe.left+(safe.width()-width)/2;y=safe.top+(safe.height()-height)/2;
            if(anchor!=null&&anchor.isAttachedToWindow()&&anchor.isShown()&&anchor.getWidth()>0&&anchor.getHeight()>0){
                int[] a=new int[2],o=new int[2];anchor.getLocationOnScreen(a);host.getLocationOnScreen(o);
                int aw=anchor.getWidth(),ah=anchor.getHeight();
                if(anchor instanceof MenuAnchor){
                    Rect local=new Rect();
                    ((MenuAnchor)anchor).menuBounds(local);
                    a[0]+=local.left;a[1]+=local.top;aw=local.width();ah=local.height();
                }
                if(centerAnchor){
                    int cx=a[0]+aw/2-o[0];
                    int cy=a[1]+ah/2-o[1];
                    x=Math.max(safe.left+gap,Math.min(cx-width/2,safe.right-width-gap));
                    y=Math.max(safe.top+gap,Math.min(cy-height/2,safe.bottom-height-gap));
                }else{
                    int belowY=a[1]+ah-o[1]+gap/2;
                    int aboveY=a[1]-o[1]-height-gap/2;
                    if(belowY+height>safe.bottom-gap&&aboveY>=safe.top+gap){
                        x=Math.max(safe.left+gap,Math.min(a[0]-o[0]+(aw-width)/2,safe.right-width-gap));
                        y=aboveY;
                    }else{
                        int rawX=centerBelowAnchor?a[0]-o[0]+(aw-width)/2:a[0]-o[0];
                        x=Math.max(safe.left+gap,Math.min(rawX,safe.right-width-gap));
                        y=Math.max(safe.top+gap,Math.min(belowY,safe.bottom-height-gap));
                    }
                }
            }
            positioned=true;placedSafe.set(safe);
        }
        if(lp.width!=width||lp.height!=ViewGroup.LayoutParams.WRAP_CONTENT||lp.leftMargin!=x||lp.topMargin!=y){
            lp.width=width;lp.height=ViewGroup.LayoutParams.WRAP_CONTENT;lp.leftMargin=x;lp.topMargin=y;panel.setLayoutParams(lp);
        }
    }
    void dismiss(){
        if(!showing)return;showing=false;exiting=true;
        overlay.animate().cancel();panel.animate().cancel();
        overlay.setClickable(false);panel.setClickable(false);
        restoreHostState();
        if(!overlay.isAttachedToWindow()){finishExit();return;}
        overlay.animate().alpha(0f).setDuration(115).setInterpolator(new DecelerateInterpolator()).withEndAction(this::finishExit).start();
        panel.animate().scaleX(.98f).scaleY(.98f).translationY(WorkbenchUi.dp(panel.getContext(),4)).setDuration(115).setInterpolator(new DecelerateInterpolator()).start();
    }
    private void restoreHostState(){
        for(int i=0;i<hidden.size();i++)hidden.get(i).setImportantForAccessibility(accessibility.get(i));
        hidden.clear();accessibility.clear();
        if(previousFocus!=null&&previousFocus.isAttachedToWindow())previousFocus.requestFocus();
    }
    private void finishExit(){
        if(!exiting)return;exiting=false;positioned=false;placedSafe.setEmpty();
        setPreviewPeek(false);
        overlay.animate().cancel();panel.animate().cancel();
        host.removeView(overlay);overlay.removeView(panel);
        overlay.setClickable(true);panel.setClickable(true);
    }
}
