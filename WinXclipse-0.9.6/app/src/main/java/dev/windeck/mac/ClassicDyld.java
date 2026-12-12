package dev.windeck.mac;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import static dev.windeck.mac.Fault.check;
import static dev.windeck.mac.MachO.span;

/** Classic dyld pointer opcodes from mach-o/loader.h, preferred VM addresses
 * and eager resolution of lazy imports. */
final class ClassicDyld {
    private static final int POINTER=8, MAX_REBASE=8192, MAX_BIND=1024;
    private final MachO image;
    private final ByteBuffer file;
    private final HashSet<Long> rebases=new HashSet<>();
    private final Map<Long,Binding> bindings=new LinkedHashMap<>();
    private int pos,end,offset,budget=16384;
    private Memory.Region segment;
    private boolean pointer;
    private int library;
    private String symbol;

    private static final class Binding {
        final int library;
        final String name;
        long resolved;
        Binding(int library,String name){this.library=library; this.name=name;}
    }

    private ClassicDyld(MachO image,ByteBuffer file){this.image=image; this.file=file;}

    static void apply(MachO m,ByteBuffer file,int commandOffset){
        span(commandOffset,48,file.limit());
        int[] starts=new int[5], sizes=new int[5];
        int headerEnd=32+file.getInt(20); // sizeofcmds validated by MachO
        for(int i=0;i<5;i++){
            int p=commandOffset+8+8*i;
            int start=starts[i]=file.getInt(p), length=sizes[i]=file.getInt(p+4);
            span(start,length,file.limit());
            if(length==0)continue;
            check(start>=headerEnd,"Classic dyld stream overlaps load commands");
            for(int j=0;j<i;j++){
                check(sizes[j]==0 || starts[j]+sizes[j]<=start || start+length<=starts[j],
                    "Overlapping classic dyld streams");
            }
        }
        check(sizes[2]==0,"Weak binding unsupported");
        ClassicDyld d=new ClassicDyld(m,file);
        d.stream(starts[0],sizes[0],true,false);
        d.stream(starts[1],sizes[1],false,false);
        d.stream(starts[3],sizes[3],false,true);
        // The export trie is range checked only. Resolve all imports before
        // modifying guest data, so a malformed stream cannot patch any slot.
        for(Binding binding:d.bindings.values())
            binding.resolved=m.bindImport(binding.library,binding.name);
        for(Map.Entry<Long,Binding> e:d.bindings.entrySet())
            m.mem.write(e.getKey(),POINTER,e.getValue().resolved);
    }

    private int next(){
        check(pos<end,"Truncated classic dyld stream");
        return file.get(pos++)&255;
    }

    private int uleb(){
        // Every supported operand fits in the image size cap (< 2^28).
        int value=0;
        for(int shift=0;shift<28;shift+=7){
            int b=next();
            value|=(b&127)<<shift;
            if((b&128)==0){
                check(value<=Memory.MAX_IMAGE,"Classic dyld operand too large");
                return value;
            }
        }
        throw new Fault("Invalid classic dyld ULEB");
    }

    private String symbolName(){
        int start=pos;
        for(int b=next();b!=0;b=next())
            check(pos-start<=512 && b>=33 && b<=126,"Unsupported classic import name");
        check(pos>start+1,"Empty classic import name");
        return new String(file.array(),file.arrayOffset()+start,pos-start-1,StandardCharsets.US_ASCII);
    }

    private void select(int index){
        check(index<image.segments.size(),"Invalid classic dyld segment");
        segment=image.segments.get(index);
        check(segment!=null && segment.perms==(Memory.R|Memory.W),"Invalid classic dyld target permissions");
        offset=uleb();
        span(offset,POINTER,segment.data.length);
    }

    private void advance(int n){
        check(segment!=null && offset<=segment.data.length-n,"Invalid classic dyld address");
        offset+=n;
    }

    private boolean inImage(long address){
        for(Memory.Region r:image.segments)
            if(r!=null && address>=r.start && address<r.start+r.data.length)return true;
        return false;
    }

    private void applySlots(int count,int skip,boolean rebase,boolean lazy){
        check(pointer && segment!=null,"Missing classic dyld pointer state");
        int remaining=rebase?MAX_REBASE-rebases.size():MAX_BIND-bindings.size();
        check(count>0 && count<=remaining,"Invalid classic dyld fixup count");
        check(rebase || (library>0 && symbol!=null),"Missing classic dyld import state");
        int stride=POINTER+skip;
        check((long)count*stride<=segment.data.length-offset,"Classic dyld fixup outside segment");
        for(int i=0;i<count;i++,offset+=stride){
            long slot=segment.start+offset;
            check((slot&7)==0,"Misaligned classic dyld pointer");
            if(rebase){
                // Slide is zero. Validate the original pointer, including lazy
                // slots initially pointing at a stub helper in __TEXT.
                check(rebases.add(slot),"Duplicate classic rebase");
                check(inImage(image.mem.read(slot,POINTER)),"Classic rebase points outside image");
            }else{
                // A lazy bind can replace a previously rebased helper pointer.
                check((lazy || !rebases.contains(slot)) && !bindings.containsKey(slot),
                    "Duplicate classic bind location");
                bindings.put(slot,new Binding(library,symbol));
            }
        }
    }

    private void rebase(int op){
        int imm=op&15;
        switch(op&0xf0){
            case 0x10: check(imm==1,"Unsupported classic rebase type"); pointer=true; return;
            case 0x20: select(imm); return;
            case 0x40: advance(imm*POINTER); return;
            case 0x50: applySlots(imm,0,true,false); return;
        }
        switch(op){
            case 0x30: advance(uleb()); break;
            case 0x60: applySlots(uleb(),0,true,false); break;
            case 0x70: applySlots(1,uleb(),true,false); break;
            case 0x80: applySlots(uleb(),uleb(),true,false); break;
            default: throw new Fault("Unsupported classic rebase opcode");
        }
    }

    private void bind(int op,boolean lazy){
        int imm=op&15;
        if((op&0xf0)==0x10 || op==0x20){
            library=op==0x20?uleb():imm;
            check(library>0 && library<=image.libs.size(),"Invalid classic import ordinal");
        }else if((op&0xf0)==0x40){
            check(imm==0,"Weak or flagged classic import unsupported");
            symbol=symbolName();
        }else if((op&0xf0)==0x70){
            select(imm);
        }else if(op==0x90){
            applySlots(1,0,false,lazy);
        }else if(lazy){
            throw new Fault("Unsupported lazy bind opcode");
        }else if((op&0xf0)==0xb0){
            applySlots(1,imm*POINTER,false,false);
        }else switch(op){
            case 0x51: pointer=true; break;
            case 0x60: check(next()==0,"Unsupported classic bind addend"); break;
            case 0x80: advance(uleb()); break;
            case 0xa0: applySlots(1,uleb(),false,false); break;
            case 0xc0: applySlots(uleb(),uleb(),false,false); break;
            case 0xd0: case 0xd1: throw new Fault("Threaded bindings unsupported");
            default: throw new Fault("Unsupported classic bind opcode");
        }
    }

    private void stream(int start,int length,boolean rebase,boolean lazy){
        check(length<=1024*1024,"Classic dyld stream too large");
        pos=start; end=start+length;
        while(pos<end){
            pointer=lazy;
            segment=null; offset=0; library=0; symbol=null;
            // Each lazy record has its own DONE. Other streams end at the
            // first DONE. The linker may pad any stream with zero bytes.
            if(file.get(pos)==0)break;
            while(true){
                check(budget-- > 0,"Classic dyld opcode limit exceeded");
                int op=next();
                if(op==0){
                    check(!lazy,"Incomplete lazy bind record");
                    break;
                }
                if(rebase)rebase(op);
                else bind(op,lazy);
                if(lazy && op==0x90){
                    check(next()==0,"Missing lazy bind terminator");
                    break;
                }
            }
            if(!lazy)break;
        }
        while(pos<end)check(next()==0,"Nonzero classic dyld padding");
    }
}
