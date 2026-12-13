package com.winlator.cmod;

/** A 30 Hz maximum, one bounded packet per guest turn. All waits are off the UI thread. */
final class DeskTouchInput {
    static final int DOWN=1,UP=2,MOVE=3,KEY=4,RELEASE=5,RESET=6,QUIT=7;
    private static final int CAP=24;
    private static final long PERIOD=33_333_334L;
    private final int[] kind=new int[CAP],xs=new int[CAP],ys=new int[CAP];
    private int head,size;
    private boolean manual,hidden,held,closing,touching;
    private long due;
    private int afterClose;
    int op,x,y;
    boolean resumed;
    private void clear(boolean release) {
        size=head=0;
        touching=false;
        if(release)push(RESET,0,0);
    }
    private void push(int k,int a,int b) {
        int at=(head+size++)%CAP;
        kind[at]=k;
        xs[at]=a;
        ys[at]=b;
    }
    synchronized boolean paused() { return !closing && (manual || hidden); }
    synchronized boolean manual() { return manual; }
    synchronized void visibility(boolean visible) {
        if(hidden==!visible)return;
        hidden=!visible;
        if(!closing && hidden)clear(true);
        notifyAll();
    }
    synchronized void pause(boolean pause) {
        if(closing || manual==pause)return;
        manual=pause;
        if(manual)clear(true);
        notifyAll();
    }
    synchronized boolean stopping() { return closing; }
    synchronized void close() {
        if(closing)return;
        closing=true;
        held|=manual||hidden;
        notifyAll();
    }
    synchronized void cancel() {
        if(!closing)clear(true);
    }
    synchronized void pointer(int k,int a,int b) {
        if(closing || paused() || (k!=DOWN && k!=MOVE && k!=UP))return;
        if(k!=DOWN && !touching)return;
        if(k==MOVE && size>0 && kind[(head+size-1)%CAP]==MOVE) {
            int at=(head+size-1)%CAP;
            xs[at]=a;ys[at]=b;
            return;
        }
        if(size>=CAP || (k==DOWN && touching)) {
            clear(true);
            if(k!=DOWN)return;
        }
        push(k,a,b);
        touching=k!=UP;
    }
    synchronized void key(int scan) {
        if(closing || paused() || size>CAP-2)return;
        if(scan!=40 && scan!=41 && scan!=81 && scan!=82)return;
        push(KEY,scan,0);
        push(RELEASE,scan,0);
    }
    synchronized int queued() {return size;}
    synchronized void take(int w,int h) throws InterruptedException {
        for(;;) {
            if(paused()) {
                held=true;
                wait(500);
                continue;
            }
            long left=due-System.nanoTime();
            if(closing || left<=0)break;
            wait(left/1000000,(int)(left%1000000));
        }
        resumed=held;
        held=false;
        due=System.nanoTime()+PERIOD;
        op=x=y=0;
        if(size>0) {
            op=kind[head];x=xs[head];y=ys[head];
            head=(head+1)%CAP;
            size--;
            if(op<=MOVE && (x<0 || x>=w || y<0 || y>=h)) {clear(false);op=RESET;x=y=0;}
        } else if(closing && afterClose++%8==0) {
            // A transition or dialog can flush events. Repeat SDL_QUIT periodically.
            op=QUIT;
        }
    }
}
