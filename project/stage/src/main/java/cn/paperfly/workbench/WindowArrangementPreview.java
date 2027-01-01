package cn.paperfly.workbench;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

final class WindowArrangementPreview extends Drawable {
    private final boolean freeform;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pane=new RectF();
    WindowArrangementPreview(boolean freeform){this.freeform=freeform;}
    @Override public void draw(Canvas canvas){
        Rect bounds=getBounds();if(bounds.isEmpty())return;
        float unit=Math.min(bounds.width()/120f,bounds.height()/68f);
        int save=canvas.save();canvas.translate(bounds.exactCenterX()-60*unit,bounds.exactCenterY()-34*unit);canvas.scale(unit,unit);
        if(freeform){
            pane(canvas,42,4,112,48,0xff35404c);pane(canvas,23,13,96,59,0xff43505e);pane(canvas,4,25,78,66,0xff566575);
        }else{
            pane(canvas,4,5,56,63,0xff43505e);pane(canvas,64,5,116,63,0xff566575);
        }
        canvas.restoreToCount(save);
    }
    private void pane(Canvas canvas,float left,float top,float right,float bottom,int color){
        pane.set(left,top,right,bottom);paint.setStyle(Paint.Style.FILL);paint.setColor(color);canvas.drawRoundRect(pane,6,6,paint);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.2f);paint.setColor(0xa8ffffff);canvas.drawRoundRect(pane,6,6,paint);
    }
    @Override public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
    @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
