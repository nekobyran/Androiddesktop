package cn.paperfly.workbench;

/** Edge fallback when the device does not take ownership of the back gesture. */
final class EdgeBackGesture {
    private final float slop, edgeWidth, distance;
    private float startX, startY, inward, vertical;
    private boolean tracking, claimed, fromLeft;

    EdgeBackGesture(float slop, float edgeWidth, float distance) {
        this.slop=slop;this.edgeWidth=edgeWidth;this.distance=distance;
    }
    boolean begin(float x,float y,float width,float height,float corner) {
        return begin(x,y,width,height,corner,false);
    }
    boolean begin(float x,float y,float width,float height,float corner,boolean allowLeft) {
        cancel();
        fromLeft=allowLeft&&x<edgeWidth&&x<width/2;
        tracking=x>=0&&x<width&&(fromLeft||x>=width-edgeWidth)&&y>=corner&&y<height-corner;
        startX=x;startY=y;return tracking;
    }
    void move(float x,float y) {
        if(!tracking)return;
        inward=fromLeft?x-startX:startX-x;vertical=Math.abs(y-startY);
        if(claimed)return;
        if(inward < -slop || (vertical>slop && vertical>=Math.max(0,inward))){tracking=false;return;}
        if(inward>slop&&inward>vertical*1.5f)claimed=true;
    }
    boolean fromLeft(){return fromLeft;}
    boolean tracking(){return tracking;}
    boolean claimed(){return claimed;}
    float progress(){return Math.max(0,Math.min(1,inward/distance));}
    boolean finish(float x,float y) {
        move(x,y);
        boolean commit=tracking&&claimed&&inward>=distance&&inward>vertical*1.5f;
        cancel();return commit;
    }
    void cancel(){tracking=claimed=false;inward=vertical=0;}
}
