// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import static local.windeck.ios.MachImage.*;
import static local.windeck.ios.Display.arg;
import static local.windeck.ios.DeckSession.*;

/** One direct UIControl subclass, classic instance methods and an optional instance category.
 * Guest ivars never alias host view metadata. All handles are session-local integers. */
final class ControlViews {
    static final long BASE=0x500000000L, CONTROL=0x710, META=0x711, VIEW=0x712, IMAGE_VIEW=0x713, IMAGE=0x714;
    private static final String BEGIN="beginTrackingWithTouch:withEvent:", MOVE="continueTrackingWithTouch:withEvent:";
    private static final int SLOT=256;
    private final MachImage img;
    final long cls;
    private final int instanceSize;
    private final Map<String,EventLoop.Method> methods=new HashMap<>();
    private final Map<Long,Node> nodes=new HashMap<>();
    private final Map<Long,Sprite> sprites=new HashMap<>();
    private final ByteBuffer heap=ByteBuffer.allocate(8*SLOT).order(ByteOrder.LITTLE_ENDIAN);
    private int count,imageW,imageH;
    private Node window,tracked;
    private boolean visible;

    private long ptr(long a) {return img.data.getLong(img.offset(a,8,1));}
    private int word(long a) {return img.data.getInt(img.offset(a,4,1));}
    private String string(long a) {return img.name(img.offset(a,1,1),img.data.capacity());}
    ControlViews(MachImage image) {
        img=image;
        require(img.controlProfile && img.classes==1 && img.categories<=1 && img.selectorCount>0 &&
                img.symbols.isEmpty() && img.globalBlocks.isEmpty(),"CONTROL_PROFILE");
        cls=ptr(img.classList);
        long meta=ptr(cls),ro=ptr(cls+32);
        require(ptr(cls+8)==CONTROL && ptr(meta+8)==META && word(ro)==0 && word(ro+4)==8,"CONTROL_SUPER");
        instanceSize=word(ro+8);
        require(instanceSize>=8 && instanceSize<=SLOT,"INSTANCE_SIZE");
        String name=string(ptr(ro+24));
        require(name.matches("[A-Za-z_][A-Za-z_0-9]{0,63}"),"CLASS_NAME");
        add(name,ptr(ro+32));
        if(img.categories==1) {
            long cat=ptr(img.categoryList);
            require(ptr(cat+8)==cls && ptr(cat+24)==0,"INSTANCE_CATEGORY");
            add(name,ptr(cat+16));
        }
        require(methods.containsKey(BEGIN) && methods.containsKey(MOVE),"TRACKING_METHODS");
        for(int i=0;i<img.selectorCount;i++) {
            String sel=string(ptr(img.selectors+i*8));
            if(methods.containsKey(sel)) continue;
            switch(sel) {
                case "initWithFrame:": case "makeKeyAndVisible": case "setEnabled:": case "addSubview:":
                case "layoutSubviews": case "sendActionsForControlEvents:": case "setAutoresizingMask:":
                case "locationInView:": case "isTouchInside": case "width": case "height": case "setWidth:":
                case "bounds": case "setUserInteractionEnabled:": case "setClipsToBounds:":
                case "initWithImage:": case "setContentMode:": case "setFrame:":
                // References in unused resource / animation branches only. Dispatch fails closed.
                case "imageNamed:": case "animateWithDuration:animations:": break;
                default: throw fault("CONTROL_SELECTOR");
            }
        }
    }
    private void add(String name,long list) {
        require(word(list)==24,"METHOD_SIZE");
        int n=word(list+4);
        require(n>0 && n<=48,"METHOD_COUNT");
        for(int k=0;k<n;k++) {
            long item=list+8+24*k,sel=ptr(item),pc=ptr(item+16);
            String key=string(sel),type=string(ptr(item+8));
            require(key.matches("[A-Za-z_][A-Za-z_0-9:]{0,95}"),"METHOD_NAME");
            if(key.equals(BEGIN)||key.equals(MOVE)) require(type.equals("B32@0:8@16@24"),"TRACKING_ABI");
            else switch(type) {
                case "v16@0:8": case "@16@0:8": case "d16@0:8": case "q16@0:8": case "B16@0:8":
                case "@24@0:8@16": case "v24@0:8@16": case "v20@0:8B16": case "v24@0:8d16":
                case "v24@0:8q16": case "v28@0:8d16B24": case "v32@0:8d16d24":
                case "@48@0:8{?={?=dd}{?=dd}}16": case "v32@0:8{?=dd}16": break;
                default: throw fault("INSTANCE_ABI");
            }
            img.fetch(pc);
            EventLoop.Method m=new EventLoop.Method(cls,sel,pc,"-["+name+" "+key+"]",false);
            require(methods.put(key,m)==null,"DUPLICATE_SELECTOR");
        }
    }
    private int offset(long addr,int n) {
        int p=span(addr-BASE,n,count*SLOT);
        require(p%SLOT>=8 && p%SLOT+n<=instanceSize && p%n==0,"IVAR_RANGE");
        return p;
    }
    long read(long addr,int n) {
        int p=offset(addr,n);
        return n==1?heap.get(p)&255L:n==4?heap.getInt(p)&0xffffffffL:heap.getLong(p);
    }
    void write(long addr,long v,int n) {
        int p=offset(addr,n);
        if(n==1)heap.put(p,(byte)v);else if(n==4)heap.putInt(p,(int)v);else heap.putLong(p,v);
    }
    EventLoop.Method lookup(long target,long sel) {
        Node v=nodes.get(target);
        return v!=null && v.kind==cls?methods.get(string(sel)):null;
    }
    private static final class Sprite {
        final int w,h;
        final int[] pixels;
        Sprite(int w,int h,int[] data) {
            this.w=w;this.h=h;
            pixels=new int[w*h];
            for(int y=0;y<h;y++)System.arraycopy(data,y*WIDTH,pixels,y*w,w);
        }
    }
    private static final class Node {
        long id,kind;
        double x,y,w,h;
        boolean ready,clip,enabled=true,interactive=true,center;
        Node parent;
        final List<Node> children=new ArrayList<>();
        Sprite sprite;
        boolean contains(double px,double py) {return px>=x && py>=y && px<x+w && py<y+h;}
        void frame(long[] d) {
            x=arg(d,0); y=arg(d,1); w=arg(d,2); h=arg(d,3);
            require(Math.abs(x)<=WIDTH && Math.abs(y)<=HEIGHT && w>=0 && w<=WIDTH && h>=0 && h<=HEIGHT,"FRAME");
        }
        void paint(int[] pixels,double ox,double oy,int l,int t,int r,int b) {
            ox+=x;oy+=y;
            if(clip) {
                l=Math.max(l,Display.edge(ox,WIDTH));t=Math.max(t,Display.edge(oy,HEIGHT));
                r=Math.min(r,Display.edge(ox+w,WIDTH));b=Math.min(b,Display.edge(oy+h,HEIGHT));
            }
            if(sprite!=null) {
                require(center,"IMAGE_MODE");
                int sx=(int)Math.round(ox+(w-sprite.w)/2),sy=(int)Math.round(oy+(h-sprite.h)/2);
                for(int py=Math.max(t,sy);py<Math.min(b,sy+sprite.h);py++)
                    for(int px=Math.max(l,sx);px<Math.min(r,sx+sprite.w);px++) {
                        int value=sprite.pixels[(py-sy)*sprite.w+px-sx];
                        if(value!=0)pixels[py*WIDTH+px]=value;
                    }
            }
            for(Node child:children)child.paint(pixels,ox,oy,l,t,r,b);
        }
    }
    private Node node(long id) {
        Node v=nodes.get(id);require(v!=null,"VIEW_HANDLE");return v;
    }
    private long allocate(long kind) {
        require(nodes.size()<64,"VIEW_LIMIT");
        Node v=new Node();
        if(kind==cls) {
            require(count<8,"INSTANCE_LIMIT");
            v.id=BASE+SLOT*count++;
        } else {
            require(kind==EventLoop.WINDOW || kind==VIEW || kind==IMAGE_VIEW,"ALLOC_CLASS");
            v.id=0x800+nodes.size();
        }
        v.kind=kind;nodes.put(v.id,v);
        return v.id;
    }
    private void attach(Node v,Node child) {
        require(child.ready && child.parent==null && child!=v && child.kind!=EventLoop.WINDOW,"SUBVIEW");
        require(v.kind==EventLoop.WINDOW?child.kind==cls:v.kind==cls?child.kind==VIEW:
            v.kind==VIEW && child.kind==IMAGE_VIEW,"VIEW_TREE");
        child.parent=v;v.children.add(child);
    }
    boolean invoke(String call,long[] x,long[] d,Display out) {
        switch(call) {
            case "_UIGraphicsBeginImageContext":
                require(!visible && imageW==0 && arg(d,0)>=1 && arg(d,0)<=64 && arg(d,1)>=1 && arg(d,1)<=64,"IMAGE_SIZE");
                imageW=(int)arg(d,0);imageH=(int)arg(d,1);
                Arrays.fill(out.pixels,0);return true;
            case "_UIGraphicsGetImageFromCurrentImageContext":
                require(imageW>0 && sprites.size()<8,"IMAGE_LIMIT");
                x[0]=0x900+sprites.size();sprites.put(x[0],new Sprite(imageW,imageH,out.pixels));return true;
            case "_UIGraphicsEndImageContext":
                require(imageW>0,"IMAGE_CONTEXT");imageW=0;return true;
            case "_objc_alloc":x[0]=allocate(x[0]);return true;
            case "_objc_msgSend":case "_objc_msgSendSuper2":break;
            default:return false;
        }
        String sel=string(x[1]);
        if(x[0]==Display.TOUCH && sel.equals("locationInView:") && out.hasTouch()) {
            require(tracked!=null && x[2]==tracked.id,"TOUCH_VIEW");
            d[0]=Double.doubleToRawLongBits(out.px-tracked.x);
            d[1]=Double.doubleToRawLongBits(out.py-tracked.y);
            out.record("-[UITouch locationInView:]");return true;
        }
        Node v=node(x[0]);
        if(call.equals("_objc_msgSendSuper2"))require(v.kind==cls,"SUPER_TARGET");
        if(sel.equals("initWithFrame:")) {
            require(!v.ready && v.kind!=IMAGE_VIEW,"VIEW_INIT");v.frame(d);v.ready=true;
        } else if(sel.equals("initWithImage:")) {
            require(!v.ready && v.kind==IMAGE_VIEW && sprites.containsKey(x[2]),"IMAGE_INIT");
            v.sprite=sprites.get(x[2]);v.ready=true;
        } else {
            require(v.ready,"UNINITIALIZED");
            switch(sel) {
                case "width":d[0]=Double.doubleToRawLongBits(v.w);break;
                case "height":d[0]=Double.doubleToRawLongBits(v.h);break;
                case "setWidth:":v.w=arg(d,0);require(v.w>=0 && v.w<=WIDTH,"WIDTH");break;
                case "bounds":d[0]=d[1]=0;d[2]=Double.doubleToRawLongBits(v.w);d[3]=Double.doubleToRawLongBits(v.h);break;
                case "setFrame:":v.frame(d);break;
                case "setEnabled:":v.enabled=x[2]!=0;break;
                case "setUserInteractionEnabled:":v.interactive=x[2]!=0;break;
                case "setClipsToBounds:":v.clip=x[2]!=0;break;
                case "setContentMode:":require(x[2]==4,"CONTENT_MODE");v.center=true;break;
                case "addSubview:":attach(v,node(x[2]));break;
                case "setAutoresizingMask:":require((x[2]&~18L)==0,"RESIZE_MASK");break;
                case "makeKeyAndVisible":
                    require(!visible && v.kind==EventLoop.WINDOW && v.x==0 && v.y==0 && v.w==WIDTH && v.h==HEIGHT,"WINDOW");
                    visible=true;window=v;break;
                case "layoutSubviews":break;
                case BEGIN:case MOVE:require(v==tracked,"TRACKING");x[0]=1;break;
                case "isTouchInside":x[0]=v==tracked && v.contains(out.px,out.py)?1:0;break;
                case "sendActionsForControlEvents:":require(v.kind==cls && x[2]==4096,"CONTROL_EVENT");
                    out.record("UIControlEventValueChanged");break;
                default:throw fault("UNSUPPORTED_VIEW_METHOD");
            }
        }
        out.record("UIKit "+sel);
        return true;
    }
    EventLoop.Method event(int phase,double px,double py) {
        if(phase==BEGAN) {
            tracked=null;
            for(int i=window.children.size()-1;i>=0;i--) {
                Node v=window.children.get(i);
                if(v.enabled && v.interactive && v.contains(px,py)) {tracked=v;break;}
            }
        } else if(phase!=MOVED)tracked=null;
        if(tracked==null)return null;
        EventLoop.Method m=methods.get(phase==BEGAN?BEGIN:MOVE);
        return new EventLoop.Method(tracked.id,m.sel,m.pc,m.label,false);
    }
    void finish(int result) {if((result&1)==0)tracked=null;}
    void render(Display out) {
        require(visible && imageW==0 && !window.children.isEmpty(),"VIEW_STATE");
        Arrays.fill(out.pixels,0xff101820);
        window.paint(out.pixels,0,0,0,0,WIDTH,HEIGHT);
    }
}
