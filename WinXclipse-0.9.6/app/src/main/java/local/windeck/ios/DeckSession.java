// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.Collections;
import java.util.Map;
import static local.windeck.ios.MachImage.*;

/** One trusted demo executable per window. No JNI, OS handles, filesystem or device calls. */
public final class DeckSession implements AutoCloseable {
    public static final int WIDTH=320, HEIGHT=180, MAX_BYTES=MachImage.LIMIT;
    private MachImage image;
    public static final int BEGAN=0, MOVED=1, ENDED=3, CANCELLED=4;
    private boolean started,tracking;
    private int[] lastPixels;
    public static final class Frame {
        public final int[] argb;
        public final int result, instructions;
        public final Map<String,Integer> calls;
        private Frame(Display display,int result,int instructions) {
            this.argb=display.pixels;
            this.result=result;
            this.instructions=instructions;
            calls=Collections.unmodifiableMap(display.counts);
        }
    }
    public DeckSession(byte[] bytes) {
        image=new MachImage(bytes);
        new Imports(image);
        if(image.classes>0) image.loop=new EventLoop(image);
    }
    private Frame execute(long pc,double x,double y,int phase) {
        return execute(pc,x,y,phase,null,0);
    }
    private Frame execute(long pc,double x,double y,int phase,EventLoop.Method method,long sender) {
        Display display=new Display(phase,x,y);
        Core cpu=new Core(image,display);
        try {
            if(method!=null) {
                cpu.callback(method,sender);
                display.record(method.label);
            }
            int out=cpu.run(pc,x,y);
            if(image.loop!=null) lastPixels=display.pixels.clone();
            if(method!=null) out=0; // void callback, no guest return value
            return new Frame(display,out,cpu.steps);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }
    public synchronized Frame start() {
        if(started || image==null) throw new IllegalStateException("START_STATE");
        started=true;
        return execute(image.entry,0,0,-1);
    }
    public synchronized Frame tap(double x,double y) {
        if(!started || image==null) throw new IllegalStateException("TAP_STATE");
        require(x>=0 && y>=0 && x<WIDTH && y<HEIGHT,"TAP_RANGE");
        if(tracking) throw new IllegalStateException("TOUCH_ACTIVE");
        if(image.loop!=null) {
            EventLoop.Control control=image.loop.hit(x,y);
            if(control==null) {
                Display same=new Display();
                System.arraycopy(lastPixels,0,same.pixels,0,lastPixels.length);
                return new Frame(same,0,0);
            }
            return execute(control.method.pc,0,0,-1,control.method,control.sender);
        }
        if(supportsTouch()) return execute(image.symbols.get("_deckTouch"),x,y,ENDED);
        Long pc=image.symbols.get("_deckTap");
        require(pc!=null,"NO_TAP");
        return execute(pc,x,y,-1);
    }
    public synchronized boolean supportsTouch() {
        return image!=null && image.symbols.containsKey("_deckTouch");
    }
    public synchronized Frame touch(int phase,double x,double y) {
        if(!started || image==null) throw new IllegalStateException("TOUCH_STATE");
        require(supportsTouch(),"NO_TOUCH");
        require(phase==BEGAN || phase==MOVED || phase==ENDED || phase==CANCELLED,"PHASE");
        if((phase==BEGAN)==tracking) throw new IllegalStateException("TOUCH_SEQUENCE");
        require(x>=0 && y>=0 && x<WIDTH && y<HEIGHT,"TOUCH_RANGE");
        tracking=phase==BEGAN || phase==MOVED;
        return execute(image.symbols.get("_deckTouch"),x,y,phase);
    }
    /** True for the target/action and timer profile. All clock values are session-relative milliseconds. */
    public synchronized boolean usesEventLoop() {return image!=null && image.loop!=null;}
    public synchronized long nextDelayMillis() {return usesEventLoop()?image.loop.delay():-1;}
    private EventLoop clock(long time) {
        if(!started || !usesEventLoop()) throw new IllegalStateException("CLOCK_STATE");
        image.loop.moveTo(time);
        return image.loop;
    }
    /** At most one callback. A null return means the current frame remains valid. */
    public synchronized Frame advanceTo(long millis) {
        EventLoop loop=clock(millis);
        EventLoop.Method method=loop.due();
        return method==null?null:execute(method.pc,0,0,-1,method,loop.sender());
    }
    public synchronized Frame tapAt(long millis,double x,double y) {
        require(x>=0 && y>=0 && x<WIDTH && y<HEIGHT,"TAP_RANGE");
        clock(millis);
        return tap(x,y);
    }
    @Override public synchronized void close() { image=null; lastPixels=null; }
}
