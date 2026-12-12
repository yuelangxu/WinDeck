package com.winlator.cmod.space;

import static com.winlator.cmod.space.SpaceBridge.Area.DOWNLOAD;
import com.winlator.cmod.space.SpaceBridge.Area;
import com.winlator.cmod.space.SpaceBridge.Entry;
import com.winlator.cmod.space.SpaceBridge.Offer;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.security.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * One foreground Shared folders window, one authenticated ADB link, one guest Download/WinDeck.
 * There is no remote path, deletion, dispatch or arbitrary package API. The peer can never
 * request host files. An explicit local selection and confirmation precede every copy.
 */
public final class SpaceExchange implements Closeable {
    private static final int HELLO=0x57444602, LIST=1, GET=2, PUT=3, OK=4, EXISTS=5, SAVED=6;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final Closeable connection;
    private final Approval approved;
    private volatile boolean closed;
    private int version;
    public interface Approval {boolean valid();}
    public static final class Item {
        public final String name;
        public final long bytes;
        private final int index,version;
        private final SpaceExchange channel;
        private Item(SpaceExchange owner,int index,String name,long length){
            this.channel=owner;this.index=index;this.name=name;bytes=length;version=owner.version;
        }
    }
    private static IOException failed(){return new IOException("The linked Android folder is unavailable.");}
    private static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(GeneralSecurityException impossible){throw new AssertionError(impossible);}
    }
    public static String endpoint(String token) throws IOException {
        if(token==null||!token.matches("[0-9a-f]{32}"))throw failed();
        byte[] bytes=digest().digest(token.getBytes(StandardCharsets.US_ASCII));
        StringBuilder name=new StringBuilder("windeck_files_");
        for(int n=0;n<12;n++)name.append(Integer.toHexString((bytes[n]&255)+256).substring(1));
        return name.toString();
    }
    public SpaceExchange(InputStream rawIn,OutputStream rawOut,Closeable connection,Approval approved,
                         String token,boolean guest) throws IOException {
        this.connection=connection;this.approved=approved;
        in=new DataInputStream(new BufferedInputStream(rawIn,32768));
        out=new DataOutputStream(new BufferedOutputStream(rawOut,32768));
        try {
            check();endpoint(token);
            byte[] local=new byte[32],remote=new byte[32],proof=new byte[32];
            new SecureRandom().nextBytes(local);
            out.writeInt(HELLO);out.write(local);out.flush();
            if(in.readInt()!=HELLO)throw failed();
            in.readFully(remote);
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.US_ASCII),"HmacSHA256"));
            mac.update((byte)(guest?1:0));mac.update(remote);mac.update(local);
            out.write(mac.doFinal());out.flush();
            in.readFully(proof);
            mac.update((byte)(guest?0:1));mac.update(local);mac.update(remote);
            if(!MessageDigest.isEqual(proof,mac.doFinal()))throw failed();
            check();
        }catch(GeneralSecurityException e){close();throw failed();}
        catch(IOException|RuntimeException e){close();throw e;}
    }
    private void check()throws IOException{
        if(closed||!approved.valid()||Thread.currentThread().isInterrupted())throw failed();
    }
    public boolean active(){return !closed&&approved.valid();}
    @Override public void close()throws IOException{closed=true;connection.close();}
    private static void length(long n)throws IOException{
        if(n<0||n>SpaceBridge.LIMIT)throw failed();
    }
    private static String leaf(DataInputStream in)throws IOException{
        int n=in.readUnsignedShort();
        if(n<1||n>768)throw failed();
        byte[] bytes=new byte[n];in.readFully(bytes);
        String s=new String(bytes,StandardCharsets.UTF_8);
        if(!Arrays.equals(bytes,s.getBytes(StandardCharsets.UTF_8)))throw failed();
        return SpaceBridge.leaf(s);
    }
    private void metadata(Entry e)throws IOException{
        byte[] bytes=SpaceBridge.leaf(e.name).getBytes(StandardCharsets.UTF_8);
        out.writeShort(bytes.length);out.write(bytes);out.writeLong(e.bytes);
    }
    public List<Item> list()throws IOException{
        check();version++;
        out.writeByte(LIST);out.flush();
        int count=in.readUnsignedShort();
        if(count>1024)throw failed();
        ArrayList<Item> rows=new ArrayList<>(count);
        for(int i=0;i<count;i++){
            String s=leaf(in);long n=in.readLong();length(n);
            rows.add(new Item(this,i,s,n));
        }
        return Collections.unmodifiableList(rows);
    }
    public Offer receive(SpaceBridge local,Item item,Area to)throws IOException{
        check();
        if(item.channel!=this||item.version!=version||!to.windows())throw failed();
        return local.incoming("Android Space / Download / WinDeck / "+item.name,item.name,item.bytes,to,()->{
            check();
            if(item.version!=version)throw failed();
            out.writeByte(GET);out.writeShort(item.index);out.flush();
            if(in.readUnsignedByte()!=OK)throw failed();
            return new Incoming(item.bytes);
        },null);
    }
    public Offer send(SpaceBridge local,Entry entry)throws IOException{
        check();
        if(!entry.area.windows())throw failed();
        return local.outgoing(entry,"Android Space / Download / WinDeck / "+entry.name,()->{
            check();out.writeByte(PUT);metadata(entry);out.flush();
            int ready=in.readUnsignedByte();
            if(ready==EXISTS)throw new FileAlreadyExistsException(entry.name);
            if(ready!=OK)throw failed();
            return new Outgoing(entry.bytes,true);
        });
    }
    /** Blocking guest worker. Only a single special-purpose Download root can be served. */
    public void serve(SpaceBridge guest)throws IOException{
        if(!guest.guestOnly())throw failed();
        List<Entry> rows=Collections.emptyList();
        while(active()){
            int op=in.read();
            if(op<0)return;
            check();
            if(op==LIST){
                rows=guest.list(DOWNLOAD);out.writeShort(rows.size());
                for(Entry e:rows)metadata(e);
                out.flush();
            }else if(op==GET){
                int k=in.readUnsignedShort();
                if(k>=rows.size())throw failed();
                Entry e=rows.get(k);
                guest.outgoing(e,"WinDeck",()->{
                    out.writeByte(OK);out.flush();
                    return new Outgoing(e.bytes,false);
                }).confirm();
            }else if(op==PUT){
                String name=leaf(in);long bytes=in.readLong();length(bytes);
                final boolean[] sending={false};
                try{
                    guest.incoming("WinDeck",name,bytes,DOWNLOAD,()->{
                        sending[0]=true;out.writeByte(OK);out.flush();
                        return new Incoming(bytes);
                    },null).confirm();
                    out.writeByte(SAVED);out.flush();
                }catch(FileAlreadyExistsException occupied){
                    if(sending[0])throw occupied;
                    out.writeByte(EXISTS);out.flush();
                }
            }else throw failed();
        }
    }
    private final class Incoming extends InputStream{
        private final MessageDigest hash=digest();
        private long remaining;
        private boolean verified;
        Incoming(long size){remaining=size;}
        @Override public int read()throws IOException{
            byte[] one=new byte[1];
            return read(one,0,1)<0?-1:one[0]&255;
        }
        @Override public int read(byte[] dst,int off,int len)throws IOException{
            if(len==0)return 0;
            check();
            if(verified)return -1;
            if(remaining==0){
                byte[] actual=new byte[32];in.readFully(actual);
                if(!MessageDigest.isEqual(actual,hash.digest()))throw failed();
                verified=true;return -1;
            }
            int n=in.read(dst,off,(int)Math.min(remaining,len));
            if(n<=0)throw failed();
            hash.update(dst,off,n);remaining-=n;return n;
        }
        @Override public void close()throws IOException{
            if(!verified)SpaceExchange.this.close();
        }
    }
    private final class Outgoing extends OutputStream implements SpaceBridge.VerifiedWriter{
        private boolean complete;
        @Override public void verified(){complete=true;}
        private final MessageDigest hash=digest();
        private final boolean expectAck;
        private long remaining;
        Outgoing(long size,boolean ack){remaining=size;expectAck=ack;}
        @Override public void write(int value)throws IOException{write(new byte[]{(byte)value},0,1);}
        @Override public void write(byte[] data,int off,int len)throws IOException{
            check();
            if(len>remaining)throw failed();
            out.write(data,off,len);hash.update(data,off,len);remaining-=len;
        }
        @Override public void close()throws IOException{
            if(!complete||remaining!=0||!active()){SpaceExchange.this.close();throw failed();}
            out.write(hash.digest());out.flush();
            if(expectAck&&in.readUnsignedByte()!=SAVED)throw failed();
        }
    }
}

