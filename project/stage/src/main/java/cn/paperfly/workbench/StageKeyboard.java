package cn.paperfly.workbench;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.util.*;

/** Tracks only keys explicitly forwarded by this host, so focus changes cannot strand modifiers. */
final class StageKeyboard {
    private final Map<Integer,Map<Integer,KeyEvent>> held=new HashMap<>();
    private final Chord<KeyEvent> chord=new Chord<>();

    // Don't enqueue modifiers on a virtual display until the shortcut target is known.
    // A host picker can take focus before queued key events reach the app, causing an ANR.
    static final class Chord<T> {
        private final Map<Integer,T> pending=new LinkedHashMap<>();
        private final Set<Integer> consumed=new HashSet<>();
        private int target=-1;

        boolean consumed(int key,boolean up,boolean freshDown){
            // A dialog may have received the previous UP.
            if(freshDown){consumed.remove(key);pending.remove(key);}
            return up?consumed.remove(key):consumed.contains(key);
        }
        void discard(){
            consumed.addAll(pending.keySet());
            pending.clear();
        }
        void command(int key){
            discard();
            consumed.add(key);
        }
        void target(int display){
            if(display!=target){discard();target=display;}
        }
        boolean cancel(int key,boolean forwarded){
            // Focus loss can synthesize a second, canceled UP after the real one.
            pending.remove(key);
            return !forwarded;
        }
        void defer(int key,T event){pending.putIfAbsent(key,event);}
        void flush(java.util.function.Consumer<T> send){
            for(T event:pending.values())send.accept(event);
            pending.clear();
        }
    }

    boolean commandRelease(KeyEvent event){
        return chord.consumed(event.getKeyCode(),event.getAction()==KeyEvent.ACTION_UP,
                event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0);
    }
    void commandDown(KeyEvent event){chord.command(event.getKeyCode());}
    void discardPending(){chord.discard();}
    private static boolean shortcutModifier(int key){
        return key==KeyEvent.KEYCODE_CTRL_LEFT||key==KeyEvent.KEYCODE_CTRL_RIGHT
                ||key==KeyEvent.KEYCODE_ALT_LEFT||key==KeyEvent.KEYCODE_ALT_RIGHT
                ||key==KeyEvent.KEYCODE_SHIFT_LEFT||key==KeyEvent.KEYCODE_SHIFT_RIGHT;
    }
    boolean forward(IWorkbenchService service,IBinder session,int display,KeyEvent event){
        int key=event.getKeyCode();
        if(service==null||display<0||!InputPolicy.allowedKey(key))return false;
        chord.target(display);
        Map<Integer,KeyEvent> keys=held.get(display);
        boolean forwarded=keys!=null&&keys.containsKey(key);
        if(event.getAction()==KeyEvent.ACTION_UP&&event.isCanceled()){
            if(chord.cancel(key,forwarded))return true;
            return send(service,session,display,event);
        }
        if(shortcutModifier(key)){
            if(event.getAction()==KeyEvent.ACTION_DOWN&&!forwarded){
                chord.defer(key,new KeyEvent(event));
                return true;
            }
            if(event.getAction()==KeyEvent.ACTION_UP&&!forwarded&&!chord.pending.containsKey(key))return true;
        }
        if(!chord.pending.isEmpty())chord.flush(down->send(service,session,display,down));
        return send(service,session,display,event);
    }
    private boolean send(IWorkbenchService service,IBinder session,int display,KeyEvent event){
        try{service.liveKeyEvent(display,event,session);
            Map<Integer,KeyEvent> keys=held.computeIfAbsent(display,key->new HashMap<>());
            if(event.getAction()==KeyEvent.ACTION_DOWN)keys.put(event.getKeyCode(),new KeyEvent(event));else keys.remove(event.getKeyCode());return true;
        }catch(Exception ignored){return false;}
    }
    void release(IWorkbenchService service,IBinder session){
        discardPending();
        for(Map.Entry<Integer,Map<Integer,KeyEvent>> display:held.entrySet())for(KeyEvent down:display.getValue().values())try{
            if(service!=null)service.liveKeyEvent(display.getKey(),new KeyEvent(down.getDownTime(),SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,down.getKeyCode(),0,0,down.getDeviceId(),down.getScanCode(),down.getFlags(),down.getSource()),session);
        }catch(Exception ignored){}held.clear();
    }
}
