// SPDX-License-Identifier: MIT
package local.windeck.ios;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One panel per guest session. Construct and close on the Android main thread. */
public final class DeckPanelView extends View implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final DeckPanelState state;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect destination = new Rect();
    private DeckBundle bundle;
    private DeckResource document;
    private final boolean preview,application;
    private final Context defaultsOwner;
    private boolean launched,alignTop;
    private int bodyWidth,bodyHeight;
    // Main-thread scheduling. Only the worker reads the guest or advances its clock.
    private boolean activePulse,waiting,visible=true,focused=true;
    private long revision;
    private long origin;
    private volatile long wake=-1;
    private void schedule() {
        main.removeCallbacks(pulse);
        if(!state.isClosed() && visible && focused && !activePulse && !waiting && wake>=0 && isShown())
            main.postDelayed(pulse,Math.max(0L,wake-SystemClock.elapsedRealtime()));
    }
    private final Runnable pulse=new Runnable() {
        @Override public void run() {
            if(state.isClosed() || activePulse || waiting || !visible || !focused || !isShown())return;
            activePulse=true;
            final long ticket=revision;
            worker.execute(new Runnable(){ @Override public void run(){
                if(state.isClosed())return;
                try {
                    long time=SystemClock.elapsedRealtime();
                    DeckSession.Frame tick=session.advanceTo(time-origin);
                    long after=session.nextDelayMillis();
                    wake=after<0?-1:time+after;
                    Bitmap next=tick==null?null:bitmap(tick);
                    main.post(new Runnable(){ @Override public void run(){
                        activePulse=false;
                        if(state.isClosed())return;
                        if(ticket==revision && next!=null) {frame=next;invalidate();}
                        schedule();
                    }});
                } catch(RuntimeException failure) {
                    main.post(new Runnable(){ @Override public void run(){finish("App execution failed");}});
                }
            }});
        }
    };
    private static Bitmap bitmap(DeckSession.Frame f) {
        return Bitmap.createBitmap(f.argb,f.width,f.height,Bitmap.Config.ARGB_8888);
    }
    private volatile boolean phased;
    private byte[] image;
    private Bitmap frame;
    private String message = "Starting...";
    private DeckSession session; // Only accessed on the serial worker.

    public DeckPanelView(Context context, byte[] bytes) {
        this(context,bytes,null,null);
    }

    public static DeckPanelView forBundle(Context context,DeckBundle bundle) {
        if(bundle==null) throw new IllegalArgumentException("Missing bundle");
        if(bundle.requiresResource())throw new IllegalArgumentException("Document required");
        return new DeckPanelView(context,null,bundle,null);
    }

    public static DeckPanelView forResource(Context context,DeckBundle bundle,DeckResource document) {
        if(bundle==null || !bundle.requiresResource() || document==null)
            throw new IllegalArgumentException("Expected a document reader and a document");
        return new DeckPanelView(context,null,bundle,document);
    }

    private DeckPanelView(Context context,byte[] bytes,DeckBundle bundle,DeckResource document) {
        super(context);
        requireMain();
        if (bundle==null && bytes == null) throw new IllegalArgumentException("Missing app data");
        if (bytes!=null && bytes.length > DeckSession.MAX_BYTES) throw new IllegalArgumentException("App data is too large");
        image = bytes==null ? null : bytes.clone();
        this.bundle=bundle;
        this.document=document;preview=document!=null;
        application=bundle!=null && (bundle.hasStoryboard() || bundle.supportsDefaults());
        defaultsOwner=bundle!=null && bundle.supportsDefaults()?context.getApplicationContext():null;
        state = new DeckPanelState(ViewConfiguration.get(context).getScaledTouchSlop(),
                Math.min(300, ViewConfiguration.getLongPressTimeout()),bundle);
        paint.setColor(Color.WHITE);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14,
                getResources().getDisplayMetrics()));
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("DeckPanelView requires the main thread");
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        DeckPanelState.Request request = state.start();
        if (request != null) {
            launched=true;
            byte[] input = image;
            image = null;
            submit(request, input);
            if(application && !visible)state.visibility(false);
        }
    }

    private void submit(final DeckPanelState.Request request, final byte[] bytes) {
        revision++;
        waiting=true;
        main.removeCallbacks(pulse);
        final DeckBundle source=bundle;
        final DeckResource input=document;
        document=null;
        bundle=null;
        worker.execute(new Runnable() {
            @Override public void run() {
                if (state.isClosed()) return;
                final Bitmap next = render(request, bytes, source, input);
                if (state.isClosed()) return;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!state.accept(request)) return;
                        waiting=false;
                        if (next == null) {
                            finish(request.start ? "Cannot open app" : "App execution failed");
                            return;
                        }
                        DeckPanelState.Request queued=state.dequeue();
                        if (queued!=null) {
                            submit(queued,null);
                            if(queued.phase!=DeckSession.MOVED) return;
                        }
                        frame = next;
                        invalidate();
                        schedule();
                    }
                });
            }
        });
    }

    // Only the explicitly reviewed program profile persists data. Run on the serial panel worker.
    private DeckSession savedProgram(DeckBundle source) {
        java.io.File dir=defaultsOwner==null?null:defaultsOwner.getNoBackupFilesDir();
        if(dir==null)throw new IllegalStateException("DEFAULTS_ROOT");
        try {
            return source.newProgramSession(DeckDefaults.privateDirectory(dir.getCanonicalFile().toPath()),true);
        } catch(java.io.IOException failure) {
            throw new IllegalStateException("DEFAULTS_ROOT",failure);
        }
    }

    private Bitmap render(DeckPanelState.Request request, byte[] bytes, DeckBundle source, DeckResource input) {
        try {
            if (request.start) {
                // Bitmap.createBitmap(int[],...) copies the ARGB array on this worker.
                session=source==null?new DeckSession(bytes):input!=null?source.newSession(input):
                    source.supportsDefaults()?savedProgram(source):
                    source.hasStoryboard()?source.newStreamingSession():source.newSession();
                origin=SystemClock.elapsedRealtime();
                phased=session.supportsTouch();
            }
            long time=SystemClock.elapsedRealtime();
            DeckSession.Frame result = request.start ? session.start() :
                request.signal!=null ? session.signal(request.signal) :
                session.usesEventLoop() ? session.tapAt(time-origin,request.x,request.y) :
                request.phase<0 ? session.tap(request.x, request.y) :
                session.touch(request.phase,request.x,request.y,request.taps);
            if (result == null || result.argb == null
                    || result.width!=session.width() || result.height!=session.height()
                    || result.argb.length != result.width * result.height) {
                throw new IllegalStateException("Invalid frame");
            }
            long after=session.nextDelayMillis();
            wake=after<0?-1:time+after;
            return bitmap(result);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        bodyWidth=w;bodyHeight=h;
        layoutContent();
    }

    /**
     * Pin the full guest to the first row of this View. Put the View below the host title bar.
     * No extra title, overlay, clipping or second input offset. Default is centered.
     */
    public void setContentTopAligned(boolean enabled) {
        requireMain();
        if(state.isClosed() || alignTop==enabled)return;
        alignTop=enabled;
        layoutContent();
        invalidate();
    }

    private void layoutContent() {
        cancelInput();
        state.resize(bodyWidth,bodyHeight,alignTop);
        DeckViewport box = state.viewport();
        destination.set(box.left, box.top, box.right, box.bottom);
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(frame!=null ? 0xffeaf1f9 : 0xff27486a);
        if (frame != null) {
            if (!destination.isEmpty()) {
                canvas.drawBitmap(frame, null, destination, paint);
                state.drawn();
            }
        } else {
            float baseline = (getHeight() - paint.ascent() - paint.descent()) / 2f;
            canvas.drawText(message, getWidth() / 2f, baseline, paint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if(preview || (application && (!visible || !focused)))return false;
        int action = event.getActionMasked();
        if (!isEnabled() || !isShown() || !hasWindowFocus() || state.isClosed()
                || event.getPointerCount() != 1 || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER
                || (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_UP)) {
            cancelInput();
            return action != MotionEvent.ACTION_DOWN;
        }
        int id = event.getPointerId(0);
        if(phased) {
            if(action==MotionEvent.ACTION_DOWN) {
                state.cancel();state.abortDrag();sendNext();
                if(!state.beginDrag(id,event.getX(),event.getY(),event.getEventTime())) return false;
            } else {
                for(int i=0;i<event.getHistorySize();i++) {
                    state.dragPoint(id,event.getHistoricalX(i),event.getHistoricalY(i),
                        event.getHistoricalEventTime(i),false);
                }
                state.dragPoint(id,event.getX(),event.getY(),event.getEventTime(),action==MotionEvent.ACTION_UP);
            }
            sendNext();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            return state.down(id, event.getX(), event.getY(), event.getEventTime());
        }
        // Android may batch a trip outside the image and back into a single event.
        for (int i = 0; i < event.getHistorySize(); i++) {
            state.move(id, event.getHistoricalX(i), event.getHistoricalY(i),
                    event.getHistoricalEventTime(i));
        }
        if (action == MotionEvent.ACTION_MOVE) {
            state.move(id, event.getX(), event.getY(), event.getEventTime());
        } else {
            DeckPanelState.Request tap = state.up(id, event.getX(), event.getY(), event.getEventTime());
            if (tap != null) {
                submit(tap, null);
                performClick();
            }
        }
        return true;
    }

    @Override public boolean performClick() {
        // A host click without a finger position must never synthesize a guest tap.
        return super.performClick();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        this.focused=focused;
        if (!focused) cancelInput();
        schedule();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if(state!=null) {
            boolean previous=visible;
            visible=visibility==VISIBLE;
            if(!visible)cancelInput();
            if(application && launched && visible!=previous) {
                state.visibility(visible);
                sendNext();
            }
            schedule();
        }
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (state != null && !enabled) cancelInput();
    }

    @Override public void onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents();
        cancelInput();
    }

    private void cancelInput() {
        state.cancel();
        state.forgetTap();
        state.abortDrag();
        sendNext();
    }

    private void sendNext() {
        DeckPanelState.Request next=state.dequeue();
        if(next!=null) submit(next,null);
    }

    // WinDeck reuses this view when the desktop moves between its launcher and Wine.
    // The panel registry owns final close, including Activity teardown.
    private boolean movingBetweenFrames;
    public void movingBetweenFrames(boolean moving) { requireMain(); movingBetweenFrames=moving; }
    @Override protected void onDetachedFromWindow() {
        if (!movingBetweenFrames) close();
        super.onDetachedFromWindow();
    }

    @Override public void close() {
        requireMain();
        finish("Closed");
    }

    private void finish(String status) {
        if (state.isClosed()) return;
        state.close();
        main.removeCallbacks(pulse);
        boolean started = launched;
        bundle=null;
        document=null;
        image = null;
        frame = null;
        message = status;
        invalidate();
        // Release after any in-flight execution, without joining on the UI thread.
        if (started) worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (session != null) {
                        try {if(session.isApplication())session.signal(DeckSession.Signal.TERMINATE);}
                        finally {session.close();}
                    }
                } catch (IllegalArgumentException | IllegalStateException failed) {
                    Log.w("DeckPanelView", "Session close failed");
                } finally {
                    session = null;
                }
            }
        });
        worker.shutdown();
    }
}
