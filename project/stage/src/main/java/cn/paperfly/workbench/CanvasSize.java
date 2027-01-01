package cn.paperfly.workbench;

/** An even-sized application canvas that follows device orientation, not main/side swaps. */
final class CanvasSize {
    static final String SERVICE_MAX_EDGE = "maxLiveCanvasEdge";
    static final int DEFAULT_MAX_EDGE = 3200;
    static final int UHD_EDGE = 3840;
    private static final long UHD_PIXELS = 3840L * 2160L;
    final int width,height,density;
    final boolean portraitCompatibility;
    private CanvasSize(int width,int height,int density){this(width,height,density,false);}
    private CanvasSize(int width,int height,int density,boolean portraitCompatibility){
        this.width=width;this.height=height;this.density=density;this.portraitCompatibility=portraitCompatibility;
    }
    CanvasSize asPortraitCompatibility(){return new CanvasSize(width,height,density,true);}
    boolean matches(int width,int height,int density,boolean portraitCompatibility){
        return this.width==width&&this.height==height&&this.density==density
                &&this.portraitCompatibility==portraitCompatibility;
    }
    static CanvasSize nativeDisplay(int width,int height,int density){return new CanvasSize(width,height,density);}
    static CanvasSize from(int width,int height,int density){
        if(width<=0||height<=0||density<=0)throw new IllegalArgumentException("显示器尺寸无效");
        float scale=Math.min(1f,1920f/Math.max(width,height));
        return new CanvasSize(Math.max(320,Math.round(width*scale/2)*2),Math.max(320,Math.round(height*scale/2)*2),Math.max(100,Math.min(640,Math.round(density*scale))));
    }
    static CanvasSize pane(int width,int height,int density){
        CanvasSize size=from(width,height,density);
        int comfortable=Math.max(100,Math.min(size.density,size.width*160/360));
        return new CanvasSize(size.width,size.height,comfortable);
    }
    static CanvasSize nativePaneWithin(int width,int height,int density,int cardWidth,int cardHeight){
        return nativePaneWithin(width,height,density,cardWidth,cardHeight,DEFAULT_MAX_EDGE);
    }
    // Helpers predating UHD omit the field and reject both opens and resizes above 3200.
    static int serviceEdgeLimit(int reported){
        return Math.max(DEFAULT_MAX_EDGE,Math.min(UHD_EDGE,reported));
    }
    // A stable buffer is allocated once, and must also fit after returning to a larger local panel.
    static int renderEdgeLimit(int externalLimit,int fixedEdge){
        int requested=externalLimit>0?externalLimit:DEFAULT_MAX_EDGE;
        return fixedEdge>0?Math.min(requested,fixedEdge):requested;
    }
    static boolean validLiveBounds(int width,int height){
        if(width<320||height<320)return false;
        int longest=Math.max(width,height);
        return longest<=DEFAULT_MAX_EDGE||(longest<=UHD_EDGE&&(long)width*height<=UHD_PIXELS);
    }
    static float nativeScale(int width,int height,int cardWidth,int cardHeight,int maxEdge){
        int fullWidth=Math.max(width,cardWidth),fullHeight=Math.max(height,cardHeight);
        int edge=Math.max(fullWidth,fullHeight);
        float scale=Math.min(1f,Math.min(UHD_EDGE,maxEdge)/(float)edge);
        if(maxEdge>DEFAULT_MAX_EDGE&&edge>DEFAULT_MAX_EDGE&&(long)fullWidth*fullHeight>UHD_PIXELS){
            // Only extend ordinary buffers past 3200 for shapes that fit within one UHD frame.
            float areaScale=(float)Math.sqrt(UHD_PIXELS/((double)fullWidth*fullHeight));
            scale=Math.min(scale,Math.max(DEFAULT_MAX_EDGE/(float)edge,areaScale));
        }
        return scale;
    }
    static CanvasSize nativePaneWithin(int width,int height,int density,int cardWidth,int cardHeight,int maxEdge){
        if(width<=0||height<=0||density<=0||cardWidth<=0||cardHeight<=0||maxEdge<=0)throw new IllegalArgumentException("显示器尺寸无效");
        float scale=nativeScale(width,height,cardWidth,cardHeight,maxEdge);
        int w=((int)(width*scale/2))*2,h=((int)(height*scale/2))*2;
        int edgeLimit=Math.min(UHD_EDGE,maxEdge);
        if(w<320||h<320){
            // Raising one narrow split edge to the 320px VirtualDisplay floor scales the other
            // edge proportionally whenever the result fits within edgeLimit, keeping full-height panes.
            float minScale=Math.max(320f/Math.max(1f,width*scale),320f/Math.max(1f,height*scale));
            float effectiveScale=scale*minScale;
            int scaledW=Math.max(320,Math.round(width*effectiveScale/2f)*2);
            int scaledH=Math.max(320,Math.round(height*effectiveScale/2f)*2);
            if(scaledW<=edgeLimit&&scaledH<=edgeLimit){
                w=scaledW;h=scaledH;scale=effectiveScale;
            }else{
                w=Math.max(320,w);h=Math.max(320,h);
            }
        }
        int dpi=Math.max(100,Math.min(640,Math.round(density*scale)));
        return new CanvasSize(w,h,Math.max(100,Math.min(dpi,w*160/360)));
    }
    CanvasSize limitedTo(int maxEdge){
        if(Math.max(width,height)<=maxEdge)return this;
        CanvasSize result=nativePaneWithin(width,height,density,width,height,maxEdge);
        return portraitCompatibility?result.asPortraitCompatibility():result;
    }
    /** Members share their card's pixel scale so removing a neighbour only expands the viewport. */
    static CanvasSize paneWithin(int width,int height,int density,int cardWidth,int cardHeight){
        if(width<=0||height<=0||density<=0||cardWidth<=0||cardHeight<=0)throw new IllegalArgumentException("显示器尺寸无效");
        float scale=Math.min(1f,1920f/Math.max(Math.max(cardWidth,cardHeight),Math.max(width,height)));
        int w=Math.round(width*scale/2)*2,h=Math.round(height*scale/2)*2;
        if(w<320||h<320){
            float minScale=Math.max(320f/Math.max(1f,width*scale),320f/Math.max(1f,height*scale));
            float effectiveScale=scale*minScale;
            int scaledW=Math.max(320,Math.round(width*effectiveScale/2f)*2);
            int scaledH=Math.max(320,Math.round(height*effectiveScale/2f)*2);
            if(scaledW<=1920&&scaledH<=1920){
                w=scaledW;h=scaledH;scale=effectiveScale;
            }else{
                w=Math.max(320,w);h=Math.max(320,h);
            }
        }
        int dpi=Math.max(100,Math.min(640,Math.round(density*scale)));
        return new CanvasSize(w,h,Math.max(100,Math.min(dpi,w*160/360)));
    }
    static int stableBufferEdge(int width,int height,float density,int windowCount,cn.paperfly.workbench.model.WorkspaceStyle style){
        int edge=1920;
        cn.paperfly.workbench.model.WorkspaceStyle[] candidates=style.railHidden
                ?new cn.paperfly.workbench.model.WorkspaceStyle[]{style}
                :new cn.paperfly.workbench.model.WorkspaceStyle[]{style,style.withRailHidden(true)};
        for(cn.paperfly.workbench.model.WorkspaceStyle candidate:candidates)
            for(boolean swap:new boolean[]{false,true})for(boolean fullscreen:new boolean[]{false,true}){
                int w=swap?height:width,h=swap?width:height;
                StageLayout layout=new StageLayout(w,h,density,fullscreen,windowCount,candidate);
                layout.dockInset=fullscreen?0:Math.round(layout.dockInsetDp()*density);
                StageLayout.Bounds target=layout.canvasTarget(0,0);
                edge=Math.max(edge,(int)Math.ceil(Math.max(target.width(),target.height())));
            }
        return Math.min(3200,(edge+1)/2*2);
    }
    /** Increasing space doesn't require a density change (which relaunches many Android apps). */
    CanvasSize preservingDensityOnExpansion(int oldWidth,int oldHeight,int oldDensity){
        return width>=oldWidth&&height>=oldHeight&&density>oldDensity&&oldDensity>=100
                ?new CanvasSize(width,height,oldDensity,portraitCompatibility):this;
    }
    static CanvasSize workspace(int width,int height,int density,int primaryLeft){
        if(primaryLeft<0||primaryLeft>=width)throw new IllegalArgumentException("主窗口区域无效");
        CanvasSize device=from(width,height,density);
        int appWidth=Math.max(320,Math.round((width-primaryLeft)*(device.width/(float)width)/2)*2);
        return new CanvasSize(appWidth,device.height,device.density);
    }
}
