package com.winlator.cmod;

import android.util.Log;
import com.winlator.cmod.xserver.Atom;
import com.winlator.cmod.xserver.Property;
import com.winlator.cmod.xserver.Window;
import com.winlator.cmod.xserver.XServer;
import com.winlator.cmod.xserver.XLock;

import java.io.DataInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** One initial style request per Wine window and at most one retry after a lost foreground. */
final class DeskChrome {
    private static final int ERROR_NOT_FOUND=1168;
    private final DeskHost host;
    private final ConcurrentHashMap<Integer,Entry> entries=new ConcurrentHashMap<>();
    private boolean whole;
    private Window recovering;
    private long recoveryEnd;
    boolean recover(Window win,XServer s) {
        int x=win.getRootX(),y=win.getRootY(),width=win.getWidth(),height=win.getHeight();
        if(whole||width>s.screenInfo.width||height>s.screenInfo.height)return false;
        if(x>=0&&y>=0&&x+width<=s.screenInfo.width&&y+height<=s.screenInfo.height){
            if(recovering==win)recovering=null;
            return false;
        }
        if(win==recovering)return android.os.SystemClock.uptimeMillis()<recoveryEnd;
        long handle=hwnd(win);
        if(handle==0||!host.activity.deckGuestReady())return false;
        recovering=win;
        recoveryEnd=android.os.SystemClock.uptimeMillis()+2300;
        host.post(()->{
            if(whole||recovering!=win||!host.activity.deckGuestReady())return;
            if(host.activity.getWinHandler().execFile(WineFrameReply.EXE,"/p "+handle)){
                Log.i("DeskFrame","Moving clipped Wine dialog into the workspace");
                host.postDelayed(host::scheduleFrame,2310);
            }else{recoveryEnd=0;host.scheduleFrame();}
        });
        return true;
    }
    private static final class Entry {
        final Window window;
        final long handle;
        final int expectedW,expectedH;
        volatile boolean bare,pending,retryOnMeasure;
        boolean retried;
        Entry(Window w,long hwnd,WineFrame frame) {
            window=w; handle=hwnd;
            expectedW=w.getWidth()-frame.side*2;
            expectedH=w.getHeight()-frame.top-frame.side;
        }
    }
    DeskChrome(DeskHost host){this.host=host;}

    private static long hwnd(Window w){
        int atom=Atom.getId("_NET_WM_HWND");
        Property prop=atom>0?w.getProperty(atom):null;
        return prop==null||prop.data.limit()<4?0:Integer.toUnsignedLong(prop.getInt(0));
    }

    // Called under the same X locks as DeskHost.frameFor, including preview reads.
    boolean bare(Window w) {
        Entry e=entries.get(w.id);
        if(e==null || e.window!=w || e.handle!=hwnd(w))return false;
        // The new X geometry can arrive a few milliseconds ahead of the receipt.
        return e.bare || (e.pending && Math.abs(e.expectedW-w.getWidth())<=3
                && Math.abs(e.expectedH-w.getHeight())<=3);
    }
    void consider(Window w,WineFrame frame,XServer server) {
        if(!frame.measured || whole || !w.isApplicationWindow())return;
        long handle=hwnd(w);
        if(handle==0)return;
        Entry old=entries.get(w.id);
        if(old!=null && old.window==w && old.handle==handle){
            // Only a measured foreground candidate may consume the single retry.
            if(old.retryOnMeasure && !old.pending && !old.bare){
                old.retryOnMeasure=false;
                host.post(()->send(old,false));
            }
            return;
        }
        for(Entry e:entries.values())if(server.windowManager.getWindow(e.window.id)!=e.window)
            entries.remove(e.window.id,e);
        if(entries.size()>=64)return;
        Entry e=new Entry(w,handle,frame);
        entries.put(w.id,e);
        host.post(()->send(e,false));
    }
    void whole(boolean show) {
        whole=show;
        for(Entry e:entries.values()){
            if(e.pending)continue;
            if(show && e.bare)send(e,true);
            else if(!show && !e.bare)entries.remove(e.window.id,e);
        }
    }
    void clear(){recovering=null;entries.clear();}

    private void send(Entry e,boolean restore) {
        XServer s=host.activity.getXServer();
        if(s==null || entries.get(e.window.id)!=e || e.pending || e.bare!=restore || whole!=restore)return;
        if(!host.activity.deckGuestReady()){
            entries.remove(e.window.id,e);
            return;
        }
        try(XLock ignored=s.lock(XServer.Lockable.WINDOW_MANAGER,15L)){
            if(s.windowManager.getWindow(e.window.id)!=e.window || hwnd(e.window)!=e.handle){
                entries.remove(e.window.id,e);return;
            }
        }catch(RuntimeException busy){host.postDelayed(()->send(e,restore),120);return;}
        String nonce=UUID.randomUUID().toString().replace("-","").substring(0,14);
        String args=WineFrameReply.command(e.handle,restore,nonce);
        if(!host.activity.getWinHandler().execFile(WineFrameReply.EXE,args))return;
        e.pending=true;
        Log.i("DeskChrome","request xid="+e.window.id+" hwnd="+e.handle+" restore="+restore);
        File dir=new File(DeskWorkspace.library(host.activity),".launch");
        File file=new File(dir,nonce+".frame");
        // Bound the wait and leave the UI, X11 and shared file I/O queues free.
        new Thread(()->{
            WineFrameReply reply=null;
            try{
                for(int delay:new int[]{40,60,85,120,160,220,300,450,650,940,1400,2200,3000}){
                    Thread.sleep(delay);
                    if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))continue;
                    try(DataInputStream in=new DataInputStream(Files.newInputStream(file.toPath(),LinkOption.NOFOLLOW_LINKS))){
                        byte[] buf=new byte[WineFrameReply.SIZE];
                        in.readFully(buf);
                        if(in.read()!=-1)break;
                        reply=new WineFrameReply(buf,e.handle,restore);
                    }finally{file.delete();}
                    break;
                }
            }catch(Exception bad){Log.w("DeskChrome","Invalid frame receipt",bad);}
            WineFrameReply result=reply;
            host.post(()->complete(e,restore,result));
        },"WinDeck-frame").start();
    }

    private void complete(Entry e,boolean restore,WineFrameReply result) {
        if(entries.get(e.window.id)!=e)return;
        boolean ok=result!=null && result.error==0;
        Log.i("DeskChrome","xid="+e.window.id+" restore="+restore+(result==null?" timeout":
                " error="+result.error+" "+result.before+" -> "+result.after));
        if(ok)e.bare=!restore;
        e.pending=false;
        // A fast foreground switch may have invalidated the helper's first style request.
        // Recheck via the normal foreground scan. Never change a background window here.
        if(!restore && !whole && !e.retried && result!=null && result.error==ERROR_NOT_FOUND){
            e.retried=true;
            host.postDelayed(()->{
                if(entries.get(e.window.id)!=e || whole || e.pending || e.bare)return;
                e.retryOnMeasure=true;
                host.scheduleFrame();
            },350);
        }
        if(ok && e.bare && whole)send(e,true);
        if(ok && !e.bare && !whole)entries.remove(e.window.id,e);
        host.dirtyWindow(e.window.id);
        host.scheduleFrame();
    }
}
