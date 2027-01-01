package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Insets;
import android.graphics.Rect;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** One edge-to-edge background; only the live scene is inset around visible system controls. */
final class InsetBackdropHost extends FrameLayout {
    final StageScene scene;
    private boolean fullscreen,oneStep,avoidIme,externalDisplay,insetsApplied,marginLayoutPending;
    private boolean underGestureBar;
    private Runnable onSceneLayoutSettled;
    private Insets normalBars, normalCutout;
    interface NormalInsetsListener {
        void onChanged(boolean localCutoutTopChanged);
    }
    private NormalInsetsListener onNormalInsetsChanged;

    void setOnNormalInsetsChanged(NormalInsetsListener listener){onNormalInsetsChanged=listener;}

    InsetBackdropHost(Context context){
        super(context);scene=new StageScene(context);
        addView(scene,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        applyCurrentWindowMetricsInsets();
        setOnApplyWindowInsetsListener((view,insets)->{
            WindowInsets effective=android.os.Build.VERSION.SDK_INT<android.os.Build.VERSION_CODES.R&&getRootWindowInsets()!=null
                    ?getRootWindowInsets():insets;
            // Fullscreen keeps zero margins, so a new safe area need not generate a layout.
            Insets bars=WindowCompat.systemBarsAndCutoutInsetsIgnoringVisibility(effective);
            Insets cutout=WindowCompat.displayCutoutInsetsIgnoringVisibility(effective);
            if(!bars.equals(normalBars)||!cutout.equals(normalCutout)){
                int oldTop=localCutoutTop();
                normalBars=bars;
                normalCutout=cutout;
                if(onNormalInsetsChanged!=null)onNormalInsetsChanged.onChanged(oldTop!=localCutoutTop());
            }
            positionScene(effective);
            return insets;
        });
    }

    Insets safeInsets(WindowInsets insets, int width, int height, float density) {
        return safeInsets(insets, width, height, density, WindowCompat.systemBarsAndCutoutInsetsIgnoringVisibility(insets));
    }

    private Insets safeInsets(WindowInsets insets, int width, int height, float density, Insets safe) {
        Insets cutout = WindowCompat.displayCutoutInsetsIgnoringVisibility(insets);
        int top = StageLayout.sceneTopInset(width, height, density, safe.top, cutout.top);
        if (StageLayout.extendOneStepEdges(oneStep, width, height, density)) {
            Insets buttons = WindowCompat.tappableInsets(insets);
            boolean gesture = StageLayout.oneStepGestureBar(safe.bottom, cutout.bottom,
                    buttons.left, buttons.right, buttons.bottom);
            return Insets.of(StageLayout.oneStepSideInset(safe.left, cutout.left, buttons.left), top,
                    StageLayout.oneStepSideInset(safe.right, cutout.right, buttons.right),
                    gesture ? cutout.bottom : safe.bottom);
        }
        return top == safe.top ? safe : Insets.of(safe.left, top, safe.right, safe.bottom);
    }

    void setOnSceneLayoutSettled(Runnable listener){onSceneLayoutSettled=listener;}

    int localCutoutTop(){return externalDisplay||normalCutout==null?0:normalCutout.top;}

    boolean underGestureBar(){return !externalDisplay&&underGestureBar;}

    boolean isMarginLayoutPending(){return marginLayoutPending;}

    boolean isSceneReady(){
        if(externalDisplay)return scene.getWidth()>0&&scene.getHeight()>0&&!marginLayoutPending;
        return StageReenterPolicy.isSceneReadyForConnect(
                scene.getWidth(),scene.getHeight(),fullscreen,insetsApplied,marginLayoutPending);
    }

    void avoidIme(){avoidIme=true;requestApplyInsets();}

    void setExternalDisplay(boolean external){
        externalDisplay=external;
        if(external){
            LayoutParams layout=(LayoutParams)scene.getLayoutParams();
            if(layout.leftMargin!=0||layout.topMargin!=0||layout.rightMargin!=0||layout.bottomMargin!=0){
                layout.setMargins(0,0,0,0);
                marginLayoutPending=true;
                scene.setLayoutParams(layout);
            }
            return;
        }
        WindowInsets insets=getRootWindowInsets();
        if(insets==null)insets=currentWindowMetricsInsets();
        if(insets!=null)positionScene(insets);
        requestApplyInsets();
    }

    void setPresentation(boolean value,boolean oneStep){
        this.oneStep=oneStep;
        fullscreen=value;
        if(externalDisplay)return;
        if(value&&!avoidIme){
            positionScene(null);
        }else{
            WindowInsets insets=getRootWindowInsets();
            if(insets==null)insets=currentWindowMetricsInsets();
            if(insets!=null)positionScene(insets);
        }
        requestApplyInsets();
    }

    private WindowInsets currentWindowMetricsInsets(){
        return WindowCompat.currentWindowInsets(getContext(),this);
    }

    private void applyCurrentWindowMetricsInsets(){
        WindowInsets insets=currentWindowMetricsInsets();
        if(insets!=null)positionScene(insets);
    }

    private void positionScene(WindowInsets insets){
        underGestureBar=false;
        Insets safe;
        if(fullscreen||externalDisplay){
            safe=Insets.NONE;
        }else{
            if(insets==null)return;
            Rect bounds=WindowCompat.currentWindowBounds(getContext());
            int w=bounds.width()>0?bounds.width():getWidth();
            int h=bounds.height()>0?bounds.height():getHeight();
            Insets bars=WindowCompat.systemBarsAndCutoutInsetsIgnoringVisibility(insets);
            safe=safeInsets(insets,w,h,getResources().getDisplayMetrics().density,bars);
            underGestureBar=safe.bottom<bars.bottom;
        }
        if(avoidIme&&insets!=null)safe=Insets.max(safe,WindowCompat.imeInsets(insets));
        insetsApplied=true;
        LayoutParams layout=(LayoutParams)scene.getLayoutParams();
        if(layout.leftMargin==safe.left&&layout.topMargin==safe.top&&layout.rightMargin==safe.right&&layout.bottomMargin==safe.bottom)return;
        layout.setMargins(safe.left,safe.top,safe.right,safe.bottom);
        marginLayoutPending=true;
        scene.setLayoutParams(layout);
    }

    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        if(marginLayoutPending){
            marginLayoutPending=false;
            Runnable listener=onSceneLayoutSettled;
            if(listener!=null)post(listener);
        }
    }
}
