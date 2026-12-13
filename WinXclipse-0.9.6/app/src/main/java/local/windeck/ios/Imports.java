// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import static local.windeck.ios.MachImage.*;

/** Resolve classic indirect stubs and the small non-lazy bind stream emitted by LLD. */
final class Imports {
    static final long SCREEN_CLASS=0x301L, COLOR_CLASS=0x304L;
    private final MachImage img;
    private final ByteBuffer b;
    private final int table, count, strings, strEnd;
    private int cursor, end;
    private final java.util.List<String> libraries=new java.util.ArrayList<>();
    private static final String SYSTEM="/usr/lib/libSystem.B.dylib",
        OBJC="/usr/lib/libobjc.A.dylib",
        KIT="/System/Library/Frameworks/UIKit.framework/UIKit",
        FOUNDATION="/System/Library/Frameworks/Foundation.framework/Foundation",
        QUARTZ="/System/Library/Frameworks/QuartzCore.framework/QuartzCore",
        CG="/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics",
        AV="/System/Library/Frameworks/AVFoundation.framework/AVFoundation";
    private boolean storySymbols;
    // Only the application profile can opt into this extra set of imports.
    private static String applicationLibrary(String s) {
        switch(s) {
            case "_objc_autoreleasePoolPop":case "_objc_autoreleasePoolPush":
            case "_objc_retain":case "_objc_release":case "_objc_storeStrong":
            case "_objc_storeWeak":case "_objc_destroyWeak":case "_objc_loadWeakRetained":
            case "_objc_autoreleaseReturnValue":case "_objc_retainAutoreleasedReturnValue":
            case "_objc_alloc_init":return OBJC;
            case "_OBJC_CLASS_$_NSNull":case "_OBJC_CLASS_$_NSCharacterSet":case "_NSLog":
            case "_OBJC_CLASS_$_NSString":case "_OBJC_CLASS_$_NSNumber":case "_OBJC_CLASS_$_NSObject":
            case "_OBJC_CLASS_$_NSURL":case "_OBJC_CLASS_$_NSBundle":case "_NSStringFromClass":return FOUNDATION;
            case "_OBJC_CLASS_$_AVAudioPlayer":return AV;
            case "_OBJC_CLASS_$_UITapGestureRecognizer":case "_OBJC_CLASS_$_UIBarButtonItem":
            case "_OBJC_CLASS_$_UIResponder":case "_OBJC_CLASS_$_UIViewController":
            case "_OBJC_METACLASS_$_UIResponder":case "_OBJC_METACLASS_$_UIViewController":
            case "_OBJC_CLASS_$_UISceneConfiguration":case "_UIApplicationMain":return KIT;
            default:return null;
        }
    }
    private String library(String symbol) {
        if(img.program){
            if("_objc_enumerationMutation".equals(symbol))return OBJC;
            String type=ProgramProfile.kind(ProgramProfile.binding(symbol));
            if(type!=null)return type.startsWith("UN")?ProgramProfile.UN:
                    type.startsWith("NS")&&!type.equals("NSLayoutConstraint")?FOUNDATION:KIT;
        }
        return applicationLibrary(symbol);
    }
    private void checkLibrary(int ordinal,String symbol) {
        require(ordinal>0 && ordinal<=libraries.size(),"ORDINAL");
        String lib=libraries.get(ordinal-1);
        String extra=library(symbol);
        if(extra!=null)storySymbols=true;
        String required=extra!=null?extra:(ImageReader.system(symbol) || symbol.equals("dyld_stub_binder") || symbol.equals("__NSConcreteGlobalBlock") ||
            symbol.equals("_dispatch_once") || symbol.equals("__NSConcreteStackBlock") || symbol.equals("__Block_object_assign") || symbol.equals("__Block_object_dispose")) ? SYSTEM :
            (symbol.equals("_OBJC_CLASS_$_NSTimer") || symbol.equals("_OBJC_METACLASS_$_NSObject") || symbol.equals("___CFConstantStringClassReference")) ? FOUNDATION :
            symbol.equals("_CACurrentMediaTime") ? QUARTZ :
            (symbol.equals("_objc_msgSend") || symbol.equals("_objc_msgSendSuper2") || symbol.equals("_objc_setProperty_nonatomic") || symbol.equals("_objc_alloc") || symbol.equals("__objc_empty_cache")) ? OBJC : symbol.startsWith("_CG") ? CG : KIT;
        require(lib.equals(required),"IMPORT_LIBRARY");
    }
    private String symbol(int index) {
        require(index>=0 && index<count,"SYMBOL_INDEX");
        int off=b.getInt(table+16*index);
        span(off,1,strEnd-strings);
        return img.name(strings+off,strEnd);
    }
    private int next() {
        require(cursor<end,"SHORT_BIND");
        return b.get(cursor++)&255;
    }
    private long uleb() {
        long value=0;
        for(int i=0;i<10;i++) {
            int c=next();
            require(i!=9 || c==1,"ULEB");
            value|=(long)(c&127)<<(7*i);
            if(c<128) return value;
        }
        throw fault("ULEB");
    }
    private void bind(int info) {
        cursor=b.getInt(info+16);
        int size=b.getInt(info+20);
        span(cursor,size,b.capacity());
        require(size<=4096,"BIND_SIZE");
        end=cursor+size;
        Segment seg=null;
        long offset=0;
        int ordinal=0;
        String name="";
        while(cursor<end) {
            int op=next();
            switch(op&240) {
                case 0: require(op==0,"BIND_STOP"); return;
                case 0x10: ordinal=op&15; break;
                case 0x40: name=img.name(cursor,end); cursor+=name.length()+1; break;
                case 0x50: require(op==0x51,"BIND_TYPE"); break;
                case 0x70: {
                    int idx=op&15;
                    require(idx<img.segments.size(),"SEG_INDEX");
                    seg=img.segments.get(idx);
                    offset=uleb(); break;
                }
                case 0x80: {
                    // The linker also emits backwards deltas as unsigned 64-bit two's complement.
                    long delta=uleb();
                    require(offset>=0 && offset<=b.capacity() && delta>=-offset && delta<=b.capacity()-offset,"BIND_DELTA");
                    offset+=delta; break;
                }
                case 0x90: {
                    require(seg!=null && seg.prot==3,"BIND_PROT");
                    checkLibrary(ordinal,name);
                    int pos=seg.file+span(offset,8,seg.size);
                    if(img.program && ProgramProfile.binding(name)!=0)b.putLong(pos,ProgramProfile.binding(name));
                    else if(img.program && "__NSConcreteStackBlock".equals(name))b.putLong(pos,ProgramProfile.STACK_BLOCK);
                    else if ("_OBJC_CLASS_$_UIScreen".equals(name)) b.putLong(pos,SCREEN_CLASS);
                    else if ("_OBJC_CLASS_$_UIColor".equals(name)) b.putLong(pos,COLOR_CLASS);
                    else if ("_OBJC_CLASS_$_NSTimer".equals(name)) b.putLong(pos,EventLoop.TIMER);
                    else if ("_OBJC_CLASS_$_UIButton".equals(name)) b.putLong(pos,EventLoop.BUTTON);
                    else if ("_OBJC_CLASS_$_UIWindow".equals(name)) b.putLong(pos,EventLoop.WINDOW);
                    else if ("_OBJC_CLASS_$_UIControl".equals(name)) {img.controlProfile=true;b.putLong(pos,ControlViews.CONTROL);}
                    else if ("_OBJC_CLASS_$_UIView".equals(name)) b.putLong(pos,ControlViews.VIEW);
                    else if ("_OBJC_CLASS_$_UIImageView".equals(name)) b.putLong(pos,ControlViews.IMAGE_VIEW);
                    else if ("_OBJC_CLASS_$_UIImage".equals(name)) b.putLong(pos,ControlViews.IMAGE);
                    else if ("_OBJC_METACLASS_$_UIControl".equals(name)) b.putLong(pos,ControlViews.META);
                    else if ("___CFConstantStringClassReference".equals(name)) {
                        if(img.storyProfile) require(img.constantStrings.size()<64 && img.constantStrings.add(seg.vm+offset),"CONSTANT_BIND");
                        b.putLong(pos,0);
                    }
                    else if ("_OBJC_METACLASS_$_NSObject".equals(name) || "__NSConcreteStackBlock".equals(name)) b.putLong(pos,0);
                    else if (img.storyProfile && applicationLibrary(name)!=null) b.putLong(pos,ObjCTypes.binding(name));
                    else if ("__NSConcreteGlobalBlock".equals(name)) {
                        require(img.globalBlocks.size()<64 && img.globalBlocks.add(seg.vm+offset),"BLOCK_BIND");
                        b.putLong(pos,0x601);
                    }
                    else if ("__objc_empty_cache".equals(name)) b.putLong(pos,0);
                    else require("dyld_stub_binder".equals(name),"UNKNOWN_DATA");
                    offset+=8; break;
                }
                default: throw fault("BIND_OPCODE");
            }
        }
    }
    Imports(MachImage img) {
        this.img=img;
        b=img.data;
        require(img.sym!=0 && img.dysym!=0,"SYMBOLS_REQUIRED");
        table=b.getInt(img.sym+8); count=b.getInt(img.sym+12);
        require(count>0 && count<=2048,"SYMBOL_COUNT");
        span(table,16L*count,b.capacity());
        strings=b.getInt(img.sym+16);
        int len=b.getInt(img.sym+20);
        span(strings,len,b.capacity()); strEnd=strings+len;
        for(int i=0,q=32;i<b.getInt(16);i++,q+=b.getInt(q+4)) {
            if(b.getInt(q)!=0xc) continue;
            int size=b.getInt(q+4);
            require(size>=24 && b.getInt(q+8)==24,"DYLIB_NAME");
            String lib=img.name(q+24,q+size);
            require(lib.equals(SYSTEM)||lib.equals(OBJC)||lib.equals(KIT)||lib.equals(CG)||lib.equals(FOUNDATION)||lib.equals(QUARTZ)||lib.equals(AV)||(img.program&&lib.equals(ProgramProfile.UN)),"DYLIB");
            if(lib.equals(AV))storySymbols=true;
            libraries.add(lib);
        }
        java.util.Map<String,Integer> declared=new java.util.HashMap<>();
        java.util.Map<Long,String> got=new java.util.HashMap<>();
        for(int i=0;i<count;i++) {
            String name=symbol(i);
            int flags=b.get(table+i*16+4)&255;
            if (flags==15 && ("_deckTap".equals(name) || "_deckTouch".equals(name))) {
                long addr=b.getLong(table+i*16+8);
                img.fetch(addr);
                require(img.symbols.put(name,addr)==null,"DUPLICATE_TAP");
            }
            if (flags==1) {
                switch(name) {
                    case "_fopen": case "_fseek": case "_ftell": case "_fread": case "_fclose":
                    case "_malloc": case "_free": case "_memset": case "_CGDataProviderCreateWithData":
                    case "_CGColorSpaceCreateDeviceRGB": case "_CGImageCreate": case "_CGImageRelease":
                    case "_CGColorSpaceRelease": case "_CGDataProviderRelease":
                        img.resourceProfile=true;break;
                    case "_objc_msgSendSuper2": case "_objc_setProperty_nonatomic":
                    case "_OBJC_CLASS_$_UIControl": case "_OBJC_CLASS_$_UIView": case "_OBJC_CLASS_$_UIImage":
                    case "_OBJC_CLASS_$_UIImageView": case "_OBJC_METACLASS_$_UIControl": case "_OBJC_METACLASS_$_NSObject":
                    case "___CFConstantStringClassReference": case "__NSConcreteStackBlock":
                    case "__Block_object_assign": case "__Block_object_dispose":
                    case "_UIGraphicsBeginImageContext": case "_UIGraphicsGetImageFromCurrentImageContext": case "_UIGraphicsEndImageContext":
                    case "_dispatch_once": case "__NSConcreteGlobalBlock":
                    case "_OBJC_CLASS_$_NSTimer": case "_OBJC_CLASS_$_UIButton": case "_OBJC_CLASS_$_UIWindow":
                    case "_objc_alloc": case "__objc_empty_cache": case "_CACurrentMediaTime":
                    case "_UIRectFill": case "_OBJC_CLASS_$_UIColor":
                    case "_objc_msgSend": case "_UIGraphicsGetCurrentContext":
                    case "_CGContextSetRGBFillColor": case "_CGContextFillRect": case "_CGContextFillEllipseInRect":
                    case "_CGContextClipToRect": case "_CGContextSaveGState": case "_CGContextRestoreGState":
                    case "_CGRectContainsPoint": case "_OBJC_CLASS_$_UIScreen":
                    case "dyld_stub_binder": break;
                    case "_UIApplicationMain":img.storyProfile=true; break;
                    default: require(library(name)!=null,"UNKNOWN_IMPORT");
                }
                int lib=b.get(table+i*16+7)&255;
                checkLibrary(lib,name);
                if(img.chains!=0)require(declared.put(name,lib)==null,"DUPLICATE_IMPORT");
            }
        }
        require(img.storyProfile || (!storySymbols && img.chains==0),"APP_REQUIRED");
        require(!img.storyProfile || (!img.resourceProfile && img.symbols.isEmpty()),"MIXED_PROFILES");
        int idx=b.getInt(img.dysym+56), indexes=b.getInt(img.dysym+60);
        span(idx,4L*indexes,b.capacity());
        int p=32;
        for(int i=0;i<b.getInt(16);i++,p+=b.getInt(p+4)) {
            int cmd=b.getInt(p);
            if(cmd==0x80000022) {
                require(b.getInt(p+4)==48,"DYLD_INFO"); bind(p);
            }
            if(cmd!=0x19) continue;
            int sections=b.getInt(p+64);
            for(int j=0;j<sections;j++) {
                int s=p+72+j*80;
                if(img.chains!=0 && (b.getInt(s+64)&255)==6) {
                    long addr=b.getLong(s+32),bytes=b.getLong(s+40);
                    int first=b.getInt(s+68);
                    require(bytes>0 && bytes<=1024 && (bytes&7)==0 && img.offset(addr,(int)bytes,3)==b.getInt(s+48),"GOT_RANGE");
                    span(first,bytes/8,indexes);
                    for(int k=0;k<bytes/8;k++) {
                        int which=b.getInt(idx+4*(first+k));
                        String key=symbol(which);
                        require(declared.containsKey(key) && got.put(addr+k*8,key)==null,"GOT_SYMBOL");
                    }
                }
                if ((b.getInt(s+64)&255)!=8) continue;
                long vm=b.getLong(s+32), bytes=b.getLong(s+40);
                int first=b.getInt(s+68), step=b.getInt(s+72);
                require(step==12 && bytes>0 && bytes<=1536 && bytes%step==0,"STUB_SIZE");
                span(first,bytes/step,indexes);
                int file=img.offset(vm,(int)bytes,4);
                require(file>=img.textStart+img.textLength && file==b.getInt(s+48),"STUB_RANGE");
                for(int k=0;k<bytes/step;k++) {
                    int which=b.getInt(idx+4*(first+k));
                    String name=symbol(which);
                    require(b.get(table+which*16+4)==1,"STUB_TARGET");
                    require(img.calls.put(vm+k*step,name)==null,"DUPLICATE_STUB");
                }
            }
        }
        if(img.chains!=0)new ChainedFixups(img,declared,got);
        // A classic bind can identify a UIControl profile after the symbol pass.
        require(!img.storyProfile || (!img.controlProfile && (img.globalBlocks.isEmpty() || (img.program && img.globalBlocks.size()==1))),"MIXED_PROFILES");
    }
}
