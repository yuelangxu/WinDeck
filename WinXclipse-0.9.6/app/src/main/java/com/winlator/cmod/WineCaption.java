package com.winlator.cmod;

/** One foreground X window. A reused XID must wait for its own first paint.
 * During a resize Wine may allocate a blank drawable before painting its
 * decoration. Preserve a measured crop only for the same retained frame.
 * Called on the UI thread, except for the single snapshot read in preview. */
final class WineCaption {
    // These programs use the decorated Win32 rectangle as part of their
    // layout or persistence. Removing WS_CAPTION changes the client geometry
    // on the next in-app resize. Keep the style, hide the non-client pixels.
    static boolean retain(String exe,boolean application){
        return application&&("notepad.exe".equals(exe)||"mines.exe".equals(exe)||"fifteen.exe".equals(exe));
    }
    private static final int WAIT_MS=210;
    private Object owner;
    private int width,height;
    private long deadline;
    private boolean waiting,unpainted;
    private static final class Measurement {
        final Object window;
        final WineFrame value;
        Measurement(Object window,WineFrame value){this.window=window;this.value=value;}
    }
    private volatile Measurement last;

    void clear(){
        owner=null;last=null;waiting=unpainted=false;
    }
    WineFrame preview(Object window,WineFrame sample){
        Measurement known=last;
        return sample.top>0&&!sample.measured&&known!=null&&known.window==window
                ?known.value:sample;
    }
    WineFrame select(Object window,int w,int h,WineFrame sample,boolean retain,long now){
        boolean fresh=owner!=window;
        boolean changed=fresh||width!=w||height!=h;
        if(fresh||!retain||sample.top==0)last=null;
        owner=window;width=w;height=h;
        if(sample.measured||sample.top==0){
            waiting=unpainted=false;
            if(retain&&sample.measured){
                Measurement old=last;
                if(old==null||old.value.side!=sample.side||old.value.top!=sample.top)
                    last=new Measurement(window,sample);
            }
            return sample;
        }
        if(changed||!unpainted)deadline=now+WAIT_MS;
        unpainted=true;
        waiting=now<deadline;
        WineFrame frame=preview(window,sample);
        // After the grace period a GPU-only or unfamiliar frame may use
        // the fallback. A later damage event is still allowed to refine it.
        return frame!=sample||!waiting?frame:null;
    }
    boolean waiting(){return waiting;}
}

