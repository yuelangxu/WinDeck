package com.winlator.cmod;

import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Desktop files may be changed outside the shell, for example by a Windows
 * Save As dialog. Only subscribe to D:\Desktop and the visible Explorer
 * folder. Observers never transfer an event filename or request permission.
 */
final class DeskDirectoryWatch {
    interface Directory { File resolve(String route) throws IOException; }
    interface Listener { void changed(boolean desktop,String route); }
    interface Backend { Runnable observe(File directory,Runnable change); }
    interface Ui { void later(Runnable task,long delay); }
    private final Executor files;
    private final Ui ui;
    private final Listener listener;
    private final Backend backend;
    private static final int MASK=FileObserver.CREATE|FileObserver.CLOSE_WRITE|FileObserver.MOVED_TO|
            FileObserver.MOVED_FROM|FileObserver.DELETE|FileObserver.MOVE_SELF|FileObserver.DELETE_SELF;

    // UI state. One resolver per visible host, including after a Wine handoff.
    private Directory resolver;
    private String folder="";
    private volatile long revision;
    private boolean closed;

    // These subscriptions are installed and released in order on FILES.
    private Subscription home,open;
    private volatile String alias="";
    private final class Subscription {
        final File dir;
        final String route;
        private final AtomicBoolean scheduled=new AtomicBoolean();
        private volatile boolean retired;
        private Runnable stop;
        Subscription(File dir,String route){this.dir=dir;this.route=route;}
        void signal(){
            if(retired||!scheduled.compareAndSet(false,true))return;
            ui.later(()->{
                scheduled.set(false);
                if(retired||closed||resolver==null)return;
                boolean desktop=route.isEmpty();
                if(!desktop&&!route.equals(folder))return;
                String shown=desktop?alias:route;
                listener.changed(desktop,folder.equals(shown)?shown:"");
            },160);
        }
        void release(){
            retired=true;
            if(stop!=null)try{stop.run();}catch(RuntimeException ignored){}
        }
    }
    DeskDirectoryWatch(Listener listener){
        this(DeskWorkers.FILES,new Handler(Looper.getMainLooper())::postDelayed,
                DeskDirectoryWatch::observeDirectory,listener);
    }
    DeskDirectoryWatch(Executor files,Ui ui,Backend backend,Listener listener){
        this.files=files;this.ui=ui;this.backend=backend;this.listener=listener;
    }
    @SuppressWarnings("deprecation") // Android 8 also supports this constructor.
    private static Runnable observeDirectory(File dir,Runnable signal){
        FileObserver observer=new FileObserver(dir.getPath(),MASK){
            @Override public void onEvent(int event,String child){
                if((event&MASK)!=0&&(child==null||!child.startsWith(".")))signal.run();
            }
        };
        observer.startWatching();
        return observer::stopWatching;
    }
    void visible(Directory value){
        if(closed||resolver==value)return;
        resolver=value;reconcile(true);
    }
    void folder(String requested){
        String next=requested!=null&&requested.length()<=4096&&
                requested.matches("(?:desktop|library|system|documents|downloads|shared)(?:/[^\\p{Cntrl}]+)?")?requested:"";
        if(closed||folder.equals(next))return;
        folder=next;
        if(resolver!=null)reconcile(false);
    }
    void close(){
        if(closed)return;
        closed=true;resolver=null;folder="";reconcile(true);
    }
    private Subscription listen(File directory,String route){
        if(directory==null)return null;
        Subscription watch=new Subscription(directory,route);
        try {watch.stop=backend.observe(directory,watch::signal);return watch;}
        catch(RuntimeException unavailable){watch.release();return null;}
    }
    private static File safe(Directory resolver,String route){
        try{return resolver.resolve(route);}
        catch(IOException|RuntimeException unavailable){return null;}
    }
    private void reconcile(boolean lifecycle){
        final long ticket=++revision;
        final Directory active=resolver;
        final String route=folder;
        files.execute(()->{
            // Never skip teardown: Android associates a watch with an inode.
            if(ticket!=revision&&active!=null)return;
            if(open!=null){open.release();open=null;}
            alias="";
            if(home!=null&&(lifecycle||active==null)){home.release();home=null;}
            if(active==null)return;
            boolean resuming=home==null;
            if(home==null)home=listen(safe(active,"desktop"),"");
            if(!route.isEmpty()){
                File directory=safe(active,route);
                if(home!=null&&home.dir.equals(directory))alias=route;
                else open=listen(directory,route);
            }
            // Reconcile edits while hidden without waiting for a subsequent write.
            if(resuming&&home!=null)home.signal();
            if(resuming&&open!=null)open.signal();
        });
    }
}

