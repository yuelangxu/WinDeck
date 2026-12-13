package com.winlator.cmod;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Letterboxed SDL canvas. Android has already inverted DeskSmallClient's
 * parent scale when these local coordinates arrive. */
final class DeskTouchSurface extends View {
    private final Rect source=new Rect();
    private final RectF target=new RectF();
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private DeskTouchPipe.Front front=new DeskTouchPipe.Front();
    private DeskTouchSession live;
    private int finger=-1;
    DeskTouchSurface(Context context) {
        super(context);
        setBackgroundColor(0xff101925);
        setFocusable(true);
        setClickable(true);
    }
    void show(DeskTouchSession current) {
        cancelFinger();
        live=current;
        front=new DeskTouchPipe.Front();
        target.setEmpty();
        if(live!=null)setContentDescription(live.game?
                "LBreakoutHD. Tap to select or launch. Drag to move the paddle.":
                "Ink pad. Choose a color or pen width above the page. Tap the arrow to undo.");
        invalidate();
    }
    void cancelFinger() {
        if(finger!=-1 && live!=null)live.input.cancel();
        finger=-1;
        if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) {
        if(w!=oldw || h!=oldh) {
            cancelFinger();
            target.setEmpty();
        }
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if(live==null)return;
        int oldWidth=front.width;
        live.pipe.copy(front);
        if(front.image==null || getWidth()==0 || getHeight()==0)return;
        if(oldWidth!=front.width)cancelFinger();
        float scale=Math.min(getWidth()/(float)front.width,getHeight()/(float)front.height);
        float w=scale*front.width,h=scale*front.height;
        float left=(getWidth()-w)*.5f,top=(getHeight()-h)*.5f;
        target.set(left,top,left+w,top+h);
        source.set(0,0,front.width,front.height);
        canvas.drawBitmap(front.image,source,target,paint);
    }
    private void send(int op,float tx,float ty) {
        if(live==null || target.isEmpty())return;
        int x=(int)((tx-target.left)*front.width/target.width());
        int y=(int)((ty-target.top)*front.height/target.height());
        live.input.pointer(op,Math.max(0,Math.min(x,front.width-1)),
                Math.max(0,Math.min(y,front.height-1)));
    }
    @Override public boolean performClick() {super.performClick();return true;}
    @Override public boolean onTouchEvent(MotionEvent e) {
        if(live==null || live.status()!=DeskTouchSession.State.RUNNING)return false;
        int k=e.getActionMasked(),index=e.getActionIndex();
        if(k==MotionEvent.ACTION_DOWN) {
            if(target.isEmpty() || !target.contains(e.getX(),e.getY()))return false;
            cancelFinger();
            finger=e.getPointerId(0);
            getParent().requestDisallowInterceptTouchEvent(true);
            send(DeskTouchInput.DOWN,e.getX(),e.getY());
            return true;
        }
        if(finger<0)return false;
        if(k==MotionEvent.ACTION_MOVE) {
            int i=e.findPointerIndex(finger);
            if(i<0)cancelFinger(); else send(DeskTouchInput.MOVE,e.getX(i),e.getY(i));
        } else if(k==MotionEvent.ACTION_CANCEL) {
            cancelFinger();
        } else if((k==MotionEvent.ACTION_UP || k==MotionEvent.ACTION_POINTER_UP)
                && e.getPointerId(index)==finger) {
            send(DeskTouchInput.UP,e.getX(index),e.getY(index));
            finger=-1;
            getParent().requestDisallowInterceptTouchEvent(false);
            performClick();
        }
        return true;
    }
}
