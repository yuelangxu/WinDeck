// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.*;
import static local.windeck.ios.MachImage.*;

/** Classic, absolute Objective-C metadata. Only direct subclasses of the supported roots. */
final class ObjCTypes {
    static final long OBJECT=0x1000, RESPONDER=0x1002, CONTROLLER=0x1004,
        STRING=0x1010, NUMBER=0x1011, BUNDLE=0x1012, URL=0x1013, PLAYER=0x1014, NULL=0x1015, CHARSET=0x1016, GESTURE=0x1017, BAR=0x1018, CONFIGURATION=0x1019, COLOR=0x101a;
    static long binding(String name) {
        switch(name) {
            case "_OBJC_CLASS_$_NSObject":return OBJECT;
            case "_OBJC_CLASS_$_UIResponder":return RESPONDER;
            case "_OBJC_METACLASS_$_UIResponder":return RESPONDER+1;
            case "_OBJC_CLASS_$_UIViewController":return CONTROLLER;
            case "_OBJC_METACLASS_$_UIViewController":return CONTROLLER+1;
            case "_OBJC_CLASS_$_NSString":return STRING;
            case "_OBJC_CLASS_$_NSNumber":return NUMBER;
            case "_OBJC_CLASS_$_NSBundle":return BUNDLE;
            case "_OBJC_CLASS_$_NSURL":return URL;
            case "_OBJC_CLASS_$_AVAudioPlayer":return PLAYER;
            case "_OBJC_CLASS_$_NSNull":return NULL;
            case "_OBJC_CLASS_$_NSCharacterSet":return CHARSET;
            case "_OBJC_CLASS_$_UITapGestureRecognizer":return GESTURE;
            case "_OBJC_CLASS_$_UIBarButtonItem":return BAR;
            case "_OBJC_CLASS_$_UISceneConfiguration":return CONFIGURATION;
            case "_OBJC_CLASS_$_UIColor":return COLOR;
            default:throw fault("APP_BIND");
        }
    }
    static final class Method {
        final long sel,pc;
        final String label,type;
        Method(long s,long p,String label,String type){sel=s;pc=p;this.label=label;this.type=type;}
    }
    static final class Kind {
        final String name;
        final long address,parent;
        final int size;
        final Map<String,Method> methods=new LinkedHashMap<>();
        Kind(String n,long a,long p,int s){name=n;address=a;parent=p;size=s;}
        Method method(String name,String type) {
            Method m=methods.get(name);
            require(m!=null && m.type.equals(type),"APP_SIGNATURE");
            return m;
        }
    }
    private final MachImage image;
    final Map<Long,Kind> classes=new LinkedHashMap<>();
    final Map<String,Kind> names=new LinkedHashMap<>();
    final Map<Long,String> literals=new LinkedHashMap<>();
    private final Map<Long,String> selectors=new HashMap<>();
    private long ptr(long a){return image.data.getLong(image.offset(a,8,1));}
    private int word(long a){return image.data.getInt(image.offset(a,4,1));}
    private String name(long a) {
        int p=image.offset(a,1,1);
        String s=image.name(p,image.data.capacity());
        image.offset(a,s.length()+1,1);
        require(s.indexOf('\ufffd')<0,"APP_ASCII");
        return s;
    }
    String selector(long addr) {
        String key=selectors.get(addr);
        require(key!=null,"APP_SELREF");
        return key;
    }
    private void add(long cls) {
        long meta=ptr(cls),ro=ptr(cls+32),parent=ptr(cls+8);
        require(parent==OBJECT || parent==RESPONDER || parent==CONTROLLER,"APP_BASE_CLASS");
        require(ptr(meta+8)==(parent==OBJECT?0:parent+1) && ptr(ptr(meta+32)+32)==0,"APP_METACLASS");
        int size=word(ro+8);
        boolean empty=image.minimum==IOS_SCENE && word(ro)==0x80 && parent==RESPONDER && size==8 && ptr(ro+48)==0;
        require((word(ro)==0x184 || empty) && word(ro+4)==8 && size>=8 && size<=ObjCHeap.SLOT && (size&7)==0,"APP_IVARS");
        String n=name(ptr(ro+24));
        require(n.matches("[A-Za-z_][A-Za-z_0-9]{0,63}"),"APP_CLASS");
        Kind kind=new Kind(n,cls,parent,size);
        require(classes.put(cls,kind)==null && names.put(n,kind)==null,"APP_DUP_CLASS");
        long table=ptr(ro+32);
        require(word(table)==24,"APP_METHOD_SIZE");
        int count=word(table+4);
        require(count>0 && count<=80,"APP_METHOD_COUNT");
        for(int i=0;i<count;i++) {
            long entry=table+8+i*24,sel=ptr(entry),pc=ptr(entry+16);
            String key=name(sel),type=name(ptr(entry+8));
            require(key.equals(".cxx_destruct") || key.matches("[a-zA-Z_][a-zA-Z0-9_:]{0,95}"),"APP_METHOD_NAME");
            switch(type) {
                case "@40@0:8@16@24@32":case "v40@0:8@16@24@32":
                case "v16@0:8":case "@16@0:8":case "v24@0:8@16":
                case "B32@0:8@16@24":case "v32@0:8@16@24":case "v32@0:8q16@24":
                case "B24@0:8@16":case "@32@0:8@16@24":case "v32@0:8q16d24":
                case "B48@0:8@16{_NSRange=QQ}24@40":break;
                default:require(image.program && ProgramProfile.extraType(type),"APP_METHOD_TYPE");
            }
            image.fetch(pc);
            selectors.put(sel,key);
            Method method=new Method(sel,pc,"-["+n+" "+key+"]",type);
            require(kind.methods.put(key,method)==null,"APP_DUP_METHOD");
        }
    }
    ObjCTypes(MachImage img) {
        image=img;
        require(img.storyProfile && img.platform==2 && ((img.program && img.minimum==(13<<16) && img.chains==0) || img.minimum==((img.chains==0?14:16)<<16) || (img.chains!=0 && img.minimum==IOS_SCENE)) && img.classes>=2 &&
                img.selectorCount>0 && img.categories==0 && img.symbols.isEmpty() && (img.program ? img.globalBlocks.size()==1 : img.globalBlocks.isEmpty()),"APP_PROFILE");
        for(long addr:img.constantStrings) {
            image.offset(addr,32,1);
            if(image.program && ptr(addr)==0 && ptr(addr+8)==0x7d0){
                literals.put(addr,ProgramProfile.literal(image,ptr(addr+16),ptr(addr+24)));
                continue;
            }
            require(ptr(addr)==0 && ptr(addr+8)==0x7c8,"APP_CFSTRING");
            String s=name(ptr(addr+16));
            require(s.length()<=128 && s.length()==ptr(addr+24),"APP_CFSTRING_LENGTH");
            literals.put(addr,s);
        }
        for(int i=0;i<img.classes;i++)add(ptr(img.classList+8*i));
        Set<String> known=new HashSet<>(Arrays.asList("class","init","mainBundle","resourcePath","stringWithFormat:",
            "fileURLWithPath:","initWithContentsOfURL:error:","play","view","frame","viewDidLoad","didReceiveMemoryWarning",
            "currentTitle","setText:","text","setAdjustsFontSizeToFitWidth:","isEqual:","stringByAppendingString:",
            "numberWithInt:","numberWithDouble:","stringValue","doubleValue","anyObject","tapCount","locationInView:",
            "addGestureRecognizer:","initWithTarget:action:","endEditing:","null","whitespaceAndNewlineCharacterSet",
            "stringByTrimmingCharactersInSet:","isEqualToString:","floatValue","stringByReplacingCharactersInRange:withString:",
            "navigationItem","setRightBarButtonItem:","initWithBarButtonSystemItem:target:action:",
            "setDelegate:","becomeFirstResponder","setConstant:","initWithNibName:bundle:"));
        if(image.minimum==IOS_SCENE)known.addAll(Arrays.asList("role","initWithName:sessionRole:","setKeyboardType:",
                "whiteColor","layer","setBorderColor:","setBorderWidth:","resignFirstResponder","value"));
        for(Kind kind:classes.values())known.addAll(kind.methods.keySet());
        for(int i=0;i<img.selectorCount;i++) {
            long a=ptr(img.selectors+8*i);
            String key=name(a);
            require(known.contains(key) || (img.program && key.matches("[A-Za-z_][A-Za-z_0-9:]{0,95}")),"APP_SELECTOR");
            selectors.put(a,key);
        }
    }
}
