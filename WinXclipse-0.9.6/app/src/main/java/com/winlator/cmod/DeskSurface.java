package com.winlator.cmod;

import android.content.Context;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.widget.FrameLayout;
import org.json.JSONArray;
import org.json.JSONException;
import java.util.ArrayList;

/** Hit-test floating frames before splitting a touch stream between WebView, Wine and browser. */
class DeskSurface extends FrameLayout {
    private static final int LEFT=1, RIGHT=2, TOP=4, BOTTOM=8, PINCH=16;
    private final ArrayList<Frame> frames=new ArrayList<>();
    private DeskWeb shell;
    private Frame first, resizing;
    private int a,b,edges;
    private boolean consuming;
    private float unit=1;
    private static final class Frame {
        final String id;
        final RectF r;
        final boolean maximized;
        Frame(JSONArray row) throws JSONException {
            id=row.getString(0);
            r=new RectF((float)row.getDouble(1),(float)row.getDouble(2),(float)row.getDouble(3),(float)row.getDouble(4));
            maximized=row.optBoolean(5);
        }
    }

    DeskSurface(Context context){super(context);}

    void layoutForInput(DeskWeb web,String data){
        if(web.getParent()!=this)return;
        shell=web;frames.clear();
        try{
            JSONArray all=new JSONArray(data);
            unit=Math.max(0.5f,Math.min(8f,(float)all.getDouble(0)));
            for(int i=1;i<all.length();i++)frames.add(new Frame(all.getJSONArray(i)));
        }catch(JSONException ex){frames.clear();}
    }

    private Frame at(float x,float y,float pad){
        if(shell==null||shell.getParent()!=this||!shell.isShown())return null;
        for(Frame f:frames)if(x>=f.r.left-pad&&x<f.r.right+pad&&y>=f.r.top-pad&&y<f.r.bottom+pad)return f;
        return null;
    }
    private int border(Frame f,float x,float y,float pad){
        if(f==null||f.maximized)return 0;
        RectF r=f.r;
        int m=0;
        if(x<r.left+pad)m=LEFT;else if(x>r.right-pad)m=RIGHT;
        if(y<r.top+Math.min(3*unit,pad))m|=TOP;else if(y>r.bottom-pad)m|=BOTTOM;
        if(m!=0){
            if((m&3)==0){
                if(x<r.left+15*unit)m|=LEFT;
                else if(x>r.right-15*unit)m|=RIGHT;
            }
            if((m&12)==0){
                if(y<r.top+11*unit)m|=TOP;
                else if(y>r.bottom-15*unit)m|=BOTTOM;
            }
        }
        return m;
    }
    @Override public PointerIcon onResolvePointerIcon(MotionEvent ev,int index){
        float x=ev.getX(index),y=ev.getY(index);
        int m=resizing!=null?edges:border(at(x,y,3*unit),x,y,6*unit);
        if(m==0||m==PINCH)return super.onResolvePointerIcon(ev,index);
        int icon=(m&3)==0?PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW:
                (m&12)==0?PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW:
                m==(LEFT|TOP)||m==(RIGHT|BOTTOM)?PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW:
                        PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW;
        return PointerIcon.getSystemIcon(getContext(),icon);
    }
    private JSONArray pendingMove;
    private final Runnable pulse=()->{
        JSONArray value=pendingMove;pendingMove=null;
        if(value!=null&&shell!=null&&shell.getParent()==this&&resizing!=null)shell.resize(value);
    };
    private void deliver(int phase,MotionEvent e){
        if(resizing==null||shell==null||shell.getParent()!=this)return;
        int i=e.findPointerIndex(a),k=edges==PINCH?e.findPointerIndex(b):i;
        if(phase!=1){pendingMove=null;removeCallbacks(pulse);}
        if(i<0||k<0||e.getActionMasked()==MotionEvent.ACTION_CANCEL){
            if(phase==2)shell.resize(new JSONArray().put(resizing.id).put(edges).put(3));
            return;
        }
        JSONArray row=new JSONArray().put(resizing.id).put(edges).put(phase)
                .put(Math.round(e.getX(i))).put(Math.round(e.getY(i)))
                .put(Math.round(e.getX(k))).put(Math.round(e.getY(k)));
        if(phase!=1){shell.resize(row);return;}
        if(pendingMove==null)postOnAnimation(pulse);
        pendingMove=row;
    }
    private void begin(Frame target,int mode,MotionEvent ev){
        resizing=target;edges=mode;consuming=true;
        getParent().requestDisallowInterceptTouchEvent(true);
        deliver(0,ev);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            if(resizing!=null){
                // Pointer IDs are recycled. A new DOWN never supplies the old UP position.
                pendingMove=null;removeCallbacks(pulse);
                if(shell!=null&&shell.getParent()==this)
                    shell.resize(new JSONArray().put(resizing.id).put(edges).put(3));
            }
            consuming=false;resizing=null;edges=0;a=e.getPointerId(0);
            float x=e.getX(),y=e.getY();
            boolean mouse=e.getToolType(0)==MotionEvent.TOOL_TYPE_MOUSE;
            first=at(x,y,(mouse?3:6)*unit);
            int m=border(first,x,y,(mouse?6:7)*unit);
            if(m!=0&&(e.getButtonState()&MotionEvent.BUTTON_SECONDARY)==0){
                begin(first,m,e);return true;
            }
        }
        if(action==MotionEvent.ACTION_POINTER_DOWN&&e.getPointerCount()==2&&first!=null&&
                e.getToolType(0)==MotionEvent.TOOL_TYPE_FINGER&&e.getToolType(1)==MotionEvent.TOOL_TYPE_FINGER){
            int idx=e.getActionIndex();b=e.getPointerId(idx);
            Frame second=at(e.getX(idx),e.getY(idx),0);
            if(second!=null&&second.id.equals(first.id)&&e.findPointerIndex(a)>=0){
                if(!consuming){
                    MotionEvent cancel=MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try{super.dispatchTouchEvent(cancel);}finally{cancel.recycle();}
                }
                begin(second,PINCH,e);return true;
            }
        }
        if(!consuming)return super.dispatchTouchEvent(e);
        if(action==MotionEvent.ACTION_MOVE&&resizing!=null)deliver(1,e);
        if(action==MotionEvent.ACTION_POINTER_UP){
            int id=e.getPointerId(e.getActionIndex());
            if(id==a||edges==PINCH&&id==b){deliver(2,e);resizing=null;first=null;}
        }
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            deliver(2,e);consuming=false;first=null;resizing=null;
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }
}

