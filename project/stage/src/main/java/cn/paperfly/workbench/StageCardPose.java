package cn.paperfly.workbench;

import android.view.View;

/** View transforms only; does not explicitly allocate bitmaps, layers, Surfaces or displays. */
final class StageCardPose {
    private final StageLayout.CardPose pose=new StageLayout.CardPose();
    /** Displayed size is independent of the app buffer while a pane closes or resizes. */
    void applyWindow(View view,float x,float y,float width,float height,int canvasWidth,int canvasHeight,float yaw,float horizon){
        applyWindow(view,x,y,width,height,canvasWidth,canvasHeight,yaw,horizon,width,yaw<0?x+width:x);
    }
    void applyWindow(View view,float x,float y,float width,float height,int canvasWidth,int canvasHeight,float yaw,float horizon,float groupWidth,float groupPivotX){
        pose.setShared(x,y,width/canvasWidth,height/canvasHeight,canvasWidth,yaw,horizon,groupWidth,groupPivotX);
        apply(view);
    }
    void applyHorizontalWindow(View view,float x,float y,float width,float height,int canvasWidth,int canvasHeight,float pitch,float centerX){
        applyHorizontalWindow(view,x,y,width,height,canvasWidth,canvasHeight,pitch,centerX,height,pitch>0?y+height:y);
    }
    void applyHorizontalWindow(View view,float x,float y,float width,float height,int canvasWidth,int canvasHeight,float pitch,float centerX,float groupHeight,float groupPivotY){
        pose.setSharedHorizontal(x,y,width/canvasWidth,height/canvasHeight,pitch,centerX,groupHeight,groupPivotY);
        apply(view);
    }
    /** Live split preview changes both edges immediately without replacing the live texture. */
    void applyBounds(View view,float x,float y,float width,float height,int canvasWidth,int canvasHeight){
        view.setPivotX(0);view.setPivotY(0);view.setRotationX(0);view.setRotationY(0);
        view.setTranslationX(x);view.setTranslationY(y);
        view.setScaleX(width/canvasWidth);view.setScaleY(height/canvasHeight);
    }
    void apply(View view,float x,float y,float scale,int canvasWidth,float yaw,float horizon){
        pose.set(x,y,scale,canvasWidth,yaw,horizon);
        apply(view);
    }
    void applyHorizontal(View view,float x,float y,float scale,int canvasHeight,float pitch,float centerX){
        pose.setHorizontal(x,y,scale,scale,canvasHeight,pitch,centerX);
        apply(view);
    }
    private void apply(View view){
        view.setPivotX(pose.pivotX);view.setPivotY(pose.pivotY);
        // View normalises by densityDpi; Android's 3D camera uses 72 coordinate units per inch.
        view.setCameraDistance(pose.cameraDistance*view.getResources().getDisplayMetrics().densityDpi/72f);
        view.setTranslationX(pose.translationX);view.setTranslationY(pose.translationY);
        view.setScaleX(pose.scale);view.setScaleY(pose.scaleY);
        view.setRotationX(pose.pitch);view.setRotationY(pose.yaw);
    }
}
