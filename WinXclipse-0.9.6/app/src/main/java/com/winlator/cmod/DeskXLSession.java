package com.winlator.cmod;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.winlator.cmod.DeskXLWire.*;

/** One blocking worker per window. Input is sequenced, bounded and never polled at idle. */
final class DeskXLSession {
    enum State { NEW, OPENING, READY, STOPPING, CLOSED, FAILED }
    interface Launcher { Process start(Context context,File directory) throws Exception; }
    interface Listener {
        void frame(DeskXLSession sender,DeskXLFiles.Document doc,Event event,Frame frame,String warning);
        void stopped(DeskXLSession sender,Diagnostic diagnostic);
    }
    static final class Diagnostic {
        final State state;
        final String phase,message;
        final int exitCode,exchanges,maxSampledLuaBytes;
        final long elapsedMillis;
        final boolean cleaned,timedOut;
        Diagnostic(DeskXLSession s,String phase,String message,int exitCode,boolean cleaned) {
            state=s.state; this.phase=phase; this.message=message; this.exitCode=exitCode;
            exchanges=s.sequence; maxSampledLuaBytes=s.peakLua; timedOut=s.timedOut; this.cleaned=cleaned;
            elapsedMillis=SystemClock.elapsedRealtime()-s.started;
        }
    }
    private static final Semaphore CAPACITY=new Semaphore(1);
    private static final ScheduledThreadPoolExecutor TIMER=new ScheduledThreadPoolExecutor(1,job -> {
        Thread thread=new Thread(job,"Lite XL timeout");
        thread.setDaemon(true);
        return thread;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }
    private final Handler ui=new Handler(Looper.getMainLooper());
    private volatile Activity owner;
    private final Listener listener;
    private final Launcher launcher;
    private final String location,listing;
    private final ArrayDeque<Event> queue=new ArrayDeque<>();
    private final Semaphore pendingFrames=new Semaphore(2);
    private final long timeoutMs;
    private volatile State state=State.NEW;
    private volatile Process child;
    private volatile boolean cancelled,timedOut,dead;
    private volatile Thread worker;
    private DataInputStream source;
    private OutputStream sink;
    private int width,height,sequence,peakLua;
    private long started;
    DeskXLSession(Activity owner,String path,Listener listener,Launcher launcher,long timeoutMs) {
        this(owner,path,null,listener,launcher,timeoutMs);
    }
    DeskXLSession(Activity owner,String path,String listing,Listener listener,Launcher launcher,long timeoutMs) {
        this.owner=owner; location=path; this.listing=listing; this.listener=listener;
        this.launcher=launcher; this.timeoutMs=timeoutMs;
    }
    void useActivity(Activity active) { owner=active; }
    State state() { return state; }
    synchronized void start(int w,int h) {
        if(state!=State.NEW) throw new IllegalStateException();
        state=State.OPENING;
        started=SystemClock.elapsedRealtime();
        queue.add(new Event(VIEW,w,h));
        worker=new Thread(this::run,"Lite XL window");
        worker.setDaemon(true);
        worker.start();
    }

    synchronized boolean offer(Event event) {
        if(cancelled || dead || (state!=State.READY && state!=State.OPENING)) return false;
        if(event.op==ACK || event.op==CLOSE || event.op<VIEW || event.op>SELECT) return false;
        if(event.op==SCROLL) event=new Event(SCROLL,clamp(event.a),clamp(event.b));
        Event tail=queue.peekLast();
        if(tail!=null && tail.op==event.op) {
            if(event.op==VIEW || event.op==DRAG) queue.removeLast();
            if(event.op==SCROLL) {
                queue.removeLast();
                event=new Event(SCROLL,clamp(tail.a+event.a),clamp(tail.b+event.b));
            }
        }
        if(queue.size()>=64) return false;
        queue.addLast(event);
        notifyAll();
        return true;
    }
    private static int clamp(int x) { return Math.min(4096,Math.max(-4096,x)); }
    /** Clean shutdown after a caller-confirmed close. */
    synchronized void finish() {
        if(state==State.OPENING || state==State.READY) {
            state=State.STOPPING;
            queue.addLast(new Event(CLOSE));
            notifyAll();
        }
    }
    /** Forced teardown only for a destroyed host. Never called as a user save. */
    synchronized void abort() {
        if(state==State.CLOSED || state==State.FAILED || cancelled) return;
        cancelled=true;
        queue.clear();
        notifyAll();
        Process process=child;
        if(process!=null) TIMER.execute(() -> kill(process));
        if(worker!=null) worker.interrupt();
    }
    private synchronized Event next() throws InterruptedException,IOException {
        while(queue.isEmpty() && !cancelled && !dead) wait();
        if(cancelled) throw new InterruptedException();
        if(dead) throw new IOException("The editor process ended.");
        return queue.removeFirst();
    }
    private synchronized void markDead() { dead=true; notifyAll(); }
    private static void kill(Process p) {
        try { if(p.isAlive()) p.destroyForcibly(); } catch(RuntimeException ignored) {}
    }
    private Frame exchange(Event event) throws IOException {
        Process current=child;
        AtomicBoolean done=new AtomicBoolean();
        ScheduledFuture<?> clock=TIMER.schedule(() -> {
            if(done.compareAndSet(false,true)) { timedOut=true; kill(current); }
        },timeoutMs,TimeUnit.MILLISECONDS);
        try {
            if(event.op==VIEW) { width=event.a; height=event.b; }
            event.write(sink,++sequence);
            Frame reply=new Frame(source,sequence,event.op,width,height);
            if(!done.compareAndSet(false,true)) throw new IOException("Editor timed out.");
            peakLua=Math.max(peakLua,reply.heap);
            return reply;
        } finally {
            done.set(true);
            clock.cancel(false);
        }
    }
    private void publish(DeskXLFiles.Document doc,Event event,Frame reply,String warning) throws InterruptedException {
        pendingFrames.acquire();
        if(!ui.post(() -> {
            try { if(!cancelled) listener.frame(this,doc,event,reply,warning); }
            finally { pendingFrames.release(); }
        })) pendingFrames.release();
    }
    private static boolean remove(Path path) {
        if(path==null) return true;
        try { Files.deleteIfExists(path); return true; }
        catch(Exception e) { return false; }
    }
    private static boolean cleanup(Path in,Path out,Path dir) {
        // A killed process can briefly hold the session directory on the host.
        // Retry only our exact slots. Never enumerate or remove unknown files.
        for(int i=0;i<4;i++) {
            if(remove(in) & remove(out) & remove(dir)) return true;
            if(i<3) try { Thread.sleep(25L<<i); }
            catch(InterruptedException ignored) { /* Teardown still owns these two files. */ }
        }
        return false;
    }
    private void run() {
        int rc=-1;
        boolean held=false;
        Path dir=null,in=null,out=null;
        String phase="capacity",failure=null;
        try {
            held=CAPACITY.tryAcquire();
            if(!held) throw new IOException("Close Lite XL before opening another window.");
            phase="open";
            dir=Files.createTempDirectory(DeskXLBinary.root(owner),"xl-");
            in=dir.resolve("Document.txt"); out=dir.resolve("Output.txt");
            DeskXLFiles.Document doc=new DeskXLFiles(owner).open(location,listing,in);
            if(cancelled) throw new InterruptedException();
            phase="launch";
            Process process=launcher.start(owner.getApplicationContext(),dir.toFile());
            child=process;
            if(cancelled) throw new InterruptedException();
            source=new DataInputStream(new BufferedInputStream(process.getInputStream()));
            sink=new BufferedOutputStream(process.getOutputStream());
            Thread monitor=new Thread(() -> {
                try { process.waitFor(); markDead(); }
                catch(InterruptedException e) { Thread.currentThread().interrupt(); }
            },"Lite process");
            monitor.setDaemon(true);
            monitor.start();
            while(!cancelled) {
                phase="exchange";
                Event event=next();
                Frame reply=exchange(sequence==0 && event.op==VIEW?event.caption(doc.name()):event);
                if(sequence==1) {
                    Files.delete(in);
                    synchronized(this) { if(state==State.OPENING) state=State.READY; }
                }
                if(event.op==CLOSE) {
                    phase="shutdown";
                    if(!process.waitFor(750,TimeUnit.MILLISECONDS) || process.exitValue()!=0)
                        throw new IOException("Editor did not close cleanly.");
                    break;
                }
                String warning=null;
                if(event.op==SAVE) {
                    if(reply.code==STAGED) {
                        phase="commit";
                        boolean saved=false;
                        try {
                            if(cancelled) throw new InterruptedException();
                            doc=new DeskXLFiles(owner).commit(doc,out,reply.bytes,event.copyName);
                            saved=true;
                        } catch(IOException error) {
                            warning=error.getMessage();
                            if(warning==null || warning.length()>200) warning="Couldn't save the document.";
                        } catch(org.json.JSONException | RuntimeException error) {
                            warning="Couldn't confirm the saved document. Check the file before retrying.";
                        } finally { remove(out); }
                        phase=saved?"acknowledge":"decline";
                        Event ack=new Event(ACK,saved?1:0,0);
                        reply=exchange(saved?ack.caption(doc.name()):ack);
                        if(reply.code!=(saved?SAVED:DECLINED) || saved && reply.dirty())
                            throw new IOException("Unexpected save acknowledgment.");
                    } else {
                        remove(out);
                        warning="Couldn't stage the file. Check free space.";
                    }
                }
                publish(doc,event,reply,warning);
            }
        } catch(Exception error) {
            if(!cancelled) {
                if(timedOut) failure="Lite XL stopped responding.";
                else if(("capacity".equals(phase) || "open".equals(phase)) && error instanceof IOException)
                    failure=error.getMessage();
                else if("launch".equals(phase)) failure="Couldn't start the verified ARM64 editor.";
                else if("acknowledge".equals(phase)) failure="File saved. The editor stopped before confirming.";
                else failure="Lite XL stopped. Unsaved changes may be lost.";
                if(failure==null || failure.length()>200) failure="Couldn't open the document.";
            }
        } finally {
            Thread.interrupted();
            Process p=child;
            if(p!=null) {
                kill(p);
                try { if(p.waitFor(750,TimeUnit.MILLISECONDS)) rc=p.exitValue(); }
                catch(InterruptedException ignored) { Thread.currentThread().interrupt(); }
                try { p.getInputStream().close(); } catch(Exception ignored) {}
                try { p.getOutputStream().close(); } catch(Exception ignored) {}
                try { p.getErrorStream().close(); } catch(Exception ignored) {}
            }
            child=null;
            boolean clean=cleanup(in,out,dir);
            if(held) CAPACITY.release();
            synchronized(this) {
                queue.clear();
                state=failure==null ? State.CLOSED : State.FAILED;
            }
            Diagnostic diagnostic=new Diagnostic(this,phase,failure,rc,clean);
            ui.post(() -> listener.stopped(this,diagnostic));
        }
    }
}
