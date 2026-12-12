// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.HashMap;
import java.util.Map;
import static local.windeck.ios.MachImage.*;
import static local.windeck.ios.Display.arg;

/** Session-local, host-pumped event delivery for the classic 64-bit Objective-C metadata subset. */
final class EventLoop {
    static final long WINDOW=0x510, BUTTON=0x511, TIMER=0x512;
    private static final long ROOT=0x520, FIRST=0x530, TOKEN=0x550;
    static final class Method {
        final long target,sel,pc;
        final String label;
        final boolean action;
        Method(long t,long s,long p,String name,boolean a) { target=t; sel=s; pc=p; label=name; action=a; }
    }
    private final MachImage img;
    private final Map<Long,Map<String,Method>> classes=new HashMap<>();
    private final Control[] buttons=new Control[24];
    private int count;
    private boolean allocated,initialized,visible;
    static final class Control {
        double x,y,w,h;
        long sender,tag;
        Method method;
        boolean attached;
    }
    private Method timer;
    private boolean repeating;
    private long period,deadline,id=TOKEN;
    long now;
    private long ptr(long a) {return img.data.getLong(img.offset(a,8,1));}
    private int word(long a) {return img.data.getInt(img.offset(a,4,1));}
    private String string(long a) {return img.name(img.offset(a,1,1),img.data.capacity());}
    EventLoop(MachImage image) {
        img=image;
        for(int i=0;i<img.classes;i++) {
            long cls=ptr(img.classList+8*i), meta=ptr(cls), ro=ptr(meta+32);
            require(ptr(cls+8)==0 && ptr(meta+8)==cls && word(ro)==3,"ROOT_META");
            String name=string(ptr(ro+24));
            addMethods(cls,name,ptr(ro+32),false);
        }
        for(int i=0;i<img.categories;i++) {
            long cat=ptr(img.categoryList+8*i),cls=ptr(cat+8);
            require(cls==Imports.COLOR_CLASS && ptr(cat+16)==0,"CATEGORY_TARGET");
            addMethods(cls,"UIColor("+string(ptr(cat))+")",ptr(cat+24),true);
        }
    }
    private void addMethods(long cls,String name,long list,boolean category) {
            require(word(list)==24,"METHOD_SIZE");
            int n=word(list+4);
            require(n>0 && n<=32,"METHOD_COUNT");
            Map<String,Method> entries=new HashMap<>();
            if(category && classes.containsKey(cls)) entries=classes.get(cls);
            else require(classes.put(cls,entries)==null,"DUPLICATE_CLASS");
            for(int k=0;k<n;k++) {
                long item=list+8+24*k, sel=ptr(item), pc=ptr(item+16);
                String type=string(ptr(item+8)), key=string(sel);
                boolean action="v24@0:8@16".equals(type);
                require(category ? "@16@0:8".equals(type) && !key.contains(":") :
                    action ? key.endsWith(":") : "#16@0:8".equals(type) && key.equals("class"),"METHOD_TYPE");
                img.fetch(pc);
                Method m=new Method(cls,sel,pc,"+["+name+" "+key+"]",action);
                require(entries.put(key,m)==null,"DUPLICATE_SELECTOR");
            }
    }
    boolean hasClass(long target) {return classes.containsKey(target);}
    boolean handles(long target,long selector) {
        return hasClass(target) && (target!=Imports.COLOR_CLASS || classes.get(target).containsKey(string(selector)));
    }
    Method lookup(long target,long sel) {
        require(hasClass(target),"TARGET");
        Method method=classes.get(target).get(string(sel));
        require(method!=null,"NO_METHOD");
        return method;
    }
    private Method action(long target,long sel) {
        Method method=lookup(target,sel);
        require(method.action,"ACTION_SIGNATURE");
        return method;
    }
    Control hit(double x,double y) {
        if(visible) for(int i=count-1;i>=0;i--) {
            Control c=buttons[i];
            if(c.attached && CGRect.containsPoint(c.x,c.y,c.w,c.h,x,y)) return c;
        }
        return null;
    }
    void moveTo(long time) {
        require(time>=now && time<=604800000L,"CLOCK_RANGE");
        now=time;
    }
    long delay() {return timer==null?-1:Math.max(0,deadline-now);}
    long sender() {return id;}
    Method due() {
        if(delay()!=0) return null;
        Method m=timer;
        if(repeating) deadline+=((now-deadline)/period+1)*period;
        else timer=null;
        return m;
    }
    boolean dispatch(String key,long[] x,long[] d,Display out) {
        if("_CACurrentMediaTime".equals(key)) {
            d[0]=Double.doubleToRawLongBits(now/1000.0);
            return true;
        }
        if("_objc_alloc".equals(key)) {
            require(x[0]==WINDOW && !allocated,"ALLOC");
            allocated=true; x[0]=ROOT; return true;
        }
        if(!"_objc_msgSend".equals(key)) return false;
        long target=x[0];
        if(target!=ROOT && target!=BUTTON && target!=TIMER && target!=id &&
                !(target>=FIRST && target<FIRST+count)) return false;
        String sel=string(x[1]);
        if(target==ROOT) {
            if("initWithFrame:".equals(sel)) {
                require(allocated && !initialized && arg(d,0)==0 && arg(d,1)==0 &&
                    arg(d,2)==DeckSession.WIDTH && arg(d,3)==DeckSession.HEIGHT,"WINDOW");
                initialized=true;
            } else if("addSubview:".equals(sel)) {
                require(initialized && !visible && x[2]>=FIRST && x[2]<FIRST+count,"SUBVIEW");
                Control c=buttons[(int)(x[2]-FIRST)];
                require(!c.attached && c.method!=null && c.w>0 && c.h>0,"ATTACH");
                c.attached=true;
            } else if("makeKeyAndVisible".equals(sel)) {
                require(initialized && !visible,"VISIBLE"); visible=true;
            } else throw fault("WINDOW_SELECTOR");
            out.record("-[UIWindow "+sel+"]");
        } else if(target==BUTTON) {
            require("buttonWithType:".equals(sel) && x[2]==0 && count<buttons.length,"BUTTON");
            Control c=buttons[count]=new Control();
            c.sender=x[0]=FIRST+count++;
            out.record("+[UIButton "+sel+"]");
        } else if(target>=FIRST && target<FIRST+count) {
            Control c=buttons[(int)(target-FIRST)];
            if("tag".equals(sel)) {
                x[0]=c.tag;
                out.record("-[UIView tag]");
                return true;
            }
            require(!c.attached,"CONTROL_STATE");
            if("setTag:".equals(sel)) c.tag=x[2];
            else if("setFrame:".equals(sel)) {
                c.x=arg(d,0); c.y=arg(d,1); c.w=arg(d,2); c.h=arg(d,3);
                require(c.x>=0 && c.y>=0 && c.w>0 && c.h>0 && c.x+c.w<=320 && c.y+c.h<=180,"CONTROL_FRAME");
            } else if("addTarget:action:forControlEvents:".equals(sel)) {
                require(x[4]==64 && c.method==null,"CONTROL_EVENT");
                c.method=action(x[2],x[3]);
            } else throw fault("CONTROL_SELECTOR");
            out.record("-[UIButton "+sel+"]");
        } else if(target==TIMER) {
            require("scheduledTimerWithTimeInterval:target:selector:userInfo:repeats:".equals(sel) &&
                timer==null && x[4]==0 && (x[5]==0 || x[5]==1),"TIMER");
            double millis=arg(d,0)*1000;
            require(millis>=50 && millis<=60000 && Math.round(millis)==millis,"INTERVAL");
            period=(long)millis; deadline=now+period; repeating=x[5]==1;
            timer=action(x[2],x[3]);
            require(id<0xffffff,"TIMER_LIMIT");
            x[0]=++id;
            out.record("+[NSTimer "+sel+"]");
        } else {
            require(timer!=null && "invalidate".equals(sel),"INVALIDATE");
            timer=null;
            out.record("-[NSTimer invalidate]");
        }
        return true;
    }
}
