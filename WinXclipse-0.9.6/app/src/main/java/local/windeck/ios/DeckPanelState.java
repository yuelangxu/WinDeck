// SPDX-License-Identifier: MIT
package local.windeck.ios;

/** Owned by the main thread. Each accepted operation has a unique receipt. */
final class DeckPanelState {
    static final class Request {
        final boolean start;
        final int phase;
        final int taps;
        final DeckSession.Signal signal;
        final double x, y;

        private Request(boolean start, double x, double y) {
            this(start,x,y,-1);
        }
        private Request(boolean start,double x,double y,int phase) {
            this(start,x,y,phase,1,null);
        }
        private Request(boolean start,double x,double y,int phase,int taps,DeckSession.Signal signal) {
            this.signal=signal;this.taps=taps;
            this.phase=phase;
            this.start = start;
            this.x = x;
            this.y = y;
        }
    }

    private final double slopSquared;
    private final long timeoutMs;
    private DeckViewport viewport = DeckViewport.EMPTY;
    private Request pending;
    private boolean hasFrame, displayed;
    private volatile boolean closed;
    private int finger = -1;
    private long downAt, lastAt;
    private double downX, downY;

    private final int logicalWidth,logicalHeight;
    private final boolean application;
    private final java.util.ArrayDeque<Request> fifo=new java.util.ArrayDeque<>();
    private boolean presented,shortTap;
    private long release=-1,press;
    private double releaseX,releaseY,pressX,pressY;
    private int count;
    DeckPanelState(int slopPx, long timeoutMs) {
        this(slopPx,timeoutMs,null);
    }
    DeckPanelState(int slopPx,long timeoutMs,DeckBundle bundle) {
        application=bundle!=null && (bundle.hasStoryboard() || bundle.supportsDefaults());
        logicalWidth=bundle==null?DeckViewport.WIDTH:bundle.width();
        logicalHeight=bundle==null?DeckViewport.HEIGHT:bundle.height();
        this.slopSquared = (double) slopPx * slopPx;
        this.timeoutMs = timeoutMs;
    }

    Request start() {
        if (closed || pending != null || hasFrame) return null;
        pending = new Request(true, 0, 0);
        return pending;
    }

    // Results describe guest pixels, independent of the current View size.
    boolean accept(Request request) {
        if (closed || request == null || pending != request) return false;
        pending = null;
        hasFrame = true;
        displayed = false;
        return true;
    }

    void resize(int width, int height) { resize(width,height,false); }

    void resize(int width,int height,boolean alignTop) {
        cancel();
        displayed = false;
        presented=false;release=-1;
        viewport = DeckViewport.fit(width,height,logicalWidth,logicalHeight,alignTop);
    }

    DeckViewport viewport() {
        return viewport;
    }

    void drawn() {
        displayed = !closed && hasFrame && pending == null && viewport != DeckViewport.EMPTY;
        if(displayed)presented=true;
    }

    boolean down(int id, double x, double y, long timeMs) {
        cancel();
        if (!displayed || id < 0 || timeMs < 0 || !viewport.contains(x, y)) return false;
        finger = id;
        downAt = lastAt = timeMs;
        downX = x;
        downY = y;
        return true;
    }

    void move(int id, double x, double y, long timeMs) {
        double dx = x - downX, dy = y - downY;
        if (id != finger || timeMs < lastAt || timeMs - downAt >= timeoutMs
                || !viewport.contains(x, y) || dx * dx + dy * dy > slopSquared) {
            cancel();
            return;
        }
        lastAt = timeMs;
    }

    Request up(int id, double x, double y, long timeMs) {
        move(id, x, y, timeMs);
        if (finger < 0) return null;
        cancel();
        displayed = false;
        pending = new Request(false, viewport.guestX(x), viewport.guestY(y));
        return pending;
    }

    // One request can be in flight. Replace only the queued move with the latest one.
    // A queued terminal event closes the gesture, so it cannot be overwritten by a move.
    private Request queued;
    private int dragFinger=-1;
    private long dragTime;
    private double lastX,lastY;

    boolean beginDrag(int id,double x,double y,long time) {
        if(closed || id<0 || time<0 || dragFinger>=0 || !viewport.contains(x,y))return false;
        // Reserve space for the terminal event and visibility transitions. Never discard an accepted up.
        if(application) {
            if(!presented || fifo.size()>36)return false;
            double dx=x-releaseX,dy=y-releaseY;
            count=release>=0 && time>=release && time-release<=300 && dx*dx+dy*dy<=slopSquared*4?2:1;
            press=time;pressX=x;pressY=y;shortTap=true;release=-1;
        } else if(!displayed || pending!=null || queued!=null)return false;
        dragFinger=id;
        dragTime=time;
        lastX=viewport.guestX(x);
        lastY=viewport.guestY(y);
        if(application)fifo.addLast(new Request(false,lastX,lastY,DeckSession.BEGAN,count,null));
        else queued=new Request(false,lastX,lastY,DeckSession.BEGAN);
        return true;
    }
    void dragPoint(int id,double x,double y,long time,boolean end) {
        if(closed || dragFinger<0) return;
        if(dragFinger!=id || time<dragTime || !viewport.contains(x,y)) {
            abortDrag();
            return;
        }
        dragTime=time;
        lastX=viewport.guestX(x);
        lastY=viewport.guestY(y);
        Request r=new Request(false,lastX,lastY,end?DeckSession.ENDED:DeckSession.MOVED);
        if(application) {
            double dx=x-pressX,dy=y-pressY;
            if(time-press>300 || dx*dx+dy*dy>slopSquared*4)shortTap=false;
            if(end && shortTap && count==1){release=time;releaseX=x;releaseY=y;}
            enqueuePoint(r);
        } else queued=r;
        if(end) dragFinger=-1;
    }
    void abortDrag() {
        if(dragFinger<0 || closed) return;
        dragFinger=-1;
        Request r=new Request(false,lastX,lastY,DeckSession.CANCELLED);
        if(application)enqueuePoint(r);else queued=r;
    }
    private void enqueuePoint(Request r) {
        if(!fifo.isEmpty() && fifo.peekLast().phase==DeckSession.MOVED)fifo.removeLast();
        fifo.addLast(r);
    }
    void forgetTap(){release=-1;}
    void visibility(boolean visible) {
        if(!application || closed)return;
        abortDrag();forgetTap();
        DeckSession.Signal event=visible?DeckSession.Signal.FOREGROUND:DeckSession.Signal.BACKGROUND;
        if(!fifo.isEmpty() && fifo.peekLast().signal==event)return;
        if(fifo.size()>=40 && fifo.peekLast().signal!=null)fifo.removeLast();
        fifo.addLast(new Request(false,0,0,-1,1,event));
    }
    Request dequeue() {
        if(closed || pending!=null)return null;
        if(application) {
            if(fifo.isEmpty())return null;
            displayed=false;
            pending=fifo.removeFirst();
            return pending;
        }
        if(queued==null)return null;
        displayed=false;
        pending=queued;
        queued=null;
        return pending;
    }
    void cancel() {
        finger = -1;
    }

    boolean isClosed() {
        return closed;
    }

    void close() {
        closed = true;
        fifo.clear();presented=false;
        dragFinger=-1;
        queued=null;
        displayed = false;
        pending = null;
        cancel();
    }
}
