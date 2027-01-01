package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Static app identity while waiting; a single fade reveals the real Surface's first frame. */
final class StageLoadingView extends View {
    private static final Typeface MEDIUM=Typeface.create("sans-serif-medium",Typeface.NORMAL);
    private static final Typeface REGULAR=Typeface.create("sans-serif",Typeface.NORMAL);
    private final android.text.TextPaint paint=new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint plateFillPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint plateRimPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private ColdCardFrames.Frame preview;
    boolean hasPreview(){return preview!=null;}
    void preview(ColdCardFrames.Frame frame){
        if(preview==frame)return;
        preview=frame;
        invalidate();
    }
    private String name;
    private String status;
    private String title="";
    private Drawable icon;
    private final android.graphics.Rect iconBounds=new android.graphics.Rect();
    private final android.graphics.RectF plateRect=new android.graphics.RectF();
    private Shader background;
    private boolean revealing;
    private boolean deferred;
    private float drawnScaleX=1f,drawnScaleY=1f;
    private int generation;

    private boolean lightSplit;

    StageLoadingView(Context context,String name,boolean split){
        super(context);
        this.name=name;
        plateFillPaint.setColor(0x14ffffff);
        plateRimPaint.setStyle(Paint.Style.STROKE);
        plateRimPaint.setColor(0x22ffffff);
        setSplitStyle(split);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        showStatus("正在打开");
    }
    void setSplitStyle(boolean split){
        boolean light=split&&(getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)!=android.content.res.Configuration.UI_MODE_NIGHT_YES;
        if(light==lightSplit)return;
        lightSplit=light;
        if(getWidth()>0&&getHeight()>0)updateBackground(getWidth(),getHeight());
        invalidate();
    }
    void icon(Drawable drawable){
        Drawable.ConstantState state=drawable.getConstantState();
        icon=state==null?drawable:state.newDrawable(getResources()).mutate();invalidate();
    }
    void name(String value){name=value;fitTitle(getWidth(),getHeight());setContentDescription(name+"，"+status);invalidate();}
    void showStatus(String value){
        if(getVisibility()==VISIBLE&&!revealing&&getAlpha()==1f&&java.util.Objects.equals(status,value))return;
        generation++;animate().cancel();revealing=false;status=value;
        boolean thumbnail=RailLazyLoadPolicy.DEFERRED_STATUS.equals(value);
        if(deferred!=thumbnail){
            deferred=thumbnail;
            fitTitle(getWidth(),getHeight());
        }
        setContentDescription(name+"，"+value);
        setAlpha(1f);setVisibility(VISIBLE);invalidate();
    }
    void revealImmediately(){
        generation++;animate().cancel();revealing=false;
        setVisibility(GONE);preview=null;
    }
    void reveal(){reveal(null);}
    void reveal(Runnable onHidden){
        if(getVisibility()!=VISIBLE||revealing)return;
        revealing=true;int expected=++generation;
        // The window owns first-frame readiness, including cross-orientation restores.
        animate().alpha(0f).setDuration(hasPreview()?100:200).setInterpolator(new DecelerateInterpolator())
                .withEndAction(()->{if(generation==expected){setVisibility(GONE);preview=null;revealing=false;if(onHidden!=null)onHidden.run();}}).start();
    }
    private void updateBackground(int w,int h){
        background=lightSplit?null:new LinearGradient(0,0,w,h,0xff1e2127,0xff131519,Shader.TileMode.CLAMP);
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
        updateBackground(w,h);
        fitTitle(w,h);
    }
    private void fitTitle(int w,int h){
        if(w<=0||h<=0)return;
        paint.setTypeface(MEDIUM);paint.setTextSize((deferred?46:24)*Math.min(w,h)/640f);
        title=android.text.TextUtils.ellipsize(name,paint,w*.8f,android.text.TextUtils.TruncateAt.END).toString();
    }
    void syncHostScale(float x,float y){
        // Changing a parent's transform does not invalidate the child's display list.
        if(StagePresentation.loadingAspectChanged(drawnScaleX,drawnScaleY,x,y))invalidate();
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);paint.setColor(0xfff5f6f8);paint.setShader(background);canvas.drawRect(0,0,getWidth(),getHeight(),paint);paint.setShader(null);
        float unit=Math.min(getWidth(),getHeight())/640f,cx=getWidth()/2f,cy=getHeight()/2f;
        if(preview!=null){
            android.graphics.Rect src=preview.source();
            // The old rail canvas can remain landscape until launch commits its new size.
            // Fit in screen pixels, then map back to this view's coordinates.
            float sx=1f,sy=1f;
            if(getParent() instanceof View parent){
                sx=Math.max(.001f,Math.abs(parent.getScaleX()));
                sy=Math.max(.001f,Math.abs(parent.getScaleY()));
            }
            drawnScaleX=sx;drawnScaleY=sy;
            float scale=Math.min(getWidth()*sx/src.width(),getHeight()*sy/src.height());
            float dx=src.width()*scale/(2*sx),dy=src.height()*scale/(2*sy);
            plateRect.set(cx-dx,cy-dy,cx+dx,cy+dy);
            paint.setFilterBitmap(true);
            canvas.drawBitmap(preview.bitmap(),src,plateRect,paint);
            return;
        }
        // During monitor handoff the host can already be portrait while the retained
        // app buffer is still landscape. Counter the unequal scale on the badge only.
        int checkpoint=canvas.save();
        if(getParent() instanceof View parent){
            float sx=Math.abs(parent.getScaleX()),sy=Math.abs(parent.getScaleY());
            drawnScaleX=sx;drawnScaleY=sy;
            if(sx>0f&&sy>0f&&sx!=sy){
                float uniform=Math.min(sx,sy);
                canvas.scale(uniform/sx,uniform/sy,cx,cy);
            }
        }
        // Cold side cards have no frame yet. Size their hint for a thumbnail, not a
        // full application canvas. Keep the normal launch cover and its fade unchanged.
        float size=(deferred?146:88)*unit,top=cy-(deferred?166:96)*unit;
        if(!lightSplit){
            float pad=16*unit;
            plateRect.set(cx-size/2f-pad,top-pad,cx+size/2f+pad,top+size+pad);
            float plateRadius=28*unit;
            plateRimPaint.setStrokeWidth(Math.max(1f,1.2f*unit));
            canvas.drawRoundRect(plateRect,plateRadius,plateRadius,plateFillPaint);
            canvas.drawRoundRect(plateRect,plateRadius,plateRadius,plateRimPaint);
        }
        if(icon!=null){
            // Drawables without ConstantState may also be used by the rail badge.
            icon.copyBounds(iconBounds);
            icon.setBounds(Math.round(cx-size/2),Math.round(top),Math.round(cx+size/2),Math.round(top+size));
            icon.draw(canvas);icon.setBounds(iconBounds);
        }
        else{paint.setColor(0xff52656b);canvas.drawRoundRect(cx-size/2,top,cx+size/2,top+size,22*unit,22*unit,paint);}
        paint.setTextAlign(Paint.Align.CENTER);paint.setTypeface(MEDIUM);
        paint.setTextSize((deferred?46:24)*unit);paint.setColor(lightSplit?0xff414651:0xfff0f4f4);
        canvas.drawText(title,cx,cy+(deferred?62:lightSplit?37:44)*unit,paint);
        paint.setTypeface(REGULAR);paint.setTextSize((deferred?42:16)*unit);
        paint.setColor(lightSplit?0xff636978:deferred?0xff9fefd8:0xffbbcbd0);
        canvas.drawText(status,cx,cy+(deferred?133:lightSplit?70:77)*unit,paint);
        canvas.restoreToCount(checkpoint);
    }
    @Override protected void onDetachedFromWindow(){generation++;animate().cancel();revealing=false;super.onDetachedFromWindow();}
}
