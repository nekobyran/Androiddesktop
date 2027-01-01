package cn.paperfly.workbench;

import java.util.HashMap;
import java.util.Map;

final class CanvasBudget {
    private static final long SESSION_PIXEL_BUDGET=40_000_000L;
    private final long limit;
    private long used;
    private final Map<Integer,Reservation> reservations=new HashMap<>();
    CanvasBudget(){this(SESSION_PIXEL_BUDGET);}
    CanvasBudget(long limit){this.limit=limit;}
    boolean reserve(int windowId,long nativePixels,long legacyPixels){
        Reservation existing=reservations.get(windowId);
        if(existing!=null)return existing.nativePixels;
        boolean nativePixelsAllowed=reservations.isEmpty()||used+nativePixels<=limit;
        Reservation reservation=new Reservation(nativePixelsAllowed,nativePixelsAllowed?nativePixels:legacyPixels);
        used+=reservation.pixels;reservations.put(windowId,reservation);
        return nativePixelsAllowed;
    }
    /** Optional scaling can replace the current reservation, never upgrade a fallback. */
    boolean canFitNative(int windowId,long pixels){
        Reservation current=reservations.get(windowId);
        return current!=null&&current.nativePixels&&pixels>0&&pixels<=limit-(used-current.pixels);
    }
    /** Maximum single-window pixel area allowed without exceeding the session budget. */
    long availablePixels(int windowId){
        Reservation current=reservations.get(windowId);
        if(current==null)return Math.max(0L,limit-used);
        long remaining=Math.max(current.pixels,limit-(used-current.pixels));
        if(!current.nativePixels)return Math.max(current.pixels,Math.min(remaining,1920L*1080L));
        return remaining;
    }
    /** Existing phone windows may grow on an external monitor. Never demote an unchanged buffer. */
    CanvasSize fitExternal(int windowId,CanvasSize size){
        Reservation current=reservations.get(windowId);
        long pixels=(long)size.width*size.height;
        if(current!=null&&current.nativePixels
                &&(pixels<=current.pixels||pixels<=limit-(used-current.pixels)))return size;
        return size.limitedTo(1920);
    }
    void updatePixels(int windowId,long pixels){
        Reservation existing=reservations.get(windowId);
        if(existing==null||pixels<=0||existing.pixels==pixels)return;
        used+=pixels-existing.pixels;
        reservations.put(windowId,new Reservation(existing.nativePixels,pixels));
    }
    void release(int windowId){
        Reservation removed=reservations.remove(windowId);
        if(removed!=null)used-=removed.pixels;
    }
    void clear(){
        reservations.clear();
        used=0;
    }
    private static final class Reservation{
        final boolean nativePixels;final long pixels;
        Reservation(boolean nativePixels,long pixels){this.nativePixels=nativePixels;this.pixels=pixels;}
    }
}
