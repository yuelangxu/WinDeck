// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.math.BigDecimal;
import static local.windeck.ios.MachImage.*;
import static local.windeck.ios.ObjCTypes.*;

/** A single suspended UIApplicationMain and bounded instance-method callbacks. */
final class StoryApp {
    static final long APPLICATION=0x1100, WINDOW=0x1101, VIEW=0x1102, RESOURCES=0x1103,
            FILE_URL=0x1104, AUDIO=0x1105, POOL=0x1106, TOUCHES=0x1107, TOUCH=0x1108;
    final ObjCTypes types;
    final ObjCHeap heap;
    private final MachImage image;
    long delegate,controller;
    private StoryLayout scene;
    String[] texts;
    final static long NULL_VALUE=0x110c,SPACE_SET=0x110d;
    DecimalPad pad;
    private boolean[] fitting;
    private StoryLayout.Item down,pressed;
    private int tapCount;
    private boolean active;
    private StorySurface surface;
    private static final class LineLimit extends RuntimeException {
        private static final long serialVersionUID=1L;
    }
    private Core main;
    int steps;
    java.util.BitSet visited;
    StoryApp(MachImage image) {
        this.image=image;
        types=new ObjCTypes(image);
        heap=new ObjCHeap(types);
    }
    StoryApp(MachImage image,StoryLayout layout) {
        this(image);
        scene=layout;
        texts=new String[layout.items.length];
        fitting=new boolean[texts.length];
        for(int i=0;i<texts.length;i++)texts[i]=layout.items[i].text;
        if(layout.hasFields)pad=new DecimalPad(this,layout);
        surface=new StorySurface(layout);
    }
    void enter(Display f) {
        require(main==null,"APP_REENTRY");
        main=new Core(image,f);
        main.visited=visited;
        main.run(image.entry,0,0);
        require(main.suspended!=0 && delegate!=0,"APP_DID_NOT_LAUNCH");
        steps=main.steps;
    }
    long send(long obj,String key,String type,long a,long b,Display f) {
        return send(obj,key,type,a,b,0,0,f);
    }
    long send(long obj,String key,String type,long a,long b,long c,long e,Display f) {
        Method m=heap.kind(obj).method(key,type);
        Core cpu=new Core(image,f);
        cpu.visited=visited;
        cpu.message(obj,m.sel,a,b);
        cpu.extra(c,e);
        f.record(m.label);
        try {cpu.run(m.pc,0,0,Core.STEP_LIMIT-steps);}
        finally {steps+=cpu.steps;}
        return cpu.returned();
    }
    private void optional(long obj,String key,String encoding,long arg,Display f) {
        if(heap.kind(obj).methods.containsKey(key))send(obj,key,encoding,arg,0,f);
    }
    private void notifyDelegate(String key,Display f) {
        optional(delegate,key,"v24@0:8@16",APPLICATION,f);
    }
    void launch(Display f) {
        enter(f);
        controller=heap.alloc(types.names.get(scene.controller));
        optional(delegate,"setWindow:","v24@0:8@16",WINDOW,f);
        for(StoryLayout.Item item:scene.items)if(item.setter!=null)send(controller,item.setter,"v24@0:8@16",item.handle,0,f);
        for(String key:scene.constraintOutlets.keySet())
            send(controller,StoryLayout.setter(key),"v24@0:8@16",scene.constraintOutlets.get(key),0,f);
        require((send(delegate,"application:didFinishLaunchingWithOptions:","B32@0:8@16@24",APPLICATION,0,f)&255)==1,"APP_LAUNCH");
        send(controller,"viewDidLoad","v16@0:8",0,0,f);
        if(pad!=null)pad.flush(f);
        notifyDelegate("applicationDidBecomeActive:",f);
        active=true;
        finish(f);
    }
    private void finish(Display f) {
        heap.collect();
        surface.render(f,texts,fitting,pressed,pad);
    }
    void validateEdit(String field,String expected,int at,int n,String value) {
        if(!active)throw new IllegalStateException("APP_INACTIVE");
        if(pad==null)throw new IllegalStateException("NO_FIELDS");
        pad.validate(field,expected,at,n,value);
    }
    void edit(int at,int n,String value,Display f) {
        steps=0;
        pad.edit(at,n,value,f);pad.flush(f);
        finish(f);
    }
    void event(int phase,double x,double y,int count,Display f) {
        if(!active)throw new IllegalStateException("APP_INACTIVE");
        steps=0;
        if(pad!=null) {pad.event(phase,x,y,f);finish(f);return;}
        StoryLayout.Item target=scene.hit(x,y);
        if(phase==-1 || phase==DeckSession.BEGAN) {
            down=pressed=target;
            if(target==null) {
                tapCount=count;
                optional(controller,"touchesBegan:withEvent:","v32@0:8@16@24",TOUCHES,f);
            }
        }
        if(phase==DeckSession.MOVED)pressed=target==down?down:null;
        if(phase==-1 || phase==DeckSession.ENDED || phase==DeckSession.CANCELLED) {
            boolean activate=target!=null && target==down && phase!=DeckSession.CANCELLED;
            down=pressed=null;
            if(activate) {
                ObjCHeap.Saved saved=new ObjCHeap.Saved(heap);
                String[] before=texts.clone();
                boolean[] flags=fitting.clone();
                try {send(controller,target.action,"v24@0:8@16",target.handle,0,f);}
                catch(LineLimit tooLong) {
                    heap.restore(saved);texts=before;fitting=flags;
                    f.record("input limit");f.inputLimited=true;
                }
            }
        }
        finish(f);
    }
    void signal(DeckSession.Signal what,Display f) {
        steps=0;
        switch(what) {
            case BACKGROUND:
                if(active) {
                    down=pressed=null;
                    if(pad!=null)pad.cancel();
                    notifyDelegate("applicationWillResignActive:",f);
                    notifyDelegate("applicationDidEnterBackground:",f);
                    active=false;
                }
                break;
            case FOREGROUND:
                if(!active) {
                    notifyDelegate("applicationWillEnterForeground:",f);
                    notifyDelegate("applicationDidBecomeActive:",f);
                    active=true;
                }
                break;
            case MEMORY_WARNING:optional(controller,"didReceiveMemoryWarning","v16@0:8",0,f);break;
            case SHAKE:
                if(!active)throw new IllegalStateException("APP_INACTIVE");
                optional(controller,"motionEnded:withEvent:","v32@0:8q16@24",1,f);break;
            case TERMINATE:
                if(active)notifyDelegate("applicationWillResignActive:",f);
                notifyDelegate("applicationWillTerminate:",f);
                down=pressed=null;active=false;break;
            default:throw fault("APP_SIGNAL");
        }
        finish(f);
    }
    private static String format(double n) {
        if(Double.isNaN(n))return "nan";
        if(Double.isInfinite(n))return n<0?"-inf":"inf";
        String plain=BigDecimal.valueOf(n).stripTrailingZeros().toPlainString();
        return plain.length()<=24?plain:Double.toString(n);
    }
    private long dispatch(long[] x,long[] d,Core cpu,Display f,boolean parent) {
        if(parent) {
            long obj=cpu.superField(0);
            require(heap.kind(obj).address==cpu.superField(8),"SUPER_CLASS");
            x[0]=obj;
        }
        long self=x[0],arg=x[2];
        String key=types.selector(x[1]);
        if(self==0) {
            f.record("nil "+key);
            d[0]=d[1]=d[2]=d[3]=0;
            return 0;
        }
        if(self>=ObjCHeap.BASE) {
            Kind kind=heap.kind(self);
            Method m=parent?null:kind.methods.get(key);
            if(m!=null){f.record(m.label);return m.pc;}
            if(key.equals("init") && kind.parent==OBJECT)return 0;
            if(kind.parent==CONTROLLER) {
                if(key.equals("viewDidLoad") || key.equals("didReceiveMemoryWarning"))return 0;
                if(key.equals("view")){x[0]=VIEW;return 0;}
                if(key.equals("navigationItem") && scene.title!=null){x[0]=DecimalPad.NAVIGATION;return 0;}
            }
            throw fault("APP_INSTANCE_MESSAGE");
        }
        if(types.classes.containsKey(self) && key.equals("class"))return 0;
        f.record("framework "+key);
        if(pad!=null && pad.message(key,x))return 0;
        if(self==NULL && key.equals("null"))x[0]=NULL_VALUE;
        else if(self==CHARSET && key.equals("whitespaceAndNewlineCharacterSet"))x[0]=SPACE_SET;
        else if(self==NUMBER && key.equals("numberWithInt:"))x[0]=heap.value((double)(int)arg);
        else if(self==NUMBER && key.equals("numberWithDouble:"))x[0]=heap.value(Double.longBitsToDouble(d[0]));
        else if(self==BUNDLE && key.equals("mainBundle"))x[0]=RESOURCES;
        else if(self==RESOURCES && key.equals("resourcePath"))x[0]=heap.value("/Bundle");
        else if(self==STRING && key.equals("stringWithFormat:")) {
            String fmt=heap.string(arg);
            if(fmt.equals("%d")) {x[0]=heap.value(Integer.toString((int)cpu.stackArg(0,4)));return 0;}
            if(fmt.equals("%.3lf")) {
                long bits=cpu.stackArg(0,8);
                double n=Double.longBitsToDouble(bits);
                require(Double.isFinite(n) && Math.abs(n)<1e12,"FORMAT_DOUBLE");
                String magnitude=new BigDecimal(Math.abs(n)).setScale(3,java.math.RoundingMode.HALF_EVEN).toPlainString();
                x[0]=heap.value(bits<0?"-"+magnitude:magnitude);
                return 0;
            }
            require(fmt.startsWith("%@/") && fmt.substring(3).matches("[A-Za-z0-9_-]+[.][A-Za-z0-9]{1,8}"),"APP_FORMAT");
            x[0]=heap.value(heap.string(cpu.stackArg(0,8))+fmt.substring(2));
        } else if(self==URL && key.equals("fileURLWithPath:")) {
            require(heap.string(arg).matches("/Bundle/[A-Za-z0-9_-]+[.][A-Za-z0-9]{1,8}"),"APP_PATH");
            x[0]=FILE_URL;
        } else if(self==AUDIO && key.equals("initWithContentsOfURL:error:")) {
            require(arg==FILE_URL && x[3]==0,"APP_AUDIO");
            // No media in this bundle profile. Report nil, never open a file or pretend to play it.
            x[0]=0;
            f.record("AVAudioPlayer missing resource");
        } else if(self==TOUCHES && key.equals("anyObject"))x[0]=TOUCH;
        else if(self==TOUCH && key.equals("tapCount"))x[0]=tapCount;
        else if(self==TOUCH && key.equals("locationInView:")) {
            require(arg==VIEW && tapCount>0,"APP_TOUCH");
            d[0]=Double.doubleToRawLongBits(f.px);d[1]=Double.doubleToRawLongBits(f.py);
        } else if(scene!=null && scene.at(self)!=null) {
            int index=(int)(self-StoryLayout.FIRST);
            StoryLayout.Item item=scene.items[index];
            if(key.equals("frame")) {
                d[0]=Double.doubleToRawLongBits(item.x); d[1]=Double.doubleToRawLongBits(item.y);
                d[2]=Double.doubleToRawLongBits(item.w); d[3]=Double.doubleToRawLongBits(item.h);
            } else if(item.button && key.equals("currentTitle"))x[0]=heap.value(item.text);
            else if(!item.button && key.equals("text"))x[0]=heap.value(texts[index]);
            else if(!item.button && key.equals("setText:")) {
                String s=arg==0?"":heap.string(arg);
                String[] lines=s.split("\\n",-1);
                if(lines.length>item.lines)throw new LineLimit();
                for(String line:lines)if(line.length()>24)throw new LineLimit();
                texts[index]=s;
            } else if(!item.button && key.equals("setAdjustsFontSizeToFitWidth:"))fitting[index]=arg!=0;
            else throw fault("APP_VIEW_MESSAGE");
        } else if(heap.get(self)!=null) {
            Object v=heap.get(self);
            if(key.equals("isEqual:") || key.equals("isEqualToString:"))x[0]=v.equals(heap.get(arg))?1:0;
            else if(key.equals("stringByTrimmingCharactersInSet:")) {
                require(arg==SPACE_SET,"STRING_SET");
                x[0]=heap.value(heap.string(self).trim());
            } else if(key.equals("stringByReplacingCharactersInRange:withString:")) {
                String base=heap.string(self),replacement=heap.string(x[4]);
                int at=span(arg,x[3],base.length());
                x[0]=heap.value(base.substring(0,at)+replacement+base.substring(at+(int)x[3]));
            }
            else if(key.equals("stringByAppendingString:"))x[0]=heap.value(heap.string(self)+heap.string(arg));
            else if(key.equals("stringValue") && v instanceof Double)x[0]=heap.value(format((Double)v));
            else if(key.equals("doubleValue") || key.equals("floatValue")) {
                double q;
                if(v instanceof Double)q=(Double)v;
                else {
                    String s=heap.string(self);
                    require(s.matches("[0-9]{1,64}") || DecimalPad.numeric(s),"APP_NUMBER");
                    q=s.isEmpty() || s.equals("-") || s.equals(".") || s.equals("-.")?0:Double.parseDouble(s);
                }
                d[0]=key.equals("floatValue")?Float.floatToRawIntBits((float)q)&0xffffffffL:Double.doubleToRawLongBits(q);
            } else throw fault("APP_VALUE_MESSAGE");
        } else throw fault("APP_FRAMEWORK_MESSAGE");
        return 0;
    }
    long invoke(String call,long[] x,long[] d,Core cpu,Display f) {
        switch(call) {
            case "_objc_msgSend":return dispatch(x,d,cpu,f,false);
            case "_objc_msgSendSuper2":return dispatch(x,d,cpu,f,true);
            case "_objc_autoreleasePoolPush":require(cpu==main && delegate==0,"APP_POOL");x[0]=POOL;break;
            case "_objc_autoreleasePoolPop":require(cpu==main && x[0]==POOL,"APP_POOL");break;
            case "_objc_retain":case "_objc_release":case "_objc_retainAutoreleasedReturnValue":
            case "_objc_autoreleaseReturnValue":break;
            case "_objc_storeStrong":case "_objc_storeWeak":heap.write(x[0],x[1],8);x[0]=x[1];break;
            case "_objc_loadWeakRetained":x[0]=heap.read(x[0],8);break;
            case "_objc_destroyWeak":heap.write(x[0],0,8);break;
            case "_NSLog":require(!heap.string(x[0]).contains("%"),"APP_LOG_FORMAT");break;
            case "_objc_alloc":
                if(x[0]==PLAYER)x[0]=AUDIO;
                else if(pad!=null && x[0]==GESTURE)x[0]=DecimalPad.TAP;
                else if(pad!=null && x[0]==BAR)x[0]=DecimalPad.ITEM;
                else throw fault("APP_ALLOC");
                break;
            case "_objc_alloc_init":{
                Kind kind=types.classes.get(x[0]);
                require(kind!=null && kind.parent==OBJECT,"APP_INIT");
                x[0]=heap.alloc(kind);
                Method init=kind.methods.get("init");
                if(init!=null) {
                    kind.method("init","@16@0:8");
                    x[1]=init.sel;
                    f.record(init.label);
                    return init.pc;
                }
                break;
            }
            case "_NSStringFromClass":{
                Kind kind=types.classes.get(x[0]);
                require(kind!=null,"APP_CLASS_REF");
                x[0]=heap.value(kind.name);
                break;
            }
            case "_UIApplicationMain":{
                require(cpu==main && delegate==0 && x[0]==0 && x[1]==0 && x[2]==0,"APP_MAIN");
                Kind kind=types.names.get(heap.string(x[3]));
                require(kind!=null && kind.parent==RESPONDER,"APP_DELEGATE");
                delegate=heap.alloc(kind);
                x[0]=0;
                break;
            }
            case "_CGRectContainsPoint":
                x[0]=CGRect.containsPoint(Display.arg(d,0),Display.arg(d,1),Display.arg(d,2),Display.arg(d,3),
                        Display.arg(d,4),Display.arg(d,5))?1:0;
                break;
            default:throw fault("APP_CALL");
        }
        return 0;
    }
}
