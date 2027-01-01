package cn.paperfly.workbench;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** A shared 24-unit grid with refined optical stroke weight and distinct product icons. */
final class WorkbenchIcon extends Drawable {
    enum Kind { TAP, BACK, MORE, CLOSE, FULLSCREEN, DOCK_APPS, APPS, COLLECTION, APPEARANCE, SPLIT, SPLIT_HORIZONTAL, MEMORY,
        REMOVE, EXIT, PLUS, CHECK, NEXT, SAVE, RENAME, SHORTCUT, TRASH, IMAGE, MENU, SWITCH_MODE, MULTITASK, LAYOUT_GRID,
        FREEFORM_WINDOWS, OPEN_CANVAS, ONE_STEP, SPATIAL_CANVAS, PC_DESKTOP, CLIPBOARD, CROP_CAPTURE, SHARE, PIN, PASTE, SWAP_SIDE, COLLAPSE,
        FOLDER, SEARCH, SORT, CHEVRON_DOWN, LIVE, DOCK, KEYBOARD, RESIZE, SCREEN_ON, SIDEBAR, PHYSICAL_SCREEN,
        RAIL_TOP, RAIL_BOTTOM, RAIL_LEFT, RAIL_RIGHT, RAIL_HIDE, RAIL_TILTED, RAIL_FLAT, DISPLAY, SLIDERS, CORNER_EXPAND, ENLARGE, STAR, STAR_FILLED, LOCK, UNLOCK, RESET, LOCATION, CHEVRON_UP, BELL, REFRESH, BLUETOOTH, VOLUME, VOLUME_MUTE, CAMERA }
    private static final float[] EXPAND_ARROWS = {
        13.5f,10.5f,17,7,  13.5f,7,17,7,  17,7,17,10.5f,
        10.5f,13.5f,7,17,  7,13.5f,7,17,  7,17,10.5f,17
    };
    private final Kind kind;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    WorkbenchIcon(Kind kind,int color){this.kind=kind;paint.setColor(color);paint.setStrokeWidth(1.75f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);}
    @Override public void draw(Canvas canvas){
        int save=canvas.save();float size=Math.min(getBounds().width(),getBounds().height());
        canvas.translate(getBounds().exactCenterX()-size/2,getBounds().exactCenterY()-size/2);canvas.scale(size/24,size/24);paint.setStyle(Paint.Style.STROKE);
        switch(kind){
            case UNLOCK:
                canvas.drawArc(7,3,17,13,180,155,false,paint);
                canvas.drawLine(7,8,7,10,paint);
                canvas.drawRoundRect(4,10,20,21,3,3,paint);
                canvas.drawLine(12,14,12,17,paint);
                break;
            case LOCK:
                canvas.drawRoundRect(7,3,17,16,5,5,paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(3.5f,10,20.5f,22,3,3,paint);
                break;
            case RESET:
                canvas.drawArc(3,3,21,21,205,315,false,paint);
                line(canvas,3.5f,3.5f,3.5f,9,9,9);
                break;
            case LOCATION:
                path.rewind();
                path.moveTo(12,22);
                path.cubicTo(9,19,4,14,4,10);
                path.arcTo(4,2,20,18,180,180,false);
                path.cubicTo(20,14,15,19,12,22);
                canvas.drawPath(path,paint);
                canvas.drawCircle(12,10,2.8f,paint);
                break;
            case TAP:
                canvas.drawCircle(12,12,8.5f,paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12,12,3.5f,paint);
                break;
            case BACK: line(canvas,14.5f,6.5f,9,12,14.5f,17.5f);break;
            case NEXT: line(canvas,9.5f,6.5f,15,12,9.5f,17.5f);break;
            case REFRESH:
                canvas.drawArc(4,4,20,20,22,300,false,paint);
                line(canvas,18.5f,2.8f,18.5f,7.2f,14.1f,7.2f);
                break;
            case MORE: paint.setStyle(Paint.Style.FILL);for(int x=6;x<=18;x+=6)canvas.drawCircle(x,12,1.6f,paint);break;
            case MENU: canvas.drawLine(4,7,20,7,paint);canvas.drawLine(4,12,16.5f,12,paint);canvas.drawLine(4,17,20,17,paint);break;
            case BELL:
                path.rewind();
                path.moveTo(4,17);
                path.cubicTo(5.5f,15,6,14,6,10);
                path.cubicTo(6,1.5f,18,1.5f,18,10);
                path.cubicTo(18,14,18.5f,15,20,17);
                path.close();
                canvas.drawPath(path,paint);
                canvas.drawLine(12,2.5f,12,3.5f,paint);
                canvas.drawArc(9.5f,16,14.5f,21,35,110,false,paint);
                break;
            case SWITCH_MODE: line(canvas,4.5f,8.5f,19.5f,8.5f,15.5f,4.5f);line(canvas,19.5f,15.5f,4.5f,15.5f,8.5f,19.5f);break;
            case MULTITASK:
                canvas.drawRoundRect(3.5f,4.5f,11.2f,19.5f,2.2f,2.2f,paint);
                canvas.drawRoundRect(13.8f,4.5f,20.5f,10.8f,2.0f,2.0f,paint);
                canvas.drawRoundRect(13.8f,13.2f,20.5f,19.5f,2.0f,2.0f,paint);
                break;
            case LAYOUT_GRID:
                canvas.drawRoundRect(3.5f,4.5f,20.5f,19.5f,2.6f,2.6f,paint);
                canvas.drawLine(3.5f,11.8f,20.5f,11.8f,paint);
                canvas.drawLine(9.5f,4.5f,9.5f,11.8f,paint);
                canvas.drawLine(14.8f,4.5f,14.8f,11.8f,paint);
                break;
            case FREEFORM_WINDOWS:
                canvas.drawRoundRect(2.5f,4.5f,8.2f,19.5f,1.8f,1.8f,paint);
                canvas.drawRoundRect(10.0f,4.5f,16.8f,19.5f,1.8f,1.8f,paint);
                line(canvas,21.5f,5.2f,18.6f,5.2f,18.6f,18.8f,21.5f,18.8f);
                break;
            case OPEN_CANVAS:
                canvas.drawRoundRect(6.5f,4.5f,17.5f,19.5f,2.4f,2.4f,paint);
                line(canvas,3.2f,6.5f,4.5f,6.5f,4.5f,17.5f,3.2f,17.5f);
                line(canvas,20.8f,6.5f,19.5f,6.5f,19.5f,17.5f,20.8f,17.5f);
                break;
            case PC_DESKTOP:
                path.rewind();
                path.moveTo(8,15);
                path.lineTo(5,15);
                path.quadTo(3,15,3,13);
                path.lineTo(3,6);
                path.quadTo(3,4,5,4);
                path.lineTo(14,4);
                path.quadTo(16,4,16,6);
                path.lineTo(16,9);
                canvas.drawPath(path,paint);
                canvas.drawRoundRect(8,9,21,20,2,2,paint);
                canvas.drawLine(8,12.5f,21,12.5f,paint);
                break;
            case SPATIAL_CANVAS:
                canvas.drawCircle(5, 13, 2.5f, paint);
                canvas.drawCircle(14, 5, 2.5f, paint);
                canvas.drawCircle(18, 18, 3, paint);
                line(canvas, 7, 11.3f, 12, 6.7f);
                line(canvas, 14.8f, 7.4f, 17, 15);
                line(canvas, 7.5f, 14, 15.2f, 17);
                break;
            case ONE_STEP:
                canvas.drawRoundRect(3.5f,4.0f,20.5f,20.0f,2.5f,2.5f,paint);
                canvas.drawLine(3.5f,9.0f,20.5f,9.0f,paint);
                canvas.drawLine(9.0f,4.0f,9.0f,20.0f,paint);
                line(canvas,12.2f,16.5f,17.2f,11.8f);
                line(canvas,14.2f,11.8f,17.2f,11.8f,17.2f,14.8f);
                break;
            case CLIPBOARD:
                canvas.drawRoundRect(5.5f,5.5f,18.5f,20.5f,2.2f,2.2f,paint);
                canvas.drawRoundRect(9.0f,3.2f,15.0f,6.8f,1.4f,1.4f,paint);
                canvas.drawLine(8.8f,11.5f,15.2f,11.5f,paint);
                canvas.drawLine(8.8f,15.2f,13.5f,15.2f,paint);
                break;
            case CROP_CAPTURE:
                line(canvas,4.5f,8.5f,4.5f,4.5f,8.5f,4.5f);
                line(canvas,15.5f,4.5f,19.5f,4.5f,19.5f,8.5f);
                line(canvas,4.5f,15.5f,4.5f,19.5f,8.5f,19.5f);
                line(canvas,15.5f,19.5f,19.5f,19.5f,19.5f,15.5f);
                canvas.drawRect(8.5f,8.5f,15.5f,15.5f,paint);
                break;
            case SHARE:
                line(canvas,12f,14.5f,12f,4.5f);
                line(canvas,8.2f,8.2f,12f,4.5f,15.8f,8.2f);
                line(canvas,5.5f,12.5f,5.5f,19.2f,18.5f,19.2f,18.5f,12.5f);
                break;
            case PIN:
                canvas.drawLine(14.5f,4.5f,19.5f,9.5f,paint);
                path.rewind();
                path.moveTo(15.2f,5.2f);
                path.lineTo(10.2f,10.2f);
                path.lineTo(7.5f,10.2f);
                path.lineTo(13.8f,16.5f);
                path.lineTo(13.8f,13.8f);
                path.lineTo(18.8f,8.8f);
                canvas.drawPath(path,paint);
                canvas.drawLine(10.5f,13.5f,5.0f,19.0f,paint);
                break;
            case PASTE:
                canvas.drawRoundRect(4.5f,4.5f,14.5f,16.5f,2f,2f,paint);
                canvas.drawRoundRect(9.5f,8.5f,19.5f,20.0f,2f,2f,paint);
                break;
            case SWAP_SIDE:
                canvas.drawRoundRect(3.5f,5.0f,8.5f,19.0f,1.8f,1.8f,paint);
                canvas.drawRoundRect(15.5f,5.0f,20.5f,19.0f,1.8f,1.8f,paint);
                line(canvas,10.2f,9.8f,13.8f,9.8f);
                line(canvas,12.2f,8.0f,13.8f,9.8f,12.2f,11.6f);
                line(canvas,13.8f,14.2f,10.2f,14.2f);
                line(canvas,11.8f,12.4f,10.2f,14.2f,11.8f,16.0f);
                break;
            case COLLAPSE:
                line(canvas,6.5f,14.5f,12f,9.0f,17.5f,14.5f);
                break;
            case CLOSE: canvas.drawLine(6.5f,6.5f,17.5f,17.5f,paint);canvas.drawLine(17.5f,6.5f,6.5f,17.5f,paint);break;
            case FULLSCREEN: line(canvas,8.5f,4,4.5f,4,4.5f,8.5f);line(canvas,15.5f,4,19.5f,4,19.5f,8.5f);line(canvas,4.5f,15.5f,4.5f,19.5f,8.5f,19.5f);line(canvas,15.5f,19.5f,19.5f,19.5f,19.5f,15.5f);break;
            case APPS: for(float x=4.5f;x<=14;x+=9)for(float y=4.5f;y<=14;y+=9)canvas.drawRoundRect(x,y,x+6,y+6,1.8f,1.8f,paint);break;
            case LIVE: line(canvas,13,3.5f,5.5f,13,12,13,11,20.5f,18.5f,11,12,11,13,3.5f);break;
            case SCREEN_ON:
                canvas.drawCircle(12,12,4f,paint);
                canvas.drawLine(12,3.2f,12,5.6f,paint);canvas.drawLine(12,18.4f,12,20.8f,paint);
                canvas.drawLine(3.2f,12,5.6f,12,paint);canvas.drawLine(18.4f,12,20.8f,12,paint);
                canvas.drawLine(5.8f,5.8f,7.5f,7.5f,paint);canvas.drawLine(16.5f,16.5f,18.2f,18.2f,paint);
                canvas.drawLine(18.2f,5.8f,16.5f,7.5f,paint);canvas.drawLine(7.5f,16.5f,5.8f,18.2f,paint);
                break;
            case DOCK_APPS:
                paint.setStyle(Paint.Style.FILL);
                for (int i=0;i<3;i++) {
                    float left=2.1f+7.3f*i;
                    canvas.drawRoundRect(left,6.6f,left+5.2f,12.1f,1.55f,1.55f,paint);
                }
                canvas.drawRoundRect(2.3f,15.85f,21.7f,17.95f,1,1,paint);
                break;
            case DOCK:
                canvas.drawRoundRect(3.5f,14,20.5f,20,3,3,paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(8,17,1.2f,paint);canvas.drawCircle(12,17,1.2f,paint);canvas.drawCircle(16,17,1.2f,paint);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawRoundRect(5.5f,4.5f,18.5f,11,2,2,paint);
                break;
            case KEYBOARD:
                canvas.drawRoundRect(3,6,21,18,2.8f,2.8f,paint);
                canvas.drawLine(7.5f,14.5f,16.5f,14.5f,paint);
                paint.setStyle(Paint.Style.FILL);
                for(float x=7;x<=17;x+=3.3f)canvas.drawCircle(x,10.2f,1.05f,paint);
                break;
            case RESIZE:
                line(canvas,19,11,19,19,11,19);
                canvas.drawLine(18.5f,18.5f,12,12,paint);
                break;
            case SIDEBAR:
                canvas.drawRoundRect(3.5f,4.5f,20.5f,19.5f,2.5f,2.5f,paint);
                canvas.drawLine(9f,4.5f,9f,19.5f,paint);
                break;
            case RAIL_BOTTOM:
                canvas.scale(1f,-1f,12f,12f);
                // fall through
            case RAIL_TOP:
                canvas.drawRoundRect(3.5f,4.5f,20.5f,19.5f,2.6f,2.6f,paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(5.8f,6.6f,18.2f,9.4f,1.2f,1.2f,paint);
                break;
            case RAIL_LEFT:
                canvas.drawRoundRect(3.5f,4.5f,20.5f,19.5f,2.6f,2.6f,paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(5.8f,6.8f,9.0f,17.2f,1.2f,1.2f,paint);
                break;
            case RAIL_RIGHT:
                canvas.drawRoundRect(3.5f,4.5f,20.5f,19.5f,2.6f,2.6f,paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(15.0f,6.8f,18.2f,17.2f,1.2f,1.2f,paint);
                break;
            case RAIL_HIDE:
                canvas.drawRoundRect(3.5f,4.5f,20.5f,19.5f,2.6f,2.6f,paint);
                canvas.drawRoundRect(6.5f,7.5f,17.5f,16.5f,1.4f,1.4f,paint);
                break;
            case RAIL_TILTED:
                line(canvas,5.5f,4.5f,18.5f,7.2f,18.5f,16.8f,5.5f,19.5f,5.5f,4.5f);
                break;
            case RAIL_FLAT:
                canvas.drawRoundRect(5.2f,4.5f,18.8f,19.5f,2.4f,2.4f,paint);
                break;
            case COLLECTION: canvas.drawRoundRect(3.5f,7.5f,16.5f,20,2.5f,2.5f,paint);line(canvas,7.5f,4,19.5f,4,20.5f,5,20.5f,16.5f);break;
            case FOLDER: line(canvas,4,7,9.5f,7,11.5f,9,20,9,20,18.5f,4,18.5f,4,7);break;
            case SEARCH: canvas.drawCircle(10.5f,10.5f,6,paint);canvas.drawLine(15,15,19.5f,19.5f,paint);break;
            case SORT: line(canvas,4.5f,7,19.5f,7);line(canvas,4.5f,12,15,12);line(canvas,4.5f,17,10.5f,17);break;
            case CHEVRON_UP: line(canvas,6.5f,14.5f,12,9,17.5f,14.5f);break;
            case CHEVRON_DOWN: line(canvas,6.5f,9.5f,12,15,17.5f,9.5f);break;
            case APPEARANCE: canvas.drawCircle(12,12,8,paint);paint.setStyle(Paint.Style.FILL);canvas.drawArc(4,4,20,20,-90,180,true,paint);break;
            case SPLIT: canvas.drawRoundRect(3.5f,5,20.5f,19,2.5f,2.5f,paint);canvas.drawLine(11.5f,5,11.5f,19,paint);break;
            case SPLIT_HORIZONTAL: canvas.drawRoundRect(3.5f,5,20.5f,19,2.5f,2.5f,paint);canvas.drawLine(3.5f,12,20.5f,12,paint);break;
            case MEMORY: canvas.drawRoundRect(6,6,18,18,2.2f,2.2f,paint);canvas.drawRoundRect(9.5f,9.5f,14.5f,14.5f,1,1,paint);for(int x=8;x<=16;x+=4){canvas.drawLine(x,3,x,6,paint);canvas.drawLine(x,18,x,21,paint);canvas.drawLine(3,x,6,x,paint);canvas.drawLine(18,x,21,x,paint);}break;
            case REMOVE: canvas.drawRoundRect(4,5,20,19,2.5f,2.5f,paint);canvas.drawLine(8,12,16,12,paint);break;
            case EXIT: line(canvas,10,4.5f,4.5f,4.5f,4.5f,19.5f,10,19.5f);canvas.drawLine(10,12,20.5f,12,paint);line(canvas,16.5f,8,20.5f,12,16.5f,16);break;
            case PLUS: canvas.drawLine(5.5f,12,18.5f,12,paint);canvas.drawLine(12,5.5f,12,18.5f,paint);break;
            case CHECK: line(canvas,5,12,10,17,19,7);break;
            case SAVE: canvas.drawRoundRect(4,4,20,20,2.5f,2.5f,paint);canvas.drawRect(8,4,16,9,paint);canvas.drawRect(8,14,16,20,paint);break;
            case RENAME: line(canvas,5,15,16,4,20,8,9,19,4,20,5,15);canvas.drawLine(13,7,17,11,paint);break;
            case SHORTCUT: line(canvas,13,4,20,4,20,11);canvas.drawLine(20,4,10,14,paint);line(canvas,8,5,4,5,4,20,19,20,19,16);break;
            case TRASH: line(canvas,5,7,19,7);line(canvas,7,7,8,20,16,20,17,7);line(canvas,9,7,9,4,15,4,15,7);canvas.drawLine(11,10,11,16,paint);canvas.drawLine(14,10,14,16,paint);break;
            case IMAGE: canvas.drawRoundRect(3,4,21,20,2.5f,2.5f,paint);canvas.drawCircle(8,9,1.5f,paint);line(canvas,4,18,10,12,14,16,17,13,20,16);break;
            case STAR:
            case STAR_FILLED:
                path.rewind();
                path.moveTo(12f, 3.6f);
                path.lineTo(14.55f, 8.75f);
                path.lineTo(20.25f, 9.58f);
                path.lineTo(16.12f, 13.6f);
                path.lineTo(17.1f, 19.28f);
                path.lineTo(12f, 16.6f);
                path.lineTo(6.9f, 19.28f);
                path.lineTo(7.88f, 13.6f);
                path.lineTo(3.75f, 9.58f);
                path.lineTo(9.45f, 8.75f);
                path.close();
                if (kind == Kind.STAR_FILLED) paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(path, paint);
                break;
            case PHYSICAL_SCREEN:
                canvas.drawRoundRect(3,3,21,21,3,3,paint);
                canvas.scale(.8f,.8f,12,12);
                canvas.drawLines(EXPAND_ARROWS,paint);
                break;
            case DISPLAY:
                canvas.drawRoundRect(3,4.5f,21,16.5f,2.2f,2.2f,paint);
                canvas.drawLine(9,19.5f,15,19.5f,paint);
                canvas.drawLine(12,16.5f,12,19.5f,paint);
                break;
            case SLIDERS:
                canvas.drawLine(4f,7f,7.2f,7f,paint);canvas.drawLine(11.2f,7f,20f,7f,paint);
                canvas.drawCircle(9.2f,7f,2f,paint);
                canvas.drawLine(4f,12f,13f,12f,paint);canvas.drawLine(17f,12f,20f,12f,paint);
                canvas.drawCircle(15f,12f,2f,paint);
                canvas.drawLine(4f,17f,8.8f,17f,paint);canvas.drawLine(12.8f,17f,20f,17f,paint);
                canvas.drawCircle(10.8f,17f,2f,paint);
                break;
            case CORNER_EXPAND:
                canvas.drawLine(6.8f,17.2f,17.2f,6.8f,paint);
                line(canvas,10.2f,6.8f,17.2f,6.8f,17.2f,13.8f);
                break;
            case ENLARGE:
                canvas.drawLine(14f,10f,19.5f,4.5f,paint);
                line(canvas,14.5f,4.5f,19.5f,4.5f,19.5f,9.5f);
                canvas.drawLine(10f,14f,4.5f,19.5f,paint);
                line(canvas,4.5f,14.5f,4.5f,19.5f,9.5f,19.5f);
                break;
            case BLUETOOTH:
                line(canvas,7f,7.5f,16.5f,16.5f,12f,21f,12f,3f,16.5f,7.5f,7f,16.5f);
                break;
            case VOLUME:
                path.rewind();
                path.moveTo(4f,9.5f);path.lineTo(8f,9.5f);path.lineTo(13f,5.5f);
                path.lineTo(13f,18.5f);path.lineTo(8f,14.5f);path.lineTo(4f,14.5f);path.close();
                canvas.drawPath(path,paint);
                canvas.drawArc(12.5f,8f,17.5f,16f,-55f,110f,false,paint);
                canvas.drawArc(13.5f,5f,20.5f,19f,-55f,110f,false,paint);
                break;
            case VOLUME_MUTE:
                path.rewind();
                path.moveTo(4f,9.5f);path.lineTo(8f,9.5f);path.lineTo(13f,5.5f);
                path.lineTo(13f,18.5f);path.lineTo(8f,14.5f);path.lineTo(4f,14.5f);path.close();
                canvas.drawPath(path,paint);
                canvas.drawLine(16f,9.5f,20.5f,14.5f,paint);
                canvas.drawLine(20.5f,9.5f,16f,14.5f,paint);
                break;
            case CAMERA:
                path.rewind();
                path.moveTo(4f,8.5f);path.lineTo(7.5f,8.5f);path.lineTo(9.2f,6f);path.lineTo(14.8f,6f);
                path.lineTo(16.5f,8.5f);path.lineTo(20f,8.5f);path.lineTo(20f,18.5f);path.lineTo(4f,18.5f);path.close();
                canvas.drawPath(path,paint);
                canvas.drawCircle(12f,13.3f,3.1f,paint);
                break;
        }
        canvas.restoreToCount(save);
    }
    private void line(Canvas canvas,float... points){path.rewind();path.moveTo(points[0],points[1]);for(int i=2;i<points.length;i+=2)path.lineTo(points[i],points[i+1]);canvas.drawPath(path,paint);}
    @Override public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
    @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
