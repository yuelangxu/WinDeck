package com.winlator.cmod;

import com.winlator.cmod.xserver.Atom;
import com.winlator.cmod.xserver.Window;
import com.winlator.cmod.xserver.Property;
import com.winlator.cmod.xserver.events.Event;
import com.winlator.cmod.xconnector.XOutputStream;
import com.winlator.cmod.xconnector.XStreamLock;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.drawerlayout.widget.DrawerLayout;

import com.winlator.cmod.xserver.XKeycode;
import com.winlator.cmod.xserver.XServer;

import java.util.Locale;

/**
 * One Android surface for the whole Wine session. The desktop paints its frame,
 * while the native drawer, controls and renderer share a client rectangle.
 * All geometry is in physical pixels relative to the WebView.
 */
final class DeskHost extends DeskSurface {
    final XServerDisplayActivity activity;
    final DeskWeb web;
    private final DrawerLayout guest;
    private final DeskFlyouts flyouts;
    private volatile boolean minimized = true;
    private volatile boolean closed;
    private volatile boolean exiting;
    private int x, y, w, h;

    DeskHost(XServerDisplayActivity activity) {
        super(activity);
        this.activity = activity;
        flyouts=new DeskFlyouts(this);
        waiting=true;
        postDelayed(()->{if(active()&&waiting){stage("Still starting. Use the window menu to show the workspace.");}},45000);
        web = DeskWeb.attachTo(this);
        guest = (DrawerLayout) activity.getLayoutInflater().inflate(
                R.layout.xserver_display_activity, this, false);
        guest.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        guest.setTranslationX(-8192f);
        guest.setClickable(true);
        addView(guest, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                Gravity.TOP | Gravity.LEFT));
        addView(flyouts,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event){
        return flyouts.touch(event)||super.dispatchTouchEvent(event);
    }
    boolean popupHover(android.view.MotionEvent event){return flyouts.hover(event);}
    boolean isMinimized() { return minimized || waiting || exiting; }

    private boolean active() {
        return !closed && !exiting && !activity.isFinishing() && !activity.isDestroyed();
    }

    void setGuestRect(int x, int y, int width, int height) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post(() -> setGuestRect(x, y, width, height));
            return;
        }
        if (!active()) return;
        if (width <= 0 || height <= 0) {
            if (minimized) return;
            rememberSurface();minimized = true;
            flyouts.place(false,0,0,0,0);flyouts.cancel();
            activity.suspendDeckInput();
            // A GONE SurfaceView can release its swapchain. Keep both the
            // surface and the input layer attached at their current size.
            guest.setTranslationX(-8192f);
            guest.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            guest.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            web.requestFocus();
            return;
        }
        boolean restore = minimized || waiting;
        minimized = false;
        this.x = x;
        this.y = y;
        this.w = width;
        this.h = height;
        placeGuest();
        if (restore && !waiting) {
            guest.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            guest.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            web.clearFocus();
            activity.resumeDeckInput();
        }
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (!minimized) placeGuest();
    }

    private void placeGuest() {
        int maxW = getWidth(), maxH = getHeight();
        if (maxW < 1 || maxH < 1) return;
        int dx = Math.max(-maxW, Math.min(maxW, x));
        int dy = Math.max(-maxH, Math.min(maxH, y));
        int width = Math.min(maxW, w), height = Math.min(maxH, h);
        LayoutParams params = (LayoutParams) guest.getLayoutParams();
        if (params.width != width || params.height != height) {
            params.width = width;
            params.height = height;
            guest.setLayoutParams(params);
        }
        // Pure drags must not resize or reparent the GPU surface.
        guest.setTranslationX(waiting||detachedForMotion?-8192f:dx);
        guest.setTranslationY(dy);
        if(!waiting)fitScene(width,height);
        flyouts.place(!waiting&&!detachedForMotion&&!minimized&&!whole,dx,dy,width,height);
    }

    void bringFront() {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(this::bringFront); return; }
        if (active()) web.restoreGuest();
    }

    private volatile long launchGrace;
    boolean hasGuestWork(){
        if(android.os.SystemClock.uptimeMillis()<launchGrace)return true;
        XServer s=activity.getXServer();
        if(s==null)return false;
        try(com.winlator.cmod.xserver.XLock ignored=s.lock(XServer.Lockable.WINDOW_MANAGER,10L)){
            if(findApp(s.windowManager.rootWindow)!=null)return true;
            for(int id:taskIds)if(s.windowManager.getWindow(id)!=null)return true;
            return false;
        }catch(RuntimeException unavailable){return true;}
    }
    void launchExtra(String dosPath) {
        if (Looper.myLooper() != Looper.getMainLooper()) { post(() -> launchExtra(dosPath)); return; }
        if (!active()) return;
        boolean msi=dosPath!=null&&dosPath.toLowerCase(Locale.ROOT).endsWith(".msi");
        if(!DeskLaunch.valid(dosPath)){
            Toast.makeText(activity,"Invalid Windows application path.",Toast.LENGTH_LONG).show();
            return;
        }
        if (waiting || !activity.deckGuestReady()) {
            Toast.makeText(activity, "Wait for Windows to finish starting, then try again.", Toast.LENGTH_SHORT).show();
            return;
        }
        if(DeskLaunch.needsTicket(dosPath)){
            new Thread(()->{
                try{
                    java.io.File file=DeskLaunch.ticket(DeckEngine.library(activity),dosPath);
                    post(()->{
                        if(!active()||!activity.deckGuestReady()){file.delete();return;}
                        if(!enqueueProgram("D:\\Bench\\WinSwitch.exe","/run "+file.getName().substring(0,20))){
                            file.delete();return;
                        }
                        postDelayed(()->{
                            if(file.delete()&&active()) Toast.makeText(activity,"Windows did not receive the launch request.",Toast.LENGTH_LONG).show();
                        },60000);
                    });
                }catch(java.io.IOException e){
                    post(()->Toast.makeText(activity,"Could not prepare the launch request.",Toast.LENGTH_LONG).show());
                }
            },"WinDeck-Launch").start();
        }else if(msi)enqueueProgram("msiexec.exe","/i \""+dosPath+"\"");
        else enqueueProgram(dosPath,"");
    }

    private boolean enqueueProgram(String exe,String args){
        if(!activity.getWinHandler().execFile(exe,args)){
            Toast.makeText(activity,"Windows could not queue this program.",Toast.LENGTH_LONG).show();
            return false;
        }
        launchGrace=android.os.SystemClock.uptimeMillis()+15000L;
        bringFront();
        rememberSurface();
        return true;
    }

    private volatile int currentId;
    private int requestedClose;
    private volatile java.util.Set<Integer> taskIds=java.util.Collections.emptySet();
    private final java.util.Set<Integer> dirty=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicBoolean pumping=new java.util.concurrent.atomic.AtomicBoolean();
    private volatile int firstPaint;
    void dirtyWindow(int id){
        flyouts.changed(id);
        // X11 may map a window before its caption is painted. Recheck once on
        // damage, including second programs launched into an existing session.
        if(id!=0&&id==firstPaint){firstPaint=0;scheduleFrame();}
        if(id==currentId||!taskIds.contains(id)||closed)return;
        dirty.add(id);
        if(!pumping.compareAndSet(false,true))return;
        postDelayed(()->{
            pumping.set(false);
            if(!active())return;
            for(Integer n:dirty.toArray(new Integer[0])) {
                dirty.remove(n);
                if(n!=currentId&&taskIds.contains(n))web.repaint(n);
            }
        },350);
    }
    // A second normal X11 window has its own backing store. Read that store,
    // never the composited desktop, so covered portions are still available.
    // WebView calls this on its IO thread. Bound work and release X locks
    // before compressing. An accelerated child uses a cached surface frame.
    byte[] imageFor(int id){
        XServer s=activity.getXServer();
        if(s==null||closed||!taskIds.contains(id))return null;
        int[] pixels;int width,height;
        try(com.winlator.cmod.xserver.XLock lock=s.lock(35L,XServer.Lockable.WINDOW_MANAGER,XServer.Lockable.DRAWABLE_MANAGER)){
            com.winlator.cmod.xserver.Window window=s.windowManager.getWindow(id);
            if(window==null||!normal(window))return null;
            com.winlator.cmod.xserver.Drawable d=window.getContent();
            if(d==null||d.getTexture() instanceof com.winlator.cmod.renderer.GPUImage)return cached.get(id);
            if(window.getChildCount()>0 && cached.containsKey(id))return cached.get(id);
            WineFrame frame=frameFor(window,window.getClassName().toLowerCase(Locale.ROOT),s);
            int border=frame.side, y=frame.top, stride=d.getStridePixels();
            width=d.width-2*border;height=d.height-y-border;
            if(width<=0||height<=0||width>4096||height>2160||width*height>3600000||stride<d.width)return null;
            java.nio.ByteBuffer src=d.getData();
            if(src==null||src.limit()<(long)stride*d.height*4)return null;
            java.nio.IntBuffer data=src.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            pixels=new int[width*height];
            for(int line=0;line<height;line++){
                data.position((line+y)*stride+border);
                data.get(pixels,line*width,width);
            }
        }catch(RuntimeException bad){return cached.get(id);}
        for(int i=0;i<pixels.length;i++)pixels[i]|=0xff000000;
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(pixels,width,height,android.graphics.Bitmap.Config.ARGB_8888);
        try{return png(bitmap);}finally{bitmap.recycle();}
    }
    private static byte[] png(android.graphics.Bitmap b){
        java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
        b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        return out.toByteArray();
    }
    private final java.util.Map<Integer,byte[]> cached=new java.util.concurrent.ConcurrentHashMap<>();
    private volatile int motion;
    private volatile byte[] still;
    private boolean detachedForMotion;
    private int nativeSequence;
    void onNativePreview(int seq){if(motion==seq)nativeSequence=seq;}
    byte[] motionFrame(int seq){return seq==motion?still:null;}
    void beginMotion(int seq,boolean reuse){
        if(!active()||minimized||waiting||seq<=0)return;
        com.winlator.cmod.widget.XServerView v=activity.getXServerView();
        XServer s=activity.getXServer();
        if(v==null||s==null||!v.getHolder().getSurface().isValid())return;
        removeCallbacks(sendSize);
        motion=seq;still=null;
        flyouts.place(false,0,0,0,0);
        v.holdDesktopFrame(true);
        postDelayed(()->{if(motion==seq)finishMotion(seq);},30000);
        if(reuse){detachMotion(seq);return;}
        android.graphics.Rect src=new android.graphics.Rect(0,0,v.getWidth(),v.getHeight());
        if(client!=null&&!whole){
            int sw=s.screenInfo.width,sh=s.screenInfo.height;
            src.set(client.left*v.getWidth()/sw,client.top*v.getHeight()/sh,
                client.right*v.getWidth()/sw,client.bottom*v.getHeight()/sh);
        }
        if(!src.intersect(0,0,v.getWidth(),v.getHeight())||src.isEmpty())return;
        int width=Math.min(960,src.width()),height=Math.min(800,Math.max(1,src.height()*width/src.width()));
        try{
            android.graphics.Bitmap b=android.graphics.Bitmap.createBitmap(width,height,android.graphics.Bitmap.Config.ARGB_8888);
            android.view.PixelCopy.request(v,src,b,status->{
                if(status!=android.view.PixelCopy.SUCCESS||seq!=motion){b.recycle();return;}
                web.preview.offer(seq,b,()->DeckEngine.work.execute(()->{
                    try{
                        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
                        if(!b.compress(android.graphics.Bitmap.CompressFormat.JPEG,88,bytes))return;
                        byte[] data=bytes.toByteArray();
                        post(()->{
                            if(motion!=seq||!active())return;
                            still=data;web.motionReady(seq);
                        });
                    }finally{b.recycle();}
                }));
            },new android.os.Handler(Looper.getMainLooper()));
        }catch(RuntimeException|OutOfMemoryError failure){android.util.Log.w("DeskFrame","Frame capture unavailable");}
    }
    void detachMotion(int seq){
        if(motion!=seq||seq==0)return;
        detachedForMotion=true;
        guest.setTranslationX(-8192f);
    }
    void commitMotion(int seq,int x,int y,int width,int height){
        if(motion!=seq||seq==0)return;
        if(!minimized&&width>0&&height>0){
            detachedForMotion=true;
            setGuestRect(x,y,width,height);
            postOnAnimation(()->{if(motion==seq)finishMotion(seq);});
        }else finishMotion(seq);
    }
    void finishMotion(int seq){
        if(seq==0||motion!=seq)return;
        web.preview.finish(seq);
        boolean captured=still!=null||nativeSequence==seq;
        nativeSequence=0;
        motion=0;still=null;detachedForMotion=false;
        if(active()&&!minimized)placeGuest();
        com.winlator.cmod.widget.XServerView v=activity.getXServerView();
        if(v!=null)v.holdDesktopFrame(false);
        android.util.Log.d("DeskFrame","Motion finish "+seq+" captured="+captured+" final="+x+","+y+" "+w+"x"+h);
        if(active()){
            post(this::reframe);
            if(resizeId==currentId&&resizeW>0){removeCallbacks(sendSize);postDelayed(sendSize,420);}
        }
    }
    private void rememberSurface(){
        int id=currentId;
        if(id==0||minimized||client==null||whole||!active()||cached.size()>10)return;
        android.graphics.Rect r=new android.graphics.Rect(client);
        XServer s=activity.getXServer();
        com.winlator.cmod.widget.XServerView v=activity.getXServerView();
        if(s==null||v==null||!v.getHolder().getSurface().isValid())return;
        int sw=s.screenInfo.width,sh=s.screenInfo.height;
        int w=Math.min(r.width(),800),h=Math.max(1,w*r.height()/r.width());
        if(h>900)return;
        r.set(r.left*v.getWidth()/sw,r.top*v.getHeight()/sh,r.right*v.getWidth()/sw,r.bottom*v.getHeight()/sh);
        android.graphics.Bitmap b=android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888);
        try{
            android.view.PixelCopy.request(v,r,b,status->{
                if(status!=android.view.PixelCopy.SUCCESS){b.recycle();return;}
                DeckEngine.work.execute(()->{
                    try{if(taskIds.contains(id)&&!closed){cached.put(id,png(b));post(()->{if(active()&&(minimized||currentId!=id))web.repaint(id);});}}finally{b.recycle();}
                });
            },new android.os.Handler(Looper.getMainLooper()));
        }catch(RuntimeException bad){b.recycle();}
    }
    private final Runnable sendSize=()->resizeWine();
    private int resizeId,resizeW,resizeH;
    void requestWindowSize(int id,int width,int height){
        removeCallbacks(sendSize);
        if(id==0||width<200||height<120||width>8192||height>8192)return;
        resizeId=id;resizeW=width;resizeH=height;
        postDelayed(sendSize,420);
    }
    private void resizeWine(){
        if(!active()||whole||waiting||motion!=0||minimized||client==null||currentId!=resizeId||!activity.deckGuestReady())return;
        android.util.Log.i("DeskFrame","Resize candidate "+resizeId+" "+resizeW+"x"+resizeH);
        XServer s=activity.getXServer();if(s==null)return;
        long hwnd;int ow,oh;
        try(com.winlator.cmod.xserver.XLock lock=s.lock(XServer.Lockable.WINDOW_MANAGER,28L)){
            Window win=s.windowManager.getWindow(resizeId);
            if(win==null||!normal(win)||findApp(s.windowManager.rootWindow)!=win)return;
            Property prop=win.getProperty(Atom.getId("_NET_WM_HWND"));
            if(prop==null||prop.data.limit()<4){android.util.Log.d("DeskFrame","App has no Wine HWND");return;}
            hwnd=Integer.toUnsignedLong(prop.getInt(0));
            if(hwnd==0)return;
            // Validate Win32 visibility, caption, resize style and min/max bounds in Wine.
            android.util.Log.d("DeskFrame","Resize HWND available, property bytes="+prop.data.limit());
            int dx=Math.max(0,win.getWidth()-client.width()),dy=Math.max(0,win.getHeight()-client.height());
            float fit=Math.min(1f,Math.min((s.screenInfo.width-dx)/(float)resizeW,(s.screenInfo.height-dy)/(float)resizeH));
            ow=Math.round(resizeW*fit)+dx;oh=Math.round(resizeH*fit)+dy;
            if(ow<220||oh<150||Math.abs(win.getWidth()-ow)<12&&Math.abs(win.getHeight()-oh)<12)return;
        }catch(RuntimeException busy){return;}
        resizeW=0;
        if(activity.getWinHandler().execFile("D:\\Bench\\WinSwitch.exe","/s "+hwnd+" "+ow+" "+oh))
            android.util.Log.i("DeskFrame","Requested Wine outer size "+ow+"x"+oh+" for "+resizeId);
    }
    void focusWindow(int id){
        if(!active()||!activity.deckGuestReady()||!taskIds.contains(id))return;
        if(currentId==id){bringFront();return;}
        rememberSurface();
        XServer s=activity.getXServer();long handle=0;String exe;
        try(com.winlator.cmod.xserver.XLock lock=s.lock(XServer.Lockable.WINDOW_MANAGER,20L)){
            com.winlator.cmod.xserver.Window w=s.windowManager.getWindow(id);
            if(w==null||!normal(w))return;
            exe=w.getClassName();
            try{handle=w.getHandle();}catch(RuntimeException ignored){}
            if(!exe.matches("[a-zA-Z0-9_ .+()\\-]{1,49}"))return;
            activity.getWinHandler().bringToFront(exe,handle);
        }catch(RuntimeException ignored){return;}
        final long dest=handle;
        postDelayed(()->{
            if(!active()||!taskIds.contains(id)||currentId==id)return;
            if(dest>0 && dest<=0xffffffffL)activity.getWinHandler().exec("D:\\Bench\\WinSwitch.exe /focus "+dest);
            else if(taskIds.size()==2)activity.getWinHandler().exec("D:\\Bench\\WinSwitch.exe /cycle");
        },440);
        postDelayed(()->{if(active()&&taskIds.contains(id)&&currentId!=id){
            Toast.makeText(activity,"This window is busy. Try the full workspace.",Toast.LENGTH_SHORT).show();
        }},2300);
    }
    void cycleWindow(){
        if(!active()||!activity.deckGuestReady())return;
        if(taskIds.size()>1){
            java.util.ArrayList<Integer> list=new java.util.ArrayList<>(taskIds);
            java.util.Collections.sort(list);
            focusWindow(list.get((list.indexOf(currentId)+1)%list.size()));
        }else activity.getWinHandler().exec("D:\\Bench\\WinSwitch.exe /cycle");
    }

    void stage(String text){
        post(()->{if(active()&&waiting)web.stage(text);});
    }
    void desktopReady(){
        post(()->{
            if(!active() || framed() || !waiting)return;
            waiting=false;
            web.desktopReady();
            if(!minimized){placeGuest();activity.resumeDeckInput();}
        });
    }
    void closing(){
        if(exiting)return;
        exiting=true;
        guest.setTranslationX(-8192f);
        web.resetLaunch();
    }

    // An ICCCM close goes to this exact client. No focus switch, kill, or
    // session-wide command, even if the title belongs to a background app.
    private static boolean requestClose(Window w){
        int protocols=Atom.getId("WM_PROTOCOLS"),delete=Atom.getId("WM_DELETE_WINDOW");
        Property p=protocols>0?w.getProperty(protocols):null;
        if(delete<=0||p==null||p.data==null||w.originClient==null)return false;
        for(int i=0;i<p.data.limit()/4;i++){
            if(p.getInt(i)!=delete)continue;
            w.originClient.sendEvent(new Event(33|0x80){
                @Override public void send(short sequence,XOutputStream out) throws java.io.IOException{
                    try(XStreamLock ignored=out.lock()){
                        out.writeByte(code);out.writeByte((byte)32);out.writeShort(sequence);
                        out.writeInt(w.id);out.writeInt(protocols);
                        out.writeInt(delete);out.writeInt(0);out.writePad(12);
                    }
                }
            });
            return true;
        }
        return false;
    }
    void finishGuest(int id) {
        if(!active())return;
        if(id==0&&currentId==0&&taskIds.isEmpty()&&waiting){
            activity.cancelDeckStart();
            return;
        }
        XServer s=activity.getXServer();
        if(s==null)return;
        boolean empty=false;
        try(com.winlator.cmod.xserver.XLock ignored=s.lock(XServer.Lockable.WINDOW_MANAGER,30L)){
            Window top=findApp(s.windowManager.rootWindow);
            Window target=id==0?top:s.windowManager.getWindow(id);
            if(target==null || !normal(target)){
                // A bare Wine desktop with no application window.
                empty=id==0 && top==null && taskIds.isEmpty();
            }else if(id==0||taskIds.contains(id)){
                if(requestClose(target)){
                    requestedClose=target.id;
                    android.util.Log.i("DeskFrame","WM_DELETE_WINDOW "+target.id);
                    return;
                }
            }
        }catch(RuntimeException busy){scheduleFrame();}
        if(empty)activity.cancelDeckStart();
        else Toast.makeText(activity,"Use the program’s File menu to close this window.",Toast.LENGTH_SHORT).show();
    }

    // X11 is already tracking the real Wine windows. Recalculate on structural
    // changes only. No screenshots, polling thread or extra guest process.
    private android.graphics.Rect client;
    private boolean whole,waiting;
    private final DeskChrome chrome=new DeskChrome(this);
    private int settling;
    private long settleBy;
    private boolean waitForCaption(int id,WineFrame frame){
        if(frame.measured||frame.top==0||currentId==id)return false;
        long now=android.os.SystemClock.uptimeMillis();
        if(settling!=id){settling=id;settleBy=now+170;}
        if(now>=settleBy)return false;
        scheduleFrame();
        return true;
    }
    private String identity="";
    private final java.util.concurrent.atomic.AtomicBoolean queued=new java.util.concurrent.atomic.AtomicBoolean();
    private int attempts;
    private boolean framed(){return !"".equals(activity.getIntent().getStringExtra("deckTarget"));}
    void scheduleFrame(){
        if (!framed() || closed || !queued.compareAndSet(false,true)) return;
        postDelayed(()->{queued.set(false);reframe();},58);
    }
    void whole(boolean show) {
        whole=show; identity="";chrome.whole(show);
        if(show)flyouts.clear();
        if(show){client=null;waiting=false;web.desktopReady();if(!minimized){placeGuest();activity.resumeDeckInput();}}
        else reframe();
    }
    private static String windowTitle(Window w){
        int atom=Atom.getId("_NET_WM_NAME");
        Property title=atom>0?w.getProperty(atom):null;
        return title==null?w.getName():title.toString();
    }
    // Wine assigns a prompt its owner's window group. A titled transient
    // needs its own client area. Tooltips, menus and combo boxes stay attached.
    private static boolean ownedDialog(Window w){
        if(w.getWidth()<112||w.getHeight()<66||!w.isInputOutput())return false;
        int group=w.getWMHintsValue(Window.WMHints.WINDOW_GROUP);
        Property owner=w.getProperty(Atom.getId("WM_TRANSIENT_FOR"));
        if(group==w.id||((owner==null&&group==0)&&w.getProperty(Atom.getId("WM_PROTOCOLS"))==null))return false;
        String title=windowTitle(w);
        return !title.isEmpty() && !w.getClassName().isEmpty() && (owner!=null||group!=0||!w.attributes.isOverrideRedirect());
    }
    private static String windowType(Window w){
        int atom=Atom.getId("_NET_WM_WINDOW_TYPE");
        Property p=atom>0?w.getProperty(atom):null;
        if(p==null||p.data==null||p.data.limit()<4)return "";
        int target=p.getInt(0);
        return Atom.isValid(target)?Atom.getName(target):"";
    }
    private static boolean skipped(Window w){
        int atom=Atom.getId("_NET_WM_STATE"),flag=Atom.getId("_NET_WM_STATE_SKIP_TASKBAR");
        Property p=atom>0?w.getProperty(atom):null;
        if(p==null||flag<=0||p.data==null)return false;
        for(int i=0;i<p.data.limit()/4;i++)if(p.getInt(i)==flag)return true;
        return false;
    }
    private static boolean transientSurface(Window w){
        if(WinePopup.typed(windowType(w)))return true;
        if(!w.isApplicationWindow()||w.getParent()==null||!windowTitle(w).trim().isEmpty())return false;
        String ownerClass=w.getClassName();
        if(ownerClass.isEmpty())return false;
        // Inspect the stacking order under the same X11 manager lock, using the
        // nearest titled same-process sibling below this particular popup.
        java.util.List<Window> siblings=w.getParent().getChildren();
        for(int i=siblings.indexOf(w)-1;i>=0;i--){
            Window candidate=siblings.get(i);
            if(!candidate.attributes.isMapped()||!candidate.isInputOutput()
                    ||!ownerClass.equalsIgnoreCase(candidate.getClassName()))continue;
            if(candidate.originClient!=w.originClient &&
                    (w.getProcessId()==0||w.getProcessId()!=candidate.getProcessId()))continue;
            boolean dialog=ownedDialog(candidate);
            if(!dialog&&(!candidate.isApplicationWindow()||windowTitle(candidate).isEmpty()))continue;
            return WinePopup.anchored(w.getRootX(),w.getRootY(),w.getWidth(),w.getHeight(),
                candidate.getRootX(),candidate.getRootY(),candidate.getWidth(),candidate.getHeight(),
                dialog,w.attributes.isOverrideRedirect(),skipped(w));
        }
        return false;
    }
    static String windowHints(Window w){
        return " override="+w.attributes.isOverrideRedirect()+" type="+windowType(w)
                +" skip="+skipped(w)+" title="+windowTitle(w).length()+" anchored="+transientSurface(w);
    }
    private static boolean normal(com.winlator.cmod.xserver.Window w){
        if(!w.attributes.isMapped()||w.getWidth()<64||w.getHeight()<36)return false;
        if(!w.isApplicationWindow()&&!ownedDialog(w))return false;
        if(transientSurface(w))return false;
        switch(w.getClassName().toLowerCase(Locale.ROOT)){
            case "explorer.exe": case "tabtip.exe": case "winhandler.exe": case "services.exe": case "":return false;
            default:return true;
        }
    }
    private com.winlator.cmod.xserver.Window findApp(com.winlator.cmod.xserver.Window p){
        java.util.List<com.winlator.cmod.xserver.Window> rows=p.getChildren();
        for(int i=rows.size()-1;i>=0;i--){
            com.winlator.cmod.xserver.Window w=rows.get(i);
            if(!w.attributes.isMapped()) continue;
            if(normal(w))return w;
            if(w.getChildCount()>0){
                com.winlator.cmod.xserver.Window sub=findApp(w);
                if(sub!=null)return sub;
            }
        }
        return null;
    }
    // Active surfaces and covered-window previews must use the same origin.
    private WineFrame frameFor(Window w,String exe,XServer server){
        if(chrome.bare(w))return WineFrame.NONE;
        int width=w.getWidth(),height=w.getHeight();
        if(height<75||width<120)return WineFrame.NONE;
        if(width>=server.screenInfo.width && height>=server.screenInfo.height
                && w.getRootX()==0 && w.getRootY()==0 && !exe.startsWith("notepad"))return WineFrame.NONE;
        int edge=0;
        if(!w.isApplicationWindow()&&ownedDialog(w))edge=3;
        else switch(exe){
            case "powder.exe": case "fifteen.exe": case "mines.exe": case "orbit.exe": case "d3d11.exe":
                edge=3;break;
            case "notepad.exe": case "notepad++.exe": case "7zfm.exe": case "winefile.exe": case "taskmgr.exe":
                edge=4;break;
        }
        int dpi=DeckEngine.prefs(activity).getInt("lastWineDpi",96);
        if(edge!=0&&dpi>96&&dpi<=192)edge=Math.round(edge*dpi/96f);
        com.winlator.cmod.xserver.Drawable d=w.getContent();
        // Never map an accelerated surface or sample a stale buffer during resize.
        if(d==null||d.width!=width||d.height!=height||d.getTexture() instanceof com.winlator.cmod.renderer.GPUImage)
            return WineFrame.fallback(edge);
        return WineFrame.measure(d.getData(),d.getStridePixels(),width,height,edge);
    }
    private void reframe(){
        XServer s=activity.getXServer();
        if(!active()||motion!=0||whole||s==null||!framed())return;
        int sw=s.screenInfo.width,sh=s.screenInfo.height,id;
        WineFrame frame;
        String exe,caption;boolean dialog;
        java.util.LinkedHashSet<Integer> ids=new java.util.LinkedHashSet<>();
        android.graphics.Rect r;
        try(com.winlator.cmod.xserver.XLock lock=s.lock(12L,XServer.Lockable.WINDOW_MANAGER,XServer.Lockable.DRAWABLE_MANAGER)){
            com.winlator.cmod.xserver.Window w=findApp(s.windowManager.rootWindow);
            if(w==null){
                flyouts.clear();
                if(currentId!=0&&!identity.isEmpty()){
                    identity="";int last=currentId;
                    postDelayed(()->{
                        if(!active()||whole||last!=currentId||!identity.isEmpty())return;
                        // A save prompt can destroy itself and its owner together.
                        // The last visible surface is gone, even if the user clicked
                        // a native Yes/No button rather than the shell's close button.
                        boolean removed=requestedClose==last;
                        try(com.winlator.cmod.xserver.XLock check=s.lock(XServer.Lockable.WINDOW_MANAGER,10L)){
                            if(findApp(s.windowManager.rootWindow)!=null){scheduleFrame();return;}
                            removed=removed||s.windowManager.getWindow(last)==null;
                        }catch(RuntimeException busy){removed=false;}
                        if(removed){
                            currentId=requestedClose=0;taskIds=java.util.Collections.emptySet();cached.clear();
                            client=null;setGuestRect(0,0,0,0);
                        }
                        web.lostClient(removed);
                    },175);
                }
                return;
            }
            id=w.id;
            if(w.getParent()!=null)for(com.winlator.cmod.xserver.Window item:w.getParent().getChildren())
                if(normal(item))ids.add(item.id);
            ids.add(id);
            exe=w.getClassName().toLowerCase(Locale.ROOT);
            dialog=!w.isApplicationWindow();
            if(dialog&&chrome.recover(w,s))return;
            caption=windowTitle(w);
            int l=w.getRootX(),t=w.getRootY(),rw=w.getWidth(),rh=w.getHeight();
            frame=frameFor(w,exe,s);
            if(waitForCaption(id,frame))return;
            chrome.consider(w,frame,s);
            r=new android.graphics.Rect(l+frame.side,t+frame.top,l+rw-frame.side,t+rh-frame.side);
            // Clip the main surface to its own client. A tall submenu must never
            // enlarge the owner's HWND, change its aspect, or expose the X11 root.
            java.util.ArrayList<Window> overflow=new java.util.ArrayList<>();
            if(w.getParent()!=null){
                boolean above=false;
                for(Window other:w.getParent().getChildren()){
                    if(other==w){above=true;continue;}
                    if(!above||!other.attributes.isMapped()||!other.isInputOutput()||other.getWidth()<20||other.getHeight()<12)continue;
                    if(!other.getClassName().equalsIgnoreCase(exe)||normal(other))continue;
                    if(other.originClient!=w.originClient&&(other.getProcessId()==0||other.getProcessId()!=w.getProcessId()))continue;
                    int x=other.getRootX(),y=other.getRootY();
                    if(!r.contains(x,y,x+other.getWidth(),y+other.getHeight()))overflow.add(other);
                }
            }
            if(!flyouts.plan(overflow,r))flyouts.clear();
            if(!r.intersect(0,0,sw,sh)||r.width()<50||r.height()<20)return;
        }catch(RuntimeException ignored){if(attempts++<4)scheduleFrame();return;}
        attempts=0;
        if(caption.length()>112)caption=caption.substring(0,112);
        String key=id+"/"+r.toShortString()+"/"+caption+ids+"/"+dialog;
        if(identity.equals(key))return;
        boolean wasWaiting=waiting;identity=key;client=r;waiting=false;
        android.util.Log.i("DeskFrame","client "+exe+" "+r.toShortString()+" screen "+sw+"x"+sh+" edge="+frame.side+" top="+frame.top);
        int prior=currentId;
        taskIds=ids; currentId=id; cached.keySet().retainAll(ids);
        if(prior!=id||frame.measured)firstPaint=frame.measured?0:id;
        if(!ids.contains(requestedClose))requestedClose=0;
        web.viewport(id,exe,caption,r.width(),r.height(),ids,dialog);
        if(prior!=id){launchGrace=0;if(ids.contains(prior))dirtyWindow(prior);}
        if(prior!=id)postDelayed(()->{if(currentId==id&&active()){rememberSurface();web.checkDxvk();}},2250);
        if(!minimized){placeGuest();if(wasWaiting)activity.resumeDeckInput();}
    }
    boolean contains(float px,float py){return !minimized&&px>=x&&px<x+w&&py>=y&&py<y+h;}
    private void fitScene(int width,int height){
        XServer s=activity.getXServer();
        View draw=activity.getXServerView(),touch=activity.deckPad();
        if(s==null||draw==null||touch==null||width<1||height<1)return;
        int sw=s.screenInfo.width,sh=s.screenInfo.height;
        // Use a bounded render target. Android applies the same matrix to touch
        // dispatch and the surface, including after dragging or resizing a window.
        android.graphics.Rect crop=client;
        int factor=sw<=640 && sh<=520?2:1;
        if(crop!=null && crop.width()==sw&&crop.height()==sh)crop=null;
        int vw=crop==null?width:sw*factor,vh=crop==null?height:sh*factor;
        float scale=crop==null?1f:Math.min((float)width/crop.width(),(float)height/crop.height())/factor;
        float dx=crop==null?0:(width-(crop.left+crop.right)*factor*scale)/2f;
        float dy=crop==null?0:(height-(crop.top+crop.bottom)*factor*scale)/2f;
        for(View view:new View[]{draw,touch}){
            ViewGroup.LayoutParams lp=view.getLayoutParams();
            if(lp==null) continue;
            if(lp.width!=vw||lp.height!=vh){lp.width=vw;lp.height=vh;view.setLayoutParams(lp);}
            view.setPivotX(0);view.setPivotY(0);
            view.setScaleX(scale);view.setScaleY(scale);
            view.setTranslationX(dx);view.setTranslationY(dy);
            if(view==draw)view.setClipBounds(crop==null?null:new android.graphics.Rect(
                    crop.left*factor,crop.top*factor,crop.right*factor,crop.bottom*factor));
        }
    }


    void dispose() {
        closed = true; flyouts.cancel();flyouts.clear(); chrome.clear(); finishMotion(motion); cached.clear();taskIds=java.util.Collections.emptySet();
        if(!web.returnHome(this)){removeView(web);web.destroy();}
    }
}
