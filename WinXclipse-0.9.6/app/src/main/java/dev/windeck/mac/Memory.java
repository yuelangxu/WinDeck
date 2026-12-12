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
        final byte[] data;
        final int perms;
        Region(long start, int size, int perms) {
            this.start=start; data=new byte[size]; this.perms=perms;
        }
    }
    private final ArrayList<Region> regions = new ArrayList<>();
    private int total;
    Region map(long address, int size, int perms) {
        Fault.check(size>0 && address>=4096 && address<=STACK+STACK_SIZE-size, "Invalid VM range");
        Fault.check((perms & ~7)==0 && (perms & 6)!=6, "Invalid VM permissions");
        Fault.check(total<=MAX_IMAGE+STACK_SIZE-size && regions.size()<64, "VM limit exceeded");
        for (Region r:regions)
            Fault.check(address+size<=r.start || address>=r.start+r.data.length,"Overlapping mappings");
        Region r = new Region(address,size,perms);
        regions.add(r); total+=size;
        return r;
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
    private long get(long address,int n,int access) {
        Region r=locate(address,n,access);
        int offset=(int)(address-r.start);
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
    void put(long a,byte[] data){
        Region r=locate(a,data.length,W);
        System.arraycopy(data,0,r.data,(int)(a-r.start),data.length);
    }
    byte[] bytes(long a,int n){
        Region r=locate(a,n,R);
        int off=(int)(a-r.start);
        return java.util.Arrays.copyOfRange(r.data,off,off+n);
    }
    byte[] string(long a) {
        Region r=locate(a,1,R);
        int first=(int)(a-r.start), end=first;
        while(end<r.data.length && end-first<=8192 && r.data[end]!=0) end++;
        Fault.check(end<r.data.length && end-first<=8192, "Guest string too long or unterminated");
        return java.util.Arrays.copyOfRange(r.data,first,end);
    }
    String utf8(long a){return new String(string(a),StandardCharsets.UTF_8);}
}
