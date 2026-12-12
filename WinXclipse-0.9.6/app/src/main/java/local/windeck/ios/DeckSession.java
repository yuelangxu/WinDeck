// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.Collections;
import java.util.Map;
import static local.windeck.ios.MachImage.*;

/** One trusted demo executable per window. No JNI, OS handles, filesystem or device calls. */
public final class DeckSession implements AutoCloseable {
    public static final int WIDTH=320, HEIGHT=180, MAX_BYTES=MachImage.LIMIT;
    private MachImage image;
    private final int width,height;
    public int width(){return width;}
    public int height(){return height;}
    public enum Signal { BACKGROUND, FOREGROUND, MEMORY_WARNING, SHAKE, TERMINATE }
    public synchronized boolean isApplication(){return image!=null && image.app!=null;}
    public static final int BEGAN=0, MOVED=1, ENDED=3, CANCELLED=4;
    private boolean started,tracking;
    private double lastX,lastY;
    private int[] lastPixels;
    public static final class Frame {
        public final int[] argb;
        /** Row stride equals width. Legacy windows remain 320 by 180. */
        public final int width,height;
        /** Label outlet to text, from this frame only. */
        public final Map<String,String> labels,fields;
        /** Active decimal field by outlet name, or null if no item has focus. */
        public final String activeField;
        public final boolean inputLimited;
        /** Unscaled straight-alpha source pixels for the document profile only. Otherwise null. */
        public final int[] imageArgb;
        public final int imageWidth,imageHeight;
        public final int result, instructions;
        public final Map<String,Integer> calls;
        private Frame(Display display,int result,int instructions) {
            this.argb=display.pixels;
            width=display.width;height=display.height;
            labels=Collections.unmodifiableMap(display.labels);
            fields=Collections.unmodifiableMap(display.fields);
            activeField=display.activeField;
            inputLimited=display.inputLimited;
            imageArgb=display.imageArgb;imageWidth=display.imageWidth;imageHeight=display.imageHeight;
            this.result=result;
            this.instructions=instructions;
            calls=Collections.unmodifiableMap(display.counts);
        }
    }
    public DeckSession(byte[] bytes) { this(bytes,false); }
    DeckSession(byte[] bytes,boolean controls) {this(bytes,controls,null);}
    DeckSession(byte[] bytes,boolean controls,DeckResource resource) {this(bytes,controls,resource,null);}
    DeckSession(byte[] bytes,boolean controls,DeckResource resource,StoryLayout scene) {
        width=scene==null?WIDTH:scene.width;height=scene==null?HEIGHT:scene.height;
        image=new MachImage(bytes);
        new Imports(image);
        require(image.storyProfile==(scene!=null) && controls==image.controlProfile && image.resourceProfile==(resource!=null),"PROFILE_REQUIRED");
        if(scene!=null)image.app=new StoryApp(image,scene);
        else if(resource!=null)image.reader=new ImageReader(image,resource);
        else if(controls) image.views=new ControlViews(image);
        else if(image.classes>0) image.loop=new EventLoop(image);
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
            if(image.reader!=null)image.reader.finish(out);
            if(image.views!=null) {
                if(method!=null) image.views.finish(out);
                image.views.render(display);
            }
            if(image.loop!=null) lastPixels=display.pixels.clone();
            if(method!=null) out=0; // void callback, no guest return value
            return new Frame(display,out,cpu.steps);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }
    private Frame application(int phase,double x,double y,int count,Signal signal) {
        StoryApp app=image.app;
        Display d=new Display(phase,x,y,width,height);
        try {
            if(signal!=null)app.signal(signal,d);
            else if(phase==-2)app.launch(d);
            else app.event(phase,x,y,count,d);
            return new Frame(d,0,app.steps);
        } catch(IllegalStateException state) {
            if(!"APP_INACTIVE".equals(state.getMessage()))close();
            throw state;
        } catch(RuntimeException failure) {close();throw failure;}
    }
    /** Replace a decimal range only if field and current text still match the displayed snapshot. */
    public synchronized Frame edit(String field,String expected,int location,int length,String replacement) {
        if(!started || !isApplication() || tracking)throw new IllegalStateException("EDIT_STATE");
        StoryApp app=image.app;
        app.validateEdit(field,expected,location,length,replacement);
        Display d=new Display(-1,0,0,width,height);
        try {
            app.edit(location,length,replacement,d);
            return new Frame(d,0,app.steps);
        } catch(RuntimeException failure){close();throw failure;}
    }
    /** Dispatch an explicit host lifecycle or motion notification on the session's serial worker. */
    public synchronized Frame signal(Signal what) {
        if(!started || !isApplication() || what==null)throw new IllegalStateException("SIGNAL_STATE");
        if(what==Signal.BACKGROUND || what==Signal.TERMINATE)tracking=false;
        Frame frame=application(-1,0,0,0,what);
        if(what==Signal.TERMINATE)close();
        return frame;
    }
    public synchronized Frame start() {
        if(started || image==null) throw new IllegalStateException("START_STATE");
        started=true;
        if(isApplication())return application(-2,0,0,0,null);
        return execute(image.entry,0,0,-1);
    }
    public synchronized Frame tap(double x,double y) {
        if(!started || image==null) throw new IllegalStateException("TAP_STATE");
        require(x>=0 && y>=0 && x<width && y<height,"TAP_RANGE");
        if(tracking) throw new IllegalStateException("TOUCH_ACTIVE");
        if(isApplication())return application(-1,x,y,1,null);
        if(image.views!=null) {
            Frame frame=touch(BEGAN,x,y);
            tracking=false;
            image.views.event(ENDED,x,y);
            return frame;
        }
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
        return image!=null && (image.app!=null || image.views!=null || image.symbols.containsKey("_deckTouch"));
    }
    public synchronized Frame touch(int phase,double x,double y) {return touch(phase,x,y,1);}
    /** A host can supply a double-tap count on the second BEGAN, in logical point coordinates. */
    public synchronized Frame touch(int phase,double x,double y,int count) {
        require(count==1 || (count==2 && phase==BEGAN && isApplication()),"TAP_COUNT");
        if(!started || image==null) throw new IllegalStateException("TOUCH_STATE");
        require(supportsTouch(),"NO_TOUCH");
        require(phase==BEGAN || phase==MOVED || phase==ENDED || phase==CANCELLED,"PHASE");
        if((phase==BEGAN)==tracking) throw new IllegalStateException("TOUCH_SEQUENCE");
        require(x>=0 && y>=0 && x<width && y<height,"TOUCH_RANGE");
        if(isApplication()) {
            Frame frame=application(phase,x,y,count,null);
            tracking=phase==BEGAN || phase==MOVED;
            return frame;
        }
        tracking=phase==BEGAN || phase==MOVED;
        if(image.views!=null) {
            // A host may collapse pending moves into the final up coordinate.
            boolean flush=phase==ENDED && (x!=lastX || y!=lastY);
            lastX=x;lastY=y;
            EventLoop.Method m=image.views.event(flush?MOVED:phase,x,y);
            if(flush && m!=null) {
                Frame frame=execute(m.pc,x,y,MOVED,m,Display.TOUCH);
                image.views.event(ENDED,x,y);
                return frame;
            }
            if(m!=null) return execute(m.pc,x,y,phase,m,Display.TOUCH);
            Display same=new Display();
            image.views.render(same);
            return new Frame(same,0,0);
        }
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
