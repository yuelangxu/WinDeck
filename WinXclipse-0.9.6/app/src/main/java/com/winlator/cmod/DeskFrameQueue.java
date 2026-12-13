package com.winlator.cmod;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Optional snapshots, independent of application execution and native frame rendering.
 * The executor gets a single drain command, never a chain of stale bitmaps. Transfer of
 * an owned copy is unconditional, including rejection. A borrowed bitmap is never recycled.
 */
final class DeskFrameQueue {
    static final int MAX_WAITING=4, MAX_BYTES=8*1024*1024;
    private final Executor work,main;
    private final LinkedHashMap<String,Frame> waiting=new LinkedHashMap<>();
    private boolean scheduled,closed;
    private int bytes;
    private Frame active;
    /** Exactly one volatile read on the IO thread pairs the immutable bytes with their request. */
    static final class Image {
        final int seq;
        final byte[] bytes;
        Image(int seq,byte[] data){this.seq=seq;bytes=data;}
        static byte[] read(Image current,int wanted){
            return current!=null&&current.seq==wanted?current.bytes:null;
        }
    }
    private static final class Frame {
        final Bitmap bitmap;
        final boolean own,urgent;
        final String key;
        final int size;
        final Consumer<byte[]> ready;
        volatile boolean cancelled;
        Frame(String key,Bitmap b,int size,boolean own,boolean urgent,Consumer<byte[]> ready){
            this.key=key;bitmap=b;this.size=size;this.own=own;this.urgent=urgent;this.ready=ready;
        }
        void release(){if(own&&!bitmap.isRecycled())bitmap.recycle();}
    }

    DeskFrameQueue(){
        Handler ui=new Handler(Looper.getMainLooper());
        work=DeskWorkers.PREVIEW;
        main=r->{if(!ui.post(r))throw new java.util.concurrent.RejectedExecutionException();};
    }
    DeskFrameQueue(Executor work,Executor main){this.work=work;this.main=main;}
    synchronized int queued(){return waiting.size();}
    synchronized int pendingBytes(){return bytes;}
    synchronized void cancel(String key){
        if(active!=null&&active.key.equals(key))active.cancelled=true;
        Frame old=waiting.remove(key);
        if(old!=null){bytes-=old.size;old.release();}
    }
    synchronized void clear(){
        if(active!=null)active.cancelled=true;
        for(Frame f:waiting.values())f.release();
        waiting.clear();bytes=0;
    }
    synchronized void close(){closed=true;clear();}
    /** Called on the UI thread. Urgent motion fallbacks outrank background snapshots. */
    void submit(String key,Bitmap bitmap,boolean owned,boolean urgent,Consumer<byte[]> ready){
        if(bitmap==null||bitmap.isRecycled())return;
        boolean launch=false;
        int size=bitmap.getAllocationByteCount();
        synchronized(this){
            cancel(key);
            if(closed||size<=0||size>MAX_BYTES){if(owned)bitmap.recycle();return;}
            while(waiting.size()>=MAX_WAITING||bytes+size>MAX_BYTES){
                Frame evict=null;
                for(Frame f:waiting.values())if(!f.urgent){evict=f;break;}
                if(evict==null){
                    if(!urgent){if(owned)bitmap.recycle();return;}
                    evict=waiting.values().iterator().next();
                }
                cancel(evict.key);
            }
            waiting.put(key,new Frame(key,bitmap,size,owned,urgent,ready));bytes+=size;
            if(!scheduled){scheduled=true;launch=true;}
        }
        if(launch)dispatch();
    }
    private void dispatch(){
        try{work.execute(this::encodeNext);}
        catch(RuntimeException|OutOfMemoryError rejected){
            synchronized(this){scheduled=false;clear();}
            Log.w("DeskFrame","Preview worker unavailable");
        }
    }
    private synchronized Frame take(){
        if(waiting.isEmpty()){scheduled=false;return null;}
        Frame first=null;
        for(Frame f:waiting.values()){
            if(first==null||f.urgent)first=f;
            if(f.urgent)break;
        }
        active=waiting.remove(first.key);bytes-=active.size;
        return active;
    }
    private void encodeNext(){
        Frame f=take();if(f==null)return;
        byte[] data=null;
        try{
            if(!f.cancelled&&!f.bitmap.isRecycled()){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                boolean ok=f.bitmap.compress(f.urgent?Bitmap.CompressFormat.JPEG:Bitmap.CompressFormat.PNG,
                        f.urgent?88:100,out);
                if(ok&&!f.cancelled&&out.size()>0&&out.size()<=MAX_BYTES)data=out.toByteArray();
            }
        }catch(RuntimeException|OutOfMemoryError failure){
            Log.w("DeskFrame","Skipped optional preview");
        }finally{f.release();}
        byte[] result=data;
        try{main.execute(()->publish(f,result));}
        catch(RuntimeException|OutOfMemoryError stopped){
            synchronized(this){active=null;scheduled=false;clear();}
        }
    }
    private void publish(Frame f,byte[] data){
        boolean more;
        synchronized(this){
            if(active!=f)return;
            active=null;
            more=scheduled=!closed&&!waiting.isEmpty();
        }
        try{
            if(!f.cancelled&&data!=null)f.ready.accept(data);
        }catch(RuntimeException|OutOfMemoryError unavailable){
            Log.w("DeskFrame","Preview consumer unavailable");
        }finally{if(more)dispatch();}
    }
}

