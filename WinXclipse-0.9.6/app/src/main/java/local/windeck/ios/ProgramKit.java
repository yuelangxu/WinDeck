// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.*;
import static local.windeck.ios.MachImage.*;

/** The controller, view tree, actions, strings and preferences originate in the guest. */
final class ProgramKit {
    private static final long FIRST=0x5000,SCREEN=0x2400;
    static final class Font {
        final int size;final boolean bold;
        Font(double points,double weight){require(points>=8&&points<=48,"FONT_SIZE");size=(int)Math.round(points);bold=weight>=.30;}
    }
    static final class Node {
        final long id;
        final String kind;
        final List<Node> children=new ArrayList<>();
        Node parent;
        String text="",outlet="",action;
        String[] segments;
        int corner,background,foreground=0xff151b22,track=0xffdae5f5;
        int axis,distribution,alignment,spacing,lines=1,align;
        int left,right,top,bottom,paddingX,paddingY,shadowColor,shadowY,shadowRadius;
        int x,y,w,h;
        long events;
        double minimum=0,maximum=100,value;
        float progress,shadowAlpha;
        int thickness=2;
        boolean automatic=true,largeTitle;
        Font font=new Font(16,0);
        Node(long id,String kind){this.id=id;this.kind=kind;}
        void add(Node child){
            require(child.parent==null&&child!=this&&children.size()<16,"PROGRAM_CHILD");
            for(Node p=this;p!=null;p=p.parent)require(p!=child,"PROGRAM_CYCLE");
            child.parent=this;children.add(child);
        }
        boolean is(String type){return kind.equals(type);}
    }
    private static final class Anchor {
        final Node view;final String attr;
        Anchor(Node v,String a){view=v;attr=a;}
    }
    private static final class Constraint {
        final Anchor child,parent;
        final int constant;
        Constraint(Anchor a,Anchor b,double n){
            require(a.attr.equals(b.attr)&&a.view.parent==b.view&&Math.abs(n)<=80,"PIN_ANCHOR");
            child=a;parent=b;constant=(int)Math.round(n);
        }
        void apply(){
            Node v=child.view;
            switch(child.attr){
                case "topAnchor":v.top=constant;break;
                case "bottomAnchor":v.bottom=-constant;break;
                case "leadingAnchor":v.left=constant;break;
                case "trailingAnchor":v.right=-constant;break;
                case "widthAnchor":require(constant==0,"PIN_WIDTH");break;
                default:throw fault("PIN_EDGE");
            }
            require(v.top>=0&&v.bottom>=0&&v.left>=0&&v.right>=0,"PIN_NEGATIVE");
        }
    }
    final StoryApp app;
    final boolean volatileOnly;
    private final ObjCHeap heap;
    private final ProgramFoundation foundation;
    final ProgramServices services;
    private final ArrayList<Node> views=new ArrayList<>();
    final Node root,navigation;
    Node window,nav,barAction;
    private boolean visible;
    private final ProgramSurface surface;
    ProgramKit(StoryApp a,DeckDefaults d){
        app=a;heap=a.heap;volatileOnly=d.volatileOnly();
        foundation=new ProgramFoundation(a,d);services=new ProgramServices(a,a.image);
        root=make("UIView");navigation=make("UINavigationItem");
        surface=new ProgramSurface(this);
    }
    private Node make(String kind){
        require(views.size()<64,"VIEW_CAP");
        Node v=new Node(FIRST+views.size(),kind);views.add(v);return v;
    }
    private Node node(long id){return views.get(span(id-FIRST,1,views.size()));}
    void outlet(String key,long arg,String signature){
        if(key.startsWith("set")&&key.endsWith(":")&&key.length()>4 && "v24@0:8@16".equals(signature)
                && arg>=FIRST && arg<FIRST+views.size()){
            node(arg).outlet=Character.toLowerCase(key.charAt(3))+key.substring(4,key.length()-1);
        }
    }
    long alloc(long type,Display f){
        String kind=ProgramProfile.kind(type);
        require(kind!=null,"PROGRAM_ALLOC_CLASS");
        switch(kind){
            case "UIWindow":case "UINavigationController":case "UIBarButtonItem":case "UIScrollView":case "UIView":
            case "UILabel":case "UIProgressView":case "UIStackView":case "UIStepper":case "UISegmentedControl":
                return make(kind).id;
            case "NSDateFormatter":return foundation.formatter();
            default:return services.alloc(kind,f);
        }
    }
    private static int channel(double v){
        require(v>=0&&v<=1,"CHANNEL");return (int)Math.round(v*255);
    }
    private static int color(long[] d,boolean gray){
        int r=channel(Display.arg(d,0)),g=gray?r:channel(Display.arg(d,1)),b=gray?r:channel(Display.arg(d,2));
        return channel(Display.arg(d,gray?1:3))<<24|r<<16|g<<8|b;
    }
    private int paint(long v){
        Object c=heap.get(v);require(c instanceof Integer,"UI_COLOR");return (Integer)c;
    }
    private long factory(String type,String key,long a,long[] d){
        switch(type){
            case "UIScreen":require(key.equals("mainScreen"),"SCREEN");return SCREEN;
            case "UIButton":require(key.equals("buttonWithType:")&&a==1,"BUTTON");return make(type).id;
            case "UIColor":
                switch(key){
                    case "whiteColor":return heap.box(0xffffffff);
                    case "blackColor":return heap.box(0xff000000);
                    case "colorWithRed:green:blue:alpha:":return heap.box(color(d,false));
                    case "colorWithWhite:alpha:":return heap.box(color(d,true));
                    default:throw fault("COLOR_SELECTOR");
                }
            case "UIFont":
                require(key.equals("systemFontOfSize:")||key.equals("systemFontOfSize:weight:")
                        ||key.equals("monospacedDigitSystemFontOfSize:weight:"),"FONT_SELECTOR");
                return heap.box(new Font(Display.arg(d,0),key.endsWith("weight:")?Display.arg(d,1):0));
            case "NSLayoutConstraint":
                require(key.equals("activateConstraints:"),"LAYOUT_SELECTOR");
                for(long ptr:foundation.array(a)){
                    Object entry=heap.get(ptr);require(entry instanceof Constraint,"PIN_TYPE");((Constraint)entry).apply();
                }
                return 0;
            default:throw fault("PROGRAM_CLASS_SELECTOR");
        }
    }
    private static int small(long v){require(v>=0&&v<=100,"LAYOUT_NUMBER");return (int)v;}
    private static int points(double n){require(n>=0&&n<=100,"LAYOUT_POINTS");return (int)Math.round(n);}
    private static float unit(long d){
        float n=Float.intBitsToFloat((int)d);
        require(n>=0&&n<=1,"UNIT_RANGE");return n;
    }
    private void action(Node v,long target,long sel,long events){
        require(target==app.controller&&target!=0&&v.action==null,"PROGRAM_TARGET");
        String key=app.types.selector(sel);
        String type=key.endsWith(":")?"v24@0:8@16":"v16@0:8";
        app.heap.kind(target).method(key,type);
        require(events==64||events==4096,"CONTROL_EVENT");
        v.action=key;v.events=events;
    }
    void message(String key,long[] x,long[] d,Core cpu,Display f){
        long self=x[0],a=x[2],b=x[3],c=x[4];
        if(foundation.message(key,x,cpu)||services.message(key,x,cpu,f))return;
        String type=ProgramProfile.kind(self);
        if(type!=null){x[0]=factory(type,key,a,d);return;}
        if(self==SCREEN&&key.equals("bounds")){
            d[0]=d[1]=0;d[2]=Double.doubleToRawLongBits(ProgramProfile.WIDTH);d[3]=Double.doubleToRawLongBits(ProgramProfile.HEIGHT);return;
        }
        if(self==app.controller){
            if(key.equals("view"))x[0]=root.id;
            else if(key.equals("navigationItem"))x[0]=navigation.id;
            else if(key.equals("navigationController"))x[0]=nav.id;
            else throw fault("CONTROLLER_SELECTOR");
            return;
        }
        Object boxed=heap.get(self);
        if(boxed instanceof Integer&&key.equals("CGColor"))return;
        if(boxed instanceof Anchor){
            require(heap.get(a) instanceof Anchor && (key.equals("constraintEqualToAnchor:")||key.equals("constraintEqualToAnchor:constant:")),"ANCHOR_SELECTOR");
            x[0]=heap.box(new Constraint((Anchor)boxed,(Anchor)heap.get(a),key.endsWith("constant:")?Display.arg(d,0):0));
            return;
        }
        Node v=node(self);
        switch(key){
            case "initWithFrame:":
                require(v.is("UIWindow")&&window==null && Display.arg(d,0)==0 && Display.arg(d,1)==0
                        &&Display.arg(d,2)==ProgramProfile.WIDTH && Display.arg(d,3)==ProgramProfile.HEIGHT,"WINDOW_FRAME");
                window=v;break;
            case "initWithRootViewController:":
                require(v.is("UINavigationController")&&nav==null&&app.controller!=0&&a==app.controller,"NAV_INIT");
                nav=v;break;
            case "setRootViewController:":require(v==window&&nav!=null&&nav.id==a,"WINDOW_ROOT");v.add(nav);break;
            case "makeKeyAndVisible":require(v==window&&nav!=null&&nav.parent==v,"WINDOW_READY");visible=true;break;
            case "initWithBarButtonSystemItem:target:action:":
                require(a==9&&v.is("UIBarButtonItem"),"BAR_ITEM");
                action(v,b,c,64);break;
            case "setRightBarButtonItem:":require(v==navigation&&node(a).is("UIBarButtonItem"),"NAV_ITEM");barAction=node(a);break;
            case "setPrefersLargeTitles:":v.largeTitle=a!=0;break;
            case "navigationBar":case "safeAreaLayoutGuide":case "layer":case "titleLabel":break;
            case "topAnchor":case "leadingAnchor":case "trailingAnchor":case "bottomAnchor":case "widthAnchor":
                x[0]=heap.box(new Anchor(v,key));break;
            case "setTranslatesAutoresizingMaskIntoConstraints:":v.automatic=a!=0;break;
            case "addSubview:":v.add(node(a));break;
            case "setBackgroundColor:":v.background=paint(a);break;
            case "setTitle:":case "setText:":v.text=heap.string(a);break;
            case "setTitle:forState:":require(b==0,"TITLE_STATE");v.text=heap.string(a);break;
            case "setTitleColor:forState:":require(b==0,"TITLE_STATE");v.foreground=paint(a);break;
            case "setFont:":require(heap.get(a) instanceof Font,"UI_FONT");v.font=(Font)heap.get(a);break;
            case "setTextColor:":case "setProgressTintColor:":v.foreground=paint(a);break;
            case "setTrackTintColor:":v.track=paint(a);break;
            case "setNumberOfLines:":v.lines=small(a);break;
            case "setTextAlignment:":v.align=small(a);break;
            case "initWithProgressViewStyle:":require(a==0,"PROGRESS_STYLE");break;
            case "setProgress:":v.progress=unit(d[0]);break;
            case "setTransform:":
                require(Double.longBitsToDouble(cpu.word(a))==1 && cpu.word(a+8)==0 && cpu.word(a+16)==0
                        &&cpu.word(a+32)==0&&cpu.word(a+40)==0,"BAR_TRANSFORM");
                v.thickness=points(2*Double.longBitsToDouble(cpu.word(a+24)));break;
            case "initWithArrangedSubviews:":
                require(v.is("UIStackView"),"STACK_KIND");
                for(long id:foundation.array(a))v.add(node(id));break;
            case "setAxis:":v.axis=small(a);break;
            case "setDistribution:":v.distribution=small(a);break;
            case "setAlignment:":v.alignment=small(a);break;
            case "setSpacing:":v.spacing=points(Display.arg(d,0));break;
            case "setCornerRadius:":v.corner=points(Display.arg(d,0));break;
            case "setShadowColor:":v.shadowColor=paint(a);break;
            case "setShadowOpacity:":v.shadowAlpha=unit(d[0]);break;
            case "setShadowRadius:":v.shadowRadius=points(Display.arg(d,0));break;
            case "setShadowOffset:":require(Display.arg(d,0)==0,"SHADOW_X");v.shadowY=points(Display.arg(d,1));break;
            case "setContentEdgeInsets:":
                require(Display.arg(d,0)==Display.arg(d,2)&&Display.arg(d,1)==Display.arg(d,3),"BUTTON_INSETS");
                v.paddingY=points(Display.arg(d,0));v.paddingX=points(Display.arg(d,1));break;
            case "addTarget:action:forControlEvents:":action(v,a,b,c);break;
            case "setMinimumValue:":v.minimum=Display.arg(d,0);break;
            case "setMaximumValue:":v.maximum=Display.arg(d,0);break;
            case "setValue:":v.value=Math.min(v.maximum,Math.max(v.minimum,Display.arg(d,0)));break;
            case "value":d[0]=Double.doubleToRawLongBits(v.value);break;
            case "initWithItems:":{
                long[] items=foundation.array(a);require(items.length<=6,"SEGMENTS");
                v.segments=new String[items.length];
                for(int i=0;i<items.length;i++)v.segments[i]=heap.string(items[i]);break;
            }
            case "setSelectedSegmentIndex:":v.value=span(a,1,v.segments.length);break;
            case "selectedSegmentIndex":x[0]=(int)v.value;break;
            default:throw fault("VIEW_SELECTOR_"+key);
        }
    }
    void ready(Display f){require(visible&&app.controller!=0,"NO_ROOT");services.permission(f);}
    void finish(Display f,boolean active){
        surface.render(f,active);
        services.finish();foundation.commit();
    }
    void fire(Node view,Display f){
        String key=view.action;
        app.send(app.controller,key,key.endsWith(":")?"v24@0:8@16":"v16@0:8",view.id,0,f);
    }
    void event(int phase,double x,double y,Display f){surface.event(phase,x,y,f);}
    void cancel(){surface.cancel();}
}
