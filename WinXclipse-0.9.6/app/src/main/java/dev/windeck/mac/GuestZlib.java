package dev.windeck.mac;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import static dev.windeck.mac.Fault.require;

/**
 * Guest-local LP64 libz bridge. All buffers cross checked memory, never native pointers.
 * Compatibility ID describes this bridge, not an inferred version of a platform library.
 */
final class GuestZlib {
    static final String VERSION="1.WinDeckMac-0.10 (java.util.zip)";
    static final int MAX_BUFFER=1024*1024+65536,MAX_TRAFFIC=16*1024*1024;
    private static final int MAX_ACTIVE=4,MAX_CODECS=64,CHUNK=16384,STRUCT=112;
    private static final long BANNER=MachO.GLOBALS+4000;
    private static final int OK=0,END=1,DICT=2,STREAM=-2,DATA=-3,BUF=-5,VERSION_ERROR=-6;
    private final Utility u;
    private final Memory mem;
    private final Map<Long,Codec> streams=new HashMap<>();
    private final byte[] scratch=new byte[CHUNK];
    private int traffic,issued;
    GuestZlib(Utility u,ByteBuffer globals){
        this.u=u;mem=u.mem;
        byte[] banner=(VERSION+"\0").getBytes(StandardCharsets.US_ASCII);
        ByteBuffer page=globals.duplicate();page.position(4000);page.put(banner);
    }
    static boolean symbol(String name){
        switch(name){
            case "_zlibVersion":case "_compress":case "_compress2":case "_compressBound":
            case "_uncompress":case "_uncompress2":case "_crc32":case "_crc32_z":
            case "_adler32":case "_adler32_z":
            case "_deflateInit_":case "_deflateInit2_":case "_deflate":case "_deflateEnd":
            case "_deflateBound":case "_deflateReset":case "_inflateInit_":case "_inflateInit2_":
            case "_inflate":case "_inflateEnd":case "_inflateReset":return true;
            default:return false;
        }
    }
    private void poll(){
        require(!Thread.currentThread().isInterrupted(),Fault.Reason.INTERRUPTED,"Codec interrupted");
        if(u.vm.progress!=null)u.vm.progress.observe(u.vm.steps);
    }
    private static int size(long n){
        require(n>=0 && n<=MAX_BUFFER,Fault.Reason.COMPRESSION,"Codec buffer limit exceeded");
        return (int)n;
    }
    private void charge(int n){
        require(n>=0 && n<=MAX_TRAFFIC-traffic,Fault.Reason.COMPRESSION,"Codec traffic limit exceeded");
        traffic+=n;poll();
    }
    private static long bound(long n){
        size(n);
        return n+(n>>>12)+(n>>>14)+(n>>>25)+13;
    }
    private static int[] table(){
        int[] table=new int[256];
        for(int k=0;k<256;k++){
            int crc=k;
            for(int b=0;b<8;b++)crc=(crc>>>1)^((crc&1)==0?0:0xedb88320);
            table[k]=crc;
        }
        return table;
    }
    private static final int[] CRC=table();
    private long checksum(boolean crc,long seed,long ptr,long count){
        if(ptr==0)return crc?0:1;
        int n=size(count);
        int value=~(int)seed,lo=(int)seed&65535,hi=((int)seed>>>16);
        for(int off=0;off<n;){
            int len=Math.min(n-off,CHUNK);
            charge(len);byte[] data=mem.bytes(ptr+off,len);off+=len;
            if(crc)for(byte v:data)value=(value>>>8)^CRC[(value^v)&255];
            else for(byte v:data){lo=(lo+(v&255))%65521;hi=(hi+lo)%65521;}
        }
        return (crc?~value:(hi<<16)|lo)&0xffffffffL;
    }
    private static final class Codec implements AutoCloseable {
        final long tag;
        final boolean encode,raw;
        final Deflater def;
        final Inflater inf;
        boolean finishing,ended,broken;
        int pending;
        Codec(long tag,boolean encode,int level,boolean raw){
            this.tag=tag;this.encode=encode;this.raw=raw;
            def=encode?new Deflater(level,raw):null;
            inf=encode?null:new Inflater(raw);
        }
        void input(byte[] b){
            if(encode)def.setInput(b);else inf.setInput(b);
            pending=b.length;
        }
        long in(){return encode?def.getBytesRead():inf.getBytesRead();}
        long out(){return encode?def.getBytesWritten():inf.getBytesWritten();}
        long adler(){return (encode?def.getAdler():inf.getAdler())&0xffffffffL;}
        boolean done(){return encode?def.finished():inf.finished();}
        void reset(){
            if(encode)def.reset();else inf.reset();
            finishing=ended=broken=false;pending=0;
        }
        @Override public void close(){if(encode)def.end();else inf.end();}
    }
    private Codec create(boolean encode,int level,boolean raw){
        require(issued<MAX_CODECS && streams.size()<MAX_ACTIVE,Fault.Reason.COMPRESSION,"Too many codecs");
        return new Codec(0x650000000000L+(++issued)*256L,encode,level,raw);
    }
    void release(){
        for(Codec stream:streams.values())stream.close();
        streams.clear();
    }
    int live(){return streams.size();}
    private static boolean level(int n){return n>=-1 && n<=9;}
    private int start(long ptr,boolean encode,int level,int method,int window,int memory,int strategy,long ver,int len){
        if(ver==0 || mem.read(ver,1)!='1' || len!=STRUCT)return VERSION_ERROR;
        if(ptr==0 || !level(level) || method!=8 || memory!=8 || strategy!=0 ||
           (window!=15 && window!=-15) || streams.containsKey(ptr))return STREAM;
        mem.require(ptr,STRUCT,Memory.R|Memory.W);
        // Non-default guest callbacks would require a second allocator ABI.
        if(mem.read(ptr+64,8)!=0 || mem.read(ptr+72,8)!=0)return STREAM;
        Codec c=create(encode,level,window<0);
        streams.put(ptr,c);
        mem.write(ptr+56,8,c.tag);
        update(ptr,c);
        return OK;
    }
    private Codec stream(long ptr,boolean encode){
        Codec c=streams.get(ptr);
        return c!=null && c.encode==encode && mem.read(ptr+56,8)==c.tag?c:null;
    }
    private void update(long ptr,Codec c){
        mem.write(ptr+16,8,c.in());mem.write(ptr+40,8,c.out());
        mem.write(ptr+48,8,0);mem.write(ptr+88,4,2);mem.write(ptr+96,8,c.adler());
    }
    private int reset(long ptr,boolean encode){
        Codec c=stream(ptr,encode);if(c==null)return STREAM;
        c.reset();update(ptr,c);return OK;
    }
    private int end(long ptr,boolean encode){
        Codec c=stream(ptr,encode);if(c==null)return STREAM;
        int code=encode && !c.ended && (c.in()!=0 || c.out()!=0)?DATA:OK;
        streams.remove(ptr);c.close();mem.write(ptr+56,8,0);
        return code;
    }
    /** Continuations keep at most one small, already charged input span per stream. */
    private int pump(Codec c,long in,int n,long out,int capacity,int flush,boolean discardEmpty){
        if(c.broken)return DATA;
        if(c.ended)return END;
        if(c.encode?(flush!=0 && flush!=2 && flush!=3 && flush!=4):(flush<0 || flush>4))return STREAM;
        if((in==0 && n!=0) || (out==0 && !discardEmpty) || n<c.pending)return STREAM;
        if(capacity==0)return BUF;
        if(c.finishing && (flush!=4 || n!=c.pending))return STREAM;
        if(n>0)mem.require(in,n,Memory.R);
        if(!discardEmpty)mem.require(out,capacity,Memory.W);
        int used=0,made=0;
        // A full output buffer can coincide with an internal input chunk boundary.
        // inflate may still have to consume a checksum or final block marker without
        // producing more bytes. Keep the caller's capacity exact for this drain.
        while(made<capacity || !c.encode && used<n){
            poll();
            if(c.pending==0 && used<n){
                int len=Math.min(CHUNK,n-used);
                // Do not split a short trailer off the last input chunk. This also
                // works on implementations that skip inflate with a zero output length.
                if(!c.encode && n-used>CHUNK && n-used-CHUNK<=16)len-=16;
                charge(len);c.input(mem.bytes(in+used,len));
            }
            boolean last=n==used+c.pending;
            if(c.encode && last && flush==4 && !c.finishing){c.def.finish();c.finishing=true;}
            int room=Math.min(capacity-made,CHUNK);
            long before=c.in();
            int len;
            try{
                if(c.encode)len=c.def.deflate(scratch,0,room,last && flush!=4?flush:0);
                else len=c.inf.inflate(scratch,0,room);
            }catch(DataFormatException corrupt){
                c.broken=true;return DATA;
            }
            int consumed=(int)(c.in()-before);
            require(consumed>=0 && consumed<=c.pending && len>=0 && len<=room,
                Fault.Reason.COMPRESSION,"Invalid codec progress");
            used+=consumed;c.pending-=consumed;
            if(len!=0){
                charge(len);
                if(!discardEmpty)mem.put(out+made,scratch,len);
                made+=len;
            }
            if(c.done()){c.ended=true;return END;}
            if(!c.encode && c.inf.needsDictionary())return DICT;
            if(consumed==0 && len==0)break;
            if(c.encode && flush!=4 && used==n && len<room)break;
            if(!c.encode && used==n && len<room && c.inf.needsInput())break;
        }
        if(!c.encode && flush==4)return BUF;
        return used!=0 || made!=0?OK:BUF;
    }
    private int step(long ptr,boolean encode,int flush){
        Codec c=stream(ptr,encode);
        if(c==null)return STREAM;
        long input=mem.read(ptr,8),output=mem.read(ptr+24,8);
        int available=size(mem.read(ptr+8,4)),capacity=size(mem.read(ptr+32,4));
        long from=c.in(),to=c.out();
        int code=pump(c,input,available,output,capacity,flush,false);
        long used=c.in()-from,made=c.out()-to;
        require(used>=0 && used<=available && made>=0 && made<=capacity,
            Fault.Reason.COMPRESSION,"Stream accounting error");
        mem.write(ptr,8,input+used);mem.write(ptr+8,4,available-used);
        mem.write(ptr+24,8,output+made);mem.write(ptr+32,4,capacity-made);
        update(ptr,c);
        return code;
    }
    private int one(boolean encode,int level,long out,long outSize,long in,long count,boolean lengthPtr){
        if(!level(level) || outSize==0 || lengthPtr && count==0)return STREAM;
        mem.require(outSize,8,Memory.R|Memory.W);
        if(lengthPtr)mem.require(count,8,Memory.R|Memory.W);
        int capacity=size(mem.read(outSize,8)),available=size(lengthPtr?mem.read(count,8):count);
        if((out==0 && capacity!=0) || (in==0 && available!=0))return STREAM;
        boolean empty=!encode && capacity==0;
        try(Codec c=create(encode,level,false)){
            int result=pump(c,in,available,out,empty?1:capacity,4,empty);
            mem.write(outSize,8,empty?0:c.out());
            if(lengthPtr)mem.write(count,8,c.in());
            if(empty && c.out()!=0)return BUF;
            if(result==END)return OK;
            if(result==STREAM || result==DATA)return result;
            if(encode || c.out()>=capacity && !empty)return BUF;
            return DATA;
        }
    }
    boolean call(Cpu cpu,String symbol,long a,long b,long c){
        long value;
        switch(symbol){
            case "_zlibVersion":value=BANNER;break;
            case "_crc32":case "_crc32_z":case "_adler32":case "_adler32_z":
                value=checksum(symbol.startsWith("_crc"),a,b,symbol.endsWith("_z")?c:c&0xffffffffL);break;
            case "_compressBound":value=bound(a);break;
            case "_compress":case "_compress2":
                value=one(true,symbol.equals("_compress2")?(int)cpu.arg(4):-1,a,b,c,cpu.arg(3),false);break;
            case "_uncompress":case "_uncompress2":
                value=one(false,-1,a,b,c,cpu.arg(3),symbol.equals("_uncompress2"));break;
            case "_deflateInit_":value=start(a,true,(int)b,8,15,8,0,c,(int)cpu.arg(3));break;
            case "_inflateInit_":value=start(a,false,-1,8,15,8,0,b,(int)c);break;
            case "_deflateInit2_":
                value=start(a,true,(int)b,(int)c,(int)cpu.arg(3),(int)cpu.arg(4),(int)cpu.arg(5),cpu.arg(6),(int)cpu.arg(7));break;
            case "_inflateInit2_":value=start(a,false,-1,8,(int)b,8,0,c,(int)cpu.arg(3));break;
            case "_deflateBound":{
                Codec s=stream(a,true);
                value=s==null?bound(b)+(b>>>3)+16:bound(b)-(s.raw?6:0);break;
            }
            case "_deflate":case "_inflate":value=step(a,symbol.equals("_deflate"),(int)b);break;
            case "_deflateEnd":case "_inflateEnd":value=end(a,symbol.equals("_deflateEnd"));break;
            case "_deflateReset":case "_inflateReset":value=reset(a,symbol.equals("_deflateReset"));break;
            default:return false;
        }
        cpu.returned(value);return true;
    }
}
