package com.winlator.cmod;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** A single explicitly started Linux child. Native launch and all file and pipe
 * operations run off the UI thread. The UI receives coalesced draw requests. */
final class DeskTouchSession {
    interface Launch { Process start(ProcessBuilder command) throws IOException; }
    interface Listener {
        void frame(DeskTouchSession session);
        void finished(DeskTouchSession session,Result result);
    }
    enum State { OPENING, STARTING, RUNNING, PAUSED, STOPPING, CLOSED, FAILED }
    static final class Result {
        final State state;
        final String phase,detail;
        final int exitCode,frames;
        final long durationMs,firstFrameMs,bytes;
        final boolean timedOut,committed,restored,resumable,cleaned;
        Result(DeskTouchSession s,String phase,String text,DeskTouchSave save,boolean committed) {
            state=s.state;this.phase=phase;detail=text;
            exitCode=s.exitCode;frames=s.pipe.frames;bytes=s.pipe.bytes;
            durationMs=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-s.started);
            firstFrameMs=s.firstFrameMs;
            timedOut=s.timedOut;this.committed=committed;
            restored=save!=null && save.restored;
            resumable=save!=null && save.hasSave;
            cleaned=save==null || save.cleaned;
        }
    }
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AtomicBoolean posted=new AtomicBoolean();
    private final Context context;
    private final Launch launch;
    private final long started=System.nanoTime();
    final DeskTouchPipe pipe=new DeskTouchPipe();
    final DeskTouchInput input=new DeskTouchInput();
    final boolean game;
    private volatile Listener listener;
    private volatile State state=State.OPENING;
    private volatile long lastIo,stopAt;
    private volatile boolean timedOut,waiting;
    private volatile String phase="prepare";
    private int exitCode=-1;
    private long firstFrameMs=-1;
    DeskTouchSession(Context ctx,boolean game,Launch launch,Listener listener) {
        this.context=ctx.getApplicationContext();this.game=game;
        this.launch=launch;this.listener=listener;
    }
    void start() {thread("Linux touch",this::run);}
    State status() {
        State current=state;
        if(current==State.CLOSED || current==State.FAILED)return current;
        if(input.stopping())return State.STOPPING;
        return current==State.RUNNING && input.paused()?State.PAUSED:current;
    }
    void stop() {
        if(stopAt==0)stopAt=System.nanoTime();
        input.close();
    }
    void detach() {listener=null;stop();}
    private static Thread thread(String name,Runnable task) {
        Thread t=new Thread(task,name);
        t.setDaemon(true);
        t.start();
        return t;
    }
    private void paint() {
        if(posted.compareAndSet(false,true))ui.post(()->{
            posted.set(false);
            Listener target=listener;
            if(target!=null)target.frame(this);
        });
    }
    private void watch(Process child) {
        try {
            while(!child.waitFor(250,TimeUnit.MILLISECONDS)) {
                long now=System.nanoTime(),close=stopAt;
                long budget=state==State.STARTING?30_000_000_000L:9_000_000_000L;
                if((close!=0 && now-close>=9_000_000_000L) ||
                        (!waiting && now-lastIo>=budget)) {
                    timedOut=true;
                    stop();
                    terminate(child);
                    return;
                }
            }
            // Also release a paused worker if Android kills just the child.
            input.close();
        } catch(InterruptedException done) { Thread.currentThread().interrupt(); }
    }
    private static void drain(Process child) {
        // No untrusted child text is rendered or accumulated in memory.
        try(InputStream err=child.getErrorStream()) {
            byte[] block=new byte[4096];
            while(err.read(block)>0) {}
        } catch(IOException ignored) {}
    }
    private static void terminate(Process child) {
        try { if(child.isAlive())child.destroyForcibly(); } catch(RuntimeException ignored) {}
    }
    private void pump(Process child) throws Exception {
        lastIo=System.nanoTime();
        Thread watch=thread("Linux touch timeout",()->watch(child));
        Thread log=thread("Linux touch log",()->drain(child));
        try(InputStream in=new BufferedInputStream(child.getInputStream(),32768);
            OutputStream out=child.getOutputStream()) {
            for(;;) {
                int change=pipe.next(in);
                if(change<0)break;
                lastIo=System.nanoTime();
                if(pipe.frames==1) {
                    firstFrameMs=TimeUnit.NANOSECONDS.toMillis(lastIo-started);
                    state=State.RUNNING;
                    phase="stream";
                } else if(change==2)input.cancel();
                if(change!=0)paint();
                waiting=true;
                input.take(pipe.width(),pipe.height());
                lastIo=System.nanoTime();
                waiting=false;
                pipe.reply(out,input.op,input.x,input.y,input.resumed);
            }
            phase="exit";
            if(!child.waitFor(1600,TimeUnit.MILLISECONDS)) {
                timedOut=true;
                throw new IOException("The program did not exit.");
            }
            exitCode=child.exitValue();
            if(exitCode!=0 || timedOut || pipe.frames==0)throw new IOException("No clean exit.");
        } finally {
            watch.interrupt();
            terminate(child);
            try { child.getErrorStream().close(); } catch(Exception ignored) {}
            log.interrupt();
        }
    }
    private void run() {
        DeskTouchSave save=null;
        Process child=null;
        boolean committed=false;
        String detail="Closed before launch.";
        try {
            if(!input.stopping()) {
                phase="private profile";
                save=DeskTouchSave.open(context,game);
                phase="verify";
                ProcessBuilder command=DeskTouchPack.command(context,save);
                if(!input.stopping()) {
                    state=State.STARTING;
                    phase="start";
                    child=launch.start(command);
                    phase="first frame";
                    pump(child);
                    phase="save";
                    state=State.STOPPING;
                    save.commit();
                    committed=true;
                    detail=game?(save.hasSave?"Saved. Choose Resume Game to continue.":"Game closed. Settings saved."):
                            "Drawing saved.";
                }
            }
            state=State.CLOSED;
        } catch(Exception | OutOfMemoryError failure) {
            state=State.FAILED;
            detail=timedOut?"Linux stopped responding. Previous save kept.":
                    "Linux stopped during "+phase+". Previous save kept.";
            if(failure instanceof OutOfMemoryError)detail="Not enough memory. Previous save kept.";
        } finally {
            if(child!=null) {
                terminate(child);
                try { if(child.waitFor(1200,TimeUnit.MILLISECONDS))exitCode=child.exitValue(); }
                catch(Exception ignored) {}
            }
            if(save!=null)save.close();
            if(state==State.FAILED && exitCode>=0 && !timedOut)
                detail="Linux stopped during "+phase+" ("+exitCode+"). Previous save kept.";
            Result result=new Result(this,phase,detail,save,committed);
            ui.post(()->{
                Listener l=listener;
                listener=null;
                if(l!=null)l.finished(this,result);
            });
        }
    }
}
