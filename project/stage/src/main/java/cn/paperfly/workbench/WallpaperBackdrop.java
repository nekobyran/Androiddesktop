package cn.paperfly.workbench;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import java.util.function.Consumer;

/** System-composited home wallpaper, without wallpaper file access or a shell theme API. */
final class WallpaperBackdrop implements AutoCloseable {
    static final int LIGHT_SCRIM=0x75202b3b, HEAVY_SCRIM=0xc0202b3b, LEGACY_SCRIM=0xb0202b3b;
    static final int SUBTLE_SCRIM=0x26202b3b;
    private Window window;
    private WindowManager manager;
    private Consumer<Boolean> listener;
    static int blurBehindRadius(float density,boolean picker){
        return picker?Math.min(150,Math.round(60*density)):0;
    }
    static boolean darkStatusIcons(int scrim,boolean lightWallpaper){
        // A heavy scrim darkens even a white system wallpaper.
        return (scrim==LIGHT_SCRIM||scrim==SUBTLE_SCRIM)&&lightWallpaper;
    }
    static boolean protectStatusIcons(int scrim,boolean lightWallpaper){
        // A dark wallpaper hint describes the whole image. Its top strip can still be white.
        return !lightWallpaper&&(scrim==SUBTLE_SCRIM||scrim==LIGHT_SCRIM);
    }
    void applyWorkspace(Window target,WindowManager wm,View scene,boolean lightWallpaper,boolean lighter){
        apply(target,wm,scene,false,lightWallpaper,lighter);
    }
    void apply(Window target,WindowManager wm,View scene,boolean picker){
        apply(target,wm,scene,picker,false,false);
    }
    private void apply(Window target,WindowManager wm,View scene,boolean picker,boolean lightWallpaper,boolean lighter){
        close();window=target;manager=wm;
        target.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        target.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        target.getDecorView().setBackgroundColor(Color.TRANSPARENT);
        if(lighter&&!picker){
            // Preserve a light text scrim. This fixed choice needs no blur listener.
            applyScrim(target,scene,SUBTLE_SCRIM,lightWallpaper);
            return;
        }
        if(Build.VERSION.SDK_INT>=31){
            int radius=blurBehindRadius(scene.getResources().getDisplayMetrics().density,picker);
            if(radius>0)target.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            WindowManager.LayoutParams attrs=target.getAttributes();attrs.setBlurBehindRadius(radius);target.setAttributes(attrs);
            listener=new Consumer<Boolean>(){
                @Override public void accept(Boolean enabled){
                    if(listener!=this)return; // A callback may already be queued when the background changes.
                    if(picker)scene.setBackgroundColor(enabled?0xc4101928:0xed101928);
                    else applyScrim(target,scene,enabled?LIGHT_SCRIM:HEAVY_SCRIM,lightWallpaper);
                }
            };
            manager.addCrossWindowBlurEnabledListener(listener);
        }else if(picker)scene.setBackgroundColor(0xed101928);
        else applyScrim(target,scene,LEGACY_SCRIM,lightWallpaper);
    }
    private static void applyScrim(Window target,View scene,int scrim,boolean lightWallpaper){
        scene.setBackgroundColor(scrim);
        target.setStatusBarContrastEnforced(protectStatusIcons(scrim,lightWallpaper));
        WindowCompat.setLightStatusBar(target,darkStatusIcons(scrim,lightWallpaper));
    }
    @Override public void close(){
        Consumer<Boolean> previous=listener;
        listener=null;
        if(Build.VERSION.SDK_INT>=31&&manager!=null&&previous!=null)manager.removeCrossWindowBlurEnabledListener(previous);
        if(window!=null){
            window.setStatusBarContrastEnforced(false);
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER|WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            if(Build.VERSION.SDK_INT>=31){WindowManager.LayoutParams attrs=window.getAttributes();attrs.setBlurBehindRadius(0);window.setAttributes(attrs);}
        }
        window=null;manager=null;
    }
}
