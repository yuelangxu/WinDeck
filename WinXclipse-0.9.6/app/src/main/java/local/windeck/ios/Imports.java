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
        CG="/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics";
    private void checkLibrary(int ordinal,String symbol) {
        require(ordinal>0 && ordinal<=libraries.size(),"ORDINAL");
        String lib=libraries.get(ordinal-1);
        String required=(symbol.equals("dyld_stub_binder") || symbol.equals("__NSConcreteGlobalBlock") ||
            symbol.equals("_dispatch_once")) ? SYSTEM :
            symbol.equals("_OBJC_CLASS_$_NSTimer") ? FOUNDATION :
            symbol.equals("_CACurrentMediaTime") ? QUARTZ :
            (symbol.equals("_objc_msgSend") || symbol.equals("_objc_alloc") || symbol.equals("__objc_empty_cache")) ? OBJC : symbol.startsWith("_CG") ? CG : KIT;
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
                    if ("_OBJC_CLASS_$_UIScreen".equals(name)) b.putLong(pos,SCREEN_CLASS);
                    else if ("_OBJC_CLASS_$_UIColor".equals(name)) b.putLong(pos,COLOR_CLASS);
                    else if ("_OBJC_CLASS_$_NSTimer".equals(name)) b.putLong(pos,EventLoop.TIMER);
                    else if ("_OBJC_CLASS_$_UIButton".equals(name)) b.putLong(pos,EventLoop.BUTTON);
                    else if ("_OBJC_CLASS_$_UIWindow".equals(name)) b.putLong(pos,EventLoop.WINDOW);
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
            require(lib.equals(SYSTEM)||lib.equals(OBJC)||lib.equals(KIT)||lib.equals(CG)||lib.equals(FOUNDATION)||lib.equals(QUARTZ),"DYLIB");
            libraries.add(lib);
        }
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
                    case "_dispatch_once": case "__NSConcreteGlobalBlock":
                    case "_OBJC_CLASS_$_NSTimer": case "_OBJC_CLASS_$_UIButton": case "_OBJC_CLASS_$_UIWindow":
                    case "_objc_alloc": case "__objc_empty_cache": case "_CACurrentMediaTime":
                    case "_UIRectFill": case "_OBJC_CLASS_$_UIColor":
                    case "_objc_msgSend": case "_UIGraphicsGetCurrentContext":
                    case "_CGContextSetRGBFillColor": case "_CGContextFillRect": case "_CGContextFillEllipseInRect":
                    case "_CGContextClipToRect": case "_CGContextSaveGState": case "_CGContextRestoreGState":
                    case "_CGRectContainsPoint": case "_OBJC_CLASS_$_UIScreen":
                    case "dyld_stub_binder": break;
                    default: throw fault("UNKNOWN_IMPORT");
                }
                checkLibrary(b.get(table+i*16+7)&255,name);
            }
        }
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
    }
}
