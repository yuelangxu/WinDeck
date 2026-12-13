// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Narrow, zero-slide loader for our small, unencrypted iOS ARM64 executables. */
final class MachImage {
    static final int LIMIT = 512 * 1024;
    static IllegalArgumentException fault(String kind) { return new IllegalArgumentException(kind); }
    static void require(boolean ok, String kind) { if (!ok) throw fault(kind); }
    static int span(long p, long n, int end) {
        require(p >= 0 && n >= 0 && p <= end && n <= end - p, "RANGE");
        return (int)p;
    }
    final ByteBuffer data;
    final Map<Long,String> calls = new HashMap<>();
    final Map<String,Long> symbols = new HashMap<>();
    final List<Segment> segments = new ArrayList<>();
    static final class Segment {
        final long vm;
        final int file, size, prot;
        Segment(long vm,int file,int size,int prot) {
            this.vm=vm; this.file=file; this.size=size; this.prot=prot;
        }
        boolean has(long addr, int bytes) { return addr >= vm && addr <= vm + size - bytes; }
    }
    long entry,classList;
    int classes,categories;
    long categoryList;
    final java.util.Set<Long> globalBlocks=new java.util.HashSet<>();
    final java.util.Set<Long> onceTokens=new java.util.HashSet<>();
    final int[] palette=new int[64];
    int paletteSize;
    EventLoop loop;
    ControlViews views;
    boolean controlProfile,resourceProfile;
    ImageReader reader;
    boolean storyProfile;
    StoryApp app;
    final java.util.Set<Long> constantStrings=new java.util.LinkedHashSet<>();
    static final int IOS_SCENE=(16<<16)|(4<<8);
    int platform,minimum,chains,exports,classic,chainBinds,chainRebases;
    long selectors;
    int selectorCount;
    int sym, dysym, textStart, textLength;
    String name(int pos,int end) {
        span(pos,1,end);
        int to=pos;
        while (to<end && to-pos<256 && data.get(to)!=0) to++;
        require(to<end && to-pos<256,"BAD_NAME");
        return new String(data.array(),pos,to-pos,StandardCharsets.US_ASCII);
    }
    private String nameOrEmpty(int sec) {
        return data.get(sec+14)==0?new String(data.array(),sec,14,StandardCharsets.US_ASCII):"";
    }
    int offset(long addr,int n,int prot) {
        for (Segment s:segments)
            if ((s.prot & prot)==prot && s.has(addr,n)) return s.file+(int)(addr-s.vm);
        throw fault("UNMAPPED");
    }
    int fetch(long pc) {
        int off=offset(pc,4,4);
        require((pc&3)==0 && off>=textStart && off<=textStart+textLength-4,"NOT_CODE");
        return data.getInt(off);
    }
    MachImage(byte[] bytes) {this(bytes,2);}
    final boolean program;
    MachImage(byte[] bytes,int expectedPlatform) {this(bytes,expectedPlatform,false);}
    MachImage(byte[] bytes,int expectedPlatform,boolean program) {
        require(expectedPlatform==1 || expectedPlatform==2,"PLATFORM");
        require(bytes!=null && bytes.length>=32 && bytes.length<=LIMIT,"SIZE");
        data=ByteBuffer.wrap(bytes.clone()).order(ByteOrder.LITTLE_ENDIAN);
        this.program=program;
        if(program)require(expectedPlatform==2 && ProgramProfile.CODE.equals(DeckBundle.digest(data.array())),"PROGRAM_HASH");
        require(data.getInt(0)==0xfeedfacf,"MACH64");
        require(data.getInt(4)==0x0100000c && data.getInt(8)==0,"CPU");
        require(data.getInt(12)==2,"EXECUTABLE");
        int n=data.getInt(16), size=data.getInt(20);
        require(n>0 && n<=64,"COMMANDS");
        span(32,size,bytes.length);
        int end=32+size,p=32;
        long start=-1,base=-1;
        boolean ios=false;
        for(int i=0;i<n;i++) {
            span(p,8,end);
            int type=data.getInt(p), length=data.getInt(p+4);
            require(length>=8 && length%8==0,"COMMAND_SIZE");
            span(p,length,end);
            switch(type) {
                case 0x19: {
                    require(length>=72,"SEGMENT");
                    int count=data.getInt(p+64), prot=data.getInt(p+60);
                    require(count>=0 && count<=64 && length==72+80*count,"SECTIONS");
                    long vm=data.getLong(p+24), vmsize=data.getLong(p+32);
                    long file=data.getLong(p+40), sz=data.getLong(p+48);
                    span(file,sz,bytes.length);
                    require(vm>=0 && vm<0x200000000L && vmsize>=sz && vmsize<=0x100000000L,"SEGMENT");
                    require(prot==0 || prot==1 || prot==3 || prot==5,"PROTECTION");
                    for(Segment old:segments) if(sz>0 && old.size>0) {
                        require(vm+sz<=old.vm || vm>=old.vm+old.size,"OVERLAP");
                        require(file+sz<=old.file || file>=old.file+old.size,"OVERLAP");
                    }
                    segments.add(new Segment(vm,(int)file,(int)sz,prot));
                    if (prot==5) {
                        require(base==-1 && file==0 && sz>=end && vm==0x100000000L,"TEXT");
                        base=vm;
                    }
                    for(int j=0;j<count;j++) {
                        int sec=p+72+80*j;
                        if ("__objc_selrefs".equals(nameOrEmpty(sec))) {
                            long len=data.getLong(sec+40);
                            selectors=data.getLong(sec+32);
                            require(prot==3 && selectorCount==0 && len>=8 && len<=2048 && len%8==0,"SELECTOR_LIST");
                            selectorCount=(int)len/8;
                            require(offset(selectors,(int)len,1)==data.getInt(sec+48),"SELECTOR_ADDRESS");
                        }
                        if ("__objc_catlist".equals(nameOrEmpty(sec))) {
                            long len=data.getLong(sec+40);
                            categoryList=data.getLong(sec+32);
                            require(prot==3 && categories==0 && len>0 && len<=32 && len%8==0,"CATEGORY_LIST");
                            categories=(int)len/8;
                            require(offset(categoryList,(int)len,1)==data.getInt(sec+48),"CATEGORY_ADDRESS");
                        }
                        if ("__objc_classlist".equals(new String(data.array(),sec,16,StandardCharsets.US_ASCII))) {
                            long len=data.getLong(sec+40);
                            classList=data.getLong(sec+32);
                            require(prot==3 && classes==0 && len>=8 && len<=64 && len%8==0,"CLASS_LIST");
                            classes=(int)len/8;
                            require(offset(classList,(int)len,1)==data.getInt(sec+48),"CLASS_ADDRESS");
                        }
                        // A section name may use all 16 bytes without a terminator.
                        if(data.get(sec+6)==0 && "__text".equals(name(sec,sec+16))) {
                            require(prot==5 && textLength==0,"TEXT");
                            textStart=data.getInt(sec+48);
                            long len=data.getLong(sec+40);
                            span(textStart,len,(int)sz);
                            require(len>=4 && textStart>=end && data.getLong(sec+32)==vm+textStart,"TEXT");
                            textLength=(int)len;
                        }
                    }
                    break;
                }
                case 0x80000028:
                    require(length==24 && start<0,"ENTRY");
                    start=data.getLong(p+8);
                    require(start>=0 && start<bytes.length,"ENTRY"); break;
                case 0x2c:
                    require(length==24 && data.getInt(p+16)==0,"ENCRYPTED"); break;
                case 0x25: require(!ios && length==16 && expectedPlatform==2,"IOS");
                    platform=2; minimum=data.getInt(p+8); ios=true; break;
                case 0x32:
                    require(!ios && length>=24 && data.getInt(p+8)==expectedPlatform,"IOS");
                    require(data.getInt(p+20)==(length-24)/8,"BUILD_TOOLS");
                    platform=expectedPlatform;minimum=data.getInt(p+12);ios=true;break;
                case 2: require(length==24 && sym==0,"SYMTAB"); sym=p; break;
                case 0xb: require(length==80 && dysym==0,"DYSYMTAB"); dysym=p; break;
                case 0x80000034:case 0x80000033:{
                    require(length==16,"FIXUP_COMMAND");
                    int off=data.getInt(p+8),len=data.getInt(p+12);
                    span(off,len,bytes.length);
                    require(off>=end && len>0 && len<=16384,"FIXUP_SPAN");
                    if(type==0x80000034){require(chains==0,"FIXUP_DUP");chains=p;}
                    else {require(exports==0,"EXPORT_DUP");exports=p;}
                    break;
                }
                case 0x80000022:require(classic==0,"DYLD_DUP");classic=p;break;
                case 0xe: case 0x1b: case 0x26: case 0x29: case 0x1d: case 0xc: break;
                default: throw fault("UNSUPPORTED_LC_"+Integer.toHexString(type));
            }
            p+=length;
        }
        require(p==end && ios && base>0 && start>=0,"IOS_ENTRY");
        require((chains==0)==(exports==0) && (chains==0 || (classic==0 && platform==2 && (minimum==(16<<16) || minimum==IOS_SCENE))),"FIXUP_PROFILE");
        entry=base+start;
        fetch(entry);
    }
}
