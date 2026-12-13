package com.winlator.cmod.aexe;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Bounded ZIP32 view over an already-open descriptor. Never resolves an archive name to a path. */
final class Archive {
    private final FileChannel file;
    private final long start, length, directory;
    final List<Item> items = new ArrayList<>();

    static final class Item {
        final String name;
        final int flags, method;
        final long offset, compressed, bytes, crc;
        Item(String name, int flags, int method, long offset, long compressed, long bytes, long crc) {
            this.name=name; this.flags=flags; this.method=method; this.offset=offset;
            this.compressed=compressed; this.bytes=bytes; this.crc=crc;
        }
    }

    static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("Unsupported or damaged Android package.");
    }
    private static int u16(ByteBuffer b,int p) { return b.getShort(p)&65535; }
    private static long u32(ByteBuffer b,int p) { return b.getInt(p)&0xffffffffL; }

    static void read(FileChannel source, long pos, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            int n=source.read(buffer,pos);
            if (n<=0) throw new EOFException("Incomplete Android package.");
            pos+=n;
        }
    }
    private ByteBuffer block(long offset, int count) throws IOException {
        require(offset>=0 && count>=0 && offset<=length-count);
        ByteBuffer b=ByteBuffer.allocate(count).order(ByteOrder.LITTLE_ENDIAN);
        read(file,start+offset,b);
        b.rewind();
        return b;
    }

    Archive(FileChannel file,long start,long size) throws IOException {
        this.file=file; this.start=start; length=size;
        require(size>=22 && size<=ObbData.OUTER && start>=0 && start<=file.size()-size);
        int tail=(int)Math.min(length,65557);
        ByteBuffer end=block(size-tail,tail);
        int at=tail-22;
        while(at>=0 && (end.getInt(at)!=0x06054b50 || at+22+u16(end,at+20)!=tail)) --at;
        require(at>=0 && end.getInt(at+4)==0);
        int count=u16(end,at+10);
        long bytes=u32(end,at+12);
        directory=u32(end,at+16);
        require(count>0 && count<=32768 && count==u16(end,at+8) && bytes<=8L*1024*1024 &&
            count*46L<=bytes && directory+bytes==size-tail+at);
        ByteBuffer table=block(directory,(int)bytes);
        Set<String> names=new HashSet<>();
        Set<Long> offsets=new HashSet<>();
        int p=0;
        for(int i=0;i<count;i++) {
            require(p<=bytes-46 && table.getInt(p)==0x02014b50);
            int flags=u16(table,p+8), method=u16(table,p+10);
            int n=u16(table,p+28), next=p+46+n+u16(table,p+30)+u16(table,p+32);
            if ((flags & 0x41)!=0) throw new IOException("Encrypted packages need the original provider.");
            long compressed=u32(table,p+20), expanded=u32(table,p+24), offset=u32(table,p+42);
            require((method==0 || method==8) && (method!=0 || compressed==expanded) &&
                u16(table,p+34)==0 && n>0 && n<=1024 && next<=bytes && offset+30+compressed<=directory &&
                offsets.add(offset) && (u16(table,p+40)&0xf000)!=0xa000);
            String name=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(table.array(),p+46,n)).toString();
            require(!name.startsWith("/") && !name.contains("\\") && !name.contains(":") &&
                !name.contains("//") && !name.contains("\0") && names.add(name));
            for(String part:name.split("/")) require(!".".equals(part) && !"..".equals(part));
            items.add(new Item(name,flags,method,offset,compressed,expanded,u32(table,p+16)));
            p=next;
        }
        require(p==bytes);
    }

    Item find(String name) {
        for(Item i:items) if(name.equals(i.name)) return i;
        return null;
    }

    void extract(Item item,OutputStream out,long cap) throws IOException {
        require(item.bytes>0 && item.bytes<=cap && item.bytes<=item.compressed*300L+65536);
        ByteBuffer local=block(item.offset,30);
        int n=u16(local,26);
        long data=item.offset+30+n+u16(local,28);
        require(local.getInt(0)==0x04034b50 && u16(local,6)==item.flags && u16(local,8)==item.method &&
            n<=1024 && data+item.compressed<=directory && Arrays.equals(item.name.getBytes(StandardCharsets.UTF_8),
                block(item.offset+30,n).array()));
        if((item.flags&8)==0)
            require(u32(local,14)==item.crc && u32(local,18)==item.compressed && u32(local,22)==item.bytes);
        CRC32 sum=new CRC32();
        byte[] raw=new byte[32768], plain=new byte[32768];
        Inflater decoder=item.method==8 ? new Inflater(true) : null;
        long written=0, consumed=0;
        try {
            while(consumed<item.compressed) {
                int amount=(int)Math.min(raw.length,item.compressed-consumed);
                read(file,start+data+consumed,ByteBuffer.wrap(raw,0,amount));
                consumed+=amount;
                if (decoder==null) {
                    out.write(raw,0,amount); sum.update(raw,0,amount); written+=amount;
                } else {
                    require(!decoder.finished());
                    decoder.setInput(raw,0,amount);
                    while(!decoder.finished()) {
                        int got=decoder.inflate(plain);
                        if(got==0) { require(decoder.finished() || decoder.needsInput()); break; }
                        written+=got;
                        require(written<=item.bytes);
                        out.write(plain,0,got); sum.update(plain,0,got);
                    }
                }
            }
            require(decoder==null || (decoder.finished() && decoder.getRemaining()==0));
            require(written==item.bytes && sum.getValue()==item.crc);
        } catch (DataFormatException invalid) { throw new IOException("Damaged compressed package.",invalid); }
        finally { if(decoder!=null) decoder.end(); }
    }
}
