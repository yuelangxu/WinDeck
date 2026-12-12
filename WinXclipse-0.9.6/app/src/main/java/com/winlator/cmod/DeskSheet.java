package com.winlator.cmod;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/**
 * Composites the top local window on the Android render thread. One transient
 * in-memory crop per gesture. No title, icon list, browser or WebView layout
 * on MOVE. The previous frame remains over a single committed WebView layout
 * until its visual acknowledgement. A new gesture can take over immediately.
 */
final class DeskSheet extends View {
    private final DeskSurface root;
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG|Paint.DITHER_FLAG);
    private final Handler main=new Handler(Looper.getMainLooper());
    private final int[] origin=new int[2];
    private DeskWeb web;
    private String id,lastTapId;
    private int epoch,slop,steps;
    private float unit,lastX,lastY;
    private DeskSheetGeometry geometry;
    private Bitmap pixels;
    private long down,firstVisible,lastTap,maskTime,ramp;
    private final Runnable catchUp=()->{if(this.pressed&&this.masked)paintFrame();};
    private boolean pressed,requested,waiting,backup,changed,masked;
    private final Runnable maskLimit=()->{if(pressed&&pixels!=null&&!masked)masked(epoch);};
    private final Runnable timeout=()->{if(waiting&&!pressed)clear();};
    private final Runnable copyLimit=()->{if(pressed&&pixels==null&&requested)fallback();};

    DeskSheet(DeskSurface parent){
        super(parent.getContext());
        root=parent;
        setClickable(false);setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setPivotX(0);setPivotY(0);
    }

    boolean begin(DeskWeb shell,DeskSurface.Frame f,int mode,float density,float x,float y,float x2,float y2){
        if(f==null||f.sheet==null||f.maximized||shell==null||shell.getParent()!=root||!shell.isShown()
                ||!(getContext() instanceof Activity)||root.getWidth()<100||root.getHeight()<100)return false;
        int[] meta=f.sheet;
        int l=Math.max(0,Math.round(f.r.left)),t=Math.max(0,Math.round(f.r.top));
        int sw=root.getWidth(),sh=Math.min(root.getHeight(),meta[0]);
        int w=Math.min(sw-l,Math.round(f.r.width())),h=Math.min(sh-t,Math.round(f.r.height()));
        if(t<meta[7]||w<64||h<64||meta[3]+meta[5]>=w||meta[4]+meta[6]>=h)return false;
        boolean takeover=web==shell&&f.id.equals(id)&&pixels!=null&&getParent()==root;
        if(!takeover)clear();
        main.removeCallbacks(timeout);main.removeCallbacks(copyLimit);main.removeCallbacks(maskLimit);removeCallbacks(catchUp);
        epoch++;
        unit=density;id=f.id;web=shell;
        geometry=new DeskSheetGeometry(mode,l,t,w,h,sw,sh,density,meta[3],meta[4],meta[5],meta[6],x,y,x2,y2,meta[7]);
        slop=Math.max(2,Math.round(2*unit));
        down=SystemClock.uptimeMillis();firstVisible=0;steps=0;ramp=maskTime=0;
        pressed=true;waiting=false;backup=false;changed=false;requested=takeover;
        masked=takeover;
        if(takeover){
            firstVisible=down;changed=true;
            web.sheet(id,epoch,"hold",null);
            paintFrame();
        }else{
            // Start copying on contact. Do not hide the original unless the finger moves.
            // In particular, a long press or a second title tap must not freeze the client.
            capture();
        }
        return true;
    }
    boolean active(){return pressed;}
    boolean matches(String key){return id!=null&&id.equals(key);}
    void sync(DeskSurface.Frame frame){
        if(matches(frame.id)&&geometry!=null){
            DeskSheetGeometry g=geometry;
            frame.r.set(g.l,g.t,g.l+g.w,g.t+g.h);
        }
    }
    void move(float x,float y,float x2,float y2){
        if(!pressed)return;
        geometry.update(x,y,x2,y2);
        if(!changed&&!geometry.moved(slop))return;
        changed=true;
        if(!requested)capture();
        if(pixels!=null){
            if(masked)paintFrame();else if(getParent()==null)hold();
        }else if(backup)web.sheet(id,epoch,"scale",geometry);
    }
    private void capture(){
        requested=true;
        final int ticket=epoch;
        DeskSheetGeometry g=geometry;
        try{
            Activity a=(Activity)getContext();
            if(a.isFinishing()||a.isDestroyed()||!root.isAttachedToWindow()){fallback();return;}
            root.getLocationInWindow(origin);
            Rect crop=new Rect(g.left,g.top,g.left+g.width,g.top+g.height);
            crop.offset(origin[0],origin[1]);
            // Bound temporary memory even on a 4K display. Never read another
            // app's surface, save this image, or pass it to page scripts.
            double ratio=Math.min(1,Math.sqrt(1450000d/((double)g.width*g.height)));
            Bitmap buffer=Bitmap.createBitmap(Math.max(1,(int)(g.width*ratio)),
                    Math.max(1,(int)(g.height*ratio)),Bitmap.Config.ARGB_8888);
            main.postDelayed(copyLimit,150);
            PixelCopy.request(a.getWindow(),crop,buffer,code->{
                if(epoch!=ticket||!pressed||backup||web==null||web.getParent()!=root)return;
                main.removeCallbacks(copyLimit);
                if(code!=PixelCopy.SUCCESS){fallback();return;}
                pixels=buffer;
                firstVisible=SystemClock.uptimeMillis();
                if(changed)hold();
            },main);
        }catch(RuntimeException|OutOfMemoryError unavailable){fallback();}
    }
    private void fallback(){
        if(!pressed||backup||pixels!=null||web==null)return;
        backup=true;
        if(changed)web.sheet(id,epoch,"scale",geometry);
    }
    private void hold(){
        // The previous image must be hidden before our crop leaves its source.
        paintFrame();
        main.postDelayed(maskLimit,220);
        web.sheet(id,epoch,"hold",null);
    }
    private void paintFrame(){
        if(pixels==null||geometry==null)return;
        DeskSheetGeometry g=geometry;
        // Ease only a late first frame. From then on track the latest pointer exactly,
        // including a zero-delay re-grab. Never delay the committed UP position.
        float a=masked?1:0;
        if(masked&&pressed&&ramp>0){
            removeCallbacks(catchUp);
            a=DeskSheetGeometry.catchUp(SystemClock.uptimeMillis()-maskTime,ramp);
            if(a<1)postOnAnimation(catchUp);else ramp=0;
        }
        setTranslationX(g.left+(g.l-g.left)*a);setTranslationY(g.top+(g.t-g.top)*a);
        setScaleX((g.width+(g.w-g.width)*a)/pixels.getWidth());
        setScaleY((g.height+(g.h-g.height)*a)/pixels.getHeight());
        if(getParent()==null){
            root.addView(this,new FrameLayout.LayoutParams(pixels.getWidth(),pixels.getHeight()));
            invalidate();
        }
        steps++;
    }
    @Override protected void onDraw(Canvas c){
        if(pixels!=null)c.drawBitmap(pixels,0,0,paint);
    }
    void end(boolean cancel,float x,float y,float x2,float y2){
        if(!pressed)return;
        pressed=false;
        main.removeCallbacks(copyLimit);
        if(cancel)geometry.cancel();
        else geometry.update(x,y,x2,y2);
        if(!changed&&(cancel||!geometry.moved(slop))){
            if(!cancel&&geometry.mode==DeskSheetGeometry.MOVE){
                long now=SystemClock.uptimeMillis();
                if(id.equals(lastTapId)&&now-lastTap<=ViewConfiguration.getDoubleTapTimeout()
                        &&Math.hypot(x-lastX,y-lastY)<18*unit){
                    web.sheet(id,epoch,"maximize",null);lastTapId=null;
                }else{
                    lastTapId=id;lastTap=now;lastX=x;lastY=y;
                }
            }
            clear();return;
        }
        lastTapId=null;
        if(pixels!=null&&getParent()!=null){masked=true;paintFrame();}else pixels=null;
        waiting=true;
        web.sheet(id,epoch,"commit",geometry);
        Log.i("DeskSheet","gesture="+geometry.mode+" frames="+steps+" copyMs="+(firstVisible==0?-1:firstVisible-down)
                +" maskMs="+(maskTime==0?-1:maskTime-down)+" durationMs="+(SystemClock.uptimeMillis()-down)+" fallback="+backup
                +" bounds="+geometry.l+","+geometry.t+","+geometry.w+","+geometry.h);
        main.postDelayed(timeout,700);
    }
    void masked(int ticket){
        if(ticket!=epoch||masked||pixels==null||!pressed)return;
        masked=true;
        maskTime=SystemClock.uptimeMillis();
        ramp=maskTime-down>38 && geometry.moved((int)(10*unit))?43:0;
        main.removeCallbacks(maskLimit);
        paintFrame();
    }
    void settled(int ticket){
        if(waiting&&!pressed&&ticket==epoch)clear();
    }
    void detach(){
        if(web!=null&&pressed&&web.getParent()==root&&changed)web.sheet(id,epoch,"cancel",null);
        clear();
    }
    private void clear(){
        main.removeCallbacks(timeout);main.removeCallbacks(copyLimit);main.removeCallbacks(maskLimit);removeCallbacks(catchUp);
        if(getParent()==root)root.removeView(this);
        if(web!=null)web.unmaskBrowser();
        geometry=null;id=null;web=null;pixels=null;pressed=waiting=changed=backup=requested=false;
        epoch++;
    }
}
