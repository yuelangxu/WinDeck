package dev.windeck.mac;

import java.util.*;
import static dev.windeck.mac.Fault.check;

/** Per-image, non-executable heap. Blocks contain guest bytes only; metadata stays in the VM. */
final class GuestHeap {
    private static final long BASE=0x600000000000L;
    static final int CAPACITY=5*1024*1024, MAX_BLOCKS=32768;
    private final int maxTraffic;
    private static final class Block {
        final int off,size;
        boolean free;
        Block(int off,int size){this.off=off;this.size=size;}
    }
    private final TreeMap<Integer,Block> all=new TreeMap<>();
    private final TreeSet<Block> holes=new TreeSet<>((a,b)->a.size==b.size?Integer.compare(a.off,b.off):Integer.compare(a.size,b.size));
    private final Memory mem;
    private final Memory.Region arena;
    private byte[] data;
    int peak,live,count,traffic;
    GuestHeap(Memory mem,int maxTraffic){
        this.maxTraffic=maxTraffic;
        this.mem=mem;
        arena=mem.map(BASE,1024*1024,Memory.R|Memory.W);
        data=arena.data;
        release(0,CAPACITY);
    }
    private void release(int off,int size){
        Block h=new Block(off,size);
        h.free=true;all.put(off,h);holes.add(h);
    }
    private Block find(long ptr){
        check(ptr>=BASE && ptr<BASE+CAPACITY,"Invalid heap pointer");
        Block found=all.get((int)(ptr-BASE));
        check(found!=null && !found.free,"Invalid heap block");
        return found;
    }
    int usable(long ptr){return ptr==0?0:find(ptr).size;}
    private void ensure(int end){
        if(end>data.length)data=mem.grow(arena,((end+1048575)>>>20)<<20);
    }
    long allocate(long n,boolean clear){
        Fault.require(n>=0 && n<=CAPACITY,Fault.Reason.MEMORY,"Guest heap request too large");
        int size=Math.max(16,((int)n+15)&~15);
        Fault.require(traffic<=maxTraffic-size && count<MAX_BLOCKS,Fault.Reason.ALLOCATIONS,"Guest allocation budget exceeded");
        Block hole=holes.ceiling(new Block(0,size));
        Fault.require(hole!=null,Fault.Reason.MEMORY,"Guest heap exhausted");
        ensure(hole.off+size);
        holes.remove(hole);
        if(hole.size>size)release(hole.off+size,hole.size-size);
        all.put(hole.off,new Block(hole.off,size));
        if(clear)Arrays.fill(data,hole.off,hole.off+size,(byte)0);
        traffic+=size;live+=size;peak=Math.max(peak,live);count++;
        return BASE+hole.off;
    }
    long resize(long ptr,long size){
        if(ptr==0)return allocate(size,false);
        Block prev=find(ptr);
        Fault.require(size>=0 && size<=CAPACITY,Fault.Reason.MEMORY,"Guest heap request too large");
        if(size>0 && size<=prev.size)return ptr;
        Block next=all.get(prev.off+prev.size);
        int need=((int)size+15)&~15;
        if(size>0 && next!=null && next.free && need-prev.size<=next.size){
            int delta=need-prev.size;
            Fault.require(traffic<=maxTraffic-delta,Fault.Reason.ALLOCATIONS,"Guest allocation budget exceeded");
            ensure(prev.off+need);
            holes.remove(next);all.remove(next.off);
            all.put(prev.off,new Block(prev.off,need));
            if(delta<next.size)release(next.off+delta,next.size-delta);
            live+=delta;traffic+=delta;peak=Math.max(peak,live);
            return ptr;
        }
        long fresh=allocate(size,false);
        if(size>0)System.arraycopy(data,prev.off,data,(int)(fresh-BASE),prev.size);
        free(ptr);return fresh;
    }
    void free(long ptr){
        if(ptr==0)return;
        Block b=find(ptr);
        all.remove(b.off);
        int off=b.off,size=b.size;
        live-=size;count--;
        Map.Entry<Integer,Block> lower=all.lowerEntry(off);
        Block hi=all.get(off+size);
        if(lower!=null && lower.getValue().free){
            Block lo=lower.getValue();holes.remove(lo);all.remove(lo.off);
            off=lo.off;size+=lo.size;
        }
        if(hi!=null && hi.free){holes.remove(hi);all.remove(hi.off);size+=hi.size;}
        release(off,size);
    }
}
