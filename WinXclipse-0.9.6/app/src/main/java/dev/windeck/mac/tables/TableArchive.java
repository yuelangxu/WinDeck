package dev.windeck.mac.tables;

import dev.windeck.mac.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import static dev.windeck.mac.DocumentRequest.Export;

/**
 * Fixed archive functions of the original Mac sqlite3. No interpolated SQL, guest filenames,
 * mounted host folders, user commands, extension loading or execution of an archive member.
 * Unlike window SQL these four literal programs require the CLI's bundled archive functions.
 */
public final class TableArchive {
    private TableArchive(){}
    private static final String ZIP="SELECT writefile('input-1',zipfile('Table.db',33188,315532800,readfile('input-2'),8));";
    private static final String ZLIB="SELECT writefile('input-1',sqlar_compress(readfile('input-2')));";
    private static final String UNZIP="SELECT writefile('input-1',data) FROM zipfile(readfile('input-2'));";
    // One beyond the input limit so SQLar never interprets a stream as an uncompressed block.
    private static final String UNZLIB="SELECT writefile('input-1',sqlar_uncompress(readfile('input-2'),524289));";
    private static String[] args(Export format,boolean pack){
        if(format==null || !format.archive())throw new Fault("Select ZIP or zlib");
        String command=format==Export.ZIP?(pack?ZIP:UNZIP):(pack?ZLIB:UNZLIB);
        return new String[]{"-batch","-noinit","-bail","-list","-noheader",":memory:",command};
    }
    static GuestExport recipe(Export format){
        return new GuestExport(format,args(format,true),(input,archive)->matches(format,input,archive));
    }
    public static final class Result {
        public final Export format;
        public final boolean packed;
        public final int inputBytes,outputBytes;
        public final Runner.Result process;
        private final byte[] output;
        Result(Export format,boolean pack,int input,byte[] out,Runner.Result process){
            this.format=format;packed=pack;inputBytes=input;outputBytes=out.length;output=out;this.process=process;
        }
        public byte[] bytes(){return output.clone();}
        public DocumentIO.Source source(){return ()->new ByteArrayInputStream(bytes());}
    }
    static Result transform(GuestTool helper,byte[] input,Export format,boolean pack,
                            Consumer<GuestTool.Run> started){
        String[] argv=args(format,pack);
        if(!pack)inspect(format,input);
        GuestVolume selected=GuestVolume.editable(new byte[0],input);
        GuestVolume.Result r=helper.atTime(java.time.Instant.EPOCH).runVolume(argv,new byte[0],selected,started);
        if(r.process.exitCode!=0 || r.outcome!=GuestVolume.Outcome.CHANGED)
            throw new Fault("Archive operation failed or the document exceeds 512 KiB");
        byte[] output=r.snapshot.bytes(0);
        byte[] original=pack?input:output,archive=pack?output:input;
        if(!matches(format,original,archive))
            throw new Fault("Invalid archive or unsupported database. Try a single database in a deflated ZIP.");
        return new Result(format,pack,input.length,output,r.process);
    }
    private static final class Member {
        int start,size,plain,method;
        long crc;
    }
    private static void valid(boolean test){if(!test)throw new Fault("Expected a complete, unencrypted single-file archive");}
    private static int u16(byte[] b,int i){
        valid(i>=0 && i<=b.length-2);
        return (b[i]&255)|((b[i+1]&255)<<8);
    }
    private static int u32(byte[] b,int i){return u16(b,i)|(u16(b,i+2)<<16);}
    private static void extra(byte[] b,int start,int len){
        int end=start+len;
        valid(start>=0 && end<=b.length);
        while(start<end){
            valid(end-start>=4 && u16(b,start)!=1); // no ZIP64
            start+=4+u16(b,start+2);valid(start<=end);
        }
    }
    /** Reject path-like names and contradictory local/central records before entering the guest. */
    private static Member inspect(Export format,byte[] b){
        valid(b!=null && b.length>0 && b.length<=GuestVolume.MAX_BYTES);
        Member item=new Member();
        if(format==Export.ZLIB){
            valid(b.length>=8 && (b[0]&15)==8 && (b[0]&255)<128 && (b[1]&32)==0 &&
                (((b[0]&255)<<8)+(b[1]&255))%31==0);
            item.size=b.length;return item;
        }
        int e=b.length-22;
        valid(format==Export.ZIP && e>=76 && u32(b,e)==0x06054b50 && u32(b,e+4)==0 &&
            u16(b,e+8)==1 && u16(b,e+10)==1 && u16(b,e+20)==0);
        int c=u32(b,e+16);
        valid(c>=30 && c<=e-46 && u32(b,e+12)==e-c && u32(b,c)==0x02014b50 &&
            u16(b,c+34)==0 && u32(b,c+42)==0 && u32(b,0)==0x04034b50);
        int flags=u16(b,c+8),method=u16(b,c+10),kind=(u32(b,c+38)>>>28);
        valid((flags&~0x080e)==0 && flags==u16(b,6) && (method==8 || method==0) &&
            method==u16(b,8) && (kind==0 || kind==8) && (u16(b,c+38)&16)==0);
        int names=u16(b,c+28),extras=u16(b,c+30),local=u16(b,28);
        valid(names>0 && names<=255 && names==u16(b,26) && c+46+names+extras+u16(b,c+32)==e);
        item.start=30+names+local;item.size=u32(b,c+20);item.plain=u32(b,c+24);
        item.crc=u32(b,c+16)&0xffffffffL;item.method=method;
        valid(item.size>0 && item.size<=GuestVolume.MAX_BYTES && item.plain>0 && item.plain<=GuestVolume.MAX_BYTES &&
            item.start<=c-item.size && (method!=0 || item.size==item.plain));
        for(int i=0;i<names;i++){
            int ch=b[30+i]&255;
            valid(ch==(b[c+46+i]&255) && ch>=32 && ch!=127 && ch!='/' && ch!='\\' && ch!=':' &&
                (ch<128 || (flags&2048)!=0));
        }
        try{
            String name=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b,30,names)).toString();
            valid(!name.equals(".") && !name.equals(".."));
        }catch(java.nio.charset.CharacterCodingException bad){throw new Fault("Invalid archive name");}
        extra(b,30+names,local);extra(b,c+46+names,extras);
        int end=item.start+item.size;
        if((flags&8)==0){
            valid(end==c && u32(b,14)==u32(b,c+16) && u32(b,18)==item.size && u32(b,22)==item.plain);
        }else{
            valid((u32(b,14)==0 || u32(b,14)==u32(b,c+16)) &&
                (u32(b,18)==0 || u32(b,18)==item.size) && (u32(b,22)==0 || u32(b,22)==item.plain));
            if(end+16==c && u32(b,end)==0x08074b50)end+=4;
            valid(end+12==c && u32(b,end)==u32(b,c+16) && u32(b,end+4)==item.size && u32(b,end+8)==item.plain);
        }
        return item;
    }
    /** Independently check the data produced by the guest. Only guest bytes may be returned. */
    static boolean matches(Export format,byte[] plain,byte[] archive){
        if(!(TableDeskCatalog.accepts(plain) || SQLiteWal.isWal(plain)) || plain.length==0)return false;
        Member m;
        try{m=inspect(format,archive);}catch(Fault invalid){return false;}
        if(format==Export.ZIP){
            CRC32 crc=new CRC32();crc.update(plain);
            if(m.plain!=plain.length || crc.getValue()!=m.crc)return false;
            if(m.method==0){
                for(int i=0;i<plain.length;i++)if(plain[i]!=archive[m.start+i])return false;
                return true;
            }
        }
        Inflater verify=new Inflater(format==Export.ZIP);
        try{
            verify.setInput(archive,m.start,m.size);
            byte[] block=new byte[8192];int offset=0;
            while(!verify.finished()){
                if(Thread.currentThread().isInterrupted())return false;
                int n=verify.inflate(block);
                if(n==0 && !verify.finished() || n>plain.length-offset)return false;
                for(int i=0;i<n;i++)if(block[i]!=plain[offset+i])return false;
                offset+=n;
            }
            return offset==plain.length && verify.getRemaining()==0;
        }catch(DataFormatException invalid){return false;}
        finally{verify.end();}
    }
}
