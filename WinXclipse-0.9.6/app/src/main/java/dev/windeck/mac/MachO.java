package dev.windeck.mac;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import static dev.windeck.mac.Fault.check;

/** Checks and maps 64-bit macOS executables at their preferred VM addresses. */
final class MachO {
    static final int ARM=0x100000c, INTEL=0x1000007;
    static final long GLOBALS=Memory.STACK-4096;
    static final long THUNKS=0x7ffff0000000L;
    final Memory mem=new Memory();
    static final String KIT="/System/Library/Frameworks/AppKit.framework/Versions/C/AppKit";
    static final String FOUNDATION="/System/Library/Frameworks/Foundation.framework/Versions/C/Foundation";
    static final String CF="/System/Library/Frameworks/CoreFoundation.framework/Versions/A/CoreFoundation";
    static final String CONSTANT="___CFConstantStringClassReference";
    final ArrayList<Long> literals=new ArrayList<>();
    static final String CLASS="_OBJC_CLASS_$_",META="_OBJC_METACLASS_$_";
    static final String ZLIB="/usr/lib/libz.1.dylib";
    static boolean utilityLibrary(String path){
        return "/usr/lib/libSystem.B.dylib".equals(path) || ZLIB.equals(path);
    }
    static final String OBJC="/usr/lib/libobjc.A.dylib";
    final ArrayList<Long> classSlots=new ArrayList<>();
    final ArrayList<Long> selectors=new ArrayList<>();
    long tlvBase,tlvSize,tlvDescriptors,tlvDescriptorSize;
    final ArrayList<String> libs=new ArrayList<>();
    final ArrayList<Memory.Region> segments=new ArrayList<>();
    final Map<Long,String> imports=new LinkedHashMap<>();
    final int cpu;
    final boolean thin;
    int minOS,sdk;
    long entry,base;
    final String arch;
    private final ByteBuffer file;
    private int fixOffset,fixLength,classic;
    String linking(){return fixLength!=0?"chained":classic!=0?"classic":"static";}

    static void span(int start,int count,int limit){
        check(start>=0 && count>=0 && start<=limit-count,"Invalid file range");
    }
    static String name(ByteBuffer b,int pos,int limit) {
        span(pos,1,limit);
        int stop=pos;
        while(stop<limit && stop-pos<=512 && b.get(stop)!=0)stop++;
        check(stop<limit && stop-pos<=512,"Unterminated name");
        return new String(b.array(),b.arrayOffset()+pos,stop-pos,StandardCharsets.UTF_8);
    }
    private static ByteBuffer slice(ByteBuffer b,int off,int len) {
        span(off,len,b.limit());
        ByteBuffer tmp=b.duplicate();
        tmp.position(off);tmp.limit(off+len);
        return tmp.slice().order(ByteOrder.LITTLE_ENDIAN);
    }
    private static boolean allowed(int arch,int subtype){
        return arch==ARM?(subtype&0xffffff)==0:arch==INTEL&&(subtype&0xffffff)==3;
    }
    private static ByteBuffer select(byte[] data,int wanted){
        check(data.length>=8 && data.length<=Memory.MAX_IMAGE,"Input size out of range");
        ByteBuffer b=ByteBuffer.wrap(data);
        int magic=b.getInt(0);
        if(magic!=0xcafebabe && magic!=0xcafebabf)return b.order(ByteOrder.LITTLE_ENDIAN);
        check(!GuestBackend.THIN_ARM_ONLY,"Thin ARM64 profile rejects FAT images");
        int count=b.getInt(4),stride=magic==0xcafebabe?20:32;
        check(count>0 && count<=32,"Invalid FAT count");
        span(8,count*stride,b.limit());
        ByteBuffer chosen=null;
        long[] starts=new long[count],ends=new long[count];
        for(int i=0;i<count;i++){
            int p=8+i*stride,arch=b.getInt(p),sub=b.getInt(p+4);
            long off=stride==20?b.getInt(p+8):b.getLong(p+8);
            long size=stride==20?b.getInt(p+12):b.getLong(p+16);
            int align=b.getInt(p+(stride==20?16:24));
            check(align>=0 && align<=30 && (off&((1L<<align)-1))==0,"Invalid FAT alignment");
            check(off>=8+count*stride && size>=32 && off<=data.length-size,"Invalid FAT slice");
            for(int k=0;k<i;k++)check(off+size<=starts[k] || off>=ends[k],"Overlapping FAT slices");
            starts[i]=off; ends[i]=off+size;
            if(!allowed(arch,sub) || (wanted!=0 && arch!=wanted))continue;
            ByteBuffer part=slice(b,(int)off,(int)size);
            check(part.getInt(4)==arch && part.getInt(8)==sub,"FAT architecture mismatch");
            if(chosen==null || arch==ARM)chosen=part;
        }
        check(chosen!=null,"No matching FAT slice");
        return chosen;
    }
    MachO(byte[] data,int wanted){
        file=select(data,wanted);
        thin=file.limit()==data.length;
        ByteBuffer b=file;
        span(0,32,b.limit());
        check(b.getInt(0)==0xfeedfacf && b.getInt(12)==2,"Expected little-endian 64-bit MH_EXECUTE");
        cpu=b.getInt(4);
        check(!GuestBackend.THIN_ARM_ONLY || cpu==ARM,"Thin ARM64 profile rejects other CPUs");
        check(cpu!=ARM || (b.getInt(8)&0xffffff)!=2,"Unsupported CPU or subtype: arm64e requires pointer authentication");
        check(allowed(cpu,b.getInt(8)) && (wanted==0||cpu==wanted),"Unsupported CPU or subtype");
        arch=cpu==ARM?"arm64":"x86_64";
        int count=b.getInt(16),len=b.getInt(20);
        check(count>0 && count<=512,"Invalid command count");
        span(32,len,b.limit());
        int pos=32,end=32+len;
        long main=-1, textBytes=0;
        boolean platform=false;
        for(int j=0;j<count;j++){
            span(pos,8,end);
            int cmd=b.getInt(pos),size=b.getInt(pos+4);
            check(size>=8 && (size&7)==0,"Invalid command length");
            span(pos,size,end);
            switch(cmd){
                case 0x19: {
                    check(size>=72,"Short segment");
                    int sect=b.getInt(pos+64);
                    check(sect>=0 && sect<1024 && size==72+sect*80,"Invalid section count");
                    for(int s=0;s<sect;s++){
                        int rec=pos+72+80*s;
                        int type=b.getInt(rec+64)&255;
                        String section=b.get(rec+15)==0?name(b,rec,rec+16):
                            new String(b.array(),b.arrayOffset()+rec,16,StandardCharsets.US_ASCII);
                        check(!section.equals("__objc_catlist") && !section.equals("__objc_nlclslist") &&
                            !section.equals("__objc_nlcatlist"),"Unsupported Objective-C category or load hook");
                        boolean classes=section.equals("__objc_classlist");
                        if(classes || section.equals("__objc_selrefs") || section.equals("__cfstring")){
                            boolean literal=section.equals("__cfstring");
                            ArrayList<Long> slots=literal?literals:classes?classSlots:selectors;
                            int width=literal?32:8;
                            long first=b.getLong(rec+32),length=b.getLong(rec+40);
                            long start=b.getLong(pos+24),space=b.getLong(pos+32);
                            check(length>=0 && length%width==0 && length/width<=(classes?16:256)-slots.size() &&
                                start>0 && space>=0 && space<=Memory.MAX_IMAGE && first>=start &&
                                first-start<=space-length && (first&7)==0 && (b.getInt(pos+60)&Memory.X)==0,
                                "Invalid Objective-C section");
                            for(long k=0;k<length;k+=width)slots.add(first+k);
                        }
                        if(type==0x12 || type==0x13){
                            long first=b.getLong(rec+32),length=b.getLong(rec+40);
                            long start=b.getLong(pos+24),space=b.getLong(pos+32);
                            check(start>0 && space>=0 && space<=Memory.MAX_IMAGE && first>=start &&
                                length>0 && length<=65536 && first-start<=space-length &&
                                b.getInt(pos+60)==(Memory.R|Memory.W),"Invalid guest TLS range");
                            if(type==0x12){
                                check(tlvBase==0,"Multiple TLS templates");
                                tlvBase=first;tlvSize=length;
                            }else{
                                check(tlvDescriptors==0 && (first&7)==0 && length%24==0,"Invalid TLS descriptors");
                                tlvDescriptors=first;tlvDescriptorSize=length;
                            }
                        }
                        check(type!=9 && type!=0x16 && type!=0x15 && type!=0x11 && type!=0x14,"Unsupported initializer or TLS");
                    }
                    long va=b.getLong(pos+24),vm=b.getLong(pos+32);
                    long off=b.getLong(pos+40),bytes=b.getLong(pos+48);
                    int prot=b.getInt(pos+60);
                    check(off>=0 && bytes>=0 && off<=b.limit()-bytes && vm>=bytes,"Invalid segment file range");
                    if(prot==0 && bytes==0){segments.add(null);break;}
                    check(vm<=Memory.MAX_IMAGE && va<Memory.STACK && vm<=Memory.STACK-va,"Invalid image size");
                    Memory.Region region=mem.map(va,(int)vm,prot);
                    System.arraycopy(b.array(),b.arrayOffset()+(int)off,region.data,0,(int)bytes);
                    segments.add(region);
                    if(off==0 && (prot&Memory.X)!=0){
                        check(base==0 && bytes>=end,"Invalid executable segment");
                        base=va; textBytes=bytes;
                    }
                    break;
                }
                case 0x80000028:
                    check(size==24 && main==-1,"Invalid LC_MAIN");
                    main=b.getLong(pos+8);
                    check(main>=0,"Invalid entry offset");
                    break;
                case 0x32:
                    check(size>=24 && b.getInt(pos+8)==1 && !platform,"Expected macOS platform");
                    check((b.getInt(pos+20)&0xffffffffL)<=(size-24)/8,"Truncated build tools");
                    minOS=b.getInt(pos+12);sdk=b.getInt(pos+16);platform=true;break;
                case 0x24:
                    check(size>=16 && !platform,"Invalid macOS version");
                    minOS=b.getInt(pos+8);sdk=b.getInt(pos+12);platform=true;break;
                case 0x25:case 0x2f:case 0x30:throw new Fault("Expected macOS platform");
                case 0xc:
                    check(size>=24 && b.getInt(pos+8)>=24 && b.getInt(pos+8)<size,"Invalid library name");
                    libs.add(name(b,pos+b.getInt(pos+8),pos+size));break;
                case 0x80000034:
                    check(size==16 && fixLength==0 && classic==0,"Invalid fixup command");
                    fixOffset=b.getInt(pos+8);fixLength=b.getInt(pos+12);
                    span(fixOffset,fixLength,b.limit());
                    check(fixLength>=28,"Short chained fixups");break;
                case 0x22:case 0x80000022:
                    check(size==48 && fixLength==0 && classic==0,"Invalid classic dyld command");
                    classic=pos;
                    span(b.getInt(pos+40),b.getInt(pos+44),b.limit());break;
                case 0x2c: case 0x21:
                    check(size>=20 && b.getInt(pos+16)==0,"Encrypted executable unsupported"); break;
                case 0x1d:case 0x80000033:case 0x26:case 0x29:
                    check(size==16,"Malformed linkedit command");
                    span(b.getInt(pos+8),b.getInt(pos+12),b.limit());break;
                case 0x2:case 0xb:case 0xe:case 0x1b:case 0x2a:case 0x8000001c:break;
                default:throw new Fault("Unsupported load command 0x"+Integer.toHexString(cmd));
            }
            pos+=size;
        }
        check(pos==end && platform,"Missing platform or invalid load commands");
        check(base>0 && main>=end && main<=textBytes-(cpu==ARM?4:1) && (cpu!=ARM || main%4==0),"Invalid LC_MAIN entry");
        entry=base+main;
    }
    long bindImport(int lib,String symbol) {
        check(lib>0 && lib<=libs.size(),"Unsupported import ordinal");
        String path=libs.get(lib-1),expected="/usr/lib/libSystem.B.dylib";
        if(symbol.startsWith("_objc_") || symbol.startsWith("_sel_") || symbol.equals("_class_addMethod") ||
            symbol.equals("__objc_empty_cache") || symbol.equals(META+"NSObject"))expected=OBJC;
        if(symbol.startsWith(CLASS)){
            String cls=symbol.substring(CLASS.length());
            switch(cls){
                case "NSObject":expected=OBJC;break;
                case "NSString":case "NSData":case "NSAutoreleasePool":case "NSPipe":case "NSFileHandle":
                case "NSArray":case "NSBundle":case "NSTask":expected=FOUNDATION;break;
                default:expected=KIT;
            }
        }else if(symbol.equals(CONSTANT))expected=CF;
        if(GuestZlib.symbol(symbol))expected=ZLIB;
        check(path.equals(expected),"Unsupported import library: "+path);
        int idx=imports.size();
        check(idx<1024,"Too many imports");
        imports.put(THUNKS+16L*idx,symbol);
        return addressOfImport(idx);
    }
    long addressOfImport(int idx){
        long address=THUNKS+16L*idx;
        String name=imports.get(address);
        if("__DefaultRuneLocale".equals(name))return GLOBALS+256;
        if("_environ".equals(name))return GLOBALS+128;
        if("___stack_chk_guard".equals(name))return GLOBALS+32;
        if("___stdinp".equals(name))return GLOBALS+64;
        if("___stderrp".equals(name))return GLOBALS+72;
        if("_optind".equals(name))return GLOBALS+104;
        if("_optarg".equals(name))return GLOBALS+112;
        return "___stdoutp".equals(name)?GLOBALS:address;
    }
    void link(){
        if(fixLength>0)Fixups.apply(this,slice(file,fixOffset,fixLength));
        else if(classic!=0)ClassicDyld.apply(this,file,classic);
    }
}
