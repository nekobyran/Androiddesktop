package cn.paperfly.workbench;

import android.app.Activity;
import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.view.View;
import android.view.WindowInsetsController;
import android.widget.Toast;
import cn.paperfly.workbench.model.WorkspaceStyle;
import java.util.concurrent.*;

/** Image decoding stays off the UI/input queue; stale requests cannot replace a newer background. */
final class WorkspaceBackground implements AutoCloseable {
    private static final float LIGHT_STATUS_BAR_THRESHOLD = 0.62f;
    private final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private int generation;
    private boolean applied,lastWallpaper,lastLighter;
    private String lastUri="";
    private int lastStart,lastMiddle,lastEnd;
    private final WallpaperBackdrop wallpaper=new WallpaperBackdrop();
    void apply(Activity activity,View scene,WorkspaceStyle style,boolean lighter){
        if(applied&&lastWallpaper==style.wallpaperBackground&&(!lastWallpaper||lastLighter==lighter)&&lastUri.equals(style.backgroundUri)
                &&lastStart==style.backgroundStart&&lastMiddle==style.backgroundMiddle&&lastEnd==style.backgroundEnd){
            return;
        }
        applied=true;lastLighter=lighter;lastWallpaper=style.wallpaperBackground;lastUri=style.backgroundUri;
        lastStart=style.backgroundStart;lastMiddle=style.backgroundMiddle;lastEnd=style.backgroundEnd;
        wallpaper.close();
        int request=++generation;
        int[] colors=style.backgroundColors();
        scene.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors));
        if(style.wallpaperBackground){
            wallpaper.applyWorkspace(activity.getWindow(),activity.getWindowManager(),scene,isSystemWallpaperLight(activity),lighter);
            return;
        }
        activity.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        applyStatusBarAppearance(activity,isGradientLight(colors));
        if(style.backgroundUri.isEmpty())return;
        decoder.execute(()->{try{
            Bitmap bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(activity.getContentResolver(),Uri.parse(style.backgroundUri)),(d,info,source)->{
                int w=info.getSize().getWidth(),h=info.getSize().getHeight();float factor=Math.min(1f,2048f/Math.max(w,h));
                d.setTargetSize(Math.max(1,Math.round(w*factor)),Math.max(1,Math.round(h*factor)));d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
            boolean lightTop=isTopStripLight(bitmap);
            main.post(()->{if(request!=generation||activity.isDestroyed()){bitmap.recycle();return;}
                applyStatusBarAppearance(activity,lightTop);
                scene.setBackground(new Drawable(){final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
                    public void draw(Canvas canvas){android.graphics.Rect b=getBounds();float scale=Math.max(b.width()/(float)bitmap.getWidth(),b.height()/(float)bitmap.getHeight());
                        float w=bitmap.getWidth()*scale,h=bitmap.getHeight()*scale;canvas.drawBitmap(bitmap,null,new RectF(b.centerX()-w/2,b.centerY()-h/2,b.centerX()+w/2,b.centerY()+h/2),paint);}
                    public void setAlpha(int alpha){paint.setAlpha(alpha);}public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}
                    public int getOpacity(){return PixelFormat.OPAQUE;}
                });});
        }catch(Exception error){main.post(()->{if(request==generation&&!activity.isDestroyed())Toast.makeText(activity,"背景图片无法读取，请重新选择",Toast.LENGTH_LONG).show();});}});
    }
    private static void applyStatusBarAppearance(Activity activity,boolean lightBackground){
        WindowCompat.setLightStatusBar(activity.getWindow(),lightBackground);
    }
    private static boolean isSystemWallpaperLight(Activity activity){
        // Older releases always use the heavy wallpaper scrim.
        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.S)return false;
        try{
            WallpaperColors colors=WallpaperManager.getInstance(activity).getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
            return colors!=null&&(colors.getColorHints()&WallpaperColors.HINT_SUPPORTS_DARK_TEXT)!=0;
        }catch(Exception ignored){return false;}
    }
    private static boolean isGradientLight(int[] colors){
        if(colors==null||colors.length==0)return false;
        float sum=0f;
        int count=Math.min(colors.length,2);
        for(int i=0;i<count;i++)sum+=luminance(colors[i]);
        return (sum/count)>LIGHT_STATUS_BAR_THRESHOLD;
    }
    private static boolean isTopStripLight(Bitmap bitmap){
        int w=bitmap.getWidth(),h=bitmap.getHeight();
        if(w<=0||h<=0)return false;
        int stripH=Math.max(1,h/10);
        int stepX=Math.max(1,w/16),stepY=Math.max(1,stripH/4);
        float sum=0f;int samples=0;
        for(int y=0;y<stripH;y+=stepY){
            for(int x=0;x<w;x+=stepX){
                sum+=luminance(bitmap.getPixel(x,y));
                samples++;
            }
        }
        return samples>0&&(sum/samples)>LIGHT_STATUS_BAR_THRESHOLD;
    }
    private static float luminance(int color){
        return (0.299f*Color.red(color)+0.587f*Color.green(color)+0.114f*Color.blue(color))/255f;
    }
    public void close(){generation++;applied=false;wallpaper.close();decoder.shutdown();}
}
