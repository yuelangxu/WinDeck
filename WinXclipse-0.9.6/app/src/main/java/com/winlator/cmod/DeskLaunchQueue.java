package com.winlator.cmod;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.Locale;

/** Owned by the UI thread of the desktop that moves between activities. */
abstract class DeskLaunchQueue {
    static final int LIMIT=8, PARALLEL=2;
    static final long WAIT_MS=45000L, WINDOW_MS=15000L;

    static final class Job {
        final int id;
        final String source, key, revision;
        String target;
        boolean preparing, sent;
        volatile boolean retired, onWire;
        Runnable timeout;
        long deadlineMs, remainingMs = -1L;
        volatile File ticket;
        Job(int id,String source,boolean file){this(id,source,file,null);}
        Job(int id,String source,boolean file,String revision){
            this.id=id;
            this.revision=revision;
            this.source=source;
            key=(file?source:storageKey(source)).toLowerCase(Locale.ROOT);
            target=file?null:source;
        }
        String name(){return source.substring(source.lastIndexOf('/')+1);}
        boolean matches(String exe){
            if(!sent||!onWire)return false;
            String name=target.substring(target.lastIndexOf('/')+1);
            return (name.toLowerCase(Locale.ROOT).endsWith(".msi")?"msiexec.exe":name).equalsIgnoreCase(exe);
        }
    }

    // One short-lived FIFO sender. Slow Unicode ticket writes cannot be overtaken
    // by a later ASCII send. Never run an overflow request on the calling thread.
    static final ThreadPoolExecutor sender=new ThreadPoolExecutor(0,1,10L,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(LIMIT),r->new Thread(r,"WinDeck-Launch"));
    interface Wire { boolean exec(String file,String args); }
    static boolean transmit(Job job,File library,Wire wire) throws IOException {
        if(job.retired)return false;
        String path=(job.target.startsWith("C:/")?job.target:"D:/"+job.target).replace('/','\\');
        if(!DeskLaunch.valid(path))return false;
        if(DeskLaunch.needsTicket(path)){
            File file=DeskLaunch.ticket(library,path);
            job.ticket=file;
            if(job.retired){file.delete();return false;}
            return wire.exec("D:\\Bench\\WinSwitch.exe","/run "+file.getName().substring(0,20));
        }
        if(path.toLowerCase(Locale.ROOT).endsWith(".msi"))
            return wire.exec("msiexec.exe","/i \""+path+"\"");
        return wire.exec(path,"");
    }
    abstract void discard(File file);
    private static String storageKey(String path){
        return path.startsWith("C:/")?"system/"+path.substring(3):"library/"+path;
    }
    private final ArrayList<Job> jobs=new ArrayList<>();
    private int serial;
    private boolean suspended;
    private String initial, initialSource;
    abstract boolean attached();
    abstract boolean ready();
    abstract void openFirst(String target);
    abstract void prepareFile(Job job);
    abstract void dispatch(Job job);
    abstract void show(ArrayList<Job> jobs);
    // Only accepted UI requests may nominate an eventual foreground change.
    // A canceled job, a stale map or a timeout never calls opened().
    void requested(Job job) {}
    void opened(Job job,boolean foreground) {}
    abstract void warn(String text);
    abstract void timer(Runnable action,long delay);
    abstract void clearTimer(Runnable action);

    final boolean pending(){return !jobs.isEmpty();}
    final boolean starting(){return initial!=null;}
    final void starting(String target){
        initial=target==null?"":storageKey(target).toLowerCase(Locale.ROOT);
    }
    final void visible(){
        initial=initialSource=null;
        pump();
    }
    final void add(String source,boolean file){add(source,file,null);}
    final void add(String source,boolean file,String revision){
        Job job=new Job(++serial,source,file,revision);
        if(job.key.equals(initial)||job.key.equals(initialSource))return;
        for(Job prior:jobs)if(prior.key.equals(job.key)){requested(prior);return;}
        if(jobs.size()>=LIMIT){warn("Launch queue full. Wait for a window or cancel a queued program.");return;}
        jobs.add(job);
        requested(job);
        arm(job,WAIT_MS);
        show(jobs);
        pump();
    }
    long now(){return System.nanoTime()/1_000_000L;}
    private void disarm(Job job){
        if(job.timeout!=null)clearTimer(job.timeout);
        job.timeout=null;
        job.remainingMs=-1;
    }
    private void arm(Job job,long delay){
        disarm(job);
        if(suspended){job.remainingMs=delay;return;}
        job.deadlineMs=now()+delay;
        job.timeout=new Runnable(){
            @Override public void run(){
                if(job.timeout!=this || suspended || job.retired)return;
                fail(job,job.sent?"No matching window yet. Check Windows before retrying.":
                        "Windows is still starting. Open the program again when ready.");
            }
        };
        timer(job.timeout,delay);
    }
    // Keep each timeout's remaining budget. Pausing cannot extend it.
    final void suspend(boolean value){
        if(suspended==value)return;
        suspended=value;
        long stamp=now();
        for(Job job:jobs){
            if(value){
                if(job.timeout==null)continue;
                long left=Math.max(0L,job.deadlineMs-stamp);
                disarm(job);
                job.remainingMs=left;
            }else if(job.remainingMs>=0)arm(job,job.remainingMs);
        }
        if(!value)pump();
    }
    private void retire(Job job){
        job.retired=true;
        if(job.ticket!=null)discard(job.ticket);
        jobs.remove(job);
        if(jobs.isEmpty())lastSent=0;
        disarm(job);
    }
    final void reset(){
        suspended=false;
        initial=initialSource=null;
        for(Job j:new ArrayList<>(jobs))retire(j);
        show(jobs);
    }
    final void cancel(int id){
        for(Job j:jobs)if(j.id==id&&!j.sent){retire(j);show(jobs);pump();return;}
    }
    final void fail(Job j,String reason){
        if(j.retired)return;
        retire(j);show(jobs);warn(reason);pump();
    }
    final void prepared(Job j,String path){
        if(j.retired)return;
        if(path==null){fail(j,"Could not prepare this program.");return;}
        j.target=path;
        j.preparing=false;
        arm(j,WAIT_MS);
        pump();
    }
    // A new window is evidence, not a process receipt. Never use a focus change
    // or an old timeout to clear a newer request with the same path.
    final void mapped(String exe,int through){mapped(exe,through,true);}
    final void mapped(String exe,int through,boolean presentable){
        for(Job j:jobs)if(j.id<=through&&j.matches(exe)){
            retire(j);
            opened(j,presentable&&!suspended);
            show(jobs);pump();return;
        }
    }
    private volatile int lastSent;
    final int watermark(){return lastSent;}
    final void pump(){
        if(suspended||jobs.isEmpty()||starting()||(attached()&&!ready()))return;
        int slots=PARALLEL;
        for(Job j:jobs){
            if(j.sent){slots--;continue;}
            if(slots==0||j.preparing)return;
            if(j.target==null){
                j.preparing=true;
                // A verified local copy may legitimately exceed the startup deadline.
                if(!attached())disarm(j);
                show(jobs);prepareFile(j);return;
            }
            if(!attached()){
                retire(j);show(jobs);
                openFirst(j.target);
                if(starting())initialSource=j.key;
                else if(pending())reset(); // The normal retry/permission dialog owns the first request.
                return;
            }
            slots--;
            j.sent=true;
            arm(j,WINDOW_MS);
            lastSent=j.id;
            show(jobs);
            dispatch(j); // serial worker, asynchronous completion only
        }
    }
}
