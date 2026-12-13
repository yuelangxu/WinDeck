package com.winlator.cmod;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Native Aero bar. The renderer owns its button views and touch capture.
 * The shell owns window state, application launches and the persisted order. */
final class DeskBarView extends LinearLayout {
    interface Actions {
        void send(int revision,String command,int index,int arg);
    }

    private final DeskArt art;
    private final Actions actions;
    private DeskBarModel model;
    private final HorizontalScrollView scroll;
    private final LinearLayout tasks;
    private final Slot start,more,network,speaker,clock,peek;
    private final Paint glass=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reflection=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final SimpleDateFormat timeFormat=new SimpleDateFormat("h:mm a",Locale.US);
    private final SimpleDateFormat dayFormat=new SimpleDateFormat("M/d/yyyy",Locale.US);
    private String hour="",day="";
    private Slot dragged;
    private int dragTo=-1;
    private final Runnable reveal=this::revealSelection;
    private void revealSelection(){
        if(model!=null&&dragged==null&&scroll.getWidth()>0)
            scroll.scrollTo(model.scrollToShow(scroll.getScrollX(),scroll.getWidth()),0);
    }

    DeskBarView(Context context,DeskArt art,Actions actions) {
        super(context);
        this.art=art;
        this.actions=actions;
        setOrientation(HORIZONTAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setGravity(Gravity.CENTER_VERTICAL);
        setClipChildren(true);
        setFocusable(false);
        setClickable(true);
        setWillNotDraw(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        start=new Slot("start",-1,"Start");
        more=new Slot("more",-1,"Control Panel");
        network=new Slot("net",-1,"Wi-Fi");
        speaker=new Slot("volume",-1,"Sound");
        clock=new Slot("time",-1,"Calendar");
        peek=new Slot("peek",-1,"Show desktop");
        addView(start,new LayoutParams(1,-1));
        scroll=new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.setFocusable(false);
        tasks=new LinearLayout(context);
        tasks.setOrientation(HORIZONTAL);
        tasks.setClipChildren(true);
        scroll.addView(tasks,new HorizontalScrollView.LayoutParams(-2,-1));
        addView(scroll,new LayoutParams(0,-1,1f));
        for(Slot item:new Slot[]{more,network,speaker,clock,peek})addView(item,new LayoutParams(1,-1));
    }

    private void width(Slot slot,int size){
        slot.setVisibility(size==0?GONE:VISIBLE);
        ViewGroup.LayoutParams lp=slot.getLayoutParams();
        if(lp.width!=size){lp.width=size;slot.setLayoutParams(lp);}
    }
    void render(DeskBarModel value){
        DeskBarModel previous=model;
        model=value;
        boolean changed=previous==null||previous.revision!=value.revision;
        boolean geometry=previous==null||previous.height!=value.height||previous.compact!=value.compact
                ||previous.narrow!=value.narrow||previous.density!=value.density;
        if(changed||geometry||value.full||value.blocked)cancelReorder();
        if(geometry){
            width(start,value.startWidth());
            width(more,value.moreWidth());
            width(network,value.networkWidth());
            width(speaker,value.soundWidth());
            width(clock,value.clockWidth());
            width(peek,value.peekWidth());
            LayoutParams lp=(LayoutParams)scroll.getLayoutParams();
            lp.rightMargin=value.px(4);
            scroll.setLayoutParams(lp);
            clock.invalidate();
        }
        if(changed||geometry){
            int count=value.tasks.length;
            for(int i=tasks.getChildCount()-1;i>=count;i--)tasks.removeViewAt(i);
            for(int i=0;i<count;i++){
                Slot item=(Slot)tasks.getChildAt(i);
                if(item==null){
                    item=new Slot("task",i,value.tasks[i].title);
                    tasks.addView(item,new LinearLayout.LayoutParams(value.taskWidth(),-1));
                }
                if(geometry)width(item,value.taskWidth());
                item.task(value.tasks[i]);
            }
            removeCallbacks(reveal);
            post(reveal);
        }
        if(previous==null||previous.start!=value.start||geometry){
            start.setSelected(value.start);
            start.invalidate();
        }
        if(previous==null||previous.network!=value.network||geometry){
            network.label(value.network==2?"Ethernet":value.network==0?"Network offline":"Wi-Fi");
            network.invalidate();
        }
        if(previous==null||previous.sound!=value.sound||geometry){
            speaker.label(value.sound==0?"Sound muted":"Sound");
            speaker.invalidate();
        }
        setImportantForAccessibility(value.blocked?IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS:IMPORTANT_FOR_ACCESSIBILITY_NO);
        if(previous==null||previous.blocked!=value.blocked)invalidate();
    }

    private final Runnable minute=new Runnable(){
        @Override public void run(){
            removeCallbacks(this);
            if(!isAttachedToWindow()||getWindowVisibility()!=VISIBLE||!isShown())return;
            long now=System.currentTimeMillis();
            Date date=new Date(now);
            java.util.TimeZone zone=java.util.TimeZone.getDefault();
            timeFormat.setTimeZone(zone);
            dayFormat.setTimeZone(zone);
            hour=timeFormat.format(date);
            day=dayFormat.format(date);
            clock.label("Calendar, "+hour+", "+day);
            clock.invalidate();
            postDelayed(this,60030-now%60000);
        }
    };
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();minute.run();post(reveal);
    }
    @Override protected void onDetachedFromWindow(){
        removeCallbacks(minute);removeCallbacks(reveal);cancelReorder();
        super.onDetachedFromWindow();
    }
    @Override protected void onVisibilityChanged(View changed,int visibility){
        super.onVisibilityChanged(changed,visibility);
        if(minute!=null&&isAttachedToWindow())minute.run();
    }
    @Override protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        if(minute!=null&&isAttachedToWindow())minute.run();
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        if(w<1||h<1)return;
        glass.setShader(new LinearGradient(0,0,0,h,new int[]{
                0xe3426783,0xd42b4f6b,0xd4214561,0xd014324e,0xd012304c,0xd8294866},
                new float[]{0f,.16f,.46f,.49f,.68f,1f},Shader.TileMode.CLAMP));
        reflection.setShader(new LinearGradient(0,0,w,h*3,new int[]{
                0x08ffffff,0x08ffffff,0x15ffffff,0x00ffffff,0x00ffffff,0x0cffffff,0x0cffffff},
                new float[]{0,.15f,.153f,.27f,.72f,.8f,1f},Shader.TileMode.CLAMP));
        removeCallbacks(reveal);post(reveal);
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        int w=getWidth(),h=getHeight();
        c.drawRect(0,0,w,h,glass);
        c.drawRect(0,0,w,h,reflection);
        glassEdge(c,0xff14314b,0);
        glassEdge(c,0xc0ccedff,1);
        glassEdge(c,0xc5061d31,h-1);
    }
    private final Paint edge=new Paint();
    private void glassEdge(Canvas c,int color,int y){
        edge.setColor(color);
        c.drawRect(0,y,getWidth(),y+1,edge);
    }
    @Override protected void dispatchDraw(Canvas c){
        super.dispatchDraw(c);
        if(model!=null&&model.blocked)c.drawColor(0x43031a32);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(model==null||model.blocked||model.full)return true;
        return super.dispatchTouchEvent(e);
    }

    private void cancelReorder(){
        if(dragged!=null){
            dragged.setTranslationX(0);dragged.setTranslationZ(0);
            dragged.setPressed(false);
            dragged=null;dragTo=-1;
            for(int i=0;i<tasks.getChildCount();i++)tasks.getChildAt(i).setTranslationX(0);
            scroll.requestDisallowInterceptTouchEvent(false);
        }
    }

    private final class Slot extends View {
        final int index;
        final String command;
        final Rect destination=new Rect();
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        final int slop;
        private final int[] origin=new int[2],base=new int[2];
        private final Path arrow=new Path();
        private DeskBarModel.Task task;
        private float downX,downY;
        private int downScroll,downRevision;
        private boolean down=false,cancelled=false;
        private final Runnable arm=()->{
            if(down&&!cancelled&&dragged==null&&downRevision==model.revision){
                beginReorder();
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        };
        Slot(String command,int index,String title){
            super(DeskBarView.this.getContext());
            this.command=command;
            this.index=index;
            slop=ViewConfiguration.get(getContext()).getScaledTouchSlop();
            setFocusable(true);
            setClickable(true);
            setPointerIcon(PointerIcon.getSystemIcon(getContext(),PointerIcon.TYPE_HAND));
            label(title);
            setOnClickListener(v->{
                if(model==null||model.blocked||model.full||!isShown())return;
                getLocationInWindow(origin);DeskBarView.this.getLocationInWindow(base);
                actions.send(model.revision,command,index,origin[0]-base[0]);
            });
        }
        void label(String name){
            setContentDescription(name);
            // The task buttons use long holds for reordering.
            if(index<0)setTooltipText(name);
        }
        void task(DeskBarModel.Task next){
            if(next.same(task))return;
            task=next;
            label(task.title+(task.count>1?", "+task.count+" windows":"")+(task.attention?", app ready":""));
            setSelected(task.active);
            invalidate();
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo node){
            super.onInitializeAccessibilityNodeInfo(node);
            node.setClassName(Button.class.getName());
            node.setSelected(isSelected());
        }
        @Override protected void drawableStateChanged(){
            super.drawableStateChanged();invalidate();
        }
        @Override protected void onDetachedFromWindow(){
            down=false;removeCallbacks(arm);super.onDetachedFromWindow();
        }
        private void beginReorder(){
            scroll.requestDisallowInterceptTouchEvent(true);
            dragged=this;dragTo=index;
            setTranslationZ(2);
        }
        private void moveTo(float x){
            int delta=scroll.getScrollX()-downScroll;
            if(tasks.getWidth()>scroll.getWidth()){
                float left=getLeft()+getWidth()/2f-downScroll+x;
                int margin=Math.min(getWidth()/2,scroll.getWidth()/4);
                if(left<margin)scroll.scrollBy(-model.px(8),0);
                else if(left>scroll.getWidth()-margin)scroll.scrollBy(model.px(8),0);
                delta=scroll.getScrollX()-downScroll;
            }
            float dx=Math.max(-getLeft(),Math.min(tasks.getWidth()-getRight(),x+delta));
            setTranslationX(dx);
            int to=model.destination(index,dx);
            if(to==dragTo)return;
            dragTo=to;
            for(int i=0;i<tasks.getChildCount();i++){
                if(i==index)continue;
                int shift=i>=to&&i<index?1:i>index&&i<=to?-1:0;
                tasks.getChildAt(i).setTranslationX(shift*getWidth());
            }
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            if(index<0)return super.onTouchEvent(e);
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                if(e.getButtonState()!=0&&(e.getButtonState()&MotionEvent.BUTTON_PRIMARY)==0)return false;
                downX=e.getRawX();downY=e.getRawY();downScroll=scroll.getScrollX();
                downRevision=model.revision;
                down=true;cancelled=false;setPressed(true);
                if(tasks.getWidth()>scroll.getWidth()&&e.getToolType(0)!=MotionEvent.TOOL_TYPE_MOUSE)
                    postDelayed(arm,450);
                else scroll.requestDisallowInterceptTouchEvent(true);
                return true;
            }
            if(!down)return true;
            if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN||downRevision!=model.revision){
                down=false;cancelled=true;setPressed(false);removeCallbacks(arm);cancelReorder();return true;
            }
            float dx=e.getRawX()-downX,dy=e.getRawY()-downY;
            if(action==MotionEvent.ACTION_MOVE){
                if(dragged!=this&&Math.hypot(dx,dy)>slop){
                    removeCallbacks(arm);
                    if(!cancelled&&Math.abs(dx)>Math.abs(dy)&&
                            (tasks.getWidth()<=scroll.getWidth()||e.getToolType(0)==MotionEvent.TOOL_TYPE_MOUSE))beginReorder();
                    else{cancelled=true;setPressed(false);}
                }
                if(dragged==this)moveTo(dx);
            }
            if(action==MotionEvent.ACTION_UP){
                down=false;removeCallbacks(arm);setPressed(false);
                if(dragged==this){
                    moveTo(dx);int target=dragTo;cancelReorder();
                    if(target!=index)actions.send(downRevision,"move",index,target);
                }else if(!cancelled&&Math.hypot(dx,dy)<=slop*2f)performClick();
                scroll.requestDisallowInterceptTouchEvent(false);
            }
            return true;
        }
        private void bitmap(Canvas c,Bitmap value,int size){
            if(value==null)return;
            int w=size<=0?getWidth():size, h=size<=0?getHeight():size;
            int x=(getWidth()-w)/2,y=(getHeight()-h)/2;
            destination.set(x,y,x+w,y+h);
            c.drawBitmap(value,null,destination,paint);
        }
        @Override protected void onDraw(Canvas c){
            if(model==null)return;
            int w=getWidth(),h=getHeight();
            // drawColor fills the current canvas clip, including any unclipped siblings.
            c.clipRect(0,0,w,h);
            boolean pressed=isPressed(),hover=isHovered()||isFocused();
            paint.clearShadowLayer();paint.setColor(Color.WHITE);
            if(index>=0&&task!=null){
                String bg;
                if(task.active)bg=pressed?"task-active-pressed":hover?"task-active-hover":"task-active";
                else if(task.count>0)bg=pressed?"task-pressed":hover?"task-hover":"task-idle";
                else bg=pressed?"task-pinned-pressed":hover?"task-pinned-hover":"task-pinned";
                if(task.active)c.drawColor(0x459ac3d9);
                else if(task.count>0)c.drawColor(0x196396ba);
                bitmap(c,art.chrome(bg),0);
                if(task.attention){
                    c.drawColor(0x80f79516);
                    paint.setColor(0xffffcf59);
                    c.drawRect(0,h-model.px(3),w,h,paint);
                    paint.setColor(Color.WHITE);
                }
                if(task.count>1){
                    Bitmap stack=art.chrome(task.active?(task.count>2?"stack-active-triple":"stack-active-double"):
                            task.count>2?"stack-triple":"stack-double");
                    destination.set(w-model.px(7),0,w,h);
                    c.drawBitmap(stack,null,destination,paint);
                }
                if(pressed)c.translate(0,model.px(1));
                bitmap(c,art.icon(task.icon),Math.min(model.iconSize(),Math.min(w,h)));
            }else if("start".equals(command)){
                bitmap(c,art.icon(pressed||model.start?"start-down":hover?"start-hot":"start"),Math.round(1.32f*h));
            }else if("peek".equals(command)){
                if(pressed||hover)bitmap(c,art.chrome(pressed?"show-desktop-pressed":"show-desktop-hover"),0);
                else{
                    c.drawColor(0x18bddaf1);
                    paint.setColor(0x9c041c33);c.drawRect(0,0,2,h,paint);
                    paint.setColor(0x78e0f4ff);c.drawRect(2,1,3,h,paint);
                    paint.setColor(0x9c061d31);c.drawRect(w-1,0,w,h,paint);
                }
            }else{
                if(pressed||hover)bitmap(c,art.chrome(pressed?"tray-pressed":"tray-hover"),0);
                if("more".equals(command)){
                    float size=model.px(2.8f);
                    arrow.rewind();arrow.moveTo(w*.5f-size,h*.53f);arrow.lineTo(w*.5f,h*.53f-size*1.45f);
                    arrow.lineTo(w*.5f+size,h*.53f);arrow.close();
                    paint.setShadowLayer(2f,0,1,0xff00152f);c.drawPath(arrow,paint);
                }else if("time".equals(command)){
                    paint.setTextSize(model.px(model.compact?11:13));
                    paint.setTextAlign(Paint.Align.CENTER);
                    float center=(h-paint.descent()-paint.ascent())*.5f;
                    float gap=paint.getTextSize()*.65f;
                    paint.setShadowLayer(2f,0,1,0xff00152f);
                    c.drawText(hour,w*.5f,center-gap,paint);
                    c.drawText(day,w*.5f,center+gap,paint);
                }else if("net".equals(command)){
                    bitmap(c,art.chrome(model.network==2?"tray-net-wired-32":model.network==0?
                            "tray-net-wireless-off-32":"tray-net-wireless-4-32"),model.px(23));
                }else if("volume".equals(command)){
                    bitmap(c,art.chrome(model.sound==0?"tray-speaker-muted-32":model.sound==1?
                            "tray-speaker-1-32":model.sound==2?"tray-speaker-2-32":"tray-speaker-3-32"),model.px(23));
                }
            }
            if(isFocused()&&!isInTouchMode()){
                paint.setColor(0xffffc351);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2);
                c.drawRect(2,2,w-2,h-2,paint);
                paint.setStyle(Paint.Style.FILL);
            }
        }
    }
}
