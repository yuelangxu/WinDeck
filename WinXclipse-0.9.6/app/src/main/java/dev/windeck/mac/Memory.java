package dev.windeck.mac;

import java.util.ArrayList;
import java.nio.charset.StandardCharsets;

final class Memory {
    static final long STACK = 0x7fff00000000L;
    static final int STACK_SIZE = 256 * 1024;
    static final int MAX_IMAGE = 8 * 1024 * 1024;
    static final int R=1, W=2, X=4;
    static final class Region {
        final long start;
        byte[] data;
        final int perms;
        Region(long start, int size, int perms) {
            this.start=start; data=new byte[size]; this.perms=perms;
        }
    }
    private final ArrayList<Region> regions = new ArrayList<>();
    private int total;
    private Region instructionRegion;
    int stringLimit=8192;
    Region map(long address, int size, int perms) {
        Fault.check(size>0 && address>=4096 && address<=STACK+STACK_SIZE-size, "Invalid VM range");
        Fault.check((perms & ~7)==0 && (perms & 6)!=6, "Invalid VM permissions");
        Fault.require(total<=MAX_IMAGE+STACK_SIZE-size && regions.size()<64,Fault.Reason.MEMORY,"VM limit exceeded");
        for (Region r:regions)
            Fault.check(address+size<=r.start || address>=r.start+r.data.length,"Overlapping mappings");
        Region r = new Region(address,size,perms);
        regions.add(r); total+=size;
        return r;
    }
    /** Only used for complete read/write mappings owned by the volume. */
    void releaseShared(Region r){
        Fault.check(r!=null && r.perms==(R|W) && regions.remove(r),"Invalid shared mapping");
        total-=r.data.length;
    }
    /** Enlarge only an existing read/write arena, without crossing another mapping. */
    byte[] grow(Region region,int size){
        Fault.check(region.perms==(R|W) && size>region.data.length && size<=MAX_IMAGE &&
            region.start<=STACK+STACK_SIZE-size && regions.contains(region),"Invalid arena growth");
        int delta=size-region.data.length;
        Fault.require(total<=MAX_IMAGE+STACK_SIZE-delta,Fault.Reason.MEMORY,"VM limit exceeded");
        for(Region other:regions)if(other!=region)
            Fault.check(region.start+size<=other.start || region.start>=other.start+other.data.length,
                "Overlapping arena growth");
        total+=delta;
        return region.data=java.util.Arrays.copyOf(region.data,size);
    }
    private Region locate(long address,int n,int access) {
        for (int i=0;i<regions.size();i++) {
            Region r=regions.get(i);
            if (n>=0 && address>=r.start && address<=r.start+r.data.length-n) {
                if ((r.perms & access)==access) return r;
                throw new Fault("Permission fault at 0x"+Long.toHexString(address));
            }
        }
        throw new Fault("Unmapped address 0x"+Long.toHexString(address));
    }
    void require(long address,int n,int access){locate(address,n,access);}
    private static int little32(byte[] data,int i){
        return (data[i]&255)|((data[i+1]&255)<<8)|((data[i+2]&255)<<16)|(data[i+3]<<24);
    }
    // Cache only executable mappings. A region's permissions never change and W+X is forbidden.
    int instruction(long pc){
        if((pc&3)!=0)throw new Fault("Unaligned PC");
        Region r=instructionRegion;
        if(r==null || pc<r.start || pc>r.start+r.data.length-4)
            instructionRegion=r=locate(pc,4,X);
        return little32(r.data,(int)(pc-r.start));
    }
    private long get(long address,int n,int access) {
        Region r=locate(address,n,access);
        int offset=(int)(address-r.start);
        if(n==4)return little32(r.data,offset)&0xffffffffL;
        if(n==8)return (little32(r.data,offset)&0xffffffffL)|((long)little32(r.data,offset+4)<<32);
        long value=0;
        for(int i=n-1;i>=0;i--) value=(value<<8)|(r.data[offset+i]&255);
        return value;
    }
    long fetch(long a,int n){return get(a,n,X);}
    long read(long a,int n){return get(a,n,R);}
    void write(long a,int n,long value) {
        Region r=locate(a,n,W);
        int off=(int)(a-r.start);
        for(int i=0;i<n;i++) { r.data[off+i]=(byte)value; value>>>=8; }
    }
    void put(long a,byte[] data){put(a,data,data.length);}
    void put(long a,byte[] data,int count){
        Fault.check(count>=0 && count<=data.length,"Invalid copy length");
        Region r=locate(a,count,W);
        System.arraycopy(data,0,r.data,(int)(a-r.start),count);
    }
    byte[] bytes(long a,int n){
        Region r=locate(a,n,R);
        int off=(int)(a-r.start);
        return java.util.Arrays.copyOfRange(r.data,off,off+n);
    }
    byte[] boundedString(long a,int limit){
        Fault.check(limit>=0 && limit<=stringLimit,"Invalid precision");
        if(limit==0)return new byte[0];
        Region r=locate(a,1,R);
        int first=(int)(a-r.start),end=first;
        while(end<r.data.length && end-first<limit && r.data[end]!=0)end++;
        Fault.check(end-first==limit || end<r.data.length,"Unterminated precision string");
        return java.util.Arrays.copyOfRange(r.data,first,end);
    }
    byte[] string(long a) {
        Region r=locate(a,1,R);
        int first=(int)(a-r.start), end=first;
        while(end<r.data.length && end-first<=stringLimit && r.data[end]!=0) end++;
        Fault.check(end<r.data.length && end-first<=stringLimit, "Guest string too long or unterminated");
        return java.util.Arrays.copyOfRange(r.data,first,end);
    }
    String utf8(long a){return new String(string(a),StandardCharsets.UTF_8);}
}
